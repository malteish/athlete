package malteish.athlete.ui.morning

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import malteish.athlete.R
import malteish.athlete.morning.Feeling
import malteish.athlete.ui.ChoiceChip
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

/** The scale with one tap per point, marking [stored]; a tap saves at once ([onPick]), "clear" removes the rating. */
@Composable
fun FeelingPicker(stored: Int?, onPick: (Int?) -> Unit) {
    val res = LocalResources.current
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Feeling.RANGE.forEach { v ->
            ChoiceChip(selected = stored == v, onClick = { if (stored != v) onPick(v) }, label = { Text(feelingText(res, v)) })
        }
    }
    if (stored != null) {
        TextButton(onClick = { onPick(null) }) { Text(stringResource(R.string.feeling_clear)) }
    } else {
        Muted(stringResource(R.string.feeling_none))
    }
}
