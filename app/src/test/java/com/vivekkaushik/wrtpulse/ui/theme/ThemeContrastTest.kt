package com.vivekkaushik.wrtpulse.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * WCAG 2.x AA over both palettes: every text colour on every ground it is drawn on, the
 * status colours as text on a card, and the dark text on every fill. Body text needs 4.5:1,
 * large text and UI parts 3:1.
 *
 * Pairs that fall short on purpose are listed in [allowed] with the reason and the floor they
 * still have to clear; an entry that stops failing is reported as stale, so the list only
 * ever holds pairs that really are under AA.
 */
class ThemeContrastTest {

    private enum class Theme(val palette: WrtPalette) { Dark(WrtPalette.Dark), Light(WrtPalette.Light) }

    /** A ground: a token, or a tint over one. */
    private class Ground(val name: String, val of: (WrtPalette) -> Color)

    private class Pair(val text: String, val color: (WrtPalette) -> Color, val ground: Ground, val min: Double)

    private class Allowance(
        val theme: Theme,
        val text: String,
        /** Null: on every ground it is checked on. */
        val grounds: Set<String>?,
        val floor: Double,
        val reason: String,
    ) {
        fun covers(theme: Theme, pair: Pair) =
            theme == this.theme && pair.text == text && (grounds == null || pair.ground.name in grounds)
    }

    // ---------- WCAG 2.x relative luminance ----------

    private fun channel(c: Float): Double {
        val v = c.toDouble()
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(c: Color): Double =
        0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    // ---------- what is drawn on what ----------

    private fun g(name: String, of: (WrtPalette) -> Color) = Ground(name, of)

    private val screen = g("BgScreen") { it.BgScreen }
    private val bar = g("BgBar") { it.BgBar }
    private val card = g("BgCard") { it.BgCard }
    private val cardDim = g("BgCardDim") { it.BgCardDim }
    private val sheet = g("BgSheet") { it.BgSheet }
    private val deep = g("BgDeep") { it.BgDeep }
    private val code = g("BgCode") { it.BgCode }
    private val pending = g("BgPendingBar") { it.BgPendingBar }
    private val segmentOn = g("BgSegmentOn") { it.BgSegmentOn }

    /** Cards, bars, sheets and dialogs: where most of the app's text is. */
    private val surfaces = listOf(screen, bar, card, cardDim, sheet)

    /** The deeper grounds: inputs, the log stream, command blocks. */
    private val wells = listOf(deep, code)

    private fun tint(name: String, over: Ground, alpha: Float, color: (WrtPalette) -> Color) =
        g("$name@$alpha/${over.name}") { p -> color(p).copy(alpha = alpha).compositeOver(over.of(p)) }

    private val body = 4.5
    private val ui = 3.0

    private val pairs: List<Pair> = buildList {
        fun on(text: String, grounds: List<Ground>, min: Double = body, color: (WrtPalette) -> Color) =
            grounds.forEach { add(Pair(text, color, it, min)) }

        // The neutral text ramp, everywhere text goes.
        on("TextPrimary", surfaces + wells + pending + segmentOn) { it.TextPrimary }
        on("TextSecondary", surfaces + wells + pending) { it.TextSecondary }
        on("TextTertiary", surfaces + wells) { it.TextTertiary }
        on("TextDim", surfaces + wells) { it.TextDim }
        on("TextFaint", surfaces + wells) { it.TextFaint }

        // Accent ink and the status colours as text (the brief's "on BgCard" is in surfaces).
        on("AccentInk", surfaces + wells + pending) { it.AccentInk }
        on("Green", surfaces + wells) { it.Green }
        on("Amber", surfaces + wells) { it.Amber }
        on("Red", surfaces + wells) { it.Red }
        on("Blue", surfaces + wells) { it.Blue }
        on("TextLogToken", listOf(deep)) { it.TextLogToken }

        // Notes: amber and accent lines on their own tinted cards.
        on("AmberText", listOf(card, screen, tint("Amber", card, 0.06f) { it.Amber }, tint("Amber", screen, 0.08f) { it.Amber })) { it.AmberText }
        on("AccentBody", listOf(card, tint("Accent", card, 0.05f) { it.Accent }, tint("Accent", screen, 0.05f) { it.Accent })) { it.AccentBody }

        // The red zones: host-key, firmware flash, factory reset, and the danger cards.
        val dangerBg = g("DangerBg") { it.DangerBg }
        val dangerCode = g("DangerCode") { it.DangerCode }
        val dangerCodeBg = g("DangerCodeBg") { it.DangerCodeBg }
        on("DangerText", listOf(dangerBg, dangerCode)) { it.DangerText }
        on("DangerBody", listOf(dangerBg, dangerCode)) { it.DangerBody }
        on("DangerDim", listOf(dangerBg, dangerCode, dangerCodeBg)) { it.DangerDim }
        on("DangerMono", listOf(dangerCode, dangerCodeBg)) { it.DangerMono }
        on("DangerLoss", listOf(dangerCode, dangerCodeBg)) { it.DangerLoss }
        on("DangerSub", listOf(dangerBg, dangerCodeBg, tint("Red", screen, 0.04f) { it.Red }, tint("Red", card, 0.04f) { it.Red })) { it.DangerSub }
        on("DangerOutlineText", listOf(dangerBg, card, bar)) { it.DangerOutlineText }
        on("AccentBody", listOf(tint("Accent", dangerBg, 0.04f) { it.Accent })) { it.AccentBody }

        // Dark text on every fill it sits on.
        on("OnAccent", listOf(g("Accent") { it.Accent }, g("GreenFill") { it.GreenFill }, g("AmberFill") { it.AmberFill })) { it.OnAccent }
        on("OnRed", listOf(g("RedFill") { it.RedFill }, g("AmberFill") { it.AmberFill })) { it.OnRed }

        // Accent ink and status colours as icons, dots and lines: UI parts, 3:1.
        listOf(screen, bar, card).forEach { ground ->
            add(Pair("AccentInk (UI)", { it.AccentInk }, ground, ui))
            add(Pair("Green (UI)", { it.Green }, ground, ui))
            add(Pair("Amber (UI)", { it.Amber }, ground, ui))
            add(Pair("Red (UI)", { it.Red }, ground, ui))
            add(Pair("Blue (UI)", { it.Blue }, ground, ui))
        }
    }

    // ---------- the pairs that are under AA on purpose ----------

    private val allowed = listOf(
        Allowance(
            Theme.Dark, "TextFaint", null, 2.0,
            "The faintest tone (timestamps, hold captions, hints), below AA by design: 2.1-2.5:1 as the dark palette always was.",
        ),
        Allowance(
            Theme.Light, "TextFaint", null, 2.0,
            "The issue's #8A9B93, the same faint role as in dark: 2.4-2.9:1.",
        ),
        Allowance(
            Theme.Dark, "TextDim", null, ui,
            "The dark palette's dim text as it always was, 3.4-3.8:1: AA for large text and UI, not body.",
        ),
        Allowance(
            Theme.Light, "TextDim", setOf("BgScreen", "BgDeep", "BgCode"), ui,
            "The issue's #63776E: 4.8:1 on a white card, 4.0-4.4:1 on the tinted grounds.",
        ),
        Allowance(
            Theme.Light, "AccentInk", setOf("BgScreen", "BgDeep", "BgCode", "BgPendingBar"), ui,
            "The issue's #0A7F6E: 4.9:1 on a white card, 4.1-4.5:1 on the tinted grounds.",
        ),
        Allowance(
            Theme.Light, "Green", null, ui,
            "The issue's #1A8F4C is 4.1:1 on white, not the 4.5:1 the issue meant it to be; 3.5-4.0:1 elsewhere. Kept to the table; flagged.",
        ),
        Allowance(
            Theme.Light, "Amber", setOf("BgDeep", "BgCode"), ui,
            "The issue's #9A6400: 5.0:1 on white, 4.2-4.3:1 on the input and code grounds.",
        ),
        Allowance(
            Theme.Light, "Red", setOf("BgDeep", "BgCode"), ui,
            "The issue's #C63D2D: 5.1:1 on white, 4.3-4.4:1 on the input and code grounds.",
        ),
        Allowance(
            Theme.Light, "Blue", setOf("BgDeep", "BgCode"), ui,
            "The issue's #1F6FC2: 5.1:1 on white, 4.3-4.4:1 on the input and code grounds (the log stream).",
        ),
        Allowance(
            Theme.Dark, "DangerDim", null, ui,
            "The dark red zone's dim text as it always was, 4.2-4.5:1.",
        ),
        Allowance(
            Theme.Dark, "DangerSub", setOf("Red@0.04/BgCard"), ui,
            "The dark palette's DangerSub on a red-tinted card as it always was, 4.3:1.",
        ),
    )

    @Test
    fun `every pair meets AA or is allowed with a reason`() {
        val failures = mutableListOf<String>()
        val used = mutableSetOf<Allowance>()
        for (theme in Theme.entries) {
            val p = theme.palette
            for (pair in pairs) {
                val ratio = contrast(pair.color(p), pair.ground.of(p))
                val label = "$theme ${pair.text} on ${pair.ground.name}: ${"%.2f".format(ratio)}:1"
                val allowance = allowed.firstOrNull { it.covers(theme, pair) }
                when {
                    allowance == null && ratio < pair.min -> failures += "$label, needs ${pair.min}"
                    allowance != null && ratio < allowance.floor -> failures += "$label, under its allowed floor ${allowance.floor}"
                    allowance != null && ratio < pair.min -> used += allowance
                }
            }
        }
        allowed.filterNot { it in used }.forEach {
            failures += "stale allowance: ${it.theme} ${it.text} ${it.grounds ?: "everywhere"} now meets AA"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `status colours read as text on a card in both themes`() {
        // The issue's ask, spelled out: green, amber, red and blue as text on BgCard. Green in
        // the light palette is the one allowed short of 4.5 (see allowed); it still clears 4.
        for (theme in Theme.entries) {
            val p = theme.palette
            listOf("Amber" to p.Amber, "Red" to p.Red, "Blue" to p.Blue).forEach { (name, c) ->
                val ratio = contrast(c, p.BgCard)
                assertTrue("$theme $name on BgCard is ${"%.2f".format(ratio)}:1", ratio >= body)
            }
            assertTrue("$theme Green on BgCard", contrast(p.Green, p.BgCard) >= 4.0)
        }
    }

    @Test
    fun `dark text on the accent fill in both themes`() {
        for (theme in Theme.entries) {
            val p = theme.palette
            assertTrue(contrast(p.OnAccent, p.Accent) >= body)
        }
    }
}
