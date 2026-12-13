package malteish.athlete.plan

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Keeps the published format documents in step with the code and the fixtures. */
class FormatDocsTest {
    // Gradle runs tests with the module directory as working directory.
    private val formats = File("../../docs/formats")
    private val guide = File(formats, "plan-format.md")
    private val schema = File(formats, "plan-v1.schema.json")
    private val pretty = Json { prettyPrint = true }

    /** Set UPDATE_PLAN_FORMAT_FILES=1 to rewrite the generated files instead of only comparing them. */
    private val update = System.getenv("UPDATE_PLAN_FORMAT_FILES") == "1"

    /** The JSON block that follows `<!-- file: name -->` in the guide. */
    private fun example(name: String): JsonElement {
        val block = guide.readText().substringAfter("<!-- file: $name -->", "").substringAfter("```json\n", "").substringBefore("\n```")
        assertTrue(block.isNotBlank(), "plan-format.md has no example marked '<!-- file: $name -->'")
        return json(block)
    }

    @Test
    fun `published schema is the one generated from the field table`() {
        val generated = pretty.encodeToString(JsonElement.serializer(), planJsonSchema()) + "\n"
        if (update) schema.writeText(generated)
        assertEquals(generated, schema.readText(), "Run the tests once with UPDATE_PLAN_FORMAT_FILES=1 to rewrite ${schema.path}.")
    }

    @Test
    fun `every field has a description`() {
        val fields = FIELDS.flatMap { (kind, specs) -> specs.keys.map { "${kind.id}.$it" } }
        assertEquals(fields.toSet(), FIELD_DOCS.keys)
    }

    @Test
    fun `examples in the guide are the tested fixtures`() {
        for (name in listOf(SNAPSHOT, PATCH_EXAMPLE, "error-report.json", "weekly-a.snapshot.json")) {
            assertEquals(canonical(json(resource(name))), canonical(example(name)), "example $name in plan-format.md differs from the fixture")
        }
    }

    @Test
    fun `patch fixtures are based on the revision the snapshot fixture produces`() {
        val app = Installation()
        val base = app.importFixture()
        for (name in listOf(PATCH_EXAMPLE, PATCH_STALE_BASE)) {
            assertEquals(canonical(json(app.patchOn(base, name))), canonical(json(resource(name))), "$name should have baseRevision ${base.id}")
        }
    }

    @Test
    fun `error report example is what the app answers`() {
        val app = Installation()
        val document = edited(
            resource(SNAPSHOT),
            "/plan/sessions/$STRENGTH_A1/sets/1/exercise" to text("wger:pullup"),
            "/plan/sessions/$STRENGTH_A1/sets/0/load/unit" to text("pounds"),
        )
        val report = app.exchange.errorReport(app.errors(document))
        if (update) File("src/test/resources/plan/error-report.json").writeText(report)
        assertEquals(canonical(json(File("src/test/resources/plan/error-report.json").readText())), canonical(json(report)))
    }

    @Test
    fun `guide explains every error code, field and allowed value`() {
        val text = guide.readText()
        val words = ErrorCode.ALL + FIELDS.values.flatMap { it.keys } + EntityKind.entries.map { it.id } + OPERATIONS + MODES +
            WEEK_TYPES + SESSION_KINDS + QUOTA_KINDS + SPORTS + PRIORITIES + STEP_TYPES + MOVEMENTS + LOAD_UNITS +
            MeasurementProfile.entries.map { it.name.lowercase() }
        val missing = words.distinct().filter { "`$it`" !in text }
        assertEquals(emptyList(), missing, "plan-format.md does not mention these in backticks")
    }
}
