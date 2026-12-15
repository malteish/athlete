package malteish.athlete.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.Instant
import java.time.ZoneId
import malteish.athlete.R
import malteish.athlete.data.SessionListRow
import malteish.athlete.recording.SessionState
import malteish.athlete.strength.Workout
import malteish.athlete.strength.WorkoutState
import malteish.athlete.ui.strength.StrengthViewModel
import malteish.athlete.ui.strength.WorkoutSummaryLine

/** Recent activity, morning results and the analysis tools. */
@Composable
fun HistoryScreen(app: AppViewModel, navigator: Navigator, strength: StrengthViewModel = viewModel()) {
    val sessions by app.sessions.collectAsStateWithLifecycle()
    val data by strength.data.collectAsStateWithLifecycle()
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(app.nowUtcMs()).atZone(zone).toLocalDate()
    val first = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
    val endExclusive = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val finished = sessions.orEmpty().filter { it.state == SessionState.FINISHED.name }
    val workouts = data?.workouts.orEmpty().filter { it.state != WorkoutState.ACTIVE }
    val recentEndurance = finished.filter { it.startUtcMs in first until endExclusive }
    val recentStrength = workouts.filter { it.startUtcMs in first until endExclusive }
    val activeTime = recentEndurance.sumOf { it.activeMs ?: 0L } +
        recentStrength.sumOf { (it.endUtcMs ?: it.startUtcMs) - it.startUtcMs }
    val latestEndurance = finished.maxByOrNull { it.startUtcMs }
    val latestStrength = workouts.maxByOrNull { it.startUtcMs }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NavigationRow(
            stringResource(R.string.ux_show_units),
            if (sessions != null && data != null) stringResource(
                R.string.ux_week_summary, recentEndurance.size + recentStrength.size,
                Format.duration(activeTime),
            ) + " · " + stringResource(R.string.ux_recorded_week) else null,
            R.drawable.ic_clock, emphasized = true,
        ) { navigator.push(Route.Sessions()) }
        if (latestEndurance != null || latestStrength != null) {
            SectionHeading(stringResource(R.string.ux_latest_training))
            if (latestStrength != null && latestStrength.startUtcMs >= (latestEndurance?.startUtcMs ?: Long.MIN_VALUE)) {
                WorkoutSummaryLine(latestStrength, strength.catalogue(data), Modifier.clickable(role = Role.Button) { navigator.push(Route.Workout(latestStrength.id)) })
            } else if (latestEndurance != null) {
                SessionSummaryLine(latestEndurance, Modifier.clickable(role = Role.Button) { navigator.push(Route.Detail(latestEndurance.id)) })
            }
        }
        SectionHeading(stringResource(R.string.morning_title))
        NavigationRow(stringResource(R.string.morning_trend_title), icon = R.drawable.ic_trend) { navigator.push(Route.MorningTrend) }
        NavigationRow(stringResource(R.string.ux_morning_compare), icon = R.drawable.ic_note) { navigator.push(Route.MorningNotes) }

        SectionHeading(stringResource(R.string.tab_training))
        NavigationRow(stringResource(R.string.strength_insights_title), icon = R.drawable.ic_dumbbell) { navigator.push(Route.StrengthInsights) }
        NavigationRow(stringResource(R.string.training_endurance), icon = R.drawable.ic_endurance) { navigator.push(Route.Sessions(enduranceOnly = true)) }
        NavigationRow(stringResource(R.string.tests_title), icon = R.drawable.ic_pulse) { navigator.push(Route.Tests) }
        Disclosure(stringResource(R.string.ux_comparisons), icon = R.drawable.ic_trend) {
            Destinations(
                navigator, R.string.benchmarks_title to Route.Benchmarks, R.string.similar_title to Route.SimilarHr,
                R.string.load_title to Route.Load, R.string.days_title to Route.Days,
            )
        }
    }
}

/** Full combined timeline or the endurance-only list. */
@Composable
fun SessionsScreen(enduranceOnly: Boolean, app: AppViewModel, navigator: Navigator, strength: StrengthViewModel = viewModel()) {
    val sessions by app.sessions.collectAsStateWithLifecycle()
    val strengthData by strength.data.collectAsStateWithLifecycle()
    val catalogue = strength.catalogue(strengthData)
    LazyColumn(contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val list = sessions
        val workouts = if (enduranceOnly) emptyList() else strengthData?.workouts
        when {
            list == null || workouts == null -> item { Muted(stringResource(R.string.ux_loading)) }
            list.isEmpty() && workouts.isEmpty() -> item { Muted(stringResource(R.string.insights_empty)) }
            else -> {
                val timeline = (list.map { it.startUtcMs to it } + workouts.map { it.startUtcMs to it })
                    .sortedByDescending { it.first }.map { it.second }
                items(timeline, key = { if (it is SessionListRow) "endurance:${it.id}" else "strength:${(it as Workout).id}" }) { row ->
                    val tap = Modifier.heightIn(min = 52.dp)
                    when (row) {
                        is SessionListRow -> SessionSummaryLine(row, tap.clickable(role = Role.Button) { navigator.push(Route.Detail(row.id)) })
                        is Workout -> WorkoutSummaryLine(row, catalogue, tap.clickable(role = Role.Button) { navigator.push(Route.Workout(row.id)) })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
                }
            }
        }
    }
}
