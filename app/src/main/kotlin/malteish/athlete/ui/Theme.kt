package malteish.athlete.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle

/** Dark by default (spec 6). Colours are placeholders until the visual design is settled. */
private val AthleteDarkColors = darkColorScheme(
    background = Color(0xFF0B0C0E),
    surface = Color(0xFF15171A),
    surfaceVariant = Color(0xFF22252A),
    surfaceContainer = Color(0xFF15171A),
    surfaceContainerHigh = Color(0xFF1C1F23),
    onBackground = Color(0xFFF2F3F5),
    onSurface = Color(0xFFF2F3F5),
    onSurfaceVariant = Color(0xFFA6ABB3),
    primary = Color(0xFFF2F3F5),
    onPrimary = Color(0xFF0B0C0E),
    secondaryContainer = Color(0xFF2E3238),
    onSecondaryContainer = Color(0xFFF2F3F5),
    error = Color(0xFFFFB4A9),
    errorContainer = Color(0xFF5C1A12),
    onErrorContainer = Color(0xFFFFDAD4),
)

@Composable
fun AthleteTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AthleteDarkColors) {
        // Screens that draw their own background instead of a Surface (e.g. the live screen) would otherwise
        // inherit the default black content colour and show black text on black.
        CompositionLocalProvider(LocalContentColor provides AthleteDarkColors.onBackground, content = content)
    }
}

/** Tabular figures, so live values do not jitter (research 06, 5.3). */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")
