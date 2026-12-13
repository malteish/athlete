package malteish.athlete.ui.morning

import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import malteish.athlete.data.MorningListRow
import malteish.athlete.morning.NoteFields
import malteish.athlete.morning.NoteHistory
import malteish.athlete.plan.TableCsv
import org.junit.Test

/** The comparison of measurements and notes and its CSV (docs/formats/table-csv.md). Synthetic data only. */
class BlindComparisonTest {
    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val day0: LocalDate = LocalDate.of(2027, 3, 1)

    private fun ms(day: Long, hour: Int, minute: Int = 0) = day0.plusDays(day).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun row(
        id: String,
        day: Long,
        hour: Int,
        validity: String = "VALID",
        ln: Double? = 4.0,
        protocol: Int = 1,
        note: String? = null,
        blind: Boolean = false,
        blindNote: String? = null,
        blindNoteUtcMs: Long? = null,
        noteEditedUtcMs: Long? = null,
        feeling: Int? = null,
        blindFeeling: Int? = null,
        blindFeelingUtcMs: Long? = null,
        feelingEditedUtcMs: Long? = null,
    ) = MorningListRow(
        id = id,
        protocolVersion = protocol,
        posture = "LYING",
        state = "COMPLETE",
        startUtcMs = ms(day, hour),
        timeZone = zone.id,
        localDate = day0.plusDays(day).toString(),
        validity = validity,
        restingHrValid = validity == "VALID",
        restingHrBpm = 52.4,
        rmssdMs = ln?.let { kotlin.math.exp(it) },
        lnRmssd = ln,
        artifactPercent = 1.0,
        note = note,
        blind = blind,
        blindNote = blindNote,
        blindNoteUtcMs = blindNoteUtcMs,
        noteEditedUtcMs = noteEditedUtcMs,
        feeling = feeling,
        blindFeeling = blindFeeling,
        blindFeelingUtcMs = blindFeelingUtcMs,
        feelingEditedUtcMs = feelingEditedUtcMs,
    )

    @Test
    fun csvHasMetadataHeaderAndOneRowPerAttempt() {
        val rows = listOf(
            // Day 0: a failed attempt, then a valid one (counted), then a second valid one (not counted).
            row(
                "a", 0, 6, validity = "TOO_MANY_ARTIFACTS", ln = null, blind = true, blindNote = "strap slipped", note = "strap slipped", blindNoteUtcMs = ms(0, 6, 5),
                feeling = 2, blindFeeling = 2, blindFeelingUtcMs = ms(0, 6, 5),
            ),
            row(
                "b", 0, 7, blind = true, blindNote = "tired, \"heavy\" legs", note = "tired, heavy legs – values low", blindNoteUtcMs = ms(0, 7, 4),
                noteEditedUtcMs = ms(20, 9), feeling = 4, blindFeeling = 2, blindFeelingUtcMs = ms(0, 7, 3), feelingEditedUtcMs = ms(20, 9, 1),
            ),
            row("c", 0, 8, note = "=formula?", feeling = 3, feelingEditedUtcMs = ms(0, 8, 10)),
        )
        val csv = TableCsv.write(BlindComparison.table(rows, today = day0.plusDays(1), zone = zone))
        val lines = csv.trimEnd('\n').split('\n')
        assertEquals("# format: athlete-table-csv/1", lines[0])
        assertEquals("# view: morning-notes", lines[1])
        assertEquals("# missing value: empty cell", lines[5])
        assertEquals(
            "local_date,start_time,protocol,validity,counted_for_baseline,resting_hr [bpm],rmssd [ms],ln_rmssd [ln ms],baseline_position," +
                "taken_blind,note_written_blind,note_written_blind_at,note_later,note_later_at," +
                "feeling_given_blind,feeling_given_blind_at,feeling_later,feeling_later_at",
            lines[6],
        )
        assertEquals(10, lines.size)
        // Not valid: no figures (empty cells, never zero), no baseline position, the blind note as written.
        // The rating given blind, unchanged since: nothing later.
        assertEquals("2027-03-01,06:00,1,too_many_artifacts,false,,,,,true,strap slipped,2027-03-01 06:05,,,2,2027-03-01 06:05,,", lines[7])
        // Counted; too few days for a baseline, said as such; the original note beside the later edit (quoted).
        assertEquals(
            "2027-03-01,07:00,1,valid,true,52,54.6,4,not_enough_data,true,\"tired, \"\"heavy\"\" legs\",2027-03-01 07:04," +
                "\"tired, heavy legs – values low\",2027-03-21 09:00,2,2027-03-01 07:03,4,2027-03-21 09:01",
            lines[8],
        )
        // Not taken blind: its note is an ordinary note; a formula-like note is guarded.
        // Its rating likewise, with the time it was given.
        assertEquals("2027-03-01,08:00,1,valid,false,52,54.6,4,not_enough_data,false,,,'=formula?,,,,3,2027-03-01 08:10", lines[9])
    }

    @Test
    fun aNoteChangedBackOrClearedLaterIsALaterChangeByItsTime() {
        val rows = listOf(
            // Written "A" blind, changed to "B" and back to "A" after the values could be seen.
            row("back", 0, 7, blind = true, blindNote = "A", note = "A", blindNoteUtcMs = ms(0, 7, 4), noteEditedUtcMs = ms(3, 9)),
            // Written "A" blind, cleared afterwards.
            row("cleared", 1, 7, blind = true, blindNote = "A", note = null, blindNoteUtcMs = ms(1, 7, 4), noteEditedUtcMs = ms(4, 9)),
            // Written "A" blind, unchanged.
            row("kept", 2, 7, blind = true, blindNote = "A", note = "A", blindNoteUtcMs = ms(2, 7, 4)),
        )
        val table = BlindComparison.table(rows, today = day0.plusDays(5), zone = zone)
        fun col(name: String) = table.columns.indexOfFirst { it.name == name }
        val cells = listOf("note_written_blind", "note_later", "note_later_at")
        // Changed back: the later note is given with its time, so it does not read as unchanged …
        assertEquals(listOf("A", "A", "2027-03-04 09:00"), cells.map { table.rows[0][col(it)] })
        // … cleared: an empty later note with a time …
        assertEquals(listOf("A", null, "2027-03-05 09:00"), cells.map { table.rows[1][col(it)] })
        // … unchanged: neither.
        assertEquals(listOf("A", null, null), cells.map { table.rows[2][col(it)] })
        assertEquals(NoteHistory.BlindThenChanged("A", ms(0, 7, 4), "A", ms(3, 9)), NoteHistory.of(NoteFields("A", "A", ms(0, 7, 4), ms(3, 9)), blindMeasurement = true))
    }

    @Test
    fun noRatingIsAnEmptyCellNeverTheMiddleAndALaterClearingKeepsItsTime() {
        val rows = listOf(
            row("none", 0, 7),
            row("cleared", 1, 7, blind = true, feeling = null, blindFeeling = 3, blindFeelingUtcMs = ms(1, 7, 2), feelingEditedUtcMs = ms(5, 9)),
        )
        val table = BlindComparison.table(rows, today = day0.plusDays(5), zone = zone)
        fun col(name: String) = table.columns.indexOfFirst { it.name == name }
        assertEquals(listOf(null, null, null, null), listOf("feeling_given_blind", "feeling_given_blind_at", "feeling_later", "feeling_later_at").map { table.rows[0][col(it)] })
        // Rated 3 blind, cleared after the values could be seen: the blind rating stays, the clearing has its time.
        assertEquals(listOf("3", "2027-03-02 07:02", null, "2027-03-06 09:00"), listOf("feeling_given_blind", "feeling_given_blind_at", "feeling_later", "feeling_later_at").map { table.rows[1][col(it)] })
    }

    @Test
    fun changedBackToTheBlindRatingIsExportedAsAChangeNotAsAClearing() {
        // 2 given blind, changed to 4 after the values could be seen, then back to 2.
        val rows = listOf(row("back", 0, 7, blind = true, feeling = 2, blindFeeling = 2, blindFeelingUtcMs = ms(0, 7, 2), feelingEditedUtcMs = ms(3, 9)))
        val table = BlindComparison.table(rows, today = day0.plusDays(5), zone = zone)
        fun col(name: String) = table.columns.indexOfFirst { it.name == name }
        assertEquals(
            listOf("2", "2027-03-01 07:02", "2", "2027-03-04 09:00"),
            listOf("feeling_given_blind", "feeling_given_blind_at", "feeling_later", "feeling_later_at").map { table.rows[0][col(it)] },
        )
    }

    @Test
    fun baselinePositionOnceEnoughReferenceDaysExist() {
        // 28 days of the same protocol: reference 21 days, recent 7.
        val rows = (0L until 28L).map { d -> row("d$d", d, 7, ln = if (d < 21) 4.0 + (d % 3) * 0.01 else 3.0) }
        val table = BlindComparison.table(rows, today = day0.plusDays(27), zone = zone)
        val position = table.columns.indexOfFirst { it.name == "baseline_position" }
        assertEquals("not_enough_data", table.rows.first()[position])
        assertEquals("below", table.rows.last()[position])
        assertTrue(table.rows.all { it[table.columns.indexOfFirst { c -> c.name == "counted_for_baseline" }] == "true" })
    }

    @Test
    fun onAProtocolChangeDayTheOldProtocolAttemptIsNotCounted() {
        val rows = listOf(
            row("d0", 0, 7),
            row("old", 1, 6, protocol = 1), // first valid attempt of the day …
            row("new", 1, 8, protocol = 2), // … but this one switches the protocol: the baseline of day 1 uses protocol 2
            row("d2", 2, 7, protocol = 2),
        )
        val table = BlindComparison.table(rows, today = day0.plusDays(2), zone = zone)
        val counted = table.columns.indexOfFirst { it.name == "counted_for_baseline" }
        assertEquals(listOf("true", "false", "false", "true"), table.rows.map { it[counted] })
    }

    @Test
    fun twoAttemptsStartingAtTheSameMillisecondAreNotBothCounted() {
        val rows = listOf(row("d0", 0, 7), row("first", 1, 7), row("twin", 1, 7, ln = 4.2))
        val table = BlindComparison.table(rows, today = day0.plusDays(1), zone = zone)
        val counted = table.columns.indexOfFirst { it.name == "counted_for_baseline" }
        assertEquals(listOf("true", "true", "false"), table.rows.map { it[counted] })
    }
}
