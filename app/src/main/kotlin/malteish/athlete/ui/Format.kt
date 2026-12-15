package malteish.athlete.ui

import androidx.annotation.StringRes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import malteish.athlete.R
import malteish.athlete.recording.Sport

/** Display formatting. Values are stored in SI units; only the display is localised (spec 3.3). */
object Format {
    /**
     * A share in percent with one decimal, without the % sign. A share above zero but below 0.1 % reads
     * "< 0.1" instead of "0.0", so a few artefacts in a long recording are not shown as none.
     */
    fun share(percent: Double, locale: Locale): String =
        if (percent > 0.0 && percent < 0.1) "< " + String.format(locale, "%.1f", 0.1) else String.format(locale, "%.1f", percent)

    /** H:MM:SS, or M:SS below an hour. */
    fun duration(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
    }

    fun distanceKm(meters: Double, locale: Locale): String = String.format(locale, "%.2f", meters / 1000.0)

    /** Minutes and seconds per kilometre, e.g. 5:12. */
    fun pace(secondsPerKm: Double?): String {
        if (secondsPerKm == null || secondsPerKm.isNaN() || secondsPerKm > 99 * 60) return "––"
        val s = secondsPerKm.toLong()
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    fun dateTime(utcMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(zone).format(Instant.ofEpochMilli(utcMs))

    fun shortTime(utcMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(zone).format(Instant.ofEpochMilli(utcMs))

    fun time(utcMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM).withZone(zone).format(Instant.ofEpochMilli(utcMs))

    fun bytes(count: Long, locale: Locale): String = when {
        count >= 1_000_000 -> String.format(locale, "%.1f MB", count / 1_000_000.0)
        count >= 1_000 -> String.format(locale, "%.0f kB", count / 1_000.0)
        else -> "$count B"
    }

    @StringRes
    fun sportLabel(sport: Sport): Int = when (sport) {
        Sport.RUNNING -> R.string.sport_running
        Sport.WALKING -> R.string.sport_walking
        Sport.CYCLING -> R.string.sport_cycling
        Sport.OTHER -> R.string.sport_other
    }
}
