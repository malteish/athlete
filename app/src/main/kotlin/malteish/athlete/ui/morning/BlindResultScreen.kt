package malteish.athlete.ui.morning

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import malteish.athlete.R
import malteish.athlete.morning.BlindMode
import malteish.athlete.morning.BlindNotes
import malteish.athlete.morning.BlindReason
import malteish.athlete.morning.BlindResultView
import malteish.athlete.morning.MeasurementState
import malteish.athlete.morning.NoteStatus
import malteish.athlete.morning.NoteWrite
import malteish.athlete.morning.noteStatus
import malteish.athlete.ui.BlindPlaceholder
import malteish.athlete.ui.Format
import malteish.athlete.ui.LocalNavigator
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.rememberKeepAboveKeyboard

/**
 * The result of a morning measurement in blind mode (spec 3.11): whether it is usable, with a plain reason and a
 * retry when it is not, and "How do you feel?" as a 5-point rating and a note – no figure, no chart.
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
    val mode by vm.blind.collectAsStateWithLifecycle()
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
            // "Kept as given" only for a measurement of the blind period still running; one from an earlier period
            // (or restored, which always starts a new one) gets ordinary, later ratings and notes.
            when {
                mode == BlindMode.Loading -> Unit
                BlindNotes.stillBlind(m.blindPeriod, mode) -> Muted(stringResource(R.string.blind_note_hint))
                else -> Muted(stringResource(R.string.blind_note_hint_not_blind))
            }
            FeelingPicker(id, m.feeling, vm)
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
 * The note field with an explicit save. The field holds what the user typed; only the user changes it (on first
 * composition it starts from the latest submission still known to the writer, else the stored note). The status line
 * comes from the writer's outcome of this editor's latest submission ([noteStatus]): saving, saved, or failed with
 * "save" (retry) and "discard unsaved text", which only clears the failed write so it no longer keeps the values
 * hidden. The draft survives rotation and process death (saved state); a write still running when the process ends
 * is lost (documented limit). With [saveOnLeave], text not yet handed to the writer is saved when the screen is left;
 * the write is classified by the mode at the moment it was handed over.
 */
@Composable
fun NoteEditor(id: String, stored: String?, vm: MorningViewModel, saveOnLeave: Boolean, minLines: Int = 1) {
    val writes by vm.noteWrites.collectAsStateWithLifecycle()
    val write = writes[id]
    // Only a submission that is not stored yet (still saving, or failed) is taken up again; a stored one is in [stored],
    // in the form storage keeps it (trimmed, empty as none).
    val open = write?.takeIf { it.status == NoteWrite.Status.SAVING || it.status == NoteWrite.Status.FAILED }
    var note by rememberSaveable(id) { mutableStateOf(if (open != null) open.text.orEmpty() else stored.orEmpty()) }
    // The last text handed to the writer: leaving the screen compares with this, so nothing is handed over twice.
    var submitted by rememberSaveable(id) { mutableStateOf(note) }
    var latest by remember(id) { mutableStateOf(open?.seq) }
    val typed by rememberUpdatedState(note)
    val last by rememberUpdatedState(submitted)
    if (saveOnLeave) DisposableEffect(id) { onDispose { if (typed != last) vm.saveNote(id, typed) } }
    fun save() {
        submitted = note
        latest = vm.saveNote(id, note)
    }
    OutlinedTextField(
        value = note,
        onValueChange = { note = it },
        modifier = Modifier.fillMaxWidth().then(rememberKeepAboveKeyboard(below = 56.dp)),
        placeholder = { Text(stringResource(R.string.morning_note_hint)) },
        minLines = minLines,
    )
    when (noteStatus(note, stored.orEmpty(), latest, write)) {
        NoteStatus.FAILED -> {
            Text(stringResource(R.string.blind_note_failed), color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { save() }) { Text(stringResource(R.string.morning_note_save)) }
                TextButton(onClick = {
                    vm.discardNote(id)
                    // What is stored is again the reference: leaving with the stored text in the field saves nothing.
                    submitted = stored.orEmpty()
                }) { Text(stringResource(R.string.blind_note_discard)) }
            }
        }
        NoteStatus.SAVING -> Muted(stringResource(R.string.blind_note_saving))
        NoteStatus.UNSAVED -> {
            Muted(stringResource(R.string.blind_note_unsaved))
            Button(onClick = { save() }) { Text(stringResource(R.string.morning_note_save)) }
        }
        NoteStatus.SAVED -> Muted(stringResource(R.string.blind_note_saved))
        NoteStatus.NONE -> Unit
    }
}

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
