package com.vivekkaushik.wrtpulse.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density

// WrtPulse paints in two palettes, dark and light (Color.kt), chosen by System › Theme and
// following the phone by default. The terminal stays dark in both.
//
// Material only draws a few things itself here: the dropdown menus, the pull-to-refresh puck
// and the text-selection handles, which take `primary` — the accent's ink, so a handle on a
// white card can be seen. The dark scheme is the one the app always had.
private fun colorSchemeOf(p: WrtPalette, dark: Boolean): ColorScheme = if (dark) {
    darkColorScheme(
        primary = p.AccentInk,
        onPrimary = p.OnAccent,
        secondary = p.TextTertiary,
        background = p.BgScreen,
        onBackground = p.TextPrimary,
        surface = p.BgCard,
        onSurface = p.TextPrimary,
        surfaceVariant = p.BgDeep,
        onSurfaceVariant = p.TextSecondary,
        outline = p.BorderCard,
        error = p.Red,
    )
} else {
    lightColorScheme(
        primary = p.AccentInk,
        onPrimary = p.BgCard,
        secondary = p.TextTertiary,
        background = p.BgScreen,
        onBackground = p.TextPrimary,
        surface = p.BgCard,
        onSurface = p.TextPrimary,
        surfaceVariant = p.BgDeep,
        onSurfaceVariant = p.TextSecondary,
        outline = p.BorderCard,
        error = p.Red,
        // Menus sit on the dialogs' own surface instead of Material's lavender default.
        surfaceContainer = p.BgBar,
    )
}

/**
 * The dp width the screens were drawn against — the Android baseline, and the width of the
 * phone the design was tuned on.
 *
 * Every size in the UI is a literal dp from that drawing, so the layout is only in proportion
 * on a window this many dp across, and phones disagree by more than their glass suggests: a
 * OnePlus 7 Pro at 480 dpi is 360 dp wide, a Galaxy S23 Ultra at 420 dpi is 411 dp wide, and
 * both are 1080 px. The same card therefore covers 14% less of the Samsung, which is what
 * makes the app read small there.
 */
private const val DesignWidthDp = 360f

/**
 * Bend the whole UI beyond the design. Left at 1.0 the app matches the drawing; raise it to
 * make every screen larger on every device.
 */
private const val ExtraUiScale = 1f

/**
 * How far the density may be bent to reach [DesignWidthDp]. A window outside this keeps its
 * own scale and lets the `fillMaxWidth` layouts take up the slack, which is safer than
 * blowing the text up on a foldable or shrinking it below legibility.
 */
private const val MinWidthScale = 0.85f
private const val MaxWidthScale = 1.35f

/**
 * The shorter side a window has to have before it counts as a tablet or an open foldable. A
 * phone turned sideways is wide but not tall; scaling it to its new width blew the whole UI up
 * by a third for a screen that had just lost half its height.
 */
private const val TabletShortSideDp = 600f

/** The width from which a tablet splits a screen into two panes. */
private const val TwoPanesWidthDp = 800f

/**
 * How the screens lay out in this window. [tablet] puts the tabs on a rail and uses the width;
 * [twoPanes] is a tablet wide enough to split a screen in two.
 */
data class WindowLayout(val scale: Float, val tablet: Boolean, val twoPanes: Boolean)

val LocalWindowLayout = staticCompositionLocalOf { WindowLayout(scale = 1f, tablet = false, twoPanes = false) }

/**
 * A tablet keeps its own scale. It gets the wide layouts while the user's text size leaves them
 * the room they were drawn for; past that it lays out as a phone does.
 */
internal fun windowLayout(widthDp: Float, heightDp: Float, fontScale: Float): WindowLayout {
    // The SHORTER side, so turning the phone does not change the scale. The design was drawn
    // for a phone's width; sideways, that width is now the height, and it is still the
    // dimension the layout has to fit — a row of tab labels has more room, not less.
    val shortDp = minOf(widthDp, heightDp)
    val tablet = shortDp / fontScale >= TabletShortSideDp
    return WindowLayout(
        // Before the window is measured there is nothing to scale against; 1f keeps that first
        // frame at the platform density rather than collapsing it to zero.
        scale = if (shortDp <= 0f || shortDp >= TabletShortSideDp) 1f
        else (shortDp / DesignWidthDp).coerceIn(MinWidthScale, MaxWidthScale),
        tablet = tablet,
        twoPanes = tablet && widthDp / fontScale >= TwoPanesWidthDp,
    )
}

@Composable
fun WrtPulseTheme(content: @Composable () -> Unit) {
    val base = LocalDensity.current
    val size = LocalWindowInfo.current.containerSize

    // The design is drawn at a font scale of 1.0. A request to enlarge text is honoured; a
    // request to shrink it is not, because the dp chrome around the text does not shrink with
    // it — below 1.0 the labels just come loose from the boxes they sit in. Above it the font
    // scale is spent on the density too, so text and chrome grow together and nothing outgrows
    // its row ("866.7 Mb…" on Clients at 130% before this).
    val fontScale = base.fontScale.coerceAtLeast(1f)
    val layout = windowLayout(size.width / base.density, size.height / base.density, fontScale)

    val scaled = Density(
        density = base.density * layout.scale * fontScale * ExtraUiScale,
        fontScale = 1f,
    )

    // A state read: switching the theme recomposes from here down.
    val dark = WrtTheme.isDark
    val palette = WrtTheme.palette
    val colorScheme = remember(palette, dark) { colorSchemeOf(palette, dark) }

    CompositionLocalProvider(LocalDensity provides scaled, LocalWindowLayout provides layout) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
        ) {
            // Painted in the screens' own background, never the window's bare one.
            Box(Modifier.fillMaxSize().background(Wrt.BgScreen)) { content() }
        }
    }
}
