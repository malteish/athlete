package malteish.athlete

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import malteish.athlete.backup.BackupManager
import malteish.athlete.backup.RestoreSwitch
import malteish.athlete.morning.MorningEngine
import malteish.athlete.recording.RecordingEngine

@HiltAndroidApp
class AthleteApp : Application() {
    @Inject lateinit var engine: RecordingEngine

    @Inject lateinit var backups: BackupManager

    /** Created with the process: its recovery marks a morning measurement left by a dead process as interrupted. */
    @Inject lateinit var morning: MorningEngine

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
