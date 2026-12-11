package malteish.athlete.recording

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether a morning measurement is running (spec 3.11). A training session does not start meanwhile, and backup and
 * restore wait: both recordings would use the strap, and a restore restarts the app. Set by
 * [malteish.athlete.morning.MorningEngine]; kept here so the recording side needs no dependency on it.
 */
@Singleton
class MorningGate @Inject constructor() {
    @Volatile
    var running: Boolean = false
}
