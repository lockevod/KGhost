package com.enderthor.kghost.import_

import com.enderthor.kghost.geo.RecordedTrack
import com.enderthor.kghost.geo.Source
import com.enderthor.kghost.geo.TrackPointDto
import com.enderthor.kghost.geo.TrackStore
import java.io.File
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplayFitsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var fits: File
    private lateinit var tracks: File

    @Before fun setUp() {
        fits = tmp.newFolder("FitFiles")
        tracks = tmp.newFolder("tracks")
        fit("real-old.fit")
    }

    /** A fresh instance every time: the state must survive a process death. */
    private fun replayFits(dir: File = fits) = ReplayFits(tracks, dir)
    private fun fit(name: String) = File(fits, name).writeText("")

    @Test fun `the one FIT that appears after a replay is ignored for good, the next ride's is not`() {
        replayFits().closeClaim()
        replayFits().onReplayRide()
        assertEquals(emptySet<String>(), replayFits().ignored()) // the import at Idle can beat the Karoo's write
        fit("replay.fit")
        assertEquals(setOf("replay.fit"), replayFits().ignored())
        fit("real-new.fit")
        assertEquals(setOf("replay.fit"), replayFits().ignored())
    }

    @Test fun `with no import in between, the next ride start claims the replay's FIT`() {
        replayFits().onReplayRide()
        fit("replay.fit")
        replayFits().closeClaim()
        fit("real-new.fit")
        assertEquals(setOf("replay.fit"), replayFits().ignored())
    }

    @Test fun `a discarded replay leaves nothing to blame on the next real ride`() {
        replayFits().onReplayRide()
        replayFits().closeClaim()
        fit("real-new.fit")
        assertEquals(emptySet<String>(), replayFits().ignored())
    }

    @Test fun `several new files are ambiguous, so none is ignored`() {
        replayFits().onReplayRide()
        fit("a.fit"); fit("b.fit")
        assertEquals(emptySet<String>(), replayFits().ignored())
    }

    @Test fun `an unreadable FitFiles folder never makes the whole history look new`() {
        replayFits(File(tmp.root, "missing")).onReplayRide()
        assertEquals(emptySet<String>(), replayFits().ignored())
    }

    @Test fun `the importer skips an ignored FIT and the state file is not counted as a ride`() = runTest {
        replayFits().onReplayRide()
        fit("replay.fit")
        val store = TrackStore(tracks)
        HistoryImporter(
            fitFilesDir = fits,
            importDir = tmp.newFolder("import"),
            trackStore = store,
            decimate = { it },
            fitDecode = { f, src ->
                RecordedTrack(
                    f.nameWithoutExtension, 1_000L,
                    listOf(TrackPointDto(0.0, 0.0, 0.0, 0.0), TrackPointDto(0.001, 0.001, 100.0, 10.0)),
                    sourceKey = f.name, source = Source.FITFILES_SCAN,
                )
            },
            lastScanProvider = { 0L },
            lastScanSetter = {},
            ignoredFits = { replayFits().ignored() },
        ).import(onlyNew = false).collect {}
        assertEquals(listOf("real-old"), store.allTrackIds())
    }

    @Test fun `a replay's FIT that lands while the importer is listing is still skipped`() = runTest {
        replayFits().onReplayRide()
        // A folder whose listing is what makes the file appear: ignoredFits() read before it would miss the FIT.
        val racing = object : File(fits.path) {
            override fun listFiles(filter: java.io.FileFilter?): Array<File>? {
                fit("replay.fit")
                return super.listFiles(filter)
            }
        }
        val decoded = mutableListOf<String>()
        HistoryImporter(
            fitFilesDir = racing, importDir = tmp.newFolder("import"), trackStore = TrackStore(tracks),
            fitDecode = { f, _ -> decoded += f.name; null },
            ignoredFits = { replayFits().ignored() },
        ).import(onlyNew = false).collect {}
        assertEquals(listOf("real-old.fit"), decoded)
    }
}
