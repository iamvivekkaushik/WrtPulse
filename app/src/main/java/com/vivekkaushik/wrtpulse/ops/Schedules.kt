package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

// Bedtime schedules: weekly windows in which one client has no internet, written as fw4 rules
// of the pause rule's shape (any zone towards wan, the client's MAC, REJECT).
//
// What this follows — firewall4 on openwrt-25.12 (b6e5157), nftables 1.1.6 and Linux's
// net/netfilter/nft_meta.c:
// - fw4's rule.uc renders `start_time` and `stop_time` together as one range, `meta hour
//   "21:00:00"-"23:59:59"`, and either one alone as a one-sided compare (`meta hour >= …`,
//   `meta hour <= …`). `weekdays` is `meta day { "Monday", … }`, the names matched by prefix.
// - nft turns each local hour into UTC as the ruleset loads, and the kernel compares the UTC
//   second of the day. A range that crosses UTC midnight once converted is loaded as its inverse
//   (`range !=`), so a range keeps its local meaning in any zone. A one-sided compare does not:
//   loaded in +05:30, `>= 21:00` became `>= 15:30` UTC, which also holds until 05:29 the next
//   morning, and `<= 07:00` only from 05:30. So every rule here sets both ends.
//   The inverse leaves out the range's own two end seconds. Between the halves of a window
//   past midnight that is a one-second seam: east of UTC at 00:00:00, where a morning half
//   starts that crosses UTC midnight once converted, and west of UTC at 23:59:59, where such
//   an evening half ends (in New York in winter, `"17:00:00"-"23:59:59"` loads as
//   `range != 04:59:59 22:00:00`). A connection opened in that second is let through, and
//   stays. Left open: one second each.
// - The kernel reads `meta day` in sys_tz, which /etc/init.d/system sets from the router's zone
//   (`hwclock -u --systz`): the weekday is the router's local day, the day the packet arrives.
//   A window past midnight is therefore two rules — its evening on its own days, to 23:59:59,
//   and its morning from 00:00 on the days after.

/** One bedtime window as the editor holds it. */
data class SchedWindow(
    /** Its number among the client's windows: its rules are `wrtpulse_sched_<mac>_<n>a` and `…b`. */
    val n: Int,
    val label: String,
    /** The days it starts on, as fw4 spells them: `Mon` … `Sun`. */
    val days: Set<String>,
    /** `HH:MM`, on the router's clock. */
    val from: String,
    /** `HH:MM`; at or before [from] is the next morning, and `00:00` is midnight. */
    val to: String,
    /** Off keeps the rules on the router with `enabled '0'`, so the router remembers the window. */
    val enabled: Boolean = true,
)

/** One `config rule` a window is written as. */
data class SchedRule(
    val section: String,
    /** `a`: the window, or its evening when it runs past midnight. `b`: the morning after. */
    val part: Char,
    /** fw4's day names, in the order they are written. */
    val days: List<String>,
    /** `start_time` and `stop_time` as written: `21:00`, `23:59:59`. */
    val start: String,
    val stop: String,
)

/** A rule as uci holds it: what decides, with the router's clock, whether a device is out now. */
data class RouterSchedRule(
    val section: String,
    val n: Int,
    val part: Char,
    val days: Set<String>,
    /** As written; empty when the option is not set. */
    val start: String,
    val stop: String,
    val enabled: Boolean,
)

/** One client's schedule as uci holds it. */
data class ClientSchedule(
    val mac: String,
    val windows: List<SchedWindow>,
    val rules: List<RouterSchedRule>,
)

/** One schedule rule in the live ruleset, as `nft list table inet fw4` prints it. */
data class LiveSchedRule(
    /** `wrtpulse-sched-<mac>-<n><part>`, from the rule's comment. */
    val token: String,
    val mac: String,
    /** `ether saddr`; null when the line has none. */
    val saddr: String?,
    /** `meta hour`'s two ends in seconds of the day; null when the line has no range. */
    val fromSec: Int?,
    val toSec: Int?,
    /** `meta day`'s days, three-letter; null when the line has none. */
    val days: Set<String>?,
)

/** Where the router's clock stands among one client's windows. */
data class ScheduleState(
    val windows: List<SchedWindow>,
    /** The router's local time at the read; null when its clock did not answer. */
    val now: LocalDateTime? = null,
    /** In a window now: when the device is back on, at the end of the run of windows it is in. */
    val until: LocalDateTime? = null,
    /** The next start after now, outside the run it is in. */
    val next: LocalDateTime? = null,
    /** The window in effect, else the next to start, else the first. */
    val focus: SchedWindow? = null,
) {
    val active: Boolean get() = until != null
}

/** One stretch of time a rule holds the device out, router-local: `[start, end)`. */
private data class Span(val start: LocalDateTime, val end: LocalDateTime, val n: Int)

object Schedules {

    /** Section names: `wrtpulse_sched_` + the MAC without colons + `_` + the window + the part. */
    const val PREFIX = "wrtpulse_sched_"

    /** Rule names start with this, which is also what the live ruleset's comments carry. */
    const val NAME_PREFIX = "wrtpulse-sched-"

    /** fw4's day names, Monday first. */
    val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    private val FULL = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    /** The day buttons' and summaries' names for [DAYS]. */
    private val TWO = listOf(
        R.string.schedule_day_mo, R.string.schedule_day_tu, R.string.schedule_day_we, R.string.schedule_day_th,
        R.string.schedule_day_fr, R.string.schedule_day_sa, R.string.schedule_day_su,
    )

    /** A day before a time a day or more ahead, "Fri 21:00", for [DAYS]. */
    private val THREE = listOf(
        R.string.schedule_day_mon, R.string.schedule_day_tue, R.string.schedule_day_wed, R.string.schedule_day_thu,
        R.string.schedule_day_fri, R.string.schedule_day_sat, R.string.schedule_day_sun,
    )

    /** The evening half ends on the last second of the day. */
    const val EVENING_END = "23:59:59"
    const val MIDNIGHT = "00:00"

    /**
     * A label goes into the rule's name, which fw4 makes the nft comment (`!fw4: ` + name, at most
     * 128 bytes): the name's own prefix takes up to 38, so the label keeps to 32 plain characters.
     * No quotes, backslash or newline, which the batch and the comment would have to escape.
     */
    const val LABEL_MAX = 32

    /** More windows than this is a mistake, not a schedule. */
    const val MAX_WINDOWS = 9

    private val SECTION = Regex("""^wrtpulse_sched_([0-9a-f]{12})_([0-9]{1,3})([ab])$""")
    private val MAC = Regex("""^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$""")

    fun mac12(mac: String): String = mac.lowercase().replace(":", "")

    /** `aa5c1e88042b` → `aa:5c:1e:88:04:2b`. */
    fun macOf12(mac12: String): String = mac12.chunked(2).joinToString(":")

    fun section(mac: String, n: Int, part: Char): String = "$PREFIX${mac12(mac)}_$n$part"

    /** (MAC, window, part) of a schedule section name; null for any other section. */
    fun parseSection(section: String): Triple<String, Int, Char>? {
        val m = SECTION.matchEntire(section) ?: return null
        return Triple(macOf12(m.groupValues[1]), m.groupValues[2].toInt(), m.groupValues[3][0])
    }

    /** What the rule's name starts with, and its nft comment: `wrtpulse-sched-aa:5c:1e:88:04:2b-1a`. */
    fun token(mac: String, n: Int, part: Char): String = "$NAME_PREFIX${mac.lowercase()}-$n$part"

    fun ruleName(mac: String, n: Int, part: Char, label: String): String =
        (token(mac, n, part) + " " + label).trimEnd()

    /** A label as it may be written: the characters it may hold, single spaces, at most [LABEL_MAX]. */
    fun cleanLabel(raw: String): String = raw
        .filter { it.isLetterOrDigit() && it.code < 128 || it in " -_.,:+&()/" }
        .replace(Regex(" +"), " ")
        .trim()
        .take(LABEL_MAX)
        .trim()

    /** `7:5` is not a time; `7:05` is `07:05`. Null for anything that is not one. */
    fun hhmm(text: String): String? {
        val m = Regex("""^(\d{1,2}):(\d{2})$""").matchEntire(text.trim()) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        return if (h in 0..23 && min in 0..59) clock(h, min) else null
    }

    /**
     * `HH:MM` in ASCII digits whatever the phone's language: these strings are compared, parsed
     * and written to uci, where fw4 takes `[0-9]` only. A format without a locale writes 21:00
     * as `۲۱:۰۰` on a phone set to Persian.
     */
    private fun clock(h: Int, min: Int): String = "%02d:%02d".format(Locale.ROOT, h, min)

    /**
     * A time as typed into the editor's field, where a phone's number pad may have no colon:
     * `21:00`, `21.00`, `2100`, `930` (09:30) or an hour alone, `7` → `07:00`. Null otherwise.
     */
    fun typedTime(text: String): String? {
        val t = text.trim()
        Regex("""^(\d{1,2})[:.](\d{2})$""").matchEntire(t)?.let { return hhmm("${it.groupValues[1]}:${it.groupValues[2]}") }
        Regex("""^(\d{3,4})$""").matchEntire(t)?.let { return hhmm("${t.dropLast(2)}:${t.takeLast(2)}") }
        Regex("""^(\d{1,2})$""").matchEntire(t)?.let { return hhmm("$t:00") }
        return null
    }

    private fun minutes(hhmm: String): Int? = Parsers.clockMinutes(hhmm)

    /**
     * A time → seconds of the day, read as fw4's `parse_time` reads `start_time` and `stop_time`:
     * an hour alone or with one- or two-digit minutes and seconds, so `21` is 21:00 and `7:5`
     * is 07:05. Null for anything fw4 would refuse.
     */
    fun seconds(text: String): Int? {
        val m = Regex("""^([0-9]{1,2})(?::([0-9]{1,2})(?::([0-9]{1,2}))?)?$""").matchEntire(text.trim()) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        val s = m.groupValues[3].ifEmpty { "0" }.toInt()
        return if (h in 0..23 && min in 0..59 && s in 0..59) h * 3600 + min * 60 + s else null
    }

    // ---- days ----

    /** A day as fw4 reads it — a prefix of its English name, any case — in its three-letter form. */
    fun day(text: String): String? {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return null
        val i = FULL.indexOfFirst { it.lowercase().startsWith(t) }
        return if (i >= 0) DAYS[i] else null
    }

    fun shift(days: Set<String>, by: Int): Set<String> =
        days.mapNotNull { DAYS.indexOf(it).takeIf { i -> i >= 0 } }.map { DAYS[((it + by) % 7 + 7) % 7] }.toSet()

    /**
     * [days] in week order, starting after the longest run of days left out: `Sun Mon Tue Wed
     * Thu`, `Sat Sun`, `Mon Wed Fri`. A run that crosses the weekend reads as one.
     */
    fun order(days: Set<String>): List<String> {
        val idx = DAYS.indices.filter { DAYS[it] in days }
        if (idx.isEmpty()) return emptyList()
        if (idx.size == 7) return DAYS
        var start = 0
        var longest = -1
        idx.forEachIndexed { i, cur ->
            val prev = idx[(i - 1 + idx.size) % idx.size]
            val gap = ((cur - prev - 1) % 7 + 7) % 7
            if (gap > longest) {
                longest = gap
                start = i
            }
        }
        return (idx.drop(start) + idx.take(start)).map { DAYS[it] }
    }

    /** `Mo–Fr`, `Su–Th`, `Fr Sa`, `Mo We Fr`, `every day`. */
    fun daysLabel(days: Set<String>): UiText {
        val ordered = order(days)
        if (ordered.isEmpty()) return UiText.res(R.string.schedule_days_none)
        if (ordered.size == 7) return UiText.res(R.string.schedule_days_every)
        val idx = ordered.map { DAYS.indexOf(it) }
        val run = idx.zipWithNext().all { (a, b) -> (a + 1) % 7 == b }
        val two = ordered.map { twoLetter(it) }
        return if (run && two.size >= 3) UiText.res(R.string.schedule_days_range, two.first(), two.last())
        else two.reduce { a, b -> UiText.res(R.string.schedule_days_list, a, b) }
    }

    fun twoLetter(day: String): UiText = UiText.res(TWO[DAYS.indexOf(day)])

    /** `Su–Th 21:00–07:00`. */
    fun summary(w: SchedWindow): UiText = UiText.res(R.string.schedule_summary, daysLabel(w.days), w.from, w.to)

    // ---- windows into rules ----

    /** The window runs past midnight, so it is written as an evening and a morning. */
    fun pastMidnight(w: SchedWindow): Boolean {
        val from = minutes(w.from) ?: return false
        val to = minutes(w.to) ?: return false
        return to in 1 until from
    }

    /** The rules [w] is written as: one, or an evening and the morning after on the next days. */
    fun rules(mac: String, w: SchedWindow): List<SchedRule> {
        val from = minutes(w.from) ?: return emptyList()
        val to = minutes(w.to) ?: return emptyList()
        if (from == to || w.days.isEmpty()) return emptyList()
        val a = section(mac, w.n, 'a')
        return when {
            to > from -> listOf(SchedRule(a, 'a', order(w.days), w.from, w.to))
            // Ends at midnight: the evening alone.
            to == 0 -> listOf(SchedRule(a, 'a', order(w.days), w.from, EVENING_END))
            else -> listOf(
                SchedRule(a, 'a', order(w.days), w.from, EVENING_END),
                SchedRule(section(mac, w.n, 'b'), 'b', order(shift(w.days, 1)), MIDNIGHT, w.to),
            )
        }
    }

    /** One rule's options, in the order the batch writes them. */
    fun options(mac: String, w: SchedWindow, r: SchedRule): List<Pair<String, String>> = listOf(
        "name" to ruleName(mac, w.n, r.part, w.label),
        // Any zone: a device on an IoT or guest network never enters from lan.
        "src" to "*",
        "dest" to "wan",
        "src_mac" to mac.lowercase(),
        // All protocols, as a pause: ICMP and the rest are cut too.
        "proto" to "all",
        "target" to "REJECT",
        "weekdays" to r.days.joinToString(" "),
        "start_time" to r.start,
        "stop_time" to r.stop,
        "enabled" to if (w.enabled) "1" else "0",
    )

    /** What the editor prints under a window: the rule options it is written as. */
    fun explain(mac: String, w: SchedWindow): List<String> = rules(mac, w).flatMap { r ->
        listOf("weekdays '${r.days.joinToString(" ")}'", "  start_time '${r.start}' stop_time '${r.stop}'")
    }

    /**
     * What Add puts down, numbered [n]: school nights first, then the weekend, as the design
     * draws them; after that a plain weeknight window to change.
     */
    fun newWindow(n: Int, existing: List<SchedWindow>): SchedWindow = when {
        existing.isEmpty() -> SchedWindow(n, "School nights", setOf("Sun", "Mon", "Tue", "Wed", "Thu"), "21:00", "07:00")
        existing.none { it.label == "Weekend" } -> SchedWindow(n, "Weekend", setOf("Fri", "Sat"), "23:00", "08:00")
        else -> SchedWindow(n, "Window $n", setOf("Mon", "Tue", "Wed", "Thu", "Fri"), "21:00", "07:00")
    }

    // ---- validation ----

    /** Why [w] cannot be staged, or null. */
    fun problem(w: SchedWindow): UiText? {
        if (w.days.isEmpty()) return UiText.res(R.string.schedule_problem_no_day)
        val from = minutes(w.from) ?: return UiText.res(R.string.schedule_problem_from)
        val to = minutes(w.to) ?: return UiText.res(R.string.schedule_problem_to)
        if (from == to) return UiText.res(R.string.schedule_problem_same)
        if (w.days.any { it !in DAYS }) return UiText.res(R.string.schedule_problem_days)
        if (cleanLabel(w.label) != w.label) return UiText.res(R.string.schedule_problem_label, LABEL_MAX)
        return null
    }

    /** A window as a sentence names it: its own label, or "window 3" when it has none. */
    fun title(w: SchedWindow): UiText =
        if (w.label.isEmpty()) UiText.res(R.string.schedule_window_n, w.n) else UiText.verbatim(w.label)

    /** A list inside a sentence, folded through [R.string.common_list_comma]. */
    fun commaList(items: List<UiText>): UiText =
        items.reduceOrNull { a, b -> UiText.res(R.string.common_list_comma, a, b) } ?: UiText.verbatim("")

    /** The minutes of the week each window covers, Monday 00:00 = 0; a window over Sunday night wraps. */
    private fun weekSpans(w: SchedWindow): List<IntRange> {
        val from = minutes(w.from) ?: return emptyList()
        val to = minutes(w.to) ?: return emptyList()
        if (from == to) return emptyList()
        val length = ((to - from) % 1440 + 1440) % 1440
        val week = 7 * 1440
        return w.days.mapNotNull { DAYS.indexOf(it).takeIf { i -> i >= 0 } }.flatMap { d ->
            val start = d * 1440 + from
            val end = start + length
            if (end <= week) listOf(start until end) else listOf(start until week, 0 until end - week)
        }
    }

    /**
     * Which windows each window overlaps, among those that are on: n → the other windows' n.
     * Overlaps are allowed (both rules apply, so the device is out from the earlier start to the
     * later end); the editor says so on the window.
     */
    fun overlaps(windows: List<SchedWindow>): Map<Int, List<Int>> {
        val on = windows.filter { it.enabled && problem(it) == null }
        val spans = on.associate { it.n to weekSpans(it) }
        return on.associate { w ->
            w.n to on.filter { o ->
                o.n != w.n && spans.getValue(w.n).any { a -> spans.getValue(o.n).any { b -> a.first < b.last + 1 && b.first < a.last + 1 } }
            }.map { it.n }
        }.filterValues { it.isNotEmpty() }
    }

    /** `21:00:00` → `21:00`; null for anything that is not a time. */
    fun hm(text: String): String? = seconds(text)?.let { clock(it / 3600, it % 3600 / 60) }

    // ---- the router's clock ----

    /** [windows] as router rules, for a schedule that is only staged. */
    fun routerRules(mac: String, windows: List<SchedWindow>): List<RouterSchedRule> = windows.flatMap { w ->
        rules(mac, w).map { r -> RouterSchedRule(r.section, w.n, r.part, r.days.toSet(), r.start, r.stop, w.enabled) }
    }

    /** One rule's spans of minutes in a day: `[start, end)`, end 1440 at midnight. */
    private fun daySpans(r: RouterSchedRule): List<Pair<Int, Int>> {
        val start = if (r.start.isEmpty()) 0 else seconds(r.start)?.div(60) ?: return emptyList()
        val stop = if (r.stop.isEmpty() || seconds(r.stop) == seconds(EVENING_END)) 1440 else seconds(r.stop)?.div(60) ?: return emptyList()
        return when {
            stop > start -> listOf(start to stop)
            // nft loads a range that wraps as its inverse: the hours after the start and before the stop.
            stop < start -> listOf(start to 1440, 0 to stop)
            else -> emptyList()
        }
    }

    /**
     * Where [now] (router-local) stands among [rules] that are on: in a window until when, and
     * when the next one starts. Windows that touch or overlap are one run, so the end is the run's.
     */
    fun state(windows: List<SchedWindow>, rules: List<RouterSchedRule>, now: LocalDateTime?): ScheduleState {
        if (now == null) return ScheduleState(windows, null, focus = windows.firstOrNull())
        val today = now.toLocalDate()
        val spans = rules.filter { it.enabled }.flatMap { r ->
            (-1L..8L).flatMap { offset ->
                val date = today.plusDays(offset)
                if (DAYS[date.dayOfWeek.value - 1] !in r.days) emptyList()
                else daySpans(r).map { (s, e) ->
                    Span(date.atStartOfDay().plusMinutes(s.toLong()), date.atStartOfDay().plusMinutes(e.toLong()), r.n)
                }
            }
        }.sortedBy { it.start }
        val inNow = spans.filter { !it.start.isAfter(now) && it.end.isAfter(now) }
        var until: LocalDateTime? = null
        if (inNow.isNotEmpty()) {
            var end = inNow.maxOf { it.end }
            var grew = true
            while (grew) {
                grew = false
                spans.forEach { s -> if (!s.start.isAfter(end) && s.end.isAfter(end)) { end = s.end; grew = true } }
            }
            until = end
        }
        val after = until ?: now
        val next = spans.firstOrNull { it.start.isAfter(after) }
        val focusN = inNow.firstOrNull()?.n ?: next?.n
        return ScheduleState(
            windows = windows,
            now = now,
            until = until,
            next = next?.start,
            focus = windows.firstOrNull { it.n == focusN } ?: windows.firstOrNull(),
        )
    }

    private val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /** `Mon 07:00`: the day by name, then the time. */
    private fun dayHm(at: LocalDateTime): UiText =
        UiText.res(R.string.schedule_day_time, UiText.res(THREE[at.dayOfWeek.value - 1]), at.format(HM))

    /** `until 07:00`, or `until Mon 07:00` when the run ends more than a day away. */
    fun untilLabel(until: LocalDateTime, now: LocalDateTime): UiText =
        UiText.res(R.string.schedule_until, if (ChronoUnit.HOURS.between(now, until) < 24) UiText.verbatim(until.format(HM)) else dayHm(until))

    /** `in 19 min`, `in 2 h 5 min`, or `Fri 21:00` a day or more ahead. */
    fun startsIn(next: LocalDateTime, now: LocalDateTime): UiText {
        val min = ChronoUnit.MINUTES.between(now, next).coerceAtLeast(0)
        return when {
            min < 1 -> UiText.res(R.string.schedule_starts_now)
            min < 60 -> UiText.plural(R.plurals.schedule_starts_min, min.toInt())
            min < 24 * 60 -> if (min % 60 == 0L) UiText.plural(R.plurals.schedule_starts_h, (min / 60).toInt())
            else UiText.res(R.string.schedule_starts_h_min, (min / 60).toInt(), (min % 60).toInt())
            else -> dayHm(next)
        }
    }

    /** The Clients row's `sleeps 23:00`: the next window starts later today on the router's clock. */
    fun sleepsLabel(s: ScheduleState): UiText? {
        val now = s.now ?: return null
        val next = s.next ?: return null
        if (s.active || next.toLocalDate() != now.toLocalDate()) return null
        return UiText.res(R.string.schedule_sleeps, next.format(HM))
    }

    /**
     * The editor's tag, `until 07:00`, `next 21:00`, `next Fri 21:00`; null with nothing on.
     * The tag shows it in capitals (`UNTIL 07:00`), uppercased once resolved.
     */
    fun tag(s: ScheduleState): UiText? {
        val now = s.now ?: return null
        s.until?.let { return untilLabel(it, now) }
        val next = s.next ?: return null
        return UiText.res(R.string.schedule_next, if (next.toLocalDate() == now.toLocalDate()) UiText.verbatim(next.format(HM)) else dayHm(next))
    }

    // ---- the live ruleset ----

    /**
     * What Apply must find afterwards, for each client whose schedule it wrote: uci holding each
     * window as staged, and the live ruleset holding each rule of a window that is on — with its
     * MAC, both ends of its hours and its days, since a rule loaded without its time matches would
     * cut the device off at all hours — and no rule of a window that is off or gone. Sentences for
     * the screen; empty when everything is where it was put.
     *
     * Only the windows that differ from [before] (what uci held for the client ahead of the
     * batch) are checked: those are the ones the batch writes, switches or removes. One it leaves
     * alone may have been shaped elsewhere — half switched off or renamed in Firewall › Rules,
     * one rule over midnight — which fw4 loads as written but not as this app writes it.
     */
    fun verify(
        expected: Map<String, List<SchedWindow>>,
        read: Map<String, ClientSchedule>,
        live: Map<String, LiveSchedRule>,
        name: (String) -> String = { it },
        before: Map<String, List<SchedWindow>> = emptyMap(),
    ): List<UiText> = buildList {
        expected.forEach { (mac, all) ->
            val who = name(mac)
            val was = before[mac].orEmpty().associateBy { it.n }
            val wanted = all.associateBy { it.n }
            val changed = (was.keys + wanted.keys).filterTo(mutableSetOf()) { was[it] != wanted[it] }
            val windows = all.filter { it.n in changed }
            val saved = read[mac]?.windows.orEmpty().associateBy { it.n }
            windows.forEach { w ->
                val s = saved[w.n]
                when {
                    s == null -> add(UiText.res(R.string.schedule_verify_no_rule, who, title(w)))
                    s != w -> add(
                        UiText.res(
                            when {
                                s.enabled && w.enabled -> R.string.schedule_verify_holds
                                s.enabled -> R.string.schedule_verify_holds_want_off
                                w.enabled -> R.string.schedule_verify_holds_off
                                else -> R.string.schedule_verify_holds_both_off
                            },
                            who, title(w), summary(s), summary(w),
                        )
                    )
                }
            }
            saved.values.filter { s -> s.n in changed && s.n !in wanted }.forEach { s ->
                add(UiText.res(R.string.schedule_verify_still_held, who, title(s)))
            }
            // Every token checked below: a rule of this client's in the live ruleset that is none
            // of them, from a window the batch changed, belongs to a window Apply took away.
            val checked = mutableSetOf<String>()
            windows.forEach { w ->
                rules(mac, w).forEach { r ->
                    val token = token(mac, w.n, r.part)
                    checked += token
                    val l = live[token]
                    // The rule as the sentence names it: the window, or its morning half.
                    val named = if (r.part == 'b') UiText.res(R.string.schedule_verify_title_morning, who, title(w))
                    else UiText.res(R.string.schedule_verify_title, who, title(w))
                    when {
                        !w.enabled -> if (l != null) add(UiText.res(R.string.schedule_verify_off_loaded, named))
                        l == null -> add(UiText.res(R.string.schedule_verify_not_loaded, named, token))
                        l.fromSec == null || l.toSec == null || l.days == null ->
                            add(UiText.res(R.string.schedule_verify_no_time, named))
                        l.fromSec != seconds(r.start) || l.toSec != seconds(r.stop) ->
                            add(UiText.res(R.string.schedule_verify_hours, named, "${hms(l.fromSec)}–${hms(l.toSec)}", "${r.start}–${r.stop}"))
                        // fw4's own day names (Mon, Tue), as uci and nft spell them.
                        l.days != r.days.toSet() ->
                            add(UiText.res(R.string.schedule_verify_days, named, order(l.days).joinToString(" "), r.days.joinToString(" ")))
                        l.saddr != mac -> add(UiText.res(R.string.schedule_verify_no_mac, named))
                    }
                }
            }
            live.values.filter { it.mac == mac && it.token !in checked && windowOf(it.token) in changed }.forEach { l ->
                add(UiText.res(R.string.schedule_verify_leftover, who, l.token))
            }
        }
    }

    /** The window a rule's token names: `wrtpulse-sched-<mac>-12b` → 12, or 0 for none. */
    private fun windowOf(token: String): Int = token.substringAfterLast('-').dropLast(1).toIntOrNull() ?: 0

    /**
     * What the editor says after an Apply that read back clean, from what uci now holds for each
     * client the batch wrote ([held]; null for none). A window counts as loaded while any of its
     * rules is on, so one with a half switched off in Firewall › Rules is still named.
     */
    fun appliedLines(
        held: Map<String, ClientSchedule?>,
        dropped: List<String>,
        name: (String) -> String = { it },
    ): List<UiText> = buildList {
        held.entries.sortedBy { it.key }.forEach { (mac, schedule) ->
            val who = name(mac)
            val windows = schedule?.windows.orEmpty()
            val loaded = schedule?.rules.orEmpty().count { it.enabled }
            val on = windows.filter { w -> schedule?.rules.orEmpty().any { it.n == w.n && it.enabled } }
            val off = windows - on.toSet()
            add(
                when {
                    windows.isEmpty() -> UiText.res(R.string.schedule_applied_none, who)
                    on.isEmpty() -> UiText.res(R.string.schedule_applied_all_off, who)
                    else -> UiText.plural(R.plurals.schedule_applied_loaded, loaded, loaded, who, commaList(on.map(::title)))
                }
            )
            if (on.isNotEmpty() && off.isNotEmpty()) {
                add(UiText.res(R.string.schedule_applied_off_kept, commaList(off.map(::title))))
            }
            if (mac in dropped) add(UiText.res(R.string.schedule_applied_dropped, who))
        }
    }

    /** Seconds of the day as nft prints them: `21:00`, `23:59:59`. */
    private fun hms(sec: Int): String =
        if (sec % 60 == 0) clock(sec / 3600, sec % 3600 / 60)
        else "%02d:%02d:%02d".format(Locale.ROOT, sec / 3600, sec % 3600 / 60, sec % 60)
}
