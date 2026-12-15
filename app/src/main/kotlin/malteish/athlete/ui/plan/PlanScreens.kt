package malteish.athlete.ui.plan

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import java.time.ZoneId
import malteish.athlete.R
import malteish.athlete.plan.BalanceStatus
import malteish.athlete.plan.PlanData
import malteish.athlete.plan.PlanEdits
import malteish.athlete.plan.PlanInfo
import malteish.athlete.plan.PlanWeek
import malteish.athlete.plan.Priority
import malteish.athlete.plan.RevisionSource
import malteish.athlete.plan.Session
import malteish.athlete.plan.SessionKind
import malteish.athlete.plan.Week
import malteish.athlete.ui.Destinations
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Muted
import malteish.athlete.ui.NavigationRow
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.rememberKeepAboveKeyboard

/**
 * [compute] worked out on a background thread whenever one of [keys] changes; null until the first result is there.
 * For quota and week balances, which are too heavy to work out while drawing.
 */
@Composable
fun <T> rememberOffMain(vararg keys: Any?, compute: () -> T): T? =
    androidx.compose.runtime.produceState<T?>(null, *keys) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { compute() }
    }.value

/** The Plan area (spec 6): plans, import, goals and the views that compare plan and log. */
@Composable
fun PlanHomeScreen(vm: PlanViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    var creating by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val d = data
        if (d == null) Muted(stringResource(R.string.plan_loading))
        if (d?.plans?.isEmpty() == true) {
            Button(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)) { Text(stringResource(R.string.plan_create)) }
            NavigationRow(stringResource(R.string.plan_import), icon = R.drawable.ic_note) { navigator.push(Route.PlanImport) }
        }
        if (d != null) PlanOverview(vm, d, navigator)
        NavigationRow(stringResource(R.string.plan_calendar), icon = R.drawable.ic_plan) { navigator.push(Route.PlanCalendar) }
        Disclosure(stringResource(R.string.ux_goals_phases), icon = R.drawable.ic_flag) {
            GoalsCard(vm, navigator)
            if (d != null) {
                d.plans.forEach { plan ->
                    NavigationRow(plan.plan.name) { navigator.push(Route.PlanStructure(plan.planId)) }
                }
            }
            Destinations(navigator, R.string.abilities_title to Route.Abilities)
        }
        if (!d?.plans.isNullOrEmpty()) {
            Disclosure(stringResource(R.string.plan_edit), icon = R.drawable.ic_sliders) {
                d.plans.forEach { p ->
                    NavigationRow(p.plan.name, icon = R.drawable.ic_plan) { navigator.push(Route.PlanDetail(p.planId)) }
                }
                OutlinedButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plan_create)) }
                OutlinedButton(onClick = { navigator.push(Route.PlanImport) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plan_import)) }
            }
        }
        Disclosure(stringResource(R.string.plan_views), icon = R.drawable.ic_trend) {
            Destinations(navigator, R.string.plan_vs_actual to Route.PlanVsActual, R.string.eval_title to Route.EvaluationExport)
        }
    }
    if (creating) {
        NameDialog(stringResource(R.string.plan_create), "", onDismiss = { creating = false }) { name ->
            creating = false
            vm.create(name, ZoneId.systemDefault().id) { id -> if (id != null) navigator.push(Route.PlanDetail(id)) }
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                name, { name = it.take(200) }, label = { Text(stringResource(R.string.plan_name)) }, singleLine = true,
                modifier = rememberKeepAboveKeyboard(),
            )
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim()) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * The week of [date] in the plan (core:plan Weeks.kt, the same for every screen and the export), with the plan week
 * that starts it, if any.
 */
fun weekOf(d: PlanData, info: PlanInfo, date: LocalDate): Pair<PlanWeek, Week?> {
    val span = d.weekOf(info.planId, date)
    return span to info.plan.weeks.lastOrNull { it.startDate == span.start.toString() }
}

/** "Week of 1 Feb", or "Week 10 Feb – 14 Feb" for a week shorter than seven days. */
@Composable
fun weekTitle(week: PlanWeek): String =
    if (week.end == week.start.plusDays(6)) stringResource(R.string.plan_week_of, dateText(week.start))
    else stringResource(R.string.plan_week_range, dateText(week.start), dateText(week.end))

/** One plan: its weeks with planned sessions and their state, and everything that changes the plan. */
@Composable
fun PlanDetailScreen(planId: String, vm: PlanViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val paused by vm.pausedDays.collectAsStateWithLifecycle()
    val d = data ?: return
    val info = d.plan(planId) ?: run {
        Muted(stringResource(R.string.plan_gone), Modifier.padding(16.dp))
        return
    }
    var weekText by rememberSaveable(planId) { mutableStateOf<String?>(null) }
    val firstDate = info.sessions.firstOrNull()?.localDate?.let(LocalDate::parse)
    val today = vm.today()
    val anchor = weekText?.let(LocalDate::parse) ?: if (firstDate != null && firstDate.isAfter(today)) firstDate else today
    val (span, week) = weekOf(d, info, anchor)
    val weekStart = span.start
    var copying by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.export(planId, uri) {}
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(info.plan.name) {
            Muted(stringResource(R.string.plan_header, info.plan.timeZone, info.head.id))
            info.plan.notes?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (info.plan.goals.isNotEmpty()) Muted(stringResource(R.string.plan_serves, info.plan.goals.joinToString { d.goalTitle(it) }))
        }
        // Worked out on a background thread, not while drawing; a stored week is read from its record.
        val balance = rememberOffMain(d, planId, span, paused) { d.tracker.weeklyBalance(planId, span, paused, d.quotas) }
        SectionCard(weekTitle(span)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                // The day before and after this week: weeks can be shorter than seven days next to a plan week.
                TextButton(onClick = { weekText = span.start.minusDays(1).toString() }) { Text(stringResource(R.string.plan_week_prev)) }
                TextButton(onClick = { weekText = span.end.plusDays(1).toString() }) { Text(stringResource(R.string.plan_week_next)) }
            }
            week?.let { w ->
                Muted(stringResource(R.string.plan_week_type, weekTypeText(w.type.name), w.phase?.let { p -> info.plan.phases.firstOrNull { it.key == p }?.name } ?: "–"))
                if (w.targets.isNotEmpty()) Muted(w.targets.entries.joinToString { "${it.key}: ${malteish.athlete.plan.TableCsv.number(it.value)}" })
            }
            if (d.unreadable(planId, span)) Muted(stringResource(R.string.plan_week_unreadable))
            if (balance == null) Muted(stringResource(R.string.plan_loading))
            else Text(balanceText(balance), style = MaterialTheme.typography.titleSmall)
            if (balance?.isEmpty == true) Muted(stringResource(R.string.plan_week_empty))
            balance?.entries.orEmpty().forEach { e ->
                val current = e.current
                SessionRow(
                    title = (current ?: e.target).title,
                    date = if (e.status == BalanceStatus.COMPLETED) e.localDate else (current?.localDate ?: e.localDate),
                    status = statusText(e.status),
                    detail = when {
                        e.status == BalanceStatus.COMPLETED && current == null -> stringResource(R.string.plan_done_archived)
                        e.currentTargetDiffers -> stringResource(R.string.plan_done_changed)
                        else -> null
                    },
                    priority = (current ?: e.target).priority,
                ) { navigator.push(Route.PlannedSession(planId, e.sessionKey)) }
            }
            OutlinedButton(onClick = { navigator.push(Route.PlanSessionEdit(planId, "", weekStart.toString())) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.plan_add_session))
            }
        }
        SectionCard(stringResource(R.string.quota_section)) {
            // Quotas of the week shown above: what they asked for then, and what counted (Quotas.kt).
            val thisWeek = today in span
            balance?.quotas.orEmpty().forEach { q -> QuotaRow(planId, q, d, vm, navigator, week = span, showStart = thisWeek) }
            if (info.quotas.isEmpty()) Muted(stringResource(R.string.quota_explain))
            OutlinedButton(onClick = { navigator.push(Route.PlanQuotaEdit(planId, "")) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.quota_add))
            }
        }
        Disclosure(stringResource(R.string.plan_all_sessions)) {
            info.sessions.groupBy { weekOf(d, info, LocalDate.parse(it.localDate)).first }.forEach { (w, list) ->
                TextButton(onClick = { weekText = w.start.toString() }) { Text(weekTitle(w) + " · " + list.size) }
            }
        }
        Disclosure(stringResource(R.string.plan_change)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { navigator.push(Route.PlanStructure(planId)) }) { Text(stringResource(R.string.plan_structure)) }
                OutlinedButton(onClick = { navigator.push(Route.PlanHistory(planId)) }) { Text(stringResource(R.string.plan_history)) }
                OutlinedButton(onClick = { exporter.launch("$planId.plan.json") }) { Text(stringResource(R.string.plan_export)) }
                OutlinedButton(onClick = { navigator.push(Route.PlanImport) }) { Text(stringResource(R.string.plan_import)) }
                OutlinedButton(onClick = { copying = true }) { Text(stringResource(R.string.plan_copy)) }
                OutlinedButton(onClick = { deleting = true }) { Text(stringResource(R.string.plan_delete)) }
            }
            Muted(stringResource(R.string.plan_export_hint))
        }
    }
    if (copying) {
        NameDialog(stringResource(R.string.plan_copy), stringResource(R.string.plan_copy_name, info.plan.name), onDismiss = { copying = false }) { name ->
            copying = false
            vm.copy(planId, name) { id -> if (id != null) navigator.replaceTop(Route.PlanDetail(id)) }
        }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.plan_delete)) },
            text = { Text(stringResource(R.string.plan_delete_text, info.plan.name)) },
            confirmButton = { TextButton(onClick = { deleting = false; vm.delete(planId) { navigator.back() } }) { Text(stringResource(R.string.plan_delete_confirm)) } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
fun weekTypeText(name: String): String = stringResource(
    when (name) {
        "RECOVERY" -> R.string.week_recovery
        "TAPER" -> R.string.week_taper
        "RACE" -> R.string.week_race
        else -> R.string.week_load
    },
)

@Composable
fun kindText(kind: SessionKind): String = stringResource(
    when (kind) {
        SessionKind.ENDURANCE -> R.string.kind_endurance
        SessionKind.STRENGTH -> R.string.kind_strength
        SessionKind.EVENT -> R.string.kind_event
        SessionKind.OTHER -> R.string.kind_other
    },
)

@Composable
fun priorityText(priority: Priority?): String? = priority?.let {
    stringResource(
        when (it) {
            Priority.KEY -> R.string.priority_key
            Priority.NORMAL -> R.string.priority_normal
            Priority.OPTIONAL -> R.string.priority_optional
        },
    )
}

/** One planned session in a list; the state is written out, not only coloured (spec 6). */
@Composable
fun SessionRow(title: String, date: String, status: String, detail: String?, priority: Priority?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(status, style = MaterialTheme.typography.labelLarge)
        }
        Muted(listOfNotNull(dateText(date), priorityText(priority)).joinToString(" · "))
        detail?.let { Muted(it) }
    }
    HorizontalDivider()
}

/** Revisions with time and origin (spec 3.4: "Änderungsprotokoll"); the newest can be taken back. */
@Composable
fun PlanHistoryScreen(planId: String, vm: PlanViewModel) {
    val data by vm.data.collectAsStateWithLifecycle()
    val info = data?.plan(planId) ?: return
    var confirm by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(R.string.plan_history)) {
            Muted(stringResource(R.string.plan_history_hint))
            info.revisions.reversed().forEach { r ->
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text("${r.id} · ${sourceText(r.source)}", style = MaterialTheme.typography.titleSmall)
                    Muted(malteish.athlete.ui.Format.dateTime(r.createdAtUtcMs))
                }
            }
            if (info.revisions.size > 1) {
                OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plan_undo_last)) }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.plan_undo_last)) },
            text = { Text(stringResource(R.string.plan_undo_text, info.head.id, sourceText(info.head.source))) },
            confirmButton = { TextButton(onClick = { confirm = false; vm.revert(planId) }) { Text(stringResource(R.string.plan_undo_confirm)) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
fun sourceText(source: RevisionSource): String = stringResource(
    when (source) {
        RevisionSource.LOCAL -> R.string.source_local
        RevisionSource.IMPORT -> R.string.source_import
        RevisionSource.REVERT -> R.string.source_revert
    },
)

/** Planned sessions near [date] from every plan, open ones first, for linking a workout afterwards. */
fun candidates(d: PlanData, date: LocalDate, days: Long = 7): List<Pair<PlanInfo, Session>> =
    d.plans.flatMap { p -> p.sessions.map { p to it } }
        .filter { (_, s) -> LocalDate.parse(s.localDate).let { !it.isBefore(date.minusDays(days)) && !it.isAfter(date.plusDays(days)) } }
        .sortedBy { (_, s) -> Math.abs(LocalDate.parse(s.localDate).toEpochDay() - date.toEpochDay()) }

/**
 * What deleting a workout takes away from the plans, for the delete confirmation: its link to a dated session or the
 * weekly quota it counts for (started, assigned or automatic), or that it counts for nothing.
 */
@Composable
fun deletedAssignmentText(kind: String, activityId: String, vm: PlanViewModel): String {
    val data by vm.data.collectAsStateWithLifecycle()
    val d = data ?: return ""
    d.link(kind, activityId)?.let { return stringResource(R.string.delete_assignment_session, it.target.session.title, dateText(it.target.localDate)) }
    d.quotaCount(kind, activityId)?.let { return stringResource(R.string.delete_assignment_quota, it.quota.title) }
    // A workout still running or interrupted that was started from a quota: it does not count yet, but its link goes.
    d.quotaLink(kind, activityId)?.let { return stringResource(R.string.delete_assignment_quota_running, it.target.quota.title) }
    return stringResource(R.string.delete_assignment_none)
}

/**
 * Shows and changes what a workout counts for (spec 3.4: "Nachträglich zuordnen"): a planned session or a weekly quota,
 * or a quota it matches automatically. A workout counts for at most one of them; every change can be taken back.
 */
@Composable
fun PlanLinkCard(activityId: String, kind: String, localDate: LocalDate, vm: PlanViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val paused by vm.pausedDays.collectAsStateWithLifecycle()
    val d = data ?: return
    val link = d.link(kind, activityId)
    val quotaLink = d.quotaLink(kind, activityId)
    val automatic = if (link == null && quotaLink == null) d.quotaCount(kind, activityId) else null
    var choosing by rememberSaveable { mutableStateOf(false) }
    var confirmKey by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmQuota by rememberSaveable { mutableStateOf<String?>(null) }
    // The quota pages open on this workout's week, also when it is over.
    val weekOfWorkout = { planId: String -> d.weekOf(planId, localDate).start.toString() }
    SectionCard(stringResource(R.string.plan_link_title)) {
        when {
            link != null -> {
                val t = link.target
                Text(t.session.title, style = MaterialTheme.typography.titleSmall)
                Muted(stringResource(R.string.plan_link_target, dateText(t.localDate), t.planRevision))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { navigator.push(Route.PlannedSession(t.planId, t.sessionKey)) }) { Text(stringResource(R.string.plan_link_open)) }
                    OutlinedButton(onClick = { vm.unlink(kind, activityId) }) { Text(stringResource(R.string.plan_link_remove)) }
                }
                Muted(stringResource(R.string.plan_link_undo_hint))
            }
            quotaLink != null -> {
                val t = quotaLink.target
                Text(t.quota.title, style = MaterialTheme.typography.titleSmall)
                Muted(stringResource(R.string.plan_link_quota, t.quota.title, countedByText(malteish.athlete.plan.CountedBy.byId(t.countedBy) ?: malteish.athlete.plan.CountedBy.ASSIGNED)))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { navigator.push(Route.PlanQuota(t.planId, t.quotaKey, weekOfWorkout(t.planId))) }) { Text(stringResource(R.string.plan_link_open_quota)) }
                    OutlinedButton(onClick = { vm.unlink(kind, activityId) }) { Text(stringResource(R.string.plan_link_remove)) }
                }
                Muted(stringResource(R.string.plan_link_undo_hint))
            }
            automatic != null -> {
                Text(automatic.quota.title, style = MaterialTheme.typography.titleSmall)
                Muted(stringResource(R.string.plan_link_auto, automatic.quota.title))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { navigator.push(Route.PlanQuota(automatic.planId, automatic.quotaKey, weekOfWorkout(automatic.planId))) }) {
                        Text(stringResource(R.string.plan_link_open_quota))
                    }
                    OutlinedButton(onClick = { vm.detachAutomatic(activityId, kind, localDate) }) { Text(stringResource(R.string.plan_link_auto_remove)) }
                    OutlinedButton(onClick = { choosing = true }) { Text(stringResource(R.string.plan_link_assign)) }
                }
            }
            else -> {
                // Quotas of several plans fit: it counts for none of them until the user chooses (core:plan Quotas.kt).
                val undecided = d.undecided(kind, activityId)
                if (undecided.isEmpty()) Muted(stringResource(R.string.plan_link_none))
                else {
                    Muted(stringResource(R.string.plan_link_undecided))
                    undecided.forEach { (p, q) -> Text("${q.quota.title} · ${p.plan.name}", style = MaterialTheme.typography.bodyMedium) }
                }
                OutlinedButton(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plan_link_assign)) }
            }
        }
    }
    // The quotas of this workout's own week that apply on its day, as that week asked for them (also when the quota was
    // changed or removed since); worked out on a background thread, not while drawing.
    val assignable = rememberOffMain(d, localDate, paused, choosing || confirmQuota != null) {
        if (choosing || confirmQuota != null) d.assignable(localDate, paused) else emptyList()
    }
    if (choosing) {
        val list = candidates(d, localDate)
        val quotas = assignable.orEmpty()
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(stringResource(R.string.plan_link_assign)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (list.isEmpty() && quotas.isEmpty()) Muted(stringResource(R.string.plan_link_no_candidates))
                    if (quotas.isNotEmpty()) Text(stringResource(R.string.plan_link_quotas), style = MaterialTheme.typography.labelLarge)
                    quotas.forEach { (p, q) ->
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clickable(role = Role.Button) { confirmQuota = "${p.planId}|${q.quotaKey}"; choosing = false }
                                .padding(vertical = 6.dp),
                        ) {
                            Text(stringResource(R.string.quota_progress_plain, q.quota.title, q.count, q.times))
                            Muted(p.plan.name + " · " + weekTitle(d.weekOf(p.planId, localDate)))
                        }
                    }
                    if (list.isNotEmpty() && quotas.isNotEmpty()) Text(stringResource(R.string.plan_link_sessions), style = MaterialTheme.typography.labelLarge)
                    list.forEach { (p, s) ->
                        // Held by a finished workout or by one still running: either way not free.
                        val status = d.sessionStatus(p.planId, s.key)
                        val taken = status != malteish.athlete.plan.SessionStatus.OPEN
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clickable(enabled = !taken, role = Role.Button) { confirmKey = "${p.planId}|${s.key}"; choosing = false }
                                .padding(vertical = 6.dp),
                        ) {
                            Text("${s.title} · ${dateText(s.localDate)}")
                            Muted(
                                p.plan.name + when (status) {
                                    malteish.athlete.plan.SessionStatus.OPEN -> ""
                                    malteish.athlete.plan.SessionStatus.RUNNING -> " · " + stringResource(R.string.plan_status_running)
                                    malteish.athlete.plan.SessionStatus.DONE -> " · " + stringResource(R.string.plan_status_done)
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    confirmKey?.let { pk ->
        val (planId, key) = pk.split('|', limit = 2).let { it[0] to it[1] }
        val session = d.plan(planId)?.sessions?.firstOrNull { it.key == key }
        AlertDialog(
            onDismissRequest = { confirmKey = null },
            title = { Text(stringResource(R.string.plan_link_confirm_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.plan_link_confirm_text))
                    session?.let {
                        Text(it.title, style = MaterialTheme.typography.titleSmall)
                        Text(dateText(it.localDate) + " · " + sessionContent(it, d))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { confirmKey = null; vm.link(activityId, kind, planId, key) }) { Text(stringResource(R.string.plan_link_assign)) } },
            dismissButton = { TextButton(onClick = { confirmKey = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    confirmQuota?.let { pk ->
        val (planId, key) = pk.split('|', limit = 2).let { it[0] to it[1] }
        // The quota as that week asks for it, with the template name the week has (a stored week: as stored).
        val balance = assignable.orEmpty().firstOrNull { (p, q) -> p.planId == planId && q.quotaKey == key }?.second
        val quota = balance?.quota
        AlertDialog(
            onDismissRequest = { confirmQuota = null },
            title = { Text(stringResource(R.string.plan_link_confirm_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.plan_link_quota_confirm))
                    quota?.let {
                        Text(it.title, style = MaterialTheme.typography.titleSmall)
                        Text(quotaContent(it, d, balance))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { confirmQuota = null; vm.linkQuota(activityId, kind, planId, key, localDate) }) { Text(stringResource(R.string.plan_link_assign)) }
            },
            dismissButton = { TextButton(onClick = { confirmQuota = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** A key for a new object, unique among all keys of the plan. */
fun newKey(info: PlanInfo, base: String): String = PlanEdits.uniqueKey(base, info.head.state.entities.keys.map { it.key }.toSet())
