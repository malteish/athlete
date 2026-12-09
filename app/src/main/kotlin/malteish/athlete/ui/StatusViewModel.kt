package malteish.athlete.ui

import com.polar.sdk.api.PolarBleApiDefaultImpl
import malteish.athlete.BuildConfig
import malteish.athlete.data.AppDatabase
import malteish.athlete.plan.PLAN_SCHEMA_VERSION

/** Installation facts from stage 0, now under Profile › About. The launch is counted by [AppViewModel]. */
data class StatusUiState(
    val versionName: String = BuildConfig.VERSION_NAME,
    val versionCode: Int = BuildConfig.VERSION_CODE,
    val channel: String = BuildConfig.FLAVOR,
    val databaseVersion: Int = AppDatabase.VERSION,
    val planSchemaVersion: Int = PLAN_SCHEMA_VERSION,
    val sensorSdkVersion: String = PolarBleApiDefaultImpl.versionInfo(),
    val firstLaunchUtcMs: Long? = null,
    val launchCount: Int? = null,
)
