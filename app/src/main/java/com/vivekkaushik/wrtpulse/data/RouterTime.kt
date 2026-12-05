package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.NtpState
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.TimedRule
import com.vivekkaushik.wrtpulse.ops.TimeZones
import com.vivekkaushik.wrtpulse.ops.ZoneSettings
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.abs

/**
 * Where the time screens take "now" from. Tests swap it: android.os.SystemClock does not run
 * on the JVM, and a test needs a phone in a zone of its choosing.
 */
interface Clocks {
    /** Monotonic, for carrying a read forward: `SystemClock.elapsedRealtime()`. */
    fun elapsedMs(): Long

    /** This phone's wall clock, for holding the router's against. */
    fun wallMs(): Long

    /** This phone's zone, as the system reports it — possibly an alias such as Asia/Calcutta. */
    fun zone(): ZoneId
}

object DeviceClocks : Clocks {
    override fun elapsedMs(): Long = android.os.SystemClock.elapsedRealtime()
    override fun wallMs(): Long = System.currentTimeMillis()
    override fun zone(): ZoneId = ZoneId.systemDefault()
}

/** One read of the router's time: its clock against this phone's, its zone, and its NTP. */
data class RouterTime(
    val clock: RouterClock,
    val zone: ZoneSettings,
    val ntp: NtpState,
    /** The app's pause rules, MAC → `stop_date`: ends written in router-local time. */
    val pauses: Map<String, String> = emptyMap(),
    /** Every firewall section that matches on the clock, the pauses among them. */
    val timedRules: List<TimedRule> = emptyList(),
    /** MAC → the end each pause carries in the live ruleset, as nft prints it (`2026-12-02 22:00:00`). */
    val livePauseEnds: Map<String, String> = emptyMap(),
    /** When the firewall last loaded, by the router's clock (fw4's state file); null when unknown. */
    val firewallLoadedAt: Long? = null,
    /** Router minus phone at the read, in ms: positive when the router is ahead. */
    val skewMs: Long? = null,
    /** How far [skewMs] can be out: `date` prints whole seconds, and the reply took a round trip. */
    val skewErrorMs: Long = 0,
) {
    /** The router's UTC offset now, from its own `date +%z`. */
    val offsetSec: Int? get() = TimeZones.parseNumericOffset(clock.offset)

    /** How the two clocks compare, whatever zones they show; null when the router's epoch was not read. */
    val agreement: ClockAgreement? get() = skewMs?.let { ClockAgreement.of(it, skewErrorMs) }

    /** Some firewall rule depends on the zone: a zone change has to reload the firewall. */
    val hasTimeMatches: Boolean get() = timedRules.isNotEmpty()
}

/** The router's clock against this phone's. */
sealed interface ClockAgreement {
    /** Within [withinSec] of each other, which is as close as one read can tell. */
    data class Agree(val withinSec: Long) : ClockAgreement

    /** [sec] apart: positive when the router is ahead. */
    data class Off(val sec: Long) : ClockAgreement

    companion object {
        /** Past this, beyond what the read itself cannot tell apart, the router's clock is wrong. */
        const val AGREE_MS = 2_000L

        fun of(skewMs: Long, errorMs: Long): ClockAgreement =
            if (abs(skewMs) - errorMs <= AGREE_MS) Agree(maxOf(1L, (abs(skewMs) + errorMs + 999) / 1000))
            else Off(Math.round(skewMs / 1000.0))
    }
}

/** How the router's zone stands against this phone's. */
enum class ZoneMismatch {
    /** The same clock: same offset now, same daylight-saving rules. */
    NONE,

    /** Local time is apart right now. */
    OFFSET,

    /** The same offset today, but the daylight-saving rules differ, so they part during the year. */
    RULES,
}

/** A read that came back without a clock in it: `date` printed nothing the app could read. */
class ClockSilent : IllegalStateException("The router's clock did not answer")

/**
 * Why a read of the router's clock failed, for a screen (#18): the app's words for a clock that
 * did not answer, the transport's for anything else; null when the failure says nothing.
 */
fun Throwable.clockReadText(): UiText? = when {
    this is ClockSilent -> UiText.res(R.string.time_error_clock_silent)
    message != null -> uiText()
    else -> null
}

object RouterTimes {

    /** The pause sheet's read: the clock, its zone, and whether fw4 is there to end a rule. */
    suspend fun clock(session: RouterSession, clocks: Clocks = DeviceClocks): Result<RouterClock> = try {
        val before = clocks.elapsedMs()
        val out = session.exec(Commands.PAUSE_CLOCK, timeoutMs = 10_000)
        val readAt = (before + clocks.elapsedMs()) / 2
        RouterClock.from(Parsers.sections(out.stdout), readAt)?.let { Result.success(it) }
            ?: Result.failure(ClockSilent())
    } catch (e: SshException) {
        Result.failure(e)
    }

    /**
     * System › Time's read: the clock held against this phone's, then the zone, NTP and the pause
     * rules ([Commands.TIME_STATE]). Anything else that shows the router's clock and NTP (bedtime
     * schedules) reads it the same way.
     *
     * The clock is its own command, [Commands.ROUTER_DATE], timed on its own: its answer is
     * pinned to the middle of the round trip, and a whole read's round trip — several commands —
     * is seconds of doubt where one `date` is a few tens of milliseconds.
     */
    suspend fun read(session: RouterSession, clocks: Clocks = DeviceClocks): Result<RouterTime> = try {
        val elapsedBefore = clocks.elapsedMs()
        val before = clocks.wallMs()
        val date = session.exec(Commands.ROUTER_DATE, timeoutMs = 10_000)
        val after = clocks.wallMs()
        val readAt = (elapsedBefore + clocks.elapsedMs()) / 2
        val out = session.exec(Commands.TIME_STATE, timeoutMs = 15_000)
        parse(Parsers.sections(out.stdout) + ("date" to date.stdout), readAt, before, after)?.let { Result.success(it) }
            ?: Result.failure(ClockSilent())
    } catch (e: SshException) {
        Result.failure(e)
    }

    /**
     * [read] without the round trip. The router's `date` ran somewhere between [phoneBeforeMs]
     * and [phoneAfterMs], and printed a whole second that its clock was somewhere inside; the
     * middle of both is the estimate, and half of each is how far out it can be.
     */
    fun parse(sections: Map<String, String>, readAtMs: Long, phoneBeforeMs: Long, phoneAfterMs: Long): RouterTime? {
        val clock = RouterClock.from(sections, readAtMs) ?: return null
        val skew = clock.epochSec?.let { it * 1000 + 500 - (phoneBeforeMs + phoneAfterMs) / 2 }
        val firewall = sections["firewall"].orEmpty()
        return RouterTime(
            clock = clock,
            zone = Parsers.zoneSettings(sections),
            ntp = Parsers.ntpState(sections),
            // Only the app's own sections: another rule can carry a MAC and an end too.
            pauses = Parsers.pauses(firewall.lines().filter { it.startsWith("firewall.${Commands.PAUSE_PREFIX}") }.joinToString("\n")),
            timedRules = Parsers.timedRules(firewall),
            livePauseEnds = Parsers.livePauseEnds(sections["fwlive"].orEmpty()),
            firewallLoadedAt = sections["fwstamp"]?.trim()?.toLongOrNull(),
            skewMs = skew,
            skewErrorMs = 500 + (phoneAfterMs - phoneBeforeMs).coerceAtLeast(0) / 2,
        )
    }

    /** [zone]'s UTC offset at [epochSec], by this phone's tz database; null for a zone it does not know. */
    fun offsetAt(zone: String, epochSec: Long): Int? =
        runCatching { ZoneId.of(zone).rules.getOffset(Instant.ofEpochSecond(epochSec)).totalSeconds }.getOrNull()

    /**
     * The router's zone against this phone's. Decided on what the clocks follow — the router's
     * effective POSIX string and its offset now — not on the zone names: `Asia/Calcutta` and
     * `Asia/Kolkata` are one zone, and a zonename that says Kolkata over a `GMT0` string is UTC.
     */
    fun mismatch(time: RouterTime, phone: ZoneId, nowEpochSec: Long): ZoneMismatch {
        val routerOffset = time.offsetSec
        val phoneOffset = phone.rules.getOffset(Instant.ofEpochSecond(nowEpochSec)).totalSeconds
        if (routerOffset != null && routerOffset != phoneOffset) return ZoneMismatch.OFFSET
        val phonePosix = TimeZones.posix(phone.id) ?: return ZoneMismatch.NONE
        return if (TimeZones.sameRules(time.zone.effective, phonePosix)) ZoneMismatch.NONE else ZoneMismatch.RULES
    }
}

/**
 * How a pause's end is carried from the router's old zone into its new one, so the pause keeps
 * ending at the same instant. A pause's `stop_date` is router-local wall time: left as it was,
 * a zone change would move its end by the change in offset, and the Clients screen, which reads
 * it against the router's local clock, would delete the pause early or keep it late.
 */
sealed interface ZoneShift {

    /** What the screen says was used. */
    val label: UiText

    /** [end] read in the old zone → the same instant, read in the new one. */
    fun carry(end: LocalDateTime): LocalDateTime

    /**
     * With the tz database for both zones: right across a daylight-saving change between now
     * and the end. An end inside a skipped hour is read as the moment after the gap, one in a
     * repeated hour as its first pass — java.time's reading of a wall time that is not one instant.
     */
    data class ByZone(val from: ZoneId, val to: ZoneId) : ZoneShift {
        override val label: UiText get() = UiText.res(R.string.time_shift_by_zone, from.id, to.id)
        override fun carry(end: LocalDateTime): LocalDateTime =
            ZonedDateTime.ofLocal(end, from, null).withZoneSameInstant(to).toLocalDateTime()
    }

    /**
     * With the offsets in force now: the router's own `date +%z` and the dry run's. Right unless
     * a daylight-saving change in either zone falls before the end — used only when the tz
     * database cannot say what the router's clock follows.
     */
    data class ByOffset(val fromSec: Int, val toSec: Int, val source: OffsetSource) : ZoneShift {
        override val label: UiText
            get() = UiText.res(
                R.string.time_shift_by_offset, TimeZones.numericOffset(fromSec), TimeZones.numericOffset(toSec), UiText.res(source.label),
            )
        override fun carry(end: LocalDateTime): LocalDateTime =
            LocalDateTime.ofEpochSecond(end.toEpochSecond(ZoneOffset.ofTotalSeconds(fromSec)), 0, ZoneOffset.ofTotalSeconds(toSec))
    }
}

/** Where [ZoneShift.ByOffset] took the new zone's offset from. */
enum class OffsetSource(@param:androidx.annotation.StringRes val label: Int) {
    DRY_RUN(R.string.time_source_dry_run),
    PHONE(R.string.time_source_phone),
}

/** One pause's end as uci holds it, and as the zone change rewrites it (both `YYYY-MM-DDTHH:MM:SS`). */
data class PauseRewrite(val mac: String, val from: String, val to: String) {
    val section: String get() = Commands.pauseSection(mac)

    /** How nft prints the new end back, once the firewall has loaded it in the new zone. */
    val liveEnd: String get() = to.replace('T', ' ')
}

/** Durations the way the time screen says them. */
object TimeText {

    /** 41 → `41 s`, 192 → `3 min 12 s`, 19800 → `5 h 30 min`, 190800 → `2 d 5 h`. Signs are dropped. */
    fun span(sec: Long): UiText {
        val s = abs(sec)
        val d = (s / 86_400).toInt()
        val h = (s % 86_400 / 3600).toInt()
        val m = (s % 3600 / 60).toInt()
        val rest = (s % 60).toInt()
        return when {
            d > 0 -> if (h > 0) UiText.plural(R.plurals.time_span_d_h, h, d, h) else UiText.plural(R.plurals.time_span_d, d)
            h > 0 -> if (m > 0) UiText.plural(R.plurals.time_span_h_min, m, h, m) else UiText.plural(R.plurals.time_span_h, h)
            m > 0 -> if (rest > 0) UiText.plural(R.plurals.time_span_min_s, rest, m, rest) else UiText.plural(R.plurals.time_span_min, m)
            else -> UiText.plural(R.plurals.time_span_s, rest)
        }
    }

    private val DAY = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH)

    /** `22:00` on [reference]'s date, `05:00 Thu 3 Dec` on another. */
    fun clockOn(t: LocalDateTime, reference: LocalDateTime): String =
        Pause.clock(t) + if (t.toLocalDate() == reference.toLocalDate()) "" else " " + t.format(DAY)

    private val NUMBERED = Regex("""^(\d+)\.(.+)$""")

    /**
     * A server list in one line: `0–3.openwrt.pool.ntp.org` for a numbered pool run, the name
     * for one, the first and a count for anything else.
     */
    fun servers(list: List<String>): UiText {
        if (list.isEmpty()) return UiText.res(R.string.time_no_servers)
        if (list.size == 1) return UiText.verbatim(list.single())
        val numbered = list.map { NUMBERED.matchEntire(it) }
        // Digits past what an Int holds are no pool run, just a name that starts with them.
        val numbers = numbered.mapNotNull { it?.groupValues?.get(1)?.toIntOrNull() }
        if (numbers.size == list.size) {
            val suffix = numbered.map { it!!.groupValues[2] }.distinct().singleOrNull()
            if (suffix != null && numbers == (numbers.first()..numbers.first() + list.size - 1).toList()) {
                return UiText.verbatim("${numbers.first()}–${numbers.last()}.$suffix")
            }
        }
        return UiText.plural(R.plurals.time_servers_more, list.size - 1, list.first(), list.size - 1)
    }
}
