package malteish.athlete.ui.morning

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import kotlinx.coroutines.launch
import malteish.athlete.R
import malteish.athlete.morning.BlindMode
import malteish.athlete.morning.BlindNotes
import malteish.athlete.morning.BlindReason
import malteish.athlete.morning.BlindResultView
import malteish.athlete.morning.MeasurementState
import malteish.athlete.morning.NoteEditorView
import malteish.athlete.morning.NoteStatus
import malteish.athlete.morning.hidesValues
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
    // The row as stored now, so the editor and picker compare with what was saved since the screen opened.
    val row by remember(id) { vm.observedRow(id) }.collectAsStateWithLifecycle(ObservedRow.Pending)
    if (row == ObservedRow.Deleted) {
        DeletedMeanwhile(onDeleted)
        return
    }
    val v = view
    if (v == null) {
        Muted("…", Modifier.padding(16.dp))
        return
    }
    val m = (row as? ObservedRow.Present)?.row ?: v.measurement
    val zone = runCatching { ZoneId.of(m.timeZone) }.getOrDefault(ZoneId.systemDefault())
    val navigator = LocalNavigator.current
    val mode by vm.blind.collectAsStateWithLifecycle()
    val revealing by vm.revealing.collectAsStateWithLifecycle()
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
                // A reveal is storing what was given; nothing more is taken until the values show (or it fails).
                revealing -> Text(stringResource(R.string.blind_revealing), style = MaterialTheme.typography.bodyMedium)
                mode == BlindMode.Loading || mode == BlindMode.Unreadable -> Unit
                BlindNotes.stillBlind(m.blindPeriod, mode) -> Muted(stringResource(R.string.blind_note_hint))
                else -> Muted(stringResource(R.string.blind_note_hint_not_blind))
            }
            // This screen hides the values, so what it hands over is always tagged as given under hidden values; in a
            // frame where the setting already reads "off" (just before the normal screen replaces this one) it is
            // tagged as "not known", which the writer never takes.
            val under = if (mode.hidesValues) mode else BlindMode.Loading
            // Nothing is typed or tapped while the setting is not known (it lasts a moment at a cold start).
            val readOnly = revealing || mode == BlindMode.Loading || !mode.hidesValues
            FeelingPicker(id, m.feeling, vm, under = under, readOnly = readOnly)
            NoteEditor(id, m.note, vm, under = under, readOnly = readOnly, minLines = 3, onDeleted = onDeleted)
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
 * The note field with an explicit save, drawn from a [NoteEditorView]: a view of the writer's one note session of
 * this measurement, which holds the text and the rules (so a rotation or a second screen shows the same text). The
 * status line comes from that session: saving, saved, not saved, or failed with "save" (retry) and "discard unsaved
 * text", which sets the text back to the stored note only once the writer has dropped the failed write. Saved state
 * keeps the field text for one purpose: after the app was restarted, text that is not stored is offered to the writer
 * again (shown as not saved until it is taken). A write still running when the process ends is lost (documented
 * limit). Input is handed over with the mode the screen shows ([under]), which decides whether it counts as blind;
 * typed under hidden values it is handed over by a reveal, and when the screen is left, without a tap on save. Input
 * the writer does not take (admission closed by a reveal, a screen left over, or the setting not read yet) is not
 * put into the field. [readOnly]: shown, but takes no input. [onDeleted]: the measurement no longer exists.
 */
@Composable
fun NoteEditor(
    id: String,
    stored: String?,
    vm: MorningViewModel,
    under: BlindMode,
    readOnly: Boolean = false,
    minLines: Int = 1,
    onDeleted: () -> Unit = {},
) {
    // Only the field text goes into saved state, and it is read only when the writer has no session (process ended).
    val editor = rememberSaveable(
        id,
        saver = Saver<NoteEditorView, String>(
            save = { it.field },
            restore = { vm.openNoteEditor(id, stored = stored, restored = it) },
        ),
    ) { vm.openNoteEditor(id, stored = stored, restored = null) }
    DisposableEffect(editor) { onDispose { editor.close() } }
    // Restored text not taken yet is offered again whenever the mode shown or the admission changes.
    val admission by vm.noteAdmission.collectAsStateWithLifecycle()
    LaunchedEffect(editor, under, admission) { editor.show(under) }
    if (editor.deleted) {
        LaunchedEffect(editor) { onDeleted() }
        Muted(stringResource(R.string.morning_deleted_meanwhile))
        return
    }
    val scope = rememberCoroutineScope()
    val locked = readOnly || editor.discarding
    OutlinedTextField(
        value = editor.field,
        onValueChange = { editor.type(it, under) },
        modifier = Modifier.fillMaxWidth().then(rememberKeepAboveKeyboard(below = 56.dp)),
        placeholder = { Text(stringResource(R.string.morning_note_hint)) },
        minLines = minLines,
        readOnly = locked,
    )
    when (editor.status) {
        NoteStatus.FAILED -> {
            Text(stringResource(R.string.blind_note_failed), color = MaterialTheme.colorScheme.error)
            // Wraps, so both buttons fit with large fonts on a narrow screen.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { editor.save(under) }, enabled = !locked) { Text(stringResource(R.string.morning_note_save)) }
                TextButton(
                    // Really discarded only when the writer says so; otherwise the field stays and shows the outcome.
                    onClick = { scope.launch { editor.discard() } },
                    enabled = !locked,
                ) { Text(stringResource(R.string.blind_note_discard)) }
            }
        }
        NoteStatus.SAVING -> Muted(stringResource(R.string.blind_note_saving))
        NoteStatus.UNSAVED -> {
            Muted(stringResource(R.string.blind_note_unsaved))
            Button(onClick = { editor.save(under) }, enabled = !locked) { Text(stringResource(R.string.morning_note_save)) }
        }
        NoteStatus.SAVED -> Muted(stringResource(R.string.blind_note_saved))
        NoteStatus.NONE -> Unit
    }
}

/** The measurement shown was deleted meanwhile (here or elsewhere): says so and closes the screen. */
@Composable
fun DeletedMeanwhile(onDeleted: () -> Unit) {
    LaunchedEffect(Unit) { onDeleted() }
    Muted(stringResource(R.string.morning_deleted_meanwhile), Modifier.padding(16.dp))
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
