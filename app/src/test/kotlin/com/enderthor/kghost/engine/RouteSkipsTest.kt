package com.enderthor.kghost.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteSkipsTest {
    // ---- skipOf: only a recovery re-lock far beyond the metres ridden is a skip ----

    @Test fun `ride 2026-12-08 junction shortcut is a skip`() {
        // R held at 12773, re-locked at 14933 after 18 m ridden (the field log).
        assertEquals(12773.0 to 14933.0, RouteSkips.skipOf(12773.0, 14933.0, riddenM = 18.0, endsApartM = 30.0, sinceBaseS = 7.0))
    }

    @Test fun `a long hold is a dropout, not a skip, even when the ends are close`() {
        // Codex re-review: 700 m hairpin under a dropout, exit 80 m from the entrance, odometer +5 m.
        assertNull(RouteSkips.skipOf(5000.0, 5700.0, riddenM = 5.0, endsApartM = 80.0, sinceBaseS = 90.0))
        assertNull(RouteSkips.skipOf(5000.0, 5700.0, riddenM = 5.0, endsApartM = 80.0, sinceBaseS = 21.0))
    }

    @Test fun `a GPS dropout with a frozen odometer is not a skip`() {
        // Claude review H1: 700 m tunnel, odometer +5 m — but the two route points are 700 m apart.
        assertNull(RouteSkips.skipOf(5000.0, 5700.0, riddenM = 5.0, endsApartM = 690.0, sinceBaseS = 7.0))
    }

    @Test fun `an off-route detour is not a skip`() {
        // 11:51-12:02: 1640 m ridden off the line, rejoin 1848 m further on.
        assertNull(RouteSkips.skipOf(17846.0, 19694.0, riddenM = 1640.0, endsApartM = 50.0, sinceBaseS = 7.0))
    }

    @Test fun `a jump that the ridden metres explain is not a skip`() {
        // 12:14: 441 m ridden, R +300.
        assertNull(RouteSkips.skipOf(23906.0, 24206.0, riddenM = 441.0, endsApartM = 400.0, sinceBaseS = 7.0))
        assertNull(RouteSkips.skipOf(1000.0, 1250.0, riddenM = 0.0, endsApartM = 0.0, sinceBaseS = 7.0)) // under the minimum
    }

    @Test fun `a backward re-lock is not a skip`() {
        assertNull(RouteSkips.skipOf(5000.0, 3000.0, riddenM = 20.0, endsApartM = 10.0, sinceBaseS = 7.0))
    }

    @Test fun `a negative odometer delta counts as nothing ridden`() {
        assertEquals(1000.0 to 2000.0, RouteSkips.skipOf(1000.0, 2000.0, riddenM = -30.0, endsApartM = 20.0, sinceBaseS = 7.0))
    }

    // ---- add: keeps the list ascending and non-overlapping ----

    @Test fun `a new skip drops the ones it rewrites`() {
        val a = RouteSkips.add(emptyList(), 1000.0 to 2000.0)
        val b = RouteSkips.add(a, 5000.0 to 6000.0)
        assertEquals(listOf(1000.0 to 2000.0, 5000.0 to 6000.0), b)
        // The rider came back and skipped again from 1500: everything ending after 1500 is stale.
        assertEquals(listOf(1500.0 to 3000.0), RouteSkips.add(b, 1500.0 to 3000.0))
    }

    // ---- ghostRouteTime: the lag is measured in RIDDEN time ----

    @Test fun `no skips is the old formula`() {
        assertEquals(600.0, RouteSkips.ghostRouteTime(1000.0, 400.0, emptyList()), 1e-9)
        assertEquals(1400.0, RouteSkips.ghostRouteTime(1000.0, -400.0, emptyList()), 1e-9) // ghost ahead
    }

    @Test fun `a lagging ghost stays before the skipped stretch`() {
        // Field numbers: skipped 3554..4150 s (596 s), rider at 4160, 411 s ahead.
        val t = RouteSkips.ghostRouteTime(4160.0, 411.0, listOf(3554.0 to 4150.0))
        assertEquals(4160.0 - 596.0 - 411.0, t, 1e-9) // never inside 3554..4150
    }

    @Test fun `the ghost crosses the junction without entering the skip`() {
        val skips = listOf(100.0 to 300.0)
        assertEquals(99.0, RouteSkips.ghostRouteTime(400.0, 101.0, skips), 1e-9)
        assertEquals(300.0, RouteSkips.ghostRouteTime(400.0, 100.0, skips), 1e-9) // at the junction: the rejoin side
        assertEquals(301.0, RouteSkips.ghostRouteTime(400.0, 99.0, skips), 1e-9)
    }

    @Test fun `a ghost ahead is unaffected by skips behind the rider`() {
        assertEquals(700.0, RouteSkips.ghostRouteTime(500.0, -200.0, listOf(100.0 to 300.0)), 1e-9)
    }

    @Test fun `several skips add up`() {
        val skips = listOf(100.0 to 200.0, 300.0 to 400.0)
        // ridden(500) = 500 - 100 - 100 = 300; lag 250 → ridden 50 → before both skips.
        assertEquals(50.0, RouteSkips.ghostRouteTime(500.0, 250.0, skips), 1e-9)
        // lag 150 → ridden 150 → past the first skip only → 250.
        assertEquals(250.0, RouteSkips.ghostRouteTime(500.0, 150.0, skips), 1e-9)
    }

    @Test fun `a skip the rider has not reached is ignored`() {
        assertEquals(400.0, RouteSkips.ghostRouteTime(50.0, -350.0, listOf(100.0 to 300.0)), 1e-9)
    }

    @Test fun `jitter just behind the rejoin does not flip the marker into the loop`() {
        // Claude review M1: stopped at the rejoin, R wobbles 14933 → 14928. Old filter dropped the skip there
        // and drew the ghost ~600 s back inside the loop; now the position moves by the jitter only.
        val skips = listOf(3554.0 to 4150.0)
        val atRejoin = RouteSkips.ghostRouteTime(4150.0, 411.0, skips)
        val jitter = RouteSkips.ghostRouteTime(4149.0, 411.0, skips)
        assertEquals(atRejoin - 1.0, jitter, 1e-9)
    }

    // ---- prune: a skip the rider goes back and rides is no longer a skip ----

    @Test fun `riding back into a skip drops it`() {
        // Codex: skip 14000..15000, rider recovers back to 13900 and rides the loop he skipped.
        val skips = listOf(1000.0 to 2000.0, 14000.0 to 15000.0)
        assertEquals(skips, RouteSkips.prune(skips, 13900.0)) // before it: kept (he may shortcut again)
        assertEquals(listOf(1000.0 to 2000.0), RouteSkips.prune(skips, 14400.0)) // riding it: dropped
        // Once dropped, crossing 15000 is the old formula — no backward jump.
        assertEquals(15000.0 - 40.0, RouteSkips.ghostRouteTime(15000.0, 40.0, emptyList()), 1e-9)
    }

    @Test fun `window jitter just behind the rejoin keeps the skip`() {
        // The primary window can step R back up to 120 m right after the re-lock at 14933.
        val skips = listOf(12773.0 to 14933.0)
        assertEquals(skips, RouteSkips.prune(skips, 14933.0))
        assertEquals(skips, RouteSkips.prune(skips, 14933.0 - 120.0))
        assertEquals(skips, RouteSkips.prune(skips, 20000.0))
    }

    @Test fun `a stretch believed only at its end still drops the skip it rode into`() {
        // Codex: skip 1000..2000, held re-lock at 1800 confirmed at 1950, already past the jitter margin.
        val skips = listOf(1000.0 to 2000.0)
        assertEquals(skips, RouteSkips.prune(skips, 1950.0))
        assertEquals(emptyList<Pair<Double, Double>>(), RouteSkips.prune(skips, 1950.0, fromR = 1800.0))
        assertEquals("began before it", emptyList<Pair<Double, Double>>(), RouteSkips.prune(skips, 1300.0, fromR = 900.0))
        assertEquals("rejoined at its end: still skipped", skips, RouteSkips.prune(skips, 2010.0, fromR = 1860.0))
        assertEquals("rode up to its start only", skips, RouteSkips.prune(skips, 990.0, fromR = 840.0))
    }

    @Test fun `a ghost ahead ignores skips even in rejoin jitter`() {
        // Codex re-review: skip 1000..2000 (5 m/s → 200..400 s), rider jitters 2000 → 1990, ghost 1 s ahead.
        val skips = listOf(200.0 to 400.0)
        assertEquals(401.0, RouteSkips.ghostRouteTime(400.0, -1.0, skips), 1e-9)
        assertEquals(399.0, RouteSkips.ghostRouteTime(398.0, -1.0, skips), 1e-9) // old formula, no flip to 'from'
    }
}
