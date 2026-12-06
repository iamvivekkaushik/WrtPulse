package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.Outcome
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
import com.vivekkaushik.wrtpulse.ops.SqmDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A PPPoE line: the default route on pppoe-wan, which belongs to wan. */
private const val DUMP = """{"interface":[
 {"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan"},
 {"interface":"wan","up":true,"proto":"pppoe","device":"eth1","l3_device":"pppoe-wan","metric":0,
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"100.64.0.1"}]}
]}"""

/** The WAN is down: no interface holds a default route, so the page has no device to offer. */
private const val NO_ROUTE_DUMP = """{"interface":[
 {"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan"},
 {"interface":"wan","up":false,"proto":"pppoe","device":"eth1"}
]}"""

/** [DUMP] with a backup uplink, wanb on eth2, up but without a default route. */
private const val BACKUP_DUMP = """{"interface":[
 {"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan"},
 {"interface":"wan","up":true,"proto":"pppoe","device":"eth1","l3_device":"pppoe-wan","metric":0,
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"100.64.0.1"}]},
 {"interface":"wanb","up":true,"proto":"dhcp","device":"eth2","l3_device":"eth2","metric":20}
]}"""

/** [BACKUP_DUMP] with wanb holding a default route of its own, at a higher metric than wan's. */
private const val BACKUP_ROUTED_DUMP = """{"interface":[
 {"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan"},
 {"interface":"wan","up":true,"proto":"pppoe","device":"eth1","l3_device":"pppoe-wan","metric":0,
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"100.64.0.1"}]},
 {"interface":"wanb","up":true,"proto":"dhcp","device":"eth2","l3_device":"eth2","metric":20,
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"192.168.8.1"}]}
]}"""

/** DHCP on a VLAN: the default route is on eth0.7, and netifd puts no interface on eth0 itself. */
private const val VLAN_DUMP = """{"interface":[
 {"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan"},
 {"interface":"wan","up":true,"proto":"dhcp","device":"eth0.7","l3_device":"eth0.7","metric":0,
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"10.7.0.1"}]}
]}"""

/**
 * A router with sqm-scripts, as far as the page goes. uci takes a batch at once (or holds it
 * uncommitted, when the commit fails); the restart runs run.sh's stop and start for every queue,
 * as `/etc/init.d/sqm restart` does, before the command returns. The read prints what uci, rc.d,
 * the state files and tc would. Every command line is recorded.
 */
private class SqmRouter(override val target: SshTarget) : SshConnection {
    val execs = mutableListOf<String>()
    var installed = true
    var boot = true

    /** section → options, in uci's order: the package's own config to start with. */
    val uci = linkedMapOf(
        "eth1" to linkedMapOf(
            "enabled" to "0", "interface" to "eth1", "download" to "85000", "upload" to "10000",
            "qdisc" to "cake", "script" to "piece_of_cake.qos",
        ),
    )
    var uncommitted = 0

    /** The netdevs that exist. */
    val devices = mutableSetOf("pppoe-wan")

    /** netifd's interfaces, as `ubus call network.interface dump` prints them. */
    var dump = DUMP

    /** run.sh's state files. */
    val running = mutableSetOf<String>()

    /** device → the upload and download shapers' rates as tc would show them, bit/s. */
    val shapers = mutableMapOf<String, Pair<Long?, Long?>>()

    var commitFails = false

    /** fw4 hands flows to the SoC's offload engine. */
    var hwOffload = false

    /** run.sh starts nothing (a qdisc it can't load, say). */
    var startFails = false
    var installLands = true

    /** Holds the read until a test lets it go. */
    var gate: CompletableDeferred<Unit>? = null

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        return when {
            command == Commands.SQM_STATE -> {
                gate?.await()
                ExecResult(state(), "", 0)
            }
            command.startsWith("uci batch <<'WRTPULSE_EOF'\n") -> batch(command)
            command == Commands.SQM_PLAN -> ExecResult(PLAN, "", 0)
            command == Commands.SQM_INSTALL -> if (installLands) {
                installed = true
                ExecResult("/usr/lib/sqm/run.sh\n", "", 0)
            } else {
                ExecResult("", "ERROR: unable to select packages:\n  sqm-scripts (no such package)", 1)
            }
            else -> ExecResult("", "unexpected: $command", 127)
        }
    }

    private fun batch(command: String): ExecResult {
        val lines = command.substringAfter("<<'WRTPULSE_EOF'\n").substringBefore("\nWRTPULSE_EOF").lines()
        lines.forEach { line ->
            Regex("^set sqm\\.([^.=]+)=queue$").find(line)?.let { uci.getOrPut(it.groupValues[1]) { linkedMapOf() } }
            Regex("^set sqm\\.([^.=]+)\\.(\\w+)='([^']*)'$").find(line)?.let { m ->
                uci.getOrPut(m.groupValues[1]) { linkedMapOf() }[m.groupValues[2]] = m.groupValues[3]
            }
        }
        if (commitFails) {
            uncommitted = lines.size
            return ExecResult("", "uci: I/O error", 1)
        }
        when {
            command.endsWith("uci commit sqm && ${Commands.sqmService(true)}") -> {
                boot = true
                restart()
            }
            command.endsWith("uci commit sqm && ${Commands.sqmService(false)}") -> restart()
            else -> return ExecResult("", "unexpected batch: $command", 127)
        }
        return ExecResult("", "", 0)
    }

    /** run.sh stop for every state file, then start for every enabled queue whose device exists. */
    private fun restart() {
        running.clear()
        shapers.clear()
        if (startFails) return
        uci.values.filter { it["enabled"]?.trim()?.toLongOrNull() == 1L }.forEach { q ->
            val dev = q["interface"] ?: return@forEach
            if (dev !in devices) return@forEach
            running += dev
            val up = q["upload"]?.toLongOrNull() ?: 0L
            val down = q["download"]?.toLongOrNull() ?: 0L
            shapers[dev] = (if (up > 0) up * 1000L else null) to (if (down > 0) down * 1000L else null)
        }
    }

    fun state(): String = buildString {
        fun section(name: String, body: String) = append("${Commands.SECTION} $name\n").append(body).append(if (body.isEmpty() || body.endsWith("\n")) "" else "\n")
        section("sqm", if (installed) "present" else "")
        section("boot", if (installed && boot) "enabled" else "")
        section("hotplug", if (installed) "present" else "")
        section("uci", uci.entries.joinToString("") { (name, opts) ->
            "sqm.$name=queue\n" + opts.entries.joinToString("") { (k, v) -> "sqm.$name.$k='$v'\n" }
        })
        section("changes", (1..uncommitted).joinToString("") { "sqm.eth1.x$it='1'\n" })
        section("running", running.joinToString("") { "$it\n" })
        section("dump", dump)
        section(
            "fw",
            "firewall.@defaults[0]=defaults\nfirewall.@defaults[0].flow_offloading='1'\n" +
                "firewall.@defaults[0].flow_offloading_hw='${if (hwOffload) 1 else 0}'\n" +
                "firewall.@zone[1]=zone\nfirewall.@zone[1].name='wan'\nfirewall.@zone[1].network='wan' 'wan6'\n",
        )
        section("cpus", "2")
        if (installed) {
            val named = (uci.values.mapNotNull { it["interface"] } + running).toSortedSet()
            section("tc", named.joinToString("") { d ->
                val (up, down) = shapers[d] ?: (null to null)
                buildString {
                    append("wrtpulse-dev $d ${if (d in devices) "present" else "missing"}\n")
                    if (d in devices) {
                        append(if (up != null) "qdisc cake 8001: root refcnt 2 bandwidth ${tcPrint(up)} besteffort\n" else "qdisc fq_codel 0: root refcnt 2 limit 10240p\n")
                        if (down != null) append("qdisc ingress ffff: parent ffff:fff1 ----------------\n")
                    }
                    append("wrtpulse-ifb ifb4$d\n")
                    if (down != null) append("qdisc cake 8002: root refcnt 2 bandwidth ${tcPrint(down)} besteffort wash\n")
                }
            })
        } else {
            section("tc", "")
        }
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = ExecResult("", "", 0)
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {
        isConnected = false
    }

    companion object {
        /** iproute2's print_rate. */
        fun tcPrint(bitsIn: Long): String {
            var r = bitsIn
            val units = listOf("", "K", "M", "G", "T")
            var i = 0
            while (i < units.size - 1 && r >= 1000L && (r % 1000L == 0L || r >= 1_000_000L)) {
                r /= 1000L
                i++
            }
            return "$r${units[i]}bit"
        }

        val PLAN = listOf(
            "${Commands.SECTION} pm", "apk",
            "${Commands.SECTION} plan",
            "(1/3) Installing kmod-ifb (6.12.57-r1)",
            "(2/3) Installing kmod-sched-cake (6.12.57-r1)",
            "(3/3) Installing sqm-scripts (1.7.2-r1)",
            "${Commands.SECTION} sizes", "kmod-ifb|12 KiB", "kmod-sched-cake|31 KiB", "sqm-scripts|41 KiB",
            "${Commands.SECTION} df", "/dev/root  102400  20480  81920  20% /overlay",
        ).joinToString("\n")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SqmStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home")
    private val router = SqmRouter(target)
    private val session = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
                if (router.isConnected) router else throw SshException.Unreachable(target, null)
        },
        credentials = { SshAuth.Password("x".toCharArray()) },
        maxAttempts = 1,
    )

    /** What the speed test returns, and how often it ran. */
    private var speed = SpeedResult(downMbps = 94.2f, downBytes = 99_999_999, downSeconds = 8.5, upMbps = 18.7f, upBytes = 23_000_000, upSeconds = 10.0, downCpuPct = 58, upCpuPct = 41)
    private var tests = 0
    private var testGate: CompletableDeferred<Unit>? = null

    /** The app's scope, where the page starts Apply and the test; a test that uses it runs in it. */
    private val scope = TestScope()

    private val store = SqmStore(
        session,
        scope,
        speedtest = { onPhase ->
            tests++
            onPhase(SpeedPhase.Download)
            testGate?.await()
            onPhase(SpeedPhase.Upload)
            speed
        },
    )

    private val kept = mutableListOf<Boolean>()

    init {
        store.afterApply = { kept += it }
    }

    private fun applies() = router.execs.filter { it.startsWith("uci batch") }

    // ---- reading and staging ----

    @Test
    fun `one exact command reads everything, and a second read doesn't stack on one in flight`() = runTest {
        router.gate = CompletableDeferred()
        val first = launch { store.load() }
        runCurrent()
        val second = launch { store.load() }
        runCurrent()
        router.gate!!.complete(Unit)
        first.join(); second.join()
        assertEquals(listOf(Commands.SQM_STATE), router.execs)
        assertTrue(store.loaded)
        assertEquals(SqmDraft(false, "pppoe-wan", "85000", "10000", "cake"), store.saved())
    }

    @Test
    fun `staging and unstaging send nothing, and the count is the batch's lines`() = runTest {
        store.load()
        store.setOn(true)
        assertEquals(listOf("set sqm.eth1.enabled='1'", "set sqm.eth1.interface='pppoe-wan'"), store.ops())
        assertEquals(2, store.pendingCount)
        store.setDownload("84,800")
        assertEquals("84800", store.draft()!!.download)
        assertEquals(3, store.pendingCount)
        store.setDownload("85000")
        store.setOn(false)
        assertNull(store.staged)
        assertEquals(0, store.pendingCount)
        assertEquals(listOf(Commands.SQM_STATE), router.execs)
        // The review's diff: each option as uci has it, then as Apply writes it.
        store.setOn(true)
        assertEquals(
            listOf(
                "- sqm.eth1.enabled='0'" to false, "+ sqm.eth1.enabled='1'" to true,
                "- sqm.eth1.interface='eth1'" to false, "+ sqm.eth1.interface='pppoe-wan'" to true,
            ),
            store.diffLines(),
        )
        store.revert()
        assertNull(store.staged)
    }

    // ---- applying ----

    @Test
    fun `Apply writes the batch, enables and restarts, and confirms from uci, rc dot d and tc`() = runTest {
        router.boot = false
        store.load()
        store.setOn(true)
        store.setDownload("84800")
        store.setUpload("16800")
        assertTrue(store.apply())
        assertEquals(
            listOf(
                Commands.sqmApply(
                    listOf(
                        "set sqm.eth1.enabled='1'", "set sqm.eth1.interface='pppoe-wan'",
                        "set sqm.eth1.download='84800'", "set sqm.eth1.upload='16800'",
                    ),
                    on = true,
                ),
            ),
            applies(),
        )
        // The first re-read right after the command already shows it: the restart is synchronous.
        assertEquals(listOf(Commands.SQM_STATE, applies().single(), Commands.SQM_STATE), router.execs)
        assertNull(store.staged)
        val o = store.outcome!!
        assertTrue(o.ok)
        assertEquals(
            "Applied. uci reads sqm.eth1 enabled '1', interface 'pppoe-wan', download '84800', upload '16800'; " +
                "tc shows cake at 16800 kbit/s on pppoe-wan and 84800 kbit/s on ifb4pppoe-wan; sqm starts at boot, " +
                "and its hotplug script restarts the queue whenever wan comes up.",
            o.message.en(),
        )
        assertEquals(listOf(true), kept)
        assertEquals(SqmDraft(true, "pppoe-wan", "84800", "16800", "cake"), store.saved())
    }

    @Test
    fun `with hardware offloading on, Apply says the flows it takes over skip the queue`() = runTest {
        router.hwOffload = true
        store.load()
        assertTrue(store.state!!.hwOffload)
        store.setOn(true)
        assertTrue(store.apply())
        assertTrue(
            store.outcome!!.message.en(),
            store.outcome!!.message.en().endsWith(
                "whenever wan comes up. Hardware flow offloading is on, though, so the flows it takes over skip the queue."
            ),
        )
    }

    @Test
    fun `a queue run dot sh doesn't start is reported, and uci holding it unstages it`() = runTest {
        router.startFails = true
        store.load()
        store.setOn(true)
        assertFalse(store.apply())
        val o = store.outcome!!
        assertFalse(o.ok)
        assertEquals(
            "After 4 s, run.sh keeps no state file for pppoe-wan, so no queue runs there; " +
                "tc shows no shaper on pppoe-wan, not 10000 kbit/s; tc shows no shaper on ifb4pppoe-wan, not 85000 kbit/s; " +
                "pppoe-wan has no ingress hook sending its downloads to ifb4pppoe-wan. logread -e SQM says what run.sh did.",
            o.message.en(),
        )
        // Five reads after the batch, then it gave up.
        assertEquals(6, router.execs.count { it == Commands.SQM_STATE })
        assertNull(store.staged)
        assertEquals(listOf(false), kept)
    }

    @Test
    fun `a commit that doesn't take keeps the change staged`() = runTest {
        router.commitFails = true
        store.load()
        store.setOn(true)
        assertFalse(store.apply())
        val o = store.outcome!!
        assertTrue(o.message.en(), o.message.en().startsWith("After 4 s, uci changes sqm still lists 2 lines, so the commit didn't take; "))
        assertTrue(o.message.en(), o.message.en().contains("The command exited 1: uci: I/O error"))
        assertTrue(store.staged!!.on)
    }

    @Test
    fun `a batch that exits non-zero is journaled with its exit code`() = runTest {
        val sink = ListSink()
        session.journal = testJournal(sink)
        router.commitFails = true
        store.load()
        store.setOn(true)
        assertFalse(store.apply())
        val e = sink.entries.single()
        assertEquals(JournalResult.Failed, e.result)
        assertEquals(1, e.exitCode)
    }

    @Test
    fun `the boot note says Apply enables sqm only while a staged Apply would`() = runTest {
        router.boot = false
        router.uci.getValue("eth1").apply { put("enabled", "1"); put("interface", "pppoe-wan") }
        router.running += "pppoe-wan"
        router.shapers["pppoe-wan"] = 10_000_000L to 85_000_000L
        store.load()
        val note = "uci has this queue on, but /etc/init.d/sqm isn't enabled, so it won't come back after a reboot."
        // Nothing staged: there is no Apply to point at.
        assertEquals(note, store.bootNote()?.en())
        // Switched off, Apply restarts sqm without enabling it.
        store.setOn(false)
        assertEquals(note, store.bootNote()?.en())
        store.setOn(true)
        store.setDownload("84800")
        assertEquals("$note Apply enables it.", store.bootNote()?.en())
        // And it does.
        assertTrue(store.apply())
        assertTrue(router.boot)
        assertNull(store.bootNote())
    }

    @Test
    fun `a device that isn't there says so`() = runTest {
        router.devices.clear()
        store.load()
        store.setOn(true)
        assertFalse(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.message.en().contains("pppoe-wan doesn't exist on the router right now"))
    }

    @Test
    fun `off writes enabled alone, restarts, and confirms the queue is gone`() = runTest {
        router.uci.getValue("eth1").apply { put("enabled", "1"); put("interface", "pppoe-wan") }
        router.running += "pppoe-wan"
        router.shapers["pppoe-wan"] = 10_000_000L to 85_000_000L
        store.load()
        assertTrue(store.saved()!!.on)
        store.setOn(false)
        assertTrue(store.apply())
        assertEquals(listOf(Commands.sqmApply(listOf("set sqm.eth1.enabled='0'"), on = false)), applies())
        assertEquals(
            "Applied. uci reads sqm.eth1 enabled '0', interface 'pppoe-wan', download '85000', upload '10000'; " +
                "no queue runs on pppoe-wan.",
            store.outcome!!.message.en(),
        )
        // Off leaves the init script enabled: it starts only the queues that are on.
        assertTrue(router.boot)
    }

    @Test
    fun `a second queue that is on keeps shaping, and the restart is said to touch it`() = runTest {
        router.devices += "eth2"
        router.uci["eth2"] = linkedMapOf(
            "enabled" to "1", "interface" to "eth2", "download" to "50000", "upload" to "5000",
            "qdisc" to "cake", "script" to "piece_of_cake.qos",
        )
        router.running += "eth2"
        router.shapers["eth2"] = 5_000_000L to 50_000_000L
        store.load()
        // The page opens on the queue that is on; the stub stays the one to reuse for pppoe-wan.
        assertEquals("eth2", store.saved()!!.device)
        store.setDevice("pppoe-wan")
        assertEquals("eth1", store.target()!!.section)
        assertEquals(listOf("eth2" to "eth2"), store.othersOn())
        assertEquals(listOf("eth2"), store.otherQueues().map { it.section })
        assertTrue(store.apply())
        assertEquals(setOf("pppoe-wan", "eth2"), router.running)
    }

    @Test
    fun `with no section at all Apply adds one named after the interface`() = runTest {
        router.uci.clear()
        store.load()
        assertEquals(SqmDraft(false, "pppoe-wan", "", "", "cake"), store.saved())
        store.setOn(true)
        assertEquals(2, store.problems().size)
        assertFalse(store.apply())
        assertTrue(applies().isEmpty())
        store.setDownload("84800")
        store.setUpload("16800")
        assertTrue(store.problems().isEmpty())
        assertTrue(store.apply())
        assertEquals("set sqm.wan=queue", applies().single().lines()[1])
        assertEquals(setOf("wan"), router.uci.keys)
        assertEquals("piece_of_cake.qos", router.uci.getValue("wan")["script"])
    }

    @Test
    fun `nothing is applied while a problem stands, or the snapshot fails, and a dropped link is a failure`() = runTest {
        store.load()
        store.setOn(true)
        store.setDownload("0")
        store.setUpload("0")
        assertFalse(store.apply())
        assertTrue(applies().isEmpty())

        store.setDownload("84800")
        store.beforeApply = { throw SshException.CommandFailed("sysupgrade -b", 1, "no space") }
        assertFalse(store.apply())
        assertTrue(applies().isEmpty())
        assertTrue(store.outcome!!.message.en().startsWith("The snapshot before Apply failed"))

        store.beforeApply = null
        router.isConnected = false
        assertFalse(store.apply())
        assertTrue(store.outcome!!.message.en().startsWith("Couldn't apply"))
        assertTrue(store.staged!!.on)
    }

    @Test
    fun `with no interface to name, Apply asks for one rather than build interface=''`() = runTest {
        router.dump = NO_ROUTE_DUMP
        router.uci.clear()
        store.load()
        assertEquals(SqmDraft(false, "", "", "", "cake"), store.saved())
        // The queue off, rates typed: a new section would be written with an empty interface.
        store.setDownload("84800")
        store.setUpload("16800")
        assertFalse(store.apply())
        assertEquals(listOf("Pick the interface to shape."), store.problems().map { it.en() })
        assertTrue(applies().isEmpty())

        // A section that names no device is the same: interface is written, and would be ''.
        store.revert()
        router.uci["q"] = linkedMapOf("enabled" to "0", "download" to "1000", "upload" to "1000")
        store.load()
        assertEquals("", store.saved()!!.device)
        store.setDownload("2000")
        assertFalse(store.apply())
        assertEquals(listOf("Pick the interface to shape."), store.problems().map { it.en() })
        assertTrue(applies().isEmpty())
    }

    @Test
    fun `a line the whitelist refuses is a failed Apply with nothing sent, not a crash`() = runTest {
        // uci takes a section name of any length; Apply's whitelist stops at 64 characters.
        val long = "q".repeat(65)
        router.uci.clear()
        router.uci[long] = linkedMapOf(
            "enabled" to "0", "interface" to "pppoe-wan", "download" to "85000", "upload" to "10000",
            "qdisc" to "cake", "script" to "piece_of_cake.qos",
        )
        var snapshots = 0
        store.beforeApply = { snapshots++ }
        store.load()
        store.setOn(true)
        assertTrue(store.problems().isEmpty())
        assertFalse(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.message.en().startsWith("Nothing was applied: not an sqm queue line"))
        assertTrue(applies().isEmpty())
        assertEquals(0, snapshots)
        assertEquals(listOf(false), kept)
        assertFalse(store.applying)
        assertTrue(store.staged!!.on)
    }

    @Test
    fun `Cancel does nothing while Apply runs, so a change that doesn't take stays staged`() = runTest {
        router.commitFails = true
        store.load()
        store.setOn(true)
        // Hold the re-read after the batch: Apply is under way.
        router.gate = CompletableDeferred()
        val applying = launch { store.apply() }
        runCurrent()
        assertTrue(store.applying)
        store.revert()
        assertTrue(store.staged!!.on)
        router.gate!!.complete(Unit)
        applying.join()
        assertFalse(store.outcome!!.ok)
        assertTrue(store.staged!!.on)
        // Once Apply has ended, Cancel unstages.
        store.revert()
        assertNull(store.staged)
    }

    // ---- the speed test ----

    @Test
    fun `the test re-reads before and after, and offers 90 percent of what it measured`() = runTest {
        store.load()
        router.execs.clear()
        store.runTest()
        assertEquals(listOf(Commands.SQM_STATE, Commands.SQM_STATE), router.execs)
        assertEquals(1, tests)
        val t = store.test!!
        assertFalse(t.queueOn)
        assertEquals(84_800L, t.downKbit)
        assertEquals(16_800L, t.upKbit)
        store.useTest()
        assertEquals("84800", store.draft()!!.download)
        assertEquals("16800", store.draft()!!.upload)
        // The rates alone: the switch stays where it was.
        assertFalse(store.draft()!!.on)
        assertEquals(listOf("set sqm.eth1.interface='pppoe-wan'", "set sqm.eth1.download='84800'", "set sqm.eth1.upload='16800'"), store.ops())
    }

    @Test
    fun `the CPU note counts one core's worth on a router with more than one`() {
        fun note(down: Int?, up: Int?, cores: Int?) =
            SqmTest(speed.copy(downCpuPct = down, upCpuPct = up), queueOn = false).cpuNote(cores)
        assertEquals(SqmCpu.ALL_CORES, note(95, 40, 1))
        assertEquals(SqmCpu.ALL_CORES, note(91, 12, 4))
        // The test's 21% across 4 cores is 84% of one core's worth: no note. 23% is 92%: one core may have been flat out.
        assertNull(note(21, 18, 4))
        assertEquals(SqmCpu.ONE_CORE, note(23, 10, 4))
        assertEquals(SqmCpu.ONE_CORE, note(12, 46, 2))
        assertNull(note(60, 50, 1))
        assertNull(note(23, 10, null))
        assertNull(note(null, null, 4))
        assertNull(SqmTest(SpeedResult(error = UiText.res(R.string.dashboard_speed_down_failed)), queueOn = false).cpuNote(4))
    }

    @Test
    fun `a test run while a queue is on offers nothing`() = runTest {
        router.uci.getValue("eth1").apply { put("enabled", "1"); put("interface", "pppoe-wan") }
        router.running += "pppoe-wan"
        store.load()
        store.runTest()
        val t = store.test!!
        assertTrue(t.queueOn)
        assertNull(t.downKbit)
        assertNull(t.upKbit)
        store.useTest()
        assertNull(store.staged)
    }

    @Test
    fun `only a queue on the test's way out voids it, one that starts during the test included`() = runTest {
        // A queue on a backup uplink, wanb on eth2, with no default route: the test's traffic never crosses it.
        router.dump = BACKUP_DUMP
        router.devices += "eth2"
        router.uci["eth2"] = linkedMapOf(
            "enabled" to "1", "interface" to "eth2", "download" to "50000", "upload" to "5000",
            "qdisc" to "cake", "script" to "piece_of_cake.qos",
        )
        router.running += "eth2"
        store.load()
        store.runTest()
        assertFalse(store.test!!.queueOn)
        assertEquals(84_800L, store.test!!.downKbit)

        // Nor once wanb holds a default route too, at a higher metric than wan's: the test still goes out by pppoe-wan.
        router.dump = BACKUP_ROUTED_DUMP
        store.runTest()
        assertFalse(store.test!!.queueOn)
        assertEquals(84_800L, store.test!!.downKbit)

        // One on pppoe-wan, the default route's device, that the hotplug script starts while the test runs.
        testGate = CompletableDeferred()
        val running = launch { store.runTest() }
        runCurrent()
        router.running += "pppoe-wan"
        testGate!!.complete(Unit)
        running.join()
        assertTrue(store.test!!.queueOn)
        assertNull(store.test!!.downKbit)
    }

    @Test
    fun `a queue on the device under the default route voids the test, one that starts during it included`() = runTest {
        // PPPoE: the default route is on pppoe-wan, and the queue was set up on eth1 beneath it, which shapes the
        // same packets. Measured through it, the test is the queue's 50000 and 10000, not the line's.
        router.devices += "eth1"
        router.uci.getValue("eth1").apply { put("enabled", "1"); put("download", "50000") }
        router.running += "eth1"
        store.load()
        store.runTest()
        assertTrue(store.test!!.queueOn)
        assertNull(store.test!!.downKbit)
        assertNull(store.test!!.upKbit)
        store.useTest()
        assertNull(store.staged)

        // The same queue, started by the hotplug script while the test runs.
        router.running.clear()
        store.load()
        testGate = CompletableDeferred()
        val running = launch { store.runTest() }
        runCurrent()
        router.running += "eth1"
        testGate!!.complete(Unit)
        running.join()
        assertTrue(store.test!!.queueOn)
        assertNull(store.test!!.downKbit)
    }

    @Test
    fun `a queue on a device netifd puts no interface on voids the test, as a VLAN's parent`() = runTest {
        // DHCP on eth0.7, and a queue on eth0: the VLAN's packets leave through eth0's queue.
        router.dump = VLAN_DUMP
        router.devices += "eth0"
        router.uci.getValue("eth1").apply { put("enabled", "1"); put("interface", "eth0") }
        router.running += "eth0"
        store.load()
        store.runTest()
        assertTrue(store.test!!.queueOn)
        assertNull(store.test!!.downKbit)
    }

    @Test
    fun `the test's rates go only to a queue on a device it measured`() = runTest {
        // A queue runs on the backup uplink and none on the default route, so the page opens on eth2's queue.
        router.dump = BACKUP_ROUTED_DUMP
        router.devices += "eth2"
        router.uci["eth2"] = linkedMapOf(
            "enabled" to "1", "interface" to "eth2", "download" to "50000", "upload" to "5000",
            "qdisc" to "cake", "script" to "piece_of_cake.qos",
        )
        router.running += "eth2"
        store.load()
        assertEquals("eth2", store.draft()!!.device)
        store.runTest()
        val t = store.test!!
        assertFalse(t.queueOn)
        assertEquals("pppoe-wan", t.device)
        assertEquals(setOf("pppoe-wan", "eth1"), t.path)
        assertEquals(84_800L, t.downKbit)
        // The test measured pppoe-wan, not eth2's line: nothing goes into eth2's queue.
        assertFalse(store.testFits())
        store.useTest()
        assertNull(store.staged)
        // Picked, pppoe-wan takes them, in a section of its own; sqm.eth2 is left as it is.
        store.setDevice("pppoe-wan")
        assertTrue(store.testFits())
        store.useTest()
        assertEquals(SqmDraft(true, "pppoe-wan", "84800", "16800", "cake"), store.draft())
        assertTrue(store.ops().isNotEmpty())
        assertTrue(store.ops().toString(), store.ops().none { it.startsWith("set sqm.eth2") })
        // eth1, under pppoe-wan, carries what the test measured too.
        store.setDevice("eth1")
        assertTrue(store.testFits())
    }

    @Test
    fun `a failed upload offers the download alone, and a failed test nothing`() = runTest {
        store.load()
        speed = speed.copy(upMbps = 0f, upBytes = 0, uploadError = UiText.res(R.string.dashboard_speed_up_failed))
        store.runTest()
        assertEquals(84_800L, store.test!!.downKbit)
        assertNull(store.test!!.upKbit)
        store.useTest()
        assertEquals("84800", store.draft()!!.download)
        assertEquals("10000", store.draft()!!.upload)

        store.revert()
        speed = SpeedResult(error = UiText.res(R.string.dashboard_speed_down_failed))
        store.runTest()
        assertNull(store.test!!.downKbit)
        store.useTest()
        assertNull(store.staged)
    }

    @Test
    fun `the test and Apply don't run over each other`() = runTest {
        store.load()
        store.setOn(true)
        testGate = CompletableDeferred()
        val running = launch { store.runTest() }
        runCurrent()
        assertEquals(SpeedPhase.Download, store.testing)
        assertFalse(store.apply())
        assertTrue(applies().isEmpty())
        // A second tap doesn't start a second test.
        store.runTest()
        assertEquals(1, tests)
        testGate!!.complete(Unit)
        running.join()
        assertNull(store.testing)
        assertTrue(store.apply())
    }

    @Test
    fun `the page's test and Apply run in the store's scope, so leaving the page doesn't cut them off`() = scope.runTest {
        store.load()
        // The page waits on the test in its own scope, and is left during the download.
        testGate = CompletableDeferred()
        val page = launch { store.startTest().join() }
        runCurrent()
        assertEquals(SpeedPhase.Download, store.testing)
        page.cancel()
        testGate!!.complete(Unit)
        advanceUntilIdle()
        assertNull(store.testing)
        assertEquals(84_800L, store.test!!.downKbit)

        // Apply: left while the re-read after the batch is held.
        store.setOn(true)
        router.gate = CompletableDeferred()
        val review = launch { store.startApply().await() }
        runCurrent()
        assertTrue(store.applying)
        assertEquals(1, applies().size)
        review.cancel()
        router.gate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(store.applying)
        assertTrue(store.outcome!!.message.en(), store.outcome!!.ok)
        assertEquals(listOf(true), kept)
        assertNull(store.staged)
    }

    // ---- sqm-scripts itself ----

    @Test
    fun `install's consent plan is for sqm-scripts, and installed counts only once run dot sh is there`() = runTest {
        router.installed = false
        router.uci.clear()
        store.load()
        assertFalse(store.state!!.installed)
        val plan = store.planInstall()
        assertEquals("apk", plan.packageManager)
        assertEquals(listOf("kmod-ifb", "kmod-sched-cake", "sqm-scripts"), plan.packages.map { it.first })
        assertNull(plan.problem)
        assertEquals(
            "Installed — /usr/lib/sqm/run.sh is there. Nothing is shaped until a queue here is applied.",
            store.install().text.en(),
        )
        assertTrue(store.state!!.installed)
        assertEquals(Commands.SQM_INSTALL, router.execs.single { it.startsWith("if command -v apk") })
    }

    @Test
    fun `an install refused while Apply runs sends nothing and leaves no journal entry`() = runTest {
        val sink = ListSink()
        session.journal = testJournal(sink)
        router.commitFails = true
        store.load()
        store.setOn(true)
        router.gate = CompletableDeferred()
        val applying = launch { store.apply() }
        runCurrent()
        assertTrue(store.applying)
        val refused = store.install()
        assertEquals(Outcome.Kind.NotSent, refused.kind)
        assertFalse(refused.ok)
        assertTrue(router.execs.none { it == Commands.SQM_INSTALL })
        router.gate!!.complete(Unit)
        applying.join()
        // Only the Apply's own entry: the refused install left none.
        assertEquals(1, sink.entries.size)
        assertTrue(sink.entries.single().title, "install" !in sink.entries.single().title.lowercase())
    }

    @Test
    fun `a failing install is reported in the package manager's words`() = runTest {
        router.installed = false
        router.installLands = false
        store.load()
        assertEquals(
            "Failed: ERROR: unable to select packages: sqm-scripts (no such package)",
            store.install().text.en(),
        )
    }
}
