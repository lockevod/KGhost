package com.enderthor.kghost.extension

import android.os.SystemClock
import com.enderthor.kghost.BuildConfig
import com.enderthor.kghost.FileLogTree
import com.enderthor.kghost.R
import com.enderthor.kghost.data.KGhostConfig
import com.enderthor.kghost.data.reconcileOwed
import com.enderthor.kghost.datatype.GapGraphicDataType
import com.enderthor.kghost.datatype.GapNumericDataType
import com.enderthor.kghost.datatype.GapStreamDataType
import com.enderthor.kghost.engine.CadenceProbe
import com.enderthor.kghost.engine.CoastQuality
import com.enderthor.kghost.engine.CoastingEstimator
import com.enderthor.kghost.engine.RelockGate
import com.enderthor.kghost.engine.RouteSkips
import com.enderthor.kghost.engine.RaceComparator
import com.enderthor.kghost.engine.RouteGapPublication
import com.enderthor.kghost.engine.chooseComparator
import com.enderthor.kghost.engine.historyCoverage
import com.enderthor.kghost.engine.gateResume
import com.enderthor.kghost.engine.GateResume
import com.enderthor.kghost.engine.routeGapPublication
import com.enderthor.kghost.engine.GpsHealth
import com.enderthor.kghost.engine.GapCalculator
import com.enderthor.kghost.engine.GapState
import com.enderthor.kghost.engine.GapStateHolder
import com.enderthor.kghost.engine.GhostCurve
import com.enderthor.kghost.engine.GhostPick
import com.enderthor.kghost.engine.LiveSegment
import com.enderthor.kghost.engine.RenderPrefs
import com.enderthor.kghost.engine.RouteGenGate
import com.enderthor.kghost.engine.RouteGhost
import com.enderthor.kghost.engine.SegmentInfoHolder
import com.enderthor.kghost.engine.EffectiveProfile
import com.enderthor.kghost.engine.resolveProfile
import com.enderthor.kghost.engine.learnProfile
import com.enderthor.kghost.engine.StalenessLogic
import com.enderthor.kghost.engine.GhostPaceSource
import com.enderthor.kghost.engine.toInfo
import com.enderthor.kghost.engine.AGG_MIN_LAPS
import com.enderthor.kghost.engine.CorridorSeeder
import com.enderthor.kghost.engine.VpOrigin
import com.enderthor.kghost.engine.startVpOrigin
import com.enderthor.kghost.engine.VpOriginDecision
import com.enderthor.kghost.engine.vpOriginDecision
import com.enderthor.kghost.engine.vpOriginCoherent
import com.enderthor.kghost.engine.savedRecently
import com.enderthor.kghost.engine.inactiveTick
import com.enderthor.kghost.engine.vpRaceGap
import com.enderthor.kghost.engine.raceCheckpoint
import com.enderthor.kghost.engine.GhostIntegrator
import com.enderthor.kghost.engine.RaceStepState
import com.enderthor.kghost.engine.advanceRace
import com.enderthor.kghost.engine.NoRouteAction
import com.enderthor.kghost.engine.noRouteAction
import com.enderthor.kghost.engine.postRouteGap
import com.enderthor.kghost.engine.postRouteStep
import com.enderthor.kghost.engine.GradePace
import com.enderthor.kghost.engine.PacePatch
import com.enderthor.kghost.engine.PerRouteAggregate
import com.enderthor.kghost.engine.SegmentInfo
import com.enderthor.kghost.engine.shouldReseed
import com.enderthor.kghost.geo.AggregateStore
import com.enderthor.kghost.geo.atomicWriteText
import com.enderthor.kghost.geo.BBox
import com.enderthor.kghost.geo.TIDY_RULE_VERSION
import com.enderthor.kghost.geo.GradePaceStore
import com.enderthor.kghost.geo.LibraryLock
import com.enderthor.kghost.geo.LatLng
import com.enderthor.kghost.geo.Polyline
import com.enderthor.kghost.geo.PolylinePath
import com.enderthor.kghost.geo.Projection
import com.enderthor.kghost.geo.TrackRecorder
import com.enderthor.kghost.geo.TrackStore
import com.enderthor.kghost.geo.TrackStorage
import com.enderthor.kghost.geo.routeKeyOf
import com.enderthor.kghost.import_.HistoryImportRunner
import com.enderthor.kghost.import_.ReplayFits
import com.enderthor.kghost.managers.ConfigurationManager
import com.enderthor.kghost.managers.PermAlertState
import com.enderthor.kghost.managers.PermissionAlertSchedule
import com.enderthor.kghost.managers.StoragePermission
import com.enderthor.kghost.managers.UpdateChecker
import com.enderthor.kghost.map.GhostMapPresenter
import com.enderthor.kghost.map.MapGlide
import com.enderthor.kghost.map.GhostMarker
import com.enderthor.kghost.map.ghostIconRes
import com.enderthor.kghost.map.ghostIconRotates
import com.enderthor.kghost.data.GhostSize
import com.enderthor.kghost.map.ghostSizeForZoom
import com.enderthor.kghost.map.MapEmit
import com.enderthor.kghost.map.decideMapEmit
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.extension.KarooExtension
import io.hammerhead.karooext.internal.Emitter
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.HideSymbols
import io.hammerhead.karooext.models.HardwareType
import io.hammerhead.karooext.models.InRideAlert
import java.io.File
import io.hammerhead.karooext.models.MapEffect
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.ShowSymbols
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.Symbol
import io.hammerhead.karooext.models.SystemNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import timber.log.Timber


/**
 * Central orchestrator for the KGhost extension.
 *
 * Connects the [KarooSystemService] streams to the pure gap engine and publishes results to
 * [GapStateHolder] (and, in route mode, [SegmentInfoHolder]):
 *  - Subscribes to [RideState]. Work only happens while `Recording`. `Idle` stops the tick and
 *    clears the state; `Paused` freezes the tick (the time clock is driven by `ELAPSED_TIME`,
 *    which the ride app pauses on its own, so there is nothing to reset).
 *  - While recording, runs a ~1 Hz tick that combines the `DISTANCE`, `ELAPSED_TIME` and `SPEED`
 *    streams. The tick has two modes:
 *      * **① Ghost Pace mode** (default, when no route is loaded or racing is disabled):
 *        feeds the DISTANCE stream through a [CoastingEstimator] (dead-reckoning during brief GPS
 *        loss) + a cached [GhostPaceSource] curve into [GapCalculator].
 *      * **② Route mode** (when a navigated route is loaded and `raceEnabled`): the gap NUMBER comes
 *        from [GhostIntegrator] (route-agnostic, so it cannot teleport); the rider's ROUTE position —
 *        which only places the map MARKER — is projected from the GPS fix onto the loaded polyline.
 *        Publishes which recorded [LiveSegment] is currently active to [SegmentInfoHolder] — used
 *        only to show the data fields' SEG (racing your past self) vs GP (fixed-pace Ghost Pace) tag.
 *  - Subscribes to the navigation state. On `NavigatingRoute` (route mode ②), it decodes the route
 *    polyline, loads candidate recorded tracks, and runs [SegmentMatcher] to build the live
 *    segments. On `Idle`/`NavigatingToDestination`, route mode is cleared and the tick falls back
 *    to ① Ghost Pace behavior.
 *  - Subscribes to the GPS location stream and records the ride history (decimated) to the
 *    [TrackStore] at ride end, when `autoRecord` is on. That history is what later route loads
 *    match against.
 *
 * All work runs on `Dispatchers.Main + SupervisorJob` owned by this service; the heavier
 * route-matching and file IO are dispatched off Main onto `Dispatchers.Default`/`Dispatchers.IO`.
 */
// The extension id "kghost" MUST match res/xml/extension_info.xml (id="kghost"); the version is taken
// from the build's versionName so it never drifts from the released build (was a stale hardcoded "0.1.0").
class KGhostExtension : KarooExtension("kghost", BuildConfig.VERSION_NAME) {

    companion object {
        @Volatile
        var instance: KGhostExtension? = null
            private set

        /** Update notice (ported from KSafe). Wait after boot for the Karoo/phone link to come up,
         *  then retry a few times on no-internet before giving up until the next boot. */
        private const val UPDATE_CHECK_STARTUP_DELAY_MS = 45_000L
        private const val UPDATE_CHECK_MAX_RETRIES = 4
        private const val UPDATE_CHECK_RETRY_DELAY_MS = 5 * 60_000L
        private const val UPDATE_CHECK_HTTP_TIMEOUT_MS = 15_000L
        /** Show the notice at most once every this many days. */
        private const val UPDATE_NOTICE_MIN_DAYS = 3L
        /** Must be raw.githubusercontent.com, NOT a releases/latest/download URL: that one answers with
         *  a 302, which the Karoo httpRequest treats as a failure. */
        private const val UPDATE_MANIFEST_URL =
            "https://raw.githubusercontent.com/lockevod/KGhost/main/app/manifest.json"

        /** Tick cadence. The ride app advances its record timer at ~1 Hz. */
        private const val REFRESH_MS = 1000L

        /** How often the stream-cadence diagnostic prints mid-ride. Long: the point is one summary
         *  per ride, the periodic copy only exists so a power-off does not lose everything. */
        private const val CADENCE_LOG_MS = 600_000L

        /** Stable id for the ghost map symbol — re-emitting the same id MOVES the marker. */
        private const val GHOST_SYMBOL_ID = "kghost-ghost"

        /**
         * Minimum movement (m) before re-emitting ShowSymbols. Small (0.5 m) because the ghost
         * position is purely time-based and noise-free — there is no GPS jitter to suppress, so a
         * large threshold would only stutter/freeze a slow ghost. This just skips a truly-stationary
         * re-emit (the heartbeat re-asserts those). Movement-per-emit at [MAP_REFRESH_MS]: ~1.6 m at
         * 8 m/s, ~0.4 m at 2 m/s.
         */
        private const val MARKER_MIN_MOVE_M = 0.5

        /**
         * Ghost map-marker refresh cadence (ms) on the Karoo 3. The marker is interpolated and re-emitted
         * at this rate (~5 Hz) by a dedicated loop, INDEPENDENT of the 1 Hz gap tick — the ghost position
         * is a pure function of elapsed ride time, so it can be sampled between ticks without any new GPS.
         * This is what makes the ghost glide instead of hopping once per second. The actual rate used is
         * [mapRefreshMs], chosen by hardware — this is the K3 default.
         */
        private const val MAP_REFRESH_MS = 200L

        /**
         * Map-marker cadence (ms) on the Karoo 2 (~3 Hz). The K2 has a slower SoC and a smaller battery,
         * so the busiest loop runs ~40 % fewer wakeups there; the marker still glides at 3 Hz. (RouteGraph
         * applies the same K2-halving idea to its own busiest work.)
         */
        private const val MAP_REFRESH_MS_K2 = 333L

        /**
         * Map-loop cadence (ms) when there is no ghost to show (VP mode / route not yet matched / map
         * ghost disabled). Saves ~4 wakeups/s relative to the active rate: the loop just checks
         * [mapGhostState] and calls publishGhostMarker(null), which is a no-op when already hidden.
         * 1 s gives a worst-case latency of ~1 s from the tick setting mapGhostState to the first
         * glide frame — acceptable since the tick itself has ~1 s latency.
         */
        private const val MAP_IDLE_REFRESH_MS = 1000L

        /**
         * Heartbeat cadence (ms) for re-asserting the ghost map symbol. The Karoo host drops our
         * symbol when it redraws the map layer (zoom / pan / map re-init), and a STATIONARY ghost
         * (clamped at a segment end, or the rider stopped) never crosses [MARKER_MIN_MOVE_M] again —
         * so without this it would vanish for the rest of the stop. Re-emitting the CURRENT marker
         * every heartbeat guarantees the symbol comes back within ~this long after any host redraw.
         * Mirrors the data fields' HEARTBEAT_MS; > the 1 Hz tick so it doesn't churn every tick.
         */
        private const val GHOST_HEARTBEAT_MS = 3000L

        /**
         * Grace period (ms) before a non-route nav state tears route mode down. The host can emit a
         * transient Idle/NavigatingToDestination blip BETWEEN NavigatingRoute re-emits during active
         * route navigation; clearing immediately would null routeMode/lastMatchedPolyline and force a
         * full re-match (and a one-tick VP/`---` flicker) on the next same-route re-emit. We delay the
         * clear by this grace and cancel it if a route comes back, so a blip shorter than this is a
         * no-op. A real route END (sustained non-route) still clears after ~this long.
         */
        private const val ROUTE_CLEAR_GRACE_MS = 4000L

        /**
         * How long (s) the whole-ride odometer must be dead-reckoned (GPS frozen while moving) before
         * we fire the one-shot "GPS lost" in-ride alert. Larger than [CoastingEstimator.COAST_WINDOW_MS]
         * (~30 s) so a brief tunnel that's already transparently coasted doesn't nag the rider; only a
         * genuinely prolonged loss alerts. Re-arms when GPS recovers.
         */
        private const val GPS_ALERT_S = 60.0

        /**
         * After this long (s) of continuous GPS loss WHILE the ride keeps timing, give up the
         * dead-reckoned estimate and blank the field (and hide the ghost) — 3 min with no GPS on a bike
         * computer is degenerate, and a believable estimate extrapolated that far is worse than an
         * honest `---`. A mere stop never reaches this: the ride app's auto-pause freezes ELAPSED_TIME
         * so the coast stops growing (and if the rider disabled auto-pause, that was their choice).
         */
        private const val GPS_GIVEUP_S = 180.0

        /**
         * Horizontal accuracy (m) at or below which a GPS fix is TRUSTED. The Karoo serves its
         * cached/default position (often a city 20+ km away — its last known location) as the first
         * "fix" before a true satellite lock; that pre-lock position carries a poor accuracy. Gating
         * lastLat/lastLng on this keeps the bogus fix out of the route projector, the recorder and the
         * ghost anchor, so the gap is built only on the rider's REAL position — no movement-jump
         * heuristics that would also fire on legitimate route skips. A real outdoor lock is typically
         * < 15 m, so 50 m trusts genuine fixes (even degraded urban/tree-cover ones) while rejecting a
         * far cached default. PROVISIONAL: the per-fix accuracy is logged ("KVP loc: … acc=…m") so this
         * threshold can be tuned from real rides.
         */
        private const val GPS_GOOD_ACCURACY_M = 50.0

        /**
         * Route-distance gap (m) below which two recorded stretches are treated as CONTINUOUS: when the
         * rider rides off the end of one stretch and the next begins within this distance, the EXIT
         * alert is suppressed (the upcoming ENTRY will speak), so abutting/close stretches never fire an
         * exit popup immediately followed by an entry popup. Distance-based, not time-based, so it does
         * the right thing regardless of speed/pauses, and it never swallows a legitimate entry to a
         * genuinely FAR stretch (entries always fire). ~1 km ≈ the old "a few minutes" intent in distance.
         */
        private const val SEG_CLOSE_GAP_M = 1000.0

        /**
         * Route projector (GPS → polyline). The Karoo's own map-match (`routeLen − remaining`) can lock
         * onto the WRONG pass of a self-overlapping route — especially when the route is loaded mid-ride —
         * placing the rider hundreds of metres off (confirmed in the field: perp≈0 yet routeDist ~250 m
         * beyond the GPS). So we PREFER the rider's GPS projected onto the decoded route polyline:
         *  - [GPS_FIX_FRESH_MS]: ignore the GPS fix (fall back to the Karoo value) if older than this.
         *  - [ROUTE_PROJ_BACK_M]/[ROUTE_PROJ_FWD_M]: window the projection around the last-good position so
         *    it tracks the CURRENT pass and can't flip to another pass of a loop (asymmetric — the rider
         *    moves forward between fixes).
         *  - [ROUTE_PROJ_FWD_MAX_M]: hard cap on how far forward the window reaches. The forward span grows
         *    with metres ridden since the last good fix (to bracket a rejoin after a detour), but is capped
         *    here so a long detour / GPS-out stretch can't widen it until it spans the NEXT pass of a
         *    self-overlapping route (which would re-admit the wrong-pass snap the windowing prevents).
         *  - [ROUTE_PROJ_MAX_PERP_M]: if the nearest point is farther than this the rider is off the line
         *    (genuinely off-route) → don't trust the projection, fall back to the Karoo value.
         */
        private const val GPS_FIX_FRESH_MS = 5_000L
        private val REPLAY_GRADE_TYPE = DataType.dataTypeId("ride-replay", "grade")
        /** Consecutive replay samples that make this ride a replay. More than one: the host can hand a new
         *  subscriber the LAST replay's final sample, and that must not discard a real ride. */
        private const val REPLAY_CONFIRM_SAMPLES = 3
        /** Recorded points (~20 m each) past which a replay no longer turns this ride into a replay: ~500 m of
         *  real riding must not be thrown away because a replay was opened later. Counted per process, so a
         *  restart in the middle of a replay still recognises it. */
        private const val REPLAY_MAX_RECORDED_POINTS = 25
        /** How long after a replay ride ends its FIT may still show up (the Karoo takes about 1 s). */
        private const val REPLAY_FIT_WAIT_MS = 60_000L
        private const val ROUTE_PROJ_BACK_M = 120.0
        private const val ROUTE_PROJ_FWD_M = 300.0
        private const val ROUTE_PROJ_FWD_MAX_M = 400.0
        private const val ROUTE_PROJ_MAX_PERP_M = 40.0

        /** Stable SegmentInfo published for the whole of a HISTORY-comparator route race (SEG tag; a
         *  TARGET race clears it → GP). The gap field only reads whether [SegmentInfoHolder] is non-null
         *  (SEG vs GP) — the label/bounds are unused — so one shared instance avoids per-tick churn (the
         *  holder dedups on its fields). */
        private val B2_ON_HISTORY = SegmentInfo(0.0, 0.0, "SEG")

        /** B2 ghost checkpoint filename (under filesDir) + how often to persist it + the odometer
         *  proximity that lets a resumed ride (continuous distance) restore even when the process died
         *  and minted a fresh recordingStartedEpoch (a genuinely new ride starts near 0 → rejected). */
        private const val GHOST_CHECKPOINT_FILE = "ghost-checkpoint.json"
        // Persisted Ghost-Pace race origin (see VpOrigin) — same lifecycle as the ghost checkpoint.
        private const val VP_ORIGIN_FILE = "vp-origin.json"
        private const val CHECKPOINT_INTERVAL_MS = 5_000L
        // A checkpoint older than this (wall-clock) is not a resume candidate — bounds cross-ride false hits.
        private const val CHECKPOINT_MAX_AGE_MS = 6 * 60 * 60 * 1000L
        // Heading tolerance for the marker anchor's pass-disambiguation (loop bootstrap + shortcut recovery).
        private const val ROUTE_HEADING_TOL_DEG = 45.0
        // A global marker re-acquire is AMBIGUOUS (→ hold, don't guess) when the qualifying candidates split
        // into ≥2 clusters — an along-route GAP between consecutive candidates > GAP_M (adjacent-segment gaps
        // of one pass are ≤ ~40 m; a distinct pass is the whole route apart) — or the cluster SPANs > SPAN_M
        // (backstop). Gap-based, not raw-span, so a long contiguous curl/roundabout is still accepted while a
        // second pass even a few hundred m away is refused; residual worst-case icon error is bounded by SPAN.
        private const val ROUTE_AMBIGUITY_GAP_M = 75.0
        private const val ROUTE_AMBIGUITY_SPAN_M = 200.0
        // GPS noise allowance before another piece of the route counts as closer than the matched one.
        private const val RELOCK_PERP_MARGIN_M = 8.0
        // Finish-freeze corroboration: the rider's ODOMETER must be within this of the route length before a
        // near-end R can freeze the gap — blocks a spurious near-end R lock from finish-freezing mid-route
        // (where the odometer is far short of the end). Generous so a real finish after a short end-shortcut
        // still qualifies.
        private const val FINISH_ODO_MARGIN_M = 3_000.0

        /**
         * Recovery from a poisoned rail. The GPS window is centred on `lastGoodRouteDistM`; if a bad value
         * ever latched the rail too far AHEAD, the rider's true (lower) point sits below the back window and
         * the windowed projection returns empty forever → the Karoo fallback (floored) re-pins it. After
         * this many consecutive MOVING ticks with an empty window, do ONE global perp-gated re-acquire; the
         * GPS path is un-floored, so an on-line global point below the rail pulls it back to truth.
         */
        private const val RECOVER_EMPTY_TICKS = 5

        /**
         * Remaining-to-destination (m) at/under which the rider is treated as having REACHED the route
         * end. At the finish we (A) trust the Karoo's snap to the route end — bypassing the odometric
         * plausibility filter, which would otherwise reject the legitimate end-snap forever when GPS
         * dropped the final metres (the odometer ridden since the last good fix is then SMALLER than the
         * remaining route distance, so the snap looks "spurious") and pin the rider short of the line —
         * and (B) FREEZE the gap so it stops inflating against the still-advancing ghost clock.
         */
        private const val ROUTE_END_EPS_M = 8.0

        /**
         * When the position is GPS-derived, also require the rider to be within this many metres of the
         * route end (by GPS) before declaring FINISH. The Karoo's remaining-to-destination can read ≈0 on
         * a wrong-pass snap (e.g. the outbound leg of an out-and-back passing near the end road) while the
         * GPS says mid-route; without this cross-check that would falsely FREEZE the gap mid-ride.
         */
        private const val ROUTE_END_NEAR_M = 50.0

        /**
         * remaining < [ROUTE_END_EPS_M] must PERSIST this long before it counts as a genuine finish, so a
         * transient DISTANCE_TO_DESTINATION glitch mid-route can't false-freeze the race. Pure debounce —
         * the frozen gap value is captured live once confirmed.
         */
        private const val ROUTE_END_CONFIRM_MS = 4_000L

        /**
         * Uncorroborated-finish give-up: if the Karoo's remaining stays < [ROUTE_END_EPS_M] this long
         * with NEITHER GPS nor odometer confirming "near the end" (both dropped the final stretch), trust
         * the Karoo end-snap anyway and freeze the gap. Much longer than [ROUTE_END_CONFIRM_MS] so a
         * transient/wrong-pass remaining≈0 (which a still-moving rider clears within seconds) can't reach
         * it; only a rider genuinely stopped at the line holds remaining≈0 this long.
         */
        private const val ROUTE_END_GIVEUP_MS = 20_000L

        /** How often the diagnostic-log uploader sends the new tail of the current ride's log. Kept
         *  short so the tail streams out DURING the ride and the ride-end flush stays tiny — a long
         *  interval piles the whole last window onto the finish, exactly when the other extensions
         *  (KPower/KSafe) are also uploading, and the sends contend for the uplink. */
        private const val LOG_SEND_INTERVAL_MS = 5 * 60_000L

        /**
         * Max RAW bytes per uploaded chunk (the tail is cut on raw bytes; [LogReporter] gzips the chunk
         * afterwards, so `sentLogBytes` accounting is unaffected by compression).
         *
         * The Karoo `httpRequest` body crosses the host Binder transaction at ~80 KB (KSafe's empirical
         * CALIBRATION_MAX_CHUNK_BYTES = 72 000), so each POST must stay well under it — a bigger body
         * fails with TransactionTooLargeException and the WHOLE feature silently never delivers.
         *
         * [LogReporter] gzips the chunk before POSTing, so the ceiling applies to the COMPRESSED body —
         * but this value is deliberately NOT sized on a compression ratio. gzip's worst case is
         * INCOMPRESSIBLE input, where the output is the input plus ~0.03% and an 18-byte header, so
         * 60 000 raw is the largest slice that fits the ceiling UNCONDITIONALLY — exactly as it did when
         * the body was plain text. Real logs measure 6.5-7.6:1 (worst of 38 slices over 9.1 MB of real
         * ride logs: 6.55:1), so in practice the body is now ~9 KB instead of ~60 KB: the bytes-on-the-
         * wire win from gzip is kept in full, only the fewer-POSTs win is given up.
         *
         * ponytail: sized for gzip's WORST case rather than its measured case, so no runtime check is
         * needed. Raising it (fewer POSTs = fewer radio wake-ups, which cost more than the bytes) means
         * ENFORCING the limit — measure the assembled body and shrink + recompress the raw slice until
         * it fits — because the failure mode is not one dropped chunk: an oversized body throws
         * TransactionTooLargeException, `sentLogBytes` never advances, and every later periodic and
         * ride-end drain retries the same unsendable bytes forever, silently killing ALL log delivery.
         */
        private const val LOG_CHUNK_BYTES = 60_000

        /** Chunks per PERIODIC cycle, so one window can't monopolise the link draining a huge backlog. */
        private const val LOG_PERIODIC_MAX_CHUNKS = 6

        /** Retry cadence while the uploader is BEHIND (a send failed/offline, or the backlog didn't fully
         *  drain this cycle). Much shorter than [LOG_SEND_INTERVAL_MS] so a no-coverage window's backlog
         *  is cleared as soon as the Companion is back in range — instead of sitting until the next slow
         *  cycle and dumping onto the ride-end flush. Relaxes back to the normal interval once caught up. */
        private const val LOG_RETRY_INTERVAL_MS = 60_000L

        /** Consecutive SEND_FAILED cycles (reachable, but the upload failed with no progress) after which
         *  the loop drops back to the normal cadence. Caps a doomed/rejected send (bad token, sustained
         *  429) at ~this many expensive 60s probe+POST retries instead of hammering all ride. Offline
         *  (RETRY) never trips this, so genuine coverage loss keeps its fast catch-up. */
        private const val LOG_MAX_STALL_RETRIES = 5

        /** Device model sanitised for the upload filename/caption (e.g. "Karoo 3" → "Karoo-3"). */
        private val DEVICE_LABEL: String by lazy {
            android.os.Build.MODEL.trim()
                .replace(' ', '-')
                .replace(Regex("[^A-Za-z0-9._-]"), "")
                .take(20)
                .ifEmpty { "device" }
        }
    }

    lateinit var karooSystem: KarooSystemService
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var configManager: ConfigurationManager
    private val activeConfig = MutableStateFlow(KGhostConfig())
    // Latest RideState from the host, null until the first one arrives ("unknown" — never treated as
    // Idle). Read by [autoDiscovery], which owns every automatic library pass.
    private val rideState = MutableStateFlow<RideState?>(null)
    private var autoDiscovery: AutoDiscovery? = null
    private var tickJob: Job? = null
    // Ticks cancelled by onConnected and not yet known to be finished. MAIN-CONFINED: touched only by
    // onConnected, startTick and stopTickAndJoin, all on Main (never from the tick body, which receives a
    // snapshot). A job leaves the list only once completed, so every later replacement snapshots it too.
    private val retiredTicks = mutableListOf<Job>()
    // GPS location consumer. Subscribed only while Recording (started in startTick, cancelled in
    // stopTick/stopTickAndJoin) so GPS fixes aren't consumed when the recorder/projector don't need
    // them. Owned by [scope].
    private var locationJob: Job? = null
    // RideState + navigation-state stream collectors, owned by [scope]. karooSystem.connect{}'s
    // callback is NOT one-shot — it re-fires on every (re)bind of the host service. Tracking these
    // lets onConnected() cancel the previous collectors before relaunching, so a reconnect can't
    // accumulate duplicate RideState/nav consumers that would all drive the tick in parallel.
    private var rideJob: Job? = null
    private var navJob: Job? = null
    // Map zoom-level consumer (OnMapZoomLevel). Drives the ghost icon's auto-scaling. Owned by [scope].
    private var zoomJob: Job? = null
    // UserProfile consumer — reads the rider's distance unit (metric/imperial) for the gap fields.
    private var profileJob: Job? = null
    // ActiveRideProfile consumer — drives per-profile target + the master/per-profile gate. Owned by [scope].
    private var rideProfileJob: Job? = null
    // Active Karoo ride profile id (RideProfile.id), updated by rideProfileJob. Read on the tick to
    // resolve the effective per-profile target + enable. Null until the first ActiveRideProfile arrives.
    @Volatile
    private var activeProfileId: String? = null

    // --- ② route / history state -------------------------------------------
    // On-disk store of recorded tracks (history) + the in-memory recorder for the current ride.
    // Resolved lazily (see [trackStore]) rather than pinned once in onCreate: the rider can grant
    // all-files access AFTER the extension started, and tracksDir() then flips from the internal
    // fallback to /sdcard/KGhost/tracks. Caching the store forever would keep reading the (empty)
    // internal dir for the whole service lifetime, so no imported ghosts would EVER load until the
    // app was killed and recreated — exactly the "I granted permission but it doesn't re-read until
    // I close the app" bug.
    @Volatile private var trackStoreCache: TrackStore? = null
    @Volatile private var trackStoreDir: File? = null
    @Volatile private var aggregateStoreCache: AggregateStore? = null
    @Volatile private var aggregateStoreDir: File? = null
    private val recorder = TrackRecorder()

    /** An immutable GPS fix snapshot (lat, lng, the MONOTONIC ms — SystemClock.elapsedRealtime, for
     *  freshness only, never an epoch — it was taken at, and the rider's heading
     *  in degrees [0,360) or NaN if the fix carried none — used to disambiguate the D0 bootstrap pass). */
    private data class GpsFix(val lat: Double, val lng: Double, val ms: Long, val headingDeg: Double)
    // Latest TRUSTED GPS fix from the location stream, as ONE immutable object. Read by the recorder
    // and the route projector on the tick + the map loop. A single @Volatile reference means a reader
    // always gets a COHERENT (lat,lng,ms) triple — three separate volatiles could be read torn (lat from
    // fix N, lng from fix N−1). null until the first finite trusted fix.
    @Volatile
    private var lastFix: GpsFix? = null

    // ── Stream-cadence probes (DIAGNOSTICS ONLY, no behaviour) ───────────────────────────────────
    // Answer, from ONE ride, the two questions the logs could not: (a) how fast does LOCATION really
    // arrive, and how old is the fix when the tick actually reads it — the quantity GPS_FIX_FRESH_MS
    // is compared against, never yet measured; (b) how fast does the raw DISTANCE stream arrive
    // BEFORE combine()+sample() destroys its timing, and how often does the sampled value repeat on
    // a tick. (b) is the suspected source of the 578 one-tick "gps-loss episodes" a field ride
    // logged: Adv2CoastPipelineTest's LOCK E already proves a DISTANCE stream slower than the tick
    // is classified COASTING, withholding the historical verdict on metres that are perfectly real.
    // Reset per ride in startTick(); rendered by [logCadence].
    private val locProbe = CadenceProbe("loc")
    private val distProbe = CadenceProbe("distRaw")
    private val fixAgeProbe = CadenceProbe("fixAge@tick")
    private var locTrustedCount = 0L
    // Emissions carrying the SAME lat/lng as the previous one. The GNSS source was measured at a
    // steady 2.00 Hz (dumpsys location, device idle), yet the throttled ride log showed 1682/1683
    // intervals at a flat 5 s — a shape a 500 ms source should not produce. The suspect is karoo-ext
    // re-emitting an unchanged fix, which matters far beyond cadence: line ~1805 re-stamps lastFix
    // with a FRESH timestamp on every trusted emission without comparing coordinates, so a repeated
    // fix keeps `fixFresh` true forever and the age guard can never fire during a real dropout.
    // This counter is what distinguishes "fast stream" from "repeating stream".
    private var locRepeatCount = 0L
    // Repeats seen while the rider was MOVING. The unconditional count above cannot answer the question
    // the probe exists for: a stationary rider produces identical coordinates by definition, so a single
    // cafe stop (31 min at ~2 Hz is ~3700 emissions) swamps the signal and a high total proves nothing.
    // Only a repeat while MOVING can distinguish "karoo-ext re-emitted a cached fix" from "the bike is
    // parked". Both are printed so the stop contribution stays visible.
    private var locRepeatMovingCount = 0L
    // Set by the tick from the SPEED stream, read by the location collector on its own coroutine.
    @Volatile private var probeRiderMoving = false
    private var lastLocLat = Double.NaN
    private var lastLocLng = Double.NaN
    private var tickCount = 0L
    private var distRepeatTicks = 0L
    private var lastCadenceLogMs = 0L
    private var lastTickDistM = Double.NaN

    // Live gradient (%) + the MONOTONIC ms it arrived, the key into the historical pace-vs-gradient
    // model on ground with no local history. Its own collector rather than a fourth arm of the tick's
    // combine(): the tick must not stall waiting for a gradient sample, and a missing gradient is a
    // legitimate state (null -> the model is simply not asked). Written off Main, read on the tick.
    @Volatile private var lastGradePct: Double? = null
    @Volatile private var lastGradeMs: Long = 0L
    private var gradeJob: Job? = null
    // This ride is a Ride Replay session: it is raced normally but never stored (see markReplayRide).
    @Volatile private var replayRide = false
    // One at a time, in launch order: a ride start's closeClaim() must never land after that ride's onReplayRide().
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val replayFitsDispatcher = Dispatchers.IO.limitedParallelism(1)
    private var replayCloseJob: Job? = null
    // One-shot unit probe: ELEVATION_GRADE is documented as "Grade %" but a ratio (0.06) and a percent
    // (6.0) are indistinguishable in code and differ by 100x. Log the first raw sample so the unit can be
    // confirmed from a field log; normalisation, if any, belongs in the collector below and nowhere else.
    @Volatile private var gradeUnitLogged = false

    // Whether the Karoo is currently offering a REJOIN path (rider off-route, being guided back).
    // Written from the nav stream (before the match dedup) and read only by the route tick's diagnostic
    // line — the marker's own off-route handling is the projection window, not this flag. Kept because
    // it is the host's own "the rider has left the line" signal, which the log wants alongside ours.
    @Volatile
    private var lastRejoinActive: Boolean = false

    // ── Per-ride/route ANCHOR state — instance fields, NOT tick locals ──────────────────────────────
    // These USED to be locals inside startTick(). A mid-ride host RECONNECT cancels the tick (onConnected)
    // and the replayed Recording relaunches startTick() — which, with locals, started the whole anchor
    // from scratch: projectorRoute=null → !sameRoute → D0/firstMove/lastGood/lapAgg all reset, the race
    // snapped to 0 and the lap was disqualified. As instance fields they SURVIVE the tick relaunch:
    // routeMode is preserved across reconnect, so projectorRoute === rm.path → the route-change reset is
    // skipped entirely and the race continues. They are reset only on a genuine new ride (resetRideAnchor,
    // from the Idle ride-end handler and stopTick) and on a genuine route change (the in-tick block).
    // @Volatile because the relaunched tick coroutine may run on a different pool thread than the old one.
    // (Reset by resetRideAnchor(); the route-local ones also by the tick's route-generation gate.)
    @Volatile private var projectorRoute: PolylinePath? = null
    @Volatile private var projectorPolyline: String? = null
    // Clear generation: clearRouteMode() bumps it, the TICK alone resets the route-local state above when it
    // first sees a RouteMode of a newer generation (an in-flight tick holding the old mode can't write after it).
    private val routeGen = RouteGenGate()
    // The B2 race step's per-ride state (see engine.RaceStepState / advanceRace). Reset only by resetRideAnchor.
    // race.moveStartS: ride-elapsed (s) at first movement — the B2 race clock origin. Nulled at ride end/stop;
    // PRESERVED across a reroute (the route-agnostic integrator carries the lead, so the clock must stay continuous).
    private val race = RaceStepState()
    // ① Ghost-Pace clock origin — set ONCE per ride, NEVER re-nulled on a route change.
    @Volatile private var vpFirstMoveElapsedS: Double? = null
    // Odometer captured WITH vpFirstMoveElapsedS — the VP race measures distance from here, so an adopted
    // (or late-speed) origin never counts metres ridden before it as lead.
    @Volatile private var vpStartDistM: Double = 0.0
    // Latest VP origin snapshot (origin fixed, continuity evidence refreshed) + its write throttle.
    @Volatile private var pendingVpOrigin: VpOrigin? = null
    @Volatile private var lastVpOriginSaveMs: Long = 0L
    // A VP origin stamp DEFERRED while a resumed ELAPSED_TIME catches up (see vpOriginDecision): monotonic
    // start of the wait + the saved origin read at its start (no file read per tick). Null = not deferring.
    @Volatile private var vpOriginDeferSinceMs: Long? = null
    @Volatile private var vpOriginDeferSaved: VpOrigin? = null
    // Consecutive MOVING ticks off the windowed line — arms the unambiguous global marker re-acquire.
    @Volatile private var emptyWindowTicks: Int = 0
    // The rider's last TRUSTWORTHY route distance (the monotone rail) + the odometer captured with it.
    @Volatile private var lastGoodRouteDistM: Double? = null
    @Volatile private var distMAtLastGoodM: Double? = null
    // Whether that position is believed yet; everything but the projection window reads R through it.
    private val relockGate = RelockGate(ROUTE_PROJ_BACK_M, ROUTE_PROJ_FWD_M, ROUTE_PROJ_FWD_MAX_M)
    // Route spans (from, to) the rider skipped at a twice-passed junction — marker-only, see RouteSkips.
    @Volatile private var routeSkipsM: List<Pair<Double, Double>> = emptyList()
    // The ONE "GPS lost" episode for both modes (one alert per loss, re-armed on recovery) — see GpsHealth.
    private val gpsHealth = GpsHealth(GPS_ALERT_S)
    private val gpsAlertFired: Boolean get() = gpsHealth.fired
    // Pre-filter arrival diagnostics for the three GPS-dependent streams (see StreamArrivals).
    private val locArrivals = StreamArrivals("LOCATION") { st ->
        val v = st.dataPoint.values
        val lat = v[DataType.Field.LOC_LATITUDE]; val lng = v[DataType.Field.LOC_LONGITUDE]
        val acc = v[DataType.Field.LOC_ACCURACY]
        when {
            lat == null || lng == null || !lat.isFinite() || !lng.isFinite() -> "no-coords"
            acc == null || !acc.isFinite() || acc > GPS_GOOD_ACCURACY_M -> "untrusted"
            else -> "ok"
        }
    }
    private val distArrivals = StreamArrivals("DISTANCE")
    private val speedArrivals = StreamArrivals("SPEED")
    // Previous tick's moving state (route mode) — drives the stationary→moving re-stamp edge.
    @Volatile private var wasMoving: Boolean = false
    // First-fix D0 confirmation candidate (position + odometer at that position).
    @Volatile private var d0CandPos: Double? = null
    @Volatile private var d0CandOdo: Double? = null
    // Start-distance of the recorded stretch the rider was on last tick — edge-triggers the segment alert.
    @Volatile private var prevSegStartM: Double? = null
    // Option B moving-time race clock: race.prevTickElapsedS = previous tick's ELAPSED_TIME (to hold raceElapsed
    // while stopped so the gap freezes instead of drifting); crossedFinish = whether the rider has COMPLETED the
    // loaded route once (to hide the one-lap map marker on a 2nd lap, where R wraps to the start; the NUMBER keeps racing).
    @Volatile private var crossedFinish: Boolean = false
    // Latched once the rider crosses the finish AND wraps back into the route's first half (= genuinely on a
    // 2nd lap). Stays true for the rest of the ride so the one-lap marker stays HIDDEN across the WHOLE 2nd+
    // lap (not just its first half). Reset at ride end / route change.
    @Volatile private var lap2Started: Boolean = false
    // B2 path-following ghost race engine (accrues historical time per ridden metre on the ACTUAL path).
    // Built lazily at first movement; nulled at ride end/stop and when Fixed pace ends the race (endB2Race). KEPT
    // across a reroute and after the route ends (post-route) — it is route-agnostic, so the accrued lead carries
    // to the new polyline or to no route at all (only the route-specific marker anchor re-bootstraps).
    @Volatile private var integrator: GhostIntegrator? = null
    // race.lastRiderDist: the last odometer distance handed to the integrator this ride — persisted in the
    // checkpoint so a mid-ride power-off resumes with the accrued lead (GhostIntegrator keeps lastRiderDist private).
    // race.initialised: whether [integrator] has taken its first onTick. restore() only stores pendingResumeLead;
    // the actual re-anchor happens INSIDE the first onTick, so that call must never be skipped or the
    // integrator publishes (and checkpoints) a default ZERO gap over a restored lead.
    // The pick the integrator is CURRENTLY racing — re-stamped every tick, because a pick-only repick
    // keeps the integrator (the pace lookup already reads eff.ghostPick live, so the number follows the
    // new pick immediately) and the checkpoint must record the pick the lead was actually earned under.
    // Consequence: cp.pick can no longer disagree with the live pick, so the paramMatch term below is
    // vestigial in the same way vpTimePerM is — kept for the persisted GhostCheckpoint schema. integVpTpm is
    // retained ONLY to satisfy GhostIntegrator's constructor and the GhostCheckpoint schema (persisted-format
    // compatibility) — since the neutral-fill change it no longer influences the accrued gap and no longer
    // gates the resume (see the paramMatch comment below). Do not confuse this with RouteGhost's map-marker
    // VP-fill pace (eff.targetSpeedMs), which IS still live — see the comment where RouteGhost.build is called.
    @Volatile private var integPick: GhostPick? = null
    @Volatile private var integVpTpm: Double = 0.0
    // The comparator [integrator] races, latched from RouteMode.comparator when it is created and reset
    // only with it: a reroute / rematch / repick that keeps the integrator keeps its comparator, so one race
    // never mixes history-earned and target-earned seconds. Accrual, tag, publication and checkpoint all
    // read THIS, never the current route's classification.
    @Volatile private var integComparator: RaceComparator? = null
    // race.historyVerdictSeen (HISTORY race only): whether a tick has actually consumed a history metre (matchedM
    // rose). Until then the number is "---", not a 0 that only means "nothing to compare yet". Persisted in the checkpoint.
    // Whether this race has published a live gap. The pendingHold freeze only holds a number THIS race
    // published — otherwise a restored lead (or the previous mode's stale value) would sit behind it.
    @Volatile private var integPublished: Boolean = false
    // The GradePace model the race used on its last route tick (null included) — post-route HISTORY ticks race
    // it (PacePatch is route-only). Reset with the integrator (resetRideAnchor, endB2Race).
    @Volatile private var raceGradePace: GradePace? = null
    // Whether the post-route race has started since the last route tick: its first tick invalidates the
    // route-keyed checkpoint (no stale route lead survives into post-route). Re-armed by every route tick.
    @Volatile private var postRouteEntered: Boolean = false
    // The post-route race has cleared the route's segment state (once, on its FIRST tick, regardless of navigation).
    // Re-armed together with postRouteEntered.
    @Volatile private var postRouteSegCleared: Boolean = false
    // The per-profile / master gate kept the extension inert while a B2 race was running → the next
    // active race tick (route or post-route) must re-anchor the integrator (see engine.gateResume) so the disabled stretch
    // contributes 0. [gateSnapshot] = the last PUBLISHED gap (seconds AND route-derived metres), republished
    // while that re-anchor waits on an unresolved pending hold; null = keep the field blank ("---").
    @Volatile private var gateInterstitial: Boolean = false
    @Volatile private var gateSnapshot: GapState? = null
    // Monotonic (elapsedRealtime ms) of the last checkpoint write — throttles the ~5 s periodic persist.
    @Volatile private var lastCheckpointMs: Long = 0L
    // Serializes the ghost checkpoint's writes AND deletes with the VP-origin writes (shared temp-file pattern).
    private val checkpointMutex = Mutex()
    // Serializes maybeAlertMissingPermission()'s load-decide-dispatch-write across concurrent
    // RideState.Recording emissions (e.g. a host reconnect storm firing it twice in quick
    // succession), so the second call's config read always observes the first call's write instead
    // of racing it — see maybeAlertMissingPermission() for the full reasoning.
    private val permAlertMutex = Mutex()
    // The last ghost route distance drawn while R was RELIABLE. When the rider goes off the route (R
    // unreliable) the marker HOLDS this frozen position instead of hiding — so the icon never disappears
    // while a route is loaded (incl. a Karoo reroute/deviation), it just pauses where you left the line and
    // snaps to the rejoin. Null until the first reliable draw (then the marker is simply not shown yet).
    @Volatile private var lastReliableGhostRouteDist: Double? = null

    /** Resets all per-ride/route anchor state to its cold-start values. Called at a genuine ride END
     *  (the Idle handler) and in stopTick — NOT on a host reconnect, where the anchor must survive so the
     *  race continues across the tick relaunch. */
    private fun resetRideAnchor() {
        projectorRoute = null
        projectorPolyline = null
        race.reset()
        vpFirstMoveElapsedS = null
        vpStartDistM = 0.0
        pendingVpOrigin = null
        lastVpOriginSaveMs = 0L
        vpOriginDeferSinceMs = null
        vpOriginDeferSaved = null
        emptyWindowTicks = 0
        lastGoodRouteDistM = null
        distMAtLastGoodM = null
        relockGate.reset()
        routeSkipsM = emptyList()
        gpsHealth.reset()
        // The previous ride's fix must not survive into the next one (field log: a new ride opened with a
        // 1288 s-old fix). Safe here: every caller has already stopped the location collector.
        lastFix = null
        locArrivals.reset(); distArrivals.reset(); speedArrivals.reset()
        wasMoving = false
        d0CandPos = null
        d0CandOdo = null
        prevSegStartM = null
        crossedFinish = false
        lap2Started = false
        integrator = null
        integPick = null
        integVpTpm = 0.0
        integComparator = null
        integPublished = false
        gateInterstitial = false
        gateSnapshot = null
        lastCheckpointMs = 0L
        checkpointFile.pending = null
        lastReliableGhostRouteDist = null
        raceGradePace = null
        postRouteEntered = false
        postRouteSegCleared = false
    }

    /** Fixed pace selected mid-ride: the B2 race ENDS (a later Your-rides route starts a fresh race at 0). Resets
     *  the integrator group, keeps the ride-level race clock (race.moveStartS — a new race anchors at 0 on its
     *  first tick anyway), and AWAITS the serialized checkpoint invalidation so no stale lead can be resumed.
     *  The invalidation runs FIRST: if the tick is cancelled before it completes (a reconnect), the integrator
     *  survives and the next tick ends the race again (idempotent); once started, the delete is NonCancellable. */
    private suspend fun endB2Race(reason: String) {
        withContext(Dispatchers.IO) { checkpointFile.invalidate() }
        integrator = null
        integPick = null
        integVpTpm = 0.0
        integComparator = null
        integPublished = false
        gateInterstitial = false
        gateSnapshot = null
        lastCheckpointMs = 0L
        raceGradePace = null
        race.resetForNewRace()
        race.lastRiderDist = 0.0
        race.prevTickElapsedS = null
        Timber.i("KVP B2 race ENDED ($reason)")
    }

    // ---- B2 ghost checkpoint (scalar resume state) ---------------------------------------------
    // A tiny file persisted periodically so a mid-ride power-off / crash / service kill resumes the
    // race WITH the accrued lead instead of restarting from a 0 gap. Deleted at a clean ride end, so a
    // file present on the next start means the previous ride was interrupted → a candidate to resume.
    // Lazy, never a plain initializer: applicationContext is null before the Service attaches.
    private val checkpointFile by lazy {
        GhostCheckpointFile(File(applicationContext.filesDir, GHOST_CHECKPOINT_FILE), checkpointMutex)
    }

    // ---- VP origin (Ghost-Pace race clock + start odometer) — same pattern as the ghost checkpoint.
    private val vpOriginFile: File get() = File(applicationContext.filesDir, VP_ORIGIN_FILE)

    private fun loadVpOrigin(): VpOrigin? = runCatching {
        val f = vpOriginFile
        if (!f.exists()) null else jsonForStorage.decodeFromString(VpOrigin.serializer(), f.readText())
    }.getOrNull()

    /** Flushes the latest tick-built [pendingVpOrigin] atomically. Suspends; call on IO. */
    private suspend fun flushVpOrigin() {
        checkpointMutex.withLock {
            // Read INSIDE the lock (as GhostCheckpointFile.flush does) so a delete can't be undone by a stale read.
            val o = pendingVpOrigin ?: return
            runCatching {
                atomicWriteText(vpOriginFile, jsonForStorage.encodeToString(VpOrigin.serializer(), o), fsync = false)
            }.onFailure { Timber.w(it, "VP origin write failed") }
        }
    }

    // Wall-clock epoch captured when the current Recording started. Used as the recorded track's
    // id and startedAtEpoch (this is the live service, not a deterministic workflow).
    @Volatile
    private var recordingStartedEpoch: Long = 0L

    /**
     * One immutable route-mode snapshot. The matcher (Default thread) builds the full pairing of
     * route path + its live segments and publishes it in a SINGLE @Volatile write; the tick (Main)
     * reads it ONCE per tick. Bundling them prevents a one-tick `---` glitch on a route SWITCH where
     * the tick could otherwise pair a NEW [path] with the OLD segments (two separate sequential
     * writes were observable as a torn read).
     */
    internal data class RouteMode(
        val path: PolylinePath,
        /**
         * The encoded polyline this mode was matched from — the route's IDENTITY. The tick compares
         * it (not the [path] object reference) to tell a genuinely NEW route from a same-route
         * re-match (a mid-ride settings change), which must NOT reset the race anchor.
         */
        val polyline: String,
        /** The loaded route's name (from NavigatingRoute) — used to key the average-ghost aggregate. */
        val routeName: String,
        val segments: List<LiveSegment>,
        /**
         * The continuous whole-route ghost a HISTORY race draws — the aggregate's recorded stretches for the
         * current pick stitched with VP-pace fills (see [RouteGhost]). Distance axis is ROUTE distance
         * `[0, path.totalM]`. Null only when it could not be built; the marker then hides. Built whatever
         * [comparator] says: a HISTORY race rerouted onto a TARGET-classified route still needs it.
         */
        val historyGhost: GhostCurve?,
        /** The same axis, all target fill (no recorded stretch) — what a TARGET race draws. */
        val targetGhost: GhostCurve?,
        /**
         * Total route length (m) as reported by the Karoo's NavigatingRoute — the scale that
         * DISTANCE_TO_DESTINATION's remaining distance is measured against, so route position =
         * routeDistanceM − remaining. Falls back to [path].totalM if the host reports a non-positive
         * value.
         */
        val routeDistanceM: Double,
        /**
         * B2 path-following pace map for this route's area (2D `(cell,bearing)→pace`), built from the
         * overlapping history at match time and published ATOMICALLY with the route so the tick never
         * pairs a new route with a stale patch. Null when no history overlaps (tier 1 never answers; see
         * [comparator]). Not persisted; rebuilt on every route load.
         */
        val pacePatch: PacePatch?,
        /**
         * Global, route-independent "my pace at gradient X" model (tier 2 of the pace lookup), LOADED
         * (never rebuilt) at route load and carried here so the tick reads a consistent (patch, model)
         * pair. Null when no import has run since the feature landed -> the fill stays neutral, exactly
         * as before.
         */
        val gradePace: GradePace?,
        val aggregate: PerRouteAggregate?,
        /**
         * What a race STARTED on this route measures against, chosen once at load from the planned path's
         * tier-1 coverage (PacePatch hits) and whether the gradient model has a usable bin — see
         * [chooseComparator]. The tick never reads it per tick: the integrator latches it at creation, so a
         * reroute onto a differently classified route keeps the race's comparator. In TARGET, [segments] is
         * empty. The marker / behind-distance never read this: they take [ghostFor] the race's LATCHED
         * comparator, so they always race what the number races, across any reroute.
         */
        val comparator: RaceComparator,
        /**
         * [routeGen] clear generation at creation (default only for the test constructors). The tick resets
         * the route-local marker/finish state when it first sees a newer one; [withPick] copies it (a repick
         * is not a clear).
         */
        val clearGen: Long = 0L,
    ) {
        fun withPick(pick: GhostPick, fillSpeedMs: Double): RouteMode {
            val aggregate = aggregate ?: return this
            val history = aggregate.toLiveSegments(pick)
            // TARGET stays segment-free across a repick: the pick only changes history, which this race ignores.
            // BOTH curves are refilled at [fillSpeedMs] — the current Ghost-Pace target — so the target curve
            // never lags a target edited since load, and the two curves on one mode share one fill speed.
            return copy(
                segments = if (comparator == RaceComparator.TARGET) emptyList() else history,
                historyGhost = RouteGhost.build(path.totalM, history, fillSpeedMs),
                targetGhost = RouteGhost.build(path.totalM, emptyList(), fillSpeedMs),
            )
        }

        /** The curve a race latched to [raceComparator] draws its marker / behind-distance on. */
        fun ghostFor(raceComparator: RaceComparator): GhostCurve? =
            if (raceComparator == RaceComparator.TARGET) targetGhost else historyGhost
    }

    /**
     * Immutable snapshot the 1 Hz tick hands to the ~5 Hz map loop. [ghostDistM] is the EXACT ghost
     * route distance the tick published into the gap field this tick (so map and field are driven by
     * the same value); the loop glides BETWEEN consecutive snapshots via [MapGlide] (lag, never lead)
     * keyed on [monoMs]. No clock/curve here any more — the loop interpolates published values, it does
     * not re-derive the ghost, so it can never run ahead of the field.
     */
    private data class MapGhostState(
        val ghostDistM: Double,
        val path: PolylinePath,
        val monoMs: Long,   // SystemClock.elapsedRealtime — interval-only (glide), never an epoch
    )

    // Route mode state. When non-null AND [RouteMode.segments] is non-empty the tick runs the
    // per-segment ② logic; otherwise it runs the ① Ghost Pace logic. Written by the
    // navigation-state collector (off Main), read by the tick — hence @Volatile.
    @Volatile
    private var routeMode: RouteMode? = null

    // Dedup + cancel guard for the route matcher. The host re-emits the SAME NavigatingRoute
    // repeatedly while it computes climbs/progress; without these, onNavigationState would re-run the
    // full O(n²) match on every re-emit in an un-cancelled coroutine → Default pool saturation → GC
    // storm → routeMode never gets assigned (② never activates). matchJob lets a superseding route
    // cancel an in-flight stale match; lastMatchedPolyline collapses re-emits of the SAME route to a
    // single match. Both written from the navigation-state collector (off Main) and clear/stop paths.
    @Volatile
    private var matchJob: Job? = null
    @Volatile
    private var matchGeneration = 0L
    // @Volatile like matchJob, not because rematchOnSettingsChange needs it (that is Main-only) but
    // because clearRouteMode cancels it and clearRouteMode can run on Default (see its callers).
    @Volatile
    private var repickJob: Job? = null
    @Volatile
    private var lastMatchedPolyline: String? = null
    // The latest navigation event, kept so a mid-ride settings change can REPLAY it: the gate + match
    // snapshot the resolved mode/pick and dedup re-emits on the polyline, so a config edit or a
    // ride-profile switch would otherwise keep serving the old settings until the NEXT route load.
    // lastMatchSig is the signature of the resolved settings the last gate/match decision used; see
    // [rematchOnSettingsChange]. Both are touched only from collectors on [scope] (Main).
    // @Volatile: also read by the tick (Default) to tell a temporary re-match from a real route end.
    @Volatile private var lastNavEvent: OnNavigationState? = null
    private var lastMatchSig: MatchSig? = null
    // Last compact nav summary logged, to dedup the noisy NavigatingRoute re-emits (see onNavigationState).
    private var lastNavLog: String? = null
    // Last config summary logged, to dedup the per-emission config flow (log only on a real change).
    private var lastCfgLog: String? = null
    // Previous fileLogging value, so the "file logging ON" banner fires on the config off→on transition
    // independent of who set FileLogTree.enabled (the settings UI sets it immediately too).
    private var prevFileLogging = false

    // ── Diagnostic-log upload (only when file logging is ON) ─────────────────────────────────────
    // Periodically (and at ride end) uploads the NEW tail of the current ride's log to the developer's
    // Telegram, with GPS coordinates redacted by LogReporter. Off entirely unless the rider enabled the
    // diagnostic log AND the build carries credentials (local.properties).
    private var logSendJob: kotlinx.coroutines.Job? = null
    // The Anon tag (stable opaque install id) — fetched once, shown in the UI and the upload caption.
    @Volatile
    private var installId: String? = null
    // BYTES of the current ride's log already uploaded, so each cycle reads + sends only the new tail
    // (a byte offset, NOT chars: we seek into the file and never re-read the multi-MB prefix — at ride
    // end that re-read would spike CPU/IO exactly when the Karoo is saving + uploading the activity).
    // Reset to 0 (with [logChunkSeq]) on each new ride file; [sentLogFilePath] guards the file identity.
    @Volatile
    private var sentLogBytes: Long = 0L
    @Volatile
    private var sentLogFilePath: String? = null
    @Volatile
    private var logChunkSeq: Int = 0
    // Serializes the periodic drain and the ride-end drain (both advance sentLogBytes → could skip or
    // duplicate a chunk if interleaved). A MUTEX, not a boolean skip-guard: the ride-end flush must WAIT
    // for an in-flight periodic and then run, never be silently skipped (and left un-retried once the
    // tick — and so the periodic loop — has stopped).
    private val logSendMutex = Mutex()

    // Debounce for non-route nav-state teardown. The host emits transient Idle/NavigatingToDestination
    // blips between NavigatingRoute re-emits; this delayed job clears route mode only if no route comes
    // back within ROUTE_CLEAR_GRACE_MS. A returning route cancels it (see onNavigationState). Launched
    // on scope (Dispatchers.Main), read/written from the navigation-state collector and teardown.
    @Volatile
    private var clearJob: Job? = null

    // Whether we are currently in RideState.Recording. The heavy route match only runs while recording
    // (set true in startTick, false in stopTick/Idle) so merely PREVIEWING a route on standby — which
    // the host signals with NavigatingRoute well before the rider presses start — doesn't trigger a
    // full polyline-decode + candidate-file-read + O(n²) match burst that drains the battery for a race
    // that may never start.
    @Volatile
    private var isRecording = false

    // The most recent NavigatingRoute event seen while NOT recording. Deferred so the match runs once
    // racing actually begins: startTick() replays it after flipping isRecording=true. Cleared when a
    // non-route state arrives (the previewed route went away).
    @Volatile
    private var pendingNavState: OnNavigationState? = null

    // ④ map overlay. The map emitter is supplied by the host via startMap() on its own thread, so it
    // is @Volatile. lastGhostMarker is the last marker we emitted (edge-trigger state); read on the
    // tick (Main) AND written from clear/stop paths, so it is @Volatile too.
    @Volatile
    private var mapEmitter: Emitter<MapEffect>? = null
    @Volatile
    private var lastGhostMarker: GhostMarker? = null
    // Monotonic (elapsedRealtime ms) of the last ShowSymbols we emitted. Drives the GHOST_HEARTBEAT_MS re-assert so a
    // host map redraw (zoom/pan) can't permanently drop a stationary ghost. Guarded by mapLock.
    private var lastGhostEmitMs: Long = 0L
    // Icon resource of the currently shown ghost symbol (0 = nothing shown). Re-emitting the same
    // Symbol.Icon id only reliably MOVES the marker, not swaps its drawable, so when the rider changes
    // the ghost icon/size mid-ride we must Hide then Show to actually swap it. Guarded by mapLock.
    private var lastIconRes: Int = 0
    // Serialises publishGhostMarker across threads. The tick now runs on Dispatchers.Default and
    // publishGhostMarker is also called from clearRouteMode()/stop paths (potentially other threads),
    // so the read-modify-write of lastGhostMarker + the emitter call must be mutually exclusive.
    private val mapLock = Any()

    // Smooth ghost-on-map loop. The 1 Hz gap tick hands the ~5 Hz [mapLoopJob] an immutable
    // [MapGhostState] snapshot here; the loop interpolates the ghost's time-based position between
    // ticks and emits it, so the marker glides instead of hopping once per second. Null when there is
    // no ghost to show. @Volatile: written by the tick (Default), read by the map loop.
    @Volatile
    private var mapGhostState: MapGhostState? = null
    private var mapLoopJob: Job? = null
    // Ghost-marker loop cadence (ms), chosen by hardware in onConnected: ~3 Hz on the slower/smaller-
    // battery K2, ~5 Hz on the K3. Defaults to the K3 rate until the hardware is known.
    @Volatile
    private var mapRefreshMs: Long = MAP_REFRESH_MS
    // True while RideState.Paused — the map loop then freezes the ghost (no wall-clock extrapolation)
    // so a paused ghost holds position instead of drifting forward. Set from the RideState collector.
    @Volatile
    private var ridePaused = false
    // True once a ride has actually entered Recording, until the matching Idle handles its end. Gates the
    // ride-end log upload so it fires ONLY after a real ride: streamRide() replays the current state on
    // subscribe and onConnected re-subscribes on every host rebind, so a no-ride device emits Idle
    // repeatedly — without this guard each of those would upload the between-ride log. Set in Recording,
    // checked-and-cleared in Idle.
    @Volatile
    private var wasRecording = false
    // Latest map zoom level [8,18] from OnMapZoomLevel (15.0 mid-range until the first event). Drives
    // the ghost icon's automatic size (the drawable is swapped S/M/L by zoom so it stays proportionate
    // to the map). @Volatile: written by the zoom collector, read in publishGhostMarker.
    @Volatile
    private var currentMapZoom = 15.0

    // The on-screen data fields rendering the GapState, plus the stream-only gap publishers other
    // extensions can consume (TYPE_EXT::kghost::kghost-gap-time / ::kghost-gap-dist). typeIds must
    // match extension_info.xml exactly.
    override val types by lazy {
        listOf(
            GapGraphicDataType(applicationContext),
            GapNumericDataType(applicationContext),
        ) + GapStreamDataType.all()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        configManager = ConfigurationManager(applicationContext)
        karooSystem = KarooSystemService(applicationContext)
        // tracksDir() does file IO (mkdirs + one-time migration); onCreate runs off the main
        // thread for an extension service, so it's safe here. Resolves shared external storage
        // when all-files access is granted, else falls back to internal. Priming it here keeps the
        // early-migration behaviour; trackStore() re-resolves later if the rider grants access.
        trackStore()
        // loadConfigFlow() already applies migrateToLatest(); no need to migrate again here.
        configManager.loadConfigFlow().onEach {
            activeConfig.value = it
            // Drive the file-logger toggle off the rider's config (a backstop to the settings UI, which
            // already sets it immediately — this re-asserts it on a service restart). On the off→on
            // transition write a banner so ride/session boundaries are findable in the rolling log.
            if (it.fileLogging && !prevFileLogging) {
                Timber.i("===== KGhost ${BuildConfig.VERSION_NAME} file logging ON =====")
            }
            prevFileLogging = it.fileLogging
            FileLogTree.enabled = it.fileLogging
            // Log the active settings as context for any bug report, deduped so it only fires on a real
            // change ("I changed X and it didn't apply"). startTick() also logs a baseline per ride.
            val cfgSig = configSummary(it)
            if (cfgSig != lastCfgLog) {
                lastCfgLog = cfgSig
                Timber.i("KVP config: $cfgSig")
            }
            // A config edit can change the RESOLVED mode/pick/target mid-route → re-match if it did.
            rematchOnSettingsChange()
        }.launchIn(scope)
        // Feed the render-prefs holder so the data fields don't each open their own DataStore
        // subscription just to read gapDisplay (single writer here; fields are readers).
        activeConfig
            .map { it.gapDisplay }
            .distinctUntilChanged()
            .onEach { RenderPrefs.setGapDisplay(it) }
            .launchIn(scope)
        // One-time backlog sweep: clean the EXISTING library once (off-Main), then stamp the epoch so it
        // never re-runs. Gated on autoTidy; sweep() has its own hard cap for a degenerate library.
        // Under the library lock: these passes mutate the library, so no import may interleave. No
        // discovery request from in here — the first Idle makes it, and its run waits for this lock.
        scope.launch(Dispatchers.IO) { LibraryLock.mutex.withLock {
            // Stamp the discovery epoch once, BEFORE the first automatic run can take this lock: only rides
            // that started before it count as "found" (see KGhostConfig.discoveryEpoch).
            val now = System.currentTimeMillis()
            if (!configManager.updateConfig { if (it.discoveryEpoch == 0L) it.copy(discoveryEpoch = now) else it }) {
                Timber.w("KVP discovery: epoch not persisted; found rides are not counted until it is")
            }
            // Pay the index's lazy one-time costs (legacy rebuild) and repair index/file drift NOW,
            // at service start off-Main — not under the indexLock on the FIRST route match of a ride.
            runCatching { trackStore().prewarmAndReconcile() }
                .onFailure { Timber.w(it, "KVP index prewarm failed") }
            // Prune aggregate blobs for routes not ridden in ages (renamed/deleted routes pile up).
            // Sweep the INTERNAL fallback dir too: aggregatesDir()'s heal copies internal-only blobs
            // into the canonical external dir, so a stale blob deleted only there would zombie back
            // from internal on the next resolution — with a fresh mtime, never aging out again.
            runCatching {
                aggregateStore().sweep()
                AggregateStore(File(applicationContext.filesDir, AggregateStore.DIR_NAME)).sweep()
            }.onFailure { Timber.w(it, "KVP aggregate sweep failed") }
            val cfg = configManager.loadConfigFlow().first()
            // Sweep when it has never run OR when the last one ran under an older archiving rule: a
            // rule that can archive something the previous one could not is useless on an already-swept
            // library unless it gets one more pass. Re-running a sweep is otherwise a no-op — the
            // near-duplicates it would find are already archived.
            val ruleStale = cfg.tidySweepRuleVersion < TIDY_RULE_VERSION
            if (cfg.autoTidy && (cfg.tidySweepEpoch == 0L || ruleStale)) {
                // Stamp ONLY a sweep that completed. runCatching swallows Throwable, so an
                // OutOfMemoryError on a big library would otherwise be recorded as "swept, archived 0"
                // and never retried — marking done exactly the libraries that most need the pass.
                runCatching { trackStore().sweep(label = "backlog") }
                    .onSuccess { archived ->
                        // null = skipped over the track cap. Not a completed pass, so it must NOT be
                        // stamped: the library that was too big to examine is exactly the one that needs
                        // the retry.
                        if (archived == null) {
                            Timber.i("KVP tidy: backlog sweep skipped (over cap) — not stamped, will retry")
                            return@onSuccess
                        }
                        Timber.i(
                            "KVP tidy: backlog sweep archived $archived " +
                                "(reason=${if (cfg.tidySweepEpoch == 0L) "never swept" else "rule v${cfg.tidySweepRuleVersion} -> v$TIDY_RULE_VERSION"})",
                        )
                        configManager.updateConfig {
                            it.copy(tidySweepEpoch = System.currentTimeMillis(), tidySweepRuleVersion = TIDY_RULE_VERSION)
                        }
                    }
                    .onFailure { Timber.w(it, "KVP tidy: backlog sweep failed — not stamped, will retry") }
            }
        } }
        autoDiscovery = AutoDiscovery(
            scope = scope,
            rideState = rideState,
            runActive = HistoryImportRunner.running,
            hasAccess = { StoragePermission.hasAllFilesAccess(applicationContext) },
            // Fresh from the store: admit runs on the runner's IO scope, after the lock wait.
            masterEnabled = { configManager.loadConfigFlow().first().masterEnabled },
            start = { admit ->
                // onlyNew=false: the ledger skips unchanged files. lastScanEpoch read NOW (the runner's
                // watermark sync starts from it), not captured at service start.
                HistoryImportRunner.start(
                    applicationContext, configManager, onlyNew = false,
                    lastScanEpoch = activeConfig.value.lastScanEpoch, auto = true, admit = admit,
                )
            },
            cancelAuto = HistoryImportRunner::cancelAuto,
        ).also { AutoDiscoveryHub.instance = it }
        karooSystem.connect { connected -> if (connected) onConnected() }
        scheduleUpdateCheck()
    }

    /** Once per process: after boot, fetch the published manifest and, if a newer build exists, show a
     *  SystemNotification — never mid-ride (it waits for Idle). Gates (toggle, 3-day spacing) run once;
     *  only the network attempt retries. */
    private fun scheduleUpdateCheck() {
        scope.launch {
            delay(UPDATE_CHECK_STARTUP_DELAY_MS)
            val cfg = activeConfig.value
            if (!cfg.updateCheckEnabled) {
                Timber.i("Update check: skipped — toggle off")
                return@launch
            }
            // UTC epoch-day: no java.time needed.
            val today = System.currentTimeMillis() / 86_400_000L
            // DEBUG builds skip the spacing so the flow can be tested on every boot.
            val daysSince = today - cfg.updateNoticeEpochDay
            if (!BuildConfig.DEBUG && daysSince < UPDATE_NOTICE_MIN_DAYS) {
                Timber.i("Update check: skipped — notice shown ${daysSince}d ago (min ${UPDATE_NOTICE_MIN_DAYS}d)")
                return@launch
            }
            for (attempt in 1..UPDATE_CHECK_MAX_RETRIES) {
                if (tryFetchAndNotify(today)) return@launch
                if (attempt < UPDATE_CHECK_MAX_RETRIES) delay(UPDATE_CHECK_RETRY_DELAY_MS)
            }
            Timber.w("Update check: giving up after $UPDATE_CHECK_MAX_RETRIES attempts until next boot")
        }
    }

    /** true = done (shown, up to date, or a permanent error); false = transient failure, retry. */
    private suspend fun tryFetchAndNotify(today: Long): Boolean = try {
        val response = withTimeoutOrNull(UPDATE_CHECK_HTTP_TIMEOUT_MS) {
            karooSystem.httpRequest("GET", UPDATE_MANIFEST_URL)
        }
        when {
            response == null -> {
                Timber.i("Update check: HTTP timeout (no internet yet?)")
                false
            }
            response.statusCode in 500..599 -> {
                Timber.i("Update check: HTTP ${response.statusCode}, will retry")
                false
            }
            response.statusCode !in 200..299 -> {
                Timber.w("Update check: HTTP ${response.statusCode}, giving up until next boot")
                true
            }
            else -> {
                val manifest = UpdateChecker.parseManifest(response.body?.toString(Charsets.UTF_8).orEmpty())
                val newer = manifest != null && UpdateChecker.isNewer(manifest.latestVersionCode, BuildConfig.VERSION_CODE)
                Timber.i(
                    "Update check: latest=${manifest?.latestVersion}(${manifest?.latestVersionCode}) " +
                        "current=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) isNewer=$newer",
                )
                if (newer && manifest != null) {
                    // streamRide replays the current state, so this returns at once when no ride is on.
                    // ponytail: suspends on the binding current at the time; a host rebind mid-wait
                    // leaves it hanging until the next boot, which simply checks again.
                    karooSystem.streamRide().first { it is RideState.Idle }
                    configManager.updateConfig { it.copy(updateNoticeEpochDay = today) }
                    karooSystem.dispatch(
                        SystemNotification(
                            id = "kghost-update-${manifest.latestVersionCode}",
                            message = getString(R.string.update_available_message, manifest.latestVersion),
                            header = getString(R.string.update_available_title),
                        ),
                    )
                    Timber.i("Update notice shown: v${manifest.latestVersion} (${manifest.latestVersionCode} > ${BuildConfig.VERSION_CODE})")
                }
                true
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "Update check: unexpected error, will retry")
        false
    }

    private fun onConnected() {
        // Now that the host is bound, hardwareType is known: run the busiest loop (the ~5 Hz ghost-marker
        // loop) slower on the K2 to spare its weaker SoC / smaller battery. Cheap to re-read on reconnect.
        mapRefreshMs = if (karooSystem.hardwareType == HardwareType.K2) MAP_REFRESH_MS_K2 else MAP_REFRESH_MS
        // connect{}'s callback re-fires on every reconnect (host service rebind after an app update,
        // OOM kill, or transient unbind). Cancel the prior collectors first so we don't stack a
        // second RideState/nav consumer — N of them would each call startTick/finish in parallel and
        // race the recorder. The callbackFlow's awaitClose removes the underlying host consumer too.
        rideJob?.cancel()
        navJob?.cancel()
        zoomJob?.cancel()
        profileJob?.cancel()
        rideProfileJob?.cancel()
        // A reconnect re-binds the host, so the still-active tick + GPS collectors are now wired to the
        // DEAD previous binding and would silently stop receiving DISTANCE/SPEED/GPS — the gap and
        // ghost would freeze for the rest of the ride with no recovery. Cancel them here (but NOT the
        // recorder or recordingStartedEpoch, so the track id stays stable mid-ride); the RideState
        // stream replays the current state on (re)subscription, so a still-Recording ride immediately
        // rebuilds fresh streams against the new binding via startTick(). routeMode is in-memory and
        // binding-independent, so it is preserved (no needless re-match). On the FIRST connect both
        // jobs are null, so this is a no-op.
        // Single tick owner: the cancelled job is NOT joined here (onConnected isn't suspending); it is parked
        // in retiredTicks and every replacement tick joins ALL unfinished retired ticks before touching any
        // state, so an old iteration's non-suspending tail can't write crossedFinish/race/integrator after the
        // new tick's generation reset. A job stays listed until it completes, so a replacement cancelled by a
        // SECOND reconnect before its body even started can't hide its predecessor from the next one. The
        // Idle path (stopTickAndJoin) drains the list under NonCancellable.
        tickJob?.let { retiredTicks += it }
        tickJob?.cancel()
        tickJob = null
        locationJob?.cancel()
        locationJob = null
        // Same dead-binding reasoning for the gradient collector: a forgotten collector freezes on the old
        // binding for the rest of the ride. Null the value too, so a stale gradient can't survive the
        // reconnect and describe a hill the rider left minutes ago.
        gradeJob?.cancel()
        gradeJob = null
        lastGradePct = null
        lastGradeMs = 0L
        // lastRejoinActive is driven by the nav stream (navJob is relaunched below). DISTRUST until a
        // fresh NavigatingRoute re-stamps it: routeMode is preserved across a reconnect, so a `false`
        // here would briefly claim "on route, no rejoin" before the host has said anything.
        lastRejoinActive = true
        rideJob = karooSystem.streamRide().onEach { state ->
            Timber.d("KVP ride state=$state tickActive=${tickJob?.isActive} route=${routeMode != null}")
            // Published first: a ride start cancels an automatic import before anything else runs, and
            // every transition into Idle (startup included, ride end included) requests one.
            val prevState = rideState.value
            rideState.value = state
            when (state) {
                is RideState.Recording -> {
                    // A resume restarts the GPS-lost clock: a long pause indoors is not a loss to report
                    // the instant the rider rolls again. A replayed Recording (reconnect) is not a resume.
                    if (ridePaused) gpsHealth.onResume(SystemClock.elapsedRealtime())
                    ridePaused = false
                    wasRecording = true
                    // No map re-stamp needed on resume: the loop glides BETWEEN published ghost distances
                    // (it never extrapolates on wall-clock), so a stale paused snapshot can't lurch the
                    // marker forward — the first post-resume tick simply glides it to the new value.
                    startTick()
                    maybeAlertMissingPermission()
                    if (isFreshRideStart(prevState, state)) maybeAlertFoundRides()
                }
                is RideState.Paused -> {
                    // The clock is tied to ELAPSED_TIME, which the ride app already pauses, so the tick
                    // freezes by receiving no emissions. Flag the pause so the map loop holds the ghost
                    // in place rather than extrapolating it forward by wall-clock.
                    ridePaused = true
                    // Flush the latest checkpoint snapshot on entering a pause: the tick stops emitting while
                    // paused, so this persists the most recent Main-built state (≤ CHECKPOINT_INTERVAL_MS old)
                    // before a possible power-off during a long café stop. No-op if nothing has been built yet.
                    scope.launch(Dispatchers.IO) { checkpointFile.flush() }
                }
                is RideState.Idle -> {
                    // Did THIS process see the ride active? A fresh process (ride-app restart, reboot, OOM)
                    // receives Idle FIRST while the host restores the ride (Idle → Paused → Recording with
                    // ELAPSED_TIME carrying on), so that Idle is not a ride end.
                    // ridePaused is cleared only AFTER the checkpoint cleanup below: a cancel (reconnect) before it
                    // then leaves sawActiveRide true for the replayed Idle, so the deletes still happen.
                    val sawActiveRide = wasRecording || ridePaused
                    // Order matters: fully stop+join the tick FIRST so the recorder is quiescent
                    // (no onSample racing build/reset) before finishAndSaveRecording() touches it.
                    // The tick never reads recordingStartedEpoch, and stopTickAndJoin() does not
                    // clear it, so the epoch is still set when finish reads it. finish() reads the
                    // epoch, builds from the now-idle recorder, launches the IO save, resets the
                    // recorder, then clears the epoch. We clear the remaining state afterwards.
                    stopTickAndJoin()
                    finishAndSaveRecording()
                    // Genuine ride END (Idle) — reset the per-ride/route anchor so the NEXT ride starts
                    // cold. NOT done on a reconnect (which never emits Idle while recording), so the anchor
                    // survives a mid-ride rebind. finishAndSaveRecording() already consumed the lap buffer.
                    resetRideAnchor()
                    // Clean ride end → drop the checkpoint so the NEXT ride starts fresh (a file present on
                    // start means the previous ride was interrupted, never reached Idle → a resume candidate).
                    // Only for a ride this process saw: deleting on a fresh process's first Idle threw away
                    // the lead of the very ride the host was about to resume (field log e7fef4, 2026-10-03).
                    // A checkpoint left by a ride that really ended while we were dead stays behind; the
                    // restore gates (6 h age, routeKey, pick, GhostCheckpoint.continuesRide's odometer + ride
                    // clock continuity) keep a new ride from taking it.
                    // Awaited and under the writer's lock: an in-flight flush can't resurrect it afterwards.
                    // Both deletes in one NonCancellable block: a cancel can't run one and skip the other. Not nested:
                    // invalidate() takes and releases the lock itself before the VP delete takes it.
                    if (sawActiveRide) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            checkpointFile.invalidate()
                            checkpointMutex.withLock { runCatching { vpOriginFile.delete() } }
                        }
                    }
                    else Timber.i("KVP Idle before any active ride in this process — checkpoint kept for a resume")
                    ridePaused = false
                    GapStateHolder.clear()
                    SegmentInfoHolder.clear()
                    publishGhostMarker(null)
                    // Upload the ride's final log tail (GPS redacted) before the file rotates next ride,
                    // but ONLY if a ride was actually recording. streamRide() replays the current state on
                    // subscribe and onConnected re-subscribes on every host rebind, so an idle device emits
                    // Idle repeatedly — without this guard each emission would re-upload the between-ride log.
                    // maxChunks high so the remaining backlog drains; periodic normally kept it small.
                    if (wasRecording) {
                        wasRecording = false
                        scope.launch { runCatching { sendLogTail("ride-end", maxChunks = 200) } }
                    }
                    recordingStartedEpoch = 0L // backstop; finish() already cleared it
                }
                else -> {}
            }
        }.launchIn(scope)

        // ② route load → match recorded history into live segments; clear on non-route states.
        navJob = karooSystem.streamNavigationState().onEach { onNavigationState(it) }.launchIn(scope)
        // Map zoom → auto-scale the ghost icon. Cheap (changes only when the rider zooms). Log only when
        // the zoom crosses into a different ghost-SIZE bucket (the thing that actually changes the icon),
        // so "is the zoom affecting the ghost?" is answerable without flooding on every zoom tick.
        var lastZoomSize: GhostSize? = null
        zoomJob = karooSystem.streamMapZoom().onEach { z ->
            currentMapZoom = z
            val size = ghostSizeForZoom(z)
            if (size != lastZoomSize) {
                lastZoomSize = size
                Timber.d("KVP zoom=${"%.1f".format(z)} → ghost size=$size")
            }
        }.launchIn(scope)
        // Rider's distance unit → the gap fields render metres or feet accordingly.
        profileJob = karooSystem.streamUserProfile()
            .onEach {
                RenderPrefs.setImperialDistance(
                    it.preferredUnit.distance == io.hammerhead.karooext.models.UserProfile.PreferredUnit.UnitType.IMPERIAL,
                )
            }
            .launchIn(scope)
        // Active ride profile → remember its id for the tick's per-profile resolution, and auto-learn
        // it into the roster (so a never-customised profile still appears in settings after one ride).
        rideProfileJob = karooSystem.streamRideProfile()
            .distinctUntilChanged()
            .onEach { profile ->
                activeProfileId = profile.id
                // A profile switch can change the RESOLVED mode/pick/target mid-route (per-profile
                // overrides) → re-match if it did, so the new profile's settings apply immediately.
                rematchOnSettingsChange()
                runCatching {
                    configManager.updateConfig { cfg ->
                        cfg.copy(profileSettings = learnProfile(cfg.profileSettings, profile.id, profile.name))
                    }
                }.onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Timber.w(e, "learnProfile persist failed for ${profile.id} — continuing")
                }
                Timber.i("KVP active profile: id=${profile.id} name=${profile.name}")
            }
            .launchIn(scope)

        startLogSendLoop()
    }

    /**
     * Periodically uploads the NEW tail of the current ride's diagnostic log to the developer's
     * Telegram (GPS coordinates redacted), and the ride-end tail is sent from the Idle handler. Runs
     * only while a ride is active AND file logging is on; otherwise each cycle is a cheap no-op. The
     * whole feature is dormant unless the rider turned the diagnostic log on and the build carries
     * Telegram credentials.
     */
    private fun startLogSendLoop() {
        // Start ONCE. onConnected re-fires on every host rebind, but this loop holds no host consumer
        // (it just calls karooSystem.httpRequest, and karooSystem is the same instance across
        // reconnects), so restarting it would only reset the periodic timer on every reconnect —
        // starving the periodic send on a flaky link. Survives reconnects untouched.
        if (logSendJob?.isActive == true) return
        logSendJob = scope.launch {
            var delayMs = LOG_SEND_INTERVAL_MS
            var sendFails = 0 // consecutive SEND_FAILED cycles → backoff
            while (true) {
                delay(delayMs)
                if (!FileLogTree.enabled || tickJob?.isActive != true) {
                    delayMs = LOG_SEND_INTERVAL_MS // idle / no active ride → relax to the normal cadence
                    sendFails = 0
                    continue
                }
                delayMs = when (sendLogTail("periodic", LOG_PERIODIC_MAX_CHUNKS)) {
                    // Nothing left → relax. RETRY (offline / made progress) → retry SOON to clear the
                    // backlog the moment the link returns; both reset the failure streak.
                    LogSendOutcome.CAUGHT_UP -> { sendFails = 0; LOG_SEND_INTERVAL_MS }
                    LogSendOutcome.RETRY -> { sendFails = 0; LOG_RETRY_INTERVAL_MS }
                    // Reachable but the send keeps failing with no progress → retry fast a few times,
                    // then fall back to the normal cadence so a doomed/rejected upload can't hammer.
                    LogSendOutcome.SEND_FAILED ->
                        if (++sendFails >= LOG_MAX_STALL_RETRIES) LOG_SEND_INTERVAL_MS else LOG_RETRY_INTERVAL_MS
                }
            }
        }
    }

    /** Outcome of one [sendLogTail] cycle, driving the [startLogSendLoop] retry cadence + backoff.
     *  - [CAUGHT_UP]: nothing left to send (or can't) → relax to the normal interval.
     *  - [RETRY]: more to send and the link looks usable — OFFLINE (cheap probe bail, catch coverage
     *    returning) OR a partial drain that made progress → retry SOON; does NOT count toward backoff,
     *    so a real no-coverage window keeps draining fast the moment it clears.
     *  - [SEND_FAILED]: reachable but the upload itself failed with ZERO progress (a doomed/rejected
     *    send — bad token, 429…) → retry soon, but back off after [LOG_MAX_STALL_RETRIES] so it can't
     *    hold an expensive 60s probe+POST loop for the whole ride. */
    private enum class LogSendOutcome { CAUGHT_UP, RETRY, SEND_FAILED }

    /**
     * Uploads the part of the current ride's log not yet sent ([sentLogBytes]) to the developer's
     * Telegram via [LogReporter] (which redacts every GPS coordinate first, so no location data leaves
     * the device), in chunks of [LOG_CHUNK_BYTES] — each `httpRequest` body MUST stay under the host
     * Binder transaction limit (~80 KB) or the whole POST fails. Sends at most [maxChunks] per call.
     *
     * Reads ONLY the not-yet-sent tail via a BYTE offset + [java.io.RandomAccessFile.seek], never the
     * whole file: at ride end the log is multi-MB and the periodic drains already sent the bulk, so a
     * `readText()` of the whole thing would be a CPU/IO spike landing exactly when the Karoo is saving
     * + uploading the activity (same Companion link, same CPU) — the rider feels it as "finishing the
     * ride got slower". Chunks are cut on a `\n` boundary and the offset advances by the chunk's
     * ENCODED byte length, so the next seek never splits a UTF-8 sequence.
     *
     * Runs entirely on [Dispatchers.IO] (the owning [scope] is Main — file IO + multipart build must
     * never touch Main → ANR). Advances [sentLogBytes] only per SUCCESSFUL chunk, so a failure just
     * retries from the same point next cycle; an in-flight guard stops the periodic and ride-end drains
     * overlapping, and [sentLogFilePath] resets the offset when the ride file changed under us.
     */
    private suspend fun sendLogTail(prefix: String, maxChunks: Int): LogSendOutcome = withContext(Dispatchers.IO) {
        if (!FileLogTree.enabled || !::karooSystem.isInitialized) return@withContext LogSendOutcome.CAUGHT_UP
        val file = FileLogTree.currentLogFile() ?: return@withContext LogSendOutcome.CAUGHT_UP
        // A concurrent send (periodic vs ride-end) WAITS here instead of being skipped — see logSendMutex.
        logSendMutex.withLock {
            // A new (or rotated) ride file → start its offset/sequence from the top.
            if (file.path != sentLogFilePath) {
                sentLogFilePath = file.path
                sentLogBytes = 0L
                logChunkSeq = 0
            }
            // Make sure the last second of buffered lines is on disk before we read.
            FileLogTree.requestFlush()
            delay(400)
            // Snapshot the length now; anything appended after is next call's tail.
            val len = runCatching { file.length() }.getOrNull() ?: return@withContext LogSendOutcome.RETRY
            if (len <= sentLogBytes) return@withContext LogSendOutcome.CAUGHT_UP
            val id = installId ?: runCatching { configManager.getOrCreateInstallId() }.getOrNull()
                ?.also { installId = it } ?: return@withContext LogSendOutcome.CAUGHT_UP
            // Coverage check BEFORE the heavy POSTs: out of range → bail in a few seconds (the probe
            // timeout) and let the caller retry on the short cadence, instead of the first doomed chunk
            // burning the full 60s send timeout. A live link falls straight through. Offline is RETRY
            // (cheap, keeps catching the link's return), NOT a SEND_FAILED (which would trip the backoff).
            if (!LogReporter.isReachable(karooSystem)) return@withContext LogSendOutcome.RETRY
            val sid = FileLogTree.sessionId
            val ver = BuildConfig.VERSION_NAME
            var sent = 0
            while (sentLogBytes < len && sent < maxChunks) {
                val want = minOf(LOG_CHUNK_BYTES.toLong(), len - sentLogBytes).toInt()
                val buf = ByteArray(want)
                val readOk = runCatching {
                    java.io.RandomAccessFile(file, "r").use { raf ->
                        raf.seek(sentLogBytes)
                        raf.readFully(buf)
                    }
                }.isSuccess
                if (!readOk) {
                    Timber.w("KVP log upload ($prefix) read failed at byte $sentLogBytes")
                    break
                }
                val atEof = sentLogBytes + want >= len
                // If not at EOF, cut at the last newline in the RAW bytes so the chunk is whole lines
                // and `consumed` is byte-precise — no UTF-8 re-encoding that could drift if the window
                // ended mid-sequence (e.g. splitting a ✓ across chunks).
                var consumed = want.toLong()
                var usedBuf = buf
                if (!atEof) {
                    val nl = buf.indexOfLast { it == '\n'.code.toByte() }
                    if (nl >= 0) {
                        consumed = (nl + 1).toLong()
                        usedBuf = buf.copyOf(nl + 1)
                    }
                }
                val text = String(usedBuf, Charsets.UTF_8)
                if (text.isEmpty()) break
                val lines = text.count { it == '\n' }
                val fileName = "kghost_v${ver}_${id}_${sid}_p${"%03d".format(logChunkSeq)}_$DEVICE_LABEL.log"
                val caption = "KGhost log ($prefix)\nAnon tag: $id\nSession: $sid | $DEVICE_LABEL | v$ver | $lines lines"
                val res = LogReporter.sendLogFile(text, fileName, caption, karooSystem)
                if (res.ok) {
                    sentLogBytes += consumed
                    logChunkSeq += 1
                    sent++
                } else {
                    Timber.w("KVP log upload ($prefix) chunk failed: ${res.message}")
                    break
                }
            }
            if (sent > 0) Timber.i("KVP log upload ($prefix) ✓ — $sent chunk(s), through byte $sentLogBytes")
            // Fully delivered → CAUGHT_UP. Made progress but hit maxChunks → RETRY (drain the rest soon).
            // Zero progress with bytes still pending → the reachable link accepted the probe but the
            // upload failed → SEND_FAILED (counts toward backoff).
            when {
                sentLogBytes >= len -> LogSendOutcome.CAUGHT_UP
                sent > 0 -> LogSendOutcome.RETRY
                else -> LogSendOutcome.SEND_FAILED
            }
        }
    }

    /**
     * The host calls this to receive map overlay effects. We keep the emitter and feed it the ghost
     * marker from the ② branch of the tick. setCancellable nulls it when the host tears the map down.
     */
    override fun startMap(emitter: Emitter<MapEffect>) {
        // Mutate the map state under mapLock — the tick's publishGhostMarker also reads/writes
        // mapEmitter/lastGhostMarker inside synchronized(mapLock), and the host calls startMap /
        // the cancellable from its OWN thread; without the lock those interleave. Reset
        // lastGhostMarker (force a fresh Show on the next tick) and the heartbeat clock so the new
        // map gets the symbol promptly.
        synchronized(mapLock) {
            mapEmitter = emitter
            lastGhostMarker = null
            lastGhostEmitMs = 0L
            lastIconRes = 0
        }
        Timber.d("KVP startMap")
        emitter.setCancellable {
            synchronized(mapLock) {
                // Only tear down if THIS emitter is still the current one. The host can call
                // startMap(B) before cancelling A (page re-entry), and a bare `mapEmitter = null`
                // would then blank B — the map stays dark until the next startMap. Identity, not
                // presence, is what the cancellable is allowed to act on.
                if (mapEmitter === emitter) {
                    mapEmitter = null
                    lastGhostMarker = null
                    lastGhostEmitMs = 0L
                    lastIconRes = 0
                    Timber.d("KVP stopMap (cancellable)")
                } else {
                    Timber.d("KVP stopMap (cancellable) for a superseded emitter — current one kept")
                }
            }
        }
    }

    /**
     * Reconciles the desired ghost marker against what is currently shown and emits the minimal
     * MapEffect: Show (first time or moved >= MARKER_MIN_MOVE_M), Hide (was shown, now gone), or
     * nothing. Idempotent and safe to call from any path (tick, clear, stop).
     */
    private fun publishGhostMarker(next: GhostMarker?) {
        synchronized(mapLock) {
            val em = mapEmitter
            if (em == null) {
                // No map layer (host hasn't called startMap, or tore it down). Nothing to emit; the
                // next startMap resets state and the tick re-shows.
                if (next != null) Timber.d("KVP ghost: no mapEmitter, skip")
                return
            }
            val now = SystemClock.elapsedRealtime()
            // Resolve the icon for the desired marker up front so an icon/size change can both force a
            // re-emit AND trigger a Hide+Show (a bare same-id re-emit only moves, doesn't swap drawable).
            val cfg = activeConfig.value
            // The on-map ghost icon can be a per-profile override — resolve it against the active
            // profile (a small roster scan + one short-lived allocation; trivial at ~5 Hz).
            val ghostIcon = resolveProfile(cfg, activeProfileId).ghostIcon
            // Size follows the map zoom automatically (Symbol.Icon has no size field; we swap S/M/L).
            // A zoom change flips iconRes → iconChanged below → Hide+Show, so the icon rescales promptly.
            val iconRes = if (next != null) ghostIconRes(ghostIcon, ghostSizeForZoom(currentMapZoom)) else 0
            val iconChanged = next != null && lastIconRes != 0 && iconRes != lastIconRes
            // Heartbeat: if the current marker hasn't moved enough to re-show on its own, force a
            // re-assert once the heartbeat window elapses so a host map redraw can't drop it for good.
            // An icon/size change also forces a re-emit so the new drawable applies promptly.
            val force = next != null && ((now - lastGhostEmitMs) >= GHOST_HEARTBEAT_MS || iconChanged)
            // The host process can die between frames. onNext is a SYNCHRONOUS binder transact
            // (karoo-ext's IHandler passes flags=0, unlike onError/onComplete which are oneway),
            // so a DeadObjectException/RemoteException surfaces right here — inside a root
            // coroutine, and the app installs no CoroutineExceptionHandler anywhere, so letting it
            // escape kills the process and takes the in-memory ride state with it. Same hazard the
            // stream field already guards in GapStreamDataType; the map path never got it.
            runCatching {
                when (val decision = decideMapEmit(lastGhostMarker, next, MARKER_MIN_MOVE_M, force)) {
                    is MapEmit.Show -> {
                        val m = decision.marker
                        // Drawable changed (rider switched icon/size mid-ride): hide first so the re-Show
                        // actually swaps the bitmap instead of just repositioning the old one.
                        if (iconChanged) em.onNext(HideSymbols(listOf(GHOST_SYMBOL_ID)))
                        // Rotate all directional icons (arrow, ghost, cyclist) to the route heading.
                        // DOT is rotationally symmetric so stays at 0°.
                        val orientation = if (ghostIconRotates(ghostIcon)) m.bearingDeg else 0.0f
                        em.onNext(
                            ShowSymbols(
                                listOf(Symbol.Icon(GHOST_SYMBOL_ID, m.lat, m.lng, iconRes, orientation)),
                            ),
                        )
                        lastGhostMarker = m
                        lastGhostEmitMs = now
                        lastIconRes = iconRes
                        // Log only the interesting Shows (heartbeat re-assert / icon swap), NOT every ~1 Hz
                        // routine move — a per-tick String.format("%.5f", …) would box+format every second
                        // for hours, and the arg is built even in release (before the no-op log call).
                        // Include zoom + size here so an icon-swap caused by a zoom change is self-explanatory
                        // (answers "is the zoom affecting the ghost?").
                        if (force || iconChanged) {
                            Timber.d(
                                "KVP ghost SHOW force=$force iconChanged=$iconChanged " +
                                    "zoom=${"%.1f".format(currentMapZoom)} size=${ghostSizeForZoom(currentMapZoom)} " +
                                    "lat=${"%.5f".format(m.lat)} lng=${"%.5f".format(m.lng)}",
                            )
                        }
                    }
                    MapEmit.Hide -> {
                        em.onNext(HideSymbols(listOf(GHOST_SYMBOL_ID)))
                        lastGhostMarker = null
                        lastIconRes = 0
                        // Reset the heartbeat clock so "time since last shown" doesn't carry a stale value
                        // across a Hide (the next Show forces anyway because lastGhostMarker is null).
                        lastGhostEmitMs = now
                        Timber.d("KVP ghost HIDE")
                    }
                    MapEmit.None -> {}
                }
            }.onFailure { e ->
                // Drop the emitter ONLY for a genuinely dead host. Nothing but a host-initiated startMap
                // ever re-assigns mapEmitter, and startMapLoop reads null as "no map page attached" and
                // stops publishing — so dropping it on a transient throw (a saturated binder buffer, say)
                // would blank the ghost for the REST of the ride unless the rider happens to navigate off
                // the map page and back. Keeping it costs one dropped frame at ~5 Hz, and the state fields
                // are left untouched so the next frame re-decides and re-emits the same Show/Hide.
                // Never emitter.onError(e): that is another IPC on the same dead binder.
                if (e is android.os.DeadObjectException) {
                    Timber.w(e, "KVP ghost emit failed: host is gone, dropping the map emitter")
                    mapEmitter = null
                    lastGhostMarker = null
                    lastGhostEmitMs = 0L
                    lastIconRes = 0
                } else {
                    Timber.w(e, "KVP ghost emit failed; keeping the emitter for the next frame")
                }
            }
        }
    }

    /**
     * Dedicated ~5 Hz loop that makes the on-map ghost GLIDE instead of hopping once per gap tick.
     * It reads the [mapGhostState] snapshot the 1 Hz tick publishes and [MapGlide]-interpolates BETWEEN
     * the two most recent published ghost distances (lag, never lead — see [MapGlide]), then emits the
     * marker. Driving the marker off the SAME values the gap field publishes keeps the two coordinated;
     * the old wall-clock extrapolation ran the marker ahead of the field. The loop is the SOLE emitter
     * of the ghost during a ride (both show and hide), so there is no race with the tick — the tick only
     * flips [mapGhostState]. Started in [startTick], cancelled in [stopTick]/[stopTickAndJoin].
     */
    private fun startMapLoop() {
        if (mapLoopJob?.isActive == true) return
        mapLoopJob = scope.launch(Dispatchers.Default) {
            // The two most recent published ghost distances + their monotonic stamps. [MapGlide] interpolates
            // strictly between them so the marker trails the field's published ghost by ≤ one tick and
            // never leads it. Reset on hide so a re-show doesn't glide across the blank.
            var prevDistM = Double.NaN
            var prevMonoMs = 0L
            var curDistM = Double.NaN
            var curMonoMs = 0L
            while (isActive) {
                // Back off to a slow poll when there is no ghost to show (VP mode / before the first
                // route match), while the ride is paused — a paused ghost is frozen in place
                // (the tick republishes the same frozen distance), so the ~5 Hz rate buys nothing
                // during a café stop — OR while no map layer is attached. The host only calls
                // startMap() while the map page is rendered, so [mapEmitter] is null for every minute
                // the rider spends on a DATA page: without it in this condition the loop woke ~5×/s
                // for a whole route ride only to fall through the null-emitter hide below. The next
                // slow delay (≤ MAP_IDLE_REFRESH_MS) restores the fast rate, so re-attaching the map
                // costs ≤1 s before the first glide frame — the same latency the other idle paths
                // already accept.
                val s = mapGhostState
                delay(if (s == null || ridePaused || mapEmitter == null) MAP_IDLE_REFRESH_MS else mapRefreshMs)
                val s2 = mapGhostState
                if (s2 == null || mapEmitter == null || !activeConfig.value.showGhostOnMap) {
                    publishGhostMarker(null) // hide (idempotent — no-op when already hidden)
                    prevDistM = Double.NaN
                    curDistM = Double.NaN // don't glide across the gap when the ghost re-appears
                    continue
                }
                // A new tick published a distance? Shift current → previous so we glide from the value
                // the field last showed to the value it shows now. Keyed on monoMs (monotonic per tick).
                if (s2.monoMs != curMonoMs) {
                    prevDistM = curDistM
                    prevMonoMs = curMonoMs
                    curDistM = s2.ghostDistM
                    curMonoMs = s2.monoMs
                }
                val nowMs = SystemClock.elapsedRealtime()
                val ghostDistM = MapGlide.interpDistM(prevDistM, prevMonoMs, curDistM, curMonoMs, nowMs)
                val marker = GhostMapPresenter.marker(ghostDistM, s2.path, fresh = true)
                publishGhostMarker(marker)
            }
        }
    }

    /**
     * Reacts to a navigation-state change. On [OnNavigationState.NavigationState.NavigatingRoute]
     * (and only when racing is enabled) it decodes the route, loads candidate tracks, runs the
     * matcher, fills the per-segment elevation profile, and switches the tick to route mode. Any
     * other state (Idle / NavigatingToDestination) clears route mode → falls back to ① VP.
     */
    private fun onNavigationState(event: OnNavigationState) {
        val state = event.state
        // Keep the latest event so rematchOnSettingsChange() can replay it after a mid-ride settings
        // change. Resolve + stamp the settings signature only for ROUTE events (the only ones whose
        // gate/match read the resolved settings) — the host re-emits nav states constantly, and a
        // roster scan + EffectiveProfile alloc per non-route emission would be pure waste.
        lastNavEvent = event
        val effNow = if (state is OnNavigationState.NavigationState.NavigatingRoute) {
            resolveProfile(activeConfig.value, activeProfileId).also { lastMatchSig = matchSignature(it) }
        } else {
            null
        }
        // Compact + deduped: the host re-emits NavigatingRoute MANY times (computing climbs/progress);
        // logging the full object (polyline + climbs arrays) on every re-emit floods the log. Summarise,
        // and log only when the summary changes. The dedup key avoids String.format (which allocates a
        // Formatter + StringBuilder) on the hot re-emit path — toInt() is allocation-free by JVM rules
        // for small values; the full formatted string is built only when something actually changes.
        val navKey = when (state) {
            is OnNavigationState.NavigationState.NavigatingRoute ->
                "NavigatingRoute|${state.name}|${state.routeDistance.toInt()}|${state.rejoinDistance != null || state.rejoinPolyline != null}"
            else -> state::class.simpleName ?: "?"
        }
        if (navKey != lastNavLog) {
            lastNavLog = navKey
            val logMsg = when (state) {
                is OnNavigationState.NavigationState.NavigatingRoute ->
                    "NavigatingRoute name=${state.name} routeLen=${"%.0f".format(state.routeDistance)} " +
                        "rejoin=${state.rejoinDistance != null || state.rejoinPolyline != null}"
                else -> navKey
            }
            Timber.d("nav=$logMsg")
        }
        if (state is OnNavigationState.NavigationState.NavigatingRoute &&
            // Gate on BOTH the mode (raceEnabled) AND eff.active (master kill-switch + per-profile
            // enable). Without the eff.active check the heavy match (polyline decode + candidate file IO
            // + O(n) SegmentMatcher) would run on a disabled profile or while the master switch is off —
            // the tick would then just discard it. Honors the "master off ⇒ fully inert" contract.
            effNow != null && effNow.active && effNow.raceEnabled
        ) {
            // Track REJOIN state live (the host re-emits NavigatingRoute as it computes a rejoin, so this
            // updates even though the heavy match below dedups on the polyline). A non-null rejoin means
            // the rider is off-route being guided back → the route position is not trustworthy; the tick
            // reads it. Diagnostic-only today (it annotates the route tick's log line), but it is the
            // host's own "rider is off the line" signal, so keep it stamped.
            lastRejoinActive = state.rejoinDistance != null || state.rejoinPolyline != null
            // A route is present → cancel any pending debounced teardown from a prior transient blip.
            // Because lastMatchedPolyline is preserved across a cancelled pending-clear, a blip→same-
            // route sequence dedups below and does NOT re-match.
            clearJob?.cancel()
            clearJob = null
            // Only do the heavy match while RECORDING. While previewing on standby, stash the latest
            // route event and bail — startTick() replays it once recording begins. (A route loaded
            // mid-ride hits this with isRecording already true and matches immediately.)
            if (!isRecording) {
                pendingNavState = event
                return
            }
            pendingNavState = null
            val routePolyline = state.routePolyline
            // Dedup ON POLYLINE ALONE: the host re-emits the SAME NavigatingRoute many times as it
            // computes climbs/progress. If this is a re-emit of the route we already claimed, ignore
            // it — re-running the full match would saturate the Default pool and starve the
            // assignment of routeMode. We deliberately do NOT also require `routeMode != null`:
            // lastMatchedPolyline is set BEFORE the launch (so the in-flight first match is covered),
            // and clearRouteMode() nulls it on failure/non-route — so a genuinely failed/cleared route
            // re-matches on the next emit. Requiring routeMode != null here would, while the FIRST
            // match is still running (routeMode still null), let same-route re-emits cancel+restart it
            // (churn/starvation). Compare BEFORE launching anything.
            if (routePolyline == lastMatchedPolyline) return
            // A different (or first) route: cancel any in-flight match for the previous route so a
            // stale O(n) match can't run concurrently with the new one, then claim this polyline.
            matchJob?.cancel()
            lastMatchedPolyline = routePolyline
            // Capture the polyline this match OWNS. Every state mutation below is guarded by
            // `lastMatchedPolyline == mine`, so only the match owning the CURRENT polyline can
            // publish/clear: a superseded match (a newer route claimed lastMatchedPolyline) becomes a
            // no-op and can never overwrite/wipe the NEWER route's state.
            val mine = routePolyline
            val generation = ++matchGeneration
            // Off Main: polyline decode, candidate file IO, and segment matching are all heavier
            // than a frame. Default is fine; the candidate load does file IO but never overlaps a save
            // in practice (save runs at ride-end, matching at route-load).
            matchJob = scope.launch(Dispatchers.Default) {
                val matchStartMs = SystemClock.elapsedRealtime()
                runCatching {
                    val path = PolylinePath(Polyline.decode(routePolyline))
                    val bbox = BBox.around(path.points) ?: run {
                        if (lastMatchedPolyline == mine) clearRouteMode()
                        return@launch
                    }
                    currentCoroutineContext().ensureActive()
                    val eff = resolveProfile(activeConfig.value, activeProfileId)
                    val pick = eff.ghostPick
                    val key = routeKeyOf(state.name, path.totalM)
                    val store = trackStore()
                    val candidateIds = withContext(Dispatchers.IO) {
                        store.rankedCandidateIdsFor(bbox, CorridorSeeder.MAX_CANDIDATES)
                    }
                    val nowIds = candidateIds.toSet()
                    var agg = withContext(Dispatchers.IO) { aggregateStore().load(key) }
                    // Re-seed when the candidate SET changed enough (symmetric difference), not when its
                    // COUNT changed — auto-tidy churns the set at constant size, which a count gate misses.
                    val needsSeed = shouldReseed(agg, nowIds)
                    val justSeeded = needsSeed
                    // B2: parse the overlapping history on EVERY route load and build the path-following
                    // PacePatch (in-memory only, never persisted → must be rebuilt each load). The SAME
                    // track list also feeds the 1D CorridorSeeder when a (re)seed is needed, so we parse
                    // once here, off Main, rather than twice.
                    val tracks = withContext(Dispatchers.IO) { store.loadByIds(candidateIds) }
                    val pacePatch = PacePatch.build(tracks)
                    // Global gradient model: route-independent, so it is LOADED (not rebuilt) here.
                    val gradePace = GradePaceStore(TrackStorage.tracksDir(applicationContext)).load()
                    Timber.i("KVP route load: gradePace=%s", gradePace?.let { "coveredM=%.0f".format(it.coveredM) } ?: "absent")
                    // The race's comparator, from how much of the PLANNED path tier 1 can answer (the same
                    // PacePatch predicate the tick uses; LAST because the pick never changes hit/miss). Field
                    // logs 9fe84d/0cbb96: one track brushing ~3% of a route used to count as "has history" and
                    // pinned the gap at 0 for hours. Runs here on the matcher's Default dispatcher (8000 lookups
                    // for 200 km — never Main); the lambda isn't suspend, so cancellation goes through the Job.
                    val job = currentCoroutineContext()[Job]
                    val coverage = historyCoverage(
                        path,
                        { la, ln, b -> pacePatch.pace(la, ln, b, GhostPick.LAST) != null },
                        checkCancel = { job?.ensureActive() },
                    )
                    val comparator = chooseComparator(coverage, gradePace?.hasUsableBin == true)
                    Timber.i(
                        "KVP route comparator: coverage=%.1f%% gradeUsable=%s → %s",
                        100.0 * coverage, gradePace?.hasUsableBin == true, comparator,
                    )
                    if (needsSeed) {
                        val seedStartMs = SystemClock.elapsedRealtime()
                        // Store the no-parse id SET so the next load can diff against it.
                        val seeded = CorridorSeeder.seed(key, state.name, path, tracks).copy(seededTrackIds = nowIds.toList())
                        agg = withContext(Dispatchers.IO) { aggregateStore().save(seeded); seeded }
                        Timber.i(
                            "KVP grid: corridor-seeded $key from ${tracks.size} track(s) (set=${nowIds.size}) in ${SystemClock.elapsedRealtime() - seedStartMs}ms",
                        )
                        if (FileLogTree.enabled) {
                            val n = seeded.nodes.size
                            val ge1 = seeded.nodes.count { it.count >= 1 }
                            val ge2 = seeded.nodes.count { it.count >= AGG_MIN_LAPS }
                            val hist = seeded.nodes.groupingBy { it.count }.eachCount().toSortedMap()
                            Timber.i(
                                "KVP seed diag: nodes=%d covered(≥1)=%d (%d%%) avg(≥2)=%d (%d%%) counts=%s",
                                n, ge1, if (n > 0) ge1 * 100 / n else 0,
                                ge2, if (n > 0) ge2 * 100 / n else 0, hist,
                            )
                        }
                    }
                    // A TARGET route publishes no recorded segments (the number never races them); the marker
                    // curves are built for both comparators below and picked by the race's latch.
                    val aggSegments = agg?.toLiveSegments(pick).orEmpty()
                    val matched = if (comparator == RaceComparator.TARGET) emptyList() else aggSegments
                    when {
                        comparator == RaceComparator.TARGET -> Timber.i(
                            "KVP grid: '${state.name}' races the Ghost-Pace target (${aggSegments.size} recorded stretch(es) ignored)",
                        )
                        matched.isEmpty() -> Timber.i(
                            "KVP grid: no raceable $pick for '${state.name}' yet — past self where history answers, neutral fill elsewhere",
                        )
                        else -> Timber.i("KVP grid: racing $pick on ${matched.size} stretch(es)${if (justSeeded) " (just seeded)" else ""}")
                    }
                    // Build the continuous whole-route ghosts (recorded stretches + VP-pace fills) that
                    // places the MAP MARKER. Fill pace = the always-present VP target (default 20 km/h), so
                    // the marker always flows across gaps with no recorded history. This VP-fill pace is
                    // UNRELATED to GhostIntegrator's (dead) vpTimePerM constructor arg above — that one no
                    // longer affects anything; this one genuinely drives where the map ghost is drawn.
                    // NOTE: the per-profile target is snapshotted at match time; a mid-route profile
                    // change takes effect only after a re-match (nav state change). The live per-tick gap
                    // still uses the current target via eff.targetSpeedMs — only the VP-fill pace is snapshotted.
                    // BOTH curves are built: the race draws the one for its LATCHED comparator (RouteMode.ghostFor),
                    // which after a reroute may differ from this route's classification.
                    val historyGhost = RouteGhost.build(path.totalM, aggSegments, eff.targetSpeedMs)
                    val targetGhost = RouteGhost.build(path.totalM, emptyList(), eff.targetSpeedMs)
                    // Single atomic publish: path + segments + ghost together so the tick never sees a
                    // NEW path paired with OLD segments. Guarded: only publish if a newer route has not
                    // superseded us (lastMatchedPolyline still ours). The `mine` claim is the polyline
                    // STRING, so a settings-change re-match of the SAME route re-claims an equal string —
                    // the ensureActive() is what stops this (cancelled) match from publishing a result
                    // built under the OLD settings over the replacement's.
                    currentCoroutineContext().ensureActive()
                    if (matchStillOwns(mine, lastMatchedPolyline, generation, matchGeneration)) {
                        routeMode = RouteMode(path, mine, state.name, matched, historyGhost, targetGhost, state.routeDistance, pacePatch, gradePace, agg, comparator, clearGen = routeGen.current())
                        // Diagnostic for the scale question: the Karoo's own routeDistance vs the
                        // decoded-polyline length (the scale segments + the ghost curve live on). A large
                        // delta means the host and our polyline disagree about how long the route is,
                        // which would shift every segment bound and the ghost curve against each other.
                        Timber.d(
                            "route mode ON: ${matched.size} segment(s), historyGhost=${historyGhost != null} targetGhost=${targetGhost != null} " +
                                "on '${state.name}' karooLen=${"%.0f".format(state.routeDistance)} " +
                                "polyLen=${"%.0f".format(path.totalM)} delta=${"%.0f".format(state.routeDistance - path.totalM)} " +
                                "matchMs=${SystemClock.elapsedRealtime() - matchStartMs}",
                        )
                    }
                }.onFailure { e ->
                    // A cancellation (superseding route / teardown) must propagate, not be swallowed
                    // as a match failure — otherwise clearRouteMode() would wipe the NEW route's state.
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Timber.w(
                        e,
                        if (integrator != null) "route matching failed; the B2 race continues post-route"
                        else "route matching failed; staying in ① VP mode",
                    )
                    if (lastMatchedPolyline == mine) clearRouteMode()
                }
            }
        } else {
            // Non-route state (or racing disabled): the previewed/active route went away, so drop any
            // deferred preview match so startTick() doesn't later replay a dead route.
            pendingNavState = null
            lastRejoinActive = false
            // Debounce the teardown: the host can emit a transient Idle/NavigatingToDestination blip
            // between NavigatingRoute re-emits. Clearing immediately would null
            // routeMode/lastMatchedPolyline → a needless full re-match (and a one-tick VP/`---` flicker)
            // on the next same-route re-emit. Schedule the clear after a grace; a returning route
            // cancels it (above). Only schedule if there is something to clear and no clear is pending.
            if ((routeMode != null || lastMatchedPolyline != null) && clearJob?.isActive != true) {
                clearJob = scope.launch { // scope is Dispatchers.Main
                    delay(ROUTE_CLEAR_GRACE_MS)
                    clearRouteMode()
                    clearJob = null
                }
            }
        }
    }

    /**
     * The resolved settings the route gate + match depend on; a change makes the current match stale.
     * A small value object (not a string) so the per-nav-emission stamp allocates next to nothing.
     * targetSpeedMs is deliberately EXCLUDED: it only snapshots the VP-FILL pace (the live gap reads
     * the current target every tick), and including it would clear + fully re-match the route on
     * every keystroke while the rider edits the Ghost Pace mid-navigation — the stale fill pace until
     * the next route load is the long-standing, documented trade (see the match NOTE above).
     * ONE exception: a pick-only repick rebuilds BOTH ghost curves, and it does so from the CURRENT
     * target — so a pending Ghost-Pace edit also lands the next time the rider changes pick.
     */
    internal data class MatchSig(val active: Boolean, val raceEnabled: Boolean, val pick: GhostPick)

    private fun matchSignature(eff: EffectiveProfile): MatchSig =
        MatchSig(eff.active, eff.raceEnabled, eff.ghostPick)

    /**
     * Re-evaluates the route gate/match when the RESOLVED settings change mid-ride (a config edit or a
     * ride-profile switch). The match snapshots the mode/pick/fill-target and dedups re-emits on the
     * polyline, so without this a mid-ride change keeps serving the OLD settings until the next route
     * load: a switch to a Fixed-pace profile would keep racing the old segments, and a pick change
     * (Best→Last→Average) would never apply. On a real change: drop the claim + route mode and replay
     * the latest nav event so the gate and match re-run under the new settings (a now-closed gate means
     * the clear simply stands and the tick falls back to ① VP). Runs on [scope] (Main), same as
     * onNavigationState, so there is no race with the gate's own signature stamp.
     */
    private fun rematchOnSettingsChange() {
        val sig = matchSignature(resolveProfile(activeConfig.value, activeProfileId))
        if (sig == lastMatchSig) return
        val previous = lastMatchSig
        lastMatchSig = sig
        val current = routeMode
        when (rematchActionFor(previous, sig, current?.polyline, lastMatchedPolyline, pendingNavState != null)) {
            // Nothing claimed/stashed ⇒ nothing the change could have staled; the next nav event
            // resolves fresh.
            RematchAction.NONE -> return
            // A pick-only change can reuse the already loaded history, aggregate and pace models.
            // Preserve the path-following integrator and publish one coherent replacement for the
            // map curve.
            RematchAction.REPICK -> {
                current ?: return
                repickJob?.cancel()
                val eff = resolveProfile(activeConfig.value, activeProfileId)
                repickJob = scope.launch(Dispatchers.Default) {
                    val switched = current.withPick(sig.pick, eff.targetSpeedMs)
                    withContext(Dispatchers.Main) {
                        if (repickStillValid(lastMatchSig, sig, routeMode, current, lastMatchedPolyline)) {
                            routeMode = switched
                            Timber.i("KVP grid: repick → ${sig.pick} on ${switched.segments.size} stretch(es)")
                        }
                    }
                }
                return
            }
            // The initial match is still running: restart it so the latest pick is captured. No route
            // state or race anchor has been published yet, so clearing the claim is safe.
            RematchAction.RESTART_MATCH -> {
                matchJob?.cancel()
                matchGeneration++
                lastMatchedPolyline = null
                lastNavEvent?.let { onNavigationState(it) }
                return
            }
            RematchAction.FULL_REMATCH -> {
                Timber.i("KVP settings changed mid-route → re-matching ($sig)")
                clearRouteMode()
                lastNavEvent?.let { onNavigationState(it) }
            }
        }
    }

    /** Clears ② route mode so the tick falls back to ① Ghost Pace behavior. */
    private fun clearRouteMode() {
        // An explicit clear supersedes any pending debounced clear. The delayed clear path calls this
        // then sets clearJob = null itself, so we only cancel a still-active job here (a direct caller:
        // a settings-change re-match, or a match failure; onDestroy/stopTick use resetRideAnchor). Cancelling the very coroutine that is
        // running this is benign — there is no suspension point after this call — but the takeIf keeps
        // it tidy. We deliberately do NOT null clearJob here; the delayed path nulls it on its own.
        clearJob?.takeIf { it.isActive }?.cancel()
        // Cancel any in-flight match and drop the dedup key so a later same-route emit re-matches.
        matchJob?.cancel()
        // Same reason: a repick resolved against the mode we are about to drop must not land after it.
        repickJob?.cancel()
        lastMatchedPolyline = null
        routeMode = null
        // Route-local marker/finish state is NOT reset here (an in-flight tick would write after it): the
        // tick resets it when it sees the next route's newer generation.
        routeGen.onClear()
        SegmentInfoHolder.clear()
        // Clear the map-loop snapshot AND hide directly. publishGhostMarker is internally synchronized
        // on mapLock, so it is safe to call from any caller thread (this can run on a Default coroutine
        // via onNavigationState).
        mapGhostState = null
        publishGhostMarker(null)
    }

    /** Compact one-line summary of the active settings, for the log (config-change + ride-start baseline). */
    private fun configSummary(c: KGhostConfig): String =
        "raceEnabled=${c.raceEnabled} target=${"%.1f".format(c.targetMs())}m/s pick=${c.ghostPick} " +
            "showMap=${c.showGhostOnMap} icon=${c.ghostIcon} entryAlert=${c.segmentEntryAlert} " +
            "exitAlert=${c.segmentExitAlert} autoRecord=${c.autoRecord} replayGrade=${c.replayGrade}"

    /**
     * On ride start, if all-files access is missing (and the master switch is on), fire the decaying
     * missing-permission reminder (see [PermissionAlertSchedule]) and persist the new schedule state so
     * the throttle survives process death. No-op when the permission is present or the master switch is
     * off. Reads/writes config on [Dispatchers.IO] via the existing ConfigurationManager.
     */
    private fun maybeAlertMissingPermission() {
        if (StoragePermission.hasAllFilesAccess(applicationContext)) return
        // Two near-simultaneous RideState.Recording emissions (e.g. a host reconnect storm) can each
        // launch this coroutine. Without serialization both would read the same (firedCount,
        // lastFiredEpoch) via loadConfigFlow().first() before either writes back, so both would pass
        // PermissionAlertSchedule.decide() and both dispatch an alert — a duplicate alert plus a lost
        // firedCount increment. permAlertMutex.withLock makes the whole load→decide→dispatch→write
        // sequence a single-flight critical section: the second coroutine only starts its read after
        // the first has already written, so it observes the updated (firedCount, lastFiredEpoch) and
        // decide() correctly throttles it.
        scope.launch(Dispatchers.IO) {
            permAlertMutex.withLock {
                val cfg = configManager.loadConfigFlow().first()
                if (!cfg.masterEnabled) return@withLock
                val now = System.currentTimeMillis()
                val next = PermissionAlertSchedule.decide(
                    PermAlertState(cfg.permAlertFiredCount, cfg.permAlertLastFiredEpoch), now,
                ) ?: return@withLock
                karooSystem.dispatch(
                    InRideAlert(
                        id = "kghost-perm-$now",
                        icon = R.drawable.ic_ghost,
                        title = applicationContext.getString(R.string.perm_alert_title),
                        detail = applicationContext.getString(R.string.perm_alert_detail),
                        autoDismissMs = 10_000L,
                        backgroundColor = R.color.perm_alert_bg,
                        textColor = R.color.perm_alert_text,
                    ),
                )
                configManager.updateConfig {
                    it.copy(permAlertFiredCount = next.firedCount, permAlertLastFiredEpoch = next.lastFiredEpoch)
                }
                Timber.d("KVP perm alert fired count=${next.firedCount}")
            }
        }
    }

    /**
     * At ride start, announces once what automatic discovery stored since the last ride. The count is
     * cleared BEFORE the dispatch (see [consumeFoundRides]); same colour/id pattern as the permission
     * alert, info hue.
     */
    private fun maybeAlertFoundRides() {
        scope.launch(Dispatchers.IO) {
            val n = consumeFoundRides(
                load = { configManager.loadConfigFlow().first() },
                update = configManager::updateConfig,
            ) ?: return@launch
            val now = System.currentTimeMillis()
            karooSystem.dispatch(
                InRideAlert(
                    id = "kghost-found-$now",
                    icon = R.drawable.ic_ghost,
                    title = applicationContext.resources.getQuantityString(R.plurals.discovery_found_rides, n, n),
                    detail = null,
                    autoDismissMs = 10_000L,
                    backgroundColor = R.color.segment_alert_bg,
                    textColor = R.color.segment_alert_text,
                ),
            )
            Timber.i("KVP discovery: found-rides alert n=$n")
        }
    }

    // `.sample()` is a @FlowPreview API; opting in here (same convention as KSafe's LocationManager).
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun startTick() {
        if (tickJob?.isActive == true) {
            Timber.d("KVP startTick SKIP (tick already active)")
            return
        }
        // Ride-start config baseline: guarantees every ride's log records the active settings even if the
        // last config-change line rotated out of the file (answers "what settings was this ride on?").
        // lastNav/pendingNav surface WHETHER the nav stream has delivered any state by the time
        // recording starts — key for the "route loaded before the ride → ghost never appears" case:
        // `none` means streamNavigationState gave us nothing yet (a route settled before we subscribed,
        // or navigation isn't active), so route mode can't engage and the map ghost stays hidden.
        Timber.i(
            "KVP startTick START (route=${routeMode != null}) " +
                "lastNav=${lastNavEvent?.state?.let { it::class.simpleName } ?: "none"} " +
                "pendingNav=${pendingNavState != null} config: ${configSummary(activeConfig.value)}",
        )
        isRecording = true
        // Only stamp the epoch on a genuinely fresh start. If the tick coroutine previously died
        // mid-ride (e.g. an exception) a later Recording emission re-enters startTick; without this
        // guard it would reset the epoch mid-ride → wrong track id / partial double-save risk. The
        // epoch is cleared to 0L by stopTick()/finishAndSaveRecording(), so the next ride after an
        // Idle still gets a fresh stamp.
        if (recordingStartedEpoch == 0L) {
            recordingStartedEpoch = System.currentTimeMillis()
            replayRide = false
            replayCloseJob?.cancel()
            scope.launch(replayFitsDispatcher) { replayFits().closeClaim() }
            // Rotate the diagnostic log to a fresh per-ride file so each ride's logs are
            // self-contained and distinguishable. No-op when file logging is disabled.
            FileLogTree.newRide(recordingStartedEpoch)
            // Fresh ride file ⇒ nothing uploaded yet from it. Null the tracked path so the next drain
            // re-syncs the byte offset to the new file (belt-and-suspenders with sendLogTail's guard).
            sentLogBytes = 0L
            sentLogFilePath = null
            logChunkSeq = 0
            // Per-ride cadence probes: one ride, one distribution.
            locProbe.reset(); distProbe.reset(); fixAgeProbe.reset()
            locTrustedCount = 0L; tickCount = 0L; distRepeatTicks = 0L
            locRepeatCount = 0L; locRepeatMovingCount = 0L; probeRiderMoving = false
            lastLocLat = Double.NaN; lastLocLng = Double.NaN
            lastCadenceLogMs = 0L; lastTickDistM = Double.NaN
            // The route-load line is the only other place this shows, so a no-route ride never said whether
            // the gradient model exists (field logs: "absent" on every device that never imported).
            scope.launch(Dispatchers.IO) {
                val gp = GradePaceStore(TrackStorage.tracksDir(applicationContext)).load()
                Timber.i("KVP ride start: gradePace=%s", gp?.let { "coveredM=%.0f usable=%b".format(it.coveredM, it.hasUsableBin) } ?: "absent")
            }
        }
        // GPS location consumer — subscribed only while Recording. `lastFix` is the ONE position source
        // the ride uses: the RECORDER, the historical-pace lookup, and the marker's route projection all
        // read it (the Karoo's own DISTANCE_TO_DESTINATION stream fed the pre-B2 route position and was
        // dropped once the projection replaced it). We stream the LOCATION DataType
        // (not streamLocation()) because only the DataType carries LOC_ACCURACY, which we use to keep a
        // cached/default pre-lock fix OUT of the recorded track. lastLat/lastLng are written ONLY for a
        // trusted (accurate) fix. @Volatile (written here, read on the tick).
        // Throttle for the loc log: log the fix whenever the TRUST state flips (the acquisition story —
        // cached pre-lock fix → real lock — fully captured) but only ~every 5 s in steady state (an
        // unchanging trusted=true / acc=5m every second is just noise). Reset per ride with the job.
        var lastLocLogMs = 0L
        var lastLocTrusted: Boolean? = null
        if (locationJob?.isActive != true) {
            locationJob = karooSystem.streamDataFlow(DataType.Type.LOCATION).onEach { state ->
                locArrivals.on(state) // BEFORE any filter — see StreamArrivals
                val dp = (state as? StreamState.Streaming)?.dataPoint ?: return@onEach
                val lat = dp.values[DataType.Field.LOC_LATITUDE]
                val lng = dp.values[DataType.Field.LOC_LONGITUDE]
                val acc = dp.values[DataType.Field.LOC_ACCURACY]
                if (lat == null || lng == null || !lat.isFinite() || !lng.isFinite()) return@onEach
                val trusted = acc != null && acc.isFinite() && acc <= GPS_GOOD_ACCURACY_M
                if (trusted) {
                    // LOC_BEARING (deg, 0..360) when present — used only to disambiguate the D0 bootstrap
                    // pass on a self-overlapping route. NaN when the fix carries no heading.
                    val hdg = dp.values[DataType.Field.LOC_BEARING]?.takeIf { it.isFinite() } ?: Double.NaN
                    lastFix = GpsFix(lat, lng, SystemClock.elapsedRealtime(), hdg)
                }
                val nowMs = SystemClock.elapsedRealtime()
                // Cadence probe BEFORE the log throttle — the throttled line below is exactly what
                // must never be used to infer this stream's rate again.
                locProbe.mark(nowMs)
                if (trusted) locTrustedCount++
                if (lat == lastLocLat && lng == lastLocLng) {
                    locRepeatCount++
                    if (probeRiderMoving) locRepeatMovingCount++
                }
                lastLocLat = lat; lastLocLng = lng
                if (trusted != lastLocTrusted || nowMs - lastLocLogMs >= 5_000L) {
                    lastLocTrusted = trusted
                    lastLocLogMs = nowMs
                    Timber.d(
                        "KVP loc: lat=${"%.5f".format(lat)} lng=${"%.5f".format(lng)} " +
                            "acc=${acc?.let { "%.0f".format(it) } ?: "null"}m trusted=$trusted",
                    )
                }
            }.launchIn(scope)
        }
        // Live gradient consumer — the key into the global pace-vs-gradient model (tier 2), used only on
        // ground with no local history. Its own collector, not a tick combine() arm: the tick must never
        // stall waiting for a gradient sample, and an absent gradient is a legitimate state (the model is
        // simply not asked). Cancelled with the other stream jobs on reconnect/stop.
        if (gradeJob?.isActive != true) {
            // BENCH TESTING ONLY: Ride Replay can't mock the barometer, so on the bench the Karoo's own grade
            // reads ~0 on a replayed climb. Ride Replay publishes the recorded grade as its own data type
            // (percent, under SINGLE); while a replay is open it wins over the Karoo's, otherwise it reports
            // NotAvailable and the Karoo's grade is used. Its grade is used only with the settings switch on
            // (off by default); read once per ride, so a change applies from the next ride.
            val karooGrade = karooSystem.streamDataFlow(DataType.Type.ELEVATION_GRADE).map { false to it }
            val useReplayGrade = activeConfig.value.replayGrade
            // Always subscribed, whatever the switch says: it is also how a replay is told from a real ride.
            // Ride Replay sends one sample per replayed second; with no replay open it only sends NotAvailable.
            var replaySamples = 0
            // A dead Ride Replay ends its stream without a final NotAvailable; synthesise one so the Karoo's
            // grade takes over again instead of being dropped for the rest of the ride.
            val replay = karooSystem.streamDataFlow(REPLAY_GRADE_TYPE)
                .onEach {
                    // Not while paused: a replay opened at a café stop doesn't make the real ride a replay.
                    replaySamples = if (it is StreamState.Streaming && !ridePaused) replaySamples + 1 else 0
                    if (replaySamples == REPLAY_CONFIRM_SAMPLES && recorder.size() < REPLAY_MAX_RECORDED_POINTS) {
                        markReplayRide()
                    }
                }
                .onCompletion { cause -> if (cause == null) emit(StreamState.NotAvailable) }
                .filter { useReplayGrade }
                .map { true to it }
            val grades = merge(karooGrade, replay)
            val gate = GradeSourceGate()
            gradeJob = grades.onEach { (fromReplay, state) ->
                val wasOpen = gate.replayOpen
                val action = gate.onEvent(fromReplay, state)
                if (gate.replayOpen != wasOpen) {
                    Timber.i("KVP grade source: %s", if (gate.replayOpen) "ride-replay" else "karoo")
                }
                when (action) {
                    GradeSourceGate.Action.Ignore -> Unit
                    GradeSourceGate.Action.Refresh -> lastGradeMs = SystemClock.elapsedRealtime()
                    GradeSourceGate.Action.Clear -> {
                        lastGradePct = null
                        lastGradeMs = 0L
                    }
                    is GradeSourceGate.Action.Write -> {
                        val v = action.pct
                        // UNIT: assumed already a percentage. If a field log shows ratios (0.06 on a 6% ramp),
                        // multiply by 100 HERE — the one place that knows the unit — never at the lookup site.
                        lastGradePct = v?.takeIf { it.isFinite() }
                        lastGradeMs = SystemClock.elapsedRealtime()
                        if (!gradeUnitLogged) {
                            gradeUnitLogged = true
                            Timber.i("KVP grade sample: raw=%s replay=%s", v?.toString() ?: "null", fromReplay)
                        }
                    }
                }
            }.launchIn(scope)
        }
        // Start the ~5 Hz map loop that interpolates and emits the ghost marker between gap ticks.
        startMapLoop()
        // ① Ghost Pace state (used when route mode is OFF).
        // Dead-reckoning estimator that owns BOTH the effective distance and its quality: it
        // extrapolates (coasts) the DISTANCE stream at the last known speed during a GPS gap and
        // reports LONG_LOSS for a prolonged loss (the gap is then shown as an estimate, and the
        // tick gives up + blanks only after GPS_GIVEUP_S). Replaces the old DistanceProgress path.
        val coast = CoastingEstimator()
        // Per-EPISODE GPS-loss diagnostic state (diagnostics only — nothing here feeds the rider).
        // One line is emitted when an episode ENDS (quality back to LIVE after COASTING/LONG_LOSS), so
        // a whole ride yields a handful of lines. Detection below is an enum compare per tick; the
        // string is built only on an episode end AND only when the rider's diagnostic log is on.
        var lossPrevQuality = CoastQuality.LIVE
        var lossStartElapsedS = 0.0
        var lossWorst = CoastQuality.LIVE
        var lossNullSpeedTicks = 0
        // Non-LIVE TICKS in this episode. Not derivable from durS: that is an ELAPSED_TIME span, which
        // freezes on a pause and is rounded to the second, so a one-tick slip and a one-tick-plus-pause
        // dropout print the same durS. The tick count is what separates the two populations.
        var lossTicks = 0
        var lossAlerted = false
        var lossClockS = 0.0
        // Cache the ghost curve and rebuild it only when the target speed changes.
        // GhostPaceSource.curve() allocates a fresh curve on every call, so building it
        // inside the 1 Hz tick would churn a curve per second; instead we remember the target
        // it was built for and recompute lazily when that target changes.
        var cachedCurve: GhostCurve? = null
        var cachedTargetMs: Double? = null

        // ② route-mode per-tick state. The per-ride/route ANCHOR (projectorRoute/Polyline, race.moveStartS,
        // vpFirstMoveElapsedS, emptyWindowTicks, lastGoodRouteDistM, distMAtLastGoodM, relockGate, gpsAlertFired,
        // wasMoving, prevSegStartM, crossedFinish, the integrator + checkpoint fields) lives in INSTANCE FIELDS
        // (declared above) so it SURVIVES a mid-ride host reconnect that cancels+relaunches this tick. It is
        // reset by resetRideAnchor() at a genuine ride end; a genuine route change resets only the route-
        // SPECIFIC marker/finish state (the integrator + race clock are KEPT so the lead carries — 58866d8).
        // Throttle for the per-tick route-mode diagnostic log (≤ ~once per DIAG_LOG_MS); local — a reset on
        // reconnect just costs one extra diag line.
        // Throttle stamp on the MONOTONIC clock (SystemClock.elapsedRealtime), NOT wall-clock: the
        // Karoo serves a cached pre-GPS time and corrects it mid-ride, which can move the wall clock
        // BACKWARD by days/weeks. A throttle on wall-clock (now - last >= interval) then goes permanently
        // negative and silences every diag line for the rest of the ride — exactly when (cold start /
        // GPS settle) the logs matter most. elapsedRealtime never goes backward.
        var lastDiagLogMs = 0L
        val diagLogMs = 2500L
        // Edge-log of the per-profile/master gate: an inert tick logs nothing else, so without this a
        // rider disabling the profile mid-ride is indistinguishable from a dead tick in the ride log.
        var lastGateLog: String? = null

        val pending = snapshotRetiredTicks(retiredTicks)
        tickJob = scope.launch(Dispatchers.Default) {
            awaitRetiredTicks(pending) // single tick owner: see awaitRetiredTicks
            // Probe the RAW DISTANCE arrivals here: combine()+sample(REFRESH_MS) below discards this
            // timing, and it is the timing that decides whether a repeated sampled value is a genuine
            // freeze or just a stream slower than the tick.
            val distance = karooSystem.streamDataFlow(DataType.Type.DISTANCE)
                .onEach { distProbe.mark(SystemClock.elapsedRealtime()); distArrivals.on(it) }
            val elapsed = karooSystem.streamDataFlow(DataType.Type.ELAPSED_TIME)
            // SPEED (m/s) is streamed to distinguish "stopped at a light" (frozen distance is
            // legitimate) from "GPS lost while moving" (frozen distance is wrong → blank to `---`).
            val speed = karooSystem.streamDataFlow(DataType.Type.SPEED).onEach { speedArrivals.on(it) }
            combine(distance, elapsed, speed) { d, e, sp -> Triple(d, e, sp) }
                .sample(REFRESH_MS) // rate-limit BEFORE conflate so we tick at most once per REFRESH_MS
                .conflate()
                // Drop the first combined emission of a FRESH tick subscription. karoo-ext replays the
                // last-known StreamState to a new subscriber, so on a new ride the DISTANCE stream can
                // briefly carry the PREVIOUS ride's odometer (e.g. 40 km) at elapsed≈0 before the ride
                // app zeros it — computing a gap against that flashes a wildly wrong value for one tick.
                // The next tick (~1 s later) carries fresh values. A Paused→Recording resume does NOT
                // re-drop (startTick early-returns while the tick is active). A host reconnect DOES
                // re-drop: onConnected cancels the tick so the replayed Recording rebuilds this flow —
                // costing one extra `---` tick, which is acceptable (a fresh binding can replay a stale
                // DISTANCE, so dropping that first frame is the right call there too).
                .drop(1)
                .onEach { (d, e, sp) ->
                    runCatching {
                    // "GPS lost" alert — BOTH modes (GpsHealth). FIRST in the tick: the DISTANCE/ELAPSED guards
                    // below return early when those streams go non-Streaming, which is exactly when a GPS loss
                    // may be happening. Hopped to Main so decision + dispatch serialize with pause/resume.
                    scope.launch { evaluateGpsLostAlert() }
                    // DISTANCE is in metres. Drop non-finite values (NaN/±Inf) so they never reach
                    // the gap engine.
                    val distM = (d as? StreamState.Streaming)?.dataPoint?.singleValue
                        ?.takeIf { it.isFinite() } ?: return@runCatching
                    // ELAPSED_TIME is delivered in milliseconds by karoo-ext, so convert to seconds.
                    // GapCalculator expects elapsed seconds. If field testing shows the SDK already
                    // delivers seconds, drop the divide-by-1000 in [elapsedMsToSeconds].
                    val elapsedRaw = (e as? StreamState.Streaming)?.dataPoint?.singleValue ?: return@runCatching
                    val elapsedS = elapsedMsToSeconds(elapsedRaw).takeIf { it.isFinite() } ?: return@runCatching
                    // SPEED in m/s — raw magnitude, NOT value-change freshness. A legitimately
                    // constant speed (a rider settled at a steady 0.0 after stopping >3 s at a light)
                    // never "changes", so value-change freshness would wrongly age it out and blank a
                    // valid gap. Magnitude classifies correctly: a frozen-HIGH speed (still moving, or
                    // GPS lost while moving) reads as moving → not trustworthy → blank; a LOW/zero
                    // speed reads as stopped → trustworthy → gap stays visible. Null (stream not yet
                    // emitted or non-finite) means we cannot prove a stop → not trustworthy.
                    val speedMs = (sp as? StreamState.Streaming)?.dataPoint?.singleValue
                        ?.takeIf { it.isFinite() }

                    // Cache the config snapshot once per tick: activeConfig.value is a volatile StateFlow
                    // read (memory barrier), and it is accessed 5+ times below — reading it once and
                    // reusing the snapshot eliminates the repeated barriers and guarantees the tick sees
                    // a consistent config even if the rider changes a setting mid-tick.
                    val cfg = activeConfig.value

                    // ① Ghost Pace machinery, hoisted to run EVERY tick regardless of mode so
                    // it is always ready as the fallback when no segment is active. coast tracks the
                    // whole-ride DISTANCE odometer (dead-reckoning during brief GPS gaps); the cached
                    // VP curve is rebuilt lazily when the target changes (below, in vpGap). Updated
                    // Cadence probes (diagnostics only). fixAge is THE quantity GPS_FIX_FRESH_MS is
                    // compared against; distRepeat counts ticks whose sampled DISTANCE equals the
                    // previous tick's — the phasing signature CoastingEstimator reads as a freeze.
                    // Emitted periodically as well as at ride end so a mid-ride power-off still
                    // leaves a usable sample behind.
                    probeRiderMoving = (speedMs ?: 0.0) >= StalenessLogic.MIN_MOVING_MS
                    lastFix?.let { fixAgeProbe.add(SystemClock.elapsedRealtime() - it.ms) }
                    // Paused ticks (autopause included) are skipped: DISTANCE is frozen by definition
                    // there, so a café stop inflated distRepeat to ~36% on the 2026-09-12 ride and hid
                    // the phase-slip rate this counter exists to measure.
                    if (!ridePaused) {
                        tickCount++
                        if (distM == lastTickDistM) distRepeatTicks++
                    }
                    lastTickDistM = distM
                    val cadNow = SystemClock.elapsedRealtime()
                    if (cadNow - lastCadenceLogMs >= CADENCE_LOG_MS) {
                        lastCadenceLogMs = cadNow
                        logCadence("mid-ride")
                    }

                    // BEFORE the per-profile gate so the odometer stays in sync even while the extension
                    // is inert — otherwise re-activating after a disabled stretch would see a distance
                    // jump and misread it as a GPS freeze.
                    coast.update(distM, speedMs, elapsedS)

                    // ── GPS-loss EPISODE diagnostic (diagnostics only, no behaviour) ──────────────
                    // Answers three questions no ride log can answer today: (a) on recovery, does the
                    // host's own DISTANCE jump forward to cover the blind metres (rawStep ≈ coasted) or
                    // resume where it froze (rawStep ≈ 0)? — which decides whether discarding the
                    // dead-reckoned surplus is right; (b) does the SPEED stream ever actually go null on
                    // this device (speedNullTicks); (c) how often/how long losses happen while a route is
                    // loaded (mode=route), where nothing alerts today. One line per episode.
                    // ponytail: an episode still OPEN when the ride ends is never logged (the counters are
                    // locals of the tick job, so stopTick cannot see them). That is the one case where a
                    // real dropout stays invisible; hoist them to fields if a ride ever ends mid-loss and
                    // the silence matters.
                    val cq = coast.quality
                    if (cq == CoastQuality.LIVE) {
                        if (lossPrevQuality != CoastQuality.LIVE) {
                            // Episode over. Same gate as the seed diag: build nothing unless the rider
                            // has the file log on (it is the only sink for a Timber.i in a release build).
                            if (FileLogTree.enabled) {
                                Timber.i(
                                    "KVP gps-loss episode: mode=%s ticks=%d durS=%.0f lossS=%.0f " +
                                        "rawAtFreeze=%.0fm rawAtRecovery=%.0fm rawStep=%.0fm coasted=%.0fm " +
                                        "speedNullTicks=%d worst=%s alertFired=%b",
                                    if (routeMode != null) "route" else "no-route",
                                    lossTicks,
                                    elapsedS - lossStartElapsedS,
                                    lossClockS,
                                    coast.rawAtFreezeM,
                                    distM,
                                    distM - coast.rawAtFreezeM,
                                    coast.coastedSurplusM,
                                    lossNullSpeedTicks,
                                    lossWorst,
                                    lossAlerted || gpsAlertFired,
                                )
                            }
                        }
                    } else {
                        if (lossPrevQuality == CoastQuality.LIVE) {
                            // Episode begins (one tick's worth of freeze already banked in lossClockS).
                            lossStartElapsedS = elapsedS
                            lossNullSpeedTicks = 0
                            lossTicks = 0
                            lossAlerted = false
                            lossWorst = cq
                        }
                        // Moving ticks only: an autopause inside an episode read as ticks=2472 durS=4.
                        if (!ridePaused) lossTicks++
                        if (cq > lossWorst) lossWorst = cq
                        if (speedMs == null) lossNullSpeedTicks++
                        // The GPS-lost alert (GpsHealth, top of this tick) keys on the trusted-fix age, not on
                        // this odometer episode: with a wheel sensor an alert can fire with no episode here.
                        if (gpsAlertFired) lossAlerted = true
                        lossClockS = coast.coastingSeconds // survives the reset on the recovery tick
                    }
                    lossPrevQuality = cq

                    // Per-profile + master gate: when inactive the extension is fully inert — clear the
                    // gap/segment fields (→ `---`), hide the ghost, skip recording, and emit nothing.
                    // The service stays subscribed, so flipping the master switch or the profile's enable
                    // (config flow) or changing profile (rideProfileJob) re-activates on the next tick.
                    val profileId = activeProfileId // one read: the decision and its log name the same profile
                    val eff: EffectiveProfile = resolveProfile(cfg, profileId)
                    val why = if (!cfg.masterEnabled) "master off" else if (!eff.active) "profile disabled" else "enabled"
                    // Keyed on the cause too, so master-on-but-profile-still-off or a profile switch re-logs.
                    val gateLog = "active=${eff.active} ($why) profile=$profileId"
                    if (gateLog != lastGateLog) {
                        lastGateLog = gateLog
                        Timber.i("KVP gate: $gateLog")
                    }
                    // Throttled persistence of the resume evidence, shared by the active ticks and the inert
                    // branch below (which must keep both fresh — see [inactiveTick]).
                    fun refreshVpOriginEvidence() {
                        val o = pendingVpOrigin ?: return
                        val nowMs = SystemClock.elapsedRealtime()
                        if (nowMs - lastVpOriginSaveMs >= CHECKPOINT_INTERVAL_MS) {
                            lastVpOriginSaveMs = nowMs
                            pendingVpOrigin = o.withEvidence(coast.effectiveDistanceM, elapsedS, System.currentTimeMillis())
                            scope.launch(Dispatchers.IO) { flushVpOrigin() }
                        }
                    }
                    // The snapshot is built HERE (tick thread) so the IO writer never reads the integrator's
                    // non-volatile scalars cross-thread; the actual write is off-thread + serialized.
                    fun persistRaceCheckpoint(integ: GhostIntegrator, rm: RouteMode, cmp: RaceComparator, lastRiderDist: Double) {
                        val pick = integPick ?: return
                        val nowCp = SystemClock.elapsedRealtime()
                        if (nowCp - lastCheckpointMs >= CHECKPOINT_INTERVAL_MS) {
                            lastCheckpointMs = nowCp
                            checkpointFile.pending = raceCheckpoint(
                                rideEpoch = recordingStartedEpoch,
                                leadS = integ.gapTimeS,
                                lastRiderDist = lastRiderDist,
                                pick = pick,
                                vpTimePerM = integVpTpm,
                                savedAtEpoch = System.currentTimeMillis(),
                                routeKey = routeKeyOf(rm.routeName, rm.path.totalM),
                                rideElapsedS = elapsedS,
                                comparator = cmp,
                                historyVerdictSeen = race.historyVerdictSeen,
                            )
                            scope.launch(Dispatchers.IO) { checkpointFile.flush() }
                        }
                    }
                    if (!eff.active) {
                        // Fixed pace via a disabled profile / master off: end the race here, since this branch returns
                        // before noRouteAction. endB2Race nulls the integrator, so nothing below snapshots it.
                        if (integrator != null && !eff.raceEnabled) endB2Race("fixed pace selected (inactive profile)")
                        val integ0 = integrator
                        val rm0 = routeMode
                        val cmp0 = integComparator
                        val todo = inactiveTick(gateInterstitial, integ0 != null, pendingVpOrigin != null, rm0 != null && cmp0 != null)
                        if (todo.snapshot) {
                            gateSnapshot = GapStateHolder.state.value.takeIf { integPublished && it.active }
                            gateInterstitial = true
                        }
                        if (todo.refreshVpEvidence) refreshVpOriginEvidence()
                        // Lead re-anchored at the CURRENT odometer and clock — what the gate re-anchor does on
                        // re-enable — so a restart after riding past the margin disabled still continues the ride.
                        if (todo.refreshCheckpoint && integ0 != null && rm0 != null && cmp0 != null) {
                            persistRaceCheckpoint(integ0, rm0, cmp0, coast.effectiveDistanceM)
                        }
                        GapStateHolder.clear()
                        SegmentInfoHolder.clear()
                        mapGhostState = null
                        return@runCatching
                    }

                    // History recording: feed the decimating recorder the latest fix while the ride
                    // is recording (only when autoRecord is on). Skipped until a finite GPS fix has
                    // arrived. The recorder decimates by distance, so a 1 Hz feed is fine.
                    if (cfg.autoRecord) {
                        // Feed EVERY tick, position or not. The recorder needs the distance to keep its
                        // dedup identity aligned with the same ride re-imported from its FIT; what it must
                        // not be handed is a stale coordinate, which the odometer would otherwise stretch
                        // into a run of identical points. See TrackRecorder's identity/geometry note.
                        val fix = lastFix?.takeIf { SystemClock.elapsedRealtime() - it.ms <= GPS_FIX_FRESH_MS }
                        recorder.onSample(fix?.lat, fix?.lng, distM, elapsedS)
                    }
                    // ① VP give-up, fed the whole-ride odometer coast: true once the loss is so long
                    // (>= GPS_GIVEUP_S) that the stateless VP number would be a wild extrapolation, so it
                    // blanks. The "GPS lost" ALERT is no longer here — it is mode-independent (GpsHealth,
                    // above). Route mode never blanks: a stale fix leaves its number on the neutral fill.
                    fun handleGpsLoss(coastingS: Double): Boolean = coastingS >= GPS_GIVEUP_S
                    // Dispatches a segment ENTRY/EXIT in-ride alert. Entry/exit differ only in strings; both
                    // use the blue "info" alert colours. There is NO time throttle — abutting double-pops are
                    // prevented structurally (publishSegment suppresses the EXIT when the next stretch is
                    // close), which never swallows a legitimate ENTRY to a far stretch.
                    fun fireSegAlert(entry: Boolean, label: String, atM: Double) {
                        karooSystem.dispatch(
                            InRideAlert(
                                id = "kghost-segment-${System.currentTimeMillis()}",
                                icon = R.drawable.ic_ghost,
                                title = applicationContext.getString(
                                    if (entry) R.string.segment_entry_title else R.string.segment_exit_title,
                                ),
                                detail = applicationContext.getString(
                                    if (entry) R.string.segment_entry_detail else R.string.segment_exit_detail,
                                ),
                                autoDismissMs = 8_000L,
                                backgroundColor = R.color.segment_alert_bg,
                                textColor = R.color.segment_alert_text,
                            ),
                        )
                        Timber.d("KVP segment ${if (entry) "entry" else "exit"} alert: $label @${"%.0f".format(atM)}m")
                    }
                    // Edge-triggered segment alerts + the per-tick SegmentInfoHolder publish, driven off the
                    // SAME active-segment decision so the alerts and the field's SEG/GP tag never disagree.
                    // ENTRY fires once when crossing INTO a recorded stretch (or a different one) — always, so
                    // a far stretch is never missed. EXIT fires once when leaving a stretch back to Ghost-Pace
                    // fill, UNLESS the next stretch begins within SEG_CLOSE_GAP_M (the stretches are
                    // effectively continuous → the upcoming ENTRY speaks instead, no exit+entry double-pop).
                    // [fireExit] is false on the GPS-loss / off-route / route-cleared paths: those are "lost
                    // the race position", not a genuine ride-off-the-end exit, so they clear silently and KEEP
                    // prevSegStartM (a brief map-match drop on the SAME stretch must not read as a re-entry).
                    fun publishSegment(seg: LiveSegment?, segments: List<LiveSegment> = emptyList(), fireExit: Boolean = true) {
                        if (seg == null) {
                            val leftStart = prevSegStartM
                            if (fireExit) {
                                if (leftStart != null && cfg.segmentExitAlert) {
                                    val left = segments.firstOrNull { it.routeStartM == leftStart }
                                    val nextStart = segments.asSequence()
                                        .map { it.routeStartM }
                                        .filter { it > (left?.routeEndM ?: leftStart) }
                                        .minOrNull()
                                    val nextIsClose = left != null && nextStart != null &&
                                        (nextStart - left.routeEndM) <= SEG_CLOSE_GAP_M
                                    if (nextIsClose) {
                                        Timber.d("KVP segment exit suppressed: next stretch within ${SEG_CLOSE_GAP_M.toInt()}m")
                                    } else {
                                        fireSegAlert(entry = false, label = "stretch", atM = leftStart)
                                    }
                                }
                                prevSegStartM = null
                            }
                            SegmentInfoHolder.clear()
                            return
                        }
                        if (cfg.segmentEntryAlert && seg.routeStartM != prevSegStartM) {
                            fireSegAlert(entry = true, label = seg.ghostLabel, atM = seg.routeStartM)
                        }
                        prevSegStartM = seg.routeStartM
                        SegmentInfoHolder.set(seg.toInfo())
                    }
                    // Route mode "hold ---": no trustworthy position to race yet (no fix, off route,
                    // rejoining, implausible remaining, given up, or race-not-started). Clears the gap +
                    // hides the ghost + clears the SEG tag without firing an exit alert. Each caller does
                    // its own (throttled) diag log then `holdGap(); return@runCatching`.
                    fun holdGap() {
                        publishSegment(null, fireExit = false)
                        mapGhostState = null
                        GapStateHolder.clear()
                    }
                    // Back from a gate-inactive stretch (engine.gateResume), shared by the route and post-route
                    // ticks. WAIT: a pending interval still straddles the gate → republish the last published
                    // number and skip the race this tick. REANCHOR: the integrator got no ticks, so its next dd
                    // would charge the whole stretch at one endpoint pace — rebase instead (lead kept in seconds
                    // AND metres: the race is translated across the stretch, nothing earned or lost).
                    fun republishGateSnapshot() {
                        race.prevTickElapsedS = elapsedS
                        gateSnapshot?.let { GapStateHolder.update(it) } ?: GapStateHolder.clear()
                        // The snapshot's SEG tag too (the inert branch cleared it), as the PUBLISH path sets it.
                        if (gateSnapshot != null && integComparator == RaceComparator.HISTORY) SegmentInfoHolder.set(B2_ON_HISTORY)
                    }
                    fun reanchorAfterGate(riderDist: Double, moveStart: Double) {
                        integrator?.rebase(riderDist, elapsedS - moveStart)
                        // Redundant today (prevTickElapsedS = elapsedS skips this tick's freeze check and the
                        // race step re-sets it) — kept so the baseline never reads the pre-disable odometer.
                        race.lastRiderDist = riderDist
                        race.prevTickElapsedS = elapsedS // this tick must not freeze the race clock either
                        // No race.initialised reset: rebase leaves no re-anchor pending, and REANCHOR implies
                        // !pendingHold (gateResume), so the onTick guard passes anyway (rig + `pure decision`).
                        // Redundant too (publication can't HOLD with !pendingHold); kept as a belt.
                        integPublished = false
                        gateInterstitial = false
                        gateSnapshot = null
                    }
                    // The B2 race's publication, route and post-route alike. A HISTORY race that has not consumed a
                    // single history metre shows "---", not a 0 that only means "nothing to compare" — ahead of the
                    // hold, else the previous mode's stale number survives a VP → route switch. Otherwise freeze the
                    // WHOLE published number while a hold is unresolved, once this race has published (so a
                    // restored lead still shows on the first tick).
                    fun publishRaceGap(cmp: RaceComparator, gap: GapState) {
                        when (routeGapPublication(cmp, race.historyVerdictSeen, coast.pendingHold, integPublished)) {
                            RouteGapPublication.INACTIVE -> GapStateHolder.clear()
                            RouteGapPublication.HOLD -> Unit
                            RouteGapPublication.PUBLISH -> {
                                GapStateHolder.update(gap)
                                integPublished = true
                            }
                        }
                    }
                    // Computes the ① VP gap (ridden distance vs race-elapsed at the fixed target pace).
                    // [raceElapsedS] is elapsed since FIRST MOVEMENT, not ride-start, so the ghost-pace
                    // race begins when the rider actually rolls (fair start) — the caller only reaches
                    // here once firstMove is set. The VP target is ALWAYS present (defaults to 20 km/h —
                    // it can't be deactivated, it's the fallback), so this always returns a gap. The gap
                    // is shown even while dead-reckoning; only a prolonged loss (LONG_LOSS) marks it as an
                    // estimate (fresh = false) — it never blanks for GPS loss.
                    fun vpGap(raceElapsedS: Double): GapState {
                        val target = eff.targetSpeedMs
                        if (cachedTargetMs != target || cachedCurve == null) {
                            cachedCurve = GhostPaceSource(target).curve()
                            cachedTargetMs = target
                        }
                        return vpRaceGap(
                            coast.effectiveDistanceM, vpStartDistM, raceElapsedS, cachedCurve!!,
                            fresh = coast.quality != CoastQuality.LONG_LOSS,
                        )
                    }
                    // Periodic diagnostic for ① VP (Ghost-Pace) mode — the branch that used to log nothing,
                    // so "the ghost wasn't there" was undiagnosable. [reason] says WHY we're in VP (no route
                    // vs a route with no buildable ghost curve). Same throttle as the route snapshot
                    // (~2.5 s). [gap] is null when the field is blanked (sustained GPS loss).
                    fun logVp(reason: String, gap: GapState?) {
                        val nowMs = SystemClock.elapsedRealtime()
                        if (nowMs - lastDiagLogMs >= diagLogMs) {
                            lastDiagLogMs = nowMs
                            Timber.d(
                                "KVP tick VP ($reason): dist=${"%.0f".format(coast.effectiveDistanceM)} " +
                                    "elapsed=${"%.0f".format(elapsedS)} coast=${coast.quality} " +
                                    "coastS=${"%.0f".format(coast.coastingSeconds)} " +
                                    "gap=${gap?.let { "T=${"%.0f".format(it.gapTimeS)}s D=${"%.0f".format(it.gapDistanceM)}m ${if (it.ahead) "AHEAD" else "BEHIND"}" } ?: "---"} " +
                                    "speed=${speedMs?.let { "%.1f".format(it) } ?: "null"}",
                            )
                        }
                    }

                    // Record WHEN the rider first started moving this ride (speed over the moving
                    // threshold) BEFORE picking a mode, so BOTH the route ghost and the ① Ghost-Pace gap
                    // anchor their clock to the real race start — captured even before the first GPS fix
                    // so a blind-but-moving start (a paired speed sensor with no GPS yet) is timed from
                    // its real beginning. Until the rider moves, both modes hold --- (a stationary wait
                    // for a lock is never a deficit). A route change re-nulls this below to re-anchor.
                    if (race.moveStartS == null && speedMs != null && speedMs > StalenessLogic.MIN_MOVING_MS) {
                        race.moveStartS = elapsedS
                    }
                    // The VP race clock is set ONCE per ride and never re-nulled (see its declaration).
                    // Never stamped from an incoherent sample (odometer impossible for the clock: a replayed
                    // previous-ride DISTANCE at elapsed≈0, or a resumed ELAPSED_TIME not caught up yet) — that
                    // would reject a valid saved origin or race from a phantom 40 km start. Keep waiting.
                    if (vpFirstMoveElapsedS == null && speedMs != null && speedMs > StalenessLogic.MIN_MOVING_MS &&
                        vpOriginCoherent(coast.effectiveDistanceM, elapsedS)
                    ) {
                        // A fresh process mid-ride (ride-app restart, power-off) lands here with the whole-ride
                        // odometer: ADOPT the persisted origin iff recent + same ride (the ghost checkpoint's
                        // rule), else start fresh here. Tiny file read, once per ride (as checkpointFile.load()) —
                        // a DEFER (odometer carries on, ELAPSED_TIME still stale) keeps the read and waits, bounded.
                        val distNow = coast.effectiveDistanceM
                        val nowMono = SystemClock.elapsedRealtime()
                        val deferSince = vpOriginDeferSinceMs
                        val saved = if (deferSince != null) vpOriginDeferSaved else loadVpOrigin()
                        val decision = vpOriginDecision(
                            saved, recordingStartedEpoch, elapsedS, distNow, System.currentTimeMillis(), CHECKPOINT_MAX_AGE_MS,
                            deferredMs = if (deferSince == null) 0L else nowMono - deferSince,
                        )
                        if (decision == VpOriginDecision.DEFER) {
                            if (deferSince == null) {
                                vpOriginDeferSinceMs = nowMono
                                vpOriginDeferSaved = saved
                                Timber.i(
                                    "KVP VP origin DEFERRED: odometer continues (${"%.0f".format(distNow)}m) but " +
                                        "elapsedNow=${"%.0f".format(elapsedS)}s < cpElapsed=${"%.0f".format(saved!!.rideElapsedS)}s",
                                )
                            }
                        } else {
                            vpOriginDeferSinceMs = null
                            vpOriginDeferSaved = null
                            val origin = startVpOrigin(
                                saved, recordingStartedEpoch, elapsedS, distNow, System.currentTimeMillis(), CHECKPOINT_MAX_AGE_MS,
                            )
                            vpFirstMoveElapsedS = origin.originElapsedS
                            vpStartDistM = origin.startDistM
                            if (saved != null) {
                                val recent = saved.isRecent(System.currentTimeMillis(), CHECKPOINT_MAX_AGE_MS)
                                val continuous = saved.continues(recordingStartedEpoch, distNow, elapsedS)
                                Timber.i(
                                    "KVP VP origin ${if (recent && continuous) "ADOPTED" else "REJECTED"}: " +
                                        "recent=$recent continuous=$continuous epochMatch=${saved.rideEpoch == recordingStartedEpoch} " +
                                        "origin=${"%.0f".format(saved.originElapsedS)}s/${"%.0f".format(saved.startDistM)}m " +
                                        "(ΔdistM=${"%.0f".format(distNow - saved.lastDist)} " +
                                        "cpElapsed=${"%.0f".format(saved.rideElapsedS)}s elapsedNow=${"%.0f".format(elapsedS)}s)",
                                )
                            }
                            pendingVpOrigin = origin
                            lastVpOriginSaveMs = SystemClock.elapsedRealtime()
                            scope.launch(Dispatchers.IO) { flushVpOrigin() }
                            gpsHealth.onRaceStart(SystemClock.elapsedRealtime())
                        }
                    }
                    // Refresh the VP origin's continuity evidence in BOTH modes (a route-mode ride must still
                    // resume its VP race after a restart). Origin fields stay fixed.
                    refreshVpOriginEvidence()

                    // --- mode select: ② route mode vs ① Ghost Pace ---------------------
                    // Read the route-mode snapshot ONCE per tick so path + segments stay consistent
                    // even if the matcher publishes a new RouteMode mid-tick.
                    val rm = routeMode
                    if (rm != null) {
                        // ==================== B2 path-following ghost ====================
                        // The gap NUMBER comes from GhostIntegrator: it accrues the rider's HISTORICAL pace
                        // (PacePatch, neutral-fill on novel ground) over the metres ACTUALLY ridden, so reroutes /
                        // shortcuts / loops are irrelevant BY CONSTRUCTION — no route-distance projection feeds
                        // the number, so it can never teleport. The map MARKER is placed in the ROUTE frame
                        // from that gap + the historical-pace curve (rg): it trails you when you are AHEAD and
                        // runs AHEAD of you to chase when you are BEHIND. The route only positions the ICON —
                        // a bad projection tick jitters the marker, never the number.
                        //
                        // Route-change handling: a NEW polyline re-bootstraps only the route-SPECIFIC marker/finish
                        // state (the integrator + race clock are KEPT, so the accrued lead CARRIES — see the block
                        // below); a same-route re-match from a mid-ride settings change (FULL_REMATCH) clears route mode, and the
                        // generation gate resets the route-local marker/finish state when the re-matched mode arrives
                        // (a pick-only REPICK keeps it; the integrator carries the lead either way).
                        // A route tick: the race's GradePace follows this route's model (null included), and a later
                        // route end re-enters post-route (invalidating the checkpoint again).
                        raceGradePace = rm.gradePace
                        postRouteEntered = false
                        postRouteSegCleared = false
                        if (routeGen.needsReset(rm.clearGen)) {
                            // First route since a clear (even the IDENTICAL polyline: crossedFinish/lap2Started
                            // would otherwise hide the reloaded marker). Integrator, race and clock are kept.
                            projectorRoute = null
                            projectorPolyline = null
                            lastGoodRouteDistM = null
                            distMAtLastGoodM = null
                            relockGate.reset()
                            routeSkipsM = emptyList()
                            emptyWindowTicks = 0
                            prevSegStartM = null
                            crossedFinish = false
                            lap2Started = false
                            lastReliableGhostRouteDist = null
                        }
                        if (projectorRoute !== rm.path) {
                            val sameRoute = projectorPolyline == rm.polyline
                            projectorRoute = rm.path
                            projectorPolyline = rm.polyline
                            if (!sameRoute) {
                                // CARRY the advantage/deficit across a reroute: the path-following ghost is
                                // ROUTE-AGNOSTIC — it accrues historical time per ridden metre on the ACTUAL path —
                                // so a new polyline does NOT restart the race. KEEP the integrator, its accrued lead,
                                // and the race clock (race.moveStartS); only the route-SPECIFIC marker anchor +
                                // finish state re-bootstrap on the new line (the pace lookup/neutral-fill and the route-
                                // ghost curve follow rm.pacePatch / rm.ghostFor(latched comparator) automatically from the next tick).
                                // On the FIRST load these are all already null/fresh, so this is a normal cold start.
                                lastGoodRouteDistM = null // the held rider route position that anchors the marker
                                distMAtLastGoodM = null
                                relockGate.reset()
                                routeSkipsM = emptyList()
                                emptyWindowTicks = 0
                                prevSegStartM = null
                                crossedFinish = false // a new route hasn't been completed yet
                                lap2Started = false
                                lastReliableGhostRouteDist = null
                                // Checkpoint: restore is gated on routeKey (name+length), so a DIFFERENT route can't
                                // restore a foreign lead; the carried integrator's next write stamps the new routeKey
                                // + the carried lead, so a power-off on the new route resumes correctly.
                            }
                        }
                        val patch = rm.pacePatch
                        // Fair start: hold --- until the rider first rolls (a stationary wait for a lock is
                        // never a growing deficit). race.moveStartS is stamped above every tick.
                        val moveStart0 = race.moveStartS
                        if (moveStart0 == null) {
                            holdGap()
                            val nowMs = SystemClock.elapsedRealtime()
                            if (nowMs - lastDiagLogMs >= diagLogMs) {
                                lastDiagLogMs = nowMs
                                Timber.d("KVP tick route(B2): waiting for first movement (race not started)")
                            }
                            return@runCatching
                        }
                        val riderDist = coast.effectiveDistanceM
                        // Back from a gate-inactive stretch: re-anchor (see reanchorAfterGate), but only once no
                        // pending interval straddles the gate.
                        when (gateResume(gateInterstitial, coast.pendingHold)) {
                            GateResume.WAIT_REPUBLISH -> {
                                republishGateSnapshot()
                                return@runCatching
                            }
                            GateResume.REANCHOR -> reanchorAfterGate(riderDist, moveStart0)
                            GateResume.NORMAL -> Unit
                        }
                        // Build the integrator ONCE, at first movement — snapshot the pick (integVpTpm is also
                        // captured here but is vestigial, see the comment on its declaration above). A route
                        // change re-nulls it above → fresh race.
                        var integ = integrator
                        if (integ == null) {
                            val vpTpm = (1.0 / eff.targetSpeedMs.coerceAtLeast(0.1)).coerceIn(0.05, 20.0)
                            integ = GhostIntegrator(eff.ghostPick, vpTimePerM = vpTpm, decimateM = 20.0)
                            integrator = integ
                            race.resetForNewRace() // re-anchor + re-latch (historyVerdictSeen); clock + odometer kept
                            integPick = eff.ghostPick
                            integVpTpm = vpTpm
                            // A fresh race races the route's comparator; a resumed one (below) its checkpoint's.
                            integComparator = rm.comparator
                            integPublished = false
                            lastCheckpointMs = 0L
                            // Resume an interrupted ride WITH the accrued lead: restore the persisted checkpoint
                            // iff same pick, RECENT enough, AND the same ride ([GhostCheckpoint.continuesRide]:
                            // the SAME recordingStartedEpoch, or — a power-off / ride-app restart mints a fresh
                            // epoch — odometer AND ride clock both carrying on from the checkpoint).
                            // restore() takes the LEAD, re-anchored on the next tick (no whole-ride inflation).
                            val cp = checkpointFile.load()
                            val riderDistNow = coast.effectiveDistanceM
                            val curKey = routeKeyOf(rm.routeName, rm.path.totalM)
                            // routeKey match is REQUIRED: it deterministically blocks restoring a previous route's
                            // lead onto a new one (rideEpoch is unchanged across a route change), with no dependence
                            // on delete ordering; the stable name+length key also survives a host polyline re-encode.
                            if (cp != null) {
                                val recent = savedRecently(cp.savedAtEpoch, System.currentTimeMillis(), CHECKPOINT_MAX_AGE_MS)
                                val keyMatch = cp.routeKey == curKey
                                // vpTimePerM is deliberately NOT part of this gate: since the neutral-fill change
                                // it no longer influences the accrued gap, so gating resume on it only cost riders
                                // their lead whenever they changed the Ghost-Pace target mid-ride-lifecycle.
                                val paramMatch = cp.pick == eff.ghostPick
                                val continuous = cp.continuesRide(recordingStartedEpoch, riderDistNow, elapsedS)
                                // The lead resumes WITH the comparator that earned it (the race's latch survives a
                                // restart as it survives a reroute) — never re-judged against this route's
                                // classification. A legacy checkpoint (no comparator) can't prove which → rejected.
                                val resumed = cp.resumeComparator(recent && keyMatch && paramMatch && continuous)
                                if (resumed != null) {
                                    integComparator = resumed
                                    integ.restore(cp.leadS, cp.lastRiderDist)
                                    race.lastRiderDist = cp.lastRiderDist
                                    // Honoured even at lead 0: a history race that had already compared keeps
                                    // showing its number instead of dropping back to "---".
                                    race.historyVerdictSeen = cp.historyVerdictSeen
                                    Timber.i(
                                        "KVP B2 checkpoint RESTORED: lead=${"%.0f".format(cp.leadS)}s " +
                                            "lastRiderDist=${"%.0f".format(cp.lastRiderDist)}m " +
                                            "riderNow=${"%.0f".format(riderDistNow)}m " +
                                            "epochMatch=${cp.rideEpoch == recordingStartedEpoch} cmp=$resumed" +
                                            (if (resumed != rm.comparator) " (route classified ${rm.comparator}: race keeps its own)" else "") +
                                            " — lead resumed",
                                    )
                                } else {
                                    // Rejected — log WHY so a silently-dead resume in the field is diagnosable.
                                    Timber.i(
                                        "KVP B2 checkpoint REJECTED: recent=$recent keyMatch=$keyMatch " +
                                            "paramMatch=$paramMatch continuous=$continuous " +
                                            "cp=${cp.comparator} route=${rm.comparator} " +
                                            "(cpKey=${cp.routeKey} curKey=$curKey ΔdistM=${"%.0f".format(riderDistNow - cp.lastRiderDist)} " +
                                            "cpElapsed=${"%.0f".format(cp.rideElapsedS)}s elapsedNow=${"%.0f".format(elapsedS)}s)",
                                    )
                                }
                            }
                        }
                        // Rider odometer + the trusted GPS fix (lat/lng/heading). A null/stale fix → NaN, and
                        // the integrator neutral-fills (no history lookup) while the marker holds its last route pos.
                        val fix = lastFix
                        val gLat = fix?.lat ?: Double.NaN
                        val gLng = fix?.lng ?: Double.NaN
                        val gHdg = fix?.headingDeg ?: Double.NaN
                        // This tick's pace at THIS fix — computed ONCE and handed to the integrator (its paceAt is
                        // called with the same lat/lng/heading, so the neighbourhood scan need not run twice per
                        // second). Null → neutral fill. PacePatch.pace already returns null for a non-finite heading.
                        // FRESHNESS GATE: only a RECENT fix may decide the pace, for EVERY tier below.
                        // `lastFix` is overwritten on a trusted fix but never nulled on staleness, so a dropout
                        // otherwise looks up the history of the position where the fix FROZE and applies it to
                        // every dead-reckoned metre CoastingEstimator invents elsewhere (a 60 s loss on a climb
                        // minted ~+190 s of lead, tagged SEG). The route projection 40 lines down already
                        // refuses a stale fix on the same GPS_FIX_FRESH_MS gate; the number must too — stale ⇒
                        // null ⇒ neutral fill, so dead-reckoned metres get no verdict rather than a fabricated
                        // one. This is why tier 2 below is ALSO gated on fixFresh, not gradeFresh alone:
                        // ELEVATION_GRADE is barometric/odometer-derived, so it keeps streaming right through a
                        // GPS dropout — a stale gradeFresh check on its own would happily supply tier 2's
                        // verdict on the very metres CoastingEstimator invented during the loss.
                        // COAST GATE (same invariant, second layer): the fix can be perfectly FRESH while the
                        // odometer is dead-reckoned — a rider parked in the open, or the first seconds of a
                        // dropout before GPS_FIX_FRESH_MS expires. Those metres were invented, not ridden, so
                        // they must get a neutral fill too. Without this, coast OVERSHOOT is a one-signed
                        // ratchet: the odometer's snap BACK when the fix returns hits GhostIntegrator's dd<0
                        // branch, which keeps ghostTime by design, so the lead bought with phantom metres is
                        // never refunded (measured ~+7.0 s over a dropout, and explicitly NOT linear in
                        // the number of dropouts — the earlier "~+38 s per dropout, linear" figure came
                        // from an experiment that never froze the DISTANCE stream, so what it measured
                        // was a legitimate gain, not phantom metres).
                        // Both conjuncts live in engine.verdictAllowed so the test rigs cannot drift from
                        // this line — see its KDoc for the false green that motivated extracting it.
                        val fixAgeOk = fix != null && SystemClock.elapsedRealtime() - fix.ms <= GPS_FIX_FRESH_MS
                        // The race's LATCHED comparator (set with the integrator, reset only with it) — never the
                        // current route's, so a reroute onto a differently classified route can't mix comparators.
                        val raceCmp = checkNotNull(integComparator) { "integrator without a latched comparator" }
                        // The marker / behind-distance curve follows the SAME latch (never rm.comparator).
                        val rg = rm.ghostFor(raceCmp)
                        // HISTORY: tier 1 = this exact road, ridden before (PacePatch); tier 2 = my historical pace
                        // at THIS gradient on a road I have never ridden (GradePace); else the integrator's neutral
                        // fill, which contributes 0. TARGET: the Ghost-Pace target on every metre, never consulting
                        // history. Every source needs fixFresh (the GPS fix itself, not just the gradient sample,
                        // must be recent — a dead-reckoned metre charged at ANY pace is a one-way lead ratchet, since
                        // the integrator's backward step keeps ghostTime); tier 2 additionally needs a FRESH
                        // gradient — a stale gradient describes a hill the rider left minutes ago.
                        val gradeFresh = SystemClock.elapsedRealtime() - lastGradeMs <= GPS_FIX_FRESH_MS
                        // MOVING-TIME race clock (option B): while the rider isn't advancing on the ground
                        // (stopped at the finish or a light), HOLD raceElapsed by advancing the origin, so the
                        // gap FREEZES at the result instead of drifting BEHIND, and resumes cleanly on moving.
                        // Keyed on the odometer delta — the SAME signal the integrator accrues on (ghostTime only
                        // grows when dd>0) — EXCEPT on a settlement (see below), where that symmetry is
                        // deliberately broken. Auto-pause already freezes ELAPSED_TIME, so this only bites a
                        // stop-while-Recording (incl. the sim sitting at the line). NOT applied before a prior
                        // tick exists.
                        // A PENDING SAMPLE is not a stop: the odometer is flat only because the
                        // distance stream has not delivered its next value. Freezing the race clock
                        // there would DELETE the rider's second from the race — roughly +1 s per
                        // event, ~470 events per ride, a lead minted out of missing time rather than
                        // phantom metres. Keyed on pendingSample, NOT pendingHold: a real stop inside
                        // a pending interval must still freeze the clock.
                        // The freeze policy lives in one place — [engine.raceClockFreezes] — and the whole step (freeze,
                        // freshness-gated pace choice, guarded onTick + verdict latch) in [engine.advanceRace], shared
                        // with the test rigs so they cannot silently diverge. Its pendingHold guard keeps the very first
                        // call through regardless of coast's state (race.initialised): restore() only stores
                        // pendingResumeLead, and the actual re-anchor over a restored lead happens INSIDE that call, so
                        // it must never be skipped or a checkpoint resume publishes (and re-persists) a default ZERO gap.
                        val result = advanceRace(
                            st = race, integ = integ, comparator = raceCmp, coast = coast,
                            riderDist = riderDist, elapsedS = elapsedS, speedMs = speedMs,
                            lat = gLat, lng = gLng, hdg = gHdg,
                            fixAgeOk = fixAgeOk, gradeFresh = gradeFresh, targetSpeedMs = eff.targetSpeedMs,
                            historyPace = { patch?.pace(gLat, gLng, gHdg, eff.ghostPick) },
                            gradePace = { lastGradePct?.let { rm.gradePace?.pace(it, eff.ghostPick) } },
                        )
                        // Persist the scalar race state ~every CHECKPOINT_INTERVAL_MS so a mid-ride power-off /
                        // crash resumes with the LEAD (integ.gapTimeS), not the raw ghostTime. The snapshot is
                        // built HERE (on the tick) so the IO writer never reads the integrator's non-volatile scalars
                        // cross-thread; the actual write is off-Main + serialized.
                        // A pick-only repick preserves the integrator; keep checkpoint metadata
                        // aligned with the live settings so restart can restore the preserved lead.
                        integPick = eff.ghostPick
                        persistRaceCheckpoint(integ, rm, raceCmp, race.lastRiderDist)
                        // Rider ROUTE position R — anchors the map marker AND triggers the finish freeze; the
                        // NUMBER never touches it (stays teleport-proof). PRIMARY per-tick projection is a small
                        // odometer-propagated WINDOW (route-distance space, so a loop's two passes sit far apart →
                        // can't be confused). BOOTSTRAP (global) and RECOVERY (a rejoin beyond the window) are
                        // HEADING-gated instead: heading disambiguates a loop's passes WITHOUT an odometer ceiling
                        // — a shortcut legitimately advances route position beyond metres ridden, so the marker
                        // must follow to the real rejoin (an odometer ceiling wrongly FROZE it behind forever).
                        // Held when off the line. Updates land in lastGoodRouteDistM (R) + distMAtLastGoodM.
                        val routeLenM = rm.path.totalM
                        run {
                            val fixR = lastFix
                            if (fixR != null && gLat.isFinite() && gLng.isFinite() &&
                                SystemClock.elapsedRealtime() - fixR.ms <= GPS_FIX_FRESH_MS
                            ) {
                                val base = lastGoodRouteDistM
                                val baseOdo = distMAtLastGoodM
                                // Riding the route's own road backwards, a neighbouring leg (hairpin) points his way: a
                                // match there is never believed at once and must advance further (RelockGate).
                                fun onNeighbourLeg(match: Projection) =
                                    rm.path.hasCloserRoad(LatLng(gLat, gLng), match.perpDistM, RELOCK_PERP_MARGIN_M)
                                val onLine = if (base != null && baseOdo != null) {
                                    // Primary: small odometer-propagated window — loop-safe by route-distance span.
                                    // Perp-gated (nearestProjectionInWindowOrNull returns the nearest IN-window point
                                    // at ANY perp, so without a perp gate it never nulls for an interior base — the
                                    // rider on a shortcut would drag R along the skipped arc and recovery could never
                                    // fire). Perp > MAX ⇒ off the line ⇒ null ⇒ hold ⇒ recovery re-acquires at the
                                    // rejoin. HEADING-gated too when a heading is available, so a hairpin/switchback's
                                    // OPPOSITE leg inside the window can't win on perp alone (the last min-perp
                                    // wrong-leg hole); falls back to perp-only when heading is NaN (stopped/pre-lock,
                                    // where the rider isn't traversing a hairpin anyway).
                                    val fwd = (distM - baseOdo).coerceIn(0.0, ROUTE_PROJ_FWD_MAX_M) + ROUTE_PROJ_FWD_M
                                    if (gHdg.isFinite()) {
                                        rm.path.nearestProjectionByHeadingInWindowOrNull(
                                            LatLng(gLat, gLng), gHdg, base, ROUTE_PROJ_BACK_M, fwd, ROUTE_PROJ_MAX_PERP_M, ROUTE_HEADING_TOL_DEG,
                                        )?.takeIf { it.distanceAlongM.isFinite() && it.distanceAlongM <= routeLenM }
                                    } else {
                                        rm.path.nearestProjectionInWindowOrNull(LatLng(gLat, gLng), base, ROUTE_PROJ_BACK_M, fwd)
                                            // On a long straight the foot point can lie far outside the window.
                                            ?.takeIf {
                                                it.perpDistM <= ROUTE_PROJ_MAX_PERP_M && it.distanceAlongM <= routeLenM &&
                                                    it.distanceAlongM in base - ROUTE_PROJ_BACK_M..base + fwd
                                            }
                                    }
                                } else if (base == null && gHdg.isFinite()) {
                                    // Bootstrap: HEADING-gated global so a closed loop (start point == finish point)
                                    // can't coin-flip R onto the end.
                                    rm.path.nearestProjectionByHeadingInWindowOrNull(
                                        LatLng(gLat, gLng), gHdg, 0.0, 0.0, routeLenM, ROUTE_PROJ_MAX_PERP_M, ROUTE_HEADING_TOL_DEG,
                                    )
                                } else if (base == null) {
                                    // Bootstrap with no heading yet (GPS pre-lock): perp-gated global. Accepts the rare
                                    // loop start==end coin-flip (heading refines it next tick) — better than hiding the
                                    // marker for the first seconds of every ride.
                                    rm.path.nearestProjection(LatLng(gLat, gLng))
                                        .takeIf { it.perpDistM <= ROUTE_PROJ_MAX_PERP_M }
                                } else {
                                    null
                                }
                                if (onLine != null) {
                                    emptyWindowTicks = 0
                                    val r = onLine.distanceAlongM
                                    lastGoodRouteDistM = r
                                    distMAtLastGoodM = distM
                                    val neighbour = (base == null || relockGate.pending) && onNeighbourLeg(onLine)
                                    relockGate.onLine(r, distM, SystemClock.elapsedRealtime(), routeLenM, neighbour)?.let { fromR ->
                                        routeSkipsM = RouteSkips.prune(routeSkipsM, r, fromR)
                                        // On a short loop the lap-2 re-lock is only believed past the half checked below.
                                        if (crossedFinish && fromR < routeLenM * 0.5) lap2Started = true
                                        Timber.i("KVP relock confirmed: R=${"%.0f".format(r)} after ${"%.0f".format(r - fromR)}m skips=${routeSkipsM.size}")
                                    }
                                } else if (base != null && gHdg.isFinite()) {
                                    // Recovery: after RECOVER_EMPTY_TICKS moving ticks off the window (a shortcut that
                                    // rejoined far ahead), a GLOBAL perp+heading re-acquire that adopts a new R ONLY when
                                    // it is UNAMBIGUOUS (a single candidate cluster). If ambiguous (two far-apart passes
                                    // of a self-overlap) or nothing qualifies (still off-route), it returns null → R is
                                    // HELD and the icon HIDES (below) rather than latching a guess — so no wrong rail is
                                    // ever retained. Only scans while MOVING (a parked-off-route rider triggers no O(n)
                                    // sweep); retries every moving tick, counter reset only on a successful re-lock.
                                    val moving = speedMs != null && speedMs > StalenessLogic.MIN_MOVING_MS
                                    if (moving && emptyWindowTicks < RECOVER_EMPTY_TICKS) emptyWindowTicks++
                                    if (moving && emptyWindowTicks >= RECOVER_EMPTY_TICKS) {
                                        rm.path.nearestProjectionByHeadingUnambiguousOrNull(
                                            LatLng(gLat, gLng), gHdg, ROUTE_PROJ_MAX_PERP_M, ROUTE_HEADING_TOL_DEG,
                                            ROUTE_AMBIGUITY_GAP_M, ROUTE_AMBIGUITY_SPAN_M,
                                        )?.let {
                                            val newR = it.distanceAlongM
                                            val nowMs = SystemClock.elapsedRealtime()
                                            val from = relockGate.confirmed
                                            val skip = from?.let { c ->
                                                val endsApartM = Polyline.haversineM(
                                                    rm.path.sampleAt(c.r).location, rm.path.sampleAt(newR).location,
                                                )
                                                RouteSkips.skipOf(c.r, newR, distM - c.odoM, endsApartM, (nowMs - c.monoMs) / 1000.0)
                                            }
                                            val verdict = relockGate.onRelock(
                                                newR, distM, nowMs, routeLenM, isSkip = skip != null, neighbourLeg = onNeighbourLeg(it),
                                            ) ?: return@let
                                            Timber.i("KVP relock: R ${"%.0f".format(from?.r ?: base)}→${"%.0f".format(newR)} $verdict")
                                            if (skip != null) {
                                                routeSkipsM = RouteSkips.add(routeSkipsM, skip)
                                                Timber.i(
                                                    "KVP route skip: R ${"%.0f".format(skip.first)}→${"%.0f".format(skip.second)} " +
                                                        "after ${"%.0f".format(distM - (from?.odoM ?: distM))}m ridden (marker crosses it, number unaffected)",
                                                )
                                            }
                                            lastGoodRouteDistM = newR
                                            distMAtLastGoodM = distM
                                            emptyWindowTicks = 0
                                        }
                                    }
                                }
                            }
                        }
                        // A re-lock not believed yet = still off-route: R stays where the rider left the line.
                        val riderR = relockGate.confirmed?.r
                        if (riderR != null && routeSkipsM.isNotEmpty()) routeSkipsM = RouteSkips.prune(routeSkipsM, riderR)
                        // R is RELIABLE when the primary window is locked or within the brief off-window grace
                        // (emptyWindowTicks < threshold). Once off-window past the threshold with no unambiguous
                        // recovery, R is a stale hold → the marker HIDES and the finish-freeze won't trip (the
                        // teleport-proof number carries). A GPS loss on-route holds emptyWindowTicks (the R block
                        // is skipped on a stale fix), so a dropout keeps the marker, only a real off-route hides it.
                        val markerReliable = emptyWindowTicks < RECOVER_EMPTY_TICKS && !relockGate.pending
                        // Ghost's ROUTE position (drives the marker AND the behind-distance): the route distance
                        // whose historical time is `rg.timeAt(R) − gapTimeS` — AHEAD ⇒ it trails you on the route,
                        // BEHIND ⇒ it runs AHEAD to chase. rg saturates at routeLen (pin-at-finish).
                        val ghostRouteDist = if (rg != null && riderR != null) {
                            val skipsT = routeSkipsM.map { rg.timeAt(it.first) to rg.timeAt(it.second) }
                            rg.distanceAt(RouteSkips.ghostRouteTime(rg.timeAt(riderR), integ.gapTimeS, skipsT).coerceAtLeast(0.0))
                        } else {
                            null
                        }
                        // The live gap from the integrator. GapState's sign convention is mathematical (ahead ⇒
                        // gapTimeS<0, gapDistanceM>0); the integrator is the opposite (ahead ⇒ gapTimeS>0).
                        val fresh = coast.quality != CoastQuality.LONG_LOSS
                        // (E) Distance gap while BEHIND: the integrator clamps gapDistM to 0 when the rider is
                        // behind (the ghost is on un-ridden ground — no breadcrumb to measure), so take the
                        // distance-behind from the ROUTE frame (how far the chase-ghost is ahead of you on the
                        // route) → the field shows a real "X behind" that MATCHES the map marker instead of "0".
                        // AHEAD keeps the integrator's teleport-proof breadcrumb distance.
                        val gapDistM = if (integ.gapTimeS < 0.0 && ghostRouteDist != null && riderR != null) {
                            -(ghostRouteDist - riderR).coerceAtLeast(0.0)
                        } else {
                            integ.gapDistM
                        }
                        val liveGap = GapState(
                            gapTimeS = -integ.gapTimeS,
                            gapDistanceM = gapDistM,
                            progressM = riderDist,
                            // Keep ghostProgressM in the ODOMETER frame (consistent with progressM); the (E)
                            // route-frame behind-distance lives only in gapDistanceM for display.
                            ghostProgressM = riderDist - integ.gapDistM,
                            ahead = integ.gapTimeS > 0.0,
                            estimated = !fresh,
                            active = true,
                        )
                        // FINISH FREEZE (#3): once R reaches the route end the race is over — capture the gap AND
                        // Remember the last ghost position drawn while R was reliable — the marker HOLDS this
                        // (frozen) when the rider goes off-route, instead of hiding, so the icon never disappears
                        // while a route is loaded (incl. a Karoo reroute/deviation): it pauses where you left the
                        // line and snaps to the rejoin. Non-latching — R is only ever re-locked UNAMBIGUOUSLY.
                        if (markerReliable && ghostRouteDist != null) lastReliableGhostRouteDist = ghostRouteDist
                        // Option B: the NUMBER never latches at the finish — it keeps racing while you MOVE and
                        // freezes when you STOP (the moving-time clock above). Mark the route COMPLETED the first
                        // time R reaches the end band having ridden ~the whole route, so the ONE-LAP map marker can
                        // be hidden on a 2nd lap (R wraps to the start; the one-lap route-ghost can't place the
                        // icon; the number keeps racing route-agnostically). The odometer corroboration (guards a
                        // spurious near-end R lock mid-route) SCALES to the route: max(routeLen−3km, half the
                        // route) — so it stays a real gate on a short route (< 3 km, where a fixed 3 km would be
                        // vacuously true and could hide the icon for a whole first lap).
                        val finishOdoFloor = (routeLenM - FINISH_ODO_MARGIN_M).coerceAtLeast(routeLenM * 0.5)
                        if (riderR != null && routeLenM > 2 * ROUTE_END_NEAR_M &&
                            routeLenM - riderR <= ROUTE_END_NEAR_M && distM >= finishOdoFloor
                        ) {
                            crossedFinish = true
                        }
                        // LATCH the 2nd-lap hide: once the rider has completed the route AND wrapped back into its
                        // first half, keep the marker hidden for the REST of the ride (else it reappears — pinned
                        // near the start — during the back half of every subsequent lap). A finisher who STOPS at
                        // the line (riderR≈routeLen, not yet wrapped) still sees the frozen icon.
                        if (crossedFinish && riderR != null && riderR < routeLenM * 0.5) lap2Started = true
                        val gap = liveGap
                        val markerDist: Double? = when {
                            lap2Started -> null // 2nd+ lap: the one-lap map has no meaningful ghost position
                            markerReliable -> ghostRouteDist
                            else -> lastReliableGhostRouteDist // off-route: hold the last reliable position
                        }
                        // Publication policy: see publishRaceGap. Freezing gapTimeS alone during a hold is not
                        // enough: while BEHIND, gapDistM is recomputed from rg.distanceAt(rg.timeAt(riderR) - gapTimeS),
                        // and a fresh fix moves riderR, so the distance field would drift mid-hold. The marker is
                        // deliberately NOT frozen — it keeps tracking the rider.
                        publishRaceGap(raceCmp, gap)
                        // SEG/GP tag names the race's COMPARATOR (SEG = racing your past self, GP = racing the
                        // Ghost-Pace target), not this tick's source: stable, no per-tick flicker, and it fixes
                        // 1.2.0 tagging target-paced ticks SEG. The field reads only non-null (SEG) — the label is
                        // unused, so a stable instance (deduped by the holder) avoids per-tick churn.
                        if (raceCmp == RaceComparator.HISTORY) SegmentInfoHolder.set(B2_ON_HISTORY) else SegmentInfoHolder.clear()
                        // Marker (BOTH cases, ROUTE frame) — [markerDist] is the live ghostRouteDist, the FROZEN
                        // finish position, or (off-route) the frozen last-reliable position. Shown whenever we have
                        // ANY of those, so while a route is loaded the icon never disappears — it only pauses.
                        // Hidden only before the first reliable draw (no position yet) or with no route ghost.
                        mapGhostState = if (cfg.showGhostOnMap && markerDist != null) {
                            MapGhostState(markerDist, rm.path, SystemClock.elapsedRealtime())
                        } else {
                            null
                        }
                        run {
                            val nowMs = SystemClock.elapsedRealtime()
                            if (nowMs - lastDiagLogMs >= diagLogMs) {
                                lastDiagLogMs = nowMs
                                Timber.d(
                                    "KVP tick route(B2): riderDist=${"%.0f".format(riderDist)} " +
                                        "gapT=${"%.0f".format(gap.gapTimeS)}s gapD=${"%.0f".format(gap.gapDistanceM)}m " +
                                        "${if (gap.ahead) "AHEAD" else "BEHIND"} ghostTime=${"%.0f".format(integ.ghostTime)} " +
                                        "seg=${result.tag} cmp=$raceCmp verdictSeen=${race.historyVerdictSeen} " +
                                        "grade=${lastGradePct?.let { "%.1f".format(it) } ?: "--"} " +
                                        "cov=${"%.0f".format(100.0 * integ.matchedM / (integ.matchedM + integ.filledM).coerceAtLeast(1.0))}% " +
                                        "riderR=${riderR?.let { "%.0f".format(it) } ?: "--"} " +
                                        (if (relockGate.pending) "pendingR=${"%.0f".format(lastGoodRouteDistM)} " else "") +
                                        "elapsed=${"%.0f".format(elapsedS)} fresh=$fresh " +
                                        "rejoin=$lastRejoinActive " +
                                        "speed=${speedMs?.let { "%.1f".format(it) } ?: "null"} showMap=${cfg.showGhostOnMap}",
                                )
                            }
                        }
                        return@runCatching
                    } else {
                        // No route. The whole decision is engine.noRouteAction: an integrator that survived the route
                        // (finish, cancel, match failure) keeps racing POST-ROUTE — same integrator, lead, latched
                        // comparator and race clock, no jump — unless Fixed pace is now selected, which ENDS it.
                        // With no integrator (a ride that never had a route) this is the whole-ride ① VP race.
                        val noRoute = noRouteAction(integrator != null, eff.raceEnabled, gateInterstitial, coast.pendingHold)
                        when (noRoute) {
                            NoRouteAction.VP -> Unit
                            NoRouteAction.END_RACE_THEN_VP -> endB2Race("fixed pace selected")
                            NoRouteAction.POST_WAIT_REPUBLISH, NoRouteAction.POST_REANCHOR_THEN_STEP, NoRouteAction.POST_STEP -> {
                                // Once navigation is no longer a route: drop the route-keyed checkpoint (awaited,
                                // serialized with the writer) BEFORE anything is stepped or published, so the crash
                                // boundary is the route race's last state and no stale route lead is resumed later.
                                // Checked every post-route tick: while the host still navigates the route this is a
                                // temporary re-match (FULL_REMATCH clears routeMode; a cold re-match can take ~1 min),
                                // and a process death in that window must still resume the lead from the checkpoint.
                                // A later nav Idle triggers it. Accepted residual: a match FAILURE while still
                                // navigating keeps the old checkpoint (until nav leaves the route or the ride ends).
                                if (!postRouteEntered &&
                                    lastNavEvent?.state !is OnNavigationState.NavigationState.NavigatingRoute
                                ) {
                                    withContext(Dispatchers.IO) { checkpointFile.invalidate() }
                                    postRouteEntered = true
                                }
                                // First post-route tick, regardless of navigation: clear the route's segment state once,
                                // silently (as on route loss). Once, not per tick: clearing then re-setting the SEG tag
                                // every second would churn the field's render trigger. Before the WAIT republish below,
                                // which sets the snapshot's tag.
                                if (!postRouteSegCleared) {
                                    publishSegment(null, fireExit = false)
                                    postRouteSegCleared = true
                                }
                                if (noRoute == NoRouteAction.POST_WAIT_REPUBLISH) {
                                    republishGateSnapshot()
                                    return@runCatching
                                }
                                val integ = checkNotNull(integrator)
                                val raceCmp = checkNotNull(integComparator) { "integrator without a latched comparator" }
                                val moveStart = checkNotNull(race.moveStartS) { "integrator without a race clock" }
                                val riderDist = coast.effectiveDistanceM
                                if (noRoute == NoRouteAction.POST_REANCHOR_THEN_STEP) reanchorAfterGate(riderDist, moveStart)
                                // Same fix/gradient inputs as the route branch (see its freshness-gate comments); the
                                // gates themselves are applied inside the engine step, never here.
                                val fix = lastFix
                                val fixAgeOk = fix != null && SystemClock.elapsedRealtime() - fix.ms <= GPS_FIX_FRESH_MS
                                val gradeFresh = SystemClock.elapsedRealtime() - lastGradeMs <= GPS_FIX_FRESH_MS
                                val step = postRouteStep(
                                    st = race, integ = integ, comparator = raceCmp, coast = coast,
                                    riderDist = riderDist, elapsedS = elapsedS, speedMs = speedMs,
                                    lat = fix?.lat ?: Double.NaN, lng = fix?.lng ?: Double.NaN, hdg = fix?.headingDeg ?: Double.NaN,
                                    fixAgeOk = fixAgeOk, gradeFresh = gradeFresh, targetSpeedMs = eff.targetSpeedMs,
                                    gradePace = { lastGradePct?.let { raceGradePace?.pace(it, eff.ghostPick) } },
                                )
                                val gap = postRouteGap(integ, raceCmp, step, riderDist, eff.targetSpeedMs,
                                    estimated = coast.quality == CoastQuality.LONG_LOSS, heldPace = race.lastPostRoutePace)
                                publishRaceGap(raceCmp, gap)
                                if (raceCmp == RaceComparator.HISTORY) SegmentInfoHolder.set(B2_ON_HISTORY) else SegmentInfoHolder.clear()
                                mapGhostState = null // no route frame to place the marker in
                                val nowMs = SystemClock.elapsedRealtime()
                                if (nowMs - lastDiagLogMs >= diagLogMs) {
                                    lastDiagLogMs = nowMs
                                    Timber.d(
                                        "KVP tick post-route(B2): gapT=${"%.0f".format(gap.gapTimeS)}s " +
                                            "gapD=${"%.0f".format(gap.gapDistanceM)}m ${if (gap.ahead) "AHEAD" else "BEHIND"} " +
                                            "seg=${step.tag} cmp=$raceCmp verdictSeen=${race.historyVerdictSeen} " +
                                            "elapsed=${"%.0f".format(elapsedS)} fresh=${!gap.estimated} " +
                                            "speed=${speedMs?.let { "%.1f".format(it) } ?: "null"}",
                                    )
                                }
                                return@runCatching
                            }
                        }
                        // ① Ghost Pace mode — no route and no B2 race. coast was already
                        // updated above; the helper coasts the DISTANCE stream at the last known speed
                        // during a GPS gap (keeping the gap accurate as an estimate) and treats a genuine
                        // stop as legitimate (frozen distance). It never blanks for a GPS loss — only a
                        // missing target blanks — EXCEPT after a sustained (~3 min) loss, where
                        // handleGpsLoss() gives up and we blank rather than show a wild extrapolation.
                        publishSegment(null, fireExit = false)
                        mapGhostState = null // VP mode: no map ghost (the loop hides it)
                        // ① is reached ONLY with no route: this is the `else` of `if (rm != null)`, so the
                        // compiler proved the old `if (rm != null)` here always false. Under the path-
                        // following model a route with NO matching stretches still takes the route branch
                        // (the integrator races the target or neutral fill per [RouteMode.comparator], and the map curve is all
                        // VP-fill), so the
                        // "route loaded, no recorded stretches" VP case this once distinguished is gone.
                        val vpReason = "no route"
                        // Ride-once VP clock (never re-nulled on a route change) — see vpFirstMoveElapsedS.
                        val moveStart = vpFirstMoveElapsedS
                        if (moveStart == null) {
                            // Fair start, same as route mode: the ghost-pace race begins when the rider
                            // first rolls — NOT at ride-elapsed 0. So a cold start with no GPS / not yet
                            // moving holds --- instead of counting a growing phantom deficit. Checked
                            // BEFORE handleGpsLoss so a stationary pre-lock start doesn't fire "GPS lost".
                            GapStateHolder.clear()
                            logVp("$vpReason — waiting for first movement (race not started)", null)
                        } else if (handleGpsLoss(coast.coastingSeconds)) {
                            GapStateHolder.clear()
                            logVp("$vpReason — sustained GPS loss, blanked", null)
                        } else {
                            val g = vpGap(elapsedS - moveStart)
                            GapStateHolder.update(g)
                            logVp(vpReason, g)
                        }
                    }
                    }.onFailure { e ->
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Timber.e(e, "tick iteration failed")
                    }
                }
                .collect {}
        }
        // Now that we're recording, run the match for any route that was previewed on standby (the
        // match was deferred to avoid burning battery on a race that might never start).
        pendingNavState?.let { onNavigationState(it) }
    }

    /** Runs on Main (the ride-state handler's thread), so a pause can't land between decision and dispatch.
     *  A dispatch the host does not accept leaves the episode eligible, so the next tick retries. */
    private var gpsAlertFailLogMs = 0L
    private fun evaluateGpsLostAlert() {
        if (!resolveProfile(activeConfig.value, activeProfileId).active) return
        val nowMs = SystemClock.elapsedRealtime()
        if (!gpsHealth.update(nowMs, lastFix?.ms, ridePaused)) return
        val sent = runCatching {
            karooSystem.dispatch(
                InRideAlert(
                    id = "kghost-gps-lost-${System.currentTimeMillis()}",
                    icon = R.drawable.ic_gps_lost,
                    title = applicationContext.getString(R.string.gps_lost_title),
                    detail = applicationContext.getString(R.string.gps_lost_detail),
                    autoDismissMs = 10_000L,
                    backgroundColor = R.color.gps_alert_bg,
                    textColor = R.color.gps_alert_text,
                ),
            )
        }.getOrDefault(false)
        if (!sent) {
            gpsHealth.undoFire()
            if (nowMs - gpsAlertFailLogMs < 60_000L) return
            gpsAlertFailLogMs = nowMs
        }
        Timber.w(
            "KVP GPS lost > %.0fs (no trusted fix) — alert %s mode=%s %s %s %s",
            GPS_ALERT_S, if (sent) "dispatched" else "NOT accepted by host, retrying",
            if (routeMode != null) "route" else "no-route",
            locArrivals.snapshot(), distArrivals.snapshot(), speedArrivals.snapshot(),
        )
    }

    /** One line carrying the whole shape of every stream the freshness/coasting gates depend on.
     *  Gated on the file log like the other ride diagnostics — it is the only sink for a Timber.i in
     *  a release build, and building the string is pointless without one. */
    private fun logCadence(phase: String) {
        if (!FileLogTree.enabled || tickCount == 0L) return
        Timber.i(
            "KVP cadence (%s): %s emits=%d trusted=%d sameLatLng=%d (moving=%d) | %s emits=%d | %s | " +
                "ticks=%d distRepeat=%d (%.1f%%) freshGate=%dms",
            phase,
            locProbe.render(),
            locProbe.emissions,
            locTrustedCount,
            locRepeatCount,
            locRepeatMovingCount,
            distProbe.render(),
            distProbe.emissions,
            fixAgeProbe.render(),
            tickCount,
            distRepeatTicks,
            100.0 * distRepeatTicks / tickCount,
            GPS_FIX_FRESH_MS,
        )
    }

    private fun stopTick() {
        logCadence("ride-end")
        isRecording = false
        // Drop any route stashed during a preview: it must not survive into the NEXT ride's startTick
        // replay (it would activate route mode against a route the rider is no longer navigating).
        pendingNavState = null
        tickJob?.cancel()
        tickJob = null
        locationJob?.cancel()
        locationJob = null
        gradeJob?.cancel()
        gradeJob = null
        lastGradePct = null
        lastGradeMs = 0L
        // Reset the one-shot ELEVATION_GRADE diagnostic probe so it's reachable on every ride, not just
        // the first one after a process start.
        gradeUnitLogged = false
        // Forget the last GPS fix so the NEXT ride starts genuinely cold: the marker's route position
        // is bootstrapped from the first on-route fix, and carrying a previous ride's last-known fix
        // would let a new ride project from a stale position on its first tick.
        lastFix = null
        lastRejoinActive = false
        // onDestroy teardown — also reset the per-ride/route anchor (instance fields now, not tick locals).
        resetRideAnchor()
        // Stop the map loop (the sole ghost emitter) and clear its snapshot. This is the onDestroy path
        // (not suspend, so a plain cancel): the scope is cancelled right after and the host tears the
        // map layer down with the service, so a last in-flight Show racing the hide below is moot. The
        // ride-end path is stopTickAndJoin(), which cancelAndJoins to close that race.
        mapGhostState = null
        mapLoopJob?.cancel()
        mapLoopJob = null
        // Cancel any pending debounced route-mode teardown so a delayed clear can't fire after we've
        // already torn down (onDestroy → stopTick, or a ride-end stop).
        clearJob?.cancel()
        clearJob = null
        // Clear the epoch so the next ride's startTick() gets a fresh stamp. A re-entered startTick()
        // during the SAME ride (tick coroutine died) sees a non-zero epoch and leaves it intact.
        recordingStartedEpoch = 0L
        GapStateHolder.clear()
        SegmentInfoHolder.clear()
        publishGhostMarker(null)
    }

    /**
     * Fully stops the tick and waits for it to terminate, so the recorder is quiescent before
     * finishAndSaveRecording() builds/resets it. Unlike [stopTick] this does NOT clear
     * recordingStartedEpoch (finish() needs it) nor the holders/marker (the Idle handler clears those
     * after finish()). Cancels the GPS consumer too. Suspends — call only from a coroutine.
     */
    private suspend fun stopTickAndJoin() {
        // The real ride end (Idle) comes through here, not stopTick() — without this no ride ever
        // logged its ride-end cadence line. Zeroing tickCount keeps a later onDestroy → stopTick() from
        // printing it a second time (startTick() resets the counters for the next ride anyway).
        logCadence("ride-end")
        tickCount = 0L
        isRecording = false
        // See stopTick(): a previewed route must not leak into the next ride via the startTick replay.
        pendingNavState = null
        tickJob?.cancelAndJoin()
        tickJob = null
        // Single tick owner on the Idle path: a reconnect-retired tick no replacement inherited must also
        // finish before finishAndSaveRecording()/resetRideAnchor() run. Already cancelled; done → no-op.
        drainRetiredTicks(retiredTicks)
        locationJob?.cancel()
        locationJob = null
        gradeJob?.cancel()
        gradeJob = null
        lastGradePct = null
        lastGradeMs = 0L
        // Stop the map loop and clear its snapshot, then the Idle handler's publishGhostMarker(null)
        // hides. cancelAndJoin (not a bare cancel) so no in-flight loop iteration can re-Show the ghost
        // AFTER the hide — its publishGhostMarker has no suspension point, so a plain cancel wouldn't
        // stop a started iteration, leaving a stale marker stuck on the map after the ride.
        mapGhostState = null
        mapLoopJob?.cancelAndJoin()
        mapLoopJob = null
        // A first-ride AVERAGE seed runs INSIDE the match coroutine and saves the aggregate. Join it
        // before finishAndSaveRecording()'s own aggregate save so the two can't overlap (the seed save
        // would otherwise race the ride-end save of the same key). cancelAndJoin: a short ride can end
        // while a slow seed match is still in flight — finishing the ride supersedes it.
        matchJob?.cancelAndJoin()
        matchJob = null
    }

    /**
     * Returns the [TrackStore] for the CURRENT resolved tracks dir, rebuilding it whenever the dir
     * changes (e.g. all-files access was granted since onCreate, flipping internal → external). Both
     * call sites — the route-match candidate read and the ride-end save — run off the main thread, so
     * the tracksDir() file IO (mkdirs + one-time migration) is safe here. Synchronized so the two
     * threads never race on the rebuild; building two stores for the SAME dir is harmless anyway (the
     * write lock is keyed process-wide by dir path inside TrackStore).
     */
    @Synchronized
    private fun trackStore(): TrackStore {
        val dir = TrackStorage.tracksDir(applicationContext)
        if (trackStoreCache == null || trackStoreDir != dir) {
            trackStoreCache = TrackStore(dir)
            trackStoreDir = dir
            Timber.d("trackStore (re)bound to $dir")
        }
        return trackStoreCache!!
    }

    /**
     * Returns the [AggregateStore] for the CURRENT resolved aggregates dir, rebuilt whenever the dir
     * changes (all-files access granted since onCreate). Both call sites — the route-match aggregate
     * read and the ride-end EMA update — run off the main thread, so the aggregatesDir() file IO is
     * safe here.
     */
    @Synchronized
    private fun aggregateStore(): AggregateStore {
        val dir = TrackStorage.aggregatesDir(applicationContext)
        if (aggregateStoreCache == null || aggregateStoreDir != dir) {
            aggregateStoreCache = AggregateStore(dir)
            aggregateStoreDir = dir
        }
        return aggregateStoreCache!!
    }

    private fun replayFits() =
        ReplayFits(TrackStorage.tracksDir(applicationContext), HistoryImportRunner.fitFilesDir)

    /** Ride Replay is feeding this ride: don't store it, and have imports skip the FIT the Karoo will write. */
    private fun markReplayRide() {
        if (replayRide) return
        replayRide = true
        Timber.i("KVP replay: Ride Replay is playing, this ride won't be stored")
        // Without all-files access FitFiles can list as partial; after a grant the rest would look new.
        if (!StoragePermission.hasAllFilesAccess(applicationContext)) return
        scope.launch(replayFitsDispatcher) { replayFits().onReplayRide() }
    }

    /**
     * Called on [RideState.Idle]: persists the just-recorded ride (if it produced >= 2 decimated
     * points) to the [TrackStore] on IO, then resets the recorder for the next ride. The id and
     * startedAtEpoch are the wall-clock epoch captured at Recording start.
     */
    private fun finishAndSaveRecording() {
        val started = recordingStartedEpoch
        val track = recorder.build(id = started.toString(), startedAtEpoch = started)
        if (replayRide) {
            Timber.i("KVP recording: not saved (Ride Replay session)")
            replayCloseJob = scope.launch {
                delay(REPLAY_FIT_WAIT_MS)
                withContext(replayFitsDispatcher) { replayFits().closeClaim() }
            }
        } else if (track == null) {
            // Too few decimated points → nothing recorded, so this ride won't become a future ghost.
            // Log the DISCRIMINATOR, not just the symptom: since the recorder stopped accepting stale
            // coordinates, a full-length ride whose fix never became usable lands here too, and
            // "40 km ridden, 0 points" must not read the same as "stationary".
            Timber.i(
                "KVP recording: not saved (too few points) — points=${recorder.size()} " +
                    "identityDist=${"%.0f".format(recorder.identityDistanceM())}m",
            )
        } else {
            // add() dedups on sourceKey (first writer wins). false means a same-key ride is already
            // stored — e.g. a FitFiles scan ingested this ride first; nothing to do but note it.
            scope.launch(Dispatchers.IO) {
                // NonCancellable: a service teardown at ride-end must not abort the save/tidy half-way (a
                // cancelled write between the track file and the index would leave an un-indexed track).
                // Capture the store ONCE so add() and tidyGroup() can't target different dirs if all-files
                // access is granted mid-coroutine.
                withContext(NonCancellable) {
                    val store = trackStore()
                    if (store.add(track)) {
                        Timber.i("KVP recording: saved track ${track.id} (${track.points.size} pts) → ${trackStoreDir}")
                        // Owe a reconcile: an import flushing concurrently may have stored this ride's FIT
                        // too (the add above is deliberately outside the lock). No gradeModelDirty here —
                        // only import jobs, under the lock, may set it.
                        val owed = configManager.updateConfig { it.copy(reconcileGen = it.reconcileGen + 1) }
                        if (!owed) {
                            Timber.w("KVP recording: reconcile debt not persisted for ${track.id}")
                        }
                        // Auto-clean: archive near-duplicate rides of this route so BEST/LAST stay solid.
                        if (activeConfig.value.autoTidy) {
                            val lockT0 = SystemClock.elapsedRealtime()
                            val archived = LibraryLock.mutex.withLock {
                                val waitMs = SystemClock.elapsedRealtime() - lockT0
                                // The debt above is gone: a whole-library sweep ran while this waited for the
                                // lock, and it listed the library after this ride was in it.
                                if (owed && !configManager.loadConfigFlow().first().reconcileOwed()) {
                                    Timber.i("KVP tidy: tidyGroup skipped for ${track.id}, a sweep just covered it")
                                    return@withLock 0
                                }
                                runCatching { store.tidyGroup(track, waitMs) }.getOrElse { e ->
                                    Timber.w(e, "KVP tidy: tidyGroup failed for ${track.id}"); 0
                                }
                            }
                            if (archived > 0) Timber.i("KVP tidy: archived $archived near-duplicate(s) of ${track.id}")
                        }
                    } else {
                        // add() now returns false for a FAILED WRITE as well as for a duplicate, so this
                        // must not assert the reason — save() logs a warning naming the write failure.
                        Timber.i(
                            "KVP recording: track ${track.id} not stored — duplicate sourceKey " +
                                "${track.sourceKey}, or the write failed (see any preceding store warning)",
                        )
                    }
                }
            }
        }
        // No per-ride aggregate fold: the corridor model is the single source. The just-saved track
        // enters the next re-seed of any route crossing these cells (lazy, on history growth). Staleness
        // until then is ~3.6 % median per-node and non-accumulating — see the corridor design spec.
        recorder.reset()
        // Done with this ride's epoch; clear it so a fresh ride re-stamps in startTick(). stopTick()
        // also clears it, but reset here too so the non-Idle save paths stay correct.
        recordingStartedEpoch = 0L
    }

    override fun onDestroy() {
        if (AutoDiscoveryHub.instance === autoDiscovery) AutoDiscoveryHub.instance = null
        // The runner's scope outlives the service: an automatic run must not keep scanning without it.
        HistoryImportRunner.cancelAuto()
        stopTick()
        scope.coroutineContext[Job]?.cancel()
        if (::karooSystem.isInitialized) karooSystem.disconnect()
        instance = null
        super.onDestroy()
    }
}

/**
 * Converts a raw `ELAPSED_TIME` reading (milliseconds, per karoo-ext 1.1.9) to seconds.
 *
 * Isolated as a pure top-level helper so the unit assumption is documented in one place and is a
 * one-line change if device testing ever shows the SDK delivers a different unit.
 */
internal fun elapsedMsToSeconds(rawMs: Double): Double = rawMs / 1000.0

/**
 * Single tick owner: the retired ticks a new tick must wait for. Drops the completed ones but KEEPS the
 * unfinished ones listed, so a replacement that is itself cancelled before its body starts can't hide
 * them from the next replacement. Caller-confined list (Main in production).
 */
internal fun snapshotRetiredTicks(retired: MutableList<Job>): List<Job> {
    retired.removeAll { it.isCompleted }
    return retired.toList()
}

/**
 * Single tick owner: wait for every retired tick in [pending] to finish, even if the caller is
 * cancelled meanwhile (NonCancellable), then stop if the caller was cancelled. Two tick bodies
 * therefore never run at once.
 */
internal suspend fun awaitRetiredTicks(pending: List<Job>) {
    withContext(NonCancellable) { pending.forEach { it.join() } }
    currentCoroutineContext().ensureActive()
}

/**
 * Idle path: join every retired tick (NonCancellable, so a cancel can't skip one), then forget the finished.
 * Then [ensureActive]: returning from a same-dispatcher withContext does not re-check cancellation, so
 * without it a cancelled Idle handler would carry on and tear down the replacement ride's collectors.
 */
internal suspend fun drainRetiredTicks(retired: MutableList<Job>) {
    withContext(NonCancellable) { retired.toList().forEach { it.join() } }
    retired.removeAll { it.isCompleted }
    currentCoroutineContext().ensureActive()
}

/** What a mid-ride settings change has to do to the current route match. */
internal enum class RematchAction { NONE, REPICK, RESTART_MATCH, FULL_REMATCH }

/**
 * Which of the four paths a settings change takes. Pure, and top-level for the same reason as
 * [elapsedMsToSeconds]: the orchestration around it (cancelling jobs, bumping the match generation,
 * replaying the nav event) touches a live KarooSystemService and cannot be unit-tested, but the
 * DECISION can — and the decision is where a wrong branch silently strands the rider on stale
 * settings. Callers must have already established that [next] differs from [previous].
 *
 * [routeModePolyline] is `routeMode?.polyline`, so null means no published mode.
 */
internal fun rematchActionFor(
    previous: KGhostExtension.MatchSig?,
    next: KGhostExtension.MatchSig,
    routeModePolyline: String?,
    lastMatchedPolyline: String?,
    hasPendingNav: Boolean,
): RematchAction = when {
    routeModePolyline == null && lastMatchedPolyline == null && !hasPendingNav -> RematchAction.NONE
    // Pick-only, on the route that is actually claimed. Anything else that moved in the signature
    // changes what the match itself would produce, so it cannot reuse the loaded models.
    previous != null && previous.active == next.active && previous.raceEnabled == next.raceEnabled &&
        previous.pick != next.pick && routeModePolyline != null &&
        routeModePolyline == lastMatchedPolyline -> RematchAction.REPICK
    routeModePolyline == null && !hasPendingNav && lastMatchedPolyline != null -> RematchAction.RESTART_MATCH
    else -> RematchAction.FULL_REMATCH
}

/**
 * Whether a resolved repick may still be published. The MATCH publishes `routeMode` on
 * `Dispatchers.Default` while the repick publishes on Main, so this is a cross-thread check-then-act:
 * a new route can claim [lastMatchedPolyline] and publish between the guard and the assignment. The
 * identity term alone does NOT catch that — the polyline term is what stops a superseded repick
 * overwriting the new route's mode with the old one, which the nav dedup would then make permanent.
 */
internal fun repickStillValid(
    liveSig: KGhostExtension.MatchSig?,
    resolvedFor: KGhostExtension.MatchSig,
    liveMode: KGhostExtension.RouteMode?,
    resolvedFrom: KGhostExtension.RouteMode,
    lastMatchedPolyline: String?,
): Boolean = liveSig == resolvedFor && liveMode === resolvedFrom &&
    lastMatchedPolyline == resolvedFrom.polyline

/**
 * Whether a finished match still owns the route it claimed. The claim is the polyline STRING, so a
 * settings-driven re-match of the SAME route re-claims an equal string and the string test alone
 * would let a cancelled-but-surviving match publish over its replacement; [generation] is what
 * distinguishes two claims on identical polylines.
 */
internal fun matchStillOwns(
    claimed: String,
    lastMatchedPolyline: String?,
    generation: Long,
    liveGeneration: Long,
): Boolean = lastMatchedPolyline == claimed && liveGeneration == generation
