package malteish.athlete.ui

import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailRefresherTest {
    @Test
    fun finishedSessionLoadsOnceAcrossVisits() = runTest {
        var loads = 0
        val refresher = DetailRefresher(5_000) { loads++ }
        val recording = MutableStateFlow<String?>(null)

        val visit1 = launch { refresher.run("s", recording) }
        advanceTimeBy(60_000)
        visit1.cancel()
        val visit2 = launch { refresher.run("s", recording) }
        advanceTimeBy(60_000)
        visit2.cancel()

        assertEquals(1, loads)
    }

    @Test
    fun recordingSessionRefreshesPeriodicallyAndOnceMoreWhenEnded() = runTest {
        var loads = 0
        val refresher = DetailRefresher(5_000) { loads++ }
        val recording = MutableStateFlow<String?>("s")

        val job = launch { refresher.run("s", recording) }
        runCurrent()
        assertEquals(1, loads)
        advanceTimeBy(5_001)
        assertEquals(2, loads)
        advanceTimeBy(10_000)
        assertEquals(4, loads)

        recording.value = null
        runCurrent()
        assertEquals(5, loads)
        advanceTimeBy(60_000)
        assertEquals(5, loads)
        job.cancel()
    }

    @Test
    fun otherSessionRecordingDoesNotRefresh() = runTest {
        var loads = 0
        val refresher = DetailRefresher(5_000) { loads++ }
        val job = launch { refresher.run("s", MutableStateFlow("other")) }
        advanceTimeBy(60_000)
        assertEquals(1, loads)
        job.cancel()
    }

    @Test
    fun noRefreshWhileNotVisibleAndFinalLoadAfterEndingInBackground() = runTest {
        var loads = 0
        val refresher = DetailRefresher(5_000) { loads++ }
        val recording = MutableStateFlow<String?>("s")

        val visible = launch { refresher.run("s", recording) }
        advanceTimeBy(1_000)
        assertEquals(1, loads)
        visible.cancel()

        // In the background: no refreshes, and the recording ends.
        advanceTimeBy(60_000)
        assertEquals(1, loads)
        recording.value = null

        val back = launch { refresher.run("s", recording) }
        runCurrent()
        assertEquals(2, loads)
        advanceTimeBy(60_000)
        assertEquals(2, loads)
        back.cancel()
    }

    @Test
    fun loadsDoNotOverlapAndSlowLoadsDelayTheNext() = runTest {
        var running = 0
        var maxRunning = 0
        var loads = 0
        val refresher = DetailRefresher(5_000) {
            running++
            try {
                maxRunning = maxOf(maxRunning, running)
                delay(8_000)
                loads++
            } finally {
                running--
            }
        }
        val recording = MutableStateFlow<String?>("s")
        val job = launch { refresher.run("s", recording) }
        advanceTimeBy(30_000)
        // Load 8 s + pause 5 s per cycle: loads finish at 8 s and 21 s.
        assertEquals(2, loads)
        // Ending the recording cancels the running load and starts the final one.
        recording.value = null
        advanceTimeBy(10_000)
        assertEquals(3, loads)
        assertEquals(1, maxRunning)
        job.cancel()
    }

    @Test
    fun cancelledLoadDoesNotCountAsLoaded() = runTest {
        var loads = 0
        val gate = CompletableDeferred<Unit>()
        val refresher = DetailRefresher(5_000) {
            if (loads == 0 && !gate.isCompleted) gate.await()
            loads++
        }
        val recording = MutableStateFlow<String?>(null)
        val first = launch { refresher.run("s", recording) }
        runCurrent()
        first.cancel()
        runCurrent()
        assertEquals(0, loads)

        gate.complete(Unit)
        val second = launch { refresher.run("s", recording) }
        runCurrent()
        assertEquals(1, loads)
        second.cancel()
    }
}
