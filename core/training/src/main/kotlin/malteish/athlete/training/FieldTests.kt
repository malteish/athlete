package malteish.athlete.training

import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Field tests (spec 3.9 "Tests", method sheet docs/methods/field-tests.md). Every test is voluntary and can be
 * cancelled; a cancelled test stores nothing. The measured performance (time, distance) is always given; estimates
 * are separate series per method. Only results that concern zones offer a zone change, never automatically.
 */

/** Stored by name; do not rename. */
enum class TestKind(val version: Int, val zoneOffer: ZoneOffer?) {
    HR_PEAK(1, ZoneOffer.MAXIMUM),
    TIME_TRIAL_30(1, ZoneOffer.THRESHOLD_2),
    TALK(1, ZoneOffer.THRESHOLD_1),
    ROCKPORT(1, null),
    COOPER(1, null),
    RUN_2400(1, null),
    CRITICAL_SPEED(1, null),
}

/** Which value of a zone set a result can replace, after the user confirms. */
enum class ZoneOffer { MAXIMUM, THRESHOLD_1, THRESHOLD_2 }

object FieldTestParams {
    /** Peak: highest mean of the valid values within a 5 s window ending at a value, with at least 3 values. */
    const val PEAK_WINDOW_MS = 5_000L
    const val PEAK_MIN_VALUES = 3

    /** 30-min time trial: the last 20 of 30 minutes, at least 90 % covered by valid heart rate. */
    const val TT_LENGTH_MS = 30 * 60_000L
    const val TT_SKIP_MS = 10 * 60_000L
    const val TT_MIN_COVERAGE = 0.9

    /** Rockport: ages of the reference group (Kline et al. 1987: 343 adults, 30–69 years). */
    val ROCKPORT_AGE_RANGE = 30..69
    const val LB_PER_KG = 2.2046226218

    /** Critical speed: at least three trials of 2–20 min whose durations differ by at least 60 s. */
    const val CS_MIN_TRIALS = 3
    const val CS_MIN_S = 120
    const val CS_MAX_S = 1200
    const val CS_MIN_DURATION_STEP_S = 60
}

enum class TestProblem {
    NO_HR,
    TOO_SHORT,
    PAUSED,
    TOO_LITTLE_HR,
    NO_COMFORTABLE_STAGE,
    AGE_OUTSIDE_REFERENCE,
    TOO_FEW_TRIALS,
    TRIAL_OUT_OF_RANGE,
    DURATIONS_TOO_CLOSE,
    NOT_INCREASING,
}

data class PeakResult(val bpm: Int, val atUtcMs: Long)

data class TimeTrialResult(val meanHr: Double, val coverage: Double, val windowStartMs: Long, val windowEndMs: Long) {
    val thresholdBpm: Int get() = meanHr.roundToInt()
}

/** Talk-test answer per stage (fixed text, stepwise). Stored by name. */
enum class TalkAnswer { COMFORTABLE, UNSURE, NOT_COMFORTABLE }

data class TalkStage(val bpm: Int, val answer: TalkAnswer)

data class TalkResult(val lastComfortableBpm: Int, val firstUnsureBpm: Int?, val stage: Int)

/** Which Rockport coefficient applies (Kline et al. 1987: 1 for men, 0 for women). Stored by name. */
enum class RockportSex(val value: Int) { MALE(1), FEMALE(0) }

data class RockportInput(val timeS: Double, val endHrBpm: Int, val ageYears: Int, val weightKg: Double, val sex: RockportSex)

data class RockportResult(
    val timeS: Double,
    /** ml/kg/min, null when the equation does not fit the profile. */
    val relativeMlKgMin: Double?,
    /** L/min, null when the equation does not fit the profile. */
    val absoluteLMin: Double?,
    val problem: TestProblem?,
)

data class Trial(val distanceM: Double, val timeS: Double)

data class CriticalSpeedResult(
    /** m/s. */
    val csMps: Double,
    /** D′ in m. */
    val dPrimeM: Double,
    /** Measured minus modelled distance per trial, m. */
    val residualsM: List<Double>,
    val rSquared: Double,
    /** Standard error of the estimate of CS, m/s. */
    val csStandardErrorMps: Double?,
)

object FieldTests {
    /** Highest rolling peak over the active time; "observed peak", not a maximum heart rate. */
    fun peak(points: List<HrPoint>, active: List<Interval>): PeakResult? {
        val valid = points.filter { it.valid }.sortedBy { it.utcMs }
        var best: PeakResult? = null
        var bestMean = -1.0
        for (interval in active) {
            val inside = valid.filter { it.utcMs in interval }
            var from = 0
            for ((i, p) in inside.withIndex()) {
                while (inside[from].utcMs < p.utcMs - FieldTestParams.PEAK_WINDOW_MS) from++
                val window = inside.subList(from, i + 1)
                if (window.size < FieldTestParams.PEAK_MIN_VALUES) continue
                val mean = window.sumOf { it.bpm }.toDouble() / window.size
                if (mean > bestMean) {
                    bestMean = mean
                    best = PeakResult(mean.roundToInt(), p.utcMs)
                }
            }
        }
        return best
    }

    /**
     * 30-min time trial starting [startOffsetMs] into the first active interval: mean heart rate (time-weighted) of
     * its last 20 minutes. The 30 minutes must lie in one active interval (no pause).
     */
    fun timeTrial30(points: List<HrPoint>, active: List<Interval>, startOffsetMs: Long = 0): Pair<TimeTrialResult?, TestProblem?> {
        if (points.none { it.valid }) return null to TestProblem.NO_HR
        val first = active.firstOrNull() ?: return null to TestProblem.TOO_SHORT
        val start = first.startMs + startOffsetMs
        val end = start + FieldTestParams.TT_LENGTH_MS
        val total = active.sumOf { it.lengthMs }
        if (total < startOffsetMs + FieldTestParams.TT_LENGTH_MS) return null to TestProblem.TOO_SHORT
        if (end > first.endMs) return null to TestProblem.PAUSED
        val from = start + FieldTestParams.TT_SKIP_MS
        val mean = HrMeans.timeWeighted(points.filter { it.utcMs in first.startMs..first.endMs }, from, end)
            ?: return null to TestProblem.TOO_LITTLE_HR
        if (mean.coverage < FieldTestParams.TT_MIN_COVERAGE) return null to TestProblem.TOO_LITTLE_HR
        return TimeTrialResult(mean.mean, mean.coverage, from, end) to null
    }

    /** Heart rate of the last comfortable stage before the first stage that is not comfortable. */
    fun talk(stages: List<TalkStage>): TalkResult? {
        val firstNot = stages.indexOfFirst { it.answer != TalkAnswer.COMFORTABLE }
        if (firstNot <= 0) return null
        val last = stages[firstNot - 1]
        val unsure = stages[firstNot].takeIf { it.answer == TalkAnswer.UNSURE }?.bpm
        return TalkResult(last.bpm, unsure, firstNot)
    }

    /**
     * Rockport one-mile walk (Kline et al. 1987). Relative: 132.853 − 0.0769·W − 0.3877·age + 6.315·sex − 3.2649·T −
     * 0.1565·HR (ml/kg/min); absolute: 6.9652 + 0.0091·W − 0.0257·age + 0.5955·sex − 0.2240·T − 0.0115·HR (L/min);
     * W in lb, T in minutes, HR at the end of the walk. The walking time is always given; the estimates only for ages
     * of the reference group.
     */
    fun rockport(input: RockportInput): RockportResult {
        if (input.ageYears !in FieldTestParams.ROCKPORT_AGE_RANGE) return RockportResult(input.timeS, null, null, TestProblem.AGE_OUTSIDE_REFERENCE)
        val w = input.weightKg * FieldTestParams.LB_PER_KG
        val t = input.timeS / 60.0
        val a = input.ageYears.toDouble()
        val s = input.sex.value.toDouble()
        val hr = input.endHrBpm.toDouble()
        val relative = 132.853 - 0.0769 * w - 0.3877 * a + 6.315 * s - 3.2649 * t - 0.1565 * hr
        val absolute = 6.9652 + 0.0091 * w - 0.0257 * a + 0.5955 * s - 0.2240 * t - 0.0115 * hr
        return RockportResult(input.timeS, relative, absolute, null)
    }

    /** Linear distance–time model d = CS · t + D′, least squares (Jones et al. 2019; Poole et al. 2016). */
    fun criticalSpeed(trials: List<Trial>): Pair<CriticalSpeedResult?, TestProblem?> {
        if (trials.size < FieldTestParams.CS_MIN_TRIALS) return null to TestProblem.TOO_FEW_TRIALS
        if (trials.any { it.timeS !in FieldTestParams.CS_MIN_S.toDouble()..FieldTestParams.CS_MAX_S.toDouble() ||
                !it.distanceM.isFinite() || it.distanceM <= 0
            }) return null to TestProblem.TRIAL_OUT_OF_RANGE
        val sorted = trials.sortedBy { it.timeS }
        if (sorted.zipWithNext().any { (a, b) -> b.timeS - a.timeS < FieldTestParams.CS_MIN_DURATION_STEP_S }) return null to TestProblem.DURATIONS_TOO_CLOSE
        val n = trials.size
        val mt = trials.sumOf { it.timeS } / n
        val md = trials.sumOf { it.distanceM } / n
        val sxx = trials.sumOf { (it.timeS - mt) * (it.timeS - mt) }
        val sxy = trials.sumOf { (it.timeS - mt) * (it.distanceM - md) }
        val cs = sxy / sxx
        val dPrime = md - cs * mt
        if (cs <= 0) return null to TestProblem.NOT_INCREASING
        val residuals = trials.map { it.distanceM - (cs * it.timeS + dPrime) }
        val ssr = residuals.sumOf { it * it }
        val sst = trials.sumOf { (it.distanceM - md) * (it.distanceM - md) }
        val r2 = if (sst > 0) 1 - ssr / sst else 1.0
        val se = if (n > 2) sqrt(ssr / (n - 2) / sxx) else null
        return CriticalSpeedResult(cs, dPrime, residuals, r2, se) to null
    }
}
