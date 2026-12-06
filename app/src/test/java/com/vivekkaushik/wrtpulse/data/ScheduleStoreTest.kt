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
import com.vivekkaushik.wrtpulse.ops.SchedWindow
import com.vivekkaushik.wrtpulse.ops.Schedules
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

private const val KIDS = "aa:5c:1e:88:04:2b"
private const val SWITCH = "98:b6:e9:3f:12:d0"

private val SCHOOL_NIGHTS = SchedWindow(1, "School nights", setOf("Sun", "Mon", "Tue", "Wed", "Thu"), "21:00", "07:00")
private val WEEKEND = SchedWindow(2, "Weekend", setOf("Fri", "Sat"), "23:00", "08:00")
private val WEEKNIGHTS = SchedWindow(1, "Bedtime", setOf("Mon", "Tue", "Wed", "Thu", "Fri"), "21:00", "07:00")

/** [windows] of [mac] as the sections a batch leaves in uci. */
private fun sectionsOf(mac: String, windows: List<SchedWindow>): List<FakeUci.Section> = windows.flatMap { w ->
    Schedules.rules(mac, w).map { r -> FakeUci.Section(r.section, "rule", r.section, Schedules.options(mac, w, r).toMap()) }
}

/** A router with the stock ping rule, a pause on the switch, and [schedule] for the kids' tablet. */
private fun firewallWith(
    schedule: List<SchedWindow> = emptyList(),
    extra: List<FakeUci.Section> = emptyList(),
    defaults: Map<String, String> = emptyMap(),
) = listOf(
    FakeUci.Section("defaults", "defaults", options = mapOf("input" to "REJECT", "output" to "ACCEPT", "forward" to "REJECT") + defaults),
    FakeUci.Section("lanZone", "zone", options = mapOf("name" to "lan", "network" to "lan", "input" to "ACCEPT", "output" to "ACCEPT", "forward" to "ACCEPT")),
    FakeUci.Section("wanZone", "zone", options = mapOf("name" to "wan", "network" to "wan", "input" to "REJECT", "output" to "ACCEPT", "forward" to "REJECT", "masq" to "1")),
    FakeUci.Section("ping", "rule", options = mapOf("name" to "Allow-Ping", "src" to "wan", "proto" to "icmp", "target" to "ACCEPT")),
    FakeUci.Section(
        "wrtpulse_pause_98b6e93f12d0", "rule", "wrtpulse_pause_98b6e93f12d0",
        mapOf("name" to "wrtpulse-pause-$SWITCH", "src" to "*", "dest" to "wan", "src_mac" to SWITCH, "proto" to "all", "target" to "REJECT", "stop_date" to "2026-12-07T23:00:00"),
    ),
    FakeUci.Section("ha", "redirect", options = mapOf("name" to "Home Assistant", "src" to "wan", "src_dport" to "8123", "dest" to "lan", "dest_ip" to "192.168.1.10", "proto" to "tcp", "target" to "DNAT")),
) + sectionsOf(KIDS, schedule) + extra

/**
 * The firewall as far as a schedule goes. uci takes a batch as `uci batch` would; the checked
 * Apply runs fw4's dry run first (which can be made to refuse), keeps the copy the watcher
 * would restore, commits and reloads. Reloading is fw4 rendering every enabled schedule rule
 * into the live ruleset the way nft prints it back — with hours in nft's form and day sets in
 * its order — unless told to skip a rule, or to drop its day match. Every command is recorded.
 *
 * Each Apply copies the file and arms the watcher. Given a clock ([now], the test's virtual time),
 * the watcher wakes [FirewallStore.ROLLBACK_SECONDS] after it was armed, on the next command the
 * router gets: unless something claimed `confirm` first, it claims it and puts the copy back.
 * Without a clock it fires only when told ([watcherFires]).
 */
private class FirewallRouter(override val target: SshTarget, sections: List<FakeUci.Section>) : SshConnection {
    val execs = mutableListOf<String>()
    var uci = FakeUci("firewall", sections)

    /** The copy the last Apply kept, which the watcher and the rollback put back. */
    private var before: FakeUci? = null
    var live: String = ""
    var clock = "2026-12-07T20:41:00"
    var checkFails = false

    /** Tokens fw4 leaves out of the ruleset, as it does with a section it skips. */
    var skip = setOf<String>()

    /** Runs first on each command (once it is recorded): it may hold it, throw, or answer for the router. */
    var intercept: (suspend (String) -> ExecResult?)? = null

    /** The clock the watcher sleeps on, in ms; null leaves it asleep until [watcherFires]. */
    var now: (() -> Long)? = null

    /** Commands the router runs whose answer never reaches the phone: the link drops just after. */
    var lostAnswers = setOf<String>()

    /** When the last Apply armed the watcher; null once `confirm` is claimed. */
    private var armedAt: Long? = null

    /** Whether `confirm` is there: what a schedule's confirm and the waking watcher compete for. */
    private var claimed = false

    init {
        reload()
    }

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        // The watcher wakes on its own once its time has come, whatever the phone is doing.
        val t = now?.invoke()
        val armed = armedAt
        if (t != null && armed != null && t >= armed + FirewallStore.ROLLBACK_SECONDS * 1_000L) watcherFires()
        intercept?.invoke(command)?.let { return it }
        val answer = answer(command)
        if (command in lostAnswers) throw SshException.Timeout("the answer")
        return answer
    }

    private fun answer(command: String): ExecResult = when {
        command.startsWith(Commands.FIREWALL_STATE) -> ExecResult(state(), "", 0)
        // The checked Apply: batch, dry run, copy, watcher, commit and reload.
        command.startsWith("uci batch <<'WRTPULSE_EOF'\n") ->
            if (checkFails) {
                ExecResult("", "Error: Could not process rule: No such file or directory\nfw4 check refused it, so nothing was committed", 1)
            } else commit(command)
        command.startsWith("mkdir -p ${Commands.FIREWALL_ROLLBACK_DIR} && cp") -> commit(command)
        command == Commands.SCHED_READBACK ->
            ExecResult("${Commands.SECTION} clock\n$clock\n${Commands.SECTION} live\n$live\n", "", 0)
        command == Commands.FIREWALL_CONFIRM -> {
            disarm()
            ExecResult("confirmed\n", "", 0)
        }
        // Made only if it is not there yet: once the watcher has woken, no `confirmed`.
        command == Commands.SCHED_CONFIRM -> if (claimed) ExecResult("", "", 1) else {
            disarm()
            ExecResult("confirmed\n", "", 0)
        }
        command == Commands.FIREWALL_ROLLBACK_NOW -> {
            disarm()
            before?.let { uci = it }
            reload()
            ExecResult("rolled-back\n", "", 0)
        }
        command == Commands.FIREWALL_LAST -> ExecResult(takeLast(), "", 0)
        command.contains("> /proc/net/nf_conntrack") -> ExecResult("", "", 0)
        else -> ExecResult("", "unexpected: $command", 127)
    }

    private fun commit(command: String): ExecResult {
        val ops = command.substringAfter("<<'WRTPULSE_EOF'\n").substringBefore("\nWRTPULSE_EOF").lines()
        before = FakeUci("firewall", uci.sections)
        uci.run(ops)
        reload()
        // `rm -f confirm`, and the watcher armed.
        claimed = false
        armedAt = now?.invoke()
        return ExecResult("applied\n", "", 0)
    }

    private fun disarm() {
        claimed = true
        armedAt = null
    }

    /** What the watcher left in `last`; read once, as `FIREWALL_LAST` removes it. */
    private var last = ""

    private fun takeLast(): String = last.also { last = "" }

    /** Nobody confirmed the last apply: the watcher claims `confirm`, puts the old file back, reloads and says so. */
    fun watcherFires() {
        disarm()
        before?.let { uci = it }
        reload()
        last = "rolled-back"
    }

    /** fw4 reload: every enabled schedule rule into the ruleset, as nft lists it. */
    private fun reload() {
        live = uci.sections.filter { it.type == "rule" && Schedules.parseSection(it.id) != null }.mapNotNull { s ->
            val o = s.options
            if (o["enabled"] == "0") return@mapNotNull null
            val name = o["name"].orEmpty()
            val token = name.substringBefore(' ')
            if (token in skip) return@mapNotNull null
            val days = o["weekdays"].orEmpty().split(' ').mapNotNull { Schedules.day(it) }.toSet()
            // nft prints a set of days by value, Sunday first; one day bare.
            val names = listOf("Sun" to "Sunday", "Mon" to "Monday", "Tue" to "Tuesday", "Wed" to "Wednesday", "Thu" to "Thursday", "Fri" to "Friday", "Sat" to "Saturday")
                .filter { it.first in days }.map { "\"${it.second}\"" }
            // No weekdays: fw4 writes no day match at all.
            val day = when (names.size) {
                0 -> ""
                1 -> "meta day ${names.single()} "
                else -> "meta day ${names.joinToString(", ", "{ ", " }")} "
            }
            "\t\tether saddr ${o["src_mac"]} meta hour \"${nft(o.getValue("start_time"))}\"-\"${nft(o.getValue("stop_time"))}\" " +
                "${day}counter packets 0 bytes 0 jump reject_to_wan comment \"!fw4: $name\""
        }.joinToString("\n")
    }

    /** An hour as nft prints it: ASCII digits, the seconds only when they are not 0. */
    private fun nft(t: String): String {
        val s = Schedules.seconds(t)!!
        return if (s % 60 == 0) "%02d:%02d".format(Locale.ROOT, s / 3600, s % 3600 / 60)
        else "%02d:%02d:%02d".format(Locale.ROOT, s / 3600, s % 3600 / 60, s % 60)
    }

    fun state(): String = listOf(
        "${Commands.SECTION} firewall", uci.show(),
        "${Commands.SECTION} service", "{}",
        "${Commands.SECTION} engine", "fw4",
        "${Commands.SECTION} active", "active",
        "${Commands.SECTION} listen", "0.0.0.0:22",
        "${Commands.SECTION} last", takeLast(),
    ).joinToString("\n")

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = ExecResult("", "", 0)
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {
        isConnected = false
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home")

    private fun setup(
        schedule: List<SchedWindow> = emptyList(),
        extra: List<FakeUci.Section> = emptyList(),
        defaults: Map<String, String> = emptyMap(),
        journal: ListSink? = null,
    ): Pair<FirewallStore, FirewallRouter> {
        val router = FirewallRouter(target, firewallWith(schedule, extra, defaults))
        val session = RouterSession(
            target,
            object : SshClient {
                override suspend fun probeHostKey(target: SshTarget) = router.hostKey
                override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection = router
            },
            credentials = { SshAuth.Password("x".toCharArray()) },
            maxAttempts = 1,
        )
        journal?.let { session.journal = testJournal(it) }
        val store = FirewallStore(session)
        store.ingest(Parsers.sections(router.state()))
        store.clientName = { mac -> if (mac == KIDS) "kids-tablet" else null }
        return store to router
    }

    private val FirewallRouter.applies get() = execs.filter { it.startsWith("uci batch") || it.startsWith("mkdir -p") }

    // ---- reading ----

    @Test
    fun `the firewall read gives each client's windows, and pauses are not among them`() {
        val (s, _) = setup(listOf(SCHOOL_NIGHTS, WEEKEND))
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.savedSchedule(KIDS))
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.schedule("AA:5C:1E:88:04:2B"))
        assertEquals(emptyList<SchedWindow>(), s.savedSchedule(SWITCH))
        assertEquals(0, s.pendingCount)
    }

    // ---- staging ----

    @Test
    fun `a Mon to Fri 21 to 07 window is staged as its two rules and nothing else`() {
        val (s, router) = setup()
        s.stageSchedule(KIDS, listOf(WEEKNIGHTS))
        val a = "firewall.wrtpulse_sched_aa5c1e88042b_1a"
        val b = "firewall.wrtpulse_sched_aa5c1e88042b_1b"
        assertEquals(
            listOf(
                "set $a=rule",
                "set $a.name='wrtpulse-sched-$KIDS-1a Bedtime'",
                "set $a.src='*'",
                "set $a.dest='wan'",
                "set $a.src_mac='$KIDS'",
                "set $a.proto='all'",
                "set $a.target='REJECT'",
                "set $a.weekdays='Mon Tue Wed Thu Fri'",
                "set $a.start_time='21:00'",
                "set $a.stop_time='23:59:59'",
                "set $a.enabled='1'",
                "set $b=rule",
                "set $b.name='wrtpulse-sched-$KIDS-1b Bedtime'",
                "set $b.src='*'",
                "set $b.dest='wan'",
                "set $b.src_mac='$KIDS'",
                "set $b.proto='all'",
                "set $b.target='REJECT'",
                "set $b.weekdays='Tue Wed Thu Fri Sat'",
                "set $b.start_time='00:00'",
                "set $b.stop_time='07:00'",
                "set $b.enabled='1'",
            ),
            s.ops(),
        )
        assertEquals(2, s.pendingCount)
        assertEquals(2, s.schedulePending(KIDS))
        assertTrue(s.checksSchedules)
        assertEquals("+ $a=rule" to true, s.diffLines().first())
        // Run as uci would: the window reads back, and the pause and everything else are as they were.
        val uci = FakeUci("firewall", router.uci.sections).run(s.ops())
        assertEquals(listOf(WEEKNIGHTS), Parsers.schedules(Parsers.uciShow(uci.show())).getValue(KIDS).windows)
        assertEquals(emptySet<String>(), uci.deleted)
        assertEquals(router.uci.options("wrtpulse_pause_98b6e93f12d0"), uci.options("wrtpulse_pause_98b6e93f12d0"))
    }

    @Test
    fun `switching a window off flips enabled on its own two rules and nothing else`() {
        val (s, _) = setup(listOf(SCHOOL_NIGHTS, WEEKEND))
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND.copy(enabled = false)))
        assertEquals(
            listOf(
                "set firewall.wrtpulse_sched_aa5c1e88042b_2a.enabled='0'",
                "set firewall.wrtpulse_sched_aa5c1e88042b_2b.enabled='0'",
            ),
            s.ops(),
        )
        assertEquals(
            listOf(
                "- firewall.wrtpulse_sched_aa5c1e88042b_2a.enabled='1'" to false,
                "+ firewall.wrtpulse_sched_aa5c1e88042b_2a.enabled='0'" to true,
                "- firewall.wrtpulse_sched_aa5c1e88042b_2b.enabled='1'" to false,
                "+ firewall.wrtpulse_sched_aa5c1e88042b_2b.enabled='0'" to true,
            ),
            s.diffLines(),
        )
        assertEquals(2, s.schedulePending(KIDS))
        // Back on is no change at all.
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertEquals(0, s.pendingCount)
        assertTrue(s.scheduleDrafts.isEmpty())
    }

    @Test
    fun `deleting a window takes only its sections`() {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS, WEEKEND))
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS))
        assertEquals(listOf("delete firewall.wrtpulse_sched_aa5c1e88042b_2a", "delete firewall.wrtpulse_sched_aa5c1e88042b_2b"), s.ops())
        val uci = FakeUci("firewall", router.uci.sections).run(s.ops())
        assertEquals(setOf("wrtpulse_sched_aa5c1e88042b_2a", "wrtpulse_sched_aa5c1e88042b_2b"), uci.deleted)
    }

    @Test
    fun `changing a window's time rewrites only its rules, and the other window is untouched`() {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS, WEEKEND))
        val earlier = SCHOOL_NIGHTS.copy(to = "06:30")
        s.stageSchedule(KIDS, listOf(earlier, WEEKEND))
        val ops = s.ops()
        assertEquals(listOf("delete firewall.wrtpulse_sched_aa5c1e88042b_1a", "delete firewall.wrtpulse_sched_aa5c1e88042b_1b"), ops.take(2))
        assertTrue(ops.none { "_2a" in it || "_2b" in it || "pause" in it })
        assertEquals(2, s.schedulePending(KIDS))
        val uci = FakeUci("firewall", router.uci.sections).run(ops)
        assertEquals(listOf(earlier, WEEKEND), Parsers.schedules(Parsers.uciShow(uci.show())).getValue(KIDS).windows)
        assertEquals(router.uci.options("wrtpulse_sched_aa5c1e88042b_2a"), uci.options("wrtpulse_sched_aa5c1e88042b_2a"))
    }

    @Test
    fun `a window brought back within one day loses its morning rule, and one ending at midnight has none`() {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS.copy(from = "19:00", to = "20:30")))
        val uci = FakeUci("firewall", router.uci.sections).run(s.ops())
        assertTrue("wrtpulse_sched_aa5c1e88042b_1b" in uci.deleted)
        assertNull(uci.options("wrtpulse_sched_aa5c1e88042b_1b"))
        assertEquals("20:30", uci.options("wrtpulse_sched_aa5c1e88042b_1a")!!["stop_time"])
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS.copy(to = "00:00")))
        val midnight = FakeUci("firewall", router.uci.sections).run(s.ops())
        assertNull(midnight.options("wrtpulse_sched_aa5c1e88042b_1b"))
        assertEquals("23:59:59", midnight.options("wrtpulse_sched_aa5c1e88042b_1a")!!["stop_time"])
    }

    @Test
    fun `a staged schedule owns the rules of the windows it changes, and a Firewall Rules edit of one is left out`() {
        val (s, _) = setup(listOf(SCHOOL_NIGHTS, WEEKEND))
        s.toggleRule("wrtpulse_sched_aa5c1e88042b_1a")
        s.deleteSection("wrtpulse_sched_aa5c1e88042b_2b")
        assertEquals(2, s.pendingCount)
        // The schedule switches Weekend off: its rules are the schedule's. School nights it leaves
        // alone, so the Rules tab's switch of its evening goes out with the batch.
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND.copy(enabled = false)))
        assertEquals(
            listOf(
                "set firewall.wrtpulse_sched_aa5c1e88042b_1a.enabled='0'",
                "set firewall.wrtpulse_sched_aa5c1e88042b_2a.enabled='0'",
                "set firewall.wrtpulse_sched_aa5c1e88042b_2b.enabled='0'",
            ),
            s.ops(),
        )
        assertEquals(3, s.pendingCount)
        // The review names the edit it leaves out.
        val leftOut = s.warnings().en().last()
        assertTrue(leftOut, leftOut.startsWith("Left out of this batch, and dropped by Apply: what Firewall › Rules staged for wrtpulse_sched_aa5c1e88042b_2b."))
        // Unstaged, the Rules tab's edits are back.
        s.revertSchedule(KIDS)
        assertEquals(listOf("set firewall.wrtpulse_sched_aa5c1e88042b_1a.enabled='0'", "delete firewall.wrtpulse_sched_aa5c1e88042b_2b"), s.ops())
        assertTrue(s.warnings().en().none { it.startsWith("Left out") })
    }

    @Test
    fun `a stray half is swept with its window, and a new window takes a number nothing has`() {
        val stray = FakeUci.Section("wrtpulse_sched_aa5c1e88042b_3b", "rule", "wrtpulse_sched_aa5c1e88042b_3b", mapOf("src_mac" to "98:b6:e9:3f:12:d0", "start_time" to "00:00", "stop_time" to "01:00"))
        val (s, _) = setup(listOf(SCHOOL_NIGHTS), listOf(stray))
        // The stray names another MAC, so it is not one of this client's windows…
        assertEquals(listOf(SCHOOL_NIGHTS), s.savedSchedule(KIDS))
        // …and its number is not reused.
        assertEquals(4, s.nextWindowNumber(KIDS))
        // A window put down at that number anyway sweeps it.
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND.copy(n = 3)))
        assertEquals("delete firewall.wrtpulse_sched_aa5c1e88042b_3b", s.ops().first())
    }

    @Test
    fun `two clients' schedules stage side by side and keep clear of the pause`() {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        s.stageSchedule(SWITCH, listOf(WEEKNIGHTS))
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertEquals(4, s.pendingCount)
        val uci = FakeUci("firewall", router.uci.sections).run(s.ops())
        val read = Parsers.schedules(Parsers.uciShow(uci.show()))
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), read.getValue(KIDS).windows)
        assertEquals(listOf(WEEKNIGHTS), read.getValue(SWITCH).windows)
        assertEquals(router.uci.options("wrtpulse_pause_98b6e93f12d0"), uci.options("wrtpulse_pause_98b6e93f12d0"))
        assertEquals(Parsers.pauses(router.uci.show()), Parsers.pauses(uci.show()))
    }

    @Test
    fun `revertSchedule drops only that client's schedule, revert drops everything`() {
        val (s, _) = setup(listOf(SCHOOL_NIGHTS))
        s.toggleForward("@redirect[0]")
        s.stageSchedule(KIDS, emptyList())
        assertEquals(3, s.pendingCount)
        s.revertSchedule(KIDS)
        assertEquals(listOf("set firewall.@redirect[0].enabled='0'"), s.ops())
        s.stageSchedule(KIDS, emptyList())
        s.revert()
        assertEquals(0, s.pendingCount)
        assertTrue(s.scheduleDrafts.isEmpty())
    }

    @Test
    fun `a window that cannot be written stops the batch before anything runs`() = runTest {
        val (s, router) = setup()
        s.stageSchedule(KIDS, listOf(WEEKNIGHTS.copy(to = "21:00")))
        assertEquals(listOf("kids-tablet · Bedtime: From and to are the same time."), s.problems().en())
        assertFalse(s.apply())
        assertTrue(router.execs.isEmpty())
    }

    @Test
    fun `the review says an open connection outlives a window starting, and names offloading only when it is on`() {
        val (plain, _) = setup()
        assertTrue(plain.warnings().en().isEmpty())
        plain.stageSchedule(KIDS, listOf(WEEKNIGHTS))
        val note = plain.warnings().en().single()
        assertTrue(note, note.startsWith("A window does not cut a connection already open when it starts"))
        assertFalse(note, note.contains("offloaded"))
        // The hardware switch alone builds no flow table in fw4: nothing is offloaded.
        val (hwOnly, _) = setup(defaults = mapOf("flow_offloading_hw" to "1"))
        hwOnly.stageSchedule(KIDS, listOf(WEEKNIGHTS))
        assertFalse(hwOnly.warnings().en().single().contains("offloaded"))
        val (offload, _) = setup(defaults = mapOf("flow_offloading" to "1", "flow_offloading_hw" to "1"))
        offload.stageSchedule(KIDS, listOf(WEEKNIGHTS))
        assertTrue(offload.warnings().en().single().contains("offloaded flows skip the rules altogether"))
    }

    @Test
    fun `the review says when a client's windows changed on the router after its schedule was staged`() {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        val earlier = SCHOOL_NIGHTS.copy(to = "06:30")
        s.stageSchedule(KIDS, listOf(earlier))
        s.stageSchedule(KIDS, listOf(earlier.copy(label = "Bedtime")))
        assertTrue(s.warnings().en().none { "changed after this schedule was staged" in it })
        // Window 2 is added on the router, and the firewall is read again: Apply would delete it.
        router.uci = FakeUci("firewall", firewallWith(listOf(SCHOOL_NIGHTS, WEEKEND)))
        s.ingest(Parsers.sections(router.state()))
        assertEquals(
            "kids-tablet's windows on the router changed after this schedule was staged. Apply writes the staged list " +
                "as it stands, so a window added or changed there since is removed or rewritten.",
            s.warnings().en().last(),
        )
        // Started again from what the router holds, there is nothing to say.
        s.revertSchedule(KIDS)
        s.stageSchedule(KIDS, listOf(earlier, WEEKEND))
        assertTrue(s.warnings().en().none { "changed after this schedule was staged" in it })
    }

    // ---- Apply ----

    @Test
    fun `Apply runs fw4's dry run, reads the live ruleset back, then confirms`() = runTest {
        val (s, router) = setup()
        val kept = mutableListOf<Boolean>()
        s.afterApply = { kept += it }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        val script = Commands.firewallApply(s.ops(), FirewallStore.ROLLBACK_SECONDS, check = true)
        assertTrue(s.apply())
        assertEquals(script, router.execs[0])
        assertTrue(router.execs[1].startsWith(Commands.FIREWALL_STATE))
        assertEquals(listOf(Commands.SCHED_READBACK, Commands.SCHED_CONFIRM), router.execs.drop(2))
        assertEquals(listOf(true), kept)
        assertTrue(s.scheduleDrafts.isEmpty())
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.savedSchedule(KIDS))
        assertEquals(
            listOf("Applied, and read back: fw4 has loaded 4 rules for kids-tablet (School nights, Weekend)."),
            s.scheduleOutcome!!.lines.en(),
        )
        assertTrue(s.scheduleOutcome!!.ok)
    }

    @Test
    fun `a device in a window as Apply lands loses its open connections, after the confirm`() = runTest {
        val (s, router) = setup()
        // Monday 22:30: inside the weeknight window.
        router.clock = "2026-12-07T22:30:00"
        s.stageSchedule(KIDS, listOf(WEEKNIGHTS))
        assertTrue(s.apply())
        assertEquals(Commands.SCHED_CONFIRM, router.execs[router.execs.size - 2])
        assertEquals(Commands.dropConnections(KIDS), router.execs.last())
        assertTrue(s.scheduleOutcome!!.lines.en().last().contains("open connections were dropped"))
    }

    @Test
    fun `turning a schedule off drops nothing, and its rules are expected gone from the live ruleset`() = runTest {
        val (s, router) = setup(listOf(WEEKNIGHTS))
        router.clock = "2026-12-07T22:30:00"
        s.stageSchedule(KIDS, listOf(WEEKNIGHTS.copy(enabled = false)))
        assertTrue(s.apply())
        assertEquals(Commands.SCHED_CONFIRM, router.execs.last())
        assertEquals("", router.live)
        assertEquals(
            listOf("Applied. Every window of kids-tablet's is off; uci keeps them, and fw4 has none loaded."),
            s.scheduleOutcome!!.lines.en(),
        )
    }

    @Test
    fun `a rule fw4 did not load puts the old firewall back at once, and keeps the draft`() = runTest {
        val sink = ListSink()
        val (s, router) = setup(listOf(SCHOOL_NIGHTS), journal = sink)
        val kept = mutableListOf<Boolean>()
        s.afterApply = { kept += it }
        val before = router.uci.show()
        router.skip = setOf("wrtpulse-sched-$KIDS-2b")
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertFalse(s.apply())
        assertTrue(Commands.FIREWALL_ROLLBACK_NOW in router.execs)
        assertFalse(Commands.SCHED_CONFIRM in router.execs)
        assertEquals(before, router.uci.show())
        assertEquals(listOf(false), kept)
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.schedule(KIDS))
        assertEquals(listOf(SCHOOL_NIGHTS), s.savedSchedule(KIDS))
        val outcome = s.scheduleOutcome!!
        assertFalse(outcome.ok)
        assertEquals(
            listOf(
                "kids-tablet · Weekend (the morning after): fw4 loaded no rule for it (wrtpulse-sched-$KIDS-2b).",
                "The router put the old firewall back, so nothing changed.",
            ),
            outcome.lines.en(),
        )
        assertEquals(outcome.lines.first(), s.error)
        assertEquals(JournalResult.RolledBack, sink.entries.single().result)
    }

    @Test
    fun `a dry run that fails changes nothing and reads nothing back`() = runTest {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        router.checkFails = true
        val before = router.uci.show()
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertFalse(s.apply())
        assertEquals(1, router.execs.size)
        assertTrue(router.execs.single().contains("fw4 check"))
        assertEquals(before, router.uci.show())
        assertEquals("fw4 check refused it, so nothing was committed", s.error?.en())
        assertTrue(s.scheduleOutcome!!.lines.en().first().startsWith("Error: Could not process rule"))
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.schedule(KIDS))
    }

    @Test
    fun `a batch without a schedule is applied as before, with no dry run and no read-back`() = runTest {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        s.toggleForward("@redirect[0]")
        assertFalse(s.checksSchedules)
        assertTrue(s.apply())
        assertEquals(Commands.firewallApply(listOf("set firewall.@redirect[0].enabled='0'"), FirewallStore.ROLLBACK_SECONDS), router.applies.single())
        assertFalse(Commands.SCHED_READBACK in router.execs)
        assertNull(s.scheduleOutcome)
    }

    @Test
    fun `Apply reads back clean on a phone whose language has its own digits`() = runTest {
        val phone = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("fa-IR"))
            val (s, router) = setup()
            s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS))
            val applied = s.apply()
            assertTrue(s.scheduleOutcome?.lines?.en().toString(), applied)
            assertFalse(Commands.FIREWALL_ROLLBACK_NOW in router.execs)
            assertEquals(listOf(SCHOOL_NIGHTS), s.savedSchedule(KIDS))
            assertEquals(0, s.pendingCount)
        } finally {
            Locale.setDefault(phone)
        }
    }

    @Test
    fun `Apply runs on to the confirm when the screen that started it goes away`() = runTest {
        val (s, router) = setup()
        // The router answers the read-back only once the editor has gone.
        val gate = CompletableDeferred<Unit>()
        router.intercept = { command -> if (command == Commands.SCHED_READBACK) gate.await(); null }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS))
        // The editor's scope: a tap on another tab disposes the screen, which cancels it.
        val editor = launch { s.apply() }
        runCurrent()
        assertTrue(s.applying)
        editor.cancel()
        gate.complete(Unit)
        editor.join()
        assertTrue(Commands.SCHED_CONFIRM in router.execs)
        assertFalse(Commands.FIREWALL_ROLLBACK_NOW in router.execs)
        assertFalse(s.applying)
        assertTrue(s.scheduleOutcome!!.ok)
        assertTrue(s.scheduleDrafts.isEmpty())
        assertEquals(listOf(SCHOOL_NIGHTS), s.savedSchedule(KIDS))
    }

    // ---- Apply, when the router or the link does something else ----

    @Test
    fun `a window shaped elsewhere is not held to the app's shape when another window is applied`() = runTest {
        val a = "wrtpulse_sched_aa5c1e88042b_1a"
        val b = "wrtpulse_sched_aa5c1e88042b_1b"
        val written = sectionsOf(KIDS, listOf(SCHOOL_NIGHTS))
        fun shaped(change: (FakeUci.Section) -> FakeUci.Section?) = written.mapNotNull(change)
        val shapes = mapOf(
            "its morning switched off in Firewall › Rules" to shaped { if (it.id == b) it.copy(options = it.options + ("enabled" to "0")) else it },
            "renamed in LuCI" to shaped { it.copy(options = it.options + ("name" to "Homework")) },
            "a morning left without its evening" to shaped { if (it.id == a) null else it },
            "no weekdays" to shaped { if (it.id == b) null else it.copy(options = it.options - "weekdays" + ("stop_time" to "23:30")) },
            "one rule from 21:00 to 07:00" to shaped { if (it.id == b) null else it.copy(options = it.options + ("stop_time" to "07:00")) },
        )
        shapes.forEach { (shape, sections) ->
            val (s, router) = setup(extra = sections)
            val windows = s.savedSchedule(KIDS)
            assertEquals(shape, 1, windows.size)
            s.stageSchedule(KIDS, windows + WEEKEND)
            val applied = s.apply()
            assertTrue("$shape: ${s.scheduleOutcome?.lines}", applied)
            assertFalse(shape, Commands.FIREWALL_ROLLBACK_NOW in router.execs)
            assertEquals(shape, windows + WEEKEND, s.savedSchedule(KIDS))
        }
    }

    @Test
    fun `a link that drops after the commit keeps the schedule staged, and the watcher's rollback is told`() = runTest {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        router.now = { testScheduler.currentTime }
        router.intercept = { command -> if (command == Commands.SCHED_READBACK) throw SshException.Timeout("the read-back") else null }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        val applying = async { s.apply() }
        // Five seconds on, the watcher still asleep: Apply is still running, so it cannot start
        // again, and a read meanwhile (the editor opened again) finds the batch in uci and still
        // leaves the draft alone.
        advanceTimeBy(5_000)
        assertTrue(s.applying)
        router.intercept = null
        assertTrue(s.load())
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.savedSchedule(KIDS))
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.scheduleDrafts[KIDS])
        // Nothing confirmed it, so the watcher puts the old file back; the read after it says so.
        assertFalse(applying.await())
        assertTrue(currentTime >= FirewallStore.ROLLBACK_SECONDS * 1_000L)
        assertFalse(Commands.SCHED_CONFIRM in router.execs)
        assertTrue(s.rolledBack)
        assertEquals(listOf(SCHOOL_NIGHTS), s.savedSchedule(KIDS))
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.schedule(KIDS))
        assertEquals(2, s.schedulePending(KIDS))
        assertEquals(
            listOf(
                "The link dropped before the app confirmed the change: Timed out: the read-back",
                "The router's watcher put the old firewall back, so nothing changed. The schedule stays staged, to apply again.",
            ),
            s.scheduleOutcome!!.lines.en(),
        )
    }

    @Test
    fun `a confirm whose answer is lost leaves the draft until a read shows the router kept it`() = runTest {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        router.now = { testScheduler.currentTime }
        // The router takes the confirm, but its answer never reaches the phone.
        router.lostAnswers = setOf(Commands.SCHED_CONFIRM)
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        val applying = async { s.apply() }
        advanceTimeBy(5_000)
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.scheduleDrafts[KIDS])
        // The read once the watcher was due finds the batch in uci and no rollback: it was kept.
        assertTrue(s.scheduleOutcome?.lines?.en().toString(), applying.await())
        assertTrue(currentTime >= FirewallStore.ROLLBACK_SECONDS * 1_000L)
        assertFalse(s.rolledBack)
        assertTrue(s.scheduleDrafts.isEmpty())
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.savedSchedule(KIDS))
        assertTrue(s.scheduleOutcome!!.ok)
        assertTrue(s.scheduleOutcome!!.lines.en().toString(), s.scheduleOutcome!!.lines.en().last().startsWith("The router kept it"))
    }

    @Test
    fun `a confirm that comes after the watcher woke is not reported as applied`() = runTest {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        router.now = { testScheduler.currentTime }
        // Monday 22:30, inside School nights: a confirmed Apply would drop the device's connections.
        router.clock = "2026-12-07T22:30:00"
        // The commit, the reload and the reads take 16 s on this router: the watcher wakes first.
        router.intercept = { command -> if (command == Commands.SCHED_READBACK) delay(16_000); null }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertFalse(s.apply())
        assertTrue(Commands.SCHED_CONFIRM in router.execs)
        assertFalse(Commands.dropConnections(KIDS) in router.execs)
        assertEquals(listOf(SCHOOL_NIGHTS), s.savedSchedule(KIDS))
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.schedule(KIDS))
        assertEquals(2, s.schedulePending(KIDS))
        assertEquals(
            listOf(
                "The router's watcher woke before the confirm got there: the commit, the reload and the reads took longer than 15 s.",
                "The router's watcher put the old firewall back, so nothing changed. The schedule stays staged, to apply again.",
            ),
            s.scheduleOutcome!!.lines.en(),
        )
    }

    @Test
    fun `an Apply whose script gets no answer waits for the watcher, then reads the old firewall`() = runTest {
        val sink = ListSink()
        val (s, router) = setup(listOf(SCHOOL_NIGHTS), journal = sink)
        router.now = { testScheduler.currentTime }
        // The link drops before the router has the batch: nothing is committed, nothing armed.
        router.intercept = { command -> if (command.startsWith("uci batch <<'WRTPULSE_EOF'")) throw SshException.Timeout("the apply") else null }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertFalse(s.apply())
        assertTrue(currentTime >= FirewallStore.ROLLBACK_SECONDS * 1_000L)
        assertFalse(Commands.SCHED_READBACK in router.execs)
        assertEquals(listOf(SCHOOL_NIGHTS), s.savedSchedule(KIDS))
        assertEquals(2, s.schedulePending(KIDS))
        assertEquals(
            listOf(
                "The link dropped before the app confirmed the change: Timed out: the apply",
                "The router has the old firewall, so nothing changed. The schedule stays staged, to apply again.",
            ),
            s.scheduleOutcome!!.lines.en(),
        )
        assertEquals(JournalResult.RolledBack, sink.entries.single().result)
    }

    @Test
    fun `a batch the router keeps is not good news unless the read-back passed it`() = runTest {
        // The re-read fails, and nothing puts the old file back (no clock: this watcher never wakes).
        val sink = ListSink()
        val (s, router) = setup(listOf(SCHOOL_NIGHTS), journal = sink)
        var stutter = true
        router.intercept = { command ->
            if (command.startsWith(Commands.FIREWALL_STATE) && router.applies.isNotEmpty() && stutter) {
                stutter = false
                throw SshException.Timeout("the firewall read")
            } else null
        }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertFalse(s.apply())
        assertFalse(s.scheduleOutcome!!.ok)
        assertEquals(
            "The router kept it in uci, and nothing put the old firewall back, but the live ruleset was not read back, " +
                "so it is not confirmed that fw4 loaded it.",
            s.scheduleOutcome!!.lines.en().last(),
        )
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.savedSchedule(KIDS))
        assertEquals(0, s.pendingCount)
        // The read-back finds a rule missing, the rollback's answer is lost, and nothing puts the file back.
        val otherSink = ListSink()
        val (t, other) = setup(listOf(SCHOOL_NIGHTS), journal = otherSink)
        other.skip = setOf("wrtpulse-sched-$KIDS-2b")
        other.intercept = { command -> if (command == Commands.FIREWALL_ROLLBACK_NOW) throw SshException.Timeout("the rollback") else null }
        t.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertFalse(t.apply())
        assertFalse(t.scheduleOutcome!!.ok)
        assertEquals(
            listOf(
                "kids-tablet · Weekend (the morning after): fw4 loaded no rule for it (wrtpulse-sched-$KIDS-2b).",
                "The link dropped while the app put the old firewall back: Timed out: the rollback",
                "The router kept it in uci, and nothing put the old firewall back, so the rules the read-back found wrong " +
                    "above are still loaded.",
            ),
            t.scheduleOutcome!!.lines.en(),
        )
        // The journal says what the router holds: the new rules, not the old firewall.
        for (entry in listOf(sink.entries.single(), otherSink.entries.single())) {
            assertEquals(JournalResult.Failed, entry.result)
            assertEquals("armed ${FirewallStore.ROLLBACK_SECONDS} s · the router kept the new rules", entry.rollback)
        }
    }

    @Test
    fun `a second Apply waits for the watcher of one nothing confirmed, so it rolls back to the old firewall`() = runTest {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        router.now = { testScheduler.currentTime }
        val original = router.uci.show()
        // The read after the first commit fails: no verdict, so that batch's watcher decides.
        var stutter = true
        router.intercept = { command ->
            if (command.startsWith(Commands.FIREWALL_STATE) && router.applies.isNotEmpty() && stutter) {
                stutter = false
                throw SshException.Timeout("the firewall read")
            } else null
        }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        val first = async { s.apply() }
        advanceTimeBy(1_000)
        // Apply tapped again while that watcher sleeps: the first is still running, so nothing goes.
        assertTrue(s.applying)
        s.apply()
        assertEquals(1, router.applies.size)
        assertFalse(first.await())
        assertEquals(original, router.uci.show())
        // Applied again once it has settled. This read-back finds a rule missing, and the copy it
        // rolls back to is the old firewall, not the first batch.
        router.skip = setOf("wrtpulse-sched-$KIDS-2b")
        assertFalse(s.apply())
        assertEquals(2, router.applies.size)
        assertEquals(original, router.uci.show())
        assertEquals("The router put the old firewall back, so nothing changed.", s.scheduleOutcome!!.lines.en().last())
    }

    @Test
    fun `a Firewall Rules edit of a window the schedule leaves alone goes out with it`() = runTest {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        // Monday 22:30, inside the School nights evening that the Rules tab switches off below.
        router.clock = "2026-12-07T22:30:00"
        // Window 1's evening switched off in Firewall › Rules; then the editor adds window 2.
        s.toggleRule("wrtpulse_sched_aa5c1e88042b_1a")
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertTrue(s.ops().toString(), "set firewall.wrtpulse_sched_aa5c1e88042b_1a.enabled='0'" in s.ops())
        assertEquals(3, s.pendingCount)
        val applied = s.apply()
        assertTrue(s.scheduleOutcome?.lines?.en().toString(), applied)
        assertEquals("0", router.uci.options("wrtpulse_sched_aa5c1e88042b_1a")!!["enabled"])
        assertEquals(0, s.pendingCount)
        // What landed is read from the router, not from the draft: that evening blocks nothing
        // now, so the device keeps its connections, and School nights loads by its morning alone.
        assertFalse(Commands.dropConnections(KIDS) in router.execs)
        assertEquals(
            listOf("Applied, and read back: fw4 has loaded 3 rules for kids-tablet (School nights, Weekend)."),
            s.scheduleOutcome!!.lines.en(),
        )
    }

    @Test
    fun `a re-read that fails after the commit gives no verdict, so the app neither rolls back nor confirms`() = runTest {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        router.now = { testScheduler.currentTime }
        var stutter = true
        router.intercept = { command ->
            if (command.startsWith(Commands.FIREWALL_STATE) && router.applies.isNotEmpty() && stutter) {
                stutter = false
                throw SshException.Timeout("the firewall read")
            } else null
        }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertFalse(s.apply())
        assertFalse(Commands.FIREWALL_ROLLBACK_NOW in router.execs)
        assertFalse(Commands.SCHED_CONFIRM in router.execs)
        // The watcher decided, and the read once it was due says how: the schedule is staged again.
        assertEquals(listOf(SCHOOL_NIGHTS, WEEKEND), s.scheduleDrafts[KIDS])
        assertEquals(2, s.schedulePending(KIDS))
        val lines = s.scheduleOutcome!!.lines.en()
        assertTrue(lines.toString(), lines.first().startsWith("The firewall could not be read back after the commit (Timed out: the firewall read)"))
        assertTrue(lines.toString(), lines.last().startsWith("The router's watcher put the old firewall back"))
    }

    @Test
    fun `a rollback that fails is not reported as done`() = runTest {
        val sink = ListSink()
        val (s, router) = setup(listOf(SCHOOL_NIGHTS), journal = sink)
        router.skip = setOf("wrtpulse-sched-$KIDS-2b")
        router.intercept = { command ->
            if (command == Commands.FIREWALL_ROLLBACK_NOW) ExecResult("", "cp: can't create '/etc/config/firewall': No space left on device\n", 1) else null
        }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertFalse(s.apply())
        val lines = s.scheduleOutcome!!.lines.en()
        assertFalse(lines.toString(), lines.any { "put the old firewall back, so nothing changed" in it })
        // Apply waits for the watcher, which tries the copy itself. This one never gets it back,
        // so the read once it was due finds the batch still in.
        assertEquals(
            listOf(
                "The router could not put the old firewall back (cp: can't create '/etc/config/firewall': No space left on device), " +
                    "so the new rules may still be loaded. If its watcher has not woken yet, it tries again when it does.",
                "The router kept it in uci, and nothing put the old firewall back, so the rules the read-back found wrong " +
                    "above are still loaded.",
            ),
            lines.takeLast(2),
        )
        assertFalse(s.scheduleOutcome!!.unsettled)
        assertEquals(JournalResult.Failed, sink.entries.single().result)
        // The failed undo's exit code goes with the entry, as the old journal read it from the words.
        assertEquals(1, sink.entries.single().exitCode)
        assertEquals("armed ${FirewallStore.ROLLBACK_SECONDS} s · the router kept the new rules", sink.entries.single().rollback)
    }

    @Test
    fun `a rollback that fails waits for the watcher, and a forward tapped meanwhile goes only after it`() = runTest {
        val (s, router) = setup(listOf(SCHOOL_NIGHTS))
        router.now = { testScheduler.currentTime }
        val original = router.uci.show()
        // The read-back finds a rule missing, and the copy back fails: `confirm` is gone again, so
        // the watcher, still asleep, tries the copy itself when it wakes.
        router.skip = setOf("wrtpulse-sched-$KIDS-2b")
        router.intercept = { command ->
            if (command == Commands.FIREWALL_ROLLBACK_NOW) ExecResult("", "cp: can't create '/etc/config/firewall': No space left on device\n", 1) else null
        }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        val first = async { s.apply() }
        // 14 s in, a port forward turned off and Apply tapped: the first is still running, so
        // nothing goes, and the forward stays staged.
        advanceTimeBy(14_000)
        s.toggleForward("@redirect[0]")
        s.apply()
        assertEquals(1, router.applies.size)
        assertTrue(s.applying)
        // The watcher woke and put the old firewall back; the read once it was due says so.
        assertFalse(first.await())
        assertTrue(currentTime >= FirewallStore.ROLLBACK_SECONDS * 1_000L)
        assertTrue(s.rolledBack)
        assertEquals(original, router.uci.show())
        assertEquals(
            listOf(
                "kids-tablet · Weekend (the morning after): fw4 loaded no rule for it (wrtpulse-sched-$KIDS-2b).",
                "The router could not put the old firewall back (cp: can't create '/etc/config/firewall': No space left on device), " +
                    "so the new rules may still be loaded. If its watcher has not woken yet, it tries again when it does.",
                "The router's watcher put the old firewall back, so nothing changed. The schedule stays staged, to apply again.",
            ),
            s.scheduleOutcome!!.lines.en(),
        )
        assertFalse(s.scheduleOutcome!!.unsettled)
        assertEquals(2, s.schedulePending(KIDS))
        // The forward goes once it has settled, on its own.
        s.revertSchedule(KIDS)
        assertTrue(s.apply())
        assertEquals(2, router.applies.size)
        assertEquals("0", router.uci.options("ha")!!["enabled"])
    }

    @Test
    fun `a rollback found later is told in the outcome of the schedule Apply it undid, once, and not after another Apply`() = runTest {
        val sink = ListSink()
        val (s, router) = setup(listOf(SCHOOL_NIGHTS), journal = sink)
        router.skip = setOf("wrtpulse-sched-$KIDS-2b")
        // The rollback fails, and the reads after it get no answer, the one once the watcher was due
        // too: the app cannot tell yet which way it went.
        router.intercept = { command ->
            when {
                command == Commands.FIREWALL_ROLLBACK_NOW ->
                    ExecResult("", "cp: can't create '/etc/config/firewall': No space left on device\n", 1)
                command.startsWith(Commands.FIREWALL_STATE) && Commands.FIREWALL_ROLLBACK_NOW in router.execs ->
                    throw SshException.Timeout("the firewall read")
                else -> null
            }
        }
        s.stageSchedule(KIDS, listOf(SCHOOL_NIGHTS, WEEKEND))
        assertFalse(s.apply())
        assertTrue(s.scheduleOutcome!!.unsettled)
        // "could not put the old firewall back" is not the old firewall being back: unknown.
        assertEquals(JournalResult.Failed, sink.entries.single().result)
        assertEquals("armed ${FirewallStore.ROLLBACK_SECONDS} s · outcome unknown", sink.entries.single().rollback)
        // The watcher, still asleep when the rollback failed, gets the copy back when it wakes. The
        // reads after it tell that in this Apply's outcome, once, for the clients it carried.
        router.intercept = null
        router.watcherFires()
        s.load()
        s.load()
        val outcome = s.scheduleOutcome!!
        assertEquals(FirewallStore.WATCHER_PUT_IT_BACK, outcome.lines.last())
        assertEquals(1, outcome.lines.count { it == FirewallStore.WATCHER_PUT_IT_BACK })
        assertFalse(outcome.unsettled)
        assertEquals(setOf(KIDS), outcome.macs)
        // Another Apply, a port forward, whose watcher puts the old file back too: it clears the
        // schedule's outcome, so no client's schedule tells that rollback as its own.
        s.revertSchedule(KIDS)
        s.toggleForward("@redirect[0]")
        router.intercept = { command -> if (command == Commands.FIREWALL_CONFIRM) throw SshException.Timeout("the confirm") else null }
        assertFalse(s.apply())
        router.intercept = null
        router.watcherFires()
        s.load()
        assertTrue(s.rolledBack)
        assertNull(s.scheduleOutcome)
    }

    // ---- the Clients list ----

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection = error("unused")
    }

    private fun tick(clock: String, schedule: List<SchedWindow>) = mapOf(
        "leases" to "2000000000 $KIDS 192.168.1.34 kids-tablet *\n2000000000 $SWITCH 192.168.1.47 nintendo-switch *",
        "neigh" to "192.168.1.34 dev br-lan lladdr $KIDS REACHABLE\n192.168.1.47 dev br-lan lladdr $SWITCH REACHABLE",
        "assoc" to "",
        "wifi" to "{}",
        "blocked" to "",
        "paused" to "",
        "sched" to sectionsOf(KIDS, schedule).joinToString("") { s ->
            "firewall.${s.id}=rule\n" + s.options.entries.joinToString("") { (k, v) -> "firewall.${s.id}.$k='$v'\n" }
        },
        "clock" to clock,
    )

    @Test
    fun `the Clients list reads each device's windows against the router's clock`() {
        val inv = Inventory(RouterSession(SshTarget("t"), unusedClient, { error("unused") }))
        inv.ingest(tick("2026-12-07T22:30:00", listOf(SCHOOL_NIGHTS, WEEKEND)), 1_000_000L)
        val kids = inv.clients.first { it.mac == KIDS }
        assertTrue(kids.bedtime)
        assertEquals(LocalDateTimeOf("2026-12-08T07:00"), kids.schedule!!.until)
        assertEquals(SCHOOL_NIGHTS, kids.schedule!!.focus)
        assertNull(inv.clients.first { it.mac == SWITCH }.schedule)
        // Before the window, the row says when the device goes to sleep.
        inv.ingest(tick("2026-12-07T20:41:00", listOf(SCHOOL_NIGHTS, WEEKEND)), 1_000_000L)
        val early = inv.clients.first { it.mac == KIDS }
        assertFalse(early.bedtime)
        assertEquals("sleeps 21:00", Schedules.sleepsLabel(early.schedule!!)?.en())
        // With no clock nothing is in effect, but the windows still show.
        inv.ingest(tick("", listOf(SCHOOL_NIGHTS)), 1_000_000L)
        val blind = inv.clients.first { it.mac == KIDS }
        assertFalse(blind.bedtime)
        assertEquals(listOf(SCHOOL_NIGHTS), blind.schedule!!.windows)
    }

    private fun LocalDateTimeOf(s: String) = java.time.LocalDateTime.parse(s)
}

/** The English of a list of lines, to compare word for word (#18). */
private fun List<UiText>.en(): List<String> = map { it.en() }
