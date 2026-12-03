package com.vivekkaushik.wrtpulse.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** `uci show firewall` on a router with a schedule, a pause and the stock rules. */
private val FIREWALL_SHOW = """
    firewall.@rule[0]=rule
    firewall.@rule[0].name='Allow-Ping'
    firewall.@rule[0].src='wan'
    firewall.@rule[0].target='ACCEPT'
    firewall.wrtpulse_pause_98b6e93f12d0=rule
    firewall.wrtpulse_pause_98b6e93f12d0.name='wrtpulse-pause-98:b6:e9:3f:12:d0'
    firewall.wrtpulse_pause_98b6e93f12d0.src_mac='98:b6:e9:3f:12:d0'
    firewall.wrtpulse_pause_98b6e93f12d0.stop_date='2026-12-02T21:40:00'
    firewall.wrtpulse_sched_aa5c1e88042b_1a=rule
    firewall.wrtpulse_sched_aa5c1e88042b_1a.name='wrtpulse-sched-aa:5c:1e:88:04:2b-1a School nights'
    firewall.wrtpulse_sched_aa5c1e88042b_1a.src='*'
    firewall.wrtpulse_sched_aa5c1e88042b_1a.dest='wan'
    firewall.wrtpulse_sched_aa5c1e88042b_1a.src_mac='aa:5c:1e:88:04:2b'
    firewall.wrtpulse_sched_aa5c1e88042b_1a.proto='all'
    firewall.wrtpulse_sched_aa5c1e88042b_1a.target='REJECT'
    firewall.wrtpulse_sched_aa5c1e88042b_1a.weekdays='Sun Mon Tue Wed Thu'
    firewall.wrtpulse_sched_aa5c1e88042b_1a.start_time='21:00'
    firewall.wrtpulse_sched_aa5c1e88042b_1a.stop_time='23:59:59'
    firewall.wrtpulse_sched_aa5c1e88042b_1a.enabled='1'
    firewall.wrtpulse_sched_aa5c1e88042b_1b=rule
    firewall.wrtpulse_sched_aa5c1e88042b_1b.name='wrtpulse-sched-aa:5c:1e:88:04:2b-1b School nights'
    firewall.wrtpulse_sched_aa5c1e88042b_1b.src='*'
    firewall.wrtpulse_sched_aa5c1e88042b_1b.dest='wan'
    firewall.wrtpulse_sched_aa5c1e88042b_1b.src_mac='aa:5c:1e:88:04:2b'
    firewall.wrtpulse_sched_aa5c1e88042b_1b.proto='all'
    firewall.wrtpulse_sched_aa5c1e88042b_1b.target='REJECT'
    firewall.wrtpulse_sched_aa5c1e88042b_1b.weekdays='Mon Tue Wed Thu Fri'
    firewall.wrtpulse_sched_aa5c1e88042b_1b.start_time='00:00'
    firewall.wrtpulse_sched_aa5c1e88042b_1b.stop_time='07:00'
    firewall.wrtpulse_sched_aa5c1e88042b_1b.enabled='1'
    firewall.wrtpulse_sched_notamac_1a=rule
    firewall.wrtpulse_sched_notamac_1a.start_time='01:00'
""".trimIndent()

class ScheduleCommandsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val ops = listOf(
        "set firewall.wrtpulse_sched_aa5c1e88042b_1a=rule",
        "set firewall.wrtpulse_sched_aa5c1e88042b_1a.start_time='21:00'",
    )

    // ---- the Clients read ----

    @Test
    fun `the client batch reads the schedule lines beside the pauses and the clock, and only reads`() {
        assertTrue(Commands.CLIENTS.contains("echo ${Commands.SECTION} sched; ${Commands.SCHED_READ}"))
        assertTrue(Commands.CLIENTS.indexOf("${Commands.SECTION} sched") < Commands.CLIENTS.indexOf("${Commands.SECTION} clock"))
        listOf("uci set", "uci commit", "uci delete", "reload").forEach { assertFalse(it, Commands.SCHED_READ.contains(it)) }
    }

    @Test
    fun `the schedule read keeps only what a window is read from, in sh and in busybox sh`() {
        listOf(false, true).forEach { busybox ->
            val dir = tmp.newFolder()
            val bin = File(dir, "bin").apply { mkdirs() }
            val show = File(dir, "show").apply { writeText(FIREWALL_SHOW + "\n") }
            exe(File(bin, "uci"), "[ \"\$*\" = 'show firewall' ] || exit 1; cat '${show.path}'")
            val out = runShell(Commands.SCHED_READ, dir, shell(busybox), path = bin.path + ":" + System.getenv("PATH")).out
            val lines = out.lines().filter { it.isNotBlank() }
            assertEquals(2 + 2 * 6, lines.size)
            assertTrue(lines.all { it.startsWith("firewall.wrtpulse_sched_aa5c1e88042b_1") })
            listOf(".src=", ".dest=", ".proto=", ".target=").forEach { opt -> assertTrue(lines.none { opt in it }) }
            val s = Parsers.schedules(Parsers.uciShow(out)).getValue("aa:5c:1e:88:04:2b")
            assertEquals(listOf(SchedWindow(1, "School nights", setOf("Sun", "Mon", "Tue", "Wed", "Thu"), "21:00", "07:00")), s.windows)
        }
    }

    // ---- Apply ----

    @Test
    fun `a batch without bedtime rules is applied as before, with no dry run`() {
        val forward = listOf("set firewall.@redirect[0].enabled='0'")
        val script = Commands.firewallApply(forward, seconds = 15)
        assertFalse(script.contains(Commands.FW4_CHECK))
        assertTrue(script.indexOf("cp /etc/config/firewall") < script.indexOf("uci batch"))
        // Byte for byte what Commands.firewallApply wrote on the commit below this one.
        assertEquals(
            "mkdir -p /tmp/wrtpulse-fw && cp /etc/config/firewall /tmp/wrtpulse-fw/firewall && " +
                "rm -f /tmp/wrtpulse-fw/confirm && (sleep 15; [ -f /tmp/wrtpulse-fw/confirm ] && exit 0; " +
                "cp /tmp/wrtpulse-fw/firewall /etc/config/firewall; /etc/init.d/firewall reload; " +
                "echo rolled-back > /tmp/wrtpulse-fw/last) >/dev/null 2>&1 &\n" +
                "uci batch <<'WRTPULSE_EOF'\n" +
                "set firewall.@redirect[0].enabled='0'\n" +
                "WRTPULSE_EOF\n" +
                "uci commit firewall && /etc/init.d/firewall reload; echo applied",
            script,
        )
    }

    @Test
    fun `with bedtime rules the dry run sits between the batch and the commit, before the watcher`() {
        val script = Commands.firewallApply(ops, seconds = 15, check = true)
        val batch = script.indexOf("uci batch <<'WRTPULSE_EOF'")
        val check = script.indexOf("out=\$(fw4 check 2>&1)")
        val copy = script.indexOf("cp /etc/config/firewall ${Commands.FIREWALL_ROLLBACK_DIR}/firewall")
        val watcher = script.indexOf("(sleep 15;")
        val commit = script.indexOf("uci commit firewall && ${Commands.FIREWALL_RELOAD}")
        assertTrue(script, batch == 0 && batch < check && check < copy && copy < watcher && watcher < commit)
        assertTrue(script.contains("command -v fw4 >/dev/null 2>&1"))
        assertTrue(script.contains("uci revert firewall"))
        assertTrue(script.trimEnd().endsWith("echo applied"))
    }

    @Test
    fun `Apply in sh runs the batch, the dry run, then commits and reloads, and the watcher stays armed`() {
        listOf(false, true).forEach { busybox ->
            val run = runApply(busybox, fw4 = 0)
            assertEquals(0, run.exit)
            assertEquals(listOf("uci batch", "fw4 check", "uci commit firewall", "reload"), run.log())
            assertEquals(ops, run.batch())
            assertEquals("old", run.copy.readText())
            assertTrue(run.out.trimEnd().endsWith("applied"))
            // Nobody confirms: the watcher puts the copy back and reloads.
            run.waitFor { run.last.exists() }
            assertEquals("rolled-back", run.last.readText().trim())
            assertEquals("old", run.config.readText())
            assertEquals(listOf("uci batch", "fw4 check", "uci commit firewall", "reload", "reload"), run.log())
        }
    }

    @Test
    fun `a confirmed Apply is not rolled back`() {
        listOf(false, true).forEach { busybox ->
            val run = runApply(busybox, fw4 = 0)
            File(run.rollDir, "confirm").writeText("")
            Thread.sleep(2_500)
            assertFalse(run.last.exists())
            assertEquals("new", run.config.readText())
            assertEquals(listOf("uci batch", "fw4 check", "uci commit firewall", "reload"), run.log())
        }
    }

    @Test
    fun `the schedule's confirm and the watcher cannot both win`() {
        listOf(false, true).forEach { busybox ->
            // The confirm first: it gets `confirm`, and the watcher puts nothing back.
            val early = runApply(busybox, fw4 = 0)
            assertEquals("confirmed", confirm(early, busybox).out.trim())
            Thread.sleep(2_500)
            assertFalse(early.last.exists())
            assertEquals("new", early.config.readText())
            // The watcher first: it claims `confirm` as it wakes, so a confirm after it fails.
            val late = runApply(busybox, fw4 = 0)
            late.waitFor { late.last.exists() }
            val after = confirm(late, busybox)
            assertFalse(after.out, after.out.contains("confirmed"))
            assertTrue(after.exit != 0)
            assertEquals("old", late.config.readText())
        }
    }

    @Test
    fun `the watcher that cannot put the copy back reports no rollback, and does not reload`() {
        listOf(false, true).forEach { busybox ->
            val run = runApply(busybox, fw4 = 0)
            // The copy is gone before the watcher wakes, so its cp fails, as on a full overlay.
            assertTrue(run.copy.delete())
            Thread.sleep(2_500)
            assertFalse(run.last.exists())
            assertEquals("new", run.config.readText())
            assertEquals(listOf("uci batch", "fw4 check", "uci commit firewall", "reload"), run.log())
        }
    }

    @Test
    fun `a dry run that fails takes the batch back out and commits nothing, and arms no watcher`() {
        listOf(false, true).forEach { busybox ->
            val run = runApply(busybox, fw4 = 1)
            assertEquals(1, run.exit)
            assertEquals(listOf("uci batch", "fw4 check", "uci revert firewall"), run.log())
            assertTrue(run.err, run.err.contains("Error: Could not process rule"))
            assertTrue(run.err, run.err.contains("nothing was committed"))
            assertFalse(run.copy.exists())
            Thread.sleep(2_500)
            assertFalse(run.last.exists())
            assertEquals("old", run.config.readText())
        }
    }

    @Test
    fun `a router without fw4 skips the dry run`() {
        listOf(false, true).forEach { busybox ->
            val run = runApply(busybox, fw4 = null)
            assertEquals(0, run.exit)
            assertEquals(listOf("uci batch", "uci commit firewall", "reload"), run.log())
            File(run.rollDir, "confirm").writeText("")
        }
    }

    @Test
    fun `rolling back now puts the copy back, reloads once, and disarms the watcher`() {
        listOf(false, true).forEach { busybox ->
            val dir = tmp.newFolder()
            val log = File(dir, "log")
            val rollDir = File(dir, "roll").apply { mkdirs() }
            File(rollDir, "firewall").writeText("old")
            val config = File(dir, "firewall").apply { writeText("new") }
            val init = exe(File(dir, "firewall.init"), "echo \"\$1\" >> '${log.path}'")
            val script = Commands.FIREWALL_ROLLBACK_NOW
                .replace(Commands.FIREWALL_ROLLBACK_DIR, rollDir.path)
                .replace("/etc/config/firewall", config.path)
                .replace("/etc/init.d/firewall", init.path)
            assertNoRouterPaths(script)
            val r = runShell(script, dir, shell(busybox))
            assertEquals("rolled-back", r.out.trim())
            assertEquals("old", config.readText())
            assertTrue(File(rollDir, "confirm").exists())
            assertFalse(File(rollDir, "last").exists())
            assertEquals(listOf("reload"), log.readLines())
        }
    }

    @Test
    fun `rolling back now that cannot put the copy back says so, and leaves the watcher armed`() {
        listOf(false, true).forEach { busybox ->
            val dir = tmp.newFolder()
            val log = File(dir, "log")
            // No copy to put back: it was never written, or the overlay is full.
            val rollDir = File(dir, "roll").apply { mkdirs() }
            val config = File(dir, "firewall").apply { writeText("new") }
            val init = exe(File(dir, "firewall.init"), "echo \"\$1\" >> '${log.path}'")
            val script = Commands.FIREWALL_ROLLBACK_NOW
                .replace(Commands.FIREWALL_ROLLBACK_DIR, rollDir.path)
                .replace("/etc/config/firewall", config.path)
                .replace("/etc/init.d/firewall", init.path)
            assertNoRouterPaths(script)
            val r = runShell(script, dir, shell(busybox))
            assertFalse(r.out, r.out.contains("rolled-back"))
            assertTrue(r.exit != 0)
            // cp's own words come first: they are what the app puts in brackets.
            assertTrue(r.err, r.err.lines().first().startsWith("cp: "))
            assertEquals("new", config.readText())
            assertFalse(File(rollDir, "confirm").exists())
            assertFalse(log.exists())
        }
    }

    @Test
    fun `rolling back now whose reload fails says that, not what a failed copy says`() {
        listOf(false, true).forEach { busybox ->
            val dir = tmp.newFolder()
            val rollDir = File(dir, "roll").apply { mkdirs() }
            File(rollDir, "firewall").writeText("old")
            val config = File(dir, "firewall").apply { writeText("new") }
            val init = exe(File(dir, "firewall.init"), "exit 1")
            val script = Commands.FIREWALL_ROLLBACK_NOW
                .replace(Commands.FIREWALL_ROLLBACK_DIR, rollDir.path)
                .replace("/etc/config/firewall", config.path)
                .replace("/etc/init.d/firewall", init.path)
            assertNoRouterPaths(script)
            val r = runShell(script, dir, shell(busybox))
            assertFalse(r.out, r.out.contains("rolled-back"))
            assertTrue(r.exit != 0)
            assertEquals("the old file is back in place, but the firewall reload failed", r.err.lines().first())
            assertEquals("old", config.readText())
            // A watcher still asleep tries again when it wakes.
            assertFalse(File(rollDir, "confirm").exists())
        }
    }

    @Test
    fun `the read-back after Apply only reads the clock and the live ruleset`() {
        assertTrue(Commands.SCHED_READBACK.contains("echo ${Commands.SECTION} clock; ${Commands.ROUTER_NOW}"))
        assertTrue(Commands.SCHED_READBACK.contains("nft list table inet fw4 2>/dev/null | grep -F 'wrtpulse-sched-'"))
        listOf("uci", "reload", "nft add", "nft delete", "nft flush").forEach { assertFalse(it, Commands.SCHED_READBACK.contains(it)) }
    }

    // ---- helpers ----

    private class ApplyRun(
        val exit: Int,
        val out: String,
        val err: String,
        val logFile: File,
        val batchFile: File,
        val rollDir: File,
        val config: File,
    ) {
        val copy get() = File(rollDir, "firewall")
        val last get() = File(rollDir, "last")
        fun log(): List<String> = logFile.takeIf { it.exists() }?.readLines().orEmpty()
        fun batch(): List<String> = batchFile.takeIf { it.exists() }?.readLines()?.filter { it.isNotEmpty() }.orEmpty()
        fun waitFor(done: () -> Boolean) {
            val until = System.currentTimeMillis() + 8_000
            while (!done() && System.currentTimeMillis() < until) Thread.sleep(100)
            assertTrue("timed out waiting for the watcher", done())
        }
    }

    /**
     * [Commands.firewallApply] with the check, in sh, with uci, fw4 and the init script as
     * stand-ins that log each call, the config file and the rollback directory moved into a
     * temp folder, and a one-second watcher. [fw4] is the dry run's exit code; null leaves fw4
     * off PATH, as on a router without it.
     */
    private fun runApply(busybox: Boolean, fw4: Int?): ApplyRun {
        val dir = tmp.newFolder()
        val bin = File(dir, "bin").apply { mkdirs() }
        val log = File(dir, "log")
        val batch = File(dir, "batch")
        val rollDir = File(dir, "roll")
        val config = File(dir, "firewall").apply { writeText("old") }
        exe(
            File(bin, "uci"),
            """
            case "${'$'}1" in
              batch) echo "uci batch" >> '${log.path}'; cat > '${batch.path}' ;;
              commit) echo "uci commit ${'$'}2" >> '${log.path}'; printf new > '${config.path}' ;;
              revert) echo "uci revert ${'$'}2" >> '${log.path}' ;;
              *) exit 1 ;;
            esac
            """.trimIndent(),
        )
        if (fw4 != null) exe(
            File(bin, "fw4"),
            """
            echo "fw4 ${'$'}*" >> '${log.path}'
            if [ $fw4 = 0 ]; then echo 'Ruleset passes nftables check.'; else echo 'Error: Could not process rule: No such file or directory' >&2; fi
            exit $fw4
            """.trimIndent(),
        )
        val init = exe(File(dir, "firewall.init"), "echo \"\$1\" >> '${log.path}'")
        val script = Commands.firewallApply(ops, seconds = 1, check = true)
            .replace(Commands.FIREWALL_ROLLBACK_DIR, rollDir.path)
            .replace("/etc/config/firewall", config.path)
            .replace("/etc/init.d/firewall", init.path)
        assertNoRouterPaths(script)
        val r = runShell(script, dir, shell(busybox), path = bin.path + ":" + System.getenv("PATH"))
        return ApplyRun(r.exit, r.out, r.err, log, batch, rollDir, config)
    }

    /** [Commands.SCHED_CONFIRM] in sh, against the rollback directory of [run]. */
    private fun confirm(run: ApplyRun, busybox: Boolean): Ran {
        val script = Commands.SCHED_CONFIRM.replace(Commands.FIREWALL_ROLLBACK_DIR, run.rollDir.path)
        assertNoRouterPaths(script)
        return runShell(script, run.rollDir.parentFile!!, shell(busybox))
    }

    /** The router's own files are all swapped for temp ones (which may themselves live under /tmp). */
    private fun assertNoRouterPaths(script: String) {
        listOf("/etc/config", "/etc/init.d", Commands.FIREWALL_ROLLBACK_DIR).forEach { assertFalse(it, script.contains(it)) }
    }

    private fun exe(file: File, body: String): File = file.apply {
        writeText("#!/bin/sh\n$body\n")
        setExecutable(true)
    }

    private fun shell(busybox: Boolean): List<String> {
        if (busybox) assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        return if (busybox) listOf(BUSYBOX, "sh", "-c") else listOf("/bin/sh", "-c")
    }

    private class Ran(val exit: Int, val out: String, val err: String)

    private fun runShell(script: String, dir: File, shell: List<String>, path: String? = null): Ran {
        assumeTrue("needs a POSIX sh", File(shell.first()).canExecute())
        val proc = ProcessBuilder(shell + script).apply {
            directory(dir)
            if (path != null) environment()["PATH"] = path
        }.start()
        val out = proc.inputStream.bufferedReader().readText()
        val err = proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(20, TimeUnit.SECONDS))
        return Ran(proc.exitValue(), out, err)
    }

    private companion object {
        const val BUSYBOX = "/usr/bin/busybox"
    }
}
