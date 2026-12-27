package com.enderthor.kghost.engine

import com.enderthor.kghost.engine.RelockGate.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Route positions are from the 2026-12-27 field log unless a test says otherwise. */
class RelockGateTest {
    private val len = 23297.0
    private val gate = RelockGate(windowBackM = 120.0, windowFwdM = 300.0, windowFwdMaxM = 400.0)
    private var odo = 0.0

    /** Rides [m] metres on the line from [from] in 5 m ticks; true when a pending re-lock got confirmed. */
    private fun ride(from: Double, m: Double, odoMoves: Boolean = true): Boolean {
        var confirmed = false
        var done = 0.0
        while (done < m) {
            done += 5.0
            if (odoMoves) odo += 5.0
            if (gate.onLine(from + done, odo, 0L, len) != null) confirmed = true
        }
        return confirmed
    }

    private fun relock(r: Double, isSkip: Boolean = false) = gate.onRelock(r, odo, 0L, len, isSkip)

    private fun relockNeighbour(r: Double) = gate.onRelock(r, odo, 0L, len, isSkip = false, neighbourLeg = true)

    /** Rode the line up to [r]: a proven position. */
    private fun provenAt(r: Double) {
        gate.onLine(r - 200.0, odo, 0L, len)
        ride(r - 200.0, 200.0)
        assertEquals(r, gate.confirmed!!.r, 0.0)
    }

    @Test fun `10h16 - a hairpin ridden in reverse is held and never confirmed`() {
        provenAt(16149.0)
        odo += 2160.0
        assertEquals(Verdict.PENDING, relock(3899.0))
        assertFalse(ride(3899.0, 60.0))
        assertTrue(gate.pending)
        assertEquals("the rider is still where he left the route", 16149.0, gate.confirmed!!.r, 0.0)
        // 10:23, the second bend: the credit starts over.
        odo += 2800.0
        assertEquals(Verdict.PENDING, relock(880.0))
        assertFalse(ride(880.0, 195.0))
    }

    @Test fun `09h59 - back beside the last confirmed position is accepted at once`() {
        provenAt(13100.0)
        assertEquals(Verdict.PENDING, relock(11627.0))
        ride(11627.0, 80.0)
        assertEquals(Verdict.WINDOW, relock(13065.0))
        assertFalse(gate.pending)
        assertEquals(13065.0, gate.confirmed!!.r, 0.0)
    }

    @Test fun `the window grows with the metres ridden since the CONFIRMED position, not since the candidate`() {
        provenAt(1000.0)
        odo += 390.0
        assertEquals(Verdict.PENDING, relock(5000.0))
        odo += 10.0
        gate.onLine(5010.0, odo, 0L, len)
        assertEquals(1000.0, gate.confirmed!!.r, 0.0)
        assertEquals(odo - 400.0, gate.confirmed!!.odoM, 0.0)
        assertEquals(Verdict.PENDING, relock(1701.0)) // limit: 1000 + 400 + 300
        assertEquals(Verdict.WINDOW, relock(1700.0))
    }

    @Test fun `08h24 - a wrong first lock at the route end is corrected at once`() {
        gate.onLine(23289.0, odo, 0L, len)
        gate.onLine(23297.0, odo, 0L, len)
        assertEquals(Verdict.UNPROVEN_BASE, relock(51.0))
        assertEquals(51.0, gate.confirmed!!.r, 0.0)
    }

    @Test fun `10h25 - a rejoin near the end is accepted, there is no room to prove it`() {
        provenAt(16149.0)
        assertEquals(Verdict.PENDING, relock(len - 201.0))
        assertEquals(Verdict.NEAR_END, relock(len - 200.0))
        assertEquals(len - 200.0, gate.confirmed!!.r, 0.0)
    }

    @Test fun `a pending rejoin is released on reaching the end band even if a GPS gap ate its credit`() {
        provenAt(16149.0)
        assertEquals(Verdict.PENDING, relock(len - 250.0))
        assertNull(gate.onLine(len - 201.0, odo, 0L, len))
        gate.onLine(len - 200.0, odo, 0L, len)
        assertFalse(gate.pending)
        assertEquals(len - 200.0, gate.confirmed!!.r, 0.0)
        assertEquals("proven from here on", Verdict.PENDING, relock(5000.0))
    }

    @Test fun `a junction shortcut is accepted at once`() {
        provenAt(11242.0)
        assertEquals(Verdict.SKIP, relock(13402.0, isSkip = true))
        assertFalse(gate.pending)
    }

    @Test fun `a genuine far rejoin is confirmed after 200 m, then the next re-lock starts from it`() {
        provenAt(2032.0)
        odo += 900.0
        assertEquals(Verdict.PENDING, relock(3701.0))
        assertFalse(ride(3701.0, 195.0))
        assertTrue(ride(3896.0, 5.0))
        assertFalse(gate.pending)
        assertEquals(3901.0, gate.confirmed!!.r, 0.0)
        assertEquals(Verdict.PENDING, relock(9000.0))
    }

    @Test fun `riding with the odometer frozen still confirms`() {
        // v1.3.0 user log: 2.1 km of route ridden while the recording was paused.
        provenAt(21548.0 - 5000.0)
        relock(5000.0)
        assertTrue(ride(5000.0, 200.0, odoMoves = false))
    }

    @Test fun `GPS jitter while stopped neither confirms nor leaves a debt`() {
        provenAt(13100.0)
        relock(11627.0)
        repeat(1500) { // 25 min
            listOf(11640.0, 11653.0, 11613.0).forEach { assertNull(gate.onLine(it, odo, 0L, len)) }
        }
        repeat(1500) { listOf(11600.0, 11587.0, 11627.0).forEach { assertNull(gate.onLine(it, odo, 0L, len)) } }
        assertNull("hours of jitter must not prepay a hop", gate.onLine(11900.0, odo, 0L, len))
        gate.onLine(11627.0, odo, 0L, len)
        assertTrue(gate.pending)
        assertTrue("riding on must confirm within ~200 m", ride(11627.0, 250.0))
    }

    @Test fun `a hop of the projection is not progress`() {
        provenAt(16149.0)
        relock(4000.0)
        assertNull(gate.onLine(4250.0, odo, 0L, len))
        assertTrue(gate.pending)
    }

    @Test fun `a second lap has to be proven before the route start counts`() {
        // Codex: one stray match at R=20 after the finish would latch the lap-2 hide for the rest of the ride.
        provenAt(len - 5.0)
        assertEquals(Verdict.PENDING, relock(20.0))
        assertEquals(len - 5.0, gate.confirmed!!.r, 0.0)
        assertTrue(ride(20.0, 200.0))
        assertTrue(gate.confirmed!!.r < len / 2)
    }

    @Test fun `the confirmed position carries its own odometer and clock`() {
        gate.onLine(100.0, 7.0, 70L, len)
        assertEquals(RelockGate.Position(100.0, 7.0, 70L), gate.confirmed)
        gate.onRelock(5000.0, 9.0, 90L, len, isSkip = false) // unproven base: accepted
        assertEquals(RelockGate.Position(5000.0, 9.0, 90L), gate.confirmed)
    }

    @Test fun `the window is capped and does not shrink when the odometer snaps back`() {
        provenAt(5000.0)
        odo += 5000.0
        assertEquals(Verdict.PENDING, relock(5701.0))
        assertEquals(Verdict.PENDING, relock(4879.0))
        odo -= 5100.0
        assertEquals(Verdict.WINDOW, relock(5300.0))
    }

    @Test fun `a neighbouring leg is confirmed too, after three times the distance`() {
        // An out-and-back drawn 15 m apart, GPS off towards the other direction: refusing would never end.
        provenAt(1000.0)
        assertEquals(Verdict.PENDING, relockNeighbour(5000.0))
        var at = 5000.0
        while (at < 5595.0) { at += 5.0; assertNull(gate.onLine(at, odo, 0L, len, neighbourLeg = true)) }
        assertEquals("where the stretch began", 5000.0, listOf(5600.0, 5605.0).firstNotNullOf { gate.onLine(it, odo, 0L, len, neighbourLeg = true) }, 0.0)
        assertFalse(gate.pending)
    }

    @Test fun `a neighbouring leg is never believed at once`() {
        provenAt(5000.0)
        assertNull("shortcut", gate.onRelock(7000.0, odo, 0L, len, isSkip = true, neighbourLeg = true))
        assertFalse("not adopted: nothing changes", gate.pending)
        assertEquals("near the end", Verdict.PENDING, relockNeighbour(len - 100.0))
        assertEquals("beside the confirmed position", Verdict.PENDING, relockNeighbour(5010.0))
        relockNeighbour(len - 250.0)
        gate.onLine(len - 100.0, odo, 0L, len, neighbourLeg = true)
        assertTrue("nor on reaching the end band", gate.pending)
    }

    @Test fun `rolling to the start beside the finish leg does not prove the finish`() {
        // Out-and-back: the first match is the last metres of the return leg, a neighbour of the road he is on.
        gate.onLine(len - 40.0, odo, 0L, len, neighbourLeg = true)
        assertNull(gate.onLine(len - 15.0, odo, 0L, len, neighbourLeg = true))
        assertNull(gate.confirmed)
        assertEquals("the real start is taken at once", Verdict.UNPROVEN_BASE, relock(100.0))
        assertEquals(100.0, gate.confirmed!!.r, 0.0)
    }

    @Test fun `a first position near the end shows on the first clean match, still unproven`() {
        // Codex: route reloaded 100 m before the end with the GPS off for a moment; 200 m can never be earned.
        gate.onLine(len - 100.0, odo, 0L, len, neighbourLeg = true)
        gate.onLine(len - 95.0, odo, 0L, len)
        assertFalse(gate.pending)
        assertEquals(len - 95.0, gate.confirmed!!.r, 0.0)
        gate.onLine(len - 90.0, odo, 0L, len)
        assertEquals(Verdict.UNPROVEN_BASE, relock(100.0))
    }

    @Test fun `a hop on a neighbouring leg earns a third of the step cap`() {
        provenAt(1000.0)
        relockNeighbour(5000.0)
        var ticks = 0
        while (gate.pending) { ticks++; gate.onLine(5000.0 + ticks * 90.0, odo, 0L, len, neighbourLeg = true) }
        assertEquals(20, ticks) // 200 m at 10 m a tick
    }

    @Test fun `a neighbouring leg with no route left to prove it is believed at the finish line`() {
        // Codex: rejoin 300 m before the end earns 100 m at most; the finish would never be seen.
        provenAt(9000.0)
        relockNeighbour(len - 300.0)
        var at = len - 300.0
        while (at < len - 35.0) { at += 5.0; assertNull(gate.onLine(at, odo, 0L, len, neighbourLeg = true)) }
        assertEquals(len - 300.0, gate.onLine(len - 30.0, odo, 0L, len, neighbourLeg = true)!!, 0.0)
        assertEquals(len - 30.0, gate.confirmed!!.r, 0.0)
    }

    @Test fun `a first position on a neighbouring leg shows nothing until proven`() {
        gate.onLine(338.0, odo, 0L, len, neighbourLeg = true)
        assertTrue(gate.pending)
        assertNull(gate.confirmed)
        assertEquals(Verdict.PENDING, relockNeighbour(500.0))
        assertEquals("a clean match replaces it at once", Verdict.UNPROVEN_BASE, relock(200.0))
        assertEquals(200.0, gate.confirmed!!.r, 0.0)
    }

    @Test fun `an accepted re-lock keeps the proof`() {
        provenAt(11242.0)
        relock(13402.0, isSkip = true)
        assertEquals(Verdict.PENDING, relock(5000.0))
    }

    @Test fun `reset forgets everything`() {
        provenAt(16149.0)
        relock(3899.0)
        gate.reset()
        assertFalse(gate.pending)
        assertNull(gate.confirmed)
        gate.onLine(10000.0, 0.0, 0L, len) // far past the old stretch: leftover start and credit would prove it
        gate.onLine(10005.0, 0.0, 0L, len)
        assertEquals("a fresh position is unproven again", Verdict.UNPROVEN_BASE, relock(9000.0))
    }
}
