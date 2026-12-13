package malteish.athlete.ui.morning

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt
import malteish.athlete.R
import malteish.athlete.hrv.BaselineParams
import malteish.athlete.hrv.HrvParams
import malteish.athlete.hrv.MorningParams
import malteish.athlete.hrv.MorningValidity
import malteish.athlete.hrv.RawStatus
import malteish.athlete.hrv.RrCorrectionParams
import malteish.athlete.morning.MeasurementState
import malteish.athlete.morning.MorningCheck
import malteish.athlete.morning.MorningDetails
import malteish.athlete.morning.UnusableReason
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Format
import malteish.athlete.ui.HIDDEN
import malteish.athlete.ui.LocalHrvHidden
import malteish.athlete.ui.LocalNavigator
import malteish.athlete.ui.MetricRow
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.chart.ChartBand
import malteish.athlete.ui.strength.NoteField
import malteish.athlete.ui.chart.ChartPoint
import malteish.athlete.ui.chart.ChartSeries
import malteish.athlete.ui.chart.ElapsedTimeAxis
import malteish.athlete.ui.chart.SeriesEmphasis
import malteish.athlete.ui.chart.SeriesStyle
import malteish.athlete.ui.chart.TimeSeriesChart
import malteish.athlete.ui.chart.rememberChartViewport

/**
 * The result of one morning measurement: whether it is usable (with a retry when not), how one feels as a rating and a
 * note, then figures with their origin, corrections and the RR chart. Everything but the figures, the quality figures
 * and the chart is shown also while HRV values are hidden (spec 3.11).
 */
@Composable
fun MorningResultScreen(id: String, vm: MorningViewModel, onDeleted: () -> Unit) {
    val hidden = LocalHrvHidden.current
    val check by produceState<MorningCheck?>(null, id) { value = vm.check(id) }
    var details by remember(id) { mutableStateOf<MorningDetails?>(null) }
    LaunchedEffect(id) { details = vm.details(id) }
    // The note and rating follow the row as stored.
    val row by remember(id) { vm.observedRow(id) }.collectAsStateWithLifecycle(ObservedRow.Pending)
    val m = when (val r = row) {
        ObservedRow.Deleted -> {
            DeletedMeanwhile(onDeleted)
            return
        }
        ObservedRow.Pending -> null
        is ObservedRow.Present -> r.row
    }
    val c0 = check
    if (m == null || c0 == null) {
        Muted("…", Modifier.padding(16.dp))
        return
    }
    val locale = LocalConfiguration.current.locales[0]
    val zone = runCatching { ZoneId.of(m.timeZone) }.getOrDefault(ZoneId.systemDefault())
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val navigator = LocalNavigator.current

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(Format.dateTime(m.startUtcMs, zone), style = MaterialTheme.typography.titleLarge)
        SectionCard(stringResource(R.string.morning_check_title)) {
            val u = c0.usability
            if (u.valid) {
                Text(stringResource(R.string.morning_usable), style = MaterialTheme.typography.titleSmall)
            } else {
                Text(stringResource(R.string.morning_not_usable), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(reasonText(u.reason)), style = MaterialTheme.typography.bodyMedium)
                if (navigator != null && u.reason != UnusableReason.PENDING) {
                    Button(onClick = { navigator.replaceTop(Route.Morning) }) { Text(stringResource(R.string.morning_retry)) }
                }
            }
        }
        SectionCard(stringResource(R.string.feeling_title)) {
            FeelingPicker(m.feeling) { vm.setFeeling(id, it) }
            NoteField(m.note.orEmpty(), stringResource(R.string.morning_note)) { vm.setNote(id, it) }
        }
        val d = details
        SectionCard(stringResource(R.string.morning_figures)) {
            if (hidden) {
                Muted(HIDDEN)
            } else if (d == null) {
                Muted("…")
            } else {
                Figures(d, locale)
            }
        }
        if (!hidden && d != null) {
            Quality(d, locale)
            SectionCard(stringResource(R.string.hrv_chart_rr)) { ResultTachogram(d) }
        }
        c0.protocol?.let { p ->
            SectionCard(stringResource(R.string.morning_protocol_title, p.version)) {
                ProtocolLines(p.protocol)
                Muted(stringResource(R.string.morning_window_times, Format.time(m.windowStartUtcMs, zone), Format.time(m.windowEndUtcMs, zone)))
                m.sensorName?.let { Muted(stringResource(R.string.morning_sensor, it)) }
                if (m.state == MeasurementState.INTERRUPTED.name) Muted(stringResource(R.string.morning_interrupted))
                if (navigator != null) {
                    OutlinedButton(onClick = { navigator.push(Route.MorningProtocol) }) { Text(stringResource(R.string.morning_protocol_change)) }
                }
            }
        }
        Muted(stringResource(R.string.morning_versions, RrCorrectionParams.VERSION, HrvParams.VERSION, MorningParams.VERSION, BaselineParams.VERSION))
        OutlinedButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.morning_delete)) }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.morning_delete_title)) },
            text = { Text(stringResource(R.string.morning_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.delete(id, onDeleted)
                }) { Text(stringResource(R.string.morning_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** Resting heart rate and HRV figures with their origin; the reason in detail when not valid. */
@Composable
private fun Figures(d: MorningDetails, locale: Locale) {
    val r = d.result
    val maxPct = r.params.hrv.maxArtifactPercent.roundToInt()
    val minStretchS = (r.params.requiredStretchMs(r.windowEndMs - r.windowStartMs) / 1000).toInt()
    val invalid = stringResource(R.string.hrv_invalid)
    if (!r.isValid) {
        Text(stringResource(if (r.restingHrValid) R.string.morning_hrv_not_valid_title else R.string.morning_not_valid_title), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleSmall)
        Text(validityReason(r.validity, maxPct, r.correction.artifactPercent, minStretchS, locale), style = MaterialTheme.typography.bodyMedium)
    }
    MetricRow(
        stringResource(R.string.morning_resting_hr),
        if (r.restingHrValid) r.restingHrBpm?.let { "${fmt(locale, it, 0)} bpm" } ?: "–" else invalid,
        stringResource(R.string.origin_calculated_rr),
        stringResource(R.string.explain_morning_resting_hr, d.protocol.protocol.measurementS, minStretchS),
    )
    MetricRow(
        stringResource(R.string.metric_rmssd),
        if (r.isValid) r.rmssdMs?.let { "${fmt(locale, it, 0)} ms" } ?: "–" else invalid,
        stringResource(R.string.origin_calculated_rr),
        stringResource(R.string.explain_morning_rmssd, maxPct, minStretchS),
    )
    MetricRow(
        stringResource(R.string.metric_ln_rmssd),
        if (r.isValid) r.lnRmssd?.let { fmt(locale, it, 2) } ?: "–" else invalid,
        stringResource(R.string.origin_calculated_rr),
        stringResource(R.string.explain_morning_ln_rmssd),
    )
}

/** Corrections, analysed time and longest stretch. */
@Composable
private fun Quality(d: MorningDetails, locale: Locale) {
    val c = d.result.correction
    val minStretchS = (d.result.params.requiredStretchMs(d.result.windowEndMs - d.result.windowStartMs) / 1000).toInt()
    SectionCard(stringResource(R.string.morning_quality_title)) {
        MetricRow(
            stringResource(R.string.metric_rr_corrections),
            stringResource(R.string.hrv_corrections_value, c.artifactRawCount, c.consideredRawCount, Format.share(c.artifactPercent ?: 0.0, locale)),
            null,
            stringResource(
                R.string.explain_rr_corrections,
                (RrCorrectionParams().minBeatChange * 100).roundToInt(), RrCorrectionParams().medianWindow,
                RrCorrectionParams().minRrMs.roundToInt(), RrCorrectionParams().maxRrMs.roundToInt(),
                (RrCorrectionParams().gapToleranceMs / 1000).toInt(), RrCorrectionParams().minSegmentBeats, RrCorrectionParams.VERSION,
            ),
        )
        listOf(
            R.string.rr_kind_missed to c.count(RawStatus.MISSED_SPLIT),
            R.string.rr_kind_extra to c.count(RawStatus.EXTRA_MERGED),
            R.string.rr_kind_long to c.count(RawStatus.LONG_REPLACED),
            R.string.rr_kind_short to c.count(RawStatus.SHORT_REPLACED),
            R.string.rr_kind_impossible to c.count(RawStatus.REMOVED_IMPOSSIBLE),
            R.string.rr_kind_no_contact to c.count(RawStatus.NO_CONTACT),
            R.string.rr_kind_short_segment to c.count(RawStatus.SHORT_SEGMENT),
        ).filter { it.second > 0 }.forEach { (res, n) -> Muted(stringResource(res, n)) }
        MetricRow(
            stringResource(R.string.metric_hrv_valid), Format.duration(c.validMs.toLong()),
            stringResource(R.string.origin_calculated), stringResource(R.string.explain_hrv_valid, RrCorrectionParams().minSegmentBeats),
        )
        MetricRow(
            stringResource(R.string.metric_hrv_longest), Format.duration(c.longestSegmentMs.toLong()),
            stringResource(R.string.origin_calculated), stringResource(R.string.explain_morning_longest, minStretchS),
        )
    }
}

/** The measurement shown was deleted meanwhile (here or elsewhere): says so and closes the screen. */
@Composable
fun DeletedMeanwhile(onDeleted: () -> Unit) {
    LaunchedEffect(Unit) { onDeleted() }
    Muted(stringResource(R.string.morning_deleted_meanwhile), Modifier.padding(16.dp))
}

/** Why a measurement is not usable, in plain words. */
fun reasonText(reason: UnusableReason?): Int = when (reason) {
    UnusableReason.POOR_CONTACT -> R.string.unusable_reason_contact
    UnusableReason.SIGNAL_DISTURBED -> R.string.unusable_reason_signal
    UnusableReason.TOO_SHORT -> R.string.unusable_reason_short
    UnusableReason.INTERRUPTED -> R.string.unusable_reason_interrupted
    UnusableReason.NO_BEATS -> R.string.unusable_reason_no_beats
    UnusableReason.PENDING, null -> R.string.unusable_reason_pending
}

/** The same reasons as [reasonText], short, for one line on Today and in the tables. */
fun shortReason(reason: UnusableReason?): Int = when (reason) {
    UnusableReason.POOR_CONTACT -> R.string.unusable_short_contact
    UnusableReason.SIGNAL_DISTURBED -> R.string.unusable_short_signal
    UnusableReason.TOO_SHORT -> R.string.unusable_short_short
    UnusableReason.INTERRUPTED -> R.string.unusable_short_interrupted
    UnusableReason.NO_BEATS -> R.string.unusable_short_no_beats
    UnusableReason.PENDING, null -> R.string.unusable_short_pending
}

@Composable
fun validityReason(v: MorningValidity, maxPct: Int, artifactPercent: Double?, minStretchS: Int, locale: Locale): String = when (v) {
    MorningValidity.VALID -> ""
    MorningValidity.INTERRUPTED -> stringResource(R.string.morning_reason_interrupted)
    MorningValidity.NO_RR -> stringResource(R.string.morning_reason_no_rr)
    MorningValidity.TOO_MANY_ARTIFACTS -> stringResource(R.string.morning_reason_artifacts, maxPct, Format.share(artifactPercent ?: 0.0, locale), minStretchS)
    MorningValidity.TOO_SHORT -> stringResource(R.string.morning_reason_short, minStretchS)
}

fun fmt(locale: Locale, v: Double, decimals: Int): String = String.format(locale, "%.${decimals}f", v)

private fun statusLabel(s: RawStatus): Int = when (s) {
    RawStatus.KEPT -> R.string.rr_status_kept
    RawStatus.MISSED_SPLIT -> R.string.rr_status_missed
    RawStatus.EXTRA_MERGED -> R.string.rr_status_extra
    RawStatus.LONG_REPLACED -> R.string.rr_status_long
    RawStatus.SHORT_REPLACED -> R.string.rr_status_short
    RawStatus.REMOVED_IMPOSSIBLE -> R.string.rr_status_impossible
    RawStatus.NO_CONTACT -> R.string.rr_status_no_contact
    RawStatus.SHORT_SEGMENT -> R.string.rr_status_short_segment
    RawStatus.INACTIVE -> R.string.morning_rr_status_outside
}

/** The whole recording: as received (settling shaded) or corrected (window only), corrected beats as rings. */
@Composable
private fun ResultTachogram(d: MorningDetails) {
    val res = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    var raw by rememberSaveable { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip(!raw, onClick = { raw = false }, label = { Text(stringResource(R.string.hrv_show_corrected)) })
        ChoiceChip(raw, onClick = { raw = true }, label = { Text(stringResource(R.string.hrv_show_raw)) })
    }
    val c = d.result.correction
    val label = stringResource(R.string.hrv_chart_rr)
    val markerLabel = stringResource(R.string.hrv_marker)
    val nn = remember(d) { c.segments.flatMap { it.beats } }
    val series = remember(d, raw) {
        if (raw) {
            listOf(
                ChartSeries(label, c.raw.map { ChartPoint(it.timeMs, it.rrMs) }, maxGapX = RR_GAP_MS),
                ChartSeries(
                    markerLabel,
                    c.raw.filter { it.status != RawStatus.KEPT && it.status != RawStatus.INACTIVE }.map { ChartPoint(it.timeMs, it.rrMs) },
                    maxGapX = RR_GAP_MS, style = SeriesStyle.POINTS, emphasis = SeriesEmphasis.MARKER, selectable = false,
                ),
            )
        } else {
            listOf(
                ChartSeries(label, c.segments.flatMap { s -> s.beats.mapIndexed { i, b -> ChartPoint(b.timeMs, b.nnMs, gapBefore = i == 0) } }, maxGapX = RR_GAP_MS),
                ChartSeries(
                    markerLabel,
                    nn.filter { it.corrected }.map { ChartPoint(it.timeMs, it.nnMs) },
                    maxGapX = RR_GAP_MS, style = SeriesStyle.POINTS, emphasis = SeriesEmphasis.MARKER, selectable = false,
                ),
            )
        }
    }
    if (series[0].points.isEmpty()) {
        Muted(stringResource(R.string.hrv_no_segments))
        return
    }
    val m = d.measurement
    val end = maxOf(m.endUtcMs ?: m.windowEndUtcMs, series[0].points.last().x)
    val viewport = rememberChartViewport(m.startUtcMs, end, 5_000)
    val axis = remember(m.startUtcMs) { ElapsedTimeAxis(m.startUtcMs) }
    val ys = series[0].points.map { it.y }
    TimeSeriesChart(
        series = series,
        viewport = viewport,
        xAxis = axis,
        yUnit = "ms",
        description = stringResource(R.string.chart_rr_description, ys.min().roundToInt(), ys.max().roundToInt()),
        bands = if (m.windowStartUtcMs > m.startUtcMs) listOf(ChartBand(m.startUtcMs, m.windowStartUtcMs)) else emptyList(),
        tooltip = { sel ->
            val hit = sel.hit(0) ?: return@TimeSeriesChart listOf(res.getString(R.string.tip_gap))
            val (time, ms, status) = if (raw) {
                c.raw[hit.pointIndex].let { Triple(it.timeMs, it.rrMs, it.status) }
            } else {
                nn[hit.pointIndex].let { Triple(it.timeMs, it.nnMs, it.source) }
            }
            listOf(
                res.getString(R.string.tip_rr_value, fmt(locale, ms, 0), (60_000 / ms).roundToInt()),
                res.getString(R.string.morning_tip_time, Format.duration(time - m.startUtcMs)),
                res.getString(if (raw) R.string.tip_source_rr_raw else R.string.tip_source_rr_corrected),
                res.getString(R.string.tip_rr_status, res.getString(statusLabel(status))),
            )
        },
    )
    Muted(stringResource(if (raw) R.string.morning_rr_legend_raw else R.string.hrv_rr_legend))
}

/** Beats further apart than this are drawn as a gap; the longest possible interval is 3 s. */
private const val RR_GAP_MS = 3_500L
