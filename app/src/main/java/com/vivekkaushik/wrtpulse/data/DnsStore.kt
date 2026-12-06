package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DiagTarget
import com.vivekkaushik.wrtpulse.ops.Dns
import com.vivekkaushik.wrtpulse.ops.DnsDraft
import com.vivekkaushik.wrtpulse.ops.DnsLookup
import com.vivekkaushik.wrtpulse.ops.DnsMode
import com.vivekkaushik.wrtpulse.ops.DnsPreset
import com.vivekkaushik.wrtpulse.ops.DnsState
import com.vivekkaushik.wrtpulse.ops.DnsSteps
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.TargetCheck
import com.vivekkaushik.wrtpulse.ops.TargetKind
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How an Apply ended, as the re-read and the lookup after it found the router. */
data class DnsOutcome(val ok: Boolean, val message: UiText)

/**
 * Internet & WAN › DNS: which resolvers dnsmasq asks. The ISP's (each uplink's `peerdns`), a
 * custom pair (`peerdns '0'` and a `dns` list on the uplinks), or DNS over HTTPS through
 * https-dns-proxy, which rewrites dnsmasq's `server` and `noresolv` itself; the app leaves dhcp
 * to it, and its stop is what puts dnsmasq back. One draft, staged like every uci change, and
 * applied as one batch with Review & Apply.
 *
 * No dry run: neither netifd nor https-dns-proxy has one. The review lists every line and
 * every service step instead. After Apply the store re-reads until uci, the service, dnsmasq's
 * options and the resolv file show the change, then asks dnsmasq for a name, and goes by that.
 */
class DnsStore(
    private val session: RouterSession,
    /** Where Apply runs: the app's scope, so leaving the page doesn't cut off its re-read. */
    private val scope: CoroutineScope,
    /** Between the re-reads after Apply. A PPPoE uplink can redial on a network reload. */
    private val settleStepMs: Long = 2_000,
    private val settleTries: Int = 10,
) : Refreshable {

    var state by mutableStateOf<DnsState?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set

    /** The staged draft; null while nothing is staged. */
    var staged by mutableStateOf<DnsDraft?>(null); private set

    var outcome by mutableStateOf<DnsOutcome?>(null); private set

    /** The name the lookup card asks for. */
    var lookupName by mutableStateOf("openwrt.org")

    var lookingUp by mutableStateOf(false); private set
    var lookup by mutableStateOf<DnsLookup?>(null); private set

    /** The auto-snapshot hook, as the other staging stores have it; a failure here stops the apply. */
    var beforeApply: (suspend () -> Unit)? = null

    /** Told how each Apply ended. */
    var afterApply: ((kept: Boolean) -> Unit)? = null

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

    private suspend fun read(): DnsState? = try {
        val out = session.exec(Commands.DNS_STATE, timeoutMs = READ_TIMEOUT_MS).requireOk("read dns")
        Dns.state(out.stdout).also {
            state = it
            loaded = true
            error = null
            // A staged draft the router now matches has nothing left to apply.
            staged?.let { d -> if (Dns.steps(it, d).isEmpty) staged = null }
        }
    } catch (e: SshException) {
        error = e.uiText()
        null
    }

    // ---- the draft ----

    /** The page as it shows: staged over saved. */
    fun draft(): DnsDraft? = staged ?: state?.let { Dns.saved(it) }

    private fun stage(d: DnsDraft) {
        val s = state ?: return
        staged = if (Dns.steps(s, d).isEmpty) null else d
    }

    fun edit(change: (DnsDraft) -> DnsDraft) {
        if (applying) return
        draft()?.let { stage(change(it)) }
    }

    /** Stages the start of a chosen but stopped https-dns-proxy, as the health card offers. */
    fun stageStart() {
        if (applying || staged != null) return
        state?.takeIf { Dns.startPending(it) }?.let { stage(Dns.saved(it)) }
    }

    fun setMode(mode: DnsMode) {
        if (mode == DnsMode.OTHER) return
        edit { d ->
            val s = state
            // DNS over HTTPS with nothing set yet picks the proxy's own first provider, or Cloudflare.
            if (mode == DnsMode.DOH && d.doh == null && s != null && s.doh.isEmpty()) d.copy(mode = mode, doh = DnsPreset.CLOUDFLARE)
            else d.copy(mode = mode)
        }
    }

    fun pickPreset(p: DnsPreset) = edit { Dns.withPreset(it, p) }

    fun revert() {
        if (applying) return
        staged = null
    }

    fun steps(): DnsSteps? {
        val s = state ?: return null
        val d = staged ?: return null
        return Dns.steps(s, d)
    }

    /** The pending bar's count: each uci line and each service step. */
    val pendingCount: Int get() = steps()?.count ?: 0

    fun problems(): List<UiText> {
        val s = state ?: return emptyList()
        val d = staged ?: return emptyList()
        return Dns.problems(s, d)
    }

    // ---- applying ----

    /**
     * Runs [Commands.dnsApply], then re-reads until [Dns.missing] is empty, then asks dnsmasq
     * for [DEFAULT_NAME] (not the name typed for Run test, which may not exist). The exit code
     * doesn't decide; the re-read and the lookup do.
     */
    suspend fun apply(): Boolean {
        val s = state ?: return false
        val d = staged ?: return true
        val steps = Dns.steps(s, d)
        if (steps.isEmpty) {
            staged = null
            return true
        }
        if (applying || Dns.problems(s, d).isNotEmpty()) return false
        val command = try {
            Commands.dnsApply(steps)
        } catch (e: IllegalArgumentException) {
            return applied(false, UiText.res(R.string.dns_outcome_refused))
        }
        applying = true
        error = null
        outcome = null
        try {
            try {
                beforeApply?.invoke()
            } catch (e: SshException) {
                return applied(false, UiText.res(R.string.dns_outcome_snapshot_failed, e.uiText()))
            }
            val diff = JournalTitles.batch(steps.ops)
            // The title is the journal's own wording (JournalTitles); the screen and subject are ours.
            journal = session.journal?.let { j ->
                j.begin(
                    JournalArea.Network, UiText.res(R.string.dns_journal_screen),
                    JournalTitles.of(UiText.res(R.string.dns_journal_subject), diff), diff, Commands.dnsApplyShown(steps),
                )
            }?.closeOnCancel()
            val result = try {
                if (steps.ops.isEmpty()) session.exec(command, timeoutMs = WRITE_TIMEOUT_MS)
                else session.execWithInput(command, Commands.dnsBatch(steps.ops), timeoutMs = WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return applied(false, UiText.res(R.string.dns_outcome_exec_failed, e.uiText()))
            }
            var last: DnsState? = null
            for (i in 0 until settleTries) {
                if (i > 0) delay(settleStepMs)
                val now = read() ?: continue
                last = now
                if (Dns.missing(now, d, steps.commits).isEmpty()) {
                    staged = null
                    // A fixed name: whether Apply took can't hang on a name typed for Run test.
                    val test = runLookup(DEFAULT_NAME)
                    val message = if (test == null) UiText.res(R.string.dns_outcome_applied, readBack(now))
                    else UiText.res(R.string.dns_outcome_applied_then, readBack(now), Dns.lookupLine(test), test.name)
                    return applied(test?.ok != false, message)
                }
            }
            val after = last
            val exit = when {
                result.ok -> null
                else -> said(result)?.let { UiText.res(R.string.dns_outcome_exit_said, result.exitCode, it) }
                    ?: UiText.res(R.string.dns_outcome_exit, result.exitCode)
            }
            val exitCode = if (result.ok) null else result.exitCode
            if (after == null) {
                val head = UiText.res(R.string.dns_outcome_reread_failed, error ?: UiText.res(R.string.dns_value_unknown))
                return applied(false, withExit(head, exit), exitCode)
            }
            // uci holding the lines decides whether the draft stays staged; the service is told apart.
            if (Dns.netOps(after, d).isEmpty() && Dns.dohOps(after, d).isEmpty()) staged = null
            val waited = ((settleTries - 1) * settleStepMs / 1000).toInt()
            val missing = Dns.missing(after, d, steps.commits).reduceOrNull { a, b -> UiText.res(R.string.common_list_semicolon, a, b) }
                ?: UiText.res(R.string.dns_value_unknown)
            return applied(false, withExit(UiText.res(R.string.dns_outcome_not_applied, waited, missing), exit), exitCode)
        } finally {
            applying = false
        }
    }

    fun startApply(): Deferred<Boolean> {
        val done = CompletableDeferred<Boolean>()
        scope.launch { done.complete(apply()) }
        return done
    }

    /** The journal entry (#25) of the Apply in flight, closed by [applied]. */
    private var journal: JournalHandle? = null

    /** [exitCode] is the router's, when the command that failed gave one: the journal keeps it beside the words. */
    private fun applied(kept: Boolean, message: UiText, exitCode: Int? = null): Boolean {
        outcome = DnsOutcome(kept, message)
        journal?.let {
            if (kept) it.kept(readBack = message, rollback = UiText.res(R.string.common_rollback_none))
            else it.failed(message, exitCode = exitCode)
        }
        journal = null
        afterApply?.invoke(kept)
        return kept
    }

    private fun withExit(head: UiText, exit: UiText?): UiText =
        if (exit == null) head else UiText.res(R.string.common_sentences_2, head, exit)

    /** `dnsmasq asks 9.9.9.9, 149.112.112.112; wan peerdns '0'` — what the re-read found. */
    private fun readBack(s: DnsState): UiText {
        val (_, now) = Dns.answering(s)
        val who = if (now.isEmpty()) UiText.res(R.string.dns_readback_no_server) else Dns.commaList(now.map { it.address })
        val line = when (Dns.savedMode(s)) {
            DnsMode.DOH -> UiText.plural(R.plurals.dns_readback_doh, s.dohRunning, s.dohRunning, who)
            // Each uplink's peerdns as uci has it.
            DnsMode.CUSTOM -> UiText.res(
                R.string.dns_readback_custom, who,
                Dns.commaList(Dns.targets(s).map { "${it.name} peerdns '${it.peerdns ?: "1"}'" }),
            )
            DnsMode.ISP -> UiText.res(R.string.dns_readback_isp, who)
            DnsMode.OTHER -> UiText.res(R.string.dns_readback_other, who)
        }
        return if (s.dohInstalled && Dns.savedMode(s) != DnsMode.DOH) UiText.res(R.string.dns_readback_doh_stopped, line) else line
    }

    // ---- the lookup test ----

    private fun lookupTarget(): String {
        val c = DiagTarget.check(lookupName)
        return if (c is TargetCheck.Ok && c.kind == TargetKind.HOSTNAME) c.target else DEFAULT_NAME
    }

    /**
     * Why the typed name can't be looked up, or null when it can: no target at all ([DiagTarget]'s
     * reason), or an address where a name has to go.
     */
    fun lookupProblem(): UiText? = when (val c = DiagTarget.check(lookupName)) {
        is TargetCheck.Bad -> c.reason
        is TargetCheck.Ok -> if (c.kind != TargetKind.HOSTNAME) UiText.res(R.string.dns_lookup_not_name) else null
    }

    private suspend fun runLookup(name: String): DnsLookup? = try {
        val out = session.exec(Commands.dnsLookup(name), timeoutMs = LOOKUP_TIMEOUT_MS)
        Dns.lookup(name, out.stdout).also { lookup = it }
    } catch (e: SshException) {
        val why = if (e.message != null) e.uiText() else UiText.res(R.string.dns_lookup_no_answer)
        DnsLookup(name, emptyList(), null, why).also { lookup = it }
    }

    /** Run test: [lookupName] through dnsmasq, as clients ask it. */
    fun startLookup(): Job? {
        if (lookingUp || lookupProblem() != null) return null
        return scope.launch {
            lookingUp = true
            try {
                runLookup(lookupTarget())
            } finally {
                lookingUp = false
            }
        }
    }

    // ---- the package ----

    /** What installing https-dns-proxy would take, for the consent dialog. */
    suspend fun planInstall(): InstallPlan = try {
        val out = session.exec(Commands.dnsPlan(Dns.DOH_PACKAGE), timeoutMs = PLAN_TIMEOUT_MS)
        Parsers.installPlan(Parsers.sections(out.stdout), pkg = Dns.DOH_PACKAGE)
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, UiText.res(R.string.common_failed, e.uiText()))
    }

    /**
     * Runs the install the user approved, then re-reads. OpenWrt starts the service as it
     * installs, so what the re-read finds is said as it is: the proxy running, and which
     * resolvers dnsmasq now asks.
     */
    /** Journaled (#25) as an install; the body is [installRun]. */
    suspend fun install(): Outcome =
        session.journal.action(
            JournalArea.System, UiText.res(R.string.dns_journal_screen),
            UiText.res(R.string.dns_journal_install, Dns.DOH_PACKAGE), listOf(Commands.dnsInstall(Dns.DOH_PACKAGE)),
        ) { installRun() }

    private suspend fun installRun(): Outcome {
        // Refused before anything reached the router: the journal keeps no entry for it.
        if (applying) return Outcome.notSent(failed(UiText.res(R.string.dns_install_busy)))
        applying = true
        try {
            val result = try {
                session.exec(Commands.dnsInstall(Dns.DOH_PACKAGE), timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return Outcome.failed(failed(e.uiText()))
            }
            // The postinst start restarts dnsmasq; give it a moment before reading what it asks.
            delay(settleStepMs)
            val after = read() ?: return Outcome.failed(
                failed(UiText.res(R.string.dns_install_reread_failed, error ?: UiText.res(R.string.dns_value_unknown))),
            )
            if (!after.dohInstalled) {
                return Outcome.failed(
                    failed(said(result)?.let { UiText.verbatim(it) } ?: UiText.res(R.string.dns_install_missing, Dns.DOH_PACKAGE, result.exitCode)),
                    exitCode = result.exitCode,
                )
            }
            val (_, now) = Dns.answering(after)
            val version = after.dohVersion.orEmpty()
            if (after.dohRunning == 0) return Outcome.done(UiText.res(R.string.dns_installed_idle, version))
            val asks = now.map { UiText.res(R.string.dns_installed_server, it.address, it.source) }
                .reduceOrNull { a, b -> UiText.res(R.string.common_list_comma, a, b) }
                ?: UiText.res(R.string.dns_installed_nothing)
            return Outcome.done(UiText.res(R.string.dns_installed_running, version, asks))
        } finally {
            applying = false
        }
    }

    private fun said(result: ExecResult): String? =
        result.stderr.ifBlank { result.stdout }.lines().map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ").takeLast(240).ifEmpty { null }

    companion object {
        /** "Failed: …" around a reason. The [Outcome]'s kind carries the failure; this is only the words. */
        private fun failed(why: UiText): UiText = UiText.res(R.string.common_failed, why)

        const val DEFAULT_NAME = "openwrt.org"
        const val READ_TIMEOUT_MS = 20_000L

        /** The proxy's stop and start each restart dnsmasq; a network reload returns at once. */
        const val WRITE_TIMEOUT_MS = 60_000L
        const val LOOKUP_TIMEOUT_MS = 25_000L
        const val PLAN_TIMEOUT_MS = 90_000L
        const val INSTALL_TIMEOUT_MS = 300_000L
    }
}
