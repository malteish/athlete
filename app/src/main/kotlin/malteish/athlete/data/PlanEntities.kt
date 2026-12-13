package malteish.athlete.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/*
 * Plans, goals and the links between workouts and planned sessions (spec 3.4–3.6, 7 "Planung"; stage 3). The plan
 * logic is in core:plan; these rows only keep its state. Column names avoid session_id and workout_id, which the
 * backup's reference check ties to the session and workout tables.
 */

/**
 * One revision of a plan. [state] is the canonical text of the whole plan ([malteish.athlete.plan.toStoredJson]), so
 * the checksum in [id] can be recomputed after a restore. Rows are only added; a revert adds a revision too.
 */
@Entity(tableName = "plan_revision", primaryKeys = ["plan_id", "id"])
data class PlanRevisionEntity(
    @ColumnInfo(name = "plan_id") val planId: String,
    val id: String,
    val number: Int,
    @ColumnInfo(name = "parent_id") val parentId: String?,
    val state: String,
    /** [malteish.athlete.plan.RevisionSource] name: LOCAL, IMPORT or REVERT. */
    val source: String,
    @ColumnInfo(name = "document_identity") val documentIdentity: String?,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
)

/** The internal ID a key of a plan was mapped to when it was first seen (spec 3.5, Identität). Never changed. */
@Entity(tableName = "plan_key", primaryKeys = ["plan_id", "kind", "key"])
data class PlanKeyEntity(
    @ColumnInfo(name = "plan_id") val planId: String,
    /** [malteish.athlete.plan.EntityKind] id. */
    val kind: String,
    val key: String,
    @ColumnInfo(name = "internal_id") val internalId: String,
)

/** Identity of an imported document, so importing it again creates no revision (spec 3.5). */
@Entity(tableName = "plan_document", primaryKeys = ["plan_id", "document_identity"])
data class PlanDocumentEntity(
    @ColumnInfo(name = "plan_id") val planId: String,
    @ColumnInfo(name = "document_identity") val documentIdentity: String,
)

/**
 * Links a workout (endurance session or strength workout) to a planned session or a weekly quota, with the target pinned
 * at that moment ("Soll-Fassung", spec 3.4) as full text. Rows are only added; unlinking revokes a row. The link in
 * force for an activity is its newest row that is not revoked, so a workout counts for at most one session or quota.
 * For a quota ([targetType] `quota`, version 12) [sessionKey] and [sessionInternalId] hold the quota's key and
 * internal ID and [target] a [malteish.athlete.plan.QuotaTarget]. A workout with any row, even a revoked one, is
 * never counted for a quota automatically: detaching an automatic count writes a revoked quota row. A workout is
 * identified by [activityKind] and [activityId] together; deleting the workout deletes its rows.
 */
@Entity(tableName = "plan_link", indices = [Index("activity_id")])
data class PlanLinkEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "activity_id") val activityId: String,
    /** `endurance` or `strength`. */
    @ColumnInfo(name = "activity_kind") val activityKind: String,
    @ColumnInfo(name = "plan_id") val planId: String,
    @ColumnInfo(name = "session_key") val sessionKey: String,
    @ColumnInfo(name = "session_internal_id") val sessionInternalId: String,
    /** [malteish.athlete.plan.TargetVersion] as JSON. */
    val target: String,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
    @ColumnInfo(name = "revoked_utc_ms") val revokedUtcMs: Long?,
    /** [LINK_SESSION] or [LINK_QUOTA]. */
    @ColumnInfo(name = "target_type", defaultValue = LINK_SESSION) val targetType: String = LINK_SESSION,
)

const val LINK_SESSION = "session"
const val LINK_QUOTA = "quota"

/**
 * A finished week of a plan, stored at the first evaluation after it ended (version 12; core:plan Quotas.kt): its days
 * and the weekly quotas it asked for. [content] is a [malteish.athlete.plan.ClosedWeek] as JSON: a read-only record,
 * counted again only after the user's action on the week's workouts or days (StoredWeekUpdater); deleting the plan
 * deletes it. The workouts that counted in the week, automatic ones included, are in [content].
 */
@Entity(tableName = "plan_week", primaryKeys = ["plan_id", "start_date"])
data class PlanWeekEntity(
    @ColumnInfo(name = "plan_id") val planId: String,
    @ColumnInfo(name = "start_date") val startDate: String,
    @ColumnInfo(name = "end_date") val endDate: String,
    val content: String,
    @ColumnInfo(name = "closed_utc_ms") val closedUtcMs: Long,
)

/** An ability tag the user defined (`local:` reference, spec 3.4). The suggested ones are built in. */
@Entity(tableName = "plan_ability")
data class PlanAbilityEntity(
    @PrimaryKey val ref: String,
    val name: String,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
)

/** A goal (spec 3.6); plans refer to it as `local:<key>`. */
@Entity(tableName = "goal")
data class GoalEntity(
    @PrimaryKey val key: String,
    val title: String,
    /** [malteish.athlete.plan.GoalType] id. */
    val type: String,
    val metric: String,
    val unit: String,
    /** [malteish.athlete.plan.Direction] id. */
    val direction: String,
    @ColumnInfo(name = "target_value") val targetValue: Double?,
    @ColumnInfo(name = "window_start") val windowStart: String?,
    @ColumnInfo(name = "window_end") val windowEnd: String?,
    @ColumnInfo(name = "required_weeks") val requiredWeeks: Int?,
    @ColumnInfo(name = "min_coverage") val minCoverage: Double?,
    @ColumnInfo(name = "event_date") val eventDate: String?,
    @ColumnInfo(name = "event_details") val eventDetails: String?,
    val notes: String?,
    @ColumnInfo(defaultValue = "0") val closed: Boolean = false,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
    /** Key of the fallback goal (spec 3.6, "Ausweichziel"); references never form a cycle. */
    @ColumnInfo(name = "fallback_key") val fallbackKey: String? = null,
    /** When the user activated the fallback; only ever set by an explicit action. */
    @ColumnInfo(name = "fallback_activated_utc_ms") val fallbackActivatedUtcMs: Long? = null,
)

@Entity(tableName = "goal_milestone", indices = [Index("goal_key")])
data class GoalMilestoneEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "goal_key") val goalKey: String,
    val title: String,
    val date: String,
    @ColumnInfo(name = "target_value") val targetValue: Double?,
    @ColumnInfo(name = "done_utc_ms") val doneUtcMs: Long?,
)

/** A value entered for a performance goal. */
@Entity(tableName = "goal_entry", indices = [Index("goal_key")])
data class GoalEntryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "goal_key") val goalKey: String,
    @ColumnInfo(name = "local_date") val localDate: String,
    val value: Double,
    val note: String?,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
)
