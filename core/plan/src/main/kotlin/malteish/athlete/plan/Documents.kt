package malteish.athlete.plan

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

const val MODE_SNAPSHOT = "snapshot"
const val MODE_PATCH = "patch"
val MODES = listOf(MODE_SNAPSHOT, MODE_PATCH)
val OPERATIONS = listOf("set", "add", "remove")

/** One operation of a patch document. [index] is its position in `operations`. */
sealed interface Operation {
    val index: Int
}

/** Sets one field; a null [value] clears an optional field. */
data class SetOperation(override val index: Int, val target: EntityId, val field: String, val value: JsonElement?) : Operation

/** Adds one object together with everything nested in it. */
data class AddOperation(
    override val index: Int,
    val root: EntityId,
    val entities: Map<EntityId, Fields>,
    val paths: Map<EntityId, String>,
) : Operation

/** Removes one object together with everything nested in it. */
data class RemoveOperation(override val index: Int, val target: EntityId) : Operation

sealed interface PlanDocument {
    val planId: String

    /** Revision the author worked from; null marks an empty base (first import). */
    val baseRevision: String?

    /** Checksum of the submitted document; an applied document is recognised by it. */
    val identity: String
}

data class SnapshotDocument(
    override val planId: String,
    override val baseRevision: String?,
    override val identity: String,
    val state: PlanState,
    val paths: Map<EntityId, String>,
) : PlanDocument

data class PatchDocument(
    override val planId: String,
    override val baseRevision: String?,
    override val identity: String,
    val operations: List<Operation>,
) : PlanDocument

sealed interface ParseResult {
    data class Ok(val document: PlanDocument) : ParseResult
    data class Failed(val errors: List<PlanError>) : ParseResult
}

private val TOP_LEVEL_FIELDS = listOf("schemaVersion", "mode", "planId", "baseRevision", "plan", "operations", "catalog")

/**
 * Reads and validates a submitted document. Catalog references are checked against [catalog];
 * a `catalog` section inside the document is ignored, because the local catalog is the authority.
 */
fun parseDocument(text: String, catalog: Catalog): ParseResult {
    val root = try {
        Json.parseToJsonElement(text)
    } catch (e: Exception) {
        val detail = e.message?.lineSequence()?.firstOrNull().orEmpty()
        return ParseResult.Failed(listOf(PlanError("", ErrorCode.INVALID_JSON, "The document is not valid JSON. $detail".trim(), expected = "one JSON object")))
    }
    if (root !is JsonObject) {
        return ParseResult.Failed(listOf(PlanError("", ErrorCode.WRONG_TYPE, "The document must be a JSON object.", expected = "object")))
    }
    val errors = mutableListOf<PlanError>()

    // The version is checked first: a document of another major version is not interpreted at all.
    val version = root["schemaVersion"].orNullIfJsonNull()
    val versionNumber = (version as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    when {
        version == null -> errors += PlanError("", ErrorCode.MISSING_FIELD, "The document needs 'schemaVersion'.", expected = "schemaVersion")
        versionNumber == null -> errors += PlanError("/schemaVersion", ErrorCode.WRONG_TYPE, "Expected integer.", version, expected = "integer")
        versionNumber != PLAN_SCHEMA_VERSION -> errors += PlanError(
            "/schemaVersion", ErrorCode.UNSUPPORTED_SCHEMA_VERSION, "This version of the plan format is not supported.",
            version, expected = "schemaVersion $PLAN_SCHEMA_VERSION", allowed = listOf(PLAN_SCHEMA_VERSION.toString()),
        )
    }
    if (errors.isNotEmpty()) return ParseResult.Failed(errors)

    for (name in root.keys) {
        if (name !in TOP_LEVEL_FIELDS) {
            errors += PlanError("/${jsonPointerToken(name)}", ErrorCode.UNKNOWN_FIELD, "The document has no field '$name'.", allowed = TOP_LEVEL_FIELDS)
        }
    }
    fun string(name: String): String? {
        val value = root[name].orNullIfJsonNull()
        val content = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        when {
            value == null -> errors += PlanError("", ErrorCode.MISSING_FIELD, "The document needs '$name'.", expected = name)
            content == null -> errors += PlanError("/$name", ErrorCode.WRONG_TYPE, "Expected string.", value, expected = "string")
        }
        return content
    }
    val mode = string("mode")?.also {
        if (it !in MODES) errors += PlanError("/mode", ErrorCode.INVALID_VALUE, "Expected one of the allowed values.", JsonPrimitive(it), expected = "mode", allowed = MODES)
    }
    val planId = string("planId")?.also {
        if (!KEY_PATTERN.matches(it)) errors += PlanError("/planId", ErrorCode.INVALID_VALUE, "'$it' is not a valid plan ID.", JsonPrimitive(it), expected = KEY_EXPECTED)
    }
    val baseExpected = "the 'baseRevision' string of the export this document is based on, or null for a first import"
    val base = root["baseRevision"]
    val baseRevision = (base as? JsonPrimitive)?.takeIf { it.isString }?.content
    when {
        base == null -> errors += PlanError("", ErrorCode.MISSING_FIELD, "The document needs 'baseRevision'.", expected = "baseRevision: $baseExpected")
        base.orNullIfJsonNull() != null && baseRevision.isNullOrBlank() ->
            errors += PlanError("/baseRevision", ErrorCode.WRONG_TYPE, "Expected string or null.", base, expected = baseExpected)
    }
    val other = if (mode == MODE_SNAPSHOT) "operations" else "plan"
    if (mode in MODES && other in root) {
        errors += PlanError("/$other", ErrorCode.INVALID_COMBINATION, "A $mode document has no '$other'.", expected = if (mode == MODE_SNAPSHOT) "plan" else "operations")
    }
    val identity = sha256(canonical(root))

    var document: PlanDocument? = null
    when (mode) {
        MODE_SNAPSHOT -> {
            val plan = root["plan"].orNullIfJsonNull()
            if (plan == null) {
                errors += PlanError("", ErrorCode.MISSING_FIELD, "A snapshot document needs 'plan'.", expected = "plan")
            } else {
                val flattener = Flattener(catalog, errors)
                val flat = flattener.result(flattener.entity(EntityKind.PLAN, plan, "/plan"))
                if (errors.isEmpty()) {
                    val state = PlanState(flat.entities)
                    errors += validateState(state, catalog) { id, field ->
                        val path = flat.paths[id] ?: "/plan"
                        if (field == null || field == FIELD_PARENT || field == FIELD_ORDER) path else "$path/$field"
                    }
                    document = SnapshotDocument(planId.orEmpty(), baseRevision, identity, state, flat.paths)
                }
            }
        }
        MODE_PATCH -> {
            val operations = root["operations"].orNullIfJsonNull()
            when {
                operations == null -> errors += PlanError("", ErrorCode.MISSING_FIELD, "A patch document needs 'operations'.", expected = "operations")
                operations !is JsonArray -> errors += PlanError("/operations", ErrorCode.WRONG_TYPE, "'operations' must be a list.", operations, expected = "array")
                else -> {
                    val parsed = operations.mapIndexedNotNull { index, element -> parseOperation(index, element, catalog, errors) }
                    document = PatchDocument(planId.orEmpty(), baseRevision, identity, parsed)
                }
            }
        }
    }
    return if (errors.isEmpty() && document != null) ParseResult.Ok(document) else ParseResult.Failed(errors)
}

private fun parseOperation(index: Int, element: JsonElement, catalog: Catalog, errors: MutableList<PlanError>): Operation? {
    val path = "/operations/$index"
    if (element !is JsonObject) {
        errors += PlanError(path, ErrorCode.WRONG_TYPE, "An operation must be an object.", element, expected = "object")
        return null
    }
    val before = errors.size
    fun string(name: String, allowed: List<String>? = null, required: Boolean = true): String? {
        val value = element[name].orNullIfJsonNull()
        val content = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        when {
            value == null -> if (required) errors += PlanError(path, ErrorCode.MISSING_FIELD, "The operation needs '$name'.", expected = name, allowed = allowed)
            content == null -> errors += PlanError("$path/$name", ErrorCode.WRONG_TYPE, "Expected string.", value, expected = "string")
            allowed != null && content !in allowed ->
                errors += PlanError("$path/$name", ErrorCode.INVALID_VALUE, "Expected one of the allowed values.", value, expected = name, allowed = allowed)
            else -> return content
        }
        return null
    }
    val op = string("op", OPERATIONS)
    val kinds = EntityKind.entries.filter { op == "set" || it != EntityKind.PLAN }
    val kind = string("entity", kinds.map { it.id })?.let(EntityKind::byId)
    if (op == null || kind == null) return null

    val allowedKeys = when (op) {
        "set" -> listOf("op", "entity", "id", "field", "value")
        "add" -> listOf("op", "entity", "value")
        else -> listOf("op", "entity", "id")
    }
    for (name in element.keys) {
        if (name !in allowedKeys) {
            errors += PlanError("$path/${jsonPointerToken(name)}", ErrorCode.UNKNOWN_FIELD, "A '$op' operation has no field '$name'.", allowed = allowedKeys)
        }
    }
    fun target(): EntityId? {
        if (kind == EntityKind.PLAN) return EntityId.PLAN
        val key = string("id") ?: return null
        if (!KEY_PATTERN.matches(key)) {
            errors += PlanError("$path/id", ErrorCode.INVALID_VALUE, "'$key' is not a valid key.", JsonPrimitive(key), expected = KEY_EXPECTED)
            return null
        }
        return EntityId(kind, key)
    }
    return when (op) {
        "set" -> {
            val target = target()
            val specs = FIELDS.getValue(kind)
            val field = string("field", specs.keys.toList())
            if ("value" !in element) errors += PlanError(path, ErrorCode.MISSING_FIELD, "A 'set' operation needs 'value' (null clears a field).", expected = "value")
            val raw = element["value"].orNullIfJsonNull()
            val spec = field?.let(specs::get)
            var value: JsonElement? = null
            if (spec != null) {
                if (raw == null) {
                    if (spec.required) errors += PlanError("$path/value", ErrorCode.MISSING_FIELD, "'$field' is required and cannot be cleared.", expected = field)
                } else {
                    // A null result without an error is a valid empty value (false, empty list) and clears the field.
                    value = checkValue(spec, raw, "$path/value", catalog, errors)
                }
            }
            if (errors.size > before || target == null || field == null) null else SetOperation(index, target, field, value)
        }
        "add" -> {
            val value = element["value"].orNullIfJsonNull()
            if (value == null) {
                errors += PlanError(path, ErrorCode.MISSING_FIELD, "An 'add' operation needs 'value'.", expected = "value: the complete new ${kind.id}")
                return null
            }
            val flattener = Flattener(catalog, errors)
            val root = flattener.entity(kind, value, "$path/value", explicitPlacement = true)
            val flat = flattener.result(root)
            if (errors.size > before || root == null) null else AddOperation(index, root, flat.entities, flat.paths)
        }
        else -> {
            val target = target()
            if (errors.size > before || target == null) null else RemoveOperation(index, target)
        }
    }
}

class PatchResult(val state: PlanState, val errors: List<PlanError>, val pointer: Pointer)

/**
 * Applies patch operations to a plan state and validates the result.
 * Error paths point at the operation that caused the problem.
 */
fun applyOperations(base: PlanState, operations: List<Operation>, catalog: Catalog): PatchResult {
    val entities = base.entities.toSortedMap()
    val errors = mutableListOf<PlanError>()
    val objectPaths = hashMapOf<EntityId, String>()
    val fieldPaths = hashMapOf<Pair<EntityId, String>, String>()
    val operationPaths = hashMapOf<EntityId, String>()
    fun current() = PlanState(entities)
    fun known(kind: EntityKind, written: String) = suggest(written, entities.keys.filter { it.kind == kind }.map { it.key })

    for (operation in operations) {
        val path = "/operations/${operation.index}"
        when (operation) {
            is SetOperation -> {
                val fields = entities[operation.target]
                if (fields == null) {
                    errors += unknownEntity(operation.target, path, known(operation.target.kind, operation.target.key))
                    continue
                }
                entities[operation.target] = if (operation.value == null) fields - operation.field else fields + (operation.field to operation.value)
                fieldPaths[operation.target to operation.field] = "$path/value"
                operationPaths[operation.target] = path
            }
            is AddOperation -> {
                val existing = operation.entities.keys.filter { it in entities }
                for (id in existing) {
                    errors += PlanError(
                        "${operation.paths.getValue(id)}/key", ErrorCode.DUPLICATE_ID,
                        "The plan already has a ${id.kind.id} with the key '${id.key}'. Use a 'set' operation to change it.",
                        JsonPrimitive(id.key), expected = "a key that is not used by another ${id.kind.id} of the plan",
                    )
                }
                if (existing.isNotEmpty()) continue
                // `order` is the position to insert at: siblings at or after it move back by one.
                val root = operation.root
                val rootFields = operation.entities.getValue(root)
                val order = (rootFields[FIELD_ORDER] as? JsonPrimitive)?.intOrNull
                if (order != null) {
                    val state = current()
                    val parent = rootFields[FIELD_PARENT]
                    for ((id, fields) in entities.toMap()) {
                        val siblingOrder = state.int(id, FIELD_ORDER) ?: continue
                        if (id.kind == root.kind && fields[FIELD_PARENT] == parent && siblingOrder >= order) {
                            entities[id] = fields + (FIELD_ORDER to JsonPrimitive(siblingOrder + 1))
                        }
                    }
                }
                entities.putAll(operation.entities)
                objectPaths.putAll(operation.paths)
            }
            is RemoveOperation -> {
                if (operation.target !in entities) {
                    errors += unknownEntity(operation.target, path, known(operation.target.kind, operation.target.key))
                    continue
                }
                val state = current()
                state.parentOf(operation.target)?.let { operationPaths[it] = path }
                state.subtree(operation.target).keys.forEach(entities::remove)
            }
        }
    }
    val pointer: Pointer = { id, field ->
        val objectPath = objectPaths[id]
        when {
            field != null && (id to field) in fieldPaths -> fieldPaths.getValue(id to field)
            objectPath != null -> if (field == null) objectPath else "$objectPath/$field"
            else -> operationPaths[id] ?: "/operations"
        }
    }
    val state = PlanState(entities).normalized()
    if (errors.isEmpty()) errors += validateState(state, catalog, pointer)
    return PatchResult(state, errors, pointer)
}

private fun unknownEntity(target: EntityId, path: String, allowed: List<String>) = PlanError(
    if (target.kind == EntityKind.PLAN) "$path/entity" else "$path/id", ErrorCode.UNKNOWN_ENTITY,
    "The plan has no ${target.kind.id} with the key '${target.key}'. A new key is always a new object; create it with an 'add' operation.",
    JsonPrimitive(target.key), expected = "key of an existing ${target.kind.id}", allowed = allowed,
)

private val catalogJson = Json { ignoreUnknownKeys = true }

/** Reads the catalog section of an exported document. */
fun catalogFromJson(element: JsonElement): Catalog = catalogJson.decodeFromJsonElement(element)

/** The catalog excerpt written into an export: every reference a plan may use, with its units. */
fun Catalog.toJson(): JsonObject = JsonObject(
    mapOf(
        "exercises" to JsonArray(exercises.map { exercise ->
            val rule = PROFILE_RULES.getValue(exercise.profile)
            JsonObject(
                mapOf(
                    "ref" to JsonPrimitive(exercise.ref),
                    "name" to JsonPrimitive(exercise.name),
                    "profile" to JsonPrimitive(exercise.profile.name.lowercase()),
                    "requires" to JsonArray(rule.required.map(::JsonPrimitive)),
                    "loadUnits" to JsonArray(rule.loadUnits.map(::JsonPrimitive)),
                ),
            )
        }),
        "abilities" to JsonArray(abilities.map { JsonObject(mapOf("ref" to JsonPrimitive(it.ref), "name" to JsonPrimitive(it.name))) }),
        "goals" to JsonArray(goals.map { JsonObject(mapOf("ref" to JsonPrimitive(it.ref), "title" to JsonPrimitive(it.title))) }),
    ) + (
        // Added with weekly quotas; left out when empty so exports of installations without templates stay unchanged.
        if (strengthTemplates.isEmpty()) emptyMap()
        else mapOf("strengthTemplates" to JsonArray(strengthTemplates.map { JsonObject(mapOf("id" to JsonPrimitive(it.id), "name" to JsonPrimitive(it.name))) }))
    ),
)
