package malteish.athlete.inspect

import java.time.Instant
import java.util.Base64
import malteish.athlete.backup.SqlValue

enum class Severity { ERROR, WARNING, INFO }

/** Which part of the recording chain a finding concerns. */
enum class Area { ARCHIVE, RAW, TIME, GPS, HR, SESSION, MORNING }

/**
 * One observation. [causes] are possible explanations, not diagnoses: the backup only shows what was saved, so
 * several causes usually fit the same symptom.
 */
data class Finding(
    val severity: Severity,
    val area: Area,
    /** Stable identifier of the kind of finding, e.g. `SEQ_GAP`; the tests and any later tooling key on it. */
    val code: String,
    /** Session or morning measurement id; null for archive-wide findings. */
    val subject: String?,
    val utcMs: Long?,
    val message: String,
    val causes: List<String> = emptyList(),
)

class Findings {
    val all = mutableListOf<Finding>()

    fun add(
        severity: Severity,
        area: Area,
        code: String,
        subject: String?,
        utcMs: Long?,
        message: String,
        causes: List<String> = emptyList(),
    ) {
        all += Finding(severity, area, code, subject, utcMs, message, causes)
    }
}

/**
 * One table row, read tolerantly: a column the tool does not know is ignored, one it expects but the row lacks
 * (an older or newer schema) reads as null.
 */
class Row(val values: Map<String, SqlValue>) {
    fun str(c: String): String? = when (val v = values[c]) {
        is SqlValue.Text -> v.value
        is SqlValue.Integer -> v.value.toString()
        is SqlValue.Real -> v.value.toString()
        else -> null
    }

    fun long(c: String): Long? = when (val v = values[c]) {
        is SqlValue.Integer -> v.value
        is SqlValue.Real -> v.value.toLong()
        is SqlValue.Text -> v.value.toLongOrNull()
        else -> null
    }

    fun double(c: String): Double? = when (val v = values[c]) {
        is SqlValue.Integer -> v.value.toDouble()
        is SqlValue.Real -> v.value
        is SqlValue.Text -> v.value.toDoubleOrNull()
        else -> null
    }

    fun bool(c: String): Boolean? = long(c)?.let { it != 0L }

    fun blob(c: String): ByteArray? = when (val v = values[c]) {
        is SqlValue.Blob -> v.value
        is SqlValue.Text -> runCatching { Base64.getDecoder().decode(v.value) }.getOrNull()
        else -> null
    }
}

fun iso(utcMs: Long?): String = utcMs?.let { Instant.ofEpochMilli(it).toString() } ?: "–"

/** A duration in plain words, e.g. `1 h 02 min 03 s`, `12.3 s` or `250 ms`. */
fun dur(ms: Long?): String {
    if (ms == null) return "–"
    val sign = if (ms < 0) "-" else ""
    val a = kotlin.math.abs(ms)
    return sign + when {
        a < 1_000 -> "$a ms"
        a < 60_000 -> "%.1f s".format(java.util.Locale.ROOT, a / 1000.0)
        a < 3_600_000 -> "%d min %02d s".format(a / 60_000, a / 1000 % 60)
        else -> "%d h %02d min %02d s".format(a / 3_600_000, a / 60_000 % 60, a / 1000 % 60)
    }
}

fun fmt(d: Double?, digits: Int = 1): String = d?.let { "%.${digits}f".format(java.util.Locale.ROOT, it) } ?: "–"

/** RR intervals in 1/1024 s as unsigned 16-bit little-endian values (same layout as the app's `decodeRr`). */
fun decodeRr(bytes: ByteArray?): IntArray {
    if (bytes == null) return IntArray(0)
    return IntArray(bytes.size / 2) { (bytes[2 * it].toInt() and 0xFF) or ((bytes[2 * it + 1].toInt() and 0xFF) shl 8) }
}

fun percentile(sorted: List<Double>, p: Double): Double? {
    if (sorted.isEmpty()) return null
    val i = ((sorted.size - 1) * p).let { Math.round(it).toInt() }
    return sorted[i.coerceIn(0, sorted.lastIndex)]
}

fun median(values: List<Long>): Long? = values.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }

/**
 * Runs [block]; any exception except running out of memory or an interrupt is a tool bug. It becomes an ERROR
 * finding naming [what] and [subject], and null is returned, so the rest of the report is still produced.
 */
fun <T> guarded(f: Findings, area: Area, what: String, subject: String?, block: () -> T): T? = try {
    block()
} catch (e: OutOfMemoryError) {
    throw e
} catch (e: InterruptedException) {
    throw e
} catch (e: Throwable) {
    f.add(
        Severity.ERROR, area, "CHECK_FAILED", subject, null,
        "$what failed${subject?.let { " on $it" } ?: ""}: ${e::class.java.name}: ${e.message} – tool bug, please report.",
    )
    null
}
