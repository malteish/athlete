package malteish.athlete.ui.strength

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.DecimalFormatSymbols
import java.util.Locale
import malteish.athlete.R
import malteish.athlete.plan.MeasurementProfile
import malteish.athlete.strength.Catalogue
import malteish.athlete.strength.Exercise
import malteish.athlete.strength.LoadConvention
import malteish.athlete.strength.Muscle
import malteish.athlete.strength.SetFlags
import malteish.athlete.strength.SetValues
import malteish.athlete.strength.allowedFields
import malteish.athlete.strength.formatMilli
import malteish.athlete.strength.formatRir
import malteish.athlete.strength.loadUnit
import malteish.athlete.strength.newLocalRef
import malteish.athlete.strength.normaliseRir
import malteish.athlete.strength.ownInstruction
import malteish.athlete.strength.parseMilli
import malteish.athlete.strength.problem
import malteish.athlete.ui.Muted
import malteish.athlete.ui.tabular
import malteish.athlete.ui.rememberKeepAboveKeyboard

/** Language tag for catalogue texts: German if the app shows German, else English. */
@Composable
fun catalogueLanguage(): String = if (LocalConfiguration.current.locales[0].language == "de") "de" else "en"

@Composable
fun locale(): Locale = LocalConfiguration.current.locales[0]

/** A decimal in the display locale, e.g. "42,5" in German (spec 3.3: display localised, storage uniform). */
fun decimal(milli: Long, locale: Locale): String {
    // Only a comma or a point, the two separators parseMilli reads back (e.g. not the Arabic '٫').
    val sep = if (DecimalFormatSymbols.getInstance(locale).decimalSeparator == ',') ',' else '.'
    return formatMilli(milli).replace('.', sep)
}

fun unitLabel(profile: MeasurementProfile, levelText: String): String = when (loadUnit(profile)) {
    "kg" -> "kg"
    null -> ""
    else -> levelText
}

/** "42,5 kg × 8", "+5 kg × 8", "45 s", "40 m · 20 kg" … in the order the profile measures. */
@Composable
fun setText(values: SetValues, profile: MeasurementProfile): String {
    val loc = locale()
    val level = stringResource(R.string.strength_unit_level)
    val parts = mutableListOf<String>()
    values.loadMilli?.let { l ->
        val sign = if (profile == MeasurementProfile.BODYWEIGHT_REPS && l > 0) "+" else ""
        parts += sign + decimal(l, loc) + " " + unitLabel(profile, level)
    }
    val main = buildList {
        values.reps?.let { add(stringResource(R.string.strength_reps_value, it)) }
        values.durationS?.let { add(malteish.athlete.ui.Format.duration(it * 1000L)) }
        values.distanceM?.let { add("$it m") }
    }
    return when {
        parts.isEmpty() -> main.joinToString(" · ")
        values.reps != null && main.size == 1 -> parts.single() + " × " + values.reps
        else -> (main + parts).joinToString(" · ")
    }
}

@Composable
fun muscleName(m: Muscle): String = stringResource(
    when (m) {
        Muscle.CHEST -> R.string.muscle_chest
        Muscle.BACK -> R.string.muscle_back
        Muscle.SHOULDERS -> R.string.muscle_shoulders
        Muscle.BICEPS -> R.string.muscle_biceps
        Muscle.TRICEPS -> R.string.muscle_triceps
        Muscle.FOREARMS -> R.string.muscle_forearms
        Muscle.CORE -> R.string.muscle_core
        Muscle.LOWER_BACK -> R.string.muscle_lower_back
        Muscle.GLUTES -> R.string.muscle_glutes
        Muscle.QUADRICEPS -> R.string.muscle_quadriceps
        Muscle.HAMSTRINGS -> R.string.muscle_hamstrings
        Muscle.CALVES -> R.string.muscle_calves
    },
)

@Composable
fun profileName(p: MeasurementProfile): String = stringResource(
    when (p) {
        MeasurementProfile.WEIGHT_REPS -> R.string.profile_weight_reps
        MeasurementProfile.BODYWEIGHT_REPS -> R.string.profile_bodyweight_reps
        MeasurementProfile.REPS -> R.string.profile_reps
        MeasurementProfile.TIME -> R.string.profile_time
        MeasurementProfile.WEIGHT_TIME -> R.string.profile_weight_time
        MeasurementProfile.DISTANCE_WEIGHT -> R.string.profile_distance_weight
        MeasurementProfile.DISTANCE_TIME -> R.string.profile_distance_time
        MeasurementProfile.MACHINE_LEVEL -> R.string.profile_machine_level
    },
)

/** Text of the input row of one set; kept as text so a half-typed "42," is not lost. */
data class SetDraft(
    val load: String = "",
    val reps: String = "",
    val duration: String = "",
    val distance: String = "",
    val rir: String = "",
    val flags: SetFlags = SetFlags(),
) {
    fun values(): SetValues = SetValues(
        loadMilli = load.takeIf { it.isNotBlank() }?.let(::parseMilli),
        reps = reps.trim().toIntOrNull(),
        durationS = duration.trim().toIntOrNull(),
        distanceM = distance.trim().toIntOrNull(),
    )

    fun rirValue(): Double? = rir.trim().replace(',', '.').toDoubleOrNull()?.let(::normaliseRir)

    /** Whether the text can be stored for [profile]; a template's values need not be [complete]. */
    fun valid(profile: MeasurementProfile, complete: Boolean = true): Boolean {
        if (load.isNotBlank() && parseMilli(load) == null) return false
        if (reps.isNotBlank() && reps.trim().toIntOrNull() == null) return false
        if (duration.isNotBlank() && duration.trim().toIntOrNull() == null) return false
        if (distance.isNotBlank() && distance.trim().toIntOrNull() == null) return false
        if (rir.isNotBlank() && rirValue() == null) return false
        val p = problem(values(), profile) ?: return true
        return !complete && p.startsWith("missing:")
    }

    companion object {
        fun of(values: SetValues?, locale: Locale, rir: Double? = null, flags: SetFlags = SetFlags()) = SetDraft(
            load = values?.loadMilli?.let { decimal(it, locale) }.orEmpty(),
            reps = values?.reps?.toString().orEmpty(),
            duration = values?.durationS?.toString().orEmpty(),
            distance = values?.distanceM?.toString().orEmpty(),
            rir = rir?.let(::formatRir).orEmpty(),
            flags = flags,
        )
    }
}

private fun step(text: String, deltaMilli: Long, allowNegative: Boolean, locale: Locale): String {
    val current = parseMilli(text) ?: 0
    val next = (current + deltaMilli).let { if (allowNegative) it else it.coerceAtLeast(0) }
    return decimal(next, locale)
}

private fun stepInt(text: String, delta: Int): String = ((text.trim().toIntOrNull() ?: 0) + delta).coerceAtLeast(0).toString()

/**
 * The input fields of one set as the exercise's profile asks for them (spec 3.2), each with − and + buttons and a
 * number keyboard; decimal comma, an external keyboard and a screen reader work alike (spec 6). One field per line,
 * so large text does not squeeze them.
 */
@Composable
fun SetFields(draft: SetDraft, exercise: Exercise, showRir: Boolean, onChange: (SetDraft) -> Unit) {
    val loc = locale()
    val allowed = allowedFields(exercise.profile)
    val loadStep = if (loadUnit(exercise.profile) == "kg") (if (exercise.loadConvention == LoadConvention.PER_SIDE) 1_000L else 2_500L) else 1_000L
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if ("load" in allowed) {
            val label = when {
                exercise.profile == MeasurementProfile.BODYWEIGHT_REPS -> stringResource(R.string.strength_field_added_load)
                exercise.loadConvention == LoadConvention.PER_SIDE -> stringResource(R.string.strength_field_load_per_side)
                else -> stringResource(R.string.strength_field_load)
            } + " (" + unitLabel(exercise.profile, stringResource(R.string.strength_unit_level)) + ")"
            StepField(label, draft.load, KeyboardType.Decimal,
                onMinus = { onChange(draft.copy(load = step(draft.load, -loadStep, exercise.profile == MeasurementProfile.BODYWEIGHT_REPS, loc))) },
                onPlus = { onChange(draft.copy(load = step(draft.load, loadStep, true, loc))) },
                onValue = { onChange(draft.copy(load = it)) })
        }
        if ("reps" in allowed) {
            StepField(stringResource(R.string.strength_field_reps), draft.reps, KeyboardType.Number,
                onMinus = { onChange(draft.copy(reps = stepInt(draft.reps, -1))) },
                onPlus = { onChange(draft.copy(reps = stepInt(draft.reps, 1))) },
                onValue = { onChange(draft.copy(reps = it)) })
        }
        if ("durationSeconds" in allowed) {
            StepField(stringResource(R.string.strength_field_duration), draft.duration, KeyboardType.Number,
                onMinus = { onChange(draft.copy(duration = stepInt(draft.duration, -5))) },
                onPlus = { onChange(draft.copy(duration = stepInt(draft.duration, 5))) },
                onValue = { onChange(draft.copy(duration = it)) })
        }
        if ("distanceMeters" in allowed) {
            StepField(stringResource(R.string.strength_field_distance), draft.distance, KeyboardType.Number,
                onMinus = { onChange(draft.copy(distance = stepInt(draft.distance, -5))) },
                onPlus = { onChange(draft.copy(distance = stepInt(draft.distance, 5))) },
                onValue = { onChange(draft.copy(distance = it)) })
        }
        if (showRir) {
            StepField(stringResource(R.string.strength_field_rir), draft.rir, KeyboardType.Decimal,
                onMinus = { onChange(draft.copy(rir = draft.rirValue()?.let { formatRir((it - 1).coerceAtLeast(0.0)) } ?: "")) },
                onPlus = { onChange(draft.copy(rir = formatRir(((draft.rirValue() ?: -1.0) + 1).coerceAtMost(10.0)))) },
                onValue = { onChange(draft.copy(rir = it)) })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(draft.flags.warmup, { onChange(draft.copy(flags = draft.flags.copy(warmup = !draft.flags.warmup))) }, { Text(stringResource(R.string.strength_flag_warmup)) })
            FilterChip(draft.flags.drop, { onChange(draft.copy(flags = draft.flags.copy(drop = !draft.flags.drop))) }, { Text(stringResource(R.string.strength_flag_drop)) })
            FilterChip(draft.flags.failure, { onChange(draft.copy(flags = draft.flags.copy(failure = !draft.flags.failure))) }, { Text(stringResource(R.string.strength_flag_failure)) })
        }
    }
}

@Composable
private fun StepField(label: String, value: String, keyboard: KeyboardType, onMinus: () -> Unit, onPlus: () -> Unit, onValue: (String) -> Unit) {
    val less = stringResource(R.string.strength_step_less, label)
    val more = stringResource(R.string.strength_step_more, label)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = onMinus, modifier = Modifier.heightIn(min = 56.dp).semantics { contentDescription = less }) { Text("−", style = MaterialTheme.typography.titleLarge) }
        OutlinedTextField(
            value = value,
            onValueChange = onValue,
            label = { Text(label) },
            singleLine = true,
            textStyle = MaterialTheme.typography.titleLarge.tabular(),
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
            modifier = Modifier.weight(1f).then(rememberKeepAboveKeyboard(below = 64.dp)),
        )
        OutlinedButton(onClick = onPlus, modifier = Modifier.heightIn(min = 56.dp).semantics { contentDescription = more }) { Text("+", style = MaterialTheme.typography.titleLarge) }
    }
}

/** Dialog to change a confirmed set; the change becomes correction rows (spec 3.3). */
@Composable
fun EditSetDialog(
    title: String,
    initial: SetDraft,
    exercise: Exercise,
    showRir: Boolean,
    onDismiss: () -> Unit,
    onSave: (SetDraft) -> Unit,
    requireComplete: Boolean = true,
) {
    var draft by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { SetFields(draft, exercise, showRir) { draft = it } } },
        confirmButton = { TextButton(onClick = { onSave(draft) }, enabled = draft.valid(exercise.profile, requireComplete)) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * Full-screen exercise picker with search. [profile] limits the list (changing the exercise of logged sets keeps
 * the profile). Own exercises can be created here.
 */
@Composable
fun ExercisePicker(
    catalogue: Catalogue,
    onDismiss: () -> Unit,
    onPick: (Exercise) -> Unit,
    onCreate: ((Exercise) -> Unit)?,
    createdUtcMs: () -> Long,
    profile: MeasurementProfile? = null,
) {
    val lang = catalogueLanguage()
    var query by rememberSaveable { mutableStateOf("") }
    var creating by rememberSaveable { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.strength_pick_title), style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.strength_search)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onCreate != null) OutlinedButton(onClick = { creating = true }) { Text(stringResource(R.string.strength_create_exercise)) }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
                }
                val list = catalogue.search(query, lang).filter { profile == null || it.profile == profile }
                LazyColumn(Modifier.weight(1f)) {
                    items(list, key = { it.ref }) { e ->
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onPick(e) }.padding(vertical = 8.dp),
                        ) {
                            Text(e.name(lang), style = MaterialTheme.typography.titleMedium)
                            Muted(profileName(e.profile) + if (e.custom) " · " + stringResource(R.string.strength_own_exercise) else "")
                        }
                        HorizontalDivider()
                    }
                    if (list.isEmpty()) item { Muted(stringResource(R.string.strength_no_match)) }
                }
            }
        }
    }
    if (creating && onCreate != null) {
        ExerciseEditDialog(
            existing = null,
            catalogue = catalogue,
            initialName = query,
            fixedProfile = profile,
            createdUtcMs = createdUtcMs,
            onDismiss = { creating = false },
            onSave = { e ->
                creating = false
                onCreate(e)
                onPick(e)
            },
        )
    }
}

/**
 * Creates or edits one of the user's own exercises (spec 3.2: "eigene Übungen und Varianten"). The profile of an
 * existing exercise cannot change, because its logged sets were measured that way. For the same reason the load
 * convention (total or per side) is fixed once [hasSets] is true.
 */
@Composable
fun ExerciseEditDialog(
    existing: Exercise?,
    catalogue: Catalogue,
    initialName: String = "",
    fixedProfile: MeasurementProfile? = null,
    hasSets: Boolean = false,
    createdUtcMs: () -> Long,
    onDismiss: () -> Unit,
    onSave: (Exercise) -> Unit,
) {
    val lang = catalogueLanguage()
    var name by rememberSaveable { mutableStateOf(existing?.name(lang) ?: initialName) }
    var profile by rememberSaveable { mutableStateOf(existing?.profile ?: fixedProfile ?: MeasurementProfile.WEIGHT_REPS) }
    var perSideDraft by rememberSaveable { mutableStateOf(existing?.loadConvention == LoadConvention.PER_SIDE) }
    val conventionLocked = existing != null && hasSets
    val perSide = if (conventionLocked) existing?.loadConvention == LoadConvention.PER_SIDE else perSideDraft
    var equipment by rememberSaveable { mutableStateOf(existing?.equipment.orEmpty()) }
    var instructions by rememberSaveable { mutableStateOf(existing?.instruction(lang)?.text.orEmpty()) }
    var primary by remember { mutableStateOf(existing?.primaryMuscles.orEmpty().toSet()) }
    var variantOf by rememberSaveable { mutableStateOf(existing?.variantOf) }
    var archived by rememberSaveable { mutableStateOf(existing?.archived ?: false) }
    var pickVariant by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (existing == null) R.string.strength_create_exercise else R.string.strength_edit_exercise)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(200) }, label = { Text(stringResource(R.string.strength_exercise_name)) }, singleLine = true, modifier = rememberKeepAboveKeyboard())
                Text(stringResource(R.string.strength_profile), style = MaterialTheme.typography.labelLarge)
                if (existing != null || fixedProfile != null) {
                    Text(profileName(profile))
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MeasurementProfile.entries.forEach { p -> FilterChip(profile == p, { profile = p }, { Text(profileName(p)) }) }
                    }
                }
                if (loadUnit(profile) == "kg" && conventionLocked) {
                    Text(stringResource(if (perSide) R.string.strength_convention_per_side else R.string.strength_convention_total))
                    Muted(stringResource(R.string.strength_convention_fixed))
                } else if (loadUnit(profile) == "kg") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!perSide, { perSideDraft = false }, { Text(stringResource(R.string.strength_convention_total)) })
                        FilterChip(perSide, { perSideDraft = true }, { Text(stringResource(R.string.strength_convention_per_side)) })
                    }
                }
                Text(stringResource(R.string.strength_primary_muscles), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Muscle.entries.forEach { m -> FilterChip(m in primary, { primary = if (m in primary) primary - m else primary + m }, { Text(muscleName(m)) }) }
                }
                OutlinedTextField(equipment, { equipment = it.take(200) }, label = { Text(stringResource(R.string.strength_equipment)) }, singleLine = true, modifier = rememberKeepAboveKeyboard())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.strength_variant_of, variantOf?.let { catalogue[it]?.name(lang) } ?: "–"), Modifier.weight(1f))
                    TextButton(onClick = { pickVariant = true }) { Text(stringResource(R.string.action_choose)) }
                    if (variantOf != null) TextButton(onClick = { variantOf = null }) { Text(stringResource(R.string.action_remove)) }
                }
                OutlinedTextField(instructions, { instructions = it.take(10_000) }, label = { Text(stringResource(R.string.strength_instructions)) }, minLines = 3, modifier = rememberKeepAboveKeyboard())
                if (existing != null) {
                    FilterChip(archived, { archived = !archived }, { Text(stringResource(R.string.strength_archived)) })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    val ref = existing?.ref ?: newLocalRef(name, catalogue.refs.toSet())
                    onSave(
                        Exercise(
                            ref = ref,
                            names = mapOf(Exercise.ANY_LANGUAGE to name.trim()),
                            profile = profile,
                            loadConvention = if (perSide && loadUnit(profile) == "kg") LoadConvention.PER_SIDE else LoadConvention.TOTAL,
                            primaryMuscles = Muscle.entries.filter { it in primary },
                            secondaryMuscles = existing?.secondaryMuscles.orEmpty(),
                            equipment = equipment.trim().ifEmpty { null },
                            variantOf = variantOf,
                            instructions = instructions.trim().takeIf { it.isNotEmpty() }?.let { mapOf(Exercise.ANY_LANGUAGE to ownInstruction(it)) }.orEmpty(),
                            custom = true,
                            archived = archived,
                            createdUtcMs = existing?.createdUtcMs ?: createdUtcMs(),
                        ),
                    )
                },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
    if (pickVariant) {
        ExercisePicker(catalogue, onDismiss = { pickVariant = false }, onPick = { variantOf = it.ref; pickVariant = false }, onCreate = null, createdUtcMs = createdUtcMs)
    }
}

/** Shows where an instruction text comes from and under which licence (spec 3.10, 4 Katalogtexte). */
@Composable
fun InstructionBlock(exercise: Exercise) {
    val lang = catalogueLanguage()
    val text = exercise.instruction(lang) ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text.text, style = MaterialTheme.typography.bodyLarge)
        val source = if (text.source == "own") stringResource(R.string.strength_source_own)
        else stringResource(R.string.strength_source_line, text.source, text.author, text.licence)
        Muted(source)
    }
}

@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 64.dp).widthIn(min = 64.dp)) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}
