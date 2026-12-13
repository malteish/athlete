package malteish.athlete.ui.morning

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import malteish.athlete.R
import malteish.athlete.data.MorningMeasurementEntity
import malteish.athlete.morning.BlindMode
import malteish.athlete.morning.Feeling
import malteish.athlete.morning.FeelingHistory
import malteish.athlete.morning.FeelingPickerState
import malteish.athlete.morning.NoteHistory
import malteish.athlete.morning.NoteWrite
import malteish.athlete.morning.feelingPickerState
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Format
import malteish.athlete.ui.Muted

/*
 * The 5-point "How do you feel?" scale of the morning measurement (spec 3.11). Shown as given: every point has its
 * words, no colour stands for good or bad, nothing is scored or derived from it.
 */

/** The words for point [feeling] of the scale. */
fun feelingLabel(feeling: Int): Int = when (feeling) {
    1 -> R.string.feeling_1
    2 -> R.string.feeling_2
    3 -> R.string.feeling_3
    4 -> R.string.feeling_4
    else -> R.string.feeling_5
}

/** A rating as text: "4 – good"; "no rating" for none; a stored value outside the scale as its number. */
fun feelingText(res: Resources, feeling: Int?): String = when (feeling) {
    null -> res.getString(R.string.feeling_none)
    in Feeling.RANGE -> res.getString(R.string.feeling_value, feeling, res.getString(feelingLabel(feeling)))
    else -> feeling.toString()
}

/**
 * The scale with one tap per point; a pick is saved at once through the ordered writer ([MorningViewModel.tapFeeling],
 * which also decides whether the tap changes anything), handed over with the mode the screen shows ([under]), which
 * decides whether it counts as blind; the writer declines a pick from a screen that no longer matches blind mode or
 * while the setting is not read yet (the picker then keeps showing what is stored). [stored] is the rating as loaded.
 * What is marked comes from [feelingPickerState]: the picker's own submission while it is saving or has failed, else
 * exactly what is stored. Nothing of a pick is kept in saved state, so after the app was restarted the picker shows
 * what is stored (a write still running when the process ends is lost, as for notes). A failed save says so, with
 * "save again" (the same submission again, classified and dated as the original) and "discard", which drops the
 * failed write (so it no longer keeps the values hidden) and shows what is stored; the writer refuses a discard while
 * that rating is being saved again or the values are about to be shown, and the picker then shows the outcome.
 * [readOnly]: shown, but takes no taps (while the values are about to be shown, or the setting is being read).
 */
@Composable
fun FeelingPicker(id: String, stored: Int?, vm: MorningViewModel, under: BlindMode, readOnly: Boolean = false) {
    val res = LocalResources.current
    val writes by vm.feelingWrites.collectAsStateWithLifecycle()
    val known by vm.storedFeelings.collectAsStateWithLifecycle()
    val write = writes[id]
    // A submission still saving or failed is taken up again when the picker opens (in this process only).
    var latest by remember(id) {
        mutableStateOf(write?.takeIf { it.status == NoteWrite.Status.SAVING || it.status == NoteWrite.Status.FAILED }?.seq)
    }
    val state = feelingPickerState(id, stored, known, latest, write)
    val shownUnder by rememberUpdatedState(under)
    val storedNow by rememberUpdatedState(stored)
    // Whether a tap saves anything is decided by the writer, at once and against its own latest state, so a quick
    // second tap is compared with the first one, whatever has been drawn or stored in between.
    fun tap(value: Int?) {
        vm.tapFeeling(id, value, storedNow, shownUnder)?.let { latest = it }
    }
    FlowRow(
        Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Feeling.RANGE.forEach { v ->
            ChoiceChip(
                selected = state.shown == v,
                onClick = { tap(v) },
                label = { Text(feelingText(res, v)) },
                enabled = !readOnly,
            )
        }
    }
    if (state.shown != null) {
        TextButton(onClick = { tap(null) }, enabled = !readOnly) { Text(stringResource(R.string.feeling_clear)) }
    } else {
        Muted(stringResource(R.string.feeling_none))
    }
    when (state.status) {
        FeelingPickerState.Status.FAILED -> {
            Text(stringResource(R.string.feeling_failed), color = MaterialTheme.colorScheme.error)
            // Wraps, so both buttons fit with large fonts on a narrow screen.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { tap(state.shown) }, enabled = !readOnly) { Text(stringResource(R.string.feeling_retry)) }
                TextButton(onClick = { vm.discardFeeling(id) }, enabled = !readOnly) { Text(stringResource(R.string.feeling_discard)) }
            }
        }
        FeelingPickerState.Status.SAVING -> Muted(stringResource(R.string.blind_note_saving))
        FeelingPickerState.Status.NONE -> Unit
    }
}

/**
 * The history of the rating for the detail of a measurement (spec 3.11): as given blind, and whether and when it was
 * changed or cleared after the values could be seen, or given only then. The current rating itself is in the picker.
 */
@Composable
fun BlindFeelingLines(m: MorningMeasurementEntity, zone: ZoneId) {
    val res = LocalResources.current
    when (val h = FeelingHistory.of(m)) {
        FeelingHistory.None, is FeelingHistory.Plain -> Unit
        is FeelingHistory.BlindOnly ->
            Muted(stringResource(R.string.feeling_blind_unchanged, Format.dateTime(h.blindUtcMs, zone), feelingText(res, h.blind)))
        is FeelingHistory.BlindThenChanged -> {
            Text(stringResource(R.string.feeling_blind_original, Format.dateTime(h.blindUtcMs, zone), feelingText(res, h.blind)), style = MaterialTheme.typography.bodyMedium)
            Muted(stringResource(R.string.feeling_blind_changed, Format.dateTime(h.editedUtcMs, zone), feelingText(res, h.later)))
        }
        is FeelingHistory.BlindThenCleared -> {
            Text(stringResource(R.string.feeling_blind_original, Format.dateTime(h.blindUtcMs, zone), feelingText(res, h.blind)), style = MaterialTheme.typography.bodyMedium)
            Muted(stringResource(R.string.feeling_blind_cleared, Format.dateTime(h.clearedUtcMs, zone)))
        }
        is FeelingHistory.AfterReveal -> Muted(
            h.editedUtcMs?.let { stringResource(R.string.feeling_given_after_at, Format.dateTime(it, zone)) }
                ?: stringResource(R.string.feeling_given_after),
        )
        is FeelingHistory.ClearedAfterReveal -> Muted(stringResource(R.string.feeling_cleared_after, Format.dateTime(h.clearedUtcMs, zone)))
    }
}

/** The rating of a measurement in one or two lines for the trend list, by [FeelingHistory] (spec 3.11). */
fun feelingListLines(res: Resources, h: FeelingHistory): List<String> = when (h) {
    FeelingHistory.None -> emptyList()
    is FeelingHistory.Plain -> listOf(res.getString(R.string.feeling_table, feelingText(res, h.feeling)))
    is FeelingHistory.BlindOnly -> listOf(res.getString(R.string.feeling_table_blind, feelingText(res, h.blind)))
    is FeelingHistory.BlindThenChanged -> listOf(
        res.getString(R.string.feeling_table_blind, feelingText(res, h.blind)),
        res.getString(R.string.feeling_table_later, feelingText(res, h.later)),
    )
    is FeelingHistory.BlindThenCleared -> listOf(
        res.getString(R.string.feeling_table_blind, feelingText(res, h.blind)),
        res.getString(R.string.feeling_table_cleared),
    )
    is FeelingHistory.AfterReveal -> listOf(res.getString(R.string.feeling_table_after, feelingText(res, h.feeling)))
    is FeelingHistory.ClearedAfterReveal -> listOf(res.getString(R.string.feeling_table_cleared))
}

/** The note of a measurement in one or two lines for the trend list, by [NoteHistory], like [feelingListLines]. */
fun noteListLines(res: Resources, h: NoteHistory): List<String> = when (h) {
    NoteHistory.None -> emptyList()
    is NoteHistory.Plain -> listOf(h.note)
    is NoteHistory.BlindOnly -> listOf(res.getString(R.string.blind_table_note, h.blind))
    is NoteHistory.BlindThenChanged -> listOf(
        res.getString(R.string.blind_table_note, h.blind),
        res.getString(R.string.blind_table_later, h.later),
    )
    is NoteHistory.BlindThenCleared -> listOf(
        res.getString(R.string.blind_table_note, h.blind),
        res.getString(R.string.blind_table_cleared),
    )
    is NoteHistory.AfterReveal -> listOf(h.note)
    is NoteHistory.ClearedAfterReveal -> listOf(res.getString(R.string.blind_table_cleared))
}
