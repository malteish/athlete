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

    /**
     * Switches blind mode on, starting a new blind period; staying on keeps the period. Only through
     * [BlindNoteWriter.setBlind], which orders it behind a reveal in progress.
     */
    internal suspend fun switchOn(newPeriod: () -> String = ::newPeriodId) {
        loaded.await()
        lock.withLock {
            if (_mode.value is BlindMode.On) return
            val next = BlindMode.On(newPeriod())
            settings.put(SettingEntity(KEY, encode(next)))
            _mode.value = next
        }
    }

    /**
     * Stores `off` and then shows the values, if the setting is still [expected]; returns whether it switched. Only
     * through [BlindNoteWriter.setBlind], after everything given while the values were hidden has been stored. If
     * storing fails, nothing changes and the values stay hidden.
     */
    internal suspend fun switchOff(expected: BlindMode): Boolean {
        loaded.await()
        lock.withLock {
            if (_mode.value != expected || expected == BlindMode.Off) return false
            settings.put(SettingEntity(KEY, encode(BlindMode.Off)))
            _mode.value = BlindMode.Off
            return true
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

    /** Like [later], but decided by the edit time: a change back to the blind value is still a later change. */
    fun laterByTime(blindMeasurement: Boolean): T? = when {
        !blindMeasurement || blindUtcMs == null || editedUtcMs != null -> current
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

    /**
     * The rating as changed after the values could be seen (null: unchanged, none, or cleared then). Whether it was
     * changed is decided by the edit time, not by the value: changed back to the blind rating is still a change.
     */
    fun laterFeeling(f: FeelingFields, blind: Boolean): Int? = f.tracked().laterByTime(blind)
}

/**
 * The history of one measurement's feeling rating, as list and detail state it (spec 3.11). [blindMeasurement]: the
 * measurement was taken in blind mode. Whether a later change happened is decided by its time, not its value.
 */
sealed interface FeelingHistory {
    /** No rating now and none given blind. */
    data object None : FeelingHistory

    /** A measurement not taken blind: just its rating. */
    data class Plain(val feeling: Int) : FeelingHistory

    /** Rated blind and not changed since. */
    data class BlindOnly(val blind: Int, val blindUtcMs: Long) : FeelingHistory

    /** Rated blind, then changed after the values could be seen (possibly back to the blind value). */
    data class BlindThenChanged(val blind: Int, val blindUtcMs: Long, val later: Int, val editedUtcMs: Long) : FeelingHistory

    /** Rated blind, then cleared after the values could be seen. */
    data class BlindThenCleared(val blind: Int, val blindUtcMs: Long, val clearedUtcMs: Long) : FeelingHistory

    /** Taken blind, but rated only after the values could be seen. */
    data class AfterReveal(val feeling: Int, val editedUtcMs: Long?) : FeelingHistory

    /** Taken blind without a blind rating (none given, or cleared while blind); rated later and then cleared. */
    data class ClearedAfterReveal(val clearedUtcMs: Long) : FeelingHistory

    companion object {
        fun of(f: FeelingFields, blindMeasurement: Boolean): FeelingHistory {
            val blind = f.blindFeeling
            val blindAt = f.blindFeelingUtcMs
            val edited = f.feelingEditedUtcMs
            return when {
                !blindMeasurement -> f.feeling?.let { Plain(it) } ?: None
                blind == null || blindAt == null -> f.feeling?.let { AfterReveal(it, edited) } ?: edited?.let { ClearedAfterReveal(it) } ?: None
                edited == null -> BlindOnly(blind, blindAt)
                f.feeling == null -> BlindThenCleared(blind, blindAt, edited)
                else -> BlindThenChanged(blind, blindAt, f.feeling, edited)
            }
        }
    }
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
 * Saves morning notes and feeling ratings and switches blind mode. Notes and ratings are written through one ordered
 * queue, so writes finish in the order they were made (the last one wins); notes and ratings are written separately
 * (one does not overwrite the other) but by the same rules; "note" below covers both unless said otherwise. The
 * queues live with the app, so a save started while a screen closes still finishes.
 *
 * Blind or not is decided when the screen hands a note over, from the mode the screen showed then ("under"), never
 * from the mode when the write runs:
 * - Given on a screen showing the values (under [BlindMode.Off]): an ordinary note, always taken.
 * - Given on a screen hiding the values: taken ("admitted") only while the setting is still in the blind period the
 *   screen showed (or still unread, if the screen showed that) and no reveal has closed admission; it is then blind
 *   for a measurement of that period. Otherwise it is declined: nothing is stored, the call returns null, and the
 *   screen keeps showing what is stored. So a screen left over from before a reveal or a new period never stores
 *   anything as blind.
 *
 * Showing the values ([setBlind] false, the "reveal") is one ordered operation bound to the period it was asked for:
 * (a) close admission ([revealing]; blind screens become read-only), (b) turn every editor draft not handed over yet
 * into a submission, (c) wait until every admitted note is stored, retrying failed ones – if one still fails, admission
 * reopens, the values stay hidden and the reveal fails with [UnsavedNotesException] – and only then (d) store `off` once
 * and show the values; if storing fails, admission reopens, the values stay hidden and it fails with
 * [BlindSettingNotSavedException]. Nothing is written back afterwards: `off` is never stored while an admitted note is
 * neither stored nor discarded, so the values stay hidden after a restart in every state before (d). The only loss is
 * the documented one: input still in memory when the process ends.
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

    /** Note and rating writes, in order. */
    private val writeQueue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** Blind-mode switches, in the order asked for; a reveal waits for writes, so it runs apart from [writeQueue]. */
    private val switchQueue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch { for (op in writeQueue) op() }
        scope.launch { for (op in switchQueue) op() }
    }

    private fun <T> enqueue(queue: Channel<suspend () -> Unit>, block: suspend () -> T): Deferred<Result<T>> {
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

    /** Blind or not, fixed when a note is admitted. */
    private sealed interface Blinding {
        /** An ordinary note. */
        data object No : Blinding

        /** Given while the values of blind period [period] were hidden. */
        data class In(val period: String) : Blinding

        /** Given before the setting had been read: blind in the period it holds once read, if any. */
        data object WhenRead : Blinding
    }

    /** A note or rating write, kept with its blinding and time, so a retry is classified and dated as the original. */
    private class Unsaved(val seq: Long, val change: Change, val blinding: Blinding, val nowUtcMs: Long)

    /** Failed writes per measurement id and kind (a failed note and a failed rating are kept apart). */
    private data class Key(val id: String, val rating: Boolean)

    private val unsavedNotes = mutableMapOf<Key, Unsaved>() // failed writes; touched only inside [writeQueue]
    private val nextSeq = AtomicLong()

    /** What a blind note editor holds: the field text and the text last handed over, as typed under [under]. */
    private class Draft(var text: String, var reference: String, val under: BlindMode)

    /** Guards admission, [closed] and [drafts]; held only briefly and never across a suspension. */
    private val lock = Any()
    private var closed = false
    private val drafts = mutableMapOf<String, Draft>()
    private val _revealing = MutableStateFlow(false)

    private val _storedFeelings = MutableStateFlow<Map<String, Int?>>(emptyMap())
    private val _writes = MutableStateFlow<Map<String, NoteWrite>>(emptyMap())
    private val _feelingWrites = MutableStateFlow<Map<String, FeelingWrite>>(emptyMap())

    /**
     * True while a reveal has closed admission and waits for notes to be stored: blind screens show that the values
     * are about to be shown and take no input (a note or rating given anyway is declined).
     */
    val revealing: StateFlow<Boolean> = _revealing.asStateFlow()

    /**
     * The latest note submission per measurement id with its outcome (see [NoteWrite]). An editor reads the outcome
     * of its own latest submission here, also when opened again. Kept in memory only: a write still pending when the
     * app process ends is lost; the editor's draft (saved state) keeps the text where Android restores it.
     */
    val writes: StateFlow<Map<String, NoteWrite>> = _writes.asStateFlow()

    /** The latest feeling-rating submission per measurement id with its outcome, like [writes] for notes. */
    val feelingWrites: StateFlow<Map<String, FeelingWrite>> = _feelingWrites.asStateFlow()

    /**
     * The rating each measurement has in storage after the last rating write of this process that reached storage
     * (also one whose outcome [feelingWrites] no longer shows, because a newer submission followed). A measurement
     * not listed: nothing written since the app started; its stored rating is the one loaded from the database.
     */
    val storedFeelings: StateFlow<Map<String, Int?>> = _storedFeelings.asStateFlow()

    private fun publish(id: String, n: Unsaved, status: NoteWrite.Status) = when (val c = n.change) {
        is Change.Note -> _writes.update { NoteWrite.record(it, id, NoteWrite(n.seq, c.text, status)) }
        is Change.Rating -> _feelingWrites.update { FeelingWrite.record(it, id, FeelingWrite(n.seq, c.feeling, status)) }
    }

    /**
     * Saves the note of measurement [id], given on a screen that showed blind mode [under]; the result completes once
     * it is stored (or the write failed). Declined (see the class) it completes at once with [DeclinedException].
     */
    fun save(id: String, text: String?, under: BlindMode): Deferred<Result<Unit>> =
        submit(id, text, under)?.done ?: CompletableDeferred(Result.failure(DeclinedException()))

    /** Like [save], with the submission's number, by which its outcome appears in [writes]; null if declined. */
    fun submit(id: String, text: String?, under: BlindMode): NoteSubmission? = synchronized(lock) { submitLocked(id, Change.Note(text), under) }

    /** Saves the feeling rating of measurement [id] (null clears it); like [save]. */
    fun saveFeeling(id: String, feeling: Int?, under: BlindMode): Deferred<Result<Unit>> =
        submitFeeling(id, feeling, under)?.done ?: CompletableDeferred(Result.failure(DeclinedException()))

    /** Like [saveFeeling], with the submission's number, by which its outcome appears in [feelingWrites]; null if declined. */
    fun submitFeeling(id: String, feeling: Int?, under: BlindMode): NoteSubmission? {
        require(feeling == null || feeling in Feeling.RANGE) { "feeling $feeling outside ${Feeling.RANGE}" }
        return synchronized(lock) { submitLocked(id, Change.Rating(feeling), under) }
    }

    /**
     * A blind note editor hands over its field [text] as the user types, with the text it last handed over
     * ([reference]) and the mode its screen shows ([under]). Kept in memory, so a reveal can store it first (as
     * blind) before any value shows. Returns false if not admitted (see the class): the editor then leaves its field
     * as it was, so no text is ever on screen that the writer does not know about.
     */
    fun draft(id: String, text: String, reference: String, under: BlindMode): Boolean {
        synchronized(lock) {
            if (admitLocked(under) == null) return false
            drafts[id] = Draft(text, reference, under)
            return true
        }
    }

    /**
     * The editor of [id] is gone: hands over its draft if it holds text not handed over yet (admitted or declined like
     * any note) and forgets it. A draft a reveal already took has nothing left to hand over.
     */
    fun closeDraft(id: String): NoteSubmission? {
        synchronized(lock) {
            val d = drafts.remove(id) ?: return null
            return if (d.text == d.reference) null else submitLocked(id, Change.Note(d.text), d.under)
        }
    }

    /** Whether a note given on a screen showing [under] is admitted now, and how it counts. Under [lock]. */
    private fun admitLocked(under: BlindMode): Blinding? {
        if (!under.hidesValues) return Blinding.No
        if (closed) return null
        val now = blindMode.mode.value
        return when {
            now is BlindMode.On && (under == now || under == BlindMode.Loading) -> Blinding.In(now.period)
            now == BlindMode.Loading && under == BlindMode.Loading -> Blinding.WhenRead
            else -> null // the values are shown already, or another blind period runs: a screen left over
        }
    }

    private fun submitLocked(id: String, change: Change, under: BlindMode): NoteSubmission? {
        val blinding = admitLocked(under) ?: return null
        return enqueueLocked(id, change, blinding)
    }

    private fun enqueueLocked(id: String, change: Change, blinding: Blinding): NoteSubmission {
        val key = Key(id, change is Change.Rating)
        val pending = Unsaved(nextSeq.incrementAndGet(), change, blinding, clock())
        // Handed over now: an editor holding this very text has nothing left to hand over.
        if (change is Change.Note) drafts[id]?.let { if (it.text == change.text.orEmpty()) it.reference = it.text }
        publish(id, pending, NoteWrite.Status.SAVING)
        val done = enqueue(writeQueue) {
            // The same change as a failed write still pending is its retry: classified and dated like the original.
            val retried = unsavedNotes[key]?.takeIf { it.change == change }
            var n = retried?.let { Unsaved(pending.seq, change, it.blinding, it.nowUtcMs) } ?: pending
            try {
                n = resolved(n)
                write(id, n)
                unsavedNotes.remove(key)
                publish(id, n, NoteWrite.Status.STORED)
            } catch (e: Throwable) {
                unsavedNotes[key] = n
                publish(id, n, NoteWrite.Status.FAILED)
                throw e
            }
        }
        return NoteSubmission(pending.seq, done)
    }

    /**
     * Drops the failed note write of [id], so it no longer blocks showing the values; the stored note stays as it
     * was. The editor shows the stored note [stored] again, and its draft is reset to it, so nothing of the discarded
     * text is handed over later.
     */
    fun discard(id: String, stored: String?): Deferred<Result<Unit>> {
        synchronized(lock) { drafts[id]?.let { it.text = stored.orEmpty(); it.reference = it.text } }
        return discard(Key(id, rating = false))
    }

    /** Drops the failed rating write of [id], like [discard]; the stored rating stays as it was. */
    fun discardFeeling(id: String): Deferred<Result<Unit>> = discard(Key(id, rating = true))

    private fun discard(key: Key): Deferred<Result<Unit>> = enqueue(writeQueue) {
        val dropped = unsavedNotes.remove(key) ?: return@enqueue
        publish(key.id, dropped, NoteWrite.Status.DISCARDED)
    }

    /** [n] with a note given before the setting was read classified by the setting as read. */
    private suspend fun resolved(n: Unsaved): Unsaved {
        if (n.blinding != Blinding.WhenRead) return n
        val read = (blindMode.current() as? BlindMode.On)?.let { Blinding.In(it.period) } ?: Blinding.No
        return Unsaved(n.seq, n.change, read, n.nowUtcMs)
    }

    private suspend fun write(id: String, n: Unsaved) {
        val blindPeriod = (n.blinding as? Blinding.In)?.period
        when (val c = n.change) {
            is Change.Note -> {
                val (fields, period) = storage.read(id) ?: return
                val next = BlindNotes.update(fields, c.text, blindPeriod != null && period == blindPeriod, n.nowUtcMs)
                if (next != fields) storage.write(id, next)
            }
            is Change.Rating -> {
                val (fields, period) = storage.readFeeling(id) ?: return
                val next = BlindNotes.updateFeeling(fields, c.feeling, blindPeriod != null && period == blindPeriod, n.nowUtcMs)
                if (next != fields) storage.writeFeeling(id, next)
                _storedFeelings.update { it + (id to next.feeling) }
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
     * Switches blind mode in the order asked for. Switching on starts a new blind period (staying on keeps it).
     * Switching off is the reveal described at the class, bound to the mode shown when it was asked for: if that is
     * no longer the setting (switched on again meanwhile, or an earlier reveal already showed the values), it does
     * nothing. A reveal asked for before the setting was read (cold start) applies to the setting as it is then read,
     * so an early tap is not lost.
     */
    fun requestBlind(on: Boolean): Deferred<Result<Unit>> {
        val seen = blindMode.mode.value
        return enqueue(switchQueue) { if (on) switchOn() else reveal(seen) }
    }

    /** [requestBlind], waiting for the outcome. */
    suspend fun setBlind(on: Boolean): Result<Unit> = requestBlind(on).await()

    private suspend fun switchOn() {
        try {
            blindMode.switchOn()
        } catch (e: Exception) {
            throw BlindSettingNotSavedException(e)
        }
    }

    private suspend fun reveal(seen: BlindMode) {
        val from = blindMode.current()
        if (from == BlindMode.Off || (from != seen && seen != BlindMode.Loading)) return
        val drained = synchronized(lock) {
            // (b) Text an editor holds that was not handed over yet is handed over now, as typed under hidden values.
            for ((id, d) in drafts) {
                if (d.text == d.reference) continue
                val blinding = admitLocked(d.under) ?: continue // typed under another period: declined at closeDraft
                enqueueLocked(id, Change.Note(d.text), blinding)
            }
            // (a) From now on nothing more is admitted under hidden values; (c) everything admitted is queued before this.
            closed = true
            _revealing.value = true
            enqueue(writeQueue) { flushUnsaved() }
        }
        try {
            if (!drained.await().getOrThrow()) throw UnsavedNotesException()
            // (d) Nothing admitted is unsaved: store `off` once, then show the values.
            try {
                blindMode.switchOff(from)
            } catch (e: Exception) {
                throw BlindSettingNotSavedException(e)
            }
        } finally {
            synchronized(lock) {
                closed = false
                _revealing.value = false
            }
        }
    }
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

/** What the feeling picker shows: the rating marked as chosen and the state of the picker's own latest submission. */
data class FeelingPickerState(val shown: Int?, val status: Status) {
    enum class Status { NONE, SAVING, FAILED }
}

/**
 * The feeling picker's state, derived only from the rating as loaded from the database ([loaded]), the rating the
 * writer last put into storage for this measurement in this process ([storedFeelings], see
 * [BlindNoteWriter.storedFeelings]), the number of the picker's latest submission ([latestSeq], null for none; kept in
 * memory only) and the writer's state of that rating ([write]). Without an own submission still saving or failed it
 * shows exactly what is stored, so after a discard or a restart of the app an unsaved pick never looks saved.
 */
fun feelingPickerState(id: String, loaded: Int?, storedFeelings: Map<String, Int?>, latestSeq: Long?, write: FeelingWrite?): FeelingPickerState {
    val stored = if (id in storedFeelings) storedFeelings[id] else loaded
    val own = write?.takeIf { latestSeq != null && it.seq == latestSeq }
    return when (own?.status) {
        NoteWrite.Status.SAVING -> FeelingPickerState(own.feeling, FeelingPickerState.Status.SAVING)
        NoteWrite.Status.FAILED -> FeelingPickerState(own.feeling, FeelingPickerState.Status.FAILED)
        NoteWrite.Status.STORED, NoteWrite.Status.DISCARDED, null -> FeelingPickerState(stored, FeelingPickerState.Status.NONE)
    }
}

/**
 * Whether a tap on point [value] (null: "clear") saves anything, given the picker's state [now] at the moment of the
 * tap: not if that is what is shown already, unless the shown pick has failed (then the tap saves it again).
 */
fun feelingTapSubmits(value: Int?, now: FeelingPickerState): Boolean = now.shown != value || now.status == FeelingPickerState.Status.FAILED

/** A note or rating could not be saved yet; values stay hidden until it is saved or discarded. */
class UnsavedNotesException : Exception("a note or rating could not be saved")

/** The blind-mode setting could not be stored; nothing changed (values hidden before stay hidden). */
class BlindSettingNotSavedException(cause: Throwable) : Exception("the blind-mode setting could not be saved", cause)

/** A note or rating given on a screen left over from before a reveal or a new blind period: not stored. */
class DeclinedException : Exception("given on a screen that no longer matches blind mode")
