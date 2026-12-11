package malteish.athlete.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import kotlinx.coroutines.delay
import malteish.athlete.R
import malteish.athlete.backup.BackupFailure
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionListRow
import malteish.athlete.recording.SessionState
import malteish.athlete.recording.Sport
import malteish.athlete.ui.morning.MorningTodayCard

/** Current time on the engine clock, updated every second. */
@Composable
fun ticker(app: AppViewModel): State<Long> = produceState(app.nowUtcMs()) {
    while (true) {
        value = app.nowUtcMs()
        delay(1_000 - value % 1_000)
    }
}

/**
 * Today (spec 6): first the running session or the one error needing action (an interrupted session),
 * then the last session. Plan, weekly volumes and goals come with later stages.
 */
@Composable
fun TodayScreen(app: AppViewModel, navigator: Navigator) {
    val live by app.live.collectAsStateWithLifecycle()
    val interrupted by app.interrupted.collectAsStateWithLifecycle()
    val sessions by app.sessions.collectAsStateWithLifecycle()

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val first = interrupted.firstOrNull()
        when {
            live.sessionId != null -> SectionCard(stringResource(R.string.today_running)) {
                val now by ticker(app)
                Text(
                    "${stringResource(Format.sportLabel(live.sport))} · ${Format.duration(live.activeMs(now))}",
                    style = MaterialTheme.typography.headlineSmall.tabular(),
                )
                Button(onClick = { navigator.push(Route.Live) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.action_open_live))
                }
            }
            first != null -> InterruptedCard(first, app, navigator)
            else -> SectionCard(null) {
                Button(onClick = { navigator.selectTab(Tab.TRAINING) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.today_start_endurance))
                }
            }
        }
        if (interrupted.size > 1) Muted(stringResource(R.string.today_more_interrupted, interrupted.size - 1))
        MorningTodayCard(navigator)

        // Lost folder access or an overdue daily backup shows here, where it is noticed (spec 4, Sicherung 3).
        val backup by app.backupStatus.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) { app.refreshBackupStatus() }
        backup.attention(app.nowUtcMs())?.let { reason ->
            SectionCard(stringResource(R.string.today_backup_title)) {
                Text(stringResource(backupFailureText(reason)), color = MaterialTheme.colorScheme.error)
                if (reason != BackupFailure.ACCESS_LOST) Muted(stringResource(R.string.backup_overdue))
                OutlinedButton(onClick = { navigator.push(Route.Data) }) { Text(stringResource(R.string.action_open_data)) }
            }
        }

        val last = sessions?.firstOrNull { it.state == SessionState.FINISHED.name }
        SectionCard(stringResource(R.string.today_last_session)) {
            if (last == null) {
                Muted(stringResource(R.string.today_no_session))
            } else {
                SessionSummaryLine(last, Modifier.clickable { navigator.push(Route.Detail(last.id)) })
            }
        }
        SectionCard(stringResource(R.string.today_week)) { NotYet(stringResource(R.string.today_week_not_yet)) }
    }
}

@Composable
private fun InterruptedCard(session: SessionEntity, app: AppViewModel, navigator: Navigator) {
    val live by app.live.collectAsStateWithLifecycle()
    SectionCard(stringResource(R.string.interrupted_title)) {
        Text(
            stringResource(
                R.string.interrupted_text,
                stringResource(Format.sportLabel(Sport.valueOf(session.sport))),
                Format.dateTime(session.startUtcMs),
                session.lastPersistedUtcMs?.let { Format.time(it) } ?: "–",
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        live.startError?.let { Text(stringResource(R.string.start_error, it), color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                app.continueSession(session)
                navigator.push(Route.Live)
            }) { Text(stringResource(R.string.action_continue)) }
            OutlinedButton(onClick = { app.finishInterrupted(session.id) }) { Text(stringResource(R.string.action_finish)) }
        }
        Muted(stringResource(R.string.interrupted_hint))
    }
}

/** One line per session; shared by Today and the history list. */
@Composable
fun SessionSummaryLine(row: SessionListRow, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    val zone = runCatching { ZoneId.of(row.timeZone) }.getOrDefault(ZoneId.systemDefault())
    Column(modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val where = stringResource(if (row.outdoor) R.string.env_outdoor else R.string.env_indoor)
        Text(
            "${stringResource(Format.sportLabel(Sport.valueOf(row.sport)))} · $where",
            style = MaterialTheme.typography.titleSmall,
        )
        val parts = buildList {
            add(Format.dateTime(row.startUtcMs, zone))
            row.activeMs?.let { add(Format.duration(it)) }
            row.distanceM?.let { add(Format.distanceKm(it, locale) + " km") }
            row.avgHr?.let { add("Ø ${it.toInt()} bpm") }
        }
        Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium.tabular())
        if (row.manual) Muted(stringResource(R.string.state_manual))
        when (row.state) {
            SessionState.INTERRUPTED.name -> Muted(stringResource(R.string.state_interrupted))
            SessionState.RECORDING.name, SessionState.PAUSED.name -> Muted(stringResource(R.string.state_live))
        }
    }
}
