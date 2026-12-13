package malteish.athlete.recording

import java.util.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class RawStreamTest {
    private val header = mapOf("channel" to "ecg", "unit" to "uV", "sampleRateHz" to "130")

    /** A synthetic ECG-like frame: 73 samples at 130 Hz with sensor jitter of a few microseconds. */
    private fun ecgFrame(seq: Long, startNs: Long, random: Random): RawFrame {
        val n = 73
        val ts = LongArray(n) { startNs + it * 7_692_307L + random.nextInt(2_000) }
        val v = IntArray(n) { (300 * Math.sin(it / 5.0)).toInt() + random.nextInt(40) - 20 }
        return RawFrame(seq, receivedElapsedNs = 9_000_000_000L + seq, receivedUtcMs = 1_765_000_000_000L + seq, ts, listOf(v))
    }

    private fun file(vararg frames: RawFrame) = RawStreamCodec.encodeHeader(header) + frames.fold(ByteArray(0)) { acc, f -> acc + RawStreamCodec.encodeFrame(f) }

    private fun assertFrameEquals(expected: RawFrame, actual: RawFrame) {
        assertEquals(expected.seq, actual.seq)
        assertEquals(expected.receivedElapsedNs, actual.receivedElapsedNs)
        assertEquals(expected.receivedUtcMs, actual.receivedUtcMs)
        assertContentEquals(expected.sensorTimestampsNs, actual.sensorTimestampsNs)
        assertEquals(expected.values.size, actual.values.size)
        expected.values.indices.forEach { assertContentEquals(expected.values[it], actual.values[it]) }
    }

    @Test
    fun roundTripIsLossless() {
        val r = Random(42)
        val frames = (1L..20L).map { ecgFrame(it, 599_000_000_000_000_000L + it * 561_538_411L, r) }
        val acc = RawFrame(
            21, -5, 1, longArrayOf(10, 30, 50, 75), listOf(intArrayOf(-981, 0, 8000, -8000), intArrayOf(1, 2, 3, 4), intArrayOf(Int.MAX_VALUE, Int.MIN_VALUE, 0, -1)),
        )
        val contents = RawStreamCodec.read(file(*(frames + acc).toTypedArray()))
        assertEquals(header, contents.header)
        assertFalse(contents.tornTail)
        assertEquals(21, contents.frames.size)
        (frames + acc).zip(contents.frames).forEach { (e, a) -> assertFrameEquals(e, a) }
    }

    @Test
    fun compactEnoughForHoursOfEcg() {
        val r = Random(7)
        val one = RawStreamCodec.encodeFrame(ecgFrame(1, 0, r))
        val bytesPerSample = one.size / 73.0
        assertTrue(bytesPerSample < 4.5, "ECG costs $bytesPerSample bytes per sample")
    }

    @Test
    fun tornTailIsDroppedAndEarlierFramesSurvive() {
        val r = Random(1)
        val frames = (1L..3L).map { ecgFrame(it, it * 1_000_000_000L, r) }
        val whole = file(*frames.toTypedArray())
        val cut = whole.copyOf(whole.size - 10)
        val contents = RawStreamCodec.read(cut)
        assertTrue(contents.tornTail)
        assertEquals(2, contents.frames.size)
        assertEquals(whole.size - RawStreamCodec.encodeFrame(frames[2]).size, contents.validLength.toInt())
    }

    @Test
    fun corruptedFrameIsDetectedByChecksum() {
        val r = Random(1)
        val frames = (1L..2L).map { ecgFrame(it, it * 1_000_000_000L, r) }
        val bytes = file(*frames.toTypedArray())
        bytes[bytes.size - 5] = (bytes[bytes.size - 5] + 1).toByte()
        val contents = RawStreamCodec.read(bytes)
        assertTrue(contents.tornTail)
        assertEquals(1, contents.frames.size)
    }

    @Test
    fun frameWrittenTwiceAfterRetryIsReadOnce() {
        val r = Random(1)
        val f1 = ecgFrame(1, 0, r)
        val f2 = ecgFrame(2, 1_000_000_000L, r)
        val contents = RawStreamCodec.read(file(f1, f2, f2))
        assertEquals(listOf(1L, 2L), contents.frames.map { it.seq })
        assertFalse(contents.tornTail)
    }

    @Test
    fun visitStreamsEveryFrameIncludingDuplicatesAndStopsAtDamage() {
        val r = Random(3)
        val f1 = ecgFrame(1, 0, r)
        val f2 = ecgFrame(2, 600_000_000L, r)
        val complete = file(f1, f2, f2)
        val bytes = complete + RawStreamCodec.encodeFrame(ecgFrame(3, 1_200_000_000L, r)).copyOf(20)
        var header = emptyMap<String, String>()
        val seen = mutableListOf<Long>()
        val valid = RawStreamCodec.visit(bytes.inputStream(), bytes.size.toLong(), onHeader = { header = it }) { seen += it.seq }
        assertEquals(this.header, header)
        assertEquals(listOf(1L, 2L, 2L), seen)
        assertEquals(complete.size.toLong(), valid)
    }
}
