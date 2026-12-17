package malteish.athlete.plan

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** One sentence per field, shown in the published schema. Keys are `<object type>.<field>`. */
val FIELD_DOCS: Map<String, String> = mapOf(
    "plan.name" to "Name of the plan.",
    "plan.timeZone" to "IANA time zone all local dates of the plan are meant in.",
    "plan.goals" to "Goals the plan serves, as catalog references.",
    "plan.notes" to "Free text. Never interpreted.",
    "phase.name" to "Name of the phase.",
    "phase.objective" to "What the phase is for. Free text.",
    "phase.minWeeks" to "Shortest planned duration in weeks.",
    "phase.maxWeeks" to "Longest planned duration in weeks.",
    "phase.entryCriteria" to "Conditions for entering the phase, manual or based on a benchmark result.",
    "phase.exitCriteria" to "Conditions for leaving the phase, manual or based on a benchmark result.",
    "phase.order" to "Position among the phases, starting at 0. Implied by list position in a snapshot.",
    "week.startDate" to "Local date of the first day of the week.",
    "week.type" to "Kind of week.",
    "week.phase" to "Key of the phase the week belongs to.",
    "week.targets" to "Target values for the week: free names mapped to numbers, e.g. sessions or runMinutes.",
    "week.notes" to "Free text. Never interpreted.",
    "session.title" to "Short title shown in the calendar.",
    "session.kind" to "endurance sessions have steps, strength sessions have sets; event and other may have neither.",
    "session.sport" to "Sport of an endurance session or event.",
    "session.localDate" to "Local date the session is planned for.",
    "session.fixedDate" to "True for a date that never moves, such as a race. Excludes window.",
    "session.window" to "Dates between which the session may be moved. localDate must lie inside.",
    "session.priority" to "How important the session is within its week.",
    "session.abilities" to "What the session trains, as catalog references.",
    "session.goals" to "Goals the session serves. Without it the goals of the plan apply.",
    "session.notes" to "Free text. Never interpreted.",
    "step.type" to "interval is one timed step; repeat is a group of steps done count times.",
    "step.movement" to "How an interval is done. Required for interval, not allowed for repeat.",
    "step.durationSeconds" to "Length of an interval in seconds. Required for interval, not allowed for repeat.",
    "step.count" to "How often a repeat group is done. Required for repeat, not allowed for interval.",
    "step.note" to "Free text. Never interpreted.",
    "step.parent" to "Where the step belongs: session:<key> or step:<key> of a repeat. Patch operations only.",
    "step.order" to "Position among its siblings, starting at 0. Patch operations only.",
    "set.exercise" to "Catalog reference of the exercise. Its measurement profile decides which other fields apply.",
    "set.sets" to "Number of sets.",
    "set.reps" to "Repetitions per set.",
    "set.durationSeconds" to "Duration per set in seconds.",
    "set.distanceMeters" to "Distance per set in metres.",
    "set.load" to "Load per set with its unit.",
    "set.note" to "Free text. Never interpreted.",
    "set.parent" to "Session the set specification belongs to: session:<key>. Patch operations only.",
    "set.order" to "Position among the set specifications of the session, starting at 0. Patch operations only.",
    "quota.title" to "Short title shown on Today and in the plan week, e.g. Strength A.",
    "quota.kind" to "strength, endurance or other (anything else, e.g. functional training).",
    "quota.timesPerWeek" to "How many times per week. No day or time is planned.",
    "quota.strengthTemplateId" to "Strength quotas only: id of a strength template listed under strengthTemplates in the catalog. Without it any strength workout counts.",
    "quota.sport" to "Endurance quotas only: the sport; workouts of this sport count automatically. Without it any endurance workout counts.",
    "quota.notes" to "Free text. Never interpreted.",
    "quota.validFrom" to "First local date the quota applies. Without it: from the week the quota was added. Never before the plan existed on the installation.",
    "quota.validUntil" to "Last local date the quota applies. Without it: open end.",
    "quota.order" to "Position among the quotas, starting at 0. Implied by list position in a snapshot; optional in a patch.",
)

private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
private fun ref(name: String) = JsonObject(mapOf("\$ref" to JsonPrimitive("#/\$defs/$name")))

private fun fieldSchema(kind: EntityKind, name: String, spec: FieldSpec): JsonObject {
    val type: JsonObject = when (spec.type) {
        FieldType.STRING -> buildJsonObject { put("type", "string"); put("minLength", 1); put("maxLength", 200) }
        FieldType.TEXT -> buildJsonObject { put("type", "string"); put("minLength", 1); put("maxLength", 4000) }
        FieldType.INT -> buildJsonObject { put("type", "integer"); put("minimum", spec.min); put("maximum", spec.max) }
        FieldType.BOOL -> buildJsonObject { put("type", "boolean") }
        FieldType.DATE -> ref("date")
        FieldType.ZONE -> buildJsonObject { put("type", "string"); put("pattern", "^[A-Za-z_]+(/[A-Za-z0-9_+-]+)+$") }
        FieldType.ENUM -> buildJsonObject { put("enum", strings(spec.values)) }
        FieldType.REF -> if (spec.target == RefTarget.PHASE || spec.target == RefTarget.TEMPLATE) ref("key") else ref("ref")
        FieldType.REF_LIST -> buildJsonObject { put("type", "array"); put("items", ref("ref")); put("uniqueItems", true) }
        FieldType.LOAD -> ref("load")
        FieldType.TARGETS -> buildJsonObject {
            put("type", "object")
            putJsonObject("additionalProperties") { put("type", "number"); put("minimum", 0) }
        }
        FieldType.CRITERIA -> buildJsonObject { put("type", "array"); put("items", ref("criterion")) }
        FieldType.WINDOW -> ref("window")
        FieldType.PARENT -> buildJsonObject { put("type", "string"); put("pattern", "^${PARENT_PATTERN.pattern}$") }
    }
    val doc = FIELD_DOCS["${kind.id}.$name"] ?: return type
    return if ("\$ref" in type) JsonObject(mapOf("description" to JsonPrimitive(doc), "allOf" to JsonArray(listOf(type))))
    else JsonObject(mapOf("description" to JsonPrimitive(doc)) + type)
}

/** Schema of one object type as it appears nested in a snapshot. */
private fun entitySchema(kind: EntityKind): JsonObject {
    val fields = FIELDS.getValue(kind).filterKeys { it != FIELD_PARENT && it != FIELD_ORDER }
    val properties = linkedMapOf<String, JsonElement>()
    if (kind != EntityKind.PLAN) properties["key"] = ref("key")
    for ((name, spec) in fields) properties[name] = fieldSchema(kind, name, spec)
    for (child in CHILD_KINDS[kind].orEmpty()) {
        properties[child.collection!!] = buildJsonObject { put("type", "array"); put("items", ref(child.id)) }
    }
    val required = listOfNotNull("key".takeIf { kind != EntityKind.PLAN }) + fields.filterValues { it.required }.keys
    return buildJsonObject {
        put("type", "object")
        put("required", strings(required))
        put("properties", JsonObject(properties))
        put("additionalProperties", false)
    }
}

private fun operationSchema(op: String): JsonObject {
    val kinds = EntityKind.entries.filter { op == "set" || it != EntityKind.PLAN }.map { it.id }
    val properties = linkedMapOf<String, JsonElement>(
        "op" to JsonObject(mapOf("const" to JsonPrimitive(op))),
        "entity" to JsonObject(mapOf("enum" to strings(kinds))),
    )
    val required = mutableListOf("op", "entity")
    when (op) {
        "set" -> {
            properties["id"] = JsonObject(mapOf("description" to JsonPrimitive("Key of the object. Not needed for entity plan.")) + ref("key"))
            properties["field"] = buildJsonObject { put("type", "string"); put("description", "Name of one field of that object type.") }
            properties["value"] = buildJsonObject { put("description", "New value of the field, in the same form as in a snapshot. null clears an optional field.") }
            required += listOf("field", "value")
        }
        "add" -> {
            properties["value"] = buildJsonObject {
                put("description", "The complete new object as in a snapshot, including nested steps or sets. A phase also needs order; a step or set also needs parent and order; a quota may give order.")
                put("type", "object")
                put("required", strings(listOf("key")))
            }
            required += "value"
        }
        else -> {
            properties["id"] = ref("key")
            required += "id"
        }
    }
    return buildJsonObject {
        put("type", "object")
        put("required", strings(required))
        put("properties", JsonObject(properties))
        put("additionalProperties", false)
    }
}

/**
 * JSON Schema of the exchange format, generated from the same field table the validator uses.
 * The schema covers structure; references, units per exercise, windows and nesting are checked by the app.
 */
fun planJsonSchema(): JsonObject = buildJsonObject {
    put("\$schema", "https://json-schema.org/draft/2020-12/schema")
    put("\$id", "plan-v1.schema.json")
    put("title", "Athlete plan exchange format, version $PLAN_SCHEMA_VERSION")
    put("description", "A snapshot describes one plan completely; a patch lists single operations. See plan-format.md.")
    put("type", "object")
    put("required", strings(listOf("schemaVersion", "mode", "planId", "baseRevision")))
    putJsonObject("properties") {
        putJsonObject("schemaVersion") { put("const", PLAN_SCHEMA_VERSION) }
        putJsonObject("mode") { put("enum", strings(MODES)) }
        put("planId", ref("key"))
        putJsonObject("baseRevision") {
            put("description", "The baseRevision string of the export this document is based on; null only for the first import of a new plan.")
            put("type", strings(listOf("string", "null")))
        }
        put("plan", ref("plan"))
        putJsonObject("operations") { put("type", "array"); put("items", ref("operation")) }
        putJsonObject("catalog") {
            put("description", "Written by the app on export so that authors use existing references. Ignored on import.")
            put("type", "object")
        }
    }
    put("additionalProperties", false)
    put(
        "oneOf",
        JsonArray(
            listOf(
                buildJsonObject {
                    putJsonObject("properties") { putJsonObject("mode") { put("const", MODE_SNAPSHOT) } }
                    put("required", strings(listOf("plan")))
                    putJsonObject("not") { put("required", strings(listOf("operations"))) }
                },
                buildJsonObject {
                    putJsonObject("properties") { putJsonObject("mode") { put("const", MODE_PATCH) } }
                    put("required", strings(listOf("operations")))
                    putJsonObject("not") { put("required", strings(listOf("plan"))) }
                },
            ),
        ),
    )
    putJsonObject("\$defs") {
        putJsonObject("key") {
            put("description", "Stable key of an object. Unique among all objects of the same type in the plan. A new key is always a new object.")
            put("type", "string")
            put("pattern", "^${KEY_PATTERN.pattern}$")
        }
        putJsonObject("ref") {
            put("description", "Catalog reference written as namespace:id. Must exist in the catalog of the app.")
            put("type", "string")
            put("pattern", "^${REF_PATTERN.pattern}$")
        }
        putJsonObject("date") {
            put("description", "Local date in the time zone of the plan.")
            put("type", "string")
            put("pattern", "^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
        }
        putJsonObject("load") {
            put("type", "object")
            put("required", strings(listOf("value", "unit")))
            putJsonObject("properties") {
                putJsonObject("value") { put("type", "number") }
                putJsonObject("unit") { put("enum", strings(LOAD_UNITS)) }
            }
            put("additionalProperties", false)
        }
        putJsonObject("window") {
            put("type", "object")
            put("required", strings(listOf("earliest", "latest")))
            putJsonObject("properties") {
                put("earliest", ref("date"))
                put("latest", ref("date"))
            }
            put("additionalProperties", false)
        }
        putJsonObject("criterion") {
            put("type", "object")
            put("required", strings(listOf("key", "text")))
            putJsonObject("properties") {
                put("key", ref("key"))
                putJsonObject("text") { put("type", "string"); put("minLength", 1) }
                putJsonObject("done") { put("type", "boolean") }
                putJsonObject("rule") {
                    put("type", "object")
                    put("required", strings(listOf("benchmarkId", "version", "atLeast", "target")))
                    putJsonObject("properties") {
                        put("benchmarkId", ref("key"))
                        putJsonObject("version") { put("type", "integer"); put("minimum", 1) }
                        putJsonObject("atLeast") { put("type", "boolean") }
                        putJsonObject("target") { put("type", "number") }
                    }
                    put("additionalProperties", false)
                }
            }
            putJsonObject("not") { put("required", strings(listOf("done", "rule"))) }
            put("additionalProperties", false)
        }
        for (kind in EntityKind.entries) put(kind.id, entitySchema(kind))
        putJsonObject("operation") { put("oneOf", JsonArray(OPERATIONS.map(::operationSchema))) }
        putJsonObject("error") {
            put("description", "One entry of the error report the app returns for a rejected document.")
            put("type", "object")
            put("required", strings(listOf("path", "code", "message")))
            putJsonObject("properties") {
                putJsonObject("path") { put("type", "string"); put("description", "JSON Pointer into the submitted document.") }
                putJsonObject("code") { put("enum", strings(ErrorCode.ALL)) }
                putJsonObject("message") { put("type", "string") }
                putJsonObject("value") { put("description", "The value found at path.") }
                putJsonObject("expected") { put("type", "string"); put("description", "Type, range or field that is expected.") }
                putJsonObject("allowed") { put("type", "array"); putJsonObject("items") { put("type", "string") }; put("description", "Values or references that would be accepted.") }
            }
        }
    }
}
