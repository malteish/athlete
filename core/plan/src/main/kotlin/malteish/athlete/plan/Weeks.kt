package malteish.athlete.plan

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/*
 * The one definition of a plan's week (spec 3.4, decided 2026-12-13). Every view and export gets its weeks from
 * [PlanWeeks.of]: Today, the plan week view, Soll-Ist, assigning a workout and the evaluation export. Each day, and so
 * each workout, belongs to exactly one week of a plan.
 *
 * Which week a day belongs to, by priority:
 *  1. a finished week that was stored ([ClosedWeek]); it never changes again,
 *  2. a plan week (`weeks[].startDate`, seven days); where two plan weeks overlap, the later start wins,
 *  3. otherwise the Monday-to-Sunday week.
 * A week is the longest unbroken run of days with the same owner. So a week outside the plan weeks can be shorter
 * than seven days where it meets a plan week or a stored week: with a plan week starting Wednesday 3 February, Monday
 * 1 and Tuesday 2 February form a short week, the plan week runs to Tuesday 9 February, and Wednesday 10 to Sunday 14
 * February form the next short week.
 */

/** A week of a plan: [start] to [end], both local dates and inclusive. At most seven days. */
data class PlanWeek(val start: LocalDate, val end: LocalDate) {
    operator fun contains(date: LocalDate): Boolean = !date.isBefore(start) && !date.isAfter(end)

    val days: List<LocalDate> get() = generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(end) }.toList()

    fun overlaps(from: LocalDate, to: LocalDate): Boolean = !end.isBefore(from) && !start.isAfter(to)
}

fun mondayOf(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

object PlanWeeks {
    private sealed interface Owner
    private data class Stored(val start: LocalDate) : Owner
    private data class Planned(val start: LocalDate) : Owner
    private data class Monday(val start: LocalDate) : Owner

    /** The weeks of one plan; build it once and ask it for many dates. */
    class Partition(weeks: List<Week>, closed: List<PlanWeek>) {
        private val starts = weeks.mapNotNull { parseDate(it.startDate) }.distinct().sorted()
        private val closed = closed.sortedBy { it.start }

        private fun stored(date: LocalDate): PlanWeek? {
            // Stored weeks never overlap: the last one starting on or before the date is the only candidate.
            var lo = 0
            var hi = closed.size - 1
            var found: PlanWeek? = null
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (closed[mid].start.isAfter(date)) hi = mid - 1 else {
                    found = closed[mid]
                    lo = mid + 1
                }
            }
            return found?.takeIf { date in it }
        }

        private fun owner(date: LocalDate): Owner =
            stored(date)?.let { Stored(it.start) }
                ?: starts.lastOrNull { !date.isBefore(it) && date.isBefore(it.plusDays(7)) }?.let { Planned(it) }
                ?: Monday(mondayOf(date))

        fun weekOf(date: LocalDate): PlanWeek {
            val owner = owner(date)
            var start = date
            var end = date
            // An owner covers at most seven days, so this stops after at most six steps either way.
            while (date.toEpochDay() - start.toEpochDay() < 6 && owner(start.minusDays(1)) == owner) start = start.minusDays(1)
            while (end.toEpochDay() - start.toEpochDay() < 6 && owner(end.plusDays(1)) == owner) end = end.plusDays(1)
            return PlanWeek(start, end)
        }

        /** The weeks that overlap [from]..[to], in order. */
        fun between(from: LocalDate, to: LocalDate): List<PlanWeek> =
            if (to.isBefore(from)) emptyList()
            else generateSequence(weekOf(from)) { w -> weekOf(w.end.plusDays(1)) }.takeWhile { !it.start.isAfter(to) }.toList()
    }

    /** The week of [date] for a plan with these plan [weeks] and stored finished weeks [closed]. */
    fun of(weeks: List<Week>, closed: List<PlanWeek>, date: LocalDate): PlanWeek = Partition(weeks, closed).weekOf(date)

    fun between(weeks: List<Week>, closed: List<PlanWeek>, from: LocalDate, to: LocalDate): List<PlanWeek> = Partition(weeks, closed).between(from, to)
}

/** The week of [date] by the plan weeks alone (no stored weeks); see [PlanWeeks]. */
fun Plan.weekOf(date: LocalDate, closed: List<PlanWeek> = emptyList()): PlanWeek = PlanWeeks.of(weeks, closed, date)
