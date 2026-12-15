package malteish.athlete.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import malteish.athlete.R
import malteish.athlete.backup.BackupFailure
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionListRow
import malteish.athlete.morning.MeasurementState
import malteish.athlete.morning.UnusableReason
import malteish.athlete.morning.Usability
import malteish.athlete.recording.SessionState
import malteish.athlete.recording.Sport
import malteish.athlete.sensor.SensorConnection
import malteish.athlete.ui.morning.MorningViewModel
import malteish.athlete.ui.morning.rememberMorningStart
import malteish.athlete.ui.morning.shortReason
import malteish.athlete.ui.plan.TodayAppointments

/** Current time on the engine clock, updated every second. */
@Composable
fun ticker(app: AppViewModel): State<Long> = produceState(app.nowUtcMs()) {
    while (true) {
        value = app.nowUtcMs()
        delay(1_000 - value % 1_000)
    }
}

/** The three independent starting points and today's real appointments. */
@Composable
fun StartScreen(app: AppViewModel, navigator: Navigator, vm: MorningViewModel = viewModel()) {
    val live by app.live.collectAsStateWithLifecycle()
    val interrupted by app.interrupted.collectAsStateWithLifecycle()
    val morning by vm.live.collectAsStateWithLifecycle()
    val measurements by vm.list.collectAsStateWithLifecycle()
    val starting by vm.starting.collectAsStateWithLifecycle()
    val protocol by vm.protocol.collectAsStateWithLifecycle()
    val sensor by app.sensorStatus.collectAsStateWithLifecycle()
    val backup by app.backupStatus.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { app.refreshBackupStatus() }

    val now by ticker(app)
    val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toString()
    val result = measurements?.firstOrNull { it.localDate == today }
    val usability = result?.let { Usability.of(it.validity, it.noContactCount) }
    val resultZone = result?.let { runCatching { ZoneId.of(it.timeZone) }.getOrNull() } ?: ZoneId.systemDefault()
    val resultTime = result?.let { Format.shortTime(it.startUtcMs, resultZone) }
    val duration = protocol?.protocol?.let { stringResource(R.string.ux_duration_minutes, Format.duration((it.stabilisationS + it.measurementS) * 1_000L)) }
    val canStart = measurements != null && result == null && !starting && morning.measurementId == null &&
        live.sessionId == null && protocol != null && sensor.signal == Signal.READY
    val startMeasurement = rememberMorningStart(
        vm,
        allowed = {
            val currentDay = Instant.ofEpochMilli(vm.nowUtcMs()).atZone(ZoneId.systemDefault()).toLocalDate().toString()
            vm.list.value?.none { it.localDate == currentDay } == true
        },
        onStart = { navigator.push(Route.Morning) },
    )
    val failed = if (result?.state == MeasurementState.INTERRUPTED.name) UnusableReason.INTERRUPTED
        else usability?.reason?.takeUnless { it == UnusableReason.PENDING }
    val pending = usability?.reason == UnusableReason.PENDING && failed == null
    val needsSetup = sensor.connection == SensorConnection.NOT_SET_UP
    val startError = morning.startError
    val statusText = stringResource(sensor.statusText())
    val primarySubtitle = when {
        morning.measurementId != null -> stringResource(R.string.morning_running)
        starting -> stringResource(R.string.ux_loading)
        resultTime != null -> when {
            failed != null -> stringResource(shortReason(failed)).replaceFirstChar { it.titlecase() } + " ·\u00A0" + resultTime
            pending -> stringResource(R.string.ux_pending)
            else -> stringResource(R.string.ux_today_at, resultTime)
        }
        live.sessionId != null -> stringResource(R.string.ux_after_training)
        needsSetup -> stringResource(R.string.morning_set_up_strap)
        startError != null -> stringResource(R.string.start_error, startError)
        sensor.signal == Signal.READY && duration != null -> statusText + " ·\u00A0" + duration.replace(' ', '\u00A0')
        else -> statusText
    }
    val signal = when {
        morning.measurementId != null || starting -> Signal.WAITING
        failed != null -> Signal.WARNING
        pending -> Signal.WAITING
        usability?.valid == true -> Signal.READY
        live.sessionId != null -> Signal.WAITING
        needsSetup || startError != null || sensor.signal == Signal.ATTENTION -> Signal.WARNING
        else -> sensor.signal
    }
    val colors = MaterialTheme.colorScheme

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StartEntry(
            stringResource(R.string.morning_title), primarySubtitle,
            R.drawable.ic_sunrise, Color(AthletePalette.MINT), Color(AthletePalette.MORNING_TILE),
            statusIcon = when (signal) {
                Signal.READY -> R.drawable.ic_check
                Signal.WAITING -> R.drawable.ic_clock
                Signal.WARNING, Signal.ATTENTION -> R.drawable.ic_attention
            },
            statusTint = if (signal == Signal.WAITING) colors.onSurfaceVariant else signal.color(),
            onStart = startMeasurement.takeIf { canStart },
        ) {
            navigator.push(
                if (result != null && morning.measurementId == null) Route.MorningResult(result.id) else Route.Morning,
            )
        }
        StartEntry(
            stringResource(R.string.training_endurance), stringResource(R.string.ux_endurance_subtitle),
            R.drawable.ic_endurance, Color(AthletePalette.PERIWINKLE), Color(AthletePalette.ENDURANCE_TILE),
        ) { navigator.push(Route.EnduranceStart) }
        StartEntry(
            stringResource(R.string.ux_strength_workout), stringResource(R.string.ux_strength_subtitle),
            R.drawable.ic_dumbbell, Color(AthletePalette.LAVENDER), Color(AthletePalette.STRENGTH_TILE),
        ) { navigator.push(Route.StrengthStart) }

        TodayAppointments(now, navigator)

        interrupted.firstOrNull()?.let {
            InterruptedCard(it, app, navigator, canContinue = live.sessionId == null && morning.measurementId == null)
        }
        if (interrupted.size > 1) Muted(stringResource(R.string.today_more_interrupted, interrupted.size - 1))
        // Lost folder access or an overdue daily backup stays visible on Start.
        backup.attention(now)?.let { reason ->
            SectionCard(null) {
                SignalLabel(Signal.ATTENTION, stringResource(R.string.today_backup_title))
                Text(stringResource(backupFailureText(reason)), color = colors.onSurface)
                if (reason != BackupFailure.ACCESS_LOST) Muted(stringResource(R.string.backup_overdue))
                OutlinedButton(onClick = { navigator.push(Route.Data) }) { Text(stringResource(R.string.action_open_data)) }
            }
        }
    }
}

@Composable
private fun StartEntry(
    title: String,
    subtitle: String,
    icon: Int,
    accent: Color,
    tile: Color,
    statusIcon: Int? = null,
    statusTint: Color = accent,
    onStart: (() -> Unit)? = null,
    onOpen: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(color = tile, shape = MaterialTheme.shapes.extraLarge) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stackButton = onStart != null && (maxWidth < 350.dp || LocalDensity.current.fontScale > 1.15f)
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 104.dp).clickable(role = Role.Button, onClick = onOpen)
                            .padding(start = 16.dp, end = if (onStart == null || stackButton) 16.dp else 8.dp, top = 14.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(icon), null,
                            Modifier.size(56.dp).background(accent.copy(alpha = 0.13f), MaterialTheme.shapes.large).padding(12.dp),
                            tint = accent,
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(title, style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (statusIcon != null) Icon(painterResource(statusIcon), null, Modifier.size(16.dp), tint = statusTint)
                                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = if (statusIcon != null) statusTint else colors.onSurfaceVariant)
                            }
                        }
                        if (onStart == null || stackButton) Icon(
                            painterResource(R.drawable.ic_chevron), null, Modifier.size(20.dp), tint = colors.onSurfaceVariant,
                        )
                    }
                    if (onStart != null && !stackButton) QuickStart(onStart, Modifier.padding(end = 14.dp))
                }
                if (onStart != null && stackButton) {
                    QuickStart(onStart, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
                }
            }
        }
    }
}

@Composable
private fun QuickStart(onStart: () -> Unit, modifier: Modifier) {
    Button(onClick = onStart, modifier = modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ux_attempt_start)) }
}

@Composable
private fun InterruptedCard(session: SessionEntity, app: AppViewModel, navigator: Navigator, canContinue: Boolean) {
    val live by app.live.collectAsStateWithLifecycle()
    var confirmFinish by rememberSaveable(session.id) { mutableStateOf(false) }
    SectionCard(stringResource(R.string.interrupted_title)) {
        Text(
            stringResource(
                R.string.interrupted_text,
                stringResource(Format.sportLabel(Sport.valueOf(session.sport))),
                Format.dateTime(session.startUtcMs),
                session.lastPersistedUtcMs?.let { Format.time(it) } ?: "–",
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        live.startError?.let { Text(stringResource(R.string.start_error, it), color = MaterialTheme.colorScheme.error) }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = canContinue, onClick = {
                app.continueSession(session)
                navigator.push(Route.Live)
            }) { Text(stringResource(R.string.action_continue)) }
            OutlinedButton(onClick = { confirmFinish = true }) { Text(stringResource(R.string.action_finish)) }
        }
        Muted(stringResource(R.string.interrupted_hint))
    }
    if (confirmFinish) AlertDialog(
        onDismissRequest = { confirmFinish = false },
        title = { Text(stringResource(R.string.stop_title)) },
        text = { Text(stringResource(R.string.interrupted_hint)) },
        confirmButton = {
            TextButton(onClick = { confirmFinish = false; app.finishInterrupted(session.id) }) {
                Text(stringResource(R.string.action_stop_confirm))
            }
        },
        dismissButton = { TextButton(onClick = { confirmFinish = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** One line per endurance session in the history list. */
@Composable
fun SessionSummaryLine(row: SessionListRow, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    val zone = runCatching { ZoneId.of(row.timeZone) }.getOrDefault(ZoneId.systemDefault())
    Column(modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 6.dp)) {
        val where = stringResource(if (row.outdoor) R.string.env_outdoor else R.string.env_indoor)
        Text(
            "${stringResource(Format.sportLabel(Sport.valueOf(row.sport)))} · $where",
            style = MaterialTheme.typography.titleSmall,
        )
        val parts = buildList {
            add(Format.dateTime(row.startUtcMs, zone))
            row.activeMs?.let { add(Format.duration(it)) }
            row.distanceM?.let { add(Format.distanceKm(it, locale) + " km") }
            row.avgHr?.let { add("Ø ${it.toInt()} bpm") }
        }
        Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium.tabular())
        if (row.manual) Muted(stringResource(R.string.state_manual))
        when (row.state) {
            SessionState.INTERRUPTED.name -> Muted(stringResource(R.string.state_interrupted))
            SessionState.RECORDING.name, SessionState.PAUSED.name -> Muted(stringResource(R.string.state_live))
        }
    }
}
