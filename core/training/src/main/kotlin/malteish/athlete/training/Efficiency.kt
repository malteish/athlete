package malteish.athlete.training

import malteish.athlete.recording.Fix
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval
import malteish.athlete.recording.haversineM
import kotlin.math.sqrt

/*
 * Speed per heart rate and drift (spec 3.9, method sheet docs/methods/speed-per-hr-and-drift.md). Only for a steady
 * section, whose meaning is fixed in numbers below. No rating bands.
 */

object EfficiencyParams {
    const val VERSION = 1

    /** Warm-up excluded at the start of the active interval. */
    const val WARM_UP_MS = 10 * 60_000L

    /** The section must last at least this long after the warm-up. */
    const val MIN_SECTION_MS = 20 * 60_000L

    /** Length of the blocks whose speeds must be steady. */
    const val BLOCK_MS = 60_000L

    /** Coefficient of variation of the block speeds, at most (steady). */
    const val MAX_SPEED_CV = 0.10

    /** Mean speed of the section, at least (moving). */
    const val MIN_SPEED_MPS = 0.5

    /** Valid heart rate in each half, at least this share of its time. */
    const val MIN_HR_COVERAGE = 0.9

    /** Two fixes further apart than this break the distance (the track filter's gap). */
    const val MAX_FIX_GAP_MS = 15_000L
}

enum class EfficiencyProblem { NO_TRACK, TOO_SHORT, GPS_GAP, NOT_MOVING, NOT_STEADY, TOO_LITTLE_HR }

data class Half(val startMs: Long, val endMs: Long, val distanceM: Double, val meanHr: Double, val hrCoveredMs: Long) {
    val minutes: Double get() = (endMs - startMs) / 60_000.0
    val hrCoverage: Double get() = hrCoveredMs.toDouble() / (endMs - startMs)
    val speedMPerMin: Double get() = distanceM / minutes

    /** Speed divided by heart rate, in (m/min)/bpm, i.e. metres per heartbeat. */
    val quotient: Double get() = speedMPerMin / meanHr
}

sealed interface EfficiencyResult {
    data class Ok(val first: Half, val second: Half, val speedCv: Double) : EfficiencyResult {
        val startMs: Long get() = first.startMs
        val endMs: Long get() = second.endMs

        /** Quotient over the whole section. */
        val quotient: Double get() {
            val minutes = first.minutes + second.minutes
            val hr = (first.meanHr * first.hrCoveredMs + second.meanHr * second.hrCoveredMs) /
                (first.hrCoveredMs + second.hrCoveredMs)
            return (first.distanceM + second.distanceM) / minutes / hr
        }

        /** 100 × (second / first − 1); negative: less speed per heartbeat in the second half. */
        val driftPercent: Double get() = 100 * (second.quotient / first.quotient - 1)
    }
    data class NotAvailable(val problem: EfficiencyProblem) : EfficiencyResult
}

object Efficiency {
    /**
     * The section is the longest active interval without its first [EfficiencyParams.WARM_UP_MS]. [fixes] are the
     * accepted track segments. The section must be covered by one segment. Track breaks are never bridged.
     */
    fun analyse(points: List<HrPoint>, active: List<Interval>, segments: List<List<Fix>>): EfficiencyResult {
        if (segments.all { it.isEmpty() }) return EfficiencyResult.NotAvailable(EfficiencyProblem.NO_TRACK)
        val interval = active.maxByOrNull { it.lengthMs } ?: return EfficiencyResult.NotAvailable(EfficiencyProblem.TOO_SHORT)
        val start = interval.startMs + EfficiencyParams.WARM_UP_MS
        val blocksAfterWarmUp = (interval.endMs - start) / EfficiencyParams.BLOCK_MS
        val end = start + blocksAfterWarmUp * EfficiencyParams.BLOCK_MS
        if (end - start < EfficiencyParams.MIN_SECTION_MS) return EfficiencyResult.NotAvailable(EfficiencyProblem.TOO_SHORT)
        val gap = EfficiencyParams.MAX_FIX_GAP_MS
        val fixes = segments.asSequence()
            .map { segment ->
                segment.filter { it.utcMs in maxOf(interval.startMs, start - gap)..minOf(interval.endMs, end + gap) }
                    .sortedBy { it.utcMs }
            }
            .firstOrNull { it.size >= 2 && it.first().utcMs - start <= gap && end - it.last().utcMs <= gap }
            ?: return EfficiencyResult.NotAvailable(EfficiencyProblem.GPS_GAP)
        if (fixes.zipWithNext().any { (a, b) -> b.utcMs - a.utcMs > gap }) {
            return EfficiencyResult.NotAvailable(EfficiencyProblem.GPS_GAP)
        }
        val total = distance(fixes, start, end)
        if (total / ((end - start) / 1000.0) < EfficiencyParams.MIN_SPEED_MPS) return EfficiencyResult.NotAvailable(EfficiencyProblem.NOT_MOVING)
        val blocks = generateSequence(start) { it + EfficiencyParams.BLOCK_MS }.takeWhile { it + EfficiencyParams.BLOCK_MS <= end }
            .map { distance(fixes, it, it + EfficiencyParams.BLOCK_MS) / (EfficiencyParams.BLOCK_MS / 1000.0) }.toList()
        val cv = cv(blocks)
        if (cv > EfficiencyParams.MAX_SPEED_CV) return EfficiencyResult.NotAvailable(EfficiencyProblem.NOT_STEADY)
        val mid = start + (end - start) / 2
        val activePoints = points.filter { it.utcMs in interval.startMs..interval.endMs }
        val first = half(activePoints, fixes, start, mid) ?: return EfficiencyResult.NotAvailable(EfficiencyProblem.TOO_LITTLE_HR)
        val second = half(activePoints, fixes, mid, end) ?: return EfficiencyResult.NotAvailable(EfficiencyProblem.TOO_LITTLE_HR)
        return EfficiencyResult.Ok(first, second, cv)
    }

    private fun half(points: List<HrPoint>, fixes: List<Fix>, start: Long, end: Long): Half? {
        val hr = HrMeans.timeWeighted(points, start, end) ?: return null
        if (hr.coverage < EfficiencyParams.MIN_HR_COVERAGE) return null
        return Half(start, end, distance(fixes, start, end), hr.mean, hr.coveredMs)
    }

    /**
     * Distance between [start] and [end]: consecutive fixes inside, plus the share of the pairs that straddle an edge
     * in proportion to time, so adjacent ranges add up to the whole.
     */
    internal fun distance(fixes: List<Fix>, start: Long, end: Long): Double {
        var sum = 0.0
        for ((a, b) in fixes.zipWithNext()) {
            if (b.utcMs <= start || a.utcMs >= end || b.utcMs <= a.utcMs) continue
            val from = maxOf(a.utcMs, start)
            val to = minOf(b.utcMs, end)
            sum += haversineM(a, b) * (to - from) / (b.utcMs - a.utcMs).toDouble()
        }
        return sum
    }

    internal fun cv(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val mean = values.average()
        if (mean <= 0) return Double.POSITIVE_INFINITY
        val sd = sqrt(values.sumOf { (it - mean) * (it - mean) } / (values.size - 1))
        return sd / mean
    }
}

data class HrMean(val mean: Double, val coveredMs: Long, val spanMs: Long) {
    val coverage: Double get() = coveredMs.toDouble() / spanMs
}

object HrMeans {
    /**
     * Time-weighted mean heart rate in [start, end): each valid value holds until the next valid value if that follows
     * within [maxSpacingMs], cut at the range edges. Null without any covered time.
     */
    fun timeWeighted(points: List<HrPoint>, start: Long, end: Long, maxSpacingMs: Long = ZoneParams.MAX_SPACING_MS): HrMean? {
        val valid = points.filter { it.valid }.sortedBy { it.utcMs }
        var weighted = 0.0
        var covered = 0L
        for ((p, q) in valid.zipWithNext()) {
            if (q.utcMs - p.utcMs > maxSpacingMs) continue
            val from = maxOf(p.utcMs, start)
            val to = minOf(q.utcMs, end)
            if (to <= from) continue
            weighted += p.bpm.toDouble() * (to - from)
            covered += to - from
        }
        if (covered == 0L) return null
        return HrMean(weighted / covered, covered, end - start)
    }
}
