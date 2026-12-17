package malteish.athlete.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/*
 * Strength training (spec 3.2, stage 2). Workouts live in their own tables beside endurance sessions; their columns
 * are named workout_id, never session_id, because the backup's reference check ties session_id to `session`.
 * The domain model is in core:strength; StrengthMapping.kt converts both ways.
 */

/** An exercise the user created (`local:` reference). Built-in exercises are code, not rows. */
@Entity(tableName = "strength_exercise")
data class StrengthExerciseEntity(
    /** Full reference, e.g. `local:weighted-pull-up`. */
    @PrimaryKey val ref: String,
    val name: String,
    /** Plan exchange profile id, e.g. `weight_reps`. Not changed once sets refer to the exercise. */
    val profile: String,
    @ColumnInfo(name = "load_convention") val loadConvention: String,
    /** Muscle ids separated by commas. */
    @ColumnInfo(name = "primary_muscles") val primaryMuscles: String,
    @ColumnInfo(name = "secondary_muscles") val secondaryMuscles: String,
    val equipment: String?,
    @ColumnInfo(name = "variant_of") val variantOf: String?,
    val instructions: String?,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
)

@Entity(tableName = "strength_workout", indices = [Index("start_utc_ms")])
data class StrengthWorkoutEntity(
    @PrimaryKey val id: String,
    /** [malteish.athlete.strength.WorkoutState] id. */
    val state: String,
    @ColumnInfo(name = "start_utc_ms") val startUtcMs: Long,
    @ColumnInfo(name = "end_utc_ms") val endUtcMs: Long?,
    @ColumnInfo(name = "time_zone") val timeZone: String,
    @ColumnInfo(name = "local_date") val localDate: String,
    @ColumnInfo(name = "template_id") val templateId: String?,
    val note: String?,
    @ColumnInfo(name = "body_weight_g") val bodyWeightG: Long?,
    @ColumnInfo(defaultValue = "0") val manual: Boolean = false,
)

/** One exercise of a workout. */
@Entity(tableName = "strength_entry", indices = [Index("workout_id")])
data class StrengthEntryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "workout_id") val workoutId: String,
    val position: Int,
    @ColumnInfo(name = "exercise_ref") val exerciseRef: String,
    @ColumnInfo(name = "superset_group") val supersetGroup: Int?,
    val note: String?,
    @ColumnInfo(name = "source_entry_id") val sourceEntryId: String? = null,
)

/** A confirmed set as entered; never updated (spec 1.2). Changes are rows in `strength_correction`. */
@Entity(tableName = "strength_set", indices = [Index("entry_id"), Index("workout_id")])
data class StrengthSetEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "workout_id") val workoutId: String,
    @ColumnInfo(name = "entry_id") val entryId: String,
    val position: Int,
    /** Thousandths of the load unit: grams, or thousandths of a machine level. */
    @ColumnInfo(name = "load_milli") val loadMilli: Long?,
    val reps: Int?,
    @ColumnInfo(name = "duration_s") val durationS: Int?,
    @ColumnInfo(name = "distance_m") val distanceM: Int?,
    val rir: Double?,
    val warmup: Boolean,
    @ColumnInfo(name = "drop_set") val dropSet: Boolean,
    @ColumnInfo(name = "to_failure") val toFailure: Boolean,
    @ColumnInfo(name = "confirmed_utc_ms") val confirmedUtcMs: Long,
    @ColumnInfo(name = "added_later") val addedLater: Boolean,
)

/** Correction layer of the strength log: only added, revoked instead of deleted (spec 1.2, 3.3). */
@Entity(tableName = "strength_correction", indices = [Index("workout_id")])
data class StrengthCorrectionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "workout_id") val workoutId: String,
    /** Id of a set or an entry. */
    @ColumnInfo(name = "target_id") val targetId: String,
    /** [malteish.athlete.strength.StrengthField] id. */
    val field: String,
    val value: String?,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
    @ColumnInfo(name = "revoked_utc_ms") val revokedUtcMs: Long?,
)

@Entity(tableName = "strength_template")
data class StrengthTemplateEntity(
    @PrimaryKey val id: String,
    val name: String,
    val note: String?,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
)

@Entity(tableName = "strength_template_item", primaryKeys = ["template_id", "position"])
data class StrengthTemplateItemEntity(
    @ColumnInfo(name = "template_id") val templateId: String,
    val position: Int,
    @ColumnInfo(name = "exercise_ref") val exerciseRef: String,
    @ColumnInfo(name = "superset_group") val supersetGroup: Int?,
    val sets: Int,
    @ColumnInfo(name = "load_milli") val loadMilli: Long?,
    val reps: Int?,
    @ColumnInfo(name = "duration_s") val durationS: Int?,
    @ColumnInfo(name = "distance_m") val distanceM: Int?,
    val note: String?,
)
