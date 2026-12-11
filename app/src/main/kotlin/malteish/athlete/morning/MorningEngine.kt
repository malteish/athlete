package malteish.athlete.morning

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import malteish.athlete.data.MorningDao
import malteish.athlete.data.MorningHrSampleEntity
import malteish.athlete.data.MorningMeasurementEntity
import malteish.athlete.hrv.LiveQuality
import malteish.athlete.hrv.RrNotification
import malteish.athlete.hrv.liveQuality
import malteish.athlete.recording.FlushHealth
import malteish.athlete.recording.Haptics
import malteish.athlete.recording.JournalFlusher
import malteish.athlete.recording.MonotonicClock
import malteish.athlete.recording.Uuid7
import malteish.athlete.recording.WriteAheadJournal
import malteish.athlete.recording.encodeRr
import malteish.athlete.sensor.HeartRateSensor
import malteish.athlete.sensor.HrReading

enum class MorningPhase { IDLE, STABILISING, MEASURING }

/** What the measuring screen and the notification show. Times are on the engine's [clock]. */
data class MorningLive(
    val measurementId: String? = null,
    val phase: MorningPhase = MorningPhase.IDLE,
    val protocol: VersionedProtocol? = null,
    val startUtcMs: Long = 0,
    val windowStartUtcMs: Long = 0,
    val windowEndUtcMs: Long = 0,
    val heartRate: Int? = null,
    val heartRateUtcMs: Long? = null,
    val contact: Boolean? = null,
    /** All notifications so far, for the live tachogram and the quality figure. */
    val notifications: List<RrNotification> = emptyList(),
    /** Quality of the current phase so far. */
    val quality: LiveQuality? = null,
    val persistLate: Boolean = false,
    /** Set when a measurement has ended normally; the screen opens its result and clears it. */
    val finishedId: String? = null,
    val startError: String? = null,
)

/**
 * Runs one guided morning measurement: settling, then the measurement window, then the result. Received heart-rate
 * notifications are saved through the same write-ahead journal as sessions (spec 5.2), so a dead process loses
 * at most the last 5 s; such a measurement is kept as interrupted and is never valid. Aborting deletes it.
 * [MorningService] keeps the process in the foreground while it runs, so it survives a locked screen.
 */
@Singleton
class MorningEngine @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dao: MorningDao,
    private val repository: MorningRepository,
    private val sensor: HeartRateSensor,
    private val prefs: MorningPrefs,
) {
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> Log.e(TAG, "morning", e) })
    val clock = MonotonicClock(System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos()) { SystemClock.elapsedRealtimeNanos() }

    private val _live = MutableStateFlow(MorningLive())
    val live: StateFlow<MorningLive> = _live.asStateFlow()

    private var active: Active? = null
    private val recovery: Deferred<Unit> = scope.async(Dispatchers.IO) {
        runCatching { recover() }.onFailure { Log.e(TAG, "recovery", it) }
        runCatching { repository.recomputeOutdated() }.onFailure { Log.e(TAG, "recompute", it) }
    }

    private inner class Active(val id: String) {
        val journal = WriteAheadJournal<MorningHrSampleEntity>()
        val flusher = JournalFlusher(journal, { SystemClock.elapsedRealtimeNanos() }, ::onHealth) { persist(id, it) }
        val jobs = mutableListOf<Job>()
        var flusherJob: Job? = null
        var seq = 0L
        var ending = false
        val notifications = ArrayList<RrNotification>()

        fun onHealth(health: FlushHealth) {
            if (health is FlushHealth.Late) Haptics.alert(context)
            _live.update { it.copy(persistLate = health is FlushHealth.Late) }
        }
    }

    /** Marks measurements left recording by a dead process as interrupted and computes their (invalid) result. */
    private suspend fun recover() {
        for (m in dao.measurementsInState(MeasurementState.RECORDING.name)) {
            if (m.id == active?.id) continue
            dao.setState(m.id, MeasurementState.INTERRUPTED.name, m.lastPersistedUtcMs ?: m.startUtcMs)
            repository.computeAndStore(m.id)
        }
    }

    /** Starts a measurement with the current protocol. Called by [MorningService] once it is in the foreground. */
    suspend fun start(): String? = withContext(dispatcher) {
        runCatching { recovery.await() }
        active?.let { return@withContext it.id }
        val protocol = repository.currentProtocol()
        val now = clock.nowUtcMs()
        val zone = ZoneId.systemDefault()
        val id = Uuid7.generate(now)
        val windowStart = now + protocol.protocol.stabilisationS * 1000L
        val windowEnd = windowStart + protocol.protocol.measurementS * 1000L
        val device = sensor.status.value.device
        withContext(Dispatchers.IO) {
            dao.insertMeasurement(
                MorningMeasurementEntity(
                    id = id,
                    protocolVersion = protocol.version,
                    state = MeasurementState.RECORDING.name,
                    startUtcMs = now,
                    windowStartUtcMs = windowStart,
                    windowEndUtcMs = windowEnd,
                    endUtcMs = null,
                    timeZone = zone.id,
                    localDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString(),
                    lastSeq = 0,
                    lastPersistedUtcMs = null,
                    sensorId = device?.id,
                    sensorName = device?.name,
                    note = null,
                ),
            )
        }
        val a = Active(id)
        active = a
        sensor.setMeasuring(true)
        a.flusherJob = scope.launch(Dispatchers.IO) { a.flusher.run() }
        a.jobs += scope.launch { sensor.heartRate.collect { onHr(a, it) } }
        _live.value = MorningLive(
            measurementId = id,
            phase = if (windowStart > now) MorningPhase.STABILISING else MorningPhase.MEASURING,
            protocol = protocol,
            startUtcMs = now,
            windowStartUtcMs = windowStart,
            windowEndUtcMs = windowEnd,
        )
        a.jobs += scope.launch { runTimer(a, windowStart, windowEnd) }
        id
    }

    private suspend fun runTimer(a: Active, windowStart: Long, windowEnd: Long) {
        var signalledStart = false
        while (scope.isActive && active === a) {
            val now = clock.nowUtcMs()
            if (now >= windowEnd) {
                finish(a)
                return
            }
            val phase = if (now < windowStart) MorningPhase.STABILISING else MorningPhase.MEASURING
            if (phase == MorningPhase.MEASURING && !signalledStart && windowStart > _live.value.startUtcMs) {
                signalledStart = true
                if (prefs.vibrate) Haptics.once(context)
            }
            val from = if (phase == MorningPhase.STABILISING) _live.value.startUtcMs else windowStart
            val quality = liveQuality(a.notifications.toList(), from)
            _live.update { it.copy(phase = phase, quality = quality, notifications = a.notifications.toList()) }
            delay(1_000 - (now % 1_000).coerceIn(0, 999))
        }
    }

    private fun onHr(a: Active, r: HrReading) {
        val utc = clock.toUtcMs(r.receivedElapsedNs)
        a.journal.append(MorningHrSampleEntity(a.id, ++a.seq, utc, r.receivedElapsedNs, r.bpm, encodeRr(r.rr1024), r.contact), r.receivedElapsedNs)
        if (r.rr1024.isNotEmpty()) a.notifications += RrNotification(utc, r.rr1024, r.contact)
        _live.update { it.copy(heartRate = r.bpm, heartRateUtcMs = utc, contact = r.contact) }
    }

    private suspend fun finish(a: Active) {
        if (a.ending) return
        a.ending = true
        stopCollecting(a)
        val end = _live.value.windowEndUtcMs
        withContext(Dispatchers.IO) {
            runCatching {
                dao.setState(a.id, MeasurementState.COMPLETE.name, end)
                repository.computeAndStore(a.id)
            }.onFailure { Log.e(TAG, "finish", it) }
        }
        active = null
        _live.value = MorningLive(finishedId = a.id)
        signalEnd()
    }

    /** Aborts the running measurement; it leaves no result. */
    fun abort() {
        scope.launch {
            val a = active ?: return@launch
            if (a.ending) return@launch
            a.ending = true
            stopCollecting(a)
            withContext(Dispatchers.IO) { runCatching { dao.deleteMeasurement(a.id) } }
            active = null
            _live.value = MorningLive()
        }
    }

    private suspend fun stopCollecting(a: Active) {
        val self = currentCoroutineContext()[Job]
        a.jobs.forEach { if (it !== self) it.cancel() }
        sensor.setMeasuring(false)
        var saved = false
        repeat(3) { if (!saved) saved = a.flusher.flushAll().also { if (!it) delay(500) } }
        a.flusherJob?.cancelAndJoin()
    }

    fun clearFinished() {
        _live.update { it.copy(finishedId = null) }
    }

    fun reportStartError(message: String) {
        _live.update { it.copy(startError = message) }
    }

    fun clearStartError() {
        _live.update { it.copy(startError = null) }
    }

    private fun signalEnd() {
        if (prefs.vibrate) Haptics.alert(context)
        if (prefs.sound) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
                tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 600)
                scope.launch {
                    delay(1_000)
                    tone.release()
                }
            }
        }
    }

    private suspend fun persist(id: String, items: List<MorningHrSampleEntity>) {
        dao.persistBatch(id, items, items.maxOf { it.seq }, clock.nowUtcMs())
    }

    private companion object {
        const val TAG = "MorningEngine"
    }
}

/** Device settings of the measuring screen; not part of the method, so not versioned or backed up. */
@Singleton
class MorningPrefs @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("morning", Context.MODE_PRIVATE)

    var vibrate: Boolean
        get() = prefs.getBoolean("vibrate", true)
        set(value) = prefs.edit().putBoolean("vibrate", value).apply()

    var sound: Boolean
        get() = prefs.getBoolean("sound", false)
        set(value) = prefs.edit().putBoolean("sound", value).apply()

    var keepScreenOn: Boolean
        get() = prefs.getBoolean("keep_screen_on", true)
        set(value) = prefs.edit().putBoolean("keep_screen_on", value).apply()
}
