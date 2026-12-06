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
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.UpnpSwitches
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 1_764_700_000L

/**
 * A router running miniupnpd, as far as the page goes. It answers the read from what it holds
 * now. uci takes a batch at once; procd's side of a restart, start or stop shows only after
 * [lag] re-reads, as it would on a router that is still starting the daemon. Every command line
 * is recorded.
 */
private class UpnpRouter(override val target: SshTarget) : SshConnection {
    val execs = mutableListOf<String>()
    var installed = true
    val uci = linkedMapOf("enabled" to "1", "enable_upnp" to "1", "enable_natpmp" to "0", "secure_mode" to "1")
    var running = true
    var pid = 2345
    var boot = true
    val leases = mutableListOf(
        "UDP:3074:192.168.1.52:3074:0:Teredo",
        "TCP:21344:192.168.1.10:32400:${NOW + 3_600}:Plex Media Server",
    )

    /** Re-reads after a service change that still show the daemon as it was. */
    var lag = 1

    /** miniupnpd exits as soon as it starts (no WAN, say). */
    var neverRuns = false

    /** The restart doesn't happen: the old daemon keeps running under its old pid. */
    var restartIgnored = false

    /** uci doesn't take the batch: nothing changes, not even in /tmp/.uci. */
    var batchRefused = false

    /**
     * The batch lands in /tmp/.uci, which `uci show` reads too, but the commit fails (a full
     * overlay, say): `uci changes` still lists the lines, and the service line after `&&` doesn't run.
     */
    var commitFails = false
    var applyExit = 0

    /** The batch lands and the service line runs, but the answer is lost: exec times out. */
    var applyLost = false

    /** Remove's command runs on, but the link drops before its marker comes back: no output, exit -1. */
    var removeDrops = false

    /** Remove's sed can't write the lease file: no marker, and the start's exit 0. */
    var editFails = false

    /** The old daemon outlives Remove's 5 s wait, so the command leaves the file and starts it again. */
    var lingers = false

    /** What `uci changes upnpd` lists. */
    val pending = mutableListOf<String>()

    /** The device asks for the same port again as soon as miniupnpd is back. */
    var asksAgain = false

    var installLands = true

    /** Holds the read until a test lets it go. */
    var gate: CompletableDeferred<Unit>? = null

    private var change: (() -> Unit)? = null
    private var changeIn = 0

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        return when {
            command == Commands.UPNP_STATE -> {
                gate?.await()
                tick()
                ExecResult(state(), "", 0)
            }
            command.startsWith("uci batch <<'WRTPULSE_EOF'\n") -> batch(command)
            command.startsWith("uci commit upnpd && ") -> commit(command)
            command.startsWith("trap '' HUP PIPE;") -> remove(command)
            command == Commands.upnpPlan("miniupnpd-nftables") -> ExecResult(PLAN, "", 0)
            command == Commands.upnpInstall("miniupnpd-nftables") -> if (installLands) {
                installed = true
                uci.clear()
                uci.putAll(mapOf("enabled" to "0", "enable_upnp" to "1", "enable_natpmp" to "1", "secure_mode" to "1"))
                running = false
                ExecResult("/usr/sbin/miniupnpd\n", "", 0)
            } else {
                ExecResult("", "ERROR: unable to select packages:\n  miniupnpd-nftables (no such package)", 1)
            }
            else -> ExecResult("", "unexpected: $command", 127)
        }
    }

    /** The batch goes into uci's delta, which `uci show` reads at once; then the commit and the rest. */
    private fun batch(command: String): ExecResult {
        if (!batchRefused) {
            Regex("""^set upnpd\.config\.(\w+)='([01])'$""", RegexOption.MULTILINE).findAll(command).forEach {
                uci[it.groupValues[1]] = it.groupValues[2]
                pending += "upnpd.config.${it.groupValues[1]}='${it.groupValues[2]}'"
            }
        }
        return commit(command)
    }

    /** `uci commit upnpd`, then the service line after its `&&`: how every Apply command ends. */
    private fun commit(command: String): ExecResult {
        if (commitFails) return ExecResult("", "uci: I/O error", 1)
        pending.clear()
        when {
            command.endsWith(Commands.upnpService(true)) -> pend {
                boot = true
                if (!(restartIgnored && running)) {
                    running = !neverRuns
                    pid += 100
                }
            }
            command.endsWith(Commands.upnpService(false)) -> pend {
                running = false
                boot = false
            }
            else -> return ExecResult("", "unexpected batch: $command", 127)
        }
        if (applyLost) throw SshException.Timeout("uci batch")
        return ExecResult("", "", applyExit)
    }

    private fun remove(command: String): ExecResult {
        val key = Regex("m='\\^([^']*)'").find(command)!!.groupValues[1].replace("\\.", ".")
        if (!running) return ExecResult("${Commands.UPNP_NOT_RUNNING}\n", "", 0)
        val line = leases.firstOrNull { it.startsWith(key) } ?: return ExecResult("${Commands.UPNP_GONE}\n", "", 0)
        if (!lingers && !editFails) leases.removeAll { it.startsWith(key) }
        running = false
        pend {
            running = !neverRuns
            pid += 100
            if (asksAgain) leases += line.substringBeforeLast(':').substringBeforeLast(':') + ":${NOW + 7_200}:again"
        }
        return when {
            removeDrops -> ExecResult("", "", -1)
            lingers -> ExecResult("${Commands.UPNP_STILL_RUNNING}\n", "", 0)
            editFails -> ExecResult("", "sed: can't create temp file '/var/run/miniupnpd.leasesXXXXXX': No space left on device", 0)
            else -> ExecResult("${Commands.UPNP_REMOVED}\n", "", 0)
        }
    }

    private fun pend(then: () -> Unit) {
        change = then
        changeIn = lag
    }

    /** One read passes; once [lag] have, the change shows. */
    private fun tick() {
        val c = change ?: return
        if (changeIn-- <= 0) {
            c()
            change = null
        }
    }

    fun state(): String = buildString {
        append("${Commands.SECTION} now\n$NOW\n")
        append("${Commands.SECTION} bin\n${if (installed) "/usr/sbin/miniupnpd" else ""}\n")
        append("${Commands.SECTION} init\n${if (installed) "present" else ""}\n")
        append("${Commands.SECTION} boot\n${if (installed && boot) "enabled" else ""}\n")
        append("${Commands.SECTION} fw4\n/sbin/fw4\n")
        append("${Commands.SECTION} uci\n")
        if (installed) {
            append("upnpd.config=upnpd\n")
            uci.forEach { (k, v) -> append("upnpd.config.$k='$v'\n") }
            append("upnpd.config.upnp_lease_file='/var/run/miniupnpd.leases'\n")
        }
        append("${Commands.SECTION} changes\n")
        pending.forEach { append(it).append('\n') }
        append("${Commands.SECTION} service\n")
        append(if (installed && running) """{ "miniupnpd": { "instances": { "instance1": { "running": true, "pid": $pid } } } }""" else "{ }")
        append("\n${Commands.SECTION} leases\n")
        if (installed) leases.forEach { append(it).append('\n') }
        append("${Commands.SECTION} leaselines\n${if (installed) leases.size.toString() else ""}\n")
        append("${Commands.SECTION} wan\n100.64.0.1\n")
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = ExecResult("", "", 0)
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {
        isConnected = false
    }

    companion object {
        val PLAN = listOf(
            "${Commands.SECTION} pm", "apk",
            "${Commands.SECTION} plan",
            "(1/2) Installing libnftnl (1.2.8-r1)",
            "(2/2) Installing miniupnpd-nftables (2.3.9-r2)",
            "${Commands.SECTION} sizes", "libnftnl|62 KiB", "miniupnpd-nftables|141 KiB",
            "${Commands.SECTION} df", "/dev/root  102400  20480  81920  20% /overlay",
        ).joinToString("\n")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class UpnpStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home")
    private val router = UpnpRouter(target)
    private val session = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
                if (router.isConnected) router else throw SshException.Unreachable(target, null)
        },
        { SshAuth.Password(CharArray(0)) },
    )
    private val kept = mutableListOf<Boolean>()

    private fun store() = UpnpStore(session).also { s -> s.afterApply = { kept += it } }

    /** The commands after the first read, which every test starts from. */
    private fun writes(): List<String> = router.execs.drop(1).filter { it != Commands.UPNP_STATE }

    private fun shipped() {
        router.uci.clear()
        router.uci.putAll(mapOf("enabled" to "0", "enable_upnp" to "1", "enable_natpmp" to "1", "secure_mode" to "1"))
        router.running = false
        router.boot = true
    }

    @Test
    fun `one exact command reads the switches, procd, the lease file and the WAN`() = runTest {
        val s = store()
        s.clientName = { ip -> mapOf("192.168.1.52" to "xbox-series-s")[ip] }
        s.load()
        assertEquals(listOf(Commands.UPNP_STATE), router.execs)
        val st = s.state!!
        assertTrue(st.running)
        assertEquals(2345, st.pid)
        assertEquals(UpnpSwitches(igd = true, natpmp = false, secure = true), s.switches())
        assertEquals(listOf("UDP:3074:192.168.1.52:3074:", "TCP:21344:192.168.1.10:32400:"), st.leases.map { it.key })
        assertEquals("xbox-series-s", s.clientName(st.leases.first().intAddr))
        assertNull(s.clientName(st.leases.last().intAddr))
        assertEquals(0, s.pendingCount)
    }

    @Test
    fun `a read already in flight answers a second ask instead of stacking another`() = runTest {
        val s = store()
        router.gate = CompletableDeferred()
        launch { s.load() }
        launch { s.load() }
        runCurrent()
        router.gate!!.complete(Unit)
        runCurrent()
        assertEquals(1, router.execs.count { it == Commands.UPNP_STATE })
    }

    @Test
    fun `a switch stages its uci line, and switching it back unstages it`() = runTest {
        val s = store()
        s.load()
        s.setNatpmp(true)
        assertEquals(listOf("set upnpd.config.enable_natpmp='1'"), s.ops())
        assertEquals(1, s.pendingCount)
        assertEquals(
            listOf("- upnpd.config.enable_natpmp='0'" to false, "+ upnpd.config.enable_natpmp='1'" to true),
            s.diffLines(),
        )
        s.setNatpmp(false)
        assertNull(s.staged)
        assertEquals(0, s.pendingCount)
        s.setSecure(false)
        s.revert()
        assertEquals(0, s.pendingCount)
        // Staging touched nothing on the router.
        assertEquals(emptyList<String>(), writes())
    }

    @Test
    fun `the note shows while a protocol is on, staged or applied, and widens without secure mode`() = runTest {
        shipped()
        val s = store()
        s.load()
        assertFalse(s.exposes())
        s.setIgd(true)
        assertTrue(s.exposes())
        assertFalse(s.exposesOthers())
        s.setSecure(false)
        assertTrue(s.exposesOthers())
        s.revert()

        router.uci.putAll(mapOf("enabled" to "1", "secure_mode" to "0"))
        router.running = true
        s.load()
        s.setIgd(false)
        s.setNatpmp(false)
        // Both staged off, but until Apply the router still lets devices map, to any device.
        assertTrue(s.exposes())
        assertTrue(s.exposesOthers())
    }

    @Test
    fun `turning IGD on from the package's defaults writes enabled and keeps NAT-PMP off, then starts it`() = runTest {
        shipped()
        val s = store()
        s.load()
        s.setIgd(true)
        val ops = listOf("set upnpd.config.enabled='1'", "set upnpd.config.enable_natpmp='0'")
        assertEquals(ops, s.ops())
        assertEquals(2, s.pendingCount)
        assertTrue(s.apply())
        assertEquals(Commands.upnpApply(ops, on = true), writes().single())
        assertEquals(UpnpOutcome.Tone.OK, s.outcome!!.tone)
        assertTrue(s.outcome!!.message.en(), s.outcome!!.message.en().contains("enabled='1'"))
        assertTrue(s.outcome!!.message.en(), s.outcome!!.message.en().contains("running (pid 2445) and starts at boot"))
        assertNull(s.staged)
        assertEquals(listOf(true), kept)
        assertEquals(UpnpSwitches(igd = true, natpmp = false, secure = true), s.switches())
        assertFalse(s.applying)
    }

    @Test
    fun `a restart isn't done until procd shows a new pid`() = runTest {
        router.lag = 3
        val s = store()
        s.load()
        s.setNatpmp(true)
        assertTrue(s.apply())
        // Three re-reads still showed the old daemon; the fourth the new one.
        assertEquals(1 + 4, router.execs.count { it == Commands.UPNP_STATE })
        assertEquals(2445, s.state!!.pid)
    }

    @Test
    fun `a daemon that keeps its old pid hasn't loaded the change, and says so`() = runTest {
        router.restartIgnored = true
        val s = store()
        s.load()
        s.setNatpmp(true)
        assertFalse(s.apply())
        val o = s.outcome!!
        assertEquals(UpnpOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("still runs as pid 2345"))
        // uci holds the change, so nothing stays staged; the service is the problem.
        assertNull(s.staged)
        assertEquals(1 + 10, router.execs.count { it == Commands.UPNP_STATE })
        assertEquals(listOf(false), kept)
    }

    @Test
    fun `a daemon that won't run is reported with where to look, not as applied`() = runTest {
        shipped()
        router.neverRuns = true
        val s = store()
        s.load()
        s.setIgd(true)
        s.setNatpmp(true)
        assertFalse(s.apply())
        val o = s.outcome!!
        assertEquals(UpnpOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("miniupnpd isn't running"))
        assertTrue(o.message.en(), o.message.en().contains("logread -e miniupnpd"))
        assertTrue(o.message.en(), o.message.en().contains("uci reads enabled='1'"))
    }

    @Test
    fun `both off stops and disables miniupnpd, and waits until procd shows it`() = runTest {
        router.lag = 2
        val s = store()
        s.load()
        s.setIgd(false)
        assertEquals(listOf("set upnpd.config.enabled='0'"), s.ops())
        assertTrue(s.apply())
        assertTrue(writes().single().endsWith("uci commit upnpd && ${Commands.upnpService(false)}"))
        assertFalse(s.state!!.running)
        assertFalse(s.state!!.bootEnabled)
        assertTrue(s.outcome!!.message.en(), s.outcome!!.message.en().contains("stopped and no longer starts at boot"))
    }

    @Test
    fun `a batch uci doesn't take keeps the change staged`() = runTest {
        router.batchRefused = true
        router.applyExit = 1
        val s = store()
        s.load()
        s.setNatpmp(true)
        assertFalse(s.apply())
        val o = s.outcome!!
        assertTrue(o.message.en(), o.message.en().contains("uci still doesn't hold enable_natpmp='1'"))
        assertTrue(o.message.en(), o.message.en().contains("exited 1"))
        assertEquals(1, s.pendingCount)
    }

    @Test
    fun `a commit that fails leaves the lines uncommitted, and that isn't called applied`() = runTest {
        router.commitFails = true
        val s = store()
        s.load()
        s.setNatpmp(true)
        assertFalse(s.apply())
        val o = s.outcome!!
        assertEquals(UpnpOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("didn't commit them: uci changes upnpd still lists upnpd.config.enable_natpmp='1'"))
        assertTrue(o.message.en(), o.message.en().contains("exited 1: uci: I/O error"))
        // uci show reads the staged line as set, but it isn't on flash, so it isn't taken as held.
        assertEquals("1", s.state!!.config.enableNatpmp)
        assertEquals(listOf("upnpd.config.enable_natpmp='1'"), s.state!!.uncommitted)
        assertEquals(UpnpSwitches(igd = true, natpmp = true, secure = true), s.staged)
        // The service line runs only after a commit: same daemon.
        assertEquals(2345, s.state!!.pid)
        assertEquals(1 + 10, router.execs.count { it == Commands.UPNP_STATE })
        assertEquals(listOf(false), kept)
    }

    @Test
    fun `a change whose commit failed stays on offer, and Apply then commits it and runs the service line`() = runTest {
        router.commitFails = true
        val s = store()
        s.load()
        s.setNatpmp(true)
        assertFalse(s.apply())
        val sent = writes().size
        // uci show reads the batch as set, so no line is left to write, but none of it is on flash.
        assertEquals(emptyList<String>(), s.ops())
        assertTrue(s.commitOnly)
        assertEquals(1, s.pendingCount)
        // The overlay is still full: the commit fails again, says so again, and stays on offer.
        assertFalse(s.apply())
        assertEquals(listOf(Commands.upnpCommit(on = true)), writes().drop(sent))
        assertTrue(s.outcome!!.message.en(), s.outcome!!.message.en().contains("didn't commit them"))
        assertTrue(s.commitOnly)
        assertEquals(2345, s.state!!.pid)
        // Room again: Apply runs what the failed commit skipped, and nothing more.
        router.commitFails = false
        assertTrue(s.apply())
        assertEquals(listOf(Commands.upnpCommit(on = true), Commands.upnpCommit(on = true)), writes().drop(sent))
        val o = s.outcome!!
        assertEquals(UpnpOutcome.Tone.OK, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("enable_natpmp='1'"))
        assertTrue(o.message.en(), o.message.en().contains("running (pid 2445) and starts at boot"))
        assertEquals(emptyList<String>(), s.state!!.uncommitted)
        assertNull(s.staged)
        assertFalse(s.commitOnly)
        assertEquals(0, s.pendingCount)
        assertEquals(listOf(false, false, true), kept)
    }

    @Test
    fun `revert drops the offer to commit, and the lines stay listed as uncommitted`() = runTest {
        router.commitFails = true
        val s = store()
        s.load()
        s.setNatpmp(true)
        assertFalse(s.apply())
        s.revert()
        assertFalse(s.commitOnly)
        assertEquals(0, s.pendingCount)
        // The page's amber line still has them, to say a reboot loses them.
        assertEquals(listOf("upnpd.config.enable_natpmp='1'"), s.state!!.uncommitted)
        // Nothing staged, so Apply has nothing to run.
        val sent = writes().size
        assertTrue(s.apply())
        assertEquals(sent, writes().size)
    }

    @Test
    fun `a dropped link during apply is a failure with the change still staged`() = runTest {
        val s = store()
        s.load()
        s.setNatpmp(true)
        router.isConnected = false
        assertFalse(s.apply())
        assertEquals(UpnpOutcome.Tone.FAILED, s.outcome!!.tone)
        assertTrue(s.outcome!!.message.en(), s.outcome!!.message.en().contains("couldn't be re-read either, so the change stays staged"))
        assertEquals(1, s.pendingCount)
        assertFalse(s.applying)
    }

    @Test
    fun `an apply whose answer is lost is re-read, and a change uci holds is unstaged`() = runTest {
        router.applyLost = true
        val s = store()
        s.load()
        s.setNatpmp(true)
        assertFalse(s.apply())
        val o = s.outcome!!
        assertEquals(UpnpOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().startsWith("Couldn't apply: Timed out: uci batch."))
        assertTrue(
            o.message.en(),
            o.message.en().contains("Re-read: uci reads enabled='1', enable_upnp='1', enable_natpmp='1', secure_mode='1', so uci has the change"),
        )
        assertNull(s.staged)
        assertEquals(0, s.pendingCount)
        assertEquals(listOf(false), kept)
        // One batch, then one read: nothing is run twice.
        assertEquals(1, router.execs.count { it.startsWith("uci batch") })
        assertEquals(2, router.execs.count { it == Commands.UPNP_STATE })
        assertFalse(s.applying)
    }

    @Test
    fun `remove runs the exact command, then re-reads until miniupnpd is back without the mapping`() = runTest {
        val s = store()
        s.load()
        val xbox = s.state!!.leases.first()
        val o = s.remove(xbox)
        assertEquals(Commands.upnpRemove(xbox), writes().single())
        assertEquals(UpnpOutcome.Tone.OK, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("Removed UDP 3074 → 192.168.1.52:3074"))
        assertTrue(o.message.en(), o.message.en().contains("no longer lists it"))
        assertEquals(listOf("TCP:21344:192.168.1.10:32400:"), s.state!!.leases.map { it.key })
        assertNull(s.removing)
        assertFalse(s.applying)
    }

    @Test
    fun `a device that asks for the port again straight away is said so, not called a failure`() = runTest {
        router.asksAgain = true
        val s = store()
        s.load()
        val o = s.remove(s.state!!.leases.first())
        assertEquals(UpnpOutcome.Tone.NOTE, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("192.168.1.52 has asked for UDP 3074 again"))
    }

    @Test
    fun `a mapping that went before the remove changes nothing`() = runTest {
        val s = store()
        s.load()
        val xbox = s.state!!.leases.first()
        router.leases.removeAt(0)
        val o = s.remove(xbox)
        assertEquals(UpnpOutcome.Tone.NOTE, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("already gone"))
        assertEquals(2345, s.state!!.pid)
    }

    @Test
    fun `remove is refused with nothing run while miniupnpd is stopped`() = runTest {
        val s = store()
        s.load()
        val xbox = s.state!!.leases.first()
        router.running = false
        s.load()
        val o = s.remove(xbox)
        assertEquals(UpnpOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("isn't running"))
        assertEquals(emptyList<String>(), writes())
    }

    @Test
    fun `remove is refused with nothing run while an apply is still settling`() = runTest {
        val s = store()
        s.load()
        val xbox = s.state!!.leases.first()
        s.setNatpmp(true)
        val apply = launch { s.apply() }
        runCurrent()
        assertTrue(s.applying)
        val o = s.remove(xbox)
        assertEquals(UpnpOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("Another change is still running"))
        // The refusal is the caller's to see; the page's outcome stays the Apply's.
        assertNull(s.outcome)
        apply.join()
        assertEquals(UpnpOutcome.Tone.OK, s.outcome!!.tone)
        assertFalse(router.execs.any { it.startsWith("trap '' HUP PIPE;") })
    }

    @Test
    fun `a second remove while one runs is turned away without covering the first's outcome`() = runTest {
        val s = store()
        s.load()
        val (xbox, plex) = s.state!!.leases
        val first = launch { s.remove(xbox) }
        runCurrent()
        assertTrue(s.applying)
        val o = s.remove(plex)
        assertEquals(UpnpOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("Another change is still running"))
        assertNull(s.outcome)
        first.join()
        assertEquals(UpnpOutcome.Tone.OK, s.outcome!!.tone)
        assertTrue(s.outcome!!.message.en(), s.outcome!!.message.en().contains("Removed UDP 3074"))
        assertEquals(1, router.execs.count { it.startsWith("trap '' HUP PIPE;") })
    }

    @Test
    fun `a remove whose answer is lost is told from the re-read, not called a failed edit`() = runTest {
        router.removeDrops = true
        router.lag = 2
        val s = store()
        s.load()
        val (xbox, plex) = s.state!!.leases
        val o = s.remove(xbox)
        assertEquals(UpnpOutcome.Tone.OK, o.tone)
        assertTrue(o.message.en(), o.message.en().startsWith("Removed UDP 3074 → 192.168.1.52:3074."))
        assertTrue(o.message.en(), o.message.en().contains("didn't report back (exit -1)"))
        assertTrue(o.message.en(), o.message.en().contains("running again (pid 2445) and its lease file no longer lists it"))
        assertFalse(o.message.en(), o.message.en().contains("couldn't be edited"))
        // It waited for the new pid, as a reported remove does: two re-reads still showed it stopped.
        assertEquals(1 + 3, router.execs.count { it == Commands.UPNP_STATE })

        // Lost again, and this time the line is still there: that is said, not blamed on the device.
        router.editFails = true
        val again = s.remove(plex)
        assertEquals(UpnpOutcome.Tone.FAILED, again.tone)
        assertTrue(again.message.en(), again.message.en().contains("its lease file still lists TCP 21344 → 192.168.1.10:32400"))
        assertFalse(again.message.en(), again.message.en().contains("asked for"))
    }

    @Test
    fun `a remove that ran to the end without its marker is a failed edit, in sed's words`() = runTest {
        router.editFails = true
        val s = store()
        s.load()
        val o = s.remove(s.state!!.leases.first())
        assertEquals(UpnpOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().startsWith("The lease file couldn't be edited: sed: can't create temp file"))
    }

    @Test
    fun `a daemon that outlives the stop keeps the mapping in the file, and says so`() = runTest {
        router.lingers = true
        val s = store()
        s.load()
        val o = s.remove(s.state!!.leases.first())
        assertEquals(UpnpOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("still running 5 s after the stop"))
        assertTrue(o.message.en(), o.message.en().contains("UDP 3074 → 192.168.1.52:3074 was left in the lease file"))
        assertEquals(2, router.leases.size)
        assertFalse(s.applying)
    }

    @Test
    fun `a daemon that doesn't come back after a remove is reported`() = runTest {
        router.neverRuns = true
        val s = store()
        s.load()
        val o = s.remove(s.state!!.leases.first())
        assertEquals(UpnpOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("isn't running again"))
    }

    @Test
    fun `miniupnpd is offered through the consent plan, and installed only once it is on the router`() = runTest {
        router.installed = false
        val s = store()
        s.load()
        assertFalse(s.state!!.installed)
        assertEquals("miniupnpd-nftables", s.packageName())
        val plan = s.planInstall()
        assertNull(plan.problem)
        assertEquals(listOf("libnftnl", "miniupnpd-nftables"), plan.packages.map { it.first })
        val outcome = s.install()
        val msg = outcome.text.en()
        assertEquals(Outcome.Kind.Done, outcome.kind)
        assertTrue(msg, msg.startsWith("Installed"))
        assertTrue(msg, msg.contains("stays off until a switch here is applied"))
        assertTrue(s.state!!.installed)
        // The package's defaults: installed, and off.
        assertFalse(s.saved()!!.service)
        assertEquals(
            listOf(Commands.upnpPlan("miniupnpd-nftables"), Commands.upnpInstall("miniupnpd-nftables")),
            writes(),
        )
    }

    @Test
    fun `an install that leaves no miniupnpd fails in the package manager's words`() = runTest {
        router.installed = false
        router.installLands = false
        val s = store()
        s.load()
        val outcome = s.install()
        val msg = outcome.text.en()
        assertEquals(Outcome.Kind.Failed, outcome.kind)
        assertTrue(msg, msg.startsWith("Failed: ERROR: unable to select packages"))
        assertFalse(s.state!!.installed)
    }

    @Test
    fun `the parser and the fake agree on what the router holds`() {
        val st = Parsers.upnpState(router.state())
        assertTrue(st.installed)
        assertEquals("/var/run/miniupnpd.leases", st.config.leaseFile)
        assertEquals("100.64.0.1", st.wanIp)
        assertEquals(2, st.leaseLines)
        assertEquals(emptyList<String>(), st.uncommitted)
    }
}
