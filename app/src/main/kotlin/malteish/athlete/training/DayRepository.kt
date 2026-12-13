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
class DayRepository @Inject constructor(private val dao: DayDao, private val weeks: malteish.athlete.plan.StoredWeekUpdater) {
    fun observeDays(): Flow<List<DayEntry>> = dao.observeDays().map { rows ->
        rows.mapNotNull { r -> runCatching { LocalDate.parse(r.localDate) }.getOrNull()?.let { DayEntry(it, PauseKind.byId(r.pause), r.note) } }
    }

    /** Paused days as ISO dates, for plan-vs-actual. */
    fun observePausedDays(): Flow<Set<LocalDate>> = observeDays().map { list -> list.filter { it.pause != null }.map { it.date }.toSet() }

    suspend fun pausedDates(): Set<LocalDate> = dao.pausedDates().mapNotNull { date ->
        runCatching { LocalDate.parse(date) }.getOrNull()
    }.toSet()

    /**
     * Sets the marker and note of [date]; a day with neither is removed. Only when the day's pause state changes (paused
     * or not) is a stored plan week containing it updated, in the same transaction (spec 3.4); a note alone never
     * touches one.
     */
    suspend fun setDay(date: LocalDate, pause: PauseKind?, note: String?) = weeks.change {
        val text = note?.trim()?.ifEmpty { null }
        val wasPaused = date.toString() in dao.pausedDates()
        if (pause == null && text == null) dao.deleteDay(date.toString())
        else dao.putDay(DayEntryEntity(date.toString(), pause?.id, text, System.currentTimeMillis()))
        if (wasPaused != (date.toString() in dao.pausedDates())) day(date)
    }

    /** Marks every day from [from] to [to] (inclusive) with [pause], keeping each day's note. */
    suspend fun setPause(from: LocalDate, to: LocalDate, pause: PauseKind?) {
        val dates = generateSequence(from.takeIf { it <= to }) { date -> date.takeIf { it < to }?.plusDays(1) }
            .map { it.toString() }.toList()
        weeks.change {
            val before = dao.pausedDates().toSet()
            dao.setPause(dates, pause?.id, System.currentTimeMillis())
            val after = dao.pausedDates().toSet()
            days(dates.filter { (it in before) != (it in after) }.map(LocalDate::parse))
        }
    }

    fun observeBenchmarks(): Flow<List<Benchmark>> = combine(dao.observeBenchmarks(), dao.observeBenchmarkVersions(), dao.observeBenchmarkResults()) { b, v, r ->
        Benchmarks.fromRows(b.map { it.toRow() }, v.map { it.toRow() }, r.map { it.toRow() })
    }

    /** A new benchmark with its first protocol version. */
    suspend fun addBenchmark(name: String, unit: String, direction: Direction, abilities: List<String>, protocol: Protocol): String {
        val now = System.currentTimeMillis()
        val id = Uuid7.generate(now)
        dao.saveBenchmark(BenchmarkEntity(id, name.trim(), unit.trim(), direction.id, abilities.joinToString(","), now), protocol.toEntity(id, now))
        return id
    }

    /** Name, abilities and archiving change in place; unit and direction stay as created. */
    suspend fun updateBenchmark(b: Benchmark, name: String, abilities: List<String>, archived: Boolean, protocol: Protocol) =
        dao.saveBenchmark(
            BenchmarkEntity(b.id, name.trim(), b.unit, b.direction.id, abilities.joinToString(","), b.createdUtcMs, archived),
            protocol.toEntity(b.id, System.currentTimeMillis()),
        )

    suspend fun addResult(b: Benchmark, version: Int, date: LocalDate, value: Double, note: String?) {
        val now = System.currentTimeMillis()
        dao.insertBenchmarkResult(BenchmarkResultEntity(Uuid7.generate(now), b.id, version, date.toString(), value, note?.trim()?.ifEmpty { null }, now))
    }

    suspend fun deleteResult(id: String) = dao.deleteBenchmarkResult(id)
}

private fun Protocol.toEntity(id: String, now: Long): BenchmarkVersionEntity {
    val p = normalised()
    return BenchmarkVersionEntity(id, 1, p.setup, p.side, p.equipment, p.stopCondition, now)
}

private fun BenchmarkEntity.toRow() = BenchmarkRow(id, name, unit, direction, abilities.split(',').map { it.trim() }.filter { it.isNotEmpty() }, createdUtcMs, archived)
private fun BenchmarkVersionEntity.toRow() = VersionRow(benchmarkId, version, Protocol(setup, side, equipment, stopCondition), createdUtcMs)
private fun BenchmarkResultEntity.toRow() = ResultRow(id, benchmarkId, version, localDate, value, note, createdUtcMs)
