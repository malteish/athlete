package malteish.athlete.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import malteish.athlete.R

/*
 * The one gate for HRV and morning-measurement values (spec 3.11 "Blindmodus"). Every place that shows such a value
 * goes through [HrvValues]; the view models additionally hand out stripped data while values are hidden
 * (malteish.athlete.morning.withoutValues), so a forgotten gate has nothing to leak.
 */

/**
 * Whether HRV values are hidden. Provided once in AppRoot from the stored setting; without a provider, and while
 * the setting loads, values are hidden.
 */
val LocalHrvHidden = compositionLocalOf { true }

/** Shows [content] only when HRV values may be shown; otherwise the neutral placeholder. */
@Composable
fun HrvValues(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (LocalHrvHidden.current) BlindPlaceholder(modifier) else content()
}

/** "Hidden – blind mode is on": says why something is missing, so it does not look like a fault. */
@Composable
fun BlindPlaceholder(modifier: Modifier = Modifier) {
    Muted(stringResource(R.string.blind_hidden), modifier)
}

/**
 * The blind-mode switch with its hint. Switching it off asks first, because that shows every value at once.
 * [hidden] is the effective state (also true while the setting loads).
 */
@Composable
fun BlindModeSwitch(hidden: Boolean, onChange: (Boolean) -> Unit, withHint: Boolean = true) {
    var confirmOff by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.blind_mode), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = hidden, onCheckedChange = { on -> if (on) onChange(true) else confirmOff = true })
    }
    if (withHint) Muted(stringResource(R.string.blind_mode_hint))
    if (confirmOff) {
        AlertDialog(
            onDismissRequest = { confirmOff = false },
            title = { Text(stringResource(R.string.blind_off_title)) },
            text = { Text(stringResource(R.string.blind_off_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmOff = false
                    onChange(false)
                }) { Text(stringResource(R.string.blind_off_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmOff = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
