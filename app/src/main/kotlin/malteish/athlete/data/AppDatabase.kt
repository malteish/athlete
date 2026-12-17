package malteish.athlete.data

import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

@Database(
    entities = [
        InstallRecord::class,
        SessionEntity::class,
        SessionEventEntity::class,
        HrSampleEntity::class,
        LocationFixEntity::class,
        RawStreamEntity::class,
        SessionSummaryEntity::class,
        SensorDeviceEntity::class,
        SessionCorrectionEntity::class,
        SettingEntity::class,
        MorningProtocolEntity::class,
        MorningMeasurementEntity::class,
        MorningHrSampleEntity::class,
        MorningResultEntity::class,
        StrengthExerciseEntity::class,
        StrengthWorkoutEntity::class,
        StrengthEntryEntity::class,
        StrengthSetEntity::class,
        StrengthCorrectionEntity::class,
        StrengthTemplateEntity::class,
        StrengthTemplateItemEntity::class,
        PlanRevisionEntity::class,
        PlanKeyEntity::class,
        PlanDocumentEntity::class,
        PlanLinkEntity::class,
        PlanWeekEntity::class,
        PlanAbilityEntity::class,
        GoalEntity::class,
        GoalMilestoneEntity::class,
        GoalEntryEntity::class,
        HrZoneSetEntity::class,
        RestDayEntity::class,
        FieldTestEntity::class,
        DayEntryEntity::class,
        BenchmarkEntity::class,
        BenchmarkVersionEntity::class,
        BenchmarkResultEntity::class,
    ],
    version = AppDatabase.VERSION,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun installRecordDao(): InstallRecordDao
    abstract fun sessionDao(): SessionDao
    abstract fun sensorDeviceDao(): SensorDeviceDao
    abstract fun settingDao(): SettingDao
    abstract fun morningDao(): MorningDao
    abstract fun strengthDao(): StrengthDao
    abstract fun planDao(): PlanDao
    abstract fun trainingDao(): TrainingDao
    abstract fun dayDao(): DayDao

    companion object {
        const val VERSION = 13
        const val FILE_NAME = "athlete.db"

        /** Version 1 had no launch counter. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE install_record ADD COLUMN launch_count INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Version 3 adds endurance sessions (stage 1). Only new tables; existing rows are untouched. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override suspend fun migrate(connection: SQLiteConnection) {
                MIGRATION_2_3_SQL.forEach(connection::execSQL)
            }
        }

        /**
         * Version 4 (rest of stage 1): manual sessions, interval programs, the correction layer and settings.
         * Existing sessions become "recorded, without program".
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override suspend fun migrate(connection: SQLiteConnection) {
                MIGRATION_3_4_SQL.forEach(connection::execSQL)
            }
        }

        /** Version 5 adds the morning measurement (spec 3.11). Only new tables; existing rows are untouched. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override suspend fun migrate(connection: SQLiteConnection) {
                MIGRATION_4_5_SQL.forEach(connection::execSQL)
            }
        }

        /** Version 6 adds strength training (stage 2). Only new tables; existing rows are untouched. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override suspend fun migrate(connection: SQLiteConnection) {
                MIGRATION_5_6_SQL.forEach(connection::execSQL)
            }
        }

        /** Version 7 adds plans, goals and plan links (stage 3). Only new tables; existing rows are untouched. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override suspend fun migrate(connection: SQLiteConnection) {
                MIGRATION_6_7_SQL.forEach(connection::execSQL)
            }
        }

        /** Version 8 adds zones, rest days, field tests and fallback goals (stage 4). Existing rows are untouched. */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override suspend fun migrate(connection: SQLiteConnection) {
                MIGRATION_7_8_SQL.forEach(connection::execSQL)
            }
        }

        /** Version 9 adds day entries (pause markers, day notes) and benchmarks. Only new tables. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override suspend fun migrate(connection: SQLiteConnection) {
                MIGRATION_8_9_SQL.forEach(connection::execSQL)
            }
        }

        /**
         * Version 10 adds HRV blind mode to the morning measurement: the blind period it was taken in, and the note as
         * written blind beside later edits. Existing measurements count as not blind; their notes stay as they are.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override suspend fun migrate(connection: SQLiteConnection) {
                MIGRATION_9_10_SQL.forEach(connection::execSQL)
            }
        }

        /**
         * Version 11 adds the feeling rating (1–5) to the morning measurement, kept as given blind beside later changes
         * like the note. Existing measurements have no rating.
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override suspend fun migrate(connection: SQLiteConnection) {
                MIGRATION_10_11_SQL.forEach(connection::execSQL)
            }
        }

        /**
         * Version 12 (weekly quotas, decided 2026-12-13): a plan link can point at a weekly quota instead of a dated
         * session (existing links are links to sessions), and finished plan weeks are stored in `plan_week`.
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override suspend fun migrate(connection: SQLiteConnection) {
                MIGRATION_11_12_SQL.forEach(connection::execSQL)
            }
        }

        /** Existing exercises keep the usual most-recent comparison. */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE strength_entry ADD COLUMN source_entry_id TEXT")
            }
        }

        val MIGRATIONS = arrayOf<Migration>(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10,
            MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13,
        )
    }
}

/** Must produce exactly the tables of `schemas/…/3.json`; MigrationTest checks that. */
internal val MIGRATION_2_3_SQL = listOf(
    "CREATE TABLE `session` (`id` TEXT NOT NULL, `sport` TEXT NOT NULL, `outdoor` INTEGER NOT NULL, `state` TEXT NOT NULL, `start_utc_ms` INTEGER NOT NULL, `end_utc_ms` INTEGER, `time_zone` TEXT NOT NULL, `local_date` TEXT NOT NULL, `last_seq` INTEGER NOT NULL DEFAULT 0, `last_persisted_utc_ms` INTEGER, `sensor_id` TEXT, `sensor_name` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_session_start_utc_ms` ON `session` (`start_utc_ms`)",
    "CREATE TABLE `session_event` (`session_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `type` TEXT NOT NULL, `utc_ms` INTEGER NOT NULL, `elapsed_ns` INTEGER NOT NULL, `detail` TEXT, PRIMARY KEY(`session_id`, `seq`))",
    "CREATE TABLE `hr_sample` (`session_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `utc_ms` INTEGER NOT NULL, `elapsed_ns` INTEGER NOT NULL, `bpm` INTEGER NOT NULL, `rr_1024` BLOB, `contact` INTEGER, PRIMARY KEY(`session_id`, `seq`))",
    "CREATE TABLE `location_fix` (`session_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `utc_ms` INTEGER NOT NULL, `elapsed_ns` INTEGER NOT NULL, `fix_time_utc_ms` INTEGER NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `altitude_m` REAL, `msl_altitude_m` REAL, `horizontal_accuracy_m` REAL, `vertical_accuracy_m` REAL, `speed_mps` REAL, `speed_accuracy_mps` REAL, `bearing_deg` REAL, `provider` TEXT NOT NULL, PRIMARY KEY(`session_id`, `seq`))",
    "CREATE TABLE `raw_stream` (`session_id` TEXT NOT NULL, `channel` TEXT NOT NULL, `file_name` TEXT NOT NULL, `codec` TEXT NOT NULL, `settings` TEXT NOT NULL, `frame_count` INTEGER NOT NULL, `sample_count` INTEGER NOT NULL, `byte_count` INTEGER NOT NULL, PRIMARY KEY(`session_id`, `channel`))",
    "CREATE TABLE `session_summary` (`session_id` TEXT NOT NULL, `algorithm_version` INTEGER NOT NULL, `computed_utc_ms` INTEGER NOT NULL, `elapsed_ms` INTEGER NOT NULL, `active_ms` INTEGER NOT NULL, `distance_m` REAL, `avg_hr` REAL, `max_hr` INTEGER, `hr_valid_ms` INTEGER NOT NULL, PRIMARY KEY(`session_id`))",
    "CREATE TABLE `sensor_device` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `remembered_utc_ms` INTEGER NOT NULL, PRIMARY KEY(`id`))",
)

/** Must produce exactly the tables of `schemas/…/4.json`; MigrationTest checks that. */
internal val MIGRATION_3_4_SQL = listOf(
    "ALTER TABLE `session` ADD COLUMN `manual` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `session` ADD COLUMN `program` TEXT",
    "CREATE TABLE `session_correction` (`id` TEXT NOT NULL, `session_id` TEXT NOT NULL, `field` TEXT NOT NULL, `value` TEXT, `created_utc_ms` INTEGER NOT NULL, `revoked_utc_ms` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_session_correction_session_id` ON `session_correction` (`session_id`)",
    "CREATE TABLE `setting` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
)

/** The morning-measurement tables; must match `schemas/…/5.json` (MigrationTest checks that). */
internal val MIGRATION_4_5_SQL = listOf(
    "CREATE TABLE `morning_protocol` (`version` INTEGER NOT NULL, `created_utc_ms` INTEGER NOT NULL, `posture` TEXT NOT NULL, `timing` TEXT NOT NULL, `breathing` TEXT NOT NULL, `paced_breaths_per_min` REAL, `stabilisation_s` INTEGER NOT NULL, `measurement_s` INTEGER NOT NULL, PRIMARY KEY(`version`))",
    "CREATE TABLE `morning_measurement` (`id` TEXT NOT NULL, `protocol_version` INTEGER NOT NULL, `state` TEXT NOT NULL, `start_utc_ms` INTEGER NOT NULL, `window_start_utc_ms` INTEGER NOT NULL, `window_end_utc_ms` INTEGER NOT NULL, `end_utc_ms` INTEGER, `time_zone` TEXT NOT NULL, `local_date` TEXT NOT NULL, `last_seq` INTEGER NOT NULL DEFAULT 0, `last_persisted_utc_ms` INTEGER, `sensor_id` TEXT, `sensor_name` TEXT, `note` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_morning_measurement_start_utc_ms` ON `morning_measurement` (`start_utc_ms`)",
    "CREATE TABLE `morning_hr_sample` (`measurement_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `utc_ms` INTEGER NOT NULL, `elapsed_ns` INTEGER NOT NULL, `bpm` INTEGER NOT NULL, `rr_1024` BLOB, `contact` INTEGER, PRIMARY KEY(`measurement_id`, `seq`))",
    "CREATE TABLE `morning_result` (`measurement_id` TEXT NOT NULL, `correction_version` INTEGER NOT NULL, `hrv_version` INTEGER NOT NULL, `morning_version` INTEGER NOT NULL, `computed_utc_ms` INTEGER NOT NULL, `validity` TEXT NOT NULL, `resting_hr_valid` INTEGER NOT NULL, `resting_hr_bpm` REAL, `rmssd_ms` REAL, `ln_rmssd` REAL, `sdnn_ms` REAL, `mean_nn_ms` REAL, `received_count` INTEGER NOT NULL, `analysed_count` INTEGER NOT NULL, `corrected_count` INTEGER NOT NULL, `missed_count` INTEGER NOT NULL, `extra_count` INTEGER NOT NULL, `long_count` INTEGER NOT NULL, `short_count` INTEGER NOT NULL, `removed_count` INTEGER NOT NULL, `no_contact_count` INTEGER NOT NULL, `short_segment_count` INTEGER NOT NULL, `artifact_percent` REAL, `valid_ms` REAL NOT NULL, `longest_ms` REAL NOT NULL, PRIMARY KEY(`measurement_id`))",
)

/** The strength tables; must match `schemas/…/6.json` (MigrationTest checks that). */
internal val MIGRATION_5_6_SQL = listOf(
    "CREATE TABLE `strength_exercise` (`ref` TEXT NOT NULL, `name` TEXT NOT NULL, `profile` TEXT NOT NULL, `load_convention` TEXT NOT NULL, `primary_muscles` TEXT NOT NULL, `secondary_muscles` TEXT NOT NULL, `equipment` TEXT, `variant_of` TEXT, `instructions` TEXT, `created_utc_ms` INTEGER NOT NULL, `archived` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`ref`))",
    "CREATE TABLE `strength_workout` (`id` TEXT NOT NULL, `state` TEXT NOT NULL, `start_utc_ms` INTEGER NOT NULL, `end_utc_ms` INTEGER, `time_zone` TEXT NOT NULL, `local_date` TEXT NOT NULL, `template_id` TEXT, `note` TEXT, `body_weight_g` INTEGER, `manual` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_strength_workout_start_utc_ms` ON `strength_workout` (`start_utc_ms`)",
    "CREATE TABLE `strength_entry` (`id` TEXT NOT NULL, `workout_id` TEXT NOT NULL, `position` INTEGER NOT NULL, `exercise_ref` TEXT NOT NULL, `superset_group` INTEGER, `note` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_strength_entry_workout_id` ON `strength_entry` (`workout_id`)",
    "CREATE TABLE `strength_set` (`id` TEXT NOT NULL, `workout_id` TEXT NOT NULL, `entry_id` TEXT NOT NULL, `position` INTEGER NOT NULL, `load_milli` INTEGER, `reps` INTEGER, `duration_s` INTEGER, `distance_m` INTEGER, `rir` REAL, `warmup` INTEGER NOT NULL, `drop_set` INTEGER NOT NULL, `to_failure` INTEGER NOT NULL, `confirmed_utc_ms` INTEGER NOT NULL, `added_later` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_strength_set_entry_id` ON `strength_set` (`entry_id`)",
    "CREATE INDEX `index_strength_set_workout_id` ON `strength_set` (`workout_id`)",
    "CREATE TABLE `strength_correction` (`id` TEXT NOT NULL, `workout_id` TEXT NOT NULL, `target_id` TEXT NOT NULL, `field` TEXT NOT NULL, `value` TEXT, `created_utc_ms` INTEGER NOT NULL, `revoked_utc_ms` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_strength_correction_workout_id` ON `strength_correction` (`workout_id`)",
    "CREATE TABLE `strength_template` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `note` TEXT, `created_utc_ms` INTEGER NOT NULL, `archived` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
    "CREATE TABLE `strength_template_item` (`template_id` TEXT NOT NULL, `position` INTEGER NOT NULL, `exercise_ref` TEXT NOT NULL, `superset_group` INTEGER, `sets` INTEGER NOT NULL, `load_milli` INTEGER, `reps` INTEGER, `duration_s` INTEGER, `distance_m` INTEGER, `note` TEXT, PRIMARY KEY(`template_id`, `position`))",
)

/** The plan and goal tables; must match `schemas/…/7.json` (MigrationTest checks that). */
internal val MIGRATION_6_7_SQL = listOf(
    "CREATE TABLE `plan_revision` (`plan_id` TEXT NOT NULL, `id` TEXT NOT NULL, `number` INTEGER NOT NULL, `parent_id` TEXT, `state` TEXT NOT NULL, `source` TEXT NOT NULL, `document_identity` TEXT, `created_utc_ms` INTEGER NOT NULL, PRIMARY KEY(`plan_id`, `id`))",
    "CREATE TABLE `plan_key` (`plan_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `key` TEXT NOT NULL, `internal_id` TEXT NOT NULL, PRIMARY KEY(`plan_id`, `kind`, `key`))",
    "CREATE TABLE `plan_document` (`plan_id` TEXT NOT NULL, `document_identity` TEXT NOT NULL, PRIMARY KEY(`plan_id`, `document_identity`))",
    "CREATE TABLE `plan_link` (`id` TEXT NOT NULL, `activity_id` TEXT NOT NULL, `activity_kind` TEXT NOT NULL, `plan_id` TEXT NOT NULL, `session_key` TEXT NOT NULL, `session_internal_id` TEXT NOT NULL, `target` TEXT NOT NULL, `created_utc_ms` INTEGER NOT NULL, `revoked_utc_ms` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_plan_link_activity_id` ON `plan_link` (`activity_id`)",
    "CREATE TABLE `plan_ability` (`ref` TEXT NOT NULL, `name` TEXT NOT NULL, `created_utc_ms` INTEGER NOT NULL, PRIMARY KEY(`ref`))",
    "CREATE TABLE `goal` (`key` TEXT NOT NULL, `title` TEXT NOT NULL, `type` TEXT NOT NULL, `metric` TEXT NOT NULL, `unit` TEXT NOT NULL, `direction` TEXT NOT NULL, `target_value` REAL, `window_start` TEXT, `window_end` TEXT, `required_weeks` INTEGER, `min_coverage` REAL, `event_date` TEXT, `event_details` TEXT, `notes` TEXT, `closed` INTEGER NOT NULL DEFAULT 0, `created_utc_ms` INTEGER NOT NULL, PRIMARY KEY(`key`))",
    "CREATE TABLE `goal_milestone` (`id` TEXT NOT NULL, `goal_key` TEXT NOT NULL, `title` TEXT NOT NULL, `date` TEXT NOT NULL, `target_value` REAL, `done_utc_ms` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_goal_milestone_goal_key` ON `goal_milestone` (`goal_key`)",
    "CREATE TABLE `goal_entry` (`id` TEXT NOT NULL, `goal_key` TEXT NOT NULL, `local_date` TEXT NOT NULL, `value` REAL NOT NULL, `note` TEXT, `created_utc_ms` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_goal_entry_goal_key` ON `goal_entry` (`goal_key`)",
)

/** Zones, rest days, field tests and fallback goals; must match `schemas/…/8.json` (MigrationTest checks that). */
internal val MIGRATION_7_8_SQL = listOf(
    "ALTER TABLE `goal` ADD COLUMN `fallback_key` TEXT",
    "ALTER TABLE `goal` ADD COLUMN `fallback_activated_utc_ms` INTEGER",
    "CREATE TABLE `hr_zone_set` (`id` TEXT NOT NULL, `sport` TEXT NOT NULL, `valid_from` TEXT NOT NULL, `created_utc_ms` INTEGER NOT NULL, `anchor` TEXT NOT NULL, `threshold1_bpm` INTEGER, `threshold2_bpm` INTEGER, `rest_bpm` INTEGER, `max_bpm` INTEGER, `max_source` TEXT, `age_years` INTEGER, `scheme` TEXT, `percents` TEXT NOT NULL, `upper_inclusive` INTEGER NOT NULL, `source` TEXT NOT NULL, `protocol` TEXT, PRIMARY KEY(`id`))",
    "CREATE TABLE `rest_day` (`local_date` TEXT NOT NULL, `created_utc_ms` INTEGER NOT NULL, PRIMARY KEY(`local_date`))",
    "CREATE TABLE `field_test` (`id` TEXT NOT NULL, `kind` TEXT NOT NULL, `method_version` INTEGER NOT NULL, `local_date` TEXT NOT NULL, `created_utc_ms` INTEGER NOT NULL, `source_session_id` TEXT, `inputs` TEXT NOT NULL, `note` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_field_test_kind` ON `field_test` (`kind`)",
)

/** Day entries and benchmarks; must match `schemas/…/9.json` (MigrationTest checks that). */
internal val MIGRATION_8_9_SQL = listOf(
    "CREATE TABLE `day_entry` (`local_date` TEXT NOT NULL, `pause` TEXT, `note` TEXT, `updated_utc_ms` INTEGER NOT NULL, PRIMARY KEY(`local_date`))",
    "CREATE TABLE `benchmark` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `unit` TEXT NOT NULL, `direction` TEXT NOT NULL, `abilities` TEXT NOT NULL, `created_utc_ms` INTEGER NOT NULL, `archived` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
    "CREATE TABLE `benchmark_version` (`benchmark_id` TEXT NOT NULL, `version` INTEGER NOT NULL, `setup` TEXT NOT NULL, `side` TEXT, `equipment` TEXT, `stop_condition` TEXT NOT NULL, `created_utc_ms` INTEGER NOT NULL, PRIMARY KEY(`benchmark_id`, `version`))",
    "CREATE TABLE `benchmark_result` (`id` TEXT NOT NULL, `benchmark_id` TEXT NOT NULL, `version` INTEGER NOT NULL, `local_date` TEXT NOT NULL, `value` REAL NOT NULL, `note` TEXT, `created_utc_ms` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE INDEX `index_benchmark_result_benchmark_id` ON `benchmark_result` (`benchmark_id`)",
)

/** Blind mode of the morning measurement; must match `schemas/…/10.json` (MigrationTest checks that). */
internal val MIGRATION_9_10_SQL = listOf(
    "ALTER TABLE `morning_measurement` ADD COLUMN `blind_period` TEXT",
    "ALTER TABLE `morning_measurement` ADD COLUMN `blind_note` TEXT",
    "ALTER TABLE `morning_measurement` ADD COLUMN `blind_note_utc_ms` INTEGER",
    "ALTER TABLE `morning_measurement` ADD COLUMN `note_edited_utc_ms` INTEGER",
)

/** The feeling rating of the morning measurement; must match `schemas/…/11.json` (MigrationTest checks that). */
internal val MIGRATION_10_11_SQL = listOf(
    "ALTER TABLE `morning_measurement` ADD COLUMN `feeling` INTEGER",
    "ALTER TABLE `morning_measurement` ADD COLUMN `blind_feeling` INTEGER",
    "ALTER TABLE `morning_measurement` ADD COLUMN `blind_feeling_utc_ms` INTEGER",
    "ALTER TABLE `morning_measurement` ADD COLUMN `feeling_edited_utc_ms` INTEGER",
)

/**
 * Links to weekly quotas and stored finished weeks; must match `schemas/…/12.json` (MigrationTest checks that). Version 11
 * deleted workouts without their plan links; those links point at nothing and are removed here, so a later workout
 * with the same kind and ID never takes one over.
 */
internal val MIGRATION_11_12_SQL = listOf(
    "ALTER TABLE `plan_link` ADD COLUMN `target_type` TEXT NOT NULL DEFAULT 'session'",
    "CREATE TABLE `plan_week` (`plan_id` TEXT NOT NULL, `start_date` TEXT NOT NULL, `end_date` TEXT NOT NULL, `content` TEXT NOT NULL, `closed_utc_ms` INTEGER NOT NULL, PRIMARY KEY(`plan_id`, `start_date`))",
    "DELETE FROM `plan_link` WHERE NOT ((`activity_kind` = 'endurance' AND `activity_id` IN (SELECT `id` FROM `session`)) " +
        "OR (`activity_kind` = 'strength' AND `activity_id` IN (SELECT `id` FROM `strength_workout`)))",
)
