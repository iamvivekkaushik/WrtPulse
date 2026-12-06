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
import com.vivekkaushik.wrtpulse.ops.Upnp
import com.vivekkaushik.wrtpulse.ops.UpnpLease
import com.vivekkaushik.wrtpulse.ops.UpnpState
import com.vivekkaushik.wrtpulse.ops.UpnpSwitches
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

/** How an Apply or a Remove ended, as the re-read after it found the router. */
data class UpnpOutcome(val tone: Tone, val message: String) {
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
    var error by mutableStateOf<String?>(null); private set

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
        error = e.message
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
        journal = session.journal?.begin(
            JournalArea.Network, "Network › UPnP & NAT-PMP",
            if (onlyCommit) "UPnP: commit what uci already holds" else JournalTitles.of("UPnP", diff), diff, listOf(command),
        ).closeOnCancel()
        try {
            val result = try {
                session.exec(command, timeoutMs = WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                // The batch may have run before the answer was lost: what uci holds now says.
                return applied(false, UpnpOutcome(UpnpOutcome.Tone.FAILED, "Couldn't apply: ${e.message}. ${reread(want)}"))
            }
            var last: UpnpState? = null
            repeat(settleTries) {
                delay(settleStepMs)
                val now = read() ?: return@repeat
                last = now
                if (settled(now, want, pidBefore)) {
                    staged = null
                    return applied(true, UpnpOutcome(UpnpOutcome.Tone.OK, "Applied. ${appliedLine(now, want)}"))
                }
            }
            val after = last
            // uci holding the change, committed, is what keeps it staged or not; the service is told apart.
            if (after != null && holds(after, want)) staged = null
            return applied(false, UpnpOutcome(UpnpOutcome.Tone.FAILED, notApplied(after, want, pidBefore, result)))
        } finally {
            applying = false
        }
    }

    /**
     * After an Apply whose answer was lost: one re-read, and what it says of uci. A change uci
     * holds, committed, is unstaged; how miniupnpd took it is only reported.
     */
    private suspend fun reread(want: UpnpSwitches): String {
        val now = read() ?: return "The router couldn't be re-read either, so the change stays staged."
        if (!holds(now, want)) return "Re-read: ${readBack(now)}, so the change didn't land and stays staged."
        staged = null
        val daemon = if (now.running) "miniupnpd runs" + (now.pid?.let { " as pid $it" } ?: "") else "miniupnpd isn't running"
        return "Re-read: ${readBack(now)}, so uci has the change; $daemon."
    }

    /** The journal entry (#25) of the Apply in flight, closed by [applied]. */
    private var journal: JournalHandle? = null

    private fun applied(kept: Boolean, o: UpnpOutcome): Boolean {
        outcome = o
        journal?.let { if (kept) it.kept(readBack = o.message, rollback = "none armed") else it.failed(o.message) }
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

    private fun readBack(now: UpnpState): String =
        "uci reads " + Upnp.OPTIONS.joinToString(", ") { Upnp.readBack(now.config, it) }

    private fun appliedLine(now: UpnpState, want: UpnpSwitches): String =
        if (want.service) {
            "${readBack(now)}; miniupnpd is running" + (now.pid?.let { " (pid $it)" } ?: "") + " and starts at boot."
        } else {
            "${readBack(now)}; miniupnpd is stopped and no longer starts at boot."
        }

    private fun notApplied(after: UpnpState?, want: UpnpSwitches, pidBefore: Int?, result: ExecResult): String {
        val waited = settleTries * settleStepMs / 1000
        val exit = if (result.ok) "" else " The command exited ${result.exitCode}" + (said(result)?.let { ": $it" } ?: ".")
        if (after == null) return "The batch ran, but the router couldn't be re-read: $error.$exit"
        val missing = Upnp.changes(after.config, want)
        if (missing.isNotEmpty()) {
            return "After $waited s, uci still doesn't hold " +
                missing.joinToString(", ") { (o, v) -> "$o='$v'" } + ": ${readBack(after)}.$exit"
        }
        // The batch landed in /tmp/.uci, which `uci show` reads too, but the commit failed (a full
        // overlay, say). The service line runs only after a commit, so miniupnpd wasn't touched.
        if (after.uncommitted.isNotEmpty()) {
            return "uci holds the lines but didn't commit them: uci changes upnpd still lists " +
                after.uncommitted.take(4).joinToString(", ") + ". Nothing is on flash, so a reboot loses " +
                "them, and miniupnpd wasn't touched.$exit"
        }
        val service = when {
            want.service && !after.running ->
                "miniupnpd isn't running. It may have exited at start: logread -e miniupnpd says why"
            want.service && pidBefore != null && after.pid == pidBefore ->
                "miniupnpd still runs as pid $pidBefore, so it didn't restart and hasn't loaded the change"
            want.service && !after.bootEnabled -> "miniupnpd runs, but rc.d doesn't start it at boot"
            !want.service && after.running -> "miniupnpd is still running"
            !want.service && after.bootEnabled -> "miniupnpd is stopped, but rc.d still starts it at boot"
            else -> "procd doesn't agree yet"
        }
        return "${readBack(after)}, but after $waited s $service.$exit"
    }

    // ---- removing a mapping ----

    /**
     * Removes [lease] with [Commands.upnpRemove], then re-reads until miniupnpd runs again with
     * a new pid, and says whether the lease file still lists the mapping. A device that asks for
     * the port again straight away is reported as such, not as a failure.
     */
    suspend fun remove(lease: UpnpLease): UpnpOutcome {
        // A second tap while one runs is turned away quietly, as apply() does: the outcome on the
        // page stays the running one's.
        if (applying) return UpnpOutcome(UpnpOutcome.Tone.FAILED, "Another change is still running.")
        val s = state
            ?: return finish(UpnpOutcome(UpnpOutcome.Tone.FAILED, "The router hasn't been read yet."))
        val refusal = when {
            !s.running -> "miniupnpd isn't running, so no port is open to remove."
            s.config.leaseFile == null -> "upnpd has no lease file, so there is no mapping to remove."
            !Upnp.removable(lease) -> "This mapping's fields aren't ones the app will put in a command."
            else -> null
        }
        if (refusal != null) return finish(UpnpOutcome(UpnpOutcome.Tone.FAILED, refusal))
        applying = true
        removing = lease.key
        outcome = null
        val pidBefore = s.pid
        removeJournal = session.journal?.begin(
            JournalArea.Network, "Network › UPnP & NAT-PMP",
            "Remove mapping ${lease.proto} ${lease.extPort} → ${lease.intAddr}:${lease.intPort}",
            commands = listOf(Commands.upnpRemove(lease)),
        ).closeOnCancel()
        try {
            val result = try {
                session.exec(Commands.upnpRemove(lease), timeoutMs = REMOVE_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return finish(UpnpOutcome(UpnpOutcome.Tone.FAILED, "Couldn't remove ${label(lease)}: ${e.message}"))
            }
            val out = result.stdout
            return finish(
                when {
                    Commands.UPNP_NOT_RUNNING in out -> {
                        read()
                        UpnpOutcome(UpnpOutcome.Tone.NOTE, "miniupnpd had stopped, so no port was open and nothing was changed.")
                    }
                    Commands.UPNP_GONE in out -> {
                        read()
                        UpnpOutcome(
                            UpnpOutcome.Tone.NOTE,
                            "${label(lease)} was already gone from the lease file: it expired, or the device closed it. " +
                                "Nothing was restarted.",
                        )
                    }
                    Commands.UPNP_STILL_RUNNING in out -> {
                        read()
                        UpnpOutcome(
                            UpnpOutcome.Tone.FAILED,
                            "miniupnpd was still running 5 s after the stop, so ${label(lease)} was left in the " +
                                "lease file, and miniupnpd was started again.",
                        )
                    }
                    Commands.UPNP_REMOVED in out -> settleRemove(lease, pidBefore)
                    // It ran to the end, but the edit printed nothing: sed failed.
                    result.ok -> {
                        read()
                        UpnpOutcome(
                            UpnpOutcome.Tone.FAILED,
                            "The lease file couldn't be edited" + (said(result)?.let { ": $it" } ?: ".") +
                                " miniupnpd was started again either way.",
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
            if (o.tone == UpnpOutcome.Tone.FAILED) j.failed(o.message) else j.kept(readBack = o.message, rollback = "none armed")
        }
        removeJournal = null
    }

    private suspend fun settleRemove(lease: UpnpLease, pidBefore: Int?): UpnpOutcome {
        repeat(settleTries) {
            delay(settleStepMs)
            val now = read() ?: return@repeat
            if (now.running && (pidBefore == null || now.pid != pidBefore)) {
                val back = now.leases.firstOrNull { it.proto == lease.proto && it.extPort == lease.extPort }
                return if (back == null) {
                    UpnpOutcome(
                        UpnpOutcome.Tone.OK,
                        "Removed ${label(lease)}. miniupnpd restarted" + (now.pid?.let { " (pid $it)" } ?: "") +
                            " and its lease file no longer lists it.",
                    )
                } else {
                    UpnpOutcome(
                        UpnpOutcome.Tone.NOTE,
                        "Removed ${label(lease)}, and miniupnpd restarted, but ${back.intAddr} has asked for " +
                            "${back.proto} ${back.extPort} again.",
                    )
                }
            }
        }
        val waited = settleTries * settleStepMs / 1000
        return UpnpOutcome(
            UpnpOutcome.Tone.FAILED,
            "${label(lease)} is out of the lease file, but after $waited s miniupnpd isn't running again: " +
                "logread -e miniupnpd says why.",
        )
    }

    /**
     * Remove printed no marker and didn't exit cleanly: most often the link dropped mid-command
     * (JSch then gives exit -1, not an error). The router carries on, since the command ignores
     * a hang-up, so this re-reads as [settleRemove] does and says only what the lease file and
     * procd show. A line still there may never have been taken out, so it isn't put down to the
     * device asking again.
     */
    private suspend fun settleUnknown(lease: UpnpLease, pidBefore: Int?, result: ExecResult): UpnpOutcome {
        val lost = "Remove didn't report back (exit ${result.exitCode}): the link may have dropped mid-command."
        var last: UpnpState? = null
        repeat(settleTries) {
            delay(settleStepMs)
            val now = read() ?: return@repeat
            last = now
            if (now.running && (pidBefore == null || now.pid != pidBefore)) {
                val pid = now.pid?.let { " (pid $it)" } ?: ""
                return if (now.leases.none { it.key == lease.key }) {
                    UpnpOutcome(
                        UpnpOutcome.Tone.OK,
                        "Removed ${label(lease)}. $lost The re-read shows miniupnpd running again$pid and its " +
                            "lease file no longer lists it.",
                    )
                } else {
                    UpnpOutcome(
                        UpnpOutcome.Tone.FAILED,
                        "$lost miniupnpd runs again$pid, but its lease file still lists ${label(lease)}.",
                    )
                }
            }
        }
        val after = last ?: return UpnpOutcome(UpnpOutcome.Tone.FAILED, "$lost The router couldn't be re-read: $error.")
        val waited = settleTries * settleStepMs / 1000
        val daemon = when {
            after.running -> "miniupnpd still runs as pid ${after.pid}, so it didn't restart"
            else -> "miniupnpd isn't running (logread -e miniupnpd says why)"
        }
        val file = if (after.leases.any { it.key == lease.key }) "still lists" else "no longer lists"
        return UpnpOutcome(UpnpOutcome.Tone.FAILED, "$lost After $waited s, $daemon, and the lease file $file ${label(lease)}.")
    }

    private fun label(lease: UpnpLease) = "${lease.proto} ${lease.extPort} → ${lease.intAddr}:${lease.intPort}"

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
            InstallPlan("opkg", emptyList(), null, "Failed: ${e.message}")
        }
    }

    /**
     * Runs the install the user approved, then re-reads: miniupnpd has to be on the router now,
     * not just a clean exit. It turns nothing on; the re-read says whether an older config did.
     */
    /** Journaled (#25) as an install; the body is [installRun]. */
    suspend fun install(): String =
        session.journal.action(JournalArea.System, "Network › UPnP & NAT-PMP", "Install ${packageName()}", listOf(Commands.upnpInstall(packageName()))) { installRun() }

    private suspend fun installRun(): String {
        if (applying) return "Failed: another change is still running."
        applying = true
        try {
            val pkg = packageName()
            val result = try {
                session.exec(Commands.upnpInstall(pkg), timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return "Failed: ${e.message}"
            }
            val after = read() ?: return "Failed: the install ran, but re-reading the router failed: $error"
            if (!after.installed) {
                return "Failed: " + (said(result) ?: "miniupnpd still isn't on the router (exit ${result.exitCode}).")
            }
            return "Installed — miniupnpd is at ${after.binPath}. " +
                if (after.running) "It is running, with the settings an older /etc/config/upnpd had."
                else "It stays off until a switch here is applied."
        } finally {
            applying = false
        }
    }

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
