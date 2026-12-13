package malteish.athlete.inspect

import kotlin.math.abs
import malteish.athlete.backup.ArchivePaths
import malteish.athlete.hrv.HrvParams
import malteish.athlete.hrv.MorningParams
import malteish.athlete.hrv.RrCorrectionParams
import malteish.athlete.hrv.RrNotification
import malteish.athlete.hrv.analyseMorning

/**
 * Check 7: one morning measurement. Rows are read tolerantly; columns added by later schema versions are ignored.
 * The app's MeasurementState names are RECORDING, COMPLETE and INTERRUPTED.
 */
class MorningInspector(private val b: LoadedBackup, private val m: Row, private val f: Findings) {
    private val id = m.str("id") ?: "?"

    private fun add(sev: Severity, code: String, utcMs: Long?, message: String, causes: List<String> = emptyList()) =
        f.add(sev, Area.MORNING, code, id, utcMs, message, causes)

    fun run(): Map<String, Any?> {
        // Every check below reads these tables; after archive damage an unrecovered one would look like a fault.
        val missing = listOf("morning_protocol", "morning_hr_sample", "morning_result").filter { !b.tableComplete(it) }
        if (missing.isNotEmpty()) {
            return linkedMapOf("start" to iso(m.long("start_utc_ms")), "state" to m.str("state"), "checks" to "not evaluated (archive damaged: ${missing.joinToString { ArchivePaths.table(it) }} incomplete)")
        }
        val state = m.str("state")
        val start = m.long("start_utc_ms") ?: 0
        val ws = m.long("window_start_utc_ms") ?: start
        val we = m.long("window_end_utc_ms") ?: ws
        val end = m.long("end_utc_ms")
        val protocolVersion = m.long("protocol_version")
        val protocol = b.table("morning_protocol").firstOrNull { it.long("version") == protocolVersion }
        val samples = b.rowsOf("morning_hr_sample", "measurement_id", id).sortedBy { it.long("seq") ?: 0 }
        val out = linkedMapOf<String, Any?>(
            "start" to iso(start), "state" to state, "protocolVersion" to protocolVersion,
            "window" to "${iso(ws)} … ${iso(we)} (${dur(we - ws)})", "end" to iso(end), "samples" to samples.size,
        )
        if (state == "RECORDING") {
            add(Severity.WARNING, "MORNING_ORPHANED", start, "Measurement still in state RECORDING in a backup.", listOf("the app died during the measurement and has not been opened since"))
        }
        if (protocol != null) {
            val stab = (protocol.long("stabilisation_s") ?: 0) * 1000
            val meas = (protocol.long("measurement_s") ?: 0) * 1000
            out["protocol"] = "${protocol.str("posture")}, ${protocol.str("breathing")}, ${dur(stab)} + ${dur(meas)}"
            if (abs((ws - start) - stab) > 1_000 || abs((we - ws) - meas) > 1_000) {
                add(
                    Severity.WARNING, "MORNING_WINDOW", start,
                    "Window starts ${dur(ws - start)} after the start and lasts ${dur(we - ws)}; protocol v$protocolVersion says ${dur(stab)} and ${dur(meas)}.",
                    listOf("the protocol row was changed after the measurement (rows should never change)", "the window was fixed from another protocol version"),
                )
            }
        } else {
            add(Severity.WARNING, "MORNING_PROTOCOL_MISSING", start, "Protocol version $protocolVersion not found.")
        }
        if (state == "COMPLETE" && end != null && end < we) {
            add(Severity.WARNING, "MORNING_ENDED_EARLY", end, "Marked COMPLETE but ended ${dur(we - end)} before its window end.", listOf("the wall clock jumped during the measurement"))
        }
        // Sequence numbers: one counter per measurement.
        val seqs = samples.mapNotNull { it.long("seq") }
        val gaps = seqs.zipWithNext().count { (a, c) -> c > a + 1 } + (if ((seqs.firstOrNull() ?: 1) > 1) 1 else 0)
        if (gaps > 0) add(Severity.WARNING, "MORNING_SEQ_GAP", start, "$gaps gaps in the sample sequence numbers.", listOf("values numbered but not saved", "rows deleted"))
        val last = m.long("last_seq")
        if (last != null && seqs.isNotEmpty() && last != seqs.max()) {
            add(Severity.INFO, "MORNING_LAST_SEQ", start, "last_seq $last, highest sample seq ${seqs.max()}.")
        }
        val times = samples.mapNotNull { it.long("utc_ms") }.sorted()
        val inWindow = times.filter { it in ws until we }
        val bounds = listOf(ws) + inWindow + listOf(minOf(we, end ?: we))
        val holes = bounds.zipWithNext().filter { (a, c) -> c - a > 3_000 }
        out["receiptGapsInWindow"] = holes.map { (a, c) -> "${dur(a - ws)} into the window: ${dur(c - a)}" }
        if (holes.isNotEmpty()) {
            add(Severity.WARNING, "MORNING_HR_GAP", holes.first().first, "${holes.size} gaps over 3 s without a notification inside the window (longest ${dur(holes.maxOf { it.second - it.first })}).", listOf("strap connection lost", "poor contact"))
        }
        val notifications = samples.map { RrNotification(it.long("utc_ms") ?: 0, decodeRr(it.blob("rr_1024")), it.bool("contact")) }
        out["contactFalse"] = notifications.count { it.contact == false }
        val windowNotes = notifications.filter { it.utcMs in ws until we }.sortedBy { it.utcMs }
        if (windowNotes.size > 1) {
            val span = windowNotes.last().utcMs - windowNotes.first().utcMs
            val sum = windowNotes.drop(1).sumOf { it.rr1024.sum() } * 1000.0 / 1024.0
            out["rrSumRatio"] = if (span > 0) fmt(sum / span, 3) else null
        }
        val result = analyseMorning(notifications, ws, we, completed = state == "COMPLETE")
        out["recomputed"] = linkedMapOf(
            "validity" to result.validity.name, "restingHrValid" to result.restingHrValid,
            "rmssdMs" to fmt(result.rmssdMs, 2), "artefactPercent" to fmt(result.correction.artifactPercent),
            "longestStretch" to dur(result.correction.longestSegmentMs.toLong()),
        )
        if (result.validity.name != "VALID") {
            add(Severity.INFO, "MORNING_NOT_VALID", start, "Recomputed validity ${result.validity} (artefacts ${fmt(result.correction.artifactPercent)} %, longest stretch ${dur(result.correction.longestSegmentMs.toLong())}).")
        }
        val stored = b.rowsOf("morning_result", "measurement_id", id).firstOrNull()
        if (stored == null) {
            if (state != "RECORDING") add(Severity.WARNING, "MORNING_RESULT_MISSING", end, "Ended measurement without a stored result.", listOf("the app died before the result was computed; it is recomputed on the next start"))
        } else {
            val versions = Triple(stored.long("correction_version"), stored.long("hrv_version"), stored.long("morning_version"))
            val current = Triple(RrCorrectionParams.VERSION.toLong(), HrvParams.VERSION.toLong(), MorningParams.VERSION.toLong())
            out["stored"] = linkedMapOf(
                "validity" to stored.str("validity"), "rmssdMs" to fmt(stored.double("rmssd_ms"), 2), "artefactPercent" to fmt(stored.double("artifact_percent")),
                "versions" to "${versions.first}/${versions.second}/${versions.third}", "currentVersions" to "${current.first}/${current.second}/${current.third}",
            )
            if (versions != current) {
                add(Severity.INFO, "MORNING_RESULT_OUTDATED", start, "Stored result from method versions ${versions.toList()}, current ${current.toList()}; the app recomputes it on start.")
            } else {
                val rmssdDiff = (stored.double("rmssd_ms") ?: Double.NaN) - (result.rmssdMs ?: Double.NaN)
                val same = stored.str("validity") == result.validity.name &&
                    (stored.double("rmssd_ms") == null && result.rmssdMs == null || abs(rmssdDiff) < 1e-6)
                if (!same) {
                    add(
                        Severity.WARNING, "MORNING_RESULT_MISMATCH", start,
                        "Stored result (${stored.str("validity")}, RMSSD ${fmt(stored.double("rmssd_ms"), 2)}) differs from a recomputation (${result.validity}, ${fmt(result.rmssdMs, 2)}) with the same method versions.",
                        listOf("samples changed after the result was stored", "the method changed without a new version"),
                    )
                }
            }
        }
        return out
    }
}
