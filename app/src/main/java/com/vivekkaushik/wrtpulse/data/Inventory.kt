package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.Lease
import com.vivekkaushik.wrtpulse.ops.Neigh
import com.vivekkaushik.wrtpulse.ops.NlbwHost
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.RouterDay
import com.vivekkaushik.wrtpulse.ops.ScheduleState
import com.vivekkaushik.wrtpulse.ops.Schedules
import com.vivekkaushik.wrtpulse.ops.Station
import com.vivekkaushik.wrtpulse.ops.Usage
import com.vivekkaushik.wrtpulse.ops.UsageHost
import com.vivekkaushik.wrtpulse.ops.WifiIface
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Live client list and SSID summary, fed by [Commands.CLIENTS] — one batched round trip.
 * Slower cadence than [Telemetry]: association lists don't change second to second.
 */
class Inventory(private val session: RouterSession) {

    val clients = mutableStateListOf<Client>()
    val ssids = mutableStateListOf<Ssid>()
    var stale by mutableStateOf(true); private set

    /** User renames from the local DB; applied during merge. */
    var nameOverrides by mutableStateOf<Map<String, String>>(emptyMap())

    /** null until the first tick answers; false drives the "install nlbwmon" offer. */
    var nlbwPresent by mutableStateOf<Boolean?>(null)
        private set

    /** Whether the router has a magic-packet sender; null until the first tick answers. */
    var wolPresent by mutableStateOf<Boolean?>(null)
        private set

    /** fw4 is on the router, so a pause can end by itself; null until the first tick answers. */
    var pauseSupported by mutableStateOf<Boolean?>(null)
        private set

    /** Pause rules whose end has passed, MAC → `stop_date`, waiting to be deleted. */
    private var expiredPauses: Map<String, String> = emptyMap()

    /** Expired rules already asked to go, so a delete that fails is not retried every tick. */
    private val clearedPauses = mutableSetOf<Pair<String, String>>()

    /**
     * True while expired pauses must be left alone: System › Time is changing the zone, which
     * rewrites every pause's end, and a read taken across that compares new ends against the
     * old clock ([TimeStore.pauseCleanupHeld]).
     */
    var holdPauseCleanup: () -> Boolean = { false }

    private var lastSections: Map<String, String>? = null

    // Sliding window of nlbw counter samples. nlbwmon folds long-lived flows into its
    // database only every refresh_interval (30 s by default), so rates divided over a
    // single 5 s tick read as 0,0,0,0,0,6x. Dividing over the window smooths that out.
    private val nlbwSamples = ArrayDeque<Pair<Long, Map<String, NlbwHost>>>()
    private var lastUsage: Map<String, Pair<Float, Float>> = emptyMap()

    /** Cumulative per-host counters for the current nlbwmon accounting period. */
    var totals: Map<String, NlbwHost> = emptyMap()
        private set

    /** uci's `database_interval`, as the last tick read it; "1" (nlbwmon's default) when unset. */
    var nlbwInterval by mutableStateOf<String?>(null)
        private set

    /**
     * nlbwmon counts in one-day periods (Clients › Usage can set that), so `nlbw -c json` is
     * today only, and "this period" needs the month's earlier days added: [periodBase].
     */
    val nlbwDaily: Boolean get() = Usage.isDaily(Usage.parseInterval(nlbwInterval))

    /**
     * With daily periods, each device's earlier days this month, from Clients › Usage's read
     * ([Usage.periodBase]). Added to the live counters; null until read, when the strip says
     * "today" instead of "this period".
     */
    var periodBase by mutableStateOf<Map<String, UsageHost>?>(null)
        private set

    /**
     * Bumped when the live counters fall back, which with daily periods is a new day: the
     * day that ended is a file now, and [periodBase] has to be read again to include it. Also
     * bumped when a tick's router clock is past the day cut after the last base's read
     * ([nextCut]): the app may have been in the background across it, and the first tick
     * back then sees the counters already above where they were.
     */
    var periodRolls by mutableIntStateOf(0)
        private set

    private var lastNlbwSum = -1L

    /** The [periodRolls] the last [periodBase] arrived at. */
    private var baseRolls = 0

    /**
     * nlbwmon's next day cut (00:00 UTC) after the last base's read, on the router's wall clock
     * as the tick reads it; null when no base carried its clock, or once a tick has passed it.
     */
    private var nextCut: LocalDateTime? = null

    /**
     * For the Clients strip, each time it shows with daily periods: true when [periodBase] has
     * to be read again (none has landed, or a day rolled since the last one did), false when the
     * last read, the Usage page's included, still holds. A read that was cancelled or failed
     * leaves it true, so the next visit tries again.
     */
    val periodBaseStale: Boolean get() = periodBase == null || baseRolls != periodRolls

    /**
     * Sets [periodBase] (null to drop it) and redraws the list with it. [clock] is the router's
     * clock at the read the base came from, so a later tick can tell the day it covers is over.
     */
    fun usePeriodBase(base: Map<String, UsageHost>?, clock: RouterDay? = null) {
        periodBase = base
        baseRolls = periodRolls
        nextCut = clock?.let { cutAfter(it) }
        remerge()
    }

    /** The usage figures on Clients cover today only: nlbwmon counts by day and the month's days aren't read. */
    val periodToday: Boolean get() = nlbwDaily && periodBase == null

    /** What the usage figures on Clients cover: "this period", or "today" while the month's days aren't read. */
    val periodLabel: UiText get() = UiText.res(if (periodToday) R.string.clients_period_today else R.string.clients_period_this)

    suspend fun run(tickMs: Long = 5_000L) {
        while (true) {
            tickOnce()
            delay(tickMs)
        }
    }

    suspend fun tickOnce() {
        try {
            val result = session.exec(Commands.CLIENTS, timeoutMs = 10_000)
            ingest(Parsers.sections(result.stdout), System.currentTimeMillis() / 1000)
            stale = false
            clearExpiredPauses()
        } catch (e: SshException) {
            stale = true
            if (e is SshException.HostKeyChanged) throw kotlinx.coroutines.CancellationException("blocked")
        }
    }

    /**
     * Re-applies the last snapshot, e.g. after a rename lands. Never advances the rate
     * baseline — re-reading identical counters at a later time would zero every rate.
     */
    fun remerge() {
        lastSections?.let { ingest(it, System.currentTimeMillis() / 1000, updateRates = false) }
    }

    /** Appends one counter sample and recomputes per-MAC (down, up) Mbps over the window. */
    private fun sampleUsage(hosts: List<NlbwHost>, nowEpoch: Long) {
        val byMac = hosts.associateBy { it.mac }
        // A second sample in the same epoch second (action refresh racing the loop) would
        // make dt = 0; keep the existing baseline instead.
        if (nlbwSamples.isNotEmpty() && nowEpoch <= nlbwSamples.last().first) return
        nlbwSamples.addLast(nowEpoch to byMac)
        while (nlbwSamples.size > MAX_NLBW_SAMPLES) nlbwSamples.removeFirst()
        val (oldEpoch, old) = nlbwSamples.first()
        val dt = (nowEpoch - oldEpoch).toDouble()
        if (dt <= 0) return // single sample so far — no rate yet
        lastUsage = byMac.mapNotNull { (mac, h) ->
            val prev = old[mac] ?: return@mapNotNull null
            val down = Telemetry.mbps(h.downBytes - prev.downBytes, dt)
            val up = Telemetry.mbps(h.upBytes - prev.upBytes, dt)
            mac to (down to up)
        }.toMap()
    }

    /** Fetches what an nlbwmon install would need — sizes and free space for the consent dialog. */
    suspend fun planNlbwInstall(): InstallPlan = try {
        val out = session.exec(Commands.NLBW_PLAN, timeoutMs = 60_000)
        Parsers.installPlan(Parsers.sections(out.stdout))
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, UiText.res(R.string.common_failed, e.uiText()))
    }

    /** Runs the install the user just approved. opkg on slow flash can take a while. */
    suspend fun installNlbw(): Outcome {
        val outcome = action(
            Commands.NLBW_INSTALL,
            UiText.res(R.string.clients_installed_nlbw),
            timeoutMs = 120_000,
            journal = JournalArea.System to UiText.res(R.string.clients_journal_install_nlbw),
        )
        if (outcome.ok) nlbwPresent = true
        return outcome
    }

    /** What installing etherwake would take, for the consent dialog the WoL button opens. */
    suspend fun planWolInstall(): InstallPlan = try {
        val out = session.exec(Commands.WOL_PLAN, timeoutMs = 60_000)
        Parsers.installPlan(Parsers.sections(out.stdout), pkg = "etherwake")
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, UiText.res(R.string.common_failed, e.uiText()))
    }

    suspend fun installWol(): Outcome {
        val outcome = action(
            Commands.WOL_INSTALL, UiText.res(R.string.clients_installed_wol), timeoutMs = 120_000,
            journal = JournalArea.System to UiText.res(R.string.clients_journal_install_wol),
        )
        if (outcome.ok) wolPresent = true
        return outcome
    }

    /**
     * Runs one action command, then refreshes the list so the UI shows the router's truth. A
     * [journal] (area, title) puts it in the change journal (#25); Wake on LAN has none,
     * as it changes nothing on the router.
     */
    private suspend fun action(
        command: String,
        okMessage: UiText,
        timeoutMs: Long = 15_000,
        journal: Pair<JournalArea, UiText>? = null,
    ): Outcome {
        val run: suspend () -> Outcome = {
            try {
                val result = session.exec(command, timeoutMs = timeoutMs)
                if (result.exitCode == 0) {
                    tickOnce()
                    Outcome.done(okMessage)
                } else {
                    val said = result.stderr.trim()
                    Outcome.failed(
                        failed(if (said.isEmpty()) UiText.res(R.string.common_exit_code, result.exitCode) else UiText.verbatim(said)),
                        exitCode = result.exitCode,
                    )
                }
            } catch (e: SshException) {
                Outcome.failed(failed(e.uiText()))
            }
        }
        return if (journal == null) run()
        else session.journal.action(journal.first, SCREEN, journal.second, listOf(command)) { run() }
    }

    /** A client as the journal names it: its name when the list has one, and its MAC. */
    private fun who(mac: String): UiText =
        clients.firstOrNull { it.mac.equals(mac, ignoreCase = true) }?.name?.takeIf { it.isNotBlank() && it != mac }
            ?.let { UiText.res(R.string.clients_who, it, mac) } ?: UiText.verbatim(mac)

    suspend fun setBlocked(mac: String, blocked: Boolean): Outcome = action(
        if (blocked) Commands.blockClient(mac) else Commands.unblockClient(mac),
        UiText.res(if (blocked) R.string.clients_blocked else R.string.clients_unblocked),
        journal = JournalArea.Clients to UiText.res(if (blocked) R.string.clients_journal_block else R.string.clients_journal_unblock, who(mac)),
    )

    /** The router's clock, zone, and firewall engine, for the pause sheet. */
    suspend fun routerClock(): Result<RouterClock> = RouterTimes.clock(session)

    /**
     * Writes the pause [Commands.pauseClient] builds and reports the end as the live ruleset
     * holds it — the line nft printed, not the time the app asked for.
     */
    suspend fun pause(mac: String, until: String): Outcome =
        session.journal.action(
            JournalArea.Clients, SCREEN, UiText.res(R.string.clients_journal_pause, who(mac), until),
            listOf(Commands.pauseClient(mac, until)),
        ) {
            pauseRun(mac, until)
        }

    private suspend fun pauseRun(mac: String, until: String): Outcome = try {
        val result = session.exec(Commands.pauseClient(mac, until), timeoutMs = 45_000)
        if (result.exitCode == 0) {
            tickOnce()
            val live = LIVE_END.find(result.stdout)?.groupValues?.get(1)
            Outcome.done(live?.let { UiText.res(R.string.clients_paused_live, it) } ?: UiText.res(R.string.clients_paused))
        } else {
            val said = result.stderr.trim().lines().filter { it.isNotBlank() }.take(4).joinToString("\n")
            Outcome.failed(
                failed(if (said.isEmpty()) UiText.res(R.string.common_exit_code, result.exitCode) else UiText.verbatim(said)),
                exitCode = result.exitCode,
            )
        }
    } catch (e: SshException) {
        Outcome.failed(failed(e.uiText()))
    }

    suspend fun resume(mac: String): Outcome = action(
        Commands.resumeClient(mac), UiText.res(R.string.clients_resumed),
        journal = JournalArea.Clients to UiText.res(R.string.clients_journal_resume, who(mac)),
    )

    /** Deletes pause rules whose end has passed, once per rule; the next tick shows the result. */
    private suspend fun clearExpiredPauses() {
        if (holdPauseCleanup()) return
        val due = expiredPauses.filter { (mac, stop) -> (mac to stop) !in clearedPauses }
        if (due.isEmpty()) return
        clearedPauses += due.map { it.key to it.value }
        try {
            session.exec(Commands.clearPauses(due), timeoutMs = 20_000)
        } catch (_: SshException) {
            // Nothing lost: an expired rule matches no packet, and the next connect tries again.
        }
    }

    suspend fun wake(mac: String): Outcome =
        action(Commands.wake(mac), UiText.res(R.string.clients_woke))

    suspend fun reserve(mac: String, ip: String, name: String): Outcome = action(
        Commands.reserveIp(mac, ip, name), UiText.res(R.string.clients_reserved, ip),
        journal = JournalArea.Clients to UiText.res(R.string.clients_journal_reserve, ip, who(mac)),
    )

    suspend fun release(mac: String): Outcome = action(
        Commands.releaseIp(mac), UiText.res(R.string.clients_released),
        journal = JournalArea.Clients to UiText.res(R.string.clients_journal_release, who(mac)),
    )

    private fun failed(why: UiText) = UiText.res(R.string.common_failed, why)

    internal fun ingest(sections: Map<String, String>, nowEpoch: Long, updateRates: Boolean = true) {
        lastSections = sections
        val leases = Parsers.leases(sections["leases"].orEmpty())
        val neigh = Parsers.neighEntries(sections["neigh"].orEmpty())
        val stations = Parsers.stations(sections["assoc"].orEmpty())
        val wifi = Parsers.wirelessStatus(sections["wifi"].orEmpty())
        val blocked = Parsers.blockedMacs(sections["blocked"].orEmpty())
        val reservations = Parsers.dhcpReservations(Parsers.uciShow(sections["resv"].orEmpty()))
        val (paused, expired) = pauseStates(
            Parsers.pauses(sections["paused"].orEmpty()),
            sections["clock"].orEmpty(),
        )
        expiredPauses = expired
        // Bedtime windows, against the same clock: in effect now, and the next start.
        val now = Pause.parse(sections["clock"].orEmpty())
        val schedules = Parsers.schedules(Parsers.uciShow(sections["sched"].orEmpty()))
            .mapValues { (_, s) -> Schedules.state(s.windows, s.rules, now) }

        sections["nlbwbin"]?.let { nlbwPresent = it.isNotBlank() }
        sections["nlbwint"]?.let { nlbwInterval = it.trim().ifEmpty { "1" } }
        sections["wakebin"]?.let { wolPresent = it.isNotBlank() }
        sections["fw4"]?.let { pauseSupported = it.isNotBlank() }
        val hosts = Parsers.nlbwHosts(sections["nlbw"].orEmpty())
        // Cumulative counters need no sampling — they are whatever the router reports now.
        if (sections.containsKey("nlbw")) totals = hosts.associateBy { it.mac }
        // An empty answer is nlbw failing (the tick runs it `|| true`), not a new day: it leaves
        // the last sum as it was, so the next good tick doesn't count a roll either.
        if (updateRates && hosts.isNotEmpty()) {
            val sum = hosts.sumOf { it.totalBytes }
            if (lastNlbwSum >= 0 && sum < lastNlbwSum) {
                periodRolls++
                nextCut = null
            }
            lastNlbwSum = sum
        }
        // A day cut passed that no fall in the counters showed (the app was in the background
        // across it): counted once, so the strip reads the base again.
        val cut = nextCut
        if (cut != null && now != null && !now.isBefore(cut)) {
            periodRolls++
            nextCut = null
        }
        if (updateRates) sampleUsage(hosts, nowEpoch)
        // null = nlbwmon absent (PHY link rates are the honest fallback); with it installed,
        // a MAC with no data must read "—", never its link rate.
        val usage = if (nlbwPresent == true) lastUsage else null

        val merged =
            merge(leases, neigh, stations, wifi, nowEpoch, blocked, nameOverrides, usage, withBase(totals), reservations, paused, schedules)
        clients.clear(); clients.addAll(merged)

        val bySsid = wifi.groupBy { it.ssid }
        val stationIfaces = stations.groupBy { it.iface }
        ssids.clear()
        ssids.addAll(
            bySsid.map { (name, ifaces) ->
                Ssid(
                    name = name,
                    bands = ifaces.map { it.band }.distinct().sorted(),
                    clients = ifaces.sumOf { stationIfaces[it.ifname]?.size ?: 0 },
                    enabled = ifaces.any { it.up },
                )
            }.sortedByDescending { it.clients }
        )
    }

    /** The live counters plus [periodBase] when nlbwmon counts by day; the counters alone otherwise. */
    private fun withBase(live: Map<String, NlbwHost>): Map<String, NlbwHost> {
        val base = periodBase?.takeIf { nlbwDaily } ?: return live
        return (live.keys + base.keys).associateWith { mac ->
            val l = live[mac]
            val b = base[mac]
            NlbwHost(mac, (l?.downBytes ?: 0) + (b?.down ?: 0), (l?.upBytes ?: 0) + (b?.up ?: 0), l?.apps.orEmpty())
        }
    }

    companion object {
        /**
         * nlbwmon's first day cut after [clock] (it counts days from 00:00 UTC), as the router's
         * wall clock reads it with [clock]'s offset.
         */
        fun cutAfter(clock: RouterDay): LocalDateTime {
            val cut = (Math.floorDiv(clock.epoch, 86_400L) + 1) * 86_400L
            return LocalDateTime.ofEpochSecond(cut, 0, ZoneOffset.ofTotalSeconds(clock.offsetSeconds))
        }


        /** The journal's screen for every change made here. */
        private val SCREEN: UiText = UiText.res(R.string.clients_title)

        /** 8 samples x 5 s ticks ≈ a 40 s window — longer than nlbwmon's 30 s refresh. */
        const val MAX_NLBW_SAMPLES = 8

        /** The end nft printed for a pause rule: `meta time <= "2026-12-02 21:40:00"`. */
        private val LIVE_END = Regex("""meta time <= "([^"]+)"""")

        /**
         * Splits the router's pause rules into the running ones, with the time left on the
         * router's own [clock], and the expired ones (MAC → `stop_date`) to delete. A rule
         * whose end has come is not a pause, whether or not it has been deleted yet. With no
         * readable clock nothing can be timed, so nothing is shown as paused or deleted.
         */
        fun pauseStates(
            pauses: Map<String, String>,
            clock: String,
        ): Pair<Map<String, PauseState>, Map<String, String>> {
            val running = mutableMapOf<String, PauseState>()
            val expired = mutableMapOf<String, String>()
            for ((mac, stop) in pauses) {
                val left = Pause.secondsLeft(stop, clock) ?: continue
                if (left > 0) running[mac] = PauseState(stop, left) else expired[mac] = stop
            }
            return running to expired
        }

        /** iwinfo signal → the 4-bar meter the design uses. */
        fun barsFor(dbm: Int): Int = when {
            dbm >= -55 -> 4
            dbm >= -65 -> 3
            dbm >= -73 -> 2
            else -> 1
        }

        fun leaseLabel(expiry: Long, nowEpoch: Long): UiText? {
            val left = expiry - nowEpoch
            return when {
                expiry <= 0 || left <= 0 -> null
                left >= 3600 -> (left / 3600).toInt().let { UiText.plural(R.plurals.clients_lease_h, it) }
                else -> (left / 60).coerceAtLeast(1).toInt().let { UiText.plural(R.plurals.clients_lease_min, it) }
            }
        }

        /**
         * Wireless = in an assoclist. Wired = LAN-bridge neighbour that isn't wireless.
         * Offline = has a live DHCP lease but no presence on the network right now.
         */
        fun merge(
            leases: List<Lease>,
            neigh: List<Neigh>,
            stations: List<Station>,
            wifi: List<WifiIface>,
            nowEpoch: Long,
            blockedMacs: Set<String> = emptySet(),
            nameOverrides: Map<String, String> = emptyMap(),
            usage: Map<String, Pair<Float, Float>>? = null,
            totals: Map<String, NlbwHost> = emptyMap(),
            reservations: Map<String, String> = emptyMap(),
            paused: Map<String, PauseState> = emptyMap(),
            schedules: Map<String, ScheduleState> = emptyMap(),
        ): List<Client> {
            val leaseByMac = leases.associateBy { it.mac }
            val ifaceInfo = wifi.associateBy { it.ifname }
            val lanNeigh = neigh
                .filter { it.dev.startsWith("br-") && !it.ip.contains(':') && it.state != "FAILED" }
                .associateBy { it.mac }

            fun name(mac: String) = nameOverrides[mac]
                ?: leaseByMac[mac]?.hostname
                ?: "device-${mac.takeLast(5).replace(":", "")}"

            fun lease(mac: String) = leaseByMac[mac]

            val wireless = stations.map { st ->
                val info = ifaceInfo[st.iface]
                val bars = barsFor(st.signalDbm)
                Client(
                    name = name(st.mac),
                    ip = lease(st.mac)?.ip ?: lanNeigh[st.mac]?.ip ?: "—",
                    mac = st.mac,
                    network = info?.let { "${it.ssid} · ${it.band}" } ?: st.iface,
                    bars = bars,
                    editable = true,
                    blocked = st.mac in blockedMacs,
                    signalDbm = st.signalDbm,
                    leaseLabel = lease(st.mac)?.let { leaseLabel(it.expiry, nowEpoch) },
                    // Real usage from nlbwmon when installed (missing MAC = no data, shown
                    // as "—"); iwinfo PHY link rates only when nlbwmon is absent
                    // (TX is router->client, so it maps to "down").
                    downMbps = if (usage != null) usage[st.mac]?.first else st.txMbps.toFloat(),
                    upMbps = if (usage != null) usage[st.mac]?.second else st.rxMbps.toFloat(),
                    usageDown = totals[st.mac]?.downBytes,
                    usageUp = totals[st.mac]?.upBytes,
                    apps = totals[st.mac]?.topApps.orEmpty(),
                    staticIp = reservations[st.mac],
                    pause = paused[st.mac],
                    schedule = schedules[st.mac],
                )
            }
            val wirelessMacs = wireless.map { it.mac }.toSet()

            val wired = lanNeigh.values
                .filter { it.mac !in wirelessMacs }
                .map { n ->
                    Client(
                        name = name(n.mac),
                        ip = n.ip,
                        mac = n.mac,
                        network = "LAN",
                        bars = -1,
                        editable = true,
                        blocked = n.mac in blockedMacs,
                        leaseLabel = lease(n.mac)?.let { leaseLabel(it.expiry, nowEpoch) },
                        downMbps = usage?.get(n.mac)?.first,
                        upMbps = usage?.get(n.mac)?.second,
                        usageDown = totals[n.mac]?.downBytes,
                        usageUp = totals[n.mac]?.upBytes,
                        apps = totals[n.mac]?.topApps.orEmpty(),
                        staticIp = reservations[n.mac],
                        pause = paused[n.mac],
                        schedule = schedules[n.mac],
                    )
                }
            val onlineMacs = wirelessMacs + wired.map { it.mac }

            val offline = leases
                .filter { it.mac !in onlineMacs && it.expiry > nowEpoch }
                .map { l ->
                    Client(
                        name = nameOverrides[l.mac] ?: l.hostname ?: "device-${l.mac.takeLast(5).replace(":", "")}",
                        ip = l.ip,
                        mac = l.mac,
                        network = "",
                        bars = -1,
                        editable = true,
                        blocked = l.mac in blockedMacs,
                        offline = true,
                        usageDown = totals[l.mac]?.downBytes,
                        usageUp = totals[l.mac]?.upBytes,
                        apps = totals[l.mac]?.topApps.orEmpty(),
                        staticIp = reservations[l.mac],
                        pause = paused[l.mac],
                        schedule = schedules[l.mac],
                    )
                }

            return (wireless.sortedByDescending { it.bars } + wired.sortedBy { it.name } + offline.sortedBy { it.name })
        }
    }
}
