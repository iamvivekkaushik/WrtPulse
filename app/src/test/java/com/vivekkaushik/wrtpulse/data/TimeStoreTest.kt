package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.PosixTz
import com.vivekkaushik.wrtpulse.ops.TimeZones
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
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

    /** `system reload` writes /tmp/TZ; false is a router where it does not take. */
    var reloadTakes = true

    /** What a batch exits with and prints, whatever it did. */
    var batchExit = 0
    var batchOutput = ""

    /** A restarted or one-shot ntpd reaches its servers and steps the clock. */
    var serversAnswer = true
    var pauses = mapOf<String, String>()

    val execs = mutableListOf<String>()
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
        append("$s ntpinit\n")
        if (initPresent) append("present\n").append(if (bootEnabled) "enabled\n" else "")
        append("$s ntpd\n")
        if (running) {
            append("{\"sysntpd\":{\"instances\":{\"instance1\":{\"running\":true,\"pid\":2048,\"command\":[\"/usr/sbin/ntpd\",\"-n\",\"-N\"")
            peers.forEach { append(",\"-p\",\"$it\"") }
            append("]}}}}\n")
        } else append("{}\n")
        append("$s ntppids\n").append(((if (running) listOf(2051) else emptyList()) + (1..extraNtpds).map { 3000 + it }).joinToString(" ")).append('\n')
        append("$s paused\n")
        pauses.forEach { (mac, stop) ->
            val sec = "wrtpulse_pause_" + mac.replace(":", "")
            append("firewall.$sec.src_mac='$mac'\nfirewall.$sec.stop_date='$stop'\n")
        }
    }

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        execs += command
        return when {
            command == Commands.ROUTER_DATE -> ExecResult(dateLine(posix()) + "\n", "", 0)
            command == Commands.TIME_STATE -> ExecResult(state(), "", 0)
            command == Commands.PAUSE_CLOCK -> ExecResult(
                "${Commands.SECTION} date\n${dateLine(posix())}\n${Commands.SECTION} zone\n${opt("zonename").orEmpty()}\n" +
                    "${Commands.SECTION} fw4\n/sbin/fw4\n",
                "", 0,
            )
            command.startsWith("TZ='") -> ExecResult(dateLine(command.substringAfter("TZ='").substringBefore("' date")) + "\n", "", 0)
            command.startsWith("uci batch") -> batch(command)
            command == Commands.NTP_RESTART -> {
                val ntp = uci.sections.firstOrNull { it.id == "ntp" }
                running = ntp != null && ntp.options["enabled"] != "0" && ntp.lists["server"].orEmpty().isNotEmpty()
                if (serversAnswer) skewSec = 0
                ExecResult("", "", 0)
            }
            command.startsWith("ntpd -n -q") -> if (serversAnswer) {
                skewSec = 0
                ExecResult("", "", 0)
            } else ExecResult("", "ntpd: timed out waiting for 0.openwrt.pool.ntp.org", 142)
            else -> error("unexpected command: $command")
        }
    }

    private fun batch(command: String): ExecResult {
        val ops = command.substringAfter("<<'WRTPULSE_EOF'\n").substringBefore("WRTPULSE_EOF\n").lines().filter { it.isNotBlank() }
        uci.run(ops)
        val tail = command.substringAfterLast("WRTPULSE_EOF\n")
        if ("/etc/init.d/system reload" in tail && reloadTakes) {
            val zonename = opt("zonename")
            val timezone = opt("timezone") ?: "GMT0"
            tmpTz = timezone
            localtime = null
            if (zonename != null && zonename in zoneinfo) {
                localtime = "/usr/share/zoneinfo/$zonename"
                tmpTz = null
            }
        }
        if ("/etc/init.d/sysntpd enable" in tail) bootEnabled = true
        if ("/etc/init.d/sysntpd reload" in tail) {
            val ntp = uci.sections.firstOrNull { it.id == "ntp" }
            val servers = ntp?.lists?.get("server").orEmpty()
            running = ntp != null && ntp.options["enabled"] != "0" && servers.isNotEmpty()
            peers = servers
        }
        return ExecResult(batchOutput, "", batchExit)
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = error("unused")
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {}
}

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

    private suspend fun loaded(): TimeStore = TimeStore(session, clocks).apply { load() }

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
        assertEquals("Unsaved timezone", s.pendingLabel)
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
                zone = true, ntp = false, enableAtBoot = false,
            ) + READ,
            router.execs,
        )
        assertTrue(s.outcome!!.ok)
        assertEquals(listOf("Applied — the router reads 20:41 IST (+0530); /tmp/TZ holds IST-5:30."), s.outcome!!.lines)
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
        val lines = s.outcome!!.lines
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

    /** And a reload that did not take shows what the router printed beside the checks that failed. */
    @Test
    fun `what the router printed is shown when a check fails`() = runTest {
        router.reloadTakes = false
        router.batchOutput = "validation failed"
        val s = loaded()
        s.usePhoneZone()
        assertFalse(s.apply())
        assertEquals("The router said: validation failed", s.outcome!!.lines.last())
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
        assertEquals(listOf("Applied — the router reads 20:41 IST (+0530); /tmp/localtime → /usr/share/zoneinfo/Asia/Kolkata."), s.outcome!!.lines)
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

    // ---- what a new zone does to running pauses ----

    @Test
    fun `pauses that end in router-local time come sooner, and the shortest end at once`() = runTest {
        router.pauses = mapOf(
            "aa:aa:aa:aa:aa:aa" to "2026-12-02T16:11:06", // 1 h left
            "bb:bb:bb:bb:bb:bb" to "2026-12-02T21:11:06", // 6 h left
            "cc:cc:cc:cc:cc:cc" to "2026-12-02T14:00:00", // already over
        )
        val s = loaded()
        assertNull(s.pauseShift())
        s.usePhoneZone()
        assertEquals(PauseShift(count = 2, sooner = 19_800, endingAtOnce = 1), s.pauseShift())
    }

    // ---- NTP ----

    @Test
    fun `turning NTP off writes enabled 0, reloads sysntpd, and finds ntpd stopped`() = runTest {
        val s = loaded()
        s.setNtpOn(false)
        assertEquals(listOf("set system.ntp.enabled='0'"), s.ops())
        assertEquals("Unsaved NTP settings", s.pendingLabel)
        assertEquals("$ uci commit system && /etc/init.d/sysntpd reload", s.commitLine())
        s.setNtpOn(true)
        assertEquals(0, s.pendingCount)
        s.setNtpOn(false)
        assertTrue(s.apply())
        assertFalse(router.running)
        assertEquals(listOf("NTP is off — ntpd stopped."), s.outcome!!.lines)
    }

    @Test
    fun `servers are gated, then written back as a whole list`() = runTest {
        val s = loaded()
        assertNotNull(s.serverProblem("-x"))
        assertNotNull(s.serverProblem("a b"))
        assertNotNull(s.serverProblem("pool.ntp.org;reboot"))
        assertEquals("0.OpenWrt.pool.ntp.org is on the list already.", s.addServer("0.OpenWrt.pool.ntp.org"))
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
        assertEquals(listOf("NTP is on — ntpd running with 5 servers."), s.outcome!!.lines)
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
            listOf("set system.ntp=timeserver", "set system.ntp.enabled='1'") +
                (0..3).map { "add_list system.ntp.server='$it.openwrt.pool.ntp.org'" },
            s.ops(),
        )
        assertTrue(s.applyScript().endsWith("uci commit system && { /etc/init.d/sysntpd enable; /etc/init.d/sysntpd reload; }"))
        assertTrue(s.apply())
        assertTrue(router.running && router.bootEnabled)
    }

    // ---- sync now ----

    @Test
    fun `sync now restarts the running sysntpd and the re-read finds the clock right`() = runTest {
        router.skewSec = -41
        val s = loaded()
        assertEquals(ClockAgreement.Off(-41), s.time!!.agreement)
        assertEquals(Commands.NTP_RESTART, s.syncCommand)
        s.syncNow()
        assertEquals(READ + Commands.NTP_RESTART + READ, router.execs)
        assertEquals(
            TimeOutcome(true, listOf("The router's clock is within 1 s of this phone's. It was 41 s behind this phone's.")),
            s.syncOutcome,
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
            TimeOutcome(false, listOf("sysntpd restarted, but the router's clock is still 41 s behind this phone's. Its time servers may not be answering.")),
            s.syncOutcome,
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
        assertEquals("The router's clock is within 1 s of this phone's. It was 5 min ahead of this phone's.", s.syncOutcome!!.lines.single())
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
            s.syncOutcome!!.lines.single(),
        )
    }

    /** A second clock-setter beside one already there is what the choice of command avoids. */
    @Test
    fun `sync now will not start an ntpd beside another`() = runTest {
        router.running = false
        router.extraNtpds = 1
        val s = loaded()
        assertNull(s.syncCommand)
        assertEquals("Another ntpd is already running; a second would fight it over the clock.", s.syncBlocked)
        s.syncNow()
        assertEquals(READ, router.execs)
    }

    @Test
    fun `sync now is blocked without ntpd or servers`() = runTest {
        router.running = false
        router.initPresent = false
        assertEquals("This router's busybox has no ntpd.", loaded().syncBlocked)
        router.initPresent = true
        router.uci.run(listOf("delete system.ntp.server"))
        assertEquals("No time servers are set.", loaded().syncBlocked)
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
        assertEquals("41 s", TimeText.span(41))
        assertEquals("41 s", TimeText.span(-41))
        assertEquals("3 min 12 s", TimeText.span(192))
        assertEquals("5 min", TimeText.span(300))
        assertEquals("5 h 30 min", TimeText.span(19_800))
        assertEquals("1 h", TimeText.span(3600))
        assertEquals("2 d 5 h", TimeText.span(190_800))
    }

    @Test
    fun `a server list reads as one line`() {
        assertEquals("0–3.openwrt.pool.ntp.org", TimeText.servers((0..3).map { "$it.openwrt.pool.ntp.org" }))
        assertEquals("time.cloudflare.com", TimeText.servers(listOf("time.cloudflare.com")))
        assertEquals("0.openwrt.pool.ntp.org +2 more", TimeText.servers(listOf("0.openwrt.pool.ntp.org", "2.openwrt.pool.ntp.org", "time.cloudflare.com")))
        assertEquals("no servers", TimeText.servers(emptyList()))
    }
}
