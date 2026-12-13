package malteish.athlete.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle

private fun c(argb: Long) = Color(argb)

/**
 * Dark only (spec 6), no dynamic colour. Every Material 3 role is set explicitly so no default (purple-tinted) value
 * shows up in any component; the values and their contrast ratios are documented in [AthletePalette].
 */
private val AthleteDarkColors = darkColorScheme(
    primary = c(AthletePalette.TEXT),
    onPrimary = c(AthletePalette.BACKGROUND),
    primaryContainer = c(AthletePalette.SELECTED),
    onPrimaryContainer = c(AthletePalette.TEXT),
    inversePrimary = c(AthletePalette.SELECTED),
    secondary = c(AthletePalette.SECONDARY),
    onSecondary = c(AthletePalette.BACKGROUND),
    secondaryContainer = c(AthletePalette.SELECTED),
    onSecondaryContainer = c(AthletePalette.TEXT),
    tertiary = c(AthletePalette.SECONDARY),
    onTertiary = c(AthletePalette.BACKGROUND),
    tertiaryContainer = c(AthletePalette.SELECTED),
    onTertiaryContainer = c(AthletePalette.TEXT),
    background = c(AthletePalette.BACKGROUND),
    onBackground = c(AthletePalette.TEXT),
    // The plain surface is the page itself (top bar, full-screen dialogs); tiles use surfaceContainer.
    surface = c(AthletePalette.BACKGROUND),
    onSurface = c(AthletePalette.TEXT),
    surfaceVariant = c(AthletePalette.CONTAINER_HIGHEST),
    onSurfaceVariant = c(AthletePalette.TEXT_MUTED),
    surfaceTint = c(AthletePalette.TEXT),
    inverseSurface = c(AthletePalette.INVERSE_SURFACE),
    inverseOnSurface = c(AthletePalette.CARD),
    error = c(AthletePalette.ERROR),
    onError = c(AthletePalette.ON_ERROR),
    errorContainer = c(AthletePalette.ERROR_CONTAINER),
    onErrorContainer = c(AthletePalette.ON_ERROR_CONTAINER),
    outline = c(AthletePalette.OUTLINE),
    outlineVariant = c(AthletePalette.BORDER),
    scrim = Color.Black,
    surfaceBright = c(AthletePalette.SURFACE_BRIGHT),
    surfaceDim = c(AthletePalette.BACKGROUND),
    surfaceContainerLowest = c(AthletePalette.CONTAINER_LOWEST),
    surfaceContainerLow = c(AthletePalette.CONTAINER_LOW),
    surfaceContainer = c(AthletePalette.CARD),
    surfaceContainerHigh = c(AthletePalette.CONTAINER_HIGH),
    surfaceContainerHighest = c(AthletePalette.CONTAINER_HIGHEST),
    // Fixed roles keep the same tone in light and dark schemes; here light neutral fills with dark text.
    primaryFixed = c(AthletePalette.INVERSE_SURFACE),
    primaryFixedDim = c(AthletePalette.SECONDARY),
    onPrimaryFixed = c(AthletePalette.BACKGROUND),
    onPrimaryFixedVariant = c(AthletePalette.CARD),
    secondaryFixed = c(AthletePalette.INVERSE_SURFACE),
    secondaryFixedDim = c(AthletePalette.SECONDARY),
    onSecondaryFixed = c(AthletePalette.BACKGROUND),
    onSecondaryFixedVariant = c(AthletePalette.CARD),
    tertiaryFixed = c(AthletePalette.INVERSE_SURFACE),
    tertiaryFixedDim = c(AthletePalette.SECONDARY),
    onTertiaryFixed = c(AthletePalette.BACKGROUND),
    onTertiaryFixedVariant = c(AthletePalette.CARD),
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
