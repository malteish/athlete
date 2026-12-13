package malteish.athlete.recording

import android.content.Context
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import malteish.athlete.R
import malteish.athlete.backup.RestoreSwitch
import malteish.athlete.data.HrSampleEntity
import malteish.athlete.data.LocationFixEntity
import malteish.athlete.data.RawStreamEntity
import malteish.athlete.data.SessionDao
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionEventEntity
import malteish.athlete.sensor.HeartRateSensor
import malteish.athlete.sensor.SensorStream

/**
 * [planTarget]: the pinned target of a planned session (TargetVersion JSON) or of a weekly quota (QuotaTarget JSON); the
 * session is linked to it at the start.
 */
data class StartRequest(val sport: Sport, val outdoor: Boolean, val program: IntervalProgram? = null, val planTarget: String? = null)

enum class GpsState { NOT_USED, NO_PERMISSION, DISABLED, WAITING, OK, STALE }

/** What the live screen and the notification show. Times are on the engine's [MonotonicClock]. */
data class LiveState(
    val sessionId: String? = null,
    val state: SessionState? = null,
    val sport: Sport = Sport.RUNNING,
    val outdoor: Boolean = false,
    val startUtcMs: Long = 0,
    /** Active time in closed intervals; add now minus [activeSinceUtcMs] while recording. */
    val activeMsClosed: Long = 0,
    val activeSinceUtcMs: Long? = null,
    val heartRate: Int? = null,
    val heartRateUtcMs: Long? = null,
    val contact: Boolean? = null,
    val distanceM: Double = 0.0,
    val speedMps: Double? = null,
    val gps: GpsState = GpsState.NOT_USED,
    val gpsAccuracyM: Float? = null,
    val lastFixUtcMs: Long? = null,
    /** A value has waited longer than 5 s to be saved (spec 5.2: "Aufzeichnung unterbrochen"). */
    val persistLate: Boolean = false,
    /** Interval program of the session; the live screen derives step and remaining time from active time. */
    val program: IntervalProgram? = null,
    /** Index of the step last announced (equals the step count once the program is done); changes wake the notification. */
    val stepIndex: Int? = null,
    val lastPersistedUtcMs: Long? = null,
    val startError: String? = null,
    /** Set while the 60 s after a defined end of load run (recovery heart rate, spec 3.9); cleared on resume. */
    val recoveryStartUtcMs: Long? = null,
) {
    fun activeMs(nowUtcMs: Long): Long = activeMsClosed + (activeSinceUtcMs?.let { (nowUtcMs - it).coerceAtLeast(0) } ?: 0)
}

/**
 * The one active recorder (spec 5.2). Lives in the app process; [RecordingService] keeps that process in the
 * foreground while a session runs. All session state is confined to one dispatcher; saving runs on IO through
 * a [JournalFlusher], so every received value is in the database or its raw file within 5 s.
 */
@Singleton
class RecordingEngine @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dao: SessionDao,
    private val sensor: HeartRateSensor,
    private val gps: GpsLocationSource,
    private val rawStore: RawStreamStore,
    private val summaries: SessionSummaries,
    private val announcer: Announcer,
    private val morning: MorningGate,
    private val weeks: malteish.athlete.plan.StoredWeekUpdater,
) {
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> Log.e(TAG, "recorder", e) })

    /** Anchored once per process; every start and continuation records the anchor as an event (spec 5.3). */
    val clock = MonotonicClock(System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos()) { SystemClock.elapsedRealtimeNanos() }

    private val _live = MutableStateFlow(LiveState())
    val live: StateFlow<LiveState> = _live.asStateFlow()

    private var active: Active? = null
    private var recovery: Deferred<Unit>? = null

    private sealed interface Item {
        val seq: Long

        class Event(val row: SessionEventEntity) : Item { override val seq get() = row.seq }
        class Hr(val row: HrSampleEntity) : Item { override val seq get() = row.seq }
        class Location(val row: LocationFixEntity) : Item { override val seq get() = row.seq }
        class Raw(val channel: String, val settings: Map<String, String>, val frame: RawFrame) : Item { override val seq get() = frame.seq }
    }

    private inner class Active(
        val id: String,
        val sport: Sport,
        val outdoor: Boolean,
        var state: SessionState,
        val events: MutableList<TimedEvent>,
        var seq: Long,
        val track: TrackBuilder,
        val program: IntervalProgram?,
    ) {
        val journal = WriteAheadJournal<Item>()
        val flusher = JournalFlusher(journal, { SystemClock.elapsedRealtimeNanos() }, ::onHealth) { persist(id, it) }
        val jobs = mutableListOf<Job>()
        var flusherJob: Job? = null
        var sensorStreaming = false
        var gpsState = if (outdoor) GpsState.WAITING else GpsState.NOT_USED

        fun nextSeq() = ++seq

        fun event(type: EventType, detail: String? = null, utcMs: Long = clock.nowUtcMs()) {
            val elapsed = clock.nowElapsedNanos()
            val seq = nextSeq()
            events += TimedEvent(type, utcMs, seq)
            journal.append(Item.Event(SessionEventEntity(id, seq, type.name, utcMs, elapsed, detail)), elapsed)
        }

        fun onHealth(health: FlushHealth) {
            scope.launch {
                if (active !== this@Active) return@launch
                when (health) {
                    is FlushHealth.Late -> {
                        event(EventType.PERSIST_LATE, health.lastError?.let { it::class.simpleName + ": " + it.message })
                        announcer.persistLate()
                    }
                    FlushHealth.Ok -> event(EventType.PERSIST_RECOVERED)
                }
                _live.update { it.copy(persistLate = health is FlushHealth.Late) }
            }
        }
    }

    /** Marks sessions left recording by a dead process as interrupted. Called once at process start. */
    fun startRecovery() {
        if (recovery == null) recovery = scope.async(Dispatchers.IO) { recoverOrphans() }
    }

    private suspend fun awaitRecovery() {
        startRecovery()
        runCatching { recovery?.await() }
    }

    private suspend fun recoverOrphans() {
        val liveStates = SessionState.entries.filter(SessionStateMachine::isLive).map { it.name }
        for (s in dao.sessionsInStates(liveStates)) {
            if (s.id == active?.id) continue
            val seq = maxOf(s.lastSeq, rawStore.maxSeq(s.id)) + 1
            val t = s.lastPersistedUtcMs ?: s.startUtcMs
            dao.insertEvents(listOf(SessionEventEntity(s.id, seq, EventType.INTERRUPTED.name, t, -1, "state=${s.state}")))
            dao.markPersisted(s.id, seq, t)
            dao.setState(s.id, SessionState.INTERRUPTED.name, null)
        }
    }

    // Both entry points suspend while persisting. Serialize them until the session is active in memory.
    private suspend fun <T> withSessionStart(block: suspend () -> T): T = withContext(dispatcher) {
        RestoreSwitch.recordingStart.withLock { block() }
    }

    /** Starts a new session. Called by [RecordingService] after it is in the foreground. */
    suspend fun start(request: StartRequest): String? = withSessionStart {
        awaitRecovery()
        active?.let { return@withSessionStart it.id }
        if (morning.running) {
            reportStartError(context.getString(R.string.morning_busy_training))
            return@withSessionStart null
        }
        if (RestoreSwitch.pending(context.filesDir)) {
            reportStartError(context.getString(R.string.restore_pending_blocks_recording))
            return@withSessionStart null
        }
        val now = clock.nowUtcMs()
        val zone = ZoneId.systemDefault()
        val id = Uuid7.generate(now)
        val device = sensor.status.value.device
        // Started from the plan: the pinned target is attached right away (spec 3.4), in the same transaction as the
        // session. A target that cannot be read never stops a recording; the session then starts without a link.
        val link = request.planTarget?.let { json ->
            try {
                malteish.athlete.plan.PlanStore.linkRowFromJson(Uuid7.generate(now), id, "endurance", json, now)
            } catch (e: Exception) {
                Log.e(TAG, "plan link", e)
                null
            }
        }
        val session = SessionEntity(
            id = id,
            sport = request.sport.name,
            outdoor = request.outdoor,
            state = SessionState.RECORDING.name,
            startUtcMs = now,
            endUtcMs = null,
            timeZone = zone.id,
            localDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString(),
            lastSeq = 0,
            lastPersistedUtcMs = null,
            sensorId = device?.id,
            sensorName = device?.name,
            program = request.program?.encode(),
        )
        // The transaction writes both rows or neither; should the link row fail, the recording still starts unlinked.
        // A dated session another workout took meanwhile is no failure: nothing is started, and the user is told.
        if (link == null) {
            dao.insertSession(session)
        } else {
            val written = try {
                dao.insertSessionWithLink(session, link)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "plan link", e)
                dao.insertSession(session)
                true
            }
            if (!written) {
                reportStartError(context.getString(R.string.plan_session_taken))
                return@withSessionStart null
            }
        }
        val a = Active(id, request.sport, request.outdoor, SessionState.RECORDING, mutableListOf(), 0, TrackBuilder(request.sport), request.program)
        a.event(EventType.START, utcMs = now)
        a.event(EventType.CLOCK_ANCHOR, anchorDetail(), utcMs = now)
        begin(a, now)
        id
    }

    /** Continues an interrupted session; the time in between stays a gap (spec 5.2). */
    suspend fun continueSession(id: String): Boolean = withSessionStart {
        awaitRecovery()
        if (active != null) return@withSessionStart false
        if (morning.running) {
            reportStartError(context.getString(R.string.morning_busy_training))
            return@withSessionStart false
        }
        // Continuing writes into the database the staged restore will replace, just like a new session.
        if (RestoreSwitch.pending(context.filesDir)) {
            reportStartError(context.getString(R.string.restore_pending_blocks_recording))
            return@withSessionStart false
        }
        val s = dao.session(id) ?: return@withSessionStart false
        val state = SessionState.valueOf(s.state)
        val next = SessionStateMachine.next(state, SessionCommand.CONTINUE) ?: return@withSessionStart false
        val events = dao.events(id).mapNotNull { it.toTimed() }
        val sport = Sport.valueOf(s.sport)
        val track = TrackBuilder.fromStored(sport, dao.locationFixes(id).map { it.toFix() }, activeSpans(events))
        track.breakSegment()
        val seq = maxOf(s.lastSeq, rawStore.maxSeq(id))
        val program = s.program?.let { runCatching { IntervalProgram.decode(it) }.getOrNull() }
        val a = Active(id, sport, s.outdoor, next, events.toMutableList(), seq, track, program)
        val now = clock.nowUtcMs()
        a.event(EventType.CONTINUE, utcMs = now)
        a.event(EventType.CLOCK_ANCHOR, anchorDetail(), utcMs = now)
        dao.setState(id, next.name, null)
        begin(a, s.startUtcMs)
        true
    }

    /** Finishes an interrupted session at its last saved time. */
    suspend fun finishInterrupted(id: String) = withContext(dispatcher) {
        val s = dao.session(id) ?: return@withContext
        if (SessionStateMachine.next(SessionState.valueOf(s.state), SessionCommand.STOP) == null || s.id == active?.id) return@withContext
        val end = s.lastPersistedUtcMs ?: s.startUtcMs
        val seq = maxOf(s.lastSeq, rawStore.maxSeq(id)) + 1
        dao.insertEvents(listOf(SessionEventEntity(id, seq, EventType.STOP.name, end, -1, "finished after interruption")))
        dao.markPersisted(id, seq, end)
        finished(id, end)
        summaries.store(id)
    }

    /**
     * Marks the session finished. A recording dated in a plan week that was stored meanwhile (it ran past midnight on
     * the week's last day) updates that week in the same transaction (spec 3.4).
     */
    private suspend fun finished(id: String, end: Long) = weeks.finishSession(id, end)

    private fun anchorDetail(): String {
        val (utc, elapsed) = clock.anchor
        return "utcMs=$utc;elapsedNs=$elapsed"
    }

    private fun begin(a: Active, startUtcMs: Long) {
        active = a
        a.flusherJob = scope.launch(Dispatchers.IO) { a.flusher.run() }
        sensor.setRecording(true)
        a.jobs += scope.launch { sensor.heartRate.collect { onHr(a, it) } }
        a.jobs += scope.launch { sensor.raw.collect { onRaw(a, it) } }
        a.jobs += scope.launch {
            sensor.status.collect { st ->
                val streaming = SensorStream.HR in st.streams
                if (streaming && !a.sensorStreaming) a.event(EventType.SENSOR_STREAMING, st.batteryPercent?.let { "battery=$it" })
                if (!streaming && a.sensorStreaming) {
                    a.event(EventType.SENSOR_LOST, st.lastDisconnectReason)
                    announcer.sensorLost()
                    _live.update { it.copy(heartRate = null) }
                }
                a.sensorStreaming = streaming
            }
        }
        // Without a strap and without GPS nothing arrives, so nothing would be saved and a dead process would
        // lose the time since the last event. The heartbeat keeps the last-saved time within 5 s of now.
        // It pauses while saving is late, so it never claims data as saved that is still waiting.
        a.jobs += scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(HEARTBEAT_MS)
                if (!_live.value.persistLate) runCatching { dao.markPersisted(a.id, 0, clock.nowUtcMs()) }
            }
        }
        if (a.outdoor) {
            if (gps.hasPermission()) {
                a.jobs += scope.launch {
                    try {
                        gps.events().collect { onGps(a, it) }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Log.e(TAG, "GPS", e)
                        a.event(EventType.GPS_LOST, e.toString())
                        a.gpsState = GpsState.DISABLED
                        _live.update { it.copy(gps = GpsState.DISABLED) }
                    }
                }
                a.jobs += scope.launch { gpsWatchdog(a) }
            } else {
                a.gpsState = GpsState.NO_PERMISSION
            }
        }
        _live.value = LiveState(
            sessionId = a.id,
            sport = a.sport,
            outdoor = a.outdoor,
            startUtcMs = startUtcMs,
            distanceM = a.track.distanceM,
            gps = a.gpsState,
            program = a.program,
        )
        publishTimes(a)
        announcer.prepare()
        if (a.program != null) a.jobs += scope.launch { runProgram(a, a.program) }
    }

    /** Active time of the session now: closed intervals plus the open one while recording. */
    private fun activeMsNow(a: Active): Long =
        activeIntervals(a.events, openEndMs = if (a.state == SessionState.RECORDING) clock.nowUtcMs() else null).totalMs()

    /**
     * Drives the interval program on active time (spec 3.1). Runs in the recorder, which the foreground service
     * and its wake lock keep alive with the display off. Step changes are events in the journal, so they are
     * saved within 5 s like every other value; after a continued session the program picks up at the step where
     * active time stopped, because the time in between was not active.
     */
    private suspend fun runProgram(a: Active, program: IntervalProgram) {
        val tracker = CueTracker(program)
        var started = false
        while (scope.isActive && active === a) {
            if (a.state == SessionState.RECORDING || started) {
                val activeMs = activeMsNow(a)
                val cues = if (!started) tracker.start(activeMs).also { started = true } else tracker.update(activeMs)
                for (cue in cues) {
                    when (cue) {
                        is Cue.StepStarted -> a.event(EventType.STEP, stepDetail(cue.step, "start"))
                        is Cue.Resumed -> cue.position.current?.let { a.event(EventType.STEP, stepDetail(it, "resumed")) }
                        Cue.Finished -> a.event(EventType.PROGRAM_DONE)
                        is Cue.EndingSoon -> Unit
                    }
                    announcer.onCue(cue)
                }
                if (cues.isNotEmpty()) _live.update { it.copy(stepIndex = tracker.announcedIndex) }
                val next = tracker.msUntilNextCue(activeMs) ?: break
                delay(if (a.state == SessionState.RECORDING) next.coerceIn(20, PROGRAM_TICK_MS) else PROGRAM_TICK_MS)
            } else {
                // A continued session that is not recording yet; wait for it.
                delay(PROGRAM_TICK_MS)
            }
        }
    }

    private fun stepDetail(step: TimedStep, how: String) =
        "index=${step.index};movement=${step.movement.code};durationS=${step.durationMs / 1000}" +
            (if (step.rounds > 0) ";round=${step.round}/${step.rounds}" else "") + ";$how"

    private fun publishTimes(a: Active) {
        val now = clock.nowUtcMs()
        val intervals = activeIntervals(a.events)
        val openStart = if (a.state == SessionState.RECORDING) {
            a.events.lastOrNull { it.type == EventType.START || it.type == EventType.RESUME || it.type == EventType.CONTINUE }?.utcMs
        } else {
            null
        }
        _live.update {
            it.copy(
                state = a.state,
                activeMsClosed = intervals.totalMs(),
                activeSinceUtcMs = openStart?.coerceAtMost(now),
            )
        }
    }

    private fun onHr(a: Active, r: malteish.athlete.sensor.HrReading) {
        val utc = clock.toUtcMs(r.receivedElapsedNs)
        a.journal.append(Item.Hr(HrSampleEntity(a.id, a.nextSeq(), utc, r.receivedElapsedNs, r.bpm, encodeRr(r.rr1024), r.contact)), r.receivedElapsedNs)
        _live.update { it.copy(heartRate = r.bpm, heartRateUtcMs = utc, contact = r.contact) }
    }

    private fun onRaw(a: Active, b: malteish.athlete.sensor.RawBatch) {
        val frame = RawFrame(a.nextSeq(), b.receivedElapsedNs, clock.toUtcMs(b.receivedElapsedNs), b.sensorTimestampsNs, b.values)
        a.journal.append(Item.Raw(b.stream.name.lowercase(), b.settings, frame), b.receivedElapsedNs)
    }

    private fun onGps(a: Active, e: GpsEvent) {
        when (e) {
            is GpsEvent.ProviderEnabled -> {
                if (!e.enabled) {
                    if (a.gpsState != GpsState.DISABLED) a.event(EventType.GPS_LOST, "provider disabled")
                    a.gpsState = GpsState.DISABLED
                } else if (a.gpsState == GpsState.DISABLED) {
                    a.gpsState = GpsState.WAITING
                }
                _live.update { it.copy(gps = a.gpsState) }
            }
            is GpsEvent.Fix -> {
                val l = e.location
                val received = clock.nowElapsedNanos()
                val utc = clock.toUtcMs(l.elapsedRealtimeNanos)
                val row = LocationFixEntity(
                    sessionId = a.id,
                    seq = a.nextSeq(),
                    utcMs = utc,
                    elapsedNs = l.elapsedRealtimeNanos,
                    fixTimeUtcMs = l.time,
                    latitude = l.latitude,
                    longitude = l.longitude,
                    altitudeM = if (l.hasAltitude()) l.altitude else null,
                    mslAltitudeM = if (l.hasMslAltitude()) l.mslAltitudeMeters else null,
                    horizontalAccuracyM = if (l.hasAccuracy()) l.accuracy else null,
                    verticalAccuracyM = if (l.hasVerticalAccuracy()) l.verticalAccuracyMeters else null,
                    speedMps = if (l.hasSpeed()) l.speed else null,
                    speedAccuracyMps = if (l.hasSpeedAccuracy()) l.speedAccuracyMetersPerSecond else null,
                    bearingDeg = if (l.hasBearing()) l.bearing else null,
                    provider = l.provider ?: "gps",
                )
                a.journal.append(Item.Location(row), received)
                // Activity follows the fix's own time and sequence, not the state at delivery: a fix taken during a
                // pause but delivered after the resume stays paused, exactly as when the track is rebuilt later.
                a.track.add(row.toFix(), activeSpans(a.events, openEndMs = Long.MAX_VALUE))
                if (a.gpsState != GpsState.OK) a.event(EventType.GPS_FIX, row.horizontalAccuracyM?.let { "accuracyM=$it" })
                a.gpsState = GpsState.OK
                _live.update {
                    it.copy(
                        gps = GpsState.OK,
                        gpsAccuracyM = row.horizontalAccuracyM,
                        lastFixUtcMs = utc,
                        distanceM = a.track.distanceM,
                        speedMps = a.track.currentSpeedMps(utc),
                    )
                }
            }
        }
    }

    private suspend fun gpsWatchdog(a: Active) {
        while (scope.isActive) {
            delay(1_000)
            val now = clock.nowUtcMs()
            val last = _live.value.lastFixUtcMs
            if (a.gpsState == GpsState.OK && last != null && now - last > GPS_STALE_MS) {
                a.gpsState = GpsState.STALE
                a.event(EventType.GPS_LOST, "no fix for ${GPS_STALE_MS / 1000} s")
                _live.update { it.copy(gps = GpsState.STALE, speedMps = null) }
            } else if (a.gpsState == GpsState.OK) {
                _live.update { it.copy(speedMps = a.track.currentSpeedMps(now)) }
            }
        }
    }

    fun pause() = command(SessionCommand.PAUSE, EventType.PAUSE)
    fun resume() = command(SessionCommand.RESUME, EventType.RESUME)

    private fun command(command: SessionCommand, type: EventType) {
        scope.launch {
            val a = active ?: return@launch
            val next = SessionStateMachine.next(a.state, command) ?: return@launch
            a.state = next
            a.event(type)
            a.track.breakSegment()
            _live.update { it.copy(speedMps = null, recoveryStartUtcMs = null) }
            publishTimes(a)
            runCatching { dao.setState(a.id, next.name, null) }
        }
    }

    /**
     * Defines the end of load for the recovery heart rate (spec 3.9): stores a RECOVERY_START event with [posture] and
     * [mode] and pauses at the same moment, so the following 60 s are not active time. The strap keeps recording;
     * after 60 s the app requests one vibration with alarm usage because this is a user-started timer.
     * See docs/methods/recovery-hr.md. Only while recording.
     */
    fun markLoadEnd(posture: malteish.athlete.training.RecoveryPosture, mode: malteish.athlete.training.RecoveryMode) {
        scope.launch {
            val a = active ?: return@launch
            if (a.state != SessionState.RECORDING) return@launch
            val next = SessionStateMachine.next(a.state, SessionCommand.PAUSE) ?: return@launch
            val t = clock.nowUtcMs()
            a.event(EventType.RECOVERY_START, malteish.athlete.training.RecoveryMark(t, posture, mode).encode(), utcMs = t)
            a.state = next
            a.event(EventType.PAUSE, utcMs = t)
            a.track.breakSegment()
            _live.update { it.copy(speedMps = null, recoveryStartUtcMs = t) }
            publishTimes(a)
            launch {
                val deadline = t + malteish.athlete.training.RecoveryParams.AFTER_MS
                delay((deadline - clock.nowUtcMs()).coerceAtLeast(0))
                if (active === a && a.state == SessionState.PAUSED && _live.value.recoveryStartUtcMs == t) {
                    Haptics.once(context, VibrationAttributes.USAGE_ALARM)
                    withContext(Dispatchers.IO) { a.flusher.flushAll() }
                }
            }
            launch(Dispatchers.IO) { a.flusher.flushAll() }
            runCatching { dao.setState(a.id, next.name, null) }
        }
    }

    /**
     * Stops and finishes the session. Sensors and GPS are stopped first, then everything pending is saved.
     * Returns the session id, or null if nothing was running.
     */
    suspend fun stop(): String? = withContext(dispatcher) {
        val a = active ?: return@withContext null
        if (SessionStateMachine.next(a.state, SessionCommand.STOP) == null) return@withContext null
        a.jobs.forEach { it.cancel() }
        sensor.setRecording(false)
        a.state = SessionState.FINISHED
        val end = clock.nowUtcMs()
        a.event(EventType.STOP, utcMs = end)
        var saved = false
        repeat(3) { if (!saved) saved = a.flusher.flushAll().also { if (!it) delay(500) } }
        a.flusherJob?.cancelAndJoin()
        withContext(Dispatchers.IO) {
            rawStore.close(a.id)
            runCatching {
                finished(a.id, end)
                summaries.store(a.id)
            }
        }
        active = null
        _live.value = LiveState()
        announcer.release()
        a.id
    }

    /** Called by the service when it could not enter the foreground, so no session is started. */
    fun reportStartError(message: String) {
        _live.update { it.copy(startError = message) }
    }

    fun clearStartError() {
        _live.update { it.copy(startError = null) }
    }

    private suspend fun persist(sessionId: String, items: List<Item>) {
        val raws = items.filterIsInstance<Item.Raw>().groupBy { it.channel }
        val rawRows = mutableListOf<RawStreamEntity>()
        for ((channel, list) in raws) {
            rawRows += rawStore.append(sessionId, channel, list.first().settings, list.map { it.frame })
        }
        dao.persistBatch(
            sessionId = sessionId,
            events = items.filterIsInstance<Item.Event>().map { it.row },
            hr = items.filterIsInstance<Item.Hr>().map { it.row },
            fixes = items.filterIsInstance<Item.Location>().map { it.row },
            rawStreams = rawRows,
            lastSeq = items.maxOf { it.seq },
            persistedUtcMs = clock.nowUtcMs(),
        )
        _live.update { if (it.sessionId == sessionId) it.copy(lastPersistedUtcMs = clock.nowUtcMs()) else it }
    }

    private companion object {
        const val GPS_STALE_MS = 5_000L
        const val HEARTBEAT_MS = 4_000L
        const val PROGRAM_TICK_MS = 500L
        const val TAG = "RecordingEngine"
    }
}

/** Vibration for events the user must notice with the display off (spec 5.1, 5.2). */
object Haptics {
    fun once(context: Context, usage: Int = VibrationAttributes.USAGE_UNKNOWN) =
        vibrate(context, longArrayOf(0, 400), usage)

    fun alert(context: Context) = vibrate(context, longArrayOf(0, 300, 150, 300, 150, 300))

    fun vibrate(context: Context, pattern: LongArray, usage: Int = VibrationAttributes.USAGE_UNKNOWN) {
        runCatching {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
                ?.vibrate(VibrationEffect.createWaveform(pattern, -1), VibrationAttributes.createForUsage(usage))
        }
    }
}
