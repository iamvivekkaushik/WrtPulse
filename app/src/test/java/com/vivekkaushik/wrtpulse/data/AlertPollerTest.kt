package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DialOutcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The background check's dial: a host-key problem ends it before any credential is used, and
 * nothing it runs is anything but the read-only poll (and owut's check, when due).
 */
class AlertPollerTest {

    private val target = SshTarget("192.168.2.1", identity = "home")
    private val key = HostKey("ssh-ed25519", "AAAA", "SHA256:pinned")

    private inner class Conn : SshConnection {
        val execs = mutableListOf<String>()
        var closed = false
        override val target = this@AlertPollerTest.target
        override val hostKey = key
        override val isConnected get() = !closed
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
            execs += command
            return when (command) {
                Commands.ALERT_POLL -> ExecResult("${Commands.SECTION} tool\nowut\n", "", 0)
                Commands.UPGRADE_CHECK -> ExecResult(
                    "Version-from    25.12.5 r1\nVersion-to      26.03.1 r2\nIt is safe to proceed with an upgrade\n", "", 0,
                )
                else -> error("unexpected command: $command")
            }
        }
        override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = error("no stdin writes")
        override suspend fun ping(): Long = 1
        override fun stream(command: String): Flow<String> = emptyFlow()
        override suspend fun openShell(cols: Int, rows: Int): SshShell = error("no shell")
        override fun close() { closed = true }
    }

    private inner class Client(val fail: SshException? = null) : SshClient {
        val conn = Conn()
        var authUsed = 0
        override suspend fun probeHostKey(target: SshTarget) = key
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection {
            // As JschSshClient: the host key is judged in the key exchange, before auth.
            fail?.let { throw it }
            authUsed++
            return conn
        }
    }

    private val password: () -> SshAuth = { SshAuth.Password("secret".toCharArray()) }

    @Test
    fun `an answer runs the poll, and only the poll, then hangs up`() = runBlocking {
        val c = Client()
        val p = AlertPoller(c).poll(target, password, null, { 1_000L })
        assertTrue(p.outcome is DialOutcome.Answered)
        assertEquals(listOf(Commands.ALERT_POLL), c.conn.execs)
        assertTrue(c.conn.closed)
        assertFalse(p.firmwareAsked)
    }

    @Test
    fun `owut's check runs only when due`() = runBlocking {
        val c = Client()
        val p = AlertPoller(c).poll(target, password, null, { 1_000L }) { snap -> snap.owut == true }
        assertEquals(listOf(Commands.ALERT_POLL, Commands.UPGRADE_CHECK), c.conn.execs)
        assertTrue(p.firmwareAsked)
        assertEquals("26.03.1 r2", p.firmware?.versionTo)
    }

    @Test
    fun `a changed host key stops the dial and names the key`() = runBlocking {
        val presented = HostKey("ssh-ed25519", "BBBB", "SHA256:other")
        val c = Client(SshException.HostKeyChanged(target, key, presented))
        val p = AlertPoller(c).poll(target, password, null, { 1_000L })
        assertEquals(DialOutcome.KeyChanged("SHA256:other"), p.outcome)
        assertEquals(0, c.authUsed)
        assertTrue(c.conn.execs.isEmpty())
    }

    @Test
    fun `a key with no pin is not trusted from the background`() = runBlocking {
        val c = Client(SshException.UnknownHostKey(target, key))
        assertEquals(DialOutcome.NotPinned, AlertPoller(c).poll(target, password, null, { 1_000L }).outcome)
        assertTrue(c.conn.execs.isEmpty())
    }

    @Test
    fun `a refused sign-in and silence are told apart`() = runBlocking {
        assertEquals(
            DialOutcome.AuthRejected,
            AlertPoller(Client(SshException.AuthFailed(target))).poll(target, password, null, { 1_000L }).outcome,
        )
        val silent = AlertPoller(Client(SshException.Unreachable(target, null))).poll(target, password, null, { 1_000L }).outcome
        assertTrue(silent is DialOutcome.Silent)
    }

    @Test
    fun `no saved sign-in means no dial at all`() = runBlocking {
        val c = Client()
        assertEquals(DialOutcome.NoCredential, AlertPoller(c).poll(target, null, null, { 1_000L }).outcome)
        assertEquals(0, c.authUsed)
    }
}
