package malteish.athlete.sensor

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The app's own sensor interface (spec 5.1). The Polar SDK sits behind it, so the rest of the app does not
 * depend on the SDK, and other straps or a simulated sensor can be added later.
 */
interface HeartRateSensor {
    val status: StateFlow<SensorStatus>
    val heartRate: SharedFlow<HrReading>
    val raw: SharedFlow<RawBatch>

    /** Recent connection events, newest last, for the sensor screen. */
    val log: StateFlow<List<SensorLogEntry>>

    /** Searches for straps; needs the nearby-devices permission and Bluetooth on. */
    fun scan(): Flow<FoundSensor>
    suspend fun remember(sensor: FoundSensor)
    suspend fun forget()

    /** The strap is kept connected while the app is visible or a recording runs. */
    fun setUiVisible(visible: Boolean)

    /** While recording, ECG and accelerometer are streamed as well. */
    fun setRecording(active: Boolean)

    /** While a morning measurement runs, the strap stays connected (heart rate and RR only). */
    fun setMeasuring(active: Boolean)

    /** Re-evaluates permissions and Bluetooth state, e.g. after the user granted a permission. */
    fun refresh()
}

data class RememberedSensor(val id: String, val name: String)

data class FoundSensor(val id: String, val name: String, val rssi: Int)

enum class SensorConnection {
    /** No strap remembered yet. */
    NOT_SET_UP,
    NO_PERMISSION,
    BLUETOOTH_OFF,

    /** Remembered, but nothing needs it right now (app in background, no recording). */
    IDLE,
    CONNECTING,

    /** Connected; data streams are being started. */
    CONNECTED,

    /** Heart rate arrives. */
    STREAMING,

    /** Connection lost; the SDK keeps trying to reconnect. */
    RECONNECTING,
}

enum class SensorStream { HR, ECG, ACC }

data class SensorStatus(
    val device: RememberedSensor? = null,
    val connection: SensorConnection = SensorConnection.NOT_SET_UP,
    val batteryPercent: Int? = null,
    val firmware: String? = null,
    val streams: Set<SensorStream> = emptySet(),
    /** Reason the SDK gave for the last disconnect, e.g. `CONNECTION_LOST`. */
    val lastDisconnectReason: String? = null,
    /** What the SDK recommends after that disconnect, e.g. `REMOVE_PAIRING_AND_PAIR_AGAIN`. */
    val recoveryAction: String? = null,
    /** Contact reported by the latest live heart-rate sample, if supported. */
    val contact: Boolean? = null,
    val memoryReady: Boolean = false,
)

/**
 * One heart-rate notification. [rr1024] holds the RR intervals in the sensor's unit of 1/1024 s, unchanged.
 * [contact] is null when the strap does not report skin contact.
 */
class HrReading(val receivedElapsedNs: Long, val bpm: Int, val rr1024: IntArray, val contact: Boolean?)

/** A batch of raw samples with the sensor's own timestamps and the settings used for the stream. */
class RawBatch(
    val stream: SensorStream,
    val receivedElapsedNs: Long,
    val sensorTimestampsNs: LongArray,
    val values: List<IntArray>,
    val settings: Map<String, String>,
)

data class SensorLogEntry(val utcMs: Long, val message: String)
