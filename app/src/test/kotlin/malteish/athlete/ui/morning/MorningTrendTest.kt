package malteish.athlete.ui.morning

import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import malteish.athlete.data.MorningListRow
import malteish.athlete.hrv.BaselinePosition
import org.junit.Test

/** Synthetic measurements only; no personal data. */
class MorningTrendTest {
    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val day0: LocalDate = LocalDate.of(2027, 3, 1)

    private fun row(
        day: Long,
        ln: Double?,
        protocol: Int = 1,
        hour: Int = 7,
        validity: String = if (ln != null) "VALID" else "TOO_MANY_ARTIFACTS",
        restingHrValid: Boolean = ln != null,
    ) =
        day0.plusDays(day).let { d ->
            MorningListRow(
                id = "m$day-$hour",
                protocolVersion = protocol,
                posture = "LYING",
                state = "COMPLETE",
                startUtcMs = d.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli(),
                timeZone = zone.id,
                localDate = d.toString(),
                validity = validity,
                restingHrValid = restingHrValid,
                restingHrBpm = 50.0,
                rmssdMs = ln?.let { kotlin.math.exp(it) } ?: 80.0,
                lnRmssd = ln,
                artifactPercent = 1.0,
            )
        }

    @Test
    fun restingHrIsShownDespiteTooManyArtefactsButNotWhenTooShort() {
        val rows = listOf(
            row(0, 4.0),
            // Too many artefacts for RMSSD, but complete with a minute in one piece: resting HR counts.
            row(1, null, restingHrValid = true),
            // No uninterrupted minute: neither.
            row(2, null, validity = "TOO_SHORT", restingHrValid = false),
        )
        val hr = buildTrend(rows, TrendMetric.RESTING_HR, zone, day0.plusDays(2))
        assertEquals(listOf("m0-7", "m1-7"), hr.valueRows.map { it.id })
        assertEquals(1, hr.invalidDays.size)
        val ln = buildTrend(rows, TrendMetric.LN_RMSSD, zone, day0.plusDays(2))
        assertEquals(listOf("m0-7"), ln.valueRows.map { it.id })
        assertEquals(2, ln.invalidDays.size)
        val rmssd = buildTrend(rows, TrendMetric.RMSSD, zone, day0.plusDays(2))
        assertEquals(1, rmssd.values.size, "a stored RMSSD of an invalid measurement is not drawn")
    }

    @Test
    fun invalidDaysAreShadedOnlyWithoutAnyValidMeasurement() {
        val rows = listOf(row(0, 4.0), row(1, null), row(2, null), row(2, 4.1, hour = 8))
        val t = buildTrend(rows, TrendMetric.LN_RMSSD, zone, day0.plusDays(2))
        assertEquals(2, t.values.size)
        assertEquals(1, t.invalidDays.size)
        val start = day0.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        assertEquals(start, t.invalidDays[0].startX)
        assertEquals(start + 86_400_000L, t.invalidDays[0].endX)
    }

    @Test
    fun protocolChangesAreMarkedAtTheFirstMeasurementOfTheNewProtocol() {
        val rows = listOf(row(0, 4.0), row(1, 4.0), row(2, null, protocol = 2), row(3, 4.0, protocol = 2))
        val t = buildTrend(rows, TrendMetric.RESTING_HR, zone, day0.plusDays(3))
        assertEquals(listOf(rows[2].startUtcMs), t.protocolChanges)
        assertTrue(t.baseline.isEmpty(), "the baseline belongs to ln RMSSD only")
    }

    @Test
    fun baselineLinesForLnRmssd() {
        val rows = (0L..20L).map { row(it, 4.0) } + (30L..36L).map { row(it, 4.2) }
        val t = buildTrend(rows, TrendMetric.LN_RMSSD, zone, day0.plusDays(36))
        val last = t.baseline.last()
        assertEquals(day0.plusDays(36), last.date)
        assertEquals(BaselinePosition.ABOVE, last.position)
        assertEquals(noon(day0.plusDays(36), zone), t.recentMean.last().x)
        assertEquals(4.2, t.recentMean.last().y, 1e-12)
        assertTrue(t.lower.isNotEmpty() && t.upper.isNotEmpty())
        // Days 21–29 have no recent mean: the line breaks there.
        assertTrue(t.recentMean.any { it.gapBefore })
    }

    @Test
    fun baselineRunsUpToToday() {
        val rows = (0L..3L).map { row(it, 4.0) }
        val t = buildTrend(rows, TrendMetric.LN_RMSSD, zone, day0.plusDays(10))
        assertEquals(day0.plusDays(10), t.baseline.last().date)
        assertEquals(0, t.baseline.last().recentCount)
    }
}
