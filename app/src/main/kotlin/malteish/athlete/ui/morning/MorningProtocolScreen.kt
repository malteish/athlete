package malteish.athlete.ui.morning

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import malteish.athlete.R
import malteish.athlete.hrv.Breathing
import malteish.athlete.hrv.MeasurementTiming
import malteish.athlete.hrv.MorningProtocol
import malteish.athlete.hrv.Posture
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Muted
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.rememberKeepAboveKeyboard

/** Choosing the protocol; saving a changed one creates the next protocol version (spec 3.11). */
@Composable
fun MorningProtocolScreen(vm: MorningViewModel, onDone: () -> Unit) {
    val current by vm.protocol.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    var loaded by rememberSaveable { mutableStateOf(false) }
    var posture by rememberSaveable { mutableStateOf(Posture.LYING) }
    var timing by rememberSaveable { mutableStateOf(MeasurementTiming.AFTER_WAKING) }
    var breathing by rememberSaveable { mutableStateOf(Breathing.SPONTANEOUS) }
    var rate by rememberSaveable { mutableStateOf("6") }
    var stabilisation by rememberSaveable { mutableStateOf(60) }
    var measurement by rememberSaveable { mutableStateOf(120) }
    LaunchedEffect(current) {
        val p = current?.protocol ?: return@LaunchedEffect
        if (loaded) return@LaunchedEffect
        loaded = true
        posture = p.posture
        timing = p.timing
        breathing = p.breathing
        p.pacedBreathsPerMin?.let { rate = formatRate(it, locale) }
        stabilisation = p.stabilisationS
        measurement = p.measurementS
    }
    val rateValue = rate.replace(',', '.').toDoubleOrNull()
    val candidate = runCatching {
        MorningProtocol(
            posture = posture,
            timing = timing,
            breathing = breathing,
            pacedBreathsPerMin = if (breathing == Breathing.PACED) rateValue else null,
            stabilisationS = stabilisation,
            measurementS = measurement,
        )
    }.getOrNull()

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard(stringResource(R.string.morning_posture)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Posture.entries.forEach { p ->
                    ChoiceChip(posture == p, onClick = { posture = p }, label = { Text(stringResource(postureLabel(p))) })
                }
            }
        }
        SectionCard(stringResource(R.string.morning_timing)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MeasurementTiming.entries.forEach { t ->
                    ChoiceChip(timing == t, onClick = { timing = t }, label = { Text(stringResource(timingLabel(t))) })
                }
            }
        }
        SectionCard(stringResource(R.string.morning_breathing)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(breathing == Breathing.SPONTANEOUS, onClick = { breathing = Breathing.SPONTANEOUS }, label = {
                    Text(stringResource(R.string.morning_breathing_spontaneous))
                })
                ChoiceChip(breathing == Breathing.PACED, onClick = { breathing = Breathing.PACED }, label = {
                    Text(stringResource(R.string.morning_breathing_paced))
                })
            }
            if (breathing == Breathing.PACED) {
                OutlinedTextField(
                    value = rate,
                    onValueChange = { rate = it },
                    label = { Text(stringResource(R.string.morning_breathing_rate)) },
                    isError = rateValue == null || rateValue !in 3.0..30.0,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = rememberKeepAboveKeyboard(),
                )
            }
        }
        SectionCard(stringResource(R.string.morning_durations)) {
            Text(stringResource(R.string.morning_stabilisation), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MorningProtocol.STABILISATION_CHOICES_S.forEach { s ->
                    ChoiceChip(stabilisation == s, onClick = { stabilisation = s }, label = { Text("$s s") })
                }
            }
            Text(stringResource(R.string.morning_measurement), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MorningProtocol.MEASUREMENT_CHOICES_S.forEach { s ->
                    ChoiceChip(measurement == s, onClick = { measurement = s }, label = { Text("$s s") })
                }
            }
        }
        Disclosure(stringResource(R.string.ux_protocol_help), icon = R.drawable.ic_book) {
            Muted(stringResource(R.string.morning_protocol_intro))
            Muted(stringResource(R.string.morning_posture_hint))
            Muted(stringResource(R.string.morning_timing_hint))
            Muted(stringResource(R.string.morning_breathing_hint))
            Muted(stringResource(R.string.morning_durations_hint))
        }
        val changed = candidate != null && candidate != current?.protocol
        if (changed) Muted(stringResource(R.string.morning_protocol_new_version, (current?.version ?: 0) + 1))
        Button(
            onClick = { candidate?.let { vm.saveProtocol(it) { onDone() } } },
            enabled = candidate != null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(if (changed) R.string.morning_protocol_save else R.string.morning_protocol_keep)) }
    }
}
