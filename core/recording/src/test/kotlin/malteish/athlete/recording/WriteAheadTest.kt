package malteish.athlete.recording

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Checks the recording guarantee (spec 5.2) in virtual time: every received value is saved within 5 s,
 * also when nothing follows it, under load, and the guarantee breach is reported when saving hangs or fails.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WriteAheadTest {
    private val deadlineNs = FlushPolicy().deadlineNanos

    private class Saved(val item: Int, val receivedNs: Long, val savedNs: Long)

    private fun TestScope.nanos() = currentTime * 1_000_000L

    @Test
    fun singleValueWithoutSuccessorIsSavedWithinDeadline() = runTest {
        val journal = WriteAheadJournal<Pair<Int, Long>>()
        val saved = mutableListOf<Saved>()
        val flusher = JournalFlusher(journal, { nanos() }) { batch -> batch.forEach { saved += Saved(it.first, it.second, nanos()) } }
        val job = launch { flusher.run() }
        advanceTimeBy(3_000)
        journal.append(1 to nanos(), nanos())
        advanceTimeBy(10_000)
        job.cancel()
        assertEquals(1, saved.size)
        assertTrue(saved[0].savedNs - saved[0].receivedNs <= 1_250_000_000L, "saved after ${saved[0].savedNs - saved[0].receivedNs} ns")
    }

    @Test
    fun highRateStreamKeepsEveryValueWithinDeadline() = runTest {
        val journal = WriteAheadJournal<Pair<Int, Long>>()
        val saved = mutableListOf<Saved>()
        // Each write takes 200 ms of virtual time, as a slow storage would.
        val flusher = JournalFlusher(journal, { nanos() }) { batch ->
            delay(200)
            batch.forEach { saved += Saved(it.first, it.second, nanos()) }
        }
        val job = launch { flusher.run() }
        // 130 Hz ECG plus 50 Hz accelerometer plus 1 Hz heart rate for 10 minutes, in 10 ms steps.
        var n = 0
        repeat(60_000) { step ->
            val values = if (step % 100 == 0) 3 else 2
            repeat(values) { journal.append(n to nanos(), nanos()); n++ }
            advanceTimeBy(10)
        }
        advanceTimeBy(5_000)
        job.cancel()
        assertEquals(n, saved.size)
        assertEquals((0 until n).toList(), saved.map { it.item }, "order kept, nothing duplicated")
        val worst = saved.maxOf { it.savedNs - it.receivedNs }
        assertTrue(worst < deadlineNs, "worst latency $worst ns")
        assertIs<FlushHealth.Ok>(flusher.health)
    }

    @Test
    fun hangingWriteIsReportedWhileItHangs() = runTest {
        val journal = WriteAheadJournal<Int>()
        val reports = mutableListOf<Pair<Long, FlushHealth>>()
        var hang = true
        val flusher = JournalFlusher(journal, { nanos() }, onHealth = { reports += currentTime to it }) {
            while (hang) delay(100)
        }
        val job = launch { flusher.run() }
        journal.append(1, nanos())
        advanceTimeBy(5_400)
        runCurrent()
        val late = reports.single()
        assertIs<FlushHealth.Late>(late.second)
        assertTrue(late.first in 5_000..5_400, "reported at ${late.first} ms")
        hang = false
        advanceTimeBy(1_000)
        job.cancel()
        assertIs<FlushHealth.Ok>(reports.last().second)
        assertEquals(1, journal.committedCount)
    }

    @Test
    fun failedWriteKeepsValuesAndRetries() = runTest {
        val journal = WriteAheadJournal<Int>()
        val saved = mutableListOf<Int>()
        var failuresLeft = 3
        val flusher = JournalFlusher(journal, { nanos() }) { batch ->
            if (failuresLeft-- > 0) throw IOException("disk full")
            saved += batch
        }
        val job = launch { flusher.run() }
        journal.append(1, nanos())
        advanceTimeBy(300)
        journal.append(2, nanos())
        advanceTimeBy(10_000)
        job.cancel()
        assertEquals(listOf(1, 2), saved)
    }

    @Test
    fun persistentFailureIsReportedAndNothingIsLost() = runTest {
        val journal = WriteAheadJournal<Int>()
        val reports = mutableListOf<FlushHealth>()
        val flusher = JournalFlusher(journal, { nanos() }, onHealth = { reports += it }) { throw IOException("disk full") }
        val job = launch { flusher.run() }
        journal.append(7, nanos())
        advanceTimeBy(6_000)
        job.cancel()
        val late = assertIs<FlushHealth.Late>(reports.single())
        assertIs<IOException>(late.lastError)
        assertEquals(1, journal.pendingCount())
    }

    @Test
    fun flushAllWritesEverythingImmediately() = runTest {
        val journal = WriteAheadJournal<Int>()
        val saved = mutableListOf<Int>()
        val flusher = JournalFlusher(journal, { nanos() }) { saved += it }
        (1..5).forEach { journal.append(it, nanos()) }
        assertTrue(flusher.flushAll())
        assertEquals(listOf(1, 2, 3, 4, 5), saved)
    }
}
