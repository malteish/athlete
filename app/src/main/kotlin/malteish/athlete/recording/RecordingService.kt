package malteish.athlete.recording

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
import android.os.TransactionTooLargeException
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import malteish.athlete.AthleteApp
import malteish.athlete.MainActivity
import malteish.athlete.R
import malteish.athlete.sensor.HeartRateSensor
import malteish.athlete.ui.Format

/**
 * Foreground service that keeps the process alive and the CPU awake while a session records (spec 5.2).
 * It only owns the platform side (notification, wake lock, service types); the recording itself is
 * [RecordingEngine]. Started only from the visible app or its own notification.
 */
@AndroidEntryPoint
class RecordingService : Service() {
    @Inject lateinit var recordingEngine: Lazy<RecordingEngine>

    @Inject lateinit var sensor: Lazy<HeartRateSensor>

    private val engine get() = recordingEngine.get()

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> Log.e("RecordingService", "service", e) },
    )
    private var wakeLock: PowerManager.WakeLock? = null
    private var inForeground = false
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if ((application as AthleteApp).restoreBlocked) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_START -> {
                val request = StartRequest(
                    sport = Sport.valueOf(intent.getStringExtra(EXTRA_SPORT) ?: Sport.RUNNING.name),
                    outdoor = intent.getBooleanExtra(EXTRA_OUTDOOR, false),
                    program = intent.getStringExtra(EXTRA_PROGRAM)?.let { runCatching { IntervalProgram.decode(it) }.getOrNull() },
                    planTarget = intent.getStringExtra(EXTRA_PLAN_TARGET),
                )
                if (enterForeground(request.outdoor)) {
                    scope.launch {
                        runCatching { engine.start(request) }.onFailure { engine.reportStartError(it.toString()) }
                        watch()
                    }
                } else {
                    stopSelf()
                }
            }
            ACTION_CONTINUE -> {
                val id = intent.getStringExtra(EXTRA_SESSION_ID)
                val outdoor = intent.getBooleanExtra(EXTRA_OUTDOOR, false)
                if (id != null && enterForeground(outdoor)) {
                    scope.launch {
                        runCatching { engine.continueSession(id) }.onFailure { Log.e("RecordingService", "Could not continue session", it) }
                        watch()
                    }
                } else if (!inForeground) {
                    stopSelf()
                }
            }
            ACTION_PAUSE -> engine.pause()
            ACTION_RESUME -> engine.resume()
            null -> {
                // Restarted by the system after the process died. Recovery marks the session as interrupted;
                // the app does not resume on its own (spec 5.2), it only tells the user.
                if (!inForeground) {
                    engine.startRecovery()
                    notifyInterrupted()
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    /** Enters the foreground with only the service types this session needs (spec 5.2). */
    private fun enterForeground(outdoor: Boolean): Boolean {
        createChannels()
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        if (sensor.get().status.value.device != null && granted(Manifest.permission.BLUETOOTH_CONNECT)) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        if (outdoor && granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(engine.live.value), types)
            inForeground = true
            acquireWakeLock()
            true
        } catch (e: Exception) {
            // E.g. ForegroundServiceStartNotAllowedException or a missing runtime permission for a type.
            engine.reportStartError(e::class.simpleName + ": " + e.message)
            false
        }
    }

    private fun watch() {
        if (watching) return
        watching = true
        scope.launch {
            // Refresh the notification every 5 s at most; end the service when the session is over.
            while (isActive) {
                val live = engine.live.value
                if (live.sessionId == null) {
                    shutDown()
                    break
                }
                if (granted(Manifest.permission.POST_NOTIFICATIONS)) {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(live))
                }
                val state = live.state
                val persistLate = live.persistLate
                val step = live.stepIndex
                // Wake early on a state or step change so pause/resume and the new step show at once.
                kotlinx.coroutines.withTimeoutOrNull(5_000) {
                    engine.live.first { it.state != state || it.persistLate != persistLate || it.stepIndex != step || it.sessionId == null }
                }
            }
        }
    }

    private fun shutDown() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        inForeground = false
        releaseWakeLock()
        stopSelf()
    }

    private fun buildNotification(live: LiveState): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_LIVE).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val now = engine.clock.nowUtcMs()
        val paused = live.state == SessionState.PAUSED
        val title = getString(
            if (paused) R.string.notification_paused else R.string.notification_recording,
            getString(Format.sportLabel(live.sport)),
        )
        val parts = mutableListOf<String>()
        if (live.persistLate) parts += getString(R.string.notification_persist_late)
        // With an interval program the notification counts down the current step, also on the lock screen.
        val position = live.program?.positionAt(live.activeMs(now))
        val step = position?.current
        if (position != null) {
            parts += if (step == null) {
                getString(R.string.live_program_done)
            } else {
                getString(R.string.notification_step, getString(Announcer.movementLabel(step.movement)), step.index + 1, position.stepCount)
            }
        }
        val hrFresh = live.heartRate != null && live.heartRateUtcMs != null && now - live.heartRateUtcMs < 5_000 && live.contact != false
        parts += getString(R.string.notification_hr, if (hrFresh) live.heartRate.toString() else "––")
        if (live.outdoor) parts += Format.distanceKm(live.distanceM, Locale.getDefault()) + " km"
        if (paused) parts += Format.duration(live.activeMs(now))
        val toggle = if (paused) {
            NotificationCompat.Action(0, getString(R.string.action_resume), serviceIntent(ACTION_RESUME, 1))
        } else {
            NotificationCompat.Action(0, getString(R.string.action_pause), serviceIntent(ACTION_PAUSE, 2))
        }
        return NotificationCompat.Builder(this, CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(parts.joinToString(" · "))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .apply {
                if (step != null && position != null) {
                    setUsesChronometer(!paused)
                    setChronometerCountDown(true)
                    setWhen(System.currentTimeMillis() + position.remainingMs)
                } else {
                    setUsesChronometer(!paused && live.sessionId != null)
                    setWhen(System.currentTimeMillis() - live.activeMs(now))
                }
            }
            .setShowWhen(!paused && live.sessionId != null)
            .apply { if (live.sessionId != null) addAction(toggle) }
            .build()
    }

    private fun serviceIntent(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, RecordingService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notifyInterrupted() {
        createChannels()
        if (!granted(Manifest.permission.POST_NOTIFICATIONS)) return
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_interrupted_title))
            .setContentText(getString(R.string.notification_interrupted_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID_INTERRUPTED, notification)
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RECORDING, getString(R.string.channel_recording), NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    /** Held only while a session is active (spec 5.2); timers and saving must run with the display off. */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "athlete:recording")
            .apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        // The timeout is a safety net against a leaked lock; renew it while the session runs.
        scope.launch {
            while (isActive && inForeground) {
                delay(WAKE_LOCK_TIMEOUT_MS / 2)
                if (inForeground) wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "malteish.athlete.action.START"
        const val ACTION_CONTINUE = "malteish.athlete.action.CONTINUE"
        const val ACTION_PAUSE = "malteish.athlete.action.PAUSE"
        const val ACTION_RESUME = "malteish.athlete.action.RESUME"
        private const val EXTRA_SPORT = "sport"
        private const val EXTRA_OUTDOOR = "outdoor"
        private const val EXTRA_PROGRAM = "program"
        private const val EXTRA_PLAN_TARGET = "plan_target"
        private const val EXTRA_SESSION_ID = "session_id"
        private const val CHANNEL_RECORDING = "recording"
        private const val CHANNEL_ALERTS = "alerts"
        private const val NOTIFICATION_ID = 1
        private const val NOTIFICATION_ID_INTERRUPTED = 2
        private const val WAKE_LOCK_TIMEOUT_MS = 60 * 60 * 1000L

        /** Must be called from the visible app (foreground-service start restrictions). */
        fun start(context: Context, request: StartRequest) {
            val intent = Intent(context, RecordingService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_SPORT, request.sport.name)
                .putExtra(EXTRA_OUTDOOR, request.outdoor)
                .putExtra(EXTRA_PROGRAM, request.program?.encode())
                .putExtra(EXTRA_PLAN_TARGET, request.planTarget)
            try {
                context.startForegroundService(intent)
            } catch (e: RuntimeException) {
                // Android wraps Binder failures from startForegroundService in a RuntimeException.
                if (request.planTarget == null || e.cause !is TransactionTooLargeException) throw e
                Log.e("RecordingService", "Plan target exceeded the service request size", e)
                intent.removeExtra(EXTRA_PLAN_TARGET)
                context.startForegroundService(intent)
            }
        }

        fun continueSession(context: Context, sessionId: String, outdoor: Boolean) {
            context.startForegroundService(
                Intent(context, RecordingService::class.java).setAction(ACTION_CONTINUE)
                    .putExtra(EXTRA_SESSION_ID, sessionId)
                    .putExtra(EXTRA_OUTDOOR, outdoor),
            )
        }
    }
}
