package com.enderthor.kghost.fake

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enderthor.kghost.data.KGhostConfig
import com.enderthor.kghost.geo.LibraryLock
import com.enderthor.kghost.managers.ConfigurationManager
import com.enderthor.kghost.managers.dataStore
import fi.nikosavola.karooext.testing.robolectric.FakeKarooRule
import fi.nikosavola.karooext.testing.robolectric.RobolectricPump
import io.hammerhead.karooext.models.RideState
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import timber.log.Timber

/** The ride-end clean-up is skipped only when a whole-library sweep already covered the new ride. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ShadowNoAllFilesAccess::class])
class RideEndTidyFakeKarooTest {
    private val karoo = FakeKarooRule()
    private val kghost = KGhostFakeKarooRule(karoo)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(kghost).around(karoo)

    /** Rides, holds the library lock across the ride end as a running sweep would, and returns the outcome line. */
    private fun rideEnd(sweepAcks: Boolean, bumpFails: Boolean = false): String {
        val log = CopyOnWriteArrayList<String>()
        Timber.plant(object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) { log += message }
        })
        kghost.seed(KGhostConfig(updateCheckEnabled = false, fileLogging = false, autoTidy = true))
        kghost.startExtension()
        val config = ConfigurationManager(karoo.app)
        karoo.system.setRideState(RideState.Recording)
        val ride = kghost.Ride({ (41.0 + it / 111_320.0) to 2.0 }, speedMs = 25.0)
        repeat(8) { ride.step() }

        // An undecodable blob makes every config write fail while reads fall back to a debt-free config.
        if (bumpFails) runBlocking { karoo.app.dataStore.edit { it[stringPreferencesKey("kghostconfig")] = "{broken" } }
        runBlocking { LibraryLock.mutex.lock() }
        try {
            karoo.system.setRideState(RideState.Idle)
            waitFor {
                if (bumpFails) log.any { "reconcile debt not persisted" in it }
                else runBlocking { config.loadConfigFlow().first() }.reconcileGen > 0
            }
            if (sweepAcks) runBlocking { config.updateConfig { it.copy(reconcileAckGen = it.reconcileGen) } }
        } finally {
            LibraryLock.mutex.unlock()
        }
        waitFor { log.any { "tidyGroup" in it } }
        return log.first { "tidyGroup" in it }
    }

    private fun waitFor(done: () -> Boolean) {
        repeat(100) {
            if (done()) return
            RobolectricPump.advanceBy(100.milliseconds)
            Thread.sleep(100)
        }
        error("timed out")
    }

    @Test fun `skipped when a sweep acknowledged the ride while it waited`() =
        assertEquals(true, "skipped" in rideEnd(sweepAcks = true))

    @Test fun `runs when no sweep covered the ride`() =
        assertEquals(true, "cand=" in rideEnd(sweepAcks = false))

    @Test fun `runs when the debt could not be recorded, though the config shows none`() =
        assertEquals(true, "cand=" in rideEnd(sweepAcks = false, bumpFails = true))
}
