package malteish.athlete.ui.morning

import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import malteish.athlete.data.MorningListRow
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
    )

    @Test
    fun csvHasMetadataHeaderAndOneRowPerAttempt() {
        val rows = listOf(
            // Day 0: a failed attempt, then a valid one (counted), then a second valid one (not counted).
            row("a", 0, 6, validity = "TOO_MANY_ARTIFACTS", ln = null, blind = true, blindNote = "strap slipped", note = "strap slipped", blindNoteUtcMs = ms(0, 6, 5)),
            row(
                "b", 0, 7, blind = true, blindNote = "tired, \"heavy\" legs", note = "tired, heavy legs – values low", blindNoteUtcMs = ms(0, 7, 4),
                noteEditedUtcMs = ms(20, 9),
            ),
            row("c", 0, 8, note = "=formula?"),
        )
        val csv = TableCsv.write(BlindComparison.table(rows, today = day0.plusDays(1), zone = zone))
        val lines = csv.trimEnd('\n').split('\n')
        assertEquals("# format: athlete-table-csv/1", lines[0])
        assertEquals("# view: morning-notes", lines[1])
        assertEquals("# missing value: empty cell", lines[5])
        assertEquals(
            "local_date,start_time,protocol,validity,counted_for_baseline,resting_hr [bpm],rmssd [ms],ln_rmssd [ln ms],baseline_position," +
                "taken_blind,note_written_blind,note_written_blind_at,note_later,note_later_at",
            lines[6],
        )
        assertEquals(10, lines.size)
        // Not valid: no figures (empty cells, never zero), no baseline position, the blind note as written.
        assertEquals("2027-03-01,06:00,1,too_many_artifacts,false,,,,,true,strap slipped,2027-03-01 06:05,,", lines[7])
        // Counted; too few days for a baseline, said as such; the original note beside the later edit (quoted).
        assertEquals(
            "2027-03-01,07:00,1,valid,true,52,54.6,4,not_enough_data,true,\"tired, \"\"heavy\"\" legs\",2027-03-01 07:04," +
                "\"tired, heavy legs – values low\",2027-03-21 09:00",
            lines[8],
        )
        // Not taken blind: its note is an ordinary note; a formula-like note is guarded.
        assertEquals("2027-03-01,08:00,1,valid,false,52,54.6,4,not_enough_data,false,,,'=formula?,", lines[9])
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
