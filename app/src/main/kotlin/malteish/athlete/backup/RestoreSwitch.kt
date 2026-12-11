package malteish.athlete.backup

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import malteish.athlete.data.AppDatabase

/**
 * Switches a staged restore in (spec 4, Wiederherstellung 1: "Umgeschaltet wird erst nach Erfolg"). Runs at process
 * start before anything opens the database. Every step is a rename within the app's storage and is skipped when
 * already done, so a process death in between is finished on the next start. Without a READY marker, leftovers of
 * an aborted staging are removed and the current data stay as they are.
 */
object RestoreSwitch {
    /** Serializes publishing a pending restore with the checks and writes that start a recording. */
    internal val recordingStart = Mutex()

    /**
     * Whether a restore is being staged or waits for the restart. New recordings must not start meanwhile: the
     * switch at the next start replaces the database and raw files, so they would be lost.
     */
    fun pending(filesDir: File): Boolean = File(File(filesDir, BackupManager.RESTORE_DIR), BackupManager.STAGED).exists()

    internal suspend fun reserveStaging(filesDir: File, recording: suspend () -> Boolean): File = recordingStart.withLock {
        if (recording()) throw IllegalStateException("recording")
        val staged = File(File(filesDir, BackupManager.RESTORE_DIR), BackupManager.STAGED)
        check(!File(staged, BackupManager.READY).exists()) { "a restore is already ready" }
        if (staged.exists() && !staged.deleteRecursively()) throw IOException("cannot clear restore staging directory")
        if (!staged.mkdirs()) throw IOException("cannot create restore staging directory")
        staged
    }

    fun applyPending(context: Context) {
        apply(context.filesDir, context.getDatabasePath(AppDatabase.FILE_NAME), context.cacheDir)
    }

    /** Returns true when a restore was switched in. */
    internal fun apply(filesDir: File, dbFile: File, cacheDir: File): Boolean {
        val root = File(filesDir, BackupManager.RESTORE_DIR)
        if (!root.exists()) return false
        val staged = File(root, BackupManager.STAGED)
        val ready = File(staged, BackupManager.READY)
        if (!ready.exists()) {
            root.deleteRecursively()
            return false
        }
        val previous = File(root, "previous").apply { mkdirs() }
        val suffixes = listOf("", "-wal", "-shm", "-journal")
        val stagedDb = File(staged, AppDatabase.FILE_NAME)
        val raw = File(filesDir, "raw")
        // 1. Move the current data aside (only while the staged database is still waiting).
        if (stagedDb.exists()) {
            suffixes.forEach { suffix -> moveIfPresent(File(dbFile.path + suffix), File(previous, dbFile.name + suffix)) }
            moveIfPresent(raw, File(previous, "raw"))
        }
        // 2. Move the staged data in.
        dbFile.parentFile?.mkdirs()
        suffixes.forEach { suffix -> moveIfPresent(File(stagedDb.path + suffix), File(dbFile.path + suffix)) }
        moveIfPresent(File(staged, "archive/raw"), raw)
        if (!dbFile.isFile) throw IOException("restored database missing after switch")
        // 3. Done: the marker goes last, then the old data.
        File(cacheDir, "exports").deleteRecursively()
        if (!ready.delete()) throw IOException("cannot clear restore marker")
        root.deleteRecursively()
        return true
    }

    /** A failed move leaves READY in place and stops startup before Room can open a partial restore. */
    private fun moveIfPresent(source: File, target: File) {
        if (source.exists() && (target.exists() || !source.renameTo(target))) {
            throw IOException("cannot move $source to $target during restore")
        }
    }
}
