package malteish.athlete.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/*
 * Morning measurement (spec 3.11, method sheet docs/methods/morning-measurement.md). Everything is in Room, so
 * the database backup covers it without extra work.
 */

/**
 * One protocol version. Rows are never changed: a changed protocol is a new row with the next [version], and the
 * newest row is the default for the next measurement.
 */
@Entity(tableName = "morning_protocol")
data class MorningProtocolEntity(
    @PrimaryKey val version: Int,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
    /** [malteish.athlete.hrv.Posture] name. */
    val posture: String,
    /** [malteish.athlete.hrv.MeasurementTiming] name. */
    val timing: String,
    /** [malteish.athlete.hrv.Breathing] name. */
    val breathing: String,
    @ColumnInfo(name = "paced_breaths_per_min") val pacedBreathsPerMin: Double?,
    @ColumnInfo(name = "stabilisation_s") val stabilisationS: Int,
    @ColumnInfo(name = "measurement_s") val measurementS: Int,
)

/**
 * One morning measurement. [state] is a [malteish.athlete.morning.MeasurementState] name. The analysed window is
 * [windowStartUtcMs, windowEndUtcMs), fixed by the protocol when the measurement starts.
 */
@Entity(tableName = "morning_measurement", indices = [Index("start_utc_ms")])
data class MorningMeasurementEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "protocol_version") val protocolVersion: Int,
    val state: String,
    @ColumnInfo(name = "start_utc_ms") val startUtcMs: Long,
    @ColumnInfo(name = "window_start_utc_ms") val windowStartUtcMs: Long,
    @ColumnInfo(name = "window_end_utc_ms") val windowEndUtcMs: Long,
    @ColumnInfo(name = "end_utc_ms") val endUtcMs: Long?,
    @ColumnInfo(name = "time_zone") val timeZone: String,
    /** ISO date (yyyy-MM-dd) in [timeZone] at the start. */
    @ColumnInfo(name = "local_date") val localDate: String,
    @ColumnInfo(name = "last_seq", defaultValue = "0") val lastSeq: Long,
    @ColumnInfo(name = "last_persisted_utc_ms") val lastPersistedUtcMs: Long?,
    @ColumnInfo(name = "sensor_id") val sensorId: String?,
    @ColumnInfo(name = "sensor_name") val sensorName: String?,
    /** The current note: the one written blind ([blindNote]) or a later edit of it. */
    val note: String?,
    /**
     * The blind period ([malteish.athlete.morning.BlindMode.On.period]) the measurement was taken in; null when blind
     * mode was off (version 10). Its values are unseen while the same period is still on.
     */
    @ColumnInfo(name = "blind_period") val blindPeriod: String? = null,
    /**
     * The note as written while the values of this blind measurement had not been shown yet, frozen once they could
     * be seen; [blindNoteUtcMs] is when it was last written so.
     */
    @ColumnInfo(name = "blind_note") val blindNote: String? = null,
    @ColumnInfo(name = "blind_note_utc_ms") val blindNoteUtcMs: Long? = null,
    /** When [note] was last changed after its values could be seen; null if never (or before version 10). */
    @ColumnInfo(name = "note_edited_utc_ms") val noteEditedUtcMs: Long? = null,
    /**
     * How the user felt, on the scale 1 (very bad) … 5 (very good); null when not given, which is not the same as 3
     * (version 11). The current rating: the one given blind ([blindFeeling]) or a later change of it.
     */
    val feeling: Int? = null,
    /** The rating as given while the values had not been shown yet, frozen like [blindNote]; [blindFeelingUtcMs] is when. */
    @ColumnInfo(name = "blind_feeling") val blindFeeling: Int? = null,
    @ColumnInfo(name = "blind_feeling_utc_ms") val blindFeelingUtcMs: Long? = null,
    /** When [feeling] was last changed after its values could be seen; null if never. */
    @ColumnInfo(name = "feeling_edited_utc_ms") val feelingEditedUtcMs: Long? = null,
)

/** One heart-rate notification of a morning measurement, stored exactly like [HrSampleEntity]. */
@Entity(tableName = "morning_hr_sample", primaryKeys = ["measurement_id", "seq"])
data class MorningHrSampleEntity(
    @ColumnInfo(name = "measurement_id") val measurementId: String,
    val seq: Long,
    @ColumnInfo(name = "utc_ms") val utcMs: Long,
    @ColumnInfo(name = "elapsed_ns") val elapsedNs: Long,
    val bpm: Int,
    /** RR intervals in 1/1024 s, unsigned 16-bit little-endian, as the strap sent them. */
    @ColumnInfo(name = "rr_1024", typeAffinity = ColumnInfo.BLOB) val rr1024: ByteArray?,
    val contact: Boolean?,
) {
    override fun equals(other: Any?) = other is MorningHrSampleEntity && measurementId == other.measurementId && seq == other.seq
    override fun hashCode() = 31 * measurementId.hashCode() + seq.hashCode()
}

/**
 * Derived figures of a measurement (spec 7, "Abgeleitet"): recomputed from the samples whenever one of the
 * three method versions differs from the current one. [validity] is a [malteish.athlete.hrv.MorningValidity]
 * name and governs the HRV figures, [restingHrValid] the resting heart rate; the figures are stored also when not
 * valid, but shown only when valid. Counts refer to intervals received in the window; [artifactPercent] is the
 * share of [RrCorrection.artifactRawCount][malteish.athlete.hrv.RrCorrection.artifactRawCount].
 */
@Entity(tableName = "morning_result")
data class MorningResultEntity(
    @PrimaryKey @ColumnInfo(name = "measurement_id") val measurementId: String,
    @ColumnInfo(name = "correction_version") val correctionVersion: Int,
    @ColumnInfo(name = "hrv_version") val hrvVersion: Int,
    @ColumnInfo(name = "morning_version") val morningVersion: Int,
    @ColumnInfo(name = "computed_utc_ms") val computedUtcMs: Long,
    val validity: String,
    /** Whether the resting heart rate is shown; it has a looser rule than the HRV figures ([validity]). */
    @ColumnInfo(name = "resting_hr_valid") val restingHrValid: Boolean,
    @ColumnInfo(name = "resting_hr_bpm") val restingHrBpm: Double?,
    @ColumnInfo(name = "rmssd_ms") val rmssdMs: Double?,
    @ColumnInfo(name = "ln_rmssd") val lnRmssd: Double?,
    @ColumnInfo(name = "sdnn_ms") val sdnnMs: Double?,
    @ColumnInfo(name = "mean_nn_ms") val meanNnMs: Double?,
    /** Received intervals in the window (analysed or not). */
    @ColumnInfo(name = "received_count") val receivedCount: Int,
    @ColumnInfo(name = "analysed_count") val analysedCount: Int,
    @ColumnInfo(name = "corrected_count") val correctedCount: Int,
    @ColumnInfo(name = "missed_count") val missedCount: Int,
    @ColumnInfo(name = "extra_count") val extraCount: Int,
    @ColumnInfo(name = "long_count") val longCount: Int,
    @ColumnInfo(name = "short_count") val shortCount: Int,
    @ColumnInfo(name = "removed_count") val removedCount: Int,
    @ColumnInfo(name = "no_contact_count") val noContactCount: Int,
    @ColumnInfo(name = "short_segment_count") val shortSegmentCount: Int,
    @ColumnInfo(name = "artifact_percent") val artifactPercent: Double?,
    @ColumnInfo(name = "valid_ms") val validMs: Double,
    @ColumnInfo(name = "longest_ms") val longestMs: Double,
)
