package malteish.athlete.ui.plan

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import malteish.athlete.R
import malteish.athlete.training.Benchmark
import kotlinx.serialization.json.Json
import malteish.athlete.plan.DateWindow
import malteish.athlete.plan.EditOperations
import malteish.athlete.plan.EntityId
import malteish.athlete.plan.EntityKind
import malteish.athlete.plan.Load
import malteish.athlete.plan.PROFILE_RULES
import malteish.athlete.plan.Phase
import malteish.athlete.plan.PlanEdits
import malteish.athlete.plan.Priority
import malteish.athlete.plan.Session
import malteish.athlete.plan.SessionKind
import malteish.athlete.plan.toSession
import malteish.athlete.plan.SetSpec
import malteish.athlete.plan.Week
import malteish.athlete.plan.WeekType
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.SectionCard
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Editable text form of one set specification line. */
private data class SetDraft(
    val key: String?,
    val exercise: String,
    val sets: String,
    val reps: String,
    val seconds: String,
    val meters: String,
    val load: String,
    val unit: String,
    val note: String?,
)

private fun encodeDrafts(list: List<SetDraft>): String = list.joinToString("\u001e") {
    listOf(it.key.orEmpty(), it.exercise, it.sets, it.reps, it.seconds, it.meters, it.load, it.unit, it.note.orEmpty()).joinToString("\u001f")
}

private fun decodeDrafts(text: String): List<SetDraft> = if (text.isEmpty()) emptyList() else text.split("\u001e").map { line ->
    val p = line.split("\u001f")
    SetDraft(p[0].ifEmpty { null }, p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8].ifEmpty { null })
}

private fun SetSpec.draft() = SetDraft(
    key, exercise, sets.toString(), reps?.toString().orEmpty(), durationSeconds?.toString().orEmpty(), distanceMeters?.toString().orEmpty(),
    load?.value?.let { malteish.athlete.plan.TableCsv.number(it, 3) }.orEmpty(), load?.unit ?: "kg", note,
)

/**
 * Creates or changes a planned session (spec 3.4): title, kind, date, window or fixed date, priority, abilities, goals,
 * notes, and the steps (as interval text) or set specifications. Saved as one revertible revision.
 */
@Composable
fun PlanSessionEditScreen(planId: String, key: String, weekStart: String, vm: PlanViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val d = data ?: return
    val info = d.plan(planId) ?: return
    val existing = key.takeIf { it.isNotEmpty() }?.let { k -> EntityId(EntityKind.SESSION, k).takeIf { it in info.head.state }?.let(info.head.state::toSession) }
    val initialDate = existing?.localDate ?: weekStart.ifEmpty { vm.today().toString() }

    var title by rememberSaveable { mutableStateOf(existing?.title.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(existing?.kind ?: SessionKind.ENDURANCE) }
    var sport by rememberSaveable { mutableStateOf(existing?.sport ?: "run") }
    var date by rememberSaveable { mutableStateOf(initialDate) }
    var fixed by rememberSaveable { mutableStateOf(existing?.fixedDate ?: false) }
    var earliest by rememberSaveable { mutableStateOf(existing?.window?.earliest.orEmpty()) }
    var latest by rememberSaveable { mutableStateOf(existing?.window?.latest.orEmpty()) }
    var priority by rememberSaveable { mutableStateOf(existing?.priority?.name.orEmpty()) }
    var abilities by rememberSaveable { mutableStateOf(existing?.abilities.orEmpty()) }
    var goals by rememberSaveable { mutableStateOf(existing?.goals.orEmpty()) }
    var notes by rememberSaveable { mutableStateOf(existing?.notes.orEmpty()) }
    var stepText by rememberSaveable { mutableStateOf(existing?.steps?.let(::stepsText).orEmpty()) }
    var setText by rememberSaveable { mutableStateOf(encodeDrafts(existing?.sets.orEmpty().map { it.draft() })) }
    var picking by rememberSaveable { mutableStateOf<Int?>(null) }
    val drafts = decodeDrafts(setText)
    fun updateDraft(i: Int, f: (SetDraft) -> SetDraft) {
        setText = encodeDrafts(drafts.mapIndexed { j, x -> if (j == i) f(x) else x })
    }

    val parsedDate = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
    val window = if (earliest.isBlank() && latest.isBlank()) null else DateWindow(earliest.trim(), latest.trim())
    val sessionKey = existing?.key ?: newKey(info, title.ifBlank { "session" })
    val taken = (info.head.state.entities.keys.map { it.key } - stepKeys(existing?.steps.orEmpty()).toSet() - existing?.sets.orEmpty().map { it.key }.toSet()).toMutableSet()
    taken += sessionKey
    val steps = if (kind == SessionKind.STRENGTH) emptyList() else stepsFromText(stepText, existing?.steps.orEmpty(), sessionKey, taken)
    val sets = if (kind != SessionKind.STRENGTH) emptyList() else drafts.mapNotNull { x ->
        val profile = d.catalog.exercise(x.exercise)?.profile
        val rule = profile?.let { PROFILE_RULES.getValue(it) }
        val k = x.key ?: PlanEdits.uniqueKey("$sessionKey-set", taken).also { taken += it }
        SetSpec(
            key = k, exercise = x.exercise, sets = x.sets.trim().toIntOrNull() ?: return@mapNotNull null,
            reps = x.reps.trim().toIntOrNull(), durationSeconds = x.seconds.trim().toIntOrNull(), distanceMeters = x.meters.trim().toIntOrNull(),
            load = decimal(x.load)?.takeIf { rule == null || rule.loadUnits.isNotEmpty() }?.let { Load(it, if (rule != null && x.unit !in rule.loadUnits) rule.loadUnits.first() else x.unit) },
            note = x.note,
        )
    }
    val valid = title.isNotBlank() && parsedDate != null && steps != null && sets.size == drafts.size

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(if (existing == null) R.string.plan_add_session else R.string.plan_edit)) {
            PlanTextField(stringResource(R.string.plan_session_title), title, { title = it.take(200) }, isError = title.isBlank())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SessionKind.entries.forEach { k -> ChoiceChip(selected = kind == k, onClick = { kind = k }, label = { Text(kindText(k)) }) }
            }
            if (kind != SessionKind.STRENGTH) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("run", "walk", "hike", "bike", "cardio", "other").forEach { s ->
                    ChoiceChip(selected = sport == s, onClick = { sport = s }, label = { Text(sportText(s)) })
                }
            }
            DateField(stringResource(R.string.plan_session_date), date, { date = it })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = fixed, onCheckedChange = { fixed = it })
                Text(stringResource(R.string.plan_fixed_date))
            }
            if (!fixed) {
                Muted(stringResource(R.string.plan_window_hint))
                DateField(stringResource(R.string.plan_window_earliest), earliest, { earliest = it }, optional = true)
                DateField(stringResource(R.string.plan_window_latest), latest, { latest = it }, optional = true)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(selected = priority.isEmpty(), onClick = { priority = "" }, label = { Text(stringResource(R.string.priority_none)) })
                Priority.entries.forEach { p -> ChoiceChip(selected = priority == p.name, onClick = { priority = p.name }, label = { Text(priorityText(p)!!) }) }
            }
        }
        if (kind == SessionKind.STRENGTH) {
            SectionCard(stringResource(R.string.plan_sets)) {
                drafts.forEachIndexed { i, x ->
                    val profile = d.catalog.exercise(x.exercise)?.profile
                    val rule = profile?.let { PROFILE_RULES.getValue(it) }
                    TextButton(onClick = { picking = i }) { Text(d.exerciseName(x.exercise)) }
                    PlanTextField(stringResource(R.string.plan_set_count), x.sets, { v -> updateDraft(i) { it.copy(sets = v) } }, number = true, isError = x.sets.trim().toIntOrNull() == null)
                    if (rule == null || "reps" !in rule.forbidden) PlanTextField(stringResource(R.string.plan_set_reps), x.reps, { v -> updateDraft(i) { it.copy(reps = v) } }, number = true)
                    if (rule == null || "durationSeconds" !in rule.forbidden) PlanTextField(stringResource(R.string.plan_set_seconds), x.seconds, { v -> updateDraft(i) { it.copy(seconds = v) } }, number = true)
                    if (rule == null || "distanceMeters" !in rule.forbidden) PlanTextField(stringResource(R.string.plan_set_meters), x.meters, { v -> updateDraft(i) { it.copy(meters = v) } }, number = true)
                    if (rule == null || rule.loadUnits.isNotEmpty()) {
                        PlanTextField(stringResource(R.string.plan_set_load, if (rule != null && x.unit !in rule.loadUnits) rule.loadUnits.first() else x.unit), x.load, { v -> updateDraft(i) { it.copy(load = v) } }, number = true)
                        if (rule != null && rule.loadUnits.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rule.loadUnits.forEach { u -> ChoiceChip(selected = x.unit == u, onClick = { updateDraft(i) { it.copy(unit = u) } }, label = { Text(u) }) }
                        }
                    }
                    TextButton(onClick = { setText = encodeDrafts(drafts.filterIndexed { j, _ -> j != i }) }) { Text(stringResource(R.string.plan_set_remove)) }
                }
                OutlinedButton(onClick = { picking = drafts.size }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plan_set_add)) }
            }
        } else {
            SectionCard(stringResource(R.string.plan_steps)) {
                PlanTextField(stringResource(R.string.plan_steps_text), stepText, { stepText = it }, singleLine = false, isError = steps == null)
                Muted(stringResource(R.string.plan_steps_hint))
                steps?.takeIf { it.isNotEmpty() }?.let { Text(stepsDescription(it), style = MaterialTheme.typography.bodySmall) }
            }
        }
        SectionCard(stringResource(R.string.plan_tags)) {
            Muted(stringResource(R.string.plan_abilities_hint))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                d.catalog.abilities.forEach { a ->
                    ChoiceChip(selected = a.ref in abilities, onClick = { abilities = if (a.ref in abilities) abilities - a.ref else abilities + a.ref }, label = { Text(a.name) })
                }
            }
            if (d.catalog.goals.isNotEmpty()) {
                Muted(stringResource(R.string.plan_goals_hint))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    d.catalog.goals.forEach { g ->
                        ChoiceChip(selected = g.ref in goals, onClick = { goals = if (g.ref in goals) goals - g.ref else goals + g.ref }, label = { Text(g.title) })
                    }
                }
            }
            PlanTextField(stringResource(R.string.plan_notes), notes, { notes = it.take(4000) }, singleLine = false)
        }
        Button(
            enabled = valid,
            onClick = {
                val session = Session(
                    key = sessionKey, title = title.trim(), kind = kind,
                    sport = if (kind == SessionKind.STRENGTH) null else sport,
                    localDate = parsedDate!!.toString(), fixedDate = fixed, window = if (fixed) null else window,
                    priority = priority.takeIf { it.isNotEmpty() }?.let(Priority::valueOf),
                    abilities = abilities, goals = goals, notes = notes.trim().ifEmpty { null },
                    steps = steps.orEmpty(), sets = sets,
                )
                val result = if (existing == null) PlanEdits.addSession(info.head.state, session) else PlanEdits.replaceSession(info.head.state, session)
                vm.edit(planId, result) { ok -> if (ok) navigator.back() }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.action_save)) }
    }

    picking?.let { index ->
        ExercisePicker(d.catalog.exercises.map { it.ref to it.name }, onDismiss = { picking = null }) { ref ->
            picking = null
            setText = if (index >= drafts.size) {
                encodeDrafts(drafts + SetDraft(null, ref, "3", "", "", "", "", "kg", null))
            } else {
                encodeDrafts(drafts.mapIndexed { j, x -> if (j == index) x.copy(exercise = ref) else x })
            }
        }
    }
}

@Composable
fun sportText(code: String): String = stringResource(
    when (code) {
        "run" -> R.string.sport_running
        "walk" -> R.string.sport_walking
        "hike" -> R.string.plan_sport_hike
        "bike" -> R.string.sport_cycling
        "cardio" -> R.string.plan_sport_cardio
        else -> R.string.sport_other
    },
)

@Composable
private fun ExercisePicker(options: List<Pair<String, String>>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plan_pick_exercise)) },
        text = {
            Column {
                androidx.compose.material3.OutlinedTextField(query, { query = it }, singleLine = true, label = { Text(stringResource(R.string.plan_search)) },
                    modifier = malteish.athlete.ui.rememberKeepAboveKeyboard())
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    options.filter { (ref, name) -> query.isBlank() || name.contains(query, true) || ref.contains(query, true) }.forEach { (ref, name) ->
                        Text(name, Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(ref) }.padding(vertical = 10.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Plan fields, phases (with manual and automatic criteria) and weeks (spec 3.4). */
@Composable
fun PlanStructureScreen(planId: String, vm: PlanViewModel) {
    val data by vm.data.collectAsStateWithLifecycle()
    val d = data ?: return
    val info = d.plan(planId) ?: return
    val plan = info.plan
    val benchmarks by vm.benchmarks.collectAsStateWithLifecycle()
    val state = info.head.state
    var editPhase by rememberSaveable { mutableStateOf<String?>(null) }
    var editWeek by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable(info.head.id) { mutableStateOf(plan.name) }
    var notes by rememberSaveable(info.head.id) { mutableStateOf(plan.notes.orEmpty()) }
    var zone by rememberSaveable(info.head.id) { mutableStateOf(plan.timeZone) }
    var goals by rememberSaveable(info.head.id) { mutableStateOf(plan.goals) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(R.string.plan_fields)) {
            PlanTextField(stringResource(R.string.plan_name), name, { name = it.take(200) })
            PlanTextField(stringResource(R.string.plan_zone), zone, { zone = it.trim() })
            PlanTextField(stringResource(R.string.plan_notes), notes, { notes = it.take(4000) }, singleLine = false)
            if (d.catalog.goals.isNotEmpty()) {
                Muted(stringResource(R.string.plan_goals_hint))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    d.catalog.goals.forEach { g ->
                        ChoiceChip(selected = g.ref in goals, onClick = { goals = if (g.ref in goals) goals - g.ref else goals + g.ref }, label = { Text(g.title) })
                    }
                }
            }
            Button(enabled = name.isNotBlank(), onClick = {
                val ops = buildList {
                    if (name.trim() != plan.name) add(PlanEdits.set(EntityKind.PLAN, null, "name", JsonPrimitive(name.trim())))
                    if (zone != plan.timeZone) add(PlanEdits.set(EntityKind.PLAN, null, "timeZone", JsonPrimitive(zone)))
                    if (notes.trim() != plan.notes.orEmpty()) add(PlanEdits.set(EntityKind.PLAN, null, "notes", notes.trim().ifEmpty { null }?.let(::JsonPrimitive)))
                    if (goals != plan.goals) add(PlanEdits.set(EntityKind.PLAN, null, "goals", JsonArray(goals.map(::JsonPrimitive))))
                }
                if (ops.isNotEmpty()) vm.edit(planId, EditOperations(ops))
            }) { Text(stringResource(R.string.action_save)) }
        }
        SectionCard(stringResource(R.string.plan_phases)) {
            plan.phases.forEach { p ->
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { editPhase = p.key }.padding(vertical = 6.dp)) {
                    Text(p.name, style = MaterialTheme.typography.titleSmall)
                    p.objective?.let { Muted(it) }
                    val range = listOfNotNull(p.minWeeks, p.maxWeeks).joinToString("–")
                    if (range.isNotEmpty()) Muted(stringResource(R.string.plan_phase_weeks, range))
                    if (p.entryCriteria.isNotEmpty()) Text(stringResource(R.string.plan_entry_criteria))
                    p.entryCriteria.forEach { CriterionLine(it, benchmarks) }
                    if (p.exitCriteria.isNotEmpty()) Text(stringResource(R.string.plan_exit_criteria))
                    p.exitCriteria.forEach { CriterionLine(it, benchmarks) }
                }
            }
            OutlinedButton(onClick = { editPhase = "" }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plan_phase_add)) }
        }
        SectionCard(stringResource(R.string.plan_weeks)) {
            plan.weeks.forEach { w ->
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { editWeek = w.key }.padding(vertical = 6.dp)) {
                    Text(stringResource(R.string.plan_week_of, dateText(w.startDate)) + " · " + weekTypeText(w.type.name), style = MaterialTheme.typography.titleSmall)
                    val phaseName = w.phase?.let { k -> plan.phases.firstOrNull { it.key == k }?.name }
                    val targets = w.targets.entries.joinToString { "${it.key}: ${malteish.athlete.plan.TableCsv.number(it.value)}" }
                    Muted(listOfNotNull(phaseName, targets.ifEmpty { null }).joinToString(" · "))
                }
            }
            OutlinedButton(onClick = { editWeek = "" }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plan_week_add)) }
        }
    }

    editPhase?.let { k ->
        val phase = plan.phases.firstOrNull { it.key == k }
        PhaseDialog(phase, benchmarks, onDismiss = { editPhase = null }, onRemove = phase?.let { { editPhase = null; vm.edit(planId, PlanEdits.removePhase(state, it.key)) } }) { updated ->
            editPhase = null
            vm.edit(planId, PlanEdits.putPhase(state, if (phase == null) updated.copy(key = newKey(info, updated.name)) else updated))
        }
    }
    editWeek?.let { k ->
        val week = plan.weeks.firstOrNull { it.key == k }
        WeekDialog(week, plan.phases, onDismiss = { editWeek = null }, onRemove = week?.let { { editWeek = null; vm.edit(planId, PlanEdits.removeWeek(state, it.key)) } }) { updated ->
            editWeek = null
            vm.edit(planId, PlanEdits.putWeek(state, if (week == null) updated.copy(key = newKey(info, "w-" + updated.startDate)) else updated))
        }
    }
}

@Composable
private fun PhaseDialog(phase: Phase?, benchmarks: List<Benchmark>, onDismiss: () -> Unit, onRemove: (() -> Unit)?, onSave: (Phase) -> Unit) {
    var name by rememberSaveable { mutableStateOf(phase?.name.orEmpty()) }
    var objective by rememberSaveable { mutableStateOf(phase?.objective.orEmpty()) }
    var min by rememberSaveable { mutableStateOf(phase?.minWeeks?.toString().orEmpty()) }
    var max by rememberSaveable { mutableStateOf(phase?.maxWeeks?.toString().orEmpty()) }
    var entry by rememberSaveable { mutableStateOf(phase?.entryCriteria.orEmpty().filter { it.rule == null }.map { (if (it.done) "x " else "") + it.text }.joinToString("\n")) }
    var exit by rememberSaveable { mutableStateOf(phase?.exitCriteria.orEmpty().filter { it.rule == null }.map { (if (it.done) "x " else "") + it.text }.joinToString("\n")) }
    var entryRules by rememberSaveable { mutableStateOf(ruleList(phase?.entryCriteria.orEmpty())) }
    var addingEntry by rememberSaveable { mutableStateOf(false) }
    var addingExit by rememberSaveable { mutableStateOf(false) }
    var exitRules by rememberSaveable { mutableStateOf(ruleList(phase?.exitCriteria.orEmpty())) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (phase == null) R.string.plan_phase_add else R.string.plan_phase_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PlanTextField(stringResource(R.string.plan_name), name, { name = it.take(200) })
                PlanTextField(stringResource(R.string.plan_phase_objective), objective, { objective = it.take(4000) }, singleLine = false)
                PlanTextField(stringResource(R.string.plan_phase_min), min, { min = it }, number = true)
                PlanTextField(stringResource(R.string.plan_phase_max), max, { max = it }, number = true)
                Muted(stringResource(R.string.plan_criteria_hint))
                PlanTextField(stringResource(R.string.plan_entry_criteria), entry, { entry = it }, singleLine = false)
                RuleEditor(phase?.entryCriteria.orEmpty(), entryRules, addingEntry, { addingEntry = it }, benchmarks) { entryRules = it }
                PlanTextField(stringResource(R.string.plan_exit_criteria), exit, { exit = it }, singleLine = false)
                RuleEditor(phase?.exitCriteria.orEmpty(), exitRules, addingExit, { addingExit = it }, benchmarks) { exitRules = it }
                onRemove?.let { TextButton(onClick = it) { Text(stringResource(R.string.plan_remove)) } }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !addingEntry && !addingExit, onClick = {
                onSave(
                    Phase(
                        key = phase?.key ?: "", name = name.trim(), objective = objective.trim().ifEmpty { null },
                        minWeeks = min.trim().toIntOrNull(), maxWeeks = max.trim().toIntOrNull(),
                        entryCriteria = criteria(entry, phase?.entryCriteria.orEmpty(), "entry", Json.decodeFromString(entryRules)),
                        exitCriteria = criteria(exit, phase?.exitCriteria.orEmpty(), "exit", Json.decodeFromString(exitRules)),
                    ),
                )
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun WeekDialog(week: Week?, phases: List<Phase>, onDismiss: () -> Unit, onRemove: (() -> Unit)?, onSave: (Week) -> Unit) {
    var start by rememberSaveable { mutableStateOf(week?.startDate.orEmpty()) }
    var type by rememberSaveable { mutableStateOf(week?.type ?: WeekType.LOAD) }
    var phase by rememberSaveable { mutableStateOf(week?.phase.orEmpty()) }
    var targets by rememberSaveable { mutableStateOf(week?.targets.orEmpty().entries.joinToString("\n") { "${it.key}=${malteish.athlete.plan.TableCsv.number(it.value)}" }) }
    var notes by rememberSaveable { mutableStateOf(week?.notes.orEmpty()) }
    val parsedTargets = targets.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
        val k = line.substringBefore('=').trim()
        val v = decimal(line.substringAfter('=', ""))
        if (k.isEmpty() || v == null) null else k to v
    }
    val validStart = runCatching { LocalDate.parse(start.trim()) }.isSuccess
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (week == null) R.string.plan_week_add else R.string.plan_week_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DateField(stringResource(R.string.plan_week_start), start, { start = it })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WeekType.entries.forEach { t -> ChoiceChip(selected = type == t, onClick = { type = t }, label = { Text(weekTypeText(t.name)) }) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(selected = phase.isEmpty(), onClick = { phase = "" }, label = { Text(stringResource(R.string.plan_no_phase)) })
                    phases.forEach { p -> ChoiceChip(selected = phase == p.key, onClick = { phase = p.key }, label = { Text(p.name) }) }
                }
                PlanTextField(stringResource(R.string.plan_week_targets), targets, { targets = it }, singleLine = false, isError = parsedTargets.any { it == null })
                Muted(stringResource(R.string.plan_week_targets_hint))
                PlanTextField(stringResource(R.string.plan_notes), notes, { notes = it.take(4000) }, singleLine = false)
                onRemove?.let { TextButton(onClick = it) { Text(stringResource(R.string.plan_remove)) } }
            }
        },
        confirmButton = {
            TextButton(enabled = validStart && parsedTargets.none { it == null }, onClick = {
                onSave(Week(week?.key ?: "", start.trim(), type, phase.ifEmpty { null }, parsedTargets.filterNotNull().toMap(), notes.trim().ifEmpty { null }))
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
