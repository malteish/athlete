package malteish.athlete.inspect

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Test

class InspectorTest {
    private val dir: File = Files.createTempDirectory("inspect-test").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun inspect(faults: Faults = Faults(), sessionId: String? = null): Report {
        val file = SyntheticBackup.write(File(dir, "athlete-backup-test.zip"), faults)
        val work = File(dir, "work-${System.nanoTime()}").apply { mkdirs() }
        return Inspector.inspect(file, null, sessionId, work)
    }

    private fun Report.codes(vararg severities: Severity) = findings.filter { it.severity in severities }.map { it.code }.toSet()

    private fun Report.describe() = findings.joinToString("\n") { "${it.severity} ${it.code} ${it.subject}: ${it.message}" }

    @Test
    fun healthyArchiveHasNoErrorsOrWarnings() {
        val r = inspect()
        assertEquals(emptySet(), r.codes(Severity.ERROR, Severity.WARNING), r.describe())
        assertEquals(1, r.sessions.size)
        assertEquals(1, r.mornings.size)
        assertEquals("passed", r.archive["strictCheck"])
    }

    @Test
    fun sequenceGapIsFound() {
        val r = inspect(Faults(seqGap = true))
        val gap = r.findings.single { it.code == "SEQ_GAP" }
        assertEquals(SyntheticBackup.SESSION, gap.subject)
        assertTrue("5" in gap.message, gap.message)
        assertTrue("SEQ_REUSED" !in r.codes(Severity.ERROR), r.describe())
    }

    @Test
    fun duplicateFrameIsFoundAndCountersAgree() {
        val r = inspect(Faults(duplicateFrame = true))
        assertTrue("RAW_DUPLICATE_FRAME" in r.codes(Severity.WARNING), r.describe())
        assertTrue("SEQ_REUSED" !in r.codes(Severity.ERROR), r.describe())
        assertTrue("RAW_COUNT_MISMATCH" !in r.codes(Severity.WARNING), r.describe())
    }

    @Test
    fun clockJumpAcrossContinuationIsFoundAndSyntheticEventsAreSkipped() {
        val r = inspect(Faults(clockJump = true))
        val jump = r.findings.single { it.code == "CLOCK_JUMP" }
        assertTrue("30.0 s" in jump.message, jump.message)
        // The INTERRUPTED event has elapsed_ns = -1 and must not count as a clock residual.
        assertTrue("CLOCK_RESIDUAL" !in r.codes(Severity.WARNING), r.describe())
        assertTrue("SEQ_GAP" !in r.codes(Severity.WARNING), r.describe())
        assertTrue("SUMMARY_MISMATCH" !in r.codes(Severity.WARNING), r.describe())
        // The ECG gap across the interruption is expected, so only a note.
        assertTrue(r.findings.filter { it.code == "RAW_SAMPLE_GAP" }.all { it.severity == Severity.INFO }, r.describe())
    }

    @Test
    fun gpsGapIsFoundWithStraightLineDistance() {
        val r = inspect(Faults(gpsGap = true))
        val gap = r.findings.single { it.code == "GPS_GAP" }
        assertTrue("1 min 01 s" in gap.message, gap.message)
        assertTrue(" 183." in gap.message || " 182." in gap.message, gap.message)
    }

    @Test
    fun hrDropoutIsFoundWithSensorLost() {
        val r = inspect(Faults(hrDropout = true))
        val drop = r.findings.single { it.code == "HR_DROPOUT" }
        assertTrue(drop.causes.any { "SENSOR_LOST" in it && "link loss" in it }, drop.causes.toString())
        assertTrue("RAW_SAMPLE_GAP" in r.codes(Severity.WARNING), r.describe())
    }

    @Test
    fun encryptedBackupNeedsPassphrase() {
        val pass = "synthetic pass".toCharArray()
        val file = SyntheticBackup.write(File(dir, "athlete-backup-test.zip.enc"), passphrase = pass)
        val work = File(dir, "work-enc").apply { mkdirs() }
        assertFailsWith<EncryptedBackupException> { Inspector.inspect(file, null, null, work) }
        val r = Inspector.inspect(file, pass.copyOf(), null, work)
        assertEquals(emptySet(), r.codes(Severity.ERROR, Severity.WARNING), r.describe())
    }

    @Test
    fun truncatedArchiveIsReportedAndPartlyRead() {
        val file = SyntheticBackup.write(File(dir, "athlete-backup-test.zip"))
        val cut = File(dir, "cut.zip").apply { writeBytes(file.readBytes().copyOf((file.length() * 0.9).toInt())) }
        val r = Inspector.inspect(cut, null, null, File(dir, "work-cut").apply { mkdirs() })
        val codes = r.codes(Severity.ERROR)
        assertTrue("ARCHIVE_VERIFY_FAILED" in codes, r.describe())
        assertTrue("MANIFEST_MISSING" in codes, r.describe())
    }

    @Test
    fun reportFilesAndCsvAreWritten() {
        val r = inspect(Faults(gpsGap = true))
        val out = File(dir, "out")
        ReportWriter.writeAll(r, out, csv = true)
        val md = File(out, "report.md").readText()
        assertTrue("cannot prove that the phone never lost data" in md)
        assertTrue("GPS_GAP" in md)
        assertTrue("GPS_GAP" in File(out, "report.json").readText())
        val gps = File(out, "csv/${SyntheticBackup.SESSION}/gps.csv").readLines()
        assertTrue(gps.size > 500 && gps[1].endsWith(",accepted"), gps.take(2).toString())
        assertTrue(File(out, "csv/${SyntheticBackup.SESSION}/raw_ecg_frames.csv").exists())
    }

    @Test
    fun sessionFilterAndDefaultOutputUnderPrivate() {
        assertEquals(0, inspect(sessionId = "01900000-0000-7000-8000-00000000ffff").sessions.size)
        val o = parse(arrayOf("backups/athlete-backup-20251206-120000.zip", "--csv"))!!
        assertEquals(File("private/inspect/athlete-backup-20251206-120000"), o.out)
        assertTrue(o.csv)
    }
}
