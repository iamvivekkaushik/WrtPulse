package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.ConnectionState
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.SessionPath
import com.vivekkaushik.wrtpulse.ops.WgAction
import com.vivekkaushik.wrtpulse.ops.WgIfStatus
import com.vivekkaushik.wrtpulse.ops.WgState
import com.vivekkaushik.wrtpulse.ops.WireGuard
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How a Start, Restart or Stop ended, as the router answered the re-read after it. */
data class WgOutcome(val iface: String, val action: WgAction, val tone: Tone, val message: String) {
    enum class Tone {
        /** The router now shows what was asked for. */
        OK,

        /** It was refused, it failed, or the router didn't get there. */
        FAILED,

        /** A Stop took this app's own connection with it, as the page warned it would. */
        CUT_OFF,
    }
}

/**
 * Network › VPN · WireGuard: each interface and its peers, re-read every few seconds while the
 * page is open ([com.vivekkaushik.wrtpulse.ui.LiveRefresh]) and once each time the Network hub
 * shows, for its card.
 *
 * One command reads everything ([Commands.WG_STATE]); the private key and the preshared keys
 * are blanked on the router before its output leaves it. Restart and Stop are `ifup` and
 * `ifdown`, which have no dry run: each is followed by re-reads of `ifstatus` and `wg show`
 * until the router shows the change, or until it is clear that it won't.
 */
class WireGuardStore(
    private val session: RouterSession,
    private val clocks: Clocks = DeviceClocks,
    /** Between the re-reads after a write: netifd brings an interface up and down on its own time. */
    private val settleStepMs: Long = 1_000,
    /** Re-reads before a write that hasn't shown is reported as not done. */
    private val settleTries: Int = 10,
) : Refreshable {

    var state by mutableStateOf<WgState?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    /** The write running now: which interface, and what. */
    var acting by mutableStateOf<Pair<String, WgAction>?>(null); private set

    /** How the last write ended. Cleared when the next one starts. */
    var outcome by mutableStateOf<WgOutcome?>(null); private set

    /**
     * wireguard-tools went in through this store, so netifd was already running when it landed.
     * netifd reads its protocol handlers when it starts, so it may not know `proto 'wireguard'`
     * until it restarts; a Start that isn't done says so.
     */
    private var installedHere = false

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

    private suspend fun read(): WgState? = try {
        val out = session.exec(Commands.WG_STATE, timeoutMs = READ_TIMEOUT_MS).requireOk("read WireGuard")
        Parsers.wgState(out.stdout).also { took(it) }
    } catch (e: SshException) {
        error = e.message
        null
    }

    private fun took(read: WgState) {
        state = read
        loaded = true
        error = null
    }

    /** How this app's session reaches the router, from the last read. */
    fun sessionPath(): SessionPath = state?.let { WireGuard.sessionPath(it) } ?: SessionPath.Unknown

    /** Stopping [iface] would cut this app off. */
    fun ridesOver(iface: String): Boolean = (sessionPath() as? SessionPath.Over)?.iface == iface

    /**
     * Runs `ifup` or `ifdown` on [iface], then re-reads until the router shows the result: for a
     * Stop, `ifstatus` down and the interface gone from `wg show`; for a Start, up and listed;
     * for a Restart, the same plus an uptime no older than the restart. A clean exit with no
     * change is reported as not done, never as done.
     *
     * Once started it runs to the end, re-reads included, even if the page that asked is left:
     * the command can't be called back, and only the re-reads say how it ended, so [outcome] is
     * there when the page opens again. The re-reads end early only if the app disconnects the
     * session meanwhile, as a switch to another router does (see [settle]).
     */
    suspend fun act(iface: String, action: WgAction): WgOutcome {
        val known = state?.interfaces?.firstOrNull { it.name == iface }
        val refusal = when {
            applying -> "Another change is still running."
            !Commands.safeIfaceName(iface) -> "'$iface' isn't a name the app will put on a command line."
            known == null -> "$iface isn't a WireGuard interface on this router."
            !known.inUci -> "$iface isn't in uci network, so netifd can't ${action.verb} it."
            // netifd leaves a disabled section out each time it loads its config, and ifup loads it
            // first. One still up from before runs until then, and ifdown, which loads nothing, stops it.
            known.disabled && !known.up -> "$iface is disabled in uci network, so netifd can't ${action.verb} it."
            known.disabled && action != WgAction.STOP ->
                "$iface is disabled in uci network: ifup first reloads netifd's config, which leaves $iface out, " +
                    "so $iface would go down and stay down."
            // netifd's WireGuard handler comes in the same package as wg.
            state?.wgInstalled == false && action != WgAction.STOP ->
                "$iface can't come up until ${Commands.WG_PACKAGE} is installed."
            else -> null
        }
        if (refusal != null) return WgOutcome(iface, action, WgOutcome.Tone.FAILED, refusal).also { outcome = it }

        val rides = ridesOver(iface)
        applying = true
        acting = iface to action
        outcome = null
        try {
            return withContext(NonCancellable) { finish(send(iface, action, rides)) }
        } finally {
            applying = false
            acting = null
        }
    }

    private fun finish(o: WgOutcome): WgOutcome = o.also { outcome = it }

    /** The command, then the re-reads after it: how the write ended. */
    private suspend fun send(iface: String, action: WgAction, rides: Boolean): WgOutcome {
        val command = if (action == WgAction.STOP) Commands.wgDown(iface) else Commands.wgUp(iface)
        // Whether the session going Idle later can mean the app let it go: see settle().
        val live = session.state.value != ConnectionState.Idle
        val started = clocks.elapsedMs()
        val result = try {
            session.exec(command, timeoutMs = WRITE_TIMEOUT_MS)
        } catch (e: SshException) {
            return lost(iface, action, rides, e, ran = false)
        }
        if (!result.ok) {
            val why = said(result)
            return WgOutcome(
                iface, action, WgOutcome.Tone.FAILED,
                "${action.verb} exited ${result.exitCode}" + (why?.let { ": $it" } ?: "."),
            )
        }
        return settle(iface, action, started, rides, live)
    }

    /**
     * Re-reads until the router shows the write, or [settleTries] have passed.
     *
     * They stop early if the app lets the session go meanwhile: a switch to another router
     * disconnects the old session, which leaves it Idle (a link that merely dropped reads
     * Reconnecting or Failed instead). [RouterSession.exec] would dial that router again for the
     * next re-read, and nothing would ever close the connection. [live] says the session was live
     * when the write went out; one that rides another's connection is Idle throughout, so its
     * Idle says nothing.
     */
    private suspend fun settle(iface: String, action: WgAction, startedMs: Long, rides: Boolean, live: Boolean): WgOutcome {
        var last: WgIfStatus? = null
        repeat(settleTries) {
            delay(settleStepMs)
            if (live && session.state.value == ConnectionState.Idle) {
                return WgOutcome(
                    iface, action, WgOutcome.Tone.FAILED,
                    "${action.verb} ran, but the app disconnected from the router before the re-reads showed whether it took.",
                )
            }
            val out = try {
                session.exec(Commands.wgSettle(iface), timeoutMs = READ_TIMEOUT_MS).stdout
            } catch (e: SshException) {
                return lost(iface, action, rides, e, ran = true)
            }
            val status = Parsers.ifStatus(Parsers.sections(out)["status"].orEmpty())
            last = status
            val read = Parsers.wgState(out)
            took(read)
            val listed = read.interfaces.any { it.name == iface && it.up }
            // Measured on this phone's clock and netifd's, both as spans: no clock is compared to the other.
            val sinceS = (clocks.elapsedMs() - startedMs) / 1000 + 1
            val shown = status != null && when (action) {
                WgAction.STOP -> !status.up && !listed
                WgAction.START -> status.up && !status.pending && listed
                WgAction.RESTART -> status.up && !status.pending && listed &&
                    (status.uptimeS == null || status.uptimeS <= sinceS)
            }
            if (shown) return WgOutcome(iface, action, WgOutcome.Tone.OK, doneMessage(iface, action, status, read))
        }
        return WgOutcome(iface, action, WgOutcome.Tone.FAILED, notDoneMessage(iface, action, last))
    }

    private fun doneMessage(iface: String, action: WgAction, status: WgIfStatus?, read: WgState): String {
        val peers = read.interfaces.firstOrNull { it.name == iface }?.peers?.count { it.live } ?: 0
        val listed = "wg show lists it with $peers peer${if (peers == 1) "" else "s"}"
        return when (action) {
            WgAction.STOP -> "$iface is down: ifstatus says so, and wg show no longer lists it."
            WgAction.START -> "$iface is up: ifstatus says so, and $listed."
            WgAction.RESTART -> "$iface restarted: up again for ${status?.uptimeS ?: 0} s, and $listed."
        }
    }

    private fun notDoneMessage(iface: String, action: WgAction, status: WgIfStatus?): String {
        val waited = settleTries * settleStepMs / 1000
        val netifd = when {
            status == null -> "ifstatus doesn't know $iface"
            status.pending -> "ifstatus still says pending"
            else -> "ifstatus says ${if (status.up) "up" else "down"}"
        }
        val errors = status?.errors.orEmpty()
        val reported = if (errors.isEmpty()) "" else " netifd reports ${errors.joinToString(", ")}."
        val wanted = if (action == WgAction.STOP) "down" else if (action == WgAction.RESTART) "back up" else "up"
        // Only where it could be the reason, and as a may: it hasn't been seen on a router.
        val reload = if (action == WgAction.START && installedHere) {
            " ${Commands.WG_PACKAGE} was installed while netifd was running, and netifd loads protocol support " +
                "when it starts: it may need /etc/init.d/network restart (every interface drops for a moment) or a reboot first."
        } else ""
        return "${action.verb} exited 0, but after $waited s $iface isn't $wanted: $netifd.$reported$reload"
    }

    /** The link went during the write or the re-read after it. */
    private fun lost(iface: String, action: WgAction, rides: Boolean, e: SshException, ran: Boolean): WgOutcome = when {
        action == WgAction.STOP && rides -> WgOutcome(
            iface, action, WgOutcome.Tone.CUT_OFF,
            "The connection went with $iface, as warned: this app came in over it. The router can't be " +
                "re-read until the app reaches it another way.",
        )
        rides -> WgOutcome(
            iface, action, WgOutcome.Tone.FAILED,
            "The router stopped answering after ${action.verb}: this app comes in over $iface, so the " +
                "${action.label.lowercase()} may have taken the connection with it. (${e.message})",
        )
        ran -> WgOutcome(iface, action, WgOutcome.Tone.FAILED, "${action.verb} ran, but re-reading the router failed: ${e.message}")
        else -> WgOutcome(iface, action, WgOutcome.Tone.FAILED, "Couldn't run ${action.verb}: ${e.message}")
    }

    // ---- wireguard-tools ----

    /** What installing wireguard-tools would take, for the consent dialog. */
    suspend fun planInstall(): InstallPlan = try {
        val out = session.exec(Commands.WG_PLAN, timeoutMs = PLAN_TIMEOUT_MS)
        Parsers.installPlan(Parsers.sections(out.stdout), pkg = Commands.WG_PACKAGE)
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, "Failed: ${e.message}")
    }

    /**
     * Runs the install the user approved, then re-reads: `wg` has to be on the router now, not
     * just a clean exit. Nothing is configured or brought up.
     */
    suspend fun install(): String {
        if (applying) return "Failed: another change is still running."
        applying = true
        try {
            val result = try {
                session.exec(Commands.WG_INSTALL, timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return "Failed: ${e.message}"
            }
            val after = read() ?: return "Failed: the install ran, but re-reading the router failed: $error"
            if (after.wgInstalled) {
                installedHere = true
                return "Installed — wg is at ${after.wgPath}"
            }
            return "Failed: " + (said(result) ?: "wg still isn't on the router (exit ${result.exitCode}).")
        } finally {
            applying = false
        }
    }

    /** What a command said about itself, on one line: apk's "ERROR: …" and the package it names. */
    private fun said(result: ExecResult): String? =
        result.stderr.ifBlank { result.stdout }.lines().map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString(" ").takeLast(240).ifEmpty { null }

    companion object {
        const val READ_TIMEOUT_MS = 20_000L
        const val WRITE_TIMEOUT_MS = 30_000L
        const val PLAN_TIMEOUT_MS = 90_000L
        const val INSTALL_TIMEOUT_MS = 300_000L
    }
}
