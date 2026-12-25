package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.Inventory
import com.vivekkaushik.wrtpulse.text.UiText
import org.json.JSONObject

/**
 * Background alerts (#17): what to watch on a router, what one check read, and what that
 * means for the notifications. Everything here is plain data and pure decisions, so the
 * worker's behaviour is held by JVM tests; `data/AlertWork.kt` only wires it to Android.
 */
enum class AlertKind(val key: String) {
    /** No SSH answer, a changed host key, or the saved sign-in refused. */
    Offline("offline"),
    NewDevice("new_device"),
    Flash("flash"),
    /** owut's upgrade-server check, once a day; offered only where owut is installed. */
    Firmware("firmware");

    companion object {
        fun of(key: String): AlertKind? = entries.firstOrNull { it.key == key }
    }
}

/** One router's alert choices. With [enabled] empty, nothing runs for it. */
data class AlertSettings(
    val enabled: Set<AlertKind> = emptySet(),
    /** Overlay use, in percent, at which "flash nearly full" fires. */
    val flashPct: Int = DEFAULT_FLASH_PCT,
    /**
     * Check from any network, not only from home: for a router reached over a VPN or a public
     * address. Off, the check runs only on Wi-Fi or Ethernet and only alerts "not answering"
     * or a changed key on the network where the router last answered (see [Alerts.plan]).
     */
    val anyNetwork: Boolean = false,
) {
    val any: Boolean get() = enabled.isNotEmpty()

    fun with(kind: AlertKind, on: Boolean) = copy(enabled = if (on) enabled + kind else enabled - kind)

    fun toJson(): String = JSONObject()
        .put("enabled", enabled.joinToString(",") { it.key })
        .put("flashPct", flashPct)
        .put("anyNetwork", anyNetwork)
        .toString()

    companion object {
        const val DEFAULT_FLASH_PCT = 90
        val FLASH_STEPS = listOf(80, 85, 90, 95)

        fun fromJson(json: String?): AlertSettings {
            val o = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return AlertSettings()
            return AlertSettings(
                enabled = o.optString("enabled").split(',').mapNotNull { AlertKind.of(it.trim()) }.toSet(),
                flashPct = o.optInt("flashPct", DEFAULT_FLASH_PCT).coerceIn(50, 99),
                anyNetwork = o.optBoolean("anyNetwork", false),
            )
        }
    }
}

/**
 * A client seen online in one check. Kept only for the notification; never persisted.
 * [network] is blank for a device that holds a lease but is not online now.
 */
data class SeenClient(val mac: String, val name: String, val ip: String, val network: String)

/**
 * What one check read, small enough to keep: the alert inputs plus what the home-screen
 * widget (#22) draws — reachable, clients, uptime, and the upstream's average rate since the
 * previous check, when both checks could read its counters.
 */
data class RouterSnapshot(
    val epochMs: Long,
    val reachable: Boolean,
    val uptimeS: Long? = null,
    val clientCount: Int? = null,
    val flashPct: Int? = null,
    val flashFreeKb: Long? = null,
    val rxBytes: Long? = null,
    val txBytes: Long? = null,
    /** Bytes per second, averaged since the previous check; null without two readings. */
    val rxBps: Long? = null,
    val txBps: Long? = null,
    /** The seconds [rxBps] and [txBps] are averaged over: the time since the previous reading. */
    val rateWindowS: Long? = null,
    /** Whether owut is installed; null when the check could not tell. */
    val owut: Boolean? = null,
    /** How much the check read off the router, for the "3.1 kB" on the settings screen. */
    val bytesRead: Int = 0,
) {
    fun toJson(): String = JSONObject().apply {
        put("epochMs", epochMs)
        put("reachable", reachable)
        uptimeS?.let { put("uptimeS", it) }
        clientCount?.let { put("clientCount", it) }
        flashPct?.let { put("flashPct", it) }
        flashFreeKb?.let { put("flashFreeKb", it) }
        rxBytes?.let { put("rxBytes", it) }
        txBytes?.let { put("txBytes", it) }
        rxBps?.let { put("rxBps", it) }
        txBps?.let { put("txBps", it) }
        rateWindowS?.let { put("rateWindowS", it) }
        owut?.let { put("owut", it) }
        put("bytesRead", bytesRead)
    }.toString()

    companion object {
        fun fromJson(json: String?): RouterSnapshot? {
            val o = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
            fun long(k: String) = if (o.has(k)) o.optLong(k) else null
            return RouterSnapshot(
                epochMs = o.optLong("epochMs"),
                reachable = o.optBoolean("reachable"),
                uptimeS = long("uptimeS"),
                clientCount = if (o.has("clientCount")) o.optInt("clientCount") else null,
                flashPct = if (o.has("flashPct")) o.optInt("flashPct") else null,
                flashFreeKb = long("flashFreeKb"),
                rxBytes = long("rxBytes"),
                txBytes = long("txBytes"),
                rxBps = long("rxBps"),
                txBps = long("txBps"),
                rateWindowS = long("rateWindowS"),
                owut = if (o.has("owut")) o.optBoolean("owut") else null,
                bytesRead = o.optInt("bytesRead"),
            )
        }
    }
}

/** A check's reading: the snapshot to keep, and the devices online now or holding a live lease. */
data class PollRead(val snapshot: RouterSnapshot, val clients: List<SeenClient>)

/** Where the phone is, as far as the home check needs to know. No Wi-Fi name: that needs location. */
data class NetView(
    /** On Wi-Fi or Ethernet (a VPN on top doesn't count against it). */
    val onLocalNetwork: Boolean,
    /**
     * One key per Wi-Fi or Ethernet network the phone is on now ([Alerts.netKey]): that
     * connection, its IPv4 gateway, DHCP server and DNS domains.
     */
    val keys: Set<String> = emptySet(),
    /** A VPN is up: the dial may go through it, so its silence says nothing about this network. */
    val vpn: Boolean = false,
)

/** Whether to dial at all, and what silence would mean. */
sealed interface CheckPlan {
    /** Not on Wi-Fi or Ethernet, and not set to check from any network. */
    data object Skip : CheckPlan

    /**
     * Dial. [silenceIsDown]: the phone is on the network where the router last answered with
     * its pinned key (or the user asked for any network), so no answer means the router is
     * down and a different key is news. Otherwise either just means "not home": another
     * network can hand out the same address. [away] says why, for the settings screen.
     */
    data class Dial(val silenceIsDown: Boolean, val away: AwayWhy? = null) : CheckPlan
}

/** Why a silence (or a stranger's key) only meant "not home", kept in [AlertState.lastAway]. */
enum class AwayWhy(val key: String) {
    /** A VPN is up: the dial may go through it. */
    Vpn("vpn"),
    /** The router has not yet answered with its key on any network the app saw. */
    NotSeen("not_seen"),
    /** Not the network it last answered on (or that Wi-Fi rejoined before it answered). */
    OtherNetwork("other_network"),
    /**
     * A host with another key answered at the router's address, on another network. Only in a
     * state stored before that became [CheckOutcome.KeyElsewhere] (#17 round 2); read, never written.
     */
    StrangerKey("stranger_key");

    companion object {
        fun of(key: String?): AwayWhy? = entries.firstOrNull { it.key == key }
    }
}

/** How the dial went. Credentials are only ever sent after the pinned host key matched. */
sealed interface DialOutcome {
    data class Answered(val read: PollRead) : DialOutcome
    /** The router presented a key other than the pinned one. Nothing was sent; nothing is trusted. */
    data class KeyChanged(val presented: String) : DialOutcome
    /** No pin for the key type it offered — a user decision the background never makes. */
    data object NotPinned : DialOutcome
    data object AuthRejected : DialOutcome
    data object NoCredential : DialOutcome
    data class Silent(val why: String) : DialOutcome
}

/** What a check should post. */
sealed interface AlertNote {
    val kind: AlertKind

    data class NotAnswering(val sinceMs: Long?) : AlertNote { override val kind = AlertKind.Offline }
    data object SignInRefused : AlertNote { override val kind = AlertKind.Offline }
    /**
     * A key other than the pinned one answered at the router's address. [atHome]: on the
     * connection where the router last answered with its pin, so it is the router's key that
     * changed. Otherwise the check can't tell that from another network's device at the same
     * address (or the home Wi-Fi rejoined after the router's own reboot), and says both.
     */
    data class KeyChanged(val presented: String, val atHome: Boolean = true) : AlertNote { override val kind = AlertKind.Offline }
    data class NewDevices(val clients: List<SeenClient>) : AlertNote { override val kind = AlertKind.NewDevice }
    data class FlashFull(val pct: Int, val freeKb: Long?) : AlertNote { override val kind = AlertKind.Flash }
    data class FirmwareUpdate(val from: String?, val to: String, val safe: Boolean) : AlertNote {
        override val kind = AlertKind.Firmware
    }
}

/** What the worker remembers between checks, per router, so each alert fires once per event. */
data class AlertState(
    val lastAnswerMs: Long? = null,
    /** "Not answering" (or "sign-in refused") is posted and not yet cleared by an answer. */
    val downAlerted: Boolean = false,
    /** The presented key fingerprint already alerted on, so one strange key alerts once. */
    val keyAlerted: String? = null,
    val flashAlerted: Boolean = false,
    /** The first check records every device without alerting, so the existing ones don't. */
    val seeded: Boolean = false,
    val firmwareCheckedMs: Long = 0,
    /** The version a firmware alert was posted for. */
    val firmwareAlerted: String? = null,
    val lastCheckMs: Long? = null,
    /** What the last answered check read off the router, for "3.1 kB" on the settings screen. */
    val lastReadBytes: Int? = null,
    /** How the last check ended, for the home-screen widget (#22) to say why its numbers are old. */
    val lastOutcome: CheckOutcome? = null,
    /**
     * The [NetView.keys] of the networks the phone was on when the router last answered there
     * with its pinned key, no VPN up: "home". Replaced by every such answer.
     */
    val homeKeys: Set<String> = emptySet(),
    /** Why the last check counted as [CheckOutcome.Away]; null for any other outcome. */
    val lastAway: AwayWhy? = null,
    /**
     * Keys that answered off the home connection and were alerted on, newest last, at most
     * [Alerts.MAX_STRANGER_KEYS]. Not cleared by an answer at home, so another network's device
     * at the same address alerts once, not on every visit.
     */
    val strangerKeys: List<String> = emptyList(),
) {
    fun toJson(): String = JSONObject().apply {
        lastAnswerMs?.let { put("lastAnswerMs", it) }
        put("downAlerted", downAlerted)
        keyAlerted?.let { put("keyAlerted", it) }
        put("flashAlerted", flashAlerted)
        put("seeded", seeded)
        put("firmwareCheckedMs", firmwareCheckedMs)
        firmwareAlerted?.let { put("firmwareAlerted", it) }
        lastCheckMs?.let { put("lastCheckMs", it) }
        lastReadBytes?.let { put("lastReadBytes", it) }
        lastOutcome?.let { put("lastOutcome", it.key) }
        if (homeKeys.isNotEmpty()) put("homeKeys", org.json.JSONArray(homeKeys.sorted()))
        lastAway?.let { put("lastAway", it.key) }
        if (strangerKeys.isNotEmpty()) put("strangerKeys", org.json.JSONArray(strangerKeys))
    }.toString()

    companion object {
        fun fromJson(json: String?): AlertState {
            val o = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return AlertState()
            fun str(k: String) = if (o.has(k)) o.optString(k) else null
            return AlertState(
                lastAnswerMs = if (o.has("lastAnswerMs")) o.optLong("lastAnswerMs") else null,
                downAlerted = o.optBoolean("downAlerted"),
                keyAlerted = str("keyAlerted"),
                flashAlerted = o.optBoolean("flashAlerted"),
                seeded = o.optBoolean("seeded"),
                firmwareCheckedMs = o.optLong("firmwareCheckedMs"),
                firmwareAlerted = str("firmwareAlerted"),
                lastCheckMs = if (o.has("lastCheckMs")) o.optLong("lastCheckMs") else null,
                lastReadBytes = if (o.has("lastReadBytes")) o.optInt("lastReadBytes") else null,
                lastOutcome = CheckOutcome.of(str("lastOutcome")),
                homeKeys = o.optJSONArray("homeKeys")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }.toSet() }
                    ?: emptySet(),
                lastAway = AwayWhy.of(str("lastAway")),
                strangerKeys = o.optJSONArray("strangerKeys")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() } }
                    ?: emptyList(),
            )
        }
    }
}

/** How one check ended, kept in [AlertState.lastOutcome]. */
enum class CheckOutcome(val key: String) {
    Answered("answered"),
    /** Not dialled: off Wi-Fi and not set to check from any network. */
    Skipped("skipped"),
    /** No answer, but the phone isn't on the router's network, so that says nothing. */
    Away("away"),
    /** No answer from home (or from anywhere, with "any network" on): down. */
    Silent("silent"),
    KeyChanged("key_changed"),
    /**
     * A key other than the pinned one, off the home connection: the router's key changed, or
     * another network's device at its address. Alerted, but not claimed as either.
     */
    KeyElsewhere("key_elsewhere"),
    NotPinned("not_pinned"),
    AuthRejected("auth_rejected"),
    NoCredential("no_credential");

    companion object {
        fun of(key: String?): CheckOutcome? = entries.firstOrNull { it.key == key }
    }
}

/** One check's verdict: what to post, which posted alerts to take back, what to remember. */
data class Evaluation(
    val notes: List<AlertNote>,
    /** Alerts whose condition has ended — the router answers again, say. */
    val clears: Set<AlertKind>,
    val state: AlertState,
    /** MACs to add to the router's known set. */
    val newMacs: List<String>,
)

/** Schedules the one periodic job; a fake in tests. */
interface AlertScheduler {
    fun schedule()
    fun cancel()
}

object Alerts {

    /** WorkManager's floor for periodic work, and the period the settings screen promises. */
    const val PERIOD_MIN = 15L
    const val DAY_MS = 24L * 60 * 60 * 1000

    /** The most devices one notification lists by name; past it, a count. */
    const val MAX_NAMED = 3

    /** Off-home keys remembered so each alerts once ([AlertState.strangerKeys]). */
    const val MAX_STRANGER_KEYS = 8

    /**
     * Which notification a note posts as, within its router: a later note under the same key
     * replaces it, and [clearKey] takes a kind's back. "Not answering", "sign-in refused" and
     * the key change at home share the kind's key (they exclude each other, and an answer ends
     * all three). The off-home key alert gets its own: it is not a down state, so it must not
     * replace "not answering" while that is still true, nor go when the router answers.
     */
    fun notificationKey(note: AlertNote): String = when {
        note is AlertNote.KeyChanged && !note.atHome -> "${note.kind.key}:key" // i18n-keep: a notification id, not words
        note is AlertNote.NewDevices -> note.clients.singleOrNull()?.let { "${note.kind.key}:${it.mac}" }
            ?: "${note.kind.key}:${note.clients.joinToString(",") { it.mac }.hashCode()}"
        else -> note.kind.key
    }

    /** The notification a kind's ended condition takes back ([Evaluation.clears]): only the kind's own key. */
    fun clearKey(kind: AlertKind): String = kind.key

    /**
     * The routers the periodic job checks: every one with an alert on, and every one a home-
     * screen widget (#22) shows. [widgetRouters] are identities with a widget placed now.
     */
    fun targets(settings: Map<String, AlertSettings>, widgetRouters: Set<String>): Set<String> =
        settings.filterValues { it.any }.keys + widgetRouters

    /**
     * Every alert off on every router and no widget on the home screen: cancel the job, so
     * nothing runs. Otherwise keep it scheduled.
     */
    fun sync(all: Map<String, AlertSettings>, widgetRouters: Set<String>, scheduler: AlertScheduler) {
        if (targets(all, widgetRouters).isNotEmpty()) scheduler.schedule() else scheduler.cancel()
    }

    /**
     * The home check, without the Wi-Fi name (that needs location, "all the time" in the
     * background — the owner's call, not this code's):
     * - [AlertSettings.anyNetwork]: always dial; silence means down.
     * - otherwise only on Wi-Fi or Ethernet, and always dial: the router answering with its
     *   pinned host key is what proves home, and records this network in [homeKeys]. On that
     *   same network, silence or a different key is news. Anywhere else (a hotel whose gateway
     *   is also 192.168.1.1, say), or with a VPN up, it only means "away". A gateway address
     *   is never proof: it is the same on every network left at its default.
     */
    fun plan(settings: AlertSettings, net: NetView, homeKeys: Set<String> = emptySet()): CheckPlan = when {
        settings.anyNetwork -> CheckPlan.Dial(silenceIsDown = true)
        !net.onLocalNetwork -> CheckPlan.Skip
        net.vpn -> CheckPlan.Dial(silenceIsDown = false, away = AwayWhy.Vpn)
        net.keys.any { it in homeKeys } -> CheckPlan.Dial(silenceIsDown = true)
        homeKeys.isEmpty() -> CheckPlan.Dial(silenceIsDown = false, away = AwayWhy.NotSeen)
        // Another network, or the home Wi-Fi rejoined (a new connection) before the router
        // answered on it: the check can't tell which, so it doesn't say "away".
        else -> CheckPlan.Dial(silenceIsDown = false, away = AwayWhy.OtherNetwork)
    }

    /**
     * One network's key for [NetView.keys]: the connection (a rejoin is a new one), its IPv4
     * default gateways, DHCP server and DNS domains. Nothing that lapses while the router is
     * down (IPv6 router advertisements) and nothing of the phone's own address.
     */
    fun netKey(handle: Long, ipv4Gateways: Collection<String>, dhcpServer: String?, domains: String?): String =
        listOf(
            "net=$handle",
            "gw=${ipv4Gateways.sorted().joinToString("+")}",
            "dhcp=${dhcpServer.orEmpty()}",
            "dns=${domains.orEmpty().trim()}",
        ).joinToString(";")

    /** The Firmware switch shows where owut is, and stays while it is on so it can be turned off. */
    fun firmwareOffered(settings: AlertSettings, owut: Boolean?): Boolean =
        owut == true || AlertKind.Firmware in settings.enabled

    /** Reads [Commands.ALERT_POLL]'s output. [previous] gives the rate its baseline. */
    fun snapshot(output: String, nowMs: Long, previous: RouterSnapshot?): PollRead {
        val s = Parsers.sections(output)
        val uptime = s["info"]?.let { runCatching { Parsers.systemInfo(it).uptimeSeconds }.getOrNull() }
        val df = s["overlay"].orEmpty().trim()
        // Online devices and those holding a live lease: a device asleep at the first check is
        // part of the baseline too, or it would be "new" the first time it woke.
        val merged = Inventory.merge(
            leases = Parsers.leases(s["leases"].orEmpty()),
            neigh = Parsers.neighEntries(s["neigh"].orEmpty()),
            stations = Parsers.stations(s["assoc"].orEmpty()),
            wifi = Parsers.wirelessStatus(s["wifi"].orEmpty()),
            nowEpoch = nowMs / 1000,
        )
        val clients = merged.map { SeenClient(it.mac, it.name, it.ip, it.network) }
        val (rx, tx) = netDevCounters(s["wan"].orEmpty()) ?: (null to null)
        val dt = previous?.let { nowMs - it.epochMs } ?: 0
        fun rate(now: Long?, before: Long?): Long? =
            if (now == null || before == null || dt <= 0 || now < before) null else (now - before) * 1000 / dt
        return PollRead(
            RouterSnapshot(
                epochMs = nowMs,
                reachable = true,
                uptimeS = uptime,
                clientCount = merged.count { !it.offline },
                flashPct = if (df.isEmpty()) null else Parsers.overlayUsedPercent(df),
                flashFreeKb = if (df.isEmpty()) null else Parsers.overlayAvailKb(df),
                rxBytes = rx,
                txBytes = tx,
                rxBps = rate(rx, previous?.rxBytes),
                txBps = rate(tx, previous?.txBytes),
                rateWindowS = if (rate(rx, previous?.rxBytes) != null || rate(tx, previous?.txBytes) != null) dt / 1000 else null,
                owut = s["tool"]?.trim()?.let { it == "owut" },
                bytesRead = output.toByteArray().size,
            ),
            clients,
        )
    }

    /**
     * What a silent check at home keeps: the last reading, marked unreachable at [nowMs]. The
     * byte counters go with the rates: kept under the new time, the next answer would divide
     * the bytes since the last answer by the time since this silence, and overstate its rate.
     */
    fun silentSnapshot(previous: RouterSnapshot?, nowMs: Long): RouterSnapshot =
        (previous ?: RouterSnapshot(nowMs, false)).copy(
            epochMs = nowMs, reachable = false, rxBps = null, txBps = null, rxBytes = null, txBytes = null, rateWindowS = null,
        )

    /** One `/proc/net/dev` line → (rx bytes, tx bytes). */
    fun netDevCounters(line: String): Pair<Long, Long>? {
        val body = line.lineSequence().firstOrNull { ':' in it }?.substringAfter(':') ?: return null
        val f = body.trim().split(Regex("\\s+")).map { it.toLongOrNull() }
        val rx = f.getOrNull(0) ?: return null
        val tx = f.getOrNull(8) ?: return null
        return rx to tx
    }

    /** owut's check, once a day, only where owut is, only while the firmware alert is on. */
    fun firmwareDue(settings: AlertSettings, state: AlertState, snapshot: RouterSnapshot, nowMs: Long): Boolean =
        AlertKind.Firmware in settings.enabled && snapshot.owut == true && nowMs - state.firmwareCheckedMs >= DAY_MS

    /**
     * A newer release, by owut's own table. A same-version rebuild (packages moved, no new
     * release) is not "firmware update available"; the Firmware screen shows it when opened.
     */
    fun firmwareNews(check: UpgradeCheck): AlertNote.FirmwareUpdate? {
        // "26.03.1 r34112-abcdef0123 (kernel 6.12.99)" → "26.03.1": the release is the news.
        val to = check.versionTo?.trim()?.substringBefore(' ')?.takeIf { it.isNotBlank() } ?: return null
        if (check.sameVersion) return null
        return AlertNote.FirmwareUpdate(check.versionFrom?.trim()?.substringBefore(' '), to, check.safe)
    }

    /**
     * One check, judged against what came before. [firmware] is owut's verdict when the check
     * asked for one today. Every alert fires on the change into its condition, not on every
     * check while it lasts, and re-arms when the condition ends.
     */
    fun evaluate(
        settings: AlertSettings,
        state: AlertState,
        plan: CheckPlan,
        outcome: DialOutcome?,
        known: Set<String>,
        nowMs: Long,
        firmware: UpgradeCheck? = null,
        firmwareAsked: Boolean = false,
        /** Where the phone is now; an answer over a local network with no VPN makes it home. */
        net: NetView? = null,
    ): Evaluation {
        val on = settings.enabled
        val notes = mutableListOf<AlertNote>()
        val clears = mutableSetOf<AlertKind>()
        var st = state.copy(lastCheckMs = nowMs, lastAway = null)
        var newMacs = emptyList<String>()
        when {
            plan is CheckPlan.Skip || outcome == null ->
                st = st.copy(lastOutcome = CheckOutcome.Skipped)
            outcome is DialOutcome.Answered -> {
                val snap = outcome.read.snapshot
                if (st.downAlerted) clears += AlertKind.Offline
                st = st.copy(lastAnswerMs = nowMs, downAlerted = false, keyAlerted = null)
                // Home is where the pinned key answered: not over a VPN (a tunnel home from a
                // hotel proves nothing about the hotel's Wi-Fi), not with "any network" on.
                if (net != null && !settings.anyNetwork && net.onLocalNetwork && !net.vpn && net.keys.isNotEmpty()) {
                    st = st.copy(homeKeys = net.keys)
                }
                // Devices: every check records what it saw; only a seeded baseline alerts.
                val fresh = outcome.read.clients.filter { it.mac !in known }.distinctBy { it.mac }
                newMacs = fresh.map { it.mac }
                if (AlertKind.NewDevice in on && st.seeded && fresh.isNotEmpty()) notes += AlertNote.NewDevices(fresh)
                st = st.copy(seeded = true)
                // Flash: on crossing the threshold, re-armed below it.
                val pct = snap.flashPct
                st = when {
                    AlertKind.Flash !in on || pct == null -> st.copy(flashAlerted = false)
                    pct >= settings.flashPct -> {
                        if (!st.flashAlerted) notes += AlertNote.FlashFull(pct, snap.flashFreeKb)
                        st.copy(flashAlerted = true)
                    }
                    else -> {
                        if (st.flashAlerted) clears += AlertKind.Flash
                        st.copy(flashAlerted = false)
                    }
                }
                if (firmwareAsked) {
                    st = st.copy(firmwareCheckedMs = nowMs)
                    val news = firmware?.let(::firmwareNews)
                    if (news != null && news.to != st.firmwareAlerted && AlertKind.Firmware in on) {
                        notes += news
                        st = st.copy(firmwareAlerted = news.to)
                    }
                }
                st = st.copy(lastReadBytes = snap.bytesRead, lastOutcome = CheckOutcome.Answered)
            }
            outcome is DialOutcome.KeyChanged && !(plan as CheckPlan.Dial).silenceIsDown -> {
                // Not the connection home was recorded on: another network's device at the
                // router's address, or the home Wi-Fi rejoined after the router itself was reset,
                // reflashed or replaced (its reboot drops the Wi-Fi, and the rejoin is a new
                // connection that no pinned answer can mark as home any more). A changed key is
                // too serious to keep quiet on a guess, so it alerts, worded for both, once per key.
                val seen = outcome.presented in st.strangerKeys || outcome.presented == st.keyAlerted
                if (AlertKind.Offline in on && !seen) {
                    notes += AlertNote.KeyChanged(outcome.presented, atHome = false)
                    st = st.copy(strangerKeys = (st.strangerKeys + outcome.presented).takeLast(MAX_STRANGER_KEYS))
                }
                st = st.copy(lastOutcome = CheckOutcome.KeyElsewhere)
            }
            outcome is DialOutcome.KeyChanged -> {
                if (AlertKind.Offline in on && st.keyAlerted != outcome.presented) notes += AlertNote.KeyChanged(outcome.presented)
                st = st.copy(keyAlerted = outcome.presented, lastOutcome = CheckOutcome.KeyChanged)
            }
            outcome is DialOutcome.NotPinned ->
                st = st.copy(lastOutcome = CheckOutcome.NotPinned)
            outcome is DialOutcome.NoCredential ->
                st = st.copy(lastOutcome = CheckOutcome.NoCredential)
            outcome is DialOutcome.AuthRejected -> {
                if (AlertKind.Offline in on && !st.downAlerted) notes += AlertNote.SignInRefused
                st = st.copy(downAlerted = AlertKind.Offline in on || st.downAlerted, lastOutcome = CheckOutcome.AuthRejected)
            }
            outcome is DialOutcome.Silent -> {
                val down = (plan as CheckPlan.Dial).silenceIsDown
                if (down) {
                    if (AlertKind.Offline in on && !st.downAlerted) notes += AlertNote.NotAnswering(st.lastAnswerMs)
                    st = st.copy(downAlerted = AlertKind.Offline in on || st.downAlerted, lastOutcome = CheckOutcome.Silent)
                } else {
                    st = st.copy(lastOutcome = CheckOutcome.Away, lastAway = plan.away)
                }
            }
        }
        return Evaluation(notes, clears, st, newMacs)
    }

    /**
     * The settings screen's line about the last check, from what [evaluate] stored: worded when
     * shown (#18), in the language on screen and with the router's name as it is now.
     */
    fun lastLine(state: AlertState, name: String): UiText? = when (state.lastOutcome) {
        null -> null
        // No size from a state stored before lastReadBytes (#18): say it answered, not "0 B".
        CheckOutcome.Answered -> state.lastReadBytes?.let { UiText.res(R.string.alerts_line_answered, name, kb(it)) }
            ?: UiText.res(R.string.alerts_line_answered_plain, name)
        CheckOutcome.Skipped -> UiText.res(R.string.alerts_line_skipped)
        CheckOutcome.Away -> when (state.lastAway) {
            AwayWhy.Vpn -> UiText.res(R.string.alerts_line_away_vpn)
            AwayWhy.NotSeen -> UiText.res(R.string.alerts_line_away_not_seen)
            AwayWhy.OtherNetwork -> UiText.res(R.string.alerts_line_away_other)
            AwayWhy.StrangerKey -> UiText.res(R.string.alerts_line_stranger_key, name)
            null -> UiText.res(R.string.alerts_line_away, name)
        }
        CheckOutcome.Silent -> UiText.res(R.string.alerts_line_silent, name)
        CheckOutcome.KeyChanged -> UiText.res(R.string.alerts_line_key_changed, name)
        CheckOutcome.KeyElsewhere -> UiText.res(R.string.alerts_line_stranger_key, name)
        CheckOutcome.NotPinned -> UiText.res(R.string.alerts_line_not_pinned, name)
        CheckOutcome.AuthRejected -> UiText.res(R.string.alerts_line_refused, name)
        CheckOutcome.NoCredential -> UiText.res(R.string.alerts_line_no_credential, name)
    }

    /** "3.1 kB". */
    fun kb(bytes: Int): String = if (bytes < 1024) "$bytes B" else "%.1f kB".format(java.util.Locale.ROOT, bytes / 1024.0)

    /** "2.1 MB" for a kB count. */
    fun sizeKb(kb: Long): String = when {
        kb >= 1024 * 1024 -> "%.1f GB".format(java.util.Locale.ROOT, kb / 1024.0 / 1024.0)
        kb >= 1024 -> "%.1f MB".format(java.util.Locale.ROOT, kb / 1024.0)
        else -> "$kb kB"
    }
}

/** Where a notification tap, or the Guest Wi-Fi tile's long press (#31), goes. Built here so the parse of the (exported) intent is tested. */
enum class LinkTarget(val key: String) {
    Router("router"), Clients("clients"), Block("block"), Firmware("firmware"), Packages("packages"), Alerts("alerts"),
    GuestWifi("guest_wifi");

    companion object {
        fun of(key: String?): LinkTarget? = entries.firstOrNull { it.key == key }
    }
}

data class AlertLink(val router: String, val target: LinkTarget, val mac: String? = null)

object AlertLinks {
    const val ACTION = "com.vivekkaushik.wrtpulse.action.ALERT"
    const val EXTRA_ROUTER = "router"
    const val EXTRA_TARGET = "target"
    const val EXTRA_MAC = "mac"

    private val MAC = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")

    /**
     * MainActivity is exported, so these extras can come from anyone. The router is only ever
     * looked up among saved rows by exact identity; the MAC can reach a shell (the block review
     * shows and runs `Commands.blockClient`), so it must be exactly a MAC, or the link is dropped.
     */
    fun parse(router: String?, target: String?, mac: String?): AlertLink? {
        val r = router?.takeIf { it.isNotEmpty() && it.length <= 200 && it.none { c -> c.isISOControl() } } ?: return null
        val t = LinkTarget.of(target) ?: return null
        val m = mac?.lowercase()
        if (m != null && !MAC.matches(m)) return null
        if (t == LinkTarget.Block && m == null) return null
        return AlertLink(r, t, m)
    }
}
