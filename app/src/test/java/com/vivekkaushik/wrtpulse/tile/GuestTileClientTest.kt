package com.vivekkaushik.wrtpulse.tile

import com.vivekkaushik.wrtpulse.data.GuestStore
import com.vivekkaushik.wrtpulse.data.Journal
import com.vivekkaushik.wrtpulse.data.JournalEntry
import com.vivekkaushik.wrtpulse.data.JournalResult
import com.vivekkaushik.wrtpulse.data.JournalSink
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
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GuestTileClientTest {

    private val target = SshTarget("192.168.1.1", identity = "home")
    private val key = HostKey("ssh-ed25519", "AAAA", "SHA256:pinned")
    private val password: () -> SshAuth = { SshAuth.Password("secret".toCharArray()) }

    private class MemorySink : JournalSink {
        val entries = mutableListOf<JournalEntry>()
        override suspend fun add(entry: JournalEntry) {
            entries += entry
        }
    }

    private fun testJournal(sink: MemorySink) = Journal(
        router = target.pinScope,
        sink = sink,
        scope = CoroutineScope(UnconfinedTestDispatcher()),
        text = { it.en() },
        clock = { 1_000L },
    )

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
        var readResult: ExecResult? = null,
        var writeExit: Int = 0,
        var dropOnWrite: Boolean = false,
        var failReadbacks: Int = 0,
        var readbackExit: Int? = null,
        var readbackError: SshException? = null,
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
                    readResult?.let { return it }
                    if (wrote) {
                        readbackError?.let { throw it }
                        readbackExit?.let { return ExecResult("", "", it) }
                        if (failReadbacks > 0) {
                            failReadbacks--
                            throw SshException.Disconnected(null)
                        }
                    }
                    ExecResult(config(if (enabled) "0" else "1", hasGuest), "", 0)
                }
                command.startsWith("uci batch") -> {
                    wrote = true
                    if (!ignoreWrite && writeExit <= 0) {
                        if (command.contains("disabled='0'")) enabled = true
                        if (command.contains("disabled='1'")) enabled = false
                    }
                    if (dropOnWrite) throw SshException.Disconnected(null)
                    ExecResult("", "", writeExit)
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
    fun `read reports on, off, missing guest network, and treats non-zero exit as unreachable`() = runBlocking {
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

        // Real JSch drop mid-command returns empty stdout with exit -1 — must not be cached as NoGuest.
        val droppedConn = Conn(enabled = true, readResult = ExecResult("", "", -1))
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.Unreachable),
            GuestTileClient(Client(droppedConn)).read(target, password),
        )

        val failedConn = Conn(enabled = true, readResult = ExecResult("", "uci: error", 1))
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.Unreachable),
            GuestTileClient(Client(failedConn)).read(target, password),
        )
    }

    @Test
    fun `toggle flips disabled flag, reflects read-back, and journals result honestly`() = runBlocking {
        val sink = MemorySink()
        val conn = Conn(enabled = false)
        val result = GuestTileClient(Client(conn), readbackDelayMs = 0)
            .toggle(target, password, on = true, journal = testJournal(sink))
        assertEquals(GuestTileState.On("home-guest"), result)
        assertEquals(3, conn.execs.size)
        assertTrue(conn.execs[1].contains("set wireless.wrtpulse_guest.disabled='0'"))
        assertTrue(conn.execs[1].contains("uci commit wireless && wifi reload"))
        assertEquals(GuestStore.READ_COMMAND, conn.execs[2])
        assertEquals(JournalResult.Kept, sink.entries.single().result)
        assertEquals(0, sink.entries.single().exitCode)
        assertTrue(conn.closed)

        // Read-back still shows the old state: tile reports Off and journal records Failed.
        val stuckSink = MemorySink()
        val stuck = Conn(enabled = false, ignoreWrite = true)
        val stuckResult = GuestTileClient(Client(stuck), readbackDelayMs = 0)
            .toggle(target, password, on = true, journal = testJournal(stuckSink))
        assertEquals(GuestTileState.Off("home-guest"), stuckResult)
        assertEquals(JournalResult.Failed, stuckSink.entries.single().result)
        assertEquals(0, stuckSink.entries.single().exitCode)
    }

    @Test
    fun `batch exit -1 triggers read-back and preserves -1 exit code in journal`() = runBlocking {
        val appliedSink = MemorySink()
        val applied = Conn(enabled = false, writeExit = -1)
        assertEquals(
            GuestTileState.On("home-guest"),
            GuestTileClient(Client(applied), readbackDelayMs = 0)
                .toggle(target, password, on = true, journal = testJournal(appliedSink)),
        )
        assertEquals(JournalResult.Kept, appliedSink.entries.single().result)
        assertEquals(-1, appliedSink.entries.single().exitCode)

        val unchangedSink = MemorySink()
        val unchanged = Conn(enabled = false, writeExit = -1, ignoreWrite = true)
        assertEquals(
            GuestTileState.Off("home-guest"),
            GuestTileClient(Client(unchanged), readbackDelayMs = 0)
                .toggle(target, password, on = true, journal = testJournal(unchangedSink)),
        )
        assertEquals(JournalResult.Failed, unchangedSink.entries.single().result)
        assertEquals(-1, unchangedSink.entries.single().exitCode)
    }

    @Test
    fun `batch exit 0 with failed read-back is journaled as Kept unconfirmed, not Failed`() = runBlocking {
        val sink = MemorySink()
        val conn = Conn(enabled = false, writeExit = 0, readbackExit = -1)
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.Unreachable),
            GuestTileClient(Client(conn), readbackDelayMs = 0)
                .toggle(target, password, on = true, journal = testJournal(sink)),
        )
        assertEquals(JournalResult.Kept, sink.entries.single().result)
        assertEquals(0, sink.entries.single().exitCode)
        assertEquals("Command ran, but the confirming re-read failed.", sink.entries.single().readBack)
    }

    @Test
    fun `batch exit 1 fails without reading back and host key error on read-back propagates`() = runBlocking {
        val failSink = MemorySink()
        val failConn = Conn(enabled = false, writeExit = 1)
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.Unreachable),
            GuestTileClient(Client(failConn), readbackDelayMs = 0)
                .toggle(target, password, on = true, journal = testJournal(failSink)),
        )
        assertEquals(2, failConn.execs.size)
        assertEquals(JournalResult.Failed, failSink.entries.single().result)
        assertEquals(1, failSink.entries.single().exitCode)

        val keySink = MemorySink()
        val other = HostKey("ssh-ed25519", "BBBB", "SHA256:other")
        val keyConn = Conn(enabled = false, readbackError = SshException.HostKeyChanged(target, key, other))
        assertEquals(
            GuestTileState.Unavailable(GuestTileReason.KeyChanged),
            GuestTileClient(Client(keyConn), readbackDelayMs = 0)
                .toggle(target, password, on = true, journal = testJournal(keySink)),
        )
        assertEquals(JournalResult.Failed, keySink.entries.single().result)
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

        val deadSink = MemorySink()
        val dead = Conn(enabled = false, dropOnWrite = true, failReadbacks = 10)
        val deadResult = GuestTileClient(Client(dead), readbackDelayMs = 0)
            .toggle(target, password, on = true, journal = testJournal(deadSink))
        assertEquals(GuestTileState.Unavailable(GuestTileReason.Unreachable), deadResult)
        assertEquals(null, deadSink.entries.single().exitCode)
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
