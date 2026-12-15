package malteish.athlete.ui.morning

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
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
import malteish.athlete.morning.MorningDetails
import malteish.athlete.morning.UnusableReason
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Format
import malteish.athlete.ui.LocalHrvHidden
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.MetricRow
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Route
import malteish.athlete.ui.Signal
import malteish.athlete.ui.SignalLabel
import malteish.athlete.ui.Tab
import malteish.athlete.ui.tabular
import malteish.athlete.ui.chart.ChartBand
import malteish.athlete.ui.chart.ChartPoint
import malteish.athlete.ui.chart.ChartSeries
import malteish.athlete.ui.chart.ElapsedTimeAxis
import malteish.athlete.ui.chart.SeriesEmphasis
import malteish.athlete.ui.chart.SeriesStyle
import malteish.athlete.ui.chart.TimeSeriesChart
import malteish.athlete.ui.chart.rememberChartViewport
import malteish.athlete.ui.strength.NoteField

/** The technical outcome and the optional self-report have separate status and controls. */
@Composable
fun MorningResultScreen(route: Route.MorningResult, vm: MorningViewModel, navigator: Navigator, onDeleted: () -> Unit) {
    val id = route.id
    val hidden = LocalHrvHidden.current
    val check by remember(id) { vm.check(id) }.collectAsStateWithLifecycle(null)
    var details by remember(id) { mutableStateOf<MorningDetails?>(null) }
    LaunchedEffect(id, check?.usability, hidden) {
        if (!hidden && check != null) details = vm.details(id)
    }
    val observed by remember(id) { vm.observedRow(id) }.collectAsStateWithLifecycle(ObservedRow.Pending)
    val m = (observed as? ObservedRow.Present)?.row
    val currentCheck = check
    val canRetry = currentCheck?.usability?.let { !it.valid && it.reason != UnusableReason.PENDING } == true
    val locale = LocalConfiguration.current.locales[0]
    val d = details

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (m == null || currentCheck == null) {
                if (observed == ObservedRow.Deleted) DeletedMeanwhile(onDeleted)
                else Muted(stringResource(R.string.ux_loading))
                return@Column
            }
            val zone = runCatching { ZoneId.of(m.timeZone) }.getOrDefault(ZoneId.systemDefault())
            val today = Instant.ofEpochMilli(vm.nowUtcMs()).atZone(zone).toLocalDate()
            val measuredDay = Instant.ofEpochMilli(m.startUtcMs).atZone(zone).toLocalDate()
            val time = Format.shortTime(m.startUtcMs, zone)
            val date = when (measuredDay) {
                today -> stringResource(R.string.ux_today_at, time)
                today.minusDays(1) -> stringResource(R.string.ux_yesterday_at, time)
                else -> Format.dateTime(m.startUtcMs, zone)
            }
            val usability = currentCheck.usability
            val pending = usability.reason == UnusableReason.PENDING
            SignalLabel(
                when { usability.valid -> Signal.READY; pending -> Signal.WAITING; else -> Signal.WARNING },
                stringResource(when { usability.valid -> R.string.ux_success; pending -> R.string.ux_pending; else -> R.string.morning_not_usable }),
                date + " · " + stringResource(R.string.ux_saved), prominent = true,
            )
            if (canRetry) {
                Text(stringResource(reasonText(usability.reason)), style = MaterialTheme.typography.bodyMedium)
            }
            if (!hidden && d != null) {
                val r = d.result
                val hrv = r.rmssdMs?.takeIf { r.isValid }
                val resting = r.restingHrBpm?.takeIf { r.restingHrValid }
                if (hrv != null || resting != null) Surface(
                    shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (hrv != null) Reading(stringResource(R.string.metric_rmssd), fmt(locale, hrv, 0) + " ms")
                        if (resting != null) Reading(stringResource(R.string.morning_resting_hr), fmt(locale, resting, 0) + " bpm")
                    }
                }
            }

            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    stringResource(R.string.feeling_title), Modifier.padding(vertical = 12.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                if (m.feeling == null) Muted(stringResource(R.string.ux_optional), Modifier.padding(vertical = 14.dp))
                else TextButton(
                    onClick = { vm.setFeeling(id, null) }, modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.ux_clear)) }
            }
            FeelingPicker(m.feeling) { vm.setFeeling(id, it) }
            Disclosure(
                stringResource(if (m.note.isNullOrBlank()) R.string.ux_add_note else R.string.morning_note),
                summary = m.note?.takeIf { it.isNotBlank() }, icon = R.drawable.ic_note,
            ) {
                NoteField(m.note.orEmpty(), stringResource(R.string.morning_note)) { vm.setNote(id, it) }
            }
            Disclosure(stringResource(R.string.ux_details), icon = R.drawable.ic_book) {
                currentCheck.protocol?.let { p ->
                    Text(stringResource(R.string.morning_protocol_title, p.version), style = MaterialTheme.typography.titleSmall)
                    ProtocolLines(p.protocol)
                    Muted(stringResource(R.string.morning_window_times, Format.shortTime(m.windowStartUtcMs, zone), Format.shortTime(m.windowEndUtcMs, zone)))
                }
                m.sensorName?.let { Muted(stringResource(R.string.morning_sensor, it)) }
                if (m.state == MeasurementState.INTERRUPTED.name) Muted(stringResource(R.string.morning_interrupted))
                if (!hidden && d != null) {
                    Disclosure(stringResource(R.string.morning_figures), icon = R.drawable.ic_pulse) { Figures(d, locale) }
                    Quality(d, locale)
                    Disclosure(stringResource(R.string.hrv_chart_rr), icon = R.drawable.ic_trend) { ResultTachogram(d) }
                }
                Muted(stringResource(R.string.morning_versions, RrCorrectionParams.VERSION, HrvParams.VERSION, MorningParams.VERSION, BaselineParams.VERSION))
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val split = canRetry && LocalDensity.current.fontScale <= 1.15f
            val button = Modifier.fillMaxWidth(if (split) 0.48f else 1f).heightIn(min = 56.dp)
            val finish = { navigator.finishMorningResult(route) }
            val label = stringResource(if (route.fromTrend) R.string.ux_to_trend else R.string.ux_done)
            if (canRetry) {
                TextButton(onClick = finish, modifier = button) {
                    Text(label, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
                }
                Button(
                    onClick = { retryMeasurement(navigator) }, modifier = button,
                    contentPadding = PaddingValues(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.tertiary, contentColor = MaterialTheme.colorScheme.onTertiary,
                    ),
                ) { Text(stringResource(R.string.morning_retry), style = MaterialTheme.typography.titleMedium) }
            } else {
                Button(onClick = finish, modifier = button) {
                    Text(label, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun Reading(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleSmall.tabular())
    }
}

@Composable
fun MorningResultMenu(route: Route.MorningResult, vm: MorningViewModel, navigator: Navigator) {
    var open by rememberSaveable(route.id) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(route.id) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more), stringResource(R.string.ux_more_options))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (!route.fromTrend) DropdownMenuItem(
                text = { Text(stringResource(R.string.ux_to_trend)) },
                onClick = { open = false; navigator.openMorningTrend() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.morning_retry)) },
                onClick = { open = false; retryMeasurement(navigator) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.morning_protocol_change)) },
                onClick = { open = false; navigator.push(Route.MorningProtocol) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.morning_delete), color = MaterialTheme.colorScheme.error) },
                onClick = { open = false; confirmDelete = true },
            )
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.morning_delete_title)) },
        text = { Text(stringResource(R.string.morning_delete_text)) },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                vm.delete(route.id) { if (navigator.current == route) navigator.finishMorningResult(route) }
            }) { Text(stringResource(R.string.morning_delete)) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private fun retryMeasurement(navigator: Navigator) {
    navigator.selectTab(Tab.START)
    navigator.push(Route.Morning)
}

internal fun usabilitySummary(res: android.content.res.Resources, row: malteish.athlete.data.MorningListRow): String {
    val usability = malteish.athlete.morning.Usability.of(row.validity, row.noContactCount)
    return if (usability.valid) res.getString(R.string.morning_usable)
    else res.getString(R.string.morning_not_usable_short, res.getString(shortReason(usability.reason)))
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
    Disclosure(stringResource(R.string.morning_quality_title)) {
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
