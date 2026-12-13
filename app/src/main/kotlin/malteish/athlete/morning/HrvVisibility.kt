package malteish.athlete.morning

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether HRV and morning-measurement values are shown on screen (spec 3.11, decision of 2026-12-13): one boolean
 * behind every eye icon, default shown. A display preference of this device, kept in plain SharedPreferences and read
 * at once; it is not part of the database or of backups.
 */
@Singleton
class HrvVisibility internal constructor(stored: Boolean?, private val save: (Boolean) -> Unit) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    private constructor(prefs: SharedPreferences) : this(
        if (prefs.contains(KEY)) prefs.getBoolean(KEY, DEFAULT_SHOWN) else null,
        { prefs.edit().putBoolean(KEY, it).apply() },
    )

    private val _shown = MutableStateFlow(stored ?: DEFAULT_SHOWN)
    val shown: StateFlow<Boolean> = _shown.asStateFlow()

    fun set(show: Boolean) {
        save(show)
        _shown.value = show
    }

    companion object {
        const val FILE = "settings"
        const val KEY = "show_hrv_values"
        const val DEFAULT_SHOWN = true
    }
}

/** The 5-point "How do you feel?" scale: 1 very bad, 2 bad, 3 okay, 4 good, 5 very good. Shown, never evaluated. */
object Feeling {
    val RANGE = 1..5
}
