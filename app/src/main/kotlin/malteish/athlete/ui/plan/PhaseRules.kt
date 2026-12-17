package malteish.athlete.ui.plan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import kotlinx.serialization.json.Json
import malteish.athlete.R
import malteish.athlete.plan.BenchmarkRule
import malteish.athlete.plan.Criterion
import malteish.athlete.plan.PlanEdits
import malteish.athlete.training.Benchmark
import malteish.athlete.training.BenchmarkResult
import malteish.athlete.training.Direction
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Muted

/** Evaluate on read. A new protocol never inherits the old protocol's results. */
internal fun BenchmarkRule.bestResult(benchmarks: List<Benchmark>): BenchmarkResult? {
    val b = benchmarks.firstOrNull { it.id == benchmarkId } ?: return null
    if (b.versions.none { it.number == version }) return null
    val attempts = b.resultsOf(version)
    return if (atLeast) attempts.maxByOrNull { it.value } else attempts.minByOrNull { it.value }
}

private fun number(v: Double) = BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()

@Composable
internal fun CriterionLine(c: Criterion, benchmarks: List<Benchmark>) {
    val rule = c.rule
    if (rule == null) {
        Muted((if (c.done) "☑ " else "☐ ") + c.text)
        return
    }
    val b = benchmarks.firstOrNull { it.id == rule.benchmarkId }
    val result = rule.bestResult(benchmarks)
    val symbol = if (rule.atLeast) "≥" else "≤"
    val checked = result != null && rule.metBy(result.value)
    val label = if (checked) R.string.phase_met else R.string.phase_pending
    Text(stringResource(label) + " · " + c.text)
    Muted(listOfNotNull(b?.name, "v${rule.version}", "$symbol ${number(rule.target)}", b?.unit).joinToString(" "))
    when {
        b == null || b.versions.none { it.number == rule.version } -> Muted(stringResource(R.string.phase_missing))
        result == null -> Muted(stringResource(R.string.phase_no_results))
        else -> Muted(stringResource(R.string.phase_best, number(result.value), b.unit, dateText(result.date)))
    }
}

/** Keep stable keys across edits, including manual and automatic conditions with the same label. */
internal fun criteria(text: String, old: List<Criterion>, prefix: String, automatic: List<Criterion>): List<Criterion> {
    val remaining = old.filter { it.rule == null }.toMutableList()
    val taken = (old + automatic).mapTo(mutableSetOf()) { it.key }
    val manual = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && it != "x" }.mapIndexed { i, line ->
        val label = line.removePrefix("x ").trim()
        val previous = remaining.firstOrNull { it.text == label }?.also { remaining.remove(it) }
        val key = previous?.key ?: PlanEdits.uniqueKey("$prefix-${i + 1}", taken).also { taken += it }
        Criterion(key, label, line.startsWith("x "))
    }.toList()
    // Keep an imported interleaved list in its original order when only checkmarks changed.
    if (manual.map { it.key } == old.filter { it.rule == null }.map { it.key } &&
        automatic == old.filter { it.rule != null }
    ) {
        val byKey = manual.associateBy { it.key }
        return old.map { byKey[it.key] ?: it }
    }
    return manual + automatic
}

internal fun ruleList(old: List<Criterion>) = Json.encodeToString(old.filter { it.rule != null })

@Composable
internal fun RuleEditor(
    old: List<Criterion>,
    encoded: String,
    adding: Boolean,
    onAdding: (Boolean) -> Unit,
    benchmarks: List<Benchmark>,
    onChange: (String) -> Unit,
) {
    val rules = Json.decodeFromString<List<Criterion>>(encoded)
    rules.forEach { criterion ->
        CriterionLine(criterion, benchmarks)
        TextButton(onClick = { onChange(ruleList(rules - criterion)) }) { Text(stringResource(R.string.phase_remove_rule)) }
    }
    val options = benchmarks.filterNot { it.archived }
    if (!adding) {
        OutlinedButton(onClick = { onAdding(true) }) { Text(stringResource(R.string.phase_add_rule)) }
        return
    }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var version by rememberSaveable { mutableStateOf<Int?>(null) }
    var target by rememberSaveable { mutableStateOf("") }
    var atLeast by rememberSaveable { mutableStateOf(true) }
    val b = options.firstOrNull { it.id == selected }
    Muted(stringResource(if (options.isEmpty()) R.string.phase_need_benchmark else R.string.phase_rule_help))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { item ->
            ChoiceChip(item == b, {
                selected = item.id
                version = item.current.number
                atLeast = item.direction == Direction.HIGHER
                target = ""
            }, { Text(item.name) })
        }
    }
    if (b != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            b.versions.forEach { v ->
                ChoiceChip(v.number == version, { version = v.number }, { Text("v${v.number}") })
            }
        }
        b.versions.find { it.number == version }?.let { Muted(it.protocol.setup) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ChoiceChip(atLeast, { atLeast = true }, { Text(stringResource(R.string.phase_at_least)) })
            ChoiceChip(!atLeast, { atLeast = false }, { Text(stringResource(R.string.phase_at_most)) })
        }
        val value = decimal(target)
        PlanTextField(stringResource(R.string.phase_target, b.unit), target, { target = it.take(24) }, number = true, isError = target.isNotBlank() && value == null)
        OutlinedButton(enabled = value != null && b.versions.any { it.number == version }, onClick = {
            val rule = BenchmarkRule(b.id, version!!, atLeast, value!!)
            val key = PlanEdits.uniqueKey("benchmark", (rules + old).mapTo(mutableSetOf()) { it.key })
            onChange(ruleList(rules + Criterion(key, b.name, rule = rule)))
            onAdding(false)
        }) { Text(stringResource(R.string.phase_apply_rule)) }
    }
    TextButton(onClick = { onAdding(false) }) { Text(stringResource(R.string.action_cancel)) }
}
