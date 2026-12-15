package malteish.athlete.ui.morning

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import malteish.athlete.data.MorningDao
import malteish.athlete.data.MorningListRow
import malteish.athlete.data.MorningMeasurementEntity
import malteish.athlete.hrv.MorningProtocol
import malteish.athlete.morning.MorningCheck
import malteish.athlete.morning.MorningDetails
import malteish.athlete.morning.MorningEngine
import malteish.athlete.morning.MorningLive
import malteish.athlete.morning.MorningPrefs
import malteish.athlete.morning.MorningRepository
import malteish.athlete.morning.MorningSettings
import malteish.athlete.morning.VersionedProtocol
import malteish.athlete.recording.RecordingEngine
import malteish.athlete.sensor.HeartRateSensor

@HiltViewModel
class MorningViewModel @Inject constructor(
    private val engine: MorningEngine,
    private val repository: MorningRepository,
    private val prefs: MorningPrefs,
    private val dao: MorningDao,
    private val sensor: HeartRateSensor,
    recording: RecordingEngine,
) : ViewModel() {
    /** The running measurement. */
    val live: StateFlow<MorningLive> = engine.live
    val sensorStatus = sensor.status

    /** A running training session; a morning measurement is not started alongside it. */
    val session = recording.live

    val protocol: StateFlow<VersionedProtocol?> = repository.observeCurrentProtocol()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val protocols: StateFlow<List<VersionedProtocol>> = repository.observeProtocols()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Ended measurements, newest first. */
    val list: StateFlow<List<MorningListRow>?> = dao.observeList()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _settings = MutableStateFlow(MorningSettings())
    private var settingsTouched = false
    val vibrate: StateFlow<Boolean> = _settings.map { it.vibrate }.stateIn(viewModelScope, SharingStarted.Eagerly, MorningSettings().vibrate)
    val sound: StateFlow<Boolean> = _settings.map { it.sound }.stateIn(viewModelScope, SharingStarted.Eagerly, MorningSettings().sound)
    val keepScreenOn: StateFlow<Boolean> =
        _settings.map { it.keepScreenOn }.stateIn(viewModelScope, SharingStarted.Eagerly, MorningSettings().keepScreenOn)

    init {
        // Creates protocol version 1 (the default) on first use.
        viewModelScope.launch { repository.currentProtocol() }
        viewModelScope.launch {
            val stored = prefs.load()
            if (!settingsTouched) _settings.value = stored
        }
    }

    fun nowUtcMs(): Long = engine.clock.nowUtcMs()

    private val _starting = MutableStateFlow(false)
    val starting = _starting.asStateFlow()

    fun canStart(): Boolean = !_starting.value && live.value.measurementId == null &&
        morningAction(sensorStatus.value, session.value.sessionId != null, protocol.value != null) == MorningAction.START

    fun start(onStart: () -> Unit) {
        if (!canStart()) return
        _starting.value = true
        engine.clearStartError()
        engine.clearFinished()
        onStart()
        engine.requestStart()
        viewModelScope.launch {
            try {
                withTimeoutOrNull(10_000) { live.first { it.measurementId != null || it.startError != null || it.finishedId != null } }
            } finally {
                _starting.value = false
            }
        }
    }

    fun refreshSensor() = sensor.refresh()

    fun abort() = engine.abort()

    fun clearFinished() = engine.clearFinished()

    fun saveProtocol(protocol: MorningProtocol, onSaved: (VersionedProtocol) -> Unit) {
        viewModelScope.launch { onSaved(repository.saveProtocol(protocol)) }
    }

    /** Figures of one measurement, recomputed from its samples. */
    suspend fun details(id: String): MorningDetails? = repository.details(id)

    /** Protocol and usability of one measurement. */
    fun check(id: String): Flow<MorningCheck?> = dao.observeResult(id).map { repository.check(id) }

    /** One measurement as stored, following every change (note and rating included): present, or deleted once gone. */
    fun observedRow(id: String): Flow<ObservedRow> = dao.observeMeasurement(id).map { if (it == null) ObservedRow.Deleted else ObservedRow.Present(it) }

    /** Saves the note (spec 3.11), like the notes of strength workouts. */
    fun setNote(id: String, note: String) {
        viewModelScope.launch { repository.setNote(id, note) }
    }

    /** Saves the feeling rating (1–5); null clears it. */
    fun setFeeling(id: String, feeling: Int?) {
        viewModelScope.launch { repository.setFeeling(id, feeling) }
    }

    fun delete(id: String, onDone: () -> Unit) {
        viewModelScope.launch {
            repository.delete(id)
            onDone()
        }
    }

    fun setVibrate(on: Boolean) = change { it.copy(vibrate = on) }

    fun setSound(on: Boolean) = change { it.copy(sound = on) }

    fun setKeepScreenOn(on: Boolean) = change { it.copy(keepScreenOn = on) }

    private fun change(update: (MorningSettings) -> MorningSettings) {
        settingsTouched = true
        val next = update(_settings.value)
        _settings.value = next
        viewModelScope.launch { runCatching { prefs.save(next) } }
    }
}

/** A measurement's row as a screen observes it: not read yet, present, or gone. */
sealed interface ObservedRow {
    data object Pending : ObservedRow

    data object Deleted : ObservedRow

    data class Present(val row: MorningMeasurementEntity) : ObservedRow
}
