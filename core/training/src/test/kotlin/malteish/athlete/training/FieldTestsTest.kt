package malteish.athlete.training

import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class FieldTestsTest {
    private val min = 60_000L

    /** Worked example "observed peak": a single spike of 200 bpm does not become the peak. */
    @Test
    fun workedExample_peak() {
        val bpm = listOf(180, 181, 182, 183, 200, 183, 182, 181, 180, 179)
        val points = bpm.mapIndexed { i, b -> HrPoint(i * 1000L, b) }
        val p = FieldTests.peak(points, listOf(Interval(0, 20_000)))!!
        assertEquals(185, p.bpm) // (180 + 181 + 182 + 183 + 200) / 5 = 185.2
        assertEquals(4_000L, p.atUtcMs)
        assertNull(FieldTests.peak(points.take(2), listOf(Interval(0, 20_000))))
    }

    @Test
    fun peakNeedsThreeValuesInTheSameActiveInterval() {
        val points = listOf(HrPoint(0, 180), HrPoint(1000, 185), HrPoint(3000, 190))
        assertNull(FieldTests.peak(points, listOf(Interval(0, 1500), Interval(2500, 5000))))
    }

    /** Worked example "30-min time trial" with a 30 s gap. */
    @Test
    fun workedExample_timeTrial() {
        val points = (0..40 * min step 1_000).filter { it !in 25 * min + 1_000 until 25 * min + 30_000 }
            .map { HrPoint(it, if (it < 20 * min) 160 else 170) }
        val (r, problem) = FieldTests.timeTrial30(points, listOf(Interval(0, 40 * min)))
        assertNull(problem)
        r!!
        assertEquals(10 * min, r.windowStartMs)
        assertEquals(30 * min, r.windowEndMs)
        assertEquals(1170.0 / 1200, r.coverage, 1e-9)
        assertEquals(164.8718, r.meanHr, 1e-4)
        assertEquals(165, r.thresholdBpm)
    }

    @Test
    fun timeTrialRefusesPauseAndShortSessions() {
        val points = (0..40 * min step 1_000).map { HrPoint(it, 160) }
        assertEquals(TestProblem.PAUSED, FieldTests.timeTrial30(points, listOf(Interval(0, 20 * min), Interval(21 * min, 40 * min))).second)
        assertEquals(TestProblem.TOO_SHORT, FieldTests.timeTrial30(points, listOf(Interval(0, 29 * min))).second)
    }

    @Test
    fun workedExample_talk() {
        val r = FieldTests.talk(
            listOf(
                TalkStage(120, TalkAnswer.COMFORTABLE), TalkStage(130, TalkAnswer.COMFORTABLE), TalkStage(140, TalkAnswer.COMFORTABLE),
                TalkStage(148, TalkAnswer.UNSURE), TalkStage(155, TalkAnswer.NOT_COMFORTABLE),
            ),
        )!!
        assertEquals(140, r.lastComfortableBpm)
        assertEquals(148, r.firstUnsureBpm)
        assertEquals(3, r.stage)
        assertNull(FieldTests.talk(listOf(TalkStage(120, TalkAnswer.UNSURE))))
        assertNull(FieldTests.talk(listOf(TalkStage(120, TalkAnswer.COMFORTABLE))))
        val direct = FieldTests.talk(listOf(TalkStage(120, TalkAnswer.COMFORTABLE), TalkStage(130, TalkAnswer.NOT_COMFORTABLE)))!!
        assertNull(direct.firstUnsureBpm)
    }

    @Test
    fun workedExample_rockport() {
        val r = FieldTests.rockport(RockportInput(930.0, 130, 40, 80.0, RockportSex.MALE))
        assertEquals(39.146, r.relativeMlKgMin!!, 1e-3)
        assertEquals(3.171, r.absoluteLMin!!, 1e-3)
        val young = FieldTests.rockport(RockportInput(930.0, 130, 25, 80.0, RockportSex.MALE))
        assertEquals(930.0, young.timeS)
        assertNull(young.relativeMlKgMin)
        assertEquals(TestProblem.AGE_OUTSIDE_REFERENCE, young.problem)
    }

    @Test
    fun workedExample_criticalSpeed() {
        val (r, problem) = FieldTests.criticalSpeed(listOf(Trial(1000.0, 200.0), Trial(2000.0, 450.0), Trial(3000.0, 720.0)))
        assertNull(problem)
        r!!
        assertEquals(3.84426, r.csMps, 1e-5)
        assertEquals(244.455, r.dPrimeM, 1e-3)
        assertEquals(listOf(-13.307, 25.628, -12.321), r.residualsM.map { Math.round(it * 1000) / 1000.0 })
        assertEquals(0.99951, r.rSquared, 1e-5)
        assertEquals(0.08536, r.csStandardErrorMps!!, 1e-5)
    }

    @Test
    fun criticalSpeedRules() {
        assertEquals(TestProblem.TOO_FEW_TRIALS, FieldTests.criticalSpeed(listOf(Trial(1000.0, 200.0), Trial(2000.0, 450.0))).second)
        assertEquals(TestProblem.DURATIONS_TOO_CLOSE, FieldTests.criticalSpeed(listOf(Trial(1000.0, 200.0), Trial(1100.0, 230.0), Trial(3000.0, 720.0))).second)
        assertEquals(TestProblem.TRIAL_OUT_OF_RANGE, FieldTests.criticalSpeed(listOf(Trial(400.0, 60.0), Trial(2000.0, 450.0), Trial(3000.0, 720.0))).second)
    }
}
