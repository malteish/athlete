package malteish.athlete.ui.morning

import malteish.athlete.sensor.SensorConnection
import malteish.athlete.sensor.SensorStatus
import malteish.athlete.ui.Signal
import malteish.athlete.ui.signal
import org.junit.Assert.assertEquals
import org.junit.Test

class MorningActionTest {
    @Test
    fun onlyAStreamingStrapWithNoContactWarningCanStart() {
        for (connection in SensorConnection.entries) {
            for (contact in listOf(true, false, null)) {
                val status = SensorStatus(connection = connection, contact = contact)
                val ready = connection == SensorConnection.STREAMING && contact != false
                assertEquals(ready, status.signal == Signal.READY)
                assertEquals(ready, morningAction(status, training = false, loaded = true) == MorningAction.START)
                assertEquals(MorningAction.RESUME, morningAction(status, training = true, loaded = true))
                assertEquals(false, morningAction(status, training = false, loaded = false) == MorningAction.START)
            }
        }
    }

    @Test
    fun showTheRelevantRecoveryAction() {
        fun action(c: SensorConnection) = morningAction(SensorStatus(connection = c), training = false, loaded = true)
        assertEquals(MorningAction.SETUP, action(SensorConnection.NOT_SET_UP))
        assertEquals(MorningAction.BLUETOOTH, action(SensorConnection.BLUETOOTH_OFF))
        assertEquals(MorningAction.PERMISSION, action(SensorConnection.NO_PERMISSION))
        assertEquals(MorningAction.CHECK, action(SensorConnection.CONNECTED))
        assertEquals(MorningAction.CHECK, action(SensorConnection.RECONNECTING))
        val noContact = SensorStatus(connection = SensorConnection.STREAMING, contact = false)
        assertEquals(MorningAction.NO_CONTACT, morningAction(noContact, training = false, loaded = true))
        assertEquals(Signal.WARNING, noContact.signal)
    }
}
