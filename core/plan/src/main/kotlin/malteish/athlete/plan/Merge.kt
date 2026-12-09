package malteish.athlete.plan

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

enum class ChangeType { SET_FIELD, CREATE, ARCHIVE }

enum class ChangeClass {
    /** Changed on the incoming side only. Taken over unless declined. */
    PROPOSED,

    /** Changed the same way on both sides. Nothing left to do. */
    MERGED,

    /** Changed differently on both sides, or removed on one and edited on the other. The user chooses. */
    CONFLICT,

    /** The base revision is unknown, so it cannot be told who changed what. The user confirms each one. */
    UNCONFIRMED,

    /** Changed locally only. The local value stays; listed for information. */
    LOCAL_KEPT,
}

enum class Choice { INCOMING, LOCAL }

/**
 * One line of the import preview. For [ChangeType.SET_FIELD] the three values are those of
 * [field]; for CREATE and ARCHIVE they are the whole object in exchange form.
 */
data class Change(
    val id: String,
    val type: ChangeType,
    val cls: ChangeClass,
    val entity: EntityId,
    val field: String?,
    val base: JsonElement?,
    val local: JsonElement?,
    val incoming: JsonElement?,
    /** Local date of the training day this change belongs to, if any. */
    val day: String?,
    val sessionKey: String?,
    /** True if the session this change touches has been completed. */
    val completedSession: Boolean,
    val note: String? = null,
) {
    val needsDecision: Boolean get() = cls == ChangeClass.CONFLICT || cls == ChangeClass.UNCONFIRMED
}

data class DayChanges(val day: String?, val changes: List<Change>)

/** What archiving one session and creating another means for open and completed sessions. */
data class Consequence(
    val archivedSession: String,
    val createdSession: String,
    val day: String?,
    val archivedIsCompleted: Boolean,
    val message: String,
)

/** Compares base, local and incoming state field by field. */
internal fun diff(base: PlanState, local: PlanState, incoming: PlanState, completedSessions: Set<String>): List<Change> {
    val changes = mutableListOf<Change>()

    fun context(id: EntityId): Triple<String?, String?, Boolean> {
        val state = if (id in local) local else incoming
        val session = state.owningSession(id)
        val day = when {
            session != null -> state.string(session, "localDate")
            id.kind == EntityKind.WEEK -> state.string(id, "startDate")
            else -> null
        }
        return Triple(day, session?.key, session != null && session.key in completedSessions)
    }
    fun describe(state: PlanState, id: EntityId): JsonElement? = when {
        id !in state -> null
        id.kind == EntityKind.PLAN -> JsonObject(state.entities.getValue(id))
        else -> state.toEntityJson(id)
    }
    fun change(type: ChangeType, cls: ChangeClass, id: EntityId, field: String?, b: JsonElement?, l: JsonElement?, i: JsonElement?) {
        val (day, sessionKey, completed) = context(id)
        val changeId = when (type) {
            ChangeType.SET_FIELD -> "$id#$field"
            ChangeType.CREATE -> "$id+create"
            ChangeType.ARCHIVE -> "$id-archive"
        }
        changes += Change(changeId, type, cls, id, field, b, l, i, day, sessionKey, completed)
    }
    /** True if an ancestor is missing on the same side, so that ancestor's change covers this object. */
    fun covered(id: EntityId, state: PlanState, other: PlanState): Boolean {
        val parent = state.parentOf(id) ?: return false
        return parent in state && parent !in other
    }

    for (id in (local.entities.keys + incoming.entities.keys).toSortedSet()) {
        val inLocal = id in local
        val inIncoming = id in incoming
        when {
            inLocal && inIncoming -> {
                val b = base[id].orEmpty()
                val l = local.entities.getValue(id)
                val i = incoming.entities.getValue(id)
                for (field in (b.keys + l.keys + i.keys).toSortedSet()) {
                    val bv = b[field]
                    val lv = l[field]
                    val iv = i[field]
                    when {
                        iv == lv -> if (iv != bv) change(ChangeType.SET_FIELD, ChangeClass.MERGED, id, field, bv, lv, iv)
                        iv == bv -> change(ChangeType.SET_FIELD, ChangeClass.LOCAL_KEPT, id, field, bv, lv, iv)
                        lv == bv -> change(ChangeType.SET_FIELD, ChangeClass.PROPOSED, id, field, bv, lv, iv)
                        else -> change(ChangeType.SET_FIELD, ChangeClass.CONFLICT, id, field, bv, lv, iv)
                    }
                }
            }
            inIncoming -> {
                if (covered(id, incoming, local)) continue
                val cls = when {
                    id !in base -> ChangeClass.PROPOSED
                    // Removed locally. If the incoming side left it untouched, the removal stands.
                    incoming.subtree(id) == base.subtree(id) -> ChangeClass.LOCAL_KEPT
                    else -> ChangeClass.CONFLICT
                }
                change(ChangeType.CREATE, cls, id, null, describe(base, id), null, describe(incoming, id))
            }
            else -> {
                if (covered(id, local, incoming)) continue
                // Not in the base: added locally, the incoming side never knew it.
                if (id !in base) continue
                val cls = if (local.subtree(id) == base.subtree(id)) ChangeClass.PROPOSED else ChangeClass.CONFLICT
                change(ChangeType.ARCHIVE, cls, id, null, describe(base, id), describe(local, id), null)
            }
        }
    }
    return changes
}

/**
 * Finds archivals that look like the other half of a new session (typically a renamed key)
 * and spells out what accepting both would mean.
 */
internal fun consequences(changes: List<Change>, base: PlanState, local: PlanState, incoming: PlanState): List<Consequence> {
    val created = changes.filter { it.type == ChangeType.CREATE && it.entity.kind == EntityKind.SESSION && it.cls != ChangeClass.LOCAL_KEPT }
    val archived = changes.filter { it.type == ChangeType.ARCHIVE && it.entity.kind == EntityKind.SESSION }
    val result = mutableListOf<Consequence>()
    for (old in archived) {
        val dates = setOfNotNull(local.string(old.entity, "localDate"), base.string(old.entity, "localDate"))
        val title = local.string(old.entity, "title")
        val match = created.firstOrNull { incoming.string(it.entity, "localDate") in dates }
            ?: created.firstOrNull { incoming.string(it.entity, "title") == title }
            ?: continue
        val day = incoming.string(match.entity, "localDate")
        val message = if (old.completedSession) {
            "Session '${old.entity.key}' is completed and would be archived, while '${match.entity.key}' would be created as a new open " +
                "session on $day next to the completed one. If the key was renamed by mistake, cancel and import again with the " +
                "original key '${old.entity.key}'."
        } else {
            "Open session '${old.entity.key}' would be archived and replaced by the new session '${match.entity.key}' on $day. " +
                "If the key was renamed by mistake, cancel and import again with the original key '${old.entity.key}'."
        }
        result += Consequence(old.entity.key, match.entity.key, day, old.completedSession, message)
    }
    return result
}

/** Builds the state that results from the local state and the chosen changes. */
internal fun merge(local: PlanState, incoming: PlanState, changes: List<Change>, choices: Map<String, Choice>): PlanState {
    val entities = local.entities.toSortedMap()
    for (change in changes) {
        val choice = choices[change.id] ?: when (change.cls) {
            ChangeClass.PROPOSED -> Choice.INCOMING
            else -> Choice.LOCAL
        }
        if (choice != Choice.INCOMING || change.cls == ChangeClass.MERGED) continue
        when (change.type) {
            ChangeType.SET_FIELD -> {
                val fields = entities[change.entity] ?: continue
                val field = change.field!!
                entities[change.entity] = if (change.incoming == null) fields - field else fields + (field to change.incoming)
            }
            ChangeType.CREATE -> incoming.subtree(change.entity).forEach { (id, fields) -> if (id !in local) entities[id] = fields }
            ChangeType.ARCHIVE -> local.subtree(change.entity).keys.forEach { if (it !in incoming) entities.remove(it) }
        }
    }
    return PlanState(entities).normalized()
}
