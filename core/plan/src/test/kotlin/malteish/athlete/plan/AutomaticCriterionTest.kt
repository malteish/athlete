package malteish.athlete.plan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray

class AutomaticCriterionTest {
    private val rule = """{"benchmarkId":"jump","version":2,"atLeast":true,"target":12.5}"""
    private fun document(value: String, extra: String = "") = edited(
        resource(SNAPSHOT), "/plan/phases/0/exitCriteria" to JsonArray(listOf(json("""{"key":"height","text":"Jump","rule":$value$extra}"""))),
    )

    @Test
    fun automaticConditionSurvivesPlanImportAndExport() {
        val installation = Installation()
        val state = installation.import(document(rule)).state
        val phase = state.toPlan().phases.single()
        val condition = phase.exitCriteria.single().rule!!
        assertEquals(BenchmarkRule("jump", 2, true, 12.5), condition)
        assertTrue(condition.metBy(12.5))
        assertFalse(condition.metBy(12.49))
        assertTrue(condition.copy(atLeast = false).metBy(12.49))
        val next = Installation().import(edited(resource(SNAPSHOT), "/plan/phases/0" to phase.toExchangeJson()))
        assertEquals(phase, next.state.toPlan().phases.single())
    }

    @Test
    fun refusesManualOverrideAndMalformedRules() {
        for (text in listOf(document(rule, ""","done":true"""), document("null"), document("{}"),
            document(rule.replace(":2,", ":0,")), document(rule.replace("12.5", "\"12.5\"")), document(rule.replace("jump", "../")))) {
            assertTrue(Installation().errors(text).any { it.code == ErrorCode.INVALID_VALUE })
        }
    }
}
