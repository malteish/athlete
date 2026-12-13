package malteish.athlete.ui.morning

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import malteish.athlete.R
import malteish.athlete.data.MorningDao
import malteish.athlete.data.MorningListRow
import malteish.athlete.hrv.MorningProtocol
import malteish.athlete.morning.BlindMode
import malteish.athlete.morning.BlindNoteWriter
import malteish.athlete.morning.BlindResultView
import malteish.athlete.morning.HrvBlindMode
import malteish.athlete.morning.MorningDetails
import malteish.athlete.morning.MorningLive
import malteish.athlete.morning.MorningEngine
import malteish.athlete.morning.MorningPrefs
import malteish.athlete.morning.MorningRepository
import malteish.athlete.morning.MorningService
import malteish.athlete.morning.MorningSettings
import malteish.athlete.morning.VersionedProtocol
import malteish.athlete.morning.hidesValues
import malteish.athlete.morning.withoutValues
import malteish.athlete.plan.TableCsv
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
    dao: MorningDao,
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

    /**
     * Saves the note in order with every other note write and blind-mode switch; classified by the mode now. The
     * result completes once the note is stored and finishes even when the screen is left.
     */
    fun saveNote(id: String, note: String): Deferred<Result<Unit>> = blindWriter.save(id, note)

    /** Notes not stored yet (the last failed write per measurement), so an editor can offer them again. */
    val unsavedNotes: StateFlow<Map<String, String?>> = blindWriter.unsaved

    /**
     * Switching off waits for notes still being saved, so they count as written blind; with a note that could not be
     * stored, the values stay hidden and a message says why.
     */
    fun setBlind(on: Boolean) {
        viewModelScope.launch {
            if (blindWriter.setBlind(on).isFailure) Toast.makeText(context, R.string.blind_reveal_blocked, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Writes [comparisonCsv] to [uri] (storage access framework) and says whether it worked. While values are hidden,
     * the notes written so far are locked in as blind notes first (a new blind period starts), because the file shows
     * the values; without that nothing is written.
     */
    fun exportComparison(uri: Uri) {
        viewModelScope.launch {
            val ok = runCatching {
                if (blindMode.current().hidesValues) blindWriter.freezeBeforeExport().getOrThrow()
                val text = comparisonCsv()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
            }.isSuccess
            Toast.makeText(context, if (ok) R.string.plan_file_saved else R.string.plan_file_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** The comparison of measurements and notes with every figure, whatever is shown (an explicit export). */
    suspend fun comparisonCsv(): String =
        TableCsv.write(BlindComparison.table(repository.listAll(), LocalDate.now(ZoneId.systemDefault())))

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
