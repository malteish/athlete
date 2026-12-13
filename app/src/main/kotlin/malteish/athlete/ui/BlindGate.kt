package malteish.athlete.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import malteish.athlete.R
import malteish.athlete.morning.BlindMode
import malteish.athlete.morning.BlindSwitch
import malteish.athlete.morning.hidesValues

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

/**
 * Says why something is missing, so it does not look like a fault: "Hidden – blind mode is on", or, while the setting
 * has not been read yet (it may well be off), that it is still loading.
 */
@Composable
fun BlindPlaceholder(modifier: Modifier = Modifier) {
    val loading = LocalBlindMode.current == BlindMode.Loading
    Muted(stringResource(if (loading) R.string.blind_hidden_loading else R.string.blind_hidden), modifier)
}

/**
 * The blind-mode setting as read, provided once in AppRoot; [BlindMode.Loading] (not read yet) without a provider.
 * The switch reads it, so every request carries the mode the user saw.
 */
val LocalBlindMode = compositionLocalOf<BlindMode> { BlindMode.Loading }

/**
 * The blind-mode switch with its hint. Switching it off asks first, because that shows every value at once. Every
 * request carries the mode shown when the user asked ([onChange]'s second argument); for switching off, the mode shown
 * when the confirmation was opened, so a confirmation left open across a change of blind period does nothing (it is
 * closed then). The switch takes no taps until the setting has been read ([BlindSwitch]).
 */
@Composable
fun BlindModeSwitch(onChange: (on: Boolean, seen: BlindMode) -> Unit, withHint: Boolean = true) {
    val mode = LocalBlindMode.current
    // The mode shown when the confirmation was opened (as BlindSwitch.token), or null when it is closed.
    var confirmFor by rememberSaveable { mutableStateOf<String?>(null) }
    val asked = confirmFor?.let(BlindSwitch::fromToken)
    LaunchedEffect(mode, asked) { if (asked != null && BlindSwitch.confirmationGone(asked, mode)) confirmFor = null }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.blind_mode), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(
            checked = mode.hidesValues,
            onCheckedChange = { on -> if (on) onChange(true, mode) else confirmFor = BlindSwitch.token(mode) },
            enabled = BlindSwitch.enabled(mode),
        )
    }
    if (withHint) Muted(stringResource(R.string.blind_mode_hint))
    if (asked != null && BlindSwitch.confirmationShown(asked, mode)) {
        AlertDialog(
            onDismissRequest = { confirmFor = null },
            title = { Text(stringResource(R.string.blind_off_title)) },
            text = { Text(stringResource(R.string.blind_off_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmFor = null
                    onChange(false, asked)
                }) { Text(stringResource(R.string.blind_off_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmFor = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
