package malteish.athlete.morning

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/** The eye's one boolean (spec 3.11) and the usability said without figures. */
class HrvVisibilityTest {
    @Test
    fun valuesAreShownByDefault() {
        assertTrue(HrvVisibility(stored = null) {}.shown.value)
    }

    @Test
    fun flippingPersistsAndIsReadBack() {
        var stored: Boolean? = null
        val v = HrvVisibility(stored) { stored = it }
        v.set(false)
        assertFalse(v.shown.value)
        assertEquals(false, stored)
        // After a restart the stored value applies.
        assertFalse(HrvVisibility(stored) {}.shown.value)
        v.set(true)
        assertTrue(HrvVisibility(stored) {}.shown.value)
    }

    @Test
    fun usabilityNamesTheReasonWithoutFigures() {
        assertEquals(Usability(true, null), Usability.of("VALID", 0))
        assertEquals(UnusableReason.POOR_CONTACT, Usability.of("TOO_MANY_ARTIFACTS", 3).reason)
        assertEquals(UnusableReason.SIGNAL_DISTURBED, Usability.of("TOO_MANY_ARTIFACTS", 0).reason)
        assertEquals(UnusableReason.SIGNAL_DISTURBED, Usability.of("TOO_MANY_ARTIFACTS", null).reason)
        assertEquals(UnusableReason.POOR_CONTACT, Usability.of("TOO_SHORT", 1).reason)
        assertEquals(UnusableReason.TOO_SHORT, Usability.of("TOO_SHORT", 0).reason)
        assertEquals(UnusableReason.INTERRUPTED, Usability.of("INTERRUPTED", 0).reason)
        assertEquals(UnusableReason.NO_BEATS, Usability.of("NO_RR", 0).reason)
        assertEquals(UnusableReason.PENDING, Usability.of(null, 0).reason)
    }
}
