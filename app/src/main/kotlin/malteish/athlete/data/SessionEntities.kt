package malteish.athlete.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * One endurance session. Times are kept separately as the spec asks (3.3): UTC start, IANA zone and the local
 * training date at the start. [state] holds a [malteish.athlete.recording.SessionState] name.
 */
@Entity(tableName = "session", indices = [Index("start_utc_ms")])
data class SessionEntity(
    @PrimaryKey val id: String,
    /** [malteish.athlete.recording.Sport] name. */
    val sport: String,
    val outdoor: Boolean,
    val state: String,
    @ColumnInfo(name = "start_utc_ms") val startUtcMs: Long,
    @ColumnInfo(name = "end_utc_ms") val endUtcMs: Long?,
    @ColumnInfo(name = "time_zone") val timeZone: String,
    /** ISO date (yyyy-MM-dd) in [timeZone] at the start. */
    @ColumnInfo(name = "local_date") val localDate: String,
    /** Highest sequence number saved for this session (spec 5.2). */
    @ColumnInfo(name = "last_seq", defaultValue = "0") val lastSeq: Long,
    @ColumnInfo(name = "last_persisted_utc_ms") val lastPersistedUtcMs: Long?,
    @ColumnInfo(name = "sensor_id") val sensorId: String?,
    @ColumnInfo(name = "sensor_name") val sensorName: String?,
    /** Entered by hand afterwards, without sensor data (spec 3.3); its times are as entered. */
    @ColumnInfo(defaultValue = "0") val manual: Boolean = false,
    /** Interval program in [malteish.athlete.recording.IntervalProgram.encode] form; null for a free session. */
    val program: String? = null,
)

/** Start, pause, resume, stop, interruptions, clock anchors and sensor/GPS state changes, in [seq] order. */
@Entity(tableName = "session_event", primaryKeys = ["session_id", "seq"])
data class SessionEventEntity(
    @ColumnInfo(name = "session_id") val sessionId: String,
    val seq: Long,
    /** [malteish.athlete.recording.EventType] name. */
    val type: String,
    @ColumnInfo(name = "utc_ms") val utcMs: Long,
    /** `SystemClock.elapsedRealtimeNanos()` at the event; comparable only within one clock anchor. */
    @ColumnInfo(name = "elapsed_ns") val elapsedNs: Long,
    val detail: String?,
)

/**
 * One heart-rate notification as the Polar SDK delivered it: the value in bpm and the RR intervals in the
 * sensor's raw unit of 1/1024 s, as unsigned 16-bit little-endian integers (0..n per notification).
 * [contact] is null when the strap does not report skin contact.
 */
@Entity(tableName = "hr_sample", primaryKeys = ["session_id", "seq"])
data class HrSampleEntity(
    @ColumnInfo(name = "session_id") val sessionId: String,
    val seq: Long,
    /** Receipt time on the session clock. */
    @ColumnInfo(name = "utc_ms") val utcMs: Long,
    @ColumnInfo(name = "elapsed_ns") val elapsedNs: Long,
    val bpm: Int,
    @ColumnInfo(name = "rr_1024", typeAffinity = ColumnInfo.BLOB) val rr1024: ByteArray?,
    val contact: Boolean?,
) {
    override fun equals(other: Any?) = other is HrSampleEntity && sessionId == other.sessionId && seq == other.seq
    override fun hashCode() = 31 * sessionId.hashCode() + seq.hashCode()
}

/** One location fix exactly as `android.location.Location` reported it (spec 5.3). */
@Entity(tableName = "location_fix", primaryKeys = ["session_id", "seq"])
data class LocationFixEntity(
    @ColumnInfo(name = "session_id") val sessionId: String,
    val seq: Long,
    /** Fix time on the session clock, derived from the fix's elapsed-realtime timestamp. */
    @ColumnInfo(name = "utc_ms") val utcMs: Long,
    @ColumnInfo(name = "elapsed_ns") val elapsedNs: Long,
    /** `Location.getTime()`: the receiver's UTC time of the fix. */
    @ColumnInfo(name = "fix_time_utc_ms") val fixTimeUtcMs: Long,
    val latitude: Double,
    val longitude: Double,
    /** Height above the WGS84 ellipsoid. */
    @ColumnInfo(name = "altitude_m") val altitudeM: Double?,
    @ColumnInfo(name = "msl_altitude_m") val mslAltitudeM: Double?,
    @ColumnInfo(name = "horizontal_accuracy_m") val horizontalAccuracyM: Float?,
    @ColumnInfo(name = "vertical_accuracy_m") val verticalAccuracyM: Float?,
    @ColumnInfo(name = "speed_mps") val speedMps: Float?,
    @ColumnInfo(name = "speed_accuracy_mps") val speedAccuracyMps: Float?,
    @ColumnInfo(name = "bearing_deg") val bearingDeg: Float?,
    val provider: String,
)

/** Metadata of a per-session raw stream file (ECG, accelerometer); the samples live in the file. */
@Entity(tableName = "raw_stream", primaryKeys = ["session_id", "channel"])
data class RawStreamEntity(
    @ColumnInfo(name = "session_id") val sessionId: String,
    val channel: String,
    /** Path relative to the app's files directory. */
    @ColumnInfo(name = "file_name") val fileName: String,
    val codec: String,
    /** Sensor settings used, as `key=value;…`. */
    val settings: String,
    @ColumnInfo(name = "frame_count") val frameCount: Long,
    @ColumnInfo(name = "sample_count") val sampleCount: Long,
    @ColumnInfo(name = "byte_count") val byteCount: Long,
)

/**
 * Derived, re-computable figures of a finished session (spec 7, "Abgeleitet"). Rewritten whenever
 * [algorithmVersion] is older than the current one.
 */
@Entity(tableName = "session_summary")
data class SessionSummaryEntity(
    @PrimaryKey @ColumnInfo(name = "session_id") val sessionId: String,
    @ColumnInfo(name = "algorithm_version") val algorithmVersion: Int,
    @ColumnInfo(name = "computed_utc_ms") val computedUtcMs: Long,
    @ColumnInfo(name = "elapsed_ms") val elapsedMs: Long,
    @ColumnInfo(name = "active_ms") val activeMs: Long,
    @ColumnInfo(name = "distance_m") val distanceM: Double?,
    @ColumnInfo(name = "avg_hr") val avgHr: Double?,
    @ColumnInfo(name = "max_hr") val maxHr: Int?,
    @ColumnInfo(name = "hr_valid_ms") val hrValidMs: Long,
)

/** The remembered chest strap. At most one row in this stage. */
@Entity(tableName = "sensor_device")
data class SensorDeviceEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "remembered_utc_ms") val rememberedUtcMs: Long,
)

/**
 * Corrections lie as their own layer over what was recorded or entered (spec 1.2, 3.3, 7): rows are only added,
 * never changed, except that a correction can be revoked. The effective value of a field is the newest row that is
 * not revoked; without one, the recorded value applies. [field] holds a
 * [malteish.athlete.recording.CorrectionField] name; [value] null means "no value" (e.g. a distance removed).
 */
@Entity(tableName = "session_correction", indices = [Index("session_id")])
data class SessionCorrectionEntity(
    /** UUIDv7; also orders rows created in the same millisecond. */
    @PrimaryKey val id: String,
    @ColumnInfo(name = "session_id") val sessionId: String,
    val field: String,
    val value: String?,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
    @ColumnInfo(name = "revoked_utc_ms") val revokedUtcMs: Long?,
)

/** User settings that belong to the data and travel with a backup (spec 4: "Einstellungen"). */
@Entity(tableName = "setting")
data class SettingEntity(
    @PrimaryKey val key: String,
    val value: String,
)
