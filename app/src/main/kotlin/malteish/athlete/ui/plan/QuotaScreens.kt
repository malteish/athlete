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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import malteish.athlete.R
import malteish.athlete.plan.ActivityRef
import malteish.athlete.plan.CountedBy
import malteish.athlete.plan.KIND_STRENGTH
import malteish.athlete.plan.MAX_TIMES_PER_WEEK
import malteish.athlete.plan.PlanData
import malteish.athlete.plan.PlanEdits
import malteish.athlete.plan.PlanWeek
import malteish.athlete.plan.Quota
import malteish.athlete.plan.QuotaBalance
import malteish.athlete.plan.QuotaKind
import malteish.athlete.plan.appliesOn
import malteish.athlete.plan.recordingSport
import malteish.athlete.recording.Sport
import malteish.athlete.recording.StartRequest
import malteish.athlete.ui.AppViewModel
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.ChoicePair
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.SensorIndicator
import malteish.athlete.ui.granted

/*
 * Weekly quotas ("Wochenvorgaben", decided 2026-12-13; logic in core:plan Quotas.kt): "N times per week", no date or
 * time. Progress is counted and written out, never coloured or judged; more than asked is shown as "3 of 2".
 */

@Composable
fun quotaKindText(kind: QuotaKind): String = stringResource(
    when (kind) {
        QuotaKind.STRENGTH -> R.string.kind_strength
        QuotaKind.ENDURANCE -> R.string.kind_endurance
        QuotaKind.OTHER -> R.string.kind_other
    },
)

@Composable
fun countedByText(by: CountedBy): String = stringResource(
    when (by) {
        CountedBy.STARTED -> R.string.quota_counted_started
        CountedBy.ASSIGNED -> R.string.quota_counted_assigned
        CountedBy.AUTOMATIC -> R.string.quota_counted_automatic
    },
)

/**
 * What a quota is: kind, times per week, template or sport (or "any"), validity. [week]: the quota as a week shows it;
 * a stored week brings the template name it was stored with, never today's catalog.
 */
@Composable
fun quotaContent(q: Quota, d: PlanData, week: QuotaBalance? = null): String = listOfNotNull(
    quotaKindText(q.kind),
    stringResource(R.string.quota_times, q.timesPerWeek),
    when (q.kind) {
        // The name the week has for the template (a stored week: as stored); today's name only without a week.
        QuotaKind.STRENGTH -> q.strengthTemplateId?.let { (if (week != null) week.templateName else d.templateName(it)) ?: stringResource(R.string.quota_template_missing) }
            ?: stringResource(R.string.quota_template_none)
        QuotaKind.ENDURANCE -> q.sport?.let { sportText(it) } ?: stringResource(R.string.quota_sport_any)
        QuotaKind.OTHER -> null
    },
    if (q.validFrom == null && q.validUntil == null) null else stringResource(
        R.string.quota_valid_range,
        q.validFrom?.let(::dateText) ?: stringResource(R.string.quota_valid_open),
        q.validUntil?.let(::dateText) ?: stringResource(R.string.quota_valid_open),
    ),
).joinToString(" · ")

/**
 * "Strength A — 1 of 2 this week", with a start button in the running week. [week]: the week the row belongs to (its
 * page opens on that week). The progress is text, not only a bar or a colour.
 */
@Composable
fun QuotaRow(planId: String, b: QuotaBalance, d: PlanData, vm: PlanViewModel, navigator: Navigator, week: PlanWeek? = null, showStart: Boolean = true) {
    val today = vm.today()
    val destination = Route.PlanQuota(planId, b.quotaKey, week?.start?.toString().orEmpty())
    SectionCard(null) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { navigator.push(destination) },
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                stringResource(R.string.quota_progress_plain, b.quota.title, b.count, b.times),
                style = MaterialTheme.typography.titleMedium,
            )
            Muted(
                listOfNotNull(
                    quotaContent(b.quota, d, b),
                    if (!b.owed) stringResource(R.string.quota_removed) else null,
                    if (b.paused) stringResource(R.string.quota_paused) else null,
                    if (b.inProgress.isNotEmpty()) stringResource(R.string.quota_in_progress, b.inProgress.size) else null,
                ).joinToString(" · "),
            )
        }
        if (b.times > 0) LinearProgressIndicator(
            progress = { (b.count.toFloat() / b.times).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (showStart && b.owed && b.current?.appliesOn(today) == true) {
            OutlinedButton(onClick = { navigator.push(destination) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.ux_choose_unit))
            }
        }
    }
}

/**
 * One quota in one week ([weekText], empty: this week): what it asked for then, what counted, what is still running;
 * for a quota still in the plan also start, edit, copy and remove. A finished week shows how it ended.
 */
@Composable
fun QuotaScreen(planId: String, key: String, weekText: String, vm: PlanViewModel, app: AppViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val paused by vm.pausedDays.collectAsStateWithLifecycle()
    val live by app.live.collectAsStateWithLifecycle()
    val morning by app.morningLive.collectAsStateWithLifecycle()
    val measuring = morning.measurementId != null
    val d = data ?: return
    val info = d.plan(planId)
    val current = info?.quotas?.firstOrNull { it.key == key }
    var outdoor by rememberSaveable { mutableStateOf(true) }
    var removing by rememberSaveable { mutableStateOf(false) }
    var copying by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val today = vm.today()

    fun startRecording(withGps: Boolean) {
        if (app.morningLive.value.measurementId != null || app.live.value.sessionId != null) return
        val q = current ?: return
        // Not started if the quota no longer applies today (PlanViewModel.pinQuotaForEnduranceStart says why).
        vm.pinQuotaForEnduranceStart(planId, key) { target ->
            val sport = when (recordingSport(q.sport)) {
                "run" -> Sport.RUNNING
                "walk" -> Sport.WALKING
                "bike" -> Sport.CYCLING
                else -> Sport.OTHER
            }
            app.start(StartRequest(sport, withGps, null, target))
            navigator.push(Route.Live)
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        startRecording(outdoor && context.granted(Manifest.permission.ACCESS_FINE_LOCATION))
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (info == null) {
            Muted(stringResource(R.string.quota_gone))
            return@Column
        }
        val week = d.weekOf(planId, weekText.takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today)
        // Worked out on a background thread, not while drawing; a stored week is read from its record.
        val weekBalance = rememberOffMain(d, planId, week, paused) { d.tracker.weeklyBalance(planId, week, paused, d.quotas) }
        val balance = weekBalance?.quotas?.firstOrNull { it.quotaKey == key }
        // A week shows the quota as it asked for it then (a finished week: as it was stored); today's plan only where
        // there is no such week row.
        val shown = balance?.quota ?: current
        if (shown != null) SectionCard(shown.title) {
            if (balance != null) Text(stringResource(R.string.quota_count, balance.count, balance.times), style = MaterialTheme.typography.titleMedium)
            Muted(quotaContent(shown, d, balance))
        }
        if (current != null && current.appliesOn(today)) SectionCard(null) {
            when (current.kind) {
                QuotaKind.STRENGTH -> {
                    if (current.strengthTemplateId != null && d.templateName(current.strengthTemplateId) == null) Muted(stringResource(R.string.quota_template_missing))
                    if (current.strengthTemplateId == null) Muted(stringResource(R.string.quota_template_none))
                    Button(
                        enabled = !measuring,
                        onClick = { if (app.morningLive.value.measurementId == null) vm.startQuotaStrength(planId, key) { navigator.push(Route.Workout(it)) } },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text(stringResource(R.string.quota_start_strength)) }
                }
                QuotaKind.ENDURANCE, QuotaKind.OTHER -> {
                    val sensor by app.sensorStatus.collectAsStateWithLifecycle()
                    ChoicePair(stringResource(R.string.env_outdoor_gps), stringResource(R.string.env_indoor_no_gps), outdoor) { outdoor = it }
                    SensorIndicator(sensor) { navigator.push(Route.Sensor) }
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
                            if (needed.isEmpty()) startRecording(outdoor) else permissions.launch(needed.toTypedArray())
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text(stringResource(R.string.quota_start_recording)) }
                    if (live.sessionId != null) Muted(stringResource(R.string.training_already_running))
                    if (current.kind == QuotaKind.OTHER || current.sport == null) Muted(stringResource(R.string.quota_start_other_hint))
                }
            }
            if (measuring) TextButton(onClick = { navigator.push(Route.Morning) }) { Text(stringResource(R.string.morning_running)) }
        }
        if (shown != null) Disclosure(stringResource(R.string.ux_quota_details), icon = R.drawable.ic_book) {
            shown.notes?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Muted(stringResource(R.string.quota_auto_hint))
        }
        val thisWeek = today in week
        SectionCard(if (thisWeek) stringResource(R.string.quota_this_week, dateText(week.start)) else weekTitle(week)) {
            // The week buttons come first, so a week without this quota can always be left.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { navigator.replaceTop(Route.PlanQuota(planId, key, d.weekOf(planId, week.start.minusDays(1)).start.toString())) }) {
                    Text(stringResource(R.string.plan_week_prev))
                }
                if (!thisWeek) TextButton(onClick = { navigator.replaceTop(Route.PlanQuota(planId, key, d.weekOf(planId, week.end.plusDays(1)).start.toString())) }) {
                    Text(stringResource(R.string.plan_week_next))
                }
            }
            if (d.unreadable(planId, week)) Muted(stringResource(R.string.plan_week_unreadable))
            if (weekBalance == null) {
                Muted(stringResource(R.string.plan_loading))
            } else if (balance == null) {
                Muted(stringResource(R.string.quota_not_this_week))
            } else {
                Text(stringResource(R.string.quota_count, balance.count, balance.times), style = MaterialTheme.typography.titleMedium)
                if (balance.stored) Muted(stringResource(R.string.quota_week_stored))
                else if (current != null && balance.quota != current) Muted(stringResource(R.string.quota_now, quotaContent(current, d)))
                if (!balance.owed) Muted(stringResource(R.string.quota_removed_hint))
                if (balance.paused) Muted(stringResource(R.string.quota_paused))
                if (balance.counted.isEmpty()) Muted(stringResource(R.string.quota_counted_none))
                balance.counted.forEach { c -> CountedRow(c.activity, dateText(c.localDate) + " · " + countedByText(c.countedBy), live.sessionId, navigator) }
                // Started from the quota, not finished yet: it counts once it is finished.
                balance.inProgress.forEach { a -> CountedRow(a, stringResource(R.string.quota_running), live.sessionId, navigator) }
            }
        }
        if (current == null) {
            Muted(stringResource(R.string.quota_gone))
            return@Column
        }
        Disclosure(stringResource(R.string.plan_change)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { navigator.push(Route.PlanQuotaEdit(planId, key)) }) { Text(stringResource(R.string.plan_edit)) }
                OutlinedButton(onClick = { copying = true }) { Text(stringResource(R.string.quota_copy)) }
                OutlinedButton(onClick = { removing = true }) { Text(stringResource(R.string.plan_remove)) }
            }
            Muted(stringResource(R.string.quota_history_hint))
            Muted(stringResource(R.string.plan_undo_hint))
        }
    }
    if (copying && current != null) {
        NameDialog(stringResource(R.string.quota_copy), stringResource(R.string.quota_copy_name, current.title), onDismiss = { copying = false }) { title ->
            copying = false
            vm.edit(planId, PlanEdits.copyQuota(info.head.state, key, title, d.quotaKeysEver(planId)))
        }
    }
    if (removing && info != null) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.plan_remove)) },
            text = { Text(stringResource(R.string.quota_remove_text)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = false
                    vm.edit(planId, PlanEdits.removeQuota(info.head.state, key)) { ok -> if (ok) navigator.back() }
                }) { Text(stringResource(R.string.plan_remove)) }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** One workout of a quota's week: opens it (a running recording opens the live screen). */
@Composable
private fun CountedRow(activity: ActivityRef, text: String, liveSessionId: String?, navigator: Navigator) {
    Text(
        text,
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
            navigator.push(
                when {
                    activity.kind == KIND_STRENGTH -> Route.Workout(activity.id)
                    activity.id == liveSessionId -> Route.Live
                    else -> Route.Detail(activity.id)
                },
            )
        }.padding(vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** Creates ([key] empty) or edits a weekly quota. Saving is one plan revision, undoable in the plan history. */
@Composable
fun QuotaEditScreen(planId: String, key: String, vm: PlanViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val d = data ?: return
    val info = d.plan(planId) ?: return
    val existing = key.takeIf { it.isNotEmpty() }?.let { k -> info.quotas.firstOrNull { it.key == k } }
    var title by rememberSaveable { mutableStateOf(existing?.title.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(existing?.kind ?: QuotaKind.STRENGTH) }
    var times by rememberSaveable { mutableStateOf(existing?.timesPerWeek ?: 2) }
    var template by rememberSaveable { mutableStateOf(existing?.strengthTemplateId.orEmpty()) }
    var sport by rememberSaveable { mutableStateOf(existing?.sport.orEmpty()) }
    var notes by rememberSaveable { mutableStateOf(existing?.notes.orEmpty()) }
    var from by rememberSaveable { mutableStateOf(existing?.validFrom.orEmpty()) }
    var until by rememberSaveable { mutableStateOf(existing?.validUntil.orEmpty()) }

    fun date(text: String): LocalDate? = runCatching { LocalDate.parse(text.trim()) }.getOrNull()
    val datesOk = (from.isBlank() || date(from) != null) && (until.isBlank() || date(until) != null) &&
        !(date(from) != null && date(until) != null && date(until)!!.isBefore(date(from)))
    // A template that was deleted cannot be saved again; the user picks another one or none.
    val templateOk = template.isEmpty() || d.templateName(template) != null
    val valid = title.isNotBlank() && datesOk && (kind != QuotaKind.STRENGTH || templateOk)

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(if (existing == null) R.string.quota_add else R.string.quota_edit)) {
            Muted(stringResource(R.string.quota_explain))
            PlanTextField(stringResource(R.string.quota_name), title, { title = it.take(200) }, isError = title.isBlank())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuotaKind.entries.forEach { k -> ChoiceChip(selected = kind == k, onClick = { kind = k }, label = { Text(quotaKindText(k)) }) }
            }
            if (kind == QuotaKind.OTHER) Muted(stringResource(R.string.quota_other_not_automatic))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val fewer = stringResource(R.string.quota_fewer)
                val more = stringResource(R.string.quota_more)
                OutlinedButton(enabled = times > 1, onClick = { times-- }, modifier = Modifier.semantics { contentDescription = fewer }) {
                    Text("−", Modifier.padding(horizontal = 4.dp))
                }
                Text(stringResource(R.string.quota_times, times), style = MaterialTheme.typography.titleMedium)
                OutlinedButton(enabled = times < MAX_TIMES_PER_WEEK, onClick = { times++ }, modifier = Modifier.semantics { contentDescription = more }) {
                    Text("+", Modifier.padding(horizontal = 4.dp))
                }
            }
        }
        when (kind) {
            QuotaKind.STRENGTH -> SectionCard(stringResource(R.string.quota_template)) {
                if (!templateOk) Muted(stringResource(R.string.quota_template_missing))
                if (d.catalog.strengthTemplates.isEmpty()) Muted(stringResource(R.string.quota_no_templates))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(selected = template.isEmpty(), onClick = { template = "" }, label = { Text(stringResource(R.string.quota_template_none)) })
                    d.catalog.strengthTemplates.forEach { t -> ChoiceChip(selected = template == t.id, onClick = { template = t.id }, label = { Text(t.name) }) }
                }
            }
            QuotaKind.ENDURANCE -> SectionCard(stringResource(R.string.quota_sport)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(selected = sport.isEmpty(), onClick = { sport = "" }, label = { Text(stringResource(R.string.quota_sport_any)) })
                    listOf("run", "walk", "hike", "bike", "cardio", "other").forEach { s ->
                        ChoiceChip(selected = sport == s, onClick = { sport = s }, label = { Text(sportText(s)) })
                    }
                }
            }
            QuotaKind.OTHER -> Unit
        }
        SectionCard(null) {
            Muted(stringResource(R.string.quota_valid_hint))
            DateField(stringResource(R.string.quota_valid_from), from, { from = it }, optional = true)
            DateField(stringResource(R.string.quota_valid_until), until, { until = it }, optional = true)
            PlanTextField(stringResource(R.string.plan_notes), notes, { notes = it.take(4000) }, singleLine = false)
        }
        Button(
            enabled = valid,
            onClick = {
                val quota = Quota(
                    // A new quota never reuses a key (and so the identity and counts) of one the plan had before.
                    key = existing?.key ?: PlanEdits.newQuotaKey(info.head.state, title, d.quotaKeysEver(planId)),
                    title = title.trim(), kind = kind, timesPerWeek = times,
                    strengthTemplateId = template.takeIf { kind == QuotaKind.STRENGTH && it.isNotEmpty() },
                    sport = sport.takeIf { kind == QuotaKind.ENDURANCE && it.isNotEmpty() },
                    notes = notes.trim().ifEmpty { null },
                    validFrom = from.trim().ifEmpty { null }, validUntil = until.trim().ifEmpty { null },
                )
                // A new quota gets a fresh key if this one was taken or retired meanwhile (PlanStore.editWithKeys).
                vm.putQuota(planId, PlanEdits.putQuota(info.head.state, quota), quota.key) { saved ->
                    if (saved != null) navigator.replaceTop(Route.PlanQuota(planId, saved))
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) { Text(stringResource(R.string.action_save)) }
    }
}
