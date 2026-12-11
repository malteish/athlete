package malteish.athlete.plan

import java.security.SecureRandom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What an import would do, before anything is stored. Changes are grouped by training day,
 * earliest first; changes that belong to no day (plan, phases) come last.
 */
data class ImportPreview(
    val planId: String,
    val documentIdentity: String,
    val mode: String,
    val baseRevision: String?,
    /** Head revision the preview was computed against; apply refuses if it has moved. */
    val headRevision: String?,
    val firstImport: Boolean,
    val baseKnown: Boolean,
    /** The document was applied before; importing it again does nothing. */
    val alreadyApplied: Boolean,
    /** The base is unknown: export the current plan so the author can work from it. */
    val freshExportNeeded: Boolean,
    val days: List<DayChanges>,
    /** Local changes the incoming document does not touch. They stay. */
    val keptLocal: List<Change>,
    val consequences: List<Consequence>,
    val local: PlanState,
    val incoming: PlanState,
    val pointer: Pointer,
) {
    val changes: List<Change> get() = days.flatMap { it.changes }
    val undecided: List<Change> get() = changes.filter { it.needsDecision }
}

sealed interface PreviewResult {
    data class Ready(val preview: ImportPreview) : PreviewResult
    data class Rejected(val errors: List<PlanError>) : PreviewResult
}

sealed interface ApplyResult {
    data class Applied(val revision: Revision) : ApplyResult

    /** Nothing to store: the document was applied before or changes nothing. */
    data object NoChange : ApplyResult

    /** These changes need a choice first. Nothing was stored. */
    data class Undecided(val changeIds: List<String>) : ApplyResult

    /** The chosen combination is not a valid plan. Nothing was stored. */
    data class Invalid(val errors: List<PlanError>) : ApplyResult

    /** The plan changed since the preview. Nothing was stored; preview again. */
    data object Stale : ApplyResult
}

/** Import, export, local edits and revert of plans. Holds no state of its own. */
class PlanExchange(
    private val repository: PlanRepository,
    private val catalog: () -> Catalog,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = ::uuid7,
) {
    fun preview(text: String): PreviewResult {
        val catalog = catalog()
        val document = when (val parsed = parseDocument(text, catalog)) {
            is ParseResult.Failed -> return PreviewResult.Rejected(parsed.errors)
            is ParseResult.Ok -> parsed.document
        }
        val planId = document.planId
        val head = repository.head(planId)
        val local = head?.state ?: PlanState.EMPTY
        val mode = if (document is PatchDocument) MODE_PATCH else MODE_SNAPSHOT
        val baseRevision = document.baseRevision?.let { findRevision(planId, it) }
        // A plan that does not exist here yet has nothing local to disagree with: any document is a first import.
        // On an existing plan a null base says nothing about what the author worked from.
        val baseKnown = head == null || baseRevision != null
        val alreadyApplied = repository.isApplied(planId, document.identity)
        fun preview(incoming: PlanState, changes: List<Change>, consequences: List<Consequence>, pointer: Pointer) = ImportPreview(
            planId, document.identity, mode, document.baseRevision, head?.id,
            firstImport = head == null, baseKnown = baseKnown, alreadyApplied = alreadyApplied,
            freshExportNeeded = !baseKnown && !alreadyApplied,
            days = changes.filter { it.cls != ChangeClass.LOCAL_KEPT }.groupBy { it.day }
                .map { DayChanges(it.key, it.value) }.sortedWith(compareBy(nullsLast()) { it.day }),
            keptLocal = changes.filter { it.cls == ChangeClass.LOCAL_KEPT },
            consequences = consequences, local = local, incoming = incoming, pointer = pointer,
        )
        if (alreadyApplied) return PreviewResult.Ready(preview(local, emptyList(), emptyList()) { _, _ -> "" })

        // Without a known base only local and incoming can be compared.
        val base = if (baseKnown) baseRevision?.state ?: PlanState.EMPTY else local
        val incoming: PlanState
        val pointer: Pointer
        when (document) {
            is SnapshotDocument -> {
                incoming = document.state
                pointer = { id, field ->
                    val path = document.paths[id] ?: "/plan"
                    if (field == null || field == FIELD_PARENT || field == FIELD_ORDER) path else "$path/$field"
                }
            }
            is PatchDocument -> {
                val patched = applyOperations(base, document.operations, catalog)
                if (patched.errors.isNotEmpty()) return PreviewResult.Rejected(patched.errors)
                incoming = patched.state
                pointer = patched.pointer
            }
        }
        val completed = repository.completions(planId).map { it.target.sessionKey }.toSet()
        var changes = diff(base, local, incoming, completed)
        if (!baseKnown) changes = changes.map { if (it.cls == ChangeClass.LOCAL_KEPT) it else it.copy(cls = ChangeClass.UNCONFIRMED) }
        val consequences = consequences(changes, base, local, incoming)
        changes = changes.map { change ->
            val note = consequences.firstOrNull {
                change.entity.kind == EntityKind.SESSION && change.type != ChangeType.SET_FIELD &&
                    (it.archivedSession == change.entity.key || it.createdSession == change.entity.key)
            }
            if (note == null) change else change.copy(note = note.message)
        }
        return PreviewResult.Ready(preview(incoming, changes, consequences, pointer))
    }

    /**
     * Stores the previewed import as one new revision, or stores nothing. Proposed changes are
     * taken over unless [choices] declines them; conflicts and unconfirmed changes need a choice.
     */
    fun apply(preview: ImportPreview, choices: Map<String, Choice> = emptyMap()): ApplyResult {
        if (preview.alreadyApplied || repository.isApplied(preview.planId, preview.documentIdentity)) return ApplyResult.NoChange
        val head = repository.head(preview.planId)
        if (head?.id != preview.headRevision) return ApplyResult.Stale
        val undecided = preview.undecided.map { it.id }.filter { it !in choices }
        if (undecided.isNotEmpty()) return ApplyResult.Undecided(undecided)
        val result = merge(preview.local, preview.incoming, preview.changes + preview.keptLocal, choices)
        if (result == preview.local) return ApplyResult.NoChange
        val errors = validateState(result, catalog(), preview.pointer)
        if (errors.isNotEmpty()) return ApplyResult.Invalid(errors)
        return commit(preview.planId, head, result, RevisionSource.IMPORT, preview.documentIdentity)
    }

    /**
     * Applies a local edit, written as the `operations` list of a patch document.
     * This is how the in-app editor changes a plan.
     */
    fun editLocally(planId: String, operations: String): ApplyResult {
        val head = repository.head(planId)
            ?: return ApplyResult.Invalid(listOf(PlanError("", ErrorCode.UNKNOWN_ENTITY, "There is no plan '$planId'.", JsonPrimitive(planId))))
        val parsedOperations = try {
            Json.parseToJsonElement(operations)
        } catch (e: Exception) {
            return ApplyResult.Invalid(listOf(PlanError("/operations", ErrorCode.INVALID_JSON, "The operations are not valid JSON.", expected = "array")))
        }
        val wrapper = JsonObject(
            mapOf(
                "schemaVersion" to JsonPrimitive(PLAN_SCHEMA_VERSION), "mode" to JsonPrimitive(MODE_PATCH),
                "planId" to JsonPrimitive(planId), "baseRevision" to JsonPrimitive(head.id), "operations" to parsedOperations,
            ),
        )
        val document = when (val parsed = parseDocument(wrapper.toString(), catalog())) {
            is ParseResult.Failed -> return ApplyResult.Invalid(parsed.errors)
            is ParseResult.Ok -> parsed.document as PatchDocument
        }
        val patched = applyOperations(head.state, document.operations, catalog())
        if (patched.errors.isNotEmpty()) return ApplyResult.Invalid(patched.errors)
        if (patched.state == head.state) return ApplyResult.NoChange
        return commit(planId, head, patched.state, RevisionSource.LOCAL, null)
    }

    /**
     * Creates an empty plan in the app (spec 3.4: plans are created in the app as well as imported). Returns
     * [ApplyResult.Invalid] if [planId] is not a valid key, exists already, or [name] or [timeZone] are not valid.
     */
    fun create(planId: String, name: String, timeZone: String): ApplyResult {
        if (repository.head(planId) != null) {
            return ApplyResult.Invalid(listOf(PlanError("/planId", ErrorCode.DUPLICATE_ID, "There is already a plan '$planId'.", JsonPrimitive(planId), expected = "a new plan ID")))
        }
        if (name.isBlank() || name.length > 200) {
            return ApplyResult.Invalid(listOf(PlanError("/plan/name", ErrorCode.INVALID_VALUE, "The name must have 1 to 200 characters.", JsonPrimitive(name), expected = "string, at most 200 characters")))
        }
        if (runCatching { java.time.ZoneId.of(timeZone) }.isFailure || '/' !in timeZone) {
            return ApplyResult.Invalid(listOf(PlanError("/plan/timeZone", ErrorCode.INVALID_VALUE, "'$timeZone' is not an IANA time zone.", JsonPrimitive(timeZone), expected = "IANA zone, e.g. Europe/Berlin")))
        }
        return createFrom(planId, PlanState(mapOf(EntityId.PLAN to mapOf("name" to JsonPrimitive(name.trim()), "timeZone" to JsonPrimitive(timeZone)))))
    }

    /** Copies plan [sourcePlanId] with all its objects and keys into a new plan [planId] called [name]. */
    fun copy(sourcePlanId: String, planId: String, name: String): ApplyResult {
        val source = repository.head(sourcePlanId)
            ?: return ApplyResult.Invalid(listOf(PlanError("", ErrorCode.UNKNOWN_ENTITY, "There is no plan '$sourcePlanId'.", JsonPrimitive(sourcePlanId))))
        if (repository.head(planId) != null) {
            return ApplyResult.Invalid(listOf(PlanError("/planId", ErrorCode.DUPLICATE_ID, "There is already a plan '$planId'.", JsonPrimitive(planId), expected = "a new plan ID")))
        }
        val plan = source.state[EntityId.PLAN].orEmpty() + ("name" to JsonPrimitive(name))
        return createFrom(planId, PlanState(source.state.entities + (EntityId.PLAN to plan)))
    }

    private fun createFrom(planId: String, state: PlanState): ApplyResult {
        if (!KEY_PATTERN.matches(planId)) {
            return ApplyResult.Invalid(listOf(PlanError("/planId", ErrorCode.INVALID_VALUE, "'$planId' is not a valid plan ID.", JsonPrimitive(planId), expected = KEY_EXPECTED)))
        }
        val errors = validateState(state, catalog()) { _, field -> if (field == null) "/plan" else "/plan/$field" }
        if (errors.isNotEmpty()) return ApplyResult.Invalid(errors)
        return commit(planId, null, state.normalized(), RevisionSource.LOCAL, null)
    }

    /**
     * Takes back the newest revision by storing the state before it as a new revision.
     * A reverted import may be imported again.
     */
    fun revertHead(planId: String): ApplyResult {
        val head = repository.head(planId) ?: return ApplyResult.NoChange
        val parent = repository.revisions(planId).lastOrNull { it.id == head.parentId } ?: return ApplyResult.NoChange
        return commit(planId, head, parent.state, RevisionSource.REVERT, null, forgetDocument = head.documentIdentity)
    }

    /** The current plan as a snapshot document with the catalog excerpt, or null if there is no such plan. */
    fun export(planId: String): String? {
        val head = repository.head(planId) ?: return null
        val document = JsonObject(
            linkedMapOf(
                "schemaVersion" to JsonPrimitive(PLAN_SCHEMA_VERSION),
                "mode" to JsonPrimitive(MODE_SNAPSHOT),
                "planId" to JsonPrimitive(planId),
                "baseRevision" to JsonPrimitive(head.id),
                "plan" to head.state.toPlanJson(),
                "catalog" to catalog().toJson(),
            ),
        )
        return exportJson.encodeToString(JsonElement.serializer(), document) + "\n"
    }

    /** Errors in the form an author (or their assistant) gets back. */
    fun errorReport(errors: List<PlanError>): String = exportJson.encodeToString(
        JsonElement.serializer(),
        JsonObject(mapOf("errors" to JsonArray(errors.map(::errorJson)))),
    ) + "\n"

    private fun findRevision(planId: String, id: String): Revision? {
        val revisions = repository.revisions(planId)
        // The same content under another number (restored backup, second installation) is the same base.
        val checksum = id.substringAfter('-', "")
        return revisions.lastOrNull { it.id == id }
            ?: revisions.lastOrNull { checksum.isNotEmpty() && it.id.substringAfter('-') == checksum }
    }

    private fun commit(
        planId: String,
        head: Revision?,
        state: PlanState,
        source: RevisionSource,
        documentIdentity: String?,
        forgetDocument: String? = null,
    ): ApplyResult {
        val number = (head?.number ?: 0) + 1
        val revision = Revision(Revision.idFor(number, state), number, planId, head?.id, state, source, documentIdentity, clock())
        val newKeys = state.entities.keys.filter { repository.internalId(planId, it) == null }.associateWith { newId() }
        return if (repository.commit(revision, head?.id, newKeys, forgetDocument)) ApplyResult.Applied(revision) else ApplyResult.Stale
    }
}

private val exportJson = Json { prettyPrint = true }

fun errorJson(error: PlanError): JsonObject = JsonObject(
    buildMap {
        put("path", JsonPrimitive(error.path))
        put("code", JsonPrimitive(error.code))
        put("message", JsonPrimitive(error.message))
        error.value?.let { put("value", it) }
        error.expected?.let { put("expected", JsonPrimitive(it)) }
        error.allowed?.let { put("allowed", JsonArray(it.map(::JsonPrimitive))) }
    },
)

private val random = SecureRandom()

/** Time-ordered random ID (UUID version 7). */
fun uuid7(): String {
    val bytes = ByteArray(16).also(random::nextBytes)
    val now = System.currentTimeMillis()
    for (i in 0 until 6) bytes[i] = (now shr (8 * (5 - i))).toByte()
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x70).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = bytes.joinToString("") { "%02x".format(it) }
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
}

