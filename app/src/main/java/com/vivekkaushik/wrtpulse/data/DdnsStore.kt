package com.vivekkaushik.wrtpulse.data

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Ddns
import com.vivekkaushik.wrtpulse.ops.DdnsChange
import com.vivekkaushik.wrtpulse.ops.DdnsDraft
import com.vivekkaushik.wrtpulse.ops.DdnsProvider
import com.vivekkaushik.wrtpulse.ops.DdnsService
import com.vivekkaushik.wrtpulse.ops.DdnsState
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.Parsers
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

/** How an Apply or an Update now ended, as the re-read after it found the router. */
data class DdnsOutcome(val ok: Boolean, val message: UiText)

/**
 * Internet & WAN › Dynamic DNS: ddns-scripts' services, staged like every uci change and
 * applied as one batch, and Update now for one of them.
 *
 * Nothing secret comes back from the router: the read blanks `password` and `update_url` there.
 * A token typed into the form lives in the staged draft until Apply sends it, on `uci batch`'s
 * stdin, never on a command line, and every line the page shows has it masked ([shownOps]).
 *
 * ddns-scripts' dry run (`-d`) isn't used: it reads only the committed config, and before
 * anything else it kills the section's running updater. The review lists the uci lines
 * instead. After Apply the store re-reads uci and the run files until every staged change
 * reads back and each enabled section's updater runs, or says what doesn't.
 */
class DdnsStore(
    private val session: RouterSession,
    /** Where Apply and Update now run: the app's scope, so leaving the page doesn't cut off their re-read. */
    private val scope: CoroutineScope,
    /** Between the re-reads after Apply: the updaters start in the background. */
    private val settleStepMs: Long = 1_000,
    private val settleTries: Int = 6,
    /** Between the re-reads after Update now: a provider can take a while to answer. */
    private val updateStepMs: Long = 2_000,
    private val updateTries: Int = 15,
) : Refreshable {

    var state by mutableStateOf<DdnsState?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set

    /** Staged changes by section, in the order they were made. */
    var staged by mutableStateOf<Map<String, DdnsChange>>(emptyMap()); private set

    /** How the last Apply ended. Cleared when the next one starts. */
    var outcome by mutableStateOf<DdnsOutcome?>(null); private set

    /** The section Update now is running for; null while none is. */
    var updating by mutableStateOf<String?>(null); private set

    /** How the last Update now ended, by section. */
    var updateOutcome by mutableStateOf<Pair<String, DdnsOutcome>?>(null); private set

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

    private suspend fun read(): DdnsState? = try {
        val out = session.exec(Commands.DDNS_STATE, timeoutMs = READ_TIMEOUT_MS).requireOk("read ddns")
        Ddns.state(out.stdout).also {
            state = it
            loaded = true
            error = null
        }
    } catch (e: SshException) {
        error = e.uiText()
        null
    }

    // ---- the services ----

    fun service(section: String): DdnsService? = state?.services?.firstOrNull { it.section == section }

    /** A section as the page shows it: staged over saved; null when it is neither. */
    fun draft(section: String): DdnsDraft? =
        (staged[section] as? DdnsChange.Upsert)?.draft ?: service(section)?.let { Ddns.saved(it) }

    fun removing(section: String): Boolean = staged[section] is DdnsChange.Remove

    /** The names this router keeps registered ([Ddns.endpointHosts]); empty before the first read. */
    fun endpointHosts(): List<String> = state?.let { Ddns.endpointHosts(it.services) }.orEmpty()

    /** New sections staged, which the list shows after the router's. */
    fun added(): List<DdnsDraft> = staged.values.filterIsInstance<DdnsChange.Upsert>().map { it.draft }.filter { it.isNew }

    private fun taken(): Set<String> = state?.services.orEmpty().map { it.section }.toSet() + staged.keys

    private fun put(section: String, change: DdnsChange?) {
        staged = LinkedHashMap(staged).apply { if (change == null) remove(section) else put(section, change) }
    }

    /** Stages [d]; an existing section edited back to what the router has unstages. */
    private fun stage(d: DdnsDraft) {
        val svc = service(d.section)
        put(d.section, if (!d.isNew && svc != null && Ddns.saved(svc) == d) null else DdnsChange.Upsert(d))
    }

    /** Stages a new service and returns its section. */
    fun addNew(provider: DdnsProvider = DdnsProvider.DUCKDNS): String? {
        val s = state ?: return null
        if (applying) return null
        val section = Ddns.newSection(taken(), provider)
        put(section, DdnsChange.Upsert(Ddns.blank(s, section, provider)))
        return section
    }

    fun edit(section: String, change: (DdnsDraft) -> DdnsDraft) {
        if (applying) return
        val d = draft(section) ?: return
        stage(change(d))
    }

    /**
     * Another provider for a new service. Its section is named after the provider, so it moves
     * (`duckdns` → `cloudflare`); the new name is returned. An existing section keeps its provider.
     */
    fun setProvider(section: String, provider: DdnsProvider): String {
        val d = draft(section) ?: return section
        if (!d.isNew || applying || d.provider == provider) return section
        val next = Ddns.newSection(taken() - section, provider)
        val moved = d.copy(section = next, provider = provider, zone = "", username = "", url = "")
        staged = LinkedHashMap<String, DdnsChange>().apply {
            staged.forEach { (k, v) -> if (k == section) put(next, DdnsChange.Upsert(moved)) else put(k, v) }
        }
        return next
    }

    fun toggle(section: String) = edit(section) { it.copy(on = !it.on) }

    /** Stages the section's removal; a new one is simply dropped. */
    fun remove(section: String) {
        if (applying) return
        val d = draft(section) ?: return
        put(section, if (d.isNew) null else DdnsChange.Remove(section))
    }

    fun unstage(section: String) {
        if (applying) return
        put(section, null)
    }

    fun revert() {
        if (applying) return
        staged = emptyMap()
    }

    /** The batch with the password in it: only Apply sends it, and only on stdin. */
    private fun batch(): List<String> {
        val s = state ?: return emptyList()
        return Ddns.ops(s, staged.values)
    }

    /** The uci lines Apply writes, as every screen shows them: the password masked. */
    fun shownOps(): List<String> = Ddns.shown(batch())

    /** Changed services, as the pending bar counts them. */
    val pendingCount: Int get() = state?.let { s -> staged.values.count { Ddns.ops(s, it).isNotEmpty() } } ?: 0

    /** Apply enables rc.d: a service will be on. */
    fun enablesBoot(): Boolean = state?.let { Ddns.turnsOn(it, staged.values) } ?: false

    fun problems(section: String): List<UiText> {
        val s = state ?: return emptyList()
        val d = (staged[section] as? DdnsChange.Upsert)?.draft ?: return emptyList()
        return Ddns.problems(s, d)
    }

    /** Why the staged changes can't be applied, each named by its section; empty when they can. */
    fun problems(): List<UiText> = staged.keys.flatMap { sec -> problems(sec).map { UiText.res(R.string.ddns_problem_named, sec, it) } }

    // ---- applying ----

    /**
     * One batch, on stdin, then re-reads until uci holds every change committed, each enabled
     * section's updater runs and each one switched off or removed doesn't. The exit code doesn't
     * decide; the re-read does.
     */
    suspend fun apply(): Boolean {
        val s = state ?: return false
        if (staged.isEmpty()) return true
        val ops = batch()
        if (ops.isEmpty()) {
            staged = emptyMap()
            return true
        }
        if (applying || updating != null || problems().isNotEmpty()) return false
        val enable = Ddns.turnsOn(s, staged.values)
        val command = try {
            Commands.ddnsApply(ops, enable)
        } catch (e: IllegalArgumentException) {
            return applied(false, UiText.res(R.string.ddns_outcome_refused))
        }
        val want = expect(s, staged.values)
        applying = true
        error = null
        outcome = null
        try {
            try {
                beforeApply?.invoke()
            } catch (e: SshException) {
                return applied(false, UiText.res(R.string.ddns_outcome_snapshot_failed, e.uiText()))
            }
            // The journal (#25) gets the batch as the page shows it, password and URL masked, and
            // the typed secrets themselves to mask anywhere else.
            val diff = JournalTitles.batch(shownOps())
            journal = session.journal?.let { j ->
                j.begin(
                    JournalArea.Network, UiText.res(R.string.ddns_journal_screen),
                    JournalTitles.of(UiText.res(R.string.ddns_title), diff), diff,
                    Commands.ddnsApplyShown(ops, enable),
                    secrets = staged.values.filterIsInstance<DdnsChange.Upsert>().flatMap { listOf(it.draft.secret, it.draft.url) },
                )
            }?.closeOnCancel()
            val result = try {
                session.execWithInput(command, Commands.ddnsBatch(ops), timeoutMs = WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return applied(false, UiText.res(R.string.ddns_outcome_exec_failed, e.uiText()))
            }
            var last: DdnsState? = null
            for (i in 0 until settleTries) {
                if (i > 0) delay(settleStepMs)
                val now = read() ?: continue
                last = now
                if (missing(now, want).isEmpty()) {
                    staged = emptyMap()
                    return applied(true, UiText.res(R.string.ddns_outcome_applied, appliedLine(now, want)))
                }
            }
            val after = last
            // uci holding the change decides whether it stays staged; the updater is told apart.
            if (after != null && uciMissing(after, want).isEmpty()) staged = emptyMap()
            return applied(false, notApplied(after, want, result), exitCode = result.exitCode.takeUnless { result.ok })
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

    private fun applied(kept: Boolean, message: UiText, exitCode: Int? = null): Boolean {
        outcome = DdnsOutcome(kept, message)
        journal?.let {
            if (kept) it.kept(readBack = message, rollback = UiText.res(R.string.common_rollback_none))
            else it.failed(message, exitCode = exitCode)
        }
        journal = null
        afterApply?.invoke(kept)
        return kept
    }

    /** A staged change and the options its batch writes, as Apply built them. */
    internal data class Expect(val change: DdnsChange, val options: List<Pair<String, String>>) {
        val section: String get() = change.section
        val on: Boolean get() = (change as? DdnsChange.Upsert)?.draft?.on == true
    }

    internal fun expect(s: DdnsState, staged: Collection<DdnsChange>): List<Expect> = staged.map { c ->
        Expect(c, if (c is DdnsChange.Upsert) Ddns.changes(s.services.firstOrNull { it.section == c.section }, c.draft) else emptyList())
    }

    /** What uci doesn't hold yet of [want]: each option the batch wrote, read back; removed sections gone. */
    internal fun uciMissing(now: DdnsState, want: List<Expect>): List<UiText> = buildList {
        want.forEach { e ->
            val svc = now.services.firstOrNull { it.section == e.section }
            when (e.change) {
                is DdnsChange.Remove -> if (svc != null) add(UiText.res(R.string.ddns_missing_still_there, e.section))
                is DdnsChange.Upsert -> {
                    if (svc == null) {
                        add(UiText.res(R.string.ddns_missing_section, e.section))
                        return@forEach
                    }
                    e.options.forEach { (option, v) ->
                        val reads = when (option) {
                            "enabled" -> svc.on == (v == "1")
                            "password" -> svc.passwordSet
                            "update_url" -> svc.urlSet
                            else -> optionOf(svc, option) == v
                        }
                        if (!reads) add(UiText.res(R.string.ddns_missing_option, e.section, option, readBack(svc, option)))
                    }
                }
            }
        }
        if (now.uncommitted > 0) add(UiText.plural(R.plurals.ddns_missing_uncommitted, now.uncommitted))
    }

    /** What the router doesn't show yet of [want]: [uciMissing], and each section's updater as it should be. */
    internal fun missing(now: DdnsState, want: List<Expect>): List<UiText> = buildList {
        addAll(uciMissing(now, want))
        want.forEach { e ->
            val pid = now.runs[e.section]?.pid
            when {
                e.on && pid == null -> add(UiText.res(R.string.ddns_missing_no_updater, e.section))
                !e.on && pid != null -> add(UiText.res(R.string.ddns_missing_updater_runs, e.section, pid))
            }
        }
        if (want.any { it.on } && !now.bootEnabled) add(UiText.res(R.string.ddns_missing_boot))
    }

    private fun optionOf(svc: DdnsService, option: String): String? = when (option) {
        "enabled" -> svc.enabled
        "service_name" -> svc.serviceName
        "lookup_host" -> svc.lookupHost
        "domain" -> svc.domain
        "username" -> svc.username
        "interface" -> svc.iface
        "ip_source" -> svc.ipSource
        "ip_network" -> svc.ipNetwork
        "use_https" -> svc.useHttps
        "cacert" -> svc.cacert
        "password" -> if (svc.passwordSet) "set" else null
        "update_url" -> if (svc.urlSet) "set" else null
        else -> null
    }

    /** `'value'` as uci holds it, or that it has none. */
    private fun readBack(svc: DdnsService, option: String): UiText =
        optionOf(svc, option)?.let { UiText.verbatim("'$it'") } ?: UiText.res(R.string.ddns_readback_unset)

    private fun appliedLine(now: DdnsState, want: List<Expect>): UiText =
        join(
            want.map { e ->
                val svc = now.services.firstOrNull { it.section == e.section }
                val pid = now.runs[e.section]?.pid
                when {
                    e.change is DdnsChange.Remove -> UiText.res(R.string.ddns_applied_gone, e.section)
                    svc == null -> UiText.verbatim("ddns.${e.section}")
                    svc.on && svc.passwordSet ->
                        UiText.res(R.string.ddns_applied_on_password, e.section, readBack(svc, "lookup_host"), pid.toString())
                    svc.on -> UiText.res(R.string.ddns_applied_on, e.section, readBack(svc, "lookup_host"), pid.toString())
                    else -> UiText.res(R.string.ddns_applied_off, e.section, readBack(svc, "enabled"))
                }
            },
            R.string.common_list_semicolon,
        )

    private fun notApplied(after: DdnsState?, want: List<Expect>, result: ExecResult): UiText {
        val waited = ((settleTries - 1) * settleStepMs / 1000).toInt()
        val exit = if (result.ok) null else said(result)?.let { UiText.res(R.string.ddns_exit_said, result.exitCode, UiText.verbatim(it)) }
            ?: UiText.res(R.string.ddns_exit, result.exitCode)
        if (after == null) {
            val head = UiText.res(R.string.ddns_notapplied_unread, error ?: UiText.res(R.string.common_no_answer))
            return join(listOfNotNull(head, exit), R.string.common_sentences_2)
        }
        val head = UiText.res(R.string.ddns_notapplied, waited, join(missing(after, want), R.string.common_list_semicolon))
        return join(listOfNotNull(head, exit, UiText.res(R.string.ddns_notapplied_log)), R.string.common_sentences_2)
    }

    private fun join(parts: List<UiText>, @StringRes pair: Int): UiText =
        parts.reduceOrNull { a, b -> UiText.res(pair, a, b) } ?: UiText.verbatim("")

    // ---- Update now ----

    /**
     * Sends the section's update now ([Commands.ddnsUpdateNow]), then re-reads until `.update`
     * is written again (the updater writes it only when the provider took the update), or the
     * updater logs that it didn't, or the wait runs out. DNS (REGISTERED) catches up at the next
     * check, not here.
     */
    suspend fun updateNow(section: String): Boolean {
        val svc = service(section) ?: return false
        if (!svc.on || applying || updating != null) return false
        updating = section
        updateOutcome = null
        try {
            val before = read()
                ?: return updated(section, false, UiText.res(R.string.ddns_update_unread, error ?: UiText.res(R.string.common_no_answer)))
            val since = before.uptime ?: 0L
            val seen = before.log.toSet()
            updateJournal = session.journal?.begin(
                JournalArea.Network, UiText.res(R.string.ddns_journal_screen), UiText.res(R.string.ddns_journal_update, section),
                commands = listOf(Commands.ddnsUpdateNow(section)),
            ).closeOnCancel()
            // The updater that ran before the restart is stopped with SIGTERM and logs it; nothing
            // it logs is this update's outcome.
            val oldTag = before.runs[section]?.pid?.let { "ddns-scripts[$it]" }
            try {
                session.exec(Commands.ddnsUpdateNow(section), timeoutMs = UPDATE_TIMEOUT_MS)
            } catch (e: SshException) {
                return updated(section, false, UiText.res(R.string.ddns_update_exec_failed, e.uiText()))
            }
            for (i in 0 until updateTries) {
                delay(updateStepMs)
                val now = read() ?: continue
                val at = now.runs[section]?.updatedAt
                if (at != null && at >= since) {
                    val sent = now.services.firstOrNull { it.section == section }?.let { Ddns.wanNow(now, it) }
                    return updated(
                        section, true,
                        if (sent != null) UiText.res(R.string.ddns_update_sent, sent, section)
                        else UiText.res(R.string.ddns_update_sent_address, section),
                    )
                }
                val failed = now.log.filter { it !in seen && it.contains("$section:") && (oldTag == null || oldTag !in it) }
                    .lastOrNull { line -> failure(line) }
                if (failed != null) {
                    return updated(section, false, UiText.res(R.string.ddns_update_failed, UiText.verbatim(failed.substringAfter("$section: ").trim())))
                }
            }
            val pid = state?.runs?.get(section)?.pid
            val waited = (updateTries * updateStepMs / 1000).toInt()
            return updated(
                section, false,
                if (pid != null) UiText.res(R.string.ddns_update_none_running, waited, pid)
                else UiText.res(R.string.ddns_update_none_stopped, waited, section),
            )
        } finally {
            updating = null
        }
    }

    fun startUpdate(section: String): Job = scope.launch { updateNow(section) }

    /** The journal entry (#25) of the Update now in flight, closed by [updated]. */
    private var updateJournal: JournalHandle? = null

    private fun updated(section: String, ok: Boolean, message: UiText): Boolean {
        updateOutcome = section to DdnsOutcome(ok, message)
        updateJournal?.let {
            if (ok) it.kept(readBack = message, rollback = UiText.res(R.string.common_rollback_none)) else it.failed(message, exitCode = null)
        }
        updateJournal = null
        return ok
    }

    // ---- packages ----

    /** What installing [pkg] would take, for the consent dialog. */
    suspend fun planInstall(pkg: String): InstallPlan = try {
        val out = session.exec(Commands.ddnsPlan(pkg), timeoutMs = PLAN_TIMEOUT_MS)
        Parsers.installPlan(Parsers.sections(out.stdout), pkg = pkg)
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, UiText.res(R.string.common_failed, e.uiText()))
    }

    /**
     * Runs the install the user approved, then re-reads: what the package brings has to be there
     * now. Journaled (#25) as an install; the body is [installRun].
     */
    suspend fun install(pkg: String): Outcome =
        session.journal.action(
            JournalArea.System, UiText.res(R.string.ddns_journal_screen), UiText.res(R.string.ddns_journal_install, pkg),
            listOf(Commands.ddnsInstall(pkg)),
        ) { installRun(pkg) }

    private suspend fun installRun(pkg: String): Outcome {
        if (applying) return Outcome.notSent(failed(UiText.res(R.string.ddns_install_busy)))
        applying = true
        try {
            val result = try {
                session.exec(Commands.ddnsInstall(pkg), timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return Outcome.failed(failed(e.uiText()))
            }
            val after = read() ?: return Outcome.failed(
                failed(UiText.res(R.string.ddns_install_reread_failed, error ?: UiText.res(R.string.common_no_answer))),
            )
            val landed = when (pkg) {
                Ddns.PACKAGE -> after.installed
                Ddns.CA_PACKAGE -> after.caBundle
                else -> DdnsProvider.entries.firstOrNull { it.pkg == pkg }?.serviceName?.let { it in after.providers } ?: false
            }
            if (!landed) {
                return Outcome.failed(
                    failed(said(result)?.let { UiText.verbatim(it) } ?: UiText.res(R.string.ddns_install_missing, pkg, result.exitCode)),
                    exitCode = result.exitCode.takeUnless { result.ok },
                )
            }
            return Outcome.done(
                when (pkg) {
                    Ddns.PACKAGE -> UiText.res(R.string.ddns_installed_scripts, after.version.orEmpty())
                    Ddns.CA_PACKAGE -> UiText.res(R.string.ddns_installed_ca, Ddns.CA_FILE)
                    else -> UiText.res(R.string.ddns_installed_provider)
                }
            )
        } finally {
            applying = false
        }
    }

    private fun failed(why: UiText) = UiText.res(R.string.common_failed, why)

    private fun said(result: ExecResult): String? =
        result.stderr.ifBlank { result.stdout }.lines().map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ").takeLast(240).ifEmpty { null }

    companion object {
        const val READ_TIMEOUT_MS = 20_000L

        /** The stop, the batch and a start of every section; 2.8.2's restart alone sleeps a second. */
        const val WRITE_TIMEOUT_MS = 60_000L
        const val UPDATE_TIMEOUT_MS = 30_000L
        const val PLAN_TIMEOUT_MS = 90_000L
        const val INSTALL_TIMEOUT_MS = 300_000L

        /** What the updater logs when an update didn't go through. */
        private val FAILURES = listOf("not accepted", "No update send", "Error", "failed", "disabled")

        /**
         * write_log appends " - TERMINATE" to a fatal message, in capitals; matched as written so
         * the trap handler's "terminated by 'SIGTERM'" (a notice) is not taken for one.
         */
        private const val FATAL = " - TERMINATE"

        internal fun failure(line: String): Boolean =
            FATAL in line || FAILURES.any { line.contains(it, ignoreCase = true) }
    }
}
