package malteish.athlete.ui.morning

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import malteish.athlete.R
import malteish.athlete.hrv.Breathing
import malteish.athlete.hrv.MeasurementTiming
import malteish.athlete.hrv.MorningProtocol
import malteish.athlete.hrv.Posture
import malteish.athlete.hrv.STRAP_CHECK_PERCENT
import malteish.athlete.hrv.rr1024ToMs
import malteish.athlete.morning.BlindMode
import malteish.athlete.morning.MorningLive
import malteish.athlete.morning.MorningPhase
import malteish.athlete.morning.VersionedProtocol
import malteish.athlete.sensor.SensorConnection
import malteish.athlete.ui.BlindModeSwitch
import malteish.athlete.ui.Format
import malteish.athlete.ui.HrvValues
import malteish.athlete.ui.LocalBlindMode
import malteish.athlete.ui.LocalHrvHidden
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.chart.ChartPoint
import malteish.athlete.ui.chart.ChartSeries
import malteish.athlete.ui.chart.ElapsedTimeAxis
import malteish.athlete.ui.chart.TimeSeriesChart
import malteish.athlete.ui.chart.rememberChartViewport
import malteish.athlete.ui.granted
import malteish.athlete.ui.sensorSummary
import malteish.athlete.ui.tabular

/** Entry of the morning measurement: protocol, preparation and start; while it runs, the guided measurement. */
@Composable
fun MorningMeasureScreen(vm: MorningViewModel, navigator: Navigator) {
    val live by vm.live.collectAsStateWithLifecycle()
    LaunchedEffect(live.finishedId) {
        live.finishedId?.let {
            vm.clearFinished()
            navigator.replaceTop(Route.MorningResult(it))
        }
    }
    if (live.measurementId != null) Running(vm, live) else Setup(vm, navigator, live)
}

@Composable
private fun Setup(vm: MorningViewModel, navigator: Navigator, live: MorningLive) {
    val context = LocalContext.current
    val protocol by vm.protocol.collectAsStateWithLifecycle()
    val sensor by vm.sensorStatus.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val vibrate by vm.vibrate.collectAsStateWithLifecycle()
    val sound by vm.sound.collectAsStateWithLifecycle()
    val keepOn by vm.keepScreenOn.collectAsStateWithLifecycle()
    // Notifications are asked for when Start is pressed (spec 6); the measurement runs either way.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.start() }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Muted(stringResource(R.string.morning_intro))
        SectionCard(protocol?.let { stringResource(R.string.morning_protocol_title, it.version) } ?: stringResource(R.string.morning_protocol)) {
            protocol?.let { ProtocolLines(it.protocol) }
            OutlinedButton(onClick = { navigator.push(Route.MorningProtocol) }) { Text(stringResource(R.string.morning_protocol_change)) }
        }
        SectionCard(stringResource(R.string.morning_prepare)) {
            Text(stringResource(R.string.morning_checklist), style = MaterialTheme.typography.bodyMedium)
        }
        SectionCard(stringResource(R.string.morning_strap)) {
            Text(sensorSummary(sensor), style = MaterialTheme.typography.bodyMedium)
            if (sensor.connection == SensorConnection.NOT_SET_UP || sensor.connection == SensorConnection.NO_PERMISSION) {
                OutlinedButton(onClick = { navigator.push(Route.Sensor) }) { Text(stringResource(R.string.morning_set_up_strap)) }
            }
        }
        SectionCard(stringResource(R.string.morning_options)) {
            SwitchRow(stringResource(R.string.morning_vibrate), vibrate, vm::setVibrate)
            SwitchRow(stringResource(R.string.morning_sound), sound, vm::setSound)
            SwitchRow(stringResource(R.string.morning_keep_screen_on), keepOn, vm::setKeepScreenOn)
            BlindModeSwitch(vm::setBlind)
        }
        val streaming = sensor.connection == SensorConnection.STREAMING
        val sessionRunning = session.sessionId != null
        // A measurement belongs to the blind period it is taken in, so it starts only once the setting is known.
        val settingRead = LocalBlindMode.current != BlindMode.Loading
        Button(
            onClick = {
                if (context.granted(Manifest.permission.POST_NOTIFICATIONS)) vm.start() else permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            },
            enabled = streaming && !sessionRunning && protocol != null && settingRead,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.morning_start)) }
        when {
            sessionRunning -> Muted(stringResource(R.string.morning_session_running))
            !settingRead -> Muted(stringResource(R.string.morning_wait_for_setting))
            !streaming -> Muted(stringResource(R.string.morning_wait_for_strap))
        }
        live.startError?.let { Text(stringResource(R.string.start_error, it), color = MaterialTheme.colorScheme.error) }
        OutlinedButton(onClick = { navigator.push(Route.MorningTrend) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.morning_open_trend))
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** The protocol in words, one line per condition. */
@Composable
fun ProtocolLines(p: MorningProtocol) {
    Text(stringResource(R.string.morning_posture_line, stringResource(postureLabel(p.posture))), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.morning_timing_line, stringResource(timingLabel(p.timing))), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.morning_breathing_line, breathingText(p)), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.morning_windows_line, p.stabilisationS, p.measurementS), style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun breathingText(p: MorningProtocol): String = when (p.breathing) {
    Breathing.SPONTANEOUS -> stringResource(R.string.morning_breathing_spontaneous)
    Breathing.PACED -> stringResource(R.string.morning_breathing_paced_rate, formatRate(p.pacedBreathsPerMin ?: 0.0, LocalConfiguration.current.locales[0]))
}

fun formatRate(rate: Double, locale: Locale): String =
    if (rate == rate.roundToInt().toDouble()) rate.roundToInt().toString() else String.format(locale, "%.1f", rate)

fun postureLabel(p: Posture): Int = when (p) {
    Posture.LYING -> R.string.morning_posture_lying
    Posture.SITTING -> R.string.morning_posture_sitting
    Posture.STANDING -> R.string.morning_posture_standing
}

fun timingLabel(t: MeasurementTiming): Int = when (t) {
    MeasurementTiming.AFTER_WAKING -> R.string.morning_timing_after_waking
    MeasurementTiming.OTHER -> R.string.morning_timing_other
}

@Composable
private fun Running(vm: MorningViewModel, live: MorningLive) {
    val keepOn by vm.keepScreenOn.collectAsStateWithLifecycle()
    val view = LocalView.current
    DisposableEffect(keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
    val now by produceState(vm.nowUtcMs()) {
        while (true) {
            value = vm.nowUtcMs()
            delay(200)
        }
    }
    var confirmAbort by rememberSaveable { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    val stabilising = live.phase == MorningPhase.STABILISING
    val phaseStart = if (stabilising) live.startUtcMs else live.windowStartUtcMs
    val phaseEnd = if (stabilising) live.windowStartUtcMs else live.windowEndUtcMs
    val remaining = (phaseEnd - now).coerceAtLeast(0)
    val protocol: VersionedProtocol? = live.protocol

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(if (stabilising) R.string.morning_phase_stabilising else R.string.morning_phase_measuring),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Muted(stringResource(if (stabilising) R.string.morning_phase_stabilising_hint else R.string.morning_phase_measuring_hint))
        Text(Format.duration(remaining + 999), style = MaterialTheme.typography.displayLarge.tabular())
        LinearProgressIndicator(
            progress = { ((now - phaseStart).toFloat() / (phaseEnd - phaseStart).coerceAtLeast(1)).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        protocol?.protocol?.let { p ->
            val rate = p.pacedBreathsPerMin
            if (p.breathing == Breathing.PACED && rate != null) {
                val periodMs = (60_000 / rate).toLong()
                val inhale = Math.floorMod(now - live.startUtcMs, periodMs) < periodMs / 2
                Text(
                    stringResource(if (inhale) R.string.morning_breathe_in else R.string.morning_breathe_out),
                    style = MaterialTheme.typography.headlineMedium,
                )
            }
        }
        SectionCard(null) {
            if (LocalHrvHidden.current) {
                BlindSignal(live, now)
                return@SectionCard
            }
            val fresh = live.heartRate != null && live.heartRateUtcMs != null && now - live.heartRateUtcMs < 5_000 && live.contact != false
            Text(
                stringResource(R.string.morning_live_hr, if (fresh) live.heartRate.toString() else "––"),
                style = MaterialTheme.typography.headlineSmall.tabular(),
            )
            if (live.contact == false) Text(stringResource(R.string.morning_no_contact), color = MaterialTheme.colorScheme.error)
            val q = live.quality
            val pct = q?.artifactPercent
            Text(
                when {
                    q == null || pct == null -> stringResource(R.string.morning_quality_waiting)
                    else -> stringResource(R.string.morning_quality, q.corrected, q.analysed, Format.share(pct, locale))
                },
                style = MaterialTheme.typography.bodyMedium.tabular(),
            )
            if (stabilising && pct != null && pct > STRAP_CHECK_PERCENT) {
                Text(stringResource(R.string.morning_check_strap), color = MaterialTheme.colorScheme.error)
            }
            if (live.persistLate) Text(stringResource(R.string.notification_persist_late), color = MaterialTheme.colorScheme.error)
        }
        HrvValues { LiveTachogram(live) }
        OutlinedButton(onClick = { confirmAbort = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.morning_abort))
        }
    }
    if (confirmAbort) {
        AlertDialog(
            onDismissRequest = { confirmAbort = false },
            title = { Text(stringResource(R.string.morning_abort_title)) },
            text = { Text(stringResource(R.string.morning_abort_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmAbort = false
                    vm.abort()
                }) { Text(stringResource(R.string.morning_abort)) }
            },
            dismissButton = { TextButton(onClick = { confirmAbort = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/**
 * Blind mode during the measurement: whether beats arrive and the strap has contact, in words, without heart rate or
 * quality figures ([live] is already stripped of them).
 */
@Composable
private fun BlindSignal(live: MorningLive, now: Long) {
    val receiving = live.heartRateUtcMs != null && now - live.heartRateUtcMs < 5_000 && live.contact != false
    Text(
        stringResource(if (receiving) R.string.blind_signal_ok else R.string.blind_signal_waiting),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (live.contact == false) Text(stringResource(R.string.morning_no_contact), color = MaterialTheme.colorScheme.error)
    if (live.checkStrap) Text(stringResource(R.string.morning_check_strap), color = MaterialTheme.colorScheme.error)
    if (live.persistLate) Text(stringResource(R.string.notification_persist_late), color = MaterialTheme.colorScheme.error)
}

/** RR intervals as received so far; the window starts where the shading ends. */
@Composable
private fun LiveTachogram(live: MorningLive) {
    val points = remember(live.notifications) {
        buildList {
            for (n in live.notifications) {
                var after = 0.0
                val ms = n.rr1024.map { rr1024ToMs(it) }
                for (j in ms.indices.reversed()) {
                    add(ChartPoint(n.utcMs - after.toLong(), ms[j]))
                    after += ms[j]
                }
            }
        }.sortedBy { it.x }
    }
    if (points.size < 2) return
    val label = stringResource(R.string.hrv_chart_rr)
    val viewport = rememberChartViewport(live.startUtcMs, maxOf(points.last().x, live.startUtcMs + 10_000), 10_000)
    val axis = remember(live.startUtcMs) { ElapsedTimeAxis(live.startUtcMs) }
    val locale = LocalConfiguration.current.locales[0]
    TimeSeriesChart(
        series = listOf(ChartSeries(label, points, maxGapX = 3_500)),
        viewport = viewport,
        xAxis = axis,
        yUnit = "ms",
        description = stringResource(R.string.chart_rr_description, points.minOf { it.y }.roundToInt(), points.maxOf { it.y }.roundToInt()),
        tooltip = { sel ->
            val hit = sel.hit(0) ?: return@TimeSeriesChart emptyList()
            listOf(String.format(locale, "%.0f ms", hit.point.y))
        },
        bands = if (live.windowStartUtcMs > live.startUtcMs) listOf(malteish.athlete.ui.chart.ChartBand(live.startUtcMs, live.windowStartUtcMs)) else emptyList(),
        height = 160.dp,
    )
    Muted(stringResource(R.string.morning_live_chart_legend))
}
