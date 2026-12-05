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
import com.vivekkaushik.wrtpulse.ops.Adblock
import com.vivekkaushik.wrtpulse.ops.AdblockStatus
import com.vivekkaushik.wrtpulse.ops.AdblockSwitch
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** adblock 4.5's `report json` for the fake: a day's window and two blocked names. */
private val REPORT = """
    [{
    	"start_date": "2026-12-03",
    	"start_time": "00:04:12",
    	"end_date": "2026-12-03",
    	"end_time": "21:40:03",
    	"total": "31460",
    	"blocked": "4812",
    	"percent": "15.30%",
    	"top_clients": [
    	],
    	"top_domains": [
    	],
    	"top_blocked": [
    		{
    			"count": "742",
    			"address": "app-measurement.com"
    		},
    		{
    			"count": "611",
    			"address": "googleads.g.doubleclick.net"
    		}
    	],
    	"requests": [

    	]
    }]
""".trimIndent()

/**
 * A router running adblock, as far as the page goes. It answers the state read from what it
 * holds now. Like the real init, suspend, resume and reload only queue the change: it shows
 * frame by frame over the next state reads ([frames]), the way procd runs adblock.sh after the
 * init has returned. Every command line is recorded.
 */
private class AdblockRouter(override val target: SshTarget) : SshConnection {
    val execs = mutableListOf<String>()
    var installed = true
    var bootEnabled = true
    var adbReport = "1"
    var tcpdump = true
    var status = "enabled"
    var domains = "76 412"
    var lastRun = "2026-12-03 21:40:00"
    val allowlist = mutableListOf("good.example.org")

    /**
     * adblock 4.4 or before, as its version string ("4.4.2-r1", "4.2.3"); null for 4.5. Those
     * releases put the version under adblock_version, write an ISO last run and say `running`
     * while they build; 4.2 keeps its allowlist as adblock.whitelist and prints its report as a
     * bare object.
     */
    var legacy: String? = null

    /** The word adblock writes while it builds. */
    val building: String get() = if (legacy == null) "processing" else "running"

    private val is42: Boolean get() = legacy?.startsWith("4.2.") == true

    /** What each state read after a write shows, one frame per read; the last one stays. */
    val frames = ArrayDeque<() -> Unit>()

    /** The init's own refusal: exit 1, nothing printed, as while another adblock run is alive. */
    var initRefuses = false

    /** The switch hands procd an instance that never gets there. */
    var switchNeverTakes = false

    /** Before the change shows, this many reads still show the state as it was. */
    var lag = 1

    var reloadEndsInError = false
    var reloadNeverEnds = false

    /** procd never runs the reload: the status stays as it was, last run and all. */
    var reloadIgnored = false
    var allowWriteFails = false
    var reportBuilt = true
    var reportGenExit = 0
    var installLands = true

    /** Holds the read until a test lets it go. */
    var gate: CompletableDeferred<Unit>? = null

    /** Holds a `report json` until a test lets it go; its answer is settled when it starts. */
    var reportGate: CompletableDeferred<Unit>? = null

    /** The init refuses `report json` alone, as when another adblock run starts after a `report gen`. */
    var refuseReportJson = false

    /** Other blockers' init scripts on the router. */
    var others = emptyList<String>()

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        return when {
            command == Commands.ADBLOCK_STATE -> {
                gate?.await()
                frames.removeFirstOrNull()?.invoke()
                ExecResult(state(), "", 0)
            }
            // Like the init, `report` is refused (exit 1, nothing printed) while another adblock
            // run is alive, as during a build; with no report built it prints nothing.
            command == Commands.ADBLOCK_REPORT -> {
                val answer = if (installed && (status == building || initRefuses || refuseReportJson)) {
                    ExecResult("", "", 1)
                } else {
                    ExecResult(if (installed && reportBuilt) report() + "\n" else "", "", 0)
                }
                reportGate?.await()
                answer
            }
            command == Commands.adblockSwitch(AdblockSwitch.SUSPEND) -> switch { status = "paused"; domains = "0" }
            command == Commands.adblockSwitch(AdblockSwitch.RESUME) -> switch { status = "enabled"; domains = "76 412" }
            command.startsWith("f=/etc/adblock/") -> allow(command)
            command == Commands.ADBLOCK_REPORT_GEN -> {
                val refused = initRefuses || status == building
                if (refused || reportGenExit != 0) return ExecResult("", "", if (refused) 1 else reportGenExit)
                reportBuilt = true
                ExecResult("", "", 0)
            }
            command == Commands.ADBLOCK_PLAN -> ExecResult(PLAN, "", 0)
            command == Commands.ADBLOCK_INSTALL -> if (installLands) {
                installed = true
                status = "processing"
                domains = "0"
                ExecResult("/usr/bin/adblock.sh\n", "", 0)
            } else {
                ExecResult("", "ERROR: unable to select packages:\n  adblock (no such package)", 1)
            }
            else -> ExecResult("", "unexpected: $command", 127)
        }
    }

    private fun switch(then: () -> Unit): ExecResult {
        if (initRefuses) return ExecResult("", "", 1)
        if (!switchNeverTakes) {
            repeat(lag) { frames.addLast {} }
            frames.addLast { status = building; domains = "0" }
            frames.addLast(then)
        }
        return ExecResult("", "", 0)
    }

    private fun allow(command: String): ExecResult {
        val name = Regex("echo '([^']+)' >> ").find(command)!!.groupValues[1]
        if (allowWriteFails) return ExecResult("", "sh: can't create /etc/adblock/adblock.allowlist: Read-only file system", 3)
        if (name !in allowlist) allowlist += name
        // The script reads the name back from the whole file before it reloads.
        val listed = Commands.ADBLOCK_LISTED + "\n"
        if (initRefuses) return ExecResult(listed, "", 1)
        if (reloadIgnored) return ExecResult(listed, "", 0)
        repeat(lag) { frames.addLast {} }
        frames.addLast { status = building; domains = "0" }
        frames.addLast { status = building }
        if (!reloadNeverEnds) {
            frames.addLast {
                if (reloadEndsInError) {
                    status = "error"
                } else {
                    status = "enabled"
                    domains = "76 398"
                    lastRun = "2026-12-03 21:42:05"
                }
            }
        }
        return ExecResult(listed, "", 0)
    }

    /** `report json` as this release prints it. */
    private fun report(): String = if (is42) REPORT.trim().removeSurrounding("[", "]") else REPORT

    fun state(): String = buildString {
        fun sec(name: String, vararg lines: String) {
            append("${Commands.SECTION} $name\n")
            lines.filter { it.isNotEmpty() }.forEach { append(it).append('\n') }
        }
        sec("now", "2026-12-03 21:41:00")
        sec("adblock", if (installed) "present" else "")
        sec("boot", if (installed && bootEnabled) "enabled" else "")
        if (installed) sec("uci", "adblock.global.adb_enabled='1'", "adblock.global.adb_report='$adbReport'") else sec("uci")
        sec("tcpdump", if (tcpdump) "/usr/sbin/tcpdump" else "")
        if (installed) {
            sec(
                "status",
                "::: adblock runtime information",
                "  + adblock_status  : $status",
                if (legacy == null) "  + backend_ver     : 4.5.11-r1" else "  + adblock_version : $legacy",
                "  + blocked_domains : $domains",
                "  + dns_backend     : dnsmasq (2.90-r4), /tmp/dnsmasq.cfg01411c.d, 1.23 MB",
                "  + run_ifaces      : trigger: -, report: br-lan",
                "  + last_run        : " + if (legacy == null) {
                    "mode: start, date / time: $lastRun, duration: 0m 25s, memory: 812.34 MB available"
                } else {
                    "mode: reload, ${lastRun.replace(' ', 'T')}+00:00, duration: 0m 25s, 812.34 MB available"
                },
            )
            sec(
                "allow",
                "file=${if (is42) Adblock.WHITELIST else Adblock.ALLOWLIST}",
                // As the read does, the file's first 2000 lines only.
                *allowlist.take(2000).map { "name=$it" }.toTypedArray(),
            )
        } else {
            sec("status")
            sec("allow")
        }
        sec("others", *others.toTypedArray())
        sec("agh", "bin=", "pid=")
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
            "(1/3) Installing gawk (5.3.1-r1)",
            "(2/3) Installing coreutils-sort (9.6-r1)",
            "(3/3) Installing adblock (4.5.11-r1)",
            "${Commands.SECTION} sizes", "gawk|1.1 MiB", "coreutils-sort|98 KiB", "adblock|140 KiB",
            "${Commands.SECTION} df", "/dev/root  102400  20480  81920  20% /overlay",
        ).joinToString("\n")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AdblockStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home")
    private val router = AdblockRouter(target)
    private val session = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
                if (router.isConnected) router else throw SshException.Unreachable(target, null)
        },
        { SshAuth.Password(CharArray(0)) },
    )

    private fun store() = AdblockStore(session)

    /** The commands after the first read that aren't reads. */
    private fun writes(): List<String> =
        router.execs.drop(1).filter { it != Commands.ADBLOCK_STATE && it != Commands.ADBLOCK_REPORT }

    private fun reads(): Int = router.execs.count { it == Commands.ADBLOCK_STATE }

    // ---- reading ----

    @Test
    fun `one cheap read for the state, and the report apart, only while reports are on`() = runTest {
        val s = store()
        s.load()
        assertEquals(listOf(Commands.ADBLOCK_STATE), router.execs)
        assertEquals(AdblockStatus.ENABLED, s.state!!.status)
        assertEquals("adblock · on · 76,412 names", Adblock.hubSummary(s.state!!).en())
        assertEquals("192.168.1.1", s.routerHost)
        s.loadReport()
        assertEquals(listOf(Commands.ADBLOCK_STATE, Commands.ADBLOCK_REPORT), router.execs)
        assertEquals(31_460L, s.report!!.total)
        assertEquals(listOf("app-measurement.com", "googleads.g.doubleclick.net"), s.report!!.topBlocked.map { it.domain })

        // Reports off: nothing is run for one, and there is none.
        router.adbReport = "0"
        s.load()
        s.loadReport()
        assertEquals(1, router.execs.count { it == Commands.ADBLOCK_REPORT })
        assertNull(s.report)
        assertTrue(s.reportRead)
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
        assertEquals(1, reads())
    }

    @Test
    fun `while adblock builds its lists, an empty report answer keeps the report there was`() = runTest {
        val s = store()
        s.load()
        s.loadReport()
        router.status = "processing"
        s.load()
        s.loadReport()
        assertEquals(31_460L, s.report?.total)
        // Not building, and nothing built: no report.
        router.status = "enabled"
        router.reportBuilt = false
        s.load()
        s.loadReport()
        assertNull(s.report)
    }

    // ---- the switch ----

    @Test
    fun `off is adblock's suspend, done only once the status reads paused`() = runTest {
        val s = store()
        s.load()
        val o = s.setBlocking(false)
        assertEquals(listOf("/etc/init.d/adblock suspend"), writes())
        assertEquals(AdblockOutcome.Tone.OK, o.tone)
        assertEquals(AdblockOutcome.Task.SWITCH, o.task)
        assertEquals(
            "Blocking is off: adblock reads back paused. It restarted dnsmasq without its list, until the next reload, " +
                "reboot or this switch.",
            o.message.en(),
        )
        assertEquals(AdblockStatus.PAUSED, s.state!!.status)
        // The read before, one still as it was, one processing, then paused.
        assertEquals(4, reads())
        assertEquals(false, s.applying)
        assertNull(s.work)
    }

    @Test
    fun `on is adblock's resume, and names the list once it reads enabled`() = runTest {
        router.status = "paused"
        router.domains = "0"
        router.lag = 3
        val s = store()
        s.load()
        val o = s.setBlocking(true)
        assertEquals(listOf("/etc/init.d/adblock resume"), writes())
        assertEquals(AdblockOutcome.Tone.OK, o.tone)
        assertEquals("Blocking is on: adblock reads back enabled, with 76,412 names. It restarted dnsmasq with its list.", o.message.en())
        assertEquals(6, reads())
    }

    @Test
    fun `the init's refusal is reported after one re-read, not waited out`() = runTest {
        router.initRefuses = true
        val s = store()
        s.load()
        val o = s.setBlocking(false)
        assertEquals(AdblockOutcome.Tone.FAILED, o.tone)
        assertEquals(
            "adblock's init script refused the suspend (exit 1), as it does while another adblock run is going. It reads enabled.",
            o.message.en(),
        )
        assertEquals(2, reads())
    }

    @Test
    fun `a suspend that never shows is a failure after the whole wait, not a success on exit 0`() = runTest {
        router.switchNeverTakes = true
        val s = store()
        s.load()
        val o = s.setBlocking(false)
        assertEquals(AdblockOutcome.Tone.FAILED, o.tone)
        assertEquals("After 60 s adblock still reads enabled, not paused. logread -e adblock says why.", o.message.en())
        assertEquals(61, reads())
    }

    @Test
    fun `a switch that ends in adblock's error state is a failure`() = runTest {
        val s = store()
        s.load()
        router.lag = 0
        // Suspend queues processing, then paused; make the last frame an error instead.
        val o = run {
            router.switchNeverTakes = true
            router.frames.addLast { router.status = "processing" }
            router.frames.addLast { router.status = "error" }
            s.setBlocking(false)
        }
        assertEquals(AdblockOutcome.Tone.FAILED, o.tone)
        assertEquals("adblock's suspend ended in an error, and it isn't blocking: logread -e adblock says why.", o.message.en())
    }

    @Test
    fun `the switch runs nothing when adblock's status gives it nothing to do`() = runTest {
        val s = store()
        s.load()
        assertEquals(
            "adblock isn't suspended (it reads enabled), so there is nothing to resume.",
            s.setBlocking(true).message.en(),
        )
        router.status = "processing"
        s.load()
        assertEquals("adblock is building its lists. The switch works again once it is done.", s.setBlocking(false).message.en())
        router.status = "stopped"
        s.load()
        assertEquals("adblock isn't blocking (it reads stopped), so there is nothing to suspend.", s.setBlocking(false).message.en())
        assertEquals("adblock isn't suspended (it reads stopped), so there is nothing to resume.", s.setBlocking(true).message.en())
        router.status = "enabled"
        router.bootEnabled = false
        s.load()
        assertEquals(AdblockStore.NOT_ENABLED, s.setBlocking(false).message)
        router.installed = false
        s.load()
        assertEquals("adblock isn't installed.", s.setBlocking(false).message.en())
        assertEquals(emptyList<String>(), writes())
    }

    // ---- allow ----

    @Test
    fun `a name adblock would skip runs nothing, and says why`() = runTest {
        val s = store()
        s.load()
        listOf("", "com", "ads_x.example.com", "x'; reboot; '.example.com", "192.168.1.1").forEach {
            val o = s.allow(it)
            assertEquals(it, AdblockOutcome.Tone.FAILED, o.tone)
            assertEquals(AdblockOutcome.Task.ALLOW, o.task)
        }
        assertEquals(emptyList<String>(), writes())
        assertEquals(1, reads())
    }

    @Test
    fun `allow runs the exact command, re-reads the allowlist, and waits for the reload`() = runTest {
        val s = store()
        s.load()
        val o = s.allow("  S.YouTube.com ")
        assertEquals(listOf(Commands.adblockAllow(Adblock.ALLOWLIST, "s.youtube.com")), writes())
        assertEquals(AdblockOutcome.Tone.OK, o.tone)
        assertEquals(
            "Allowed s.youtube.com. /etc/adblock/adblock.allowlist lists s.youtube.com, and adblock reloaded at 21:42 " +
                "with 76,398 names.",
            o.message.en(),
        )
        assertTrue("s.youtube.com" in s.state!!.allowlist)
        // The read before; the re-read of the allowlist, with the reload not begun; two while it
        // builds; then enabled, with a new last run.
        assertEquals(5, reads())
    }

    @Test
    fun `a name already on the list only reloads, and the outcome says so`() = runTest {
        val s = store()
        s.load()
        val o = s.allow("good.example.org")
        assertEquals(AdblockOutcome.Tone.OK, o.tone)
        assertTrue(o.message.en(), o.message.en().startsWith("Allowed good.example.org. good.example.org was already in /etc/adblock/adblock.allowlist"))
    }

    @Test
    fun `allow is refused, with nothing run, while paused, building, or not started by rc d`() = runTest {
        val s = store()
        router.status = "paused"
        s.load()
        assertEquals(
            "Blocking is suspended. Turn it on first: the reload that takes the name in would end the suspend anyway.",
            s.allow("s.youtube.com").message.en(),
        )
        router.status = "processing"
        s.load()
        assertEquals(
            "adblock is building its lists, and would refuse a reload now. Try again once it is done.",
            s.allow("s.youtube.com").message.en(),
        )
        router.status = "error"
        s.load()
        assertEquals(
            "adblock isn't blocking (it reads error), so there's no list to take the name out of.",
            s.allow("s.youtube.com").message.en(),
        )
        router.status = "enabled"
        router.bootEnabled = false
        s.load()
        assertEquals(AdblockStore.NOT_ENABLED, s.allow("s.youtube.com").message)
        assertEquals(emptyList<String>(), writes())
    }

    @Test
    fun `a refused reload leaves the name listed, and says when it takes effect`() = runTest {
        router.initRefuses = true
        val s = store()
        s.load()
        val o = s.allow("s.youtube.com")
        assertEquals(AdblockOutcome.Tone.NOTE, o.tone)
        assertEquals(
            "/etc/adblock/adblock.allowlist lists s.youtube.com, but adblock's init script refused the reload (exit 1), " +
                "as it does while another adblock run is going. The name is let through from adblock's next reload.",
            o.message.en(),
        )
        assertEquals(2, reads())
    }

    @Test
    fun `a write that didn't land is a failure, whatever came back`() = runTest {
        router.allowWriteFails = true
        val s = store()
        s.load()
        val o = s.allow("s.youtube.com")
        assertEquals(AdblockOutcome.Tone.FAILED, o.tone)
        assertEquals(
            "/etc/adblock/adblock.allowlist still doesn't list s.youtube.com: sh: can't create " +
                "/etc/adblock/adblock.allowlist: Read-only file system.",
            o.message.en(),
        )
        assertEquals(2, reads())
    }

    @Test
    fun `a reload that ends in error is a failure, and one still running after the wait is a note`() = runTest {
        router.reloadEndsInError = true
        val s = store()
        s.load()
        val failed = s.allow("s.youtube.com")
        assertEquals(AdblockOutcome.Tone.FAILED, failed.tone)
        assertEquals(
            "/etc/adblock/adblock.allowlist lists s.youtube.com, but adblock's reload ended in an error and it isn't " +
                "blocking: logread -e adblock says why.",
            failed.message.en(),
        )

        router.status = "enabled"
        router.reloadEndsInError = false
        router.reloadNeverEnds = true
        s.load()
        val slow = s.allow("t.example.com")
        assertEquals(AdblockOutcome.Tone.NOTE, slow.tone)
        assertEquals(
            "/etc/adblock/adblock.allowlist lists t.example.com. After 180 s adblock was still reloading (it reads " +
                "processing); pull to refresh to see it finish.",
            slow.message.en(),
        )
    }

    @Test
    fun `a reload that never runs isn't taken for one, after the whole wait`() = runTest {
        router.reloadIgnored = true
        val s = store()
        s.load()
        val o = s.allow("s.youtube.com")
        assertEquals(AdblockOutcome.Tone.NOTE, o.tone)
        assertEquals(
            "/etc/adblock/adblock.allowlist lists s.youtube.com, but after 180 s adblock still shows its last run from " +
                "21:40: the reload hasn't run, and the name is let through from the next one. logread -e adblock says why.",
            o.message.en(),
        )
        assertEquals(92, reads())
    }

    @Test
    fun `when no re-read works during the reload, Allow says the router couldn't be read, not that adblock didn't reload`() = runTest {
        router.reloadIgnored = true
        val s = store()
        s.load()
        // The link drops right after the re-read that finds the name listed.
        router.frames.addLast { router.isConnected = false }
        val o = s.allow("s.youtube.com")
        assertEquals(AdblockOutcome.Tone.NOTE, o.tone)
        assertEquals(
            "/etc/adblock/adblock.allowlist lists s.youtube.com, but the router couldn't be re-read while adblock " +
                "reloaded: Can't reach 192.168.1.1. Pull to refresh to see how it went.",
            o.message.en(),
        )
    }

    @Test
    fun `a name past the allowlist's first 2000 lines is found by the script's own read-back, not failed`() = runTest {
        router.allowlist.addAll((1..2500).map { "n$it.example.com" })
        val s = store()
        s.load()
        assertEquals(2000, s.state!!.allowlist.size)
        val o = s.allow("s.youtube.com")
        assertEquals(AdblockOutcome.Tone.OK, o.tone)
        assertTrue(
            o.message.en(),
            o.message.en().startsWith("Allowed s.youtube.com. /etc/adblock/adblock.allowlist lists s.youtube.com, and adblock reloaded"),
        )
        assertTrue("s.youtube.com" !in s.state!!.allowlist)
        // Again, with the name there already: the script finds it and only reloads.
        assertEquals(AdblockOutcome.Tone.OK, s.allow("s.youtube.com").tone)
    }

    // ---- the report ----

    @Test
    fun `building a report runs report gen, then reads it`() = runTest {
        router.reportBuilt = false
        val s = store()
        s.load()
        s.loadReport()
        assertNull(s.report)
        val o = s.buildReport()
        assertEquals(listOf(Commands.ADBLOCK_REPORT_GEN), writes())
        assertEquals(AdblockOutcome.Tone.OK, o.tone)
        assertEquals("Report built: report window 00:04–21:40, 31,460 queries.", o.message.en())
        assertEquals(4_812L, s.report?.blocked)
    }

    @Test
    fun `a report is refused while reports are off or nothing captures, and the init's refusal is a failure`() = runTest {
        val s = store()
        router.adbReport = "0"
        s.load()
        assertEquals(
            "adblock's DNS report is off (adb_report), so there is no capture to build one from.",
            s.buildReport().message.en(),
        )
        router.adbReport = "1"
        router.tcpdump = false
        s.load()
        assertEquals(
            "tcpdump isn't installed, so adblock has captured nothing to build a report from.",
            s.buildReport().message.en(),
        )
        assertEquals(emptyList<String>(), writes())
        router.tcpdump = true
        router.reportGenExit = 1
        s.load()
        val o = s.buildReport()
        assertEquals(AdblockOutcome.Tone.FAILED, o.tone)
        assertEquals("adblock's init script refused the report (exit 1), as it does while another adblock run is going.", o.message.en())
    }

    @Test
    fun `Build waits for a report read already running, then reads the report it built`() = runTest {
        router.reportBuilt = false
        val s = store()
        s.load()
        // The page's first report read: the router has answered "no report", and it is on its way.
        router.reportGate = CompletableDeferred()
        launch { s.loadReport() }
        runCurrent()
        val build = async { s.buildReport() }
        runCurrent()
        router.reportGate!!.complete(Unit)
        val o = build.await()
        assertEquals(AdblockOutcome.Tone.OK, o.tone)
        assertEquals("Report built: report window 00:04–21:40, 31,460 queries.", o.message.en())
        assertEquals(31_460L, s.report?.total)
        assertEquals(2, router.execs.count { it == Commands.ADBLOCK_REPORT })
    }

    @Test
    fun `a report read adblock's init refuses keeps the report there was, whatever the status reads`() = runTest {
        val s = store()
        s.load()
        s.loadReport()
        assertEquals(31_460L, s.report?.total)
        // Another adblock run holds the pid while the status still reads enabled.
        router.initRefuses = true
        s.load()
        assertEquals(AdblockStatus.ENABLED, s.state!!.status)
        s.loadReport()
        assertEquals(31_460L, s.report?.total)
        assertNull(s.reportError)
        // Answered and empty: no report is built.
        router.initRefuses = false
        router.reportBuilt = false
        s.loadReport()
        assertNull(s.report)
    }

    @Test
    fun `a report built but refused on the read after says so, and keeps the report there was`() = runTest {
        val s = store()
        s.load()
        s.loadReport()
        router.refuseReportJson = true
        val o = s.buildReport()
        assertEquals(listOf(Commands.ADBLOCK_REPORT_GEN), writes())
        assertEquals(AdblockOutcome.Tone.NOTE, o.tone)
        assertEquals(
            "The report was built, but adblock's init script refused to print it (exit 1), as it does while another " +
                "adblock run is going. Pull to refresh once it is done.",
            o.message.en(),
        )
        assertEquals(31_460L, s.report?.total)
    }

    // ---- adblock 4.4 and 4.2 ----

    @Test
    fun `on 4_4, running is a build, and the switch, Allow and Build run nothing while it lasts`() = runTest {
        router.legacy = "4.4.2-r1"
        router.status = "running"
        router.domains = "0"
        val s = store()
        s.load()
        assertEquals(AdblockStatus.PROCESSING, s.state!!.status)
        assertEquals("adblock · building its lists", Adblock.hubSummary(s.state!!).en())
        assertEquals("adblock is building its lists. The switch works again once it is done.", s.setBlocking(false).message.en())
        assertEquals(
            "adblock is building its lists, and would refuse a reload now. Try again once it is done.",
            s.allow("s.youtube.com").message.en(),
        )
        assertEquals(
            "adblock is building its lists, and would refuse a report now. Try again once it is done.",
            s.buildReport().message.en(),
        )
        assertEquals(emptyList<String>(), writes())
    }

    @Test
    fun `on 4_4, the report there was stays while adblock is running a build`() = runTest {
        router.legacy = "4.4.2-r1"
        val s = store()
        s.load()
        s.loadReport()
        assertEquals(31_460L, s.report?.total)
        router.status = "running"
        s.load()
        s.loadReport()
        assertEquals(31_460L, s.report?.total)
    }

    @Test
    fun `on 4_4, suspend, resume and Allow wait through running to where they were going`() = runTest {
        router.legacy = "4.4.2-r1"
        val s = store()
        s.load()
        assertEquals("4.4.2-r1", s.state!!.runtime!!.version)
        assertEquals(AdblockOutcome.Tone.OK, s.setBlocking(false).tone)
        assertEquals(AdblockStatus.PAUSED, s.state!!.status)
        assertEquals(AdblockOutcome.Tone.OK, s.setBlocking(true).tone)
        assertEquals(AdblockStatus.ENABLED, s.state!!.status)
        val o = s.allow("s.youtube.com")
        assertEquals(AdblockOutcome.Tone.OK, o.tone)
        assertEquals(
            "Allowed s.youtube.com. /etc/adblock/adblock.allowlist lists s.youtube.com, and adblock reloaded at 21:42 " +
                "with 76,398 names.",
            o.message.en(),
        )
    }

    @Test
    fun `on 4_2 a resume rebuilds the list past the switch's 60 s, and gets a reload's wait, then a note`() = runTest {
        router.legacy = "4.2.3"
        router.status = "paused"
        router.domains = "0"
        val s = store()
        s.load()
        // 4.2's resume runs f_main again: it reads running from the 2nd re-read to the 72nd, past
        // the switch's 60 s, and enabled on the 73rd, at 144 s.
        router.switchNeverTakes = true
        router.frames.addLast {}
        router.frames.addLast { router.status = "running" }
        repeat(70) { router.frames.addLast {} }
        router.frames.addLast { router.status = "enabled"; router.domains = "76 412" }
        val o = s.setBlocking(true)
        assertEquals(listOf("/etc/init.d/adblock resume"), writes())
        assertEquals(o.message.en(), AdblockOutcome.Tone.OK, o.tone)
        assertEquals("Blocking is on: adblock reads back enabled, with 76,412 names. It restarted dnsmasq with its list.", o.message.en())
        assertEquals(1 + 73, reads())

        // Still building after a reload's 180 s: a note that it goes on, not a failure.
        router.status = "paused"
        router.domains = "0"
        s.load()
        router.execs.clear()
        router.frames.addLast { router.status = "running" }
        val slow = s.setBlocking(true)
        assertEquals(AdblockOutcome.Tone.NOTE, slow.tone)
        assertEquals("After 180 s adblock was still resuming (it reads running); pull to refresh to see it finish.", slow.message.en())
        // One re-read at 1 s, every 2 s after it to 179 s, and the last at 180 s.
        assertEquals(91, reads())
        assertEquals(false, s.applying)
        assertNull(s.work)
    }

    @Test
    fun `only a resume that reads as building waits longer, and an error while it builds is a failure`() = runTest {
        router.legacy = "4.2.3"
        router.status = "paused"
        router.domains = "0"
        router.switchNeverTakes = true
        val s = store()
        s.load()
        // A resume procd never runs still fails after the switch's own 60 s.
        val stuck = s.setBlocking(true)
        assertEquals(AdblockOutcome.Tone.FAILED, stuck.tone)
        assertEquals("After 60 s adblock still reads paused, not enabled. logread -e adblock says why.", stuck.message.en())
        assertEquals(1 + 60, reads())

        // A rebuild that ends in adblock's error state, past the 60 s, is a failure.
        router.frames.addLast { router.status = "running" }
        repeat(70) { router.frames.addLast {} }
        router.frames.addLast { router.status = "error" }
        val failed = s.setBlocking(true)
        assertEquals(AdblockOutcome.Tone.FAILED, failed.tone)
        assertEquals("adblock's resume ended in an error, and it isn't blocking: logread -e adblock says why.", failed.message.en())

        // A suspend that reads running keeps the switch's 60 s.
        router.status = "enabled"
        router.domains = "76 412"
        s.load()
        router.execs.clear()
        router.frames.addLast { router.status = "running" }
        val off = s.setBlocking(false)
        assertEquals(AdblockOutcome.Tone.FAILED, off.tone)
        assertEquals("After 60 s adblock still reads running, not paused. logread -e adblock says why.", off.message.en())
        assertEquals(60, reads())
    }

    @Test
    fun `on 4_2, Build reads the bare report it built`() = runTest {
        router.legacy = "4.2.3"
        router.reportBuilt = false
        val s = store()
        s.load()
        s.loadReport()
        assertNull(s.report)
        assertTrue(s.reportRead)
        val o = s.buildReport()
        assertEquals(listOf(Commands.ADBLOCK_REPORT_GEN), writes())
        assertEquals(AdblockOutcome.Tone.OK, o.tone)
        assertEquals("Report built: report window 00:04–21:40, 31,460 queries.", o.message.en())
        assertEquals(listOf("app-measurement.com", "googleads.g.doubleclick.net"), s.report!!.topBlocked.map { it.domain })
    }

    @Test
    fun `on 4_4 a name whose last part isn't letters runs nothing, and on 4_2 a name goes to the whitelist`() = runTest {
        router.legacy = "4.4.2-r1"
        val s = store()
        s.load()
        val idn = s.allow("shop.example.xn--p1ai")
        assertEquals(AdblockOutcome.Tone.FAILED, idn.tone)
        assertEquals("This router's adblock takes only letters in the last part, and would skip this name.", idn.message.en())
        assertEquals(emptyList<String>(), writes())
        router.legacy = "4.2.3"
        s.load()
        assertEquals(Adblock.WHITELIST, s.state!!.allowlistFile)
        val o = s.allow("s.youtube.com")
        assertEquals(listOf(Commands.adblockAllow(Adblock.WHITELIST, "s.youtube.com")), writes())
        assertEquals(AdblockOutcome.Tone.OK, o.tone)
        assertTrue(o.message.en(), o.message.en().startsWith("Allowed s.youtube.com. /etc/adblock/adblock.whitelist lists s.youtube.com"))
    }

    // ---- install ----

    @Test
    fun `the install offer is for adblock, and installed counts only once adblock is on the router`() = runTest {
        router.installed = false
        val s = store()
        s.load()
        assertEquals("none installed", Adblock.hubSummary(s.state!!).en())
        val plan = s.planInstall()
        assertEquals("apk", plan.packageManager)
        assertEquals(listOf("gawk", "coreutils-sort", "adblock"), plan.packages.map { it.first })
        assertNull(plan.problem)
        assertEquals(
            "Installed — adblock reads processing. It fetches its default feeds and builds its list, then restarts the " +
                "DNS server with it.",
            s.install().text.en(),
        )
        assertTrue(s.state!!.installed)
        assertEquals(listOf(Commands.ADBLOCK_PLAN, Commands.ADBLOCK_INSTALL), writes())
    }

    @Test
    fun `a failing install is reported in the package manager's words`() = runTest {
        router.installed = false
        router.installLands = false
        val s = store()
        s.load()
        assertEquals("Failed: ERROR: unable to select packages: adblock (no such package)", s.install().text.en())
        assertEquals(false, s.state!!.installed)
    }

    @Test
    fun `install runs nothing when a fresh read finds a blocker there already`() = runTest {
        router.installed = false
        val s = store()
        s.load()
        // AdGuard Home lands from elsewhere while the install dialog is open.
        router.others = listOf(Adblock.AGH)
        assertEquals("Failed: this router has AdGuard Home already, and the app doesn't add a second blocker.", s.install().text.en())
        router.others = emptyList()
        router.installed = true
        assertEquals("Failed: adblock is on the router already.", s.install().text.en())
        assertTrue(Commands.ADBLOCK_INSTALL !in router.execs)
        assertEquals(false, s.applying)
        assertNull(s.work)
    }
}
