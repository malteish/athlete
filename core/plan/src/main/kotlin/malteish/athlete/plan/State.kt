package malteish.athlete.plan

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** Identity of one addressable object inside a plan: its type and its stable key. */
data class EntityId(val kind: EntityKind, val key: String) : Comparable<EntityId> {
    override fun compareTo(other: EntityId): Int =
        compareValuesBy(this, other, { it.kind.ordinal }, { it.key })

    override fun toString(): String = "${kind.id}/$key"

    companion object {
        /** The plan itself is a single object with a fixed key. */
        val PLAN = EntityId(EntityKind.PLAN, "plan")

        fun parseParent(text: String): EntityId? {
            val kind = EntityKind.byId(text.substringBefore(':')) ?: return null
            return EntityId(kind, text.substringAfter(':'))
        }
    }
}

typealias Fields = Map<String, JsonElement>

/**
 * A plan as a flat set of objects with fields. This is the form in which plans are compared,
 * merged, patched and hashed. Nesting is expressed through the `parent` and `order` fields.
 */
data class PlanState(val entities: Map<EntityId, Fields>) {
    operator fun get(id: EntityId): Fields? = entities[id]

    operator fun contains(id: EntityId): Boolean = id in entities

    fun parentOf(id: EntityId): EntityId? =
        (entities[id]?.get(FIELD_PARENT) as? JsonPrimitive)?.takeIf { it.isString }?.let { EntityId.parseParent(it.content) }

    fun children(id: EntityId): List<EntityId> =
        entities.keys.filter { parentOf(it) == id }.sortedWith(siblingOrder())

    /** The object and everything nested below it. */
    fun subtree(id: EntityId): Map<EntityId, Fields> {
        val result = sortedMapOf<EntityId, Fields>()
        val pending = ArrayDeque(listOf(id))
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            val fields = entities[current] ?: continue
            if (result.put(current, fields) == null) pending.addAll(entities.keys.filter { parentOf(it) == current })
        }
        return result
    }

    /** The session an object belongs to, if any. */
    fun owningSession(id: EntityId): EntityId? {
        var current = id
        repeat(entities.size + 1) {
            if (current.kind == EntityKind.SESSION) return current
            current = parentOf(current) ?: return null
        }
        return null
    }

    fun string(id: EntityId, field: String): String? =
        (entities[id]?.get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun int(id: EntityId, field: String): Int? = (entities[id]?.get(field) as? JsonPrimitive)?.intOrNull

    fun siblingOrder(): Comparator<EntityId> = compareBy<EntityId>({ int(it, FIELD_ORDER) ?: Int.MAX_VALUE }, { it.key })

    /** Renumbers `order` among siblings to 0..n-1 so that equal plans have equal states. */
    fun normalized(): PlanState {
        val result = entities.toSortedMap()
        val groups = entities.keys
            .filter { FIELD_ORDER in FIELDS.getValue(it.kind) }
            .groupBy { if (it.kind == EntityKind.PHASE) "phases" else "${it.kind.id}@${parentOf(it)}" }
        for (siblings in groups.values) {
            siblings.sortedWith(siblingOrder()).forEachIndexed { index, id ->
                result[id] = result.getValue(id) + (FIELD_ORDER to JsonPrimitive(index))
            }
        }
        return PlanState(result)
    }

    /** Stable text form: objects and fields sorted. Equal plans produce equal text. */
    fun canonicalJson(): String =
        canonical(JsonObject(entities.toSortedMap().entries.associate { (id, fields) -> id.toString() to JsonObject(fields) }))

    fun contentHash(): String = sha256(canonicalJson())

    companion object {
        val EMPTY = PlanState(emptyMap())
    }
}

fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

/** JSON text with object keys sorted, independent of the order in which they were written. */
fun canonical(element: JsonElement): String = sortKeys(element).toString()

private fun sortKeys(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.entries.sortedBy { it.key }.associate { it.key to sortKeys(it.value) })
    is JsonArray -> JsonArray(element.map(::sortKeys))
    else -> element
}

/** Whole numbers are written without a fraction so that 60 and 60.0 compare equal. */
internal fun canonicalNumber(primitive: JsonPrimitive): JsonPrimitive {
    val value = primitive.doubleOrNull ?: return primitive
    return if (value == Math.floor(value) && Math.abs(value) < 1e15) JsonPrimitive(value.toLong()) else JsonPrimitive(value)
}

internal fun jsonPointerToken(token: String): String = token.replace("~", "~0").replace("/", "~1")

private val planJson = Json { ignoreUnknownKeys = false }

/** Nested exchange form of one object with everything below it. */
fun PlanState.toEntityJson(id: EntityId): JsonObject {
    val fields = entities.getValue(id)
    val out = linkedMapOf<String, JsonElement>()
    if (id.kind != EntityKind.PLAN) out["key"] = JsonPrimitive(id.key)
    for (name in FIELDS.getValue(id.kind).keys) {
        if (name == FIELD_PARENT || name == FIELD_ORDER) continue
        fields[name]?.let { out[name] = it }
    }
    for (childKind in CHILD_KINDS[id.kind].orEmpty()) {
        val members = when {
            id.kind == EntityKind.PLAN -> entities.keys.filter { it.kind == childKind }.sortedWith(topLevelOrder(childKind))
            else -> children(id).filter { it.kind == childKind }
        }
        // Quotas were added to format v1 later: an empty list is left out so that plans without
        // quotas stay byte-identical (same revision ids) and readable by older app versions.
        val optional = childKind == EntityKind.QUOTA || id.kind != EntityKind.PLAN
        if (members.isNotEmpty() || !optional) out[childKind.collection!!] = JsonArray(members.map(::toEntityJson))
    }
    return JsonObject(out)
}

/** Rebuilds the nested exchange form of a plan from its flat state. */
fun PlanState.toPlanJson(): JsonObject = toEntityJson(EntityId.PLAN)

private fun PlanState.topLevelOrder(kind: EntityKind): Comparator<EntityId> = when (kind) {
    EntityKind.PHASE -> siblingOrder()
    EntityKind.WEEK -> compareBy({ string(it, "startDate") }, { it.key })
    EntityKind.QUOTA -> siblingOrder()
    else -> compareBy({ string(it, "localDate") }, { it.key })
}

/** Typed view of a valid plan state. */
fun PlanState.toPlan(): Plan = planJson.decodeFromJsonElement(toPlanJson())

/** Typed view of one session with its steps or set specifications. */
fun PlanState.toSession(id: EntityId): Session = planJson.decodeFromJsonElement(toEntityJson(id))

/** Typed view of one quota. */
fun PlanState.toQuota(id: EntityId): Quota = planJson.decodeFromJsonElement(toEntityJson(id))

/** Quotas of a plan state in their order. */
fun PlanState.quotas(): List<Quota> =
    entities.keys.filter { it.kind == EntityKind.QUOTA }.sortedWith(siblingOrder()).map(::toQuota)

internal fun JsonElement?.orNullIfJsonNull(): JsonElement? = if (this is JsonNull) null else this
