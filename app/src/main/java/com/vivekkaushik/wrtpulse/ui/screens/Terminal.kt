package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.media.AudioManager
import android.view.HapticFeedbackConstants
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.data.RecentCommands
import com.vivekkaushik.wrtpulse.data.SnippetDraft
import com.vivekkaushik.wrtpulse.data.SnippetSafety
import com.vivekkaushik.wrtpulse.data.SnippetSearch
import com.vivekkaushik.wrtpulse.data.SnippetText
import com.vivekkaushik.wrtpulse.data.TermEngine
import com.vivekkaushik.wrtpulse.data.TerminalSessions
import com.vivekkaushik.wrtpulse.db.SnippetEntity
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.BlinkingCaret
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.HorizontalHairline
import com.vivekkaushik.wrtpulse.ui.MainTab
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.RevealAction
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.SwipeToReveal
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.WrtNavRail
import com.vivekkaushik.wrtpulse.ui.WrtNavRailWidth
import com.vivekkaushik.wrtpulse.ui.dashedBorder
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.LocalWindowLayout
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import com.vivekkaushik.wrtpulse.ui.theme.WrtPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val ESC = "\u001b"

/**
 * What a key actually puts on the wire. Ctrl folds a letter to its control code and shift
 * upper-cases it; Alt is sent the way terminals have always sent Meta — an ESC in front of
 * whatever the key would have been on its own, so it composes with the other two.
 */
internal fun keyPayload(text: String, ctrl: Boolean, shift: Boolean, alt: Boolean): String {
    val base = when {
        ctrl && text.length == 1 && text[0].lowercaseChar() in 'a'..'z' ->
            (text[0].lowercaseChar() - 'a' + 1).toChar().toString()
        shift && text.length == 1 && text[0] in 'a'..'z' -> text.uppercase()
        else -> text
    }
    return if (alt) ESC + base else base
}

/**
 * A drag along the space bar, between two readings of the finger: the x the next arrow key is
 * measured from, and whether the touch has become a drag yet.
 */
internal data class SpaceDrag(val anchor: Float, val dragging: Boolean = false)

/**
 * The drag once the finger is at [x], and the arrow keys that move owes: negative for left,
 * positive for right. The first takes [enter] of travel, so a tap that slips a little is still
 * a space; each one after that takes [step], measured from where the last one fired, so a slow
 * drag and a fast one over the same distance send the same keys.
 */
internal fun SpaceDrag.movedTo(x: Float, enter: Float, step: Float): Pair<SpaceDrag, Int> {
    var anchor = anchor
    var dragging = dragging
    var keys = 0
    while (true) {
        val stride = if (dragging) step else enter
        if (abs(x - anchor) < stride) break
        val direction = if (x > anchor) 1 else -1
        anchor += direction * stride
        dragging = true
        keys += direction
    }
    return SpaceDrag(anchor, dragging) to keys
}

/** Hold-to-repeat timings, matched to the platform keyboard's feel. */
private const val REPEAT_START_MS = 400L
private const val REPEAT_INTERVAL_MS = 55L

/** Repeats with no echo change before backspace counts as "nothing left to delete". */
private const val BOUNDARY_REPEATS = 4
private const val BOUNDARY_VOLUME = 0.3f

/**
 * A key press with the platform's keyboard tick. Repeating keys (backspace, arrows) keep
 * firing while held, buzzing every few repeats so a long delete feels like a ratchet rather
 * than one continuous hum. [onPressedChange] brackets the whole hold, so a key can light up
 * for as long as the finger is on it and let go on release or on a cancelled gesture.
 */
@Composable
private fun Modifier.keyPress(
    repeat: Boolean = false,
    haptic: Int = HapticFeedbackConstants.KEYBOARD_TAP,
    onPressedChange: (Boolean) -> Unit = {},
    onTap: () -> Unit,
): Modifier {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    return this.pointerInput(onTap, repeat) {
        detectTapGestures(
            onPress = {
                onPressedChange(true)
                view.performHapticFeedback(haptic)
                onTap()
                val repeats = if (!repeat) null else scope.launch {
                    delay(REPEAT_START_MS)
                    var fired = 0
                    while (true) {
                        onTap()
                        if (fired++ % 4 == 0) view.performHapticFeedback(haptic)
                        delay(REPEAT_INTERVAL_MS)
                    }
                }
                try {
                    tryAwaitRelease()
                } finally {
                    repeats?.cancel()
                    onPressedChange(false)
                }
            },
        )
    }
}

/**
 * A struck key behaves like the rest of the screen does: it snaps to the same solid accent
 * block [BlinkingCaret] draws, with the glyph knocked out of it, then falls to a held level
 * and decays away on release the way [StatusDot]'s ring does. Nothing eases in and nothing
 * moves — the strike lands on the same frame as the touch.
 */
private const val STRIKE_FALL_MS = 90
private const val STRIKE_DECAY_MS = 260

/** What is left burning in while the finger stays down. */
private const val STRIKE_SUSTAIN = 0.45f

/** 1 at the instant of the strike, [STRIKE_SUSTAIN] while held, 0 once it has decayed. */
@Composable
private fun strikeGlow(pressed: Boolean): Float {
    val glow = remember { Animatable(0f) }
    LaunchedEffect(pressed) {
        if (pressed) {
            glow.snapTo(1f)
            glow.animateTo(STRIKE_SUSTAIN, tween(STRIKE_FALL_MS, easing = LinearEasing))
        } else {
            glow.animateTo(0f, tween(STRIKE_DECAY_MS, easing = LinearEasing))
        }
    }
    return glow.value
}
private const val DEL = "\u007f"

/**
 * The terminal is dark in both themes: its screen, tab strip, extra keys and keyboard read
 * the dark palette whatever the app is painted in. The snippets drawer and its dialogs sit
 * over it like any other sheet, so they follow the theme ([Wrt]).
 */
private val Term = WrtPalette.Dark

/** Long-press selection in the output, in the dark palette's accent like the rest of it. */
private val TermSelection = TextSelectionColors(handleColor = Term.Accent, backgroundColor = Term.Accent.copy(alpha = 0.4f))

private val promptPrefix: AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(color = Term.Green)) { append("root@home") } // i18n-keep: demo shell output
    withStyle(SpanStyle(color = Term.TextDim)) { append(":~# ") } // i18n-keep: demo shell output
}

/** A rendered terminal line: either a command after the prompt, or program output. */
data class TermLine(val text: AnnotatedString, val isPrompt: Boolean)

fun initialTerminalLines(): List<TermLine> = listOf(
    TermLine(buildAnnotatedString { append(promptPrefix); append("uptime") }, true), // i18n-keep: demo shell output
    TermLine(AnnotatedString(" 14:02:11 up 18 days, 4:12, load average: 0.42, 0.38, 0.31"), false), // i18n-keep: demo shell output
    TermLine(buildAnnotatedString { append(promptPrefix); append("ubus call system board | jsonfilter -e '@.model'") }, true), // i18n-keep: demo shell output
    TermLine(AnnotatedString("GL.iNet GL-MT6000"), false), // i18n-keep: demo shell output
    TermLine(buildAnnotatedString { append(promptPrefix); append("logread -f") }, true), // i18n-keep: demo shell output
    TermLine(buildAnnotatedString {
        withStyle(SpanStyle(color = Term.TextDim)) { append("Fri Aug 29 14:02:14 ") } // i18n-keep: demo shell output
        withStyle(SpanStyle(color = Term.Blue)) { append("dnsmasq-dhcp") } // i18n-keep: demo shell output
        append("[3121]: DHCPACK(br-lan) 192.168.1.34") // i18n-keep: demo shell output
    }, false),
    TermLine(buildAnnotatedString {
        withStyle(SpanStyle(color = Term.TextDim)) { append("Fri Aug 29 14:02:17 ") } // i18n-keep: demo shell output
        withStyle(SpanStyle(color = Term.Amber)) { append("hostapd") } // i18n-keep: demo shell output
        append(": wlan1: STA aa:5c:1e:88:04:2b associated") // i18n-keep: demo shell output
    }, false),
    TermLine(buildAnnotatedString {
        withStyle(SpanStyle(color = Term.TextDim)) { append("Fri Aug 29 14:02:21 ") } // i18n-keep: demo shell output
        withStyle(SpanStyle(color = Term.Red)) { append("kernel") } // i18n-keep: demo shell output
        append(": [162.44] DROP wan in: tcp dpt:23") // i18n-keep: demo shell output
    }, false),
)

// Fixed-height chrome, at full size and at the floor it shrinks to. A 1440x3120 phone in
// landscape leaves ~307dp of content: the tab strip, extra-keys row and keyboard at full size
// come to 264dp on their own, and with the bottom nav's 63dp that left the output pane zero
// rows. The chrome gives up its height first, and stops once the output has MIN_OUTPUT.
private val TAB_STRIP = 42.dp to 34.dp
private val EXTRA_KEY = 32.dp to 24.dp
private val EXTRA_PAD = 6.dp to 3.dp
private val KEY = 36.dp to 26.dp
private val KEY_GAP = 5.dp to 3.dp
private val KB_TOP = 7.dp to 4.dp
private val KB_BOTTOM = 9.dp to 5.dp
private val OUTPUT_PAD = 12.dp to 6.dp

/** Roughly four rows of output plus its padding — below this the terminal stops being one. */
internal val MIN_OUTPUT = 100.dp

private const val KEY_ROWS = 4

/** [full] at squeeze 1, the floor at 0. */
private fun Pair<Dp, Dp>.at(squeeze: Float): Dp = lerp(second, first, squeeze)

/** Every height that changes with the window, so one measure drives the whole screen. */
@Immutable
internal data class TermMetrics(
    val squeeze: Float,
    val showExtraKeys: Boolean,
    /** How much bigger than a phone's the keys are drawn. */
    val keyScale: Float,
) {
    val tabStrip = TAB_STRIP.at(squeeze)
    val extraKey = EXTRA_KEY.at(squeeze)
    val extraPad = EXTRA_PAD.at(squeeze)
    val key = KEY.at(squeeze)
    val keyGap = KEY_GAP.at(squeeze)
    val kbTop = KB_TOP.at(squeeze)
    val kbBottom = KB_BOTTOM.at(squeeze)
    val outputPad = OUTPUT_PAD.at(squeeze)
}

/** Height of everything but the output pane. Affine in [squeeze], which is what lets us solve it. */
internal fun chromeHeight(squeeze: Float, extraKeys: Boolean, keyScale: Float = 1f): Dp {
    val strip = TAB_STRIP.at(squeeze) + 1.dp
    val extras =
        if (extraKeys) EXTRA_PAD.at(squeeze) * 2 + EXTRA_KEY.at(squeeze) + 2.dp else 0.dp
    val keyboard = KB_TOP.at(squeeze) + KB_BOTTOM.at(squeeze) +
        KEY.at(squeeze) * KEY_ROWS + KEY_GAP.at(squeeze) * (KEY_ROWS - 1)
    return strip + (extras + keyboard) * keyScale
}

/** Content height the Terminal needs before anything has to shrink or hide. */
val TerminalRoomyHeight: Dp = chromeHeight(squeeze = 1f, extraKeys = true) + MIN_OUTPUT

/** The one style the grid is drawn in; the pty size is measured from it too. */
private val TERM_LINE_HEIGHT = 19.sp
private val TERM_TEXT = mono(11.5f, 400, Wrt.TermText, lineHeight = TERM_LINE_HEIGHT)

/** Enough glyphs that rounding in a single advance cannot skew the average. */
private const val PROBE_CHARS = 64

/** The caret can sit past the last glyph of a full cursor row, so a column is held back for it. */
private val CARET_RESERVE = 9.dp

/** A bar rather than a block: mid-line it sits between two glyphs and must hide neither. */
private val CARET_WIDTH = 2.dp
private val CARET_HEIGHT = 14.dp

/** One column of the grid, in pixels, measured off the mono face rather than assumed. */
private fun monoAdvance(measurer: TextMeasurer): Float =
    measurer.measure(AnnotatedString("M".repeat(PROBE_CHARS)), TERM_TEXT).size.width / // i18n-keep: a glyph to measure the mono advance
        PROBE_CHARS.toFloat()

internal fun termMetricsFor(available: Dp, keyScale: Float = 1f): TermMetrics {
    // Ctrl/Esc/arrows matter more in a shell than tall letter keys, so they are the last thing
    // dropped — only when even the fully squeezed chrome cannot leave a readable output pane.
    val extraKeys = chromeHeight(squeeze = 0f, extraKeys = true, keyScale) + MIN_OUTPUT <= available
    val floor = chromeHeight(0f, extraKeys, keyScale)
    val full = chromeHeight(1f, extraKeys, keyScale)
    val squeeze = ((available - MIN_OUTPUT - floor) / (full - floor)).coerceIn(0f, 1f)
    return TermMetrics(squeeze, extraKeys, keyScale)
}

/**
 * Columns and rows for the pty, taken from the pane the output is actually drawn in. The
 * advance is measured off the mono face rather than assumed — the old fixed 48 columns left
 * half a tablet empty and wrapped lines that had room to spare.
 */
@Composable
private fun rememberPtySize(width: Dp, height: Dp, metrics: TermMetrics): IntSize {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(width, height, metrics, measurer, density) {
        val advance = monoAdvance(measurer)
        with(density) {
            val textWidth = (width - metrics.outputPad * 2 - CARET_RESERVE).toPx()
            val textHeight = (height - chromeHeight(metrics.squeeze, metrics.showExtraKeys, metrics.keyScale) -
                metrics.outputPad * 2).toPx()
            IntSize(
                (textWidth / advance).toInt().coerceAtLeast(TermEngine.MIN_COLS),
                (textHeight / TERM_LINE_HEIGHT.toPx()).toInt().coerceAtLeast(TermEngine.MIN_ROWS),
            )
        }
    }
}

/**
 * The row the cursor is on, with the caret drawn over it at [col] (#91) rather than after its
 * text: an arrow key moves the shell's cursor back into the line.
 *
 * The caret's place is read off the row's own layout, the one on screen, so it lands on the
 * right visual line of a row that has soft-wrapped (one typed in a wider window, or one of
 * double-width glyphs), and a glyph the mono face borrows from another font does not throw it
 * off. Past the text, where the shell can park the cursor, it carries on in whole columns. The
 * bar straddles the boundary between two glyphs, as a text caret does, except at column 0
 * where it would be cut off.
 */
@Composable
private fun CursorRow(line: AnnotatedString, row: Int, col: Int) {
    val measurer = rememberTextMeasurer()
    val advance = remember(measurer) { monoAdvance(measurer) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Box {
        Text(line, style = TERM_TEXT, onTextLayout = { layout = it })
        DisableSelection {
            Box(
                // Read at placement, after the text beside it has been measured, so the caret
                // moves in the same frame as the text it belongs to.
                Modifier.offset {
                    val drawn = layout ?: return@offset IntOffset.Zero
                    val inText = col.coerceIn(0, drawn.layoutInput.text.length)
                    val at = drawn.getCursorRect(inText)
                    val x = at.left + (col - inText) * advance - CARET_WIDTH.toPx() / 2
                    val y = at.top + (at.height - CARET_HEIGHT.toPx()) / 2
                    IntOffset(x.roundToInt().coerceAtLeast(0), y.roundToInt())
                }
            ) {
                // Every move restarts the blink in its solid half, so the caret can be followed
                // while it travels instead of vanishing for half of each cycle.
                key(row, col) {
                    BlinkingCaret(width = CARET_WIDTH, height = CARET_HEIGHT, color = Term.Accent)
                }
            }
        }
    }
}

@Composable
fun TerminalScreen(
    sessions: TerminalSessions?,
    routerName: String,
    lines: SnapshotStateList<TermLine>,
    pendingCommand: String,
    snippetsOpen: Boolean,
    onToggleSnippets: (Boolean) -> Unit,
    onInsertSnippet: (String) -> Unit,
    /** A hold: true once it ran, false when the shell was not at its prompt and nothing went. */
    onRunSnippet: (String) -> Boolean,
    /** Whether a hold could run now; asked before a hold puts its question to the user. */
    canRunSnippet: () -> Boolean = { true },
    /** The user's own snippets offered on this router: its own, and the ones for every router. */
    snippets: List<SnippetEntity> = emptyList(),
    /** What "Only for" keeps a snippet to — the router in hand. Null hides the switch. */
    snippetScope: String? = null,
    /** Stores a New or Edit dialog's snippet: true once it is saved, false when it wasn't. */
    onSaveSnippet: suspend (SnippetDraft) -> Boolean = { false },
    onDeleteSnippet: (SnippetEntity) -> Unit = {},
    /** A tap on the rail, which a tablet draws in here so the keys can run under it. */
    onTab: (MainTab) -> Unit = {},
    /** Whether a tablet's keys are in two halves. Null until picked: the window's shape decides. */
    splitKeys: Boolean? = null,
    onSplitKeys: (Boolean) -> Unit = {},
) {
    val tablet = LocalWindowLayout.current.tablet
    val scope = rememberCoroutineScope()
    val engine = sessions?.current
    var shift by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    // Watches whether the shell's echo actually shrank; a held backspace that changes
    // nothing means the cursor is already at the start of the input.
    var lastEchoLength by remember { mutableIntStateOf(-1) }
    var unchangedRepeats by remember { mutableIntStateOf(0) }

    // A finger is down on the space bar and its space has not gone out yet: the bar types on
    // release, since until then the touch may turn into a drag. Not state — nothing draws it.
    // Split keys have two bars.
    val spaceOwed = remember { booleanArrayOf(false, false) }

    fun sendKey(text: String) {
        if (engine == null) return
        // Every other key types on touch. One struck while the space bar is still down, as
        // two thumbs do, would overtake the space, so the space goes out ahead of it.
        if (text != " ") spaceOwed.forEachIndexed { bar, owed ->
            if (owed) {
                spaceOwed[bar] = false
                sendKey(" ")
            }
        }
        val payload = keyPayload(text, ctrl, shift, alt)
        // Every modifier is one-shot: it applies to this key and lets go. In the symbol layer
        // shift is a page, not a modifier, and stays until the layer is left.
        ctrl = false
        if (!symbols) shift = false
        alt = false
        scope.launch { engine.send(payload) }
    }

    // The height here is what is left after the system bars, the IME and the bottom nav, so
    // it is the honest budget the key rows have to fit inside.
    BoxWithConstraints(Modifier.fillMaxSize().background(Wrt.TermBg)) {
        val metrics = termMetricsFor(maxHeight, if (tablet) 1.2f else 1f)
        val pty = rememberPtySize(if (tablet) maxWidth - WrtNavRailWidth else maxWidth, maxHeight, metrics)
        val window = LocalWindowInfo.current.containerSize
        val split = tablet && (splitKeys ?: (window.width > window.height))
        // A half is 280 dp at the window's edge, where a thumb reaches; the rest stays empty.
        val gap = if (split) 1f - 560.dp / maxWidth else 0f
        LaunchedEffect(sessions, pty) { sessions?.resize(pty.width, pty.height) }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f)) {
            if (tablet) WrtNavRail(MainTab.Terminal, onTab)
            // A terminal runs left to right whatever the system language: columns count from the
            // left edge, and a mirrored layout would put the caret and the keys on the wrong side.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(Modifier.weight(1f)) {
            // tab strip
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(metrics.tabStrip)
                    .background(Wrt.TermBarBg)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (sessions == null) {
                        Row(
                            Modifier
                                .border(1.dp, Term.Accent.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .background(Wrt.TermTabActive, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Text(routerName, style = mono(11f, 400, Term.TextPrimary))
                            Text("×", style = mono(11f, 400, Term.TextDim))
                        }
                        Box(
                            Modifier
                                .border(1.dp, Wrt.TermTabBorder, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) { Text("bpi-r3-lab", style = mono(11f, 400, Term.TextDim)) } // i18n-keep: demo router name
                    } else {
                        sessions.tabs.forEachIndexed { i, tab ->
                            val active = i == sessions.selected
                            Row(
                                Modifier
                                    .border(
                                        1.dp,
                                        if (active) Term.Accent.copy(alpha = 0.35f) else Wrt.TermTabBorder,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .let { if (active) it.background(Wrt.TermTabActive, RoundedCornerShape(8.dp)) else it }
                                    .clickable { sessions.select(i) }
                                    .padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Text(
                                    if (i == 0) routerName else "$routerName ${i + 1}",
                                    style = mono(11f, 400, if (active) Term.TextPrimary else Term.TextDim),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                if (!tab.connected) {
                                    Text(
                                        if (tab.status == TermEngine.Status.Opening) "…" else "!",
                                        style = mono(11f, 600, Term.Amber),
                                    )
                                }
                                Text(
                                    "×",
                                    style = mono(12f, 400, Term.TextDim),
                                    modifier = Modifier
                                        .keyPress { sessions.close(i) }
                                        .padding(horizontal = 4.dp),
                                )
                            }
                        }
                    }
                    Box(
                        Modifier
                            .border(1.dp, Wrt.TermTabBorder, RoundedCornerShape(8.dp))
                            .let { if (sessions != null) it.keyPress { sessions.open() } else it }
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                    ) { Text("+", style = mono(11f, 400, Term.TextDim)) }
                }
                Spacer(Modifier.width(10.dp))
                if (tablet) {
                    Icon(
                        WrtIcons.SplitKeyboard, stringResource(R.string.terminal_cd_split),
                        Modifier.size(19.dp).toggleable(split, role = Role.Switch, onValueChange = onSplitKeys),
                        tint = if (split) Term.Accent else Term.TextTertiary,
                    )
                    Spacer(Modifier.width(14.dp))
                }
                if (engine != null) {
                    Icon(
                        WrtIcons.Paste, stringResource(R.string.common_cd_paste),
                        Modifier
                            .size(17.dp)
                            .keyPress {
                                // Trailing newlines are dropped so a pasted command lands at
                                // the prompt for review instead of running itself.
                                val text = clipboard.getText()?.text?.trimEnd('\n', '\r')
                                if (!text.isNullOrEmpty()) scope.launch { engine.send(text) }
                            },
                        tint = Term.TextTertiary,
                    )
                    Spacer(Modifier.width(14.dp))
                }
                Icon(
                    WrtIcons.Lightning, stringResource(R.string.terminal_cd_snippets),
                    Modifier.size(17.dp).clickable { onToggleSnippets(!snippetsOpen) },
                    tint = if (snippetsOpen) Term.Accent else Term.TextTertiary,
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.TermBorder))
            // session
            val scroll = rememberScrollState()
            if (engine != null) {
                // The cursor's place is a key too: an arrow key changes nothing else, and it
                // should still bring a caret that was scrolled out of sight back into view.
                LaunchedEffect(
                    engine.screen.size, engine.current, engine.status,
                    engine.cursorRow, engine.cursorCol,
                ) {
                    scroll.scrollTo(scroll.maxValue)
                }
            }
            // Long-press the output to select and copy it.
            CompositionLocalProvider(LocalTextSelectionColors provides TermSelection) {
            SelectionContainer(Modifier.weight(1f)) {
            Column(
                Modifier
                    .verticalScroll(scroll)
                    .padding(metrics.outputPad)
            ) {
                if (engine != null) {
                    // The caret follows the cursor row, which the shell moves up to rewrite
                    // a command that wrapped across rows.
                    engine.screen.forEachIndexed { i, line ->
                        if (i == engine.cursorRow) {
                            CursorRow(line, row = i, col = engine.cursorCol)
                        } else {
                            Text(line, style = TERM_TEXT)
                        }
                    }
                    if (engine.error != null && engine.status != TermEngine.Status.Live) {
                        Text(
                            engine.error!!.resolve(),
                            style = mono(10.5f, 500, Term.Red, lineHeight = 17.sp),
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    if (sessions != null) ShellEndNote(engine, onReconnect = { sessions.reconnect(engine) })
                } else {
                    lines.forEachIndexed { i, line ->
                        Text(
                            line.text,
                            style = TERM_TEXT,
                            modifier = Modifier.padding(top = if (line.isPrompt && i > 0) 6.dp else 0.dp),
                        )
                    }
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            buildAnnotatedString { append(promptPrefix); append(pendingCommand) },
                            style = TERM_TEXT,
                        )
                        BlinkingCaret(width = CARET_WIDTH, height = CARET_HEIGHT, color = Term.Accent)
                    }
                }
            }
            }
            }
            }
            }
            }
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr,
                LocalDensity provides Density(LocalDensity.current.density * metrics.keyScale),
            ) {
            if (metrics.showExtraKeys) {
                ExtraKeysRow(
                    metrics = metrics,
                    gap = gap,
                    ctrl = ctrl,
                    alt = alt,
                    onCtrl = { ctrl = !ctrl },
                    onAlt = { alt = !alt },
                    onKey = ::sendKey,
                )
            }
            TerminalKeyboard(
                metrics = metrics,
                gap = gap,
                shift = shift,
                symbols = symbols,
                onShift = { shift = !shift },
                onSymbols = { symbols = !symbols; shift = false },
                onKey = ::sendKey,
                onBackspace = {
                    val echoed = engine?.current?.length ?: -1
                    if (engine != null && echoed == lastEchoLength) {
                        // Allow for the round trip before calling it stuck, then chirp
                        // every few repeats rather than on every one.
                        if (unchangedRepeats >= BOUNDARY_REPEATS &&
                            (unchangedRepeats - BOUNDARY_REPEATS) % 3 == 0
                        ) {
                            audio?.playSoundEffect(AudioManager.FX_KEYPRESS_INVALID, BOUNDARY_VOLUME)
                        }
                        unchangedRepeats++
                    } else {
                        unchangedRepeats = 0
                    }
                    lastEchoLength = echoed
                    sendKey(DEL)
                },
                onEnter = { sendKey("\r") },
                onSpaceHeld = { bar, held ->
                    if (held) {
                        spaceOwed[bar] = true
                    } else if (spaceOwed[bar]) {
                        spaceOwed[bar] = false
                        sendKey(" ")
                    }
                },
                onSpaceDropped = { bar -> spaceOwed[bar] = false },
                // Straight to the shell: a drag is not a keystroke, so it neither takes an
                // armed Ctrl, Alt or Shift nor uses it up before the key it was meant for.
                onArrow = { direction ->
                    val arrow = ESC + if (direction < 0) "[D" else "[C" // i18n-keep-all: arrow key escape sequences
                    if (engine != null) scope.launch { engine.send(arrow) }
                },
            )
            }
        }
        // snippets overlay — a black scrim in both themes, since what it dims is the terminal
        AnimatedVisibility(snippetsOpen, enter = fadeIn(tween(160)), exit = fadeOut(tween(140))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0x8C000000))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onToggleSnippets(false) }
            )
        }
        AnimatedVisibility(
            snippetsOpen,
            modifier = Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally(tween(220)) { it },
            exit = slideOutHorizontally(tween(180)) { it },
        ) {
            SnippetsDrawer(
                routerName = routerName,
                yours = snippets,
                recents = sessions?.recents.orEmpty(),
                scope = snippetScope,
                onInsert = onInsertSnippet,
                onRun = onRunSnippet,
                canRun = canRunSnippet,
                onClose = { onToggleSnippets(false) },
                onSave = onSaveSnippet,
                onDelete = onDeleteSnippet,
            )
        }
    }
}

/**
 * Under a tab whose shell has gone (#62): that another is on its way, or a way to ask for one.
 * A key or a paste asks too, and lands at the new shell's prompt.
 */
@Composable
private fun ShellEndNote(engine: TermEngine, onReconnect: () -> Unit) {
    val note = mono(10.5f, 500, Term.TextTertiary, lineHeight = 17.sp)
    DisableSelection {
        when (engine.status) {
            TermEngine.Status.Opening -> if (engine.error != null) {
                Text(stringResource(R.string.terminal_reconnecting), style = note, modifier = Modifier.padding(top = 4.dp))
            }
            TermEngine.Status.Live -> Unit
            TermEngine.Status.Lost, TermEngine.Status.Exited -> Column(Modifier.padding(top = 4.dp)) {
                if (engine.status == TermEngine.Status.Exited) {
                    Text(stringResource(R.string.terminal_shell_exited), style = note)
                }
                Text(
                    stringResource(
                        if (engine.status == TermEngine.Status.Exited) R.string.terminal_new_shell
                        else R.string.terminal_reconnect
                    ),
                    style = mono(11f, 600, Term.Accent, lineHeight = 17.sp),
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .clickable(role = Role.Button, onClick = onReconnect)
                        .padding(vertical = 6.dp),
                )
            }
        }
    }
}

/** How long a held snippet stays lit before the drawer slides away onto the shell running it. */
private const val RAN_CLOSE_MS = 260L

/** How long a refused hold says why. */
private const val REFUSED_NOTE_MS = 3_500L

/**
 * The drawer, design 15: search, the user's own snippets, New snippet, this session's
 * recent commands, then the built-in OpenWrt pack. Everything in it inserts on a tap and
 * runs on a hold.
 */
@Composable
private fun SnippetsDrawer(
    routerName: String,
    yours: List<SnippetEntity>,
    recents: List<String>,
    scope: String?,
    onInsert: (String) -> Unit,
    onRun: (String) -> Boolean,
    canRun: () -> Boolean,
    onClose: () -> Unit,
    onSave: suspend (SnippetDraft) -> Boolean,
    onDelete: (SnippetEntity) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    /** The New or Edit dialog's starting point, while it is open. */
    var editing by remember { mutableStateOf<SnippetDraft?>(null) }
    /** The command a hold is asking about, while its question is open. */
    var confirming by remember { mutableStateOf<String?>(null) }
    /** The snippet a swipe's Delete is asking about, while its question is open. */
    var deleting by remember { mutableStateOf<SnippetEntity?>(null) }
    val closer = rememberCoroutineScope()
    // A hold that ran lights its row, then the drawer gets out of the way of the output.
    val run: (String) -> Boolean = { command ->
        onRun(command).also { ran ->
            if (ran) closer.launch { delay(RAN_CLOSE_MS); onClose() }
        }
    }
    // A command that only reads runs on the hold. Anything that may change the router asks
    // first, Restart Wi-Fi included. A shell that isn't at its prompt turns the hold away
    // before any question, since Run couldn't go through anyway.
    val hold: (String) -> Hold = { command ->
        when {
            !canRun() -> Hold.Refused
            SnippetSafety.readsOnly(command) -> if (run(command)) Hold.Ran else Hold.Refused
            else -> {
                confirming = command
                Hold.Asked
            }
        }
    }
    val shownYours = yours.filter { SnippetSearch.matches(query, it.title, it.command) }
    val shownRecents = RecentCommands.offered(recents, yours, query)
    val resources = LocalResources.current
    val shownPack = Demo.snippets.map { resources.getString(it.title) to it }
        .filter { (title, s) -> SnippetSearch.matches(query, title, s.command) }
    Column(
        Modifier
            .width(272.dp)
            .fillMaxHeight()
            .background(Wrt.BgBar)
            .border(1.dp, Wrt.BorderCard)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.snippets_title), style = sans(15f, 650))
        Text(stringResource(R.string.snippets_hint), style = sans(10.5f, 400, Wrt.TextDim))
        SnippetSearchField(query) { query = it }
        if (shownYours.isNotEmpty()) {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionLabel(stringResource(R.string.snippets_section_yours), size = 9.5f)
                shownYours.forEach { s ->
                    // Keyed, so a delete or a search can't hand one card's hold state to the next.
                    key(s.id) {
                        SwipeToReveal(
                            actions = listOf(
                                RevealAction(stringResource(R.string.common_action_edit), WrtIcons.Pencil, Wrt.AccentInk) {
                                    editing = SnippetDraft(s.id, s.title, s.command, s.routerIdentity)
                                },
                                RevealAction(stringResource(R.string.common_action_delete), WrtIcons.Trash, Wrt.Red) { deleting = s },
                            ),
                            resetKey = s.id,
                            revealWidth = 54.dp,
                            corner = 11.dp,
                            base = Wrt.BgBar,
                        ) { swipe ->
                            SnippetCard(
                                title = s.title,
                                command = s.command,
                                tag = if (s.routerIdentity != null) routerTag(routerName) else null,
                                modifier = swipe,
                                onInsert = { onInsert(s.command) },
                                onRun = { hold(s.command) },
                            )
                        }
                    }
                }
            }
        }
        NewSnippetButton { editing = SnippetDraft(title = "", command = "") }
        if (shownRecents.isNotEmpty()) {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionLabel(stringResource(R.string.snippets_section_recent), size = 9.5f)
                RecentCommandsCard(
                    commands = shownRecents,
                    onInsert = onInsert,
                    onRun = hold,
                    onSave = { command -> editing = SnippetDraft(title = "", command = command) },
                )
            }
        }
        if (shownPack.isNotEmpty()) {
            SectionLabel(stringResource(R.string.snippets_section_pack), size = 9.5f, modifier = Modifier.padding(top = 4.dp))
            shownPack.forEach { (title, s) ->
                key(s.title) {
                    SnippetCard(
                        title = title,
                        command = s.command,
                        highlighted = s.highlighted,
                        onInsert = { onInsert(s.command) },
                        onRun = { hold(s.command) },
                    )
                }
            }
        }
        if (shownYours.isEmpty() && shownRecents.isEmpty() && shownPack.isEmpty()) {
            Text(
                stringResource(R.string.common_no_match, query.trim()),
                style = mono(10.5f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
    editing?.let { draft ->
        SnippetDialog(
            draft = draft,
            routerName = routerName,
            scope = scope,
            onDismiss = { editing = null },
            onSave = onSave,
        )
    }
    confirming?.let { command ->
        RunConfirmDialog(
            command = command,
            routerName = routerName,
            onDismiss = { confirming = null },
            onRun = { run(command) },
        )
    }
    deleting?.let { snippet ->
        DeleteSnippetDialog(
            snippet = snippet,
            onDismiss = { deleting = null },
            onDelete = { onDelete(snippet); deleting = null },
        )
    }
}

/** The router tag on a snippet kept for this router alone; a long name is cut short. */
private fun routerTag(routerName: String): String =
    routerName.uppercase().let { if (it.length > 14) it.take(13) + "…" else it }

@Composable
private fun SnippetSearchField(query: String, onQuery: (String) -> Unit) {
    val focus = LocalFocusManager.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(34.dp)
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(9.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(WrtIcons.Search, null, Modifier.size(13.dp), tint = Wrt.TextDim)
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(stringResource(R.string.snippets_search), style = sans(11f, 400, Wrt.TextDim))
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = sans(11f, 400, Wrt.TextPrimary),
                cursorBrush = SolidColor(Wrt.AccentInk),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                WrtIcons.Close, stringResource(R.string.snippets_cd_clear_search),
                Modifier.size(12.dp).clickable { onQuery("") },
                tint = Wrt.TextDim,
            )
        }
    }
}

/** What a hold did: ran its command, was turned away, or asked first. */
private enum class Hold { Ran, Refused, Asked }

/** Whether a hold just ran its snippet, or was turned away. */
@Stable
private class HoldState {
    var ran by mutableStateOf(false)
    var refused by mutableStateOf(false)
    /** Goes up with every hold, so each one's light or note lasts its full time from then. */
    var holds by mutableIntStateOf(0)
}

/**
 * Tap inserts, hold runs. The hold answers in the hand as well as on screen: a confirm tick
 * when the command went out, a reject buzz when the shell was not at its prompt, and the
 * long-press tick when it opened the question a command that may change the router asks.
 */
@Composable
private fun Modifier.insertOrRun(state: HoldState, onInsert: () -> Unit, onRun: () -> Hold): Modifier {
    val haptics = LocalHapticFeedback.current
    // Lit until the drawer starts to slide away, so a drawer opened again mid-slide shows
    // the card at rest.
    if (state.ran) LaunchedEffect(state.holds) { delay(RAN_CLOSE_MS); state.ran = false }
    if (state.refused) LaunchedEffect(state.holds) { delay(REFUSED_NOTE_MS); state.refused = false }
    return combinedClickable(
        onClickLabel = stringResource(R.string.snippets_cd_insert),
        onLongClickLabel = stringResource(R.string.snippets_cd_run),
        // The long-press buzz would land before we know whether it ran; ours says which.
        hapticFeedbackEnabled = false,
        onLongClick = {
            state.holds++
            when (onRun()) {
                Hold.Ran -> {
                    state.ran = true
                    state.refused = false
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                }
                Hold.Refused -> {
                    state.refused = true
                    haptics.performHapticFeedback(HapticFeedbackType.Reject)
                }
                Hold.Asked -> {
                    state.refused = false
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            }
        },
        onClick = onInsert,
    )
}

@Composable
private fun RefusedNote() {
    Text(
        stringResource(R.string.snippets_refused),
        style = sans(10.5f, 500, Wrt.AmberText),
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun SnippetCard(
    title: String,
    command: String,
    modifier: Modifier = Modifier,
    tag: String? = null,
    highlighted: Boolean = false,
    onInsert: () -> Unit,
    onRun: () -> Hold,
) {
    val hold = remember { HoldState() }
    val glow = strikeGlow(hold.ran)
    // Opaque even when lit: a Yours card sits on top of its Edit and Delete panel. The pack's
    // highlighted card keeps its 5% accent wash over the drawer, composited here.
    val restBorder = if (highlighted) Wrt.AccentInk.copy(alpha = 0.4f) else Wrt.BorderCard
    val restFill = if (highlighted) lerp(Wrt.BgBar, Wrt.Accent, 0.05f) else Wrt.BgCard
    Column(
        modifier
            .fillMaxWidth()
            .border(1.dp, lerp(restBorder, Wrt.AccentInk, glow), RoundedCornerShape(11.dp))
            .background(lerp(restFill, Wrt.Accent, 0.25f * glow), RoundedCornerShape(11.dp))
            .clip(RoundedCornerShape(11.dp))
            .insertOrRun(hold, onInsert, onRun)
            .padding(horizontal = 12.dp, vertical = 11.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(
                title,
                style = sans(12.5f, 650),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (tag != null) MonoTag(tag, size = 8f)
            if (highlighted || hold.ran) Icon(WrtIcons.PlayFilled, stringResource(R.string.snippets_cd_run), Modifier.size(13.dp), tint = Wrt.AccentInk)
        }
        Text(command, style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 4.dp))
        if (hold.refused) RefusedNote()
    }
}

/** The dashed row at the end of Yours. */
@Composable
private fun NewSnippetButton(onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .dashedBorder(Wrt.BorderInput, 11.dp)
            .clip(RoundedCornerShape(11.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Spacer(Modifier.weight(1f))
        Icon(WrtIcons.Plus, null, Modifier.size(13.dp), tint = Wrt.TextTertiary)
        Text(stringResource(R.string.snippets_new), style = sans(12f, 600, Wrt.TextTertiary))
        Spacer(Modifier.weight(1f))
    }
}

/** Recent · this session: one row per command, Save on each. Rows insert and run like cards. */
@Composable
private fun RecentCommandsCard(
    commands: List<String>,
    onInsert: (String) -> Unit,
    onRun: (String) -> Hold,
    onSave: (String) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(11.dp))
            .background(Wrt.BgCard, RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp)
    ) {
        commands.forEachIndexed { i, command ->
            if (i > 0) HorizontalHairline()
            // Keyed on the command: the list reorders as commands are run again.
            key(command) {
                val hold = remember { HoldState() }
                Column(Modifier.padding(vertical = 7.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Wrapped, never cut short: a hold may run it, so all of it shows.
                        Text(
                            command,
                            style = mono(10.5f, 500, if (hold.ran) Wrt.AccentInk else Wrt.TextSecondary),
                            modifier = Modifier
                                .weight(1f)
                                .insertOrRun(hold, { onInsert(command) }, { onRun(command) })
                                .padding(vertical = 4.dp),
                        )
                        Box(
                            Modifier
                                .border(1.dp, Wrt.BorderInput, RoundedCornerShape(8.dp))
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSave(command) }
                                .padding(horizontal = 9.dp, vertical = 3.dp)
                        ) {
                            Text(stringResource(R.string.common_save), style = sans(10.5f, 600, Wrt.TextSecondary))
                        }
                    }
                    if (hold.refused) RefusedNote()
                }
            }
        }
    }
}

/**
 * The question a hold asks before it runs a command that may change the router: the router
 * it runs on, the exact command, what it costs where that's known, then Run or Cancel.
 * Commands that only read (SnippetSafety) never get here. If the shell has left its prompt
 * by the time Run is pressed, nothing goes and the question says so.
 */
@Composable
private fun RunConfirmDialog(
    command: String,
    routerName: String,
    onDismiss: () -> Unit,
    onRun: () -> Boolean,
) {
    var refused by remember(command) { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Dialog(onDismissRequest = onDismiss) {
        // Scrolls, so a long command on a short screen can't push Run and Cancel out of reach.
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp)
        ) {
            Text(
                stringResource(R.string.snippets_run_title, routerName),
                style = sans(15f, 650),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                command,
                style = mono(11f, 500, Wrt.TextPrimary),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(9.dp))
                    .background(Wrt.BgCode, RoundedCornerShape(9.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
            Text(
                stringResource(SnippetSafety.cost(command) ?: R.string.snippets_cost_unknown),
                style = sans(11f, 400, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 10.dp),
            )
            if (refused) RefusedNote()
            Spacer(Modifier.height(16.dp))
            PrimaryButton(stringResource(R.string.common_run)) {
                if (onRun()) {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    onDismiss()
                } else {
                    refused = true
                    haptics.performHapticFeedback(HapticFeedbackType.Reject)
                }
            }
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.common_cancel), onClick = onDismiss)
        }
    }
}

/**
 * New snippet, design 15 screen 2 — and Edit, the same dialog filled in. Title and command,
 * prefilled when it comes from Save on a recent command, and "Only for" the router in hand.
 * The command is held to one line as it is typed or pasted: a line break would be an Enter.
 */
@Composable
private fun SnippetDialog(
    draft: SnippetDraft,
    routerName: String,
    scope: String?,
    onDismiss: () -> Unit,
    /** True once the snippet is stored. The dialog closes then, and otherwise stays open. */
    onSave: suspend (SnippetDraft) -> Boolean,
) {
    var title by remember { mutableStateOf(draft.title) }
    var command by remember { mutableStateOf(SnippetText.oneLine(draft.command)) }
    var onlyHere by remember { mutableStateOf(draft.routerIdentity != null) }
    /** A save is on its way to the database; Save waits for it rather than send a second. */
    var saving by remember { mutableStateOf(false) }
    /** The last save didn't go through, so the snippet is still only in this dialog. */
    var failed by remember { mutableStateOf(false) }
    val saves = rememberCoroutineScope()
    val problem = SnippetText.problem(title, command)
    val tooLong = SnippetText.tooLong(command)
    val titleFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) { titleFocus.requestFocus() }
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text(stringResource(if (draft.id == 0L) R.string.snippets_new else R.string.snippets_edit), style = sans(15f, 650))
            Spacer(Modifier.height(14.dp))
            SectionLabel(stringResource(R.string.snippets_label_title))
            SnippetField(
                value = title,
                onValue = { title = SnippetText.oneLine(it) },
                singleLine = true,
                keyboard = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.focusRequester(titleFocus),
            )
            Spacer(Modifier.height(12.dp))
            SectionLabel(stringResource(R.string.snippets_label_command))
            SnippetField(
                value = command,
                onValue = { command = SnippetText.oneLine(it) },
                singleLine = false,
                keyboard = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
            )
            Text(
                when {
                    tooLong -> problem?.resolve().orEmpty()
                    failed -> stringResource(R.string.snippets_save_failed)
                    else -> stringResource(R.string.snippets_kept_here)
                },
                style = sans(10.5f, 400, if (tooLong || failed) Wrt.Red else Wrt.TextDim),
                modifier = Modifier.padding(top = 6.dp),
            )
            if (scope != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.snippets_only_for, routerName),
                            style = sans(13f, 600),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (onlyHere) stringResource(R.string.snippets_only_on, routerName) else stringResource(R.string.snippets_only_off),
                            style = sans(10.5f, 400, Wrt.TextDim),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    WToggle(onlyHere) { onlyHere = !onlyHere }
                }
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(stringResource(R.string.common_save), enabled = problem == null && !saving) {
                val edited = draft.copy(
                    title = title,
                    command = command,
                    routerIdentity = if (onlyHere) scope else null,
                )
                saving = true
                failed = false
                saves.launch {
                    val saved = onSave(edited)
                    saving = false
                    if (saved) onDismiss() else failed = true
                }
            }
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.common_cancel), onClick = onDismiss)
        }
    }
}

/**
 * The question before a swipe's Delete takes a snippet: which one, and that there is no undo.
 * Forgetting a router asks the same way.
 */
@Composable
private fun DeleteSnippetDialog(snippet: SnippetEntity, onDismiss: () -> Unit, onDelete: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp)
        ) {
            Text(stringResource(R.string.snippets_delete_title), style = sans(15f, 650))
            Text(
                snippet.title,
                style = sans(12.5f, 600, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                snippet.command,
                style = mono(10.5f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 3.dp),
            )
            Text(
                stringResource(R.string.snippets_delete_body),
                style = sans(10.5f, 500, Wrt.AmberText),
                modifier = Modifier.padding(top = 10.dp),
            )
            Spacer(Modifier.height(16.dp))
            PrimaryButton(stringResource(R.string.common_action_delete), color = Wrt.RedFill, textColor = Wrt.OnRed, onClick = onDelete)
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.common_cancel), border = Wrt.TextTertiary, onClick = onDismiss)
        }
    }
}

/** A dialog field that lights up while it has focus, as in the design. */
@Composable
private fun SnippetField(
    value: String,
    onValue: (String) -> Unit,
    singleLine: Boolean,
    keyboard: KeyboardOptions,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    BasicTextField(
        value = value,
        onValueChange = onValue,
        textStyle = mono(13f, 500),
        singleLine = singleLine,
        maxLines = if (singleLine) 1 else 4,
        cursorBrush = SolidColor(Wrt.AccentInk),
        keyboardOptions = keyboard,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .onFocusChanged { focused = it.isFocused },
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .border(
                        1.dp,
                        if (focused) Wrt.AccentInk.copy(alpha = 0.6f) else Wrt.BorderInput,
                        RoundedCornerShape(10.dp),
                    )
                    .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                contentAlignment = Alignment.CenterStart,
            ) { inner() }
        },
    )
}

/** [row] in two halves with a space between. The middle key of an odd row is in both, for either thumb. */
internal fun splitRow(row: String): String {
    val half = (row.length + 1) / 2
    return row.take(half) + " " + row.takeLast(half)
}

@Composable
private fun ExtraKeysRow(
    metrics: TermMetrics,
    /** The part of the width left empty in the middle, 0 when the keys are not split. */
    gap: Float,
    ctrl: Boolean,
    alt: Boolean,
    onCtrl: () -> Unit,
    onAlt: () -> Unit,
    onKey: (String) -> Unit,
) {
    Column(Modifier.background(Wrt.TermRowBg)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.TermRowBorder))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = metrics.extraPad),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            val h = metrics.extraKey
            ExtraKey("Esc", 1.3f, h) { onKey(ESC) } // i18n-keep: key cap, as on a keyboard
            ExtraKey("Tab", 1.3f, h) { onKey("\t") } // i18n-keep: key cap, as on a keyboard
            ExtraKey("Ctrl", 1.4f, h, active = ctrl, onTap = onCtrl) // i18n-keep: key cap, as on a keyboard
            ExtraKey("Alt", 1.2f, h, active = alt, onTap = onAlt) // i18n-keep: key cap, as on a keyboard
            ExtraKey("|", 1f, h) { onKey("|") }
            if (gap > 0f) Spacer(Modifier.fillMaxWidth(gap))
            ExtraKey("/", 1f, h) { onKey("/") }
            ExtraKey("-", 1f, h) { onKey("-") }
            ExtraKey("↑", 1f, h, repeat = true) { onKey(ESC + "[A") } // i18n-keep: arrow key escape sequence
            ExtraKey("↓", 1f, h, repeat = true) { onKey(ESC + "[B") } // i18n-keep: arrow key escape sequence
            ExtraKey("←", 1f, h, repeat = true) { onKey(ESC + "[D") } // i18n-keep: arrow key escape sequence
            ExtraKey("→", 1f, h, repeat = true) { onKey(ESC + "[C") } // i18n-keep: arrow key escape sequence
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.TermRowBorder))
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.ExtraKey(
    label: String,
    weight: Float,
    height: Dp,
    active: Boolean = false,
    repeat: Boolean = false,
    onTap: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val glow = strikeGlow(pressed)
    val rest = if (active) Term.Accent.copy(alpha = 0.1f) else Wrt.TermExtraKeyBg
    val restBorder = if (active) Term.Accent.copy(alpha = 0.5f) else Wrt.TermExtraKeyBorder
    val restText = if (active) Term.Accent else Wrt.TermExtraKeyText
    Box(
        Modifier
            .weight(weight)
            .height(height)
            .border(1.dp, lerp(restBorder, Term.Accent, glow), RoundedCornerShape(6.dp))
            .background(lerp(rest, Term.Accent, glow), RoundedCornerShape(6.dp))
            .keyPress(repeat = repeat, onPressedChange = { pressed = it }, onTap = onTap),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = mono(10.5f, 400, lerp(restText, Term.OnAccent, glow)))
    }
}

@Composable
private fun TerminalKeyboard(
    metrics: TermMetrics,
    gap: Float,
    shift: Boolean,
    symbols: Boolean,
    onShift: () -> Unit,
    onSymbols: () -> Unit,
    onKey: (String) -> Unit,
    onBackspace: () -> Unit,
    onEnter: () -> Unit,
    /** True when a finger lands on the space bar; false when it lifts having typed a space. */
    onSpaceHeld: (bar: Int, held: Boolean) -> Unit,
    /** The touch on the space bar became a drag, or was taken away: no space is owed for it. */
    onSpaceDropped: (bar: Int) -> Unit,
    /** One arrow key from a drag along the space bar: -1 for left, 1 for right. */
    onArrow: (Int) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Wrt.TermBarBg)
            .padding(start = 6.dp, end = 6.dp, top = metrics.kbTop, bottom = metrics.kbBottom),
        verticalArrangement = Arrangement.spacedBy(metrics.keyGap),
    ) {
        val h = metrics.key
        // In the symbol layer ⇧ turns a second page, the way phone keyboards do: the shell
        // characters the first page has no room for — backslash, brackets, underscore, comma,
        // backtick, caret, percent — live on its top row.
        val row1 = when {
            symbols && shift -> "[]{}%^`_,\\"
            symbols -> "1234567890"
            else -> "qwertyuiop" // i18n-keep: keyboard layout
        }
        val row2 = if (symbols) "-/:;()$&@\"" else "asdfghjkl" // i18n-keep-all: keyboard layout
        val row3 = if (symbols) "#+='*<>!?~" else "zxcvbnm" // i18n-keep: keyboard layout
        val split = gap > 0f
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { TermKeys(row1, gap, shift, h, onKey) }
        Row(Modifier.padding(horizontal = if (symbols || split) 0.dp else 18.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TermKeys(row2, gap, shift, h, onKey)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TermKey(if (symbols) "=\\<" else "⇧", if (split) 1f else 1.4f, h, alt = true, small = symbols, activeAlt = shift, onTap = onShift)
            TermKeys(row3, gap, shift, h, onKey)
            TermKey("⌫", if (split) 1f else 1.4f, h, alt = true, repeat = true, onTap = onBackspace)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TermKey(if (symbols) "abc" else "?123", 1.6f, h, alt = true, small = true, onTap = onSymbols) // i18n-keep: keyboard layout
            TermSpaceKey(if (split) 3.45f else 5.5f, h, { onSpaceHeld(0, it) }, { onSpaceDropped(0) }, onArrow)
            if (split) {
                Spacer(Modifier.fillMaxWidth(gap))
                TermSpaceKey(2.35f, h, { onSpaceHeld(1, it) }, { onSpaceDropped(1) }, onArrow)
            }
            TermKey(".", 1f, h) { onKey(".") }
            TermKeyEnter(1.6f, h, onEnter)
        }
    }
}

/** A row's keys, in two halves when there is a [gap]. */
@Composable
private fun RowScope.TermKeys(row: String, gap: Float, shift: Boolean, height: Dp, onKey: (String) -> Unit) {
    (if (gap > 0f) splitRow(row) else row).forEach { c ->
        if (c == ' ') Spacer(Modifier.fillMaxWidth(gap)) else TermKey(shown(c, shift), 1f, height) { onKey(c.toString()) }
    }
}

private fun shown(c: Char, shift: Boolean) = if (shift && c in 'a'..'z') c.uppercaseChar().toString() else c.toString()

@Composable
private fun androidx.compose.foundation.layout.RowScope.TermKey(
    label: String,
    weight: Float,
    height: Dp,
    alt: Boolean = false,
    small: Boolean = false,
    activeAlt: Boolean = false,
    repeat: Boolean = false,
    onTap: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val glow = strikeGlow(pressed)
    val rest = when {
        activeAlt -> Term.Accent.copy(alpha = 0.25f)
        alt -> Wrt.TermKeyAltBg
        else -> Wrt.TermKeyBg
    }
    val restText = if (activeAlt) Term.Accent else Wrt.TermKeyText
    Box(
        Modifier
            .weight(weight)
            .height(height)
            .background(lerp(rest, Term.Accent, glow), RoundedCornerShape(5.dp))
            .keyPress(repeat = repeat, onPressedChange = { pressed = it }, onTap = onTap),
        contentAlignment = Alignment.Center,
    ) {
        if (label.isNotEmpty()) {
            Text(
                label,
                style = mono(if (small) 10f else 11.5f, 400, lerp(restText, Term.OnAccent, glow)),
            )
        }
    }
}

/** Travel before a touch on the space bar counts as a drag, and per arrow key after that. */
private val SWIPE_ENTER = 14.dp
private val SWIPE_STEP = 10.dp

/**
 * The space bar, which is also how the cursor is moved when the extra-keys row has no room
 * (#91): a drag along it sends an arrow key for every [SWIPE_STEP] travelled. A plain tap
 * types a space, on release rather than on touch, since only then is it known not to be a
 * drag; [onHeld] brackets that wait, so whoever sends the keys can let the space out early
 * when another key is struck first.
 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.TermSpaceKey(
    weight: Float,
    height: Dp,
    /** True on touch; false on a release that types the space. */
    onHeld: (Boolean) -> Unit,
    /** The touch became a drag or was cancelled: it types no space. */
    onDropped: () -> Unit,
    /** One arrow key: -1 for left, 1 for right. */
    onArrow: (Int) -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val glow = strikeGlow(pressed)
    val view = LocalView.current
    val held by rememberUpdatedState(onHeld)
    val dropped by rememberUpdatedState(onDropped)
    val arrow by rememberUpdatedState(onArrow)
    // The chevrons are the only sign that the bar drags, so they get the full key-text colour.
    val hint = mono(11.5f, 400, lerp(Wrt.TermKeyText, Term.OnAccent, glow))
    Row(
        Modifier
            .weight(weight)
            .height(height)
            .background(lerp(Wrt.TermKeyBg, Term.Accent, glow), RoundedCornerShape(5.dp))
            .pointerInput(Unit) {
                val enter = SWIPE_ENTER.toPx()
                val step = SWIPE_STEP.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    pressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    held(true)
                    var drag = SpaceDrag(down.position.x)
                    var lifted = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                lifted = true
                                break
                            }
                            // The key owns its finger: nothing behind it gets to scroll or page.
                            change.consume()
                            val (next, keys) = drag.movedTo(change.position.x, enter, step)
                            if (next.dragging && !drag.dragging) dropped()
                            drag = next
                            repeat(abs(keys)) {
                                arrow(if (keys < 0) -1 else 1)
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        }
                    } finally {
                        pressed = false
                        // A release that was never a drag types the space; anything else owes none.
                        if (lifted && !drag.dragging) held(false) else dropped()
                    }
                }
            }
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Chevrons at the ends, the only sign that the bar can be dragged.
        Text("‹", style = hint) // i18n-keep: a glyph, not a word
        Text("›", style = hint) // i18n-keep: a glyph, not a word
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.TermKeyEnter(
    weight: Float,
    height: Dp,
    onTap: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val glow = strikeGlow(pressed)
    Box(
        Modifier
            .weight(weight)
            .height(height)
            .border(1.dp, lerp(Term.Accent.copy(alpha = 0.4f), Term.Accent, glow), RoundedCornerShape(5.dp))
            .background(
                lerp(Term.Accent.copy(alpha = 0.15f), Term.Accent, glow),
                RoundedCornerShape(5.dp),
            )
            // Enter commits a command — a firmer tick than a plain keypress.
            .keyPress(
                haptic = HapticFeedbackConstants.VIRTUAL_KEY,
                onPressedChange = { pressed = it },
                onTap = onTap,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text("⏎", style = mono(11f, 400, lerp(Term.Accent, Term.OnAccent, glow)))
    }
}
