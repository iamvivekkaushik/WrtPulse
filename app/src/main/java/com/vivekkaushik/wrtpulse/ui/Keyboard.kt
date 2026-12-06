package com.vivekkaushik.wrtpulse.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest

/**
 * Ends this element at the keyboard's top edge while the keyboard is open, so whatever scrolls
 * inside it can be scrolled clear of the keyboard. The window is edge to edge and the manifest
 * leaves the keyboard's inset to Compose, so a page that does not ask for this keeps its full
 * height and the keyboard simply covers its lower part.
 *
 * [alreadyCovered] is the height of what sits under this element and stays put: the bottom
 * nav. The keyboard covers that row first, so only the rest of its height is taken from here;
 * without it the page would stop a nav's height short of the keyboard.
 *
 * The inset is read while measuring, not while composing, so nothing recomposes as the
 * keyboard slides.
 */
fun Modifier.makeRoomForKeyboard(alreadyCovered: Dp = 0.dp): Modifier =
    consumeWindowInsets(PaddingValues(bottom = alreadyCovered)).imePadding()

/** Left between what is brought into view and the keyboard's top edge. */
private val KeyboardGap = 12.dp

/**
 * Scrolls this element into view while a text field inside it has focus.
 *
 * A text field asks for this itself, but once, the moment it takes focus, while the page is
 * still full height, and only for its line of text. The keyboard then rises and shrinks the
 * page under it, and nothing asks again. Here the request is repeated as the keyboard's inset
 * changes, so the last one is made against the settled height, and again when the element
 * changes height, so a message that appears under a field while typing comes into view too.
 *
 * On a wrapper (a field with its button, a whole card) the page shows all of it when it fits.
 * Two of these may nest: the scroll container takes the largest request that fits its
 * viewport, so a card too tall for a short window falls back to the row inside it.
 */
@Composable
fun Modifier.keepInViewWhileTyping(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(focused, density) {
        if (!focused) return@LaunchedEffect
        val gap = with(density) { KeyboardGap.toPx() }
        // Read here rather than in the composition: a form has ten of these, and none of them
        // should recompose on every frame of the keyboard's slide.
        snapshotFlow { ime.getBottom(density) to size }.collectLatest { (_, now) ->
            try {
                requester.bringIntoView(Rect(0f, 0f, now.width.toFloat(), now.height + gap))
            } catch (e: CancellationException) {
                // A finger on the page ends the scroll and cancels the request with it. That
                // must not end the watching: the next change of the inset asks again.
                currentCoroutineContext().ensureActive()
            }
        }
    }
    return bringIntoViewRequester(requester)
        .onSizeChanged { size = it }
        // hasFocus, not isFocused: the field is a child of the element this sits on.
        .onFocusChanged { focused = it.hasFocus }
}
