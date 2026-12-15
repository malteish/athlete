package malteish.athlete.ui.training

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import malteish.athlete.R
import malteish.athlete.training.Benchmark
import malteish.athlete.training.Benchmarks
import malteish.athlete.training.DayRepository
import malteish.athlete.training.Direction
import malteish.athlete.training.Protocol
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.chart.CalendarAxis
import malteish.athlete.ui.chart.ChartPoint
import malteish.athlete.ui.chart.ChartSeries
import malteish.athlete.ui.chart.SeriesStyle
import malteish.athlete.ui.chart.TimeSeriesChart
import malteish.athlete.ui.chart.rememberChartViewport
import malteish.athlete.ui.plan.DateField
import malteish.athlete.ui.plan.PlanTextField
import malteish.athlete.ui.plan.PlanViewModel
import malteish.athlete.ui.plan.dateText
import malteish.athlete.ui.plan.decimal

@HiltViewModel
class BenchmarkViewModel @Inject constructor(private val repo: DayRepository) : ViewModel() {
    val benchmarks: StateFlow<List<Benchmark>?> = repo.observeBenchmarks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun today(): LocalDate = LocalDate.now(ZoneId.systemDefault())

    fun add(name: String, unit: String, direction: Direction, abilities: List<String>, protocol: Protocol, onDone: (String) -> Unit) = viewModelScope.launch {
        onDone(repo.addBenchmark(name, unit, direction, abilities, protocol))
    }

    fun update(b: Benchmark, name: String, abilities: List<String>, archived: Boolean, protocol: Protocol, onDone: () -> Unit) = viewModelScope.launch {
        repo.updateBenchmark(b, name, abilities, archived, protocol)
        onDone()
    }

    fun addResult(b: Benchmark, version: Int, date: LocalDate, value: Double, note: String?) = viewModelScope.launch { repo.addResult(b, version, date, value, note) }

    fun deleteResult(id: String) = viewModelScope.launch { repo.deleteResult(id) }
}

private const val DAY_MS = 86_400_000L

private fun num(locale: Locale, v: Double): String =
    if (v % 1.0 == 0.0) v.toLong().toString() else String.format(locale, "%.2f", v).trimEnd('0').trimEnd(',', '.')

@Composable
private fun directionText(d: Direction): String = stringResource(if (d == Direction.HIGHER) R.string.benchmark_higher else R.string.benchmark_lower)

/** All benchmarks (spec 3.4), archived ones apart. */
@Composable
fun BenchmarksScreen(vm: BenchmarkViewModel, navigator: Navigator) {
    val list by vm.benchmarks.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(stringResource(R.string.benchmarks_intro))
        Button(onClick = { navigator.push(Route.BenchmarkEdit("")) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.benchmarks_new)) }
        val all = list
        if (all == null) Muted("…") else if (all.isEmpty()) Muted(stringResource(R.string.benchmarks_empty))
        for ((archived, group) in all.orEmpty().groupBy { it.archived }.toSortedMap()) {
            SectionCard(stringResource(if (archived) R.string.benchmarks_archived else R.string.benchmarks_active)) {
                group.forEach { b ->
                    val best = Benchmarks.best(b, b.current.number)
                    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { navigator.push(Route.BenchmarkDetail(b.id)) }.padding(vertical = 6.dp)) {
                        Text(b.name, style = MaterialTheme.typography.titleSmall)
                        Muted(
                            stringResource(R.string.benchmark_line, b.current.number, b.resultsOf(b.current.number).size, directionText(b.direction)) +
                                (best?.let { " · " + stringResource(R.string.benchmark_best, num(locale, it.value), b.unit, dateText(it.date)) } ?: ""),
                        )
                    }
                }
            }
        }
    }
}

/** A benchmark with its protocol versions, results and the history of one version at a time. */
@Composable
fun BenchmarkDetailScreen(id: String, vm: BenchmarkViewModel, navigator: Navigator) {
    val list by vm.benchmarks.collectAsStateWithLifecycle()
    val all = list ?: run { Muted("…", Modifier.padding(16.dp)); return }
    val b = all.firstOrNull { it.id == id } ?: run { Muted(stringResource(R.string.benchmark_gone), Modifier.padding(16.dp)); return }
    val locale = LocalConfiguration.current.locales[0]
    var shown by rememberSaveable(id) { mutableStateOf(b.current.number) }
    val version = b.versions.firstOrNull { it.number == shown } ?: b.current
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(b.name) {
            Muted(stringResource(R.string.benchmark_unit_direction, b.unit, directionText(b.direction)))
            if (b.abilities.isNotEmpty()) Muted(stringResource(R.string.benchmark_abilities, b.abilities.joinToString()))
            OutlinedButton(onClick = { navigator.push(Route.BenchmarkEdit(b.id)) }) { Text(stringResource(R.string.benchmark_edit)) }
        }
        if (b.versions.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            b.versions.forEach { v -> ChoiceChip(v.number == version.number, onClick = { shown = v.number }, label = { Text(stringResource(R.string.benchmark_version, v.number)) }) }
        }
        Disclosure(stringResource(R.string.benchmark_protocol, version.number)) {
            val p = version.protocol
            Text(stringResource(R.string.benchmark_setup_value, p.setup))
            p.side?.let { Text(stringResource(R.string.benchmark_side_value, it)) }
            p.equipment?.let { Text(stringResource(R.string.benchmark_equipment_value, it)) }
            Text(stringResource(R.string.benchmark_stop_value, p.stopCondition))
            if (version.number != b.current.number) Muted(stringResource(R.string.benchmark_old_version))
        }
        ResultEntry(b, version.number, vm)
        val history = Benchmarks.history(b, version.number)
        SectionCard(stringResource(R.string.benchmark_history, version.number)) {
            Muted(stringResource(R.string.benchmark_history_hint))
            if (history.size >= 2) HistoryChart(b, version.number)
            if (history.isEmpty()) Muted(stringResource(R.string.benchmark_no_results))
            history.asReversed().forEach { h ->
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { deleting = h.result.id }.padding(vertical = 4.dp)) {
                    Text(
                        dateText(h.result.date) + " · " + num(locale, h.result.value) + " " + b.unit + if (h.bestSoFar) " · " + stringResource(R.string.benchmark_best_so_far) else "",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    h.result.note?.let { Muted(it) }
                }
            }
        }
    }
    deleting?.let { rid ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.benchmark_delete_title)) },
            text = { Text(stringResource(R.string.benchmark_delete_text)) },
            confirmButton = { TextButton(onClick = { vm.deleteResult(rid); deleting = null }) { Text(stringResource(R.string.action_delete_confirm)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun ResultEntry(b: Benchmark, version: Int, vm: BenchmarkViewModel) {
    var date by rememberSaveable(b.id) { mutableStateOf(vm.today().toString()) }
    var value by rememberSaveable(b.id) { mutableStateOf("") }
    var note by rememberSaveable(b.id) { mutableStateOf("") }
    val d = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
    val v = decimal(value)
    SectionCard(stringResource(R.string.benchmark_add_result, version)) {
        DateField(stringResource(R.string.benchmark_date), date, { date = it })
        PlanTextField(stringResource(R.string.benchmark_value, b.unit), value, { value = it.take(12) }, number = true, isError = value.isNotBlank() && v == null)
        PlanTextField(stringResource(R.string.benchmark_note), note, { note = it.take(500) }, singleLine = false)
        Button(enabled = d != null && v != null, onClick = {
            vm.addResult(b, version, d!!, v!!, note)
            value = ""
            note = ""
        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_save)) }
    }
}

@Composable
private fun HistoryChart(b: Benchmark, version: Int) {
    val locale = LocalConfiguration.current.locales[0]
    val zone = remember { ZoneId.systemDefault() }
    val results = remember(b, version) { b.resultsOf(version) }
    val points = remember(results) { results.map { ChartPoint(it.date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(), it.value) } }
    // Several attempts on one day: the chart needs ascending x, so the later attempt is drawn a minute later.
    val sorted = remember(points) { points.mapIndexed { i, p -> p.copy(x = p.x + i * 60_000L) } }
    val series = remember(sorted, b.name) { listOf(ChartSeries(b.name, sorted, maxGapX = 3_650 * DAY_MS, style = SeriesStyle.LINE)) }
    val viewport = rememberChartViewport(sorted.first().x - DAY_MS, sorted.last().x + DAY_MS, 7 * DAY_MS)
    val axis = remember(locale) { CalendarAxis(zone, locale) }
    TimeSeriesChart(
        series = series,
        viewport = viewport,
        xAxis = axis,
        yUnit = b.unit,
        description = stringResource(R.string.benchmark_chart_description, b.name, version, results.size),
        tooltip = { sel ->
            val hit = sel.hit(0) ?: return@TimeSeriesChart emptyList()
            val r = results[hit.pointIndex]
            listOfNotNull(dateText(r.date), num(locale, r.value) + " " + b.unit, r.note)
        },
    )
}

/** New benchmark ([id] empty) or changes to one: a changed protocol becomes a new version. */
@Composable
fun BenchmarkEditScreen(id: String, vm: BenchmarkViewModel, plan: PlanViewModel, navigator: Navigator) {
    val list by vm.benchmarks.collectAsStateWithLifecycle()
    val planData by plan.data.collectAsStateWithLifecycle()
    val all = list ?: run { Muted("…", Modifier.padding(16.dp)); return }
    val b = all.firstOrNull { it.id == id }
    val p0 = b?.current?.protocol
    var name by rememberSaveable(id) { mutableStateOf(b?.name.orEmpty()) }
    var unit by rememberSaveable(id) { mutableStateOf(b?.unit.orEmpty()) }
    var direction by rememberSaveable(id) { mutableStateOf(b?.direction ?: Direction.HIGHER) }
    var abilities by rememberSaveable(id) { mutableStateOf(b?.abilities.orEmpty()) }
    var archived by rememberSaveable(id) { mutableStateOf(b?.archived ?: false) }
    var setup by rememberSaveable(id) { mutableStateOf(p0?.setup.orEmpty()) }
    var side by rememberSaveable(id) { mutableStateOf(p0?.side.orEmpty()) }
    var equipment by rememberSaveable(id) { mutableStateOf(p0?.equipment.orEmpty()) }
    var stop by rememberSaveable(id) { mutableStateOf(p0?.stopCondition.orEmpty()) }
    val protocol = Protocol(setup, side, equipment, stop).normalised()
    val newVersion = b != null && protocol != b.current.protocol

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(stringResource(R.string.benchmark_edit_intro))
        PlanTextField(stringResource(R.string.benchmark_name), name, { name = it.take(120) })
        if (b == null) {
            PlanTextField(stringResource(R.string.benchmark_unit), unit, { unit = it.take(20) })
            Text(stringResource(R.string.benchmark_direction), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Direction.entries.forEach { d -> ChoiceChip(direction == d, onClick = { direction = d }, label = { Text(directionText(d)) }) }
            }
        } else {
            Muted(stringResource(R.string.benchmark_unit_direction_fixed, b.unit, directionText(b.direction)))
        }
        val catalogAbilities = planData?.catalog?.abilities.orEmpty()
        if (catalogAbilities.isNotEmpty()) {
            Text(stringResource(R.string.benchmark_abilities_title), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                catalogAbilities.forEach { a ->
                    ChoiceChip(a.ref in abilities, onClick = { abilities = if (a.ref in abilities) abilities - a.ref else abilities + a.ref }, label = { Text(a.name) })
                }
            }
        }
        Text(stringResource(R.string.benchmark_protocol_title), style = MaterialTheme.typography.titleSmall)
        PlanTextField(stringResource(R.string.benchmark_setup), setup, { setup = it.take(1_000) }, singleLine = false)
        PlanTextField(stringResource(R.string.benchmark_side), side, { side = it.take(100) })
        PlanTextField(stringResource(R.string.benchmark_equipment), equipment, { equipment = it.take(300) })
        PlanTextField(stringResource(R.string.benchmark_stop), stop, { stop = it.take(500) }, singleLine = false)
        if (newVersion) Muted(stringResource(R.string.benchmark_new_version, b!!.versions.maxOf { it.number } + 1))
        if (b != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(!archived, onClick = { archived = false }, label = { Text(stringResource(R.string.benchmarks_active)) })
            ChoiceChip(archived, onClick = { archived = true }, label = { Text(stringResource(R.string.benchmarks_archived)) })
        }
        val valid = name.isNotBlank() && unit.isNotBlank() && protocol.complete
        Button(enabled = valid, onClick = {
            if (b == null) vm.add(name, unit, direction, abilities, protocol) { newId -> navigator.replaceTop(Route.BenchmarkDetail(newId)) }
            else vm.update(b, name, abilities, archived, protocol) { navigator.back() }
        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_save)) }
        if (!valid) Muted(stringResource(R.string.benchmark_needed))
        OutlinedButton(onClick = { navigator.back() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_cancel)) }
    }
}
