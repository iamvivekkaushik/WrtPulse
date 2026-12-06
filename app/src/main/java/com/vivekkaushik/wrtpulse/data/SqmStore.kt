package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.Sqm
import com.vivekkaushik.wrtpulse.ops.SqmDraft
import com.vivekkaushik.wrtpulse.ops.SqmQueue
import com.vivekkaushik.wrtpulse.ops.SqmState
import com.vivekkaushik.wrtpulse.ops.SqmTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How an Apply ended, as the re-read after it found the router. */
data class SqmOutcome(val ok: Boolean, val message: String)

/** Why a speed test's CPU figure says the router, not the line, may have set its numbers. */
enum class SqmCpu {
    /** The average of every core was at [SpeedResult.CPU_LIMITED_PCT] or more. */
    ALL_CORES,

    /**
     * The average was lower, but at least one core's worth of that: the figure is the average of
     * every core, so one core at its limit on a four-core router reads as 25%.
     */
    ONE_CORE,
}

/** A speed test run from the page, and what the router's own traffic went through while it ran. */
data class SqmTest(
    val result: SpeedResult,
    /**
     * A queue that may have shaped the test ran before or after it ([Sqm.shapesTest]): on the
     * default-route device, the device under it, or one netifd puts no interface on. The test
     * then measured the queue's limits, not the line's.
     */
    val queueOn: Boolean,
    /** The default-route device the test went out by, as the read before it had it; null with none. */
    val device: String? = null,
    /**
     * [device] and the one netifd built it on ([Sqm.testPath]): a queue on either shapes the link
     * the test measured, so only such a queue is offered its rates.
     */
    val path: Set<String> = emptySet(),
) {
    /** The download to offer, kbit/s: [Sqm.SUGGEST_SHARE] of what was measured, unless a queue set it. */
    val downKbit: Long? get() = if (queueOn || result.error != null) null else Sqm.suggestKbit(result.downMbps)

    /** The same for the upload, which can fail on its own. */
    val upKbit: Long? get() = if (queueOn || result.error != null || !result.hasUpload) null else Sqm.suggestKbit(result.upMbps)

    /** Whether the CPU may have been the limit, on a router with [cores] cores; null when it wasn't, or wasn't sampled. */
    fun cpuNote(cores: Int?): SqmCpu? {
        val r = result
        if (r.error != null || (r.downCpuPct == null && r.upCpuPct == null)) return null
        return when {
            r.cpuLimited -> SqmCpu.ALL_CORES
            cores != null && cores > 1 && r.cpuPct * cores >= SpeedResult.CPU_LIMITED_PCT -> SqmCpu.ONE_CORE
            else -> null
        }
    }
}

/**
 * Internet & WAN › Smart queue: one sqm-scripts queue, staged like every uci change and applied
 * as one batch, and sized from the router-side speed test.
 *
 * sqm-scripts has no dry run. The review lists the uci lines the batch writes, which is what
 * `uci changes sqm` would show. After Apply the store re-reads uci, rc.d, run.sh's state files
 * and tc until the queue shows at the rates written, or says what doesn't.
 */
class SqmStore(
    private val session: RouterSession,
    /**
     * Where the page's Apply and speed test run ([startApply], [startTest]): the app's scope, not
     * the page's. The page keeps the tab bar, so one tap leaves it, and the router finishes a batch
     * or a test either way; the re-read and the result have to outlive the page too.
     */
    private val scope: CoroutineScope,
    /** The router-side speed test ([RouterOps.speedtest]); null where there is none. */
    private val speedtest: (suspend ((SpeedPhase) -> Unit) -> SpeedResult)? = null,
    /** Between the re-reads after Apply. The restart returns once run.sh has run; this is margin. */
    private val settleStepMs: Long = 1_000,
    /** Reads after Apply, the first straight away, before a change that hasn't shown is reported. */
    private val settleTries: Int = 5,
) : Refreshable {

    var state by mutableStateOf<SqmState?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    /** The queue as staged; null while it is as the router has it. */
    var staged by mutableStateOf<SqmDraft?>(null); private set

    /** How the last Apply ended. Cleared when the next one starts. */
    var outcome by mutableStateOf<SqmOutcome?>(null); private set

    /** The last speed test run from the page. */
    var test by mutableStateOf<SqmTest?>(null); private set

    /** The leg the speed test is on; null while none runs. */
    var testing by mutableStateOf<SpeedPhase?>(null); private set

    /** The auto-snapshot hook, as the other staging stores have it; a failure here stops the apply. */
    var beforeApply: (suspend () -> Unit)? = null

    /** Told how each Apply ended: true when the router took it, false when it didn't. */
    var afterApply: ((kept: Boolean) -> Unit)? = null

    /** The read in flight. The hub, a pull and the page can all ask; one read answers them all. */
    private var reading: Job? = null

    override suspend fun load() {
        if (reading?.isActive == true) return
        val asker = currentCoroutineContext()[Job]
        reading = asker
        try {
            read()
        } finally {
            if (reading === asker) reading = null
        }
    }

    private suspend fun read(): SqmState? = try {
        val out = session.exec(Commands.SQM_STATE, timeoutMs = READ_TIMEOUT_MS).requireOk("read sqm")
        Parsers.sqmState(out.stdout).also {
            state = it
            loaded = true
            error = null
        }
    } catch (e: SshException) {
        error = e.message
        null
    }

    // ---- the queue ----

    /** The queue as the router has it; null before the first read. */
    fun saved(): SqmDraft? = state?.let { Sqm.saved(it) }

    /** The queue as the page shows it: staged over saved. */
    fun draft(): SqmDraft? = staged ?: saved()

    /** Stages [next]; back to what the router has unstages. */
    private fun stage(next: SqmDraft) {
        staged = next.takeIf { it != saved() }
    }

    private fun edit(change: (SqmDraft) -> SqmDraft) {
        if (applying) return
        draft()?.let { stage(change(it)) }
    }

    fun setOn(on: Boolean) = edit { it.copy(on = on) }

    fun setDevice(device: String) = edit { it.copy(device = device) }

    fun setQdisc(qdisc: String) = edit { it.copy(qdisc = qdisc) }

    /** What was typed, kept as [Sqm.rateInput] has it: digits, no leading zeros. */
    fun setDownload(text: String) = edit { it.copy(download = Sqm.rateInput(text)) }

    fun setUpload(text: String) = edit { it.copy(upload = Sqm.rateInput(text)) }

    /** Unstages, except while Apply runs: a change that doesn't take stays staged for another try. */
    fun revert() {
        if (applying) return
        staged = null
    }

    /** Where Apply writes the staged queue. */
    fun target(): SqmTarget? {
        val s = state ?: return null
        val want = draft() ?: return null
        return Sqm.target(s, want.device)
    }

    /** The uci lines Apply writes; empty when the router already has what the page shows. */
    fun ops(): List<String> {
        val s = state ?: return emptyList()
        val want = staged ?: return emptyList()
        return Sqm.ops(s, want)
    }

    /** Counted in uci lines, as the review lists them. */
    val pendingCount: Int get() = ops().size

    /** Why the staged queue can't be applied; empty when it can, or when nothing is staged. */
    fun problems(): List<String> {
        val want = staged ?: return emptyList()
        return state?.let { Sqm.problems(it, want) } ?: Sqm.problems(want)
    }

    /**
     * The amber line when uci has the queue on but rc.d doesn't start sqm, so it won't come back
     * after a reboot. Only an Apply that writes the queue on runs `enable`, so the line says
     * Apply fixes it only while such an Apply is staged.
     */
    fun bootNote(): String? {
        val s = state ?: return null
        if (saved()?.on != true || s.bootEnabled) return null
        val note = "uci has this queue on, but /etc/init.d/sqm isn't enabled, so it won't come back after a reboot."
        return if (staged?.on == true && ops().isNotEmpty()) "$note Apply enables it." else note
    }

    /**
     * The batch for review: each option as uci has it, then as Apply writes it. A new section has
     * nothing to take away.
     */
    fun diffLines(): List<Pair<String, Boolean>> {
        val s = state ?: return emptyList()
        val want = staged ?: return emptyList()
        val t = Sqm.target(s, want.device)
        val changes = Sqm.changes(s, want)
        if (changes.isEmpty()) return emptyList()
        return buildList {
            if (t.existing == null) add("+ sqm.${t.section}=queue" to true)
            changes.forEach { (option, value) ->
                val path = "sqm.${t.section}.$option"
                t.existing?.let { q -> Sqm.value(q, option)?.let { add("- $path='$it'" to false) } }
                add("+ $path='$value'" to true)
            }
        }
    }

    /** Every queue section but the one Apply writes, on or off: Apply leaves them as they are. */
    fun otherQueues(): List<SqmQueue> {
        val s = state ?: return emptyList()
        val section = target()?.section
        return s.queues.filter { it.section != section }
    }

    /** The other queues that are on, which a restart cycles too and which keep shaping their devices. */
    fun othersOn(): List<Pair<String, String>> = otherQueues().filter { it.on }.map { it.section to it.device.orEmpty() }

    // ---- the speed test ----

    /**
     * Runs the router-side speed test, re-reading before and after it whether a queue runs that
     * may have shaped it ([Sqm.shapesTest]): on the default-route device, which the test goes out
     * by, on the device under it (`eth1` under `pppoe-wan`), or on a device netifd puts no
     * interface on, such as a VLAN's parent. One that does shapes the router's own traffic too,
     * so the result would be the queue's limit and not the line's, and nothing is offered from it;
     * the read after catches one the hotplug script started meanwhile. A queue on another
     * interface's device, a backup uplink's or the LAN's, doesn't count. The dashboard's tick is
     * held while it runs.
     */
    suspend fun runTest() {
        val run = speedtest ?: return
        if (testing != null || applying) return
        testing = SpeedPhase.Download
        try {
            val before = read() ?: state
            val result = run { testing = it }
            val after = read()
            val start = before ?: after
            test = SqmTest(
                result,
                queueOn = listOfNotNull(before, after).any { Sqm.shapesTest(it) },
                device = start?.let { Sqm.defaultDevice(it) },
                path = start?.let { Sqm.testPath(it) }.orEmpty(),
            )
        } finally {
            testing = null
        }
    }

    /** [runTest] in the store's own scope, as the page starts it: a test the page is left during keeps its result. */
    fun startTest(): Job = scope.launch { runTest() }

    /**
     * The page's queue is on a device the last test went out by ([SqmTest.path]). A queue on
     * another link, such as a backup uplink's that the page opened on, shapes a line the test
     * didn't measure.
     */
    fun testFits(): Boolean {
        val t = test ?: return false
        val device = draft()?.device ?: return false
        return device in t.path
    }

    /**
     * Stages the test's offer into the rate fields of a queue it fits ([testFits]); a leg that
     * failed leaves its field as it is.
     */
    fun useTest() {
        val t = test ?: return
        val down = t.downKbit
        val up = t.upKbit
        if ((down == null && up == null) || !testFits()) return
        edit { d -> d.copy(download = down?.toString() ?: d.download, upload = up?.toString() ?: d.upload) }
    }

    // ---- applying ----

    /**
     * One batch, then re-reads until uci holds every option committed and, for a queue that is
     * on, rc.d starts sqm, run.sh has a state file for the device and tc shows the shaper at each
     * rate. The exit code doesn't decide; the re-read does.
     */
    suspend fun apply(): Boolean {
        val s = state ?: return false
        val want = staged ?: return true
        val ops = Sqm.ops(s, want)
        if (ops.isEmpty()) {
            staged = null
            return true
        }
        if (applying || testing != null || Sqm.problems(s, want).isNotEmpty()) return false
        // The whitelist has the last word on what is sent. A line it refuses fails this Apply,
        // before the snapshot; it doesn't throw out of the page.
        val command = try {
            Commands.sqmApply(ops, want.on)
        } catch (e: IllegalArgumentException) {
            return applied(false, "Nothing was applied: ${e.message}")
        }
        applying = true
        error = null
        outcome = null
        val section = Sqm.target(s, want.device).section
        try {
            try {
                beforeApply?.invoke()
            } catch (e: SshException) {
                return applied(false, "The snapshot before Apply failed, so nothing was applied: ${e.message}")
            }
            val diff = JournalTitles.diff(diffLines())
            journal = session.journal?.begin(JournalArea.Network, "Network › Smart queue (SQM)", JournalTitles.of("Smart queue", diff), diff, listOf(command)).closeOnCancel()
            val result = try {
                session.exec(command, timeoutMs = WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return applied(false, "Couldn't apply: ${e.message}")
            }
            var last: SqmState? = null
            for (i in 0 until settleTries) {
                if (i > 0) delay(settleStepMs)
                val now = read() ?: continue
                last = now
                if (Sqm.missing(now, section, want).isEmpty()) {
                    staged = null
                    return applied(true, "Applied. ${appliedLine(now, section, want)}")
                }
            }
            val after = last
            // uci holding the change decides whether it stays staged; the queue is told apart.
            if (after != null && Sqm.uciMissing(after, section, want).isEmpty()) staged = null
            return applied(false, notApplied(after, section, want, result))
        } finally {
            applying = false
        }
    }

    /**
     * [apply] in the store's own scope, as the page starts it. The router runs the batch whether
     * or not the page is still open, so the re-read, the outcome and the rate prompt don't wait on
     * the page either; the page awaits the answer only to close its review.
     */
    fun startApply(): Deferred<Boolean> {
        val done = CompletableDeferred<Boolean>()
        scope.launch { done.complete(apply()) }
        return done
    }

    /** The journal entry (#25) of the Apply in flight, closed by [applied]. */
    private var journal: JournalHandle? = null

    private fun applied(kept: Boolean, message: String): Boolean {
        outcome = SqmOutcome(kept, message)
        journal?.let { if (kept) it.kept(readBack = message, rollback = "none armed") else it.failed(message) }
        journal = null
        afterApply?.invoke(kept)
        return kept
    }

    private fun appliedLine(now: SqmState, section: String, want: SqmDraft): String {
        val q = now.queues.first { it.section == section }
        val uci = "uci reads sqm.$section " +
            listOf("enabled", "interface", "download", "upload").joinToString(", ") { "$it ${Sqm.readBack(q, it)}" }
        if (!want.on) return "$uci; no queue runs on ${want.device}."
        val tc = now.tc[want.device]
        val shaped = buildList {
            if ((want.upload.toLongOrNull() ?: 0L) > 0L) add("${Sqm.shaperText(tc?.shaperBits)} on ${want.device}")
            if ((want.download.toLongOrNull() ?: 0L) > 0L) {
                add("${Sqm.shaperText(tc?.ifbShaperBits)} on ${tc?.ifb ?: Sqm.ifbName(want.device)}")
            }
        }
        val boot = if (now.hotplug) {
            "sqm starts at boot, and its hotplug script restarts the queue whenever ${Sqm.ifaceOf(now, want.device) ?: want.device} comes up"
        } else {
            "sqm starts at boot"
        }
        val shaper = if (want.qdisc == Sqm.CAKE) "cake" else "HTB with ${want.qdisc}"
        val offload = if (now.hwOffload) " Hardware flow offloading is on, though, so the flows it takes over skip the queue." else ""
        return "$uci; tc shows $shaper at ${shaped.joinToString(" and ")}; $boot.$offload"
    }

    private fun notApplied(after: SqmState?, section: String, want: SqmDraft, result: ExecResult): String {
        val waited = (settleTries - 1) * settleStepMs / 1000
        val exit = if (result.ok) "" else " The command exited ${result.exitCode}" + (said(result)?.let { ": $it" } ?: ".")
        if (after == null) return "The batch ran, but the router couldn't be re-read: $error.$exit"
        val missing = Sqm.missing(after, section, want)
        val log = if (want.on) " logread -e SQM says what run.sh did." else ""
        return "After $waited s, " + missing.joinToString("; ") + ".$exit$log"
    }

    // ---- sqm-scripts itself ----

    /** What installing sqm-scripts would take, for the consent dialog. */
    suspend fun planInstall(): InstallPlan = try {
        val out = session.exec(Commands.SQM_PLAN, timeoutMs = PLAN_TIMEOUT_MS)
        Parsers.installPlan(Parsers.sections(out.stdout), pkg = Sqm.PACKAGE)
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, "Failed: ${e.message}")
    }

    /**
     * Runs the install the user approved, then re-reads: run.sh and the init script have to be
     * on the router now, not just a clean exit. It shapes nothing itself.
     */
    /** Journaled (#25) as an install; the body is [installRun]. */
    suspend fun install(): String =
        session.journal.action(JournalArea.System, "Network › Smart queue (SQM)", "Install sqm-scripts", listOf(Commands.SQM_INSTALL)) { installRun() }

    private suspend fun installRun(): String {
        if (applying) return "Failed: another change is still running."
        applying = true
        try {
            val result = try {
                session.exec(Commands.SQM_INSTALL, timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return "Failed: ${e.message}"
            }
            val after = read() ?: return "Failed: the install ran, but re-reading the router failed: $error"
            if (!after.installed) {
                return "Failed: " + (said(result) ?: "sqm-scripts still isn't on the router (exit ${result.exitCode}).")
            }
            return "Installed — ${Commands.SQM_RUN} is there. " +
                if (after.running.isNotEmpty()) "A queue an older /etc/config/sqm had on is running."
                else "Nothing is shaped until a queue here is applied."
        } finally {
            applying = false
        }
    }

    /** What a command said about itself, on one line: apk's "ERROR: …", sqm's own errors. */
    private fun said(result: ExecResult): String? =
        result.stderr.ifBlank { result.stdout }.lines().map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ").takeLast(240).ifEmpty { null }

    companion object {
        const val READ_TIMEOUT_MS = 20_000L

        /** run.sh waits up to 10 s for its run lock, and the first start checks every qdisc it knows. */
        const val WRITE_TIMEOUT_MS = 90_000L
        const val PLAN_TIMEOUT_MS = 90_000L
        const val INSTALL_TIMEOUT_MS = 300_000L
    }
}
