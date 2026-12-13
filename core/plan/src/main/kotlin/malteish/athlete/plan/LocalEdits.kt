package malteish.athlete.plan

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement

/*
 * The in-app plan editor (spec 3.4: "Vollständig in der App bearbeitbar"). Every edit is written as the operations of
 * a patch document and applied with [PlanExchange.editLocally], so it goes through the same checks as an import and
 * becomes one revertible revision. The builders here only produce operations; they store nothing.
 */

private val exchangeJson = Json {
    encodeDefaults = false
    explicitNulls = false
}

/** Exchange form of a session with its steps or sets, as in a snapshot. */
fun Session.toExchangeJson(): JsonObject = exchangeJson.encodeToJsonElement(this) as JsonObject

fun Phase.toExchangeJson(): JsonObject = exchangeJson.encodeToJsonElement(this) as JsonObject

fun Week.toExchangeJson(): JsonObject = exchangeJson.encodeToJsonElement(this) as JsonObject

fun Quota.toExchangeJson(): JsonObject = exchangeJson.encodeToJsonElement(this) as JsonObject

/** Operations of one local edit; [toString] gives the `operations` list [PlanExchange.editLocally] takes. */
class EditOperations(val operations: List<JsonObject>) {
    override fun toString(): String = JsonArray(operations).toString()
    val isEmpty: Boolean get() = operations.isEmpty()
}

sealed interface EditResult {
    data class Ok(val operations: EditOperations) : EditResult

    /** The edit is not possible as asked, e.g. a session with a fixed date. [reason] is a stable code. */
    data class Refused(val reason: String) : EditResult
}

object PlanEdits {
    const val REFUSED_FIXED_DATE = "fixed_date"
    const val REFUSED_UNKNOWN = "unknown_entity"
    const val REFUSED_KEY_TAKEN = "key_taken"

    fun set(entity: EntityKind, key: String?, field: String, value: JsonElement?): JsonObject = JsonObject(
        buildMap {
            put("op", JsonPrimitive("set"))
            put("entity", JsonPrimitive(entity.id))
            if (key != null) put("id", JsonPrimitive(key))
            put("field", JsonPrimitive(field))
            put("value", value ?: JsonNull)
        },
    )

    fun add(entity: EntityKind, value: JsonObject): JsonObject =
        JsonObject(mapOf("op" to JsonPrimitive("add"), "entity" to JsonPrimitive(entity.id), "value" to value))

    fun remove(entity: EntityKind, key: String): JsonObject =
        JsonObject(mapOf("op" to JsonPrimitive("remove"), "entity" to JsonPrimitive(entity.id), "id" to JsonPrimitive(key)))

    /** Changes one field of the plan itself (name, time zone, goals, notes). */
    fun setPlanField(field: String, value: JsonElement?): EditOperations = EditOperations(listOf(set(EntityKind.PLAN, null, field, value)))

    /**
     * Moves a session to [date]. A session with a fixed date does not move. If the date lies outside the session's
     * window, the window is widened in the same step (spec 3.5: "wer ihn in der App darüber hinaus verschiebt, ändert
     * das Fenster im selben Schritt").
     */
    fun move(state: PlanState, sessionKey: String, date: LocalDate): EditResult {
        val id = EntityId(EntityKind.SESSION, sessionKey)
        if (id !in state) return EditResult.Refused(REFUSED_UNKNOWN)
        val session = state.toSession(id)
        if (session.fixedDate) return EditResult.Refused(REFUSED_FIXED_DATE)
        return EditResult.Ok(EditOperations(moveOperations(session, date)))
    }

    private fun moveOperations(session: Session, date: LocalDate): List<JsonObject> = buildList {
        add(set(EntityKind.SESSION, session.key, "localDate", JsonPrimitive(date.toString())))
        val window = session.window
        if (window != null) {
            val earliest = minOf(LocalDate.parse(window.earliest), date)
            val latest = maxOf(LocalDate.parse(window.latest), date)
            if (earliest.toString() != window.earliest || latest.toString() != window.latest) {
                add(set(EntityKind.SESSION, session.key, "window", exchangeJson.encodeToJsonElement(DateWindow(earliest.toString(), latest.toString()))))
            }
        }
    }

    /** Swaps the dates of two sessions (spec 3.4: "tauschen"); windows widen where needed. */
    fun swap(state: PlanState, first: String, second: String): EditResult {
        val a = EntityId(EntityKind.SESSION, first)
        val b = EntityId(EntityKind.SESSION, second)
        if (a !in state || b !in state) return EditResult.Refused(REFUSED_UNKNOWN)
        val sa = state.toSession(a)
        val sb = state.toSession(b)
        if (sa.fixedDate || sb.fixedDate) return EditResult.Refused(REFUSED_FIXED_DATE)
        return EditResult.Ok(EditOperations(moveOperations(sa, LocalDate.parse(sb.localDate)) + moveOperations(sb, LocalDate.parse(sa.localDate))))
    }

    /**
     * Replaces a session with [updated], keeping its key and with it its identity: the result is the same as setting
     * each changed field. Steps and sets keep their keys where [updated] keeps them.
     */
    fun replaceSession(state: PlanState, updated: Session): EditResult {
        val id = EntityId(EntityKind.SESSION, updated.key)
        if (id !in state) return EditResult.Refused(REFUSED_UNKNOWN)
        return EditResult.Ok(EditOperations(listOf(remove(EntityKind.SESSION, updated.key), add(EntityKind.SESSION, updated.toExchangeJson()))))
    }

    fun addSession(state: PlanState, session: Session): EditResult {
        if (EntityId(EntityKind.SESSION, session.key) in state) return EditResult.Refused(REFUSED_KEY_TAKEN)
        return EditResult.Ok(EditOperations(listOf(add(EntityKind.SESSION, session.toExchangeJson()))))
    }

    fun removeSession(state: PlanState, sessionKey: String): EditResult {
        if (EntityId(EntityKind.SESSION, sessionKey) !in state) return EditResult.Refused(REFUSED_UNKNOWN)
        return EditResult.Ok(EditOperations(listOf(remove(EntityKind.SESSION, sessionKey))))
    }

    /**
     * Copies a session to [date] under a new key. Its steps and sets get new keys too, because keys are unique per
     * object type in the whole plan. A copy never keeps a fixed date or a window.
     */
    fun copySession(state: PlanState, sessionKey: String, date: LocalDate): EditResult {
        val id = EntityId(EntityKind.SESSION, sessionKey)
        if (id !in state) return EditResult.Refused(REFUSED_UNKNOWN)
        val source = state.toSession(id)
        val taken = state.entities.keys.map { it.key }.toMutableSet()
        fun fresh(key: String): String = uniqueKey(key, taken).also { taken += it }
        fun copySteps(steps: List<Step>): List<Step> = steps.map { it.copy(key = fresh(it.key), steps = copySteps(it.steps)) }
        val copy = source.copy(
            key = fresh(sessionKey),
            localDate = date.toString(),
            fixedDate = false,
            window = null,
            steps = copySteps(source.steps),
            sets = source.sets.map { it.copy(key = fresh(it.key)) },
        )
        return EditResult.Ok(EditOperations(listOf(add(EntityKind.SESSION, copy.toExchangeJson()))))
    }

    /** Adds or replaces a phase. A new phase goes to the end. */
    fun putPhase(state: PlanState, phase: Phase): EditOperations {
        val id = EntityId(EntityKind.PHASE, phase.key)
        val order = state.int(id, FIELD_ORDER) ?: state.entities.keys.count { it.kind == EntityKind.PHASE }
        val value = JsonObject(phase.toExchangeJson() + (FIELD_ORDER to JsonPrimitive(order)))
        val ops = buildList {
            if (id in state) add(remove(EntityKind.PHASE, phase.key))
            add(add(EntityKind.PHASE, value))
        }
        return EditOperations(ops)
    }

    /** Removes a phase; weeks that referred to it lose the reference. */
    fun removePhase(state: PlanState, phaseKey: String): EditResult {
        if (EntityId(EntityKind.PHASE, phaseKey) !in state) return EditResult.Refused(REFUSED_UNKNOWN)
        val ops = buildList {
            state.entities.keys.filter { it.kind == EntityKind.WEEK && state.string(it, "phase") == phaseKey }
                .forEach { add(set(EntityKind.WEEK, it.key, "phase", null)) }
            add(remove(EntityKind.PHASE, phaseKey))
        }
        return EditResult.Ok(EditOperations(ops))
    }

    fun putWeek(state: PlanState, week: Week): EditOperations {
        val id = EntityId(EntityKind.WEEK, week.key)
        return EditOperations(buildList {
            if (id in state) add(remove(EntityKind.WEEK, week.key))
            add(add(EntityKind.WEEK, week.toExchangeJson()))
        })
    }

    fun removeWeek(state: PlanState, weekKey: String): EditResult {
        if (EntityId(EntityKind.WEEK, weekKey) !in state) return EditResult.Refused(REFUSED_UNKNOWN)
        return EditResult.Ok(EditOperations(listOf(remove(EntityKind.WEEK, weekKey))))
    }

    /**
     * Adds or replaces a weekly quota, keeping its key and position; a new one goes to the end. Replacing goes through
     * the same checks as an import, so a template that no longer exists has to be cleared or replaced in the same edit.
     */
    fun putQuota(state: PlanState, quota: Quota): EditOperations {
        val id = EntityId(EntityKind.QUOTA, quota.key)
        val order = state.int(id, FIELD_ORDER) ?: state.entities.keys.count { it.kind == EntityKind.QUOTA }
        val value = JsonObject(quota.toExchangeJson() + (FIELD_ORDER to JsonPrimitive(order)))
        return EditOperations(buildList {
            if (id in state) add(remove(EntityKind.QUOTA, quota.key))
            add(add(EntityKind.QUOTA, value))
        })
    }

    fun removeQuota(state: PlanState, quotaKey: String): EditResult {
        if (EntityId(EntityKind.QUOTA, quotaKey) !in state) return EditResult.Refused(REFUSED_UNKNOWN)
        return EditResult.Ok(EditOperations(listOf(remove(EntityKind.QUOTA, quotaKey))))
    }

    /**
     * Copies a quota under a new key and [title]; the copy goes to the end. [everUsed]: every quota key the plan ever
     * had ([newQuotaKey]).
     */
    fun copyQuota(state: PlanState, quotaKey: String, title: String, everUsed: Set<String> = emptySet()): EditResult {
        val id = EntityId(EntityKind.QUOTA, quotaKey)
        if (id !in state) return EditResult.Refused(REFUSED_UNKNOWN)
        val source = state.toQuota(id)
        return EditResult.Ok(putQuota(state, source.copy(key = newQuotaKey(state, title, everUsed), title = title)))
    }

    /**
     * The key for a quota created in the app: derived from [title], and never one the plan has had before ([everUsed],
     * the keys that were ever given an internal ID), so a new quota never takes over a removed one's identity and its
     * counted workouts. An import or an undo that brings a key back means the same quota again (spec 3.5, Identität).
     */
    fun newQuotaKey(state: PlanState, title: String, everUsed: Set<String>): String =
        uniqueKey(title, everUsed + state.entities.keys.filter { it.kind == EntityKind.QUOTA }.map { it.key })

    /**
     * [operations] of a local edit, checked against the plan as it is when the edit is committed: an `add` of a quota
     * without a `remove` of the same key before it creates a new quota, and a new quota always gets a fresh identity. If
     * its key is in the plan now or was ever used ([everUsed]), it is given [newQuotaKey] of its title instead, so an
     * edit prepared before another change can never bring back a retired quota and its counts. Import and undo restore
     * keys on purpose and do not go through this. Returns the operations and the keys that were changed (old to new).
     */
    fun freshQuotaKeys(state: PlanState, operations: EditOperations, everUsed: Set<String>): Pair<EditOperations, Map<String, String>> {
        val removed = HashSet<String>()
        val renamed = linkedMapOf<String, String>()
        val taken = everUsed.toMutableSet()
        val out = operations.operations.map { op ->
            val entity = (op["entity"] as? JsonPrimitive)?.content
            val kind = (op["op"] as? JsonPrimitive)?.content
            if (entity != EntityKind.QUOTA.id) return@map op
            if (kind == "remove") (op["id"] as? JsonPrimitive)?.content?.let { removed += it }
            if (kind != "add") return@map op
            val value = op["value"] as? JsonObject ?: return@map op
            val key = (value["key"] as? JsonPrimitive)?.content ?: return@map op
            if (key in removed) return@map op
            if (key !in taken && EntityId(EntityKind.QUOTA, key) !in state) {
                taken += key
                return@map op
            }
            val title = (value["title"] as? JsonPrimitive)?.content ?: key
            val fresh = uniqueKey(title, taken + state.entities.keys.filter { it.kind == EntityKind.QUOTA }.map { it.key })
            taken += fresh
            renamed[key] = fresh
            add(EntityKind.QUOTA, JsonObject(value + ("key" to JsonPrimitive(fresh))))
        }
        return EditOperations(out) to renamed
    }

    /** A key derived from [base] that is not in [taken]: `base`, then `base-2`, `base-3`, … */
    fun uniqueKey(base: String, taken: Set<String>): String {
        val clean = keyFrom(base)
        if (clean !in taken) return clean
        return generateSequence(2) { it + 1 }.map { n -> "${clean.take(60)}-$n" }.first { it !in taken }
    }

    /** A valid key made from free text, e.g. a title: lower case, other characters become '-'. */
    fun keyFrom(text: String): String {
        val normalized = java.text.Normalizer.normalize(text.lowercase().replace("ß", "ss"), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "")
        val key = normalized.replace(Regex("[^a-z0-9._-]+"), "-").trim('-', '.', '_').take(56).trim('-', '.', '_')
        return key.ifEmpty { "item" }
    }
}

/** Sessions of a plan state, sorted by date and key. */
fun PlanState.sessions(): List<Session> =
    entities.keys.filter { it.kind == EntityKind.SESSION }.map(::toSession).sortedWith(compareBy({ it.localDate }, { it.key }))
