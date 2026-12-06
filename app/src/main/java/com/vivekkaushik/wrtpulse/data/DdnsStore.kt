package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How an Apply or an Update now ended, as the re-read after it found the router. */
data class DdnsOutcome(val ok: Boolean, val message: String)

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
    var error by mutableStateOf<String?>(null); private set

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
        error = e.message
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

    fun problems(section: String): List<String> {
        val s = state ?: return emptyList()
        val d = (staged[section] as? DdnsChange.Upsert)?.draft ?: return emptyList()
        return Ddns.problems(s, d)
    }

    /** Why the staged changes can't be applied, each named by its section; empty when they can. */
    fun problems(): List<String> = staged.keys.flatMap { sec -> problems(sec).map { "$sec: $it" } }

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
            return applied(false, "Nothing was applied: a line isn't one the app writes.")
        }
        val want = expect(s, staged.values)
        applying = true
        error = null
        outcome = null
        try {
            try {
                beforeApply?.invoke()
            } catch (e: SshException) {
                return applied(false, "The snapshot before Apply failed, so nothing was applied: ${e.message}")
            }
            // The journal (#25) gets the batch as the page shows it, password and URL masked, and
            // the typed secrets themselves to mask anywhere else.
            val diff = JournalTitles.batch(shownOps())
            journal = session.journal?.begin(
                JournalArea.Network, "Network › Internet & WAN › Dynamic DNS", JournalTitles.of("Dynamic DNS", diff), diff,
                Commands.ddnsApplyShown(ops, enable),
                secrets = staged.values.filterIsInstance<DdnsChange.Upsert>().flatMap { listOf(it.draft.secret, it.draft.url) },
            ).closeOnCancel()
            val result = try {
                session.execWithInput(command, Commands.ddnsBatch(ops), timeoutMs = WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return applied(false, "Couldn't apply: ${e.message}")
            }
            var last: DdnsState? = null
            for (i in 0 until settleTries) {
                if (i > 0) delay(settleStepMs)
                val now = read() ?: continue
                last = now
                if (missing(now, want).isEmpty()) {
                    staged = emptyMap()
                    return applied(true, "Applied. " + appliedLine(now, want))
                }
            }
            val after = last
            // uci holding the change decides whether it stays staged; the updater is told apart.
            if (after != null && uciMissing(after, want).isEmpty()) staged = emptyMap()
            return applied(false, notApplied(after, want, result))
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

    private fun applied(kept: Boolean, message: String): Boolean {
        outcome = DdnsOutcome(kept, message)
        journal?.let { if (kept) it.kept(readBack = message, rollback = "none armed") else it.failed(message) }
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
    internal fun uciMissing(now: DdnsState, want: List<Expect>): List<String> = buildList {
        want.forEach { e ->
            val svc = now.services.firstOrNull { it.section == e.section }
            when (e.change) {
                is DdnsChange.Remove -> if (svc != null) add("uci still has ddns.${e.section}")
                is DdnsChange.Upsert -> {
                    if (svc == null) {
                        add("uci has no ddns.${e.section}")
                        return@forEach
                    }
                    e.options.forEach { (option, v) ->
                        val reads = when (option) {
                            "enabled" -> svc.on == (v == "1")
                            "password" -> svc.passwordSet
                            "update_url" -> svc.urlSet
                            else -> optionOf(svc, option) == v
                        }
                        if (!reads) add("ddns.${e.section}.$option reads ${readBack(svc, option)}")
                    }
                }
            }
        }
        if (now.uncommitted > 0) {
            add("uci changes ddns still lists ${now.uncommitted} line${if (now.uncommitted == 1) "" else "s"}, so the commit didn't take")
        }
    }

    /** What the router doesn't show yet of [want]: [uciMissing], and each section's updater as it should be. */
    internal fun missing(now: DdnsState, want: List<Expect>): List<String> = buildList {
        addAll(uciMissing(now, want))
        want.forEach { e ->
            val pid = now.runs[e.section]?.pid
            when {
                e.on && pid == null -> add("no updater runs for ${e.section}")
                !e.on && pid != null -> add("the updater for ${e.section} still runs (pid $pid)")
            }
        }
        if (want.any { it.on } && !now.bootEnabled) {
            add("/etc/init.d/ddns isn't enabled, so nothing would start the updater after a reboot")
        }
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

    private fun readBack(svc: DdnsService, option: String): String = optionOf(svc, option)?.let { "'$it'" } ?: "unset"

    private fun appliedLine(now: DdnsState, want: List<Expect>): String =
        want.joinToString("; ") { e ->
            val svc = now.services.firstOrNull { it.section == e.section }
            when {
                e.change is DdnsChange.Remove -> "ddns.${e.section} is gone"
                svc == null -> "ddns.${e.section}"
                svc.on -> "ddns.${e.section} reads enabled '1', lookup_host ${readBack(svc, "lookup_host")}" +
                    (if (svc.passwordSet) ", password set" else "") +
                    ", and its updater runs (pid ${now.runs[e.section]?.pid})"
                else -> "ddns.${e.section} reads enabled ${readBack(svc, "enabled")}, and no updater runs for it"
            }
        } + "."

    private fun notApplied(after: DdnsState?, want: List<Expect>, result: ExecResult): String {
        val waited = (settleTries - 1) * settleStepMs / 1000
        val exit = if (result.ok) "" else " The command exited ${result.exitCode}" + (said(result)?.let { ": $it" } ?: ".")
        if (after == null) return "The batch ran, but the router couldn't be re-read: $error.$exit"
        return "After $waited s, " + missing(after, want).joinToString("; ") + ".$exit The log below says what the updater did."
    }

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
            val before = read() ?: return updated(section, false, "Couldn't read the router first: $error")
            val since = before.uptime ?: 0L
            val seen = before.log.toSet()
            updateJournal = session.journal?.begin(
                JournalArea.Network, "Network › Internet & WAN › Dynamic DNS", "Dynamic DNS: update $section now",
                commands = listOf(Commands.ddnsUpdateNow(section)),
            ).closeOnCancel()
            // The updater that ran before the restart is stopped with SIGTERM and logs it; nothing
            // it logs is this update's outcome.
            val oldTag = before.runs[section]?.pid?.let { "ddns-scripts[$it]" }
            try {
                session.exec(Commands.ddnsUpdateNow(section), timeoutMs = UPDATE_TIMEOUT_MS)
            } catch (e: SshException) {
                return updated(section, false, "Couldn't start the update: ${e.message}")
            }
            for (i in 0 until updateTries) {
                delay(updateStepMs)
                val now = read() ?: continue
                val at = now.runs[section]?.updatedAt
                if (at != null && at >= since) {
                    val sent = now.services.firstOrNull { it.section == section }?.let { Ddns.wanNow(now, it) }
                    return updated(
                        section, true,
                        "Sent: the provider took ${sent ?: "the address"} (the updater wrote $section.update). " +
                            "DNS shows it at the next check.",
                    )
                }
                val failed = now.log.filter { it !in seen && it.contains("$section:") && (oldTag == null || oldTag !in it) }
                    .lastOrNull { line -> failure(line) }
                if (failed != null) return updated(section, false, "The update didn't go through: ${failed.substringAfter("$section: ").trim()}")
            }
            val pid = state?.runs?.get(section)?.pid
            return updated(
                section, false,
                "No update was recorded after ${updateTries * updateStepMs / 1000} s. " +
                    if (pid != null) "The updater runs (pid $pid) and may still be retrying; the log below says what it did."
                    else "No updater runs for $section now; the log below says why.",
            )
        } finally {
            updating = null
        }
    }

    fun startUpdate(section: String): Job = scope.launch { updateNow(section) }

    /** The journal entry (#25) of the Update now in flight, closed by [updated]. */
    private var updateJournal: JournalHandle? = null

    private fun updated(section: String, ok: Boolean, message: String): Boolean {
        updateOutcome = section to DdnsOutcome(ok, message)
        updateJournal?.let { if (ok) it.kept(readBack = message, rollback = "none armed") else it.failed(message, exitCode = null) }
        updateJournal = null
        return ok
    }

    // ---- packages ----

    /** What installing [pkg] would take, for the consent dialog. */
    suspend fun planInstall(pkg: String): InstallPlan = try {
        val out = session.exec(Commands.ddnsPlan(pkg), timeoutMs = PLAN_TIMEOUT_MS)
        Parsers.installPlan(Parsers.sections(out.stdout), pkg = pkg)
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, "Failed: ${e.message}")
    }

    /** Runs the install the user approved, then re-reads: what the package brings has to be there now. */
    /** Journaled (#25) as an install; the body is [installRun]. */
    suspend fun install(pkg: String): String =
        session.journal.action(JournalArea.System, "Network › Internet & WAN › Dynamic DNS", "Install $pkg", listOf(Commands.ddnsInstall(pkg))) { installRun(pkg) }

    private suspend fun installRun(pkg: String): String {
        if (applying) return "Failed: another change is still running."
        applying = true
        try {
            val result = try {
                session.exec(Commands.ddnsInstall(pkg), timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return "Failed: ${e.message}"
            }
            val after = read() ?: return "Failed: the install ran, but re-reading the router failed: $error"
            val landed = when (pkg) {
                Ddns.PACKAGE -> after.installed
                Ddns.CA_PACKAGE -> after.caBundle
                else -> DdnsProvider.entries.firstOrNull { it.pkg == pkg }?.serviceName?.let { it in after.providers } ?: false
            }
            if (!landed) return "Failed: " + (said(result) ?: "$pkg still isn't on the router (exit ${result.exitCode}).")
            return when (pkg) {
                Ddns.PACKAGE -> "Installed — ddns-scripts ${after.version.orEmpty()} is there. Its own sample services are off; nothing registers until a service here is applied."
                Ddns.CA_PACKAGE -> "Installed — ${Ddns.CA_FILE} is there."
                else -> "Installed — the provider file is there."
            }
        } finally {
            applying = false
        }
    }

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
