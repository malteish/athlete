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
}

class InMemoryPlanRepository : PlanRepository {
    private val revisions = hashMapOf<String, MutableList<Revision>>()
    private val keys = hashMapOf<Pair<String, EntityId>, String>()
    private val applied = hashSetOf<Pair<String, String>>()
    private val completions = mutableListOf<Completion>()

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

    override fun completions(planId: String): List<Completion> = completions.filter { it.planId == planId }

    override fun addCompletion(completion: Completion) {
        completions += completion
    }
}
