package com.enderthor.kghost.fake

import com.enderthor.kghost.data.KGhostConfig
import com.enderthor.kghost.geo.LatLng
import com.enderthor.kghost.geo.Polyline
import com.enderthor.kghost.geo.PolylinePath
import fi.nikosavola.karooext.testing.FakeKarooHost
import fi.nikosavola.karooext.testing.robolectric.FakeKarooRule
import fi.nikosavola.karooext.testing.robolectric.RobolectricPump
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.Symbol
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import timber.log.Timber

/**
 * Field log 2026-12-27, wired end to end: the rider turns round and rides the route's own road home. The
 * route has a leg pointing his way there; the ghost must not jump onto it and come head-on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ShadowNoAllFilesAccess::class])
class FalseRelockFakeKarooTest {
    private val karoo = FakeKarooRule()
    private val kghost = KGhostFakeKarooRule(karoo)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(kghost).around(karoo)

    private val mPerDeg = 111_320.0

    private fun at(northM: Double, eastM: Double = 0.0) =
        LatLng(41.0 + northM / mPerDeg, 2.0 + eastM / (mPerDeg * Math.cos(Math.toRadians(41.0))))

    /** Google-encoded polyline, precision 5. */
    private fun encode(points: List<LatLng>): String = buildString {
        fun put(delta: Long) {
            var v = if (delta < 0) (delta shl 1).inv() else delta shl 1
            while (v >= 0x20) { append(((v and 0x1f or 0x20) + 63).toInt().toChar()); v = v shr 5 }
            append((v + 63).toInt().toChar())
        }
        var lat = 0L; var lng = 0L
        points.forEach {
            val la = Math.round(it.lat * 1e5); val ln = Math.round(it.lng * 1e5)
            put(la - lat); put(ln - lng); lat = la; lng = ln
        }
    }

    private val log = CopyOnWriteArrayList<String>()

    private fun start(route: List<LatLng>): FakeKarooHost {
        Timber.plant(object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) { log += message }
        })
        kghost.seed(KGhostConfig(updateCheckEnabled = false, fileLogging = false, autoTidy = false))
        val host = kghost.startExtension()
        host.startMap()
        karoo.system.setNavigation(
            OnNavigationState.NavigationState.NavigatingRoute(
                routePolyline = encode(route),
                routeDistance = PolylinePath(route).totalM,
                routeElevationPolyline = null,
                rejoinPolyline = null,
                rejoinDistance = null,
                name = "false relock",
                reversed = false,
                breadcrumb = false,
                pois = emptyList(),
                climbs = emptyList(),
            ),
        )
        karoo.system.setRideState(RideState.Recording)
        return host
    }

    private fun ride(track: (Double) -> LatLng) = kghost.Ride(
        latLng = { d -> track(d).let { it.lat to it.lng } },
        speedMs = 25.0,
        headingDeg = { d -> bearing(track(d), track(d + 1.0)) },
    )

    private fun riderR() = log.filter { "riderR=" in it }.map { it.substringAfter("riderR=").substringBefore(" ") }

    /** Out along the route to [turnR], then home on the very same road; the ghost must stay where it was held. */
    private fun rideHomeBackwards(route: List<LatLng>, turnR: Double, homeR: Double) {
        val path = PolylinePath(route)
        val host = start(route)
        val ride = ride { d -> path.sampleAt(if (d <= turnR) d else 2 * turnR - d).location }
        fun ghost() = host.visibleSymbols().values.filterIsInstance<Symbol.Icon>().singleOrNull()?.let { LatLng(it.lat, it.lng) }
        // Seven seconds past the turn: off the line, the marker is held by now.
        ride.until(60) { true.takeIf { ride.distanceM >= turnR + 175.0 } }
        val held = ghost()
        assertTrue("no ghost on the map before the turn", held != null)
        while (2 * turnR - ride.distanceM > homeR) {
            ride.step()
            val moved = Polyline.haversineM(held!!, ghost()!!)
            assertTrue("ghost moved $moved m with the rider ${2 * turnR - ride.distanceM} m from home", moved < 30.0)
        }
        assertTrue("$log", log.none { "relock confirmed" in it })
    }

    @Test
    fun `an unproven re-lock leaves rider and ghost where he left the route, and does not leak into the next ride`() {
        // Legs of 60 m only 6 m apart: too close to tell which one he is on, too short to prove anything.
        val route = listOf(at(0.0), at(300.0), at(300.0, 6.0), at(240.0, 6.0), at(240.0, 12.0), at(3000.0, 12.0))
        rideHomeBackwards(route, turnR = 750.0, homeR = 270.0)
        assertTrue("$log", log.any { "KVP relock:" in it && "PENDING" in it })
        val whilePending = log.filter { "pendingR=" in it }.map { it.substringAfter("riderR=").substringBefore(" ").toDouble() }
        assertTrue("no tick logged while pending", whilePending.isNotEmpty())
        whilePending.forEach { assertEquals("the rider counts as still off-route", 750.0, it, 60.0) }

        karoo.system.setRideState(RideState.Idle)
        repeat(20) { RobolectricPump.advanceBy(100.milliseconds); Thread.sleep(100) }
        log.clear()
        karoo.system.setRideState(RideState.Recording)
        val path = PolylinePath(route)
        val second = ride { d -> path.sampleAt(d).location }
        second.until(30) { true.takeIf { riderR().any { it != "--" } } }
        assertEquals(second.distanceM, riderR().first { it != "--" }.toDouble(), 80.0)
    }

    @Test
    fun `a wide hairpin ridden backwards does not add up to a proof`() {
        val route = listOf(at(0.0), at(300.0), at(300.0, 25.0), at(180.0, 25.0), at(180.0, 50.0), at(3000.0, 50.0))
        rideHomeBackwards(route, turnR = 900.0, homeR = 150.0)
    }

    @Test
    fun `a junction shortcut is believed at once and recorded`() {
        // The route leaves the junction (400 m north) for a 1 km loop, comes back to it and goes on north.
        val route = listOf(
            at(0.0), at(400.0), at(400.0, 300.0), at(200.0, 300.0), at(200.0, 100.0), at(350.0, 100.0), at(400.0), at(3000.0),
        )
        start(route)
        val ride = ride { d -> at(d) }
        ride.until(60) { true.takeIf { log.any { "KVP relock:" in it } } }
        assertTrue("$log", log.any { "KVP relock:" in it && "SKIP" in it })
        assertTrue("$log", log.any { "KVP route skip:" in it })
        repeat(4) { ride.step() }
        val loopM = PolylinePath(route).totalM - 3000.0
        assertEquals(ride.distanceM + loopM, riderR().last().toDouble(), 90.0)
        assertEquals("one re-lock is enough", 1, log.count { "KVP relock:" in it })
    }

    private fun bearing(a: LatLng, b: LatLng): Double {
        val east = (b.lng - a.lng) * Math.cos(Math.toRadians(a.lat))
        return (Math.toDegrees(Math.atan2(east, b.lat - a.lat)) + 360.0) % 360.0
    }
}
