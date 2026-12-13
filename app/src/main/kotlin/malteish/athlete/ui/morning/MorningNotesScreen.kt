package malteish.athlete.ui.morning

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.ZoneId
import malteish.athlete.R
import malteish.athlete.morning.Usability
import malteish.athlete.ui.HIDDEN
import malteish.athlete.ui.LocalHrvHidden
import malteish.athlete.ui.Muted
import malteish.athlete.ui.plan.PlanViewModel
import malteish.athlete.ui.plan.TableCard

/**
 * Measurements beside their notes (spec 3.11): each attempt with validity, figures, baseline position, the note and the
 * feeling rating, as a table with CSV export. While values are hidden on screen their cells show a dash; the export
 * always holds every value.
 */
@Composable
fun MorningNotesScreen(vm: MorningViewModel, plan: PlanViewModel) {
    val list by vm.list.collectAsStateWithLifecycle()
    val hidden = LocalHrvHidden.current
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Muted(stringResource(R.string.compare_intro))
        val rows = list
        if (rows == null) {
            Muted("…")
            return@Column
        }
        val zone = remember { ZoneId.systemDefault() }
        val table = remember(rows) { NotesComparison.table(rows, LocalDate.now(zone), zone) }
        val ordered = remember(rows) { rows.sortedBy { it.startUtcMs } } // the table's row order
        val res = LocalResources.current
        val headers = NotesComparison.columns.map { stringResource(columnLabel(it.name)) }
        TableCard(
            stringResource(R.string.compare_table), table, "morning-notes.csv", plan,
            headers = headers,
            cell = { r, c, v ->
                val name = NotesComparison.columns[c].name
                when {
                    v == null -> "–"
                    hidden && name in NotesComparison.valueColumns -> HIDDEN
                    else -> displayValue(res, name, v, ordered.getOrNull(r)?.noContactCount)
                }
            },
        )
        Muted(stringResource(R.string.compare_legend))
    }
}

private fun columnLabel(name: String): Int = when (name) {
    "local_date" -> R.string.compare_col_date
    "start_time" -> R.string.compare_col_time
    "protocol" -> R.string.compare_col_protocol
    "validity" -> R.string.compare_col_validity
    "counted_for_baseline" -> R.string.compare_col_counted
    "resting_hr" -> R.string.compare_col_resting
    "rmssd" -> R.string.compare_col_rmssd
    "ln_rmssd" -> R.string.compare_col_ln
    "baseline_position" -> R.string.compare_col_position
    "note" -> R.string.morning_note
    else -> R.string.compare_col_feeling
}

/** Status codes of the CSV in the app's language; dates, numbers and notes unchanged. */
private fun displayValue(res: android.content.res.Resources, column: String, value: String, noContactCount: Int?): String = when (column) {
    "validity" -> {
        val u = Usability.of(value.uppercase(), noContactCount)
        if (u.valid) res.getString(R.string.morning_usable) else res.getString(shortReason(u.reason))
    }
    "feeling" -> feelingText(res, value.toIntOrNull())
    "counted_for_baseline" -> res.getString(if (value == "true") R.string.compare_yes else R.string.compare_no)
    "baseline_position" -> res.getString(
        when (value) {
            "below" -> R.string.compare_position_below
            "within" -> R.string.compare_position_within
            "above" -> R.string.compare_position_above
            else -> R.string.compare_position_not_enough
        },
    )
    else -> value
}
