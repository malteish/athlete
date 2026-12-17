package malteish.athlete.ui.strength

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.ZoneId
import kotlinx.coroutines.delay
import malteish.athlete.R
import malteish.athlete.plan.KIND_STRENGTH
import malteish.athlete.plan.toTemplate
import malteish.athlete.strength.Catalogue
import malteish.athlete.strength.EffectiveEntry
import malteish.athlete.strength.EffectiveSet
import malteish.athlete.strength.Exercise
import malteish.athlete.strength.LastTime
import malteish.athlete.strength.StrengthCorrection
import malteish.athlete.strength.StrengthCorrections
import malteish.athlete.strength.StrengthField
import malteish.athlete.strength.Workout
import malteish.athlete.strength.WorkoutState
import malteish.athlete.strength.comparison
import malteish.athlete.strength.effectiveEntries
import malteish.athlete.strength.loadDurationMs
import malteish.athlete.strength.parseMilli
import malteish.athlete.strength.prefill
import malteish.athlete.strength.rating
import malteish.athlete.strength.rpe
import malteish.athlete.strength.sinceLastSetMs
import malteish.athlete.strength.suggestedFlags
import malteish.athlete.training.LoadParams
import malteish.athlete.training.SubjectiveLoads
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Format
import malteish.athlete.ui.MetricRow
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.RpeChooser
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.SectionHeading
import malteish.athlete.ui.Signal
import malteish.athlete.ui.SignalLabel
import malteish.athlete.ui.plan.PlanLinkCard
import malteish.athlete.ui.plan.PlanViewModel
import malteish.athlete.ui.rememberKeepAboveKeyboard
import malteish.athlete.ui.tabular

/**
 * A strength workout focuses on the selected exercise, with last time's sets, a prefilled input and a one-tap
 * confirmation while active. The last set can be taken back and
 * every set can be corrected. After it is finished the same page corrects it and adds forgotten sets (spec 3.3).
 */
@Composable
fun WorkoutScreen(workoutId: String, vm: StrengthViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val showRir by vm.showRir.collectAsStateWithLifecycle()
    val d = data ?: run { Muted("…", Modifier.padding(16.dp)); return }
    val workout = d.workouts.firstOrNull { it.id == workoutId } ?: run { Muted(stringResource(R.string.strength_workout_gone), Modifier.padding(16.dp)); return }
    val catalogue = vm.catalogue(d)
    val lang = catalogueLanguage()
    val live = workout.state == WorkoutState.ACTIVE
    val entries = workout.effectiveEntries()
    var currentId by rememberSaveable(workoutId) { mutableStateOf<String?>(null) }
    var chooseExercise by rememberSaveable(workoutId) { mutableStateOf(false) }
    val current = entries.firstOrNull { it.entry.id == currentId } ?: entries.firstOrNull()
    val visible = if (live) listOfNotNull(current) else entries
    val zone = runCatching { ZoneId.of(workout.timeZone) }.getOrDefault(ZoneId.systemDefault())
    var now by remember { mutableLongStateOf(vm.now()) }
    if (live) LaunchedEffect(Unit) { while (true) { now = vm.now(); delay(1_000) } }

    val drafts = remember(workoutId) { mutableStateMapOf<String, SetDraft>() }
    var addingLater by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var changing by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Pair<EffectiveEntry, EffectiveSet>?>(null) }
    var askFinish by rememberSaveable { mutableStateOf(false) }
    var askDelete by rememberSaveable { mutableStateOf(false) }
    var askTemplate by rememberSaveable { mutableStateOf(false) }
    val template = workout.templateId?.let { id -> d.templates.firstOrNull { it.id == id } }
    // A workout started from a planned session prefills from the target pinned at its start (spec 3.4).
    val planVm: PlanViewModel = viewModel()
    val planData by planVm.data.collectAsStateWithLifecycle()
    val planTarget = planData?.link(KIND_STRENGTH, workout.id)?.target
    val prefillTemplate = template ?: remember(planTarget) { planTarget?.session?.toTemplate("plan", 0) }
    // The set that was confirmed last in this screen: it gets a prominent "take back" (spec 3.3).
    var lastConfirmed by rememberSaveable { mutableStateOf<String?>(null) }
    val loc = locale()

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                if (live) {
                    if (entries.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                SectionHeading(stringResource(R.string.ux_exercise_position, entries.indexOfFirst { it.entry.id == current?.entry?.id } + 1, entries.size))
                                Text(
                                    template?.name ?: stringResource(R.string.strength_workout_live),
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (entries.size > 1) Box {
                                TextButton(onClick = { chooseExercise = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.ux_choose_exercise))
                                }
                                DropdownMenu(expanded = chooseExercise, onDismissRequest = { chooseExercise = false }) {
                                    entries.forEach { entry ->
                                        DropdownMenuItem(
                                            text = { Text(catalogue[entry.exerciseRef]?.name(lang) ?: entry.exerciseRef) },
                                            onClick = { currentId = entry.entry.id; chooseExercise = false },
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        SignalLabel(Signal.READY, stringResource(R.string.strength_workout_live), Format.dateTime(workout.startUtcMs, zone))
                    }
                    val rest = sinceLastSetMs(workout, now)
                    if (rest != null) SectionCard(stringResource(R.string.ux_set_pause)) {
                        Text(Format.duration(rest), style = MaterialTheme.typography.headlineMedium.tabular())
                    }
                } else {
                    SignalLabel(
                        Signal.READY, stringResource(R.string.strength_workout_done), Format.dateTime(workout.startUtcMs, zone),
                        prominent = true,
                    )
                    if (workout.manual) Muted(stringResource(R.string.strength_manual_workout))
                    workout.endUtcMs?.let { MetricRow(stringResource(R.string.strength_duration), Format.duration(it - workout.startUtcMs)) }
                }
            }
            items(visible, key = { it.entry.id }) { e ->
                val index = entries.indexOf(e)
                val exercise = catalogue[e.exerciseRef]
                if (exercise == null) {
                    SectionCard(e.exerciseRef) { Muted(stringResource(R.string.strength_unknown_exercise)) }
                    return@items
                }
                val last = remember(d, e.entry.id) { e.comparison(d.workouts, workout) }
                val templateItem = prefillTemplate?.items?.getOrNull(index)?.takeIf { it.exerciseRef == e.entry.exerciseRef }
                val counted = e.sets.filter { it.counts }
                val draft = drafts[e.entry.id] ?: SetDraft.of(
                    prefill(counted.size, last, templateItem, e.sets), loc, flags = last.suggestedFlags(counted.size),
                )
                val inputOpen = live || addingLater == e.entry.id
                EntryCard(
                    index = index,
                    workout = workout,
                    entry = e,
                    exercise = exercise,
                    last = last,
                    showRir = showRir,
                    draft = draft,
                    inputOpen = inputOpen,
                    lastConfirmed = lastConfirmed,
                    onDraft = { drafts[e.entry.id] = it },
                    onConfirm = {
                        val values = draft.values()
                        vm.confirm(workout.id, e.entry.id, values, if (showRir) draft.rirValue() else null, draft.flags, addedLater = !live) { id ->
                            lastConfirmed = id
                            drafts.remove(e.entry.id)
                            if (!live && addingLater == e.entry.id) addingLater = null
                        }
                    },
                    onUndo = { s ->
                        vm.withdraw(workout.id, s.set.id)
                        // The values go back into the input row, so nothing typed is lost.
                        drafts[e.entry.id] = SetDraft.of(s.values, loc, s.rir, s.flags)
                        lastConfirmed = null
                    },
                    onRestore = { s -> vm.restore(workout.id, s.set.id) },
                    onEdit = { s -> editing = e to s },
                    onOpenExercise = { navigator.push(Route.ExerciseDetail(e.exerciseRef)) },
                    onSuperset = { linked -> vm.setSuperset(workout, index, linked) },
                    onChange = { changing = e.entry.id },
                    onRemove = { vm.removeEmptyEntry(e.entry.id) },
                    onAddLater = { addingLater = e.entry.id },
                    onNote = { vm.setEntryNote(e.entry.id, it) },
                )
            }
            item {
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text(stringResource(R.string.strength_add_exercise))
                }
            }
            item {
                Disclosure(stringResource(R.string.strength_workout_notes), summary = workout.note?.takeIf { it.isNotBlank() }, icon = R.drawable.ic_note) {
                    NoteField(workout.note.orEmpty(), stringResource(R.string.strength_workout_note)) { vm.setWorkoutNote(workout.id, it) }
                    BodyWeightField(workout) { vm.setBodyWeight(workout.id, it) }
                }
            }
            if (!live) item { RatingCard(workout, zone, loc) { vm.setRating(workout.id, it) } }
            item {
                Disclosure(stringResource(R.string.ux_other_options), icon = R.drawable.ic_sliders) {
                    if (live) {
                        MetricRow(stringResource(R.string.strength_elapsed), Format.duration(now - workout.startUtcMs))
                        MetricRow(
                            stringResource(R.string.strength_since_last_set),
                            sinceLastSetMs(workout, now)?.let { Format.duration(it) } ?: "–",
                            explanation = stringResource(R.string.strength_since_last_set_info),
                        )
                    } else {
                        OutlinedButton(onClick = { askTemplate = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.strength_save_as_template)) }
                    }
                    runCatching { java.time.LocalDate.parse(workout.localDate) }.getOrNull()?.let { date ->
                        PlanLinkCard(workout.id, KIND_STRENGTH, date, planVm, navigator)
                    }
                    TextButton(onClick = { askDelete = true }) { Text(stringResource(R.string.strength_delete_workout), color = MaterialTheme.colorScheme.error) }
                }
            }
            val layer = StrengthCorrections(workout.corrections)
            if (layer.history.isNotEmpty()) {
                item { CorrectionHistory(layer.history, workout, catalogue, lang, zone) { vm.revoke(it) } }
            }
        }
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                if (live) OutlinedButton(onClick = { askFinish = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                    Text(stringResource(R.string.strength_finish))
                } else BigButton(stringResource(R.string.ux_done), onClick = { navigator.back() })
            }
        }
    }

    if (picking) {
        ExercisePicker(
            catalogue, onDismiss = { picking = false },
            onPick = { picking = false; vm.addExercise(workout.id, it.ref) { id -> currentId = id } },
            onCreate = { vm.saveExercise(it) }, createdUtcMs = vm::createdNow,
        )
    }
    changing?.let { entryId ->
        val e = entries.firstOrNull { it.entry.id == entryId }
        val profile = e?.let { catalogue[it.exerciseRef]?.profile }
        ExercisePicker(
            catalogue, onDismiss = { changing = null },
            onPick = { changing = null; if (e != null && it.ref != e.exerciseRef) vm.changeExercise(workout.id, entryId, it.ref) },
            onCreate = { vm.saveExercise(it) }, createdUtcMs = vm::createdNow, profile = profile,
        )
    }
    editing?.let { (e, s) ->
        val exercise = catalogue[e.exerciseRef]
        if (exercise != null) {
            EditSetDialog(
                stringResource(R.string.strength_edit_set, s.position + 1), SetDraft.of(s.values, loc, s.rir, s.flags), exercise, showRir,
                onDismiss = { editing = null },
                onSave = { draft ->
                    vm.correct(workout.id, s, draft.values(), if (showRir) draft.rirValue() else s.rir, draft.flags)
                    editing = null
                },
            )
        }
    }
    if (askFinish) {
        AlertDialog(
            onDismissRequest = { askFinish = false },
            title = { Text(stringResource(R.string.strength_finish_title)) },
            text = { Text(stringResource(R.string.strength_finish_text)) },
            confirmButton = { TextButton(onClick = { askFinish = false; vm.finish(workout.id) }) { Text(stringResource(R.string.strength_finish)) } },
            dismissButton = { TextButton(onClick = { askFinish = false }) { Text(stringResource(R.string.strength_keep_training)) } },
        )
    }
    if (askDelete) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            title = { Text(stringResource(R.string.strength_delete_title)) },
            text = { Text(stringResource(R.string.strength_delete_text, malteish.athlete.ui.plan.deletedAssignmentText(KIND_STRENGTH, workout.id, planVm))) },
            confirmButton = { TextButton(onClick = { askDelete = false; vm.delete(workout.id) { navigator.back() } }) { Text(stringResource(R.string.action_delete_confirm)) } },
            dismissButton = { TextButton(onClick = { askDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (askTemplate) {
        var name by rememberSaveable { mutableStateOf(template?.name ?: "") }
        AlertDialog(
            onDismissRequest = { askTemplate = false },
            title = { Text(stringResource(R.string.strength_save_as_template)) },
            text = { OutlinedTextField(name, { name = it.take(200) }, label = { Text(stringResource(R.string.strength_template_name)) }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    askTemplate = false
                    vm.templateFromWorkout(workout, name.trim()) { navigator.push(Route.TemplateEdit(it)) }
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { askTemplate = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun EntryCard(
    index: Int,
    workout: Workout,
    entry: EffectiveEntry,
    exercise: Exercise,
    last: LastTime?,
    showRir: Boolean,
    draft: SetDraft,
    inputOpen: Boolean,
    lastConfirmed: String?,
    onDraft: (SetDraft) -> Unit,
    onConfirm: () -> Unit,
    onUndo: (EffectiveSet) -> Unit,
    onRestore: (EffectiveSet) -> Unit,
    onEdit: (EffectiveSet) -> Unit,
    onOpenExercise: () -> Unit,
    onSuperset: (Boolean) -> Unit,
    onChange: () -> Unit,
    onRemove: () -> Unit,
    onAddLater: () -> Unit,
    onNote: (String) -> Unit,
) {
    val lang = catalogueLanguage()
    val live = workout.state == WorkoutState.ACTIVE
    val group = entry.entry.supersetGroup
    SectionCard(null) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpenExercise).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("${index + 1}. ${exercise.name(lang)}", style = MaterialTheme.typography.titleLarge)
                if (group != null) Text(stringResource(R.string.strength_superset_label, group), style = MaterialTheme.typography.labelLarge)
                if (entry.exerciseCorrected) Muted(stringResource(R.string.strength_exercise_corrected))
            }
            Text(stringResource(R.string.strength_history_short), style = MaterialTheme.typography.labelLarge)
        }
        val counted = entry.sets.filter { it.counts }
        val comparisonLabel = if (last?.selected == true) R.string.strength_repeat_value else R.string.strength_last_time_short
        if (last?.selected == true) {
            Muted(stringResource(R.string.strength_repeat_source, last.localDate, counted.size, last.sets.size))
            last.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        } else if (last != null) {
            Muted(stringResource(R.string.strength_last_time, last.localDate, last.sets.map { setText(it.values, exercise.profile) }.joinToString("; ").ifEmpty { "–" }))
            last.note?.let { Text(stringResource(R.string.strength_last_note, it), style = MaterialTheme.typography.bodyMedium) }
        }
        entry.sets.forEach { s ->
            SetRow(s, exercise, last?.sets?.getOrNull(counted.indexOf(s)), live && s.set.id == lastConfirmed && s.counts, comparisonLabel,
                onUndo = { onUndo(s) }, onRestore = { onRestore(s) }, onEdit = { onEdit(s) })
        }
        if (inputOpen) {
            HorizontalDivider()
            val n = counted.size + 1
            val previous = last?.sets?.getOrNull(n - 1)
            val nextLabel = if (last?.selected == true && previous == null) R.string.strength_repeat_extra else R.string.strength_next_set
            Text(
                stringResource(nextLabel, n) + (previous?.let { " · " + stringResource(comparisonLabel, setText(it.values, exercise.profile)) } ?: ""),
                style = MaterialTheme.typography.titleSmall,
            )
            SetFields(draft, exercise, showRir, onDraft)
            BigButton(
                if (live) stringResource(R.string.ux_next_set, n) else stringResource(R.string.strength_add_set_later),
                onClick = onConfirm,
                enabled = draft.valid(exercise.profile),
            )
        } else {
            OutlinedButton(onClick = onAddLater) { Text(stringResource(R.string.strength_add_forgotten_set)) }
        }
        Disclosure(stringResource(R.string.strength_exercise_note), summary = entry.entry.note?.takeIf { it.isNotBlank() }, icon = R.drawable.ic_note) {
            NoteField(entry.entry.note.orEmpty(), stringResource(R.string.strength_exercise_note), onNote)
        }
        Disclosure(stringResource(R.string.ux_other_options), icon = R.drawable.ic_sliders) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (index > 0) {
                    val linked = group != null && workout.entries[index - 1].supersetGroup == group
                    TextButton(onClick = { onSuperset(!linked) }) {
                        Text(stringResource(if (linked) R.string.strength_superset_unlink else R.string.strength_superset_link))
                    }
                } else if (group != null) {
                    TextButton(onClick = { onSuperset(false) }) { Text(stringResource(R.string.strength_superset_unlink)) }
                }
                TextButton(onClick = onChange) { Text(stringResource(R.string.strength_change_exercise)) }
                if (entry.sets.isEmpty()) TextButton(onClick = onRemove) { Text(stringResource(R.string.action_remove)) }
            }
        }
    }
}

@Composable
private fun SetRow(s: EffectiveSet, exercise: Exercise, previous: EffectiveSet?, undoable: Boolean, comparisonLabel: Int, onUndo: () -> Unit, onRestore: () -> Unit, onEdit: () -> Unit) {
    val flags = buildList {
        if (s.flags.warmup) add(stringResource(R.string.strength_flag_warmup))
        if (s.flags.drop) add(stringResource(R.string.strength_flag_drop))
        if (s.flags.failure) add(stringResource(R.string.strength_flag_failure))
        s.rir?.let { add(stringResource(R.string.strength_rir_value, malteish.athlete.strength.formatRir(it))) }
        if (s.set.addedLater) add(stringResource(R.string.strength_added_later))
        if (s.corrected.any { it != StrengthField.WITHDRAWN }) add(stringResource(R.string.strength_corrected))
    }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onEdit).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.strength_set_n, s.position + 1) + ": " + setText(s.values, exercise.profile),
                style = MaterialTheme.typography.titleMedium.tabular(),
                fontWeight = FontWeight.Medium,
                textDecoration = if (s.withdrawn) TextDecoration.LineThrough else null,
            )
            if (s.withdrawn) Muted(stringResource(R.string.strength_withdrawn))
            if (flags.isNotEmpty()) Muted(flags.joinToString(" · "))
            previous?.let { Muted(stringResource(comparisonLabel, setText(it.values, exercise.profile))) }
        }
        when {
            s.withdrawn -> TextButton(onClick = onRestore) { Text(stringResource(R.string.strength_restore)) }
            undoable -> OutlinedButton(onClick = onUndo, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.strength_undo)) }
        }
    }
}

/** A note field that saves shortly after typing stops, and at once when the screen is left. */
@Composable
fun NoteField(stored: String, label: String, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(stored) }
    val latest = rememberUpdatedState(Triple(text, stored, onSave))
    LaunchedEffect(text) {
        if (text != stored) {
            delay(700)
            onSave(text)
        }
    }
    DisposableEffect(Unit) {
        onDispose { latest.value.let { (now, was, save) -> if (now != was) save(now) } }
    }
    OutlinedTextField(text, { text = it.take(10_000) }, label = { Text(label) }, modifier = Modifier.fillMaxWidth().then(rememberKeepAboveKeyboard()), minLines = 1)
}

@Composable
private fun BodyWeightField(workout: Workout, onSave: (Long?) -> Unit) {
    val loc = locale()
    var text by rememberSaveable(workout.id) { mutableStateOf(workout.bodyWeightG?.let { decimal(it, loc) }.orEmpty()) }
    val parsed = parseMilli(text)
    val grams = if (text.isBlank()) null else parsed?.takeIf { it > 0 }
    val pending = (text.isBlank() || grams != null) && grams != workout.bodyWeightG
    val flush by rememberUpdatedState { if (pending) onSave(grams) }
    LaunchedEffect(text) {
        delay(700)
        flush()
    }
    // A quick collapse also disposes the editor. Save the last valid edit before the debounce expires.
    DisposableEffect(workout.id) { onDispose { flush() } }
    OutlinedTextField(
        text, { text = it.take(10) },
        label = { Text(stringResource(R.string.strength_body_weight)) },
        supportingText = { Text(stringResource(R.string.strength_body_weight_hint)) },
        isError = text.isNotBlank() && (parsed == null || parsed <= 0),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth().then(rememberKeepAboveKeyboard()),
    )
}

@Composable
private fun CorrectionHistory(history: List<StrengthCorrection>, workout: Workout, catalogue: Catalogue, lang: String, zone: ZoneId, onRevoke: (String) -> Unit) {
    val setNumbers = workout.entries.flatMap { e -> e.sets.mapIndexed { i, s -> s.id to (catalogue[e.exerciseRef]?.name(lang).orEmpty() + " · " + (i + 1)) } }.toMap()
    val entryNames = workout.entries.associate { it.id to (catalogue[it.exerciseRef]?.name(lang) ?: it.exerciseRef) }
    Disclosure(stringResource(R.string.strength_corrections)) {
        Muted(stringResource(R.string.strength_corrections_hint))
        history.asReversed().forEach { c ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val target = setNumbers[c.targetId] ?: entryNames[c.targetId]
                        ?: if (c.targetId == workout.id) stringResource(R.string.strength_this_workout) else c.targetId
                    val value = when (c.field) {
                        StrengthField.EXERCISE -> c.value?.let { catalogue[it]?.name(lang) ?: it }
                        StrengthField.WITHDRAWN -> stringResource(if (c.value == "true") R.string.strength_withdrawn else R.string.strength_restored)
                        else -> c.value ?: "–"
                    }
                    Text("$target · ${fieldName(c.field)}: $value", style = MaterialTheme.typography.bodyMedium)
                    Muted(Format.dateTime(c.createdUtcMs, zone) + (c.revokedUtcMs?.let { " · " + stringResource(R.string.strength_revoked) } ?: ""))
                }
                if (c.revokedUtcMs == null) TextButton(onClick = { onRevoke(c.id) }) { Text(stringResource(R.string.action_revoke)) }
            }
        }
    }
}

@Composable
private fun fieldName(f: StrengthField): String = stringResource(
    when (f) {
        StrengthField.LOAD -> R.string.strength_field_load
        StrengthField.REPS -> R.string.strength_field_reps
        StrengthField.DURATION -> R.string.strength_field_duration
        StrengthField.DISTANCE -> R.string.strength_field_distance
        StrengthField.RIR -> R.string.strength_field_rir
        StrengthField.FLAGS -> R.string.strength_field_flags
        StrengthField.WITHDRAWN -> R.string.strength_field_withdrawn
        StrengthField.EXERCISE -> R.string.strength_field_exercise
        StrengthField.RPE -> R.string.edit_rpe
    },
)

/**
 * Effort rating of the finished workout (spec 3.1, 3.9), entered after the workout or later, and the subjective load
 * it gives: rating × minutes from start to end, rests between sets included. Saved as a correction on the workout,
 * so the time of rating is kept and a change can be revoked.
 */
@Composable
private fun RatingCard(workout: Workout, zone: ZoneId, locale: java.util.Locale, onSave: (Int?) -> Unit) {
    val stored = workout.rpe()
    var rpe by rememberSaveable(stored) { mutableStateOf(stored) }
    SectionCard(stringResource(R.string.edit_rpe)) {
        RpeChooser(rpe) { rpe = it }
        Button(enabled = rpe != stored, onClick = { onSave(rpe) }) { Text(stringResource(R.string.action_save)) }
        val load = workout.loadDurationMs()?.let { SubjectiveLoads.of(stored, it, workout.rating()?.createdUtcMs) }
        MetricRow(
            stringResource(R.string.load_subjective),
            load?.let { stringResource(R.string.load_subjective_value, it.rpe, String.format(locale, "%.1f", it.minutes), String.format(locale, "%.0f", it.au)) }
                ?: stringResource(R.string.load_no_rating),
            load?.ratedUtcMs?.let { stringResource(R.string.load_rated_at, Format.dateTime(it, zone)) } ?: stringResource(R.string.origin_calculated),
            stringResource(R.string.explain_subjective_load_strength, LoadParams.VERSION),
        )
    }
}
