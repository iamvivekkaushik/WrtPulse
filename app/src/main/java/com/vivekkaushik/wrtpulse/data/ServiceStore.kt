package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.RouterService
import com.vivekkaushik.wrtpulse.ops.ServiceAction
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText

/**
 * The router's init scripts, read on demand rather than on a tick — a service's state
 * changes when somebody changes it, and reading it walks every file in /etc/init.d.
 *
 * Every action here runs against the machine the app is currently talking through, which
 * makes some of them self-defeating in a way an install never is: the exec that stops
 * dropbear cannot report back. [actionBlock] is where that is kept out of a list row.
 *
 * The first screen converted to string resources (#18) and the example the rest follow: state
 * and results are [UiText], an action returns an [Outcome] whose kind — not its wording —
 * says whether it worked, and router output goes through as [UiText.Verbatim].
 */
class ServiceStore(private val session: RouterSession) {

    val services = mutableStateListOf<RouterService>()

    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set

    val runningCount: Int get() = services.count { it.running }

    /** Only procd services count: a boot script that has exited is not a stopped service. */
    val stoppedCount: Int get() = services.count { !it.running && it.procd }

    val enabledCount: Int get() = services.count { it.enabled }

    /**
     * Enabled at boot but not running — the only state in this list that is actually wrong,
     * as opposed to simply switched off.
     */
    val failedCount: Int get() = services.count { !it.running && it.procd && it.enabled }

    suspend fun load() {
        loading = true
        try {
            val out = session.exec(Commands.SERVICES, timeoutMs = 45_000)
            val sections = Parsers.sections(out.stdout)
            val list = Parsers.services(sections["scripts"].orEmpty(), sections["running"].orEmpty())
            services.clear(); services.addAll(list)
            error = if (list.isEmpty()) UiText.res(R.string.services_error_none) else null
            loaded = true
        } catch (e: SshException) {
            error = UiText.res(R.string.services_error_load, e.uiText())
        } finally {
            loading = false
        }
    }

    /**
     * The head of the init script, the processes carrying its name, and its rc.d links: blocks
     * the screen shows one under another. All of it is the router's own text but one heading.
     */
    suspend fun info(name: String): List<UiText> = try {
        if (!Commands.safeServiceName(name)) listOf(UiText.res(R.string.services_error_bad_name))
        else {
            val out = session.exec(Commands.serviceInfo(name), timeoutMs = 30_000)
            val sections = Parsers.sections(out.stdout)
            val head = sections["head"]?.trim()?.ifEmpty { null }
            val procs = sections["procs"]?.trim()?.ifEmpty { null }
            val boot = sections["boot"]?.trim()?.ifEmpty { null }
            buildList {
                head?.let { add(UiText.verbatim(it)) }
                procs?.let { add(UiText.verbatim("")); add(UiText.res(R.string.services_info_processes)); add(UiText.verbatim(it)) }
                boot?.let { add(UiText.verbatim("\n── /etc/rc.d ──\n$it")) }
            }.ifEmpty { listOf(UiText.res(R.string.services_info_empty, "/etc/init.d/$name")) }
        }
    } catch (e: SshException) {
        listOf(UiText.res(R.string.common_failed, e.uiText()))
    }

    /**
     * Runs one init-script verb, then reloads so the screen shows the router's answer rather
     * than the app's hope — procd starts are asynchronous and a start that fails its first
     * respawn looks identical to one that worked until the list is read again.
     */
    suspend fun act(name: String, action: ServiceAction): Outcome {
        // Refusals before anything is sent: NotSent, so a journaled caller leaves no entry.
        if (!Commands.safeServiceName(name)) return Outcome.notSent(failed(UiText.res(R.string.services_error_bad_name)))
        actionBlock(name, action)?.let { return Outcome.notSent(failed(it)) }
        return session.journal.action(
            JournalArea.System,
            UiText.res(R.string.services_journal_screen),
            UiText.res(action.named, name),
            listOf(Commands.serviceAction(name, action)),
        ) { actRun(name, action) }
    }

    private suspend fun actRun(name: String, action: ServiceAction): Outcome {
        busy = true
        return try {
            val out = session.exec(Commands.serviceAction(name, action), timeoutMs = 90_000)
            load()
            when {
                !out.ok -> {
                    val why = (out.stderr.trim().ifEmpty { out.stdout.trim() })
                        .lines().lastOrNull { it.isNotBlank() }
                        ?.let { UiText.verbatim(it) } ?: UiText.res(R.string.common_exit_code, out.exitCode)
                    Outcome.failed(failed(why), exitCode = out.exitCode)
                }
                // Device-verified with cron on a router with no crontabs: the init script
                // exits 0 and the daemon never comes up. Reporting the exit code alone would
                // have called that a success while the row below it still read "stopped".
                else -> refusedSilently(name, action)?.let { Outcome.failed(failed(it)) }
                    ?: Outcome.done(UiText.res(action.named, name))
            }
        } catch (e: SshException) {
            Outcome.failed(failed(e.uiText()))
        } finally {
            busy = false
        }
    }

    /**
     * An init script that exits 0 without reaching the state that was asked for. OpenWrt
     * scripts do this routinely — a daemon with nothing to do starts, finds nothing, and
     * leaves — and the exit code alone would report it as done.
     *
     * Read after [load], so it compares against what the router says now rather than what
     * the command claimed. An unknown service is not second-guessed.
     */
    private fun refusedSilently(name: String, action: ServiceAction): UiText? {
        val service = services.firstOrNull { it.name == name } ?: return null
        val why = when (action) {
            ServiceAction.Start, ServiceAction.Restart, ServiceAction.Reload ->
                if (service.running) null else R.string.services_failed_not_running
            ServiceAction.Stop ->
                if (!service.running) null else R.string.services_failed_still_running
            ServiceAction.Enable ->
                if (service.enabled) null else R.string.services_failed_not_enabled
            ServiceAction.Disable ->
                if (!service.enabled) null else R.string.services_failed_still_enabled
        }
        return why?.let { UiText.res(it, name) }
    }

    companion object {

        /** "Failed: …" around a reason. The [Outcome]'s kind carries the failure; this is only the words. */
        private fun failed(why: UiText): UiText = UiText.res(R.string.common_failed, why)

        /**
         * Actions the app will not drive from a list row, and why.
         *
         * These three are the ground the app is standing on. The exec that stops dropbear
         * never returns — the command kills the channel carrying it, and the app cannot even
         * report what happened. Restarting `network` takes the TCP session with it. A
         * disabled dropbear survives until the next reboot and then locks the router. None
         * of this is the package manager refusing; the tools would all do it happily.
         *
         * A user who genuinely means one of these has a terminal two tabs away — the point
         * is that it can't happen from a row in a list.
         */
        fun actionBlock(name: String, action: ServiceAction): UiText? = when {
            // One whole sentence per action: the verb is its subject, in a form a button label can't give.
            name == "dropbear" && action == ServiceAction.Stop -> UiText.res(R.string.services_block_dropbear_stop)
            name == "dropbear" && action == ServiceAction.Restart -> UiText.res(R.string.services_block_dropbear_restart)
            name == "dropbear" && action == ServiceAction.Disable -> UiText.res(R.string.services_block_dropbear_disable)
            name == "network" && action in SESSION_ENDING ->
                UiText.res(R.string.services_block_network)
            name == "firewall" && (action == ServiceAction.Stop || action == ServiceAction.Disable) ->
                UiText.res(R.string.services_block_firewall)
            else -> null
        }

        private val SESSION_ENDING = setOf(ServiceAction.Stop, ServiceAction.Restart, ServiceAction.Disable)

        /** Allowed, but the user should read a sentence first. */
        fun actionWarning(name: String, action: ServiceAction): UiText? {
            if (action == ServiceAction.Start || action == ServiceAction.Enable) return null
            val what = when {
                name.startsWith("wpad") || name.startsWith("hostapd") -> R.string.services_warn_wifi
                name == "dnsmasq" || name == "odhcpd" -> R.string.services_warn_dns
                name == "uhttpd" -> R.string.services_warn_uhttpd
                name == "rpcd" -> R.string.services_warn_rpcd
                name == "log" -> R.string.services_warn_log
                name == "firewall" -> R.string.services_warn_firewall
                else -> null
            }?.let { UiText.res(it) }
            val boot = if (action == ServiceAction.Disable) UiText.res(R.string.services_warn_disable) else null
            return when {
                what != null && boot != null -> UiText.res(R.string.common_sentences_2, what, boot)
                else -> what ?: boot
            }
        }

        /**
         * Which verbs to offer for a service. A boot script has already run and exited, so
         * stop and reload have nothing to act on; only a procd daemon gets the full set.
         */
        fun actionsFor(service: RouterService): List<ServiceAction> = buildList {
            if (service.running) {
                add(ServiceAction.Restart)
                add(ServiceAction.Reload)
                add(ServiceAction.Stop)
            } else {
                add(ServiceAction.Start)
                if (!service.oneShot) add(ServiceAction.Restart)
            }
            add(if (service.enabled) ServiceAction.Disable else ServiceAction.Enable)
        }
    }
}
