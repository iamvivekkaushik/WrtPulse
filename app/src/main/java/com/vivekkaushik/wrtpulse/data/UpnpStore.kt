package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.Upnp
import com.vivekkaushik.wrtpulse.ops.UpnpLease
import com.vivekkaushik.wrtpulse.ops.UpnpState
import com.vivekkaushik.wrtpulse.ops.UpnpSwitches
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

/** How an Apply or a Remove ended, as the re-read after it found the router. */
data class UpnpOutcome(val tone: Tone, val message: UiText) {
    enum class Tone {
        /** The router now shows what was asked for. */
        OK,

        /** Nothing went wrong, but the router isn't as the user might expect: a device asked again. */
        NOTE,

        /** It was refused, it failed, or the router didn't get there. */
        FAILED,
    }
}

/**
 * Firewall & security › UPnP & NAT-PMP: the switches, staged like the firewall's and applied as
 * one uci batch, and the ports devices have opened, re-read every few seconds while the page is
 * open ([com.vivekkaushik.wrtpulse.ui.LiveRefresh]) and once each time the hub shows, for its row.
 *
 * miniupnpd has no dry run. The review lists the uci lines the batch will write, which is
 * what `uci changes upnpd` would show. After Apply and after a Remove, the store re-reads uci
 * and procd until miniupnpd shows the change, or says why it doesn't.
 */
class UpnpStore(
    private val session: RouterSession,
    /** Between the re-reads after a write: procd starts and stops miniupnpd on its own time. */
    private val settleStepMs: Long = 1_000,
    /** Re-reads before a write that hasn't shown is reported as not done. */
    private val settleTries: Int = 10,
) : Refreshable {

    var state by mutableStateOf<UpnpState?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set

    /** The switches as staged; null while they are as the router has them. */
    var staged by mutableStateOf<UpnpSwitches?>(null); private set

    /** How the last Apply or Remove ended. Cleared when the next one starts. */
    var outcome by mutableStateOf<UpnpOutcome?>(null); private set

    /** The mapping a Remove is running on, by its [UpnpLease.key]. */
    var removing by mutableStateOf<String?>(null); private set

    /** A client's name for a LAN address: the Clients tab's, from DHCP leases and the names given to clients. */
    var clientName: (String) -> String? = { null }

    /** Told how each Apply ended: true when the router took it, false when it didn't. */
    var afterApply: ((kept: Boolean) -> Unit)? = null

    /**
     * The read in flight, as the job that asked for it. The page's timer, a pull and the hub can
     * all ask, and while one read runs the others don't start another. A job that has been
     * cancelled no longer counts: leaving the hub mid-read must not drop the page's first read.
     */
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

    private suspend fun read(): UpnpState? = try {
        val out = session.exec(Commands.UPNP_STATE, timeoutMs = READ_TIMEOUT_MS).requireOk("read miniupnpd")
        Parsers.upnpState(out.stdout).also {
            state = it
            loaded = true
            error = null
        }
    } catch (e: SshException) {
        error = e.uiText()
        null
    }

    // ---- the switches ----

    /** The switches as the router has them. */
    fun saved(): UpnpSwitches? = state?.let { Upnp.switches(it.config) }

    /** The switches as the page shows them: staged over saved. */
    fun switches(): UpnpSwitches? = staged ?: saved()

    /** Stages [next]; back to what the router has unstages. */
    private fun stage(next: UpnpSwitches) {
        staged = next.takeIf { it != saved() }
    }

    fun setIgd(on: Boolean) { switches()?.let { stage(it.copy(igd = on)) } }

    fun setNatpmp(on: Boolean) { switches()?.let { stage(it.copy(natpmp = on)) } }

    fun setSecure(on: Boolean) { switches()?.let { stage(it.copy(secure = on)) } }

    fun revert() {
        staged = null
    }

    /** The uci lines Apply writes; empty when the router already has what the page shows. */
    fun ops(): List<String> {
        val s = state ?: return emptyList()
        val want = staged ?: return emptyList()
        return Upnp.ops(s.config, want)
    }

    /**
     * The staged change is in uci already, but only in its delta: the batch landed and the
     * commit failed (a full overlay, say). `uci show` reads the delta too, so [ops] has no line
     * left to write, and none of it is on flash. Apply then runs what the failed commit skipped,
     * the commit and the service line ([Commands.upnpCommit]). Revert drops this offer; the lines
     * stay in uci, as the page's amber line says, until something commits or reverts them.
     */
    val commitOnly: Boolean
        get() = staged != null && ops().isEmpty() && state?.uncommitted?.isNotEmpty() == true

    /**
     * Counted in uci lines, as the review lists them: one switch can take two (see [Upnp.changes]).
     * With only the commit left ([commitOnly]), the lines `uci changes upnpd` lists.
     */
    val pendingCount: Int get() = if (commitOnly) state?.uncommitted?.size ?: 0 else ops().size

    /**
     * The batch for review: each option as uci has it, then as Apply writes it. An option uci
     * doesn't have has no line to take away.
     */
    fun diffLines(): List<Pair<String, Boolean>> {
        val s = state ?: return emptyList()
        val want = staged ?: return emptyList()
        return Upnp.changes(s.config, want).flatMap { (option, value) ->
            val path = "upnpd.config.$option"
            listOfNotNull(
                Upnp.value(s.config, option)?.let { "- $path='$it'" to false },
                "+ $path='$value'" to true,
            )
        }
    }

    /**
     * The amber note: a protocol is on, staged or on the router. Until Apply, what the router
     * has still holds, so turning both off doesn't hide it yet.
     */
    fun exposes(): Boolean = switches()?.service == true || saved()?.service == true

    /**
     * Secure mode is off where a protocol is on, staged or on the router. A device can then open a
     * port to another device as well, and the note has to say so.
     */
    fun exposesOthers(): Boolean = listOfNotNull(saved(), switches()).any { it.service && !it.secure }

    // ---- applying ----

    /**
     * One batch, then re-reads until uci holds every option written, committed, and procd
     * agrees: running and started at boot when on, with a new pid if it was running already;
     * stopped and not started at boot when off. The exit code doesn't decide; the re-read does.
     * After a commit that failed, the batch is in uci's delta already, and only the commit and
     * the service line run ([commitOnly]).
     */
    suspend fun apply(): Boolean {
        val s = state ?: return false
        val want = staged ?: return true
        val ops = Upnp.ops(s.config, want)
        val onlyCommit = commitOnly
        if (ops.isEmpty() && !onlyCommit) {
            staged = null
            return true
        }
        if (applying) return false
        applying = true
        error = null
        outcome = null
        val pidBefore = s.pid.takeIf { s.running }
        val command = if (onlyCommit) Commands.upnpCommit(want.service) else Commands.upnpApply(ops, want.service)
        val diff = JournalTitles.diff(diffLines())
        journal = session.journal?.let { j ->
            j.begin(
                JournalArea.Network, UiText.res(R.string.upnp_journal_screen),
                // "UPnP" is the protocol's name; the title around it is the journal's (JournalTitles).
                if (onlyCommit) UiText.res(R.string.upnp_journal_commit_only) else JournalTitles.of(UiText.verbatim("UPnP"), diff),
                diff, listOf(command),
            )
        }?.closeOnCancel()
        try {
            val result = try {
                session.exec(command, timeoutMs = WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                // The batch may have run before the answer was lost: what uci holds now says.
                return applied(false, UpnpOutcome(UpnpOutcome.Tone.FAILED, UiText.res(R.string.upnp_outcome_exec_failed, e.uiText(), reread(want))))
            }
            var last: UpnpState? = null
            repeat(settleTries) {
                delay(settleStepMs)
                val now = read() ?: return@repeat
                last = now
                if (settled(now, want, pidBefore)) {
                    staged = null
                    return applied(true, UpnpOutcome(UpnpOutcome.Tone.OK, appliedLine(now, want)))
                }
            }
            val after = last
            // uci holding the change, committed, is what keeps it staged or not; the service is told apart.
            if (after != null && holds(after, want)) staged = null
            return applied(
                false, UpnpOutcome(UpnpOutcome.Tone.FAILED, notApplied(after, want, pidBefore, result)),
                exitCode = result.exitCode.takeUnless { result.ok },
            )
        } finally {
            applying = false
        }
    }

    /**
     * After an Apply whose answer was lost: one re-read, and what it says of uci. A change uci
     * holds, committed, is unstaged; how miniupnpd took it is only reported.
     */
    private suspend fun reread(want: UpnpSwitches): UiText {
        val now = read() ?: return UiText.res(R.string.upnp_reread_failed)
        if (!holds(now, want)) return UiText.res(R.string.upnp_reread_not_held, readBack(now))
        staged = null
        val pid = now.pid
        return when {
            !now.running -> UiText.res(R.string.upnp_reread_held_stopped, readBack(now))
            pid != null -> UiText.res(R.string.upnp_reread_held_pid, readBack(now), pid)
            else -> UiText.res(R.string.upnp_reread_held_running, readBack(now))
        }
    }

    /** The journal entry (#25) of the Apply in flight, closed by [applied]. */
    private var journal: JournalHandle? = null

    private fun applied(kept: Boolean, o: UpnpOutcome, exitCode: Int? = null): Boolean {
        outcome = o
        journal?.let {
            if (kept) it.kept(readBack = o.message, rollback = UiText.res(R.string.common_rollback_none))
            else it.failed(o.message, exitCode = exitCode)
        }
        journal = null
        afterApply?.invoke(kept)
        return kept
    }

    /**
     * uci holds every option [want] needs, and on flash: `uci show` also shows what is only
     * staged in /tmp/.uci, which a failed commit leaves there and a reboot loses.
     */
    private fun holds(now: UpnpState, want: UpnpSwitches): Boolean =
        Upnp.changes(now.config, want).isEmpty() && now.uncommitted.isEmpty()

    private fun settled(now: UpnpState, want: UpnpSwitches, pidBefore: Int?): Boolean =
        holds(now, want) &&
            now.running == want.service &&
            now.bootEnabled == want.service &&
            (!want.service || pidBefore == null || now.pid != pidBefore)

    /** "uci reads enabled='1', enable_upnp='1', …": each option as uci holds it. */
    private fun readBack(now: UpnpState): UiText =
        UiText.res(R.string.upnp_readback, commaList(Upnp.OPTIONS.map { Upnp.readBack(now.config, it) }))

    private fun appliedLine(now: UpnpState, want: UpnpSwitches): UiText {
        val pid = now.pid
        return when {
            !want.service -> UiText.res(R.string.upnp_applied_off, readBack(now))
            pid != null -> UiText.res(R.string.upnp_applied_on_pid, readBack(now), pid)
            else -> UiText.res(R.string.upnp_applied_on, readBack(now))
        }
    }

    private fun notApplied(after: UpnpState?, want: UpnpSwitches, pidBefore: Int?, result: ExecResult): UiText {
        val waited = settleTries * settleStepMs / 1000
        val exit = if (result.ok) null else said(result)?.let { UiText.res(R.string.upnp_exit_said, result.exitCode, UiText.verbatim(it)) }
            ?: UiText.res(R.string.upnp_exit, result.exitCode)
        if (after == null) {
            return withExit(UiText.res(R.string.upnp_notapplied_unread, error ?: UiText.res(R.string.common_no_answer)), exit)
        }
        val missing = Upnp.changes(after.config, want)
        if (missing.isNotEmpty()) {
            val lines = commaList(missing.map { (o, v) -> UiText.verbatim("$o='$v'") })
            return withExit(UiText.res(R.string.upnp_notapplied_missing, waited, lines, readBack(after)), exit)
        }
        // The batch landed in /tmp/.uci, which `uci show` reads too, but the commit failed (a full
        // overlay, say). The service line runs only after a commit, so miniupnpd wasn't touched.
        if (after.uncommitted.isNotEmpty()) {
            val lines = commaList(after.uncommitted.take(4).map { UiText.verbatim(it) })
            return withExit(UiText.res(R.string.upnp_notapplied_uncommitted, lines), exit)
        }
        val back = readBack(after)
        val service = when {
            want.service && !after.running -> UiText.res(R.string.upnp_notapplied_not_running, back, waited)
            want.service && pidBefore != null && after.pid == pidBefore ->
                UiText.res(R.string.upnp_notapplied_same_pid, back, waited, pidBefore)
            want.service && !after.bootEnabled -> UiText.res(R.string.upnp_notapplied_no_boot, back, waited)
            !want.service && after.running -> UiText.res(R.string.upnp_notapplied_still_running, back, waited)
            !want.service && after.bootEnabled -> UiText.res(R.string.upnp_notapplied_still_boot, back, waited)
            else -> UiText.res(R.string.upnp_notapplied_procd, back, waited)
        }
        return withExit(service, exit)
    }

    private fun withExit(head: UiText, exit: UiText?): UiText =
        if (exit == null) head else UiText.res(R.string.common_sentences_2, head, exit)

    // ---- removing a mapping ----

    /**
     * Removes [lease] with [Commands.upnpRemove], then re-reads until miniupnpd runs again with
     * a new pid, and says whether the lease file still lists the mapping. A device that asks for
     * the port again straight away is reported as such, not as a failure.
     */
    suspend fun remove(lease: UpnpLease): UpnpOutcome {
        // A second tap while one runs is turned away quietly, as apply() does: the outcome on the
        // page stays the running one's.
        if (applying) return UpnpOutcome(UpnpOutcome.Tone.FAILED, UiText.res(R.string.upnp_remove_busy))
        val s = state
            ?: return finish(UpnpOutcome(UpnpOutcome.Tone.FAILED, UiText.res(R.string.upnp_remove_unread)))
        val refusal = when {
            !s.running -> UiText.res(R.string.upnp_remove_not_running)
            s.config.leaseFile == null -> UiText.res(R.string.upnp_remove_no_file)
            !Upnp.removable(lease) -> UiText.res(R.string.upnp_remove_unsafe)
            else -> null
        }
        if (refusal != null) return finish(UpnpOutcome(UpnpOutcome.Tone.FAILED, refusal))
        applying = true
        removing = lease.key
        outcome = null
        val pidBefore = s.pid
        removeJournal = session.journal?.begin(
            JournalArea.Network, UiText.res(R.string.upnp_journal_screen),
            UiText.res(R.string.upnp_journal_remove, label(lease)),
            commands = listOf(Commands.upnpRemove(lease)),
        ).closeOnCancel()
        try {
            val result = try {
                session.exec(Commands.upnpRemove(lease), timeoutMs = REMOVE_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return finish(UpnpOutcome(UpnpOutcome.Tone.FAILED, UiText.res(R.string.upnp_remove_exec_failed, label(lease), e.uiText())))
            }
            val out = result.stdout
            return finish(
                when {
                    Commands.UPNP_NOT_RUNNING in out -> {
                        read()
                        UpnpOutcome(UpnpOutcome.Tone.NOTE, UiText.res(R.string.upnp_remove_had_stopped))
                    }
                    Commands.UPNP_GONE in out -> {
                        read()
                        UpnpOutcome(UpnpOutcome.Tone.NOTE, UiText.res(R.string.upnp_remove_gone, label(lease)))
                    }
                    Commands.UPNP_STILL_RUNNING in out -> {
                        read()
                        UpnpOutcome(UpnpOutcome.Tone.FAILED, UiText.res(R.string.upnp_remove_still_running, label(lease)))
                    }
                    Commands.UPNP_REMOVED in out -> settleRemove(lease, pidBefore)
                    // It ran to the end, but the edit printed nothing: sed failed.
                    result.ok -> {
                        read()
                        UpnpOutcome(
                            UpnpOutcome.Tone.FAILED,
                            said(result)?.let { UiText.res(R.string.upnp_remove_edit_failed_said, UiText.verbatim(it)) }
                                ?: UiText.res(R.string.upnp_remove_edit_failed),
                        )
                    }
                    else -> settleUnknown(lease, pidBefore, result)
                }
            )
        } finally {
            applying = false
            removing = null
        }
    }

    /** The journal entry (#25) of the removal in flight, closed by [finish]. */
    private var removeJournal: JournalHandle? = null

    private fun finish(o: UpnpOutcome): UpnpOutcome = o.also {
        outcome = it
        removeJournal?.let { j ->
            if (o.tone == UpnpOutcome.Tone.FAILED) j.failed(o.message, exitCode = removeExit)
            else j.kept(readBack = o.message, rollback = UiText.res(R.string.common_rollback_none))
        }
        removeJournal = null
        removeExit = null
    }

    /** The exit code of a Remove that ended without its marker, for the journal: it is no longer read out of the words. */
    private var removeExit: Int? = null

    private suspend fun settleRemove(lease: UpnpLease, pidBefore: Int?): UpnpOutcome {
        repeat(settleTries) {
            delay(settleStepMs)
            val now = read() ?: return@repeat
            if (now.running && (pidBefore == null || now.pid != pidBefore)) {
                val back = now.leases.firstOrNull { it.proto == lease.proto && it.extPort == lease.extPort }
                val pid = now.pid
                return when {
                    back != null -> UpnpOutcome(
                        UpnpOutcome.Tone.NOTE,
                        UiText.res(R.string.upnp_removed_asked_again, label(lease), back.intAddr, "${back.proto} ${back.extPort}"),
                    )
                    pid != null -> UpnpOutcome(UpnpOutcome.Tone.OK, UiText.res(R.string.upnp_removed_pid, label(lease), pid))
                    else -> UpnpOutcome(UpnpOutcome.Tone.OK, UiText.res(R.string.upnp_removed, label(lease)))
                }
            }
        }
        val waited = settleTries * settleStepMs / 1000
        return UpnpOutcome(UpnpOutcome.Tone.FAILED, UiText.res(R.string.upnp_removed_not_back, label(lease), waited))
    }

    /**
     * Remove printed no marker and didn't exit cleanly: most often the link dropped mid-command
     * (JSch then gives exit -1, not an error). The router carries on, since the command ignores
     * a hang-up, so this re-reads as [settleRemove] does and says only what the lease file and
     * procd show. A line still there may never have been taken out, so it isn't put down to the
     * device asking again.
     */
    private suspend fun settleUnknown(lease: UpnpLease, pidBefore: Int?, result: ExecResult): UpnpOutcome {
        removeExit = result.exitCode
        val lost = UiText.res(R.string.upnp_lost, result.exitCode)
        fun withLost(rest: UiText) = UiText.res(R.string.common_sentences_2, lost, rest)
        var last: UpnpState? = null
        repeat(settleTries) {
            delay(settleStepMs)
            val now = read() ?: return@repeat
            last = now
            if (now.running && (pidBefore == null || now.pid != pidBefore)) {
                val pid = now.pid
                return if (now.leases.none { it.key == lease.key }) {
                    UpnpOutcome(
                        UpnpOutcome.Tone.OK,
                        if (pid != null) UiText.res(R.string.upnp_lost_removed_pid, label(lease), lost, pid)
                        else UiText.res(R.string.upnp_lost_removed, label(lease), lost),
                    )
                } else {
                    UpnpOutcome(
                        UpnpOutcome.Tone.FAILED,
                        withLost(
                            if (pid != null) UiText.res(R.string.upnp_lost_still_listed_pid, pid, label(lease))
                            else UiText.res(R.string.upnp_lost_still_listed, label(lease))
                        ),
                    )
                }
            }
        }
        val after = last ?: return UpnpOutcome(
            UpnpOutcome.Tone.FAILED,
            withLost(UiText.res(R.string.upnp_lost_unread, error ?: UiText.res(R.string.common_no_answer))),
        )
        val waited = settleTries * settleStepMs / 1000
        val listed = after.leases.any { it.key == lease.key }
        val rest = when {
            after.running && listed -> UiText.res(R.string.upnp_lost_same_pid_listed, waited, "${after.pid}", label(lease))
            after.running -> UiText.res(R.string.upnp_lost_same_pid_gone, waited, "${after.pid}", label(lease))
            listed -> UiText.res(R.string.upnp_lost_stopped_listed, waited, label(lease))
            else -> UiText.res(R.string.upnp_lost_stopped_gone, waited, label(lease))
        }
        return UpnpOutcome(UpnpOutcome.Tone.FAILED, withLost(rest))
    }

    /** A mapping as the outcome names it: `TCP 8080 → 192.168.1.5:80`, the same in every language. */
    private fun label(lease: UpnpLease) = "${lease.proto} ${lease.extPort} → ${lease.intAddr}:${lease.intPort}"

    /** A list inside a sentence, folded through [R.string.common_list_comma]. */
    private fun commaList(items: List<UiText>): UiText =
        items.reduceOrNull { a, b -> UiText.res(R.string.common_list_comma, a, b) } ?: UiText.verbatim("")

    // ---- miniupnpd itself ----

    /** The package the install offer names, by the router's firewall; fw4 until the first read says. */
    fun packageName(): String = Upnp.packageFor(state?.fw4 ?: true)

    /** What installing miniupnpd would take, for the consent dialog. */
    suspend fun planInstall(): InstallPlan {
        val pkg = packageName()
        return try {
            val out = session.exec(Commands.upnpPlan(pkg), timeoutMs = PLAN_TIMEOUT_MS)
            Parsers.installPlan(Parsers.sections(out.stdout), pkg = pkg)
        } catch (e: SshException) {
            InstallPlan("opkg", emptyList(), null, UiText.res(R.string.common_failed, e.uiText()))
        }
    }

    /**
     * Runs the install the user approved, then re-reads: miniupnpd has to be on the router now,
     * not just a clean exit. It turns nothing on; the re-read says whether an older config did.
     */
    /** Journaled (#25) as an install; the body is [installRun]. */
    suspend fun install(): Outcome =
        session.journal.action(
            JournalArea.System, UiText.res(R.string.upnp_journal_screen),
            UiText.res(R.string.upnp_journal_install, packageName()), listOf(Commands.upnpInstall(packageName())),
        ) { installRun() }

    private suspend fun installRun(): Outcome {
        if (applying) return Outcome.notSent(failed(UiText.res(R.string.upnp_install_busy)))
        applying = true
        try {
            val pkg = packageName()
            val result = try {
                session.exec(Commands.upnpInstall(pkg), timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return Outcome.failed(failed(e.uiText()))
            }
            val after = read() ?: return Outcome.failed(
                failed(UiText.res(R.string.upnp_install_reread_failed, error ?: UiText.res(R.string.common_no_answer))),
            )
            if (!after.installed) {
                return Outcome.failed(
                    failed(said(result)?.let { UiText.verbatim(it) } ?: UiText.res(R.string.upnp_install_missing, result.exitCode)),
                    exitCode = result.exitCode.takeUnless { result.ok },
                )
            }
            val at = after.binPath.orEmpty()
            return Outcome.done(
                if (after.running) UiText.res(R.string.upnp_installed_running, at) else UiText.res(R.string.upnp_installed_off, at)
            )
        } finally {
            applying = false
        }
    }

    private fun failed(why: UiText) = UiText.res(R.string.common_failed, why)

    /** What a command said about itself, on one line: apk's "ERROR: …" and the like. */
    private fun said(result: ExecResult): String? =
        result.stderr.ifBlank { result.stdout }.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("wrtpulse-") }
            .joinToString(" ").takeLast(240).ifEmpty { null }

    companion object {
        const val READ_TIMEOUT_MS = 20_000L
        const val WRITE_TIMEOUT_MS = 60_000L

        /** The stop waits up to 5 s for the daemon to go; the rest is margin. */
        const val REMOVE_TIMEOUT_MS = 45_000L
        const val PLAN_TIMEOUT_MS = 90_000L
        const val INSTALL_TIMEOUT_MS = 300_000L
    }
}
