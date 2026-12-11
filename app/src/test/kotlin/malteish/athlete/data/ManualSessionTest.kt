package malteish.athlete.data

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull
import malteish.athlete.recording.Sport
import org.junit.Test

class ManualSessionTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private fun entry(date: String, time: String, minutes: Long) =
        ManualSession(Sport.RUNNING, true, LocalDate.parse(date), LocalTime.parse(time), minutes * 60_000, berlin)

    @Test
    fun startIsLocalTimeInItsZone() {
        // 2026-03-29 is the switch to summer time in Berlin: 10:00 local is 08:00 UTC.
        assertEquals(1_774_771_200_000, entry("2026-03-29", "10:00", 30).startUtcMs)
        assertEquals(1_774_771_200_000 + 30 * 60_000, entry("2026-03-29", "10:00", 30).endUtcMs)
    }

    @Test
    fun problems() {
        val now = entry("2026-12-11", "12:00", 0).startUtcMs
        assertNull(entry("2026-12-11", "10:00", 60).problem(now))
        assertEquals(ManualSession.Problem.IN_FUTURE, entry("2026-12-11", "11:30", 60).problem(now))
        assertEquals(ManualSession.Problem.DURATION, entry("2026-12-11", "10:00", 0).problem(now))
        assertEquals(ManualSession.Problem.DURATION, entry("2026-12-09", "10:00", 24 * 60 + 1).problem(now))
    }
}
