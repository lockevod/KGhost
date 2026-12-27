package com.enderthor.kghost.engine

/**
 * Route stretches the rider SKIPPED — a shortcut through a junction the route passes twice (field log
 * 2026-12-08: R re-locked 12773 → 14933 after 18 m ridden, no off-route). MARKER-ONLY: the number is
 * route-agnostic and never sees them. Without them the marker measures its lag in ROUTE time, which still
 * counts the skipped loop, so a trailing ghost was drawn up the loop the rider never rode (~1 km away).
 * With them the lag is measured in RIDDEN route time: the ghost stays on ground the rider covered and
 * crosses the junction from the skip's start to its end — two route points at most ridden + [JUNCTION_SLACK_M]
 * apart on the ground, so the hop is short.
 *
 * Only a recovery re-lock with little ridden, whose two ends are close on the ground, counts. A real off-route
 * detour (ridden metres comparable to the route jump) keeps the old behaviour, where the ghost follows the
 * route's branch; so does a GPS dropout whose odometer froze (the ends are far apart, or the hold outlasts
 * [MAX_SINCE_BASE_S]).
 */
object RouteSkips {
    /** Route advance beyond the ridden metres that makes a re-lock a skip (the primary window reaches +300). */
    const val MIN_SKIP_M = 300.0

    /** More ridden than this between losing and re-locking R is a detour, not a junction shortcut. */
    const val MAX_RIDDEN_M = 300.0

    /** Both R locks are within 40 m of the line, so a junction's two route points sit ≤ ridden + 2×40 m apart. */
    const val JUNCTION_SLACK_M = 100.0

    /** A junction shortcut re-locks within the 5-moving-tick recovery (~6-8 s in the field); a longer hold is
     *  a GPS dropout, whose odometer may have frozen while the rider covered the "skipped" span. */
    const val MAX_SINCE_BASE_S = 20.0

    /** The skipped route span [baseR, newR] a recovery re-lock implies, or null when it is not a skip.
     *  [endsApartM] = straight-line distance between the route points at [baseR] and [newR];
     *  [sinceBaseS] = monotonic seconds since R was last set to [baseR]. */
    fun skipOf(baseR: Double, newR: Double, riddenM: Double, endsApartM: Double, sinceBaseS: Double): Pair<Double, Double>? {
        val ridden = riddenM.coerceAtLeast(0.0) // the odometer is non-monotonic (coast snap-back)
        val isSkip = ridden <= MAX_RIDDEN_M && newR - baseR - ridden >= MIN_SKIP_M &&
            endsApartM <= ridden + JUNCTION_SLACK_M && sinceBaseS in 0.0..MAX_SINCE_BASE_S
        return if (isSkip) baseR to newR else null
    }

    /** Deeper than the primary window's back-step (120 m) inside a skip = the rider is riding it now. */
    const val PRUNE_MARGIN_M = 150.0

    /** Drops the skips the rider is now riding (he went back and took the part he had skipped), so they
     *  can't reactivate and pull the marker back when he passes their end. [fromR] = where the stretch that
     *  brought him to [riderR] began, when it was only believed afterwards (a held re-lock).
     *  R up to [PRUNE_MARGIN_M] behind a skip's end is window jitter at the rejoin, not riding it. */
    fun prune(skips: List<Pair<Double, Double>>, riderR: Double, fromR: Double = riderR): List<Pair<Double, Double>> =
        skips.filterNot { riderR > it.first && fromR < it.second - PRUNE_MARGIN_M }

    /** [skips] plus [skip], dropping every skip that ends after it starts (the rider came back and rewrote
     *  that part of the route) — keeps the list ascending and non-overlapping. */
    fun add(skips: List<Pair<Double, Double>>, skip: Pair<Double, Double>): List<Pair<Double, Double>> =
        skips.filter { it.second <= skip.first } + skip

    /**
     * Route time of a ghost [lagS] of RIDDEN time behind a rider at route time [riderT] (negative = ahead).
     * [skips] are (from, to) route times, ascending, non-overlapping, already [prune]d — so a rider past a
     * skip's start is past the skip, up to window jitter just behind its end (counting it there keeps the
     * marker from flipping into the loop and back while stopped at the rejoin). Skips the rider has not
     * reached are ignored, so with none applicable this is exactly `riderT - lagS`.
     * A ghost AHEAD ([lagS] ≤ 0) is on route the rider has not ridden: skips behind him cannot matter, so it is
     * exactly the old formula — which also keeps the BEHIND distance gap (derived from it) unchanged.
     */
    fun ghostRouteTime(riderT: Double, lagS: Double, skips: List<Pair<Double, Double>>): Double {
        if (lagS <= 0.0) return riderT - lagS
        val behind = skips.filter { it.first < riderT }
        var t = riderT - behind.sumOf { it.second - it.first } - lagS
        for ((from, to) in behind) {
            if (t >= from) t += to - from else break
        }
        return t
    }
}
