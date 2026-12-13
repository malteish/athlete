package malteish.athlete.data

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow
import malteish.athlete.strength.hasStoredSets

/** Rows of all strength tables; the repository turns them into a [malteish.athlete.strength.StrengthData]. */
data class StrengthRows(
    val exercises: List<StrengthExerciseEntity> = emptyList(),
    val workouts: List<StrengthWorkoutEntity> = emptyList(),
    val entries: List<StrengthEntryEntity> = emptyList(),
    val sets: List<StrengthSetEntity> = emptyList(),
    val corrections: List<StrengthCorrectionEntity> = emptyList(),
    val templates: List<StrengthTemplateEntity> = emptyList(),
    val templateItems: List<StrengthTemplateItemEntity> = emptyList(),
)

/** What starting a linked strength workout did ([StrengthDao.startLinkedWorkout]). */
sealed interface LinkedStart {
    data class Started(val id: String) : LinkedStart

    /** A workout is active already; nothing was written. */
    data object Active : LinkedStart

    /** The dated session is held by another workout already; nothing was written. */
    data object SessionTaken : LinkedStart
}

@Dao
interface StrengthDao {
    @Query("SELECT * FROM strength_exercise ORDER BY ref")
    fun observeExercises(): Flow<List<StrengthExerciseEntity>>

    @Query("SELECT * FROM strength_workout ORDER BY start_utc_ms")
    fun observeWorkouts(): Flow<List<StrengthWorkoutEntity>>

    @Query("SELECT * FROM strength_entry ORDER BY workout_id, position")
    fun observeEntries(): Flow<List<StrengthEntryEntity>>

    @Query("SELECT * FROM strength_set ORDER BY entry_id, position")
    fun observeSets(): Flow<List<StrengthSetEntity>>

    /** In storage order (rowid), which decides the newest correction; the wall clock cannot change it. */
    @Query("SELECT * FROM strength_correction ORDER BY rowid")
    fun observeCorrections(): Flow<List<StrengthCorrectionEntity>>

    @Query("SELECT * FROM strength_template ORDER BY name")
    fun observeTemplates(): Flow<List<StrengthTemplateEntity>>

    @Query("SELECT * FROM strength_template_item ORDER BY template_id, position")
    fun observeTemplateItems(): Flow<List<StrengthTemplateItemEntity>>

    @Query("SELECT * FROM strength_exercise")
    suspend fun exercises(): List<StrengthExerciseEntity>

    @Query("SELECT * FROM strength_workout")
    suspend fun workouts(): List<StrengthWorkoutEntity>

    @Query("SELECT * FROM strength_entry")
    suspend fun entries(): List<StrengthEntryEntity>

    @Query("SELECT * FROM strength_set")
    suspend fun sets(): List<StrengthSetEntity>

    @Query("SELECT * FROM strength_correction ORDER BY rowid")
    suspend fun corrections(): List<StrengthCorrectionEntity>

    @Query("SELECT * FROM strength_template")
    suspend fun templates(): List<StrengthTemplateEntity>

    @Query("SELECT * FROM strength_template_item")
    suspend fun templateItems(): List<StrengthTemplateItemEntity>

    @Transaction
    suspend fun all(): StrengthRows = StrengthRows(exercises(), workouts(), entries(), sets(), corrections(), templates(), templateItems())

    @Query("SELECT * FROM strength_workout WHERE state = 'active' ORDER BY start_utc_ms DESC LIMIT 1")
    suspend fun activeWorkout(): StrengthWorkoutEntity?

    @Query("SELECT COALESCE(MAX(position) + 1, 0) FROM strength_set WHERE entry_id = :entryId")
    suspend fun nextSetPosition(entryId: String): Int

    @Query("SELECT COALESCE(MAX(position) + 1, 0) FROM strength_entry WHERE workout_id = :workoutId")
    suspend fun nextEntryPosition(workoutId: String): Int

    @Insert
    suspend fun insertWorkout(workout: StrengthWorkoutEntity)

    @Insert
    suspend fun insertEntries(entries: List<StrengthEntryEntity>)

    @Insert
    suspend fun insertSets(sets: List<StrengthSetEntity>)

    @Insert
    suspend fun insertCorrections(corrections: List<StrengthCorrectionEntity>)

    @Upsert
    suspend fun upsertExercise(exercise: StrengthExerciseEntity)

    @Query("SELECT load_convention FROM strength_exercise WHERE ref = :ref")
    suspend fun exerciseLoadConvention(ref: String): String?

    /** Keeps the stored convention if a set was saved before this exercise edit reached the database. */
    @Transaction
    suspend fun saveExercise(exercise: StrengthExerciseEntity) {
        val stored = exerciseLoadConvention(exercise.ref)
        val row = if (stored != null && stored != exercise.loadConvention && hasStoredSets(exercise.ref, all().toData().workouts)) {
            exercise.copy(loadConvention = stored)
        } else {
            exercise
        }
        upsertExercise(row)
    }

    @Insert
    suspend fun insertExercises(exercises: List<StrengthExerciseEntity>)

    @Insert
    suspend fun insertTemplates(templates: List<StrengthTemplateEntity>)

    @Insert
    suspend fun insertTemplateItems(items: List<StrengthTemplateItemEntity>)

    /**
     * Appends a confirmed set at the end of its entry in one transaction. Once this returns the set is stored
     * (spec 5.2: "Ein bestätigter Satz ist gespeichert").
     */
    @Transaction
    suspend fun appendSet(set: StrengthSetEntity): StrengthSetEntity {
        val positioned = set.copy(position = nextSetPosition(set.entryId))
        insertSets(listOf(positioned))
        return positioned
    }

    @Transaction
    suspend fun appendEntry(entry: StrengthEntryEntity): StrengthEntryEntity {
        val positioned = entry.copy(position = nextEntryPosition(entry.workoutId))
        insertEntries(listOf(positioned))
        return positioned
    }

    /** Starts [rows] (one active workout) unless a workout is active already; returns the id of the active one. */
    @Transaction
    suspend fun startWorkout(rows: StrengthRows): String {
        activeWorkout()?.let { return it.id }
        insertAll(rows)
        return rows.workouts.single().id
    }

    @Insert
    suspend fun insertPlanLink(link: PlanLinkEntity)

    @Query(SESSION_TAKEN_SQL)
    suspend fun planSessionTaken(planId: String, internalId: String, kind: String, activityId: String): Boolean

    /**
     * Starts [rows] (one active workout) linked to a planned session or a quota by [link], both in one transaction.
     * Writes nothing when a workout is active already, so a double tap cannot link the same workout twice, or when
     * [link] is to a dated session another workout holds already ([SESSION_TAKEN_SQL]).
     */
    @Transaction
    suspend fun startLinkedWorkout(rows: StrengthRows, link: PlanLinkEntity): LinkedStart {
        if (activeWorkout() != null) return LinkedStart.Active
        if (link.targetType == LINK_SESSION && planSessionTaken(link.planId, link.sessionInternalId, link.activityKind, link.activityId)) {
            return LinkedStart.SessionTaken
        }
        insertAll(rows)
        insertPlanLink(link)
        return LinkedStart.Started(rows.workouts.single().id)
    }

    @Query("UPDATE strength_correction SET revoked_utc_ms = :nowUtcMs WHERE id = :id AND revoked_utc_ms IS NULL")
    suspend fun revokeCorrection(id: String, nowUtcMs: Long)

    @Query("UPDATE strength_workout SET state = :state, end_utc_ms = :endUtcMs WHERE id = :id")
    suspend fun setWorkoutState(id: String, state: String, endUtcMs: Long?)

    @Query("UPDATE strength_workout SET note = :note WHERE id = :id")
    suspend fun setWorkoutNote(id: String, note: String?)

    @Query("UPDATE strength_workout SET body_weight_g = :grams WHERE id = :id")
    suspend fun setBodyWeight(id: String, grams: Long?)

    @Query("UPDATE strength_entry SET note = :note WHERE id = :id")
    suspend fun setEntryNote(id: String, note: String?)

    @Query("UPDATE strength_entry SET superset_group = :group WHERE id = :id")
    suspend fun setSupersetGroup(id: String, group: Int?)

    @Query("SELECT COUNT(*) FROM strength_set WHERE entry_id = :entryId")
    suspend fun setCount(entryId: String): Int

    @Query("DELETE FROM strength_entry WHERE id = :id")
    suspend fun deleteEntryRow(id: String)

    @Query("DELETE FROM strength_correction WHERE target_id = :targetId")
    suspend fun deleteTargetCorrections(targetId: String)

    /**
     * Removes an exercise that has no sets yet (added by mistake), with any exercise change made to it, so no
     * correction is left pointing at nothing (an export would drop it). Entries with sets are corrected instead.
     */
    @Transaction
    suspend fun deleteEmptyEntry(id: String): Boolean {
        if (setCount(id) > 0) return false
        deleteTargetCorrections(id)
        deleteEntryRow(id)
        return true
    }

    @Query("DELETE FROM strength_correction WHERE workout_id = :id")
    suspend fun deleteWorkoutCorrections(id: String)

    @Query("DELETE FROM strength_set WHERE workout_id = :id")
    suspend fun deleteWorkoutSets(id: String)

    @Query("DELETE FROM strength_entry WHERE workout_id = :id")
    suspend fun deleteWorkoutEntries(id: String)

    @Query("DELETE FROM strength_workout WHERE id = :id")
    suspend fun deleteWorkoutRow(id: String)

    /** Plan links of a strength workout (spec 3.3: deleting is final, links included). */
    @Query("DELETE FROM plan_link WHERE activity_kind = 'strength' AND activity_id = :id")
    suspend fun deletePlanLinks(id: String)

    /** Explicit, final deletion of a workout with everything in it, its plan links too (spec 1.2, 3.3). */
    @Transaction
    suspend fun deleteWorkout(id: String) {
        deletePlanLinks(id)
        deleteWorkoutCorrections(id)
        deleteWorkoutSets(id)
        deleteWorkoutEntries(id)
        deleteWorkoutRow(id)
    }

    @Upsert
    suspend fun upsertTemplate(template: StrengthTemplateEntity)

    @Query("DELETE FROM strength_template_item WHERE template_id = :id")
    suspend fun deleteTemplateItems(id: String)

    @Query("DELETE FROM strength_template WHERE id = :id")
    suspend fun deleteTemplateRow(id: String)

    @Transaction
    suspend fun saveTemplate(template: StrengthTemplateEntity, items: List<StrengthTemplateItemEntity>) {
        upsertTemplate(template)
        deleteTemplateItems(template.id)
        if (items.isNotEmpty()) insertTemplateItems(items)
    }

    @Transaction
    suspend fun deleteTemplate(id: String) {
        deleteTemplateItems(id)
        deleteTemplateRow(id)
    }

    /** Stores an import all at once (spec 3.5 rule taken over: all or nothing). */
    @Transaction
    suspend fun insertAll(rows: StrengthRows) {
        if (rows.exercises.isNotEmpty()) insertExercises(rows.exercises)
        if (rows.templates.isNotEmpty()) insertTemplates(rows.templates)
        if (rows.templateItems.isNotEmpty()) insertTemplateItems(rows.templateItems)
        rows.workouts.forEach { insertWorkout(it) }
        if (rows.entries.isNotEmpty()) insertEntries(rows.entries)
        if (rows.sets.isNotEmpty()) insertSets(rows.sets)
        if (rows.corrections.isNotEmpty()) insertCorrections(rows.corrections)
    }
}
