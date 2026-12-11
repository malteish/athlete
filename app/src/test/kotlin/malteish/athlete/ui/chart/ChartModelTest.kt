package malteish.athlete.ui.chart

import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class ChartModelTest {
    private fun pts(vararg xy: Pair<Long, Double>) = xy.map { ChartPoint(it.first, it.second) }

    @Test
    fun zoomKeepsTheFocusInPlaceAndStaysInTheDomain() {
        val domain = XRange(0, 1_000_000)
        val z = domain.zoomed(4.0, focus = 500_000, domain = domain, minSpan = 10_000)
        assertEquals(XRange(375_000, 625_000), z)
        // Focus at a quarter stays at a quarter.
        val q = z.zoomed(2.0, focus = 437_500, domain = domain, minSpan = 10_000)
        assertEquals(XRange(406_250, 531_250), q)
        // Never narrower than the minimum, never wider than the domain.
        assertEquals(10_000, domain.zoomed(1e9, 0, domain, 10_000).span)
        assertEquals(domain, z.zoomed(0.001, 500_000, domain, 10_000))
        // Zooming at the edge does not leave the domain.
        assertEquals(XRange(0, 250_000), domain.zoomed(4.0, focus = 0, domain = domain, minSpan = 1).let { it })
    }

    @Test
    fun panIsClamped() {
        val domain = XRange(0, 100)
        assertEquals(XRange(80, 100), XRange(50, 70).panned(1_000, domain))
        assertEquals(XRange(0, 20), XRange(50, 70).panned(-1_000, domain))
    }

    @Test
    fun columnsKeepExtremesAndGaps() {
        // 10 points 1 s apart, a spike at 4 s, then a 10 s gap, then 3 points.
        val p = (0..9).map { ChartPoint(it * 1000L, if (it == 4) 180.0 else 120.0) } +
            (20..22).map { ChartPoint(it * 1000L, 130.0) }
        // 4 columns over 0..23 s: about 5.75 s per column.
        val runs = reduceToColumns(p, p.indices, 0, 23_000, columns = 4, maxGapX = 5_000)
        assertEquals(2, runs.size)
        assertEquals(listOf(120.0 to 180.0, 120.0 to 120.0), runs[0].map { it.min to it.max })
        assertEquals(listOf(130.0 to 130.0), runs[1].map { it.min to it.max })
        // Zoomed in far enough, every point gets its own column.
        val fine = reduceToColumns(p, p.indices, 0, 23_000, columns = 1000, maxGapX = 5_000)
        assertEquals(13, fine.sumOf { it.size })
    }

    @Test
    fun columnsKeepTheFirstIndexOfEachColumn() {
        val p = pts(0L to 5.0, 100L to 1.0, 200L to 9.0, 1000L to 4.0, 1100L to 3.0)
        val runs = reduceToColumns(p, p.indices, 0, 2000, columns = 2, maxGapX = 5_000)
        assertEquals(listOf(Column(0, 1.0, 9.0, 0), Column(1000, 3.0, 4.0, 3)), runs.single())
    }

    @Test
    fun aTapOnAMarkerFindsItsX() {
        // A beat line with a corrected beat at 2000 ms that stands out in y; the marker series marks it.
        val line = ChartSeries("rr", pts(0L to 800.0, 1000L to 800.0, 2000L to 1400.0, 3000L to 800.0), maxGapX = 3_500)
        val rings = ChartSeries("marks", pts(2000L to 1400.0), maxGapX = 3_500, style = SeriesStyle.POINTS, emphasis = SeriesEmphasis.MARKER, selectable = false)
        val toX = { t: Long -> t / 10f } // 1 px per 10 ms
        val toY = { v: Double -> (2000 - v).toFloat() / 2 } // 1 px per 2 ms, upwards
        // A finger slightly off the ring still hits it (at 2120 ms; with dense beats a plain x selection could take
        // a neighbour).
        assertEquals(2000L, nearestMarkerX(listOf(line, rings), 212f, 305f, 16f, 0L..3000L, toX, toY))
        // Far from the ring in y: no marker, the ordinary selection applies.
        assertNull(nearestMarkerX(listOf(line, rings), 205f, 600f, 16f, 0L..3000L, toX, toY))
        // Lines are never markers.
        assertNull(nearestMarkerX(listOf(line), 200f, 300f, 16f, 0L..3000L, toX, toY))
    }

    @Test
    fun explicitBreakSplitsARun() {
        val p = listOf(ChartPoint(0, 1.0), ChartPoint(1000, 2.0), ChartPoint(1100, 3.0, gapBefore = true))
        assertEquals(2, reduceToColumns(p, p.indices, 0, 2000, 100, 5_000).size)
    }

    @Test
    fun visibleRangeIncludesOneNeighbourEachSide() {
        val p = (0..9).map { ChartPoint(it * 10L, 0.0) }
        assertEquals(2..6, visibleIndices(p, 25, 55))
        assertEquals(0..1, visibleIndices(p, -50, 0))
        assertTrue(visibleIndices(emptyList(), 0, 1).isEmpty())
    }

    @Test
    fun selectionFindsTheNearestPointButNotAcrossAGap() {
        val hr = ChartSeries("hr", pts(0L to 100.0, 1_000L to 110.0, 2_000L to 120.0, 20_000L to 150.0), maxGapX = 5_000)
        val markers = ChartSeries("m", pts(1_000L to 110.0), maxGapX = 5_000, selectable = false)
        val s = select(listOf(hr, markers), 1_400)
        assertEquals(1, s.hit(0)!!.pointIndex)
        assertNull(s.hit(1), "markers are not selectable")
        assertNull(select(listOf(hr), 10_000).hit(0), "10 s from any value: a gap")
        assertEquals(2, select(listOf(hr), 10_000, tolerance = 12_000).hit(0)!!.pointIndex)
        assertEquals(0, nearestIndex(hr.points, -5))
        assertEquals(3, nearestIndex(hr.points, 99_999))
        assertEquals(0, nearestIndex(hr.points, 500), "ties go to the earlier point")
    }

    @Test
    fun elapsedAxisTicksAndLabels() {
        val axis = ElapsedTimeAxis(originMs = 1_000_000)
        // 10 minutes visible, at most 6 ticks: every 2 minutes.
        val ticks = axis.ticks(1_000_000, 1_600_000, 6)
        assertEquals(listOf(0, 2, 4, 6, 8, 10).map { 1_000_000L + it * 60_000L }, ticks)
        assertEquals("4:00", axis.label(1_240_000, 1_000_000, 1_600_000))
        // A zoomed view starting mid-way: ticks still at round times since the start.
        assertEquals(listOf(1_030_000L, 1_040_000L, 1_050_000L), axis.ticks(1_025_000, 1_055_000, 3))
        // Spans reaching past an hour switch to h:mm.
        assertEquals("1:05", axis.label(1_000_000 + 65 * 60_000L, 1_000_000, 1_000_000 + 2 * 3_600_000L))
        // Zoomed in past the first hour, ticks may be seconds apart: labels keep the seconds.
        val t = 1_000_000 + 3_725_000L
        assertEquals("1:02:05", axis.label(t, t - 60_000, t + 60_000))
        assertEquals("1:02", axis.label(t, t - 30 * 60_000L, t + 30 * 60_000L))
    }

    @Test
    fun calendarAxisTicksAtLocalMidnights() {
        val zone = ZoneId.of("Europe/Berlin")
        val axis = CalendarAxis(zone, Locale.GERMANY)
        fun ms(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
        // Across the change to summer time, ticks stay at local midnight.
        val from = ms(LocalDate.of(2027, 3, 26))
        val to = ms(LocalDate.of(2027, 3, 30))
        assertEquals((26..30).map { ms(LocalDate.of(2027, 3, it)) }, axis.ticks(from, to, 10))
        assertEquals("28.03.", axis.label(ms(LocalDate.of(2027, 3, 28)), from, to).let { if (it.endsWith(".")) it else "$it." })
        // About two months with at most 10 ticks: Mondays.
        val weeks = axis.ticks(ms(LocalDate.of(2027, 1, 1)), ms(LocalDate.of(2027, 3, 1)), 10)
        assertTrue(weeks.all { java.time.Instant.ofEpochMilli(it).atZone(zone).dayOfWeek == java.time.DayOfWeek.MONDAY })
        // A year with at most 6 ticks: quarters.
        val quarters = axis.ticks(ms(LocalDate.of(2027, 1, 1)), ms(LocalDate.of(2027, 12, 31)), 6)
        assertEquals(listOf(1, 4, 7, 10).map { ms(LocalDate.of(2027, it, 1)) }, quarters)
    }

    @Test
    fun shortDatesDropOnlyTheYear() {
        assertEquals("dd.MM", CalendarAxis.withoutYear("dd.MM.yy"))
        assertEquals("M/d", CalendarAxis.withoutYear("M/d/yy"))
        // ISO-style locales put the year first; the day must stay.
        assertEquals("MM-dd", CalendarAxis.withoutYear("y-MM-dd"))
        assertEquals("M. d.", CalendarAxis.withoutYear("yy. M. d."))
        val zone = ZoneId.of("Europe/Stockholm")
        val day = LocalDate.of(2026, 12, 11).atStartOfDay(zone).toInstant().toEpochMilli()
        val label = CalendarAxis(zone, Locale.forLanguageTag("sv-SE")).label(day, day - 86_400_000L, day + 86_400_000L)
        assertTrue(label.contains("11"), label)
        assertTrue(!label.contains("2026"), label)
    }

    @Test
    fun niceYScale() {
        val s = yScale(97.0, 163.0)
        assertEquals(20.0, s.step)
        assertEquals(80.0, s.min)
        assertEquals(180.0, s.max)
        assertEquals(listOf(80.0, 100.0, 120.0, 140.0, 160.0, 180.0), s.ticks)
        val flat = yScale(60.0, 60.0)
        assertTrue(flat.min < 60.0 && flat.max > 60.0)
        assertEquals(0.5, yScale(3.1, 4.9).step)
    }
}
