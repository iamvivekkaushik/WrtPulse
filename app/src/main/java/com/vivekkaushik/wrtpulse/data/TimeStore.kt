package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DiagTarget
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.NtpDaemon
import com.vivekkaushik.wrtpulse.ops.NtpState
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.RouterDate
import com.vivekkaushik.wrtpulse.ops.TargetCheck
import com.vivekkaushik.wrtpulse.ops.TimeZones
import com.vivekkaushik.wrtpulse.ops.TzZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/** What an apply or a sync found when it read the router back: what to say, and whether it is good news. */
data class TimeOutcome(val ok: Boolean, val lines: List<String>)

/** The zone's dry run: the router's clock read through a POSIX string, before anything is written. */
data class ZoneDryRun(val posix: String, val command: String, val date: RouterDate?, val output: String)

/**
 * System › Time: the router's clock against this phone's, its zone, and NTP.
 *
 * The same shape as the other staging stores — one read, staged edits over it, a diff, one
 * batch — with things of its own. The zone is two options written together, the name and its
 * POSIX string from [TimeZones]. A zone change also carries every pause's end into the new
 * zone in the same batch, and reloads the firewall when any rule matches on time. The batch is
 * followed by the reloads that make it live and a re-read of uci, /tmp/TZ, `date` and the live
 * ruleset to see that it did. And Sync now is not a uci write at all: it runs at once, on
 * whatever NTP the router has now.
 *
 * Apply and Sync now run in [scope] — the app's, not the screen's — as DiagnosticsStore's runs
 * do. The router carries a script to its end whatever happens to the screen that sent it, so
 * the re-read and the verdict have to as well: Back, the bottom bar or the zone list must not
 * cut them off.
 */
class TimeStore(
    private val session: RouterSession,
    private val scope: CoroutineScope,
    private val clocks: Clocks = DeviceClocks,
) : Refreshable {

    var time by mutableStateOf<RouterTime?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var syncing by mutableStateOf(false); private set

    /** The ntpd the NTP card offered is being installed. */
    var installing by mutableStateOf(false); private set

    /** Why the last read of the router failed; null once one works. An apply's own trouble is [applyError]. */
    var error by mutableStateOf<String?>(null)

    /**
     * Why the last apply was refused or broke off; kept until the next apply, a discard or a
     * change staged, whatever the reads do. Like [outcome], it speaks for what that apply was
     * given, and a change staged since was never applied.
     */
    var applyError by mutableStateOf<String?>(null)

    /**
     * Sync now reads the clock back itself. A refresh in the middle of it would also count its
     * own one-shot ntpd as another one, and say so under the card. An install of ntpd reads the
     * router back once the package manager is done, and not halfway through.
     */
    override val refreshPaused: Boolean get() = syncing || installing

    /** What the last apply found on the router afterwards. */
    var outcome by mutableStateOf<TimeOutcome?>(null)

    /**
     * The main screen's word on an apply that broke off — the snapshot or the link failed —
     * while what it left staged still waits. Review shows [applyError] too, but Review is closed
     * once the screen was left mid-apply. With nothing left pending, a read has found it all on
     * the router, and there is nothing left to explain. Nor is there beside a change staged
     * since: staging drops [applyError], so the notice never comes back with it.
     */
    val brokeOff: TimeOutcome?
        get() = applyError?.takeIf { pendingCount > 0 }
            ?.let { TimeOutcome(false, listOf("The last apply broke off before the router was read back: $it")) }

    /** What the last Sync now found on the router afterwards. */
    var syncOutcome by mutableStateOf<TimeOutcome?>(null)

    var dryRun by mutableStateOf<ZoneDryRun?>(null); private set

    /** The auto-snapshot hook; a failure here aborts the apply. */
    var beforeApply: (suspend () -> Unit)? = null

    /** Told how each apply ended: true when the router took it, false when it did not. */
    var afterApply: ((kept: Boolean) -> Unit)? = null

    /** A client's name by MAC, for the pauses Review lists; null leaves the MAC. */
    var clientName: (String) -> String? = { null }

    /** When the last apply that changed the zone ended, on [Clocks.elapsedMs]; null before one. */
    private var zoneAppliedAtMs: Long? = null

    // ---- staging ----

    /** The zone picked, by its table name; null when the zone is not being changed. */
    var stagedZone by mutableStateOf<String?>(null); private set

    var stagedNtpOn by mutableStateOf<Boolean?>(null); private set

    var stagedServers by mutableStateOf<List<String>?>(null); private set

    // ---- reading ----

    override suspend fun load() {
        RouterTimes.read(session, clocks)
            .onSuccess {
                time = it
                loaded = true
                error = null
                // A staged value the router holds anyway — another client made the same change —
                // is no change, and is dropped as one an apply landed would be.
                if (!applying) prune()
            }
            .onFailure { error = it.message ?: "The router did not answer" }
    }

    /** Reads only when nothing has been read yet — the System row's way in. */
    suspend fun loadOnce() {
        if (!loaded && !applying) load()
    }

    // ---- this phone ----

    /** This phone's zone, as the system names it. */
    val phoneZoneId get() = clocks.zone()

    /** The table's name for this phone's zone; null when the table does not have it. */
    val phoneZone: String? get() = TimeZones.canonical(phoneZoneId.id)

    private fun nowEpochSec(): Long = clocks.wallMs() / 1000

    /** The router's zone against this phone's. */
    fun mismatch(): ZoneMismatch = time?.let { RouterTimes.mismatch(it, phoneZoneId, nowEpochSec()) } ?: ZoneMismatch.NONE

    /** This phone's local time minus the router's, in seconds; null before the router's offset is read. */
    fun apartSec(): Int? {
        val router = time?.offsetSec ?: return null
        return phoneZoneId.rules.getOffset(java.time.Instant.ofEpochSecond(nowEpochSec())).totalSeconds - router
    }

    /** The router's zone as uci names it, read onto the table: null when unset or not in it. */
    val savedZone: String? get() = TimeZones.canonical(time?.zone?.zonename)

    // ---- staging the zone ----

    /** The options a zone needs written, against what uci holds: (option, value). */
    private fun zoneChanges(name: String): List<Pair<String, String>> {
        val z = time?.zone ?: return emptyList()
        val posix = TimeZones.posix(name) ?: return emptyList()
        return buildList {
            if (z.zonename != name) add("zonename" to name)
            if (z.timezone != posix) add("timezone" to posix)
        }
    }

    /**
     * uci already holds [name], but the clock does not follow it: it was committed without the
     * reload. Staging it again is then a reload with nothing to write.
     */
    private fun reloadOnly(name: String): Boolean =
        zoneChanges(name).isEmpty() && savedZone == name && time?.zone?.notLive == true

    /** The staged zone writes nothing and only reloads; the review says so. */
    val reloadOnly: Boolean get() = stagedZone?.let { reloadOnly(it) } == true

    private val zoneChanging: Boolean get() = stagedZone?.let { zoneChanges(it).isNotEmpty() || reloadOnly(it) } == true

    /**
     * Stages [name] (or the zone it is an alias of); picking what uci holds, and the clock
     * follows, unstages. Not while an apply runs: its success clears everything staged, so a
     * zone picked meanwhile would be lost.
     */
    fun stageZone(name: String) {
        if (applying) return
        val zone = TimeZones.canonical(name) ?: return
        stagedZone = if (zoneChanges(zone).isEmpty() && !reloadOnly(zone)) null else zone
        if (dryRun?.posix != TimeZones.posix(zone)) dryRun = null
        outcome = null
        applyError = null
    }

    /** "Use this phone's zone": the one-tap fix. Stages only; Review & Apply writes it. */
    fun usePhoneZone() {
        phoneZone?.let { stageZone(it) }
    }

    // ---- staging NTP ----

    /** NTP on as it will be once applied. */
    val ntpOn: Boolean get() = stagedNtpOn ?: (time?.ntp?.enabled == true)

    /** The server list as it will be once applied. */
    val servers: List<String> get() = stagedServers ?: time?.ntp?.servers.orEmpty()

    fun setNtpOn(on: Boolean) {
        stagedNtpOn = if (on == (time?.ntp?.enabled == true)) null else on
        outcome = null
        applyError = null
    }

    /**
     * Why [raw] cannot be added, or null when it can: it goes onto ntpd's command line, so it
     * has to pass the gate a diagnostics target does, and it must not be on the list already.
     */
    fun serverProblem(raw: String): String? {
        val host = when (val check = DiagTarget.check(raw)) {
            is TargetCheck.Bad -> return check.reason
            is TargetCheck.Ok -> check.target
        }
        return if (servers.any { it.equals(host, ignoreCase = true) }) "$host is on the list already." else null
    }

    /** Stages [raw] onto the server list; returns why not when it cannot go there. */
    fun addServer(raw: String): String? {
        serverProblem(raw)?.let { return it }
        stageServers(servers + (DiagTarget.check(raw) as TargetCheck.Ok).target)
        return null
    }

    fun removeServer(host: String) = stageServers(servers - host)

    private fun stageServers(list: List<String>) {
        stagedServers = if (list == time?.ntp?.servers.orEmpty()) null else list
        outcome = null
        applyError = null
    }

    private val ntpChanging: Boolean get() = stagedNtpOn != null || stagedServers != null

    /** `system.ntp` has to be made first: it is missing, and NTP is being set up. */
    private val newNtpSection: Boolean get() = time?.ntp?.section == false && (stagedNtpOn == true || stagedServers != null)

    /** The list the batch writes; null when it leaves the list alone. LuCI's defaults go into a new section. */
    private val serversToWrite: List<String>?
        get() = stagedServers ?: if (newNtpSection) NtpState.DEFAULT_SERVERS else null

    /** NTP comes on while its daemon is left out of boot: enable it, as LuCI does for sysntpd. */
    private val enableAtBoot: Boolean
        get() = ntpChanging && ntpOn && time?.ntp?.let { it.available && !it.bootEnabled } == true

    /** An NTP change for ISC ntpd with busybox's sysntpd left beside it: stop it, and take it out of boot. */
    private val stopsSysntpd: Boolean get() = ntpChanging && time?.ntp?.sysntpdLeft == true

    /** Changed values, the way the pending bar counts them: a zone is two, its name and its string. */
    val pendingCount: Int
        get() {
            var n = stagedZone?.let { if (reloadOnly(it)) 1 else zoneChanges(it).size } ?: 0
            if (stagedNtpOn != null) n++
            stagedServers?.let { list ->
                val saved = time?.ntp?.servers.orEmpty()
                val moved = (list - saved.toSet()).size + (saved - list.toSet()).size
                n += if (moved == 0 && list != saved) 1 else moved
            }
            return n
        }

    /** What the pending bar calls what is waiting. */
    val pendingLabel: String
        get() = when {
            zoneChanging && ntpChanging -> "Unsaved time settings"
            zoneChanging -> "Unsaved timezone"
            else -> "Unsaved NTP settings"
        }

    // ---- the batch ----

    fun ops(): List<String> = buildList {
        stagedZone?.let { zone ->
            zoneChanges(zone).forEach { (option, value) -> add("set $SYSTEM.$option='${Commands.escapeValue(value)}'") }
        }
        // In the same batch as the zone, so no reload ever sees one without the other. A pause
        // that ended and was deleted meanwhile is not brought back: `uci batch` reports the
        // missing section and carries on.
        pauseRewrites().forEach { add("set firewall.${it.section}.stop_date='${it.to}'") }
        if (newNtpSection) {
            add("set system.ntp=timeserver")
            // sysntpd takes a missing `enabled` as on: a section made only to hold a server
            // keeps NTP off, as the switch shows.
            if (stagedNtpOn == null) add("set system.ntp.enabled='0'")
        }
        stagedNtpOn?.let { add("set system.ntp.enabled='${if (it) "1" else "0"}'") }
        serversToWrite?.let { list ->
            // Cleared every time, even when nothing is there to clear, so the batch leaves the
            // same list however often it runs: add_list appends, and a reconnect runs the whole
            // command again.
            add("delete system.ntp.server")
            list.forEach { add("add_list system.ntp.server='${Commands.escapeValue(it)}'") }
        }
    }

    /** The whole script Apply runs: the batch, its commits, and each reload the change needs. */
    fun applyScript(): String = Commands.timeApply(
        ops(), zone = zoneToApply, ntp = time?.ntp?.daemon?.takeIf { ntpChanging }, enableAtBoot = enableAtBoot, firewall = reloadsFirewall,
        stopSysntpd = stopsSysntpd,
    )

    /** The zone the apply makes live, a reload-only one included; null when the zone is not being changed. */
    private val zoneToApply: TzZone? get() = stagedZone?.takeIf { zoneChanging }?.let { TimeZones.zone(it) }

    /** The line after the batch, as the review shows it. */
    fun commitLine(): String = "$ " + applyScript().lines().last()

    fun diffLines(): List<Pair<String, Boolean>> = buildList {
        val t = time ?: return@buildList
        stagedZone?.let { zone ->
            zoneChanges(zone).forEach { (option, value) ->
                val old = if (option == "zonename") t.zone.zonename else t.zone.timezone
                old?.let { add("- $SYSTEM.$option='$it'" to false) }
                add("+ $SYSTEM.$option='$value'" to true)
            }
        }
        if (newNtpSection) {
            add("+ system.ntp=timeserver" to true)
            if (stagedNtpOn == null) add("+ system.ntp.enabled='0'" to true)
        }
        stagedNtpOn?.let { on ->
            t.ntp.enabledOption?.let { add("- system.ntp.enabled='$it'" to false) }
            add("+ system.ntp.enabled='${if (on) "1" else "0"}'" to true)
        }
        serversToWrite?.let { list ->
            t.ntp.servers.filter { it !in list }.forEach { add("- system.ntp.server='$it'" to false) }
            list.filter { it !in t.ntp.servers }.forEach { add("+ system.ntp.server='$it'" to true) }
        }
    }

    /** The batch's `firewall` half, as the review shows it under its own heading. */
    fun firewallDiffLines(): List<Pair<String, Boolean>> = pauseRewrites().flatMap {
        listOf(
            "- firewall.${it.section}.stop_date='${it.from}'" to false,
            "+ firewall.${it.section}.stop_date='${it.to}'" to true,
        )
    }

    /** `OnePlus pause: ends 22:00 IST, rewritten 16:30 → 22:00` — one line per rewritten pause. */
    fun pauseLines(): List<String> {
        val shift = zoneShift() ?: return emptyList()
        val zone = stagedZone ?: return emptyList()
        val today = time?.clock?.at(clocks.elapsedMs())?.let { shift.carry(it) } ?: return emptyList()
        return pauseRewrites().map { rw ->
            val from = Pause.parse(rw.from)!!
            val to = Pause.parse(rw.to)!!
            val offset = when (shift) {
                is ZoneShift.ByZone -> shift.to.rules.getOffset(to.atZone(shift.to).toInstant()).totalSeconds
                is ZoneShift.ByOffset -> shift.toSec
            }
            val abbreviation = TimeZones.abbreviationAt(zone, offset)?.let { " $it" }.orEmpty()
            val name = clientName(rw.mac) ?: rw.mac
            "$name pause: ends ${TimeText.clockOn(to, today)}$abbreviation, rewritten ${Pause.clock(from)} → ${TimeText.clockOn(to, from)}"
        }
    }

    /**
     * Cancel and Discard all. Not while an apply runs — the screen, left and opened again, still
     * offers Cancel — because what a failed apply leaves staged is what its retry starts from.
     */
    fun revert() {
        if (!applying) clearStaged()
    }

    private fun clearStaged() {
        stagedZone = null
        stagedNtpOn = null
        stagedServers = null
        dryRun = null
        applyError = null
    }

    /** Drops staged values the router now holds anyway: after an apply that only partly took, or a read. */
    private fun prune() {
        stagedZone?.let { if (zoneChanges(it).isEmpty() && !reloadOnly(it)) stagedZone = null }
        stagedNtpOn?.let { if (it == (time?.ntp?.enabled == true)) stagedNtpOn = null }
        stagedServers?.let { if (it == time?.ntp?.servers.orEmpty()) stagedServers = null }
    }

    // ---- the zone's dry run ----

    /**
     * Runs [Commands.zoneDryRun] for the staged zone: once per string that the router answered,
     * again — the next time Review opens — for one it did not.
     */
    suspend fun dryRunZone() {
        val posix = stagedZone?.let { TimeZones.posix(it) } ?: return
        if (dryRun?.posix == posix && dryRun?.date != null) return
        dryRun = null
        val command = Commands.zoneDryRun(posix)
        dryRun = try {
            val out = session.exec(command, timeoutMs = 10_000)
            ZoneDryRun(posix, command, Parsers.routerDate(out.stdout), (out.stdout + out.stderr).trim())
        } catch (e: SshException) {
            ZoneDryRun(posix, command, null, e.message ?: "no answer")
        }
    }

    /** The UTC offset the staged zone reads now: the router's own dry run, else this phone's tz database. */
    fun stagedOffsetSec(): Int? {
        val zone = stagedZone ?: return null
        val posix = TimeZones.posix(zone)
        dryRun?.takeIf { it.posix == posix }?.date?.let { return TimeZones.parseNumericOffset(it.offset) }
        return RouterTimes.offsetAt(zone, time?.clock?.epochSec ?: nowEpochSec())
    }

    /** The router read the string as another offset than the phone's tz database gives the zone. */
    fun dryRunDisagrees(): Boolean {
        val zone = stagedZone ?: return false
        val printed = dryRun?.takeIf { it.posix == TimeZones.posix(zone) }?.date ?: return false
        val expected = RouterTimes.offsetAt(zone, printed.epochSec) ?: return false
        return TimeZones.parseNumericOffset(printed.offset) != expected
    }

    /**
     * A zone is staged and the router has not answered its dry run yet. Apply waits for it, so
     * the pauses' ends are carried, and the zone checked, with the router's own reading of the
     * string; a dry run that failed counts as answered, and shows why.
     */
    val dryRunPending: Boolean
        get() = stagedZone?.let { TimeZones.posix(it) }?.let { dryRun?.posix != it } == true

    /**
     * How the pauses' ends are carried into the staged zone. The tz database when it can say what
     * the router's clock follows now — the zonename resolves, its string is the one the clock
     * reads, and its offset now is what `date +%z` printed — when it knows the new zone, and when
     * the router's dry run, once there is one, reads the new string as it does. Otherwise the
     * offsets in force now: `date +%z`, and the dry run's (this phone's tz database for the new
     * zone until the dry run has run). A reload-only apply always takes the offsets: the clock
     * follows something other than what uci names.
     */
    fun zoneShift(): ZoneShift? {
        val t = time ?: return null
        val zone = stagedZone ?: return null
        val routerOffset = t.offsetSec ?: return null
        val now = Instant.ofEpochSecond(t.clock.epochSec ?: nowEpochSec())
        val old = savedZone
        val from = old?.let { runCatching { ZoneId.of(it) }.getOrNull() }
        val to = runCatching { ZoneId.of(zone) }.getOrNull()
        if (from != null && to != null && !reloadOnly(zone) && !dryRunDisagrees() &&
            TimeZones.sameRules(TimeZones.posix(old), t.zone.effective) &&
            from.rules.getOffset(now).totalSeconds == routerOffset
        ) return ZoneShift.ByZone(from, to)
        val posix = TimeZones.posix(zone)
        val dry = dryRun?.takeIf { it.posix == posix }?.date?.let { TimeZones.parseNumericOffset(it.offset) }
        val toOffset = dry ?: stagedOffsetSec() ?: return null
        return ZoneShift.ByOffset(routerOffset, toOffset, if (dry != null) "the router's dry run" else "this phone's tz database")
    }

    /**
     * Every pause's end, rewritten into the staged zone so it ends at the same instant. Ends that
     * have passed are carried too: left alone, a clock moving back would bring them round again.
     */
    fun pauseRewrites(): List<PauseRewrite> {
        val t = time ?: return emptyList()
        if (!zoneChanging || t.pauses.isEmpty()) return emptyList()
        val shift = zoneShift() ?: return emptyList()
        return t.pauses.entries.sortedBy { it.key }.mapNotNull { (mac, stop) ->
            val end = Pause.parse(stop) ?: return@mapNotNull null
            val moved = Pause.stamp(shift.carry(end))
            if (moved == stop) null else PauseRewrite(mac, stop, moved)
        }
    }

    /** The zone change reloads the firewall: some rule — a pause, a schedule — matches on time. */
    val reloadsFirewall: Boolean get() = zoneChanging && time?.hasTimeMatches == true

    /** What stops the batch: pauses that cannot be carried into the new zone. */
    fun problems(): List<String> = buildList {
        val t = time ?: return@buildList
        if (zoneChanging && t.pauses.isNotEmpty() && zoneShift() == null) {
            add("The pauses' ends cannot be carried into the new zone: the router's offset now is unknown.")
        }
    }

    /**
     * The Clients screen deletes pauses whose end has passed by the router's clock. Between this
     * batch and the zone reload, and for a read that straddled it, it would read new ends
     * against the old clock — and a clock moving back makes a short pause look over. It holds
     * that cleanup while an apply runs and for [PAUSE_HOLD_MS] after one that changed the zone.
     */
    fun pauseCleanupHeld(): Boolean =
        applying || zoneAppliedAtMs?.let { clocks.elapsedMs() - it < PAUSE_HOLD_MS } == true

    // ---- applying ----

    /**
     * One batch, then the reloads, then a re-read that has to find each value where it was put:
     * uci, then /tmp/TZ (or the /tmp/localtime link), then `date +%z` against the offset the
     * dry run printed. No rollback: neither a zone nor NTP can take the connection with it.
     *
     * The work runs in [scope], and the caller only waits for it: a caller cancelled mid-apply
     * stops waiting, while the router finishes the script and this store still reads it back.
     */
    suspend fun apply(): Boolean {
        // Never beside another apply — a second tap leaves Review open for the first — nor beside
        // Sync now: an NTP change would start procd's ntpd next to its one-shot, and each re-read
        // would overwrite the other's. Nor while ntpd is being installed: its package starts it.
        if (applying || syncing || installing) return false
        if (pendingCount == 0) return true
        val before = time ?: return false
        problems().firstOrNull()?.let { applyError = it; return false }
        applying = true
        applyError = null
        outcome = null
        val zone = zoneToApply
        val offset = stagedOffsetSec()
        val ntp = ntpChanging
        val wantOn = ntpOn
        val wantServers = serversToWrite ?: time?.ntp?.servers.orEmpty()
        val rewrites = pauseRewrites()
        val firewall = reloadsFirewall
        val sysntpd = stopsSysntpd
        val script = applyScript()
        val diff = JournalTitles.diff(diffLines())
        val journal = session.journal?.begin(
            JournalArea.System, "System › Time",
            zone?.let { "Timezone → ${it.name}" } ?: JournalTitles.of("Time", diff), diff,
            listOf(commitLine().removePrefix("$ ")),
        )
        // Not closeOnCancel: the Apply runs in the store's scope, past the caller's.
        return scope.async {
            try {
                beforeApply?.invoke()
                val result = session.exec(script, timeoutMs = 30_000)
                var read = RouterTimes.read(session, clocks).getOrNull()
                // procd starts or stops ntpd on the reload's say-so, a moment after it returns, and
                // a stopped sysntpd can stay listed until its ntpd has exited.
                val unsettled = read?.ntp?.let { n ->
                    (ntp && n.available && n.running != (wantOn && wantServers.isNotEmpty())) ||
                        (sysntpd && NtpDaemon.BUSYBOX.service in n.othersRunning)
                } == true
                if (unsettled) {
                    delay(NTP_SETTLE_MS)
                    read = RouterTimes.read(session, clocks).getOrNull() ?: read
                }
                read?.let { time = it; error = null }
                // The re-read is the verdict, not the exit code: an init script can return non-zero
                // having done its job, or zero having printed why it would not.
                val names = rewrites.associate { it.mac to (clientName(it.mac) ?: it.mac) }
                val problems = buildList {
                    if (read == null) add("Couldn't read the router back to check it.")
                    else {
                        if (zone != null) addAll(TimeCheck.zone(zone.name, zone.posix, read, offset))
                        // The script let the firewall follow only a zone that took. One that did not
                        // left the firewall, and every pause's end, in the zone the clock still follows.
                        if (zone == null || read.zone.follows(zone.name, zone.posix)) {
                            if (firewall) addAll(TimeCheck.firewallReload(before.firewallLoadedAt, read.firewallLoadedAt))
                            addAll(TimeCheck.pauses(rewrites, read, names))
                        } else if (firewall) {
                            addAll(TimeCheck.leftAlone(rewrites, read, names))
                        }
                        if (ntp) addAll(TimeCheck.ntp(wantOn, wantServers, read.ntp))
                        if (sysntpd) addAll(TimeCheck.sysntpdOff(read.ntp))
                    }
                    if (isNotEmpty()) answer(result)?.let { add("The router said: $it") }
                }
                val ok = problems.isEmpty()
                outcome = TimeOutcome(
                    ok,
                    if (ok) TimeCheck.applied(read!!, zone != null, ntp, firewall, rewrites.count { it.mac in read.pauses }, sysntpd) else problems,
                )
                if (ok) clearStaged() else prune()
                if (ok) journal?.kept(readBack = outcome?.lines?.joinToString(" "), rollback = "none: a zone or NTP change can't cut the link", exitCode = result.exitCode)
                else journal?.failed(problems.joinToString(" "), exitCode = result.exitCode)
                afterApply?.invoke(ok)
                ok
            } catch (e: SshException) {
                applyError = e.message
                journal?.failed(e.message)
                afterApply?.invoke(false)
                false
            } finally {
                if (zone != null) zoneAppliedAtMs = clocks.elapsedMs()
                applying = false
            }
        }.await()
    }

    // ---- the offer: ntpd ----

    /**
     * Nothing on the router keeps its time — busybox was built without ntpd, and no other time
     * daemon is there — so the NTP card offers the feeds' ntpd, through the install-consent plan.
     */
    val offersNtpd: Boolean get() = time?.ntp?.missing == true

    /** What installing ntpd would take, for the consent dialog: the packages, their size, the space left. */
    suspend fun planNtpdInstall(): InstallPlan = try {
        val out = session.exec(Commands.NTPD_PLAN, timeoutMs = 90_000)
        val sections = Parsers.sections(out.stdout)
        val plan = Parsers.installPlan(sections, pkg = Commands.NTPD_PACKAGE)
        // A plan that got nothing from the feed, by a clock far behind: the clock is the likely
        // reason. opkg's "is up to date" is ntpd already there, which no clock explains.
        val fetchFailed = plan.problem != null && !sections["plan"].orEmpty().contains("is up to date", ignoreCase = true)
        clockCause()?.takeIf { fetchFailed }
            ?.let { plan.copy(problem = "Couldn't get ${Commands.NTPD_PACKAGE} from the ${plan.packageManager} feed. $it") }
            ?: plan
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, "Failed: ${e.message}")
    }

    /**
     * Installs ntpd once the user has seen the plan, then reads the router back: the verdict is
     * the re-read's — ISC ntpd there, and running unless NTP is off or has no server. Like
     * [apply], it runs in [scope], so leaving the screen does not drop the re-read.
     */
    /** Journaled (#25) as an install; the body is [installNtpdRun]. */
    suspend fun installNtpd(): String =
        session.journal.action(JournalArea.System, "System › Time", "Install ntpd", listOf(Commands.NTPD_INSTALL)) { installNtpdRun() }

    private suspend fun installNtpdRun(): String {
        if (installing || applying || syncing) return "Failed: wait for the change under way to finish."
        installing = true
        return scope.async {
            try {
                val result = session.exec(Commands.NTPD_INSTALL, timeoutMs = 300_000)
                var read = RouterTimes.read(session, clocks).getOrNull()
                // procd starts ntpd on the package's say-so, a moment after it returns.
                val starting = read?.ntp?.let { it.daemon == NtpDaemon.ISC && !it.running && it.enabled && it.servers.isNotEmpty() } == true
                if (starting) {
                    delay(NTP_SETTLE_MS)
                    read = RouterTimes.read(session, clocks).getOrNull() ?: read
                }
                read?.let { time = it; loaded = true; error = null; prune() }
                val n = read?.ntp
                when {
                    n == null -> "Failed: couldn't read the router back to check it."
                    n.daemon != NtpDaemon.ISC -> "Failed: " + (
                        clockCause()?.let { cause -> cause + answer(result)?.let { " The package manager said: $it" }.orEmpty() }
                            ?: answer(result) ?: "ntpd still isn't on the router."
                        )
                    n.running -> "Installed — ntpd is running."
                    !n.enabled -> "Installed — NTP is off, so ntpd starts once it is switched on."
                    n.servers.isEmpty() -> "Installed — no time server is set, so ntpd starts once one is added."
                    else -> "Installed, but ntpd is not running."
                }
            } catch (e: SshException) {
                "Failed: ${e.message}"
            } finally {
                installing = false
            }
        }.await()
    }

    /**
     * Why a fetch from the feeds likely failed, when the router's clock is [CLOCK_CAUSE_SEC] or
     * more behind this phone's: the feeds are fetched over HTTPS, and by that clock their
     * certificates may not be valid yet. With no ntpd there is no Sync now to set the clock, so
     * it says how. Null while the clock is near enough, or unread.
     */
    private fun clockCause(): String? {
        val off = time?.agreement as? ClockAgreement.Off ?: return null
        if (off.sec > -CLOCK_CAUSE_SEC) return null
        return "The router's clock is ${TimeCheck.offText(off.sec)}, and the feeds are fetched over HTTPS: by that clock " +
            "their certificates may not be valid yet, which is likely why this failed. Set the router's clock, then try " +
            "again; with no ntpd yet, date -s 'YYYY-MM-DD hh:mm' in the Terminal tab sets it."
    }

    // ---- sync now ----

    /** What Sync now runs on the router as last read, or why it cannot run anything. */
    private fun syncPlan(): Pair<String?, String?> {
        val n = time?.ntp ?: return null to null
        val d = n.daemon
        // Something else sets this clock already: a second clock-setter would fight it.
        val busy = n.othersRunning.firstOrNull()?.let { "$it is already running; a second would fight it over the clock." }
            ?: "Another ntpd is already running; a second would fight it over the clock.".takeIf { n.foreign }
        val usable = n.servers.filter { DiagTarget.check(it) is TargetCheck.Ok }
        return when {
            // What sets the clock now comes first; an installed daemon that is not running sets nothing.
            d == null -> null to (
                n.othersRunning.firstOrNull { it in NtpState.OTHER_DAEMONS }
                    ?.let { "$it keeps this router's clock with settings of its own; this card drives sysntpd and ISC ntpd only." }
                    ?: busy
                    ?: n.others.firstOrNull { it in NtpState.OTHER_DAEMONS }?.let {
                        "$it is installed but not running, so nothing keeps this router's clock. Start it from Services, " +
                            "where it keeps settings of its own; or remove it from Packages, and this card offers ntpd."
                    }
                    ?: "This router's busybox has no ntpd."
            )
            // A restart of the ntpd that runs starts no second one.
            n.running -> Commands.ntpRestart(d) to null
            busy != null -> null to busy
            // ISC ntpd's own one-shot (-q) has no time limit of its own, and the file it would
            // read is written only while NTP is on. With NTP off nothing runs: switched on,
            // ntpd starts and sets the clock.
            d == NtpDaemon.ISC && !n.enabled ->
                null to "NTP is off, so ntpd is not running: switch it on and apply, and ntpd sets the clock as it starts."
            usable.isEmpty() -> null to if (n.servers.isEmpty()) "No time servers are set." else "None of the servers is a hostname or an address."
            // busybox's one-shot sets the clock and quits, within its own alarms.
            d == NtpDaemon.BUSYBOX -> Commands.ntpOnce(usable) to null
            // NTP is on and ISC ntpd is down: starting it is what its settings ask for.
            else -> Commands.ntpRestart(d) to null
        }
    }

    /**
     * The exact command Sync now runs: a restart of the daemon's ntpd while it runs (and, for
     * ISC ntpd with NTP on, to start it), busybox's one-shot ntpd when sysntpd's does not run.
     */
    val syncCommand: String? get() = syncPlan().first

    val syncBlocked: String? get() = syncPlan().second

    /** The warning under the NTP card when another clock-setter runs beside the card's own ntpd; null otherwise. */
    val ntpWarning: String?
        get() {
            val n = time?.ntp ?: return null
            // With the card's own ntpd stopped, the other keeps the clock alone; Sync now's reason names it.
            if (n.daemon == null || !n.running || n.othersRunning.isEmpty()) return null
            return if (n.daemon == NtpDaemon.ISC && NtpDaemon.BUSYBOX.service in n.othersRunning) {
                "busybox's ntpd still runs under sysntpd: two daemons set this clock. " +
                    "Applying an NTP change here stops sysntpd and takes it out of boot."
            } else {
                "${n.othersRunning.joinToString(" and ")} also ${if (n.othersRunning.size == 1) "runs" else "run"}: two daemons set this clock."
            }
        }

    /**
     * Runs [syncCommand], then reads the clock until it agrees with this phone's or the new
     * ntpd has had its burst. Exit 0 says nothing about the clock — ntpd also exits 0 when it
     * found it within a second — so the verdict is the re-read's. Like [apply], it runs in
     * [scope]: opening the zone list mid-sync must not drop the re-read.
     */
    suspend fun syncNow() {
        val command = syncCommand ?: return
        if (syncing || applying || installing) return
        syncing = true
        syncOutcome = null
        val before = time?.agreement
        val daemon = time?.ntp?.daemon
        val restart = daemon != null && command == Commands.ntpRestart(daemon)
        val retries = if (daemon == NtpDaemon.ISC) SYNC_RETRIES_ISC else SYNC_RETRIES
        val journal = session.journal?.begin(JournalArea.System, "System › Time", "Sync the clock now", commands = listOf(command))
        // Not closeOnCancel: the sync runs in the store's scope, past the caller's.
        scope.launch {
            try {
                val result = session.exec(command, timeoutMs = if (restart) 30_000 else Commands.NTP_ONCE_TIMEOUT_MS)
                var read = RouterTimes.read(session, clocks).getOrNull()
                var tries = 0
                while (restart && tries < retries && read?.agreement !is ClockAgreement.Agree) {
                    delay(SYNC_WAIT_MS)
                    tries++
                    read = RouterTimes.read(session, clocks).getOrNull() ?: read
                }
                read?.let { time = it; error = null }
                syncOutcome = TimeCheck.sync(restart, result, before, read?.agreement, daemon?.service ?: NtpDaemon.BUSYBOX.service)
                syncOutcome?.let { o ->
                    if (o.ok) journal?.kept(readBack = o.lines.joinToString(" "), rollback = "none armed", exitCode = result.exitCode)
                    else journal?.failed(o.lines.joinToString(" "), exitCode = result.exitCode)
                }
            } catch (e: SshException) {
                syncOutcome = TimeOutcome(false, listOf("Failed: ${e.message}"))
                journal?.failed(e.message)
            } finally {
                syncing = false
            }
        }.join()
    }

    companion object {
        const val SYSTEM = "system.@system[0]"

        /**
         * A restarted ntpd polls once a second and steps after three samples; busybox's own notes
         * put a sync at about 10 s once the network is up. Five looks 3 s apart cover that with
         * room to spare.
         */
        const val SYNC_RETRIES = 5
        const val SYNC_WAIT_MS = 3_000L

        /**
         * ISC ntpd, restarted, sends a burst to each `iburst` server once its name resolves, and
         * sets the clock in about ten seconds by its own documentation. Eight looks 3 s apart
         * leave room for the names and a slow server.
         */
        const val SYNC_RETRIES_ISC = 8

        const val NTP_SETTLE_MS = 1_500L

        /**
         * How far behind this phone's the router's clock has to be before it is named as why a
         * feed failed: a week. Certificates are reissued every month or two, so by a clock that
         * far behind the one a feed serves may not be valid yet; nearer, a failure more likely
         * has another cause.
         */
        const val CLOCK_CAUSE_SEC = 7 * 86_400L

        /**
         * How long the Clients screen's pause cleanup waits after a zone apply: past its 10 s
         * read timeout, so no read that straddled the change is acted on.
         */
        const val PAUSE_HOLD_MS = 15_000L

        /** What the router printed, a few lines of it; with nothing printed, a non-zero exit; else null. */
        private fun answer(result: ExecResult): String? =
            (result.stderr + "\n" + result.stdout).lines().map { it.trim() }.filter { it.isNotEmpty() }
                .take(4).joinToString(" · ").ifEmpty { if (result.ok) null else "exit ${result.exitCode}" }
    }
}

/** What a re-read has to find after an apply or a sync, as sentences for the screen. */
object TimeCheck {

    /** The zone where it was put: both uci options, the file the C library reads, and `date` itself. */
    fun zone(name: String, posix: String, read: RouterTime, expectedOffsetSec: Int?): List<String> = buildList {
        val z = read.zone
        if (z.zonename != name) add("uci holds zonename '${z.zonename.orEmpty()}', not '$name'.")
        if (z.timezone != posix) add("uci holds timezone '${z.timezone.orEmpty()}', not '$posix'.")
        when {
            z.tmpTz != null -> if (z.tmpTz != posix) add("/tmp/TZ reads '${z.tmpTz}', not '$posix': the reload did not take.")
            z.localtime != null -> if (!z.localtime.endsWith("/$name")) add("/tmp/TZ is gone and /tmp/localtime points at ${z.localtime}, not $name.")
            else -> add("/tmp/TZ is not there, and no /tmp/localtime names the zone.")
        }
        if (expectedOffsetSec != null && read.offsetSec != expectedOffsetSec) {
            add("date +%z prints ${read.clock.offset}; $name reads ${TimeZones.numericOffset(expectedOffsetSec)} now.")
        }
    }

    /** NTP where it was put: uci, and procd running ntpd — with the new servers — or not at all. */
    fun ntp(on: Boolean, servers: List<String>, n: NtpState): List<String> = buildList {
        if (n.enabled != on) add("uci holds system.ntp.enabled='${n.enabledOption.orEmpty()}', so NTP is still ${if (n.enabled) "on" else "off"}.")
        if (n.servers != servers) add("uci holds the servers ${n.servers.joinToString(", ").ifEmpty { "(none)" }}.")
        if (n.available) {
            if (!on && n.running) add("ntpd is still running.")
            if (on && servers.isNotEmpty() && !n.running) add("ntpd is not running.")
            if (on && n.running) {
                val missing = servers.filter { it !in n.runningPeers }
                if (missing.isNotEmpty()) add("ntpd is running without ${missing.joinToString(", ")}: it kept its old servers.")
            }
        }
    }

    /** After an apply that ran [Commands.SYSNTPD_OFF]: busybox's ntpd no longer runs, and sysntpd is out of boot. */
    fun sysntpdOff(n: NtpState): List<String> = buildList {
        if (NtpDaemon.BUSYBOX.service in n.othersRunning) add("busybox's ntpd still runs under sysntpd.")
        if (n.sysntpdInBoot) add("sysntpd is still enabled at boot.")
    }

    /**
     * Each rewritten pause where it was put: its new end in uci, and the same end in the live
     * ruleset, which is what actually lets the device back on. A pause gone from uci has ended
     * (the Clients screen deletes them) and is not a failure.
     */
    fun pauses(rewrites: List<PauseRewrite>, read: RouterTime, names: Map<String, String> = emptyMap()): List<String> = buildList {
        rewrites.forEach { rw ->
            val who = names[rw.mac] ?: rw.mac
            val held = read.pauses[rw.mac] ?: return@forEach
            when {
                held != rw.to -> add("$who's pause: uci holds stop_date '$held', not '${rw.to}'.")
                read.livePauseEnds[rw.mac] == null -> add("$who's pause is not in the live firewall: fw4 loaded no rule for it.")
                read.livePauseEnds[rw.mac] != rw.liveEnd ->
                    add("$who's pause: the live firewall ends it ${read.livePauseEnds[rw.mac]}, not ${rw.liveEnd}.")
            }
        }
    }

    /** What the screen says when a zone that did not take kept the firewall where it was. */
    const val FIREWALL_LEFT = "The firewall was left alone: its pauses and schedules keep the zone the clock still follows."

    /**
     * After a zone that did not take, the script reverted the batch's firewall lines and loaded
     * nothing ([Commands.timeApply]): each pause's end has to be in uci as it was, in the zone the
     * clock still follows, for a retry to carry it once. A pause gone from uci has ended.
     */
    fun leftAlone(rewrites: List<PauseRewrite>, read: RouterTime, names: Map<String, String> = emptyMap()): List<String> = buildList {
        rewrites.forEach { rw ->
            val held = read.pauses[rw.mac] ?: return@forEach
            if (held != rw.from) add("${names[rw.mac] ?: rw.mac}'s pause: uci holds stop_date '$held', not '${rw.from}'.")
        }
        add(FIREWALL_LEFT)
    }

    /**
     * The firewall loaded again: fw4 rewrites /var/run/fw4.state on every reload. Without its
     * time, nothing can be said either way, and nothing is claimed.
     */
    fun firewallReload(beforeAt: Long?, afterAt: Long?): List<String> =
        if (beforeAt != null && afterAt != null && afterAt <= beforeAt) {
            listOf("The firewall did not reload: its rules that match on time still run in the old zone.")
        } else emptyList()

    /** What the screen says after an apply that read back clean. */
    fun applied(
        read: RouterTime,
        zone: Boolean,
        ntp: Boolean,
        firewall: Boolean = false,
        pauses: Int = 0,
        sysntpdOff: Boolean = false,
    ): List<String> = buildList {
        if (zone) {
            val c = read.clock
            val where = read.zone.tmpTz?.let { "/tmp/TZ holds $it" } ?: "/tmp/localtime → ${read.zone.localtime}"
            add("Applied — the router reads ${Pause.clock(c.now)} ${c.abbreviation.orEmpty()} (${c.offset}); $where.".replace("  ", " "))
        }
        if (firewall) {
            val schedules = read.timedRules.count { !it.pause }
            // Without fw4.state's time there is nothing to show the reload took, so it is not claimed.
            add(
                (if (read.firewallLoadedAt == null) "Firewall reload ran (not confirmed: no fw4.state time)" else "Firewall reloaded (fw4.state rewritten)") + ": " +
                    listOfNotNull(
                        schedules.takeIf { it > 0 }?.let { n -> "$n schedule${if (n == 1) " now follows" else "s now follow"} the new zone" },
                        pauses.takeIf { it > 0 }?.let { n -> "$n pause${if (n == 1) " ends" else "s end"} at the same moment as before" },
                    ).joinToString(", and ").ifEmpty { "its rules on time follow the new zone" } + "."
            )
        }
        if (ntp) {
            val n = read.ntp
            add(
                when {
                    !n.enabled -> "NTP is off" + if (n.available) " — ntpd stopped." else "."
                    n.running -> "NTP is on — ntpd running with ${n.runningPeers.size} server${if (n.runningPeers.size == 1) "" else "s"}."
                    else -> "NTP is on."
                }
            )
        }
        if (sysntpdOff) add("sysntpd stopped and taken out of boot.")
    }

    /** Sync now's verdict, from the clock read after it. */
    fun sync(
        restart: Boolean,
        result: ExecResult,
        before: ClockAgreement?,
        after: ClockAgreement?,
        service: String = NtpDaemon.BUSYBOX.service,
    ): TimeOutcome {
        val was = (before as? ClockAgreement.Off)?.let { " It was ${offText(it.sec)}." }.orEmpty()
        return when (after) {
            is ClockAgreement.Agree -> TimeOutcome(true, listOf("The router's clock is within ${after.withinSec} s of this phone's.$was"))
            is ClockAgreement.Off -> {
                val still = "the router's clock is still ${offText(after.sec)}"
                TimeOutcome(
                    false,
                    listOf(
                        when {
                            restart -> "$service restarted, but $still. Its time servers may not be answering."
                            !result.ok -> "ntpd gave up without setting the clock, and $still." +
                                (result.stderr + "\n" + result.stdout).lines().lastOrNull { it.isNotBlank() }?.let { " It said: ${it.trim()}" }.orEmpty()
                            else -> "ntpd finished, but $still."
                        }
                    ),
                )
            }
            null -> TimeOutcome(false, listOf("Couldn't read the router's clock back after the sync."))
        }
    }

    /** `41 s behind this phone's`, `3 min 12 s ahead of this phone's`. */
    fun offText(sec: Long): String = TimeText.span(sec) + if (sec < 0) " behind this phone's" else " ahead of this phone's"

    /** `41 s behind`, `3 min 12 s ahead`. */
    fun offShort(sec: Long): String = TimeText.span(sec) + if (sec < 0) " behind" else " ahead"
}
