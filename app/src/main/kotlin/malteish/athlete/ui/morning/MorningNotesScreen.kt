package malteish.athlete.ui.morning

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.ZoneId
import malteish.athlete.R
import malteish.athlete.morning.BlindOutcome
import malteish.athlete.ui.BlindPlaceholder
import malteish.athlete.ui.HrvValues
import malteish.athlete.ui.LocalHrvHidden
import malteish.athlete.ui.Muted
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.plan.PlanViewModel
import malteish.athlete.ui.plan.TableCard

/**
 * Measurements beside their notes (spec 3.11 "Blindmodus"): after a blind period, each attempt with validity,
 * figures, baseline position and the note as written blind and any later edit, as a table with CSV export.
 * While values are hidden only the placeholder and the export (with a warning) are offered.
 */
@Composable
fun MorningNotesScreen(vm: MorningViewModel, plan: PlanViewModel) {
    val list by vm.list.collectAsStateWithLifecycle()
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Muted(stringResource(R.string.blind_compare_intro))
        if (LocalHrvHidden.current) {
            SectionCard(null) {
                BlindPlaceholder()
                BlindExportButton(vm)
            }
            return@Column
        }
        val rows = list
        if (rows == null) {
            Muted("…")
            return@Column
        }
        val zone = remember { ZoneId.systemDefault() }
        val table = remember(rows) { BlindComparison.table(rows, LocalDate.now(zone), zone) }
        val ordered = remember(rows) { rows.sortedBy { it.startUtcMs } } // the table's row order
        val res = LocalResources.current
        val headers = BlindComparison.columns.map { stringResource(columnLabel(it.name)) }
        HrvValues {
            TableCard(
                stringResource(R.string.blind_compare_table), table, "morning-notes.csv", plan,
                headers = headers,
                cell = { r, c, v -> v?.let { displayValue(res, BlindComparison.columns[c].name, it, ordered.getOrNull(r)?.noContactCount) } ?: "–" },
            )
        }
        Muted(stringResource(R.string.blind_compare_legend))
    }
}

/**
 * Export of the comparison while values are hidden: the file holds every figure, so it asks first. Opening the file
 * shows the values; that is said before it is written.
 */
@Composable
fun BlindExportButton(vm: MorningViewModel) {
    var warn by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) vm.exportComparison(uri)
    }
    OutlinedButton(onClick = { warn = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.blind_export)) }
    if (warn) {
        AlertDialog(
            onDismissRequest = { warn = false },
            title = { Text(stringResource(R.string.blind_export_title)) },
            text = { Text(stringResource(R.string.blind_export_text)) },
            confirmButton = {
                TextButton(onClick = {
                    warn = false
                    launcher.launch("morning-notes.csv")
                }) { Text(stringResource(R.string.blind_export_confirm)) }
            },
            dismissButton = { TextButton(onClick = { warn = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private fun columnLabel(name: String): Int = when (name) {
    "local_date" -> R.string.blind_col_date
    "start_time" -> R.string.blind_col_time
    "protocol" -> R.string.blind_col_protocol
    "validity" -> R.string.blind_col_validity
    "counted_for_baseline" -> R.string.blind_col_counted
    "resting_hr" -> R.string.blind_col_resting
    "rmssd" -> R.string.blind_col_rmssd
    "ln_rmssd" -> R.string.blind_col_ln
    "baseline_position" -> R.string.blind_col_position
    "taken_blind" -> R.string.blind_col_blind
    "note_written_blind" -> R.string.blind_col_note_blind
    "note_written_blind_at" -> R.string.blind_col_note_blind_at
    "note_later" -> R.string.blind_col_note_later
    else -> R.string.blind_col_note_later_at
}

/** Status codes of the CSV in the app's language; dates, numbers and notes unchanged. */
private fun displayValue(res: android.content.res.Resources, column: String, value: String, noContactCount: Int?): String = when (column) {
    "validity" -> {
        val o = BlindOutcome.of(value.uppercase(), noContactCount)
        if (o.valid) res.getString(R.string.blind_valid) else res.getString(blindShortReason(o.reason))
    }
    "counted_for_baseline", "taken_blind" -> res.getString(if (value == "true") R.string.blind_yes else R.string.blind_no)
    "baseline_position" -> res.getString(
        when (value) {
            "below" -> R.string.blind_position_below
            "within" -> R.string.blind_position_within
            "above" -> R.string.blind_position_above
            else -> R.string.blind_position_not_enough
        },
    )
    else -> value
}
