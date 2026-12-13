package malteish.athlete.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import malteish.athlete.R
import malteish.athlete.recording.Announcer
import malteish.athlete.recording.GpsState
import malteish.athlete.recording.IntervalProgram
import malteish.athlete.recording.LiveState
import malteish.athlete.recording.SessionState
import malteish.athlete.recording.paceSecondsPerKm
import malteish.athlete.sensor.SensorConnection
import malteish.athlete.sensor.SensorStatus
import malteish.athlete.sensor.SensorStream

/**
 * Endurance live screen (spec 3.1, 6): time, heart rate, distance and pace outdoors, sensor and GPS state.
 * Back leaves the session running; stopping is confirmed separately.
 */
@Composable
fun LiveScreen(app: AppViewModel, onClose: () -> Unit, onFinished: (String?) -> Unit) {
    val live by app.live.collectAsStateWithLifecycle()
    val sensor by app.sensorStatus.collectAsStateWithLifecycle()
    val now by ticker(app)
    val scope = rememberCoroutineScope()
    var confirmStop by rememberSaveable { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var waitedMs by remember { mutableLongStateOf(0L) }

    BackHandler(onBack = onClose)
    LaunchedEffect(live.sessionId) {
        waitedMs = 0
        while (live.sessionId == null) {
            delay(500)
            waitedMs += 500
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(AthletePalette.LIVE_BACKGROUND))
            .safeDrawingPadding(),
    ) {
        if (live.sessionId == null) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when {
                    live.startError != null -> Text(stringResource(R.string.start_error, live.startError!!), color = MaterialTheme.colorScheme.error)
                    stopping -> Text(stringResource(R.string.live_saving))
                    waitedMs < 10_000 -> Text(stringResource(R.string.live_starting))
                    else -> Text(stringResource(R.string.live_none))
                }
                OutlinedButton(onClick = onClose) { Text(stringResource(R.string.action_back)) }
            }
            return@Box
        }

        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
            StatusRow(live, sensor, now)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Spacer(Modifier.heightIn(min = 8.dp))
                if (live.state == SessionState.PAUSED) {
                    Text(
                        stringResource(R.string.live_paused).uppercase(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                live.program?.let { ProgramBlock(it, live.activeMs(now)) }
                BigValue(stringResource(R.string.live_time), Format.duration(live.activeMs(now)))
                Muted(stringResource(R.string.live_elapsed, Format.duration(now - live.startUtcMs)))
                BigValue(stringResource(R.string.live_hr), heartRateText(live, sensor, now))
                malteish.athlete.ui.training.RecoveryBlock(live, now, app)
                if (live.outdoor) {
                    val locale = LocalConfiguration.current.locales[0]
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        BigValue(stringResource(R.string.live_distance), Format.distanceKm(live.distanceM, locale), Modifier.weight(1f), 56.sp)
                        BigValue(stringResource(R.string.live_pace), Format.pace(paceSecondsPerKm(live.speedMps)), Modifier.weight(1f), 56.sp)
                    }
                    val avg = live.activeMs(now).takeIf { live.distanceM > 50 }?.let { it / 1000.0 / (live.distanceM / 1000.0) }
                    Muted(stringResource(R.string.live_avg_pace, Format.pace(avg)))
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val paused = live.state == SessionState.PAUSED
                Button(
                    onClick = { if (paused) app.resume() else app.pause() },
                    modifier = Modifier.weight(2f).heightIn(min = 80.dp),
                ) { Text(stringResource(if (paused) R.string.action_resume else R.string.action_pause), fontSize = 22.sp) }
                OutlinedButton(
                    onClick = { confirmStop = true },
                    modifier = Modifier.weight(1f).heightIn(min = 80.dp),
                ) { Text(stringResource(R.string.action_stop), fontSize = 18.sp) }
            }
        }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(R.string.stop_title)) },
            text = { Text(stringResource(R.string.stop_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    stopping = true
                    scope.launch { onFinished(app.stop()) }
                }) { Text(stringResource(R.string.action_stop_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }, colors = ButtonDefaults.textButtonColors()) {
                    Text(stringResource(R.string.action_keep_recording))
                }
            },
        )
    }
}

/**
 * Current and next step with the time left in the step (spec 6, "Ausdauer live"). Derived from active time, so it
 * stands still during a pause. Words carry the meaning, not colour.
 */
@Composable
private fun ProgramBlock(program: IntervalProgram, activeMs: Long) {
    val pos = program.positionAt(activeMs)
    val step = pos.current
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        if (step == null) {
            Text(stringResource(R.string.live_program_done), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Muted(stringResource(R.string.live_program_done_hint))
            return@Column
        }
        val counter = buildString {
            append(stringResource(R.string.live_step_counter, step.index + 1, pos.stepCount))
            if (step.rounds > 0) append(" · ").append(stringResource(R.string.live_step_round, step.round, step.rounds))
        }
        Text(counter.uppercase(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(Announcer.movementLabel(step.movement)),
            fontSize = 44.sp, lineHeight = 48.sp, fontWeight = FontWeight.Bold,
        )
        Text(
            Format.duration(pos.remainingMs + 999),
            fontSize = 88.sp, lineHeight = 88.sp, fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.displayLarge.tabular(),
        )
        val next = pos.next
        Text(
            if (next == null) {
                stringResource(R.string.live_step_last)
            } else {
                stringResource(R.string.live_step_next, stringResource(Announcer.movementLabel(next.movement)), Format.duration(next.durationMs))
            },
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

/** Shows "––" instead of the last value when the value is stale, contact is missing or the strap is gone (spec 5.1). */
@Composable
private fun heartRateText(live: LiveState, sensor: SensorStatus, now: Long): String {
    val fresh = live.heartRateUtcMs != null && now - live.heartRateUtcMs < 5_000
    return if (SensorStream.HR in sensor.streams && fresh && live.contact != false && (live.heartRate ?: 0) > 0) {
        live.heartRate.toString()
    } else {
        "––"
    }
}

@Composable
private fun BigValue(label: String, value: String, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.TextUnit = 88.sp) {
    Column(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = size, lineHeight = size, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.displayLarge.tabular())
    }
}

/** Sensor, GPS and saving state in words, never by colour alone (spec 6). */
@Composable
private fun StatusRow(live: LiveState, sensor: SensorStatus, now: Long) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(sensorSummary(sensor), style = MaterialTheme.typography.bodyMedium)
        if (live.outdoor) {
            val gps = when (live.gps) {
                GpsState.NOT_USED -> null
                GpsState.NO_PERMISSION -> stringResource(R.string.gps_state_no_permission)
                GpsState.DISABLED -> stringResource(R.string.gps_state_disabled)
                GpsState.WAITING -> stringResource(R.string.gps_state_waiting)
                GpsState.OK -> stringResource(R.string.gps_state_ok, live.gpsAccuracyM?.let { "%.0f".format(it) } ?: "?")
                GpsState.STALE -> stringResource(R.string.gps_state_stale, ((now - (live.lastFixUtcMs ?: now)) / 1000).toString())
            }
            gps?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        } else {
            Text(stringResource(R.string.env_indoor_no_gps), style = MaterialTheme.typography.bodyMedium)
        }
        if (live.persistLate) {
            Text(
                stringResource(R.string.persist_late, live.lastPersistedUtcMs?.let { Format.time(it) } ?: "–"),
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
    }
}

@Composable
fun sensorSummary(s: SensorStatus): String {
    val name = s.device?.name
    val battery = s.batteryPercent?.let { stringResource(R.string.sensor_battery, it) }
    val base = when (s.connection) {
        SensorConnection.NOT_SET_UP -> stringResource(R.string.sensor_not_set_up)
        SensorConnection.NO_PERMISSION -> stringResource(R.string.sensor_no_permission)
        SensorConnection.BLUETOOTH_OFF -> stringResource(R.string.sensor_bt_off)
        SensorConnection.IDLE -> stringResource(R.string.sensor_idle, name ?: "")
        SensorConnection.CONNECTING -> stringResource(R.string.sensor_connecting, name ?: "")
        SensorConnection.CONNECTED -> stringResource(R.string.sensor_connected, name ?: "")
        SensorConnection.STREAMING -> stringResource(R.string.sensor_streaming, name ?: "")
        SensorConnection.RECONNECTING -> stringResource(R.string.sensor_reconnecting, name ?: "")
    }
    val streams = s.streams.takeIf { it.isNotEmpty() }?.joinToString("+") { it.name }
    return listOfNotNull(base, battery, streams).joinToString(" · ")
}
