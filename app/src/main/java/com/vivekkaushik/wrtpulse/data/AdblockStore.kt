package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Adblock
import com.vivekkaushik.wrtpulse.ops.AdblockReport
import com.vivekkaushik.wrtpulse.ops.AdblockState
import com.vivekkaushik.wrtpulse.ops.AdblockStatus
import com.vivekkaushik.wrtpulse.ops.AdblockSwitch
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DomainCheck
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.Parsers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How a switch, an allow or a report ended, as the re-read after it found the router. */
data class AdblockOutcome(val task: Task, val tone: Tone, val message: String) {
    /** Which card says it. */
    enum class Task { SWITCH, ALLOW, REPORT }

    enum class Tone {
        /** The router now shows what was asked for. */
        OK,

        /** Nothing went wrong, but it isn't finished or isn't what the user might expect. */
        NOTE,

        /** It was refused, it failed, or the router didn't get there. */
        FAILED,
    }
}

/** What the store is waiting on now. */
enum class AdblockWork { SUSPENDING, RESUMING, ALLOWING, RELOADING, REPORTING, INSTALLING }

/**
 * Network › DNS ad-blocking: adblock's status, read every few seconds while the page is open
 * ([com.vivekkaushik.wrtpulse.ui.LiveRefresh]) and once each time the hub shows, for its card;
 * its last DNS report, read on open and on a pull; its switch; and its allowlist.
 *
 * adblock's suspend, resume and reload have no dry run, and its init only hands procd an
 * instance and returns. So after each, the store re-reads the status until it shows the change,
 * or says why it doesn't. A clean exit is never taken as done.
 */
class AdblockStore(
    private val session: RouterSession,
    /** Between the re-reads after a suspend or resume. */
    private val settleStepMs: Long = 1_000,
    /** Re-reads after a suspend or resume. The DNS restart in either can take adblock up to 30 s. */
    private val switchTries: Int = 60,
    /** Between the re-reads after a reload, and after a resume that reads as building. */
    private val reloadStepMs: Long = 2_000,
    /**
     * Re-reads after a reload: it fetches the feeds again and rebuilds the list. A resume that
     * reads as building gets as long in all: adblock 4.2's resume rebuilds the list too.
     */
    private val reloadTries: Int = 90,
) : Refreshable {

    var state by mutableStateOf<AdblockState?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    /** adblock's last DNS report, while `adb_report` is on and one has been built. */
    var report by mutableStateOf<AdblockReport?>(null); private set

    /** The report has been asked for since the store was made, so "no report" means none, not not yet. */
    var reportRead by mutableStateOf(false); private set
    var reportError by mutableStateOf<String?>(null); private set

    var work by mutableStateOf<AdblockWork?>(null); private set

    /** How the last switch, allow or report ended. Cleared when the next one starts. */
    var outcome by mutableStateOf<AdblockOutcome?>(null); private set

    /** The address this app reaches the router at: AdGuard Home's page is there when it listens on all of them. */
    val routerHost: String get() = session.target.host

    /**
     * The read in flight, as the job that asked for it. The page's timer, a pull and the hub can
     * all ask, and while one read runs the others don't start another. A job that has been
     * cancelled no longer counts: leaving the hub mid-read must not drop the page's first read.
     */
    private var reading: Job? = null

    /** One `report json` at a time: the page's reads skip while one runs; Build waits for it, then reads again. */
    private val reportLock = Mutex()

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

    private suspend fun read(): AdblockState? = try {
        val out = session.exec(Commands.ADBLOCK_STATE, timeoutMs = READ_TIMEOUT_MS).requireOk("read adblock")
        Parsers.adblockState(out.stdout).also {
            state = it
            loaded = true
            error = null
        }
    } catch (e: SshException) {
        error = e.message
        null
    }

    /**
     * The last DNS report, while `adb_report` is on: on open and on a pull, never on the timer,
     * because `report json` runs the whole of adblock.sh. While another adblock instance runs,
     * adblock's init refuses it, and the report there was stays.
     */
    suspend fun loadReport() {
        val s = state ?: return
        if (!s.installed || !s.reportsOn) {
            report = null
            reportRead = true
            return
        }
        if (applying || !reportLock.tryLock()) return
        try {
            readReport()
        } finally {
            reportLock.unlock()
        }
    }

    /** What one `report json` brought back. */
    private sealed interface ReportAnswer {
        data class Read(val report: AdblockReport?) : ReportAnswer

        /** adblock's init refused it: exit 1 and nothing printed, while another adblock run is alive. */
        data object Refused : ReportAnswer

        data class Failed(val message: String?) : ReportAnswer
    }

    /** Runs `report json` and keeps what it brought back; a refusal keeps the report there was. Under [reportLock]. */
    private suspend fun readReport(): ReportAnswer {
        val answer = try {
            val out = session.exec(Commands.ADBLOCK_REPORT, timeoutMs = REPORT_TIMEOUT_MS)
            if (out.exitCode == 1 && out.stdout.isBlank()) ReportAnswer.Refused
            else ReportAnswer.Read(Parsers.adblockReport(out.stdout))
        } catch (e: SshException) {
            ReportAnswer.Failed(e.message)
        }
        when (answer) {
            is ReportAnswer.Read -> {
                report = answer.report
                reportRead = true
                reportError = null
            }
            ReportAnswer.Refused -> {
                reportRead = true
                reportError = null
            }
            is ReportAnswer.Failed -> reportError = answer.message
        }
        return answer
    }

    // ---- the switch ----

    /**
     * Turns blocking off with adblock's suspend, or back on with its resume, then re-reads until
     * adblock's status shows it: paused, or enabled. A resume that reads as building gets a
     * reload's wait, and one still building after it ends in a note, not a failure. Refused,
     * with nothing run, when the status gives the switch nothing to do, while adblock builds its
     * lists, and when rc.d doesn't start adblock, since its init script then ignores both.
     */
    suspend fun setBlocking(on: Boolean): AdblockOutcome {
        val s = state ?: return finish(AdblockOutcome.Task.SWITCH, FAILED, "The router hasn't been read yet.")
        val want = if (on) AdblockSwitch.RESUME else AdblockSwitch.SUSPEND
        val word = s.runtime?.statusWord ?: s.status.word
        val refusal = when {
            applying -> "Another change is still running."
            !s.installed -> "adblock isn't installed."
            s.status == AdblockStatus.PROCESSING -> "adblock is building its lists. The switch works again once it is done."
            Adblock.switchFor(s) != want ->
                if (on) "adblock isn't suspended (it reads $word), so there is nothing to resume."
                else "adblock isn't blocking (it reads $word), so there is nothing to suspend."
            !s.bootEnabled -> NOT_ENABLED
            else -> null
        }
        if (refusal != null) return finish(AdblockOutcome.Task.SWITCH, FAILED, refusal)
        val target = if (on) AdblockStatus.ENABLED else AdblockStatus.PAUSED
        applying = true
        work = if (on) AdblockWork.RESUMING else AdblockWork.SUSPENDING
        outcome = null
        try {
            journal = session.journal?.begin(
                JournalArea.Network, "Network › DNS ad-blocking", if (on) "Ad blocking on (resume)" else "Ad blocking off (suspend)",
                commands = listOf(Commands.adblockSwitch(want)),
            ).closeOnCancel()
            val result = try {
                session.exec(Commands.adblockSwitch(want), timeoutMs = SWITCH_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return finish(AdblockOutcome.Task.SWITCH, FAILED, "Couldn't ${want.action} adblock: ${e.message}")
            }
            if (!result.ok) {
                // The init's own refusal: exit 1, nothing printed, while another adblock run is alive.
                val now = read()
                if (now?.status == target) return finish(AdblockOutcome.Task.SWITCH, OK, switched(now, on))
                return finish(
                    AdblockOutcome.Task.SWITCH, FAILED,
                    "adblock's init script refused the ${want.action} (exit ${result.exitCode})" +
                        (said(result)?.let { ": $it" } ?: ", as it does while another adblock run is going") +
                        ". " + (now?.let { "It reads ${it.runtime?.statusWord ?: it.status.word}." } ?: "The router couldn't be re-read: $error."),
                )
            }
            // adblock 4.2's resume runs f_main again, as a reload does: it rebuilds the whole list,
            // from its backups by default, and reads running until that is done. So while a resume
            // reads as building, it gets a reload's wait in all, at a reload's pace.
            val switchWaitMs = switchTries * settleStepMs
            val buildWaitMs = maxOf(switchWaitMs, reloadTries * reloadStepMs)
            var last: AdblockState? = null
            var waitedMs = 0L
            while (true) {
                val building = on && last?.status == AdblockStatus.PROCESSING
                val limitMs = if (building) buildWaitMs else switchWaitMs
                if (waitedMs >= limitMs) break
                val stepMs = minOf(if (building) reloadStepMs else settleStepMs, limitMs - waitedMs)
                delay(stepMs)
                waitedMs += stepMs
                val now = read() ?: continue
                last = now
                when (now.status) {
                    target -> return finish(AdblockOutcome.Task.SWITCH, OK, switched(now, on))
                    AdblockStatus.ERROR -> return finish(
                        AdblockOutcome.Task.SWITCH, FAILED,
                        "adblock's ${want.action} ended in an error, and it isn't blocking: logread -e adblock says why.",
                    )
                    else -> Unit
                }
            }
            val waited = waitedMs / 1000
            val after = last
            return when {
                after == null ->
                    finish(AdblockOutcome.Task.SWITCH, FAILED, "The ${want.action} ran, but the router couldn't be re-read: $error.")
                on && after.status == AdblockStatus.PROCESSING -> finish(
                    AdblockOutcome.Task.SWITCH, NOTE,
                    "After $waited s adblock was still resuming (it reads ${after.runtime?.statusWord ?: after.status.word}); " +
                        "pull to refresh to see it finish.",
                )
                else -> finish(
                    AdblockOutcome.Task.SWITCH, FAILED,
                    "After $waited s adblock still reads ${after.runtime?.statusWord ?: after.status.word}, not ${target.word}. " +
                        "logread -e adblock says why.",
                )
            }
        } finally {
            applying = false
            work = null
        }
    }

    private fun switched(now: AdblockState, on: Boolean): String {
        val dns = now.runtime?.dns ?: "the DNS server"
        return if (on) {
            "Blocking is on: adblock reads back enabled" +
                (Adblock.names(now.runtime)?.let { ", with ${Adblock.grouped(it)} names" } ?: "") + ". It restarted $dns with its list."
        } else {
            "Blocking is off: adblock reads back paused. It restarted $dns without its list, until the next reload, " +
                "reboot or this switch."
        }
    }

    // ---- the allowlist ----

    /**
     * Puts [raw] on adblock's allowlist and reloads adblock ([Commands.adblockAllow]). Then it
     * re-reads the allowlist, which has to list the name, and adblock's status until the reload
     * has run: enabled again, after processing or with a newer last run.
     *
     * Only while adblock is blocking: a reload ends a suspend, and while adblock is building
     * its lists the init refuses one.
     */
    suspend fun allow(raw: String): AdblockOutcome {
        val domain = when (val c = Adblock.checkDomain(raw, state?.let { Adblock.lettersOnlyTld(it) } ?: false)) {
            is DomainCheck.Ok -> c.domain
            is DomainCheck.Bad -> return finish(AdblockOutcome.Task.ALLOW, FAILED, c.reason)
        }
        val s = state ?: return finish(AdblockOutcome.Task.ALLOW, FAILED, "The router hasn't been read yet.")
        val word = s.runtime?.statusWord ?: s.status.word
        val refusal = when {
            applying -> "Another change is still running."
            !s.installed -> "adblock isn't installed."
            s.status == AdblockStatus.PAUSED ->
                "Blocking is suspended. Turn it on first: the reload that takes the name in would end the suspend anyway."
            s.status == AdblockStatus.PROCESSING -> "adblock is building its lists, and would refuse a reload now. Try again once it is done."
            s.status != AdblockStatus.ENABLED -> "adblock isn't blocking (it reads $word), so there's no list to take the name out of."
            !s.bootEnabled -> NOT_ENABLED
            else -> null
        }
        if (refusal != null) return finish(AdblockOutcome.Task.ALLOW, FAILED, refusal)
        val file = Adblock.allowlistFor(s)
        val before = s.runtime?.lastRun
        val listedBefore = domain in s.allowlist
        applying = true
        work = AdblockWork.ALLOWING
        outcome = null
        try {
            val result = try {
                journal = session.journal?.begin(
                    JournalArea.Network, "Network › DNS ad-blocking", "Allow $domain past ad blocking",
                    diff = listOf("+ $domain"), commands = listOf(Commands.adblockAllow(file, domain)),
                ).closeOnCancel()
                session.exec(Commands.adblockAllow(file, domain), timeoutMs = ALLOW_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return finish(AdblockOutcome.Task.ALLOW, FAILED, "Couldn't allow $domain: ${e.message}")
            }
            var now = read()
                ?: return finish(AdblockOutcome.Task.ALLOW, FAILED, "The command ran, but the router couldn't be re-read: $error.")
            // The re-read lists the file's first 2000 lines; the script read the name back from all of it.
            val readBack = result.stdout.lines().any { it.trim() == Commands.ADBLOCK_LISTED }
            if (domain !in now.allowlist && !readBack) {
                return finish(
                    AdblockOutcome.Task.ALLOW, FAILED,
                    "$file still doesn't list $domain" + (said(result)?.let { ": $it" } ?: " (exit ${result.exitCode})") + ".",
                )
            }
            val listed = if (listedBefore) "$domain was already in $file" else "$file lists $domain"
            if (!result.ok) {
                return finish(
                    AdblockOutcome.Task.ALLOW, NOTE,
                    "$listed, but adblock's init script refused the reload (exit ${result.exitCode}), as it does while " +
                        "another adblock run is going. The name is let through from adblock's next reload.",
                )
            }
            work = AdblockWork.RELOADING
            var sawProcessing = false
            var reread = 0
            repeat(reloadTries) {
                when (now.status) {
                    AdblockStatus.PROCESSING -> sawProcessing = true
                    AdblockStatus.ENABLED -> if (sawProcessing || (before != null && now.runtime?.lastRun.let { it != null && it != before })) {
                        return finish(
                            AdblockOutcome.Task.ALLOW, OK,
                            "Allowed $domain. $listed, and adblock reloaded" +
                                (Adblock.clock(now.runtime?.lastRun)?.let { " at $it" } ?: "") +
                                (Adblock.names(now.runtime)?.let { " with ${Adblock.grouped(it)} names" } ?: "") + ".",
                        )
                    }
                    AdblockStatus.ERROR -> return finish(
                        AdblockOutcome.Task.ALLOW, FAILED,
                        "$listed, but adblock's reload ended in an error and it isn't blocking: logread -e adblock says why.",
                    )
                    else -> Unit
                }
                delay(reloadStepMs)
                read()?.let {
                    now = it
                    reread++
                }
            }
            if (reread == 0) {
                return finish(
                    AdblockOutcome.Task.ALLOW, NOTE,
                    "$listed, but the router couldn't be re-read while adblock reloaded: $error. Pull to refresh to see how it went.",
                )
            }
            val waited = reloadTries * reloadStepMs / 1000
            return finish(
                AdblockOutcome.Task.ALLOW, NOTE,
                if (sawProcessing || now.status != AdblockStatus.ENABLED) {
                    "$listed. After $waited s adblock was still reloading (it reads " +
                        "${now.runtime?.statusWord ?: now.status.word}); pull to refresh to see it finish."
                } else {
                    "$listed, but after $waited s adblock still shows its last run" +
                        (Adblock.clock(before)?.let { " from $it" } ?: "") + ": the reload hasn't run, and the name is let " +
                        "through from the next one. logread -e adblock says why."
                },
            )
        } finally {
            applying = false
            work = null
        }
    }

    // ---- the report ----

    /**
     * Builds a new DNS report ([Commands.ADBLOCK_REPORT_GEN]) and reads it. It only makes sense
     * while `adb_report` is on and tcpdump is there to capture; adblock's init refuses it while
     * another adblock instance runs.
     */
    suspend fun buildReport(): AdblockOutcome {
        val s = state ?: return finish(AdblockOutcome.Task.REPORT, FAILED, "The router hasn't been read yet.")
        val refusal = when {
            applying -> "Another change is still running."
            !s.installed -> "adblock isn't installed."
            !s.reportsOn -> "adblock's DNS report is off (adb_report), so there is no capture to build one from."
            !s.tcpdump -> "tcpdump isn't installed, so adblock has captured nothing to build a report from."
            s.status == AdblockStatus.PROCESSING -> "adblock is building its lists, and would refuse a report now. Try again once it is done."
            else -> null
        }
        if (refusal != null) return finish(AdblockOutcome.Task.REPORT, FAILED, refusal)
        applying = true
        work = AdblockWork.REPORTING
        outcome = null
        try {
            val result = try {
                session.exec(Commands.ADBLOCK_REPORT_GEN, timeoutMs = REPORT_GEN_TIMEOUT_MS)
            } catch (e: SshException) {
                return finish(AdblockOutcome.Task.REPORT, FAILED, "Couldn't build a report: ${e.message}")
            }
            if (!result.ok) {
                read()
                return finish(
                    AdblockOutcome.Task.REPORT, FAILED,
                    "adblock's init script refused the report (exit ${result.exitCode})" +
                        (said(result)?.let { ": $it." } ?: ", as it does while another adblock run is going."),
                )
            }
        } finally {
            applying = false
            work = null
        }
        read()
        // The page's own report read may still be running from before Build: wait for it, then
        // read the report this run built.
        return when (val answer = reportLock.withLock { readReport() }) {
            is ReportAnswer.Failed ->
                finish(AdblockOutcome.Task.REPORT, FAILED, "The report was built, but reading it failed: ${answer.message}")
            ReportAnswer.Refused -> finish(
                AdblockOutcome.Task.REPORT, NOTE,
                "The report was built, but adblock's init script refused to print it (exit 1), as it does while " +
                    "another adblock run is going. Pull to refresh once it is done.",
            )
            is ReportAnswer.Read -> answer.report?.let { r ->
                finish(
                    AdblockOutcome.Task.REPORT, OK,
                    "Report built: ${Adblock.window(r, state?.now?.substringBefore(' '))}, ${Adblock.grouped(r.total)} queries.",
                )
            } ?: finish(
                AdblockOutcome.Task.REPORT, NOTE,
                "adblock built no report: tcpdump hasn't captured a lookup with an answer yet.",
            )
        }
    }

    // ---- adblock itself ----

    /** What installing adblock would take, for the consent dialog. */
    suspend fun planInstall(): InstallPlan = try {
        val out = session.exec(Commands.ADBLOCK_PLAN, timeoutMs = PLAN_TIMEOUT_MS)
        Parsers.installPlan(Parsers.sections(out.stdout), pkg = Adblock.PACKAGE)
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, "Failed: ${e.message}")
    }

    /**
     * Runs the install the user approved, then re-reads: adblock has to be on the router now,
     * not just a clean exit. Its postinst starts it, so the re-read usually finds it building.
     * Refused, with nothing run, when a fresh read finds a blocker there already: the page
     * offers the install only without one, but its dialog can stay open across a re-read.
     */
    /** Journaled (#25) from the install command on: the checks before it send nothing. */
    suspend fun install(): String = installRun().also { msg ->
        journal?.judge(msg)
        journal = null
    }

    private suspend fun installRun(): String {
        if (applying) return "Failed: another change is still running."
        applying = true
        work = AdblockWork.INSTALLING
        try {
            val before = read() ?: return "Failed: re-reading the router first failed: $error"
            if (before.installed) return "Failed: adblock is on the router already."
            if (before.anyBlocker) {
                return "Failed: this router has " + listOfNotNull(
                    "AdGuard Home".takeIf { before.aghPresent },
                    Adblock.LEAN.takeIf { before.lean },
                    Adblock.FAST.takeIf { before.fast },
                ).joinToString(" and ") + " already, and the app doesn't add a second blocker."
            }
            journal = session.journal?.begin(JournalArea.System, "Network › DNS ad-blocking", "Install adblock", commands = listOf(Commands.ADBLOCK_INSTALL)).closeOnCancel()
            val result = try {
                session.exec(Commands.ADBLOCK_INSTALL, timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return "Failed: ${e.message}"
            }
            val after = read() ?: return "Failed: the install ran, but re-reading the router failed: $error"
            if (!after.installed) {
                return "Failed: " + (said(result) ?: "adblock still isn't on the router (exit ${result.exitCode}).")
            }
            return "Installed — adblock reads ${after.runtime?.statusWord ?: after.status.word}. " +
                when (after.status) {
                    AdblockStatus.ENABLED -> "It is blocking now."
                    AdblockStatus.PROCESSING, AdblockStatus.NONE ->
                        "It fetches its default feeds and builds its list, then restarts the DNS server with it."
                    else -> "This page says what it does next."
                }
        } finally {
            applying = false
            work = null
        }
    }

    /** The journal entry (#25) of the switch, allow or install in flight; [finish] closes the first two. */
    private var journal: JournalHandle? = null

    private fun finish(task: AdblockOutcome.Task, tone: AdblockOutcome.Tone, message: String): AdblockOutcome =
        AdblockOutcome(task, tone, message).also {
            outcome = it
            journal?.let { j ->
                when (tone) {
                    AdblockOutcome.Tone.FAILED -> j.failed(message)
                    else -> j.kept(readBack = message, rollback = "none armed")
                }
            }
            journal = null
        }

    /** What a command said about itself, on one line: apk's "ERROR: …" and the like. */
    private fun said(result: ExecResult): String? =
        result.stderr.ifBlank { result.stdout }.lines().map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ").takeLast(240).ifEmpty { null }

    companion object {
        private val OK = AdblockOutcome.Tone.OK
        private val NOTE = AdblockOutcome.Tone.NOTE
        private val FAILED = AdblockOutcome.Tone.FAILED

        /** Why a write is refused while rc.d doesn't start adblock. */
        const val NOT_ENABLED =
            "rc.d doesn't start adblock, and its init script ignores suspend, resume and reload until it does: " +
                "/etc/init.d/adblock enable."

        const val READ_TIMEOUT_MS = 20_000L
        const val REPORT_TIMEOUT_MS = 60_000L
        const val SWITCH_TIMEOUT_MS = 30_000L
        const val ALLOW_TIMEOUT_MS = 30_000L

        /** `report gen` reads every pcap file in the ring with tcpdump and sorts the lot. */
        const val REPORT_GEN_TIMEOUT_MS = 300_000L
        const val PLAN_TIMEOUT_MS = 90_000L
        const val INSTALL_TIMEOUT_MS = 300_000L
    }
}
