package malteish.athlete.strength

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import malteish.athlete.backup.RestoreSwitch
import malteish.athlete.data.LinkedStart
import malteish.athlete.data.PlanLinkEntity
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity
import malteish.athlete.data.StrengthDao
import malteish.athlete.data.StrengthEntryEntity
import malteish.athlete.data.StrengthRows
import malteish.athlete.data.StrengthWorkoutEntity
import malteish.athlete.data.toData
import malteish.athlete.data.toEntities
import malteish.athlete.data.toEntity
import malteish.athlete.data.toRows
import malteish.athlete.recording.Uuid7

/**
 * The strength log (spec 3.2, 3.3). Every write is one short transaction and is stored when the call returns, so a
 * confirmed set survives the process ending right after (spec 5.2). Recorded sets are never updated: edits, taking a
 * confirmation back and changing an exercise are correction rows, which can themselves be revoked.
 */
@Singleton
class StrengthRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dao: StrengthDao,
    private val settings: SettingDao,
    private val weeks: malteish.athlete.plan.StoredWeekUpdater,
    /** Weeks that have ended are stored before a template or exercise changes (spec 3.4): they keep the old wording. */
    private val plans: dagger.Lazy<malteish.athlete.plan.PlanStore>,
) {
    var now: () -> Long = System::currentTimeMillis

    private fun id(): String = Uuid7.generate(now())

    @Suppress("UNCHECKED_CAST")
    val data: Flow<StrengthData> = combine(
        dao.observeExercises(), dao.observeWorkouts(), dao.observeEntries(), dao.observeSets(),
        dao.observeCorrections(), dao.observeTemplates(), dao.observeTemplateItems(),
    ) { a ->
        StrengthRows(
            exercises = a[0] as List<malteish.athlete.data.StrengthExerciseEntity>,
            workouts = a[1] as List<StrengthWorkoutEntity>,
            entries = a[2] as List<StrengthEntryEntity>,
            sets = a[3] as List<malteish.athlete.data.StrengthSetEntity>,
            corrections = a[4] as List<malteish.athlete.data.StrengthCorrectionEntity>,
            templates = a[5] as List<malteish.athlete.data.StrengthTemplateEntity>,
            templateItems = a[6] as List<malteish.athlete.data.StrengthTemplateItemEntity>,
        ).toData()
    }

    suspend fun snapshot(): StrengthData = dao.all().toData()

    // ------------------------------------------------------------ settings

    private val _showRir = MutableStateFlow(false)

    /** RIR is hidden unless switched on (spec 3.2, decided). */
    val showRir: StateFlow<Boolean> = _showRir.asStateFlow()

    suspend fun loadSettings() {
        _showRir.value = settings.get(KEY_SHOW_RIR) == "true"
    }

    suspend fun setShowRir(on: Boolean) {
        _showRir.value = on
        settings.put(SettingEntity(KEY_SHOW_RIR, on.toString()))
    }

    // ------------------------------------------------------------ workouts

    /** Returns the existing or new active workout, or null if a restore has been staged. */
    suspend fun start(template: Template?, zone: ZoneId = ZoneId.systemDefault(), repeat: Workout? = null): String? =
        RestoreSwitch.recordingStart.withLock {
            require(repeat == null || template == null)
            dao.activeWorkout()?.let { return@withLock it.id }
            if (RestoreSwitch.pending(context.filesDir)) return@withLock null
            val start = now()
            val w = Workout(
                id = id(), state = WorkoutState.ACTIVE, startUtcMs = start, endUtcMs = null, timeZone = zone.id,
                localDate = Instant.ofEpochMilli(start).atZone(zone).toLocalDate().toString(), templateId = template?.id,
                entries = repeat?.entriesForRepeat(::id) ?: template?.let { entriesFrom(it, ::id) }.orEmpty(),
            )
            dao.startWorkout(StrengthData(workouts = listOf(w)).toRows())
        }

    /**
     * Starts a workout from a planned session and writes its plan link ([link] builds it for the new id) in the same
     * transaction. Nothing is started when a workout is active already or another workout holds the dated session
     * ([LinkedStart]).
     */
    suspend fun startFromPlan(template: Template, link: (String) -> PlanLinkEntity, zone: ZoneId = ZoneId.systemDefault()): LinkedStart {
        val start = now()
        val w = Workout(
            id = id(), state = WorkoutState.ACTIVE, startUtcMs = start, endUtcMs = null, timeZone = zone.id,
            localDate = Instant.ofEpochMilli(start).atZone(zone).toLocalDate().toString(), templateId = null,
            entries = entriesFrom(template, ::id),
        )
        return dao.startLinkedWorkout(StrengthData(workouts = listOf(w)).toRows(), link(w.id))
    }

    /**
     * Starts a workout from a weekly quota: from its template like a start from the template list (so set rows are
     * pre-filled with last time's values), or empty if the quota has no template (any more). Its link ([link] builds it
     * for the new id) is written in the same transaction. Returns null when a workout is active already.
     */
    suspend fun startFromQuota(template: Template?, link: (String) -> PlanLinkEntity, zone: ZoneId = ZoneId.systemDefault()): String? =
        RestoreSwitch.recordingStart.withLock {
            if (RestoreSwitch.pending(context.filesDir)) return@withLock null
            val start = now()
            val w = Workout(
                id = id(), state = WorkoutState.ACTIVE, startUtcMs = start, endUtcMs = null, timeZone = zone.id,
                localDate = Instant.ofEpochMilli(start).atZone(zone).toLocalDate().toString(), templateId = template?.id,
                entries = template?.let { entriesFrom(it, ::id) }.orEmpty(),
            )
            (dao.startLinkedWorkout(StrengthData(workouts = listOf(w)).toRows(), link(w.id)) as? LinkedStart.Started)?.id
        }

    /** A past workout entered afterwards (spec 3.3); its sets are added on its page. */
    suspend fun createManual(date: LocalDate, startTime: LocalTime, durationMin: Int, zone: ZoneId = ZoneId.systemDefault()): String {
        val start = date.atTime(startTime).atZone(zone).toInstant().toEpochMilli()
        val w = Workout(
            id = id(), state = WorkoutState.FINISHED, startUtcMs = start, endUtcMs = start + durationMin * 60_000L,
            timeZone = zone.id, localDate = date.toString(), manual = true,
        )
        // Finished workouts dated in a stored plan week update that week in the same transaction (spec 3.4).
        weeks.insertManualWorkout(w.toEntity())
        return w.id
    }

    suspend fun finish(workoutId: String) = weeks.finishWorkout(workoutId, now())

    /** Final deletion (spec 3.3), its plan links too; a stored plan week it counted in is updated with it. */
    suspend fun delete(workoutId: String) = weeks.deleteWorkout(workoutId)

    suspend fun addExercise(workoutId: String, ref: String): String {
        val entry = StrengthEntryEntity(id(), workoutId, 0, ref, null, null)
        return dao.appendEntry(entry).id
    }

    /** Removes an exercise without sets; false if it has sets (those are withdrawn or corrected instead). */
    suspend fun removeEmptyEntry(entryId: String): Boolean = dao.deleteEmptyEntry(entryId)

    /**
     * Stores a confirmed set. [addedLater] marks a set entered afterwards (spec 3.3). Returns the set id once it is
     * written.
     */
    suspend fun confirmSet(workoutId: String, entryId: String, values: SetValues, rir: Double?, flags: SetFlags, addedLater: Boolean = false): String {
        val set = LoggedSet(id(), values, rir, flags, now(), addedLater)
        return dao.appendSet(set.toEntity(workoutId, entryId, 0)).id
    }

    /** Takes a confirmation back without losing it (spec 3.3, stage 2 acceptance); returns the correction id. */
    suspend fun withdraw(workoutId: String, setId: String): String = addCorrection(workoutId, setId, StrengthField.WITHDRAWN, "true")

    /** Puts a withdrawn set back. */
    suspend fun restore(workoutId: String, setId: String) = addCorrection(workoutId, setId, StrengthField.WITHDRAWN, "false")

    suspend fun correctSet(workoutId: String, current: EffectiveSet, values: SetValues, rir: Double?, flags: SetFlags) {
        val rows = correctionsFor(current, values, rir, flags, ::id, now())
        if (rows.isNotEmpty()) dao.insertCorrections(rows.map { it.toEntity(workoutId) })
    }

    suspend fun changeExercise(workoutId: String, entryId: String, ref: String) = addCorrection(workoutId, entryId, StrengthField.EXERCISE, ref)

    /** Rates the whole workout 0–10, or removes the rating with null; the row's time is the time of rating (spec 3.9). */
    suspend fun setRating(workoutId: String, rpe: Int?) = addCorrection(workoutId, workoutId, StrengthField.RPE, rpe?.takeIf { it in 0..10 }?.toString())

    suspend fun revoke(correctionId: String) = dao.revokeCorrection(correctionId, now())

    private suspend fun addCorrection(workoutId: String, targetId: String, field: StrengthField, value: String?): String {
        val c = StrengthCorrection(id(), targetId, field, value, now())
        dao.insertCorrections(listOf(c.toEntity(workoutId)))
        return c.id
    }

    suspend fun setEntryNote(entryId: String, note: String) = dao.setEntryNote(entryId, note.trim().ifEmpty { null })
    suspend fun setWorkoutNote(workoutId: String, note: String) = dao.setWorkoutNote(workoutId, note.trim().ifEmpty { null })
    suspend fun setBodyWeight(workoutId: String, grams: Long?) = dao.setBodyWeight(workoutId, grams)

    /** Joins entry [index] with the one before it into a superset, or takes it out of its superset. */
    suspend fun setSuperset(workout: Workout, index: Int, linked: Boolean) {
        val groups = workout.entries.map { it.supersetGroup }.toMutableList()
        if (linked && index > 0) {
            val g = groups[index - 1] ?: ((groups.filterNotNull().maxOrNull() ?: 0) + 1)
            groups[index - 1] = g
            groups[index] = g
        } else {
            groups[index] = null
        }
        val normalised = normaliseSupersets(groups)
        workout.entries.forEachIndexed { i, e -> if (e.supersetGroup != normalised[i]) dao.setSupersetGroup(e.id, normalised[i]) }
    }

    // ------------------------------------------------------------ templates and exercises

    suspend fun saveTemplate(template: Template) {
        val (t, items) = template.copy(items = template.items.let { list ->
            val groups = normaliseSupersets(list.map { it.supersetGroup })
            list.mapIndexed { i, it -> it.copy(supersetGroup = groups[i]) }
        }).toEntities()
        plans.get().afterClosingWeeks { dao.saveTemplate(t, items) }
    }

    suspend fun deleteTemplate(id: String) = plans.get().afterClosingWeeks { dao.deleteTemplate(id) }

    suspend fun templateFromWorkout(workout: Workout, name: String): String {
        val t = templateFrom(workout, id(), name, now())
        saveTemplate(t)
        return t.id
    }

    fun newTemplate(name: String): Template = Template(id = id(), name = name, createdUtcMs = now())

    /** Creates or updates one of the user's own exercises. */
    suspend fun saveExercise(exercise: Exercise) = plans.get().afterClosingWeeks { dao.saveExercise(exercise.toEntity()) }

    fun newExerciseCreatedUtcMs(): Long = now()

    // ------------------------------------------------------------ exchange

    suspend fun exportJson(): String = snapshot().let { exportStrength(it, Catalogue(it.exercises), now()) }

    suspend fun exportCsv(language: String): String = snapshot().let { exportStrengthCsv(it, Catalogue(it.exercises), language) }

    /** Checks [text] against what is stored and, if it is valid, stores what is new in one transaction. */
    suspend fun import(text: String): StrengthImport {
        val existing = snapshot()
        // Parsing and checking a large file takes a while; keep it off the main thread.
        val result = withContext(Dispatchers.Default) { importStrength(text, existing, now()) }
        // Imported workouts dated in a stored plan week update that week in the same transaction, counted against the
        // week's stored quotas (spec 3.4), exactly as recording them late would.
        if (result is StrengthImport.Ready && !result.isEmpty) {
            // It may bring templates and exercises: weeks that have ended are stored first, as before any such change.
            plans.get().closeWeeks()
            weeks.importStrength(result.toAdd.toRows())
        }
        return result
    }

    companion object {
        const val KEY_SHOW_RIR = "strength_show_rir"
    }
}
