package malteish.athlete.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import malteish.athlete.R
import kotlin.coroutines.resume

/** Whether spoken announcements can be used (spec 5.4: checked offline beforehand). */
enum class VoiceStatus {
    UNKNOWN,

    /** An installed voice for the app language works without network. */
    READY,

    /** No text-to-speech engine, no installed voice for the language, or the voice needs network. */
    UNAVAILABLE,
}

/**
 * Announcements during a session (spec 3.1, 5.1, 5.2, 5.4): speech when an offline voice is installed, always
 * a tone and a vibration, and the live screen as display. Everything here is best effort and never throws;
 * when speech is missing, tone, vibration and display remain.
 */
@Singleton
class Announcer @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tts: TextToSpeech? = null
    private val _voice = MutableStateFlow(VoiceStatus.UNKNOWN)
    val voice: StateFlow<VoiceStatus> = _voice.asStateFlow()

    /** Serialises opening and closing the engine, which suspends while the engine starts. */
    private val engineLock = Mutex()

    /** Starts the speech engine for a session and checks the voice. Safe to call repeatedly. */
    fun prepare() {
        scope.launch {
            engineLock.withLock {
                if (tts == null) {
                    val e = openTts()
                    _voice.value = if (e != null) VoiceStatus.READY else VoiceStatus.UNAVAILABLE
                    tts = e
                }
            }
        }
    }

    /**
     * Checks the voice without keeping the engine open, for the start screen. Uses its own engine, so a session
     * started while the check runs keeps the engine [prepare] opened for it.
     */
    fun checkVoice() {
        scope.launch {
            engineLock.withLock {
                if (tts != null) return@launch
                val e = openTts()
                _voice.value = if (e != null) VoiceStatus.READY else VoiceStatus.UNAVAILABLE
                runCatching { e?.shutdown() }
            }
        }
    }

    fun release() {
        scope.launch {
            engineLock.withLock {
                runCatching { tts?.shutdown() }
                tts = null
            }
        }
    }

    /** A started engine with a usable offline voice for the app language, or null. */
    private suspend fun openTts(): TextToSpeech? {
        var engine: TextToSpeech? = null
        val status = withTimeoutOrNull(TTS_INIT_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                engine = TextToSpeech(context) { s -> if (cont.isActive) cont.resume(s) }
            }
        }
        val e = engine
        if (status != TextToSpeech.SUCCESS || e == null) {
            runCatching { e?.shutdown() }
            return null
        }
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val ok = runCatching {
            val lang = e.setLanguage(locale)
            val features = e.getFeatures(locale).orEmpty()
            lang >= TextToSpeech.LANG_AVAILABLE &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in features &&
                e.voice?.isNetworkConnectionRequired != true
        }.getOrDefault(false)
        if (!ok) {
            runCatching { e.shutdown() }
            return null
        }
        e.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        return e
    }

    private fun say(text: String) {
        scope.launch {
            // Waits for an engine still starting, so the first step of a session is spoken too.
            val e = engineLock.withLock { tts } ?: return@launch
            runCatching { e.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), text.hashCode().toString()) }
                .onFailure { Log.w(TAG, "speak", it) }
        }
    }

    private fun tones(count: Int, gapMs: Long, durationMs: Int = 150) {
        scope.launch(Dispatchers.Default) {
            val gen = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, ToneGenerator.MAX_VOLUME) }.getOrNull() ?: return@launch
            try {
                repeat(count) { i ->
                    gen.startTone(ToneGenerator.TONE_PROP_BEEP, durationMs)
                    if (i < count - 1) delay(gapMs)
                }
                delay(durationMs + 50L)
            } finally {
                gen.release()
            }
        }
    }

    fun onCue(cue: Cue) {
        when (cue) {
            is Cue.StepStarted -> {
                val hard = cue.step.movement in INTENSE
                Haptics.vibrate(context, if (hard) longArrayOf(0, 600, 200, 600, 200, 600) else longArrayOf(0, 600, 200, 600))
                tones(if (hard) 3 else 2, 250)
                say(stepText(cue.step, cue.stepCount))
            }
            is Cue.EndingSoon -> {
                // One tick per remaining second.
                val pattern = buildList {
                    add(0L)
                    repeat(cue.secondsLeft) { i ->
                        add(120L)
                        if (i < cue.secondsLeft - 1) add(880L)
                    }
                }.toLongArray()
                Haptics.vibrate(context, pattern)
                tones(cue.secondsLeft, 1000, 80)
            }
            Cue.Finished -> {
                Haptics.vibrate(context, longArrayOf(0, 1200))
                tones(1, 0, 800)
                say(context.getString(R.string.say_program_done))
            }
            is Cue.Resumed -> {
                Haptics.once(context)
                val current = cue.position.current
                if (current == null) {
                    say(context.getString(R.string.say_program_done))
                } else {
                    say(context.getString(R.string.say_resumed, movementName(current.movement), durationText(cue.position.remainingMs)))
                }
            }
        }
    }

    /** Strap lost (spec 5.1: once by vibration and announcement). */
    fun sensorLost() {
        Haptics.once(context)
        say(context.getString(R.string.say_sensor_lost))
    }

    /** Saving fell behind (spec 5.2: "Aufzeichnung unterbrochen" with vibration and announcement). */
    fun persistLate() {
        Haptics.alert(context)
        tones(3, 200)
        say(context.getString(R.string.say_persist_late))
    }

    private fun stepText(step: TimedStep, stepCount: Int): String {
        val base = context.getString(R.string.say_step, movementName(step.movement), durationText(step.durationMs))
        return if (step.rounds > 0) base + " " + context.getString(R.string.say_round, step.round, step.rounds) else base
    }

    private fun movementName(m: Movement): String = context.getString(movementLabel(m))

    private fun durationText(ms: Long): String {
        val total = ((ms + 500) / 1000).toInt()
        val min = total / 60
        val sec = total % 60
        val r = context.resources
        return listOfNotNull(
            min.takeIf { it > 0 }?.let { r.getQuantityString(R.plurals.say_minutes, it, it) },
            sec.takeIf { it > 0 || min == 0 }?.let { r.getQuantityString(R.plurals.say_seconds, it, it) },
        ).joinToString(" ")
    }

    companion object {
        private const val TAG = "Announcer"
        private const val TTS_INIT_TIMEOUT_MS = 5_000L
        private val INTENSE = setOf(Movement.RUN, Movement.BIKE, Movement.ROW)

        fun movementLabel(m: Movement): Int = when (m) {
            Movement.WALK -> R.string.movement_walk
            Movement.RUN -> R.string.movement_run
            Movement.HIKE -> R.string.movement_hike
            Movement.BIKE -> R.string.movement_bike
            Movement.ROW -> R.string.movement_row
            Movement.REST -> R.string.movement_rest
            Movement.OTHER -> R.string.movement_other
        }
    }
}
