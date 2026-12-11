package malteish.athlete.recording

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/*
 * Weekly volumes (spec 3.7, "Umfänge je Woche"), counted by active segments: run minutes, walk minutes and aerobic
 * minutes in total (including cycling and other cardio). A run minute counts in both run and aerobic. There is no
 * conversion factor between them. Weeks start on Monday, by the local training date of each session, so daylight
 * saving time, midnight and travel do not move a session into another week (spec 3.3).
 */

/** Active time of one endurance session by kind of movement. */
data class ActiveTime(val runMs: Long, val walkMs: Long, val aerobicMs: Long) {
    operator fun plus(other: ActiveTime) = ActiveTime(runMs + other.runMs, walkMs + other.walkMs, aerobicMs + other.aerobicMs)

    companion object {
        val ZERO = ActiveTime(0, 0, 0)
    }
}

object Volumes {
    /**
     * How the active time of one session divides. With an interval program, the program's steps decide up to its end
     * (walk and hike steps count as walking, run steps as running, rest steps in neither sum and not as aerobic);
     * time beyond the program's end, and a session without a program, counts by the session's sport. Running counts as
     * run, walking as walk, cycling and other only as aerobic.
     */
    fun activeTime(sport: Sport, program: IntervalProgram?, activeMs: Long): ActiveTime {
        val active = activeMs.coerceAtLeast(0)
        if (program == null) return bySport(sport, active)
        val totals = program.movementTotals(active)
        var run = totals[Movement.RUN] ?: 0
        var walk = (totals[Movement.WALK] ?: 0) + (totals[Movement.HIKE] ?: 0)
        val rest = totals[Movement.REST] ?: 0
        var aerobic = totals.values.sum() - rest
        val beyond = (active - program.totalMs).coerceAtLeast(0)
        if (beyond > 0) {
            val extra = bySport(sport, beyond)
            run += extra.runMs
            walk += extra.walkMs
            aerobic += extra.aerobicMs
        }
        return ActiveTime(run, walk, aerobic)
    }

    private fun bySport(sport: Sport, ms: Long): ActiveTime = when (sport) {
        Sport.RUNNING -> ActiveTime(ms, 0, ms)
        Sport.WALKING -> ActiveTime(0, ms, ms)
        Sport.CYCLING, Sport.OTHER -> ActiveTime(0, 0, ms)
    }

    fun weekStart(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    data class Item(val localDate: LocalDate, val time: ActiveTime)

    data class Week(val weekStart: LocalDate, val time: ActiveTime, val sessions: Int)

    /**
     * Sums per week from the earliest to the latest week given (or [from]..[to] when set). Weeks without any session
     * are included with zero sessions, so the caller can show them as "no entries" rather than as zero minutes.
     */
    fun weekly(items: List<Item>, from: LocalDate? = null, to: LocalDate? = null): List<Week> {
        if (items.isEmpty() && (from == null || to == null)) return emptyList()
        val byWeek = items.groupBy { weekStart(it.localDate) }
        val first = weekStart(from ?: items.minOf { it.localDate })
        val last = weekStart(to ?: items.maxOf { it.localDate })
        return generateSequence(first) { it.plusWeeks(1) }.takeWhile { !it.isAfter(last) }.map { week ->
            val list = byWeek[week].orEmpty()
            Week(week, list.fold(ActiveTime.ZERO) { acc, i -> acc + i.time }, list.size)
        }.toList()
    }
}
