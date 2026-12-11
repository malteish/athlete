package malteish.athlete.plan

import java.time.LocalDate
import kotlinx.serialization.json.JsonObject

/*
 * Pause markers and pause shifting (spec 3.4, 3.11; method sheet docs/methods/pause-shift.md). A pause marker says
 * that a day was or will be a pause (sick, travel, pause). In plan-vs-actual an open session on such a day counts as
 * paused, not as left out (see PlanTracker.weeklyBalance). Shifting is a proposal shown before anything changes; it
 * becomes one local plan revision only when the user applies it, and that revision can be undone like any other.
 */

/** Why a day is paused. Stored by [id]; do not rename. */
enum class PauseKind(val id: String) {
    SICK("sick"),
    TRAVEL("travel"),
    PAUSE("pause"),
    ;

    companion object {
        fun byId(id: String?): PauseKind? = entries.firstOrNull { it.id == id }
    }
}

/** Why an open session on a paused day is not moved. */
enum class StayReason {
    /** A fixed date or an event (race): stays fixed and visible (spec 3.4: "Feste Ereignisdaten bleiben immer fest"). */
    FIXED,

    /** The session has no window, so the plan does not say it may be moved; the user can still move it by hand. */
    NO_WINDOW,

    /** Every later day up to the end of the window is paused too. */
    NO_FREE_DAY_IN_WINDOW,
}

/** One open session on a paused day: moved to [to], or staying for [stay]. */
data class ShiftLine(val sessionKey: String, val title: String, val from: LocalDate, val to: LocalDate?, val stay: StayReason?)

object PauseShift {
    /** How far a session is moved at most when looking for a free day; a window longer than this is cut here. */
    const val MAX_DAYS = 366

    /**
     * For every open session of [state] (not in [completedKeys]) whose date is one of [paused]: the first later day
     * that is not paused and lies inside the session's window. Sessions with a fixed date or of kind event stay; so do
     * sessions without a window, because only a window says how far a session may move (spec 3.4). Days are compared
     * as local dates in the plan's time zone. With [notBefore] (the app passes today) a session is never moved to a
     * day before it, so a past paused session moves to today or later if its window allows. Sorted by date and key.
     */
    fun propose(state: PlanState, completedKeys: Set<String>, paused: Set<LocalDate>, notBefore: LocalDate? = null): List<ShiftLine> {
        if (paused.isEmpty()) return emptyList()
        return state.entities.keys.filter { it.kind == EntityKind.SESSION && it.key !in completedKeys }.mapNotNull { id ->
            val s = state.toSession(id)
            val date = runCatching { LocalDate.parse(s.localDate) }.getOrNull() ?: return@mapNotNull null
            if (date !in paused) return@mapNotNull null
            if (s.fixedDate || s.kind == SessionKind.EVENT) return@mapNotNull ShiftLine(s.key, s.title, date, null, StayReason.FIXED)
            val window = s.window ?: return@mapNotNull ShiftLine(s.key, s.title, date, null, StayReason.NO_WINDOW)
            val latest = runCatching { LocalDate.parse(window.latest) }.getOrNull() ?: return@mapNotNull ShiftLine(s.key, s.title, date, null, StayReason.NO_WINDOW)
            val first = date.plusDays(1).let { if (notBefore != null && it.isBefore(notBefore)) notBefore else it }
            val to = generateSequence(first) { it.plusDays(1) }.take(MAX_DAYS).takeWhile { !it.isAfter(latest) }.firstOrNull { it !in paused }
            if (to == null) ShiftLine(s.key, s.title, date, null, StayReason.NO_FREE_DAY_IN_WINDOW) else ShiftLine(s.key, s.title, date, to, null)
        }.sortedWith(compareBy({ it.from }, { it.sessionKey }))
    }

    /** The edit for the moved lines of [lines] (inside their windows, so no window changes); null if nothing moves. */
    fun operations(state: PlanState, lines: List<ShiftLine>): EditOperations? {
        val ops = lines.filter { it.to != null }.flatMap { line ->
            when (val r = PlanEdits.move(state, line.sessionKey, line.to!!)) {
                is EditResult.Ok -> r.operations.operations
                is EditResult.Refused -> emptyList<JsonObject>()
            }
        }
        return if (ops.isEmpty()) null else EditOperations(ops)
    }
}
