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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.ZoneId
import malteish.athlete.R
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
        HrvValues {
            TableCard(stringResource(R.string.blind_compare_table), table, "morning-notes.csv", plan)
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
