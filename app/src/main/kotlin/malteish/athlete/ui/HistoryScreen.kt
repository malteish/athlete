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
import malteish.athlete.R

/** Insights (spec 3.8, 6): the timeline of all sessions. Other views follow with strength and plans. */
@Composable
fun HistoryScreen(app: AppViewModel, navigator: Navigator) {
    val sessions by app.sessions.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item {
            OutlinedButton(onClick = { navigator.push(Route.MorningTrend) }, modifier = Modifier.padding(bottom = 8.dp)) {
                Text(stringResource(R.string.morning_open_trend))
            }
        }
        item { Text(stringResource(R.string.insights_timeline), style = MaterialTheme.typography.titleMedium) }
        val list = sessions
        when {
            list == null -> item { Muted("…") }
            list.isEmpty() -> item { Muted(stringResource(R.string.insights_empty)) }
            else -> items(list, key = { it.id }) { row ->
                SessionSummaryLine(row, Modifier.clickable { navigator.push(Route.Detail(row.id)) })
                HorizontalDivider()
            }
        }
        item {
            SectionCard(stringResource(R.string.insights_more), Modifier.padding(top = 16.dp)) {
                NotYet(stringResource(R.string.insights_more_not_yet))
            }
        }
    }
}
