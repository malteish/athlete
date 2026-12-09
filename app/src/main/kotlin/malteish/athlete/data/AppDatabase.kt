package malteish.athlete.data

import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

@Database(entities = [InstallRecord::class], version = AppDatabase.VERSION, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun installRecordDao(): InstallRecordDao

    companion object {
        const val VERSION = 2
        const val FILE_NAME = "athlete.db"

        /** Version 1 had no launch counter. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE install_record ADD COLUMN launch_count INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATIONS = arrayOf<Migration>(MIGRATION_1_2)
    }
}
