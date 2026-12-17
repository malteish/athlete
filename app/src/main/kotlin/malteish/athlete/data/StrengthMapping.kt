package malteish.athlete.data

import malteish.athlete.strength.Exercise
import malteish.athlete.strength.LoadConvention
import malteish.athlete.strength.LoggedSet
import malteish.athlete.strength.Muscle
import malteish.athlete.strength.SetFlags
import malteish.athlete.strength.SetValues
import malteish.athlete.strength.StrengthCorrection
import malteish.athlete.strength.StrengthData
import malteish.athlete.strength.StrengthField
import malteish.athlete.strength.Template
import malteish.athlete.strength.TemplateItem
import malteish.athlete.strength.Workout
import malteish.athlete.strength.WorkoutEntry
import malteish.athlete.strength.WorkoutState
import malteish.athlete.strength.ownInstruction
import malteish.athlete.strength.profileById
import malteish.athlete.strength.profileId

/*
 * Rows ↔ domain model of the strength log. Pure functions, so the round trip is tested without a database
 * (StrengthMappingTest). Rows that cannot be read (an unknown profile or field name from a newer version) are
 * skipped rather than guessed.
 */

private fun muscles(text: String): List<Muscle> = text.split(',').mapNotNull { Muscle.byId(it.trim()) }

fun StrengthExerciseEntity.toExercise(): Exercise? {
    val profile = profileById(profile) ?: return null
    return Exercise(
        ref = ref,
        names = mapOf(Exercise.ANY_LANGUAGE to name),
        profile = profile,
        loadConvention = LoadConvention.byId(loadConvention) ?: LoadConvention.TOTAL,
        primaryMuscles = muscles(primaryMuscles),
        secondaryMuscles = muscles(secondaryMuscles),
        equipment = equipment,
        variantOf = variantOf,
        instructions = instructions?.let { mapOf(Exercise.ANY_LANGUAGE to ownInstruction(it)) }.orEmpty(),
        custom = true,
        archived = archived,
        createdUtcMs = createdUtcMs,
    )
}

fun Exercise.toEntity() = StrengthExerciseEntity(
    ref = ref,
    name = name(Exercise.ANY_LANGUAGE),
    profile = profileId(profile),
    loadConvention = loadConvention.id,
    primaryMuscles = primaryMuscles.joinToString(",") { it.id },
    secondaryMuscles = secondaryMuscles.joinToString(",") { it.id },
    equipment = equipment,
    variantOf = variantOf,
    instructions = instruction(Exercise.ANY_LANGUAGE)?.text?.takeIf { it.isNotEmpty() },
    createdUtcMs = createdUtcMs,
    archived = archived,
)

fun StrengthSetEntity.toLoggedSet() = LoggedSet(
    id = id,
    values = SetValues(loadMilli, reps, durationS, distanceM),
    rir = rir,
    flags = SetFlags(warmup, dropSet, toFailure),
    confirmedUtcMs = confirmedUtcMs,
    addedLater = addedLater,
)

fun LoggedSet.toEntity(workoutId: String, entryId: String, position: Int) = StrengthSetEntity(
    id = id,
    workoutId = workoutId,
    entryId = entryId,
    position = position,
    loadMilli = values.loadMilli,
    reps = values.reps,
    durationS = values.durationS,
    distanceM = values.distanceM,
    rir = rir,
    warmup = flags.warmup,
    dropSet = flags.drop,
    toFailure = flags.failure,
    confirmedUtcMs = confirmedUtcMs,
    addedLater = addedLater,
)

fun StrengthCorrectionEntity.toCorrection(): StrengthCorrection? =
    StrengthField.byId(field)?.let { StrengthCorrection(id, targetId, it, value, createdUtcMs, revokedUtcMs) }

fun StrengthCorrection.toEntity(workoutId: String) =
    StrengthCorrectionEntity(id, workoutId, targetId, field.id, value, createdUtcMs, revokedUtcMs)

fun StrengthRows.toData(): StrengthData {
    val setsByEntry = sets.groupBy { it.entryId }
    val entriesByWorkout = entries.groupBy { it.workoutId }
    val correctionsByWorkout = corrections.groupBy { it.workoutId }
    val itemsByTemplate = templateItems.groupBy { it.templateId }
    val workouts = workouts.mapNotNull { w ->
        val state = WorkoutState.byId(w.state) ?: return@mapNotNull null
        Workout(
            id = w.id,
            state = state,
            startUtcMs = w.startUtcMs,
            endUtcMs = w.endUtcMs,
            timeZone = w.timeZone,
            localDate = w.localDate,
            templateId = w.templateId,
            note = w.note,
            bodyWeightG = w.bodyWeightG,
            manual = w.manual,
            entries = entriesByWorkout[w.id].orEmpty().sortedBy { it.position }.map { e ->
                WorkoutEntry(
                    e.id, e.exerciseRef, e.supersetGroup, e.note,
                    setsByEntry[e.id].orEmpty().sortedBy { it.position }.map { it.toLoggedSet() }, e.sourceEntryId,
                )
            },
            corrections = correctionsByWorkout[w.id].orEmpty().mapNotNull { it.toCorrection() },
        )
    }
    val templates = templates.map { t ->
        Template(
            id = t.id,
            name = t.name,
            note = t.note,
            createdUtcMs = t.createdUtcMs,
            archived = t.archived,
            items = itemsByTemplate[t.id].orEmpty().sortedBy { it.position }.map {
                TemplateItem(it.exerciseRef, it.supersetGroup, it.sets, SetValues(it.loadMilli, it.reps, it.durationS, it.distanceM), it.note)
            },
        )
    }
    return StrengthData(exercises.mapNotNull { it.toExercise() }, templates, workouts)
}

fun Workout.toEntity() = StrengthWorkoutEntity(id, state.id, startUtcMs, endUtcMs, timeZone, localDate, templateId, note, bodyWeightG, manual)

fun Template.toEntities(): Pair<StrengthTemplateEntity, List<StrengthTemplateItemEntity>> =
    StrengthTemplateEntity(id, name, note, createdUtcMs, archived) to items.mapIndexed { i, it ->
        StrengthTemplateItemEntity(id, i, it.exerciseRef, it.supersetGroup, it.sets, it.values.loadMilli, it.values.reps, it.values.durationS, it.values.distanceM, it.note)
    }

fun StrengthData.toRows(): StrengthRows {
    val templateRows = templates.map { it.toEntities() }
    return StrengthRows(
        exercises = exercises.map { it.toEntity() },
        workouts = workouts.map { it.toEntity() },
        entries = workouts.flatMap { w -> w.entries.mapIndexed { i, e -> StrengthEntryEntity(e.id, w.id, i, e.exerciseRef, e.supersetGroup, e.note, e.sourceEntryId) } },
        sets = workouts.flatMap { w -> w.entries.flatMap { e -> e.sets.mapIndexed { i, s -> s.toEntity(w.id, e.id, i) } } },
        corrections = workouts.flatMap { w -> w.corrections.map { it.toEntity(w.id) } },
        templates = templateRows.map { it.first },
        templateItems = templateRows.flatMap { it.second },
    )
}
