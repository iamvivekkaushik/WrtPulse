package com.vivekkaushik.wrtpulse.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseCommandsTest {

    private val mac = "AA:5C:1E:88:04:2B"
    private val script = Commands.pauseClient(mac, "2026-12-02T21:40:00")

    @Test
    fun `the end is one stop_date with its time, never the split date and hour`() {
        // fw4 renders stop_date + stop_time as two matches, a date at midnight and an hour of
        // every day, which is false on the day itself; the single option renders `meta time <=`.
        assertTrue(script.contains("uci set \$S.stop_date='2026-12-02T21:40:00'"))
        assertFalse(script.contains("stop_time"))
        assertFalse(script.contains("start_date"))
        assertFalse(script.contains("utc_time"))
    }

    @Test
    fun `one named section per device, from any zone towards wan`() {
        assertEquals("wrtpulse_pause_aa5c1e88042b", Commands.pauseSection(mac))
        assertTrue(script.contains("S=firewall.wrtpulse_pause_aa5c1e88042b"))
        // Pausing again or changing the time replaces the section rather than adding a second.
        assertTrue(script.indexOf("uci -q delete \$S") < script.indexOf("uci set \$S=rule"))
        listOf(
            "name='wrtpulse-pause-aa:5c:1e:88:04:2b'",
            // Any zone: an IoT or guest device never enters from lan, so a lan rule misses it.
            "src='*'",
            "dest='wan'",
            "src_mac='aa:5c:1e:88:04:2b'",
            "proto='all'",
            "target='REJECT'",
        ).forEach { assertTrue(it, script.contains(it)) }
    }

    @Test
    fun `dry run before commit, live ruleset read back after reload`() {
        val check = script.indexOf("fw4 check")
        val commit = script.indexOf("uci commit firewall")
        val reload = script.indexOf("/etc/init.d/firewall reload")
        val confirm = script.indexOf("nft list table inet fw4")
        assertTrue(check in 0 until commit)
        assertTrue(commit < reload && reload < confirm)
        // A failed dry run takes back only this section's staged edits.
        assertTrue(script.contains("uci revert \$S"))
        // fw4 drops a rule it cannot parse with a warning, so the proof is the timed rule loaded.
        // The match is the end as nft prints it back, so a rule rendered without it cannot pass.
        assertTrue(script.contains("grep -F 'wrtpulse-pause-aa:5c:1e:88:04:2b' | grep -F 'meta time <= \"2026-12-02 21:40:00\"'"))
    }

    @Test
    fun `open connections are dropped by every address the mac holds`() {
        assertTrue(script.contains("tolower(\$5)==\"aa:5c:1e:88:04:2b\""))
        assertTrue(script.contains("> /proc/net/nf_conntrack"))
        // An empty write would flush every connection on the router; only addresses go in.
        assertFalse(script.contains("echo f"))
    }

    @Test
    fun `resume deletes the section and checks it left the live firewall`() {
        val cmd = Commands.resumeClient(mac)
        assertTrue(cmd.startsWith("uci -q delete firewall.wrtpulse_pause_aa5c1e88042b && uci commit firewall"))
        assertTrue(cmd.contains("grep -qF 'wrtpulse-pause-aa:5c:1e:88:04:2b'"))
    }

    @Test
    fun `clearing expired pauses deletes only a rule that still ends when it did`() {
        val cmd = Commands.clearPauses(mapOf("aa:5c:1e:88:04:2b" to "2026-12-02T21:40:00"))
        assertTrue(
            cmd.contains(
                "[ \"\$(uci -q get firewall.wrtpulse_pause_aa5c1e88042b.stop_date)\" = '2026-12-02T21:40:00' ] " +
                    "&& uci delete firewall.wrtpulse_pause_aa5c1e88042b && n=1"
            )
        )
        assertTrue(cmd.endsWith("[ \$n = 1 ] && uci commit firewall && /etc/init.d/firewall reload >/dev/null 2>&1; :"))
    }

    @Test
    fun `the client batch reads pauses back with the router clock`() {
        assertTrue(Commands.CLIENTS.contains("echo ${Commands.SECTION} paused"))
        assertTrue(Commands.CLIENTS.contains("echo ${Commands.SECTION} clock; date '+%Y-%m-%dT%H:%M:%S'"))
        assertTrue(Commands.CLIENTS.contains("echo ${Commands.SECTION} fw4"))
    }

    @Test
    fun `pauses parse from uci show and skip what the app cannot time`() {
        val text = """
            firewall.wrtpulse_pause_aa5c1e88042b.src_mac='aa:5c:1e:88:04:2b'
            firewall.wrtpulse_pause_aa5c1e88042b.stop_date='2026-12-02T21:40:00'
            firewall.wrtpulse_pause_7ced8d21b49e.src_mac='7C:ED:8D:21:B4:9E'
            firewall.wrtpulse_pause_7ced8d21b49e.stop_date='2026-12-03T07:00:00'
            firewall.wrtpulse_pause_102030405060.src_mac='10:20:30:40:50:60'
        """.trimIndent()
        assertEquals(
            mapOf(
                "aa:5c:1e:88:04:2b" to "2026-12-02T21:40:00",
                "7c:ed:8d:21:b4:9e" to "2026-12-03T07:00:00",
            ),
            Parsers.pauses(text),
        )
        // Block rules are not pauses.
        assertEquals(emptyMap<String, String>(), Parsers.pauses("firewall.@rule[9].name='wrtpulse-block-aa:5c:1e:88:04:2b'"))
    }
}
