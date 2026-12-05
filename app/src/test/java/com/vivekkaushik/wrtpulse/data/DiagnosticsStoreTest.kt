package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DiagOffer
import com.vivekkaushik.wrtpulse.ops.DiagProbe
import com.vivekkaushik.wrtpulse.ops.DiagProgram
import com.vivekkaushik.wrtpulse.ops.DiagTool
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.WAN_DUMP
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A router that runs diagnostics: each run is a stream the test feeds line by line, and a Stop
 * ends it the way the real one does — ping prints its summary on SIGINT, then the stream closes.
 */
private class DiagRouter(override val target: SshTarget) : SshConnection {
    val execs = mutableListOf<String>()
    val streams = mutableListOf<String>()
    var lines = Channel<String>(Channel.UNLIMITED)

    /** What the stop command's re-read finds: `gone`, or `running` for a process that survived. */
    var afterStop = "gone"

    /** The stream fails to open, as a dropped link would. */
    var streamFails = false

    /** False once the link is gone: a stream then ends quietly, as one does when its tool exits. */
    var connected = true

    /** A latency read times out, so the session lets go of this link even though it is up. */
    var pingFails = false

    /** What the process prints as it ends on a Stop: ping's summary; a tool that dies quietly prints nothing. */
    var stopLines = listOf("--- 1.1.1.1 ping statistics ---", "2 packets transmitted, 2 packets received, 0% packet loss")

    /** The router's answer to any other command: the probe, an install plan, an install. Null is an empty success. */
    var answer: (String) -> ExecResult? = { null }

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override val isConnected get() = connected

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        execs += command
        if (command.startsWith("p=")) {
            if (afterStop == "gone") {
                stopLines.forEach { lines.trySend(it) }
                lines.close()
            }
            return ExecResult("$afterStop\n", "", 0)
        }
        return answer(command) ?: ExecResult("", "", 0)
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = ExecResult("", "", 0)
    override suspend fun ping(): Long = if (pingFails) throw SshException.Timeout("ping") else 1
    override fun stream(command: String): Flow<String> {
        streams += command
        if (streamFails) return flow { throw SshException.Disconnected() }
        return lines.consumeAsFlow()
    }

    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {}
}

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home")
    private val router = DiagRouter(target)

    /** What the next dial connects to: this router, or a fresh link to it after a reconnect. */
    private var answering: SshConnection = router

    /** The router doesn't answer: each dial takes its whole timeout, then gives up. */
    private var unreachable = false

    private val session = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection {
                if (unreachable) {
                    delay(connectTimeoutMs)
                    throw SshException.Timeout("connecting to ${target.label}")
                }
                return answering
            }
        },
        { SshAuth.Password(CharArray(0)) },
    )
    private val saved = mutableListOf<List<String>>()

    /**
     * The store gets a scope of its own on the test's scheduler, as it gets the app's scope rather
     * than a screen's: not a child of the test, so a stream left open does not hold the test up.
     */
    private fun TestScope.store(recents: List<String> = emptyList()) = DiagnosticsStore(
        session,
        CoroutineScope(coroutineContext + Job()),
        recents,
        onRecents = { saved += it },
        now = { testScheduler.currentTime },
    )

    @Test
    fun `a target that is not one never reaches the router`() = runTest {
        val s = store()
        listOf("-f", "--help", ";reboot", "\$(x)", "a b", "x".repeat(300), "").forEach { bad ->
            s.target = bad
            assertNull(s.preview)
            assertFalse(s.start())
            // Nothing ran, so nothing failed: why the target is refused is the gate's to say.
            assertNull(s.error)
            assertEquals(DiagPhase.IDLE, s.phase)
        }
        runCurrent()
        assertTrue(router.streams.isEmpty())
        assertTrue(router.execs.isEmpty())
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `a run streams its output without the PID line, and ping's numbers fill in`() = runTest {
        val s = store(recents = listOf("192.168.1.60"))
        s.target = " openwrt.org "
        assertEquals("ping -4 -c 5 'openwrt.org'", s.preview)
        assertTrue(s.start())
        assertEquals("openwrt.org", s.target)
        assertEquals(listOf("openwrt.org", "192.168.1.60"), s.recents)
        assertEquals(listOf(listOf("openwrt.org", "192.168.1.60")), saved)
        runCurrent()
        assertEquals(listOf(Commands.diagRun("ping -4 -c 5 'openwrt.org'")), router.streams)

        router.lines.send("___wrt___ pid 4242")
        router.lines.send("PING openwrt.org (64.226.122.113): 56 data bytes")
        router.lines.send("64 bytes from 64.226.122.113: seq=0 ttl=52 time=18.412 ms")
        router.lines.send("64 bytes from 64.226.122.113: seq=1 ttl=52 time=17.936 ms")
        runCurrent()
        assertEquals(DiagPhase.RUNNING, s.phase)
        assertEquals(4242, s.pid)
        assertEquals(3, s.output.size)
        assertFalse(s.output.any { it.contains("___wrt___") })
        assertEquals(2, s.stats.replies)

        router.lines.send("5 packets transmitted, 5 packets received, 0% packet loss")
        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.DONE, s.phase)
        assertEquals(0, s.stats.lossPct)
        // A run that ended on its own needs no kill.
        assertTrue(router.execs.isEmpty())
        assertEquals(
            "$ ping -4 -c 5 'openwrt.org'\nPING openwrt.org (64.226.122.113): 56 data bytes\n" +
                "64 bytes from 64.226.122.113: seq=0 ttl=52 time=18.412 ms\n" +
                "64 bytes from 64.226.122.113: seq=1 ttl=52 time=17.936 ms\n" +
                "5 packets transmitted, 5 packets received, 0% packet loss",
            s.transcript(),
        )
    }

    @Test
    fun `stop signals exactly the announced PID on the router and confirms it is gone`() = runTest {
        val s = store()
        s.target = "1.1.1.1"
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 4242")
        router.lines.send("64 bytes from 1.1.1.1: seq=0 ttl=58 time=2.498 ms")
        runCurrent()

        s.stop()
        assertEquals(DiagPhase.STOPPING, s.phase)
        runCurrent()
        assertEquals(listOf(Commands.diagStop(4242, DiagProgram.PING)), router.execs)
        assertEquals(Commands.diagStop(4242, DiagProgram.PING), s.stopCommand)
        advanceUntilIdle()
        assertEquals(DiagPhase.STOPPED, s.phase)
        assertEquals(StopCheck.GONE, s.stopCheck)
        // What ping printed on SIGINT still arrives.
        assertEquals(
            listOf(
                "64 bytes from 1.1.1.1: seq=0 ttl=58 time=2.498 ms",
                "--- 1.1.1.1 ping statistics ---",
                "2 packets transmitted, 2 packets received, 0% packet loss",
            ),
            s.output.toList(),
        )
        assertEquals(2, s.stats.summary!!.transmitted)
    }

    @Test
    fun `stop pressed before the PID line waits for it`() = runTest {
        val s = store()
        s.target = "openwrt.org"
        s.tool = DiagTool.TRACEROUTE
        s.start()
        runCurrent()
        s.stop()
        runCurrent()
        assertTrue(router.execs.isEmpty())
        router.lines.send("___wrt___ pid 31712")
        runCurrent()
        assertEquals(listOf(Commands.diagStop(31712, DiagProgram.TRACEROUTE)), router.execs)
        advanceUntilIdle()
        assertEquals(DiagPhase.STOPPED, s.phase)
    }

    /** On a slow link the run can announce itself after Stop has stopped waiting for it. */
    @Test
    fun `a PID that comes after the wait is still signalled`() = runTest {
        val s = store()
        s.target = "1.1.1.1"
        s.start()
        runCurrent()
        s.stop()
        advanceTimeBy(DiagnosticsStore.PID_WAIT_MS + 1_000)
        assertTrue(router.execs.isEmpty())
        router.lines.send("___wrt___ pid 4242")
        advanceUntilIdle()
        assertEquals(listOf(Commands.diagStop(4242, DiagProgram.PING)), router.execs)
        assertEquals(Commands.diagStop(4242, DiagProgram.PING), s.stopCommand)
        assertEquals(DiagPhase.STOPPED, s.phase)
        assertEquals(StopCheck.GONE, s.stopCheck)
    }

    /** Ending it on the router takes its own time: the signals' waits, then the drain. */
    @Test
    fun `a stopped run's time ends when Stop is pressed`() = runTest {
        router.afterStop = "running"
        val s = store()
        s.target = "1.1.1.1"
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 4242")
        advanceTimeBy(3_400)
        s.stop()
        advanceUntilIdle()
        assertEquals(DiagPhase.STOPPED, s.phase)
        assertEquals(3_400L, s.endedAt!! - s.startedAt)
    }

    /** Leaving the screen calls stop on a store that outlives it; the kill runs in the app's scope. */
    @Test
    fun `stopping from a scope that outlives the screen still reaches the router`() = runTest {
        val s = store()
        s.target = "192.0.2.1"
        s.tool = DiagTool.TRACEROUTE
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 900")
        runCurrent()
        s.stop() // what the screen's onDispose does
        advanceUntilIdle()
        assertEquals(listOf(Commands.diagStop(900, DiagProgram.TRACEROUTE)), router.execs)
        assertEquals(StopCheck.GONE, s.stopCheck)
    }

    @Test
    fun `a process still there after the kill is said so, not hidden`() = runTest {
        router.afterStop = "running"
        val s = store()
        s.target = "1.1.1.1"
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 4242")
        runCurrent()
        s.stop()
        advanceUntilIdle()
        assertEquals(DiagPhase.STOPPED, s.phase)
        assertEquals(StopCheck.STILL_RUNNING, s.stopCheck)
    }

    @Test
    fun `stop with no run going, or after it ended, sends nothing`() = runTest {
        val s = store()
        s.stop()
        s.target = "1.1.1.1"
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 4242")
        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.DONE, s.phase)
        s.stop()
        advanceUntilIdle()
        assertTrue(router.execs.isEmpty())
    }

    @Test
    fun `the watchdog stops a run that outlasts its bound`() = runTest {
        val s = store()
        s.target = "nope.example"
        s.tool = DiagTool.NSLOOKUP
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 555")
        runCurrent()
        advanceTimeBy(DiagTool.NSLOOKUP.watchdogMs - 1)
        assertTrue(router.execs.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(Commands.diagStop(555, DiagProgram.NSLOOKUP)), router.execs)
        advanceUntilIdle()
        assertTrue(s.timedOut)
        assertEquals(DiagPhase.STOPPED, s.phase)
    }

    @Test
    fun `a run that cannot start says why`() = runTest {
        router.streamFails = true
        val s = store()
        s.target = "1.1.1.1"
        s.start()
        advanceUntilIdle()
        assertEquals(DiagPhase.FAILED, s.phase)
        assertEquals("Connection lost", s.error?.en())
        // A new run can follow.
        router.streamFails = false
        assertTrue(s.start())
    }

    /** Run, then Stop (or leaving the screen) before the stream has failed to open. */
    @Test
    fun `a run that cannot start says why, even under a Stop`() = runTest {
        router.streamFails = true
        val s = store()
        s.target = "1.1.1.1"
        s.start()
        s.stop()
        advanceUntilIdle()
        assertEquals(DiagPhase.FAILED, s.phase)
        assertEquals("Connection lost", s.error?.en())
        assertNull(s.stopCheck)
        assertTrue(router.execs.isEmpty())
    }

    /**
     * With the link down, each dial takes its whole timeout before it fails: longer than the
     * Stop waits. The command never left the phone, so nothing can be running on the router.
     */
    @Test
    fun `a Stop while the router is still being reached says the run did not start`() = runTest {
        unreachable = true
        val s = store()
        s.target = "1.1.1.1"
        s.start()
        runCurrent()
        s.stop()
        advanceTimeBy(DiagnosticsStore.PID_WAIT_MS + DiagnosticsStore.DRAIN_MS + 1)
        runCurrent()
        assertEquals(DiagPhase.FAILED, s.phase)
        assertEquals("Couldn't reach the router; the run didn't start.", s.error?.en())
        assertNull(s.stopCheck)
        advanceUntilIdle()
        assertEquals(DiagPhase.FAILED, s.phase)
        assertTrue(router.streams.isEmpty())
        assertTrue(router.execs.isEmpty())
    }

    /** Run, Stop before the PID line, then the link drops and the stream ends without a word. */
    @Test
    fun `a quiet drop under a Stop, before the PID, ends as failed, not stopped`() = runTest {
        val s = store()
        s.target = "1.1.1.1"
        s.start()
        runCurrent()
        s.stop()
        runCurrent()
        router.connected = false
        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.FAILED, s.phase)
        assertEquals("Connection lost before the run finished.", s.error?.en())
        assertNull(s.stopCheck)
        assertTrue(router.execs.isEmpty())
    }

    /** The keyboard's Go still calls start with Run greyed out. */
    @Test
    fun `a refused start leaves a failed run's reason alone`() = runTest {
        router.streamFails = true
        val s = store()
        s.target = "1.1.1.1"
        s.start()
        advanceUntilIdle()
        assertEquals("Connection lost", s.error?.en())
        s.target = "a b"
        assertFalse(s.start())
        assertEquals(DiagPhase.FAILED, s.phase)
        assertEquals("Connection lost", s.error?.en())
    }

    /** The stream ends quietly when the link drops, just as it does when the tool exits. */
    @Test
    fun `a run cut off by a dropped link is not reported as done`() = runTest {
        val s = store()
        s.target = "openwrt.org"
        s.pick(DiagTool.TRACEROUTE)
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 31712")
        router.lines.send("traceroute to openwrt.org (64.226.122.113), 30 hops max, 38 byte packets")
        router.lines.send(" 1  192.168.1.1  0.512 ms")
        runCurrent()
        router.connected = false
        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.FAILED, s.phase)
        assertEquals("Connection lost before the run finished.", s.error?.en())

        // A ping whose summary came in had finished, whatever the link did next.
        router.connected = true
        router.lines = Channel(Channel.UNLIMITED)
        s.pick(DiagTool.PING)
        s.target = "1.1.1.1"
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 4242")
        router.lines.send("5 packets transmitted, 5 packets received, 0% packet loss")
        runCurrent()
        router.connected = false
        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.DONE, s.phase)
        assertNull(s.error)
    }

    /**
     * The run's link dies without a word and a later read reconnects, so the session is up again
     * on a new link by the time the old stream gives up and ends, as quietly as a finished one.
     */
    @Test
    fun `a run cut off on a link the session has since replaced is not reported as done`() = runTest {
        val s = store()
        s.target = "openwrt.org"
        s.pick(DiagTool.TRACEROUTE)
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 31712")
        router.lines.send(" 1  192.168.1.1  0.512 ms")
        runCurrent()
        router.connected = false
        val fresh = DiagRouter(target)
        answering = fresh
        session.exec(":")
        assertTrue(session.isConnected)
        assertEquals(listOf(":"), fresh.execs)

        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.FAILED, s.phase)
        assertEquals("Connection lost before the run finished.", s.error?.en())
    }

    /** A latency read that times out makes the session let go of a link that is still up. */
    @Test
    fun `a run that finishes on its own link is done, though the session let go of it`() = runTest {
        val s = store()
        s.target = "openwrt.org"
        s.pick(DiagTool.TRACEROUTE)
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 31712")
        router.lines.send(" 1  192.168.1.1  0.512 ms")
        runCurrent()
        router.pingFails = true
        assertNull(session.refreshLatency())
        assertFalse(session.isConnected)

        router.lines.send(" 2  10.0.0.1  4.120 ms")
        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.DONE, s.phase)
        assertNull(s.error)
    }

    /**
     * busybox ping prints no summary when it gives up by itself ("bad address", "Network
     * unreachable"). Those are answers, not a lost connection.
     */
    @Test
    fun `a ping that gives up by itself is done, not a lost connection`() = runTest {
        val s = store()
        s.target = "nope.invalid"
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 4242")
        router.lines.send("ping: bad address 'nope.invalid'")
        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.DONE, s.phase)
        assertNull(s.error)
    }

    /** Rule 1: the card shows what Run would start, after a run as well as before the first. */
    @Test
    fun `after a run the card shows the command Run would start now`() = runTest {
        val s = store()
        s.target = "1.1.1.1"
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 4242")
        router.lines.send("5 packets transmitted, 5 packets received, 0% packet loss")
        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.DONE, s.phase)
        // Nothing changed yet: the card is still the run that just ended.
        assertEquals("ping -4 -c 5 '1.1.1.1'", s.shownCommand)
        assertEquals(DiagPhase.DONE, s.shownPhase)

        s.pick(DiagTool.TRACEROUTE)
        s.target = "openwrt.org"
        assertEquals("traceroute -4 -n -q 1 -w 2 -m 30 'openwrt.org'", s.shownCommand)
        // The ping's "done" is not this command's.
        assertEquals(DiagPhase.IDLE, s.shownPhase)
        s.target = ""
        assertNull(s.shownCommand)

        // What Run starts is what the card showed.
        s.target = "openwrt.org"
        val shown = s.shownCommand!!
        router.lines = Channel(Channel.UNLIMITED)
        assertTrue(s.start())
        runCurrent()
        assertEquals(Commands.diagRun(shown), router.streams.last())
        assertEquals(shown, s.shownCommand)
        assertEquals(DiagPhase.RUNNING, s.shownPhase)
    }

    /** The last run's output and ping numbers stay on screen; once the card moves on, they say whose they are. */
    @Test
    fun `the output names the run it came from once the card shows another command`() = runTest {
        val s = store()
        s.target = "1.1.1.1"
        assertNull(s.outputFrom)
        s.start()
        runCurrent()
        router.lines.send("___wrt___ pid 4242")
        router.lines.send("64 bytes from 1.1.1.1: seq=0 ttl=58 time=2.498 ms")
        runCurrent()
        assertNull(s.outputFrom)
        router.lines.send("5 packets transmitted, 5 packets received, 0% packet loss")
        router.lines.close()
        advanceUntilIdle()
        // The card still shows the run that printed it.
        assertNull(s.outputFrom)

        s.pick(DiagTool.TRACEROUTE)
        assertEquals(DiagPhase.IDLE, s.shownPhase)
        assertEquals("ping -4 -c 5 '1.1.1.1'", s.outputFrom)
        s.target = ""
        assertEquals("ping -4 -c 5 '1.1.1.1'", s.outputFrom)
        // Back on the same command, the card is that run again.
        s.pick(DiagTool.PING)
        s.target = "1.1.1.1"
        assertNull(s.outputFrom)
    }

    @Test
    fun `the source interface goes into ping and traceroute, never nslookup`() = runTest {
        val s = store()
        s.apply(Parsers.diagProbe("___wrt___ tools\nping\ntraceroute\nnslookup\n___wrt___ v6\n___wrt___ dump\n$WAN_DUMP"))
        s.device = "pppoe-wan"
        s.target = "openwrt.org"
        assertEquals("ping -4 -c 5 -I 'pppoe-wan' 'openwrt.org'", s.preview)
        s.tool = DiagTool.TRACEROUTE
        assertEquals("traceroute -4 -n -q 1 -w 2 -m 30 -i 'pppoe-wan' 'openwrt.org'", s.preview)
        s.tool = DiagTool.NSLOOKUP
        assertEquals("nslookup 'openwrt.org'", s.preview)
        s.start()
        runCurrent()
        assertEquals(Commands.diagRun("nslookup 'openwrt.org'"), router.streams.single())
    }

    @Test
    fun `ping6 and traceroute6 are offered only when IPv6 routes out and the router has them`() = runTest {
        val s = store()
        val all = setOf("ping", "traceroute", "nslookup", "ping6", "traceroute6")
        s.apply(DiagProbe(all, ipv6Up = false, links = emptyList()))
        assertEquals(DiagnosticsStore.BASE_TOOLS, s.tools)
        assertTrue(s.missingV6.isEmpty())

        s.apply(DiagProbe(all, ipv6Up = true, links = emptyList()))
        assertEquals(DiagnosticsStore.BASE_TOOLS + DiagTool.PING6 + DiagTool.TRACEROUTE6, s.tools)

        s.pick(DiagTool.TRACEROUTE6)
        assertEquals(DiagTool.TRACEROUTE6, s.tool)
        s.apply(DiagProbe(setOf("ping", "traceroute", "nslookup", "ping6"), ipv6Up = true, links = emptyList()))
        assertEquals(DiagnosticsStore.BASE_TOOLS + DiagTool.PING6, s.tools)
        assertEquals(listOf(DiagTool.TRACEROUTE6), s.missingV6)
        // The tool it had picked is gone, so it falls back rather than offering a dead chip.
        assertEquals(DiagTool.PING, s.tool)
        s.pick(DiagTool.TRACEROUTE6)
        assertEquals(DiagTool.PING, s.tool)
    }

    /** Rule 1: what runs is what the card showed, so nothing picks another tool under a run. */
    @Test
    fun `no tool can be picked while a run goes, from a chip or from the install dialog`() = runTest {
        val s = store()
        s.apply(Parsers.diagProbe(probeOutput("ping traceroute nslookup ping6 traceroute6", iputils = false)))
        s.target = "1.1.1.1"
        assertTrue(s.canPick(DiagTool.PING6))
        assertTrue(s.start())
        runCurrent()
        DiagTool.entries.forEach { assertFalse("$it can't be picked mid-run", s.canPick(it)) }
        // The dialog's "Use Ping6" goes through the same pick as the chips.
        s.pick(DiagTool.PING6)
        assertEquals(DiagTool.PING, s.tool)
        router.lines.send("___wrt___ pid 4242")
        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.DONE, s.phase)
        assertTrue(s.canPick(DiagTool.PING6))
        s.pick(DiagTool.PING6)
        assertEquals(DiagTool.PING6, s.tool)
    }

    /**
     * After an install the dialog offers "Use Ping6" only if [DiagnosticsStore.canPick] says so:
     * not when the read after it finds IPv6 no longer routes out, which leaves the chip hidden.
     */
    @Test
    fun `an install that leaves its chip hidden leaves nothing to pick, so the dialog offers no Use`() = runTest {
        val s = store()
        var installed = false
        var v6 = true
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE -> ExecResult(probeOutput("ping traceroute nslookup traceroute6", installed, v6), "", 0)
                Commands.installPackage("iputils-ping") -> {
                    installed = true
                    v6 = false
                    ExecResult("installed\n", "", 0)
                }
                else -> null
            }
        }
        s.load()
        assertFalse(s.canPick(DiagTool.PING6))
        assertEquals(
            "Installed iputils-ping, but IPv6 no longer routes out, so Ping6 stays hidden.",
            s.install(DiagOffer.PING6).text.en(),
        )
        assertFalse(s.canPick(DiagTool.PING6))
        s.pick(DiagTool.PING6)
        assertEquals(DiagTool.PING, s.tool)
        // With IPv6 back, the next read shows the chip again, and it can be picked.
        v6 = true
        s.load()
        assertTrue(s.canPick(DiagTool.PING6))
    }

    /**
     * What [Commands.DIAG_PROBE] prints: [tools] as `command -v` finds them, `ping -V`'s first
     * line, which only iputils' ping answers, and an IPv6 default route unless [v6] is false.
     */
    private fun probeOutput(tools: String, iputils: Boolean, v6: Boolean = true) = (
        listOf("___wrt___ tools") + tools.split(' ') +
            listOf("___wrt___ ping") + listOfNotNull("ping from iputils 20250605".takeIf { iputils }) +
            listOf("___wrt___ v6") +
            listOfNotNull("default from 2a02:8071:b3c::/56 via fe80::1 dev pppoe-wan proto static metric 512".takeIf { v6 }) +
            listOf("___wrt___ dump", WAN_DUMP)
        ).joinToString("\n")

    /** The existing plan's answer for iputils-ping on an apk router: the module it pulls in, and the room left. */
    private val pingPlan = listOf(
        "___wrt___ pm", "apk",
        "___wrt___ plan",
        "(1/2) Installing kmod-crypto-md5 (6.12.57-r1)",
        "(2/2) Installing iputils-ping (20250605-r1)",
        "___wrt___ sizes", "kmod-crypto-md5|12 KiB", "iputils-ping|76 KiB",
        "___wrt___ df", "/dev/ubi0_3  86392  2532  79476  3% /overlay",
    ).joinToString("\n")

    @Test
    fun `with IPv6 out and no ping6, iputils-ping is offered, and once it is in Ping6 runs ping -6`() = runTest {
        val s = store()
        var installed = false
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE -> ExecResult(probeOutput("ping traceroute nslookup traceroute6", installed), "", 0)
                Commands.installPlan("iputils-ping") -> ExecResult(pingPlan, "", 0)
                Commands.installPackage("iputils-ping") -> {
                    installed = true
                    ExecResult("installed\n", "", 0)
                }
                else -> null
            }
        }
        s.load()
        assertEquals(DiagnosticsStore.BASE_TOOLS + DiagTool.TRACEROUTE6, s.tools)
        assertEquals(listOf(DiagTool.PING6), s.missingV6)
        assertEquals(listOf(DiagOffer.PING6), s.offers)

        // The consent dialog's figures come from the plan the other offers use: the simulate, and df.
        val plan = s.planInstall(DiagOffer.PING6)
        assertNull(plan.problem)
        assertEquals(listOf("kmod-crypto-md5", "iputils-ping"), plan.packages.map { it.first })
        assertEquals(79_476L, plan.availKb)

        assertEquals("Installed iputils-ping. Ping6 runs ping -6.", s.install(DiagOffer.PING6).text.en())
        // Confirmed by reading the router again, not by the exit code: busybox's ping is there either way.
        assertEquals(
            listOf(Commands.DIAG_PROBE, Commands.installPlan("iputils-ping"), Commands.installPackage("iputils-ping"), Commands.DIAG_PROBE),
            router.execs,
        )
        assertEquals(DiagnosticsStore.BASE_TOOLS + DiagTool.PING6 + DiagTool.TRACEROUTE6, s.tools)
        assertTrue(s.missingV6.isEmpty())
        assertTrue(s.offers.isEmpty())
        s.pick(DiagTool.PING6)
        s.device = "pppoe-wan"
        s.target = "2606:4700:4700::1111"
        assertEquals("ping -6 -n -c 5 -I 'pppoe-wan' '2606:4700:4700::1111'", s.preview)
        // The Ping chip's ping is iputils' now as well, which could pick IPv6 for a name that has both.
        s.pick(DiagTool.PING)
        s.target = "openwrt.org"
        assertEquals("ping -4 -n -c 5 -I 'pppoe-wan' 'openwrt.org'", s.preview)
        assertTrue(s.start())
        runCurrent()
        assertEquals(listOf(Commands.diagRun("ping -4 -n -c 5 -I 'pppoe-wan' 'openwrt.org'")), router.streams)
    }

    @Test
    fun `an install the router refuses keeps the offer and says why`() = runTest {
        val s = store()
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE -> ExecResult(probeOutput("ping traceroute nslookup traceroute6", iputils = false), "", 0)
                Commands.installPackage("iputils-ping") -> ExecResult(
                    "",
                    "ERROR: unable to select packages:\n  kmod-crypto-md5 (no such package):\n" +
                        "    required by: iputils-ping-20250605-r1[kmod-crypto-md5]\n",
                    1,
                )
                else -> null
            }
        }
        s.load()
        assertEquals(
            "Failed: ERROR: unable to select packages: kmod-crypto-md5 (no such package)",
            s.install(DiagOffer.PING6).text.en(),
        )
        assertEquals(Commands.DIAG_PROBE, router.execs.last())
        assertEquals(listOf(DiagOffer.PING6), s.offers)
        assertFalse(DiagTool.PING6 in s.tools)
    }

    /**
     * A source-built image's kmods feed has no build for its kernel. opkg says it is installing
     * before it looks at dependencies, so this plan used to read as fine and offer Install.
     */
    @Test
    fun `on opkg, an iputils-ping plan that fails on its kernel module says so instead of offering Install`() = runTest {
        val s = store()
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE -> ExecResult(probeOutput("ping traceroute nslookup traceroute6", iputils = false), "", 0)
                Commands.installPlan("iputils-ping") -> ExecResult(
                    listOf(
                        "___wrt___ pm", "opkg",
                        "___wrt___ plan",
                        "Installing iputils-ping (20240905-r1) to root...",
                        "Downloading https://downloads.openwrt.org/releases/24.10.8/packages/aarch64_cortex-a53/base/" +
                            "iputils-ping_20240905-r1_aarch64_cortex-a53.ipk",
                        "Collected errors:",
                        " * satisfy_dependencies_for: Cannot satisfy the following dependencies for iputils-ping:",
                        " * \tkmod-crypto-md5",
                        " * opkg_install_cmd: Cannot install package iputils-ping.",
                        "___wrt___ sizes", "iputils-ping|30720 B",
                        "___wrt___ df", "/dev/ubi0_3  86392  2532  79476  3% /overlay",
                    ).joinToString("\n"),
                    "", 0,
                )
                else -> null
            }
        }
        s.load()
        assertEquals(
            "iputils-ping needs the kernel module kmod-crypto-md5, which the opkg feed has no build of " +
                "for this router's kernel.",
            s.planInstall(DiagOffer.PING6).problem?.en(),
        )
    }

    @Test
    fun `a Stop on ping -6 looks for ping, the program its run started, whatever a later read says`() = runTest {
        val s = store()
        s.apply(Parsers.diagProbe(probeOutput("ping traceroute nslookup traceroute6", iputils = true)))
        s.pick(DiagTool.PING6)
        s.target = "2606:4700:4700::1111"
        assertTrue(s.start())
        runCurrent()
        router.lines.send("___wrt___ pid 4242")
        runCurrent()
        // A read mid-run that finds busybox's ping6 doesn't change what is running.
        s.apply(Parsers.diagProbe(probeOutput("ping traceroute nslookup ping6 traceroute6", iputils = true)))
        assertEquals(DiagProgram.PING6, s.program)

        s.stop()
        runCurrent()
        assertEquals(listOf(Commands.diagStop(4242, DiagProgram.IPUTILS_PING6)), router.execs)
        assertTrue(router.execs.single().contains("/comm 2>/dev/null)\" = ping ]"))
        advanceUntilIdle()
        assertEquals(DiagPhase.STOPPED, s.phase)
        assertEquals(StopCheck.GONE, s.stopCheck)
    }

    /** The existing plan's answer for iputils-tracepath on an opkg router (24.10): it needs libc alone. */
    private val tracepathPlan = listOf(
        "___wrt___ pm", "opkg",
        "___wrt___ plan", "Installing iputils-tracepath (20240905-r1) to root...",
        "___wrt___ sizes", "iputils-tracepath|71680 B",
        "___wrt___ df", "/dev/ubi0_3  86392  2532  79476  3% /overlay",
    ).joinToString("\n")

    @Test
    fun `with neither ping6 nor traceroute6 each package is offered on its own, and with iputils-tracepath in Traceroute6 runs tracepath -6`() = runTest {
        val s = store()
        var tools = "ping traceroute nslookup"
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE -> ExecResult(probeOutput(tools, iputils = false), "", 0)
                Commands.installPlan("iputils-tracepath") -> ExecResult(tracepathPlan, "", 0)
                Commands.installPackage("iputils-tracepath") -> {
                    tools += " tracepath"
                    ExecResult("Installing iputils-tracepath (20240905-r1) to root...\nConfiguring iputils-tracepath.\ninstalled\n", "", 0)
                }
                else -> null
            }
        }
        s.load()
        assertEquals(DiagnosticsStore.BASE_TOOLS, s.tools)
        assertEquals(listOf(DiagTool.PING6, DiagTool.TRACEROUTE6), s.missingV6)
        assertEquals(listOf(DiagOffer.PING6, DiagOffer.TRACEROUTE6), s.offers)

        val plan = s.planInstall(DiagOffer.TRACEROUTE6)
        assertNull(plan.problem)
        assertEquals("opkg", plan.packageManager)
        assertEquals(listOf("iputils-tracepath"), plan.packages.map { it.first })
        assertEquals(79_476L, plan.availKb)

        assertEquals("Installed iputils-tracepath. Traceroute6 runs tracepath -6.", s.install(DiagOffer.TRACEROUTE6).text.en())
        assertEquals(Commands.DIAG_PROBE, router.execs.last())
        assertEquals(DiagnosticsStore.BASE_TOOLS + DiagTool.TRACEROUTE6, s.tools)
        // ping6 is still missing and still offered; ping is still busybox's.
        assertEquals(listOf(DiagOffer.PING6), s.offers)
        assertEquals(DiagProgram.PING, s.programs[DiagTool.PING])

        s.pick(DiagTool.TRACEROUTE6)
        assertEquals(DiagProgram.TRACEPATH, s.program)
        s.device = "pppoe-wan"
        s.target = "2606:4700:4700::1111"
        // tracepath has no interface option: the one picked stays out of its command.
        assertEquals("tracepath -6 -n -m 30 '2606:4700:4700::1111'", s.preview)
        s.pick(DiagTool.TRACEROUTE)
        assertEquals("traceroute -n -q 1 -w 2 -m 30 -i 'pppoe-wan' '2606:4700:4700::1111'", s.preview)
    }

    /**
     * Put in from System › Packages or a terminal since the page last read the router: apk's
     * simulate then has nothing to do and says only OK, and opkg says it is up to date. Either
     * is a plan with a problem, so the page reads the router again and goes by what it finds.
     */
    @Test
    fun `a plan that finds the package already there reads the router again, and says what runs now`() = runTest {
        val s = store()
        var iputils = false
        var tools = "ping traceroute nslookup"
        fun plan(pm: String, text: String) = listOf(
            "___wrt___ pm", pm, "___wrt___ plan", text, "___wrt___ sizes",
            "___wrt___ df", "/dev/ubi0_3  86392  2532  79476  3% /overlay",
        ).joinToString("\n")
        var pingPlan = plan(
            "apk",
            "ERROR: unable to select packages:\n  iputils-ping (no such package):\n    required by: world[iputils-ping]",
        )
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE -> ExecResult(probeOutput(tools, iputils), "", 0)
                Commands.installPlan("iputils-ping") -> ExecResult(pingPlan, "", 0)
                Commands.installPlan("iputils-tracepath") -> ExecResult(
                    plan("opkg", "Package iputils-tracepath (20240905-r1) installed in root is up to date."), "", 0,
                )
                else -> null
            }
        }
        s.load()
        assertEquals(listOf(DiagOffer.PING6, DiagOffer.TRACEROUTE6), s.offers)

        // Not in the feed: the read after the plan finds nothing new, and the plan's problem stands.
        router.execs.clear()
        assertEquals(
            Parsers.installPlan(Parsers.sections(pingPlan), "iputils-ping").problem?.en(),
            s.planInstall(DiagOffer.PING6).problem?.en(),
        )
        assertEquals(listOf(Commands.installPlan("iputils-ping"), Commands.DIAG_PROBE), router.execs)
        assertEquals(listOf(DiagOffer.PING6, DiagOffer.TRACEROUTE6), s.offers)

        // iputils-ping went in from a terminal meanwhile.
        iputils = true
        pingPlan = plan("apk", "OK: 33.4 MiB in 193 packages")
        assertEquals("Nothing to install: Ping6 already runs ping -6 on this router.", s.planInstall(DiagOffer.PING6).problem?.en())
        assertEquals(listOf(DiagOffer.TRACEROUTE6), s.offers)
        assertTrue(DiagTool.PING6 in s.tools)

        // iputils-tracepath from System › Packages.
        tools += " tracepath"
        assertEquals(
            "Nothing to install: Traceroute6 already runs tracepath -6 on this router.",
            s.planInstall(DiagOffer.TRACEROUTE6).problem?.en(),
        )
        assertTrue(s.offers.isEmpty())
        assertTrue(DiagTool.TRACEROUTE6 in s.tools)
    }

    @Test
    fun `a tracepath run counts its hops from its own lines, which can all come at the end`() = runTest {
        val s = store()
        s.apply(Parsers.diagProbe(probeOutput("ping traceroute nslookup tracepath", iputils = false)))
        s.pick(DiagTool.TRACEROUTE6)
        s.target = "2606:4700:4700::1111"
        assertTrue(s.start())
        runCurrent()
        assertEquals(listOf(Commands.diagRun("tracepath -6 -n -m 30 '2606:4700:4700::1111'")), router.streams)
        router.lines.send("___wrt___ pid 4242")
        // Its first line comes at once; with no terminal to write to, it holds the rest back.
        router.lines.send(" 1?: [LOCALHOST]                      pmtu 1500")
        runCurrent()
        // None printed yet is not none probed: no count rather than a wrong one.
        assertNull(s.hops)
        listOf(
            " 1:  2a02:8071:b3c::1                                      0.512ms ",
            " 1:  2a02:8071:b3c::1                                      0.480ms ",
            " 2:  no reply",
            " 3:  2606:4700:4700::1111                                  9.870ms reached",
            "     Resume: pmtu 1500 hops 3 back 3 ",
        ).forEach { router.lines.send(it) }
        router.lines.close()
        advanceUntilIdle()
        assertEquals(DiagPhase.DONE, s.phase)
        assertEquals(3, s.hops)
    }

    @Test
    fun `busybox traceroute6 hops count as they land, and other tools have none`() = runTest {
        val s = store()
        s.apply(Parsers.diagProbe(probeOutput("ping traceroute nslookup ping6 traceroute6", iputils = false)))
        s.pick(DiagTool.TRACEROUTE6)
        s.target = "2606:4700:4700::1111"
        assertTrue(s.start())
        runCurrent()
        router.lines.send("___wrt___ pid 4242")
        router.lines.send("traceroute to 2606:4700:4700::1111 (2606:4700:4700::1111), 30 hops max, 64 byte packets")
        runCurrent()
        assertEquals(0, s.hops)
        router.lines.send(" 1  2a02:8071:b3c::1  0.512 ms")
        runCurrent()
        assertEquals(1, s.hops)
        router.lines.close()
        advanceUntilIdle()

        router.lines = Channel(Channel.UNLIMITED)
        s.pick(DiagTool.PING6)
        assertTrue(s.start())
        runCurrent()
        assertNull(s.hops)
    }

    @Test
    fun `a Stop on tracepath ends tracepath, and the hops it held back go with it`() = runTest {
        val s = store()
        s.apply(Parsers.diagProbe(probeOutput("ping traceroute nslookup tracepath", iputils = false)))
        s.pick(DiagTool.TRACEROUTE6)
        s.target = "2606:4700:4700::1111"
        assertTrue(s.start())
        runCurrent()
        router.lines.send("___wrt___ pid 4243")
        router.lines.send(" 1?: [LOCALHOST]                      pmtu 1500")
        runCurrent()
        // SIGINT ends tracepath there and then: it has no handler, and nothing flushes what it held.
        router.stopLines = emptyList()
        s.stop()
        runCurrent()
        assertEquals(listOf(Commands.diagStop(4243, DiagProgram.TRACEPATH)), router.execs)
        assertTrue(router.execs.single().contains("/comm 2>/dev/null)\" = tracepath ]"))
        advanceUntilIdle()
        assertEquals(DiagPhase.STOPPED, s.phase)
        assertEquals(StopCheck.GONE, s.stopCheck)
        assertEquals(listOf(" 1?: [LOCALHOST]                      pmtu 1500"), s.output.toList())
        // It probed, but the hops went with it: no count, rather than 0.
        assertNull(s.hops)
    }

    @Test
    fun `an install opkg refuses keeps the offer and says why, from what opkg printed`() = runTest {
        val s = store()
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE -> ExecResult(probeOutput("ping traceroute nslookup ping6", iputils = false), "", 0)
                // opkg names a package it can't find as it goes, on stdout; its collected errors follow on stderr.
                Commands.installPackage("iputils-tracepath") -> ExecResult(
                    "Unknown package 'iputils-tracepath'.\n",
                    "Collected errors:\n * opkg_install_cmd: Cannot install package iputils-tracepath.\n",
                    1,
                )
                else -> null
            }
        }
        s.load()
        assertEquals(listOf(DiagOffer.TRACEROUTE6), s.offers)
        assertEquals("Failed: Unknown package 'iputils-tracepath'.", s.install(DiagOffer.TRACEROUTE6).text.en())
        assertEquals(Commands.DIAG_PROBE, router.execs.last())
        assertEquals(listOf(DiagOffer.TRACEROUTE6), s.offers)

        // Out of room: the first collected error is the cause; the last only says it failed.
        assertEquals(
            "verify_pkg_installable: Only have 40kb available on filesystem /, pkg iputils-tracepath needs 70",
            DiagnosticsStore.said(
                ExecResult(
                    "",
                    "Collected errors:\n * verify_pkg_installable: Only have 40kb available on filesystem /, " +
                        "pkg iputils-tracepath needs 70\n * opkg_install_cmd: Cannot install package iputils-tracepath.\n",
                    1,
                ),
            ),
        )
    }

    @Test
    fun `an install that doesn't answer still reads the router again, and goes by what it finds`() = runTest {
        val s = store()
        var tools = "ping traceroute nslookup ping6"
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE -> ExecResult(probeOutput(tools, iputils = false), "", 0)
                Commands.installPackage("iputils-tracepath") -> {
                    // It went in on slow flash after all; the app had stopped waiting.
                    tools += " tracepath"
                    throw SshException.Timeout("installing")
                }
                else -> null
            }
        }
        s.load()
        assertEquals(
            "iputils-tracepath is in, though the install didn't answer (Timed out: installing). Traceroute6 runs tracepath -6.",
            s.install(DiagOffer.TRACEROUTE6).text.en(),
        )
        assertEquals(Commands.DIAG_PROBE, router.execs.last())
        assertTrue(DiagTool.TRACEROUTE6 in s.tools)
        assertTrue(s.offers.isEmpty())

        // Nothing went in: then it failed, and says how.
        tools = "ping traceroute nslookup ping6"
        s.load()
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE -> ExecResult(probeOutput(tools, iputils = false), "", 0)
                Commands.installPackage("iputils-tracepath") -> throw SshException.Timeout("installing")
                else -> null
            }
        }
        assertEquals("Failed: Timed out: installing", s.install(DiagOffer.TRACEROUTE6).text.en())
        assertEquals(listOf(DiagOffer.TRACEROUTE6), s.offers)
    }

    /** Neither reason hides the other: what the install said, and that the check after it couldn't be made. */
    @Test
    fun `an install that fails, then a read of the router that fails too, says both`() = runTest {
        val s = store()
        var readable = true
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE ->
                    if (readable) ExecResult(probeOutput("ping traceroute nslookup traceroute6", iputils = false), "", 0)
                    else throw SshException.Timeout("reading the router")
                Commands.installPackage("iputils-ping") -> {
                    readable = false
                    ExecResult(
                        "",
                        "ERROR: unable to select packages:\n  kmod-crypto-md5 (no such package):\n" +
                            "    required by: iputils-ping-20250605-r1[kmod-crypto-md5]\n",
                        1,
                    )
                }
                else -> null
            }
        }
        s.load()
        assertEquals(
            "Failed: ERROR: unable to select packages: kmod-crypto-md5 (no such package); " +
                "re-reading the router failed too: Timed out: reading the router",
            s.install(DiagOffer.PING6).text.en(),
        )
        // The same for an install that didn't answer at all.
        router.answer = { cmd ->
            when (cmd) {
                Commands.DIAG_PROBE -> throw SshException.Timeout("reading the router")
                Commands.installPackage("iputils-ping") -> throw SshException.Timeout("installing")
                else -> null
            }
        }
        assertEquals(
            "Failed: Timed out: installing; re-reading the router failed too: Timed out: reading the router",
            s.install(DiagOffer.PING6).text.en(),
        )
        assertEquals(listOf(DiagOffer.PING6), s.offers)
    }

    @Test
    fun `interfaces are listed once per device, uplinks first, down ones left out`() {
        val sources = DiagnosticsStore.sourcesOf(Parsers.wanLinks(WAN_DUMP))
        assertEquals(
            listOf(
                DiagSource("pppoe-wan", listOf("wan", "wan6"), "82.44.19.7"),
                DiagSource("br-lan", listOf("lan"), "192.168.1.1"),
            ),
            sources,
        )
    }

    @Test
    fun `an interface that disappears is dropped back to the default route`() = runTest {
        val s = store()
        s.apply(Parsers.diagProbe("___wrt___ dump\n$WAN_DUMP"))
        s.device = "pppoe-wan"
        s.apply(Parsers.diagProbe("___wrt___ dump\n{}"))
        assertNull(s.device)
    }

    @Test
    fun `recent targets are newest first, without repeats, capped, per router`() {
        var list = emptyList<String>()
        listOf("1.1.1.1", "openwrt.org", "kids-tablet", "OpenWrt.org").forEach { list = RecentTargets.push(list, it) }
        assertEquals(listOf("OpenWrt.org", "kids-tablet", "1.1.1.1"), list)
        repeat(10) { list = RecentTargets.push(list, "host$it") }
        assertEquals(RecentTargets.MAX, list.size)
        assertEquals("host9", list.first())

        assertEquals(list, RecentTargets.decode(RecentTargets.encode(list)))
        assertTrue(RecentTargets.key("home") != RecentTargets.key("office"))
    }

    /** They go back onto a command line, so a stored entry gets the same gate as a typed one. */
    @Test
    fun `a stored target that is not one any more is dropped on read`() {
        assertEquals(
            listOf("1.1.1.1", "openwrt.org"),
            RecentTargets.decode("1.1.1.1\n-f\n\$(reboot)\nopenwrt.org\na b\n1.1.1.1"),
        )
        assertTrue(RecentTargets.decode(null).isEmpty())
        assertTrue(RecentTargets.decode("").isEmpty())
    }
}
