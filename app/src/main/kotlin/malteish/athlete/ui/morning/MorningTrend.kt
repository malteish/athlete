package malteish.athlete.ui.morning

import java.time.LocalDate
import java.time.ZoneId
import malteish.athlete.data.MorningListRow
import malteish.athlete.hrv.BaselineDay
import malteish.athlete.hrv.BaselineParams
import malteish.athlete.hrv.DayMeasurement
import malteish.athlete.hrv.MorningValidity
import malteish.athlete.hrv.baseline
import malteish.athlete.hrv.firstValidPerDay
import malteish.athlete.hrv.protocolChanges
import malteish.athlete.ui.chart.ChartBand
import malteish.athlete.ui.chart.ChartPoint

/*
 * Pure preparation of the trend screen (no Android), so it is unit-tested on the JVM.
 */

enum class TrendMetric { RESTING_HR, LN_RMSSD, RMSSD }

/** Everything the trend chart draws for one metric. */
class TrendData(
    /** Measurements whose value of the metric is shown (see [value]), at their start time. */
    val values: List<ChartPoint>,
    /** The rows behind [values], same order. */
    val valueRows: List<MorningListRow>,
    /** Days on which at least one measurement was taken, but none has a value of the metric. */
    val invalidDays: List<ChartBand>,
    /** Start times of the first measurement after each protocol change. */
    val protocolChanges: List<Long>,
    /** Baseline per day (ln RMSSD only), from the first valid day to [today]. */
    val baseline: List<BaselineDay>,
    val recentMean: List<ChartPoint>,
    val lower: List<ChartPoint>,
    val upper: List<ChartPoint>,
    val firstX: Long,
    val lastX: Long,
)

/** Whether the HRV figures of the measurement are valid. */
fun MorningListRow.isValid(): Boolean = validity == MorningValidity.VALID.name

/** Whether the resting heart rate is shown: a looser rule than [isValid] (complete window, one minute in one piece). */
fun MorningListRow.restingHrShown(): Boolean = restingHrValid == true && restingHrBpm != null

/** The value the course shows for [metric], or null if the measurement has none under its validity rule. */
fun MorningListRow.value(metric: TrendMetric): Double? = when (metric) {
    TrendMetric.RESTING_HR -> restingHrBpm.takeIf { restingHrShown() }
    TrendMetric.LN_RMSSD -> lnRmssd.takeIf { isValid() }
    TrendMetric.RMSSD -> rmssdMs.takeIf { isValid() }
}

/** The measurement as the baseline sees it: ln RMSSD when valid. */
fun MorningListRow.dayMeasurement() = DayMeasurement(LocalDate.parse(localDate), startUtcMs, protocolVersion, lnRmssd.takeIf { isValid() })

private const val DAY_MS = 86_400_000L

/** Day values are placed at noon, so they sit in the middle of their calendar day on the axis. */
fun noon(date: LocalDate, zone: ZoneId): Long = date.atStartOfDay(zone).toInstant().toEpochMilli() + DAY_MS / 2

fun buildTrend(
    rows: List<MorningListRow>,
    metric: TrendMetric,
    zone: ZoneId,
    today: LocalDate,
    params: BaselineParams = BaselineParams(),
): TrendData {
    val sorted = rows.sortedBy { it.startUtcMs }
    val valid = sorted.filter { it.value(metric) != null }
    val byDay = sorted.groupBy { LocalDate.parse(it.localDate) }
    val invalidDays = byDay.filter { (_, list) -> list.none { it.value(metric) != null } }.keys.sorted().map { d ->
        val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
        ChartBand(start, d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
    }
    val days = sorted.map { it.dayMeasurement() }
    val changes = protocolChanges(days).map { it.startUtcMs }
    val base = if (metric == TrendMetric.LN_RMSSD) {
        val daily = firstValidPerDay(days)
        if (daily.isEmpty()) emptyList() else baseline(daily, params, until = maxOf(today, daily.last().date), measurements = days)
    } else {
        emptyList()
    }
    fun line(select: (BaselineDay) -> Double?): List<ChartPoint> {
        var previousMissing = false
        return base.mapNotNull { b ->
            val v = select(b)
            if (v == null) {
                previousMissing = true
                null
            } else {
                ChartPoint(noon(b.date, zone), v, gapBefore = previousMissing).also { previousMissing = false }
            }
        }
    }
    val firstX = sorted.firstOrNull()?.startUtcMs ?: 0
    val lastX = maxOf(sorted.lastOrNull()?.startUtcMs ?: 0, base.lastOrNull()?.let { noon(it.date, zone) } ?: 0)
    return TrendData(
        values = valid.map { ChartPoint(it.startUtcMs, it.value(metric)!!) },
        valueRows = valid,
        invalidDays = invalidDays,
        protocolChanges = changes,
        baseline = base,
        recentMean = line { it.recentMean },
        lower = line { it.lower },
        upper = line { it.upper },
        firstX = firstX,
        lastX = lastX,
    )
}
