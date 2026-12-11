package malteish.athlete.ui

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import malteish.athlete.R
import malteish.athlete.hrv.HrvParams
import malteish.athlete.hrv.HrvResult
import malteish.athlete.hrv.HrvValidity
import malteish.athlete.hrv.NnBeat
import malteish.athlete.hrv.RawBeat
import malteish.athlete.hrv.RawStatus
import malteish.athlete.hrv.RrCorrectionParams
import malteish.athlete.hrv.RmssdWindow
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.SessionDetails
import malteish.athlete.recording.covers
import malteish.athlete.ui.chart.ChartBand
import malteish.athlete.ui.chart.ChartPoint
import malteish.athlete.ui.chart.ChartSelection
import malteish.athlete.ui.chart.ChartSeries
import malteish.athlete.ui.chart.ChartViewport
import malteish.athlete.ui.chart.ElapsedTimeAxis
import malteish.athlete.ui.chart.SeriesEmphasis
import malteish.athlete.ui.chart.SeriesStyle
import malteish.athlete.ui.chart.TimeSeriesChart

/** End of the session charts' time axis: the session end, or the last heart-rate value if it is later. */
internal fun chartEndMs(d: SessionDetails): Long = maxOf(d.endUtcMs, d.hr.lastOrNull()?.utcMs?.plus(1) ?: 0L)

/**
 * Paused or interrupted time between the start and [end]: everything outside the active intervals. Takes the end
 * from [d], not from the viewport, whose domain is only updated after composition and would lag one refresh.
 */
internal fun pausedBands(d: SessionDetails, end: Long = chartEndMs(d)): List<ChartBand> {
    val bands = mutableListOf<ChartBand>()
    var cursor = d.session.startUtcMs
    for (iv in d.active) {
        if (iv.startMs > cursor) bands += ChartBand(cursor, iv.startMs)
        cursor = maxOf(cursor, iv.endMs)
    }
    if (end > cursor) bands += ChartBand(cursor, end)
    return bands
}

/** Elapsed time since the session start and wall clock in the session's zone. */
private fun Resources.timeLine(d: SessionDetails, x: Long, zone: ZoneId) =
    getString(R.string.tip_time, Format.duration(x - d.session.startUtcMs), Format.time(x, zone))

/** Heart rate over session time with tooltips (spec 3.8). Shares [viewport] with the other session charts. */
@Composable
internal fun HrChart(d: SessionDetails, viewport: ChartViewport, zone: ZoneId) {
    val valid: List<HrPoint> = remember(d) { d.hr.filter { it.valid }.sortedBy { it.utcMs } }
    if (valid.isEmpty()) {
        Muted(stringResource(R.string.detail_no_hr))
        return
    }
    val res = LocalResources.current
    val label = stringResource(R.string.detail_hr_curve)
    val series = remember(d) { listOf(ChartSeries(label, valid.map { ChartPoint(it.utcMs, it.bpm.toDouble()) }, maxGapX = HR_GAP_MS)) }
    val bands = remember(d) { pausedBands(d) }
    val axis = remember(d.session.startUtcMs) { ElapsedTimeAxis(d.session.startUtcMs) }
    val description = stringResource(
        R.string.chart_hr_description, valid.minOf { it.bpm }, valid.maxOf { it.bpm }, Format.duration(d.endUtcMs - d.session.startUtcMs),
    )
    TimeSeriesChart(
        series = series,
        viewport = viewport,
        xAxis = axis,
        yUnit = stringResource(R.string.unit_bpm),
        description = description,
        bands = bands,
        tooltip = { sel -> hrTooltip(res, d, valid, sel, zone) },
    )
    Muted(stringResource(R.string.chart_hr_legend))
}

private fun hrTooltip(res: Resources, d: SessionDetails, valid: List<HrPoint>, sel: ChartSelection, zone: ZoneId): List<String> {
    val hit = sel.hit(0) ?: return listOf(res.getString(R.string.tip_gap), res.timeLine(d, sel.x, zone))
    val p = valid[hit.pointIndex]
    return listOfNotNull(
        res.getString(R.string.tip_bpm, p.bpm),
        res.timeLine(d, p.utcMs, zone),
        d.session.sensorName?.let { res.getString(R.string.tip_source_strap_named, it) } ?: res.getString(R.string.tip_source_strap),
        res.getString(if (p.contact == true) R.string.tip_contact_yes else R.string.tip_contact_unknown),
        if (d.active.covers(p.utcMs)) null else res.getString(R.string.tip_paused),
    )
}

private enum class HrvChart { RR, RMSSD }

/** HRV figures with info sheets, and the RR or rolling RMSSD chart on the shared time axis. */
@Composable
internal fun HrvSection(d: SessionDetails, hrv: HrvResult, viewport: ChartViewport, zone: ZoneId) {
    val locale = LocalConfiguration.current.locales[0]
    val c = hrv.correction
    val cp = c.params
    val hp = hrv.params
    val maxPct = hp.maxArtifactPercent.roundToInt()
    Muted(stringResource(R.string.hrv_intro))

    val invalid = stringResource(R.string.hrv_invalid)
    MetricRow(
        stringResource(R.string.metric_rmssd),
        if (hrv.isValid) hrv.rmssdMs?.let { "${fmt(locale, it, 0)} ms" } ?: "–" else invalid,
        stringResource(R.string.origin_calculated_rr),
        stringResource(R.string.explain_rmssd, maxPct, (hp.minValidMs / 1000).toInt(), RrCorrectionParams.VERSION, HrvParams.VERSION),
    )
    when (hrv.validity) {
        HrvValidity.TOO_MANY_ARTIFACTS -> Muted(stringResource(R.string.hrv_reason_artifacts, maxPct, Format.share(c.artifactPercent ?: 0.0, locale)))
        HrvValidity.TOO_SHORT -> Muted(stringResource(R.string.hrv_reason_short, (hp.minValidMs / 1000).toInt()))
        HrvValidity.NO_RR -> Muted(stringResource(R.string.hrv_reason_none, cp.minSegmentBeats))
        HrvValidity.VALID -> Unit
    }
    MetricRow(
        stringResource(R.string.metric_ln_rmssd),
        if (hrv.isValid) hrv.lnRmssd?.let { fmt(locale, it, 2) } ?: "–" else invalid,
        stringResource(R.string.origin_calculated_rr),
        stringResource(R.string.explain_ln_rmssd),
    )
    MetricRow(
        stringResource(R.string.metric_sdnn),
        if (hrv.isValid) hrv.sdnnMs?.let { "${fmt(locale, it, 0)} ms" } ?: "–" else invalid,
        stringResource(R.string.origin_calculated_rr),
        stringResource(R.string.explain_sdnn),
    )
    MetricRow(
        stringResource(R.string.metric_rr_corrections),
        stringResource(R.string.hrv_corrections_value, c.artifactRawCount, c.consideredRawCount, Format.share(c.artifactPercent ?: 0.0, locale)),
        stringResource(R.string.origin_calculated),
        stringResource(
            R.string.explain_rr_corrections,
            cp.medianHalfWindow, (cp.relativeThreshold * 100).roundToInt(), cp.minRrMs.roundToInt(), cp.maxRrMs.roundToInt(),
            (cp.gapToleranceMs / 1000).toInt(), cp.minSegmentBeats, RrCorrectionParams.VERSION,
        ),
    )
    KIND_LABELS.forEach { (status, label) ->
        val n = c.count(status)
        if (n > 0) Muted("· " + stringResource(label, n))
    }
    MetricRow(
        stringResource(R.string.metric_hrv_valid), Format.duration(c.validMs.toLong()),
        stringResource(R.string.origin_calculated), stringResource(R.string.explain_hrv_valid, cp.minSegmentBeats),
    )
    MetricRow(
        stringResource(R.string.metric_hrv_longest), Format.duration(c.longestSegmentMs.toLong()),
        stringResource(R.string.origin_calculated), stringResource(R.string.explain_hrv_longest),
    )

    var chart by rememberSaveable { mutableStateOf(HrvChart.RR) }
    var raw by rememberSaveable { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(chart == HrvChart.RR, onClick = { chart = HrvChart.RR }, label = { Text(stringResource(R.string.hrv_chart_rr)) })
        FilterChip(chart == HrvChart.RMSSD, onClick = { chart = HrvChart.RMSSD }, label = { Text(stringResource(R.string.hrv_chart_rmssd)) })
    }
    when (chart) {
        HrvChart.RR -> {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!raw, onClick = { raw = false }, label = { Text(stringResource(R.string.hrv_show_corrected)) })
                FilterChip(raw, onClick = { raw = true }, label = { Text(stringResource(R.string.hrv_show_raw)) })
            }
            RrChart(d, hrv, raw, viewport, zone)
        }
        HrvChart.RMSSD -> RmssdChart(d, hrv, viewport, zone)
    }
    Muted(stringResource(R.string.hrv_versions, RrCorrectionParams.VERSION, HrvParams.VERSION))
}

private val KIND_LABELS = listOf(
    RawStatus.MISSED_SPLIT to R.string.rr_kind_missed,
    RawStatus.EXTRA_MERGED to R.string.rr_kind_extra,
    RawStatus.LONG_REPLACED to R.string.rr_kind_long,
    RawStatus.SHORT_REPLACED to R.string.rr_kind_short,
    RawStatus.REMOVED_IMPOSSIBLE to R.string.rr_kind_impossible,
    RawStatus.NO_CONTACT to R.string.rr_kind_no_contact,
    RawStatus.SHORT_SEGMENT to R.string.rr_kind_short_segment,
)

private fun statusLabel(status: RawStatus): Int = when (status) {
    RawStatus.KEPT -> R.string.rr_status_kept
    RawStatus.MISSED_SPLIT -> R.string.rr_status_missed
    RawStatus.EXTRA_MERGED -> R.string.rr_status_extra
    RawStatus.LONG_REPLACED -> R.string.rr_status_long
    RawStatus.SHORT_REPLACED -> R.string.rr_status_short
    RawStatus.REMOVED_IMPOSSIBLE -> R.string.rr_status_impossible
    RawStatus.NO_CONTACT -> R.string.rr_status_no_contact
    RawStatus.SHORT_SEGMENT -> R.string.rr_status_short_segment
    RawStatus.INACTIVE -> R.string.rr_status_inactive
}

private fun fmt(locale: Locale, v: Double, decimals: Int) = String.format(locale, "%.${decimals}f", v)

/** RR tachogram: the corrected series with corrected beats marked, or the raw series with every non-kept value marked. */
@Composable
private fun RrChart(d: SessionDetails, hrv: HrvResult, raw: Boolean, viewport: ChartViewport, zone: ZoneId) {
    val res = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    val label = stringResource(R.string.hrv_chart_rr)
    val markerLabel = stringResource(R.string.hrv_marker)
    val nn: List<NnBeat> = remember(hrv) { hrv.correction.segments.flatMap { it.beats } }
    val rawBeats: List<RawBeat> = remember(hrv) { hrv.correction.raw }
    val series = remember(hrv, raw) {
        if (raw) {
            listOf(
                ChartSeries(label, rawBeats.map { ChartPoint(it.timeMs, it.rrMs) }, maxGapX = RR_GAP_MS),
                ChartSeries(
                    markerLabel,
                    rawBeats.filter { it.status != RawStatus.KEPT }.map { ChartPoint(it.timeMs, it.rrMs) },
                    maxGapX = RR_GAP_MS, style = SeriesStyle.POINTS, emphasis = SeriesEmphasis.MARKER, selectable = false,
                ),
            )
        } else {
            val points = hrv.correction.segments.flatMap { s -> s.beats.mapIndexed { i, b -> ChartPoint(b.timeMs, b.nnMs, gapBefore = i == 0) } }
            listOf(
                ChartSeries(label, points, maxGapX = RR_GAP_MS),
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
    val bands = remember(d) { pausedBands(d) }
    val axis = remember(d.session.startUtcMs) { ElapsedTimeAxis(d.session.startUtcMs) }
    val ys = series[0].points.map { it.y }
    TimeSeriesChart(
        series = series,
        viewport = viewport,
        xAxis = axis,
        yUnit = "ms",
        description = stringResource(R.string.chart_rr_description, ys.min().roundToInt(), ys.max().roundToInt()),
        bands = bands,
        tooltip = { sel ->
            val hit = sel.hit(0) ?: return@TimeSeriesChart listOf(res.getString(R.string.tip_gap), res.timeLine(d, sel.x, zone))
            val (time, ms, status) = if (raw) {
                rawBeats[hit.pointIndex].let { Triple(it.timeMs, it.rrMs, it.status) }
            } else {
                nn[hit.pointIndex].let { Triple(it.timeMs, it.nnMs, it.source) }
            }
            listOf(
                res.getString(R.string.tip_rr_value, fmt(locale, ms, 0), (60_000 / ms).roundToInt()),
                res.timeLine(d, time, zone),
                res.getString(if (raw) R.string.tip_source_rr_raw else R.string.tip_source_rr_corrected),
                res.getString(R.string.tip_rr_status, res.getString(statusLabel(status))),
            )
        },
    )
    Muted(stringResource(if (raw) R.string.hrv_rr_legend_raw else R.string.hrv_rr_legend))
}

/** Rolling RMSSD; windows with too many corrections carry no value and show as gaps. */
@Composable
private fun RmssdChart(d: SessionDetails, hrv: HrvResult, viewport: ChartViewport, zone: ZoneId) {
    val res = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    val label = stringResource(R.string.metric_rmssd)
    val p = hrv.params
    val windows = hrv.windows
    val validWindows: List<RmssdWindow> = remember(hrv) { windows.filter { it.rmssdMs != null } }
    val series = remember(hrv) {
        val points = mutableListOf<ChartPoint>()
        var previous: RmssdWindow? = null
        for (w in windows) {
            val v = w.rmssdMs
            if (v != null) points += ChartPoint(w.midMs, v, gapBefore = previous?.rmssdMs == null && previous != null)
            previous = w
        }
        listOf(ChartSeries(label, points, maxGapX = p.windowStepMs * 3 / 2))
    }
    if (validWindows.isEmpty()) {
        Muted(stringResource(R.string.hrv_no_windows, (p.windowMs / 1000).toInt(), p.maxArtifactPercent.roundToInt()))
        return
    }
    val bands = remember(d) { pausedBands(d) }
    val axis = remember(d.session.startUtcMs) { ElapsedTimeAxis(d.session.startUtcMs) }
    TimeSeriesChart(
        series = series,
        viewport = viewport,
        xAxis = axis,
        yUnit = "ms",
        description = stringResource(R.string.chart_rmssd_description, validWindows.size, windows.size),
        bands = bands,
        tooltip = { sel ->
            val w = sel.hit(0)?.let { validWindows[it.pointIndex] }
                ?: windows.minByOrNull { abs(it.midMs - sel.x) }?.takeIf { abs(it.midMs - sel.x) <= p.windowStepMs / 2 }
            val start = d.session.startUtcMs
            val v = w?.rmssdMs
            when {
                w == null -> listOf(res.getString(R.string.tip_window_gap), res.timeLine(d, sel.x, zone))
                v == null -> listOf(
                    res.getString(R.string.tip_window_invalid, Format.share(w.artifactPercent, locale), p.maxArtifactPercent.roundToInt()),
                    res.getString(R.string.tip_window, Format.duration(w.startMs - start), Format.duration(w.endMs - start)),
                )
                else -> listOf(
                    res.getString(R.string.tip_rmssd, fmt(locale, v, 0)),
                    res.getString(R.string.tip_window, Format.duration(w.startMs - start), Format.duration(w.endMs - start)),
                    res.getString(R.string.tip_window_artifacts, Format.share(w.artifactPercent, locale), w.correctedCount, w.beatCount),
                    res.getString(R.string.tip_source_rmssd),
                )
            }
        },
    )
    Muted(stringResource(R.string.hrv_rmssd_legend, (p.windowMs / 1000).toInt(), (p.windowStepMs / 1000).toInt(), p.maxArtifactPercent.roundToInt()))
}

/** Heart-rate values further apart than this are drawn as a gap (as in the statistics, spec 3.1). */
private const val HR_GAP_MS = 5_000L

/** Beats further apart than this are drawn as a gap; the longest possible interval is 3 s. */
private const val RR_GAP_MS = 3_500L
