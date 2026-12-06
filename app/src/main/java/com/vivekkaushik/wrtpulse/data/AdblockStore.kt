package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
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
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How a switch, an allow or a report ended, as the re-read after it found the router. */
data class AdblockOutcome(val task: Task, val tone: Tone, val message: UiText) {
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
    var error by mutableStateOf<UiText?>(null); private set

    /** adblock's last DNS report, while `adb_report` is on and one has been built. */
    var report by mutableStateOf<AdblockReport?>(null); private set

    /** The report has been asked for since the store was made, so "no report" means none, not not yet. */
    var reportRead by mutableStateOf(false); private set
    var reportError by mutableStateOf<UiText?>(null); private set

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
        error = e.uiText()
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

        data class Failed(val message: UiText) : ReportAnswer
    }

    /** Runs `report json` and keeps what it brought back; a refusal keeps the report there was. Under [reportLock]. */
    private suspend fun readReport(): ReportAnswer {
        val answer = try {
            val out = session.exec(Commands.ADBLOCK_REPORT, timeoutMs = REPORT_TIMEOUT_MS)
            if (out.exitCode == 1 && out.stdout.isBlank()) ReportAnswer.Refused
            else ReportAnswer.Read(Parsers.adblockReport(out.stdout))
        } catch (e: SshException) {
            ReportAnswer.Failed(e.uiText())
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
        val s = state ?: return finish(AdblockOutcome.Task.SWITCH, FAILED, UiText.res(R.string.adblock_not_read))
        val want = if (on) AdblockSwitch.RESUME else AdblockSwitch.SUSPEND
        val word = Adblock.reads(s.runtime)
        val refusal = when {
            applying -> UiText.res(R.string.adblock_busy)
            !s.installed -> UiText.res(R.string.adblock_not_installed)
            s.status == AdblockStatus.PROCESSING -> UiText.res(R.string.adblock_switch_building)
            Adblock.switchFor(s) != want ->
                if (on) UiText.res(R.string.adblock_switch_nothing_resume, word)
                else UiText.res(R.string.adblock_switch_nothing_suspend, word)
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
                JournalArea.Network, UiText.res(R.string.adblock_journal_screen),
                UiText.res(if (on) R.string.adblock_journal_on else R.string.adblock_journal_off),
                commands = listOf(Commands.adblockSwitch(want)),
            ).closeOnCancel()
            val result = try {
                session.exec(Commands.adblockSwitch(want), timeoutMs = SWITCH_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return finish(AdblockOutcome.Task.SWITCH, FAILED, UiText.res(if (on) R.string.adblock_switch_lost_resume else R.string.adblock_switch_lost_suspend, e.uiText()))
            }
            if (!result.ok) {
                // The init's own refusal: exit 1, nothing printed, while another adblock run is alive.
                val now = read()
                if (now?.status == target) return finish(AdblockOutcome.Task.SWITCH, OK, switched(now, on))
                val refused = said(result)?.let {
                    UiText.res(
                        if (on) R.string.adblock_switch_refused_said_resume else R.string.adblock_switch_refused_said_suspend,
                        result.exitCode, UiText.verbatim(it),
                    )
                } ?: UiText.res(if (on) R.string.adblock_switch_refused_resume else R.string.adblock_switch_refused_suspend, result.exitCode)
                val reads = now?.let { UiText.res(R.string.adblock_it_reads, Adblock.reads(it.runtime)) }
                    ?: UiText.res(R.string.adblock_reread_failed, errorText())
                return finish(
                    AdblockOutcome.Task.SWITCH, FAILED,
                    UiText.res(R.string.common_sentences_2, refused, reads),
                    exitCode = result.exitCode,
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
                        UiText.res(if (on) R.string.adblock_switch_error_resume else R.string.adblock_switch_error_suspend),
                    )
                    else -> Unit
                }
            }
            val waited = waitedMs / 1000
            val after = last
            return when {
                after == null ->
                    finish(AdblockOutcome.Task.SWITCH, FAILED, UiText.res(if (on) R.string.adblock_switch_lost_reread_resume else R.string.adblock_switch_lost_reread_suspend, errorText()))
                on && after.status == AdblockStatus.PROCESSING -> finish(
                    AdblockOutcome.Task.SWITCH, NOTE,
                    UiText.res(R.string.adblock_switch_still_resuming, waited.toInt(), Adblock.reads(after.runtime)),
                )
                else -> finish(
                    AdblockOutcome.Task.SWITCH, FAILED,
                    UiText.res(R.string.adblock_switch_not_there, waited.toInt(), Adblock.reads(after.runtime), target.word),
                )
            }
        } finally {
            applying = false
            work = null
        }
    }

    private fun switched(now: AdblockState, on: Boolean): UiText {
        val dns = now.runtime?.dns?.let { UiText.verbatim(it) } ?: UiText.res(R.string.adblock_the_dns_server)
        return if (on) {
            Adblock.names(now.runtime)?.let { UiText.plural(R.plurals.adblock_switched_on_names, Adblock.count(it), Adblock.grouped(it), dns) }
                ?: UiText.res(R.string.adblock_switched_on, dns)
        } else {
            UiText.res(R.string.adblock_switched_off, dns)
        }
    }

    /** The read's error for a sentence, or that there was no answer. */
    private fun errorText(): UiText = error ?: UiText.res(R.string.common_no_answer)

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
        val s = state ?: return finish(AdblockOutcome.Task.ALLOW, FAILED, UiText.res(R.string.adblock_not_read))
        val word = Adblock.reads(s.runtime)
        val refusal = when {
            applying -> UiText.res(R.string.adblock_busy)
            !s.installed -> UiText.res(R.string.adblock_not_installed)
            s.status == AdblockStatus.PAUSED -> UiText.res(R.string.adblock_allow_suspended)
            s.status == AdblockStatus.PROCESSING -> UiText.res(R.string.adblock_allow_building)
            s.status != AdblockStatus.ENABLED -> UiText.res(R.string.adblock_allow_not_blocking, word)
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
                    JournalArea.Network, UiText.res(R.string.adblock_journal_screen), UiText.res(R.string.adblock_journal_allow, domain),
                    diff = listOf("+ $domain"), commands = listOf(Commands.adblockAllow(file, domain)),
                ).closeOnCancel()
                session.exec(Commands.adblockAllow(file, domain), timeoutMs = ALLOW_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return finish(AdblockOutcome.Task.ALLOW, FAILED, UiText.res(R.string.adblock_allow_lost, domain, e.uiText()))
            }
            var now = read()
                ?: return finish(AdblockOutcome.Task.ALLOW, FAILED, UiText.res(R.string.adblock_allow_lost_reread, errorText()))
            // The re-read lists the file's first 2000 lines; the script read the name back from all of it.
            val readBack = result.stdout.lines().any { it.trim() == Commands.ADBLOCK_LISTED }
            if (domain !in now.allowlist && !readBack) {
                return finish(
                    AdblockOutcome.Task.ALLOW, FAILED,
                    said(result)?.let { UiText.res(R.string.adblock_allow_not_listed_said, file, domain, UiText.verbatim(it)) }
                        ?: UiText.res(R.string.adblock_allow_not_listed, file, domain, result.exitCode),
                    exitCode = result.exitCode,
                )
            }
            val listed = if (listedBefore) UiText.res(R.string.adblock_allow_listed_before, domain, file)
            else UiText.res(R.string.adblock_allow_listed, file, domain)
            if (!result.ok) {
                return finish(
                    AdblockOutcome.Task.ALLOW, NOTE,
                    UiText.res(R.string.adblock_allow_reload_refused, listed, result.exitCode),
                )
            }
            work = AdblockWork.RELOADING
            var sawProcessing = false
            var reread = 0
            repeat(reloadTries) {
                when (now.status) {
                    AdblockStatus.PROCESSING -> sawProcessing = true
                    AdblockStatus.ENABLED -> if (sawProcessing || (before != null && now.runtime?.lastRun.let { it != null && it != before })) {
                        return finish(AdblockOutcome.Task.ALLOW, OK, allowed(domain, listed, now))
                    }
                    AdblockStatus.ERROR -> return finish(
                        AdblockOutcome.Task.ALLOW, FAILED,
                        UiText.res(R.string.adblock_allow_reload_error, listed),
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
                    UiText.res(R.string.adblock_allow_reload_unread, listed, errorText()),
                )
            }
            val waited = (reloadTries * reloadStepMs / 1000).toInt()
            return finish(
                AdblockOutcome.Task.ALLOW, NOTE,
                if (sawProcessing || now.status != AdblockStatus.ENABLED) {
                    UiText.res(R.string.adblock_allow_still_reloading, listed, waited, Adblock.reads(now.runtime))
                } else {
                    Adblock.clock(before)?.let { UiText.res(R.string.adblock_allow_no_reload_from, listed, waited, it) }
                        ?: UiText.res(R.string.adblock_allow_no_reload, listed, waited)
                },
            )
        } finally {
            applying = false
            work = null
        }
    }

    /** "Allowed x. <listed>, and adblock reloaded[ at 21:42][ with 76,412 names]." */
    private fun allowed(domain: String, listed: UiText, now: AdblockState): UiText {
        val at = Adblock.clock(now.runtime?.lastRun)
        val names = Adblock.names(now.runtime)
        return when {
            at != null && names != null ->
                UiText.plural(R.plurals.adblock_allow_ok_at_names, Adblock.count(names), domain, listed, at, Adblock.grouped(names))
            at != null -> UiText.res(R.string.adblock_allow_ok_at, domain, listed, at)
            names != null -> UiText.plural(R.plurals.adblock_allow_ok_names, Adblock.count(names), domain, listed, Adblock.grouped(names))
            else -> UiText.res(R.string.adblock_allow_ok, domain, listed)
        }
    }

    // ---- the report ----

    /**
     * Builds a new DNS report ([Commands.ADBLOCK_REPORT_GEN]) and reads it. It only makes sense
     * while `adb_report` is on and tcpdump is there to capture; adblock's init refuses it while
     * another adblock instance runs.
     */
    suspend fun buildReport(): AdblockOutcome {
        val s = state ?: return finish(AdblockOutcome.Task.REPORT, FAILED, UiText.res(R.string.adblock_not_read))
        val refusal = when {
            applying -> UiText.res(R.string.adblock_busy)
            !s.installed -> UiText.res(R.string.adblock_not_installed)
            !s.reportsOn -> UiText.res(R.string.adblock_report_off)
            !s.tcpdump -> UiText.res(R.string.adblock_report_no_tcpdump)
            s.status == AdblockStatus.PROCESSING -> UiText.res(R.string.adblock_report_building)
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
                return finish(AdblockOutcome.Task.REPORT, FAILED, UiText.res(R.string.adblock_report_lost, e.uiText()))
            }
            if (!result.ok) {
                read()
                return finish(
                    AdblockOutcome.Task.REPORT, FAILED,
                    said(result)?.let { UiText.res(R.string.adblock_report_refused_said, result.exitCode, UiText.verbatim(it)) }
                        ?: UiText.res(R.string.adblock_report_refused, result.exitCode),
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
                finish(AdblockOutcome.Task.REPORT, FAILED, UiText.res(R.string.adblock_report_unread, answer.message))
            ReportAnswer.Refused -> finish(AdblockOutcome.Task.REPORT, NOTE, UiText.res(R.string.adblock_report_print_refused))
            is ReportAnswer.Read -> answer.report?.let { r ->
                finish(
                    AdblockOutcome.Task.REPORT, OK,
                    UiText.plural(
                        R.plurals.adblock_report_built, Adblock.count(r.total),
                        Adblock.window(r, state?.now?.substringBefore(' ')), Adblock.grouped(r.total),
                    ),
                )
            } ?: finish(AdblockOutcome.Task.REPORT, NOTE, UiText.res(R.string.adblock_report_none))
        }
    }

    // ---- adblock itself ----

    /** What installing adblock would take, for the consent dialog. */
    suspend fun planInstall(): InstallPlan = try {
        val out = session.exec(Commands.ADBLOCK_PLAN, timeoutMs = PLAN_TIMEOUT_MS)
        Parsers.installPlan(Parsers.sections(out.stdout), pkg = Adblock.PACKAGE)
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, UiText.res(R.string.common_failed, e.uiText()))
    }

    /**
     * Runs the install the user approved, then re-reads: adblock has to be on the router now,
     * not just a clean exit. Its postinst starts it, so the re-read usually finds it building.
     * Refused, with nothing run, when a fresh read finds a blocker there already: the page
     * offers the install only without one, but its dialog can stay open across a re-read.
     */
    /** Journaled (#25) from the install command on: the checks before it send nothing. */
    suspend fun install(): Outcome = installRun().also { outcome ->
        journal?.judge(outcome)
        journal = null
    }

    private suspend fun installRun(): Outcome {
        if (applying) return Outcome.notSent(failed(UiText.res(R.string.adblock_install_busy)))
        applying = true
        work = AdblockWork.INSTALLING
        try {
            val before = read() ?: return Outcome.notSent(failed(UiText.res(R.string.adblock_install_reread_first, errorText())))
            if (before.installed) return Outcome.notSent(failed(UiText.res(R.string.adblock_install_there)))
            if (before.anyBlocker) {
                return Outcome.notSent(failed(UiText.res(R.string.adblock_install_other, Adblock.otherBlockers(before))))
            }
            journal = session.journal?.begin(
                JournalArea.System, UiText.res(R.string.adblock_journal_screen), UiText.res(R.string.adblock_journal_install),
                commands = listOf(Commands.ADBLOCK_INSTALL),
            ).closeOnCancel()
            val result = try {
                session.exec(Commands.ADBLOCK_INSTALL, timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return Outcome.failed(failed(e.uiText()))
            }
            val after = read() ?: return Outcome.failed(failed(UiText.res(R.string.adblock_install_reread_failed, errorText())))
            if (!after.installed) {
                return Outcome.failed(
                    failed(said(result)?.let { UiText.verbatim(it) } ?: UiText.res(R.string.adblock_install_missing, result.exitCode)),
                    exitCode = result.exitCode,
                )
            }
            val reads = Adblock.reads(after.runtime)
            return Outcome.done(
                when (after.status) {
                    AdblockStatus.ENABLED -> UiText.res(R.string.adblock_installed_blocking, reads)
                    AdblockStatus.PROCESSING, AdblockStatus.NONE -> UiText.res(R.string.adblock_installed_building, reads)
                    else -> UiText.res(R.string.adblock_installed_other, reads)
                },
            )
        } finally {
            applying = false
            work = null
        }
    }

    private fun failed(why: UiText) = UiText.res(R.string.common_failed, why)

    /** The journal entry (#25) of the switch, allow or install in flight; [finish] closes the first two. */
    private var journal: JournalHandle? = null

    /** [exitCode] is the router's, when the failure has one: the journal keeps it beside the words. */
    private fun finish(task: AdblockOutcome.Task, tone: AdblockOutcome.Tone, message: UiText, exitCode: Int? = null): AdblockOutcome =
        AdblockOutcome(task, tone, message).also {
            outcome = it
            journal?.let { j ->
                when (tone) {
                    AdblockOutcome.Tone.FAILED -> j.failed(message, exitCode = exitCode)
                    else -> j.kept(readBack = message, rollback = UiText.res(R.string.common_rollback_none))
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
        val NOT_ENABLED: UiText = UiText.res(R.string.adblock_not_enabled)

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
