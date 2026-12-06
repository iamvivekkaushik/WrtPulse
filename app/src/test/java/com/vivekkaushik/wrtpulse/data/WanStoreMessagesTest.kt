package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.NETDEV_LINES
import com.vivekkaushik.wrtpulse.ops.PROTO_LS
import com.vivekkaushik.wrtpulse.ops.WAN_DUMP
import com.vivekkaushik.wrtpulse.ops.WAN_FIREWALL_UCI
import com.vivekkaushik.wrtpulse.ops.WAN_NETWORK_UCI
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Internet & WAN says after stop, restart, a test and an apply, word for word (#18). */
class WanStoreMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    /** A router whose writes go through or fail, and whose watcher did or did not roll back. */
    private inner class Router(private val fails: Boolean = false, private val rolledBack: Boolean = false) :
        RouterSession(SshTarget("192.168.1.1"), unusedClient, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult = when {
            command == Commands.WAN_STATE || command == Commands.WAN_CONFIRM -> ExecResult("", "", 0)
            command == Commands.WAN_ROLLBACK_STATE -> ExecResult(if (rolledBack) "rolled-back\n" else "", "", 0)
            fails && command.startsWith("ifdown") -> ExecResult("", "Interface not found", 1)
            fails -> throw SshException.Disconnected()
            else -> ExecResult("", "", 0)
        }
    }

    private fun store(session: RouterSession) = WanStore(session).apply {
        ingest(
            mapOf(
                "net" to WAN_NETWORK_UCI,
                "fw" to WAN_FIREWALL_UCI,
                "dhcp" to "",
                "dump" to WAN_DUMP,
                "links" to NETDEV_LINES,
                "protos" to PROTO_LS,
            )
        )
    }

    @Test
    fun `stop and restart say what happened to the uplink`() = runBlocking {
        val s = store(Router())
        s.stop("wan")
        assertEquals("wan stopped — Start brings it back.", s.notice?.en())
        s.restart("wan")
        assertEquals("wan restarted.", s.notice?.en())
        assertNull(s.error)
    }

    @Test
    fun `a failed ifdown names the command, the uplink and the router's reason`() = runBlocking {
        val s = store(Router(fails = true))
        s.stop("wan")
        assertNull(s.notice)
        assertEquals("ifdown wan failed: `ifdown` exited 1: Interface not found", s.error?.en())
    }

    @Test
    fun `a test that loses the router says so`() = runBlocking {
        val s = store(Router(fails = true))
        s.runTest("wan")
        assertEquals("Test failed: Connection lost", s.error?.en())
    }

    @Test
    fun `an apply the router kept says the rollback is disarmed`() = runBlocking {
        val s = store(Router())
        s.stageMetric("wwan", "5")
        assertTrue(s.apply())
        assertEquals("Applied — rollback disarmed", s.notice?.en())
    }

    @Test
    fun `an apply the router rolled back says so`() = runBlocking {
        val s = store(Router(fails = true, rolledBack = true))
        s.stageMetric("wwan", "5")
        assertFalse(s.apply())
        assertEquals("The router put the old settings back — the app could not reach it in time.", s.notice?.en())
    }

    @Test
    fun `refusals and notes resolve to whole sentences`() {
        val s = store(Router())
        s.stageMtu("9999")
        assertTrue(s.problems().map { it.en() }.contains("9999 is past what the drivers here will take."))
        s.stageMtu("")
        s.stageMac("03:00:00:00:00:01")
        assertTrue(
            s.problems().map { it.en() }
                .contains("03:00:00:00:00:01 is a multicast address — a MAC's first octet has to be even.")
        )
        assertEquals(
            "The internet drops for roughly 20 seconds while the gateway comes back up on the new settings. " +
                "Anything mid-download loses it.",
            s.notes().first().en(),
        )
        assertEquals("up 1 d 01:01", WanStore.uptimeLabel(86_400 + 3_600 + 60).en())
        assertEquals("Static", WanStore.protoLabel("static").en())
        assertEquals("PPPoE", WanStore.protoLabel("pppoe").en())
    }
}
