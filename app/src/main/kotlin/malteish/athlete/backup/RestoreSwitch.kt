package malteish.athlete.backup

import android.content.Context
import android.util.Log
import java.io.File
import malteish.athlete.data.AppDatabase

/**
 * Switches a staged restore in (spec 4, Wiederherstellung 1: "Umgeschaltet wird erst nach Erfolg"). Runs at process
 * start before anything opens the database. Every step is a rename within the app's storage and is skipped when
 * already done, so a process death in between is finished on the next start. Without a READY marker, leftovers of
 * an aborted staging are removed and the current data stay as they are.
 */
object RestoreSwitch {
    private const val TAG = "RestoreSwitch"

    /**
     * Whether a restore is being staged or waits for the restart. New recordings must not start meanwhile: the
     * switch at the next start replaces the database and raw files, so they would be lost.
     */
    fun pending(filesDir: File): Boolean = File(File(filesDir, BackupManager.RESTORE_DIR), BackupManager.STAGED).exists()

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
        // 1. Move the current data aside (only while the staged database is still waiting).
        if (stagedDb.exists()) {
            suffixes.forEach { s -> File(dbFile.path + s).takeIf { it.exists() }?.renameTo(File(previous, dbFile.name + s)) }
            File(filesDir, "raw").takeIf { it.exists() }?.renameTo(File(previous, "raw"))
        }
        // 2. Move the staged data in.
        dbFile.parentFile?.mkdirs()
        suffixes.forEach { s -> File(stagedDb.path + s).takeIf { it.exists() }?.renameTo(File(dbFile.path + s)) }
        val stagedRaw = File(staged, "archive/raw")
        if (stagedRaw.exists() || stagedDb.exists().not()) {
            // Whatever is still at the target is old data the user chose to replace.
            File(filesDir, "raw").takeIf { it.exists() && stagedRaw.exists() }?.deleteRecursively()
            stagedRaw.takeIf { it.exists() }?.renameTo(File(filesDir, "raw"))
        }
        if (!dbFile.exists()) {
            Log.e(TAG, "restored database missing after switch")
            return false
        }
        // 3. Done: the marker goes last, then the old data.
        ready.delete()
        root.deleteRecursively()
        File(cacheDir, "exports").deleteRecursively()
        return true
    }
}
