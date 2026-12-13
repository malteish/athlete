package malteish.athlete.inspect

import java.io.File
import java.nio.file.Files
import kotlin.system.exitProcess
import malteish.athlete.backup.BackupException

class Options(
    val backup: File,
    val out: File,
    val csv: Boolean,
    val sessionId: String?,
    val passphrase: CharArray?,
)

/** Reads, checks and reports; [workDir] receives the unpacked archive and is the caller's to delete. */
object Inspector {
    fun inspect(backup: File, passphrase: CharArray?, sessionId: String?, workDir: File, nowUtcMs: Long = System.currentTimeMillis()): Report {
        val findings = Findings()
        val loaded = Loader.load(backup, passphrase, workDir, findings)
        val archive = ArchiveChecks.run(loaded, findings)
        val sessionRows = loaded.table("session").filter { sessionId == null || it.str("id") == sessionId }
        val sessions = sessionRows.sortedBy { it.long("start_utc_ms") ?: 0 }.map { row ->
            SessionInspector(SessionData(row.str("id") ?: "?", row, loaded), findings).run()
        }
        val mornings = loaded.table("morning_measurement")
            .filter { sessionId == null || it.str("id") == sessionId }
            .sortedBy { it.long("start_utc_ms") ?: 0 }
            .map { (it.str("id") ?: "?") to MorningInspector(loaded, it, findings).run() }
        val ordered = findings.all.sortedWith(compareBy<Finding> { it.severity }.thenBy { it.area }.thenBy { it.subject ?: "" }.thenBy { it.utcMs ?: 0L })
        return Report(backup, nowUtcMs, archive, sessions, mornings, ordered)
    }
}

private const val USAGE = """Usage: athlete-inspect <backup.zip|backup.zip.enc> [--out DIR] [--csv] [--session ID]
                       [--passphrase-file FILE | --ask-passphrase]

Checks a full Athlete backup for faults in the recording chain and writes report.md and report.json
(and with --csv a csv/ folder) to DIR. Default DIR: private/inspect/<backup name>/ below the current
directory; the repository's private/ folder is git-ignored, keep real data there.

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

fun run(o: Options): Int {
    if (!o.backup.isFile) {
        System.err.println("Not a file: ${o.backup}")
        return 2
    }
    // The unpacked copy holds the same personal data as the backup, so it lives next to the report (under private/
    // by default) rather than in the system's temporary folder, and is deleted when the run ends.
    o.out.mkdirs()
    val work = Files.createTempDirectory(o.out.toPath(), ".unpacked-").toFile()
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
            System.err.println("Cannot read ${o.backup.name}: ${e.kind}: ${e.message}")
            return 2
        }
        ReportWriter.writeAll(report, o.out, o.csv)
        println("${report.errors} errors, ${report.warnings} warnings in ${report.sessions.size} sessions, ${report.mornings.size} morning measurements.")
        println("Report: ${File(o.out, "report.md").path}")
        return if (report.errors > 0) 1 else 0
    } finally {
        o.passphrase?.fill('\u0000')
        work.deleteRecursively()
    }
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
            "--passphrase-file" -> {
                val f = File(args.getOrNull(++i) ?: return null)
                passphrase = runCatching { f.readLines().firstOrNull() }.getOrNull()?.toCharArray() ?: return null
            }
            "--ask-passphrase" -> passphrase = System.console()?.readPassword("Passphrase: ") ?: return null
            "-h", "--help" -> return null
            else -> if (a.startsWith("--") || backup != null) return null else backup = File(a)
        }
        i++
    }
    val b = backup ?: return null
    val name = b.name.substringBefore(".zip").ifEmpty { "backup" }
    return Options(b, out ?: File("private/inspect/$name"), csv, session, passphrase)
}
