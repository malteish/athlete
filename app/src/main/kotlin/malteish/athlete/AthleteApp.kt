package malteish.athlete

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import malteish.athlete.backup.BackupManager
import malteish.athlete.backup.RestoreSwitch
import malteish.athlete.recording.RecordingEngine

@HiltAndroidApp
class AthleteApp : Application() {
    @Inject lateinit var engine: RecordingEngine

    @Inject lateinit var backups: BackupManager

    override fun onCreate() {
        // A checked restore waits for the next start; switch it in before injection can open the database.
        RestoreSwitch.applyPending(this)
        super.onCreate()
        // A new process owns no session yet; anything still marked as recording was left by a dead process.
        engine.startRecovery()
        // The daily backup job is not kept across reboots; schedule it again on every start.
        backups.schedule()
    }
}
