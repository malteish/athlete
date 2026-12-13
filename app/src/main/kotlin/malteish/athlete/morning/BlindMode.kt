package malteish.athlete.morning

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity

/*
 * HRV blind mode (spec 3.11 "Blindmodus"): measure without seeing the figures, write down how one feels, and compare
 * both later. The setting lives in the `setting` table, so it travels with a backup.
 */

/** State of the blind-mode setting. Everything but [Off] hides the values, so nothing flashes while it loads. */
sealed interface BlindMode {
    /** Not read from the database yet (cold start). */
    data object Loading : BlindMode

    data object Off : BlindMode

    /** On since [sinceUtcMs]: measurements started after that have not been shown with values. */
    data class On(val sinceUtcMs: Long) : BlindMode
}

/** Whether HRV and morning-measurement values must be hidden. */
val BlindMode.hidesValues: Boolean get() = this !is BlindMode.Off

/**
 * The app-wide blind-mode setting. Stored as `off` or `on:<utc ms since>` under [KEY]. Until it has been read the
 * state is [BlindMode.Loading], which hides values; a read that fails leaves it that way (the switch still works).
 */
@Singleton
class HrvBlindMode @Inject constructor(private val settings: SettingDao) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _mode = MutableStateFlow<BlindMode>(BlindMode.Loading)
    val mode: StateFlow<BlindMode> = _mode.asStateFlow()
    private val lock = Mutex()

    private val loaded: Deferred<BlindMode> = scope.async {
        val read = runCatching { decode(settings.get(KEY)) }.onFailure { Log.e(TAG, "load", it) }.getOrDefault(BlindMode.Loading)
        lock.withLock { if (_mode.value == BlindMode.Loading) _mode.value = read }
        read
    }

    /** The setting as stored, waiting for the first read. */
    suspend fun current(): BlindMode {
        loaded.await()
        return _mode.value
    }

    /** Switches blind mode; switching it on starts a new blind period at [nowUtcMs]. */
    suspend fun set(on: Boolean, nowUtcMs: Long = System.currentTimeMillis()) {
        loaded.await()
        lock.withLock {
            val current = _mode.value
            if (on && current is BlindMode.On) return
            if (!on && current == BlindMode.Off) return
            val next = if (on) BlindMode.On(nowUtcMs) else BlindMode.Off
            settings.put(SettingEntity(KEY, encode(next)))
            _mode.value = next
        }
    }

    companion object {
        const val KEY = "hrv_blind_mode"
        private const val TAG = "HrvBlindMode"

        fun encode(mode: BlindMode): String = when (mode) {
            is BlindMode.On -> "on:${mode.sinceUtcMs}"
            else -> "off"
        }

        /** A missing value is the default (off); an unreadable one hides values rather than show them. */
        fun decode(value: String?): BlindMode = when {
            value == null || value == "off" -> BlindMode.Off
            value.startsWith("on:") -> value.removePrefix("on:").toLongOrNull()?.let { BlindMode.On(it) } ?: BlindMode.On(0)
            else -> BlindMode.On(0)
        }
    }
}

/** The note columns of one measurement. */
data class NoteFields(val note: String?, val blindNote: String?, val blindNoteUtcMs: Long?, val noteEditedUtcMs: Long?)

object BlindNotes {
    /**
     * Whether the values of a measurement have not been shown since it was taken: taken blind, and blind mode has
     * been on without a break since before it started.
     */
    fun stillBlind(taken: Boolean, startUtcMs: Long, mode: BlindMode): Boolean =
        taken && mode is BlindMode.On && mode.sinceUtcMs <= startUtcMs

    /**
     * Saves [text] as the note. While the measurement is [stillBlind] the note is (also) the blind note; afterwards the
     * blind note stays as written and only the current note changes, with the time of the edit.
     */
    fun update(current: NoteFields, text: String?, stillBlind: Boolean, nowUtcMs: Long): NoteFields {
        val clean = text?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            stillBlind -> NoteFields(clean, clean, nowUtcMs, null)
            clean == current.note -> current
            else -> current.copy(note = clean, noteEditedUtcMs = nowUtcMs)
        }
    }

    /** The note as changed after the values could be seen, or null if it is still the blind note. */
    fun laterNote(f: NoteFields, blind: Boolean): String? = when {
        !blind || f.blindNoteUtcMs == null -> f.note
        f.note != f.blindNote -> f.note
        else -> null
    }
}
