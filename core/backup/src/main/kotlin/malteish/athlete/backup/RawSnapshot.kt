package malteish.athlete.backup

import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import malteish.athlete.recording.RawStreamCodec

/**
 * The complete raw frames present at snapshot time. A continuation can cut a torn tail and append new frames,
 * so a captured prefix must end before the part of the file that can be rewritten.
 */
class RawSnapshot private constructor(private val lengths: Map<String, Long>) {
    val paths: List<String> = lengths.keys.sorted()

    /**
     * Opens a captured prefix. If a session is deleted during the backup, fail instead of archiving missing bytes.
     */
    fun open(filesDir: File, path: String): InputStream {
        val limit = lengths.getValue(path)
        return Prefix(openRawFile(File(filesDir, path), path), limit, path)
    }

    private class Prefix(private val input: InputStream, private var left: Long, private val path: String) : InputStream() {
        override fun read(): Int {
            if (left == 0L) return -1
            val byte = input.read()
            if (byte < 0) truncated()
            left--
            return byte
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left == 0L) return -1
            val count = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (count < 0) truncated()
            left -= count
            return count
        }

        override fun close() = input.close()
        private fun truncated(): Nothing = throw BackupException(BackupException.Kind.CORRUPT, "raw file shortened: $path")
    }

    companion object {
        /**
         * Call while recording starts are blocked and no recording is active. The journal appends complete frames
         * before committing byte counts. Scan files that differ from that count to retain any complete recovery
         * frames and to exclude a torn tail or header. Only a committed file without a valid header fails, because
         * a restore refuses a database that names a raw file the archive lacks.
         */
        fun capture(filesDir: File, sessionIds: Set<String>, committedLengths: Map<String, Long>): RawSnapshot {
            val lengths = HashMap<String, Long>()
            for (dir in File(filesDir, "raw").listFiles().orEmpty()) {
                if (dir.name !in sessionIds || !dir.isDirectory) continue
                for (file in dir.listFiles().orEmpty()) {
                    if (!file.name.endsWith(".athraw") || !file.isFile) continue
                    val path = "raw/${dir.name}/${file.name}"
                    val size = file.length()
                    val committed = committedLengths[path]
                    // A file shorter than its committed count, or with damage inside it (power loss before the
                    // bytes reached storage, a write that failed half-way), is copied up to its last valid frame:
                    // that is all any reader sees on the device too, and failing would block every later backup.
                    val valid = if (size == committed) size
                        else openRawFile(file, path).buffered().use { RawStreamCodec.validPrefixLength(it, size) }
                    if (valid > 0) lengths[path] = valid
                }
            }
            for (path in committedLengths.keys) {
                if (path !in lengths) throw BackupException(BackupException.Kind.CORRUPT, "raw file missing: $path")
            }
            return RawSnapshot(lengths)
        }

        private fun openRawFile(file: File, path: String): InputStream = try {
            file.inputStream()
        } catch (e: FileNotFoundException) {
            throw BackupException(BackupException.Kind.CORRUPT, "raw file missing: $path", e)
        }
    }
}
