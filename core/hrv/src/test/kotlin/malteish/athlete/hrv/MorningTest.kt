package malteish.athlete.hrv

import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class MorningTest {
    /** 1000 ms and 1125 ms alternating (raw 1024 and 1152): every receipt time is a whole millisecond. */
    private fun alt(n: Int) = (0 until n).map { if (it % 2 == 0) 1000.0 else 1125.0 }

    /**
     * The worked example of docs/methods/morning-measurement.md. Start at 0, 60 s settling, window [60 s, 180 s).
     * Settling: 59 beats of 1000 ms and an impossible 250 ms value and 750 ms. Window: 112 beats alternating 1000 / 1125 ms,
     * of which beats 50 and 51 arrive as one interval of 2125 ms (missed beat).
     */
    private fun workedExample(): Stream {
        val s = Stream(nowMs = 0)
        s.beats(List(58) { 1000.0 }).beats(250.0).beats(750.0)
        check(s.nowMs == 59_000L)
        val w = alt(112)
        s.beats(w.subList(0, 50)).beats(w[50] + w[51]).beats(w.subList(52, 112))
        check(s.nowMs == 178_000L)
        return s
    }

    @Test
    fun workedExample_byHand() {
        val r = analyseMorning(workedExample().notifications, 60_000, 180_000, completed = true)
        val c = r.correction

        assertEquals(MorningValidity.VALID, r.validity)
        assertTrue(r.restingHrValid)
        assertEquals(60, c.count(RawStatus.INACTIVE), "settling is recorded but not analysed, the impossible value too")
        assertEquals(0, c.count(RawStatus.REMOVED_IMPOSSIBLE))
        assertEquals(111, c.analysedRawCount)
        assertEquals(1, c.count(RawStatus.MISSED_SPLIT))
        assertEquals(100.0 / 111, c.artifactPercent!!, 1e-9)
        assertEquals(1, c.segments.size)
        assertEquals(112, c.segments[0].beats.size)
        assertEquals(119_000.0, c.validMs, 1e-9)
        assertEquals(119_000.0, c.longestSegmentMs, 1e-9)

        // 108 differences of 125 ms, then 1125 → 1062.5 → 1062.5 → 1000 around the split: 62.5, 0, 62.5.
        val sumSq = 108 * 125.0 * 125.0 + 2 * 62.5 * 62.5
        val rmssd = sqrt(sumSq / 111)
        assertEquals(rmssd, r.rmssdMs!!, 1e-9)
        assertEquals(123.584, r.rmssdMs!!, 1e-3)
        assertEquals(ln(rmssd), r.lnRmssd!!, 1e-9)
        assertEquals(4.8170, r.lnRmssd!!, 1e-4)
        // 112 beats in 119 s: mean NN 1062.5 ms.
        assertEquals(1062.5, r.hrv.meanNnMs!!, 1e-9)
        assertEquals(60_000.0 / 1062.5, r.restingHrBpm!!, 1e-9)
        assertEquals(56.47, r.restingHrBpm!!, 1e-2)
    }

    @Test
    fun interruptedIsNeverValid() {
        val r = analyseMorning(workedExample().notifications, 60_000, 180_000, completed = false)
        assertEquals(MorningValidity.INTERRUPTED, r.validity)
        assertFalse(r.restingHrValid)
    }

    @Test
    fun nothingInTheWindow() {
        val s = Stream(nowMs = 0).beats(List(50) { 1000.0 })
        val r = analyseMorning(s.notifications, 60_000, 180_000, completed = true)
        assertEquals(MorningValidity.NO_RR, r.validity)
        assertNull(r.restingHrBpm)
    }

    @Test
    fun moreThanFivePercentCorrectedIsNotValid() {
        // 120 beats of 1000 ms, every 15th sent as an extra-short 375 + 625 pair: 8 merged pairs = 16 of 128.
        val s = Stream(nowMs = 60_000)
        repeat(120) { i -> if (i % 15 == 7) s.beats(375.0, 625.0) else s.beats(1000.0) }
        val r = analyseMorning(s.notifications, 60_000, 190_000, completed = true)
        assertTrue(r.correction.artifactPercent!! > 5.0)
        assertEquals(MorningValidity.TOO_MANY_ARTIFACTS, r.validity)
        // The resting heart rate is still shown: complete window, more than a minute in one piece.
        assertTrue(r.restingHrValid)
        assertEquals(60.0, r.restingHrBpm!!, 1e-9)
    }

    @Test
    fun aNoisyRecordingCannotHideItsArtefactsInShortStretches() {
        // 70 s clean, then ten pieces of 10 beats each separated by 3 s dropouts: under version 1 the pieces were
        // simply left out (0 % corrected, valid); now their 100 intervals count as artefacts: 100 / 170.
        val s = Stream(nowMs = 60_000).beats(List(70) { 1000.0 })
        repeat(10) { s.silence(3_000).beats(List(10) { 1000.0 }) }
        val r = analyseMorning(s.notifications, 60_000, 300_000, completed = true)
        assertEquals(100, r.correction.count(RawStatus.SHORT_SEGMENT))
        assertEquals(10_000.0 / 170, r.correction.artifactPercent!!, 1e-9)
        assertEquals(MorningValidity.TOO_MANY_ARTIFACTS, r.validity)
        assertTrue(r.restingHrValid, "70 s in one piece")
    }

    @Test
    fun aDropoutLeavingNoMinuteInOnePieceIsTooShort() {
        // 55 s, 10 s without data, 55 s: 110 s usable in total, but no uninterrupted minute.
        val s = Stream(nowMs = 60_000).beats(List(55) { 1000.0 }).silence(10_000).beats(List(55) { 1000.0 })
        val r = analyseMorning(s.notifications, 60_000, 180_000, completed = true)
        assertEquals(2, r.correction.segments.size)
        assertTrue(r.correction.validMs >= 60_000)
        assertEquals(MorningValidity.TOO_SHORT, r.validity)
        assertFalse(r.restingHrValid)
    }

    @Test
    fun exactlyOneMinuteInOnePieceIsEnough() {
        val s = Stream(nowMs = 60_000).beats(List(60) { 1000.0 })
        val r = analyseMorning(s.notifications, 60_000, 180_000, completed = true)
        assertEquals(60_000.0, r.correction.longestSegmentMs, 1e-9)
        assertEquals(MorningValidity.VALID, r.validity)
    }

    @Test
    fun aCleanSixtySecondWindowToleratesPacketPhaseAndJitter() {
        // Sweep across one packet interval. Alternate receipt times early and late to add jitter.
        var short = 0
        for ((beatsPerPacket, rrMs) in listOf(1 to 1062.5, 2 to 1062.5, 3 to 1562.5)) {
            val packetMs = beatsPerPacket * rrMs
            for (phase in 0L until packetMs.toLong() step 53) {
                val notifications = List(130) { i ->
                    val jitter = if (i % 2 == 0) 275 else -275
                    val receiptMs = phase + ((i + 1) * packetMs).toLong() + jitter
                    RrNotification(receiptMs, IntArray(beatsPerPacket) { ms1024(rrMs) }, true)
                }
                val r = analyseMorning(notifications, 60_000, 120_000, completed = true)
                if (r.correction.longestSegmentMs < 60_000) short++
                assertEquals(MorningValidity.VALID, r.validity, "$beatsPerPacket beats per packet, phase $phase, stretch ${r.correction.longestSegmentMs}")
                assertTrue(r.restingHrValid)
            }
        }
        assertTrue(short > 0, "some timings give less than 60 s; they are the ones the old rule failed")
    }

    @Test
    fun aSixtySecondWindowStillNeedsAlmostAllOfIt() {
        // 54 s, 3 s without data (more than the 2 s gap tolerance), then beats: no stretch of 55 s.
        val s = Stream(nowMs = 60_000).beats(List(54) { 1000.0 }).silence(3_000).beats(List(30) { 1000.0 })
        val r = analyseMorning(s.notifications, 60_000, 120_000, completed = true)
        assertEquals(54_000.0, r.correction.longestSegmentMs, 1e-9)
        assertFalse(r.restingHrValid)
        assertFalse(r.isValid)
    }

    @Test
    fun requiredStretchKeepsTheMinuteForLongerWindows() {
        val p = MorningParams()
        assertEquals(55_000, p.requiredStretchMs(60_000))
        assertEquals(60_000, p.requiredStretchMs(65_000))
        assertEquals(60_000, p.requiredStretchMs(120_000))
        assertEquals(60_000, p.requiredStretchMs(300_000))
    }

    @Test
    fun acceptsTheExactStretchAtTheSixtySixtyFiveAndOneHundredTwentySecondBoundaries() {
        for ((windowS, stretchS) in listOf(60 to 55, 65 to 60, 120 to 60)) {
            val s = Stream(nowMs = 60_000).beats(List(stretchS) { 1000.0 })
            val r = analyseMorning(s.notifications, 60_000, 60_000L + windowS * 1000, completed = true)
            assertEquals(stretchS * 1000.0, r.correction.longestSegmentMs)
            assertEquals(MorningValidity.VALID, r.validity)
            assertTrue(r.restingHrValid)
        }
    }

    @Test
    fun applyingTheEdgeDoesNotLowerAnIndependentHrvMinimumInTheDefaultWindow() {
        val s = Stream(nowMs = 60_000).beats(List(70) { 1000.0 })
        val params = MorningParams(hrv = HrvParams(minValidMs = 80_000))
        val r = analyseMorning(s.notifications, 60_000, 180_000, completed = true, params = params)
        assertEquals(MorningValidity.TOO_SHORT, r.validity)
        assertTrue(r.restingHrValid)
    }

    @Test
    fun theDefaultWindowStillNeedsAFullMinute() {
        // Unchanged by version 3: 59 s in one piece is not enough in a 120 s window.
        val s = Stream(nowMs = 60_000).beats(List(59) { 1000.0 }).silence(3_000).beats(List(55) { 1000.0 })
        val r = analyseMorning(s.notifications, 60_000, 180_000, completed = true)
        assertEquals(59_000.0, r.correction.longestSegmentMs, 1e-9)
        assertEquals(MorningValidity.TOO_SHORT, r.validity)
        assertFalse(r.restingHrValid)
    }

    @Test
    fun protocolRules() {
        assertEquals(180, MorningProtocol.DEFAULT.totalS)
        assertEquals(Posture.LYING, MorningProtocol.DEFAULT.posture)
        assertFailsWith<IllegalArgumentException> { MorningProtocol(breathing = Breathing.PACED) }
        assertFailsWith<IllegalArgumentException> { MorningProtocol(pacedBreathsPerMin = 6.0) }
        assertFailsWith<IllegalArgumentException> { MorningProtocol(breathing = Breathing.PACED, pacedBreathsPerMin = 1.0) }
        assertFailsWith<IllegalArgumentException> { MorningProtocol(measurementS = 30) }
        MorningProtocol(breathing = Breathing.PACED, pacedBreathsPerMin = 6.0)
    }

    @Test
    fun liveQualityCountsSinceTheGivenTime() {
        val s = workedExample()
        val q = liveQuality(s.notifications, 60_000)
        assertEquals(111, q.received)
        assertEquals(111, q.analysed)
        assertEquals(1, q.corrected)
        assertEquals(100.0 / 111, q.artifactPercent!!, 1e-9)
        val early = liveQuality(Stream(nowMs = 0).beats(List(10) { 1000.0 }).notifications, 0)
        assertEquals(10, early.received)
        assertNull(early.artifactPercent, "fewer than 20 beats cannot be judged yet")
        // A finished short stretch counts against the signal; the one still growing at the end does not.
        val mixed = liveQuality(Stream(nowMs = 0).beats(List(30) { 1000.0 }).silence(5_000).beats(List(10) { 1000.0 })
            .silence(5_000).beats(List(5) { 1000.0 }).notifications, 0)
        assertEquals(45, mixed.received)
        assertEquals(40, mixed.analysed)
        assertEquals(10, mixed.corrected)
    }
}
