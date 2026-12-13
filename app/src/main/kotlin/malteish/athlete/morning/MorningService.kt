package malteish.athlete.morning

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import malteish.athlete.AthleteApp
import malteish.athlete.MainActivity
import malteish.athlete.R
import malteish.athlete.sensor.HeartRateSensor

/**
 * Keeps the process in the foreground and the CPU awake for the few minutes of a morning measurement, so it runs
 * on with the screen locked. Same approach as the recording service (spec 5.2): health type, plus connected
 * device for the strap; the wake lock is held only while the measurement runs.
 */
@AndroidEntryPoint
class MorningService : Service() {
    @Inject lateinit var morningEngine: Lazy<MorningEngine>

    @Inject lateinit var sensor: Lazy<HeartRateSensor>

    private val engine get() = morningEngine.get()

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> Log.e("MorningService", "service", e) },
    )
    private var wakeLock: PowerManager.WakeLock? = null
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if ((application as AthleteApp).restoreBlocked) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            // Started only by MorningEngine.requestStart, which refuses while the blind-mode setting is unread; Android
            // still needs the foreground call once the service is started, so engine.start() refuses again at once
            // (never waiting for the read) and the service stops.
            ACTION_START -> if (!running) {
                if (enterForeground()) {
                    running = true
                    scope.launch {
                        val id = runCatching { engine.start() }.onFailure { engine.reportStartError(it.toString()) }.getOrNull()
                        if (id == null) {
                            shutDown()
                        } else {
                            // Show the phase in the notification, end with the measurement.
                            var phase: MorningPhase? = null
                            while (true) {
                                val live = engine.live.first { it.measurementId != id || it.phase != phase }
                                if (live.measurementId != id) break
                                phase = live.phase
                                notify(build(live))
                            }
                            shutDown()
                        }
                    }
                } else {
                    stopSelf()
                }
            }
            ACTION_ABORT -> {
                engine.abort()
                // Started only for this action (e.g. a notification left from an earlier process): nothing to keep.
                if (!running) stopSelf()
            }
            // Restarted by the system after the process died: recovery marks the measurement as interrupted.
            null -> if (!running) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(): Boolean {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.morning_channel), NotificationManager.IMPORTANCE_LOW),
        )
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        if (sensor.get().status.value.device != null && granted(Manifest.permission.BLUETOOTH_CONNECT)) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, build(engine.live.value), types)
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "athlete:morning")
                .apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_TIMEOUT_MS)
                }
            true
        } catch (e: Exception) {
            engine.reportStartError(e::class.simpleName + ": " + e.message)
            false
        }
    }

    private fun build(live: MorningLive): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_MORNING).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val abort = PendingIntent.getService(
            this, 1, Intent(this, MorningService::class.java).setAction(ACTION_ABORT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stabilising = live.phase == MorningPhase.STABILISING
        val phaseEnd = if (stabilising) live.windowStartUtcMs else live.windowEndUtcMs
        val wallEnd = System.currentTimeMillis() + (phaseEnd - engine.clock.nowUtcMs()).coerceAtLeast(0)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.morning_title))
            .setContentText(getString(if (stabilising) R.string.morning_phase_stabilising else R.string.morning_phase_measuring))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if (live.measurementId != null) {
                    setUsesChronometer(true)
                    setChronometerCountDown(true)
                    setWhen(wallEnd)
                    setShowWhen(true)
                    addAction(0, getString(R.string.morning_abort), abort)
                }
            }
            .build()
    }

    private fun notify(notification: Notification) {
        if (granted(Manifest.permission.POST_NOTIFICATIONS)) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun shutDown() {
        running = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopSelf()
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_START = "malteish.athlete.action.MORNING_START"
        private const val ACTION_ABORT = "malteish.athlete.action.MORNING_ABORT"
        private const val CHANNEL = "morning"
        private const val NOTIFICATION_ID = 3

        /** Longer than any protocol (at most 20 min); a safety net against a leaked lock. */
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60 * 1000L

        /** Must be called from the visible app (foreground-service start restrictions). */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, MorningService::class.java).setAction(ACTION_START))
        }
    }
}
