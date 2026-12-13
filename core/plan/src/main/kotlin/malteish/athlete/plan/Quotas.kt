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
 * The running week (and a week that has ended but is not stored yet) is worked out from the current plan each time.
 *
 * A finished week is a stored, read-only snapshot ([ClosedWeek]). At the first evaluation after it ended (midnight
 * after its last day, in the plan's time zone), and always before any change to any plan, it is stored with its days,
 * the quotas it asked for (content and template name as they were), which workout counted for which quota and how,
 * and which of its days were paused. Everything a finished week shows is read from that snapshot, never from the
 * current plan, time zone, catalog or the live matcher. It changes only through the user's action on that week's own
 * workouts or days: adding a finished workout dated in it (recording late, manual entry, import), deleting one,
 * assigning, detaching or "do not count", and setting or removing a pause marker on one of its days. Each such action
 * counts the weeks it touches again in the same transaction ([StoredWeeks.recount]) with the week's stored quotas only,
 * so the week shows what an identical week would have shown had the action happened before it ended. Plan edits, time
 * zone changes, removing or re-creating a quota, importing or adding another plan, undo, catalog changes and the
 * passing of time never change it.
 *
 * Weeks before the plan existed. The plan's first day on this installation is the local date of its first revision
 * in the time zone that revision had; it never changes. A week that ended before it asks for nothing, whatever
 * validFrom says, and weeks are stored from the week of that day on, never before the first stored week.
 *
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
 * Detaching an automatic count stores a revoked link, and a workout with any link row, revoked or not, is never counted
 * automatically again. A workout counts for at most one quota or dated session. A workout counted in a stored week is
 * never counted again by the live matcher.
 *
 * Automatic tie-break, the same everywhere: workouts in the order they started (then kind, then ID); each goes to the
 * first of the quotas it matches, ordered by (1) a quota that still has room before a full one, (2) a quota with a
 * template or sport before a generic one, (3) plan ID, (4) the quota's position in its plan. So among quotas with room
 * the specific one wins, a full specific quota does not block an open generic one, and when all are full the surplus
 * goes to the specific one. More workouts than a quota asks for are fine: "3 of 2".
 *
 * A plan change never moves a count. Before every plan change every automatic count of the running week is stored as
 * a link to the quota it has ([QuotaBook.liveAutomatic]), so it stays where it is whatever the change does. Removing
 * a quota in the middle of the week keeps what already counted for it visible in that week; what was still open is not
 * owed: for a quota that no longer applies the week asks for exactly what counted ([QuotaBalance.times]).
 *
 * Pauses. A quota has no day, so a pause marker affects it only when every day of the week on which the quota applies
 * is paused: then what is still open counts as paused instead of planned. A partly paused week asks for the full count.
 * The running week reads the markers as they are; a stored week keeps its paused days in the snapshot.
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

/** A workout counted for a quota of a stored week: the workout, its date, the quota's internal ID and how it counted. */
@Serializable
data class StoredCount(val kind: String, val id: String, val localDate: String, val quotaInternalId: String, val countedBy: String) {
    val activity: ActivityRef get() = ActivityRef(kind, id)
}

/**
 * A finished week of a plan as it was stored: a read-only snapshot of everything the week shows (see the comment at the
 * top of Quotas.kt). Only [StoredWeeks.recount] changes [counts], [pausedDays] and [notOwed], on the user's action on
 * the week's own workouts or days; nothing else is ever changed.
 */
@Serializable
data class ClosedWeek(
    val planId: String,
    val start: String,
    val end: String,
    /** The plan revision in force when the week ended; null for a week before the plan existed. */
    val planRevision: String?,
    val timeZone: String,
    /** The quotas the week asked for, with their content and template name as they were when it ended. */
    val quotas: List<WeekQuota>,
    val closedUtcMs: Long,
    /** Days of the week marked as a pause, `YYYY-MM-DD`. */
    val pausedDays: List<String> = emptyList(),
    /** The workouts that counted, by date, kind and ID. */
    val counts: List<StoredCount> = emptyList(),
    /** Quotas the week did not ask for (removed or not valid) that workouts were explicitly counted for, as pinned. */
    val notOwed: List<WeekQuota> = emptyList(),
) {
    val week: PlanWeek get() = PlanWeek(LocalDate.parse(start), LocalDate.parse(end))
}

fun ClosedWeek.toJson(): String = quotaJson.encodeToString(ClosedWeek.serializer(), this)

fun closedWeekFromJson(text: String): ClosedWeek = quotaJson.decodeFromString(ClosedWeek.serializer(), text)

/** What a stored week is counted from: the facts about its workouts and days, nothing about the plan. */
data class WeekFacts(
    /** Every workout. */
    val activities: List<PlanActivity>,
    /** Quota links in force. */
    val links: List<QuotaLink>,
    /** Every workout with any link row, in force or revoked, to a session or a quota. */
    val linked: Set<ActivityRef>,
    /** Days marked as a pause. */
    val paused: Set<LocalDate>,
)

/**
 * Counting stored weeks: the one path by which a stored week gets its workouts and paused days, when it is stored and
 * on every later action of the user on its workouts or days (see the comment at the top of Quotas.kt).
 */
object StoredWeeks {
    /** The stored weeks that contain one of [dates]. */
    fun touching(stored: List<ClosedWeek>, dates: Collection<LocalDate>): List<ClosedWeek> =
        if (dates.isEmpty()) emptyList() else stored.filter { w -> dates.any { it in w.week } }

    /**
     * [weeks] counted again from [facts] with their own stored quotas only: explicit links of their plan dated in them,
     * then every finished workout that was never linked and lies in one of them, by the automatic tie-break. [stored]
     * are all stored weeks; those not in [weeks] keep their counts, and their workouts stay out. Deterministic: the same
     * weeks and facts give the same result.
     */
    fun recount(weeks: List<ClosedWeek>, stored: List<ClosedWeek>, facts: WeekFacts): List<ClosedWeek> {
        if (weeks.isEmpty()) return emptyList()
        val keys = weeks.map { it.planId to it.start }.toSet()
        val fixed = stored.filter { (it.planId to it.start) !in keys }.flatMap { w -> w.counts.map { it.activity } }.toSet()
        val acts = facts.activities.filter { it.finished }.associateBy { it.ref }

        class Slot(val week: ClosedWeek, val range: PlanWeek) {
            val counts = mutableListOf<StoredCount>()
            val notOwed = linkedMapOf<String, WeekQuota>()
            val tally = HashMap<String, Int>()
        }
        val slots = weeks.map { Slot(it, it.week) }
        val explicit = HashSet<ActivityRef>()
        for (link in facts.links.sortedWith(compareBy({ acts[it.activity]?.localDate }, { it.activity.kind }, { it.activity.id }))) {
            val a = acts[link.activity] ?: continue
            if (a.ref in fixed) continue
            val t = link.target
            val slot = slots.firstOrNull { it.week.planId == t.planId && a.localDate in it.range } ?: continue
            slot.counts += StoredCount(a.kind, a.id, a.localDate.toString(), t.quotaInternalId, (CountedBy.byId(t.countedBy) ?: CountedBy.ASSIGNED).id)
            if (slot.week.quotas.any { it.internalId == t.quotaInternalId }) slot.tally.merge(t.quotaInternalId, 1, Int::plus)
            else slot.notOwed.putIfAbsent(t.quotaInternalId, WeekQuota(t.quotaInternalId, t.quota, t.templateName))
            explicit += a.ref
        }
        val planOrder = weeks.map { it.planId }.distinct().sorted().withIndex().associate { it.value to it.index }
        val loose = acts.values.filter { it.ref !in facts.linked && it.ref !in explicit && it.ref !in fixed }
            .sortedWith(compareBy({ it.startUtcMs }, { it.kind }, { it.id }))
        for (a in loose) {
            class Candidate(val slot: Slot, val quota: WeekQuota, val index: Int)
            val candidates = slots.filter { a.localDate in it.range }.flatMap { s ->
                s.week.quotas.withIndex().filter { (_, q) -> q.quota.appliesOn(a.localDate) && q.quota.matches(a) }.map { (i, q) -> Candidate(s, q, i) }
            }
            val pick = candidates.minWithOrNull(
                compareBy<Candidate>(
                    { (it.slot.tally[it.quota.internalId] ?: 0) >= it.quota.quota.timesPerWeek }, { it.quota.quota.isGeneric },
                    { planOrder[it.slot.week.planId] }, { it.index },
                ),
            ) ?: continue
            pick.slot.counts += StoredCount(a.kind, a.id, a.localDate.toString(), pick.quota.internalId, CountedBy.AUTOMATIC.id)
            pick.slot.tally.merge(pick.quota.internalId, 1, Int::plus)
        }
        return slots.map { s ->
            s.week.copy(
                pausedDays = s.range.days.filter { it in facts.paused }.map { it.toString() },
                counts = s.counts.sortedWith(compareBy({ it.localDate }, { it.kind }, { it.id })),
                notOwed = s.notOwed.values.toList(),
            )
        }
    }

    /**
     * The stored weeks an action on [dates] changes, counted again ([recount]); only those whose content differs. This
     * is what every action of the user on workouts or days does, in the same transaction as the action.
     */
    fun update(stored: List<ClosedWeek>, dates: Collection<LocalDate>, facts: WeekFacts): List<ClosedWeek> {
        val touched = touching(stored, dates)
        return recount(touched, stored, facts).filterIndexed { i, w -> w != touched[i] }
    }

    /** Weeks that have ended and are not stored yet ([QuotaBook.pendingWeeks]), counted, ready to be stored. */
    fun close(pending: List<ClosedWeek>, stored: List<ClosedWeek>, facts: WeekFacts): List<ClosedWeek> = recount(pending, stored + pending, facts)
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
    /** The quota as the plan has it today; null if it was removed since, and always null in a stored week. */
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
    /** Name of the quota's strength template as the week has it (stored with a finished week). */
    val templateName: String? = null,
    /** The week is a stored, finished week: everything here was read from its snapshot. */
    val stored: Boolean = false,
) {
    val count: Int get() = counted.size

    /**
     * What the week asks for: the quota's number, or for a quota that no longer applied ([owed] false) exactly what
     * counted, however each workout was counted and whatever number was pinned with it.
     */
    val times: Int get() = if (owed) quota.timesPerWeek else count

    /** Counted, but at most [times]: over-fulfilment is shown in [count], not added to the week's total. */
    val done: Int get() = minOf(count, times)
    val open: Int get() = times - done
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

/** The first day of a plan on this installation: the local date of its first revision, in that revision's zone. */
fun firstDayOf(first: Revision): LocalDate =
    Instant.ofEpochMilli(first.createdAtUtcMs).atZone(zoneOf(first.state.toPlan().timeZone)).toLocalDate()

/**
 * Weekly quotas of all plans for one state of the data: weeks, what each week asks for, and what counts where. Build
 * it once per state (it works out every automatic count) and ask it as often as needed; it never changes the data.
 * Stored weeks are read from their snapshots only.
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
        val firstDay: LocalDate = firstDayOf(revisions.first())
        private val sets = HashMap<PlanWeek, WeekSet>()
        private val revisionQuotas = HashMap<String, List<Quota>>()

        fun endUtcMs(week: PlanWeek): Long = week.end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        fun ended(week: PlanWeek): Boolean = endUtcMs(week) <= now

        /** The stored week containing [date], if any. */
        fun storedAt(date: LocalDate): ClosedWeek? = closed.firstOrNull { date in it.week }

        fun set(week: PlanWeek): WeekSet = sets.getOrPut(week) {
            closed.firstOrNull { it.week == week }?.let { return@getOrPut WeekSet(planId, week, it.quotas, it.planRevision, it.timeZone, stored = true) }
            // Before the plan existed here, or before the first stored week: nothing is asked, now or later.
            val firstStored = closed.firstOrNull()?.week?.start
            if (week.end.isBefore(firstDay) || (firstStored != null && week.end.isBefore(firstStored))) {
                return@getOrPut WeekSet(planId, week, emptyList(), null, plan.timeZone, stored = false)
            }
            val end = endUtcMs(week)
            val revision = if (end > now) revisions.last() else revisions.lastOrNull { it.createdAtUtcMs < end } ?: revisions.first()
            val quotas = revisionQuotas.getOrPut(revision.id) { revision.state.quotas() }.filter { it.appliesIn(week) }.mapNotNull { q ->
                repository.internalId(planId, EntityId(EntityKind.QUOTA, q.key))?.let { WeekQuota(it, q, q.strengthTemplateId?.let { t -> catalog.template(t)?.name }) }
            }
            WeekSet(planId, week, quotas, revision.id, revision.state.toPlan().timeZone, stored = false)
        }
    }

    private class Count(val planId: String, val quota: WeekQuota, val count: QuotaCount, val set: WeekSet?, val stored: Boolean = false)

    private val plans: Map<String, PlanContext> =
        repository.planIds().sorted().mapNotNull { id -> repository.head(id)?.let { id to PlanContext(id, it) } }.toMap()
    private val acts = activities.associateBy { it.ref }
    private val links = plans.keys.flatMap { repository.quotaLinks(it) }

    /** Every counted workout: stored weeks first, then links outside stored weeks, then automatic matches. */
    private val counts: Map<ActivityRef, Count>

    init {
        val result = linkedMapOf<ActivityRef, Count>()
        for (p in plans.values) for (w in p.closed) {
            val quotas = (w.quotas + w.notOwed).associateBy { it.internalId }
            for (c in w.counts) {
                val q = quotas[c.quotaInternalId] ?: continue
                result.putIfAbsent(c.activity, Count(p.planId, q, QuotaCount(c.activity, LocalDate.parse(c.localDate), CountedBy.byId(c.countedBy) ?: CountedBy.AUTOMATIC), null, stored = true))
            }
        }
        val tally = HashMap<Triple<String, String, LocalDate>, Int>()
        for (link in links) {
            val a = acts[link.activity] ?: continue
            if (!a.finished || a.ref in result) continue
            val t = link.target
            val p = plans[t.planId] ?: continue
            // A workout dated in a stored week of the link's plan counts as that week has it, nowhere else.
            if (p.storedAt(a.localDate) != null) continue
            result[a.ref] = Count(t.planId, WeekQuota(t.quotaInternalId, t.quota, t.templateName), QuotaCount(a.ref, a.localDate, CountedBy.byId(t.countedBy) ?: CountedBy.ASSIGNED), null)
            tally.merge(Triple(t.planId, t.quotaInternalId, p.partition.weekOf(a.localDate).start), 1, Int::plus)
        }
        val linked = repository.linkedActivities()
        val planOrder = plans.keys.withIndex().associate { it.value to it.index }
        for (a in activities.filter { it.finished && it.ref !in linked && it.ref !in result }.sortedWith(compareBy({ it.startUtcMs }, { it.kind }, { it.id }))) {
            data class Candidate(val set: WeekSet, val quota: WeekQuota, val index: Int, val slot: Triple<String, String, LocalDate>)
            // The live matcher never touches a stored week: those are counted only by StoredWeeks.recount.
            val candidates = plans.values.filter { it.storedAt(a.localDate) == null }.flatMap { p ->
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

    /** The first day of the plan on this installation ([firstDayOf]): no week that ended before it asks for anything. */
    fun firstDay(planId: String): LocalDate? = plans[planId]?.firstDay

    /** The stored finished weeks of [planId], oldest first. */
    fun closedWeeks(planId: String): List<ClosedWeek> = plans[planId]?.closed.orEmpty()

    /** The stored week of [planId] that is [week], if it is stored. */
    fun storedWeek(planId: String, week: PlanWeek): ClosedWeek? = plans[planId]?.closed?.firstOrNull { it.week == week }

    /** What [activity] counts for as a quota, or null. */
    fun countOf(activity: ActivityRef): QuotaCountOf? =
        counts[activity]?.let { c -> QuotaCountOf(c.planId, c.quota.quota.key, c.quota.quota, c.count.countedBy) }

    /** The quotas of [planId] in [week], with what counted; see the comment at the top of Quotas.kt. */
    fun balance(planId: String, week: PlanWeek, pausedDays: Set<String>): List<QuotaBalance> {
        val p = plans[planId] ?: return emptyList()
        storedWeek(planId, week)?.let { return storedBalance(it) }
        val set = p.set(week)
        val inWeek = counts.values.filter { it.planId == planId && !it.stored && it.count.localDate in week }
        val current = repository.head(planId)!!.state.quotas().mapNotNull { q ->
            repository.internalId(planId, EntityId(EntityKind.QUOTA, q.key))?.let { it to q }
        }.toMap()
        val owed = set.quotas.map { it.internalId }.toSet()
        val rows = linkedMapOf<String, WeekQuota>()
        for (q in set.quotas) rows.putIfAbsent(q.internalId, q)
        // A workout counted for a quota that did not apply (any more) in the week: shown with the quota as pinned.
        for (c in inWeek.sortedWith(compareBy({ it.count.localDate }, { it.count.activityId }))) rows.putIfAbsent(c.quota.internalId, c.quota)
        val running = links.filter { l -> l.target.planId == planId && acts[l.activity]?.let { !it.finished && it.localDate in week } == true }
        return rows.map { (internalId, q) ->
            val days = week.days.filter { q.quota.appliesOn(it) }
            QuotaBalance(
                planId, q.quota.key, internalId, q.quota, current[internalId],
                inWeek.filter { it.quota.internalId == internalId }.map { it.count }.sortedWith(compareBy({ it.localDate }, { it.activityId })),
                paused = internalId in owed && days.isNotEmpty() && days.all { it.toString() in pausedDays },
                owed = internalId in owed,
                inProgress = running.filter { it.target.quotaInternalId == internalId }.map { it.activity },
                templateName = q.templateName,
            )
        }
    }

    /** A stored week exactly as its snapshot has it: nothing from the current plan, catalog, markers or workouts. */
    private fun storedBalance(w: ClosedWeek): List<QuotaBalance> {
        val week = w.week
        val owed = w.quotas.map { it.internalId }.toSet()
        val rows = (w.quotas + w.notOwed).distinctBy { it.internalId }
        return rows.map { q ->
            val days = week.days.filter { q.quota.appliesOn(it) }
            QuotaBalance(
                w.planId, q.quota.key, q.internalId, q.quota, current = null,
                counted = w.counts.filter { it.quotaInternalId == q.internalId }
                    .map { QuotaCount(it.activity, LocalDate.parse(it.localDate), CountedBy.byId(it.countedBy) ?: CountedBy.AUTOMATIC) }
                    .sortedWith(compareBy({ it.localDate }, { it.activityId })),
                paused = q.internalId in owed && days.isNotEmpty() && days.all { it.toString() in w.pausedDays },
                owed = q.internalId in owed,
                templateName = q.templateName,
                stored = true,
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

    /**
     * Every week that has ended and is not stored yet, from the week after the last stored one (or the week of the
     * plan's first day) on, with the quotas it asked for; [StoredWeeks.close] counts them before they are stored.
     */
    fun pendingWeeks(): List<ClosedWeek> {
        val weeks = mutableListOf<ClosedWeek>()
        for (p in plans.values) {
            var cursor = p.closed.lastOrNull()?.week?.end?.plusDays(1) ?: p.partition.weekOf(p.firstDay).start
            while (true) {
                val week = p.partition.weekOf(cursor)
                if (!p.ended(week)) break
                val set = p.set(week)
                weeks += ClosedWeek(p.planId, week.start.toString(), week.end.toString(), set.planRevision, set.timeZone, set.quotas, now)
                cursor = week.end.plusDays(1)
            }
        }
        return weeks
    }

    /**
     * Every automatic count outside the stored weeks, as a link to the quota it counts for. Stored before every plan
     * change, so that no change moves or drops a count of the running week.
     */
    fun liveAutomatic(): List<QuotaLink> = counts.values.filter { c -> c.count.countedBy == CountedBy.AUTOMATIC && !c.stored && c.set != null }
        .map { c -> QuotaLink(c.count.activity, target(c.set!!, c.quota, c.count.localDate, CountedBy.AUTOMATIC), now) }
}
