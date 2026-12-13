package malteish.athlete.plan

enum class RevisionSource { LOCAL, IMPORT, REVERT }

/**
 * One stored state of a plan. The [id] contains a checksum of the content, so the same state
 * is recognised after a restore or on a second installation.
 */
data class Revision(
    val id: String,
    val number: Int,
    val planId: String,
    val parentId: String?,
    val state: PlanState,
    val source: RevisionSource,
    /** Identity of the imported document, for revisions created by an import. */
    val documentIdentity: String?,
    val createdAtUtcMs: Long,
) {
    companion object {
        fun idFor(number: Int, state: PlanState): String = "r$number-${state.contentHash().take(12)}"
    }
}

/** Storage the plan exchange needs. The app implements it on its database. */
interface PlanRepository {
    fun head(planId: String): Revision?

    /** All revisions of a plan, oldest first. */
    fun revisions(planId: String): List<Revision>

    /**
     * Stores [revision] as the new head if the head is still [expectedHeadId]. Together with it,
     * and in the same transaction, stores internal IDs for new keys, remembers the identity of
     * the imported document and forgets [forgetDocument]. Returns false and changes nothing if
     * the head has moved.
     */
    fun commit(revision: Revision, expectedHeadId: String?, newKeys: Map<EntityId, String>, forgetDocument: String? = null): Boolean

    /** The internal ID a key was mapped to when it was first seen in this plan. */
    fun internalId(planId: String, entity: EntityId): String?

    fun isApplied(planId: String, documentIdentity: String): Boolean

    fun completions(planId: String): List<Completion>

    fun addCompletion(completion: Completion)

    /** IDs of the plans that have at least one revision. */
    fun planIds(): List<String>

    /** Links in force between workouts and quotas of [planId] (see Quotas.kt). */
    fun quotaLinks(planId: String): List<QuotaLink> = emptyList()

    /** Every workout with a link row to a dated session or a quota, in force or revoked: never counted automatically. */
    fun linkedActivities(): Set<ActivityRef> = emptySet()

    /** The finished weeks of [planId] that were stored (Quotas.kt). */
    fun closedWeeks(planId: String): List<ClosedWeek> = emptyList()
}

/** Every quota key [planId] ever had (each was given an internal ID once); see [PlanEdits.newQuotaKey]. */
fun PlanRepository.quotaKeys(planId: String): Set<String> =
    revisions(planId).flatMap { r -> r.state.entities.keys.filter { it.kind == EntityKind.QUOTA }.map { it.key } }.toSet()

class InMemoryPlanRepository : PlanRepository {
    private val revisions = hashMapOf<String, MutableList<Revision>>()
    private val keys = hashMapOf<Pair<String, EntityId>, String>()
    private val applied = hashSetOf<Pair<String, String>>()
    private val completions = mutableListOf<Completion>()
    private val quotaLinks = linkedMapOf<ActivityRef, QuotaLink>()
    private val linked = hashSetOf<ActivityRef>()
    private val sessionLinks = hashMapOf<ActivityRef, Completion>()
    private val closed = mutableListOf<ClosedWeek>()

    override fun head(planId: String): Revision? = revisions[planId]?.lastOrNull()

    override fun revisions(planId: String): List<Revision> = revisions[planId].orEmpty().toList()

    @Synchronized
    override fun commit(revision: Revision, expectedHeadId: String?, newKeys: Map<EntityId, String>, forgetDocument: String?): Boolean {
        if (head(revision.planId)?.id != expectedHeadId) return false
        revisions.getOrPut(revision.planId) { mutableListOf() } += revision
        for ((entity, internalId) in newKeys) keys.putIfAbsent(revision.planId to entity, internalId)
        forgetDocument?.let { applied.remove(revision.planId to it) }
        revision.documentIdentity?.let { applied.add(revision.planId to it) }
        return true
    }

    override fun internalId(planId: String, entity: EntityId): String? = keys[planId to entity]

    override fun isApplied(planId: String, documentIdentity: String): Boolean = (planId to documentIdentity) in applied

    override fun completions(planId: String): List<Completion> = (completions + sessionLinks.values).filter { it.planId == planId }

    override fun addCompletion(completion: Completion) {
        completions += completion
    }

    override fun planIds(): List<String> = revisions.keys.sorted()

    override fun quotaLinks(planId: String): List<QuotaLink> = quotaLinks.values.filter { it.target.planId == planId }

    override fun linkedActivities(): Set<ActivityRef> = linked.toSet()

    override fun closedWeeks(planId: String): List<ClosedWeek> = closed.filter { it.planId == planId }

    /** Makes [link] the link in force of its workout, as the app's link table does. */
    fun linkQuota(link: QuotaLink) {
        unlink(link.activity)
        quotaLinks[link.activity] = link
        linked += link.activity
    }

    /** Links [activity] to the dated session of [target], as the app's link table does; replaces the link in force. */
    fun linkSession(activity: ActivityRef, target: TargetVersion, utcMs: Long) {
        unlink(activity)
        sessionLinks[activity] = Completion(target.planId, target.sessionInternalId, target, utcMs, activity)
        linked += activity
    }

    /** Revokes the link in force of [activity]; it keeps a (revoked) row. */
    fun unlink(activity: ActivityRef) {
        quotaLinks.remove(activity)
        sessionLinks.remove(activity)
    }

    /** Deletes [activity] with its link rows, as deleting a workout does. */
    fun deleteActivity(activity: ActivityRef) {
        unlink(activity)
        linked -= activity
    }

    /** Stores [weeks], replacing a stored week with the same plan and start, as the app's `plan_week` table does. */
    fun storeWeeks(weeks: List<ClosedWeek>) {
        for (w in weeks) {
            closed.removeAll { it.planId == w.planId && it.start == w.start }
            closed += w
        }
    }

    /** Deletes the stored weeks of [planId], as deleting the plan does. */
    fun deleteWeeks(planId: String) {
        closed.removeAll { it.planId == planId }
    }
}
