package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshTarget
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reading the command off the screen at Enter. The rows here are what busybox ash really
 * draws: OpenWrt's `\u@\h:\w\$ ` prompt, and CR CR LF where it wraps a long command itself
 * (see TermEngineTest's capture from the user's router).
 */
class ShellPromptTest {

    private val prompt = "root@OpenWrt:~# "

    @Test
    fun `the command is what follows OpenWrt's prompt`() {
        assertEquals(ShellPrompt.Line(prompt, "uptime"), ShellPrompt.parse("${prompt}uptime"))
        assertEquals("ls", ShellPrompt.parse("root@gw:/tmp/my dir# ls")?.command)
        assertEquals("id", ShellPrompt.parse("user@gw-2.lan:~\$ id")?.command)
        assertEquals("echo a # b", ShellPrompt.parse("root@gw:~# echo a # b")?.command)
        assertEquals("", ShellPrompt.parse(prompt)?.command)
    }

    /** Never read what is typed at a prompt that isn't the shell's. */
    @Test
    fun `password and other prompts are not the shell's`() {
        listOf(
            "Password: ",
            "New password: ",
            "Retype password: ",
            "root@192.168.1.5's password: ",
            "Enter passphrase for key '/root/.ssh/id_dropbear': ",
            "login: ",
            "> echo done'",
            "Do you want to continue? [Y/n] ",
            "OpenWrt> uptime",
            " 14:02:11 up 18 days,  4:12,  load average: 0.42, 0.38, 0.31",
            "",
        ).forEach { line -> assertNull(line, ShellPrompt.parse(line)) }
    }

    @Test
    fun `a command the shell wrapped is joined back together`() {
        val rows = listOf("${prompt}logread -e dropbear | grep -i 'b", "ad password'")
        assertEquals(48, rows[0].length)
        val line = ShellPrompt.lineAt(rows, cursor = 1, cols = 48)
        assertEquals("logread -e dropbear | grep -i 'bad password'", line?.command)
    }

    /** Arrowed left into the first row of a wrapped command, the rest is still below. */
    @Test
    fun `the cursor can sit on any row of a wrapped command`() {
        val rows = listOf("${prompt}logread -e dropbear | grep -i 'b", "ad password'")
        assertEquals("logread -e dropbear | grep -i 'bad password'", ShellPrompt.lineAt(rows, 0, 48)?.command)
    }

    /**
     * A command typed exactly to the edge leaves the cursor on an empty row below it, still at
     * the prompt. (Once its Enter has gone out, the terminal stops counting that row as a
     * prompt: see TerminalSnippetsTest.)
     */
    @Test
    fun `a command that fills the row exactly is read from the row above`() {
        val command = "ls -la /etc/config /tmp /overlay"
        assertEquals(48, (prompt + command).length)
        val rows = listOf(prompt + command, "")
        assertEquals(command, ShellPrompt.lineAt(rows, cursor = 1, cols = 48)?.command)
    }

    /** Only a row exactly as wide as the screen runs on into the next; a wider one was drawn before a resize. */
    @Test
    fun `rows drawn wider before a resize are not joined`() {
        val entry = "Wed Dec  2 20:51:07 2026 daemon.info dnsmasq-dhcp[1]: DHCPACK(br-lan) 192.168.1.34"
        val rows = listOf("${prompt}logread -f -e dnsmasq-dhcp | grep -v DHCPREQUEST", entry, entry, "")
        assertNull(ShellPrompt.lineAt(rows, cursor = 3, cols = 48))
        assertNull(ShellPrompt.lineAt(rows, cursor = 1, cols = 48))
    }

    @Test
    fun `a full-width line of output above the prompt is not part of it`() {
        val rows = listOf("x".repeat(48), "${prompt}uptime")
        assertEquals("uptime", ShellPrompt.lineAt(rows, cursor = 1, cols = 48)?.command)
    }

    @Test
    fun `output under a full-width row is no command`() {
        val rows = listOf("x".repeat(48), "more output")
        assertNull(ShellPrompt.lineAt(rows, cursor = 1, cols = 48))
    }

    /** A deep working directory wraps the prompt itself. */
    @Test
    fun `a prompt that wraps is still found`() {
        val first = "root@OpenWrt:/" + "a".repeat(34)
        assertEquals(48, first.length)
        val rows = listOf(first, "/www# uptime")
        assertEquals("uptime", ShellPrompt.lineAt(rows, cursor = 1, cols = 48)?.command)
    }

    @Test
    fun `a cursor off the screen reads nothing`() {
        assertNull(ShellPrompt.lineAt(listOf("${prompt}uptime"), cursor = 3, cols = 48))
        assertNull(ShellPrompt.lineAt(emptyList(), cursor = 0, cols = 48))
    }
}

/**
 * The same reading, on the terminal's own grid fed the bytes ash sends. Enter takes the line
 * as it stands; the shell's next newline settles it.
 */
class TermEnginePromptTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    private fun engine(): Pair<TermEngine, MutableList<String>> {
        val e = TermEngine(RouterSession(SshTarget("t"), unusedClient, { error("unused") }))
        val seen = mutableListOf<String>()
        e.onCommand = { seen += it }
        return e to seen
    }

    private val prompt = "root@OpenWrt:~# "

    @Test
    fun `enter notes the command once the shell answers it`() = runTest {
        val (e, seen) = engine()
        e.feed("BusyBox v1.36.1 (2026-11-02) built-in shell (ash)\r\n\r\n$prompt")
        e.feed("df -h /overlay")
        e.send("\r")
        assertTrue(seen.isEmpty())
        e.feed("\r\nFilesystem                Size      Used Available Use% Mounted on\r\n")
        assertEquals(listOf("df -h /overlay"), seen)
    }

    /** ash's own wrap: CR CR LF at the 48th column, the rest on the next row. */
    @Test
    fun `a wrapped command is noted whole`() = runTest {
        val (e, seen) = engine()
        e.feed(prompt)
        e.feed("logread -e dropbear | grep -i 'b\r\r\nad password'")
        e.send("\r")
        e.feed("\r\n")
        assertEquals(listOf("logread -e dropbear | grep -i 'bad password'"), seen)
    }

    @Test
    fun `history recall and backspace are read as the shell redrew them`() = runTest {
        val (e, seen) = engine()
        val esc = 27.toChar()
        e.feed(prompt)
        e.feed("\r$esc[K${prompt}ifstatus wan")   // up-arrow recalled this
        e.feed("x\b$esc[K")                         // a stray key, deleted again
        e.send("\r")
        e.feed("\r\n")
        assertEquals(listOf("ifstatus wan"), seen)
    }

    /**
     * Keys sent faster than the round trip: when Enter goes out the grid shows "upti", and
     * the "m" is still on its way. It lands before the shell's newline — in the same chunk,
     * so this also needs the live grid rather than the screen synced after the chunk.
     */
    @Test
    fun `a late echo leaves the command out rather than cut short`() = runTest {
        val (e, seen) = engine()
        e.feed("${prompt}upt")
        e.send("i")
        e.send("m")
        e.feed("i")            // output arrived after the last key went out, but not its echo
        e.send("\r")
        e.feed("m\r\nsh: uptim: not found\r\n$prompt")
        assertTrue(seen.isEmpty())
        // Once the echo is back before Enter, the next one is noted.
        e.feed("uptime")
        e.send("\r")
        e.feed("\r\n 22:48:36 up 22 days, 21:42,  load average: 0.04, 0.06, 0.02\r\n")
        assertEquals(listOf("uptime"), seen)
    }

    /** With the cursor arrowed left, ash prints the rest of the line again before its newline. */
    @Test
    fun `a cursor arrowed back into the line still notes it`() = runTest {
        val (e, seen) = engine()
        e.feed("${prompt}uptime")
        e.feed("\b\b\b")
        e.send("\r")
        e.feed("ime\r\n")
        assertEquals(listOf("uptime"), seen)
    }

    /**
     * busybox sends no newline after a command that ended exactly at the edge, so the first
     * newline comes after its output, on the same line. It can't be told apart from a late
     * echo there, so it is left out.
     */
    @Test
    fun `a command that ends exactly at the edge is left out`() = runTest {
        val (e, seen) = engine()
        val command = "ls -la /etc/config /tmp /overlay"
        assertEquals(48, (prompt + command).length)
        e.feed(prompt + command + "\r\r\n")
        e.send("\r")
        e.feed("/etc/config:\r\n")
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `what is typed at a password prompt is never noted`() = runTest {
        val (e, seen) = engine()
        e.feed("${prompt}passwd\r\nChanging password for root\r\nNew password: ")
        e.send("\r")
        e.feed("\r\nRetype password: ")
        e.send("\r")
        e.feed("\r\nroot@192.168.1.5's password: ")
        e.send("\r")
        e.feed("\r\n")
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `an empty prompt notes nothing`() = runTest {
        val (e, seen) = engine()
        e.feed(prompt)
        e.send("\r")
        e.feed("\r\n$prompt")
        assertTrue(seen.isEmpty())
    }

    /** Only Enter on its own reads the line: a hold notes its snippet itself, a paste is not Enter. */
    @Test
    fun `only a lone enter reads the line`() = runTest {
        val (e, seen) = engine()
        e.feed("${prompt}ls")
        e.send("${SnippetKeys.CLEAR_LINE}uptime\r")
        e.feed("\r${prompt}uptime\r\n")
        e.send("echo a\necho b")
        e.feed("\r\n")
        assertTrue(seen.isEmpty())
    }

    /** Enter hands the line to the shell: it is no prompt to run at until a new one is drawn. */
    @Test
    fun `an enter spends the prompt line until a new prompt is drawn`() = runTest {
        val (e, _) = engine()
        e.feed("${prompt}uptime")
        e.send("\r")
        assertNull(e.promptLine())
        e.feed("\r\n 14:02:11 up 18 days\r\n")
        assertNull(e.promptLine())
        e.feed(prompt)
        assertEquals(ShellPrompt.Line(prompt, ""), e.promptLine())
    }

    /** `clear` redraws the prompt on the very row the spent one was on; it is a new prompt. */
    @Test
    fun `a prompt drawn after a cleared screen counts`() = runTest {
        val (e, _) = engine()
        val esc = 27.toChar()
        e.feed("${prompt}clear")
        e.send("\r")
        e.feed("\r\n$esc[H$esc[J$prompt")
        assertEquals(ShellPrompt.Line(prompt, ""), e.promptLine())
    }

    /** Rows trimmed off the top of scrollback don't make a new prompt look like the spent one. */
    @Test
    fun `a new prompt counts with the scrollback full`() = runTest {
        val (e, _) = engine()
        repeat(TermEngine.MAX_SCROLLBACK + TermEngine.ROWS) { e.feed("line $it\r\n") }
        e.feed("${prompt}uptime")
        e.send("\r")
        assertNull(e.promptLine())
        e.feed("\r\n 14:02:11 up 18 days\r\n$prompt")
        assertEquals(ShellPrompt.Line(prompt, ""), e.promptLine())
    }

    @Test
    fun `the prompt line is read where the cursor is`() {
        val (e, _) = engine()
        e.feed("${prompt}uptime\r\n 14:02:11 up 18 days\r\n$prompt")
        assertEquals(ShellPrompt.Line(prompt, ""), e.promptLine())
        e.feed("ls")
        assertEquals("ls", e.promptLine()?.command)
        e.feed("\r\nlogread: following\r\n")
        assertNull(e.promptLine())
    }
}
