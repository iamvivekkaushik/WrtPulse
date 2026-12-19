package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.FakeIperfServer
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.LinkDirection
import com.vivekkaushik.wrtpulse.ops.LinkTest
import com.vivekkaushik.wrtpulse.ops.LinkVerdict
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A router for the link test: the probe, a server "process" that is a stream, and the monitor. */
private class LinkRouter(override val target: SshTarget) : SshConnection {
    private val S = Commands.SECTION
    val execs = mutableListOf<String>()
    val streams = mutableListOf<String>()
    var iperf = true

    /** What the server stream prints after its PID, when it then ends at once: a start that failed. */
    var serverDies: String? = null

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override val isConnected = true

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        synchronized(execs) { execs += command }
        if (command == LinkTest.PROBE) {
            return ExecResult(
                listOf(
                    "$S iperf", if (iperf) "/usr/bin/iperf3" else "",
                    "$S conn", "127.0.0.1 50000 127.0.0.1 22",
                    "$S neigh", "127.0.0.1 dev br-lan lladdr aa:bb:cc:11:22:33 REACHABLE",
                    "$S stations", "# phy1-ap0", "Station aa:bb:cc:11:22:33 (on phy1-ap0)", "signal: -52 dBm",
                    "tx bitrate: 433.3 MBit/s", "rx bitrate: 390.0 MBit/s",
                    "$S iw", "Interface phy1-ap0", "ssid Home", "channel 36 (5180 MHz), width: 80 MHz, center1: 5210 MHz",
                    "$S cores", "1", "$S listen", "",
                ).joinToString("\n"),
                "", 0,
            )
        }
        if (command.startsWith("p=")) return ExecResult("gone\n", "", 0)
        return ExecResult("", "", 0)
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = ExecResult("", "", 0)
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> {
        synchronized(streams) { streams += command }
        return if (command.contains("exec iperf3")) flow {
            emit("$S pid 4242")
            serverDies?.let { emit(it); return@flow }
            awaitCancellation()
        } else flow {
            // The monitor: a busier router each tick, 95% of every interval.
            var busy = 0L
            var idle = 0L
            while (true) {
                emit("$S tick"); emit("cpu  $busy 0 0 $idle 0 0 0 0"); emit("signal: -53 dBm"); emit("tx bitrate: 400.0 MBit/s")
                emit("rx bitrate: 300.0 MBit/s"); emit("$S end")
                busy += 95; idle += 5
                delay(100)
            }
        }
    }

    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {}
}

class LinkTestStoreTest {
    private val target = SshTarget("192.168.1.1", identity = "home")
    private val router = LinkRouter(target)
    private val session = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection = router
        },
        { SshAuth.Password(CharArray(0)) },
    )
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val paused = mutableListOf<Boolean>()
    private var server: FakeIperfServer? = null

    @After
    fun close() { server?.close() }

    private fun store(port: Int) = LinkTestStore(session, scope, pause = { paused += it }, port = port)

    private suspend fun LinkTestStore.settle() = withTimeout(20_000) { while (running) delay(20) }

    @Test
    fun `a run both ways measures each, reads the CPU, and leaves nothing running`() = runBlocking {
        val iperf = FakeIperfServer().also { server = it; it.start(times = 2) }
        val s = store(iperf.port)
        s.load()
        assertEquals("127.0.0.1", s.host)
        assertEquals("iperf3 -s -1 -p 5201 -B 127.0.0.1", s.serverCommand)
        s.seconds = 1
        assertTrue(s.start())
        assertFalse("a second start while one runs", s.start())
        s.settle()

        assertEquals(s.error?.en(), LinkPhase.DONE, s.phase)
        assertEquals(listOf(true, false), s.legs.map { it.download })
        assertTrue(s.legs.all { it.mbps > 0 })
        // The monitor's router was at 95%: that is the verdict, whatever the loopback carried.
        assertEquals(95, s.legs.first().cpuPct)
        assertEquals(LinkVerdict.CPU_LIMITED, s.verdict)
        assertEquals(-53, s.legs.first().signalDbm)
        assertEquals(400.0, s.legs[0].phyMbps!!, 0.01)
        assertEquals(300.0, s.legs[1].phyMbps!!, 0.01)
        assertEquals(listOf(true, false), paused)
        assertEquals(2, router.streams.count { it.contains("exec iperf3") })
        // The fake server process never exits by itself, so each leg ended it by PID.
        assertEquals(2, router.execs.count { it.startsWith("p=4242;") })
    }

    @Test
    fun `stop ends the server on the router and gives no result`() = runBlocking {
        val iperf = FakeIperfServer().also { server = it; it.start() }
        val s = store(iperf.port)
        s.load()
        s.direction = LinkDirection.DOWNLOAD
        s.seconds = 30
        s.start()
        withTimeout(10_000) { while (s.bars.isEmpty()) delay(20) }
        s.stop()
        s.settle()
        assertEquals(LinkPhase.STOPPED, s.phase)
        assertTrue(s.legs.isEmpty())
        assertEquals(1, router.execs.count { it.startsWith("p=4242;") })
        assertEquals(listOf(true, false), paused)
    }

    @Test
    fun `a server that fails to start is reported in its own words`() = runBlocking {
        router.serverDies = "iperf3: error - unable to start listener for connections: Address already in use"
        val closed = java.net.ServerSocket(0).use { it.localPort }
        val s = store(closed)
        s.load()
        s.seconds = 1
        s.start()
        s.settle()
        assertEquals(LinkPhase.FAILED, s.phase)
        assertEquals("iperf3 on the router said: ${router.serverDies}", s.error!!.en())
    }

    @Test
    fun `another server is dialled as typed, with nothing started on the router, and the choice is kept`() = runBlocking {
        router.iperf = false
        val iperf = FakeIperfServer().also { server = it; it.start(times = 2) }
        val saved = mutableListOf<Pair<Boolean, String>>()
        val s = LinkTestStore(session, scope, pause = { paused += it }, onServerChange = { own, text -> saved += own to text })
        s.load()
        s.useOwnServer = true
        s.ownServerText = "not a host!"
        assertFalse("an address that doesn't parse", s.start())
        s.ownServerText = "127.0.0.1:${iperf.port}"
        assertEquals(true to "127.0.0.1:${iperf.port}", saved.last())
        s.seconds = 1
        // No iperf3 on the router: the other server doesn't need it.
        assertTrue(s.start())
        s.settle()

        assertEquals(s.error?.en(), LinkPhase.DONE, s.phase)
        assertEquals(listOf(true, false), s.legs.map { it.download })
        assertEquals("127.0.0.1:${iperf.port}", s.runHost)
        assertEquals(LinkVerdict.OWN_SERVER, s.verdict)
        // The router still reports its CPU, but no server was started there or ended by PID.
        assertEquals(95, s.legs.first().cpuPct)
        assertTrue(router.streams.none { it.contains("exec iperf3") })
        assertTrue(router.execs.none { it.startsWith("p=") })
    }

    @Test
    fun `another server that refuses says where nothing listened`() = runBlocking {
        val closed = java.net.ServerSocket(0).use { it.localPort }
        val s = LinkTestStore(session, scope, savedOwn = true, savedServer = "127.0.0.1:$closed")
        s.load()
        s.direction = LinkDirection.DOWNLOAD
        s.seconds = 1
        assertTrue(s.start())
        s.settle()
        assertEquals(LinkPhase.FAILED, s.phase)
        assertEquals("Nothing is listening at 127.0.0.1:$closed. Start iperf3 -s there, or check the port.", s.error!!.en())
    }

    @Test
    fun `nothing starts without iperf3 on the router`() = runBlocking {
        router.iperf = false
        val s = store(1)
        s.load()
        assertFalse(s.start())
        assertEquals(LinkPhase.IDLE, s.phase)
        assertTrue(router.streams.isEmpty())
    }
}
