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
import com.vivekkaushik.wrtpulse.ops.NtpDaemon
import com.vivekkaushik.wrtpulse.ops.NtpState
import com.vivekkaushik.wrtpulse.ops.PosixTz
import com.vivekkaushik.wrtpulse.ops.TimeZones
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** A phone whose clock, zone and monotonic time a test sets. */
private class TestClocks(var wall: Long, var zone: ZoneId, var elapsed: Long = 1_000_000) : Clocks {
    override fun elapsedMs() = elapsed
    override fun wallMs() = wall
    override fun zone() = zone
}

/**
 * A router as far as its time goes: `system` in uci ([FakeUci]), /tmp/TZ or the /tmp/localtime
 * link, sysntpd under procd, its own clock [skewSec] off the phone's, and the app's pauses. It
 * answers the Time screen's read from that state, runs batches into the uci, and does what the
 * reloads and Sync now do on a real one — or, when told to, does not.
 */
private class TimeRouter(override val target: SshTarget, private val phone: TestClocks) : SshConnection {
    var uci = FakeUci(
        "system",
        listOf(
            FakeUci.Section("system", "system", options = mapOf("hostname" to "OpenWrt", "timezone" to "GMT0", "zonename" to "UTC")),
            FakeUci.Section(
                "ntp", "timeserver", "ntp",
                options = mapOf("enabled" to "1"),
                lists = mapOf("server" to (0..3).map { "$it.openwrt.pool.ntp.org" }),
            ),
        ),
    )
    var tmpTz: String? = "GMT0"
    var localtime: String? = null

    /** Zones a zoneinfo package installed: for these the init script links /tmp/localtime. */
    var zoneinfo = setOf<String>()
    var initPresent = true
    var bootEnabled = true
    var running = true
    var peers = (0..3).map { "$it.openwrt.pool.ntp.org" }
    var extraNtpds = 0
    var skewSec = 0L

    /** busybox's ntpd as sysntpd runs it: /usr/sbin/ntpd, a link to busybox. [initPresent] is sysntpd's script. */
    var busyboxLink = true

    /** sysntpd's `stop` and `disable` do nothing: its ntpd runs on, and it stays in boot. */
    var sysntpdSticks = false

    /**
     * The feeds' ISC ntpd: /etc/init.d/ntpd and /sbin/ntpd. Its init script writes the uci
     * servers to /var/etc/ntpd.conf ([iscConf]) on every start, a reload included; the running
     * daemon keeps the servers it read when it started ([iscPeers]), so only a restart moves it.
     */
    var isc = false
    var iscBootEnabled = false
    var iscRunning = false
    var iscConf = listOf<String>()
    var iscPeers = listOf<String>()

    /** ISC's ntpd was run with busybox's flags: `-p` taken as its pid file, no server, waiting minutes. */
    var iscGotBusyboxFlags = false

    /** chrony or chrony-nts: /etc/init.d/chronyd, with settings of its own in /etc/config/chrony. */
    var chronyd = false
    var chronydRunning = false

    /**
     * The package manager finds no ntpd: the feed has none for this router, or its index was
     * never fetched (by a clock far behind, the feed's certificate is not valid yet). It says
     * so, the same either way, and installs nothing.
     */
    var feedLacksNtpd = false

    /** What the ntpd plan prints instead of apk's resolve, when set: opkg's sections, say. */
    var ntpdPlanOutput: String? = null

    /** A router whose busybox was built without ntpd: no sysntpd script, no /usr/sbin/ntpd, nothing running. */
    fun noNtpd() {
        initPresent = false
        busyboxLink = false
        bootEnabled = false
        running = false
    }

    /**
     * What installing the feeds' ntpd does: its postinst deletes busybox's /usr/sbin/ntpd link,
     * then the default postinst enables /etc/init.d/ntpd and starts it. On a stock image
     * sysntpd's script stays, and busybox's ntpd keeps running until something stops it.
     */
    fun installIsc() {
        isc = true
        busyboxLink = false
        iscBootEnabled = true
        iscStart()
    }

    /** The servers ISC's init script starts ntpd with; null when it opens no instance (NTP off, no server). */
    private fun iscWanted(): List<String>? {
        val ntp = uci.sections.firstOrNull { it.id == "ntp" } ?: return null
        if (ntp.options["enabled"] == "0") return null
        return ntp.lists["server"].orEmpty().takeIf { it.isNotEmpty() }
    }

    /**
     * ISC's `start`, and its `reload`, which is the same: the conf is rewritten, and procd starts
     * ntpd if it is not running — but a running one keeps its servers, as its command line,
     * which is all procd compares, never changes. An instance-less start stops it.
     */
    private fun iscStart() {
        val wanted = iscWanted()
        if (wanted == null) {
            iscRunning = false
            return
        }
        iscConf = wanted
        if (!iscRunning) {
            iscRunning = true
            iscPeers = wanted
        }
    }

    private fun iscRestart() {
        iscRunning = false
        iscStart()
    }

    /** `system reload` writes /tmp/TZ; false is a router where it does not take. */
    var reloadTakes = true

    /** What a batch exits with and prints, whatever it did. */
    var batchExit = 0
    var batchOutput = ""

    /** The link drops as a batch ends: the script has run, and its exit never comes back. */
    var batchDrops = false

    /** A restarted or one-shot ntpd reaches its servers and steps the clock. */
    var serversAnswer = true

    /** What the zone's dry run prints instead of this router's own reading of the string; null is its own. */
    var dryRunLine: String? = null

    /** The link stalls: reads of the clock time out. */
    var readsFail = false

    /** The `firewall` package: the app's pauses, and whatever schedules a test adds. */
    var fw = FakeUci("firewall", emptyList())

    /** The live ruleset's pause ends: MAC → the instant nft computed from `stop_date` at the last load. */
    var live = mapOf<String, Long>()

    /** When the firewall last loaded (fw4's state file); null is a router without one. */
    var fwLoadedAt: Long? = 1_000L
    var firewallReloads = 0

    /** fw4 loads, but leaves the pause rules out, as it does with a rule it cannot parse. */
    var fwDropsPauses = false

    /** Adds the app's pause for [mac] ending at [stop] (router-local), loaded live as the firewall would. */
    fun pause(mac: String, stop: String) {
        val section = Commands.pauseSection(mac)
        fw = FakeUci(
            "firewall",
            fw.sections + FakeUci.Section(
                section, "rule", section,
                options = mapOf("name" to "wrtpulse-pause-$mac", "src_mac" to mac, "target" to "REJECT", "stop_date" to stop),
            ),
        )
        loadFirewall()
    }

    /** What `firewall reload` does to the pauses: each end read in the zone the router has now. */
    fun loadFirewall() {
        val offset = ZoneOffset.ofTotalSeconds(PosixTz.parse(posix())!!.stdOffsetSec)
        live = if (fwDropsPauses) emptyMap() else fw.sections.filter { it.id.startsWith(Commands.PAUSE_PREFIX) }.associate { sec ->
            sec.options.getValue("src_mac") to LocalDateTime.parse(sec.options.getValue("stop_date")).toEpochSecond(offset)
        }
    }

    val execs = mutableListOf<String>()

    /** Commands the router sits on until [release] lets them through: a slow apply or sync. */
    var hold: (String) -> Boolean = { false }
    val release = CompletableDeferred<Unit>()

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override val isConnected = true

    private fun posix(): String = tmpTz ?: localtime?.let { TimeZones.posix(it.removePrefix("/usr/share/zoneinfo/")) } ?: "GMT0"

    /** The fake's zones are read at their standard offset; the tests run in December. */
    private fun dateLine(tz: String): String {
        val parsed = PosixTz.parse(tz)!!
        val epoch = phone.wall / 1000 + skewSec
        val offset = ZoneOffset.ofTotalSeconds(parsed.stdOffsetSec)
        val local = LocalDateTime.ofEpochSecond(epoch, 0, offset)
        val sign = if (parsed.stdOffsetSec < 0) "-" else "+"
        val a = kotlin.math.abs(parsed.stdOffsetSec)
        return "$epoch ${local.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))} " +
            "$sign%02d%02d ${parsed.std}".format(a / 3600, a % 3600 / 60)
    }

    private fun opt(name: String) = uci.options("system")?.get(name)

    private fun state(): String = buildString {
        val s = Commands.SECTION
        append("$s zone\n${opt("zonename").orEmpty()}\n")
        append("$s system\n").append(uci.show().lines().filter { it.startsWith("system.@system[0]") }.joinToString("\n")).append('\n')
        append("$s ntp\n").append(uci.show().lines().filter { it.startsWith("system.ntp") }.joinToString("\n")).append('\n')
        append("$s tz\n${tmpTz.orEmpty()}\n")
        append("$s localtime\n${localtime.orEmpty()}\n")
        // Each init script there, and "<name> enabled" for one in boot.
        append("$s ntpinit\n")
        if (initPresent) append("sysntpd\n").append(if (bootEnabled) "sysntpd enabled\n" else "")
        if (isc) append("ntpd\n").append(if (iscBootEnabled) "ntpd enabled\n" else "")
        if (chronyd) append("chronyd\n")
        // busybox installs its applet links relative; ISC's postrm puts this one back the same way.
        append("$s ntplink\n").append(if (busyboxLink) "../../bin/busybox\n" else "")
        append("$s ntpbin\n").append(if (isc) "/sbin/ntpd\n" else "")
        append("$s ntpd\n")
        if (running) {
            append("{\"sysntpd\":{\"instances\":{\"instance1\":{\"running\":true,\"pid\":2048,\"command\":[\"/usr/sbin/ntpd\",\"-n\",\"-N\"")
            peers.forEach { append(",\"-p\",\"$it\"") }
            append("]}}}}\n")
        } else append("{}\n")
        // ISC's init script opens two instances: ntpd itself, and a hotplug helper that sets no clock.
        append("$s iscntpd\n")
        if (iscRunning) {
            append(
                "{\"ntpd\":{\"instances\":{" +
                    "\"instance1\":{\"running\":true,\"pid\":2061,\"command\":[\"/sbin/ntpd\",\"-g\",\"-u\",\"ntp:ntp\",\"-p\",\"/var/run/ntpd.pid\",\"-n\",\"-c\",\"/var/etc/ntpd.conf\"]}," +
                    "\"instance2\":{\"running\":true,\"pid\":2062,\"command\":[\"/usr/sbin/ntpd.hotplug-helper\"]}}}}\n"
            )
        } else append("{}\n")
        // The file outlives the daemon: a stopped ntpd leaves the servers it last had.
        append("$s ntpconf\n").append(iscConf.joinToString("") { "server $it iburst\n" })
        val pids = (if (running) listOf(2051) else emptyList()) + (if (iscRunning) listOf(2061) else emptyList()) + (1..extraNtpds).map { 3000 + it }
        append("$s ntppids\n").append(pids.joinToString(" ")).append('\n')
        append("$s timed\n").append(if (chronydRunning) "chronyd\n" else "")
        // What FIREWALL_TIMES' grep keeps of `uci show firewall`.
        append("$s firewall\n")
        val keep = Regex("""^firewall\.[^.=]+=(rule|redirect|nat)$|^firewall\.[^.=]+\.(name|src_mac|start_date|stop_date|start_time|stop_time|weekdays|monthdays)=""")
        fw.show().lines().filter { keep.containsMatchIn(it) }.forEach { append(it).append('\n') }
        // nft prints each end in the zone of the process listing it, from the instant it holds.
        append("$s fwlive\n")
        val offset = ZoneOffset.ofTotalSeconds(PosixTz.parse(posix())!!.stdOffsetSec)
        live.forEach { (mac, at) ->
            val end = LocalDateTime.ofEpochSecond(at, 0, offset).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            append("\t\tmeta time <= \"$end\" ether saddr $mac counter reject comment \"!fw4: wrtpulse-pause-$mac\"\n")
        }
        append("$s fwstamp\n${fwLoadedAt ?: ""}\n")
    }

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        execs += command
        if (hold(command)) release.await()
        return when {
            command == Commands.ROUTER_DATE && readsFail -> throw SshException.Timeout("date")
            command == Commands.ROUTER_DATE -> ExecResult(dateLine(posix()) + "\n", "", 0)
            command == Commands.TIME_STATE -> ExecResult(state(), "", 0)
            command == Commands.PAUSE_CLOCK -> ExecResult(
                "${Commands.SECTION} date\n${dateLine(posix())}\n${Commands.SECTION} zone\n${opt("zonename").orEmpty()}\n" +
                    "${Commands.SECTION} fw4\n/sbin/fw4\n",
                "", 0,
            )
            command.startsWith("TZ='") ->
                ExecResult((dryRunLine ?: dateLine(command.substringAfter("TZ='").substringBefore("' date"))) + "\n", "", 0)
            command.startsWith("uci batch") -> batch(command).also { if (batchDrops) throw SshException.Disconnected() }
            command == Commands.ntpRestart(NtpDaemon.BUSYBOX) -> {
                // sysntpd runs /usr/sbin/ntpd: with the link gone, procd has nothing to start.
                running = initPresent && busyboxLink && iscWanted() != null
                if (serversAnswer && running) skewSec = 0
                ExecResult("", "", 0)
            }
            command == "/etc/init.d/ntpd restart" -> {
                if (!isc) return ExecResult("", "sh: /etc/init.d/ntpd: not found", 127)
                iscRestart()
                if (serversAnswer && iscRunning) skewSec = 0
                ExecResult("", "", 0)
            }
            // A bare `ntpd` is whichever the shell finds first: /usr/sbin (busybox's link), then /sbin (ISC's).
            command.startsWith("ntpd -n -q") -> when {
                busyboxLink -> oneShot()
                isc -> {
                    iscGotBusyboxFlags = true
                    throw SshException.Timeout(command)
                }
                else -> ExecResult("", "sh: ntpd: not found", 127)
            }
            command.startsWith("/usr/sbin/ntpd -n -q") ->
                if (busyboxLink) oneShot() else ExecResult("", "sh: /usr/sbin/ntpd: not found", 127)
            command == Commands.NTPD_PLAN && ntpdPlanOutput != null -> ExecResult(ntpdPlanOutput!!, "", 0)
            command == Commands.NTPD_PLAN -> ExecResult(
                listOf(
                    "pm" to "apk",
                    "plan" to if (feedLacksNtpd) NO_NTPD else
                        "(1/3) Installing ntp-utils (4.2.8_p18-r3)\n(2/3) Installing ntpd (4.2.8_p18-r3)\n(3/3) Installing libopenssl3 (3.5.4-r1)",
                    "sizes" to if (feedLacksNtpd) "" else "ntp-utils|820 KiB\nntpd|580 KiB\nlibopenssl3|4.9 MiB",
                    "df" to "/dev/ubi0_3 111016 3948 102228 4% /overlay",
                ).joinToString("") { (name, body) -> "${Commands.SECTION} $name\n$body\n" },
                "", 0,
            )
            command == Commands.NTPD_INSTALL ->
                if (feedLacksNtpd) {
                    ExecResult("", NO_NTPD, 1)
                } else {
                    installIsc()
                    ExecResult("installed\n", "", 0)
                }
            else -> error("unexpected command: $command")
        }
    }

    /** busybox's one-shot: it reaches its servers and steps the clock, or gives up as busybox's does. */
    private fun oneShot(): ExecResult = if (serversAnswer) {
        skewSec = 0
        ExecResult("", "", 0)
    } else ExecResult("", "ntpd: timed out waiting for 0.openwrt.pool.ntp.org", 142)

    /** Every batch the router ran, its `firewall` lines included. */
    val batches = mutableListOf<List<String>>()

    /** Firewall lines a batch staged that no `uci commit firewall` or `uci revert firewall` took: uci's delta. */
    var stagedFirewall = listOf<String>()

    private fun batch(command: String): ExecResult {
        val ops = command.substringAfter("<<'WRTPULSE_EOF'\n").substringBefore("WRTPULSE_EOF\n").lines().filter { it.isNotBlank() }
        batches += ops
        // uci batch reports a line it cannot do and carries on with the next. Every script
        // commits system first, so its lines land at once; firewall's wait in the delta for the
        // commit or the revert the script runs.
        val (firewallOps, systemOps) = ops.partition { it.substringAfter(' ').startsWith("firewall.") }
        systemOps.forEach { op -> runCatching { uci.run(listOf(op)) } }
        var pending = firewallOps
        // The steps run in the order the script gives them — a firewall loaded before the zone
        // reads its ends in the old one — and an `if` on the zone takes its `then` or its `else`
        // by what /tmp/TZ and /tmp/localtime hold at that point, as the shell's test would.
        val tail = command.substringAfterLast("WRTPULSE_EOF\n")
        var skipping = false
        STEPS.findAll(tail).forEach { m ->
            when {
                m.value.startsWith("if ") -> skipping = !zoneLive(m.value)
                m.value == "else" -> skipping = !skipping
                m.value == "fi" -> skipping = false
                skipping -> Unit
                m.value == "uci commit firewall" -> {
                    pending.forEach { op -> runCatching { fw.run(listOf(op)) } }
                    pending = emptyList()
                }
                m.value == "uci revert firewall" -> pending = emptyList()
                m.value == "/etc/init.d/system reload" -> if (reloadTakes) {
                    val zonename = opt("zonename")
                    val timezone = opt("timezone") ?: "GMT0"
                    tmpTz = timezone
                    localtime = null
                    if (zonename != null && zonename in zoneinfo) {
                        localtime = "/usr/share/zoneinfo/$zonename"
                        tmpTz = null
                    }
                }
                m.value == "/etc/init.d/firewall reload" -> {
                    firewallReloads++
                    fwLoadedAt = phone.wall / 1000 + skewSec
                    loadFirewall()
                }
                m.value == "/etc/init.d/sysntpd enable" -> if (initPresent) bootEnabled = true
                m.value == "/etc/init.d/sysntpd disable" -> if (initPresent && !sysntpdSticks) bootEnabled = false
                m.value == "/etc/init.d/sysntpd stop" -> if (initPresent && !sysntpdSticks) running = false
                m.value == "/etc/init.d/sysntpd reload" -> if (initPresent) {
                    val ntp = uci.sections.firstOrNull { it.id == "ntp" }
                    val servers = ntp?.lists?.get("server").orEmpty()
                    running = busyboxLink && ntp != null && ntp.options["enabled"] != "0" && servers.isNotEmpty()
                    peers = servers
                }
                m.value == "/etc/init.d/ntpd enable" -> if (isc) iscBootEnabled = true
                m.value == "/etc/init.d/ntpd reload" -> if (isc) iscStart()
                m.value == "/etc/init.d/ntpd restart" -> if (isc) iscRestart()
            }
        }
        stagedFirewall = pending
        return ExecResult(batchOutput, "", batchExit)
    }

    /** The script's zone test against this router: /tmp/TZ holds the string, or, without it, /tmp/localtime links the file. */
    private fun zoneLive(test: String): Boolean {
        val (posix, path) = Regex("""= '([^']*)'""").findAll(test).map { it.groupValues[1] }.toList()
        return tmpTz == posix || (tmpTz.isNullOrEmpty() && localtime == path)
    }

    private companion object {
        /** apk with no ntpd in its index: what it says to a plan and to an install alike. */
        const val NO_NTPD = "ERROR: unable to select packages:\n  ntpd (no such package):\n    required by: world[ntpd]"

        /** What the fake acts on in a script's tail, in order; anything else (`uci commit system`) is a no-op here. */
        val STEPS = Regex(
            """if .+?; then|\belse\b|\bfi\b|uci (?:commit|revert) firewall|/etc/init\.d/(?:system|firewall|sysntpd|ntpd) (?:reload|restart|enable|disable|stop)"""
        )
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = error("unused")
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {}
}

@OptIn(ExperimentalCoroutinesApi::class)
class TimeStoreTest {

    /** One read: the clock on its own, timed against its own round trip, then the rest. */
    private val READ = listOf(Commands.ROUTER_DATE, Commands.TIME_STATE)

    /**
     * 2026-12-02 15:11:06.5 UTC: 20:41:06 on a phone at UTC+05:30. Half a second in, so the
     * router's whole-second `date` sits where the read assumes it does, in the middle of its second.
     */
    private val clocks = TestClocks(Instant.parse("2026-12-02T15:11:06.500Z").toEpochMilli(), ZoneId.of("Asia/Kolkata"))
    private val target = SshTarget("192.168.1.1", identity = "home")
    private val router = TimeRouter(target, clocks)
    private val session = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection = router
        },
        { SshAuth.Password(CharArray(0)) },
    )

    /**
     * The store gets a scope of its own on the test's scheduler, as it gets the app's rather than
     * a screen's: an apply or a sync outlives whatever launched it.
     */
    private fun TestScope.store(): TimeStore = TimeStore(session, CoroutineScope(coroutineContext + Job()), clocks)

    private suspend fun TestScope.loaded(): TimeStore = store().apply { load() }

    // ---- the read ----

    /** The test router's case: UTC on the router, UTC+05:30 on the phone. */
    @Test
    fun `a router on UTC with the phone on IST is local time apart, and the read writes nothing`() = runTest {
        val s = loaded()
        val t = s.time!!
        assertEquals("UTC", t.zone.zonename)
        assertEquals("GMT0", t.zone.effective)
        assertEquals("+0000", t.clock.offset)
        assertEquals("GMT", t.clock.abbreviation)
        assertEquals(ZoneMismatch.OFFSET, s.mismatch())
        assertEquals(19_800, s.apartSec())
        assertEquals("UTC", s.savedZone)
        assertEquals("Asia/Kolkata", s.phoneZone)
        assertTrue(t.agreement is ClockAgreement.Agree)
        assertEquals(READ, router.execs)
    }

    @Test
    fun `the one-tap fix stages both options and writes nothing until applied`() = runTest {
        val s = loaded()
        s.usePhoneZone()
        assertEquals("Asia/Kolkata", s.stagedZone)
        assertEquals(2, s.pendingCount)
        assertEquals("Unsaved timezone", s.pendingLabel.en())
        assertEquals(
            listOf("set system.@system[0].zonename='Asia/Kolkata'", "set system.@system[0].timezone='IST-5:30'"),
            s.ops(),
        )
        assertEquals(
            listOf(
                "- system.@system[0].zonename='UTC'" to false,
                "+ system.@system[0].zonename='Asia/Kolkata'" to true,
                "- system.@system[0].timezone='GMT0'" to false,
                "+ system.@system[0].timezone='IST-5:30'" to true,
            ),
            s.diffLines(),
        )
        assertEquals("$ uci commit system && /etc/init.d/system reload", s.commitLine())
        assertEquals(READ, router.execs)
        // Discarding leaves nothing pending.
        s.revert()
        assertEquals(0, s.pendingCount)
        assertNull(s.stagedZone)
    }

    @Test
    fun `the batch is one uci takes`() = runTest {
        val s = loaded()
        s.usePhoneZone()
        val start = router.uci.sections
        router.uci.run(s.ops()).assertLeaves(start, edited = mapOf("system" to mapOf("zonename" to "Asia/Kolkata", "timezone" to "IST-5:30")))
    }

    /** Rules 2 and 3: the router's own dry run first, then a re-read of uci, /tmp/TZ and date. */
    @Test
    fun `apply writes, reloads, and confirms on uci, tmp TZ and date`() = runTest {
        val s = loaded()
        var snapshots = 0
        val kept = mutableListOf<Boolean>()
        s.beforeApply = { snapshots++ }
        s.afterApply = { kept += it }
        s.usePhoneZone()
        s.dryRunZone()
        assertEquals("+0530", s.dryRun!!.date!!.offset)
        assertEquals("IST", s.dryRun!!.date!!.abbreviation)
        assertFalse(s.dryRunDisagrees())
        assertTrue(s.apply())
        assertEquals(
            READ + Commands.zoneDryRun("IST-5:30") + Commands.timeApply(
                listOf("set system.@system[0].zonename='Asia/Kolkata'", "set system.@system[0].timezone='IST-5:30'"),
                zone = TimeZones.zone("Asia/Kolkata"), ntp = null, enableAtBoot = false,
            ) + READ,
            router.execs,
        )
        assertTrue(s.outcome!!.ok)
        assertEquals(listOf("Applied — the router reads 20:41 IST (+0530); /tmp/TZ holds IST-5:30."), s.outcome!!.lines.en())
        assertEquals(0, s.pendingCount)
        assertEquals(ZoneMismatch.NONE, s.mismatch())
        assertEquals(1, snapshots)
        assertEquals(listOf(true), kept)
    }

    /** Exit 0 is not the proof: a reload that did not take is reported. */
    @Test
    fun `a reload that does not take is reported, and staging again offers the reload`() = runTest {
        router.reloadTakes = false
        val s = loaded()
        s.usePhoneZone()
        assertFalse(s.apply())
        val lines = s.outcome!!.lines.en()
        assertFalse(s.outcome!!.ok)
        assertTrue(lines.toString(), lines.contains("/tmp/TZ reads 'GMT0', not 'IST-5:30': the reload did not take."))
        assertTrue(lines.toString(), lines.contains("date +%z prints +0000; Asia/Kolkata reads +0530 now."))
        // uci holds the zone now; what is left is the reload, and it stays staged.
        assertTrue(s.time!!.zone.notLive)
        assertTrue(s.reloadOnly)
        assertEquals(1, s.pendingCount)
        assertTrue(s.ops().isEmpty())
        router.reloadTakes = true
        assertTrue(s.apply())
        assertTrue(router.execs.last { it.startsWith("uci batch") }.endsWith("WRTPULSE_EOF\nuci commit system && /etc/init.d/system reload"))
        assertFalse(s.time!!.zone.notLive)
    }

    /** An init script's exit code is not the verdict: a reload that returned 1 but took is a success. */
    @Test
    fun `a non-zero exit with a clean re-read is applied`() = runTest {
        router.batchExit = 1
        val s = loaded()
        s.usePhoneZone()
        assertTrue(s.apply())
        assertTrue(s.outcome!!.ok)
    }

    /**
     * The router runs the script to its end whatever the screen does, so the re-read and the
     * verdict have to as well: Back, the bottom bar or the zone list takes the screen, and the
     * scope its Apply was launched in, away mid-apply.
     */
    @Test
    fun `an apply the screen leaves mid-way still reads the router back and reports`() = runTest {
        val s = loaded()
        val kept = mutableListOf<Boolean>()
        s.afterApply = { kept += it }
        s.usePhoneZone()
        router.hold = { it.startsWith("uci batch") }
        val screen = launch { s.apply() }
        runCurrent()
        assertTrue(s.applying)
        screen.cancel()
        router.release.complete(Unit)
        advanceUntilIdle()
        assertFalse(s.applying)
        assertEquals(outcome(true, listOf("Applied — the router reads 20:41 IST (+0530); /tmp/TZ holds IST-5:30.")), s.outcome?.en())
        assertNull(s.stagedZone)
        assertEquals(listOf(true), kept)
    }

    /** The same for Sync now, which opening the zone list used to cut off before its re-read. */
    @Test
    fun `a sync the screen leaves mid-way still reads the clock back`() = runTest {
        router.skewSec = -41
        val s = loaded()
        router.hold = { it == Commands.ntpRestart(NtpDaemon.BUSYBOX) }
        val screen = launch { s.syncNow() }
        runCurrent()
        assertTrue(s.syncing)
        screen.cancel()
        router.release.complete(Unit)
        advanceUntilIdle()
        assertFalse(s.syncing)
        assertEquals(
            outcome(true, listOf("The router's clock is within 1 s of this phone's. It was 41 s behind this phone's.")),
            s.syncOutcome?.en(),
        )
    }

    /** And a reload that did not take shows what the router printed beside the checks that failed. */
    @Test
    fun `what the router printed is shown when a check fails`() = runTest {
        router.reloadTakes = false
        router.batchOutput = "validation failed"
        val s = loaded()
        s.usePhoneZone()
        assertFalse(s.apply())
        assertEquals("The router said: validation failed", s.outcome!!.lines.en().last())
    }

    /** With zoneinfo installed the init script links /tmp/localtime and removes /tmp/TZ. */
    @Test
    fun `a zone linked from zoneinfo passes the check without tmp TZ`() = runTest {
        router.zoneinfo = setOf("Asia/Kolkata")
        val s = loaded()
        s.usePhoneZone()
        assertTrue(s.apply())
        assertNull(s.time!!.zone.tmpTz)
        assertEquals("/usr/share/zoneinfo/Asia/Kolkata", s.time!!.zone.localtime)
        assertEquals(listOf("Applied — the router reads 20:41 IST (+0530); /tmp/localtime → /usr/share/zoneinfo/Asia/Kolkata."), s.outcome!!.lines.en())
    }

    /** The phone reports an old name for the zone the router already has. */
    @Test
    fun `an alias of the router's zone is the same zone`() = runTest {
        router.uci = FakeUci("system", listOf(FakeUci.Section("system", "system", options = mapOf("timezone" to "IST-5:30", "zonename" to "Asia/Kolkata"))))
        router.tmpTz = "IST-5:30"
        clocks.zone = ZoneId.of("Asia/Calcutta")
        val s = loaded()
        assertEquals("Asia/Kolkata", s.phoneZone)
        assertEquals(ZoneMismatch.NONE, s.mismatch())
        assertEquals(0, s.apartSec())
        s.usePhoneZone()
        assertNull(s.stagedZone)
        assertEquals(0, s.pendingCount)
    }

    /** UTC and London agree in December, and part in March. */
    @Test
    fun `the same offset today with other daylight-saving dates is still a mismatch`() = runTest {
        clocks.zone = ZoneId.of("Europe/London")
        val s = loaded()
        assertEquals(0, s.apartSec())
        assertEquals(ZoneMismatch.RULES, s.mismatch())
        s.usePhoneZone()
        assertEquals(listOf("set system.@system[0].zonename='Europe/London'", "set system.@system[0].timezone='GMT0BST,M3.5.0/1,M10.5.0'"), s.ops())
    }

    /** A phone on UTC under another name, against OpenWrt's own UTC: nothing to fix. */
    @Test
    fun `OpenWrt's UTC is the same zone as a phone on Etc_UTC`() = runTest {
        clocks.zone = ZoneId.of("Etc/UTC")
        val s = loaded()
        assertEquals("UTC", s.phoneZone)
        assertEquals(ZoneMismatch.NONE, s.mismatch())
    }

    @Test
    fun `a phone zone the table does not know gets no one-tap fix`() = runTest {
        clocks.zone = ZoneId.of("GMT+05:30")
        val s = loaded()
        assertNull(s.phoneZone)
        assertEquals(ZoneMismatch.OFFSET, s.mismatch())
        s.usePhoneZone()
        assertNull(s.stagedZone)
    }

    @Test
    fun `picking a zone in the list stages it by its table name`() = runTest {
        val s = loaded()
        s.stageZone("US/Eastern")
        assertEquals("America/New_York", s.stagedZone)
        s.stageZone("UTC")
        assertNull(s.stagedZone)
        s.stageZone("Mars/Olympus_Mons")
        assertNull(s.stagedZone)
    }

    // ---- what a new zone does to pauses and schedules ----

    private val phone = "aa:aa:aa:aa:aa:aa"
    private val tablet = "bb:bb:bb:bb:bb:bb"

    /** The script's test that Asia/Kolkata took, before it lets the firewall follow (TimeTest pins its text). */
    private val kolkataLive = Commands.zoneLive(TimeZones.zone("Asia/Kolkata")!!)

    /** A UTC router with two running pauses and one that has ended but not yet been deleted. */
    private fun pausedRouter() {
        router.pause(phone, "2026-12-02T16:30:00")
        router.pause(tablet, "2026-12-03T01:00:00")
        router.pause("cc:cc:cc:cc:cc:cc", "2026-12-02T14:00:00")
    }

    /** UTC → IST: every end moves by +05:30 and so ends at the same instant, the ended one too. */
    @Test
    fun `a zone change rewrites every pause's end into the new zone, in the same batch`() = runTest {
        pausedRouter()
        val s = loaded()
        s.clientName = { mac -> if (mac == phone) "OnePlus" else null }
        assertTrue(s.pauseRewrites().isEmpty())
        s.usePhoneZone()
        assertEquals(ZoneShift.ByZone(ZoneId.of("UTC"), ZoneId.of("Asia/Kolkata")), s.zoneShift())
        assertEquals(
            listOf(
                PauseRewrite(phone, "2026-12-02T16:30:00", "2026-12-02T22:00:00"),
                PauseRewrite(tablet, "2026-12-03T01:00:00", "2026-12-03T06:30:00"),
                PauseRewrite("cc:cc:cc:cc:cc:cc", "2026-12-02T14:00:00", "2026-12-02T19:30:00"),
            ).sortedBy { it.mac },
            s.pauseRewrites(),
        )
        assertEquals(
            listOf(
                "set system.@system[0].zonename='Asia/Kolkata'",
                "set system.@system[0].timezone='IST-5:30'",
                "set firewall.wrtpulse_pause_aaaaaaaaaaaa.stop_date='2026-12-02T22:00:00'",
                "set firewall.wrtpulse_pause_bbbbbbbbbbbb.stop_date='2026-12-03T06:30:00'",
                "set firewall.wrtpulse_pause_cccccccccccc.stop_date='2026-12-02T19:30:00'",
            ),
            s.ops(),
        )
        // The rewrites follow from the zone; the pending bar still counts the zone's two values.
        assertEquals(2, s.pendingCount)
        assertEquals(
            listOf(
                "OnePlus pause: ends 22:00 IST, rewritten 16:30 → 22:00",
                "bb:bb:bb:bb:bb:bb pause: ends 06:30 Thu 3 Dec IST, rewritten 01:00 → 06:30",
                "cc:cc:cc:cc:cc:cc pause: ends 19:30 IST, rewritten 14:00 → 19:30",
            ),
            s.pauseLines().en(),
        )
        assertEquals(
            listOf(
                "- firewall.wrtpulse_pause_aaaaaaaaaaaa.stop_date='2026-12-02T16:30:00'" to false,
                "+ firewall.wrtpulse_pause_aaaaaaaaaaaa.stop_date='2026-12-02T22:00:00'" to true,
            ),
            s.firewallDiffLines().take(2),
        )
        // firewall is committed and reloaded once the zone has taken, so nft reads the new one;
        // with a zone that did not take, its lines are reverted.
        assertEquals(
            "$ uci commit system && { /etc/init.d/system reload; if $kolkataLive; then uci commit firewall && " +
                "/etc/init.d/firewall reload; else uci revert firewall; fi; }",
            s.commitLine(),
        )
    }

    /**
     * After the apply: uci holds the new ends, the live ruleset ends each pause at the same
     * instant as before, and fw4's state file says the firewall loaded again.
     */
    @Test
    fun `apply carries the pauses, reloads the firewall after the zone, and checks the live ruleset`() = runTest {
        pausedRouter()
        val before = router.live
        val s = loaded()
        s.usePhoneZone()
        s.dryRunZone()
        assertTrue(s.apply())
        assertEquals(1, router.firewallReloads)
        assertEquals("2026-12-02T22:00:00", router.fw.options(Commands.pauseSection(phone))!!["stop_date"])
        assertEquals(before, router.live)
        assertEquals(mapOf(phone to "2026-12-02 22:00:00", tablet to "2026-12-03 06:30:00", "cc:cc:cc:cc:cc:cc" to "2026-12-02 19:30:00"), s.time!!.livePauseEnds)
        assertEquals(
            listOf(
                "Applied — the router reads 20:41 IST (+0530); /tmp/TZ holds IST-5:30.",
                "Firewall reloaded (fw4.state rewritten): 3 pauses end at the same moment as before.",
            ),
            s.outcome!!.lines.en(),
        )
    }

    /**
     * The firewall reload has to come after the zone's: loaded before it, the rewritten ends would
     * be read in the old zone and every pause would end 5 h 30 min late.
     */
    @Test
    fun `a firewall loaded before the zone would read the new ends in the old zone, and the check says so`() = runTest {
        pausedRouter()
        val s = loaded()
        s.usePhoneZone()
        // The same batch, committed whole, with the reloads the wrong way round.
        val wrong = Commands.uciBatch(s.ops(), listOf("system", "firewall"), "{ /etc/init.d/firewall reload; /etc/init.d/system reload; }")
        router.exec(wrong, 30_000)
        val read = RouterTimes.read(session, clocks).getOrThrow()
        val problems = TimeCheck.pauses(s.pauseRewrites(), read, mapOf(phone to "OnePlus")).en()
        assertTrue(problems.toString(), problems.contains("OnePlus's pause: the live firewall ends it 2026-12-03 03:30:00, not 2026-12-02 22:00:00."))
    }

    @Test
    fun `a pause fw4 left out of the live ruleset is reported, one that ended meanwhile is not`() = runTest {
        pausedRouter()
        val s = loaded()
        s.clientName = { mac -> if (mac == phone) "OnePlus" else null }
        s.usePhoneZone()
        // The tablet's pause ends and is deleted between the read and the apply.
        router.fw.run(listOf("delete firewall.${Commands.pauseSection(tablet)}"))
        router.fwDropsPauses = true
        assertFalse(s.apply())
        val lines = s.outcome!!.lines.en()
        assertTrue(lines.toString(), lines.contains("OnePlus's pause is not in the live firewall: fw4 loaded no rule for it."))
        assertFalse(lines.toString(), lines.any { "bb:bb" in it })
        // The batch did not bring the deleted pause back.
        assertNull(router.fw.options(Commands.pauseSection(tablet)))
    }

    @Test
    fun `a firewall that did not reload is reported`() = runTest {
        pausedRouter()
        val s = loaded()
        s.usePhoneZone()
        val script = s.applyScript()
        // A router whose firewall reload does nothing: same state file, same live ends.
        router.exec(script.replace("/etc/init.d/firewall reload", "true"), 30_000)
        val read = RouterTimes.read(session, clocks).getOrThrow()
        assertEquals(
            listOf("The firewall did not reload: its rules that match on time still run in the old zone."),
            TimeCheck.firewallReload(1_000L, read.firewallLoadedAt).en(),
        )
        // Without fw4's state file nothing can be said, and nothing is claimed.
        assertTrue(TimeCheck.firewallReload(null, null).isEmpty())
    }

    /**
     * A zone reload that did not take: the firewall is neither committed nor reloaded, so the
     * pause keeps its end in the zone the clock still follows, in uci and in the live ruleset.
     * Reloaded with the rewritten end, nft would read 16:30 in IST, and this phone would have
     * its internet back 5 h 30 min early.
     */
    @Test
    fun `a zone that did not take leaves the pauses and the firewall as they were`() = runTest {
        router.uci.run(listOf("set system.@system[0].zonename='Asia/Kolkata'", "set system.@system[0].timezone='IST-5:30'"))
        router.tmpTz = "IST-5:30"
        router.pause(phone, "2026-12-02T22:00:00")
        val live = router.live
        router.reloadTakes = false
        val s = loaded()
        s.stageZone("UTC")
        assertEquals(listOf(PauseRewrite(phone, "2026-12-02T22:00:00", "2026-12-02T16:30:00")), s.pauseRewrites())
        assertFalse(s.apply())
        assertEquals(0, router.firewallReloads)
        assertEquals(live, router.live)
        assertEquals("2026-12-02T22:00:00", router.fw.options(Commands.pauseSection(phone))!!["stop_date"])
        // Reverted, not left in uci's delta for the next commit of firewall to pick up.
        assertTrue(router.stagedFirewall.isEmpty())
        val lines = s.outcome!!.lines.en()
        assertTrue(lines.toString(), lines.contains("/tmp/TZ reads 'IST-5:30', not 'GMT0': the reload did not take."))
        assertTrue(lines.toString(), lines.contains("The firewall was left alone: its pauses and schedules keep the zone the clock still follows."))
    }

    /**
     * The retry a failed zone reload offers moves each end once, from the zone the clock still
     * follows. Had the first try committed its rewrite, the retry would carry 22:00 a second
     * time, to 03:30 the next day, and the pause would end 5 h 30 min late.
     */
    @Test
    fun `the retry after a zone reload that did not take moves each pause's end once`() = runTest {
        router.pause(phone, "2026-12-02T16:30:00")
        val live = router.live
        router.reloadTakes = false
        val s = loaded()
        s.usePhoneZone()
        assertFalse(s.apply())
        assertTrue(s.reloadOnly)
        assertEquals(listOf("set firewall.wrtpulse_pause_aaaaaaaaaaaa.stop_date='2026-12-02T22:00:00'"), s.ops())
        router.reloadTakes = true
        assertTrue(s.apply())
        assertEquals("2026-12-02T22:00:00", router.fw.options(Commands.pauseSection(phone))!!["stop_date"])
        assertEquals(live, router.live)
    }

    /** A schedule with no pauses still needs the reload: nft turned its hours into UTC at the last load. */
    @Test
    fun `a schedule alone makes a zone change reload the firewall, and an NTP change never does`() = runTest {
        router.fw = FakeUci(
            "firewall",
            listOf(
                FakeUci.Section(
                    "bed", "rule",
                    options = mapOf("name" to "Kids bedtime", "src" to "lan", "dest" to "wan", "start_time" to "22:00:00", "stop_time" to "07:00:00", "target" to "REJECT"),
                ),
            ),
        )
        val s = loaded()
        assertTrue(s.time!!.hasTimeMatches)
        s.setNtpOn(false)
        assertFalse(s.reloadsFirewall)
        assertFalse("firewall" in s.applyScript())
        s.revert()
        s.usePhoneZone()
        assertTrue(s.reloadsFirewall)
        assertTrue(s.pauseRewrites().isEmpty())
        assertEquals("$ uci commit system && { /etc/init.d/system reload; if $kolkataLive; then /etc/init.d/firewall reload; fi; }", s.commitLine())
        assertTrue(s.apply())
        assertEquals(1, router.firewallReloads)
        assertEquals("Firewall reloaded (fw4.state rewritten): 1 schedule now follows the new zone.", s.outcome!!.lines.en().last())
    }

    @Test
    fun `no rule on time, no firewall reload`() = runTest {
        val s = loaded()
        s.usePhoneZone()
        assertFalse(s.reloadsFirewall)
        assertEquals("$ uci commit system && /etc/init.d/system reload", s.commitLine())
        assertTrue(s.apply())
        assertEquals(0, router.firewallReloads)
    }

    /**
     * When the router's clock follows something other than what its zonename says — here a saved
     * zone that was never reloaded — the tz database cannot say what the old zone was, and the
     * offsets in force are used: `date +%z`, and the dry run's.
     */
    @Test
    fun `with the old zone unknown, the offsets now are used, the dry run's for the new zone`() = runTest {
        router.uci.run(listOf("set system.@system[0].zonename='Asia/Kolkata'", "set system.@system[0].timezone='IST-5:30'"))
        pausedRouter()
        val s = loaded()
        assertTrue(s.time!!.zone.notLive)
        s.stageZone("Asia/Kolkata")
        assertTrue(s.reloadOnly)
        assertEquals(ZoneShift.ByOffset(0, 19_800, OffsetSource.PHONE), s.zoneShift())
        s.dryRunZone()
        assertEquals(ZoneShift.ByOffset(0, 19_800, OffsetSource.DRY_RUN), s.zoneShift())
        assertEquals("offsets now, +0000 → +0530 (the router's dry run)", s.zoneShift()!!.label.en())
        assertEquals(
            listOf(
                "set firewall.wrtpulse_pause_aaaaaaaaaaaa.stop_date='2026-12-02T22:00:00'",
                "set firewall.wrtpulse_pause_bbbbbbbbbbbb.stop_date='2026-12-03T06:30:00'",
                "set firewall.wrtpulse_pause_cccccccccccc.stop_date='2026-12-02T19:30:00'",
            ),
            s.ops(),
        )
        assertTrue(s.apply())
    }

    /**
     * The tz database carries the ends only while the router's dry run reads the new string the
     * way it does. A router whose musl reads it as another offset — the zone's rules changed in
     * one tz database and not the other — gets ends worked out with its own offset, since nft
     * will read them with its own rules.
     */
    @Test
    fun `when the router reads the new string otherwise, the pauses follow the router's offset`() = runTest {
        pausedRouter()
        val s = loaded()
        s.usePhoneZone()
        assertEquals(ZoneShift.ByZone(ZoneId.of("UTC"), ZoneId.of("Asia/Kolkata")), s.zoneShift())
        router.dryRunLine = "1796224266 2026-12-02T21:41:06 +0630 IST"
        s.dryRunZone()
        assertTrue(s.dryRunDisagrees())
        assertEquals(ZoneShift.ByOffset(0, 23_400, OffsetSource.DRY_RUN), s.zoneShift())
        assertEquals(PauseRewrite(phone, "2026-12-02T16:30:00", "2026-12-02T23:00:00"), s.pauseRewrites().first { it.mac == phone })
    }

    /** A dry run that got no answer runs again the next time Review asks; Apply waits for an answer. */
    @Test
    fun `a dry run that got no answer runs again, and Apply waits for one`() = runTest {
        val s = loaded()
        assertFalse(s.dryRunPending)
        s.usePhoneZone()
        assertTrue(s.dryRunPending)
        router.dryRunLine = "sh: date: not found"
        s.dryRunZone()
        assertNull(s.dryRun!!.date)
        // Answered, if not well: Apply goes ahead on this phone's tz database, with the output shown.
        assertFalse(s.dryRunPending)
        router.dryRunLine = null
        s.dryRunZone()
        assertEquals("+0530", s.dryRun!!.date!!.offset)
        // One the router answered is not asked again.
        s.dryRunZone()
        assertEquals(2, router.execs.count { it.startsWith("TZ='") })
    }

    /** With no time on fw4.state, nothing shows the firewall reloaded, and the outcome does not claim it. */
    @Test
    fun `a firewall reload with no fw4 state time is not claimed`() {
        val read = RouterTimes.parse(
            mapOf("date" to "1796224266 2026-12-02T20:41:06 +0530 IST", "firewall" to "firewall.bed=rule\nfirewall.bed.start_time='22:00:00'"),
            0, 0, 0,
        )!!
        assertNull(read.firewallLoadedAt)
        assertEquals(
            listOf("Firewall reload ran (not confirmed: no fw4.state time): 1 schedule now follows the new zone."),
            TimeCheck.applied(read, zone = false, ntp = false, firewall = true).en(),
        )
    }

    /**
     * The Clients screen's cleanup of expired pauses stands back while a zone apply runs and for
     * a while after, so no read taken across the change deletes a pause by the old clock.
     */
    @Test
    fun `pause cleanup is held while the zone changes, and for a while after`() = runTest {
        val s = loaded()
        assertFalse(s.pauseCleanupHeld())
        s.usePhoneZone()
        var heldDuring = false
        s.beforeApply = { heldDuring = s.pauseCleanupHeld() }
        assertTrue(s.apply())
        assertTrue(heldDuring)
        assertTrue(s.pauseCleanupHeld())
        clocks.elapsed += TimeStore.PAUSE_HOLD_MS
        assertFalse(s.pauseCleanupHeld())
        // An NTP-only apply moves no pause, and holds nothing after.
        s.setNtpOn(false)
        assertTrue(s.apply())
        assertFalse(s.pauseCleanupHeld())
    }

    // ---- NTP ----

    @Test
    fun `turning NTP off writes enabled 0, reloads sysntpd, and finds ntpd stopped`() = runTest {
        val s = loaded()
        s.setNtpOn(false)
        assertEquals(listOf("set system.ntp.enabled='0'"), s.ops())
        assertEquals("Unsaved NTP settings", s.pendingLabel.en())
        assertEquals("$ uci commit system && /etc/init.d/sysntpd reload", s.commitLine())
        s.setNtpOn(true)
        assertEquals(0, s.pendingCount)
        s.setNtpOn(false)
        assertTrue(s.apply())
        assertFalse(router.running)
        assertEquals(listOf("NTP is off — ntpd stopped."), s.outcome!!.lines.en())
    }

    @Test
    fun `servers are gated, then written back as a whole list`() = runTest {
        val s = loaded()
        assertNotNull(s.serverProblem("-x"))
        assertNotNull(s.serverProblem("a b"))
        assertNotNull(s.serverProblem("pool.ntp.org;reboot"))
        assertEquals("0.OpenWrt.pool.ntp.org is on the list already.", s.addServer("0.OpenWrt.pool.ntp.org")?.en())
        assertNull(s.addServer(" time.cloudflare.com "))
        s.removeServer("3.openwrt.pool.ntp.org")
        assertEquals(2, s.pendingCount)
        val start = router.uci.sections
        val ops = s.ops()
        assertEquals("delete system.ntp.server", ops.first())
        router.uci.run(ops).assertLeaves(
            start,
            editedLists = mapOf("ntp" to mapOf("server" to listOf("0.openwrt.pool.ntp.org", "1.openwrt.pool.ntp.org", "2.openwrt.pool.ntp.org", "time.cloudflare.com"))),
        )
        assertEquals(
            listOf("- system.ntp.server='3.openwrt.pool.ntp.org'" to false, "+ system.ntp.server='time.cloudflare.com'" to true),
            s.diffLines(),
        )
    }

    @Test
    fun `the re-read checks ntpd took the new servers`() = runTest {
        val s = loaded()
        assertNull(s.addServer("time.cloudflare.com"))
        assertTrue(s.apply())
        assertTrue(router.peers.contains("time.cloudflare.com"))
        assertEquals(listOf("NTP is on — ntpd running with 5 servers."), s.outcome!!.lines.en())
    }

    /** LuCI's way: a new section with the default pool, and sysntpd back in boot. */
    @Test
    fun `NTP turned on with no section creates it with LuCI's defaults and enables sysntpd at boot`() = runTest {
        router.uci = FakeUci("system", listOf(FakeUci.Section("system", "system", options = mapOf("timezone" to "GMT0", "zonename" to "UTC"))))
        router.running = false
        router.bootEnabled = false
        val s = loaded()
        assertFalse(s.ntpOn)
        s.setNtpOn(true)
        assertEquals(
            listOf("set system.ntp=timeserver", "set system.ntp.enabled='1'", "delete system.ntp.server") +
                (0..3).map { "add_list system.ntp.server='$it.openwrt.pool.ntp.org'" },
            s.ops(),
        )
        assertTrue(s.applyScript().endsWith("uci commit system && { /etc/init.d/sysntpd enable; /etc/init.d/sysntpd reload; }"))
        assertTrue(s.apply())
        assertTrue(router.running && router.bootEnabled)
    }

    /**
     * A reconnect runs a whole command again (RouterSession.exec), and add_list appends: a batch
     * that committed before the link dropped must leave the same list when it runs a second time.
     */
    @Test
    fun `a batch that runs twice still leaves one server list`() = runTest {
        router.uci = FakeUci("system", listOf(FakeUci.Section("system", "system", options = mapOf("timezone" to "GMT0", "zonename" to "UTC"))))
        router.running = false
        val s = loaded()
        s.setNtpOn(true)
        val script = s.applyScript()
        router.exec(script, 30_000)
        router.exec(script, 30_000)
        assertEquals(NtpState.DEFAULT_SERVERS, router.uci.sections.single { it.id == "ntp" }.lists["server"])
    }

    /**
     * sysntpd takes a missing `enabled` as on: a section made only to hold a new server would
     * start ntpd behind a switch that shows NTP off, and the re-read would call it a failure.
     */
    @Test
    fun `a server added with no ntp section leaves NTP off, as the switch shows`() = runTest {
        router.uci = FakeUci("system", listOf(FakeUci.Section("system", "system", options = mapOf("timezone" to "GMT0", "zonename" to "UTC"))))
        router.running = false
        val s = loaded()
        assertFalse(s.ntpOn)
        assertNull(s.addServer("time.example.com"))
        assertEquals(
            listOf("set system.ntp=timeserver", "set system.ntp.enabled='0'", "delete system.ntp.server", "add_list system.ntp.server='time.example.com'"),
            s.ops(),
        )
        assertTrue(s.diffLines().contains("+ system.ntp.enabled='0'" to true))
        assertTrue(s.apply())
        assertFalse(router.running)
        assertFalse(s.ntpOn)
        assertEquals(listOf("time.example.com"), s.time!!.ntp.servers)
    }

    /** Sync now and an apply never overlap: an NTP change would start procd's ntpd beside the one-shot. */
    @Test
    fun `nothing is applied while Sync now runs, and the screen stops reading`() = runTest {
        router.uci.run(listOf("set system.ntp.enabled='0'"))
        router.running = false
        router.skewSec = 300
        val s = loaded()
        router.hold = { it.startsWith("/usr/sbin/ntpd -n -q") }
        val sync = launch { s.syncNow() }
        runCurrent()
        assertTrue(s.syncing)
        // LiveRefresh stands back: a read now would count the one-shot as another ntpd.
        assertTrue(s.refreshPaused)
        s.setNtpOn(true)
        assertFalse(s.apply())
        assertTrue(router.batches.isEmpty())
        router.release.complete(Unit)
        advanceUntilIdle()
        assertTrue(sync.isCompleted)
        assertFalse(s.syncing || s.refreshPaused)
        assertTrue(s.syncOutcome!!.ok)
        // Once it is over, the change goes through.
        assertTrue(s.apply())
        assertEquals(1, router.batches.size)
    }

    /** A second tap while an apply runs is refused, not taken for done: Review stays open for the first. */
    @Test
    fun `a second apply while one runs is refused`() = runTest {
        val s = loaded()
        s.usePhoneZone()
        router.hold = { it.startsWith("uci batch") }
        val first = launch { s.apply() }
        runCurrent()
        assertFalse(s.apply())
        router.release.complete(Unit)
        advanceUntilIdle()
        assertTrue(first.isCompleted)
        assertEquals(1, router.batches.size)
        assertTrue(s.outcome!!.ok)
    }

    /** Another client made the same change meanwhile: the next read drops what is staged, Cancel and all. */
    @Test
    fun `a read that finds the staged value on the router already drops it`() = runTest {
        val s = loaded()
        s.setNtpOn(false)
        s.usePhoneZone()
        assertEquals(3, s.pendingCount)
        router.uci.run(listOf("set system.ntp.enabled='0'"))
        s.load()
        assertNull(s.stagedNtpOn)
        assertEquals(2, s.pendingCount)
        router.uci.run(listOf("set system.@system[0].zonename='Asia/Kolkata'", "set system.@system[0].timezone='IST-5:30'"))
        router.tmpTz = "IST-5:30"
        s.load()
        assertNull(s.stagedZone)
        assertEquals(0, s.pendingCount)
    }

    /**
     * Each error where it belongs: an apply's stays, whatever the 30 s refresh does, until the
     * next apply, a discard or a change staged; a failed refresh is the read's, not the apply's.
     */
    @Test
    fun `an apply's error outlasts the reads after it, and a failed read is the read's own`() = runTest {
        val s = loaded()
        s.usePhoneZone()
        s.beforeApply = { throw SshException.CommandFailed("sysupgrade -b", 1, "no space left") }
        assertFalse(s.apply())
        val why = s.applyError?.en()
        assertEquals("`sysupgrade -b` exited 1: no space left", why)
        s.load()
        assertEquals(why, s.applyError?.en())
        assertNull(s.error)
        router.readsFail = true
        s.load()
        assertEquals("Timed out: date", s.error?.en())
        assertEquals(why, s.applyError?.en())
        // The last read that worked stays up.
        assertNotNull(s.time)
        s.revert()
        assertNull(s.applyError)
        router.readsFail = false
        s.load()
        assertNull(s.error)
    }

    /**
     * The screen, left mid-apply and opened again, offers Cancel while the apply still runs. It
     * drops nothing then: a zone whose reload does not take stays staged, as the reload to retry.
     */
    @Test
    fun `Cancel while an apply runs drops nothing, so a reload that did not take can be retried`() = runTest {
        router.reloadTakes = false
        val s = loaded()
        s.usePhoneZone()
        router.hold = { it.startsWith("uci batch") }
        val screen = launch { s.apply() }
        runCurrent()
        assertTrue(s.applying)
        screen.cancel()
        s.revert()
        assertEquals("Asia/Kolkata", s.stagedZone)
        assertEquals(2, s.pendingCount)
        router.release.complete(Unit)
        advanceUntilIdle()
        assertFalse(s.outcome!!.ok)
        assertEquals("Asia/Kolkata", s.stagedZone)
        assertTrue(s.reloadOnly)
        router.reloadTakes = true
        assertTrue(s.apply())
        assertFalse(s.time!!.zone.notLive)
    }

    /**
     * Nor does "Use this phone's zone" stage anything under a running apply: the apply's success
     * clears what is staged, and would take a zone picked meanwhile with it.
     */
    @Test
    fun `the phone's zone is not staged under a running apply`() = runTest {
        val s = loaded()
        s.setNtpOn(false)
        router.hold = { it.startsWith("uci batch") }
        val screen = launch { s.apply() }
        runCurrent()
        assertTrue(s.applying)
        screen.cancel()
        s.usePhoneZone()
        assertNull(s.stagedZone)
        router.release.complete(Unit)
        advanceUntilIdle()
        assertTrue(s.outcome!!.ok)
        assertEquals(0, s.pendingCount)
        // Once it has ended, the one-tap fix stages the zone as before.
        s.usePhoneZone()
        assertEquals("Asia/Kolkata", s.stagedZone)
    }

    /**
     * An apply that breaks off after the screen was left — here the snapshot fails — keeps its
     * changes staged, and the main screen says why, since Review is closed by then. A read that
     * finds it all on the router after all leaves nothing pending, and nothing to explain.
     */
    @Test
    fun `an apply that broke off after the screen was left says why beside what is still staged`() = runTest {
        val s = loaded()
        s.usePhoneZone()
        val snapshot = CompletableDeferred<Unit>()
        s.beforeApply = {
            snapshot.await()
            throw SshException.CommandFailed("sysupgrade -b", 1, "no space left")
        }
        val screen = launch { s.apply() }
        runCurrent()
        assertTrue(s.applying)
        assertNull(s.brokeOff)
        screen.cancel()
        snapshot.complete(Unit)
        advanceUntilIdle()
        assertFalse(s.applying)
        assertTrue(router.batches.isEmpty())
        // Nothing was read back, so there is no outcome; the changes wait, and the notice says why.
        assertNull(s.outcome)
        assertEquals(2, s.pendingCount)
        assertEquals(
            outcome(false, listOf("The last apply broke off before the router was read back: `sysupgrade -b` exited 1: no space left")),
            s.brokeOff?.en(),
        )
        router.uci.run(listOf("set system.@system[0].zonename='Asia/Kolkata'", "set system.@system[0].timezone='IST-5:30'"))
        router.tmpTz = "IST-5:30"
        s.load()
        assertEquals(0, s.pendingCount)
        assertNull(s.brokeOff)
    }

    /**
     * The link drops after the script ran, so the apply breaks off; a read then finds the zone on
     * the router, and nothing is pending. The next change staged was never applied: it comes
     * without the notice, and without the error Review shows.
     */
    @Test
    fun `the broke-off notice does not come back with the next change staged`() = runTest {
        val s = loaded()
        s.usePhoneZone()
        router.batchDrops = true
        assertFalse(s.apply())
        assertEquals("Connection lost", s.applyError?.en())
        assertNotNull(s.brokeOff)
        s.load()
        assertEquals("Asia/Kolkata", s.time!!.zone.zonename)
        assertEquals(0, s.pendingCount)
        assertNull(s.brokeOff)
        s.setNtpOn(false)
        assertEquals(1, s.pendingCount)
        assertNull(s.brokeOff)
        assertNull(s.applyError)
    }

    /**
     * Nor when the change is staged before that read: the read then leaves the change pending,
     * and could not tell it from what the apply had staged. Staging drops the notice, as it drops
     * the last outcome.
     */
    @Test
    fun `a change staged before the read finds the broken-off apply drops the notice too`() = runTest {
        val s = loaded()
        s.usePhoneZone()
        router.batchDrops = true
        assertFalse(s.apply())
        assertEquals(2, s.pendingCount)
        assertNotNull(s.brokeOff)
        s.setNtpOn(false)
        assertNull(s.brokeOff)
        s.load()
        assertEquals(1, s.pendingCount)
        assertNull(s.brokeOff)
        assertNull(s.applyError)
    }

    // ---- sync now ----

    @Test
    fun `sync now restarts the running sysntpd and the re-read finds the clock right`() = runTest {
        router.skewSec = -41
        val s = loaded()
        assertEquals(ClockAgreement.Off(-41), s.time!!.agreement)
        assertEquals("/etc/init.d/sysntpd restart", s.syncCommand)
        s.syncNow()
        assertEquals(READ + Commands.ntpRestart(NtpDaemon.BUSYBOX) + READ, router.execs)
        assertEquals(
            outcome(true, listOf("The router's clock is within 1 s of this phone's. It was 41 s behind this phone's.")),
            s.syncOutcome?.en(),
        )
    }

    @Test
    fun `a restart whose servers never answer is reported once ntpd has had its burst`() = runTest {
        router.skewSec = -41
        router.serversAnswer = false
        val s = loaded()
        s.syncNow()
        assertEquals(2 + TimeStore.SYNC_RETRIES, router.execs.count { it == Commands.TIME_STATE })
        assertEquals(
            outcome(false, listOf("sysntpd restarted, but the router's clock is still 41 s behind this phone's. Its time servers may not be answering.")),
            s.syncOutcome?.en(),
        )
    }

    /** No daemon to fight: a one-shot with the uci servers that pass the gate. */
    @Test
    fun `with no ntpd running, sync now is one ntpd with the servers that pass the gate`() = runTest {
        router.uci.run(listOf("set system.ntp.enabled='0'", "add_list system.ntp.server='bad;host'"))
        router.running = false
        router.skewSec = 300
        val s = loaded()
        assertEquals(Commands.ntpOnce((0..3).map { "$it.openwrt.pool.ntp.org" }), s.syncCommand)
        s.syncNow()
        assertTrue(s.syncOutcome!!.ok)
        assertEquals("The router's clock is within 1 s of this phone's. It was 5 min ahead of this phone's.", s.syncOutcome!!.lines.en().single())
    }

    @Test
    fun `a one-shot that gives up says so`() = runTest {
        router.running = false
        router.serversAnswer = false
        router.skewSec = 300
        val s = loaded()
        s.syncNow()
        assertEquals(
            "ntpd gave up without setting the clock, and the router's clock is still 5 min ahead of this phone's. " +
                "It said: ntpd: timed out waiting for 0.openwrt.pool.ntp.org",
            s.syncOutcome!!.lines.en().single(),
        )
    }

    /** A second clock-setter beside one already there is what the choice of command avoids. */
    @Test
    fun `sync now will not start an ntpd beside another`() = runTest {
        router.running = false
        router.extraNtpds = 1
        val s = loaded()
        assertNull(s.syncCommand)
        assertEquals("Another ntpd is already running; a second would fight it over the clock.", s.syncBlocked?.en())
        s.syncNow()
        assertEquals(READ, router.execs)
    }

    @Test
    fun `sync now is blocked without ntpd or servers`() = runTest {
        router.running = false
        router.initPresent = false
        assertEquals("This router's busybox has no ntpd.", loaded().syncBlocked?.en())
        router.initPresent = true
        router.uci.run(listOf("delete system.ntp.server"))
        assertEquals("No time servers are set.", loaded().syncBlocked?.en())
    }

    // ---- which NTP daemon: busybox's, ISC's, or none ----

    private val pool = (0..3).map { "$it.openwrt.pool.ntp.org" }

    /**
     * busybox built without ntpd, and nothing else keeping time: the card offers the feeds' ntpd
     * through the install-consent plan, then reads the router back and drives what landed.
     */
    @Test
    fun `a router whose busybox has no ntpd is offered ntpd, and the re-read finds it keeping time`() = runTest {
        router.noNtpd()
        router.skewSec = -41
        val s = loaded()
        assertTrue(s.offersNtpd)
        assertNull(s.syncCommand)
        assertEquals("This router's busybox has no ntpd.", s.syncBlocked?.en())
        val plan = s.planNtpdInstall()
        assertNull(plan.problem)
        assertEquals(listOf("ntp-utils", "ntpd", "libopenssl3"), plan.packages.map { it.first })
        assertEquals("Installed — ntpd is running.", s.installNtpd().text.en())
        assertEquals(READ + Commands.NTPD_PLAN + Commands.NTPD_INSTALL + READ, router.execs)
        // The re-read: ISC ntpd keeps time now, from the system.ntp the card edits.
        assertFalse(s.offersNtpd)
        assertTrue(s.time!!.ntp.running)
        assertEquals(pool, s.time!!.ntp.runningPeers)
        assertEquals("/etc/init.d/ntpd restart", s.syncCommand)
        s.syncNow()
        assertTrue(s.syncOutcome!!.ok)
    }

    /**
     * ISC ntpd on a stock image, after a reboot: sysntpd's script is still there and in boot,
     * busybox's /usr/sbin/ntpd link is not. /etc/init.d/ntpd drives it, the first NTP change
     * takes sysntpd out of boot, and busybox's flags never reach ISC's ntpd, which would take
     * `-p` for its pid file and wait minutes.
     */
    @Test
    fun `ISC ntpd on a stock image is driven by its own script, never with busybox's flags`() = runTest {
        router.running = false
        router.installIsc()
        router.skewSec = -41
        val s = loaded()
        assertFalse(s.offersNtpd)
        assertEquals("/etc/init.d/ntpd restart", s.syncCommand)
        s.syncNow()
        assertTrue(s.syncOutcome!!.ok)
        // sysntpd is still in boot, where a busybox upgrade would start it again: the change takes it out.
        s.setNtpOn(false)
        assertEquals("$ uci commit system && { /etc/init.d/sysntpd stop; /etc/init.d/sysntpd disable; /etc/init.d/ntpd restart; }", s.commitLine())
        assertTrue(s.apply())
        assertFalse(router.iscRunning)
        assertFalse(router.bootEnabled)
        // NTP off: nothing runs, and Sync now starts nothing behind the switch.
        assertNull(s.syncCommand)
        assertEquals("NTP is off, so ntpd is not running: switch it on and apply, and ntpd sets the clock as it starts.", s.syncBlocked?.en())
        s.syncNow()
        assertFalse(router.iscGotBusyboxFlags)
        assertTrue(router.execs.none { "-n -q" in it })
    }

    /**
     * The read can be 30 s old, and ntpd can land meanwhile from the Packages screen: then the
     * busybox link is gone and a bare `ntpd` is ISC's. The one-shot names the link itself, so
     * it fails there instead of running ISC's ntpd.
     */
    @Test
    fun `a one-shot chosen before ntpd was installed cannot reach ISC's ntpd`() = runTest {
        router.uci.run(listOf("set system.ntp.enabled='0'"))
        router.running = false
        router.skewSec = 300
        val s = loaded()
        assertNotNull(s.syncCommand)
        router.installIsc()
        s.syncNow()
        assertFalse(router.iscGotBusyboxFlags)
        assertFalse(s.syncOutcome!!.ok)
    }

    /**
     * ISC's init script writes its servers to /var/etc/ntpd.conf, and procd compares only the
     * command line, which never changes: a reload rewrites the file and leaves the running ntpd
     * on its old servers. So an NTP change restarts it.
     */
    @Test
    fun `with ISC ntpd a server change restarts it, since a reload leaves it on its old servers`() = runTest {
        router.noNtpd()
        router.installIsc()
        val s = loaded()
        assertNull(s.addServer("time.cloudflare.com"))
        assertEquals("$ uci commit system && /etc/init.d/ntpd restart", s.commitLine())
        assertTrue(s.apply())
        assertEquals(pool + "time.cloudflare.com", router.iscPeers)
        assertEquals(listOf("NTP is on — ntpd running with 5 servers."), s.outcome!!.lines.en())
    }

    /** chrony keeps its own settings: nothing is offered beside it, and no ntpd is started beside it. */
    @Test
    fun `with chrony keeping time nothing is offered, and no one-shot runs beside it`() = runTest {
        router.noNtpd()
        router.chronyd = true
        router.chronydRunning = true
        val s = loaded()
        assertFalse(s.offersNtpd)
        assertNull(s.syncCommand)
        assertEquals("chronyd keeps this router's clock with settings of its own; this card drives sysntpd and ISC ntpd only.", s.syncBlocked?.en())
        // A stock router with chrony added: sysntpd is off, chronyd runs.
        router.initPresent = true
        router.busyboxLink = true
        router.uci.run(listOf("set system.ntp.enabled='0'"))
        val stock = loaded()
        assertFalse(stock.offersNtpd)
        assertNull(stock.syncCommand)
        assertEquals("chronyd is already running; a second would fight it over the clock.", stock.syncBlocked?.en())
    }

    /**
     * An installed chrony that is not running keeps no time, and the card says so. It still
     * blocks the offer: started again, or at boot, it would set the clock beside ntpd. Gone,
     * the offer comes back.
     */
    @Test
    fun `an installed chrony that is not running keeps no time, and still blocks the offer`() = runTest {
        router.noNtpd()
        router.chronyd = true
        val s = loaded()
        assertFalse(s.offersNtpd)
        assertNull(s.syncCommand)
        assertEquals(
            "chronyd is installed but not running, so nothing keeps this router's clock. Start it from Services, " +
                "where it keeps settings of its own; or remove it from Packages, and this card offers ntpd.",
            s.syncBlocked?.en(),
        )
        // An ntpd running beside it is what sets the clock now, so that is the reason given.
        router.extraNtpds = 1
        assertEquals("Another ntpd is already running; a second would fight it over the clock.", loaded().syncBlocked?.en())
        router.extraNtpds = 0
        router.chronyd = false
        assertTrue(loaded().offersNtpd)
    }

    /**
     * ntpd installed on a stock image, before a reboot: its package took busybox's link away,
     * but sysntpd's ntpd runs on until something stops it. The card drives ISC's, says the
     * other sets the clock too, and starts nothing a third time.
     */
    @Test
    fun `busybox's ntpd left running beside ISC ntpd is named, and nothing runs beside them`() = runTest {
        router.installIsc()
        val s = loaded()
        val n = s.time!!.ntp
        assertEquals(NtpDaemon.ISC, n.daemon)
        assertEquals(listOf("sysntpd"), n.othersRunning)
        assertTrue(n.foreign)
        assertFalse(s.offersNtpd)
        // A restart of ISC's ntpd starts no second one.
        assertEquals("/etc/init.d/ntpd restart", s.syncCommand)
        // Down, it is not started beside busybox's.
        router.iscRunning = false
        val down = loaded()
        assertNull(down.syncCommand)
        assertEquals("sysntpd is already running; a second would fight it over the clock.", down.syncBlocked?.en())
        // An NTP change stops busybox's ntpd and takes sysntpd out of boot, then restarts ISC's.
        assertNull(down.addServer("time.cloudflare.com"))
        assertEquals("$ uci commit system && { /etc/init.d/sysntpd stop; /etc/init.d/sysntpd disable; /etc/init.d/ntpd restart; }", down.commitLine())
    }

    /**
     * One process owns the clock: busybox's sysntpd, which ntpd's package leaves running and in
     * boot, is stopped and taken out of boot by the next NTP change applied here. The change
     * shows it, and the re-read checks it; with NTP switched off, no ntpd runs at all.
     */
    @Test
    fun `an NTP change with ISC ntpd stops busybox's sysntpd and takes it out of boot`() = runTest {
        router.installIsc()
        val s = loaded()
        assertEquals(
            "busybox's ntpd still runs under sysntpd: two daemons set this clock. " +
                "Applying an NTP change here stops sysntpd and takes it out of boot.",
            s.ntpWarning?.en(),
        )
        s.setNtpOn(false)
        assertEquals("$ uci commit system && { /etc/init.d/sysntpd stop; /etc/init.d/sysntpd disable; /etc/init.d/ntpd restart; }", s.commitLine())
        assertTrue(s.apply())
        assertFalse(router.running)
        assertFalse(router.bootEnabled)
        assertFalse(router.iscRunning)
        assertEquals(listOf("NTP is off — ntpd stopped.", "sysntpd stopped and taken out of boot."), s.outcome!!.lines.en())
        assertTrue(s.time!!.ntp.othersRunning.isEmpty())
        assertFalse(s.time!!.ntp.foreign)
        // Back on, ISC's ntpd starts alone, and there is nothing left to stop.
        s.setNtpOn(true)
        assertEquals("$ uci commit system && /etc/init.d/ntpd restart", s.commitLine())
        assertTrue(s.apply())
        assertTrue(router.iscRunning)
        assertFalse(router.running)
        assertEquals(listOf("NTP is on — ntpd running with 4 servers."), s.outcome!!.lines.en())
        assertNull(s.ntpWarning?.en())
    }

    /** The re-read is the verdict: a sysntpd still running, or still in boot, fails the apply, which says which. */
    @Test
    fun `a sysntpd that will not stop fails the apply, which says what is left`() = runTest {
        router.installIsc()
        router.sysntpdSticks = true
        val s = loaded()
        s.setNtpOn(false)
        assertFalse(s.apply())
        assertEquals(listOf("busybox's ntpd still runs under sysntpd.", "sysntpd is still enabled at boot."), s.outcome!!.lines.en())
    }

    /** The warning is about two clock-setters at once: with the card's own ntpd stopped, the other keeps the clock alone. */
    @Test
    fun `the two-daemon warning shows only while the card's own ntpd runs beside another`() = runTest {
        // A stock router with chrony keeping time and NTP off: only chronyd sets the clock.
        router.chronyd = true
        router.chronydRunning = true
        router.uci.run(listOf("set system.ntp.enabled='0'"))
        router.running = false
        assertNull(loaded().ntpWarning?.en())
        // sysntpd's ntpd running too: now two do.
        router.uci.run(listOf("set system.ntp.enabled='1'"))
        router.running = true
        assertEquals("chronyd also runs: two daemons set this clock.", loaded().ntpWarning?.en())
        // ISC ntpd stopped while busybox's runs on under sysntpd: one clock-setter, which Sync now names.
        router.chronyd = false
        router.chronydRunning = false
        router.installIsc()
        router.iscRunning = false
        val iscDown = loaded()
        assertNull(iscDown.ntpWarning?.en())
        assertEquals("sysntpd is already running; a second would fight it over the clock.", iscDown.syncBlocked?.en())
    }

    /** NTP on and ISC ntpd down (it died, or was stopped by hand): Sync now starts it, which is what its settings ask for. */
    @Test
    fun `with NTP on and ISC ntpd down, sync now starts it`() = runTest {
        router.noNtpd()
        router.installIsc()
        router.iscRunning = false
        router.skewSec = 300
        val s = loaded()
        assertFalse(s.time!!.ntp.running)
        assertEquals("/etc/init.d/ntpd restart", s.syncCommand)
        s.syncNow()
        assertTrue(router.iscRunning)
        assertEquals("The router's clock is within 1 s of this phone's. It was 5 min ahead of this phone's.", s.syncOutcome!!.lines.en().single())
    }

    /** ISC ntpd sets the clock in about ten seconds once its names resolve: the re-read waits longer for it. */
    @Test
    fun `an ISC restart whose servers never answer is reported once ntpd has had its time`() = runTest {
        router.noNtpd()
        router.installIsc()
        router.skewSec = -41
        router.serversAnswer = false
        val s = loaded()
        s.syncNow()
        assertEquals(2 + TimeStore.SYNC_RETRIES_ISC, router.execs.count { it == Commands.TIME_STATE })
        assertEquals(
            outcome(false, listOf("ntpd restarted, but the router's clock is still 41 s behind this phone's. Its time servers may not be answering.")),
            s.syncOutcome?.en(),
        )
    }

    /** A feed without ntpd: the install fails as the package manager says, and the offer stays. */
    @Test
    fun `an install the feed cannot satisfy says why, and the offer stays`() = runTest {
        router.noNtpd()
        router.feedLacksNtpd = true
        val s = loaded()
        assertEquals(
            "Failed: ERROR: unable to select packages: · ntpd (no such package): · required by: world[ntpd]",
            s.installNtpd().text.en(),
        )
        assertTrue(s.offersNtpd)
        assertFalse(s.installing)
    }

    /**
     * The feeds are fetched over HTTPS, so a router clock far behind can fail the plan and the
     * install: by it, the feed's certificate is not valid yet. Both then name the clock, and how
     * to set it with no ntpd yet. A clock near enough keeps the package manager's own reading,
     * and a plan that resolved shows no problem however far off the clock is.
     */
    @Test
    fun `a feed that fails with the router's clock far behind names the clock`() = runTest {
        router.noNtpd()
        router.feedLacksNtpd = true
        router.skewSec = -92 * 86_400L
        val s = loaded()
        val clock = "The router's clock is 92 d behind this phone's, and the feeds are fetched over HTTPS: by that clock " +
            "their certificates may not be valid yet, which is likely why this failed. Set the router's clock, then try " +
            "again; with no ntpd yet, date -s 'YYYY-MM-DD hh:mm' in the Terminal tab sets it."
        assertEquals("Couldn't get ntpd from the apk feed. $clock", s.planNtpdInstall().problem?.en())
        assertEquals(
            "Failed: $clock The package manager said: ERROR: unable to select packages: · ntpd (no such package): · required by: world[ntpd]",
            s.installNtpd().text.en(),
        )
        // The line is a week: an hour past it names the clock, an hour short of it does not.
        router.skewSec = -(TimeStore.CLOCK_CAUSE_SEC + 3600)
        assertTrue(loaded().planNtpdInstall().problem!!.en().startsWith("Couldn't get ntpd from the apk feed. The router's clock is 7 d 1 h behind"))
        router.skewSec = -(TimeStore.CLOCK_CAUSE_SEC - 3600)
        assertEquals("The apk feed doesn't offer ntpd — is the router online, and is the package list fresh?", loaded().planNtpdInstall().problem?.en())
        // 41 s behind is no reason a feed fails: the package manager's own reading stands.
        router.skewSec = -41
        assertEquals("The apk feed doesn't offer ntpd — is the router online, and is the package list fresh?", loaded().planNtpdInstall().problem?.en())
        // A plan that resolved has no problem to explain.
        router.feedLacksNtpd = false
        router.skewSec = -92 * 86_400L
        assertNull(loaded().planNtpdInstall().problem?.en())
    }

    /** opkg's "is up to date" is ntpd already there: no clock explains that, however far behind it is. */
    @Test
    fun `a plan that finds ntpd already there never blames the clock`() = runTest {
        router.noNtpd()
        router.skewSec = -92 * 86_400L
        router.ntpdPlanOutput = listOf(
            "pm" to "opkg",
            "plan" to "Package ntpd (4.2.8p18-3) installed in root is up to date.",
            "sizes" to "",
            "df" to "/dev/ubi0_3 111016 3948 102228 4% /overlay",
        ).joinToString("") { (name, body) -> "${Commands.SECTION} $name\n$body\n" }
        assertEquals("ntpd is already installed — it only needs to be started.", loaded().planNtpdInstall().problem?.en())
    }

    /** The install, an apply and Sync now never overlap: ntpd's package starts it as it lands. */
    @Test
    fun `nothing is applied while ntpd installs, and the screen stops reading`() = runTest {
        router.noNtpd()
        val s = loaded()
        router.hold = { it == Commands.NTPD_INSTALL }
        val install = async { s.installNtpd() }
        runCurrent()
        assertTrue(s.installing)
        assertTrue(s.refreshPaused)
        s.setNtpOn(false)
        assertFalse(s.apply())
        assertTrue(router.batches.isEmpty())
        assertEquals("Failed: wait for the change under way to finish.", s.installNtpd().text.en())
        // Refused before anything was sent: the journal keeps no entry for it.
        assertEquals(Outcome.Kind.NotSent, s.installNtpd().kind)
        router.release.complete(Unit)
        advanceUntilIdle()
        assertEquals("Installed — ntpd is running.", install.await().text.en())
        assertFalse(s.installing || s.refreshPaused)
    }

    /** Installed with NTP off: nothing starts, and the verdict says when it will. */
    @Test
    fun `ntpd installed with NTP off waits for the switch`() = runTest {
        router.noNtpd()
        router.uci.run(listOf("set system.ntp.enabled='0'"))
        val s = loaded()
        assertEquals("Installed — NTP is off, so ntpd starts once it is switched on.", s.installNtpd().text.en())
        assertFalse(router.iscRunning)
        // Switched on: ntpd is already in boot, so the restart alone starts it.
        s.setNtpOn(true)
        assertEquals("$ uci commit system && /etc/init.d/ntpd restart", s.commitLine())
        assertTrue(s.apply())
        assertTrue(router.iscRunning)
    }

    // ---- the clocks ----

    @Test
    fun `the router's clock is held against the middle of the round trip`() {
        val sections = mapOf("date" to "1796224266 2026-12-02T15:11:06 +0000 GMT")
        // The phone sent at :05.900 and heard back at :06.100; the router printed :06, so somewhere in :06.0–:06.999.
        val t = RouterTimes.parse(sections, 0, 1_796_224_265_900, 1_796_224_266_100)!!
        assertEquals(500L, t.skewMs)
        assertEquals(600L, t.skewErrorMs)
        assertEquals(ClockAgreement.Agree(2), t.agreement)
        assertNull(RouterTimes.parse(mapOf("date" to "garbage"), 0, 0, 0))
    }

    @Test
    fun `clocks agree within what one read can tell, and are off past it`() {
        assertEquals(ClockAgreement.Agree(1), ClockAgreement.of(0, 520))
        assertEquals(ClockAgreement.Agree(3), ClockAgreement.of(2_400, 500))
        assertEquals(ClockAgreement.Off(3), ClockAgreement.of(2_600, 500))
        assertEquals(ClockAgreement.Off(-41), ClockAgreement.of(-41_000, 520))
    }

    @Test
    fun `the pause sheet's read gives the same clock`() = runTest {
        val clock = RouterTimes.clock(session, clocks).getOrThrow()
        assertEquals(LocalDateTime.parse("2026-12-02T15:11:06"), clock.now)
        assertEquals("+0000", clock.offset)
        assertEquals("UTC", clock.zone)
        assertTrue(clock.fw4)
        assertEquals(1_796_224_266L, clock.epochSec)
        assertEquals(clocks.elapsed, clock.readAtMs)
        assertEquals(listOf(Commands.PAUSE_CLOCK), router.execs)
    }

    // ---- words ----

    @Test
    fun `spans read the way the screen says them`() {
        assertEquals("41 s", TimeText.span(41).en())
        assertEquals("41 s", TimeText.span(-41).en())
        assertEquals("3 min 12 s", TimeText.span(192).en())
        assertEquals("5 min", TimeText.span(300).en())
        assertEquals("5 h 30 min", TimeText.span(19_800).en())
        assertEquals("1 h", TimeText.span(3600).en())
        assertEquals("2 d 5 h", TimeText.span(190_800).en())
    }

    @Test
    fun `a server list reads as one line`() {
        assertEquals("0–3.openwrt.pool.ntp.org", TimeText.servers((0..3).map { "$it.openwrt.pool.ntp.org" }).en())
        assertEquals("time.cloudflare.com", TimeText.servers(listOf("time.cloudflare.com")).en())
        assertEquals("0.openwrt.pool.ntp.org +2 more", TimeText.servers(listOf("0.openwrt.pool.ntp.org", "2.openwrt.pool.ntp.org", "time.cloudflare.com")).en())
        assertEquals("no servers", TimeText.servers(emptyList()).en())
        // More digits than an Int holds, from a list set outside the app: a name, not a run, and no crash.
        assertEquals("12345678901.example +1 more", TimeText.servers(listOf("12345678901.example", "12345678902.example")).en())
    }
}

/** Carrying a pause's end from one zone into another so it ends at the same instant. */
class ZoneShiftTest {

    private fun at(text: String) = LocalDateTime.parse(text)
    private val utc = ZoneId.of("UTC")
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val london = ZoneId.of("Europe/London")

    @Test
    fun `UTC to IST moves every end by five and a half hours, either way it is worked out`() {
        assertEquals(at("2026-12-02T22:00:00"), ZoneShift.ByZone(utc, kolkata).carry(at("2026-12-02T16:30:00")))
        assertEquals(at("2026-12-03T05:00:00"), ZoneShift.ByZone(utc, kolkata).carry(at("2026-12-02T23:30:00")))
        assertEquals(at("2026-12-02T22:00:00"), ZoneShift.ByOffset(0, 19_800, OffsetSource.DRY_RUN).carry(at("2026-12-02T16:30:00")))
        assertEquals(at("2026-12-02T16:30:00"), ZoneShift.ByZone(kolkata, utc).carry(at("2026-12-02T22:00:00")))
    }

    /**
     * London moves to BST at 01:00 UTC on 28 March 2027. A pause set on the 25th to end on the
     * 29th: the tz database knows the end falls in summer time; the offsets of the 25th do not.
     */
    @Test
    fun `across a daylight-saving change only the tz database keeps the instant`() {
        val end = at("2027-03-29T12:00:00")
        assertEquals(at("2027-03-29T13:00:00"), ZoneShift.ByZone(utc, london).carry(end))
        assertEquals(at("2027-03-29T17:30:00"), ZoneShift.ByZone(london, kolkata).carry(at("2027-03-29T13:00:00")))
        assertEquals(at("2027-03-29T12:00:00"), ZoneShift.ByZone(london, utc).carry(at("2027-03-29T13:00:00")))
        // London's offset on the 25th is +0000: worked out with that, the end lands an hour early.
        assertEquals(at("2027-03-29T12:00:00"), ZoneShift.ByOffset(0, 0, OffsetSource.DRY_RUN).carry(end))
    }

    /** A wall time that is no instant, or two: java.time's reading, pinned. */
    @Test
    fun `an end in a skipped hour moves past the gap, one in a repeated hour takes its first pass`() {
        // 01:30 on 28 March 2027 does not happen in London; it is read as 02:30 BST, 01:30 UTC.
        assertEquals(at("2027-03-28T01:30:00"), ZoneShift.ByZone(london, utc).carry(at("2027-03-28T01:30:00")))
        // 01:30 on 25 October 2026 happens twice in London; the first, BST, is 00:30 UTC.
        assertEquals(at("2026-10-25T00:30:00"), ZoneShift.ByZone(london, utc).carry(at("2026-10-25T01:30:00")))
    }

    @Test
    fun `the screen says which way the ends were worked out`() {
        assertEquals("tz database, UTC → Asia/Kolkata", ZoneShift.ByZone(utc, kolkata).label.en())
        assertEquals("offsets now, +0000 → +0530 (the router's dry run)", ZoneShift.ByOffset(0, 19_800, OffsetSource.DRY_RUN).label.en())
    }
}

/** The Clients screen's expired-pause cleanup, which a zone change holds back. */
class PauseCleanupHoldTest {

    private class ClientsRouter(override val target: SshTarget) : SshConnection {
        val clears = mutableListOf<String>()
        override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
        override val isConnected = true
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
            if (command.startsWith("n=0;")) clears += command
            if (command != Commands.CLIENTS) return ExecResult("", "", 0)
            val s = Commands.SECTION
            // One pause whose end has passed by the router's clock.
            return ExecResult(
                "$s paused\nfirewall.wrtpulse_pause_aaaaaaaaaaaa.src_mac='aa:aa:aa:aa:aa:aa'\n" +
                    "firewall.wrtpulse_pause_aaaaaaaaaaaa.stop_date='2026-12-02T14:00:00'\n" +
                    "$s clock\n2026-12-02T15:11:06\n$s fw4\n/sbin/fw4\n",
                "", 0,
            )
        }
        override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = error("unused")
        override suspend fun ping(): Long = 1
        override fun stream(command: String): Flow<String> = emptyFlow()
        override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
        override fun close() {}
    }

    private fun inventory(router: ClientsRouter) = Inventory(
        RouterSession(
            router.target,
            object : SshClient {
                override suspend fun probeHostKey(target: SshTarget) = router.hostKey
                override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection = router
            },
            { SshAuth.Password(CharArray(0)) },
        )
    )

    @Test
    fun `expired pauses wait while the hold is on, and go once it is off`() = runTest {
        val router = ClientsRouter(SshTarget("192.168.1.1"))
        val inv = inventory(router)
        var held = true
        inv.holdPauseCleanup = { held }
        inv.tickOnce()
        assertTrue(router.clears.isEmpty())
        held = false
        inv.tickOnce()
        assertEquals(1, router.clears.size)
        assertTrue(router.clears.single().contains("firewall.wrtpulse_pause_aaaaaaaaaaaa.stop_date"))
    }
}

private fun List<UiText>.en(): List<String> = map { it.en() }

/** A [TimeOutcome] in English, to compare with what a test expects. */
private fun TimeOutcome.en(): Pair<Boolean, List<String>> = ok to lines.en()

private fun outcome(ok: Boolean, lines: List<String>): Pair<Boolean, List<String>> = ok to lines
