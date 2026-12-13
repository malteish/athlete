package malteish.athlete.morning

import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import malteish.athlete.R
import malteish.athlete.data.MorningMeasurementEntity
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity
import malteish.athlete.recording.MorningGate
import malteish.athlete.ui.morning.blindSwitchMessage
import org.junit.Test

/**
 * The blind-mode setting (cold start, failed reads, periods), the note rules, the ordered note writer and the editor
 * and picker rules the screens call. The writer tests run on real threads (runBlocking), since the writer's queues
 * do; they order steps with gates in the fakes (no sleeps).
 */
class BlindModeTest {
    /**
     * The `setting` table in memory. A read can be held back ([gate]); a write can be held back before it commits
     * ([putHold], with [putWaiting] completed once a write waits there) or made to fail ([putFails]).
     */
    private class FakeSettings(initial: String?, ready: Boolean = true) : SettingDao {
        val values: MutableMap<String, String> = Collections.synchronizedMap(mutableMapOf<String, String>().apply { if (initial != null) put(HrvBlindMode.KEY, initial) })
        val gate = CompletableDeferred<Unit>().apply { if (ready) complete(Unit) }
        val puts: MutableList<String> = Collections.synchronizedList(mutableListOf())

        @Volatile var putHold: CompletableDeferred<Unit>? = null

        @Volatile var putWaiting: CompletableDeferred<Unit>? = null

        @Volatile var putFails = false

        /** Reads still to fail ("database busy"); [readFailed] is completed at the first failure. */
        @Volatile var getFailures = 0
        val readFailed = CompletableDeferred<Unit>()

        override suspend fun get(key: String): String? {
            gate.await()
            if (getFailures > 0) {
                getFailures--
                readFailed.complete(Unit)
                error("database busy")
            }
            return values[key]
        }

        override suspend fun put(setting: SettingEntity) {
            putWaiting?.complete(Unit)
            putHold?.await()
            if (putFails) error("disk full")
            values[setting.key] = setting.value
            puts += setting.value
        }

        val stored: String? get() = values[HrvBlindMode.KEY]
    }

    /**
     * Notes and ratings in memory; a write can be held back ([hold], with [waiting] completed once a write waits
     * there) to make it slow, or made to fail.
     */
    private class FakeNotes : NoteStorage {
        val rows: MutableMap<String, Pair<NoteFields, String?>> = Collections.synchronizedMap(mutableMapOf())
        val feelings: MutableMap<String, FeelingFields> = Collections.synchronizedMap(mutableMapOf())
        val writes: MutableList<String?> = Collections.synchronizedList(mutableListOf())

        @Volatile var hold: CompletableDeferred<Unit>? = null

        @Volatile var waiting: CompletableDeferred<Unit>? = null

        @Volatile var fail = false

        @Volatile var failNotes = false

        @Volatile var failFeelings = false

        @Volatile var failFeelingValue: Int? = null

        /** A note write of exactly this text fails. */
        @Volatile var failNoteText: String? = null

        /** A note read can be held back too ([readWaiting] completed once one waits there). */
        @Volatile var readHold: CompletableDeferred<Unit>? = null

        @Volatile var readWaiting: CompletableDeferred<Unit>? = null

        private suspend fun held() {
            waiting?.complete(Unit)
            hold?.await()
        }

        override suspend fun read(id: String): Pair<NoteFields, String?>? {
            readWaiting?.complete(Unit)
            readHold?.await()
            return rows[id]
        }

        override suspend fun write(id: String, fields: NoteFields): Boolean {
            held()
            if (fail || failNotes || (failNoteText != null && fields.note == failNoteText)) error("disk full")
            val period = rows[id]?.second
            if (id !in rows) return false // deleted meanwhile: the update changes no row
            writes += fields.note
            rows[id] = fields to period
            return true
        }

        override suspend fun readFeeling(id: String) = rows[id]?.let { (feelings[id] ?: FeelingFields(null, null, null, null)) to it.second }

        /** The stored row as the app reads it (the detail screen's input). */
        fun entity(id: String): MorningMeasurementEntity {
            val (n, period) = rows.getValue(id)
            val f = feelings[id] ?: FeelingFields(null, null, null, null)
            return MorningMeasurementEntity(
                id = id, protocolVersion = 1, state = "COMPLETE", startUtcMs = 0, windowStartUtcMs = 0, windowEndUtcMs = 0,
                endUtcMs = 0, timeZone = "UTC", localDate = "2027-01-01", lastSeq = 0, lastPersistedUtcMs = null,
                sensorId = null, sensorName = null, note = n.note, blindPeriod = period, blindNote = n.blindNote,
                blindNoteUtcMs = n.blindNoteUtcMs, noteEditedUtcMs = n.noteEditedUtcMs, feeling = f.feeling,
                blindFeeling = f.blindFeeling, blindFeelingUtcMs = f.blindFeelingUtcMs, feelingEditedUtcMs = f.feelingEditedUtcMs,
            )
        }

        override suspend fun writeFeeling(id: String, fields: FeelingFields): Boolean {
            held()
            if (fail || failFeelings || (failFeelingValue != null && fields.feeling == failFeelingValue)) error("disk full")
            if (id !in rows) return false
            writes += "feeling=${fields.feeling}"
            feelings[id] = fields
            return true
        }
    }

    private val empty = NoteFields(null, null, null, null)
    private val noFeeling = FeelingFields(null, null, null, null)
    private val p1 = BlindMode.On("p1")

    @Test
    fun valuesAreHiddenUntilTheSettingHasBeenRead() = runTest {
        val settings = FakeSettings(null, ready = false)
        val mode = HrvBlindMode(settings)
        // Cold start: the setting has not been read; nothing may show values yet.
        assertEquals(BlindMode.Loading, mode.mode.value)
        assertTrue(mode.mode.value.hidesValues)
        settings.gate.complete(Unit)
        assertEquals(BlindMode.Off, mode.current())
        assertFalse(mode.mode.value.hidesValues)
    }

    @Test
    fun everySwitchOnStartsANewPeriod() = runTest {
        val settings = FakeSettings("off")
        val mode = HrvBlindMode(settings)
        var n = 0
        assertEquals(BlindMode.Off, mode.current())
        assertTrue(mode.switchOn(BlindMode.Off) { "p${++n}" })
        assertEquals(BlindMode.On("p1"), mode.current())
        assertEquals("on:p1", settings.stored)
        // Staying on keeps the period.
        assertFalse(mode.switchOn(BlindMode.On("p1")) { "p${++n}" })
        assertEquals(BlindMode.On("p1"), mode.current())
        assertTrue(mode.switchOff(BlindMode.On("p1")))
        assertEquals("off", settings.stored)
        assertTrue(mode.switchOn(BlindMode.Off) { "p${++n}" })
        assertEquals(BlindMode.On("p2"), mode.current())
        // Switching off is bound to the period it was asked for.
        assertFalse(mode.switchOff(BlindMode.On("p1")))
        assertEquals("on:p2", settings.stored)
        // Random ids by default: two switch-ons never share a period.
        assertNotEquals(HrvBlindMode.newPeriodId(), HrvBlindMode.newPeriodId())
    }

    @Test
    fun storedPeriodSurvivesARestartAndUnreadableValuesHide() = runTest {
        assertEquals(BlindMode.On("abc"), HrvBlindMode(FakeSettings("on:abc")).current())
        assertEquals(BlindMode.Unreadable, HrvBlindMode(FakeSettings("garbage")).current())
        assertEquals(BlindMode.Off, HrvBlindMode.decode(null))
        assertEquals(BlindMode.Unreadable, HrvBlindMode.decode("on:"))
        assertTrue(HrvBlindMode.decode("on:").hidesValues)
        assertTrue(HrvBlindMode.decode("garbage").hidesValues)
        assertEquals(BlindMode.On("x"), HrvBlindMode.decode(HrvBlindMode.encode(BlindMode.On("x"))))
    }

    @Test
    fun unseenOnlyWithinTheSamePeriodWhateverTheClockSays() {
        assertTrue(BlindNotes.stillBlind("p1", BlindMode.On("p1")))
        // Off, revealed, clock rolled back, on again: a new period, so the measurement is no longer unseen.
        assertFalse(BlindNotes.stillBlind("p1", BlindMode.On("p2")))
        assertFalse(BlindNotes.stillBlind("p1", BlindMode.Off))
        assertFalse(BlindNotes.stillBlind("p1", BlindMode.Loading))
        assertFalse(BlindNotes.stillBlind("p1", BlindMode.Unreadable))
        assertFalse(BlindNotes.stillBlind(null, BlindMode.On("p1")), "not taken blind")
    }

    @Test
    fun blindNoteFollowsEditsWithinThePeriodAndIsFrozenAfter() {
        val first = BlindNotes.update(empty, " tired, slept badly ", stillBlind = true, nowUtcMs = 10)
        assertEquals(NoteFields("tired, slept badly", "tired, slept badly", 10, null), first)
        // Adding a sentence within the same blind period updates the blind note …
        val added = BlindNotes.update(first, "tired, slept badly. Legs heavy.", stillBlind = true, nowUtcMs = 20)
        assertEquals(NoteFields("tired, slept badly. Legs heavy.", "tired, slept badly. Legs heavy.", 20, null), added)
        // … and so does clearing it deliberately.
        assertEquals(NoteFields(null, null, 25, null), BlindNotes.update(added, "  ", stillBlind = true, nowUtcMs = 25))
        assertNull(BlindNotes.laterNote(added, blind = true))

        // After the values could be seen: the blind note is frozen, the edit is recorded with its time.
        val edited = BlindNotes.update(added, "values were low", stillBlind = false, nowUtcMs = 30)
        assertEquals(NoteFields("values were low", "tired, slept badly. Legs heavy.", 20, 30), edited)
        assertEquals("values were low", BlindNotes.laterNote(edited, blind = true))
        // Saving the same text again changes nothing (no false edit time).
        assertEquals(edited, BlindNotes.update(edited, "values were low ", stillBlind = false, nowUtcMs = 40))
    }

    @Test
    fun notesOfMeasurementsNotTakenBlindAreOrdinaryNotes() {
        val note = BlindNotes.update(empty, "woken by alarm", stillBlind = false, nowUtcMs = 5)
        assertEquals(NoteFields("woken by alarm", null, null, 5), note)
        assertEquals("woken by alarm", BlindNotes.laterNote(note, blind = false))
    }

    @Test
    fun blindRatingFollowsChangesWithinThePeriodAndIsFrozenAfter() {
        val first = BlindNotes.updateFeeling(noFeeling, 2, stillBlind = true, nowUtcMs = 10)
        assertEquals(FeelingFields(2, 2, 10, null), first)
        // Changed and cleared within the same blind period: still the blind rating.
        val changed = BlindNotes.updateFeeling(first, 3, stillBlind = true, nowUtcMs = 20)
        assertEquals(FeelingFields(3, 3, 20, null), changed)
        assertEquals(FeelingFields(null, null, 25, null), BlindNotes.updateFeeling(changed, null, stillBlind = true, nowUtcMs = 25))
        assertNull(BlindNotes.laterFeeling(changed, blind = true))

        // After the values could be seen: frozen, the change recorded with its time.
        val later = BlindNotes.updateFeeling(changed, 5, stillBlind = false, nowUtcMs = 30)
        assertEquals(FeelingFields(5, 3, 20, 30), later)
        assertEquals(5, BlindNotes.laterFeeling(later, blind = true))
        // The same rating again changes nothing.
        assertEquals(later, BlindNotes.updateFeeling(later, 5, stillBlind = false, nowUtcMs = 40))
        // Cleared later: the blind rating stays, the clearing has its time, nothing later to show.
        val cleared = BlindNotes.updateFeeling(later, null, stillBlind = false, nowUtcMs = 50)
        assertEquals(FeelingFields(null, 3, 20, 50), cleared)
        assertNull(BlindNotes.laterFeeling(cleared, blind = true))
    }

    @Test
    fun noRatingIsNotTheMiddleAndValuesOutsideTheScaleAreRefused() {
        val none = BlindNotes.updateFeeling(noFeeling, null, stillBlind = true, nowUtcMs = 1)
        assertEquals(noFeeling, none, "saving no rating on a fresh measurement stores nothing")
        val middle = BlindNotes.updateFeeling(none, 3, stillBlind = true, nowUtcMs = 2)
        assertEquals(FeelingFields(3, 3, 2, null), middle)
        assertNotEquals(none, middle)
        assertFailsWith<IllegalArgumentException> { BlindNotes.updateFeeling(noFeeling, 0, stillBlind = true, nowUtcMs = 1) }
        assertFailsWith<IllegalArgumentException> { BlindNotes.updateFeeling(noFeeling, 6, stillBlind = false, nowUtcMs = 1) }
        // Not taken blind: an ordinary rating with the time it was given.
        val plain = BlindNotes.updateFeeling(noFeeling, 4, stillBlind = false, nowUtcMs = 5)
        assertEquals(FeelingFields(4, null, null, 5), plain)
        assertEquals(4, BlindNotes.laterFeeling(plain, blind = false))
    }

    private suspend fun writer(notes: FakeNotes, mode: HrvBlindMode, scope: CoroutineScope): BlindNoteWriter {
        mode.current()
        var t = 100L
        return BlindNoteWriter(notes, mode, scope, clock = { t++ })
    }

    /** The app started again over the same database: blind mode as it is then read from it. */
    private suspend fun afterRestart(settings: FakeSettings): BlindMode = HrvBlindMode(settings).current()

    /** Runs [block] with a scope for the writer's queues on real threads; every wait is bounded. */
    private fun writerTest(block: suspend (CoroutineScope) -> Unit): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(10_000) { block(scope) }
        } finally {
            scope.cancel()
        }
    }

    /** A view of the note of [id] as a screen opens it: [stored] as loaded, [restored] from saved state, if any. */
    private fun view(w: BlindNoteWriter, id: String, stored: String? = null, restored: String? = null) = NoteEditorView(w, id, stored, restored)

    /** Saves [text] as the note of [id] the way a screen does (a view: typed, saved, left); null if declined. */
    private fun saveNote(w: BlindNoteWriter, id: String, text: String, under: BlindMode): NoteSubmission? {
        val v = view(w, id)
        try {
            if (!v.type(text, under)) return null
            return w.save(v.session, under)
        } finally {
            v.close()
        }
    }

    private suspend fun awaitStored(w: BlindNoteWriter, id: String, seq: Long) {
        w.feelingWrites.first { it[id]?.seq == seq && it[id]?.status == NoteWrite.Status.STORED }
    }

    @Test
    fun aRevealClosesAdmissionStoresWhatWasGivenAndOnlyThenStoresOff() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        val e = view(w, "m")
        // Given while the values are hidden: a rating (its write held back) and a note still being typed (a draft).
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        val rated = assertNotNull(w.submitFeeling("m", 2, p1)) // t = 100
        e.show(p1)
        assertTrue(e.type("legs heavy", p1))
        notes.waiting!!.await()
        val reveal = w.requestBlind(false, p1)
        // (a) and (b): admission is closed and the draft handed over (t = 101); nothing more is taken.
        w.revealing.first { it }
        assertNull(w.submitFeeling("m", 4, p1), "a tap on the blind screen now is declined")
        assertFalse(e.type("legs heavy, tired", p1), "typing is not taken either")
        assertEquals("legs heavy", e.field)
        assertFalse(e.save(p1))
        // (c): still storing. The setting is unchanged, so after a restart now the values are hidden.
        assertEquals("on:p1", settings.stored)
        assertEquals(p1, mode.mode.value)
        assertTrue(afterRestart(settings).hidesValues)
        // (d): everything stored, `off` being written but not committed yet.
        settings.putHold = CompletableDeferred()
        settings.putWaiting = CompletableDeferred()
        notes.hold!!.complete(Unit)
        assertTrue(rated.done.await().isSuccess)
        settings.putWaiting!!.await()
        assertEquals(FeelingFields(2, 2, 100, null), notes.feelings["m"])
        assertEquals(NoteFields("legs heavy", "legs heavy", 101, null), notes.rows.getValue("m").first)
        assertNull(w.submitFeeling("m", 5, p1))
        assertEquals(p1, mode.mode.value, "no value shows before off is stored")
        assertTrue(afterRestart(settings).hidesValues)
        settings.putHold!!.complete(Unit)
        assertTrue(reveal.await().isSuccess)
        assertEquals(BlindMode.Off, mode.mode.value)
        assertFalse(w.revealing.value)
        assertEquals(listOf("off"), settings.puts, "off stored once, nothing written back")
        assertEquals(BlindMode.Off, afterRestart(settings))
        // Afterwards: the blind view going away hands over nothing; a tap from the blind picker is declined; a change
        // on the screen showing the values is an ordinary, later one.
        e.close()
        assertNull(w.submitFeeling("m", 5, p1))
        // The blind screen in a frame where the setting already reads "off" tags its input as not known: declined too.
        assertNull(w.submitFeeling("m", 5, BlindMode.Loading))
        assertTrue(w.saveFeeling("m", 4, BlindMode.Off).await().isSuccess) // t = 102
        assertEquals(FeelingFields(4, 2, 100, 102), notes.feelings["m"])
        assertEquals(NoteFields("legs heavy", "legs heavy", 101, null), notes.rows.getValue("m").first)
        assertEquals(listOf<String?>("feeling=2", "legs heavy", "feeling=4"), notes.writes)
    }

    @Test
    fun aNoteThatCannotBeStoredAbortsTheRevealAndAdmissionReopens() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        notes.failFeelings = true
        val rated = assertNotNull(w.submitFeeling("m", 2, p1)) // t = 100; will fail
        notes.waiting!!.await()
        val reveal = w.requestBlind(false, p1)
        w.revealing.first { it }
        notes.hold!!.complete(Unit)
        assertTrue(rated.done.await().isFailure)
        val failure = reveal.await().exceptionOrNull()
        assertIs<UnsavedNotesException>(failure)
        assertEquals(R.string.blind_reveal_blocked, blindSwitchMessage(Result.failure(failure)))
        assertEquals(p1, mode.mode.value)
        assertEquals("on:p1", settings.stored)
        assertTrue(settings.puts.isEmpty())
        assertFalse(w.revealing.value)
        assertTrue(afterRestart(settings).hidesValues)
        assertEquals(FeelingWrite(rated.seq, 2, NoteWrite.Status.FAILED), w.feelingWrites.value["m"])
        // Admission is open again. Tapping the failed rating again is its retry: blind, with the time it was given …
        notes.failFeelings = false
        val retry = assertNotNull(w.tapFeeling("m", 2, null, p1)) // t = 101
        assertTrue(retry.done.await().isSuccess)
        assertEquals(FeelingFields(2, 2, 100, null), notes.feelings["m"])
        // … and then the values show.
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals(BlindMode.Off, mode.mode.value)
        assertEquals("off", settings.stored)
    }

    @Test
    fun aSettingThatCannotBeStoredKeepsTheValuesHiddenAndSaysSo() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        settings.putFails = true
        val failed = w.setBlind(false, p1)
        assertIs<BlindSettingNotSavedException>(failed.exceptionOrNull())
        assertEquals(R.string.blind_setting_failed, blindSwitchMessage(failed), "not blamed on a note")
        assertEquals(p1, mode.mode.value)
        assertEquals("on:p1", settings.stored)
        assertFalse(w.revealing.value)
        assertTrue(afterRestart(settings).hidesValues)
        // Admission reopened: a rating given now is blind.
        assertTrue(w.saveFeeling("m", 3, p1).await().isSuccess)
        assertEquals(FeelingFields(3, 3, 100, null), notes.feelings["m"])
        settings.putFails = false
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals("off", settings.stored)
        // A switch-on that cannot be stored says the same, and nothing changes.
        settings.putFails = true
        assertIs<BlindSettingNotSavedException>(w.setBlind(true, BlindMode.Off).exceptionOrNull())
        assertEquals(BlindMode.Off, mode.mode.value)
        assertNull(blindSwitchMessage(Result.success(Unit)))
        // A request not taken because the setting was not read yet says nothing (the switch takes no taps then).
        assertNull(blindSwitchMessage(Result.failure(DeclinedException())))
    }

    @Test
    fun anUnreadableSettingIsRevealedTheSameWayAndWaitsForWhatIsPending() = writerTest { scope ->
        val settings = FakeSettings("garbage")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        val unreadable = BlindMode.Unreadable
        assertEquals(unreadable, mode.current())
        assertTrue(unreadable.hidesValues)
        assertTrue(BlindSwitch.enabled(unreadable), "the switch works")
        // A note that cannot be stored keeps the values hidden, as with a readable setting.
        notes.failNotes = true
        val e = view(w, "m")
        e.show(unreadable)
        assertTrue(e.type("x", unreadable))
        assertTrue(e.save(unreadable)) // t = 100
        w.writes.first { it["m"]?.status == NoteWrite.Status.FAILED }
        assertIs<UnsavedNotesException>(w.setBlind(false, unreadable).exceptionOrNull())
        assertEquals("garbage", settings.stored)
        assertEquals(unreadable, mode.mode.value)
        assertTrue(e.discard())
        assertEquals("", e.field)
        notes.failNotes = false
        // A note given while hidden and still being stored when the reveal is asked for.
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        assertTrue(e.type("slept badly", unreadable))
        val noted = assertNotNull(w.save(e.session, unreadable)) // t = 101
        notes.waiting!!.await()
        val reveal = w.requestBlind(false, unreadable)
        w.revealing.first { it }
        assertNull(w.submitFeeling("m", 2, unreadable), "closed: declined")
        // Not stored yet: the setting is untouched and, after a restart now, the values stay hidden.
        assertEquals("garbage", settings.stored)
        assertEquals(unreadable, mode.mode.value)
        assertTrue(afterRestart(settings).hidesValues)
        notes.hold!!.complete(Unit)
        assertTrue(noted.done.await().isSuccess)
        assertTrue(reveal.await().isSuccess)
        assertEquals("off", settings.stored)
        assertEquals(BlindMode.Off, mode.mode.value)
        // With no blind period to give it in, it is an ordinary note.
        assertEquals(NoteFields("slept badly", null, null, 101), notes.rows.getValue("m").first)
        e.close()
    }

    @Test
    fun aSwitchOnWaitsForARevealInProgressAndAStaleRevealDoesNothing() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        val rated = assertNotNull(w.submitFeeling("m", 2, p1))
        notes.waiting!!.await()
        val reveal = w.requestBlind(false, p1) // asked for p1
        val on = w.requestBlind(true, BlindMode.Off) // asked (on a screen showing the values) while that reveal waits
        val stale = w.requestBlind(false, p1) // asked for p1 as well, but runs after the switch-on
        w.revealing.first { it }
        assertEquals(p1, mode.mode.value)
        notes.hold!!.complete(Unit)
        assertTrue(rated.done.await().isSuccess)
        assertTrue(reveal.await().isSuccess)
        assertTrue(on.await().isSuccess)
        assertTrue(stale.await().isSuccess)
        val p2 = assertIs<BlindMode.On>(mode.mode.value)
        assertNotEquals("p1", p2.period)
        assertEquals("on:${p2.period}", settings.stored, "the newer switch-on is not undone")
        assertEquals(listOf("off", "on:${p2.period}"), settings.puts)
        assertEquals(FeelingFields(2, 2, 100, null), notes.feelings["m"])
    }

    @Test
    fun overlappingRevealsShowTheValuesOnce() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        assertNotNull(saveNote(w, "m", "tired", p1))
        notes.waiting!!.await()
        val first = w.requestBlind(false, p1)
        val second = w.requestBlind(false, p1)
        w.revealing.first { it }
        notes.hold!!.complete(Unit)
        assertTrue(first.await().isSuccess)
        assertTrue(second.await().isSuccess)
        assertEquals(listOf("off"), settings.puts)
        assertEquals(BlindMode.Off, mode.mode.value)
        assertEquals("tired", notes.rows.getValue("m").first.blindNote)
    }

    @Test
    fun textStillBeingTypedWhenTheValuesAreShownIsStoredBlindAndLeavingHandsOverNothing() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply {
            rows["m"] = empty to "p1"
            rows["n"] = empty to "p1"
        }
        val w = writer(notes, mode, scope)
        // Leaving a view with text typed under hidden values and not handed over yet saves it (blind).
        val en = view(w, "n")
        en.show(p1)
        assertTrue(en.type("rested", p1))
        en.close() // t = 100
        w.writes.first { it["n"]?.status == NoteWrite.Status.STORED }
        assertEquals(NoteFields("rested", "rested", 100, null), notes.rows.getValue("n").first)
        // Typed, never saved explicitly.
        val em = view(w, "m")
        em.show(p1)
        assertTrue(em.type("t", p1))
        assertTrue(em.type("tired", p1))
        assertEquals(NoteStatus.UNSAVED, em.status)
        assertTrue(w.setBlind(false, p1).isSuccess) // the draft is handed over at t = 101
        assertEquals(NoteFields("tired", "tired", 101, null), notes.rows.getValue("m").first)
        assertEquals(NoteWrite.Status.STORED, w.writes.value["m"]?.status)
        // The session took the hand-over itself: every view shows it as saved.
        assertEquals(NoteStatus.SAVED, em.status)
        // The blind view goes away after the values show: nothing new to hand over, nothing stored as later.
        em.close()
        assertEquals(listOf<String?>("rested", "tired"), notes.writes)
        // A draft saved explicitly before the reveal is not handed over twice.
        w.setBlind(true, BlindMode.Off)
        val p2 = assertIs<BlindMode.On>(mode.mode.value)
        notes.rows["k"] = empty to p2.period
        val ek = view(w, "k")
        ek.show(p2)
        assertTrue(ek.type("ok", p2))
        assertTrue(ek.save(p2))
        assertTrue(w.setBlind(false, p2).isSuccess)
        ek.close()
        assertEquals(listOf<String?>("rested", "tired", "ok"), notes.writes)
    }

    @Test
    fun discardingAFailedNoteReallyDiscardsIt() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val stored = NoteFields("stored", "stored", 50, null)
        val notes = FakeNotes().apply { rows["m"] = stored to "p1" }
        val w = writer(notes, mode, scope)
        val e = view(w, "m")
        e.show(p1)
        assertTrue(e.type("new text", p1))
        notes.failNotes = true
        assertTrue(e.save(p1))
        w.writes.first { it["m"]?.status == NoteWrite.Status.FAILED }
        assertEquals(NoteStatus.FAILED, e.status)
        assertIs<UnsavedNotesException>(w.setBlind(false, p1).exceptionOrNull())
        notes.failNotes = false
        // Discarded: acknowledged by the writer, the view shows the stored note again, with nothing unsaved …
        assertTrue(e.discard())
        assertEquals("stored", e.field)
        assertEquals(NoteStatus.NONE, e.status)
        // … and leaving the screen hands nothing of the discarded text over, so it neither returns nor blocks again.
        e.close()
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals(stored, notes.rows.getValue("m").first)
        assertTrue(notes.writes.isEmpty())
    }

    @Test
    fun whatAScreenGivesCountsByTheModeItShowedNotByTheModeWhenWritten() = writerTest { scope ->
        val mode = HrvBlindMode(FakeSettings("on:p2"))
        val p2 = BlindMode.On("p2")
        val notes = FakeNotes().apply {
            rows["m"] = empty to "p2"
            rows["old"] = empty to "p1"
        }
        val w = writer(notes, mode, scope)
        val e = view(w, "m")
        // A blind screen left over from an earlier period: declined, nothing taken.
        assertNull(w.submitFeeling("m", 3, p1))
        assertFalse(e.type("x", p1))
        assertNull(w.save(e.session, p1))
        // A screen that has not read the setting yet: never taken, whatever the setting is by now.
        assertNull(w.submitFeeling("m", 3, BlindMode.Loading))
        assertFalse(e.type("x", BlindMode.Loading))
        assertEquals("", e.field)
        e.close()
        // The screen showing p2: blind in p2.
        assertTrue(w.saveFeeling("m", 3, p2).await().isSuccess) // t = 100
        assertEquals(FeelingFields(3, 3, 100, null), notes.feelings["m"])
        // A screen showing the values (left over from before the switch-on): an ordinary, later change.
        assertTrue(w.saveFeeling("m", 4, BlindMode.Off).await().isSuccess) // t = 101
        assertEquals(FeelingFields(4, 3, 100, 101), notes.feelings["m"])
        // A measurement of an earlier period (or restored, which always starts a new one): never blind.
        assertTrue(w.saveFeeling("old", 3, p2).await().isSuccess) // t = 102
        assertEquals(FeelingFields(3, null, null, 102), notes.feelings["old"])
        assertNull(w.writes.value["m"], "a declined note leaves no trace")
    }

    @Test
    fun writesFinishInOrderAndTheLastOneWins() = writerTest { scope ->
        val mode = HrvBlindMode(FakeSettings("on:p1"))
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        val e = view(w, "m")
        notes.hold = CompletableDeferred()
        // Saved three times in quick succession (e.g. the save on leaving the screen right after the button).
        val saves = listOf("a", "b", "c").map {
            assertTrue(e.type(it, p1))
            assertNotNull(w.save(e.session, p1))
        }
        notes.hold!!.complete(Unit)
        saves.forEach { it.done.await() }
        assertEquals(listOf<String?>("a", "b", "c"), notes.writes)
        assertEquals("c", notes.rows.getValue("m").first.blindNote)
        assertEquals(NoteStatus.SAVED, e.status)
        e.close()
    }

    @Test
    fun aFailedWriteIsReportedKeptAndStoredByTheRevealStillAsBlind() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        notes.hold = CompletableDeferred()
        notes.fail = true
        val e = view(w, "m")
        assertTrue(e.type("slept badly", p1))
        val saved = assertNotNull(w.save(e.session, p1)) // t = 100
        assertEquals(NoteWrite(saved.seq, "slept badly", NoteWrite.Status.SAVING), w.writes.value["m"])
        assertEquals(NoteStatus.SAVING, e.status)
        notes.hold!!.complete(Unit)
        assertTrue(saved.done.await().isFailure)
        // The failure is kept, so every view offers it again.
        assertEquals(NoteWrite(saved.seq, "slept badly", NoteWrite.Status.FAILED), w.writes.value["m"])
        assertEquals(NoteStatus.FAILED, e.status)
        e.close()
        assertIs<UnsavedNotesException>(w.setBlind(false, p1).exceptionOrNull())
        assertEquals("on:p1", settings.stored)
        // Storage works again: the reveal stores the note first, still as written blind and with its time.
        notes.fail = false
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals("off", settings.stored)
        assertEquals(NoteFields("slept badly", "slept badly", 100, null), notes.rows.getValue("m").first)
        assertEquals(NoteWrite.Status.STORED, w.writes.value["m"]?.status)
        // Saved after the reveal (from the screen showing the values): frozen blind note, later edit recorded.
        assertNotNull(saveNote(w, "m", "slept badly; values low", BlindMode.Off)).done.await().getOrThrow() // t = 101
        assertEquals(NoteFields("slept badly; values low", "slept badly", 100, 101), notes.rows.getValue("m").first)
    }

    @Test
    fun discardingAFailedWriteUnblocksTheRevealAndKeepsWhatIsStored() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        notes.fail = true // fails for good
        val e = view(w, "m")
        assertTrue(e.type("x", p1))
        assertTrue(assertNotNull(w.save(e.session, p1)).done.await().isFailure)
        assertTrue(w.saveFeeling("m", 1, p1).await().isFailure)
        assertIs<UnsavedNotesException>(w.setBlind(false, p1).exceptionOrNull())
        notes.fail = false
        assertTrue(e.discard(), "acknowledged with the stored note: none")
        assertEquals("", e.field)
        assertEquals(NoteWrite.Status.DISCARDED, w.writes.value["m"]?.status)
        // Discarding the failed note does not drop the failed rating.
        notes.fail = true
        assertIs<UnsavedNotesException>(w.setBlind(false, p1).exceptionOrNull())
        assertTrue(assertNotNull(w.discardFeeling("m")).await().isSuccess)
        assertEquals(NoteWrite.Status.DISCARDED, w.feelingWrites.value["m"]?.status)
        notes.fail = false
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals("off", settings.stored)
        assertEquals(empty, notes.rows.getValue("m").first, "the stored note stays as it was")
        assertNull(notes.feelings["m"], "the stored rating stays as it was")
        e.close()
    }

    @Test
    fun noteAndRatingWritesKeepTheirOrderAndDoNotOverwriteEachOther() = writerTest { scope ->
        val mode = HrvBlindMode(FakeSettings("on:p1"))
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        notes.hold = CompletableDeferred()
        val a = w.saveFeeling("m", 1, p1)
        val b = assertNotNull(saveNote(w, "m", "slept badly", p1)).done
        val c = w.saveFeeling("m", 2, p1)
        notes.hold!!.complete(Unit)
        listOf(a, b, c).forEach { it.await() }
        assertEquals(listOf<String?>("feeling=1", "slept badly", "feeling=2"), notes.writes)
        assertEquals("slept badly", notes.rows.getValue("m").first.blindNote)
        assertEquals(2, notes.feelings.getValue("m").blindFeeling)
    }

    @Test
    fun afterQuickTapsAndADiscardThePickerShowsTheStoredRating() = writerTest { scope ->
        val mode = HrvBlindMode(FakeSettings("on:p1"))
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        val loaded: Int? = null // as loaded when the screen opened
        notes.hold = CompletableDeferred()
        notes.failFeelingValue = 4
        val first = assertNotNull(w.tapFeeling("m", 2, loaded, p1))
        val second = assertNotNull(w.tapFeeling("m", 4, loaded, p1)) // tapped before the first write finished
        notes.hold!!.complete(Unit)
        assertTrue(first.done.await().isSuccess)
        assertTrue(second.done.await().isFailure)
        assertEquals(FeelingPickerState(4, FeelingPickerState.Status.FAILED), feelingPickerState("m", loaded, w.storedFeelings.value, second.seq, w.feelingWrites.value["m"]))
        assertNotNull(w.discardFeeling("m")).await()
        assertEquals(2, notes.feelings.getValue("m").feeling)
        assertEquals(FeelingPickerState(2, FeelingPickerState.Status.NONE), feelingPickerState("m", loaded, w.storedFeelings.value, second.seq, w.feelingWrites.value["m"]))
    }

    @Test
    fun aQuickChangeBackIsSavedAndNotIgnored() = writerTest { scope ->
        val mode = HrvBlindMode(FakeSettings("on:p1"))
        val notes = FakeNotes().apply {
            rows["m"] = empty to "p1"
            feelings["m"] = FeelingFields(2, 2, 90, null)
        }
        val w = writer(notes, mode, scope)
        val loaded = 2 // as loaded when the screen opened; not updated below (the screen may lag)
        // Both taps before the first write finished: the second sees the first, so 2 is saved, not skipped.
        notes.hold = CompletableDeferred()
        val four = assertNotNull(w.tapFeeling("m", 4, loaded, p1))
        val back = assertNotNull(w.tapFeeling("m", 2, loaded, p1))
        assertEquals(FeelingWrite(back.seq, 2, NoteWrite.Status.SAVING), w.feelingWrites.value["m"])
        notes.hold!!.complete(Unit)
        awaitStored(w, "m", back.seq)
        assertEquals(listOf<String?>("feeling=4", "feeling=2"), notes.writes)
        assertEquals(2, notes.feelings.getValue("m").feeling)
        // Tapping what is shown and stored does nothing.
        assertNull(w.tapFeeling("m", 2, loaded, p1))
        assertTrue(four.done.await().isSuccess)
    }

    @Test
    fun aChangeBackTappedAfterTheFirstTapWasStoredIsSavedToo() = writerTest { scope ->
        // Rated 2; tap 4, which is stored before the second tap, then tap 2. The second tap must compare with the
        // stored 4, not with the 2 the screen loaded.
        val mode = HrvBlindMode(FakeSettings("on:p1"))
        val notes = FakeNotes().apply {
            rows["m"] = empty to "p1"
            feelings["m"] = FeelingFields(2, 2, 90, null)
        }
        val w = writer(notes, mode, scope)
        val loaded = 2
        val storedBefore = w.storedFeelings.value // what a callback reading the two flows one by one may read first …
        val four = assertNotNull(w.tapFeeling("m", 4, loaded, p1))
        awaitStored(w, "m", four.seq) // … then the write commits …
        // … and then it reads the outcome: combined, the old rule concluded that 2 is shown and skipped the tap.
        val mixed = feelingPickerState("m", loaded, storedBefore, four.seq, w.feelingWrites.value["m"])
        assertFalse(feelingTapSubmits(2, mixed), "the interleaving that lost the change back")
        // The writer decides under its lock against its own state, which already has 4 stored: 2 is saved.
        val back = assertNotNull(w.tapFeeling("m", 2, loaded, p1))
        awaitStored(w, "m", back.seq)
        assertEquals(2, notes.feelings.getValue("m").feeling)
        assertEquals(listOf<String?>("feeling=4", "feeling=2"), notes.writes)
    }

    @Test
    fun theHistoryFollowsTheStoredRowAfterACommittedChangeAndAFailedOne() = writerTest { scope ->
        // Rated 2 blind; after the reveal 4, then quickly 5: 4 is stored, 5 fails.
        val mode = HrvBlindMode(FakeSettings("off"))
        val notes = FakeNotes().apply {
            rows["m"] = empty to "p1"
            feelings["m"] = FeelingFields(2, 2, 10, null)
        }
        val w = writer(notes, mode, scope)
        notes.hold = CompletableDeferred()
        notes.failFeelingValue = 5
        val four = assertNotNull(w.tapFeeling("m", 4, 2, BlindMode.Off)) // t = 100
        val five = assertNotNull(w.tapFeeling("m", 5, 2, BlindMode.Off))
        notes.hold!!.complete(Unit)
        assertTrue(four.done.await().isSuccess)
        assertTrue(five.done.await().isFailure)
        // The writer's latest outcome is the failed 5 (the picker says so); the row has the change to 4, and the
        // detail's history lines come from the row as stored (through the function the detail screen calls).
        assertEquals(FeelingWrite(five.seq, 5, NoteWrite.Status.FAILED), w.feelingWrites.value["m"])
        assertEquals(FeelingHistory.BlindThenChanged(2, 10, 4, 100), FeelingHistory.of(notes.entity("m")))
    }

    @Test
    fun nothingIsTakenWhileTheSettingHasNotBeenRead() = writerTest { scope ->
        val settings = FakeSettings("on:p1", ready = false)
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = NoteFields("stored", "stored", 5, null) to "p1" }
        val w = BlindNoteWriter(notes, mode, scope, clock = { 7 })
        assertEquals(BlindMode.Loading, mode.mode.value)
        assertFalse(BlindSwitch.enabled(BlindMode.Loading), "the switch takes no taps")
        // No typing and no save, under any mode a screen could claim; the field shows the stored note.
        val e = view(w, "m", stored = "stored")
        e.show(BlindMode.Loading)
        for (under in listOf(BlindMode.Loading, p1, BlindMode.Unreadable, BlindMode.Off)) {
            assertFalse(e.type("stored, more", under), "typing under $under")
            assertFalse(e.save(under), "note under $under")
            assertNull(w.submitFeeling("m", 3, under), "rating under $under")
            assertNull(w.tapFeeling("m", 3, null, under), "tap under $under")
        }
        assertEquals("stored", e.field)
        assertIs<DeclinedException>(w.saveFeeling("m", 3, BlindMode.Loading).await().exceptionOrNull())
        // No switch request: no reveal, no switch-on, whatever mode it claims to have seen.
        for (seen in listOf(BlindMode.Loading, p1, BlindMode.Off, BlindMode.Unreadable)) {
            assertIs<DeclinedException>(w.requestBlind(false, seen).await().exceptionOrNull(), "reveal seen $seen")
            assertIs<DeclinedException>(w.requestBlind(true, seen).await().exceptionOrNull(), "switch-on seen $seen")
        }
        assertFalse(w.revealing.value)
        settings.gate.complete(Unit)
        assertEquals(p1, mode.current())
        // Nothing of the above was stored or switched; nothing is left to hand over.
        e.close()
        assertTrue(settings.puts.isEmpty())
        assertTrue(notes.writes.isEmpty())
        assertTrue(w.writes.value.isEmpty() && w.feelingWrites.value.isEmpty())
        // Once read, the same input is taken and classified by the period read.
        assertTrue(w.saveFeeling("m", 3, p1).await().isSuccess)
        assertEquals(FeelingFields(3, 3, 7, null), notes.feelings["m"])
    }

    @Test
    fun aFailedReadIsRetriedAndARatingIsThenStoredAsBlindForTheStoredPeriod() = writerTest { scope ->
        // The database holds on:p1 and the measurement belongs to p1, but the first read throws.
        val settings = FakeSettings("on:p1").apply { getFailures = 1 }
        val mode = HrvBlindMode(settings, retryDelayMs = { 3_600_000 }) // no retry by itself within the test
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = BlindNoteWriter(notes, mode, scope, clock = { 7 })
        settings.readFailed.await()
        // Not "unreadable": still not known, so nothing is taken and nothing classified.
        assertEquals(BlindMode.Loading, mode.mode.value)
        assertNull(w.tapFeeling("m", 2, null, BlindMode.Loading))
        assertNull(w.tapFeeling("m", 2, null, BlindMode.Off))
        assertIs<DeclinedException>(w.requestBlind(false, BlindMode.Loading).await().exceptionOrNull())
        assertEquals("on:p1", settings.stored)
        // Read again on demand (the app came to the front): now known.
        mode.readAgain()
        assertEquals(p1, mode.current())
        val rated = assertNotNull(w.tapFeeling("m", 2, null, p1))
        assertTrue(rated.done.await().isSuccess)
        assertEquals(FeelingFields(2, 2, 7, null), notes.feelings["m"], "blind, as given in the stored period")
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals(FeelingHistory.BlindOnly(2, 7), FeelingHistory.of(notes.entity("m")))
        // The default wait grows and stays short.
        assertEquals(250L, HrvBlindMode.retryDelay(1))
        assertEquals(500L, HrvBlindMode.retryDelay(2))
        assertEquals(30_000L, HrvBlindMode.retryDelay(50))
    }

    @Test
    fun aSwitchRequestActsOnlyOnTheModeItWasAskedUnder() = writerTest { scope ->
        val settings = FakeSettings("off")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes()
        val w = writer(notes, mode, scope)
        // Switch-on asked on a screen showing the values, its write held; then a reveal and a second switch-on asked
        // under the same "off" (e.g. a second screen not redrawn yet).
        settings.putHold = CompletableDeferred()
        settings.putWaiting = CompletableDeferred()
        val on = w.requestBlind(true, BlindMode.Off)
        settings.putWaiting!!.await()
        val staleReveal = w.requestBlind(false, BlindMode.Off)
        val secondOn = w.requestBlind(true, BlindMode.Off)
        settings.putHold!!.complete(Unit)
        assertTrue(on.await().isSuccess)
        assertTrue(staleReveal.await().isSuccess)
        assertTrue(secondOn.await().isSuccess)
        val p2 = assertIs<BlindMode.On>(mode.mode.value)
        // The reveal was asked before the new period existed: it does nothing; the second switch-on starts none.
        assertEquals(listOf("on:${p2.period}"), settings.puts)
        // A reveal under the new period, as shown, works.
        assertTrue(w.setBlind(false, p2).isSuccess)
        assertEquals(listOf("on:${p2.period}", "off"), settings.puts)
    }

    @Test
    fun aConfirmationOpenedInOnePeriodAndConfirmedInTheNextDoesNothing() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val w = writer(FakeNotes(), mode, scope)
        // The dialog is opened while p1 is shown; meanwhile p1 is revealed elsewhere and blind mode switched on again.
        val asked = BlindSwitch.fromToken(BlindSwitch.token(p1)) // as kept in saved state
        assertEquals(p1, asked)
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertTrue(w.setBlind(true, BlindMode.Off).isSuccess)
        val p2 = assertIs<BlindMode.On>(mode.mode.value)
        // The dialog is no longer shown, and confirming it anyway (a tap already on its way) does nothing.
        assertFalse(BlindSwitch.confirmationShown(asked, p2))
        assertTrue(BlindSwitch.confirmationGone(asked, p2))
        assertTrue(w.setBlind(false, asked).isSuccess)
        assertEquals(p2, mode.mode.value)
        assertEquals("on:${p2.period}", settings.stored)
        // While the setting is read again after a restart the dialog waits, and shows again for the same period.
        assertFalse(BlindSwitch.confirmationShown(p2, BlindMode.Loading))
        assertFalse(BlindSwitch.confirmationGone(p2, BlindMode.Loading))
        assertTrue(BlindSwitch.confirmationShown(p2, p2))
        for (m in listOf(BlindMode.Off, BlindMode.Unreadable, p2)) assertEquals(m, BlindSwitch.fromToken(BlindSwitch.token(m)))
    }

    @Test
    fun restoredEditorTextThatIsNotStoredIsHandedOverByAReveal() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val notes = FakeNotes().apply { rows["m"] = NoteFields("A", "A", 50, null) to "p1" }
        // Before: note A stored; B saved, but the process dies before the write commits.
        val before = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val w1 = writer(notes, HrvBlindMode(settings), before)
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        val e1 = view(w1, "m", stored = "A")
        e1.show(p1)
        assertTrue(e1.type("B", p1))
        assertTrue(e1.save(p1))
        val saved = e1.field // what Android keeps in saved state
        notes.waiting!!.await()
        before.cancel() // the process ends: the held write never commits
        notes.hold = null
        notes.waiting = null
        assertEquals("A", notes.rows.getValue("m").first.note)
        // After the restart: a new writer over the same database; the screen opens its view with the restored text.
        val mode = HrvBlindMode(settings)
        val w2 = BlindNoteWriter(notes, mode, scope, clock = { 77 })
        val e2 = view(w2, "m", stored = "A", restored = saved)
        assertEquals("B", e2.field)
        assertEquals(NoteStatus.UNSAVED, e2.status, "visibly not saved")
        e2.show(BlindMode.Loading) // drawn before the setting is read: not taken yet, still shown
        assertEquals("B", e2.seed)
        assertEquals(p1, mode.current())
        e2.show(p1) // and again once it is: now a draft the writer knows
        assertNull(e2.seed)
        assertEquals("B", e2.session.text)
        assertTrue(w2.setBlind(false, p1).isSuccess)
        assertEquals(NoteFields("B", "B", 77, null), notes.rows.getValue("m").first, "stored as blind before the values showed")
        assertEquals("off", settings.stored)
        e2.close()
    }

    @Test
    fun restoredTextDeclinedDuringARevealIsTakenWhenItFailsAndStoredByTheNext() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply {
            rows["m"] = NoteFields("A", "A", 50, null) to "p1"
            rows["k"] = empty to "p1"
        }
        val w = writer(notes, mode, scope)
        // A reveal waits for a rating write that will fail.
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        notes.failFeelings = true
        val rated = assertNotNull(w.submitFeeling("k", 2, p1)) // t = 100
        notes.waiting!!.await()
        val reveal = w.requestBlind(false, p1)
        w.revealing.first { it }
        // Meanwhile the screen of m is restored (the process had ended) with text B, not stored.
        val admitted = w.admission.value
        val e = view(w, "m", stored = "A", restored = "B")
        e.show(p1) // the screen's effect: declined, admission is closed
        assertEquals("B", e.field, "kept and shown")
        assertEquals(NoteStatus.UNSAVED, e.status)
        assertFalse(e.type("B!", p1))
        // The reveal fails; admission reopens with a new value, so the screen's effect (keyed by it) runs again.
        notes.hold!!.complete(Unit)
        assertTrue(rated.done.await().isFailure)
        assertIs<UnsavedNotesException>(reveal.await().exceptionOrNull())
        assertNotEquals(admitted, w.admission.value)
        e.show(p1)
        assertNull(e.seed, "taken now")
        assertEquals("B", e.session.text)
        // The next reveal hands it over (t = 101) before the values show.
        notes.failFeelings = false
        assertTrue(assertNotNull(w.discardFeeling("k")).await().isSuccess)
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals(NoteFields("B", "B", 101, null), notes.rows.getValue("m").first)
        assertEquals(NoteStatus.SAVED, e.status)
        e.close()
    }

    @Test
    fun restoredTextAViewCouldNotHandOverIsOfferedByTheNextView() = writerTest { scope ->
        val settings = FakeSettings("on:p1", ready = false)
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = NoteFields("A", "A", 50, null) to "p1" }
        val w = BlindNoteWriter(notes, mode, scope, clock = { 9 })
        // Restored while the setting is still unread; the screen is left before it is read.
        val e = view(w, "m", stored = "A", restored = "B")
        e.show(BlindMode.Loading)
        e.close()
        settings.gate.complete(Unit)
        assertEquals(p1, mode.current())
        // Opened again: the text is offered again and taken.
        val again = view(w, "m", stored = "A")
        assertEquals("B", again.field)
        again.show(p1)
        assertNull(again.seed)
        again.close() // leaving hands it over, as blind
        w.writes.first { it["m"]?.status == NoteWrite.Status.STORED }
        assertEquals(NoteFields("B", "B", 9, null), notes.rows.getValue("m").first)
    }

    @Test
    fun restoredTextLeftBehindIsStoredByARevealBeforeTheValuesShow() = writerTest { scope ->
        val settings = FakeSettings("on:p1", ready = false)
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = NoteFields("A", "A", 50, null) to "p1" }
        val w = BlindNoteWriter(notes, mode, scope, clock = { 9 })
        // Restored while the setting is still unread; the user goes back before it is read and never reopens the field.
        val e = view(w, "m", stored = "A", restored = "B")
        e.show(BlindMode.Loading)
        e.close()
        settings.gate.complete(Unit)
        assertEquals(p1, mode.current())
        // A write that fails keeps the values hidden.
        notes.failNotes = true
        assertIs<UnsavedNotesException>(w.setBlind(false, p1).exceptionOrNull())
        assertEquals(p1, mode.mode.value)
        assertEquals("A", notes.rows.getValue("m").first.note)
        // The field, opened again, shows the text as failed, to save again or discard.
        val again = view(w, "m", stored = "A")
        assertEquals("B", again.field)
        assertEquals(NoteStatus.FAILED, again.status)
        again.close()
        // Once it can be written, the reveal stores it as blind and only then shows the values.
        notes.failNotes = false
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals(NoteFields("B", "B", 9, null), notes.rows.getValue("m").first)
        assertEquals(BlindMode.Off, mode.mode.value)
    }

    @Test
    fun aRotationWhileADiscardRunsDoesNotBringTheDiscardedTextBack() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = NoteFields("A", "A", 50, null) to "p1" }
        val w = writer(notes, mode, scope)
        val old = view(w, "m", stored = "A")
        old.show(p1)
        assertTrue(old.type("B", p1))
        notes.failNotes = true
        assertTrue(old.save(p1))
        w.writes.first { it["m"]?.status == NoteWrite.Status.FAILED }
        notes.failNotes = false
        // "Discard" tapped and slow; the screen rotates: state is saved, the old view closes, and the discard
        // finishes before the new view opens.
        notes.readHold = CompletableDeferred()
        notes.readWaiting = CompletableDeferred()
        val discarded = scope.async { old.discard() }
        notes.readWaiting!!.await()
        val saved = old.saved
        assertNull(saved, "nothing is saved of a text being discarded")
        old.close()
        notes.readHold!!.complete(Unit)
        assertTrue(discarded.await())
        val recreated = view(w, "m", stored = "A", restored = saved)
        recreated.show(p1)
        assertNull(recreated.seed)
        assertEquals("A", recreated.field)
        recreated.close()
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals(NoteFields("A", "A", 50, null), notes.rows.getValue("m").first)
        assertTrue(notes.writes.isEmpty())
    }

    @Test
    fun aDiscardIsRefusedWhileARetryRunsAndTheFieldShowsWhatIsStored() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply {
            rows["m"] = empty to "p1"
            rows["n"] = empty to "p1"
        }
        val w = writer(notes, mode, scope)
        // (1) The user saves again and taps "discard" before the screen is redrawn.
        val en = view(w, "n")
        en.show(p1)
        assertTrue(en.type("rested", p1))
        notes.failNotes = true
        assertTrue(en.save(p1))
        w.writes.first { it["n"]?.status == NoteWrite.Status.FAILED }
        notes.failNotes = false
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        assertTrue(en.save(p1)) // the retry, held
        notes.waiting!!.await()
        assertFalse(en.discard(), "refused: the retry may still store the text")
        assertEquals("rested", en.field)
        notes.hold!!.complete(Unit)
        w.writes.first { it["n"]?.status == NoteWrite.Status.STORED }
        assertEquals(NoteStatus.SAVED, en.status)
        notes.hold = null
        notes.waiting = null
        // (2) A reveal retries a failed note itself; "discard" tapped before the read-only state is drawn.
        val em = view(w, "m")
        em.show(p1)
        assertTrue(em.type("slept badly", p1))
        notes.failNotes = true
        assertTrue(em.save(p1))
        w.writes.first { it["m"]?.status == NoteWrite.Status.FAILED }
        notes.failNotes = false
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        val reveal = w.requestBlind(false, p1)
        notes.waiting!!.await() // the reveal's retry is being written
        assertFalse(em.discard(), "refused: admission is closed and the retry runs")
        assertNull(w.discardFeeling("m"), "a rating discard likewise")
        assertEquals("slept badly", em.field)
        notes.hold!!.complete(Unit)
        assertTrue(reveal.await().isSuccess)
        // What the field shows is what is stored: the text was not discarded, and it is stored as blind.
        assertEquals("slept badly", notes.rows.getValue("m").first.blindNote)
        assertEquals(NoteStatus.SAVED, em.status)
        en.close()
        em.close()
    }

    @Test
    fun everyViewOfAMeasurementShowsItsOneSession() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        val a = view(w, "m")
        val b = view(w, "m")
        a.show(p1)
        b.show(p1)
        assertSame(a.session, b.session)
        // Typed in one, shown in the other: there are no per-view drafts.
        assertTrue(a.type("X", p1))
        assertEquals("X", b.field)
        assertTrue(b.type("Y", p1))
        assertEquals("Y", a.field)
        // Y saved explicitly in b; a has nothing older of its own that a reveal could store over it.
        assertTrue(b.save(p1))
        w.writes.first { it["m"]?.status == NoteWrite.Status.STORED }
        assertEquals(NoteStatus.SAVED, a.status)
        // Three views typed into one after the other (X, Y, X): the text all show is the one the reveal stores.
        val c = view(w, "m")
        assertTrue(a.type("X", p1))
        assertTrue(b.type("Y", p1))
        assertTrue(c.type("X", p1))
        assertEquals(listOf("X", "X", "X"), listOf(a.field, b.field, c.field))
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals(listOf<String?>("Y", "X"), notes.writes)
        assertEquals("X", notes.rows.getValue("m").first.blindNote)
        // Closing them hands over nothing more.
        listOf(a, b, c).forEach { it.close() }
        assertEquals(listOf<String?>("Y", "X"), notes.writes)
        // A view opened later starts from the stored note.
        val d = view(w, "m", stored = "X")
        assertNotSame(a.session, d.session)
        assertEquals("X", d.field)
        d.close()
    }

    @Test
    fun aFailedNoteIsNotForgottenWhenAnotherWriteSucceeds() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply {
            rows["m"] = empty to "p1"
            rows["n"] = empty to "p1"
        }
        val w = writer(notes, mode, scope)
        val a = view(w, "m")
        val b = view(w, "m") // a second view of m
        notes.failNoteText = "never stored"
        assertTrue(a.type("never stored", p1))
        assertTrue(assertNotNull(w.save(a.session, p1)).done.await().isFailure)
        assertEquals(NoteStatus.FAILED, b.status, "every view shows the failure")
        // Other writes succeed: a note of another measurement, a rating of the same one; b goes away.
        assertNotNull(saveNote(w, "n", "rested", p1)).done.await().getOrThrow()
        assertTrue(w.saveFeeling("m", 3, p1).await().isSuccess)
        b.close()
        // The failed text is still known: it blocks the reveal until stored or discarded.
        assertIs<UnsavedNotesException>(w.setBlind(false, p1).exceptionOrNull())
        assertEquals(NoteStatus.FAILED, a.status)
        assertEquals("never stored", a.field)
        notes.failNoteText = null
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals("never stored", notes.rows.getValue("m").first.blindNote)
        a.close()
    }

    @Test
    fun aDiscardThenARotationShowsTheStoredNoteAndRegistersNothing() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = NoteFields("A", "A", 50, null) to "p1" }
        val w = writer(notes, mode, scope)
        val old = view(w, "m", stored = "A")
        old.show(p1)
        assertTrue(old.type("B", p1))
        notes.failNotes = true
        assertTrue(old.save(p1))
        w.writes.first { it["m"]?.status == NoteWrite.Status.FAILED }
        notes.failNotes = false
        // "Discard" tapped; the writer is slow to answer, and the screen rotates while the field still shows B.
        notes.readHold = CompletableDeferred()
        notes.readWaiting = CompletableDeferred()
        val discarded = scope.async { old.discard() }
        notes.readWaiting!!.await()
        val saved = old.field
        assertEquals("B", saved)
        old.close()
        val recreated = view(w, "m", stored = "A", restored = saved)
        recreated.show(p1)
        assertNull(recreated.seed, "saved state is not used while the writer has the session")
        assertTrue(recreated.discarding)
        notes.readHold!!.complete(Unit)
        assertTrue(discarded.await())
        // The new view shows what the discard left: the stored note, nothing unsaved, nothing to hand over.
        assertEquals("A", recreated.field)
        assertEquals(NoteStatus.NONE, recreated.status)
        recreated.close()
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals(NoteFields("A", "A", 50, null), notes.rows.getValue("m").first)
        assertTrue(notes.writes.isEmpty())
    }

    @Test
    fun writingToADeletedMeasurementFailsAsSuchAndDoesNotBlockAReveal() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply {
            rows["m"] = empty to "p1"
            rows["k"] = empty to "p1"
        }
        val w = writer(notes, mode, scope)
        val e = view(w, "m")
        e.show(p1)
        assertTrue(e.type("tired", p1))
        notes.rows.remove("m") // deleted (here or elsewhere) while the screen is open
        val saved = assertNotNull(w.save(e.session, p1))
        assertIs<MeasurementDeletedException>(saved.done.await().exceptionOrNull())
        assertEquals(NoteWrite.Status.DELETED, w.writes.value["m"]?.status, "not reported as stored")
        assertTrue(e.deleted, "the view says so and closes")
        assertFalse(e.type("tired, more", p1))
        // A rating likewise: nothing stored, nothing kept as failed.
        assertIs<MeasurementDeletedException>(w.saveFeeling("m", 2, p1).await().exceptionOrNull())
        assertEquals(NoteWrite.Status.DELETED, w.feelingWrites.value["m"]?.status)
        assertFalse("m" in w.storedFeelings.value)
        e.close()
        // A draft of a measurement deleted before the reveal hands it over does not block the reveal either.
        val k = view(w, "k")
        k.show(p1)
        assertTrue(k.type("rested", p1))
        notes.rows.remove("k")
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals("off", settings.stored)
        assertTrue(k.deleted)
        k.close()
        assertTrue(notes.writes.isEmpty())
    }

    @Test
    fun aNoteChangedBackToTheBlindNoteIsStillALaterChange() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        suspend fun note(text: String, under: BlindMode) = assertNotNull(saveNote(w, "m", text, under)).done.await().getOrThrow()
        note("A", p1) // t = 100
        assertTrue(w.setBlind(false, p1).isSuccess)
        assertEquals(NoteHistory.BlindOnly("A", 100), NoteHistory.of(notes.entity("m")))
        note("B", BlindMode.Off) // t = 101
        note("A", BlindMode.Off) // t = 102
        val back = notes.entity("m")
        assertEquals(NoteHistory.BlindThenChanged("A", 100, "A", 102), NoteHistory.of(back), "not \"unchanged since\"")
        assertEquals("A", BlindNotes.laterNote(back.noteFields(), blind = true))
        // Cleared later: the blind note stays, the clearing has its time, nothing later to show.
        note("", BlindMode.Off) // t = 103
        assertEquals(NoteHistory.BlindThenCleared("A", 100, 103), NoteHistory.of(notes.entity("m")))
        assertNull(BlindNotes.laterNote(notes.entity("m").noteFields(), blind = true))
    }

    @Test
    fun afterARestartThePickerShowsExactlyWhatIsStored() {
        // A failed pick of 4 is gone with the process: nothing of it is kept, the picker shows the stored rating.
        assertEquals(FeelingPickerState(null, FeelingPickerState.Status.NONE), feelingPickerState("m", null, emptyMap(), null, null))
        assertEquals(FeelingPickerState(3, FeelingPickerState.Status.NONE), feelingPickerState("m", 3, emptyMap(), null, null))
        // A submission that is not the picker's own does not change what it shows.
        assertEquals(FeelingPickerState(3, FeelingPickerState.Status.NONE), feelingPickerState("m", 3, emptyMap(), null, FeelingWrite(7, 4, NoteWrite.Status.FAILED)))
        // What the writer stored in this process wins over a stale load, also "none".
        assertEquals(FeelingPickerState(null, FeelingPickerState.Status.NONE), feelingPickerState("m", 3, mapOf("m" to null), null, null))
        assertEquals(FeelingPickerState(5, FeelingPickerState.Status.SAVING), feelingPickerState("m", 3, emptyMap(), 8, FeelingWrite(8, 5, NoteWrite.Status.SAVING)))
    }

    @Test
    fun changedBackToTheBlindRatingIsStillALaterChange() {
        val blind = BlindNotes.updateFeeling(noFeeling, 2, stillBlind = true, nowUtcMs = 10)
        val changed = BlindNotes.updateFeeling(blind, 4, stillBlind = false, nowUtcMs = 20)
        val back = BlindNotes.updateFeeling(changed, 2, stillBlind = false, nowUtcMs = 30)
        assertEquals(FeelingFields(2, 2, 10, 30), back)
        assertEquals(2, BlindNotes.laterFeeling(back, blind = true), "not empty: that would read as cleared")
        assertEquals(FeelingHistory.BlindThenChanged(2, 10, 2, 30), FeelingHistory.of(back, blindMeasurement = true))
    }

    @Test
    fun feelingHistoryStatesEveryCase() {
        assertEquals(FeelingHistory.None, FeelingHistory.of(noFeeling, blindMeasurement = true))
        assertEquals(FeelingHistory.None, FeelingHistory.of(noFeeling, blindMeasurement = false))
        assertEquals(FeelingHistory.Plain(3), FeelingHistory.of(FeelingFields(3, null, null, 5), blindMeasurement = false))
        assertEquals(FeelingHistory.BlindOnly(2, 10), FeelingHistory.of(FeelingFields(2, 2, 10, null), blindMeasurement = true))
        assertEquals(FeelingHistory.BlindThenChanged(2, 10, 4, 20), FeelingHistory.of(FeelingFields(4, 2, 10, 20), blindMeasurement = true))
        // Cleared later: not the same as never cleared.
        assertEquals(FeelingHistory.BlindThenCleared(2, 10, 30), FeelingHistory.of(FeelingFields(null, 2, 10, 30), blindMeasurement = true))
        assertNull(BlindNotes.laterFeeling(FeelingFields(null, 2, 10, 30), blind = true))
        // Taken blind, rated only after the blind period: with the time it was given.
        assertEquals(FeelingHistory.AfterReveal(5, 40), FeelingHistory.of(FeelingFields(5, null, null, 40), blindMeasurement = true))
        // Blind rating cleared within the blind period, then given later.
        assertEquals(FeelingHistory.AfterReveal(4, 50), FeelingHistory.of(FeelingFields(4, null, 10, 50), blindMeasurement = true))
        assertEquals(FeelingHistory.None, FeelingHistory.of(FeelingFields(null, null, 10, null), blindMeasurement = true))
        // Rated only after the values could be seen, then cleared: the clearing is part of the history (as in the CSV) …
        assertEquals(FeelingHistory.ClearedAfterReveal(30), FeelingHistory.of(FeelingFields(null, null, null, 30), blindMeasurement = true))
        // … also when a blind rating had been cleared within the blind period before.
        assertEquals(FeelingHistory.ClearedAfterReveal(50), FeelingHistory.of(FeelingFields(null, null, 10, 50), blindMeasurement = true))
        // Not taken blind: no rating is just no rating.
        assertEquals(FeelingHistory.None, FeelingHistory.of(FeelingFields(null, null, null, 30), blindMeasurement = false))
    }


    @Test
    fun theStatusFollowsTheSessionThroughFailureEditRetryAndDiscard() = writerTest { scope ->
        val mode = HrvBlindMode(FakeSettings("on:p1"))
        val notes = FakeNotes().apply { rows["m"] = NoteFields("stored", "stored", 5, null) to "p1" }
        val w = writer(notes, mode, scope)
        val e = view(w, "m", stored = "stored")
        assertEquals(NoteStatus.NONE, e.status)
        // Saved, failed; changed back to the stored note while it was saving: the field is not overwritten.
        notes.hold = CompletableDeferred()
        notes.failNoteText = "new"
        assertTrue(e.type("new", p1))
        val first = assertNotNull(w.save(e.session, p1))
        assertEquals(NoteStatus.SAVING, e.status)
        assertTrue(e.type("stored", p1))
        notes.hold!!.complete(Unit)
        assertTrue(first.done.await().isFailure)
        assertEquals("stored", e.field)
        assertEquals(NoteStatus.FAILED, e.status)
        // Edited and saved again: stored; the older failure is superseded and no longer shown.
        assertTrue(e.type("tired", p1))
        assertEquals(NoteStatus.FAILED, e.status, "the failure stays visible until something newer is stored")
        assertNotNull(w.save(e.session, p1)).done.await().getOrThrow()
        assertEquals(NoteStatus.SAVED, e.status)
        assertTrue(e.type("tired!", p1))
        assertEquals(NoteStatus.UNSAVED, e.status)
        // Two saves in a row, the older failing after the newer was made: the newer one counts.
        notes.hold = CompletableDeferred()
        notes.failNoteText = "tired!"
        val older = assertNotNull(w.save(e.session, p1))
        assertTrue(e.type("tired!!", p1))
        val newer = assertNotNull(w.save(e.session, p1))
        notes.hold!!.complete(Unit)
        assertTrue(older.done.await().isFailure)
        assertTrue(newer.done.await().isSuccess)
        assertEquals(NoteStatus.SAVED, e.status)
        assertEquals("tired!!", e.field)
        // Failed, then discarded with the stored text in the field: nothing unsaved is left.
        notes.failNoteText = "x"
        assertTrue(e.type("x", p1))
        assertTrue(assertNotNull(w.save(e.session, p1)).done.await().isFailure)
        assertTrue(e.discard())
        assertEquals("tired!!", e.field)
        assertEquals(NoteStatus.NONE, e.status)
        assertTrue(w.setBlind(false, p1).isSuccess)
        e.close()
    }

    @Test
    fun aMeasurementStartsOnlyOnceTheSettingIsReadAndTakesItsTimeThen() = writerTest { scope ->
        val settings = FakeSettings("on:p1", ready = false)
        val mode = HrvBlindMode(settings)
        val gate = MorningGate()
        val lock = Mutex() // the recording-start lock every recording shares
        val refused = Collections.synchronizedList(mutableListOf<Int>())
        var launched = 0
        // Asked for while the setting is unread: refused with a reason, the foreground service is not started.
        assertFalse(MorningStart.request(mode.mode.value, refuse = { refused += it }) { launched++ })
        assertEquals(0, launched)
        assertEquals(listOf(R.string.morning_wait_for_setting), refused)
        // The service's own start refuses at once as well: with the lock held elsewhere it would otherwise wait.
        lock.lock()
        var settled = false
        var created = false
        val none = MorningStart.run<Unit, String>(
            mode = { mode.mode.value }, lock = lock, gate = gate, clock = { 0 }, refuse = { refused += it },
            settle = { settled = true }, resume = { null }, blocked = { null }, prepare = {},
            create = { _, _, _ -> "never".also { created = true } }, started = { created },
        )
        assertNull(none)
        assertFalse(gate.running, "not marked running")
        assertFalse(settled || created)
        assertEquals(2, refused.size)
        lock.unlock()
        // Read now: asked again, it starts. Its start time is the time it really starts, after every wait.
        settings.gate.complete(Unit)
        assertEquals(p1, mode.current())
        assertTrue(MorningStart.request(mode.mode.value, refuse = { refused += it }) { launched++ })
        assertEquals(1, launched)
        val now = AtomicLong(1_000)
        val preparing = CompletableDeferred<Unit>()
        val prepared = CompletableDeferred<Unit>()
        val got = CompletableDeferred<Pair<String?, Long>>()
        lock.lock()
        val started = scope.async {
            MorningStart.run<Unit, String>(
                mode = { mode.mode.value }, lock = lock, gate = gate, clock = { now.get() }, refuse = { refused += it },
                settle = {}, resume = { null }, blocked = { null },
                prepare = {
                    preparing.complete(Unit)
                    prepared.await()
                },
                create = { _, period, t -> got.complete(period to t); "m1" }, started = { got.isCompleted },
            )
        }
        now.set(2_000)
        lock.unlock()
        preparing.await()
        assertTrue(gate.running)
        now.set(3_000)
        prepared.complete(Unit)
        assertEquals("m1", started.await())
        assertEquals("p1" to 3_000L, got.await(), "its blind period, and the time after the waits")
        assertEquals(2, refused.size)
    }
}
