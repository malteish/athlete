package malteish.athlete.training

import java.time.LocalDate
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval
import malteish.athlete.recording.Sport
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class ZonesTest {
    private fun set(
        anchor: ZoneAnchor = ZoneAnchor.THRESHOLDS,
        t1: Int? = 140,
        t2: Int? = 165,
        rest: Int? = null,
        max: Int? = null,
        maxSource: MaxSource? = null,
        age: Int? = null,
        scheme: FiveZoneScheme? = null,
        upperInclusive: Boolean = false,
        validFrom: String = "2027-01-01",
        id: String = "z1",
    ) = ZoneSet(id, Sport.RUNNING, LocalDate.parse(validFrom), anchor, t1, t2, rest, max, maxSource, age, scheme, emptyList(), upperInclusive, "Labor")

    private fun ok(r: ZoneResult): ZoneResult.Ok = assertIs<ZoneResult.Ok>(r)

    private fun s(sec: Int, bpm: Int) = HrPoint(sec * 1000L, bpm)

    /** The worked example of docs/methods/hr-zones.md. */
    private val examplePoints = listOf(
        s(0, 130), s(5, 138), s(10, 140), s(15, 150), s(20, 165), s(25, 170),
        // 15 s without a value: a gap
        s(40, 160), s(45, 139), HrPoint(50_000, 0), s(55, 145),
        // paused
        s(70, 120),
        s(90, 166), s(95, 164), s(100, 164),
    )
    private val exampleActive = listOf(Interval(0, 60_000), Interval(90_000, 120_000))

    @Test
    fun workedExample_byHand() {
        val zones = ok(HrZones.zones(set())).zones
        assertEquals(3, zones.count)
        val t = TimeInZoneCalc.compute(examplePoints, exampleActive, zones)
        assertEquals(listOf(10_000L, 20_000L, 10_000L), t.zoneMs)
        assertEquals(40_000L, t.withHrMs)
        assertEquals(50_000L, t.withoutHrMs)
        assertEquals(90_000L, t.activeMs)
        assertEquals(t.activeMs, t.withHrMs + t.withoutHrMs)
    }

    @Test
    fun workedExample_upperInclusive() {
        val zones = ok(HrZones.zones(set(upperInclusive = true))).zones
        val t = TimeInZoneCalc.compute(examplePoints, exampleActive, zones)
        assertEquals(listOf(15_000L, 20_000L, 5_000L), t.zoneMs)
        assertEquals(50_000L, t.withoutHrMs)
    }

    @Test
    fun boundaryValueSide() {
        val lower = ok(HrZones.zones(set())).zones
        assertEquals(0, lower.zoneOf(139))
        assertEquals(1, lower.zoneOf(140))
        assertEquals(2, lower.zoneOf(165))
        val upper = ok(HrZones.zones(set(upperInclusive = true))).zones
        assertEquals(0, upper.zoneOf(140))
        assertEquals(1, upper.zoneOf(165))
        assertEquals(2, upper.zoneOf(166))
    }

    @Test
    fun oneThresholdGivesTwoZonesAndSaysSo() {
        val r = ok(HrZones.zones(set(t1 = null, t2 = 165)))
        assertTrue(r.onlyOneThreshold)
        assertEquals(2, r.zones.count)
    }

    @Test
    fun frielZonesUseTheCorrectSportAndStrictFinalCut() {
        val base = set(ZoneAnchor.FRIEL_LTHR, t1 = null, t2 = 150)
        val run = ok(HrZones.zones(base)).zones
        val bike = ok(HrZones.zones(base.copy(sport = Sport.CYCLING))).zones
        assertEquals(listOf(128, 135, 143, 150, 155, 160), (1..6).map { run.wholeBpmRange(it).first })
        assertEquals(listOf(122, 135, 141, 150, 155, 160), (1..6).map { bike.wholeBpmRange(it).first })
        assertEquals("5b", run.label(run.zoneOf(159)))
        assertEquals("5c", run.label(run.zoneOf(160)))
        assertEquals(ZoneProblem.FRIEL_SPORT, assertIs<ZoneResult.NotAvailable>(HrZones.zones(base.copy(sport = Sport.WALKING))).problem)
        assertIs<ZoneResult.NotAvailable>(HrZones.zones(base.copy(threshold2Bpm = null)))
    }

    @Test
    fun thresholdProblems() {
        assertEquals(ZoneProblem.NO_THRESHOLD, (HrZones.zones(set(t1 = null, t2 = null)) as ZoneResult.NotAvailable).problem)
        assertEquals(ZoneProblem.THRESHOLDS_NOT_ASCENDING, (HrZones.zones(set(t1 = 165, t2 = 140)) as ZoneResult.NotAvailable).problem)
        assertEquals(ZoneProblem.THRESHOLD_IMPLAUSIBLE, (HrZones.zones(set(t1 = 40)) as ZoneResult.NotAvailable).problem)
    }

    @Test
    fun fiveZonesRequireANamedScheme() {
        val custom = set(ZoneAnchor.PERCENT_MAX, max = 190, maxSource = MaxSource.ENTERED)
            .copy(percents = listOf(60.0, 70.0, 80.0, 90.0))
        assertEquals(ZoneProblem.TOO_MANY_PERCENTS, (HrZones.zones(custom) as ZoneResult.NotAvailable).problem)
        assertEquals(5, ok(HrZones.zones(custom.copy(scheme = FiveZoneScheme.EDWARDS_HRMAX))).zones.count)
        // Own percentages give at most three zones, like two thresholds; three, four or five values are refused.
        for (n in 3..5) {
            val many = custom.copy(percents = (1..n).map { 50.0 + 8 * it })
            assertEquals(ZoneProblem.TOO_MANY_PERCENTS, (HrZones.zones(many) as ZoneResult.NotAvailable).problem, "$n values")
        }
        assertEquals(3, ok(HrZones.zones(custom.copy(percents = listOf(70.0, 85.0)))).zones.count)
        assertEquals(2, ok(HrZones.zones(custom.copy(percents = listOf(75.0)))).zones.count)
        assertEquals(ZoneProblem.NO_PERCENTS, (HrZones.zones(custom.copy(percents = emptyList())) as ZoneResult.NotAvailable).problem)
    }

    @Test
    fun wholeBpmRangesFollowInclusivity() {
        // A boundary of 143.99 bpm: 144 is above it in both readings, 143 below.
        val lower = Zones(listOf(143.99, 165.0), upperInclusive = false)
        assertEquals(null to 143, lower.wholeBpmRange(0))
        assertEquals(144 to 164, lower.wholeBpmRange(1))
        assertEquals(165 to null, lower.wholeBpmRange(2))
        val upper = Zones(listOf(143.99, 165.0), upperInclusive = true)
        assertEquals(null to 143, upper.wholeBpmRange(0))
        assertEquals(144 to 165, upper.wholeBpmRange(1))
        assertEquals(166 to null, upper.wholeBpmRange(2))
        // Every whole bpm lands in the zone whose whole range shows it.
        for (z in listOf(lower, upper)) for (bpm in 100..200) {
            val (lo, hi) = z.wholeBpmRange(z.zoneOf(bpm))
            assertTrue((lo == null || bpm >= lo) && (hi == null || bpm <= hi), "bpm $bpm upper=${z.upperInclusive}")
        }
    }

    @Test
    fun tanaka() {
        assertEquals(180, HrZones.tanakaMax(40))
        assertEquals(194, HrZones.tanakaMax(20))
        assertNull(HrZones.tanakaMax(17))
        assertNull(HrZones.tanakaMax(82))
    }

    @Test
    fun heartRateReserveAcsm() {
        val r = ok(HrZones.zones(set(ZoneAnchor.HEART_RATE_RESERVE, rest = 50, max = 190, maxSource = MaxSource.ENTERED, scheme = FiveZoneScheme.ACSM_HRR)))
        assertEquals(listOf(92.0, 106.0, 134.0, 176.0), r.zones.boundsBpm)
        assertEquals(5, r.zones.count)
    }

    @Test
    fun heartRateReserveNeedsPlausibleMeasuredValues() {
        fun problem(rest: Int?, max: Int?, src: MaxSource = MaxSource.ENTERED) =
            (HrZones.zones(set(ZoneAnchor.HEART_RATE_RESERVE, rest = rest, max = max, maxSource = src, scheme = FiveZoneScheme.ACSM_HRR)) as ZoneResult.NotAvailable).problem
        assertEquals(ZoneProblem.REST_IMPLAUSIBLE, problem(null, 190))
        assertEquals(ZoneProblem.REST_IMPLAUSIBLE, problem(25, 190))
        assertEquals(ZoneProblem.MAX_IMPLAUSIBLE, problem(50, 250))
        assertEquals(ZoneProblem.RESERVE_TOO_SMALL, problem(95, 130))
        assertEquals(ZoneProblem.MAX_ESTIMATED_FOR_RESERVE, problem(50, 180, MaxSource.TANAKA))
    }

    @Test
    fun percentOfEstimatedMaxIsMarkedEstimated() {
        val r = ok(HrZones.zones(set(ZoneAnchor.PERCENT_MAX, max = 180, maxSource = MaxSource.TANAKA, age = 40, scheme = FiveZoneScheme.ACSM_HRMAX)))
        assertTrue(r.estimated)
        assertEquals(listOf(102.6, 115.2, 138.6, 172.8), r.zones.boundsBpm.map { Math.round(it * 10) / 10.0 })
    }

    @Test
    fun schemeMustMatchAnchor() {
        val r = HrZones.zones(set(ZoneAnchor.PERCENT_MAX, max = 180, maxSource = MaxSource.ENTERED, scheme = FiveZoneScheme.ACSM_HRR))
        assertEquals(ZoneProblem.SCHEME_ANCHOR_MISMATCH, (r as ZoneResult.NotAvailable).problem)
    }

    @Test
    fun validOnPicksNewestNotAfterDate() {
        val a = set(validFrom = "2027-01-01", id = "a")
        val b = set(validFrom = "2027-02-01", id = "b")
        val sets = listOf(a, b)
        assertNull(HrZones.validOn(sets, Sport.RUNNING, LocalDate.parse("2026-12-31")))
        assertEquals("a", HrZones.validOn(sets, Sport.RUNNING, LocalDate.parse("2027-01-31"))?.id)
        assertEquals("b", HrZones.validOn(sets, Sport.RUNNING, LocalDate.parse("2027-02-01"))?.id)
        assertNull(HrZones.validOn(sets, Sport.CYCLING, LocalDate.parse("2027-02-01")))
    }
}

class RestingHrOfferTest {
    @Test
    fun medianOfLastSevenDays() {
        val d = LocalDate.parse("2027-01-10")
        val values = listOf(
            LocalDate.parse("2027-01-03") to 70.0, // 8 days back: outside
            LocalDate.parse("2027-01-04") to 52.4,
            LocalDate.parse("2027-01-06") to 49.0,
            LocalDate.parse("2027-01-08") to 50.6,
            LocalDate.parse("2027-01-10") to 55.0,
            LocalDate.parse("2027-01-11") to 40.0, // future: outside
        )
        val o = RestingHrOffers.offer(values, d)!!
        assertEquals(4, o.measurements)
        assertEquals(52, o.bpm) // (50.6 + 52.4) / 2 = 51.5 → 52
        assertNull(RestingHrOffers.offer(emptyList(), d))
    }
}
