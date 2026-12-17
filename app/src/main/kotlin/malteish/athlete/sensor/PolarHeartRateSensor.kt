package malteish.athlete.sensor

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import com.polar.androidcommunications.api.ble.model.DisInfo
import com.polar.sdk.api.PolarBleApi
import com.polar.sdk.api.PolarBleApi.PolarBleSdkFeature
import com.polar.sdk.api.PolarBleApi.PolarDeviceDataType
import com.polar.sdk.api.PolarBleApiCallback
import com.polar.sdk.api.PolarBleApiDefaultImpl
import com.polar.sdk.api.PolarBleDisconnectInfo
import com.polar.sdk.api.PolarH10OfflineExerciseApi
import com.polar.sdk.api.model.EcgSample
import com.polar.sdk.api.model.PolarHealthThermometerData
import com.polar.sdk.api.model.PolarHrData
import com.polar.sdk.api.model.PolarDeviceInfo
import com.polar.sdk.api.model.PolarSensorSetting
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import malteish.athlete.data.SensorDeviceDao
import malteish.athlete.data.SensorDeviceEntity

/**
 * Polar H10 through the Polar BLE SDK. All connection state is changed on one confined dispatcher, so SDK
 * callbacks from any thread are serialised. Streams are restarted after every reconnection (spec 5.1), because
 * the SDK reports the features as ready again.
 *
 * Heart rate is taken from [PolarBleApiCallback.hrNotificationReceived], not from `startHrStreaming`. SDK 9.0.0
 * subscribes to the heart-rate service itself on every connection, and all subscribers share one notification
 * state: when any of them ends, notifications are switched off and dropped for all of them. Restarting our own
 * subscription (the SDK reports FEATURE_HR ready twice per connection) could therefore silence heart rate for the
 * whole connection while ECG and accelerometer kept running.
 */
@Singleton
class PolarHeartRateSensor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dao: SensorDeviceDao,
) : HeartRateSensor, H10Device {
    private val confined = Dispatchers.Default.limitedParallelism(1)
    private val crashGuard: CoroutineExceptionHandler = CoroutineExceptionHandler { _, e ->
        Log.e(TAG, "sensor", e)
        scope.launch { log("Error: ${e.message ?: e::class.simpleName}") }
    }
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + confined + crashGuard)
    private val streamScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + crashGuard)

    private val _status = MutableStateFlow(SensorStatus())
    override val status: StateFlow<SensorStatus> = _status.asStateFlow()

    // Large buffers: a slow collector delays the SDK flow instead of dropping values.
    private val _heartRate = MutableSharedFlow<HrReading>(extraBufferCapacity = 256)
    override val heartRate: SharedFlow<HrReading> = _heartRate.asSharedFlow()
    private val _raw = MutableSharedFlow<RawBatch>(extraBufferCapacity = 256)
    override val raw: SharedFlow<RawBatch> = _raw.asSharedFlow()

    private val _log = MutableStateFlow<List<SensorLogEntry>>(emptyList())
    override val log: StateFlow<List<SensorLogEntry>> = _log.asStateFlow()

    // Confined state.
    @Volatile
    private var api: PolarBleApi? = null

    @Volatile // also read by the heart-rate callback
    private var remembered: RememberedSensor? = null
    private var loaded = false
    private var uiVisible = false
    private var recording = false
    private var measuring = false
    private var connectRequested = false
    private var connected = false
    private var onlineStreamingReady = false
    private var hrWatchdog: Job? = null

    // Heart-rate callback state; the SDK calls it on the main thread.
    @Volatile
    private var lastHrElapsedNs = 0L
    private val recentRrLists = ArrayDeque<List<Int>>()
    private val rawJobs = mutableMapOf<SensorStream, Job>()

    init {
        scope.launch {
            remembered = dao.remembered()?.let { RememberedSensor(it.id, it.name) }
            loaded = true
            reconcile()
        }
    }

    override fun setUiVisible(visible: Boolean) {
        scope.launch {
            uiVisible = visible
            if (visible) api?.foregroundEntered()
            reconcile()
        }
    }

    override fun setRecording(active: Boolean) {
        scope.launch {
            recording = active
            reconcile()
        }
    }

    override fun setMeasuring(active: Boolean) {
        scope.launch {
            measuring = active
            reconcile()
        }
    }

    override fun refresh() {
        scope.launch { reconcile() }
    }

    override suspend fun remember(sensor: FoundSensor) {
        dao.remember(SensorDeviceEntity(sensor.id, sensor.name, System.currentTimeMillis()))
        scope.launch {
            val previous = remembered
            if (previous != null && previous.id != sensor.id) disconnect(previous.id)
            remembered = RememberedSensor(sensor.id, sensor.name)
            _status.update { SensorStatus(device = remembered) }
            log("Remembered ${sensor.name}")
            reconcile()
        }.join()
    }

    override suspend fun forget() {
        dao.clear()
        scope.launch {
            remembered?.let { disconnect(it.id) }
            log("Forgot ${remembered?.name}")
            remembered = null
            _status.value = SensorStatus()
            reconcile()
        }.join()
    }

    override fun scan(): Flow<FoundSensor> {
        if (!hasPermissions() || !bluetoothOn()) return emptyFlow()
        return ensureApi().searchForDevice().map { FoundSensor(it.deviceId, it.name, it.rssi) }
    }

    /** Brings the connection in line with what is wanted. Runs on [confined]. */
    private fun reconcile() {
        if (!loaded) return
        val device = remembered
        if (device == null) {
            _status.value = SensorStatus()
            return
        }
        if (!hasPermissions()) {
            if (connectRequested) disconnect(device.id)
            _status.update { it.copy(device = device, connection = SensorConnection.NO_PERMISSION, streams = emptySet(), contact = null) }
            return
        }
        val api = ensureApi()
        val wanted = uiVisible || recording || measuring
        if (wanted && !bluetoothOn()) {
            if (connectRequested) disconnect(device.id)
            _status.update { it.copy(device = device, connection = SensorConnection.BLUETOOTH_OFF, streams = emptySet(), contact = null) }
            return
        }
        if (wanted && !connectRequested) {
            try {
                api.connectToDevice(device.id)
                connectRequested = true
                log("Connecting to ${device.name}")
                _status.update { it.copy(device = device, connection = SensorConnection.CONNECTING) }
            } catch (e: Exception) {
                log("Connect failed: ${e.message}")
            }
        } else if (!wanted && connectRequested) {
            disconnect(device.id)
            _status.update { it.copy(device = device, connection = SensorConnection.IDLE, streams = emptySet()) }
        } else if (!wanted) {
            _status.update { it.copy(device = device, connection = SensorConnection.IDLE) }
        }
        if (connected) updateRawStreams(device.id)
    }

    private fun disconnect(id: String) {
        stopAllStreams()
        if (connectRequested) {
            try {
                api?.disconnectFromDevice(id)
            } catch (e: Exception) {
                log("Disconnect failed: ${e.message}")
            }
        }
        connectRequested = false
        connected = false
        onlineStreamingReady = false
    }

    private fun ensureApi(): PolarBleApi = api ?: PolarBleApiDefaultImpl.defaultImplementation(context, FEATURES).also {
        it.setApiCallback(callback)
        it.setAutomaticReconnection(true)
        api = it
    }

    private fun memory(id: String): PolarH10OfflineExerciseApi {
        val s = status.value
        check(s.device?.id == id && s.memoryReady && s.connection in setOf(SensorConnection.CONNECTED, SensorConnection.STREAMING))
        return checkNotNull(api)
    }

    override suspend fun slot(id: String): H10Slot {
        val status = memory(id).requestRecordingStatus(id)
        check(status.supported)
        if (status.ongoing) return H10Slot(true, status.entryId)
        val entries = memory(id).listExercises(id).toList()
        return H10Slot(false, if (entries.isEmpty()) null else entries.singleOrNull()?.identifier.orEmpty())
    }

    override suspend fun startMemory(id: String, key: String) {
        memory(id).startRecording(id, key, PolarH10OfflineExerciseApi.RecordingInterval.INTERVAL_1S, PolarH10OfflineExerciseApi.SampleType.HR)
    }

    override suspend fun stopMemory(id: String) {
        memory(id).stopRecording(id)
    }

    private suspend fun storedEntry(id: String, key: String) =
        memory(id).listExercises(id).toList().single().also { check(it.identifier == key) }

    override suspend fun readMemory(id: String, key: String): List<Int> {
        val entry = storedEntry(id, key)
        val data = memory(id).fetchExercise(id, entry)
        check(data.recordingInterval == 1)
        return data.hrSamples
    }

    override suspend fun clearMemory(id: String, key: String) {
        val entry = storedEntry(id, key)
        memory(id).removeExercise(id, entry)
    }

    private val callback = object : PolarBleApiCallback() {
        override fun blePowerStateChanged(powered: Boolean) {
            scope.launch {
                log(if (powered) "Bluetooth on" else "Bluetooth off")
                if (!powered) {
                    connectRequested = false
                    connected = false
                    onlineStreamingReady = false
                    stopAllStreams()
                    if (remembered != null) {
                        _status.update { it.copy(connection = SensorConnection.BLUETOOTH_OFF, streams = emptySet()) }
                    }
                }
                reconcile()
            }
        }

        override fun deviceConnecting(polarDeviceInfo: PolarDeviceInfo) {
            scope.launch {
                if (!isOurs(polarDeviceInfo.deviceId)) return@launch
                _status.update {
                    val reconnecting = it.connection == SensorConnection.RECONNECTING
                    it.copy(connection = if (reconnecting) SensorConnection.RECONNECTING else SensorConnection.CONNECTING)
                }
            }
        }

        override fun deviceConnected(polarDeviceInfo: PolarDeviceInfo) {
            scope.launch {
                if (!isOurs(polarDeviceInfo.deviceId)) return@launch
                connected = true
                log("Connected")
                _status.update { it.copy(connection = SensorConnection.CONNECTED, lastDisconnectReason = null, recoveryAction = null) }
            }
        }

        override fun deviceDisconnected(polarDeviceInfo: PolarDeviceInfo, info: PolarBleDisconnectInfo) {
            scope.launch {
                if (!isOurs(polarDeviceInfo.deviceId)) return@launch
                log("Disconnected: ${info.reason}, recovery ${info.recoveryAction}, GATT status ${info.gattStatus}")
                _status.update { it.copy(lastDisconnectReason = info.reason.name, recoveryAction = info.recoveryAction.name) }
                onDisconnected()
            }
        }

        // SDK 9.0.0 calls both overloads, this one after the one above; handling is idempotent.
        @Deprecated("Superseded by the overload with PolarBleDisconnectInfo")
        override fun deviceDisconnected(polarDeviceInfo: PolarDeviceInfo) {
            scope.launch { if (isOurs(polarDeviceInfo.deviceId)) onDisconnected() }
        }

        override fun bleSdkFeatureReady(identifier: String, feature: PolarBleSdkFeature) {
            scope.launch {
                if (!isOurs(identifier)) return@launch
                when (feature) {
                    PolarBleSdkFeature.FEATURE_HR -> startHrWatchdog()
                    PolarBleSdkFeature.FEATURE_POLAR_H10_EXERCISE_RECORDING ->
                        _status.update { it.copy(memoryReady = true) }
                    PolarBleSdkFeature.FEATURE_POLAR_ONLINE_STREAMING -> {
                        onlineStreamingReady = true
                        updateRawStreams(identifier)
                    }
                    else -> Unit
                }
            }
        }

        override fun batteryLevelReceived(identifier: String, level: Int) {
            scope.launch { if (isOurs(identifier)) _status.update { it.copy(batteryPercent = level) } }
        }

        override fun disInformationReceived(identifier: String, uuid: UUID, value: String) {
            scope.launch {
                if (isOurs(identifier) && uuid == FIRMWARE_REVISION) _status.update { it.copy(firmware = value) }
            }
        }

        override fun disInformationReceived(identifier: String, disInfo: DisInfo) = Unit

        override fun hrNotificationReceived(identifier: String, data: PolarHrData.PolarHrSample) {
            if (!isOurs(identifier) || isRepeat(data.rrs)) return
            val now = SystemClock.elapsedRealtimeNanos()
            val reading = HrReading(now, data.hr, data.rrs.toIntArray(), if (data.contactStatusSupported) data.contactStatus else null)
            if (!_heartRate.tryEmit(reading)) scope.launch { log("Heart-rate sample dropped: buffer full") }
            // Contact-loss reports can carry zero bpm. Keep those visible, but do not call a zero-valued signal ready.
            val report = reading.bpm > 0 || reading.contact == false
            if (report) lastHrElapsedNs = now
            setStreamActive(SensorStream.HR, report, reading.contact.takeIf { report })
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun htsNotificationReceived(identifier: String, data: PolarHealthThermometerData) = Unit
    }

    private fun isOurs(id: String) = remembered?.id == id

    private fun onDisconnected() {
        connected = false
        onlineStreamingReady = false
        stopAllStreams()
        _status.update {
            it.copy(
                connection = if (connectRequested) SensorConnection.RECONNECTING else SensorConnection.IDLE,
                streams = emptySet(),
            )
        }
    }

    /**
     * The SDK may run two heart-rate subscriptions per connection (one from when the session opens, one after
     * service discovery), and then every notification is reported twice. Both reports carry the same RR list
     * instance, created once per notification, so its identity tells a repeat from a new notification.
     */
    private fun isRepeat(rrs: List<Int>): Boolean {
        synchronized(recentRrLists) {
            if (recentRrLists.any { it === rrs }) return true
            recentRrLists.addLast(rrs)
            if (recentRrLists.size > RECENT_HR_NOTIFICATIONS) recentRrLists.removeFirst()
            return false
        }
    }

    /** Marks heart rate as not streaming when notifications stop, and logs when they start and stop. */
    private fun startHrWatchdog() {
        if (hrWatchdog?.isActive == true) return
        hrWatchdog = streamScope.launch {
            val since = SystemClock.elapsedRealtimeNanos()
            var reported: Boolean? = null
            while (isActive) {
                delay(1_000)
                val now = SystemClock.elapsedRealtimeNanos()
                val last = lastHrElapsedNs
                val flowing = last != 0L && now - last < HR_STALE_NS
                if (!flowing) setStreamActive(SensorStream.HR, false)
                if (flowing != reported && (flowing || now - since >= HR_STALE_NS)) {
                    reported = flowing
                    scope.launch { log(if (flowing) "Heart rate arriving" else "No heart rate for ${HR_STALE_NS / 1_000_000_000} s") }
                }
            }
        }
    }

    private fun updateRawStreams(id: String) {
        if (recording && onlineStreamingReady) {
            for (stream in listOf(SensorStream.ECG, SensorStream.ACC)) {
                if (rawJobs[stream]?.isActive != true) rawJobs[stream] = startRaw(id, stream)
            }
        } else {
            rawJobs.values.forEach { it.cancel() }
            rawJobs.clear()
            _status.update { it.copy(streams = it.streams - SensorStream.ECG - SensorStream.ACC) }
        }
    }

    private fun startRaw(id: String, stream: SensorStream): Job = streamScope.launch {
        while (isActive) {
            try {
                val api = api ?: return@launch
                when (stream) {
                    SensorStream.ECG -> {
                        val setting = api.requestStreamSettings(id, PolarDeviceDataType.ECG).maxSettings()
                        val settings = describe(setting) + ("unit" to "uV")
                        scope.launch { log("ECG stream $settings") }
                        api.startEcgStreaming(id, setting).collect { data ->
                            val now = SystemClock.elapsedRealtimeNanos()
                            val samples = data.samples.filterIsInstance<EcgSample>()
                            if (samples.isNotEmpty()) {
                                _raw.emit(
                                    RawBatch(
                                        stream, now, LongArray(samples.size) { samples[it].timeStamp },
                                        listOf(IntArray(samples.size) { samples[it].voltage }), settings,
                                    ),
                                )
                            }
                            setStreamActive(stream, true)
                        }
                    }
                    SensorStream.ACC -> {
                        val setting = accSetting(api.requestStreamSettings(id, PolarDeviceDataType.ACC))
                        val settings = describe(setting) + ("unit" to "mG")
                        scope.launch { log("Accelerometer stream $settings") }
                        api.startAccStreaming(id, setting).collect { data ->
                            val now = SystemClock.elapsedRealtimeNanos()
                            val s = data.samples
                            if (s.isNotEmpty()) {
                                _raw.emit(
                                    RawBatch(
                                        stream, now, LongArray(s.size) { s[it].timeStamp },
                                        listOf(IntArray(s.size) { s[it].x }, IntArray(s.size) { s[it].y }, IntArray(s.size) { s[it].z }),
                                        settings,
                                    ),
                                )
                            }
                            setStreamActive(stream, true)
                        }
                    }
                    SensorStream.HR -> return@launch
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                scope.launch { log("${stream.name} stream ended: ${e.message ?: e::class.simpleName}") }
            }
            setStreamActive(stream, false)
            delay(RETRY_MS)
        }
    }

    private fun setStreamActive(stream: SensorStream, active: Boolean, contact: Boolean? = null) {
        _status.update { s ->
            if (active && stream == SensorStream.HR &&
                s.connection != SensorConnection.CONNECTED && s.connection != SensorConnection.STREAMING
            ) return@update s
            val streams = if (active) s.streams + stream else s.streams - stream
            val connection = when {
                s.connection == SensorConnection.CONNECTED && SensorStream.HR in streams -> SensorConnection.STREAMING
                s.connection == SensorConnection.STREAMING && SensorStream.HR !in streams -> SensorConnection.CONNECTED
                else -> s.connection
            }
            val skinContact = if (stream == SensorStream.HR) contact else s.contact
            if (streams == s.streams && connection == s.connection && skinContact == s.contact) s
            else s.copy(streams = streams, connection = connection, contact = skinContact)
        }
    }

    private fun stopAllStreams() {
        lastHrElapsedNs = 0L
        hrWatchdog?.cancel()
        hrWatchdog = null
        rawJobs.values.forEach { it.cancel() }
        rawJobs.clear()
        _status.update { it.copy(streams = emptySet(), contact = null, memoryReady = false) }
    }

    private fun hasPermissions(): Boolean = PERMISSIONS.all {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    private fun bluetoothOn(): Boolean =
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    private fun log(message: String) {
        _log.update { (it + SensorLogEntry(System.currentTimeMillis(), message)).takeLast(LOG_SIZE) }
    }

    companion object {
        val PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        private val FEATURES = setOf(
            PolarBleSdkFeature.FEATURE_HR,
            PolarBleSdkFeature.FEATURE_POLAR_H10_EXERCISE_RECORDING,
            PolarBleSdkFeature.FEATURE_BATTERY_INFO,
            PolarBleSdkFeature.FEATURE_DEVICE_INFO,
            PolarBleSdkFeature.FEATURE_POLAR_ONLINE_STREAMING,
        )
        private val FIRMWARE_REVISION: UUID = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb")
        private const val RETRY_MS = 2_000L
        private const val HR_STALE_NS = 5_000_000_000L
        private const val RECENT_HR_NOTIFICATIONS = 8
        private const val TAG = "PolarSensor"
        private const val LOG_SIZE = 40

        /** Accelerometer: 50 Hz and ±8 g where offered (see docs/formats/raw-stream-format.md for the reasoning). */
        private fun accSetting(available: PolarSensorSetting): PolarSensorSetting {
            val s = available.settings
            fun pick(type: PolarSensorSetting.SettingType, preferred: Int): Int? {
                val options = s[type] ?: return null
                return if (preferred in options) preferred else options.maxOrNull()
            }
            val chosen = buildMap {
                pick(PolarSensorSetting.SettingType.SAMPLE_RATE, 50)?.let { put(PolarSensorSetting.SettingType.SAMPLE_RATE, it) }
                pick(PolarSensorSetting.SettingType.RANGE, 8)?.let { put(PolarSensorSetting.SettingType.RANGE, it) }
                s[PolarSensorSetting.SettingType.RESOLUTION]?.maxOrNull()?.let { put(PolarSensorSetting.SettingType.RESOLUTION, it) }
                s[PolarSensorSetting.SettingType.CHANNELS]?.maxOrNull()?.let { put(PolarSensorSetting.SettingType.CHANNELS, it) }
            }
            return PolarSensorSetting(chosen)
        }

        private fun describe(setting: PolarSensorSetting): Map<String, String> =
            setting.settings.entries.associate { (type, values) ->
                when (type) {
                    PolarSensorSetting.SettingType.SAMPLE_RATE -> "sampleRateHz"
                    PolarSensorSetting.SettingType.RESOLUTION -> "resolutionBits"
                    PolarSensorSetting.SettingType.RANGE -> "rangeG"
                    PolarSensorSetting.SettingType.CHANNELS -> "channels"
                } to values.joinToString(",")
            }
    }
}
