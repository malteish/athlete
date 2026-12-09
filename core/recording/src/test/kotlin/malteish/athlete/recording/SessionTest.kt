package malteish.athlete.recording

import java.util.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class SessionTest {
    @Test
    fun allowedTransitions() {
        val s = SessionStateMachine
        assertEquals(SessionState.PAUSED, s.next(SessionState.RECORDING, SessionCommand.PAUSE))
        assertEquals(SessionState.RECORDING, s.next(SessionState.PAUSED, SessionCommand.RESUME))
        assertEquals(SessionState.FINISHED, s.next(SessionState.PAUSED, SessionCommand.STOP))
        assertEquals(SessionState.FINISHED, s.next(SessionState.RECORDING, SessionCommand.STOP))
        assertEquals(SessionState.INTERRUPTED, s.next(SessionState.RECORDING, SessionCommand.PROCESS_LOST))
        assertEquals(SessionState.INTERRUPTED, s.next(SessionState.PAUSED, SessionCommand.PROCESS_LOST))
        assertEquals(SessionState.RECORDING, s.next(SessionState.INTERRUPTED, SessionCommand.CONTINUE))
        assertEquals(SessionState.FINISHED, s.next(SessionState.INTERRUPTED, SessionCommand.STOP))
    }

    @Test
    fun forbiddenTransitions() {
        val s = SessionStateMachine
        assertNull(s.next(SessionState.RECORDING, SessionCommand.RESUME))
        assertNull(s.next(SessionState.PAUSED, SessionCommand.PAUSE))
        assertNull(s.next(SessionState.INTERRUPTED, SessionCommand.PAUSE))
        assertNull(s.next(SessionState.INTERRUPTED, SessionCommand.PROCESS_LOST))
        assertNull(s.next(SessionState.RECORDING, SessionCommand.CONTINUE))
        SessionCommand.entries.forEach { assertNull(s.next(SessionState.FINISHED, it), "finished must be final ($it)") }
    }

    @Test
    fun activeIntervalsSkipPausesAndInterruptionGap() {
        val events = listOf(
            TimedEvent(EventType.START, 0),
            TimedEvent(EventType.CLOCK_ANCHOR, 0),
            TimedEvent(EventType.PAUSE, 600_000),
            TimedEvent(EventType.RESUME, 660_000),
            TimedEvent(EventType.SENSOR_LOST, 700_000),
            // Process died; last data saved at 900 s, user continued at 1 000 s.
            TimedEvent(EventType.INTERRUPTED, 900_000),
            TimedEvent(EventType.CONTINUE, 1_000_000),
            TimedEvent(EventType.STOP, 1_100_000),
        )
        val intervals = activeIntervals(events)
        assertEquals(listOf(Interval(0, 600_000), Interval(660_000, 900_000), Interval(1_000_000, 1_100_000)), intervals)
        assertEquals(940_000, intervals.totalMs())
    }

    @Test
    fun openIntervalClosedAtNowOrDropped() {
        val events = listOf(TimedEvent(EventType.START, 1_000))
        assertEquals(listOf(Interval(1_000, 5_000)), activeIntervals(events, openEndMs = 5_000))
        assertEquals(emptyList(), activeIntervals(events))
    }

    @Test
    fun negativeIntervalIsDroppedNotCounted() {
        val events = listOf(TimedEvent(EventType.START, 10_000), TimedEvent(EventType.STOP, 4_000))
        assertEquals(0, activeIntervals(events).totalMs())
    }

    @Test
    fun monotonicClockIgnoresWallClockJumps() {
        var elapsed = 5_000_000_000L
        val clock = MonotonicClock(anchorUtcMs = 1_000_000, anchorElapsedNanos = elapsed) { elapsed }
        assertEquals(1_000_000, clock.nowUtcMs())
        elapsed += 2_500_000_000L
        assertEquals(1_002_500, clock.nowUtcMs())
        assertEquals(999_000, clock.toUtcMs(4_000_000_000L))
    }

    @Test
    fun uuid7HasVersionVariantAndTime() {
        val id = Uuid7.generate(1_765_000_000_123, Random(1))
        val uuid = java.util.UUID.fromString(id)
        assertEquals(7, uuid.version())
        assertEquals(2, uuid.variant())
        assertEquals(1_765_000_000_123, Uuid7.unixMillis(id))
        val later = Uuid7.generate(1_765_000_000_124, Random(2))
        assertTrue(later > id, "string order follows time order")
    }
}
