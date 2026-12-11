package malteish.athlete.training

import java.time.LocalDate
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval
import kotlin.math.exp

/*
 * Load (spec 3.9 "Last", method sheet docs/methods/load.md). Subjective load and TRIMP are two separate series and
 * are never added. The short and long averages are computed from one series at a time. Nothing here predicts
 * performance, fatigue or injury.
 */

object LoadParams {
    const val VERSION = 1

    /** Defaults of the averages in days (spec 3.9: "7 und 42 Tage als Einstellung"; product convention, spec 13). */
    const val SHORT_DAYS = 7
    const val LONG_DAYS = 42
    val DAYS_RANGE = 2..90

    /** TRIMP needs valid heart rate for at least this share of active time (product convention). */
    const val TRIMP_MIN_COVERAGE = 0.9
}

/** Subjective load of one session: rating (0–10) × minutes, in arbitrary units (Foster et al. 2001). */
data class SubjectiveLoad(val rpe: Int, val minutes: Double, val au: Double, val ratedUtcMs: Long?)

object SubjectiveLoads {
    /**
     * [durationMs] is the session's active time: it includes rests between sets and steps and excludes explicitly
     * paused sections. Null without a rating.
     */
    fun of(rpe: Int?, durationMs: Long, ratedUtcMs: Long?): SubjectiveLoad? {
        if (rpe == null || rpe !in 0..10 || durationMs < 0) return null
        val minutes = durationMs / 60_000.0
        return SubjectiveLoad(rpe, minutes, rpe * minutes, ratedUtcMs)
    }
}

/** Published coefficient pairs of Banister's TRIMP. Stored by name; do not rename. */
enum class TrimpCoefficients(val a: Double, val b: Double) {
    /** Morton, Fitz-Clarke & Banister 1990: men. */
    MEN(0.64, 1.92),

    /** Morton, Fitz-Clarke & Banister 1990: women. */
    WOMEN(0.86, 1.67),
}

enum class TrimpProblem { REST_OR_MAX_IMPLAUSIBLE, MAX_ESTIMATED, TOO_LITTLE_HR, NO_ACTIVE_TIME }

sealed interface TrimpResult {
    data class Ok(val trimp: Double, val coveredMs: Long, val activeMs: Long) : TrimpResult {
        val coverage: Double get() = coveredMs.toDouble() / activeMs
    }
    data class NotAvailable(val problem: TrimpProblem, val coverage: Double?) : TrimpResult
}

object Trimp {
    /**
     * Banister TRIMP = Σ Δt[min] · HRr · a · e^(b · HRr), HRr = (HR − rest) / (max − rest) limited to 0…1, summed
     * over pairs of valid values with the same rule as time in zones (a value holds until the next one within 5 s in
     * the same active interval). Gaps are not filled in.
     */
    fun banister(
        points: List<HrPoint>,
        active: List<Interval>,
        restBpm: Int?,
        maxBpm: Int?,
        maxEstimated: Boolean,
        coefficients: TrimpCoefficients,
        maxSpacingMs: Long = ZoneParams.MAX_SPACING_MS,
    ): TrimpResult {
        if (!HrZones.reservePlausible(restBpm, maxBpm)) return TrimpResult.NotAvailable(TrimpProblem.REST_OR_MAX_IMPLAUSIBLE, null)
        if (maxEstimated) return TrimpResult.NotAvailable(TrimpProblem.MAX_ESTIMATED, null)
        val activeMs = active.sumOf { it.lengthMs }
        if (activeMs <= 0) return TrimpResult.NotAvailable(TrimpProblem.NO_ACTIVE_TIME, null)
        var sum = 0.0
        var covered = 0L
        for (iv in active) {
            val inside = points.filter { it.valid && it.utcMs in iv }.sortedBy { it.utcMs }
            for ((p, q) in inside.zipWithNext()) {
                val dt = q.utcMs - p.utcMs
                if (dt > maxSpacingMs) continue
                covered += dt
                val hrr = ((p.bpm - restBpm!!).toDouble() / (maxBpm!! - restBpm)).coerceIn(0.0, 1.0)
                sum += dt / 60_000.0 * hrr * coefficients.a * exp(coefficients.b * hrr)
            }
        }
        val coverage = covered.toDouble() / activeMs
        if (coverage < LoadParams.TRIMP_MIN_COVERAGE) return TrimpResult.NotAvailable(TrimpProblem.TOO_LITTLE_HR, coverage)
        return TrimpResult.Ok(sum, covered, activeMs)
    }
}

/** What is known about a day. */
enum class DayKind {
    /** At least one session with a load and none without. */
    LOAD,

    /** Confirmed as a rest day by the user and no session: load 0. */
    REST,

    /** At least one session that has no load (no rating, or no TRIMP): the day's load is not known. */
    INCOMPLETE,

    /** Nothing entered. Not a rest day and not a zero (spec 3.6, 3.9). */
    NO_ENTRY,
}

data class LoadDay(val date: LocalDate, val kind: DayKind, val load: Double, val short: Double, val long: Double, val shortCoverage: Double, val longCoverage: Double) {
    /** Short minus long average; a descriptive figure, not a prediction. */
    val difference: Double get() = short - long
}

/** One session's contribution to a day: [load] null when the session has no value in this series. */
data class LoadItem(val date: LocalDate, val load: Double?)

object LoadAverages {
    /** Smoothing factor of an exponential average over [days] days: 1 − e^(−1/days). */
    fun factor(days: Int): Double = 1 - exp(-1.0 / days)

    /**
     * Daily series from the first day with a session or a rest day to [until]. Each day enters with the sum of its
     * known loads; days without a known load (no entry, incomplete) enter with 0, as rest days do, because an
     * exponential average needs one value per day. That is why every day carries its kind and both averages their
     * coverage: the share of the last [shortDays] or [longDays] days whose load is known (a load day or a confirmed
     * rest day). Start value of both averages: 0 on the day before the first day.
     */
    fun daily(items: List<LoadItem>, restDays: Set<LocalDate>, until: LocalDate, shortDays: Int = LoadParams.SHORT_DAYS, longDays: Int = LoadParams.LONG_DAYS): List<LoadDay> {
        val first = (items.map { it.date } + restDays).minOrNull() ?: return emptyList()
        if (first.isAfter(until)) return emptyList()
        val byDate = items.groupBy { it.date }
        val ks = factor(shortDays)
        val kl = factor(longDays)
        var short = 0.0
        var long = 0.0
        val known = ArrayList<Boolean>()
        val out = ArrayList<LoadDay>()
        var day = first
        while (!day.isAfter(until)) {
            val list = byDate[day].orEmpty()
            val kind = when {
                list.isEmpty() && day in restDays -> DayKind.REST
                list.isEmpty() -> DayKind.NO_ENTRY
                list.any { it.load == null } -> DayKind.INCOMPLETE
                else -> DayKind.LOAD
            }
            val load = list.sumOf { it.load ?: 0.0 }
            short += (load - short) * ks
            long += (load - long) * kl
            known += kind == DayKind.LOAD || kind == DayKind.REST
            out += LoadDay(day, kind, load, short, long, coverage(known, shortDays), coverage(known, longDays))
            day = day.plusDays(1)
        }
        return out
    }

    /** Share of known days among the last [days] days; days before the first day count as not known. */
    private fun coverage(known: List<Boolean>, days: Int): Double = known.takeLast(days).count { it }.toDouble() / days
}
