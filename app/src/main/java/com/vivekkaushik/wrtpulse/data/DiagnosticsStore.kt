package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DiagOffer
import com.vivekkaushik.wrtpulse.ops.DiagProbe
import com.vivekkaushik.wrtpulse.ops.DiagProgram
import com.vivekkaushik.wrtpulse.ops.DiagTarget
import com.vivekkaushik.wrtpulse.ops.DiagTool
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.PingStats
import com.vivekkaushik.wrtpulse.ops.TargetCheck
import com.vivekkaushik.wrtpulse.ops.WanLink
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class DiagPhase { IDLE, RUNNING, STOPPING, DONE, STOPPED, FAILED }

/** What the router said when a Stop looked for the process again afterwards. */
enum class StopCheck { GONE, STILL_RUNNING, UNCONFIRMED }

/** One interface a run can be sent out of: its device, the logical interfaces on it, its v4 address. */
data class DiagSource(val device: String, val names: List<String>, val address: String)

/**
 * System › Diagnostics: ping, traceroute and nslookup run on the router, their output streamed
 * back line by line.
 *
 * Runs are launched in [scope] — the app's, not the screen's — because Stop has to reach the
 * router after the screen that asked for it is gone: leaving mid-run stops the run too.
 */
class DiagnosticsStore(
    private val session: RouterSession,
    private val scope: CoroutineScope,
    recents: List<String> = emptyList(),
    /** Where the recent-targets list is kept: on the phone, per router. */
    private val onRecents: (List<String>) -> Unit = {},
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    var loaded by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set

    /**
     * The tools offered. Ping6 and Traceroute6 only when IPv6 routes out and the router has
     * something to run them with.
     */
    var tools by mutableStateOf(BASE_TOOLS)
        private set

    /** What each tool runs as on this router; busybox's applets until it has been read. */
    var programs by mutableStateOf(BASE_PROGRAMS)
        private set

    /** IPv6 is up, but these are not on this router's busybox, and nothing stands in for them. */
    var missingV6 by mutableStateOf(emptyList<DiagTool>())
        private set

    /** The packages the page offers: iputils' stand-ins for the tools in [missingV6]. */
    val offers: List<DiagOffer>
        get() = DiagOffer.entries.filter { it.tool in missingV6 }
    var sources by mutableStateOf(emptyList<DiagSource>())
        private set

    var tool by mutableStateOf(DiagTool.PING)

    /** What the picked tool runs as here. */
    val program: DiagProgram
        get() = programs[tool] ?: tool.busybox

    var target by mutableStateOf("")

    /** The source interface; null leaves it to the routing table. */
    var device by mutableStateOf<String?>(null)

    var recents by mutableStateOf(recents)
        private set

    val output = mutableStateListOf<String>()
    var stats by mutableStateOf(PingStats())
        private set

    /**
     * The hops the current or last traceroute run has printed, for its status line; null for the
     * other tools. Null too for a tracepath run that has printed none and didn't finish: it holds
     * its lines back while it has no terminal, and a Stop loses them, so none printed is not none
     * probed.
     */
    val hops: Int?
        get() {
            val prog = runProgram ?: return null
            if (prog.tool != DiagTool.TRACEROUTE && prog.tool != DiagTool.TRACEROUTE6) return null
            val n = Parsers.traceHops(output)
            return if (n == 0 && prog == DiagProgram.TRACEPATH && phase != DiagPhase.DONE) null else n
        }
    var phase by mutableStateOf(DiagPhase.IDLE)
        private set

    /**
     * The program and command of the current or last run. The program is fixed when Run starts
     * it: a Stop checks the PID against what was exec'd, whatever a later read of the router says.
     */
    var runProgram by mutableStateOf<DiagProgram?>(null)
        private set
    val runTool: DiagTool? get() = runProgram?.tool
    var command by mutableStateOf<String?>(null)
        private set
    var pid by mutableStateOf<Int?>(null)
        private set
    var stopCommand by mutableStateOf<String?>(null)
        private set
    var stopCheck by mutableStateOf<StopCheck?>(null)
        private set

    /** The app stopped the run because it outlasted [DiagTool.watchdogMs]. */
    var timedOut by mutableStateOf(false)
        private set
    var error by mutableStateOf<UiText?>(null)
        private set

    /** Why the interface and tool probe failed; runs still work without it. */
    var loadError by mutableStateOf<UiText?>(null)
        private set
    var startedAt by mutableLongStateOf(0L)
        private set
    var endedAt by mutableStateOf<Long?>(null)
        private set

    val running: Boolean get() = phase == DiagPhase.RUNNING || phase == DiagPhase.STOPPING

    /** The command a Run would start right now, or null while the target is not one. */
    val preview: String?
        get() = (DiagTarget.check(target) as? TargetCheck.Ok)?.let { Commands.diagCommand(program, it.target, device) }

    /**
     * The command the card shows: a run's own while it goes; otherwise what Run would start now,
     * which is the last run's again until the target, tool or interface changes.
     */
    val shownCommand: String?
        get() = if (running) command else preview

    /**
     * The phase the card reports: the last run's while the card shows that run's command, and
     * IDLE once a changed target, tool or interface makes it another one.
     */
    val shownPhase: DiagPhase
        get() = if (shownCommand == command) phase else DiagPhase.IDLE

    /**
     * The last run's command once the card shows another one: what the output and ping's numbers
     * still on screen came from. Null while the card shows that run, and before the first.
     */
    val outputFrom: String?
        get() = command?.takeIf { shownPhase == DiagPhase.IDLE }

    private var runId = 0
    private var job: Job? = null
    private var watchdog: Job? = null
    private var announced = CompletableDeferred<Int?>()

    /** The run has its connection, so its command may be on the router; false while still dialling. */
    private var reached = false

    suspend fun load() {
        if (loading) return
        loading = true
        try {
            probe()
        } finally {
            loading = false
        }
    }

    /** Reads the router and applies what it said. Null, with [loadError] set, when it didn't answer. */
    private suspend fun probe(): DiagProbe? = try {
        Parsers.diagProbe(session.exec(Commands.DIAG_PROBE, timeoutMs = 15_000).stdout).also {
            apply(it)
            loaded = true
            loadError = null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        loadError = if (e.message != null) e.uiText() else UiText.res(R.string.common_no_answer)
        null
    }

    internal fun apply(probe: DiagProbe) {
        programs = DiagTool.entries.mapNotNull { t -> DiagProgram.of(t, probe)?.let { t to it } }.toMap()
        tools = BASE_TOOLS + DiagTool.entries.filter { it.v6 && probe.ipv6Up && it in programs }
        missingV6 = if (probe.ipv6Up) DiagTool.entries.filter { it.v6 && it !in programs } else emptyList()
        sources = sourcesOf(probe.links)
        if (tool !in tools) tool = DiagTool.PING
        if (device != null && sources.none { it.device == device }) device = null
    }

    /**
     * What installing [offer]'s package would take, for the consent dialog: the same plan the
     * other offers and System › Packages use, a simulated install and the free space.
     *
     * A package put in elsewhere since the page read the router (System › Packages, a terminal)
     * gives a plan with nothing to do: apk's simulate says only OK, opkg that it is up to date.
     * Both are a plan with a problem, so after one the router is read again: if the tool has
     * something to run now, the offer goes and the dialog says so instead.
     */
    suspend fun planInstall(offer: DiagOffer): InstallPlan {
        val plan = try {
            val out = session.exec(Commands.installPlan(offer.pkg), timeoutMs = PLAN_TIMEOUT_MS)
            Parsers.installPlan(Parsers.sections(out.stdout), offer.pkg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return InstallPlan("opkg", emptyList(), null, UiText.res(R.string.common_failed, e.uiText()))
        }
        if (plan.problem == null) return plan
        val now = probe()?.let { DiagProgram.of(offer.tool, it) } ?: return plan
        return plan.copy(problem = UiText.res(R.string.diag_install_nothing, UiText.res(offer.tool.label), now.runsAs))
    }

    /**
     * Runs the install the user approved, then reads the router again. The tool has to have
     * something to run now: a clean exit proves nothing, since busybox's ping answers to `ping`
     * whether iputils' went in or not. Nothing is configured or started.
     *
     * The router is read again when the install doesn't answer as well: on slow flash it can
     * outlast the wait and still go in, and the page goes by what the router has.
     */
    /** Journaled (#25) as an install; the body is [installRun]. */
    suspend fun install(offer: DiagOffer): Outcome = session.journal.action(
        JournalArea.System, UiText.res(R.string.diag_journal_screen), UiText.res(R.string.diag_journal_install, offer.pkg),
        listOf(Commands.installPackage(offer.pkg)),
    ) { installRun(offer) }

    private suspend fun installRun(offer: DiagOffer): Outcome {
        var lost: UiText? = null
        val result = try {
            session.exec(Commands.installPackage(offer.pkg), timeoutMs = INSTALL_TIMEOUT_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lost = if (e.message != null) e.uiText() else UiText.res(R.string.common_no_answer)
            null
        }
        val tool = UiText.res(offer.tool.label)
        val exit = result?.takeUnless { it.ok }?.exitCode
        // A read that fails says nothing either way; the install's own complaint still stands.
        val after = probe() ?: return Outcome.failed(
            UiText.res(
                R.string.common_failed,
                when {
                    result == null -> UiText.res(R.string.diag_install_reread_failed_too, lost!!, loadError!!)
                    result.ok -> UiText.res(R.string.diag_install_reread_failed, loadError!!)
                    else -> UiText.res(R.string.diag_install_reread_failed_too, saidText(result), loadError!!)
                },
            ),
            exit,
        )
        val now = DiagProgram.of(offer.tool, after)
        if (now == null) {
            val why = when {
                result == null -> lost!!
                result.ok -> UiText.res(R.string.diag_install_still_nothing, offer.pkg, tool)
                else -> saidText(result)
            }
            return Outcome.failed(UiText.res(R.string.common_failed, why), exit)
        }
        val runs = now.runsAs
        return Outcome.done(
            when {
                result == null && !after.ipv6Up -> UiText.res(R.string.diag_install_unanswered_hidden, offer.pkg, lost!!, tool)
                result == null -> UiText.res(R.string.diag_install_unanswered, offer.pkg, lost!!, tool, runs)
                !after.ipv6Up -> UiText.res(R.string.diag_install_done_hidden, offer.pkg, tool)
                else -> UiText.res(R.string.diag_install_done, offer.pkg, tool, runs)
            },
        )
    }

    /** What the package manager said, else its exit status. */
    private fun saidText(result: ExecResult): UiText =
        said(result)?.let { UiText.verbatim(it) } ?: UiText.res(R.string.common_exit_code, result.exitCode)

    /**
     * [next]'s chip is on the page and no run is going. The card shows a run's own command while
     * it goes, so the tool can't change under it: not from a chip, and not from the install
     * dialog's "Use Ping6", which is offered only while this holds.
     */
    fun canPick(next: DiagTool): Boolean = !running && next in tools

    fun pick(next: DiagTool) {
        if (canPick(next)) tool = next
    }

    /**
     * Starts a run against [target]. Returns false when the target is not a hostname or an
     * address: nothing reaches the router then, and [error] keeps the last run's reason.
     * [DiagTarget.check] says what is wrong with the target; the screen shows it under the field.
     */
    fun start(): Boolean {
        if (running) return false
        val check = DiagTarget.check(target) as? TargetCheck.Ok ?: return false
        val prog = program
        val t = prog.tool
        val cmd = Commands.diagCommand(prog, check.target, device)
        val id = ++runId
        output.clear()
        stats = PingStats()
        pid = null
        stopCommand = null
        stopCheck = null
        timedOut = false
        error = null
        runProgram = prog
        command = cmd
        phase = DiagPhase.RUNNING
        startedAt = now()
        endedAt = null
        target = check.target
        remember(check.target)

        reached = false
        val pidLine = CompletableDeferred<Int?>()
        announced = pidLine
        job = scope.launch {
            var failure: UiText? = null
            // Set once the stream has ended by itself: the connection it ran on, which is the one
            // to ask whether it was cut off. The session's may be a newer one by then.
            var endedOn: SshConnection? = null
            try {
                val link = session.ensureConnected()
                // A Stop that gave up on the dial has cancelled this run and said it never
                // reached the router, so it must not start now.
                ensureActive()
                reached = true
                link.stream(Commands.diagRun(cmd)).collect { line ->
                    if (runId != id) return@collect
                    val p = if (pid == null) Parsers.diagPid(line) else null
                    if (p != null) {
                        pid = p
                        pidLine.complete(p)
                    } else {
                        append(line)
                        if (t.isPing) stats = stats.add(line)
                    }
                }
                endedOn = link
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = if (e.message != null) e.uiText() else UiText.res(R.string.diag_connection_dropped)
            } finally {
                pidLine.complete(null)
                if (runId == id) {
                    watchdog?.cancel()
                    val why = failure ?: endedOn?.let { cutOff(t, it) }
                    if (phase == DiagPhase.RUNNING) {
                        error = why
                        phase = if (why != null) DiagPhase.FAILED else DiagPhase.DONE
                        endedAt = now()
                    } else if (phase == DiagPhase.STOPPING && why != null) {
                        // A Stop is under way and settles how the run ends; this is for it to read.
                        error = why
                    }
                }
            }
        }
        watchdog = scope.launch {
            delay(t.watchdogMs)
            if (runId == id && phase == DiagPhase.RUNNING) {
                timedOut = true
                stop()
            }
        }
        return true
    }

    /**
     * Ends the run on the router, not just the reading of it: the PID the run announced is
     * signalled, then looked for again (see [Commands.diagRun] for why a cancel is not enough).
     * Called by Stop, by leaving the screen, and by the watchdog.
     */
    fun stop() {
        if (phase != DiagPhase.RUNNING) return
        phase = DiagPhase.STOPPING
        // The run's time ends here; ending it on the router takes another second or more.
        endedAt = now()
        val id = runId
        val prog = runProgram ?: return
        val pidLine = announced
        val reading = job
        scope.launch {
            // Stop can come before the PID line has; it is the first thing the run prints.
            val p = withTimeoutOrNull(PID_WAIT_MS) { pidLine.await() }
            var check = if (p != null) endOnRouter(p, prog, id) else StopCheck.UNCONFIRMED
            // With the process gone the stream ends by itself, after the summary ping prints on
            // SIGINT. This is for one that has not noticed.
            withTimeoutOrNull(DRAIN_MS) { reading?.join() }
            reading?.cancel()
            if (runId != id) return@launch
            // On a slow link the PID line can come after that wait. Nothing more is read now, so
            // a run that announced itself meanwhile is the last that can: it is ended all the same.
            val late = pid
            if (p == null && late != null) check = endOnRouter(late, prog, id)
            watchdog?.cancel()
            // Still dialling when the Stop gave up on it: the command never left the phone.
            if (!reached && error == null) error = UiText.res(R.string.diag_unreached)
            if (pid == null && error != null) {
                // The run never got going on the router, or its stream failed or was cut off
                // before it said it had: why is the answer.
                phase = DiagPhase.FAILED
            } else {
                stopCheck = check
                phase = DiagPhase.STOPPED
            }
        }
    }

    /** Sends [Commands.diagStop] for [p], and reads what the router found afterwards. */
    private suspend fun endOnRouter(p: Int, prog: DiagProgram, id: Int): StopCheck {
        val cmd = Commands.diagStop(p, prog)
        if (runId == id) stopCommand = cmd
        val out = try {
            session.exec(cmd, timeoutMs = 15_000).stdout
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return when (out?.lineSequence()?.map { it.trim() }?.lastOrNull { it.isNotEmpty() }) {
            "gone" -> StopCheck.GONE
            "running" -> StopCheck.STILL_RUNNING
            else -> StopCheck.UNCONFIRMED
        }
    }

    /**
     * Why a run whose stream ended without an error did not get to finish, or null when it did.
     * A stream ends just as quietly when the link drops as when its tool exits, so [link], the
     * connection it ran on, is asked: not the session's, which a reconnect may have replaced by
     * then. A ping that printed its summary was through, whatever the link did next.
     */
    private fun cutOff(t: DiagTool, link: SshConnection): UiText? =
        if (link.isConnected || (t.isPing && stats.summary != null)) null
        else UiText.res(R.string.diag_cut_off)

    /** The run as text, command first — what Copy and Share hand over. */
    fun transcript(): String = buildString {
        command?.let { append("$ ").append(it).append('\n') }
        output.forEach { append(it).append('\n') }
    }.trimEnd()

    private fun append(line: String) {
        output.add(line)
        if (output.size > MAX_LINES) output.removeRange(0, output.size - MAX_LINES)
    }

    private fun remember(target: String) {
        val next = RecentTargets.push(recents, target)
        if (next == recents) return
        recents = next
        onRecents(next)
    }

    companion object {
        val BASE_TOOLS = listOf(DiagTool.PING, DiagTool.TRACEROUTE, DiagTool.NSLOOKUP)

        /** The base tools' busybox applets: what runs before the router has been read. */
        val BASE_PROGRAMS = BASE_TOOLS.associateWith { it.busybox }

        /** The plan refreshes the package index first; System › Packages allows it as long. */
        const val PLAN_TIMEOUT_MS = 90_000L

        /** An index refresh and an install on slow flash, as System › Packages allows. */
        const val INSTALL_TIMEOUT_MS = 300_000L

        /**
         * The package manager's complaint on one line. apk: its `ERROR:`, with the package it
         * names on the next line when the error ends in a colon. opkg: the package it couldn't
         * find, which it says on stdout as it goes, or else the first of its collected errors on
         * stderr, the cause (the last only says it couldn't install). Otherwise the last thing
         * either printed.
         */
        internal fun said(result: ExecResult): String? {
            val lines = (result.stdout + "\n" + result.stderr).lines().map { it.trim() }.filter { it.isNotEmpty() }
            val error = lines.indexOfFirst { it.startsWith("ERROR") }
            if (error >= 0) {
                val head = lines[error]
                val next = lines.getOrNull(error + 1)?.takeIf { head.endsWith(":") }
                return listOfNotNull(head, next).joinToString(" ").removeSuffix(":")
            }
            lines.firstOrNull { it.startsWith("Unknown package") }?.let { return it }
            val collected = lines.indexOf("Collected errors:")
            if (collected >= 0) lines.getOrNull(collected + 1)?.let { return it.removePrefix("*").trim() }
            return lines.lastOrNull()
        }

        /**
         * How long a Stop waits for a PID line that has not arrived yet, before it moves on to
         * the drain. One that is read by the end of the drain is still signalled.
         */
        const val PID_WAIT_MS = 5_000L

        /** How long a Stop waits for the stream to end on its own once the process is gone. */
        const val DRAIN_MS = 3_000L

        const val MAX_LINES = 1_000

        /**
         * Every interface that is up, one entry per device (`wan` and `wan6` share one), the
         * ones holding a default route first — those are what a "the internet is down" run is
         * usually about.
         */
        fun sourcesOf(links: List<WanLink>): List<DiagSource> = links
            .filter { it.up && DiagTarget.validDevice(it.device) }
            .sortedBy { !it.hasDefaultRoute }
            .groupBy { it.device }
            .map { (device, on) ->
                DiagSource(
                    device = device,
                    names = on.map { it.name },
                    address = on.firstNotNullOfOrNull { it.address.ifEmpty { null } }.orEmpty(),
                )
            }
    }
}

/**
 * The targets last run against one router, newest first. Kept on the phone, never sent
 * anywhere; anything read back that is not a valid target any more is dropped, since these go
 * onto a command line.
 */
object RecentTargets {
    const val MAX = 6

    fun key(router: String) = "diag_recent:$router"

    fun push(list: List<String>, target: String): List<String> =
        (listOf(target) + list.filterNot { it.equals(target, ignoreCase = true) }).take(MAX)

    fun decode(raw: String?): List<String> = raw.orEmpty().lineSequence()
        .map { it.trim() }
        .filter { DiagTarget.check(it) is TargetCheck.Ok }
        .distinctBy { it.lowercase() }
        .take(MAX)
        .toList()

    fun encode(list: List<String>): String = list.joinToString("\n")
}
