package malteish.athlete.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest

/**
 * For a text field on a scrolling screen: while it has focus, the field and [below] of space under it (room for
 * the button that saves it) are scrolled into view, and again whenever the keyboard's height changes, so the
 * keyboard never covers them. The screen leaves room for the keyboard itself (`imePadding` in [AppRoot]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberKeepAboveKeyboard(below: Dp = 0.dp): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val belowPx = with(density) { below.toPx() }
    // The keyboard height is read in a snapshot flow, not in composition: otherwise every screen with a text field
    // would recompose on each frame of the keyboard animation, focused or not.
    LaunchedEffect(focused) {
        if (!focused) return@LaunchedEffect
        snapshotFlow { ime.getBottom(density) }.collectLatest {
            requester.bringIntoView(Rect(0f, 0f, size.width.toFloat(), size.height + belowPx))
        }
    }
    return remember(requester) {
        Modifier
            .bringIntoViewRequester(requester)
            .onSizeChanged { size = it }
            .onFocusChanged { focused = it.hasFocus }
    }
}
