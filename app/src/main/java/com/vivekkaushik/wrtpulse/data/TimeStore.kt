package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DiagTarget
import com.vivekkaushik.wrtpulse.ops.NtpState
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.RouterDate
import com.vivekkaushik.wrtpulse.ops.TargetCheck
import com.vivekkaushik.wrtpulse.ops.TimeZones
import kotlinx.coroutines.delay

/** What an apply or a sync found when it read the router back: what to say, and whether it is good news. */
data class TimeOutcome(val ok: Boolean, val lines: List<String>)

/** The zone's dry run: the router's clock read through a POSIX string, before anything is written. */
data class ZoneDryRun(val posix: String, val command: String, val date: RouterDate?, val output: String)

/** What a new zone does to the pauses running now, whose ends are router-local times. */
data class PauseShift(
    /** Pauses still running. */
    val count: Int,
    /** How far their ends move, in seconds: positive when they come sooner. */
    val sooner: Int,
    /** How many of them have less than that left, and so end as soon as the zone changes. */
    val endingAtOnce: Int,
)

/**
 * System › Time: the router's clock against this phone's, its zone, and NTP.
 *
 * The same shape as the other staging stores — one read, staged edits over it, a diff, one
 * batch — with two things of its own. The zone is two options written together, the name and
 * its POSIX string from [TimeZones], and the batch is followed by the reload that makes it
 * live and a re-read of uci, /tmp/TZ and `date` to see that it did. And Sync now is not a uci
 * write at all: it runs at once, on whatever NTP the router has now.
 */
class TimeStore(private val session: RouterSession, private val clocks: Clocks = DeviceClocks) : Refreshable {

    var time by mutableStateOf<RouterTime?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var syncing by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null)

    /** What the last apply found on the router afterwards. */
    var outcome by mutableStateOf<TimeOutcome?>(null)

    /** What the last Sync now found on the router afterwards. */
    var syncOutcome by mutableStateOf<TimeOutcome?>(null)

    var dryRun by mutableStateOf<ZoneDryRun?>(null); private set

    /** The auto-snapshot hook; a failure here aborts the apply. */
    var beforeApply: (suspend () -> Unit)? = null

    /** Told how each apply ended: true when the router took it, false when it did not. */
    var afterApply: ((kept: Boolean) -> Unit)? = null

    // ---- staging ----

    /** The zone picked, by its table name; null when the zone is not being changed. */
    var stagedZone by mutableStateOf<String?>(null); private set

    var stagedNtpOn by mutableStateOf<Boolean?>(null); private set

    var stagedServers by mutableStateOf<List<String>?>(null); private set

    // ---- reading ----

    override suspend fun load() {
        RouterTimes.read(session, clocks)
            .onSuccess { time = it; loaded = true; error = null }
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

    /** Stages [name] (or the zone it is an alias of); picking what uci holds, and the clock follows, unstages. */
    fun stageZone(name: String) {
        val zone = TimeZones.canonical(name) ?: return
        stagedZone = if (zoneChanges(zone).isEmpty() && !reloadOnly(zone)) null else zone
        if (dryRun?.posix != TimeZones.posix(zone)) dryRun = null
        outcome = null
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
    }

    private val ntpChanging: Boolean get() = stagedNtpOn != null || stagedServers != null

    /** `system.ntp` has to be made first: it is missing, and NTP is being set up. */
    private val newNtpSection: Boolean get() = time?.ntp?.section == false && (stagedNtpOn == true || stagedServers != null)

    /** The list the batch writes; null when it leaves the list alone. LuCI's defaults go into a new section. */
    private val serversToWrite: List<String>?
        get() = stagedServers ?: if (newNtpSection) NtpState.DEFAULT_SERVERS else null

    /** NTP comes on while sysntpd is left out of boot: enable it, as LuCI does. */
    private val enableAtBoot: Boolean
        get() = ntpChanging && ntpOn && time?.ntp?.let { it.available && !it.bootEnabled } == true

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
        if (newNtpSection) add("set system.ntp=timeserver")
        stagedNtpOn?.let { add("set system.ntp.enabled='${if (it) "1" else "0"}'") }
        serversToWrite?.let { list ->
            if (time?.ntp?.servers.orEmpty().isNotEmpty()) add("delete system.ntp.server")
            list.forEach { add("add_list system.ntp.server='${Commands.escapeValue(it)}'") }
        }
    }

    /** The whole script Apply runs: the batch, its commit, and each reload the change needs. */
    fun applyScript(): String = Commands.timeApply(ops(), zone = zoneChanging, ntp = ntpChanging, enableAtBoot = enableAtBoot)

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
        if (newNtpSection) add("+ system.ntp=timeserver" to true)
        stagedNtpOn?.let { on ->
            t.ntp.enabledOption?.let { add("- system.ntp.enabled='$it'" to false) }
            add("+ system.ntp.enabled='${if (on) "1" else "0"}'" to true)
        }
        serversToWrite?.let { list ->
            t.ntp.servers.filter { it !in list }.forEach { add("- system.ntp.server='$it'" to false) }
            list.filter { it !in t.ntp.servers }.forEach { add("+ system.ntp.server='$it'" to true) }
        }
    }

    fun revert() {
        stagedZone = null
        stagedNtpOn = null
        stagedServers = null
        dryRun = null
        error = null
    }

    /** Drops staged values the router now holds anyway, after an apply that only partly took. */
    private fun prune() {
        stagedZone?.let { if (zoneChanges(it).isEmpty() && !reloadOnly(it)) stagedZone = null }
        stagedNtpOn?.let { if (it == (time?.ntp?.enabled == true)) stagedNtpOn = null }
        stagedServers?.let { if (it == time?.ntp?.servers.orEmpty()) stagedServers = null }
    }

    // ---- the zone's dry run ----

    /** Runs [Commands.zoneDryRun] for the staged zone, once per string. */
    suspend fun dryRunZone() {
        val posix = stagedZone?.let { TimeZones.posix(it) } ?: return
        if (dryRun?.posix == posix) return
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
     * What the staged zone does to running pauses. Their ends are router-local times, read
     * against the router's local clock: when that clock jumps forward by the change in offset,
     * every end comes that much sooner, and one with less than that left is over at once.
     */
    fun pauseShift(): PauseShift? {
        val t = time ?: return null
        if (t.pauses.isEmpty() || !zoneChanging) return null
        val sooner = (stagedOffsetSec() ?: return null) - (t.offsetSec ?: return null)
        if (sooner == 0) return null
        val now = Pause.stamp(t.clock.at(clocks.elapsedMs()))
        val left = t.pauses.values.mapNotNull { Pause.secondsLeft(it, now) }.filter { it > 0 }
        if (left.isEmpty()) return null
        return PauseShift(left.size, sooner, if (sooner > 0) left.count { it <= sooner } else 0)
    }

    // ---- applying ----

    /**
     * One batch, then the reloads, then a re-read that has to find each value where it was put:
     * uci, then /tmp/TZ (or the /tmp/localtime link), then `date +%z` against the offset the
     * dry run printed. No rollback: neither a zone nor NTP can take the connection with it.
     */
    suspend fun apply(): Boolean {
        if (pendingCount == 0 || applying) return true
        if (time == null) return false
        applying = true
        error = null
        outcome = null
        val zone = stagedZone?.takeIf { zoneChanging }
        val posix = zone?.let { TimeZones.posix(it) }
        val offset = stagedOffsetSec()
        val ntp = ntpChanging
        val wantOn = ntpOn
        val wantServers = serversToWrite ?: time?.ntp?.servers.orEmpty()
        val script = applyScript()
        return try {
            beforeApply?.invoke()
            val result = session.exec(script, timeoutMs = 30_000)
            var read = RouterTimes.read(session, clocks).getOrNull()
            // procd starts or stops ntpd on the reload's say-so, a moment after it returns.
            if (ntp && read != null && read.ntp.available && read.ntp.running != (wantOn && wantServers.isNotEmpty())) {
                delay(NTP_SETTLE_MS)
                read = RouterTimes.read(session, clocks).getOrNull() ?: read
            }
            read?.let { time = it }
            // The re-read is the verdict, not the exit code: an init script can return non-zero
            // having done its job, or zero having printed why it would not.
            val problems = buildList {
                if (read == null) add("Couldn't read the router back to check it.")
                else {
                    if (zone != null && posix != null) addAll(TimeCheck.zone(zone, posix, read, offset))
                    if (ntp) addAll(TimeCheck.ntp(wantOn, wantServers, read.ntp))
                }
                if (isNotEmpty()) answer(result)?.let { add("The router said: $it") }
            }
            val ok = problems.isEmpty()
            outcome = TimeOutcome(ok, if (ok) TimeCheck.applied(read!!, zone != null, ntp) else problems)
            if (ok) revert() else prune()
            afterApply?.invoke(ok)
            ok
        } catch (e: SshException) {
            error = e.message
            afterApply?.invoke(false)
            false
        } finally {
            applying = false
        }
    }

    // ---- sync now ----

    /** What Sync now runs on the router as last read, or why it cannot run anything. */
    private fun syncPlan(): Pair<String?, String?> {
        val n = time?.ntp ?: return null to null
        if (n.running) return Commands.NTP_RESTART to null
        if (!n.available) return null to "This router's busybox has no ntpd."
        if (n.foreign) return null to "Another ntpd is already running; a second would fight it over the clock."
        val usable = n.servers.filter { DiagTarget.check(it) is TargetCheck.Ok }
        if (usable.isEmpty()) {
            return null to if (n.servers.isEmpty()) "No time servers are set." else "None of the servers is a hostname or an address."
        }
        return Commands.ntpOnce(usable) to null
    }

    /** The exact command Sync now runs: a restart while sysntpd runs, a one-shot ntpd when nothing does. */
    val syncCommand: String? get() = syncPlan().first

    val syncBlocked: String? get() = syncPlan().second

    /**
     * Runs [syncCommand], then reads the clock until it agrees with this phone's or the new
     * ntpd has had its burst. Exit 0 says nothing about the clock — ntpd also exits 0 when it
     * found it within a second — so the verdict is the re-read's.
     */
    suspend fun syncNow() {
        val command = syncCommand ?: return
        if (syncing || applying) return
        syncing = true
        syncOutcome = null
        val before = time?.agreement
        val restart = command == Commands.NTP_RESTART
        try {
            val result = session.exec(command, timeoutMs = if (restart) 30_000 else Commands.NTP_ONCE_TIMEOUT_MS)
            var read = RouterTimes.read(session, clocks).getOrNull()
            var tries = 0
            while (restart && tries < SYNC_RETRIES && read?.agreement !is ClockAgreement.Agree) {
                delay(SYNC_WAIT_MS)
                tries++
                read = RouterTimes.read(session, clocks).getOrNull() ?: read
            }
            read?.let { time = it }
            syncOutcome = TimeCheck.sync(restart, result, before, read?.agreement)
        } catch (e: SshException) {
            syncOutcome = TimeOutcome(false, listOf("Failed: ${e.message}"))
        } finally {
            syncing = false
        }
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

        const val NTP_SETTLE_MS = 1_500L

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

    /** What the screen says after an apply that read back clean. */
    fun applied(read: RouterTime, zone: Boolean, ntp: Boolean): List<String> = buildList {
        if (zone) {
            val c = read.clock
            val where = read.zone.tmpTz?.let { "/tmp/TZ holds $it" } ?: "/tmp/localtime → ${read.zone.localtime}"
            add("Applied — the router reads ${Pause.clock(c.now)} ${c.abbreviation.orEmpty()} (${c.offset}); $where.".replace("  ", " "))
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
    }

    /** Sync now's verdict, from the clock read after it. */
    fun sync(restart: Boolean, result: ExecResult, before: ClockAgreement?, after: ClockAgreement?): TimeOutcome {
        val was = (before as? ClockAgreement.Off)?.let { " It was ${offText(it.sec)}." }.orEmpty()
        return when (after) {
            is ClockAgreement.Agree -> TimeOutcome(true, listOf("The router's clock is within ${after.withinSec} s of this phone's.$was"))
            is ClockAgreement.Off -> {
                val still = "the router's clock is still ${offText(after.sec)}"
                TimeOutcome(
                    false,
                    listOf(
                        when {
                            restart -> "sysntpd restarted, but $still. Its time servers may not be answering."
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
