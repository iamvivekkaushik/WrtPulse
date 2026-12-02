package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A PTY as far as the terminal sees one: what was written to it, and output the test pushes. */
private class FakeShell : SshShell {
    val written = mutableListOf<String>()
    private val out = Channel<String>(Channel.UNLIMITED)
    override val output: Flow<String> = out.receiveAsFlow()
    override suspend fun write(text: String) {
        written += text
    }
    override suspend fun resize(cols: Int, rows: Int) = Unit
    override fun close() {
        out.close()
    }

    /** The router prints [text]. */
    fun print(text: String) {
        out.trySend(text)
    }
}

/** Every shell the terminal opens is a fresh [FakeShell], kept in [shells] in order. */
private class ShellOnlyClient : SshClient {
    val shells = mutableListOf<FakeShell>()
    override suspend fun probeHostKey(target: SshTarget): HostKey = error("unused")
    override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
        object : SshConnection {
            override val target = target
            override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
            override val isConnected = true
            override suspend fun exec(command: String, timeoutMs: Long): ExecResult = error("no exec in a shell test")
            override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult =
                error("no exec in a shell test")
            override suspend fun ping(): Long = 1
            override fun stream(command: String): Flow<String> = emptyFlow()
            override suspend fun openShell(cols: Int, rows: Int): SshShell = FakeShell().also { shells += it }
            override fun close() = Unit
        }
}

/**
 * The drawer's two gestures and the session's recent list, end to end through
 * [TerminalSessions] and a real [TermEngine]: the bytes that reach the PTY, and what is noted.
 */
class TerminalSnippetsTest {

    private val prompt = "root@OpenWrt:~# "

    private lateinit var client: ShellOnlyClient

    private fun TestScope.openTerminal(): Pair<TerminalSessions, FakeShell> {
        client = ShellOnlyClient()
        val session = RouterSession(SshTarget("192.168.1.1"), client, { SshAuth.Password("x".toCharArray()) })
        val sessions = TerminalSessions(session, backgroundScope)
        sessions.open()
        runCurrent()
        return sessions to client.shells.single()
    }

    /** One key as the keyboard sends it, echoed back by the line editor. */
    private suspend fun TestScope.type(sessions: TerminalSessions, shell: FakeShell, text: String) {
        for (ch in text) {
            sessions.current!!.send(ch.toString())
            shell.print(ch.toString())
            runCurrent()
        }
    }

    @Test
    fun `a tap types the snippet at the cursor and never presses enter`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print(prompt)
        runCurrent()
        assertTrue(sessions.insert("logread -e dropbear\n| tail -n5\n"))
        runCurrent()
        assertEquals(listOf("logread -e dropbear | tail -n5"), shell.written)
        assertTrue(shell.written.none { '\r' in it || '\n' in it })
        assertTrue(sessions.recents.isEmpty())
    }

    /** A tap only types, so it works anywhere — even where a hold would be refused. */
    @Test
    fun `a tap types into a running program too`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print("Changing password for root\r\nNew password: ")
        runCurrent()
        assertTrue(sessions.insert("uptime"))
        runCurrent()
        assertEquals(listOf("uptime"), shell.written)
    }

    /** Text already at the prompt is killed first; without that, "ls" would run as "lsuptime". */
    @Test
    fun `a hold clears what is typed, then runs the snippet`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print(prompt)
        runCurrent()
        type(sessions, shell, "ls")
        shell.written.clear()
        assertTrue(sessions.run("uptime"))
        runCurrent()
        assertEquals(listOf("\u0005\u0015uptime\r"), shell.written)
        assertEquals(listOf("uptime"), sessions.recents)
    }

    @Test
    fun `a hold at a password prompt sends nothing`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print("${prompt}passwd\r\nChanging password for root\r\nNew password: ")
        runCurrent()
        assertFalse(sessions.run("uptime"))
        runCurrent()
        assertTrue(shell.written.isEmpty())
        assertTrue(sessions.recents.isEmpty())
    }

    @Test
    fun `a hold while a program runs sends nothing`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print("${prompt}logread -f\r\nMon Dec  2 20:51:07 2026 daemon.info dnsmasq[1]: started\r\n")
        runCurrent()
        assertFalse(sessions.run("df -h /overlay"))
        runCurrent()
        assertTrue(shell.written.isEmpty())
    }

    /** The grid still shows the last prompt after the shell went away; that is no prompt to run at. */
    @Test
    fun `a hold in a tab whose shell has gone sends nothing`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print(prompt)
        runCurrent()
        shell.close()
        runCurrent()
        assertEquals(prompt, sessions.current!!.promptLine()?.prompt)
        assertFalse(sessions.run("uptime"))
        runCurrent()
        assertTrue(shell.written.isEmpty())
        assertTrue(sessions.recents.isEmpty())
    }

    @Test
    fun `a hold with nothing to run sends nothing`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print(prompt)
        runCurrent()
        assertFalse(sessions.run(" \n "))
        runCurrent()
        assertTrue(shell.written.isEmpty())
    }

    /** The drawer asks this before it puts a question to the user; it sends nothing itself. */
    @Test
    fun `a hold may run at the prompt, not at a password prompt`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print(prompt)
        runCurrent()
        assertTrue(sessions.canRun())
        shell.print("passwd\r\nChanging password for root\r\nNew password: ")
        runCurrent()
        assertFalse(sessions.canRun())
        assertTrue(shell.written.isEmpty())
    }

    @Test
    fun `no hold may run once the shell has gone`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print(prompt)
        runCurrent()
        shell.close()
        runCurrent()
        assertFalse(sessions.canRun())
    }

    @Test
    fun `enter at the prompt adds the command to the session's recents`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print(prompt)
        runCurrent()
        type(sessions, shell, "ifstatus wan | head -n5")
        sessions.current!!.send("\r")
        shell.print("\r\n{\r\n\t\"up\": true,\r\n$prompt")
        runCurrent()
        type(sessions, shell, "uptime")
        sessions.current!!.send("\r")
        // Noted when the shell answers the Enter, not before.
        assertEquals(listOf("ifstatus wan | head -n5"), sessions.recents)
        shell.print("\r\n 22:48:36 up 22 days, 21:42,  load average: 0.04, 0.06, 0.02\r\n$prompt")
        runCurrent()
        assertEquals(listOf("uptime", "ifstatus wan | head -n5"), sessions.recents)
    }

    @Test
    fun `a password typed at the prompt that asked for it is not noted`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print(prompt)
        runCurrent()
        type(sessions, shell, "passwd")
        sessions.current!!.send("\r")
        shell.print("\r\nChanging password for root\r\nNew password: ")
        runCurrent()
        // No echo while a password is typed; the router's newline after it comes back first.
        "s3cret!".forEach { sessions.current!!.send(it.toString()) }
        shell.print("\r\nRetype password: ")
        runCurrent()
        sessions.current!!.send("\r")
        runCurrent()
        assertEquals(listOf("passwd"), sessions.recents)
        assertTrue(sessions.recents.none { "s3cret" in it })
    }

    /** Recents belong to the router's session: a new one starts empty. */
    @Test
    fun `recents are kept per session, in memory`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print(prompt)
        runCurrent()
        assertTrue(sessions.run("uptime"))
        assertEquals(listOf("uptime"), sessions.recents)
        val (fresh, _) = openTerminal()
        assertTrue(fresh.recents.isEmpty())
    }

    /** Every tab's commands land in the one list. */
    @Test
    fun `a second tab adds to the same recents`() = runTest {
        val (sessions, shell) = openTerminal()
        shell.print(prompt)
        runCurrent()
        assertTrue(sessions.run("uptime"))
        sessions.open()
        runCurrent()
        val second = client.shells[1]
        second.print(prompt)
        runCurrent()
        assertTrue(sessions.run("df -h /overlay"))
        runCurrent()
        assertEquals(listOf("\u0005\u0015df -h /overlay\r"), second.written)
        assertEquals(listOf("df -h /overlay", "uptime"), sessions.recents)
    }
}
