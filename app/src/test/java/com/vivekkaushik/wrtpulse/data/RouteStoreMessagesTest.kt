package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.IP_ROUTE_V4
import com.vivekkaushik.wrtpulse.ops.IP_ROUTE_V6
import com.vivekkaushik.wrtpulse.ops.ROUTES_DUMP
import com.vivekkaushik.wrtpulse.ops.ROUTES_NETWORK_UCI
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the static-routes screen says after an apply, word for word (#18). */
class RouteStoreMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    /** A router whose batch either goes through or fails, and whose watcher did or did not roll back. */
    private inner class Router(private val batchFails: Boolean, private val rolledBack: Boolean) :
        RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult = when (command) {
            Commands.ROUTES_STATE, Commands.WAN_CONFIRM -> ExecResult("", "", 0)
            Commands.WAN_ROLLBACK_STATE -> ExecResult(if (rolledBack) "rolled-back\n" else "", "", 0)
            else -> if (batchFails) throw SshException.Disconnected() else ExecResult("", "", 0)
        }
    }

    private fun store(session: RouterSession) = RouteStore(session).apply {
        ingest(mapOf("net" to ROUTES_NETWORK_UCI, "dump" to ROUTES_DUMP, "v4" to IP_ROUTE_V4, "v6" to IP_ROUTE_V6))
        assertNull(stageRoute(newDraft().copy(target = "10.99.0.0/24", iface = "lan")))
    }

    @Test
    fun `an apply the router kept says the rollback is disarmed`() = runBlocking {
        val s = store(Router(batchFails = false, rolledBack = false))
        assertTrue(s.apply())
        assertEquals("Applied — rollback disarmed", s.notice?.en())
        assertNull(s.error)
    }

    @Test
    fun `an apply the router rolled back says so`() = runBlocking {
        val s = store(Router(batchFails = true, rolledBack = true))
        assertFalse(s.apply())
        assertTrue(s.rolledBack)
        assertEquals("The router put the old routes back — the app could not reach it in time.", s.notice?.en())
        // The rollback reverts the staged work, and the error with it: the notice is the news.
        assertNull(s.error)
    }

    @Test
    fun `a failed apply that was not rolled back leaves only the reason`() = runBlocking {
        val s = store(Router(batchFails = true, rolledBack = false))
        assertFalse(s.apply())
        assertFalse(s.rolledBack)
        assertNull(s.notice)
        assertEquals("Connection lost", s.error?.en())
    }

    @Test
    fun `every refusal resolves to a whole sentence`() {
        val s = store(Router(batchFails = false, rolledBack = false))
        val d = s.newDraft().copy(target = "10.99.0.0/24", iface = "lan")
        assertEquals("'x' is not an MTU.", s.routeProblem(d.copy(mtu = "x"))?.en())
        assertEquals("9999 is past what the drivers here will take.", s.routeProblem(d.copy(mtu = "9999"))?.en())
        assertEquals("'bogus' is not a route type.", s.routeProblem(d.copy(type = "bogus"))?.en())
        assertEquals(
            "A route needs a destination — 2001:db8::/32, or ::/0 for everything.",
            s.routeProblem(d.copy(ipv6 = true, target = ""))?.en(),
        )
        assertEquals(
            "'2001:db8::/129' is not an IPv6 prefix — 2001:db8::/32, or ::/0 for everything.",
            s.routeProblem(d.copy(ipv6 = true, target = "2001:db8::/129", iface = "wan"))?.en(),
        )
        assertEquals("'fe80::zz' is not an IPv6 address.", s.routeProblem(d.copy(ipv6 = true, target = "::/0", iface = "wan", gateway = "fe80::zz"))?.en())
    }
}
