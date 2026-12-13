package malteish.athlete.inspect

import java.io.ByteArrayInputStream
import java.io.File
import malteish.athlete.backup.AppInfo
import malteish.athlete.backup.ArchivePaths
import malteish.athlete.backup.BackupArchiveWriter
import malteish.athlete.backup.ColumnInfo
import malteish.athlete.backup.DatabaseInfo
import malteish.athlete.backup.Manifest
import malteish.athlete.backup.RowCodec
import malteish.athlete.backup.SqlValue
import malteish.athlete.backup.TableInfo
import malteish.athlete.hrv.HrvParams
import malteish.athlete.hrv.MorningParams
import malteish.athlete.hrv.RrCorrectionParams
import malteish.athlete.hrv.RrNotification
import malteish.athlete.hrv.analyseMorning
import malteish.athlete.recording.Correction
import malteish.athlete.recording.CorrectionField
import malteish.athlete.recording.CorrectionLayer
import malteish.athlete.recording.EventType
import malteish.athlete.recording.Fix
import malteish.athlete.recording.HrPoint
import malteish.athlete.recording.RawFrame
import malteish.athlete.recording.RawStreamCodec
import malteish.athlete.recording.Sport
import malteish.athlete.recording.TimedEvent
import malteish.athlete.recording.TrackBuilder
import malteish.athlete.recording.TrackFilterParams
import malteish.athlete.recording.activeSpans
import malteish.athlete.recording.hrStats
import malteish.athlete.recording.totalMs

/** Faults that can be injected into the synthetic session. */
data class Faults(
    val seqGap: Boolean = false,
    val duplicateFrame: Boolean = false,
    val clockJump: Boolean = false,
    val gpsGap: Boolean = false,
    val hrDropout: Boolean = false,
    /** Pause from 100 s to 160 s; no heart rate from 98 s to 162 s (3 s on each side, inside active time). */
    val pauseWithoutHr: Boolean = false,
    /** No heart rate in the last 11 s before the stop. */
    val trailingSilence: Boolean = false,
    /** At 300 s a notification without RR intervals, then every notification carries twice the RR intervals. */
    val rrEmptyThenDoubled: Boolean = false,
    /** The ECG frame at 200 s is stored twice with the same number but different samples. */
    val conflictingDuplicate: Boolean = false,
    val summaryVersion: Int = 2,
    /** The strap delivers its first value only after this many seconds. */
    val hrLateS: Int = 0,
    /** The first GPS fix comes only after this many seconds. */
    val gpsLateS: Int = 0,
    /** An additional manual session with this id (to test hostile ids from the archive). */
    val extraSessionId: String? = null,
    /**
     * Pause from 100 s to 160 s with heart rate going on. The fixes taken at 97.8, 98.8 and 99.8 s are held back and
     * delivered after the PAUSE event (higher sequence numbers, older times); one more fix, at the position of the
     * 96.8 s fix, shares the PAUSE millisecond but is delivered before it. The app keeps the late ones out of the
     * track and the one in the closing millisecond in it; a timestamp-only replay does the opposite.
     */
    val lateFix: Boolean = false,
    /** An outdoor session without any stored fix (not expected; possible after external damage). */
    val noFixes: Boolean = false,
    /** Stored distance of the summary row instead of the recomputed one (a kept or old figure). */
    val summaryDistanceM: Double? = null,
    /** The summary row's active time is one minute off (an old row computed from other data). */
    val staleSummary: Boolean = false,
    val corrections: List<SynthCorrection> = emptyList(),
)

class SynthCorrection(val field: CorrectionField, val value: String?, val revoked: Boolean = false)

/**
 * A synthetic, made-up backup built in code: one 10-minute outdoor run with heart rate, RR intervals, GPS and
 * ECG, recorded the way the app's RecordingEngine stores it, plus one morning measurement. No real data.
 */
object SyntheticBackup {
    const val SESSION = "01900000-0000-7000-8000-000000000001"
    const val MORNING = "01900000-0000-7000-8000-0000000000aa"
    private const val T0 = 1_765_000_000_000L
    private const val E0 = 5_000_000_000_000L
    private const val SENSOR0 = 820_000_000_000_000_000L
    private const val ECG_RATE = 130.0
    private const val DURATION_S = 600

    private val columns = mapOf(
        "session" to "id TEXT,sport TEXT,outdoor INTEGER,state TEXT,start_utc_ms INTEGER,end_utc_ms INTEGER,time_zone TEXT,local_date TEXT,last_seq INTEGER,last_persisted_utc_ms INTEGER,sensor_id TEXT,sensor_name TEXT,manual INTEGER,program TEXT",
        "session_event" to "session_id TEXT,seq INTEGER,type TEXT,utc_ms INTEGER,elapsed_ns INTEGER,detail TEXT",
        "hr_sample" to "session_id TEXT,seq INTEGER,utc_ms INTEGER,elapsed_ns INTEGER,bpm INTEGER,rr_1024 BLOB,contact INTEGER",
        "location_fix" to "session_id TEXT,seq INTEGER,utc_ms INTEGER,elapsed_ns INTEGER,fix_time_utc_ms INTEGER,latitude REAL,longitude REAL,altitude_m REAL,msl_altitude_m REAL,horizontal_accuracy_m REAL,vertical_accuracy_m REAL,speed_mps REAL,speed_accuracy_mps REAL,bearing_deg REAL,provider TEXT",
        "raw_stream" to "session_id TEXT,channel TEXT,file_name TEXT,codec TEXT,settings TEXT,frame_count INTEGER,sample_count INTEGER,byte_count INTEGER",
        "session_summary" to "session_id TEXT,algorithm_version INTEGER,computed_utc_ms INTEGER,elapsed_ms INTEGER,active_ms INTEGER,distance_m REAL,avg_hr REAL,max_hr INTEGER,hr_valid_ms INTEGER",
        "session_correction" to "id TEXT,session_id TEXT,field TEXT,value TEXT,created_utc_ms INTEGER,revoked_utc_ms INTEGER",
        "morning_protocol" to "version INTEGER,created_utc_ms INTEGER,posture TEXT,timing TEXT,breathing TEXT,paced_breaths_per_min REAL,stabilisation_s INTEGER,measurement_s INTEGER",
        "morning_measurement" to "id TEXT,protocol_version INTEGER,state TEXT,start_utc_ms INTEGER,window_start_utc_ms INTEGER,window_end_utc_ms INTEGER,end_utc_ms INTEGER,time_zone TEXT,local_date TEXT,last_seq INTEGER,last_persisted_utc_ms INTEGER,sensor_id TEXT,sensor_name TEXT,note TEXT",
        "morning_hr_sample" to "measurement_id TEXT,seq INTEGER,utc_ms INTEGER,elapsed_ns INTEGER,bpm INTEGER,rr_1024 BLOB,contact INTEGER",
        "morning_result" to "measurement_id TEXT,correction_version INTEGER,hrv_version INTEGER,morning_version INTEGER,computed_utc_ms INTEGER,validity TEXT,resting_hr_valid INTEGER,resting_hr_bpm REAL,rmssd_ms REAL,ln_rmssd REAL,sdnn_ms REAL,mean_nn_ms REAL,received_count INTEGER,analysed_count INTEGER,corrected_count INTEGER,missed_count INTEGER,extra_count INTEGER,long_count INTEGER,short_count INTEGER,removed_count INTEGER,no_contact_count INTEGER,short_segment_count INTEGER,artifact_percent REAL,valid_ms REAL,longest_ms REAL",
    ).mapValues { (_, spec) -> spec.split(',').map { ColumnInfo(it.substringBefore(' '), it.substringAfter(' ')) } }

    private val tables = columns.keys.associateWith { mutableListOf<Map<String, Any?>>() }

    private fun rr(vararg ms: Int): ByteArray = ms.flatMap { v -> val u = Math.round(v * 1024 / 1000.0).toInt(); listOf(u.toByte(), (u shr 8).toByte()) }.toByteArray()

    private fun value(c: ColumnInfo, v: Any?): SqlValue = when (v) {
        null -> SqlValue.Null
        is Boolean -> SqlValue.Integer(if (v) 1 else 0)
        is Int -> SqlValue.Integer(v.toLong())
        is Long -> SqlValue.Integer(v)
        is Float -> SqlValue.Real(v.toDouble())
        is Double -> SqlValue.Real(v)
        is ByteArray -> SqlValue.Blob(v)
        else -> SqlValue.Text(v.toString())
    }

    /** Writes the backup to [file]; returns the file. */
    fun write(file: File, faults: Faults = Faults(), passphrase: CharArray? = null): File {
        tables.values.forEach { it.clear() }
        val ecg = buildSession(faults)
        buildMorning()
        file.outputStream().use { out ->
            BackupArchiveWriter(out, passphrase, iterations = 1_000).use { w ->
                val infos = columns.map { (name, cols) ->
                    val rows = tables.getValue(name)
                    w.write(ArchivePaths.table(name)) { o ->
                        rows.forEach { r -> o.write((RowCodec.encode(cols, cols.map { c -> value(c, r[c.name]) }) + "\n").toByteArray()) }
                    }
                    TableInfo(name, "CREATE TABLE `$name` (…)", emptyList(), cols, rows.size.toLong(), ArchivePaths.table(name))
                }
                w.add("raw/$SESSION/ecg.athraw", ByteArrayInputStream(ecg))
                w.finish(
                    Manifest(
                        createdUtcMs = T0 + 3_600_000, app = AppInfo("malteish.athlete", "0.5.1", 9), database = DatabaseInfo(9, infos),
                        codecs = mapOf("rows" to RowCodec.CODEC, "raw" to RawStreamCodec.CODEC), files = emptyList(),
                    ),
                )
            }
        }
        return file
    }

    /** Returns the ECG file bytes; fills the session tables. */
    private fun buildSession(faults: Faults): ByteArray {
        var seq = 0L
        var anchorUtc = T0
        var anchorEl = E0
        fun utc(el: Long) = anchorUtc + Math.floorDiv(el - anchorEl, 1_000_000L)
        val events = tables.getValue("session_event")
        fun event(type: EventType, el: Long, detail: String? = null, utcMs: Long = utc(el)) {
            events += mapOf("session_id" to SESSION, "seq" to ++seq, "type" to type.name, "utc_ms" to utcMs, "elapsed_ns" to el, "detail" to detail)
        }
        val settings = linkedMapOf("sampleRateHz" to "130", "resolutionBits" to "14", "unit" to "uV")
        var ecg = RawStreamCodec.encodeHeader(mapOf("channel" to "ecg", "codec" to RawStreamCodec.CODEC) + settings)
        var frameCount = 0L
        var sampleCount = 0L
        val period = 1e9 / ECG_RATE
        var sampleIndex = 0L

        event(EventType.START, E0)
        val pauseEvents = if (faults.pauseWithoutHr || faults.lateFix) mapOf(100 to EventType.PAUSE, 160 to EventType.RESUME) else emptyMap()
        event(EventType.CLOCK_ANCHOR, E0, "utcMs=$anchorUtc;elapsedNs=$anchorEl")
        var el = E0
        var lat = 52.0
        val held = mutableListOf<Triple<Long, Long, Double>>()
        val dLat = 3.0 / 111_195.0
        for (k in 1..DURATION_S) {
            el = E0 + k * 1_000_000_000L + (if (faults.clockJump && k > 300) 150_000_000_000L else 0L)
            if (faults.clockJump && k == 301) {
                // The process died after second 300; the session is continued 150 s later on a wall clock 30 s ahead.
                val last = utc(E0 + 300 * 1_000_000_000L)
                events += mapOf("session_id" to SESSION, "seq" to ++seq, "type" to "INTERRUPTED", "utc_ms" to last, "elapsed_ns" to -1L, "detail" to "state=RECORDING")
                val contEl = el - 500_000_000L
                anchorUtc = utc(contEl) + 30_000
                anchorEl = contEl
                event(EventType.CONTINUE, contEl)
                event(EventType.CLOCK_ANCHOR, contEl, "utcMs=$anchorUtc;elapsedNs=$anchorEl")
            }
            if (faults.seqGap && k == 300) seq += 5
            if (faults.lateFix && k == 100) addFix(seq = ++seq, el = el - 1_000_000L, utcMs = utc(el - 1_000_000L), lat = lat - 2 * dLat)
            pauseEvents[k]?.let { event(it, el - 1_000_000L) }
            val dropped = faults.hrDropout && k in 400..429
            val hrMissing = (faults.pauseWithoutHr && k in 98..162) || (faults.trailingSilence && k >= 590) || k <= faults.hrLateS
            val rrValues = when {
                faults.rrEmptyThenDoubled && k == 300 -> ByteArray(0)
                faults.rrEmptyThenDoubled && k > 300 -> rr(495, 505, 495, 505)
                else -> rr(495, 505)
            }
            if (faults.hrDropout && k == 400) event(EventType.SENSOR_LOST, el - 100_000_000L, "link loss")
            if (faults.hrDropout && k == 430) event(EventType.SENSOR_STREAMING, el - 100_000_000L, "battery=80")
            if (!dropped && !hrMissing) {
                tables.getValue("hr_sample") += mapOf(
                    "session_id" to SESSION, "seq" to ++seq, "utc_ms" to utc(el), "elapsed_ns" to el,
                    "bpm" to 120 + k % 7, "rr_1024" to (if (rrValues.isEmpty()) null else rrValues), "contact" to true,
                )
            }
            lat += dLat
            if (!(faults.gpsGap && k in 200..259) && k > faults.gpsLateS && !faults.noFixes) {
                val fixEl = el - 200_000_000L
                if (faults.lateFix && k in 98..100) held += Triple(fixEl, utc(fixEl), lat) else addFix(++seq, fixEl, utc(fixEl), lat)
            }
            if (k == 100) held.forEach { (fixEl, fixUtc, fixLat) -> addFix(++seq, fixEl, fixUtc, fixLat) }
            // Two ECG frames per second, 65 samples each; the strap keeps counting while the app is dead.
            for (half in 0..1) {
                val n = 65
                val ts = LongArray(n) { SENSOR0 + Math.round((sampleIndex + it) * period) }
                sampleIndex += n
                if (dropped) continue
                val frameEl = el + half * 500_000_000L
                val frame = RawFrame(++seq, frameEl, utc(frameEl), ts, listOf(IntArray(n) { (200 * Math.sin((sampleIndex + it) / 7.0)).toInt() }))
                val bytes = RawStreamCodec.encodeFrame(frame)
                ecg += bytes
                frameCount++
                sampleCount += n
                if (faults.conflictingDuplicate && k == 200 && half == 0) {
                    ecg += RawStreamCodec.encodeFrame(RawFrame(frame.seq, frameEl, utc(frameEl), ts, listOf(IntArray(n) { 7 })))
                    frameCount++
                    sampleCount += n
                }
                if (faults.duplicateFrame && k == 200 && half == 0) {
                    ecg += bytes
                    frameCount++
                    sampleCount += n
                }
            }
            if (faults.clockJump && k == 300) sampleIndex += (150 * ECG_RATE).toLong()
        }
        val endEl = el + 600_000_000L
        val end = utc(endEl)
        event(EventType.STOP, endEl)
        tables.getValue("raw_stream") += mapOf(
            "session_id" to SESSION, "channel" to "ecg", "file_name" to "raw/$SESSION/ecg.athraw", "codec" to RawStreamCodec.CODEC,
            "settings" to settings.entries.joinToString(";") { "${it.key}=${it.value}" },
            "frame_count" to frameCount, "sample_count" to sampleCount, "byte_count" to ecg.size.toLong(),
        )
        tables.getValue("session") += mapOf(
            "id" to SESSION, "sport" to "RUNNING", "outdoor" to true, "state" to "FINISHED", "start_utc_ms" to T0, "end_utc_ms" to end,
            "time_zone" to "UTC", "local_date" to "2025-12-06", "last_seq" to seq, "last_persisted_utc_ms" to end,
            "sensor_id" to "SYNTH01", "sensor_name" to "Synthetic strap", "manual" to false, "program" to null,
        )
        // The stored summary, computed as the app's SessionSummaries.summaryOf does: sequence-bounded spans, fixes in
        // sequence order, the distance filter of the row's algorithm version, the correction layer for the distance.
        val timed = events.map { TimedEvent(EventType.valueOf(it["type"] as String), it["utc_ms"] as Long, it["seq"] as Long) }
        val spans = activeSpans(timed)
        val active = spans.map { it.interval }
        val hr = tables.getValue("hr_sample").map { HrPoint(it["utc_ms"] as Long, it["bpm"] as Int, contact = true) }
        faults.extraSessionId?.let { id ->
            tables.getValue("session") += mapOf(
                "id" to id, "sport" to "WALKING", "outdoor" to false, "state" to "FINISHED", "start_utc_ms" to T0 - 86_400_000, "end_utc_ms" to T0 - 86_000_000,
                "time_zone" to "UTC", "local_date" to "2025-12-05", "last_seq" to 0L, "last_persisted_utc_ms" to null,
                "sensor_id" to null, "sensor_name" to null, "manual" to true, "program" to null,
            )
        }
        val st = hrStats(hr, active)
        val fixes = storedFixes()
        val filter = TrackFilterParams(version = faults.summaryVersion.coerceIn(1, TrackFilterParams.CURRENT_VERSION))
        val track = TrackBuilder.fromStored(Sport.RUNNING, fixes, spans, filter).summary().distanceM
        faults.corrections.forEachIndexed { i, c ->
            tables.getValue("session_correction") += mapOf(
                "id" to "c$i", "session_id" to SESSION, "field" to c.field.name, "value" to c.value, "created_utc_ms" to end + 2_000 + i,
                "revoked_utc_ms" to (if (c.revoked) end + 3_000 + i else null),
            )
        }
        val layer = CorrectionLayer(faults.corrections.mapIndexed { i, c -> Correction("c$i", c.field, c.value, end + 2_000 + i, if (c.revoked) end + 3_000 + i else null, i.toLong()) })
        tables.getValue("session_summary") += mapOf(
            "session_id" to SESSION, "algorithm_version" to faults.summaryVersion, "computed_utc_ms" to end + 1_000, "elapsed_ms" to end - T0,
            "active_ms" to active.totalMs() + (if (faults.staleSummary) 60_000L else 0L), "distance_m" to (faults.summaryDistanceM ?: layer.distanceM(track)),
            "avg_hr" to st.averageBpm, "max_hr" to st.maxBpm, "hr_valid_ms" to st.validMs,
        )
        return ecg
    }

    private fun addFix(seq: Long, el: Long, utcMs: Long, lat: Double) {
        tables.getValue("location_fix") += mapOf(
            "session_id" to SESSION, "seq" to seq, "utc_ms" to utcMs, "elapsed_ns" to el, "fix_time_utc_ms" to utcMs,
            "latitude" to lat, "longitude" to 13.0, "altitude_m" to 80.0, "msl_altitude_m" to 40.0, "horizontal_accuracy_m" to 4.5f,
            "vertical_accuracy_m" to 3f, "speed_mps" to 3f, "speed_accuracy_mps" to 0.5f, "bearing_deg" to 0f, "provider" to "gps",
        )
    }

    /** The stored fixes as the app maps them (`LocationFixEntity.toFix`), sequence number included. */
    fun storedFixes(): List<Fix> = tables.getValue("location_fix").map { Fix(it["utc_ms"] as Long, it["latitude"] as Double, 13.0, 4.5f, 3f, 40.0, it["seq"] as Long) }

    private fun buildMorning() {
        val start = T0 - 3_600_000
        tables.getValue("morning_protocol") += mapOf(
            "version" to 1, "created_utc_ms" to start - 86_400_000, "posture" to "LYING", "timing" to "AFTER_WAKING", "breathing" to "SPONTANEOUS",
            "paced_breaths_per_min" to null, "stabilisation_s" to 60, "measurement_s" to 120,
        )
        val ws = start + 60_000
        val we = ws + 120_000
        val notes = mutableListOf<RrNotification>()
        for (k in 1..180) {
            val t = start + k * 1_000L
            val ms = if (k % 2 == 0) intArrayOf(980) else intArrayOf(1_020)
            tables.getValue("morning_hr_sample") += mapOf(
                "measurement_id" to MORNING, "seq" to k.toLong(), "utc_ms" to t, "elapsed_ns" to E0 - 3_600_000_000_000L + k * 1_000_000_000L,
                "bpm" to 60, "rr_1024" to rr(*ms), "contact" to true,
            )
            notes += RrNotification(t, decodeRr(rr(*ms)), true)
        }
        tables.getValue("morning_measurement") += mapOf(
            "id" to MORNING, "protocol_version" to 1, "state" to "COMPLETE", "start_utc_ms" to start, "window_start_utc_ms" to ws,
            "window_end_utc_ms" to we, "end_utc_ms" to we, "time_zone" to "UTC", "local_date" to "2025-12-06", "last_seq" to 180L,
            "last_persisted_utc_ms" to we, "sensor_id" to "SYNTH01", "sensor_name" to "Synthetic strap", "note" to null,
        )
        val r = analyseMorning(notes, ws, we, completed = true)
        val c = r.correction
        tables.getValue("morning_result") += mapOf(
            "measurement_id" to MORNING, "correction_version" to RrCorrectionParams.VERSION, "hrv_version" to HrvParams.VERSION,
            "morning_version" to MorningParams.VERSION, "computed_utc_ms" to we + 1, "validity" to r.validity.name, "resting_hr_valid" to r.restingHrValid,
            "resting_hr_bpm" to r.restingHrBpm, "rmssd_ms" to r.rmssdMs, "ln_rmssd" to r.lnRmssd, "sdnn_ms" to r.hrv.sdnnMs, "mean_nn_ms" to r.hrv.meanNnMs,
            "received_count" to c.raw.size, "analysed_count" to c.analysedRawCount, "corrected_count" to c.correctedRawCount, "missed_count" to 0,
            "extra_count" to 0, "long_count" to 0, "short_count" to 0, "removed_count" to 0, "no_contact_count" to 0,
            "short_segment_count" to c.shortSegmentRawCount, "artifact_percent" to c.artifactPercent, "valid_ms" to 0.0, "longest_ms" to c.longestSegmentMs,
        )
    }
}
