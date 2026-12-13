package malteish.athlete.plan

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Weekly quotas ("Wochenvorgaben", spec 3.4 and 3.5, decided 2026-12-13): "per week 2x strength A, 2x endurance", with
 * no date or time. A quota is a rule at plan level; it is never expanded into dated sessions.
 *
 * Week. A quota counts in the 7 days starting at the weekStart the caller passes to [PlanTracker.weeklyBalance], the
 * same week the dated sessions are scored in: Monday-based, or the start date of a plan week ([weekStartOf]). A workout
 * counts on its own local date, the date the app stored with it when it was recorded or entered.
 *
 * What a past week asked for. The plan revision in force at the end of the week (midnight after its last day, in the
 * plan's time zone) decides which quotas applied and how often. Revisions are never changed, so changing "2x" to "3x"
 * today leaves every finished week as it was, with or without workouts in it. A week that is not over yet uses the
 * current plan. A week that ended before the plan existed uses the plan's first revision, but only quotas with an
 * explicit validFrom apply there: without one, a quota applies from the week it was added.
 *
 * Counting. A workout counts for a quota (a) when it was started from it or (b) when the user assigned it afterwards;
 * both are stored as a link with the quota pinned at that moment ([QuotaTarget]), like a dated session's target. (c) A
 * workout that was never linked to anything counts automatically when it clearly matches a quota that applies on its
 * date: a strength workout started from the quota's template, or an endurance workout of the quota's sport. Automatic
 * counts are derived, not stored; detaching one stores a revoked link, and a workout with any link row, revoked or not,
 * is never counted automatically. A workout counts for at most one quota or dated session: the app keeps one link in
 * force per workout, and an automatic match picks one quota (plans by ID, quotas in plan order, preferring one that is
 * not full yet). More workouts than a quota asks for are fine: "3 of 2".
 *
 * Pauses. A quota has no day, so a pause marker affects it only when every day of the week on which the quota applies
 * is paused: then what is still open counts as paused instead of planned. A partly paused week asks for the full count.
 */

/** Activity kinds as the app writes them. */
const val ACTIVITY_ENDURANCE = "endurance"
const val ACTIVITY_STRENGTH = "strength"

/** How a workout came to count for a quota. Stored by [id] in a [QuotaTarget]; do not rename. */
enum class CountedBy(val id: String) {
    STARTED("started"),
    ASSIGNED("assigned"),
    AUTOMATIC("automatic"),
    ;

    companion object {
        fun byId(id: String?): CountedBy? = entries.firstOrNull { it.id == id }
    }
}

/**
 * The quota a workout was counted for, pinned when the link was made ("Soll-Fassung" of a quota). It carries the
 * quota's content, so later edits, renames or removal do not change what the workout was counted for.
 */
@Serializable
data class QuotaTarget(
    val planId: String,
    val quotaKey: String,
    val quotaInternalId: String,
    val planRevision: String,
    val timeZone: String,
    val quota: Quota,
    /** Name of the quota's strength template when pinned; null if it has none or the template was missing. */
    val templateName: String? = null,
    /** Local date of the workout. */
    val localDate: String,
    /** [CountedBy.id]: `started` or `assigned`. */
    val countedBy: String,
    val pinnedAtUtcMs: Long,
)

private val quotaTargetJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}

fun QuotaTarget.toJson(): String = quotaTargetJson.encodeToString(QuotaTarget.serializer(), this)

fun quotaTargetFromJson(text: String): QuotaTarget = quotaTargetJson.decodeFromString(QuotaTarget.serializer(), text)

/** A link in force between a workout and a quota. */
data class QuotaLink(val activityId: String, val target: QuotaTarget, val createdUtcMs: Long)

/** A workout as quota counting sees it. */
data class PlanActivity(
    val id: String,
    /** [ACTIVITY_ENDURANCE] or [ACTIVITY_STRENGTH]. */
    val kind: String,
    val localDate: LocalDate,
    /** Endurance only: `run`, `walk`, `bike` or `other` (see [recordingSport]). */
    val sport: String? = null,
    /** Strength only: the template the workout was started from. */
    val templateId: String? = null,
    val startUtcMs: Long,
    /** The workout has a link row, in force or revoked; such a workout is never counted automatically. */
    val everLinked: Boolean = false,
)

/** One workout counted for a quota in a week. */
data class QuotaCount(val activityId: String, val localDate: LocalDate, val countedBy: CountedBy)

/** A quota in one week: what it asked for then and what counted. Never coloured or judged, only counted. */
data class QuotaBalance(
    val planId: String,
    val quotaKey: String,
    /** The quota as it applied in the week (see the comment at the top of Quotas.kt). */
    val quota: Quota,
    /** The quota as the plan has it today; null if it was removed since. */
    val current: Quota?,
    val counted: List<QuotaCount>,
    /** Every day of the week on which the quota applies is paused. */
    val paused: Boolean,
) {
    val count: Int get() = counted.size
    val times: Int get() = quota.timesPerWeek

    /** Counted, but at most [times]: over-fulfilment is shown in [count], not added to the week's total. */
    val done: Int get() = minOf(count, times)
    val open: Int get() = times - done
}

/** The recording sport a plan sport is done as: `run`, `walk` (walk, hike), `bike` or `other` (cardio, other). */
fun recordingSport(planSport: String?): String? = when (planSport) {
    null -> null
    "run" -> "run"
    "walk", "hike" -> "walk"
    "bike" -> "bike"
    else -> "other"
}

fun Quota.appliesOn(date: LocalDate): Boolean {
    val from = validFrom?.let(::parseDate)
    val until = validUntil?.let(::parseDate)
    return (from == null || !date.isBefore(from)) && (until == null || !date.isAfter(until))
}

/** The quota applies on at least one day of the week starting at [weekStart]. */
fun Quota.appliesIn(weekStart: LocalDate): Boolean = (0L..6L).any { appliesOn(weekStart.plusDays(it)) }

/** The clear matches that count automatically (see the comment at the top of Quotas.kt). */
fun Quota.matches(activity: PlanActivity): Boolean = when (kind) {
    QuotaKind.STRENGTH -> activity.kind == ACTIVITY_STRENGTH && strengthTemplateId != null && activity.templateId == strengthTemplateId
    QuotaKind.ENDURANCE -> activity.kind == ACTIVITY_ENDURANCE && sport != null && activity.sport == recordingSport(sport)
    QuotaKind.OTHER -> false
}

/** The plan week that contains [date] (its `startDate`), or else the Monday-based week. */
fun Plan.weekStartOf(date: LocalDate): LocalDate =
    weeks.lastOrNull { w -> parseDate(w.startDate)?.let { !date.isBefore(it) && date.isBefore(it.plusDays(7)) } == true }
        ?.let { LocalDate.parse(it.startDate) }
        ?: date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

/** Counts workouts for quotas across all plans. Holds caches of immutable revisions only. */
class QuotaCounter(
    private val repository: PlanRepository,
    private val clock: () -> Long,
    private val activities: () -> List<PlanActivity>,
) {
    private class Counted(val planId: String, val internalId: String, val quota: Quota, val count: QuotaCount)

    private val plans = ConcurrentHashMap<String, Plan>()
    private val quotas = ConcurrentHashMap<String, List<Quota>>()

    private fun plan(revision: Revision): Plan = plans.getOrPut("${revision.planId}/${revision.id}") { revision.state.toPlan() }

    private fun revisionQuotas(revision: Revision): List<Quota> =
        quotas.getOrPut("${revision.planId}/${revision.id}") { revision.state.quotas() }

    fun weekStartOf(planId: String, date: LocalDate): LocalDate =
        repository.head(planId)?.let { plan(it).weekStartOf(date) } ?: date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Quotas that apply in the week starting at [weekStart], as the plan said at the end of that week. */
    fun quotasFor(planId: String, weekStart: LocalDate): List<Quota> {
        val head = repository.head(planId) ?: return emptyList()
        val zone = runCatching { ZoneId.of(plan(head).timeZone) }.getOrDefault(ZoneId.of("UTC"))
        val end = weekStart.plusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()
        val (revision, beforePlan) = if (end > clock()) head to false else {
            val all = repository.revisions(planId)
            all.lastOrNull { it.createdAtUtcMs < end }?.let { it to false } ?: (all.firstOrNull() ?: head) to true
        }
        return revisionQuotas(revision).filter { it.appliesIn(weekStart) && !(beforePlan && it.validFrom == null) }
    }

    private fun internalId(planId: String, key: String): String? = repository.internalId(planId, EntityId(EntityKind.QUOTA, key))

    /** Every counted workout of every plan: stored links first, then automatic matches. */
    private fun counted(): List<Counted> {
        val acts = activities()
        val dates = acts.associate { it.id to it.localDate }
        val planIds = repository.planIds().sorted()
        val explicit = planIds.flatMap { planId ->
            repository.quotaLinks(planId).map { link ->
                val t = link.target
                val date = dates[link.activityId] ?: LocalDate.parse(t.localDate)
                Counted(planId, t.quotaInternalId, t.quota, QuotaCount(link.activityId, date, CountedBy.byId(t.countedBy) ?: CountedBy.ASSIGNED))
            }
        }
        val linked = explicit.map { it.count.activityId }.toSet()
        val tally = HashMap<Triple<String, String, LocalDate>, Int>()
        fun slot(planId: String, internalId: String, date: LocalDate) = Triple(planId, internalId, weekStartOf(planId, date))
        explicit.forEach { c -> tally.merge(slot(c.planId, c.internalId, c.count.localDate), 1, Int::plus) }
        val automatic = mutableListOf<Counted>()
        for (a in acts.filter { !it.everLinked && it.id !in linked }.sortedWith(compareBy({ it.startUtcMs }, { it.id }))) {
            val candidates = planIds.flatMap { planId ->
                quotasFor(planId, weekStartOf(planId, a.localDate))
                    .filter { it.appliesOn(a.localDate) && it.matches(a) }
                    .mapNotNull { q -> internalId(planId, q.key)?.let { Counted(planId, it, q, QuotaCount(a.id, a.localDate, CountedBy.AUTOMATIC)) } }
            }
            val pick = candidates.firstOrNull { (tally[slot(it.planId, it.internalId, a.localDate)] ?: 0) < it.quota.timesPerWeek }
                ?: candidates.firstOrNull() ?: continue
            tally.merge(slot(pick.planId, pick.internalId, a.localDate), 1, Int::plus)
            automatic += pick
        }
        return explicit + automatic
    }

    /** The quota [activityId] counts for automatically, as (plan ID, quota key), or null. */
    fun automaticFor(activityId: String): Pair<String, Quota>? =
        counted().firstOrNull { it.count.activityId == activityId && it.count.countedBy == CountedBy.AUTOMATIC }?.let { it.planId to it.quota }

    /** The quotas of [planId] in the week starting at [weekStart], with what counted for them; see Quotas.kt. */
    fun balance(planId: String, weekStart: LocalDate, pausedDays: Set<String>): List<QuotaBalance> {
        val last = weekStart.plusDays(6)
        val inWeek = counted().filter { it.planId == planId && !it.count.localDate.isBefore(weekStart) && !it.count.localDate.isAfter(last) }
        val head = repository.head(planId)?.state
        val current = head?.quotas().orEmpty().mapNotNull { q -> internalId(planId, q.key)?.let { it to q } }.toMap()
        val rows = linkedMapOf<String, Quota>()
        for (q in quotasFor(planId, weekStart)) internalId(planId, q.key)?.let { rows.putIfAbsent(it, q) }
        // A workout linked to a quota that no longer applied: shown with the quota as it was pinned.
        for (c in inWeek) rows.putIfAbsent(c.internalId, c.quota)
        return rows.map { (internalId, quota) ->
            val days = (0L..6L).map { weekStart.plusDays(it) }.filter { quota.appliesOn(it) }
            QuotaBalance(
                planId, quota.key, quota, current[internalId],
                inWeek.filter { it.internalId == internalId }.map { it.count }.sortedWith(compareBy({ it.localDate }, { it.activityId })),
                paused = days.isNotEmpty() && days.all { it.toString() in pausedDays },
            )
        }
    }
}
