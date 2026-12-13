package malteish.athlete.recording

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** One stored location fix, reduced to what the calculations need. Times are session wall times in ms. */
data class Fix(
    val utcMs: Long,
    val latitude: Double,
    val longitude: Double,
    val horizontalAccuracyM: Float? = null,
    val speedMps: Float? = null,
    val altitudeMslM: Double? = null,
    /** Session-wide sequence number in delivery order (spec 5.2); null where unknown. */
    val seq: Long? = null,
)

enum class Sport(val maxPlausibleSpeedMps: Double) {
    RUNNING(12.0),
    WALKING(6.0),
    CYCLING(30.0),
    OTHER(30.0),
}

/**
 * Parameters of the distance filter (method sheet docs/methods/distance-filter.md). Every change gets a new
 * [version] so stored results stay explainable (spec 1.3, 5.3); older versions stay executable. Both versions:
 * - a fix needs a horizontal accuracy of at most [maxAccuracyM];
 * - a fix implying a speed above the sport's plausible maximum since the last accepted fix is rejected;
 *   after [maxConsecutiveSpeedRejects] such rejections in a row the track restarts at the new fix
 *   (the earlier fix was probably the bad one);
 * - a pause, an interruption or an explicit [TrackBuilder.breakSegment] starts a new segment and is never bridged;
 * - more than [maxGapMs] without an accepted fix while recording (a reception gap) starts a new segment;
 * - distance grows only once the position has moved [minStepM] from the last counted point, which
 *   suppresses jitter while standing.
 *
 * Version 1 adds no distance across a reception gap. Version 2 ([bridgesGaps]) adds the straight line between the
 * last accepted fix before the gap and the first one after it: whoever was at A and later at B covered at least
 * that. The arrival fix must pass the speed check over the gap's duration first, and a bridge shorter than
 * [minStepM] adds nothing. The segments stay separate, so the geometry invents no line.
 */
data class TrackFilterParams(
    val version: Int = CURRENT_VERSION,
    val maxAccuracyM: Float = 25f,
    val maxGapMs: Long = 15_000,
    val minStepM: Double = 5.0,
    val maxConsecutiveSpeedRejects: Int = 5,
) {
    init {
        require(version in 1..CURRENT_VERSION) { "unknown distance filter version $version" }
    }

    val bridgesGaps: Boolean get() = version >= 2

    companion object {
        const val CURRENT_VERSION = 2
    }
}

data class TrackSummary(
    val segments: List<List<Fix>>,
    val distanceM: Double,
    val acceptedCount: Int,
    val rejectedAccuracy: Int,
    val rejectedSpeed: Int,
    val ignoredWhilePaused: Int,
    val filterVersion: Int,
    /** Part of [distanceM] estimated as straight lines across reception gaps (version 2); 0 in version 1. */
    val bridgedDistanceM: Double = 0.0,
    /** Number of reception gaps that added distance to [bridgedDistanceM]. */
    val bridgedGapCount: Int = 0,
)

/** Incremental track filter; the live display and the stored summary use the same code. */
class TrackBuilder(private val sport: Sport, private val params: TrackFilterParams = TrackFilterParams()) {
    private val segments = mutableListOf<MutableList<Fix>>()
    private var anchor: Fix? = null
    private var breakPending = true
    private var speedRejectsInRow = 0
    private var spanKey: Pair<Long, Long?>? = null

    var distanceM: Double = 0.0
        private set
    var bridgedDistanceM: Double = 0.0
        private set
    private var bridgedGapCount = 0
    private var accepted = 0
    private var rejectedAccuracy = 0
    private var rejectedSpeed = 0
    private var ignoredWhilePaused = 0

    val lastAccepted: Fix? get() = segments.lastOrNull()?.lastOrNull()

    /** Ends the current segment; the next accepted fix starts a new one (pause, interruption). */
    fun breakSegment() {
        breakPending = true
    }

    /**
     * Adds a fix with its activity decided from the fix itself: its own time and sequence number against [spans]
     * (see [ActiveSpan]), never the recorder state at delivery. Entering another span is an explicit break. A fix
     * outside every span (taken while paused, possibly delivered late) is only counted as ignored: it does not break
     * the segment of the span that is open now, so it cannot suppress a bridge inside that span. The live recorder
     * and [fromStored] both use this, in delivery (sequence) order, so they agree.
     */
    fun add(fix: Fix, spans: List<ActiveSpan>) {
        val span = spans.firstOrNull { it.contains(fix.utcMs, fix.seq) }
        if (span == null) {
            ignoredWhilePaused++
            return
        }
        val key = span.interval.startMs to span.startSeq
        if (key != spanKey) {
            breakSegment()
            spanKey = key
        }
        add(fix, active = true)
    }

    fun add(fix: Fix, active: Boolean) {
        if (!active) {
            ignoredWhilePaused++
            breakPending = true
            return
        }
        val accuracy = fix.horizontalAccuracyM
        if (accuracy == null || accuracy > params.maxAccuracyM) {
            rejectedAccuracy++
            return
        }
        val last = lastAccepted
        // Explicit breaks (pause, interruption, continuation) come first and are never bridged.
        if (breakPending || last == null) {
            startSegment(fix)
            return
        }
        val dtMs = fix.utcMs - last.utcMs
        if (dtMs > params.maxGapMs) {
            if (params.bridgesGaps) bridgeGap(last, fix, dtMs) else startSegment(fix)
            return
        }
        if (dtMs <= 0) return // duplicate or out of order
        val step = haversineM(last, fix)
        if (!plausible(step, dtMs, fix)) return
        segments.last() += fix
        accepted++
        val from = anchor!!
        val moved = haversineM(from, fix)
        if (moved >= params.minStepM) {
            distanceM += moved
            anchor = fix
        }
    }

    /**
     * Version 2: a reception gap while recording. The arrival fix starts a new segment; the straight line from the
     * last accepted fix counts if the implied speed is plausible and the line is at least [TrackFilterParams.minStepM].
     */
    private fun bridgeGap(last: Fix, fix: Fix, dtMs: Long) {
        val line = haversineM(last, fix)
        if (!plausible(line, dtMs, fix)) return
        startSegment(fix)
        if (line >= params.minStepM) {
            distanceM += line
            bridgedDistanceM += line
            bridgedGapCount++
        }
    }

    /**
     * Speed check against the last accepted fix. False when [fix] is rejected; after too many rejections in a row the
     * track has restarted at [fix] (a new segment, nothing bridged).
     */
    private fun plausible(stepM: Double, dtMs: Long, fix: Fix): Boolean {
        if (stepM / (dtMs / 1000.0) > sport.maxPlausibleSpeedMps) {
            rejectedSpeed++
            if (++speedRejectsInRow >= params.maxConsecutiveSpeedRejects) startSegment(fix)
            return false
        }
        speedRejectsInRow = 0
        return true
    }

    private fun startSegment(fix: Fix) {
        if (segments.isEmpty() || segments.last().isNotEmpty()) segments += mutableListOf<Fix>()
        segments.last() += fix
        accepted++
        anchor = fix
        breakPending = false
        speedRejectsInRow = 0
    }

    /**
     * Current speed in m/s over the accepted fixes of the current segment in the last [windowMs] before [nowMs]:
     * the mean of the receivers' Doppler speeds where every fix has one, otherwise distance over time.
     * Null when there is not enough recent data — the caller shows a gap instead of a stale value.
     */
    fun currentSpeedMps(nowMs: Long, windowMs: Long = 10_000, staleMs: Long = 5_000): Double? {
        val segment = segments.lastOrNull() ?: return null
        if (breakPending || segment.isEmpty() || nowMs - segment.last().utcMs > staleMs) return null
        val recent = segment.takeLastWhile { nowMs - it.utcMs <= windowMs }
        if (recent.size < 2) return null
        val doppler = recent.mapNotNull { it.speedMps }
        if (doppler.size == recent.size) return doppler.average()
        val dt = (recent.last().utcMs - recent.first().utcMs) / 1000.0
        if (dt <= 0) return null
        val d = recent.zipWithNext { a, b -> haversineM(a, b) }.sum()
        return d / dt
    }

    fun summary(): TrackSummary = TrackSummary(
        segments = segments.filter { it.isNotEmpty() }.map { it.toList() },
        distanceM = distanceM,
        acceptedCount = accepted,
        rejectedAccuracy = rejectedAccuracy,
        rejectedSpeed = rejectedSpeed,
        ignoredWhilePaused = ignoredWhilePaused,
        filterVersion = params.version,
        bridgedDistanceM = bridgedDistanceM,
        bridgedGapCount = bridgedGapCount,
    )

    companion object {
        /**
         * Rebuilds the track of a stored session; fixes outside [spans] count as paused. Fixes are processed in
         * delivery order (sequence number) when every fix has one, as the live recorder saw them; otherwise by time.
         * A fix older than the last accepted one in the same segment is dropped as out of order.
         */
        fun fromStored(
            sport: Sport,
            fixes: List<Fix>,
            spans: List<ActiveSpan>,
            params: TrackFilterParams = TrackFilterParams(),
        ): TrackBuilder {
            val builder = TrackBuilder(sport, params)
            val ordered = if (fixes.all { it.seq != null }) fixes.sortedBy { it.seq } else fixes.sortedBy { it.utcMs }
            for (fix in ordered) builder.add(fix, spans)
            return builder
        }

        /** As above with plain intervals: membership by time only. */
        @JvmName("fromStoredIntervals")
        fun fromStored(
            sport: Sport,
            fixes: List<Fix>,
            active: List<Interval>,
            params: TrackFilterParams = TrackFilterParams(),
        ): TrackBuilder = fromStored(sport, fixes, active.asSpans(), params)
    }
}

private const val EARTH_RADIUS_M = 6_371_008.8

/** Great-circle distance on a sphere with the mean Earth radius; error below 0.5 % versus the ellipsoid. */
fun haversineM(a: Fix, b: Fix): Double = haversineM(a.latitude, a.longitude, b.latitude, b.longitude)

fun haversineM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dp = p2 - p1
    val dl = Math.toRadians(lon2 - lon1)
    val h = sin(dp / 2).let { it * it } + cos(p1) * cos(p2) * sin(dl / 2).let { it * it }
    return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
}

/** Pace in seconds per kilometre, or null below [minSpeedMps] (standing still has no meaningful pace). */
fun paceSecondsPerKm(speedMps: Double?, minSpeedMps: Double = 0.3): Double? =
    if (speedMps == null || speedMps < minSpeedMps) null else 1000.0 / speedMps
