package malteish.athlete.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

/**
 * Single row that survives updates. It exists so that the release pipeline can be verified:
 * the launch counter must keep counting after an update installed through Obtainium.
 */
@Entity(tableName = "install_record")
data class InstallRecord(
    @PrimaryKey val id: Int = SINGLETON_ID,
    @ColumnInfo(name = "first_launch_utc_ms") val firstLaunchUtcMs: Long,
    @ColumnInfo(name = "launch_count", defaultValue = "0") val launchCount: Int,
) {
    companion object {
        const val SINGLETON_ID = 1
    }
}
