package malteish.athlete.backup

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.room3.Room
import androidx.room3.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import malteish.athlete.BuildConfig
import malteish.athlete.data.AppDatabase
import malteish.athlete.data.SessionDao
import malteish.athlete.data.StrengthDao
import malteish.athlete.recording.RawStreamCodec
import malteish.athlete.recording.MorningGate
import malteish.athlete.recording.RecordingEngine

/** Why a backup did not happen; shown in plain words on the data page. Stored by name. */
enum class BackupFailure {
    NO_FOLDER,

    /** The permission for the chosen folder is gone, or the folder no longer exists (spec 4, Sicherung 3). */
    ACCESS_LOST,
    TARGET_FULL,
    LOCAL_SPACE,

    /** Backups wait while a session records, so raw files and database match. */
    RECORDING,

    /** Encryption is on, but the passphrase could not be read from the key store. */
    NO_PASSPHRASE,

    /** The written file could not be read back identically; it was deleted, the previous backup is kept. */
    VERIFY_FAILED,
    WRITE_FAILED,

    /**
     * The data would not pass the check a restore makes (DatabaseDump.restoreProblem), so the backup could never be
     * restored: nothing was written, the previous backups are kept.
     */
    INVALID_DATA,

    /** Finished plan weeks could not be stored before the snapshot (spec 3.4): nothing was written, the previous backups are kept. */
    PLAN_WEEKS,

    /** Another backup was already running; this request did nothing. Returned only, never recorded as a failure. */
    ALREADY_RUNNING,
}

data class BackupStatus(
    val folderUri: String? = null,
    val folderName: String? = null,
    val daily: Boolean = false,
    val encrypted: Boolean = false,
    val lastSuccessUtcMs: Long? = null,
    val lastSuccessFile: String? = null,
    val lastSuccessBytes: Long? = null,
    val lastFailure: BackupFailure? = null,
    val lastFailureUtcMs: Long? = null,
    val lastFailureDetail: String? = null,
    val running: Boolean = false,
    val accessOk: Boolean = true,
    val dailySinceUtcMs: Long? = null,
) {
    /** The one thing on "Today" that needs action (spec 4, Sicherung 3): lost access or an overdue daily backup. */
    fun attention(nowUtcMs: Long): BackupFailure? = when {
        folderUri != null && !accessOk -> BackupFailure.ACCESS_LOST
        daily && overdue(nowUtcMs) -> lastFailure ?: BackupFailure.WRITE_FAILED
        else -> null
    }

    fun overdue(nowUtcMs: Long): Boolean {
        if (!daily) return false
        val since = maxOf(lastSuccessUtcMs ?: 0, dailySinceUtcMs ?: 0)
        return nowUtcMs - since > OVERDUE_MS
    }

    companion object {
        /** One missed daily run plus half a day of slack for the scheduler. */
        const val OVERDUE_MS = 36 * 3600 * 1000L
    }
}

/** What a backup file contains, shown before anything is replaced (spec 4, Wiederherstellung 1, 4). */
data class RestorePreview(
    val uri: Uri,
    val manifest: Manifest,
    val encrypted: Boolean,
    val sessions: Long,
    val unpackedBytes: Long,
    val neededBytes: Long,
    val freeBytes: Long,
    val currentSessions: Int,
)

/**
 * Full backup and restore (spec 4). Configuration and the record of the last success live in device-local
 * preferences, not in the database, so a restore never brings back another phone's folder permission.
 */
@Singleton
class BackupManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val database: AppDatabase,
    private val dao: SessionDao,
    private val strengthDao: StrengthDao,
    private val engine: RecordingEngine,
    private val morning: MorningGate,
    private val plans: dagger.Lazy<malteish.athlete.plan.PlanStore>,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val _status = MutableStateFlow(readStatus())
    val status: StateFlow<BackupStatus> = _status.asStateFlow()

    private val prefix = if (BuildConfig.APPLICATION_ID.endsWith(".nightly")) "athlete-nightly-backup-" else "athlete-backup-"
    private val retention = BackupRetention(prefix, KEEP)

    private fun readStatus(): BackupStatus {
        val uri = prefs.getString(K_FOLDER, null)
        return BackupStatus(
            folderUri = uri,
            folderName = prefs.getString(K_FOLDER_NAME, null),
            daily = prefs.getBoolean(K_DAILY, false),
            encrypted = prefs.getBoolean(K_ENCRYPTED, false),
            lastSuccessUtcMs = prefs.getLong(K_OK_AT, 0).takeIf { it > 0 },
            lastSuccessFile = prefs.getString(K_OK_FILE, null),
            lastSuccessBytes = prefs.getLong(K_OK_BYTES, -1).takeIf { it >= 0 },
            lastFailure = prefs.getString(K_FAIL, null)?.let { runCatching { BackupFailure.valueOf(it) }.getOrNull() },
            lastFailureUtcMs = prefs.getLong(K_FAIL_AT, 0).takeIf { it > 0 },
            lastFailureDetail = prefs.getString(K_FAIL_DETAIL, null),
            accessOk = uri == null || hasAccess(Uri.parse(uri)),
            dailySinceUtcMs = prefs.getLong(K_DAILY_SINCE, 0).takeIf { it > 0 },
        )
    }

    /** Re-reads the permission state, e.g. when the app comes to the front. */
    fun refresh() {
        _status.update { readStatus().copy(running = it.running) }
    }

    private fun hasAccess(tree: Uri): Boolean = context.contentResolver.persistedUriPermissions.any {
        it.uri == tree && it.isReadPermission && it.isWritePermission
    }

    /** Takes the folder chosen with the system picker and keeps the permission across restarts. */
    fun setFolder(tree: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(tree, flags)
        prefs.getString(K_FOLDER, null)?.let { old ->
            if (old != tree.toString()) runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(old), flags) }
        }
        val name = runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: tree.lastPathSegment
        prefs.edit().putString(K_FOLDER, tree.toString()).putString(K_FOLDER_NAME, name).apply()
        refresh()
    }

    fun setDaily(on: Boolean) {
        prefs.edit().putBoolean(K_DAILY, on).putLong(K_DAILY_SINCE, if (on) System.currentTimeMillis() else 0).apply()
        schedule()
        refresh()
    }

    /** Switches encryption on with [passphrase], or off with null. The passphrase is kept in the Android key store. */
    fun setPassphrase(passphrase: CharArray?) {
        if (passphrase == null) {
            PassphraseStore.clear(prefs)
            prefs.edit().putBoolean(K_ENCRYPTED, false).apply()
        } else {
            PassphraseStore.save(prefs, passphrase)
            prefs.edit().putBoolean(K_ENCRYPTED, true).apply()
        }
        refresh()
    }

    /** Schedules or cancels the daily job; called at every process start, since the job is not kept across reboots. */
    fun schedule() {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (!prefs.getBoolean(K_DAILY, false)) {
            scheduler.cancel(JOB_ID)
            return
        }
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, BackupJobService::class.java))
            .setPeriodic(24 * 3600 * 1000L, 6 * 3600 * 1000L)
            .setRequiresStorageNotLow(true)
            .setRequiresBatteryNotLow(true)
            .build()
        runCatching { scheduler.schedule(job) }.onFailure { Log.w(TAG, "schedule", it) }
    }

    /**
     * Writes a consistent backup to the chosen folder (spec 4, Sicherung 1–2): database snapshot via
     * `VACUUM INTO`, raw files, manifest; then the file is read back and checked. Only a checked file is renamed
     * to its final name and counted as the last success; then older backups beyond [KEEP] are removed.
     * Returns null on success, else the reason; [BackupFailure.ALREADY_RUNNING] when another backup (or a restore
     * being staged) holds the lock, so a request that did nothing is not reported as a success.
     */
    suspend fun backupNow(): BackupFailure? = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) return@withContext BackupFailure.ALREADY_RUNNING
        try {
            _status.update { it.copy(running = true) }
            val failure = try {
                runBackup()
            } catch (e: Exception) {
                Log.w(TAG, "backup", e)
                fail(classify(e), e.message)
            }
            if (failure == null) clearFailure()
            failure
        } finally {
            _status.update { readStatus().copy(running = false) }
            mutex.unlock()
        }
    }

    private fun classify(e: Exception): BackupFailure = when {
        e is SecurityException || e is FileNotFoundException -> BackupFailure.ACCESS_LOST
        e is IOException && isNoSpace(e) -> BackupFailure.TARGET_FULL
        e is BackupException -> BackupFailure.VERIFY_FAILED
        else -> BackupFailure.WRITE_FAILED
    }

    private suspend fun runBackup(): BackupFailure? {
        if (recording()) return fail(BackupFailure.RECORDING, null)
        val treeString = prefs.getString(K_FOLDER, null) ?: return fail(BackupFailure.NO_FOLDER, null)
        val tree = Uri.parse(treeString)
        if (!hasAccess(tree)) return fail(BackupFailure.ACCESS_LOST, null)
        val passphrase = if (prefs.getBoolean(K_ENCRYPTED, false)) {
            PassphraseStore.load(prefs) ?: return fail(BackupFailure.NO_PASSPHRASE, null)
        } else {
            null
        }

        val work = File(context.cacheDir, "backup").apply { deleteRecursively(); mkdirs() }
        try {
            return writeBackup(work, tree, passphrase)
        } finally {
            work.deleteRecursively()
        }
    }

    private suspend fun writeBackup(work: File, tree: Uri, passphrase: CharArray?): BackupFailure? {
        // 1. Consistent database and raw stream snapshot.
        val snapshot = File(work, "snapshot.db")
        val dbFile = context.getDatabasePath(AppDatabase.FILE_NAME)
        val dbBytes = listOf("", "-wal").sumOf { File(dbFile.path + it).takeIf(File::exists)?.length() ?: 0L }
        if (work.usableSpace < dbBytes * 2 + MARGIN_BYTES) return fail(BackupFailure.LOCAL_SPACE, null)
        // Plan weeks that have ended are stored first, as before an export, so the backup never carries a finished
        // week that is still to be stored (spec 3.4). If that fails, there is no backup this time.
        try {
            malteish.athlete.plan.closePlanWeeksForBackup(plans.get())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("BackupManager", "closing plan weeks before the backup", e)
            return fail(BackupFailure.PLAN_WEEKS, e.message)
        }
        // Wait for starts and continuations, then capture immutable raw prefixes before letting either proceed.
        val raw = RestoreSwitch.recordingStart.withLock {
            if (recording()) return fail(BackupFailure.RECORDING, null)
            database.useWriterConnection { c -> c.usePrepared("VACUUM INTO ?") { st -> st.bindText(1, snapshot.path); st.step() } }
            BundledSQLiteDriver().open(snapshot.path).use { conn ->
                RawSnapshot.capture(context.filesDir, DatabaseDump.sessionIds(conn), DatabaseDump.rawFileLengths(conn))
            }
        }
        // The rows about to be written get the same check a restore makes (spec 4): a backup that restore would refuse
        // is never written, never reported as made, and no older backup is pruned for it. The read-back below then
        // proves the archive holds exactly these rows.
        BundledSQLiteDriver().open(snapshot.path).use { conn -> DatabaseDump.restoreProblem(conn, raw.paths.toSet()) }
            ?.let { return fail(BackupFailure.INVALID_DATA, it) }

        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(Instant.now())
        val name = prefix + stamp + if (passphrase != null) ".zip.enc" else ".zip"
        val doc = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", "$name.partial")
            ?: return fail(BackupFailure.ACCESS_LOST, "createDocument returned null")
        var written: Manifest? = null
        var keep = false
        try {
            // 2. Write: tables, raw files, manifest last.
            BundledSQLiteDriver().open(snapshot.path).use { conn ->
                val out = resolver.openOutputStream(doc, "wt") ?: throw FileNotFoundException("no output stream")
                BackupArchiveWriter(out, passphrase).use { w ->
                    val db = DatabaseDump.dump(conn, w)
                    for (path in raw.paths) raw.open(context.filesDir, path).use { w.add(path, it) }
                    written = w.finish(manifestFor(db))
                }
            }
            snapshot.delete()
            // 3. Read back and check everything against the manifest just written.
            val check = resolver.openInputStream(doc)?.use { BackupArchiveReader.read(it, passphrase) }
                ?: throw FileNotFoundException("cannot reopen backup")
            if (check.manifest != written) throw BackupException(BackupException.Kind.CORRUPT, "read back differs")
            // 4. Only now it counts: final name, record, prune.
            val finalDoc = runCatching { DocumentsContract.renameDocument(resolver, doc, name) }.getOrNull() ?: doc
            val finalShownName = if (finalDoc == doc && !nameOf(doc).orEmpty().equals(name, true)) nameOf(doc) ?: "$name.partial" else name
            keep = true
            val size = runCatching { querySize(finalDoc) }.getOrNull() ?: -1
            // A provider that cannot rename leaves the checked file under its .partial name; remember it as a backup.
            val checkedPartials = prefs.getStringSet(K_CHECKED_PARTIALS, null).orEmpty().let {
                if (finalShownName.endsWith(BackupRetention.PARTIAL)) it + finalShownName else it
            }
            prefs.edit()
                .putStringSet(K_CHECKED_PARTIALS, checkedPartials)
                .putLong(K_OK_AT, System.currentTimeMillis())
                .putString(K_OK_FILE, finalShownName)
                .putLong(K_OK_BYTES, size)
                .apply()
            prune(parent, tree, keepName = finalShownName)
            return null
        } finally {
            if (!keep) runCatching { DocumentsContract.deleteDocument(resolver, doc) }
        }
    }

    private fun recording(): Boolean = engine.live.value.sessionId != null || morning.running

    private fun manifestFor(db: DatabaseInfo) = Manifest(
        createdUtcMs = System.currentTimeMillis(),
        app = AppInfo(BuildConfig.APPLICATION_ID, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
        database = db,
        codecs = mapOf("rows" to RowCodec.CODEC, "raw" to RawStreamCodec.CODEC),
        files = emptyList(),
    )

    private fun nameOf(doc: Uri): String? = context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }

    private fun querySize(doc: Uri): Long? = context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)
        ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

    /** Keeps the newest [KEEP] backups of this app channel and removes leftovers of interrupted runs. */
    private fun prune(parent: Uri, tree: Uri, keepName: String) {
        val checkedPartials = prefs.getStringSet(K_CHECKED_PARTIALS, null).orEmpty()
        val resolver = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val docs = mutableListOf<Pair<String, String>>()
        resolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { c -> while (c.moveToNext()) docs += c.getString(0) to c.getString(1) } ?: return
        val stale = retention.stale(docs.map { it.second }, checkedPartials, current = keepName).toSet()
        val deleted = HashSet<String>()
        for ((id, name) in docs.filter { it.second in stale }) {
            runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
                .onSuccess { if (it) deleted += name }
        }
        // Forget checked .partial names whose file is gone, so a later leftover of the same name is not kept.
        val present = docs.map { it.second }.toSet() - deleted
        prefs.edit().putStringSet(K_CHECKED_PARTIALS, checkedPartials.filterTo(HashSet()) { it in present }).apply()
    }

    private fun fail(f: BackupFailure, detail: String?): BackupFailure {
        prefs.edit().putString(K_FAIL, f.name).putLong(K_FAIL_AT, System.currentTimeMillis()).putString(K_FAIL_DETAIL, detail).apply()
        return f
    }

    private fun clearFailure() {
        prefs.edit().remove(K_FAIL).remove(K_FAIL_AT).remove(K_FAIL_DETAIL).apply()
    }

    /** Whether [uri] is an encrypted backup, so the passphrase can be asked before reading. */
    suspend fun isEncrypted(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { BackupEncryption.isEncrypted(it.readNBytes(BackupEncryption.MAGIC.size)) } ?: false
    }

    /** First pass: reads and checks the whole file without writing anything, for the preview. */
    suspend fun inspect(uri: Uri, passphrase: CharArray?): RestorePreview = withContext(Dispatchers.IO) {
        val summary = context.contentResolver.openInputStream(uri)?.use { BackupArchiveReader.read(it, passphrase) }
            ?: throw FileNotFoundException("cannot open")
        val m = summary.manifest
        if (m.database.schemaVersion !in 1..AppDatabase.VERSION) {
            throw BackupException(BackupException.Kind.UNSUPPORTED_VERSION, "schema ${m.database.schemaVersion}")
        }
        if (m.codecs["raw"] != RawStreamCodec.CODEC) throw BackupException(BackupException.Kind.UNSUPPORTED_VERSION, "raw codec")
        val rowsBytes = m.files.filter { it.path.startsWith("db/") }.sumOf { it.bytes }
        RestorePreview(
            uri = uri,
            manifest = m,
            encrypted = summary.encrypted,
            sessions = m.database.tables.firstOrNull { it.name == "session" }?.rows ?: 0,
            unpackedBytes = summary.totalBytes,
            // Unpacked files, plus the database built from the rows (rows text is a generous upper bound), plus margin.
            neededBytes = summary.totalBytes + rowsBytes + MARGIN_BYTES,
            freeBytes = context.filesDir.usableSpace,
            currentSessions = dao.sessionCount(),
        )
    }

    /**
     * Second pass (spec 4, Wiederherstellung 1–3, 5): unpacks into a separate staging area, checks it again, builds
     * the database there, migrates an older schema and checks references and raw files. Only when all of this
     * succeeded is the staging area marked ready; the switch happens at the next process start, before the
     * database is opened. On any failure the staging area is removed and the current data stay untouched.
     */
    suspend fun stage(preview: RestorePreview, passphrase: CharArray?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val staged = RestoreSwitch.reserveStaging(context.filesDir) {
                engine.live.value.sessionId != null || morning.running || strengthDao.activeWorkout() != null
            }
            try {
                if (staged.usableSpace < preview.neededBytes) throw IOException("ENOSPC: not enough space for restore")
                val archive = File(staged, "archive")
                val summary = context.contentResolver.openInputStream(preview.uri)?.use {
                    BackupArchiveReader.read(it, passphrase, extractTo = archive, expected = preview.manifest)
                } ?: throw FileNotFoundException("cannot open")
                if (summary.encrypted != preview.encrypted) {
                    throw BackupException(BackupException.Kind.CORRUPT, "encryption changed between checks")
                }
                val info = summary.manifest.database
                val schema = context.assets.open("malteish.athlete.data.AppDatabase/${info.schemaVersion}.json")
                    .bufferedReader().use { it.readText() }
                val dbFile = File(staged, AppDatabase.FILE_NAME)
                BundledSQLiteDriver().open(dbFile.path).use { conn ->
                    DatabaseDump.load(conn, info, archive, schema)
                    DatabaseDump.restoreProblem(conn, summary.manifest.files.mapTo(HashSet()) { it.path })
                        ?.let { throw BackupException(BackupException.Kind.CORRUPT, it) }
                }
                File(archive, "db").deleteRecursively()
                migrate(dbFile)
                File(staged, READY).writeText(preview.manifest.createdUtcMs.toString())
            } catch (e: Throwable) {
                staged.deleteRecursively()
                throw e
            }
        }
    }

    /** Opens the staged database with Room, which migrates an older schema and checks the result. */
    private suspend fun migrate(dbFile: File) {
        val staged = Room.databaseBuilder<AppDatabase>(context, dbFile.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .addMigrations(*AppDatabase.MIGRATIONS)
            .build()
        try {
            staged.sessionDao().sessionCount()
        } finally {
            staged.close()
        }
    }

    /** Whether a checked restore waits for the restart, e.g. after the screen that staged it was recreated. */
    fun restoreReady(): Boolean = File(File(File(context.filesDir, RESTORE_DIR), STAGED), READY).exists()

    /** True once after a restart that could not switch a checked restore in and kept the current data. */
    fun takeSwitchFailure(): Boolean = RestoreSwitch.takeSwitchFailure(context.filesDir)

    /** Restarts the app so the staged data are switched in before the database opens. */
    fun restartApp() {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        context.startActivity(Intent.makeRestartActivityTask(launch.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Runtime.getRuntime().exit(0)
    }

    companion object {
        private const val TAG = "BackupManager"
        const val PREFS = "backup"
        const val KEEP = 2
        const val JOB_ID = 4_201
        private const val MARGIN_BYTES = 20L shl 20
        const val RESTORE_DIR = "restore"
        const val STAGED = "staged"
        const val READY = "READY"
        private const val K_FOLDER = "folder"
        private const val K_FOLDER_NAME = "folder_name"
        private const val K_DAILY = "daily"
        private const val K_DAILY_SINCE = "daily_since"
        private const val K_ENCRYPTED = "encrypted"
        private const val K_OK_AT = "ok_at"
        private const val K_OK_FILE = "ok_file"
        private const val K_OK_BYTES = "ok_bytes"
        private const val K_FAIL = "fail"
        private const val K_FAIL_AT = "fail_at"
        private const val K_FAIL_DETAIL = "fail_detail"
        private const val K_CHECKED_PARTIALS = "checked_partials"

        fun isNoSpace(e: Throwable): Boolean {
            var t: Throwable? = e
            while (t != null) {
                val m = t.message.orEmpty()
                if ("ENOSPC" in m || "No space left" in m) return true
                t = t.cause
            }
            return false
        }
    }
}
