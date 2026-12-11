package malteish.athlete.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import malteish.athlete.R
import malteish.athlete.recording.Announcer
import malteish.athlete.recording.IntervalProgram
import malteish.athlete.recording.Movement
import malteish.athlete.recording.VoiceStatus

/**
 * Inputs of the walk-run builder (spec 3.1, 2: "Geh-Lauf-Intervalle"): warm-up, repeats of two steps, cool-down.
 * Kept as text so half-typed values survive; [program] says whether they make a valid program.
 */
data class IntervalSetup(
    val warmUpMin: String = "5",
    val repeats: String = "8",
    val first: Movement = Movement.RUN,
    val firstSec: String = "60",
    val second: Movement = Movement.WALK,
    val secondSec: String = "90",
    val coolDownMin: String = "5",
) {
    /** The program, or null when a value is missing or out of range. */
    fun program(): IntervalProgram? = runCatching {
        val warm = minutes(warmUpMin) ?: return null
        val cool = minutes(coolDownMin) ?: return null
        val reps = repeats.trim().toIntOrNull()?.takeIf { it in 1..100 } ?: return null
        val s1 = seconds(firstSec) ?: return null
        val s2 = seconds(secondSec) ?: return null
        if (s1 == 0 && s2 == 0) return null
        IntervalProgram.walkRun(warm, reps, first, s1, second, s2, cool)
    }.getOrNull()

    /** Settings form, one `key=value` per field separated by `;`. */
    fun encode(): String =
        "warm=$warmUpMin;reps=$repeats;m1=${first.code};s1=$firstSec;m2=${second.code};s2=$secondSec;cool=$coolDownMin"

    companion object {
        const val SETTING_KEY = "interval_setup"

        fun decode(text: String?): IntervalSetup {
            if (text == null) return IntervalSetup()
            val m = text.split(';').mapNotNull { part -> part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            val d = IntervalSetup()
            return IntervalSetup(
                warmUpMin = m["warm"] ?: d.warmUpMin,
                repeats = m["reps"] ?: d.repeats,
                first = m["m1"]?.let(Movement::ofCode) ?: d.first,
                firstSec = m["s1"] ?: d.firstSec,
                second = m["m2"]?.let(Movement::ofCode) ?: d.second,
                secondSec = m["s2"] ?: d.secondSec,
                coolDownMin = m["cool"] ?: d.coolDownMin,
            )
        }

        private fun minutes(s: String): Int? = s.trim().ifEmpty { "0" }.toIntOrNull()?.takeIf { it in 0..600 }?.times(60)
        private fun seconds(s: String): Int? = s.trim().ifEmpty { "0" }.toIntOrNull()?.takeIf { it in 0..36_000 }
    }
}

@Composable
fun IntervalSetupFields(setup: IntervalSetup, voice: VoiceStatus, onChange: (IntervalSetup) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(stringResource(R.string.interval_warmup_min), setup.warmUpMin, Modifier.weight(1f)) { onChange(setup.copy(warmUpMin = it)) }
            NumberField(stringResource(R.string.interval_repeats), setup.repeats, Modifier.weight(1f)) { onChange(setup.copy(repeats = it)) }
            NumberField(stringResource(R.string.interval_cooldown_min), setup.coolDownMin, Modifier.weight(1f)) { onChange(setup.copy(coolDownMin = it)) }
        }
        StepFields(stringResource(R.string.interval_first), setup.first, setup.firstSec, { onChange(setup.copy(first = it)) }) {
            onChange(setup.copy(firstSec = it))
        }
        StepFields(stringResource(R.string.interval_second), setup.second, setup.secondSec, { onChange(setup.copy(second = it)) }) {
            onChange(setup.copy(secondSec = it))
        }
        val program = setup.program()
        if (program == null) {
            Text(stringResource(R.string.interval_invalid), color = MaterialTheme.colorScheme.error)
        } else {
            Text(
                stringResource(R.string.interval_summary, Format.duration(program.totalMs), program.steps.size),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Muted(
            stringResource(
                when (voice) {
                    VoiceStatus.READY -> R.string.voice_ready
                    VoiceStatus.UNAVAILABLE -> R.string.voice_unavailable
                    VoiceStatus.UNKNOWN -> R.string.voice_unknown
                },
            ),
        )
        Muted(stringResource(R.string.interval_hint))
    }
}

@Composable
private fun StepFields(label: String, movement: Movement, seconds: String, onMovement: (Movement) -> Unit, onSeconds: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Movement.RUN, Movement.WALK, Movement.HIKE, Movement.BIKE, Movement.REST, Movement.OTHER).forEach { m ->
                FilterChip(selected = movement == m, onClick = { onMovement(m) }, label = { Text(stringResource(Announcer.movementLabel(m))) })
            }
        }
        NumberField(stringResource(R.string.interval_seconds), seconds, Modifier.fillMaxWidth(), onChange = onSeconds)
    }
}

@Composable
fun NumberField(label: String, value: String, modifier: Modifier = Modifier, decimal: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter { it.isDigit() || (decimal && (it == ',' || it == '.')) }.take(9)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
        modifier = modifier.then(rememberKeepAboveKeyboard(below = 64.dp)),
    )
}
