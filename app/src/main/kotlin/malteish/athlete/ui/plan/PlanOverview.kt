package malteish.athlete.ui.plan

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import malteish.athlete.R
import malteish.athlete.plan.PlanData
import malteish.athlete.plan.PlanInfo
import malteish.athlete.plan.Session
import malteish.athlete.plan.SessionKind
import malteish.athlete.plan.SessionStatus
import malteish.athlete.plan.TableCsv
import malteish.athlete.plan.toProgram
import malteish.athlete.recording.Volumes
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Format
import malteish.athlete.ui.Muted
import malteish.athlete.ui.NavigationRow
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionHeading

/** Only open appointments whose planned date is today in the plan's own time zone. */
@Composable
fun TodayAppointments(now: Long, navigator: Navigator, vm: PlanViewModel = viewModel()) {
    val data by vm.data.collectAsStateWithLifecycle()
    val paused by vm.pausedDays.collectAsStateWithLifecycle()
    val d = data ?: return
    val appointments = d.plans.flatMap { plan ->
        val date = Instant.ofEpochMilli(now).atZone(ZoneId.of(plan.plan.timeZone)).toLocalDate().toString()
        if (date in paused) emptyList() else plan.sessions
            .filter { it.localDate == date && d.sessionStatus(plan.planId, it.key) == SessionStatus.OPEN }
            .map { plan to it }
    }
    if (appointments.isNotEmpty()) {
        SectionHeading(stringResource(R.string.ux_today_appointments))
        appointments.forEach { (plan, session) -> AppointmentRow(plan, session, d, navigator, includeStatus = false) }
    }
}

/** The current plan week, with dates and flexible quotas in separate sections. */
@Composable
fun PlanOverview(vm: PlanViewModel, d: PlanData, navigator: Navigator) {
    val paused by vm.pausedDays.collectAsStateWithLifecycle()
    val activities by vm.activities.collectAsStateWithLifecycle()
    var selectedPlan by rememberSaveable { mutableStateOf<String?>(null) }
    val plan = d.plans.firstOrNull { it.planId == selectedPlan } ?: d.plans.firstOrNull()
    val today = vm.today()
    if (plan != null) {
        if (d.plans.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                d.plans.forEach { item ->
                    ChoiceChip(item.planId == plan.planId, { selectedPlan = item.planId }, label = { Text(item.plan.name) })
                }
            }
        }
        val planToday = Instant.ofEpochMilli(vm.now()).atZone(ZoneId.of(plan.plan.timeZone)).toLocalDate()
        val span = d.weekOf(plan.planId, planToday)
        var selectedDay by rememberSaveable(plan.planId, planToday.toString()) { mutableStateOf(planToday.toString()) }
        val day = span.days.firstOrNull { it.toString() == selectedDay } ?: planToday
        val appointments = plan.sessions.filter { it.localDate == day.toString() }
        val dateFormat = DateTimeFormatter.ofPattern("EEE d", LocalConfiguration.current.locales[0])
        SectionHeading(weekTitle(span))
        Row(
            Modifier.horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            span.days.forEach { date ->
                ChoiceChip(date == day, { selectedDay = date.toString() }, label = { Text(dateFormat.format(date)) })
            }
        }
        SectionHeading(stringResource(R.string.ux_appointments))
        if (day.toString() in paused) Muted(stringResource(R.string.plan_status_paused))
        if (appointments.isEmpty()) Muted(stringResource(R.string.ux_no_appointment))
        appointments.forEach { AppointmentRow(plan, it, d, navigator, includeStatus = true) }

        val balance = key(plan.planId, span) {
            rememberOffMain(d, plan.planId, span, paused) {
                d.tracker.weeklyBalance(plan.planId, span, paused, d.quotas)
            }
        }
        if (d.unreadable(plan.planId, span)) Muted(stringResource(R.string.plan_week_unreadable))
        if (!balance?.quotas.isNullOrEmpty()) {
            SectionHeading(stringResource(R.string.ux_flexible_week))
            balance.quotas.forEach { QuotaRow(plan.planId, it, d, vm, navigator, week = span) }
        }
    }

    val week = Volumes.weekStart(today)
    val acts = activities.orEmpty()
    val volume = Volumes.weekly(acts.mapNotNull { item -> item.time?.let { Volumes.Item(item.localDate, it) } }, week, today).firstOrNull()
    val strength = acts.count { it.kind == malteish.athlete.plan.KIND_STRENGTH && Volumes.weekStart(it.localDate) == week }
    val summary = if (volume != null && (volume.sessions > 0 || strength > 0)) stringResource(
        R.string.volumes_line, TableCsv.number(volume.time.runMs / 60_000.0, 0).orEmpty(), TableCsv.number(volume.time.walkMs / 60_000.0, 0).orEmpty(),
        TableCsv.number(volume.time.aerobicMs / 60_000.0, 0).orEmpty(), volume.sessions, strength,
    ) else null
    NavigationRow(stringResource(R.string.volumes_title), summary, R.drawable.ic_insights) { navigator.push(Route.WeeklyVolumes) }
}

@Composable
private fun AppointmentRow(plan: PlanInfo, session: Session, data: PlanData, navigator: Navigator, includeStatus: Boolean) {
    val details = when (session.kind) {
        SessionKind.STRENGTH -> session.sets.takeIf { it.isNotEmpty() }?.let {
            stringResource(R.string.ux_session_sets, it.map { set -> set.exercise }.distinct().size, it.sumOf { set -> set.sets })
        }
        else -> session.toProgram()?.let { stringResource(R.string.ux_duration_minutes, Format.duration(it.totalMs)) }
    }
    val status = if (includeStatus) when (data.sessionStatus(plan.planId, session.key)) {
        SessionStatus.OPEN -> R.string.plan_status_open
        SessionStatus.RUNNING -> R.string.plan_status_running
        SessionStatus.DONE -> R.string.plan_status_done
    } else null
    val summary = listOfNotNull(details, status?.let { stringResource(it) }).ifEmpty { listOf(kindText(session.kind)) }
    val icon = when (session.kind) {
        SessionKind.STRENGTH -> R.drawable.ic_dumbbell
        SessionKind.ENDURANCE, SessionKind.OTHER -> R.drawable.ic_endurance
        SessionKind.EVENT -> R.drawable.ic_plan
    }
    NavigationRow(session.title, summary.joinToString(" · "), icon, emphasized = true) { navigator.push(Route.PlannedSession(plan.planId, session.key)) }
}
