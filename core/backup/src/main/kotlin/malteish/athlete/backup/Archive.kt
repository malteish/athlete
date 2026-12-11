package malteish.athlete.backup

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Limits for reading an archive (spec 4, Wiederherstellung 6: names, number of entries, unpacked size). */
data class ArchiveLimits(
    val maxEntries: Int = 100_000,
    val maxTotalBytes: Long = 32L shl 30,
    val maxManifestBytes: Int = 16 shl 20,
    val maxRowBytes: Int = 16 shl 20,
)

/**
 * Writes a full backup: a ZIP whose entries are the table rows, the raw files and, last, `manifest.json` with the
 * size and SHA-256 of every entry. Optionally wrapped in [BackupEncryption]. Nothing is buffered beyond one entry's
 * copy buffer, so large raw files stream through.
 */
class BackupArchiveWriter(out: OutputStream, passphrase: CharArray? = null, iterations: Int = BackupEncryption.DEFAULT_ITERATIONS) : AutoCloseable {
    private val zip: ZipOutputStream
    private val files = mutableListOf<FileEntry>()
    private val names = mutableSetOf<String>()
    private var finished = false

    init {
        val target = if (passphrase != null) BackupEncryption.encrypt(out, passphrase, iterations) else out
        zip = ZipOutputStream(target.buffered(1 shl 16))
    }

    /** Copies [input] into entry [path] and records its size and checksum. */
    fun add(path: String, input: InputStream) {
        val out = begin(path)
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
            out.write(buf, 0, n)
            total += n
        }
        end(path, total, digest)
    }

    /** Writes entry [path] through [block]; for content produced on the fly, such as table rows. */
    fun write(path: String, block: (OutputStream) -> Unit) {
        val zipOut = begin(path)
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val counting = object : OutputStream() {
            override fun write(b: Int) {
                digest.update(b.toByte())
                zipOut.write(b)
                total++
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                digest.update(b, off, len)
                zipOut.write(b, off, len)
                total += len
            }
        }
        val buffered = counting.buffered(1 shl 16)
        block(buffered)
        buffered.flush()
        end(path, total, digest)
    }

    private fun begin(path: String): OutputStream {
        check(!finished) { "archive finished" }
        require(ArchivePaths.isValid(path) && path != Manifest.FILE_NAME) { "invalid entry name $path" }
        require(names.add(path)) { "duplicate entry $path" }
        zip.putNextEntry(ZipEntry(path))
        return zip
    }

    private fun end(path: String, bytes: Long, digest: MessageDigest) {
        zip.closeEntry()
        files += FileEntry(path, bytes, digest.digest().toHex())
    }

    /** Entries written so far, for building the manifest. */
    fun entries(): List<FileEntry> = files.toList()

    /** Writes the manifest (with [Manifest.files] set to the entries written) and closes the archive. */
    fun finish(manifest: Manifest): Manifest {
        check(!finished) { "archive finished" }
        val complete = manifest.copy(files = files.toList())
        zip.putNextEntry(ZipEntry(Manifest.FILE_NAME))
        zip.write(complete.encode().toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        finished = true
        zip.close()
        return complete
    }

    override fun close() {
        if (!finished) runCatching { zip.close() }
    }
}

object ArchivePaths {
    private val pattern = Regex("""^(manifest\.json|db/[a-z_][a-z0-9_]{0,63}\.jsonl|raw/[0-9a-f-]{36}/[a-z0-9_]{1,32}\.athraw)$""")

    /** Only these names are accepted; anything else (absolute paths, "..", other folders) is refused. */
    fun isValid(path: String): Boolean = pattern.matches(path)

    fun table(name: String) = "db/$name.jsonl"
}

/** What reading an archive found. */
data class ArchiveSummary(val manifest: Manifest, val entryCount: Int, val totalBytes: Long, val encrypted: Boolean)

/**
 * Reads and checks a backup in one pass (spec 4, Wiederherstellung 1): every entry name is checked against
 * [ArchivePaths], sizes against [limits], every entry's size and SHA-256 against the manifest, and the manifest
 * must list exactly the entries present. With [extractTo] the entries are written below that directory; without,
 * nothing is written (verification only, e.g. right after writing a backup or for the preview before restoring).
 *
 * The manifest is the last entry, so a reader learns sizes and checksums only at the end. When [expected] is given
 * (a manifest from an earlier verification pass), each entry is also stopped as soon as it exceeds its listed size.
 */
object BackupArchiveReader {
    fun read(
        input: InputStream,
        passphrase: CharArray?,
        extractTo: File? = null,
        expected: Manifest? = null,
        limits: ArchiveLimits = ArchiveLimits(),
    ): ArchiveSummary {
        val buffered = BufferedInputStream(input, 1 shl 16)
        buffered.mark(16)
        val head = buffered.readNBytes(BackupEncryption.MAGIC.size)
        buffered.reset()
        val encrypted = BackupEncryption.isEncrypted(head)
        if (!encrypted && !(head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte())) {
            // A file shorter than either signature that starts like one is a cut-off backup.
            val zipStart = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4)
            val cut = head.size < BackupEncryption.MAGIC.size &&
                (BackupEncryption.MAGIC.copyOf(head.size).contentEquals(head) || (head.size < 4 && zipStart.copyOf(head.size).contentEquals(head)))
            throw BackupException(if (cut) BackupException.Kind.TRUNCATED else BackupException.Kind.NOT_A_BACKUP, "not a backup file")
        }
        val plain = if (encrypted) {
            BackupEncryption.decrypt(buffered, passphrase ?: throw BackupException(BackupException.Kind.PASSPHRASE_REQUIRED, "encrypted"))
        } else {
            buffered
        }
        try {
            val tail = TailStream(plain)
            ZipInputStream(tail).use { zip ->
                val summary = readZip(zip, extractTo, expected, limits, encrypted)
                // Drain through the final GCM tag and ZIP end record after the last local entry.
                tail.drain()
                if (!tail.endsWithEndOfCentralDirectory()) throw BackupException(BackupException.Kind.TRUNCATED, "archive end missing")
                return summary
            }
        } catch (e: EOFException) {
            throw BackupException(BackupException.Kind.TRUNCATED, "archive ends early", e)
        } catch (e: ZipException) {
            throw BackupException(BackupException.Kind.CORRUPT, "archive damaged: ${e.message}", e)
        }
    }

    private fun readZip(zip: ZipInputStream, extractTo: File?, expected: Manifest?, limits: ArchiveLimits, encrypted: Boolean): ArchiveSummary {
        val seen = LinkedHashMap<String, FileEntry>()
        val expectedByPath = expected?.files?.associateBy { it.path }
        var manifest: Manifest? = null
        var total = 0L
        var count = 0
        val buf = ByteArray(1 shl 16)
        while (true) {
            val entry = zip.nextEntry ?: break
            val name = entry.name
            count++
            if (count > limits.maxEntries) throw BackupException(BackupException.Kind.LIMIT_EXCEEDED, "too many entries")
            if (entry.isDirectory || !ArchivePaths.isValid(name)) throw BackupException(BackupException.Kind.CORRUPT, "unexpected entry name")
            if (name in seen || (name == Manifest.FILE_NAME && manifest != null)) throw BackupException(BackupException.Kind.CORRUPT, "duplicate entry $name")
            if (name == Manifest.FILE_NAME) {
                val bytes = ByteArrayOutputStream()
                var n: Int
                while (zip.read(buf).also { n = it } >= 0) {
                    bytes.write(buf, 0, n)
                    if (bytes.size() > limits.maxManifestBytes) throw BackupException(BackupException.Kind.LIMIT_EXCEEDED, "manifest too large")
                }
                manifest = Manifest.decode(bytes.toString(Charsets.UTF_8))
                checkVersion(manifest)
                continue
            }
            val cap = expectedByPath?.let { m -> (m[name] ?: throw BackupException(BackupException.Kind.CORRUPT, "entry $name not in manifest")).bytes }
            val target = extractTo?.let { File(it, name) }
            target?.parentFile?.mkdirs()
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            val isTable = name.startsWith("db/")
            var rowBytes = 0
            val out = target?.outputStream()?.buffered(1 shl 16)
            try {
                while (true) {
                    val n = zip.read(buf)
                    if (n < 0) break
                    size += n
                    total += n
                    if (total > limits.maxTotalBytes) throw BackupException(BackupException.Kind.LIMIT_EXCEEDED, "unpacked size over limit")
                    if (cap != null && size > cap) throw BackupException(BackupException.Kind.CORRUPT, "entry $name larger than listed")
                    if (isTable) {
                        for (i in 0 until n) {
                            rowBytes = if (buf[i] == '\n'.code.toByte()) 0 else rowBytes + 1
                            if (rowBytes > limits.maxRowBytes) throw BackupException(BackupException.Kind.LIMIT_EXCEEDED, "table row too large")
                        }
                    }
                    digest.update(buf, 0, n)
                    out?.write(buf, 0, n)
                }
                out?.flush()
            } finally {
                out?.close()
            }
            seen[name] = FileEntry(name, size, digest.digest().toHex())
        }
        val m = manifest ?: throw BackupException(BackupException.Kind.TRUNCATED, "manifest missing; the file is incomplete")
        val listed = m.files.associateBy { it.path }
        if (listed.size != m.files.size) throw BackupException(BackupException.Kind.CORRUPT, "manifest lists an entry twice")
        for ((path, found) in seen) {
            val l = listed[path] ?: throw BackupException(BackupException.Kind.CORRUPT, "entry $path not in manifest")
            if (l.bytes != found.bytes || !l.sha256.equals(found.sha256, ignoreCase = true)) {
                throw BackupException(BackupException.Kind.CORRUPT, "entry $path does not match its checksum")
            }
        }
        val missing = listed.keys - seen.keys
        if (missing.isNotEmpty()) throw BackupException(BackupException.Kind.CORRUPT, "${missing.size} entries missing")
        for (t in m.database.tables) {
            if (t.file !in listed) throw BackupException(BackupException.Kind.CORRUPT, "rows of ${t.name} missing")
        }
        if (expected != null && expected != m) throw BackupException(BackupException.Kind.CORRUPT, "manifest changed between checks")
        return ArchiveSummary(m, count, total, encrypted)
    }

    private fun checkVersion(m: Manifest) {
        if (m.format != Manifest.FORMAT) throw BackupException(BackupException.Kind.NOT_A_BACKUP, "format ${m.format}")
        if (m.formatVersion != Manifest.FORMAT_VERSION) throw BackupException(BackupException.Kind.UNSUPPORTED_VERSION, "format version ${m.formatVersion}")
        if (m.codecs["rows"] != RowCodec.CODEC) throw BackupException(BackupException.Kind.UNSUPPORTED_VERSION, "rows codec ${m.codecs["rows"]}")
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/** Passes bytes through and remembers the last ones, to check the ZIP end record. */
private class TailStream(private val input: InputStream) : InputStream() {
    private val tail = ByteArray(EOCD_SIZE)
    private var count = 0L

    override fun read(): Int {
        val b = input.read()
        if (b >= 0) remember(byteArrayOf(b.toByte()), 0, 1)
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = input.read(b, off, len)
        if (n > 0) remember(b, off, n)
        return n
    }

    private fun remember(b: ByteArray, off: Int, len: Int) {
        if (len >= EOCD_SIZE) {
            System.arraycopy(b, off + len - EOCD_SIZE, tail, 0, EOCD_SIZE)
        } else {
            System.arraycopy(tail, len, tail, 0, EOCD_SIZE - len)
            System.arraycopy(b, off, tail, EOCD_SIZE - len, len)
        }
        count += len
    }

    fun drain() {
        val buf = ByteArray(8192)
        while (read(buf) >= 0) Unit
    }

    /** The writer adds no archive comment, so the end-of-central-directory record is the last 22 bytes. */
    fun endsWithEndOfCentralDirectory(): Boolean =
        count >= EOCD_SIZE && tail[0] == 0x50.toByte() && tail[1] == 0x4b.toByte() && tail[2] == 0x05.toByte() && tail[3] == 0x06.toByte()

    companion object {
        const val EOCD_SIZE = 22
    }
}
