package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.FIREWALL_UCI
import com.vivekkaushik.wrtpulse.ops.SchedWindow
import com.vivekkaushik.wrtpulse.ops.Schedules
import com.vivekkaushik.wrtpulse.ops.Upnp
import com.vivekkaushik.wrtpulse.ops.WanReach
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** What Firewall & security and UPnP say, word for word (#18), where no other test reads it. */
class FirewallMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    /** A router whose every command fails: the link is gone. */
    private inner class Gone : RouterSession(SshTarget("192.168.1.1"), unusedClient, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult = throw SshException.Disconnected()
    }

    private fun store(session: RouterSession = RouterSession(SshTarget("192.168.1.1"), unusedClient, { error("unused") })) =
        FirewallStore(session).apply {
            ingest(
                mapOf(
                    "firewall" to FIREWALL_UCI,
                    "engine" to "fw4",
                    "listen" to "0.0.0.0:22\n0.0.0.0:80\n",
                    "leases" to "",
                )
            )
        }

    @Test
    fun `a forward onto a port the router listens on says whose port it is`() {
        val s = store()
        assertEquals(
            "Port 22 is the router's own SSH (Dropbear). Forwarding it will lock this app out — pick another external port.",
            s.forwardProblem(s.newForwardDraft().copy(srcPort = "22", destIp = "192.168.1.5"))?.en(),
        )
        assertEquals(
            "Port 80 is one the router itself listens on — forwarding it takes it from the router.",
            s.portTaken(80).en(),
        )
        assertEquals("External port has to be 1–65535.", s.forwardProblem(s.newForwardDraft().copy(srcPort = "0"))?.en())
    }

    @Test
    fun `a schedule window that can't be written is named with its client`() {
        val s = store()
        s.clientName = { "kids-tablet" }
        s.stageSchedule("aa:5c:1e:88:04:2b", listOf(SchedWindow(1, "", setOf("Mon"), "21:00", "21:00")))
        assertEquals(listOf("kids-tablet · window 1: From and to are the same time."), s.problems().map { it.en() })
        assertEquals(
            "The name can hold letters, digits, spaces and - _ . , : + & ( ) /, up to ${Schedules.LABEL_MAX}.",
            Schedules.problem(SchedWindow(1, "a\"b", setOf("Mon"), "21:00", "07:00"))?.en(),
        )
    }

    @Test
    fun `an apply whose link drops keeps the transport's words and nothing staged is lost`() = runBlocking {
        val s = store(Gone())
        s.setDefaultFlag("syn_flood", !s.defaults().synFlood)
        assertFalse(s.apply())
        assertEquals(SshException.Disconnected().message, s.error?.en())
        assertEquals(1, s.pendingCount)
    }

    @Test
    fun `the WAN note says why no mapping can be reached, one sentence per reason`() {
        assertEquals(
            "The WAN address is CGNAT (100.64.0.0/10): ports mapped here can't be reached from the internet, and miniupnpd refuses to map any.",
            WanReach.CGNAT.wanNote.en(),
        )
        assertEquals(
            "external_ip is private (RFC 1918): miniupnpd refuses it and doesn't start, so no device can map a port.",
            WanReach.PRIVATE.externalNote.en(),
        )
        assertEquals("expired, miniupnpd drops it next", Upnp.expiryLabel(com.vivekkaushik.wrtpulse.ops.UpnpLease("TCP", 1, "192.168.1.2", 1, 5, ""), 10).en())
    }
}
