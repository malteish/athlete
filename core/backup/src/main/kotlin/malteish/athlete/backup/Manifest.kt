package malteish.athlete.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * `manifest.json` of a full backup (spec 4, Sicherung 1: format and codec versions, sizes and checksums).
 * Field names are part of the documented format, docs/formats/backup-format.md.
 */
@Serializable
data class Manifest(
    val format: String = FORMAT,
    val formatVersion: Int = FORMAT_VERSION,
    val createdUtcMs: Long,
    val app: AppInfo,
    val database: DatabaseInfo,
    /** Codec of every kind of content, e.g. `"rows": "jsonl/1"`, `"raw": "athraw/1"`. */
    val codecs: Map<String, String>,
    /** Every other entry of the archive, with its unpacked size and SHA-256. */
    val files: List<FileEntry>,
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val FORMAT = "athlete-backup"
        const val FORMAT_VERSION = 1
        const val FILE_NAME = "manifest.json"
        private val json = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

        fun decode(text: String): Manifest = try {
            json.decodeFromString(serializer(), text)
        } catch (e: IllegalArgumentException) {
            throw BackupException(BackupException.Kind.CORRUPT, "manifest unreadable: ${e.message}", e)
        }
    }
}

@Serializable
data class AppInfo(val applicationId: String, val versionName: String, val versionCode: Int)

@Serializable
data class DatabaseInfo(
    /** SQLite `user_version`, i.e. the Room schema version. */
    val schemaVersion: Int,
    val tables: List<TableInfo>,
)

@Serializable
data class TableInfo(
    val name: String,
    /** `CREATE TABLE` statement as stored by SQLite. */
    val createSql: String,
    val indexSql: List<String> = emptyList(),
    val columns: List<ColumnInfo>,
    val rows: Long,
    /** Archive path of the table's rows, one JSON object per line. */
    val file: String,
)

@Serializable
data class ColumnInfo(val name: String, val type: String)

@Serializable
data class FileEntry(val path: String, val bytes: Long, val sha256: String)
