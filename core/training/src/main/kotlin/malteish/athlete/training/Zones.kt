package malteish.athlete.training

import java.time.LocalDate
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval
import malteish.athlete.recording.Sport
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * Heart-rate zones (spec 3.9, method sheet docs/methods/hr-zones.md). A zone set is entered or confirmed by the user
 * and never changed by the app: a new value is a new set with its own date. Two thresholds give three zones; a
 * five-zone split exists only through a named, published scheme the user picks; without thresholds the heart-rate
 * reserve is used only with plausible resting and maximum values, otherwise a dated percentage of a maximum
 * (measured or estimated) or no zones.
 */

object ZoneParams {
    /** Version of the rules on this sheet (anchors, plausibility, time in zones). 3 adds sport-specific LTHR zones. */
    const val VERSION = 3

    /** Plausible resting heart rate, bpm (product convention, see the sheet). */
    val REST_RANGE = 30..100

    /** Plausible maximum heart rate, bpm. */
    val MAX_RANGE = 120..230

    /** Plausible threshold heart rate, bpm. */
    val THRESHOLD_RANGE = 60..230

    /** The maximum must exceed the resting value by at least this many bpm for the heart-rate reserve. */
    const val MIN_RESERVE_BPM = 40

    /** Ages of the laboratory cross-validation cohort (Tanaka et al. 2001). */
    val TANAKA_AGE_RANGE = 18..81

    /** Range of standard deviations reported by age group in the original laboratory cohort, bpm. */
    val TANAKA_SD_BPM = 7..11

    /** Valid values further apart than this leave a gap (same rule as the heart-rate statistics). */
    const val MAX_SPACING_MS = 5_000L

    /**
     * Own percentages (without a named scheme) may give at most this many boundaries, i.e. three zones, like two
     * thresholds (spec 3.9: five zones only through a named, published scheme).
     */
    const val MAX_OWN_PERCENTS = 2
}

/** What the zone boundaries are anchored to. Stored by name; do not rename. */
enum class ZoneAnchor {
    /** One or two thresholds (e.g. lab, talk test, 30-min time trial). */
    THRESHOLDS,

    /** Friel's sport-specific zones, including 5a, 5b and 5c. Uses threshold2Bpm as LTHR. */
    FRIEL_LTHR,

    /** Percent of heart-rate reserve (Karvonen): rest + p · (max − rest). */
    HEART_RATE_RESERVE,

    /** Percent of a maximum heart rate. */
    PERCENT_MAX,
}

/** Where a maximum heart rate comes from. Stored by name. */
enum class MaxSource {
    /** Entered: lab value, own value or an observed field-test peak. */
    ENTERED,

    /** Tanaka et al. 2001: 208 − 0.7 · age. A group regression, shown as an estimate. */
    TANAKA,
}

/**
 * Named, published five-zone splits (spec 3.9: "Fünf Trainingszonen gibt es nur über ein benanntes, veröffentlichtes
 * Teilungsschema, das der Nutzer wählt"). [cutsPercent] are the four inner boundaries, in percent of the anchor.
 * Zone 1 includes everything below the first boundary and zone 5 everything above the last, so every value is in
 * exactly one zone. Stored by name; do not rename.
 */
enum class FiveZoneScheme(val anchor: ZoneAnchor, val cutsPercent: List<Double>, val citation: String) {
    /** ACSM intensity classes by %HRR: very light < 30, light 30–39, moderate 40–59, vigorous 60–89, near maximal ≥ 90. */
    ACSM_HRR(ZoneAnchor.HEART_RATE_RESERVE, listOf(30.0, 40.0, 60.0, 90.0), "Garber et al. 2011, Med Sci Sports Exerc 43(7):1334–1359, Table 5"),

    /** ACSM intensity classes by %HRmax: < 57, 57–63, 64–76, 77–95, ≥ 96. */
    ACSM_HRMAX(ZoneAnchor.PERCENT_MAX, listOf(57.0, 64.0, 77.0, 96.0), "Garber et al. 2011, Med Sci Sports Exerc 43(7):1334–1359, Table 5"),

    /** Edwards' five zones by %HRmax: 50–60, 60–70, 70–80, 80–90, 90–100 (below 50 % counts in zone 1 here). */
    EDWARDS_HRMAX(ZoneAnchor.PERCENT_MAX, listOf(60.0, 70.0, 80.0, 90.0), "Edwards 1993, The Heart Rate Monitor Book"),
}

/**
 * One dated zone set for one sport, as stored. [upperInclusive] says on which side a value equal to a boundary falls:
 * false (default) means boundaries are lower limits ("ab 150" belongs to the upper zone), true means they are upper
 * limits ("bis 150" belongs to the lower zone).
 */
data class ZoneSet(
    val id: String,
    val sport: Sport,
    val validFrom: LocalDate,
    val anchor: ZoneAnchor,
    val threshold1Bpm: Int? = null,
    val threshold2Bpm: Int? = null,
    val restBpm: Int? = null,
    val maxBpm: Int? = null,
    val maxSource: MaxSource? = null,
    /** Only with [MaxSource.TANAKA]: the age the estimate was made for. */
    val ageYears: Int? = null,
    /** Five-zone scheme; null gives three zones from thresholds, or the plain boundaries in [percents]. */
    val scheme: FiveZoneScheme? = null,
    /** Own boundaries in percent of the anchor when no scheme is chosen (HRR or %max), ascending. */
    val percents: List<Double> = emptyList(),
    val upperInclusive: Boolean = false,
    /** Source in words, e.g. "Labor", "eigener Wert", "30-min-Zeitfahren vom 2027-01-10". */
    val source: String,
    /** Protocol in words, e.g. "Laufband, Stufen 3 min". */
    val protocol: String? = null,
)

/** Why a zone set gives no zones; shown in words instead of zones. */
enum class ZoneProblem {
    FRIEL_SPORT,
    NO_THRESHOLD,
    THRESHOLD_IMPLAUSIBLE,
    THRESHOLDS_NOT_ASCENDING,
    REST_IMPLAUSIBLE,
    MAX_IMPLAUSIBLE,
    RESERVE_TOO_SMALL,
    MAX_ESTIMATED_FOR_RESERVE,
    NO_PERCENTS,
    TOO_MANY_PERCENTS,
    PERCENTS_NOT_ASCENDING,
    SCHEME_ANCHOR_MISMATCH,
    AGE_OUTSIDE_TANAKA,
}

/** The zones of a set: [boundsBpm] ascending, n boundaries give n + 1 zones. */
data class Zones(val boundsBpm: List<Double>, val upperInclusive: Boolean) {
    val count: Int get() = boundsBpm.size + 1

    fun label(index: Int): String =
        if (count == 7 && index >= 4) "5" + ('a' + (index - 4)) else (index + 1).toString()

    /** Index 0 … count − 1 of the zone [bpm] falls in. */
    fun zoneOf(bpm: Int): Int = boundsBpm.count { b -> if (upperInclusive) bpm > b else bpm >= b }

    /** Lower and upper limit of zone [i] in bpm (null: open). */
    fun range(i: Int): Pair<Double?, Double?> = boundsBpm.getOrNull(i - 1) to boundsBpm.getOrNull(i)

    /**
     * The lowest whole bpm that falls above boundary [b], i.e. into the next zone: with lower limits a value equal to
     * the boundary belongs to the upper zone (ceil), with upper limits it belongs to the lower zone (floor + 1).
     * Heart rate is recorded in whole bpm, so this is where the next zone really starts.
     */
    fun firstWholeBpmAbove(b: Double): Int = if (upperInclusive) floor(b).toInt() + 1 else ceil(b).toInt()

    /**
     * Zone [i] as whole bpm, first and last value inclusive (null: open). Shown instead of the raw boundaries so that a
     * boundary of 143.99 with upper limits reads "bis 143" and the next zone "ab 144", consistent with [zoneOf].
     * A zone between two boundaries inside the same whole bpm holds no whole value: then first > last.
     */
    fun wholeBpmRange(i: Int): Pair<Int?, Int?> {
        val (lo, hi) = range(i)
        return lo?.let(::firstWholeBpmAbove) to hi?.let { firstWholeBpmAbove(it) - 1 }
    }
}

sealed interface ZoneResult {
    data class Ok(val zones: Zones, val onlyOneThreshold: Boolean, val estimated: Boolean) : ZoneResult
    data class NotAvailable(val problem: ZoneProblem) : ZoneResult
}

object HrZones {
    /** Tanaka et al. 2001: 208 − 0.7 · age, rounded to whole bpm; null outside the studied ages. */
    fun tanakaMax(ageYears: Int): Int? =
        if (ageYears in ZoneParams.TANAKA_AGE_RANGE) (208 - 0.7 * ageYears).roundToInt() else null

    fun restPlausible(bpm: Int?): Boolean = bpm != null && bpm in ZoneParams.REST_RANGE
    fun maxPlausible(bpm: Int?): Boolean = bpm != null && bpm in ZoneParams.MAX_RANGE

    /** Resting and maximum value are both plausible and far enough apart (needed for HRR zones and TRIMP). */
    fun reservePlausible(restBpm: Int?, maxBpm: Int?): Boolean =
        restPlausible(restBpm) && maxPlausible(maxBpm) && maxBpm!! - restBpm!! >= ZoneParams.MIN_RESERVE_BPM

    /** Karvonen: rest + p/100 · (max − rest). */
    fun reserveBpm(restBpm: Int, maxBpm: Int, percent: Double): Double = restBpm + percent / 100.0 * (maxBpm - restBpm)

    fun zones(set: ZoneSet): ZoneResult {
        if (set.scheme != null && set.scheme.anchor != set.anchor) return ZoneResult.NotAvailable(ZoneProblem.SCHEME_ANCHOR_MISMATCH)
        return when (set.anchor) {
            ZoneAnchor.THRESHOLDS -> thresholds(set)
            ZoneAnchor.FRIEL_LTHR -> friel(set)
            ZoneAnchor.HEART_RATE_RESERVE -> {
                if (!restPlausible(set.restBpm)) return ZoneResult.NotAvailable(ZoneProblem.REST_IMPLAUSIBLE)
                if (!maxPlausible(set.maxBpm)) return ZoneResult.NotAvailable(ZoneProblem.MAX_IMPLAUSIBLE)
                if (set.maxSource == MaxSource.TANAKA) return ZoneResult.NotAvailable(ZoneProblem.MAX_ESTIMATED_FOR_RESERVE)
                if (!reservePlausible(set.restBpm, set.maxBpm)) return ZoneResult.NotAvailable(ZoneProblem.RESERVE_TOO_SMALL)
                percentBounds(set) { reserveBpm(set.restBpm!!, set.maxBpm!!, it) }
            }
            ZoneAnchor.PERCENT_MAX -> {
                if (set.maxSource == MaxSource.TANAKA && (set.ageYears == null || tanakaMax(set.ageYears) != set.maxBpm)) {
                    return ZoneResult.NotAvailable(ZoneProblem.AGE_OUTSIDE_TANAKA)
                }
                if (!maxPlausible(set.maxBpm)) return ZoneResult.NotAvailable(ZoneProblem.MAX_IMPLAUSIBLE)
                percentBounds(set) { set.maxBpm!! * it / 100.0 }
            }
        }
    }

    /** Friel's Quick Guide. Keep fractional percentages until the whole-bpm comparison.
     * The final band is strictly above 106%, unlike the other inclusive lower bounds. */
    private fun friel(set: ZoneSet): ZoneResult {
        val lthr = set.threshold2Bpm ?: return ZoneResult.NotAvailable(ZoneProblem.NO_THRESHOLD)
        if (lthr !in ZoneParams.THRESHOLD_RANGE) return ZoneResult.NotAvailable(ZoneProblem.THRESHOLD_IMPLAUSIBLE)
        val cuts = when (set.sport) {
            Sport.RUNNING -> listOf(85, 90, 95, 100, 103)
            Sport.CYCLING -> listOf(81, 90, 94, 100, 103)
            else -> return ZoneResult.NotAvailable(ZoneProblem.FRIEL_SPORT)
        }
        val bounds = cuts.map { lthr * it / 100.0 } + (lthr * 106 / 100 + 1).toDouble()
        return ZoneResult.Ok(Zones(bounds, false), onlyOneThreshold = true, estimated = false)
    }

    private fun thresholds(set: ZoneSet): ZoneResult {
        val given = listOfNotNull(set.threshold1Bpm, set.threshold2Bpm)
        if (given.isEmpty()) return ZoneResult.NotAvailable(ZoneProblem.NO_THRESHOLD)
        if (given.any { it !in ZoneParams.THRESHOLD_RANGE }) return ZoneResult.NotAvailable(ZoneProblem.THRESHOLD_IMPLAUSIBLE)
        if (given.size == 2 && given[0] >= given[1]) return ZoneResult.NotAvailable(ZoneProblem.THRESHOLDS_NOT_ASCENDING)
        return ZoneResult.Ok(Zones(given.map { it.toDouble() }, set.upperInclusive), onlyOneThreshold = given.size == 1, estimated = false)
    }

    private fun percentBounds(set: ZoneSet, toBpm: (Double) -> Double): ZoneResult {
        val percents = set.scheme?.cutsPercent ?: set.percents
        if (percents.isEmpty()) return ZoneResult.NotAvailable(ZoneProblem.NO_PERCENTS)
        if (set.scheme == null && percents.size > ZoneParams.MAX_OWN_PERCENTS) return ZoneResult.NotAvailable(ZoneProblem.TOO_MANY_PERCENTS)
        if (percents.zipWithNext().any { (a, b) -> a >= b } || percents.any { !it.isFinite() || it <= 0 || it > 100 }) {
            return ZoneResult.NotAvailable(ZoneProblem.PERCENTS_NOT_ASCENDING)
        }
        return ZoneResult.Ok(Zones(percents.map(toBpm), set.upperInclusive), onlyOneThreshold = false, estimated = set.maxSource == MaxSource.TANAKA)
    }

    /** The set valid on [date] for [sport]: the newest with a valid-from date on or before it; null if none. */
    fun validOn(sets: List<ZoneSet>, sport: Sport, date: LocalDate): ZoneSet? =
        sets.filter { it.sport == sport && !it.validFrom.isAfter(date) }.maxWithOrNull(compareBy<ZoneSet> { it.validFrom }.thenBy { it.id })
}

/** Time per zone; [withoutHrMs] is active time without a valid heart rate. Zone times and it add up to the active time. */
data class TimeInZones(val zoneMs: List<Long>, val withoutHrMs: Long, val activeMs: Long) {
    val withHrMs: Long get() = zoneMs.sum()
}

object TimeInZoneCalc {
    /**
     * Every active millisecond falls either in exactly one zone or into "without heart rate". A valid value holds
     * until the next valid value if that follows within [maxSpacingMs] in the same active interval; the zone is the
     * one of the earlier value. This is the same rule as "Zeit mit gültiger Herzfrequenz" (spec 3.1), so the zone
     * times add up to it. Gaps and the last value of an interval count as time without heart rate; paused time is
     * not counted at all.
     */
    fun compute(points: List<HrPoint>, active: List<Interval>, zones: Zones, maxSpacingMs: Long = ZoneParams.MAX_SPACING_MS): TimeInZones {
        val zoneMs = LongArray(zones.count)
        val activeMs = active.sumOf { it.lengthMs }
        for (iv in active) {
            val inside = points.filter { it.valid && it.utcMs in iv }.sortedBy { it.utcMs }
            for ((a, b) in inside.zipWithNext()) {
                val dt = b.utcMs - a.utcMs
                if (dt <= maxSpacingMs) zoneMs[zones.zoneOf(a.bpm)] += dt
            }
        }
        val withHr = zoneMs.sum()
        return TimeInZones(zoneMs.toList(), activeMs - withHr, activeMs)
    }
}

/** The resting heart rate offered from the morning measurement; it is never filled in by itself. */
data class RestingHrOffer(val bpm: Int, val measurements: Int, val from: LocalDate, val to: LocalDate)

object RestingHrOffers {
    const val DAYS = 7

    /**
     * Median of the valid morning resting heart rates of the [DAYS] days up to [today] (inclusive), rounded to whole
     * bpm; null without any. [values] are (local date, bpm) of measurements whose resting heart rate is valid.
     */
    fun offer(values: List<Pair<LocalDate, Double>>, today: LocalDate): RestingHrOffer? {
        val from = today.minusDays(DAYS - 1L)
        val inRange = values.filter { (d, _) -> !d.isBefore(from) && !d.isAfter(today) }.map { it.second }.sorted()
        if (inRange.isEmpty()) return null
        val n = inRange.size
        val median = if (n % 2 == 1) inRange[n / 2] else (inRange[n / 2 - 1] + inRange[n / 2]) / 2
        return RestingHrOffer(median.roundToInt(), n, from, today)
    }
}
