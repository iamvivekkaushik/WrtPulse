package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.Iperf3Client
import com.vivekkaushik.wrtpulse.net.IperfException
import com.vivekkaushik.wrtpulse.net.IperfResult
import com.vivekkaushik.wrtpulse.net.IperfSample
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.CpuLoad
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.LinkDirection
import com.vivekkaushik.wrtpulse.ops.LinkLeg
import com.vivekkaushik.wrtpulse.ops.LinkProbe
import com.vivekkaushik.wrtpulse.ops.LinkServer
import com.vivekkaushik.wrtpulse.ops.LinkTest
import com.vivekkaushik.wrtpulse.ops.LinkTick
import com.vivekkaushik.wrtpulse.ops.LinkVerdict
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

enum class LinkPhase { IDLE, STARTING, DOWNLOAD, UPLOAD, STOPPING, DONE, STOPPED, FAILED }

/**
 * Network › Link speed test: iperf3 between this phone and the router, so the number is the
 * local link's (Wi-Fi or cable) and not the ISP's. The router runs `iperf3 -s` for one test at a time, started
 * and ended over SSH; the phone is the client ([Iperf3Client]); the router's CPU is read each
 * second while it runs, because a small router serving the test is often the limit itself.
 *
 * Runs are launched in [scope] — the app's, not the screen's — so that leaving mid-test still
 * ends the server on the router (as System › Diagnostics does).
 */
class LinkTestStore(
    private val session: RouterSession,
    private val scope: CoroutineScope,
    private val client: Iperf3Client = Iperf3Client(),
    /** Holds the dashboard's own polling off while a test runs: it is load on the CPU being read. */
    private val pause: (Boolean) -> Unit = {},
    /** The port the phone dials; the router's is [LinkTest.PORT], and only a test has another. */
    private val port: Int = LinkTest.PORT,
    /** The server choice kept on this phone for this router: another server or not, and what was typed. */
    savedOwn: Boolean = false,
    savedServer: String = "",
    private val onServerChange: (own: Boolean, server: String) -> Unit = { _, _ -> },
) {
    private var ownState by mutableStateOf(savedOwn)
    private var serverState by mutableStateOf(savedServer)

    /** True to test against an iperf3 server of the user's own instead of the router. */
    var useOwnServer: Boolean
        get() = ownState
        set(v) {
            ownState = v
            onServerChange(v, serverState)
        }

    /** The other server as typed: `host` or `host:port`. */
    var ownServerText: String
        get() = serverState
        set(v) {
            serverState = v
            onServerChange(ownState, v)
        }

    /** [ownServerText] read as a server, or null while it isn't one. */
    val ownServer: LinkServer? get() = LinkTest.parseServer(serverState)

    /** Whether Start can go: a server to dial, iperf3 on the router or a valid other one. */
    val ready: Boolean
        get() = if (useOwnServer) ownServer != null else probe?.iperf == true

    var loaded by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var loadError by mutableStateOf<UiText?>(null)
        private set
    var probe by mutableStateOf<LinkProbe?>(null)
        private set

    var direction by mutableStateOf(LinkDirection.BOTH)
    var seconds by mutableStateOf(10)

    var phase by mutableStateOf(LinkPhase.IDLE)
        private set
    var error by mutableStateOf<UiText?>(null)
        private set

    /** The current leg, second by second. */
    val bars = mutableStateListOf<Double>()
    val cpuBars = mutableStateListOf<Int>()
    var cpuNow by mutableStateOf<CpuLoad?>(null)
        private set
    var signalNow by mutableStateOf<Int?>(null)
        private set
    var phyNow by mutableStateOf<Double?>(null)
        private set

    /** The legs finished so far in this run, or the last run's. */
    var legs by mutableStateOf(emptyList<LinkLeg>())
        private set
    var verdict by mutableStateOf<LinkVerdict?>(null)
        private set

    /** How long the run in hand was asked to take each way; the picker may have moved since. */
    var runSeconds by mutableStateOf(10)
        private set

    /** The run in hand's legs, in order: true is a download. */
    var runWays by mutableStateOf(listOf(true, false))
        private set

    /** The address the run in hand dialled, so the result says which server it measured. */
    var runHost by mutableStateOf<String?>(null)
        private set

    /** The other server the run in hand dialled; null when it was the router. */
    var runServer by mutableStateOf<LinkServer?>(null)
        private set

    val running: Boolean
        get() = phase == LinkPhase.STARTING || phase == LinkPhase.DOWNLOAD || phase == LinkPhase.UPLOAD || phase == LinkPhase.STOPPING

    /** The address the phone dials: the router's own end of the SSH session, else the saved host. */
    val host: String
        get() = probe?.serverIp?.takeIf { LinkTest.safeAddress(it) } ?: session.target.host

    /** The server's command line, for the page to show before and while it runs. */
    val serverCommand: String get() = LinkTest.serverShown(probe?.serverIp)

    private var job: Job? = null

    suspend fun load() {
        if (loading) return
        loading = true
        try {
            read()
        } finally {
            loading = false
        }
    }

    private suspend fun read(): LinkProbe? = try {
        LinkTest.probe(session.exec(LinkTest.PROBE, timeoutMs = 15_000).stdout).also { ingest(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        loadError = if (e.message != null) e.uiText() else UiText.res(R.string.common_no_answer)
        null
    }

    internal fun ingest(p: LinkProbe) {
        probe = p
        loaded = true
        loadError = null
        if (!running) {
            signalNow = p.station?.signalDbm
            phyNow = p.station?.txMbps
        }
    }

    /** What installing iperf3 would take, for the consent dialog. */
    suspend fun planInstall(): InstallPlan = try {
        val out = session.exec(Commands.installPlan(LinkTest.PACKAGE), timeoutMs = DiagnosticsStore.PLAN_TIMEOUT_MS)
        Parsers.installPlan(Parsers.sections(out.stdout), LinkTest.PACKAGE)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        InstallPlan("opkg", emptyList(), null, UiText.res(R.string.common_failed, e.uiText()))
    }

    /**
     * The install the user approved, then a fresh read: the page goes by whether the router
     * has an `iperf3` to run now, not by the package manager's exit code. iperf3 ships no init
     * script, so nothing is enabled or left running.
     */
    suspend fun install(): Outcome = session.journal.action(
        JournalArea.Network, UiText.res(R.string.link_title), UiText.res(R.string.link_journal_install),
        listOf(Commands.installPackage(LinkTest.PACKAGE)),
    ) {
        val result = try {
            session.exec(Commands.installPackage(LinkTest.PACKAGE), timeoutMs = DiagnosticsStore.INSTALL_TIMEOUT_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val after = read()
        when {
            after?.iperf == true -> Outcome.done(UiText.res(R.string.link_install_done))
            result != null && !result.ok -> Outcome.failed(
                UiText.res(
                    R.string.common_failed,
                    DiagnosticsStore.said(result)?.let { UiText.verbatim(it) } ?: UiText.res(R.string.common_exit_code, result.exitCode),
                ),
                result.exitCode,
            )
            else -> Outcome.failed(UiText.res(R.string.common_failed, UiText.res(R.string.link_install_missing)))
        }
    }

    /** A remove under way: no run starts while the package manager takes iperf3 away. */
    var removing by mutableStateOf(false)
        private set

    /** What the last remove came to, for the page. */
    var removeOutcome by mutableStateOf<UiText?>(null)
        private set

    /**
     * [remove] in the app's scope, not the page's: leaving the result page mid-remove must not
     * cut it off before its re-read, or the page would go on thinking iperf3 is there.
     */
    fun startRemove() {
        if (removing || running) return
        removing = true
        removeOutcome = null
        scope.launch {
            try {
                removeOutcome = remove().text
            } finally {
                removing = false
            }
        }
    }

    /** Takes iperf3 off the router again. */
    suspend fun remove(): Outcome = session.journal.action(
        JournalArea.Network, UiText.res(R.string.link_title), UiText.res(R.string.link_journal_remove),
        listOf(Commands.removePackage(LinkTest.PACKAGE)),
    ) {
        val result = try {
            session.exec(Commands.removePackage(LinkTest.PACKAGE), timeoutMs = DiagnosticsStore.INSTALL_TIMEOUT_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@action Outcome.failed(UiText.res(R.string.common_failed, e.uiText()))
        }
        val after = read()
        if (after != null && !after.iperf) Outcome.done(UiText.res(R.string.link_remove_done))
        else Outcome.failed(UiText.res(R.string.common_failed, UiText.res(R.string.common_exit_code, result.exitCode)), result.exitCode)
    }

    /**
     * Starts a run. False when one is going, iperf3 is being removed, or there is no server to
     * dial: no iperf3 on the router, or another server that doesn't read as one.
     */
    fun start(): Boolean {
        if (running || removing || !ready) return false
        val own = if (useOwnServer) ownServer else null
        val ways = when (direction) {
            LinkDirection.BOTH -> listOf(true, false)
            LinkDirection.DOWNLOAD -> listOf(true)
            LinkDirection.UPLOAD -> listOf(false)
        }
        val each = seconds
        runSeconds = each
        runWays = ways
        runServer = own
        runHost = own?.shown ?: host
        legs = emptyList()
        verdict = null
        error = null
        removeOutcome = null
        clearLive()
        phase = LinkPhase.STARTING
        job = scope.launch {
            pause(true)
            try {
                val done = mutableListOf<LinkLeg>()
                for (down in ways) {
                    clearLive()
                    done += leg(down, each, own)
                    legs = done.toList()
                }
                verdict = LinkTest.verdict(probe?.station != null, done, own = own != null)
                phase = LinkPhase.DONE
            } catch (e: CancellationException) {
                throw e
            } catch (e: IperfException) {
                error = explain(e, own)
                phase = LinkPhase.FAILED
            } catch (e: Exception) {
                error = if (e.message != null) e.uiText() else UiText.res(R.string.common_no_answer)
                phase = LinkPhase.FAILED
            } finally {
                pause(false)
            }
        }
        return true
    }

    /** Ends the run, on the router too. Called by Stop and by leaving the screen. */
    fun stop() {
        if (!running || phase == LinkPhase.STOPPING) return
        phase = LinkPhase.STOPPING
        val going = job
        // Cancelled here, not from a coroutine queued behind the run's own: a leg resuming in
        // between would set its phase over STOPPING. Once the run has ended it is stopped,
        // whatever phase it got to on the way.
        going?.cancel()
        scope.launch {
            going?.join()
            phase = LinkPhase.STOPPED
        }
    }

    /** Back to the set-up page: the last run's result is put away. */
    fun reset() {
        if (running) return
        legs = emptyList()
        verdict = null
        error = null
        phase = LinkPhase.IDLE
        clearLive()
    }

    private fun clearLive() {
        bars.clear()
        cpuBars.clear()
        cpuNow = null
    }

    /**
     * One direction: a server for one test on the router, the monitor beside it, the phone's
     * client against it. Whatever way it ends — done, failed, cancelled — the server is looked
     * for again and ended if it is still there. Against [own], a server of the user's, nothing
     * is started or ended: the router only reads its CPU and the phone's link.
     */
    private suspend fun leg(down: Boolean, each: Int, own: LinkServer?): LinkLeg = coroutineScope {
        val link = session.ensureConnected()
        val p = probe
        val announced = CompletableDeferred<Int?>()
        val said = mutableListOf<String>()
        // Set when the server's stream ends by itself: iperf3 exited. A cancel ends the reading
        // of it and nothing else, so only this says the process is gone.
        var exited = false
        val server = if (own != null) null else launch {
            try {
                link.stream(LinkTest.serverRun(p?.serverIp, each + REAP_MARGIN_S)).collect { line ->
                    val pid = if (!announced.isCompleted) LinkTest.pidOf(line) else null
                    if (pid != null) announced.complete(pid) else synchronized(said) { said += line }
                }
                exited = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A stream that fails says the same as one that ends: the server is not there.
            } finally {
                announced.complete(null)
            }
        }
        val pid = if (server == null) null else withTimeoutOrNull(PID_WAIT_MS) { announced.await() }
        var ok = false
        val loads = mutableListOf<CpuLoad>()
        val ticks = mutableListOf<LinkTick>()
        val monitor = launch {
            val reader = LinkTest.TickReader()
            try {
                link.stream(LinkTest.monitor(each + MONITOR_MARGIN_S, p?.station?.iface, p?.clientMac)).collect { line ->
                    val tick = reader.feed(line) ?: return@collect
                    val before = ticks.lastOrNull()
                    ticks += tick
                    tick.signalDbm?.let { signalNow = it }
                    (if (down) tick.txMbps else tick.rxMbps)?.let { phyNow = it }
                    val load = before?.let { LinkTest.load(it, tick) } ?: return@collect
                    loads += load
                    cpuNow = load
                    cpuBars += load.busyPct
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The test is worth having without the CPU beside it.
            }
        }
        try {
            if (server != null && pid == null) throw IperfException(IperfException.Kind.SERVER, serverSaid(said))
            phase = if (down) LinkPhase.DOWNLOAD else LinkPhase.UPLOAD
            val onSample: (IperfSample) -> Unit = { sample -> bars += sample.mbps }
            val result = if (server == null) {
                // A server of the user's is either listening or not: no start-up to wait out.
                val to = own ?: throw IllegalStateException("no server to dial")
                client.run(to.host, to.port, each, reverse = down, onSample = onSample)
            } else {
                dial(server, said) { client.run(host, port, each, reverse = down, onSample = onSample) }
            }
            ok = true
            legOf(down, result, loads.toList(), ticks.toList())
        } finally {
            monitor.cancel()
            if (server != null) withContext(NonCancellable) {
                // `-1` has the server exit once its test is through; anything else is ended here.
                if (ok) withTimeoutOrNull(SERVER_EXIT_MS) { server.join() }
                if (!exited && pid != null) {
                    runCatching { session.exec(LinkTest.serverStop(pid), timeoutMs = 15_000) }
                }
                server.cancel()
            }
        }
    }

    /**
     * The server takes a moment to listen after its PID is printed, more on a small router, so
     * a refusal is retried while the server is still there. Once its stream has ended it is
     * not coming, and what it printed is why.
     */
    private suspend fun dial(server: Job, said: List<String>, run: suspend () -> IperfResult): IperfResult {
        var tries = 0
        while (true) {
            try {
                return run()
            } catch (e: IperfException) {
                if (e.kind != IperfException.Kind.REFUSED) throw e
                if (!server.isActive) throw IperfException(IperfException.Kind.SERVER, serverSaid(said), e)
                if (++tries >= DIAL_TRIES) throw e
                delay(DIAL_RETRY_MS)
            }
        }
    }

    private fun serverSaid(said: List<String>): String? = synchronized(said) {
        said.lastOrNull { it.contains("error", ignoreCase = true) } ?: said.lastOrNull { it.isNotBlank() }
    }?.trim()

    private fun legOf(down: Boolean, r: IperfResult, loads: List<CpuLoad>, ticks: List<LinkTick>): LinkLeg {
        val coreCount = loads.maxOfOrNull { it.cores.size } ?: 0
        val perCore = (0 until coreCount).map { i -> loads.mapNotNull { it.cores.getOrNull(i) }.average().roundToInt() }
        val rates = ticks.mapNotNull { if (down) it.txMbps else it.rxMbps }
        val st = probe?.station
        return LinkLeg(
            download = down,
            mbps = r.mbps,
            seconds = r.seconds,
            perSecond = r.samples.map { it.mbps },
            retransmits = r.retransmits,
            cpuPct = loads.takeIf { it.isNotEmpty() }?.map { it.busyPct }?.average()?.roundToInt(),
            hottestCorePct = perCore.maxOrNull(),
            irqPct = loads.takeIf { it.isNotEmpty() }?.map { it.irqPct }?.average()?.roundToInt(),
            iperfCpuPct = r.serverCpuPct?.roundToInt(),
            signalDbm = ticks.mapNotNull { it.signalDbm }.takeIf { it.isNotEmpty() }?.average()?.roundToInt() ?: st?.signalDbm,
            phyMbps = rates.takeIf { it.isNotEmpty() }?.average() ?: st?.let { if (down) it.txMbps else it.rxMbps }?.takeIf { it > 0 },
        )
    }

    private fun explain(e: IperfException, own: LinkServer?): UiText {
        val detail = e.message?.takeIf { it != e.kind.name }
        if (own != null) {
            return when (e.kind) {
                IperfException.Kind.REFUSED -> UiText.res(R.string.link_error_own_refused, own.address)
                IperfException.Kind.UNREACHABLE -> UiText.res(R.string.link_error_own_unreachable, own.address)
                IperfException.Kind.BUSY -> UiText.res(R.string.link_error_own_busy)
                IperfException.Kind.SERVER ->
                    if (detail != null) UiText.res(R.string.link_error_own_server, detail) else UiText.res(R.string.link_error_lost)
                IperfException.Kind.LOST, IperfException.Kind.PROTOCOL -> UiText.res(R.string.link_error_lost)
            }
        }
        return when (e.kind) {
            IperfException.Kind.REFUSED -> UiText.res(R.string.link_error_refused, host, LinkTest.PORT)
            IperfException.Kind.UNREACHABLE -> UiText.res(R.string.link_error_unreachable, host, LinkTest.PORT)
            IperfException.Kind.BUSY -> UiText.res(R.string.link_error_busy)
            IperfException.Kind.SERVER ->
                if (detail != null) UiText.res(R.string.link_error_server, detail) else UiText.res(R.string.link_error_no_server)
            // The client's own reasons are not in the app's languages; the page says what happened.
            IperfException.Kind.LOST, IperfException.Kind.PROTOCOL -> UiText.res(R.string.link_error_lost)
        }
    }

    companion object {
        /** How long the router's reaper gives a test beyond its own length before ending the server. */
        const val REAP_MARGIN_S = 30

        /** The monitor outlasts the test by the start-up and the results exchange. */
        const val MONITOR_MARGIN_S = 10
        const val PID_WAIT_MS = 8_000L
        const val SERVER_EXIT_MS = 2_000L
        const val DIAL_TRIES = 20
        const val DIAL_RETRY_MS = 200L

        /** Prefs keys for the server choice, kept on this phone per router. */
        fun ownKey(router: String) = "link_own:$router"
        fun serverKey(router: String) = "link_server:$router"
    }
}
