package malteish.athlete.ui.training

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import java.time.ZoneId
import java.util.Locale
import malteish.athlete.R
import malteish.athlete.plan.Activity
import malteish.athlete.plan.DataTable
import malteish.athlete.plan.KIND_ENDURANCE
import malteish.athlete.plan.TableColumn
import malteish.athlete.plan.TableCsv
import malteish.athlete.recording.Sport
import malteish.athlete.training.BlockOutcome
import malteish.athlete.training.HrBand
import malteish.athlete.training.SimilarHrParams
import malteish.athlete.training.SimilarHrProblem
import malteish.athlete.training.SimilarHrResult
import malteish.athlete.ui.Format
import malteish.athlete.ui.Muted
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.chart.CalendarAxis
import malteish.athlete.ui.chart.ChartPoint
import malteish.athlete.ui.chart.ChartSeries
import malteish.athlete.ui.chart.SeriesStyle
import malteish.athlete.ui.chart.TimeSeriesChart
import malteish.athlete.ui.chart.rememberChartViewport
import malteish.athlete.ui.plan.PlanTextField
import malteish.athlete.ui.plan.PlanViewModel
import malteish.athlete.ui.plan.TableCard
import malteish.athlete.ui.plan.dateText

private const val DAY_MS = 86_400_000L

/**
 * Speed at similar heart rate across sessions (spec 3.9; docs/methods/speed-at-similar-hr.md): one chosen heart-rate
 * band, one value per outdoor session from its one-minute blocks inside the band. Grade, wind, heat and surface are
 * not accounted for; the screen says so.
 */
@Composable
fun SimilarHrScreen(vm: TrainingViewModel, plan: PlanViewModel) {
    val locale = LocalConfiguration.current.locales[0]
    val acts by vm.activities.collectAsStateWithLifecycle()
    val usable = acts.orEmpty().filter { it.kind == KIND_ENDURANCE && it.outdoor == true && it.finished && !it.manual && it.sport != null }
    val sports = Sport.entries.filter { s -> usable.any { it.sport == s } }
    var sportName by rememberSaveable { mutableStateOf<String?>(null) }
    val sport = sportName?.let { n -> sports.firstOrNull { it.name == n } } ?: sports.firstOrNull()
    // Default centre: the median of the sessions' average heart rates, rounded to 5 bpm.
    val defaultCentre = remember(usable, sport) {
        val hrs = usable.filter { it.sport == sport }.mapNotNull { it.avgHr }.sorted()
        if (hrs.isEmpty()) 140 else {
            val median = (hrs[(hrs.size - 1) / 2] + hrs[hrs.size / 2]) / 2
            (Math.round(median / 5.0) * 5).toInt().coerceIn(SimilarHrParams.CENTRE_RANGE)
        }
    }
    var centreText by rememberSaveable(sport) { mutableStateOf("") }
    val typed = centreText.trim().toIntOrNull()
    val centre = typed?.takeIf { it in SimilarHrParams.CENTRE_RANGE } ?: defaultCentre
    val band = HrBand.around(centre)
    var results by remember { mutableStateOf<List<Pair<Activity, SimilarHrResult>>?>(null) }
    LaunchedEffect(acts, sport, band) {
        results = null
        val a = acts ?: return@LaunchedEffect
        results = if (sport == null) emptyList() else vm.computeSimilarHr(a, sport, band)
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(stringResource(R.string.similar_intro))
        if (acts != null && sports.isEmpty()) {
            Muted(stringResource(R.string.similar_no_sessions))
            return@Column
        }
        SectionCard(stringResource(R.string.similar_choice)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                sports.forEach { s -> FilterChip(s == sport, onClick = { sportName = s.name }, label = { Text(stringResource(Format.sportLabel(s))) }) }
            }
            PlanTextField(stringResource(R.string.similar_centre), centreText, { centreText = it.filter(Char::isDigit).take(3) }, number = true, isError = centreText.isNotBlank() && (typed == null || typed !in SimilarHrParams.CENTRE_RANGE))
            Muted(stringResource(R.string.similar_band, band.lowBpm, band.highBpm, SimilarHrParams.HALF_WIDTH_BPM))
        }
        val list = results
        if (list == null) {
            Muted("…")
            return@Column
        }
        val ok = list.mapNotNull { (a, r) -> (r as? SimilarHrResult.Ok)?.let { a to it } }
        if (ok.isNotEmpty()) SimilarChart(ok, band)
        SectionCard(stringResource(R.string.similar_sessions)) {
            if (list.isEmpty()) Muted(stringResource(R.string.similar_no_sessions))
            list.reversed().forEach { (a, r) ->
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(dateText(a.localDate), style = MaterialTheme.typography.titleSmall)
                    when (r) {
                        is SimilarHrResult.Ok -> Text(
                            stringResource(
                                R.string.similar_ok_line, Format.pace(r.paceSPerKm), String.format(locale, "%.0f", r.speedMPerMin),
                                String.format(locale, "%.0f", r.meanHr), r.timeMs / 60_000,
                            ),
                        )
                        is SimilarHrResult.NotAvailable -> Muted(
                            when (r.problem) {
                                SimilarHrProblem.NO_TRACK -> stringResource(R.string.similar_no_track)
                                SimilarHrProblem.TOO_LITTLE_TIME -> stringResource(R.string.similar_too_little, r.timeInBandMs / 60_000, SimilarHrParams.MIN_TIME_MS / 60_000)
                            },
                        )
                    }
                    excludedText(r)?.let { Muted(it) }
                }
            }
        }
        SectionCard(stringResource(R.string.similar_limits_title)) { Muted(stringResource(R.string.similar_limits)) }
        val table = DataTable(
            "speed-at-similar-hr",
            listOf(
                TableColumn("date"), TableColumn("sport"), TableColumn("band_low", "bpm"), TableColumn("band_high", "bpm"),
                TableColumn("time_in_band", "min"), TableColumn("distance", "m"), TableColumn("speed", "m/min"), TableColumn("pace", "min/km"), TableColumn("mean_hr", "bpm"),
            ),
            list.map { (a, r) ->
                val o = r as? SimilarHrResult.Ok
                listOf(
                    a.localDate.toString(), a.sport?.name?.lowercase(), band.lowBpm.toString(), band.highBpm.toString(),
                    TableCsv.number(((o?.timeMs ?: (r as SimilarHrResult.NotAvailable).timeInBandMs) / 60_000.0), 0),
                    o?.let { TableCsv.number(it.distanceM, 0) }, o?.let { TableCsv.number(it.speedMPerMin, 1) }, o?.let { Format.pace(it.paceSPerKm) }, o?.let { TableCsv.number(it.meanHr, 1) },
                )
            },
            timeBase = "local training date of each session",
            filter = "finished outdoor sessions of one sport; one-minute blocks after 10 min warm-up, heart-rate coverage ≥ 90 %, mean in band, GPS covers the block without gaps over 15 s, mean speed ≥ 0.5 m/s with quarter-minute speed CV ≤ 10 %; method version ${SimilarHrParams.VERSION}",
            gaps = "a session with less than ${SimilarHrParams.MIN_TIME_MS / 60_000} min in the band has empty speed cells",
        )
        TableCard(stringResource(R.string.plan_table), table, "speed-at-similar-hr.csv", plan)
    }
}

@Composable
private fun excludedText(r: SimilarHrResult): String? {
    val b = r.blocks
    val parts = listOfNotNull(
        b[BlockOutcome.OUT_OF_BAND]?.let { stringResource(R.string.similar_blocks_out, it) },
        b[BlockOutcome.TOO_LITTLE_HR]?.let { stringResource(R.string.similar_blocks_hr, it) },
        b[BlockOutcome.GPS_GAP]?.let { stringResource(R.string.similar_blocks_gps, it) },
        b[BlockOutcome.STANDING]?.let { stringResource(R.string.similar_blocks_standing, it) },
        b[BlockOutcome.NOT_STEADY]?.let { stringResource(R.string.similar_blocks_unsteady, it) },
    )
    return if (parts.isEmpty()) null else stringResource(R.string.similar_blocks_excluded, parts.joinToString())
}

@Composable
private fun SimilarChart(ok: List<Pair<Activity, SimilarHrResult.Ok>>, band: HrBand) {
    val locale: Locale = LocalConfiguration.current.locales[0]
    val zone = remember { ZoneId.systemDefault() }
    val points = remember(ok) { ok.map { (a, r) -> ChartPoint(a.startUtcMs, r.speedMPerMin) } }
    val series = remember(points) { listOf(ChartSeries("speed", points, maxGapX = 3_650 * DAY_MS, style = SeriesStyle.POINTS)) }
    val viewport = rememberChartViewport(points.first().x - DAY_MS, points.last().x + DAY_MS, 7 * DAY_MS)
    val axis = remember(locale) { CalendarAxis(zone, locale) }
    SectionCard(stringResource(R.string.similar_chart_title)) {
        TimeSeriesChart(
            series = series,
            viewport = viewport,
            xAxis = axis,
            yUnit = "m/min",
            description = stringResource(R.string.similar_chart_description, band.lowBpm, band.highBpm, ok.size),
            tooltip = { sel ->
                val hit = sel.hit(0) ?: return@TimeSeriesChart emptyList()
                val (a, r) = ok[hit.pointIndex]
                listOf(dateText(a.localDate), Format.pace(r.paceSPerKm) + " min/km", String.format(locale, "%.0f m/min · %.0f bpm", r.speedMPerMin, r.meanHr))
            },
        )
    }
}
