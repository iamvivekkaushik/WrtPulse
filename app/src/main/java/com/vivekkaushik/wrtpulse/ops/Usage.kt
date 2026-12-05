package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

// Clients › Usage: per-device totals by nlbwmon period, read with `nlbw -c csv -g mac`.
//
// What this follows, from jow-/nlbwmon (the 2025-06-02 source openwrt/packages builds) and
// net/nlbwmon/files in openwrt/packages:
// - The init script passes database_directory (-o, default /var/lib/nlbwmon), commit_interval
//   (-i, 24h), database_generations (-G, 10), database_interval (-I, 1) and refresh_interval (-r).
// - database_interval is a day of the month ("1", "-2", "0" for the last day) or
//   "YYYY-MM-DD/N", a new period every N days from that date (timing.c, interval_pton). Fixed
//   periods are cut at 00:00 UTC (interval_timestamp_fixed floors to 86400 s) and named by the
//   router's local date of that instant; monthly ones by the router's local date.
// - Each finished period is a file `YYYYMMDD.db.gz` (or `.db`) named by its start, written when
//   the period rolls over (database_archive), at every commit_interval, and on SIGTERM. The
//   current period lives in memory until then; `nlbw -c csv` with no -t dumps that.
// - `nlbw -t YYYY-MM-DD` loads the file of that date and checks only the timestamp stored in it,
//   not the interval, so files written under an earlier interval stay readable. `nlbw -c list`
//   starts at the current period's file and stops at the first one missing, so before the first
//   commit it lists nothing; the app lists the directory instead.
// - At start, database_cleanup deletes every file dated at or before
//   interval_timestamp(interval, -generations), whatever interval wrote it.
// - CSV is tab-separated, strings in double quotes, numbers bare. `-g mac` gives the columns
//   mac, conns, rx_bytes, rx_pkts, tx_bytes, tx_pkts. rx is what the host received.

/** One device's counters for one period. */
data class UsageHost(val mac: String, val down: Long, val up: Long) {
    val total: Long get() = down + up
}

/** One `nlbw -c csv -g mac` answer: the devices, or what nlbw said instead. */
data class UsageRead(val hosts: List<UsageHost>, val error: UiText? = null)

/** `database_interval`, as nlbwmon reads it. */
sealed interface NlbwInterval {
    /** A day of the month: 1..31, or 0 / negative counted back from the month's end. */
    data class Monthly(val day: Int) : NlbwInterval

    /** A new period every [days] days, counted from [base]. */
    data class Fixed(val base: LocalDate, val days: Int) : NlbwInterval
}

/** The options of the first `nlbwmon` section, as uci holds them; null is unset. */
data class NlbwConfig(
    /** uci has a section of type nlbwmon for the switches to set. */
    val present: Boolean = false,
    val directory: String? = null,
    val interval: String? = null,
    val generations: String? = null,
    val commitInterval: String? = null,
) {
    /** What the init script passes when an option is unset. */
    val effectiveDirectory: String get() = directory?.takeIf { it.isNotBlank() } ?: Usage.RAM_DIR
    val effectiveInterval: String get() = interval?.takeIf { it.isNotBlank() } ?: "1"
    val effectiveGenerations: String get() = generations?.takeIf { it.isNotBlank() } ?: "10"
    val effectiveCommit: String get() = commitInterval?.takeIf { it.isNotBlank() } ?: "24h"
}

/** The router's clock at the read: `date +'%s %z %Y-%m-%d'`. */
data class RouterDay(val epoch: Long, val offsetSeconds: Int, val today: LocalDate)

/** A period file in the database directory, by the date in its name (yyyymmdd). */
data class NlbwFile(val stamp: Int, val name: String, val bytes: Long?)

/** One read of [Commands.USAGE_STATE]. */
data class UsageState(
    val binPath: String?,
    val config: NlbwConfig,
    /** What `uci changes nlbwmon` lists: staged but not on flash. */
    val uncommitted: List<String> = emptyList(),
    val running: Boolean = false,
    val pid: Int? = null,
    /** procd's command line for the running instance. */
    val command: List<String> = emptyList(),
    val clock: RouterDay? = null,
    /** The directory the read listed, as uci gives it (or the default). */
    val directory: String = Usage.RAM_DIR,
    /** The filesystem df reports for it: `tmpfs` is RAM. Null when df had nothing to say. */
    val filesystem: String? = null,
    /** Free space where [Usage.FLASH_DIR] would live, in KiB. */
    val flashFreeKb: Long? = null,
    /** The period files, newest first, at most [Usage.MAX_FILES]. */
    val files: List<NlbwFile> = emptyList(),
    /** How many period files the directory holds, read or not. */
    val fileCount: Int = 0,
    /** The current period, from memory. Null when nlbw wasn't asked. */
    val current: UsageRead? = null,
    /** Each listed file's read, by its stamp. */
    val past: Map<Int, UsageRead> = emptyMap(),
) {
    val installed: Boolean get() = binPath != null

    /** The database is in RAM: df says tmpfs. Null when df didn't answer. */
    val inRam: Boolean? get() = filesystem?.let { it == "tmpfs" || it == "ramfs" }

    /** The option procd started nlbwmon with, e.g. `-I` → `1`. */
    fun arg(flag: String): String? = command.indexOf(flag).takeIf { it >= 0 }?.let { command.getOrNull(it + 1) }
}

/** What the two switches say. */
data class UsageSwitches(val daily: Boolean, val flash: Boolean)

/** Today / This period / Last period. */
enum class UsageRange { TODAY, THIS, LAST }

/** One day's bar; null counters are days nlbwmon didn't count by themselves. */
data class UsageBar(val stamp: Int, val down: Long?, val up: Long?) {
    val total: Long? get() = if (down == null || up == null) null else down + up
}

/** A period file longer than a day inside a range: from before daily periods, or a monthly one. */
data class UsageBlock(val stamp: Int, val down: Long, val up: Long) {
    val total: Long get() = down + up
}

/** One range as the page draws it. */
data class UsageView(
    val range: UsageRange,
    /** First and last day, inclusive, as yyyymmdd. */
    val from: Int,
    val to: Int,
    val down: Long,
    val up: Long,
    /** Summed per device, busiest first. */
    val hosts: List<UsageHost>,
    /** A bar per day; null where nlbwmon doesn't count by day. */
    val bars: List<UsageBar>?,
    /** Files longer than a day in the range, counted in the totals but not split into days. */
    val blocks: List<UsageBlock>,
    /** Files in the range that nlbw couldn't read: stamp to what it said. */
    val unread: Map<Int, UiText>,
    /** The range includes the current period, which grows until it ends. */
    val live: Boolean,
    /** Days (daily periods) or periods (otherwise) in the range nlbwmon kept no file for. */
    val missing: List<Int> = emptyList(),
) {
    val total: Long get() = down + up
}

object Usage {

    /** nlbwmon's default directory: /var is a link to /tmp, which is RAM. */
    const val RAM_DIR = "/var/lib/nlbwmon"

    /** Where Keep across reboots puts it: /etc is on the flash overlay. */
    const val FLASH_DIR = "/etc/nlbwmon"

    /** Daily periods keep this many: two months of days. */
    const val DAILY_GENERATIONS = "62"

    /** nlbwmon's own default, which turning daily periods off goes back to. */
    const val MONTHLY_GENERATIONS = "10"

    /** Period files the read takes at most, newest first: 62 days and some older months. */
    const val MAX_FILES = 70

    /** The uci path of the section, as LuCI's nlbw page addresses it. */
    const val SECTION = "nlbwmon.@nlbwmon[0]"

    private val ZERO_MAC = "00:00:00:00:00:00"
    private val MAC = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")
    private val FILE = Regex("^([0-9]{8})\\.db(\\.gz)?$")

    // ---- parsing ----

    /**
     * `nlbw -c csv -g mac` → devices, summed per MAC. Columns are found by the header, so
     * another column order or extra columns read the same. A line that isn't a MAC row (the
     * zero MAC, a mangled one) is skipped. No header means nlbw printed something else, an
     * error most likely: that is kept as the read's error.
     */
    fun parseCsv(text: String): UsageRead {
        val lines = text.lines().map { it.trimEnd('\r') }.filter { it.isNotBlank() }
        val headerAt = lines.indexOfFirst { line ->
            val cells = cells(line)
            "mac" in cells && "rx_bytes" in cells && "tx_bytes" in cells
        }
        if (headerAt < 0) {
            val said = lines.joinToString(" ").trim().take(200)
            return UsageRead(emptyList(), if (said.isEmpty()) UiText.res(R.string.usage_nlbw_said_nothing) else UiText.verbatim(said))
        }
        val header = cells(lines[headerAt])
        val macAt = header.indexOf("mac")
        val rxAt = header.indexOf("rx_bytes")
        val txAt = header.indexOf("tx_bytes")
        val down = linkedMapOf<String, Long>()
        val up = linkedMapOf<String, Long>()
        lines.drop(headerAt + 1).forEach { line ->
            val c = cells(line)
            val mac = c.getOrNull(macAt)?.lowercase() ?: return@forEach
            if (!MAC.matches(mac) || mac == ZERO_MAC) return@forEach
            val rx = c.getOrNull(rxAt)?.toLongOrNull() ?: return@forEach
            val tx = c.getOrNull(txAt)?.toLongOrNull() ?: return@forEach
            down[mac] = (down[mac] ?: 0L) + rx
            up[mac] = (up[mac] ?: 0L) + tx
        }
        return UsageRead(down.keys.map { UsageHost(it, down.getValue(it), up.getValue(it)) })
    }

    /** One CSV line's cells: tab-separated, a quoted cell unquoted with `""` as one quote. */
    private fun cells(line: String): List<String> = line.split('\t').map { raw ->
        val t = raw.trim()
        if (t.length >= 2 && t.startsWith('"') && t.endsWith('"')) t.substring(1, t.length - 1).replace("\"\"", "\"") else t
    }

    /**
     * `database_interval` as interval_pton reads it: `YYYY-MM-DD/N` with N > 0 and a real date
     * in 2000..3000, else a whole number (a day of the month). Null for anything nlbwmon refuses.
     */
    fun parseInterval(spec: String?): NlbwInterval? {
        val s = spec?.trim().orEmpty().ifEmpty { "1" }
        Regex("^([0-9]{1,4})-([0-9]{1,2})-([0-9]{1,2})/([+-]?[0-9]+)").find(s)?.let { m ->
            val (y, mo, d, n) = m.destructured
            val year = y.toInt()
            val month = mo.toInt()
            val days = n.toIntOrNull() ?: return null
            if (year !in 2000..3000 || month !in 1..12 || days <= 0) return null
            val day = d.toInt()
            if (day < 1 || day > YearMonth.of(year, month).lengthOfMonth()) return null
            return NlbwInterval.Fixed(LocalDate.of(year, month, day), days)
        }
        return s.toIntOrNull()?.let { NlbwInterval.Monthly(it) }
    }

    /** Daily periods: what Today and the bars need. */
    fun isDaily(i: NlbwInterval?): Boolean = i is NlbwInterval.Fixed && i.days == 1

    /** `date +'%s %z %Y-%m-%d'` → the router's clock; null if it isn't that shape. */
    fun parseClock(text: String): RouterDay? {
        val m = Regex("^(\\d+) ([+-])(\\d{2})(\\d{2}) (\\d{4})-(\\d{2})-(\\d{2})$").find(text.trim()) ?: return null
        val g = m.groupValues
        val offset = (g[3].toInt() * 3600 + g[4].toInt() * 60) * if (g[2] == "-") -1 else 1
        val today = runCatching { LocalDate.of(g[5].toInt(), g[6].toInt(), g[7].toInt()) }.getOrNull() ?: return null
        return RouterDay(g[1].toLong(), offset, today)
    }

    /** A file name as the directory lists it → its stamp; null for anything else. */
    fun fileStamp(name: String): Int? = FILE.find(name.trim())?.groupValues?.get(1)?.toInt()?.takeIf { it >= 20000101 }

    /** One read of [Commands.USAGE_STATE]. */
    fun state(output: String): UsageState {
        val s = Parsers.sections(output)
        val uci = Parsers.uciShow(s["uci"].orEmpty())
        val live = runningInstance(s["service"].orEmpty())
        val files = s["files"].orEmpty().lines().mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"))
            val stamp = parts.firstOrNull()?.let { fileStamp(it) } ?: return@mapNotNull null
            NlbwFile(stamp, parts[0], parts.getOrNull(1)?.toLongOrNull())
        }.distinctBy { it.stamp }.sortedByDescending { it.stamp }
        val past = s.filterKeys { it.startsWith("t") }.mapNotNull { (key, body) ->
            val stamp = key.removePrefix("t").takeIf { it.length == 8 }?.toIntOrNull() ?: return@mapNotNull null
            stamp to parseCsv(body)
        }.toMap()
        return UsageState(
            binPath = s["bin"].orEmpty().lines().map { it.trim() }.firstOrNull { it.isNotEmpty() },
            config = config(uci),
            uncommitted = s["changes"].orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() },
            running = live != null,
            pid = live?.first,
            command = live?.second.orEmpty(),
            clock = parseClock(s["clock"].orEmpty()),
            directory = s["dir"].orEmpty().trim().ifEmpty { RAM_DIR },
            filesystem = s["fs"].orEmpty().trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotEmpty() },
            flashFreeKb = s["etc"].orEmpty().trim().split(Regex("\\s+")).getOrNull(3)?.toLongOrNull(),
            files = files,
            fileCount = s["count"].orEmpty().trim().toIntOrNull() ?: files.size,
            current = if (s.containsKey("now")) parseCsv(s["now"].orEmpty()) else null,
            past = past,
        )
    }

    /** `uci show nlbwmon` → the first nlbwmon section's options. */
    fun config(uci: Map<String, String>): NlbwConfig {
        fun opt(o: String) = uci["$SECTION.$o"]
        return NlbwConfig(
            present = uci["nlbwmon.@nlbwmon[0]"] == "nlbwmon",
            directory = opt("database_directory"),
            interval = opt("database_interval"),
            generations = opt("database_generations"),
            commitInterval = opt("commit_interval"),
        )
    }

    /** procd's nlbwmon instance: its pid and command line; null when none runs. */
    fun runningInstance(json: String): Pair<Int?, List<String>>? {
        val root = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null
        val instances = root.optJSONObject("nlbwmon")?.optJSONObject("instances") ?: return null
        instances.keys().forEach { key ->
            val i = instances.optJSONObject(key) ?: return@forEach
            val pid = i.optInt("pid", 0).takeIf { it > 0 }
            if (pid == null && !i.optBoolean("running")) return@forEach
            val cmd = i.optJSONArray("command")
            return pid to (0 until (cmd?.length() ?: 0)).map { cmd!!.optString(it) }
        }
        return null
    }

    // ---- periods, as nlbwmon counts them ----

    /** yyyymmdd for a date. */
    fun stamp(d: LocalDate): Int = d.year * 10000 + d.monthValue * 100 + d.dayOfMonth

    /**
     * A stamp as a date. nlbwmon can name a monthly period by a day its month doesn't have
     * (day 31 after a short month: 20260231), so the day is held to the month's length.
     */
    fun date(stamp: Int): LocalDate {
        val ym = YearMonth.of(stamp / 10000, (stamp / 100 % 100).coerceIn(1, 12))
        return ym.atDay((stamp % 100).coerceIn(1, ym.lengthOfMonth()))
    }

    /**
     * interval_timestamp: the start of the period [offset] periods from the current one, as
     * nlbwmon names its file.
     */
    fun periodStart(i: NlbwInterval, clock: RouterDay, offset: Int = 0): Int = when (i) {
        is NlbwInterval.Monthly -> monthlyStart(clock.today, i.day, offset)
        is NlbwInterval.Fixed -> fixedStart(i, clock, offset)
    }

    /** interval_timestamp_monthly, step for step, on the router's local date. */
    private fun monthlyStart(today: LocalDate, value: Int, offset: Int): Int {
        var year = today.year
        var month = today.monthValue
        fun step(up: Boolean) {
            if (up) { if (month < 12) month++ else { month = 1; year++ } }
            else { if (month > 1) month-- else { month = 12; year-- } }
        }
        var o = offset
        while (o != 0) {
            if (o < 0) { step(false); o++ } else { step(true); o-- }
        }
        val mday = today.dayOfMonth
        var monthDays = YearMonth.of(year, month).lengthOfMonth()
        var date = value
        if (date > 0) {
            if (mday < date) step(false)
        } else {
            if (mday < date + monthDays) step(false)
            monthDays = YearMonth.of(year, month).lengthOfMonth()
            date += monthDays
            date = date.coerceIn(1, monthDays)
        }
        return year * 10000 + month * 100 + date
    }

    /**
     * interval_timestamp_fixed: days counted from 00:00 UTC. The base is the local midnight of
     * its date floored to a UTC day, and each start is named by the router's local date at that
     * instant, so west of UTC a period carries the date before the one it mostly covers.
     */
    private fun fixedStart(i: NlbwInterval.Fixed, clock: RouterDay, offset: Int): Int {
        val span = i.days * 86_400L
        var base = i.base.toEpochDay() * 86_400L - clock.offsetSeconds
        base -= base % 86_400L
        var now = clock.epoch
        now -= now % 86_400L
        now += offset * span
        val start = now - ((now - base) % span)
        return stamp(LocalDate.ofEpochDay(Math.floorDiv(start + clock.offsetSeconds, 86_400L)))
    }

    /** Where nlbwmon cuts its days, on the router's clock: "05:30" east of UTC by 5:30. */
    fun dayCut(clock: RouterDay): String {
        val m = Math.floorMod(clock.offsetSeconds / 60, 24 * 60)
        return "%02d:%02d".format(m / 60, m % 60)
    }

    /**
     * The first day counted as a day under [i]: the period holding noon of its base date, on the
     * router's clock. Apply writes the router's date as the base, so files dated before this were
     * written under the interval before (a month so far, say), and aren't one day each.
     */
    fun firstDay(i: NlbwInterval.Fixed, clock: RouterDay): Int {
        var noon = i.base.toEpochDay() * 86_400L - clock.offsetSeconds + 43_200L
        noon -= Math.floorMod(noon, 86_400L)
        return stamp(LocalDate.ofEpochDay(Math.floorDiv(noon + clock.offsetSeconds, 86_400L)))
    }

    /**
     * The files database_cleanup deletes when nlbwmon next starts under [interval] and
     * [generations]: every one dated at or before interval_timestamp(interval, -generations).
     * Empty when generations is 0 (nlbwmon keeps all) or isn't a number.
     */
    fun cleanup(files: List<NlbwFile>, interval: NlbwInterval, generations: String, clock: RouterDay): List<NlbwFile> {
        val g = generations.trim().toIntOrNull()?.takeIf { it > 0 } ?: return emptyList()
        val cutoff = periodStart(interval, clock, -g)
        return files.filter { it.stamp in 20000101..cutoff }
    }

    // ---- ranges ----

    /** Today / This period / Last period, from one read; null where the router can't say (Today without daily periods). */
    fun view(s: UsageState, range: UsageRange, mac: String? = null): UsageView? {
        val clock = s.clock ?: return null
        val interval = parseInterval(s.config.effectiveInterval) ?: return null
        val daily = isDaily(interval)
        val cur = periodStart(interval, clock, 0)
        val (from, to) = when {
            range == UsageRange.TODAY -> if (daily) cur to cur else return null
            daily && range == UsageRange.THIS -> date(cur).withDayOfMonth(1).let { stamp(it) } to cur
            daily -> date(cur).withDayOfMonth(1).minusMonths(1).let { stamp(it) to stamp(it.withDayOfMonth(it.lengthOfMonth())) }
            range == UsageRange.THIS -> cur to stamp(date(periodStart(interval, clock, 1)).minusDays(1))
            else -> periodStart(interval, clock, -1) to stamp(date(cur).minusDays(1))
        }
        val dayFrom = if (daily) firstDay(interval as NlbwInterval.Fixed, clock) else Int.MAX_VALUE
        val live = cur in from..to
        // The in-memory period, and every file in range but the current period's own, which is
        // only its last commit: the memory already holds it.
        val reads = buildList {
            if (live) s.current?.let { add(cur to it) }
            s.files.filter { it.stamp in from..to && it.stamp != cur }.forEach { f ->
                s.past[f.stamp]?.let { add(f.stamp to it) }
            }
        }
        fun pick(r: UsageRead) = if (mac == null) r.hosts else r.hosts.filter { it.mac == mac }
        val perMac = linkedMapOf<String, LongArray>()
        reads.forEach { (_, r) ->
            pick(r).forEach { h -> perMac.getOrPut(h.mac) { LongArray(2) }.let { it[0] += h.down; it[1] += h.up } }
        }
        val hosts = perMac.map { (m, v) -> UsageHost(m, v[0], v[1]) }.sortedByDescending { it.total }
        val dayReads = reads.filter { (st, _) -> daily && st >= dayFrom }.toMap()
        // Without daily periods every file is a period anyway, and the totals are the story.
        val blocks = if (!daily) emptyList() else reads.filter { (st, _) -> st < dayFrom && st != cur }
            .map { (st, r) -> pick(r).let { UsageBlock(st, it.sumOf { h -> h.down }, it.sumOf { h -> h.up }) } }
            .sortedBy { it.stamp }
        val bars = if (!daily) null else {
            val last = if (live) cur else to
            generateSequence(date(from)) { it.plusDays(1) }.takeWhile { stamp(it) <= last }.map { d ->
                val st = stamp(d)
                val r = dayReads[st]
                // No file for a day is not a day without traffic: nlbwmon writes one at every
                // rollover, empty or not (database_archive), so a missing one means it wasn't
                // running then, or the files were in RAM across a reboot.
                if (r != null) UsageBar(st, pick(r).sumOf { it.down }, pick(r).sumOf { it.up })
                else UsageBar(st, null, null)
            }.toList()
        }
        val unread = s.files.filter { it.stamp in from..to && it.stamp != cur }.mapNotNull { f ->
            val r = s.past[f.stamp]
            when {
                r == null -> f.stamp to UiText.res(R.string.usage_file_not_read)
                r.error != null -> f.stamp to r.error
                else -> null
            }
        }.toMap()
        val kept = s.files.map { it.stamp }.toSet()
        val missing = if (daily) {
            val last = if (live) cur else to
            generateSequence(date(maxOf(from, dayFrom).coerceAtMost(last))) { it.plusDays(1) }
                .map { stamp(it) }.takeWhile { it <= last }
                .filter { it >= dayFrom && it != cur && it !in kept }.toList()
        } else {
            // A past period: the previous one's file. The current one is in memory.
            listOf(from).filter { !live && it !in kept }
        }
        return UsageView(
            missing = missing,
            range = range,
            from = from,
            to = to,
            down = hosts.sumOf { it.down },
            up = hosts.sumOf { it.up },
            hosts = hosts,
            bars = bars,
            blocks = blocks,
            unread = unread,
            live = live,
        )
    }

    /**
     * One device in every period the read has, newest first: the current one from memory, then
     * each file. Null where the period has no row for it; files nlbw couldn't read are left out.
     */
    fun history(s: UsageState, mac: String): List<Pair<Int, UsageHost?>> {
        val clock = s.clock ?: return emptyList()
        val interval = parseInterval(s.config.effectiveInterval) ?: return emptyList()
        val cur = periodStart(interval, clock, 0)
        val rows = buildList {
            s.current?.takeIf { it.error == null }?.let { add(cur to it.hosts.firstOrNull { h -> h.mac == mac }) }
            s.files.filter { it.stamp != cur }.forEach { f ->
                val r = s.past[f.stamp]?.takeIf { it.error == null } ?: return@forEach
                add(f.stamp to r.hosts.firstOrNull { h -> h.mac == mac })
            }
        }
        return rows.sortedByDescending { it.first }
    }

    /**
     * With daily periods, what the Clients strip adds to the live counters to make "this period":
     * every earlier day of this month (and a pre-switch file dated in it), per device. Null
     * without daily periods, when the live counters are the period already.
     */
    fun periodBase(s: UsageState): Map<String, UsageHost>? {
        val clock = s.clock ?: return null
        val interval = parseInterval(s.config.effectiveInterval) ?: return null
        if (!isDaily(interval)) return null
        val cur = periodStart(interval, clock, 0)
        val from = stamp(date(cur).withDayOfMonth(1))
        val sums = linkedMapOf<String, LongArray>()
        s.files.filter { it.stamp in from until cur }.forEach { f ->
            s.past[f.stamp]?.hosts?.forEach { h -> sums.getOrPut(h.mac) { LongArray(2) }.let { it[0] += h.down; it[1] += h.up } }
        }
        return sums.mapValues { (m, v) -> UsageHost(m, v[0], v[1]) }
    }

    /** "1 – 30 Nov · 30 days", "5 Dec", "1 Dec – 2 Jan · 33 days". Dates in the language shown. */
    fun rangeLabel(from: Int, to: Int): UiText {
        val a = date(from)
        val b = date(to)
        if (a == b) return UiText.verbatim(dayLabel(from))
        val days = (b.toEpochDay() - a.toEpochDay() + 1).toInt()
        return if (a.year == b.year && a.month == b.month) {
            UiText.plural(R.plurals.usage_range_month, days, a.dayOfMonth, dayLabel(to), days)
        } else {
            UiText.plural(R.plurals.usage_range_span, days, dayLabel(from), dayLabel(to), days)
        }
    }

    /** "5 Dec", in the language shown. */
    fun dayLabel(stamp: Int): String = date(stamp).format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()))

    /** The date `nlbw -t` takes: 2026-11-01. */
    fun isoDate(stamp: Int): String = "%04d-%02d-%02d".format(stamp / 10000, stamp / 100 % 100, stamp % 100)

    // ---- the switches ----

    /** The switches as the router has them: daily periods, and the directory off tmpfs. */
    fun switches(s: UsageState): UsageSwitches =
        UsageSwitches(daily = isDaily(parseInterval(s.config.effectiveInterval)), flash = s.inRam == false)

    /**
     * The uci lines that take the router from what [s] reads to [want], as `option to value`.
     * Daily writes `<router's date>/1` and 62 generations; off goes back to nlbwmon's defaults,
     * `1` and 10. The directory is one of the two constants.
     */
    fun changes(s: UsageState, want: UsageSwitches): List<Pair<String, String>> = buildList {
        val have = switches(s)
        val clock = s.clock
        if (want.daily != have.daily) {
            if (want.daily) {
                if (clock == null) return@buildList
                add("database_interval" to "${isoDate(stamp(clock.today))}/1")
                add("database_generations" to DAILY_GENERATIONS)
            } else {
                add("database_interval" to "1")
                add("database_generations" to MONTHLY_GENERATIONS)
            }
        }
        if (want.flash != have.flash) add("database_directory" to if (want.flash) FLASH_DIR else RAM_DIR)
    }

    /** [changes] as uci batch lines. */
    fun ops(s: UsageState, want: UsageSwitches): List<String> =
        changes(s, want).map { (o, v) -> "set $SECTION.$o='$v'" }

    /** What the option is in uci, for the review's `-` line; null when unset. */
    fun value(c: NlbwConfig, option: String): String? = when (option) {
        "database_interval" -> c.interval
        "database_generations" -> c.generations
        "database_directory" -> c.directory
        else -> null
    }

    /** Whether [want] is what uci and procd now report. */
    fun holds(s: UsageState, want: UsageSwitches): Boolean =
        switches(s) == want && s.uncommitted.isEmpty()

    /**
     * Whether the running nlbwmon took the config: procd's command line carries the interval,
     * generations and directory uci holds.
     */
    fun runsWith(s: UsageState): Boolean =
        s.running &&
            s.arg("-I") == s.config.effectiveInterval &&
            s.arg("-G") == s.config.effectiveGenerations &&
            s.arg("-o") == s.config.effectiveDirectory

    /** Bytes the period files hold, as far as the read listed them. */
    fun filesBytes(s: UsageState): Long = s.files.sumOf { it.bytes ?: 0L }
}
