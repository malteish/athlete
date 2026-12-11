package malteish.athlete.hrv

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class HrvTest {
    /** [n] intervals of 1000 ms, of which those at [missedAt] arrive as one of 2000 ms. */
    private fun withMissed(n: Int, missedAt: Set<Int>): Stream {
        val s = Stream()
        var i = 0
        while (i < n) {
            if (i in missedAt) {
                s.beats(2000.0)
                i += 2
            } else {
                s.beats(1000.0)
                i++
            }
        }
        return s
    }

    @Test
    fun exactlyFivePercentIsStillValid() {
        // 63 beats, 3 missed: 60 received intervals, 3 corrected = 5.0 %.
        val r = analyseHrv(withMissed(63, setOf(10, 30, 50)).input())
        assertEquals(60, r.correction.analysedRawCount)
        assertEquals(5.0, r.correction.artifactPercent)
        assertEquals(HrvValidity.VALID, r.validity)
    }

    @Test
    fun moreThanFivePercentIsNotValid() {
        val r = analyseHrv(withMissed(64, setOf(10, 25, 40, 55)).input())
        assertEquals(400.0 / 60, r.correction.artifactPercent!!, 1e-12)
        assertEquals(HrvValidity.TOO_MANY_ARTIFACTS, r.validity)
        assertNotNull(r.rmssdMs, "the figure exists but must not be shown")
    }

    @Test
    fun lessThanOneMinuteIsTooShort() {
        val r = analyseHrv(Stream().beats(alternating(50)).input())
        assertEquals(HrvValidity.TOO_SHORT, r.validity)
    }

    @Test
    fun rmssdNeverSpansSegments() {
        // Two segments at very different rates; a difference across the gap would be 500 ms.
        val r = analyseHrv(Stream().beats(alternating(40)).silence(30_000).beats(List(80) { 500.0 }).input())
        val expected = kotlin.math.sqrt(39 * 62.5 * 62.5 / (39 + 79))
        assertEquals(expected, r.rmssdMs!!, 1e-9)
    }

    @Test
    fun rollingWindowsByHand() {
        // 130 beats alternating 1000 / 1062.5 ms: 133.4 s, every difference 62.5 ms.
        val r = analyseHrv(Stream().beats(alternating(130)).input())
        val segment = r.correction.segments.single()
        val w = r.windows
        // Windows start at the segment start and every 10 s after, as long as they fit.
        val expectedCount = ((segment.endMs - segment.startMs - 60_000) / 10_000 + 1).toInt()
        assertEquals(expectedCount, w.size)
        assertEquals(segment.startMs + 30_000, w.first().midMs)
        assertTrue(w.all { it.rmssdMs != null && kotlin.math.abs(it.rmssdMs!! - 62.5) < 1e-9 })
        // 60 s hold 58 or 59 beats of 1031.25 ms on average.
        assertTrue(w.all { it.beatCount in 57..59 }, w.map { it.beatCount }.toString())
    }

    @Test
    fun rollingWindowWithTooManyCorrectionsHasNoFigure() {
        // 4 missed beats within one minute: 8 of about 60 beats corrected.
        val r = analyseHrv(withMissed(200, setOf(100, 110, 120, 130)).input())
        val bad = r.windows.filter { it.rmssdMs == null }
        assertTrue(bad.isNotEmpty())
        assertTrue(bad.all { it.artifactPercent > 5.0 })
        assertTrue(r.windows.first().rmssdMs != null)
        assertEquals(0.0, r.windows.first().rmssdMs)
    }

    @Test
    fun rollingWindowUsesBeatTimesAndOnlyOriginalAdjacentPairs() {
        val beats = listOf(
            NnBeat(1_000, 1_000.0, RawStatus.KEPT),
            NnBeat(2_100, 1_100.0, RawStatus.KEPT),
            NnBeat(1_900, 900.0, RawStatus.KEPT),
            NnBeat(2_500, 600.0, RawStatus.KEPT),
            NnBeat(3_300, 800.0, RawStatus.KEPT),
            NnBeat(4_000, 700.0, RawStatus.KEPT),
        )
        val windows = rollingRmssd(listOf(Segment(0, beats)), HrvParams(windowMs = 2_000, windowStepMs = 2_000))
        assertEquals(2, windows[0].beatCount)
        assertEquals(null, windows[0].rmssdMs)
        assertEquals(3, windows[1].beatCount)
        assertEquals(200.0, windows[1].rmssdMs)
    }

    @Test
    fun windowArtifactPercentWithoutBeats() {
        assertEquals(0.0, RmssdWindow(0, 0, 0, 0, 0, null).artifactPercent)
        assertNull(RmssdWindow(0, 0, 0, 0, 0, null).rmssdMs)
    }

    @Test
    fun emptyInputHasNoFigures() {
        val r = analyseHrv(RrInput(emptyList()))
        assertEquals(HrvValidity.NO_RR, r.validity)
        assertNull(r.rmssdMs)
        assertNull(r.sdnnMs)
        assertNull(r.correction.artifactPercent)
        assertTrue(r.windows.isEmpty())
    }

    @Test
    fun singleNotificationIsTooShortToJudge() {
        val r = analyseHrv(RrInput(listOf(RrNotification(10_000, intArrayOf(1024, 1024, 1024)))))
        assertEquals(HrvValidity.NO_RR, r.validity, "a lone short segment leaves nothing analysed")
        assertEquals(3, r.correction.count(RawStatus.SHORT_SEGMENT))
        assertEquals(listOf(8_000L, 9_000L, 10_000L), r.correction.raw.map { it.timeMs }, "beat times count back from receipt")
    }

    @Test
    fun allImpossibleValuesAreTooManyArtifacts() {
        val r = analyseHrv(Stream().beats(List(40) { 250.0 }).input())
        assertEquals(HrvValidity.TOO_MANY_ARTIFACTS, r.validity)
        assertEquals(100.0, r.correction.artifactPercent)
        assertTrue(r.correction.segments.isEmpty())
        assertNull(r.rmssdMs)
    }

    @Test
    fun rrUnitIsOneOver1024SecondsWithoutRounding() {
        assertEquals(1000.0, rr1024ToMs(1024))
        assertEquals(0.9765625, rr1024ToMs(1))
        assertEquals(63_999.0234375, rr1024ToMs(65_535))
    }
}
