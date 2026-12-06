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
import com.vivekkaushik.wrtpulse.ops.DiagTarget
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.NtpDaemon
import com.vivekkaushik.wrtpulse.ops.NtpState
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.RouterDate
import com.vivekkaushik.wrtpulse.ops.TargetCheck
import com.vivekkaushik.wrtpulse.ops.TimeZones
import com.vivekkaushik.wrtpulse.ops.TzZone
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.exitCode
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/** What an apply or a sync found when it read the router back: what to say, and whether it is good news. */
data class TimeOutcome(val ok: Boolean, val lines: List<UiText>)

/**
 * The zone's dry run: the router's clock read through a POSIX string, before anything is written.
 * [output] is what the router printed, or why it printed nothing.
 */
data class ZoneDryRun(val posix: String, val command: String, val date: RouterDate?, val output: UiText)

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
    var error by mutableStateOf<UiText?>(null)

    /**
     * Why the last apply was refused or broke off; kept until the next apply, a discard or a
     * change staged, whatever the reads do. Like [outcome], it speaks for what that apply was
     * given, and a change staged since was never applied.
     */
    var applyError by mutableStateOf<UiText?>(null)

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
            ?.let { TimeOutcome(false, listOf(UiText.res(R.string.time_broke_off, it))) }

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
            .onFailure { error = it.clockReadText() ?: UiText.res(R.string.time_error_no_answer) }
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
    fun serverProblem(raw: String): UiText? {
        val host = when (val check = DiagTarget.check(raw)) {
            is TargetCheck.Bad -> return check.reason
            is TargetCheck.Ok -> check.target
        }
        return if (servers.any { it.equals(host, ignoreCase = true) }) UiText.res(R.string.time_server_listed, host) else null
    }

    /** Stages [raw] onto the server list; returns why not when it cannot go there. */
    fun addServer(raw: String): UiText? {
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
    @get:StringRes
    val pendingLabel: Int
        get() = when {
            zoneChanging && ntpChanging -> R.string.time_pending_all
            zoneChanging -> R.string.time_pending_zone
            else -> R.string.time_pending_ntp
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
    fun pauseLines(): List<UiText> {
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
            val abbreviation = TimeZones.abbreviationAt(zone, offset)
            val name = clientName(rw.mac) ?: rw.mac
            val ends = TimeText.clockOn(to, today)
            val was = Pause.clock(from)
            val now = TimeText.clockOn(to, from)
            if (abbreviation != null) UiText.res(R.string.time_pause_line_abbr, name, ends, abbreviation, was, now)
            else UiText.res(R.string.time_pause_line, name, ends, was, now)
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
            ZoneDryRun(posix, command, Parsers.routerDate(out.stdout), UiText.verbatim((out.stdout + out.stderr).trim()))
        } catch (e: SshException) {
            ZoneDryRun(posix, command, null, if (e.message != null) e.uiText() else UiText.res(R.string.common_no_answer))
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
        return ZoneShift.ByOffset(routerOffset, toOffset, if (dry != null) OffsetSource.DRY_RUN else OffsetSource.PHONE)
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
    fun problems(): List<UiText> = buildList {
        val t = time ?: return@buildList
        if (zoneChanging && t.pauses.isNotEmpty() && zoneShift() == null) {
            add(UiText.res(R.string.time_problem_pauses))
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
        val journal = session.journal?.let { j ->
            j.begin(
                JournalArea.System, UiText.res(R.string.time_journal_screen),
                zone?.let { UiText.res(R.string.time_journal_zone, it.name) } ?: JournalTitles.of(UiText.res(R.string.time_title), diff),
                diff, listOf(commitLine().removePrefix("$ ")),
            )
        }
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
                    if (read == null) add(UiText.res(R.string.time_check_unread))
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
                    if (isNotEmpty()) answer(result)?.let { add(UiText.res(R.string.time_router_said, it)) }
                }
                val ok = problems.isEmpty()
                outcome = TimeOutcome(
                    ok,
                    if (ok) TimeCheck.applied(read!!, zone != null, ntp, firewall, rewrites.count { it.mac in read.pauses }, sysntpd) else problems,
                )
                if (ok) clearStaged() else prune()
                if (ok) journal?.kept(readBack = sentences(outcome!!.lines), rollback = UiText.res(R.string.time_rollback_none), exitCode = result.exitCode)
                else journal?.failed(sentences(problems), exitCode = result.exitCode)
                afterApply?.invoke(ok)
                ok
            } catch (e: SshException) {
                applyError = e.uiText()
                journal?.failed(e.uiText(), exitCode = e.exitCode())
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
            ?.let { plan.copy(problem = UiText.res(R.string.time_feed_failed, Commands.NTPD_PACKAGE, plan.packageManager, it)) }
            ?: plan
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, UiText.res(R.string.common_failed, e.uiText()))
    }

    /**
     * Installs ntpd once the user has seen the plan, then reads the router back: the verdict is
     * the re-read's — ISC ntpd there, and running unless NTP is off or has no server. Like
     * [apply], it runs in [scope], so leaving the screen does not drop the re-read.
     */
    /** Journaled (#25) as an install; the body is [installNtpdRun]. */
    suspend fun installNtpd(): Outcome = session.journal.action(
        JournalArea.System, UiText.res(R.string.time_journal_screen), UiText.res(R.string.time_journal_install, Commands.NTPD_PACKAGE),
        listOf(Commands.NTPD_INSTALL),
    ) { installNtpdRun() }

    private suspend fun installNtpdRun(): Outcome {
        // Nothing was sent: the journal keeps no entry for it.
        if (installing || applying || syncing) return Outcome.notSent(UiText.res(R.string.common_failed, UiText.res(R.string.time_wait_change)))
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
                val exit = result.exitCode.takeUnless { result.ok }
                val said = answer(result)
                when {
                    n == null -> Outcome.failed(UiText.res(R.string.common_failed, UiText.res(R.string.time_install_unread)), exit)
                    n.daemon != NtpDaemon.ISC -> Outcome.failed(
                        UiText.res(
                            R.string.common_failed,
                            clockCause()?.let { cause ->
                                said?.let { UiText.res(R.string.common_sentences_2, cause, UiText.res(R.string.time_pm_said, it)) } ?: cause
                            } ?: said ?: UiText.res(R.string.time_ntpd_missing),
                        ),
                        exit,
                    )
                    n.running -> Outcome.done(UiText.res(R.string.time_installed_running))
                    !n.enabled -> Outcome.done(UiText.res(R.string.time_installed_ntp_off))
                    n.servers.isEmpty() -> Outcome.done(UiText.res(R.string.time_installed_no_server))
                    else -> Outcome.done(UiText.res(R.string.time_installed_not_running))
                }
            } catch (e: SshException) {
                Outcome.failed(UiText.res(R.string.common_failed, e.uiText()), e.exitCode())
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
    private fun clockCause(): UiText? {
        val off = time?.agreement as? ClockAgreement.Off ?: return null
        if (off.sec > -CLOCK_CAUSE_SEC) return null
        return UiText.res(R.string.time_clock_cause, TimeCheck.offText(off.sec), SET_DATE)
    }

    // ---- sync now ----

    /** What Sync now runs on the router as last read, or why it cannot run anything. */
    private fun syncPlan(): Pair<String?, UiText?> {
        val n = time?.ntp ?: return null to null
        val d = n.daemon
        // Something else sets this clock already: a second clock-setter would fight it.
        val busy = n.othersRunning.firstOrNull()?.let { UiText.res(R.string.time_sync_busy, it) }
            ?: UiText.res(R.string.time_sync_busy_foreign).takeIf { n.foreign }
        val usable = n.servers.filter { DiagTarget.check(it) is TargetCheck.Ok }
        return when {
            // What sets the clock now comes first; an installed daemon that is not running sets nothing.
            d == null -> null to (
                n.othersRunning.firstOrNull { it in NtpState.OTHER_DAEMONS }
                    ?.let { UiText.res(R.string.time_sync_other_keeps, it) }
                    ?: busy
                    ?: n.others.firstOrNull { it in NtpState.OTHER_DAEMONS }?.let { UiText.res(R.string.time_sync_other_stopped, it) }
                    ?: UiText.res(R.string.time_sync_no_ntpd)
            )
            // A restart of the ntpd that runs starts no second one.
            n.running -> Commands.ntpRestart(d) to null
            busy != null -> null to busy
            // ISC ntpd's own one-shot (-q) has no time limit of its own, and the file it would
            // read is written only while NTP is on. With NTP off nothing runs: switched on,
            // ntpd starts and sets the clock.
            d == NtpDaemon.ISC && !n.enabled -> null to UiText.res(R.string.time_sync_ntp_off)
            usable.isEmpty() -> null to UiText.res(if (n.servers.isEmpty()) R.string.time_sync_no_servers else R.string.time_sync_no_usable)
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

    val syncBlocked: UiText? get() = syncPlan().second

    /** The warning under the NTP card when another clock-setter runs beside the card's own ntpd; null otherwise. */
    val ntpWarning: UiText?
        get() {
            val n = time?.ntp ?: return null
            // With the card's own ntpd stopped, the other keeps the clock alone; Sync now's reason names it.
            if (n.daemon == null || !n.running || n.othersRunning.isEmpty()) return null
            return if (n.daemon == NtpDaemon.ISC && NtpDaemon.BUSYBOX.service in n.othersRunning) {
                UiText.res(R.string.time_warn_sysntpd)
            } else {
                val names = n.othersRunning.map { UiText.verbatim(it) }.reduce { a, b -> UiText.res(R.string.common_list_and, a, b) }
                UiText.plural(R.plurals.time_warn_also_runs, n.othersRunning.size, names)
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
        val journal = session.journal?.begin(
            JournalArea.System, UiText.res(R.string.time_journal_screen), UiText.res(R.string.time_journal_sync), commands = listOf(command),
        )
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
                    if (o.ok) journal?.kept(readBack = sentences(o.lines), rollback = UiText.res(R.string.common_rollback_none), exitCode = result.exitCode)
                    else journal?.failed(sentences(o.lines), exitCode = result.exitCode)
                }
            } catch (e: SshException) {
                syncOutcome = TimeOutcome(false, listOf(UiText.res(R.string.common_failed, e.uiText())))
                journal?.failed(e.uiText(), exitCode = e.exitCode())
            } finally {
                syncing = false
            }
        }.join()
    }

    companion object {
        const val SYSTEM = "system.@system[0]"

        /** How to set the clock by hand, as the feed failure says it: a command, kept out of the sentence's resource. */
        const val SET_DATE = "date -s 'YYYY-MM-DD hh:mm'"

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
        private fun answer(result: ExecResult): UiText? =
            (result.stderr + "\n" + result.stdout).lines().map { it.trim() }.filter { it.isNotEmpty() }
                .take(4).joinToString(" · ").ifEmpty { null }?.let { UiText.verbatim(it) }
                ?: if (result.ok) null else UiText.res(R.string.common_exit_code, result.exitCode)

        /** Several sentences as one paragraph, the way the journal stores them. */
        internal fun sentences(lines: List<UiText>): UiText =
            lines.reduceOrNull { a, b -> UiText.res(R.string.common_sentences_2, a, b) } ?: UiText.verbatim("")
    }
}

/** What a re-read has to find after an apply or a sync, as sentences for the screen. */
object TimeCheck {

    /** The zone where it was put: both uci options, the file the C library reads, and `date` itself. */
    fun zone(name: String, posix: String, read: RouterTime, expectedOffsetSec: Int?): List<UiText> = buildList {
        val z = read.zone
        if (z.zonename != name) add(UiText.res(R.string.time_check_zonename, z.zonename.orEmpty(), name))
        if (z.timezone != posix) add(UiText.res(R.string.time_check_timezone, z.timezone.orEmpty(), posix))
        when {
            z.tmpTz != null -> if (z.tmpTz != posix) add(UiText.res(R.string.time_check_tmp_tz, z.tmpTz, posix))
            z.localtime != null -> if (!z.localtime.endsWith("/$name")) add(UiText.res(R.string.time_check_localtime, z.localtime, name))
            else -> add(UiText.res(R.string.time_check_no_tz))
        }
        if (expectedOffsetSec != null && read.offsetSec != expectedOffsetSec) {
            add(UiText.res(R.string.time_check_offset, read.clock.offset, name, TimeZones.numericOffset(expectedOffsetSec)))
        }
    }

    /** NTP where it was put: uci, and procd running ntpd — with the new servers — or not at all. */
    fun ntp(on: Boolean, servers: List<String>, n: NtpState): List<UiText> = buildList {
        if (n.enabled != on) {
            add(UiText.res(if (n.enabled) R.string.time_check_ntp_still_on else R.string.time_check_ntp_still_off, n.enabledOption.orEmpty()))
        }
        if (n.servers != servers) {
            add(
                if (n.servers.isEmpty()) UiText.res(R.string.time_check_servers_none)
                else UiText.res(R.string.time_check_servers, n.servers.joinToString(", "))
            )
        }
        if (n.available) {
            if (!on && n.running) add(UiText.res(R.string.time_check_ntpd_still_running))
            if (on && servers.isNotEmpty() && !n.running) add(UiText.res(R.string.time_check_ntpd_not_running))
            if (on && n.running) {
                val missing = servers.filter { it !in n.runningPeers }
                if (missing.isNotEmpty()) add(UiText.res(R.string.time_check_ntpd_old_servers, missing.joinToString(", ")))
            }
        }
    }

    /** After an apply that ran [Commands.SYSNTPD_OFF]: busybox's ntpd no longer runs, and sysntpd is out of boot. */
    fun sysntpdOff(n: NtpState): List<UiText> = buildList {
        if (NtpDaemon.BUSYBOX.service in n.othersRunning) add(UiText.res(R.string.time_check_sysntpd_runs))
        if (n.sysntpdInBoot) add(UiText.res(R.string.time_check_sysntpd_boot))
    }

    /**
     * Each rewritten pause where it was put: its new end in uci, and the same end in the live
     * ruleset, which is what actually lets the device back on. A pause gone from uci has ended
     * (the Clients screen deletes them) and is not a failure.
     */
    fun pauses(rewrites: List<PauseRewrite>, read: RouterTime, names: Map<String, String> = emptyMap()): List<UiText> = buildList {
        rewrites.forEach { rw ->
            val who = names[rw.mac] ?: rw.mac
            val held = read.pauses[rw.mac] ?: return@forEach
            when {
                held != rw.to -> add(UiText.res(R.string.time_check_pause_uci, who, held, rw.to))
                read.livePauseEnds[rw.mac] == null -> add(UiText.res(R.string.time_check_pause_not_live, who))
                read.livePauseEnds[rw.mac] != rw.liveEnd ->
                    add(UiText.res(R.string.time_check_pause_live, who, read.livePauseEnds[rw.mac]!!, rw.liveEnd))
            }
        }
    }

    /** What the screen says when a zone that did not take kept the firewall where it was. */
    val FIREWALL_LEFT: UiText = UiText.res(R.string.time_check_firewall_left)

    /**
     * After a zone that did not take, the script reverted the batch's firewall lines and loaded
     * nothing ([Commands.timeApply]): each pause's end has to be in uci as it was, in the zone the
     * clock still follows, for a retry to carry it once. A pause gone from uci has ended.
     */
    fun leftAlone(rewrites: List<PauseRewrite>, read: RouterTime, names: Map<String, String> = emptyMap()): List<UiText> = buildList {
        rewrites.forEach { rw ->
            val held = read.pauses[rw.mac] ?: return@forEach
            if (held != rw.from) add(UiText.res(R.string.time_check_pause_uci, names[rw.mac] ?: rw.mac, held, rw.from))
        }
        add(FIREWALL_LEFT)
    }

    /**
     * The firewall loaded again: fw4 rewrites /var/run/fw4.state on every reload. Without its
     * time, nothing can be said either way, and nothing is claimed.
     */
    fun firewallReload(beforeAt: Long?, afterAt: Long?): List<UiText> =
        if (beforeAt != null && afterAt != null && afterAt <= beforeAt) {
            listOf(UiText.res(R.string.time_check_firewall_stale))
        } else emptyList()

    /** What the screen says after an apply that read back clean. */
    fun applied(
        read: RouterTime,
        zone: Boolean,
        ntp: Boolean,
        firewall: Boolean = false,
        pauses: Int = 0,
        sysntpdOff: Boolean = false,
    ): List<UiText> = buildList {
        if (zone) {
            val c = read.clock
            val clock = Pause.clock(c.now)
            val abbr = c.abbreviation?.ifBlank { null }
            val tz = read.zone.tmpTz
            add(
                when {
                    tz != null && abbr != null -> UiText.res(R.string.time_applied_tz_abbr, clock, abbr, c.offset, tz)
                    tz != null -> UiText.res(R.string.time_applied_tz, clock, c.offset, tz)
                    abbr != null -> UiText.res(R.string.time_applied_lt_abbr, clock, abbr, c.offset, read.zone.localtime.toString())
                    else -> UiText.res(R.string.time_applied_lt, clock, c.offset, read.zone.localtime.toString())
                }
            )
        }
        if (firewall) {
            val schedules = read.timedRules.count { !it.pause }
            val what = listOfNotNull(
                schedules.takeIf { it > 0 }?.let { n -> UiText.plural(R.plurals.time_applied_schedules, n) },
                pauses.takeIf { it > 0 }?.let { n -> UiText.plural(R.plurals.time_applied_pauses, n) },
            ).reduceOrNull { a, b -> UiText.res(R.string.time_applied_and, a, b) } ?: UiText.res(R.string.time_applied_rules)
            // Without fw4.state's time there is nothing to show the reload took, so it is not claimed.
            add(UiText.res(if (read.firewallLoadedAt == null) R.string.time_applied_fw_ran else R.string.time_applied_fw_reloaded, what))
        }
        if (ntp) {
            val n = read.ntp
            add(
                when {
                    !n.enabled -> UiText.res(if (n.available) R.string.time_applied_ntp_off_stopped else R.string.time_applied_ntp_off)
                    n.running -> UiText.plural(R.plurals.time_applied_ntp_running, n.runningPeers.size)
                    else -> UiText.res(R.string.time_applied_ntp_on)
                }
            )
        }
        if (sysntpdOff) add(UiText.res(R.string.time_applied_sysntpd_off))
    }

    /** Sync now's verdict, from the clock read after it. */
    fun sync(
        restart: Boolean,
        result: ExecResult,
        before: ClockAgreement?,
        after: ClockAgreement?,
        service: String = NtpDaemon.BUSYBOX.service,
    ): TimeOutcome {
        val was = (before as? ClockAgreement.Off)?.let { UiText.res(R.string.time_sync_was, offText(it.sec)) }
        fun withWas(text: UiText) = was?.let { UiText.res(R.string.common_sentences_2, text, it) } ?: text
        return when (after) {
            is ClockAgreement.Agree -> TimeOutcome(
                true,
                listOf(withWas(UiText.plural(R.plurals.time_sync_within, after.withinSec.toInt()))),
            )
            is ClockAgreement.Off -> {
                val off = offText(after.sec)
                val said = (result.stderr + "\n" + result.stdout).lines().lastOrNull { it.isNotBlank() }?.trim()
                TimeOutcome(
                    false,
                    listOf(
                        when {
                            restart -> UiText.res(R.string.time_sync_restarted_off, service, off)
                            !result.ok -> UiText.res(R.string.time_sync_gave_up, off).let { gave ->
                                said?.let { UiText.res(R.string.common_sentences_2, gave, UiText.res(R.string.time_sync_it_said, it)) } ?: gave
                            }
                            else -> UiText.res(R.string.time_sync_finished_off, off)
                        }
                    ),
                )
            }
            null -> TimeOutcome(false, listOf(UiText.res(R.string.time_sync_unread)))
        }
    }

    /** `41 s behind this phone's`, `3 min 12 s ahead of this phone's`. */
    fun offText(sec: Long): UiText = UiText.res(if (sec < 0) R.string.time_off_behind_phone else R.string.time_off_ahead_phone, TimeText.span(sec))

    /** `41 s behind`, `3 min 12 s ahead`. */
    fun offShort(sec: Long): UiText = UiText.res(if (sec < 0) R.string.time_off_behind else R.string.time_off_ahead, TimeText.span(sec))
}
