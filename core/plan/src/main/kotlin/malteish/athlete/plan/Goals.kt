package malteish.athlete.plan

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/*
 * Simple goals with milestones (spec 3.6). A goal declares what is measured, in which unit, which direction counts as
 * progress, the target value and the time window. The app shows where things stand; it does not judge or advise.
 * A day without an entry is never a rest day and never a zero.
 */

/** Stored by [id]; do not rename. */
enum class GoalType(val id: String) {
    /** Sessions per week ("n von m"), counted from the log. */
    PROCESS("process"),

    /** A measured value entered by the user, e.g. a benchmark result. */
    PERFORMANCE("performance"),

    /** An event with a fixed date. */
    EVENT("event"),
    ;

    companion object {
        fun byId(id: String): GoalType? = entries.firstOrNull { it.id == id }
    }
}

/** Which way is progress. Stored by [id]. */
enum class Direction(val id: String) {
    AT_LEAST("at_least"),
    AT_MOST("at_most"),
    ;

    companion object {
        fun byId(id: String): Direction? = entries.firstOrNull { it.id == id }
    }
}

data class Goal(
    /** Key; the goal is referenced from plans as `local:<key>`. */
    val key: String,
    val title: String,
    val type: GoalType,
    /** What is measured, free text, e.g. "sessions per week" or "plank". */
    val metric: String,
    val unit: String,
    val direction: Direction,
    val targetValue: Double?,
    val windowStart: LocalDate?,
    val windowEnd: LocalDate?,
    /** Process goals: the target must be reached in at least this many weeks ("n") … */
    val requiredWeeks: Int? = null,
    /** … of the weeks with entries, which must cover at least this share of the window's weeks. */
    val minCoverage: Double? = null,
    /** Event goals: the date and key facts. */
    val eventDate: LocalDate? = null,
    val eventDetails: String? = null,
    val notes: String? = null,
    val closed: Boolean = false,
    val milestones: List<Milestone> = emptyList(),
    /** Key of the fallback goal (spec 3.6, "Ausweichziel"); see [GoalFallbacks]. */
    val fallbackKey: String? = null,
    /** When the user activated the fallback; null while it is not active. Never set by the app on its own. */
    val fallbackActivatedUtcMs: Long? = null,
) {
    val ref: String get() = "local:$key"
}

/** A checkable intermediate state with a date (spec 3.6). Ticked by hand. */
data class Milestone(
    val id: String,
    val title: String,
    val date: LocalDate,
    val targetValue: Double? = null,
    val done: Boolean = false,
)

/**
 * When a milestone was ticked: saving it again (a new title, date or target) keeps the time it was first ticked;
 * unticking clears it.
 */
fun milestoneDoneUtcMs(done: Boolean, storedUtcMs: Long?, nowUtcMs: Long): Long? = if (done) storedUtcMs ?: nowUtcMs else null

/** One value entered for a performance goal. */
data class GoalEntry(val id: String, val date: LocalDate, val value: Double, val note: String? = null)

/** How a week of a process goal stands. */
enum class WeekState { REACHED, NOT_REACHED, NO_ENTRIES }

data class ProcessWeek(val weekStart: LocalDate, val sessions: Int, val state: WeekState)

/** Progress of a process goal over its window, up to [ProcessProgress.until]. */
data class ProcessProgress(
    val weeks: List<ProcessWeek>,
    val until: LocalDate,
) {
    val reached: Int get() = weeks.count { it.state == WeekState.REACHED }
    val withEntries: Int get() = weeks.count { it.state != WeekState.NO_ENTRIES }
    val coverage: Double get() = if (weeks.isEmpty()) 0.0 else withEntries.toDouble() / weeks.size
}

object GoalProgress {
    /** Monday of the week [date] lies in. */
    fun weekStart(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /**
     * Weeks of a process goal from its window start (or the first activity) to [today] or the window end. A week
     * without any logged session is shown as "no entries", not as zero: the log cannot tell a rest week from a week
     * that was not recorded.
     */
    fun process(goal: Goal, activityDates: List<LocalDate>, today: LocalDate): ProcessProgress {
        val end = listOfNotNull(goal.windowEnd, today).min()
        val start = goal.windowStart ?: activityDates.minOrNull() ?: today
        val perWeek = activityDates.filter { !it.isBefore(start) && !it.isAfter(end) }.groupingBy(::weekStart).eachCount()
        val weeks = generateSequence(weekStart(start)) { it.plusWeeks(1) }.takeWhile { !it.isAfter(end) }.map { week ->
            val count = perWeek[week] ?: 0
            val state = when {
                count == 0 -> WeekState.NO_ENTRIES
                meets(goal, count.toDouble()) -> WeekState.REACHED
                else -> WeekState.NOT_REACHED
            }
            ProcessWeek(week, count, state)
        }.toList()
        return ProcessProgress(weeks, end)
    }

    /** Whether [value] meets the goal's target in its direction; null without a target. */
    fun meets(goal: Goal, value: Double): Boolean {
        val target = goal.targetValue ?: return false
        return when (goal.direction) {
            Direction.AT_LEAST -> value >= target
            Direction.AT_MOST -> value <= target
        }
    }

    /** The best entry in the goal's direction within its window, or null. */
    fun best(goal: Goal, entries: List<GoalEntry>): GoalEntry? {
        val inWindow = entries.filter { e -> (goal.windowStart == null || !e.date.isBefore(goal.windowStart)) && (goal.windowEnd == null || !e.date.isAfter(goal.windowEnd)) }
        return when (goal.direction) {
            Direction.AT_LEAST -> inWindow.maxByOrNull { it.value }
            Direction.AT_MOST -> inWindow.minByOrNull { it.value }
        }
    }
}

/**
 * Fallback goals (spec 3.6, "Ausweichziele"): a goal may name one other goal as its fallback. References never form a
 * cycle, and a fallback becomes active only when the user activates it.
 */
object GoalFallbacks {
    /**
     * Whether letting [key] fall back to [fallbackKey] would close a cycle, following the existing references in
     * [goals] (key → fallback key). A goal cannot be its own fallback.
     */
    fun wouldCycle(goals: Map<String, String?>, key: String, fallbackKey: String?): Boolean {
        var next = fallbackKey
        val seen = mutableSetOf(key)
        while (next != null) {
            if (!seen.add(next)) return true
            next = goals[next]
        }
        return false
    }

    /** The goals that name [key] as their fallback. */
    fun fallbackFor(goals: List<Goal>, key: String): List<Goal> = goals.filter { it.fallbackKey == key }

    /** The chain of fallbacks below [key], in order, without [key] itself. */
    fun chain(goals: Map<String, String?>, key: String): List<String> {
        val out = mutableListOf<String>()
        var next = goals[key]
        while (next != null && next != key && next !in out) {
            out += next
            next = goals[next]
        }
        return out
    }
}
