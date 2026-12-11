package malteish.athlete.training

import java.time.LocalDate
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import org.junit.Test

class LoadTest {
    private val d = LocalDate.parse("2027-01-04")

    @Test
    fun subjectiveLoad() {
        val l = SubjectiveLoads.of(5, 60 * 60_000L, 42L)!!
        assertEquals(60.0, l.minutes)
        assertEquals(300.0, l.au)
        assertEquals(42L, l.ratedUtcMs)
        assertNull(SubjectiveLoads.of(null, 60_000, null))
        assertNull(SubjectiveLoads.of(11, 60_000, null))
    }

    /** The worked example of docs/methods/load.md, averages part. */
    @Test
    fun workedExample_averages() {
        val items = listOf(
            LoadItem(d, 300.0), // RPE 5 × 60 min
            LoadItem(d.plusDays(3), null), // a session without rating
            LoadItem(d.plusDays(4), 280.0), // RPE 7 × 40 min
        )
        val days = LoadAverages.daily(items, setOf(d.plusDays(1)), until = d.plusDays(4))
        assertEquals(listOf(DayKind.LOAD, DayKind.REST, DayKind.NO_ENTRY, DayKind.INCOMPLETE, DayKind.LOAD), days.map { it.kind })
        val short = listOf(39.937, 34.620, 30.011, 26.016, 59.827)
        val long = listOf(7.058, 6.892, 6.730, 6.572, 13.005)
        days.forEachIndexed { i, day ->
            assertEquals(short[i], day.short, 0.001)
            assertEquals(long[i], day.long, 0.001)
        }
        assertEquals(46.822, days.last().difference, 0.001)
        assertEquals(3.0 / 7, days.last().shortCoverage, 1e-9)
        assertEquals(3.0 / 42, days.last().longCoverage, 1e-9)
    }

    @Test
    fun factor() {
        assertEquals(0.133122, LoadAverages.factor(7), 1e-6)
        assertEquals(0.023528, LoadAverages.factor(42), 1e-6)
    }

    @Test
    fun emptyGivesNothing() {
        assertEquals(emptyList(), LoadAverages.daily(emptyList(), emptySet(), d))
    }

    private fun s(sec: Int, bpm: Int) = HrPoint(sec * 1000L, bpm)

    private val trimpPoints = (0..25 step 5).map { s(it, 120) } + (30..55 step 5).map { s(it, 155) }

    /** The worked example of docs/methods/load.md, TRIMP part. */
    @Test
    fun workedExample_trimp() {
        val r = assertIs<TrimpResult.Ok>(Trimp.banister(trimpPoints, listOf(Interval(0, 60_000)), 50, 190, false, TrimpCoefficients.MEN))
        assertEquals(1.26201, r.trimp, 1e-5)
        assertEquals(55_000L, r.coveredMs)
        assertEquals(55.0 / 60, r.coverage, 1e-9)
    }

    @Test
    fun trimpWithGapIsNotGiven() {
        val points = trimpPoints.filter { it.utcMs != 45_000L }
        val r = assertIs<TrimpResult.NotAvailable>(Trimp.banister(points, listOf(Interval(0, 60_000)), 50, 190, false, TrimpCoefficients.MEN))
        assertEquals(TrimpProblem.TOO_LITTLE_HR, r.problem)
        assertEquals(0.75, r.coverage!!, 1e-9)
    }

    @Test
    fun trimpNeedsPlausibleEnteredValues() {
        val iv = listOf(Interval(0, 60_000))
        assertEquals(TrimpProblem.REST_OR_MAX_IMPLAUSIBLE, (Trimp.banister(trimpPoints, iv, null, 190, false, TrimpCoefficients.MEN) as TrimpResult.NotAvailable).problem)
        assertEquals(TrimpProblem.MAX_ESTIMATED, (Trimp.banister(trimpPoints, iv, 50, 190, true, TrimpCoefficients.MEN) as TrimpResult.NotAvailable).problem)
    }

    @Test
    fun trimpWomenCoefficients() {
        val r = assertIs<TrimpResult.Ok>(Trimp.banister(trimpPoints, listOf(Interval(0, 60_000)), 50, 190, false, TrimpCoefficients.WOMEN))
        val expected = 0.5 * 0.5 * 0.86 * Math.exp(1.67 * 0.5) + 25.0 / 60 * 0.75 * 0.86 * Math.exp(1.67 * 0.75)
        assertEquals(expected, r.trimp, 1e-9)
    }

    @Test
    fun workedExample_strengthWorkout() {
        // 17:00 to 17:50 with rests between sets, rated 7 (a correction of an earlier 6): 7 × 50 min = 350 AU.
        val ratedAt = 1_796_090_000_000L
        val load = SubjectiveLoads.of(7, 50 * 60_000L, ratedAt)!!
        assertEquals(50.0, load.minutes)
        assertEquals(350.0, load.au)
        assertEquals(ratedAt, load.ratedUtcMs)
    }
}
