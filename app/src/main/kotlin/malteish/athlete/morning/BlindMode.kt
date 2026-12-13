package malteish.athlete.morning

import android.util.Log
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import malteish.athlete.data.MorningDao
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity

/*
 * HRV blind mode (spec 3.11 "Blindmodus"): measure without seeing the figures, write down how one feels, and compare
 * both later. The setting lives in the `setting` table, so it travels with a backup.
 *
 * Blinding is tracked by periods, not by clock times (the clock can be changed): every switch-on starts a new
 * period with a random id, a measurement stores the period it was taken in, and its values count as unseen exactly
 * while that same period is still on. A restore always starts a new period (BlindRestore).
 */

/** State of the blind-mode setting. Everything but [Off] hides the values, so nothing flashes while it loads. */
sealed interface BlindMode {
    /** Not read from the database yet (cold start), or unreadable. */
    data object Loading : BlindMode

    data object Off : BlindMode

    /** On since the start of the blind period [period] (a random id, new at every switch-on). */
    data class On(val period: String) : BlindMode
}

/** Whether HRV and morning-measurement values must be hidden. */
val BlindMode.hidesValues: Boolean get() = this !is BlindMode.Off

/**
 * The app-wide blind-mode setting, stored as `off` or `on:<period id>` under [KEY]. Until it has been read the state
 * is [BlindMode.Loading], which hides values; a read that fails leaves it that way (the switch still works).
 * Switched only through [BlindNoteWriter], so a switch never overtakes a note being saved.
 */
@Singleton
class HrvBlindMode @Inject constructor(private val settings: SettingDao) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _mode = MutableStateFlow<BlindMode>(BlindMode.Loading)
    val mode: StateFlow<BlindMode> = _mode.asStateFlow()
    private val lock = Mutex()

    private val loaded: Deferred<BlindMode> = scope.async {
        val read = runCatching { decode(settings.get(KEY)) }.onFailure { Log.e(TAG, "load", it) }.getOrDefault(BlindMode.Loading)
        lock.withLock { if (_mode.value == BlindMode.Loading) _mode.value = read }
        read
    }

    /** The setting as stored, waiting for the first read. */
    suspend fun current(): BlindMode {
        loaded.await()
        return _mode.value
    }

    /** Switches blind mode; switching it on starts a new blind period. Staying on keeps the period. */
    internal suspend fun set(on: Boolean, newPeriod: () -> String = ::newPeriodId) {
        loaded.await()
        lock.withLock {
            val current = _mode.value
            if (on && current is BlindMode.On) return
            if (!on && current == BlindMode.Off) return
            val next = if (on) BlindMode.On(newPeriod()) else BlindMode.Off
            settings.put(SettingEntity(KEY, encode(next)))
            _mode.value = next
        }
    }

    companion object {
        const val KEY = "hrv_blind_mode"
        private const val TAG = "HrvBlindMode"

        fun newPeriodId(): String = UUID.randomUUID().toString()

        fun encode(mode: BlindMode): String = when (mode) {
            is BlindMode.On -> "on:${mode.period}"
            else -> "off"
        }

        /** A missing value is the default (off); an unreadable one hides values rather than show them. */
        fun decode(value: String?): BlindMode = when {
            value == null || value == "off" -> BlindMode.Off
            value.startsWith("on:") && value.length > 3 -> BlindMode.On(value.removePrefix("on:"))
            else -> BlindMode.Loading
        }
    }
}

/** The note columns of one measurement. */
data class NoteFields(val note: String?, val blindNote: String?, val blindNoteUtcMs: Long?, val noteEditedUtcMs: Long?)

object BlindNotes {
    /** Whether the values of a measurement taken in blind period [period] are still unseen under [mode]. */
    fun stillBlind(period: String?, mode: BlindMode): Boolean = period != null && mode is BlindMode.On && mode.period == period

    /**
     * Saves [text] as the note. While the measurement is [stillBlind] the note is (also) the blind note – later
     * additions and clearing it included; afterwards the blind note is frozen and only the current note changes,
     * with the time of the edit.
     */
    fun update(current: NoteFields, text: String?, stillBlind: Boolean, nowUtcMs: Long): NoteFields {
        val clean = text?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            stillBlind -> if (clean == current.note && clean == current.blindNote) current else NoteFields(clean, clean, nowUtcMs, null)
            clean == current.note -> current
            else -> current.copy(note = clean, noteEditedUtcMs = nowUtcMs)
        }
    }

    /** The note as changed after the values could be seen, or null if it is still the blind note. */
    fun laterNote(f: NoteFields, blind: Boolean): String? = when {
        !blind || f.blindNoteUtcMs == null -> f.note
        f.note != f.blindNote -> f.note
        else -> null
    }
}

/** Where notes are read and written; the database in the app, a map in tests. */
interface NoteStorage {
    /** The note columns and the blind period of a measurement, or null if it does not exist. */
    suspend fun read(id: String): Pair<NoteFields, String?>?

    suspend fun write(id: String, fields: NoteFields)
}

private class DaoNoteStorage(private val dao: MorningDao) : NoteStorage {
    override suspend fun read(id: String) = dao.measurement(id)?.let { NoteFields(it.note, it.blindNote, it.blindNoteUtcMs, it.noteEditedUtcMs) to it.blindPeriod }

    override suspend fun write(id: String, fields: NoteFields) =
        dao.setNote(id, fields.note, fields.blindNote, fields.blindNoteUtcMs, fields.noteEditedUtcMs)
}

/**
 * Saves morning notes and switches blind mode through one ordered queue, so writes finish in the order they were
 * made (the last one wins) and showing the values waits for every note saved before. A note is classified as
 * blind or not by the mode at the moment it was saved, not when the write completes. The queue lives with the
 * app, so a save started while a screen closes still finishes.
 */
@Singleton
class BlindNoteWriter internal constructor(
    private val storage: NoteStorage,
    private val blindMode: HrvBlindMode,
    scope: CoroutineScope,
    private val clock: () -> Long,
) {
    @Inject constructor(dao: MorningDao, blindMode: HrvBlindMode) :
        this(DaoNoteStorage(dao), blindMode, CoroutineScope(SupervisorJob() + Dispatchers.IO), System::currentTimeMillis)

    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch { for (op in queue) op() }
    }

    private fun <T> enqueue(block: suspend () -> T): Deferred<Result<T>> {
        val done = CompletableDeferred<Result<T>>()
        // A failure goes to the caller (the screen says it was not saved); the queue goes on.
        queue.trySend { done.complete(runCatching { block() }) }
        return done
    }

    /** A note write: kept with the mode it was saved under, so a retry classifies it the same way. */
    private class Unsaved(val text: String?, val modeAtSave: BlindMode, val nowUtcMs: Long)

    private val unsavedNotes = mutableMapOf<String, Unsaved>() // failed writes; touched only inside the queue
    private val _writes = MutableStateFlow<Map<String, NoteWrite>>(emptyMap())

    /**
     * Note writes not stored yet, by measurement id: still running, or failed (kept until stored or discarded). An
     * editor observes its measurement here, also when opened again while a write runs. Kept in memory only: a write
     * still pending when the app process ends is lost; the editor's draft (saved state) keeps the text where
     * Android restores it.
     */
    val writes: StateFlow<Map<String, NoteWrite>> = _writes.asStateFlow()

    /** Saves the note of measurement [id]; the result completes once it is stored (or the write failed). */
    fun save(id: String, text: String?): Deferred<Result<Unit>> {
        val pending = Unsaved(text, blindMode.mode.value, clock())
        val running = NoteWrite(text, failed = false)
        _writes.update { it + (id to running) }
        return enqueue {
            try {
                write(id, pending)
                unsavedNotes.remove(id)
                _writes.update { if (it[id] === running) it - id else it }
            } catch (e: Throwable) {
                unsavedNotes[id] = pending
                // A newer save of the same note, queued behind this one, decides what is shown.
                _writes.update { if (it[id] === running) it + (id to NoteWrite(text, failed = true)) else it }
                throw e
            }
        }
    }

    /** Drops the failed write of [id] (the stored note stays as it is), so it no longer blocks showing the values. */
    fun discard(id: String): Deferred<Result<Unit>> = enqueue {
        unsavedNotes.remove(id)
        _writes.update { if (it[id]?.failed == true) it - id else it }
    }

    private suspend fun write(id: String, n: Unsaved) {
        val (fields, period) = storage.read(id) ?: return
        val mode = if (n.modeAtSave == BlindMode.Loading) blindMode.current() else n.modeAtSave
        val next = BlindNotes.update(fields, n.text, BlindNotes.stillBlind(period, mode), n.nowUtcMs)
        if (next != fields) storage.write(id, next)
    }

    /** Retries every failed note write; true when none is left. */
    private suspend fun flushUnsaved(): Boolean {
        for ((id, n) in unsavedNotes.toList()) {
            if (runCatching { write(id, n) }.isSuccess) {
                unsavedNotes.remove(id)
                _writes.update { if (it[id]?.failed == true) it - id else it }
            }
        }
        return unsavedNotes.isEmpty()
    }

    /**
     * Switches blind mode after every note saved before has been stored. Showing the values is refused (failure)
     * while a note write still fails, so such a note can never be classified after the values were seen; the note
     * can be saved again or its unsaved text discarded.
     */
    suspend fun setBlind(on: Boolean): Result<Unit> = enqueue {
        if (!on && !flushUnsaved()) throw UnsavedNotesException()
        blindMode.set(on)
    }.await()
}

/** A note write not stored yet: [text] as saved; [failed] once the write failed. */
class NoteWrite(val text: String?, val failed: Boolean)

/** A note could not be saved yet; values stay hidden until it is saved or its text discarded. */
class UnsavedNotesException : Exception("a note could not be saved")
