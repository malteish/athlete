package malteish.athlete.data

import androidx.room3.Dao
import androidx.room3.Embedded
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * A correction row with its SQLite rowid, the order corrections were stored in. Rows are only ever appended, and
 * a backup dumps and restores them in rowid order, so the order survives a restore without a column of its own.
 */
data class StoredCorrection(
    @Embedded val row: SessionCorrectionEntity,
    val seq: Long,
)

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
    val manual: Boolean = false,
)

/** Kept as a constant so the query can be tested against the exported schema without Room. */
const val STALE_SUMMARIES_SQL = """
    SELECT s.id FROM session s LEFT JOIN session_summary m ON m.session_id = s.id
    WHERE s.state = :finishedState AND (m.session_id IS NULL OR m.algorithm_version < :version)
    ORDER BY s.start_utc_ms
"""

@Dao
interface SessionDao {
    @Insert
    suspend fun insertSession(session: SessionEntity)

    @Insert
    suspend fun insertPlanLink(link: PlanLinkEntity)

    /** A new session from the plan and its link, written together. */
    @Transaction
    suspend fun insertSessionWithLink(session: SessionEntity, link: PlanLinkEntity) {
        insertSession(session)
        insertPlanLink(link)
    }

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
               s.time_zone AS timeZone, m.active_ms AS activeMs, m.distance_m AS distanceM, m.avg_hr AS avgHr,
               s.manual AS manual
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

    /** Sessions in [finishedState] whose summary is missing or older than [version]; see [STALE_SUMMARIES_SQL]. */
    @Query(STALE_SUMMARIES_SQL)
    suspend fun staleFinishedSummaries(finishedState: String, version: Int): List<String>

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

    @Query("DELETE FROM session_correction WHERE session_id = :id")
    suspend fun deleteCorrections(id: String)

    @Insert
    suspend fun insertCorrections(rows: List<SessionCorrectionEntity>)

    /** In storage order (rowid), which the wall clock cannot change; see [StoredCorrection]. */
    @Query("SELECT *, rowid AS seq FROM session_correction WHERE session_id = :id ORDER BY rowid")
    suspend fun corrections(id: String): List<StoredCorrection>

    @Query("SELECT *, rowid AS seq FROM session_correction WHERE session_id = :id ORDER BY rowid")
    fun observeCorrections(id: String): Flow<List<StoredCorrection>>

    @Query("UPDATE session_correction SET revoked_utc_ms = :utcMs WHERE id = :correctionId AND revoked_utc_ms IS NULL")
    suspend fun revokeCorrection(correctionId: String, utcMs: Long): Int

    /** Sessions whose time span overlaps [startUtcMs, endUtcMs), for the duplicate hint of a manual entry. */
    @Query(
        """
        SELECT * FROM session
        WHERE start_utc_ms < :endUtcMs AND COALESCE(end_utc_ms, last_persisted_utc_ms, start_utc_ms) > :startUtcMs
        ORDER BY start_utc_ms
        """,
    )
    suspend fun overlapping(startUtcMs: Long, endUtcMs: Long): List<SessionEntity>

    /** Stores a manual session with its events and entered values in one transaction (spec 3.3). */
    @Transaction
    suspend fun insertManual(session: SessionEntity, events: List<SessionEventEntity>, corrections: List<SessionCorrectionEntity>) {
        insertSession(session)
        insertEvents(events)
        if (corrections.isNotEmpty()) insertCorrections(corrections)
    }

    @Query("SELECT COUNT(*) FROM session")
    suspend fun sessionCount(): Int

    @Query("SELECT MIN(start_utc_ms) FROM session")
    suspend fun firstStartUtcMs(): Long?

    @Query("SELECT MAX(start_utc_ms) FROM session")
    suspend fun lastStartUtcMs(): Long?

    /** Removes the session and every row that belongs to it. Raw files are removed by the caller. */
    @Transaction
    suspend fun deleteSession(id: String) {
        deleteEvents(id)
        deleteHr(id)
        deleteFixes(id)
        deleteRawStreams(id)
        deleteSummary(id)
        deleteCorrections(id)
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

@Dao
interface SettingDao {
    @Query("SELECT value FROM setting WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Upsert
    suspend fun put(setting: SettingEntity)
}
