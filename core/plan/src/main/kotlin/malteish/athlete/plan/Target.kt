package malteish.athlete.plan

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

enum class BalanceStatus {
    COMPLETED,
    OPEN,

    /** Open, on a day the user marked as a pause (sick, travel, pause): counted as paused, not as left out (spec 3.4). */
    PAUSED,
}

data class BalanceEntry(
    val sessionKey: String,
    val localDate: String,
    val status: BalanceStatus,
    /** What the session is scored against: the pinned target if completed, the current plan if open. */
    val target: Session,
    /** The session as the plan has it today; null if it was archived since. */
    val current: Session?,
    /** Completed sessions only: the plan has changed since the target was pinned. */
    val currentTargetDiffers: Boolean,
)

/**
 * Planned against done for one week: dated sessions in [entries], weekly quotas in [quotas]. A quota adds what it asked
 * for that week to the totals, and at most that many done ones; over-fulfilment shows only on the quota itself.
 */
data class WeeklyBalance(
    val weekStart: String,
    val entries: List<BalanceEntry>,
    val quotas: List<QuotaBalance> = emptyList(),
    /** Last day of the week (Weeks.kt); a week can be shorter than seven days next to a plan week. */
    val weekEnd: String = LocalDate.parse(weekStart).plusDays(6).toString(),
) {
    val completed: Int get() = entries.count { it.status == BalanceStatus.COMPLETED } + quotas.sumOf { it.done }

    /** Planned sessions that count: open and completed ones; sessions on paused days are counted apart in [paused]. */
    val planned: Int get() = entries.count { it.status != BalanceStatus.PAUSED } + quotas.sumOf { if (it.paused) it.done else it.done + it.open }
    val paused: Int get() = entries.count { it.status == BalanceStatus.PAUSED } + quotas.sumOf { if (it.paused) it.open else 0 }

    /** Nothing planned and nothing counted in this week. */
    val isEmpty: Boolean get() = entries.isEmpty() && quotas.isEmpty()

    /** Neutral wording, e.g. "4 of 5 planned sessions" or "1 of 3 planned sessions, 2 paused". */
    val summary: String get() = "$completed of $planned planned sessions" + if (paused > 0) ", $paused paused" else ""
}

/** Pins targets when a workout starts and scores weeks against them. */
class PlanTracker(
    private val repository: PlanRepository,
    private val catalog: () -> Catalog,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Every workout, for counting quotas automatically (Quotas.kt). */
    private val activities: () -> List<PlanActivity> = { emptyList() },
    /** The data does not change while this tracker is used: work out the quotas once ([PlanData] in the app). */
    snapshot: Boolean = false,
) {
    private val cached: QuotaBook? by lazy { if (snapshot) QuotaBook(repository, catalog(), clock(), activities()) else null }

    /** Weeks, quotas and counts for the current data (Quotas.kt); worked out once for a snapshot, else on each call. */
    fun quotas(): QuotaBook = cached ?: QuotaBook(repository, catalog(), clock(), activities())

    /** The week of [date] in plan [planId] (Weeks.kt). */
    fun weekOf(planId: String, date: LocalDate): PlanWeek = quotas().weekOf(planId, date)

    /**
     * The quota to pin when a workout on [localDate] is started from it or assigned to it ([countedBy]): the quota as
     * the week of [localDate] asks for it, with the name of its strength template. Null if that week has no such quota
     * on that day.
     */
    fun pinQuota(planId: String, quotaKey: String, localDate: LocalDate, countedBy: CountedBy): QuotaTarget? =
        quotas().pin(planId, quotaKey, localDate, countedBy)

    /**
     * The immutable target for starting [sessionKey] now: the session as planned, with the wording
     * of every goal, ability and exercise it refers to. Null if the plan has no such session.
     */
    fun pin(planId: String, sessionKey: String): TargetVersion? {
        val head = repository.head(planId) ?: return null
        val id = EntityId(EntityKind.SESSION, sessionKey)
        if (id !in head.state) return null
        val internalId = repository.internalId(planId, id) ?: return null
        val catalog = catalog()
        val plan = head.state.toPlan()
        val session = head.state.toSession(id)
        return TargetVersion(
            planId = planId,
            sessionKey = sessionKey,
            sessionInternalId = internalId,
            planRevision = head.id,
            localDate = session.localDate,
            timeZone = plan.timeZone,
            session = session,
            // A session without goals of its own serves the goals of its plan.
            goals = session.goals.ifEmpty { plan.goals }.map { ref -> NamedRef(ref, catalog.goals.firstOrNull { it.ref == ref }?.title ?: ref) },
            abilities = session.abilities.map { ref -> NamedRef(ref, catalog.abilities.firstOrNull { it.ref == ref }?.name ?: ref) },
            exercises = session.sets.map { it.exercise }.distinct().map { ref -> NamedRef(ref, catalog.exercise(ref)?.name ?: ref) },
            pinnedAtUtcMs = clock(),
        )
    }

    /** Keys of the sessions of the current plan that are completed (they never move and never count as open). */
    fun completedKeys(planId: String): Set<String> {
        val state = repository.head(planId)?.state ?: return emptySet()
        val done = repository.completions(planId).map { it.sessionInternalId }.toSet()
        return state.entities.keys.filter { it.kind == EntityKind.SESSION && repository.internalId(planId, it) in done }.map { it.key }.toSet()
    }

    /** The pause shift proposal for the current plan; see [PauseShift.propose]. */
    fun pauseShift(planId: String, paused: Set<LocalDate>, notBefore: LocalDate? = null): List<ShiftLine> {
        val state = repository.head(planId)?.state ?: return emptyList()
        return PauseShift.propose(state, completedKeys(planId), paused, notBefore)
    }

    /** Uses the plan's local day, including when the device is in a different time zone. */
    fun pauseShiftAt(planId: String, paused: Set<LocalDate>, now: Instant): List<ShiftLine> {
        val state = repository.head(planId)?.state ?: return emptyList()
        val today = now.atZone(ZoneId.of(state.toPlan().timeZone)).toLocalDate()
        return PauseShift.propose(state, completedKeys(planId), paused, today)
    }

    /** Records that the workout started against [target] was completed. A session is completed at most once. */
    fun complete(target: TargetVersion): Completion {
        repository.completions(target.planId).firstOrNull { it.sessionInternalId == target.sessionInternalId }?.let { return it }
        return Completion(target.planId, target.sessionInternalId, target, clock()).also(repository::addCompletion)
    }

    /** Planned against done for the week of plan [planId] that contains [date]; see the other overload. */
    fun weeklyBalance(planId: String, date: LocalDate, pausedDays: Set<String> = emptySet()): WeeklyBalance {
        val book = quotas()
        return weeklyBalance(planId, book.weekOf(planId, date), pausedDays, book)
    }

    /**
     * Planned against done for [week] (Weeks.kt). Completed sessions count in the week and against the target they
     * were pinned with, whatever the plan says today; a completed session never shows up as open again. An open
     * session on one of the [pausedDays] (ISO dates) is [BalanceStatus.PAUSED] (spec 3.4: "markierte Tage zählen im
     * Soll-Ist als pausiert statt als ausgelassen"). Weekly quotas are added as described in Quotas.kt. A stored week
     * is read from its record alone: its dated sessions, quotas, counts and paused days as stored (Quotas.kt).
     */
    fun weeklyBalance(planId: String, week: PlanWeek, pausedDays: Set<String> = emptySet(), book: QuotaBook = quotas()): WeeklyBalance {
        book.storedWeek(planId, week)?.let { return storedBalance(it, book) }
        val state = repository.head(planId)?.state ?: PlanState.EMPTY
        val days = week.start.toString()..week.end.toString()
        val completions = repository.completions(planId)
        val currentByInternalId = state.entities.keys
            .filter { it.kind == EntityKind.SESSION }
            .associateBy { repository.internalId(planId, it) }
        val done = completions.filter { it.target.localDate in days }.map { completion ->
            val current = currentByInternalId[completion.sessionInternalId]?.let(state::toSession)
            BalanceEntry(
                completion.target.sessionKey, completion.target.localDate, BalanceStatus.COMPLETED,
                completion.target.session, current, currentTargetDiffers = current != completion.target.session,
            )
        }
        val completedIds = completions.map { it.sessionInternalId }.toSet()
        val open = currentByInternalId.filter { (internalId, id) -> internalId !in completedIds && state.string(id, "localDate")!! in days }
            .values.map { id ->
                val session = state.toSession(id)
                val status = if (session.localDate in pausedDays) BalanceStatus.PAUSED else BalanceStatus.OPEN
                BalanceEntry(id.key, session.localDate, status, session, session, currentTargetDiffers = false)
            }
        return WeeklyBalance(
            week.start.toString(), (done + open).sortedWith(compareBy({ it.localDate }, { it.sessionKey })),
            book.balance(planId, week, pausedDays), week.end.toString(),
        )
    }

    /** A stored week from its record alone; nothing from the current plan, markers or links. */
    private fun storedBalance(w: ClosedWeek, book: QuotaBook): WeeklyBalance {
        val entries = w.sessions.map { s ->
            val status = when {
                s.completed -> BalanceStatus.COMPLETED
                s.localDate in w.pausedDays -> BalanceStatus.PAUSED
                else -> BalanceStatus.OPEN
            }
            BalanceEntry(s.key, s.localDate, status, s.session, s.session, currentTargetDiffers = false)
        }.sortedWith(compareBy({ it.localDate }, { it.sessionKey }))
        return WeeklyBalance(w.start, entries, book.balance(w.planId, w.week, w.pausedDays.toSet()), w.end)
    }
}
