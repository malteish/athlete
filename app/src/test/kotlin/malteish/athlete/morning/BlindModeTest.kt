package malteish.athlete.morning

import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import malteish.athlete.R
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity
import malteish.athlete.ui.morning.blindSwitchMessage
import org.junit.Test

/**
 * The blind-mode setting (cold start, periods), the note rules and the ordered note writer. The writer tests run on
 * real threads (runBlocking), since the writer's queues do; they order steps with gates in the fakes (no sleeps).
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

        override suspend fun get(key: String): String? {
            gate.await()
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

        private suspend fun held() {
            waiting?.complete(Unit)
            hold?.await()
        }

        override suspend fun read(id: String) = rows[id]

        override suspend fun write(id: String, fields: NoteFields) {
            held()
            if (fail || failNotes) error("disk full")
            writes += fields.note
            rows[id] = fields to rows.getValue(id).second
        }

        override suspend fun readFeeling(id: String) = rows[id]?.let { (feelings[id] ?: FeelingFields(null, null, null, null)) to it.second }

        override suspend fun writeFeeling(id: String, fields: FeelingFields) {
            held()
            if (fail || failFeelings || (failFeelingValue != null && fields.feeling == failFeelingValue)) error("disk full")
            writes += "feeling=${fields.feeling}"
            feelings[id] = fields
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
        mode.switchOn { "p${++n}" }
        assertEquals(BlindMode.On("p1"), mode.current())
        assertEquals("on:p1", settings.stored)
        // Staying on keeps the period.
        mode.switchOn { "p${++n}" }
        assertEquals(BlindMode.On("p1"), mode.current())
        assertTrue(mode.switchOff(BlindMode.On("p1")))
        assertEquals("off", settings.stored)
        mode.switchOn { "p${++n}" }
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
        assertEquals(BlindMode.Off, HrvBlindMode.decode(null))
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

    /** The app started again over the same database: blind mode as it is then read. */
    private suspend fun afterRestart(settings: FakeSettings): BlindMode = HrvBlindMode(FakeSettings(settings.stored)).current()

    /** Runs [block] with a scope for the writer's queues on real threads; every wait is bounded. */
    private fun writerTest(block: suspend (CoroutineScope) -> Unit): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(10_000) { block(scope) }
        } finally {
            scope.cancel()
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
        // Given while the values are hidden: a rating (its write held back) and a note still being typed (a draft).
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        val rated = assertNotNull(w.submitFeeling("m", 2, p1)) // t = 100
        assertTrue(w.draft("m", "legs heavy", "", p1))
        notes.waiting!!.await()
        val reveal = w.requestBlind(false)
        // (a) and (b): admission is closed and the draft handed over (t = 101); nothing more is taken.
        w.revealing.first { it }
        assertNull(w.submitFeeling("m", 4, p1), "a tap on the blind screen now is declined")
        assertFalse(w.draft("m", "legs heavy, tired", "", p1), "typing is not taken either")
        assertIs<DeclinedException>(w.save("m", "x", p1).await().exceptionOrNull())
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
        // Afterwards: the blind editor going away hands over nothing; a tap from the blind picker is declined; a change
        // on the screen showing the values is an ordinary, later one.
        assertNull(w.closeDraft("m"))
        assertNull(w.submitFeeling("m", 5, p1))
        // The blind screen in a frame where the setting already reads "off" tags its input as hidden: declined too.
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
        val reveal = w.requestBlind(false)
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
        // Admission is open again. Saving the same rating again is its retry: blind, with the time it was given …
        notes.failFeelings = false
        val retry = assertNotNull(w.submitFeeling("m", 2, p1)) // t = 101
        assertTrue(retry.done.await().isSuccess)
        assertEquals(FeelingFields(2, 2, 100, null), notes.feelings["m"])
        // … and then the values show.
        assertTrue(w.setBlind(false).isSuccess)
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
        val failed = w.setBlind(false)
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
        assertTrue(w.setBlind(false).isSuccess)
        assertEquals("off", settings.stored)
        // A switch-on that cannot be stored says the same, and nothing changes.
        settings.putFails = true
        assertIs<BlindSettingNotSavedException>(w.setBlind(true).exceptionOrNull())
        assertEquals(BlindMode.Off, mode.mode.value)
        assertNull(blindSwitchMessage(Result.success(Unit)))
    }

    @Test
    fun anUnreadableSettingIsRevealedTheSameWayAndWaitsForWhatIsPending() = writerTest { scope ->
        val settings = FakeSettings("garbage")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        assertEquals(BlindMode.Loading, mode.current())
        // A note that cannot be stored keeps the values hidden, as with a readable setting.
        notes.failNotes = true
        assertTrue(w.save("m", "x", BlindMode.Loading).await().isFailure)
        assertIs<UnsavedNotesException>(w.setBlind(false).exceptionOrNull())
        assertEquals("garbage", settings.stored)
        assertEquals(BlindMode.Loading, mode.mode.value)
        assertTrue(w.discard("m", null).await().isSuccess)
        notes.failNotes = false
        // A note given while hidden and still being stored when the reveal is asked for.
        notes.hold = CompletableDeferred()
        notes.waiting = CompletableDeferred()
        val noted = assertNotNull(w.submit("m", "slept badly", BlindMode.Loading)) // t = 101
        notes.waiting!!.await()
        val reveal = w.requestBlind(false)
        w.revealing.first { it }
        assertNull(w.submitFeeling("m", 2, BlindMode.Loading), "closed: declined")
        // Not stored yet: the setting is untouched and, after a restart now, the values stay hidden.
        assertEquals("garbage", settings.stored)
        assertEquals(BlindMode.Loading, mode.mode.value)
        assertTrue(afterRestart(settings).hidesValues)
        notes.hold!!.complete(Unit)
        assertTrue(noted.done.await().isSuccess)
        assertTrue(reveal.await().isSuccess)
        assertEquals("off", settings.stored)
        assertEquals(BlindMode.Off, mode.mode.value)
        // With no blind period to give it in, it is an ordinary note.
        assertEquals(NoteFields("slept badly", null, null, 101), notes.rows.getValue("m").first)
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
        val reveal = w.requestBlind(false) // asked for p1
        val on = w.requestBlind(true) // asked while that reveal waits
        val stale = w.requestBlind(false) // asked for p1 as well, but runs after the switch-on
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
        w.submit("m", "tired", p1)
        notes.waiting!!.await()
        val first = w.requestBlind(false)
        val second = w.requestBlind(false)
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
        // Leaving an editor with text not handed over yet saves it (blind, as typed under hidden values).
        assertTrue(w.draft("n", "rested", "", p1))
        assertNotNull(w.closeDraft("n")).done.await() // t = 100
        assertEquals(NoteFields("rested", "rested", 100, null), notes.rows.getValue("n").first)
        // Typed, never saved explicitly; the editor's last handed-over text is the stored note (empty).
        assertTrue(w.draft("m", "t", "", p1))
        assertTrue(w.draft("m", "tired", "", p1))
        assertTrue(w.setBlind(false).isSuccess) // the draft is handed over at t = 101
        assertEquals(NoteFields("tired", "tired", 101, null), notes.rows.getValue("m").first)
        assertEquals("tired", w.writes.value["m"]?.text)
        assertEquals(NoteWrite.Status.STORED, w.writes.value["m"]?.status)
        // The blind editor goes away after the values show: nothing new to hand over, nothing stored as later.
        assertNull(w.closeDraft("m"))
        assertEquals(listOf<String?>("rested", "tired"), notes.writes)
        // A draft saved explicitly before the reveal is not handed over twice.
        w.setBlind(true)
        val p2 = assertIs<BlindMode.On>(mode.mode.value)
        notes.rows["k"] = empty to p2.period
        assertTrue(w.draft("k", "ok", "", p2))
        assertTrue(assertNotNull(w.submit("k", "ok", p2)).done.await().isSuccess)
        assertTrue(w.setBlind(false).isSuccess)
        assertNull(w.closeDraft("k"))
        assertEquals(listOf<String?>("rested", "tired", "ok"), notes.writes)
    }

    @Test
    fun discardingAFailedNoteReallyDiscardsIt() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val stored = NoteFields("stored", "stored", 50, null)
        val notes = FakeNotes().apply { rows["m"] = stored to "p1" }
        val w = writer(notes, mode, scope)
        assertTrue(w.draft("m", "new text", "stored", p1))
        notes.failNotes = true
        val failed = assertNotNull(w.submit("m", "new text", p1))
        assertTrue(failed.done.await().isFailure)
        assertIs<UnsavedNotesException>(w.setBlind(false).exceptionOrNull())
        notes.failNotes = false
        // Discarded: the editor shows the stored note again, with nothing unsaved …
        assertTrue(w.discard("m", "stored").await().isSuccess)
        assertEquals(NoteStatus.NONE, noteStatus("stored", "stored", failed.seq, w.writes.value["m"]))
        // … and leaving the screen hands nothing of the discarded text over, so it neither returns nor blocks again.
        assertNull(w.closeDraft("m"))
        assertTrue(w.setBlind(false).isSuccess)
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
        // A blind screen left over from an earlier period: declined, nothing stored.
        assertNull(w.submitFeeling("m", 3, p1))
        assertNull(w.submit("m", "x", p1))
        assertFalse(w.draft("m", "x", "", p1))
        // A screen that had not read the setting yet while it is p2: blind in p2.
        assertTrue(w.saveFeeling("m", 3, BlindMode.Loading).await().isSuccess) // t = 100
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
        notes.hold = CompletableDeferred()
        val a = w.save("m", "a", p1)
        val b = w.save("m", "b", p1) // e.g. the save on leaving the screen right after the button
        val c = w.save("m", "c", p1)
        notes.hold!!.complete(Unit)
        listOf(a, b, c).forEach { it.await() }
        assertEquals(listOf<String?>("a", "b", "c"), notes.writes)
        assertEquals("c", notes.rows.getValue("m").first.blindNote)
    }

    @Test
    fun aFailedWriteIsReportedKeptAndStoredByTheRevealStillAsBlind() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        notes.hold = CompletableDeferred()
        notes.fail = true
        val saved = assertNotNull(w.submit("m", "slept badly", p1)) // t = 100
        // An editor opened now sees the write running, with its text …
        assertEquals(NoteWrite(saved.seq, "slept badly", NoteWrite.Status.SAVING), w.writes.value["m"])
        notes.hold!!.complete(Unit)
        assertTrue(saved.done.await().isFailure)
        // … and the failure when it arrives; kept, so the editor offers it again.
        assertEquals(NoteWrite(saved.seq, "slept badly", NoteWrite.Status.FAILED), w.writes.value["m"])
        assertIs<UnsavedNotesException>(w.setBlind(false).exceptionOrNull())
        assertEquals("on:p1", settings.stored)
        // Storage works again: the reveal stores the note first, still as written blind and with its time.
        notes.fail = false
        assertTrue(w.setBlind(false).isSuccess)
        assertEquals("off", settings.stored)
        assertEquals(NoteFields("slept badly", "slept badly", 100, null), notes.rows.getValue("m").first)
        assertEquals(NoteWrite.Status.STORED, w.writes.value["m"]?.status)
        // Saved after the reveal (from the screen showing the values): frozen blind note, later edit recorded.
        assertTrue(w.save("m", "slept badly; values low", BlindMode.Off).await().isSuccess) // t = 101
        assertEquals(NoteFields("slept badly; values low", "slept badly", 100, 101), notes.rows.getValue("m").first)
    }

    @Test
    fun discardingAFailedWriteUnblocksTheRevealAndKeepsWhatIsStored() = writerTest { scope ->
        val settings = FakeSettings("on:p1")
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        notes.fail = true // fails for good
        assertTrue(w.save("m", "x", p1).await().isFailure)
        assertTrue(w.saveFeeling("m", 1, p1).await().isFailure)
        assertIs<UnsavedNotesException>(w.setBlind(false).exceptionOrNull())
        assertTrue(w.discard("m", null).await().isSuccess)
        assertEquals(NoteWrite.Status.DISCARDED, w.writes.value["m"]?.status)
        // Discarding the failed note does not drop the failed rating.
        assertIs<UnsavedNotesException>(w.setBlind(false).exceptionOrNull())
        assertTrue(w.discardFeeling("m").await().isSuccess)
        assertEquals(NoteWrite.Status.DISCARDED, w.feelingWrites.value["m"]?.status)
        assertTrue(w.setBlind(false).isSuccess)
        assertEquals("off", settings.stored)
        assertEquals(empty, notes.rows.getValue("m").first, "the stored note stays as it was")
        assertNull(notes.feelings["m"], "the stored rating stays as it was")
    }

    @Test
    fun noteAndRatingWritesKeepTheirOrderAndDoNotOverwriteEachOther() = writerTest { scope ->
        val mode = HrvBlindMode(FakeSettings("on:p1"))
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = writer(notes, mode, scope)
        notes.hold = CompletableDeferred()
        val a = w.saveFeeling("m", 1, p1)
        val b = w.save("m", "slept badly", p1)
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
        notes.hold = CompletableDeferred()
        notes.failFeelingValue = 4
        val first = assertNotNull(w.submitFeeling("m", 2, p1))
        val second = assertNotNull(w.submitFeeling("m", 4, p1)) // tapped before the first write finished
        notes.hold!!.complete(Unit)
        assertTrue(first.done.await().isSuccess)
        assertTrue(second.done.await().isFailure)
        val loaded: Int? = null // as loaded when the screen opened
        assertEquals(FeelingPickerState(4, FeelingPickerState.Status.FAILED), feelingPickerState("m", loaded, w.storedFeelings.value, second.seq, w.feelingWrites.value["m"]))
        w.discardFeeling("m").await()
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
        val loaded = 2
        var latest: Long? = null
        // As the picker does: decided by the state at the moment of the tap, read from the writer.
        fun tap(v: Int?) {
            val now = feelingPickerState("m", loaded, w.storedFeelings.value, latest, w.feelingWrites.value["m"])
            if (feelingTapSubmits(v, now)) w.submitFeeling("m", v, p1)?.let { latest = it.seq }
        }
        notes.hold = CompletableDeferred()
        tap(4)
        tap(2) // before the screen is drawn again: it sees 4 being saved, so 2 is saved, not skipped
        val last = assertNotNull(latest)
        assertEquals(FeelingWrite(last, 2, NoteWrite.Status.SAVING), w.feelingWrites.value["m"])
        notes.hold!!.complete(Unit)
        awaitStored(w, "m", last)
        assertEquals(listOf<String?>("feeling=4", "feeling=2"), notes.writes)
        assertEquals(2, notes.feelings.getValue("m").feeling)
        // Tapping what is shown and stored does nothing.
        tap(2)
        assertEquals(last, latest)
        // The old rule (state as of the last drawing, which still showed 2) would have skipped the change back.
        assertFalse(feelingTapSubmits(2, FeelingPickerState(2, FeelingPickerState.Status.NONE)))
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
        val four = assertNotNull(w.submitFeeling("m", 4, BlindMode.Off)) // t = 100
        val five = assertNotNull(w.submitFeeling("m", 5, BlindMode.Off))
        notes.hold!!.complete(Unit)
        assertTrue(four.done.await().isSuccess)
        assertTrue(five.done.await().isFailure)
        // The writer's latest outcome is the failed 5 (the picker says so); the row has the change to 4, and the
        // detail's history lines come from the row as stored, not from the outcome of a submission.
        assertEquals(FeelingWrite(five.seq, 5, NoteWrite.Status.FAILED), w.feelingWrites.value["m"])
        assertEquals(FeelingHistory.BlindThenChanged(2, 10, 4, 100), FeelingHistory.of(notes.feelings.getValue("m"), blindMeasurement = true))
    }

    @Test
    fun aRevealAskedForWhileTheSettingLoadsShowsTheValuesOnceItIsRead() = writerTest { scope ->
        val settings = FakeSettings("on:p1", ready = false)
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = BlindNoteWriter(notes, mode, scope, clock = { 7 })
        val saved = w.save("m", "early", BlindMode.Loading)
        val reveal = w.requestBlind(false) // asked for on a cold start, before the setting was read
        assertEquals(BlindMode.Loading, mode.mode.value)
        settings.gate.complete(Unit)
        assertTrue(reveal.await().isSuccess)
        assertTrue(saved.await().isSuccess)
        assertEquals(BlindMode.Off, mode.mode.value, "the early tap is not lost")
        assertEquals(listOf("off"), settings.puts)
        assertEquals(NoteFields("early", "early", 7, null), notes.rows.getValue("m").first, "stored blind before the values show")
    }

    @Test
    fun aNoteSavedWhileTheSettingLoadsWaitsForIt() = writerTest { scope ->
        val settings = FakeSettings("on:p1", ready = false)
        val mode = HrvBlindMode(settings)
        val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
        val w = BlindNoteWriter(notes, mode, scope, clock = { 7 })
        val saved = w.save("m", "early", BlindMode.Loading)
        settings.gate.complete(Unit)
        assertTrue(saved.await().isSuccess)
        assertEquals(NoteFields("early", "early", 7, null), notes.rows.getValue("m").first)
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


    /** The editor's state logic, step by step: writer outcomes as [NoteWrite.record] keeps them, status by [noteStatus]. */
    private class EditorRun(stored: String) {
        var writes = emptyMap<String, NoteWrite>()
        val stored = stored
        var field = stored // only "the user" below changes it
        var latest: Long? = null

        fun outcome(seq: Long, text: String, status: NoteWrite.Status) {
            writes = NoteWrite.record(writes, "m", NoteWrite(seq, text, status))
        }

        fun submit(seq: Long) {
            latest = seq
            outcome(seq, field, NoteWrite.Status.SAVING)
        }

        fun status() = noteStatus(field, stored, latest, writes["m"])
    }

    @Test
    fun aQuickRetryIsShownAsSavedAndALaterDiscardKeepsTheField() {
        val e = EditorRun("")
        e.field = "a"
        e.submit(1)
        e.outcome(1, "a", NoteWrite.Status.FAILED)
        assertEquals(NoteStatus.FAILED, e.status())
        e.field = "b"
        e.submit(2)
        e.outcome(2, "b", NoteWrite.Status.STORED) // before the editor ever saw "saving"
        assertEquals(NoteStatus.SAVED, e.status())
        assertEquals("b", e.field)
        e.field = "c"
        e.submit(3)
        e.outcome(3, "c", NoteWrite.Status.FAILED)
        e.outcome(3, "c", NoteWrite.Status.DISCARDED)
        assertEquals("c", e.field, "the obsolete failed text never comes back")
        assertEquals(NoteStatus.UNSAVED, e.status())
    }

    @Test
    fun discardingWithTheStoredTextInTheFieldLeavesNothingUnsaved() {
        val e = EditorRun("stored")
        e.field = "draft"
        e.submit(1)
        e.field = "stored" // back to the stored note while the save runs
        e.outcome(1, "draft", NoteWrite.Status.FAILED)
        e.outcome(1, "draft", NoteWrite.Status.DISCARDED)
        assertEquals(NoteStatus.NONE, e.status())
    }

    @Test
    fun aFailureWhileTheUserClearedTheFieldDoesNotOverwriteIt() {
        val e = EditorRun("stored")
        e.field = "new"
        e.submit(1)
        e.field = "stored" // back to the stored note while the save runs
        e.outcome(1, "new", NoteWrite.Status.FAILED)
        assertEquals("stored", e.field)
        assertEquals(NoteStatus.FAILED, e.status())
    }

    @Test
    fun failThenEditThenRetrySucceeds() {
        val e = EditorRun("")
        e.field = "tired"
        e.submit(1)
        assertEquals(NoteStatus.SAVING, e.status())
        e.outcome(1, "tired", NoteWrite.Status.FAILED)
        e.field = "tired, slept badly"
        assertEquals(NoteStatus.FAILED, e.status())
        e.submit(2)
        e.outcome(2, "tired, slept badly", NoteWrite.Status.STORED)
        assertEquals(NoteStatus.SAVED, e.status())
        e.field = "tired, slept badly!"
        assertEquals(NoteStatus.UNSAVED, e.status())
    }

    @Test
    fun aStaleFailureOfAnOlderSubmissionIsIgnored() {
        val e = EditorRun("")
        e.field = "x"
        e.submit(1)
        e.field = "y"
        e.submit(2)
        e.outcome(2, "y", NoteWrite.Status.STORED)
        e.outcome(1, "x", NoteWrite.Status.FAILED)
        assertEquals(NoteWrite(2, "y", NoteWrite.Status.STORED), e.writes["m"])
        assertEquals(NoteStatus.SAVED, e.status())
        assertEquals("y", e.field)
    }
}
