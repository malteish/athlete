package malteish.athlete.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BackupFormatTest {
    /** Few iterations keep the tests fast; the format stores the count, so reading does not care. */
    private val fast = 1_000
    private val pass = "correct horse".toCharArray()

    private fun manifest(tables: List<TableInfo> = emptyList()) = Manifest(
        createdUtcMs = 1_765_000_000_000,
        app = AppInfo("malteish.athlete", "1.0.0", 1),
        database = DatabaseInfo(4, tables),
        codecs = mapOf("rows" to RowCodec.CODEC, "raw" to "athraw/1"),
        files = emptyList(),
    )

    private val rawBytes = Random(7).nextBytes(300_000)
    private val sessionId = "0194f7a0-0000-7000-8000-000000000001"

    private fun backup(passphrase: CharArray?): ByteArray {
        val out = ByteArrayOutputStream()
        val table = TableInfo("session", "CREATE TABLE session (id TEXT)", emptyList(), listOf(ColumnInfo("id", "TEXT")), 1, ArchivePaths.table("session"))
        BackupArchiveWriter(out, passphrase, fast).use { w ->
            w.write(table.file) { it.write((RowCodec.encode(table.columns, listOf(SqlValue.Text(sessionId))) + "\n").toByteArray()) }
            w.add("raw/$sessionId/ecg.athraw", ByteArrayInputStream(rawBytes))
            w.finish(manifest(listOf(table)))
        }
        return out.toByteArray()
    }

    private fun read(bytes: ByteArray, passphrase: CharArray? = null) = BackupArchiveReader.read(ByteArrayInputStream(bytes), passphrase)

    private fun kind(block: () -> Unit): BackupException.Kind = assertFailsWith<BackupException> { block() }.kind

    @Test
    fun plainRoundTripExtractsIdenticalFiles() {
        val dir = Files.createTempDirectory("restore").toFile()
        try {
            val s = BackupArchiveReader.read(ByteArrayInputStream(backup(null)), null, extractTo = dir)
            assertEquals(2, s.manifest.files.size)
            assertContentEquals(rawBytes, dir.resolve("raw/$sessionId/ecg.athraw").readBytes())
            assertEquals(false, s.encrypted)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun encryptedRoundTrip() {
        val bytes = backup(pass)
        assertTrue(BackupEncryption.isEncrypted(bytes))
        val s = read(bytes, pass)
        assertTrue(s.encrypted)
        assertEquals(rawBytes.size.toLong(), s.manifest.files.single { it.path.endsWith(".athraw") }.bytes)
    }

    @Test
    fun wrongOrMissingPassphrase() {
        val bytes = backup(pass)
        assertEquals(BackupException.Kind.WRONG_PASSPHRASE, kind { read(bytes, "wrong".toCharArray()) })
        assertEquals(BackupException.Kind.PASSPHRASE_REQUIRED, kind { read(bytes, null) })
    }

    @Test
    fun truncatedFilesAreRejectedAtEveryCut() {
        for (passphrase in listOf(null, pass)) {
            val bytes = backup(passphrase)
            // Cuts inside the header, inside a chunk, at a chunk boundary and just before the end.
            val cuts = listOf(0, 5, 40, 1_000, 65_536 + 61, 65_536 + 16 + 61, bytes.size / 2, bytes.size - 30, bytes.size - 1)
            for (cut in cuts.filter { it < bytes.size }) {
                val k = kind { read(bytes.copyOf(cut), passphrase) }
                assertTrue(k == BackupException.Kind.TRUNCATED || k == BackupException.Kind.CORRUPT, "cut $cut gave $k")
            }
        }
    }

    @Test
    fun encryptedCutAtChunkBoundaryIsTruncated() {
        val bytes = backup(pass)
        val header = BackupEncryption.MAGIC.size + 1 + 4 + 1 + BackupEncryption.SALT_SIZE + 4 + BackupEncryption.KEY_CHECK_SIZE
        val oneChunk = header + BackupEncryption.CHUNK_SIZE + 16
        assertTrue(bytes.size > oneChunk)
        assertEquals(BackupException.Kind.TRUNCATED, kind { read(bytes.copyOf(oneChunk), pass) })
    }

    @Test
    fun flippedByteIsDetected() {
        for (passphrase in listOf(null, pass)) {
            val bytes = backup(passphrase)
            val i = bytes.size / 3
            bytes[i] = (bytes[i].toInt() xor 0x40).toByte()
            val k = kind { read(bytes, passphrase) }
            assertTrue(k == BackupException.Kind.CORRUPT || k == BackupException.Kind.TRUNCATED, "got $k")
        }
    }

    @Test
    fun notABackup() {
        assertEquals(BackupException.Kind.NOT_A_BACKUP, kind { read("hello world".toByteArray()) })
        assertEquals(BackupException.Kind.TRUNCATED, kind { read(ByteArray(0)) })
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, data) ->
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun hostileNamesAreRefused() {
        listOf("../evil", "/etc/passwd", "raw/../../x.athraw", "db/Session.jsonl", "other.txt", "raw/x/ecg.athraw").forEach { name ->
            assertEquals(BackupException.Kind.CORRUPT, kind { read(zipOf(name to byteArrayOf(1))) }, name)
        }
    }

    @Test
    fun unlistedOrMismatchingEntriesAreRefused() {
        val m = manifest().copy(files = listOf(FileEntry("db/a.jsonl", 1, "00")))
        val bytes = zipOf("db/a.jsonl" to byteArrayOf(1), Manifest.FILE_NAME to m.encode().toByteArray())
        assertEquals(BackupException.Kind.CORRUPT, kind { read(bytes) })
        val unlisted = zipOf("db/a.jsonl" to byteArrayOf(1), Manifest.FILE_NAME to manifest().encode().toByteArray())
        assertEquals(BackupException.Kind.CORRUPT, kind { read(unlisted) })
    }

    @Test
    fun missingManifestMeansIncomplete() {
        assertEquals(BackupException.Kind.TRUNCATED, kind { read(zipOf("db/a.jsonl" to byteArrayOf(1))) })
    }

    @Test
    fun newerFormatVersionIsRefused() {
        val m = manifest().copy(formatVersion = 2)
        assertEquals(BackupException.Kind.UNSUPPORTED_VERSION, kind { read(zipOf(Manifest.FILE_NAME to m.encode().toByteArray())) })
    }

    @Test
    fun limitsOnCountAndSize() {
        val many = zipOf(*(0 until 20).map { "db/t$it.jsonl" to byteArrayOf(1) }.toTypedArray())
        assertEquals(
            BackupException.Kind.LIMIT_EXCEEDED,
            kind { BackupArchiveReader.read(ByteArrayInputStream(many), null, limits = ArchiveLimits(maxEntries = 10)) },
        )
        // A highly compressible entry: small on disk, large unpacked.
        val bomb = zipOf("db/a.jsonl" to ByteArray(5_000_000))
        assertTrue(bomb.size < 100_000)
        assertEquals(
            BackupException.Kind.LIMIT_EXCEEDED,
            kind { BackupArchiveReader.read(ByteArrayInputStream(bomb), null, limits = ArchiveLimits(maxTotalBytes = 1_000_000)) },
        )
    }

    @Test
    fun extractStopsAtListedSize() {
        val bytes = backup(null)
        val first = read(bytes).manifest
        val shrunk = first.copy(files = first.files.map { if (it.path.endsWith(".athraw")) it.copy(bytes = 10) else it })
        val dir = Files.createTempDirectory("restore").toFile()
        try {
            assertEquals(BackupException.Kind.CORRUPT, kind { BackupArchiveReader.read(ByteArrayInputStream(bytes), null, dir, expected = shrunk) })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun stagingRequiresTheSameManifestMetadata() {
        val bytes = backup(null)
        val preview = read(bytes).manifest.copy(createdUtcMs = 10)
        assertEquals(BackupException.Kind.CORRUPT, kind {
            BackupArchiveReader.read(ByteArrayInputStream(bytes), null, expected = preview)
        })
    }

    @Test
    fun rowLimitAppliesAcrossReadBuffers() {
        val largeRow = ByteArray(100_000) { 'x'.code.toByte() }
        val bytes = zipOf("db/a.jsonl" to largeRow)
        assertEquals(BackupException.Kind.LIMIT_EXCEEDED, kind {
            BackupArchiveReader.read(ByteArrayInputStream(bytes), null, limits = ArchiveLimits(maxRowBytes = 90_000))
        })
    }

    @Test
    fun encryptionOfEmptyAndChunkMultiples() {
        for (size in listOf(0, 1, BackupEncryption.CHUNK_SIZE, 2 * BackupEncryption.CHUNK_SIZE, 2 * BackupEncryption.CHUNK_SIZE + 5)) {
            val data = Random(size).nextBytes(size)
            val out = ByteArrayOutputStream()
            BackupEncryption.encrypt(out, pass, fast).use { it.write(data) }
            val back = BackupEncryption.decrypt(ByteArrayInputStream(out.toByteArray()), pass).readBytes()
            assertContentEquals(data, back, "size $size")
            // Dropping the whole last chunk must not look like a complete file.
            if (size >= BackupEncryption.CHUNK_SIZE) {
                val cut = out.toByteArray().copyOf(out.size() - (size % BackupEncryption.CHUNK_SIZE).let { if (it == 0) BackupEncryption.CHUNK_SIZE else it } - 16)
                assertFailsWith<BackupException> { BackupEncryption.decrypt(ByteArrayInputStream(cut), pass).readBytes() }
            }
        }
    }

    @Test
    fun decryptsPythonFixtureWithUtf8Passphrase() {
        // Generated with Python hashlib, hmac and cryptography, salt bytes 0 through 15.
        val fixture = ("415448454e43310a01000003e810000102030405060708090a0b0c0d0e0f00010000" +
            "b01e39da8ca8a56dde2d7a88b7be3afbcf1682fffc91f6140f845fcd028e444bfd45c0b35e48e7ea6c914768e1a7da8e683de1aef9c8e6").hexToByteArray()
        val plain = BackupEncryption.decrypt(ByteArrayInputStream(fixture), "Athlete 🏃 é".toCharArray()).use { it.readBytes() }
        assertContentEquals("short encrypted fixture".encodeToByteArray(), plain)
    }

    @Test
    fun chunksAuthenticateTheirPositionAndBackup() {
        val first = backup(pass)
        val other = backup(pass)
        val headerSize = 34 + BackupEncryption.SALT_SIZE
        val sealedSize = BackupEncryption.CHUNK_SIZE + 16
        val reordered = first.copyOf().apply {
            first.copyInto(this, headerSize, headerSize + sealedSize, headerSize + 2 * sealedSize)
            first.copyInto(this, headerSize + sealedSize, headerSize, headerSize + sealedSize)
        }
        val swapped = first.copyOf().apply { other.copyInto(this, headerSize, headerSize, headerSize + sealedSize) }
        for (invalid in listOf(reordered, swapped)) {
            assertEquals(BackupException.Kind.CORRUPT, kind { read(invalid, pass) })
        }
    }

    @Test
    fun rowCodecRoundTrip() {
        val cols = listOf(ColumnInfo("a", "INTEGER"), ColumnInfo("b", "REAL"), ColumnInfo("c", "TEXT"), ColumnInfo("d", "BLOB"), ColumnInfo("e", "TEXT"))
        val values = listOf(SqlValue.Integer(Long.MIN_VALUE), SqlValue.Real(0.1 + 0.2), SqlValue.Text("Ä \"q\"\n"), SqlValue.Blob(byteArrayOf(0, -1, 4)), SqlValue.Null)
        assertEquals(values, RowCodec.decode(cols, RowCodec.encode(cols, values)))
        assertEquals(BackupException.Kind.CORRUPT, kind { RowCodec.decode(cols.take(2), """{"a":1}""") })
        assertEquals(BackupException.Kind.CORRUPT, kind { RowCodec.decode(listOf(ColumnInfo("a", "INTEGER")), """{"a":"x"}""") })
        // Numbers must be JSON numbers: a number written as text is refused, as is a fraction in an INTEGER column.
        assertEquals(BackupException.Kind.CORRUPT, kind { RowCodec.decode(listOf(ColumnInfo("a", "INTEGER")), """{"a":"3"}""") })
        assertEquals(BackupException.Kind.CORRUPT, kind { RowCodec.decode(listOf(ColumnInfo("a", "INTEGER")), """{"a":2.5}""") })
        assertEquals(BackupException.Kind.CORRUPT, kind { RowCodec.decode(listOf(ColumnInfo("a", "REAL")), """{"a":"2.5"}""") })
        assertEquals(listOf<SqlValue>(SqlValue.Real(2.0)), RowCodec.decode(listOf(ColumnInfo("a", "REAL")), """{"a":2}"""))
    }

    @Test
    fun anIntegerMustBeWrittenAsOneAndIsNeverRounded() {
        val int = listOf(ColumnInfo("a", "INTEGER"))
        val real = listOf(ColumnInfo("a", "REAL"))
        // 5.0000000000000001 written with an exponent: not a whole number, so not the integer 5.
        for (token in listOf("50000000000000001e-16", "5.0", "5e0", "5E0", "5.0000000000000001", "-0.0")) {
            assertEquals(BackupException.Kind.CORRUPT, kind { RowCodec.decode(int, """{"a":$token}""") }, token)
        }
        assertEquals(listOf<SqlValue>(SqlValue.Integer(5)), RowCodec.decode(int, """{"a":5}"""))
        assertEquals(listOf<SqlValue>(SqlValue.Integer(-12)), RowCodec.decode(int, """{"a":-12}"""))
        assertEquals(listOf<SqlValue>(SqlValue.Integer(Long.MAX_VALUE)), RowCodec.decode(int, """{"a":${Long.MAX_VALUE}}"""))
        assertEquals(BackupException.Kind.CORRUPT, kind { RowCodec.decode(int, """{"a":9223372036854775808}""") }, "beyond Long")
        // A real keeps accepting both forms, as released versions wrote them (an integral real as 2).
        assertEquals(listOf<SqlValue>(SqlValue.Real(2.0)), RowCodec.decode(real, """{"a":2}"""))
        assertEquals(listOf<SqlValue>(SqlValue.Real(2.5)), RowCodec.decode(real, """{"a":2.5}"""))
        assertEquals(listOf<SqlValue>(SqlValue.Real(5.0)), RowCodec.decode(real, """{"a":50000000000000001e-16}"""))
        // Every integer and real the writer encodes reads back as itself.
        for (v in listOf(0L, -1L, 5L, Long.MIN_VALUE, Long.MAX_VALUE)) {
            assertEquals(listOf<SqlValue>(SqlValue.Integer(v)), RowCodec.decode(int, RowCodec.encode(int, listOf(SqlValue.Integer(v)))))
        }
        for (v in listOf(0.0, 2.0, -3.5, 1e-7, 1.0E20, Double.MAX_VALUE)) {
            assertEquals(listOf<SqlValue>(SqlValue.Real(v)), RowCodec.decode(real, RowCodec.encode(real, listOf(SqlValue.Real(v)))))
        }
        // Without a declared type (NUMERIC affinity): a whole-number token is an integer, any other number a real.
        val numeric = listOf(ColumnInfo("a", "NUMERIC"))
        assertEquals(listOf<SqlValue>(SqlValue.Integer(7)), RowCodec.decode(numeric, """{"a":7}"""))
        assertEquals(listOf<SqlValue>(SqlValue.Real(7.0)), RowCodec.decode(numeric, """{"a":70000000000000001e-16}"""))
    }

    @Test
    fun nonceLayout() {
        val n = BackupEncryption.nonce(258, final = true)
        assertEquals(12, n.size)
        assertEquals(1, n[11].toInt())
        assertEquals(1, n[9].toInt())
        assertEquals(2, n[10].toInt())
    }
}
