package malteish.athlete.data

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction

@Dao
interface InstallRecordDao {
    @Query("SELECT * FROM install_record WHERE id = 1")
    suspend fun get(): InstallRecord?

    @Query("INSERT OR IGNORE INTO install_record (id, first_launch_utc_ms, launch_count) VALUES (1, :nowUtcMs, 0)")
    suspend fun insertIfMissing(nowUtcMs: Long)

    @Query("UPDATE install_record SET launch_count = launch_count + 1 WHERE id = 1")
    suspend fun incrementLaunchCount()

    /** Records one app launch and returns the stored state. */
    @Transaction
    suspend fun recordLaunch(nowUtcMs: Long): InstallRecord {
        insertIfMissing(nowUtcMs)
        incrementLaunchCount()
        return checkNotNull(get())
    }
}
