package malteish.athlete.strength

enum class WorkoutState(val id: String) {
    /** Being trained now; at most one at a time. */
    ACTIVE("active"),
    FINISHED("finished"),
    ;

    companion object {
        fun byId(id: String): WorkoutState? = entries.firstOrNull { it.id == id }
    }
}

/**
 * One confirmed set exactly as it was entered. It is never changed afterwards (spec 1.2): corrections, including
 * taking a confirmation back, are [StrengthCorrection] rows over it.
 */
data class LoggedSet(
    /** UUIDv7. */
    val id: String,
    val values: SetValues,
    val rir: Double? = null,
    val flags: SetFlags = SetFlags(),
    /** When the set was confirmed (or, for [addedLater], entered). */
    val confirmedUtcMs: Long,
    /** Entered afterwards, e.g. a forgotten set (spec 3.3); its time is when it was entered, not when it was done. */
    val addedLater: Boolean = false,
)

/** One exercise within a workout, with its sets in order. */
data class WorkoutEntry(
    val id: String,
    val exerciseRef: String,
    /** Entries of one workout with the same number form a superset (spec 3.2: a grouping, not a set type). */
    val supersetGroup: Int? = null,
    /** Free text note on the exercise in this workout (spec 3.2). */
    val note: String? = null,
    val sets: List<LoggedSet> = emptyList(),
    /** Exercise entry chosen for comparison when repeating a workout. May outlive the source. */
    val sourceEntryId: String? = null,
)

/** A strength workout (spec 7, Protokoll). Times as in spec 3.3: UTC, IANA zone and local training date apart. */
data class Workout(
    val id: String,
    val state: WorkoutState,
    val startUtcMs: Long,
    val endUtcMs: Long?,
    val timeZone: String,
    /** yyyy-MM-dd in [timeZone] at the start. */
    val localDate: String,
    /** Template the workout was started from, if any. */
    val templateId: String? = null,
    val note: String? = null,
    /** Body weight in grams at the time, entered for this workout (spec 3.2); source is "entered". */
    val bodyWeightG: Long? = null,
    /** Entered afterwards without being trained live (spec 3.3). */
    val manual: Boolean = false,
    val entries: List<WorkoutEntry> = emptyList(),
    /** The correction layer of this workout, see [StrengthCorrections]. */
    val corrections: List<StrengthCorrection> = emptyList(),
)

/** Fields that can be corrected afterwards. Stored by [id]; do not rename. */
enum class StrengthField(val id: String, val onEntry: Boolean = false, val onWorkout: Boolean = false) {
    /** Decimal in the profile's load unit, e.g. "62.5"; null removes the load. */
    LOAD("load"),
    REPS("reps"),
    DURATION("durationSeconds"),
    DISTANCE("distanceMeters"),

    /** Half steps, e.g. "2.5"; null removes it. */
    RIR("rir"),

    /** [SetFlags.encode] form. */
    FLAGS("flags"),

    /** "true": the set does not count (a mis-confirmation or a set that did not happen); "false" or revoking restores it. */
    WITHDRAWN("withdrawn"),

    /** Another exercise reference for an entry, when the wrong exercise was picked. */
    EXERCISE("exercise", onEntry = true),

    /**
     * Rating of perceived exertion of the whole workout, 0–10 whole (spec 3.1, 3.9), on the workout itself
     * ([StrengthCorrection.targetId] is the workout id); null removes it. The row's [StrengthCorrection.createdUtcMs]
     * is the time of rating (spec 3.9: "Der Zeitpunkt der Erhebung wird gespeichert").
     */
    RPE("rpe", onWorkout = true),
    ;

    companion object {
        fun byId(id: String): StrengthField? = entries.firstOrNull { it.id == id }
    }
}

/**
 * A correction of one set or entry ([targetId]) of a workout. Rows are only added; undo revokes a row, so the
 * history stays (spec 1.2, 3.3). [value] is the stored form described at [StrengthField]. Lists of corrections are
 * kept in the order they were stored (oldest first); that order, not [createdUtcMs], decides which one is newest,
 * so a clock that is set back cannot make an older correction win.
 */
data class StrengthCorrection(
    val id: String,
    val targetId: String,
    val field: StrengthField,
    val value: String?,
    val createdUtcMs: Long,
    val revokedUtcMs: Long? = null,
)

/** A set as it counts now: recorded values with the corrections in force applied. */
data class EffectiveSet(
    val set: LoggedSet,
    val position: Int,
    val values: SetValues,
    val rir: Double?,
    val flags: SetFlags,
    val withdrawn: Boolean,
    /** Fields whose value comes from a correction. */
    val corrected: Set<StrengthField>,
) {
    /** A working set (spec 3.2): not a warm-up and not withdrawn. A drop part is counted with its parent set. */
    val isWorkingSet: Boolean get() = !withdrawn && !flags.warmup && !flags.drop
    val counts: Boolean get() = !withdrawn
}

data class EffectiveEntry(val entry: WorkoutEntry, val exerciseRef: String, val exerciseCorrected: Boolean, val sets: List<EffectiveSet>)

/** Reads the correction layer of one workout. */
class StrengthCorrections(rows: List<StrengthCorrection>) {
    /**
     * Oldest first, in storage order ([rows] as given: SQLite rowid, or the order in an exchange file), not by the
     * wall clock: a restore written after a withdrawal must win even if the clock went back in between.
     */
    val history: List<StrengthCorrection> = rows
    private val byTarget = history.groupBy { it.targetId }

    fun active(targetId: String, field: StrengthField): StrengthCorrection? =
        byTarget[targetId]?.lastOrNull { it.field == field && it.revokedUtcMs == null }

    fun forTarget(targetId: String): List<StrengthCorrection> = byTarget[targetId].orEmpty()

    fun effective(set: LoggedSet, position: Int): EffectiveSet {
        val corrected = mutableSetOf<StrengthField>()
        fun <T> pick(field: StrengthField, recorded: T, parse: (String?) -> T): T {
            val c = active(set.id, field) ?: return recorded
            corrected += field
            return parse(c.value)
        }
        val v = set.values
        val values = SetValues(
            loadMilli = pick(StrengthField.LOAD, v.loadMilli) { it?.let(::parseMilli) },
            reps = pick(StrengthField.REPS, v.reps) { it?.toIntOrNull() },
            durationS = pick(StrengthField.DURATION, v.durationS) { it?.toIntOrNull() },
            distanceM = pick(StrengthField.DISTANCE, v.distanceM) { it?.toIntOrNull() },
        )
        return EffectiveSet(
            set = set,
            position = position,
            values = values,
            rir = pick(StrengthField.RIR, set.rir) { it?.toDoubleOrNull() },
            flags = pick(StrengthField.FLAGS, set.flags) { SetFlags.decode(it) ?: set.flags },
            withdrawn = pick(StrengthField.WITHDRAWN, false) { it == "true" },
            corrected = corrected,
        )
    }

    fun effective(entry: WorkoutEntry): EffectiveEntry {
        val exercise = active(entry.id, StrengthField.EXERCISE)?.value
        return EffectiveEntry(entry, exercise ?: entry.exerciseRef, exercise != null, entry.sets.mapIndexed { i, s -> effective(s, i) })
    }
}

/** The rating of the workout in force, if any: the newest unrevoked [StrengthField.RPE] row on the workout. */
fun Workout.rating(): StrengthCorrection? = StrengthCorrections(corrections).active(id, StrengthField.RPE)?.takeIf { it.value != null }

/** The rating in force as a number 0–10; null without one. */
fun Workout.rpe(): Int? = rating()?.value?.toIntOrNull()?.takeIf { it in 0..10 }

/**
 * Duration for the subjective load (spec 3.9): from start to end, so rests between sets count. A strength workout
 * has no explicit pause, so nothing is taken out. Null while the workout is still active or has no end.
 */
fun Workout.loadDurationMs(): Long? = if (state == WorkoutState.FINISHED) endUtcMs?.let { (it - startUtcMs).coerceAtLeast(0) } else null

fun Workout.effectiveEntries(): List<EffectiveEntry> {
    val layer = StrengthCorrections(corrections)
    return entries.map(layer::effective)
}

/** The stored correction value of [field] for an effective set, as [StrengthField] describes it. */
fun storedValue(field: StrengthField, values: SetValues, rir: Double?, flags: SetFlags, withdrawn: Boolean): String? = when (field) {
    StrengthField.LOAD -> values.loadMilli?.let(::formatMilli)
    StrengthField.REPS -> values.reps?.toString()
    StrengthField.DURATION -> values.durationS?.toString()
    StrengthField.DISTANCE -> values.distanceM?.toString()
    StrengthField.RIR -> rir?.let(::formatRir)
    StrengthField.FLAGS -> flags.encode()
    StrengthField.WITHDRAWN -> withdrawn.toString()
    StrengthField.EXERCISE, StrengthField.RPE -> null
}

/**
 * Corrections needed to change an effective set to [values], [rir] and [flags]: one row per field that differs.
 * Nothing is overwritten.
 */
fun correctionsFor(
    current: EffectiveSet,
    values: SetValues,
    rir: Double?,
    flags: SetFlags,
    newId: () -> String,
    nowUtcMs: Long,
): List<StrengthCorrection> = buildList {
    for (field in listOf(StrengthField.LOAD, StrengthField.REPS, StrengthField.DURATION, StrengthField.DISTANCE, StrengthField.RIR, StrengthField.FLAGS)) {
        val before = storedValue(field, current.values, current.rir, current.flags, current.withdrawn)
        val after = storedValue(field, values, rir, flags, current.withdrawn)
        if (before != after) add(StrengthCorrection(newId(), current.set.id, field, after, nowUtcMs))
    }
}

/** A planned exercise of a template, with the values each set starts from. */
data class TemplateItem(
    val exerciseRef: String,
    val supersetGroup: Int? = null,
    /** Number of sets. */
    val sets: Int,
    val values: SetValues = SetValues(),
    val note: String? = null,
)

/** A reusable workout outline (spec 3.2, Vorlagen). Edited in place; workouts started from it are not affected. */
data class Template(
    /** A key as in the plan exchange: lower-case letters, digits, '.', '_' or '-'. Templates made in the app get a UUIDv7. */
    val id: String,
    val name: String,
    val note: String? = null,
    val createdUtcMs: Long,
    val archived: Boolean = false,
    val items: List<TemplateItem> = emptyList(),
)

/** Everything the strength part keeps: the user's own exercises, templates and workouts (spec 3.2, Import/Export). */
data class StrengthData(
    val exercises: List<Exercise> = emptyList(),
    val templates: List<Template> = emptyList(),
    val workouts: List<Workout> = emptyList(),
) {
    /**
     * Same content regardless of list order. Corrections keep their order per target (which decides the value in
     * force) and are grouped by target, the way the exchange format lists them.
     */
    fun canonical(): StrengthData = StrengthData(
        exercises = exercises.sortedBy { it.ref },
        templates = templates.sortedBy { it.id },
        workouts = workouts.map { it.canonical() }.sortedWith(compareBy({ it.startUtcMs }, { it.id })),
    )
}

fun Workout.canonical(): Workout = copy(corrections = corrections.sortedBy { it.targetId })

/** A workout started from [template]: its entries, without sets; values come from "last time" or the template. */
fun entriesFrom(template: Template, newId: () -> String): List<WorkoutEntry> =
    template.items.map { WorkoutEntry(id = newId(), exerciseRef = it.exerciseRef, supersetGroup = it.supersetGroup, note = null) }

/** A template that repeats [workout]: its exercises in order with the number of counted sets and the last values. */
fun templateFrom(workout: Workout, id: String, name: String, nowUtcMs: Long): Template {
    val items = workout.effectiveEntries().map { e ->
        val counted = e.sets.filter { it.counts && !it.flags.warmup && !it.flags.drop }
        TemplateItem(e.exerciseRef, e.entry.supersetGroup, counted.size.coerceAtLeast(1), counted.lastOrNull()?.values ?: SetValues())
    }
    return Template(id = id, name = name, createdUtcMs = nowUtcMs, items = items)
}

/** Superset groups renumbered 1, 2, … in order of first appearance; singletons lose their group. */
fun normaliseSupersets(groups: List<Int?>): List<Int?> {
    val counts = groups.filterNotNull().groupingBy { it }.eachCount()
    val mapping = LinkedHashMap<Int, Int>()
    return groups.map { g ->
        if (g == null || (counts[g] ?: 0) < 2) null else mapping.getOrPut(g) { mapping.size + 1 }
    }
}
