package malteish.athlete.data

import androidx.room3.Dao
import androidx.room3.Embedded
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow
import malteish.athlete.recording.CorrectionField
import malteish.athlete.recording.CorrectionLayer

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

/**
 * Writes a summary row in one statement, only while the session exists and its distance corrections (the only
 * corrections a summary depends on) are unchanged since they were read: row count and revoked count, since
 * corrections are only appended or revoked. A deletion or a correction that
 * commits between reading and writing therefore makes the write a no-op instead of leaving an orphan or stale row.
 */
const val WRITE_SUMMARY_IF_CURRENT_SQL = """
    INSERT OR REPLACE INTO session_summary
        (session_id, algorithm_version, computed_utc_ms, elapsed_ms, active_ms, distance_m, avg_hr, max_hr, hr_valid_ms)
    SELECT :sessionId, :algorithmVersion, :computedUtcMs, :elapsedMs, :activeMs, :distanceM, :avgHr, :maxHr, :hrValidMs
    WHERE EXISTS (SELECT 1 FROM session WHERE id = :sessionId)
      AND (SELECT COUNT(*) FROM session_correction WHERE session_id = :sessionId AND field IN ('DISTANCE_M', 'RECORDED_DISTANCE_M')) = :correctionCount
      AND (SELECT COUNT(revoked_utc_ms) FROM session_correction WHERE session_id = :sessionId AND field IN ('DISTANCE_M', 'RECORDED_DISTANCE_M')) = :revokedCount
"""

/**
 * Marks a cached summary as outdated (version 0), so it is recomputed; used in the transaction of every distance
 * correction. Notes and effort ratings do not enter the summary and do not invalidate it.
 */
const val INVALIDATE_SUMMARY_SQL = "UPDATE session_summary SET algorithm_version = 0 WHERE session_id = :sessionId"

/** As [INVALIDATE_SUMMARY_SQL], only if [correctionId] is a distance correction; used when revoking. */
const val INVALIDATE_SUMMARY_FOR_CORRECTION_SQL = """
    UPDATE session_summary SET algorithm_version = 0
    WHERE session_id = :sessionId
      AND EXISTS (SELECT 1 FROM session_correction WHERE id = :correctionId AND field IN ('DISTANCE_M', 'RECORDED_DISTANCE_M'))
"""

/**
 * The cached distance as lists, the plan and the evaluation export read it: none while the row is invalidated
 * (version 0, being recalculated after a distance correction), so a revoked or replaced distance is never shown.
 */
const val SUMMARY_DISTANCE_SQL = "CASE WHEN m.algorithm_version > 0 THEN m.distance_m END"

/** A kept recorded distance is not a user edit and cannot be revoked. */
const val REVOKE_CORRECTION_SQL =
    "UPDATE session_correction SET revoked_utc_ms = :utcMs WHERE id = :correctionId AND revoked_utc_ms IS NULL AND field != 'RECORDED_DISTANCE_M'"

/** Correction fields a summary depends on. */
val DISTANCE_FIELDS = setOf(CorrectionField.DISTANCE_M.name, CorrectionField.RECORDED_DISTANCE_M.name)

@Dao
interface SessionDao {
    @Insert
    suspend fun insertSession(session: SessionEntity)

    @Insert
    suspend fun insertPlanLink(link: PlanLinkEntity)

    @Query(SESSION_TAKEN_SQL)
    suspend fun planSessionTaken(planId: String, internalId: String, kind: String, activityId: String): Boolean

    /**
     * A new session from the plan and its link, written together. A link to a dated session another workout holds
     * already ([SESSION_TAKEN_SQL]) writes nothing and returns false; a quota takes any number of workouts.
     */
    @Transaction
    suspend fun insertSessionWithLink(session: SessionEntity, link: PlanLinkEntity): Boolean {
        if (link.targetType == LINK_SESSION && planSessionTaken(link.planId, link.sessionInternalId, link.activityKind, link.activityId)) return false
        insertSession(session)
        insertPlanLink(link)
        return true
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
               s.time_zone AS timeZone, m.active_ms AS activeMs, $SUMMARY_DISTANCE_SQL AS distanceM, m.avg_hr AS avgHr,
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

    /** See [WRITE_SUMMARY_IF_CURRENT_SQL]. */
    @Query(WRITE_SUMMARY_IF_CURRENT_SQL)
    suspend fun writeSummaryIfCurrent(
        sessionId: String,
        algorithmVersion: Int,
        computedUtcMs: Long,
        elapsedMs: Long,
        activeMs: Long,
        distanceM: Double?,
        avgHr: Double?,
        maxHr: Int?,
        hrValidMs: Long,
        correctionCount: Int,
        revokedCount: Int,
    )

    @Query(INVALIDATE_SUMMARY_SQL)
    suspend fun invalidateSummary(sessionId: String)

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

    @Query(REVOKE_CORRECTION_SQL)
    suspend fun revokeCorrection(correctionId: String, utcMs: Long): Int

    @Query(INVALIDATE_SUMMARY_FOR_CORRECTION_SQL)
    suspend fun invalidateSummaryForCorrection(sessionId: String, correctionId: String)

    /** Adds corrections; a distance correction invalidates its session's cached summary in the same transaction. */
    @Transaction
    suspend fun insertCorrectionsInvalidating(rows: List<SessionCorrectionEntity>) {
        insertCorrections(rows)
        rows.filter { it.field in DISTANCE_FIELDS }.map { it.sessionId }.distinct().forEach { invalidateSummary(it) }
    }

    /**
     * Adds a distance correction. If the cached summary holds the only copy of the recorded distance (no stored fix;
     * see [CorrectionLayer.distanceToPreserve]), that value is first kept as a
     * [CorrectionField.RECORDED_DISTANCE_M] row, in the same transaction, so revoking the correction restores it.
     */
    @Transaction
    suspend fun insertDistanceCorrection(row: SessionCorrectionEntity, preservedId: String) {
        val id = row.sessionId
        val s = session(id)
        val cached = summary(id)
        val layer = CorrectionLayer(corrections(id).mapNotNull { it.toCorrection() })
        val keep = s?.let { layer.distanceToPreserve(it.manual, it.outdoor, locationFixCount(id), cached?.algorithmVersion, cached?.distanceM) }
        if (keep != null) {
            insertCorrections(listOf(SessionCorrectionEntity(preservedId, id, CorrectionField.RECORDED_DISTANCE_M.name, keep, row.createdUtcMs, null)))
        }
        insertCorrectionsInvalidating(listOf(row))
    }

    /** Revokes a correction of [sessionId]; a distance correction invalidates the cached summary in the same transaction. */
    @Transaction
    suspend fun revokeCorrectionInvalidating(sessionId: String, correctionId: String, utcMs: Long): Int {
        val n = revokeCorrection(correctionId, utcMs)
        if (n > 0) invalidateSummaryForCorrection(sessionId, correctionId)
        return n
    }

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

    /** Plan links of an endurance session (spec 3.3: deleting is final, links included). */
    @Query("DELETE FROM plan_link WHERE activity_kind = 'endurance' AND activity_id = :id")
    suspend fun deletePlanLinks(id: String)

    /** Removes the session and every row that belongs to it, its plan links too. Raw files are removed by the caller. */
    @Transaction
    suspend fun deleteSession(id: String) {
        deletePlanLinks(id)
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
