package malteish.athlete.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.polar.sdk.api.PolarBleApiDefaultImpl
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import malteish.athlete.BuildConfig
import malteish.athlete.data.AppDatabase
import malteish.athlete.data.InstallRecordDao
import malteish.athlete.plan.PLAN_SCHEMA_VERSION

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

@HiltViewModel
class StatusViewModel @Inject constructor(
    private val installRecordDao: InstallRecordDao,
) : ViewModel() {
    private val _state = MutableStateFlow(StatusUiState())
    val state: StateFlow<StatusUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val record = installRecordDao.recordLaunch(System.currentTimeMillis())
            _state.value = _state.value.copy(
                firstLaunchUtcMs = record.firstLaunchUtcMs,
                launchCount = record.launchCount,
            )
        }
    }
}
