package malteish.athlete.hrv

import java.time.LocalDate
import kotlin.math.abs

/*
 * Long-term course of the morning measurement and its individual baseline, method version
 * [BaselineParams.VERSION]. Method sheet: docs/methods/morning-measurement.md ("Baseline").
 */

/** One morning measurement as the trend sees it; [value] is null if the measurement is not valid. */
data class DayMeasurement(val date: LocalDate, val startUtcMs: Long, val protocolVersion: Int, val value: Double?)

/** The value that represents one day. */
data class DailyValue(val date: LocalDate, val protocolVersion: Int, val value: Double)

/** The first valid measurement of each local date represents it; later ones that day are shown, not used. */
fun firstValidPerDay(measurements: List<DayMeasurement>): List<DailyValue> =
    representatives(measurements).map { DailyValue(it.date, it.protocolVersion, it.value!!) }

/** The measurement that represents each day (see [firstValidPerDay]), by date. */
private fun representatives(measurements: List<DayMeasurement>): List<DayMeasurement> =
    measurements.filter { it.value != null }
        .sortedBy { it.startUtcMs }
        .groupBy { it.date }
        .map { (_, list) -> list.first() }
        .sortedBy { it.date }

/**
 * The measurements whose value the baseline of their own day uses: the day's representative ([firstValidPerDay]),
 * if its protocol is the one in effect that day in [days] (the output of [baseline]). On a day where a later
 * measurement changed the protocol, the representative belongs to the old protocol and is not used – the same rule
 * [baseline] applies ([usedFor]).
 */
fun countedForBaseline(measurements: List<DayMeasurement>, days: List<BaselineDay>): Set<DayMeasurement> {
    val byDate = days.associateBy { it.date }
    return representatives(measurements).filter { m -> byDate[m.date]?.let { usedFor(m.protocolVersion, it.protocolVersion) } == true }.toSet()
}

/** Whether a day value of [valueProtocol] enters the baseline of a day whose protocol in effect is [dayProtocol]. */
internal fun usedFor(valueProtocol: Int, dayProtocol: Int): Boolean = valueProtocol == dayProtocol

/** Measurements whose protocol differs from the one before them (in time order): where the protocol changed. */
fun protocolChanges(measurements: List<DayMeasurement>): List<DayMeasurement> {
    val sorted = measurements.sortedBy { it.startUtcMs }
    return sorted.filterIndexed { i, m -> i > 0 && m.protocolVersion != sorted[i - 1].protocolVersion }
}

/**
 * The baseline rule. All numbers here are product conventions, named as such in the app and the method sheet;
 * the 60-day window follows HRV4Training's "normal values" idea, the half-spread band the "smallest worthwhile
 * change" used by Vesterinen et al. 2016 and Javaloyes et al. 2019 (research report 02, 4.3).
 */
data class BaselineParams(
    /** Days in the recent mean, today included. */
    val recentDays: Int = 7,
    val minRecentValues: Int = 4,
    /** Days in the reference period, which ends the day before the recent days begin. */
    val referenceDays: Int = 60,
    val minReferenceValues: Int = 21,
    /** Half width of the normal range in robust standard deviations. */
    val bandWidth: Double = 0.5,
) {
    init {
        require(recentDays >= 1 && minRecentValues in 1..recentDays)
        require(referenceDays >= 1 && minReferenceValues in 1..referenceDays)
        require(bandWidth > 0)
    }

    companion object {
        /** Bump whenever a default above or a rule in [baseline] changes. */
        const val VERSION = 1

        /** Scales the median absolute deviation to the standard deviation of a normal distribution. */
        const val MAD_TO_SD = 1.4826
    }
}

enum class BaselinePosition { BELOW, WITHIN, ABOVE }

/** The baseline as of one day. */
data class BaselineDay(
    val date: LocalDate,
    /** Protocol in effect: the newest protocol of any measurement (valid or not) on or before [date]. */
    val protocolVersion: Int,
    /** Mean of the day values of the recent days; null with fewer than [BaselineParams.minRecentValues]. */
    val recentMean: Double?,
    val recentCount: Int,
    /** Day values in the reference period (same protocol). */
    val referenceCount: Int,
    /** Median of the reference period; null below [BaselineParams.minReferenceValues] values. */
    val centre: Double?,
    /** Robust spread of the reference period: [BaselineParams.MAD_TO_SD] × median absolute deviation. */
    val spread: Double?,
    val lower: Double?,
    val upper: Double?,
    /** Where [recentMean] lies relative to [lower]..[upper] (bounds count as within); null if either is missing. */
    val position: BaselinePosition?,
)

/**
 * The baseline for each calendar day from the first day value to [until] (default: the last day value).
 *
 * For day d: the recent mean is the mean of the day values of the same protocol in [d − recentDays + 1, d]; the
 * reference period is the [BaselineParams.referenceDays] days before that, so the two never overlap. Its
 * centre is the median and its spread 1.4826 × median absolute deviation, both robust against single outliers.
 * The normal range is centre ± bandWidth × spread. Only values of the protocol in effect on day d count, so
 * after a protocol change the baseline starts again from nothing. The protocol in effect is the newest protocol of
 * any measurement on or before d, including [measurements] that are not valid (protocol versions only grow).
 * Feed it ln RMSSD, not RMSSD.
 */
fun baseline(
    values: List<DailyValue>,
    params: BaselineParams = BaselineParams(),
    until: LocalDate? = null,
    measurements: List<DayMeasurement> = emptyList(),
): List<BaselineDay> {
    if (values.isEmpty()) return emptyList()
    val sorted = values.sortedBy { it.date }
    val protocolDays = (sorted.map { it.date to it.protocolVersion } + measurements.map { it.date to it.protocolVersion }).sortedBy { it.first }
    val last = until ?: sorted.last().date
    val result = mutableListOf<BaselineDay>()
    var d = sorted.first().date
    var seen = 0 // protocolDays[0 until seen] are on or before d
    var protocol = 0
    while (!d.isAfter(last)) {
        while (seen < protocolDays.size && !protocolDays[seen].first.isAfter(d)) protocol = maxOf(protocol, protocolDays[seen++].second)
        val recentStart = d.minusDays(params.recentDays - 1L)
        val referenceEnd = recentStart.minusDays(1)
        val referenceStart = recentStart.minusDays(params.referenceDays.toLong())
        val same = sorted.filter { usedFor(it.protocolVersion, protocol) }
        val recent = same.filter { !it.date.isBefore(recentStart) && !it.date.isAfter(d) }.map { it.value }
        val reference = same.filter { !it.date.isBefore(referenceStart) && !it.date.isAfter(referenceEnd) }.map { it.value }
        val recentMean = if (recent.size >= params.minRecentValues) recent.average() else null
        val enough = reference.size >= params.minReferenceValues
        val centre = if (enough) median(reference) else null
        val spread = centre?.let { c -> BaselineParams.MAD_TO_SD * median(reference.map { abs(it - c) }) }
        val lower = if (centre != null && spread != null) centre - params.bandWidth * spread else null
        val upper = if (centre != null && spread != null) centre + params.bandWidth * spread else null
        val position = if (recentMean != null && lower != null && upper != null) {
            when {
                recentMean < lower -> BaselinePosition.BELOW
                recentMean > upper -> BaselinePosition.ABOVE
                else -> BaselinePosition.WITHIN
            }
        } else {
            null
        }
        result += BaselineDay(d, protocol, recentMean, recent.size, reference.size, centre, spread, lower, upper, position)
        d = d.plusDays(1)
    }
    return result
}

internal fun median(values: List<Double>): Double {
    require(values.isNotEmpty())
    val s = values.sorted()
    val mid = s.size / 2
    return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2
}
