package malteish.athlete.backup

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RawSnapshotTest {
    private val session = "0194f7a0-0000-7000-8000-000000000001"

    private fun filesDir(): File = Files.createTempDirectory("raw-snapshot").toFile().also { it.deleteOnExit() }

    private fun write(dir: File, path: String, bytes: ByteArray) = File(dir, path).apply { parentFile.mkdirs(); writeBytes(bytes) }

    @Test
    fun framesAppendedAfterTheSnapshotAreLeftOut() {
        val dir = filesDir()
        val before = Random(1).nextBytes(200_000)
        val f = write(dir, "raw/$session/ecg.athraw", before)
        val snap = RawSnapshot.measure(dir)

        // A session continued after the snapshot appends more frames while the backup copies.
        f.appendBytes(Random(2).nextBytes(50_000))

        val copied = snap.open(dir, "raw/$session/ecg.athraw")!!.use { it.readBytes() }
        assertContentEquals(before, copied)
    }

    @Test
    fun filesCreatedAfterTheSnapshotAreNotCopied() {
        val dir = filesDir()
        write(dir, "raw/$session/ecg.athraw", ByteArray(10) { 1 })
        val snap = RawSnapshot.measure(dir)
        write(dir, "raw/$session/acc.athraw", ByteArray(10) { 2 })
        write(dir, "raw/other/ecg.athraw", ByteArray(10) { 3 })

        assertEquals(listOf("raw/$session/ecg.athraw"), snap.paths(session))
        assertEquals(emptyList(), snap.paths("other"))
        assertNull(snap.open(dir, "raw/$session/acc.athraw"))
    }

    @Test
    fun onlyRawFilesOfTheSessionAreListedInNameOrder() {
        val dir = filesDir()
        write(dir, "raw/$session/ecg.athraw", ByteArray(3))
        write(dir, "raw/$session/acc.athraw", ByteArray(4))
        write(dir, "raw/$session/notes.txt", ByteArray(5))
        write(dir, "raw/${session}x/ecg.athraw", ByteArray(6))
        val snap = RawSnapshot.measure(dir)

        assertEquals(listOf("raw/$session/acc.athraw", "raw/$session/ecg.athraw"), snap.paths(session))
        assertEquals(4L, snap.length("raw/$session/acc.athraw"))
    }

    @Test
    fun aFileCutBackOrDeletedSinceYieldsWhatIsLeft() {
        val dir = filesDir()
        val bytes = Random(3).nextBytes(1_000)
        val f = write(dir, "raw/$session/ecg.athraw", bytes)
        write(dir, "raw/$session/acc.athraw", bytes)
        val snap = RawSnapshot.measure(dir)

        RandomAccessFile(f, "rw").use { it.setLength(600) }
        assertContentEquals(bytes.copyOf(600), snap.open(dir, "raw/$session/ecg.athraw")!!.use { it.readBytes() })

        File(dir, "raw/$session/acc.athraw").delete()
        assertNull(snap.open(dir, "raw/$session/acc.athraw"))
    }

    @Test
    fun smallReadsStopAtTheLimit() {
        val dir = filesDir()
        val f = write(dir, "raw/$session/ecg.athraw", byteArrayOf(1, 2, 3))
        val snap = RawSnapshot.measure(dir)
        f.appendBytes(byteArrayOf(4, 5))
        snap.open(dir, "raw/$session/ecg.athraw")!!.use { input ->
            assertEquals(listOf(1, 2, 3, -1), List(4) { input.read() })
        }
    }
}
