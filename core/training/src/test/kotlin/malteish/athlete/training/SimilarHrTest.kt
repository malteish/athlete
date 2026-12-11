package malteish.athlete.training

import malteish.athlete.recording.Fix
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.Test

class SimilarHrTest {
    private val earthRadius = 6_371_008.8
    private val min = 60_000L

    /** Fixes every 5 s heading north at 3 m/s, none strictly between [gapFrom] and [gapTo]. */
    private fun track(endMs: Long, gapFrom: Long = -1, gapTo: Long = -1, speed: (Long) -> Double = { 3.0 }): List<Fix> {
        var lat = 47.0
        val out = mutableListOf<Fix>()
        var t = 0L
        while (t <= endMs) {
            if (t !in (gapFrom + 1)..<gapTo) out += Fix(t, lat, 11.0, horizontalAccuracyM = 5f)
            lat += Math.toDegrees(speed(t) * 5 / earthRadius)
            t += 5_000
        }
        return out
    }

    /** Heart rate every 5 s: 145 bpm, except 160 bpm from 16:00 to 16:55. */
    private fun hr(endMs: Long): List<HrPoint> = (0..endMs step 5_000).map { HrPoint(it, if (it in 16 * min..<17 * min) 160 else 145) }

    /** The worked example of docs/methods/speed-at-similar-hr.md. */
    @Test
    fun workedExample_byHand() {
        val r = assertIs<SimilarHrResult.Ok>(
            SimilarHr.session(hr(20 * min), listOf(Interval(0, 20 * min)), listOf(track(20 * min, 18 * min, 19 * min)), HrBand.around(145)),
        )
        assertEquals(HrBand(140, 150), HrBand.around(145))
        assertEquals(mapOf(BlockOutcome.IN_BAND to 8, BlockOutcome.OUT_OF_BAND to 1, BlockOutcome.GPS_GAP to 1), r.blocks.toMap())
        assertEquals(8 * min, r.timeMs)
        assertEquals(1440.0, r.distanceM, 1e-6)
        assertEquals(180.0, r.speedMPerMin, 1e-6)
        assertEquals(333.333, r.paceSPerKm, 1e-3)
        assertEquals(145.0, r.meanHr, 1e-9)
    }

    @Test
    fun warmUpCountsActiveTimeAcrossAPause() {
        // 8 min active, 4 min pause, 8 min active: the warm-up ends 2 min into the second interval, so 6 blocks remain; the one without heart rate is left out.
        val r = assertIs<SimilarHrResult.Ok>(
            SimilarHr.session(hr(20 * min).filter { it.utcMs !in 16 * min..<17 * min }, listOf(Interval(0, 8 * min), Interval(12 * min, 20 * min)), listOf(track(20 * min)), HrBand.around(145)),
        )
        assertEquals(5 * min, r.timeMs)
        assertEquals(mapOf(BlockOutcome.IN_BAND to 5, BlockOutcome.TOO_LITTLE_HR to 1), r.blocks.toMap())
    }

    @Test
    fun blocksAfterAResumeStartAtTheFirstFix() {
        // 12 min active, 2 min pause, 6 min active. The track filter starts a new segment 2 s after the resume.
        val resume = 14 * min
        val first = track(12 * min)
        val second = track(6 * min).filter { it.utcMs >= 5_000 }.map { it.copy(utcMs = it.utcMs - 3_000 + resume) }
        val r = assertIs<SimilarHrResult.Ok>(
            SimilarHr.session(hr(20 * min), listOf(Interval(0, 12 * min), Interval(resume, 20 * min)), listOf(first, second), HrBand.around(145)),
        )
        // 2 blocks before the pause; after it 5 whole blocks from 14:02, the one at 16:02 (160 bpm) outside the band.
        assertEquals(mapOf(BlockOutcome.IN_BAND to 6, BlockOutcome.OUT_OF_BAND to 1), r.blocks.toMap())
        assertEquals(6 * min, r.timeMs)
    }

    @Test
    fun outsideTheBandOrWithoutTrackGivesNoValue() {
        val off = assertIs<SimilarHrResult.NotAvailable>(SimilarHr.session(hr(20 * min), listOf(Interval(0, 20 * min)), listOf(track(20 * min)), HrBand.around(170)))
        assertEquals(SimilarHrProblem.TOO_LITTLE_TIME, off.problem)
        assertEquals(0L, off.timeInBandMs)
        val noTrack = assertIs<SimilarHrResult.NotAvailable>(SimilarHr.session(hr(20 * min), listOf(Interval(0, 20 * min)), emptyList(), HrBand.around(145)))
        assertEquals(SimilarHrProblem.NO_TRACK, noTrack.problem)
    }

    @Test
    fun incompleteTrackAndUnevenSpeedAreExcludedEvenWithHeartRateInBand() {
        val end = 16 * min
        val fixes = track(end - 5_000) { t -> if (t in 10 * min..<10 * min + 15_000) 5.0 else 3.0 }
        val r = assertIs<SimilarHrResult.NotAvailable>(SimilarHr.session(hr(end), listOf(Interval(0, end)), listOf(fixes), HrBand.around(145)))
        assertEquals(4 * min, r.timeInBandMs)
        assertEquals(mapOf(BlockOutcome.IN_BAND to 4, BlockOutcome.GPS_GAP to 1, BlockOutcome.NOT_STEADY to 1), r.blocks)
    }
}
