package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WifiQrTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun code(
        ssid: String,
        encryption: String,
        key: String = "",
        hidden: Boolean = false,
        wepKeys: Map<Int, String> = emptyMap(),
    ): WifiCode {
        val plan = WifiQr.plan(ssid, encryption, key, hidden, wepKeys)
        return (plan as? WifiQrPlan.Code)?.code ?: error("expected a code for $encryption, got $plan")
    }

    private fun payload(ssid: String, encryption: String, key: String = "", hidden: Boolean = false) =
        code(ssid, encryption, key, hidden).payload

    private fun reason(ssid: String, encryption: String, key: String = "x".repeat(10), wepKeys: Map<Int, String> = emptyMap()): String {
        val plan = WifiQr.plan(ssid, encryption, key, wepKeys = wepKeys)
        return (plan as? WifiQrPlan.NoCode)?.reason?.en() ?: error("expected no code for $encryption, got $plan")
    }

    // ---- the payload ----

    @Test
    fun `a WPA2 network is the classic payload`() {
        assertEquals(
            "WIFI:T:WPA;S:home-guest;P:onyx-juniper-granite-harbor;;",
            payload("home-guest", "psk2", "onyx-juniper-granite-harbor"),
        )
    }

    @Test
    fun `every special character in the SSID and the key takes a backslash`() {
        assertEquals("""a\;b\,c\:d\"e\\f""", WifiQr.escape("""a;b,c:d"e\f"""))
        // SSID  Bob's;"Net"   key  p\w:d,1;
        assertEquals(
            "WIFI:T:WPA;S:Bob's\\;\\\"Net\\\";P:p\\\\w\\:d\\,1\\;;;",
            payload("Bob's;\"Net\"", "psk2", "p\\w:d,1;"),
        )
    }

    @Test
    fun `characters the format does not reserve stay as they are`() {
        val plain = "!#\$%&'()*+-./<=>?@[]^_`{|}~ ünï 🙂"
        assertEquals(plain, WifiQr.escape(plain))
    }

    @Test
    fun `an open network is nopass and carries no P field, whatever key the config left behind`() {
        assertEquals("WIFI:T:nopass;S:Cafe;;", payload("Cafe", "none"))
        assertEquals("WIFI:T:nopass;S:Cafe;;", payload("Cafe", "none", "stale-passphrase"))
        assertEquals("WIFI:T:nopass;S:Cafe;;", payload("Cafe", ""))
        assertTrue(code("Cafe", "none").open)
    }

    @Test
    fun `a hidden SSID adds H true, after the name as the grammar orders it`() {
        assertEquals("WIFI:T:WPA;S:attic;H:true;P:hunter2hunter2;;", payload("attic", "psk2", "hunter2hunter2", hidden = true))
        assertEquals("WIFI:T:nopass;S:attic;H:true;;", payload("attic", "none", hidden = true))
        assertFalse(payload("attic", "psk2", "hunter2hunter2").contains("H:"))
    }

    @Test
    fun `WPA3-only is T WPA with transition disable R 1, never T SAE`() {
        assertEquals("WIFI:T:WPA;R:1;S:Casa;P:tr0ub4dor&3;;", payload("Casa", "sae", "tr0ub4dor&3"))
        assertEquals("WIFI:T:WPA;R:1;S:Casa;P:tr0ub4dor&3;;", payload("Casa", "psk3", "tr0ub4dor&3"))
        assertEquals("WIFI:T:WPA;R:1;S:Casa;H:true;P:tr0ub4dor&3;;", payload("Casa", "sae", "tr0ub4dor&3", hidden = true))
        assertFalse(payload("Casa", "sae", "tr0ub4dor&3").contains("SAE"))
    }

    @Test
    fun `WPA2 and WPA3 together is plain T WPA, so a WPA2-only phone still joins`() {
        assertEquals("WIFI:T:WPA;S:Casa;P:tr0ub4dor&3;;", payload("Casa", "sae-mixed", "tr0ub4dor&3"))
        assertEquals("WIFI:T:WPA;S:Casa;P:tr0ub4dor&3;;", payload("Casa", "psk3-mixed", "tr0ub4dor&3"))
        // The ucode scripts' compatibility mode beacons WPA2: R:1 would leave a phone that
        // cannot read the RSN override element looking for a WPA3 network it never sees.
        assertEquals("WIFI:T:WPA;S:Casa;P:tr0ub4dor&3;;", payload("Casa", "sae-compat", "tr0ub4dor&3"))
        assertEquals("WPA2/WPA3", code("Casa", "sae-compat", "tr0ub4dor&3").label)
    }

    @Test
    fun `every flavour of WPA-PSK is T WPA, cipher suffixes and all`() {
        listOf("psk", "psk2", "psk-mixed", "psk2+ccmp", "psk2+tkip+ccmp", "psk-mixed+tkip+aes", "psk+tkip", "wpa-psk2").forEach {
            assertEquals(it, "WIFI:T:WPA;S:n;P:password1;;", payload("n", it, "password1"))
        }
    }

    @Test
    fun `an SSID or password that looks like hex is written as it is, without quotes`() {
        // Quotes are what ZXing's page asks for, and what an iPhone and Android 15 read as part
        // of the name: see WifiQr's notes.
        assertEquals("WIFI:T:WPA;S:CAFE;P:12345678;;", payload("CAFE", "psk2", "12345678"))
        assertEquals("WIFI:T:WPA;S:00ff00ff;P:deadbeef00;;", payload("00ff00ff", "psk2", "deadbeef00"))
        assertFalse(payload("CAFE", "psk2", "12345678").contains("\""))
    }

    @Test
    fun `a 64-digit hex key, OpenWrt's raw PSK, goes through untouched, as phones read it the same way`() {
        val raw = "0123456789abcdef".repeat(4)
        assertEquals("WIFI:T:WPA;S:n;P:$raw;;", payload("n", "psk2", raw))
    }

    @Test
    fun `leading and trailing spaces in a name or a password are kept, not trimmed`() {
        assertEquals("WIFI:T:WPA;S: home ;P: pass word ;;", payload(" home ", "psk2", " pass word "))
        assertEquals("WIFI:T:nopass;S:  ;;", payload("  ", "none"))
    }

    @Test
    fun `a payload is the WIFI scheme closed by an empty field`() {
        listOf(payload("a", "psk2", "password1"), payload("a", "none"), payload("a", "sae", "password1", hidden = true)).forEach {
            assertTrue(it, it.startsWith("WIFI:T:"))
            assertTrue(it, it.endsWith(";;"))
        }
    }

    // ---- WEP ----

    @Test
    fun `WEP carries the key its index points at, an ASCII key without its s prefix`() {
        val keys = mapOf(1 to "s:abcde", 2 to "0123456789", 3 to "s:thirteenchars")
        assertEquals("WIFI:T:WEP;S:old;P:abcde;;", code("old", "wep-open", "1", wepKeys = keys).payload)
        assertEquals("WIFI:T:WEP;S:old;P:0123456789;;", code("old", "wep-shared", "2", wepKeys = keys).payload)
        assertEquals("WIFI:T:WEP;S:old;P:thirteenchars;;", code("old", "wep", "3", wepKeys = keys).payload)
    }

    @Test
    fun `WEP with no key option uses key1, as OpenWrt does`() {
        assertEquals("WIFI:T:WEP;S:old;P:abcde;;", code("old", "wep-open", "", wepKeys = mapOf(1 to "s:abcde")).payload)
    }

    @Test
    fun `WEP with the key written straight into key is that key`() {
        assertEquals("WIFI:T:WEP;S:old;P:hello;;", code("old", "wep-open", "s:hello").payload)
        assertEquals("WIFI:T:WEP;S:old;P:0123456789abcdef0123456789;;", code("old", "wep-open", "0123456789abcdef0123456789").payload)
    }

    @Test
    fun `only a single digit 1 to 4 is an index, as hostapd reads it, so a key like 00002 is the key`() {
        // hostapd.sh: case "$key" in [1234]) — anything else, five digits included, is the key.
        val keys = mapOf(1 to "s:abcde", 2 to "s:fghij")
        assertEquals("WIFI:T:WEP;S:old;P:00002;;", code("old", "wep-open", "00002", wepKeys = keys).payload)
        assertEquals("WIFI:T:WEP;S:old;P:+0001;;", code("old", "wep-open", "+0001", wepKeys = keys).payload)
        assertEquals("WIFI:T:WEP;S:old;P:fghij;;", code("old", "wep-open", "2", wepKeys = keys).payload)
    }

    @Test
    fun `WEP whose index points at no key has no code`() {
        assertTrue(reason("old", "wep-open", "3", wepKeys = mapOf(1 to "s:abcde")).contains("no password"))
    }

    // ---- what cannot be shared ----

    @Test
    fun `OWE gets no code, and says why`() {
        listOf("owe", "owe+ccmp").forEach { assertTrue(it, reason("n", it).contains("Enhanced Open (OWE)")) }
    }

    @Test
    fun `enterprise gets no code, and says why`() {
        listOf("wpa", "wpa2", "wpa2+ccmp", "wpa-mixed", "wpa3", "wpa3-mixed", "wpa3-192", "8021x").forEach {
            assertTrue(it, reason("n", it).contains("WPA-Enterprise"))
        }
    }

    @Test
    fun `DPP gets no code, and says why`() {
        assertTrue(reason("n", "dpp").contains("Easy Connect"))
    }

    @Test
    fun `an encryption netifd would not recognise gets no code rather than a guess`() {
        assertTrue(reason("n", "rot13").contains("\"rot13\""))
    }

    @Test
    fun `a network without a name or without its password gets no code`() {
        assertTrue(reason("", "psk2").contains("no name"))
        assertTrue(reason("n", "psk2", key = "").contains("no password"))
        assertTrue(reason("n", "sae", key = "").contains("no password"))
    }

    // ---- how OpenWrt's encryption values read ----

    @Test
    fun `encryption values classify in netifd's order`() {
        val expected = mapOf(
            "none" to WifiQr.Auth.OPEN,
            "" to WifiQr.Auth.OPEN,
            "owe" to WifiQr.Auth.OWE,
            "sae" to WifiQr.Auth.SAE,
            "psk3" to WifiQr.Auth.SAE,
            // Mixed before plain SAE: the prefix "sae" would otherwise claim it.
            "sae-mixed" to WifiQr.Auth.PSK_SAE,
            "psk3-mixed" to WifiQr.Auth.PSK_SAE,
            "sae-compat" to WifiQr.Auth.PSK_SAE,
            "sae-mixed+ccmp" to WifiQr.Auth.PSK_SAE,
            "dpp" to WifiQr.Auth.DPP,
            "psk" to WifiQr.Auth.PSK,
            "psk2" to WifiQr.Auth.PSK,
            "psk-mixed" to WifiQr.Auth.PSK,
            "psk2+ccmp" to WifiQr.Auth.PSK,
            // WPA3 is enterprise before anything else can claim it.
            "wpa3" to WifiQr.Auth.EAP,
            "wpa3-mixed" to WifiQr.Auth.EAP,
            "wpa3-192" to WifiQr.Auth.EAP,
            "wpa2" to WifiQr.Auth.EAP,
            "wpa" to WifiQr.Auth.EAP,
            "wpa-mixed" to WifiQr.Auth.EAP,
            // "psk" anywhere wins over "wpa": netifd tests *psk* first.
            "wpa-psk2" to WifiQr.Auth.PSK,
            "wep" to WifiQr.Auth.WEP,
            "wep-open" to WifiQr.Auth.WEP,
            "wep+shared" to WifiQr.Auth.WEP,
            "nonsense" to WifiQr.Auth.UNKNOWN,
        )
        expected.forEach { (value, auth) -> assertEquals(value, auth, WifiQr.auth(value)) }
    }

    @Test
    fun `the tag reads the security the way the sheet shows it`() {
        assertEquals("WPA2", code("n", "psk2", "password1").label)
        assertEquals("WPA2", code("n", "psk2+ccmp", "password1").label)
        assertEquals("WPA", code("n", "psk", "password1").label)
        assertEquals("WPA/WPA2", code("n", "psk-mixed", "password1").label)
        assertEquals("WPA2/WPA3", code("n", "sae-mixed", "password1").label)
        assertEquals("WPA3", code("n", "sae", "password1").label)
        assertEquals("WEP", code("n", "wep", "s:abcde").label)
        assertEquals("OPEN", code("n", "none").label)
    }

    @Test
    fun `only WPA3-only sets the transition disable flag`() {
        assertTrue(code("n", "sae", "password1").wpa3Only)
        listOf("sae-mixed", "psk2", "psk").forEach { assertFalse(it, code("n", it, "password1").wpa3Only) }
    }

    @Test
    fun `a configured AP plans from its own fields`() {
        val net = WifiNetwork(
            section = "default_radio0", device = "radio0", ssid = "Casa", encryption = "sae",
            key = "tr0ub4dor&3", disabled = false, hidden = true,
        )
        assertEquals("WIFI:T:WPA;R:1;S:Casa;H:true;P:tr0ub4dor&3;;", (WifiQr.plan(net) as WifiQrPlan.Code).code.payload)
    }

    @Test
    fun `the parser reads WEP's key1 to key4 so the plan can follow the index`() {
        val uci = Parsers.uciShow(
            """
            wireless.radio0=wifi-device
            wireless.radio0.band='2g'
            wireless.old=wifi-iface
            wireless.old.device='radio0'
            wireless.old.mode='ap'
            wireless.old.ssid='Legacy'
            wireless.old.encryption='wep-open'
            wireless.old.key='2'
            wireless.old.key1='s:abcde'
            wireless.old.key2='s:fghij'
            """.trimIndent()
        )
        val net = Parsers.wireless(uci).second.single()
        assertEquals(mapOf(1 to "s:abcde", 2 to "s:fghij"), net.wepKeys)
        assertEquals("WIFI:T:WEP;S:Legacy;P:fghij;;", (WifiQr.plan(net) as WifiQrPlan.Code).code.payload)
    }

    @Test
    fun `an apostrophe in a name or a key reaches the code as itself, not as uci show's escape`() {
        // uci show prints a ' inside a value as '\''; a code carrying that would name a
        // network that does not exist and give the wrong password.
        val uci = Parsers.uciShow(
            """
            wireless.radio0=wifi-device
            wireless.radio0.band='2g'
            wireless.home=wifi-iface
            wireless.home.device='radio0'
            wireless.home.mode='ap'
            wireless.home.ssid='Bob'\''s Net'
            wireless.home.encryption='psk2'
            wireless.home.key='it'\''s-a-secret'\'''
            wireless.old=wifi-iface
            wireless.old.device='radio0'
            wireless.old.mode='ap'
            wireless.old.ssid='Legacy'
            wireless.old.encryption='wep-open'
            wireless.old.key='1'
            wireless.old.key1='s:a'\''b'\''c'
            """.trimIndent()
        )
        val nets = Parsers.wireless(uci).second
        val home = nets.single { it.section == "home" }
        assertEquals("Bob's Net", home.ssid)
        assertEquals("it's-a-secret'", home.key)
        assertEquals("WIFI:T:WPA;S:Bob's Net;P:it's-a-secret';;", (WifiQr.plan(home) as WifiQrPlan.Code).code.payload)
        val old = nets.single { it.section == "old" }
        assertEquals("WIFI:T:WEP;S:Legacy;P:a'b'c;;", (WifiQr.plan(old) as WifiQrPlan.Code).code.payload)
    }

    // ---- the images ----

    @Test
    fun `an image is named for the network, never for its password`() {
        assertEquals("home-guest-wifi.png", WifiQrImages.fileName("home-guest"))
        assertEquals("Bob-s-Net-wifi.png", WifiQrImages.fileName("Bob's Net"))
        assertEquals("Caf-wifi.png", WifiQrImages.fileName("Café ☕"))
        assertEquals("network-wifi.png", WifiQrImages.fileName(""))
        assertEquals("network-wifi.png", WifiQrImages.fileName("../.."))
        assertEquals(40 + "-wifi.png".length, WifiQrImages.fileName("x".repeat(60)).length)
    }

    @Test
    fun `the sweep removes images past their ten minutes, and anything it cannot age`() {
        val cache = tmp.newFolder("cache")
        val now = 10_000_000_000L
        fun image(name: String): File = File(File(cache, WifiQrImages.DIR), name).apply {
            mkdirs()
            File(this, "n-wifi.png").writeText("png")
        }
        val fresh = image((now - 60_000).toString())
        val edge = image((now - WifiQrImages.TTL_MS + 1).toString())
        val stale = image((now - WifiQrImages.TTL_MS).toString())
        val ancient = image("1")
        val future = image((now + 60_000).toString())
        val junk = image("not-a-time")
        val loose = File(File(cache, WifiQrImages.DIR), "stray.png").apply { writeText("png") }

        WifiQrImages.sweep(cache, now)

        assertTrue(fresh.exists())
        assertTrue(edge.exists())
        listOf(stale, ancient, future, junk, loose).forEach { assertFalse(it.name, it.exists()) }
    }

    @Test
    fun `the sweep is quiet when there is nothing to sweep`() {
        val cache = tmp.newFolder("empty")
        WifiQrImages.sweep(cache, 1L)
        assertNull(File(cache, WifiQrImages.DIR).listFiles())
    }

    @Test
    fun `each image gets a folder of its own named by its time`() {
        val cache = File("/c")
        assertEquals(File("/c/wifi-qr/1234"), WifiQrImages.folderFor(cache, 1234))
    }
}
