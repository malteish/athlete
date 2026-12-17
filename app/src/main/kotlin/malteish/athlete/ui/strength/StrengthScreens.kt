package malteish.athlete.ui.strength

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import malteish.athlete.R
import malteish.athlete.strength.Catalogue
import malteish.athlete.strength.Template
import malteish.athlete.strength.TemplateItem
import malteish.athlete.strength.Workout
import malteish.athlete.strength.WorkoutState
import malteish.athlete.strength.effectiveEntries
import malteish.athlete.strength.repeatEntries
import malteish.athlete.strength.repeatableWorkouts
import malteish.athlete.strength.weeklyWorkingSets
import malteish.athlete.ui.AppViewModel
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Format
import malteish.athlete.ui.Muted
import malteish.athlete.ui.NavigationRow
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.SectionHeading
import malteish.athlete.ui.rememberKeepAboveKeyboard

/** Start free or from a template and retain access to manual workouts and the exercise catalogue. */
@Composable
fun StrengthStartScreen(app: AppViewModel, vm: StrengthViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val morning by app.morningLive.collectAsStateWithLifecycle()
    val active = vm.active(data)
    val history = remember(data) { repeatableWorkouts(data?.workouts.orEmpty()) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    var manual by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val templates = data?.templates.orEmpty().filterNot { it.archived }
    val selected = if (selectedId == "") null else templates.firstOrNull { it.id == selectedId } ?: templates.firstOrNull()
    val templateDetails = selected?.let { t -> stringResource(R.string.ux_session_sets, t.items.size, t.items.sumOf { it.sets }) }
    val blocked = morning.measurementId != null
    val catalogue = vm.catalogue(data)
    val lang = catalogueLanguage()
    val free = stringResource(R.string.strength_start_empty)

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (templates.isNotEmpty()) {
            SectionHeading(stringResource(R.string.ux_template_choice))
            Disclosure(selected?.name ?: free, summary = templateDetails, icon = R.drawable.ic_dumbbell) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    templates.forEach { template ->
                        ChoiceChip(selected?.id == template.id, { selectedId = template.id }, label = { Text(template.name) })
                    }
                    ChoiceChip(selected == null, { selectedId = "" }, label = { Text(free) })
                }
                selected?.items.orEmpty().forEach { item ->
                    val name = catalogue[item.exerciseRef]?.name(lang) ?: item.exerciseRef
                    Text("$name · ×${item.sets}", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        when {
            active != null -> BigButton(stringResource(R.string.strength_continue), onClick = { navigator.push(Route.Workout(active.id)) })
            blocked -> NavigationRow(
                stringResource(R.string.morning_running), stringResource(R.string.strength_blocked_by_recording), R.drawable.ic_sunrise,
            ) { navigator.push(Route.Morning) }
            else -> Button(
                onClick = { if (app.morningLive.value.measurementId == null) vm.start(selected) { navigator.push(Route.Workout(it)) } },
                enabled = data != null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
            ) { Text(selected?.let { stringResource(R.string.strength_start_template, it.name) } ?: free, style = MaterialTheme.typography.titleMedium) }
        }
        if (active == null && !blocked && history.isNotEmpty()) {
            NavigationRow(
                stringResource(R.string.strength_repeat), stringResource(R.string.strength_repeat_hint),
                R.drawable.ic_clock, emphasized = true,
            ) { previewId = history.first().id }
        }
        SectionHeading(stringResource(R.string.ux_other_options))
        NavigationRow(stringResource(R.string.strength_templates), icon = R.drawable.ic_plan) { navigator.push(Route.Templates) }
        NavigationRow(stringResource(R.string.strength_catalogue), icon = R.drawable.ic_book) { navigator.push(Route.Catalogue) }
        NavigationRow(stringResource(R.string.strength_add_past), icon = R.drawable.ic_note) { manual = true }
    }
    if (active == null && !blocked) history.firstOrNull { it.id == previewId }?.let { source ->
        RepeatWorkoutDialog(
            history, source, catalogue, onSelect = { previewId = it.id }, onDismiss = { previewId = null },
            onStart = {
                previewId = null
                if (app.morningLive.value.measurementId == null) {
                    vm.start(template = null, repeat = source) { navigator.push(Route.Workout(it)) }
                }
            },
        )
    }
    if (manual) ManualWorkoutDialog(onDismiss = { manual = false }) { date, time, minutes ->
        manual = false
        vm.createManual(date, time, minutes) { navigator.push(Route.Workout(it)) }
    }
}

@Composable
private fun RepeatWorkoutDialog(
    history: List<Workout>,
    source: Workout,
    catalogue: Catalogue,
    onSelect: (Workout) -> Unit,
    onDismiss: () -> Unit,
    onStart: () -> Unit,
) {
    val entries = remember(source) { source.repeatEntries() }
    val zone = runCatching { ZoneId.of(source.timeZone) }.getOrDefault(ZoneId.systemDefault())
    val lang = catalogueLanguage()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.strength_repeat)) },
        text = {
            key(source.id) {
                val pageSize = 4
                val first = history.indexOfFirst { it.id == source.id } / pageSize * pageSize
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Muted(stringResource(R.string.strength_repeat_order))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (index in first until minOf(first + pageSize, history.size)) {
                            val workout = history[index]
                            ChoiceChip(source.id == workout.id, { onSelect(workout) }, { Text((index + 1).toString()) })
                        }
                    }
                    if (history.size > pageSize) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(enabled = first > 0, onClick = { onSelect(history[first - pageSize]) }) {
                                Text(stringResource(R.string.strength_repeat_newer))
                            }
                            TextButton(enabled = first + pageSize < history.size, onClick = { onSelect(history[first + pageSize]) }) {
                                Text(stringResource(R.string.strength_repeat_older))
                            }
                        }
                    }
                    Text(Format.dateTime(source.startUtcMs, zone), style = MaterialTheme.typography.titleMedium)
                    Muted(stringResource(R.string.strength_repeat_counts, entries.size, entries.sumOf { it.sets.size }))
                    source.note?.let { Text(it) }
                    entries.forEachIndexed { index, e ->
                        HorizontalDivider()
                        val exercise = catalogue[e.exerciseRef]
                        Text("${index + 1}. ${exercise?.name(lang) ?: e.exerciseRef}", style = MaterialTheme.typography.titleSmall)
                        e.entry.supersetGroup?.let { Muted(stringResource(R.string.strength_superset_label, it)) }
                        if (exercise != null) e.sets.forEach { set ->
                            val parts = buildList {
                                add(setText(set.values, exercise.profile))
                                if (set.flags.warmup) add(stringResource(R.string.strength_flag_warmup))
                                if (set.flags.drop) add(stringResource(R.string.strength_flag_drop))
                                if (set.flags.failure) add(stringResource(R.string.strength_flag_failure))
                            }
                            Text(parts.joinToString(" · "))
                        }
                        e.entry.note?.let { Muted(it) }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onStart) { Text(stringResource(R.string.strength_repeat_start)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun ManualWorkoutDialog(onDismiss: () -> Unit, onCreate: (LocalDate, LocalTime, Int) -> Unit) {
    val zone = ZoneId.systemDefault()
    var date by rememberSaveable { mutableStateOf(LocalDate.now(zone).toString()) }
    var time by rememberSaveable { mutableStateOf("18:00") }
    var minutes by rememberSaveable { mutableStateOf("60") }
    val d = runCatching { LocalDate.parse(date.trim()) }.getOrNull()?.takeIf { !it.isAfter(LocalDate.now(zone)) }
    val t = runCatching { LocalTime.parse(time.trim()) }.getOrNull()
    val m = minutes.trim().toIntOrNull()?.takeIf { it in 1..24 * 60 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.strength_add_past)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Muted(stringResource(R.string.strength_add_past_hint))
                OutlinedTextField(date, { date = it }, label = { Text(stringResource(R.string.strength_date_label)) }, isError = d == null, singleLine = true)
                OutlinedTextField(time, { time = it }, label = { Text(stringResource(R.string.strength_time_label)) }, isError = t == null, singleLine = true)
                OutlinedTextField(minutes, { minutes = it }, label = { Text(stringResource(R.string.strength_minutes_label)) }, isError = m == null, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = { TextButton(enabled = d != null && t != null && m != null, onClick = { onCreate(d!!, t!!, m!!) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Exercise catalogue with instructions (spec 3.2, 3.10) and the user's own exercises. */
@Composable
fun CatalogueScreen(vm: StrengthViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val catalogue = vm.catalogue(data)
    val lang = catalogueLanguage()
    var query by rememberSaveable { mutableStateOf("") }
    var creating by rememberSaveable { mutableStateOf(false) }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item { Muted(stringResource(R.string.strength_catalogue_intro)) }
        item {
            OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.strength_search)) }, singleLine = true, modifier = Modifier.fillMaxWidth().then(rememberKeepAboveKeyboard()))
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { creating = true }) { Text(stringResource(R.string.strength_create_exercise)) }
                // Label and switch are one control, so a screen reader reads the label with the state.
                Row(
                    Modifier.weight(1f).heightIn(min = 48.dp).toggleable(showArchived, role = Role.Switch) { showArchived = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.strength_show_archived), Modifier.padding(start = 16.dp).weight(1f))
                    Switch(showArchived, null)
                }
            }
        }
        val list = (if (showArchived) catalogue.all.filter { it.archived } + catalogue.search(query, lang) else catalogue.search(query, lang)).distinctBy { it.ref }
        items(list, key = { it.ref }) { e ->
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.push(Route.ExerciseDetail(e.ref)) }.heightIn(min = 56.dp).padding(vertical = 8.dp)) {
                Text(e.name(lang), style = MaterialTheme.typography.titleMedium)
                Muted(
                    listOfNotNull(
                        profileName(e.profile),
                        e.primaryMuscles.takeIf { it.isNotEmpty() }?.map { muscleName(it) }?.joinToString(),
                        stringResource(R.string.strength_own_exercise).takeIf { e.custom },
                        stringResource(R.string.strength_archived).takeIf { e.archived },
                    ).joinToString(" · "),
                )
            }
            HorizontalDivider()
        }
    }
    if (creating) {
        ExerciseEditDialog(null, catalogue, initialName = query, createdUtcMs = vm::createdNow, onDismiss = { creating = false }, onSave = {
            creating = false
            vm.saveExercise(it)
            navigator.push(Route.ExerciseDetail(it.ref))
        })
    }
}

@Composable
fun TemplatesScreen(vm: StrengthViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val lang = catalogueLanguage()
    val catalogue = vm.catalogue(data)
    var naming by rememberSaveable { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Muted(stringResource(R.string.strength_templates_intro)) }
        item { OutlinedButton(onClick = { naming = true }) { Text(stringResource(R.string.strength_new_template)) } }
        val templates = data?.templates.orEmpty().sortedBy { it.name.lowercase() }
        if (templates.isEmpty()) item { Muted(stringResource(R.string.strength_no_templates)) }
        items(templates, key = { it.id }) { t ->
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.push(Route.TemplateEdit(t.id)) }.heightIn(min = 56.dp).padding(vertical = 8.dp)) {
                Text(t.name + if (t.archived) " · " + stringResource(R.string.strength_archived) else "", style = MaterialTheme.typography.titleMedium)
                Muted(t.items.joinToString { (catalogue[it.exerciseRef]?.name(lang) ?: it.exerciseRef) + " ×" + it.sets })
            }
            HorizontalDivider()
        }
    }
    if (naming) {
        var name by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text(stringResource(R.string.strength_new_template)) },
            text = { OutlinedTextField(name, { name = it.take(200) }, label = { Text(stringResource(R.string.strength_template_name)) }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    naming = false
                    val t = vm.newTemplate(name.trim())
                    vm.saveTemplate(t)
                    navigator.push(Route.TemplateEdit(t.id))
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** Edits a template in place; every change is saved at once. Workouts started from it keep what they had. */
@Composable
fun TemplateEditScreen(id: String, vm: StrengthViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val d = data ?: run { Muted("…", Modifier.padding(16.dp)); return }
    val template = d.templates.firstOrNull { it.id == id } ?: run { Muted(stringResource(R.string.strength_template_gone), Modifier.padding(16.dp)); return }
    val catalogue = vm.catalogue(d)
    val lang = catalogueLanguage()
    val loc = locale()
    var picking by rememberSaveable { mutableStateOf(false) }
    var editingItem by rememberSaveable { mutableStateOf<Int?>(null) }
    var askDelete by rememberSaveable { mutableStateOf(false) }
    fun save(t: Template) = vm.saveTemplate(t)
    fun items(update: (MutableList<TemplateItem>) -> Unit) = save(template.copy(items = template.items.toMutableList().also(update)))

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(null) {
            var name by rememberSaveable(id) { mutableStateOf(template.name) }
            OutlinedTextField(name, { name = it.take(200); if (it.isNotBlank()) save(template.copy(name = it.trim())) }, label = { Text(stringResource(R.string.strength_template_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth().then(rememberKeepAboveKeyboard()))
            NoteField(template.note.orEmpty(), stringResource(R.string.strength_template_note)) { save(template.copy(note = it.trim().ifEmpty { null })) }
            Muted(stringResource(R.string.strength_template_id, template.id))
        }
        template.items.forEachIndexed { i, item ->
            val exercise = catalogue[item.exerciseRef]
            SectionCard(null) {
                Text("${i + 1}. " + (exercise?.name(lang) ?: item.exerciseRef), style = MaterialTheme.typography.titleMedium)
                item.supersetGroup?.let { Text(stringResource(R.string.strength_superset_label, it), style = MaterialTheme.typography.labelLarge) }
                Text(stringResource(R.string.strength_template_sets, item.sets) + (exercise?.let { e -> item.values.takeIf { it.presentFields().isNotEmpty() }?.let { " · " + setText(it, e.profile) } } ?: ""))
                item.note?.let { Muted(it) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { editingItem = i }) { Text(stringResource(R.string.strength_edit_values)) }
                    TextButton(enabled = item.sets > 1, onClick = { items { it[i] = item.copy(sets = item.sets - 1) } }) { Text(stringResource(R.string.strength_fewer_sets)) }
                    TextButton(enabled = item.sets < 50, onClick = { items { it[i] = item.copy(sets = item.sets + 1) } }) { Text(stringResource(R.string.strength_more_sets)) }
                    if (i > 0) {
                        val linked = item.supersetGroup != null && template.items[i - 1].supersetGroup == item.supersetGroup
                        TextButton(onClick = {
                            items { list ->
                                if (linked) list[i] = item.copy(supersetGroup = null) else {
                                    val g = list[i - 1].supersetGroup ?: ((list.mapNotNull { it.supersetGroup }.maxOrNull() ?: 0) + 1)
                                    list[i - 1] = list[i - 1].copy(supersetGroup = g)
                                    list[i] = item.copy(supersetGroup = g)
                                }
                            }
                        }) { Text(stringResource(if (linked) R.string.strength_superset_unlink else R.string.strength_superset_link)) }
                        TextButton(onClick = { items { it.add(i - 1, it.removeAt(i)) } }) { Text(stringResource(R.string.strength_move_up)) }
                    }
                    TextButton(onClick = { items { it.removeAt(i) } }) { Text(stringResource(R.string.action_remove)) }
                }
            }
        }
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.strength_add_exercise)) }
        val active = vm.active(d)
        BigButton(stringResource(R.string.strength_start_template, template.name), enabled = active == null, onClick = { vm.start(template) { navigator.push(Route.Workout(it)) } })
        if (active != null) Muted(stringResource(R.string.strength_already_active))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(template.archived, role = Role.Switch) { save(template.copy(archived = it)) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.strength_archived), Modifier.weight(1f))
            Switch(template.archived, null)
        }
        TextButton(onClick = { askDelete = true }) { Text(stringResource(R.string.strength_delete_template), color = MaterialTheme.colorScheme.error) }
    }
    if (picking) {
        ExercisePicker(catalogue, onDismiss = { picking = false }, onPick = { e ->
            picking = false
            items { it.add(TemplateItem(e.ref, null, 3)) }
        }, onCreate = { vm.saveExercise(it) }, createdUtcMs = vm::createdNow)
    }
    editingItem?.let { i ->
        val item = template.items.getOrNull(i)
        val exercise = item?.let { catalogue[it.exerciseRef] }
        if (item != null && exercise != null) {
            EditSetDialog(
                stringResource(R.string.strength_template_values), SetDraft.of(item.values, loc), exercise, showRir = false,
                onDismiss = { editingItem = null },
                onSave = { draft -> editingItem = null; items { it[i] = item.copy(values = draft.values()) } },
                requireComplete = false,
            )
        }
    }
    if (askDelete) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            title = { Text(stringResource(R.string.strength_delete_template)) },
            text = { Text(stringResource(R.string.strength_delete_template_text)) },
            confirmButton = { TextButton(onClick = { askDelete = false; vm.deleteTemplate(template.id); navigator.back() }) { Text(stringResource(R.string.action_delete_confirm)) } },
            dismissButton = { TextButton(onClick = { askDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** Insights → strength: exercises with logged sets, and working sets per muscle group and week (spec 3.2, 3.8). */
@Composable
fun StrengthInsightsScreen(vm: StrengthViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val d = data ?: run { Muted("…", Modifier.padding(16.dp)); return }
    val catalogue = vm.catalogue(d)
    val lang = catalogueLanguage()
    val used = remember(d) {
        d.workouts.flatMap { w -> w.effectiveEntries().filter { e -> e.sets.any { it.counts } }.map { it.exerciseRef to w.startUtcMs } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.max() }.entries.sortedByDescending { it.value }
    }
    val weeks = remember(d) { weeklyWorkingSets(d.workouts, catalogue).entries.take(8) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text(stringResource(R.string.strength_exercises_trained), style = MaterialTheme.typography.titleMedium) }
        if (used.isEmpty()) item { Muted(stringResource(R.string.strength_no_sets_yet)) }
        items(used, key = { it.key }) { (ref, lastMs) ->
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.push(Route.ExerciseDetail(ref)) }.heightIn(min = 56.dp).padding(vertical = 8.dp)) {
                Text(catalogue[ref]?.name(lang) ?: ref, style = MaterialTheme.typography.titleMedium)
                Muted(stringResource(R.string.strength_last_trained, Format.dateTime(lastMs)))
            }
            HorizontalDivider()
        }
        item {
            SectionCard(stringResource(R.string.strength_weekly_sets), Modifier.padding(top = 16.dp)) {
                Muted(stringResource(R.string.strength_weekly_sets_info))
                if (weeks.isEmpty()) Muted(stringResource(R.string.strength_no_sets_yet))
                weeks.forEach { (week, muscles) ->
                    Text(stringResource(R.string.strength_week_of, week.toString()), style = MaterialTheme.typography.titleSmall)
                    muscles.forEach { m ->
                        Text(stringResource(R.string.strength_weekly_row, muscleName(m.muscle), m.direct, m.indirect), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

/** Profile → strength data: export (JSON, CSV), import (JSON) and the RIR setting (spec 3.2, 4). */
@Composable
fun StrengthDataScreen(vm: StrengthViewModel) {
    val showRir by vm.showRir.collectAsStateWithLifecycle()
    val import by vm.import.collectAsStateWithLifecycle()
    val lang = catalogueLanguage()
    var written by remember { mutableStateOf<Boolean?>(null) }
    val exportJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) vm.exportJson(uri) { written = it } }
    val exportCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> if (uri != null) vm.exportCsv(uri, lang) { written = it } }
    val importJson = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importFrom(uri) }
    val today = LocalDate.now().toString()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(R.string.strength_settings)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(showRir, role = Role.Switch) { vm.setShowRir(it) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.strength_show_rir))
                    Muted(stringResource(R.string.strength_show_rir_info))
                }
                Switch(showRir, null)
            }
        }
        SectionCard(stringResource(R.string.strength_export)) {
            Muted(stringResource(R.string.strength_export_info))
            OutlinedButton(onClick = { exportJson.launch("athlete-strength-$today.json") }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.strength_export_json)) }
            OutlinedButton(onClick = { exportCsv.launch("athlete-strength-$today.csv") }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.strength_export_csv)) }
            written?.let { Text(stringResource(if (it) R.string.strength_export_done else R.string.strength_export_failed)) }
        }
        SectionCard(stringResource(R.string.strength_import)) {
            Muted(stringResource(R.string.strength_import_info))
            OutlinedButton(onClick = { vm.clearImport(); importJson.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.strength_import_json))
            }
            when (val s = import) {
                ImportUi.Idle -> Unit
                ImportUi.Working -> Muted("…")
                is ImportUi.Done -> Text(stringResource(R.string.strength_import_done, s.added, s.unchanged))
                is ImportUi.Failed -> Text(stringResource(R.string.strength_import_failed, s.message ?: ""), color = MaterialTheme.colorScheme.error)
                is ImportUi.Rejected -> {
                    Text(stringResource(R.string.strength_import_rejected, s.count), color = MaterialTheme.colorScheme.error)
                    SelectionContainer { Text(s.report, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

/** One line in the shared timeline (spec 3.8). */
@Composable
fun WorkoutSummaryLine(workout: malteish.athlete.strength.Workout, catalogue: malteish.athlete.strength.Catalogue, modifier: Modifier = Modifier) {
    val lang = catalogueLanguage()
    val zone = runCatching { ZoneId.of(workout.timeZone) }.getOrDefault(ZoneId.systemDefault())
    val entries = workout.effectiveEntries()
    Column(modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(stringResource(R.string.training_strength), style = MaterialTheme.typography.titleSmall)
        Text(
            listOfNotNull(
                Format.dateTime(workout.startUtcMs, zone),
                workout.endUtcMs?.let { Format.duration(it - workout.startUtcMs) },
                stringResource(R.string.strength_sets_count, entries.sumOf { e -> e.sets.count { it.isWorkingSet } }),
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
        )
        Muted(entries.joinToString { catalogue[it.exerciseRef]?.name(lang) ?: it.exerciseRef }.ifEmpty { "–" })
        if (workout.manual) Muted(stringResource(R.string.strength_manual_workout))
        if (workout.state == WorkoutState.ACTIVE) Muted(stringResource(R.string.state_live))
    }
}
