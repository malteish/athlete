package malteish.athlete.plan

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Reference into a catalog, written `namespace:id` in the exchange format. */
data class Ref(val namespace: String, val id: String) {
    override fun toString(): String = "$namespace:$id"

    companion object {
        fun parse(text: String): Ref? =
            if (REF_PATTERN.matches(text)) Ref(text.substringBefore(':'), text.substringAfter(':')) else null
    }
}

/** Decides which inputs a strength exercise takes. */
@Serializable
enum class MeasurementProfile {
    @SerialName("weight_reps") WEIGHT_REPS,
    @SerialName("bodyweight_reps") BODYWEIGHT_REPS,
    @SerialName("reps") REPS,
    @SerialName("time") TIME,
    @SerialName("weight_time") WEIGHT_TIME,
    @SerialName("distance_weight") DISTANCE_WEIGHT,
    @SerialName("distance_time") DISTANCE_TIME,
    @SerialName("machine_level") MACHINE_LEVEL,
}

@Serializable
data class CatalogExercise(val ref: String, val name: String, val profile: MeasurementProfile)

@Serializable
data class CatalogAbility(val ref: String, val name: String)

@Serializable
data class CatalogGoal(val ref: String, val title: String)

/** A strength template ("Vorlage") a quota may point at, by the ID it has in the strength import/export. */
@Serializable
data class CatalogTemplate(val id: String, val name: String)

/**
 * The part of the app's catalog a plan author needs: everything a plan may reference.
 * It is exported with every plan and is the authority when a plan is imported.
 */
@Serializable
data class Catalog(
    val exercises: List<CatalogExercise> = emptyList(),
    val abilities: List<CatalogAbility> = emptyList(),
    val goals: List<CatalogGoal> = emptyList(),
    val strengthTemplates: List<CatalogTemplate> = emptyList(),
) {
    fun exercise(ref: String): CatalogExercise? = exercises.firstOrNull { it.ref == ref }

    fun template(id: String): CatalogTemplate? = strengthTemplates.firstOrNull { it.id == id }

    fun refs(target: RefTarget): List<String> = when (target) {
        RefTarget.EXERCISE -> exercises.map { it.ref }
        RefTarget.ABILITY -> abilities.map { it.ref }
        RefTarget.GOAL -> goals.map { it.ref }
        RefTarget.PHASE -> emptyList()
        RefTarget.TEMPLATE -> strengthTemplates.map { it.id }
    }
}

@Serializable
data class Plan(
    val name: String,
    val timeZone: String,
    val goals: List<String> = emptyList(),
    val notes: String? = null,
    val phases: List<Phase> = emptyList(),
    val weeks: List<Week> = emptyList(),
    val sessions: List<Session> = emptyList(),
    val quotas: List<Quota> = emptyList(),
)

@Serializable
data class Criterion(val key: String, val text: String, val done: Boolean = false, val rule: BenchmarkRule? = null)

/** Evaluated against recorded results. The derived check mark never becomes a plan revision. */
@Serializable
data class BenchmarkRule(val benchmarkId: String, val version: Int, val atLeast: Boolean, val target: Double) {
    fun metBy(value: Double): Boolean = if (atLeast) value >= target else value <= target
}

@Serializable
data class Phase(
    val key: String,
    val name: String,
    val objective: String? = null,
    val minWeeks: Int? = null,
    val maxWeeks: Int? = null,
    val entryCriteria: List<Criterion> = emptyList(),
    val exitCriteria: List<Criterion> = emptyList(),
)

@Serializable
enum class WeekType {
    @SerialName("load") LOAD,
    @SerialName("recovery") RECOVERY,
    @SerialName("taper") TAPER,
    @SerialName("race") RACE,
}

@Serializable
data class Week(
    val key: String,
    /** Local date in the plan's time zone, `YYYY-MM-DD`. */
    val startDate: String,
    val type: WeekType,
    val phase: String? = null,
    val targets: Map<String, Double> = emptyMap(),
    val notes: String? = null,
)

@Serializable
enum class SessionKind {
    @SerialName("endurance") ENDURANCE,
    @SerialName("strength") STRENGTH,
    @SerialName("event") EVENT,
    @SerialName("other") OTHER,
}

@Serializable
enum class Priority {
    @SerialName("key") KEY,
    @SerialName("normal") NORMAL,
    @SerialName("optional") OPTIONAL,
}

@Serializable
data class DateWindow(val earliest: String, val latest: String)

/** A planned session ("Termin"). It has either endurance steps or strength set specifications. */
@Serializable
data class Session(
    val key: String,
    val title: String,
    val kind: SessionKind,
    val sport: String? = null,
    /** Local date in the plan's time zone, `YYYY-MM-DD`. */
    val localDate: String,
    /** A fixed date never moves, e.g. a race. */
    val fixedDate: Boolean = false,
    /** Dates between which the session may be moved. */
    val window: DateWindow? = null,
    val priority: Priority? = null,
    val abilities: List<String> = emptyList(),
    val goals: List<String> = emptyList(),
    val notes: String? = null,
    val steps: List<Step> = emptyList(),
    val sets: List<SetSpec> = emptyList(),
)

@Serializable
enum class StepType {
    @SerialName("interval") INTERVAL,
    @SerialName("repeat") REPEAT,
}

/** One timed step, or a repeat group containing further steps. */
@Serializable
data class Step(
    val key: String,
    val type: StepType,
    val movement: String? = null,
    val durationSeconds: Int? = null,
    val count: Int? = null,
    val note: String? = null,
    val steps: List<Step> = emptyList(),
)

@Serializable
data class Load(val value: Double, val unit: String)

@Serializable
data class SetSpec(
    val key: String,
    val exercise: String,
    val sets: Int,
    val reps: Int? = null,
    val durationSeconds: Int? = null,
    val distanceMeters: Int? = null,
    val load: Load? = null,
    val note: String? = null,
)

@Serializable
enum class QuotaKind {
    @SerialName("strength") STRENGTH,
    @SerialName("endurance") ENDURANCE,
    @SerialName("other") OTHER,
}

/**
 * A weekly quota ("Wochenvorgabe", decided 2026-12-13): do this [timesPerWeek] times per week, on no particular day.
 * A strength quota names the template ("Vorlage") whose content is done; an endurance quota may name a sport. The
 * quota applies in every week that overlaps [validFrom]..[validUntil]; both are optional (see Quotas.kt).
 */
@Serializable
data class Quota(
    val key: String,
    val title: String,
    val kind: QuotaKind,
    val timesPerWeek: Int,
    /** ID of a strength template, as in the strength import/export and the catalog's `strengthTemplates`. */
    val strengthTemplateId: String? = null,
    val sport: String? = null,
    val notes: String? = null,
    /** Local dates in the plan's time zone, `YYYY-MM-DD`. */
    val validFrom: String? = null,
    val validUntil: String? = null,
)

/** A catalog reference together with the wording it had when it was pinned. */
@Serializable
data class NamedRef(val ref: String, val text: String)

/**
 * The immutable target a workout was started against ("Soll-Fassung"). It carries the full
 * content, not references, so later plan changes, renames and archivals cannot alter it.
 */
@Serializable
data class TargetVersion(
    val planId: String,
    val sessionKey: String,
    val sessionInternalId: String,
    val planRevision: String,
    val localDate: String,
    val timeZone: String,
    val session: Session,
    val goals: List<NamedRef>,
    val abilities: List<NamedRef>,
    val exercises: List<NamedRef>,
    val pinnedAtUtcMs: Long,
)

@Serializable
data class Completion(
    val planId: String,
    val sessionInternalId: String,
    val target: TargetVersion,
    val completedAtUtcMs: Long,
    /** The workout that completed the session, where known (the app's link row); not part of the stored form. */
    @kotlinx.serialization.Transient val activity: ActivityRef? = null,
)
