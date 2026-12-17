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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import malteish.athlete.R
import malteish.athlete.recording.SessionDetails
import malteish.athlete.recording.SessionState
import malteish.athlete.recording.TrackFilterParams
import malteish.athlete.recording.paceSecondsPerKm
import malteish.athlete.ui.chart.rememberChartViewport
import malteish.athlete.ui.training.SessionRecoveryCard
import malteish.athlete.ui.training.SessionTrainingCard

/** Session detail (spec 3.1, 3.3, 3.8): figures with their origin, heart-rate curve, track, export and delete. */
@Composable
fun SessionDetailScreen(sessionId: String, app: AppViewModel, onDeleted: () -> Unit) {
    val vm: SessionDetailViewModel = viewModel(key = "detail-$sessionId")
    val details by vm.details.collectAsStateWithLifecycle()
    val missing by vm.missing.collectAsStateWithLifecycle()
    val live by app.live.collectAsStateWithLifecycle()
    // Collecting details keeps them current while this session records, and final once it has ended.
    LaunchedEffect(sessionId) { vm.load(sessionId) }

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
    val navigator = LocalNavigator.current
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        if (uri != null) scope.launch { message = if (vm.saveGpx(d, uri)) R.string.export_saved else R.string.export_failed }
    }
    val fromMemory = d.events.firstOrNull()?.detail == malteish.athlete.recording.H10_SOURCE
    val zone = runCatching { ZoneId.of(d.session.timeZone) }.getOrDefault(ZoneId.systemDefault())
    // One time axis for all session charts: zooming one zooms them all (spec 3.8).
    val viewport = rememberChartViewport(d.session.startUtcMs, chartEndMs(d), minSpan = MIN_VISIBLE_MS)

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "${stringResource(Format.sportLabel(d.sport))} · ${stringResource(if (fromMemory) R.string.h10_title else if (d.session.outdoor) R.string.env_outdoor else R.string.env_indoor)}",
                style = MaterialTheme.typography.headlineSmall,
            )
            if (fromMemory) Muted(stringResource(R.string.h10_source))
            Muted(Format.dateTime(d.session.startUtcMs, zone) + if (zone != ZoneId.systemDefault()) " (${zone.id})" else "")
            when {
                isLive -> SignalLabel(Signal.READY, stringResource(R.string.detail_live))
                d.state == SessionState.INTERRUPTED -> SignalLabel(Signal.WARNING, stringResource(R.string.state_interrupted))
            }
            MetricRow(stringResource(R.string.metric_active), Format.duration(d.activeMs))
            SessionEntriesCard(sessionId)

            Disclosure(stringResource(R.string.detail_figures), icon = R.drawable.ic_pulse) {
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
                        stringResource(if (t.filterVersion >= 2) R.string.explain_distance_v2 else R.string.explain_distance, t.filterVersion, TrackFilterParams().maxAccuracyM.toInt(), TrackFilterParams().minStepM.toInt()) +
                            if (t.bridgedGapCount > 0) {
                                " " + stringResource(R.string.explain_distance_bridged, t.bridgedDistanceM.roundToInt(), t.bridgedGapCount)
                            } else {
                                ""
                            },
                    )
                    val pace = if (t.distanceM > 50) paceSecondsPerKm(t.distanceM / (d.activeMs / 1000.0)) else null
                    MetricRow(
                        stringResource(R.string.metric_avg_pace), Format.pace(pace) + " min/km",
                        stringResource(R.string.origin_calculated), stringResource(R.string.explain_avg_pace),
                    )
                }
                val hr = d.hrStats
                val bpm = stringResource(R.string.unit_bpm)
                MetricRow(
                    stringResource(R.string.metric_avg_hr), hr.averageBpm?.let { "${it.toInt()} $bpm" } ?: "–",
                    stringResource(R.string.origin_measured_avg), stringResource(R.string.explain_avg_hr),
                )
                MetricRow(
                    stringResource(R.string.metric_max_hr), hr.maxBpm?.let { "$it $bpm" } ?: "–",
                    stringResource(R.string.origin_measured), stringResource(R.string.explain_max_hr),
                )
                MetricRow(
                    stringResource(R.string.metric_min_hr), hr.minBpm?.let { "$it $bpm" } ?: "–",
                    stringResource(R.string.origin_measured), stringResource(R.string.explain_min_hr),
                )
                MetricRow(
                    stringResource(R.string.metric_hr_valid), Format.duration(hr.validMs),
                    stringResource(R.string.origin_calculated), stringResource(R.string.explain_hr_valid),
                )
                MetricRow(stringResource(R.string.metric_hr_gaps), hr.gapCount.toString(), null, stringResource(R.string.explain_hr_gaps))
            }

            if (!isLive) SessionTrainingCard(d)
            SessionRecoveryCard(d)

            if (!isLive && navigator != null) {
                runCatching { java.time.LocalDate.parse(d.session.localDate) }.getOrNull()?.let { date ->
                    malteish.athlete.ui.plan.PlanLinkCard(sessionId, malteish.athlete.plan.KIND_ENDURANCE, date, androidx.lifecycle.viewmodel.compose.viewModel(), navigator)
                }
            }

            Disclosure(stringResource(R.string.detail_hr_curve), icon = R.drawable.ic_trend) { HrChart(d, viewport, zone) }

            Disclosure(stringResource(R.string.detail_hrv)) {
                val hrv = d.hrv
                // HRV of the session is hidden with the eye as well (spec 3.11); heart rate stays.
                HrvValues { if (hrv == null) Muted(stringResource(R.string.detail_no_rr)) else HrvSection(d, hrv, viewport, zone) }
            }

            d.track?.let { t ->
                Disclosure(stringResource(R.string.detail_track)) {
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

            Disclosure(stringResource(R.string.detail_raw)) {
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

            Disclosure(stringResource(R.string.detail_events)) {
                d.events.forEach { e ->
                    Muted("${Format.time(e.utcMs, zone)}  ${e.type}" + (e.detail?.let { "  ($it)" } ?: ""))
                }
            }

            if (!isLive) Disclosure(stringResource(R.string.ux_other_options), icon = R.drawable.ic_sliders) {
                TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
            }
        }
        if (navigator != null) Surface(color = MaterialTheme.colorScheme.background) {
            Button(
                onClick = { if (isLive) navigator.push(Route.Live) else navigator.back() },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 54.dp),
            ) { Text(stringResource(if (isLive) R.string.action_open_live else R.string.ux_done)) }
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
                        malteish.athlete.ui.plan.deletedAssignmentText(
                            malteish.athlete.plan.KIND_ENDURANCE, sessionId, androidx.lifecycle.viewmodel.compose.viewModel(),
                        ),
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

/** The narrowest time span the session charts zoom to. */
private const val MIN_VISIBLE_MS = 10_000L
