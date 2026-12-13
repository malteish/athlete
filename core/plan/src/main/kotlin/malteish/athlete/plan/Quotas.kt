package malteish.athlete.plan

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Weekly quotas ("Wochenvorgaben", spec 3.4 and 3.5, decided 2026-12-13): "per week 2x strength A, 2x endurance", with
 * no date or time. A quota is a rule at plan level; it is never expanded into dated sessions.
 *
 * Week. Weeks come from Weeks.kt, the same weeks the dated sessions are scored in. A workout counts on its own local
 * date, the date the app stored with it when it was recorded or entered. Only finished workouts count: a recording or
 * strength workout that is still running (or was interrupted and waits to be finished) is shown as in progress.
 *
 * Which quotas a week asks for.
 *  - The running week: the current plan.
 *  - A finished week: what the plan said when the week ended (midnight after its last day, in the plan's time zone).
 *    At the first evaluation after that moment, and always before any change to any plan, the week is stored
 *    ([ClosedWeek]: its days and its quotas with their content), and every automatic count in it is stored as a link.
 *    From then on nothing but the user's own action on one of its workouts (assign, detach, delete, change the date)
 *    changes it: no plan edit, time zone change, removal, re-creation, import, other plan or undo.
 *  - A week that ended before the plan existed on this installation (its first revision) asks for nothing, whatever
 *    validFrom says: a plan imported today does not invent owed or fulfilled weeks in the past.
 * A quota applies in a week if it applies on at least one of its days (validFrom/validUntil); it then asks for its
 * full number.
 *
 * Counting. A workout counts for a quota (a) when it was started from it, (b) when the user assigned it afterwards, or
 * (c) automatically, when it was never linked to anything and clearly matches a quota that applies on its date:
 *  - strength: a workout started from the quota's template; a strength quota without a template takes any strength
 *    workout,
 *  - endurance: a workout of the quota's sport; an endurance quota without a sport takes any endurance workout,
 *  - "other" never matches automatically.
 * (a) and (b) are stored as links with the quota pinned at that moment ([QuotaTarget]), like a dated session's target.
 * Automatic counts of the running week are worked out each time; detaching one stores a revoked link, and a workout
 * with any link row, revoked or not, is never counted automatically again. A workout counts for at most one quota or
 * dated session.
 *
 * Automatic tie-break, the same everywhere: workouts in the order they started (then kind, then ID); each goes to the
 * first of the quotas it matches, ordered by (1) a quota that is not full yet before one that is, (2) a quota with a
 * template or sport before a generic one, (3) plan ID, (4) the quota's position in its plan. More workouts than a quota
 * asks for are fine: "3 of 2".
 *
 * A plan change never takes a count away. When a change would move or drop an automatic count, that count is stored
 * as a link to the quota it had ([QuotaBook.keptCounts]). So removing a quota in the middle of the week keeps what
 * already counted for it, explicit or automatic, visible in that week; what was still open is no longer owed.
 *
 * Pauses. A quota has no day, so a pause marker affects it only when every day of the week on which the quota applies
 * is paused: then what is still open counts as paused instead of planned. A partly paused week asks for the full count.
 * Pauses are read as they are now, also for finished weeks, like the dated sessions.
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

/** A workout: its kind ([ACTIVITY_ENDURANCE] or [ACTIVITY_STRENGTH]) and its ID. IDs are unique only per kind. */
data class ActivityRef(val kind: String, val id: String)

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
    /** [CountedBy.id]: `started`, `assigned`, or `automatic` for an automatic count that was stored. */
    val countedBy: String,
    val pinnedAtUtcMs: Long,
)

private val quotaJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}

fun QuotaTarget.toJson(): String = quotaJson.encodeToString(QuotaTarget.serializer(), this)

fun quotaTargetFromJson(text: String): QuotaTarget = quotaJson.decodeFromString(QuotaTarget.serializer(), text)

/** A link in force between a workout and a quota. */
data class QuotaLink(val activity: ActivityRef, val target: QuotaTarget, val createdUtcMs: Long)

/** A quota as it applied in one week, with its internal ID (stable across renames and key changes). */
@Serializable
data class WeekQuota(val internalId: String, val quota: Quota, val templateName: String? = null)

/** A finished week of a plan as it was stored: its days and the quotas it asked for. Never changed once stored. */
@Serializable
data class ClosedWeek(
    val planId: String,
    val start: String,
    val end: String,
    /** The plan revision in force when the week ended; null for a week before the plan existed. */
    val planRevision: String?,
    val timeZone: String,
    val quotas: List<WeekQuota>,
    val closedUtcMs: Long,
) {
    val week: PlanWeek get() = PlanWeek(LocalDate.parse(start), LocalDate.parse(end))
}

fun ClosedWeek.toJson(): String = quotaJson.encodeToString(ClosedWeek.serializer(), this)

fun closedWeekFromJson(text: String): ClosedWeek = quotaJson.decodeFromString(ClosedWeek.serializer(), text)

/** What to store after an evaluation: weeks that have ended and automatic counts that have become facts. */
data class QuotaFacts(val weeks: List<ClosedWeek>, val links: List<QuotaLink>) {
    val isEmpty: Boolean get() = weeks.isEmpty() && links.isEmpty()
}

/** A workout as quota counting sees it. */
data class PlanActivity(
    val ref: ActivityRef,
    val localDate: LocalDate,
    /** Endurance only: `run`, `walk`, `bike` or `other` (see [recordingSport]). */
    val sport: String? = null,
    /** Strength only: the template the workout was started from. */
    val templateId: String? = null,
    val startUtcMs: Long,
    /** Only finished workouts count; a running or interrupted one is shown as in progress. */
    val finished: Boolean = true,
) {
    val id: String get() = ref.id
    val kind: String get() = ref.kind
}

/** One workout counted for a quota in a week. */
data class QuotaCount(val activity: ActivityRef, val localDate: LocalDate, val countedBy: CountedBy) {
    val activityId: String get() = activity.id
}

/** A quota in one week: what it asked for then and what counted. Never coloured or judged, only counted. */
data class QuotaBalance(
    val planId: String,
    val quotaKey: String,
    val quotaInternalId: String,
    /** The quota as it applied in the week, or as it was pinned if it no longer applied ([owed] false). */
    val quota: Quota,
    /** The quota as the plan has it today; null if it was removed since. */
    val current: Quota?,
    val counted: List<QuotaCount>,
    /** Every day of the week on which the quota applies is paused. */
    val paused: Boolean,
    /**
     * False for a quota that no longer applied in the week (removed or ended), shown because workouts counted for
     * it: they stay counted, nothing is open.
     */
    val owed: Boolean = true,
    /** Workouts started from the quota that are not finished yet; they do not count until they are. */
    val inProgress: List<ActivityRef> = emptyList(),
) {
    val count: Int get() = counted.size
    val times: Int get() = quota.timesPerWeek

    /** Counted, but at most [times]: over-fulfilment is shown in [count], not added to the week's total. */
    val done: Int get() = minOf(count, times)
    val open: Int get() = if (owed) times - done else 0
}

/** What a workout counts for, as the plan screens and the evaluation export show it. */
data class QuotaCountOf(val planId: String, val quotaKey: String, val quota: Quota, val countedBy: CountedBy)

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

/** The quota applies on at least one day of [week]. */
fun Quota.appliesIn(week: PlanWeek): Boolean = week.days.any { appliesOn(it) }

/** A strength quota without a template or an endurance quota without a sport: it takes any workout of its kind. */
val Quota.isGeneric: Boolean
    get() = when (kind) {
        QuotaKind.STRENGTH -> strengthTemplateId == null
        QuotaKind.ENDURANCE -> sport == null
        QuotaKind.OTHER -> false
    }

/** The clear matches that count automatically (see the comment at the top of Quotas.kt). */
fun Quota.matches(activity: PlanActivity): Boolean = when (kind) {
    QuotaKind.STRENGTH -> activity.kind == ACTIVITY_STRENGTH && (strengthTemplateId == null || activity.templateId == strengthTemplateId)
    QuotaKind.ENDURANCE -> activity.kind == ACTIVITY_ENDURANCE && (sport == null || activity.sport == recordingSport(sport))
    QuotaKind.OTHER -> false
}

/** The quotas a week asks for, where they came from, and the plan revision they are pinned with. */
class WeekSet(val planId: String, val week: PlanWeek, val quotas: List<WeekQuota>, val planRevision: String?, val timeZone: String, val stored: Boolean)

private fun zoneOf(id: String): ZoneId = runCatching { ZoneId.of(id) }.getOrDefault(ZoneId.of("UTC"))

/**
 * Weekly quotas of all plans for one state of the data: weeks, what each week asks for, and what counts where. Build
 * it once per state (it works out every automatic count) and ask it as often as needed; it never changes the data.
 */
class QuotaBook(
    private val repository: PlanRepository,
    private val catalog: Catalog,
    private val now: Long,
    activities: List<PlanActivity>,
) {
    private inner class PlanContext(val planId: String, head: Revision) {
        val plan = head.state.toPlan()
        val zone = zoneOf(plan.timeZone)
        val revisions = repository.revisions(planId)
        val closed = repository.closedWeeks(planId).sortedBy { it.start }
        val partition = PlanWeeks.Partition(plan.weeks, closed.map { it.week })
        val createdDay: LocalDate = Instant.ofEpochMilli(revisions.first().createdAtUtcMs).atZone(zone).toLocalDate()
        private val sets = HashMap<PlanWeek, WeekSet>()
        private val revisionQuotas = HashMap<String, List<Quota>>()

        fun endUtcMs(week: PlanWeek): Long = week.end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        fun ended(week: PlanWeek): Boolean = endUtcMs(week) <= now

        fun set(week: PlanWeek): WeekSet = sets.getOrPut(week) {
            closed.firstOrNull { it.week == week }?.let { return@getOrPut WeekSet(planId, week, it.quotas, it.planRevision, it.timeZone, stored = true) }
            if (week.end.isBefore(createdDay)) return@getOrPut WeekSet(planId, week, emptyList(), null, plan.timeZone, stored = false)
            val end = endUtcMs(week)
            val revision = if (end > now) revisions.last() else revisions.lastOrNull { it.createdAtUtcMs < end } ?: revisions.first()
            val quotas = revisionQuotas.getOrPut(revision.id) { revision.state.quotas() }.filter { it.appliesIn(week) }.mapNotNull { q ->
                repository.internalId(planId, EntityId(EntityKind.QUOTA, q.key))?.let { WeekQuota(it, q, q.strengthTemplateId?.let { t -> catalog.template(t)?.name }) }
            }
            WeekSet(planId, week, quotas, revision.id, revision.state.toPlan().timeZone, stored = false)
        }
    }

    private class Count(val planId: String, val quota: WeekQuota, val count: QuotaCount, val set: WeekSet?)

    private val plans: Map<String, PlanContext> =
        repository.planIds().sorted().mapNotNull { id -> repository.head(id)?.let { id to PlanContext(id, it) } }.toMap()
    private val acts = activities.associateBy { it.ref }
    private val links = plans.keys.flatMap { repository.quotaLinks(it) }

    /** Every counted workout: stored links first, then automatic matches. */
    private val counts: Map<ActivityRef, Count>

    init {
        val result = linkedMapOf<ActivityRef, Count>()
        val tally = HashMap<Triple<String, String, LocalDate>, Int>()
        for (link in links) {
            val a = acts[link.activity] ?: continue
            if (!a.finished) continue
            val t = link.target
            val count = Count(t.planId, WeekQuota(t.quotaInternalId, t.quota, t.templateName), QuotaCount(a.ref, a.localDate, CountedBy.byId(t.countedBy) ?: CountedBy.ASSIGNED), null)
            result[a.ref] = count
            plans[t.planId]?.let { p -> tally.merge(Triple(t.planId, t.quotaInternalId, p.partition.weekOf(a.localDate).start), 1, Int::plus) }
        }
        val linked = repository.linkedActivities()
        val planOrder = plans.keys.withIndex().associate { it.value to it.index }
        for (a in activities.filter { it.finished && it.ref !in linked && it.ref !in result }.sortedWith(compareBy({ it.startUtcMs }, { it.kind }, { it.id }))) {
            data class Candidate(val set: WeekSet, val quota: WeekQuota, val index: Int, val slot: Triple<String, String, LocalDate>)
            val candidates = plans.values.flatMap { p ->
                val set = p.set(p.partition.weekOf(a.localDate))
                set.quotas.withIndex().filter { (_, q) -> q.quota.appliesOn(a.localDate) && q.quota.matches(a) }
                    .map { (i, q) -> Candidate(set, q, i, Triple(p.planId, q.internalId, set.week.start)) }
            }
            val pick = candidates.minWithOrNull(
                compareBy<Candidate>({ (tally[it.slot] ?: 0) >= it.quota.quota.timesPerWeek }, { it.quota.quota.isGeneric }, { planOrder[it.set.planId] }, { it.index }),
            ) ?: continue
            tally.merge(pick.slot, 1, Int::plus)
            result[a.ref] = Count(pick.set.planId, pick.quota, QuotaCount(a.ref, a.localDate, CountedBy.AUTOMATIC), pick.set)
        }
        counts = result
    }

    /** The week of [date] in plan [planId]; Monday to Sunday for an unknown plan. */
    fun weekOf(planId: String, date: LocalDate): PlanWeek =
        plans[planId]?.partition?.weekOf(date) ?: PlanWeeks.of(emptyList(), emptyList(), date)

    /** The weeks of plan [planId] that overlap [from]..[to]. */
    fun weeksBetween(planId: String, from: LocalDate, to: LocalDate): List<PlanWeek> =
        plans[planId]?.partition?.between(from, to) ?: PlanWeeks.between(emptyList(), emptyList(), from, to)

    /** The quotas [week] of plan [planId] asks for. */
    fun quotasOf(planId: String, week: PlanWeek): WeekSet? = plans[planId]?.set(week)

    /** The first day of the plan on this installation: no week that ended before it asks for anything. */
    fun firstDay(planId: String): LocalDate? = plans[planId]?.createdDay

    /** The stored finished weeks of [planId], oldest first. */
    fun closedWeeks(planId: String): List<ClosedWeek> = plans[planId]?.closed.orEmpty()

    /** What [activity] counts for as a quota, or null. */
    fun countOf(activity: ActivityRef): QuotaCountOf? =
        counts[activity]?.let { c -> QuotaCountOf(c.planId, c.quota.quota.key, c.quota.quota, c.count.countedBy) }

    /** The quotas of [planId] in [week], with what counted; see the comment at the top of Quotas.kt. */
    fun balance(planId: String, week: PlanWeek, pausedDays: Set<String>): List<QuotaBalance> {
        val p = plans[planId] ?: return emptyList()
        val set = p.set(week)
        val inWeek = counts.values.filter { it.planId == planId && it.count.localDate in week }
        val current = repository.head(planId)!!.state.quotas().mapNotNull { q ->
            repository.internalId(planId, EntityId(EntityKind.QUOTA, q.key))?.let { it to q }
        }.toMap()
        val owed = set.quotas.map { it.internalId }.toSet()
        val rows = linkedMapOf<String, Quota>()
        for (q in set.quotas) rows.putIfAbsent(q.internalId, q.quota)
        // A workout counted for a quota that did not apply (any more) in the week: shown with the quota as pinned.
        for (c in inWeek.sortedWith(compareBy({ it.count.localDate }, { it.count.activityId }))) rows.putIfAbsent(c.quota.internalId, c.quota.quota)
        val running = links.filter { l -> l.target.planId == planId && acts[l.activity]?.let { !it.finished && it.localDate in week } == true }
        return rows.map { (internalId, quota) ->
            val days = week.days.filter { quota.appliesOn(it) }
            QuotaBalance(
                planId, quota.key, internalId, quota, current[internalId],
                inWeek.filter { it.quota.internalId == internalId }.map { it.count }.sortedWith(compareBy({ it.localDate }, { it.activityId })),
                paused = internalId in owed && days.isNotEmpty() && days.all { it.toString() in pausedDays },
                owed = internalId in owed,
                inProgress = running.filter { it.target.quotaInternalId == internalId }.map { it.activity },
            )
        }
    }

    /**
     * The quotas a workout on [date] can be assigned to: of each plan, those of the week of [date] that apply on that
     * day, as that week asks for them (a finished week as it was stored).
     */
    fun assignable(date: LocalDate): List<Pair<WeekSet, WeekQuota>> = plans.values.flatMap { p ->
        val set = p.set(p.partition.weekOf(date))
        set.quotas.filter { it.quota.appliesOn(date) }.map { set to it }
    }

    /** The target to pin when a workout on [date] is started from or assigned to quota [quotaKey]; see [assignable]. */
    fun pin(planId: String, quotaKey: String, date: LocalDate, countedBy: CountedBy): QuotaTarget? =
        assignable(date).firstOrNull { (set, q) -> set.planId == planId && q.quota.key == quotaKey }?.let { (set, q) -> target(set, q, date, countedBy) }

    private fun target(set: WeekSet, q: WeekQuota, date: LocalDate, countedBy: CountedBy) = QuotaTarget(
        planId = set.planId, quotaKey = q.quota.key, quotaInternalId = q.internalId, planRevision = set.planRevision.orEmpty(),
        timeZone = set.timeZone, quota = q.quota, templateName = q.templateName, localDate = date.toString(), countedBy = countedBy.id,
        pinnedAtUtcMs = now,
    )

    private fun stored(c: Count): QuotaLink = QuotaLink(c.count.activity, target(c.set!!, c.quota, c.count.localDate, CountedBy.AUTOMATIC), now)

    /**
     * What has become a fact since the last evaluation: every week that has ended and is not stored yet, from the
     * week of the plan's first day on, and every automatic count of a workout whose date lies in a stored week of
     * any plan (stored now or before).
     */
    fun pendingFacts(): QuotaFacts {
        val weeks = mutableListOf<ClosedWeek>()
        val storedUntil = HashMap<String, Pair<LocalDate, LocalDate>>()
        for (p in plans.values) {
            var cursor = p.closed.lastOrNull()?.week?.end?.plusDays(1) ?: p.partition.weekOf(p.createdDay).start
            while (true) {
                val week = p.partition.weekOf(cursor)
                if (!p.ended(week)) break
                val set = p.set(week)
                weeks += ClosedWeek(p.planId, week.start.toString(), week.end.toString(), set.planRevision, set.timeZone, set.quotas, now)
                cursor = week.end.plusDays(1)
            }
            val first = p.closed.firstOrNull()?.week?.start ?: weeks.firstOrNull { it.planId == p.planId }?.week?.start
            val last = weeks.lastOrNull { it.planId == p.planId }?.week?.end ?: p.closed.lastOrNull()?.week?.end
            if (first != null && last != null) storedUntil[p.planId] = first to last
        }
        val links = counts.values.filter { c ->
            c.count.countedBy == CountedBy.AUTOMATIC && c.set != null && storedUntil.values.any { (from, to) -> !c.count.localDate.isBefore(from) && !c.count.localDate.isAfter(to) }
        }.map(::stored)
        return QuotaFacts(weeks, links)
    }

    /**
     * Automatic counts of this state that [after] (the state after a plan change) would move to another quota or drop,
     * as links to keep them where they are: a plan change never takes a count away.
     */
    fun keptCounts(after: QuotaBook): List<QuotaLink> = counts.values.filter { c ->
        c.count.countedBy == CountedBy.AUTOMATIC && c.set != null &&
            after.counts[c.count.activity].let { it == null || it.planId != c.planId || it.quota.internalId != c.quota.internalId }
    }.map(::stored)
}
