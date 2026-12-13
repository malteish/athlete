package malteish.athlete.plan

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/*
 * How plans are kept in a database. A revision stores its whole state in the canonical text form, so the content
 * checksum in its ID can be recomputed from the stored text after a restore (spec 3.5, Identität).
 */

/** Stored text of a plan state: the canonical form, which [planStateFromStoredJson] reads back unchanged. */
fun PlanState.toStoredJson(): String = canonicalJson()

/** Reads what [toStoredJson] wrote. Throws if the text is not a stored plan state. */
fun planStateFromStoredJson(text: String): PlanState {
    val root = Json.parseToJsonElement(text).jsonObject
    val entities = root.entries.associate { (name, fields) ->
        val kind = EntityKind.byId(name.substringBefore('/')) ?: error("unknown entity kind in '$name'")
        val key = name.substringAfter('/', "")
        require(key.isNotEmpty()) { "entity without key: '$name'" }
        EntityId(kind, key) to (fields as JsonObject).toMap()
    }
    return PlanState(entities)
}

private val targetJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}

/** Stored text of a pinned target ("Soll-Fassung"); it is read back by [targetVersionFromJson]. */
fun TargetVersion.toJson(): String = targetJson.encodeToString(TargetVersion.serializer(), this)

fun targetVersionFromJson(text: String): TargetVersion = targetJson.decodeFromString(TargetVersion.serializer(), text)

/** One commit a [SnapshotPlanRepository] received, to be written to the database in one transaction. */
data class PlanCommit(
    val revision: Revision,
    val newKeys: Map<EntityId, String>,
    val forgetDocument: String?,
)

/**
 * A [PlanRepository] over data loaded from the database. Commits are checked against the loaded head and collected
 * in [commits]; the caller writes them in one transaction while it holds the lock under which the data was loaded.
 * Completions come from the links between workouts and planned sessions, which the app keeps itself.
 */
class SnapshotPlanRepository(
    revisions: List<Revision>,
    keys: Map<Pair<String, EntityId>, String>,
    applied: Set<Pair<String, String>>,
    private val completions: List<Completion>,
    quotaLinks: List<QuotaLink> = emptyList(),
    private val linked: Set<ActivityRef> = emptySet(),
    closed: List<ClosedWeek> = emptyList(),
) : PlanRepository {
    private val quotaLinks = quotaLinks.associateBy { it.activity }.toMutableMap()
    private val closed = closed.toMutableList()
    private val revisions = revisions.groupBy { it.planId }.mapValues { (_, list) -> list.sortedBy { it.number }.toMutableList() }.toMutableMap()
    private val keys = keys.toMutableMap()
    private val applied = applied.toMutableSet()
    val commits = mutableListOf<PlanCommit>()

    override fun head(planId: String): Revision? = revisions[planId]?.lastOrNull()

    override fun revisions(planId: String): List<Revision> = revisions[planId].orEmpty().toList()

    override fun commit(revision: Revision, expectedHeadId: String?, newKeys: Map<EntityId, String>, forgetDocument: String?): Boolean {
        if (head(revision.planId)?.id != expectedHeadId) return false
        revisions.getOrPut(revision.planId) { mutableListOf() } += revision
        val added = newKeys.filterKeys { (revision.planId to it) !in keys }
        for ((entity, internalId) in added) keys[revision.planId to entity] = internalId
        forgetDocument?.let { applied.remove(revision.planId to it) }
        revision.documentIdentity?.let { applied.add(revision.planId to it) }
        commits += PlanCommit(revision, added, forgetDocument)
        return true
    }

    override fun internalId(planId: String, entity: EntityId): String? = keys[planId to entity]

    override fun isApplied(planId: String, documentIdentity: String): Boolean = (planId to documentIdentity) in applied

    override fun completions(planId: String): List<Completion> = completions.filter { it.planId == planId }

    /** Completions are links the app stores itself; the tracker's [PlanTracker.complete] is not used with this repository. */
    override fun addCompletion(completion: Completion) = throw UnsupportedOperationException("links are stored by the app")

    override fun planIds(): List<String> = revisions.keys.sorted()

    override fun quotaLinks(planId: String): List<QuotaLink> = quotaLinks.values.filter { it.target.planId == planId }

    override fun linkedActivities(): Set<ActivityRef> = linked + quotaLinks.keys

    override fun closedWeeks(planId: String): List<ClosedWeek> = closed.filter { it.planId == planId }

    /** Takes weeks and links the caller has just stored into this loaded state, so later evaluations see them. */
    fun record(weeks: List<ClosedWeek>, links: List<QuotaLink> = emptyList()) {
        for (w in weeks) {
            closed.removeAll { it.planId == w.planId && it.start == w.start }
            closed += w
        }
        for (link in links) quotaLinks[link.activity] = link
    }

    /** Every object of [planId] that was ever given an internal ID, with that ID. */
    fun keysOf(planId: String): Map<EntityId, String> = keys.filterKeys { it.first == planId }.mapKeys { it.key.second }
}
