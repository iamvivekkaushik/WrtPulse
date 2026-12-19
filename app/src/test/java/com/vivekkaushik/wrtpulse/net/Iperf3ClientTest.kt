package com.vivekkaushik.wrtpulse.net

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * The client against a scripted server speaking iperf3's control protocol as its source has it,
 * and — where the machine has the real `iperf3` — against that (see [Iperf3LocalSpike]).
 */
class Iperf3ClientTest {
    private val servers = mutableListOf<FakeIperfServer>()

    @After
    fun close() = servers.forEach { it.close() }

    private fun server(configure: FakeIperfServer.() -> Unit = {}) =
        FakeIperfServer().apply(configure).also { servers += it; it.start() }

    @Test
    fun `a reverse run counts what the server sent and takes its retransmits`() = runBlocking {
        val s = server { retransmits = 7 }
        val seen = mutableListOf<IperfSample>()
        val r = withTimeout(15_000) { Iperf3Client().run("127.0.0.1", s.port, 2, reverse = true) { seen += it } }
        assertTrue(r.reverse)
        assertTrue("bytes ${r.bytes}", r.bytes > 0)
        assertEquals(7, r.retransmits)
        assertEquals(12.5, r.serverCpuPct!!, 0.001)
        assertEquals(listOf(1, 2), seen.map { it.second })
        assertEquals(seen, r.samples)
        assertTrue(r.seconds in 2.0..3.0)
        assertEquals(true, s.params!!.getBoolean("reverse"))
        assertEquals(2, s.params!!.getInt("time"))
        assertTrue("the server heard the client is done", s.done)
    }

    @Test
    fun `an upload that stops moving ends as lost instead of hanging`() = runBlocking {
        val s = server { stallReads = true }
        try {
            withTimeout(15_000) { Iperf3Client().run("127.0.0.1", s.port, 30, reverse = false) }
            fail("a stalled upload finished")
        } catch (e: IperfException) {
            assertEquals(IperfException.Kind.LOST, e.kind)
        }
    }

    @Test
    fun `a forward run reports the bytes the server received`() = runBlocking {
        val s = server()
        val r = withTimeout(15_000) { Iperf3Client().run("127.0.0.1", s.port, 1, reverse = false) }
        assertTrue(!r.reverse)
        assertEquals(s.received.get(), r.bytes)
        assertTrue(r.bytes > 0)
        // The phone cannot count its own retransmits, and says so by leaving them out.
        assertNull(r.retransmits)
        assertTrue(!s.params!!.has("reverse"))
        // What the server is given back, key for key what iperf3's get_results insists on.
        val sent = s.clientResults!!
        for (k in listOf("cpu_util_total", "cpu_util_user", "cpu_util_system", "sender_has_retransmits", "streams")) {
            assertTrue(k, sent.has(k))
        }
        val stream = sent.getJSONArray("streams").getJSONObject(0)
        for (k in listOf("id", "bytes", "retransmits", "jitter", "errors", "packets")) assertTrue(k, stream.has(k))
    }

    @Test
    fun `a busy server is told apart from a broken one`() = runBlocking {
        val s = server { denyWith = -1 }
        try {
            Iperf3Client().run("127.0.0.1", s.port, 1, reverse = true)
            fail("ran against a busy server")
        } catch (e: IperfException) {
            assertEquals(IperfException.Kind.BUSY, e.kind)
        }
    }

    @Test
    fun `nothing listening is a refusal`() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        try {
            Iperf3Client().run("127.0.0.1", port, 1, reverse = true)
            fail("connected to a closed port")
        } catch (e: IperfException) {
            assertEquals(IperfException.Kind.REFUSED, e.kind)
        }
    }

    @Test
    fun `a server that dies mid-run is a lost run, not a result`() = runBlocking {
        val s = server { dieAfterMs = 300 }
        try {
            Iperf3Client().run("127.0.0.1", s.port, 5, reverse = true)
            fail("a cut-off run gave a result")
        } catch (e: IperfException) {
            assertEquals(IperfException.Kind.LOST, e.kind)
        }
    }

    @Test
    fun `a cancel ends a run that is blocked on the socket`() = runBlocking {
        val s = server()
        val run = async { runCatching { Iperf3Client().run("127.0.0.1", s.port, 30, reverse = true) } }
        delay(500)
        val t0 = System.nanoTime()
        run.cancel()
        run.join()
        assertTrue("cancel took ${(System.nanoTime() - t0) / 1_000_000} ms", System.nanoTime() - t0 < 2_000_000_000L)
    }

    @Test
    fun `the cookie is 36 characters and a NUL`() {
        val c = Iperf3Client.cookie()
        assertEquals(37, c.size)
        assertEquals(0, c[36].toInt())
        assertTrue(c.take(36).all { it.toInt().toChar() in "abcdefghijklmnopqrstuvwxyz234567" })
    }
}

/**
 * The same client against the real thing, where there is one: skipped unless `iperf3` is on
 * the PATH (or `IPERF3_BIN` names it).
 *
 *   ./gradlew testDebugUnitTest --tests '*Iperf3LocalSpike*' -i
 */
class Iperf3LocalSpike {
    private fun binary(): String? = System.getenv("IPERF3_BIN")?.takeIf { File(it).canExecute() }
        ?: listOf("/usr/local/bin/iperf3", "/opt/homebrew/bin/iperf3", "/usr/bin/iperf3").firstOrNull { File(it).canExecute() }

    private fun withServer(block: suspend (port: Int) -> Unit) {
        val bin = binary()
        assumeTrue("no iperf3 on this machine", bin != null)
        val port = ServerSocket(0).use { it.localPort }
        val proc = ProcessBuilder(bin, "-s", "-1", "-p", "$port", "-B", "127.0.0.1").redirectErrorStream(true).start()
        try {
            runBlocking {
                // The listener is up within a moment of the process; the dial is retried until it is.
                var up = false
                repeat(40) {
                    if (!up) {
                        up = runCatching { Socket(InetAddress.getLoopbackAddress(), port).close() }.isSuccess
                        if (!up) delay(50)
                    }
                }
                assumeTrue("iperf3 did not start listening", up)
            }
            // That probe was the one connection `-1` allows for; start over for the run itself.
        } finally {
            proc.destroy()
            proc.waitFor()
        }
        val real = ProcessBuilder(bin, "-s", "-1", "-p", "$port", "-B", "127.0.0.1").redirectErrorStream(true).start()
        try {
            Thread.sleep(500)
            runBlocking { withTimeout(30_000) { block(port) } }
            real.waitFor()
            println(real.inputStream.bufferedReader().readText())
        } finally {
            real.destroy()
        }
    }

    @Test
    fun `download against real iperf3`() = withServer { port ->
        val r = Iperf3Client().run("127.0.0.1", port, 2, reverse = true) { println("  ${it.second}s ${"%.0f".format(it.mbps)} Mbps") }
        println("reverse: ${"%.0f".format(r.mbps)} Mbps, retransmits ${r.retransmits}, server cpu ${r.serverCpuPct}")
        assertTrue(r.bytes > 1_000_000)
        assertEquals(2, r.samples.size)
    }

    @Test
    fun `upload against real iperf3`() = withServer { port ->
        val r = Iperf3Client().run("127.0.0.1", port, 2, reverse = false) { println("  ${it.second}s ${"%.0f".format(it.mbps)} Mbps") }
        println("forward: ${"%.0f".format(r.mbps)} Mbps, server cpu ${r.serverCpuPct}")
        assertTrue(r.bytes > 1_000_000)
    }
}

/** iperf3's server side of one test, as iperf_server_api.c runs it, for a single TCP stream. */
class FakeIperfServer : AutoCloseable {
    private val listener = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
    val port: Int get() = listener.localPort

    var retransmits = 0
    var denyWith: Int? = null
    var dieAfterMs: Long? = null

    /** Takes the upload's stream and never reads it: a link gone quiet with the sockets open. */
    var stallReads = false

    @Volatile var params: JSONObject? = null
    @Volatile var clientResults: JSONObject? = null
    @Volatile var done = false
    val received = AtomicLong()
    private val sent = AtomicLong()
    private val open = mutableListOf<Socket>()

    /** Serves [times] tests one after another, as a server started again for each leg does. */
    fun start(times: Int = 1) {
        thread(isDaemon = true) { runCatching { repeat(times) { serve() } } }
    }

    private fun serve() {
        val ctrl = listener.accept().also { open += it }
        val cin = DataInputStream(ctrl.getInputStream())
        val cout = ctrl.getOutputStream()
        val cookie = ByteArray(37).also { cin.readFully(it) }
        denyWith?.let { cout.write(it); cout.flush(); return }
        cout.write(9); cout.flush()
        params = readJson(cin)
        val reverse = params!!.optBoolean("reverse", false)
        cout.write(10); cout.flush()
        val data = listener.accept().also { open += it }
        val theirs = ByteArray(37).also { DataInputStream(data.getInputStream()).readFully(it) }
        check(theirs.contentEquals(cookie)) { "the stream's cookie is not the control connection's" }
        cout.write(1); cout.write(2); cout.flush()

        val pump = thread(isDaemon = true) {
            runCatching {
                val buf = ByteArray(128 * 1024)
                if (reverse) {
                    val out = data.getOutputStream()
                    while (true) { out.write(buf); sent.addAndGet(buf.size.toLong()) }
                } else if (!stallReads) {
                    val input = data.getInputStream()
                    while (true) { val n = input.read(buf); if (n < 0) break; received.addAndGet(n.toLong()) }
                }
            }
        }
        dieAfterMs?.let { Thread.sleep(it); close(); return }

        check(cin.readByte().toInt() == 4) { "TEST_END was due" }
        if (reverse) data.close() else pump.join(2_000)
        data.close()
        cout.write(13); cout.flush()
        clientResults = readJson(cin)
        val mine = JSONObject()
            .put("cpu_util_total", 12.5).put("cpu_util_user", 2.5).put("cpu_util_system", 10.0)
            .put("sender_has_retransmits", if (reverse) 1 else -1)
            .put("congestion_used", "cubic")
            .put(
                "streams",
                JSONArray().put(
                    JSONObject().put("id", 1).put("bytes", if (reverse) sent.get() else received.get())
                        .put("retransmits", if (reverse) retransmits else -1)
                        .put("jitter", 0).put("errors", 0).put("packets", 0).put("start_time", 0).put("end_time", 1),
                ),
            )
        val body = mine.toString().toByteArray()
        val n = body.size
        cout.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        cout.write(body)
        cout.write(14); cout.flush()
        done = cin.readByte().toInt() == 16
    }

    private fun readJson(input: DataInputStream): JSONObject {
        val body = ByteArray(input.readInt()).also { input.readFully(it) }
        return JSONObject(String(body))
    }

    override fun close() {
        open.forEach { runCatching { it.close() } }
        runCatching { listener.close() }
    }
}
