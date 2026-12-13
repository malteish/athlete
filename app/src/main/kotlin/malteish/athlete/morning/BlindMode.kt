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

    /** Writes the note columns; false if the measurement does not exist (any more). */
    suspend fun write(id: String, fields: NoteFields): Boolean

    /** The feeling columns and the blind period of a measurement, or null if it does not exist. */
    suspend fun readFeeling(id: String): Pair<FeelingFields, String?>?

    /** Writes the feeling columns; false if the measurement does not exist (any more). */
    suspend fun writeFeeling(id: String, fields: FeelingFields): Boolean
}

private class DaoNoteStorage(private val dao: MorningDao) : NoteStorage {
    override suspend fun read(id: String) = dao.measurement(id)?.let { it.noteFields() to it.blindPeriod }

    override suspend fun write(id: String, fields: NoteFields) =
        dao.setNote(id, fields.note, fields.blindNote, fields.blindNoteUtcMs, fields.noteEditedUtcMs) > 0

    override suspend fun readFeeling(id: String) =
        dao.measurement(id)?.let { it.feelingFields() to it.blindPeriod }

    override suspend fun writeFeeling(id: String, fields: FeelingFields) =
        dao.setFeeling(id, fields.feeling, fields.blindFeeling, fields.blindFeelingUtcMs, fields.feelingEditedUtcMs) > 0
}

/** Blind or not, fixed when a note is admitted. */
internal sealed interface Blinding {
    /** An ordinary note. */
    data object No : Blinding

    /** Given while the values of blind period [period] were hidden. */
    data class In(val period: String) : Blinding
}

/** What a write changes: the note text or the feeling rating of a measurement. */
internal sealed interface Change {
    data class Note(val text: String?) : Change

    data class Rating(val feeling: Int?) : Change
}

/** A note or rating write, kept with its blinding and time, so a retry is classified and dated as the original. */
internal class Unsaved(val seq: Long, val change: Change, val blinding: Blinding, val nowUtcMs: Long)

/**
 * The one note editing session of a measurement (spec 3.11). It lives in [BlindNoteWriter], not in a screen: every
 * screen showing that measurement's note – also one recreated after rotation – is a view of this session
 * ([NoteEditorView]); it shows [text] and [status] and sends typing, save, retry and discard here. So two views always
 * show the same text, and what a discard or a reveal did to it is what every view shows. Its state is changed only by
 * the writer, under the writer's lock.
 */
class NoteSession internal constructor(val id: String, stored: String) {
    /** The text every view of this measurement shows. */
    var text: String by mutableStateOf(stored)
        internal set

    /** What the views say under the field. */
    var status: NoteStatus by mutableStateOf(NoteStatus.NONE)
        internal set

    /** A discard is under way: no typing until the writer answers. */
    var discarding: Boolean by mutableStateOf(false)
        internal set

    /** The measurement no longer exists: nothing was stored; the views say so and close. */
    var deleted: Boolean by mutableStateOf(false)
        internal set

    /** The text stored, or of the latest submission (in flight, stored or failed). [text] differing from it is unsaved. */
    internal var reference: String = stored

    /** The mode [text] was last typed under: hiding the values, it is a blind draft the writer hands over itself. */
    internal var under: BlindMode = BlindMode.Off
    internal var latest: Long? = null
    internal var latestStatus: NoteWrite.Status? = null

    /** The latest submission, if it failed and nothing newer was stored since; blocks a reveal until stored or discarded. */
    internal var failed: Unsaved? = null
    internal var inFlight = 0
    internal var views = 0

    internal val dirty: Boolean get() = text != reference
}

/**
 * Saves morning notes and feeling ratings and switches blind mode. Notes and ratings are written through one ordered
 * queue, so writes finish in the order they were made (the last one wins); notes and ratings are written separately
 * (one does not overwrite the other) but by the same rules; "note" below covers both unless said otherwise. The
 * queues live with the app, so a save started while a screen closes still finishes.
 *
 * A note is edited in exactly one [NoteSession] per measurement, held here; screens are views of it.
 *
 * Nothing is taken while the setting is not known ([BlindMode.Loading]: not read yet, or reading failed): no note, no
 * rating, no typing, no switch request. Otherwise, blind or not is decided when the screen hands input over, from the
 * mode the screen showed then ("under"), never from the mode when the write runs:
 * - Given on a screen showing the values (under [BlindMode.Off]): an ordinary note, always taken.
 * - Given on a screen hiding the values: taken ("admitted") only while the setting is still the mode that screen
 *   showed and no reveal has closed admission; it is then blind for a measurement of the blind period shown (under
 *   [BlindMode.Unreadable] there is none: an ordinary note). Otherwise it is declined: nothing is taken, and the
 *   screen keeps showing what it showed. So a screen left over from before a reveal or a new period never stores
 *   anything as blind.
 *
 * Showing the values ([requestBlind] false, the "reveal") is one ordered operation bound to the mode shown when it was
 * asked for: (a) close admission ([revealing]; blind screens become read-only), (b) hand over every session whose text
 * typed under hidden values is not handed over yet, (c) wait until every admitted note is stored, retrying failed ones
 * – if one still fails, admission reopens, the values stay hidden and the reveal fails with [UnsavedNotesException] –
 * and only then (d) store `off` once and show the values; if storing fails, admission reopens, the values stay hidden
 * and it fails with [BlindSettingNotSavedException]. Nothing is written back afterwards: `off` is never stored while
 * an admitted note is neither stored nor discarded, so the values stay hidden after a restart in every state before
 * (d). A write to a measurement deleted meanwhile stores nothing, is reported as such ([MeasurementDeletedException],
 * [NoteWrite.Status.DELETED]) and does not block a reveal. The only loss is the documented one: input still in memory
 * when the process ends.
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

    private val nextSeq = AtomicLong()

    /**
     * Guards admission, [closed], the note sessions, the rating state and the published states, so a decision sees
     * them consistently; held only briefly and never across a suspension.
     */
    private val lock = Any()
    private var closed = false
    private val sessions = mutableMapOf<String, NoteSession>()

    /** Restored text a view could not hand over before it closed (see [NoteEditorView]); offered to the next view. */
    private val parked = mutableMapOf<String, String>()

    /** Failed rating writes per measurement. */
    private val failedRatings = mutableMapOf<String, Unsaved>()

    /** Rating submissions queued and not finished yet, per measurement. */
    private val ratingsInFlight = mutableMapOf<String, Int>()
    private val _revealing = MutableStateFlow(false)
    private val _admission = MutableStateFlow(0L)

    private val _storedFeelings = MutableStateFlow<Map<String, Int?>>(emptyMap())
    private val _writes = MutableStateFlow<Map<String, NoteWrite>>(emptyMap())
    private val _feelingWrites = MutableStateFlow<Map<String, FeelingWrite>>(emptyMap())

    /**
     * True while a reveal has closed admission and waits for notes to be stored: blind screens show that the values
     * are about to be shown and take no input (a note or rating given anyway is declined).
     */
    val revealing: StateFlow<Boolean> = _revealing.asStateFlow()

    /**
     * Grows at every change of admission (a reveal closing or reopening it) and at the end of every discard: a view
     * holding input the writer declined offers it again at every new value. Never the same value for two states, so
     * a view cannot miss a reopening, however quickly it follows the closing.
     */
    val admission: StateFlow<Long> = _admission.asStateFlow()

    /** The latest note submission per measurement id with its outcome (see [NoteWrite]). Kept in memory only. */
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

    /** Whether a note given on a screen showing [under] is admitted now, and how it counts. Under [lock]. */
    private fun admitLocked(under: BlindMode): Blinding? {
        val now = blindMode.mode.value
        // While the setting is not known nothing is taken: there is nothing to classify it by.
        if (now == BlindMode.Loading || under == BlindMode.Loading) return null
        if (under == BlindMode.Off) return Blinding.No
        if (closed || under != now) return null // a reveal is under way, or a screen left over
        return if (now is BlindMode.On) Blinding.In(now.period) else Blinding.No
    }

    // ---- Note sessions -------------------------------------------------------------------------------------------

    /**
     * A view of measurement [id] opens. If the writer has a session for it, the view joins it: [restored] (saved
     * state) is ignored, because the session is newer than anything saved. Otherwise a new session starts from the
     * stored note [stored], and restored text that differs (after the process ended) – or text a view parked – is
     * returned as the seed the view offers ([seed]). Under [lock].
     */
    internal fun attach(id: String, stored: String?, restored: String?): Pair<NoteSession, String?> {
        synchronized(lock) {
            val existing = sessions[id]
            if (existing != null) {
                existing.views++
                return existing to null
            }
            val s = NoteSession(id, stored.orEmpty())
            s.views = 1
            sessions[id] = s
            val seed = (restored ?: parked[id])?.takeIf { it != s.text }
            parked.remove(id)
            return s to seed
        }
    }

    /**
     * A view of [s] closed. When it was the last one: text typed under hidden values and not handed over yet is
     * handed over (admitted or declined like any note); a session with nothing left to do is dropped (text typed on a
     * screen showing the values and never saved goes with it, as before).
     */
    internal fun detach(s: NoteSession) = synchronized(lock) {
        s.views--
        if (s.views > 0 || s.deleted) return@synchronized
        if (s.dirty && !s.discarding && s.under.hidesValues) admitLocked(s.under)?.let { enqueueNoteLocked(s, it) }
        dropIfIdleLocked(s)
    }

    /** Under [lock]: forgets [s] if no view shows it and it holds nothing unsaved, nothing in flight. */
    private fun dropIfIdleLocked(s: NoteSession) {
        val idle = s.views <= 0 && s.inFlight == 0 && s.failed == null && !s.discarding && (!s.dirty || !s.under.hidesValues)
        if (idle && sessions[s.id] === s) sessions.remove(s.id)
    }

    /** A view keeps restored text the writer declined and could not offer again before it closed. */
    internal fun park(id: String, text: String) = synchronized(lock) { parked[id] = text }

    /**
     * Restored text [text] offered by a view showing [under] (see [attach]): taken like typing; false if declined
     * (the view keeps it and offers it again at the next change of mode or [admission]).
     */
    internal fun seed(s: NoteSession, text: String, under: BlindMode): Boolean = type(s, text, under)

    /**
     * The user typed [text] into a view of [s] showing [under]: taken only if admitted (see the class), never while
     * a discard runs or after the measurement was deleted. Typed under hidden values it is a blind draft: a reveal
     * stores it before any value shows.
     */
    internal fun type(s: NoteSession, text: String, under: BlindMode): Boolean = synchronized(lock) {
        if (s.deleted || s.discarding || admitLocked(under) == null) return@synchronized false
        s.text = text
        s.under = under
        refreshLocked(s)
        true
    }

    /** "Save" (also "save again" after a failure) in a view of [s] showing [under]: hands the text over; null if declined. */
    internal fun save(s: NoteSession, under: BlindMode): NoteSubmission? = synchronized(lock) {
        if (s.deleted || s.discarding) return@synchronized null
        val blinding = admitLocked(under) ?: return@synchronized null
        enqueueNoteLocked(s, blinding)
    }

    /** Under [lock]: the status every view of [s] shows. */
    private fun refreshLocked(s: NoteSession) {
        s.status = when {
            s.latestStatus == NoteWrite.Status.SAVING -> NoteStatus.SAVING
            s.failed != null -> NoteStatus.FAILED
            s.dirty -> NoteStatus.UNSAVED
            s.latestStatus == NoteWrite.Status.STORED -> NoteStatus.SAVED
            else -> NoteStatus.NONE
        }
    }

    /** Under [lock]: [s] belongs to a measurement that no longer exists; its views close. */
    private fun deletedLocked(s: NoteSession) {
        s.deleted = true
        s.failed = null
        if (sessions[s.id] === s) sessions.remove(s.id)
        parked.remove(s.id)
    }

    /** Under [lock]: queues the text of [s] as its newest submission. */
    private fun enqueueNoteLocked(s: NoteSession, blinding: Blinding): NoteSubmission {
        val id = s.id
        val change = Change.Note(s.text)
        val pending = Unsaved(nextSeq.incrementAndGet(), change, blinding, clock())
        s.reference = s.text
        s.latest = pending.seq
        s.latestStatus = NoteWrite.Status.SAVING
        s.inFlight++
        publish(id, pending, NoteWrite.Status.SAVING)
        refreshLocked(s)
        val done = enqueue(writeQueue) {
            // The same change as the failed write still pending is its retry: classified and dated like the original.
            val retried = synchronized(lock) { s.failed?.takeIf { it.change == change } }
            val n = retried?.let { Unsaved(pending.seq, change, it.blinding, it.nowUtcMs) } ?: pending
            val outcome = runCatching { write(id, n) }
            synchronized(lock) {
                s.inFlight--
                landedLocked(s, n, outcome)
                dropIfIdleLocked(s)
            }
            if (!outcome.getOrThrow()) throw MeasurementDeletedException()
        }
        return NoteSubmission(pending.seq, done)
    }

    /** Under [lock]: write [n] of [s] has ended with [outcome] (true: stored; false: the measurement is gone). */
    private fun landedLocked(s: NoteSession, n: Unsaved, outcome: Result<Boolean>) {
        val status = when {
            outcome.isFailure -> NoteWrite.Status.FAILED
            outcome.getOrThrow() -> NoteWrite.Status.STORED
            else -> NoteWrite.Status.DELETED
        }
        when (status) {
            NoteWrite.Status.FAILED -> s.failed = n
            NoteWrite.Status.STORED -> s.failed = null // anything older that failed is superseded by what is stored now
            else -> deletedLocked(s)
        }
        if (s.latest == n.seq) s.latestStatus = status
        publish(s.id, n, status)
        refreshLocked(s)
    }

    /**
     * "Discard unsaved text" in a view of [s]: drops its failed write, so it no longer blocks showing the values, and
     * sets the session's text to the note as stored, read after the drop – what every view then shows. Refused (null)
     * while a reveal has closed admission, a write of this note is still under way (it may yet store the text), or a
     * discard already runs.
     */
    internal fun discard(s: NoteSession): Deferred<Result<Unit>>? {
        synchronized(lock) {
            if (closed || s.inFlight > 0 || s.discarding || s.deleted) return null
            s.discarding = true
        }
        return enqueue(writeQueue) {
            try {
                val row = storage.read(s.id)
                synchronized(lock) {
                    val dropped = s.failed
                    s.failed = null
                    if (row == null) {
                        deletedLocked(s)
                        dropped?.let { publish(s.id, it, NoteWrite.Status.DELETED) }
                    } else {
                        s.text = row.first.note.orEmpty()
                        s.reference = s.text
                        dropped?.let {
                            publish(s.id, it, NoteWrite.Status.DISCARDED)
                            if (s.latest == it.seq) s.latestStatus = NoteWrite.Status.DISCARDED
                        }
                    }
                }
            } finally {
                synchronized(lock) {
                    s.discarding = false
                    refreshLocked(s)
                    dropIfIdleLocked(s)
                    _admission.update { it + 1 }
                }
            }
        }
    }

    // ---- Ratings -------------------------------------------------------------------------------------------------

    /** Saves the feeling rating of measurement [id] (null clears it), given on a screen showing [under]. */
    fun saveFeeling(id: String, feeling: Int?, under: BlindMode): Deferred<Result<Unit>> =
        submitFeeling(id, feeling, under)?.done ?: CompletableDeferred(Result.failure(DeclinedException()))

    /** Like [saveFeeling], with the submission's number, by which its outcome appears in [feelingWrites]; null if declined. */
    fun submitFeeling(id: String, feeling: Int?, under: BlindMode): NoteSubmission? {
        require(feeling == null || feeling in Feeling.RANGE) { "feeling $feeling outside ${Feeling.RANGE}" }
        return synchronized(lock) { admitLocked(under)?.let { enqueueRatingLocked(id, feeling, it) } }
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
            if (!feelingTapSubmits(feeling, now)) return@synchronized null
            admitLocked(under)?.let { enqueueRatingLocked(id, feeling, it) }
        }
    }

    private fun enqueueRatingLocked(id: String, feeling: Int?, blinding: Blinding): NoteSubmission {
        val change = Change.Rating(feeling)
        val pending = Unsaved(nextSeq.incrementAndGet(), change, blinding, clock())
        publish(id, pending, NoteWrite.Status.SAVING)
        ratingsInFlight[id] = (ratingsInFlight[id] ?: 0) + 1
        val done = enqueue(writeQueue) {
            val retried = synchronized(lock) { failedRatings[id]?.takeIf { it.change == change } }
            val n = retried?.let { Unsaved(pending.seq, change, it.blinding, it.nowUtcMs) } ?: pending
            val outcome = runCatching { write(id, n) }
            synchronized(lock) {
                val left = (ratingsInFlight[id] ?: 1) - 1
                if (left > 0) ratingsInFlight[id] = left else ratingsInFlight.remove(id)
                ratingLandedLocked(id, n, outcome)
            }
            if (!outcome.getOrThrow()) throw MeasurementDeletedException()
        }
        return NoteSubmission(pending.seq, done)
    }

    /** Under [lock]: rating write [n] of [id] has ended with [outcome] (true: stored; false: the measurement is gone). */
    private fun ratingLandedLocked(id: String, n: Unsaved, outcome: Result<Boolean>) {
        when {
            outcome.isFailure -> {
                failedRatings[id] = n
                publish(id, n, NoteWrite.Status.FAILED)
            }
            outcome.getOrThrow() -> {
                failedRatings.remove(id)
                _storedFeelings.update { it + (id to (n.change as Change.Rating).feeling) }
                publish(id, n, NoteWrite.Status.STORED)
            }
            else -> {
                failedRatings.remove(id)
                publish(id, n, NoteWrite.Status.DELETED)
            }
        }
    }

    /**
     * Drops the failed rating write of [id], so it no longer blocks showing the values; the stored rating stays as it
     * was. Refused (null) while admission is closed or a write of this rating is under way.
     */
    fun discardFeeling(id: String): Deferred<Result<Unit>>? {
        synchronized(lock) { if (closed || (ratingsInFlight[id] ?: 0) > 0) return null }
        return enqueue(writeQueue) {
            synchronized(lock) {
                val dropped = failedRatings.remove(id) ?: return@synchronized
                publish(id, dropped, NoteWrite.Status.DISCARDED)
            }
        }
    }

    // ---- Writing and switching -----------------------------------------------------------------------------------

    /** Writes [n]; false if the measurement does not exist (nothing is stored then). */
    private suspend fun write(id: String, n: Unsaved): Boolean {
        val blindPeriod = (n.blinding as? Blinding.In)?.period
        return when (val c = n.change) {
            is Change.Note -> {
                val (fields, period) = storage.read(id) ?: return false
                val next = BlindNotes.update(fields, c.text, blindPeriod != null && period == blindPeriod, n.nowUtcMs)
                next == fields || storage.write(id, next)
            }
            is Change.Rating -> {
                val (fields, period) = storage.readFeeling(id) ?: return false
                val next = BlindNotes.updateFeeling(fields, c.feeling, blindPeriod != null && period == blindPeriod, n.nowUtcMs)
                next == fields || storage.writeFeeling(id, next)
            }
        }
    }

    /** Retries every failed note and rating write, oldest first; true when none is left. Runs in [writeQueue]. */
    private suspend fun flushUnsaved(): Boolean {
        val notes = synchronized(lock) { sessions.values.mapNotNull { s -> s.failed?.let { s to it } } }
        val ratings = synchronized(lock) { failedRatings.toList() }
        val all: List<Triple<String, Unsaved, NoteSession?>> = notes.map { (s, n) -> Triple(s.id, n, s) } + ratings.map { (id, n) -> Triple(id, n, null) }
        for ((id, n, s) in all.sortedBy { it.second.seq }) {
            val outcome = runCatching { write(id, n) }
            if (outcome.isFailure) continue
            synchronized(lock) {
                if (s != null) {
                    landedLocked(s, n, outcome)
                    dropIfIdleLocked(s)
                } else {
                    ratingLandedLocked(id, n, outcome)
                }
            }
        }
        return synchronized(lock) { sessions.values.none { it.failed != null } && failedRatings.isEmpty() }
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
            // (b) Text typed under hidden values and not handed over yet is handed over now, as typed then.
            for (s in sessions.values.toList()) {
                if (s.deleted || s.discarding || !s.dirty || !s.under.hidesValues) continue
                val blinding = admitLocked(s.under) ?: continue // typed under another mode: never admitted now
                enqueueNoteLocked(s, blinding)
            }
            // Restored text a view parked without ever handing it over (screen left before the setting was read) is
            // handed over too, as typed under the mode being revealed; a failure blocks the reveal like any other.
            for ((id, text) in parked.toList()) {
                parked.remove(id)
                val existing = sessions[id]
                // A session with newer text or work of its own wins over the parked text.
                if (existing != null && (existing.deleted || existing.discarding || existing.dirty || existing.inFlight > 0 || existing.failed != null)) continue
                val blinding = admitLocked(from) ?: continue
                val s = existing ?: NoteSession(id, "").also { sessions[id] = it }
                if (s.text == text && existing != null) continue
                s.text = text
                s.under = from
                enqueueNoteLocked(s, blinding)
            }
            // (a) From now on nothing more is admitted under hidden values; (c) everything admitted is queued before this.
            closed = true
            _revealing.value = true
            _admission.update { it + 1 }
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
                _admission.update { it + 1 }
            }
        }
    }
}

/**
 * One view of the note of measurement [id]: a screen (or a screen recreated after rotation) showing the writer's one
 * [NoteSession] of that measurement. Plain code; the composable only draws it (spec 3.11).
 *
 * The field shows the session's text. Saved state is used for one thing only: after the process ended, the writer
 * has no session, and text Android restored ([restored]) that differs from the stored note is offered to the new
 * session as an unsaved draft ([show]). Until the writer takes it (it declines while the setting is not read, during
 * a reveal, or on a screen left over), the view keeps it, shows it as not saved, and offers it again at every change
 * of the mode shown or of [BlindNoteWriter.admission]; it is never dropped silently (a view closing with it parks it
 * for the next view of the measurement, and a reveal hands parked text over itself before any value shows).
 */
class NoteEditorView internal constructor(private val writer: BlindNoteWriter, val id: String, stored: String?, restored: String?) {
    val session: NoteSession

    /** Restored text the writer has not taken yet. */
    var seed: String? by mutableStateOf(null)
        private set

    private var closed = false

    init {
        val (s, offered) = writer.attach(id, stored, restored)
        session = s
        seed = offered
    }

    /** The field text. */
    val field: String get() = seed ?: session.text

    /** What to say under the field. */
    val status: NoteStatus get() = if (seed != null) NoteStatus.UNSAVED else session.status

    /** A discard is under way: the field takes no input until the writer answers. */
    val discarding: Boolean get() = session.discarding

    /**
     * What goes into saved state: the field text, but nothing while a discard runs – the text is about to be dropped,
     * and a view recreated after the discard finished must not bring it back as a restored draft.
     */
    val saved: String? get() = if (discarding) null else this.field

    /** The measurement no longer exists. */
    val deleted: Boolean get() = session.deleted

    /** The screen shows [under] now, or admission changed: restored text not taken yet is offered again. */
    fun show(under: BlindMode) {
        val s = seed ?: return
        if (writer.seed(session, s, under)) seed = null
    }

    /** The user typed: taken into the session (and so into the field) only if the writer takes it. */
    fun type(text: String, under: BlindMode): Boolean {
        if (!writer.type(session, text, under)) return false
        seed = null
        return true
    }

    /** "Save" or "save again": hands the field over; false if declined. */
    fun save(under: BlindMode): Boolean {
        seed?.let { if (!writer.seed(session, it, under)) return false }
        seed = null
        return writer.save(session, under) != null
    }

    /** "Discard unsaved text": true once the writer has dropped the failed write and set the text to the stored note. */
    suspend fun discard(): Boolean = writer.discard(session)?.await()?.isSuccess ?: false

    /** The view is gone (screen left, or recreated). */
    fun close() {
        if (closed) return
        closed = true
        seed?.let { writer.park(id, it) }
        writer.detach(session)
    }
}

class NoteSubmission(val seq: Long, val done: Deferred<Result<Unit>>)

/** The outcome of note submission number [seq] (numbers only grow) with the [text] submitted. */
data class NoteWrite(val seq: Long, val text: String?, val status: Status) {
    /** [DELETED]: the measurement no longer existed; nothing was stored. */
    enum class Status { SAVING, STORED, FAILED, DISCARDED, DELETED }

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
        NoteWrite.Status.STORED, NoteWrite.Status.DISCARDED, NoteWrite.Status.DELETED, null -> FeelingPickerState(stored, FeelingPickerState.Status.NONE)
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

/** The measurement a note or rating was given for no longer exists; nothing was stored. */
class MeasurementDeletedException : Exception("the measurement no longer exists")

/**
 * A note, rating or switch request not taken: given on a screen left over from before a reveal or a new blind period,
 * or while the setting was not known yet. Nothing is stored.
 */
class DeclinedException : Exception("given on a screen that no longer matches blind mode, or before the setting was read")
