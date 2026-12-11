package malteish.athlete.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/*
 * Stage 4 (spec 3.9): zones, rest days and field tests. Everything is in Room, so the database backup covers it.
 * Method sheets: docs/methods/hr-zones.md, load.md, field-tests.md.
 */

/**
 * One dated zone set for one sport. Rows are never changed by the app: a new value is a new row (spec 3.9, "nie
 * automatisch"); the user may delete a row.
 */
@Entity(tableName = "hr_zone_set")
data class HrZoneSetEntity(
    @PrimaryKey val id: String,
    /** [malteish.athlete.recording.Sport] name. */
    val sport: String,
    /** ISO local date from which the set applies. */
    @ColumnInfo(name = "valid_from") val validFrom: String,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
    /** [malteish.athlete.training.ZoneAnchor] name. */
    val anchor: String,
    @ColumnInfo(name = "threshold1_bpm") val threshold1Bpm: Int?,
    @ColumnInfo(name = "threshold2_bpm") val threshold2Bpm: Int?,
    @ColumnInfo(name = "rest_bpm") val restBpm: Int?,
    @ColumnInfo(name = "max_bpm") val maxBpm: Int?,
    /** [malteish.athlete.training.MaxSource] name. */
    @ColumnInfo(name = "max_source") val maxSource: String?,
    @ColumnInfo(name = "age_years") val ageYears: Int?,
    /** [malteish.athlete.training.FiveZoneScheme] name. */
    val scheme: String?,
    /** Own boundaries in percent, comma-separated with a decimal point; empty when unused. */
    val percents: String,
    @ColumnInfo(name = "upper_inclusive") val upperInclusive: Boolean,
    val source: String,
    val protocol: String?,
)

/** A day the user confirmed as a rest day (spec 3.9: distinguishable from a day without entry). */
@Entity(tableName = "rest_day")
data class RestDayEntity(
    @PrimaryKey @ColumnInfo(name = "local_date") val localDate: String,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
)

/**
 * One saved field test (a cancelled test is never saved). [inputs] holds what was entered as `key=value;…` with
 * values percent-encoded; results are recomputed from it with the method version [methodVersion].
 * [sourceSessionId] names the recorded session a test was taken from; it may no longer exist.
 */
@Entity(tableName = "field_test", indices = [Index("kind")])
data class FieldTestEntity(
    @PrimaryKey val id: String,
    /** [malteish.athlete.training.TestKind] name. */
    val kind: String,
    @ColumnInfo(name = "method_version") val methodVersion: Int,
    @ColumnInfo(name = "local_date") val localDate: String,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
    @ColumnInfo(name = "source_session_id") val sourceSessionId: String?,
    val inputs: String,
    val note: String?,
)

/*
 * Version 9: day entries (spec 3.11 "Tagesnotiz und Pause-Marker", 3.4) and benchmarks (spec 3.4).
 */

/**
 * One local day: a pause marker and/or a day note. [pause] is a [malteish.athlete.plan.PauseKind] id (sick, travel,
 * pause) or null; [note] is free text or null. A row with neither is deleted rather than kept.
 */
@Entity(tableName = "day_entry")
data class DayEntryEntity(
    @PrimaryKey @ColumnInfo(name = "local_date") val localDate: String,
    val pause: String?,
    val note: String?,
    @ColumnInfo(name = "updated_utc_ms") val updatedUtcMs: Long,
)

/**
 * A freely defined test (spec 3.4 "Benchmark"). The protocol lives in [BenchmarkVersionEntity]: changing setup,
 * side, equipment or stop condition makes a new version, so results of different versions are never compared.
 * [direction] is "higher" or "lower" (which way is better); [abilities] are ability refs, comma-separated.
 */
@Entity(tableName = "benchmark")
data class BenchmarkEntity(
    @PrimaryKey val id: String,
    val name: String,
    val unit: String,
    val direction: String,
    val abilities: String,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
)

/** One protocol version of a benchmark; never changed once results refer to it. */
@Entity(tableName = "benchmark_version", primaryKeys = ["benchmark_id", "version"])
data class BenchmarkVersionEntity(
    @ColumnInfo(name = "benchmark_id") val benchmarkId: String,
    val version: Int,
    val setup: String,
    val side: String?,
    val equipment: String?,
    @ColumnInfo(name = "stop_condition") val stopCondition: String,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
)

/** One attempt: value in the benchmark's unit under protocol [version]. */
@Entity(tableName = "benchmark_result", indices = [Index("benchmark_id")])
data class BenchmarkResultEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "benchmark_id") val benchmarkId: String,
    val version: Int,
    @ColumnInfo(name = "local_date") val localDate: String,
    val value: Double,
    val note: String?,
    @ColumnInfo(name = "created_utc_ms") val createdUtcMs: Long,
)
