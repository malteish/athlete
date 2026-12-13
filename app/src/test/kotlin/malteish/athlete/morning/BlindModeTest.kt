package malteish.athlete.morning

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity
import org.junit.Test

/**
 * The blind-mode setting (cold start, periods), the note rules and the ordered note writer. The writer tests run on
 * real threads (runBlocking), since the writer's queue does.
 */
class BlindModeTest {
    private class FakeSettings(initial: String?, ready: Boolean = true) : SettingDao {
        val values = mutableMapOf<String, String>().apply { if (initial != null) put(HrvBlindMode.KEY, initial) }
        val gate = CompletableDeferred<Unit>().apply { if (ready) complete(Unit) }

        override suspend fun get(key: String): String? {
            gate.await()
            return values[key]
        }

        override suspend fun put(setting: SettingEntity) {
            values[setting.key] = setting.value
        }
    }

    /** Notes in memory; a write can be held back to make it slow, or made to fail. */
    private class FakeNotes : NoteStorage {
        val rows = mutableMapOf<String, Pair<NoteFields, String?>>()
        val writes = mutableListOf<String?>()
        var hold: CompletableDeferred<Unit>? = null
        var fail = false

        override suspend fun read(id: String) = rows[id]

        override suspend fun write(id: String, fields: NoteFields) {
            hold?.await()
            if (fail) error("disk full")
            writes += fields.note
            rows[id] = fields to rows.getValue(id).second
        }
    }

    private val empty = NoteFields(null, null, null, null)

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
        mode.set(true) { "p${++n}" }
        assertEquals(BlindMode.On("p1"), mode.current())
        assertEquals("on:p1", settings.values[HrvBlindMode.KEY])
        // Staying on keeps the period.
        mode.set(true) { "p${++n}" }
        assertEquals(BlindMode.On("p1"), mode.current())
        mode.set(false)
        assertEquals("off", settings.values[HrvBlindMode.KEY])
        mode.set(true) { "p${++n}" }
        assertEquals(BlindMode.On("p2"), mode.current())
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

    private suspend fun writer(notes: FakeNotes, mode: HrvBlindMode, scope: CoroutineScope): BlindNoteWriter {
        mode.current()
        var t = 100L
        return BlindNoteWriter(notes, mode, scope, clock = { t++ })
    }

    @Test
    fun revealWaitsForANoteStillBeingSavedAndTheNoteCountsAsBlind() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settings = FakeSettings("on:p1")
            val mode = HrvBlindMode(settings)
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.hold = CompletableDeferred()
            val saved = w.save("m", "felt rested")
            // The user reveals while the write is still pending.
            val reveal = async(Dispatchers.Default) { w.setBlind(false) }
            Thread.sleep(50)
            assertEquals(BlindMode.On("p1"), mode.mode.value, "values stay hidden until the note is stored")
            assertFalse(saved.isCompleted, "not 'saved' before the write finished")
            notes.hold!!.complete(Unit)
            withTimeout(5_000) { assertTrue(saved.await().isSuccess) }
            withTimeout(5_000) { reveal.await() }
            assertEquals(BlindMode.Off, mode.mode.value)
            assertEquals(NoteFields("felt rested", "felt rested", 100, null), notes.rows.getValue("m").first)
            // Saved after the reveal: frozen blind note, later edit recorded.
            withTimeout(5_000) { w.save("m", "felt rested; values high").await() }
            assertEquals(NoteFields("felt rested; values high", "felt rested", 100, 101), notes.rows.getValue("m").first)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun writesFinishInOrderAndTheLastOneWins() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val mode = HrvBlindMode(FakeSettings("on:p1"))
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.hold = CompletableDeferred()
            val a = w.save("m", "a")
            val b = w.save("m", "b") // e.g. the save on leaving the screen right after the button
            val c = w.save("m", "c")
            notes.hold!!.complete(Unit)
            withTimeout(5_000) { listOf(a, b, c).forEach { it.await() } }
            assertEquals(listOf<String?>("a", "b", "c"), notes.writes)
            assertEquals("c", notes.rows.getValue("m").first.blindNote)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aFailedWriteIsReportedAndTheQueueGoesOn() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val mode = HrvBlindMode(FakeSettings("on:p1"))
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.fail = true
            assertTrue(withTimeout(5_000) { w.save("m", "x").await() }.isFailure)
            notes.fail = false
            assertTrue(withTimeout(5_000) { w.save("m", "x").await() }.isSuccess)
            assertEquals("x", notes.rows.getValue("m").first.note)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aFailedWriteStaysPendingAndBlocksTheReveal() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settings = FakeSettings("on:p1")
            val mode = HrvBlindMode(settings)
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.fail = true
            assertTrue(withTimeout(5_000) { w.save("m", "slept badly").await() }.isFailure)
            assertEquals(NoteWrite(1, "slept badly", NoteWrite.Status.FAILED), w.writes.value["m"], "kept, so the editor offers it again")
            // Still failing: the values stay hidden.
            assertTrue(withTimeout(5_000) { w.setBlind(false) }.isFailure)
            assertEquals("on:p1", settings.values[HrvBlindMode.KEY])
            // Storage works again: the reveal stores the note first, still as written blind.
            notes.fail = false
            assertTrue(withTimeout(5_000) { w.setBlind(false) }.isSuccess)
            assertEquals("off", settings.values[HrvBlindMode.KEY])
            assertEquals("slept badly", notes.rows.getValue("m").first.blindNote)
            assertEquals(NoteWrite.Status.STORED, w.writes.value["m"]?.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun theWriterStateShowsARunningWriteAndAFailureThatArrivesLater() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val mode = HrvBlindMode(FakeSettings("on:p1"))
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            val gate = CompletableDeferred<Unit>()
            notes.hold = gate
            notes.fail = true
            val saved = w.save("m", "tired")
            // An editor opened now sees the write running, with its text …
            assertEquals(NoteWrite(1, "tired", NoteWrite.Status.SAVING), w.writes.value["m"])
            gate.complete(Unit)
            assertTrue(withTimeout(5_000) { saved.await() }.isFailure)
            // … and the failure when it arrives.
            assertEquals(NoteWrite(1, "tired", NoteWrite.Status.FAILED), w.writes.value["m"])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun discardingAFailedWriteUnblocksTheReveal() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settings = FakeSettings("on:p1")
            val mode = HrvBlindMode(settings)
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.fail = true // fails for good
            w.save("m", "x")
            assertTrue(withTimeout(5_000) { w.setBlind(false) }.isFailure)
            assertTrue(withTimeout(5_000) { w.discard("m").await() }.isSuccess)
            assertEquals(NoteWrite.Status.DISCARDED, w.writes.value["m"]?.status)
            assertTrue(withTimeout(5_000) { w.setBlind(false) }.isSuccess)
            assertEquals("off", settings.values[HrvBlindMode.KEY])
            assertNull(notes.rows.getValue("m").first.note, "the stored note stays as it was")
        } finally {
            scope.cancel()
        }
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

    @Test
    fun aNoteSavedWhileTheSettingLoadsWaitsForIt() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settings = FakeSettings("on:p1", ready = false)
            val mode = HrvBlindMode(settings)
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = BlindNoteWriter(notes, mode, scope, clock = { 7 })
            val saved = w.save("m", "early")
            settings.gate.complete(Unit)
            withTimeout(5_000) { saved.await() }
            assertEquals(NoteFields("early", "early", 7, null), notes.rows.getValue("m").first)
        } finally {
            scope.cancel()
        }
    }
}
