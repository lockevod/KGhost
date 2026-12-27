package com.enderthor.kghost.engine

/**
 * Decides when a RECOVERY re-lock of the rider's route position R is believed. The recovery matches ONE
 * GPS point (distance + heading), so riding a road of the route in reverse past a bend, or a street the
 * route uses twice, gives false locks that live a few metres (field log 2026-12-27: +60, +12 and +79 m of
 * R; the ghost jumped onto the outbound road and came head-on). Until a re-lock has advanced [CONFIRM_M]
 * along the route the rider is treated as STILL OFF-ROUTE, at [confirmed].
 *
 * Progress is R's own, never the odometer's: that one freezes when riding with the recording paused.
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

    /** R from the primary window or the bootstrap. Returns the metres advanced when this confirms a pending re-lock. */
    fun onLine(r: Double, odoM: Double, monoMs: Long, routeLenM: Double): Double? {
        if (startR.isNaN()) start(r)
        // The step cap keeps a hop of the projection from counting as riding; never crediting more than the
        // net advance keeps jitter while stopped from adding up; the floor keeps it from leaving a debt.
        val step = (r - lastR).coerceIn(-MAX_STEP_M, MAX_STEP_M)
        creditM = (creditM + step).coerceIn(0.0, (r - startR).coerceAtLeast(0.0))
        lastR = r
        // Near the end there may be no route left to earn the rest on (e.g. credit lost to a GPS gap).
        val enough = creditM >= CONFIRM_M || pending && nearEnd(r, routeLenM)
        val confirmsNow = pending && enough
        if (enough) {
            proven = true
            pending = false
        }
        if (!pending) confirmed = Position(r, odoM, monoMs)
        return if (confirmsNow) creditM else null
    }

    /** R from the recovery. [isSkip] = [RouteSkips.skipOf] from [confirmed] found a junction shortcut. */
    fun onRelock(r: Double, odoM: Double, monoMs: Long, routeLenM: Double, isSkip: Boolean): Verdict {
        val c = confirmed
        val verdict = when {
            c == null || !proven && !pending -> Verdict.UNPROVEN_BASE
            isSkip -> Verdict.SKIP
            nearEnd(r, routeLenM) -> Verdict.NEAR_END
            r - c.r in -windowBackM..(odoM - c.odoM).coerceIn(0.0, windowFwdMaxM) + windowFwdM -> Verdict.WINDOW
            else -> Verdict.PENDING
        }
        start(r)
        pending = verdict == Verdict.PENDING
        if (!pending) confirmed = Position(r, odoM, monoMs)
        return verdict
    }

    private fun nearEnd(r: Double, routeLenM: Double) = routeLenM - r <= CONFIRM_M

    private fun start(r: Double) {
        startR = r
        lastR = r
        creditM = 0.0
    }

    companion object {
        /** Longest false lock in 55 field re-locks: 79 m. */
        const val CONFIRM_M = 150.0

        /** Per 1 Hz tick: above any riding speed (108 km/h), below a hop to a neighbouring leg. */
        const val MAX_STEP_M = 30.0
    }
}
