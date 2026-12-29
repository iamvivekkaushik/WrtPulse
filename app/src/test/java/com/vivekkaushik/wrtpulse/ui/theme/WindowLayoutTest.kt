package com.vivekkaushik.wrtpulse.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WindowLayoutTest {

    private val phoneAtOne = WindowLayout(scale = 1f, tablet = false, twoPanes = false)
    private val onePane = WindowLayout(scale = 1f, tablet = true, twoPanes = false)
    private val twoPanes = WindowLayout(scale = 1f, tablet = true, twoPanes = true)

    @Test
    fun `phones scale by their shorter side, either way up`() {
        val phones = listOf(
            Triple(280f, 653f, 0.85f),
            Triple(320f, 640f, 0.889f),
            Triple(360f, 780f, 1f),
            Triple(411f, 891f, 1.142f),
            Triple(540f, 960f, 1.35f),
        )
        for ((short, long, scale) in phones) {
            for (layout in listOf(windowLayout(short, long, 1f), windowLayout(long, short, 1f))) {
                assertEquals(scale, layout.scale, 0.001f)
                assertFalse(layout.tablet)
                assertFalse(layout.twoPanes)
            }
        }
    }

    @Test
    fun `tablets and open foldables keep their own scale and split from 800 dp`() {
        assertEquals(onePane, windowLayout(690f, 829f, 1f))
        assertEquals(twoPanes, windowLayout(841f, 701f, 1f))
        assertEquals(twoPanes, windowLayout(800f, 1280f, 1f))
        assertEquals(twoPanes, windowLayout(1280f, 800f, 1f))
    }

    @Test
    fun `enlarged text falls back a layout once it leaves too little room`() {
        assertEquals(twoPanes, windowLayout(1280f, 800f, 1.3f))
        assertEquals(onePane, windowLayout(800f, 1280f, 1.3f))
        assertEquals(phoneAtOne, windowLayout(1280f, 800f, 1.5f))
    }

    @Test
    fun `an unmeasured window keeps the platform's density`() {
        assertEquals(phoneAtOne, windowLayout(0f, 0f, 1f))
    }
}
