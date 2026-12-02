package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Parsers
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** How long a pause runs, as the pause sheet offers it. */
sealed interface PauseChoice {
    /** A length from now. */
    data class For(val minutes: Long) : PauseChoice

    /** The next time the router's clock reads [time]: later today, or tomorrow. */
    data class Until(val time: LocalTime) : PauseChoice
}

/** A pause the router holds for one client: its end as written, and what is left of it. */
data class PauseState(val until: String, val leftSec: Long)

/**
 * The router's clock as a read found it, carried forward on this phone's monotonic clock: the
 * pause sheet's, and System › Time's ([RouterTimes]).
 */
data class RouterClock(
    val now: LocalDateTime,
    /** `SystemClock.elapsedRealtime()` when [now] was read. */
    val readAtMs: Long,
    /** `date +%z`, e.g. `+0530`. */
    val offset: String,
    /** `system.@system[0].zonename`, when the router has one. */
    val zone: String?,
    /** fw4 is what can end a rule at a set time; fw3 routers get no pause. */
    val fw4: Boolean,
    /** The router's epoch at the read, to hold its clock against this phone's; null when not read. */
    val epochSec: Long? = null,
    /** `date +%Z`: `IST`, `GMT`. */
    val abbreviation: String? = null,
) {
    /** The router's time at [elapsedMs]: what it read plus the time since, never the phone's wall clock. */
    fun at(elapsedMs: Long): LocalDateTime = now.plusNanos((elapsedMs - readAtMs).coerceAtLeast(0) * 1_000_000)

    /** "Asia/Kolkata", or the UTC offset when the router names no zone. */
    val zoneLabel: String
        get() = zone?.takeIf { it.isNotBlank() }
            ?: offset.takeIf { it.length == 5 }?.let { "UTC${it.substring(0, 3)}:${it.substring(3)}" }
            ?: "router time"

    companion object {
        /**
         * A read that starts with the router's [Commands.ROUTER_DATE] and zone ([Commands.PAUSE_CLOCK],
         * [Commands.TIME_STATE]) → the clock; null when `date` did not answer as it should.
         */
        fun from(sections: Map<String, String>, readAtMs: Long): RouterClock? {
            val date = Parsers.routerDate(sections["date"].orEmpty()) ?: return null
            val now = Pause.parse(date.local) ?: return null
            return RouterClock(
                now = now,
                readAtMs = readAtMs,
                offset = date.offset,
                zone = sections["zone"]?.trim()?.ifEmpty { null },
                fw4 = sections["fw4"].orEmpty().isNotBlank(),
                epochSec = date.epochSec,
                abbreviation = date.abbreviation.ifEmpty { null },
            )
        }
    }
}

object Pause {

    /** "Until the morning" in the sheet: 07:00, school and work days alike. */
    val MORNING: LocalTime = LocalTime.of(7, 0)

    /** The longest a typed length may run, so a slip of the keyboard cannot cut a device off for a year. */
    const val MAX_MINUTES = 7L * 24 * 60

    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    private val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM")

    /**
     * The router-local time the pause ends at. A length ends on a whole minute, rounded up,
     * so the command the sheet shows changes once a minute rather than every second, and a
     * pause never runs shorter than it says.
     */
    fun stopFor(choice: PauseChoice, now: LocalDateTime): LocalDateTime = when (choice) {
        is PauseChoice.For -> {
            val end = now.plusMinutes(choice.minutes)
            val whole = end.truncatedTo(ChronoUnit.MINUTES)
            if (whole == end) end else whole.plusMinutes(1)
        }
        is PauseChoice.Until -> {
            val today = now.toLocalDate().atTime(choice.time)
            if (today.isAfter(now)) today else today.plusDays(1)
        }
    }

    /** fw4's `stop_date` form: `2026-12-02T21:40:00`. */
    fun stamp(t: LocalDateTime): String = t.truncatedTo(ChronoUnit.SECONDS).format(STAMP)

    /** Reads a `stop_date` or the router's `date` back; anything else is null. */
    fun parse(text: String): LocalDateTime? =
        runCatching { LocalDateTime.parse(text.trim(), STAMP) }.getOrNull()

    /** Seconds from the router's [now] to [stop], both router-local; null if either is unreadable. */
    fun secondsLeft(stop: String, now: String): Long? {
        val end = parse(stop) ?: return null
        val at = parse(now) ?: return null
        return ChronoUnit.SECONDS.between(at, end)
    }

    /** "52 min left", "9 h 20 min left". Whole minutes, rounded down, the way a countdown reads. */
    fun leftLabel(sec: Long): String {
        if (sec < 60) return "<1 min left"
        val min = sec / 60
        if (min < 60) return "$min min left"
        val h = min / 60
        val m = min % 60
        return if (m == 0L) "$h h left" else "$h h $m min left"
    }

    /** "21:40". */
    fun clock(t: LocalDateTime): String = t.format(HM)

    /** "21:40 today", "07:00 tomorrow", or "07:00 Fri 4 Dec" further out. */
    fun whenLabel(stop: LocalDateTime, now: LocalDateTime): String {
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), stop.toLocalDate())
        return when (days) {
            0L -> "${clock(stop)} today"
            1L -> "${clock(stop)} tomorrow"
            else -> "${clock(stop)} ${stop.format(DAY)}"
        }
    }

    /**
     * The sheet's custom field: `21:30` is that time next, `45` is 45 minutes. Null for
     * anything else, a time that is not on the clock, or a length of nothing.
     */
    fun parseCustom(text: String): PauseChoice? {
        val t = text.trim()
        Regex("""^(\d{1,2})[:.](\d{2})$""").matchEntire(t)?.let { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            if (h > 23 || min > 59) return null
            return PauseChoice.Until(LocalTime.of(h, min))
        }
        val minutes = t.removeSuffix("min").removeSuffix("m").trim().toLongOrNull() ?: return null
        return if (minutes in 1..MAX_MINUTES) PauseChoice.For(minutes) else null
    }

    /** What the sheet's button says. */
    fun buttonLabel(choice: PauseChoice, stop: LocalDateTime): String = when (choice) {
        is PauseChoice.For -> when {
            choice.minutes == 60L -> "Pause for 1 hour"
            choice.minutes % 60 == 0L -> "Pause for ${choice.minutes / 60} hours"
            else -> "Pause for ${choice.minutes} min"
        }
        is PauseChoice.Until -> "Pause until ${clock(stop)}"
    }
}
