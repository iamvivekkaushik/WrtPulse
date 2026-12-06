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
import com.vivekkaushik.wrtpulse.ops.WgAdd
import com.vivekkaushik.wrtpulse.ops.WgPeerDraft
import com.vivekkaushik.wrtpulse.ops.WgPeerPrep
import com.vivekkaushik.wrtpulse.ops.WgPrivateKey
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
) : Refreshable, WgPeerHost {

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
        val journal = session.journal?.begin(
            JournalArea.Vpn, "Network › VPN · WireGuard", "${action.label} $iface",
            commands = listOf(if (action == WgAction.STOP) Commands.wgDown(iface) else Commands.wgUp(iface)),
        ).closeOnCancel()
        try {
            return withContext(NonCancellable) {
                finish(send(iface, action, rides)).also { o ->
                    when (o.tone) {
                        WgOutcome.Tone.OK -> journal?.kept(readBack = o.message, rollback = "none armed")
                        // The stop took this app's own connection, as the page warned: it ran.
                        WgOutcome.Tone.CUT_OFF -> journal?.kept(readBack = o.message, rollback = "none armed", exitCode = null)
                        else -> journal?.failed(o.message)
                    }
                }
            }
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

    // ---- Add peer (#20) ----

    override var addStep by mutableStateOf<WgAddStep?>(null); private set
    override var addBusy by mutableStateOf(false); private set
    override var addOutcome by mutableStateOf<String?>(null); private set

    /** The auto-snapshot hook, as the staging stores have it; a failure stops the Apply. */
    var beforeApply: (suspend () -> Unit)? = null

    /** Cancel came while the keys were still being made: they go as soon as they exist. */
    private var dropWhenMade = false

    /**
     * Makes the new peer's keys on the router ([Commands.wgPeerPrepare]) and opens the form.
     * Only the public key and the folder's name come back. Runs to the end even if the page is
     * left, so a folder that was made is always known, and deleted if the form was cancelled.
     */
    override suspend fun openAdd(iface: String) {
        val s = state ?: return
        val known = s.interfaces.firstOrNull { it.name == iface } ?: return
        if (addStep != null || applying || !WireGuard.showsAddPeer(s, known)) return
        addStep = WgAddStep.Making(iface)
        addOutcome = null
        dropWhenMade = false
        val live = session.state.value != ConnectionState.Idle
        withContext(NonCancellable) {
            val result = try {
                session.exec(Commands.wgPeerPrepare(iface), timeoutMs = READ_TIMEOUT_MS)
            } catch (e: SshException) {
                addStep = WgAddStep.Failed(iface, "Couldn't make the keys: ${e.message}")
                return@withContext
            }
            if (released(live)) {
                // A discard would dial the router again. The folder stays in /tmp until the sweep in the
                // next Add peer on this router (once it is an hour old) or a reboot deletes it.
                addStep = WgAddStep.Failed(iface, "The app disconnected from the router while the keys were made, so the form wasn't opened.")
                return@withContext
            }
            val prep = if (result.ok) WgAdd.prep(result.stdout, known) else null
            if (prep == null) {
                // A folder that was made but came back without a usable key goes at once.
                Parsers.sections(result.stdout)["dir"]?.trim()?.takeIf { Commands.safePeerDir(it) }?.let { discard(it) }
                addStep = WgAddStep.Failed(
                    iface,
                    if (!result.ok) "wg couldn't make the keys" + (said(result)?.let { ": $it" } ?: " (exit ${result.exitCode}).")
                    else "The router didn't return the new key's public half, so nothing was kept.",
                )
                return@withContext
            }
            if (dropWhenMade) {
                discard(prep.dir)
                addStep = null
            } else {
                addStep = WgAddStep.Form(prep, WgAdd.blank(prep))
            }
        }
    }

    override fun editAdd(change: (WgPeerDraft) -> WgPeerDraft) {
        val f = addStep as? WgAddStep.Form ?: return
        if (addBusy) return
        addStep = f.copy(draft = change(f.draft))
    }

    override suspend fun cancelAdd() {
        when (val step = addStep) {
            is WgAddStep.Making -> dropWhenMade = true
            is WgAddStep.Form -> {
                if (addBusy) return
                addStep = null
                addOutcome = null
                withContext(NonCancellable) { discard(step.prep.dir) }
            }
            is WgAddStep.Added -> finishAdd()
            is WgAddStep.Failed, null -> {
                addStep = null
                addOutcome = null
            }
        }
    }

    /** Deletes a key folder; true when the router says it is gone. */
    private suspend fun discard(dir: String): Boolean = try {
        session.exec(Commands.wgPeerDiscard(dir), timeoutMs = READ_TIMEOUT_MS).stdout.trim() == "gone"
    } catch (e: SshException) {
        false
    }

    /**
     * Writes the peer as one stdin batch and commits it; restarts the interface with `ifup`
     * when it is up, so wg loads the peer; re-reads until uci holds the section with the new
     * public key (and wg lists it, after a restart). Only then is the key fetched, once, and
     * the router's copy deleted. The batch is all `set`s of one named section, so if the link
     * drops and Apply runs again it writes the same peer, not a second one.
     */
    override suspend fun applyAdd(): Boolean {
        val f = addStep as? WgAddStep.Form ?: return false
        if (addBusy || applying || WgAdd.problems(f.prep, f.draft).isNotEmpty()) return false
        val ops = WgAdd.ops(f.prep, f.draft)
        val command = try {
            Commands.wgPeerApply(ops)
        } catch (e: IllegalArgumentException) {
            addOutcome = "Nothing was applied: a line isn't one the app writes."
            return false
        }
        val section = WgAdd.section(f.prep, f.draft.name)
        val iface = f.prep.iface
        val rides = ridesOver(iface)
        // Whether the session going Idle later can mean the app let it go: see released().
        val live = session.state.value != ConnectionState.Idle
        addBusy = true
        applying = true
        addOutcome = null
        try {
            return withContext(NonCancellable) { writePeer(f, ops, command, section, iface, rides, live) }
        } finally {
            addBusy = false
            applying = false
        }
    }

    private suspend fun writePeer(
        f: WgAddStep.Form,
        ops: List<String>,
        command: String,
        section: String,
        iface: String,
        rides: Boolean,
        live: Boolean,
    ): Boolean {
        try {
            beforeApply?.invoke()
        } catch (e: SshException) {
            addOutcome = "The snapshot before Apply failed, so nothing was applied: ${e.message}"
            return false
        }
        val warnings = mutableListOf<String>()
        // The journal (#25) gets the batch and the commands as the review shows them. Never the
        // private key: it is fetched below and goes only into the QR page's WgPrivateKey, and the
        // journal is told what ran, never what came back.
        val journal = session.journal?.begin(
            JournalArea.Vpn, "Network › VPN · WireGuard › Add peer", "Add peer ${f.draft.name} to $iface",
            diff = JournalTitles.batch(ops),
            commands = Commands.wgPeerApplyShown(ops, iface, f.prep.up) + Commands.wgPeerFetchShown(f.prep.dir),
        ).closeOnCancel()
        val wrote = try {
            session.execWithInput(command, Commands.wgPeerBatch(ops), timeoutMs = WRITE_TIMEOUT_MS)
        } catch (e: SshException) {
            null.also { warnings += "The link dropped during the write (${e.message}); the re-read decides." }
        }
        if (wrote != null && !wrote.ok) {
            addOutcome = "uci refused the batch (exit ${wrote.exitCode})" + (said(wrote)?.let { ": $it" } ?: ".") +
                " The keys are still on the router; Cancel deletes them."
            journal?.failed(addOutcome, exitCode = wrote.exitCode)
            read()
            return false
        }
        var restarted = false
        if (f.prep.up && wrote != null) {
            try {
                val up = session.exec(Commands.wgUp(iface), timeoutMs = WRITE_TIMEOUT_MS)
                restarted = up.ok
                if (!up.ok) warnings += "ifup $iface exited ${up.exitCode}" + (said(up)?.let { ": $it" } ?: ".")
            } catch (e: SshException) {
                warnings += if (rides) "ifup $iface took this app's connection with it, as warned." else "ifup $iface: ${e.message}"
            }
        }

        // The re-read: the section with the new key in uci, and wg running it after a restart.
        var lost: String? = null
        var released = false
        suspend fun reread(): Seen? {
            var seen: Seen? = null
            for (i in 0 until settleTries) {
                delay(settleStepMs)
                if (released(live)) {
                    released = true
                    return seen
                }
                val out = try {
                    session.exec(Commands.wgSettle(iface), timeoutMs = READ_TIMEOUT_MS).stdout
                } catch (e: SshException) {
                    lost = e.message
                    continue
                }
                val read = Parsers.wgState(out)
                took(read)
                val uci = Parsers.wgUci(Parsers.uciShow(Parsers.sections(out)["uci"].orEmpty()))
                val inUci = uci.peers.any { it.section == section && it.iface == iface && it.publicKey == f.prep.publicKey }
                val ifNow = read.interfaces.firstOrNull { it.name == iface }
                val running = ifNow?.peers?.any { it.publicKey == f.prep.publicKey && it.live } == true
                seen = Seen(inUci, running, ifNow)
                if (inUci && (running || !f.prep.up)) break
            }
            return seen
        }
        var got = reread()
        // The write's link dropped but the batch landed, so ifup was never sent: send it now.
        if (!released && wrote == null && f.prep.up && got != null && got.inUci && !got.live) {
            try {
                val up = session.exec(Commands.wgUp(iface), timeoutMs = WRITE_TIMEOUT_MS)
                restarted = up.ok
                if (!up.ok) warnings += "ifup $iface exited ${up.exitCode}" + (said(up)?.let { ": $it" } ?: ".")
            } catch (e: SshException) {
                warnings += if (rides) "ifup $iface took this app's connection with it, as warned." else "ifup $iface: ${e.message}"
            }
            got = reread() ?: got
        }
        if (released) {
            addOutcome = "The peer was written, but the app disconnected from the router before the re-reads showed " +
                "whether it took. Its key is still on the router, in /tmp, until the next Add peer there or a reboot."
            journal?.failed(addOutcome, exitCode = wrote?.exitCode)
            return false
        }
        if (got == null || !got.inUci) {
            val why = if (got == null) {
                "The router couldn't be re-read after the write (${lost ?: error}), so the app can't say whether " +
                    "$iface has the peer. Apply again once it answers: it writes the same peer, not a second."
            } else {
                "After the write, uci network still has no $section with the new key. Nothing was added; the keys " +
                    "are still on the router, and Cancel deletes them."
            }
            addOutcome = why + warnings.joinToString("") { " $it" }
            journal?.failed(addOutcome, exitCode = wrote?.exitCode)
            return false
        }
        if (f.prep.up && !got.live) {
            warnings += if (restarted) "uci has the peer, but after ${settleTries * settleStepMs / 1000} s wg show doesn't list it on $iface."
            else "uci has the peer; wg loads it when $iface next restarts."
        }
        val ifNow = got.iface
        val count = ifNow?.peers?.size ?: 0
        val state = when {
            ifNow?.up != true -> "$iface is down: Start it on the WireGuard page to connect"
            got.live -> "no handshake yet"
            else -> "not loaded by wg yet"
        }
        val added = WgAdded(
            prep = f.prep,
            draft = f.draft,
            section = section,
            serverKey = ifNow?.publicKey ?: f.prep.serverKey.orEmpty(),
            port = ifNow?.listenPort ?: f.prep.listenPort ?: 0,
            readBack = "read back: $iface has $count peer${if (count == 1) "" else "s"} · $state",
            live = got.live,
            warnings = warnings,
            key = null,
            routerCopyGone = false,
            fetchError = null,
            canRetry = true,
        )
        journal?.kept(
            readBack = (listOf(added.readBack) + warnings).joinToString(" "),
            rollback = "none armed",
            exitCode = wrote?.exitCode,
        )
        if (released(live)) {
            addStep = WgAddStep.Added(
                added.with(null, routerCopyGone = false, canRetry = true, fetchError = "The peer is added, but the app disconnected from the router before the key was fetched.")
            )
            return true
        }
        addStep = WgAddStep.Added(fetch(added))
        return true
    }

    /**
     * The app let this session go since [live] was taken: a switch to another router leaves the
     * old session Idle, and [RouterSession.exec] would dial it again. See [settle].
     */
    private fun released(live: Boolean): Boolean = live && session.state.value == ConnectionState.Idle

    private class Seen(val inUci: Boolean, val live: Boolean, val iface: com.vivekkaushik.wrtpulse.ops.WgInterface?)

    /**
     * The fetch of the private key ([Commands.wgPeerFetch]). The key is shown only if it is the
     * private half of the public key uci was given, and only then is the router's copy deleted
     * ([Commands.wgPeerDiscard]), as a second command: a reply lost on the way leaves the key
     * on the router for Fetch the key again.
     */
    private suspend fun fetch(a: WgAdded): WgAdded {
        val out = try {
            session.exec(Commands.wgPeerFetch(a.prep.dir), timeoutMs = READ_TIMEOUT_MS)
        } catch (e: SshException) {
            return a.with(null, routerCopyGone = false, fetchError = "The peer is added, but the key couldn't be fetched: ${e.message}", canRetry = true)
        }
        val s = Parsers.sections(out.stdout)
        if (s.containsKey("missing")) {
            return a.with(
                null, routerCopyGone = true, canRetry = false,
                fetchError = "The router no longer has this peer's private key (a reboot clears /tmp), so it can't be " +
                    "shown. Delete the peer and add a new one.",
            )
        }
        val text = s["key"]?.trim()?.takeIf { it.isNotEmpty() }
        if (text == null) {
            return a.with(
                null, routerCopyGone = false, canRetry = true,
                fetchError = "The router didn't return the key (exit ${out.exitCode})" + (said(out)?.let { ": $it" } ?: "."),
            )
        }
        if (WgAdd.publicOf(text) != a.prep.publicKey) {
            // No use to anyone: it goes.
            return a.with(
                null, routerCopyGone = discard(a.prep.dir), canRetry = false,
                fetchError = "The key the router returned isn't the private half of the public key ${a.section} was given, so it isn't shown. Delete the peer and add a new one.",
            )
        }
        return a.with(WgPrivateKey(text), routerCopyGone = discard(a.prep.dir), fetchError = null, canRetry = false)
    }

    override suspend fun retryFetch() {
        val a = (addStep as? WgAddStep.Added)?.added ?: return
        if (a.key != null || !a.canRetry || addBusy) return
        addBusy = true
        try {
            val next = withContext(NonCancellable) { fetch(a) }
            if (addStep is WgAddStep.Added) addStep = WgAddStep.Added(next)
        } finally {
            addBusy = false
        }
    }

    /**
     * Done: the key goes from the phone with the page. If the router's copy is still there (never
     * fetched, or the delete after the fetch wasn't confirmed), it goes now; the peer stays in uci
     * either way. The page asks first when the key never reached the phone.
     */
    override suspend fun finishAdd() {
        val a = (addStep as? WgAddStep.Added)?.added
        addStep = null
        addOutcome = null
        if (a == null) return
        val leftOnRouter = !a.routerCopyGone
        if (leftOnRouter) withContext(NonCancellable) { discard(a.prep.dir) }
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
    /** Journaled (#25) as an install; the body is [installRun]. */
    suspend fun install(): String =
        session.journal.action(JournalArea.System, "Network › VPN · WireGuard", "Install ${Commands.WG_PACKAGE}", listOf(Commands.WG_INSTALL)) { installRun() }

    private suspend fun installRun(): String {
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
