package malteish.athlete.recording

import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class TrackTest {
    /** Metres per degree of latitude on the sphere used by [haversineM]. */
    private val mPerDeg = Math.PI / 180 * 6_371_008.8

    /** A fix [northM] metres north of a fixed start point at second [t]. */
    private fun fix(t: Int, northM: Double, accuracy: Float = 5f, speed: Float? = null) =
        Fix(utcMs = t * 1000L, latitude = 48.0 + northM / mPerDeg, longitude = 11.0, horizontalAccuracyM = accuracy, speedMps = speed)

    private fun assertNear(expected: Double, actual: Double, tolerance: Double) =
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected ± $tolerance, was $actual")

    @Test
    fun haversineMatchesHandCalculation() {
        // 1/1000 degree of latitude on the mean-radius sphere: 111.195 m.
        assertNear(111.195, haversineM(48.0, 11.0, 48.001, 11.0), 0.001)
        // Along a parallel at 60° the distance halves (cos 60° = 0.5).
        assertNear(55.597, haversineM(60.0, 11.0, 60.0, 11.001), 0.01)
    }

    @Test
    fun steadyRunCountsFullDistance() {
        val b = TrackBuilder(Sport.RUNNING)
        for (t in 0..600) b.add(fix(t, t * 3.0), active = true) // 3 m/s for 10 minutes
        assertNear(1800.0, b.distanceM, 6.0)
        assertEquals(1, b.summary().segments.size)
    }

    @Test
    fun jitterWhileStandingAddsNoDistance() {
        val b = TrackBuilder(Sport.RUNNING)
        for (t in 0..300) b.add(fix(t, if (t % 2 == 0) 0.0 else 3.5), active = true)
        assertEquals(0.0, b.distanceM)
    }

    @Test
    fun inaccurateFixesAreRejected() {
        val b = TrackBuilder(Sport.RUNNING)
        b.add(fix(0, 0.0), true)
        b.add(fix(1, 300.0, accuracy = 80f), true)
        b.add(fix(2, 6.0), true)
        assertEquals(1, b.summary().rejectedAccuracy)
        assertNear(6.0, b.distanceM, 0.01)
    }

    @Test
    fun implausibleJumpIsRejected() {
        val b = TrackBuilder(Sport.RUNNING)
        b.add(fix(0, 0.0), true)
        b.add(fix(1, 3.0), true)
        b.add(fix(2, 500.0), true) // 497 m in 1 s
        b.add(fix(3, 9.0), true)
        assertEquals(1, b.summary().rejectedSpeed)
        assertNear(9.0, b.distanceM, 0.01)
    }

    @Test
    fun badFirstFixDoesNotBlockTheTrackForever() {
        val b = TrackBuilder(Sport.RUNNING)
        b.add(fix(0, 2000.0), true) // wrong first fix
        for (t in 1..20) b.add(fix(t, t * 3.0), true)
        val s = b.summary()
        assertEquals(5, s.rejectedSpeed)
        // Track restarted at second 6 and counted from there: 14 steps of 3 m.
        assertNear(42.0, b.distanceM, 3.1)
        assertEquals(2, s.segments.size)
    }

    @Test
    fun gapStartsNewSegmentWithoutBridgingDistance() {
        val b = TrackBuilder(Sport.RUNNING)
        for (t in 0..10) b.add(fix(t, t * 3.0), true)
        // Tunnel: 30 s without fix, then 200 m further.
        for (t in 41..50) b.add(fix(t, 230.0 + (t - 41) * 3.0), true)
        assertEquals(2, b.summary().segments.size)
        assertNear(30.0 + 27.0, b.distanceM, 6.0)
    }

    @Test
    fun pauseIsNotBridged() {
        val b = TrackBuilder(Sport.WALKING)
        for (t in 0..10) b.add(fix(t, t * 1.5), true)
        for (t in 11..20) b.add(fix(t, 15.0 + (t - 10) * 1.5), active = false)
        for (t in 21..30) b.add(fix(t, 30.0 + (t - 21) * 1.5), true)
        val s = b.summary()
        assertEquals(2, s.segments.size)
        assertEquals(10, s.ignoredWhilePaused)
        assertTrue(b.distanceM < 30.0, "paused part not counted: ${b.distanceM}")
    }

    @Test
    fun rebuildFromStoredEqualsLiveResult() {
        val fixes = (0..100).map { fix(it, it * 2.5) }
        val active = listOf(Interval(0, 40_500), Interval(60_000, 101_000))
        val live = TrackBuilder(Sport.RUNNING)
        for (f in fixes) {
            if (f.utcMs == 60_000L) live.breakSegment()
            live.add(f, active.covers(f.utcMs))
        }
        val stored = TrackBuilder.fromStored(Sport.RUNNING, fixes.shuffled(java.util.Random(3)), active)
        assertEquals(live.distanceM, stored.distanceM)
        assertEquals(live.summary().segments, stored.summary().segments)
    }

    @Test
    fun currentSpeedPrefersDopplerAndGoesStale() {
        val b = TrackBuilder(Sport.RUNNING)
        for (t in 0..20) b.add(fix(t, t * 3.0, speed = 3.2f), true)
        assertNear(3.2, b.currentSpeedMps(20_000)!!, 1e-6)
        assertNull(b.currentSpeedMps(30_000), "no fix for 10 s: no current speed")
        val noDoppler = TrackBuilder(Sport.RUNNING)
        for (t in 0..20) noDoppler.add(fix(t, t * 3.0), true)
        assertNear(3.0, noDoppler.currentSpeedMps(20_000)!!, 0.01)
    }

    @Test
    fun paceConversion() {
        assertNear(300.0, paceSecondsPerKm(1000.0 / 300.0)!!, 1e-9) // 5:00 min/km
        assertNull(paceSecondsPerKm(0.1))
        assertNull(paceSecondsPerKm(null))
    }
}
