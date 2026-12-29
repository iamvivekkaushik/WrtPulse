package com.vivekkaushik.wrtpulse.ui

import com.vivekkaushik.wrtpulse.ui.screens.SpaceDrag
import com.vivekkaushik.wrtpulse.ui.screens.keyPayload
import com.vivekkaushik.wrtpulse.ui.screens.movedTo
import com.vivekkaushik.wrtpulse.ui.screens.splitRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ESC = ""

class TerminalKeysTest {

    @Test
    fun `an unmodified key goes out as itself`() {
        assertEquals("c", keyPayload("c", ctrl = false, shift = false, alt = false))
        assertEquals("|", keyPayload("|", ctrl = false, shift = false, alt = false))
    }

    @Test
    fun `ctrl folds a letter to its control code`() {
        assertEquals("", keyPayload("c", ctrl = true, shift = false, alt = false))
        assertEquals("", keyPayload("a", ctrl = true, shift = false, alt = false))
        // Already upper-case, and reached with shift held: still ^C.
        assertEquals("", keyPayload("C", ctrl = true, shift = false, alt = false))
    }

    @Test
    fun `shift upper-cases a letter and leaves anything else alone`() {
        assertEquals("C", keyPayload("c", ctrl = false, shift = true, alt = false))
        assertEquals("|", keyPayload("|", ctrl = false, shift = true, alt = false))
    }

    /** Alt used to be a dead key — it drew a latch but put nothing on the wire. */
    @Test
    fun `alt sends the key with an ESC in front, the way meta has always been sent`() {
        assertEquals(ESC + "b", keyPayload("b", ctrl = false, shift = false, alt = true))
        assertEquals(ESC + ".", keyPayload(".", ctrl = false, shift = false, alt = true))
    }

    @Test
    fun `alt composes with the other modifiers rather than replacing them`() {
        assertEquals(ESC + "B", keyPayload("b", ctrl = false, shift = true, alt = true))
        assertEquals(ESC + "", keyPayload("b", ctrl = true, shift = false, alt = true))
    }

    /** The extra-keys row sends whole sequences; alt has to prefix those too. */
    @Test
    fun `alt prefixes a multi-character sequence without mangling it`() {
        assertEquals(ESC + "$ESC[D", keyPayload("$ESC[D", ctrl = false, shift = false, alt = true))
        assertEquals(ESC + "\t", keyPayload("\t", ctrl = false, shift = false, alt = true))
    }

    // The space bar's drag: 14 of travel to become one, 10 for each arrow key after that.
    private fun SpaceDrag.to(x: Float) = movedTo(x, enter = 14f, step = 10f)

    @Test
    fun `a touch that slips a little on the space bar is still a tap`() {
        val (drag, keys) = SpaceDrag(100f).to(113f)
        assertEquals(0, keys)
        assertFalse(drag.dragging)
        assertEquals(100f, drag.anchor)
    }

    @Test
    fun `the drag starts with one arrow key and measures the next from there`() {
        val (drag, keys) = SpaceDrag(100f).to(86f)
        assertEquals(-1, keys)
        assertTrue(drag.dragging)
        // 9 further on is not yet a step; 10 is.
        assertEquals(0, drag.to(77f).second)
        assertEquals(-1, drag.to(76f).second)
    }

    @Test
    fun `one long move owes every arrow key it passed over`() {
        // 14 to start, then three whole steps of 10 in the 35 left over.
        val (drag, keys) = SpaceDrag(100f).to(149f)
        assertEquals(4, keys)
        assertEquals(144f, drag.anchor)
    }

    @Test
    fun `the same distance sends the same keys however it is cut up`() {
        var drag = SpaceDrag(100f)
        var total = 0
        for (x in 101..149) {
            val (next, keys) = drag.to(x.toFloat())
            drag = next
            total += keys
        }
        assertEquals(4, total)
        assertEquals(144f, drag.anchor)
    }

    @Test
    fun `turning round mid drag steps back the other way`() {
        val (out, sent) = SpaceDrag(100f).to(134f)
        assertEquals(3, sent)
        assertEquals(134f, out.anchor)
        assertEquals(0, out.to(125f).second)
        val (back, keys) = out.to(113f)
        assertEquals(-2, keys)
        assertEquals(114f, back.anchor)
    }

    @Test
    fun `a split row has the middle key of an odd row in both halves`() {
        assertEquals("qwert yuiop", splitRow("qwertyuiop"))
        assertEquals("asdfg ghjkl", splitRow("asdfghjkl"))
    }
}
