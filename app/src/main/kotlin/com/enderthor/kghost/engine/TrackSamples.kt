package com.enderthor.kghost.engine

import com.enderthor.kghost.geo.LatLng
import com.enderthor.kghost.geo.Polyline
import com.enderthor.kghost.geo.RecordedTrack
import com.enderthor.kghost.geo.TrackPointDto
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** One historical pace sample at a point: where (lat/lng), heading (deg), and pace (s per metre). */
data class PaceSample(
    val lat: Double, val lng: Double,
    val bearingDeg: Double, val timePerM: Double,
    val trackId: String, val epoch: Long,
    /** The step contains a stop, so [timePerM] is not a riding pace. */
    val stopped: Boolean,
)

/**
 * Pure per-segment sample generator shared by [CorridorSeeder] (1D route grid) and PacePatch (2D map):
 * applies the spike/dwell guards, skips GPS-dropout gaps and curve-collapse segments, and DENSIFIES each
 * segment into anchors at <= [ANCHOR_SPACING_M] along the geodesic chord, carrying per-metre time + bearing.
 */
object TrackSamples {
    const val MATCH_RADIUS_M = 18.0
    const val BEARING_TOL_DEG = 45.0
    const val ANCHOR_SPACING_M = 12.0
    const val DROPOUT_GAP_M = 200.0
    const val CURVE_RATIO_MAX = 1.5

    /** [hidesStop]: a step holds a stop when it lost more than this many seconds... */
    const val STOP_MIN_LOSS_S = 8.0
    /** ...and took more than this many times what the pace around it predicts... */
    const val STOP_PACE_RATIO = 1.5
    /** ...judged by the median of this many steps on each side. */
    const val STOP_NEIGHBOURS = 3

    /**
     * True when step [i] (pts[i] -> pts[i+1]) hides a short stop, such as a red light. Points are kept every 20 m,
     * so a stop under ~40 s averages above [AGG_MIN_SPEED_MS] and looks like slow riding. What gives it away is
     * being slow ALONE: on a ramp the steps around it are slow too.
     * Measured on 1417 km of 1 Hz FITs: hidden stop time 14 318 s -> 2 439 s, 45 of 61 701 steps dropped wrongly.
     */
    fun hidesStop(pts: List<TrackPointDto>, i: Int): Boolean {
        val dt = pts[i + 1].timeS - pts[i].timeS
        if (dt <= STOP_MIN_LOSS_S) return false // nearly every step ends here, before the sort
        val near = ArrayList<Double>(2 * STOP_NEIGHBOURS)
        for (k in max(0, i - STOP_NEIGHBOURS)..min(pts.size - 2, i + STOP_NEIGHBOURS)) {
            if (k == i) continue
            val d = pts[k + 1].distanceM - pts[k].distanceM
            val t = pts[k + 1].timeS - pts[k].timeS
            if (d > 0.0 && d <= DROPOUT_GAP_M && t > 0.0 && d / t <= AGG_MAX_SPEED_MS) near += t / d
        }
        if (near.size < STOP_NEIGHBOURS) return false
        near.sort()
        val m = near.size / 2
        val pace = if (near.size % 2 == 0) (near[m - 1] + near[m]) / 2.0 else near[m]
        val expected = pace * (pts[i + 1].distanceM - pts[i].distanceM)
        return dt - expected > STOP_MIN_LOSS_S && dt > STOP_PACE_RATIO * expected
    }

    inline fun forEach(track: RecordedTrack, emit: (PaceSample) -> Unit) {
        val pts = track.points
        for (i in 0 until pts.size - 1) {
            val a = pts[i]; val b = pts[i + 1]
            val d = b.distanceM - a.distanceM
            val dt = b.timeS - a.timeS
            if (d <= 0.0 || dt <= 0.0) continue
            val speed = d / dt
            if (speed > AGG_MAX_SPEED_MS) continue
            var timePerM = dt / d
            if (speed < AGG_MIN_SPEED_MS) timePerM = 1.0 / AGG_MIN_SPEED_MS
            if (!timePerM.isFinite()) continue
            val chord = Polyline.haversineM(LatLng(a.lat, a.lng), LatLng(b.lat, b.lng))
            if (chord > DROPOUT_GAP_M) continue
            val stopped = speed <= AGG_MIN_SPEED_MS || hidesStop(pts, i)
            val bearing = Polyline.bearingDeg(LatLng(a.lat, a.lng), LatLng(b.lat, b.lng))
            val subAnchors = if (d > chord * CURVE_RATIO_MAX) 1 else max(1, ceil(chord / ANCHOR_SPACING_M).toInt())
            for (sIdx in 1..subAnchors) {
                val f = sIdx.toDouble() / subAnchors
                emit(PaceSample(a.lat + f * (b.lat - a.lat), a.lng + f * (b.lng - a.lng), bearing, timePerM, track.id, track.startedAtEpoch, stopped))
            }
        }
    }
}
