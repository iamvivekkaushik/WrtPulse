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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tab whose shell went (#62): Android cuts a backgrounded app's connections within seconds,
 * and the tab used to sit there taking keys and pastes that went nowhere. Now it says so,
 * opens another shell, and the keys that came meanwhile land at that shell's prompt.
 */
class TerminalReconnectTest {

    private val prompt = "root@OpenWrt:~# "

    private lateinit var client: ShellOnlyClient

    private fun TestScope.openTerminal(): TerminalSessions {
        client = ShellOnlyClient()
        val session = RouterSession(SshTarget("192.168.1.1"), client, { SshAuth.Password("x".toCharArray()) })
        val sessions = TerminalSessions(session, backgroundScope)
        sessions.open()
        runCurrent()
        return sessions
    }

    @Test
    fun `a shell the link took is opened again at once while the app is on screen`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print("BusyBox v1.36.1\r\n$prompt")
        runCurrent()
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
        sessions.onBackground()
        client.shells[0].drop()
        runCurrent()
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
        sessions.onBackground()
        client.shells[0].drop()
        runCurrent()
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
        sessions.onBackground()
        client.shells[0].drop()
        runCurrent()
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
        sessions.onBackground()
        client.shells[0].drop()
        runCurrent()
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

    @Test
    fun `an exited shell is not reopened on its own, only when typed into`() = runTest {
        val sessions = openTerminal()
        val engine = sessions.current!!
        client.shells[0].print(prompt)
        runCurrent()
        client.shells[0].close()
        runCurrent()
        assertEquals(TermEngine.Status.Exited, engine.status)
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
        sessions.onBackground()
        client.shells[0].drop()
        runCurrent()
        sessions.close(0)
        sessions.onForeground()
        closed.send("x")
        runCurrent()
        assertEquals(2, client.shells.size)
        assertEquals(1, sessions.tabs.size)
    }
}
