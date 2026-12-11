package malteish.athlete.training

import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

/** The worked example of docs/methods/benchmarks.md. Synthetic values. */
class BenchmarksTest {
    private val p1 = Protocol("Stange 3 cm, Arme gestreckt", "beidseitig", "Kreide", "Griff löst sich")
    private val p2 = p1.copy(setup = "Stange 4 cm, Arme gestreckt")

    private fun hang(direction: String = "higher") = Benchmarks.fromRows(
        listOf(BenchmarkRow("b", "Hängen", "s", direction, listOf("athlete:grip"), 0, false)),
        listOf(VersionRow("b", 1, p1, 0), VersionRow("b", 2, p2, 10)),
        listOf(
            ResultRow("r1", "b", 1, "2027-01-04", 38.0, null, 1),
            ResultRow("r2", "b", 1, "2027-01-11", 41.5, null, 2),
            ResultRow("r3", "b", 1, "2027-01-18", 40.0, "müde", 3),
            ResultRow("r4", "b", 2, "2027-01-25", 33.0, "neue Stange", 4),
            ResultRow("r5", "b", 2, "2027-02-01", 35.5, null, 5),
            ResultRow("bad", "b", 7, "2027-02-02", 99.0, null, 6), // unknown version: left out
        ),
    ).single()

    @Test
    fun workedExample() {
        val b = hang()
        assertEquals(2, b.current.number)
        assertEquals(listOf("r1", "r2", "r3", "r4", "r5"), b.results.map { it.id })
        // Version 1: 38 (first, best), 41.5 (best), 40 (not best).
        assertEquals(listOf(true, true, false), Benchmarks.history(b, 1).map { it.bestSoFar })
        assertEquals(41.5, Benchmarks.best(b, 1)!!.value)
        // Version 2 starts its own history: 33 is its first best although 41.5 was higher under version 1.
        assertEquals(listOf(33.0 to true, 35.5 to true), Benchmarks.history(b, 2).map { it.result.value to it.bestSoFar })
        assertEquals(35.5, Benchmarks.best(b, 2)!!.value)
    }

    @Test
    fun lowerIsBetterAndEqualsAreNotANewBest() {
        val b = hang("lower")
        assertEquals(listOf(true, false, false), Benchmarks.history(b, 1).map { it.bestSoFar })
        assertEquals(38.0, Benchmarks.best(b, 1)!!.value)
        val tie = b.copy(results = listOf(BenchmarkResult("a", 1, LocalDate.parse("2027-01-01"), 30.0, null, 1), BenchmarkResult("c", 1, LocalDate.parse("2027-01-02"), 30.0, null, 2)))
        assertEquals("a", Benchmarks.best(tie, 1)!!.id)
        assertNull(Benchmarks.best(b, 3))
    }

    @Test
    fun unreadableRowsAreLeftOut() {
        assertEquals(emptyList(), Benchmarks.fromRows(listOf(BenchmarkRow("x", "X", "s", "sideways", emptyList(), 0, false)), listOf(VersionRow("x", 1, p1, 0)), emptyList()))
        assertEquals(emptyList(), Benchmarks.fromRows(listOf(BenchmarkRow("x", "X", "s", "higher", emptyList(), 0, false)), emptyList(), emptyList()))
        assertEquals(Protocol("a", null, null, "b"), Protocol(" a ", " ", "", " b").normalised())
    }
}
