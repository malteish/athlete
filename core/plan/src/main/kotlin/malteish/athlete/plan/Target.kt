package malteish.athlete.plan

import java.time.LocalDate

enum class BalanceStatus { COMPLETED, OPEN }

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

data class WeeklyBalance(val weekStart: String, val entries: List<BalanceEntry>) {
    val completed: Int get() = entries.count { it.status == BalanceStatus.COMPLETED }
    val planned: Int get() = entries.size

    /** Neutral wording, e.g. "4 of 5 planned sessions". */
    val summary: String get() = "$completed of $planned planned sessions"
}

/** Pins targets when a workout starts and scores weeks against them. */
class PlanTracker(
    private val repository: PlanRepository,
    private val catalog: () -> Catalog,
    private val clock: () -> Long = System::currentTimeMillis,
) {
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

    /** Records that the workout started against [target] was completed. A session is completed at most once. */
    fun complete(target: TargetVersion): Completion {
        repository.completions(target.planId).firstOrNull { it.sessionInternalId == target.sessionInternalId }?.let { return it }
        return Completion(target.planId, target.sessionInternalId, target, clock()).also(repository::addCompletion)
    }

    /**
     * Planned against done for the week starting at [weekStart]. Completed sessions count in the
     * week and against the target they were pinned with, whatever the plan says today; a completed
     * session never shows up as open again.
     */
    fun weeklyBalance(planId: String, weekStart: LocalDate): WeeklyBalance {
        val state = repository.head(planId)?.state ?: PlanState.EMPTY
        val days = weekStart.toString()..weekStart.plusDays(6).toString()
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
                BalanceEntry(id.key, session.localDate, BalanceStatus.OPEN, session, session, currentTargetDiffers = false)
            }
        return WeeklyBalance(weekStart.toString(), (done + open).sortedWith(compareBy({ it.localDate }, { it.sessionKey })))
    }
}
