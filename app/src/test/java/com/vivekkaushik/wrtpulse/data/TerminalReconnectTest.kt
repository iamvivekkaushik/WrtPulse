package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.text.UiText
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

/**
 * A tab whose shell went (#62): Android cuts a backgrounded app's connections within seconds,
 * and the tab used to sit there taking keys and pastes that went nowhere. Now it says so,
 * opens another shell, and the keys that came meanwhile land at that shell's prompt.
 */
class TerminalReconnectTest {

    private val prompt = "root@OpenWrt:~# "
    private val esc = 27.toChar()

    private lateinit var client: ShellOnlyClient

    private fun TestScope.openTerminal(): TerminalSessions {
        client = ShellOnlyClient()
        val session = RouterSession(SshTarget("192.168.1.1"), client, { SshAuth.Password("x".toCharArray()) })
        val sessions = TerminalSessions(session, backgroundScope, testScheduler.timeSource)
        sessions.open()
        runCurrent()
        return sessions
    }

    /** The shell in hand has been up long enough that losing it is not a quick loss. */
    private fun TestScope.upAWhile() {
        advanceTimeBy(TerminalSessions.STEADY)
        runCurrent()
    }

    /** The app goes to the background, the link goes, and the tab is left without a shell. */
    private fun TestScope.lostInBackground(sessions: TerminalSessions, shell: FakeShell) {
        sessions.onBackground()
        shell.drop()
        runCurrent()
    }

    @Test
    fun `a shell the link took is opened again at once while the app is on screen`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print("BusyBox v1.36.1\r\n$prompt")
        upAWhile()
        client.shells[0].drop()
        runCurrent()
        assertEquals(2, client.shells.size)
        assertEquals(TermEngine.Status.Live, engine.status)
        assertNull(engine.error)
        // What the old shell drew stays; the new one starts on a row of its own below it.
        client.shells[1].print(prompt)
        runCurrent()
        assertEquals(listOf("BusyBox v1.36.1", prompt, prompt), engine.text)
    }

    @Test
    fun `a shell lost while the app is away opens again when it comes back`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        lostInBackground(sessions, client.shells[0])
        // No network to open one on until the app is back: the tab says what happened.
        assertEquals(1, client.shells.size)
        assertEquals(TermEngine.Status.Lost, engine.status)
        assertEquals(UiText.res(R.string.net_disconnected), engine.error)
        sessions.onForeground()
        runCurrent()
        assertEquals(2, client.shells.size)
        assertEquals(TermEngine.Status.Live, engine.status)
    }

    /** The report in #62: back from another app, paste, and nothing happened. */
    @Test
    fun `a paste into a tab whose shell went lands at the new shell's prompt`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print(prompt)
        runCurrent()
        lostInBackground(sessions, client.shells[0])
        engine.send("uci show network")
        runCurrent()
        assertEquals(2, client.shells.size)
        val second = client.shells[1]
        // Not typed into the login: the shell would echo it twice, before and after its prompt.
        second.print("BusyBox v1.36.1 built-in shell (ash)\r\n\r\n")
        runCurrent()
        assertTrue(second.written.isEmpty())
        second.print(prompt)
        runCurrent()
        assertEquals(listOf("uci show network"), second.written)
        assertTrue(client.shells[0].written.isEmpty())
    }

    @Test
    fun `keys typed while the new shell logs in follow the held ones in order`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print(prompt)
        runCurrent()
        lostInBackground(sessions, client.shells[0])
        engine.send("ls")
        runCurrent()
        engine.send(" -l")
        val second = client.shells[1]
        second.print(prompt)
        runCurrent()
        assertEquals(listOf("ls -l"), second.written)
        // Held keys gone, the next one goes straight to the shell.
        engine.send("\r")
        runCurrent()
        assertEquals(listOf("ls -l", "\r"), second.written)
    }

    @Test
    fun `held keys go in after a while at a prompt this can't read`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print(prompt)
        runCurrent()
        lostInBackground(sessions, client.shells[0])
        engine.send("uptime")
        runCurrent()
        val second = client.shells[1]
        second.print("$ ")
        runCurrent()
        assertTrue(second.written.isEmpty())
        advanceTimeBy(TermEngine.HELD_WAIT_MS + 1)
        runCurrent()
        assertEquals(listOf("uptime"), second.written)
    }

    /** A password typed for `passwd` must not turn up at a root prompt, let alone run there. */
    @Test
    fun `keys typed for a program that was running are not replayed`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print("${prompt}passwd\r\nChanging password for root\r\nNew password: ")
        runCurrent()
        lostInBackground(sessions, client.shells[0])
        engine.send("hunter2")
        engine.send("\r")
        runCurrent()
        // The keys still bring a shell back; they just don't go into it.
        assertEquals(2, client.shells.size)
        client.shells[1].print(prompt)
        advanceTimeBy(TermEngine.HELD_WAIT_MS + 1)
        runCurrent()
        assertTrue(client.shells[1].written.isEmpty())
    }

    /** As with a paste, nothing held runs itself: Enter waits for the user at the new prompt. */
    @Test
    fun `held keys stop at their first line break`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print(prompt)
        runCurrent()
        lostInBackground(sessions, client.shells[0])
        engine.send("reboot")
        engine.send("\r")
        engine.send("uptime")
        runCurrent()
        client.shells[1].print(prompt)
        runCurrent()
        assertEquals(listOf("reboot"), client.shells[1].written)
    }

    @Test
    fun `keys after one too big to hold are not kept either`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print(prompt)
        runCurrent()
        lostInBackground(sessions, client.shells[0])
        engine.send("echo a")
        engine.send("x".repeat(TermEngine.MAX_HELD))
        engine.send("b")
        runCurrent()
        client.shells[1].print(prompt)
        runCurrent()
        assertEquals(listOf("echo a"), client.shells[1].written)
    }

    @Test
    fun `an exited shell is not reopened on its own, only when typed into`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print(prompt)
        runCurrent()
        client.shells[0].exit()
        runCurrent()
        assertEquals(TermEngine.Status.Exited, engine.status)
        assertNull(engine.error)
        sessions.onBackground()
        sessions.onForeground()
        runCurrent()
        assertEquals(1, client.shells.size)
        engine.send("l")
        runCurrent()
        assertEquals(2, client.shells.size)
        client.shells[1].print(prompt)
        runCurrent()
        assertEquals(listOf("l"), client.shells[1].written)
    }

    /** An unreachable router is not dialled in a loop, and keys aren't stored up for later. */
    @Test
    fun `keys typed while the router can't be reached are dropped with the attempt`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print(prompt)
        upAWhile()
        client.refuse = true
        client.shells[0].drop()
        runCurrent()
        // One try straight away, which failed: the tab waits.
        assertEquals(TermEngine.Status.Lost, engine.status)
        assertEquals(UiText.res(R.string.net_disconnected), engine.error)
        engine.send("x")
        runCurrent()
        assertEquals(TermEngine.Status.Lost, engine.status)
        assertEquals(1, client.shells.size)
        client.refuse = false
        engine.send("y")
        runCurrent()
        assertEquals(2, client.shells.size)
        client.shells[1].print(prompt)
        runCurrent()
        assertEquals(listOf("y"), client.shells[1].written)
    }

    @Test
    fun `reconnect opens another shell for a tab whose shell went`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        upAWhile()
        client.refuse = true
        client.shells[0].drop()
        runCurrent()
        client.refuse = false
        sessions.reconnect(engine)
        runCurrent()
        assertEquals(2, client.shells.size)
        assertEquals(TermEngine.Status.Live, engine.status)
    }

    @Test
    fun `a closed tab is not brought back`() = runTest {
        val sessions = openTerminal()
        val closed = sessions.current!!
        sessions.open()
        runCurrent()
        lostInBackground(sessions, client.shells[0])
        sessions.close(0)
        sessions.onForeground()
        closed.send("x")
        runCurrent()
        assertEquals(2, client.shells.size)
        assertEquals(1, sessions.tabs.size)
    }

    @Test
    fun `closing a tab hangs up its shell, and only its shell`() = runTest {
        val sessions = openTerminal()
        sessions.open()
        runCurrent()
        sessions.close(0)
        runCurrent()
        assertTrue(client.shells[0].closed)
        assertFalse(client.shells[1].closed)
        sessions.closeAll()
        runCurrent()
        assertTrue(client.shells[1].closed)
    }

    /** A router that kills each new shell, or a link that drops each connection, is not spun on. */
    @Test
    fun `a shell that dies as soon as it is up stops being reopened`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        // Each shell dies the moment it is up: one second's wait, then two, then no more.
        client.shells[0].drop()
        runCurrent()
        advanceTimeBy(TerminalSessions.REOPEN_BACKOFF)
        runCurrent()
        client.shells[1].drop()
        runCurrent()
        advanceTimeBy(TerminalSessions.REOPEN_BACKOFF * 2)
        runCurrent()
        assertEquals(3, client.shells.size)
        client.shells[2].drop()
        runCurrent()
        advanceTimeBy(1.minutes)
        runCurrent()
        assertEquals(TerminalSessions.MAX_QUICK_LOSSES, client.shells.size)
        assertEquals(TermEngine.Status.Lost, engine.status)
        // Reconnect still works, by hand.
        sessions.reconnect(engine)
        runCurrent()
        assertEquals(TermEngine.Status.Live, engine.status)
    }

    @Test
    fun `quick losses back off, and a shell that stayed up starts the count again`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].drop()
        runCurrent()
        // The first quick loss waits a little before the next shell.
        assertEquals(1, client.shells.size)
        advanceTimeBy(TerminalSessions.REOPEN_BACKOFF)
        runCurrent()
        assertEquals(2, client.shells.size)
        client.shells[1].drop()
        runCurrent()
        advanceTimeBy(TerminalSessions.REOPEN_BACKOFF * 2)
        runCurrent()
        assertEquals(3, client.shells.size)
        // This one stays up, so losing it is the ordinary case again: reopened at once.
        upAWhile()
        client.shells[2].drop()
        runCurrent()
        assertEquals(4, client.shells.size)
        assertEquals(TermEngine.Status.Live, engine.status)
    }

    /** A write that fails while reads still block would otherwise leave the tab dead for good. */
    @Test
    fun `a write that fails hangs up, and the key waits for the next shell`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print(prompt)
        upAWhile()
        client.shells[0].failWrites = true
        engine.send("u")
        runCurrent()
        assertEquals(2, client.shells.size)
        client.shells[1].print(prompt)
        runCurrent()
        assertEquals(listOf("u"), client.shells[1].written)
    }

    /** The dying session still says it is connected while it closes its channels. */
    @Test
    fun `a shell reopened on a dying connection dials a new one`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        upAWhile()
        client.staleShells = 1
        client.shells[0].drop()
        runCurrent()
        assertEquals(2, client.connects)
        assertEquals(2, client.shells.size)
        assertEquals(TermEngine.Status.Live, engine.status)
    }

    /** `top` or an arrowed-up cursor leaves rows below it; the new login goes under them all. */
    @Test
    fun `the new shell starts below everything the old one drew`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print("a\r\nb\r\nc$esc[2A")
        runCurrent()
        lostInBackground(sessions, client.shells[0])
        sessions.onForeground()
        runCurrent()
        client.shells[1].print(prompt)
        runCurrent()
        assertEquals(listOf("a", "b", "c", prompt), engine.text)
    }
}
