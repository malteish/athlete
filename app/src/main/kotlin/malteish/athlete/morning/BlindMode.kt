package malteish.athlete.morning

import android.util.Log
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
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
 * HRV blind mode (spec 3.11 "Blindmodus"): measure without seeing the figures, write down how one feels (a free-text
 * note and a 5-point feeling rating), and compare both later. The setting lives in the `setting` table, so it
 * travels with a backup.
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
 * Switched only through [BlindNoteWriter], so a switch never overtakes a note or rating being saved.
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

/**
 * The feeling-rating columns of one measurement, kept exactly like [NoteFields]: a value of [Feeling.RANGE], null for
 * none (not the same as the middle point).
 */
data class FeelingFields(val feeling: Int?, val blindFeeling: Int?, val blindFeelingUtcMs: Long?, val feelingEditedUtcMs: Long?)

/** The 5-point "How do you feel?" scale: 1 very bad, 2 bad, 3 okay, 4 good, 5 very good. Shown, never evaluated. */
object Feeling {
    val RANGE = 1..5
}

/** A value kept as given blind beside its current form; the one rule behind notes and feeling ratings. */
private data class Tracked<T>(val current: T?, val blind: T?, val blindUtcMs: Long?, val editedUtcMs: Long?) {
    fun update(value: T?, stillBlind: Boolean, nowUtcMs: Long): Tracked<T> = when {
        stillBlind -> if (value == current && value == blind) this else Tracked(value, value, nowUtcMs, null)
        value == current -> this
        else -> copy(current = value, editedUtcMs = nowUtcMs)
    }

    fun later(blindMeasurement: Boolean): T? = when {
        !blindMeasurement || blindUtcMs == null -> current
        current != blind -> current
        else -> null
    }
}

private fun NoteFields.tracked() = Tracked(note, blindNote, blindNoteUtcMs, noteEditedUtcMs)

private fun Tracked<String>.notes() = NoteFields(current, blind, blindUtcMs, editedUtcMs)

private fun FeelingFields.tracked() = Tracked(feeling, blindFeeling, blindFeelingUtcMs, feelingEditedUtcMs)

private fun Tracked<Int>.feelings() = FeelingFields(current, blind, blindUtcMs, editedUtcMs)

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
        return current.tracked().update(clean, stillBlind, nowUtcMs).notes()
    }

    /** The note as changed after the values could be seen, or null if it is still the blind note. */
    fun laterNote(f: NoteFields, blind: Boolean): String? = f.tracked().later(blind)

    /**
     * Saves [feeling] (null clears it) as the rating, by the same rule as [update]: while the measurement is
     * [stillBlind] it is (also) the blind rating; afterwards the blind rating is frozen and a change is recorded with
     * its time.
     */
    fun updateFeeling(current: FeelingFields, feeling: Int?, stillBlind: Boolean, nowUtcMs: Long): FeelingFields {
        require(feeling == null || feeling in Feeling.RANGE) { "feeling $feeling outside ${Feeling.RANGE}" }
        return current.tracked().update(feeling, stillBlind, nowUtcMs).feelings()
    }

    /** The rating as changed after the values could be seen, or null if it is still the blind rating (or none). */
    fun laterFeeling(f: FeelingFields, blind: Boolean): Int? = f.tracked().later(blind)
}

/** Where notes and feeling ratings are read and written; the database in the app, a map in tests. */
interface NoteStorage {
    /** The note columns and the blind period of a measurement, or null if it does not exist. */
    suspend fun read(id: String): Pair<NoteFields, String?>?

    suspend fun write(id: String, fields: NoteFields)

    /** The feeling columns and the blind period of a measurement, or null if it does not exist. */
    suspend fun readFeeling(id: String): Pair<FeelingFields, String?>?

    suspend fun writeFeeling(id: String, fields: FeelingFields)
}

private class DaoNoteStorage(private val dao: MorningDao) : NoteStorage {
    override suspend fun read(id: String) = dao.measurement(id)?.let { NoteFields(it.note, it.blindNote, it.blindNoteUtcMs, it.noteEditedUtcMs) to it.blindPeriod }

    override suspend fun write(id: String, fields: NoteFields) =
        dao.setNote(id, fields.note, fields.blindNote, fields.blindNoteUtcMs, fields.noteEditedUtcMs)

    override suspend fun readFeeling(id: String) =
        dao.measurement(id)?.let { FeelingFields(it.feeling, it.blindFeeling, it.blindFeelingUtcMs, it.feelingEditedUtcMs) to it.blindPeriod }

    override suspend fun writeFeeling(id: String, fields: FeelingFields) =
        dao.setFeeling(id, fields.feeling, fields.blindFeeling, fields.blindFeelingUtcMs, fields.feelingEditedUtcMs)
}

/**
 * Saves morning notes and feeling ratings and switches blind mode through one ordered queue, so writes finish in the
 * order they were made (the last one wins) and showing the values waits for every note and rating saved before. A
 * write is classified as blind or not by the mode at the moment it was saved, not when it completes. The queue lives
 * with the app, so a save started while a screen closes still finishes. Notes and ratings are written separately
 * (one does not overwrite the other) but by the same rules; "note" below covers both unless said otherwise.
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

    /** What a write changes: the note text or the feeling rating of a measurement. */
    private sealed interface Change {
        data class Note(val text: String?) : Change

        data class Rating(val feeling: Int?) : Change
    }

    /** A note or rating write: kept with the mode it was saved under, so a retry classifies it the same way. */
    private class Unsaved(val seq: Long, val change: Change, val modeAtSave: BlindMode, val nowUtcMs: Long)

    /** Failed writes per measurement id and kind (a failed note and a failed rating are kept apart). */
    private data class Key(val id: String, val rating: Boolean)

    private val unsavedNotes = mutableMapOf<Key, Unsaved>() // failed writes; touched only inside the queue
    private val nextSeq = AtomicLong()
    private val _writes = MutableStateFlow<Map<String, NoteWrite>>(emptyMap())
    private val _feelingWrites = MutableStateFlow<Map<String, FeelingWrite>>(emptyMap())

    /**
     * The latest note submission per measurement id with its outcome (see [NoteWrite]). An editor reads the outcome
     * of its own latest submission here, also when opened again. Kept in memory only: a write still pending when the
     * app process ends is lost; the editor's draft (saved state) keeps the text where Android restores it.
     */
    val writes: StateFlow<Map<String, NoteWrite>> = _writes.asStateFlow()

    /** The latest feeling-rating submission per measurement id with its outcome, like [writes] for notes. */
    val feelingWrites: StateFlow<Map<String, FeelingWrite>> = _feelingWrites.asStateFlow()

    private fun publish(id: String, n: Unsaved, status: NoteWrite.Status) = when (val c = n.change) {
        is Change.Note -> _writes.update { NoteWrite.record(it, id, NoteWrite(n.seq, c.text, status)) }
        is Change.Rating -> _feelingWrites.update { FeelingWrite.record(it, id, FeelingWrite(n.seq, c.feeling, status)) }
    }

    /** Saves the note of measurement [id]; the result completes once it is stored (or the write failed). */
    fun save(id: String, text: String?): Deferred<Result<Unit>> = submit(id, text).done

    /** Like [save], with the submission's number, by which its outcome appears in [writes]. */
    fun submit(id: String, text: String?): NoteSubmission = submitChange(id, Change.Note(text))

    /** Saves the feeling rating of measurement [id] (null clears it); like [save]. */
    fun saveFeeling(id: String, feeling: Int?): Deferred<Result<Unit>> = submitFeeling(id, feeling).done

    /** Like [saveFeeling], with the submission's number, by which its outcome appears in [feelingWrites]. */
    fun submitFeeling(id: String, feeling: Int?): NoteSubmission {
        require(feeling == null || feeling in Feeling.RANGE) { "feeling $feeling outside ${Feeling.RANGE}" }
        return submitChange(id, Change.Rating(feeling))
    }

    private fun submitChange(id: String, change: Change): NoteSubmission {
        val pending = Unsaved(nextSeq.incrementAndGet(), change, blindMode.mode.value, clock())
        val key = Key(id, change is Change.Rating)
        publish(id, pending, NoteWrite.Status.SAVING)
        val done = enqueue {
            try {
                write(id, pending)
                unsavedNotes.remove(key)
                publish(id, pending, NoteWrite.Status.STORED)
            } catch (e: Throwable) {
                unsavedNotes[key] = pending
                publish(id, pending, NoteWrite.Status.FAILED)
                throw e
            }
        }
        return NoteSubmission(pending.seq, done)
    }

    /**
     * Drops the failed note write of [id], so it no longer blocks showing the values. Neither the stored note nor any
     * editor text changes.
     */
    fun discard(id: String): Deferred<Result<Unit>> = discard(Key(id, rating = false))

    /** Drops the failed rating write of [id], like [discard]; the stored rating stays as it was. */
    fun discardFeeling(id: String): Deferred<Result<Unit>> = discard(Key(id, rating = true))

    private fun discard(key: Key): Deferred<Result<Unit>> = enqueue {
        val dropped = unsavedNotes.remove(key) ?: return@enqueue
        publish(key.id, dropped, NoteWrite.Status.DISCARDED)
    }

    private suspend fun write(id: String, n: Unsaved) {
        val mode = if (n.modeAtSave == BlindMode.Loading) blindMode.current() else n.modeAtSave
        when (val c = n.change) {
            is Change.Note -> {
                val (fields, period) = storage.read(id) ?: return
                val next = BlindNotes.update(fields, c.text, BlindNotes.stillBlind(period, mode), n.nowUtcMs)
                if (next != fields) storage.write(id, next)
            }
            is Change.Rating -> {
                val (fields, period) = storage.readFeeling(id) ?: return
                val next = BlindNotes.updateFeeling(fields, c.feeling, BlindNotes.stillBlind(period, mode), n.nowUtcMs)
                if (next != fields) storage.writeFeeling(id, next)
            }
        }
    }

    /** Retries every failed note and rating write, oldest first; true when none is left. */
    private suspend fun flushUnsaved(): Boolean {
        for ((key, n) in unsavedNotes.toList().sortedBy { it.second.seq }) {
            if (runCatching { write(key.id, n) }.isSuccess) {
                unsavedNotes.remove(key)
                publish(key.id, n, NoteWrite.Status.STORED)
            }
        }
        return unsavedNotes.isEmpty()
    }

    /**
     * Switches blind mode after every note and rating saved before has been stored. Showing the values is refused
     * (failure) while a note or rating write still fails, so it can never be classified after the values were seen;
     * it can be saved again or discarded.
     */
    suspend fun setBlind(on: Boolean): Result<Unit> = enqueue {
        if (!on && !flushUnsaved()) throw UnsavedNotesException()
        blindMode.set(on)
    }.await()
}

class NoteSubmission(val seq: Long, val done: Deferred<Result<Unit>>)

/** The outcome of note submission number [seq] (numbers only grow) with the [text] submitted. */
data class NoteWrite(val seq: Long, val text: String?, val status: Status) {
    enum class Status { SAVING, STORED, FAILED, DISCARDED }

    companion object {
        /** Keeps the outcome of the newest submission per measurement; an outcome of an older one is ignored. */
        fun record(writes: Map<String, NoteWrite>, id: String, write: NoteWrite): Map<String, NoteWrite> {
            val now = writes[id]
            return if (now != null && now.seq > write.seq) writes else writes + (id to write)
        }
    }
}

/** The outcome of feeling-rating submission number [seq] with the [feeling] submitted (null: cleared). */
data class FeelingWrite(val seq: Long, val feeling: Int?, val status: NoteWrite.Status) {
    companion object {
        /** Keeps the outcome of the newest submission per measurement, like [NoteWrite.record]. */
        fun record(writes: Map<String, FeelingWrite>, id: String, write: FeelingWrite): Map<String, FeelingWrite> {
            val now = writes[id]
            return if (now != null && now.seq > write.seq) writes else writes + (id to write)
        }
    }
}

/** What a note editor says under the field. */
enum class NoteStatus { NONE, UNSAVED, SAVING, SAVED, FAILED }

/**
 * The note editor's status, derived only from the field text, the stored note as loaded, the number of the editor's
 * latest submission ([latestSeq], null for none) and the writer's state of that note. Outcomes of other submissions
 * are ignored. Nothing here changes the field.
 */
fun noteStatus(field: String, stored: String, latestSeq: Long?, write: NoteWrite?): NoteStatus {
    val own = write?.takeIf { latestSeq != null && it.seq == latestSeq }
    return when (own?.status) {
        NoteWrite.Status.SAVING -> NoteStatus.SAVING
        NoteWrite.Status.FAILED -> NoteStatus.FAILED
        NoteWrite.Status.STORED -> if (field == own.text.orEmpty()) NoteStatus.SAVED else NoteStatus.UNSAVED
        NoteWrite.Status.DISCARDED, null -> if (field != stored) NoteStatus.UNSAVED else NoteStatus.NONE
    }
}

/** A note or rating could not be saved yet; values stay hidden until it is saved or discarded. */
class UnsavedNotesException : Exception("a note or rating could not be saved")
