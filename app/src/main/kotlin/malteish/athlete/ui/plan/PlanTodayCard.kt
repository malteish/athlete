package malteish.athlete.ui.plan

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import malteish.athlete.R
import malteish.athlete.plan.TableCsv
import malteish.athlete.recording.Volumes
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.Tab

/** "This week" on Today (spec 6): the next planned session, plan vs actual with the weekly quotas, volumes and one goal. */
@Composable
fun PlanTodayCard(navigator: Navigator, vm: PlanViewModel = viewModel()) {
    val data by vm.data.collectAsStateWithLifecycle()
    val activities by vm.activities.collectAsStateWithLifecycle()
    val paused by vm.pausedDays.collectAsStateWithLifecycle()
    val d = data
    val today = vm.today()
    val week = Volumes.weekStart(today)
    SectionCard(stringResource(R.string.today_week)) {
        if (d == null) {
            Muted("…")
            return@SectionCard
        }
        if (d.plans.isEmpty()) {
            Muted(stringResource(R.string.today_no_plan))
            OutlinedButton(onClick = { navigator.selectTab(Tab.PLAN) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.today_open_plan)) }
        }
        val next = d.plans.flatMap { p -> p.sessions.map { p to it } }
            .filter { (p, s) -> s.localDate >= today.toString() && d.internalId(p.planId, s.key)?.let { d.activityFor(p.planId, it) } == null }
            .minByOrNull { it.second.localDate }
        next?.let { (p, s) ->
            Text(stringResource(R.string.today_next_session), style = MaterialTheme.typography.labelLarge)
            Text("${dateText(s.localDate)} · ${s.title}", style = MaterialTheme.typography.titleMedium)
            Muted(sessionContent(s, d))
            Button(onClick = { navigator.push(Route.PlannedSession(p.planId, s.key)) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.today_open_session))
            }
        }
        // Each plan's own week (core:plan Weeks.kt), as on the plan page; worked out on a background thread.
        val balances = rememberOffMain(d, today, paused) { d.plans.map { p -> p to d.tracker.weeklyBalance(p.planId, d.weekOf(p.planId, today), paused, d.quotas) } }
        balances.orEmpty().forEach { (p, b) ->
            if (!b.isEmpty) Text(
                p.plan.name + " · " + balanceText(b),
                Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.push(Route.PlanDetail(p.planId)) }.padding(vertical = 4.dp),
            )
            // Weekly quotas: "Strength A — 1 of 2 this week", each with a start action; no date or time needed.
            b.quotas.forEach { q -> QuotaRow(p.planId, q, d, vm, navigator) }
        }
        val acts = activities.orEmpty()
        val v = Volumes.weekly(acts.mapNotNull { a -> a.time?.let { Volumes.Item(a.localDate, it) } }, week, today).firstOrNull()
        val strength = acts.count { it.kind == malteish.athlete.plan.KIND_STRENGTH && Volumes.weekStart(it.localDate) == week }
        Text(
            if (v == null || (v.sessions == 0 && strength == 0)) stringResource(R.string.volumes_no_entries)
            else stringResource(
                R.string.volumes_line, TableCsv.number(v.time.runMs / 60_000.0, 0).orEmpty(), TableCsv.number(v.time.walkMs / 60_000.0, 0).orEmpty(),
                TableCsv.number(v.time.aerobicMs / 60_000.0, 0).orEmpty(), v.sessions, strength,
            ),
            Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.push(Route.WeeklyVolumes) }.padding(vertical = 4.dp),
        )
        d.goals.firstOrNull { !it.closed }?.let { g ->
            Text(g.title, Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.push(Route.GoalDetail(g.key)) }.padding(top = 4.dp), style = MaterialTheme.typography.titleSmall)
            GoalSummary(g, vm)
        }
    }
}
