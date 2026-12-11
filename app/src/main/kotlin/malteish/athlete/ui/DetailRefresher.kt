package malteish.athlete.ui

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Decides when the session detail screen reloads its figures. [run] is meant to be active only while the
 * screen is visible:
 * - while the session is the one recording, it loads at once and then every [intervalMs];
 * - otherwise it loads only if nothing has been loaded yet, or if the last load was taken while recording
 *   (so the figures become final even if the recording ended while the screen was in the background).
 * Loads never overlap and a cancelled load does not count as loaded.
 */
internal class DetailRefresher(private val intervalMs: Long, private val load: suspend () -> Unit) {
    private val mutex = Mutex()
    private var loaded = false
    private var provisional = false

    suspend fun run(sessionId: String, recordingSessionId: Flow<String?>) {
        recordingSessionId.map { it == sessionId }.distinctUntilChanged().collectLatest { recording ->
            if (recording) {
                while (true) {
                    refresh(provisional = true)
                    delay(intervalMs)
                }
            } else if (!loaded || provisional) {
                refresh(provisional = false)
            }
        }
    }

    private suspend fun refresh(provisional: Boolean) = mutex.withLock {
        load()
        loaded = true
        this.provisional = provisional
    }
}
