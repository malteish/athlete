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
 * A finished week is a stored record ([ClosedWeek]). It is stored at the first evaluation after it ended (midnight
 * after its last day, in the plan's time zone), on app start, before any change to any plan and before any change to
 * strength templates or exercise names. The record holds everything the week shows and adds up: its days, the quotas
 * it asked for (content and template name as they were), which workout counted for which quota and how, the dated
 * sessions due in it (as planned then, and which workout completed them) and which of its days were paused. Totals,
 * screens and the export of a finished week are read from the record alone, never from the current plan, time zone,
 * catalog or the live counting.
 *
 * A record changes only step by step, through the user's action on one workout or day, and only in what that action is
 * about ([QuotaBook.settle], [StoredWeeks.pause]): a finished workout added late (recording, manual entry, import) is
 * placed once by the rules below against the week's stored quotas and current stored counts; deleting a workout
 * removes its count; assigning, detaching and "do not count" change that one workout; a pause marker changes the
 * stored paused days and the totals that follow from them. No other counted workout ever moves, in this week or any
 * other, of this plan or any other. Plan edits, a dated session added later for a day of the week, time zone changes,
 * removing or re-creating a quota, importing or adding another plan, undo, catalog changes and the passing of time
 * never change a record.
 *
 * Weeks before the plan existed. The plan's first day on this installation is the local date of its first revision
 * in the time zone that revision had; it never changes. A week that ended before it asks for nothing, whatever
 * validFrom says, and weeks are stored from the week of that day on, never before the first stored week.
 *
 * A quota applies in a week if it applies on at least one of its days (validFrom/validUntil); it then asks for its
 * full number.
 *
 * Counting. A workout counts for a quota (a) when it was started from it, (b) when the user assigned it afterwards, or
 * (c) automatically, when it was never linked to anything and fits a quota that applies on its date:
 *  - strength: a workout started from the quota's template; a strength quota without a template takes any strength
 *    workout,
 *  - endurance: a workout of the quota's sport; an endurance quota without a sport takes any endurance workout,
 *  - "other" never matches automatically.
 * (a) and (b) are stored as links with the quota pinned at that moment ([QuotaTarget]), like a dated session's target.
 * Detaching an automatic count stores a revoked link, and a workout with any link row, revoked or not, is never counted
 * automatically again. A workout counts for at most one quota or dated session.
 *
 * Automatic counting never decides between plans ([QuotaBook.fittingPlans]). A workout counts automatically only if
 * every quota it fits (kind, template or sport, applying on its date, full or not) belongs to one plan. If quotas of
 * more than one plan fit, it counts for none of them until the user assigns it. Which quotas fit is read from each
 * plan's quotas for that date (a stored week: as stored, which is what that week asked for), so it does not depend on
 * which plan's week was stored first or when the app was opened.
 *
 * Within the one plan: workouts in the order they started (then kind, then ID); each goes to the first of the quotas
 * it fits, ordered by (1) a quota that still has room before a full one, (2) a quota with a template or sport before a
 * generic one, (3) the quota's position in its plan. So among quotas with room the specific one wins, a full specific
 * quota does not block an open generic one, and when all are full the surplus goes to the specific one. More workouts
 * than a quota asks for are fine: "3 of 2".
 *
 * A plan change never moves a count. Before every plan change every automatic count of the running week is stored as
 * a link to the quota it has ([QuotaBook.liveAutomatic]), so it stays where it is whatever the change does. Removing
 * a quota in the middle of the week keeps what already counted for it visible in that week; what was still open is not
 * owed: for a quota that no longer applies the week asks for exactly what counted ([QuotaBalance.times]).
 *
 * Deleting a plan deletes its stored weeks and every link to it. Its workouts stay and are free again: from then on
 * they can count automatically for another plan (or the same plan imported again) by the rules above, in the weeks that
 * are not stored.
 *
 * Pauses. A quota has no day, so a pause marker affects it only when every day of the week on which the quota applies
 * is paused: then what is still open counts as paused instead of planned. A partly paused week asks for the full count.
 * The running week reads the markers as they are; a stored week keeps its paused days in the record.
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
 * A dated session due in a stored week, as it was when the week was stored: open ones as the plan had them then,
 * completed ones as they were pinned when the workout started. [doneKind] and [doneId] name the workout that completed
 * it.
 */
@Serializable
data class StoredSession(
    val key: String,
    val internalId: String,
    val localDate: String,
    val session: Session,
    val completed: Boolean = false,
    val doneKind: String? = null,
    val doneId: String? = null,
) {
    val done: ActivityRef? get() = if (doneKind != null && doneId != null) ActivityRef(doneKind, doneId) else null

    /** Completed by [activity], or open again for null. */
    fun doneBy(activity: ActivityRef?): StoredSession = copy(completed = activity != null, doneKind = activity?.kind, doneId = activity?.id)
}

/**
 * A finished week of a plan as it was stored: the record of everything the week shows and adds up (see the comment at
 * the top of Quotas.kt). Only the user's action on one of its workouts or days changes it, and only in that item.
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
    /** The dated sessions due in the week, as they were when it was stored. */
    val sessions: List<StoredSession> = emptyList(),
) {
    val week: PlanWeek get() = PlanWeek(LocalDate.parse(start), LocalDate.parse(end))

    /** The record without [activity]: its quota count and the dated session it completed are taken away, nothing else. */
    fun without(activity: ActivityRef): ClosedWeek {
        val counts = counts.filter { it.activity != activity }
        val ids = (counts.map { it.quotaInternalId }).toSet()
        return copy(
            counts = counts,
            // A quota that was not asked for is shown only while something counts for it.
            notOwed = notOwed.filter { it.internalId in ids },
            sessions = sessions.map { if (it.done == activity) it.doneBy(null) else it },
        )
    }

    /** The record with [count] added (a quota the week did not ask for comes along as [pinned]). */
    fun with(count: StoredCount, pinned: WeekQuota): ClosedWeek = copy(
        counts = (counts + count).sortedWith(compareBy({ it.localDate }, { it.kind }, { it.id })),
        notOwed = if (quotas.any { it.internalId == pinned.internalId } || notOwed.any { it.internalId == pinned.internalId }) notOwed else notOwed + pinned,
    )
}

fun ClosedWeek.toJson(): String = quotaJson.encodeToString(ClosedWeek.serializer(), this)

fun closedWeekFromJson(text: String): ClosedWeek = quotaJson.decodeFromString(ClosedWeek.serializer(), text)

/** Changes to stored weeks that need nothing but the records. */
object StoredWeeks {
    /**
     * A pause marker set or removed on [dates]: the stored weeks containing one of them take their paused days from
     * [paused] (every day marked now). Returns only the weeks whose paused days changed.
     */
    fun pause(stored: List<ClosedWeek>, dates: Collection<LocalDate>, paused: Set<LocalDate>): List<ClosedWeek> =
        stored.filter { w -> dates.any { it in w.week } }.mapNotNull { w ->
            val days = w.week.days.filter { it in paused }.map { it.toString() }
            if (days == w.pausedDays) null else w.copy(pausedDays = days)
        }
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
 * Stored weeks are read from their records only.
 */
class QuotaBook(
    private val repository: PlanRepository,
    private val catalog: Catalog,
    private val now: Long,
    activities: List<PlanActivity>,
) {
    private inner class PlanContext(val planId: String, head: Revision) {
        val state = head.state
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

        /** The quotas of the week of [date] that [activity] fits on that date. */
        fun fitting(activity: PlanActivity): List<WeekQuota> =
            set(partition.weekOf(activity.localDate)).quotas.filter { it.quota.appliesOn(activity.localDate) && it.quota.matches(activity) }

        /**
         * The dated sessions due in [week], as a stored week keeps them: completed ones as pinned (a session counts in
         * the week of the date it was pinned with), open ones as the plan has them now. The same as the running week
         * shows them ([PlanTracker.weeklyBalance]).
         */
        fun sessionsIn(week: PlanWeek): List<StoredSession> {
            val days = week.start.toString()..week.end.toString()
            val completions = repository.completions(planId)
            val done = completions.filter { it.target.localDate in days }.map { c ->
                StoredSession(c.target.sessionKey, c.sessionInternalId, c.target.localDate, c.target.session, true, c.activity?.kind, c.activity?.id)
            }
            val completedIds = completions.map { it.sessionInternalId }.toSet()
            val open = state.entities.keys.filter { it.kind == EntityKind.SESSION }.mapNotNull { id ->
                val internalId = repository.internalId(planId, id) ?: return@mapNotNull null
                if (internalId in completedIds) return@mapNotNull null
                val session = state.toSession(id)
                if (session.localDate !in days) null else StoredSession(id.key, internalId, session.localDate, session)
            }
            return (done + open).sortedWith(compareBy({ it.localDate }, { it.key }))
        }
    }

    private class Count(val planId: String, val quota: WeekQuota, val count: QuotaCount, val set: WeekSet?, val stored: Boolean = false)

    private val plans: Map<String, PlanContext> =
        repository.planIds().sorted().mapNotNull { id -> repository.head(id)?.let { id to PlanContext(id, it) } }.toMap()
    private val acts = activities.associateBy { it.ref }
    private val links = plans.keys.flatMap { repository.quotaLinks(it) }
    private val linked = repository.linkedActivities()

    /**
     * The plans [activity] fits a quota of on its date, whether that quota has room or not: each plan's quotas for the
     * week of that date (a stored week: as it asked for them). Automatic counting happens only when this is one plan.
     */
    fun fittingPlans(activity: PlanActivity): List<String> = plans.values.filter { it.fitting(activity).isNotEmpty() }.map { it.planId }

    /** The first of [quotas] that [activity] fits by the tie-break (comment at the top), [tally] being what counted. */
    private fun pick(quotas: List<WeekQuota>, activity: PlanActivity, tally: (WeekQuota) -> Int): WeekQuota? =
        quotas.withIndex().filter { (_, q) -> q.quota.appliesOn(activity.localDate) && q.quota.matches(activity) }
            .minWithOrNull(compareBy({ tally(it.value) >= it.value.quota.timesPerWeek }, { it.value.quota.isGeneric }, { it.index }))?.value

    /** Every counted workout: stored weeks first, then links outside stored weeks, then automatic matches. */
    private val counts: Map<ActivityRef, Count>

    /** Finished workouts that are not counted because quotas of several plans fit them: the plans, by ID. */
    private val undecided: Map<ActivityRef, List<String>>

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
            // A workout dated in a stored week of the link's plan counts as that week's record has it, nowhere else.
            if (p.storedAt(a.localDate) != null) continue
            result[a.ref] = Count(t.planId, WeekQuota(t.quotaInternalId, t.quota, t.templateName), QuotaCount(a.ref, a.localDate, CountedBy.byId(t.countedBy) ?: CountedBy.ASSIGNED), null)
            tally.merge(Triple(t.planId, t.quotaInternalId, p.partition.weekOf(a.localDate).start), 1, Int::plus)
        }
        val open = linkedMapOf<ActivityRef, List<String>>()
        for (a in activities.filter { it.finished && it.ref !in linked && it.ref !in result }.sortedWith(compareBy({ it.startUtcMs }, { it.kind }, { it.id }))) {
            val fit = fittingPlans(a)
            if (fit.size > 1) {
                open[a.ref] = fit
                continue
            }
            val p = plans[fit.singleOrNull() ?: continue] ?: continue
            // A stored week is changed only by the user's action on the workout (settle), never here.
            if (p.storedAt(a.localDate) != null) continue
            val set = p.set(p.partition.weekOf(a.localDate))
            val q = pick(set.quotas, a) { tally[Triple(p.planId, it.internalId, set.week.start)] ?: 0 } ?: continue
            tally.merge(Triple(p.planId, q.internalId, set.week.start), 1, Int::plus)
            result[a.ref] = Count(p.planId, q, QuotaCount(a.ref, a.localDate, CountedBy.AUTOMATIC), set)
        }
        counts = result
        undecided = open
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

    /**
     * The quotas [activity] fits in several plans, when that is why it counts for none of them (it waits for the user
     * to assign it); empty otherwise.
     */
    fun undecided(activity: ActivityRef): List<Pair<WeekSet, WeekQuota>> {
        val plansOf = undecided[activity] ?: return emptyList()
        val a = acts[activity] ?: return emptyList()
        return plansOf.mapNotNull { plans[it] }.flatMap { p ->
            val set = p.set(p.partition.weekOf(a.localDate))
            p.fitting(a).map { set to it }
        }
    }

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

    /** A stored week exactly as its record has it: nothing from the current plan, catalog, markers or workouts. */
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
     * plan's first day) on, as its record: the quotas it asked for, what counted for them (the same as the running
     * week showed, worked out for all plans at once, so the order in which weeks are stored changes nothing), its dated
     * sessions and its days among [paused].
     */
    fun pendingWeeks(paused: Set<LocalDate> = emptySet()): List<ClosedWeek> {
        val weeks = mutableListOf<ClosedWeek>()
        for (p in plans.values) {
            var cursor = p.closed.lastOrNull()?.week?.end?.plusDays(1) ?: p.partition.weekOf(p.firstDay).start
            while (true) {
                val week = p.partition.weekOf(cursor)
                if (!p.ended(week)) break
                val set = p.set(week)
                val inWeek = counts.values.filter { it.planId == p.planId && !it.stored && it.count.localDate in week }
                val owed = set.quotas.map { it.internalId }.toSet()
                weeks += ClosedWeek(
                    p.planId, week.start.toString(), week.end.toString(), set.planRevision, set.timeZone, set.quotas, now,
                    pausedDays = week.days.filter { it in paused }.map { it.toString() },
                    counts = inWeek.map { StoredCount(it.count.activity.kind, it.count.activityId, it.count.localDate.toString(), it.quota.internalId, it.count.countedBy.id) }
                        .sortedWith(compareBy({ it.localDate }, { it.kind }, { it.id })),
                    notOwed = inWeek.map { it.quota }.filter { it.internalId !in owed }.distinctBy { it.internalId },
                    sessions = p.sessionsIn(week),
                )
                cursor = week.end.plusDays(1)
            }
        }
        return weeks
    }

    /**
     * What the user's action on the workouts [refs] changes in the stored weeks, after the action was written (see the
     * comment at the top of Quotas.kt). Each workout is taken out of every record and put back where it now belongs:
     * by its quota link in force, by its link to a dated session of a stored week, or, when it was never linked, placed
     * once by the automatic rules against the stored week's quotas and its current counts. A deleted or unfinished
     * workout is only taken out. An automatic count already in a record stays as it is. Nothing else in any record
     * moves. Returns only the weeks that changed.
     */
    fun settle(refs: Collection<ActivityRef>): List<ClosedWeek> {
        val original = plans.values.flatMap { it.closed }.associateBy { it.planId to it.start }
        val work = LinkedHashMap(original)
        val completions = plans.keys.flatMap { repository.completions(it) }
        for (ref in refs.distinct().sortedWith(compareBy({ acts[it]?.startUtcMs ?: Long.MIN_VALUE }, { it.kind }, { it.id }))) {
            val a = acts[ref]?.takeIf { it.finished }
            val link = links.firstOrNull { it.activity == ref }
            val completion = completions.firstOrNull { it.activity == ref }
            val free = link == null && completion == null && ref !in linked
            val held = work.values.firstNotNullOfOrNull { w -> w.counts.firstOrNull { it.activity == ref } }
            if (a != null && free && held?.countedBy == CountedBy.AUTOMATIC.id) continue
            for ((k, w) in work.entries.toList()) work[k] = w.without(ref)
            if (a == null) continue
            when {
                link != null -> {
                    val t = link.target
                    val stored = plans[t.planId]?.storedAt(a.localDate) ?: continue
                    val k = t.planId to stored.start
                    val count = StoredCount(a.kind, a.id, a.localDate.toString(), t.quotaInternalId, (CountedBy.byId(t.countedBy) ?: CountedBy.ASSIGNED).id)
                    work[k] = work.getValue(k).with(count, WeekQuota(t.quotaInternalId, t.quota, t.templateName))
                }
                completion != null -> {
                    val date = runCatching { LocalDate.parse(completion.target.localDate) }.getOrNull() ?: continue
                    val stored = plans[completion.planId]?.storedAt(date) ?: continue
                    val k = completion.planId to stored.start
                    val w = work.getValue(k)
                    // A session added to the plan after the week was stored is not part of it (it stays a plan item).
                    // Only one row is marked, an open one: a database upgraded from version 11 may hold two links to
                    // one dated session (now refused when written), stored as one row each, and the other workout's
                    // row keeps its claim.
                    val rows = w.sessions.withIndex().filter { it.value.internalId == completion.sessionInternalId }
                    val row = rows.firstOrNull { !it.value.completed } ?: rows.firstOrNull { it.value.done == null } ?: continue
                    work[k] = w.copy(sessions = w.sessions.mapIndexed { i, s -> if (i == row.index) s.doneBy(ref) else s })
                }
                free -> {
                    val p = plans[fittingPlans(a).singleOrNull() ?: continue] ?: continue
                    val stored = p.storedAt(a.localDate) ?: continue
                    val k = p.planId to stored.start
                    val w = work.getValue(k)
                    val tally = w.counts.groupingBy { it.quotaInternalId }.eachCount()
                    val q = pick(w.quotas, a) { tally[it.internalId] ?: 0 } ?: continue
                    work[k] = w.with(StoredCount(a.kind, a.id, a.localDate.toString(), q.internalId, CountedBy.AUTOMATIC.id), q)
                }
            }
        }
        return work.filter { (k, w) -> original[k] != w }.values.toList()
    }

    /**
     * Every automatic count outside the stored weeks, as a link to the quota it counts for. Stored before every plan
     * change, so that no change moves or drops a count of the running week.
     */
    fun liveAutomatic(): List<QuotaLink> = counts.values.filter { c -> c.count.countedBy == CountedBy.AUTOMATIC && !c.stored && c.set != null }
        .map { c -> QuotaLink(c.count.activity, target(c.set!!, c.quota, c.count.localDate, CountedBy.AUTOMATIC), now) }
}
