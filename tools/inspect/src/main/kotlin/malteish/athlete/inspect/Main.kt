package malteish.athlete.inspect

import java.io.File
import kotlin.system.exitProcess
import malteish.athlete.backup.BackupException

class Options(
    val backup: File,
    /** Null: the default below the repository's private/ folder. */
    val out: File?,
    val csv: Boolean,
    val sessionId: String?,
    val passphrase: CharArray?,
)

/** Reads, checks and reports; [workDir] receives the unpacked archive and is the caller's to delete. */
object Inspector {
    /**
     * Sessions are examined one at a time; each session's raw frame metadata is dropped before the next. A check
     * that throws becomes a CHECK_FAILED finding ([guarded]) and the report is still produced.
     */
    fun inspect(
        backup: File,
        passphrase: CharArray?,
        sessionId: String?,
        workDir: File,
        nowUtcMs: Long = System.currentTimeMillis(),
        beforeCheck: (check: String, sessionId: String) -> Unit = { _, _ -> },
    ): Report {
        val findings = Findings()
        val loaded = Loader.load(backup, passphrase, workDir, findings)
        val archive = guarded(findings, Area.ARCHIVE, "archive checks", null) { ArchiveChecks.run(loaded, findings) }
            ?: mapOf("checks" to "failed (tool bug, see the CHECK_FAILED finding)")
        val sessionRows = loaded.table("session").filter { sessionId == null || it.str("id") == sessionId }
        val sessions = sessionRows.sortedBy { it.long("start_utc_ms") ?: 0 }.mapNotNull { row ->
            val id = row.str("id") ?: "?"
            guarded(findings, Area.SESSION, "session inspection", id) {
                val data = SessionData(id, row, loaded)
                try {
                    SessionInspector(data, findings, beforeCheck).run()
                } finally {
                    data.release()
                }
            }
        }
        val mornings = loaded.table("morning_measurement")
            .filter { sessionId == null || it.str("id") == sessionId }
            .sortedBy { it.long("start_utc_ms") ?: 0 }
            .mapNotNull { row ->
                val id = row.str("id") ?: "?"
                guarded(findings, Area.MORNING, "morning measurement inspection", id) { id to MorningInspector(loaded, row, findings).run() }
            }
        val ordered = findings.all.sortedWith(compareBy<Finding> { it.severity }.thenBy { it.area }.thenBy { it.subject ?: "" }.thenBy { it.utcMs ?: 0L })
        return Report(backup, nowUtcMs, archive, sessions, mornings, ordered, loaded.partialNotes())
    }
}

private const val USAGE = """Usage: athlete-inspect <backup.zip|backup.zip.enc> [--out DIR] [--csv] [--session ID]
                       [--passphrase-file FILE | --ask-passphrase]

Checks a full Athlete backup for faults in the recording chain and writes report.md and report.json
(and with --csv a csv/ folder) to DIR. Default DIR: private/inspect/<backup name>/ in the Athlete
repository (found from the current directory or the tool's location; without it, --out is required).
The repository's private/ folder is git-ignored; keep real backups and reports there.

  --out DIR              output folder
  --csv                  also dump findings, events, heart rate, GPS fixes and raw frame timing as CSV
  --session ID           examine only this session or morning measurement (archive checks always run)
  --passphrase-file FILE read the passphrase of an encrypted backup from the first line of FILE
  --ask-passphrase       prompt for the passphrase (needs a terminal)

Exit status: 0 no errors found, 1 errors found, 2 the backup could not be read or bad arguments."""

fun main(args: Array<String>) {
    val options = parse(args) ?: run {
        System.err.println(USAGE)
        exitProcess(2)
    }
    exitProcess(run(options))
}

fun run(o: Options, findRoot: () -> File? = { findRepoRoot() }): Int {
    if (!o.backup.isFile) {
        System.err.println("Not a file: ${o.backup}")
        return 2
    }
    val repo = if (o.out == null) findRoot() else null
    val outDir = o.out ?: defaultOutput(o.backup, repo) ?: run {
        System.err.println("The Athlete repository (with its git-ignored private/ folder) was not found from here; give --out DIR.")
        return 2
    }
    if (!isUnderPrivate(o.backup)) {
        System.err.println("Reminder: ${o.backup.path} is not inside a private/ folder; keep real backups out of tracked folders.")
    }
    val out = try {
        SafeOutput(outDir) { real ->
            // The default must really end up in the git-ignored folder, not where a link below it points.
            if (repo != null) {
                val privateDir = repo.toPath().toRealPath().resolve("private")
                if (!real.startsWith(privateDir)) {
                    throw java.io.IOException("the default output resolves to $real, outside $privateDir (a symbolic link?); give --out DIR")
                }
            }
            println("Output: $real")
        }
    } catch (e: java.io.IOException) {
        System.err.println("Cannot use output folder $outDir: ${e.message}")
        return 2
    }
    // The unpacked copy holds the same personal data as the backup, so it lives next to the report (under private/
    // by default) rather than in the system's temporary folder, and is deleted when the run ends.
    val work = out.tempDir(".unpacked-")
    try {
        val report = try {
            Inspector.inspect(o.backup, o.passphrase, o.sessionId, work)
        } catch (_: EncryptedBackupException) {
            System.err.println(
                "${o.backup.name} is encrypted (athlete-enc/1). Export an unencrypted backup in the app, or give the passphrase " +
                    "with --passphrase-file or --ask-passphrase.",
            )
            return 2
        } catch (e: BackupException) {
            if (e.kind == BackupException.Kind.WRONG_PASSPHRASE) {
                System.err.println("Wrong passphrase for ${o.backup.name}: the key check in the encryption header does not match. Nothing was read.")
            } else {
                System.err.println("Cannot read ${o.backup.name}: ${e.kind}: ${e.message}")
            }
            return 2
        }
        ReportWriter.writeAll(report, out, o.csv)
        if (report.partial.isNotEmpty()) println("PARTIAL REPORT: the archive is damaged; ${report.partial.size} items not recovered (see the report header).")
        println("${report.errors} errors, ${report.warnings} warnings in ${report.sessions.size} sessions, ${report.mornings.size} morning measurements.")
        println("Report: ${out.root.resolve("report.md")}")
        return if (report.errors > 0) 1 else 0
    } finally {
        o.passphrase?.fill('\u0000')
        SafeOutput.deleteTree(work)
    }
}

/** Whether any folder on the backup's absolute path is called `private`. */
fun isUnderPrivate(file: File): Boolean = file.absoluteFile.toPath().normalize().any { it.toString() == "private" }

/**
 * The Athlete repository root: a folder with this project's settings file and a .gitignore that ignores /private/.
 * Searched upwards from [starts] (by default the current directory and the tool's own location).
 */
fun findRepoRoot(starts: List<File> = defaultStarts()): File? {
    for (start in starts) {
        var dir: File? = start.absoluteFile
        while (dir != null) {
            val settings = File(dir, "settings.gradle.kts")
            val ignore = File(dir, ".gitignore")
            if (settings.isFile && ignore.isFile &&
                runCatching { "rootProject.name = \"athlete\"" in settings.readText() && ignore.readLines().any { it.trim() == "/private/" } }.getOrDefault(false)
            ) {
                return dir
            }
            dir = dir.parentFile
        }
    }
    return null
}

private fun defaultStarts(): List<File> = listOfNotNull(
    File(System.getProperty("user.dir")),
    runCatching { File(Options::class.java.protectionDomain.codeSource.location.toURI()) }.getOrNull(),
)

/** `<repo>/private/inspect/<backup name>`; the name is reduced to safe characters. */
fun defaultOutput(backup: File, root: File? = findRepoRoot()): File? {
    val r = root ?: return null
    val name = backup.name.substringBefore(".zip").replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "backup" }
    return File(r, "private/inspect/$name")
}

fun parse(args: Array<String>): Options? {
    var backup: File? = null
    var out: File? = null
    var csv = false
    var session: String? = null
    var passphrase: CharArray? = null
    var i = 0
    while (i < args.size) {
        when (val a = args[i]) {
            "--out" -> out = File(args.getOrNull(++i) ?: return null)
            "--csv" -> csv = true
            "--session" -> session = args.getOrNull(++i) ?: return null
            "--passphrase-file" -> passphrase = readPassphrase(File(args.getOrNull(++i) ?: return null)) ?: return null
            "--ask-passphrase" -> passphrase = System.console()?.readPassword("Passphrase: ") ?: return null
            "-h", "--help" -> return null
            else -> if (a.startsWith("--") || backup != null) return null else backup = File(a)
        }
        i++
    }
    return Options(backup ?: return null, out, csv, session, passphrase)
}

/** First line of [file] as characters, without building a String and without a length cap; buffers are wiped. */
fun readPassphrase(file: File): CharArray? {
    var buf = CharArray(256)
    var n = 0
    return try {
        file.reader(Charsets.UTF_8).use { r ->
            while (true) {
                val c = r.read()
                if (c < 0 || c == '\n'.code) break
                if (n == buf.size) {
                    val bigger = buf.copyOf(buf.size * 2)
                    buf.fill('\u0000')
                    buf = bigger
                }
                buf[n++] = c.toChar()
            }
            if (n > 0 && buf[n - 1] == '\r') n--
            if (n == 0) null else buf.copyOf(n)
        }
    } catch (_: java.io.IOException) {
        null
    } finally {
        buf.fill('\u0000')
    }
}
