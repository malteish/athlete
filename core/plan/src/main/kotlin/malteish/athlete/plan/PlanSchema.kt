package malteish.athlete.plan

/** Version of the plan exchange format this build reads and writes. */
const val PLAN_SCHEMA_VERSION: Int = 1

/** Repeat groups may be nested at most this deep (a repeat inside a repeat). */
const val MAX_REPEAT_DEPTH: Int = 2

/** Keys and plan IDs: lower-case letters, digits, dot, underscore, hyphen. */
val KEY_PATTERN = Regex("[a-z0-9][a-z0-9._-]{0,63}")

/** Catalog references are written as `namespace:id`. */
val REF_PATTERN = Regex("[a-z0-9][a-z0-9._-]{0,31}:[a-z0-9][a-z0-9._-]{0,63}")

val PARENT_PATTERN = Regex("(session|step):[a-z0-9][a-z0-9._-]{0,63}")

/** Addressable object types of a plan. */
enum class EntityKind(val id: String, val collection: String?) {
    PLAN("plan", null),
    PHASE("phase", "phases"),
    WEEK("week", "weeks"),
    SESSION("session", "sessions"),
    STEP("step", "steps"),
    SET("set", "sets"),

    /** A weekly quota ("Wochenvorgabe"): N times per week, without a date. Top level, like phases. */
    QUOTA("quota", "quotas"),
    ;

    companion object {
        fun byId(id: String): EntityKind? = entries.firstOrNull { it.id == id }
    }
}

/** What a reference points at. PHASE points into the plan; TEMPLATE at a strength template's ID (a key, not namespace:id). */
enum class RefTarget { EXERCISE, ABILITY, GOAL, PHASE, TEMPLATE }

enum class FieldType { STRING, TEXT, INT, BOOL, DATE, ZONE, ENUM, REF, REF_LIST, LOAD, TARGETS, CRITERIA, WINDOW, PARENT }

data class FieldSpec(
    val type: FieldType,
    val required: Boolean = false,
    val values: List<String> = emptyList(),
    val min: Int = 0,
    val max: Int = Int.MAX_VALUE,
    val target: RefTarget? = null,
)

/** Units a load may carry. Which of them an exercise accepts depends on its measurement profile. */
val MASS_UNITS = listOf("kg", "lb")
const val LEVEL_UNIT = "level"
val LOAD_UNITS = MASS_UNITS + LEVEL_UNIT

val WEEK_TYPES = listOf("load", "recovery", "taper", "race")
val SESSION_KINDS = listOf("endurance", "strength", "event", "other")
val SPORTS = listOf("run", "walk", "hike", "bike", "cardio", "other")
val PRIORITIES = listOf("key", "normal", "optional")
val STEP_TYPES = listOf("interval", "repeat")
val MOVEMENTS = listOf("walk", "run", "hike", "bike", "row", "rest", "other")
val QUOTA_KINDS = listOf("strength", "endurance", "other")

/** Most times per week a quota may ask for: a sanity bound against typing errors, not a training rule. */
const val MAX_TIMES_PER_WEEK = 99

/** Fields that are implied by nesting in a snapshot and explicit in patch operations. */
const val FIELD_PARENT = "parent"
const val FIELD_ORDER = "order"

private fun str(required: Boolean = false) = FieldSpec(FieldType.STRING, required)
private fun text() = FieldSpec(FieldType.TEXT)
private fun int(min: Int, max: Int, required: Boolean = false) = FieldSpec(FieldType.INT, required, min = min, max = max)
private fun enum(values: List<String>, required: Boolean = false) = FieldSpec(FieldType.ENUM, required, values)
private fun refs(target: RefTarget) = FieldSpec(FieldType.REF_LIST, target = target)

/** Every field of every object type. Unknown fields are rejected so that typos surface as errors. */
val FIELDS: Map<EntityKind, Map<String, FieldSpec>> = mapOf(
    EntityKind.PLAN to linkedMapOf(
        "name" to str(required = true),
        "timeZone" to FieldSpec(FieldType.ZONE, required = true),
        "goals" to refs(RefTarget.GOAL),
        "notes" to text(),
    ),
    EntityKind.PHASE to linkedMapOf(
        "name" to str(required = true),
        "objective" to text(),
        "minWeeks" to int(1, 520),
        "maxWeeks" to int(1, 520),
        "entryCriteria" to FieldSpec(FieldType.CRITERIA),
        "exitCriteria" to FieldSpec(FieldType.CRITERIA),
        FIELD_ORDER to int(0, 10_000, required = true),
    ),
    EntityKind.WEEK to linkedMapOf(
        "startDate" to FieldSpec(FieldType.DATE, required = true),
        "type" to enum(WEEK_TYPES, required = true),
        "phase" to FieldSpec(FieldType.REF, target = RefTarget.PHASE),
        "targets" to FieldSpec(FieldType.TARGETS),
        "notes" to text(),
    ),
    EntityKind.SESSION to linkedMapOf(
        "title" to str(required = true),
        "kind" to enum(SESSION_KINDS, required = true),
        "sport" to enum(SPORTS),
        "localDate" to FieldSpec(FieldType.DATE, required = true),
        "fixedDate" to FieldSpec(FieldType.BOOL),
        "window" to FieldSpec(FieldType.WINDOW),
        "priority" to enum(PRIORITIES),
        "abilities" to refs(RefTarget.ABILITY),
        "goals" to refs(RefTarget.GOAL),
        "notes" to text(),
    ),
    EntityKind.STEP to linkedMapOf(
        "type" to enum(STEP_TYPES, required = true),
        "movement" to enum(MOVEMENTS),
        "durationSeconds" to int(1, 86_400),
        "count" to int(1, 100),
        "note" to text(),
        FIELD_PARENT to FieldSpec(FieldType.PARENT, required = true),
        FIELD_ORDER to int(0, 10_000, required = true),
    ),
    EntityKind.SET to linkedMapOf(
        "exercise" to FieldSpec(FieldType.REF, required = true, target = RefTarget.EXERCISE),
        "sets" to int(1, 50, required = true),
        "reps" to int(1, 1_000),
        "durationSeconds" to int(1, 86_400),
        "distanceMeters" to int(1, 1_000_000),
        "load" to FieldSpec(FieldType.LOAD),
        "note" to text(),
        FIELD_PARENT to FieldSpec(FieldType.PARENT, required = true),
        FIELD_ORDER to int(0, 10_000, required = true),
    ),
    EntityKind.QUOTA to linkedMapOf(
        "title" to str(required = true),
        "kind" to enum(QUOTA_KINDS, required = true),
        "timesPerWeek" to int(1, MAX_TIMES_PER_WEEK, required = true),
        "strengthTemplateId" to FieldSpec(FieldType.REF, target = RefTarget.TEMPLATE),
        "sport" to enum(SPORTS),
        "notes" to text(),
        "validFrom" to FieldSpec(FieldType.DATE),
        "validUntil" to FieldSpec(FieldType.DATE),
        // Optional: a patch `add` without it puts the quota last.
        FIELD_ORDER to int(0, 10_000),
    ),
)

/** Child collections an object of a given type may contain in a snapshot. */
val CHILD_KINDS: Map<EntityKind, List<EntityKind>> = mapOf(
    EntityKind.PLAN to listOf(EntityKind.PHASE, EntityKind.WEEK, EntityKind.SESSION, EntityKind.QUOTA),
    EntityKind.SESSION to listOf(EntityKind.STEP, EntityKind.SET),
    EntityKind.STEP to listOf(EntityKind.STEP),
)

/** What a set specification must and may contain for each measurement profile. */
data class ProfileRule(
    val required: List<String>,
    val forbidden: List<String>,
    val loadUnits: List<String>,
)

val PROFILE_RULES: Map<MeasurementProfile, ProfileRule> = mapOf(
    MeasurementProfile.WEIGHT_REPS to ProfileRule(listOf("reps"), listOf("durationSeconds", "distanceMeters"), MASS_UNITS),
    MeasurementProfile.BODYWEIGHT_REPS to ProfileRule(listOf("reps"), listOf("durationSeconds", "distanceMeters"), MASS_UNITS),
    MeasurementProfile.REPS to ProfileRule(listOf("reps"), listOf("durationSeconds", "distanceMeters", "load"), emptyList()),
    MeasurementProfile.TIME to ProfileRule(listOf("durationSeconds"), listOf("reps", "distanceMeters", "load"), emptyList()),
    MeasurementProfile.WEIGHT_TIME to ProfileRule(listOf("durationSeconds"), listOf("reps", "distanceMeters"), MASS_UNITS),
    MeasurementProfile.DISTANCE_WEIGHT to ProfileRule(listOf("distanceMeters"), listOf("reps", "durationSeconds"), MASS_UNITS),
    MeasurementProfile.DISTANCE_TIME to ProfileRule(listOf("distanceMeters"), listOf("reps", "load"), emptyList()),
    MeasurementProfile.MACHINE_LEVEL to ProfileRule(listOf("reps"), listOf("durationSeconds", "distanceMeters"), listOf(LEVEL_UNIT)),
)
