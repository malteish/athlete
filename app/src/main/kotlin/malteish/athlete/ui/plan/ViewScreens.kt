package malteish.athlete.ui.plan

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch
import malteish.athlete.R
import malteish.athlete.plan.Activity
import malteish.athlete.plan.BalanceStatus
import malteish.athlete.plan.DataTable
import malteish.athlete.plan.EvaluationOptions
import malteish.athlete.plan.KIND_STRENGTH
import malteish.athlete.plan.TableColumn
import malteish.athlete.plan.TableCsv
import malteish.athlete.recording.Volumes
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Format
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard

/** Opens a logged activity: the session page or the strength workout. */
fun Navigator.openActivity(a: Activity) = push(if (a.kind == KIND_STRENGTH) Route.Workout(a.id) else Route.Detail(a.id))

@Composable
fun activityText(a: Activity): String {
    val what = if (a.kind == KIND_STRENGTH) stringResource(R.string.kind_strength) else a.sport?.let { stringResource(Format.sportLabel(it)) }.orEmpty()
    val minutes = a.activeMs?.let { " · " + Format.duration(it) }.orEmpty()
    return what + minutes + if (a.manual) " · " + stringResource(R.string.plan_entered_later) else ""
}

/** Calendar (spec 3.8): per day what was planned, whether it is done, and what was logged. Text, not colour alone. */
@Composable
fun CalendarScreen(vm: PlanViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val activities by vm.activities.collectAsStateWithLifecycle()
    var month by rememberSaveable { mutableStateOf(YearMonth.from(vm.today()).toString()) }
    val ym = YearMonth.parse(month)
    val d = data ?: return
    val planned = d.plans.flatMap { p -> p.sessions.map { p to it } }.groupBy { it.second.localDate }
    val logged = activities.orEmpty().groupBy { it.localDate }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { month = ym.minusMonths(1).toString() }) { Text(stringResource(R.string.plan_month_prev)) }
            Text(ym.format(DateTimeFormatter.ofPattern("LLLL yyyy")), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { month = ym.plusMonths(1).toString() }) { Text(stringResource(R.string.plan_month_next)) }
        }
        var any = false
        (1..ym.lengthOfMonth()).map { ym.atDay(it) }.forEach { day ->
            val p = planned[day.toString()].orEmpty()
            val l = logged[day].orEmpty()
            if (p.isEmpty() && l.isEmpty()) return@forEach
            any = true
            SectionCard(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).format(day)) {
                p.forEach { (info, s) ->
                    val internal = d.internalId(info.planId, s.key)
                    val done = internal != null && d.activityFor(info.planId, internal) != null
                    Text(
                        stringResource(R.string.plan_calendar_planned, s.title, stringResource(if (done) R.string.plan_status_done else R.string.plan_status_open)),
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.push(Route.PlannedSession(info.planId, s.key)) }.padding(vertical = 4.dp),
                    )
                }
                l.forEach { a ->
                    Text(
                        stringResource(R.string.plan_calendar_logged, activityText(a)),
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.openActivity(a) }.padding(vertical = 4.dp),
                    )
                }
            }
        }
        if (!any) Muted(stringResource(R.string.plan_calendar_empty))
    }
}

/** Weekly volumes (spec 3.8): running, walking and aerobic minutes per week, with a table. */
@Composable
fun WeeklyVolumesScreen(vm: PlanViewModel) {
    val activities by vm.activities.collectAsStateWithLifecycle()
    var span by rememberSaveable { mutableStateOf(12) }
    val today = vm.today()
    val from = Volumes.weekStart(today).minusWeeks(span - 1L)
    val acts = activities.orEmpty()
    val weeks = Volumes.weekly(acts.mapNotNull { a -> a.time?.let { Volumes.Item(a.localDate, it) } }, from, today).reversed()
    val strengthPerWeek = acts.filter { it.kind == KIND_STRENGTH }.groupingBy { Volumes.weekStart(it.localDate) }.eachCount()
    fun min(ms: Long) = TableCsv.number(ms / 60_000.0, 1)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(4, 12, 52).forEach { n -> ChoiceChip(selected = span == n, onClick = { span = n }, label = { Text(stringResource(R.string.volumes_weeks, n)) }) }
        }
        SectionCard(stringResource(R.string.volumes_title)) {
            Muted(stringResource(R.string.volumes_hint))
            weeks.forEach { w ->
                val strength = strengthPerWeek[w.weekStart] ?: 0
                Text(stringResource(R.string.plan_week_of, dateText(w.weekStart)), style = MaterialTheme.typography.titleSmall)
                if (w.sessions == 0 && strength == 0) Muted(stringResource(R.string.volumes_no_entries))
                else Muted(stringResource(R.string.volumes_line, min(w.time.runMs).orEmpty(), min(w.time.walkMs).orEmpty(), min(w.time.aerobicMs).orEmpty(), w.sessions, strength))
            }
        }
        val table = DataTable(
            "volumes",
            listOf(
                TableColumn("week_start"), TableColumn("run", "min"), TableColumn("walk", "min"), TableColumn("aerobic", "min"),
                TableColumn("endurance_sessions", "count"), TableColumn("strength_workouts", "count"),
            ),
            weeks.map { w ->
                val strength = strengthPerWeek[w.weekStart] ?: 0
                val empty = w.sessions == 0
                listOf(
                    w.weekStart.toString(), if (empty) null else min(w.time.runMs), if (empty) null else min(w.time.walkMs),
                    if (empty) null else min(w.time.aerobicMs), w.sessions.toString(), strength.toString(),
                )
            },
            timeBase = "week starting Monday, by local training date",
            filter = "finished endurance sessions, corrections applied, last $span weeks",
            gaps = "a week without endurance sessions has empty minute cells; it is not counted as zero",
        )
        TableCard(stringResource(R.string.plan_table), table, "weekly-volumes.csv", vm)
    }
}

/** Plan vs actual per week and session (spec 3.8, "Soll-Ist"). */
@Composable
fun PlanVsActualScreen(vm: PlanViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val paused by vm.pausedDays.collectAsStateWithLifecycle()
    val d = data ?: return
    var planId by rememberSaveable { mutableStateOf(d.plans.firstOrNull()?.planId.orEmpty()) }
    val info = d.plan(planId) ?: d.plans.firstOrNull()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (info == null) {
            Muted(stringResource(R.string.plan_none))
            return@Column
        }
        if (d.plans.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            d.plans.forEach { p -> ChoiceChip(selected = p.planId == info.planId, onClick = { planId = p.planId }, label = { Text(p.plan.name) }) }
        }
        val book = d.quotas
        // Weekly quotas have no dates: from the plan's first day on this installation (no earlier week asks for anything)
        // up to today, as long as the plan has or had quotas or a workout was counted for one.
        val hadQuotas = info.revisions.any { r -> r.state.entities.keys.any { it.kind == malteish.athlete.plan.EntityKind.QUOTA } } ||
            d.quotaLinks.values.any { it.target.planId == info.planId }
        val dates = info.sessions.mapNotNull { runCatching { LocalDate.parse(it.localDate) }.getOrNull() } +
            d.repository.completions(info.planId).mapNotNull { runCatching { LocalDate.parse(it.target.localDate) }.getOrNull() } +
            (if (hadQuotas) listOfNotNull(book.firstDay(info.planId), vm.today()) else emptyList())
        // The plan's own weeks (core:plan Weeks.kt), as on the plan page and in the evaluation export.
        val balances = if (dates.isEmpty()) emptyList() else
            book.weeksBetween(info.planId, dates.min(), dates.max()).map { d.tracker.weeklyBalance(info.planId, it, paused, book) }.filter { !it.isEmpty }
        SectionCard(info.plan.name) {
            Muted(stringResource(R.string.plan_vs_actual_hint))
            if (balances.isEmpty()) Muted(stringResource(R.string.plan_week_empty))
            balances.forEach { b ->
                Text(weekTitle(malteish.athlete.plan.PlanWeek(LocalDate.parse(b.weekStart), LocalDate.parse(b.weekEnd))) + " · " + balanceText(b), style = MaterialTheme.typography.titleSmall)
                b.entries.forEach { e ->
                    val status = statusText(e.status)
                    val changed = if (e.currentTargetDiffers) " · " + stringResource(R.string.plan_done_changed) else if (e.current == null) " · " + stringResource(R.string.plan_done_archived) else ""
                    Text(
                        "${dateText(e.localDate)} · ${e.target.title} · $status$changed",
                        Modifier.fillMaxWidth().clickable(role = Role.Button, enabled = e.current != null) { navigator.push(Route.PlannedSession(info.planId, e.sessionKey)) }.padding(vertical = 4.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                b.quotas.forEach { q ->
                    Text(
                        stringResource(R.string.quota_progress_plain, q.quota.title, q.count, q.times) +
                            (if (!q.owed) " · " + stringResource(R.string.quota_removed) else "") + (if (q.paused) " · " + stringResource(R.string.quota_paused) else ""),
                        // Opens the quota in this week, also a quota removed since.
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.push(Route.PlanQuota(info.planId, q.quotaKey, b.weekStart)) }.padding(vertical = 4.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        val table = DataTable(
            "plan-vs-actual-${info.planId}",
            listOf(TableColumn("week_start"), TableColumn("planned_date"), TableColumn("session_key"), TableColumn("title"), TableColumn("status"), TableColumn("plan_changed_since")),
            balances.flatMap { b ->
                b.entries.map { e ->
                    listOf(
                        b.weekStart, e.localDate, e.sessionKey, e.target.title, e.status.name.lowercase(),
                        if (e.status == BalanceStatus.COMPLETED) (e.currentTargetDiffers || e.current == null).toString() else null,
                    )
                } + b.quotas.map { q ->
                    // A weekly quota has no planned date; its status is the count, e.g. "3 of 2".
                    listOf(b.weekStart, null, "quota:${q.quotaKey}", q.quota.title, "${q.count} of ${q.times}" + (if (!q.owed) ", removed" else "") + (if (q.paused) ", paused" else ""), null)
                }
            },
            timeBase = "plan week (a plan week, else Monday to Sunday, shorter next to a plan week), by the planned local date",
            filter = "plan ${info.planId}, every week with planned sessions or weekly quotas",
            gaps = "plan_changed_since is empty for open sessions and weekly quotas; a completed session is scored against the version pinned at its start; a quota row has no planned_date and its status is counted of asked (removed: no longer in the plan that week, nothing open)",
        )
        TableCard(stringResource(R.string.plan_table), table, "plan-vs-actual-${info.planId}.csv", vm)
    }
}

/** Evaluation export (spec 3.5): choose a period and parts, look at the preview, then save. Location is off by default. */
@Composable
fun EvaluationExportScreen(vm: PlanViewModel) {
    val today = vm.today()
    var from by rememberSaveable { mutableStateOf(Volumes.weekStart(today).minusWeeks(3).toString()) }
    var to by rememberSaveable { mutableStateOf(today.toString()) }
    var planVsActual by rememberSaveable { mutableStateOf(true) }
    var sets by rememberSaveable { mutableStateOf(true) }
    var metrics by rememberSaveable { mutableStateOf(true) }
    var notes by rememberSaveable { mutableStateOf(true) }
    var location by rememberSaveable { mutableStateOf(false) }
    var preview by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val f = runCatching { LocalDate.parse(from.trim()) }.getOrNull()
    val t = runCatching { LocalDate.parse(to.trim()) }.getOrNull()
    val options = if (f != null && t != null && !t.isBefore(f)) EvaluationOptions(f, t, planVsActual, sets, metrics, notes, location) else null
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && options != null) vm.write(uri, {}) { vm.evaluation(options) }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(R.string.eval_title)) {
            Muted(stringResource(R.string.eval_hint))
            DateField(stringResource(R.string.eval_from), from, { from = it; preview = null })
            DateField(stringResource(R.string.eval_to), to, { to = it; preview = null })
            if (options == null) Muted(stringResource(R.string.eval_period_invalid))
            ToggleRow(R.string.eval_plan_vs_actual, planVsActual) { planVsActual = it; preview = null }
            ToggleRow(R.string.eval_sets, sets) { sets = it; preview = null }
            ToggleRow(R.string.eval_metrics, metrics) { metrics = it; preview = null }
            ToggleRow(R.string.eval_notes, notes) { notes = it; preview = null }
            ToggleRow(R.string.eval_location, location) { location = it; preview = null }
            Muted(stringResource(R.string.eval_location_hint))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = options != null, onClick = { scope.launch { preview = vm.evaluation(options!!) } }) { Text(stringResource(R.string.eval_preview)) }
                Button(enabled = options != null && preview != null, onClick = { launcher.launch("athlete-evaluation-$from-$to.json") }) { Text(stringResource(R.string.eval_save)) }
            }
            if (preview == null) Muted(stringResource(R.string.eval_preview_first))
        }
        preview?.let { text ->
            SectionCard(stringResource(R.string.eval_preview)) {
                SelectionContainer {
                    Text(
                        text.lines().take(PREVIEW_LINES).joinToString("\n") + if (text.lines().size > PREVIEW_LINES) "\n…" else "",
                        Modifier.horizontalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
                Muted(stringResource(R.string.eval_preview_size, text.lines().size))
            }
        }
    }
}

private const val PREVIEW_LINES = 400

@Composable
private fun ToggleRow(label: Int, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { onChange(!value) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = value, onCheckedChange = null)
        Text(stringResource(label))
    }
}
