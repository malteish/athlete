package malteish.athlete.data

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder<AppDatabase>(context, AppDatabase.FILE_NAME)
            .setDriver(BundledSQLiteDriver())
            .addMigrations(*AppDatabase.MIGRATIONS)
            .build()

    @Provides
    fun installRecordDao(database: AppDatabase): InstallRecordDao = database.installRecordDao()

    @Provides
    fun sessionDao(database: AppDatabase): SessionDao = database.sessionDao()

    @Provides
    fun settingDao(database: AppDatabase): SettingDao = database.settingDao()

    @Provides
    fun sensorDeviceDao(database: AppDatabase): SensorDeviceDao = database.sensorDeviceDao()

    @Provides
    fun morningDao(database: AppDatabase): MorningDao = database.morningDao()

    @Provides
    fun strengthDao(database: AppDatabase): StrengthDao = database.strengthDao()

    @Provides
    fun planDao(database: AppDatabase): PlanDao = database.planDao()

    @Provides
    fun trainingDao(database: AppDatabase): TrainingDao = database.trainingDao()

    @Provides
    fun dayDao(database: AppDatabase): DayDao = database.dayDao()
}
