package com.vivekkaushik.wrtpulse.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * One theme's colours, from the "WrtPulse Screens" design (accent #2EE5C8). [Wrt] hands out
 * whichever palette [WrtTheme] says is painting, so a call site names a role and never a
 * theme. The terminal is not in here: it is dark in both themes (see [Wrt.TermBg]).
 *
 * The accent has two roles. [Accent] is a FILL, always the same bright teal with [OnAccent]
 * text on it: primary buttons, selected chips. [AccentInk] is accent-coloured text, icons,
 * borders and lines, which on a white card need a darker teal to be read. In the dark
 * palette the two are the same colour. The status colours split the same way: [Green],
 * [Amber] and [Red] are ink, and [GreenFill], [AmberFill] and [RedFill] are the bright fills
 * that dark text sits on, the same in both themes.
 */
@Immutable
class WrtPalette(
    val BgScreen: Color,
    val BgBar: Color,
    val BgDeep: Color,
    val BgCard: Color,
    val BgCardDim: Color,
    val BgSheet: Color,
    val BgCode: Color,
    val BgPendingBar: Color,
    /** The raised half of a two-way segment (LAN's Active clients | Reservations). */
    val BgSegmentOn: Color,
    /** Behind a bottom sheet. */
    val Scrim: Color,

    val BorderHair: Color,
    val BorderCard: Color,
    val BorderInput: Color,
    val BorderIcon: Color,
    val BorderRow: Color,
    val BorderFaint: Color,

    val TextPrimary: Color,
    val TextSecondary: Color,
    val TextTertiary: Color,
    val TextDim: Color,
    val TextFaint: Color,
    val TextLogToken: Color,

    val Accent: Color,
    val AccentInk: Color,
    val OnAccent: Color,
    val Green: Color,
    val Amber: Color,
    val AmberText: Color,
    val Red: Color,
    val Blue: Color,
    val GreenFill: Color,
    val AmberFill: Color,
    val RedFill: Color,

    val KnobOff: Color,
    val TrackOff: Color,
    val TrackOffBorder: Color,
    val DotOff: Color,
    val ProgressTrack: Color,
    val SparkDim: Color,
    /** The WAN chart's three hairlines. */
    val ChartGrid: Color,

    // Host-key interstitial and the other red zones (danger theme)
    val DangerBg: Color,
    val DangerCode: Color,
    /** The code box inside the red zone (design screen 41), set off from the panel it sits on. */
    val DangerCodeBg: Color,
    val DangerCodeBorder: Color,
    val DangerText: Color,
    val DangerBody: Color,
    val DangerDim: Color,
    val DangerMono: Color,
    val DangerSub: Color,
    val DangerOutlineText: Color,

    /** The "what you lose" rows (design screen 43) and the reassurance line beside them. */
    val DangerLoss: Color,
    val AccentBody: Color,
    val OnRed: Color,
) {
    companion object {
        /** The palette the app was drawn in, and the only one it had before the light one. */
        val Dark = WrtPalette(
            BgScreen = Color(0xFF0E1413),
            BgBar = Color(0xFF0C1110),
            BgDeep = Color(0xFF0B100F),
            BgCard = Color(0xFF131B19),
            BgCardDim = Color(0xFF101614),
            BgSheet = Color(0xFF111917),
            BgCode = Color(0xFF070B0A),
            BgPendingBar = Color(0xFF10201B),
            BgSegmentOn = Color(0xFF141D1A),
            Scrim = Color(0xB8040706),

            BorderHair = Color(0xFF1B2622),
            BorderCard = Color(0xFF20302B),
            BorderInput = Color(0xFF2A3B35),
            BorderIcon = Color(0xFF223029),
            BorderRow = Color(0xFF16201C),
            BorderFaint = Color(0xFF24302B),

            TextPrimary = Color(0xFFE8F4EF),
            TextSecondary = Color(0xFF93A8A0),
            TextTertiary = Color(0xFF8FA69E),
            TextDim = Color(0xFF5C7169),
            TextFaint = Color(0xFF44554E),
            TextLogToken = Color(0xFFDCEFE8),

            Accent = Color(0xFF2EE5C8),
            AccentInk = Color(0xFF2EE5C8),
            OnAccent = Color(0xFF06231D),
            Green = Color(0xFF46D97E),
            Amber = Color(0xFFF2B24C),
            AmberText = Color(0xFFE8D9BD),
            Red = Color(0xFFF26D5E),
            Blue = Color(0xFF5CA9F2),
            GreenFill = Color(0xFF46D97E),
            AmberFill = Color(0xFFF2B24C),
            RedFill = Color(0xFFF26D5E),

            KnobOff = Color(0xFF5C7169),
            TrackOff = Color(0xFF17211E),
            TrackOffBorder = Color(0xFF26332E),
            DotOff = Color(0xFF3A4A44),
            ProgressTrack = Color(0xFF1B2622),
            SparkDim = Color(0xFF22302B),
            ChartGrid = Color(0xFF16211D),

            DangerBg = Color(0xFF150D0B),
            DangerCode = Color(0xFF100B0A),
            DangerCodeBg = Color(0xFF0A0706),
            DangerCodeBorder = Color(0xFF241512),
            DangerText = Color(0xFFF0E4E1),
            DangerBody = Color(0xFFC9ACA6),
            DangerDim = Color(0xFF8A716B),
            DangerMono = Color(0xFFB9A29C),
            DangerSub = Color(0xFF9B7A74),
            DangerOutlineText = Color(0xFFD9938A),

            DangerLoss = Color(0xFFD9B8B2),
            AccentBody = Color(0xFFB8D4CB),
            OnRed = Color(0xFF2A0C08),
        )

        /**
         * Issue #9's light table for the roles it names; the rest are drawn to sit beside
         * them (the toggle's off state, the chart grid and the danger tints from its mock-ups).
         */
        val Light = WrtPalette(
            BgScreen = Color(0xFFF2F5F3),
            BgBar = Color(0xFFFBFCFB),
            BgDeep = Color(0xFFE9EFEC),
            BgCard = Color(0xFFFFFFFF),
            BgCardDim = Color(0xFFF7F9F8),
            BgSheet = Color(0xFFFBFCFB),
            BgCode = Color(0xFFE6ECE9),
            BgPendingBar = Color(0xFFE0F4EF),
            BgSegmentOn = Color(0xFFFFFFFF),
            Scrim = Color(0x730F1B17),

            BorderHair = Color(0xFFE3EAE6),
            BorderCard = Color(0xFFD3DDD8),
            BorderInput = Color(0xFFBFCCC6),
            BorderIcon = Color(0xFFCCD8D2),
            BorderRow = Color(0xFFE8EEEB),
            BorderFaint = Color(0xFFD9E2DD),

            TextPrimary = Color(0xFF0F1B17),
            TextSecondary = Color(0xFF45584F),
            TextTertiary = Color(0xFF4F635A),
            TextDim = Color(0xFF63776E),
            TextFaint = Color(0xFF8A9B93),
            TextLogToken = Color(0xFF1E2E28),

            Accent = Color(0xFF2EE5C8),
            AccentInk = Color(0xFF0A7F6E),
            OnAccent = Color(0xFF06231D),
            Green = Color(0xFF1A8F4C),
            Amber = Color(0xFF9A6400),
            AmberText = Color(0xFF654500),
            Red = Color(0xFFC63D2D),
            Blue = Color(0xFF1F6FC2),
            GreenFill = Color(0xFF46D97E),
            AmberFill = Color(0xFFF2B24C),
            RedFill = Color(0xFFF26D5E),

            KnobOff = Color(0xFF8A9B93),
            TrackOff = Color(0xFFE3EAE6),
            TrackOffBorder = Color(0xFFC9D5CF),
            DotOff = Color(0xFFAEBCB5),
            ProgressTrack = Color(0xFFE3EAE6),
            SparkDim = Color(0xFFD3DDD8),
            ChartGrid = Color(0xFFE8EEEB),

            DangerBg = Color(0xFFFCF4F2),
            DangerCode = Color(0xFFF9EEEB),
            DangerCodeBg = Color(0xFFF6E9E6),
            DangerCodeBorder = Color(0xFFE6CBC5),
            DangerText = Color(0xFF2E1410),
            DangerBody = Color(0xFF5B3A33),
            DangerDim = Color(0xFF7A554D),
            DangerMono = Color(0xFF66443D),
            DangerSub = Color(0xFFA0564B),
            DangerOutlineText = Color(0xFFA33A2D),

            DangerLoss = Color(0xFF6A3F37),
            AccentBody = Color(0xFF235A4E),
            OnRed = Color(0xFF2A0C08),
        )
    }
}

/**
 * The app's colours by role. Each getter reads the palette [WrtTheme] holds, which is
 * snapshot state: whatever reads a colour while composing or drawing is redone when the
 * theme changes, in place, with nothing recreated. Read them where they are drawn — a
 * colour kept in a top-level val or a stored object stays in the theme it was read in.
 */
object Wrt {
    private val p: WrtPalette get() = WrtTheme.palette

    val BgScreen: Color get() = p.BgScreen
    val BgBar: Color get() = p.BgBar
    val BgDeep: Color get() = p.BgDeep
    val BgCard: Color get() = p.BgCard
    val BgCardDim: Color get() = p.BgCardDim
    val BgSheet: Color get() = p.BgSheet
    val BgCode: Color get() = p.BgCode
    val BgPendingBar: Color get() = p.BgPendingBar
    val BgSegmentOn: Color get() = p.BgSegmentOn
    val Scrim: Color get() = p.Scrim

    val BorderHair: Color get() = p.BorderHair
    val BorderCard: Color get() = p.BorderCard
    val BorderInput: Color get() = p.BorderInput
    val BorderIcon: Color get() = p.BorderIcon
    val BorderRow: Color get() = p.BorderRow
    val BorderFaint: Color get() = p.BorderFaint

    val TextPrimary: Color get() = p.TextPrimary
    val TextSecondary: Color get() = p.TextSecondary
    val TextTertiary: Color get() = p.TextTertiary
    val TextDim: Color get() = p.TextDim
    val TextFaint: Color get() = p.TextFaint
    val TextLogToken: Color get() = p.TextLogToken

    /** The fill behind [OnAccent]: primary buttons, selected chips. Never text. */
    val Accent: Color get() = p.Accent
    /** Accent-coloured text, icons, borders and lines. [Accent] itself in the dark theme. */
    val AccentInk: Color get() = p.AccentInk
    val OnAccent: Color get() = p.OnAccent
    val Green: Color get() = p.Green
    val Amber: Color get() = p.Amber
    val AmberText: Color get() = p.AmberText
    val Red: Color get() = p.Red
    val Blue: Color get() = p.Blue
    /** A status colour as a fill behind dark text ([OnAccent] / [OnRed]), like [Accent]. */
    val GreenFill: Color get() = p.GreenFill
    val AmberFill: Color get() = p.AmberFill
    val RedFill: Color get() = p.RedFill

    val KnobOff: Color get() = p.KnobOff
    val TrackOff: Color get() = p.TrackOff
    val TrackOffBorder: Color get() = p.TrackOffBorder
    val DotOff: Color get() = p.DotOff
    val ProgressTrack: Color get() = p.ProgressTrack
    val SparkDim: Color get() = p.SparkDim
    val ChartGrid: Color get() = p.ChartGrid

    // Terminal — the same in both themes: the terminal stays dark.
    val TermBg = Color(0xFF000000)
    val TermBarBg = Color(0xFF050505)
    val TermBorder = Color(0xFF161616)
    val TermText = Color(0xFFD7E4DE)
    val TermTabActive = Color(0xFF141D1A)
    val TermTabBorder = Color(0xFF1E1E1E)
    val TermKeyBg = Color(0xFF141414)
    val TermKeyAltBg = Color(0xFF1D1D1D)
    val TermExtraKeyBg = Color(0xFF151515)
    val TermExtraKeyBorder = Color(0xFF242424)
    val TermKeyText = Color(0xFF9DB0A8)
    val TermExtraKeyText = Color(0xFFC3D2CC)
    val TermRowBg = Color(0xFF0A0A0A)
    val TermRowBorder = Color(0xFF1C1C1C)

    // Host-key interstitial (danger theme)
    val DangerBg: Color get() = p.DangerBg
    val DangerCode: Color get() = p.DangerCode

    // The code box inside the red zone (design screen 41) — set off from the panel it sits on.
    val DangerCodeBg: Color get() = p.DangerCodeBg
    val DangerCodeBorder: Color get() = p.DangerCodeBorder
    val DangerText: Color get() = p.DangerText
    val DangerBody: Color get() = p.DangerBody
    val DangerDim: Color get() = p.DangerDim
    val DangerMono: Color get() = p.DangerMono
    val DangerSub: Color get() = p.DangerSub
    val DangerOutlineText: Color get() = p.DangerOutlineText

    // The "what you lose" rows (design screen 43) and the reassurance line beside them.
    val DangerLoss: Color get() = p.DangerLoss
    val AccentBody: Color get() = p.AccentBody
    val OnRed: Color get() = p.OnRed

    /**
     * The fill that goes with an ink colour, for a control that takes one tone for both its
     * outline and its filled state: [AccentInk] → [Accent], and each status colour → its
     * fill. Anything else is its own fill.
     */
    fun fillOf(ink: Color): Color = when (ink) {
        AccentInk -> Accent
        Green -> GreenFill
        Amber -> AmberFill
        Red -> RedFill
        else -> ink
    }
}
