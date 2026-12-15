package malteish.athlete.ui.training

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.LocalDate
import java.util.Locale
import malteish.athlete.R
import malteish.athlete.plan.DataTable
import malteish.athlete.plan.KIND_ENDURANCE
import malteish.athlete.plan.TableColumn
import malteish.athlete.plan.TableCsv
import malteish.athlete.training.DayKind
import malteish.athlete.training.LoadAverages
import malteish.athlete.training.LoadItem
import malteish.athlete.training.LoadParams
import malteish.athlete.training.LoadSettings
import malteish.athlete.training.SubjectiveLoads
import malteish.athlete.training.TrimpCoefficients
import malteish.athlete.training.TrimpResult
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.MetricRow
import malteish.athlete.ui.Muted
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.plan.DateField
import malteish.athlete.ui.plan.PlanTextField
import malteish.athlete.ui.plan.PlanViewModel
import malteish.athlete.ui.plan.TableCard
import malteish.athlete.ui.plan.dateText

private enum class Series { SUBJECTIVE, TRIMP }

/** Days shown in the list and table. */
private const val SHOWN_DAYS = 42L

@Composable
private fun kindText(k: DayKind): String = stringResource(
    when (k) {
        DayKind.LOAD -> R.string.load_kind_load
        DayKind.REST -> R.string.load_kind_rest
        DayKind.INCOMPLETE -> R.string.load_kind_incomplete
        DayKind.NO_ENTRY -> R.string.load_kind_none
    },
)

private fun f(locale: Locale, v: Double, decimals: Int) = String.format(locale, "%.${decimals}f", v)

/** Load over time (spec 3.9 "Last"): one series at a time, its short and long average, rest days, settings. */
@Composable
fun LoadScreen(vm: TrainingViewModel, plan: PlanViewModel = viewModel()) {
    val acts by vm.activities.collectAsStateWithLifecycle()
    val restDays by vm.restDays.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val sets by vm.zoneSets.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val s = settings ?: LoadSettings()
    var chosen by rememberSaveable { mutableStateOf(Series.SUBJECTIVE) }
    val series = if (s.trimp == null) Series.SUBJECTIVE else chosen
    val today = vm.today()
    var trimp by remember(acts, sets, settings, today) { mutableStateOf<Map<String, TrimpResult>?>(null) }
    LaunchedEffect(acts, sets, settings, today, series) {
        val a = acts
        val z = sets
        if (series == Series.TRIMP && trimp == null && a != null && z != null && settings != null) {
            trimp = vm.computeTrimp(a, z, s, today)
        }
    }

    // Subjective load covers both kinds (a finished strength workout over its start-to-end time); TRIMP only endurance.
    val items = acts.orEmpty().filter { if (it.kind == KIND_ENDURANCE) true else series == Series.SUBJECTIVE && it.finished }.map { a ->
        val load = when (series) {
            Series.SUBJECTIVE -> a.loadDurationMs?.let { SubjectiveLoads.of(a.rpe, it, a.rpeRatedUtcMs) }?.au
            Series.TRIMP -> (trimp?.get(a.id) as? TrimpResult.Ok)?.trimp
        }
        LoadItem(a.localDate, load)
    }
    val loading = acts == null || restDays == null || (series == Series.TRIMP && trimp == null)
    val days = if (loading) emptyList() else LoadAverages.daily(items, restDays.orEmpty(), today, s.shortDays, s.longDays)
    val shown = days.filter { !it.date.isBefore(today.minusDays(SHOWN_DAYS - 1)) }.reversed()

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(series == Series.SUBJECTIVE, onClick = { chosen = Series.SUBJECTIVE }, label = { Text(stringResource(R.string.load_subjective)) })
            if (s.trimp != null) ChoiceChip(series == Series.TRIMP, onClick = { chosen = Series.TRIMP }, label = { Text(stringResource(R.string.load_trimp)) })
        }
        SectionCard(stringResource(R.string.load_averages)) {
            val last = days.lastOrNull()
            if (loading) {
                Muted("…")
            } else if (last == null) {
                Muted(stringResource(R.string.load_empty))
            } else {
                val explain = stringResource(R.string.explain_load_average, LoadParams.VERSION)
                MetricRow(
                    stringResource(R.string.load_short, s.shortDays), f(locale, last.short, 1),
                    stringResource(R.string.load_coverage, f(locale, last.shortCoverage * 100, 0), s.shortDays), explain,
                )
                MetricRow(
                    stringResource(R.string.load_long, s.longDays), f(locale, last.long, 1),
                    stringResource(R.string.load_coverage, f(locale, last.longCoverage * 100, 0), s.longDays), explain,
                )
                MetricRow(stringResource(R.string.load_difference), f(locale, last.difference, 1), stringResource(R.string.origin_calculated), stringResource(R.string.explain_load_difference))
            }
        }
        Disclosure(stringResource(R.string.ux_load_help), icon = R.drawable.ic_book) {
            Muted(stringResource(R.string.load_intro))
            Muted(stringResource(R.string.load_strength_missing))
        }
        Disclosure(stringResource(R.string.load_days)) {
            shown.forEach { d ->
                Text(dateText(d.date) + " · " + kindText(d.kind), style = MaterialTheme.typography.titleSmall)
                Muted(stringResource(R.string.load_day_line, if (d.kind == DayKind.NO_ENTRY) "–" else f(locale, d.load, 0), f(locale, d.short, 1), f(locale, d.long, 1)))
            }
            if (shown.isEmpty() && !loading) Muted(stringResource(R.string.load_empty))
        }
        RestDayCard(vm, restDays.orEmpty(), today)
        SettingsCard(vm, s)
        val table = DataTable(
            "load",
            listOf(TableColumn("date"), TableColumn("day_kind"), TableColumn("load", if (series == Series.TRIMP) "TRIMP" else "AU"), TableColumn("short_average"), TableColumn("long_average"), TableColumn("short_coverage", "%"), TableColumn("long_coverage", "%")),
            shown.map { d ->
                listOf(
                    d.date.toString(), d.kind.name.lowercase(), if (d.kind == DayKind.NO_ENTRY) null else TableCsv.number(d.load, 1),
                    TableCsv.number(d.short, 2), TableCsv.number(d.long, 2), TableCsv.number(d.shortCoverage * 100, 0), TableCsv.number(d.longCoverage * 100, 0),
                )
            },
            timeBase = "local training date of each session",
            filter = "series ${series.name.lowercase()}, short ${s.shortDays} d, long ${s.longDays} d, last $SHOWN_DAYS days; exponential averages, start value 0",
            gaps = "a day without entry has an empty load cell and enters the averages as 0; coverage counts load and rest days only",
        )
        TableCard(stringResource(R.string.plan_table), table, "load.csv", plan)
    }
}

@Composable
private fun RestDayCard(vm: TrainingViewModel, restDays: Set<LocalDate>, today: LocalDate) {
    var date by rememberSaveable { mutableStateOf(today.toString()) }
    val parsed = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
    Disclosure(stringResource(R.string.rest_days)) {
        Muted(stringResource(R.string.rest_days_hint))
        DateField(stringResource(R.string.rest_day_date), date, { date = it })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val isRest = parsed != null && parsed in restDays
            OutlinedButton(enabled = parsed != null && !isRest, onClick = { parsed?.let { vm.setRestDay(it, true) } }) { Text(stringResource(R.string.rest_day_confirm)) }
            OutlinedButton(enabled = isRest, onClick = { parsed?.let { vm.setRestDay(it, false) } }) { Text(stringResource(R.string.rest_day_remove)) }
        }
        val recent = restDays.filter { !it.isBefore(today.minusDays(SHOWN_DAYS)) }.sortedDescending()
        if (recent.isNotEmpty()) Muted(recent.joinToString(", ") { dateText(it) })
    }
}

@Composable
private fun SettingsCard(vm: TrainingViewModel, s: LoadSettings) {
    var short by rememberSaveable(s) { mutableStateOf(s.shortDays.toString()) }
    var long by rememberSaveable(s) { mutableStateOf(s.longDays.toString()) }
    var trimp by rememberSaveable(s) { mutableStateOf(s.trimp) }
    val shortDays = short.trim().toIntOrNull()?.takeIf { it in LoadParams.DAYS_RANGE }
    val longDays = long.trim().toIntOrNull()?.takeIf { it in LoadParams.DAYS_RANGE }
    Disclosure(stringResource(R.string.load_settings)) {
        Muted(stringResource(R.string.load_settings_hint, LoadParams.SHORT_DAYS, LoadParams.LONG_DAYS, LoadParams.DAYS_RANGE.first, LoadParams.DAYS_RANGE.last))
        PlanTextField(stringResource(R.string.load_short_days), short, { short = it.take(2) }, number = true, isError = shortDays == null)
        PlanTextField(stringResource(R.string.load_long_days), long, { long = it.take(2) }, number = true, isError = longDays == null || (shortDays != null && longDays <= shortDays))
        Text(stringResource(R.string.load_trimp), style = MaterialTheme.typography.titleSmall)
        Muted(stringResource(R.string.load_trimp_hint))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(trimp == null, onClick = { trimp = null }, label = { Text(stringResource(R.string.load_trimp_off)) })
            ChoiceChip(trimp == TrimpCoefficients.MEN, onClick = { trimp = TrimpCoefficients.MEN }, label = { Text(stringResource(R.string.load_trimp_men)) })
            ChoiceChip(trimp == TrimpCoefficients.WOMEN, onClick = { trimp = TrimpCoefficients.WOMEN }, label = { Text(stringResource(R.string.load_trimp_women)) })
        }
        Button(
            enabled = shortDays != null && longDays != null && longDays > shortDays,
            onClick = { vm.saveSettings(LoadSettings(shortDays!!, longDays!!, trimp)) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.action_save)) }
    }
}
