package malteish.athlete.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.ZoneId
import kotlin.math.cos
import kotlinx.coroutines.launch
import malteish.athlete.R
import malteish.athlete.recording.SessionDetails
import malteish.athlete.recording.SessionState
import malteish.athlete.recording.TrackFilterParams
import malteish.athlete.recording.minMaxRuns
import malteish.athlete.recording.paceSecondsPerKm

/** Session detail (spec 3.1, 3.3, 3.8): figures with their origin, heart-rate curve, track, export and delete. */
@Composable
fun SessionDetailScreen(sessionId: String, app: AppViewModel, onDeleted: () -> Unit) {
    val vm: SessionDetailViewModel = viewModel(key = "detail-$sessionId")
    val details by vm.details.collectAsStateWithLifecycle()
    val missing by vm.missing.collectAsStateWithLifecycle()
    val live by app.live.collectAsStateWithLifecycle()
    LaunchedEffect(sessionId) { vm.load(sessionId) }
    // Reload once the session is no longer recording, so the figures are final.
    LaunchedEffect(live.sessionId) { if (live.sessionId == null) vm.load(sessionId, force = true) }

    val d = details
    if (d == null) {
        Column(Modifier.padding(16.dp)) { Muted(if (missing) stringResource(R.string.detail_missing) else "…") }
        return
    }
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    val isLive = live.sessionId == sessionId
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        if (uri != null) scope.launch { message = if (vm.saveGpx(d, uri)) R.string.export_saved else R.string.export_failed }
    }
    val zone = runCatching { ZoneId.of(d.session.timeZone) }.getOrDefault(ZoneId.systemDefault())

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "${stringResource(Format.sportLabel(d.sport))} · ${stringResource(if (d.session.outdoor) R.string.env_outdoor else R.string.env_indoor)}",
            style = MaterialTheme.typography.headlineSmall,
        )
        Muted(Format.dateTime(d.session.startUtcMs, zone) + if (zone != ZoneId.systemDefault()) " (${zone.id})" else "")
        when {
            isLive -> Text(stringResource(R.string.detail_live), color = MaterialTheme.colorScheme.error)
            d.state == SessionState.INTERRUPTED -> Text(stringResource(R.string.state_interrupted), color = MaterialTheme.colorScheme.error)
        }

        SectionCard(stringResource(R.string.detail_figures)) {
            MetricRow(
                stringResource(R.string.metric_active), Format.duration(d.activeMs),
                stringResource(R.string.origin_calculated), stringResource(R.string.explain_active),
            )
            MetricRow(
                stringResource(R.string.metric_elapsed), Format.duration(d.elapsedMs),
                stringResource(R.string.origin_calculated), stringResource(R.string.explain_elapsed),
            )
            d.track?.let { t ->
                MetricRow(
                    stringResource(R.string.metric_distance), Format.distanceKm(t.distanceM, locale) + " km",
                    stringResource(R.string.origin_calculated_gps),
                    stringResource(R.string.explain_distance, t.filterVersion, TrackFilterParams().maxAccuracyM.toInt(), TrackFilterParams().minStepM.toInt()),
                )
                val pace = if (t.distanceM > 50) paceSecondsPerKm(t.distanceM / (d.activeMs / 1000.0)) else null
                MetricRow(
                    stringResource(R.string.metric_avg_pace), Format.pace(pace) + " min/km",
                    stringResource(R.string.origin_calculated), stringResource(R.string.explain_avg_pace),
                )
            }
            val hr = d.hrStats
            MetricRow(
                stringResource(R.string.metric_avg_hr), hr.averageBpm?.let { "${it.toInt()} bpm" } ?: "–",
                stringResource(R.string.origin_measured_avg), stringResource(R.string.explain_avg_hr),
            )
            MetricRow(stringResource(R.string.metric_max_hr), hr.maxBpm?.let { "$it bpm" } ?: "–", stringResource(R.string.origin_measured))
            MetricRow(
                stringResource(R.string.metric_hr_valid), Format.duration(hr.validMs),
                stringResource(R.string.origin_calculated), stringResource(R.string.explain_hr_valid),
            )
            MetricRow(stringResource(R.string.metric_hr_gaps), hr.gapCount.toString(), null, stringResource(R.string.explain_hr_gaps))
        }

        SectionCard(stringResource(R.string.detail_hr_curve)) { HrChart(d) }

        d.track?.let { t ->
            SectionCard(stringResource(R.string.detail_track)) {
                if (t.segments.isNotEmpty()) TrackLine(d)
                MetricRow(stringResource(R.string.track_fixes), d.fixCount.toString())
                MetricRow(stringResource(R.string.track_accepted), t.acceptedCount.toString())
                MetricRow(stringResource(R.string.track_rejected_accuracy), t.rejectedAccuracy.toString())
                MetricRow(stringResource(R.string.track_rejected_speed), t.rejectedSpeed.toString())
                MetricRow(stringResource(R.string.track_paused), t.ignoredWhilePaused.toString())
                MetricRow(stringResource(R.string.track_segments), t.segments.size.toString(), null, stringResource(R.string.explain_segments))
                val canExport = t.segments.isNotEmpty() && !isLive
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = canExport, onClick = {
                        scope.launch {
                            val uri = vm.gpxForSharing(d, withHeartRate = false)
                            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/gpx+xml")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            try {
                                context.startActivity(view)
                            } catch (e: ActivityNotFoundException) {
                                message = R.string.export_no_viewer
                            }
                        }
                    }) { Text(stringResource(R.string.action_open_map)) }
                    OutlinedButton(enabled = canExport, onClick = {
                        scope.launch {
                            val uri = vm.gpxForSharing(d, withHeartRate = true)
                            val send = Intent(Intent.ACTION_SEND).setType("application/gpx+xml")
                                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            context.startActivity(Intent.createChooser(send, null))
                        }
                    }) { Text(stringResource(R.string.action_share_gpx)) }
                    OutlinedButton(enabled = canExport, onClick = { saveLauncher.launch(vm.gpxFileName(d)) }) {
                        Text(stringResource(R.string.action_save_gpx))
                    }
                }
                Muted(stringResource(R.string.export_hint))
                message?.let { Text(stringResource(it)) }
            }
        }

        SectionCard(stringResource(R.string.detail_raw)) {
            MetricRow(stringResource(R.string.raw_hr_values), d.hrSampleCount.toString())
            MetricRow(stringResource(R.string.raw_rr_values), d.rrCount.toString(), null, stringResource(R.string.explain_rr))
            d.rawStreams.forEach { s ->
                MetricRow(
                    s.channel.uppercase(),
                    stringResource(R.string.raw_stream_value, s.sampleCount, Format.bytes(s.byteCount, locale)),
                    s.settings,
                )
            }
            if (d.rawStreams.isEmpty()) Muted(stringResource(R.string.raw_none))
            MetricRow(stringResource(R.string.raw_files_total), Format.bytes(d.rawBytes, locale))
        }

        SectionCard(stringResource(R.string.detail_events)) {
            d.events.forEach { e ->
                Muted("${Format.time(e.utcMs, zone)}  ${e.type}" + (e.detail?.let { "  ($it)" } ?: ""))
            }
        }

        OutlinedButton(onClick = { confirmDelete = true }, enabled = !isLive, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.action_delete))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.delete_text,
                        Format.dateTime(d.session.startUtcMs, zone),
                        d.hrSampleCount,
                        d.fixCount,
                        Format.bytes(d.rawBytes, locale),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch { if (vm.delete(sessionId)) onDeleted() }
                }) { Text(stringResource(R.string.action_delete_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/**
 * Heart rate over session time. Long series are reduced to min/max per pixel bucket so spikes stay visible;
 * gaps are drawn as gaps and paused time is shaded (spec 3.8).
 */
@Composable
private fun HrChart(d: SessionDetails) {
    val runs = remember(d) { minMaxRuns(d.hr, bucketCount = 400) }
    if (runs.isEmpty()) {
        Muted(stringResource(R.string.detail_no_hr))
        return
    }
    val all = runs.flatten()
    val lo = ((all.minOf { it.min } - 5) / 10) * 10
    val hi = ((all.maxOf { it.max } + 14) / 10) * 10
    val start = d.session.startUtcMs
    val end = maxOf(d.endUtcMs, all.last().startMs + 1)
    val line = MaterialTheme.colorScheme.onSurface
    val grid = MaterialTheme.colorScheme.onSurfaceVariant
    val shade = MaterialTheme.colorScheme.surfaceVariant
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = grid)
    val summary = stringResource(R.string.chart_hr_description, lo, hi, Format.duration(end - start))
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(200.dp)
            .semantics { contentDescription = summary },
    ) {
        val left = 36.dp.toPx()
        val bottom = size.height - 16.dp.toPx()
        val w = size.width - left
        fun x(t: Long) = left + (t - start).toFloat() / (end - start) * w
        fun y(v: Int) = bottom - (v - lo).toFloat() / (hi - lo) * bottom
        // Paused or interrupted time: everything between active intervals.
        var cursor = start
        for (iv in d.active + listOf(malteish.athlete.recording.Interval(end, end))) {
            if (iv.startMs > cursor) drawRect(shade, Offset(x(cursor), 0f), Size(x(iv.startMs) - x(cursor), bottom))
            cursor = maxOf(cursor, iv.endMs)
        }
        var v = lo
        while (v <= hi) {
            drawLine(grid.copy(alpha = 0.3f), Offset(left, y(v)), Offset(size.width, y(v)), 1f)
            drawText(measurer, v.toString(), Offset(0f, y(v) - 7.dp.toPx()), labelStyle)
            v += if (hi - lo > 60) 20 else 10
        }
        drawText(measurer, "0:00", Offset(left, bottom + 2.dp.toPx()), labelStyle)
        val endLabel = Format.duration(end - start)
        drawText(measurer, endLabel, Offset(size.width - measurer.measure(endLabel, labelStyle).size.width, bottom + 2.dp.toPx()), labelStyle)
        for (run in runs) {
            val path = Path()
            run.forEachIndexed { i, b ->
                if (i == 0) path.moveTo(x(b.startMs), y(b.max)) else path.lineTo(x(b.startMs), y(b.max))
                if (b.min != b.max) path.lineTo(x(b.startMs), y(b.min))
            }
            if (run.size == 1) {
                drawCircle(line, 2.dp.toPx(), Offset(x(run[0].startMs), y(run[0].max)))
            } else {
                drawPath(path, line, style = Stroke(width = 1.5.dp.toPx()))
            }
        }
    }
    Muted(stringResource(R.string.chart_hr_legend))
}

/** The track line without a map background (spec 3.1); maps are OsmAnd's job. Start is a circle, end a square. */
@Composable
private fun TrackLine(d: SessionDetails) {
    val segments = d.track?.segments.orEmpty()
    val points = segments.flatten()
    if (points.size < 2) return
    val line = MaterialTheme.colorScheme.onSurface
    val meanLat = points.map { it.latitude }.average()
    val k = cos(Math.toRadians(meanLat))
    val minX = points.minOf { it.longitude * k }
    val maxX = points.maxOf { it.longitude * k }
    val minY = points.minOf { it.latitude }
    val maxY = points.maxOf { it.latitude }
    Canvas(Modifier.fillMaxWidth().aspectRatio(1.4f)) {
        val pad = 12.dp.toPx()
        val spanX = (maxX - minX).coerceAtLeast(1e-9)
        val spanY = (maxY - minY).coerceAtLeast(1e-9)
        val scale = minOf((size.width - 2 * pad) / spanX, (size.height - 2 * pad) / spanY)
        val offX = (size.width - spanX * scale) / 2
        val offY = (size.height - spanY * scale) / 2
        fun p(lat: Double, lon: Double) = Offset((offX + (lon * k - minX) * scale).toFloat(), (size.height - offY - (lat - minY) * scale).toFloat())
        for (seg in segments) {
            if (seg.size < 2) continue
            val path = Path()
            seg.forEachIndexed { i, f -> p(f.latitude, f.longitude).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
            drawPath(path, line, style = Stroke(width = 2.dp.toPx()))
        }
        val s = p(points.first().latitude, points.first().longitude)
        val e = p(points.last().latitude, points.last().longitude)
        drawCircle(line, 5.dp.toPx(), s, style = Stroke(2.dp.toPx()))
        val r = 5.dp.toPx()
        drawRect(line, Offset(e.x - r, e.y - r), Size(2 * r, 2 * r))
    }
    Muted(stringResource(R.string.track_legend))
}
