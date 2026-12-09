package malteish.athlete.recording

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * One batch of raw samples exactly as the sensor library delivered it (spec 5.1), plus when it arrived.
 *
 * @property seq session-wide sequence number, shared with the database rows (spec 5.2).
 * @property sensorTimestampsNs the sensor's own timestamp per sample, unchanged.
 * @property values one array per axis (ECG: one, accelerometer: x, y, z), each with one value per sample.
 */
class RawFrame(
    val seq: Long,
    val receivedElapsedNs: Long,
    val receivedUtcMs: Long,
    val sensorTimestampsNs: LongArray,
    val values: List<IntArray>,
) {
    val sampleCount: Int get() = sensorTimestampsNs.size

    init {
        require(values.isNotEmpty() && values.all { it.size == sensorTimestampsNs.size }) { "every axis needs one value per sample" }
    }
}

/**
 * File format "athraw/1" for per-session raw streams (ECG, accelerometer). Documented in
 * `docs/formats/raw-stream-format.md`; this object is the reference implementation.
 *
 * Layout: 8-byte magic `ATHRAW1\n`, u32 little-endian header length, header (UTF-8 `key=value` lines),
 * then frames. Each frame: u32 LE payload length, u32 LE CRC-32 of the payload, payload.
 * Payload (all integers LEB128 varints, signed ones zigzag-encoded):
 * seq, receivedElapsedNs (signed), receivedUtcMs, sampleCount n, axisCount a,
 * timestamps as first value, first difference, then second differences (all signed),
 * then per axis the first value and successive differences (signed).
 *
 * Frames are self-contained and append-only, so a frame cut off by a process death is detected by its length
 * or checksum and dropped on reading; everything before it stays readable.
 */
object RawStreamCodec {
    val MAGIC: ByteArray = "ATHRAW1\n".toByteArray(Charsets.US_ASCII)
    const val CODEC = "athraw/1"
    private const val MAX_FRAME_BYTES = 16 * 1024 * 1024

    fun encodeHeader(fields: Map<String, String>): ByteArray {
        val text = buildString {
            for ((k, v) in fields) {
                require('=' !in k && '\n' !in k && '\n' !in v) { "header keys and values must be single-line" }
                append(k).append('=').append(v).append('\n')
            }
        }.toByteArray(Charsets.UTF_8)
        return MAGIC + le32(text.size) + text
    }

    fun encodeFrame(frame: RawFrame): ByteArray {
        val p = ByteArrayOutputStream(16 + frame.sampleCount * (2 + frame.values.size * 2))
        writeVarint(p, frame.seq)
        writeVarint(p, zigzag(frame.receivedElapsedNs))
        writeVarint(p, frame.receivedUtcMs)
        writeVarint(p, frame.sampleCount.toLong())
        writeVarint(p, frame.values.size.toLong())
        val ts = frame.sensorTimestampsNs
        var prev = 0L
        var prevDelta = 0L
        for (i in ts.indices) {
            when (i) {
                0 -> writeVarint(p, zigzag(ts[0]))
                1 -> { prevDelta = ts[1] - ts[0]; writeVarint(p, zigzag(prevDelta)) }
                else -> {
                    val delta = ts[i] - prev
                    writeVarint(p, zigzag(delta - prevDelta))
                    prevDelta = delta
                }
            }
            prev = ts[i]
        }
        for (axis in frame.values) {
            var last = 0L
            for (v in axis) {
                writeVarint(p, zigzag(v.toLong() - last))
                last = v.toLong()
            }
        }
        val payload = p.toByteArray()
        val crc = CRC32().apply { update(payload) }.value.toInt()
        return le32(payload.size) + le32(crc) + payload
    }

    class Contents(
        val header: Map<String, String>,
        /** Valid frames in file order, duplicates (same seq written twice after a retried save) removed. */
        val frames: List<RawFrame>,
        /** Bytes up to the end of the last valid frame; anything after it is a torn write. */
        val validLength: Long,
        val tornTail: Boolean,
    )

    fun read(bytes: ByteArray): Contents {
        require(bytes.size >= MAGIC.size + 4 && bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) { "not an athraw/1 file" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(MAGIC.size)
        val headerLength = buf.int
        require(headerLength >= 0 && headerLength <= buf.remaining()) { "truncated header" }
        val headerText = String(bytes, buf.position(), headerLength, Charsets.UTF_8)
        buf.position(buf.position() + headerLength)
        val header = headerText.lineSequence().filter { it.isNotEmpty() }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        val frames = mutableListOf<RawFrame>()
        val seen = HashSet<Long>()
        var valid = buf.position().toLong()
        var torn = false
        while (buf.remaining() > 0) {
            if (buf.remaining() < 8) { torn = true; break }
            val length = buf.int
            val crc = buf.int
            if (length < 0 || length > MAX_FRAME_BYTES || length > buf.remaining()) { torn = true; break }
            val payload = ByteArray(length).also { buf.get(it) }
            if (CRC32().apply { update(payload) }.value.toInt() != crc) { torn = true; break }
            val frame = try { decodePayload(payload) } catch (e: IllegalArgumentException) { torn = true; break }
            if (seen.add(frame.seq)) frames += frame
            valid = buf.position().toLong()
        }
        return Contents(header, frames, valid, torn)
    }

    private fun decodePayload(payload: ByteArray): RawFrame {
        val r = Reader(payload)
        val seq = r.varint()
        val elapsed = unzigzag(r.varint())
        val utc = r.varint()
        val n = r.varint().toInt()
        val axes = r.varint().toInt()
        require(n in 0..payload.size && axes in 1..16) { "implausible frame" }
        val ts = LongArray(n)
        var prevDelta = 0L
        for (i in 0 until n) {
            ts[i] = when (i) {
                0 -> unzigzag(r.varint())
                1 -> { prevDelta = unzigzag(r.varint()); ts[0] + prevDelta }
                else -> { prevDelta += unzigzag(r.varint()); ts[i - 1] + prevDelta }
            }
        }
        val values = List(axes) {
            val a = IntArray(n)
            var last = 0L
            for (i in 0 until n) {
                last += unzigzag(r.varint())
                a[i] = last.toInt()
            }
            a
        }
        require(r.atEnd()) { "trailing bytes in frame" }
        return RawFrame(seq, elapsed, utc, ts, values)
    }

    private class Reader(private val bytes: ByteArray) {
        private var pos = 0
        fun atEnd() = pos == bytes.size
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(pos < bytes.size && shift < 64) { "bad varint" }
                val b = bytes[pos++].toInt()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun zigzag(v: Long): Long = (v shl 1) xor (v shr 63)
    private fun unzigzag(v: Long): Long = (v ushr 1) xor -(v and 1)
    private fun le32(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
}
