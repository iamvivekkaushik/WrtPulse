package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

// System › Schedules: jobs the app writes to root's crontab — a reboot at a time, and a Wi-Fi
// network or radio off and on again — and every other line in the file, read-only.
//
// What this follows — busybox 1.36's crond (miscutils/crond.c) as OpenWrt ships it, and
// /etc/init.d/cron from OpenWrt's busybox package:
// - Each line is five fields and a command; the command goes to `/bin/sh -c` as written, so a
//   trailing `# wrtpulse:<id>` is a shell comment and changes nothing. A line that starts with
//   `#` is skipped, which is how a job is switched off without losing it. busybox does not
//   treat `%` specially, but nothing here writes one.
// - Day of week is 0–7, Sunday 0 or 7; lists and ranges work.
// - crond re-reads a crontab when `crontab` leaves a cron.update file, when the directory's
//   mtime changes, or at its hourly rescan. An append with `>>` changes none of those, so every
//   write ends in a restart, which reads the file at once. OpenWrt's init script starts no
//   daemon while /etc/crontabs holds no file at all, and exits 0 anyway (ServiceStore's note),
//   so the re-read goes by `pidof`. Once the file is there, crond runs even with no jobs in it.
// - A router without a battery clock starts each boot at the newest file time under /etc
//   (sysfixtime). A reboot job that reboots inside its own minute comes back to a clock still
//   in that minute and runs again. OpenWrt's cron page gives the fix used here: wait past the
//   minute, touch a file in /etc so the clock restored at boot is past it, then reboot.

/** What a job does. */
enum class CronAction { REBOOT, WIFI_OFF }

/** One crontab line as the file has it. */
data class CronLine(
    /** As the file has it, without the newline. */
    val raw: String,
    /** The five fields and the command; null for a comment, a blank line, or an env line. */
    val minute: String? = null,
    val hour: String? = null,
    val dom: String? = null,
    val month: String? = null,
    val dow: String? = null,
    val command: String? = null,
    /** `<id>` of a trailing `# wrtpulse:<id>`; null on a line the app did not write. */
    val tag: String? = null,
    /** An app line kept with a leading `#`: switched off. */
    val commented: Boolean = false,
    /** Not a comment, blank or env line, and not five fields and a command (`@reboot …`): shown as it is. */
    val unparsed: Boolean = false,
)

/** A Wi-Fi network or radio a job can switch, from `/etc/config/wireless`. Keys are never read. */
data class CronWifiTarget(
    /** The uci section; only named ones are offered, as `@wifi-iface[1]` moves when one is added. */
    val section: String,
    /** `wifi-iface` or `wifi-device`. */
    val type: String,
    /** The SSID for a network, the band (or the section, with no band) for a radio: what sorts and pairs targets. */
    val label: String,
    /** `disabled '1'` in uci now. */
    val disabled: Boolean,
    /** A network's radio (`device`); empty for a radio. */
    val device: String = "",
    /** A network's mode: `ap`, `sta`, `mesh`. */
    val mode: String = "",
) {
    val isRadio: Boolean get() = type == "wifi-device"

    /** As sentences name it: the SSID, or "radio 5g". */
    val display: UiText get() = if (isRadio) UiText.res(R.string.cron_target_radio, label) else UiText.verbatim(label)
}

/** One of the app's jobs: one line for a reboot, two (off and on) for a Wi-Fi window. */
data class CronJob(
    /** The base id: `s3`; the lines are `s3`, or `s3-off` and `s3-on`. */
    val id: String,
    val action: CronAction,
    /** The wireless section a Wi-Fi job switches; null for a reboot. */
    val target: String?,
    /** fw4-style day names the job runs (for Wi-Fi: goes off) on. */
    val days: Set<String>,
    /** `HH:MM`: the reboot, or the Wi-Fi off. */
    val at: String,
    /** `HH:MM` the Wi-Fi comes back on; null for a reboot. */
    val until: String?,
    val enabled: Boolean,
    val lines: List<CronLine>,
)

/** A line the app shows but never changes. */
data class CronOther(val line: CronLine, val note: UiText, val mine: Boolean)

/** What the read found. */
data class CronState(
    /** /etc/crontabs/root as it is, line by line; empty when the file is not there. */
    val lines: List<String>,
    val fileExists: Boolean,
    /** /etc/init.d/cron is there. */
    val initPresent: Boolean,
    /** Enabled at boot. */
    val enabled: Boolean,
    /** A crond process runs. */
    val running: Boolean,
    /** The router's local time at the read, from `date`. */
    val routerNow: LocalDateTime?,
    /** `system.@system[0].zonename`. */
    val zonename: String?,
    val jobs: List<CronJob>,
    val others: List<CronOther>,
    val targets: List<CronWifiTarget>,
) {
    /** Lines with a job on them, the app's included. */
    val jobLines: Int get() = lines.count { Cron.parseLine(it).let { l -> l.command != null || l.unparsed } }
}

/** The add form. */
data class CronDraft(
    val action: CronAction = CronAction.REBOOT,
    val target: String? = null,
    val days: Set<String> = Schedules.DAYS.toSet(),
    val from: String = "04:00",
    val to: String = "06:00",
)

/** What a job's line does when it runs. */
enum class CronMove { REBOOT, OFF, ON }

/** The next time a job does something. */
data class CronNext(val at: LocalDateTime, val what: CronMove)

object Cron {

    const val CRONTAB = "/etc/crontabs/root"
    const val INIT = "/etc/init.d/cron"

    /** The start of the tag; what follows is the id. */
    const val TAG = "# wrtpulse:"

    /** busybox's own way of rebooting from cron on a router with no battery clock (see the top of this file). */
    const val REBOOT_COMMAND = "sleep 70 && touch /etc/banner && reboot"

    /** Ids the app writes: `s` and a number, then `-off` or `-on` for a Wi-Fi window's two lines. */
    private val ID = Regex("""^s[0-9]{1,4}(?:-(?:off|on))?$""")

    /** A uci section the app will put in a line that root's shell runs later. */
    private val SECTION = Regex("""^[A-Za-z0-9_]{1,64}$""")

    private val TIME = Regex("""^([01][0-9]|2[0-3]):([0-5][0-9])$""")

    /** Five fields, the command, and the tag at the very end. */
    private val LINE = Regex("""^\s*(\S+)\s+(\S+)\s+(\S+)\s+(\S+)\s+(\S+)\s+(.*\S)\s*$""")
    private val TAGGED = Regex("""^(.*\S)\s+# wrtpulse:([a-z0-9-]+)$""")
    private val ENV = Regex("""^\s*[A-Za-z_][A-Za-z0-9_]*\s*=""")
    private val WIFI = Regex("""^uci set wireless\.([A-Za-z0-9_]{1,64})\.disabled=([01]) && uci commit wireless && wifi reload$""")

    /** fw4 day name → cron's number; Sunday is 0. */
    private fun cronDay(day: String): Int = (Schedules.DAYS.indexOf(day) + 1) % 7

    private fun dayOfCron(n: Int): String = Schedules.DAYS[(n + 6) % 7]

    fun validId(id: String): Boolean = ID.matches(id)

    fun validSection(section: String): Boolean = SECTION.matches(section)

    fun validTime(t: String): Boolean = TIME.matches(t)

    // ---- reading ----

    /** One line of the file. */
    fun parseLine(raw: String): CronLine {
        val text = raw.trimEnd('\r')
        val trimmed = text.trim()
        if (trimmed.isEmpty() || ENV.containsMatchIn(trimmed)) return CronLine(raw)
        val commented = trimmed.startsWith("#")
        if (commented) {
            // A switched-off app line keeps its tag; any other comment is just a comment.
            val body = trimmed.removePrefix("#").trim()
            val t = TAGGED.matchEntire(body) ?: return CronLine(raw)
            if (!validId(t.groupValues[2])) return CronLine(raw)
            val m = LINE.matchEntire(t.groupValues[1]) ?: return CronLine(raw)
            val g = m.groupValues
            return CronLine(raw, g[1], g[2], g[3], g[4], g[5], g[6], t.groupValues[2], commented = true)
        }
        val tagged = TAGGED.matchEntire(trimmed)?.takeIf { validId(it.groupValues[2]) }
        val m = LINE.matchEntire(tagged?.groupValues?.get(1) ?: trimmed) ?: return CronLine(raw, unparsed = true)
        val g = m.groupValues
        return CronLine(raw, g[1], g[2], g[3], g[4], g[5], g[6], tagged?.groupValues?.get(2))
    }

    /** `0,6` / `*` / `1-5` → day names; null when it isn't a day list the app reads. */
    fun daysOf(dow: String): Set<String>? {
        if (dow == "*") return Schedules.DAYS.toSet()
        val out = mutableSetOf<String>()
        for (part in dow.split(',')) {
            val range = Regex("""^([0-7])(?:-([0-7]))?$""").matchEntire(part) ?: return null
            val a = range.groupValues[1].toInt()
            val b = range.groupValues[2].ifEmpty { null }?.toInt() ?: a
            if (b < a) return null
            for (n in a..b) out += dayOfCron(n % 7)
        }
        return out
    }

    /** Day names → cron's field: `*` for all seven, else numbers ascending. */
    fun dowField(days: Set<String>): String =
        if (days.size == 7) "*" else days.map { cronDay(it) }.sorted().joinToString(",")

    /** The days after each of [days]: when a window that runs past midnight ends. */
    fun nextDays(days: Set<String>): Set<String> = days.map { Schedules.DAYS[(Schedules.DAYS.indexOf(it) + 1) % 7] }.toSet()

    /** `HH:MM` of a line whose minute and hour are plain numbers; null otherwise. */
    fun timeOf(l: CronLine): String? {
        val m = l.minute?.toIntOrNull()?.takeIf { it in 0..59 } ?: return null
        val h = l.hour?.toIntOrNull()?.takeIf { it in 0..23 } ?: return null
        return "%02d:%02d".format(h, m)
    }

    /** Parses [Commands.CRON_STATE]'s output. */
    fun state(output: String): CronState {
        val parts = Parsers.sections(output)
        val crontab = parts["crontab"]
        val lines = crontab?.let { if (it.isEmpty()) emptyList() else it.split('\n') }.orEmpty()
        val flags = parts["cron"].orEmpty().lines().map { it.trim() }.toSet()
        val now = parts["date"]?.trim()?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
        val zonename = parts["zone"]?.trim()?.ifEmpty { null }
        val targets = targets(Parsers.uciShow(parts["wireless"].orEmpty()))
        val parsed = lines.map { parseLine(it) }
        val (jobs, stray) = jobs(parsed)
        val others = parsed.filter { it.unparsed || (it.command != null && (it.tag == null || it in stray)) }.map { l ->
            when {
                l.unparsed -> CronOther(l, UiText.res(R.string.cron_other_unparsed), mine = false)
                l.tag != null -> CronOther(l, UiText.res(R.string.cron_other_tagged), mine = true)
                l.command!!.trim() == Commands.MESH_WATCH_PATH -> CronOther(l, UiText.res(R.string.cron_other_mesh), mine = true)
                else -> CronOther(l, UiText.res(R.string.cron_other_foreign), mine = false)
            }
        }
        return CronState(
            lines = lines,
            fileExists = "file" in flags,
            initPresent = "present" in flags,
            enabled = "enabled" in flags,
            running = "running" in flags,
            routerNow = now,
            zonename = zonename,
            jobs = jobs,
            others = others,
            targets = targets,
        )
    }

    /** The app's tagged lines grouped into jobs; lines that don't make a whole job come back apart. */
    private fun jobs(parsed: List<CronLine>): Pair<List<CronJob>, List<CronLine>> {
        val tagged = parsed.filter { it.tag != null && it.command != null }
        val stray = mutableListOf<CronLine>()
        val jobs = mutableListOf<CronJob>()
        val byBase = tagged.groupBy { it.tag!!.substringBefore('-') }
        for ((base, group) in byBase) {
            val job = job(base, group)
            if (job == null) stray += group else jobs += job
        }
        return jobs to stray
    }

    private fun job(base: String, group: List<CronLine>): CronJob? {
        val plain = group.firstOrNull { it.tag == base }
        val off = group.firstOrNull { it.tag == "$base-off" }
        val on = group.firstOrNull { it.tag == "$base-on" }
        if (group.size == 1 && plain != null) {
            if (plain.command != REBOOT_COMMAND || !plainDate(plain)) return null
            val days = daysOf(plain.dow!!) ?: return null
            val at = timeOf(plain) ?: return null
            return CronJob(base, CronAction.REBOOT, null, days, at, null, !plain.commented, group)
        }
        if (group.size != 2 || off == null || on == null) return null
        val a = WIFI.matchEntire(off.command!!) ?: return null
        val b = WIFI.matchEntire(on.command!!) ?: return null
        if (a.groupValues[2] != "1" || b.groupValues[2] != "0" || a.groupValues[1] != b.groupValues[1]) return null
        if (!plainDate(off) || !plainDate(on)) return null
        val days = daysOf(off.dow!!) ?: return null
        val from = timeOf(off) ?: return null
        val to = timeOf(on) ?: return null
        return CronJob(base, CronAction.WIFI_OFF, a.groupValues[1], days, from, to, !off.commented && !on.commented, listOf(off, on))
    }

    private fun plainDate(l: CronLine) = l.dom == "*" && l.month == "*"

    /** Named `wifi-iface` and `wifi-device` sections; a mesh link is left out, as turning it off strands the node. */
    fun targets(uci: Map<String, String>): List<CronWifiTarget> {
        val sections = uci.entries.filter { (k, _) -> k.count { it == '.' } == 1 }
        return sections.mapNotNull { (k, type) ->
            val s = k.substringAfter('.')
            if (type != "wifi-iface" && type != "wifi-device") return@mapNotNull null
            if (!validSection(s)) return@mapNotNull null
            val disabled = uci["wireless.$s.disabled"] == "1"
            if (type == "wifi-device") {
                val band = uci["wireless.$s.band"].orEmpty()
                CronWifiTarget(s, type, band.ifEmpty { s }, disabled)
            } else {
                val mode = uci["wireless.$s.mode"].orEmpty().ifEmpty { "ap" }
                if (mode == "mesh") return@mapNotNull null
                CronWifiTarget(s, type, uci["wireless.$s.ssid"].orEmpty().ifEmpty { s }, disabled, uci["wireless.$s.device"].orEmpty(), mode)
            }
        }.sortedWith(compareBy({ it.isRadio }, { it.label }))
    }

    // ---- writing ----

    /**
     * The id the next job gets: one past the highest the file has, tagged lines and switched-off
     * ones alike, and any line that merely ends in a tag (a hand-written `@reboot … # wrtpulse:s1`,
     * say), since [Commands.cronAdd]'s guard would refuse that id.
     */
    fun nextId(lines: List<String>): String {
        val used = lines.mapNotNull { parseLine(it).tag?.substringBefore('-')?.removePrefix("s")?.toIntOrNull() } +
            lines.mapNotNull { RAW_TAG.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        return "s${(used.maxOrNull() ?: 0) + 1}"
    }

    /** A tag at the end of any line, as cronAdd's grep finds it. */
    private val RAW_TAG = Regex("""\s# wrtpulse:s([0-9]{1,4})(?:-(?:off|on))?\s*$""")

    fun wifiCommand(section: String, off: Boolean): String {
        require(validSection(section)) { "not a section name" }
        return "uci set wireless.$section.disabled=${if (off) 1 else 0} && uci commit wireless && wifi reload"
    }

    /** One crontab line. */
    fun line(time: String, days: Set<String>, command: String, id: String): String {
        val m = TIME.matchEntire(time) ?: throw IllegalArgumentException("not a time")
        require(validId(id)) { "not an id" }
        require(days.isNotEmpty() && days.all { it in Schedules.DAYS }) { "no days" }
        require('\n' !in command && '\r' !in command && '%' !in command) { "not a one-line command" }
        return "${m.groupValues[2].toInt()} ${m.groupValues[1].toInt()} * * ${dowField(days)} $command $TAG$id"
    }

    /** The lines [d] adds to the file, under [id]. */
    fun lines(d: CronDraft, id: String): List<String> = when (d.action) {
        CronAction.REBOOT -> listOf(line(d.from, d.days, REBOOT_COMMAND, id))
        CronAction.WIFI_OFF -> {
            val s = d.target ?: throw IllegalArgumentException("no network")
            listOf(
                line(d.from, d.days, wifiCommand(s, off = true), "$id-off"),
                line(d.to, if (pastMidnight(d.from, d.to)) nextDays(d.days) else d.days, wifiCommand(s, off = false), "$id-on"),
            )
        }
    }

    fun pastMidnight(from: String, to: String): Boolean {
        val a = Parsers.clockMinutes(from) ?: return false
        val b = Parsers.clockMinutes(to) ?: return false
        return b <= a
    }

    /** What's wrong with [d]; empty when it can be added. */
    fun problems(d: CronDraft, s: CronState): List<UiText> = buildList {
        if (!s.initPresent) add(UiText.res(R.string.cron_problem_no_init, INIT))
        if (d.days.isEmpty()) add(UiText.res(R.string.schedule_problem_no_day))
        if (!validTime(d.from)) add(UiText.res(R.string.cron_problem_time, d.from))
        if (d.action == CronAction.WIFI_OFF) {
            if (!validTime(d.to)) add(UiText.res(R.string.cron_problem_time, d.to))
            if (d.from == d.to) add(UiText.res(R.string.cron_problem_same))
            val t = d.target
            when {
                t == null -> add(UiText.res(R.string.cron_problem_pick))
                s.targets.none { it.section == t } -> add(UiText.res(R.string.cron_problem_unknown_target, t))
            }
        }
    }

    /** Things worth saying before the add that don't stop it. */
    fun warnings(d: CronDraft, s: CronState): List<UiText> = buildList {
        if (d.action == CronAction.REBOOT && s.jobs.any { it.action == CronAction.REBOOT && it.enabled }) {
            add(UiText.res(R.string.cron_warn_reboot_twice))
        }
        if (d.action == CronAction.WIFI_OFF && d.target != null &&
            s.jobs.any { it.action == CronAction.WIFI_OFF && it.target == d.target && it.enabled }
        ) {
            add(UiText.res(R.string.cron_warn_window_twice, d.target))
        }
        val t = s.targets.firstOrNull { it.section == d.target }
        if (d.action == CronAction.WIFI_OFF && t != null) {
            if (t.disabled) add(UiText.res(R.string.cron_warn_off_now, t.display))
            if (t.isRadio) add(UiText.res(R.string.cron_warn_radio))
            val twins = s.targets.filter { !t.isRadio && !it.isRadio && it.section != t.section && it.label == t.label }
            if (twins.isNotEmpty()) {
                val where = twins.map {
                    if (it.device.isEmpty()) UiText.res(R.string.cron_twin_other_radio, it.section)
                    else UiText.res(R.string.cron_twin, it.device, it.section)
                }.reduce { a, b -> UiText.res(R.string.common_list_comma, a, b) }
                add(UiText.res(R.string.cron_warn_twins, t.display, where, t.section))
            }
            if (!t.isRadio && t.mode == "sta") add(UiText.res(R.string.cron_warn_client_mode, t.display))
        }
    }

    /** `→ off at 23:00, back on at 06:00 the next morning`. */
    fun explain(d: CronDraft): UiText = when (d.action) {
        CronAction.REBOOT -> UiText.res(R.string.cron_explain_reboot, d.from, Schedules.daysLabel(d.days))
        CronAction.WIFI_OFF -> if (pastMidnight(d.from, d.to)) {
            UiText.res(R.string.cron_explain_next_morning, d.from, d.to)
        } else {
            UiText.res(R.string.cron_explain_same_day, d.from, d.to)
        }
    }

    // ---- when ----

    /** The next minute at or after [now] that [l] runs at; null for a line whose fields aren't plain. */
    fun nextRun(l: CronLine, now: LocalDateTime): LocalDateTime? {
        val time = timeOf(l) ?: return null
        if (!plainDate(l)) return null
        val days = daysOf(l.dow ?: return null) ?: return null
        val (h, m) = time.split(':').map { it.toInt() }
        val start = now.truncatedTo(ChronoUnit.MINUTES)
        for (i in 0..7) {
            val day = start.toLocalDate().plusDays(i.toLong())
            val at = day.atTime(h, m)
            if (at.isBefore(start)) continue
            if (dayOfCron(day.dayOfWeek.value % 7) in days) return at
        }
        return null
    }

    /** What the job does next, and when. Null while it is off, or with no clock. */
    fun next(job: CronJob, now: LocalDateTime?): CronNext? {
        if (now == null || !job.enabled) return null
        return job.lines.mapNotNull { l ->
            nextRun(l, now)?.let { at ->
                CronNext(at, when {
                    job.action == CronAction.REBOOT -> CronMove.REBOOT
                    l.tag!!.endsWith("-off") -> CronMove.OFF
                    else -> CronMove.ON
                })
            }
        }.minByOrNull { it.at }
    }

    /** Inside a Wi-Fi window now: its next move is "on". */
    fun inWindow(job: CronJob, now: LocalDateTime?): Boolean = job.action == CronAction.WIFI_OFF && next(job, now)?.what == CronMove.ON

    /** A Wi-Fi window being drawn that [now] is inside: its first line to run would be the "on". */
    fun inWindow(d: CronDraft, now: LocalDateTime?): Boolean {
        if (now == null || d.action != CronAction.WIFI_OFF || d.days.isEmpty() || d.from == d.to) return false
        if (!validTime(d.from) || !validTime(d.to)) return false
        val lines = lines(d.copy(target = d.target?.takeIf { validSection(it) } ?: "x"), "s0").map { parseLine(it) }
        return lines.mapNotNull { l -> nextRun(l, now)?.let { it to l.tag!!.endsWith("-on") } }.minByOrNull { it.first }?.second == true
    }

    /** `every day · 04:00`, `Mo–Fr · 23:00–06:00`. */
    fun summary(job: CronJob): UiText = UiText.res(
        R.string.common_list_dot,
        Schedules.daysLabel(job.days),
        if (job.until != null) "${job.at}–${job.until}" else job.at,
    )

    /** `0 4 * * *`, or both lines' times for a window. */
    fun expression(job: CronJob): String = job.lines.joinToString(" · ") { listOf(it.minute, it.hour, it.dom, it.month, it.dow).joinToString(" ") }
}
