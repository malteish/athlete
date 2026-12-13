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

    private val v1 = TrackFilterParams(version = 1)
    private val v2 = TrackFilterParams(version = 2)

    /** Steady 3 m/s for 10 s, a tunnel of 31 s without fix, then 200 m further on and another 9 s at 3 m/s. */
    private fun tunnel(b: TrackBuilder) {
        for (t in 0..10) b.add(fix(t, t * 3.0), true)
        for (t in 41..50) b.add(fix(t, 230.0 + (t - 41) * 3.0), true)
    }

    @Test
    fun gapStartsNewSegmentWithoutBridgingDistanceInVersion1() {
        val b = TrackBuilder(Sport.RUNNING, v1)
        tunnel(b)
        val s = b.summary()
        assertEquals(2, s.segments.size)
        assertEquals(1, s.filterVersion)
        // 30 m before, 24 m counted after (5 m steps of 6 m): the 200 m in the tunnel are lost.
        assertNear(30.0 + 24.0, b.distanceM, 0.01)
        assertEquals(0.0, s.bridgedDistanceM)
        assertEquals(0, s.bridgedGapCount)
    }

    @Test
    fun gapIsBridgedByTheStraightLineInVersion2() {
        val b = TrackBuilder(Sport.RUNNING, v2)
        tunnel(b)
        val s = b.summary()
        assertEquals(2, s.segments.size, "geometry stays two segments")
        assertEquals(2, s.filterVersion)
        assertNear(200.0, s.bridgedDistanceM, 0.01)
        assertEquals(1, s.bridgedGapCount)
        assertNear(30.0 + 200.0 + 24.0, b.distanceM, 0.01)
        assertEquals(2, TrackFilterParams().version, "version 2 is the default")
    }

    @Test
    fun gapOfExactly15SecondsIsNoGapAndJustAboveIs() {
        val atLimit = Fix(15_000, 48.0 + 40.0 / mPerDeg, 11.0, 5f)
        val above = atLimit.copy(utcMs = 15_001)
        for (params in listOf(v1, v2)) {
            val b = TrackBuilder(Sport.RUNNING, params)
            b.add(fix(0, 0.0), true)
            b.add(atLimit, true)
            assertEquals(1, b.summary().segments.size, "v${params.version}: 15 s is not a gap")
            assertNear(40.0, b.distanceM, 0.01)
            assertEquals(0, b.summary().bridgedGapCount)
        }
        val b1 = TrackBuilder(Sport.RUNNING, v1)
        val b2 = TrackBuilder(Sport.RUNNING, v2)
        for (b in listOf(b1, b2)) {
            b.add(fix(0, 0.0), true)
            b.add(above, true)
            assertEquals(2, b.summary().segments.size)
        }
        assertEquals(0.0, b1.distanceM)
        assertNear(40.0, b2.distanceM, 0.01)
        assertEquals(1, b2.summary().bridgedGapCount)
    }

    @Test
    fun bridgeShorterThanMinStepAddsNothing() {
        val b = TrackBuilder(Sport.RUNNING, v2)
        b.add(fix(0, 0.0), true)
        b.add(fix(30, 4.0), true)
        val s = b.summary()
        assertEquals(0.0, b.distanceM)
        assertEquals(0, s.bridgedGapCount)
        assertEquals(2, s.segments.size)
    }

    @Test
    fun implausiblyFastBridgeIsRejected() {
        val b = TrackBuilder(Sport.RUNNING, v2)
        b.add(fix(0, 0.0), true)
        b.add(fix(20, 500.0), true) // 25 m/s over the gap: above 12 m/s
        assertEquals(1, b.summary().rejectedSpeed)
        assertEquals(0.0, b.distanceM)
        assertEquals(1, b.summary().segments.size)
        b.add(fix(25, 60.0), true) // 2.4 m/s: plausible
        val s = b.summary()
        assertNear(60.0, s.bridgedDistanceM, 0.01)
        assertNear(60.0, b.distanceM, 0.01)
        assertEquals(2, s.segments.size)
    }

    @Test
    fun fifthRejectInARowRestartsWithoutBridging() {
        val b = TrackBuilder(Sport.RUNNING, v2)
        b.add(fix(0, 0.0), true)
        for (t in 20..24) b.add(fix(t, 1000.0 + (t - 20) * 3.0), true) // 50 m/s and more from the last fix
        assertEquals(5, b.summary().rejectedSpeed)
        assertEquals(0.0, b.distanceM)
        for (t in 25..30) b.add(fix(t, 1000.0 + (t - 20) * 3.0), true)
        val s = b.summary()
        assertEquals(2, s.segments.size)
        assertEquals(0, s.bridgedGapCount)
        // Restarted at second 24 (1012 m); 18 m to 1030 m.
        assertNear(18.0, b.distanceM, 0.01)
    }

    @Test
    fun pauseInsideWhatWouldBeAGapIsNotBridged() {
        // A paused fix inside the gap.
        val paused = TrackBuilder(Sport.RUNNING, v2)
        for (t in 0..10) paused.add(fix(t, t * 3.0), true)
        paused.add(fix(25, 100.0), active = false)
        paused.add(fix(41, 230.0), true)
        // No fix at all during the pause, only the break.
        val broken = TrackBuilder(Sport.RUNNING, v2)
        for (t in 0..10) broken.add(fix(t, t * 3.0), true)
        broken.breakSegment()
        broken.add(fix(41, 230.0), true)
        for (b in listOf(paused, broken)) {
            assertNear(30.0, b.distanceM, 0.01)
            assertEquals(0, b.summary().bridgedGapCount)
            assertEquals(2, b.summary().segments.size)
        }
    }

    @Test
    fun interruptionIsNotBridgedButAGapInsideAnIntervalIs() {
        val fixes = (0..10).map { fix(it, it * 3.0) } + (41..50).map { fix(it, 230.0 + (it - 41) * 3.0) }
        // Process died at 11 s and the session was continued at 40 s: two active intervals.
        val interrupted = TrackBuilder.fromStored(Sport.RUNNING, fixes, listOf(Interval(0, 11_000), Interval(40_000, 51_000)), v2)
        assertNear(30.0 + 24.0, interrupted.distanceM, 0.01)
        assertEquals(0, interrupted.summary().bridgedGapCount)
        // The same fixes recorded in one interval: a reception gap, bridged.
        val oneInterval = TrackBuilder.fromStored(Sport.RUNNING, fixes, listOf(Interval(0, 51_000)), v2)
        assertNear(30.0 + 200.0 + 24.0, oneInterval.distanceM, 0.01)
        assertEquals(1, oneInterval.summary().bridgedGapCount)
    }

    @Test
    fun arrivalFixAloneGivesNoCurrentSpeed() {
        val b = TrackBuilder(Sport.RUNNING, v2)
        for (t in 0..10) b.add(fix(t, t * 3.0, speed = 3f), true)
        b.add(fix(41, 230.0, speed = 3f), true)
        assertNull(b.currentSpeedMps(41_000), "one fix after the gap: no current pace")
        b.add(fix(42, 233.0, speed = 3f), true)
        assertNear(3.0, b.currentSpeedMps(42_000)!!, 1e-6)
    }

    @Test
    fun liveAndReplayAgreeWithGapsAndPauses() {
        // Reception gap at 20–45 s, pause at 70–90 s with a fix inside it, active again until 120 s.
        val fixes = (0..20).map { fix(it, it * 3.0) } + (46..70).map { fix(it, 100.0 + it * 3.0) } +
            fix(80, 520.0) + (91..120).map { fix(it, 600.0 + it * 3.0) }
        val active = listOf(Interval(0, 70_500), Interval(90_000, 121_000))
        val live = TrackBuilder(Sport.RUNNING, v2)
        for (f in fixes) {
            if (f.utcMs == 91_000L) live.breakSegment() // the resume
            live.add(f, active.covers(f.utcMs))
        }
        val stored = TrackBuilder.fromStored(Sport.RUNNING, fixes.shuffled(java.util.Random(7)), active, v2)
        assertEquals(live.summary(), stored.summary())
        assertEquals(1, stored.summary().bridgedGapCount)
        assertEquals(3, stored.summary().segments.size)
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
    fun gapIsBridgedFromTheLastAcceptedFixAcrossAccuracyRejects() {
        val b = TrackBuilder(Sport.RUNNING, v2)
        for (t in 0..10) b.add(fix(t, t * 3.0), true)
        // Inside the tunnel only poor fixes arrive; they are rejected and do not end the gap.
        for (t in 12..40) b.add(fix(t, 100.0, accuracy = 80f), true)
        b.add(fix(41, 230.0), true)
        val s = b.summary()
        assertEquals(29, s.rejectedAccuracy)
        assertNear(200.0, s.bridgedDistanceM, 0.01)
        assertNear(230.0, b.distanceM, 0.01)
    }

    /** One stored row in delivery order: an event or a fix, numbered like the recorder's session-wide sequence. */
    private sealed interface Row
    private data class Ev(val type: EventType, val t: Int) : Row
    private data class Fx(val t: Int, val northM: Double) : Row

    /**
     * Feeds [rows] as the live recorder does (each fix against the spans known at its delivery, the open span
     * unbounded) and rebuilds the same rows as after the session (final spans). Returns both summaries.
     */
    private fun liveAndReplay(rows: List<Row>): Pair<TrackSummary, TrackSummary> {
        val events = mutableListOf<TimedEvent>()
        val fixes = mutableListOf<Fix>()
        val live = TrackBuilder(Sport.RUNNING, v2)
        rows.forEachIndexed { i, row ->
            val seq = i + 1L
            when (row) {
                is Ev -> events += TimedEvent(row.type, row.t * 1000L, seq)
                is Fx -> {
                    val f = fix(row.t, row.northM).copy(seq = seq)
                    fixes += f
                    live.add(f, activeSpans(events, openEndMs = Long.MAX_VALUE))
                }
            }
        }
        val replay = TrackBuilder.fromStored(Sport.RUNNING, fixes.shuffled(java.util.Random(5)), activeSpans(events), v2)
        return live.summary() to replay.summary()
    }

    @Test
    fun fixTakenDuringAPauseButDeliveredAfterTheResumeStaysPaused() {
        val rows = listOf(Ev(EventType.START, 0)) + (0..14).map { Fx(it, it * 3.0) } +
            Ev(EventType.PAUSE, 15) + Ev(EventType.RESUME, 35) +
            Fx(20, 60.0) + // taken at 20 s (paused), delivered late
            Fx(37, 160.0) + Ev(EventType.STOP, 40)
        val (live, replay) = liveAndReplay(rows)
        assertEquals(replay, live)
        assertEquals(0, live.bridgedGapCount, "the late fix must not let the pause be bridged")
        assertNear(42.0, live.distanceM, 0.01)
    }

    @Test
    fun lateFixFromAPauseDoesNotSuppressABridgeAfterTheResume() {
        val rows = listOf(Ev(EventType.START, 0)) + (0..10).map { Fx(it, it * 3.0) } +
            Ev(EventType.PAUSE, 15) + Ev(EventType.RESUME, 30) +
            Fx(31, 100.0) +
            Fx(20, 60.0) + // taken during the pause, delivered after the fix at 31 s
            Fx(60, 160.0) + // 29 s after 31 s, all of it active: a reception gap
            Ev(EventType.STOP, 61)
        val (live, replay) = liveAndReplay(rows)
        assertEquals(replay, live)
        assertEquals(1, live.ignoredWhilePaused)
        assertEquals(1, live.bridgedGapCount)
        assertNear(60.0, live.bridgedDistanceM, 0.01)
        assertNear(30.0 + 60.0, live.distanceM, 0.01)
    }

    @Test
    fun fixInTheSameMillisecondAsThePauseCountsLiveAndReplayed() {
        // The fix at 25 s is delivered just before the pause stamped with the same millisecond; it ends a 20 s gap.
        val rows = listOf(Ev(EventType.START, 0)) + (0..5).map { Fx(it, it * 3.0) } +
            Fx(25, 75.0) + Ev(EventType.PAUSE, 25) + Ev(EventType.STOP, 40)
        val (live, replay) = liveAndReplay(rows)
        assertEquals(replay, live)
        assertEquals(1, replay.bridgedGapCount)
        assertNear(60.0, replay.bridgedDistanceM, 0.01)
        // A fix delivered after a resume in the same millisecond as the pause belongs to the new span only.
        val span = activeSpans(listOf(TimedEvent(EventType.START, 0, 1), TimedEvent(EventType.PAUSE, 5000, 3), TimedEvent(EventType.RESUME, 5000, 4)), Long.MAX_VALUE)
        assertEquals(listOf(false, true), span.map { it.contains(5000, 5) })
        assertEquals(listOf(true, false), span.map { it.contains(5000, 2) })
    }

    @Test
    fun outOfOrderDeliveryGivesTheSameResultLiveAndReplayed() {
        val rows = listOf(Ev(EventType.START, 0), Fx(0, 0.0), Fx(20, 50.0), Fx(10, 25.0), Ev(EventType.STOP, 30))
        val (live, replay) = liveAndReplay(rows)
        assertEquals(replay, live)
        // The fix at 10 s comes after the one at 20 s and is dropped as out of order in both.
        assertEquals(1, live.bridgedGapCount)
        assertNear(50.0, live.distanceM, 0.01)
    }

    @Test
    fun continuationAfterAClockRollbackIsNotBridged() {
        // The process died; its last saved time was 100 s. After a clock rollback the continuation starts at 50 s.
        val rows = listOf(Ev(EventType.START, 0)) + (0..10).map { Fx(it, it * 3.0) } +
            Ev(EventType.INTERRUPTED, 100) + Ev(EventType.CONTINUE, 50) +
            (51..60).map { Fx(it, 230.0 + (it - 51) * 3.0) } + Ev(EventType.STOP, 61)
        val (live, replay) = liveAndReplay(rows)
        assertEquals(replay, live)
        assertEquals(0, replay.bridgedGapCount)
        assertNear(30.0 + 24.0, replay.distanceM, 0.01)
        // By wall time alone the fix at 51 s would fall into the old interval and the death would be bridged.
        val events = rows.filterIsInstance<Ev>().map { TimedEvent(it.type, it.t * 1000L) }
        val fixes = rows.filterIsInstance<Fx>().map { fix(it.t, it.northM) }
        val byTime = TrackBuilder.fromStored(Sport.RUNNING, fixes, activeIntervals(events), v2).summary()
        assertEquals(1, byTime.bridgedGapCount)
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
