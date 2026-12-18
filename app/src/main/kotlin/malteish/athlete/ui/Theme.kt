package malteish.athlete.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle

internal val LocalTheme = staticCompositionLocalOf { AppTheme.DARK }
internal val LocalSetTheme = staticCompositionLocalOf<(AppTheme) -> Unit> { {} }

// Set every role explicitly, including the fixed roles, to avoid Material's default purple tones.
private fun AthletePalette.scheme() = ColorScheme(
    primary = primary,
    onPrimary = background,
    primaryContainer = selected,
    onPrimaryContainer = text,
    inversePrimary = selected,
    secondary = secondary,
    onSecondary = background,
    secondaryContainer = selected,
    onSecondaryContainer = text,
    tertiary = warning,
    onTertiary = background,
    tertiaryContainer = selected,
    onTertiaryContainer = text,
    background = background,
    onBackground = text,
    // The plain surface is the page itself (top bar, full-screen dialogs); tiles use surfaceContainer.
    surface = background,
    onSurface = text,
    surfaceVariant = containerHighest,
    onSurfaceVariant = textMuted,
    surfaceTint = text,
    inverseSurface = inverseSurface,
    inverseOnSurface = card,
    error = error,
    onError = onError,
    errorContainer = errorContainer,
    onErrorContainer = onErrorContainer,
    outline = outline,
    outlineVariant = border,
    scrim = Color.Black,
    surfaceBright = surfaceBright,
    surfaceDim = if (this === AppTheme.DARK.palette) background else containerHighest,
    surfaceContainerLowest = containerLowest,
    surfaceContainerLow = containerLow,
    surfaceContainer = card,
    surfaceContainerHigh = containerHigh,
    surfaceContainerHighest = containerHighest,
    // Fixed roles keep the same light neutral fills and dark text across themes.
    primaryFixed = AppTheme.DARK.palette.inverseSurface,
    primaryFixedDim = AppTheme.DARK.palette.secondary,
    onPrimaryFixed = AppTheme.DARK.palette.background,
    onPrimaryFixedVariant = AppTheme.DARK.palette.card,
    secondaryFixed = AppTheme.DARK.palette.inverseSurface,
    secondaryFixedDim = AppTheme.DARK.palette.secondary,
    onSecondaryFixed = AppTheme.DARK.palette.background,
    onSecondaryFixedVariant = AppTheme.DARK.palette.card,
    tertiaryFixed = AppTheme.DARK.palette.inverseSurface,
    tertiaryFixedDim = AppTheme.DARK.palette.secondary,
    onTertiaryFixed = AppTheme.DARK.palette.background,
    onTertiaryFixedVariant = AppTheme.DARK.palette.card,
)

@Composable
fun AthleteTheme(theme: AppTheme, onThemeChange: (AppTheme) -> Unit, content: @Composable () -> Unit) {
    val colors = remember(theme) { theme.palette.scheme() }
    MaterialTheme(colorScheme = colors) {
        // Live screens draw their own backgrounds without a Material Surface.
        CompositionLocalProvider(
            LocalTheme provides theme,
            LocalSetTheme provides onThemeChange,
            LocalContentColor provides colors.onBackground,
            content = content,
        )
    }
}

/** Tabular figures, so live values do not jitter (research 06, 5.3). */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")
