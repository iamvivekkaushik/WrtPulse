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
import org.junit.Assert.assertNull
import org.junit.Test

/** What the Dashboard's Reboot and Speedtest say, word for word, and what the journal keeps (#18). */
class RouterOpsMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    private class Router(client: SshClient, private val answer: (String) -> ExecResult) :
        RouterSession(SshTarget("192.168.0.1"), client, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult = answer(command)
    }

    private fun ops(answer: (String) -> ExecResult): Pair<RouterOps, ListSink> {
        val sink = ListSink()
        val session = Router(unusedClient, answer).also { it.journal = testJournal(sink) }
        return RouterOps(session) to sink
    }

    @Test
    fun `a reboot that answers, and one whose link drops on the way down`() = runBlocking {
        val (answered, sink) = ops { ExecResult("scheduled\n", "", 0) }
        answered.reboot().let {
            assertEquals(Outcome.Kind.Done, it.kind)
            assertEquals("Reboot sent — the router goes down in a moment", it.text.en())
        }
        val entry = sink.entries.single()
        assertEquals(JournalResult.Kept, entry.result)
        assertEquals("Reboot", entry.title)
        assertEquals("Dashboard", entry.screen)
        assertEquals(listOf(Commands.REBOOT), entry.commands)

        ops { throw SshException.Disconnected() }.first.reboot().let {
            assertEquals(Outcome.Kind.Done, it.kind)
            assertEquals("Reboot sent", it.text.en())
        }
    }

    @Test
    fun `a reboot the transport refuses is a failure with its exit code`() = runBlocking {
        val (refused, sink) = ops { throw SshException.CommandFailed("reboot", 1, "Permission denied") }
        refused.reboot().let {
            assertEquals(Outcome.Kind.Failed, it.kind)
            assertEquals(1, it.exitCode)
            assertEquals("Failed: `reboot` exited 1: Permission denied", it.text.en())
        }
        val entry = sink.entries.single()
        assertEquals(JournalResult.Failed, entry.result)
        assertEquals(1, entry.exitCode)
        assertEquals("Failed: `reboot` exited 1: Permission denied", entry.why)
    }

    @Test
    fun `a speed test whose download fails says so`() = runBlocking {
        val (o, _) = ops { ExecResult("", "", 1) }
        val r = o.speedtest()
        assertEquals("Download failed — is the router online?", r.error!!.en())
        assertNull(r.uploadError)
    }

    @Test
    fun `a speed test whose upload fails keeps the download`() = runBlocking {
        val (o, _) = ops { command ->
            when (command) {
                Commands.speedtestDownload() -> ExecResult("99999999 0 8.6 0.1\n", "", 0)
                else -> ExecResult("", "", 1)
            }
        }
        val r = o.speedtest()
        assertNull(r.error)
        assertEquals("Upload failed — is the router online?", r.uploadError!!.en())
    }
}
