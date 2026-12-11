package malteish.athlete.training

import java.time.LocalDate

/*
 * Benchmarks (spec 3.4, method sheet docs/methods/benchmarks.md): freely defined tests with setup, side, equipment,
 * stop condition, measuring direction and protocol version. Results are listed; the history compares only attempts of
 * the same protocol version. No composite ability scores, no general reference values.
 */

/** Which way is better. Stored by [id]; do not rename. */
enum class Direction(val id: String) {
    HIGHER("higher"),
    LOWER("lower"),
    ;

    companion object {
        fun byId(id: String): Direction? = entries.firstOrNull { it.id == id }
    }
}

/** The protocol of one version. Texts are trimmed; empty optional texts are null. */
data class Protocol(val setup: String, val side: String?, val equipment: String?, val stopCondition: String) {
    fun normalised() = Protocol(setup.trim(), side?.trim()?.ifEmpty { null }, equipment?.trim()?.ifEmpty { null }, stopCondition.trim())
    val complete: Boolean get() = setup.isNotBlank() && stopCondition.isNotBlank()
}

data class BenchmarkVersion(val number: Int, val protocol: Protocol, val createdUtcMs: Long)

data class BenchmarkResult(val id: String, val version: Int, val date: LocalDate, val value: Double, val note: String?, val createdUtcMs: Long)

data class Benchmark(
    val id: String,
    val name: String,
    val unit: String,
    val direction: Direction,
    val abilities: List<String>,
    val createdUtcMs: Long,
    val archived: Boolean,
    /** Ascending by number; never empty. */
    val versions: List<BenchmarkVersion>,
    /** Oldest first (date, then entry time). */
    val results: List<BenchmarkResult>,
) {
    /** The newest protocol version; new results are recorded against it unless another is chosen. */
    val current: BenchmarkVersion get() = versions.last()

    fun resultsOf(version: Int): List<BenchmarkResult> = results.filter { it.version == version }
}

/** Stored rows, as the database gives them. */
data class BenchmarkRow(val id: String, val name: String, val unit: String, val direction: String, val abilities: List<String>, val createdUtcMs: Long, val archived: Boolean)
data class VersionRow(val benchmarkId: String, val version: Int, val protocol: Protocol, val createdUtcMs: Long)
data class ResultRow(val id: String, val benchmarkId: String, val version: Int, val localDate: String, val value: Double, val note: String?, val createdUtcMs: Long)

/** One point of a history: an attempt and whether it was the best so far in its version. */
data class HistoryPoint(val result: BenchmarkResult, val bestSoFar: Boolean)

object Benchmarks {
    /** Rows that cannot be read (unknown direction, no version, a bad date) are left out rather than guessed. */
    fun fromRows(benchmarks: List<BenchmarkRow>, versions: List<VersionRow>, results: List<ResultRow>): List<Benchmark> {
        val vBy = versions.groupBy { it.benchmarkId }
        val rBy = results.groupBy { it.benchmarkId }
        return benchmarks.mapNotNull { b ->
            val direction = Direction.byId(b.direction) ?: return@mapNotNull null
            val vs = vBy[b.id].orEmpty().sortedBy { it.version }.map { BenchmarkVersion(it.version, it.protocol, it.createdUtcMs) }
            if (vs.isEmpty()) return@mapNotNull null
            val known = vs.map { it.number }.toSet()
            val rs = rBy[b.id].orEmpty().mapNotNull { r ->
                val date = runCatching { LocalDate.parse(r.localDate) }.getOrNull() ?: return@mapNotNull null
                if (r.version !in known || !r.value.isFinite()) return@mapNotNull null
                BenchmarkResult(r.id, r.version, date, r.value, r.note, r.createdUtcMs)
            }.sortedWith(compareBy({ it.date }, { it.createdUtcMs }, { it.id }))
            Benchmark(b.id, b.name, b.unit, direction, b.abilities, b.createdUtcMs, b.archived, vs, rs)
        }
    }

    fun better(direction: Direction, a: Double, b: Double): Boolean = if (direction == Direction.HIGHER) a > b else a < b

    /**
     * The history of one protocol version, oldest first. Attempts of other versions are never part of it (spec 3.4:
     * "sie vergleichen nur Versuche derselben Fassung"). An attempt is the best so far when it is strictly better than
     * every earlier attempt of the same version; the first attempt is the first best.
     */
    fun history(b: Benchmark, version: Int): List<HistoryPoint> {
        var best: Double? = null
        return b.resultsOf(version).map { r ->
            val isBest = best == null || better(b.direction, r.value, best!!)
            if (isBest) best = r.value
            HistoryPoint(r, isBest)
        }
    }

    /** The best attempt of a version (the earliest one among equals); null without attempts. */
    fun best(b: Benchmark, version: Int): BenchmarkResult? = history(b, version).lastOrNull { it.bestSoFar }?.result
}
