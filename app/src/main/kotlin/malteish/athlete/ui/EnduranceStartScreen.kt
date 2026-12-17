package malteish.athlete.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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

/** The free endurance start, with activity and interval choices kept next to the start action. */
@Composable
fun EnduranceStartScreen(app: AppViewModel, navigator: Navigator) {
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
        if (app.morningLive.value.measurementId != null || app.live.value.sessionId != null) return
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

    val morningRunning = morning.measurementId != null
    val sportName = stringResource(Format.sportLabel(sport))
    val environment = stringResource(if (outdoor) R.string.env_outdoor_gps else R.string.env_indoor_no_gps)
    val mode = stringResource(if (intervals) R.string.training_mode_intervals else R.string.training_mode_free)
    val intervalSummary = program?.let { stringResource(R.string.interval_summary, Format.duration(it.totalMs), it.steps.size) }
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeading(stringResource(R.string.ux_sport))
        Disclosure(sportName, summary = environment, icon = R.drawable.ic_endurance) {
            Sport.entries.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { item ->
                        ChoiceChip(
                            selected = sport == item, onClick = { sport = item }, modifier = Modifier.weight(1f),
                            label = { Text(stringResource(Format.sportLabel(item))) },
                        )
                    }
                }
            }
            ChoicePair(stringResource(R.string.env_outdoor_gps), stringResource(R.string.env_indoor_no_gps), outdoor) { outdoor = it }
        }
        Disclosure(mode, summary = intervalSummary, icon = R.drawable.ic_clock) {
            ChoicePair(stringResource(R.string.training_mode_free), stringResource(R.string.training_mode_intervals), !intervals) { intervals = !it }
            if (intervals) IntervalSetupFields(setup, voice) { setupText = it.encode() }
        }
        SensorIndicator(sensor) { navigator.push(Route.Sensor) }
        if (outdoor) GpsLine(app)
        if (intervals && program == null) Text(stringResource(R.string.interval_invalid), color = MaterialTheme.colorScheme.error)

        when {
            live.sessionId != null -> Button(
                onClick = { navigator.push(Route.Live) }, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
            ) { Text(stringResource(R.string.action_open_live), style = MaterialTheme.typography.titleMedium) }
            morningRunning -> NavigationRow(stringResource(R.string.morning_running), icon = R.drawable.ic_sunrise) { navigator.push(Route.Morning) }
            else -> Button(
                onClick = ::onStart,
                enabled = !intervals || program != null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
            ) { Text(stringResource(R.string.ux_endurance_start, sportName), style = MaterialTheme.typography.titleMedium) }
        }

        SectionHeading(stringResource(R.string.ux_other_options))
        H10Memory(sensor, sport, live.sessionId != null || morningRunning, navigator)
        NavigationRow(stringResource(R.string.manual_title), icon = R.drawable.ic_note) { navigator.push(Route.ManualEntry) }
        NavigationRow(stringResource(R.string.tests_title), icon = R.drawable.ic_pulse) { navigator.push(Route.Tests) }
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
