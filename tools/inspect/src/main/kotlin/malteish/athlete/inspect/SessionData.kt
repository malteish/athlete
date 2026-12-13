package malteish.athlete.inspect

import malteish.athlete.recording.ActiveSpan
import malteish.athlete.recording.Correction
import malteish.athlete.recording.CorrectionField
import malteish.athlete.recording.EventType
import malteish.athlete.recording.Fix
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.Interval
import malteish.athlete.recording.SessionState
import malteish.athlete.recording.SessionStateMachine
import malteish.athlete.recording.Sport
import malteish.athlete.recording.TimedEvent
import malteish.athlete.recording.activeSpans

class Ev(val seq: Long, val type: String, val utcMs: Long, val elapsedNs: Long, val detail: String?) {
    /** Written afterwards on behalf of a dead process (INTERRUPTED, STOP after an interruption): no monotonic time. */
    val synthetic: Boolean get() = elapsedNs == -1L
    val eventType: EventType? = runCatching { EventType.valueOf(type) }.getOrNull()
}

class HrRow(val seq: Long, val utcMs: Long, val elapsedNs: Long, val bpm: Int, val rr: IntArray, val contact: Boolean?) {
    /** The app's rule (SessionSummaries.toPoint): a value counts when it is above zero and contact is not reported lost. */
    val valid: Boolean get() = bpm > 0 && contact != false
    fun point() = HrPoint(utcMs, bpm, valid = valid, contact = contact)
}

class FixRow(
    val seq: Long,
    val utcMs: Long,
    val elapsedNs: Long,
    val fixTimeUtcMs: Long?,
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Float?,
    val speedMps: Float?,
    val mslAltitudeM: Double?,
    val provider: String?,
) {
    /** Same mapping as the app's `LocationFixEntity.toFix`, sequence number included (a missing one stays unknown). */
    fun fix() = Fix(utcMs, latitude, longitude, accuracyM, speedMps, mslAltitudeM, seq.takeIf { it >= 0 })
}

/** Everything stored for one session, decoded tolerantly from the table rows. */
class SessionData(val id: String, val row: Row, val backup: LoadedBackup) {
    private val b = backup
    val sportName: String? = row.str("sport")
    val sport: Sport = runCatching { Sport.valueOf(sportName!!) }.getOrDefault(Sport.OTHER)
    val outdoor: Boolean = row.bool("outdoor") ?: false
    val manual: Boolean = row.bool("manual") ?: false
    val stateName: String? = row.str("state")
    val state: SessionState? = runCatching { SessionState.valueOf(stateName!!) }.getOrNull()
    val startUtcMs: Long = row.long("start_utc_ms") ?: 0
    val endUtcMsStored: Long? = row.long("end_utc_ms")
    val lastSeq: Long? = row.long("last_seq")
    val lastPersistedUtcMs: Long? = row.long("last_persisted_utc_ms")

    val events: List<Ev> = b.rowsOf("session_event", "session_id", id)
        .map { Ev(it.long("seq") ?: -1, it.str("type") ?: "?", it.long("utc_ms") ?: 0, it.long("elapsed_ns") ?: -1, it.str("detail")) }
        .sortedBy { it.seq }
    val hr: List<HrRow> = b.rowsOf("hr_sample", "session_id", id)
        .map { HrRow(it.long("seq") ?: -1, it.long("utc_ms") ?: 0, it.long("elapsed_ns") ?: -1, (it.long("bpm") ?: 0).toInt(), decodeRr(it.blob("rr_1024")), it.bool("contact")) }
        .sortedBy { it.seq }
    /** Stored fix rows, including any whose coordinates cannot be decoded; the app counts rows, not decoded fixes. */
    val fixRowCount: Int = b.rowsOf("location_fix", "session_id", id).size
    val fixes: List<FixRow> = b.rowsOf("location_fix", "session_id", id)
        .mapNotNull {
            val lat = it.double("latitude") ?: return@mapNotNull null
            val lon = it.double("longitude") ?: return@mapNotNull null
            FixRow(
                it.long("seq") ?: -1, it.long("utc_ms") ?: 0, it.long("elapsed_ns") ?: -1, it.long("fix_time_utc_ms"), lat, lon,
                it.double("horizontal_accuracy_m")?.toFloat(), it.double("speed_mps")?.toFloat(), it.double("msl_altitude_m"), it.str("provider"),
            )
        }
        .sortedBy { it.seq }
    val rawRows: List<Row> = b.rowsOf("raw_stream", "session_id", id)
    val rawFiles: List<RawFile> = b.rawFiles.values.filter { it.sessionId == id }.sortedBy { it.channel }
    private val frameCache = HashMap<String, List<FrameInfo>>()

    /** Frame metadata of one of this session's raw files, read once per session; see [release]. */
    fun frames(r: RawFile): List<FrameInfo> = frameCache.getOrPut(r.path) { r.frames() }

    /** Drops this session's frame metadata, so the next session starts without it. */
    fun release() = frameCache.clear()
    /**
     * Raw entries of this session that cannot be trusted: named by a raw_stream row or the manifest but missing,
     * cut off or damaged. After damage without a manifest and without a complete raw_stream table, the session's
     * raw files are unknown altogether.
     */
    val rawIncomplete: List<String> = run {
        val expected = (rawRows.mapNotNull { it.str("file_name") } + b.manifest?.files.orEmpty().map { it.path }.filter { it.startsWith("raw/$id/") } +
            rawFiles.map { it.path }).distinct()
        val bad = expected.filter { !b.entryComplete(it) }
        if (b.damaged && b.manifest == null && !b.tableComplete("raw_stream")) bad + "raw/$id/ (unknown after damage)" else bad
    }

    val summary: Row? = b.rowsOf("session_summary", "session_id", id).firstOrNull()

    /** In rowid order (the file order), which is the storage order the correction layer uses. */
    val corrections: List<Correction> = b.rowsOf("session_correction", "session_id", id).withIndex()
        .mapNotNull { (i, r) ->
            val field = runCatching { CorrectionField.valueOf(r.str("field")!!) }.getOrNull() ?: return@mapNotNull null
            Correction(r.str("id") ?: "", field, r.str("value"), r.long("created_utc_ms") ?: 0, r.long("revoked_utc_ms"), i.toLong())
        }

    /** Same mapping as the app's `SessionEventEntity.toTimed`, sequence number included. */
    val timed: List<TimedEvent> = events.mapNotNull { e -> e.eventType?.let { TimedEvent(it, e.utcMs, e.seq.takeIf { s -> s >= 0 }) } }
    val live: Boolean = state != null && SessionStateMachine.isLive(state)

    /**
     * End as the app computes it (SessionSummaries.details). A live session in a backup has no running recorder,
     * so its last saved time stands in for "now".
     */
    val endUtcMs: Long = endUtcMsStored ?: lastPersistedUtcMs ?: startUtcMs
    /**
     * Active spans as the app's `SessionSummaries.timeline` computes them: bounded by time and by the sequence numbers
     * of the opening and closing events, so a fix delivered late (taken during a pause) stays out of the next span.
     */
    val spans: List<ActiveSpan> = activeSpans(timed, openEndMs = if (live) endUtcMs else null)
    val active: List<Interval> = spans.map { it.interval }

    fun eventsOf(vararg types: EventType) = events.filter { it.eventType in types }

    /** Seconds since the session start, for readable times in the report. */
    fun rel(utcMs: Long?): String = utcMs?.let { "${iso(it)} (+${dur(it - startUtcMs)})" } ?: "–"
}
