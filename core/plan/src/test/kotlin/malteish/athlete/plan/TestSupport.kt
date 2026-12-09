package malteish.athlete.plan

import kotlin.test.assertEquals
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

const val PLAN_ID = "winter-a"
const val SNAPSHOT = "winter-a.snapshot.json"
const val PATCH_STALE_BASE = "winter-a.patch-stale-base.json"
const val PATCH_EXAMPLE = "winter-a.patch-example.json"

/** Index of each session in the snapshot fixture, for JSON Pointers. */
const val STRENGTH_A1 = 0
const val RUN_B = 5

fun resource(name: String): String =
    checkNotNull(object {}.javaClass.getResource("/plan/$name")) { "missing fixture $name" }.readText()

fun json(text: String): JsonElement = Json.parseToJsonElement(text)

/** Returns the document with the value at each JSON Pointer replaced (null removes it, a last token `-` appends). */
fun edited(text: String, vararg edits: Pair<String, JsonElement?>): String =
    edits.fold(json(text)) { document, (pointer, value) -> document.replaced(pointer.split('/').drop(1), value)!! }.toString()

private fun JsonElement.replaced(tokens: List<String>, value: JsonElement?): JsonElement? {
    if (tokens.isEmpty()) return value
    val token = tokens.first()
    val rest = tokens.drop(1)
    return when (this) {
        is JsonObject -> {
            val child = if (rest.isEmpty()) value else checkNotNull(this[token]) { "no '$token'" }.replaced(rest, value)
            JsonObject(if (child == null) this - token else this + (token to child))
        }
        is JsonArray -> {
            val items = toMutableList()
            if (token == "-") {
                items += value!!
            } else {
                val child = if (rest.isEmpty()) value else this[token.toInt()].replaced(rest, value)
                if (child == null) items.removeAt(token.toInt()) else items[token.toInt()] = child
            }
            JsonArray(items)
        }
        else -> error("cannot descend into $this")
    }
}

fun text(value: String) = JsonPrimitive(value)
fun number(value: Number) = JsonPrimitive(value)

/** A fresh installation with the fixture catalog. */
class Installation {
    val repository = InMemoryPlanRepository()
    val catalog: Catalog = catalogFromJson(json(resource(SNAPSHOT)).jsonObject.getValue("catalog"))
    private var now = 1_800_000_000_000L
    val exchange = PlanExchange(repository, { catalog }, clock = { now++ })
    val tracker = PlanTracker(repository, { catalog }, clock = { now++ })

    val head: Revision get() = checkNotNull(repository.head(PLAN_ID))
    val revisionCount: Int get() = repository.revisions(PLAN_ID).size

    fun preview(document: String): ImportPreview = when (val result = exchange.preview(document)) {
        is PreviewResult.Ready -> result.preview
        is PreviewResult.Rejected -> fail("rejected: ${exchange.errorReport(result.errors)}")
    }

    fun errors(document: String): List<PlanError> = when (val result = exchange.preview(document)) {
        is PreviewResult.Ready -> fail("expected errors, got a preview with ${result.preview.changes.size} changes")
        is PreviewResult.Rejected -> result.errors
    }

    fun import(document: String, choices: Map<String, Choice> = emptyMap()): Revision = applied(exchange.apply(preview(document), choices))

    fun importFixture(): Revision = import(resource(SNAPSHOT))

    fun edit(operations: String): Revision = applied(exchange.editLocally(PLAN_ID, operations))

    fun applied(result: ApplyResult): Revision = when (result) {
        is ApplyResult.Applied -> result.revision
        is ApplyResult.Invalid -> fail("invalid: ${exchange.errorReport(result.errors)}")
        else -> fail("not applied: $result")
    }

    fun complete(sessionKey: String): TargetVersion {
        val target = checkNotNull(tracker.pin(PLAN_ID, sessionKey))
        tracker.complete(target)
        return target
    }

    fun session(key: String): Session = head.state.toSession(EntityId(EntityKind.SESSION, key))

    /** The fixture with its base set to [base], as an assistant would return it after an export. */
    fun snapshotOn(base: Revision, vararg edits: Pair<String, JsonElement?>): String =
        edited(resource(SNAPSHOT), "/baseRevision" to text(base.id), *edits)

    fun patchOn(base: Revision, name: String): String = edited(resource(name), "/baseRevision" to text(base.id))
}

fun ImportPreview.change(id: String): Change = changes.firstOrNull { it.id == id } ?: fail("no change $id in ${changes.map { it.id }}")

fun assertSingleError(errors: List<PlanError>, code: String, path: String): PlanError {
    assertEquals(listOf(code to path), errors.map { it.code to it.path }, errors.toString())
    return errors.single()
}
