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
    ],
    version = AppDatabase.VERSION,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun installRecordDao(): InstallRecordDao
    abstract fun sessionDao(): SessionDao
    abstract fun sensorDeviceDao(): SensorDeviceDao
    abstract fun settingDao(): SettingDao

    companion object {
        const val VERSION = 4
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

        val MIGRATIONS = arrayOf<Migration>(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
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
