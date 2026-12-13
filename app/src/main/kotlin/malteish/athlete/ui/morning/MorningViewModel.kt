package malteish.athlete.ui.morning

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import malteish.athlete.R
import malteish.athlete.data.MorningDao
import malteish.athlete.data.MorningListRow
import malteish.athlete.data.MorningMeasurementEntity
import malteish.athlete.hrv.MorningProtocol
import malteish.athlete.morning.BlindMode
import malteish.athlete.morning.BlindNoteWriter
import malteish.athlete.morning.BlindResultView
import malteish.athlete.morning.DeclinedException
import malteish.athlete.morning.FeelingWrite
import malteish.athlete.morning.HrvBlindMode
import malteish.athlete.morning.MorningDetails
import malteish.athlete.morning.MorningLive
import malteish.athlete.morning.MorningEngine
import malteish.athlete.morning.MorningPrefs
import malteish.athlete.morning.MorningRepository
import malteish.athlete.morning.MorningSettings
import malteish.athlete.morning.NoteEditorView
import malteish.athlete.morning.UnsavedNotesException
import malteish.athlete.morning.VersionedProtocol
import malteish.athlete.morning.hidesValues
import malteish.athlete.morning.withoutValues
import malteish.athlete.recording.RecordingEngine
import malteish.athlete.sensor.HeartRateSensor

@HiltViewModel
class MorningViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val engine: MorningEngine,
    private val repository: MorningRepository,
    private val prefs: MorningPrefs,
    private val blindMode: HrvBlindMode,
    private val blindWriter: BlindNoteWriter,
    private val dao: MorningDao,
    sensor: HeartRateSensor,
    recording: RecordingEngine,
) : ViewModel() {
    /** HRV blind mode (spec 3.11); [BlindMode.Loading] and [BlindMode.Unreadable] hide values too. */
    val blind: StateFlow<BlindMode> = blindMode.mode

    /** The running measurement; without heart rate, intervals and quality figures while values are hidden. */
    val live: StateFlow<MorningLive> = combine(engine.live, blindMode.mode) { l, m -> if (m.hidesValues) l.withoutValues() else l }
        .stateIn(viewModelScope, SharingStarted.Eagerly, engine.live.value.let { if (blindMode.mode.value.hidesValues) it.withoutValues() else it })
    val sensorStatus = sensor.status

    /** A running training session; a morning measurement is not started alongside it. */
    val session = recording.live

    val protocol: StateFlow<VersionedProtocol?> = repository.observeCurrentProtocol()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val protocols: StateFlow<List<VersionedProtocol>> = repository.observeProtocols()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Ended measurements, newest first; without figures while values are hidden. */
    val list: StateFlow<List<MorningListRow>?> = combine(dao.observeList(), blindMode.mode) { rows, m ->
        if (m.hidesValues) rows.map { it.withoutValues() } else rows
    }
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

    /** Starts a measurement; refused at once, with the reason shown, while the blind-mode setting is not read yet. */
    fun start() {
        engine.clearStartError()
        engine.requestStart()
    }

    fun abort() = engine.abort()

    fun clearFinished() = engine.clearFinished()

    fun saveProtocol(protocol: MorningProtocol, onSaved: (VersionedProtocol) -> Unit) {
        viewModelScope.launch { onSaved(repository.saveProtocol(protocol)) }
    }

    /** Figures of one measurement; null while values are hidden (the blind view uses [blindView]). */
    suspend fun details(id: String): MorningDetails? =
        if (blindMode.current().hidesValues) null else repository.details(id)

    suspend fun blindView(id: String): BlindResultView? = repository.blindView(id)

    /** One measurement as stored, following every change (notes and ratings included). */
    fun measurement(id: String): Flow<MorningMeasurementEntity?> = dao.observeMeasurement(id)

    /** [measurement] for a screen: present, or deleted (here or elsewhere) once the row is gone. */
    fun observedRow(id: String): Flow<ObservedRow> = measurement(id).map { if (it == null) ObservedRow.Deleted else ObservedRow.Present(it) }

    /**
     * Opens a view of the note of measurement [id] (see [NoteEditorView]): it joins the writer's one session of that
     * measurement, or starts it from [stored], the note as stored; [restored] is the field text Android restored, if
     * any. Saves go in order with every other note write and finish even when the screen is left.
     */
    fun openNoteEditor(id: String, stored: String?, restored: String?): NoteEditorView = NoteEditorView(blindWriter, id, stored, restored)

    /** Grows at every change of admission; a note view offers restored text again then (see [BlindNoteWriter.admission]). */
    val noteAdmission: StateFlow<Long> = blindWriter.admission

    /**
     * A tap on the rating scale (1–5, null clears it), saved in order with notes and classified like a note, if it
     * changes anything (decided by the writer, see [BlindNoteWriter.tapFeeling]); returns the submission's number,
     * under which its outcome appears in [feelingWrites], or null if nothing was saved.
     */
    fun tapFeeling(id: String, feeling: Int?, loaded: Int?, under: BlindMode): Long? = blindWriter.tapFeeling(id, feeling, loaded, under)?.seq

    /** The latest rating submission per measurement with its outcome. */
    val feelingWrites: StateFlow<Map<String, FeelingWrite>> = blindWriter.feelingWrites

    /** The rating each measurement has in storage after the last rating write of this process that reached it. */
    val storedFeelings: StateFlow<Map<String, Int?>> = blindWriter.storedFeelings

    /**
     * Drops a failed rating write, so it no longer keeps the values hidden; refused while it is being saved again or
     * the values are about to be shown (the picker then shows the outcome).
     */
    fun discardFeeling(id: String) {
        blindWriter.discardFeeling(id)
    }

    /** True while a reveal stores what was given before showing the values; blind screens take no input then. */
    val revealing: StateFlow<Boolean> = blindWriter.revealing

    /**
     * Switching off stores every note and rating given while the values were hidden first, so they count as given
     * blind; if one cannot be stored, or the setting itself cannot be, the values stay hidden and a message says why.
     */
    fun setBlind(on: Boolean, seen: BlindMode) {
        viewModelScope.launch {
            blindSwitchMessage(blindWriter.setBlind(on, seen))?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        }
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

/**
 * The message for a failed blind-mode switch (null: it worked, or was not taken because the setting was not read yet –
 * the switch takes no taps then): an unsaved note or rating, or the setting itself.
 */
fun blindSwitchMessage(result: Result<Unit>): Int? = when (result.exceptionOrNull()) {
    null, is DeclinedException -> null
    is UnsavedNotesException -> R.string.blind_reveal_blocked
    else -> R.string.blind_setting_failed
}

/** A measurement's row as a screen observes it: not read yet, present, or gone. */
sealed interface ObservedRow {
    data object Pending : ObservedRow

    data object Deleted : ObservedRow

    data class Present(val row: MorningMeasurementEntity) : ObservedRow
}
