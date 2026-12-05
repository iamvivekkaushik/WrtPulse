package com.vivekkaushik.wrtpulse.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogSearchTest {
    private val lines = listOf(
        "[   12.418221] mt7915e 0000:01:00.0: enabling device (0000 -> 0002)",
        "[   15.934772] br-lan: port 1(lan1) entered blocking state",
        "Thu Dec  5 13:27:59 2026 authpriv.info dropbear[123]: Pubkey auth succeeded for 'root'",
        "[   16.011406] br-lan: port 1(lan1) entered forwarding state",
    )

    private fun hits(q: String, regex: Boolean = false) = LogSearch(q, regex).filter(lines) { it }

    @Test
    fun `an empty query shows everything`() {
        assertEquals(lines, hits(""))
        assertEquals(lines, hits("   "))
        assertFalse(LogSearch("").active)
    }

    @Test
    fun `plain text matches case-insensitively anywhere in the line`() {
        assertEquals(listOf(lines[1], lines[3]), hits("BR-LAN"))
        assertEquals(listOf(lines[0]), hits("12.418"))
        assertEquals(listOf(lines[2]), hits("'root'"))
        assertEquals(emptyList<String>(), hits("hostapd"))
    }

    @Test
    fun `regex metacharacters are literal in plain mode`() {
        assertEquals(emptyList<String>(), hits("br-lan.*forwarding"))
        assertEquals(listOf(lines[1], lines[3]), hits("1(lan1)"))
        assertEquals(listOf(lines[0]), hits("(0000 -> 0002)"))
    }

    @Test
    fun `regex mode matches a pattern, case-insensitively`() {
        assertEquals(listOf(lines[3]), hits("BR-LAN.*forwarding", regex = true))
        assertEquals(listOf(lines[0], lines[1]), hits("^\\[\\s*1[25]\\.", regex = true))
        assertEquals(listOf(lines[1], lines[2], lines[3]), hits("blocking|dropbear|forwarding", regex = true))
        assertFalse(LogSearch("a|b", regex = true).invalidPattern)
    }

    @Test
    fun `an invalid pattern falls back to plain text instead of crashing`() {
        listOf("[", "(", "1(lan1", "*", "a{2,1}", "\\").forEach { q ->
            val s = LogSearch(q, regex = true)
            assertTrue(q, s.invalidPattern)
            assertEquals(q, lines.filter { it.contains(q.trim(), ignoreCase = true) }, s.filter(lines) { it })
        }
        assertEquals(listOf(lines[1], lines[3]), hits("1(lan1", regex = true))
    }

    @Test
    fun `shell metacharacters are only text`() {
        // The query never reaches the router; it is matched on the phone.
        listOf("; reboot", "\$(id)", "`id`", "| sh", "'\"").forEach { q ->
            assertEquals(q, emptyList<String>(), hits(q))
        }
    }

    @Test
    fun `a line is searched by the text Copy takes`() {
        val raw = "[   12.418221] mt7915e 0000:01:00.0: enabling device"
        val kernel = com.vivekkaushik.wrtpulse.data.LogLine(
            "[   12.418221]", com.vivekkaushik.wrtpulse.data.LogTone.Secondary, "mt7915e 0000:01:00.0", "enabling device", "", raw,
        )
        assertEquals(raw, kernel.searchText)
        // The demo's lines have no raw text: what shows is searched instead.
        val demo = com.vivekkaushik.wrtpulse.data.LogLine(
            "14:02:07", com.vivekkaushik.wrtpulse.data.LogTone.Blue, "dnsmasq-dhcp", "DHCPACK(br-lan)", "192.168.1.34",
        )
        assertEquals("14:02:07 dnsmasq-dhcp DHCPACK(br-lan) 192.168.1.34", demo.searchText)
        assertTrue(LogSearch("dhcpack", false).filter(listOf(demo)) { it.searchText }.isNotEmpty())
    }
}
