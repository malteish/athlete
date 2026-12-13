package malteish.athlete.ui.plan

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import malteish.athlete.R
import malteish.athlete.plan.ComparisonLine
import malteish.athlete.plan.DataTable
import malteish.athlete.plan.PlanData
import malteish.athlete.plan.PlanEdits
import malteish.athlete.plan.Session
import malteish.athlete.plan.SessionKind
import malteish.athlete.plan.Step
import malteish.athlete.plan.StepType
import malteish.athlete.plan.TableCsv
import malteish.athlete.plan.toProgram
import malteish.athlete.recording.Announcer
import malteish.athlete.recording.IntervalProgram
import malteish.athlete.recording.Movement
import malteish.athlete.recording.ProgramNode
import malteish.athlete.strength.formatMilli
import malteish.athlete.ui.Muted
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.rememberKeepAboveKeyboard

/** Steps in the compact text form of interval programs, e.g. `walk 300; 4x(run 90; walk 120)`. */
fun stepsText(steps: List<Step>): String =
    Session(key = "x", title = "x", kind = SessionKind.ENDURANCE, localDate = "2000-01-01", steps = steps).toProgram()?.encode().orEmpty()

/**
 * Steps from their text form. Where the structure at a position is unchanged the old step keeps its key and note, so
 * a changed duration is a changed field, not a new object (spec 3.5: keys are identity). Null if the text is invalid.
 */
fun stepsFromText(text: String, old: List<Step>, sessionKey: String, taken: MutableSet<String>): List<Step>? {
    if (text.isBlank()) return emptyList()
    val program = runCatching { IntervalProgram.decode(text.trim()) }.getOrNull() ?: return null
    fun fresh(): String = PlanEdits.uniqueKey("$sessionKey-step", taken).also { taken += it }
    fun convert(nodes: List<ProgramNode>, previous: List<Step>): List<Step> = nodes.mapIndexed { i, node ->
        val before = previous.getOrNull(i)
        when (node) {
            is ProgramNode.Step -> {
                val reuse = before?.takeIf { it.type == StepType.INTERVAL }
                Step(reuse?.key ?: fresh(), StepType.INTERVAL, movement = node.movement.code, durationSeconds = node.durationSeconds, note = reuse?.note)
            }
            is ProgramNode.Repeat -> {
                val reuse = before?.takeIf { it.type == StepType.REPEAT }
                Step(reuse?.key ?: fresh(), StepType.REPEAT, count = node.count, note = reuse?.note, steps = convert(node.steps, reuse?.steps.orEmpty()))
            }
        }
    }
    return convert(program.nodes, old)
}

/** Keys of every step nested in [steps]. */
fun stepKeys(steps: List<Step>): List<String> = steps.flatMap { listOf(it.key) + stepKeys(it.steps) }

@Composable
fun movementName(code: String?): String =
    stringResource(Announcer.movementLabel(Movement.ofCode(code ?: "other") ?: Movement.OTHER))

/** "4 × (90 s Laufen, 120 s Gehen)" and similar, in words. */
@Composable
fun stepsDescription(steps: List<Step>): String {
    val names = Movement.entries.associate { it.code to stringResource(Announcer.movementLabel(it)) }
    return describeSteps(steps) { code -> names[code ?: "other"] ?: names.getValue("other") }
}

private fun describeSteps(steps: List<Step>, name: (String?) -> String): String = steps.joinToString(", ") { s ->
    when (s.type) {
        StepType.INTERVAL -> "${durationText(s.durationSeconds ?: 0)} ${name(s.movement)}"
        StepType.REPEAT -> "${s.count ?: 1} × (${describeSteps(s.steps, name)})"
    }
}

fun durationText(seconds: Int): String = when {
    seconds % 60 == 0 && seconds >= 60 -> "${seconds / 60} min"
    seconds > 60 -> "${seconds / 60} min ${seconds % 60} s"
    else -> "$seconds s"
}

/** "3 × 5 · 60 kg" for a set specification. */
fun setSpecText(sets: Int, reps: Int?, durationSeconds: Int?, distanceMeters: Int?, load: Double?, unit: String?): String = buildList {
    add("$sets × " + listOfNotNull(reps?.toString(), durationSeconds?.let(::durationText), distanceMeters?.let { "$it m" }).joinToString(" "))
    if (load != null) add(formatMilli(Math.round(load * 1000)) + " " + unit.orEmpty())
}.joinToString(" · ")

@Composable
fun sessionContent(session: Session, data: PlanData): String = when {
    session.steps.isNotEmpty() -> stepsDescription(session.steps)
    session.sets.isNotEmpty() -> session.sets.joinToString("; ") { s ->
        data.exerciseName(s.exercise) + " " + setSpecText(s.sets, s.reps, s.durationSeconds, s.distanceMeters, s.load?.value, s.load?.unit)
    }
    else -> ""
}

fun dateText(date: LocalDate): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date)
fun dateText(text: String): String = runCatching { dateText(LocalDate.parse(text)) }.getOrDefault(text)

/** A planned/actual value for display, with its unit. */
fun comparisonValue(line: ComparisonLine, value: Double?): String {
    if (value == null) return "–"
    return when (line.unit) {
        "s" -> durationText(Math.round(value).toInt())
        "m" -> TableCsv.number(value, 0) + " m"
        "sets", "reps" -> TableCsv.number(value, 1)!!
        else -> TableCsv.number(value, 2) + " " + line.unit
    }
}

/** Date chooser (spec 6: moving by date selection). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePickDialog(initial: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = initial.toEpochDay() * DAY_MS)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { state.selectedDateMillis?.let { onPick(LocalDate.ofEpochDay(it / DAY_MS)) } }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) { DatePicker(state) }
}

private const val DAY_MS = 86_400_000L

/** A date as text field (yyyy-MM-dd) with a picker button; [value] is the text, valid or not. */
@Composable
fun DateField(label: String, value: String, onChange: (String) -> Unit, optional: Boolean = false) {
    var picking by remember { mutableStateOf(false) }
    val parsed = runCatching { LocalDate.parse(value.trim()) }.getOrNull()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value, onChange, label = { Text(label) }, singleLine = true,
            isError = parsed == null && !(optional && value.isBlank()),
            supportingText = { Text(stringResource(R.string.plan_date_format)) },
            modifier = Modifier.weight(1f).then(rememberKeepAboveKeyboard(48.dp)),
        )
        TextButton(onClick = { picking = true }) { Text(stringResource(R.string.plan_pick_date)) }
    }
    if (picking) DatePickDialog(parsed ?: LocalDate.now(), onDismiss = { picking = false }) {
        picking = false
        onChange(it.toString())
    }
}

/** A text field on a scrolling screen; kept above the keyboard. */
@Composable
fun PlanTextField(label: String, value: String, onChange: (String) -> Unit, singleLine: Boolean = true, number: Boolean = false, isError: Boolean = false) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = singleLine, isError = isError,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
        modifier = Modifier.fillMaxWidth().then(rememberKeepAboveKeyboard(48.dp)),
    )
}

/** Parses a decimal typed with a comma or a point. */
fun decimal(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

/**
 * The table view of a stage-3 view (spec 3.8): every row as text, readable without a chart, with selectable rows and
 * CSV export of the selection (all rows when nothing is selected). [headers] and [cell] change only what the screen
 * shows (e.g. translated headers and status words); the CSV keeps the table's own headers and values.
 */
@Composable
fun TableCard(
    title: String,
    table: DataTable,
    fileName: String,
    vm: PlanViewModel,
    headers: List<String> = table.columns.map { it.header },
    cell: (row: Int, column: Int, value: String?) -> String = { _, _, v -> v ?: "–" },
) {
    var selected by rememberSaveable(table.view) { mutableStateOf(listOf<Int>()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            val chosen = if (selected.isEmpty()) table else table.select(selected)
            vm.write(uri, {}) { TableCsv.write(chosen) }
        }
    }
    SectionCard(title) {
        Muted(table.timeBase + " · " + table.gaps)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("", Modifier.width(48.dp))
                    headers.forEach { Text(it, Modifier.width(110.dp).padding(end = 8.dp), style = MaterialTheme.typography.labelMedium) }
                }
                table.rows.forEachIndexed { i, row ->
                    Row(
                        Modifier.clickable { selected = if (i in selected) selected - i else selected + i },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = i in selected, onCheckedChange = { selected = if (it) selected + i else selected - i }, modifier = Modifier.width(48.dp))
                        row.forEachIndexed { c, v -> Text(cell(i, c, v), Modifier.width(110.dp).padding(end = 8.dp), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
        if (table.rows.isEmpty()) Muted(stringResource(R.string.plan_table_empty))
        OutlinedButton(onClick = { launcher.launch(fileName) }, modifier = Modifier.fillMaxWidth()) {
            Text(if (selected.isEmpty()) stringResource(R.string.plan_table_export_all, table.rows.size) else stringResource(R.string.plan_table_export_selected, selected.size))
        }
    }
}

/** "2 von 4 geplanten Einheiten erledigt", with the number of paused sessions when there are any (spec 3.4). */
@androidx.compose.runtime.Composable
fun balanceText(b: malteish.athlete.plan.WeeklyBalance): String =
    if (b.paused == 0) androidx.compose.ui.res.stringResource(malteish.athlete.R.string.plan_balance, b.completed, b.planned)
    else androidx.compose.ui.res.stringResource(malteish.athlete.R.string.plan_balance_paused, b.completed, b.planned, b.paused)

@androidx.compose.runtime.Composable
fun statusText(s: malteish.athlete.plan.BalanceStatus): String = androidx.compose.ui.res.stringResource(
    when (s) {
        malteish.athlete.plan.BalanceStatus.COMPLETED -> malteish.athlete.R.string.plan_status_done
        malteish.athlete.plan.BalanceStatus.OPEN -> malteish.athlete.R.string.plan_status_open
        malteish.athlete.plan.BalanceStatus.PAUSED -> malteish.athlete.R.string.plan_status_paused
    },
)
