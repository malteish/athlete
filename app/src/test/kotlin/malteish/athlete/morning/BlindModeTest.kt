package malteish.athlete.morning

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity
import org.junit.Test

/** The blind-mode setting (cold start, storage) and the rules for notes written blind. */
class BlindModeTest {
    private class FakeSettings(initial: String?) : SettingDao {
        val values = mutableMapOf<String, String>().apply { if (initial != null) put(HrvBlindMode.KEY, initial) }
        val gate = CompletableDeferred<Unit>()

        override suspend fun get(key: String): String? {
            gate.await()
            return values[key]
        }

        override suspend fun put(setting: SettingEntity) {
            values[setting.key] = setting.value
        }
    }

    @Test
    fun valuesAreHiddenUntilTheSettingHasBeenRead() = runTest {
        val settings = FakeSettings(null)
        val mode = HrvBlindMode(settings)
        // Cold start: the setting has not been read; nothing may show values yet.
        assertEquals(BlindMode.Loading, mode.mode.value)
        assertTrue(mode.mode.value.hidesValues)
        settings.gate.complete(Unit)
        // Default is off.
        assertEquals(BlindMode.Off, mode.current())
        assertFalse(mode.mode.value.hidesValues)
    }

    @Test
    fun switchingStoresTheStartOfTheBlindPeriod() = runTest {
        val settings = FakeSettings("off").apply { gate.complete(Unit) }
        val mode = HrvBlindMode(settings)
        mode.set(true, nowUtcMs = 1_000)
        assertEquals(BlindMode.On(1_000), mode.current())
        assertEquals("on:1000", settings.values[HrvBlindMode.KEY])
        // Switching on again keeps the period's start.
        mode.set(true, nowUtcMs = 2_000)
        assertEquals(BlindMode.On(1_000), mode.current())
        mode.set(false)
        assertEquals(BlindMode.Off, mode.current())
        assertEquals("off", settings.values[HrvBlindMode.KEY])
    }

    @Test
    fun storedOnSurvivesARestart() = runTest {
        val settings = FakeSettings("on:42").apply { gate.complete(Unit) }
        assertEquals(BlindMode.On(42), HrvBlindMode(settings).current())
    }

    @Test
    fun unreadableValueHidesRatherThanShows() {
        assertEquals(BlindMode.Off, HrvBlindMode.decode(null))
        assertEquals(BlindMode.Off, HrvBlindMode.decode("off"))
        assertTrue(HrvBlindMode.decode("on:x").hidesValues)
        assertTrue(HrvBlindMode.decode("garbage").hidesValues)
        assertEquals(BlindMode.On(7), HrvBlindMode.decode(HrvBlindMode.encode(BlindMode.On(7))))
    }

    @Test
    fun aMeasurementIsStillBlindOnlyWithinTheSameBlindPeriod() {
        assertTrue(BlindNotes.stillBlind(taken = true, startUtcMs = 500, mode = BlindMode.On(100)))
        // Blind mode was switched off and on again after the measurement: its values could have been seen.
        assertFalse(BlindNotes.stillBlind(taken = true, startUtcMs = 500, mode = BlindMode.On(900)))
        assertFalse(BlindNotes.stillBlind(taken = true, startUtcMs = 500, mode = BlindMode.Off))
        assertFalse(BlindNotes.stillBlind(taken = false, startUtcMs = 500, mode = BlindMode.On(100)))
        assertFalse(BlindNotes.stillBlind(taken = true, startUtcMs = 500, mode = BlindMode.Loading))
    }

    @Test
    fun theNoteWrittenBlindIsKeptWhenEditedLater() {
        val empty = NoteFields(null, null, null, null)
        // Written blind, then corrected while still blind: both count as written blind.
        val first = BlindNotes.update(empty, " tired, slept badly ", stillBlind = true, nowUtcMs = 10)
        assertEquals(NoteFields("tired, slept badly", "tired, slept badly", 10, null), first)
        val second = BlindNotes.update(first, "tired", stillBlind = true, nowUtcMs = 20)
        assertEquals(NoteFields("tired", "tired", 20, null), second)
        assertNull(BlindNotes.laterNote(second, blind = true))

        // After the values could be seen: the original stays, the edit is recorded with its time.
        val edited = BlindNotes.update(second, "tired – values were low", stillBlind = false, nowUtcMs = 30)
        assertEquals(NoteFields("tired – values were low", "tired", 20, 30), edited)
        assertEquals("tired – values were low", BlindNotes.laterNote(edited, blind = true))

        // Saving the same text again changes nothing (no false edit time).
        assertEquals(edited, BlindNotes.update(edited, "tired – values were low ", stillBlind = false, nowUtcMs = 40))
    }

    @Test
    fun notesOfMeasurementsNotTakenBlindAreOrdinaryNotes() {
        val note = BlindNotes.update(NoteFields(null, null, null, null), "woken by alarm", stillBlind = false, nowUtcMs = 5)
        assertEquals(NoteFields("woken by alarm", null, null, 5), note)
        assertEquals("woken by alarm", BlindNotes.laterNote(note, blind = false))
    }
}
