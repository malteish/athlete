package malteish.athlete.ui.plan

import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import malteish.athlete.plan.BenchmarkRule
import malteish.athlete.plan.Criterion
import malteish.athlete.training.Benchmark
import malteish.athlete.training.BenchmarkResult
import malteish.athlete.training.BenchmarkVersion
import malteish.athlete.training.Direction
import malteish.athlete.training.Protocol
import org.junit.Test

class PhaseRulesTest {
    private val rule = BenchmarkRule("hang", 1, true, 41.5)
    private val benchmark = Benchmark(
        "hang", "Hang", "s", Direction.HIGHER, emptyList(), 0, false,
        listOf(1, 2).map { BenchmarkVersion(it, Protocol("bar", null, null, "drop"), 0) },
        listOf(38.0, 41.5, 40.0, 52.0).mapIndexed { i, value ->
            BenchmarkResult("$i", if (i < 3) 1 else 2, LocalDate.of(2026, 12, 1 + i), value, null, i.toLong())
        },
    )

    @Test
    fun checksVersionAndDirectionIncludingTiesAndMissingReferences() {
        val all = listOf(benchmark)
        assertEquals(41.5, rule.bestResult(all)?.value)
        assertTrue(rule.metBy(rule.bestResult(all)!!.value))
        assertEquals(38.0, rule.copy(atLeast = false).bestResult(all)?.value)
        assertNull(rule.copy(version = 3).bestResult(all))
        assertNull(rule.copy(benchmarkId = "other").bestResult(all))
        assertNull(rule.bestResult(listOf(benchmark.copy(results = emptyList()))))
    }

    @Test
    fun manualEditKeepsDistinctKeysAndAutomaticRules() {
        val old = listOf(Criterion("manual", "Hang"), Criterion("entry-2", "Hang", rule = rule))
        val rules = Json.decodeFromString<List<Criterion>>(ruleList(old))
        val edited = criteria("x Hang\nNew", old, "entry", rules)
        assertEquals(3, edited.map { it.key }.distinct().size)
        assertEquals(old.first().copy(done = true), edited.first())
        assertEquals(old.last(), edited.last())
    }
}
