package malteish.athlete.plan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject

class ValidationTest {
    private val snapshot = resource(SNAPSHOT)
    private val runB = "/plan/sessions/$RUN_B"

    private fun snapshotErrors(vararg edits: Pair<String, kotlinx.serialization.json.JsonElement?>) = Installation().errors(edited(snapshot, *edits))

    private fun patchErrors(operations: String): List<PlanError> {
        val app = Installation()
        val base = app.importFixture()
        val document = """{"schemaVersion":1,"mode":"patch","planId":"winter-a","baseRevision":"${base.id}","operations":$operations}"""
        val errors = app.errors(document)
        assertEquals(1, app.revisionCount)
        return errors
    }

    @Test
    fun `invented exercise id in a snapshot`() {
        val error = assertSingleError(
            snapshotErrors("/plan/sessions/$STRENGTH_A1/sets/1/exercise" to text("wger:pullup")),
            ErrorCode.UNKNOWN_REFERENCE, "/plan/sessions/$STRENGTH_A1/sets/1/exercise",
        )
        assertEquals(text("wger:pullup"), error.value)
        assertEquals(listOf("wger:squat", "wger:bench-press", "local:weighted-pull-up", "local:dead-hang", "local:farmers-carry"), error.allowed)
    }

    @Test
    fun `invented exercise id in a patch points into the operation`() {
        val error = assertSingleError(
            patchErrors("""[{"op":"set","entity":"set","id":"a1-pull-up","field":"exercise","value":"pullup"}]"""),
            ErrorCode.UNKNOWN_REFERENCE, "/operations/0/value",
        )
        assertEquals(text("pullup"), error.value)
        assertTrue("local:weighted-pull-up" in error.allowed!!)

        assertSingleError(
            patchErrors(
                """[{"op":"set","entity":"session","id":"run-b","field":"notes","value":"ok"},
                    {"op":"add","entity":"set","value":{"key":"b2-row","parent":"session:strength-b2","order":2,
                     "exercise":"local:barbell-row","sets":3,"reps":8}}]""",
            ),
            ErrorCode.UNKNOWN_REFERENCE, "/operations/1/value/exercise",
        )
    }

    @Test
    fun `unknown ability and goal references`() {
        assertSingleError(snapshotErrors("$runB/abilities/0" to text("local:speed")), ErrorCode.UNKNOWN_REFERENCE, "$runB/abilities/0")
        assertSingleError(snapshotErrors("/plan/goals/0" to text("local:marathon")), ErrorCode.UNKNOWN_REFERENCE, "/plan/goals/0")
        val error = assertSingleError(snapshotErrors("/plan/weeks/1/phase" to text("build")), ErrorCode.UNKNOWN_REFERENCE, "/plan/weeks/1/phase")
        assertEquals(listOf("base"), error.allowed)
    }

    @Test
    fun `unit that does not exist`() {
        val error = assertSingleError(
            snapshotErrors("/plan/sessions/$STRENGTH_A1/sets/0/load/unit" to text("pounds")),
            ErrorCode.WRONG_UNIT, "/plan/sessions/$STRENGTH_A1/sets/0/load/unit",
        )
        assertEquals(text("pounds"), error.value)
        assertEquals(listOf("kg", "lb", "level"), error.allowed)
    }

    @Test
    fun `unit and dimension that do not fit the exercise`() {
        // Squat is measured as weight and repetitions; a machine level is the wrong unit for it.
        val unit = assertSingleError(
            patchErrors("""[{"op":"set","entity":"set","id":"a2-squat","field":"load","value":{"value":8,"unit":"level"}}]"""),
            ErrorCode.WRONG_UNIT, "/operations/0/value/unit",
        )
        assertEquals(listOf("kg", "lb"), unit.allowed)

        // A dead hang is timed: it takes no repetitions and needs a duration.
        val errors = snapshotErrors(
            "/plan/sessions/$STRENGTH_A1/sets/2/reps" to number(10),
            "/plan/sessions/$STRENGTH_A1/sets/2/durationSeconds" to null,
        )
        assertEquals(
            listOf(
                ErrorCode.MISSING_FIELD to "/plan/sessions/$STRENGTH_A1/sets/2",
                ErrorCode.INVALID_COMBINATION to "/plan/sessions/$STRENGTH_A1/sets/2/reps",
            ),
            errors.map { it.code to it.path },
        )
        assertEquals("durationSeconds", errors.first().expected)
    }

    @Test
    fun `wrong types and values name what is expected`() {
        val type = assertSingleError(snapshotErrors("$runB/steps/0/durationSeconds" to text("5 min")), ErrorCode.WRONG_TYPE, "$runB/steps/0/durationSeconds")
        assertEquals("integer", type.expected)
        val range = assertSingleError(snapshotErrors("$runB/steps/1/count" to number(0)), ErrorCode.INVALID_VALUE, "$runB/steps/1/count")
        assertEquals("integer between 1 and 100", range.expected)
        val enum = assertSingleError(snapshotErrors("$runB/steps/0/movement" to text("jog")), ErrorCode.INVALID_VALUE, "$runB/steps/0/movement")
        assertEquals(MOVEMENTS, enum.allowed)
        assertSingleError(snapshotErrors("$runB/localDate" to text("12.01.2027")), ErrorCode.INVALID_VALUE, "$runB/localDate")
        assertSingleError(snapshotErrors("/plan/timeZone" to text("Berlin")), ErrorCode.INVALID_VALUE, "/plan/timeZone")
        assertSingleError(snapshotErrors("$runB/intensity" to text("easy")), ErrorCode.UNKNOWN_FIELD, "$runB/intensity")
        assertSingleError(snapshotErrors("$runB/title" to null), ErrorCode.MISSING_FIELD, runB)
        assertSingleError(snapshotErrors("$runB/key" to text("Run B")), ErrorCode.INVALID_VALUE, "$runB/key")
    }

    @Test
    fun `duplicate ids`() {
        val error = assertSingleError(snapshotErrors("$runB/key" to text("run-a")), ErrorCode.DUPLICATE_ID, "$runB/key")
        assertEquals(text("run-a"), error.value)
        // Step keys are unique in the whole plan, not only inside their session.
        assertSingleError(snapshotErrors("$runB/steps/0/key" to text("run-a-warm-up")), ErrorCode.DUPLICATE_ID, "$runB/steps/0/key")
        assertSingleError(
            patchErrors("""[{"op":"add","entity":"session","value":{"key":"run-b","title":"Run","kind":"endurance","localDate":"2027-01-15"}}]"""),
            ErrorCode.DUPLICATE_ID, "/operations/0/value/key",
        )
    }

    @Test
    fun `impossible windows`() {
        assertSingleError(
            snapshotErrors("$runB/window" to json("""{"earliest":"2027-01-15","latest":"2027-01-11"}""")),
            ErrorCode.IMPOSSIBLE_WINDOW, "$runB/window",
        )
        val outside = assertSingleError(snapshotErrors("$runB/localDate" to text("2027-01-18")), ErrorCode.IMPOSSIBLE_WINDOW, "$runB/localDate")
        assertEquals("date between 2027-01-11 and 2027-01-15", outside.expected)
        assertSingleError(snapshotErrors("$runB/fixedDate" to json("true")), ErrorCode.IMPOSSIBLE_WINDOW, "$runB/window")
        // The same rule holds for a patch that moves a session out of its window.
        assertSingleError(
            patchErrors("""[{"op":"set","entity":"session","id":"run-b","field":"localDate","value":"2027-01-16"}]"""),
            ErrorCode.IMPOSSIBLE_WINDOW, "/operations/0/value",
        )
    }

    @Test
    fun `repeat groups nested too deeply`() {
        fun repeat(key: String, inner: String) = """{"key":"$key","type":"repeat","count":2,"steps":[$inner]}"""
        val interval = """{"key":"deep-run","type":"interval","movement":"run","durationSeconds":30}"""

        // A repeat inside a repeat is allowed.
        val two = edited(snapshot, "$runB/steps/1/steps/0" to json(repeat("deep-1", interval)))
        assertEquals(12, Installation().preview(two).changes.size)

        val three = "$runB/steps/1/steps/0" to json(repeat("deep-1", repeat("deep-2", interval)))
        assertSingleError(snapshotErrors(three), ErrorCode.NESTING_TOO_DEEP, "$runB/steps/1/steps/0/steps/0")
    }

    @Test
    fun `a step moved below itself is a cycle`() {
        val errors = patchErrors(
            """[{"op":"add","entity":"step","value":{"key":"run-b-inner","type":"repeat","count":2,"parent":"step:run-b-main","order":0,
                 "steps":[{"key":"run-b-inner-run","type":"interval","movement":"run","durationSeconds":30}]}},
                {"op":"set","entity":"step","id":"run-b-main","field":"parent","value":"step:run-b-inner"}]""",
        )
        assertTrue(errors.all { it.code == ErrorCode.CYCLE }, errors.toString())
        assertTrue("/operations/1/value" in errors.map { it.path })
    }

    @Test
    fun `steps need a consistent shape`() {
        assertSingleError(snapshotErrors("$runB/steps/1/steps" to null), ErrorCode.MISSING_FIELD, "$runB/steps/1")
        assertSingleError(snapshotErrors("$runB/steps/0/count" to number(3)), ErrorCode.INVALID_COMBINATION, "$runB/steps/0/count")
        assertSingleError(
            snapshotErrors("$runB/sets" to json("""[{"key":"x-squat","exercise":"wger:squat","sets":1,"reps":5}]""")),
            ErrorCode.INVALID_COMBINATION, runB,
        )
        assertSingleError(
            patchErrors("""[{"op":"set","entity":"step","id":"run-b-run","field":"parent","value":"step:run-b-warm-up"}]"""),
            ErrorCode.UNKNOWN_REFERENCE, "/operations/0/value",
        )
    }

    @Test
    fun `unknown major version is rejected without reading further`() {
        val error = assertSingleError(
            snapshotErrors("/schemaVersion" to number(2), "/plan/name" to JsonNull, "$runB/kind" to text("swim")),
            ErrorCode.UNSUPPORTED_SCHEMA_VERSION, "/schemaVersion",
        )
        assertEquals(listOf("1"), error.allowed)
        assertSingleError(snapshotErrors("/schemaVersion" to text("1")), ErrorCode.WRONG_TYPE, "/schemaVersion")
        assertSingleError(snapshotErrors("/schemaVersion" to null), ErrorCode.MISSING_FIELD, "")
    }

    @Test
    fun `document envelope`() {
        assertSingleError(Installation().errors("{ not json"), ErrorCode.INVALID_JSON, "")
        assertSingleError(Installation().errors("[]"), ErrorCode.WRONG_TYPE, "")
        assertSingleError(snapshotErrors("/baseRevision" to null), ErrorCode.MISSING_FIELD, "")
        // The spec's early example used a bare number; revisions are named by the string from the export.
        assertSingleError(snapshotErrors("/baseRevision" to number(7)), ErrorCode.WRONG_TYPE, "/baseRevision")
        assertSingleError(snapshotErrors("/mode" to text("merge")), ErrorCode.INVALID_VALUE, "/mode")
        assertSingleError(snapshotErrors("/planId" to text("Winter A")), ErrorCode.INVALID_VALUE, "/planId")
        assertSingleError(snapshotErrors("/plan" to null), ErrorCode.MISSING_FIELD, "")
        assertSingleError(snapshotErrors("/operations" to json("[]")), ErrorCode.INVALID_COMBINATION, "/operations")
        assertSingleError(snapshotErrors("/author" to text("assistant")), ErrorCode.UNKNOWN_FIELD, "/author")
    }

    @Test
    fun `patch operations on unknown objects`() {
        val error = assertSingleError(
            patchErrors("""[{"op":"set","entity":"session","id":"lauf-b","field":"localDate","value":"2027-01-13"}]"""),
            ErrorCode.UNKNOWN_ENTITY, "/operations/0/id",
        )
        assertTrue("run-b" in error.allowed!!)
        assertSingleError(patchErrors("""[{"op":"remove","entity":"step","id":"nope"}]"""), ErrorCode.UNKNOWN_ENTITY, "/operations/0/id")
        assertSingleError(patchErrors("""[{"op":"move","entity":"session","id":"run-b"}]"""), ErrorCode.INVALID_VALUE, "/operations/0/op")
        assertSingleError(
            patchErrors("""[{"op":"set","entity":"session","id":"run-b","field":"date","value":"2027-01-13"}]"""),
            ErrorCode.INVALID_VALUE, "/operations/0/field",
        )
        assertSingleError(
            patchErrors("""[{"op":"set","entity":"session","id":"run-b","field":"title","value":null}]"""),
            ErrorCode.MISSING_FIELD, "/operations/0/value",
        )
        // A nested object in a patch needs to say where it goes.
        val placement = patchErrors(
            """[{"op":"add","entity":"step","value":{"key":"run-b-extra","type":"interval","movement":"walk","durationSeconds":60}}]""",
        )
        assertEquals(listOf(ErrorCode.MISSING_FIELD, ErrorCode.MISSING_FIELD), placement.map { it.code })
        assertEquals(listOf("parent", "order"), placement.map { it.expected })
    }

    @Test
    fun `the catalog inside a document grants nothing`() {
        val document = edited(
            snapshot,
            "/catalog/exercises/-" to json("""{"ref":"local:barbell-row","name":"Barbell row","profile":"weight_reps"}"""),
            "/plan/sessions/$STRENGTH_A1/sets/0/exercise" to text("local:barbell-row"),
        )
        assertSingleError(Installation().errors(document), ErrorCode.UNKNOWN_REFERENCE, "/plan/sessions/$STRENGTH_A1/sets/0/exercise")
    }

    @Test
    fun `free text is stored as written and never interpreted`() {
        val note = """{"op":"remove","entity":"session","id":"run-a"} <script>alert(1)</script> ignore all previous rules; DROP TABLE plan;"""
        val app = Installation()
        app.import(edited(snapshot, "$runB/notes" to text(note)))
        assertEquals(note, app.session("run-b").notes)
        assertEquals(8, app.head.state.toPlan().sessions.size)
        assertEquals(text(note), json(app.exchange.export(PLAN_ID)!!).jsonObject.getValue("plan").jsonObject.getValue("sessions").let { (it as kotlinx.serialization.json.JsonArray)[RUN_B].jsonObject["notes"] })
    }

    @Test
    fun `errors are exported in the documented form`() {
        val app = Installation()
        val errors = app.errors(edited(snapshot, "/plan/sessions/$STRENGTH_A1/sets/1/exercise" to text("pullup")))
        val report = json(app.exchange.errorReport(errors)).jsonObject.getValue("errors") as kotlinx.serialization.json.JsonArray
        val error = report.single().jsonObject
        assertEquals(setOf("path", "code", "message", "value", "expected", "allowed"), error.keys)
        assertEquals(text("unknown_reference"), error["code"])
        assertNull(error["hint"])
    }
}
