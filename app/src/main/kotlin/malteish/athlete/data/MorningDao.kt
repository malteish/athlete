package malteish.athlete.data

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/** A measurement with its protocol and derived figures, for the trend and the table. */
data class MorningListRow(
    val id: String,
    val protocolVersion: Int,
    val posture: String?,
    val state: String,
    val startUtcMs: Long,
    val timeZone: String,
    val localDate: String,
    val validity: String?,
    val restingHrValid: Boolean?,
    val restingHrBpm: Double?,
    val rmssdMs: Double?,
    val lnRmssd: Double?,
    val artifactPercent: Double?,
    /** Note projection (version 10), for the comparison of blind measurements with their notes. */
    val note: String? = null,
    /** Taken in blind mode (it has a blind period). */
    val blind: Boolean = false,
    val blindNote: String? = null,
    val blindNoteUtcMs: Long? = null,
    val noteEditedUtcMs: Long? = null,
    /** Feeling-rating projection (version 11), like the note: 1 (very bad) … 5 (very good), null for none. */
    val feeling: Int? = null,
    val blindFeeling: Int? = null,
    val blindFeelingUtcMs: Long? = null,
    val feelingEditedUtcMs: Long? = null,
    /** Intervals without skin contact in the window, to name lost contact as the reason in blind mode. */
    val noContactCount: Int? = null,
)

/** Ended measurements with protocol, figures, notes and feeling ratings, newest first. */
private const val LIST_SQL = """
        SELECT m.id AS id, m.protocol_version AS protocolVersion, p.posture AS posture, m.state AS state,
               m.start_utc_ms AS startUtcMs, m.time_zone AS timeZone, m.local_date AS localDate,
               r.validity AS validity, r.resting_hr_valid AS restingHrValid, r.resting_hr_bpm AS restingHrBpm, r.rmssd_ms AS rmssdMs, r.ln_rmssd AS lnRmssd,
               r.artifact_percent AS artifactPercent, m.note AS note, (m.blind_period IS NOT NULL) AS blind, m.blind_note AS blindNote,
               m.blind_note_utc_ms AS blindNoteUtcMs, m.note_edited_utc_ms AS noteEditedUtcMs, m.feeling AS feeling,
               m.blind_feeling AS blindFeeling, m.blind_feeling_utc_ms AS blindFeelingUtcMs, m.feeling_edited_utc_ms AS feelingEditedUtcMs,
               r.no_contact_count AS noContactCount
        FROM morning_measurement m
        LEFT JOIN morning_protocol p ON p.version = m.protocol_version
        LEFT JOIN morning_result r ON r.measurement_id = m.id
        WHERE m.state != 'RECORDING'
        ORDER BY m.start_utc_ms DESC
        """

@Dao
interface MorningDao {
    @Insert
    suspend fun insertProtocol(protocol: MorningProtocolEntity)

    @Query("SELECT * FROM morning_protocol ORDER BY version DESC LIMIT 1")
    suspend fun latestProtocol(): MorningProtocolEntity?

    @Query("SELECT * FROM morning_protocol ORDER BY version DESC LIMIT 1")
    fun observeLatestProtocol(): Flow<MorningProtocolEntity?>

    @Query("SELECT * FROM morning_protocol WHERE version = :version")
    suspend fun protocol(version: Int): MorningProtocolEntity?

    @Query("SELECT * FROM morning_protocol ORDER BY version")
    fun observeProtocols(): Flow<List<MorningProtocolEntity>>

    @Insert
    suspend fun insertMeasurement(measurement: MorningMeasurementEntity)

    @Query("SELECT * FROM morning_measurement WHERE id = :id")
    suspend fun measurement(id: String): MorningMeasurementEntity?

    @Query("SELECT * FROM morning_measurement WHERE id = :id")
    fun observeMeasurement(id: String): Flow<MorningMeasurementEntity?>

    @Query("SELECT * FROM morning_measurement WHERE state = :state")
    suspend fun measurementsInState(state: String): List<MorningMeasurementEntity>

    @Query(LIST_SQL)
    fun observeList(): Flow<List<MorningListRow>>

    /** Ended measurements whose figures are missing or were computed with another method version. */
    @Query(
        """
        SELECT m.id FROM morning_measurement m LEFT JOIN morning_result r ON r.measurement_id = m.id
        WHERE m.state != 'RECORDING' AND (r.measurement_id IS NULL OR r.correction_version != :correction
              OR r.hrv_version != :hrv OR r.morning_version != :morning)
        """,
    )
    suspend fun outdated(correction: Int, hrv: Int, morning: Int): List<String>

    @Query("UPDATE morning_measurement SET state = :state, end_utc_ms = :endUtcMs WHERE id = :id")
    suspend fun setState(id: String, state: String, endUtcMs: Long?)

    @Query(
        "UPDATE morning_measurement SET note = :note, blind_note = :blindNote, blind_note_utc_ms = :blindNoteUtcMs, " +
            "note_edited_utc_ms = :noteEditedUtcMs WHERE id = :id",
    )
    suspend fun setNote(id: String, note: String?, blindNote: String?, blindNoteUtcMs: Long?, noteEditedUtcMs: Long?): Int

    @Query(
        "UPDATE morning_measurement SET feeling = :feeling, blind_feeling = :blindFeeling, blind_feeling_utc_ms = :blindFeelingUtcMs, " +
            "feeling_edited_utc_ms = :feelingEditedUtcMs WHERE id = :id",
    )
    suspend fun setFeeling(id: String, feeling: Int?, blindFeeling: Int?, blindFeelingUtcMs: Long?, feelingEditedUtcMs: Long?): Int

    @Query("SELECT * FROM morning_hr_sample WHERE measurement_id = :id ORDER BY seq")
    suspend fun samples(id: String): List<MorningHrSampleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSamples(samples: List<MorningHrSampleEntity>)

    @Query("UPDATE morning_measurement SET last_seq = MAX(last_seq, :lastSeq), last_persisted_utc_ms = :persistedUtcMs WHERE id = :id")
    suspend fun markPersisted(id: String, lastSeq: Long, persistedUtcMs: Long)

    /** Saves one write-ahead batch in a single transaction (spec 5.2). */
    @Transaction
    suspend fun persistBatch(id: String, samples: List<MorningHrSampleEntity>, lastSeq: Long, persistedUtcMs: Long) {
        if (samples.isNotEmpty()) insertSamples(samples)
        markPersisted(id, lastSeq, persistedUtcMs)
    }

    @Query("SELECT * FROM morning_result WHERE measurement_id = :id")
    suspend fun result(id: String): MorningResultEntity?

    @Query("SELECT * FROM morning_result WHERE measurement_id = :id")
    fun observeResult(id: String): Flow<MorningResultEntity?>

    @Upsert
    suspend fun upsertResult(result: MorningResultEntity)

    @Query("DELETE FROM morning_hr_sample WHERE measurement_id = :id")
    suspend fun deleteSamples(id: String)

    @Query("DELETE FROM morning_result WHERE measurement_id = :id")
    suspend fun deleteResult(id: String)

    @Query("DELETE FROM morning_measurement WHERE id = :id")
    suspend fun deleteMeasurementRow(id: String)

    /** Removes the measurement and everything that belongs to it. */
    @Transaction
    suspend fun deleteMeasurement(id: String) {
        deleteSamples(id)
        deleteResult(id)
        deleteMeasurementRow(id)
    }
}
