package malteish.athlete.ui.morning

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import malteish.athlete.ui.AthletePalette
import androidx.compose.ui.graphics.Color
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
import malteish.athlete.morning.MorningLive
import malteish.athlete.morning.MorningPhase
import malteish.athlete.morning.VersionedProtocol
import malteish.athlete.sensor.SensorConnection
import malteish.athlete.sensor.SensorStatus
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Format
import malteish.athlete.ui.LocalHrvHidden
import malteish.athlete.ui.Muted
import malteish.athlete.ui.NavigationRow
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.Signal
import malteish.athlete.ui.SignalLabel
import malteish.athlete.ui.chart.ChartPoint
import malteish.athlete.ui.chart.ChartSeries
import malteish.athlete.ui.chart.ElapsedTimeAxis
import malteish.athlete.ui.chart.TimeSeriesChart
import malteish.athlete.ui.chart.rememberChartViewport
import malteish.athlete.ui.granted
import malteish.athlete.ui.signal
import malteish.athlete.ui.statusText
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

/** Both starting points request notification access and recheck the readiness after the system prompt. */
@Composable
internal fun rememberMorningStart(
    vm: MorningViewModel,
    allowed: () -> Boolean = { true },
    onStart: () -> Unit = {},
): () -> Unit {
    val context = LocalContext.current
    val currentAllowed by rememberUpdatedState(allowed)
    val currentOnStart by rememberUpdatedState(onStart)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (currentAllowed()) vm.start(currentOnStart)
    }
    return {
        if (currentAllowed() && vm.canStart()) {
            if (context.granted(Manifest.permission.POST_NOTIFICATIONS)) vm.start(currentOnStart)
            else permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun Setup(vm: MorningViewModel, navigator: Navigator, live: MorningLive) {
    val protocol by vm.protocol.collectAsStateWithLifecycle()
    val sensor by vm.sensorStatus.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val vibrate by vm.vibrate.collectAsStateWithLifecycle()
    val sound by vm.sound.collectAsStateWithLifecycle()
    val keepOn by vm.keepScreenOn.collectAsStateWithLifecycle()
    val starting by vm.starting.collectAsStateWithLifecycle()
    val action = if (starting) MorningAction.LOADING else morningAction(sensor, session.sessionId != null, protocol != null)
    val start = rememberMorningStart(vm)
    LaunchedEffect(Unit) { vm.refreshSensor() }
    val manage = { navigator.push(Route.Sensor) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val compact = maxHeight < 460.dp || maxWidth < 320.dp || LocalDensity.current.fontScale > 1.3f
        // Reserve space for the three closed rows and their gaps. On shorter screens they scroll.
        val manageWithButton = action == MorningAction.SETUP || action == MorningAction.PERMISSION ||
            action == MorningAction.BLUETOOTH || action == MorningAction.CHECK
        val focusHeight = when {
            manageWithButton -> minOf(maxHeight * 0.55f, 340.dp)
            compact -> maxHeight * 0.60f
            else -> minOf(maxHeight * 0.70f, maxHeight - 216.dp)
        }
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = focusHeight).padding(vertical = if (compact) 8.dp else 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 28.dp, Alignment.CenterVertically),
            ) {
                if (action == MorningAction.RESUME) {
                    SignalLabel(Signal.WAITING, stringResource(R.string.morning_session_running))
                } else if (manageWithButton) {
                    SignalLabel(sensor.signal, stringResource(sensor.statusText()), sensor.device?.name, prominent = true)
                } else {
                    val device = listOfNotNull(sensor.device?.name, sensor.batteryPercent?.let { stringResource(R.string.sensor_battery, it) })
                    Row(
                        Modifier.heightIn(min = 48.dp).clickable(
                            role = Role.Button, onClickLabel = stringResource(R.string.action_manage_sensor), onClick = manage,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f, fill = false)) {
                            SignalLabel(sensor.signal, stringResource(sensor.statusText()), device.joinToString(" · ").ifEmpty { null }, prominent = true)
                        }
                        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (action == MorningAction.NO_CONTACT) {
                    ContactGuidance(compact)
                } else {
                    MorningButton(action, compact) {
                        when (action) {
                            MorningAction.START -> start()
                            MorningAction.RESUME -> navigator.push(Route.Live)
                            MorningAction.LOADING, MorningAction.NO_CONTACT -> Unit
                            else -> manage()
                        }
                    }
                }
                live.startError?.let { Text(stringResource(R.string.start_error, it), color = MaterialTheme.colorScheme.error) }
                protocol?.protocol?.let { p ->
                    val duration = Format.duration((p.stabilisationS + p.measurementS) * 1000L)
                    Text(
                        stringResource(R.string.ux_duration_minutes, duration) + " · " + stringResource(postureLabel(p.posture)),
                        style = MaterialTheme.typography.bodyLarge.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Disclosure(stringResource(R.string.ux_guide), icon = R.drawable.ic_book) {
                val p = protocol?.protocol
                Text(stringResource(R.string.ux_guide_strap), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.ux_guide_strap_body), style = MaterialTheme.typography.bodyMedium)
                if (p != null) {
                    Text(stringResource(R.string.ux_guide_position), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.ux_guide_position_body, stringResource(postureLabel(p.posture)), stringResource(timingLabel(p.timing))), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.ux_guide_run), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.ux_guide_run_body, p.stabilisationS, p.measurementS, breathingText(p)), style = MaterialTheme.typography.bodyMedium)
                }
                Text(stringResource(R.string.ux_guide_result), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.ux_guide_result_body), style = MaterialTheme.typography.bodyMedium)
                Muted(stringResource(R.string.morning_intro))
            }
            Disclosure(stringResource(R.string.ux_protocol_options), icon = R.drawable.ic_sliders) {
                protocol?.let {
                    Text(stringResource(R.string.morning_protocol_title, it.version), style = MaterialTheme.typography.titleSmall)
                    ProtocolLines(it.protocol)
                }
                OutlinedButton(onClick = { navigator.push(Route.MorningProtocol) }) { Text(stringResource(R.string.morning_protocol_change)) }
                SwitchRow(stringResource(R.string.morning_vibrate), vibrate, vm::setVibrate)
                SwitchRow(stringResource(R.string.morning_sound), sound, vm::setSound)
                SwitchRow(stringResource(R.string.morning_keep_screen_on), keepOn, vm::setKeepScreenOn)
            }
            NavigationRow(stringResource(R.string.morning_trend_title), icon = R.drawable.ic_trend) { navigator.push(Route.MorningTrend) }
            Spacer(Modifier.height(8.dp))
        }
    }
}

internal enum class MorningAction(val label: Int) {
    START(R.string.morning_start), RESUME(R.string.action_open_live), LOADING(R.string.ux_loading),
    SETUP(R.string.morning_set_up_strap), PERMISSION(R.string.ux_check_access), BLUETOOTH(R.string.ux_open_bluetooth),
    CHECK(R.string.ux_check_strap), NO_CONTACT(R.string.morning_no_contact),
}

internal fun morningAction(sensor: SensorStatus, training: Boolean, loaded: Boolean): MorningAction = when {
    training -> MorningAction.RESUME
    sensor.connection == SensorConnection.NOT_SET_UP -> MorningAction.SETUP
    sensor.connection == SensorConnection.NO_PERMISSION -> MorningAction.PERMISSION
    sensor.connection == SensorConnection.BLUETOOTH_OFF -> MorningAction.BLUETOOTH
    sensor.connection == SensorConnection.STREAMING && sensor.contact == false -> MorningAction.NO_CONTACT
    sensor.signal != Signal.READY -> MorningAction.CHECK
    !loaded -> MorningAction.LOADING
    else -> MorningAction.START
}

@Composable
private fun MorningButton(action: MorningAction, compact: Boolean, onClick: () -> Unit) {
    val ready = action == MorningAction.START
    val accent = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
    val label = stringResource(action.label)
    // Use a flexible rectangular target when a circle would clip enlarged text or push the action off screen.
    if (action == MorningAction.LOADING) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(28.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    } else if (compact || !ready) {
        Button(
            onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = MaterialTheme.colorScheme.background),
        ) { Text(label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center) }
    } else {
        Box(
            Modifier.size(216.dp).border(1.dp, accent.copy(alpha = 0.25f), CircleShape)
                .padding(9.dp).background(accent.copy(alpha = 0.11f), CircleShape).padding(10.dp),
        ) {
            Surface(onClick = onClick, shape = CircleShape, color = accent, contentColor = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.fillMaxSize().semantics { role = Role.Button }) {
                Column(
                    Modifier.padding(horizontal = 18.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                ) {
                    Icon(painterResource(R.drawable.ic_pulse), null, Modifier.size(48.dp))
                    Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun ContactGuidance(compact: Boolean) {
    val accent = MaterialTheme.colorScheme.tertiary
    val shape = if (compact) MaterialTheme.shapes.large else CircleShape
    val size = if (compact) Modifier.fillMaxWidth() else Modifier.size(216.dp)
    Column(
        size.border(1.dp, accent.copy(alpha = 0.65f), shape).padding(if (compact) 16.dp else 25.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Icon(painterResource(R.drawable.ic_attention), null, Modifier.size(28.dp), tint = accent)
        Text(
            stringResource(R.string.ux_contact_help), color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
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
    val remaining = (live.windowEndUtcMs - now).coerceAtLeast(0)
    val total = (live.windowEndUtcMs - live.startUtcMs).coerceAtLeast(1)
    val protocol = live.protocol

    Column(Modifier.fillMaxSize().background(Color(AthletePalette.LIVE_BACKGROUND))) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val phase = stringResource(if (stabilising) R.string.morning_phase_stabilising else R.string.morning_phase_measuring)
            Text(
                phase, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            val largeText = LocalDensity.current.fontScale > 1.3f
            Box(Modifier.size(if (largeText) 154.dp else 212.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { (remaining.toFloat() / total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    strokeWidth = 6.dp,
                )
                if (!largeText) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.ux_remaining), style = MaterialTheme.typography.bodyMedium)
                        Text(Format.duration(remaining + 999), style = MaterialTheme.typography.displayLarge.tabular())
                        Muted(stringResource(R.string.ux_of_duration, Format.duration(total)))
                    }
                }
            }
            if (largeText) {
                Text(
                    stringResource(R.string.ux_remaining) + " · " + Format.duration(remaining + 999),
                    style = MaterialTheme.typography.headlineMedium.tabular(), textAlign = TextAlign.Center,
                )
            }
            Text(
                stringResource(if (stabilising) R.string.morning_phase_stabilising_hint else R.string.morning_phase_measuring_hint),
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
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
            val hidden = LocalHrvHidden.current
            val fresh = (live.heartRate ?: 0) > 0 && live.heartRateUtcMs != null && now - live.heartRateUtcMs < 5_000 && live.contact != false
            val signal = when {
                live.contact == false -> Signal.WARNING
                fresh -> Signal.READY
                else -> Signal.WAITING
            }
            SignalLabel(signal, stringResource(when {
                live.contact == false -> R.string.morning_no_contact
                !fresh -> R.string.morning_signal_waiting
                else -> R.string.morning_signal_ok
            }))
            val q = live.quality
            val pct = q?.artifactPercent
            if (stabilising && pct != null && pct > STRAP_CHECK_PERCENT) {
                Text(stringResource(R.string.morning_check_strap), color = MaterialTheme.colorScheme.tertiary, textAlign = TextAlign.Center)
            }
            if (live.persistLate) Text(
                stringResource(R.string.notification_persist_late), color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
            if (!hidden) Disclosure(stringResource(R.string.ux_live_data), icon = R.drawable.ic_pulse) {
                if (fresh) Text(stringResource(R.string.morning_live_hr, live.heartRate.toString()), style = MaterialTheme.typography.titleMedium.tabular())
                Muted(
                    if (q == null || pct == null) stringResource(R.string.morning_quality_waiting)
                    else stringResource(R.string.morning_quality, q.corrected, q.analysed, Format.share(pct, locale)),
                )
                LiveTachogram(live)
            }
        }
        OutlinedButton(
            onClick = { confirmAbort = true },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 52.dp),
        ) { Text(stringResource(R.string.morning_abort)) }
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
