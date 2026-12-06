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
        // \u escapes, as aapt decodes them: a non-breaking space, and time_zone_uci_staged's indent.
        assertEquals("5\u00A0ms", TestStrings.unescape("5\\u00A0ms"))
        assertEquals("\n   was", TestStrings.unescape("\\n\\u0020\\u0020\\u0020was"))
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
