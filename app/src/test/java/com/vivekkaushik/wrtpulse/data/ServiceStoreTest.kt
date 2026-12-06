package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.ServiceAction
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What an action on a service reports (#18): the [Outcome]'s kind says whether it worked, and
 * the words are checked in full through the English resources.
 */
class ServiceStoreTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    /** Answers the list read with [scripts] and every other command with [action]. */
    private inner class Scripted(
        private val scripts: String,
        private val action: ExecResult = ExecResult("", "", 0),
    ) : RouterSession(SshTarget("t"), unusedClient, { error("unused") }) {
        val execs = mutableListOf<String>()
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
            execs += command
            return if (command == Commands.SERVICES) {
                ExecResult("${Commands.SECTION} scripts\n$scripts\n${Commands.SECTION} running\n{}\n", "", 0)
            } else action
        }
    }

    @Test
    fun `a start that exits 0 but leaves the service down is a failure`() = runBlocking {
        val session = Scripted("dnsmasq|19|enabled|procd")
        val outcome = ServiceStore(session).act("dnsmasq", ServiceAction.Start)
        assertEquals(Outcome.Kind.Failed, outcome.kind)
        assertEquals("Failed: dnsmasq ran without error but still isn't running.", outcome.text.en())
        assertEquals(listOf(Commands.serviceAction("dnsmasq", ServiceAction.Start), Commands.SERVICES), session.execs)
    }

    @Test
    fun `the router's own complaint is passed on untranslated, with its exit code`() = runBlocking {
        val session = Scripted("dnsmasq|19|enabled|procd", ExecResult("", "first line\ncommand failed: Not found\n", 4))
        val outcome = ServiceStore(session).act("dnsmasq", ServiceAction.Restart)
        assertEquals(Outcome.failed(outcome.text, exitCode = 4), outcome)
        assertEquals("Failed: command failed: Not found", outcome.text.en())
    }

    @Test
    fun `a silent failure with no output quotes the exit status`() = runBlocking {
        val outcome = ServiceStore(Scripted("dnsmasq|19|enabled|procd", ExecResult("", "", 1)))
            .act("dnsmasq", ServiceAction.Enable)
        assertEquals("Failed: exit 1", outcome.text.en())
    }

    @Test
    fun `an enable the re-read confirms is done, named after the action`() = runBlocking {
        val outcome = ServiceStore(Scripted("nlbwmon|60|enabled|procd")).act("nlbwmon", ServiceAction.Enable)
        assertTrue(outcome.ok)
        assertEquals("Enable at boot nlbwmon", outcome.text.en())
    }

    @Test
    fun `a blocked action never reaches the router`() = runBlocking {
        val session = Scripted("dropbear|19|enabled|procd")
        val outcome = ServiceStore(session).act("dropbear", ServiceAction.Stop)
        // Refused before anything was sent: NotSent, still shown as a failure (ok is false).
        assertEquals(Outcome.Kind.NotSent, outcome.kind)
        assertFalse(outcome.ok)
        assertTrue(outcome.text.en().startsWith("Failed: dropbear is the SSH server this app is connected through. Stop would cut"))
        assertTrue(session.execs.isEmpty())
        assertTrue(
            ServiceStore.actionBlock("dropbear", ServiceAction.Restart)!!.en()
                .startsWith("dropbear is the SSH server this app is connected through. Restart would cut"),
        )
        assertTrue(
            ServiceStore.actionBlock("dropbear", ServiceAction.Disable)!!.en()
                .startsWith("dropbear is the SSH server this app is connected through. Disable at boot would cut"),
        )
    }

    @Test
    fun `a name with shell syntax is refused before any command`() = runBlocking {
        val session = Scripted("")
        val outcome = ServiceStore(session).act("dnsmasq; reboot", ServiceAction.Restart)
        assertEquals("Failed: Unsupported service name.", outcome.text.en())
        assertTrue(session.execs.isEmpty())
    }

    @Test
    fun `an empty list says where it looked`() = runBlocking {
        val store = ServiceStore(Scripted(""))
        store.load()
        assertEquals("No init scripts found under /etc/init.d.", store.error!!.en())
    }
}
