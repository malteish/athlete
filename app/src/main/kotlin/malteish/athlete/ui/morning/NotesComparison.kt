package malteish.athlete.ui.morning

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import malteish.athlete.data.MorningListRow
import malteish.athlete.hrv.BaselinePosition
import malteish.athlete.hrv.countedForBaseline
import malteish.athlete.plan.DataTable
import malteish.athlete.plan.TableColumn
import malteish.athlete.plan.TableCsv

/*
 * Measurements beside their notes (spec 3.11): every measurement attempt with its figures, validity and baseline
 * position beside the note and the feeling rating (1–5). Pure Kotlin, tested on the JVM; written as CSV in the table
 * format (docs/formats/table-csv.md, view `morning-notes`). No judgement column: the baseline position is said neutrally.
 */

object NotesComparison {
    const val VIEW = "morning-notes"

    /** Values of the `baseline_position` column besides the [BaselinePosition] names in lower case. */
    const val NOT_ENOUGH_DATA = "not_enough_data"

    val columns = listOf(
        TableColumn("local_date"),
        TableColumn("start_time"),
        TableColumn("protocol"),
        TableColumn("validity"),
        TableColumn("counted_for_baseline"),
        TableColumn("resting_hr", "bpm"),
        TableColumn("rmssd", "ms"),
        TableColumn("ln_rmssd", "ln ms"),
        TableColumn("baseline_position"),
        TableColumn("note"),
        TableColumn("feeling"),
    )

    /** Columns that hold measured values, drawn as a dash while values are hidden on screen. */
    val valueColumns = setOf("resting_hr", "rmssd", "ln_rmssd", "baseline_position")

    /** One attempt per row, oldest first. [today] closes the baseline days. */
    fun table(rows: List<MorningListRow>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): DataTable {
        val sorted = rows.sortedBy { it.startUtcMs }
        val days = buildTrend(sorted, TrendMetric.LN_RMSSD, zone, today).baseline
        val baseline = days.associateBy { it.date.toString() }
        // Counted: decided by the baseline's own rule (core/hrv), also on a day where the protocol changed.
        // Matched by measurement id (through the very instances handed in), so two attempts with the same start time
        // are never both counted.
        val measurements = sorted.map { it.dayMeasurement() }
        val chosen = countedForBaseline(measurements, days)
        val counted = sorted.filterIndexed { i, _ -> chosen.any { it === measurements[i] } }.mapTo(HashSet()) { it.id }
        val body = sorted.map { r ->
            val rowZone = runCatching { ZoneId.of(r.timeZone) }.getOrDefault(zone)
            val position = if (!r.isValid()) {
                null
            } else {
                baseline[r.localDate]?.position?.name?.lowercase() ?: NOT_ENOUGH_DATA
            }
            listOf(
                r.localDate,
                time(r.startUtcMs, rowZone),
                r.protocolVersion.toString(),
                r.validity?.lowercase() ?: "pending",
                (r.id in counted).toString(),
                TableCsv.number(r.restingHrBpm.takeIf { r.restingHrShown() }, 0),
                TableCsv.number(r.rmssdMs.takeIf { r.isValid() }, 1),
                TableCsv.number(r.lnRmssd.takeIf { r.isValid() }, 2),
                position,
                r.note,
                r.feeling?.toString(),
            )
        }
        return DataTable(
            view = VIEW,
            columns = columns,
            rows = body,
            timeBase = "local date and time of each measurement in the time zone it was taken in",
            filter = "every ended morning measurement attempt, valid or not, oldest first",
            gaps = "a day without a measurement has no row; figures that are not valid are empty cells; " +
                "baseline_position is below, within or above the normal range, or not_enough_data while the reference period is too short; " +
                "feeling is 1 (very bad) to 5 (very good), empty when none was given",
        )
    }

    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")

    private fun time(utcMs: Long, zone: ZoneId) = timeFormat.format(Instant.ofEpochMilli(utcMs).atZone(zone))
}
