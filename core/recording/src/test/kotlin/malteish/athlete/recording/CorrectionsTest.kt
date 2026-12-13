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

    @Test
    fun keptRecordedDistanceComesBackWhenTheCorrectionIsRevoked() {
        val none = CorrectionLayer(emptyList())
        // Only the cached figure is left: keep it.
        assertEquals("3000.0", none.distanceToPreserve(manual = false, outdoor = true, fixCount = 0, cachedVersion = 2, cachedDistanceM = 3000.0))
        assertEquals(3000.04, none.distanceToPreserve(false, true, 0, 2, 3000.04)!!.toDouble())
        // Fixes still reproduce it, a manual or indoor session, an invalidated or empty cache: nothing to keep.
        assertNull(none.distanceToPreserve(false, true, fixCount = 10, cachedVersion = 2, cachedDistanceM = 3000.0))
        assertNull(none.distanceToPreserve(manual = true, outdoor = true, fixCount = 0, cachedVersion = 2, cachedDistanceM = 3000.0))
        assertNull(none.distanceToPreserve(false, outdoor = false, fixCount = 0, cachedVersion = 2, cachedDistanceM = 3000.0))
        assertNull(none.distanceToPreserve(false, true, 0, cachedVersion = 0, cachedDistanceM = 3000.0))
        assertNull(none.distanceToPreserve(false, true, 0, cachedVersion = 2, cachedDistanceM = 0.0))
        // A correction in force or an earlier kept value: the cache no longer holds the recorded value.
        assertNull(CorrectionLayer(listOf(c("a", CorrectionField.DISTANCE_M, "2500", 10))).distanceToPreserve(false, true, 0, 2, 2500.0))
        assertNull(CorrectionLayer(listOf(c("k", CorrectionField.RECORDED_DISTANCE_M, "3000", 10))).distanceToPreserve(false, true, 0, 2, 3000.0))

        val corrected = listOf(c("k", CorrectionField.RECORDED_DISTANCE_M, "3000", 10), c("a", CorrectionField.DISTANCE_M, "2500", 10, seq = 11))
        assertEquals(2500.0, CorrectionLayer(corrected).distanceM(0.0))
        val revoked = listOf(corrected[0], corrected[1].copy(revokedUtcMs = 20))
        assertEquals(3000.0, CorrectionLayer(revoked).distanceM(0.0))
        // Fixes that do give a distance win over a kept value (e.g. a restored backup holding both).
        assertEquals(3100.0, CorrectionLayer(revoked).distanceM(3100.0))
        assertEquals(3000.0, CorrectionLayer(revoked).distanceM(null))
        assertFalse(CorrectionLayer(revoked).isCorrected(CorrectionField.DISTANCE_M))
    }
}
