package malteish.athlete.ui.training

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import malteish.athlete.R
import malteish.athlete.recording.LiveState
import malteish.athlete.recording.SessionState
import malteish.athlete.training.RecoveryMode
import malteish.athlete.training.RecoveryParams
import malteish.athlete.training.RecoveryPosture
import malteish.athlete.ui.AppViewModel
import malteish.athlete.ui.Muted

/**
 * The voluntary 60 s post-measurement for the recovery heart rate (spec 3.9). While recording it offers the
 * measurement with posture and recovery mode; after the tap it counts down. Resume or stop are the usual buttons.
 */
@Composable
fun RecoveryBlock(live: LiveState, now: Long, app: AppViewModel) {
    var posture by rememberSaveable { mutableStateOf(RecoveryPosture.STANDING) }
    var mode by rememberSaveable { mutableStateOf(RecoveryMode.PASSIVE) }
    var open by rememberSaveable { mutableStateOf(false) }
    val start = live.recoveryStartUtcMs
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            start != null && live.state == SessionState.PAUSED -> {
                val left = ((start + RecoveryParams.AFTER_MS - now + 999) / 1000).coerceAtLeast(0)
                Text(
                    if (left > 0) stringResource(R.string.recovery_running, left) else stringResource(R.string.recovery_done),
                    style = MaterialTheme.typography.titleLarge,
                )
                Muted(stringResource(R.string.recovery_running_hint))
            }
            live.state == SessionState.RECORDING && !open -> OutlinedButton(onClick = { open = true }) { Text(stringResource(R.string.recovery_offer)) }
            live.state == SessionState.RECORDING -> {
                Muted(stringResource(R.string.recovery_offer_hint))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RecoveryPosture.entries.forEach { p -> FilterChip(posture == p, onClick = { posture = p }, label = { Text(postureText(p)) }) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RecoveryMode.entries.forEach { m -> FilterChip(mode == m, onClick = { mode = m }, label = { Text(modeText(m)) }) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { open = false; app.markLoadEnd(posture, mode) }, modifier = Modifier.heightIn(min = 56.dp)) {
                        Text(stringResource(R.string.recovery_start))
                    }
                    OutlinedButton(onClick = { open = false }, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.action_cancel)) }
                }
            }
        }
    }
}
