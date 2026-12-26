package com.enderthor.kghost.geo

import com.enderthor.kghost.extension.jsonForStorage
import com.enderthor.kghost.extension.jsonWithUnknownKeys
import com.enderthor.kghost.engine.TrackSamples
import com.enderthor.kghost.import_.ReplayFits
import kotlinx.serialization.encodeToString
import timber.log.Timber
import java.io.File

/** A stored track's identity WITHOUT its points — what whole-library passes need to decide what to
 *  archive and which source keys to keep. See [TrackStore.allTracksMeta]. */
data class TrackIdentity(val id: String, val source: Source, val sourceKey: String)

/**
 * On-disk store for recorded tracks plus a coarse spatial index for candidate pruning.
 *
 * Layout under [dir] (typically `context.filesDir/tracks`):
 *   - `<id>.json`  → one [RecordedTrack] per file.
 *   - `index.json` → the [SpatialIndex] snapshot (`Map<String, Set<String>>`, cell → track ids).
 *
 * Because each track's bounding box is registered against every geohash cell it touches, the index
 * snapshot alone is enough to know which `<id>.json` files could overlap a query box — so
 * [loadCandidates] never has to open the non-overlapping track files.
 *
 * All file IO here is synchronous; callers are expected to run it on `Dispatchers.IO`. The class
 * takes a plain JVM [File] (not an Android `Context`) so it stays unit-testable with a temp folder.
 *
 * The pure parts (index update on a snapshot; candidate-id selection from a snapshot + query box)
 * are factored into [updatedSnapshot] / [candidateIds] so they can be reasoned about and tested
 * without touching the filesystem.
 */
class TrackStore(private val dir: File) {

    /**
     * Serializes the `index.json`/`sourcekeys.json` read→modify→write in [save]/[add]/[addAll]
     * against the read in [loadCandidates] so two overlapping writes can't lose a track from the
     * index and a load can't observe the index mid-modify. The per-track `<id>.json` writes are
     * already isolated (distinct files); only the shared bookkeeping files need guarding.
     *
     * The monitor is keyed by the canonical directory path ([lockFor]) and shared process-wide, so
     * two distinct [TrackStore] instances pointing at the SAME dir (e.g. the extension's ride-finish
     * `add` and RaceScreen's import `addAll`) serialize against each other — a per-instance monitor
     * would not, and concurrent writes would corrupt the bookkeeping files.
     */
    private val indexLock: Any = lockFor(dir)

    /**
     * Serializes tidy passes (ride-end [tidyGroup] vs startup [sweep]) so two can't run at once and
     * double-archive. A SEPARATE monitor from [indexLock] (so the tidy read/meta-build phase doesn't
     * block matching), but still process-wide-per-dir (keyed by canonical path) so two [TrackStore]
     * instances over the same dir can't tidy concurrently — symmetric with [indexLock].
     */
    private val tidyLock: Any = tidyLockFor(dir)

    /** Default cap above which [sweep] skips (a degenerate library; incremental still cleans new rides). */
    private val sweepMaxDefault = 2000

    /**
     * Reads all stored track ids by listing the `<id>.json` files (excludes `index.json`,
     * `sourcekeys.json` and `processed.json`, which are bookkeeping files, not tracks).
     */
    fun allTrackIds(): List<String> {
        val files = dir.listFiles() ?: return emptyList()
        return files
            .filter(::isTrackFile)
            .map(::trackIdOf)
    }

    /**
     * The identity fields — id, [Source], sourceKey — of every stored (non-archived) track, parsed ONE
     * track at a time (same streaming idiom as [sweep]): peak memory is one [RecordedTrack], not the
     * library. A whole-library `List<RecordedTrack>` is ~230 MB at 1500 rides and OOMs a Karoo.
     * Unparseable files are skipped.
     */
    fun allTracksMeta(): List<TrackIdentity> = allTrackIds().mapNotNull { id ->
        loadTrack(id)?.let { TrackIdentity(id, it.source, it.sourceKey) }
    }

    /**
     * Streams every stored (non-archived) track through [action], parsing ONE at a time and letting each
     * be collected before the next is read — the whole-library pass that does NOT materialize the whole
     * library (see [allTracksMeta]). Unparseable files are skipped. Not the hot match path, which prunes
     * via the spatial index ([loadCandidates]/[rankedCandidateIdsFor]).
     */
    fun forEachTrack(checkCancel: () -> Unit = {}, action: (RecordedTrack) -> Unit) {
        for (id in allTrackIds()) {
            checkCancel()
            loadTrack(id)?.let(action)
        }
    }

    /**
     * SUBTRACTIVE rewrite of `sourcekeys.json`: removes [drop] from the keys in force RIGHT NOW, under
     * ONE [indexLock] hold, and returns whether the new set actually reads back. Used by the rebuild,
     * which must drop the keys of the tracks it archives (so their files re-decode) while keeping every
     * other key — deleting the file outright would let every live-recorded ride's FIT land a duplicate.
     *
     * Subtractive rather than "overwrite with the survivors the caller sampled earlier": a ride finishing
     * between that snapshot and this call is absent from the snapshot, so an overwrite would erase its
     * key, and its FIT would then land a PERMANENT twin ([selectArchivable] leaves twin groups of <= 3
     * alone forever). Reading and subtracting under the same lock hold closes that window.
     *
     * The Boolean matters because [atomicWriteText] deliberately PRESERVES the old file on an IO error and
     * reports nothing: a caller about to archive its whole library must be able to tell the reset did not
     * take, instead of archiving against a keys file that still dedups every re-decoded track away.
     *
     * That IO case is the only refusal. An absent or corrupt keys file is not one: it is a cache miss and
     * [sourceKeys] recomputes it from the library.
     */
    fun dropSourceKeys(drop: Set<String>): Boolean = synchronized(indexLock) {
        val current = sourceKeys()
        // An enumeration that could not vouch for itself must not be written back (it would erase what it
        // could not see), and a reset that did not write did not take. Both gaps are IO and transient, so
        // the next press retries — see recomputeSourceKeys.
        if (!current.complete) return@synchronized false
        val remaining = current.keys - drop
        writeSourceKeys(remaining)
        readSourceKeysFile() == remaining
    }

    /**
     * The source keys currently deduped against — the file when it parses, the library (live + archived)
     * when it does not. TEST SEAM: no production caller, hence `internal`; it is how the suites observe
     * the set that actually gates dedup rather than re-deriving it themselves.
     */
    internal fun knownSourceKeys(): Set<String> = synchronized(indexLock) { sourceKeys().keys }

    /**
     * Pays the index's LAZY one-time costs up front and repairs index/file drift. Call from service
     * startup (off Main) so neither cost lands on the first route match of a ride:
     *  1. [readPathCellSnapshot] runs the one-time legacy bbox→path-cell rebuild if still pending —
     *     on a freshly-imported library that rebuild parses every track and would otherwise block
     *     the first match for seconds under [indexLock].
     *  2. Any live `<id>.json` missing from the index — a crash between the track write and the
     *     index write in [save], or an [archive] whose file move failed — is re-indexed, so a
     *     recorded ride can never silently drop out of matching forever.
     * Returns the number of orphan files re-indexed.
     */
    fun prewarmAndReconcile(): Int = synchronized(indexLock) {
        val snapshot = readPathCellSnapshot()
        val indexed = HashSet<String>().apply { snapshot.values.forEach { addAll(it) } }
        val orphans = allTrackIds().filterNot { it in indexed }
        if (orphans.isEmpty()) return@synchronized 0
        // ONE index folds all orphans, snapshotted/written once — rebuilding the index per orphan
        // (updatedSnapshot in a loop) would be quadratic and could hold indexLock for seconds on the
        // first start after a split-brain heal brings hundreds of files across.
        val index = SpatialIndex(INDEX_PRECISION, snapshot)
        var repaired = 0
        for (id in orphans) {
            val track = loadTrack(id) ?: continue // unparseable → recovered by a future re-import
            val cells = index.cellsForPath(track.points.map { LatLng(it.lat, it.lng) })
            if (cells.isEmpty()) continue // < 2 points: legitimately unindexed (can't be a candidate)
            index.add(id, cells)
            repaired++
        }
        if (repaired > 0) {
            writeSnapshot(index.snapshot())
            Timber.i("KVP index: re-indexed %d orphan track file(s)", repaired)
        }
        repaired
    }

    /**
     * Ingests [track] with sourceKey-based de-duplication and returns whether it was stored.
     *
     * If [track] has a non-empty [RecordedTrack.sourceKey] that was already ingested, the track is
     * skipped (not saved) and `false` is returned — first writer wins. Otherwise the track is
     * [save]d; if its sourceKey is non-empty it is recorded in `sourcekeys.json` so future calls
     * with the same key are deduped. An empty sourceKey is never deduped but is still saved
     * (defensive for legacy tracks). `true` is returned when the track was stored.
     *
     * A duplicate may still ENRICH the stored twin's altitude ([tryUpgradeRecorded]); that is not a
     * store, so it still returns `false`. The ride-end caller reads `true` as "this track is now in
     * the library" and follows it with `tidyGroup`, which must never run for a track that was skipped.
     */
    fun add(track: RecordedTrack): Boolean {
        synchronized(indexLock) {
            val key = track.sourceKey
            val known = sourceKeys()
            if (key.isNotEmpty() && key in known.keys) {
                tryUpgradeRecorded(track)
                return false
            }

            // A failed write is NOT a store: returning true here would run the caller's tidyGroup
            // against a track that is not in the library, and the sourceKeys write below would dedup
            // every future re-decode of the same ride away.
            if (!save(track)) return false

            // Incomplete = the recompute could not enumerate the library (see recomputeSourceKeys).
            // Skip the write rather than persist a set that could be missing keys; this track's own
            // `<id>.json` was just written, so its key is recomputable on the next pass anyway.
            if (key.isNotEmpty() && known.complete) {
                writeSourceKeys(known.keys + key)
            }
            return true
        }
    }

    /**
     * sourceKey -> id of every stored RECORDED track. IDS ONLY: a whole-library
     * `Map<String, RecordedTrack>` is the ~230 MB allocation [allTracksMeta] exists to avoid.
     */
    private fun recordedIdsByKey(): Map<String, String> = allTracksMeta().asSequence()
        .filter { it.source == Source.RECORDED && it.sourceKey.isNotEmpty() }
        .associate { it.sourceKey to it.id }

    /** Fill missing altitude on the live recording when a matching FIT arrives. */
    private fun tryUpgradeRecorded(incoming: RecordedTrack, lookup: Map<String, String>? = null): Boolean {
        if (incoming.source == Source.RECORDED || incoming.sourceKey.isEmpty()) return false
        // A MISS on a complete key->id map is a definitive "no twin to enrich". Falling back to a
        // library scan here (an elvis on `lookup?.get(...)`) makes the COMMON case — a duplicate whose
        // twin is itself imported, or whose recorded twin was archived — cost a full decode per track,
        // i.e. the O(n^2) under indexLock that the bulk sink exists to remove.
        val recordedId = (lookup ?: recordedIdsByKey())[incoming.sourceKey] ?: return false
        // Read the target NOW rather than from a cached object: tidyGroup/archive take tidyLock, not
        // indexLock, so a ride finishing mid-import can archive this id between two chunks. Writing a
        // cached copy back would resurrect it into the live dir, un-indexed.
        val recorded = loadTrack(recordedId) ?: return false
        val samples = incoming.points.filter { it.eleM?.isFinite() == true }
        if (samples.size < 2) return false
        val points = recorded.points.toMutableList()
        var sampleIndex = 0
        for (i in points.indices) {
            val point = points[i]
            if (point.eleM != null) continue
            while (sampleIndex < samples.lastIndex && samples[sampleIndex + 1].distanceM < point.distanceM) sampleIndex++
            val before = samples[sampleIndex]
            val after = samples.getOrNull(sampleIndex + 1) ?: continue
            val span = after.distanceM - before.distanceM
            if (span <= 0.0 || span > TrackSamples.DROPOUT_GAP_M) continue
            if (point.distanceM !in before.distanceM..after.distanceM) continue
            points[i] = point.copy(eleM = before.eleM!! + (after.eleM!! - before.eleM) *
                ((point.distanceM - before.distanceM) / span))
        }
        if (points == recorded.points) return false
        // fsync=false for the same reason as the bulk write below: the enrichment is recomputable from
        // the same FIT on the next import, and this runs once per duplicate over a whole library.
        if (!atomicWriteText(
                File(dir, recorded.id + JSON_SUFFIX),
                jsonForStorage.encodeToString(recorded.copy(points = points)),
                fsync = false,
            )
        ) {
            Timber.w("KVP recording: altitude enrichment failed for ${recorded.id}")
            return false
        }
        Timber.i("KVP recording: enriched altitude from imported FIT for ${recorded.id}")
        return true
    }

    /**
     * Batch insert. Reads index.json/sourcekeys.json once, folds all non-duplicate tracks into a
     * single SpatialIndex and one source-key set, then writes both files once. O(n) IO/CPU vs add()'s
     * O(n^2) when importing many tracks. Dedups within the batch AND against already-known keys
     * (first occurrence of a key wins). Returns the number of tracks actually stored.
     */
    fun addAll(tracks: List<RecordedTrack>): Int {
        if (tracks.isEmpty()) return 0
        ensureDir()
        return synchronized(indexLock) {
            val seed = sourceKeys()
            val known = seed.keys.toMutableSet()
            // Build on the MIGRATED snapshot (see save()): readPathCellSnapshot() does the one-time
            // legacy bbox→path-cell rebuild + marker if needed, so a batch import before the first
            // candidate read migrates the legacy index first instead of folding onto (and pinning) it.
            val index = SpatialIndex(INDEX_PRECISION, readPathCellSnapshot())
            var added = 0
            for (t in tracks) {
                if (t.sourceKey.isNotEmpty() && t.sourceKey in known) {
                    tryUpgradeRecorded(t)
                    continue
                }
                // Bulk import: skip the per-track fsync (a fsync storm over N files). Each track json is
                // re-importable from its FitFiles/GPX source, so a torn one after power loss is recovered
                // on the next scan; the durability-critical bookkeeping (index + sourcekeys, written once
                // below) is still fsynced.
                if (!atomicWriteText(File(dir, t.id + JSON_SUFFIX), jsonForStorage.encodeToString(t), fsync = false)) {
                    // Not stored: skip the index fold, the key and the count. The comment above is about
                    // a POWER-LOSS tear (recoverable on the next scan because no bookkeeping ran); this
                    // branch is an IO error that DID return, so the bookkeeping would run and lie.
                    Timber.w("KVP store: bulk write failed for %s; not counted", t.id)
                    continue
                }
                val cells = index.cellsForPath(t.points.map { LatLng(it.lat, it.lng) })
                if (cells.isNotEmpty()) index.add(t.id, cells)
                if (t.sourceKey.isNotEmpty()) known.add(t.sourceKey)
                added++
            }
            writeSnapshot(index.snapshot())
            if (seed.complete) writeSourceKeys(known) // see add(): never persist a set we can't vouch for
            added
        }
    }

    /** Opens a bulk-import sink that keeps the index + known keys IN MEMORY across many chunks and
     *  persists the aggregate bookkeeping ONCE at [BulkSink.commit], instead of re-reading/rewriting
     *  index.json + sourcekeys.json per chunk (the old O(n^2) at 1200 rides). Each `<id>.json` is
     *  still written per chunk, so a mid-import Cancel keeps flushed tracks; a hard kill leaves a
     *  stale index that prewarmAndReconcile() rebuilds at next startup. */
    fun openBulkSink(): BulkSink { ensureDir(); return BulkSink() }

    inner class BulkSink internal constructor() {
        // `known` is seeded from disk once (for in-batch dedup against already-ingested keys) and
        // held for the whole import — same as before.
        //
        // `additions` is NOT seeded from disk. It accumulates ONLY the cells THIS sink adds during
        // this import. Seeding it from disk (the old behaviour) made it a stale whole-library seed
        // that commit() unioned back onto the current disk snapshot — which correctly preserved a
        // concurrent add() (present in the fresh disk read) but WRONGLY resurrected a track that a
        // concurrent archive()/tidyGroup removed mid-import (still present in the stale seed, so the
        // union re-added it even though the current disk snapshot — and the archived <id>.json's new
        // location — say it's gone). Starting `additions` empty and unioning only IT onto a fresh
        // disk read at commit time preserves a concurrent add (it's on disk) while honoring a
        // concurrent archive's removal (the removed id was never in `additions` to begin with).
        //
        // readPathCellSnapshot() is still called once here, under indexLock, purely for its one-time
        // legacy bbox->path-cell migration SIDE EFFECT (writes the `.pathcells` marker + a migrated
        // index.json on a legacy store) — its return value is intentionally discarded, NOT used to
        // seed the merge base.
        //
        // The seed goes through sourceKeys(), so a corrupt/absent keys file is recomputed from the
        // library: reading it as the empty set makes this sink store a live-recorded ride's own `.fit`
        // as a PERMANENT twin during the import itself — before commit() gets anywhere near the file.
        private val known = synchronized(indexLock) { sourceKeys().keys.toMutableSet() }
        var lastEnrichedCount: Int = 0
            private set

        /** Ids from the LAST [addAll] whose `<id>.json` write failed, so the caller can refuse to
         *  ledger those files or advance its scan watermark past them. Same per-call out-param idiom
         *  as [lastEnrichedCount]; reset at the top of every [addAll]. */
        private val failedIds = mutableSetOf<String>()
        val lastFailedIds: Set<String> get() = failedIds.toSet() // copy: the backing set is cleared per call

        /** The tracks the LAST [addAll] newly stored; same per-call idiom as [lastFailedIds]. */
        private val addedTracks = mutableListOf<RecordedTrack>()
        val lastAdded: List<RecordedTrack> get() = addedTracks.toList()

        private var recordedByKey: Map<String, String>? = null

        private fun recordedLookup(): Map<String, String> =
            recordedByKey ?: recordedIdsByKey().also { recordedByKey = it }
        private val additions = synchronized(indexLock) {
            readPathCellSnapshot() // one-time legacy-migration side effect only; result unused.
            SpatialIndex(INDEX_PRECISION, emptyMap())
        }

        /** Write each new track's <id>.json and fold it into the in-memory additions-only index +
         *  known keys. No aggregate bookkeeping IO here. Returns the count newly stored (dedup within
         *  batch + against known). */
        fun addAll(tracks: List<RecordedTrack>): Int {
            lastEnrichedCount = 0
            failedIds.clear()
            addedTracks.clear()
            if (tracks.isEmpty()) return 0
            synchronized(indexLock) {
                // Pick up keys written by a concurrent live recorder between chunks.
                known += sourceKeys().keys
                for (t in tracks) {
                    if (t.sourceKey.isNotEmpty() && t.sourceKey in known) {
                        if (tryUpgradeRecorded(t, recordedLookup())) lastEnrichedCount++
                        continue
                    }
                    if (!atomicWriteText(File(dir, t.id + JSON_SUFFIX), jsonForStorage.encodeToString(t), fsync = false)) {
                        // See the legacy addAll: an IO error that RETURNED is not the recoverable
                        // power-loss tear. Report the id so the importer neither ledgers this file nor
                        // advances lastScan past it — otherwise the ride is lost with no way to retry.
                        Timber.w("KVP store: bulk write failed for %s; not counted", t.id)
                        failedIds.add(t.id)
                        continue
                    }
                    val cells = additions.cellsForPath(t.points.map { LatLng(it.lat, it.lng) })
                    if (cells.isNotEmpty()) additions.add(t.id, cells)
                    if (t.sourceKey.isNotEmpty()) known.add(t.sourceKey)
                    if (t.source == Source.RECORDED && t.sourceKey.isNotEmpty()) {
                        recordedByKey = (recordedByKey ?: emptyMap()) + (t.sourceKey to t.id)
                    }
                    addedTracks += t
                }
            }
            return addedTracks.size
        }

        /** Persist the accumulated index + sourcekeys once (fsynced), UNION-MERGED onto the CURRENT
         *  on-disk state rather than overwritten from a stale whole-library seed. Reading the RAW
         *  on-disk snapshot ([readSnapshot], not [readPathCellSnapshot] — migration already ran once
         *  at open, so commit must not re-trigger that rebuild) fresh at commit time and unioning ONLY
         *  this sink's own [additions] onto it means: a concurrent [add] (e.g. a ride finishing
         *  mid-import) is preserved because it's already in that fresh disk read; a concurrent
         *  [archive]/[tidyGroup] removal is honored because the archived id was never added to
         *  [additions] in the first place — so the union can't resurrect it. `sourcekeys.json` is
         *  still unioned (archive() intentionally never removes source keys, so no equivalent
         *  resurrection risk there). Idempotent: a second commit unions the same [additions] onto disk
         *  again, same result. */
        fun commit() = synchronized(indexLock) {
            val merged = SpatialIndex(INDEX_PRECISION, readSnapshot()).apply { addAll(additions.snapshot()) }
            writeSnapshot(merged.snapshot())
            // sourceKeys(), NOT a lenient read: commit() runs in the importer's `finally` on EVERY run,
            // including one that stored nothing, so a lenient "corrupt → empty" read here is what turns a
            // corrupt keys file into a valid one with every RECORDED key erased. See add()/sourceKeys().
            val current = sourceKeys()
            if (current.complete) writeSourceKeys(current.keys + known)
        }
    }

    /**
     * Archive (do not delete) the given tracks: under [indexLock], FIRST rewrite `index.json` with the
     * ids removed (from the RAW [readSnapshot], so no path-cell rebuild runs under the lock), THEN move
     * each `<id>.json` into [ARCHIVE_SUBDIR]. Index-first ordering is crash-safe: a crash after the
     * index write but before a move leaves an un-indexed *live* file (excluded from matching, re-archived
     * by the next tidy) rather than a permanent stale index entry. `sourcekeys.json` is left untouched:
     * a keyed track's sourceKey stays known (a re-scan won't re-add it); a manual move-back is intentional
     * recovery. Returns the number of files actually moved.
     */
    fun archive(ids: Collection<String>): Int {
        if (ids.isEmpty()) return 0
        val idSet = ids.toHashSet()
        return synchronized(indexLock) {
            val cleaned = readSnapshot()
                .mapValues { (_, v) -> v - idSet }
                .filterValues { it.isNotEmpty() }
            writeSnapshot(cleaned)
            val archiveDir = File(dir, ARCHIVE_SUBDIR)
            archiveDir.mkdirs()
            if (!archiveDir.isDirectory) {
                // The index was already cleaned of these ids (still safe — they drop out of matching),
                // but the files can't be moved. Surface it: a silent no-op archive is hard to diagnose
                // on a device that power-cycles daily.
                Timber.w("KVP tidy: archive dir unavailable at %s; files not moved", archiveDir.path)
                return@synchronized 0
            }
            var moved = 0
            for (id in idSet) {
                val src = File(dir, id + JSON_SUFFIX)
                if (src.isFile && src.renameTo(File(archiveDir, id + JSON_SUFFIX))) moved++
            }
            moved
        }
    }

    /**
     * Incremental cleanup after a new ride is saved: evaluate ONLY the new ride's twin group. Find
     * coarse candidates from the precision-6 index (the new track is already indexed by [add]), build
     * [TrackMeta] for that handful, run [selectArchivable], and [archive] the losers. The just-saved
     * ride is always the most recent → always a survivor. Serialized by [tidyLock]. Returns the count
     * archived.
     */
    fun tidyGroup(newTrack: RecordedTrack, lockWaitMs: Long = -1): Int = synchronized(tidyLock) {
        val t0 = System.nanoTime()
        val heap0 = heapUsedMb()
        val coarseCells = SpatialIndex(INDEX_PRECISION)
            .cellsForPath(newTrack.points.map { LatLng(it.lat, it.lng) })
        val candidateIds = synchronized(indexLock) {
            val snap = readSnapshot()
            coarseCells.flatMapTo(HashSet()) { snap[it] ?: emptySet() }
        } + newTrack.id
        val metas = candidateIds.mapNotNull { id -> loadTrack(id)?.let { trackMetaOf(it) } }
        val toArchive = selectArchivable(metas)
        archive(toArchive)
        Timber.i(
            "KVP lib: tidyGroup cand=%d archived=%d wait=%dms work=%dms heap=%d->%d/%dMB",
            candidateIds.size, toArchive.size, lockWaitMs, (System.nanoTime() - t0) / 1_000_000,
            heap0, heapUsedMb(), heapMaxMb(),
        )
        toArchive.size
    }

    /**
     * One-time backlog pass over the WHOLE active library: stream-build [TrackMeta] for every active
     * track (small peak memory — one [RecordedTrack] parsed at a time), run [selectArchivable] over all
     * (group-correct), [archive] the result. Serialized by [tidyLock].
     *
     * Returns the number of tracks actually MOVED, or **null when the pass was skipped** because the
     * library exceeds [maxTracks] (a degenerate library; ride-end [tidyGroup] still cleans new rides).
     * The caller must be able to tell those apart: a skip that reads as "completed, archived 0" would
     * let the one-shot upgrade sweep stamp itself done on exactly the libraries it never examined.
     */
    fun sweep(
        maxTracks: Int = sweepMaxDefault,
        checkCancel: () -> Unit = {},
        label: String = "sweep",
    ): Int? = synchronized(tidyLock) {
        val t0 = System.nanoTime()
        val heap0 = heapUsedMb()
        val ids = allTrackIds()
        if (ids.size > maxTracks) {
            Timber.i("KVP tidy: sweep skipped (%d tracks > cap %d)", ids.size, maxTracks)
            return@synchronized null
        }
        val metas = ids.mapNotNull { id ->
            checkCancel()
            loadTrack(id)?.let { trackMetaOf(it, checkCancel) }
        }
        // archive()'s return, not toArchive.size: report what moved, not what we intended to move.
        archive(selectArchivable(metas)).also { archived ->
            Timber.i(
                "KVP lib: %s examined=%d archived=%d %dms heap=%d->%d/%dMB",
                label, ids.size, archived, (System.nanoTime() - t0) / 1_000_000, heap0, heapUsedMb(), heapMaxMb(),
            )
        }
    }

    /**
     * Writes `<id>.json` for [track] and folds its PATH cells into `index.json`.
     *
     * The track is registered against the cells its path actually passes through
     * ([SpatialIndex.cellsForPath]), NOT its rectangular bounding box, so pruning and overlap ranking
     * reflect real route overlap. A track with fewer than two points yields no path cells; its file
     * is still written (so it round-trips) but it is not indexed — it can never be a spatial
     * candidate (same as the old null-bbox case).
     */
    fun save(track: RecordedTrack): Boolean {
        ensureDir()

        // atomicWriteText PRESERVES the previous file on an IO error and reports it ONLY through this
        // Boolean. Discarding it indexed a track whose `<id>.json` does not exist — see add()/addAll,
        // where the same discard also keyed it in sourcekeys.json so the dedup skipped it forever.
        if (!atomicWriteText(File(dir, track.id + JSON_SUFFIX), jsonForStorage.encodeToString(track))) {
            Timber.w("KVP store: write failed for %s; not indexing it", track.id)
            return false
        }

        val cells = SpatialIndex(INDEX_PRECISION).cellsForPath(track.points.map { LatLng(it.lat, it.lng) })
        if (cells.isEmpty()) return true
        // Read-modify-write of the shared index must be atomic against concurrent saves/loads.
        synchronized(indexLock) {
            // Build on the MIGRATED snapshot, not the raw one: readPathCellSnapshot() performs the
            // one-time legacy bbox→path-cell rebuild (and writes the marker) if needed BEFORE we fold
            // in the new track. Otherwise a save before the first candidate read would fold onto the
            // legacy bbox index and leave the marker in place, pre-empting the rebuild forever.
            val newSnapshot = updatedSnapshot(readPathCellSnapshot(), track.id, cells, INDEX_PRECISION)
            writeSnapshot(newSnapshot)
        }
        return true
    }

    /**
     * Returns the parsed tracks whose recorded bbox could overlap [routeBBox], loading only the
     * candidate `<id>.json` files. Tracks whose file is missing or unparseable are skipped.
     */
    fun loadCandidates(routeBBox: BBox): List<RecordedTrack> {
        // Snapshot the (path-cell, migrated) index under the lock so we never read it mid-modify.
        val ids = synchronized(indexLock) { candidateIds(readPathCellSnapshot(), routeBBox, INDEX_PRECISION) }
        return loadByIds(ids)
    }

    /**
     * Up to [maxTracks] stored-track ids whose path cells overlap [routeBBox], RANKED by route
     * overlap, WITHOUT parsing any track file. ONE snapshot serves both consumers: the corridor
     * re-seed gate diffs the id set, and [loadByIds] parses exactly these ids — taking the ranking
     * twice could straddle a concurrent write and diff against a set that was never loaded.
     *
     * "Race your own on THIS route" wants the tracks that cover the most of the route — not the most
     * recent ones. Using the spatial index snapshot we score each candidate by how many of the
     * route's cells it appears in (its overlap with the route), rank by that score, and take the top
     * [maxTracks], so only THEN are those files opened. This avoids parsing all candidates before the
     * matcher's own cap (which used recency, the wrong cap here) and stops the relevant old ride from
     * being silently dropped by a recency cut.
     */
    fun rankedCandidateIdsFor(routeBBox: BBox, maxTracks: Int): List<String> =
        // Snapshot the (path-cell, migrated) index under the lock so we never read it mid-modify.
        synchronized(indexLock) { rankCandidateIds(readPathCellSnapshot(), routeBBox, INDEX_PRECISION, maxTracks) }

    /** Loads + parses the `<id>.json` files for [ids]; missing/unparseable files are skipped. */
    internal fun loadByIds(ids: Iterable<String>): List<RecordedTrack> =
        ids.mapNotNull { id ->
            val f = File(dir, id + JSON_SUFFIX)
            if (!f.isFile) return@mapNotNull null
            runCatching { jsonWithUnknownKeys.decodeFromString<RecordedTrack>(f.readText()) }
                .getOrNull()
        }

    /** Loads + parses one `<id>.json`; null if missing/unparseable. */
    private fun loadTrack(id: String): RecordedTrack? = loadByIds(listOf(id)).firstOrNull()

    // --- file helpers -------------------------------------------------------

    private fun ensureDir() {
        if (!dir.exists()) dir.mkdirs()
    }

    /**
     * Returns the spatial-index snapshot guaranteed to be PATH-CELL based, performing a one-time,
     * lazy migration if needed. MUST be called under [indexLock] (both candidate-read callers hold
     * it), so the rebuild runs at most once even under concurrent loads.
     *
     * The persisted `index.json` may have been written by an older build that registered tracks by
     * their rectangular bounding box. The presence of [INDEX_PATHCELLS_MARKER] records that the index
     * is already path-cell based. If the marker is absent, every `<id>.json` is re-read, its path
     * cells computed via [SpatialIndex.cellsForPath], a fresh snapshot built and written, and the
     * marker created — after which subsequent reads skip straight to [readSnapshot].
     *
     * This re-parses all tracks once, off-Main: the only callers ([loadCandidates] /
     * [rankedCandidateIdsFor]) run on `Dispatchers.Default`/`IO` (route load / matcher), never on Main.
     */
    private fun readPathCellSnapshot(): Map<String, Set<String>> {
        val marker = File(dir, INDEX_PATHCELLS_MARKER)
        if (marker.isFile) return readSnapshot()

        // Marker absent → rebuild from path cells (once, under the lock the callers already hold).
        val index = SpatialIndex(INDEX_PRECISION)
        var n = 0
        for (id in allTrackIds()) {
            val f = File(dir, id + JSON_SUFFIX)
            if (!f.isFile) continue
            val track = runCatching { jsonWithUnknownKeys.decodeFromString<RecordedTrack>(f.readText()) }
                .getOrNull() ?: continue
            val cells = index.cellsForPath(track.points.map { LatLng(it.lat, it.lng) })
            if (cells.isNotEmpty()) index.add(track.id, cells)
            n++
        }
        val rebuilt = index.snapshot()
        writeSnapshot(rebuilt)
        ensureDir()
        runCatching { marker.writeText("1") }
            .onFailure { Timber.w(it, "failed to write path-cells marker; rebuild may repeat") }
        Timber.i("rebuilt spatial index with path cells for %d tracks", n)
        return rebuilt
    }

    private fun readSnapshot(): Map<String, Set<String>> {
        val f = File(dir, INDEX_FILE)
        // An absent index is a normal cold-start state → empty, no log.
        if (!f.isFile) return emptyMap()
        return runCatching {
            jsonWithUnknownKeys.decodeFromString<Map<String, Set<String>>>(f.readText())
        }.getOrElse { e ->
            // A PRESENT-but-unparseable index is a corruption (e.g. a torn write or disk damage).
            // Treating it silently as empty would drop every candidate; surface it instead.
            Timber.w(e, "index.json present but failed to parse; treating as empty (corrupt index?)")
            emptyMap()
        }
    }

    private fun writeSnapshot(snapshot: Map<String, Set<String>>) {
        ensureDir()
        atomicWriteText(File(dir, INDEX_FILE), jsonForStorage.encodeToString(snapshot))
    }

    /**
     * The source keys in force, plus whether that set may be written back.
     *
     * `sourcekeys.json` is a derived CACHE — every key in it is the `sourceKey` of a stored track — so
     * ABSENT and CORRUPT mean the same thing: recompute from the library. That single rule replaces the
     * whole corruption/recovery/refusal machinery this file used to carry, and closes the older hole
     * where a MISSING file over a full library read as a cold start and twinned every ride.
     *
     * [SourceKeys.complete] gates PERSISTENCE, never FUNCTION: the set is deduped against however it was
     * obtained, and only written back when the enumeration could vouch for itself — so an incomplete
     * recompute can never erase anything.
     *
     * Every reader/writer of the state goes through here ([add], [addAll], [BulkSink], [dropSourceKeys],
     * [knownSourceKeys]), so there is exactly one read of it.
     */
    private fun sourceKeys(): SourceKeys =
        readSourceKeysFile()?.let { SourceKeys(it, complete = true) } ?: recomputeSourceKeys()

    private class SourceKeys(val keys: Set<String>, val complete: Boolean)

    /** The cache as it stands on disk, or null when it is absent or unparseable — the same thing to
     *  every caller, which is the whole point (see [sourceKeys]). */
    private fun readSourceKeysFile(): Set<String>? {
        val f = File(dir, SOURCEKEYS_FILE)
        if (!f.isFile) return null
        return runCatching {
            jsonWithUnknownKeys.decodeFromString<Set<String>>(f.readText())
        }.getOrElse { e ->
            Timber.w(e, "sourcekeys.json unparseable; recomputing it from the library")
            null
        }
    }

    /**
     * Recomputes the key set off the library itself: the `sourceKey` of every stored track, LIVE **and**
     * ARCHIVED. [ARCHIVE_SUBDIR] is walked because [archive] deliberately LEAVES an archived track's key
     * in the file ("a re-scan won't re-add it" — its own doc), so a recompute blind to it would write
     * back a set with every archived ride's key erased and the next scan would RESURRECT those rides as
     * live tracks, undoing an auto-clean that does not re-apply ([sweep] is one-shot per install).
     *
     * [SourceKeys.complete] is false only for a gap that could be HIDING a key: a directory that exists
     * but will not list (`listFiles()` null — NOT the same as an absent or empty one, which hides
     * nothing), or a file that could not be READ. A file that reads but does not DECODE is not a gap: it
     * is not a track (invisible to [allTracksMeta], to matching and to tidy), it holds no recoverable
     * key, and its ride comes back by re-importing its source file. Blocking on one is what used to
     * freeze the store — an undecodable file in `archive/` can never be repaired, so nothing could ever
     * be written again.
     *
     * Costs one streamed pass over live + archived tracks (one parsed at a time), and only on a cache
     * miss: the healthy path never reaches here.
     */
    private fun recomputeSourceKeys(): SourceKeys {
        val keys = HashSet<String>()
        var complete = true
        for (d in listOf(dir, File(dir, ARCHIVE_SUBDIR))) {
            val files = d.listFiles()
            if (files == null) {
                if (d.isDirectory) { // exists but unreadable — a whole leg of the enumeration missing
                    complete = false
                    Timber.w("sourcekeys: %s will not list; the recomputed set will not be persisted", d.path)
                }
                continue
            }
            for (f in files) {
                if (!isTrackFile(f)) continue
                val text = runCatching { f.readText() }.getOrNull()
                if (text == null) {
                    complete = false
                    Timber.w("sourcekeys: could not read %s; the recomputed set will not be persisted", f.name)
                    continue
                }
                val key = runCatching { jsonWithUnknownKeys.decodeFromString<RecordedTrack>(text).sourceKey }
                    .getOrElse { e ->
                        // Malformed content = not a track, so no key and nothing to vouch for. Anything
                        // else (an OOM on a huge file, say) leaves us unable to say what key it holds.
                        if (e !is IllegalArgumentException) { // SerializationException extends it
                            complete = false
                            Timber.w(e, "sourcekeys: could not decode %s; the set will not be persisted", f.name)
                        }
                        null
                    }
                if (!key.isNullOrEmpty()) keys += key
            }
        }
        return SourceKeys(keys, complete)
    }

    private fun writeSourceKeys(keys: Set<String>) {
        ensureDir()
        atomicWriteText(File(dir, SOURCEKEYS_FILE), jsonForStorage.encodeToString(keys))
    }

    companion object {
        /**
         * Process-wide locks keyed by canonical directory path so all [TrackStore] instances over
         * the same dir share one monitor. Without this, per-instance monitors would let concurrent
         * writers (extension `add` + RaceScreen `addAll`) corrupt the shared bookkeeping files.
         */
        private val dirLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

        private fun lockFor(dir: File): Any {
            val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            return dirLocks.computeIfAbsent(key) { Any() }
        }

        /** Process-wide tidy locks, keyed by canonical dir path (separate monitor from [dirLocks]). */
        private val dirTidyLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

        private fun tidyLockFor(dir: File): Any {
            val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            return dirTidyLocks.computeIfAbsent(key) { Any() }
        }

        private const val JSON_SUFFIX = ".json"
        private const val INDEX_FILE = "index.json"

        /** Stores the serialized `Set<String>` of source keys ingested via [add] (dedup state). */
        private const val SOURCEKEYS_FILE = "sourcekeys.json"

        /**
         * The import's processed-file ledger, written into the SAME dir by `HistoryImportRunner`.
         * Listed here only so [allTrackIds] can skip it: `MainActivity`'s "stored rides" count is
         * `allTrackIds().size`, and that is the number a rider reads to check whether a rebuild
         * brought their rides back — it must not be one too high for the life of the install.
         */
        private const val LEDGER_FILE = "processed.json"

        /**
         * Files in [dir] that are bookkeeping, not `<id>.json` tracks. [GradePaceStore.FILE_NAME] is
         * written into this SAME dir by `HistoryImportRunner` after any import that stored anything —
         * so leaving it out made "stored rides" read one too high from the first successful import
         * onward, exactly when the rider is counting to check a rebuild lost nothing. The grade model's
         * per-file fold cache ([GradePaceStore.FOLDS_FILE_NAME]) lives there too.
         */
        private val BOOKKEEPING_FILES =
            setOf(
                INDEX_FILE, SOURCEKEYS_FILE, LEDGER_FILE, ReplayFits.FILE_NAME,
                GradePaceStore.FILE_NAME, GradePaceStore.FOLDS_FILE_NAME,
            )

        /** Is [f] an `<id>.json` track (live or archived), not a bookkeeping file? */
        internal fun isTrackFile(f: File): Boolean =
            f.isFile && f.name.endsWith(JSON_SUFFIX) && f.name !in BOOKKEEPING_FILES

        /** The track id of a file accepted by [isTrackFile]. */
        internal fun trackIdOf(f: File): String = f.name.removeSuffix(JSON_SUFFIX)

        /** Subdirectory holding archived (pruned) tracks; excluded from listing/index/matching. */
        const val ARCHIVE_SUBDIR = "archive"

        /**
         * Marker file whose presence records that `index.json` is PATH-CELL based (not the legacy
         * bbox-cell layout). Absent → [readPathCellSnapshot] performs the one-time rebuild.
         */
        const val INDEX_PATHCELLS_MARKER = ".pathcells"

        /** Geohash precision for the on-disk index. Matches [SpatialIndex]'s default (≈ 1.2 km cells). */
        const val INDEX_PRECISION: Int = 6

        /**
         * Pure: folds [trackId]/[bbox] into [snapshot], returning a new snapshot. Rebuilds a
         * [SpatialIndex] from [snapshot], adds the track, and snapshots it back — no filesystem.
         */
        fun updatedSnapshot(
            snapshot: Map<String, Set<String>>,
            trackId: String,
            bbox: BBox,
            precision: Int = INDEX_PRECISION,
        ): Map<String, Set<String>> {
            val index = SpatialIndex(precision, snapshot)
            index.add(trackId, bbox)
            return index.snapshot()
        }

        /**
         * Pure: folds [trackId] registered against the precomputed [cells] (e.g. from
         * [SpatialIndex.cellsForPath]) into [snapshot], returning a new snapshot — no filesystem.
         */
        fun updatedSnapshot(
            snapshot: Map<String, Set<String>>,
            trackId: String,
            cells: Set<String>,
            precision: Int = INDEX_PRECISION,
        ): Map<String, Set<String>> {
            val index = SpatialIndex(precision, snapshot)
            index.add(trackId, cells)
            return index.snapshot()
        }

        /**
         * Pure: candidate track ids whose cells in [snapshot] overlap [routeBBox] — no filesystem.
         */
        fun candidateIds(
            snapshot: Map<String, Set<String>>,
            routeBBox: BBox,
            precision: Int = INDEX_PRECISION,
        ): Set<String> = SpatialIndex(precision, snapshot).candidates(routeBBox)

        /**
         * Pure: candidate track ids RANKED by route overlap, capped at [maxTracks] — no filesystem.
         *
         * The overlap score for a track is the number of the ROUTE's geohash cells in which that
         * track appears (from [snapshot]). A track that ran the whole route shares many cells; a
         * track that only clipped a corner shares few; a track outside the route shares none and is
         * excluded entirely. Ranking is descending by overlap score, tie-broken deterministically by
         * track id (ascending) so the result is stable and reproducible for tests. Returns at most
         * [maxTracks] ids (the whole ranked list when [maxTracks] is non-positive — defensive).
         */
        fun rankCandidateIds(
            snapshot: Map<String, Set<String>>,
            routeBBox: BBox,
            precision: Int = INDEX_PRECISION,
            maxTracks: Int,
        ): List<String> {
            // The route's cells. Reuse SpatialIndex's cell geometry so ranking and candidate
            // selection agree exactly on what "the route's cells" are.
            val routeCells = SpatialIndex(precision).cellsFor(routeBBox)
            // Tally, per track id, how many route cells it appears in (overlap score).
            val overlap = HashMap<String, Int>()
            for (cell in routeCells) {
                val ids = snapshot[cell] ?: continue
                for (id in ids) overlap[id] = (overlap[id] ?: 0) + 1
            }
            // Score-descending, then id-ascending for a deterministic, stable order.
            val ranked = overlap.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }
            return if (maxTracks > 0) ranked.take(maxTracks) else ranked
        }
    }
}
