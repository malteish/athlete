package malteish.athlete.ui.morning

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import kotlinx.coroutines.launch
import malteish.athlete.R
import malteish.athlete.morning.BlindReason
import malteish.athlete.morning.BlindResultView
import malteish.athlete.morning.MeasurementState
import malteish.athlete.ui.BlindPlaceholder
import malteish.athlete.ui.Format
import malteish.athlete.ui.LocalNavigator
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.rememberKeepAboveKeyboard

/**
 * The result of a morning measurement in blind mode (spec 3.11): whether it is usable, with a plain reason and a
 * retry when it is not, and the note "How do you feel?" – no figure, no chart.
 */
@Composable
fun BlindResultScreen(id: String, vm: MorningViewModel, onDeleted: () -> Unit) {
    val view by produceState<BlindResultView?>(null, id) { value = vm.blindView(id) }
    val v = view
    if (v == null) {
        Muted("…", Modifier.padding(16.dp))
        return
    }
    val m = v.measurement
    val zone = runCatching { ZoneId.of(m.timeZone) }.getOrDefault(ZoneId.systemDefault())
    val navigator = LocalNavigator.current
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(Format.dateTime(m.startUtcMs, zone), style = MaterialTheme.typography.titleLarge)
        SectionCard(stringResource(R.string.blind_check_title)) {
            val o = v.outcome
            if (o.valid) {
                Text(stringResource(R.string.blind_valid), style = MaterialTheme.typography.titleSmall)
            } else {
                Text(stringResource(R.string.blind_not_valid), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(blindReasonText(o.reason)), style = MaterialTheme.typography.bodyMedium)
                if (navigator != null && o.reason != BlindReason.PENDING) {
                    Button(onClick = { navigator.replaceTop(Route.Morning) }) { Text(stringResource(R.string.blind_retry)) }
                }
            }
        }
        SectionCard(stringResource(R.string.blind_note_title)) {
            Muted(stringResource(R.string.blind_note_hint))
            NoteEditor(id, m.note, vm, saveOnLeave = true, minLines = 3)
        }
        SectionCard(stringResource(R.string.morning_figures)) { BlindPlaceholder() }
        v.protocol?.let { p ->
            SectionCard(stringResource(R.string.morning_protocol_title, p.version)) {
                ProtocolLines(p.protocol)
                m.sensorName?.let { Muted(stringResource(R.string.morning_sensor, it)) }
                if (m.state == MeasurementState.INTERRUPTED.name) Muted(stringResource(R.string.morning_interrupted))
            }
        }
        OutlinedButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.morning_delete)) }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.morning_delete_title)) },
            text = { Text(stringResource(R.string.morning_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.delete(id, onDeleted)
                }) { Text(stringResource(R.string.morning_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/**
 * The note field with an explicit save. "Saved" appears only once the write has been stored; a failed write says so
 * and keeps the text, also when the screen is opened again (the writer keeps it as unsaved, and it blocks showing the
 * values until stored). The draft survives rotation and process death (saved state). With [saveOnLeave], text not yet
 * handed to the writer is saved when the screen is left; the write is queued app-wide and classified by the mode at
 * the moment it was handed over.
 */
@Composable
fun NoteEditor(id: String, stored: String?, vm: MorningViewModel, saveOnLeave: Boolean, minLines: Int = 1) {
    val unsaved by vm.unsavedNotes.collectAsStateWithLifecycle()
    val pending = unsaved[id]
    val hasPending = id in unsaved
    var note by rememberSaveable(id) { mutableStateOf(if (hasPending) pending.orEmpty() else stored.orEmpty()) }
    var saved by rememberSaveable(id) { mutableStateOf(stored.orEmpty()) }
    // The last text handed to the writer: leaving the screen compares with this, not with what was acknowledged, so
    // a write still running (or failed and kept by the writer) is not handed over twice.
    var submitted by rememberSaveable(id) { mutableStateOf(if (hasPending) pending.orEmpty() else stored.orEmpty()) }
    var state by remember(id) { mutableStateOf(NoteState.IDLE) }
    val scope = rememberCoroutineScope()
    val typed by rememberUpdatedState(note)
    val last by rememberUpdatedState(submitted)
    if (saveOnLeave) DisposableEffect(id) { onDispose { if (typed != last) vm.saveNote(id, typed) } }
    OutlinedTextField(
        value = note,
        onValueChange = {
            note = it
            if (state != NoteState.SAVING) state = NoteState.IDLE
        },
        modifier = Modifier.fillMaxWidth().then(rememberKeepAboveKeyboard(below = 56.dp)),
        placeholder = { Text(stringResource(R.string.morning_note_hint)) },
        minLines = minLines,
    )
    when {
        state == NoteState.SAVING -> Muted(stringResource(R.string.blind_note_saving))
        note != saved -> {
            if (state == NoteState.FAILED || (hasPending && note == pending.orEmpty())) {
                Text(stringResource(R.string.blind_note_failed), color = MaterialTheme.colorScheme.error)
            } else {
                Muted(stringResource(R.string.blind_note_unsaved))
            }
            Button(onClick = {
                val text = note
                submitted = text
                state = NoteState.SAVING
                scope.launch {
                    val ok = vm.saveNote(id, text).await().isSuccess
                    if (ok) saved = text
                    state = if (ok) NoteState.SAVED else NoteState.FAILED
                }
            }) { Text(stringResource(R.string.morning_note_save)) }
        }
        state == NoteState.SAVED -> Muted(stringResource(R.string.blind_note_saved))
    }
}

enum class NoteState { IDLE, SAVING, SAVED, FAILED }

fun blindReasonText(reason: BlindReason?): Int = when (reason) {
    BlindReason.POOR_CONTACT -> R.string.blind_reason_contact
    BlindReason.SIGNAL_DISTURBED -> R.string.blind_reason_signal
    BlindReason.TOO_SHORT -> R.string.blind_reason_short
    BlindReason.INTERRUPTED -> R.string.blind_reason_interrupted
    BlindReason.NO_BEATS -> R.string.blind_reason_no_beats
    BlindReason.PENDING, null -> R.string.blind_reason_pending
}

/** The same reasons as [blindReasonText], short, for one line on Today and in the trend table. */
fun blindShortReason(reason: BlindReason?): Int = when (reason) {
    BlindReason.POOR_CONTACT -> R.string.blind_short_contact
    BlindReason.SIGNAL_DISTURBED -> R.string.blind_short_signal
    BlindReason.TOO_SHORT -> R.string.blind_short_short
    BlindReason.INTERRUPTED -> R.string.blind_short_interrupted
    BlindReason.NO_BEATS -> R.string.blind_short_no_beats
    BlindReason.PENDING, null -> R.string.blind_short_pending
}
