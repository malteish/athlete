package malteish.athlete.plan

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** Stable error codes. They are part of the exchange format. */
object ErrorCode {
    const val INVALID_JSON = "invalid_json"
    const val UNSUPPORTED_SCHEMA_VERSION = "unsupported_schema_version"
    const val MISSING_FIELD = "missing_field"
    const val UNKNOWN_FIELD = "unknown_field"
    const val WRONG_TYPE = "wrong_type"
    const val INVALID_VALUE = "invalid_value"
    const val UNKNOWN_REFERENCE = "unknown_reference"
    const val UNKNOWN_ENTITY = "unknown_entity"
    const val DUPLICATE_ID = "duplicate_id"
    const val WRONG_UNIT = "wrong_unit"
    const val INVALID_COMBINATION = "invalid_combination"
    const val IMPOSSIBLE_WINDOW = "impossible_window"
    const val CYCLE = "cycle"
    const val NESTING_TOO_DEEP = "nesting_too_deep"

    val ALL = listOf(
        INVALID_JSON, UNSUPPORTED_SCHEMA_VERSION, MISSING_FIELD, UNKNOWN_FIELD, WRONG_TYPE, INVALID_VALUE,
        UNKNOWN_REFERENCE, UNKNOWN_ENTITY, DUPLICATE_ID, WRONG_UNIT, INVALID_COMBINATION, IMPOSSIBLE_WINDOW,
        CYCLE, NESTING_TOO_DEEP,
    )
}

/**
 * A validation error as data. [path] is a JSON Pointer into the document that was submitted;
 * [expected] and [allowed] say what would be accepted there.
 */
@Serializable
data class PlanError(
    val path: String,
    val code: String,
    val message: String,
    val value: JsonElement? = null,
    val expected: String? = null,
    val allowed: List<String>? = null,
)

/** Maps an object (and optionally one of its fields) to a pointer into the submitted document. */
typealias Pointer = (EntityId, String?) -> String

/** Result of reading one nested object: the flat entities it contains and where each came from. */
class Flattened(
    val entities: Map<EntityId, Fields>,
    val paths: Map<EntityId, String>,
    val root: EntityId?,
)

/**
 * Turns the nested exchange form into flat entities while checking every field.
 * Field checks need no plan state; checks across objects happen in [validateState].
 */
class Flattener(private val catalog: Catalog, private val errors: MutableList<PlanError>) {
    private val entities = sortedMapOf<EntityId, Fields>()
    private val paths = hashMapOf<EntityId, String>()

    fun result(root: EntityId?) = Flattened(entities.toSortedMap(), paths.toMap(), root)

    /**
     * Reads one object. [parent] and [order] are implied by nesting; with [explicitPlacement]
     * (a patch `add` value) they are read from the object itself.
     */
    fun entity(
        kind: EntityKind,
        element: JsonElement,
        path: String,
        parent: EntityId? = null,
        order: Int? = null,
        explicitPlacement: Boolean = false,
    ): EntityId? {
        if (element !is JsonObject) {
            errors += PlanError(path, ErrorCode.WRONG_TYPE, "A ${kind.id} must be an object.", element, expected = "object")
            return null
        }
        val id = if (kind == EntityKind.PLAN) EntityId.PLAN else readKey(element["key"], "$path/key")?.let { EntityId(kind, it) }
        val specs = FIELDS.getValue(kind)
        val childKinds = CHILD_KINDS[kind].orEmpty().associateBy { it.collection!! }
        val fields = sortedMapOf<String, JsonElement>()
        if (!explicitPlacement) {
            parent?.let { fields[FIELD_PARENT] = JsonPrimitive("${it.kind.id}:${it.key}") }
            if (FIELD_ORDER in specs) order?.let { fields[FIELD_ORDER] = JsonPrimitive(it) }
        }
        for ((name, raw) in element) {
            val fieldPath = "$path/${jsonPointerToken(name)}"
            val value = raw.orNullIfJsonNull()
            when {
                name == "key" && kind != EntityKind.PLAN -> Unit
                name in childKinds -> Unit
                name !in specs || (!explicitPlacement && (name == FIELD_PARENT || name == FIELD_ORDER)) ->
                    errors += PlanError(
                        fieldPath, ErrorCode.UNKNOWN_FIELD, "A ${kind.id} has no field '$name'.",
                        allowed = (specs.keys.filter { explicitPlacement || (it != FIELD_PARENT && it != FIELD_ORDER) } + childKinds.keys).toList(),
                    )
                value == null -> Unit
                else -> checkValue(specs.getValue(name), value, fieldPath, catalog, errors)?.let { fields[name] = it }
            }
        }
        for ((name, spec) in specs) {
            if (spec.required && name !in fields && name !in element) {
                errors += PlanError(path, ErrorCode.MISSING_FIELD, "A ${kind.id} needs the field '$name'.", expected = name)
            }
        }
        if (id == null) return null
        if (id in entities) {
            errors += PlanError(
                "$path/key", ErrorCode.DUPLICATE_ID, "The key '${id.key}' is used by more than one ${kind.id}.",
                JsonPrimitive(id.key), expected = "a key that is unique among all ${kind.id} objects of the plan",
            )
            return null
        }
        entities[id] = fields
        paths[id] = path
        for ((collection, childKind) in childKinds) {
            val members = element[collection].orNullIfJsonNull() ?: continue
            val membersPath = "$path/$collection"
            if (members !is JsonArray) {
                errors += PlanError(membersPath, ErrorCode.WRONG_TYPE, "'$collection' must be a list.", members, expected = "array")
                continue
            }
            members.forEachIndexed { index, member ->
                val childParent = if (kind == EntityKind.PLAN) null else id
                entity(childKind, member, "$membersPath/$index", childParent, index)
            }
        }
        return id
    }

    private fun readKey(element: JsonElement?, path: String): String? {
        val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (text == null) {
            val code = if (element == null) ErrorCode.MISSING_FIELD else ErrorCode.WRONG_TYPE
            errors += PlanError(path, code, "Every object needs a 'key'.", element, expected = KEY_EXPECTED)
            return null
        }
        if (!KEY_PATTERN.matches(text)) {
            errors += PlanError(path, ErrorCode.INVALID_VALUE, "'$text' is not a valid key.", element, expected = KEY_EXPECTED)
            return null
        }
        return text
    }
}

const val KEY_EXPECTED = "string of 1-64 characters: lower-case letters, digits, '.', '_' or '-', starting with a letter or digit"
private const val REF_EXPECTED = "catalog reference written as namespace:id"

/** Checks one field value. Returns the normalised value, or null if it is invalid. */
fun checkValue(spec: FieldSpec, value: JsonElement, path: String, catalog: Catalog, errors: MutableList<PlanError>): JsonElement? {
    fun wrongType(expected: String): JsonElement? {
        errors += PlanError(path, ErrorCode.WRONG_TYPE, "Expected $expected.", value, expected = expected)
        return null
    }
    fun invalid(expected: String, allowed: List<String>? = null): JsonElement? {
        errors += PlanError(path, ErrorCode.INVALID_VALUE, "Expected $expected.", value, expected = expected, allowed = allowed)
        return null
    }
    fun text(): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.content

    return when (spec.type) {
        FieldType.STRING, FieldType.TEXT -> {
            val max = if (spec.type == FieldType.STRING) 200 else 4000
            val content = text() ?: return wrongType("string")
            if (content.isBlank() || content.length > max) invalid("non-empty string of at most $max characters") else value
        }
        FieldType.INT -> {
            val number = (value as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return wrongType("integer")
            if (number < spec.min || number > spec.max) invalid("integer between ${spec.min} and ${spec.max}") else JsonPrimitive(number)
        }
        FieldType.BOOL -> {
            val flag = (value as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return wrongType("boolean")
            // Absent and false mean the same; store only true so that both compare equal.
            if (flag) JsonPrimitive(true) else null
        }
        FieldType.DATE -> {
            val content = text() ?: return wrongType("string")
            if (parseDate(content) == null) invalid("date written as YYYY-MM-DD") else value
        }
        FieldType.ZONE -> {
            val content = text() ?: return wrongType("string")
            if (runCatching { ZoneId.of(content) }.isFailure || '/' !in content) invalid("IANA time zone such as Europe/Berlin") else value
        }
        FieldType.ENUM -> {
            val content = text() ?: return wrongType("string")
            if (content !in spec.values) invalid("one of the allowed values", spec.values) else value
        }
        FieldType.REF -> checkRef(spec.target!!, value, path, catalog, errors)
        FieldType.REF_LIST -> {
            if (value !is JsonArray) return wrongType("array of catalog references")
            val items = value.mapIndexed { index, item -> checkRef(spec.target!!, item, "$path/$index", catalog, errors) }
            if (items.any { it == null }) return null
            if (items.toSet().size != items.size) return invalid("list without duplicates")
            if (items.isEmpty()) null else JsonArray(items.filterNotNull())
        }
        FieldType.LOAD -> {
            if (value !is JsonObject) return wrongType("object with 'value' and 'unit'")
            val amount = (value["value"] as? JsonPrimitive)?.takeIf { !it.isString && it.doubleOrNull != null }
            val unit = (value["unit"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            when {
                amount == null || unit == null || value.keys != setOf("value", "unit") ->
                    wrongType("object with exactly a numeric 'value' and a string 'unit'")
                unit !in LOAD_UNITS -> {
                    errors += PlanError(
                        "$path/unit", ErrorCode.WRONG_UNIT, "'$unit' is not a unit a load can have.",
                        JsonPrimitive(unit), expected = "unit of the load", allowed = LOAD_UNITS,
                    )
                    null
                }
                else -> JsonObject(mapOf("value" to canonicalNumber(amount), "unit" to JsonPrimitive(unit)))
            }
        }
        FieldType.TARGETS -> {
            if (value !is JsonObject) return wrongType("object mapping target names to numbers")
            val out = sortedMapOf<String, JsonElement>()
            for ((name, item) in value) {
                val amount = (item as? JsonPrimitive)?.takeIf { !it.isString && (it.doubleOrNull ?: -1.0) >= 0.0 }
                if (amount == null) {
                    errors += PlanError(
                        "$path/${jsonPointerToken(name)}", ErrorCode.WRONG_TYPE, "A weekly target must be a number.",
                        item, expected = "number of at least 0",
                    )
                    return null
                }
                out[name] = canonicalNumber(amount)
            }
            if (out.isEmpty()) null else JsonObject(out)
        }
        FieldType.CRITERIA -> {
            if (value !is JsonArray) return wrongType("array of criteria")
            val keys = hashSetOf<String>()
            val out = value.mapIndexed { index, item ->
                val obj = item as? JsonObject
                val key = (obj?.get("key") as? JsonPrimitive)?.takeIf { it.isString }?.content
                val label = (obj?.get("text") as? JsonPrimitive)?.takeIf { it.isString }?.content
                val rule = obj?.get("rule")
                if (rule != null) {
                    val fields = rule as? JsonObject
                    fun field(name: String) = fields?.get(name) as? JsonPrimitive
                    val benchmark = field("benchmarkId")?.takeIf { it.isString }?.content
                    val version = field("version")?.takeUnless { it.isString }?.intOrNull
                    val atLeast = field("atLeast")?.takeUnless { it.isString }?.booleanOrNull
                    val target = field("target")?.takeUnless { it.isString }?.doubleOrNull
                    if (fields?.size != 4 || benchmark == null || !KEY_PATTERN.matches(benchmark) ||
                        version == null || version < 1 || atLeast == null || target == null || !target.isFinite() ||
                        "done" in obj
                    ) {
                        errors += PlanError(
                            "$path/$index/rule", ErrorCode.INVALID_VALUE, "Invalid automatic benchmark criterion.",
                            rule, expected = "benchmarkId, positive version, boolean atLeast and finite target, without done",
                        )
                        return null
                    }
                }
                val done = obj?.get("done").orNullIfJsonNull()
                val doneFlag = (done as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                if (obj == null || key == null || !KEY_PATTERN.matches(key) || label.isNullOrBlank() ||
                    (done != null && doneFlag == null) || !setOf("key", "text", "done", "rule").containsAll(obj.keys) || !keys.add(key)
                ) {
                    errors += PlanError(
                        "$path/$index", ErrorCode.INVALID_VALUE, "A criterion needs a unique 'key', a 'text' and optionally 'done'.",
                        item, expected = "object {\"key\": string, \"text\": string, \"done\": boolean}",
                    )
                    return null
                }
                JsonObject(buildMap {
                    put("key", JsonPrimitive(key))
                    put("text", JsonPrimitive(label))
                    if (rule != null) put("rule", rule)
                    if (doneFlag == true) put("done", JsonPrimitive(true))
                })
            }
            if (out.isEmpty()) null else JsonArray(out)
        }
        FieldType.WINDOW -> {
            if (value !is JsonObject) return wrongType("object with 'earliest' and 'latest'")
            val earliest = (value["earliest"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::parseDate)
            val latest = (value["latest"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::parseDate)
            when {
                earliest == null || latest == null || value.keys != setOf("earliest", "latest") ->
                    wrongType("object with exactly 'earliest' and 'latest', both dates written as YYYY-MM-DD")
                earliest > latest -> {
                    errors += PlanError(
                        path, ErrorCode.IMPOSSIBLE_WINDOW, "The window ends before it starts.", value,
                        expected = "'earliest' on or before 'latest'",
                    )
                    null
                }
                else -> value
            }
        }
        FieldType.PARENT -> {
            val content = text() ?: return wrongType("string")
            if (!PARENT_PATTERN.matches(content)) invalid("parent written as session:<key> or step:<key>") else value
        }
    }
}

private fun checkRef(target: RefTarget, value: JsonElement, path: String, catalog: Catalog, errors: MutableList<PlanError>): JsonElement? {
    val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (text == null) {
        errors += PlanError(path, ErrorCode.WRONG_TYPE, "Expected a reference.", value, expected = "string")
        return null
    }
    if (target == RefTarget.PHASE) {
        // Phase references point into the plan itself and are resolved in validateState.
        if (KEY_PATTERN.matches(text)) return value
        errors += PlanError(path, ErrorCode.INVALID_VALUE, "'$text' is not a valid key.", value, expected = KEY_EXPECTED)
        return null
    }
    if (target == RefTarget.TEMPLATE) {
        // Template IDs are keys of the strength import/export, listed in the catalog's `strengthTemplates`.
        if (catalog.template(text) != null) return value
        val known = catalog.refs(target)
        errors += PlanError(
            path, ErrorCode.UNKNOWN_REFERENCE,
            if (known.isEmpty()) "'$text' is not a strength template of the app, and the app has no templates yet. Leave the field out or ask the user to create the template first."
            else "'$text' is not a strength template of the app. Use the 'id' of one of the templates listed under 'strengthTemplates' in the catalog.",
            value, expected = "id of a strength template from the catalog", allowed = suggest(text, known),
        )
        return null
    }
    val known = catalog.refs(target)
    if (text in known) return value
    errors += PlanError(
        path, ErrorCode.UNKNOWN_REFERENCE,
        "'$text' is not in the catalog of ${target.name.lowercase()} entries. Use one of the allowed references.",
        value, expected = REF_EXPECTED, allowed = suggest(text, known),
    )
    return null
}

/** All candidates if there are few, otherwise the ones most similar to what was written. */
fun suggest(written: String, known: List<String>, limit: Int = 25): List<String> {
    if (known.size <= limit) return known
    val needle = written.substringAfter(':').lowercase()
    val parts = needle.split('-', '_', '.').filter { it.length > 2 }
    return known.sortedByDescending { candidate ->
        val name = candidate.substringAfter(':').lowercase()
        (if (name.contains(needle) || needle.contains(name)) 10 else 0) + parts.count { it in name }
    }.take(limit)
}

internal fun parseDate(text: String): LocalDate? = runCatching { LocalDate.parse(text) }.getOrNull()

/**
 * Checks that span more than one field or object: parents, cycles, repeat depth, date windows,
 * and whether a set specification fits the measurement profile of its exercise.
 */
fun validateState(state: PlanState, catalog: Catalog, pointer: Pointer): List<PlanError> {
    val errors = mutableListOf<PlanError>()
    if (EntityId.PLAN !in state) {
        errors += PlanError("", ErrorCode.MISSING_FIELD, "The document describes no plan.", expected = "plan")
        return errors
    }
    for ((id, fields) in state.entities) {
        for ((name, spec) in FIELDS.getValue(id.kind)) {
            if (spec.required && name !in fields) {
                errors += PlanError(pointer(id, null), ErrorCode.MISSING_FIELD, "The ${id.kind.id} '${id.key}' needs the field '$name'.", expected = name)
            }
        }
        when (id.kind) {
            EntityKind.PHASE -> {
                val min = state.int(id, "minWeeks")
                val max = state.int(id, "maxWeeks")
                if (min != null && max != null && min > max) {
                    errors += PlanError(
                        pointer(id, "maxWeeks"), ErrorCode.INVALID_VALUE, "maxWeeks is smaller than minWeeks.",
                        JsonPrimitive(max), expected = "integer of at least $min",
                    )
                }
            }
            EntityKind.WEEK -> state.string(id, "phase")?.let { phase ->
                if (EntityId(EntityKind.PHASE, phase) !in state) {
                    errors += PlanError(
                        pointer(id, "phase"), ErrorCode.UNKNOWN_REFERENCE, "The plan has no phase with the key '$phase'.",
                        JsonPrimitive(phase), expected = "key of a phase of this plan",
                        allowed = state.entities.keys.filter { it.kind == EntityKind.PHASE }.map { it.key },
                    )
                }
            }
            EntityKind.SESSION -> checkSession(state, id, pointer, errors)
            EntityKind.STEP -> checkStep(state, id, pointer, errors)
            EntityKind.SET -> checkSet(state, id, catalog, pointer, errors)
            EntityKind.QUOTA -> checkQuota(state, id, pointer, errors)
            EntityKind.PLAN -> Unit
        }
    }
    return errors
}

private fun checkSession(state: PlanState, id: EntityId, pointer: Pointer, errors: MutableList<PlanError>) {
    val children = state.children(id)
    if (children.any { it.kind == EntityKind.STEP } && children.any { it.kind == EntityKind.SET }) {
        errors += PlanError(
            pointer(id, null), ErrorCode.INVALID_COMBINATION, "The session '${id.key}' has both steps and sets.",
            expected = "either 'steps' (endurance) or 'sets' (strength), not both",
        )
    }
    val date = state.string(id, "localDate")?.let(::parseDate)
    val window = state[id]?.get("window") as? JsonObject
    if (window != null) {
        val earliest = (window["earliest"] as? JsonPrimitive)?.content?.let(::parseDate)
        val latest = (window["latest"] as? JsonPrimitive)?.content?.let(::parseDate)
        if (state[id]?.get("fixedDate") != null) {
            errors += PlanError(
                pointer(id, "window"), ErrorCode.IMPOSSIBLE_WINDOW, "A session with a fixed date cannot have a window to move in.",
                window, expected = "no 'window' when 'fixedDate' is true",
            )
        } else if (date != null && earliest != null && latest != null && (date < earliest || date > latest)) {
            errors += PlanError(
                pointer(id, "localDate"), ErrorCode.IMPOSSIBLE_WINDOW, "The date of '${id.key}' lies outside its window.",
                JsonPrimitive(date.toString()), expected = "date between $earliest and $latest",
            )
        }
    }
}

/**
 * A quota names a template only if it is a strength quota and a sport only if it is an endurance quota; its validity
 * does not end before it starts. Whether the template exists is checked where the value is read ([checkValue]), so a
 * template deleted later leaves the plan valid (the app shows the quota as "template missing").
 */
private fun checkQuota(state: PlanState, id: EntityId, pointer: Pointer, errors: MutableList<PlanError>) {
    val fields = state.entities.getValue(id)
    val kind = state.string(id, "kind")
    if ("strengthTemplateId" in fields && kind != null && kind != "strength") {
        errors += PlanError(
            pointer(id, "strengthTemplateId"), ErrorCode.INVALID_COMBINATION, "Only a strength quota can name a strength template.",
            fields["strengthTemplateId"], expected = "kind 'strength', or no 'strengthTemplateId'",
        )
    }
    if ("sport" in fields && kind != null && kind != "endurance") {
        errors += PlanError(
            pointer(id, "sport"), ErrorCode.INVALID_COMBINATION, "Only an endurance quota has a sport.",
            fields["sport"], expected = "kind 'endurance', or no 'sport'",
        )
    }
    val from = state.string(id, "validFrom")?.let(::parseDate)
    val until = state.string(id, "validUntil")?.let(::parseDate)
    if (from != null && until != null && until < from) {
        errors += PlanError(
            pointer(id, "validUntil"), ErrorCode.IMPOSSIBLE_WINDOW, "The quota '${id.key}' ends before it starts.",
            JsonPrimitive(until.toString()), expected = "validUntil on or after validFrom ($from)",
        )
    }
}

private fun checkStep(state: PlanState, id: EntityId, pointer: Pointer, errors: MutableList<PlanError>) {
    val parent = state.parentOf(id) ?: return
    val parentIsRepeat = parent.kind == EntityKind.STEP && state.string(parent, "type") == "repeat"
    if (parent !in state || !(parent.kind == EntityKind.SESSION || parentIsRepeat)) {
        errors += PlanError(
            pointer(id, FIELD_PARENT), ErrorCode.UNKNOWN_REFERENCE, "The step '${id.key}' has no valid parent.",
            JsonPrimitive("${parent.kind.id}:${parent.key}"), expected = "an existing session, or a step of type 'repeat'",
            allowed = state.entities.keys
                .filter { it.kind == EntityKind.SESSION || (it.kind == EntityKind.STEP && state.string(it, "type") == "repeat") }
                .filter { it != id }.map { "${it.kind.id}:${it.key}" }.let { suggest(parent.key, it) },
        )
        return
    }
    // Walk up to the session; meeting this step again means the parents form a loop.
    var depth = 0
    var current: EntityId? = id
    val seen = hashSetOf<EntityId>()
    while (current != null && current.kind == EntityKind.STEP) {
        if (!seen.add(current)) {
            errors += PlanError(
                pointer(id, FIELD_PARENT), ErrorCode.CYCLE, "The step '${id.key}' is nested inside itself.",
                expected = "a parent chain that ends at a session",
            )
            return
        }
        if (state.string(current, "type") == "repeat") depth++
        current = state.parentOf(current)
    }
    val children = state.children(id)
    when (state.string(id, "type")) {
        "interval" -> {
            for (name in listOf("movement", "durationSeconds")) {
                if (state[id]?.get(name) == null) {
                    errors += PlanError(pointer(id, null), ErrorCode.MISSING_FIELD, "An interval step needs '$name'.", expected = name)
                }
            }
            // Steps nested in an interval are reported at the nested step, as an invalid parent.
            if (state[id]?.get("count") != null) {
                errors += PlanError(
                    pointer(id, "count"), ErrorCode.INVALID_COMBINATION, "An interval step has neither 'count' nor nested steps.",
                    expected = "type 'repeat' for a group of steps",
                )
            }
        }
        "repeat" -> {
            if (state[id]?.get("count") == null) {
                errors += PlanError(pointer(id, null), ErrorCode.MISSING_FIELD, "A repeat step needs 'count'.", expected = "count")
            }
            if (children.isEmpty()) {
                errors += PlanError(pointer(id, null), ErrorCode.MISSING_FIELD, "A repeat step needs at least one nested step.", expected = "steps")
            }
            if (state[id]?.get("movement") != null || state[id]?.get("durationSeconds") != null) {
                errors += PlanError(
                    pointer(id, null), ErrorCode.INVALID_COMBINATION, "A repeat step has neither 'movement' nor 'durationSeconds'.",
                    expected = "put movement and duration on the nested interval steps",
                )
            }
            if (depth > MAX_REPEAT_DEPTH) {
                errors += PlanError(
                    pointer(id, null), ErrorCode.NESTING_TOO_DEEP, "Repeat groups are nested too deeply.",
                    expected = "at most $MAX_REPEAT_DEPTH levels of repeat groups",
                )
            }
        }
    }
}

private fun checkSet(state: PlanState, id: EntityId, catalog: Catalog, pointer: Pointer, errors: MutableList<PlanError>) {
    val parent = state.parentOf(id)
    if (parent != null && (parent !in state || parent.kind != EntityKind.SESSION)) {
        errors += PlanError(
            pointer(id, FIELD_PARENT), ErrorCode.UNKNOWN_REFERENCE, "The set '${id.key}' has no valid parent.",
            JsonPrimitive("${parent.kind.id}:${parent.key}"), expected = "an existing session",
            allowed = suggest(parent.key, state.entities.keys.filter { it.kind == EntityKind.SESSION }.map { "session:${it.key}" }),
        )
    }
    val exercise = state.string(id, "exercise")?.let(catalog::exercise) ?: return
    val rule = PROFILE_RULES.getValue(exercise.profile)
    val fields = state.entities.getValue(id)
    val profile = exercise.profile.name.lowercase()
    for (name in rule.required) {
        if (name !in fields) {
            errors += PlanError(
                pointer(id, null), ErrorCode.MISSING_FIELD, "'${exercise.ref}' is measured as $profile and needs '$name'.", expected = name,
            )
        }
    }
    for (name in rule.forbidden) {
        if (name in fields) {
            errors += PlanError(
                pointer(id, name), ErrorCode.INVALID_COMBINATION, "'${exercise.ref}' is measured as $profile and takes no '$name'.",
                fields[name], expected = "fields for $profile: ${(rule.required + if (rule.loadUnits.isEmpty()) emptyList() else listOf("load")).joinToString()}",
            )
        }
    }
    val unit = ((fields["load"] as? JsonObject)?.get("unit") as? JsonPrimitive)?.content
    if (unit != null && rule.loadUnits.isNotEmpty() && unit !in rule.loadUnits) {
        errors += PlanError(
            pointer(id, "load") + "/unit", ErrorCode.WRONG_UNIT, "'${exercise.ref}' is measured as $profile; its load cannot be given in '$unit'.",
            JsonPrimitive(unit), expected = "unit matching the measurement profile $profile", allowed = rule.loadUnits,
        )
    }
}

