package malteish.athlete.recording

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Timing of the recording guarantee (spec 5.2): every received value is saved within [deadlineNanos]
 * of its receipt, even if no further value follows.
 *
 * A batch is written once its oldest value is [batchAgeNanos] old; the flusher checks every [tickMillis].
 * Worst case without write problems: batchAge + tick + write time, i.e. about 1.3 s with the defaults.
 */
data class FlushPolicy(
    val batchAgeNanos: Long = 1_000_000_000L,
    val deadlineNanos: Long = 5_000_000_000L,
    val tickMillis: Long = 250,
    val maxBatchSize: Int = 5_000,
) {
    init {
        require(batchAgeNanos + tickMillis * 1_000_000L < deadlineNanos) { "batch age plus tick must leave room within the deadline" }
    }
}

class Batch<T> internal constructor(val items: List<T>, internal val receivedAtNanos: LongArray) {
    val oldestReceivedAtNanos: Long get() = receivedAtNanos.min()
}

/**
 * In-memory queue of received values that are not yet saved. Thread-safe.
 * A failed write puts the batch back in front, so nothing is dropped and order is kept.
 */
class WriteAheadJournal<T>(val policy: FlushPolicy = FlushPolicy()) {
    private val items = ArrayDeque<T>()
    private val times = ArrayDeque<Long>()
    private var inFlight: Batch<T>? = null

    /** Largest receipt-to-save latency of any committed value, for diagnostics and tests. */
    var worstLatencyNanos: Long = 0
        private set
    var committedCount: Long = 0
        private set
    var lastCommitNanos: Long? = null
        private set

    @Synchronized
    fun append(item: T, receivedAtNanos: Long) {
        items.addLast(item)
        times.addLast(receivedAtNanos)
    }

    @Synchronized
    fun pendingCount(): Int = items.size

    @Synchronized
    fun isFlushDue(nowNanos: Long): Boolean =
        inFlight == null && items.isNotEmpty() &&
            (nowNanos - times.first() >= policy.batchAgeNanos || items.size >= policy.maxBatchSize)

    /** Moves everything pending into one in-flight batch, or returns null if there is nothing or a batch is in flight. */
    @Synchronized
    fun take(): Batch<T>? {
        if (inFlight != null || items.isEmpty()) return null
        val batch = Batch(items.toList(), times.toLongArray())
        items.clear()
        times.clear()
        inFlight = batch
        return batch
    }

    @Synchronized
    fun commit(batch: Batch<T>, nowNanos: Long) {
        check(inFlight === batch) { "batch is not in flight" }
        inFlight = null
        val latency = nowNanos - batch.oldestReceivedAtNanos
        if (latency > worstLatencyNanos) worstLatencyNanos = latency
        committedCount += batch.items.size
        lastCommitNanos = nowNanos
    }

    @Synchronized
    fun rollback(batch: Batch<T>) {
        check(inFlight === batch) { "batch is not in flight" }
        inFlight = null
        for (i in batch.items.indices.reversed()) {
            items.addFirst(batch.items[i])
            times.addFirst(batch.receivedAtNanos[i])
        }
    }

    /** Receipt time of the oldest value that is not yet saved (pending or in flight). */
    @Synchronized
    fun oldestUnsavedNanos(): Long? {
        val a = inFlight?.oldestReceivedAtNanos
        val b = times.firstOrNull()
        return if (a == null) b else if (b == null) a else minOf(a, b)
    }

    fun isDeadlineExceeded(nowNanos: Long): Boolean =
        oldestUnsavedNanos()?.let { nowNanos - it > policy.deadlineNanos } ?: false
}

sealed interface FlushHealth {
    data object Ok : FlushHealth

    /** Some value has waited longer than the deadline; [oldestUnsavedNanos] is its receipt time. */
    data class Late(val oldestUnsavedNanos: Long, val lastError: Throwable?) : FlushHealth
}

/**
 * Drives a [WriteAheadJournal]: writes due batches through [sink] and watches the deadline independently,
 * so that a hanging write is reported while it hangs. [onHealth] is called on every change.
 */
class JournalFlusher<T>(
    private val journal: WriteAheadJournal<T>,
    private val nanoClock: () -> Long,
    private val onHealth: (FlushHealth) -> Unit = {},
    private val sink: suspend (List<T>) -> Unit,
) {
    private val mutex = Mutex()

    @Volatile
    private var lastError: Throwable? = null

    @Volatile
    var health: FlushHealth = FlushHealth.Ok
        private set

    /** Runs until cancelled. */
    suspend fun run() = coroutineScope {
        launch {
            while (isActive) {
                delay(journal.policy.tickMillis)
                updateHealth()
            }
        }
        while (isActive) {
            delay(journal.policy.tickMillis)
            if (journal.isFlushDue(nanoClock())) flushOnce()
        }
    }

    /** Writes everything pending now, e.g. before stopping. Returns false if the write failed. */
    suspend fun flushAll(): Boolean {
        while (journal.pendingCount() > 0) {
            if (!flushOnce()) return false
        }
        return true
    }

    private suspend fun flushOnce(): Boolean = mutex.withLock {
        val batch = journal.take() ?: return@withLock true
        try {
            sink(batch.items)
            journal.commit(batch, nanoClock())
            lastError = null
            updateHealth()
            true
        } catch (e: CancellationException) {
            journal.rollback(batch)
            throw e
        } catch (e: Exception) {
            journal.rollback(batch)
            lastError = e
            updateHealth()
            false
        }
    }

    private fun updateHealth() {
        val now = nanoClock()
        val next = if (journal.isDeadlineExceeded(now)) {
            FlushHealth.Late(journal.oldestUnsavedNanos() ?: now, lastError)
        } else {
            FlushHealth.Ok
        }
        val changed = (next is FlushHealth.Late) != (health is FlushHealth.Late)
        health = next
        if (changed) onHealth(next)
    }
}
