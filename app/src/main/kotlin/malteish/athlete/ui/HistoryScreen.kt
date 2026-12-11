package malteish.athlete.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.FlowRow
import androidx.lifecycle.viewmodel.compose.viewModel
import malteish.athlete.R
import malteish.athlete.data.SessionListRow
import malteish.athlete.strength.Workout
import malteish.athlete.ui.strength.StrengthViewModel
import malteish.athlete.ui.strength.WorkoutSummaryLine

/** Insights (spec 3.8, 6): the shared timeline of endurance sessions and strength workouts. */
@Composable
fun HistoryScreen(app: AppViewModel, navigator: Navigator, strength: StrengthViewModel = viewModel()) {
    val sessions by app.sessions.collectAsStateWithLifecycle()
    val strengthData by strength.data.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                OutlinedButton(onClick = { navigator.push(Route.MorningTrend) }) { Text(stringResource(R.string.morning_open_trend)) }
                OutlinedButton(onClick = { navigator.push(Route.StrengthInsights) }) { Text(stringResource(R.string.strength_insights_title)) }
                OutlinedButton(onClick = { navigator.push(Route.WeeklyVolumes) }) { Text(stringResource(R.string.volumes_title)) }
                OutlinedButton(onClick = { navigator.push(Route.Load) }) { Text(stringResource(R.string.load_title)) }
                OutlinedButton(onClick = { navigator.push(Route.Tests) }) { Text(stringResource(R.string.tests_title)) }
                OutlinedButton(onClick = { navigator.push(Route.Benchmarks) }) { Text(stringResource(R.string.benchmarks_title)) }
                OutlinedButton(onClick = { navigator.push(Route.SimilarHr) }) { Text(stringResource(R.string.similar_title)) }
                OutlinedButton(onClick = { navigator.push(Route.Days) }) { Text(stringResource(R.string.days_title)) }
                OutlinedButton(onClick = { navigator.push(Route.PlanVsActual) }) { Text(stringResource(R.string.plan_vs_actual)) }
                OutlinedButton(onClick = { navigator.push(Route.PlanCalendar) }) { Text(stringResource(R.string.plan_calendar)) }
                OutlinedButton(onClick = { navigator.push(Route.EvaluationExport) }) { Text(stringResource(R.string.eval_title)) }
            }
        }
        item { Text(stringResource(R.string.insights_timeline), style = MaterialTheme.typography.titleMedium) }
        val list = sessions
        val workouts = strengthData?.workouts
        val catalogue = strength.catalogue(strengthData)
        when {
            list == null || workouts == null -> item { Muted("…") }
            list.isEmpty() && workouts.isEmpty() -> item { Muted(stringResource(R.string.insights_empty)) }
            else -> {
                val timeline = (list.map { it.startUtcMs to (it as Any) } + workouts.map { it.startUtcMs to (it as Any) }).sortedByDescending { it.first }.map { it.second }
                items(timeline, key = { (it as? SessionListRow)?.id ?: (it as Workout).id }) { row ->
                    when (row) {
                        is SessionListRow -> SessionSummaryLine(row, Modifier.clickable { navigator.push(Route.Detail(row.id)) })
                        is Workout -> WorkoutSummaryLine(row, catalogue, Modifier.clickable { navigator.push(Route.Workout(row.id)) })
                    }
                    HorizontalDivider()
                }
            }
        }
        item {
            SectionCard(stringResource(R.string.insights_more), Modifier.padding(top = 16.dp)) {
                NotYet(stringResource(R.string.insights_more_not_yet))
            }
        }
    }
}
