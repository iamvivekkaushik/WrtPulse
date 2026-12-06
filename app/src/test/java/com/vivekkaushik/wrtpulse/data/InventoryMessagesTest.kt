package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a client's card says after each action, word for word, and whether it worked (#18). */
class InventoryMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    private val mac = "aa:bb:cc:dd:ee:ff"

    /** A router that answers every action with [answer]; the list read is empty. */
    private inner class Router(private val answer: () -> ExecResult) :
        RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult =
            if (command == Commands.CLIENTS) ExecResult("", "", 0) else answer()
    }

    private fun inventory(answer: () -> ExecResult) = Inventory(Router(answer))

    @Test
    fun `an action that lands says what it did`() = runBlocking {
        val ok = inventory { ExecResult("", "", 0) }
        ok.setBlocked(mac, true).let {
            assertEquals(Outcome.Kind.Done, it.kind)
            assertEquals("Blocked — firewall reloaded", it.text.en())
        }
        assertEquals("Unblocked — firewall reloaded", ok.setBlocked(mac, false).text.en())
        assertEquals("Resumed — the rule is gone from the live firewall", ok.resume(mac).text.en())
        assertEquals("Magic packet sent", ok.wake(mac).text.en())
        assertEquals("Reserved 192.168.1.50 — reconnect the device to pick it up", ok.reserve(mac, "192.168.1.50", "tv").text.en())
        assertEquals("Back to DHCP — reconnect the device to pick it up", ok.release(mac).text.en())
        assertEquals("Paused — firewall reloaded", ok.pause(mac, "2026-12-02T21:40:00").text.en())
    }

    @Test
    fun `a pause reports the end the live ruleset holds`() = runBlocking {
        val inv = inventory { ExecResult("  ether saddr aa:bb:cc:dd:ee:ff meta time <= \"2026-12-02 21:40:00\" reject\n", "", 0) }
        assertEquals("Paused — the live rule ends 2026-12-02 21:40:00", inv.pause(mac, "2026-12-02T21:40:00").text.en())
    }

    @Test
    fun `a failure is a failure by its kind, with the router's words or its exit code`() = runBlocking {
        val said = inventory { ExecResult("", "uci: Entry not found\n", 1) }.setBlocked(mac, true)
        assertEquals(Outcome.Kind.Failed, said.kind)
        assertEquals(1, said.exitCode)
        assertEquals("Failed: uci: Entry not found", said.text.en())

        val silent = inventory { ExecResult("", "", 4) }.wake(mac)
        assertFalse(silent.ok)
        assertEquals("Failed: exit 4", silent.text.en())

        val lost = inventory { throw SshException.Disconnected() }.resume(mac)
        assertEquals(Outcome.Kind.Failed, lost.kind)
        assertNull(lost.exitCode)
        assertEquals("Failed: Connection lost", lost.text.en())

        val pause = inventory { ExecResult("", "line one\n\nline two\nthree\nfour\nfive\n", 1) }.pause(mac, "2026-12-02T21:40:00")
        assertEquals("Failed: line one\nline two\nthree\nfour", pause.text.en())
    }

    @Test
    fun `an install marks the package present only when it lands`() = runBlocking {
        val ok = inventory { ExecResult("", "", 0) }
        assertEquals("Installed — usage appears within a tick or two", ok.installNlbw().text.en())
        assertTrue(ok.nlbwPresent == true)
        assertEquals("Installed etherwake", ok.installWol().text.en())
        assertTrue(ok.wolPresent == true)

        val failed = inventory { ExecResult("", "Unknown package 'etherwake'.\n", 255) }
        assertEquals("Failed: Unknown package 'etherwake'.", failed.installWol().text.en())
        assertNull(failed.wolPresent)
    }

    @Test
    fun `labels read as whole phrases`() {
        assertEquals("lease 1 h", Inventory.leaseLabel(1_000_000 + 3_600, 1_000_000)?.en())
        assertEquals("lease 1 min", Inventory.leaseLabel(1_000_000 + 30, 1_000_000)?.en())
        assertEquals("<1 min left", Pause.leftLabel(10).en())
        assertEquals("1 min left", Pause.leftLabel(60).en())
    }
}
