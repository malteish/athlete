package malteish.athlete.backup

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Test

class RestoreSwitchTest {
    private val base: File = Files.createTempDirectory("switch").toFile()
    private val files = File(base, "files").apply { mkdirs() }
    private val cache = File(base, "cache").apply { mkdirs() }
    private val db = File(base, "databases/athlete.db")

    @After
    fun cleanUp() {
        base.deleteRecursively()
    }

    private fun current() {
        db.parentFile.mkdirs()
        db.writeText("old db")
        File(db.path + "-wal").writeText("old wal")
        File(files, "raw/a/ecg.athraw").apply { parentFile.mkdirs() }.writeText("old raw")
    }

    private fun staged(ready: Boolean) {
        val staged = File(files, "restore/staged")
        File(staged, "athlete.db").apply { parentFile.mkdirs() }.writeText("new db")
        File(staged, "archive/raw/b/ecg.athraw").apply { parentFile.mkdirs() }.writeText("new raw")
        if (ready) File(staged, "READY").writeText("1")
    }

    @Test
    fun pendingWhileStagedUntilSwitchedIn() {
        current()
        assertFalse(RestoreSwitch.pending(files))
        staged(ready = false)
        assertTrue(RestoreSwitch.pending(files), "staging in progress blocks recording")
        File(files, "restore/staged/READY").writeText("1")
        assertTrue(RestoreSwitch.pending(files))
        assertTrue(RestoreSwitch.apply(files, db, cache))
        assertFalse(RestoreSwitch.pending(files))
    }

    @Test
    fun readyRestoreReplacesDatabaseAndRawFiles() {
        current()
        staged(ready = true)
        assertTrue(RestoreSwitch.apply(files, db, cache))
        assertEquals("new db", db.readText())
        assertFalse(File(db.path + "-wal").exists(), "old WAL must not be replayed onto the restored database")
        assertEquals("new raw", File(files, "raw/b/ecg.athraw").readText())
        assertFalse(File(files, "raw/a").exists())
        assertFalse(File(files, "restore").exists())
    }

    @Test
    fun aFailingPrepareStepKeepsTheCurrentData() {
        current()
        staged(ready = true)
        assertFalse(RestoreSwitch.apply(files, db, cache, prepare = { _, _, _ -> error("cannot read setting") }))
        assertEquals("old db", db.readText())
        assertEquals("old raw", File(files, "raw/a/ecg.athraw").readText())
        assertTrue(RestoreSwitch.takeSwitchFailure(files))
    }

    @Test
    fun unfinishedStagingIsDiscardedAndDataStay() {
        current()
        staged(ready = false)
        assertFalse(RestoreSwitch.apply(files, db, cache))
        assertEquals("old db", db.readText())
        assertEquals("old raw", File(files, "raw/a/ecg.athraw").readText())
        assertFalse(File(files, "restore").exists())
    }

    @Test
    fun switchInterruptedAfterMovingOldDataIsCompleted() {
        current()
        staged(ready = true)
        // Simulate a process death right after step 1.
        val previous = File(files, "restore/previous").apply { mkdirs() }
        db.renameTo(File(previous, "athlete.db"))
        File(db.path + "-wal").renameTo(File(previous, "athlete.db-wal"))
        File(files, "raw").renameTo(File(previous, "raw"))
        assertTrue(RestoreSwitch.apply(files, db, cache))
        assertEquals("new db", db.readText())
        assertEquals("new raw", File(files, "raw/b/ecg.athraw").readText())
    }

    @Test
    fun switchInterruptedAfterMovingDatabaseIsCompleted() {
        current()
        staged(ready = true)
        val staged = File(files, "restore/staged")
        val previous = File(files, "restore/previous").apply { mkdirs() }
        db.renameTo(File(previous, "athlete.db"))
        File(db.path + "-wal").renameTo(File(previous, "athlete.db-wal"))
        File(files, "raw").renameTo(File(previous, "raw"))
        File(staged, "athlete.db").renameTo(db)
        assertTrue(RestoreSwitch.apply(files, db, cache))
        assertEquals("new db", db.readText())
        assertEquals("new raw", File(files, "raw/b/ecg.athraw").readText())
    }

    @Test
    fun aRollbackThatCannotMoveTheOriginalDatabaseBackResumesOnTheNextStart() {
        current()
        staged(ready = true)
        val savedDb = File(files, "restore/previous/athlete.db")
        val stagedDb = File(files, "restore/staged/athlete.db")

        assertFailsWith<IOException> {
            RestoreSwitch.apply(files, db, cache, rename = { source, target ->
                source != stagedDb && source != savedDb && source.renameTo(target)
            })
        }
        assertTrue(RestoreSwitch.pending(files))
        assertFalse(db.exists())
        assertEquals("old db", savedDb.readText())
        assertEquals("old wal", File(savedDb.path + "-wal").readText())
        assertEquals("old raw", File(files, "restore/previous/raw/a/ecg.athraw").readText())
        assertEquals("new db", stagedDb.readText())
        assertFalse(RestoreSwitch.takeSwitchFailure(files))

        assertFalse(RestoreSwitch.apply(files, db, cache))
        assertEquals("old db", db.readText())
        assertEquals("old wal", File(db.path + "-wal").readText())
        assertEquals("old raw", File(files, "raw/a/ecg.athraw").readText())
        assertTrue(RestoreSwitch.takeSwitchFailure(files))
        assertFalse(RestoreSwitch.pending(files))
    }

    @Test
    fun aResumedSwitchCanRollBackAfterSomeNewFilesAreAlreadyInstalled() {
        current()
        staged(ready = true)
        val previous = File(files, "restore/previous").apply { mkdirs() }
        assertTrue(db.renameTo(File(previous, "athlete.db")))
        assertTrue(File(db.path + "-wal").renameTo(File(previous, "athlete.db-wal")))
        assertTrue(File(files, "raw").renameTo(File(previous, "raw")))
        val stagedDb = File(files, "restore/staged/athlete.db")
        assertTrue(stagedDb.renameTo(db))
        val stagedRaw = File(files, "restore/staged/archive/raw")

        assertFalse(RestoreSwitch.apply(files, db, cache, rename = { source, target ->
            source != stagedRaw && source.renameTo(target)
        }))
        assertEquals("old db", db.readText())
        assertEquals("old wal", File(db.path + "-wal").readText())
        assertEquals("old raw", File(files, "raw/a/ecg.athraw").readText())
        assertTrue(RestoreSwitch.takeSwitchFailure(files))
    }

    @Test
    fun aFailedRollbackResumesAfterMovingNewRawFilesBackToStaging() {
        current()
        staged(ready = false)
        val stagedDir = File(files, "restore/staged")
        // Force failure after all the new files are live, then interrupt the reverse moves at the incoming database.
        File(stagedDir, "READY/blocker").apply { parentFile.mkdirs() }.writeText("1")
        assertFailsWith<IOException> {
            RestoreSwitch.apply(files, db, cache, rename = { source, target ->
                target != File(stagedDir, "athlete.db") && source.renameTo(target)
            })
        }
        assertEquals("new db", db.readText())
        assertEquals("new raw", File(stagedDir, "archive/raw/b/ecg.athraw").readText())
        assertEquals("old wal", File(files, "restore/previous/athlete.db-wal").readText())

        assertFalse(RestoreSwitch.apply(files, db, cache))
        assertEquals("old db", db.readText())
        assertEquals("old wal", File(db.path + "-wal").readText())
        assertEquals("old raw", File(files, "raw/a/ecg.athraw").readText())
        assertTrue(RestoreSwitch.takeSwitchFailure(files))
    }

    @Test
    fun aFreshSwitchThatFailsIsUndoneSoTheAppStartsWithItsData() {
        current()
        staged(ready = false)
        // A READY marker that cannot be removed: the failure comes after every file has been moved.
        File(files, "restore/staged/READY/blocker").apply { parentFile.mkdirs() }.writeText("1")

        assertFalse(RestoreSwitch.apply(files, db, cache))
        assertEquals("old db", db.readText())
        assertEquals("old wal", File(db.path + "-wal").readText())
        assertEquals("old raw", File(files, "raw/a/ecg.athraw").readText())
        assertFalse(File(files, "raw/b").exists())
        assertFalse(RestoreSwitch.pending(files), "recording is not blocked by an undone restore")
        assertTrue(RestoreSwitch.takeSwitchFailure(files))
        assertFalse(RestoreSwitch.takeSwitchFailure(files), "reported once")
        // The next start finds nothing to do.
        assertFalse(RestoreSwitch.apply(files, db, cache))
        assertEquals("old db", db.readText())
    }

    @Test
    fun stagingWaitsForARecordingStartAndRejectsAnActiveRecording() = runTest {
        val finishStarting = CompletableDeferred<Unit>()
        var active = false
        val starting = async {
            RestoreSwitch.recordingStart.withLock {
                finishStarting.await()
                assertFalse(RestoreSwitch.pending(files))
                active = true
            }
        }
        yield()
        val stage = async {
            assertFailsWith<IllegalStateException> { RestoreSwitch.reserveStaging(files) { active } }
        }
        yield()
        assertFalse(stage.isCompleted)
        finishStarting.complete(Unit)
        starting.await()
        assertEquals("recording", stage.await().message)
        assertFalse(RestoreSwitch.pending(files))
    }

    @Test
    fun stagingClearsLeftoversThatARollbackWouldMoveOntoTheLivePaths() = runTest {
        current()
        // A stale WAL left by an earlier restore whose clean-up could not delete everything.
        File(files, "restore/previous/athlete.db-wal").apply { parentFile.mkdirs() }.writeText("stale wal")
        File(db.path + "-wal").delete()
        val staged = RestoreSwitch.reserveStaging(files) { false }
        assertFalse(File(files, "restore/previous").exists())
        assertTrue(staged.isDirectory)
    }

    @Test
    fun nothingPendingDoesNothing() {
        current()
        assertFalse(RestoreSwitch.apply(files, db, cache))
        assertEquals("old db", db.readText())
    }
}
