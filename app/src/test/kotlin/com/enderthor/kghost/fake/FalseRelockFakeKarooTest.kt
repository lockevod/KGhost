package com.enderthor.kghost.fake

import com.enderthor.kghost.data.KGhostConfig
import com.enderthor.kghost.geo.LatLng
import com.enderthor.kghost.geo.PolylinePath
import fi.nikosavola.karooext.testing.robolectric.FakeKarooRule
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.Symbol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Field log 2026-12-27, wired end to end: the rider turns round and rides the route's own road home. The
 * route has a short leg pointing his way there; the ghost must not jump onto it and come head-on.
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

    @Test
    fun `riding home on the route's own road leaves the ghost where the rider turned round`() {
        // North, with a 100 m leg back south at 400 m (15 m aside), then on to 3 km.
        val route = listOf(at(0.0), at(400.0), at(400.0, 15.0), at(300.0, 15.0), at(300.0, 30.0), at(3000.0, 30.0))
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

        // Out along the route to its 1 km mark, then straight back down the same road.
        val path = PolylinePath(route)
        val turnR = 1000.0
        val turnNorthM = (path.sampleAt(turnR).location.lat - 41.0) * mPerDeg
        fun northOnReturn(d: Double) = turnNorthM - (d - turnR)
        val ride = kghost.Ride(
            latLng = { d ->
                val p = if (d <= turnR) path.sampleAt(d).location else at(northOnReturn(d), 30.0)
                p.lat to p.lng
            },
            speedMs = 20.0,
            headingDeg = { d ->
                if (d > turnR) 180.0 else path.sampleAt(d).let { s -> bearing(s.location, path.sampleAt(d + 1.0).location) }
            },
        )
        fun ghostNorthM() = host.visibleSymbols().values.filterIsInstance<Symbol.Icon>().singleOrNull()
            ?.let { (it.lat - 41.0) * mPerDeg }

        ride.until(60) { true.takeIf { ride.distanceM >= turnR } }
        // Six ticks off the line: the marker is held by now.
        ride.until(10) { true.takeIf { ride.distanceM >= turnR + 140.0 } }
        val held = ghostNorthM()
        assertTrue("no ghost on the map before the turn", held != null)
        while (northOnReturn(ride.distanceM) > 260.0) {
            ride.step()
            assertEquals("ghost moved with the rider at ${northOnReturn(ride.distanceM)} m north", held!!, ghostNorthM()!!, 30.0)
        }
    }

    private fun bearing(a: LatLng, b: LatLng): Double {
        val east = (b.lng - a.lng) * Math.cos(Math.toRadians(a.lat))
        return (Math.toDegrees(Math.atan2(east, b.lat - a.lat)) + 360.0) % 360.0
    }
}
