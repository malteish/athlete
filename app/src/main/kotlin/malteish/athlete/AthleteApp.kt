package malteish.athlete

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import malteish.athlete.recording.RecordingEngine

@HiltAndroidApp
class AthleteApp : Application() {
    @Inject lateinit var engine: RecordingEngine

    override fun onCreate() {
        super.onCreate()
        // A new process owns no session yet; anything still marked as recording was left by a dead process.
        engine.startRecovery()
    }
}
