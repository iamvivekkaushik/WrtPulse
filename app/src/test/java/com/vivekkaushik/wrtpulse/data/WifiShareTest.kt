package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.text.en
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.WifiNetwork
import com.vivekkaushik.wrtpulse.ops.WifiQrPlan
import com.vivekkaushik.wrtpulse.ops.WifiRadio
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A router that answers every command with the same `uci show` sections and records what it
 * was asked, so a test can say nothing was written. [wireless] and [network] can change between
 * reads, as an edit made elsewhere in the app changes the router, and the next [timeouts]
 * commands time out, as a read does while Wi-Fi reloads.
 */
private class UciRouter(var wireless: String, var network: String = "", private val firewall: String = "") :
    SshClient {
    val commands = mutableListOf<String>()
    var timeouts = 0

    override suspend fun probeHostKey(target: SshTarget): HostKey = error("unused")

    override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection {
        val t = target
        return object : SshConnection {
            override val target: SshTarget = t
            override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
            override val isConnected = true

            override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
                commands += command
                if (timeouts > 0) {
                    timeouts--
                    throw SshException.Timeout("exec")
                }
                val m = Commands.SECTION
                return ExecResult("$m wireless\n$wireless\n$m network\n$network\n$m firewall\n$firewall\n", "", 0)
            }

            override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult {
                commands += command
                return ExecResult("", "", 0)
            }

            override suspend fun ping(): Long = 1
            override fun stream(command: String): Flow<String> = emptyFlow()
            override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
            override fun close() {}
        }
    }
}

class WifiShareTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    private fun session(client: SshClient) = RouterSession(SshTarget("t"), client, { SshAuth.PrivateKey(byteArrayOf(1)) })

    private val radio0 = WifiRadio("radio0", "2.4G", "6", "HE20", disabled = false)
    private val radio1 = WifiRadio("radio1", "5G", "36", "HE80", disabled = false)

    private fun ap(
        section: String,
        device: String,
        ssid: String = "Casa",
        encryption: String = "psk2",
        key: String = "password1",
        disabled: Boolean = false,
        hidden: Boolean = false,
        mode: String = "ap",
    ) = WifiNetwork(section, device, ssid, encryption, key, disabled, mode = mode, hidden = hidden)

    private fun wifi(radios: List<WifiRadio>, vararg nets: WifiNetwork) =
        WifiStore(session(unusedClient)).apply {
            this.radios.addAll(radios)
            networks.addAll(nets)
        }

    @Test
    fun `one SSID on two radios is one code, on both bands`() {
        val s = wifi(listOf(radio0, radio1), ap("casa_5", "radio1"), ap("casa_2", "radio0"), ap("other", "radio0", ssid = "Other"))
        val share = s.share("casa_2")!!
        assertEquals("WIFI:T:WPA;S:Casa;P:password1;;", share.code!!.payload)
        assertEquals(listOf("5G", "2.4G"), share.bands)
        assertTrue(share.onAir)
        assertFalse(share.pendingChanges)
    }

    @Test
    fun `the same name with another password, security or hidden flag is another network`() {
        val s = wifi(
            listOf(radio0, radio1),
            ap("a", "radio0"),
            ap("b", "radio1", key = "different1"),
            ap("c", "radio1", encryption = "sae"),
            ap("d", "radio1", hidden = true),
        )
        assertEquals(listOf("2.4G"), s.share("a")!!.bands)
    }

    @Test
    fun `on the air needs the AP and its radio both switched on, as the router has them saved`() {
        val off = radio1.copy(disabled = true)
        assertFalse(wifi(listOf(radio0, off), ap("a", "radio1")).share("a")!!.onAir)
        assertFalse(wifi(listOf(radio0, radio1), ap("a", "radio1", disabled = true)).share("a")!!.onAir)
        // One live copy is enough: phones find it on that band.
        assertTrue(wifi(listOf(radio0, off), ap("a", "radio1"), ap("b", "radio0")).share("a")!!.onAir)
        // A radio switched off but not yet applied is still on the air.
        val staged = wifi(listOf(radio0, radio1), ap("a", "radio1"))
        staged.stage("radio1", "disabled", "0", "1")
        assertTrue(staged.share("a")!!.onAir)
    }

    @Test
    fun `while a copy is on the air, only the bands on the air are listed`() {
        // The 5G copy is switched off, then its radio instead: only 2.4G broadcasts.
        val apOff = wifi(listOf(radio0, radio1), ap("a", "radio0"), ap("b", "radio1", disabled = true)).share("a")!!
        assertTrue(apOff.onAir)
        assertEquals(listOf("2.4G"), apOff.bands)
        val radioOff = wifi(listOf(radio0, radio1.copy(disabled = true)), ap("a", "radio0"), ap("b", "radio1")).share("b")!!
        assertTrue(radioOff.onAir)
        assertEquals(listOf("2.4G"), radioOff.bands)
        // None on the air: every band it is saved on, beside "switched off".
        val allOff = wifi(listOf(radio0, radio1), ap("a", "radio0", disabled = true), ap("b", "radio1", disabled = true)).share("a")!!
        assertFalse(allOff.onAir)
        assertEquals(listOf("2.4G", "5G"), allOff.bands)
    }

    @Test
    fun `staged edits are flagged, and the code stays the network the router runs`() {
        val s = wifi(listOf(radio0, radio1), ap("a", "radio0"), ap("b", "radio1"))
        s.stage("b", "key", "password1", "newpassword9")
        val share = s.share("a")!!
        assertTrue(share.pendingChanges)
        assertEquals("password1", share.code!!.key)

        val deleting = wifi(listOf(radio0), ap("a", "radio0"))
        deleting.stageDelete("a")
        assertTrue(deleting.share("a")!!.pendingChanges)
    }

    @Test
    fun `only a saved access point has anything to share`() {
        val s = wifi(
            listOf(radio0, radio1),
            ap("up", "radio0", ssid = "Upstream", mode = "sta"),
            ap("mesh0", "radio1", ssid = "", mode = "mesh"),
        )
        assertNull(s.share("up"))
        assertNull(s.share("mesh0"))
        assertNull(s.share("nope"))
        assertFalse(s.canShare("up"))
        s.addDraft(listOf("radio0"), "ap", "Drafted", "psk2", "password1")
        assertNull(s.share(s.drafts.single().sections.getValue("radio0")))
    }

    @Test
    fun `an OWE or enterprise AP gets the reason instead of Share`() {
        val s = wifi(listOf(radio0), ap("owe", "radio0", encryption = "owe", key = ""), ap("eap", "radio0", ssid = "Work", encryption = "wpa2"))
        assertTrue((s.share("owe")!!.plan as WifiQrPlan.NoCode).reason.en().contains("OWE"))
        assertTrue((s.share("eap")!!.plan as WifiQrPlan.NoCode).reason.en().contains("Enterprise"))
        assertFalse(s.canShare("owe"))
        assertFalse(s.canShare("eap"))
    }

    @Test
    fun `the guest network shares its first AP's code, real security and bands, reading only`() = runTest {
        val wireless = """
            wireless.radio0=wifi-device
            wireless.radio0.band='2g'
            wireless.radio1=wifi-device
            wireless.radio1.band='5g'
            wireless.wrtpulse_guest_radio1=wifi-iface
            wireless.wrtpulse_guest_radio1.device='radio1'
            wireless.wrtpulse_guest_radio1.mode='ap'
            wireless.wrtpulse_guest_radio1.ssid='Casa-Guest'
            wireless.wrtpulse_guest_radio1.network='wrtpulse_guest'
            wireless.wrtpulse_guest_radio1.encryption='sae'
            wireless.wrtpulse_guest_radio1.key='guest;pass'
            wireless.wrtpulse_guest_radio1.hidden='1'
            wireless.wrtpulse_guest_radio0=wifi-iface
            wireless.wrtpulse_guest_radio0.device='radio0'
            wireless.wrtpulse_guest_radio0.mode='ap'
            wireless.wrtpulse_guest_radio0.ssid='Casa-Guest'
            wireless.wrtpulse_guest_radio0.network='wrtpulse_guest'
            wireless.wrtpulse_guest_radio0.encryption='sae'
            wireless.wrtpulse_guest_radio0.key='guest;pass'
            wireless.wrtpulse_guest_radio0.hidden='1'
        """.trimIndent()
        val router = UciRouter(wireless)
        val store = GuestStore(session(router))
        assertNull(store.share())
        store.load()
        val share = store.share()!!
        assertEquals("WIFI:T:WPA;R:1;S:Casa-Guest;H:true;P:guest\\;pass;;", share.code!!.payload)
        assertEquals("WPA3", share.code!!.label)
        assertEquals(listOf("5G", "2.4G"), share.bands)
        assertTrue(share.onAir)
        assertTrue(router.commands.isNotEmpty())
        assertTrue(router.commands.none { "batch" in it || "commit" in it || "uci set" in it })
    }

    @Test
    fun `a guest name and password with an apostrophe reach the code as they are`() = runTest {
        // uci show prints ' inside a value as '\''.
        val wireless = """
            wireless.radio0=wifi-device
            wireless.radio0.band='2g'
            wireless.wrtpulse_guest=wifi-iface
            wireless.wrtpulse_guest.device='radio0'
            wireless.wrtpulse_guest.mode='ap'
            wireless.wrtpulse_guest.ssid='Bob'\''s Guests'
            wireless.wrtpulse_guest.network='wrtpulse_guest'
            wireless.wrtpulse_guest.encryption='psk2'
            wireless.wrtpulse_guest.key='it'\''s-for-guests'
        """.trimIndent()
        val store = GuestStore(session(UciRouter(wireless)))
        store.load()
        assertEquals("Bob's Guests", store.existing!!.ssid)
        assertEquals("WIFI:T:WPA;S:Bob's Guests;P:it's-for-guests;;", store.share()!!.code!!.payload)
    }

    @Test
    fun `a second read picks up a password changed on the router since the first, and Share carries it`() = runTest {
        fun guest(key: String) = """
            wireless.radio0=wifi-device
            wireless.radio0.band='2g'
            wireless.wrtpulse_guest=wifi-iface
            wireless.wrtpulse_guest.device='radio0'
            wireless.wrtpulse_guest.mode='ap'
            wireless.wrtpulse_guest.ssid='Casa-Guest'
            wireless.wrtpulse_guest.network='wrtpulse_guest'
            wireless.wrtpulse_guest.encryption='psk2'
            wireless.wrtpulse_guest.key='$key'
        """.trimIndent()
        val router = UciRouter(guest("first-password"))
        val store = GuestStore(session(router))
        store.load()
        assertEquals("first-password", store.share()!!.code!!.key)
        // Changed and applied in Network › Wireless; the guest sheet reads again on opening.
        router.wireless = guest("second-password")
        store.load()
        assertEquals("second-password", store.share()!!.code!!.key)
    }

    @Test
    fun `a read that fails is not counted and a good one after it is, so Share can come back in the same opening`() = runTest {
        val wireless = """
            wireless.radio0=wifi-device
            wireless.radio0.band='2g'
            wireless.wrtpulse_guest=wifi-iface
            wireless.wrtpulse_guest.device='radio0'
            wireless.wrtpulse_guest.mode='ap'
            wireless.wrtpulse_guest.ssid='Casa-Guest'
            wireless.wrtpulse_guest.network='wrtpulse_guest'
            wireless.wrtpulse_guest.encryption='psk2'
            wireless.wrtpulse_guest.key='guest-password'
        """.trimIndent()
        val router = UciRouter(wireless)
        val store = GuestStore(session(router))
        store.load()
        // The sheet opens again and notes the count as its own read starts. That read times
        // out, so nothing has been read since, and the sheet offers no Share.
        val since = store.reads
        router.timeouts = 1
        store.load()
        assertNotNull(store.error)
        assertEquals(since, store.reads)
        // The switch: its batch, then a read that comes back. That read counts, so Share comes
        // back in the same opening, carrying what that read found.
        store.setEnabled(false)
        assertNull(store.error)
        assertEquals(since + 1, store.reads)
        assertEquals("guest-password", store.share()!!.code!!.key)
    }

    @Test
    fun `Create after the opening's read builds on the subnet that read leaves free, with the name and password typed`() = runTest {
        val wireless = """
            wireless.radio0=wifi-device
            wireless.radio0.band='2g'
        """.trimIndent()
        val lan = """
            network.lan=interface
            network.lan.proto='static'
            network.lan.ipaddr='192.168.1.1'
        """.trimIndent()
        val router = UciRouter(wireless, network = lan)
        val iot = GuestStore(session(router), NetworkKind.IOT)
        // The IoT sheet is opened and closed: nothing uses 192.168.3.x, so that is its pick.
        iot.load()
        // The guest network is made on 192.168.3.1. The IoT sheet opens again, and its form
        // shows before the opening's read is back, so it starts from the earlier read.
        router.network = lan + "\n" + """
            network.wrtpulse_guest=interface
            network.wrtpulse_guest.proto='static'
            network.wrtpulse_guest.ipaddr='192.168.3.1'
        """.trimIndent()
        val form = iot.defaults(null)
        assertEquals("192.168.3.1", form.routerIp)
        // The opening's read finds the guest network's address, then Create is pressed.
        iot.load()
        assertTrue(iot.create(form.copy(ssid = "Test-IoT", key = "test-passphrase")))
        val batch = router.commands.single { it.startsWith("uci batch") }
        assertTrue(batch, "set network.wrtpulse_iot.ipaddr='192.168.4.1'" in batch)
        assertFalse(batch, "192.168.3.1" in batch)
        assertTrue(batch, "set wireless.wrtpulse_iot.ssid='Test-IoT'" in batch)
        assertTrue(batch, "set wireless.wrtpulse_iot.key='test-passphrase'" in batch)
    }

    @Test
    fun `an IoT network that is switched off shares, and says it is off`() = runTest {
        val wireless = """
            wireless.radio0=wifi-device
            wireless.radio0.band='2g'
            wireless.wrtpulse_iot=wifi-iface
            wireless.wrtpulse_iot.device='radio0'
            wireless.wrtpulse_iot.mode='ap'
            wireless.wrtpulse_iot.ssid='Casa-IoT'
            wireless.wrtpulse_iot.network='wrtpulse_iot'
            wireless.wrtpulse_iot.encryption='psk2'
            wireless.wrtpulse_iot.key='bulbs-and-plugs'
            wireless.wrtpulse_iot.disabled='1'
        """.trimIndent()
        val store = GuestStore(session(UciRouter(wireless)), NetworkKind.IOT)
        store.load()
        val share = store.share()!!
        assertEquals("WIFI:T:WPA;S:Casa-IoT;P:bulbs-and-plugs;;", share.code!!.payload)
        assertFalse(share.onAir)
        assertEquals(listOf("2.4G"), share.bands)
    }

    @Test
    fun `a LuCI guest zone with a name per band shares the first, with that network's own state and band`() = runTest {
        val wireless = """
            wireless.radio0=wifi-device
            wireless.radio0.band='2g'
            wireless.radio1=wifi-device
            wireless.radio1.band='5g'
            wireless.@wifi-iface[0]=wifi-iface
            wireless.@wifi-iface[0].device='radio0'
            wireless.@wifi-iface[0].mode='ap'
            wireless.@wifi-iface[0].ssid='Visitors'
            wireless.@wifi-iface[0].network='guest'
            wireless.@wifi-iface[0].encryption='psk2'
            wireless.@wifi-iface[0].key='password-a'
            wireless.@wifi-iface[0].disabled='1'
            wireless.@wifi-iface[1]=wifi-iface
            wireless.@wifi-iface[1].device='radio1'
            wireless.@wifi-iface[1].mode='ap'
            wireless.@wifi-iface[1].ssid='Visitors-5G'
            wireless.@wifi-iface[1].network='guest'
            wireless.@wifi-iface[1].encryption='psk2'
            wireless.@wifi-iface[1].key='password-b'
        """.trimIndent()
        val firewall = """
            firewall.@zone[0]=zone
            firewall.@zone[0].name='guest'
            firewall.@zone[0].network='guest'
        """.trimIndent()
        val store = GuestStore(session(UciRouter(wireless, firewall = firewall)))
        store.load()
        val share = store.share()!!
        assertEquals("WIFI:T:WPA;S:Visitors;P:password-a;;", share.code!!.payload)
        // Visitors-5G is on the air, but it is another network: the code does not join it.
        assertFalse(share.onAir)
        assertEquals(listOf("2.4G"), share.bands)
    }

    @Test
    fun `a guest AP on a switched-off radio is off the air, and two radios on one band list it once`() = runTest {
        fun guestAp(device: String) = listOf(
            "wireless.wrtpulse_guest_$device=wifi-iface",
            "wireless.wrtpulse_guest_$device.device='$device'",
            "wireless.wrtpulse_guest_$device.mode='ap'",
            "wireless.wrtpulse_guest_$device.ssid='Casa-Guest'",
            "wireless.wrtpulse_guest_$device.network='wrtpulse_guest'",
            "wireless.wrtpulse_guest_$device.encryption='psk2'",
            "wireless.wrtpulse_guest_$device.key='password1'",
        )
        val radios = listOf(
            "wireless.radio1=wifi-device",
            "wireless.radio1.band='5g'",
            "wireless.radio2=wifi-device",
            "wireless.radio2.band='5g'",
        )

        val radioOff = GuestStore(session(UciRouter((radios + "wireless.radio1.disabled='1'" + guestAp("radio1")).joinToString("\n"))))
        radioOff.load()
        assertFalse(radioOff.share()!!.onAir)
        assertEquals(listOf("5G"), radioOff.share()!!.bands)

        val triBand = GuestStore(session(UciRouter((radios + guestAp("radio1") + guestAp("radio2")).joinToString("\n"))))
        triBand.load()
        assertTrue(triBand.share()!!.onAir)
        assertEquals(listOf("5G"), triBand.share()!!.bands)
    }

    @Test
    fun `a guest network made in LuCI keeps its own security, so OWE gets the reason and no code`() = runTest {
        val wireless = """
            wireless.radio0=wifi-device
            wireless.radio0.band='2g'
            wireless.@wifi-iface[0]=wifi-iface
            wireless.@wifi-iface[0].device='radio0'
            wireless.@wifi-iface[0].mode='ap'
            wireless.@wifi-iface[0].ssid='Visitors'
            wireless.@wifi-iface[0].network='guest'
            wireless.@wifi-iface[0].encryption='owe'
        """.trimIndent()
        val firewall = """
            firewall.@zone[0]=zone
            firewall.@zone[0].name='guest'
            firewall.@zone[0].network='guest'
        """.trimIndent()
        val store = GuestStore(session(UciRouter(wireless, firewall = firewall)))
        store.load()
        assertEquals("owe", store.existing!!.ap!!.encryption)
        val share = store.share()!!
        assertNull(share.code)
        assertTrue((share.plan as WifiQrPlan.NoCode).reason.en().contains("Enhanced Open (OWE)"))
    }
}
