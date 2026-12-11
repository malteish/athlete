package malteish.athlete.training

import malteish.athlete.recording.Fix
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval

/*
 * Speed at similar heart rate across sessions (spec 3.9: "Tempo bei ähnlicher Herzfrequenz unter vergleichbaren
 * Bedingungen ersetzt die passive VO2max-Schätzung als direkt beobachtbare Verlaufsgröße"). Method sheet
 * docs/methods/speed-at-similar-hr.md. Each session gives the speed of its one-minute blocks whose mean heart rate
 * lies in one chosen band; nothing is estimated, extrapolated or rated.
 */

object SimilarHrParams {
    const val VERSION = 1

    /** The first minutes of active time are left out (warm-up, heart rate still rising); same as speed per HR. */
    const val WARM_UP_MS = EfficiencyParams.WARM_UP_MS

    /** Blocks of this length are kept or left out as a whole. */
    const val BLOCK_MS = 60_000L

    /** Compare the speeds of four equal quarters of each minute. */
    const val STEADY_WINDOW_MS = BLOCK_MS / 4
    const val MAX_SPEED_CV = EfficiencyParams.MAX_SPEED_CV

    /** Valid heart rate must cover at least this share of a block. */
    const val MIN_HR_COVERAGE = 0.9

    /** A block below this speed counts as standing and is left out. */
    const val MIN_SPEED_MPS = EfficiencyParams.MIN_SPEED_MPS

    /** Two fixes further apart than this break the track; a block with such a break is left out. */
    const val MAX_FIX_GAP_MS = EfficiencyParams.MAX_FIX_GAP_MS

    /** A session needs at least this much time in the band to give a value. */
    const val MIN_TIME_MS = 5 * 60_000L

    /** The band is the chosen heart rate ± this many bpm (product convention). */
    const val HALF_WIDTH_BPM = 5

    /** Band centres the screen accepts, bpm. */
    val CENTRE_RANGE = 80..210
}

/** Heart-rate band, both ends inclusive, in bpm. */
data class HrBand(val lowBpm: Int, val highBpm: Int) {
    operator fun contains(bpm: Double): Boolean = bpm >= lowBpm && bpm <= highBpm

    companion object {
        fun around(centreBpm: Int, halfWidth: Int = SimilarHrParams.HALF_WIDTH_BPM) = HrBand(centreBpm - halfWidth, centreBpm + halfWidth)
    }
}

/** Why a block was left out; counted per session so the view can say what was excluded. */
enum class BlockOutcome { IN_BAND, OUT_OF_BAND, TOO_LITTLE_HR, GPS_GAP, STANDING, NOT_STEADY }

enum class SimilarHrProblem { NO_TRACK, TOO_LITTLE_TIME }

sealed interface SimilarHrResult {
    /** Blocks counted per outcome (warm-up and partial blocks at the end of an interval are not counted at all). */
    val blocks: Map<BlockOutcome, Int>

    data class Ok(val timeMs: Long, val distanceM: Double, val meanHr: Double, override val blocks: Map<BlockOutcome, Int>) : SimilarHrResult {
        val speedMPerMin: Double get() = distanceM / (timeMs / 60_000.0)

        /** Seconds per kilometre. */
        val paceSPerKm: Double get() = 60_000.0 / speedMPerMin
    }

    data class NotAvailable(val problem: SimilarHrProblem, val timeInBandMs: Long, override val blocks: Map<BlockOutcome, Int>) : SimilarHrResult
}

object SimilarHr {
    /**
     * One session: active time after the first [SimilarHrParams.WARM_UP_MS] of active time is cut into one-minute
     * blocks from the start of each active interval, or from its first fix when that comes up to 15 s later (a partial block at the end of an interval is dropped). A block
     * counts when valid heart rate covers ≥ 90 % of it, its time-weighted mean heart rate lies in [band], the track
     * covers it without a break over 15 s and the speed is steady and at least 0.5 m/s. The session's value is the
     * distance of the counted blocks over their time; it needs at least [SimilarHrParams.MIN_TIME_MS].
     */
    fun session(points: List<HrPoint>, active: List<Interval>, segments: List<List<Fix>>, band: HrBand): SimilarHrResult {
        val counts = sortedMapOf<BlockOutcome, Int>()
        if (segments.all { it.isEmpty() }) return SimilarHrResult.NotAvailable(SimilarHrProblem.NO_TRACK, 0, counts)
        val gap = SimilarHrParams.MAX_FIX_GAP_MS
        var time = 0L
        var distance = 0.0
        var hrWeighted = 0.0
        var hrCovered = 0L
        var activeBefore = 0L
        for (iv in active.sortedBy { it.startMs }) {
            val warmLeft = (SimilarHrParams.WARM_UP_MS - activeBefore).coerceAtLeast(0)
            activeBefore += iv.lengthMs
            val inside = points.filter { it.utcMs in iv.startMs..iv.endMs && it.valid }
            // The track filter starts a new segment after a pause, so no fix lies at or before a resume: blocks then
            // start at the first fix, if it comes within the gap limit.
            val trackStart = segments.asSequence().flatten().map { it.utcMs }.filter { it in iv.startMs..iv.startMs + gap }.minOrNull()
            var t = maxOf(iv.startMs + warmLeft, trackStart ?: iv.startMs)
            while (t + SimilarHrParams.BLOCK_MS <= iv.endMs) {
                val end = t + SimilarHrParams.BLOCK_MS
                val hr = HrMeans.timeWeighted(inside.filter { it.utcMs in (t - ZoneParams.MAX_SPACING_MS)..(end + ZoneParams.MAX_SPACING_MS) }, t, end)
                val fixes = segments.asSequence()
                    .filter { it.isNotEmpty() && it.first().utcMs <= t && it.last().utcMs >= end }
                    .map { s -> s.filter { it.utcMs in maxOf(iv.startMs, t - gap)..minOf(iv.endMs, end + gap) } }
                    .firstOrNull { it.size >= 2 && it.first().utcMs <= t && it.last().utcMs >= end && it.zipWithNext().none { (a, b) -> b.utcMs - a.utcMs > gap && a.utcMs < end && b.utcMs > t } }
                val blockDistance = fixes?.let { Efficiency.distance(it, t, end) } ?: 0.0
                val outcome = blockOutcome(hr, fixes, blockDistance, t, band)
                counts[outcome] = (counts[outcome] ?: 0) + 1
                if (outcome == BlockOutcome.IN_BAND) {
                    time += SimilarHrParams.BLOCK_MS
                    distance += blockDistance
                    hrWeighted += hr!!.mean * hr.coveredMs
                    hrCovered += hr.coveredMs
                }
                t = end
            }
        }
        if (time < SimilarHrParams.MIN_TIME_MS) return SimilarHrResult.NotAvailable(SimilarHrProblem.TOO_LITTLE_TIME, time, counts)
        return SimilarHrResult.Ok(time, distance, hrWeighted / hrCovered, counts)
    }

    private fun blockOutcome(hr: HrMean?, fixes: List<Fix>?, distance: Double, start: Long, band: HrBand): BlockOutcome {
        if (hr == null || hr.coverage < SimilarHrParams.MIN_HR_COVERAGE) return BlockOutcome.TOO_LITTLE_HR
        if (fixes == null) return BlockOutcome.GPS_GAP
        if (distance / (SimilarHrParams.BLOCK_MS / 1000.0) < SimilarHrParams.MIN_SPEED_MPS) return BlockOutcome.STANDING
        val window = SimilarHrParams.STEADY_WINDOW_MS
        val quarterDistances = List(4) { i -> Efficiency.distance(fixes, start + i * window, start + (i + 1) * window) }
        if (Efficiency.cv(quarterDistances) > SimilarHrParams.MAX_SPEED_CV) return BlockOutcome.NOT_STEADY
        return if (hr.mean in band) BlockOutcome.IN_BAND else BlockOutcome.OUT_OF_BAND
    }
}

/** Cache key of one session's result: anything that changes the session or the method gives a new key. */
data class SimilarHrKey(val sessionId: String, val lastSeq: Long, val activeMs: Long?, val elapsedMs: Long?, val band: HrBand, val version: Int = SimilarHrParams.VERSION)
