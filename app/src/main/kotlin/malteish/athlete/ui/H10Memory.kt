package malteish.athlete.ui

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import malteish.athlete.R
import malteish.athlete.backup.RestoreSwitch
import malteish.athlete.recording.H10Recorder
import malteish.athlete.recording.MemoryAction
import malteish.athlete.recording.MemoryState
import malteish.athlete.recording.MemoryStatus
import malteish.athlete.recording.MorningGate
import malteish.athlete.recording.RecordingEngine
import malteish.athlete.recording.Sport
import malteish.athlete.sensor.SensorConnection
import malteish.athlete.sensor.SensorStatus

@HiltViewModel
class H10MemoryViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val recorder: H10Recorder,
    private val engine: RecordingEngine,
    private val morning: MorningGate,
) : ViewModel() {
    var status by mutableStateOf<MemoryStatus?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    fun run(id: String, action: MemoryAction, sport: Sport? = null) {
        if (busy) return
        val expected = status
        busy = true
        failed = false
        status = null
        viewModelScope.launch {
            try {
                status = withContext(Dispatchers.IO) {
                    withTimeout(90_000) {
                        if (action == MemoryAction.REFRESH) return@withTimeout recorder.execute(id)
                        RestoreSwitch.recordingStart.withLock {
                            check(!RestoreSwitch.pending(context.filesDir))
                            check(!morning.running && engine.live.value.sessionId == null)
                            recorder.execute(id, action, expected, sport)
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                failed = true
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun H10Memory(sensor: SensorStatus, sport: Sport, blocked: Boolean, navigator: Navigator, vm: H10MemoryViewModel = viewModel()) {
    val id = sensor.device?.id
    val ready = sensor.memoryReady && sensor.connection in setOf(SensorConnection.CONNECTED, SensorConnection.STREAMING)
    val status = vm.status?.takeIf { it.device == id && ready }
    val sportName = stringResource(Format.sportLabel(status?.start?.sport ?: sport))
    Disclosure(stringResource(R.string.h10_title), summary = sportName, icon = R.drawable.ic_pulse) {
        Muted(stringResource(R.string.h10_help))
        when {
            blocked -> Muted(stringResource(R.string.h10_blocked))
            !ready || id == null -> Muted(stringResource(R.string.h10_connect))
            else -> {
                LaunchedEffect(id) { vm.run(id, MemoryAction.REFRESH) }
                if (vm.busy) Muted(stringResource(R.string.h10_busy))
                if (vm.failed) Text(stringResource(R.string.h10_failure))
                status?.start?.let { Muted(Format.dateTime(it.utcMs, it.zone) + " · " + sportName) }
                when (status?.state) {
                    MemoryState.FREE -> Button(onClick = { vm.run(id, MemoryAction.START, sport) }) {
                        Text(stringResource(R.string.h10_start, sportName))
                    }
                    MemoryState.RECORDING -> {
                        Text(stringResource(R.string.h10_running))
                        Button(onClick = { vm.run(id, MemoryAction.STOP) }) { Text(stringResource(R.string.h10_stop)) }
                    }
                    MemoryState.STORED -> Button(onClick = { vm.run(id, MemoryAction.IMPORT) }) {
                        Text(stringResource(R.string.h10_import))
                    }
                    MemoryState.IMPORTED -> {
                        val start = checkNotNull(status.start)
                        Button(onClick = { navigator.push(Route.Detail(start.id)) }) { Text(stringResource(R.string.h10_open)) }
                        var confirm by androidx.compose.runtime.remember(start.id) { mutableStateOf(false) }
                        TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.h10_erase)) }
                        if (confirm) AlertDialog(
                            onDismissRequest = { confirm = false },
                            title = { Text(stringResource(R.string.h10_erase)) },
                            text = { Text(stringResource(R.string.h10_confirm)) },
                            confirmButton = {
                                TextButton(onClick = { confirm = false; vm.run(id, MemoryAction.ERASE) }) {
                                    Text(stringResource(R.string.h10_erase))
                                }
                            },
                            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) } },
                        )
                    }
                    MemoryState.UNKNOWN -> Text(stringResource(R.string.h10_unknown))
                    null -> Unit
                }
                if (!vm.busy) TextButton(onClick = { vm.run(id, MemoryAction.REFRESH) }) { Text(stringResource(R.string.h10_refresh)) }
            }
        }
    }
}
