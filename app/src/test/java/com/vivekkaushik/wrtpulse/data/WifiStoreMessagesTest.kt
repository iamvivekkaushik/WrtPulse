package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.WifiNetwork
import com.vivekkaushik.wrtpulse.ops.WifiRadio
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the wireless store says (#18), word for word through the English resources: scan
 * failures, the long-press sheet, the review sheet's notes and problems, and radio names in a
 * sentence. Every message with arguments goes through here once, so a format that does not
 * match its arguments fails a test rather than a screen.
 */
class WifiStoreMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    /** Answers every command with [answer]: a result, or an exception to throw. */
    private inner class Scripted(private val answer: () -> ExecResult) :
        RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult = answer()
    }

    private fun store(answer: () -> ExecResult = { ExecResult("", "", 0) }) = WifiStore(Scripted(answer))

    @Test
    fun `a scan that cannot run says why`() = runBlocking {
        val noIface = store { ExecResult("ERR add\n", "", 0) }
        noIface.scan("radio0")
        assertEquals("This radio has no interface to scan with, and one couldn't be created.", noIface.error!!.en())

        val notUp = store { ExecResult("ERR up\n", "", 0) }
        notUp.scan("radio0")
        assertEquals(
            "The scan interface couldn't be brought up — this driver may not run a second interface beside " +
                "a live AP. Scan through an SSID on this radio instead.",
            notUp.error!!.en(),
        )

        val refused = store { ExecResult("scanning\nCommand failed: Not supported (-95)\n", "", 1) }
        refused.scan("radio0")
        assertEquals("Scan failed: Command failed: Not supported (-95)", refused.error!!.en())

        val dropped = store { throw SshException.Timeout("iw scan") }
        dropped.scan("radio0")
        assertEquals("Scan failed: Timed out: iw scan", dropped.error!!.en())
    }

    @Test
    fun `the long-press sheet shows the router's lines, or says the section is empty`() = runBlocking {
        assertEquals("wireless.radio0.channel='6'", store { ExecResult("wireless.radio0.channel='6'\n", "", 0) }.showSection("radio0").en())
        assertEquals("wireless.wwan has no options set.", store().showSection("wwan").en())
    }

    @Test
    fun `the review sheet names what a staged delete costs`() {
        val s = store()
        s.radios.add(WifiRadio("radio0", "2.4G", "6", "HT20", false))
        s.networks.add(WifiNetwork("default_radio0", "radio0", "Casa", "psk2", "secret-key-1", false, mode = "ap", network = "lan"))
        s.networks.add(WifiNetwork("wwan", "radio0", "Upstairs", "psk2", "secret-key-1", false, mode = "sta", network = "wwan"))
        s.zones.add(com.vivekkaushik.wrtpulse.ops.FirewallZone(section = "wan", name = "wan", networks = listOf("wwan")))
        s.stageDelete("default_radio0")
        s.stageDelete("wwan")
        assertEquals(
            setOf(
                "Casa is on the air. Deleting it removes the network and its clients lose it — including this " +
                    "phone, if it is on that SSID.",
                "wwan is this router's upstream link. Deleting it takes the router's internet with it, and " +
                    "everything behind the router loses access.",
                "Deleting wwan leaves network.wwan and its firewall zone behind — remove those by hand if " +
                    "nothing else uses them.",
            ),
            s.deletionNotes().map { it.en() }.toSet(),
        )
    }

    @Test
    fun `a problem names the network it is about`() {
        val s = store()
        s.networks.add(WifiNetwork("default_radio0", "radio0", "Casa", "psk2", "short", false, mode = "ap", network = "lan"))
        assertEquals(listOf("Casa: a WPA password must be 8–63 characters."), s.problems().map { it.en() })
        s.stage("default_radio0", "ssid", "Casa", "")
        assertEquals(listOf("default_radio0: a network needs a name."), s.problems().map { it.en() })
    }

    @Test
    fun `radio names read as a list`() {
        assertEquals("radio0", WifiStore.names(listOf("radio0")).en())
        assertEquals("radio0 and radio1", WifiStore.names(listOf("radio0", "radio1")).en())
        assertEquals("radio0, radio1 and radio2", WifiStore.names(listOf("radio0", "radio1", "radio2")).en())
    }

    @Test
    fun `a draft on radios that are off says nothing will broadcast`() {
        val s = store()
        s.radios.add(WifiRadio("radio0", "2.4G", "6", "HT20", true))
        s.radios.add(WifiRadio("radio1", "5G", "36", "VHT80", true))
        s.addDraft(listOf("radio0", "radio1"), "ap", "Casa", "psk2", "secret-key-1")
        val row = s.interfaceRows().single()
        assertEquals(listOf("radio0 and radio1 off", "nothing will broadcast"), row.detail.map { it.en() })
        assertEquals("2.4G + 5G", row.bands.en())
    }

    @Test
    fun `the mesh backhaul row says where it is managed`() {
        val s = store()
        s.radios.add(WifiRadio("radio1", "5G", "36", "VHT80", false))
        s.networks.add(WifiNetwork("mesh0", "radio1", "", "sae", "k", false, mode = "mesh", network = "lan", meshId = "wrtpulse-mesh"))
        val row = s.interfaceRows().single()
        assertEquals("Mesh link · wrtpulse-mesh", row.ssid.en())
        assertEquals(listOf("802.11s backhaul", "not up", "managed from Network · Mesh"), row.detail.map { it.en() })
    }

    @Test
    fun `the commit line the sheet prints is the command, untranslated`() {
        assertEquals("$ uci commit wireless && wifi reload", store().commitLine())
        assertEquals(Commands.WWAN, store().freeUplinkName())
    }
}
