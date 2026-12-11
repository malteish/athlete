package malteish.athlete.training

import malteish.athlete.recording.Fix
import malteish.athlete.recording.EventType
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval
import malteish.athlete.recording.TimedEvent
import malteish.athlete.recording.activeIntervals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.Test

class EfficiencyTest {
    private val earthRadius = 6_371_008.8
    private val min = 60_000L

    /** Fixes every 5 s heading north; [speed] gives m/s for a time in ms. */
    private fun track(endMs: Long, speed: (Long) -> Double): List<Fix> {
        var lat = 47.0
        val out = mutableListOf<Fix>()
        var t = 0L
        while (t <= endMs) {
            out += Fix(t, lat, 11.0, horizontalAccuracyM = 5f)
            lat += Math.toDegrees(speed(t) * 5 / earthRadius)
            t += 5_000
        }
        return out
    }

    /** Heart rate every 5 s: 140 bpm until 25 min, 150 bpm after; values at 30:05–30:15 missing (a 20 s gap). */
    private fun hr(endMs: Long): List<HrPoint> = (0..endMs step 5_000).filter { it !in 30 * min + 5_000..30 * min + 15_000 }
        .map { HrPoint(it, if (it < 25 * min) 140 else 150) }

    /** The worked example of docs/methods/speed-per-hr-and-drift.md. */
    @Test
    fun workedExample_byHand() {
        val r = assertIs<EfficiencyResult.Ok>(Efficiency.analyse(hr(40 * min), listOf(Interval(0, 40 * min)), listOf(track(40 * min) { 3.0 })))
        assertEquals(10 * min, r.startMs)
        assertEquals(40 * min, r.endMs)
        assertEquals(2700.0, r.first.distanceM, 1e-6)
        assertEquals(180.0, r.first.speedMPerMin, 1e-6)
        assertEquals(140.0, r.first.meanHr, 1e-9)
        assertEquals(1.0, r.first.hrCoverage, 1e-9)
        assertEquals(150.0, r.second.meanHr, 1e-9)
        assertEquals(880.0 / 900, r.second.hrCoverage, 1e-9)
        assertEquals(180.0 / 140, r.first.quotient, 1e-9)
        assertEquals(1.2, r.second.quotient, 1e-9)
        val sectionMean = (900 * 140.0 + 880 * 150.0) / 1780
        assertEquals(180.0 / sectionMean, r.quotient, 1e-9)
        assertEquals(-6.6667, r.driftPercent, 1e-4)
        assertEquals(0.0, r.speedCv, 1e-9)
    }

    @Test
    fun unsteadySpeedIsRefused() {
        val r = Efficiency.analyse(hr(40 * min), listOf(Interval(0, 40 * min)), listOf(track(40 * min) { if ((it / min) % 2 == 0L) 2.0 else 4.0 }))
        assertEquals(EfficiencyProblem.NOT_STEADY, (r as EfficiencyResult.NotAvailable).problem)
    }

    @Test
    fun partialFinalBlockIsExcludedFromTheQuotientAndDrift() {
        val end = 40 * min + 30_000
        val fixes = track(end) { if (it < 40 * min) 3.0 else 0.0 }
        val r = assertIs<EfficiencyResult.Ok>(Efficiency.analyse(hr(end), listOf(Interval(0, end)), listOf(fixes)))
        assertEquals(40 * min, r.endMs)
        assertEquals(-6.6667, r.driftPercent, 1e-4)
    }

    @Test
    fun tooShortAndNoTrack() {
        assertEquals(EfficiencyProblem.TOO_SHORT, (Efficiency.analyse(hr(29 * min), listOf(Interval(0, 29 * min)), listOf(track(29 * min) { 3.0 })) as EfficiencyResult.NotAvailable).problem)
        assertEquals(EfficiencyProblem.NO_TRACK, (Efficiency.analyse(hr(40 * min), listOf(Interval(0, 40 * min)), emptyList()) as EfficiencyResult.NotAvailable).problem)
    }

    @Test
    fun gpsGapIsRefused() {
        val fixes = track(40 * min) { 3.0 }.filter { it.utcMs !in 20 * min..20 * min + 20_000 }
        assertEquals(EfficiencyProblem.GPS_GAP, (Efficiency.analyse(hr(40 * min), listOf(Interval(0, 40 * min)), listOf(fixes)) as EfficiencyResult.NotAvailable).problem)
    }

    @Test
    fun trackSegmentBreakIsRefusedEvenWhenFixesAreCloseInTime() {
        val fixes = track(40 * min) { 3.0 }
        val (before, after) = fixes.partition { it.utcMs < 25 * min }
        val r = Efficiency.analyse(hr(40 * min), listOf(Interval(0, 40 * min)), listOf(before, after))
        assertEquals(EfficiencyProblem.GPS_GAP, assertIs<EfficiencyResult.NotAvailable>(r).problem)
    }

    @Test
    fun hrGapTooLargeIsRefused() {
        val points = hr(40 * min).filter { it.utcMs !in 30 * min..32 * min }
        assertEquals(EfficiencyProblem.TOO_LITTLE_HR, (Efficiency.analyse(points, listOf(Interval(0, 40 * min)), listOf(track(40 * min) { 3.0 })) as EfficiencyResult.NotAvailable).problem)
    }
}

class RecoveryTest {
    private fun s(sec: Int, bpm: Int) = HrPoint(sec * 1000L, bpm)

    /** The worked example of docs/methods/recovery-hr.md. */
    @Test
    fun workedExample_byHand() {
        val points = listOf(s(90, 149), s(96, 150), s(98, 152), s(100, 154), s(130, 130), s(154, 121), s(155, 120), s(157, 118), s(160, 116), s(161, 110))
        val r = assertIs<RecoveryResult.Ok>(RecoveryHr.compute(points, 100_000, emptyList(), 161_000))
        assertEquals(152.0, r.atEndBpm)
        assertEquals(118.0, r.after60Bpm)
        assertEquals(34.0, r.dropBpm)
        assertEquals(3, r.endCount)
        assertEquals(3, r.afterCount)
    }

    @Test
    fun withoutPairNoResult() {
        val points = listOf(s(96, 150), s(98, 152), s(100, 154), s(130, 130))
        assertEquals(RecoveryProblem.NO_VALUES_AFTER_60_S, assertIs<RecoveryResult.NotAvailable>(RecoveryHr.compute(points, 100_000, emptyList(), 160_000)).problem)
        assertEquals(RecoveryProblem.NO_VALUES_AT_END, assertIs<RecoveryResult.NotAvailable>(RecoveryHr.compute(listOf(s(100, 150)), 100_000, emptyList(), 160_000)).problem)
    }

    @Test
    fun endingBeforeTheDeadlineInvalidatesEvenAnOtherwiseUsablePair() {
        val points = listOf(s(98, 152), s(100, 154), s(155, 120), s(157, 118))
        for (type in listOf(EventType.RESUME, EventType.STOP, EventType.INTERRUPTED)) {
            val early = RecoveryHr.compute(points, 100_000, listOf(TimedEvent(type, 158_000)), 161_000)
            assertEquals(RecoveryProblem.ENDED_EARLY, assertIs<RecoveryResult.NotAvailable>(early).problem)
            assertIs<RecoveryResult.Ok>(RecoveryHr.compute(points, 100_000, listOf(TimedEvent(type, 160_000)), 160_000))
        }
        val truncated = RecoveryHr.compute(points, 100_000, emptyList(), 158_000)
        assertEquals(RecoveryProblem.ENDED_EARLY, assertIs<RecoveryResult.NotAvailable>(truncated).problem)
    }

    @Test
    fun openSessionWithinTheSixtySecondsIsStillRunningNotEndedEarly() {
        val points = listOf(s(98, 152), s(100, 154), s(130, 130))
        val running = RecoveryHr.compute(points, 100_000, emptyList(), 130_000, sessionOpen = true)
        assertEquals(RecoveryProblem.STILL_RUNNING, assertIs<RecoveryResult.NotAvailable>(running).problem)
        // Resumed within the 60 s: ended early even while the session is still open.
        val resumed = RecoveryHr.compute(points, 100_000, listOf(TimedEvent(EventType.RESUME, 120_000)), 130_000, sessionOpen = true)
        assertEquals(RecoveryProblem.ENDED_EARLY, assertIs<RecoveryResult.NotAvailable>(resumed).problem)
        // Once the 60 s have passed the open session gives a result like a finished one.
        val done = RecoveryHr.compute(points + listOf(s(156, 120), s(158, 118)), 100_000, emptyList(), 161_000, sessionOpen = true)
        assertEquals(34.0, assertIs<RecoveryResult.Ok>(done).dropBpm)
    }

    @Test
    fun markRoundTrip() {
        val m = RecoveryMark(5, RecoveryPosture.STANDING, RecoveryMode.PASSIVE)
        assertEquals(m, RecoveryMark.decode(5, m.encode()))
        assertEquals(null, RecoveryMark.decode(5, "posture=UPSIDE_DOWN;mode=PASSIVE"))
    }

    @Test
    fun recoveryMarkClosesActiveTimeEvenIfThePauseWasLostOnProcessDeath() {
        val events = listOf(
            TimedEvent(EventType.START, 0),
            TimedEvent(EventType.RECOVERY_START, 100_000),
            TimedEvent(EventType.INTERRUPTED, 157_000),
        )
        assertEquals(listOf(Interval(0, 100_000)), activeIntervals(events))
    }
}
