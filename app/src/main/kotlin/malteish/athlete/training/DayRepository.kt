package malteish.athlete.training

import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import malteish.athlete.data.BenchmarkEntity
import malteish.athlete.data.BenchmarkResultEntity
import malteish.athlete.data.BenchmarkVersionEntity
import malteish.athlete.data.DayDao
import malteish.athlete.data.DayEntryEntity
import malteish.athlete.plan.PauseKind
import malteish.athlete.recording.Uuid7

/** A day with a pause marker and/or a note (spec 3.11 "Tagesnotiz und Pause-Marker"). */
data class DayEntry(val date: LocalDate, val pause: PauseKind?, val note: String?)

/** Day notes, pause markers and benchmarks; all in Room, so the backup covers them. */
@Singleton
class DayRepository @Inject constructor(private val dao: DayDao) {
    fun observeDays(): Flow<List<DayEntry>> = dao.observeDays().map { rows ->
        rows.mapNotNull { r -> runCatching { LocalDate.parse(r.localDate) }.getOrNull()?.let { DayEntry(it, PauseKind.byId(r.pause), r.note) } }
    }

    /** Paused days as ISO dates, for plan-vs-actual. */
    fun observePausedDays(): Flow<Set<LocalDate>> = observeDays().map { list -> list.filter { it.pause != null }.map { it.date }.toSet() }

    /** Sets the marker and note of [date]; a day with neither is removed. */
    suspend fun setDay(date: LocalDate, pause: PauseKind?, note: String?) {
        val text = note?.trim()?.ifEmpty { null }
        if (pause == null && text == null) dao.deleteDay(date.toString())
        else dao.putDay(DayEntryEntity(date.toString(), pause?.id, text, System.currentTimeMillis()))
    }

    /** Marks every day from [from] to [to] (inclusive) with [pause], keeping each day's note. */
    suspend fun setPause(from: LocalDate, to: LocalDate, pause: PauseKind?) {
        var d = from
        while (!d.isAfter(to)) {
            val note = dao.day(d.toString())?.note
            setDay(d, pause, note)
            d = d.plusDays(1)
        }
    }

    fun observeBenchmarks(): Flow<List<Benchmark>> = combine(dao.observeBenchmarks(), dao.observeBenchmarkVersions(), dao.observeBenchmarkResults()) { b, v, r ->
        Benchmarks.fromRows(b.map { it.toRow() }, v.map { it.toRow() }, r.map { it.toRow() })
    }

    /** A new benchmark with its first protocol version. */
    suspend fun addBenchmark(name: String, unit: String, direction: Direction, abilities: List<String>, protocol: Protocol): String {
        val now = System.currentTimeMillis()
        val id = Uuid7.generate(now)
        dao.putBenchmark(BenchmarkEntity(id, name.trim(), unit.trim(), direction.id, abilities.joinToString(","), now))
        dao.insertBenchmarkVersion(protocol.toEntity(id, 1, now))
        return id
    }

    /** Name, abilities and archiving change in place; unit and direction stay as created. */
    suspend fun updateBenchmark(b: Benchmark, name: String, abilities: List<String>, archived: Boolean) =
        dao.putBenchmark(BenchmarkEntity(b.id, name.trim(), b.unit, b.direction.id, abilities.joinToString(","), b.createdUtcMs, archived))

    /** A changed protocol is a new version (spec 3.4 "Protokollfassung"); nothing is changed if it is the same. */
    suspend fun newVersion(b: Benchmark, protocol: Protocol): Int {
        if (b.current.protocol == protocol.normalised()) return b.current.number
        val number = b.versions.maxOf { it.number } + 1
        dao.insertBenchmarkVersion(protocol.toEntity(b.id, number, System.currentTimeMillis()))
        return number
    }

    suspend fun addResult(b: Benchmark, version: Int, date: LocalDate, value: Double, note: String?) {
        val now = System.currentTimeMillis()
        dao.insertBenchmarkResult(BenchmarkResultEntity(Uuid7.generate(now), b.id, version, date.toString(), value, note?.trim()?.ifEmpty { null }, now))
    }

    suspend fun deleteResult(id: String) = dao.deleteBenchmarkResult(id)
}

private fun Protocol.toEntity(id: String, number: Int, now: Long): BenchmarkVersionEntity {
    val p = normalised()
    return BenchmarkVersionEntity(id, number, p.setup, p.side, p.equipment, p.stopCondition, now)
}

private fun BenchmarkEntity.toRow() = BenchmarkRow(id, name, unit, direction, abilities.split(',').map { it.trim() }.filter { it.isNotEmpty() }, createdUtcMs, archived)
private fun BenchmarkVersionEntity.toRow() = VersionRow(benchmarkId, version, Protocol(setup, side, equipment, stopCondition), createdUtcMs)
private fun BenchmarkResultEntity.toRow() = ResultRow(id, benchmarkId, version, localDate, value, note, createdUtcMs)
