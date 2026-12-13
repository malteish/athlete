package malteish.athlete.hrv

import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class BaselineTest {
    private val day0: LocalDate = LocalDate.of(2027, 1, 1)
    private fun day(n: Long): LocalDate = day0.plusDays(n)
    private fun v(n: Long, value: Double, protocol: Int = 1) = DailyValue(day(n), protocol, value)

    /**
     * The worked example of docs/methods/morning-measurement.md: 21 reference days with ln RMSSD 3.90, 3.91, …,
     * 4.10 (days 0–20, in shuffled order), nothing on days 21–29, then 4.10 on days 30–33. On day 36 the recent
     * days are 30–36 and the reference period days −30…29.
     */
    @Test
    fun workedExample_byHand() {
        val reference = (0L..20L).shuffled(kotlin.random.Random(1)).map { v(it, 3.90 + 0.01 * it) }
        val recent = (30L..33L).map { v(it, 4.10) }
        val days = baseline(reference + recent, until = day(36))
        val d = days.single { it.date == day(36) }

        assertEquals(4, d.recentCount)
        assertEquals(4.10, d.recentMean!!, 1e-12)
        assertEquals(21, d.referenceCount)
        assertEquals(4.00, d.centre!!, 1e-12)
        // Absolute deviations 0, 0.01, 0.01, …, 0.10, 0.10: the 11th of 21 is 0.05.
        assertEquals(1.4826 * 0.05, d.spread!!, 1e-12)
        assertEquals(4.00 - 0.5 * 1.4826 * 0.05, d.lower!!, 1e-12)
        assertEquals(4.00 + 0.5 * 1.4826 * 0.05, d.upper!!, 1e-12)
        assertEquals(BaselinePosition.ABOVE, d.position)
    }

    @Test
    fun oneValuePerCalendarDay() {
        val b = baseline((0L..36L).map { v(it, 4.0) })
        assertEquals(37, b.size)
        assertEquals(day(0), b.first().date)
        assertEquals(day(36), b.last().date)
    }

    @Test
    fun tooFewRecentOrReferenceValuesGiveNoFigure() {
        // 20 reference values only.
        val values = (0L..19L).map { v(it, 4.0) } + (30L..32L).map { v(it, 4.0) }
        val d = baseline(values, until = day(36)).last()
        assertEquals(3, d.recentCount)
        assertNull(d.recentMean, "3 of the last 7 days are not enough")
        assertEquals(20, d.referenceCount)
        assertNull(d.centre)
        assertNull(d.position)
    }

    @Test
    fun recentDaysAreNotPartOfTheReference() {
        // Values on 40 consecutive days: on day 39 the recent days are 33–39 and the reference 0–32 (33 values).
        val b = baseline((0L..39L).map { v(it, 4.0) }).last()
        assertEquals(7, b.recentCount)
        assertEquals(33, b.referenceCount)
    }

    @Test
    fun referencePeriodIsSixtyDaysLong() {
        val b = baseline((0L..99L).map { v(it, 4.0) }).last()
        assertEquals(60, b.referenceCount)
    }

    @Test
    fun aProtocolChangeStartsAgain() {
        val before = (0L..39L).map { v(it, 4.0, protocol = 1) }
        val after = listOf(v(40, 3.5, protocol = 2))
        val b = baseline(before + after)
        assertEquals(1, b[39].protocolVersion)
        assertEquals(BaselinePosition.WITHIN, b[39].position)
        val last = b.last()
        assertEquals(2, last.protocolVersion)
        assertEquals(1, last.recentCount)
        assertEquals(0, last.referenceCount)
        assertNull(last.position)
    }

    @Test
    fun anInvalidMeasurementUnderANewProtocolAlsoStartsAgain() {
        val values = (0L..39L).map { v(it, 4.0, protocol = 1) }
        val invalid = listOf(DayMeasurement(day(40), 0, 2, null))
        val b = baseline(values, until = day(41), measurements = invalid)
        assertEquals(1, b[39].protocolVersion)
        assertEquals(2, b.last().protocolVersion)
        assertEquals(0, b.last().recentCount)
        assertNull(b.last().position)
    }

    @Test
    fun boundsCountAsWithin() {
        // Reference all 4.0: spread 0, range 4.0–4.0.
        val b = baseline((0L..20L).map { v(it, 4.0) } + (30L..36L).map { v(it, 4.0) }).last()
        assertEquals(0.0, b.spread!!, 0.0)
        assertEquals(BaselinePosition.WITHIN, b.position)
        val below = baseline((0L..20L).map { v(it, 4.0) } + (30L..36L).map { v(it, 3.9) }).last()
        assertEquals(BaselinePosition.BELOW, below.position)
    }

    @Test
    fun firstValidMeasurementRepresentsTheDay() {
        val m = listOf(
            DayMeasurement(day(0), 3_000, 1, 4.2),
            DayMeasurement(day(0), 1_000, 1, null), // earlier, but not valid
            DayMeasurement(day(0), 2_000, 1, 4.0),
            DayMeasurement(day(1), 90_000_000, 1, null),
        )
        assertEquals(listOf(DailyValue(day(0), 1, 4.0)), firstValidPerDay(m))
    }

    @Test
    fun protocolChangesAreFoundInTimeOrder() {
        val m = listOf(
            DayMeasurement(day(2), 3, 2, null),
            DayMeasurement(day(0), 1, 1, 4.0),
            DayMeasurement(day(1), 2, 1, 4.0),
            DayMeasurement(day(3), 4, 3, 4.0),
        )
        assertEquals(listOf(2, 3), protocolChanges(m).map { it.protocolVersion })
        assertEquals(emptyList(), protocolChanges(emptyList()))
    }

    @Test
    fun medianOfEvenAndOdd() {
        assertEquals(2.0, median(listOf(3.0, 1.0, 2.0)), 0.0)
        assertEquals(2.5, median(listOf(4.0, 1.0, 2.0, 3.0)), 0.0)
    }

    @Test
    fun countedMeasurementFollowsTheProtocolInEffect() {
        fun m(n: Long, hour: Int, value: Double?, protocol: Int) = DayMeasurement(day(n), day(n).toEpochDay() * 86_400_000L + hour * 3_600_000L, protocol, value)
        val firstDay = m(0, 7, 4.0, 1)
        val oldProtocol = m(1, 6, 4.1, 1) // first valid of day 1 ...
        val newProtocol = m(1, 8, 4.2, 2) // ... but a later measurement that day changes the protocol
        val secondOfDay = m(2, 9, 4.3, 2)
        val firstOfDay = m(2, 7, 4.4, 2)
        val all = listOf(firstDay, oldProtocol, newProtocol, secondOfDay, firstOfDay)
        val days = baseline(firstValidPerDay(all), measurements = all)
        val counted = countedForBaseline(all, days)
        // Day 1: protocol 2 is in effect, so the day's first valid value (protocol 1) is not used, and the
        // protocol-2 measurement is not the day's representative: nothing counts that day.
        assertEquals(setOf(firstDay, firstOfDay), counted)
        assertEquals(2, days.single { it.date == day(1) }.protocolVersion)
    }
}
