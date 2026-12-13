package malteish.athlete.morning

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import malteish.athlete.data.MorningDao
import malteish.athlete.data.MorningMeasurementEntity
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
    /**
     * Not known yet: not read from the database yet (cold start), or every read so far failed (it is retried). Values
     * are hidden and nothing is taken – no note, no rating, no switch – because nothing can be classified yet.
     */
    data object Loading : BlindMode

    /**
     * Read, but the stored value is not one the app knows. Values are hidden; there is no blind period, so notes and
     * ratings are ordinary ones, and the switch works (switching off is a reveal like any other).
     */
    data object Unreadable : BlindMode

    data object Off : BlindMode

    /** On since the start of the blind period [period] (a random id, new at every switch-on). */
    data class On(val period: String) : BlindMode
}

/** Whether HRV and morning-measurement values must be hidden. */
val BlindMode.hidesValues: Boolean get() = this !is BlindMode.Off

/**
 * The blind-mode switch (spec 3.11), as plain rules: the screens draw it, the tests call these. A switch request and
 * the "show values" confirmation carry the mode that was shown when the user asked; the writer ignores a request whose
 * mode is no longer current.
 */
object BlindSwitch {
    /** The switch takes taps only once the setting is known. */
    fun enabled(mode: BlindMode): Boolean = mode != BlindMode.Loading

    /**
     * Whether the confirmation asked for under [asked] is still shown under [mode]: only while that very mode is
     * current. While the setting is being read again (after the app was restarted with the dialog open) it waits;
     * once another mode shows (a new blind period, or the values already shown), it is closed.
     */
    fun confirmationShown(asked: BlindMode, mode: BlindMode): Boolean = asked == mode && mode != BlindMode.Loading

    /** Whether a confirmation asked for under [asked] is closed for good under [mode] (see [confirmationShown]). */
    fun confirmationGone(asked: BlindMode, mode: BlindMode): Boolean = mode != BlindMode.Loading && mode != asked

    /** [mode] as a string for saved state (not for storage): `on:<period>`, `off` or `unreadable`. */
    fun token(mode: BlindMode): String = when (mode) {
        is BlindMode.On -> "on:${mode.period}"
        BlindMode.Off -> "off"
        BlindMode.Unreadable -> "unreadable"
        BlindMode.Loading -> "loading"
    }

    fun fromToken(token: String): BlindMode = when {
        token == "off" -> BlindMode.Off
        token == "unreadable" -> BlindMode.Unreadable
        token.startsWith("on:") && token.length > 3 -> BlindMode.On(token.removePrefix("on:"))
        else -> BlindMode.Loading
    }
}

/**
 * The app-wide blind-mode setting, stored as `off` or `on:<period id>` under [KEY]. Until it has been read the state
 * is [BlindMode.Loading]: values hidden, nothing taken. A read that fails is retried after a short wait that grows
 * ([retryDelayMs]) and at once when asked ([readAgain]), until it succeeds; a value that was read but is not one the
 * app knows is [BlindMode.Unreadable]. Switched only through [BlindNoteWriter], so a switch never overtakes a note or
 * rating being saved.
 */
@Singleton
class HrvBlindMode internal constructor(
    private val settings: SettingDao,
    private val retryDelayMs: (attempt: Int) -> Long,
) {
    @Inject constructor(settings: SettingDao) : this(settings, ::retryDelay)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _mode = MutableStateFlow<BlindMode>(BlindMode.Loading)
    val mode: StateFlow<BlindMode> = _mode.asStateFlow()
    private val lock = Mutex()
    private val again = Channel<Unit>(Channel.CONFLATED)

    private val loaded: Job = scope.launch {
        var attempt = 0
        while (true) {
            val read = try {
                decode(settings.get(KEY))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                runCatching { Log.w(TAG, "load", e) }
                null
            }
            if (read != null) {
                lock.withLock { if (_mode.value == BlindMode.Loading) _mode.value = read }
                return@launch
            }
            attempt++
            withTimeoutOrNull(retryDelayMs(attempt)) { again.receive() }
        }
    }

    /** Reads the setting again now, if it could not be read yet (e.g. when the app comes to the front). */
    fun readAgain() {
        if (_mode.value == BlindMode.Loading) again.trySend(Unit)
    }

    /** The setting as stored, waiting until it has been read. */
    suspend fun current(): BlindMode {
        loaded.join()
        return _mode.value
    }

    /**
     * Switches blind mode on, starting a new blind period, if the setting is still [expected] and not on already;
     * returns whether it switched. Only through [BlindNoteWriter.requestBlind], which orders it behind a reveal in
     * progress.
     */
    internal suspend fun switchOn(expected: BlindMode, newPeriod: () -> String = ::newPeriodId): Boolean {
        lock.withLock {
            val now = _mode.value
            if (now != expected || now is BlindMode.On || now == BlindMode.Loading) return false
            val next = BlindMode.On(newPeriod())
            settings.put(SettingEntity(KEY, encode(next)))
            _mode.value = next
            return true
        }
    }

    /**
     * Stores `off` and then shows the values, if the setting is still [expected]; returns whether it switched. Only
     * through [BlindNoteWriter.requestBlind], after everything given while the values were hidden has been stored. If
     * storing fails, nothing changes and the values stay hidden.
     */
    internal suspend fun switchOff(expected: BlindMode): Boolean {
        lock.withLock {
            val now = _mode.value
            if (now != expected || now == BlindMode.Off || now == BlindMode.Loading) return false
            settings.put(SettingEntity(KEY, encode(BlindMode.Off)))
            _mode.value = BlindMode.Off
            return true
        }
    }

    companion object {
        const val KEY = "hrv_blind_mode"
        private const val TAG = "HrvBlindMode"

        fun newPeriodId(): String = UUID.randomUUID().toString()

        /** 0.25 s, doubling, at most 30 s. */
        fun retryDelay(attempt: Int): Long = (250L shl (attempt - 1).coerceIn(0, 7)).coerceAtMost(30_000L)

        /** The stored form; only [BlindMode.On] and [BlindMode.Off] are ever stored. */
        fun encode(mode: BlindMode): String = when (mode) {
            is BlindMode.On -> "on:${mode.period}"
            else -> "off"
        }

        /** A missing value is the default (off); one the app does not know hides values rather than show them. */
        fun decode(value: String?): BlindMode = when {
            value == null || value == "off" -> BlindMode.Off
            value.startsWith("on:") && value.length > 3 -> BlindMode.On(value.removePrefix("on:"))
            else -> BlindMode.Unreadable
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

    /**
     * The value as changed after the values could be seen (null: unchanged, none, or cleared then). Decided by the
     * edit time, not by the value: a change back to the blind value is still a later change.
     */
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

    /**
     * The note as changed after the values could be seen (null: unchanged, none, or cleared then). Like ratings,
     * decided by the edit time, not the text: changed back to the blind note is still a later change.
     */
    fun laterNote(f: NoteFields, blind: Boolean): String? = f.tracked().laterByTime(blind)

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

        /** The history of a measurement's rating as stored; what the detail screen shows. */
        fun of(m: MorningMeasurementEntity): FeelingHistory = of(m.feelingFields(), blindMeasurement = m.blindPeriod != null)
    }
}

/**
 * The history of one measurement's note, by the same rule as [FeelingHistory]: whether the note was changed after
 * the values could be seen is decided by the edit time, not the text (changed back to the blind note is a change).
 */
sealed interface NoteHistory {
    /** No note now and none written blind. */
    data object None : NoteHistory

    /** A measurement not taken blind: just its note. */
    data class Plain(val note: String) : NoteHistory

    /** Written blind and not changed since. */
    data class BlindOnly(val blind: String, val blindUtcMs: Long) : NoteHistory

    /** Written blind, then changed after the values could be seen (possibly back to the blind note). */
    data class BlindThenChanged(val blind: String, val blindUtcMs: Long, val later: String, val editedUtcMs: Long) : NoteHistory

    /** Written blind, then cleared after the values could be seen. */
    data class BlindThenCleared(val blind: String, val blindUtcMs: Long, val clearedUtcMs: Long) : NoteHistory

    /** Taken blind, but written only after the values could be seen. */
    data class AfterReveal(val note: String, val editedUtcMs: Long?) : NoteHistory

    /** Taken blind without a blind note; written later and then cleared. */
    data class ClearedAfterReveal(val clearedUtcMs: Long) : NoteHistory

    companion object {
        fun of(f: NoteFields, blindMeasurement: Boolean): NoteHistory {
            val blind = f.blindNote
            val blindAt = f.blindNoteUtcMs
            val edited = f.noteEditedUtcMs
            return when {
                !blindMeasurement -> f.note?.let { Plain(it) } ?: None
                blind == null || blindAt == null -> f.note?.let { AfterReveal(it, edited) } ?: edited?.let { ClearedAfterReveal(it) } ?: None
                edited == null -> BlindOnly(blind, blindAt)
                f.note == null -> BlindThenCleared(blind, blindAt, edited)
                else -> BlindThenChanged(blind, blindAt, f.note, edited)
            }
        }

        /** The history of a measurement's note as stored; what the detail screen shows. */
        fun of(m: MorningMeasurementEntity): NoteHistory = of(m.noteFields(), blindMeasurement = m.blindPeriod != null)
    }
}

/** The note columns of a stored measurement. */
fun MorningMeasurementEntity.noteFields() = NoteFields(note, blindNote, blindNoteUtcMs, noteEditedUtcMs)

/** The feeling-rating columns of a stored measurement. */
fun MorningMeasurementEntity.feelingFields() = FeelingFields(feeling, blindFeeling, blindFeelingUtcMs, feelingEditedUtcMs)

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
    override suspend fun read(id: String) = dao.measurement(id)?.let { it.noteFields() to it.blindPeriod }

    override suspend fun write(id: String, fields: NoteFields) =
        dao.setNote(id, fields.note, fields.blindNote, fields.blindNoteUtcMs, fields.noteEditedUtcMs)

    override suspend fun readFeeling(id: String) =
        dao.measurement(id)?.let { it.feelingFields() to it.blindPeriod }

    override suspend fun writeFeeling(id: String, fields: FeelingFields) =
        dao.setFeeling(id, fields.feeling, fields.blindFeeling, fields.blindFeelingUtcMs, fields.feelingEditedUtcMs)
}

/**
 * Saves morning notes and feeling ratings and switches blind mode. Notes and ratings are written through one ordered
 * queue, so writes finish in the order they were made (the last one wins); notes and ratings are written separately
 * (one does not overwrite the other) but by the same rules; "note" below covers both unless said otherwise. The
 * queues live with the app, so a save started while a screen closes still finishes.
 *
 * Nothing is taken while the setting is not known ([BlindMode.Loading]: not read yet, or reading failed): no note, no
 * rating, no editor text, no switch request. Otherwise, blind or not is decided when the screen hands a note over,
 * from the mode the screen showed then ("under"), never from the mode when the write runs:
 * - Given on a screen showing the values (under [BlindMode.Off]): an ordinary note, always taken.
 * - Given on a screen hiding the values: taken ("admitted") only while the setting is still the mode that screen
 *   showed and no reveal has closed admission; it is then blind for a measurement of the blind period shown (under
 *   [BlindMode.Unreadable] there is none: an ordinary note). Otherwise it is declined: nothing is stored, the call
 *   returns null, and the screen keeps showing what is stored. So a screen left over from before a reveal or a new
 *   period never stores anything as blind.
 *
 * Showing the values ([requestBlind] false, the "reveal") is one ordered operation bound to the mode shown when it was
 * asked for: (a) close admission ([revealing]; blind screens become read-only), (b) turn every editor draft not
 * handed over yet into a submission (the most recently typed last), (c) wait until every admitted note is stored,
 * retrying failed ones – if one still fails, admission reopens, the values stay hidden and the reveal fails with
 * [UnsavedNotesException] – and only then (d) store `off` once and show the values; if storing fails, admission
 * reopens, the values stay hidden and it fails with [BlindSettingNotSavedException]. Nothing is written back
 * afterwards: `off` is never stored while an admitted note is neither stored nor discarded, so the values stay hidden
 * after a restart in every state before (d). The only loss is the documented one: input still in memory when the
 * process ends.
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
    }

    /** A note or rating write, kept with its blinding and time, so a retry is classified and dated as the original. */
    private class Unsaved(val seq: Long, val change: Change, val blinding: Blinding, val nowUtcMs: Long)

    /** Writes per measurement id and kind (a note and a rating are kept apart). */
    private data class Key(val id: String, val rating: Boolean)

    private val unsavedNotes = mutableMapOf<Key, Unsaved>() // failed writes; touched only inside [writeQueue]
    private val nextSeq = AtomicLong()
    private val nextEditor = AtomicLong()

    /** One opened note editor of one measurement. */
    private data class EditorKey(val editor: Long, val id: String)

    /**
     * What a blind note editor holds: the field text, the text last handed over (or stored), the mode it was typed
     * under, and when it was last typed into ([typed], growing), so a reveal hands over the latest typing last.
     * [discarding]: a discard of this editor is under way; its text is not handed over.
     */
    private class Draft(var text: String, var reference: String, var under: BlindMode, var typed: Long, var discarding: Boolean = false)

    /**
     * Guards admission, [closed], [drafts], [inFlight] and the published states ([_writes], [_feelingWrites],
     * [_storedFeelings], so a decision sees them consistently); held only briefly and never across a suspension.
     */
    private val lock = Any()
    private var closed = false
    private val drafts = mutableMapOf<EditorKey, Draft>()
    private var typing = 0L

    /** Submissions queued and not finished yet, per measurement and kind. */
    private val inFlight = mutableMapOf<Key, Int>()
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
     * app process ends is lost; the editor's field (saved state) keeps the text where Android restores it.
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

    /** Under [lock]. */
    private fun publish(id: String, n: Unsaved, status: NoteWrite.Status) = when (val c = n.change) {
        is Change.Note -> _writes.update { NoteWrite.record(it, id, NoteWrite(n.seq, c.text, status)) }
        is Change.Rating -> _feelingWrites.update { FeelingWrite.record(it, id, FeelingWrite(n.seq, c.feeling, status)) }
    }

    /** Under [lock]: [n] is in storage now. */
    private fun publishStored(id: String, n: Unsaved) {
        val c = n.change
        if (c is Change.Rating) _storedFeelings.update { it + (id to c.feeling) }
        publish(id, n, NoteWrite.Status.STORED)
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
     * A tap on point [feeling] of the rating scale (null: "clear") of measurement [id], whose rating was [loaded] from
     * the database. Whether it changes anything is decided here, at once and against the writer's own latest state
     * (see [feelingPickerState]): not if that rating is shown already, unless it failed to save (then the tap saves it
     * again). Returns the submission, or null if there was nothing to save or it was declined.
     */
    fun tapFeeling(id: String, feeling: Int?, loaded: Int?, under: BlindMode): NoteSubmission? {
        require(feeling == null || feeling in Feeling.RANGE) { "feeling $feeling outside ${Feeling.RANGE}" }
        return synchronized(lock) {
            val latest = _feelingWrites.value[id]
            val now = feelingPickerState(id, loaded, _storedFeelings.value, latest?.seq, latest)
            if (feelingTapSubmits(feeling, now)) submitLocked(id, Change.Rating(feeling), under) else null
        }
    }

    /** A new note editor; its number keeps its draft apart from any other editor's, also of the same measurement. */
    fun openEditor(): Long = nextEditor.incrementAndGet()

    /**
     * Blind note editor [editor] of measurement [id] hands over its field [text] as the user types, with the mode its
     * screen shows ([under]); [reference] is what the editor knows to be stored or handed over already, used when the
     * writer does not know the editor yet (afterwards the writer keeps track itself). Kept in memory, so a reveal can
     * store it first (as blind) before any value shows. Returns false if not admitted (see the class) or while a
     * discard of this editor runs: the editor then leaves its field as it was, so no text is ever typed on screen that
     * the writer does not know about.
     */
    fun draft(editor: Long, id: String, text: String, reference: String, under: BlindMode): Boolean {
        synchronized(lock) {
            if (admitLocked(under) == null) return false
            val key = EditorKey(editor, id)
            val old = drafts[key]
            if (old == null) {
                drafts[key] = Draft(text, reference, under, ++typing)
                return true
            }
            if (old.discarding) return false
            if (old.text != text) old.typed = ++typing
            old.text = text
            old.under = under
            return true
        }
    }

    /**
     * Editor [editor] of [id] is gone: hands over its draft if it holds text not handed over yet (admitted or declined
     * like any note) and forgets it. Another editor's draft is untouched. A draft a reveal already took, or one being
     * discarded, has nothing left to hand over.
     */
    fun closeDraft(editor: Long, id: String): NoteSubmission? {
        synchronized(lock) {
            val d = drafts.remove(EditorKey(editor, id)) ?: return null
            return if (d.discarding || d.text == d.reference) null else submitLocked(id, Change.Note(d.text), d.under)
        }
    }

    /** Whether a note given on a screen showing [under] is admitted now, and how it counts. Under [lock]. */
    private fun admitLocked(under: BlindMode): Blinding? {
        val now = blindMode.mode.value
        // While the setting is not known nothing is taken: there is nothing to classify it by.
        if (now == BlindMode.Loading || under == BlindMode.Loading) return null
        if (under == BlindMode.Off) return Blinding.No
        if (closed || under != now) return null // a reveal is under way, or a screen left over
        return if (now is BlindMode.On) Blinding.In(now.period) else Blinding.No
    }

    private fun submitLocked(id: String, change: Change, under: BlindMode): NoteSubmission? {
        val blinding = admitLocked(under) ?: return null
        return enqueueLocked(id, change, blinding)
    }

    private fun enqueueLocked(id: String, change: Change, blinding: Blinding): NoteSubmission {
        val key = Key(id, change is Change.Rating)
        val pending = Unsaved(nextSeq.incrementAndGet(), change, blinding, clock())
        // Handed over now: an editor of this measurement holding this very text has nothing left to hand over.
        if (change is Change.Note) {
            for ((k, d) in drafts) if (k.id == id && d.text == change.text.orEmpty()) d.reference = d.text
        }
        publish(id, pending, NoteWrite.Status.SAVING)
        inFlight[key] = (inFlight[key] ?: 0) + 1
        val done = enqueue(writeQueue) {
            // The same change as a failed write still pending is its retry: classified and dated like the original.
            val retried = unsavedNotes[key]?.takeIf { it.change == change }
            val n = retried?.let { Unsaved(pending.seq, change, it.blinding, it.nowUtcMs) } ?: pending
            // The outcome and "no longer in flight" are published together, so a discard sees both or neither.
            try {
                write(id, n)
                unsavedNotes.remove(key)
                synchronized(lock) {
                    publishStored(id, n)
                    landedLocked(key)
                }
            } catch (e: Throwable) {
                unsavedNotes[key] = n
                synchronized(lock) {
                    publish(id, n, NoteWrite.Status.FAILED)
                    landedLocked(key)
                }
                throw e
            }
        }
        return NoteSubmission(pending.seq, done)
    }

    /** Under [lock]: one submission of [key] has finished (stored or failed). */
    private fun landedLocked(key: Key) {
        val left = (inFlight[key] ?: 1) - 1
        if (left > 0) inFlight[key] = left else inFlight.remove(key)
    }

    /**
     * Drops the failed note write of [id] for editor [editor], so it no longer blocks showing the values; the stored
     * note stays as it was. Refused (null) while a reveal has closed admission or a write of this note is still under
     * way (it may yet store the text: the editor then shows the outcome of that write). Otherwise the result is the
     * note as stored, read after the drop: the editor puts exactly that into its field only then, and its draft is
     * reset to it, so nothing of the discarded text is handed over later.
     */
    fun discard(editor: Long, id: String): Deferred<Result<String?>>? {
        val key = Key(id, rating = false)
        val ek = EditorKey(editor, id)
        synchronized(lock) {
            if (closed || (inFlight[key] ?: 0) > 0) return null
            drafts[ek]?.discarding = true
        }
        return enqueue(writeQueue) {
            try {
                val stored = storage.read(id)?.first?.note
                val dropped = unsavedNotes.remove(key)
                synchronized(lock) {
                    dropped?.let { publish(id, it, NoteWrite.Status.DISCARDED) }
                    drafts[ek]?.let {
                        it.text = stored.orEmpty()
                        it.reference = it.text
                    }
                }
                stored
            } finally {
                synchronized(lock) { drafts[ek]?.discarding = false }
            }
        }
    }

    /**
     * Drops the failed rating write of [id], like [discard]: refused (null) while admission is closed or a write of
     * this rating is under way; the stored rating stays as it was.
     */
    fun discardFeeling(id: String): Deferred<Result<Unit>>? {
        val key = Key(id, rating = true)
        synchronized(lock) { if (closed || (inFlight[key] ?: 0) > 0) return null }
        return enqueue(writeQueue) {
            val dropped = unsavedNotes.remove(key) ?: return@enqueue
            synchronized(lock) { publish(id, dropped, NoteWrite.Status.DISCARDED) }
        }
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
            }
        }
    }

    /** Retries every failed note and rating write, oldest first; true when none is left. */
    private suspend fun flushUnsaved(): Boolean {
        for ((key, n) in unsavedNotes.toList().sortedBy { it.second.seq }) {
            if (runCatching { write(key.id, n) }.isSuccess) {
                unsavedNotes.remove(key)
                synchronized(lock) { publishStored(key.id, n) }
            }
        }
        return unsavedNotes.isEmpty()
    }

    /**
     * Switches blind mode in the order asked for, bound to the mode shown when the user asked ([seen]): if that is no
     * longer the setting when the request runs (switched on again meanwhile, or an earlier reveal already showed the
     * values), it does nothing. Switching on starts a new blind period. Switching off is the reveal described at the
     * class. Declined at once ([DeclinedException]) while the setting is not known: no switch is taken then.
     */
    fun requestBlind(on: Boolean, seen: BlindMode): Deferred<Result<Unit>> {
        if (seen == BlindMode.Loading || blindMode.mode.value == BlindMode.Loading) {
            return CompletableDeferred(Result.failure(DeclinedException()))
        }
        return enqueue(switchQueue) { if (on) switchOn(seen) else reveal(seen) }
    }

    /** [requestBlind], waiting for the outcome. */
    suspend fun setBlind(on: Boolean, seen: BlindMode): Result<Unit> = requestBlind(on, seen).await()

    private suspend fun switchOn(seen: BlindMode) {
        try {
            blindMode.switchOn(seen)
        } catch (e: Exception) {
            throw BlindSettingNotSavedException(e)
        }
    }

    private suspend fun reveal(seen: BlindMode) {
        val from = blindMode.mode.value
        if (from != seen || from == BlindMode.Off || from == BlindMode.Loading) return
        val drained = synchronized(lock) {
            // (b) Text an editor holds that was not handed over yet is handed over now, as typed under hidden values;
            // the most recently typed last, so it is the one that stays (last edit wins).
            for ((k, d) in drafts.entries.sortedBy { it.value.typed }) {
                if (d.discarding || d.text == d.reference) continue
                val blinding = admitLocked(d.under) ?: continue // typed under another mode: declined at closeDraft
                enqueueLocked(k.id, Change.Note(d.text), blinding)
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

/**
 * One opened note editor of measurement [id]: what is in its field and how that relates to the writer. Plain code;
 * the composable only draws it (spec 3.11).
 *
 * The field starts from the text Android restored ([restored], after rotation or a restart of the app), else from the
 * latest submission still saving or failed in this process, else from the stored note [stored]. What counts as
 * handed over ("reference") is never a restored value: it is that open submission's text, else the stored note. So
 * restored text that differs is unsaved: the screen says so and, with [handsOver] (the blind screen), it is a draft
 * the writer knows once the screen shows a known mode ([show]) – a reveal then stores it before any value shows.
 */
class NoteEditorSession internal constructor(
    private val writer: BlindNoteWriter,
    val id: String,
    restored: String?,
    stored: String?,
    private val handsOver: Boolean,
) {
    private val editor = writer.openEditor()
    private val open = writer.writes.value[id]?.takeIf { it.status == NoteWrite.Status.SAVING || it.status == NoteWrite.Status.FAILED }
    private var reference: String = if (open != null) open.text.orEmpty() else stored.orEmpty()

    /** The field text. Only the user changes it ([type]), and an acknowledged [discard]. */
    var field: String by mutableStateOf(restored ?: reference)
        private set

    /** The number of this editor's latest submission, null for none. */
    var latest: Long? by mutableStateOf(open?.seq)
        private set

    /** A discard is under way: the field takes no input until the writer answers. */
    var discarding: Boolean by mutableStateOf(false)
        private set

    /**
     * The screen shows [under] now (first drawing, and whenever that changes): a blind editor hands its field to the
     * writer, also text restored after a restart. Declined while the setting is not known; shown again once it is.
     */
    fun show(under: BlindMode) {
        if (handsOver) writer.draft(editor, id, field, reference, under)
    }

    /** The user typed: taken into the field only if the writer takes it (blind screen) and no discard runs. */
    fun type(text: String, under: BlindMode): Boolean {
        if (discarding) return false
        if (handsOver && !writer.draft(editor, id, text, reference, under)) return false
        field = text
        return true
    }

    /** "Save": hands the field over; false if declined. */
    fun save(under: BlindMode): Boolean {
        val s = writer.submit(id, field, under) ?: return false
        reference = field
        latest = s.seq
        return true
    }

    /** The writer published [w]: a submission of exactly the field text made for this editor (a reveal's hand-over) counts as its own. */
    fun onWrite(w: NoteWrite?) {
        if (w == null) return
        val mine = latest
        if ((mine == null || w.seq > mine) && w.status != NoteWrite.Status.DISCARDED && w.text.orEmpty() == field) {
            latest = w.seq
            reference = field
        }
    }

    /**
     * "Discard unsaved text": asks the writer; only once it acknowledges is the field set to the note as stored then.
     * Returns false if refused (a reveal or a write of this note under way – the screen then shows its outcome) or
     * failed (the field stays as it was).
     */
    suspend fun discard(): Boolean {
        val ack = writer.discard(editor, id) ?: return false
        discarding = true
        try {
            val stored = ack.await().getOrElse { return false }
            field = stored.orEmpty()
            reference = field
            return true
        } finally {
            discarding = false
        }
    }

    /** The editor is gone: a blind editor hands over text not handed over yet. */
    fun close() {
        if (handsOver) writer.closeDraft(editor, id)
    }

    /** What to say under the field, against the note as stored now ([stored]) and the writer's latest [write]. */
    fun status(stored: String?, write: NoteWrite?): NoteStatus = noteStatus(field, stored.orEmpty(), latest, write)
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

/**
 * A note, rating or switch request not taken: given on a screen left over from before a reveal or a new blind period,
 * or while the setting was not known yet. Nothing is stored.
 */
class DeclinedException : Exception("given on a screen that no longer matches blind mode, or before the setting was read")
