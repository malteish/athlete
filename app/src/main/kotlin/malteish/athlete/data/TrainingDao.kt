package malteish.athlete.data

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/** Zones, rest days and field tests (stage 4). */
@Dao
interface TrainingDao {
    @Query("SELECT * FROM hr_zone_set ORDER BY sport, valid_from, created_utc_ms")
    fun observeZoneSets(): Flow<List<HrZoneSetEntity>>

    @Query("SELECT * FROM hr_zone_set ORDER BY sport, valid_from, created_utc_ms")
    suspend fun zoneSets(): List<HrZoneSetEntity>

    @Insert
    suspend fun insertZoneSet(row: HrZoneSetEntity)

    @Query("DELETE FROM hr_zone_set WHERE id = :id")
    suspend fun deleteZoneSet(id: String)

    @Query("SELECT * FROM rest_day ORDER BY local_date")
    fun observeRestDays(): Flow<List<RestDayEntity>>

    @Upsert
    suspend fun putRestDay(row: RestDayEntity)

    @Query("DELETE FROM rest_day WHERE local_date = :date")
    suspend fun deleteRestDay(date: String)

    @Query("SELECT * FROM field_test ORDER BY local_date, created_utc_ms")
    fun observeFieldTests(): Flow<List<FieldTestEntity>>

    @Insert
    suspend fun insertFieldTest(row: FieldTestEntity)

    @Query("DELETE FROM field_test WHERE id = :id")
    suspend fun deleteFieldTest(id: String)
}

/** Day entries and benchmarks (version 9). */
@Dao
interface DayDao {
    @Query("SELECT * FROM day_entry ORDER BY local_date")
    fun observeDays(): Flow<List<DayEntryEntity>>

    @Query("SELECT local_date FROM day_entry WHERE pause IN ('sick', 'travel', 'pause')")
    suspend fun pausedDates(): List<String>

    /** Replace, not @Upsert: nothing refers to a day_entry row, and replace does not depend on reading SQLite's message. */
    @Insert(onConflict = androidx.room3.OnConflictStrategy.REPLACE)
    suspend fun putDay(row: DayEntryEntity)

    @Query("DELETE FROM day_entry WHERE local_date = :date")
    suspend fun deleteDay(date: String)

    @Query("SELECT * FROM day_entry WHERE local_date = :date")
    suspend fun day(date: String): DayEntryEntity?

    @Transaction
    suspend fun setPause(dates: List<String>, pause: String?, now: Long) {
        for (date in dates) {
            val note = day(date)?.note
            if (pause == null && note == null) deleteDay(date)
            else putDay(DayEntryEntity(date, pause, note, now))
        }
    }

    @Query("SELECT * FROM benchmark ORDER BY name, id")
    fun observeBenchmarks(): Flow<List<BenchmarkEntity>>

    @Query("SELECT * FROM benchmark_version ORDER BY benchmark_id, version")
    fun observeBenchmarkVersions(): Flow<List<BenchmarkVersionEntity>>

    @Query("SELECT * FROM benchmark_result ORDER BY local_date, created_utc_ms")
    fun observeBenchmarkResults(): Flow<List<BenchmarkResultEntity>>

    @Upsert
    suspend fun putBenchmark(row: BenchmarkEntity)

    @Insert
    suspend fun insertBenchmarkVersion(row: BenchmarkVersionEntity)

    @Query("SELECT * FROM benchmark_version WHERE benchmark_id = :id ORDER BY version DESC LIMIT 1")
    suspend fun latestBenchmarkVersion(id: String): BenchmarkVersionEntity?

    @Transaction
    suspend fun saveBenchmark(row: BenchmarkEntity, protocol: BenchmarkVersionEntity) {
        val latest = latestBenchmarkVersion(row.id)
        putBenchmark(row)
        val next = protocol.copy(version = (latest?.version ?: 0) + 1)
        if (latest == null || latest != protocol.copy(version = latest.version, createdUtcMs = latest.createdUtcMs)) {
            insertBenchmarkVersion(next)
        }
    }

    @Insert
    suspend fun insertBenchmarkResult(row: BenchmarkResultEntity)

    @Query("DELETE FROM benchmark_result WHERE id = :id")
    suspend fun deleteBenchmarkResult(id: String)
}
