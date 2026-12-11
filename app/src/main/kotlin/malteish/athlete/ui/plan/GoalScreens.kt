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
import androidx.compose.material3.FilterChip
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
import java.time.temporal.ChronoUnit
import malteish.athlete.R
import malteish.athlete.plan.DataTable
import malteish.athlete.plan.Direction
import malteish.athlete.plan.Goal
import malteish.athlete.plan.GoalFallbacks
import malteish.athlete.plan.GoalProgress
import malteish.athlete.plan.GoalType
import malteish.athlete.plan.Milestone
import malteish.athlete.plan.TableColumn
import malteish.athlete.plan.TableCsv
import malteish.athlete.plan.WeekState
import malteish.athlete.ui.Format
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard

@Composable
fun GoalsCard(vm: PlanViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    SectionCard(stringResource(R.string.goals_title)) {
        val goals = data?.goals.orEmpty()
        if (goals.isEmpty()) Muted(stringResource(R.string.goals_none))
        goals.sortedBy { it.closed }.forEach { g ->
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.push(Route.GoalDetail(g.key)) }.padding(vertical = 6.dp)) {
                Text(g.title + if (g.closed) " · " + stringResource(R.string.goal_closed) else "", style = MaterialTheme.typography.titleSmall)
                GoalSummary(g, vm)
            }
        }
        OutlinedButton(onClick = { navigator.push(Route.GoalEdit("")) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.goal_add)) }
    }
}

/** One neutral line on where a goal stands. */
@Composable
fun GoalSummary(g: Goal, vm: PlanViewModel) {
    val data by vm.data.collectAsStateWithLifecycle()
    val activities by vm.activities.collectAsStateWithLifecycle()
    val today = vm.today()
    val text = when (g.type) {
        GoalType.PROCESS -> {
            val p = GoalProgress.process(g, activities.orEmpty().map { it.localDate }, today)
            stringResource(R.string.goal_process_line, p.reached, p.weeks.size, p.weeks.size - p.withEntries, TableCsv.number(g.targetValue).orEmpty())
        }
        GoalType.PERFORMANCE -> {
            val best = GoalProgress.best(g, data?.goalEntries?.get(g.key).orEmpty())
            if (best == null) stringResource(R.string.goal_no_entries)
            else stringResource(R.string.goal_best_line, TableCsv.number(best.value).orEmpty(), g.unit, dateText(best.date), TableCsv.number(g.targetValue) ?: "–")
        }
        GoalType.EVENT -> g.eventDate?.let { date ->
            val days = ChronoUnit.DAYS.between(today, date)
            if (days >= 0) stringResource(R.string.goal_event_in, dateText(date), days) else stringResource(R.string.goal_event_past, dateText(date))
        } ?: stringResource(R.string.goal_event_no_date)
    }
    Muted(text)
    g.milestones.firstOrNull { !it.done && !it.date.isBefore(today) }?.let { Muted(stringResource(R.string.goal_next_milestone, it.title, dateText(it.date))) }
}

@Composable
fun goalTypeText(t: GoalType): String = stringResource(
    when (t) {
        GoalType.PROCESS -> R.string.goal_type_process
        GoalType.PERFORMANCE -> R.string.goal_type_performance
        GoalType.EVENT -> R.string.goal_type_event
    },
)

/** A goal with its progress over time, milestones and entries (spec 3.6, 3.8 "Zielfortschritt"). */
@Composable
fun GoalDetailScreen(key: String, vm: PlanViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val activities by vm.activities.collectAsStateWithLifecycle()
    val d = data ?: return
    val g = d.goals.firstOrNull { it.key == key } ?: run {
        Muted(stringResource(R.string.goal_gone), Modifier.padding(16.dp))
        return
    }
    val today = vm.today()
    var addingMilestone by rememberSaveable { mutableStateOf(false) }
    var entryDate by rememberSaveable { mutableStateOf(today.toString()) }
    var entryValue by rememberSaveable { mutableStateOf("") }
    var entryNote by rememberSaveable { mutableStateOf("") }
    val entries = d.goalEntries[key].orEmpty()

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(g.title) {
            Muted(goalTypeText(g.type) + " · " + g.metric + " · " + g.unit)
            Muted(
                stringResource(
                    R.string.goal_declared,
                    stringResource(if (g.direction == Direction.AT_LEAST) R.string.goal_at_least else R.string.goal_at_most),
                    TableCsv.number(g.targetValue) ?: "–",
                    g.windowStart?.let(::dateText) ?: "–", g.windowEnd?.let(::dateText) ?: "–",
                ),
            )
            g.eventDetails?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            g.notes?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            GoalSummary(g, vm)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { navigator.push(Route.GoalEdit(key)) }) { Text(stringResource(R.string.plan_edit)) }
            }
        }
        FallbackCard(g, d.goals, vm, navigator)
        SectionCard(stringResource(R.string.goal_milestones)) {
            if (g.milestones.isEmpty()) Muted(stringResource(R.string.goal_milestones_none))
            g.milestones.forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = m.done, onCheckedChange = { vm.saveMilestone(key, m.copy(done = it)) })
                    Column(Modifier.weight(1f)) {
                        Text(m.title)
                        Muted(dateText(m.date) + (m.targetValue?.let { " · " + TableCsv.number(it) + " " + g.unit } ?: "") +
                            " · " + stringResource(if (m.done) R.string.goal_milestone_done else R.string.goal_milestone_open))
                    }
                    TextButton(onClick = { vm.deleteMilestone(m.id) }) { Text(stringResource(R.string.plan_remove)) }
                }
            }
            OutlinedButton(onClick = { addingMilestone = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.goal_milestone_add)) }
        }
        when (g.type) {
            GoalType.PROCESS -> {
                val p = GoalProgress.process(g, activities.orEmpty().map { it.localDate }, today)
                if (g.minCoverage != null && p.coverage < g.minCoverage!!) Muted(stringResource(R.string.goal_coverage_low, Math.round(p.coverage * 100).toInt(), Math.round(g.minCoverage!! * 100).toInt()))
                g.requiredWeeks?.let { Muted(stringResource(R.string.goal_required_weeks, p.reached, it)) }
                val table = DataTable(
                    "goal-${g.key}",
                    listOf(TableColumn("week_start"), TableColumn("sessions", "count"), TableColumn("target", "count"), TableColumn("state")),
                    p.weeks.map { w ->
                        listOf(w.weekStart.toString(), if (w.state == WeekState.NO_ENTRIES) null else w.sessions.toString(), TableCsv.number(g.targetValue), w.state.name.lowercase())
                    },
                    timeBase = "week starting Monday, by local training date", filter = "endurance sessions and strength workouts in the goal's window up to today",
                    gaps = "a week without any logged session has an empty count and state no_entries; it is not counted as zero",
                )
                TableCard(stringResource(R.string.goal_weeks), table, "goal-${g.key}.csv", vm)
            }
            GoalType.PERFORMANCE, GoalType.EVENT -> {
                SectionCard(stringResource(R.string.goal_entry_add)) {
                    DateField(stringResource(R.string.goal_entry_date), entryDate, { entryDate = it })
                    PlanTextField(stringResource(R.string.goal_entry_value, g.unit), entryValue, { entryValue = it }, number = true)
                    PlanTextField(stringResource(R.string.plan_notes), entryNote, { entryNote = it.take(4000) })
                    val date = runCatching { LocalDate.parse(entryDate.trim()) }.getOrNull()
                    val value = decimal(entryValue)
                    Button(enabled = date != null && value != null, onClick = {
                        vm.addEntry(key, date!!, value!!, entryNote)
                        entryValue = ""
                        entryNote = ""
                    }) { Text(stringResource(R.string.action_save)) }
                }
                val table = DataTable(
                    "goal-${g.key}",
                    listOf(TableColumn("date"), TableColumn(g.metric.ifBlank { "value" }, g.unit), TableColumn("note")),
                    entries.map { listOf(it.date.toString(), TableCsv.number(it.value, 3), it.note) },
                    timeBase = "date as entered (local date)", filter = "every entry of this goal",
                    gaps = "days without an entry have no row; they are not zero",
                )
                TableCard(stringResource(R.string.goal_entries), table, "goal-${g.key}.csv", vm)
                entries.lastOrNull()?.let { last ->
                    TextButton(onClick = { vm.deleteEntry(last.id) }) { Text(stringResource(R.string.goal_entry_remove_last)) }
                }
            }
        }
    }
    if (addingMilestone) MilestoneDialog(onDismiss = { addingMilestone = false }) { title, date, target ->
        addingMilestone = false
        vm.saveMilestone(key, Milestone(vm.newId(), title, date, target))
    }
}

@Composable
private fun MilestoneDialog(onDismiss: () -> Unit, onSave: (String, LocalDate, Double?) -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    var target by rememberSaveable { mutableStateOf("") }
    val d = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.goal_milestone_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PlanTextField(stringResource(R.string.goal_milestone_title), title, { title = it.take(200) })
                DateField(stringResource(R.string.goal_milestone_date), date, { date = it })
                PlanTextField(stringResource(R.string.goal_milestone_target), target, { target = it }, number = true)
            }
        },
        confirmButton = { TextButton(enabled = title.isNotBlank() && d != null, onClick = { onSave(title.trim(), d!!, decimal(target)) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Declares or changes a goal (spec 3.6): measure, unit, direction, target, window; for n-of-m goals the extra rules. */
@Composable
fun GoalEditScreen(key: String, vm: PlanViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val d = data ?: return
    val existing = d.goals.firstOrNull { it.key == key }
    var title by rememberSaveable { mutableStateOf(existing?.title.orEmpty()) }
    var type by rememberSaveable { mutableStateOf(existing?.type ?: GoalType.PROCESS) }
    var metric by rememberSaveable { mutableStateOf(existing?.metric.orEmpty()) }
    var unit by rememberSaveable { mutableStateOf(existing?.unit.orEmpty()) }
    var direction by rememberSaveable { mutableStateOf(existing?.direction ?: Direction.AT_LEAST) }
    var target by rememberSaveable { mutableStateOf(existing?.targetValue?.let { TableCsv.number(it, 3) }.orEmpty()) }
    var start by rememberSaveable { mutableStateOf(existing?.windowStart?.toString().orEmpty()) }
    var end by rememberSaveable { mutableStateOf(existing?.windowEnd?.toString().orEmpty()) }
    var weeks by rememberSaveable { mutableStateOf(existing?.requiredWeeks?.toString().orEmpty()) }
    var coverage by rememberSaveable { mutableStateOf(existing?.minCoverage?.let { TableCsv.number(it * 100, 0) }.orEmpty()) }
    var eventDate by rememberSaveable { mutableStateOf(existing?.eventDate?.toString().orEmpty()) }
    var details by rememberSaveable { mutableStateOf(existing?.eventDetails.orEmpty()) }
    var notes by rememberSaveable { mutableStateOf(existing?.notes.orEmpty()) }
    var closed by rememberSaveable { mutableStateOf(existing?.closed ?: false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    fun date(t: String) = t.trim().takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val datesOk = listOf(start, end, eventDate).all { it.isBlank() || date(it) != null }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(if (existing == null) R.string.goal_add else R.string.goal_edit)) {
            PlanTextField(stringResource(R.string.goal_title), title, { title = it.take(200) }, isError = title.isBlank())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GoalType.entries.forEach { t -> FilterChip(selected = type == t, onClick = { type = t }, label = { Text(goalTypeText(t)) }) }
            }
            Muted(stringResource(R.string.goal_type_hint))
            PlanTextField(stringResource(R.string.goal_metric), metric, { metric = it.take(200) })
            PlanTextField(stringResource(R.string.goal_unit), unit, { unit = it.take(40) })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = direction == Direction.AT_LEAST, onClick = { direction = Direction.AT_LEAST }, label = { Text(stringResource(R.string.goal_at_least)) })
                FilterChip(selected = direction == Direction.AT_MOST, onClick = { direction = Direction.AT_MOST }, label = { Text(stringResource(R.string.goal_at_most)) })
            }
            PlanTextField(stringResource(R.string.goal_target), target, { target = it }, number = true)
            DateField(stringResource(R.string.goal_window_start), start, { start = it }, optional = true)
            DateField(stringResource(R.string.goal_window_end), end, { end = it }, optional = true)
            if (type == GoalType.PROCESS) {
                Muted(stringResource(R.string.goal_process_hint))
                PlanTextField(stringResource(R.string.goal_required_weeks_label), weeks, { weeks = it }, number = true)
                PlanTextField(stringResource(R.string.goal_min_coverage), coverage, { coverage = it }, number = true)
            }
            if (type == GoalType.EVENT) {
                DateField(stringResource(R.string.goal_event_date), eventDate, { eventDate = it }, optional = true)
                PlanTextField(stringResource(R.string.goal_event_details), details, { details = it.take(4000) }, singleLine = false)
            }
            PlanTextField(stringResource(R.string.plan_notes), notes, { notes = it.take(4000) }, singleLine = false)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = closed, onCheckedChange = { closed = it })
                Text(stringResource(R.string.goal_closed_label))
            }
        }
        Button(enabled = title.isNotBlank() && datesOk, onClick = {
            val goal = Goal(
                key = existing?.key ?: "", title = title.trim(), type = type, metric = metric.trim(), unit = unit.trim(), direction = direction,
                targetValue = decimal(target), windowStart = date(start), windowEnd = date(end),
                requiredWeeks = weeks.trim().toIntOrNull(), minCoverage = decimal(coverage)?.let { (it / 100).coerceIn(0.0, 1.0) },
                eventDate = date(eventDate), eventDetails = details.trim().ifEmpty { null }, notes = notes.trim().ifEmpty { null }, closed = closed,
                fallbackKey = existing?.fallbackKey, fallbackActivatedUtcMs = existing?.fallbackActivatedUtcMs,
            )
            vm.saveGoal(goal, existing == null) { k -> if (existing == null) navigator.replaceTop(Route.GoalDetail(k)) else navigator.back() }
        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_save)) }
        if (existing != null) OutlinedButton(onClick = { deleting = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.goal_delete)) }
    }
    if (deleting && existing != null) {
        val used = d.plans.any { p -> existing.ref in p.plan.goals || p.sessions.any { existing.ref in it.goals } }
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.goal_delete)) },
            text = { Text(stringResource(if (used) R.string.goal_delete_used else R.string.goal_delete_text)) },
            confirmButton = {
                TextButton(enabled = !used, onClick = { deleting = false; vm.deleteGoal(existing.key) { navigator.selectTab(malteish.athlete.ui.Tab.PLAN) } }) {
                    Text(stringResource(R.string.goal_delete))
                }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** The ability tags: suggested ones and the user's own (spec 3.4). */
@Composable
fun AbilitiesScreen(vm: PlanViewModel) {
    val data by vm.data.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(R.string.abilities_title)) {
            Muted(stringResource(R.string.abilities_hint))
            data?.catalog?.abilities?.forEach { a -> Text("${a.name} · ${a.ref}", style = MaterialTheme.typography.bodyMedium) }
        }
        SectionCard(stringResource(R.string.abilities_add)) {
            PlanTextField(stringResource(R.string.plan_name), name, { name = it.take(100) })
            Button(enabled = name.isNotBlank(), onClick = {
                vm.addAbility(name)
                name = ""
            }) { Text(stringResource(R.string.action_save)) }
        }
    }
}

/**
 * Fallback goal (spec 3.6, "Ausweichziel"): a reference to another goal, never in a cycle, active only after the
 * user activates it.
 */
@Composable
private fun FallbackCard(g: Goal, goals: List<Goal>, vm: PlanViewModel, navigator: Navigator) {
    var choosing by rememberSaveable(g.key) { mutableStateOf(false) }
    var refused by rememberSaveable(g.key) { mutableStateOf(false) }
    val refs = goals.associate { it.key to it.fallbackKey }
    val fallback = goals.firstOrNull { it.key == g.fallbackKey }
    SectionCard(stringResource(R.string.goal_fallback)) {
        Muted(stringResource(R.string.goal_fallback_hint))
        GoalFallbacks.fallbackFor(goals, g.key).forEach { owner ->
            Muted(stringResource(if (owner.fallbackActivatedUtcMs != null) R.string.goal_fallback_for_active else R.string.goal_fallback_for, owner.title))
        }
        if (fallback == null) {
            Muted(stringResource(R.string.goal_fallback_none))
        } else {
            Text(
                stringResource(R.string.goal_fallback_is, fallback.title),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.clickable(role = Role.Button) { navigator.push(Route.GoalDetail(fallback.key)) },
            )
            val chain = GoalFallbacks.chain(refs, g.key).drop(1).mapNotNull { k -> goals.firstOrNull { it.key == k }?.title }
            if (chain.isNotEmpty()) Muted(stringResource(R.string.goal_fallback_chain, chain.joinToString(" → ")))
            val activated = g.fallbackActivatedUtcMs
            if (activated != null) {
                Text(stringResource(R.string.goal_fallback_active_since, Format.dateTime(activated)))
                OutlinedButton(onClick = { vm.activateFallback(g.key, false) }) { Text(stringResource(R.string.goal_fallback_deactivate)) }
            } else {
                Muted(stringResource(R.string.goal_fallback_inactive))
                Button(onClick = { vm.activateFallback(g.key, true) }) { Text(stringResource(R.string.goal_fallback_activate)) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { choosing = !choosing }) { Text(stringResource(R.string.goal_fallback_choose)) }
            if (fallback != null) TextButton(onClick = { vm.setFallback(g.key, null) {} }) { Text(stringResource(R.string.plan_remove)) }
        }
        if (choosing) {
            val candidates = goals.filter { it.key != g.key && !GoalFallbacks.wouldCycle(refs, g.key, it.key) }
            if (candidates.isEmpty()) Muted(stringResource(R.string.goal_fallback_no_candidates))
            candidates.forEach { c ->
                TextButton(onClick = {
                    choosing = false
                    refused = false
                    vm.setFallback(g.key, c.key) { refused = true }
                }) { Text(c.title) }
            }
        }
        if (refused) Text(stringResource(R.string.goal_fallback_cycle), color = MaterialTheme.colorScheme.error)
    }
}
