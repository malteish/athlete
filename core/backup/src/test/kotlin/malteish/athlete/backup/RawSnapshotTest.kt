package malteish.athlete.backup

import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import malteish.athlete.recording.RawFrame
import malteish.athlete.recording.RawStreamCodec
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class RawSnapshotTest {
    @get:Rule val temp = TemporaryFolder()

    private val session = "0194f7a0-0000-7000-8000-000000000001"
    private val ecg = "raw/$session/ecg.athraw"
    private val acc = "raw/$session/acc.athraw"
    private val header = RawStreamCodec.encodeHeader(mapOf("channel" to "ecg", "codec" to RawStreamCodec.CODEC))

    private fun frame(seq: Long) =
        RawStreamCodec.encodeFrame(RawFrame(seq, seq, seq, longArrayOf(123), listOf(intArrayOf(12))))

    private fun write(path: String, bytes: ByteArray) = File(temp.root, path).apply {
        parentFile.mkdirs()
        writeBytes(bytes)
    }

    private fun capture(vararg committed: Pair<String, Long>) =
        RawSnapshot.capture(temp.root, setOf(session), mapOf(*committed))

    private fun RawSnapshot.copy(path: String) = open(temp.root, path).use { it.readBytes() }

    @Test
    fun framesAndFilesAppendedAfterCaptureAreLeftOut() {
        val before = header + frame(1)
        val file = write(ecg, before)
        val snapshot = capture(ecg to before.size.toLong())

        file.appendBytes(frame(2))
        write(acc, header + frame(3))

        assertEquals(listOf(ecg), snapshot.paths)
        assertContentEquals(before, snapshot.copy(ecg))
        snapshot.open(temp.root, ecg).use { input ->
            assertContentEquals(before.map { it.toInt() and 0xff }, List(before.size) { input.read() })
            assertEquals(-1, input.read())
        }
    }

    @Test
    fun continuationCanReplaceATornTailWithoutChangingTheSnapshot() {
        val committed = header + frame(1)
        val recoveryFrame = frame(2)
        val valid = committed + recoveryFrame
        val file = write(ecg, valid + frame(3).dropLast(2).toByteArray())
        val snapshot = capture(ecg to committed.size.toLong())

        // Resume repairs the tail before appending. The new frame occupies some of the old torn frame's bytes.
        RandomAccessFile(file, "rw").use { it.setLength(valid.size.toLong()) }
        file.appendBytes(frame(4))

        val copied = snapshot.copy(ecg)
        assertContentEquals(valid, copied)
        val decoded = RawStreamCodec.read(copied)
        assertFalse(decoded.tornTail)
        assertEquals(listOf(1L, 2L), decoded.frames.map { it.seq })
    }

    @Test
    fun keepsCompleteRawOnlyDataAndIgnoresIncompleteHeadersAndOtherSessions() {
        val before = header + frame(1)
        write(ecg, before)
        write(acc, header.dropLast(1).toByteArray())
        write("raw/$session/notes.txt", before)
        write("raw/${session}x/ecg.athraw", before)

        val snapshot = capture()

        assertEquals(listOf(ecg), snapshot.paths)
        assertContentEquals(before, snapshot.copy(ecg))
    }

    @Test
    fun rejectsAFailedWriteThatLeavesTheDatabasePointingPastTheValidFrames() {
        val committed = header + frame(1)
        val second = frame(2)
        write(ecg, committed + second.dropLast(2).toByteArray() + frame(3))

        val error = assertFailsWith<BackupException> { capture(ecg to (committed.size + second.size).toLong()) }
        assertEquals(BackupException.Kind.CORRUPT, error.kind)
    }

    @Test
    fun rejectsFilesShortenedOrDeletedAfterCapture() {
        val before = header + frame(1)
        val file = write(ecg, before)
        val snapshot = capture(ecg to before.size.toLong())

        RandomAccessFile(file, "rw").use { it.setLength(before.size.toLong() - 1) }
        assertEquals(BackupException.Kind.CORRUPT, assertFailsWith<BackupException> { snapshot.copy(ecg) }.kind)

        file.delete()
        assertEquals(BackupException.Kind.CORRUPT, assertFailsWith<BackupException> { snapshot.copy(ecg) }.kind)
    }
}
