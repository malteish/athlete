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
 * already done, so a process death resumes the switch or its rollback on the next start. Without either marker,
 * leftovers are safe to remove.
 */
object RestoreSwitch {
    private const val SWITCH_FAILED = "restore_switch_failed"
    private const val ROLLBACK = "ROLLBACK"
    private const val PREVIOUS = "previous"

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
        check(!File(staged, ROLLBACK).exists()) { "a restore rollback is unfinished" }
        // Without a marker, anything under previous is a leftover; a rollback would move it onto the live paths.
        val previous = File(staged.parentFile, PREVIOUS)
        if (previous.exists() && !previous.deleteRecursively()) throw IOException("cannot clear old restore leftovers")
        if (staged.exists() && !staged.deleteRecursively()) throw IOException("cannot clear restore staging directory")
        if (!staged.mkdirs()) throw IOException("cannot create restore staging directory")
        staged
    }

    fun applyPending(context: Context) {
        apply(context.filesDir, context.getDatabasePath(AppDatabase.FILE_NAME), context.cacheDir, prepare = BlindRestore::atSwitch)
    }

    /**
     * Returns true when a restore was switched in. [prepare] runs just before the databases change places, with the
     * outgoing database (null when there is none) and the incoming one, and may still change the incoming database.
     * Whatever it writes is in the incoming database before the first move, so a switch resumed after the incoming
     * database moved in keeps it and does not run [prepare] again. When a switch resumes with the outgoing database
     * already moved aside, [prepare] runs again with that copy and `interrupted` true. A failure there undoes the
     * switch like any other.
     */
    internal fun apply(
        filesDir: File,
        dbFile: File,
        cacheDir: File,
        rename: (File, File) -> Boolean = File::renameTo,
        prepare: (outgoing: File?, interrupted: Boolean, incoming: File) -> Unit = { _, _, _ -> },
    ): Boolean {
        val root = File(filesDir, BackupManager.RESTORE_DIR)
        if (!root.exists()) return false
        val staged = File(root, BackupManager.STAGED)
        val ready = File(staged, BackupManager.READY)
        val rollback = File(staged, ROLLBACK)
        if (!ready.exists() && !rollback.exists()) {
            root.deleteRecursively()
            return false
        }
        val previous = File(root, PREVIOUS)
        val suffixes = listOf("", "-wal", "-shm", "-journal")
        val stagedDb = File(staged, AppDatabase.FILE_NAME)
        val current = suffixes.map { File(dbFile.path + it) } + File(filesDir, "raw")
        val incoming = suffixes.map { File(stagedDb.path + it) } + File(staged, "archive/raw")
        val saved = current.map { File(previous, it.name) }

        fun move(source: File, target: File) {
            if (source.exists() && (target.exists() || !rename(source, target))) {
                throw IOException("cannot move $source to $target during restore")
            }
        }

        fun undo() {
            if (!stagedDb.exists()) {
                if (!dbFile.isFile) throw IOException("cannot locate staged database during rollback")
                // Put the incoming database back last. Its location identifies which copy is in the live paths.
                current.indices.reversed().forEach { move(current[it], incoming[it]) }
            }
            current.indices.forEach { move(saved[it], current[it]) }
            runCatching { File(filesDir, SWITCH_FAILED).createNewFile() }
            if (!rollback.deleteRecursively()) throw IOException("cannot clear restore rollback marker")
            root.deleteRecursively()
        }

        if (rollback.exists()) {
            undo()
            return false
        }
        try {
            // Until the incoming database moves in, any files still at the live paths are the originals.
            if (stagedDb.exists()) {
                val interrupted = !dbFile.exists() && saved[0].exists()
                try {
                    prepare(if (interrupted) saved[0] else dbFile.takeIf { it.exists() }, interrupted, stagedDb)
                } catch (e: IOException) {
                    throw e
                } catch (e: Exception) {
                    throw IOException("cannot prepare the restored database", e)
                }
                previous.mkdirs()
                current.indices.forEach { move(current[it], saved[it]) }
            }
            dbFile.parentFile?.mkdirs()
            current.indices.forEach { move(incoming[it], current[it]) }
            if (!dbFile.isFile) throw IOException("restored database missing after switch")
            File(cacheDir, "exports").deleteRecursively()
            if (!ready.delete()) throw IOException("cannot clear restore marker")
        } catch (switchFailure: IOException) {
            try {
                // Publish the decision before the first reverse move so a retry can only continue the rollback.
                move(ready, rollback)
                undo()
            } catch (rollbackFailure: IOException) {
                rollbackFailure.addSuppressed(switchFailure)
                throw rollbackFailure
            }
            return false
        }
        root.deleteRecursively()
        return true
    }

    /** Set when the last restart could not switch a checked restore in and kept the current data. */
    fun takeSwitchFailure(filesDir: File): Boolean = File(filesDir, SWITCH_FAILED).let { it.exists() && it.delete() }
}
