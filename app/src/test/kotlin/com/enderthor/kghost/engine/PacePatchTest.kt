package com.enderthor.kghost.engine

import com.enderthor.kghost.geo.RecordedTrack
import com.enderthor.kghost.geo.TrackPointDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PacePatchTest {
    private val degPerM = 1.0 / 111_320.0
    private fun eastTrack(id: String, epoch: Long, lenM: Double, secPerSeg: Double) =
        RecordedTrack(id, epoch, (0..(lenM / 25.0).toInt()).map { i ->
            TrackPointDto(0.0, i * 25.0 * degPerM, i * 25.0, i * secPerSeg)
        })

    @Test fun `lookup returns the pick pace where history exists, null elsewhere`() {
        val patch = PacePatch.build(listOf(eastTrack("a", 1L, 200.0, 5.0), eastTrack("b", 2L, 200.0, 5.0)))
        assertEquals(0.2, patch.pace(0.0, 100.0 * degPerM, 90.0, GhostPick.AVERAGE)!!, 1e-6) // 5 s / 25 m
        assertNull(patch.pace(1.0, 1.0, 90.0, GhostPick.AVERAGE))                              // far away
        assertNull(patch.pace(0.0, 100.0 * degPerM, 180.0, GhostPick.AVERAGE))                 // wrong heading
    }

    @Test fun `AVERAGE falls back to LAST on a single pass`() {
        val patch = PacePatch.build(listOf(eastTrack("a", 1L, 200.0, 5.0)))
        val p = patch.pace(0.0, 100.0 * degPerM, 90.0, GhostPick.AVERAGE)
        assertNotNull(p); assertEquals(0.2, p!!, 1e-6)
    }

    @Test fun `prefers the rider's own cell over a busier parallel road one cell away`() {
        // Rider's road A at lat 0 (1 pass, 0.25 s/m). Parallel road B ~30 m north = adjacent lat cell
        // (3 passes, 0.10 s/m), same east bearing. Max-count would wrongly return B's 0.10; exact-cell
        // preference must return A's 0.25.
        fun east(id: String, lat0: Double, secPerSeg: Double) =
            RecordedTrack(id, id.hashCode().toLong(), (0..8).map { i -> TrackPointDto(lat0 * degPerM, i * 25.0 * degPerM, i * 25.0, i * secPerSeg) })
        val patch = PacePatch.build(listOf(
            east("a", 0.0, 6.25),                    // 0.25 s/m on the rider's road
            east("b1", 30.0, 2.5), east("b2", 30.0, 2.5), east("b3", 30.0, 2.5), // 0.10 s/m parallel, busier
        ))
        assertEquals(0.25, patch.pace(0.0, 100.0 * degPerM, 90.0, GhostPick.AVERAGE)!!, 1e-6)
    }

    @Test fun `rejects a neighbour-bin road beyond the real 45 deg bearing tolerance`() {
        // A road heading ~70 deg (bin 1). A rider whose own cell+bin (bin 0, heading ~1 deg) is empty would,
        // under the ±1-bin window alone, match the 70 deg road; the real-bearing filter (|70-1|=69 > 45) rejects it.
        val n = 8.5; val e = 23.5 // metres north/east per step → bearing atan2(e,n) ≈ 70 deg
        val ne = RecordedTrack("ne", 1L, (0..8).map { i -> TrackPointDto(i * n * degPerM, i * e * degPerM, i * 25.0, i * 5.0) })
        val patch = PacePatch.build(listOf(ne))
        val qLat = 4 * n * degPerM; val qLng = 4 * e * degPerM
        assertNotNull(patch.pace(qLat, qLng, 70.0, GhostPick.AVERAGE)) // matching heading → hit
        assertNull(patch.pace(qLat, qLng, 1.0, GhostPick.AVERAGE))     // 1 deg rider, 70 deg road → filtered out
    }

    @Test fun `a non-finite heading yields no pace (VP-fill), not max-count`() {
        val patch = PacePatch.build(listOf(
            RecordedTrack("a", 1L, (0..8).map { i -> TrackPointDto(0.0, i * 25.0 * degPerM, i * 25.0, i * 5.0) })))
        assertNull(patch.pace(0.0, 100.0 * degPerM, Double.NaN, GhostPick.AVERAGE))
    }

    @Test fun `a past stop does not slow the ghost at that spot`() {
        // Field 2026-12-24: the clip priced a stop at 2 s/m while the rider's own clock freezes when stopped,
        // so every old stop handed out unearned lead (~140 s of a 303 s lead).
        fun ride(id: String, epoch: Long, stopS: Double) = RecordedTrack(id, epoch, (0..8).map { i ->
            TrackPointDto(0.0, i * 25.0 * degPerM, i * 25.0, i * 5.0 + if (i >= 4) stopS else 0.0)
        })
        val patch = PacePatch.build(listOf(ride("a", 1L, 0.0), ride("b", 2L, 0.0), ride("stop", 3L, 300.0)))
        for (pick in GhostPick.entries) for (m in listOf(80.0, 90.0, 99.0)) {
            assertEquals("$pick at $m m", 0.2, patch.pace(0.0, m * degPerM, 90.0, pick)!!, 1e-6)
        }
    }

    @Test fun `a cell known only from a stop never borrows a parallel road's pace`() {
        fun east(id: String, lat0: Double, stopS: Double) = RecordedTrack(id, id.hashCode().toLong(), (0..8).map { i ->
            TrackPointDto(lat0 * degPerM, i * 25.0 * degPerM, i * 25.0, i * 2.5 + if (i >= 4) stopS else 0.0)
        })
        // The rider's road (lat 0) has one ride, stopped over 75-100 m; the parallel road is one cell north.
        val patch = PacePatch.build(listOf(east("a", 0.0, 300.0), east("b1", 30.0, 0.0), east("b2", 30.0, 0.0)))
        assertNull(patch.pace(0.0, 99.0 * degPerM, 90.0, GhostPick.AVERAGE))
    }

    /** 20 m steps at 5 m/s, waiting [stopS] seconds inside the step that ends at 200 m. */
    private fun rideWithLight(id: String, epoch: Long, stopS: Double) = RecordedTrack(id, epoch, (0..20).map { i ->
        TrackPointDto(0.0, i * 20.0 * degPerM, i * 20.0, i * 4.0 + if (i >= 10) stopS else 0.0)
    })

    @Test fun `a traffic light shorter than 40 s does not slow the ghost either`() {
        // 30 s inside a 20 m step still averages 0.59 m/s, above the 0.5 m/s floor that catches long stops.
        for (stopS in listOf(10.0, 20.0, 30.0)) {
            val patch = PacePatch.build(listOf(rideWithLight("a", 1L, 0.0), rideWithLight("light", 2L, stopS)))
            for (pick in GhostPick.entries) {
                assertEquals("$pick $stopS s", 0.2, patch.pace(0.0, 205.0 * degPerM, 90.0, pick)!!, 1e-6)
            }
        }
    }

    @Test fun `a steep ramp is slow riding, not a stop`() {
        // 5 m/s, then 100 m at 1.2 m/s, then 5 m/s: every ramp step keeps its own pace.
        var t = 0.0
        val pts = (0..25).map { i ->
            if (i > 0) t += if (i in 11..15) 20.0 / 1.2 else 4.0
            TrackPointDto(0.0, i * 20.0 * degPerM, i * 20.0, t)
        }
        val patch = PacePatch.build(listOf(RecordedTrack("ramp", 1L, pts)))
        assertEquals(1 / 1.2, patch.pace(0.0, 250.0 * degPerM, 90.0, GhostPick.LAST)!!, 1e-6)
    }
}
