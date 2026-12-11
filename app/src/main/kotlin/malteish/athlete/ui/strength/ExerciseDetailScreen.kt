package malteish.athlete.ui.strength

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import java.time.ZoneId
import malteish.athlete.R
import malteish.athlete.plan.MeasurementProfile
import malteish.athlete.strength.Best
import malteish.athlete.strength.DatedSet
import malteish.athlete.strength.ExerciseDay
import malteish.athlete.strength.LoadConvention
import malteish.athlete.strength.allowedFields
import malteish.athlete.strength.hasStoredSets
import malteish.athlete.strength.personalBests
import malteish.athlete.strength.progress
import malteish.athlete.strength.setsOf
import malteish.athlete.ui.MetricRow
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
import malteish.athlete.ui.tabular

private const val DAY_MS = 86_400_000L

/** What the progress chart of an exercise shows; one series at a time (spec 3.8). */
enum class ProgressMetric { TOP_LOAD, TOTAL_REPS, WORKING_SETS, MAX_DURATION, MAX_DISTANCE }

fun metricsFor(profile: MeasurementProfile): List<ProgressMetric> {
    val f = allowedFields(profile)
    return buildList {
        if ("load" in f) add(ProgressMetric.TOP_LOAD)
        if ("reps" in f) add(ProgressMetric.TOTAL_REPS)
        if ("durationSeconds" in f) add(ProgressMetric.MAX_DURATION)
        if ("distanceMeters" in f) add(ProgressMetric.MAX_DISTANCE)
        add(ProgressMetric.WORKING_SETS)
    }
}

fun ExerciseDay.value(m: ProgressMetric): Double? = when (m) {
    ProgressMetric.TOP_LOAD -> topLoadMilli?.let { it / 1000.0 }
    ProgressMetric.TOTAL_REPS -> totalReps?.toDouble()
    ProgressMetric.WORKING_SETS -> workingSets.toDouble()
    ProgressMetric.MAX_DURATION -> maxDurationS?.toDouble()
    ProgressMetric.MAX_DISTANCE -> maxDistanceM?.toDouble()
}

/**
 * Strength progress of one exercise (spec 3.8 "Kraftverlauf je Übung"; spec 6: tapping the exercise shows all
 * earlier sets of this variant, the earlier notes and the personal bests), with its instructions (spec 3.10).
 */
@Composable
fun ExerciseDetailScreen(ref: String, vm: StrengthViewModel, navigator: Navigator) {
    val data by vm.data.collectAsStateWithLifecycle()
    val d = data ?: run { Muted("…", Modifier.padding(16.dp)); return }
    val catalogue = vm.catalogue(d)
    val exercise = catalogue[ref] ?: run { Muted(stringResource(R.string.strength_unknown_exercise), Modifier.padding(16.dp)); return }
    val lang = catalogueLanguage()
    val loc = locale()
    val sets = remember(d, ref) { setsOf(ref, d.workouts) }
    val days = remember(sets) { progress(sets) }
    val bests = remember(sets) { personalBests(sets) }
    val metrics = metricsFor(exercise.profile)
    var metric by rememberSaveable(ref) { mutableStateOf(metrics.first()) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val unit = unitLabel(exercise.profile, stringResource(R.string.strength_unit_level))

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionCard(exercise.name(lang)) {
                Muted(profileName(exercise.profile) + " · " + exercise.ref)
                if (loadUnitIsMass(exercise.profile)) {
                    Muted(stringResource(if (exercise.loadConvention == LoadConvention.PER_SIDE) R.string.strength_convention_per_side else R.string.strength_convention_total))
                }
                if (exercise.primaryMuscles.isNotEmpty()) Muted(stringResource(R.string.strength_muscles_line, exercise.primaryMuscles.map { muscleName(it) }.joinToString(), exercise.secondaryMuscles.map { muscleName(it) }.joinToString().ifEmpty { "–" }))
                exercise.equipment?.let { Muted(stringResource(R.string.strength_equipment) + ": " + it) }
                exercise.variantOf?.let { v -> Muted(stringResource(R.string.strength_variant_of, catalogue[v]?.name(lang) ?: v)) }
                InstructionBlock(exercise)
                if (exercise.custom) OutlinedButton(onClick = { editing = true }) { Text(stringResource(R.string.strength_edit_exercise)) }
            }
        }
        item {
            SectionCard(stringResource(R.string.strength_bests)) {
                Muted(stringResource(R.string.strength_bests_info))
                if (sets.isEmpty()) Muted(stringResource(R.string.strength_no_sets_yet))
                bests.maxLoad?.let { BestRow(stringResource(R.string.strength_best_load), decimal(it.value, loc) + " " + unit, it) }
                bests.maxReps?.let { BestRow(stringResource(R.string.strength_best_reps), it.value.toString(), it) }
                bests.maxDuration?.let { BestRow(stringResource(R.string.strength_best_duration), malteish.athlete.ui.Format.duration(it.value * 1000), it) }
                bests.maxDistance?.let { BestRow(stringResource(R.string.strength_best_distance), "${it.value} m", it) }
                if (bests.loadByReps.isNotEmpty()) {
                    Text(stringResource(R.string.strength_best_load_by_reps), style = MaterialTheme.typography.titleSmall)
                    bests.loadByReps.forEach { (reps, b) -> BestRow(stringResource(R.string.strength_reps_value, reps), decimal(b.value, loc) + " " + unit, b) }
                }
                if (bests.repsByLoad.size > 1) {
                    Text(stringResource(R.string.strength_best_reps_by_load), style = MaterialTheme.typography.titleSmall)
                    bests.repsByLoad.entries.reversed().forEach { (load, b) -> BestRow(decimal(load, loc) + " " + unit, stringResource(R.string.strength_reps_value, b.value.toInt()), b) }
                }
            }
        }
        if (days.size >= 2) {
            item {
                SectionCard(stringResource(R.string.strength_progress)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        metrics.forEach { m -> FilterChip(metric == m, { metric = m }, { Text(metricLabel(m)) }) }
                    }
                    ProgressChart(days, metric, metricUnit(metric, unit), metricLabel(metric))
                    Muted(stringResource(R.string.strength_progress_info))
                }
            }
        } else if (days.size == 1) {
            item { Muted(stringResource(R.string.strength_progress_single)) }
        }
        if (sets.isNotEmpty()) {
            item { Text(stringResource(R.string.strength_all_sets), style = MaterialTheme.typography.titleMedium) }
            val byWorkout = sets.groupBy { it.workoutId }.values.reversed()
            byWorkout.forEach { group ->
                item(key = group.first().workoutId) {
                    WorkoutSets(group, exercise.profile) { navigator.push(Route.Workout(group.first().workoutId)) }
                    HorizontalDivider()
                }
            }
        }
    }
    if (editing) {
        ExerciseEditDialog(exercise, catalogue, hasSets = hasStoredSets(ref, d.workouts), createdUtcMs = vm::createdNow, onDismiss = { editing = false }, onSave = { vm.saveExercise(it); editing = false })
    }
}

private fun loadUnitIsMass(p: MeasurementProfile) = malteish.athlete.strength.loadUnit(p) == "kg"

@Composable
private fun metricLabel(m: ProgressMetric): String = stringResource(
    when (m) {
        ProgressMetric.TOP_LOAD -> R.string.strength_metric_top_load
        ProgressMetric.TOTAL_REPS -> R.string.strength_metric_total_reps
        ProgressMetric.WORKING_SETS -> R.string.strength_metric_working_sets
        ProgressMetric.MAX_DURATION -> R.string.strength_metric_max_duration
        ProgressMetric.MAX_DISTANCE -> R.string.strength_metric_max_distance
    },
)

private fun metricUnit(m: ProgressMetric, loadUnit: String): String = when (m) {
    ProgressMetric.TOP_LOAD -> loadUnit
    ProgressMetric.TOTAL_REPS, ProgressMetric.WORKING_SETS -> ""
    ProgressMetric.MAX_DURATION -> "s"
    ProgressMetric.MAX_DISTANCE -> "m"
}

@Composable
private fun BestRow(label: String, value: String, best: Best) {
    MetricRow(label, value, origin = stringResource(R.string.strength_best_origin, best.set.localDate))
}

@Composable
private fun ProgressChart(days: List<ExerciseDay>, metric: ProgressMetric, unit: String, label: String) {
    val loc = locale()
    val zone = remember { ZoneId.systemDefault() }
    val points = remember(days, metric) { days.mapNotNull { d -> d.value(metric)?.let { ChartPoint(d.startUtcMs, it) } } }
    if (points.size < 2) {
        Muted(stringResource(R.string.strength_progress_single))
        return
    }
    val series = remember(points, label) { listOf(ChartSeries(label, points, maxGapX = 120 * DAY_MS, style = SeriesStyle.LINE)) }
    val viewport = rememberChartViewport(points.first().x - DAY_MS, points.last().x + DAY_MS, 7 * DAY_MS)
    val axis = remember(loc) { CalendarAxis(zone, loc) }
    val byX = remember(days) { days.associateBy { it.startUtcMs } }
    val workingLabel = stringResource(R.string.strength_metric_working_sets)
    TimeSeriesChart(
        series = series,
        viewport = viewport,
        xAxis = axis,
        yUnit = unit,
        description = stringResource(R.string.strength_chart_description, label, points.size),
        tooltip = { sel ->
            val hit = sel.hit(0) ?: return@TimeSeriesChart emptyList()
            val day = byX[hit.point.x]
            listOfNotNull(
                day?.localDate,
                "$label: " + if (metric == ProgressMetric.TOP_LOAD) decimal((hit.point.y * 1000).toLong(), loc) + " " + unit else hit.point.y.toLong().toString() + if (unit.isNotEmpty()) " $unit" else "",
                day?.let { "$workingLabel: ${it.workingSets}" },
            )
        },
    )
}

@Composable
private fun WorkoutSets(group: List<DatedSet>, profile: MeasurementProfile, onOpen: () -> Unit) {
    androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 6.dp)) {
        Text(group.first().localDate, style = MaterialTheme.typography.titleSmall)
        group.forEach { s ->
            val flags = buildList {
                if (s.set.flags.warmup) add(stringResource(R.string.strength_flag_warmup))
                if (s.set.flags.drop) add(stringResource(R.string.strength_flag_drop))
                if (s.set.flags.failure) add(stringResource(R.string.strength_flag_failure))
                if (s.set.corrected.isNotEmpty()) add(stringResource(R.string.strength_corrected))
            }
            Row {
                Text(
                    stringResource(R.string.strength_set_n, s.set.position + 1) + ": " + setText(s.set.values, profile) + if (flags.isNotEmpty()) " (" + flags.joinToString() + ")" else "",
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                )
            }
        }
        group.first().entryNote?.let { Text(stringResource(R.string.strength_note_line, it), style = MaterialTheme.typography.bodyMedium) }
    }
}
