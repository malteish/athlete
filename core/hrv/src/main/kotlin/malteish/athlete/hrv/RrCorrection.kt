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
 * 3. Within a segment, each interval is compared with the median of up to [RrCorrectionParams.medianHalfWindow]
 *    intervals on each side (itself excluded). Within [RrCorrectionParams.relativeThreshold] of that median it is
 *    kept. Otherwise it is classified and corrected:
 *    - long, and close to 2× or 3× the median: a missed beat; split into equal parts;
 *    - short, and together with the next interval close to the median: an extra beat; the two are merged;
 *    - otherwise (for example an ectopic beat and its compensatory pause): replaced by the local median.
 * 4. Segments with fewer than [RrCorrectionParams.minSegmentBeats] intervals are too short to judge and are
 *    excluded.
 */
data class RrCorrectionParams(
    val minRrMs: Double = 300.0,
    val maxRrMs: Double = 3000.0,
    val gapToleranceMs: Long = 2_000,
    val medianHalfWindow: Int = 5,
    val relativeThreshold: Double = 0.20,
    val minSegmentBeats: Int = 20,
) {
    companion object {
        /** Bump whenever a default above or the rules in [correctRr] change. */
        const val VERSION = 1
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

    /** Short, and together with the next one about the local median: merged (a beat too many was detected). */
    EXTRA_MERGED,

    /** Too long for its neighbours without being a multiple: replaced by the local median. */
    LONG_REPLACED,

    /** Too short for its neighbours without a matching partner: replaced by the local median. */
    SHORT_REPLACED,

    /** Outside the possible range: removed, and the segment ends here. */
    REMOVED_IMPOSSIBLE,

    /** Received without skin contact: not analysed. */
    NO_CONTACT,

    /** In a segment too short to judge: not analysed. */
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
) {
    /** Received intervals that took part in the analysis: those in analysed segments plus removed impossible values. */
    val analysedRawCount: Int = raw.count { it.status == RawStatus.KEPT || it.status.isCorrection }

    fun count(status: RawStatus): Int = raw.count { it.status == status }

    /** Received intervals that were changed or removed. */
    val correctedRawCount: Int = raw.count { it.status.isCorrection }

    /** Changed or removed intervals as a percentage of the analysed ones; null without analysed intervals. */
    val artifactPercent: Double? = if (analysedRawCount == 0) null else 100.0 * correctedRawCount / analysedRawCount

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

    fun close() {
        if (current.isEmpty()) return
        if (current.size < params.minSegmentBeats) {
            current.forEach { raw[it] = raw[it].copy(status = RawStatus.SHORT_SEGMENT, segment = -1) }
        } else {
            val index = segmentCounter++
            segments += classify(index, current, raw, params)
        }
        current = mutableListOf()
        lastReceiptMs = null
    }

    val spans = input.active
    for (n in input.notifications.sortedBy { it.utcMs }) {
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
            close()
            ms.indices.forEach { raw += RawBeat(times[it], ms[it], RawStatus.NO_CONTACT, -1) }
            continue
        }
        val previous = lastReceiptMs
        if (spanIndex != lastSpan || (previous != null && n.utcMs - previous - ms.sum() > params.gapToleranceMs)) close()
        lastSpan = spanIndex
        for (j in ms.indices) {
            if (ms[j] < params.minRrMs || ms[j] > params.maxRrMs) {
                close()
                raw += RawBeat(times[j], ms[j], RawStatus.REMOVED_IMPOSSIBLE, -1)
            } else {
                current += raw.size
                raw += RawBeat(times[j], ms[j], RawStatus.KEPT, -1)
            }
        }
        lastReceiptMs = n.utcMs
    }
    close()
    return RrCorrection(params, raw, segments)
}

/** Classifies and corrects one candidate segment; updates the statuses in [raw]. */
private fun classify(index: Int, members: List<Int>, raw: MutableList<RawBeat>, p: RrCorrectionParams): Segment {
    val rr = DoubleArray(members.size) { raw[members[it]].rrMs }
    val out = mutableListOf<NnBeat>()
    fun mark(i: Int, status: RawStatus) {
        raw[members[i]] = raw[members[i]].copy(status = status, segment = index)
    }
    var i = 0
    while (i < rr.size) {
        val time = raw[members[i]].timeMs
        val med = localMedian(rr, i, p.medianHalfWindow)
        val tolerance = p.relativeThreshold * med
        if (abs(rr[i] - med) <= tolerance) {
            mark(i, RawStatus.KEPT)
            out += NnBeat(time, rr[i], RawStatus.KEPT)
            i++
            continue
        }
        if (rr[i] > med) {
            val k = (rr[i] / med).roundToInt()
            if (k in 2..3 && abs(rr[i] / k - med) <= tolerance) {
                mark(i, RawStatus.MISSED_SPLIT)
                val part = rr[i] / k
                for (m in 0 until k) out += NnBeat(time - (part * (k - 1 - m)).roundToLong(), part, RawStatus.MISSED_SPLIT)
            } else {
                mark(i, RawStatus.LONG_REPLACED)
                out += NnBeat(time, med, RawStatus.LONG_REPLACED)
            }
            i++
        } else {
            if (i + 1 < rr.size && abs(rr[i] + rr[i + 1] - med) <= tolerance) {
                mark(i, RawStatus.EXTRA_MERGED)
                mark(i + 1, RawStatus.EXTRA_MERGED)
                out += NnBeat(raw[members[i + 1]].timeMs, rr[i] + rr[i + 1], RawStatus.EXTRA_MERGED)
                i += 2
            } else {
                mark(i, RawStatus.SHORT_REPLACED)
                out += NnBeat(time, med, RawStatus.SHORT_REPLACED)
                i++
            }
        }
    }
    return Segment(index, out)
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
