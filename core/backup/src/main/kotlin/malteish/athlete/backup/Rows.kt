package malteish.athlete.backup

import java.util.Base64
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/** One SQLite value. */
sealed interface SqlValue {
    data object Null : SqlValue
    data class Integer(val value: Long) : SqlValue
    data class Real(val value: Double) : SqlValue
    data class Text(val value: String) : SqlValue
    class Blob(val value: ByteArray) : SqlValue {
        override fun equals(other: Any?) = other is Blob && other.value.contentEquals(value)
        override fun hashCode() = value.contentHashCode()
        override fun toString() = "Blob(${value.size})"
    }
}

/**
 * Rows codec `jsonl/1`: one JSON object per row, keyed by column name. Integers and reals are JSON numbers,
 * text is a JSON string, a blob is its Base64 (RFC 4648, with padding) as a JSON string, NULL is `null`.
 * How a value is read back depends on the column's declared type in the manifest.
 */
object RowCodec {
    const val CODEC = "jsonl/1"

    fun encode(columns: List<ColumnInfo>, values: List<SqlValue>): String {
        require(columns.size == values.size) { "column count" }
        val map = LinkedHashMap<String, JsonElement>(columns.size)
        columns.forEachIndexed { i, c ->
            map[c.name] = when (val v = values[i]) {
                SqlValue.Null -> JsonNull
                is SqlValue.Integer -> JsonPrimitive(v.value)
                is SqlValue.Real -> JsonPrimitive(v.value)
                is SqlValue.Text -> JsonPrimitive(v.value)
                is SqlValue.Blob -> JsonPrimitive(Base64.getEncoder().encodeToString(v.value))
            }
        }
        return JsonObject(map).toString()
    }

    fun decode(columns: List<ColumnInfo>, line: String): List<SqlValue> {
        val obj = try {
            Json.parseToJsonElement(line).jsonObject
        } catch (e: IllegalArgumentException) {
            throw BackupException(BackupException.Kind.CORRUPT, "row is not a JSON object", e)
        }
        if (obj.keys != columns.map { it.name }.toSet()) throw BackupException(BackupException.Kind.CORRUPT, "row columns do not match")
        return columns.map { c ->
            val e = obj.getValue(c.name)
            if (e is JsonNull) return@map SqlValue.Null
            val p = e as? JsonPrimitive ?: throw BackupException(BackupException.Kind.CORRUPT, "nested value in ${c.name}")
            when (affinity(c.type)) {
                // A number must be a JSON number: the parser would also read the string "3" as one. An integer must
                // be written as one (digits, optional minus), so 5.0000000000000001 is not silently rounded to 5;
                // a real may be written either way (released versions wrote integral reals such as 2).
                "INTEGER" -> SqlValue.Integer(p.takeUnless { it.isString }?.let(::integerToken) ?: bad(c))
                "REAL" -> SqlValue.Real(p.takeUnless { it.isString }?.doubleOrNull ?: bad(c))
                "BLOB" -> SqlValue.Blob(
                    if (p.isString) runCatching { Base64.getDecoder().decode(p.content) }.getOrElse { bad(c) } else bad(c),
                )
                "TEXT" -> if (p.isString) SqlValue.Text(p.content) else bad(c)
                else -> when {
                    p.isString -> SqlValue.Text(p.content)
                    integerToken(p) != null -> SqlValue.Integer(integerToken(p)!!)
                    else -> SqlValue.Real(p.doubleOrNull ?: bad(c))
                }
            }
        }
    }

    private val INTEGER_TOKEN = Regex("-?[0-9]+")

    /** The value of a JSON number written as a whole number (no fraction, no exponent), else null. */
    private fun integerToken(p: JsonPrimitive): Long? = p.content.takeIf { INTEGER_TOKEN.matches(it) }?.toLongOrNull()

    /** SQLite type affinity of a declared column type (sqlite.org/datatype3.html, 3.1). */
    fun affinity(declared: String): String {
        val t = declared.uppercase()
        return when {
            "INT" in t -> "INTEGER"
            "CHAR" in t || "CLOB" in t || "TEXT" in t -> "TEXT"
            "BLOB" in t || t.isEmpty() -> "BLOB"
            "REAL" in t || "FLOA" in t || "DOUB" in t -> "REAL"
            else -> "NUMERIC"
        }
    }

    private fun bad(c: ColumnInfo): Nothing = throw BackupException(BackupException.Kind.CORRUPT, "value of ${c.name} does not fit ${c.type}")
}
