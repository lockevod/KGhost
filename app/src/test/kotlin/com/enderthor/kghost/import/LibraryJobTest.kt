package com.enderthor.kghost.import_

import com.enderthor.kghost.data.KGhostConfig
import com.enderthor.kghost.data.reconcileOwed
import com.enderthor.kghost.engine.GradePace
import com.enderthor.kghost.geo.GradePaceStore
import com.enderthor.kghost.geo.RecordedTrack
import com.enderthor.kghost.geo.Source
import com.enderthor.kghost.geo.TrackPointDto
import com.enderthor.kghost.geo.TrackStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Temp-dir library + a config held in a [MutableStateFlow]; shared by the job and runner tests. */
internal class LibraryFixture(root: File) {
    val tracksDir = File(root, "tracks").apply { mkdirs() }
    val fitDir = File(root, "fitfiles").apply { mkdirs() }
    val importDir = File(root, "import").apply { mkdirs() }
    val cfg = MutableStateFlow(KGhostConfig())
    var updateOk = true
    var decodes = 0

    fun ride(name: String, ele: Boolean = false, source: Source = Source.FITFILES_SCAN) = RecordedTrack(
        id = name,
        startedAtEpoch = 1_000_000L + name.filter(Char::isDigit).ifEmpty { "0" }.toLong() * 10_000L,
        points = listOf(
            TrackPointDto(0.0, 0.0, 0.0, 0.0, if (ele) 100.0 else null),
            TrackPointDto(0.0004, 0.0, 50.0, 10.0, if (ele) 101.0 else null),
            TrackPointDto(0.0009, 0.0, 100.0, 20.0, if (ele) 102.0 else null),
        ),
        sourceKey = "k-$name",
        source = source,
    )

    fun fits(n: Int, prefix: String = "r", from: Int = 1) =
        (from until from + n).map { File(fitDir, "$prefix$it.fit").apply { writeText("x") } }

    fun deps(
        decode: (File) -> RecordedTrack? = { f -> ride(f.nameWithoutExtension) },
        lastScanProvider: () -> Long = { 0L },
        lastScanSetter: suspend (Long) -> Unit = {},
        config: suspend () -> KGhostConfig = { cfg.value },
        sweep: (() -> Unit) -> Int? = { c -> TrackStore(tracksDir).sweep(checkCancel = c) },
    ) = LibraryDeps(
        tracksDir = tracksDir,
        fitFilesDir = fitDir,
        importDir = importDir,
        config = config,
        updateConfig = { t -> if (updateOk) { cfg.update(t); true } else false },
        newImporter = { onStored ->
            HistoryImporter(
                fitFilesDir = fitDir,
                importDir = importDir,
                trackStore = TrackStore(tracksDir),
                decimate = { it },
                fitDecode = { f, _ -> decodes++; decode(f) },
                gpxParse = { null },
                lastScanProvider = lastScanProvider,
                lastScanSetter = lastScanSetter,
                processedLedgerFile = File(tracksDir, "processed.json"),
                onStored = onStored,
            )
        },
        sweep = sweep,
    )
}

class LibraryJobTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun fixture() = LibraryFixture(tmp.newFolder())

    private suspend fun run(deps: LibraryDeps, auto: Boolean = false) = runCatching {
        runLibraryJob(deps, auto = auto, onlyNew = false) {}
    }

    @Test fun `work sets both debts before decoding`() = runTest {
        val fx = fixture()
        fx.fits(1)
        val r = run(fx.deps(decode = { throw CancellationException("cut before any decode finished") }))
        assertTrue(r.exceptionOrNull() is CancellationException)
        assertTrue(fx.cfg.value.gradeModelDirty)
        assertTrue(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a debt that fails to persist aborts before decoding`() = runTest {
        val fx = fixture()
        fx.fits(1)
        fx.updateOk = false
        val r = run(fx.deps())
        assertTrue(r.exceptionOrNull() is IllegalStateException)
        assertEquals(0, fx.decodes)
    }

    @Test fun `an enrich-only run still owes the model`() = runTest {
        val fx = fixture()
        TrackStore(fx.tracksDir).add(fx.ride("r1", ele = false, source = Source.RECORDED).copy(id = "live1"))
        fx.fits(1)
        var last: ImportProgress? = null
        val r = runCatching {
            runLibraryJob(
                fx.deps(decode = { fx.ride("r1", ele = true) }, config = { throw CancellationException("cut before discharge") }),
                auto = false, onlyNew = false,
            ) { last = it }
        }
        assertTrue(r.exceptionOrNull() is CancellationException)
        assertEquals("fixture must enrich, not add", 0, last?.imported)
        assertEquals("fixture must enrich, not add", 1, last?.enriched)
        assertTrue(fx.cfg.value.gradeModelDirty)
    }

    // A duplicate-only scan: the library already holds r1 (same sourceKey), the FIT folder offers r1 again.
    private fun LibraryFixture.duplicateOnly() {
        TrackStore(tracksDir).add(ride("r1"))
        fits(1)
    }

    /** A current-schema model already on disk, stamped old so a rewrite shows in its mtime. */
    private fun LibraryFixture.existingModel(): File {
        assertTrue(GradePaceStore(tracksDir).save(GradePace.build(emptyList())))
        return File(tracksDir, GradePaceStore.FILE_NAME).apply { setLastModified(1_000_000L) }
    }

    @Test fun `a completed run that stores nothing skips the model rebuild and the sweep`() = runTest {
        val fx = fixture()
        fx.duplicateOnly()
        val model = fx.existingModel()
        var swept = false
        assertEquals(0, run(fx.deps(sweep = { swept = true; 0 })).getOrThrow())
        assertTrue("fixture must decode", fx.decodes > 0)
        assertEquals("not rebuilt", 1_000_000L, model.lastModified())
        assertFalse(swept)
        assertFalse(fx.cfg.value.gradeModelDirty)
        assertFalse(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a no-op run still pays a debt owed from before`() = runTest {
        val fx = fixture()
        fx.duplicateOnly()
        fx.cfg.value = KGhostConfig(gradeModelDirty = true, reconcileGen = 4)
        var swept = false
        run(fx.deps(sweep = { swept = true; 0 })).getOrThrow()
        assertTrue(File(fx.tracksDir, "gradepace.json").isFile)
        assertTrue(swept)
        assertFalse(fx.cfg.value.gradeModelDirty)
        assertFalse(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a cancelled no-op run keeps its debts`() = runTest {
        val fx = fixture()
        fx.duplicateOnly()
        val r = run(fx.deps(decode = { throw CancellationException("cut mid-scan") }))
        assertTrue(r.exceptionOrNull() is CancellationException)
        assertTrue(fx.cfg.value.gradeModelDirty)
        assertTrue(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a ride saved during a no-op run stays owed`() = runTest {
        val fx = fixture()
        TrackStore(fx.tracksDir).add(fx.ride("r1"))
        fx.fits(1)
        // The sweep stub does not complete (null), so only the hand-back decides whether the saved ride stays owed.
        run(
            fx.deps(
                decode = { f -> fx.cfg.update { it.copy(reconcileGen = it.reconcileGen + 1) }; fx.ride(f.nameWithoutExtension) },
                sweep = { null },
            ),
        ).getOrThrow()
        assertTrue(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a ride saved just before the debt write stays owed`() = runTest {
        val fx = fixture()
        fx.duplicateOnly()
        var first = true
        val d = fx.deps(sweep = { null })
        val bumping = d.copy(updateConfig = { t ->
            if (first) { first = false; fx.cfg.update { it.copy(reconcileGen = it.reconcileGen + 1) } }
            d.updateConfig(t)
        })
        run(bumping).getOrThrow()
        assertTrue(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a run that stores a track still rebuilds`() = runTest {
        val fx = fixture()
        fx.fits(1)
        var swept = false
        assertEquals(1, run(fx.deps(sweep = { swept = true; 0 })).getOrThrow())
        assertTrue(File(fx.tracksDir, "gradepace.json").isFile)
        assertTrue(swept)
        assertFalse(fx.cfg.value.gradeModelDirty)
        assertFalse(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a ride saved during a sweep stays owed`() = runTest {
        val fx = fixture()
        fx.cfg.value = KGhostConfig(reconcileGen = 1)
        run(fx.deps(sweep = { fx.cfg.update { it.copy(reconcileGen = 2) }; 0 })).getOrThrow()
        assertEquals(1L, fx.cfg.value.reconcileAckGen)
        assertTrue(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a sweep that runs out of memory keeps the debt and does not escape`() = runTest {
        val fx = fixture()
        fx.cfg.value = KGhostConfig(reconcileGen = 1)
        run(fx.deps(sweep = { throw OutOfMemoryError("test") })).getOrThrow()
        assertTrue(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a completed sweep acks the debt`() = runTest {
        val fx = fixture()
        fx.cfg.value = KGhostConfig(reconcileGen = 3)
        run(fx.deps()).getOrThrow()
        assertEquals(3L, fx.cfg.value.reconcileAckGen)
        assertFalse(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a zero-work run discharges a set model debt`() = runTest {
        val fx = fixture()
        fx.cfg.value = KGhostConfig(gradeModelDirty = true)
        run(fx.deps()).getOrThrow()
        assertTrue(File(fx.tracksDir, "gradepace.json").isFile)
        assertFalse(fx.cfg.value.gradeModelDirty)
        assertEquals("nothing to import bumps no gen", 0L, fx.cfg.value.reconcileGen)
    }

    @Test fun `a missing model is owed even without the debt flag`() = runTest {
        val fx = fixture()
        TrackStore(fx.tracksDir).add(fx.ride("r1", ele = true))
        run(fx.deps()).getOrThrow()
        val m = GradePaceStore(fx.tracksDir).load()
        assertTrue("rebuilt from the library", m != null && m.coveredM > 0)
        assertFalse(fx.cfg.value.gradeModelDirty)
    }

    @Test fun `an incomplete rebuild saves what it has but stays owed - a zero-work retry includes the file`() = runTest {
        val fx = fixture()
        TrackStore(fx.tracksDir).add(fx.ride("r1", ele = true))
        val f = File(fx.tracksDir, "r1.json")
        assertTrue(f.setReadable(false)) // a transient read failure
        try { run(fx.deps()).getOrThrow() } finally { f.setReadable(true) }
        assertTrue("the partial model is still saved", File(fx.tracksDir, GradePaceStore.FILE_NAME).isFile)
        assertEquals(0.0, GradePaceStore(fx.tracksDir).load()!!.coveredM, 0.0)
        assertTrue("an incomplete rebuild must not clear the debt", fx.cfg.value.gradeModelDirty)

        run(fx.deps()).getOrThrow()
        assertTrue(GradePaceStore(fx.tracksDir).load()!!.coveredM > 0)
        assertFalse(fx.cfg.value.gradeModelDirty)
    }

    // Schema-1 model on disk, debt flag clear: the first run after an upgrade owes a rebuild. Its config writes
    // fail ([cancel] false) or are cancelled ([cancel] true) once a current-schema model is on disk, i.e. AFTER
    // the save. Whatever happens there, the debt must already be durable and the next zero-work run must pay it.
    private suspend fun upgradeWithPostSaveFault(partial: Boolean, cancel: Boolean) {
        val fx = fixture()
        File(fx.tracksDir, GradePaceStore.FILE_NAME).writeText("""{"schemaVersion":1,"bins":[]}""")
        TrackStore(fx.tracksDir).add(fx.ride("r1", ele = true))
        val f = File(fx.tracksDir, "r1.json")
        var postSaveWrites = 0
        val faulty: suspend ((KGhostConfig) -> KGhostConfig) -> Boolean = { t ->
            if (GradePaceStore(fx.tracksDir).isCurrent()) {
                postSaveWrites++
                if (cancel) throw CancellationException("cut after the save")
                false
            } else { fx.cfg.update(t); true }
        }
        if (partial) assertTrue(f.setReadable(false))
        try { run(fx.deps().copy(updateConfig = faulty)) } finally { f.setReadable(true) }
        if (!partial) {
            // A complete rebuild's only post-save write is the one that clears the debt: the fault must hit it.
            assertTrue("the fault must reach the post-save debt clear", postSaveWrites > 0)
        }
        // A partial rebuild makes NO post-save write since the debt went down first; before that fix it wrote
        // the debt there, after the save, so the injected fault lost it (schema 2 + dirty=false, never retried).
        assertTrue("the debt is durable before the save", fx.cfg.value.gradeModelDirty)
        assertTrue(GradePaceStore(fx.tracksDir).isCurrent())

        run(fx.deps()).getOrThrow()
        assertTrue("the owed rebuild is retried", GradePaceStore(fx.tracksDir).load()!!.coveredM > 0)
        assertFalse(fx.cfg.value.gradeModelDirty)
    }

    @Test fun `a partial upgrade rebuild stays owed when the post-save config write fails`() = runTest {
        upgradeWithPostSaveFault(partial = true, cancel = false)
    }

    @Test fun `a partial upgrade rebuild stays owed when cancelled after the save`() = runTest {
        upgradeWithPostSaveFault(partial = true, cancel = true)
    }

    @Test fun `a complete upgrade rebuild stays owed when its post-save debt clear fails`() = runTest {
        upgradeWithPostSaveFault(partial = false, cancel = false)
    }

    @Test fun `a complete upgrade rebuild stays owed when cancelled at its post-save debt clear`() = runTest {
        upgradeWithPostSaveFault(partial = false, cancel = true)
    }

    @Test fun `a stale-schema model is rebuilt once after the upgrade`() = runTest {
        val fx = fixture()
        val f = File(fx.tracksDir, GradePaceStore.FILE_NAME)
        f.writeText("""{"schemaVersion":1,"bins":[]}""")
        run(fx.deps()).getOrThrow()
        assertTrue(f.readText().contains("\"schemaVersion\":${com.enderthor.kghost.engine.GRADE_SCHEMA_VERSION}"))
    }

    @Test fun `an empty library writes an empty model once and then stops rebuilding`() = runTest {
        val fx = fixture()
        run(fx.deps()).getOrThrow()
        val f = File(fx.tracksDir, GradePaceStore.FILE_NAME)
        assertTrue("an empty model is still saved", f.isFile)
        f.setLastModified(1_000_000L)
        run(fx.deps()).getOrThrow()
        assertEquals("no rebuild loop", 1_000_000L, f.lastModified())
    }

    @Test fun `a failed model save keeps the debt`() = runTest {
        val fx = fixture()
        fx.cfg.value = KGhostConfig(gradeModelDirty = true)
        File(fx.tracksDir, "gradepace.json").mkdirs() // a directory where the model file goes
        run(fx.deps()).getOrThrow()
        assertTrue(fx.cfg.value.gradeModelDirty)
    }

    @Test fun `a size-skipped sweep keeps the reconcile debt`() = runTest {
        val fx = fixture()
        // The cap check counts ids before decoding anything, so filename fixtures suffice.
        repeat(2_001) { File(fx.tracksDir, "t$it.json").writeText("{}") }
        fx.cfg.value = KGhostConfig(reconcileGen = 1)
        run(fx.deps()).getOrThrow()
        assertTrue(fx.cfg.value.reconcileOwed())
    }

    @Test fun `a cancelled auto run still counts its stored tracks`() = runTest {
        val fx = fixture()
        fx.cfg.value = KGhostConfig(discoveryEpoch = Long.MAX_VALUE)
        fx.fits(30)
        // The first flush's lastScan persist is the cancel point: after the store, before any later
        // progress emission could report it.
        val r = run(fx.deps(lastScanSetter = { throw CancellationException("cut after the first flush") }), auto = true)
        assertTrue(r.exceptionOrNull() is CancellationException)
        assertEquals(25, fx.cfg.value.pendingFoundRides)
    }

    @Test fun `a manual run never adds found rides`() = runTest {
        val fx = fixture()
        fx.fits(1)
        assertEquals(1, run(fx.deps(), auto = false).getOrThrow())
        assertEquals(0, fx.cfg.value.pendingFoundRides)
    }

    @Test fun `found rides sum across runs`() = runTest {
        val fx = fixture()
        fx.cfg.value = KGhostConfig(discoveryEpoch = Long.MAX_VALUE)
        fx.fits(2)
        run(fx.deps(), auto = true).getOrThrow()
        fx.fits(3, from = 3)
        run(fx.deps(), auto = true).getOrThrow()
        assertEquals(5, fx.cfg.value.pendingFoundRides)
    }

    // Fixture rides start at 1_000_000 + n * 10_000 ms, so r1 starts at 1_010_000 and r2 at 1_020_000.

    @Test fun `a FIT twin of a recorded ride does not add to pendingFoundRides`() = runTest {
        val fx = fixture()
        fx.cfg.value = KGhostConfig(discoveryEpoch = 1_000_000L) // KGhost was already running when r1 started
        fx.fits(1)
        assertEquals(1, run(fx.deps(), auto = true).getOrThrow())
        assertEquals(0, fx.cfg.value.pendingFoundRides)
    }

    @Test fun `a ride from before KGhost's first run is counted`() = runTest {
        val fx = fixture()
        fx.cfg.value = KGhostConfig(discoveryEpoch = 1_015_000L) // between r1 and r2
        fx.fits(2)
        assertEquals(2, run(fx.deps(), auto = true).getOrThrow())
        assertEquals(1, fx.cfg.value.pendingFoundRides)
    }

    @Test fun `an unstamped discovery epoch counts nothing`() = runTest {
        val fx = fixture()
        fx.fits(1)
        assertEquals(1, run(fx.deps(), auto = true).getOrThrow())
        assertEquals(0, fx.cfg.value.pendingFoundRides)
    }
}
