package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Test

/** The VPN and Dynamic DNS words (#18) that no other test reads back, in English. */
class VpnDdnsMessagesTest {

    @Test
    fun `durations read in the card's units`() {
        assertEquals("45 s", Ddns.duration(45).en())
        assertEquals("12 min", Ddns.duration(12 * 60 + 5).en())
        assertEquals("2 h 14 min", Ddns.duration(2 * 3600 + 14 * 60).en())
        assertEquals("3 h", Ddns.duration(3 * 3600).en())
        assertEquals("69 h", Ddns.duration(69 * 3600 + 59).en())
        assertEquals("6 d", Ddns.duration(6 * 86_400L).en())
        assertEquals("6 d 3 h", Ddns.duration(6 * 86_400L + 3 * 3600).en())
    }

    @Test
    fun `the DDNS hub row without services, switched off, or not installed`() {
        assertEquals("ddns-scripts not installed", Ddns.hubSummary(DdnsState()).en())
        assertEquals("no services", Ddns.hubSummary(DdnsState(installed = true)).en())
        val off = DdnsState(installed = true, services = listOf(DdnsService("duckdns", enabled = "0")))
        assertEquals("off", Ddns.hubSummary(off).en())
    }

    @Test
    fun `providers are named as the picker shows them, and each secret in its own sentence`() {
        assertEquals(listOf("DuckDNS", "Cloudflare", "No-IP", "dynv6", "Custom URL"), DdnsProvider.entries.map { it.label.en() })
        assertEquals("custom script", DdnsService("x", updateScript = "/usr/lib/x.sh").providerLabel.en())
        assertEquals("no provider", DdnsService("x").providerLabel.en())
        assertEquals("API TOKEN", DdnsProvider.CLOUDFLARE.secret.label.en())
        assertEquals("Type the api token.", DdnsProvider.CLOUDFLARE.secret.missing.en())
        assertEquals("Type the password.", DdnsProvider.NOIP.secret.missing.en())
    }

    @Test
    fun `the interface card's verbs, with and without the interface`() {
        assertEquals(listOf("Start", "Restart", "Stop"), WgAction.entries.map { it.label.en() })
        assertEquals(listOf("ifup", "ifup", "ifdown"), WgAction.entries.map { it.verb })
        assertEquals("Restart wg0", com.vivekkaushik.wrtpulse.text.UiText.res(WgAction.RESTART.named, "wg0").en())
        assertEquals("never", R.string.wireguard_handshake_never.en())
    }
}
