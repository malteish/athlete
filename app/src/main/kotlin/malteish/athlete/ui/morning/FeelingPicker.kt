package malteish.athlete.ui.morning

import android.content.res.Resources
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import malteish.athlete.R
import malteish.athlete.morning.Feeling
import malteish.athlete.ui.LocalTheme
import malteish.athlete.ui.tabular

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
    val colors = MaterialTheme.colorScheme
    val palette = LocalTheme.current.palette
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            Feeling.RANGE.forEach { v ->
                val selected = stored == v
                val accent = palette.enduranceAccent
                val ink = if (selected) accent else colors.onSurface
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (selected) palette.ratingSelection else Color.Transparent)
                        .selectable(selected, role = Role.RadioButton) { if (!selected) onPick(v) }
                        .heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(v.toString(), color = if (selected) ink else colors.onSurfaceVariant, style = MaterialTheme.typography.titleMedium.tabular())
                    Face(v, ink)
                    Text(
                        stringResource(feelingLabel(v)).replaceFirstChar { it.titlecase() }, Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge, color = ink, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    )
                    if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = ink)
                }
                if (v != Feeling.RANGE.last) HorizontalDivider(color = colors.surfaceContainerHigh)
            }
        }
    }
}

/** Redundant with the spoken number and label. Every point uses the same ink. */
@Composable
private fun Face(value: Int, ink: Color) {
    Canvas(Modifier.size(24.dp)) {
        val u = size.minDimension / 24f
        val bend = (value - 3) * u
        drawCircle(ink, 10 * u, style = Stroke(1.6f * u))
        for (x in listOf(8.5f, 15.5f)) drawCircle(ink, 1.15f * u, Offset(x * u, 9.5f * u))
        val mouth = Path().apply {
            moveTo(7.5f * u, 15 * u - bend)
            quadraticTo(12 * u, 15 * u + 2.5f * bend, 16.5f * u, 15 * u - bend)
        }
        drawPath(mouth, ink, style = Stroke(1.6f * u, cap = StrokeCap.Round))
    }
}
