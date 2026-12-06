package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A router whose kernel buffer the test writes to; `dmesg` prints it, anything else is refused. */
private class KernelRouter(override val target: SshTarget) : SshConnection {
    val buffer = mutableListOf<String>()
    var bootId = "3f1c2a9e-5b7d-4e21-9a0c-8d6f4b2e1a73"
    val execs = mutableListOf<String>()
    var fail: ExecResult? = null
    var throws: Exception? = null

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override val isConnected = true

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        execs += command
        throws?.let { throw it }
        fail?.let { return it }
        require(command == Commands.DMESG) { "unexpected command: $command" }
        return ExecResult((listOf(bootId) + buffer).joinToString("\n", postfix = "\n"), "", 0)
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = error("unused")
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {}
}

class KernelLogTest {
    private val target = SshTarget("192.168.1.1", identity = "home")
    private val router = KernelRouter(target)
    private val session = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection = router
        },
        { SshAuth.Password(CharArray(0)) },
    )
    private val log = KernelLog(session)

    private fun line(t: Double, msg: String) = "[%12.6f] %s".format(java.util.Locale.ROOT, t, msg)

    @Test
    fun `reads back to boot, then adds only what is new, and never clears`() = runTest {
        router.buffer += listOf(line(0.0, "Booting Linux"), line(12.418221, "mt7915e 0000:01:00.0: enabling device"))
        assertFalse(log.loaded)
        log.refresh()
        assertTrue(log.loaded)
        assertEquals(2, log.logs.size)
        assertEquals(0, log.newLines) // the first read is not "new"
        assertEquals("[   12.418221]", log.logs[1].time)
        assertEquals("mt7915e 0000:01:00.0", log.logs[1].src)
        assertEquals("enabling device", log.logs[1].msg)
        assertEquals(line(12.418221, "mt7915e 0000:01:00.0: enabling device"), log.logs[1].raw)

        log.refresh()
        assertEquals(2, log.logs.size)
        assertEquals(0, log.newLines)

        router.buffer += line(15.9, "br-lan: port 1(lan1) entered forwarding state")
        log.refresh()
        assertEquals(3, log.logs.size)
        assertEquals(1, log.newLines)
        log.clearNewLines()
        assertEquals(0, log.newLines)

        // Only ever plain `dmesg`.
        assertTrue(router.execs.all { it == Commands.DMESG })
    }

    @Test
    fun `a failed read keeps the lines and says why`() = runTest {
        router.buffer += line(1.0, "a")
        log.refresh()
        router.fail = ExecResult("", "dmesg: klogctl: Operation not permitted\n", 1)
        log.refresh()
        assertEquals(1, log.logs.size)
        assertEquals("dmesg failed (exit 1): dmesg: klogctl: Operation not permitted", log.error?.en())
        router.fail = null
        log.refresh()
        assertNull(log.error)
    }

    @Test
    fun `a reboot replaces the list`() = runTest {
        router.buffer += (1..5).map { line(it * 100.0, "old $it") }
        log.refresh()
        router.buffer.clear()
        router.buffer += line(0.0, "Booting Linux")
        log.refresh()
        assertEquals(listOf(line(0.0, "Booting Linux")), log.logs.map { it.raw })
    }

    @Test
    fun `a reboot whose buffer already wrapped still replaces the list`() = runTest {
        router.buffer += (1..3).map { line(it * 100.0, "old $it") }
        log.refresh()
        router.bootId = "9b0e7d11-2c4a-4f6e-8a1d-0e5c3b7f9a24"
        router.buffer.clear()
        router.buffer += listOf(line(5012.4, "wlan0: deauth"), line(5013.0, "wlan0: auth"))
        log.refresh()
        assertEquals(listOf(line(5012.4, "wlan0: deauth"), line(5013.0, "wlan0: auth")), log.logs.map { it.raw })
    }

    @Test
    fun `the list is capped at the newest lines`() = runTest {
        router.buffer += (1..KernelLog.MAX + 10).map { line(it.toDouble(), "m $it") }
        log.refresh()
        assertEquals(KernelLog.MAX, log.logs.size)
        assertEquals(line(11.0, "m 11"), log.logs.first().raw)
        router.buffer += line(99999.0, "late")
        log.refresh()
        assertEquals(KernelLog.MAX, log.logs.size)
        assertEquals(line(99999.0, "late"), log.logs.last().raw)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `polling survives a failed read and picks up again`() = runTest {
        router.buffer += line(1.0, "a")
        val job = launch { log.run() }
        runCurrent()
        assertEquals(1, log.logs.size)
        router.throws = java.io.IOException("channel is not opened")
        advanceTimeBy(KernelLog.INTERVAL_MS + 1)
        assertEquals("channel is not opened", log.error?.en())
        router.throws = null
        router.buffer += line(2.0, "b")
        advanceTimeBy(KernelLog.INTERVAL_MS + 1)
        assertNull(log.error)
        assertEquals(2, log.logs.size)
        job.cancel()
    }
}
