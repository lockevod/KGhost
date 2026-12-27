package com.enderthor.kghost.import_

import com.enderthor.kghost.geo.RecordedTrack
import com.enderthor.kghost.geo.Source
import com.enderthor.kghost.geo.TrackDecimator
import com.enderthor.kghost.geo.TrackStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File

/**
 * Orchestrates a one-shot import sweep of recorded rides from the two known on-disk locations into
 * the [TrackStore], emitting [ImportProgress] as it goes.
 *
 * Sources scanned:
 *   - [fitFilesDir]: `.fit` files written by other apps / the Karoo (Source.FITFILES_SCAN).
 *   - [importDir]: user-dropped `.fit` (Source.FIT_IMPORT) and `.gpx` (Source.GPX_IMPORT) files.
 *
 * De-duplication is delegated to [TrackStore.addAll] via each track's sourceKey, so re-running the
 * sweep is idempotent. A corrupt or throwing file is counted as a failure and never aborts the
 * batch. With `onlyNew = true`, only files modified after the last recorded scan time are processed.
 *
 * Every dependency is injectable so the orchestration can be unit-tested with fakes and temp dirs;
 * the real defaults wire up [FitDecoder], [GpxParser] and the production decimation. [import] returns
 * a cold [Flow] and pins no dispatcher — the caller is expected to collect it on `Dispatchers.IO`.
 */
class HistoryImporter(
    private val fitFilesDir: File,
    private val importDir: File,
    private val trackStore: TrackStore,
    private val decimate: (RecordedTrack) -> RecordedTrack = HistoryImporter::defaultDecimate,
    // decodeForImport, not decode: it is the one that distinguishes the DETERMINISTIC sport/file-type
    // rejection (an empty FitDecoder.notARide track → Invalid → ledgered once) from a TRANSIENT failure
    // (null → retried every import). See FitDecoder.notARide.
    private val fitDecode: (File, Source) -> RecordedTrack? = FitDecoder::decodeForImport,
    private val gpxParse: (File) -> RecordedTrack? = GpxParser::parse,
    private val lastScanProvider: () -> Long = { 0L },
    // suspend so the caller can AWAIT each persist: the lastScan write must be ordered and complete
    // before the run continues, otherwise N fire-and-forget writes can land out of order (a smaller
    // epoch winning) or swallow a failure, leaving lastScan stale (a re-run then reprocesses files).
    private val lastScanSetter: suspend (Long) -> Unit = {},
    // Persistent record of already-decoded+stored files (path+size+mtime), so a re-import skips the
    // expensive DECODE entirely for unchanged files instead of only deduping post-decode via
    // sourceKey. Defaulted next to fitFilesDir purely so existing/unit tests that don't care about
    // the ledger get a fresh, never-populated file; production always passes the real tracks dir
    // (see HistoryImportRunner).
    private val processedLedgerFile: File = File(fitFilesDir, ".processed_ledger.json"),
    // Plain (non-suspend) and invoked right after each sink.addAll, BEFORE the suspending syncLastScan:
    // a cancel landing inside that suspend must not lose the count of tracks already on disk.
    private val onStored: (added: List<RecordedTrack>, enriched: Int) -> Unit = { _, _ -> },
    // Names in fitFilesDir to leave out of the scan (Ride Replay sessions, see [ReplayFits]).
    private val ignoredFits: () -> Set<String> = { emptySet() },
) {

    private enum class Kind { FITFILES_FIT, IMPORT_FIT, IMPORT_GPX }

    private data class WorkItem(val file: File, val kind: Kind)

    /** A valid-decode file awaiting its chunk flush, paired with the (size, lastModified) captured
     *  at DECODE TIME so the eventual ledger mark reflects the version actually decoded, not
     *  whatever the file's stats happen to be when its chunk flushes (TOCTOU fix). */
    private data class PendingMark(val file: File, val size: Long, val lastModified: Long)

    /** Outcome of decoding+decimating ONE file, produced by the decode workers and consumed by the
     *  single ordered collector. A [Failed] carries no data (its file was null/threw); the policy
     *  mirrors the old inline body — TRANSIENT, always retried (a null decode or thrown exception
     *  may be a mid-write/truncated file that becomes readable later). [Decoded] also carries the
     *  source [File] so the collector can mark it in the [ProcessedLedger] once its chunk is
     *  actually FLUSHED (persisted to the store) — not merely buffered. [Invalid] is a file that
     *  decoded completely but decimated to <2 points — deterministically and permanently unusable
     *  as a ghost (indoor/trainer or single-GPS-fix ride) — so it is marked in the ledger right
     *  away (there is no track to orphan on a later cancel, unlike [Decoded]).
     *
     *  Both variants also carry [size]/[lastModified] captured in [decodeOne] at the START of
     *  decoding (before the decode call), NOT read fresh when the collector later marks the ledger.
     *  This closes a TOCTOU: the decode decision (valid vs invalid) is made from the file's contents
     *  as they were at decode time, but the ledger mark used to happen later (collector time, or —
     *  for [Decoded] — at chunk-flush time), reading the file's stats AS OF THAT LATER MOMENT. If the
     *  file mutated in between (e.g. a mid-write FIT finishing after being read as <2 points, or a
     *  valid decode's file being touched again before its chunk flushes), the ledger would silently
     *  ledger the NEW stats — and a later import, seeing the file's already-settled current stats
     *  match, would skip it forever, even though the version actually decoded may since have become
     *  a fully valid, never-yet-stored ride. Marking with the decode-time snapshot instead means a
     *  mid-processing mutation is detected as a stats mismatch next run, so the file is re-decoded. */
    private sealed interface DecodedOrFail {
        data class Decoded(val file: File, val track: RecordedTrack, val size: Long, val lastModified: Long) : DecodedOrFail
        object Failed : DecodedOrFail
        data class Invalid(val file: File, val size: Long, val lastModified: Long) : DecodedOrFail
    }

    fun import(onlyNew: Boolean): Flow<ImportProgress> = flow {
        // --- SCANNING ---
        val cutoff = lastScanProvider()
        fun passesFilter(f: File): Boolean = !onlyNew || f.lastModified() > cutoff

        val workList = ArrayList<WorkItem>()

        // List FIRST: a replay's FIT landing between the two reads must be known to ignoredFits(), not missed by it.
        val fits = fitFilesDir.listFiles { f -> isFit(f) }
        val ignored = ignoredFits()
        fits?.filter { it.name !in ignored && passesFilter(it) }
            ?.forEach { workList.add(WorkItem(it, Kind.FITFILES_FIT)) }

        importDir.listFiles { f -> isFit(f) }
            ?.filter(::passesFilter)
            ?.forEach { workList.add(WorkItem(it, Kind.IMPORT_FIT)) }

        importDir.listFiles { f -> isGpx(f) }
            ?.filter(::passesFilter)
            ?.forEach { workList.add(WorkItem(it, Kind.IMPORT_GPX)) }

        // Ledger filter: drop files already decoded+stored, unchanged since (path, size, mtime) —
        // these skip DECODE entirely, not just the post-decode sourceKey dedup. Ledger-skipped files
        // are EXCLUDED from `total` so imported + skippedDuplicates + failed == total still holds
        // (they are neither imported, skipped-duplicate, nor failed — they were never attempted).
        val ledger = ProcessedLedger(processedLedgerFile)
        val ledgerMap = ledger.load()
        val (ledgerSkipped, work) = workList.partition { ledger.isProcessed(ledgerMap, it.file) }
        val skippedByLedger = ledgerSkipped.size
        val total = work.size
        if (skippedByLedger > 0) Timber.d("import: ledger skipped %d already-processed files", skippedByLedger)
        emit(ImportProgress(ImportProgress.Phase.SCANNING, current = 0, total = total, 0, 0, 0))
        // Nothing new (the common case now that this runs at every Idle): return BEFORE the bulk sink
        // opens, so commit() and ledger.save() never rewrite index.json/sourcekeys.json/processed.json,
        // and lastScan is not touched.
        if (work.isEmpty()) {
            emit(ImportProgress(ImportProgress.Phase.DONE, current = 0, total = 0, imported = 0, skippedDuplicates = 0, failed = 0, enriched = 0))
            return@flow
        }

        // --- PARSING ---
        // The expensive decode stays per-file (one FIT buffer at a time). The STORE write is now
        // flushed in chunks of FLUSH_EVERY (plus a final flush at end-of-loop) instead of a single
        // addAll after the loop, so:
        //   - already-flushed chunks SURVIVE a later cancel (the user's Cancel keeps prior work),
        //   - cancellation is cooperative within ONE file via ensureActive() at the top of each
        //     iteration (cancel latency is one file, not PROGRESS_EVERY files).
        // running totals — accumulated across flushes, finalized identically to the old single addAll.
        var failed = 0
        var imported = 0
        var enriched = 0
        var skippedDuplicates = 0
        // Bulk sink: keeps the index + known keys IN MEMORY across every chunk of this run and
        // persists the aggregate index.json/sourcekeys.json ONCE at commit() (below, in the
        // finally), instead of trackStore.addAll's per-chunk read-modify-write of those files
        // (O(n^2) bookkeeping over ~48 chunks / 1200 files). Each <id>.json is still written
        // per-chunk by sink.addAll, so a mid-run Cancel keeps already-flushed tracks on disk; a
        // hard process kill (skipping the finally) leaves a stale index that
        // TrackStore.prewarmAndReconcile() repairs at next startup.
        val sink = trackStore.openBulkSink()
        // Chunk buffer plus the lastModified of the file each buffered track came from, so a flush
        // advances lastScan only past files whose tracks were actually written (L-F2 preserved).
        val chunk = ArrayList<RecordedTrack>(FLUSH_EVERY)
        val chunkLastModified = ArrayList<Long>(FLUSH_EVERY)
        // Source file + its DECODE-TIME (size, lastModified) for each buffered-but-not-yet-flushed
        // track, parallel to `chunk`/`chunkLastModified`. Marked into the ledger ONLY once its chunk
        // is actually persisted by flushChunk() below — never at buffer time — so a mid-run cancel
        // (or crash) can never mark a file "processed" whose track was never written to the store.
        // This mirrors maxFlushedLastModified, which likewise only advances past FLUSHED files. The
        // stats are the ones captured in decodeOne (before decoding), not read fresh at flush time,
        // so a file that mutates between decode and flush is still marked with the snapshot the
        // decode decision was actually based on (TOCTOU fix — see DecodedOrFail's doc).
        val chunkPending = ArrayList<PendingMark>(FLUSH_EVERY)
        // L-F2: highest lastModified among files whose decoded tracks have been FLUSHED so far.
        var maxFlushedLastModified = Long.MIN_VALUE
        // Lowest lastModified among files whose track DECODED fine but could not be WRITTEN. The mtime
        // filter at the top of import() runs BEFORE the ledger partition, so letting lastScan pass one of
        // these would drop it from every future onlyNew scan — permanently, and with no ledger entry to
        // explain why. A store failure is by definition transient IO (disk full, IO error), so the retry
        // this buys will eventually succeed.
        //
        // DECODE failures deliberately do NOT clamp, and this is a KNOWN, ACCEPTED GAP rather than a proof.
        // `Failed` conflates two things: a null decode from a corrupt file, which is DETERMINISTIC and —
        // since Failed is never ledgered — would be re-listed and re-DECODED on every import forever if it
        // clamped; and a genuinely transient failure. Some transient cases self-heal (a file still being
        // written gets a fresh mtime when the write completes, putting it back above any watermark), but
        // NOT all: FitDecoder wraps its read in runCatching, so descriptor exhaustion or a passing storage
        // error also returns null with the file's bytes and mtime untouched, and a newer successful file
        // can then carry lastScan past it for good. Closing that needs Failed to carry the file plus a
        // transient/deterministic classification — see docs/reviews/2026-09-08-triage-plan.md. Clamping on
        // every decode failure is NOT the fix: it trades a rare loss for a guaranteed permanent re-decode.
        // Invalid files stay excluded for the original reason — deterministic and already ledgered.
        var minFailedLastModified = Long.MAX_VALUE

        // Reconcile the scan watermark: forward past everything flushed, but never past the oldest
        // file that failed transiently this run.
        suspend fun syncLastScan() {
            val current = lastScanProvider()
            val advanced = maxOf(current, maxFlushedLastModified)
            // Clamp BELOW the oldest unwritten file — and lower an already-advanced watermark if that
            // failure surfaced after the flush that raised it (decode results arrive out of mtime order).
            // Lowering only costs a directory listing plus ledger lookups next run: every file it re-lists
            // other than the failed one is already ledgered, so none of them reach decode.
            val target =
                if (minFailedLastModified == Long.MAX_VALUE) advanced
                else minOf(advanced, minFailedLastModified - 1)
            if (target != current) lastScanSetter(target)
        }

        // Flush the current chunk into the store, fold its counts into the running totals, mark the
        // flushed files' ledger entries, advance lastScan past them (success-only), and clear the
        // buffers. Called per full chunk and once more at end-of-loop. The ledger mark happens BEFORE
        // the suspend lastScanSetter() call so a Cancel landing during that suspend still leaves the
        // ledger consistent with the sink (both already reflect this chunk) — see the note at the mark
        // call below. Each flush takes effect immediately, so a CancellationException thrown
        // afterwards cannot undo already-persisted work.
        suspend fun flushChunk() {
            if (chunk.isEmpty()) return
            val added = sink.addAll(chunk)
            // Tracks the sink could not WRITE. They were neither stored nor deduped, so ledgering them
            // or letting lastScan pass them would lose the ride with no way to retry it — the exact
            // failure the discarded atomicWriteText Boolean used to hide.
            val storeFailed = sink.lastFailedIds
            imported += added
            enriched += sink.lastEnrichedCount
            // Synchronous and before any suspend point below, so a cancel inside syncLastScan keeps it.
            onStored(sink.lastAdded, sink.lastEnrichedCount)
            skippedDuplicates += (chunk.size - added - storeFailed.size)
            failed += storeFailed.size
            // Mark the ledger for exactly the files whose tracks were just persisted above — NOT at
            // buffer time — so a cancel before this point leaves those files unmarked and therefore
            // re-importable on the next run (ledger.save() in the finally only persists marks already
            // recorded here, bounding it to actually-flushed work, same as lastScan/sink.commit()).
            // Done BEFORE the suspend lastScanSetter() call below: if a Cancel lands exactly during
            // that suspend, the ledger is already marked for this chunk, so sink (folded above) and
            // ledger (marked here) stay consistent with each other at the cancel point — only lastScan
            // itself may lag by one chunk, which is harmless (a re-run just re-decodes+skips those
            // already-ledgered files instead of re-storing them).
            // `chunk`, `chunkLastModified` and `chunkPending` are index-parallel by construction (the
            // Decoded branch appends all three together, flushChunk clears all three together). The
            // outcome itself is looked up by TRACK ID, which is derived from the ride's first timestamp
            // — so the same ride present in both FitFiles/ and import/ yields two entries with one id and
            // a failure on either marks both. Over-conservative, never corrupting: the survivor is simply
            // re-decoded next run and deduped then.
            chunk.forEachIndexed { i, t ->
                if (t.id in storeFailed) {
                    if (chunkLastModified[i] < minFailedLastModified) minFailedLastModified = chunkLastModified[i]
                } else {
                    if (chunkLastModified[i] > maxFlushedLastModified) maxFlushedLastModified = chunkLastModified[i]
                    val pm = chunkPending[i]
                    ledger.mark(ledgerMap, pm.file, pm.size, pm.lastModified)
                }
            }
            // L-F2: advance per successful flush so a cancel after some flushes still leaves lastScan
            // correctly past them (re-run with onlyNew won't reprocess flushed files).
            syncLastScan()
            chunk.clear()
            chunkLastModified.clear()
            chunkPending.clear()
        }

        // Decode + decimate ONE file. Returns Failed for null/short/throwing files (same policy as
        // the old inline body: null decode, <2 decimated points, or any non-cancellation exception).
        // Pure w.r.t. the collector's mutable bookkeeping (chunk/failed/…) so it is safe to run on N
        // workers; a CancellationException still PROPAGATES (never counted as a per-file failure).
        fun decodeOne(item: WorkItem): DecodedOrFail {
            // Snapshot the file's stats ONCE, before decoding, as "the version we are processing" —
            // the decode decision below (valid vs invalid) is made from the file's contents as of
            // THIS moment. Using this snapshot (rather than re-reading the file's stats later, at
            // collector/flush time) is what closes the TOCTOU: if the file mutates while decoding is
            // in flight or before its result is marked/flushed, the ledger still records the version
            // that was actually decoded, not whatever the file happens to look like later.
            val srcSize = item.file.length()
            val srcMtime = item.file.lastModified()
            return try {
                val track = when (item.kind) {
                    Kind.FITFILES_FIT -> fitDecode(item.file, Source.FITFILES_SCAN)
                    Kind.IMPORT_FIT -> fitDecode(item.file, Source.FIT_IMPORT)
                    Kind.IMPORT_GPX -> gpxParse(item.file)
                } ?: return DecodedOrFail.Failed
                val decimated = decimate(track)
                if (decimated.points.size < 2) {
                    // L-F1: a <2-point track is unusable/unraceable — and, since it decoded fully, this
                    // is DETERMINISTIC (not transient), so mark it Invalid: the collector ledgers it
                    // immediately so it isn't re-decoded on every subsequent import. Also the landing
                    // spot for FitDecoder.notARide (a 0-point track): same determinism, same treatment.
                    Timber.w("import dropped %s: decimated to %d point(s)", item.file.name, decimated.points.size)
                    DecodedOrFail.Invalid(item.file, srcSize, srcMtime)
                } else {
                    DecodedOrFail.Decoded(item.file, decimated, srcSize, srcMtime)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "import failed for %s", item.file.name)
                DecodedOrFail.Failed
            }
        }

        try {
            // Bounded parallel decode: N = min(3, cores-1) workers overlap the expensive per-file
            // decode+decimate while a SINGLE collector keeps the chunk/flush/progress/lastScan
            // bookkeeping (so no synchronisation is needed on those). The whole fan-out lives inside
            // this try so Task 6's finally { sink.commit() } still runs on completion or cancel.
            val workers = minOf(3, (Runtime.getRuntime().availableProcessors() - 1).coerceAtLeast(1))
            coroutineScope {
                val items = Channel<WorkItem>(Channel.RENDEZVOUS)
                val decoded = Channel<DecodedOrFail>(capacity = workers * 2)

                // Producer: feed every work item, then close so workers drain and exit.
                launch {
                    work.forEach { items.send(it) }
                    items.close()
                }
                // Workers: decode in parallel; ensureActive() before each file bounds cancel latency
                // to one file per worker. decodeOne only ever throws CancellationException (it catches
                // every other Exception → Failed). A CancellationException raised INSIDE a launch child
                // cancels only that child — it does NOT bubble up to the coroutineScope on its own — so
                // we explicitly scope.cancel(e) to tear down the siblings + collector, then rethrow so
                // the cancel propagates out of the flow (and Task 6's finally { commit() } still runs).
                val scope = this
                val workerJobs = List(workers) {
                    launch {
                        try {
                            for (item in items) {
                                currentCoroutineContext().ensureActive()
                                decoded.send(decodeOne(item))
                            }
                        } catch (e: CancellationException) {
                            scope.cancel(e)
                            throw e
                        }
                    }
                }
                // Close `decoded` EXACTLY ONCE: a dedicated coroutine joins all workers, then closes.
                // Since every worker has finished before close() runs, no send can race the close.
                launch {
                    workerJobs.forEach { it.join() }
                    decoded.close()
                }

                // Single collector — identical chunk/flush/progress/lastScan bookkeeping as before,
                // just keyed on a completed-count (`processed`) that is monotonic regardless of the
                // order decode results arrive in.
                var processed = 0
                for (d in decoded) {
                    when (d) {
                        is DecodedOrFail.Failed -> failed++
                        is DecodedOrFail.Invalid -> {
                            // Permanently-invalid file: there is no track to store, so the
                            // "mark only after the chunk flushes" rule (which exists to avoid
                            // orphaning a decoded-but-unstored VALID ride on cancel) doesn't apply —
                            // nothing here can be orphaned. The collector is single-threaded, so
                            // mutating ledgerMap directly needs no lock; ledger.save() in the
                            // finally persists it. Still counts as `failed` for this run's summary.
                            failed++
                            ledger.mark(ledgerMap, d.file, d.size, d.lastModified)
                        }
                        is DecodedOrFail.Decoded -> {
                            chunk.add(d.track)
                            chunkLastModified.add(d.lastModified)
                            chunkPending.add(PendingMark(d.file, d.size, d.lastModified))
                        }
                    }

                    // Chunked flush: independent of the PROGRESS_EVERY emit cadence below.
                    if (chunk.size >= FLUSH_EVERY) flushChunk()

                    processed++
                    if (processed % PROGRESS_EVERY == 0 || processed == total) {
                        emit(
                            ImportProgress(
                                ImportProgress.Phase.PARSING,
                                current = processed,
                                total = total,
                                imported = imported,
                                skippedDuplicates = skippedDuplicates,
                                failed = failed,
                                enriched = enriched,
                            ),
                        )
                    }
                }

                // --- STORE (final flush of the trailing partial chunk) ---
                flushChunk()
                // A pure-failure run never flushes, so flushChunk's syncLastScan never ran: reconcile
                // once here so an old failed file is not left behind a watermark set by an earlier run.
                syncLastScan()
            }
        } finally {
            // Persist the in-memory index/sourcekeys ONCE — on normal completion AND on a Cancel, so
            // the flushed <id>.json files are always reflected in the aggregate bookkeeping. A hard
            // process kill (no finally) leaves a stale index that startup reconcile rebuilds.
            sink.commit()
            // Persist the ledger ONCE, alongside the sink commit above. `ledgerMap` was only ever
            // mutated inside flushChunk() — i.e. exactly for files whose chunk was already persisted
            // by sink.addAll() — so on a cancel this save is bounded to actually-flushed work, same as
            // maxFlushedLastModified/lastScan and sink.commit(). Any file that was decoded+buffered
            // but whose chunk never flushed (e.g. a cancel mid-chunk) is simply absent from ledgerMap
            // and will be correctly re-decoded+re-imported next run. Failures never entered a chunk,
            // so they were never marked and keep retrying too.
            ledger.save(ledgerMap)
        }

        // --- DONE ---
        // L-F2: lastScan has already been advanced per flush above to the highest lastModified among
        // FLUSHED files (success-only). A failed/unreadable file never entered a chunk, so it is
        // retried next run, and a pure-failure or empty run never advances lastScan. The completed
        // invariant imported + skippedDuplicates + failed == total holds (every file ends in exactly
        // one of: a flushed chunk → imported|skipped, or the failed path).
        emit(
            ImportProgress(
                ImportProgress.Phase.DONE,
                current = total,
                total = total,
                imported = imported,
                skippedDuplicates = skippedDuplicates,
                failed = failed,
                enriched = enriched,
            ),
        )
    }

    companion object {
        private fun isFit(f: File) = f.isFile && f.name.endsWith(".fit", ignoreCase = true)
        private fun isGpx(f: File) = f.isFile && f.name.endsWith(".gpx", ignoreCase = true)

        /**
         * How many files an import over these two dirs would find — the SAME predicates [import] scans
         * with (deliberately shared, so the rebuild's safety count and the scan can't drift apart).
         * A missing/unreadable dir contributes 0, which is exactly the case the rebuild must catch: a
         * `listFiles` returning null is what turns "the folder is gone" into a silent `total = 0` run.
         * Ignores the `onlyNew` cutoff and the ledger — the rebuild clears both, so every one of these
         * files really is re-readable.
         */
        fun sourceFileCount(fitFilesDir: File, importDir: File): Int =
            (fitFilesDir.listFiles { f -> isFit(f) }?.size ?: 0) +
                (importDir.listFiles { f -> isFit(f) || isGpx(f) }?.size ?: 0)

        /** Emit a PARSING progress every this many processed files (plus always on the last). */
        private const val PROGRESS_EVERY = 10

        /**
         * Flush decoded+decimated tracks to the [TrackStore] every this many buffered items (plus a
         * final flush at end-of-loop). Flushing in chunks means a mid-run cancel keeps already-
         * flushed work instead of discarding the whole batch.
         */
        private const val FLUSH_EVERY = 25

        /**
         * Production decimation: drop samples closer than 20 m (by cumulative ride distance) to the
         * previously kept one, using a fresh stateful [TrackDecimator]. The first point is always
         * kept (the decimator's lastKept starts null).
         */
        fun defaultDecimate(track: RecordedTrack): RecordedTrack {
            val decimator = TrackDecimator(20.0)
            val kept = track.points.filter { decimator.shouldKeep(it.distanceM) }
            // Recompute the dedup key off the DECIMATED tail so a scanned/imported ride collapses
            // onto the same key ② (TrackRecorder) produces from its already-decimated buffer.
            val total = kept.lastOrNull()?.distanceM ?: 0.0
            return track.copy(points = kept, sourceKey = sourceKeyOf(track.startedAtEpoch, total))
        }
    }
}
