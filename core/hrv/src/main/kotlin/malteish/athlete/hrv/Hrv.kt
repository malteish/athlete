package malteish.athlete.hrv

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Time-domain HRV from a corrected RR series, method version [HrvParams.VERSION] (sheet:
 * docs/methods/rr-correction-and-hrv.md).
 *
 * - RMSSD = sqrt(Σ (NN[i] − NN[i−1])² / number of differences), over the corrected series; differences are only
 *   taken between neighbours in the same segment.
 * - ln RMSSD = natural logarithm of RMSSD in ms.
 * - SDNN = sample standard deviation (n − 1) of all corrected intervals of all segments.
 * A figure is valid only if at most [HrvParams.maxArtifactPercent] of the analysed intervals were corrected (a
 * product convention, not a published limit) and at least [HrvParams.minValidMs] of corrected series remain.
 */
data class HrvParams(
    val maxArtifactPercent: Double = 5.0,
    val minValidMs: Long = 60_000,
    /** Length of the rolling RMSSD window. 60 s is the shortest window with good agreement to 5 min at rest. */
    val windowMs: Long = 60_000,
    val windowStepMs: Long = 10_000,
) {
    companion object {
        /** Bump whenever a default above or a formula in this file changes. */
        const val VERSION = 1
    }
}

enum class HrvValidity {
    VALID,

    /** No RR intervals at all, or none in a stretch long enough to judge (and no impossible values). */
    NO_RR,

    /** Less corrected series than [HrvParams.minValidMs]. */
    TOO_SHORT,

    /** More than [HrvParams.maxArtifactPercent] of the analysed intervals were corrected. */
    TOO_MANY_ARTIFACTS,
}

/** RMSSD of one rolling window, placed at the window's middle. Invalid windows carry no figure. */
data class RmssdWindow(
    val midMs: Long,
    val startMs: Long,
    val endMs: Long,
    val beatCount: Int,
    val correctedCount: Int,
    /** Null if the window has more than the allowed share of corrected intervals. */
    val rmssdMs: Double?,
) {
    val artifactPercent: Double get() = if (beatCount == 0) 0.0 else 100.0 * correctedCount / beatCount
}

class HrvResult(
    val correction: RrCorrection,
    val params: HrvParams,
    val validity: HrvValidity,
    /** Computed whenever there are differences, also when not [validity] VALID; show it only when valid. */
    val rmssdMs: Double?,
    val sdnnMs: Double?,
    val meanNnMs: Double?,
    val windows: List<RmssdWindow>,
) {
    val lnRmssd: Double? get() = rmssdMs?.takeIf { it > 0 }?.let { ln(it) }
    val isValid: Boolean get() = validity == HrvValidity.VALID
}

fun analyseHrv(input: RrInput, correctionParams: RrCorrectionParams = RrCorrectionParams(), params: HrvParams = HrvParams()): HrvResult =
    analyseHrv(correctRr(input, correctionParams), params)

fun analyseHrv(correction: RrCorrection, params: HrvParams = HrvParams()): HrvResult {
    var sumSq = 0.0
    var diffs = 0
    for (s in correction.segments) {
        for (i in 1 until s.beats.size) {
            val d = s.beats[i].nnMs - s.beats[i - 1].nnMs
            sumSq += d * d
            diffs++
        }
    }
    val all = correction.segments.flatMap { it.beats }.map { it.nnMs }
    val mean = if (all.isEmpty()) null else all.average()
    val sdnn = if (all.size < 2 || mean == null) null else sqrt(all.sumOf { (it - mean) * (it - mean) } / (all.size - 1))
    val artifacts = correction.artifactPercent
    val validity = when {
        // Nothing received, or nothing in a stretch long enough to judge.
        correction.raw.isEmpty() || artifacts == null || correction.analysedRawCount == 0 -> HrvValidity.NO_RR
        artifacts > params.maxArtifactPercent -> HrvValidity.TOO_MANY_ARTIFACTS
        correction.validMs < params.minValidMs || diffs == 0 -> HrvValidity.TOO_SHORT
        else -> HrvValidity.VALID
    }
    return HrvResult(
        correction = correction,
        params = params,
        validity = validity,
        rmssdMs = if (diffs == 0) null else sqrt(sumSq / diffs),
        sdnnMs = sdnn,
        meanNnMs = mean,
        windows = rollingRmssd(correction.segments, params),
    )
}

/**
 * RMSSD over windows of [HrvParams.windowMs], every [HrvParams.windowStepMs], each lying wholly inside one
 * segment. A window holds the beats whose time lies in [start, end); its differences are those between
 * consecutive beats both in the window.
 */
fun rollingRmssd(segments: List<Segment>, params: HrvParams = HrvParams()): List<RmssdWindow> {
    val result = mutableListOf<RmssdWindow>()
    for (s in segments) {
        val beats = s.beats
        val n = beats.size
        // prefixSq[k] = Σ squared differences of pairs (j−1, j) for j in 1..k; prefixC[k] = corrected beats in 0..k−1.
        val prefixSq = DoubleArray(n)
        for (j in 1 until n) {
            val d = beats[j].nnMs - beats[j - 1].nnMs
            prefixSq[j] = prefixSq[j - 1] + d * d
        }
        val prefixC = IntArray(n + 1)
        for (j in 0 until n) prefixC[j + 1] = prefixC[j] + if (beats[j].corrected) 1 else 0
        var start = s.startMs
        var a = 0
        var b = 0 // window holds beats a until b (exclusive)
        while (start + params.windowMs <= s.endMs + 1) {
            val end = start + params.windowMs
            while (a < n && beats[a].timeMs < start) a++
            if (b < a) b = a
            while (b < n && beats[b].timeMs < end) b++
            val count = b - a
            val corrected = prefixC[b] - prefixC[a]
            val pairs = count - 1
            val rmssd = if (pairs >= 1 && 100.0 * corrected / count <= params.maxArtifactPercent) {
                sqrt((prefixSq[b - 1] - prefixSq[a]) / pairs)
            } else {
                null
            }
            result += RmssdWindow(start + params.windowMs / 2, start, end, count, corrected, rmssd)
            start += params.windowStepMs
        }
    }
    return result
}
