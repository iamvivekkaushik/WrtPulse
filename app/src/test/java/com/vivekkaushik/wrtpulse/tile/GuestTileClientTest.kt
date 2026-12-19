package com.vivekkaushik.wrtpulse.tile

import com.vivekkaushik.wrtpulse.data.GuestStore
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.GuestTileReason
import com.vivekkaushik.wrtpulse.ops.GuestTileState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestTileClientTest {

    private val target = SshTarget("192.168.1.1", identity = "home")
    private val key = HostKey("ssh-ed25519", "AAAA", "SHA256:pinned")
    private val password: () -> SshAuth = { SshAuth.Password("secret".toCharArray()) }

    private fun config(disabled: String?, hasGuest: Boolean = true): String = buildString {
        appendLine("${Commands.SECTION} wireless")
        appendLine("wireless.radio0=wifi-device")
        appendLine("wireless.radio0.band='2g'")
        if (hasGuest) {
            appendLine("wireless.wrtpulse_guest=wifi-iface")
            appendLine("wireless.wrtpulse_guest.device='radio0'")
            appendLine("wireless.wrtpulse_guest.mode='ap'")
            appendLine("wireless.wrtpulse_guest.ssid='home-guest'")
            appendLine("wireless.wrtpulse_guest.network='wrtpulse_guest'")
            appendLine("wireless.wrtpulse_guest.encryption='psk2'")
            appendLine("wireless.wrtpulse_guest.key='hunter22'")
            if (disabled != null) appendLine("wireless.wrtpulse_guest.disabled='$disabled'")
        }
        appendLine("${Commands.SECTION} network")
        appendLine("network.lan=interface")
        appendLine("network.lan.ipaddr='192.168.1.1'")
        appendLine("${Commands.SECTION} firewall")
        if (hasGuest) {
            appendLine("firewall.wrtpulse_guest=zone")
            appendLine("firewall.wrtpulse_guest.name='guest'")
            appendLine("firewall.wrtpulse_guest.network='wrtpulse_guest'")
        }
    }

    private inner class Conn(
        var enabled: Boolean,
        val hasGuest: Boolean = true,
        var dropOnWrite: Boolean = false,
        var failReadbacks: Int = 0,
        var ignoreWrite: Boolean = false,
    ) : SshConnection {
        val execs = mutableListOf<String>()
        var closed = false
        override val target = this@GuestTileClientTest.target
        override val hostKey = key
        override val isConnected get() = !closed
        private var wrote = false

        override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
            execs += command
            return when {
                command == GuestStore.READ_COMMAND -> {
                    if (wrote && failReadbacks > 0) {
                        failReadbacks--
                        throw SshException.Disconnected(null)
                    }
                    ExecResult(config(if (enabled) "0" else "1", hasGuest), "", 0)
                }
                command.startsWith("uci batch") -> {
                    wrote = true
                    if (!ignoreWrite) {
                        if (command.contains("disabled='0'")) enabled = true
                        if (command.contains("disabled='1'")) enabled = false
                    }
                    if (dropOnWrite) throw SshException.Disconnected(null)
                    ExecResult("", "", 0)
                }
                else -> error("unexpected command: $command")
            }
        }

        override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = error("unused")
        override suspend fun ping(): Long = 1
        override fun stream(command: String): Flow<String> = emptyFlow()
        override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
        override fun close() { closed = true }
    }

    private inner class Client(
        val conn: Conn,
        val fail: SshException? = null,
    ) : SshClient {
        var authUsed = 0
        override suspend fun probeHostKey(target: SshTarget) = key
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection {
            fail?.let { throw it }
            authUsed++
            return conn
        }
    }

    @Test
    fun `read reports on, off, and missing guest network then disconnects`() = runBlocking {
        val onConn = Conn(enabled = true)
        assertEquals(GuestTileState.On("home-guest"), GuestTileClient(Client(onConn)).read(target, password))
        assertEquals(listOf(GuestStore.READ_COMMAND), onConn.execs)
        assertTrue(onConn.closed)

        val offConn = Conn(enabled = false)
        assertEquals(GuestTileState.Off("home-guest"), GuestTileClient(Client(offConn)).read(target, password))
        assertTrue(offConn.closed)

        val noneConn = Conn(enabled = false, hasGuest = false)
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.NoGuest),
            GuestTileClient(Client(noneConn)).read(target, password),
        )
        assertTrue(noneConn.closed)
    }

    @Test
    fun `toggle flips disabled flag and returns what the router reads back`() = runBlocking {
        val conn = Conn(enabled = false)
        val result = GuestTileClient(Client(conn), readbackDelayMs = 0)
            .toggle(target, password, on = true)
        assertEquals(GuestTileState.On("home-guest"), result)
        assertEquals(3, conn.execs.size)
        assertTrue(conn.execs[1].contains("set wireless.wrtpulse_guest.disabled='0'"))
        assertTrue(conn.execs[1].contains("uci commit wireless && wifi reload"))
        assertEquals(GuestStore.READ_COMMAND, conn.execs[2])
        assertTrue(conn.closed)

        // If the router still reads back disabled, the tile reports Off instead of assuming On.
        val stuck = Conn(enabled = false, ignoreWrite = true)
        val stuckResult = GuestTileClient(Client(stuck), readbackDelayMs = 0)
            .toggle(target, password, on = true)
        assertEquals(GuestTileState.Off("home-guest"), stuckResult)
    }

    @Test
    fun `toggle skips write when router is already in target state or lacks guest network`() = runBlocking {
        val alreadyOn = Conn(enabled = true)
        assertEquals(
            GuestTileState.On("home-guest"),
            GuestTileClient(Client(alreadyOn), readbackDelayMs = 0).toggle(target, password, on = true),
        )
        assertEquals(listOf(GuestStore.READ_COMMAND), alreadyOn.execs)

        val noGuest = Conn(enabled = false, hasGuest = false)
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.NoGuest),
            GuestTileClient(Client(noGuest), readbackDelayMs = 0).toggle(target, password, on = true),
        )
        assertEquals(listOf(GuestStore.READ_COMMAND), noGuest.execs)
    }

    @Test
    fun `toggle retries read-back after wifi reload drops the link`() = runBlocking {
        val conn = Conn(enabled = false, dropOnWrite = true, failReadbacks = 1)
        val result = GuestTileClient(Client(conn), readbackDelayMs = 0)
            .toggle(target, password, on = true)
        assertEquals(GuestTileState.On("home-guest"), result)
        assertTrue(conn.closed)

        val dead = Conn(enabled = false, dropOnWrite = true, failReadbacks = 10)
        val deadResult = GuestTileClient(Client(dead), readbackDelayMs = 0)
            .toggle(target, password, on = true)
        assertEquals(GuestTileState.Unavailable(GuestTileReason.Unreachable), deadResult)
        assertTrue(dead.closed)
    }

    @Test
    fun `host-key, auth, unreachable and missing credential failures stop cleanly`() = runBlocking {
        val other = HostKey("ssh-ed25519", "BBBB", "SHA256:other")
        val changedClient = Client(Conn(true), SshException.HostKeyChanged(target, key, other))
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.KeyChanged),
            GuestTileClient(changedClient).toggle(target, password, on = false),
        )
        assertEquals(0, changedClient.authUsed)

        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.NotPinned),
            GuestTileClient(Client(Conn(true), SshException.UnknownHostKey(target, key))).read(target, password),
        )
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.AuthRefused),
            GuestTileClient(Client(Conn(true), SshException.AuthFailed(target))).read(target, password),
        )
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.Unreachable),
            GuestTileClient(Client(Conn(true), SshException.Unreachable(target, null))).read(target, password),
        )
        val noCredClient = Client(Conn(true))
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.NoCredential),
            GuestTileClient(noCredClient).read(target, null),
        )
        assertEquals(0, noCredClient.authUsed)
    }
}
