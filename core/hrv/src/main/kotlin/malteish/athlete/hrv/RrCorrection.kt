package malteish.athlete.hrv

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * RR interval artefact detection and correction, method version [RrCorrectionParams.VERSION].
 * The method sheet is docs/methods/rr-correction-and-hrv.md; keep both in step.
 *
 * Steps:
 * 1. Each heart-rate notification carries 0..n RR intervals in 1/1024 s. A beat's time is the notification's
 *    receipt time minus the RR intervals that follow it in the same notification.
 * 2. Intervals received outside [RrInput.active] or without skin contact are not analysed. A pause, a
 *    notification without contact, a receipt gap the RR intervals do not account for (more than
 *    [RrCorrectionParams.gapToleranceMs]) and an impossible value (outside [RrCorrectionParams.minRrMs]..
 *    [RrCorrectionParams.maxRrMs], which is removed) end a segment. Differences are never taken across segments.
 *    Exception (version 2): a value below [RrCorrectionParams.minRrMs] that, added to its previous or next
 *    interval, lies within [RrCorrectionParams.relativeThreshold] of the median of the plausible intervals around
 *    it is an extra beat: the two are merged and the segment goes on. Since version 3 the neighbour may itself be
 *    below the floor (at a high heart rate both parts of a split interval are, for example 400 ms as 200 + 200).
 * 3. Within a segment, beats are classified as in Lipponen & Tarvainen (2019) (see [classifyBeats]): a beat is
 *    only suspect if its change from the previous beat exceeds a threshold that adapts to the recording's own
 *    beat-to-beat variation, but is never below [RrCorrectionParams.minBeatChange] of the local median (version 3).
 *    Slow swings of breathing (respiratory sinus arrhythmia, a deep breath) change the interval gradually and stay
 *    below it; detection errors and ectopic beats change it abruptly. Suspect beats are corrected:
 *    - a missed beat (about 2× or 3× the local median): split into equal parts;
 *    - an extra beat (short, and together with the next interval about the median): the two are merged;
 *    - otherwise (for example an ectopic beat and its compensatory pause): replaced by the median of up to
 *      [RrCorrectionParams.medianHalfWindow] intervals on each side.
 * 4. Segments with fewer than [RrCorrectionParams.minSegmentBeats] intervals are too short to judge and are
 *    excluded; their intervals count as artefacts in [RrCorrection.artifactPercent] (version 2), so a noisy
 *    recording cannot hide its artefacts by breaking into short pieces.
 */
data class RrCorrectionParams(
    val minRrMs: Double = 300.0,
    val maxRrMs: Double = 3000.0,
    val gapToleranceMs: Long = 2_000,
    /** Neighbours on each side for the replacement median and for merging a value below [minRrMs]. */
    val medianHalfWindow: Int = 5,
    /** Below-floor merge only: allowed deviation of the merged pair from the local median. */
    val relativeThreshold: Double = 0.20,
    val minSegmentBeats: Int = 20,
    /** Lipponen & Tarvainen: threshold = [alpha] × quartile deviation. */
    val alpha: Double = 5.2,
    /** Lipponen & Tarvainen: intervals in the window the quartile deviation is taken over. */
    val thresholdWindow: Int = 91,
    /** Lipponen & Tarvainen: intervals in the median filter (centred, itself included). */
    val medianWindow: Int = 11,
    /** Lipponen & Tarvainen: slope and offset of the ectopic-beat decision line. */
    val c1: Double = 0.13,
    val c2: Double = 0.17,
    /** Floor of the beat-to-beat threshold, as a fraction of the local median (Malik et al. 1989: 20 %). */
    val minBeatChange: Double = 0.20,
    /** Floor of the median-deviation threshold, as a fraction of the local median. */
    val minMedianDeviation: Double = 0.10,
) {
    companion object {
        /** Bump whenever a default above or the rules in [correctRr] change. */
        const val VERSION = 4
    }
}

/** A time span [startMs, endMs) on the session clock. */
data class Span(val startMs: Long, val endMs: Long) {
    operator fun contains(t: Long): Boolean = t in startMs..<endMs
}

/** One heart-rate notification: receipt time, RR intervals in 1/1024 s as sent, and the contact flag. */
class RrNotification(val utcMs: Long, val rr1024: IntArray, val contact: Boolean? = null)

class RrInput(
    /** In any order; sorted by receipt time before use. */
    val notifications: List<RrNotification>,
    /** Spans that are analysed (active recording time); null analyses everything. */
    val active: List<Span>? = null,
)

/** What happened to a received interval. */
enum class RawStatus {
    /** Kept unchanged. */
    KEPT,

    /** Long, about 2× or 3× the local median: split into equal parts (a beat was not detected). */
    MISSED_SPLIT,

    /**
     * Short, and together with a neighbour about the local median: merged (a beat too many was detected). Also an
     * interval below the possible range that merges this way.
     */
    EXTRA_MERGED,

    /** Too long for its neighbours without being a multiple: replaced by the local median. */
    LONG_REPLACED,

    /** Too short for its neighbours without a matching partner: replaced by the local median. */
    SHORT_REPLACED,

    /** Outside the possible range: removed, and the segment ends here. */
    REMOVED_IMPOSSIBLE,

    /** Received without skin contact: not analysed. */
    NO_CONTACT,

    /** In a segment too short to judge: not analysed, but counted as an artefact. */
    SHORT_SEGMENT,

    /** Received while paused or interrupted: not analysed. */
    INACTIVE,
    ;

    val isCorrection: Boolean
        get() = this == MISSED_SPLIT || this == EXTRA_MERGED || this == LONG_REPLACED || this == SHORT_REPLACED || this == REMOVED_IMPOSSIBLE
}

/** A received interval: when its beat was received, its length in ms (exact, not rounded) and its fate. */
data class RawBeat(val timeMs: Long, val rrMs: Double, val status: RawStatus, val segment: Int)

/** An interval of the corrected (NN) series; [source] is [RawStatus.KEPT] or the correction that produced it. */
data class NnBeat(val timeMs: Long, val nnMs: Double, val source: RawStatus) {
    val corrected: Boolean get() = source != RawStatus.KEPT
}

/** An uninterrupted stretch of analysed beats. */
class Segment(val index: Int, val beats: List<NnBeat>) {
    val startMs: Long get() = beats.first().timeMs - beats.first().nnMs.roundToLong()
    val endMs: Long get() = beats.last().timeMs

    /** Covered time: the sum of the corrected intervals. */
    val durationMs: Double get() = beats.sumOf { it.nnMs }
}

class RrCorrection(
    val params: RrCorrectionParams,
    /** Every received interval in time order, including those not analysed. */
    val raw: List<RawBeat>,
    /** Analysed segments only (at least [RrCorrectionParams.minSegmentBeats] intervals each). */
    val segments: List<Segment>,
    /**
     * Intervals of a too-short stretch at the very end of the input, which a live view may still see growing
     * (part of [shortSegmentRawCount]).
     */
    val trailingShortRawCount: Int = 0,
) {
    /** Received intervals that took part in the analysis: those in analysed segments plus removed impossible values. */
    val analysedRawCount: Int = raw.count { it.status == RawStatus.KEPT || it.status.isCorrection }

    fun count(status: RawStatus): Int = raw.count { it.status == status }

    /** Received intervals that were changed or removed. */
    val correctedRawCount: Int = raw.count { it.status.isCorrection }

    /** Received intervals in segments too short to judge. */
    val shortSegmentRawCount: Int = raw.count { it.status == RawStatus.SHORT_SEGMENT }

    /** Intervals the artefact share is taken of: the analysed ones plus those in segments too short to judge. */
    val consideredRawCount: Int = analysedRawCount + shortSegmentRawCount

    /** Changed, removed or not judgeable (too short a segment) intervals: the artefact share's numerator. */
    val artifactRawCount: Int = correctedRawCount + shortSegmentRawCount

    /**
     * [artifactRawCount] as a percentage of [consideredRawCount]; null if nothing was considered. Without
     * analysed intervals at all (only short segments) it is 100 %.
     */
    val artifactPercent: Double? = if (consideredRawCount == 0) null else 100.0 * artifactRawCount / consideredRawCount

    val validMs: Double get() = segments.sumOf { it.durationMs }
    val longestSegmentMs: Double get() = segments.maxOfOrNull { it.durationMs } ?: 0.0

    /** Time covered by segments too short to judge. */
    val excludedShortMs: Double get() = raw.filter { it.status == RawStatus.SHORT_SEGMENT }.sumOf { it.rrMs }
}

/** 1/1024 s to milliseconds, without rounding. */
fun rr1024ToMs(raw: Int): Double = raw * 1000.0 / 1024.0

fun correctRr(input: RrInput, params: RrCorrectionParams = RrCorrectionParams()): RrCorrection {
    val raw = mutableListOf<RawBeat>()
    val segments = mutableListOf<Segment>()
    // Candidate segment being built: indices into raw.
    var current = mutableListOf<Int>()
    var lastReceiptMs: Long? = null
    var lastSpan: Int? = null
    var segmentCounter = 0

    var lastShortRun = 0

    fun closeRun(units: List<IntArray>) {
        if (units.isEmpty()) return
        lastShortRun = 0
        if (units.sumOf { it.size } < params.minSegmentBeats) {
            lastShortRun = units.sumOf { it.size }
            units.forEach { u -> u.forEach { raw[it] = raw[it].copy(status = RawStatus.SHORT_SEGMENT, segment = -1) } }
        } else {
            val index = segmentCounter++
            segments += classify(index, units, raw, params)
        }
    }

    fun close() {
        if (current.isNotEmpty()) {
            // Values below the floor: merged with a neighbour if that fits (extra beat), otherwise removed, which
            // ends the segment there.
            var run = mutableListOf<IntArray>()
            for (unit in mergeBelowFloor(current, raw, params)) {
                if (unit.size == 1 && raw[unit[0]].rrMs < params.minRrMs) {
                    closeRun(run)
                    run = mutableListOf()
                    raw[unit[0]] = raw[unit[0]].copy(status = RawStatus.REMOVED_IMPOSSIBLE, segment = -1)
                } else {
                    run += unit
                }
            }
            closeRun(run)
        }
        current = mutableListOf()
        lastReceiptMs = null
    }

    val spans = input.active
    for (n in input.notifications.sortedBy { it.utcMs }) {
        if (n.contact == false) close()
        if (n.rr1024.isEmpty()) continue
        val ms = DoubleArray(n.rr1024.size) { rr1024ToMs(n.rr1024[it]) }
        val times = LongArray(ms.size)
        var after = 0.0
        for (j in ms.indices.reversed()) {
            times[j] = n.utcMs - after.roundToLong()
            after += ms[j]
        }
        val spanIndex = spans?.indexOfFirst { n.utcMs in it }
        if (spanIndex == -1) {
            close()
            ms.indices.forEach { raw += RawBeat(times[it], ms[it], RawStatus.INACTIVE, -1) }
            continue
        }
        if (n.contact == false) {
            ms.indices.forEach { raw += RawBeat(times[it], ms[it], RawStatus.NO_CONTACT, -1) }
            continue
        }
        val previous = lastReceiptMs
        if (spanIndex != lastSpan || (previous != null && n.utcMs - previous - ms.sum() > params.gapToleranceMs)) close()
        lastSpan = spanIndex
        for (j in ms.indices) {
            if (ms[j] > params.maxRrMs) {
                close()
                raw += RawBeat(times[j], ms[j], RawStatus.REMOVED_IMPOSSIBLE, -1)
            } else {
                // Values below the floor stay in the candidate for now; close() merges or removes them.
                current += raw.size
                raw += RawBeat(times[j], ms[j], RawStatus.KEPT, -1)
            }
        }
        lastReceiptMs = n.utcMs
    }
    val hasOpenRun = current.isNotEmpty()
    close()
    val trailing = if (hasOpenRun && raw.lastOrNull()?.status == RawStatus.SHORT_SEGMENT) lastShortRun else 0
    return RrCorrection(params, raw, segments, trailing)
}

/**
 * Groups the candidate [members] into units: single intervals, and pairs where an interval below
 * [RrCorrectionParams.minRrMs] is merged with its previous or next interval because their sum lies within
 * [RrCorrectionParams.relativeThreshold] of the median of up to [RrCorrectionParams.medianHalfWindow] plausible
 * intervals on each side (the closer fit wins; the next one on a tie). A value below the floor that fits no
 * neighbour stays a single unit and is removed by the caller.
 */
internal fun mergeBelowFloor(members: List<Int>, raw: List<RawBeat>, p: RrCorrectionParams): List<IntArray> {
    val rr = DoubleArray(members.size) { raw[members[it]].rrMs }
    val low = BooleanArray(rr.size) { rr[it] < p.minRrMs }
    if (low.none { it }) return members.map { intArrayOf(it) }
    val units = mutableListOf<IntArray>()
    var i = 0
    while (i < rr.size) {
        if (!low[i]) {
            // A plausible interval followed by a low one may be claimed by it below; look ahead.
            if (i + 1 < rr.size && low[i + 1] && pairFits(rr, low, i + 1, i, p) && !nextFitsBetter(rr, low, i + 1, p)) {
                units += intArrayOf(members[i], members[i + 1])
                i += 2
            } else {
                units += intArrayOf(members[i])
                i++
            }
            continue
        }
        // Two values below the floor can be the halves of one interval (an extra beat at a high heart rate, for
        // example 400 ms arriving as 200 + 200); they are paired unless the second fits its next neighbour better.
        if (i + 1 < rr.size && pairFits(rr, low, i, i + 1, p) && !(low[i + 1] && nextFitsStrictlyBetter(rr, low, i + 1, p))) {
            units += intArrayOf(members[i], members[i + 1])
            i += 2
        } else {
            units += intArrayOf(members[i])
            i++
        }
    }
    return units
}

/** Whether the low value at [i] merged with [partner] is within the threshold of the plausible local median. */
private fun pairFits(rr: DoubleArray, low: BooleanArray, i: Int, partner: Int, p: RrCorrectionParams): Boolean {
    val sum = rr[i] + rr[partner]
    if (rr[i] <= 0 || rr[partner] <= 0 || sum !in p.minRrMs..p.maxRrMs) return false
    val med = plausibleMedian(rr, low, i, p.medianHalfWindow) ?: return false
    return abs(sum - med) <= p.relativeThreshold * med
}

/** For the low value at [i]: whether merging with the next interval fits at least as well as with the previous. */
private fun nextFitsBetter(rr: DoubleArray, low: BooleanArray, i: Int, p: RrCorrectionParams): Boolean {
    if (i + 1 >= rr.size || !pairFits(rr, low, i, i + 1, p)) return false
    val med = plausibleMedian(rr, low, i, p.medianHalfWindow) ?: return false
    return abs(rr[i] + rr[i + 1] - med) <= abs(rr[i] + rr[i - 1] - med)
}

/** For the low value at [i]: whether merging with the next interval fits strictly better than with the previous. */
private fun nextFitsStrictlyBetter(rr: DoubleArray, low: BooleanArray, i: Int, p: RrCorrectionParams): Boolean {
    if (i + 1 >= rr.size || !pairFits(rr, low, i, i + 1, p)) return false
    val med = plausibleMedian(rr, low, i, p.medianHalfWindow) ?: return false
    return abs(rr[i] + rr[i + 1] - med) < abs(rr[i] + rr[i - 1] - med)
}

/** Median of up to [half] values on each side of [i] that are not below the floor; null without any. */
private fun plausibleMedian(rr: DoubleArray, low: BooleanArray, i: Int, half: Int): Double? {
    val window = mutableListOf<Double>()
    var j = i - 1
    while (j >= 0 && window.size < half) {
        if (!low[j]) window += rr[j]
        j--
    }
    val before = window.size
    j = i + 1
    while (j < rr.size && window.size - before < half) {
        if (!low[j]) window += rr[j]
        j++
    }
    if (window.isEmpty()) return null
    window.sort()
    val mid = window.size / 2
    return if (window.size % 2 == 1) window[mid] else (window[mid - 1] + window[mid]) / 2
}

/**
 * Classifies and corrects one candidate segment of [units] (single intervals, or pairs already merged as an
 * extra beat by [mergeBelowFloor]); updates the statuses in [raw]. Version 3: the beat classification of
 * Lipponen & Tarvainen (2019), with the thresholds floored as described at [RrCorrectionParams].
 */
private fun classify(index: Int, units: List<IntArray>, raw: MutableList<RawBeat>, p: RrCorrectionParams): Segment {
    val members = units.map { it.last() }
    val rr = DoubleArray(units.size) { k -> units[k].sumOf { raw[it].rrMs } }
    val kinds = classifyBeats(rr, p, BooleanArray(units.size) { units[it].size == 2 })
    val out = mutableListOf<NnBeat>()
    fun mark(i: Int, status: RawStatus) {
        units[i].forEach { raw[it] = raw[it].copy(status = status, segment = index) }
    }
    var i = 0
    while (i < rr.size) {
        val time = raw[members[i]].timeMs
        if (units[i].size == 2) {
            mark(i, RawStatus.EXTRA_MERGED)
            out += NnBeat(time, rr[i], RawStatus.EXTRA_MERGED)
            i++
            continue
        }
        when (val kind = kinds[i]) {
            BeatKind.NORMAL -> {
                mark(i, RawStatus.KEPT)
                out += NnBeat(time, rr[i], RawStatus.KEPT)
            }
            BeatKind.EXTRA -> {
                mark(i, RawStatus.EXTRA_MERGED)
                mark(i + 1, RawStatus.EXTRA_MERGED)
                out += NnBeat(raw[members[i + 1]].timeMs, rr[i] + rr[i + 1], RawStatus.EXTRA_MERGED)
                i++
            }
            BeatKind.MISSED_2, BeatKind.MISSED_3 -> {
                val k = if (kind == BeatKind.MISSED_2) 2 else 3
                mark(i, RawStatus.MISSED_SPLIT)
                val part = rr[i] / k
                for (m in 0 until k) out += NnBeat(time - (part * (k - 1 - m)).roundToLong(), part, RawStatus.MISSED_SPLIT)
            }
            BeatKind.LONG, BeatKind.SHORT -> {
                val status = if (kind == BeatKind.LONG) RawStatus.LONG_REPLACED else RawStatus.SHORT_REPLACED
                mark(i, status)
                out += NnBeat(time, localMedian(rr, i, p.medianHalfWindow), status)
            }
        }
        i++
    }
    return Segment(index, out)
}

/** What [classifyBeats] found an interval to be. */
internal enum class BeatKind { NORMAL, MISSED_2, MISSED_3, EXTRA, LONG, SHORT }

/**
 * The beat classification of Lipponen & Tarvainen (2019) on one uninterrupted series [rr] (ms). Returns one
 * kind per interval; an [BeatKind.EXTRA] at i means i and i + 1 belong together (i + 1 is then [BeatKind.NORMAL]).
 *
 * - dRR[i] = rr[i] − rr[i−1] (dRR[0] = rr[0] − medRR[0]); th1[i] = max(alpha × QD of |dRR| over
 *   [RrCorrectionParams.thresholdWindow] intervals centred on i, [RrCorrectionParams.minBeatChange] × medRR[i]).
 * - medRR[i] = median of [RrCorrectionParams.medianWindow] intervals centred on i (itself included);
 *   mRR[i] = rr[i] − medRR[i], doubled when negative; th2[i] likewise from |mRR| with the floor
 *   [RrCorrectionParams.minMedianDeviation] × medRR[i].
 * - An interval is normal unless |dRR[i]| > th1[i]. Then it is ectopic (short-long or long-short pattern) if
 *   S12 crosses the line −c1·S11 ∓ c2 (for a compensatory pause, the short interval before it is corrected too);
 *   otherwise a long beat (dRR up, the next two down), a short beat (dRR down,
 *   the next two up) or |mRR| > 3·th2 marks it as an artefact, which is a missed beat if rr/k lies within th2 of
 *   medRR (k = 2 or 3), an extra beat if it is short and rr[i] + rr[i+1] lies within th2 of medRR, and otherwise
 *   long or short (replaced).
 *
 * If the interval before i was judged an artefact, i's change is taken from that interval's corrected value
 * instead (otherwise the normal beat after a compensatory pause, whose change is the pause's echo, can itself be
 * judged ectopic). Further additions to the published method: a premature beat is corrected with its pause and a
 * late beat (long-short) with its long interval; see the method sheet. Window ends are truncated; dRR beyond the
 * series counts as 0.
 */
private fun classifyBeats(rr: DoubleArray, p: RrCorrectionParams, merged: BooleanArray): Array<BeatKind> {
    val n = rr.size
    val kinds = Array(n) { BeatKind.NORMAL }
    if (n < 2) return kinds
    val medRr = DoubleArray(n) { centredMedian(rr, it, p.medianWindow / 2) }
    val dRr = DoubleArray(n) { if (it == 0) rr[0] - medRr[0] else rr[it] - rr[it - 1] }
    val th1 = threshold(dRr, medRr, p.minBeatChange, p)
    val d = DoubleArray(n) { dRr[it] / th1[it] }
    val mRr = DoubleArray(n) { (rr[it] - medRr[it]).let { v -> if (v < 0) 2 * v else v } }
    val th2 = threshold(mRr, medRr, p.minMedianDeviation, p)
    fun dAt(j: Int) = if (j in 0..<n) d[j] else 0.0
    // The corrected value of the interval before i, if it was an artefact: i's change is measured from it, so the
    // beat after an artefact (for example after a compensatory pause) is not judged against the artefact.
    var correctedPrevious: Double? = null
    // A short (premature) beat at i whose next interval is long and makes up two normal beats with it: that is its
    // compensatory pause, corrected with it. Measured from the corrected premature beat, the pause can otherwise stay
    // just below the floor (at 400 ms, a beat 20 % early is followed by a pause only 20 % above the median).
    fun takesPauseAlong(i: Int) = i + 1 < n && !merged[i + 1] && rr[i + 1] > medRr[i + 1] &&
        abs(rr[i] + rr[i + 1] - 2 * medRr[i]) < th2[i]
    var i = 0
    while (i < n) {
        val di = correctedPrevious?.let { (rr[i] - it) / th1[i] } ?: d[i]
        correctedPrevious = null
        if (merged[i] || abs(di) <= 1) {
            i++
            continue
        }
        val s12 = if (di > 0) maxOf(dAt(i - 1), dAt(i + 1)) else minOf(dAt(i - 1), dAt(i + 1))
        val ectopic = (di > 1 && s12 < -p.c1 * di - p.c2) || (di < -1 && s12 > -p.c1 * di + p.c2)
        if (ectopic) {
            // A compensatory pause (up, with both neighbours down): the short interval before it is the premature
            // beat; it is corrected too unless already classified (or the second part of an extra beat). Mirrored:
            // a drop after a long interval corrects the long one too if the two together make up two normal beats
            // better than the drop and the next interval do (one beat detected late: long-short, not a premature
            // beat followed by its pause).
            if (i >= 1 && !merged[i - 1] && kinds[i - 1] == BeatKind.NORMAL && (i < 2 || kinds[i - 2] != BeatKind.EXTRA)) {
                if (di > 0 && rr[i - 1] < medRr[i - 1]) kinds[i - 1] = BeatKind.SHORT
                if (di < 0 && rr[i - 1] > medRr[i - 1] &&
                    abs(rr[i - 1] + rr[i] - 2 * medRr[i]) < (if (i + 1 < n) abs(rr[i] + rr[i + 1] - 2 * medRr[i]) else Double.MAX_VALUE)
                ) {
                    kinds[i - 1] = BeatKind.LONG
                }
            }
            kinds[i] = if (rr[i] > medRr[i]) BeatKind.LONG else BeatKind.SHORT
            correctedPrevious = localMedian(rr, i, p.medianHalfWindow)
            if (kinds[i] == BeatKind.SHORT && takesPauseAlong(i)) {
                kinds[i + 1] = BeatKind.LONG
                correctedPrevious = localMedian(rr, i + 1, p.medianHalfWindow)
                i++
            }
            i++
            continue
        }
        val s22 = if (di >= 0) minOf(dAt(i + 1), dAt(i + 2)) else maxOf(dAt(i + 1), dAt(i + 2))
        val long = di > 1 && s22 < -1
        val short = di < -1 && s22 > 1
        val farFromMedian = abs(mRr[i] / th2[i]) > 3
        if (!long && !short && !farFromMedian) {
            i++
            continue
        }
        val k = (rr[i] / medRr[i]).roundToInt()
        when {
            short && i + 1 < n && !merged[i + 1] && rr[i] + rr[i + 1] in p.minRrMs..p.maxRrMs &&
                abs(rr[i] + rr[i + 1] - medRr[i]) < th2[i] -> {
                kinds[i] = BeatKind.EXTRA
                correctedPrevious = rr[i] + rr[i + 1]
                i += 2
                continue
            }
            rr[i] > medRr[i] && k in 2..3 && rr[i] / k in p.minRrMs..p.maxRrMs && abs(rr[i] / k - medRr[i]) < th2[i] -> {
                kinds[i] = if (k == 2) BeatKind.MISSED_2 else BeatKind.MISSED_3
                correctedPrevious = rr[i] / k
            }
            else -> {
                kinds[i] = if (rr[i] > medRr[i]) BeatKind.LONG else BeatKind.SHORT
                correctedPrevious = localMedian(rr, i, p.medianHalfWindow)
                if (kinds[i] == BeatKind.SHORT && takesPauseAlong(i)) {
                    kinds[i + 1] = BeatKind.LONG
                    correctedPrevious = localMedian(rr, i + 1, p.medianHalfWindow)
                    i++
                }
            }
        }
        i++
    }
    return kinds
}

/** alpha × quartile deviation of |[x]| over a centred window, floored at [floor] × [medRr]. */
private fun threshold(x: DoubleArray, medRr: DoubleArray, floor: Double, p: RrCorrectionParams): DoubleArray {
    val half = p.thresholdWindow / 2
    val abs = DoubleArray(x.size) { abs(x[it]) }
    return DoubleArray(x.size) { i ->
        val w = abs.copyOfRange(maxOf(0, i - half), minOf(x.size, i + half + 1))
        w.sort()
        maxOf(p.alpha * (quantile(w, 0.75) - quantile(w, 0.25)) / 2, floor * medRr[i])
    }
}

/** Quantile of sorted [s] with linear interpolation between order statistics (as numpy / pandas by default). */
internal fun quantile(s: DoubleArray, q: Double): Double {
    if (s.size == 1) return s[0]
    val h = (s.size - 1) * q
    val lo = h.toInt()
    val hi = minOf(lo + 1, s.lastIndex)
    return s[lo] + (s[hi] - s[lo]) * (h - lo)
}

/** Median of up to [half] values on each side of [i], [i] itself included. */
private fun centredMedian(values: DoubleArray, i: Int, half: Int): Double {
    val w = values.copyOfRange(maxOf(0, i - half), minOf(values.size, i + half + 1))
    w.sort()
    val mid = w.size / 2
    return if (w.size % 2 == 1) w[mid] else (w[mid - 1] + w[mid]) / 2
}

/** Median of up to [half] values on each side of [i], excluding [i] itself. */
internal fun localMedian(values: DoubleArray, i: Int, half: Int): Double {
    val from = maxOf(0, i - half)
    val to = minOf(values.lastIndex, i + half)
    val window = DoubleArray(to - from) // excludes i
    var k = 0
    for (j in from..to) if (j != i) window[k++] = values[j]
    if (window.isEmpty()) return values[i]
    window.sort()
    val mid = window.size / 2
    return if (window.size % 2 == 1) window[mid] else (window[mid - 1] + window[mid]) / 2
}
