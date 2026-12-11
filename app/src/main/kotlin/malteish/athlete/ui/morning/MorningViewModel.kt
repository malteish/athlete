package malteish.athlete.ui.morning

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import malteish.athlete.data.MorningDao
import malteish.athlete.data.MorningListRow
import malteish.athlete.hrv.MorningProtocol
import malteish.athlete.morning.MorningDetails
import malteish.athlete.morning.MorningEngine
import malteish.athlete.morning.MorningPrefs
import malteish.athlete.morning.MorningRepository
import malteish.athlete.morning.MorningService
import malteish.athlete.morning.VersionedProtocol
import malteish.athlete.recording.RecordingEngine
import malteish.athlete.sensor.HeartRateSensor

@HiltViewModel
class MorningViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val engine: MorningEngine,
    private val repository: MorningRepository,
    private val prefs: MorningPrefs,
    dao: MorningDao,
    sensor: HeartRateSensor,
    recording: RecordingEngine,
) : ViewModel() {
    val live = engine.live
    val sensorStatus = sensor.status

    /** A running training session; a morning measurement is not started alongside it. */
    val session = recording.live

    val protocol: StateFlow<VersionedProtocol?> = repository.observeCurrentProtocol()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val protocols: StateFlow<List<VersionedProtocol>> = repository.observeProtocols()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val list: StateFlow<List<MorningListRow>?> = dao.observeList()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _vibrate = MutableStateFlow(prefs.vibrate)
    val vibrate = _vibrate.asStateFlow()
    private val _sound = MutableStateFlow(prefs.sound)
    val sound = _sound.asStateFlow()
    private val _keepScreenOn = MutableStateFlow(prefs.keepScreenOn)
    val keepScreenOn = _keepScreenOn.asStateFlow()

    init {
        // Creates protocol version 1 (the default) on first use.
        viewModelScope.launch { repository.currentProtocol() }
    }

    fun nowUtcMs(): Long = engine.clock.nowUtcMs()

    fun start() {
        engine.clearStartError()
        MorningService.start(context)
    }

    fun abort() = engine.abort()

    fun clearFinished() = engine.clearFinished()

    fun saveProtocol(protocol: MorningProtocol, onSaved: (VersionedProtocol) -> Unit) {
        viewModelScope.launch { onSaved(repository.saveProtocol(protocol)) }
    }

    suspend fun details(id: String): MorningDetails? = repository.details(id)

    fun setNote(id: String, note: String) {
        viewModelScope.launch { repository.setNote(id, note) }
    }

    fun delete(id: String, onDone: () -> Unit) {
        viewModelScope.launch {
            repository.delete(id)
            onDone()
        }
    }

    fun setVibrate(on: Boolean) {
        prefs.vibrate = on
        _vibrate.value = on
    }

    fun setSound(on: Boolean) {
        prefs.sound = on
        _sound.value = on
    }

    fun setKeepScreenOn(on: Boolean) {
        prefs.keepScreenOn = on
        _keepScreenOn.value = on
    }
}
