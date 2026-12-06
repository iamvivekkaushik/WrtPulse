package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.text.en
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Cron
import com.vivekkaushik.wrtpulse.ops.CronAction
import com.vivekkaushik.wrtpulse.ops.CronDraft
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A router whose crontab is a temp file: the state read is answered from it, and every write
 * runs for real in sh, with the crontab and the cron init script swapped for temp ones. The
 * init script's restart starts "crond" when /etc/crontabs has a file, as OpenWrt's does.
 */
private class CronRouter(override val target: SshTarget, private val dir: File) : SshConnection {
    val crontab = File(dir, "crontabs/root")
    val execs = mutableListOf<String>()
    var running = true
    private val flag = File(dir, "running")
    private val init = File(dir, "cron.init").apply {
        writeText(
            """
            #!/bin/sh
            case "${'$'}1" in
              restart) if [ -e '${crontab.path}' ]; then touch '${flag.path}'; else rm -f '${flag.path}'; fi ;;
            esac
            """.trimIndent() + "\n"
        )
        setExecutable(true)
    }

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        if (command == Commands.CRON_STATE) return ExecResult(state(), "", 0)
        val script = command.replace(Cron.CRONTAB, crontab.path).replace(Cron.INIT, init.path)
        if (flag.exists()) flag.delete()
        val proc = ProcessBuilder("/bin/sh", "-c", script).directory(dir).start()
        val out = proc.inputStream.bufferedReader().readText()
        val err = proc.errorStream.bufferedReader().readText()
        proc.waitFor(20, TimeUnit.SECONDS)
        running = flag.exists()
        return ExecResult(out, err, proc.exitValue())
    }

    private fun state(): String = buildString {
        fun section(name: String, body: String) = append("${Commands.SECTION} $name\n$body\n")
        section("crontab", if (crontab.exists()) crontab.readText() else "")
        section("cron", listOfNotNull("file".takeIf { crontab.exists() }, "present", "enabled", "running".takeIf { running }).joinToString("\n"))
        section("date", "2026-12-05T20:41:00")
        section("zone", "Asia/Kolkata")
        section("wireless", "wireless.wrtpulse_guest=wifi-iface\nwireless.wrtpulse_guest.ssid='Casa-Guest'\nwireless.radio0=wifi-device")
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult = error("unused")
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {
        isConnected = false
    }
}

class CronStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val target = SshTarget("192.168.1.1", identity = "home")

    private val others = "# keep me\n0 3 * * 0 /root/backup-config.sh\n* * * * * /usr/bin/wrtpulse-meshwatch\n"

    private fun router(text: String?): CronRouter {
        assumeTrue("needs a POSIX sh", File("/bin/sh").canExecute())
        return CronRouter(target, tmp.newFolder()).apply {
            crontab.parentFile!!.mkdirs()
            if (text != null) crontab.writeText(text)
        }
    }

    private fun TestScope.store(router: CronRouter) = CronStore(
        RouterSession(
            target,
            object : SshClient {
                override suspend fun probeHostKey(target: SshTarget) = router.hostKey
                override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection = router
            },
            credentials = { SshAuth.Password("x".toCharArray()) },
            maxAttempts = 1,
        ),
        this, settleStepMs = 10, settleTries = 3,
    )

    @Test
    fun `add writes the lines, restarts cron and says what the re-read found`() = runTest {
        val router = router(others)
        val store = store(router)
        store.load()
        assertEquals(1, store.state!!.others.count { it.mine })
        val d = CronDraft(CronAction.WIFI_OFF, "wrtpulse_guest", from = "23:00", to = "06:00")
        val plan = store.plan(d)!!
        assertEquals("s1", plan.id)
        assertTrue(store.add(d))
        val o = store.outcome!!
        assertTrue(o.lines.toString(), o.ok)
        assertTrue(o.lines.toString(), o.lines.any { it.en().startsWith("Added: 2 lines tagged wrtpulse:s1") })
        assertTrue(o.lines.toString(), o.lines.any { it.en() == "The other 3 lines read back unchanged, in order." })
        assertTrue(o.lines.toString(), o.lines.any { it.en().startsWith("cron restarted") })
        assertEquals(others + plan.lines.joinToString("\n") + "\n", router.crontab.readText())
        assertEquals(1, store.state!!.jobs.size)
        // The next one gets the next id.
        assertEquals("s2", store.plan(CronDraft(CronAction.REBOOT))!!.id)
    }

    @Test
    fun `a stale read is refused by the router and nothing is written`() = runTest {
        val router = router(others)
        val store = store(router)
        store.load()
        // Someone else adds s1 after the read.
        router.crontab.appendText("0 4 * * * ${Cron.REBOOT_COMMAND} # wrtpulse:s1\n")
        val before = router.crontab.readText()
        assertFalse(store.add(CronDraft(CronAction.REBOOT)))
        assertTrue(store.outcome!!.lines.single().en().contains("is in the crontab already"))
        assertEquals(before, router.crontab.readText())
        // The re-read after the refusal picked up their job.
        assertEquals(1, store.state!!.jobs.size)
    }

    @Test
    fun `switch off, on, and delete each go by the re-read`() = runTest {
        val reboot = "0 4 * * * ${Cron.REBOOT_COMMAND} # wrtpulse:s1"
        val router = router("$reboot\n$others")
        val store = store(router)
        store.load()
        val job = store.state!!.jobs.single()
        assertTrue(store.setEnabled(job, on = false))
        assertTrue(store.outcome!!.lines.first().en().startsWith("Switched off"))
        assertEquals("#$reboot\n$others", router.crontab.readText())
        assertFalse(store.state!!.jobs.single().enabled)
        assertTrue(store.setEnabled(store.state!!.jobs.single(), on = true))
        assertEquals("$reboot\n$others", router.crontab.readText())
        assertTrue(store.delete(store.state!!.jobs.single()))
        assertEquals(others, router.crontab.readText())
        assertTrue(store.outcome!!.lines.first().en().startsWith("Deleted"))
        assertTrue(store.state!!.jobs.isEmpty())
    }

    @Test
    fun `deleting the last job leaves an empty file and crond running`() = runTest {
        val router = router("0 4 * * * ${Cron.REBOOT_COMMAND} # wrtpulse:s1\n")
        val store = store(router)
        store.load()
        assertTrue(store.delete(store.state!!.jobs.single()))
        assertEquals("", router.crontab.readText())
        assertTrue(store.outcome!!.lines.toString(), store.outcome!!.ok)
        assertTrue(store.outcome!!.lines.toString(), store.outcome!!.lines.last().en().startsWith("cron restarted"))
    }

    @Test
    fun `a draft with a problem never reaches the router`() = runTest {
        val router = router(others)
        val store = store(router)
        store.load()
        assertFalse(store.add(CronDraft(CronAction.WIFI_OFF, "guest;reboot", from = "23:00", to = "06:00")))
        assertEquals(listOf("guest;reboot is not a named network or radio on this router."), store.outcome!!.lines.map { it.en() })
        assertEquals(listOf(Commands.CRON_STATE), router.execs)
        assertEquals(others, router.crontab.readText())
    }
}
