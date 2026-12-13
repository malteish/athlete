package malteish.athlete.ui.morning

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import malteish.athlete.data.MorningListRow
import malteish.athlete.hrv.BaselinePosition
import malteish.athlete.hrv.countedForBaseline
import malteish.athlete.morning.BlindNotes
import malteish.athlete.morning.FeelingFields
import malteish.athlete.morning.NoteFields
import malteish.athlete.plan.DataTable
import malteish.athlete.plan.TableColumn
import malteish.athlete.plan.TableCsv

/*
 * The comparison after a blind period (spec 3.11 "Blindmodus"): every measurement attempt with its figures beside
 * the note and the feeling rating (1–5) as given blind and any later change. Pure Kotlin, tested on the JVM; written as CSV in the table format
 * (docs/formats/table-csv.md, view `morning-notes`). No judgement column: the baseline position is said neutrally.
 */

object BlindComparison {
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
        TableColumn("taken_blind"),
        TableColumn("note_written_blind"),
        TableColumn("note_written_blind_at"),
        TableColumn("note_later"),
        TableColumn("note_later_at"),
        TableColumn("feeling_given_blind"),
        TableColumn("feeling_given_blind_at"),
        TableColumn("feeling_later"),
        TableColumn("feeling_later_at"),
    )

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
            val notes = NoteFields(r.note, r.blindNote, r.blindNoteUtcMs, r.noteEditedUtcMs)
            val later = BlindNotes.laterNote(notes, r.blind)
            val feelings = FeelingFields(r.feeling, r.blindFeeling, r.blindFeelingUtcMs, r.feelingEditedUtcMs)
            val laterFeeling = BlindNotes.laterFeeling(feelings, r.blind)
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
                r.blind.toString(),
                r.blindNote.takeIf { r.blind },
                r.blindNoteUtcMs?.takeIf { r.blind }?.let { dateTime(it, rowZone) },
                later,
                if (later != null || r.noteEditedUtcMs != null) r.noteEditedUtcMs?.let { dateTime(it, rowZone) } else null,
                r.blindFeeling?.takeIf { r.blind }?.toString(),
                r.blindFeelingUtcMs?.takeIf { r.blind }?.let { dateTime(it, rowZone) },
                laterFeeling?.toString(),
                r.feelingEditedUtcMs?.let { dateTime(it, rowZone) },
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
    private val dateTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    private fun time(utcMs: Long, zone: ZoneId) = timeFormat.format(Instant.ofEpochMilli(utcMs).atZone(zone))

    private fun dateTime(utcMs: Long, zone: ZoneId) = dateTimeFormat.format(Instant.ofEpochMilli(utcMs).atZone(zone))
}
