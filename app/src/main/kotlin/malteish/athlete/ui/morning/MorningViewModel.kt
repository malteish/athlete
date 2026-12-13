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
import malteish.athlete.morning.FeelingWrite
import malteish.athlete.morning.HrvBlindMode
import malteish.athlete.morning.MorningDetails
import malteish.athlete.morning.MorningLive
import malteish.athlete.morning.MorningEngine
import malteish.athlete.morning.MorningPrefs
import malteish.athlete.morning.MorningRepository
import malteish.athlete.morning.MorningService
import malteish.athlete.morning.MorningSettings
import malteish.athlete.morning.NoteWrite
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
    /** HRV blind mode (spec 3.11); [BlindMode.Loading] hides values too. */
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

    fun start() {
        engine.clearStartError()
        MorningService.start(context)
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

    /**
     * Saves the note in order with every other note write, handed over with the mode the screen shows ([under]),
     * which decides whether it counts as blind. Returns the submission's number, under which its outcome appears in
     * [noteWrites], or null if the writer declined it (a screen left over from before a reveal or a new blind
     * period); the write finishes even when the screen is left.
     */
    fun saveNote(id: String, note: String, under: BlindMode): Long? = blindWriter.submit(id, note, under)?.seq

    /** A blind note editor's field as typed; false if not taken (the field then stays as it was). */
    fun noteDraft(id: String, text: String, reference: String, under: BlindMode): Boolean = blindWriter.draft(id, text, reference, under)

    /** The blind note editor of [id] is gone: text it held and had not handed over yet is saved. */
    fun closeNoteDraft(id: String) {
        blindWriter.closeDraft(id)
    }

    /** The latest note submission per measurement with its outcome, so an editor shows the state of its own. */
    val noteWrites: StateFlow<Map<String, NoteWrite>> = blindWriter.writes

    /** Drops a failed note write, so it no longer keeps the values hidden; the editor shows [stored] again. */
    fun discardNote(id: String, stored: String) {
        blindWriter.discard(id, stored)
    }

    /**
     * Saves the feeling rating (1–5, null clears it) in order with notes, classified like a note; returns the
     * submission's number, under which its outcome appears in [feelingWrites], or null if declined.
     */
    fun saveFeeling(id: String, feeling: Int?, under: BlindMode): Long? = blindWriter.submitFeeling(id, feeling, under)?.seq

    /** The latest rating submission per measurement with its outcome. */
    val feelingWrites: StateFlow<Map<String, FeelingWrite>> = blindWriter.feelingWrites

    /** The rating each measurement has in storage after the last rating write of this process that reached it. */
    val storedFeelings: StateFlow<Map<String, Int?>> = blindWriter.storedFeelings

    /** Drops a failed rating write, so it no longer keeps the values hidden. */
    fun discardFeeling(id: String) {
        blindWriter.discardFeeling(id)
    }

    /** True while a reveal stores what was given before showing the values; blind screens take no input then. */
    val revealing: StateFlow<Boolean> = blindWriter.revealing

    /**
     * Switching off stores every note and rating given while the values were hidden first, so they count as given
     * blind; if one cannot be stored, or the setting itself cannot be, the values stay hidden and a message says why.
     */
    fun setBlind(on: Boolean) {
        viewModelScope.launch {
            blindSwitchMessage(blindWriter.setBlind(on))?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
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

/** The message for a failed blind-mode switch (null: it worked): an unsaved note or rating, or the setting itself. */
fun blindSwitchMessage(result: Result<Unit>): Int? = when (result.exceptionOrNull()) {
    null -> null
    is UnsavedNotesException -> R.string.blind_reveal_blocked
    else -> R.string.blind_setting_failed
}
