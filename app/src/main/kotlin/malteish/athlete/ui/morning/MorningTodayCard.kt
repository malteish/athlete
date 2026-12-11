package malteish.athlete.ui.morning

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.ZoneId
import malteish.athlete.R
import malteish.athlete.ui.Format
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.tabular

/** The morning measurement on Today: one tap to measure, the last result, one tap to the trend. */
@Composable
fun MorningTodayCard(navigator: Navigator, vm: MorningViewModel = viewModel()) {
    val live by vm.live.collectAsStateWithLifecycle()
    val list by vm.list.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val res = LocalResources.current
    SectionCard(stringResource(R.string.morning_title)) {
        if (live.measurementId != null) {
            Text(stringResource(R.string.morning_running), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { navigator.push(Route.Morning) }) { Text(stringResource(R.string.action_open)) }
            return@SectionCard
        }
        val last = list?.firstOrNull()
        if (last == null) {
            Muted(stringResource(R.string.morning_none_yet))
        } else {
            val zone = runCatching { ZoneId.of(last.timeZone) }.getOrDefault(ZoneId.systemDefault())
            val what = if (last.isValid()) {
                listOfNotNull(
                    last.restingHrBpm?.let { "${fmt(locale, it, 0)} bpm" },
                    last.rmssdMs?.let { "RMSSD ${fmt(locale, it, 0)} ms" },
                ).joinToString(" · ")
            } else {
                res.getString(R.string.morning_tip_invalid, shortReasonText(res, last.validity))
            }
            Text(
                "${Format.dateTime(last.startUtcMs, zone)} · $what",
                style = MaterialTheme.typography.bodyMedium.tabular(),
                modifier = Modifier.clickable { navigator.push(Route.MorningResult(last.id)) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { navigator.push(Route.Morning) }) { Text(stringResource(R.string.morning_measure)) }
            OutlinedButton(onClick = { navigator.push(Route.MorningTrend) }) { Text(stringResource(R.string.morning_trend_title)) }
        }
    }
}
