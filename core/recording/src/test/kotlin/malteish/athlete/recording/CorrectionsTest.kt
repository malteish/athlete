package malteish.athlete.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CorrectionsTest {
    /** By default, rows are stored in wall-clock order, as they are when the clock is not changed. */
    private fun c(id: String, field: CorrectionField, value: String?, at: Long, revoked: Long? = null, seq: Long = at) =
        Correction(id, field, value, at, revoked, seq)

    @Test
    fun newestUnrevokedWins() {
        val layer = CorrectionLayer(
            listOf(
                c("b", CorrectionField.DISTANCE_M, "5200", 20),
                c("a", CorrectionField.DISTANCE_M, "5000", 10),
                c("c", CorrectionField.DISTANCE_M, "9999", 30, revoked = 31),
            ),
        )
        assertEquals(5200.0, layer.distanceM(4800.0))
        assertTrue(layer.isCorrected(CorrectionField.DISTANCE_M))
        assertEquals(listOf("a", "b", "c"), layer.history.map { it.id })
    }

    @Test
    fun revokingEverythingRestoresRecordedValue() {
        val layer = CorrectionLayer(listOf(c("a", CorrectionField.DISTANCE_M, "5000", 10, revoked = 11)))
        assertEquals(4800.0, layer.distanceM(4800.0))
        assertFalse(layer.isCorrected(CorrectionField.DISTANCE_M))
    }

    @Test
    fun nullValueRemovesRecordedValue() {
        val layer = CorrectionLayer(listOf(c("a", CorrectionField.DISTANCE_M, null, 10)))
        assertNull(layer.distanceM(4800.0))
    }

    @Test
    fun sameMillisecondOrderedByStorage() {
        val layer = CorrectionLayer(listOf(c("0001", CorrectionField.RPE, "7", 5, seq = 2), c("0002", CorrectionField.RPE, "3", 5, seq = 1)))
        assertEquals(7, layer.rpe())
    }

    @Test
    fun clockSetBackDoesNotLetOlderCorrectionWin() {
        // Stored first at 10:00; the clock is then set back an hour and a newer correction is stored at 09:00.
        val layer = CorrectionLayer(
            listOf(
                c("a", CorrectionField.DISTANCE_M, "5000", at = 36_000_000, seq = 1),
                c("b", CorrectionField.DISTANCE_M, "5200", at = 32_400_000, seq = 2),
            ),
        )
        assertEquals(5200.0, layer.distanceM(4800.0))
        assertEquals(listOf("a", "b"), layer.history.map { it.id })
    }

    @Test
    fun noteAndRpe() {
        val layer = CorrectionLayer(listOf(c("a", CorrectionField.NOTE, "Knie ok", 1), c("b", CorrectionField.RPE, "6", 2)))
        assertEquals("Knie ok", layer.note())
        assertEquals(6, layer.rpe())
        assertNull(CorrectionLayer(emptyList()).rpe())
    }

    @Test
    fun validation() {
        assertEquals("5200", CorrectionField.DISTANCE_M.validate("5200"))
        assertEquals("5200.5", CorrectionField.DISTANCE_M.validate(" 5200,5 "))
        assertEquals("1234.6", CorrectionField.DISTANCE_M.validate("1234.56"))
        assertNull(CorrectionField.DISTANCE_M.validate("-1"))
        assertNull(CorrectionField.DISTANCE_M.validate("NaN"))
        assertNull(CorrectionField.DISTANCE_M.validate("1e9"))
        assertEquals("0", CorrectionField.RPE.validate("0"))
        assertNull(CorrectionField.RPE.validate("11"))
        assertNull(CorrectionField.RPE.validate("5.5"))
        assertEquals("x", CorrectionField.NOTE.validate(" x "))
    }
}
