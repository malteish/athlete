package malteish.athlete

import android.app.Application
import android.util.Log
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.launch
import malteish.athlete.backup.BackupManager
import malteish.athlete.backup.RestoreSwitch
import malteish.athlete.morning.MorningEngine
import malteish.athlete.recording.RecordingEngine
import malteish.athlete.recording.SessionSummaries

@HiltAndroidApp
class AthleteApp : Application() {
    @Inject lateinit var engine: Lazy<RecordingEngine>

    @Inject lateinit var backups: Lazy<BackupManager>

    @Inject lateinit var summaries: Lazy<SessionSummaries>

    @Inject lateinit var plans: Lazy<malteish.athlete.plan.PlanStore>

    /** Created with the process: its recovery marks a morning measurement left by a dead process as interrupted. */
    @Inject lateinit var morning: Lazy<MorningEngine>

    internal var restoreBlocked = false
        private set

    override fun onCreate() {
        // A checked restore waits for the next start; switch it in before injection can open the database.
        restoreBlocked = !tryRestore()
        super.onCreate()
        if (!restoreBlocked) startWithData()
    }

    internal fun retryRestore(): Boolean {
        if (restoreBlocked && tryRestore()) {
            restoreBlocked = false
            startWithData()
        }
        return !restoreBlocked
    }

    private fun tryRestore(): Boolean = try {
        RestoreSwitch.applyPending(this)
        true
    } catch (e: IOException) {
        Log.e("AthleteApp", "Restore recovery is blocked", e)
        false
    }

    private fun startWithData() {
        // A new process owns no session yet; anything still marked as recording was left by a dead process.
        engine.get().startRecovery()
        morning.get()
        // The daily backup job is not kept across reboots; schedule it again on every start.
        backups.get().schedule()
        // Summaries of finished sessions computed by an older algorithm are recomputed in the background, so the
        // history and the plan never mix distances of different filter versions.
        summaries.get().startRefresh()
        // Plan weeks that ended while the app was not running are stored now, before anything can change what they
        // would record (spec 3.4).
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default).launch {
            try {
                plans.get().closeWeeks()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("AthleteApp", "Storing ended plan weeks on start failed", e)
            }
        }
    }
}
