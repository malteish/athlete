package malteish.athlete.recording

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import javax.inject.Inject
import javax.inject.Singleton
import malteish.athlete.data.RawStreamEntity

/**
 * Per-session raw stream files (spec 5.1: ECG and accelerometer "als eigene Dateien je Einheit"), kept outside
 * the database so it does not grow with high-rate data. Layout: `files/raw/<session id>/<channel>.athraw`.
 * Only the recorder's flusher writes, so methods are not thread-safe among themselves.
 */
@Singleton
class RawStreamStore @Inject constructor(@ApplicationContext context: Context) {
    private val root = File(context.filesDir, "raw")

    private class Open(val stream: FileOutputStream, var frames: Long, var samples: Long, var bytes: Long, val settings: String)

    private val open = mutableMapOf<Pair<String, String>, Open>()

    fun relativePath(sessionId: String, channel: String) = "raw/$sessionId/$channel.athraw"

    private fun file(sessionId: String, channel: String) = File(root, "$sessionId/$channel.athraw")

    /**
     * Appends frames and returns the updated metadata row. Bytes reach the operating system before this returns,
     * so they survive the death of the app process.
     */
    fun append(sessionId: String, channel: String, settings: Map<String, String>, frames: List<RawFrame>): RawStreamEntity {
        val key = sessionId to channel
        val handle = open.getOrPut(key) { openForAppend(sessionId, channel, settings) }
        val bytes = frames.fold(ByteArray(0)) { acc, f -> acc + RawStreamCodec.encodeFrame(f) }
        handle.stream.write(bytes)
        handle.stream.flush()
        handle.frames += frames.size
        handle.samples += frames.sumOf { it.sampleCount.toLong() }
        handle.bytes += bytes.size
        return RawStreamEntity(
            sessionId = sessionId,
            channel = channel,
            fileName = relativePath(sessionId, channel),
            codec = RawStreamCodec.CODEC,
            settings = handle.settings,
            frameCount = handle.frames,
            sampleCount = handle.samples,
            byteCount = handle.bytes,
        )
    }

    /** Opens a file for appending; an existing file (continued session) is first cut back to its last valid frame. */
    private fun openForAppend(sessionId: String, channel: String, settings: Map<String, String>): Open {
        val f = file(sessionId, channel)
        f.parentFile?.mkdirs()
        if (f.exists() && f.length() > 0) {
            val contents = RawStreamCodec.read(f.readBytes())
            if (contents.tornTail) RandomAccessFile(f, "rw").use { it.setLength(contents.validLength) }
            val stored = contents.header.filterKeys { it != "channel" && it != "codec" }
            return Open(
                FileOutputStream(f, true),
                contents.frames.size.toLong(),
                contents.frames.sumOf { it.sampleCount.toLong() },
                contents.validLength,
                stored.entries.joinToString(";") { "${it.key}=${it.value}" },
            )
        }
        val header = RawStreamCodec.encodeHeader(mapOf("channel" to channel, "codec" to RawStreamCodec.CODEC) + settings)
        val stream = FileOutputStream(f, false)
        stream.write(header)
        return Open(stream, 0, 0, header.size.toLong(), settings.entries.joinToString(";") { "${it.key}=${it.value}" })
    }

    /** Closes the files of a session and forces them to storage. */
    fun close(sessionId: String) {
        open.keys.filter { it.first == sessionId }.forEach { key ->
            open.remove(key)?.stream?.let {
                runCatching { it.fd.sync() }
                runCatching { it.close() }
            }
        }
    }

    /** Highest sequence number in any raw file of the session, so a continued session never reuses one. */
    fun maxSeq(sessionId: String): Long =
        File(root, sessionId).listFiles()?.maxOfOrNull { f ->
            runCatching { RawStreamCodec.read(f.readBytes()).frames.maxOfOrNull { it.seq } ?: 0L }.getOrDefault(0L)
        } ?: 0L

    fun read(sessionId: String, channel: String): RawStreamCodec.Contents? =
        file(sessionId, channel).takeIf { it.exists() }?.let { RawStreamCodec.read(it.readBytes()) }

    fun delete(sessionId: String) {
        close(sessionId)
        File(root, sessionId).deleteRecursively()
    }

    fun sessionBytes(sessionId: String): Long = File(root, sessionId).walk().filter { it.isFile }.sumOf { it.length() }

    fun totalBytes(): Long = root.walk().filter { it.isFile }.sumOf { it.length() }
}
