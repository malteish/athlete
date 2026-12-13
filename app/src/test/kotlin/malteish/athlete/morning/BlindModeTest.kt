package malteish.athlete.morning

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

    /** Notes and ratings in memory; a write can be held back to make it slow, or made to fail. */
    private class FakeNotes : NoteStorage {
        val rows = mutableMapOf<String, Pair<NoteFields, String?>>()
        val feelings = mutableMapOf<String, FeelingFields>()
        val writes = mutableListOf<String?>()
        var hold: CompletableDeferred<Unit>? = null
        var fail = false
        var failNotes = false
        var failFeelings = false
        var failFeelingValue: Int? = null

        override suspend fun read(id: String) = rows[id]

        override suspend fun write(id: String, fields: NoteFields) {
            hold?.await()
            if (fail || failNotes) error("disk full")
            writes += fields.note
            rows[id] = fields to rows.getValue(id).second
        }

        override suspend fun readFeeling(id: String) = rows[id]?.let { (feelings[id] ?: FeelingFields(null, null, null, null)) to it.second }

        override suspend fun writeFeeling(id: String, fields: FeelingFields) {
            hold?.await()
            if (fail || failFeelings || (failFeelingValue != null && fields.feeling == failFeelingValue)) error("disk full")
            writes += "feeling=${fields.feeling}"
            feelings[id] = fields
        }
    }

    private val empty = NoteFields(null, null, null, null)
    private val noFeeling = FeelingFields(null, null, null, null)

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

    @Test
    fun revealWaitsForARatingStillBeingSavedAndItCountsAsBlind() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val mode = HrvBlindMode(FakeSettings("on:p1"))
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.hold = CompletableDeferred()
            val saved = w.saveFeeling("m", 2)
            val reveal = async(Dispatchers.Default) { w.setBlind(false) }
            Thread.sleep(50)
            assertEquals(BlindMode.On("p1"), mode.mode.value, "values stay hidden until the rating is stored")
            notes.hold!!.complete(Unit)
            withTimeout(5_000) { assertTrue(saved.await().isSuccess) }
            withTimeout(5_000) { reveal.await() }
            assertEquals(BlindMode.Off, mode.mode.value)
            assertEquals(FeelingFields(2, 2, 100, null), notes.feelings.getValue("m"))
            assertEquals(FeelingWrite(1, 2, NoteWrite.Status.STORED), w.feelingWrites.value["m"])
            // Changed after the reveal: the blind rating is frozen, the change recorded.
            withTimeout(5_000) { w.saveFeeling("m", 4).await() }
            assertEquals(FeelingFields(4, 2, 100, 101), notes.feelings.getValue("m"))
            // The note is untouched by rating writes.
            assertEquals(empty, notes.rows.getValue("m").first)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun noteAndRatingWritesKeepTheirOrderAndDoNotOverwriteEachOther() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val mode = HrvBlindMode(FakeSettings("on:p1"))
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.hold = CompletableDeferred()
            val a = w.saveFeeling("m", 1)
            val b = w.save("m", "slept badly")
            val c = w.saveFeeling("m", 2)
            notes.hold!!.complete(Unit)
            withTimeout(5_000) { listOf(a, b, c).forEach { it.await() } }
            assertEquals(listOf<String?>("feeling=1", "slept badly", "feeling=2"), notes.writes)
            assertEquals("slept badly", notes.rows.getValue("m").first.blindNote)
            assertEquals(2, notes.feelings.getValue("m").blindFeeling)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aFailedRatingBlocksTheRevealUntilSavedOrDiscarded() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settings = FakeSettings("on:p1")
            val mode = HrvBlindMode(settings)
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.fail = true
            assertTrue(withTimeout(5_000) { w.saveFeeling("m", 1).await() }.isFailure)
            assertEquals(FeelingWrite(1, 1, NoteWrite.Status.FAILED), w.feelingWrites.value["m"])
            assertTrue(withTimeout(5_000) { w.setBlind(false) }.isFailure)
            assertEquals("on:p1", settings.values[HrvBlindMode.KEY])
            // Discarding the failed note write does not drop the failed rating.
            assertTrue(withTimeout(5_000) { w.discard("m").await() }.isSuccess)
            assertTrue(withTimeout(5_000) { w.setBlind(false) }.isFailure)
            assertTrue(withTimeout(5_000) { w.discardFeeling("m").await() }.isSuccess)
            assertEquals(NoteWrite.Status.DISCARDED, w.feelingWrites.value["m"]?.status)
            assertTrue(withTimeout(5_000) { w.setBlind(false) }.isSuccess)
            assertNull(notes.feelings["m"], "the stored rating stays as it was")

            // A failed rating that can be stored again is stored at the reveal, still as given blind.
            w.setBlind(true) // new period p2; the measurement of p1 is no longer unseen
            notes.rows["n"] = empty to (mode.current() as BlindMode.On).period
            notes.fail = true
            assertTrue(withTimeout(5_000) { w.saveFeeling("n", 5).await() }.isFailure)
            notes.fail = false
            assertTrue(withTimeout(5_000) { w.setBlind(false) }.isSuccess)
            assertEquals(5, notes.feelings.getValue("n").blindFeeling)
            assertEquals(NoteWrite.Status.STORED, w.feelingWrites.value["n"]?.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aRatingForAMeasurementOfAnEarlierPeriodIsNeverBlind() = runBlocking {
        // As after a restore, which always starts a new blind period (BlindRestore): rated now, it is a later rating.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val mode = HrvBlindMode(FakeSettings("on:p2"))
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            withTimeout(5_000) { w.saveFeeling("m", 3).await() }
            assertEquals(FeelingFields(3, null, null, 100), notes.feelings.getValue("m"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aRatingGivenWhileARevealWaitsIsStoredBlindBeforeValuesShowOrKeepsThemHidden() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settings = FakeSettings("on:p1")
            val mode = HrvBlindMode(settings)
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.hold = CompletableDeferred()
            val busy = w.save("m", "slept badly") // the writer is busy
            val reveal = async(Dispatchers.Default) { w.setBlind(false) } // "show values" confirmed
            Thread.sleep(50)
            // Values are still hidden: a rating given now counts as blind, and its write will fail.
            assertEquals(BlindMode.On("p1"), mode.mode.value)
            notes.failFeelings = true
            val rated = w.saveFeeling("m", 2)
            notes.hold!!.complete(Unit)
            withTimeout(5_000) { assertTrue(busy.await().isSuccess) }
            withTimeout(5_000) { assertTrue(rated.await().isFailure) }
            assertTrue(withTimeout(5_000) { reveal.await() }.isFailure, "refused: the blind rating is not stored")
            assertEquals(BlindMode.On("p1"), mode.mode.value)
            assertEquals("on:p1", settings.values[HrvBlindMode.KEY])
            // Saved again once storage works: still the blind rating, with the time it was given; then values show.
            notes.failFeelings = false
            assertTrue(withTimeout(5_000) { w.saveFeeling("m", 2).await() }.isSuccess)
            assertEquals(FeelingFields(2, 2, 101, null), notes.feelings.getValue("m"))
            assertTrue(withTimeout(5_000) { w.setBlind(false) }.isSuccess)
            assertEquals(BlindMode.Off, mode.mode.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aNoteGivenWhileARevealWaitsIsStoredBlindBeforeValuesShowOrKeepsThemHidden() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settings = FakeSettings("on:p1")
            val mode = HrvBlindMode(settings)
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.hold = CompletableDeferred()
            val busy = w.saveFeeling("m", 3)
            val reveal = async(Dispatchers.Default) { w.setBlind(false) }
            Thread.sleep(50)
            notes.failNotes = true
            val noted = w.save("m", "legs heavy")
            notes.hold!!.complete(Unit)
            withTimeout(5_000) { assertTrue(busy.await().isSuccess) }
            withTimeout(5_000) { assertTrue(noted.await().isFailure) }
            assertTrue(withTimeout(5_000) { reveal.await() }.isFailure)
            assertEquals(BlindMode.On("p1"), mode.mode.value)
            // Without a failure the reveal waits for it and the note is the blind note.
            notes.failNotes = false
            notes.hold = CompletableDeferred()
            val again = async(Dispatchers.Default) { w.setBlind(false) }
            Thread.sleep(50)
            val later = w.save("m", "legs heavy, slept badly")
            assertEquals(BlindMode.On("p1"), mode.mode.value)
            notes.hold!!.complete(Unit)
            withTimeout(5_000) { assertTrue(later.await().isSuccess) }
            assertTrue(withTimeout(5_000) { again.await() }.isSuccess)
            assertEquals(BlindMode.Off, mode.mode.value)
            assertEquals("legs heavy, slept badly", notes.rows.getValue("m").first.blindNote)
            assertNull(notes.rows.getValue("m").first.noteEditedUtcMs)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aRetryKeepsTheBlindClassificationOfTheFailedSubmission() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val mode = HrvBlindMode(FakeSettings("on:p1"))
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.fail = true
            assertTrue(withTimeout(5_000) { w.saveFeeling("m", 4).await() }.isFailure)
            assertTrue(withTimeout(5_000) { w.save("m", "tired").await() }.isFailure)
            // Whatever made the values visible meanwhile (the writer itself refuses to), a retry stays blind.
            mode.set(false)
            notes.fail = false
            assertTrue(withTimeout(5_000) { w.saveFeeling("m", 4).await() }.isSuccess)
            assertTrue(withTimeout(5_000) { w.save("m", "tired").await() }.isSuccess)
            assertEquals(FeelingFields(4, 4, 100, null), notes.feelings.getValue("m"))
            assertEquals(NoteFields("tired", "tired", 101, null), notes.rows.getValue("m").first)
            // A different value is a new submission, classified now.
            assertTrue(withTimeout(5_000) { w.saveFeeling("m", 5).await() }.isSuccess)
            assertEquals(FeelingFields(5, 4, 100, 104), notes.feelings.getValue("m"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun afterQuickTapsAndADiscardThePickerShowsTheStoredRating() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val mode = HrvBlindMode(FakeSettings("on:p1"))
            val notes = FakeNotes().apply { rows["m"] = empty to "p1" }
            val w = writer(notes, mode, scope)
            notes.hold = CompletableDeferred()
            notes.failFeelingValue = 4
            val first = w.submitFeeling("m", 2)
            val second = w.submitFeeling("m", 4) // tapped before the first write finished
            notes.hold!!.complete(Unit)
            withTimeout(5_000) { assertTrue(first.done.await().isSuccess) }
            withTimeout(5_000) { assertTrue(second.done.await().isFailure) }
            val loaded: Int? = null // as loaded when the screen opened
            assertEquals(FeelingPickerState(4, FeelingPickerState.Status.FAILED), feelingPickerState("m", loaded, w.storedFeelings.value, second.seq, w.feelingWrites.value["m"]))
            withTimeout(5_000) { w.discardFeeling("m").await() }
            assertEquals(2, notes.feelings.getValue("m").feeling)
            assertEquals(FeelingPickerState(2, FeelingPickerState.Status.NONE), feelingPickerState("m", loaded, w.storedFeelings.value, second.seq, w.feelingWrites.value["m"]))
        } finally {
            scope.cancel()
        }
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
    }

    @Test
    fun aRevealWithNothingPendingSwitchesAndAnUnreadableSettingStillSwitches() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settings = FakeSettings("garbage")
            val mode = HrvBlindMode(settings)
            val w = writer(FakeNotes(), mode, scope)
            assertEquals(BlindMode.Loading, mode.current())
            assertTrue(withTimeout(5_000) { w.setBlind(false) }.isSuccess)
            assertEquals("off", settings.values[HrvBlindMode.KEY])
            assertEquals(BlindMode.Off, mode.mode.value)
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
