package malteish.athlete.strength

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import malteish.athlete.plan.ErrorCode
import malteish.athlete.plan.MeasurementProfile

/** Keeps docs/formats/strength-format.md, the schema and the example fixture in step with the code. */
class FormatDocsTest {
    private val formats = File("../../docs/formats")
    private val guide = File(formats, "strength-format.md").readText()
    private val fixture = File("src/test/resources/strength/example.json").readText()

    private fun withoutExportOnly(e: JsonElement): JsonObject = JsonObject(e.jsonObject.filterKeys { it != "catalog" && it != "exported" })

    @Test
    fun `example in the guide is the tested fixture`() {
        val block = guide.substringAfter("<!-- file: example.json -->").substringAfter("```json\n").substringBefore("\n```")
        assertEquals(Json.parseToJsonElement(fixture), Json.parseToJsonElement(block))
    }

    @Test
    fun `example imports and exports to the same content`() {
        val result = importStrength(fixture, StrengthData(), 0)
        assertIs<StrengthImport.Ready>(result, (result as? StrengthImport.Invalid)?.let { errorReport(it.errors) })
        assertEquals(1, result.toAdd.workouts.size)
        val exported = exportStrength(result.toAdd, Catalogue(result.toAdd.exercises), 0)
        assertEquals(withoutExportOnly(Json.parseToJsonElement(fixture)), withoutExportOnly(Json.parseToJsonElement(exported)))
    }

    @Test
    fun `schema is valid JSON and lists every correction field and profile`() {
        val schema = File(formats, "strength-v1.schema.json").readText()
        Json.parseToJsonElement(schema)
        (StrengthField.entries.map { it.id } + MeasurementProfile.entries.map(::profileId) + Muscle.entries.map { it.id })
            .forEach { assertTrue("\"$it\"" in schema, "schema does not mention $it") }
    }

    @Test
    fun `guide explains every field, value and error code`() {
        val words = STRENGTH_WORDS + ErrorCode.ALL.filter { it !in listOf(ErrorCode.UNKNOWN_ENTITY, ErrorCode.IMPOSSIBLE_WINDOW, ErrorCode.CYCLE, ErrorCode.NESTING_TOO_DEEP) } +
            MeasurementProfile.entries.map(::profileId) + CSV_COLUMNS
        val missing = words.distinct().filter { "`$it`" !in guide }
        assertEquals(emptyList(), missing, "strength-format.md does not mention these in backticks")
    }
}
