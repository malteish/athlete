package malteish.athlete.data

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

data class SessionListRow(
    val id: String,
    val sport: String,
    val outdoor: Boolean,
    val state: String,
    val startUtcMs: Long,
    val timeZone: String,
    val activeMs: Long?,
    val distanceM: Double?,
    val avgHr: Double?,
)

@Dao
interface SessionDao {
    @Insert
    suspend fun insertSession(session: SessionEntity)

    @Query("SELECT * FROM session WHERE id = :id")
    suspend fun session(id: String): SessionEntity?

    @Query("SELECT * FROM session WHERE id = :id")
    fun observeSession(id: String): Flow<SessionEntity?>

    @Query("SELECT * FROM session WHERE state IN (:states) ORDER BY start_utc_ms DESC")
    suspend fun sessionsInStates(states: List<String>): List<SessionEntity>

    @Query("SELECT * FROM session WHERE state IN (:states) ORDER BY start_utc_ms DESC")
    fun observeSessionsInStates(states: List<String>): Flow<List<SessionEntity>>

    @Query(
        """
        SELECT s.id AS id, s.sport AS sport, s.outdoor AS outdoor, s.state AS state, s.start_utc_ms AS startUtcMs,
               s.time_zone AS timeZone, m.active_ms AS activeMs, m.distance_m AS distanceM, m.avg_hr AS avgHr
        FROM session s LEFT JOIN session_summary m ON m.session_id = s.id
        ORDER BY s.start_utc_ms DESC
        """,
    )
    fun observeList(): Flow<List<SessionListRow>>

    @Query("UPDATE session SET state = :state, end_utc_ms = :endUtcMs WHERE id = :id")
    suspend fun setState(id: String, state: String, endUtcMs: Long?)

    @Query("SELECT * FROM session_event WHERE session_id = :id ORDER BY seq")
    suspend fun events(id: String): List<SessionEventEntity>

    @Query("SELECT * FROM hr_sample WHERE session_id = :id ORDER BY seq")
    suspend fun hrSamples(id: String): List<HrSampleEntity>

    @Query("SELECT * FROM location_fix WHERE session_id = :id ORDER BY seq")
    suspend fun locationFixes(id: String): List<LocationFixEntity>

    @Query("SELECT * FROM raw_stream WHERE session_id = :id ORDER BY channel")
    suspend fun rawStreams(id: String): List<RawStreamEntity>

    @Query("SELECT COUNT(*) FROM hr_sample WHERE session_id = :id")
    suspend fun hrSampleCount(id: String): Long

    @Query("SELECT COUNT(*) FROM location_fix WHERE session_id = :id")
    suspend fun locationFixCount(id: String): Long

    @Query("SELECT * FROM session_summary WHERE session_id = :id")
    suspend fun summary(id: String): SessionSummaryEntity?

    @Upsert
    suspend fun upsertSummary(summary: SessionSummaryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvents(events: List<SessionEventEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHr(samples: List<HrSampleEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFixes(fixes: List<LocationFixEntity>)

    @Upsert
    suspend fun upsertRawStreams(streams: List<RawStreamEntity>)

    @Query("UPDATE session SET last_seq = MAX(last_seq, :lastSeq), last_persisted_utc_ms = :persistedUtcMs WHERE id = :id")
    suspend fun markPersisted(id: String, lastSeq: Long, persistedUtcMs: Long)

    /** Saves one write-ahead batch in a single transaction (spec 5.2). */
    @Transaction
    suspend fun persistBatch(
        sessionId: String,
        events: List<SessionEventEntity>,
        hr: List<HrSampleEntity>,
        fixes: List<LocationFixEntity>,
        rawStreams: List<RawStreamEntity>,
        lastSeq: Long,
        persistedUtcMs: Long,
    ) {
        if (events.isNotEmpty()) insertEvents(events)
        if (hr.isNotEmpty()) insertHr(hr)
        if (fixes.isNotEmpty()) insertFixes(fixes)
        if (rawStreams.isNotEmpty()) upsertRawStreams(rawStreams)
        markPersisted(sessionId, lastSeq, persistedUtcMs)
    }

    @Query("DELETE FROM session_event WHERE session_id = :id")
    suspend fun deleteEvents(id: String)

    @Query("DELETE FROM hr_sample WHERE session_id = :id")
    suspend fun deleteHr(id: String)

    @Query("DELETE FROM location_fix WHERE session_id = :id")
    suspend fun deleteFixes(id: String)

    @Query("DELETE FROM raw_stream WHERE session_id = :id")
    suspend fun deleteRawStreams(id: String)

    @Query("DELETE FROM session_summary WHERE session_id = :id")
    suspend fun deleteSummary(id: String)

    @Query("DELETE FROM session WHERE id = :id")
    suspend fun deleteSessionRow(id: String)

    /** Removes the session and every row that belongs to it. Raw files are removed by the caller. */
    @Transaction
    suspend fun deleteSession(id: String) {
        deleteEvents(id)
        deleteHr(id)
        deleteFixes(id)
        deleteRawStreams(id)
        deleteSummary(id)
        deleteSessionRow(id)
    }
}

@Dao
interface SensorDeviceDao {
    @Query("SELECT * FROM sensor_device ORDER BY remembered_utc_ms DESC LIMIT 1")
    suspend fun remembered(): SensorDeviceEntity?

    @Transaction
    suspend fun remember(device: SensorDeviceEntity) {
        clear()
        insert(device)
    }

    @Insert
    suspend fun insert(device: SensorDeviceEntity)

    @Query("DELETE FROM sensor_device")
    suspend fun clear()
}
