package malteish.athlete.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.Instant
import java.time.ZoneId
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
import malteish.athlete.training.HrZones
import malteish.athlete.training.ZoneResult
import malteish.athlete.ui.training.TrainingViewModel
import malteish.athlete.ui.training.zoneRangeText

/**
 * Endurance live screen (spec 3.1, 6): time, heart rate, distance and pace outdoors, sensor and GPS state.
 * Back leaves the session running; stopping is confirmed separately.
 */
@Composable
fun LiveScreen(app: AppViewModel, onClose: () -> Unit, onFinished: (String?) -> Unit, training: TrainingViewModel = viewModel()) {
    val live by app.live.collectAsStateWithLifecycle()
    val sensor by app.sensorStatus.collectAsStateWithLifecycle()
    val zoneSets by training.zoneSets.collectAsStateWithLifecycle()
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

        val paused = live.state == SessionState.PAUSED
        val activeMs = live.activeMs(now)
        // A reading can arrive between ticks. Check its age against the recording clock at display time.
        val hr = liveHeartRate(live, sensor, app::nowUtcMs)
        val date = Instant.ofEpochMilli(live.startUtcMs).atZone(ZoneId.systemDefault()).toLocalDate()
        val zones = HrZones.validOn(zoneSets.orEmpty(), live.sport, date)?.let(HrZones::zones) as? ZoneResult.Ok
        val zone = if (zones != null && hr != null) zones.zones.zoneOf(hr) else null
        val locale = LocalConfiguration.current.locales[0]
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_back)) }
                Text(
                    stringResource(Format.sportLabel(live.sport)), Modifier.weight(1f).padding(start = 8.dp),
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SignalLabel(
                    if (paused) Signal.WAITING else Signal.READY,
                    stringResource(if (paused) R.string.live_paused else R.string.live_recording),
                )
                if (live.persistLate) PersistenceWarning(live)
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val largeText = LocalDensity.current.fontScale > 1.3f
                    Text(
                        hr?.toString() ?: "–", style = MaterialTheme.typography.displayLarge.tabular(),
                        fontSize = if (largeText) 64.sp else 100.sp, lineHeight = if (largeText) 72.sp else 110.sp,
                        fontWeight = FontWeight.SemiBold, color = if (hr == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                    )
                    Text(stringResource(R.string.live_hr), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    if (zone != null && zones != null) {
                        Text(
                            stringResource(R.string.ux_live_zone, zones.zones.label(zone), zoneRangeText(zones.zones, zone)),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    if (hr == null) {
                        val label = if (sensor.signal == Signal.READY) R.string.ux_waiting else sensor.statusText()
                        SignalLabel(if (sensor.signal == Signal.READY) Signal.WAITING else sensor.signal, stringResource(label))
                    }
                }
                live.program?.let { program ->
                    LinearProgressIndicator(
                        progress = { (activeMs.toFloat() / program.totalMs.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (LocalDensity.current.fontScale > 1.3f) {
                    LiveMetric(Format.duration(activeMs), stringResource(R.string.live_time))
                    if (live.outdoor) {
                        LiveMetric(Format.distanceKm(live.distanceM, locale), stringResource(R.string.live_distance))
                        LiveMetric(Format.pace(paceSecondsPerKm(live.speedMps)), stringResource(R.string.live_pace))
                    }
                } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiveMetric(Format.duration(activeMs), stringResource(R.string.live_time), Modifier.weight(1f))
                    if (live.outdoor) {
                        LiveMetric(Format.distanceKm(live.distanceM, locale), stringResource(R.string.live_distance), Modifier.weight(1f))
                        LiveMetric(Format.pace(paceSecondsPerKm(live.speedMps)), stringResource(R.string.live_pace), Modifier.weight(1f))
                    }
                }
                live.program?.let { ProgramBlock(it, activeMs) }
                if (live.recoveryStartUtcMs != null) malteish.athlete.ui.training.RecoveryBlock(live, now, app)
                Disclosure(stringResource(R.string.ux_live_controls), icon = R.drawable.ic_sliders) {
                    StatusRow(live, sensor, now)
                    if (!paused && live.recoveryStartUtcMs == null) malteish.athlete.ui.training.RecoveryBlock(live, now, app)
                    Muted(stringResource(R.string.live_elapsed, Format.duration(now - live.startUtcMs)))
                    if (live.outdoor) {
                        val avg = activeMs.takeIf { live.distanceM > 50 }?.let { it / 1000.0 / (live.distanceM / 1000.0) }
                        Muted(stringResource(R.string.live_avg_pace, Format.pace(avg)))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { if (paused) app.resume() else app.pause() },
                    enabled = !stopping,
                    modifier = Modifier.weight(2f).heightIn(min = 64.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (paused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        contentColor = MaterialTheme.colorScheme.background,
                    ),
                ) { Text(stringResource(if (paused) R.string.action_resume else R.string.action_pause), style = MaterialTheme.typography.titleMedium) }
                OutlinedButton(
                    onClick = { confirmStop = true }, enabled = !stopping,
                    modifier = Modifier.weight(1f).heightIn(min = 64.dp),
                ) { Text(stringResource(R.string.action_stop), style = MaterialTheme.typography.titleMedium) }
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
    SectionCard(null) {
        if (step == null) {
            Text(stringResource(R.string.live_program_done), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Muted(stringResource(R.string.live_program_done_hint))
        } else {
            val counter = stringResource(R.string.live_step_counter, step.index + 1, pos.stepCount)
            val round = if (step.rounds > 0) stringResource(R.string.live_step_round, step.round, step.rounds) else null
            Text(listOfNotNull(counter, round).joinToString(" · "), style = MaterialTheme.typography.labelLarge)
            Text(
                stringResource(Announcer.movementLabel(step.movement)), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(
                stringResource(R.string.ux_remaining) + " · " + Format.duration(pos.remainingMs + 999),
                style = MaterialTheme.typography.headlineSmall.tabular(),
            )
            val next = pos.next
            Muted(
                if (next == null) stringResource(R.string.live_step_last)
                else stringResource(R.string.live_step_next, stringResource(Announcer.movementLabel(next.movement)), Format.duration(next.durationMs)),
            )
        }
    }
}

/** Drops stale, disconnected and contact-loss readings instead of displaying the last known pulse. */
internal fun liveHeartRate(live: LiveState, sensor: SensorStatus, nowUtcMs: () -> Long): Int? {
    val timestamp = live.heartRateUtcMs ?: return null
    if (sensor.connection != SensorConnection.STREAMING || SensorStream.HR !in sensor.streams ||
        nowUtcMs() - timestamp !in 0L until 5_000L || live.contact == false || sensor.contact == false
    ) return null
    return live.heartRate?.takeIf { it > 0 }
}

@Composable
private fun LiveMetric(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, style = MaterialTheme.typography.headlineSmall.tabular(), textAlign = TextAlign.Center)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun PersistenceWarning(live: LiveState) {
    Text(
        stringResource(R.string.persist_late, live.lastPersistedUtcMs?.let { Format.time(it) } ?: "–"),
        color = MaterialTheme.colorScheme.error,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
    )
}

/** Sensor, GPS and saving state in words, never by colour alone (spec 6). */
@Composable
private fun StatusRow(live: LiveState, sensor: SensorStatus, now: Long) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SensorIndicator(sensor)
        if (live.outdoor) {
            val gps = when (live.gps) {
                GpsState.NOT_USED -> null
                GpsState.NO_PERMISSION -> stringResource(R.string.gps_state_no_permission)
                GpsState.DISABLED -> stringResource(R.string.gps_state_disabled)
                GpsState.WAITING -> stringResource(R.string.gps_state_waiting)
                GpsState.OK -> stringResource(R.string.gps_state_ok, live.gpsAccuracyM?.let { "%.0f".format(it) } ?: "?")
                GpsState.STALE -> stringResource(R.string.gps_state_stale, ((now - (live.lastFixUtcMs ?: now)) / 1000).toString())
            }
            gps?.let {
                val signal = when (live.gps) {
                    GpsState.OK -> Signal.READY
                    GpsState.WAITING, GpsState.NOT_USED -> Signal.WAITING
                    else -> Signal.ATTENTION
                }
                Text(it, style = MaterialTheme.typography.bodyMedium, color = signal.color())
            }
        } else {
            Text(stringResource(R.string.env_indoor_no_gps), style = MaterialTheme.typography.bodyMedium)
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
