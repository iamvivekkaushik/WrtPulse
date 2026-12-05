package com.vivekkaushik.wrtpulse.text

import com.vivekkaushik.wrtpulse.R
import org.junit.Assert.assertEquals
import org.junit.Test

class TestStringsTest {

    @Test
    fun `escapes and whitespace follow aapt`() {
        assertEquals("didn't", TestStrings.unescape("didn\\'t"))
        assertEquals("a b", TestStrings.unescape("  a\n      b  "))
        assertEquals("line\nnext", TestStrings.unescape("line\\nnext"))
        assertEquals("  kept  ", TestStrings.unescape("\"  kept  \""))
    }

    @Test
    fun `nested messages and plurals resolve to the English the screen shows`() {
        assertEquals(
            "Failed: Couldn't read services: timeout",
            UiText.res(R.string.common_failed, UiText.res(R.string.services_error_load, UiText.verbatim("timeout"))).en(),
        )
        assertEquals("1 instance", UiText.plural(R.plurals.services_instances, 1).en())
        assertEquals("3 instances", UiText.plural(R.plurals.services_instances, 3).en())
    }
}
