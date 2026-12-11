package malteish.athlete.ui.plan

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import malteish.athlete.R
import malteish.athlete.plan.ApplyResult
import malteish.athlete.plan.Change
import malteish.athlete.plan.ChangeClass
import malteish.athlete.plan.ChangeType
import malteish.athlete.plan.Choice
import malteish.athlete.plan.ImportPreview
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard

/**
 * Plan import (spec 3.5): pick a file, see a preview ordered by training day with base, local and incoming value per
 * field, decide conflicts (nothing preselected), then take everything over at once or nothing.
 */
@Composable
fun PlanImportScreen(vm: PlanViewModel, navigator: Navigator) {
    val state by vm.import.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { onDispose { vm.clearImport() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importFrom(uri) }
    val saveErrors = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val report = (vm.import.value as? PlanImportUi.Rejected)?.report
        if (uri != null && report != null) vm.write(uri, {}) { report }
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (val s = state) {
            PlanImportUi.Idle -> SectionCard(stringResource(R.string.plan_import)) {
                Muted(stringResource(R.string.plan_import_hint))
                Button(onClick = { picker.launch(arrayOf("application/json", "text/plain", "*/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.plan_import_pick))
                }
            }
            PlanImportUi.Working -> Muted(stringResource(R.string.plan_loading))
            is PlanImportUi.Failed -> SectionCard(stringResource(R.string.plan_import)) {
                Text(stringResource(R.string.plan_import_failed, s.message.orEmpty()), color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { vm.clearImport() }) { Text(stringResource(R.string.plan_import_again)) }
            }
            is PlanImportUi.Rejected -> SectionCard(stringResource(R.string.plan_import_rejected, s.errors.size)) {
                Muted(stringResource(R.string.plan_import_rejected_hint))
                s.errors.take(30).forEach { e ->
                    Text("${e.code} · ${e.path.ifEmpty { "/" }}", style = MaterialTheme.typography.titleSmall)
                    Muted(e.message)
                    e.allowed?.takeIf { it.isNotEmpty() }?.let { Muted(stringResource(R.string.plan_import_allowed, it.take(8).joinToString())) }
                }
                OutlinedButton(onClick = { saveErrors.launch("plan-errors.json") }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plan_import_save_errors)) }
                OutlinedButton(onClick = { vm.clearImport() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plan_import_again)) }
            }
            is PlanImportUi.Done -> SectionCard(stringResource(R.string.plan_import)) {
                Text(
                    stringResource(
                        when (s.result) {
                            is ApplyResult.Applied -> R.string.plan_import_done
                            ApplyResult.NoChange -> R.string.plan_import_nochange
                            ApplyResult.Stale -> R.string.plan_edit_stale
                            else -> R.string.plan_import_not_done
                        },
                    ),
                )
                (s.result as? ApplyResult.Applied)?.let { a ->
                    Muted(stringResource(R.string.plan_import_revision, a.revision.id))
                    Button(onClick = { navigator.replaceTop(Route.PlanDetail(a.revision.planId)) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.plan_open))
                    }
                }
                OutlinedButton(onClick = { vm.clearImport() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plan_import_again)) }
            }
            is PlanImportUi.Preview -> PreviewContent(s.preview, vm, navigator)
        }
    }
}

@Composable
private fun PreviewContent(p: ImportPreview, vm: PlanViewModel, navigator: Navigator) {
    val choices = remember(p.documentIdentity) { mutableStateMapOf<String, Choice>() }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.export(p.planId, uri) {}
    }
    SectionCard(stringResource(R.string.plan_import_preview, p.planId)) {
        when {
            p.alreadyApplied -> Text(stringResource(R.string.plan_import_already))
            p.firstImport -> Muted(stringResource(R.string.plan_import_first))
            else -> Muted(stringResource(R.string.plan_import_base, p.baseRevision ?: "null", p.headRevision ?: "–"))
        }
        if (p.freshExportNeeded) {
            Text(stringResource(R.string.plan_import_unknown_base), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { exporter.launch("${p.planId}.plan.json") }) { Text(stringResource(R.string.plan_export)) }
        }
        if (!p.alreadyApplied && p.changes.isEmpty()) Muted(stringResource(R.string.plan_import_no_changes))
        p.consequences.forEach { c -> Text(c.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    }
    for (day in p.days) {
        SectionCard(day.day?.let { dateText(it) } ?: stringResource(R.string.plan_import_no_day)) {
            day.changes.forEach { c ->
                ChangeView(c, choices[c.id]) { choices[c.id] = it }
                HorizontalDivider()
            }
        }
    }
    if (p.keptLocal.isNotEmpty()) SectionCard(stringResource(R.string.plan_import_kept)) {
        p.keptLocal.forEach { c -> Muted("${changeTitle(c)}: ${value(c.local)}") }
    }
    if (!p.alreadyApplied) {
        val open = p.undecided.count { it.id !in choices }
        if (open > 0) Muted(stringResource(R.string.plan_import_undecided, open))
        Button(enabled = open == 0, onClick = { vm.applyImport(p, choices.toMap()) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.plan_import_apply))
        }
    }
    OutlinedButton(onClick = { vm.clearImport(); navigator.back() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_cancel)) }
}

private fun changeTitle(c: Change): String = buildString {
    append(c.entity.kind.id).append(' ').append(c.entity.key)
    if (c.field != null) append(" · ").append(c.field)
}

/** Short text of a value in the preview; objects are summarised. */
private fun value(e: JsonElement?): String = when (e) {
    null -> "–"
    is JsonPrimitive -> e.content
    is JsonObject -> (e["title"] as? JsonPrimitive)?.content ?: (e["name"] as? JsonPrimitive)?.content ?: e.toString().take(120)
    else -> e.toString().take(120)
}

@Composable
private fun ChangeView(c: Change, choice: Choice?, onChoose: (Choice) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val what = when (c.type) {
            ChangeType.SET_FIELD -> R.string.change_field
            ChangeType.CREATE -> R.string.change_create
            ChangeType.ARCHIVE -> R.string.change_archive
        }
        Text(stringResource(what) + ": " + changeTitle(c), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(classText(c.cls)), style = MaterialTheme.typography.labelLarge)
        if (c.completedSession) Muted(stringResource(R.string.change_completed))
        Muted(stringResource(R.string.change_values, value(c.base), value(c.local), value(c.incoming)))
        c.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (c.cls == ChangeClass.CONFLICT || c.cls == ChangeClass.UNCONFIRMED || c.cls == ChangeClass.PROPOSED) {
            val effective = choice ?: if (c.cls == ChangeClass.PROPOSED) Choice.INCOMING else null
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = effective == Choice.INCOMING, onClick = { onChoose(Choice.INCOMING) }, label = { Text(stringResource(R.string.change_take_incoming)) })
                FilterChip(selected = effective == Choice.LOCAL, onClick = { onChoose(Choice.LOCAL) }, label = { Text(stringResource(R.string.change_keep_local)) })
            }
        }
    }
}

private fun classText(cls: ChangeClass): Int = when (cls) {
    ChangeClass.PROPOSED -> R.string.class_proposed
    ChangeClass.MERGED -> R.string.class_merged
    ChangeClass.CONFLICT -> R.string.class_conflict
    ChangeClass.UNCONFIRMED -> R.string.class_unconfirmed
    ChangeClass.LOCAL_KEPT -> R.string.class_local
}
