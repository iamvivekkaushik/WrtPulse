package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.ui.screens.reviewNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit

class UsageTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** What `nlbw -c csv -g mac` prints on nlbwmon 2025-06-02: tab-separated, strings quoted. */
    private fun csv(vararg rows: Triple<String, Long, Long>) = buildString {
        append("\"mac\"\t\"conns\"\t\"rx_bytes\"\t\"rx_pkts\"\t\"tx_bytes\"\t\"tx_pkts\"\n")
        rows.forEach { (mac, rx, tx) -> append("\"$mac\"\t12\t$rx\t${rx / 1000}\t$tx\t${tx / 1000}\n") }
    }

    // 20:41 on 5 Dec 2026 in Asia/Kolkata.
    private val ist = RouterDay(1_796_483_460L, 19_800, LocalDate.of(2026, 12, 5))

    // ---- the CSV ----

    @Test
    fun `csv rows read by header, summed per mac, the zero mac and junk skipped`() {
        val r = Usage.parseCsv(
            csv(
                Triple("AA:5C:1E:88:04:2B", 1_000, 200),
                Triple("aa:5c:1e:88:04:2b", 500, 100),
                Triple("00:00:00:00:00:00", 999, 999),
                Triple("not-a-mac", 1, 1),
                Triple("54:60:09:2c:8a:11", 148_000_000_000, 9_000_000_000),
            ) + "\r\n"
        )
        assertNull(r.error)
        assertEquals(listOf("aa:5c:1e:88:04:2b", "54:60:09:2c:8a:11"), r.hosts.map { it.mac })
        assertEquals(1_500L, r.hosts[0].down)
        assertEquals(300L, r.hosts[0].up)
        assertEquals(157_000_000_000L, r.hosts[1].total)
    }

    @Test
    fun `csv with other columns or another order reads the same`() {
        val r = Usage.parseCsv(
            "\"ip\"\t\"mac\"\t\"tx_bytes\"\t\"rx_bytes\"\t\"conns\"\n\"192.168.1.5\"\t\"3c:22:fb:90:11:5e\"\t20\t70\t3\n"
        )
        assertEquals(listOf(UsageHost("3c:22:fb:90:11:5e", 70, 20)), r.hosts)
    }

    @Test
    fun `empty, header only, and nlbw's errors`() {
        assertEquals("nlbw printed nothing", Usage.parseCsv("").error?.en())
        val header = Usage.parseCsv(csv())
        assertNull(header.error)
        assertTrue(header.hosts.isEmpty())
        val err = Usage.parseCsv("Error while processing command: No data available\n")
        assertEquals("Error while processing command: No data available", err.error?.en())
        assertTrue(err.hosts.isEmpty())
        assertEquals("sh: nlbw: not found", Usage.parseCsv("sh: nlbw: not found").error?.en())
    }

    // ---- intervals and periods ----

    @Test
    fun `database_interval forms as nlbwmon takes them`() {
        assertEquals(NlbwInterval.Monthly(1), Usage.parseInterval(null))
        assertEquals(NlbwInterval.Monthly(1), Usage.parseInterval("1"))
        assertEquals(NlbwInterval.Monthly(-2), Usage.parseInterval("-2"))
        assertEquals(NlbwInterval.Monthly(0), Usage.parseInterval("0"))
        assertEquals(NlbwInterval.Fixed(LocalDate.of(2026, 12, 5), 1), Usage.parseInterval("2026-12-05/1"))
        assertEquals(NlbwInterval.Fixed(LocalDate.of(2017, 1, 17), 14), Usage.parseInterval("2017-01-17/14"))
        assertNull(Usage.parseInterval("2026-02-30/1"))
        assertNull(Usage.parseInterval("2026-12-05/0"))
        assertNull(Usage.parseInterval("1999-12-05/1"))
        assertNull(Usage.parseInterval("monthly"))
        assertTrue(Usage.isDaily(Usage.parseInterval("2026-12-05/1")))
        assertFalse(Usage.isDaily(Usage.parseInterval("2017-01-17/14")))
        assertFalse(Usage.isDaily(Usage.parseInterval("1")))
    }

    @Test
    fun `monthly periods step as interval_timestamp_monthly does`() {
        val m = NlbwInterval.Monthly(1)
        assertEquals(20261201, Usage.periodStart(m, ist))
        assertEquals(20261101, Usage.periodStart(m, ist, -1))
        assertEquals(20270101, Usage.periodStart(m, ist, 1))
        assertEquals(20261115, Usage.periodStart(NlbwInterval.Monthly(15), ist))
        val mar5 = ist.copy(today = LocalDate.of(2026, 3, 5))
        assertEquals(20260226, Usage.periodStart(NlbwInterval.Monthly(-2), mar5))
        // nlbwmon's own quirk: day 31 after a short month names a day February doesn't have.
        assertEquals(20260231, Usage.periodStart(NlbwInterval.Monthly(31), mar5))
        assertEquals(LocalDate.of(2026, 2, 28), Usage.date(20260231))
    }

    @Test
    fun `days are cut at 00 00 UTC and named by the router's date then`() {
        val daily = NlbwInterval.Fixed(LocalDate.of(2026, 12, 5), 1)
        assertEquals(20261205, Usage.periodStart(daily, ist))
        assertEquals(20261204, Usage.periodStart(daily, ist, -1))
        assertEquals("05:30", Usage.dayCut(ist))
        // 03:00 in Kolkata is before 00:00 UTC: still the 4th's period.
        val early = RouterDay(1_796_419_800L, 19_800, LocalDate.of(2026, 12, 5))
        assertEquals(20261204, Usage.periodStart(daily, early))
        // West of UTC a period carries the date before: 10:00 on the 5th at UTC-5 is the 4th's.
        val west = RouterDay(1_796_482_800L, -18_000, LocalDate.of(2026, 12, 5))
        assertEquals(20261204, Usage.periodStart(daily, west))
        assertEquals("19:00", Usage.dayCut(west))
        assertEquals(20261204, Usage.firstDay(daily, west))
        assertEquals(20261205, Usage.firstDay(daily, ist))
    }

    @Test
    fun `fixed periods longer than a day count from their base`() {
        val utc = RouterDay(1_796_472_000L, 0, LocalDate.of(2026, 12, 5)) // 12:00 UTC
        val f = NlbwInterval.Fixed(LocalDate.of(2017, 1, 17), 14)
        assertEquals(20261124, Usage.periodStart(f, utc))
        assertEquals(20261208, Usage.periodStart(f, utc, 1))
        assertEquals(20261110, Usage.periodStart(f, utc, -1))
    }

    @Test
    fun `cleanup lists what nlbwmon deletes as it starts`() {
        val utc = RouterDay(1_796_472_000L, 0, LocalDate.of(2026, 12, 5))
        val files = listOf(20261201, 20261101, 20261005, 20261004, 20261001, 20250101).map { NlbwFile(it, "$it.db.gz", 100) }
        val daily = NlbwInterval.Fixed(LocalDate.of(2026, 12, 5), 1)
        assertEquals(listOf(20261004, 20261001, 20250101), Usage.cleanup(files, daily, "62", utc).map { it.stamp })
        assertTrue(Usage.cleanup(files, daily, "0", utc).isEmpty())
        assertEquals(listOf(20250101), Usage.cleanup(files, NlbwInterval.Monthly(1), "10", utc).map { it.stamp })
    }

    // ---- one read ----

    private fun section(name: String, body: String) = "${Commands.SECTION} $name\n$body\n"

    private fun read(
        interval: String,
        files: Map<Int, String>,
        now: String,
        fs: String = "tmpfs 247520 3260 244260 1% /tmp",
        clock: RouterDay = ist,
    ): String = buildString {
        append(section("bin", "/usr/sbin/nlbw"))
        append(section("uci", "nlbwmon.@nlbwmon[0]=nlbwmon\nnlbwmon.@nlbwmon[0].database_interval='$interval'\nnlbwmon.@nlbwmon[0].database_directory='/var/lib/nlbwmon'"))
        append(section("changes", ""))
        append(
            section(
                "service",
                """{"nlbwmon":{"instances":{"instance1":{"running":true,"pid":2210,"command":["/usr/sbin/nlbwmon","-o","/var/lib/nlbwmon","-i","24h","-G","10","-I","$interval"]}}}}""",
            )
        )
        append(section("clock", "${clock.epoch} ${if (clock.offsetSeconds < 0) "-" else "+"}%02d%02d ${clock.today}".format(Math.abs(clock.offsetSeconds) / 3600, Math.abs(clock.offsetSeconds) / 60 % 60)))
        append(section("dir", "/var/lib/nlbwmon"))
        append(section("fs", fs))
        append(section("etc", "overlayfs:/overlay 7744 1036 6708 13% /"))
        append(section("count", "${files.size}"))
        append(section("files", files.keys.sortedDescending().joinToString("\n") { "$it.db.gz 4100" }))
        append(section("now", now))
        files.forEach { (st, body) -> append(section("t$st", body)) }
    }

    private val tv = "54:60:09:2c:8a:11"
    private val phone = "aa:5c:1e:88:04:2b"

    @Test
    fun `a read parses into the state`() {
        val s = Usage.state(read("1", mapOf(20261101 to csv(Triple(tv, 100, 10))), csv(Triple(phone, 5, 1))))
        assertTrue(s.installed)
        assertTrue(s.running)
        assertEquals(2210, s.pid)
        assertEquals("1", s.arg("-I"))
        assertEquals(ist, s.clock)
        assertEquals(true, s.inRam)
        assertEquals(6708L, s.flashFreeKb)
        assertEquals(listOf(NlbwFile(20261101, "20261101.db.gz", 4100)), s.files)
        assertEquals(listOf(UsageHost(phone, 5, 1)), s.current!!.hosts)
        assertEquals(listOf(UsageHost(tv, 100, 10)), s.past[20261101]!!.hosts)
        assertEquals(UsageSwitches(daily = false, flash = false), Usage.switches(s))
        assertTrue(Usage.runsWith(s))
    }

    @Test
    fun `no nlbwmon and nlbwmon not running`() {
        val none = Usage.state(section("bin", "") + section("uci", "") + section("clock", "1 +0000 2026-12-05"))
        assertFalse(none.installed)
        assertFalse(none.config.present)
        assertNull(none.current)
        val down = Usage.state(
            section("bin", "/usr/sbin/nlbw") + section("service", "{}") +
                section("now", "Error while processing command: Connection refused")
        )
        assertFalse(down.running)
        assertEquals("Error while processing command: Connection refused", down.current!!.error?.en())
    }

    @Test
    fun `monthly mode - this period is memory plus leftover days, last is the previous file, no today`() {
        val s = Usage.state(
            read(
                "1",
                mapOf(
                    20261201 to csv(Triple(tv, 1, 1)), // the current period's last commit: memory has it
                    20261203 to csv(Triple(tv, 30, 3)), // a day file left from daily periods
                    20261101 to csv(Triple(tv, 300, 30), Triple(phone, 50, 5)),
                    20261001 to csv(Triple(tv, 999, 99)),
                ),
                csv(Triple(tv, 100, 10)),
            )
        )
        assertNull(Usage.view(s, UsageRange.TODAY))
        val now = Usage.view(s, UsageRange.THIS)!!
        assertEquals(20261201, now.from)
        assertEquals(20261231, now.to)
        assertEquals(130L, now.down)
        assertTrue(now.live)
        assertNull(now.bars)
        val last = Usage.view(s, UsageRange.LAST)!!
        assertEquals(20261101 to 20261130, last.from to last.to)
        assertEquals(listOf(tv, phone), last.hosts.map { it.mac })
        assertEquals(385L, last.total)
        assertFalse(last.live)
        assertNull(Usage.periodBase(s))
        assertEquals("1 – 30 Nov · 30 days", Usage.rangeLabel(last.from, last.to).en())
    }

    /** Dates are in the strings' language, not the build machine's or the phone's (#18). */
    @Test
    fun `a day label is in the strings' language whatever the default locale`() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.FRENCH)
            assertEquals("30 Nov", Usage.dayLabel(20261130))
            assertEquals("Wed 2 Dec", com.vivekkaushik.wrtpulse.text.TextDates.pattern("EEE d MMM").format(LocalDate.of(2026, 12, 2)))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun `daily mode - bars per day, a pre-switch month as a block, unread files left out`() {
        val s = Usage.state(
            read(
                "2026-12-03/1",
                mapOf(
                    20261204 to csv(Triple(tv, 40, 4)),
                    20261203 to csv(Triple(tv, 30, 3), Triple(phone, 7, 1)),
                    20261201 to csv(Triple(tv, 200, 20)), // monthly, written as nlbwmon stopped on the 3rd
                    20261102 to "Error while processing command: Invalid argument",
                    20261101 to csv(Triple(tv, 3000, 300)),
                ),
                csv(Triple(tv, 10, 1)),
            )
        )
        val today = Usage.view(s, UsageRange.TODAY)!!
        assertEquals(20261205 to 20261205, today.from to today.to)
        assertEquals(11L, today.total)
        val month = Usage.view(s, UsageRange.THIS)!!
        assertEquals(20261201 to 20261205, month.from to month.to)
        assertEquals(10L + 40 + 30 + 7 + 200, month.down)
        assertEquals(listOf(UsageBlock(20261201, 200, 20)), month.blocks)
        val bars = month.bars!!
        assertEquals(5, bars.size)
        assertNull(bars[0].total) // 1 Dec: inside the monthly block
        assertNull(bars[1].total)
        assertEquals(41L, bars[2].total)
        assertEquals(44L, bars[3].total)
        assertEquals(11L, bars[4].total)
        assertTrue(month.missing.isEmpty())
        val last = Usage.view(s, UsageRange.LAST)!!
        assertEquals(3300L, last.total)
        // November has files for the 1st and 2nd only: the rest are unknown, not zero.
        assertNull(last.bars!![5].total)
        assertTrue(last.missing.isEmpty()) // before the first daily day (3 Dec): the old interval's
        assertEquals(setOf(20261102), last.unread.keys)
        assertEquals(30, last.bars!!.size)
        // Per device: only the phone's days.
        val phoneMonth = Usage.view(s, UsageRange.THIS, phone)!!
        assertEquals(8L, phoneMonth.total)
        assertEquals(8L, phoneMonth.bars!![2].total)
        // The Clients strip adds the month's earlier days to today's counters.
        assertEquals(mapOf(tv to UsageHost(tv, 270, 27), phone to UsageHost(phone, 7, 1)), Usage.periodBase(s))
        assertEquals(listOf(20261205, 20261204, 20261203, 20261201, 20261101), Usage.history(s, tv).map { it.first })
    }

    @Test
    fun `days and periods with no file are missing, not zero`() {
        val s = Usage.state(
            read("2026-11-20/1", mapOf(20261204 to csv(Triple(tv, 4, 0)), 20261202 to csv(Triple(tv, 2, 0))), csv(Triple(tv, 5, 0)))
        )
        val month = Usage.view(s, UsageRange.THIS)!!
        assertEquals(listOf(20261201, 20261203), month.missing)
        assertEquals(listOf(null, 2L, null, 4L, 5L), month.bars!!.map { it.total })
        assertEquals(11L, month.total)
        val monthly = Usage.state(read("1", emptyMap(), csv(Triple(tv, 5, 0))))
        assertEquals(listOf(20261101), Usage.view(monthly, UsageRange.LAST)!!.missing)
        assertTrue(Usage.view(monthly, UsageRange.THIS)!!.missing.isEmpty())
    }

    @Test
    fun `the demo reads as the design draws it`() {
        val s = Demo.usage
        assertTrue(s.installed)
        assertTrue(Usage.isDaily(Usage.parseInterval(s.config.effectiveInterval)))
        val last = Usage.view(s, UsageRange.LAST)!!
        assertEquals(30, last.bars!!.size)
        assertEquals(14, last.hosts.size)
        assertEquals("living-room-tv", Demo.usageNames[last.hosts.first().mac]!!.name)
        assertTrue(Demo.usageNames.getValue("54:ee:75:12:aa:03").offline)
        assertNotNull(Usage.view(s, UsageRange.TODAY))
    }

    // ---- the switches ----

    @Test
    fun `switch ops and what the review says`() {
        val s = Usage.state(read("1", mapOf(20261101 to csv(Triple(tv, 1, 1)), 20260901 to csv()), csv()))
        assertEquals(
            listOf(
                "set nlbwmon.@nlbwmon[0].database_interval='2026-12-05/1'",
                "set nlbwmon.@nlbwmon[0].database_generations='62'",
                "set nlbwmon.@nlbwmon[0].database_directory='/etc/nlbwmon'",
            ),
            Usage.ops(s, UsageSwitches(daily = true, flash = true)),
        )
        assertTrue(Usage.ops(s, UsageSwitches(daily = false, flash = false)).isEmpty())
        val notes = reviewNotes(s, UsageSwitches(true, true), UsageSwitches(false, false), ist).joinToString("\n") { it.en() }
        assertTrue(notes, notes.contains("as 2026-12-01"))
        assertTrue(notes, notes.contains("2026-10-04 or earlier: 1 here (2026-09-01)"))
        assertTrue(notes, notes.contains("to /etc/nlbwmon; /etc has 6 MB free"))
        val flash = Usage.state(read("2026-12-01/1", emptyMap(), csv(), fs = "overlayfs:/overlay 7744 1036 6708 13% /"))
        assertEquals(UsageSwitches(daily = true, flash = true), Usage.switches(flash))
        assertEquals(
            listOf(
                "set nlbwmon.@nlbwmon[0].database_interval='1'",
                "set nlbwmon.@nlbwmon[0].database_generations='10'",
                "set nlbwmon.@nlbwmon[0].database_directory='/var/lib/nlbwmon'",
            ),
            Usage.ops(flash, UsageSwitches(daily = false, flash = false)),
        )
    }

    @Test
    fun `apply takes only the three options and their values`() {
        val good = listOf(
            "set nlbwmon.@nlbwmon[0].database_interval='2026-12-05/1'",
            "set nlbwmon.@nlbwmon[0].database_generations='62'",
            "set nlbwmon.@nlbwmon[0].database_directory='/etc/nlbwmon'",
        )
        val cmd = Commands.usageApply(good)
        assertTrue(cmd.contains("uci commit nlbwmon && {"))
        assertTrue(cmd.contains("/etc/init.d/nlbwmon stop"))
        for (bad in listOf(
            "set nlbwmon.@nlbwmon[0].database_directory='/tmp/x'",
            "set nlbwmon.@nlbwmon[0].database_directory='/etc/nlbwmon';reboot",
            "set nlbwmon.@nlbwmon[0].database_directory='/etc/nlbwmon'\nreboot",
            "set nlbwmon.@nlbwmon[0].database_interval='1;reboot'",
            "set nlbwmon.@nlbwmon[0].database_interval='2026-12-05/14'",
            "set nlbwmon.@nlbwmon[0].database_interval='\$(reboot)/1'",
            "set nlbwmon.@nlbwmon[0].database_generations='0'",
            "set nlbwmon.@nlbwmon[0].commit_interval='1s'",
            "set network.lan.ipaddr='1.2.3.4'",
            "delete nlbwmon.@nlbwmon[0]",
        )) {
            val refused = runCatching { Commands.usageApply(listOf(bad)) }.isFailure
            assertTrue("accepted: $bad", refused)
        }
        assertTrue(runCatching { Commands.usageApply(emptyList()) }.isFailure)
        assertEquals("nlbw -c csv -g mac -t 2026-11-01", Commands.usageReadAt(20261101))
        assertTrue(runCatching { Commands.usageReadAt(99_999_999) }.isFailure)
        assertNull(Usage.fileStamp("20261101.db.gz;reboot"))
        assertNull(Usage.fileStamp("\$(reboot).db"))
        assertNull(Usage.fileStamp("19991231.db"))
        assertEquals(20261101, Usage.fileStamp("20261101.db"))
    }

    // ---- the commands, run in sh against stubs ----

    private fun shells(): List<Boolean> = listOf(false) + if (File(BUSYBOX).canExecute()) listOf(true) else emptyList()

    private class Ran(val exit: Int, val out: String, val err: String)

    /**
     * Runs [script] with uci, nlbw, ubus, pidof and the init script stubbed in [dir]. uci keeps
     * its options in a file: `get` reads it, `batch` writes `set` lines into it. nlbw logs its
     * arguments and prints a CSV with the -t date as the MAC's last byte.
     */
    private fun run(script: String, dir: File, busybox: Boolean): Ran {
        assumeTrue("needs a POSIX sh", File("/bin/sh").canExecute())
        val bin = File(dir, "bin").apply { mkdirs() }
        fun stub(name: String, body: String) = File(bin, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
        val opts = File(dir, "uci.opts")
        if (!opts.exists()) opts.writeText("")
        stub(
            "uci",
            """
            [ "${'$'}1" = -q ] && shift
            case "${'$'}1" in
              get) grep -F "${'$'}2=" '${opts.path}' | tail -n 1 | sed 's/^[^=]*=//' ;;
              batch) while read -r l; do case "${'$'}l" in set\ *) k=${'$'}{l#set }; echo "${'$'}{k%%=*}=${'$'}(echo "${'$'}{k#*=}" | tr -d "'")" >> '${opts.path}';; esac; done ;;
              set) [ -e '${File(dir, "set.fails").path}' ] && exit 1; echo "${'$'}2" >> '${opts.path}' ;;
              commit) echo commit >> '${File(dir, "uci.log").path}' ;;
              show) cat '${opts.path}' ;;
            esac
            """.trimIndent(),
        )
        stub("nlbw", "echo \"${'$'}*\" >> '${File(dir, "nlbw.log").path}'\nprintf '\"mac\"\\t\"rx_bytes\"\\t\"tx_bytes\"\\n\"aa:bb:cc:dd:ee:01\"\\t10\\t1\\n'")
        stub("ubus", "echo '{}'")
        stub("pidof", "exit 1")
        val init = File(dir, "nlbwmon.init").apply {
            writeText("#!/bin/sh\necho \"${'$'}1\" >> '${File(dir, "init.log").path}'\n"); setExecutable(true)
        }
        val s = script.replace(Commands.NLBW_INIT, init.path)
        assertFalse(s, s.contains("/etc/init.d"))
        val shell = if (busybox) listOf(BUSYBOX, "sh", "-c") else listOf("/bin/sh", "-c")
        val proc = ProcessBuilder(shell + s).apply {
            directory(dir)
            environment()["PATH"] = bin.path + ":" + System.getenv("PATH")
        }.start()
        val out = proc.inputStream.bufferedReader().readText()
        val err = proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(30, TimeUnit.SECONDS))
        return Ran(proc.exitValue(), out, err)
    }

    @Test
    fun `the read lists period files only and asks nlbw for each by its date`() {
        for (busybox in shells()) {
            val dir = tmp.newFolder()
            val db = File(dir, "db").apply { mkdirs() }
            listOf("20261101.db.gz", "20261203.db", "20261202.db.gz", "0.db", "notes.txt", "20261104.db.gz;touch pwned", "\$(touch pwned).db")
                .forEach { File(db, it).writeText("x".repeat(10)) }
            File(dir, "uci.opts").writeText("nlbwmon.@nlbwmon[0].database_directory=${db.path}\n")
            val r = run(Commands.USAGE_STATE, dir, busybox)
            assertEquals(r.err, 0, r.exit)
            assertFalse(File(dir, "pwned").exists())
            val s = Usage.state(r.out)
            assertEquals(listOf(20261203, 20261202, 20261101), s.files.map { it.stamp })
            assertEquals(3, s.fileCount)
            assertEquals(10L, s.files[0].bytes)
            assertEquals(db.path, s.directory)
            assertNotNull(s.clock)
            assertEquals(listOf(20261203, 20261202, 20261101), s.past.keys.sortedDescending())
            assertEquals(listOf(UsageHost("aa:bb:cc:dd:ee:01", 10, 1)), s.current!!.hosts)
            assertEquals(
                listOf("-c csv -g mac", "-c csv -g mac -t 2026-12-03", "-c csv -g mac -t 2026-12-02", "-c csv -g mac -t 2026-11-01"),
                File(dir, "nlbw.log").readLines(),
            )
        }
    }

    @Test
    fun `apply moves the files to the new directory, keeping a newer copy there`() {
        for (busybox in shells()) {
            val dir = tmp.newFolder()
            val old = File(dir, "ram").apply { mkdirs() }
            val new = File(dir, "flash").apply { mkdirs() }
            File(old, "20261101.db.gz").writeText("nov")
            File(old, "20261201.db.gz").apply { writeText("dec-old"); setLastModified(1_000_000_000_000L) }
            File(new, "20261201.db.gz").apply { writeText("dec-newer"); setLastModified(1_700_000_000_000L) }
            File(old, "keep.txt").writeText("not a period")
            File(dir, "uci.opts").writeText("nlbwmon.@nlbwmon[0].database_directory=${old.path}\n")
            val ops = listOf(
                "set nlbwmon.@nlbwmon[0].database_interval='2026-12-05/1'",
                "set nlbwmon.@nlbwmon[0].database_directory='${Usage.FLASH_DIR}'",
            )
            val script = Commands.usageApply(ops).replace(Usage.FLASH_DIR, new.path)
            val r = run(script, dir, busybox)
            assertEquals(r.err, 0, r.exit)
            assertEquals(listOf("stop", "start"), File(dir, "init.log").readLines())
            assertEquals("nov", File(new, "20261101.db.gz").readText())
            assertEquals("dec-newer", File(new, "20261201.db.gz").readText())
            assertFalse(File(new, "keep.txt").exists())
            assertTrue(r.out, r.out.contains("${Commands.USAGE_COPIED} 20261101.db.gz"))
            assertFalse(r.out, r.out.contains(Commands.USAGE_COPY_FAILED))
            assertTrue(File(dir, "uci.opts").readText().contains("database_interval=2026-12-05/1"))
        }
    }

    @Test
    fun `a failed copy puts the directory back and nlbwmon starts on the old one`() {
        for (busybox in shells()) {
            val dir = tmp.newFolder()
            val old = File(dir, "ram").apply { mkdirs() }
            val new = File(dir, "flash").apply { mkdirs() }
            File(old, "20261101.db.gz").writeText("nov")
            File(old, "20261201.db.gz").writeText("dec")
            File(old, "20261203.db").writeText("current")
            File(dir, "uci.opts").writeText("nlbwmon.@nlbwmon[0].database_directory=${old.path}\n")
            // The second file can't be written (busybox sh runs its own cp, so no stub): an
            // older, read-only copy is in the way, as a full /etc would stop it.
            File(new, "20261201.db.gz").apply { writeText("old"); setLastModified(1_000_000_000_000L); setWritable(false) }
            val script = Commands.usageApply(listOf("set nlbwmon.@nlbwmon[0].database_directory='${Usage.FLASH_DIR}'"))
                .replace(Usage.FLASH_DIR, new.path)
            val r = run(script, dir, busybox)
            assertEquals(r.err, 0, r.exit)
            // Newest first: the current period went first, then the copy stopped at the failure.
            val lines = r.out.lines().filter { it.startsWith("wrtpulse-") }
            assertEquals(
                listOf(
                    "${Commands.USAGE_COPIED} 20261203.db",
                    "${Commands.USAGE_COPY_FAILED} 20261201.db.gz",
                    "${Commands.USAGE_ROLLED_BACK} ${old.path}",
                ),
                lines,
            )
            // Nothing is left in the new directory, uci points at the old one again, and
            // nlbwmon was started (on it) after the stop.
            assertEquals(emptyList<String>(), new.list()!!.toList())
            assertEquals(old.path, File(dir, "uci.opts").readLines().last().substringAfter('='))
            assertEquals(listOf("stop", "start"), File(dir, "init.log").readLines())
            assertEquals("current", File(old, "20261203.db").readText())
        }
    }

    @Test
    fun `a rollback that can't set the old directory back says so`() {
        for (busybox in shells()) {
            val dir = tmp.newFolder()
            val old = File(dir, "ram").apply { mkdirs() }
            val new = File(dir, "flash").apply { mkdirs() }
            File(old, "20261201.db.gz").writeText("dec")
            File(old, "20261203.db").writeText("current")
            File(dir, "uci.opts").writeText("nlbwmon.@nlbwmon[0].database_directory=${old.path}\n")
            File(new, "20261201.db.gz").apply { writeText("old"); setLastModified(1_000_000_000_000L); setWritable(false) }
            File(dir, "set.fails").writeText("")
            val script = Commands.usageApply(listOf("set nlbwmon.@nlbwmon[0].database_directory='${Usage.FLASH_DIR}'"))
                .replace(Usage.FLASH_DIR, new.path)
            val r = run(script, dir, busybox)
            assertEquals(r.err, 0, r.exit)
            assertEquals(
                listOf(
                    "${Commands.USAGE_COPIED} 20261203.db",
                    "${Commands.USAGE_COPY_FAILED} 20261201.db.gz",
                    "${Commands.USAGE_ROLLBACK_FAILED} ${old.path}",
                ),
                r.out.lines().filter { it.startsWith("wrtpulse-") },
            )
            // What it had copied is gone either way, and nlbwmon is started again.
            assertFalse(File(new, "20261203.db").exists())
            assertEquals(listOf("stop", "start"), File(dir, "init.log").readLines())
        }
    }

    @Test
    fun `a directory that can't be made is named in the failure`() {
        for (busybox in shells()) {
            val dir = tmp.newFolder()
            val old = File(dir, "ram").apply { mkdirs() }
            File(old, "20261203.db").writeText("current")
            // A file where the directory should go: mkdir -p fails.
            val new = File(dir, "flash").apply { writeText("in the way") }
            File(dir, "uci.opts").writeText("nlbwmon.@nlbwmon[0].database_directory=${old.path}\n")
            val script = Commands.usageApply(listOf("set nlbwmon.@nlbwmon[0].database_directory='${Usage.FLASH_DIR}'"))
                .replace(Usage.FLASH_DIR, new.path)
            val r = run(script, dir, busybox)
            assertEquals(
                listOf("${Commands.USAGE_COPY_FAILED} ${new.path}", "${Commands.USAGE_ROLLED_BACK} ${old.path}"),
                r.out.lines().filter { it.startsWith("wrtpulse-") },
            )
        }
    }

    @Test
    fun `apply without a directory change copies nothing and still restarts`() {
        for (busybox in shells()) {
            val dir = tmp.newFolder()
            File(dir, "uci.opts").writeText("")
            val r = run(Commands.usageApply(listOf("set nlbwmon.@nlbwmon[0].database_interval='1'")), dir, busybox)
            assertEquals(r.err, 0, r.exit)
            assertEquals(listOf("stop", "start"), File(dir, "init.log").readLines())
            assertFalse(r.out.contains(Commands.USAGE_COPIED))
        }
    }

    companion object {
        const val BUSYBOX = "/usr/bin/busybox"
    }
}
