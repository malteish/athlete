package malteish.athlete.backup

import java.io.File
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.InputStream

/**
 * The raw sensor files as they stood when the database snapshot was taken. Raw files are append-only, so a prefix
 * of the recorded length is exactly the file at that moment: frames a session appends afterwards (one continued
 * or started while the backup copies) are left out, and the raw copy matches the database snapshot.
 */
class RawSnapshot private constructor(private val lengths: Map<String, Long>) {
    /** Relative paths (`raw/<session>/<file>`) of [sessionId]'s files at snapshot time, sorted by name. */
    fun paths(sessionId: String): List<String> = lengths.keys.filter { it.startsWith("raw/$sessionId/") }.sorted()

    fun length(path: String): Long? = lengths[path]

    /**
     * Opens [path] below [filesDir], limited to its length at snapshot time; null when it was not there then.
     * A file that has since become shorter (a torn tail cut back) yields what is left; one deleted since (its
     * session was deleted) yields null, like a file that was never there.
     */
    fun open(filesDir: File, path: String): InputStream? {
        val limit = lengths[path] ?: return null
        val input = try {
            File(filesDir, path).inputStream()
        } catch (_: FileNotFoundException) {
            return null
        }
        return Limited(input, limit)
    }

    private class Limited(input: InputStream, private var left: Long) : FilterInputStream(input) {
        override fun read(): Int {
            if (left <= 0) return -1
            val b = super.read()
            if (b >= 0) left--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = super.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }

        override fun skip(n: Long): Long {
            val s = super.skip(minOf(n, left))
            left -= s
            return s
        }

        override fun available(): Int = minOf(super.available().toLong(), left).toInt()

        override fun markSupported(): Boolean = false
    }

    companion object {
        const val SUFFIX = ".athraw"

        /** Records the length of every raw file under `filesDir/raw/<session>/`. Cheap: no file is read. */
        fun measure(filesDir: File): RawSnapshot {
            val lengths = HashMap<String, Long>()
            File(filesDir, "raw").listFiles()?.filter { it.isDirectory }?.forEach { dir ->
                dir.listFiles()?.filter { it.isFile && it.name.endsWith(SUFFIX) }?.forEach { f ->
                    lengths["raw/${dir.name}/${f.name}"] = f.length()
                }
            }
            return RawSnapshot(lengths)
        }
    }
}
