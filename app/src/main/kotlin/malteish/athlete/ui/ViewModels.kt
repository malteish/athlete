package malteish.athlete.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import malteish.athlete.R
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import malteish.athlete.backup.BackupManager
import malteish.athlete.data.AppDatabase
import malteish.athlete.data.InstallRecordDao
import malteish.athlete.data.SessionDao
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionListRow
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity
import malteish.athlete.recording.Announcer
import malteish.athlete.recording.GpsLocationSource
import malteish.athlete.morning.BlindMode
import malteish.athlete.morning.BlindNoteWriter
import malteish.athlete.morning.HrvBlindMode
import malteish.athlete.morning.MorningEngine
import malteish.athlete.recording.GpxWriter
import malteish.athlete.recording.RawStreamStore
import malteish.athlete.recording.RecordingEngine
import malteish.athlete.recording.RecordingService
import malteish.athlete.recording.SessionDetails
import malteish.athlete.recording.SessionState
import malteish.athlete.recording.SessionSummaries
import malteish.athlete.recording.StartRequest
import malteish.athlete.sensor.FoundSensor
import malteish.athlete.sensor.HeartRateSensor
import malteish.athlete.ui.morning.blindSwitchMessage

/** Activity-wide state: the running session, interrupted sessions, the session list and the launch counter. */
@HiltViewModel
class AppViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val engine: RecordingEngine,
    sensor: HeartRateSensor,
    dao: SessionDao,
    installRecordDao: InstallRecordDao,
    private val gps: GpsLocationSource,
    private val rawStore: RawStreamStore,
    private val settings: SettingDao,
    private val announcer: Announcer,
    private val backups: BackupManager,
    morning: MorningEngine,
    private val blindMode: HrvBlindMode,
    private val blindWriter: BlindNoteWriter,
) : ViewModel() {
    val live = engine.live

    /** HRV blind mode (spec 3.11), for the whole app. */
    val hrvBlind = blindMode.mode

    /**
     * Switching off stores every note and rating given while the values were hidden first, so they count as given
     * blind (spec 3.11); if that or the setting fails, the values stay hidden and a message says why.
     */
    fun setHrvBlind(on: Boolean, seen: BlindMode) {
        viewModelScope.launch {
            blindSwitchMessage(blindWriter.setBlind(on, seen))?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        }
    }

    /** Reads the blind-mode setting again now if it could not be read yet (the app came to the front). */
    fun readBlindAgain() = blindMode.readAgain()

    /** A running morning measurement; a session does not start alongside it. */
    val morningLive = morning.live
    val backupStatus = backups.status

    fun refreshBackupStatus() = backups.refresh()
    val voice = announcer.voice
    val sensorStatus = sensor.status

    val interrupted: StateFlow<List<SessionEntity>> = dao.observeSessionsInStates(listOf(SessionState.INTERRUPTED.name))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val sessions: StateFlow<List<SessionListRow>?> = dao.observeList()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _status = MutableStateFlow(StatusUiState())
    val status: StateFlow<StatusUiState> = _status.asStateFlow()

    init {
        // Counted once per activity creation, as in stage 0, so the update check keeps working.
        viewModelScope.launch {
            val record = installRecordDao.recordLaunch(System.currentTimeMillis())
            _status.update { it.copy(firstLaunchUtcMs = record.firstLaunchUtcMs, launchCount = record.launchCount) }
        }
    }

    fun nowUtcMs(): Long = engine.clock.nowUtcMs()

    fun start(request: StartRequest) {
        engine.clearStartError()
        RecordingService.start(context, request)
    }

    fun pause() = engine.pause()
    fun resume() = engine.resume()
    fun markLoadEnd(posture: malteish.athlete.training.RecoveryPosture, mode: malteish.athlete.training.RecoveryMode) = engine.markLoadEnd(posture, mode)
    suspend fun stop(): String? = engine.stop()

    fun continueSession(session: SessionEntity) {
        engine.clearStartError()
        RecordingService.continueSession(context, session.id, session.outdoor)
    }

    fun finishInterrupted(id: String) {
        viewModelScope.launch { engine.finishInterrupted(id) }
    }

    fun gpsEnabled() = gps.isEnabled()

    fun checkVoice() = announcer.checkVoice()

    suspend fun loadIntervalSetup(): IntervalSetup = withContext(Dispatchers.IO) {
        IntervalSetup.decode(runCatching { settings.get(IntervalSetup.SETTING_KEY) }.getOrNull())
    }

    fun saveIntervalSetup(setup: IntervalSetup) {
        viewModelScope.launch(Dispatchers.IO) { runCatching { settings.put(SettingEntity(IntervalSetup.SETTING_KEY, setup.encode())) } }
    }

    /** Bytes used by the database files and by raw stream files. */
    suspend fun storage(): Pair<Long, Long> = withContext(Dispatchers.IO) {
        val db = context.getDatabasePath(AppDatabase.FILE_NAME)
        val dbBytes = listOf("", "-wal", "-shm").sumOf { File(db.path + it).takeIf(File::exists)?.length() ?: 0L }
        dbBytes to rawStore.totalBytes()
    }
}

@HiltViewModel
class SessionDetailViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val summaries: SessionSummaries,
    private val dao: SessionDao,
    private val rawStore: RawStreamStore,
    private val engine: RecordingEngine,
) : ViewModel() {
    private val _details = MutableStateFlow<SessionDetails?>(null)
    private val sessionId = MutableStateFlow<String?>(null)

    /** Kept for the life of the ViewModel, so it remembers across screen visits whether its last load was final. */
    private val refreshers = mutableMapOf<String, DetailRefresher>()

    /**
     * The figures of the session given to [load]. Collecting this (only while the screen is visible, via
     * collectAsStateWithLifecycle) keeps them current: every [LIVE_REFRESH_MS] while the session is recording,
     * and once more when it has ended. The last value is kept between refreshes, so nothing flickers.
     */
    val details: StateFlow<SessionDetails?> = channelFlow {
        launch {
            sessionId.filterNotNull().collectLatest { id ->
                val refresher = refreshers.getOrPut(id) { DetailRefresher(LIVE_REFRESH_MS) { loadNow(id) } }
                refresher.run(id, engine.live.map { it.sessionId })
            }
        }
        _details.collect { send(it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)
    private val _missing = MutableStateFlow(false)
    val missing: StateFlow<Boolean> = _missing.asStateFlow()

    fun load(id: String) {
        sessionId.value = id
    }

    private suspend fun loadNow(id: String) = withContext(Dispatchers.IO) {
        val d = summaries.details(id, engine.clock.nowUtcMs())
        _details.value = d
        _missing.value = d == null
        if (d != null && d.state == SessionState.FINISHED) {
            val stored = dao.summary(id)
            if (stored == null || stored.algorithmVersion < SessionSummaries.ALGORITHM_VERSION) summaries.store(id)
        }
    }

    /** Deletes the session, its rows and raw files (spec 3.3). Refuses while it is recording. */
    suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        if (engine.live.value.sessionId == id) return@withContext false
        dao.deleteSession(id)
        rawStore.delete(id)
        File(context.cacheDir, EXPORT_DIR).listFiles()?.forEach { it.delete() }
        true
    }

    fun gpxFileName(d: SessionDetails): String {
        val zone = runCatching { ZoneId.of(d.session.timeZone) }.getOrDefault(ZoneId.systemDefault())
        val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm").withZone(zone).format(Instant.ofEpochMilli(d.session.startUtcMs))
        return "athlete_${stamp}_${d.sport.name.lowercase()}.gpx"
    }

    fun writeGpx(d: SessionDetails, out: Appendable, withHeartRate: Boolean) {
        val track = d.track ?: return
        GpxWriter.write(
            out = out,
            name = gpxFileName(d).removeSuffix(".gpx"),
            startUtcMs = d.session.startUtcMs,
            segments = track.segments,
            heartRate = if (withHeartRate) d.hr else null,
        )
    }

    /** Writes the GPX into the app cache and returns a content URI with read access for the receiving app. */
    suspend fun gpxForSharing(d: SessionDetails, withHeartRate: Boolean): Uri = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, gpxFileName(d))
        file.bufferedWriter().use { writeGpx(d, it, withHeartRate) }
        FileProvider.getUriForFile(context, context.packageName + ".files", file)
    }

    suspend fun saveGpx(d: SessionDetails, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { writeGpx(d, it, withHeartRate = true) }
        }.isSuccess
    }

    companion object {
        const val EXPORT_DIR = "exports"

        /**
         * Reload interval while the session is recording. A reload reads the session's rows from the database
         * (heart rate and GPS at about 1 Hz each) and recomputes the track; raw files are only measured, not read.
         * 5 s keeps the screen close to live at a small cost, even for sessions of several hours.
         */
        const val LIVE_REFRESH_MS = 5_000L
    }
}

@HiltViewModel
class SensorViewModel @Inject constructor(private val sensor: HeartRateSensor) : ViewModel() {
    val status = sensor.status
    val log = sensor.log
    private val _found = MutableStateFlow<List<FoundSensor>>(emptyList())
    val found: StateFlow<List<FoundSensor>> = _found.asStateFlow()
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()
    private val _scanError = MutableStateFlow<String?>(null)
    val scanError: StateFlow<String?> = _scanError.asStateFlow()
    private var scanJob: Job? = null

    fun scan() {
        scanJob?.cancel()
        _found.value = emptyList()
        _scanError.value = null
        _scanning.value = true
        scanJob = viewModelScope.launch {
            try {
                withTimeoutOrNull(SCAN_MS) {
                    sensor.scan().collect { f ->
                        _found.update { list -> (list.filterNot { it.id == f.id } + f).sortedByDescending { it.rssi } }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _scanError.value = e.message ?: e::class.simpleName
            } finally {
                _scanning.value = false
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        _scanning.value = false
    }

    fun remember(f: FoundSensor) {
        stopScan()
        viewModelScope.launch { sensor.remember(f) }
    }

    fun forget() {
        viewModelScope.launch { sensor.forget() }
    }

    fun refresh() = sensor.refresh()

    private companion object {
        const val SCAN_MS = 30_000L
    }
}
