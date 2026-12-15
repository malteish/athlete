package malteish.athlete.ui.plan

import android.Manifest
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import malteish.athlete.R
import malteish.athlete.plan.Activity
import malteish.athlete.plan.Compare
import malteish.athlete.plan.EntityId
import malteish.athlete.plan.EntityKind
import malteish.athlete.plan.PlanData
import malteish.athlete.plan.PlanEdits
import malteish.athlete.plan.Session
import malteish.athlete.plan.SessionComparison
import malteish.athlete.plan.SessionKind
import malteish.athlete.plan.recordingSport
import malteish.athlete.plan.toProgram
import malteish.athlete.plan.toSession
import malteish.athlete.recording.StartRequest
import malteish.athlete.strength.Catalogue
import malteish.athlete.ui.AppViewModel
import malteish.athlete.ui.ChoicePair
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.SensorIndicator
import malteish.athlete.ui.granted

/** Comparison of a session against its target, as the screens show it. */
fun comparisonOf(target: Session, activity: Activity?, catalogue: Catalogue): SessionComparison = when (target.kind) {
    SessionKind.STRENGTH -> Compare.strength(target, activity?.actualStrength(catalogue))
    else -> Compare.endurance(target, activity?.actualEndurance())
}

@Composable
fun ComparisonTable(comparison: SessionComparison, d: PlanData) {
    Row(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.compare_what), Modifier.weight(2f), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.compare_planned), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.compare_actual), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
    }
    comparison.lines.forEach { l ->
        val subject = when {
            l.subject == "total" -> stringResource(R.string.compare_total)
            ':' in l.subject -> d.exerciseName(l.subject)
            else -> movementName(l.subject)
        }
        Row(Modifier.fillMaxWidth()) {
            Text("$subject · ${quantityText(l.quantity)}", Modifier.weight(2f), style = MaterialTheme.typography.bodySmall)
            Text(comparisonValue(l, l.planned), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Text(comparisonValue(l, l.actual), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        }
    }
    // Planned values of a set specification are per set; the done side is the mean of the counted sets.
    if (comparison.lines.any { ':' in it.subject && it.quantity != "sets" }) Muted(stringResource(R.string.compare_per_set_mean))
    if (comparison.extraExercises.isNotEmpty()) Muted(stringResource(R.string.compare_extra))
}

@Composable
fun quantityText(q: String): String = stringResource(
    when (q) {
        "seconds" -> R.string.q_time
        "sets" -> R.string.q_sets
        "reps" -> R.string.q_reps
        "durationSeconds" -> R.string.q_duration
        "distanceMeters" -> R.string.q_distance
        else -> R.string.q_load
    },
)

/**
 * A planned session: what is planned, its state, start from the plan (spec 3.4), plan-vs-actual once done, and
 * moving, copying, swapping, editing and removing.
 */
@Composable
fun PlannedSessionScreen(planId: String, key: String, vm: PlanViewModel, app: AppViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val activities by vm.activities.collectAsStateWithLifecycle()
    val strength by vm.strengthData.collectAsStateWithLifecycle()
    val live by app.live.collectAsStateWithLifecycle()
    val morning by app.morningLive.collectAsStateWithLifecycle()
    val measuring = morning.measurementId != null
    val d = data ?: return
    val info = d.plan(planId)
    val current = info?.head?.state?.let { s -> EntityId(EntityKind.SESSION, key).takeIf { it in s }?.let(s::toSession) }
    val internal = d.internalId(planId, key)
    val linked = internal?.let { d.activityFor(planId, it) }
    val link = linked?.let { d.links[it] }
    val activity = activities?.firstOrNull { linked != null && it.id == linked.id && it.kind == linked.kind }
    val catalogue = Catalogue(strength?.exercises.orEmpty())
    var moving by rememberSaveable { mutableStateOf(false) }
    var copying by rememberSaveable { mutableStateOf(false) }
    var swapping by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf(false) }
    var outdoor by rememberSaveable { mutableStateOf(true) }

    val context = LocalContext.current
    fun startEndurance(withGps: Boolean) {
        if (app.morningLive.value.measurementId != null || app.live.value.sessionId != null) return
        val s = current ?: return
        vm.pinForEnduranceStart(planId, key) { target ->
            app.start(StartRequest(s.recordingSport(), withGps, s.toProgram(), target))
            navigator.push(Route.Live)
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        startEndurance(outdoor && context.granted(Manifest.permission.ACCESS_FINE_LOCATION))
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val shown = current ?: link?.target?.session
        if (shown == null) {
            Muted(stringResource(R.string.plan_session_gone))
            return@Column
        }
        SectionCard(null) {
            Text(shown.title, style = MaterialTheme.typography.headlineSmall)
            Muted(listOfNotNull(kindText(shown.kind), dateText(shown.localDate), priorityText(shown.priority)).joinToString(" · "))
            // Only a finished workout completes the session; one started from it and not finished yet is shown as such.
            val finished = linked != null && d.activities.any { it.ref == linked && it.finished }
            val status = when {
                link == null -> R.string.plan_status_open
                finished -> R.string.plan_status_done
                else -> R.string.plan_status_running
            }
            Text(stringResource(status), style = MaterialTheme.typography.titleSmall)
            if (current == null) Muted(stringResource(R.string.plan_done_archived))
        }

        if (link != null) {
            val target = link.target
            if (activity != null) {
                Button(
                    onClick = {
                        navigator.push(
                            when {
                                activity.kind == malteish.athlete.plan.KIND_STRENGTH -> Route.Workout(activity.id)
                                live.sessionId == activity.id -> Route.Live
                                else -> Route.Detail(activity.id)
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) { Text(stringResource(R.string.plan_open_workout)) }
            }
            Disclosure(stringResource(R.string.plan_vs_actual), icon = R.drawable.ic_trend) {
                Muted(stringResource(R.string.plan_scored_against, target.planRevision, dateText(target.localDate)))
                ComparisonTable(comparisonOf(target.session, activity, catalogue), d)
                if (current != null && current != target.session) {
                    Text(stringResource(R.string.plan_target_changed), style = MaterialTheme.typography.bodyMedium)
                    Muted(stringResource(R.string.plan_target_then, sessionContent(target.session, d)))
                    Muted(stringResource(R.string.plan_target_now, sessionContent(current, d)))
                }
            }
        } else if (current != null) {
            SectionCard(null) {
                when (current.kind) {
                    SessionKind.STRENGTH -> Button(
                        enabled = !measuring,
                        onClick = { if (app.morningLive.value.measurementId == null) vm.startStrength(planId, key) { navigator.push(Route.Workout(it)) } },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text(stringResource(R.string.plan_start_strength)) }
                    SessionKind.ENDURANCE, SessionKind.OTHER -> {
                        val sensor by app.sensorStatus.collectAsStateWithLifecycle()
                        ChoicePair(stringResource(R.string.env_outdoor_gps), stringResource(R.string.env_indoor_no_gps), outdoor) { outdoor = it }
                        SensorIndicator(sensor) { navigator.push(Route.Sensor) }
                        if (current.steps.isNotEmpty() && current.toProgram() == null) Muted(stringResource(R.string.plan_start_no_program))
                        Button(
                            enabled = live.sessionId == null && !measuring,
                            onClick = {
                                val needed = buildList {
                                    if (!context.granted(Manifest.permission.POST_NOTIFICATIONS)) add(Manifest.permission.POST_NOTIFICATIONS)
                                    if (outdoor && !context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                    }
                                }
                                if (needed.isEmpty()) startEndurance(outdoor) else permissions.launch(needed.toTypedArray())
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        ) { Text(stringResource(R.string.plan_start_endurance)) }
                        if (live.sessionId != null) Muted(stringResource(R.string.training_already_running))
                    }
                    SessionKind.EVENT -> Muted(stringResource(R.string.plan_event_hint))
                }
                if (measuring && current.kind != SessionKind.EVENT) {
                    TextButton(onClick = { navigator.push(Route.Morning) }) { Text(stringResource(R.string.morning_running)) }
                }
            }
            Disclosure(stringResource(R.string.plan_vs_actual)) { ComparisonTable(comparisonOf(current, null, catalogue), d) }
        }

        val content = sessionContent(shown, d)
        if (content.isNotEmpty() || shown.fixedDate || shown.window != null || shown.abilities.isNotEmpty() || !shown.notes.isNullOrBlank()) {
            Disclosure(stringResource(R.string.ux_session_details), icon = R.drawable.ic_book) {
                if (content.isNotEmpty()) Text(content, style = MaterialTheme.typography.bodyMedium)
                if (shown.fixedDate) Muted(stringResource(R.string.plan_fixed_date))
                shown.window?.let { Muted(stringResource(R.string.plan_window, dateText(it.earliest), dateText(it.latest))) }
                if (shown.abilities.isNotEmpty()) Muted(stringResource(R.string.plan_abilities, shown.abilities.joinToString { d.abilityName(it) }))
                shown.notes?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (link == null && shown.kind != SessionKind.EVENT) Muted(stringResource(R.string.plan_start_pin_hint))
            }
        }

        if (current != null) {
            Disclosure(stringResource(R.string.plan_change)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !current.fixedDate, onClick = { moving = true }) { Text(stringResource(R.string.plan_move)) }
                    OutlinedButton(enabled = !current.fixedDate, onClick = { swapping = true }) { Text(stringResource(R.string.plan_swap)) }
                    OutlinedButton(onClick = { copying = true }) { Text(stringResource(R.string.plan_copy_session)) }
                    OutlinedButton(onClick = { navigator.push(Route.PlanSessionEdit(planId, key, "")) }) { Text(stringResource(R.string.plan_edit)) }
                    OutlinedButton(onClick = { removing = true }) { Text(stringResource(R.string.plan_remove)) }
                }
                if (current.fixedDate) Muted(stringResource(R.string.plan_fixed_hint))
                Muted(stringResource(R.string.plan_undo_hint))
            }
        }
    }

    val date = current?.localDate?.let(LocalDate::parse) ?: LocalDate.now()
    if (moving && info != null) DatePickDialog(date, onDismiss = { moving = false }) {
        moving = false
        vm.edit(planId, PlanEdits.move(info.head.state, key, it))
    }
    if (copying && info != null) DatePickDialog(date.plusDays(7), onDismiss = { copying = false }) {
        copying = false
        vm.edit(planId, PlanEdits.copySession(info.head.state, key, it))
    }
    if (swapping && info != null) {
        val others = info.sessions.filter { it.key != key && !it.fixedDate }
            .sortedBy { Math.abs(LocalDate.parse(it.localDate).toEpochDay() - date.toEpochDay()) }.take(14)
        AlertDialog(
            onDismissRequest = { swapping = false },
            title = { Text(stringResource(R.string.plan_swap)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    others.forEach { o ->
                        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
                            swapping = false
                            vm.edit(planId, PlanEdits.swap(info.head.state, key, o.key))
                        }.padding(vertical = 6.dp)) {
                            Text(o.title)
                            Muted(dateText(o.localDate))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { swapping = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (removing && info != null) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.plan_remove)) },
            text = { Text(stringResource(if (link != null) R.string.plan_remove_done_text else R.string.plan_remove_text)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = false
                    vm.edit(planId, PlanEdits.removeSession(info.head.state, key)) { ok -> if (ok) navigator.back() }
                }) { Text(stringResource(R.string.plan_remove)) }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
