package malteish.athlete

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import malteish.athlete.morning.MorningEngine
import malteish.athlete.recording.RecordingEngine

@HiltAndroidApp
class AthleteApp : Application() {
    @Inject lateinit var engine: RecordingEngine

    /** Created with the process: its recovery marks a morning measurement left by a dead process as interrupted. */
    @Inject lateinit var morning: MorningEngine

    override fun onCreate() {
        super.onCreate()
        // A new process owns no session yet; anything still marked as recording was left by a dead process.
        engine.startRecovery()
    }
}
