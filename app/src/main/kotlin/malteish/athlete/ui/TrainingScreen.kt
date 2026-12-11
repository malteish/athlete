package malteish.athlete.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import malteish.athlete.R
import malteish.athlete.recording.Sport
import malteish.athlete.recording.StartRequest
import malteish.athlete.sensor.SensorStatus
import malteish.athlete.ui.strength.StrengthStartCard
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Training (spec 6): start an endurance session with the sensor state visible right at the start.
 * Permissions are asked when Start is pressed, not before (spec 6, Gestaltung).
 */
@Composable
fun TrainingScreen(app: AppViewModel, navigator: Navigator) {
    val context = LocalContext.current
    val live by app.live.collectAsStateWithLifecycle()
    val morning by app.morningLive.collectAsStateWithLifecycle()
    val sensor by app.sensorStatus.collectAsStateWithLifecycle()
    var sport by rememberSaveable { mutableStateOf(Sport.RUNNING) }
    var outdoor by rememberSaveable { mutableStateOf(true) }
    var askNoLocation by rememberSaveable { mutableStateOf(false) }
    var intervals by rememberSaveable { mutableStateOf(false) }
    var setupText by rememberSaveable { mutableStateOf<String?>(null) }
    val voice by app.voice.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { if (setupText == null) setupText = app.loadIntervalSetup().encode() }
    LaunchedEffect(intervals) { if (intervals) app.checkVoice() }
    val setup = IntervalSetup.decode(setupText)
    val program = if (intervals) setup.program() else null

    fun startNow(withGps: Boolean) {
        if (intervals && program == null) return
        if (intervals) app.saveIntervalSetup(setup)
        app.start(StartRequest(sport, withGps, program))
        navigator.push(Route.Live)
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (outdoor && !context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) askNoLocation = true else startNow(outdoor)
    }

    fun onStart() {
        val needed = buildList {
            if (!context.granted(Manifest.permission.POST_NOTIFICATIONS)) add(Manifest.permission.POST_NOTIFICATIONS)
            if (outdoor && !context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
        }
        if (needed.isEmpty()) startNow(outdoor) else permissions.launch(needed.toTypedArray())
    }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard(stringResource(R.string.training_endurance)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Sport.entries.forEach { s ->
                    FilterChip(selected = sport == s, onClick = { sport = s }, label = { Text(stringResource(Format.sportLabel(s))) })
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = outdoor, onClick = { outdoor = true }, label = { Text(stringResource(R.string.env_outdoor_gps)) })
                FilterChip(selected = !outdoor, onClick = { outdoor = false }, label = { Text(stringResource(R.string.env_indoor_no_gps)) })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !intervals, onClick = { intervals = false }, label = { Text(stringResource(R.string.training_mode_free)) })
                FilterChip(selected = intervals, onClick = { intervals = true }, label = { Text(stringResource(R.string.training_mode_intervals)) })
            }
            if (intervals) IntervalSetupFields(setup, voice) { setupText = it.encode() }
            SensorLine(sensor) { navigator.push(Route.Sensor) }
            if (outdoor) GpsLine(app)
            if (live.sessionId != null) {
                Muted(stringResource(R.string.training_already_running))
                OutlinedButton(onClick = { navigator.push(Route.Live) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.action_open_live))
                }
            } else {
                val morningRunning = morning.measurementId != null
                Button(
                    onClick = ::onStart,
                    enabled = (!intervals || program != null) && !morningRunning,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                ) {
                    Text(stringResource(R.string.action_start), style = MaterialTheme.typography.titleMedium)
                }
                if (morningRunning) Muted(stringResource(R.string.morning_busy_training))
            }
        }
        SectionCard(stringResource(R.string.manual_title)) {
            Muted(stringResource(R.string.manual_hint))
            OutlinedButton(onClick = { navigator.push(Route.ManualEntry) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_add_manual))
            }
        }
        StrengthStartCard(viewModel(), navigator, blocked = morning.measurementId != null)
        SectionCard(stringResource(R.string.tests_title)) {
            Muted(stringResource(R.string.tests_training_hint))
            OutlinedButton(onClick = { navigator.push(Route.Tests) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.tests_open)) }
        }
    }

    if (askNoLocation) {
        AlertDialog(
            onDismissRequest = { askNoLocation = false },
            title = { Text(stringResource(R.string.location_denied_title)) },
            text = { Text(stringResource(R.string.location_denied_text)) },
            confirmButton = {
                TextButton(onClick = {
                    askNoLocation = false
                    startNow(false)
                }) { Text(stringResource(R.string.action_start_without_gps)) }
            },
            dismissButton = {
                Column {
                    TextButton(onClick = {
                        askNoLocation = false
                        context.openAppSettings()
                    }) { Text(stringResource(R.string.action_app_settings)) }
                    TextButton(onClick = { askNoLocation = false }) { Text(stringResource(R.string.action_cancel)) }
                }
            },
        )
    }
}

@Composable
fun SensorLine(status: SensorStatus, onManage: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(sensorSummary(status), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = onManage, modifier = Modifier.padding(0.dp)) { Text(stringResource(R.string.action_manage_sensor)) }
    }
}

@Composable
private fun GpsLine(app: AppViewModel) {
    val context = LocalContext.current
    when {
        !context.granted(Manifest.permission.ACCESS_FINE_LOCATION) -> Muted(stringResource(R.string.gps_permission_on_start))
        !app.gpsEnabled() -> Column {
            Text(stringResource(R.string.gps_disabled), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { context.openLocationSettings() }) { Text(stringResource(R.string.action_location_settings)) }
        }
        else -> Muted(stringResource(R.string.gps_ready_hint))
    }
}
