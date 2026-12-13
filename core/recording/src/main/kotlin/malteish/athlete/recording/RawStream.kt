package malteish.athlete.recording

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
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
        var header = emptyMap<String, String>()
        val frames = mutableListOf<RawFrame>()
        val seen = HashSet<Long>()
        val valid = scan(bytes.inputStream(), bytes.size.toLong(), onHeader = {
            header = it.toString(Charsets.UTF_8).lineSequence().filter { line -> line.isNotEmpty() }
                .associate { line -> line.substringBefore('=') to line.substringAfter('=') }
        }) { frame ->
            if (seen.add(frame.seq)) frames += frame
        }
        return Contents(header, frames, valid, valid < bytes.size)
    }

    /** Complete header and frames in the first [byteCount] bytes, without retaining decoded frames. */
    fun validPrefixLength(input: InputStream, byteCount: Long): Long = try {
        scan(input, byteCount)
    } catch (_: IllegalArgumentException) {
        0L // An invalid or incomplete header cannot be copied as an athraw stream.
    } catch (_: EOFException) {
        0L
    }

    /**
     * Streams the first [byteCount] bytes of [input] frame by frame, for files too large to hold decoded: [onHeader]
     * gets the header fields, [onFrame] every valid frame in file order, duplicates included (unlike [read]).
     * Stops at the first torn or damaged frame. Returns the length of the valid prefix; less than [byteCount] means
     * a damaged tail. Throws [IllegalArgumentException] or [EOFException] for a missing or incomplete header.
     */
    fun visit(input: InputStream, byteCount: Long, onHeader: (Map<String, String>) -> Unit = {}, onFrame: (RawFrame) -> Unit): Long =
        scan(input, byteCount, onHeader = { onHeader(parseHeader(it)) }, onFrame = onFrame)

    private fun parseHeader(bytes: ByteArray): Map<String, String> =
        bytes.toString(Charsets.UTF_8).lineSequence().filter { line -> line.isNotEmpty() }
            .associate { line -> line.substringBefore('=') to line.substringAfter('=') }

    private fun scan(
        input: InputStream,
        byteCount: Long,
        onHeader: ((ByteArray) -> Unit)? = null,
        onFrame: (RawFrame) -> Unit = {},
    ): Long {
        val stream = DataInputStream(input)
        val fixedHeaderBytes = MAGIC.size + Int.SIZE_BYTES
        require(byteCount >= fixedHeaderBytes && stream.readNBytes(MAGIC.size).contentEquals(MAGIC)) { "not an athraw/1 file" }
        val headerLength = Integer.reverseBytes(stream.readInt())
        require(headerLength >= 0 && headerLength <= byteCount - fixedHeaderBytes) { "truncated header" }
        if (onHeader == null) {
            stream.skipNBytes(headerLength.toLong())
        } else {
            onHeader(stream.readNBytes(headerLength))
        }

        var valid = fixedHeaderBytes.toLong() + headerLength
        val frameHeaderBytes = 2 * Int.SIZE_BYTES
        while (byteCount - valid >= frameHeaderBytes) {
            val length = Integer.reverseBytes(stream.readInt())
            val crc = Integer.reverseBytes(stream.readInt())
            if (length !in 0..MAX_FRAME_BYTES || length > byteCount - valid - frameHeaderBytes) break
            val payload = stream.readNBytes(length)
            if (payload.size != length || CRC32().apply { update(payload) }.value.toInt() != crc) break
            val frame = try { decodePayload(payload) } catch (_: IllegalArgumentException) { break }
            onFrame(frame)
            valid += frameHeaderBytes + length
        }
        return valid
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
