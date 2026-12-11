package malteish.athlete.hrv

import java.util.Random
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Synthetic exercise recordings (session HRV uses the same correction as the morning measurement): intervals of
 * 333–550 ms (180–110 bpm) with very little beat-to-beat variation. The floors of version 3 (a change below 20 % of
 * the local median is never an artefact) must not let detection errors through here.
 */
class RrExerciseTest {
    /** A value rounded to whole 1/1024 s, as a strap sends it. */
    private fun q(ms: Double) = (ms * 1.024).roundToInt() / 1.024

    /** [n] intervals around [baseMs] with Gaussian noise of [noiseMs] (exercise: RMSSD of a few ms). */
    private fun exercise(n: Int, baseMs: Double, seed: Long, noiseMs: Double = 3.0): MutableList<Double> {
        val r = Random(seed)
        return MutableList(n) { baseMs + r.nextGaussian() * noiseMs }
    }

    private fun run(rr: List<Double>) = analyseHrv(Stream().beats(rr.map(::q)).input())

    private fun changes(c: RrCorrection) =
        c.raw.withIndex().filter { it.value.status != RawStatus.KEPT }.map { "${it.index}=${it.value.status}/${it.value.rrMs.roundToInt()}" }

    private val bases = listOf(333.0, 400.0, 550.0)

    @Test
    fun steadyExerciseIsKept() {
        for (base in bases) for (seed in 1L..20L) {
            val c = run(exercise(600, base, seed)).correction
            assertEquals(emptyList(), changes(c), "$base ms, seed $seed")
        }
        // Rising heart rate: 550 -> 350 ms over 300 beats (an interval start), on top of the noise.
        for (seed in 1L..20L) {
            val rr = exercise(600, 0.0, seed).mapIndexed { i, v -> v + 550.0 - 200.0 * minOf(i, 300) / 300 }
            assertEquals(emptyList(), changes(run(rr).correction), "ramp, seed $seed")
        }
    }

    @Test
    fun missedBeatAtExerciseIsSplit() {
        for (base in bases) for (seed in 1L..20L) {
            val rr = exercise(600, base, seed).apply { this[100] += removeAt(101) }
            val c = run(rr).correction
            assertEquals(listOf(RawStatus.MISSED_SPLIT), c.raw.filter { it.status != RawStatus.KEPT }.map { it.status }, "$base ms, seed $seed")
            assertEquals(1, c.segments.size)
        }
    }

    /** At a high heart rate both parts of a split interval lie below 300 ms; they are merged, not removed. */
    @Test
    fun extraBeatAtExerciseIsMerged() {
        for (base in bases) for (share in listOf(0.3, 0.4, 0.5)) for (seed in 1L..20L) {
            val rr = exercise(600, base, seed).apply {
                val whole = this[100]
                this[100] = share * whole
                add(101, (1 - share) * whole)
            }
            val c = run(rr).correction
            val at = "$base ms, $share, seed $seed: ${changes(c)}"
            assertEquals(RawStatus.EXTRA_MERGED, c.raw[100].status, at)
            assertEquals(RawStatus.EXTRA_MERGED, c.raw[101].status, at)
            assertEquals(2, c.correctedRawCount, at)
            assertEquals(1, c.segments.size, at)
        }
    }

    /** A premature beat 12–20 % early (the pause then changes by more than the 20 % floor) with its compensatory pause: both are corrected. */
    @Test
    fun ectopicBeatAtExerciseIsCorrected() {
        for (base in listOf(400.0, 550.0)) for (early in listOf(0.12, 0.15, 0.2)) for (seed in 1L..20L) {
            val rr = exercise(600, base, seed).apply {
                val e = early * this[100]
                this[100] -= e
                this[101] += e
            }
            val c = run(rr).correction
            val at = "$base ms, $early, seed $seed: ${changes(c)}"
            assertEquals(RawStatus.SHORT_REPLACED, c.raw[100].status, at)
            assertEquals(RawStatus.LONG_REPLACED, c.raw[101].status, at)
            assertEquals(2, c.correctedRawCount, at)
        }
    }

    /** One beat detected late (long-short) by more than the 20 % floor of the pair's change: both are corrected. */
    @Test
    fun lateBeatAtExerciseIsCorrected() {
        for (base in listOf(400.0, 550.0)) for (seed in 1L..20L) {
            val rr = exercise(600, base, seed).apply {
                this[100] += 0.15 * base
                this[101] -= 0.15 * base
            }
            val c = run(rr).correction
            val at = "$base ms, seed $seed: ${changes(c)}"
            assertEquals(RawStatus.LONG_REPLACED, c.raw[100].status, at)
            assertEquals(RawStatus.SHORT_REPLACED, c.raw[101].status, at)
            assertEquals(2, c.correctedRawCount, at)
        }
    }

    /**
     * Known limit of the floors, documented in the method sheet: a beat detected 10 % late (40 ms at 400 ms) changes
     * the interval by less than 20 % and is kept, although it raises RMSSD at exercise noticeably.
     */
    @Test
    fun smallTimingErrorBelowTheFloorIsKept() {
        val clean = run(exercise(600, 400.0, 1))
        val rr = exercise(600, 400.0, 1).apply {
            this[100] += 40.0
            this[101] -= 40.0
        }
        val r = run(rr)
        assertEquals(0, r.correction.correctedRawCount)
        assertTrue(r.rmssdMs!! > clean.rmssdMs!! * 1.2)
    }

    /** Every interval the same: the quartile deviation is 0, the floor keeps the threshold positive. */
    @Test
    fun constantIntervalsAreKept() {
        val r = run(List(200) { 400.0 })
        assertEquals(0, r.correction.correctedRawCount)
        assertEquals(1, r.correction.segments.size)
        assertEquals(0.0, r.rmssdMs!!, 1e-9)
    }

    /** A 3-hour session (about 24 000 beats) with artefacts: windowed quantiles, no quadratic cost. */
    @Test
    fun threeHourSessionIsFast() {
        val rr = exercise(24_000, 450.0, 7)
        for (i in 500 until 23_500 step 997) rr[i] += rr.removeAt(i + 1)
        val start = System.nanoTime()
        val c = run(rr).correction
        val seconds = (System.nanoTime() - start) / 1e9
        println("3 h session: %d intervals in %.2f s, %d corrected".format(rr.size, seconds, c.correctedRawCount))
        assertEquals(24, c.count(RawStatus.MISSED_SPLIT))
        assertTrue(seconds < 20, "took $seconds s")
    }
}
