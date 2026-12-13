package malteish.athlete.ui.morning

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import malteish.athlete.R
import malteish.athlete.data.MorningMeasurementEntity
import malteish.athlete.morning.Feeling
import malteish.athlete.morning.NoteWrite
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
 * The scale with one tap per point; a pick is saved at once through the ordered writer (classified blind or not like
 * a note), and can be changed or cleared. [stored] is the rating as loaded. On first composition the picker starts
 * from a submission still saving or failed, else from [stored]. A failed save says so, with "save again" and
 * "discard", which drops the failed write (so it no longer keeps values hidden) and shows the last stored rating.
 */
@Composable
fun FeelingPicker(id: String, stored: Int?, vm: MorningViewModel) {
    val res = LocalResources.current
    val writes by vm.feelingWrites.collectAsStateWithLifecycle()
    val write = writes[id]
    val open = write?.takeIf { it.status == NoteWrite.Status.SAVING || it.status == NoteWrite.Status.FAILED }
    var picked by rememberSaveable(id) { mutableStateOf(if (open != null) open.feeling else stored) }
    // The rating known to be stored: the loaded one, then each own submission once it is stored.
    var confirmed by rememberSaveable(id) { mutableStateOf(stored) }
    var latest by remember(id) { mutableStateOf(open?.seq) }
    val own = write?.takeIf { latest != null && it.seq == latest }
    LaunchedEffect(own) { if (own?.status == NoteWrite.Status.STORED) confirmed = own.feeling }
    fun pick(value: Int?) {
        picked = value
        latest = vm.saveFeeling(id, value)
    }
    FlowRow(
        Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Feeling.RANGE.forEach { v ->
            ChoiceChip(
                selected = picked == v,
                onClick = { if (picked != v) pick(v) },
                label = { Text(feelingText(res, v)) },
            )
        }
    }
    if (picked != null) {
        TextButton(onClick = { pick(null) }) { Text(stringResource(R.string.feeling_clear)) }
    } else {
        Muted(stringResource(R.string.feeling_none))
    }
    when (own?.status) {
        NoteWrite.Status.FAILED -> {
            Text(stringResource(R.string.feeling_failed), color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { pick(picked) }) { Text(stringResource(R.string.feeling_retry)) }
                TextButton(onClick = {
                    vm.discardFeeling(id)
                    picked = confirmed
                }) { Text(stringResource(R.string.feeling_discard)) }
            }
        }
        NoteWrite.Status.SAVING -> Muted(stringResource(R.string.blind_note_saving))
        else -> Unit
    }
}

/** For a measurement taken blind: the rating as given blind and, if it changed since, when (spec 3.11). */
@Composable
fun BlindFeelingLines(m: MorningMeasurementEntity, zone: ZoneId) {
    if (m.blindPeriod == null) return
    val at = m.blindFeelingUtcMs ?: return
    val res = LocalResources.current
    if (m.feeling != m.blindFeeling) {
        Text(stringResource(R.string.feeling_blind_original, Format.dateTime(at, zone), feelingText(res, m.blindFeeling)), style = MaterialTheme.typography.bodyMedium)
        m.feelingEditedUtcMs?.let { Muted(stringResource(R.string.feeling_blind_edited, Format.dateTime(it, zone))) }
    } else {
        Muted(stringResource(R.string.feeling_blind_unchanged, Format.dateTime(at, zone), feelingText(res, m.blindFeeling)))
    }
}
