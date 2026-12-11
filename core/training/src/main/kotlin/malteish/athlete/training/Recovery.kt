package malteish.athlete.training

import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.EventType
import malteish.athlete.recording.TimedEvent

/*
 * Recovery heart rate (spec 3.9 "Erholungspuls", method sheet docs/methods/recovery-hr.md): heart rate at the defined
 * end of load minus heart rate 60 s later, with documented posture and active or passive recovery. Without a pair
 * of measurements there is no result.
 */

object RecoveryParams {
    const val VERSION = 1

    /** Each of the two values is the mean of the valid values in a window of this length … */
    const val WINDOW_MS = 5_000L

    /** … holding at least this many values. */
    const val MIN_VALUES = 2

    const val AFTER_MS = 60_000L
}

/** Stored by name; do not rename. */
enum class RecoveryPosture { STANDING, SITTING, LYING, WALKING }

/** Stored by name; do not rename. */
enum class RecoveryMode { PASSIVE, ACTIVE }

data class RecoveryMark(val endUtcMs: Long, val posture: RecoveryPosture, val mode: RecoveryMode) {
    /** Event detail form, e.g. `posture=STANDING;mode=PASSIVE`. */
    fun encode(): String = "posture=${posture.name};mode=${mode.name}"

    companion object {
        fun decode(endUtcMs: Long, detail: String?): RecoveryMark? {
            val map = detail.orEmpty().split(';').mapNotNull { part -> part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            val posture = map["posture"]?.let { runCatching { RecoveryPosture.valueOf(it) }.getOrNull() } ?: return null
            val mode = map["mode"]?.let { runCatching { RecoveryMode.valueOf(it) }.getOrNull() } ?: return null
            return RecoveryMark(endUtcMs, posture, mode)
        }
    }
}

enum class RecoveryProblem {
    /** The session is still open and the 60 s have not passed yet: no result *yet*, nothing went wrong. */
    STILL_RUNNING,
    ENDED_EARLY,
    NO_VALUES_AT_END,
    NO_VALUES_AFTER_60_S,
}

sealed interface RecoveryResult {
    data class Ok(val atEndBpm: Double, val after60Bpm: Double, val endCount: Int, val afterCount: Int) : RecoveryResult {
        /** Heart rate at the end minus heart rate 60 s later, bpm. */
        val dropBpm: Double get() = atEndBpm - after60Bpm
    }
    data class NotAvailable(val problem: RecoveryProblem) : RecoveryResult
}

object RecoveryHr {
    /**
     * HR at the end = mean of the valid values received in [end − 5 s, end]; HR 60 s later = mean of the valid values
     * in [end + 55 s, end + 60 s]. Each needs at least two values.
     *
     * [sessionOpen] says the session is still recording or paused (the screen may be open during the 60 s): then a
     * measurement whose 60 s have not passed yet and that nothing ended is [RecoveryProblem.STILL_RUNNING], not
     * [RecoveryProblem.ENDED_EARLY].
     */
    fun compute(
        points: List<HrPoint>,
        endUtcMs: Long,
        events: List<TimedEvent>,
        observedUntilUtcMs: Long,
        sessionOpen: Boolean = false,
    ): RecoveryResult {
        val later = endUtcMs + RecoveryParams.AFTER_MS
        val ended = events.any {
            it.utcMs in endUtcMs..<later && when (it.type) {
                EventType.RESUME, EventType.STOP, EventType.INTERRUPTED, EventType.CONTINUE -> true
                else -> false
            }
        }
        if (!ended && sessionOpen && observedUntilUtcMs < later) return RecoveryResult.NotAvailable(RecoveryProblem.STILL_RUNNING)
        if (ended || observedUntilUtcMs < later) return RecoveryResult.NotAvailable(RecoveryProblem.ENDED_EARLY)
        fun window(from: Long, to: Long) = points.filter { it.valid && it.utcMs in from..to }.map { it.bpm }
        val atEnd = window(endUtcMs - RecoveryParams.WINDOW_MS, endUtcMs)
        if (atEnd.size < RecoveryParams.MIN_VALUES) return RecoveryResult.NotAvailable(RecoveryProblem.NO_VALUES_AT_END)
        val after = window(later - RecoveryParams.WINDOW_MS, later)
        if (after.size < RecoveryParams.MIN_VALUES) return RecoveryResult.NotAvailable(RecoveryProblem.NO_VALUES_AFTER_60_S)
        return RecoveryResult.Ok(atEnd.average(), after.average(), atEnd.size, after.size)
    }
}
