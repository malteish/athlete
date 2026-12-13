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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import malteish.athlete.R
import malteish.athlete.backup.RestoreSwitch
import malteish.athlete.data.MorningDao
import malteish.athlete.data.MorningHrSampleEntity
import malteish.athlete.data.MorningMeasurementEntity
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity
import malteish.athlete.hrv.LiveQuality
import malteish.athlete.hrv.RrNotification
import malteish.athlete.hrv.liveQuality
import malteish.athlete.recording.FlushHealth
import malteish.athlete.recording.Haptics
import malteish.athlete.recording.JournalFlusher
import malteish.athlete.recording.MonotonicClock
import malteish.athlete.recording.MorningGate
import malteish.athlete.recording.RecordingEngine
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
    /** Set only in the blind view ([malteish.athlete.morning.withoutValues]): the strap should be checked; replaces the quality figure. */
    val checkStrap: Boolean = false,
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
    private val recording: RecordingEngine,
    private val gate: MorningGate,
    private val blindMode: HrvBlindMode,
) {
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> Log.e(TAG, "morning", e) })
    val clock = MonotonicClock(System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos()) { SystemClock.elapsedRealtimeNanos() }

    private val _live = MutableStateFlow(MorningLive())
    val live: StateFlow<MorningLive> = _live.asStateFlow()

    private var active: Active? = null

    /**
     * True from the moment a measurement starts until it has ended. A training session does not start meanwhile
     * (and a measurement does not start during a session): both would use the strap, and backup and restore wait.
     */
    private var isRunning: Boolean
        get() = gate.running
        set(value) {
            gate.running = value
        }
    private val recovery: Deferred<Unit> = scope.async(Dispatchers.IO) {
        runCatching { recover() }.onFailure { Log.e(TAG, "recovery", it) }
        runCatching { repository.recomputeOutdated() }.onFailure { Log.e(TAG, "recompute", it) }
    }

    private inner class Active(val id: String, val settings: MorningSettings) {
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

    /**
     * Ends measurements left recording by a dead process and computes their result. A batch saved at or after the
     * end of the window holds everything received in it, so such a measurement is complete (the process died while
     * finishing); any other is interrupted and never valid.
     */
    private suspend fun recover() {
        for (m in dao.measurementsInState(MeasurementState.RECORDING.name)) {
            if (m.id == active?.id) continue
            val persisted = m.lastPersistedUtcMs
            if (persisted != null && persisted >= m.windowEndUtcMs) {
                dao.setState(m.id, MeasurementState.COMPLETE.name, m.windowEndUtcMs)
            } else {
                dao.setState(m.id, MeasurementState.INTERRUPTED.name, persisted ?: m.startUtcMs)
            }
            repository.computeAndStore(m.id)
        }
    }

    /**
     * Asks for a measurement to start: refused at once, with the reason as start error, while the blind-mode setting
     * is not read yet – the foreground service is then not started at all. The only way the app starts one.
     */
    fun requestStart(): Boolean =
        MorningStart.request(blindMode.mode.value, refuse = { reportStartError(context.getString(it)) }) { MorningService.start(context) }

    /**
     * Starts a measurement with the current protocol. Called by [MorningService] once it is in the foreground (which
     * [requestStart] starts only when the setting is known). Refused at once, never waiting, while it is not known.
     */
    suspend fun start(): String? = withContext(dispatcher) {
        MorningStart.run<Pair<VersionedProtocol, MorningSettings>, String>(
            mode = { blindMode.mode.value },
            lock = RestoreSwitch.recordingStart,
            gate = gate,
            clock = clock::nowUtcMs,
            refuse = { reportStartError(context.getString(it)) },
            settle = { runCatching { recovery.await() } },
            resume = { active?.id },
            blocked = {
                when {
                    recording.live.value.sessionId != null -> R.string.morning_session_running
                    RestoreSwitch.pending(context.filesDir) -> R.string.restore_pending_blocks_recording
                    else -> null
                }
            },
            prepare = { repository.currentProtocol() to prefs.load() },
            create = { (protocol, settings), blindPeriod, now -> startNew(protocol, settings, blindPeriod, now) },
            started = { active != null },
        )
    }

    /** [now] is taken after everything the start waited for, so the settling and measurement windows start now. */
    private suspend fun startNew(protocol: VersionedProtocol, settings: MorningSettings, blindPeriod: String?, now: Long): String {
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
                    blindPeriod = blindPeriod,
                ),
            )
        }
        val a = Active(id, settings)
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
        return id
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
                if (a.settings.vibrate) Haptics.once(context)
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
        isRunning = false
        _live.value = MorningLive(finishedId = a.id)
        signalEnd(a.settings)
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
            isRunning = false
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

    private fun signalEnd(settings: MorningSettings) {
        if (settings.vibrate) Haptics.alert(context)
        if (settings.sound) {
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

/** Options of the measuring screen. Not part of the method, so not versioned. */
data class MorningSettings(val vibrate: Boolean = true, val sound: Boolean = false, val keepScreenOn: Boolean = true)

/**
 * Stores [MorningSettings] in the `setting` table, so they travel with a backup like the other settings (spec 4,
 * "Einstellungen").
 */
@Singleton
class MorningPrefs @Inject constructor(private val settings: SettingDao) {
    suspend fun load(): MorningSettings = withContext(Dispatchers.IO) {
        val d = MorningSettings()
        MorningSettings(
            vibrate = get(K_VIBRATE) ?: d.vibrate,
            sound = get(K_SOUND) ?: d.sound,
            keepScreenOn = get(K_KEEP_SCREEN_ON) ?: d.keepScreenOn,
        )
    }

    suspend fun save(s: MorningSettings) = withContext(Dispatchers.IO) {
        settings.put(SettingEntity(K_VIBRATE, s.vibrate.toString()))
        settings.put(SettingEntity(K_SOUND, s.sound.toString()))
        settings.put(SettingEntity(K_KEEP_SCREEN_ON, s.keepScreenOn.toString()))
    }

    private suspend fun get(key: String): Boolean? = runCatching { settings.get(key)?.toBooleanStrictOrNull() }.getOrNull()

    private companion object {
        const val K_VIBRATE = "morning_vibrate"
        const val K_SOUND = "morning_sound"
        const val K_KEEP_SCREEN_ON = "morning_keep_screen_on"
    }
}

/**
 * The start of a morning measurement as plain rules, apart from Android (tested in BlindModeTest). A measurement
 * belongs to the blind period it is taken in (spec 3.11), so it does not start while the blind-mode setting is not
 * known yet ([BlindMode.Loading]): refused at once, never by waiting for the read.
 */
internal object MorningStart {
    /** Why a measurement cannot start now (a message), or null. */
    fun refusal(mode: BlindMode): Int? = if (mode == BlindMode.Loading) R.string.morning_wait_for_setting else null

    /** Asks for a start under [mode]: refused ([refuse]) without calling [launch] (the foreground service), or launched. */
    fun request(mode: BlindMode, refuse: (Int) -> Unit, launch: () -> Unit): Boolean {
        refusal(mode)?.let {
            refuse(it)
            return false
        }
        launch()
        return true
    }

    /**
     * Runs a start. Refused at once while the setting is not known, before anything else: [settle] does not run,
     * [lock] (shared by every recording start) is not taken and [gate] is not marked running. Otherwise, after
     * [settle], under [lock]: [resume] gives a measurement already running; [blocked] may refuse with a message; then
     * [gate] is marked running, [prepare] loads what the start needs, and only then the start time is read from
     * [clock] and [create] gets it with the blind period of the setting (known since the entry; it never becomes
     * unknown again). If [create] fails before a measurement is [started], [gate] is cleared again.
     */
    suspend fun <P, T : Any> run(
        mode: () -> BlindMode,
        lock: Mutex,
        gate: MorningGate,
        clock: () -> Long,
        refuse: (Int) -> Unit,
        settle: suspend () -> Unit,
        resume: () -> T?,
        blocked: () -> Int?,
        prepare: suspend () -> P,
        create: suspend (prepared: P, blindPeriod: String?, nowUtcMs: Long) -> T,
        started: () -> Boolean,
    ): T? {
        refusal(mode())?.let {
            refuse(it)
            return null
        }
        settle()
        return lock.withLock {
            resume()?.let { return@withLock it }
            blocked()?.let {
                refuse(it)
                return@withLock null
            }
            gate.running = true
            try {
                val prepared = prepare()
                create(prepared, (mode() as? BlindMode.On)?.period, clock())
            } catch (e: Throwable) {
                if (!started()) gate.running = false
                throw e
            }
        }
    }
}
