package malteish.athlete.hrv

import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** Builds one notification per interval, received exactly when the interval ends. */
internal class Stream(var nowMs: Long = 1_000_000L) {
    val notifications = mutableListOf<RrNotification>()

    fun beats(vararg ms: Double, contact: Boolean? = true) = apply {
        for (v in ms) {
            nowMs += v.roundToLong()
            notifications += RrNotification(nowMs, intArrayOf(ms1024(v)), contact)
        }
    }

    fun beats(ms: List<Double>, contact: Boolean? = true) = beats(*ms.toDoubleArray(), contact = contact)

    /** Time passes without any notification (a radio dropout). */
    fun silence(ms: Long) = apply { nowMs += ms }

    fun input(active: List<Span>? = null) = RrInput(notifications.toList(), active)
}

/** Milliseconds to 1/1024 s; the test values are chosen so this is exact. */
internal fun ms1024(ms: Double): Int {
    val raw = ms * 1024.0 / 1000.0
    require(raw == raw.roundToInt().toDouble()) { "$ms ms is not a whole number of 1/1024 s" }
    return raw.roundToInt()
}

/** 1000 ms and 1062.5 ms alternating: 1024 and 1088 in 1/1024 s. */
internal fun alternating(n: Int, from: Int = 0) = (from until from + n).map { if (it % 2 == 0) 1000.0 else 1062.5 }

class RrCorrectionTest {
    /**
     * The worked example of docs/methods/rr-correction-and-hrv.md: 62 beats alternating 1000 / 1062.5 ms, of
     * which beats 30 and 31 arrive as one interval of 2062.5 ms (the strap missed a beat); then 10 s without any
     * notification; then 40 more alternating beats.
     */
    @Test
    fun workedExampleWithMissedBeatAndGap() {
        val a = alternating(62)
        val stream = Stream()
            .beats(a.subList(0, 30))
            .beats(a[30] + a[31])
            .beats(a.subList(32, 62))
            .silence(10_000)
            .beats(alternating(40))
        val r = analyseHrv(stream.input())
        val c = r.correction

        assertEquals(2, c.segments.size, "the dropout ends the first segment")
        assertEquals(61 + 40, c.analysedRawCount)
        assertEquals(1, c.count(RawStatus.MISSED_SPLIT))
        assertEquals(1, c.correctedRawCount)
        assertEquals(100.0 / 101, c.artifactPercent!!, 1e-12)

        // The missed beat's neighbours: five of 1000 and five of 1062.5 ms, median 1031.25 = 2062.5 / 2.
        val split = c.segments[0].beats.subList(30, 32)
        assertEquals(listOf(1031.25, 1031.25), split.map { it.nnMs })
        assertTrue(split.all { it.corrected })
        assertEquals(62, c.segments[0].beats.size)
        assertEquals(40, c.segments[1].beats.size)

        // Segment 1: 58 differences of 62.5, two of 31.25, one of 0. Segment 2: 39 differences of 62.5.
        val sumSq = 58 * 62.5 * 62.5 + 2 * 31.25 * 31.25 + 39 * 62.5 * 62.5
        assertEquals(380_859.375, sumSq)
        assertEquals(sqrt(sumSq / 100), r.rmssdMs!!, 1e-9)
        assertEquals(61.7138, r.rmssdMs!!, 1e-4)
        assertEquals(ln(61.71380518), r.lnRmssd!!, 1e-8)
        assertEquals(1031.25, r.meanNnMs!!, 1e-9)
        assertEquals(31.0949, r.sdnnMs!!, 1e-4)
        assertEquals(63_937.5 + 41_250.0, c.validMs, 1e-9)
        assertEquals(63_937.5, c.longestSegmentMs, 1e-9)
        assertEquals(HrvValidity.VALID, r.validity)
    }

    @Test
    fun extraBeatIsMerged() {
        val r = correctRr(Stream().beats(List(30) { 1000.0 }).beats(375.0, 625.0).beats(List(30) { 1000.0 }).input())
        assertEquals(2, r.count(RawStatus.EXTRA_MERGED))
        val beats = r.segments.single().beats
        assertEquals(61, beats.size)
        assertTrue(beats.all { it.nnMs == 1000.0 })
        assertEquals(1, beats.count { it.corrected })
        assertEquals(200.0 / 62, r.artifactPercent!!, 1e-12)
    }

    @Test
    fun ectopicPairIsReplacedByLocalMedian() {
        val r = correctRr(Stream().beats(List(30) { 1000.0 }).beats(687.5, 1312.5).beats(List(30) { 1000.0 }).input())
        assertEquals(1, r.count(RawStatus.SHORT_REPLACED))
        assertEquals(1, r.count(RawStatus.LONG_REPLACED))
        assertTrue(r.segments.single().beats.all { it.nnMs == 1000.0 })
    }

    @Test
    fun twoMissedBeatsInARowAreSplitInThree() {
        val r = correctRr(Stream().beats(List(30) { 1000.0 }).beats(3000.0).beats(List(30) { 1000.0 }).input())
        assertEquals(1, r.count(RawStatus.MISSED_SPLIT))
        val beats = r.segments.single().beats
        assertEquals(63, beats.size)
        // The three parts end 2 s, 1 s and 0 s before the receipt of the long interval.
        val parts = beats.subList(30, 33)
        assertEquals(listOf(1000L, 1000L), parts.zipWithNext { x, y -> y.timeMs - x.timeMs })
    }

    @Test
    fun impossibleValueIsRemovedAndEndsTheSegment() {
        val r = correctRr(Stream().beats(List(25) { 1000.0 }).beats(250.0).beats(List(25) { 1000.0 }).input())
        assertEquals(1, r.count(RawStatus.REMOVED_IMPOSSIBLE))
        assertEquals(2, r.segments.size)
        assertEquals(51, r.analysedRawCount)
        assertEquals(1, r.correctedRawCount)
    }

    @Test
    fun noContactAndPausesEndSegmentsAndAreNotAnalysed() {
        val s = Stream().beats(List(25) { 1000.0 })
        val pauseStart = s.nowMs + 1
        s.beats(List(5) { 1000.0 })
        val pauseEnd = s.nowMs + 1
        s.beats(List(25) { 1000.0 }).beats(List(3) { 1000.0 }, contact = false).beats(List(25) { 1000.0 })
        val active = listOf(Span(0, pauseStart), Span(pauseEnd, Long.MAX_VALUE))
        val r = correctRr(s.input(active))
        assertEquals(3, r.segments.size)
        assertEquals(5, r.count(RawStatus.INACTIVE))
        assertEquals(3, r.count(RawStatus.NO_CONTACT))
        assertEquals(75, r.analysedRawCount)
        assertEquals(0.0, r.artifactPercent)
    }

    @Test
    fun shortSegmentsAreExcluded() {
        val r = correctRr(Stream().beats(List(19) { 1000.0 }).silence(5_000).beats(List(20) { 1000.0 }).input())
        assertEquals(1, r.segments.size)
        assertEquals(19, r.count(RawStatus.SHORT_SEGMENT))
        assertEquals(19 * 1000.0, r.excludedShortMs)
        assertEquals(20, r.analysedRawCount)
        // Version 2: intervals in a stretch too short to judge count as artefacts.
        assertEquals(39, r.consideredRawCount)
        assertEquals(19, r.artifactRawCount)
        assertEquals(1900.0 / 39, r.artifactPercent!!, 1e-12)
    }

    @Test
    fun onlyShortSegmentsAreAllArtefact() {
        val r = analyseHrv(Stream().beats(List(10) { 1000.0 }).silence(5_000).beats(List(10) { 1000.0 }).input())
        assertEquals(0, r.correction.analysedRawCount)
        assertEquals(100.0, r.correction.artifactPercent)
        assertEquals(HrvValidity.NO_RR, r.validity, "nothing long enough to judge")
    }

    /** Version 2 worked example of the method sheet: a 250 ms value below the floor that belongs to the next beat. */
    @Test
    fun belowFloorValueThatCompletesItsNeighbourIsAnExtraBeat() {
        val r = correctRr(Stream().beats(List(30) { 1000.0 }).beats(250.0, 750.0).beats(List(30) { 1000.0 }).input())
        assertEquals(0, r.count(RawStatus.REMOVED_IMPOSSIBLE))
        assertEquals(2, r.count(RawStatus.EXTRA_MERGED))
        val beats = r.segments.single().beats
        assertEquals(61, beats.size)
        assertTrue(beats.all { it.nnMs == 1000.0 })
        assertEquals(62, r.analysedRawCount)
        assertEquals(200.0 / 62, r.artifactPercent!!, 1e-12)
    }

    @Test
    fun belowFloorValueMergesWithThePreviousBeatToo() {
        val r = correctRr(Stream().beats(List(30) { 1000.0 }).beats(750.0, 250.0).beats(List(30) { 1000.0 }).input())
        assertEquals(2, r.count(RawStatus.EXTRA_MERGED))
        val beats = r.segments.single().beats
        assertEquals(61, beats.size)
        assertTrue(beats.all { it.nnMs == 1000.0 })
        // The merged beat ends where the second part ended.
        assertEquals(r.raw[31].timeMs, beats[30].timeMs)
    }

    @Test
    fun belowFloorValueThatFitsNoNeighbourIsStillRemoved() {
        // 281.25 + 1000 = 1281.25 ms: 28 % off the median, so not an extra beat.
        val r = correctRr(Stream().beats(List(25) { 1000.0 }).beats(281.25).beats(List(25) { 1000.0 }).input())
        assertEquals(1, r.count(RawStatus.REMOVED_IMPOSSIBLE))
        assertEquals(2, r.segments.size)
    }

    @Test
    fun severalIntervalsPerNotificationAndEmptyOnesAreNoGap() {
        // At low heart rate some notifications carry no interval and the next one carries two.
        val n = mutableListOf<RrNotification>()
        var t = 0L
        repeat(15) {
            t += 1_000
            n += RrNotification(t, IntArray(0))
            t += 1_000
            n += RrNotification(t, intArrayOf(ms1024(1250.0), ms1024(750.0)))
        }
        val r = correctRr(RrInput(n))
        assertEquals(1, r.segments.size)
        assertEquals(30, r.raw.size)
        // The first interval of a pair ends 750 ms before the notification arrives.
        assertEquals(listOf(1_250L, 2_000L), r.raw.take(2).map { it.timeMs })
    }

    @Test
    fun aReceiptGapLargerThanTheIntervalsEndsTheSegment() {
        val s = Stream().beats(List(25) { 1000.0 })
        // Next interval 1000 ms, but it arrives 3.5 s after the previous one: 2.5 s are not accounted for.
        s.silence(2_500)
        s.beats(List(25) { 1000.0 })
        assertEquals(2, correctRr(s.input()).segments.size)
        // 1.5 s unaccounted stays within the tolerance of 2 s.
        val t = Stream().beats(List(25) { 1000.0 }).silence(1_500).beats(List(25) { 1000.0 })
        assertEquals(1, correctRr(t.input()).segments.size)
    }

    @Test
    fun localMedianExcludesTheValueItself() {
        val v = doubleArrayOf(1.0, 2.0, 100.0, 3.0, 4.0)
        assertEquals(2.5, localMedian(v, 2, 5))
        assertEquals(3.5, localMedian(v, 0, 5))
        assertEquals(2.0, localMedian(v, 0, 1))
    }

    @Test
    fun contactLossWithoutRrStillEndsTheStretch() {
        val stream = Stream(0).beats(List(35) { 1000.0 }).silence(1_000).beats(List(35) { 1000.0 }).input()
        val lost = RrNotification(36_000, intArrayOf(), contact = false)
        val r = analyseMorning(stream.notifications + lost, 0, 75_000, completed = true)
        assertEquals(listOf(35, 35), r.correction.segments.map { it.beats.size })
        assertEquals(MorningValidity.TOO_SHORT, r.validity)
        assertFalse(r.restingHrValid)
    }

    @Test
    fun zeroAndPairsThatStillFallBelowTheFloorAreRemoved() {
        val around = List(25) { 312.5 }
        val input = Stream().beats(around).beats(0.0, 125.0, 156.25).beats(around).input()
        val correction = correctRr(input)
        assertEquals(3, correction.count(RawStatus.REMOVED_IMPOSSIBLE))
        assertEquals(listOf(25, 25), correction.segments.map { it.beats.size })
    }

    @Test
    fun nothingReceived() {
        val r = analyseHrv(RrInput(emptyList()))
        assertEquals(HrvValidity.NO_RR, r.validity)
        assertNull(r.rmssdMs)
        assertNull(r.correction.artifactPercent)
        assertFalse(r.isValid)
    }
}
