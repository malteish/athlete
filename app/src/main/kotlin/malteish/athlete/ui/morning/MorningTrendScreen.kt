package malteish.athlete.ui.morning

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import malteish.athlete.R
import malteish.athlete.data.MorningListRow
import malteish.athlete.hrv.BaselineDay
import malteish.athlete.hrv.BaselineParams
import malteish.athlete.hrv.BaselinePosition
import malteish.athlete.hrv.MorningValidity
import malteish.athlete.hrv.Posture
import malteish.athlete.morning.BlindNotes
import malteish.athlete.morning.FeelingFields
import malteish.athlete.morning.NoteFields
import malteish.athlete.ui.BlindPlaceholder
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Format
import malteish.athlete.ui.LocalHrvHidden
import malteish.athlete.ui.MetricRow
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.ScreenPadding
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.chart.CalendarAxis
import malteish.athlete.ui.chart.ChartSeries
import malteish.athlete.ui.chart.SeriesEmphasis
import malteish.athlete.ui.chart.SeriesStyle
import malteish.athlete.ui.chart.TimeSeriesChart
import malteish.athlete.ui.chart.rememberChartViewport
import malteish.athlete.ui.tabular

private const val DAY_MS = 86_400_000L

/** Long-term course of resting HR and HRV (spec 3.11), with the measurements as a table (spec 3.8). */
@Composable
fun MorningTrendScreen(vm: MorningViewModel, navigator: Navigator) {
    val list by vm.list.collectAsStateWithLifecycle()
    val rows = list
    var metric by rememberSaveable { mutableStateOf(TrendMetric.LN_RMSSD) }
    val zone = remember { ZoneId.systemDefault() }
    val locale = LocalConfiguration.current.locales[0]
    val hidden = LocalHrvHidden.current
    val trend = remember(rows, metric, hidden) { if (hidden) null else rows?.let { buildTrend(it, metric, zone, LocalDate.now(zone)) } }

    LazyColumn(contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Muted(stringResource(R.string.morning_trend_intro)) }
        item {
            OutlinedButton(onClick = { navigator.push(Route.MorningProtocol) }) { Text(stringResource(R.string.morning_protocol_change)) }
        }
        when {
            rows == null -> item { Muted("…") }
            rows.isEmpty() -> item { Muted(stringResource(R.string.morning_trend_empty)) }
            hidden -> {
                // Blind mode (spec 3.11): no chart, baseline or figure; the measurements with validity and notes stay.
                item { SectionCard(null) { BlindPlaceholder() } }
                item { Text(stringResource(R.string.morning_table), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                items(rows, key = { it.id }) { row ->
                    TableRow(row, locale, hidden = true, Modifier.clickable { navigator.push(Route.MorningResult(row.id)) })
                    HorizontalDivider()
                }
            }
            trend != null -> {
                item {
                    OutlinedButton(onClick = { navigator.push(Route.MorningNotes) }) { Text(stringResource(R.string.blind_compare_open)) }
                }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TrendMetric.entries.forEach { m ->
                            ChoiceChip(metric == m, onClick = { metric = m }, label = { Text(stringResource(metricLabel(m))) })
                        }
                    }
                }
                item { TrendChart(trend, metric, rows, zone, locale) }
                if (metric == TrendMetric.LN_RMSSD) item { BaselineCard(trend.baseline.lastOrNull(), locale) }
                item { MetricInfo(metric) }
                item { Text(stringResource(R.string.morning_table), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                items(rows, key = { it.id }) { row ->
                    TableRow(row, locale, hidden = false, Modifier.clickable { navigator.push(Route.MorningResult(row.id)) })
                    HorizontalDivider()
                }
            }
        }
    }
}

private fun metricLabel(m: TrendMetric): Int = when (m) {
    TrendMetric.RESTING_HR -> R.string.morning_resting_hr
    TrendMetric.LN_RMSSD -> R.string.metric_ln_rmssd
    TrendMetric.RMSSD -> R.string.metric_rmssd
}

private fun formatValue(m: TrendMetric, v: Double, locale: Locale): String = when (m) {
    TrendMetric.RESTING_HR -> "${fmt(locale, v, 0)} bpm"
    TrendMetric.LN_RMSSD -> fmt(locale, v, 2)
    TrendMetric.RMSSD -> "${fmt(locale, v, 0)} ms"
}

@Composable
private fun TrendChart(trend: TrendData, metric: TrendMetric, rows: List<MorningListRow>, zone: ZoneId, locale: Locale) {
    val res = LocalResources.current
    if (trend.values.isEmpty()) {
        Muted(stringResource(R.string.morning_trend_no_valid))
    }
    val label = stringResource(metricLabel(metric))
    val meanLabel = stringResource(R.string.morning_recent_mean)
    val rangeLabel = stringResource(R.string.morning_normal_range)
    val series = remember(trend) {
        buildList {
            add(ChartSeries(label, trend.values, maxGapX = DAY_MS * 3 / 2))
            if (metric == TrendMetric.LN_RMSSD) {
                add(ChartSeries(meanLabel, trend.recentMean, maxGapX = DAY_MS * 3 / 2, emphasis = SeriesEmphasis.SECONDARY))
                add(ChartSeries(rangeLabel, trend.lower, maxGapX = DAY_MS * 3 / 2, emphasis = SeriesEmphasis.MARKER, selectable = false))
                add(ChartSeries(rangeLabel, trend.upper, maxGapX = DAY_MS * 3 / 2, emphasis = SeriesEmphasis.MARKER, selectable = false))
            }
        }.filter { it.points.isNotEmpty() }
    }
    if (series.isEmpty()) return
    val start = trend.firstX - DAY_MS
    val end = trend.lastX + DAY_MS
    val viewport = rememberChartViewport(start, end, 3 * DAY_MS)
    val axis = remember(locale) { CalendarAxis(zone, locale) }
    val unit = when (metric) {
        TrendMetric.RESTING_HR -> "bpm"
        TrendMetric.LN_RMSSD -> "ln ms"
        TrendMetric.RMSSD -> "ms"
    }
    val byDay = remember(rows) { rows.groupBy { it.localDate } }
    val baselineByDay = remember(trend) { trend.baseline.associateBy { it.date } }
    val changes = remember(trend) { trend.protocolChanges.toSet() }
    TimeSeriesChart(
        series = series,
        viewport = viewport,
        xAxis = axis,
        yUnit = unit,
        description = stringResource(R.string.morning_chart_description, label, trend.values.size, trend.invalidDays.size),
        bands = trend.invalidDays,
        markers = trend.protocolChanges,
        height = 220.dp,
        tooltip = { sel ->
            val date = Instant.ofEpochMilli(sel.x).atZone(zone).toLocalDate()
            buildList {
                add(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date))
                val day = byDay[date.toString()].orEmpty().sortedBy { it.startUtcMs }
                if (day.isEmpty()) add(res.getString(R.string.morning_tip_no_measurement))
                for (r in day) {
                    val v = r.value(metric)
                    val what = if (v != null) formatValue(metric, v, locale) else res.getString(R.string.morning_tip_invalid, shortReasonText(res, r.validity))
                    add(res.getString(R.string.morning_tip_measurement, Format.time(r.startUtcMs, zone), what, r.protocolVersion))
                    if (r.startUtcMs in changes) add(res.getString(R.string.morning_tip_protocol_change, r.protocolVersion))
                }
                if (metric == TrendMetric.LN_RMSSD) {
                    baselineByDay[date]?.let { b ->
                        b.recentMean?.let { add(res.getString(R.string.morning_tip_mean, fmt(locale, it, 2), b.recentCount)) }
                        if (b.lower != null && b.upper != null) add(res.getString(R.string.morning_tip_range, fmt(locale, b.lower!!, 2), fmt(locale, b.upper!!, 2)))
                    }
                }
            }
        },
    )
    Muted(stringResource(if (metric == TrendMetric.LN_RMSSD) R.string.morning_chart_legend_ln else R.string.morning_chart_legend))
}

/** One line for a measurement whose HRV figures are not valid; with the resting heart rate if that is shown. */
internal fun invalidSummary(res: android.content.res.Resources, row: MorningListRow, locale: java.util.Locale): String =
    if (row.restingHrShown()) {
        res.getString(R.string.morning_resting_hr_only, "${fmt(locale, row.restingHrBpm!!, 0)} bpm", shortReasonText(res, row.validity))
    } else {
        res.getString(R.string.morning_tip_invalid, shortReasonText(res, row.validity))
    }

internal fun shortReasonText(res: android.content.res.Resources, validity: String?): String = res.getString(
    when (validity) {
        MorningValidity.INTERRUPTED.name -> R.string.morning_short_interrupted
        MorningValidity.NO_RR.name -> R.string.morning_short_no_rr
        MorningValidity.TOO_MANY_ARTIFACTS.name -> R.string.morning_short_artifacts
        MorningValidity.TOO_SHORT.name -> R.string.morning_short_short
        else -> R.string.morning_short_pending
    },
)

/** Where the recent mean lies, said neutrally; or which condition is still missing. */
@Composable
private fun BaselineCard(b: BaselineDay?, locale: Locale) {
    val p = BaselineParams()
    SectionCard(stringResource(R.string.morning_baseline)) {
        when {
            b == null -> Muted(stringResource(R.string.morning_baseline_none))
            b.recentMean == null -> Text(
                stringResource(R.string.morning_baseline_recent_missing, p.minRecentValues, p.recentDays, b.recentCount),
                style = MaterialTheme.typography.bodyMedium,
            )
            b.centre == null -> Text(
                stringResource(R.string.morning_baseline_reference_missing, fmt(locale, b.recentMean!!, 2), p.minReferenceValues, p.referenceDays, b.referenceCount, b.protocolVersion),
                style = MaterialTheme.typography.bodyMedium,
            )
            else -> {
                val where = stringResource(
                    when (b.position) {
                        BaselinePosition.BELOW -> R.string.morning_position_below
                        BaselinePosition.ABOVE -> R.string.morning_position_above
                        else -> R.string.morning_position_within
                    },
                )
                Text(
                    stringResource(R.string.morning_baseline_value, fmt(locale, b.recentMean!!, 2), b.recentCount, fmt(locale, b.lower!!, 2), fmt(locale, b.upper!!, 2), where),
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                )
                Muted(stringResource(R.string.morning_baseline_reference, b.referenceCount, fmt(locale, b.centre!!, 2), fmt(locale, b.spread!!, 3), b.protocolVersion))
            }
        }
        Muted(stringResource(R.string.morning_baseline_neutral))
        MetricRow(
            stringResource(R.string.morning_baseline_how),
            "",
            null,
            stringResource(
                R.string.explain_morning_baseline,
                p.recentDays, p.minRecentValues, p.referenceDays, p.minReferenceValues, fmt(locale, p.bandWidth, 1), BaselineParams.VERSION,
            ),
        )
    }
}

@Composable
private fun MetricInfo(metric: TrendMetric) {
    val p = BaselineParams()
    MetricRow(
        stringResource(R.string.morning_about_metric, stringResource(metricLabel(metric))),
        "",
        null,
        when (metric) {
            TrendMetric.RESTING_HR -> stringResource(R.string.explain_morning_resting_hr_trend)
            TrendMetric.LN_RMSSD -> stringResource(R.string.explain_morning_ln_rmssd)
            TrendMetric.RMSSD -> stringResource(R.string.explain_morning_rmssd_trend, p.recentDays)
        },
    )
}

@Composable
private fun TableRow(row: MorningListRow, locale: Locale, hidden: Boolean, modifier: Modifier) {
    val res = LocalResources.current
    val zone = runCatching { ZoneId.of(row.timeZone) }.getOrDefault(ZoneId.systemDefault())
    Column(modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val posture = row.posture?.let { runCatching { Posture.valueOf(it) }.getOrNull() }
        Text(
            listOfNotNull(
                Format.dateTime(row.startUtcMs, zone),
                stringResource(R.string.morning_protocol_short, row.protocolVersion),
                posture?.let { stringResource(postureLabel(it)) },
            ).joinToString(" · "),
            style = MaterialTheme.typography.titleSmall,
        )
        if (hidden) {
            Text(blindSummary(res, row), style = MaterialTheme.typography.bodyMedium)
        } else if (row.isValid()) {
            Text(
                listOfNotNull(
                    row.restingHrBpm?.let { "${fmt(locale, it, 0)} bpm" },
                    row.rmssdMs?.let { "RMSSD ${fmt(locale, it, 0)} ms" },
                    row.lnRmssd?.let { "ln ${fmt(locale, it, 2)}" },
                    row.artifactPercent?.let { stringResource(R.string.morning_table_artifacts, Format.share(it, locale)) },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium.tabular(),
            )
        } else {
            Text(
                invalidSummary(res, row, locale),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Note projection (spec 3.11): the note as written blind, and a later edit marked as such.
        val blindNote = row.blindNote.takeIf { row.blind }
        if (blindNote != null) Muted(stringResource(R.string.blind_table_note, blindNote))
        val later = BlindNotes.laterNote(NoteFields(row.note, row.blindNote, row.blindNoteUtcMs, row.noteEditedUtcMs), row.blind)
        if (later != null) Muted(if (blindNote != null) stringResource(R.string.blind_table_later, later) else later)
        // The feeling rating the same way: as given blind, and a later change marked as such.
        val blindFeeling = row.blindFeeling.takeIf { row.blind }
        if (blindFeeling != null) Muted(stringResource(R.string.feeling_table_blind, feelingText(res, blindFeeling)))
        val laterFeeling = BlindNotes.laterFeeling(FeelingFields(row.feeling, row.blindFeeling, row.blindFeelingUtcMs, row.feelingEditedUtcMs), row.blind)
        if (laterFeeling != null) {
            Muted(stringResource(if (blindFeeling != null) R.string.feeling_table_later else R.string.feeling_table, feelingText(res, laterFeeling)))
        }
    }
}
