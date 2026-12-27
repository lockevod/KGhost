package com.enderthor.kghost.geo

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Google encoded-polyline decoder + spherical geometry helpers. */
object Polyline {
    private const val EARTH_R_M = 6_371_000.0

    /** Decodes a Google encoded polyline (precision 5) into coordinates. */
    fun decode(encoded: String, precision: Int = 5): List<LatLng> {
        val factor = 10.0.pow(precision.toDouble())
        val out = ArrayList<LatLng>()
        var index = 0; var lat = 0; var lng = 0
        // The `index < encoded.length` guards on each inner do/while (and the break after the lat
        // group) make this tolerant of a TRUNCATED/corrupt polyline: a well-formed varint always ends
        // on a char with b < 0x20, so on valid input these guards never trip early and behaviour is
        // unchanged — but a route polyline cut short by the host no longer walks past the string end
        // and throws StringIndexOutOfBoundsException (which would abort the whole route load).
        while (index < encoded.length) {
            var result = 0; var shift = 0; var b: Int
            do { b = encoded[index++].code - 63; result = result or ((b and 0x1f) shl shift); shift += 5 } while (b >= 0x20 && index < encoded.length)
            lat += if (result and 1 != 0) (result shr 1).inv() else result shr 1
            if (index >= encoded.length) break // truncated mid-point: no lng group → drop the partial pair
            result = 0; shift = 0
            do { b = encoded[index++].code - 63; result = result or ((b and 0x1f) shl shift); shift += 5 } while (b >= 0x20 && index < encoded.length)
            // If the lng varint exited still on a continuation byte (b >= 0x20), the loop stopped only
            // because the string ended mid-group → the longitude is incomplete. Drop the partial pair
            // instead of appending a point with a corrupted lng (symmetric with the lat break above).
            if (b >= 0x20) break
            lng += if (result and 1 != 0) (result shr 1).inv() else result shr 1
            out.add(LatLng(lat / factor, lng / factor))
        }
        return out
    }

    /** Great-circle distance in metres. */
    fun haversineM(a: LatLng, b: LatLng): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val la1 = Math.toRadians(a.lat); val la2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(la1) * cos(la2) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_R_M * atan2(sqrt(h), sqrt(1 - h))
    }

    /** Initial great-circle bearing from [a] to [b] in degrees, normalised to [0, 360). */
    fun bearingDeg(a: LatLng, b: LatLng): Double {
        val la1 = Math.toRadians(a.lat); val la2 = Math.toRadians(b.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val y = sin(dLng) * cos(la2)
        val x = cos(la1) * sin(la2) - sin(la1) * cos(la2) * cos(dLng)
        val deg = Math.toDegrees(atan2(y, x))
        return (deg + 360.0) % 360.0
    }

    /** Smallest absolute circular difference between two compass bearings (deg), in [0, 180]. */
    fun bearingDiffDeg(a: Double, b: Double): Double {
        val raw = ((a - b) % 360.0 + 360.0) % 360.0
        return if (raw > 180.0) 360.0 - raw else raw
    }
}

/** A sampled point along a [PolylinePath]: its coordinate and the heading (deg, 0..360) there. */
data class RouteSample(val location: LatLng, val bearingDeg: Double)

/** Result of projecting a point onto a [PolylinePath]. */
data class Projection(val distanceAlongM: Double, val perpDistM: Double, val vertexIndex: Int)

/** A decoded route path with precomputed cumulative distances and point→path projection. */
class PolylinePath(val points: List<LatLng>) {
    init { require(points.size >= 2) { "PolylinePath needs at least 2 points" } }

    val cumulativeM: DoubleArray = DoubleArray(points.size).also { c ->
        for (i in 1 until points.size) c[i] = c[i - 1] + Polyline.haversineM(points[i - 1], points[i])
    }
    val totalM: Double get() = cumulativeM.last()

    // Per-SEGMENT constants, precomputed once alongside cumulativeM. Both are pure functions of the
    // polyline (segment i runs points[i] -> points[i + 1]), yet every projection scan below used to
    // recompute them per segment per call: `cos(toRadians(a.lat))` in all five, plus a whole
    // `Polyline.bearingDeg` (~10 transcendentals) in the two heading-gated ones. That is what made the
    // GLOBAL scans expensive — the marker BOOTSTRAP before the first lock and the off-route RECOVERY
    // both retry on EVERY tick for as long as they fail, so a rider who starts off the line or takes a
    // long detour paid O(points) trigonometry every second for the whole stretch. Reading them from
    // here leaves those scans as plain arithmetic. The values are stored, not re-derived, so every
    // scan returns bit-for-bit what it did before — the differential tests still hold.
    //
    // The import-time coverage scan does NOT go through the scans below: it runs
    // SegmentMatcher -> PointGrid.nearestPerpDistM, and PolylinePath.nearestPerpDistM is now only the
    // brute-force REFERENCE the differential tests compare against. That is why segMPerDegLng is
    // internal — PointGrid reads it directly, which is where the import-scale win actually lands.
    private val segBearingDeg = DoubleArray(points.size - 1) { Polyline.bearingDeg(points[it], points[it + 1]) }

    /** Internal so [PointGrid] — which holds this same path and indexes it with the SAME segment index
     *  (its `pts` is `path.points` verbatim, unclipped; the clip box only decides which segments get
     *  binned, never renumbers them) — can read it from its own per-query scan instead of recomputing
     *  the cosine. That scan is the one that actually runs at import scale. */
    internal val segMPerDegLng = DoubleArray(points.size - 1) { 111_320.0 * cos(Math.toRadians(points[it].lat)) }

    /**
     * Point + heading at cumulative route distance [distanceAlongM] (metres), clamped to
     * `[0, totalM]`. Linearly interpolates the coordinate within the containing segment; the bearing
     * is that segment's initial bearing. Used to place a marker (e.g. a ghost) on the map at a known
     * distance along the route.
     */
    fun sampleAt(distanceAlongM: Double): RouteSample {
        val d = distanceAlongM.coerceIn(0.0, totalM)
        // Binary search for the containing segment (first one whose far end cumulativeM[i+1] >= d),
        // matching the old linear scan byte-for-byte but O(log n) — this runs per-tick to place the
        // ghost marker, so on a long route it must not be an O(n) walk. coerceAtMost keeps i+1 valid
        // (the cap the linear scan applied via `points.size - 2`).
        val i = firstSegmentFrom(d).coerceAtMost(points.size - 2)
        val a = points[i]; val b = points[i + 1]
        val segLen = cumulativeM[i + 1] - cumulativeM[i]
        val f = if (segLen > 0.0) ((d - cumulativeM[i]) / segLen).coerceIn(0.0, 1.0) else 0.0
        val lat = a.lat + f * (b.lat - a.lat)
        val lng = a.lng + f * (b.lng - a.lng)
        return RouteSample(LatLng(lat, lng), segBearingDeg[i])
    }

    /**
     * Nearest projection of [p] onto the path. Uses an equirectangular local approximation for
     * the per-segment point→segment distance (accurate at the metre scale we care about), and
     * returns the cumulative distance-along of the projected foot point.
     */
    fun nearestProjection(p: LatLng): Projection =
        nearestProjectionInRange(p, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)

    /**
     * Allocation-free perpendicular distance (m) from the point ([pLat], [pLng]) to the nearest
     * segment of this path — the same value as `nearestProjection(LatLng(pLat, pLng)).perpDistM`,
     * but WITHOUT allocating a [LatLng] for the query or a [Projection] for the result.
     *
     * This is the hot path for the coverage scan in [SegmentMatcher]: it runs once per route
     * sample × per track (hundreds of thousands of times), and the only thing the caller needs is
     * "is the perpendicular distance below tolerance?". Returning a primitive `Double` here removes
     * the per-sample object churn that otherwise drives the GC storm.
     *
     * The arithmetic is byte-for-byte identical to [nearestProjectionInRange] over the full path
     * (infinite window), so the perpendicular distance it returns matches `nearestProjection`
     * exactly (proven by a differential test). Returns [Double.MAX_VALUE] only for the degenerate
     * empty path (cannot happen: the path requires >= 2 points).
     */
    fun nearestPerpDistM(pLat: Double, pLng: Double): Double {
        var bestPerp = Double.MAX_VALUE
        val pts = points
        val n = pts.size
        for (i in 0 until n - 1) {
            val a = pts[i]; val b = pts[i + 1]
            val mPerDegLat = 111_320.0
            val mPerDegLng = segMPerDegLng[i]
            val bx = (b.lng - a.lng) * mPerDegLng; val by = (b.lat - a.lat) * mPerDegLat
            val px = (pLng - a.lng) * mPerDegLng; val py = (pLat - a.lat) * mPerDegLat
            val segLen2 = bx * bx + by * by
            val t = if (segLen2 == 0.0) 0.0 else ((px * bx + py * by) / segLen2).coerceIn(0.0, 1.0)
            val fx = t * bx; val fy = t * by
            val perp = sqrt((px - fx) * (px - fx) + (py - fy) * (py - fy))
            if (perp < bestPerp) bestPerp = perp
        }
        return bestPerp
    }

    /**
     * Windowed, forward-biased projection used for live progress on out-and-back / self-overlapping
     * routes. Only considers route segments whose cumulative-distance range intersects the window
     * `[aroundDistanceM - backWindowM, aroundDistanceM + fwdWindowM]`.
     *
     * On a route A→B→A a point on the shared road is geometrically valid on BOTH the outbound and
     * the return vertex ranges, so the unwindowed [nearestProjection] returns the GLOBAL minimum and
     * GPS noise flips the winning pass tick-to-tick. Constraining the search to a window centred on
     * the previously known route-distance keeps the projection on the CURRENT pass: the other pass'
     * vertex range lies outside the window and is never considered.
     *
     * The asymmetric window (small back, larger forward) reflects that the rider moves forward along
     * the route between fixes; the small back window tolerates GPS jitter without allowing a snap
     * back onto an earlier pass.
     *
     * If the window is empty (e.g. all segments fall outside it) this falls back to a global scan so
     * the caller always gets a valid projection.
     */
    fun nearestProjectionNear(
        p: LatLng,
        aroundDistanceM: Double,
        backWindowM: Double,
        fwdWindowM: Double,
    ): Projection {
        val lo = aroundDistanceM - backWindowM
        val hi = aroundDistanceM + fwdWindowM
        val windowed = nearestProjectionInRange(p, lo, hi)
        // Empty window (no segment intersected it) -> sentinel perpDist; fall back to global.
        return if (windowed.perpDistM == Double.MAX_VALUE) nearestProjection(p) else windowed
    }

    /**
     * Like [nearestProjectionNear] but returns null when NO route segment intersects the window, instead
     * of silently falling back to a GLOBAL nearest scan. The global fallback can return a far point on
     * ANOTHER pass of a self-overlapping route; a caller that must stay on the current pass wants
     * "no projection in the window" to mean "don't trust GPS this tick" (use its fallback), NOT "here's
     * a point from somewhere else on the route". Only the projection that genuinely lies in the window
     * is ever returned.
     */
    fun nearestProjectionInWindowOrNull(
        p: LatLng,
        aroundDistanceM: Double,
        backWindowM: Double,
        fwdWindowM: Double,
    ): Projection? {
        val windowed = nearestProjectionInRange(p, aroundDistanceM - backWindowM, aroundDistanceM + fwdWindowM)
        return if (windowed.perpDistM == Double.MAX_VALUE) null else windowed
    }

    /**
     * Allocation-free equivalent of the WINDOWED part of [nearestProjectionNear], for the hot
     * per-point chain walk in [com.enderthor.kghost.geo.SegmentMatcher] (O(track points × seeds)
     * calls, where allocating a [Projection] per call dominated GC during route matching). Writes the
     * windowed nearest projection's `distanceAlongM` into `out[0]` and `perpDistM` into `out[1]` and
     * returns true; returns false when NO segment intersects the window (best perp stays MAX_VALUE) —
     * the SAME condition under which [nearestProjectionNear] falls back to the global
     * [nearestProjection], so the caller takes that identical fallback. The arithmetic and candidate
     * set are byte-for-byte those of [nearestProjectionInRange] (proven by PolylineProjectionIntoDiffTest).
     */
    fun nearestProjectionNearInto(
        pLat: Double,
        pLng: Double,
        aroundDistanceM: Double,
        backWindowM: Double,
        fwdWindowM: Double,
        out: DoubleArray,
    ): Boolean {
        val windowLoM = aroundDistanceM - backWindowM
        val windowHiM = aroundDistanceM + fwdWindowM
        var bestAlong = 0.0
        var bestPerp = Double.MAX_VALUE
        val start = firstSegmentFrom(windowLoM)
        for (i in start until points.size - 1) {
            val segLoM = cumulativeM[i]; val segHiM = cumulativeM[i + 1]
            if (segLoM > windowHiM) break
            if (segHiM < windowLoM) continue
            val a = points[i]; val b = points[i + 1]
            // Arithmetic mirrors nearestProjectionInRange EXACTLY (same ops, same order, the explicit
            // ax=ay=0 origin) so the result is bit-for-bit identical — verified by PolylineProjectionIntoDiffTest.
            val mPerDegLat = 111_320.0
            val mPerDegLng = segMPerDegLng[i]
            val ax = 0.0; val ay = 0.0
            val bx = (b.lng - a.lng) * mPerDegLng; val by = (b.lat - a.lat) * mPerDegLat
            val px = (pLng - a.lng) * mPerDegLng; val py = (pLat - a.lat) * mPerDegLat
            val segLen2 = (bx - ax) * (bx - ax) + (by - ay) * (by - ay)
            val t = if (segLen2 == 0.0) 0.0 else (((px - ax) * (bx - ax) + (py - ay) * (by - ay)) / segLen2).coerceIn(0.0, 1.0)
            val fx = ax + t * (bx - ax); val fy = ay + t * (by - ay)
            val perp = sqrt((px - fx) * (px - fx) + (py - fy) * (py - fy))
            if (perp < bestPerp) {
                bestPerp = perp
                bestAlong = cumulativeM[i] + t * (cumulativeM[i + 1] - cumulativeM[i])
            }
        }
        if (bestPerp == Double.MAX_VALUE) return false
        out[0] = bestAlong
        out[1] = bestPerp
        return true
    }

    /**
     * Core projection scan restricted to segments whose `[cumulativeM[i], cumulativeM[i + 1]]`
     * range intersects `[windowLoM, windowHiM]`. With an infinite window this is the plain global
     * nearest projection.
     */
    /**
     * Index of the first segment `i` (in `0 until points.size - 1`) whose far end
     * `cumulativeM[i + 1] >= [windowLoM]` — i.e. the first segment that can intersect a window
     * starting at [windowLoM]. Lower-bound binary search over the non-decreasing `cumulativeM`
     * (searching `cumulativeM[1 .. size-1]`, the far ends). Returns `points.size - 1` (an empty loop
     * range) when every segment ends before [windowLoM]. For `windowLoM == NEGATIVE_INFINITY` this is
     * 0, leaving the global scan unchanged.
     */
    private fun firstSegmentFrom(windowLoM: Double): Int {
        // Search far ends cumulativeM[hi] for hi in 1 .. size-1 (segment index = hi - 1).
        var lo = 1
        var hi = points.size // exclusive
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cumulativeM[mid] >= windowLoM) hi = mid else lo = mid + 1
        }
        // lo is the smallest far-end index with cumulativeM[lo] >= windowLoM, or size if none.
        return (lo - 1).coerceAtMost(points.size - 1)
    }

    /**
     * Bootstrap pass-disambiguation by HEADING. On a self-overlapping route two passes share the same
     * road, so a GPS point projects equally onto BOTH — the nearest-by-perp pick is then a coin-flip
     * and, latched into the invariant D0, offsets the gap for the whole ride. The rider's heading
     * resolves it: the two passes run in OPPOSITE directions, so only the pass whose route bearing
     * matches the rider's travel direction is real. Scans the window `[around−back, around+fwd]` and
     * returns the SMALLEST-perp segment with perp ≤ [maxPerpM] AND bearing within [maxHeadingDiffDeg] of
     * [headingDeg]; null if none qualifies (caller falls back to the plain nearest). Only meaningful
     * while moving with a valid heading.
     */
    fun nearestProjectionByHeadingInWindowOrNull(
        p: LatLng,
        headingDeg: Double,
        aroundDistanceM: Double,
        backWindowM: Double,
        fwdWindowM: Double,
        maxPerpM: Double,
        maxHeadingDiffDeg: Double,
    ): Projection? {
        val windowLoM = aroundDistanceM - backWindowM
        val windowHiM = aroundDistanceM + fwdWindowM
        var best: Projection? = null
        val start = firstSegmentFrom(windowLoM)
        for (i in start until points.size - 1) {
            val segLoM = cumulativeM[i]; val segHiM = cumulativeM[i + 1]
            if (segLoM > windowHiM) break
            if (segHiM < windowLoM) continue
            val a = points[i]; val b = points[i + 1]
            // Direction filter: skip a segment whose bearing doesn't match the rider's heading (the
            // opposite pass of an overlap is ~180° off). Cheap reject before the perp math.
            if (Polyline.bearingDiffDeg(segBearingDeg[i], headingDeg) > maxHeadingDiffDeg) continue
            val mPerDegLat = 111_320.0
            val mPerDegLng = segMPerDegLng[i]
            val bx = (b.lng - a.lng) * mPerDegLng; val by = (b.lat - a.lat) * mPerDegLat
            val px = (p.lng - a.lng) * mPerDegLng; val py = (p.lat - a.lat) * mPerDegLat
            val segLen2 = bx * bx + by * by
            val t = if (segLen2 == 0.0) 0.0 else clipToWindow((px * bx + py * by) / segLen2, i, windowLoM, windowHiM)
            val fx = t * bx; val fy = t * by
            val perp = sqrt((px - fx) * (px - fx) + (py - fy) * (py - fy))
            if (perp <= maxPerpM && (best == null || perp < best.perpDistM)) {
                val along = cumulativeM[i] + t * (cumulativeM[i + 1] - cumulativeM[i])
                best = Projection(along, perp, i)
            }
        }
        return best
    }

    /**
     * GLOBAL re-acquire for the marker rail that REFUSES TO GUESS — recovers R after the rider goes off
     * the windowed line (a shortcut rejoin far ahead), without ever latching a wrong pass. Scans the whole
     * route for segments with perp ≤ [maxPerpM] AND bearing within [maxHeadingDiffDeg] of [headingDeg], and
     * returns the smallest-perp candidate ONLY IF the qualifying candidates form ONE CONTIGUOUS CLUSTER —
     * no along-route GAP between consecutive candidates exceeds [gapMarginM] (a bigger gap = a second,
     * distinct pass of a self-overlap), AND the whole cluster spans ≤ [spanCapM] (backstop against a chain
     * of near-contiguous passes). Because the candidate set is derived from route GEOMETRY around ONE GPS
     * point (not GPS samples over time), scatter translates the cluster but cannot open a spurious internal
     * gap — so a small [gapMarginM] cleanly separates one pass (adjacent-segment gaps ≤ ~40 m) from two
     * passes (a gap of the whole route length between them), WITHOUT false-refusing a long contiguous curl
     * (roundabout/spiral) the way a plain span threshold would. Returns null when there is NO candidate
     * (off-route) OR the geometry is ambiguous → the caller HOLDS the icon and the teleport-proof number
     * carries. Nothing wrong is ever RETAINED → the round-1..4 marker-latch family is structurally
     * impossible, and the residual worst-case icon error is bounded by [spanCapM] (≤ ~GPS accuracy typical).
     */
    fun nearestProjectionByHeadingUnambiguousOrNull(
        p: LatLng,
        headingDeg: Double,
        maxPerpM: Double,
        maxHeadingDiffDeg: Double,
        gapMarginM: Double,
        spanCapM: Double,
    ): Projection? {
        var best: Projection? = null
        val alongs = ArrayList<Double>()
        for (i in 0 until points.size - 1) {
            val a = points[i]; val b = points[i + 1]
            if (Polyline.bearingDiffDeg(segBearingDeg[i], headingDeg) > maxHeadingDiffDeg) continue
            val mPerDegLat = 111_320.0
            val mPerDegLng = segMPerDegLng[i]
            val bx = (b.lng - a.lng) * mPerDegLng; val by = (b.lat - a.lat) * mPerDegLat
            val px = (p.lng - a.lng) * mPerDegLng; val py = (p.lat - a.lat) * mPerDegLat
            val segLen2 = bx * bx + by * by
            val t = if (segLen2 == 0.0) 0.0 else ((px * bx + py * by) / segLen2).coerceIn(0.0, 1.0)
            val fx = t * bx; val fy = t * by
            val perp = sqrt((px - fx) * (px - fx) + (py - fy) * (py - fy))
            if (perp <= maxPerpM) {
                val along = cumulativeM[i] + t * (cumulativeM[i + 1] - cumulativeM[i])
                if (best == null || perp < best.perpDistM) best = Projection(along, perp, i)
                alongs.add(along)
            }
        }
        val b0 = best ?: return null
        if (alongs.size == 1) return b0
        alongs.sort()
        // CIRCULAR contiguity. On a closed/near-closed loop the start (~0) and finish (~routeLen) are the
        // SAME place, so candidates there straddle the 0/routeLen seam and a LINEAR span would be ~routeLen
        // even though it's one physical cluster. So treat the route as a ring: count the gaps between
        // consecutive candidates INCLUDING the wrap gap (last→first via the route length). Exactly ONE gap
        // > gapMarginM ⇒ one contiguous cluster (that gap is the empty rest-of-route arc, wherever it sits,
        // seam or not); ≥2 ⇒ ≥2 distinct passes ⇒ ambiguous. The cluster's own circular extent (route length
        // minus the largest gap) is the span backstop against a tight chain of near-contiguous passes.
        var maxGap = 0.0
        var bigGaps = 0
        for (j in 1 until alongs.size) {
            val g = alongs[j] - alongs[j - 1]
            if (g > maxGap) maxGap = g
            if (g > gapMarginM) bigGaps++
        }
        val wrapGap = totalM - alongs.last() + alongs.first()
        if (wrapGap > maxGap) maxGap = wrapGap
        if (wrapGap > gapMarginM) bigGaps++
        return if (bigGaps >= 2 || (totalM - maxGap) > spanCapM) null else b0
    }

    /**
     * True when another piece of the route, in ANY direction, is clearly closer to [p] than a match [perpM]
     * away: the rider is on THAT road, riding it the other way, and the match is a neighbouring leg.
     */
    fun hasCloserRoad(p: LatLng, perpM: Double, marginM: Double): Boolean = perpM > nearestProjection(p).perpDistM + marginM

    /**
     * Fraction [t] along segment [i], kept on the segment AND inside the window: on a long straight that only
     * overlaps the window, the free foot point can lie hundreds of metres outside it.
     */
    private fun clipToWindow(t: Double, i: Int, windowLoM: Double, windowHiM: Double): Double {
        val lenM = cumulativeM[i + 1] - cumulativeM[i]
        if (lenM <= 0.0) return 0.0
        return t.coerceIn(((windowLoM - cumulativeM[i]) / lenM).coerceIn(0.0, 1.0), ((windowHiM - cumulativeM[i]) / lenM).coerceIn(0.0, 1.0))
    }

    private fun nearestProjectionInRange(p: LatLng, windowLoM: Double, windowHiM: Double): Projection {
        var best = Projection(0.0, Double.MAX_VALUE, 0)
        // Window the scan: only segments whose `[cumulativeM[i], cumulativeM[i+1]]` intersects
        // `[windowLoM, windowHiM]` can win, exactly as the skip-condition below selects. Because
        // `cumulativeM` is non-decreasing, those segments form one contiguous index range, so we can
        // binary-search the first eligible index and BREAK past the last instead of touching every
        // segment. This visits the IDENTICAL set of candidate segments as the old full scan (which
        // `continue`d the out-of-window ones), so the resulting `best` is identical. For an infinite
        // window (the plain global projection) `start` is 0 and the break never fires -> unchanged.
        val start = firstSegmentFrom(windowLoM)
        for (i in start until points.size - 1) {
            val segLoM = cumulativeM[i]; val segHiM = cumulativeM[i + 1]
            // No later segment can intersect the window once its start passes windowHiM.
            if (segLoM > windowHiM) break
            // Defensive: this matches the old skip-condition exactly (always false for i >= start
            // except the infinite-window NEGATIVE_INFINITY case, where it is also false).
            if (segHiM < windowLoM) continue

            val a = points[i]; val b = points[i + 1]
            // Local metric plane (metres) centred at `a`.
            val mPerDegLat = 111_320.0
            val mPerDegLng = segMPerDegLng[i]
            val ax = 0.0; val ay = 0.0
            val bx = (b.lng - a.lng) * mPerDegLng; val by = (b.lat - a.lat) * mPerDegLat
            val px = (p.lng - a.lng) * mPerDegLng; val py = (p.lat - a.lat) * mPerDegLat
            val segLen2 = (bx - ax) * (bx - ax) + (by - ay) * (by - ay)
            val t = if (segLen2 == 0.0) 0.0 else (((px - ax) * (bx - ax) + (py - ay) * (by - ay)) / segLen2).coerceIn(0.0, 1.0)
            val fx = ax + t * (bx - ax); val fy = ay + t * (by - ay)
            val perp = sqrt((px - fx) * (px - fx) + (py - fy) * (py - fy))
            if (perp < best.perpDistM) {
                val along = cumulativeM[i] + t * (cumulativeM[i + 1] - cumulativeM[i])
                best = Projection(along, perp, i)
            }
        }
        return best
    }
}
