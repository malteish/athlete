package malteish.athlete.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import malteish.athlete.R

@Composable
internal fun ThemeMenu() {
    val current = LocalTheme.current
    val setTheme = LocalSetTheme.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                painterResource(R.drawable.ic_palette),
                contentDescription = stringResource(R.string.theme_choose, stringResource(current.label)),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            AppTheme.entries.forEach { theme ->
                val active = theme == current
                DropdownMenuItem(
                    modifier = Modifier.semantics { selected = active },
                    text = { Text(stringResource(theme.label)) },
                    leadingIcon = {
                        Box(
                            Modifier.size(24.dp).background(theme.palette.background, CircleShape)
                                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(12.dp).background(theme.palette.primary, CircleShape))
                        }
                    },
                    trailingIcon = {
                        if (active) Icon(painterResource(R.drawable.ic_check), null, tint = MaterialTheme.colorScheme.primary)
                    },
                    onClick = {
                        expanded = false
                        if (!active) setTheme(theme)
                    },
                )
            }
        }
    }
}
