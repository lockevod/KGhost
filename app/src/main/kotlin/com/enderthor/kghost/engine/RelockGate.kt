package com.enderthor.kghost.engine

/**
 * Decides when a RECOVERY re-lock of the rider's route position R is believed. The recovery matches ONE
 * GPS point (distance + heading), so riding a road of the route in reverse past a bend, or a street the
 * route uses twice, gives false locks that live a few metres (field log 2026-12-27: +60, +12 and +79 m of
 * R; the ghost jumped onto the outbound road and came head-on). Until a re-lock has advanced [CONFIRM_M]
 * along the route the rider is treated as STILL OFF-ROUTE, at [confirmed].
 *
 * Progress is R's own, never the odometer's: that one freezes when riding with the recording paused.
 *
 * `neighbourLeg` = another piece of the route is clearly closer than the match. Usually he is on THAT one,
 * riding it the other way, so progress there counts 1/[NEIGHBOUR_DIVISOR]. It is not refused outright: on an
 * out-and-back drawn a few metres apart a GPS offset looks the same for kilometres of a genuine rejoin.
 */
class RelockGate(
    private val windowBackM: Double,
    private val windowFwdM: Double,
    private val windowFwdMaxM: Double,
) {
    /** A believed route position, with the odometer and monotonic clock captured WITH it. */
    data class Position(val r: Double, val odoM: Double, val monoMs: Long)

    enum class Verdict {
        /** The current position never proved itself (a wrong first lock, e.g. the end of a closed loop). */
        UNPROVEN_BASE,

        /** A junction shortcut from the confirmed position, see [RouteSkips]. */
        SKIP,

        /** Too close to the route end to ever advance [CONFIRM_M]. */
        NEAR_END,

        /** Back where the confirmed position's own odometer window expects the rider. */
        WINDOW,

        /** Not believed yet: held until it advances [CONFIRM_M]. */
        PENDING,
    }

    @Volatile var confirmed: Position? = null
        private set

    @Volatile var pending: Boolean = false
        private set

    // The stretch being ridden since the last (re-)lock.
    @Volatile private var proven = false
    @Volatile private var startR = Double.NaN
    @Volatile private var lastR = Double.NaN
    @Volatile private var creditM = 0.0

    fun reset() {
        confirmed = null
        pending = false
        proven = false
        start(Double.NaN)
    }

    /**
     * R from the primary window or the bootstrap. Returns the R the stretch started at when this confirms a
     * pending re-lock. A bootstrap on a neighbouring leg is pending too: nothing is [confirmed] until proven.
     */
    fun onLine(r: Double, odoM: Double, monoMs: Long, routeLenM: Double, neighbourLeg: Boolean = false): Double? {
        if (startR.isNaN()) {
            start(r)
            pending = neighbourLeg
        }
        // The step cap keeps a hop of the projection from counting as riding; never crediting more than the
        // net advance keeps jitter while stopped from adding up; the floor keeps it from leaving a debt.
        val step = (r - lastR).coerceIn(-MAX_STEP_M, MAX_STEP_M) / if (neighbourLeg) NEIGHBOUR_DIVISOR else 1.0
        creditM = (creditM + step).coerceIn(0.0, (r - startR).coerceAtLeast(0.0))
        lastR = r
        // Near the end there may be no route left to earn the rest on (e.g. credit lost to a GPS gap).
        // A neighbouring leg waits for the finish line itself: beside it, either road is the finish.
        val atEnd = routeLenM - r <= if (neighbourLeg) FINISH_M else CONFIRM_M
        // A FIRST position that starts there may be the rider rolling to the start of an out-and-back: it takes a
        // clean match, and even then it is not proven, so the real start corrects it at once.
        val firstAtEnd = confirmed == null && startR >= routeLenM - CONFIRM_M
        val enough = creditM >= CONFIRM_M || pending && atEnd && !(neighbourLeg && firstAtEnd)
        val confirmsNow = pending && enough
        if (enough) {
            proven = !firstAtEnd
            pending = false
        }
        if (!pending) confirmed = Position(r, odoM, monoMs)
        return if (confirmsNow) startR else null
    }

    /**
     * R from the recovery. [isSkip] = [RouteSkips.skipOf] from [confirmed] found a junction shortcut. A match on
     * a neighbouring leg is never believed at once; null = not adopted, a shortcut there waits for a cleaner match.
     */
    fun onRelock(
        r: Double, odoM: Double, monoMs: Long, routeLenM: Double, isSkip: Boolean, neighbourLeg: Boolean = false,
    ): Verdict? {
        if (neighbourLeg && isSkip) return null
        val c = confirmed
        val verdict = when {
            neighbourLeg -> Verdict.PENDING
            c == null || !proven -> Verdict.UNPROVEN_BASE
            isSkip -> Verdict.SKIP
            routeLenM - r <= CONFIRM_M -> Verdict.NEAR_END
            r - c.r in -windowBackM..(odoM - c.odoM).coerceIn(0.0, windowFwdMaxM) + windowFwdM -> Verdict.WINDOW
            else -> Verdict.PENDING
        }
        start(r)
        pending = verdict == Verdict.PENDING
        if (!pending) confirmed = Position(r, odoM, monoMs)
        return verdict
    }

    private fun start(r: Double) {
        startR = r
        lastR = r
        creditM = 0.0
    }

    companion object {
        /**
         * Longest false lock in 55 field re-locks: 79 m. Recorded rides replayed backwards (~1100 km) gave 35
         * false confirmations at 150 m, 23 at 200 and 12 at 300, each metre delaying a genuine far rejoin as much.
         */
        const val CONFIRM_M = 200.0

        /** Per 1 Hz tick: above any riding speed (108 km/h), below a hop to a neighbouring leg. */
        const val MAX_STEP_M = 30.0

        /** Hairpin legs are short; a leg still matching after 3 x [CONFIRM_M] is the rider's own. */
        const val NEIGHBOUR_DIVISOR = 3.0

        /** Above one tick of riding, so the line is not stepped over. */
        const val FINISH_M = 30.0
    }
}
