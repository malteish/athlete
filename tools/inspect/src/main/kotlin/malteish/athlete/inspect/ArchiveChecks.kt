package malteish.athlete.inspect

import malteish.athlete.backup.Manifest
import malteish.athlete.recording.RawStreamCodec

/** Archive level (check 1): manifest, versions, checksums, references between tables. */
object ArchiveChecks {
    fun run(b: LoadedBackup, f: Findings): Map<String, Any?> {
        val m = b.manifest
        val stats = LinkedHashMap<String, Any?>()
        stats["file"] = b.source.name
        stats["encrypted"] = b.encrypted
        stats["strictCheck"] = b.strictError?.let { "FAILED: ${it.kind}: ${it.message}" } ?: "passed"
        stats["entries"] = b.entries.size
        stats["unpackedBytes"] = b.entries.values.sumOf { it.bytes }
        if (m != null) {
            stats["format"] = "${m.format} ${m.formatVersion}"
            stats["created"] = iso(m.createdUtcMs)
            stats["app"] = "${m.app.applicationId} ${m.app.versionName} (${m.app.versionCode})"
            stats["schemaVersion"] = m.database.schemaVersion
            stats["codecs"] = m.codecs.entries.joinToString(", ") { "${it.key}=${it.value}" }
            manifest(b, m, f)
        }
        stats["tables"] = b.tables.entries.map { (name, rows) ->
            linkedMapOf("table" to name, "rows" to rows.size, "manifestRows" to m?.database?.tables?.firstOrNull { it.name == name }?.rows)
        }
        references(b, f)
        rawRows(b, f)
        return stats
    }

    private fun manifest(b: LoadedBackup, m: Manifest, f: Findings) {
        if (m.format != Manifest.FORMAT || m.formatVersion != Manifest.FORMAT_VERSION) {
            f.add(Severity.ERROR, Area.ARCHIVE, "FORMAT_UNKNOWN", null, null, "Format ${m.format} version ${m.formatVersion}; this tool knows ${Manifest.FORMAT} ${Manifest.FORMAT_VERSION}.")
        }
        val raw = m.codecs["raw"]
        if (raw != null && raw != RawStreamCodec.CODEC) {
            f.add(Severity.ERROR, Area.ARCHIVE, "CODEC_UNKNOWN", null, null, "Raw codec $raw; this tool knows ${RawStreamCodec.CODEC}.")
        }
        val listed = m.files.associateBy { it.path }
        if (listed.size != m.files.size) f.add(Severity.ERROR, Area.ARCHIVE, "MANIFEST_DUPLICATE", null, null, "The manifest lists an entry twice.")
        for ((path, e) in b.entries) {
            val l = listed[path]
            if (l == null) {
                f.add(Severity.ERROR, Area.ARCHIVE, "ENTRY_UNLISTED", null, null, "$path is in the archive but not in the manifest.")
            } else if (l.bytes != e.bytes || !l.sha256.equals(e.sha256, ignoreCase = true)) {
                f.add(
                    Severity.ERROR, Area.ARCHIVE, "CHECKSUM_MISMATCH", null, null,
                    "$path: ${e.bytes} bytes, manifest says ${l.bytes}; SHA-256 ${if (l.sha256.equals(e.sha256, true)) "matches" else "differs"}.",
                    listOf("damage after writing", "the entry was changed by hand"),
                )
            }
        }
        val missing = listed.keys - b.entries.keys
        if (missing.isNotEmpty()) {
            f.add(Severity.ERROR, Area.ARCHIVE, "ENTRY_MISSING", null, null, "${missing.size} entries listed in the manifest are missing, e.g. ${missing.first()}.")
        }
        for (t in m.database.tables) {
            if (t.file !in b.entries) f.add(Severity.ERROR, Area.ARCHIVE, "TABLE_MISSING", null, null, "Rows of table ${t.name} (${t.file}) are missing.")
        }
    }

    /** The same references the app checks before a restore (DatabaseDump.referenceProblem) plus raw files. */
    private fun references(b: LoadedBackup, f: Findings) {
        fun orphans(table: String, column: String, parents: Set<String?>, parentName: String, parentTable: String) {
            // A parent table that was not recovered completely would make intact children look orphaned.
            if (!b.tableComplete(parentTable)) return
            val rows = b.tables[table] ?: return
            if (rows.none { it.values.containsKey(column) }) return
            val bad = rows.filter { it.str(column) !in parents }
            if (bad.isNotEmpty()) {
                f.add(
                    Severity.ERROR, Area.ARCHIVE, "REFERENCE_BROKEN", bad.first().str(column), null,
                    "$table: ${bad.size} rows point to a missing $parentName (e.g. $column=${bad.first().str(column)}). The app refuses to restore this.",
                    listOf("a deletion that did not remove dependent rows", "rows written after their parent was deleted"),
                )
            }
        }
        if ("session" in b.tables) {
            val sessions = b.table("session").map { it.str("id") }.toSet()
            for (t in b.tables.keys) if (t != "session") orphans(t, "session_id", sessions, "session", "session")
        }
        if ("morning_measurement" in b.tables) {
            val ids = b.table("morning_measurement").map { it.str("id") }.toSet()
            for (t in b.tables.keys) orphans(t, "measurement_id", ids, "morning measurement", "morning_measurement")
        }
        if ("strength_workout" in b.tables) {
            val ids = b.table("strength_workout").map { it.str("id") }.toSet()
            for (t in listOf("strength_entry", "strength_set", "strength_correction")) orphans(t, "workout_id", ids, "strength workout", "strength_workout")
        }
        if ("strength_entry" in b.tables) orphans("strength_set", "entry_id", b.table("strength_entry").map { it.str("id") }.toSet(), "exercise entry", "strength_entry")
        if ("strength_template" in b.tables) {
            orphans("strength_template_item", "template_id", b.table("strength_template").map { it.str("id") }.toSet(), "strength template", "strength_template")
        }
        if ("morning_protocol" in b.tables) {
            orphans("morning_measurement", "protocol_version", b.table("morning_protocol").map { it.str("version") }.toSet(), "morning protocol", "morning_protocol")
        }
    }

    /** `raw_stream` rows against raw entries, both ways (counters are compared per session in [RawChecks]). */
    private fun rawRows(b: LoadedBackup, f: Findings) {
        val named = b.table("raw_stream").mapNotNull { it.str("file_name") }.toSet()
        for (r in b.table("raw_stream")) {
            val file = r.str("file_name")
            // After damage a file that was not reached is unknown, not missing; it is listed as unrecovered instead.
            if (file !in b.entries && !b.damaged && (file == null || file !in b.incomplete)) {
                f.add(
                    Severity.ERROR, Area.RAW, "RAW_FILE_MISSING", r.str("session_id"), null,
                    "raw_stream row for channel ${r.str("channel")} names $file, which is not in the archive. The app refuses to restore this.",
                    listOf("the raw file was deleted or never created although its row was committed", "backup creation failed to copy it"),
                )
            }
        }
        if (!b.tableComplete("raw_stream")) return
        for (path in b.rawFiles.keys - named) {
            val raw = b.rawFiles.getValue(path)
            f.add(
                Severity.WARNING, Area.RAW, "RAW_FILE_UNREGISTERED", raw.sessionId, raw.frames.firstOrNull()?.receivedUtcMs,
                "$path (${raw.frames.size} frames) has no raw_stream row.",
                listOf(
                    "raw frames are written before the database transaction; the process died or the write failed before the first batch with this channel was committed",
                    "the session row exists but the raw_stream row was removed",
                ),
            )
        }
    }
}
