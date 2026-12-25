package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the Guest and IoT Wi-Fi store says (#18), word for word through the English resources:
 * each kind names itself in whole sentences, and a reload that drops the link adds its note.
 */
class GuestStoreMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    /** Answers each command with [answer]: a result, or an exception to throw. */
    private inner class Scripted(private val answer: (String) -> ExecResult) :
        RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult = answer(command)
    }

    /** Reads come back empty; the batch (the one command that commits) answers with [batch]. */
    private fun store(kind: NetworkKind, batch: () -> ExecResult = { ExecResult("", "", 0) }) =
        GuestStore(Scripted { if ("uci commit" in it || "uci batch" in it) batch() else ExecResult("", "", 0) }, kind)

    private val cfg = GuestConfig("Home-Guest", "amber-cedar-delta-ember", false, listOf("radio0"), routerIp = "192.168.3.1")

    @Test
    fun `a read that fails names the kind`() = runBlocking {
        val guest = GuestStore(Scripted { throw SshException.Timeout("uci show") }, NetworkKind.GUEST)
        guest.load()
        assertEquals("Couldn't read the guest network: Timed out: uci show", guest.error!!.en())
        val iot = GuestStore(Scripted { throw SshException.Timeout("uci show") }, NetworkKind.IOT)
        iot.load()
        assertEquals("Couldn't read the IoT network: Timed out: uci show", iot.error!!.en())
    }

    @Test
    fun `a created network says it is up`() = runBlocking {
        val guest = store(NetworkKind.GUEST)
        assertTrue(guest.create(cfg))
        assertEquals("Guest network is up.", guest.notice!!.en())
        assertNull(guest.error)
        val iot = store(NetworkKind.IOT)
        assertTrue(iot.create(cfg))
        assertEquals("IoT network is up.", iot.notice!!.en())
    }

    @Test
    fun `a reload that drops the link is still a success, and says so`() = runBlocking {
        val guest = store(NetworkKind.GUEST) { throw SshException.Disconnected() }
        assertTrue(guest.create(cfg))
        assertEquals(
            "Guest network is up. The link dropped during the reload, which is expected on Wi-Fi.",
            guest.notice!!.en(),
        )
    }

    @Test
    fun `a batch the router refuses shows the transport's words`() = runBlocking {
        val guest = store(NetworkKind.GUEST) { ExecResult("", "uci: Invalid argument", 1) }
        assertFalse(guest.create(cfg))
        assertEquals("`uci batch` exited 1: uci: Invalid argument", guest.error!!.en())
    }

    @Test
    fun `a batch the router refuses is journaled with its exit code`() = runBlocking {
        val sink = ListSink()
        val session = Scripted { if ("uci commit" in it || "uci batch" in it) ExecResult("", "uci: Invalid argument", 1) else ExecResult("", "", 0) }
        session.journal = testJournal(sink)
        assertFalse(GuestStore(session, NetworkKind.GUEST).create(cfg))
        val e = sink.entries.single()
        assertEquals(JournalResult.Failed, e.result)
        assertEquals(1, e.exitCode)
    }

    /** A router whose guest AP reads as [reads] says, one read after another, and whose batch ends as [batch]. */
    private fun switching(vararg reads: ExecResult, batch: ExecResult = ExecResult("", "", 0)): GuestStore {
        val answers = ArrayDeque(reads.toList())
        return GuestStore(Scripted { if ("uci batch" in it) batch else answers.removeFirst() })
    }

    private fun guestAp(on: Boolean) = ExecResult(
        """
        ${Commands.SECTION} wireless
        wireless.wrtpulse_guest=wifi-iface
        wireless.wrtpulse_guest.device='radio0'
        wireless.wrtpulse_guest.mode='ap'
        wireless.wrtpulse_guest.ssid='home-guest'
        wireless.wrtpulse_guest.network='wrtpulse_guest'
        wireless.wrtpulse_guest.disabled='${if (on) 0 else 1}'
        """.trimIndent(), "", 0,
    )

    /** What JSch answers when the link goes mid-command. */
    private val cut = ExecResult("", "", -1)

    @Test
    fun `the tile's switch answers with what the router reads back`() = runBlocking {
        assertEquals(true, switching(guestAp(false), guestAp(true)).switchTo(true))
        assertEquals(false, switching(guestAp(true), guestAp(false)).switchTo(false))
        // Already there: one read, no batch and so no second read.
        assertEquals(true, switching(guestAp(true)).switchTo(true))
    }

    @Test
    fun `a link lost during the switch is read back, and is the reload when it can't be`() = runBlocking {
        assertEquals(true, switching(guestAp(false), guestAp(true), batch = cut).switchTo(true))
        assertEquals(false, switching(guestAp(false), guestAp(false), batch = cut).switchTo(true))
        assertEquals(true, switching(guestAp(false), cut, batch = cut).switchTo(true))
        assertEquals(true, switching(guestAp(false), cut, cut).switchTo(true))
    }

    @Test
    fun `a switch that didn't happen says why`() = runBlocking {
        val unread = switching(cut)
        assertNull(unread.switchTo(true))
        assertEquals("Couldn't read the guest network: Connection lost", unread.error!!.en())
        val refused = switching(guestAp(false), batch = ExecResult("", "uci: Invalid argument", 1))
        assertNull(refused.switchTo(true))
        assertEquals("`uci batch` exited 1: uci: Invalid argument", refused.error!!.en())
        val none = switching(ExecResult("", "", 0))
        assertNull(none.switchTo(true))
        assertNull(none.error)
    }

    @Test
    fun `every kind's sentences are whole`() {
        listOf(NetworkKind.GUEST to "guest network", NetworkKind.IOT to "IoT network").forEach { (kind, noun) ->
            val w = kind.words
            assertEquals("Create the $noun", w.titleCreate.en())
            assertEquals("Remove the $noun", w.titleRemove.en())
            assertEquals("Switch on the $noun", w.titleOn.en())
            assertEquals("Switch off the $noun", w.titleOff.en())
            assertEquals("${noun.replaceFirstChar { it.uppercase() }} switched on.", w.switchedOn.en())
            assertEquals("${noun.replaceFirstChar { it.uppercase() }} removed.", w.removed.en())
            assertEquals("Network › Wireless › ${noun.replaceFirstChar { it.uppercase() }}", w.journalScreen.en())
        }
    }
}
