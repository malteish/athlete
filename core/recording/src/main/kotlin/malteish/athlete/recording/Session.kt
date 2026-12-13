package malteish.athlete.recording

/**
 * Persisted state of the one active recorder (spec 5.2: running, paused, interrupted, finished).
 * The stored names are part of the database contract; do not rename.
 */
enum class SessionState {
    RECORDING,
    PAUSED,

    /** The process ended while the session was recording or paused; waits for the user to continue or finish. */
    INTERRUPTED,
    FINISHED,
}

enum class SessionCommand {
    PAUSE,
    RESUME,
    STOP,

    /** Detected on the next start: the process that owned the session is gone. */
    PROCESS_LOST,

    /** The user continues an interrupted session. */
    CONTINUE,
}

object SessionStateMachine {
    /** The state after [command], or null when the command is not allowed in [state]. */
    fun next(state: SessionState, command: SessionCommand): SessionState? = when (state) {
        SessionState.RECORDING -> when (command) {
            SessionCommand.PAUSE -> SessionState.PAUSED
            SessionCommand.STOP -> SessionState.FINISHED
            SessionCommand.PROCESS_LOST -> SessionState.INTERRUPTED
            else -> null
        }
        SessionState.PAUSED -> when (command) {
            SessionCommand.RESUME -> SessionState.RECORDING
            SessionCommand.STOP -> SessionState.FINISHED
            SessionCommand.PROCESS_LOST -> SessionState.INTERRUPTED
            else -> null
        }
        SessionState.INTERRUPTED -> when (command) {
            SessionCommand.CONTINUE -> SessionState.RECORDING
            SessionCommand.STOP -> SessionState.FINISHED
            else -> null
        }
        SessionState.FINISHED -> null
    }

    /** States in which a session belongs to a live recorder; such a session found without one is orphaned. */
    fun isLive(state: SessionState): Boolean = state == SessionState.RECORDING || state == SessionState.PAUSED
}

/**
 * Kinds of session events. Stored by name; do not rename.
 * START, RESUME and CONTINUE open an active interval; PAUSE, STOP and INTERRUPTED close it.
 */
enum class EventType {
    START,
    PAUSE,
    RESUME,
    STOP,

    /** Written when an orphaned session is found; its time is the last persisted time, so the gap is not counted. */
    INTERRUPTED,
    CONTINUE,

    /** Relates monotonic time to wall time; written at every start and continuation (spec 5.3). */
    CLOCK_ANCHOR,
    SENSOR_STREAMING,
    SENSOR_LOST,
    GPS_FIX,
    GPS_LOST,

    /** Saving exceeded the 5-second deadline or failed. */
    PERSIST_LATE,
    PERSIST_RECOVERED,

    /** A step of the interval program began ("Schrittwechsel", spec 3.1); detail names index and movement. */
    STEP,

    /** The interval program is complete; the session keeps recording. */
    PROGRAM_DONE,

    /**
     * End of load for the recovery heart rate (spec 3.9); detail holds posture and recovery mode. Written together
     * with a PAUSE at the same time, so the 60 s after it are not active time.
     */
    RECOVERY_START,
}

/** [seq] is the session-wide sequence number shared with stored fixes; null where it is not known (tests, old callers). */
data class TimedEvent(val type: EventType, val utcMs: Long, val seq: Long? = null)

data class Interval(val startMs: Long, val endMs: Long) {
    val lengthMs: Long get() = endMs - startMs
    operator fun contains(t: Long): Boolean = t in startMs..<endMs
}

/**
 * An active interval with the sequence numbers of the events that opened and closed it (null: unknown or still
 * open). A value belongs to it only if its time lies in [interval] and its sequence number lies between the two
 * events. The sequence keeps an interruption boundary even when the wall clock went back across a process death, and
 * the time keeps a late-delivered fix taken during a pause out of the following interval.
 */
data class ActiveSpan(val interval: Interval, val startSeq: Long? = null, val endSeq: Long? = null) {
    /**
     * When the closing event's sequence number is known, the closing time is inclusive: a value delivered before the
     * closing event can share its millisecond (both come from the same monotonic clock, the value never later), and
     * the live recorder, which sees the span still open, accepts it too. The sequence number keeps such a value out
     * of a span that starts at the same millisecond. Without sequence numbers the interval stays half-open.
     */
    fun contains(utcMs: Long, seq: Long?): Boolean {
        val inTime = utcMs >= interval.startMs && (if (endSeq != null) utcMs <= interval.endMs else utcMs < interval.endMs)
        return inTime && (seq == null || ((startSeq == null || seq > startSeq) && (endSeq == null || seq < endSeq)))
    }
}

/**
 * Active spans of the session, from its events in order (see [activeIntervals]).
 */
fun activeSpans(events: List<TimedEvent>, openEndMs: Long? = null): List<ActiveSpan> {
    val result = mutableListOf<ActiveSpan>()
    var open: TimedEvent? = null
    for (event in events) {
        when (event.type) {
            EventType.START, EventType.RESUME, EventType.CONTINUE -> if (open == null) open = event
            EventType.PAUSE, EventType.RECOVERY_START, EventType.STOP, EventType.INTERRUPTED -> {
                open?.let { if (event.utcMs > it.utcMs) result += ActiveSpan(Interval(it.utcMs, event.utcMs), it.seq, event.seq) }
                open = null
            }
            else -> Unit
        }
    }
    open?.let { if (openEndMs != null && openEndMs > it.utcMs) result += ActiveSpan(Interval(it.utcMs, openEndMs), it.seq, null) }
    return result
}

/**
 * Intervals in which the session was actively recording, from its events in order.
 * An interval still open at the end is closed at [openEndMs] (now, for a running session) or dropped when null.
 * Negative intervals (clock anomalies across restarts) are dropped instead of being counted.
 */
fun activeIntervals(events: List<TimedEvent>, openEndMs: Long? = null): List<Interval> = activeSpans(events, openEndMs).map { it.interval }

/** Spans without sequence numbers: membership by time only. */
fun List<Interval>.asSpans(): List<ActiveSpan> = map { ActiveSpan(it) }

fun List<Interval>.totalMs(): Long = sumOf { it.lengthMs }

fun List<Interval>.covers(t: Long): Boolean = any { t in it }

/**
 * Wall time derived from a monotonic clock, anchored once. A jump of the system clock after the anchor
 * does not change derived times, so intervals within one anchor are never negative (spec 5.3).
 */
class MonotonicClock(private val anchorUtcMs: Long, private val anchorElapsedNanos: Long, private val elapsedNanos: () -> Long) {
    fun nowElapsedNanos(): Long = elapsedNanos()
    fun nowUtcMs(): Long = toUtcMs(elapsedNanos())
    fun toUtcMs(elapsedNanos: Long): Long = anchorUtcMs + Math.floorDiv(elapsedNanos - anchorElapsedNanos, 1_000_000L)

    val anchor: Pair<Long, Long> get() = anchorUtcMs to anchorElapsedNanos
}
