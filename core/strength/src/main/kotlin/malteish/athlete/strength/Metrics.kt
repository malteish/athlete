package malteish.athlete.strength

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** One counted set of one exercise with the workout it belongs to. */
data class DatedSet(val workoutId: String, val localDate: String, val startUtcMs: Long, val entryNote: String?, val set: EffectiveSet)

/** All sets of [exerciseRef] (after corrections) over [workouts], oldest workout first. Withdrawn sets are left out. */
fun setsOf(exerciseRef: String, workouts: List<Workout>): List<DatedSet> =
    workouts.sortedWith(compareBy({ it.startUtcMs }, { it.id })).flatMap { w ->
        w.effectiveEntries().filter { it.exerciseRef == exerciseRef }.flatMap { e ->
            e.sets.filter { it.counts }.map { DatedSet(w.id, w.localDate, w.startUtcMs, e.entry.note, it) }
        }
    }

/**
 * Whether any set (withdrawn ones included) is stored for [exerciseRef]. Include the original exercise and any
 * unrevoked exercise correction, since undoing a newer correction can bring those sets back under that exercise.
 */
fun hasStoredSets(exerciseRef: String, workouts: List<Workout>): Boolean =
    workouts.any { workout ->
        val corrections = StrengthCorrections(workout.corrections)
        workout.entries.any { entry ->
            entry.sets.isNotEmpty() && (entry.exerciseRef == exerciseRef || corrections.forTarget(entry.id).any {
                it.field == StrengthField.EXERCISE && it.revokedUtcMs == null && it.value == exerciseRef
            })
        }
    }

/** The values of the last comparable training of one exercise (spec 3.2, 6: shown next to each set row). */
data class LastTime(
    val workoutId: String,
    val localDate: String,
    val sets: List<EffectiveSet>,
    val note: String?,
    val selected: Boolean = false,
)

/**
 * The most recent workout other than [currentWorkoutId] that has counted sets of [exerciseRef] ("letztes
 * vergleichbares Training": same exercise reference, so the same variant and equipment). Its note is returned even
 * when it is the only thing left there. With [beforeUtcMs] only workouts that started earlier count, so a past workout
 * entered later is not pre-filled from one that came after it.
 */
fun lastTime(exerciseRef: String, workouts: List<Workout>, currentWorkoutId: String?, beforeUtcMs: Long? = null): LastTime? =
    workouts.filter { it.id != currentWorkoutId && (beforeUtcMs == null || it.startUtcMs < beforeUtcMs) }.sortedWith(compareByDescending<Workout> { it.startUtcMs }.thenByDescending { it.id })
        .firstNotNullOfOrNull { w ->
            val entries = w.effectiveEntries().filter { it.exerciseRef == exerciseRef }
            val sets = entries.flatMap { e -> e.sets.filter { it.counts } }
            val note = entries.mapNotNull { it.entry.note?.takeIf(String::isNotBlank) }.joinToString("\n").ifEmpty { null }
            if (sets.isEmpty() && note == null) null else LastTime(w.id, w.localDate, sets, note)
        }

/**
 * Values to put into the input row for set number [index] (0-based) of an exercise: the same set of last time, else
 * the last set of last time, else the template's values, else the previous set of this workout (spec 3.2: "vorbelegt").
 */
fun prefill(index: Int, last: LastTime?, template: TemplateItem?, thisWorkout: List<EffectiveSet>): SetValues? {
    val counted = thisWorkout.filter { it.counts }
    last?.sets?.let { sets -> (sets.getOrNull(index) ?: sets.lastOrNull())?.let { return it.values } }
    if (template != null && template.values.presentFields().isNotEmpty()) return template.values
    return counted.lastOrNull()?.values
}

/** A personal best with the set that set it. */
data class Best(val value: Long, val set: DatedSet)

/**
 * Personal bests of one exercise (spec 3.2, Kennzahlen), measured values only, nothing extrapolated. Warm-up sets
 * do not count.
 */
data class PersonalBests(
    /** Highest load per repetition count (1, 2, 3 …). Only reps ≥ 1 with a load. */
    val loadByReps: Map<Int, Best>,
    /** Most repetitions per load (in thousandths). */
    val repsByLoad: Map<Long, Best>,
    val maxLoad: Best?,
    val maxReps: Best?,
    val maxDuration: Best?,
    val maxDistance: Best?,
)

fun personalBests(sets: List<DatedSet>): PersonalBests {
    val counted = sets.filter { it.set.counts && !it.set.flags.warmup }
    fun better(a: Best?, value: Long?, set: DatedSet): Best? = when {
        value == null -> a
        a == null || value > a.value -> Best(value, set)
        else -> a
    }
    val loadByReps = sortedMapOf<Int, Best>()
    val repsByLoad = sortedMapOf<Long, Best>()
    var maxLoad: Best? = null
    var maxReps: Best? = null
    var maxDuration: Best? = null
    var maxDistance: Best? = null
    for (s in counted) {
        val v = s.set.values
        maxLoad = better(maxLoad, v.loadMilli, s)
        maxReps = better(maxReps, v.reps?.toLong(), s)
        maxDuration = better(maxDuration, v.durationS?.toLong(), s)
        maxDistance = better(maxDistance, v.distanceM?.toLong(), s)
        if (v.loadMilli != null && v.reps != null && v.reps >= 1) {
            better(loadByReps[v.reps], v.loadMilli, s)?.let { loadByReps[v.reps] = it }
            better(repsByLoad[v.loadMilli], v.reps.toLong(), s)?.let { repsByLoad[v.loadMilli] = it }
        }
    }
    return PersonalBests(loadByReps, repsByLoad, maxLoad, maxReps, maxDuration, maxDistance)
}

/** Per workout of one exercise: the figures the progress chart shows (spec 3.8, Kraftverlauf je Übung). */
data class ExerciseDay(
    val workoutId: String,
    val localDate: String,
    val startUtcMs: Long,
    val workingSets: Int,
    val topLoadMilli: Long?,
    val totalReps: Int?,
    val maxDurationS: Int?,
    val maxDistanceM: Int?,
)

fun progress(sets: List<DatedSet>): List<ExerciseDay> = sets.groupBy { it.workoutId }.values.map { day ->
    val counted = day.filter { !it.set.flags.warmup }
    val first = day.first()
    ExerciseDay(
        workoutId = first.workoutId,
        localDate = first.localDate,
        startUtcMs = first.startUtcMs,
        workingSets = day.count { it.set.isWorkingSet },
        topLoadMilli = counted.mapNotNull { it.set.values.loadMilli }.maxOrNull(),
        totalReps = counted.mapNotNull { it.set.values.reps }.takeIf { it.isNotEmpty() }?.sum(),
        maxDurationS = counted.mapNotNull { it.set.values.durationS }.maxOrNull(),
        maxDistanceM = counted.mapNotNull { it.set.values.distanceM }.maxOrNull(),
    )
}.sortedBy { it.startUtcMs }

/** Working sets of one muscle group in one week: direct (primary) and indirect (secondary) side by side. */
data class MuscleWeek(val muscle: Muscle, val direct: Int, val indirect: Int)

/**
 * Working sets per muscle group and week (spec 3.2): every counted set except warm-ups; a set with drop parts counts
 * once. Weeks start on Monday of the workout's local date. A plain count without target band; it says nothing about
 * how hard the sets were.
 */
fun weeklyWorkingSets(workouts: List<Workout>, catalogue: Catalogue): Map<LocalDate, List<MuscleWeek>> {
    val counts = sortedMapOf<LocalDate, MutableMap<Muscle, IntArray>>(compareByDescending { it })
    for (w in workouts) {
        val week = runCatching { LocalDate.parse(w.localDate) }.getOrNull()?.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) ?: continue
        for (e in w.effectiveEntries()) {
            val exercise = catalogue[e.exerciseRef] ?: continue
            val n = e.sets.count { it.isWorkingSet }
            if (n == 0) continue
            val m = counts.getOrPut(week) { mutableMapOf() }
            exercise.primaryMuscles.forEach { m.getOrPut(it) { IntArray(2) }[0] += n }
            exercise.secondaryMuscles.forEach { m.getOrPut(it) { IntArray(2) }[1] += n }
        }
    }
    return counts.mapValues { (_, m) -> Muscle.entries.mapNotNull { mu -> m[mu]?.let { MuscleWeek(mu, it[0], it[1]) } } }
}

/**
 * The rest timer (spec 3.2): time since the last counted set of the workout was confirmed, across exercises, so
 * switching within a superset keeps it (spec 6). It is not called a rest between sets, because the start of a set
 * is not recorded. Null before the first set.
 */
fun sinceLastSetMs(workout: Workout, nowUtcMs: Long): Long? =
    workout.effectiveEntries().flatMap { it.sets }.filter { it.counts && !it.set.addedLater }.maxOfOrNull { it.set.confirmedUtcMs }
        ?.let { (nowUtcMs - it).coerceAtLeast(0) }
