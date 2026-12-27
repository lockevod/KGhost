package com.enderthor.kghost.fake

import com.enderthor.kghost.data.KGhostConfig
import com.enderthor.kghost.geo.TrackStorage
import com.enderthor.kghost.geo.TrackStore
import com.enderthor.kghost.import_.HistoryImportRunner
import com.enderthor.kghost.import_.ReplayFits
import fi.nikosavola.karooext.testing.robolectric.FakeKarooRule
import fi.nikosavola.karooext.testing.robolectric.RobolectricPump
import io.hammerhead.karooext.models.DataPoint
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.RideState
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A ride fed by Ride Replay is not stored; a real ride is, even right after a replay. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ShadowNoAllFilesAccess::class])
class ReplayRideFakeKarooTest {
    private val karoo = FakeKarooRule()
    private val kghost = KGhostFakeKarooRule(karoo)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(kghost).around(karoo)

    private val replayGrade = DataType.dataTypeId("ride-replay", "grade")
    private val tracks get() = TrackStore(File(karoo.app.filesDir, "tracks"))

    /** [seconds] must differ between rides: same minute + same length would dedup the second one away. */
    private fun ride(replaying: Boolean, seconds: Int, replayFrom: Int = 0) {
        karoo.system.setRideState(RideState.Recording)
        // 25 m/s: enough recorder points (one per 20 m) in a few steps.
        val ride = kghost.Ride({ (41.0 + it / 111_320.0) to 2.0 }, speedMs = 25.0)
        repeat(seconds) { i ->
            if (replaying && i >= replayFrom) {
                karoo.system.setDataPoint(DataPoint(replayGrade, mapOf(DataType.Field.SINGLE to i / 10.0)))
            }
            ride.step()
        }
        karoo.system.setRideState(RideState.Idle)
        // Let the ride-end handler and its background save finish, so "nothing stored" means something.
        repeat(30) {
            RobolectricPump.advanceBy(100.milliseconds)
            Thread.sleep(100)
        }
    }

    @Test
    fun `a replay is not stored, and its stale last sample does not discard the next real ride`() {
        kghost.seed(KGhostConfig(updateCheckEnabled = false, fileLogging = false, autoTidy = false))
        kghost.startExtension()

        ride(replaying = true, seconds = 8)
        assertEquals("the replay was stored", 0, tracks.allTrackIds().size)

        // The fake, like the host, hands the new subscriber the replay's last sample.
        ride(replaying = false, seconds = 12)
        assertEquals("the real ride was not stored", 1, tracks.allTrackIds().size)
    }

    @Test
    fun `a replay opened after real riding does not discard the ride`() {
        kghost.seed(KGhostConfig(updateCheckEnabled = false, fileLogging = false, autoTidy = false))
        kghost.startExtension()
        ride(replaying = true, seconds = 32, replayFrom = 26)
        assertEquals("the real ride was not stored", 1, tracks.allTrackIds().size)
    }

    @Test
    @Config(sdk = [34], shadows = [ShadowAllFilesAccess::class])
    fun `with all-files access the replay's FIT is ignored and the claim closes after the ride`() {
        val fits = File(karoo.app.filesDir, "FitFiles").apply { mkdirs() }
        val real = HistoryImportRunner.fitFilesDir
        HistoryImportRunner.fitFilesDir = fits
        try {
            kghost.seed(KGhostConfig(updateCheckEnabled = false, fileLogging = false, autoTidy = false))
            kghost.startExtension()
            ride(replaying = true, seconds = 8)
            File(fits, "replay.fit").writeText("")
            RobolectricPump.advanceBy(61_000.milliseconds)
            val state = File(TrackStorage.tracksDir(karoo.app), ReplayFits.FILE_NAME)
            karoo.awaitValue { true.takeIf { state.isFile && "replay.fit" in state.readText() } }
            // Closed: a file copied by hand afterwards is not taken for a replay.
            File(fits, "copied.fit").writeText("")
            assertEquals(setOf("replay.fit"), ReplayFits(state.parentFile!!, fits).ignored())
        } finally {
            HistoryImportRunner.fitFilesDir = real
        }
    }
}
