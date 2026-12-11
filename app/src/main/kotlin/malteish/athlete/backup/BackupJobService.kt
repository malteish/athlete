package malteish.athlete.backup

import android.app.job.JobParameters
import android.app.job.JobService
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import malteish.athlete.AthleteApp

/**
 * The daily automatic backup (spec 4, Sicherung 1). If a session is recording, the run is retried later by the
 * scheduler's back-off; other failures are recorded and shown, and the next daily run tries again.
 */
@AndroidEntryPoint
class BackupJobService : JobService() {
    @Inject lateinit var backups: Lazy<BackupManager>

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        if ((application as AthleteApp).restoreBlocked) return false
        scope.launch {
            val failure = runCatching { backups.get().backupNow() }.getOrElse { BackupFailure.WRITE_FAILED }
            jobFinished(params, failure == BackupFailure.RECORDING)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
