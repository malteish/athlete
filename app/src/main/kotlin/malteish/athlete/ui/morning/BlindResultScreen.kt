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
import androidx.compose.runtime.LaunchedEffect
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
 * The note field with an explicit save. Its state comes from the app-wide note writer, so it is right also when the
 * screen is opened again while a write runs or after one failed: "saving" while a write runs, "saved" once stored,
 * and a failed write shows its text with "save" (retry) and "discard unsaved text" – a failure that persists must
 * not keep the values hidden for ever. The draft survives rotation and process death (saved state); a write still
 * running when the process ends is lost (documented limit). With [saveOnLeave], text not yet handed to the writer is
 * saved when the screen is left; the write is classified by the mode at the moment it was handed over.
 */
@Composable
fun NoteEditor(id: String, stored: String?, vm: MorningViewModel, saveOnLeave: Boolean, minLines: Int = 1) {
    val writes by vm.noteWrites.collectAsStateWithLifecycle()
    val write = writes[id]
    var note by rememberSaveable(id) { mutableStateOf(write?.text ?: stored.orEmpty()) }
    // What is stored, as far as this editor knows; updated when a write of this note completes.
    var saved by rememberSaveable(id) { mutableStateOf(stored.orEmpty()) }
    // The last text handed to the writer: leaving the screen compares with this, not with what was acknowledged, so
    // a write still running (or failed and kept by the writer) is not handed over twice.
    var submitted by rememberSaveable(id) { mutableStateOf(write?.text ?: stored.orEmpty()) }
    var justSaved by remember(id) { mutableStateOf(false) }
    var discarding by remember(id) { mutableStateOf(false) }
    var seen by remember(id) { mutableStateOf(write) }
    LaunchedEffect(write) {
        val before = seen
        seen = write
        if (write == null && before != null) {
            // The write left the writer: stored, or discarded here.
            if (discarding) discarding = false else {
                saved = before.text.orEmpty()
                justSaved = note == saved
            }
        }
        if (write != null && !write.failed) discarding = false
        // A failure that arrives while the field still shows the stored text brings the unsaved text back.
        if (write?.failed == true && note == saved) note = write.text.orEmpty()
    }
    val scope = rememberCoroutineScope()
    val typed by rememberUpdatedState(note)
    val last by rememberUpdatedState(submitted)
    if (saveOnLeave) DisposableEffect(id) { onDispose { if (typed != last) vm.saveNote(id, typed) } }
    fun save() {
        val text = note
        submitted = text
        justSaved = false
        scope.launch { if (vm.saveNote(id, text).await().isSuccess) saved = text }
    }
    OutlinedTextField(
        value = note,
        onValueChange = {
            note = it
            justSaved = false
        },
        modifier = Modifier.fillMaxWidth().then(rememberKeepAboveKeyboard(below = 56.dp)),
        placeholder = { Text(stringResource(R.string.morning_note_hint)) },
        minLines = minLines,
    )
    when {
        write?.failed == true -> {
            Text(stringResource(R.string.blind_note_failed), color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { save() }) { Text(stringResource(R.string.morning_note_save)) }
                TextButton(onClick = {
                    discarding = true
                    note = saved
                    submitted = saved
                    vm.discardNote(id)
                }) { Text(stringResource(R.string.blind_note_discard)) }
            }
        }
        write != null -> Muted(stringResource(R.string.blind_note_saving))
        note != saved -> {
            Muted(stringResource(R.string.blind_note_unsaved))
            Button(onClick = { save() }) { Text(stringResource(R.string.morning_note_save)) }
        }
        justSaved -> Muted(stringResource(R.string.blind_note_saved))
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
