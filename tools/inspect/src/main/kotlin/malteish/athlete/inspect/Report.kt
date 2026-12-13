package malteish.athlete.inspect

import java.io.File
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class Report(
    val source: File,
    val generatedUtcMs: Long,
    val archive: Map<String, Any?>,
    val sessions: List<SessionResult>,
    val mornings: List<Pair<String, Map<String, Any?>>>,
    val findings: List<Finding>,
    /** What could not be recovered from a damaged archive; empty when the report is complete. */
    val partial: List<String> = emptyList(),
) {
    val errors get() = findings.count { it.severity == Severity.ERROR }
    val warnings get() = findings.count { it.severity == Severity.WARNING }
}

const val LIMITS_NOTE =
    "A clean result cannot prove that the phone never lost data. The backup holds only what was saved: values lost " +
        "before saving (for example in the last seconds before a process death), notifications the strap never sent and " +
        "fixes the location service never delivered leave no trace unless they show up as gaps in time or sequence " +
        "numbers. Sequence numbers reveal losses only between saved items. Possible causes listed below are " +
        "candidates, not diagnoses."

object ReportWriter {
    fun writeAll(r: Report, out: SafeOutput, csv: Boolean) {
        out.writeText("report.md", markdown(r))
        out.writeText("report.json", Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), json(r)))
        if (csv) Csv.write(r, out)
    }

    fun json(r: Report): JsonElement = toJson(
        linkedMapOf(
            "tool" to "athlete-inspect",
            "source" to r.source.name,
            "generated" to Instant.ofEpochMilli(r.generatedUtcMs).toString(),
            "note" to LIMITS_NOTE,
            "partial" to r.partial.isNotEmpty(),
            "notRecovered" to r.partial,
            "counts" to linkedMapOf("error" to r.errors, "warning" to r.warnings, "info" to r.findings.count { it.severity == Severity.INFO }),
            "archive" to r.archive,
            "findings" to r.findings.map {
                linkedMapOf(
                    "severity" to it.severity.name, "area" to it.area.name, "code" to it.code, "subject" to it.subject,
                    "utcMs" to it.utcMs, "time" to it.utcMs?.let(::iso), "message" to it.message, "possibleCauses" to it.causes,
                )
            },
            "sessions" to r.sessions.map { linkedMapOf<String, Any?>("id" to it.data.id) + it.stats },
            "morningMeasurements" to r.mornings.map { (id, m) -> linkedMapOf<String, Any?>("id" to id) + m },
        ),
    )

    private fun toJson(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is JsonElement -> v
        is Map<*, *> -> JsonObject(v.entries.associate { it.key.toString() to toJson(it.value) })
        is Iterable<*> -> JsonArray(v.map { toJson(it) })
        is Boolean -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        else -> JsonPrimitive(v.toString())
    }

    fun markdown(r: Report): String = buildString {
        appendLine("# Backup inspection: ${r.source.name}")
        appendLine()
        appendLine("Generated ${iso(r.generatedUtcMs)} by `tools/inspect`.")
        appendLine()
        if (r.partial.isNotEmpty()) {
            appendLine("> **PARTIAL REPORT: the archive is damaged.** Checks that read anything listed here are marked")
            appendLine("> \"not evaluated\" and raise no findings, because missing rows would look like recording faults.")
            r.partial.forEach { appendLine("> - $it") }
            appendLine()
        }
        appendLine("> **Limits.** $LIMITS_NOTE")
        appendLine()
        appendLine("**${r.errors} errors, ${r.warnings} warnings, ${r.findings.count { it.severity == Severity.INFO }} notes** " +
            "in ${r.sessions.size} sessions and ${r.mornings.size} morning measurements.")
        appendLine()
        val byArea = r.findings.groupBy { it.area }
        if (byArea.isNotEmpty()) {
            appendLine("| Area | Errors | Warnings | Notes |")
            appendLine("|---|---|---|---|")
            for ((area, list) in byArea.toSortedMap()) {
                appendLine("| $area | ${list.count { it.severity == Severity.ERROR }} | ${list.count { it.severity == Severity.WARNING }} | ${list.count { it.severity == Severity.INFO }} |")
            }
            appendLine()
        }
        appendLine("## Findings")
        appendLine()
        if (r.findings.isEmpty()) appendLine("None.")
        for (sev in Severity.entries) {
            val list = r.findings.filter { it.severity == sev }
            if (list.isEmpty()) continue
            val title = when (sev) { Severity.ERROR -> "Errors"; Severity.WARNING -> "Warnings"; Severity.INFO -> "Notes" }
            appendLine("### $title (${list.size})")
            appendLine()
            for (f in list) {
                append("- **${f.code}** [${f.area}]")
                f.subject?.let { append(" `$it`") }
                f.utcMs?.let { append(" at ${iso(it)}") }
                appendLine(": ${f.message}")
                if (f.causes.isNotEmpty()) appendLine("  - possible causes: ${f.causes.joinToString("; ")}")
            }
            appendLine()
        }
        appendLine("## Archive")
        appendLine()
        render(this, r.archive, 0)
        appendLine()
        for (s in r.sessions) {
            appendLine("## Session `${s.data.id.replace("`", "'")}`")
            appendLine()
            for ((group, value) in s.stats) {
                appendLine("### $group")
                appendLine()
                render(this, value, 0)
                appendLine()
            }
        }
        for ((id, m) in r.mornings) {
            appendLine("## Morning measurement `${id.replace("`", "'")}`")
            appendLine()
            render(this, m, 0)
            appendLine()
        }
    }

    /** Maps become bullet lists, lists of maps become tables, everything else a plain value. */
    private fun render(sb: StringBuilder, value: Any?, depth: Int) {
        val pad = "  ".repeat(depth)
        when (value) {
            is Map<*, *> -> for ((k, v) in value) {
                when {
                    v is Map<*, *> && v.isNotEmpty() -> { sb.appendLine("$pad- $k:"); render(sb, v, depth + 1) }
                    v is List<*> && v.isNotEmpty() -> {
                        sb.appendLine("$pad- $k:")
                        if (v.all { it is Map<*, *> }) { sb.appendLine(); table(sb, v.filterIsInstance<Map<*, *>>(), depth + 1); sb.appendLine() } else render(sb, v, depth + 1)
                    }
                    v is Collection<*> || v is Map<*, *> -> sb.appendLine("$pad- $k: none")
                    else -> sb.appendLine("$pad- $k: ${v ?: "–"}")
                }
            }
            is List<*> -> if (value.all { it is Map<*, *> }) table(sb, value.filterIsInstance<Map<*, *>>(), depth) else value.forEach { sb.appendLine("$pad- $it") }
            else -> sb.appendLine("$pad$value")
        }
    }

    private fun table(sb: StringBuilder, rows: List<Map<*, *>>, depth: Int) {
        val pad = "  ".repeat(depth)
        val keys = rows.flatMap { it.keys }.distinct()
        sb.appendLine(pad + keys.joinToString(" | ", "| ", " |"))
        sb.appendLine(pad + keys.joinToString("|", "|", "|") { "---" })
        for (row in rows) sb.appendLine(pad + keys.joinToString(" | ", "| ", " |") { k -> cell(row[k]) })
    }

    private fun cell(v: Any?): String = when (v) {
        null -> "–"
        is Map<*, *> -> v.entries.joinToString(", ") { "${it.key}=${it.value}" }
        else -> v.toString().replace("|", "\\|")
    }
}

/** Opt-in CSV dumps (`--csv`): findings, one row per session, and per session the stored series. Rows are streamed. */
object Csv {
    private val CHANNEL = Regex("^[a-z0-9_]{1,32}$")

    fun write(r: Report, out: SafeOutput) {
        file(out, "csv/findings.csv", listOf("severity", "area", "code", "subject", "utc", "message", "possible_causes"), r.findings.asSequence().map {
            listOf(it.severity, it.area, it.code, it.subject, it.utcMs?.let(::iso), it.message, it.causes.joinToString("; "))
        })
        file(out, "csv/sessions.csv", listOf("id", "folder", "sport", "outdoor", "manual", "state", "start", "end", "events", "hr_samples", "fixes"), r.sessions.asSequence().map { s ->
            val d = s.data
            listOf(d.id, SafeOutput.safeName(d.id), d.sportName, d.outdoor, d.manual, d.stateName, iso(d.startUtcMs), iso(d.endUtcMsStored), d.events.size, d.hr.size, d.fixes.size)
        })
        for (s in r.sessions) {
            val d = s.data
            // The id comes from the archive: only a plain UUID is used as a folder name, anything else is hashed.
            val sd = "csv/" + SafeOutput.safeName(d.id)
            file(out, "$sd/events.csv", listOf("seq", "type", "utc_ms", "utc", "elapsed_ns", "synthetic", "detail"), d.events.asSequence().map {
                listOf(it.seq, it.type, it.utcMs, iso(it.utcMs), it.elapsedNs, it.synthetic, it.detail)
            })
            file(out, "$sd/hr.csv", listOf("seq", "utc_ms", "elapsed_ns", "bpm", "contact", "valid", "rr_ms"), d.hr.asSequence().map {
                listOf(it.seq, it.utcMs, it.elapsedNs, it.bpm, it.contact, it.valid, it.rr.joinToString(" ") { v -> "%.1f".format(java.util.Locale.ROOT, v * 1000.0 / 1024) })
            })
            if (d.fixes.isNotEmpty()) {
                file(
                    out, "$sd/gps.csv",
                    listOf("seq", "utc_ms", "elapsed_ns", "fix_time_utc_ms", "latitude", "longitude", "accuracy_m", "speed_mps", "provider", "filter_v${s.filterVersion}"),
                    s.fixDecisions.asSequence().map { (f, decision) -> listOf(f.seq, f.utcMs, f.elapsedNs, f.fixTimeUtcMs, f.latitude, f.longitude, f.accuracyM, f.speedMps, f.provider, decision) },
                )
            }
            for (raw in d.rawFiles) {
                if (!CHANNEL.matches(raw.channel)) continue
                file(
                    out, "$sd/raw_${raw.channel}_frames.csv",
                    listOf("seq", "received_elapsed_ns", "received_utc_ms", "samples", "axes", "first_sensor_ts_ns", "last_sensor_ts_ns", "min_dt_ns", "max_dt_ns", "payload_sha256"),
                    raw.frames().asSequence().map { listOf(it.seq, it.receivedElapsedNs, it.receivedUtcMs, it.samples, it.axes, it.firstTsNs, it.lastTsNs, it.minDtNs, it.maxDtNs, it.digest) },
                )
            }
        }
    }

    private fun file(out: SafeOutput, path: String, header: List<String>, rows: Sequence<List<Any?>>) {
        out.open(path).bufferedWriter().use { w ->
            w.write(header.joinToString(",") + "\n")
            for (row in rows) w.write(row.joinToString(",") { escape(it) } + "\n")
        }
    }

    private fun escape(v: Any?): String {
        val s = v?.toString() ?: ""
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }
}
