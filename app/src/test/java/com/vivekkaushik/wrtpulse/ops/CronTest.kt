package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.data.Demo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

class CronTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val wifiOff = "uci set wireless.wrtpulse_guest.disabled=1 && uci commit wireless && wifi reload"
    private val wifiOn = "uci set wireless.wrtpulse_guest.disabled=0 && uci commit wireless && wifi reload"

    // ---- reading ----

    @Test
    fun `an app line, a switched-off one, and lines that only look like ours`() {
        val l = Cron.parseLine("0 4 * * * ${Cron.REBOOT_COMMAND} # wrtpulse:s1")
        assertEquals("s1", l.tag)
        assertEquals(Cron.REBOOT_COMMAND, l.command)
        assertFalse(l.commented)

        val off = Cron.parseLine("#0 4 * * * ${Cron.REBOOT_COMMAND} # wrtpulse:s1")
        assertEquals("s1", off.tag)
        assertTrue(off.commented)
        assertEquals("4", off.hour)

        // Not ours: an id the app doesn't write, a tag in the middle, the mesh watch, a comment.
        assertNull(Cron.parseLine("0 1 * * * echo hi # wrtpulse:Backup").tag)
        assertNull(Cron.parseLine("0 1 * * * echo '# wrtpulse:s1' > /tmp/x").tag)
        assertNull(Cron.parseLine("* * * * * /usr/bin/wrtpulse-meshwatch").tag)
        assertEquals("/usr/bin/wrtpulse-meshwatch", Cron.parseLine("* * * * * /usr/bin/wrtpulse-meshwatch").command)
        assertNull(Cron.parseLine("# a note # wrtpulse:s1").command)
        assertNull(Cron.parseLine("MAILTO=root").command)
        assertNull(Cron.parseLine("").command)
        // A line cron reads but this screen doesn't is kept apart, to be shown as it is.
        assertTrue(Cron.parseLine("@reboot /root/start.sh").unparsed)
        assertFalse(Cron.parseLine("# @reboot x").unparsed)
        val odd = Cron.state("${Commands.SECTION} crontab\n@reboot /root/start.sh\n0 3 * * 0 /root/x.sh\n${Commands.SECTION} cron\npresent")
        assertEquals(listOf("@reboot /root/start.sh", "0 3 * * 0 /root/x.sh"), odd.others.map { it.line.raw })
        assertEquals(2, odd.jobLines)
        // A CRLF line still reads.
        assertEquals("/root/x.sh", Cron.parseLine("0 3 * * 0 /root/x.sh\r").command)
    }

    @Test
    fun `the demo crontab - two jobs, the backup as other, the mesh watch as this app's`() {
        val s = Demo.cron
        assertEquals(5, s.lines.size)
        assertEquals(5, s.jobLines)
        assertTrue(s.running && s.enabled && s.initPresent && s.fileExists)
        assertEquals(LocalDateTime.of(2026, 12, 5, 20, 41), s.routerNow)
        assertEquals("Asia/Kolkata", s.zonename)
        assertEquals(2, s.jobs.size)
        val reboot = s.jobs[0]
        assertEquals(CronAction.REBOOT, reboot.action)
        assertEquals("04:00", reboot.at)
        assertEquals(7, reboot.days.size)
        val wifi = s.jobs[1]
        assertEquals(CronAction.WIFI_OFF, wifi.action)
        assertEquals("wrtpulse_guest", wifi.target)
        assertEquals("23:00", wifi.at)
        assertEquals("06:00", wifi.until)
        assertEquals("every day · 23:00–06:00", Cron.summary(wifi).en())
        assertEquals("0 23 * * * · 0 6 * * *", Cron.expression(wifi))
        assertEquals(2, s.others.size)
        assertFalse(s.others[0].mine)
        assertTrue(s.others[1].mine)
        assertTrue(s.others[1].note.en().contains("Mesh"))
        // Four named sections and two radios; no mesh link offered.
        assertEquals(listOf("Casa", "Casa", "Casa-Guest", "Casa-IoT", "radio 2g", "radio 5g"), s.targets.map { it.display.en() })
    }

    @Test
    fun `a mesh link and an unnamed section are not offered`() {
        val t = Cron.targets(
            Parsers.uciShow(
                """
                wireless.radio0=wifi-device
                wireless.@wifi-iface[0]=wifi-iface
                wireless.@wifi-iface[0].ssid='Old'
                wireless.wrtpulse_mesh=wifi-iface
                wireless.wrtpulse_mesh.mode='mesh'
                wireless.guest=wifi-iface
                wireless.guest.ssid='G'
                wireless.guest.disabled='1'
                """.trimIndent()
            )
        )
        assertEquals(listOf("guest", "radio0"), t.map { it.section })
        assertTrue(t[0].disabled)
    }

    @Test
    fun `a job whose lines aren't whole stays with the other lines`() {
        val s = Cron.state(
            "${Commands.SECTION} crontab\n" +
                "0 23 * * * $wifiOff # wrtpulse:s2-off\n" +
                "0 5 * * * echo mine # wrtpulse:s3\n" +
                "${Commands.SECTION} cron\npresent\n"
        )
        assertTrue(s.jobs.isEmpty())
        assertEquals(2, s.others.size)
        assertTrue(s.others.all { it.mine })
        assertEquals("s4", Cron.nextId(s.lines))
    }

    // ---- days ----

    @Test
    fun `days map to cron's numbers with Sunday as 0`() {
        assertEquals("*", Cron.dowField(Schedules.DAYS.toSet()))
        assertEquals("1,2,3,4,5", Cron.dowField(setOf("Mon", "Tue", "Wed", "Thu", "Fri")))
        assertEquals("0,6", Cron.dowField(setOf("Sun", "Sat")))
        assertEquals(setOf("Sun", "Sat"), Cron.daysOf("0,6"))
        assertEquals(setOf("Sun"), Cron.daysOf("7"))
        assertEquals(setOf("Mon", "Tue", "Wed", "Thu", "Fri"), Cron.daysOf("1-5"))
        assertNull(Cron.daysOf("mon"))
        assertNull(Cron.daysOf("5-1"))
        assertEquals(setOf("Sat", "Mon"), Cron.nextDays(setOf("Fri", "Sun")))
    }

    // ---- lines ----

    @Test
    fun `a reboot is one line that waits past its minute`() {
        val lines = Cron.lines(CronDraft(CronAction.REBOOT, from = "04:00"), "s1")
        assertEquals(listOf("0 4 * * * sleep 70 && touch /etc/banner && reboot # wrtpulse:s1"), lines)
        assertEquals("s1", Cron.parseLine(lines[0]).tag)
    }

    @Test
    fun `a window past midnight comes back on the next mornings`() {
        val d = CronDraft(CronAction.WIFI_OFF, "wrtpulse_guest", setOf("Fri", "Sat"), "23:30", "06:05")
        assertEquals(
            listOf(
                "30 23 * * 5,6 $wifiOff # wrtpulse:s7-off",
                "5 6 * * 0,6 $wifiOn # wrtpulse:s7-on",
            ),
            Cron.lines(d, "s7"),
        )
        assertEquals("→ off at 23:30, back on at 06:05 the next morning", Cron.explain(d).en())
    }

    @Test
    fun `a window inside one day comes back on the same days`() {
        val d = CronDraft(CronAction.WIFI_OFF, "radio1", setOf("Mon"), "01:00", "06:00")
        assertEquals(
            listOf(
                "0 1 * * 1 uci set wireless.radio1.disabled=1 && uci commit wireless && wifi reload # wrtpulse:s1-off",
                "0 6 * * 1 uci set wireless.radio1.disabled=0 && uci commit wireless && wifi reload # wrtpulse:s1-on",
            ),
            Cron.lines(d, "s1"),
        )
    }

    @Test
    fun `the written lines read back as the same job`() {
        val d = CronDraft(CronAction.WIFI_OFF, "wrtpulse_guest", setOf("Sun", "Mon"), "22:00", "07:00")
        val s = Cron.state("${Commands.SECTION} crontab\n" + Cron.lines(d, "s2").joinToString("\n") + "\n${Commands.SECTION} cron\npresent\n")
        val job = s.jobs.single()
        assertEquals(setOf("Sun", "Mon"), job.days)
        assertEquals("22:00", job.at)
        assertEquals("07:00", job.until)
        assertEquals("wrtpulse_guest", job.target)
    }

    // ---- what a user's value can't do ----

    @Test
    fun `no section, time or id that isn't plain reaches a line`() {
        listOf("guest;reboot", "guest\nreboot", "\$(reboot)", "guest reboot", "guest'", "a.b", "").forEach {
            assertThrows(it) { Cron.wifiCommand(it, off = true) }
        }
        listOf("4:00", "24:00", "04:60", "04:00; reboot", "04:00\n").forEach {
            assertThrows(it) { Cron.line(it, setOf("Mon"), "true", "s1") }
        }
        listOf("s1; reboot", "S1", "s1-up", "s1\n", "x1").forEach {
            assertThrows(it) { Cron.line("04:00", setOf("Mon"), "true", it) }
        }
        assertThrows("newline") { Cron.line("04:00", setOf("Mon"), "true\nreboot", "s1") }
        assertThrows("no days") { Cron.line("04:00", emptySet(), "true", "s1") }
        assertThrows("a day name") { Cron.line("04:00", setOf("Funday"), "true", "s1") }
        // The command builders take only ids and tagged one-line lines without a quote.
        assertThrows("quote") { Commands.cronAdd(listOf("0 4 * * * echo 'x' # wrtpulse:s1")) }
        assertThrows("untagged") { Commands.cronAdd(listOf("0 4 * * * reboot")) }
        assertThrows("id") { Commands.cronDelete(listOf("s1'; reboot; '")) }
        assertThrows("id") { Commands.cronSetEnabled(listOf("s1/d; s/.*/x/"), on = false) }
    }

    @Test
    fun `a draft with a network the router doesn't name is refused`() {
        val s = Demo.cron
        assertEquals(emptyList<UiText>(), Cron.problems(CronDraft(CronAction.WIFI_OFF, "wrtpulse_guest", from = "23:00", to = "06:00"), s))
        assertEquals(1, Cron.problems(CronDraft(CronAction.WIFI_OFF, "guest;reboot", from = "23:00", to = "06:00"), s).size)
        assertEquals(1, Cron.problems(CronDraft(CronAction.WIFI_OFF, null, from = "23:00", to = "06:00"), s).size)
        assertEquals(1, Cron.problems(CronDraft(CronAction.WIFI_OFF, "iot", from = "23:00", to = "23:00"), s).size)
        assertEquals(1, Cron.problems(CronDraft(CronAction.REBOOT, days = emptySet()), s).size)
        assertTrue(Cron.warnings(CronDraft(CronAction.REBOOT), s).single().en().contains("reboot job already"))
        // Casa is on both radios as two sections: the window takes only the one picked.
        val twin = Cron.warnings(CronDraft(CronAction.WIFI_OFF, "default_radio0", from = "23:00", to = "06:00"), s)
        assertTrue(twin.toString(), twin.single().en().startsWith("Casa is also on radio1 (default_radio1)."))
    }

    // ---- when ----

    @Test
    fun `next run on the router's clock`() {
        val s = Demo.cron
        val now = LocalDateTime.of(2026, 12, 5, 20, 41) // a Saturday
        val reboot = Cron.next(s.jobs[0], now)!!
        assertEquals(LocalDateTime.of(2026, 12, 6, 4, 0), reboot.at)
        val wifi = Cron.next(s.jobs[1], now)!!
        assertEquals(CronMove.OFF, wifi.what)
        assertEquals(LocalDateTime.of(2026, 12, 5, 23, 0), wifi.at)
        assertFalse(Cron.inWindow(s.jobs[1], now))
        assertTrue(Cron.inWindow(s.jobs[1], LocalDateTime.of(2026, 12, 6, 2, 0)))
        // At the minute itself, it's this minute.
        assertEquals(LocalDateTime.of(2026, 12, 5, 23, 0), Cron.next(s.jobs[1], LocalDateTime.of(2026, 12, 5, 23, 0, 30))!!.at)
        // Weekdays only, asked on a Saturday: Monday.
        val weekdays = Cron.parseLine(Cron.line("04:00", setOf("Mon", "Tue", "Wed", "Thu", "Fri"), Cron.REBOOT_COMMAND, "s9"))
        assertEquals(LocalDateTime.of(2026, 12, 7, 4, 0), Cron.nextRun(weekdays, now))
        // A switched-off job has no next run.
        assertNull(Cron.next(s.jobs[0].copy(enabled = false), now))
    }

    @Test
    fun `a draft drawn around now says it is inside the window`() {
        val d = CronDraft(CronAction.WIFI_OFF, "wrtpulse_guest", from = "20:00", to = "06:00")
        assertTrue(Cron.inWindow(d, LocalDateTime.of(2026, 12, 5, 20, 41)))
        assertFalse(Cron.inWindow(d, LocalDateTime.of(2026, 12, 5, 19, 41)))
    }

    // ---- the writes, in sh, against a temp crontab ----

    /** Comments, a blank line, an env line, a CRLF line, the mesh watch, lookalikes, and no final newline. */
    private val fixture = listOf(
        "# m h dom mon dow command",
        "MAILTO=\"\"",
        "",
        "0 3 * * 0 /root/backup-config.sh",
        "*/5 * * * * /usr/bin/wrtpulse-meshwatch",
        "15 2 * * * echo '# wrtpulse:s1' >/tmp/lookalike",
        "30 1 * * * /root/crlf.sh\r",
        "0 1 * * * echo # wrtpulse:s10",
        "#0 2 * * * /root/commented-out.sh",
    ).joinToString("\n") // no trailing newline

    private class Ran(val exit: Int, val out: String, val err: String)

    private fun shells(): List<Boolean> = listOf(false) + if (File(BUSYBOX).canExecute()) listOf(true) else emptyList()

    /** Runs [script] with the crontab and init script swapped for temp ones. Busybox's sed in the busybox run. */
    private fun run(script: String, crontab: File, busybox: Boolean): Ran {
        val dir = crontab.parentFile!!
        val bin = File(dir, "bin").apply { mkdirs() }
        File(bin, "sed").apply {
            if (busybox) writeText("#!/bin/sh\nexec $BUSYBOX sed \"\$@\"\n") else writeText("#!/bin/sh\nexec /bin/sed \"\$@\"\n")
            setExecutable(true)
        }
        val log = File(dir, "init.log")
        val init = File(dir, "cron.init").apply { writeText("#!/bin/sh\necho \"\$1\" >> '${log.path}'\n"); setExecutable(true) }
        val s = script.replace(Cron.CRONTAB, crontab.path).replace(Cron.INIT, init.path)
        assertFalse(s, s.contains("/etc/crontabs") || s.contains("/etc/init.d"))
        assumeTrue("needs a POSIX sh", File("/bin/sh").canExecute())
        val shell = if (busybox) listOf(BUSYBOX, "sh", "-c") else listOf("/bin/sh", "-c")
        val proc = ProcessBuilder(shell + s).apply {
            directory(dir)
            environment()["PATH"] = bin.path + ":" + System.getenv("PATH")
        }.start()
        val out = proc.inputStream.bufferedReader().readText()
        val err = proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(20, TimeUnit.SECONDS))
        return Ran(proc.exitValue(), out, err)
    }

    private fun crontab(text: String): File {
        val dir = tmp.newFolder()
        return File(File(dir, "crontabs").apply { mkdirs() }, "root").apply { writeText(text) }
    }

    /** Every line the app doesn't own, in order, byte for byte. */
    private fun notOurs(text: String): List<String> = text.split('\n').filter { Cron.parseLine(it).tag == null }

    @Test
    fun `add appends after a last line with no newline and keeps every other line`() {
        for (busybox in shells()) {
            val f = crontab(fixture)
            val lines = Cron.lines(CronDraft(CronAction.WIFI_OFF, "wrtpulse_guest", from = "23:00", to = "06:00"), "s11")
            val r = run(Commands.cronAdd(lines), f, busybox)
            assertEquals(r.err, 0, r.exit)
            val after = f.readText()
            assertEquals(fixture + "\n" + lines.joinToString("\n") + "\n", after)
            assertEquals(listOf("enable", "restart"), File(f.parentFile, "init.log").readLines())
        }
    }

    @Test
    fun `add makes the file when there is none, and refuses an id already there`() {
        for (busybox in shells()) {
            val dir = tmp.newFolder()
            val f = File(dir, "crontabs/root")
            val lines = Cron.lines(CronDraft(CronAction.REBOOT), "s1")
            val r = run(Commands.cronAdd(lines), f, busybox)
            assertEquals(r.err, 0, r.exit)
            assertEquals(lines[0] + "\n", f.readText())

            val again = run(Commands.cronAdd(lines), f, busybox)
            assertEquals(3, again.exit)
            assertTrue(again.err, again.err.contains("wrtpulse:s1 is in the crontab already"))
            assertEquals(lines[0] + "\n", f.readText())
        }
    }

    @Test
    fun `switching off and on again gives back the same file`() {
        for (busybox in shells()) {
            val ours = Cron.lines(CronDraft(CronAction.WIFI_OFF, "wrtpulse_guest", from = "23:00", to = "06:00"), "s1")
            val rows = fixture.split('\n')
            val text = rows.take(4).joinToString("\n") + "\n" + ours[0] + "\n" + rows.drop(4).joinToString("\n") + "\n" + ours[1] + "\n"
            assertTrue(text.contains("crlf.sh\r\n"))
            val f = crontab(text)
            assertEquals(0, run(Commands.cronSetEnabled(listOf("s1-off", "s1-on"), on = false), f, busybox).exit)
            val off = f.readText()
            assertEquals(notOurs(text), notOurs(off))
            val s = Cron.state("${Commands.SECTION} crontab\n$off\n${Commands.SECTION} cron\npresent")
            assertFalse(s.jobs.single().enabled)
            assertTrue(off.contains("\n#" + ours[0] + "\n"))
            // The lookalike and s10's line are untouched.
            assertTrue(off.contains("\n15 2 * * * echo '# wrtpulse:s1' >/tmp/lookalike\n"))
            assertTrue(off.contains("\n0 1 * * * echo # wrtpulse:s10\n"))
            // Off twice is still off, once.
            assertEquals(0, run(Commands.cronSetEnabled(listOf("s1-off", "s1-on"), on = false), f, busybox).exit)
            assertEquals(off, f.readText())
            assertEquals(0, run(Commands.cronSetEnabled(listOf("s1-off", "s1-on"), on = true), f, busybox).exit)
            assertEquals(text, f.readText())
        }
    }

    @Test
    fun `delete takes only the job's own lines`() {
        for (busybox in shells()) {
            val reboot = Cron.lines(CronDraft(CronAction.REBOOT), "s1")[0]
            val text = "$reboot\n$fixture\n#$reboot\n".replace("#$reboot", "#" + reboot.replace("s1", "s2"))
            val f = crontab(text)
            assertEquals(0, run(Commands.cronDelete(listOf("s1")), f, busybox).exit)
            val after = f.readText()
            assertEquals(fixture + "\n#" + reboot.replace("s1", "s2") + "\n", after)
            // The commented s2 goes too when asked, and s10 never.
            assertEquals(0, run(Commands.cronDelete(listOf("s2")), f, busybox).exit)
            assertEquals(fixture + "\n", f.readText())
        }
    }

    @Test
    fun `the next id skips a tag on a line the parser doesn't read as a job`() {
        assertEquals("s2", Cron.nextId(listOf("@reboot /root/x.sh # wrtpulse:s1")))
        assertEquals("s2", Cron.nextId(listOf("# note # wrtpulse:s1")))
        assertEquals("s4", Cron.nextId(listOf("@reboot /root/x.sh # wrtpulse:s3-off \r")))
        // A tag inside a command, not at the end, is no tag: cronAdd's guard wouldn't see it either.
        assertEquals("s1", Cron.nextId(listOf("15 2 * * * echo '# wrtpulse:s1' >/tmp/lookalike")))
    }

    @Test
    fun `the id the next job gets is never one cronAdd's own guard refuses`() {
        for (busybox in shells()) {
            val f = crontab("@reboot /root/x.sh # wrtpulse:s1\n# note # wrtpulse:s2 \n")
            val id = Cron.nextId(f.readLines())
            val lines = Cron.lines(CronDraft(CronAction.REBOOT), id)
            val r = run(Commands.cronAdd(lines), f, busybox)
            assertEquals(r.err, 0, r.exit)
        }
    }

    @Test
    fun `switch and delete reach the lines the parser reads as jobs, indented or with trailing blanks or CRLF`() {
        for (busybox in shells()) {
            val reboot = Cron.lines(CronDraft(CronAction.REBOOT), "s1")[0]
            for (shape in listOf("$reboot ", "  $reboot", "$reboot\r", "\t$reboot \t")) {
                val f = crontab("0 3 * * 0 /root/backup-config.sh\n$shape\n")
                assertEquals("s1", Cron.parseLine(shape).tag)
                assertEquals(0, run(Commands.cronSetEnabled(listOf("s1"), on = false), f, busybox).exit)
                val off = f.readText()
                assertEquals(shape, "0 3 * * 0 /root/backup-config.sh\n#$reboot\n", off)
                assertFalse(Cron.parseLine(off.lines()[1]).let { it.tag == "s1" && !it.commented })
                assertEquals(0, run(Commands.cronSetEnabled(listOf("s1"), on = true), f, busybox).exit)
                assertEquals(shape, "0 3 * * 0 /root/backup-config.sh\n$reboot\n", f.readText())

                val g = crontab("0 3 * * 0 /root/backup-config.sh\n$shape\n")
                assertEquals(0, run(Commands.cronDelete(listOf("s1")), g, busybox).exit)
                assertEquals(shape, "0 3 * * 0 /root/backup-config.sh\n", g.readText())

                // And the guard sees it, so an add can't write a second s1.
                val h = crontab("$shape\n")
                assertEquals(shape, 3, run(Commands.cronAdd(listOf(reboot)), h, busybox).exit)
            }
        }
    }

    @Test
    fun `the mesh watch's own install and remove leave the app's lines alone`() {
        for (busybox in shells()) {
            val ours = Cron.lines(CronDraft(CronAction.REBOOT), "s1")[0]
            val f = crontab("0 3 * * 0 /root/backup-config.sh\n$ours\n")
            val watch = File(f.parentFile.parentFile, "wrtpulse-meshwatch")
            fun mesh(cmd: String) = cmd.replace(Commands.MESH_WATCH_PATH, watch.path)
            assertEquals(0, run(mesh(Commands.MESH_WATCH_INSTALL), f, busybox).exit)
            assertEquals("0 3 * * 0 /root/backup-config.sh\n$ours\n* * * * * ${watch.path}\n", f.readText())
            assertEquals(0, run(mesh(Commands.MESH_WATCH_REMOVE), f, busybox).exit)
            assertEquals("0 3 * * 0 /root/backup-config.sh\n$ours\n", f.readText())
        }
    }

    private fun assertThrows(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        throw AssertionError("expected a refusal: $what")
    }

    private companion object {
        const val BUSYBOX = "/usr/bin/busybox"
    }
}
