package malteish.athlete.hrv

import java.util.Random
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Synthetic resting recordings: breathing-related variation (respiratory sinus arrhythmia, RSA) must be kept, real
 * artefacts on top of it must be found. These cases are why RR correction version 3 replaced the fixed 20 %
 * deviation from the local median (version 2): see docs/methods/rr-correction-and-hrv.md, "Why version 3".
 */
class RrPhysiologyTest {
    /** A value rounded to whole 1/1024 s, as a strap sends it. */
    private fun q(ms: Double) = (ms * 1.024).roundToInt() / 1.024

    /**
     * [n] intervals around [baseMs] with a sine of relative amplitude [amp] and a period of [periodBeats] beats
     * (one breath), plus Gaussian noise of [noiseMs].
     */
    private fun rsa(n: Int, baseMs: Double, amp: Double, periodBeats: Double, seed: Long, noiseMs: Double): MutableList<Double> {
        val r = Random(seed)
        return MutableList(n) { baseMs * (1 + amp * sin(2 * PI * it / periodBeats + 0.3)) + r.nextGaussian() * noiseMs }
    }

    /** A deep breath from beat [at]: the interval shortens by [depthMs] over [down] beats and recovers over [up]. */
    private fun MutableList<Double>.deepBreath(at: Int, depthMs: Double, down: Int = 4, up: Int = 4) = apply {
        for (k in 0 until down) this[at + k] -= depthMs * (k + 1) / down
        for (k in 0 until up) this[at + down + k] -= depthMs * (1 - (k + 1.0) / (up + 1))
    }

    /** The strap missed the beat after [i]: intervals i and i + 1 arrive as one. */
    private fun MutableList<Double>.missed(i: Int) = apply { this[i] += removeAt(i + 1) }

    /** The strap detected a beat too many in interval [i]: it arrives as 40 % + 60 %. */
    private fun MutableList<Double>.extra(i: Int) = apply {
        val whole = this[i]
        this[i] = 0.4 * whole
        add(i + 1, 0.6 * whole)
    }

    /** An ectopic beat at [i]: 30 % early, followed by the compensatory pause. */
    private fun MutableList<Double>.ectopic(i: Int) = apply {
        val early = 0.3 * this[i]
        this[i] -= early
        this[i + 1] += early
    }

    private fun run(rr: List<Double>) = analyseHrv(Stream().beats(rr.map(::q)).input())

    private fun corrected(rr: List<Double>) = run(rr).correction.raw.withIndex().filter { it.value.status.isCorrection }

    /** 120 s at about 55 bpm, normal RSA of ±6.5 % at 14 breaths per minute. */
    private fun rest(seed: Long = 1) = rsa(110, 1100.0, 0.065, 4.2, seed, 10.0)

    @Test
    fun restingRsaIsKept() {
        for (seed in 1L..50L) {
            assertEquals(emptyList(), corrected(rsa(110, 1100.0, 0.05 + 0.03 * (seed % 3) / 2, 3.5 + seed % 4 * 0.5, seed, 10.0)), "seed $seed")
        }
    }

    /** The user's case: 1100 ms, a deep breath shortens the interval to about 820 ms over 4 beats and back. */
    @Test
    fun aDeepBreathIsKept() {
        for (seed in 1L..50L) {
            assertEquals(emptyList(), corrected(rest(seed).deepBreath(55, 280.0)), "seed $seed")
            // Steeper: 30 % over 3 beats, in someone with very little RSA otherwise (±1.5 %).
            assertEquals(emptyList(), corrected(rsa(110, 1100.0, 0.015, 4.2, seed, 5.0).deepBreath(55, 330.0, 3, 3)), "seed $seed")
        }
    }

    /** Paced breathing at 6 per minute with ±15 % swings (version 2 corrected about a quarter of these beats). */
    @Test
    fun slowBreathingIsKept() {
        for (seed in 1L..50L) {
            assertEquals(emptyList(), corrected(rsa(110, 1100.0, 0.15, 9.1, seed, 8.0)), "seed $seed")
            // Large RSA at 50 bpm: ±25 %.
            assertEquals(emptyList(), corrected(rsa(110, 1200.0, 0.25, 8.3, seed, 8.0)), "seed $seed")
        }
    }

    /** Missed beat at 30, extra beat at 70, ectopic pair at 90, on top of each kind of breathing. */
    @Test
    fun artefactsOnTopOfBreathingAreFound() {
        val backgrounds = mapOf(
            "rest" to { s: Long -> rest(s) },
            "deep breath" to { s: Long -> rest(s).deepBreath(55, 280.0) },
            "slow breathing" to { s: Long -> rsa(110, 1100.0, 0.15, 9.1, s, 8.0) },
            "little RSA" to { s: Long -> rsa(110, 1100.0, 0.015, 4.2, s, 5.0) },
        )
        for ((name, background) in backgrounds) {
            for (seed in 1L..50L) {
                val rr = background(seed).ectopic(90).extra(70).missed(30)
                val c = run(rr).correction
                val at = "$name, seed $seed: " + c.raw.withIndex().filter { it.value.status.isCorrection }.map { "${it.index}=${it.value.status}/${it.value.rrMs.roundToInt()}" }
                assertEquals(1, c.count(RawStatus.MISSED_SPLIT), at)
                assertEquals(RawStatus.MISSED_SPLIT, c.raw[30].status, at)
                assertEquals(2, c.count(RawStatus.EXTRA_MERGED), at)
                assertEquals(RawStatus.EXTRA_MERGED, c.raw[69].status, at)
                assertEquals(RawStatus.EXTRA_MERGED, c.raw[70].status, at)
                // The ectopic beat (now at 90 after one interval lost and one gained) and its pause.
                assertEquals(RawStatus.SHORT_REPLACED, c.raw[90].status, at)
                assertEquals(RawStatus.LONG_REPLACED, c.raw[91].status, at)
                assertEquals(5, c.correctedRawCount, at)
            }
        }
    }

    /**
     * The numbers quoted in the method sheet ("How a deep breath changes the figures"): a 120 s window at rest
     * with and without one deep breath, both analysed by version 3 (which keeps all beats).
     */
    @Test
    fun deepBreathEffectOnTheFigures() {
        fun effect(name: String, base: () -> MutableList<Double>): Pair<Double, Double> {
            val plain = run(base())
            val deep = run(base().deepBreath(55, 280.0))
            assertEquals(0, plain.correction.correctedRawCount)
            assertEquals(0, deep.correction.correctedRawCount)
            val hr0 = 60_000 / plain.meanNnMs!!
            val hr1 = 60_000 / deep.meanNnMs!!
            println("%s: RMSSD %.1f -> %.1f ms (%+.1f %%), ln RMSSD %.3f -> %.3f; HR %.2f -> %.2f bpm".format(
                name, plain.rmssdMs, deep.rmssdMs, 100 * (deep.rmssdMs!! / plain.rmssdMs!! - 1), plain.lnRmssd, deep.lnRmssd, hr0, hr1))
            assertTrue(hr1 - hr0 in 0.0..1.0, "the mean heart rate rises by less than 1 bpm")
            return plain.rmssdMs!! to deep.rmssdMs!!
        }
        val (normal0, normal1) = effect("RSA ±6.5 %") { rest() }
        val (low0, low1) = effect("RSA ±1.5 %") { rsa(110, 1100.0, 0.015, 4.2, 1, 5.0) }
        assertTrue(normal1 / normal0 in 1.0..1.1, "normal RSA: a few per cent more")
        assertTrue(low1 / low0 > 1.3, "little RSA: one breath adds a large share")
    }

    /** Prints how many intervals the current version corrects per case (mean over 50 seeds); for the method sheet. */
    @Test
    fun classificationReport() {
        val cases = linkedMapOf<String, (Long) -> MutableList<Double>>(
            "rest, RSA ±6.5 %" to { s -> rest(s) },
            "deep breath 1100 -> 820 ms, 4+4 beats" to { s -> rest(s).deepBreath(55, 280.0) },
            "deep breath -30 % over 3 beats, little RSA" to { s -> rsa(110, 1100.0, 0.015, 4.2, s, 5.0).deepBreath(55, 330.0, 3, 3) },
            "slow breathing 6/min, ±15 %" to { s -> rsa(110, 1100.0, 0.15, 9.1, s, 8.0) },
            "rest + missed, extra, ectopic" to { s -> rest(s).ectopic(90).extra(70).missed(30) },
            "deep breath + missed, extra, ectopic" to { s -> rest(s).deepBreath(55, 280.0).ectopic(90).extra(70).missed(30) },
            "slow breathing + missed, extra, ectopic" to { s -> rsa(110, 1100.0, 0.15, 9.1, s, 8.0).ectopic(90).extra(70).missed(30) },
        )
        println("RR correction version ${RrCorrectionParams.VERSION}: corrected intervals, mean of 50 seeds (artefact share)")
        for ((name, make) in cases) {
            val results = (1L..50L).map { run(make(it)).correction }
            val kinds = RawStatus.entries.filter { it.isCorrection }
                .joinToString(" ") { k -> "%s=%.2f".format(k.name, results.sumOf { it.count(k) } / 50.0) }
            println("%-42s %5.2f (%.1f %%)  %s".format(name, results.sumOf { it.correctedRawCount } / 50.0,
                results.sumOf { it.artifactPercent!! } / 50, kinds))
        }
    }
}
