package malteish.athlete.inspect

import java.io.File
import java.nio.file.Files
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import malteish.athlete.backup.BackupException
import kotlin.math.abs
import malteish.athlete.recording.CorrectionField
import malteish.athlete.recording.Fix
import malteish.athlete.recording.Sport
import malteish.athlete.recording.TrackBuilder
import malteish.athlete.recording.TrackFilterParams
import org.junit.Test

class InspectorTest {
    private val dir: File = Files.createTempDirectory("inspect-test").toFile()

    @AfterTest
    fun cleanUp() {
        SafeOutput.deleteTree(dir)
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
        val out = SafeOutput(File(dir, "out"))
        ReportWriter.writeAll(r, out, csv = true)
        val md = File(dir, "out/report.md").readText()
        assertTrue("cannot prove that the phone never lost data" in md)
        assertTrue("GPS_GAP" in md)
        assertTrue("GPS_GAP" in File(dir, "out/report.json").readText())
        val gps = File(dir, "out/csv/${SyntheticBackup.SESSION}/gps.csv").readLines()
        assertTrue(gps[0].endsWith(",filter_v${TrackVersions.current}"), gps[0])
        assertTrue(gps.size > 500 && gps[1].endsWith(",accepted"), gps.take(2).toString())
        assertTrue(File(dir, "out/csv/${SyntheticBackup.SESSION}/raw_ecg_frames.csv").exists())
    }

    @Test
    fun sessionFilterSelectsOneSession() {
        assertEquals(0, inspect(sessionId = "01900000-0000-7000-8000-00000000ffff").sessions.size)
        assertEquals(1, inspect(sessionId = SyntheticBackup.SESSION).sessions.size)
    }

    // ------------------------------------------------------------ 1. output containment

    @Test
    fun hostileSessionIdStaysInsideTheOutputFolder() {
        val hostile = "../../escaped"
        val r = inspect(Faults(extraSessionId = hostile))
        assertEquals(2, r.sessions.size)
        val root = File(dir, "out")
        ReportWriter.writeAll(r, SafeOutput(root), csv = true)
        assertFalse(File(dir, "escaped").exists())
        assertFalse(File(root, "escaped").exists())
        val folders = File(root, "csv").listFiles()!!.filter { it.isDirectory }.map { it.name }.toSet()
        assertEquals(setOf(SyntheticBackup.SESSION, SafeOutput.safeName(hostile)), folders)
        assertTrue(SafeOutput.safeName(hostile).matches(Regex("id-[0-9a-f]{16}")))
    }

    @Test
    fun symlinksInTheOutputFolderAreNotFollowed() {
        val outside = File(dir, "outside").apply { mkdirs() }
        val root = File(dir, "out").apply { mkdirs() }
        Files.createSymbolicLink(File(root, "csv").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "report.md").toPath(), File(outside, "report.md").toPath())
        val out = SafeOutput(root)
        assertFailsWith<IOException> { out.writeText("report.md", "x") }
        assertFailsWith<IOException> { out.writeText("csv/findings.csv", "x") }
        assertFailsWith<IOException> { out.writeText("../escape.txt", "x") }
        assertEquals(0, outside.listFiles()!!.size)
    }

    @Test
    fun defaultOutputIsInTheRepositoryPrivateFolder() {
        val repo = findRepoRoot()
        assertNotNull(repo, "tests run inside the repository")
        assertTrue(File(repo, "settings.gradle.kts").isFile)
        assertEquals(File(repo, "private/inspect/athlete-backup-20251206-120000"), defaultOutput(File("/x/athlete-backup-20251206-120000.zip"), repo))
        assertEquals(File(repo, "private/inspect/a_b"), defaultOutput(File("/x/a b.zip"), repo))
        assertNull(findRepoRoot(listOf(dir)))
        assertNull(defaultOutput(File("b.zip"), root = null))
        assertTrue(isUnderPrivate(File("/home/u/private/backups/b.zip")))
        assertFalse(isUnderPrivate(File("/home/u/Downloads/b.zip")))
        val o = parse(arrayOf("backups/athlete-backup-20251206-120000.zip", "--csv"))!!
        assertNull(o.out)
        assertTrue(o.csv)
    }

    @Test
    fun passphraseFileIsReadAsCharacters() {
        val f = File(dir, "pass.txt").apply { writeText("synthetic pass\r\nsecond line\n") }
        assertEquals("synthetic pass", String(readPassphrase(f)!!))
        assertNull(readPassphrase(File(dir, "missing.txt")))
    }

    // ------------------------------------------------------------ 2. heart rate and RR

    @Test
    fun pauseIsNotADropoutEvenWithSilenceOnBothSides() {
        val r = inspect(Faults(pauseWithoutHr = true))
        assertTrue("HR_DROPOUT" !in r.codes(Severity.WARNING), r.describe())
        assertEquals(emptySet(), r.codes(Severity.ERROR, Severity.WARNING), r.describe())
    }

    @Test
    fun trailingSilenceBeforeTheStopIsADropout() {
        val r = inspect(Faults(trailingSilence = true))
        val drop = r.findings.single { it.code == "HR_DROPOUT" }
        assertTrue("interval end" in drop.message, drop.message)
    }

    @Test
    fun notificationWithoutRrDoesNotHideTheFollowingRun() {
        val r = inspect(Faults(rrEmptyThenDoubled = true))
        assertTrue("RR_SUM_MISMATCH" in r.codes(Severity.WARNING), r.describe())
    }

    // ------------------------------------------------------------ 3. summary and filter versions

    @Test
    fun olderSummaryIsANoteWithoutDistanceComparison() {
        // A reception gap: filter v1 counts nothing across it, v2 the straight line, so the v1 distance differs.
        val r = inspect(Faults(gpsGap = true, summaryVersion = 1))
        assertTrue("SUMMARY_OLDER_VERSION" in r.codes(Severity.INFO), r.describe())
        assertTrue("SUMMARY_MISMATCH" !in r.codes(Severity.WARNING), r.describe())
        // Figures that do not depend on the replay are still compared.
        val stale = inspect(Faults(summaryVersion = 1, staleSummary = true))
        assertTrue("SUMMARY_MISMATCH" in stale.codes(Severity.WARNING), stale.describe())
        // The GPS check does not read the summary: it uses the current filter whatever the row says.
        val gps = r.sessions.single().stats["gps"] as Map<*, *>
        assertEquals(TrackVersions.current, gps["filterVersion"])
        assertEquals(TrackVersions.current, r.sessions.single().filterVersion)
    }

    @Test
    fun summaryV2IsComparedWithFilterV2() {
        val r = inspect(Faults(summaryVersion = 2, gpsGap = true))
        assertTrue("SUMMARY_NOT_EVALUATED" !in r.codes(Severity.INFO), r.describe())
        assertEquals(2, r.sessions.single().filterVersion)
        assertTrue("SUMMARY_MISMATCH" !in r.codes(Severity.WARNING), r.describe())
        val unknown = inspect(Faults(summaryVersion = 99))
        assertTrue("SUMMARY_NOT_EVALUATED" in unknown.codes(Severity.INFO), unknown.describe())
    }

    /**
     * Parity with the app's replay (SessionSummaries.trackOf): a fix taken before the PAUSE but delivered after it is
     * not in the track, one sharing the PAUSE millisecond and delivered before it is. Rows of both algorithm versions,
     * computed the app's way, must match; a timestamp-only replay would not.
     */
    @Test
    fun lateFixesReplayLikeTheAppForV1AndV2Rows() {
        for (version in 1..2) {
            val r = inspect(Faults(lateFix = true, summaryVersion = version))
            assertTrue("SUMMARY_MISMATCH" !in r.codes(Severity.WARNING), "v$version: " + r.describe())
            assertEquals(version == 1, "SUMMARY_OLDER_VERSION" in r.codes(Severity.INFO), r.describe())
            val data = r.sessions.single().data
            val stored = data.summary!!.double("distance_m")!!
            val timeOnly = TrackBuilder.fromStored(
                Sport.RUNNING, data.fixes.map { it.fix().copy(seq = null) }, data.active, TrackFilterParams(version = version),
            ).summary().distanceM
            assertTrue(abs(timeOnly - stored) > 0.5, "v$version: the fixture must tell a timestamp-only replay apart ($timeOnly vs $stored)")
            val decisions = r.sessions.single().fixDecisions
            val pause = data.events.single { it.type == "PAUSE" }
            val late = decisions.filter { (row, _) -> row.seq > pause.seq && row.utcMs < pause.utcMs }
            assertEquals(listOf("paused", "paused", "paused"), late.map { it.second }, "late fixes are outside every span")
            val atClose = decisions.single { (row, _) -> row.utcMs == pause.utcMs }
            assertEquals("accepted", atClose.second, "the fix in the closing millisecond counts")
        }
    }

    @Test
    fun invalidatedSummaryIsANoteNotAMismatch() {
        val r = inspect(Faults(summaryVersion = 0, summaryDistanceM = 4321.0))
        assertTrue("SUMMARY_INVALIDATED" in r.codes(Severity.INFO), r.describe())
        assertTrue("SUMMARY_MISMATCH" !in r.codes(Severity.WARNING), r.describe())
    }

    @Test
    fun fixlessOutdoorSessionKeepsItsWholeOldRow() {
        // SummaryWriter keeps the entire row, so none of its figures is compared.
        val r = inspect(Faults(noFixes = true, summaryVersion = 1, summaryDistanceM = 1234.5, staleSummary = true))
        assertTrue("SUMMARY_KEPT" in r.codes(Severity.INFO), r.describe())
        assertTrue("SUMMARY_MISMATCH" !in r.codes(Severity.WARNING), r.describe())
        // A distance correction in force replaces the kept figure; the recomputation then uses the correction.
        val kept = SynthCorrection(CorrectionField.RECORDED_DISTANCE_M, "1234.5")
        val corrected = inspect(Faults(noFixes = true, summaryVersion = 2, corrections = listOf(kept, SynthCorrection(CorrectionField.DISTANCE_M, "2000"))))
        assertTrue("SUMMARY_KEPT" !in corrected.codes(Severity.INFO), corrected.describe())
        assertTrue("SUMMARY_MISMATCH" !in corrected.codes(Severity.WARNING), corrected.describe())
        // Revoked: the kept recorded distance is the fallback, as CorrectionLayer.distanceM gives it.
        val revoked = inspect(Faults(noFixes = true, summaryVersion = 2, corrections = listOf(kept, SynthCorrection(CorrectionField.DISTANCE_M, "2000", revoked = true))))
        assertTrue("SUMMARY_MISMATCH" !in revoked.codes(Severity.WARNING), revoked.describe())
        assertEquals(1234.5, revoked.sessions.single().data.summary!!.double("distance_m"))
        // A wrong stored distance without any of these reasons is still a mismatch.
        val wrong = inspect(Faults(summaryVersion = 2, summaryDistanceM = 1.0))
        assertTrue("SUMMARY_MISMATCH" in wrong.codes(Severity.WARNING), wrong.describe())
    }

    // ------------------------------------------------------------ robustness and output writes

    @Test
    fun aFailingCheckStillGivesACompleteReport() {
        val file = SyntheticBackup.write(File(dir, "athlete-backup-test.zip"))
        val work = File(dir, "work-fail").apply { mkdirs() }
        val r = Inspector.inspect(file, null, null, work) { check, _ -> if (check == "time") throw IllegalStateException("injected") }
        val failed = r.findings.single { it.code == "CHECK_FAILED" }
        assertEquals(Severity.ERROR, failed.severity)
        assertTrue("check time" in failed.message && "IllegalStateException" in failed.message && "injected" in failed.message, failed.message)
        val stats = r.sessions.single().stats
        assertTrue(stats["time"].toString().startsWith("failed"), stats["time"].toString())
        // The checks after it still ran, and the report is written.
        assertTrue(stats["gps"] is Map<*, *> && stats["summary"] is Map<*, *>, stats.keys.toString())
        assertEquals(1, r.errors)
        ReportWriter.writeAll(r, SafeOutput(File(dir, "out")), csv = true)
        assertTrue("CHECK_FAILED" in File(dir, "out/report.md").readText())
    }

    @Test
    fun anExistingReportIsReplacedNotWrittenThroughAHardLink() {
        val root = File(dir, "out").apply { mkdirs() }
        val elsewhere = File(dir, "tracked.md").apply { writeText("keep") }
        Files.createLink(File(root, "report.md").toPath(), elsewhere.toPath())
        SafeOutput(root).writeText("report.md", "new")
        assertEquals("keep", elsewhere.readText())
        assertEquals("new", File(root, "report.md").readText())
    }

    @Test
    fun defaultOutputRedirectedByALinkIsRefused() {
        val repo = File(dir, "repo").apply { mkdirs() }
        val tracked = File(repo, "docs").apply { mkdirs() }
        File(repo, "private").mkdirs()
        Files.createSymbolicLink(File(repo, "private/inspect").toPath(), tracked.toPath())
        val backup = SyntheticBackup.write(File(dir, "athlete-backup-test.zip"))
        assertEquals(2, run(Options(backup, null, false, null, null)) { repo })
        assertEquals(0, tracked.listFiles()!!.size)
        // Without the link the default is used.
        Files.delete(File(repo, "private/inspect").toPath())
        assertEquals(0, run(Options(backup, null, false, null, null)) { repo })
        assertTrue(File(repo, "private/inspect/athlete-backup-test/report.md").isFile)
    }

    // ------------------------------------------------------------ 4.–7.

    @Test
    fun duplicateWithDifferentPayloadIsAConflict() {
        val r = inspect(Faults(conflictingDuplicate = true))
        val reuse = r.findings.single { it.code == "SEQ_REUSED" }
        assertTrue("different payloads" in reuse.message, reuse.message)
        assertTrue("RAW_DUPLICATE_FRAME" !in r.codes(Severity.WARNING), r.describe())
    }

    @Test
    fun damagedEncryptedChunkStillGivesAPartialReport() {
        val pass = "synthetic pass".toCharArray()
        val file = SyntheticBackup.write(File(dir, "athlete-backup-test.zip.enc"), passphrase = pass)
        val bytes = file.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x55).toByte()
        val damaged = File(dir, "damaged.zip.enc").apply { writeBytes(bytes) }
        val r = Inspector.inspect(damaged, pass.copyOf(), null, File(dir, "work-dmg").apply { mkdirs() })
        val codes = r.codes(Severity.ERROR)
        assertTrue("ARCHIVE_VERIFY_FAILED" in codes && "ARCHIVE_DAMAGED" in codes, r.describe())
        assertTrue(r.findings.single { it.code == "ARCHIVE_DAMAGED" }.message.contains("decrypted"), r.describe())
        val wrong = assertFailsWith<BackupException> { Inspector.inspect(file, "nope".toCharArray(), null, File(dir, "work-wrong").apply { mkdirs() }) }
        assertEquals(BackupException.Kind.WRONG_PASSPHRASE, wrong.kind)
    }

    /** The copies of the app's row mappings (SessionSummaries.toPoint/toFix, decodeRr) against fixed expectations. */
    @Test
    fun copiedRowMappingsMatchTheApp() {
        // decodeRr: unsigned 16-bit little-endian; 0xFFFF stays 65535, an odd trailing byte is ignored.
        assertContentEquals(intArrayOf(1, 512, 65535), decodeRr(byteArrayOf(1, 0, 0, 2, -1, -1, 9)))
        assertContentEquals(IntArray(0), decodeRr(null))
        // toPoint: valid when bpm > 0 and contact is not reported lost.
        assertTrue(HrRow(1, 0, 0, 60, IntArray(0), null).point().valid)
        assertFalse(HrRow(1, 0, 0, 60, IntArray(0), false).point().valid)
        assertFalse(HrRow(1, 0, 0, 0, IntArray(0), true).point().valid)
        // toFix: (utc, lat, lon, horizontal accuracy, speed, MSL altitude, seq).
        val fix = FixRow(1, 10, 0, 9, 52.0, 13.0, 4.5f, 3f, 40.0, "gps").fix()
        assertEquals(Fix(10, 52.0, 13.0, 4.5f, 3f, 40.0, 1), fix)
    }

    // ------------------------------------------------------------ re-check: output setup and cleanup

    @Test
    fun symlinkedParentOfANewOutputFolderIsResolvedOnceAndReported() {
        val real = File(dir, "real").apply { mkdirs() }
        val link = File(dir, "link")
        Files.createSymbolicLink(link.toPath(), real.toPath())
        val out = SafeOutput(File(link, "new/out"))
        assertEquals(real.toPath().toRealPath().resolve("new/out"), out.root)
        out.writeText("report.md", "x")
        assertTrue(File(real, "new/out/report.md").isFile)
        // A dangling link on the way cannot be resolved and is refused.
        val dangling = File(dir, "dangling")
        Files.createSymbolicLink(dangling.toPath(), File(dir, "nowhere").toPath())
        assertFailsWith<IOException> { SafeOutput(File(dangling, "out")) }
        assertFalse(File(dir, "nowhere").exists())
    }

    @Test
    fun outputFolderThatIsItselfASymlinkIsRefused() {
        val real = File(dir, "real").apply { mkdirs() }
        val link = File(dir, "out")
        Files.createSymbolicLink(link.toPath(), real.toPath())
        assertFailsWith<IOException> { SafeOutput(link) }
        assertEquals(0, real.listFiles()!!.size)
    }

    @Test
    fun cleanupDeletesLinksWithoutFollowingThem() {
        val outside = File(dir, "outside").apply { mkdirs() }
        val keep = File(outside, "keep.txt").apply { writeText("keep") }
        val work = SafeOutput(File(dir, "out")).tempDir(".unpacked-")
        File(work, "db").mkdirs()
        File(work, "db/a.jsonl").writeText("{}")
        Files.createSymbolicLink(File(work, "raw").toPath(), outside.toPath())
        SafeOutput.deleteTree(work)
        assertFalse(work.exists())
        assertTrue(keep.isFile)
    }

    @Test
    fun longPassphraseFileIsNotTruncated() {
        val long = "p".repeat(10_000)
        val f = File(dir, "long.txt").apply { writeText(long + "\n") }
        assertEquals(long, String(readPassphrase(f)!!))
    }

    // ------------------------------------------------------------ re-check: partial archives

    @Test
    fun cutOffSummaryTableIsNotEvaluatedInsteadOfMissing() {
        val file = SyntheticBackup.write(File(dir, "athlete-backup-test.zip"))
        val bytes = file.readBytes()
        val name = "db/session_summary.jsonl".toByteArray()
        val at = (0..bytes.size - name.size).first { i -> name.indices.all { bytes[i + it] == name[it] } }
        val cut = File(dir, "cut.zip").apply { writeBytes(bytes.copyOf(at + name.size + 5)) }
        val r = Inspector.inspect(cut, null, null, File(dir, "work-cut").apply { mkdirs() })
        assertTrue(r.partial.any { "session_summary" in it } || r.partial.any { "unknown" in it }, r.partial.toString())
        val sessionFindings = r.findings.filter { it.subject == SyntheticBackup.SESSION && it.severity != Severity.INFO }
        assertEquals(emptyList(), sessionFindings.map { it.code }, r.describe())
        val stats = r.sessions.single().stats
        assertTrue(stats["summary"].toString().startsWith("not evaluated"), stats["summary"].toString())
        assertTrue(stats["sequence"].toString().startsWith("not evaluated"), stats["sequence"].toString())
        // Tables before the damage are still examined; the GPS check does not read the cut-off summary.
        assertTrue(stats["heartRate"] is Map<*, *>, stats["heartRate"].toString())
        assertEquals(TrackVersions.current, (stats["gps"] as Map<*, *>)["filterVersion"])
        val out = SafeOutput(File(dir, "out"))
        ReportWriter.writeAll(r, out, csv = false)
        assertTrue("PARTIAL REPORT" in File(dir, "out/report.md").readText())
    }

    // ------------------------------------------------------------ re-check: acquisition

    @Test
    fun strapStartingLateIsAcquisitionNotADropout() {
        val r = inspect(Faults(hrLateS = 20, gpsLateS = 100))
        assertEquals(emptySet(), r.codes(Severity.ERROR, Severity.WARNING), r.describe())
        val hr = r.sessions.single().stats["heartRate"] as Map<*, *>
        val acq = (hr["acquisition"] as List<*>).single() as Map<*, *>
        assertEquals("21.0 s", acq["firstValue"])
        val slow = inspect(Faults(hrLateS = 90, gpsLateS = 130))
        assertTrue("HR_ACQUISITION" in slow.codes(Severity.WARNING), slow.describe())
        assertTrue("GPS_ACQUISITION" in slow.codes(Severity.WARNING), slow.describe())
        assertTrue("HR_DROPOUT" !in slow.codes(Severity.WARNING) && "GPS_EDGE_GAP" !in slow.codes(Severity.WARNING, Severity.INFO), slow.describe())
    }
}
