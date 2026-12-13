package malteish.athlete.inspect

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import malteish.athlete.backup.ArchivePaths
import malteish.athlete.backup.BackupArchiveReader
import malteish.athlete.backup.BackupEncryption
import malteish.athlete.backup.BackupException
import malteish.athlete.backup.Manifest
import malteish.athlete.backup.RowCodec
import malteish.athlete.backup.SqlValue
import malteish.athlete.recording.RawStreamCodec

/** An archive entry as found while unpacking, with its unpacked size and SHA-256. */
class Entry(val path: String, val bytes: Long, val sha256: String, val file: File)

/** One frame of a raw file, reduced to its timing; samples are not kept. */
class FrameInfo(
    val seq: Long,
    val receivedElapsedNs: Long,
    val receivedUtcMs: Long,
    val samples: Int,
    val axes: Int,
    val firstTsNs: Long?,
    val lastTsNs: Long?,
    /** Smallest and largest spacing of the sensor timestamps inside the frame. */
    val minDtNs: Long?,
    val maxDtNs: Long?,
    /** SHA-256 (first 16 hex digits) of the frame's encoded payload, to tell a true retry copy from a conflict. */
    val digest: String,
)

/**
 * A raw file as found while loading: header and counts only. The frames are read again from the unpacked [file]
 * when a session is examined ([frames]), so the frame metadata of only one session is in memory at a time.
 */
class RawFile(
    val path: String,
    val sessionId: String,
    val channel: String,
    val bytes: Long,
    val header: Map<String, String>,
    /** Number of valid frames, duplicates included. */
    val frameCount: Int,
    val firstFrameUtcMs: Long?,
    val validLength: Long,
    /** Set when the header itself is unreadable. */
    val headerError: String?,
    private val file: File,
) {
    /** Every valid frame in file order, duplicates included; read from the unpacked file on each call. */
    fun frames(): List<FrameInfo> {
        if (headerError != null) return emptyList()
        val out = ArrayList<FrameInfo>(frameCount)
        file.inputStream().buffered(1 shl 16).use { Loader.visitFrames(it, validLength, {}) { f -> out += f } }
        return out
    }
}

class LoadedBackup(
    val source: File,
    val encrypted: Boolean,
    /** Null when the strict check of `core/backup` passed, else what it reported. */
    val strictError: BackupException?,
    val manifest: Manifest?,
    val entries: Map<String, Entry>,
    val tables: Map<String, List<Row>>,
    val rawFiles: Map<String, RawFile>,
    /** True when reading stopped early or the manifest is missing: entries never reached are unknown. */
    val damaged: Boolean,
    /** Entries that are known to be missing, cut off or wrong, with the reason. */
    val incomplete: Map<String, String>,
) {
    fun table(name: String): List<Row> = tables[name].orEmpty()

    /**
     * Whether [path] can be trusted completely. An entry that is present and checked is; one that is listed but
     * missing, or failed a check, is not; one that is absent and unlisted is complete-and-empty only when the archive
     * was read to its end (an older schema simply lacks the table), and unknown, so not complete, after damage.
     */
    fun entryComplete(path: String): Boolean = when {
        path in incomplete -> false
        path in entries -> true
        else -> !damaged
    }

    fun tableComplete(name: String): Boolean = entryComplete(ArchivePaths.table(name))

    /** Plain-language list of what could not be recovered, for the report header; empty for an intact archive. */
    fun partialNotes(): List<String> = buildList {
        if (damaged) add("the archive could not be read to its end (or has no manifest): entries after the damage are unknown")
        incomplete.toSortedMap().forEach { (path, why) -> add("$path: $why") }
    }

    private val groups = HashMap<Pair<String, String>, Map<String?, List<Row>>>()

    /** Rows of [table] whose [column] equals [id], in file order. */
    fun rowsOf(table: String, column: String, id: String): List<Row> =
        groups.getOrPut(table to column) { table(table).groupBy { it.str(column) } }[id].orEmpty()
}

class EncryptedBackupException : Exception("encrypted backup")

/**
 * Reads a backup twice: once with the app's own strict reader ([BackupArchiveReader], all checks of
 * docs/formats/backup-format.md), and once tolerantly, so that a damaged archive can still be examined as far as it
 * goes. Everything found on the way is reported to [findings].
 */
object Loader {
    fun load(source: File, passphrase: CharArray?, workDir: File, findings: Findings): LoadedBackup {
        val encrypted = source.inputStream().use { BackupEncryption.isEncrypted(it.readNBytes(BackupEncryption.MAGIC.size)) }
        if (encrypted && passphrase == null) throw EncryptedBackupException()

        val strictError = try {
            source.inputStream().use { BackupArchiveReader.read(it, passphrase) }
            null
        } catch (e: BackupException) {
            if (e.kind == BackupException.Kind.WRONG_PASSPHRASE) throw e
            findings.add(
                Severity.ERROR, Area.ARCHIVE, "ARCHIVE_VERIFY_FAILED", null, null,
                "The app's own backup check rejects this file (${e.kind}: ${e.message}). The app would refuse to restore it.",
                strictCauses(e.kind),
            )
            e
        }

        val entries = LinkedHashMap<String, Entry>()
        var manifestText: String? = null
        val complete = source.inputStream().use { raw ->
            val plain: InputStream = if (encrypted) BackupEncryption.decrypt(BufferedInputStream(raw), passphrase!!) else BufferedInputStream(raw)
            extract(plain, workDir, entries, findings) { manifestText = it }
        }
        val manifest = manifestText?.let { text ->
            try {
                Manifest.decode(text)
            } catch (e: BackupException) {
                findings.add(Severity.ERROR, Area.ARCHIVE, "MANIFEST_UNREADABLE", null, null, "manifest.json cannot be read: ${e.message}")
                null
            }
        }
        if (manifestText == null) {
            findings.add(
                Severity.ERROR, Area.ARCHIVE, "MANIFEST_MISSING", null, null,
                "The archive has no manifest.json; it is written last, so the file is incomplete. Rows are read without type information.",
                listOf("the backup was cut off while copying or writing", "the file is not a full Athlete backup"),
            )
        }
        val incomplete = LinkedHashMap<String, String>()
        manifest?.files?.forEach { l ->
            val e = entries[l.path]
            when {
                e == null -> incomplete[l.path] = "listed in the manifest but not recovered"
                e.bytes != l.bytes || !e.sha256.equals(l.sha256, ignoreCase = true) -> incomplete[l.path] = "size or checksum differs from the manifest"
            }
        }
        manifest?.database?.tables?.forEach { t -> if (t.file !in entries) incomplete.putIfAbsent(t.file, "table ${t.name} not recovered") }
        val tables = loadTables(manifest, entries, findings, incomplete)
        val rawFiles = entries.values.filter { it.path.startsWith("raw/") }.associate { it.path to scanRaw(it, findings) }
        rawFiles.values.filter { it.headerError != null || it.validLength < it.bytes }.forEach { incomplete.putIfAbsent(it.path, "raw file damaged inside") }
        return LoadedBackup(source, encrypted, strictError, manifest, entries, tables, rawFiles, damaged = !complete || manifest == null, incomplete = incomplete)
    }

    private fun strictCauses(kind: BackupException.Kind): List<String> = when (kind) {
        BackupException.Kind.TRUNCATED -> listOf("the file was cut off while copying or while the backup was written (full disk, interrupted transfer)")
        BackupException.Kind.CORRUPT -> listOf("bytes changed after writing (storage or transfer damage)", "entries added or removed by hand", "a writer bug")
        BackupException.Kind.UNSUPPORTED_VERSION -> listOf("written by a newer app version than this tool knows")
        BackupException.Kind.NOT_A_BACKUP -> listOf("not an Athlete backup")
        BackupException.Kind.LIMIT_EXCEEDED -> listOf("the archive exceeds the reader's safety limits")
        else -> emptyList()
    }

    /** Unpacks every entry with a valid name below [workDir]; stops, with a finding, where the archive is damaged. */
    /** Returns false when the archive could not be read to its end. */
    private fun extract(input: InputStream, workDir: File, entries: MutableMap<String, Entry>, findings: Findings, onManifest: (String) -> Unit): Boolean {
        val safe = SafeOutput(workDir)
        var current: String? = null
        var manifestSeen = false
        try {
            ZipInputStream(input).use { zip ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name
                    current = name
                    if (e.isDirectory || !ArchivePaths.isValid(name)) {
                        findings.add(Severity.ERROR, Area.ARCHIVE, "ENTRY_NAME_INVALID", null, null, "Entry with a name the format does not allow: ${name.take(120)}")
                        continue
                    }
                    if (name in entries || (name == Manifest.FILE_NAME && manifestSeen)) {
                        findings.add(Severity.ERROR, Area.ARCHIVE, "ENTRY_DUPLICATE", null, null, "Entry $name appears twice; the first copy is used.")
                        continue
                    }
                    if (name == Manifest.FILE_NAME) {
                        manifestSeen = true
                        onManifest(zip.readAllBytes().toString(Charsets.UTF_8))
                        continue
                    }
                    // Names are already restricted to the format's patterns; the safe resolver also refuses links.
                    val target = safe.resolve(name).toFile()
                    val digest = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    safe.open(name).buffered(1 shl 16).use { out ->
                        while (true) {
                            val n = zip.read(buf)
                            if (n < 0) break
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                            size += n
                        }
                    }
                    entries[name] = Entry(name, size, digest.digest().joinToString("") { "%02x".format(it) }, target)
                    current = null
                }
            }
            return true
        } catch (e: Exception) {
            // IOException from the ZIP layer, BackupException from a damaged or missing encrypted chunk: keep the
            // entries completed before it, so a partial report is still possible.
            if (e !is IOException && e !is BackupException) throw e
            val kind = when (e) {
                is EOFException -> "ends early"
                is ZipException -> "is damaged (${e.message})"
                is BackupException -> "cannot be decrypted further (${e.kind}: ${e.message})"
                else -> "cannot be read further (${e::class.simpleName}: ${e.message})"
            }
            current?.let { entries.remove(it) }
            findings.add(
                Severity.ERROR, Area.ARCHIVE, "ARCHIVE_DAMAGED", null, null,
                "The archive $kind${current?.let { " inside entry $it" } ?: ""}; only the ${entries.size} complete entries before that are examined.",
                listOf("interrupted copy or write", "storage damage", "for an encrypted file: a damaged or missing chunk"),
            )
            return false
        }
    }

    private fun loadTables(manifest: Manifest?, entries: Map<String, Entry>, findings: Findings, incomplete: MutableMap<String, String>): Map<String, List<Row>> {
        val result = LinkedHashMap<String, List<Row>>()
        val described = manifest?.database?.tables.orEmpty().associateBy { it.file }
        for (entry in entries.values.filter { it.path.startsWith("db/") }) {
            val info = described[entry.path]
            val name = info?.name ?: entry.path.removePrefix("db/").removeSuffix(".jsonl")
            val rows = mutableListOf<Row>()
            var bad = 0
            var lineCount = 0L
            var firstBad: String? = null
            entry.file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    if (line.isEmpty()) continue
                    lineCount++
                    val strict = info?.let { t ->
                        try {
                            Row(t.columns.map { it.name }.zip(RowCodec.decode(t.columns, line)).toMap())
                        } catch (e: BackupException) {
                            if (firstBad == null) firstBad = e.message
                            null
                        }
                    }
                    if (strict != null) {
                        rows += strict
                        continue
                    }
                    if (info != null) bad++
                    loose(line)?.let { rows += it }
                }
            }
            if (bad > 0) incomplete.putIfAbsent(entry.path, "$bad rows unreadable")
            if (info != null && info.rows != lineCount) incomplete.putIfAbsent(entry.path, "${info.rows} rows listed, $lineCount present")
            if (bad > 0) {
                findings.add(
                    Severity.ERROR, Area.ARCHIVE, "ROW_UNREADABLE", null, null,
                    "$name: $bad rows do not match the column types in the manifest (first: $firstBad); they were read without type checks.",
                )
            }
            if (info != null && info.rows != lineCount) {
                findings.add(
                    Severity.ERROR, Area.ARCHIVE, "ROW_COUNT_MISMATCH", null, null,
                    "$name: the manifest lists ${info.rows} rows, the file has $lineCount.",
                    listOf("the rows file was changed after the manifest was written", "a writer bug"),
                )
            }
            result[name] = rows
        }
        return result
    }

    private fun loose(line: String): Row? = try {
        Row(
            Json.parseToJsonElement(line).jsonObject.mapValues { (_, v) ->
                when {
                    v is JsonNull -> SqlValue.Null
                    v !is JsonPrimitive -> SqlValue.Text(v.toString())
                    v.isString -> SqlValue.Text(v.content)
                    v.longOrNull != null -> SqlValue.Integer(v.longOrNull!!)
                    v.doubleOrNull != null -> SqlValue.Real(v.doubleOrNull!!)
                    v.booleanOrNull != null -> SqlValue.Integer(if (v.booleanOrNull!!) 1 else 0)
                    else -> SqlValue.Text(v.content)
                }
            },
        )
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Streams a raw file frame by frame ([RawStreamCodec.visit]); decoded samples are never held. */
    fun visitFrames(input: InputStream, byteCount: Long, onHeader: (Map<String, String>) -> Unit, onFrame: (FrameInfo) -> Unit): Long =
        RawStreamCodec.visit(input, byteCount, onHeader) { f ->
            val ts = f.sensorTimestampsNs
            var minDt: Long? = null
            var maxDt: Long? = null
            for (i in 1 until ts.size) {
                val dt = ts[i] - ts[i - 1]
                if (minDt == null || dt < minDt) minDt = dt
                if (maxDt == null || dt > maxDt) maxDt = dt
            }
            // Encoding is deterministic, so re-encoding the decoded frame reproduces its stored payload.
            val digest = MessageDigest.getInstance("SHA-256").digest(RawStreamCodec.encodeFrame(f)).take(8).joinToString("") { "%02x".format(it) }
            onFrame(FrameInfo(f.seq, f.receivedElapsedNs, f.receivedUtcMs, f.sampleCount, f.values.size, ts.firstOrNull(), ts.lastOrNull(), minDt, maxDt, digest))
        }

    /** Validates a raw file and counts its frames; the frame metadata itself is not kept (see [RawFile.frames]). */
    private fun scanRaw(entry: Entry, findings: Findings): RawFile {
        val parts = entry.path.removePrefix("raw/").split('/')
        val sessionId = parts[0]
        val channel = parts[1].removeSuffix(".athraw")
        var frameCount = 0
        var firstUtc: Long? = null
        var lastUtc: Long? = null
        var header = emptyMap<String, String>()
        var headerError: String? = null
        val valid = try {
            entry.file.inputStream().buffered(1 shl 16).use { input ->
                visitFrames(input, entry.bytes, onHeader = { header = it }) { f ->
                    frameCount++
                    if (firstUtc == null) firstUtc = f.receivedUtcMs
                    lastUtc = f.receivedUtcMs
                }
            }
        } catch (e: IllegalArgumentException) {
            headerError = e.message
            0L
        } catch (e: EOFException) {
            headerError = "header incomplete"
            0L
        }
        if (headerError != null) {
            findings.add(
                Severity.ERROR, Area.RAW, "RAW_HEADER_INVALID", sessionId, null,
                "${entry.path}: no valid athraw/1 header ($headerError); none of its frames can be read.",
                listOf("the backup copied a file whose header was never completely written", "damage after writing"),
            )
        } else if (valid < entry.bytes) {
            findings.add(
                Severity.ERROR, Area.RAW, "RAW_DAMAGED_FRAME", sessionId, lastUtc,
                "${entry.path}: ${entry.bytes - valid} bytes after frame $frameCount are not a valid frame. Readers stop there.",
                listOf(
                    "the file on the phone already had its committed length, so backup creation copied it without scanning its frames: damage inside it (a write that stored wrong bytes, storage corruption) is carried into the backup",
                    "backup creation scans only files whose length differs from the committed count; damage after the backup was written (storage, transfer) is also possible",
                    "frames after the damage are invisible to every reader",
                ),
            )
        }
        val headerChannel = header["channel"]
        if (headerChannel != null && headerChannel != channel) {
            findings.add(Severity.WARNING, Area.RAW, "RAW_CHANNEL_MISMATCH", sessionId, null, "${entry.path}: header says channel=$headerChannel.")
        }
        return RawFile(entry.path, sessionId, channel, entry.bytes, header, frameCount, firstUtc, valid, headerError, entry.file)
    }
}
