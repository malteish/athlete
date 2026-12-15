package malteish.athlete.ui

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import malteish.athlete.R

/*
 * Showing or hiding HRV and morning-measurement values on screen (spec 3.11, decision of 2026-12-13): an eye icon on
 * every screen or card with such values toggles one shared preference (malteish.athlete.morning.HrvVisibility). It is
 * purely a matter of drawing: data, exports and backups always hold every value.
 */

/** Whether HRV values are hidden on screen. Provided once in AppRoot; shown without a provider. */
val LocalHrvHidden = compositionLocalOf { false }

/** Sets whether HRV values are shown (true) or hidden (false). Provided once in AppRoot. */
val LocalSetHrvShown = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

/** Draws [content] only while HRV values are shown; otherwise a dash. */
@Composable
fun HrvValues(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (LocalHrvHidden.current) Muted(HIDDEN, modifier) else content()
}

/** What is drawn in place of a hidden value. */
const val HIDDEN = "–"

/** The eye: crossed out while values are hidden; a tap shows them, the next tap hides them again. */
@Composable
fun HrvEye() {
    val hidden = LocalHrvHidden.current
    val setShown = LocalSetHrvShown.current
    IconButton(onClick = { setShown(hidden) }) {
        Icon(
            painterResource(if (hidden) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
            contentDescription = stringResource(if (hidden) R.string.hrv_show else R.string.hrv_hide),
            tint = if (hidden) Color(AthletePalette.PERIWINKLE) else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
