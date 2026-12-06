package com.vivekkaushik.wrtpulse.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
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
 * For an element inside the app's root, which has already padded for the system bars.
 * [alreadyCovered] is the height of what sits under this element and stays put: the bottom
 * nav. The keyboard covers the bars' strip and that row first, so only the rest of its height
 * is taken from here; without it the page would stop a nav's height short of the keyboard.
 *
 * The height is worked out from the insets themselves rather than with consumeWindowInsets()
 * and imePadding(). That pair lost the consumed part whenever it was put back on an element
 * that had been without it (coming back from the Terminal), and the page then stopped a nav's
 * height short. Nothing is consumed here either, so nothing under this element should add an
 * imePadding() of its own.
 *
 * The insets are read while measuring, not while composing, so nothing recomposes as the
 * keyboard slides.
 */
@Composable
fun Modifier.makeRoomForKeyboard(alreadyCovered: Dp = 0.dp): Modifier {
    val keyboard = WindowInsets.ime
    val bars = WindowInsets.systemBars
    return layout { measurable, constraints ->
        // Both insets are measured up from the window's bottom edge.
        val room = (keyboard.getBottom(this) - bars.getBottom(this) - alreadyCovered.roundToPx()).coerceAtLeast(0)
        val placeable = measurable.measure(constraints.offset(vertical = -room))
        layout(placeable.width, constraints.constrainHeight(placeable.height + room)) {
            placeable.place(0, 0)
        }
    }
}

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
 * On a wrapper (a field with its button, a whole card) the page shows all of it when it fits,
 * and its top when it does not. One of these may sit inside another, a row inside its card:
 * both ask, so a window too short for the card still has the row's request to go by.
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
