package malteish.athlete.data

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/** Rows of all plan and goal tables. */
data class PlanRows(
    val revisions: List<PlanRevisionEntity> = emptyList(),
    val keys: List<PlanKeyEntity> = emptyList(),
    val documents: List<PlanDocumentEntity> = emptyList(),
    val links: List<PlanLinkEntity> = emptyList(),
    val abilities: List<PlanAbilityEntity> = emptyList(),
    val goals: List<GoalEntity> = emptyList(),
    val milestones: List<GoalMilestoneEntity> = emptyList(),
    val entries: List<GoalEntryEntity> = emptyList(),
    /** Stored finished weeks (version 12). */
    val weeks: List<PlanWeekEntity> = emptyList(),
)

/** An endurance session with its derived figures, for plan-vs-actual, volumes and the calendar. */
data class EnduranceRow(
    val id: String,
    val sport: String,
    val outdoor: Boolean,
    val state: String,
    val startUtcMs: Long,
    val endUtcMs: Long?,
    val timeZone: String,
    val localDate: String,
    val manual: Boolean,
    val program: String?,
    val activeMs: Long?,
    val elapsedMs: Long?,
    val distanceM: Double?,
    val avgHr: Double?,
    val maxHr: Int?,
    val lastSeq: Long,
)

const val ENDURANCE_SQL = """
    SELECT s.id AS id, s.sport AS sport, s.outdoor AS outdoor, s.state AS state, s.start_utc_ms AS startUtcMs,
           s.end_utc_ms AS endUtcMs, s.time_zone AS timeZone, s.local_date AS localDate, s.manual AS manual,
           s.program AS program, m.active_ms AS activeMs, m.elapsed_ms AS elapsedMs, $SUMMARY_DISTANCE_SQL AS distanceM,
           m.avg_hr AS avgHr, m.max_hr AS maxHr, s.last_seq AS lastSeq
    FROM session s LEFT JOIN session_summary m ON m.session_id = s.id
    ORDER BY s.start_utc_ms
"""

const val SESSION_CORRECTIONS_SQL = "SELECT *, rowid AS seq FROM session_correction ORDER BY rowid"

/**
 * A workout as plan quotas count it (core:plan `PlanActivity`). [sport] is the stored recording sport name. Only a
 * [finished] workout counts; a running or interrupted one is shown as in progress.
 */
data class ActivityRow(
    val id: String,
    val kind: String,
    val localDate: String,
    val sport: String?,
    val templateId: String?,
    val startUtcMs: Long,
    val finished: Boolean = true,
)

const val ACTIVITY_ROWS_SQL = """
    SELECT id, 'endurance' AS kind, local_date AS localDate, sport AS sport, CAST(NULL AS TEXT) AS templateId, start_utc_ms AS startUtcMs,
           (state = 'FINISHED') AS finished FROM session
    UNION ALL
    SELECT id, 'strength' AS kind, local_date AS localDate, CAST(NULL AS TEXT) AS sport, template_id AS templateId, start_utc_ms AS startUtcMs,
           (state = 'finished') AS finished FROM strength_workout
"""

/**
 * Whether the dated session `(planId, internalId)` is held by an unrevoked link of a workout other than
 * `(kind, activityId)`, finished or not. A dated session is claimed by one workout only; quotas take several, so quota
 * links are not looked at. Used inside each write transaction that links a workout to a dated session.
 */
const val SESSION_TAKEN_SQL = """
    SELECT EXISTS(SELECT 1 FROM plan_link WHERE target_type = '$LINK_SESSION' AND plan_id = :planId
      AND session_internal_id = :internalId AND revoked_utc_ms IS NULL AND NOT (activity_kind = :kind AND activity_id = :activityId))
"""

class EnduranceSnapshot(val endurance: List<EnduranceRow>, val corrections: List<StoredCorrection>)

@Dao
interface PlanDao {
    @Query(ENDURANCE_SQL)
    fun observeEndurance(): Flow<List<EnduranceRow>>

    /** All session corrections in storage order. */
    @Query(SESSION_CORRECTIONS_SQL)
    fun observeSessionCorrections(): Flow<List<StoredCorrection>>

    @Query(ENDURANCE_SQL)
    suspend fun endurance(): List<EnduranceRow>

    @Query(SESSION_CORRECTIONS_SQL)
    suspend fun sessionCorrections(): List<StoredCorrection>

    /**
     * Sessions with their summaries and all corrections, read once in one transaction: a consistent, current state
     * for an export, never a value cached by a flow.
     */
    @Transaction
    suspend fun enduranceSnapshot(): EnduranceSnapshot = EnduranceSnapshot(endurance(), sessionCorrections())

    /** First location fix of a session, for the evaluation export's optional start point. */
    @Query("SELECT * FROM location_fix WHERE session_id = :id ORDER BY seq LIMIT 1")
    suspend fun firstFix(id: String): LocationFixEntity?

    @Query("SELECT * FROM plan_revision ORDER BY plan_id, number")
    fun observeRevisions(): Flow<List<PlanRevisionEntity>>

    @Query("SELECT * FROM plan_key")
    fun observeKeys(): Flow<List<PlanKeyEntity>>

    @Query("SELECT * FROM plan_document")
    fun observeDocuments(): Flow<List<PlanDocumentEntity>>

    /** In storage order, which decides the link in force; the wall clock cannot change it. */
    @Query("SELECT * FROM plan_link ORDER BY rowid")
    fun observeLinks(): Flow<List<PlanLinkEntity>>

    @Query("SELECT * FROM plan_ability ORDER BY name")
    fun observeAbilities(): Flow<List<PlanAbilityEntity>>

    @Query("SELECT * FROM plan_week ORDER BY plan_id, start_date")
    fun observeWeeks(): Flow<List<PlanWeekEntity>>

    @Query("SELECT * FROM plan_week ORDER BY plan_id, start_date")
    suspend fun weeks(): List<PlanWeekEntity>

    @Query("SELECT * FROM goal ORDER BY created_utc_ms")
    fun observeGoals(): Flow<List<GoalEntity>>

    @Query("SELECT * FROM goal_milestone ORDER BY date, id")
    fun observeMilestones(): Flow<List<GoalMilestoneEntity>>

    @Query("SELECT * FROM goal_entry ORDER BY local_date, created_utc_ms")
    fun observeEntries(): Flow<List<GoalEntryEntity>>

    /** Every workout, endurance and strength, for links and quota counting. */
    @Query(ACTIVITY_ROWS_SQL)
    fun observeActivities(): Flow<List<ActivityRow>>

    @Query(ACTIVITY_ROWS_SQL)
    suspend fun activities(): List<ActivityRow>

    @Query("SELECT * FROM plan_revision ORDER BY plan_id, number")
    suspend fun revisions(): List<PlanRevisionEntity>

    @Query("SELECT * FROM plan_key")
    suspend fun keys(): List<PlanKeyEntity>

    @Query("SELECT * FROM plan_document")
    suspend fun documents(): List<PlanDocumentEntity>

    @Query("SELECT * FROM plan_link ORDER BY rowid")
    suspend fun links(): List<PlanLinkEntity>

    @Query("SELECT * FROM plan_ability ORDER BY name")
    suspend fun abilities(): List<PlanAbilityEntity>

    @Query("SELECT * FROM goal ORDER BY created_utc_ms")
    suspend fun goals(): List<GoalEntity>

    @Query("SELECT * FROM goal_milestone ORDER BY date, id")
    suspend fun milestones(): List<GoalMilestoneEntity>

    @Query("SELECT * FROM goal_entry ORDER BY local_date, created_utc_ms")
    suspend fun entries(): List<GoalEntryEntity>

    @Transaction
    suspend fun all(): PlanRows = PlanRows(revisions(), keys(), documents(), links(), abilities(), goals(), milestones(), entries(), weeks())

    @Insert
    suspend fun insertRevisions(rows: List<PlanRevisionEntity>)

    @Insert
    suspend fun insertKeys(rows: List<PlanKeyEntity>)

    @Upsert
    suspend fun upsertDocuments(rows: List<PlanDocumentEntity>)

    @Query("DELETE FROM plan_document WHERE plan_id = :planId AND document_identity = :identity")
    suspend fun deleteDocument(planId: String, identity: String)

    /**
     * Writes what one plan transaction committed, all or nothing, with the automatic quota counts of the running week
     * pinned as links before the change ([links], core:plan QuotaBook.liveAutomatic), so the change moves none.
     */
    @Transaction
    suspend fun writeCommits(
        revisions: List<PlanRevisionEntity>,
        keys: List<PlanKeyEntity>,
        forget: List<PlanDocumentEntity>,
        remember: List<PlanDocumentEntity>,
        links: List<PlanLinkEntity> = emptyList(),
    ) {
        insertRevisions(revisions)
        insertKeys(keys)
        forget.forEach { deleteDocument(it.planId, it.documentIdentity) }
        upsertDocuments(remember)
        links.forEach { relink(it) }
    }

    /**
     * Stores finished weeks: a new one, or a stored one counted again after the user's action (core:plan StoredWeeks).
     * Replace, not @Upsert: nothing refers to a plan_week row, and replace does not depend on reading SQLite's message.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWeeks(rows: List<PlanWeekEntity>)

    /** The local date of a workout, by kind and ID; null if it does not exist. */
    @Query(
        "SELECT local_date FROM session WHERE :kind = 'endurance' AND id = :id " +
            "UNION ALL SELECT local_date FROM strength_workout WHERE :kind = 'strength' AND id = :id",
    )
    suspend fun activityDate(kind: String, id: String): String?

    /** Deletes every link to [planId], to quotas and dated sessions, in force or taken back (deleting the plan). */
    @Query("DELETE FROM plan_link WHERE plan_id = :planId")
    suspend fun deleteLinksOfPlan(planId: String)

    @Query("DELETE FROM plan_week WHERE plan_id = :planId")
    suspend fun deleteWeeks(planId: String)

    @Query("DELETE FROM plan_revision WHERE plan_id = :planId")
    suspend fun deleteRevisions(planId: String)

    @Query("DELETE FROM plan_key WHERE plan_id = :planId")
    suspend fun deleteKeys(planId: String)

    @Query("DELETE FROM plan_document WHERE plan_id = :planId")
    suspend fun deleteDocuments(planId: String)

    /** Final deletion of a plan with its stored weeks; its links are deleted by the caller in the same transaction. */
    @Transaction
    suspend fun deletePlan(planId: String) {
        deleteRevisions(planId)
        deleteKeys(planId)
        deleteDocuments(planId)
        deleteWeeks(planId)
    }

    @Insert
    suspend fun insertLink(link: PlanLinkEntity)

    /** A workout is its kind and ID together: an endurance session and a strength workout may share an ID. */
    @Query("UPDATE plan_link SET revoked_utc_ms = :utcMs WHERE activity_kind = :kind AND activity_id = :activityId AND revoked_utc_ms IS NULL")
    suspend fun revokeLinks(kind: String, activityId: String, utcMs: Long)

    @Query(SESSION_TAKEN_SQL)
    suspend fun sessionTaken(planId: String, internalId: String, kind: String, activityId: String): Boolean

    /**
     * Replaces the link in force of a workout with [link], a link to a dated session, unless another workout holds
     * that session already ([SESSION_TAKEN_SQL]): then nothing is written, the workout keeps its link, and the result
     * is false.
     */
    @Transaction
    suspend fun relinkToSession(link: PlanLinkEntity): Boolean {
        if (sessionTaken(link.planId, link.sessionInternalId, link.activityKind, link.activityId)) return false
        relink(link)
        return true
    }

    /** Replaces the link in force of an activity with [link] in one step. */
    @Transaction
    suspend fun relink(link: PlanLinkEntity) {
        revokeLinks(link.activityKind, link.activityId, link.createdUtcMs)
        insertLink(link)
    }

    @Upsert
    suspend fun upsertAbility(row: PlanAbilityEntity)

    @Upsert
    suspend fun upsertGoal(row: GoalEntity)

    /** A deleted goal is no longer anyone's fallback. */
    @Query("UPDATE goal SET fallback_key = NULL, fallback_activated_utc_ms = NULL WHERE fallback_key = :key")
    suspend fun clearFallbackTo(key: String)

    @Query("DELETE FROM goal WHERE `key` = :key")
    suspend fun deleteGoalRow(key: String)

    @Query("DELETE FROM goal_milestone WHERE goal_key = :key")
    suspend fun deleteMilestonesOf(key: String)

    @Query("DELETE FROM goal_entry WHERE goal_key = :key")
    suspend fun deleteEntriesOf(key: String)

    @Transaction
    suspend fun deleteGoal(key: String) {
        clearFallbackTo(key)
        deleteMilestonesOf(key)
        deleteEntriesOf(key)
        deleteGoalRow(key)
    }

    @Upsert
    suspend fun upsertMilestone(row: GoalMilestoneEntity)

    @Query("SELECT done_utc_ms FROM goal_milestone WHERE id = :id")
    suspend fun milestoneDoneUtcMs(id: String): Long?

    /** Stores [row] ticked or not by [done]; a milestone that stays ticked keeps the time it was first ticked. */
    @Transaction
    suspend fun saveMilestone(row: GoalMilestoneEntity, done: Boolean, nowUtcMs: Long) {
        upsertMilestone(row.copy(doneUtcMs = malteish.athlete.plan.milestoneDoneUtcMs(done, milestoneDoneUtcMs(row.id), nowUtcMs)))
    }

    @Query("DELETE FROM goal_milestone WHERE id = :id")
    suspend fun deleteMilestone(id: String)

    @Insert
    suspend fun insertEntry(row: GoalEntryEntity)

    @Query("DELETE FROM goal_entry WHERE id = :id")
    suspend fun deleteEntry(id: String)
}
