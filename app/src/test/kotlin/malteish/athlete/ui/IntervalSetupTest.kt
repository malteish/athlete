package malteish.athlete.ui

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import malteish.athlete.recording.Movement
import org.junit.Test

class IntervalSetupTest {
    @Test
    fun defaultIsAWalkRunProgram() {
        val p = assertNotNull(IntervalSetup().program())
        assertEquals("walk 300; 8x(run 60; walk 90); walk 300", p.encode())
    }

    @Test
    fun settingsRoundTripAndUnknownValuesFallBack() {
        val s = IntervalSetup(warmUpMin = "0", repeats = "4", first = Movement.BIKE, firstSec = "120", second = Movement.REST, secondSec = "30", coolDownMin = "")
        assertEquals(s, IntervalSetup.decode(s.encode()))
        assertEquals("4x(bike 120; rest 30)", s.program()!!.encode())
        assertEquals(IntervalSetup(), IntervalSetup.decode("garbage;m1=swim"))
    }

    @Test
    fun invalidValuesGiveNoProgram() {
        assertNull(IntervalSetup(repeats = "0").program())
        assertNull(IntervalSetup(repeats = "101").program())
        assertNull(IntervalSetup(firstSec = "0", secondSec = "").program())
        assertNull(IntervalSetup(warmUpMin = "x").program())
    }
}
