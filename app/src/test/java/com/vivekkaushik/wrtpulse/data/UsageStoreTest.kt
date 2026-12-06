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
import com.vivekkaushik.wrtpulse.ops.Usage
import com.vivekkaushik.wrtpulse.ops.UsageSwitches
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A router running nlbwmon as far as the Usage page goes: uci's three options, procd's instance
 * and its command line, the directory's filesystem. Apply's command lands as the real one would:
 * the options set and committed, and nlbwmon restarted with them under a new pid, unless a flag
 * says otherwise.
 */
private class NlbwRouter(override val target: SshTarget) : SshConnection {
    val execs = mutableListOf<String>()
    val uci = linkedMapOf("database_interval" to "1", "database_directory" to "/var/lib/nlbwmon")
    var pid = 2210
    var running = true
    val pending = mutableListOf<String>()

    /** The restart doesn't take: the old nlbwmon keeps its pid and its command line. */
    var restartIgnored = false

    /** The commit fails: the lines stay in uci's delta and nothing restarts. */
    var commitFails = false

    /** The copy to the new directory fails: the script puts the old directory back and starts there. */
    var copyFails = false

    /** With [copyFails]: setting the old directory back fails too, so uci keeps the new one. */
    var rollbackFails = false

    /** The new directory can't be made: the script names it as the failure and puts the old one back. */
    var mkdirFails = false

    private var args = argsNow()

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true

    private fun argsNow() = listOf(
        "/usr/sbin/nlbwmon", "-o", uci["database_directory"] ?: Usage.RAM_DIR,
        "-G", uci["database_generations"] ?: "10", "-I", uci["database_interval"] ?: "1",
    )

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        return when {
            command == Commands.USAGE_STATE -> ExecResult(state(), "", 0)
            command.startsWith("trap '' HUP PIPE; ") -> apply(command)
            else -> ExecResult("", "unexpected: $command", 127)
        }
    }

    private fun apply(command: String): ExecResult {
        Regex("""^set nlbwmon\.@nlbwmon\[0\]\.(\w+)='([^']*)'$""", RegexOption.MULTILINE).findAll(command).forEach {
            uci[it.groupValues[1]] = it.groupValues[2]
            pending += "nlbwmon.cfg01.${it.groupValues[1]}='${it.groupValues[2]}'"
        }
        if (commitFails) return ExecResult("", "uci: I/O error", 1)
        pending.clear()
        if (mkdirFails && command.contains("mkdir -p")) {
            uci["database_directory"] = Usage.RAM_DIR
            pid += 100
            args = argsNow()
            return ExecResult(
                "${Commands.USAGE_COPY_FAILED} ${Usage.FLASH_DIR}\n${Commands.USAGE_ROLLED_BACK} ${Usage.RAM_DIR}\n", "", 0,
            )
        }
        if (copyFails && rollbackFails && command.contains("cp -p")) {
            pid += 100
            args = argsNow()
            return ExecResult(
                "${Commands.USAGE_COPIED} 20261203.db\n${Commands.USAGE_COPY_FAILED} 20261101.db.gz\n" +
                    "${Commands.USAGE_ROLLBACK_FAILED} ${Usage.RAM_DIR}\n",
                "", 0,
            )
        }
        if (copyFails && command.contains("cp -p")) {
            uci["database_directory"] = Usage.RAM_DIR
            pid += 100
            args = argsNow()
            return ExecResult(
                "${Commands.USAGE_COPY_FAILED} 20261101.db.gz\n${Commands.USAGE_ROLLED_BACK} ${Usage.RAM_DIR}\n", "", 0,
            )
        }
        if (!restartIgnored) {
            pid += 100
            args = argsNow()
        }
        val out = if (command.contains("cp -p")) "${Commands.USAGE_COPIED} 20261101.db.gz\n" else ""
        return ExecResult(out, "", 0)
    }

    fun state(): String = buildString {
        fun s(name: String, body: String) = append("${Commands.SECTION} $name\n$body\n")
        s("bin", "/usr/sbin/nlbw")
        s("uci", "nlbwmon.@nlbwmon[0]=nlbwmon\n" + uci.entries.joinToString("\n") { (k, v) -> "nlbwmon.@nlbwmon[0].$k='$v'" })
        s("changes", pending.joinToString("\n"))
        val cmd = args.joinToString(",") { "\"$it\"" }
        s("service", if (running) """{"nlbwmon":{"instances":{"instance1":{"running":true,"pid":$pid,"command":[$cmd]}}}}""" else "{}")
        s("clock", "1796483460 +0530 2026-12-05")
        val dir = uci["database_directory"] ?: Usage.RAM_DIR
        s("dir", dir)
        s("fs", if (dir.startsWith("/etc")) "overlayfs:/overlay 7744 1036 6708 13% /" else "tmpfs 247520 3260 244260 1% /tmp")
        s("etc", "overlayfs:/overlay 7744 1036 6708 13% /")
        s("count", "1")
        s("files", "20261101.db.gz 4100")
        s("now", "\"mac\"\t\"rx_bytes\"\t\"tx_bytes\"\n\"aa:5c:1e:88:04:2b\"\t100\t10")
        s("t20261101", "\"mac\"\t\"rx_bytes\"\t\"tx_bytes\"\n\"aa:5c:1e:88:04:2b\"\t900\t90")
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = ExecResult("", "", 0)
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {
        isConnected = false
    }
}

class UsageStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home")
    private val router = NlbwRouter(target)
    private val session = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection = router
        },
        { SshAuth.Password(CharArray(0)) },
    )

    private fun TestScope.store() = UsageStore(session, this, settleStepMs = 10, settleTries = 3)

    @Test
    fun `one read, the switches as the router has them, and the strip's base handed on`() = runTest {
        val s = store()
        var told = 0
        s.onRead = { told++ }
        s.load()
        assertEquals(listOf(Commands.USAGE_STATE), router.execs)
        assertEquals(UsageSwitches(daily = false, flash = false), s.switches())
        assertEquals(1, told)
        assertEquals(0, s.pendingCount)
        assertNull(s.command())
    }

    @Test
    fun `both switches stage three lines and Apply goes by the re-read`() = runTest {
        val s = store()
        s.load()
        s.setDaily(true)
        s.setFlash(true)
        assertEquals(3, s.pendingCount)
        assertTrue(s.diffLines().contains("+ nlbwmon.@nlbwmon[0].database_interval='2026-12-05/1'" to true))
        assertTrue(s.diffLines().contains("- nlbwmon.@nlbwmon[0].database_interval='1'" to false))
        assertTrue(s.apply())
        assertNull(s.staged)
        assertEquals(UsageSwitches(daily = true, flash = true), s.saved())
        val o = s.outcome!!
        val lines = o.lines.map { it.en() }
        assertTrue(o.ok)
        assertTrue(lines.joinToString("\n"), lines.any { it.startsWith("nlbwmon runs as pid 2310 with -I 2026-12-05/1 -G 62 -o /etc/nlbwmon") })
        assertTrue(lines.any { it.startsWith("Copied 1 period file") })
        // Switching back off stages the defaults.
        s.setDaily(false)
        assertEquals(listOf("set nlbwmon.@nlbwmon[0].database_interval='1'", "set nlbwmon.@nlbwmon[0].database_generations='10'"), s.ops())
    }

    @Test
    fun `a restart that doesn't take is reported, and the change is unstaged since uci holds it`() = runTest {
        router.restartIgnored = true
        val s = store()
        s.load()
        s.setDaily(true)
        assertFalse(s.apply())
        val o = s.outcome!!
        val lines = o.lines.map { it.en() }
        assertFalse(o.ok)
        assertEquals("nlbwmon still runs as pid 2210, so it didn't restart.", lines.first())
        assertNull(s.staged)
    }

    @Test
    fun `a failed copy that put the directory back says so at once and keeps the move staged`() = runTest {
        router.copyFails = true
        val s = store()
        s.load()
        s.setDaily(true)
        s.setFlash(true)
        assertFalse(s.apply())
        val o = s.outcome!!
        assertFalse(o.ok)
        val lines = o.lines.map { it.en() }
        assertTrue(lines.first(), lines.first().startsWith("Couldn't copy 20261101.db.gz to the new directory, so the directory was put back to /var/lib/nlbwmon"))
        assertTrue(lines.any { it.startsWith("nlbwmon runs as pid 2310 with -I 2026-12-05/1 -G 62 -o /var/lib/nlbwmon") })
        assertFalse(lines.any { it.startsWith("Copied") })
        // The daily switch landed; only the move to flash is left to apply.
        assertEquals(UsageSwitches(daily = true, flash = false), s.saved())
        assertEquals(listOf("set nlbwmon.@nlbwmon[0].database_directory='${Usage.FLASH_DIR}'"), s.ops())
        // It settled on the first re-read instead of waiting out the settle time.
        assertEquals(3, router.execs.size)
    }

    @Test
    fun `a failed copy whose rollback failed too never says applied or copied`() = runTest {
        router.copyFails = true
        router.rollbackFails = true
        val s = store()
        s.load()
        s.setFlash(true)
        assertFalse(s.apply())
        val o = s.outcome!!
        assertFalse(o.ok)
        val lines = o.lines.map { it.en() }
        assertTrue(
            lines.first(),
            lines.first().startsWith(
                "Couldn't copy 20261101.db.gz to the new directory. The files this Apply had copied were removed, " +
                    "but setting the directory back to /var/lib/nlbwmon didn't go through",
            ),
        )
        assertFalse(lines.any { it.startsWith("Applied") || it.startsWith("Copied") })
    }

    @Test
    fun `a directory that couldn't be made is named as such, not as a file to copy`() = runTest {
        router.mkdirFails = true
        val s = store()
        s.load()
        s.setFlash(true)
        assertFalse(s.apply())
        val o = s.outcome!!
        val first = o.lines.first().en()
        assertTrue(first, first.startsWith("Couldn't create ${Usage.FLASH_DIR}, so the directory was put back to /var/lib/nlbwmon"))
    }

    @Test
    fun `a failed commit keeps it staged and leaves only the commit to run`() = runTest {
        router.commitFails = true
        val s = store()
        s.load()
        s.setFlash(true)
        assertFalse(s.apply())
        assertTrue(s.outcome!!.lines.first().en(), s.outcome!!.lines.first().en().startsWith("uci holds the lines but didn't commit them"))
        // uci now reads the delta: the page shows it as set, and Apply would only commit.
        assertTrue(s.commitOnly)
        assertEquals(Commands.USAGE_COMMIT, s.command())
    }
}
