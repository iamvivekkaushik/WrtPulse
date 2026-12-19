package com.vivekkaushik.wrtpulse.net

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** One second of a run, as the phone counted it. */
data class IperfSample(val second: Int, val mbps: Double)

/** What one run measured. */
data class IperfResult(
    /** True when the server sent and the phone received (iperf3's `-R`). */
    val reverse: Boolean,
    val seconds: Double,
    /** Bytes the receiving end counted: the phone's own count in reverse, the server's otherwise. */
    val bytes: Long,
    val samples: List<IperfSample>,
    /** TCP retransmits, known only when the server was the sender (the phone cannot read its own). */
    val retransmits: Int?,
    /** The iperf3 process's CPU on the server, as a percentage of one core. */
    val serverCpuPct: Double?,
) {
    val mbps: Double get() = if (seconds > 0) bytes * 8 / seconds / 1e6 else 0.0
}

class IperfException(val kind: Kind, detail: String? = null, cause: Throwable? = null) :
    IOException(detail ?: kind.name, cause) {
    enum class Kind {
        /** Nothing is listening on the port, or a firewall answered for it. */
        REFUSED,

        /** No answer at all: the address is not reachable from the phone, or a firewall drops. */
        UNREACHABLE,

        /** The server is in the middle of someone else's test. */
        BUSY,

        /** The server reported an error of its own. */
        SERVER,

        /** The connection ended, or went quiet, part-way. */
        LOST,

        /** The far end did not speak iperf3 as this client knows it. */
        PROTOCOL,
    }
}

/**
 * A small iperf3 client: one TCP stream, either direction, enough to measure the link between
 * the phone and a router running `iperf3 -s`. Written against iperf3's own control protocol
 * (iperf_api.c): a control connection that carries a cookie, one-byte states and two
 * length-prefixed JSON documents, and a second connection that carries nothing but payload.
 *
 * Plain sockets and no Android API, so the same code runs in a JVM test against a real server.
 */
class Iperf3Client(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nanos: () -> Long = System::nanoTime,
) {
    /**
     * Runs one test of [seconds] against [host]:[port]. [reverse] has the server send. Each
     * finished second is handed to [onSample] as it ends, on the IO thread. Cancelling the
     * caller closes both sockets, which is what ends the blocking reads and writes.
     */
    suspend fun run(
        host: String,
        port: Int,
        seconds: Int,
        reverse: Boolean,
        onSample: (IperfSample) -> Unit = {},
    ): IperfResult = coroutineScope {
        val sockets = CopyOnWriteArrayList<Socket>()
        val closer = launch {
            try {
                awaitCancellation()
            } finally {
                sockets.forEach { runCatching { it.close() } }
            }
        }
        try {
            withContext(io) {
                try {
                    blockingRun(host, port, seconds, reverse, sockets, onSample)
                } catch (e: IperfException) {
                    throw e
                } catch (e: IOException) {
                    // A socket closed under a blocked call by the closer is a cancel, not a loss.
                    currentCoroutineContext().ensureActive()
                    throw IperfException(IperfException.Kind.LOST, e.message, e)
                }
            }
        } finally {
            closer.cancel()
            sockets.forEach { runCatching { it.close() } }
        }
    }

    private fun blockingRun(
        host: String,
        port: Int,
        seconds: Int,
        reverse: Boolean,
        sockets: MutableList<Socket>,
        onSample: (IperfSample) -> Unit,
    ): IperfResult {
        val cookie = cookie()
        val ctrl = dial(host, port, sockets).apply { soTimeout = CONTROL_TIMEOUT_MS; tcpNoDelay = true }
        val cin = DataInputStream(ctrl.getInputStream())
        val cout = ctrl.getOutputStream()
        cout.write(cookie)
        cout.flush()

        expect(cin, PARAM_EXCHANGE)
        writeJson(cout, params(seconds, reverse))
        expect(cin, CREATE_STREAMS)

        val data = dial(host, port, sockets)
        data.getOutputStream().apply { write(cookie); flush() }

        expect(cin, TEST_START)
        expect(cin, TEST_RUNNING)

        val samples = ArrayList<IperfSample>()
        val started = nanos()
        val moved = if (reverse) receive(data, seconds, started, samples, onSample) else send(data, seconds, started, samples, onSample)
        val elapsed = (nanos() - started) / 1e9

        cout.write(TEST_END)
        cout.flush()
        // The server closes its end of the stream on TEST_END; ours goes too, so a server still
        // blocked sending into it is released.
        runCatching { data.close() }

        expect(cin, EXCHANGE_RESULTS)
        writeJson(cout, results(reverse, moved, elapsed))
        val theirs = readJson(cin)
        // The server's last word and ours. A server that hangs up after its results has still
        // given them, so neither of these can fail the run.
        runCatching {
            expect(cin, DISPLAY_RESULTS)
            cout.write(IPERF_DONE)
            cout.flush()
        }

        val stream = theirs.optJSONArray("streams")?.optJSONObject(0)
        val serverBytes = stream?.optLong("bytes", -1L)?.takeIf { it >= 0 }
        return IperfResult(
            reverse = reverse,
            seconds = elapsed,
            bytes = if (reverse) moved else serverBytes ?: moved,
            samples = samples,
            retransmits = if (reverse && theirs.optInt("sender_has_retransmits", 0) == 1) {
                stream?.optInt("retransmits", -1)?.takeIf { it >= 0 }
            } else {
                null
            },
            serverCpuPct = theirs.optDouble("cpu_util_total").takeIf { !it.isNaN() },
        )
    }

    /** Reads what the server sends until [seconds] have passed; returns the bytes read. */
    private fun receive(
        data: Socket,
        seconds: Int,
        started: Long,
        samples: MutableList<IperfSample>,
        onSample: (IperfSample) -> Unit,
    ): Long {
        data.soTimeout = TICK_MS
        val input = data.getInputStream()
        val buf = ByteArray(BLOCK)
        val meter = Meter(started, samples, onSample)
        val end = started + seconds * NANOS
        var quietSince = started
        while (true) {
            val now = nanos()
            if (now >= end) break
            val n = try {
                input.read(buf)
            } catch (_: SocketTimeoutException) {
                if (nanos() - quietSince > STALL_NANOS) throw IperfException(IperfException.Kind.LOST, "no data for ${STALL_NANOS / NANOS} s")
                meter.tick(nanos())
                continue
            }
            if (n < 0) throw IperfException(IperfException.Kind.LOST, "the server closed the stream early")
            quietSince = nanos()
            meter.add(n, quietSince)
        }
        return meter.total
    }

    /** Writes blocks until [seconds] have passed; returns the bytes handed to the socket. */
    private fun send(
        data: Socket,
        seconds: Int,
        started: Long,
        samples: MutableList<IperfSample>,
        onSample: (IperfSample) -> Unit,
    ): Long {
        val out = data.getOutputStream()
        // Smaller writes than iperf3's 128 kB block: on a slow link one of those can take
        // longer than a second, and the per-second numbers would come in lumps.
        val buf = ByteArray(SEND_CHUNK)
        val meter = Meter(started, samples, onSample)
        val end = started + seconds * NANOS
        // A write has no timeout: with the link gone it blocks for as long as TCP retries,
        // minutes. A watchdog closes the stream once no write has finished for a while.
        val progressAt = AtomicLong(started)
        val stalled = AtomicBoolean(false)
        val watchdog = thread(isDaemon = true, name = "iperf3-send-watchdog") {
            try {
                while (true) {
                    Thread.sleep(TICK_MS.toLong())
                    if (nanos() - progressAt.get() > STALL_NANOS) {
                        stalled.set(true)
                        runCatching { data.close() }
                        return@thread
                    }
                }
            } catch (_: InterruptedException) {
                // The run is over.
            }
        }
        try {
            while (nanos() < end) {
                out.write(buf)
                progressAt.set(nanos())
                meter.add(buf.size, progressAt.get())
            }
        } catch (e: IOException) {
            if (stalled.get()) throw IperfException(IperfException.Kind.LOST, "no progress for ${STALL_NANOS / NANOS} s", e)
            throw e
        } finally {
            watchdog.interrupt()
        }
        return meter.total
    }

    /** Folds byte counts into one [IperfSample] per whole second since [started]. */
    private class Meter(
        private val started: Long,
        private val samples: MutableList<IperfSample>,
        private val onSample: (IperfSample) -> Unit,
    ) {
        var total = 0L
            private set
        private var inSecond = 0L

        fun add(bytes: Int, now: Long) {
            tick(now)
            total += bytes
            inSecond += bytes
        }

        fun tick(now: Long) {
            while (now - started >= (samples.size + 1) * NANOS) {
                val s = IperfSample(samples.size + 1, inSecond * 8 / 1e6)
                inSecond = 0
                samples.add(s)
                onSample(s)
            }
        }
    }

    private fun dial(host: String, port: Int, sockets: MutableList<Socket>): Socket {
        val s = Socket()
        sockets.add(s)
        try {
            s.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        } catch (e: ConnectException) {
            throw IperfException(IperfException.Kind.REFUSED, e.message, e)
        } catch (e: SocketTimeoutException) {
            throw IperfException(IperfException.Kind.UNREACHABLE, e.message, e)
        } catch (e: IOException) {
            if (s.isClosed) throw e
            throw IperfException(IperfException.Kind.UNREACHABLE, e.message, e)
        }
        return s
    }

    /** Reads one state byte and holds it to [want]; the server's refusals become their own kinds. */
    private fun expect(input: DataInputStream, want: Int) {
        val got = try {
            input.readByte().toInt()
        } catch (e: EOFException) {
            throw IperfException(IperfException.Kind.LOST, "the server hung up", e)
        } catch (e: SocketTimeoutException) {
            throw IperfException(IperfException.Kind.LOST, "the server went quiet", e)
        }
        when (got) {
            want -> return
            ACCESS_DENIED -> throw IperfException(IperfException.Kind.BUSY)
            SERVER_ERROR -> {
                // Two 32-bit numbers follow: iperf3's own error and the errno behind it.
                val code = runCatching { input.readInt() }.getOrNull()
                throw IperfException(IperfException.Kind.SERVER, code?.let { "iperf3 error $it" })
            }
            SERVER_TERMINATE -> throw IperfException(IperfException.Kind.SERVER, "the server was stopped")
            else -> throw IperfException(IperfException.Kind.PROTOCOL, "state $got where $want was due")
        }
    }

    private fun writeJson(out: java.io.OutputStream, json: JSONObject) {
        val body = json.toString().toByteArray(Charsets.UTF_8)
        val n = body.size
        out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        out.write(body)
        out.flush()
    }

    private fun readJson(input: DataInputStream): JSONObject {
        val n = try {
            input.readInt()
        } catch (e: IOException) {
            throw IperfException(IperfException.Kind.LOST, "no results from the server", e)
        }
        if (n <= 0 || n > MAX_JSON) throw IperfException(IperfException.Kind.PROTOCOL, "results of $n bytes")
        val body = ByteArray(n)
        input.readFully(body)
        return try {
            JSONObject(String(body, Charsets.UTF_8))
        } catch (e: Exception) {
            throw IperfException(IperfException.Kind.PROTOCOL, "results that are not JSON", e)
        }
    }

    companion object {
        const val DEFAULT_PORT = 5201

        // iperf3's test states (iperf_api.h).
        private const val TEST_START = 1
        private const val TEST_RUNNING = 2
        private const val TEST_END = 4
        private const val PARAM_EXCHANGE = 9
        private const val CREATE_STREAMS = 10
        private const val SERVER_TERMINATE = 11
        private const val EXCHANGE_RESULTS = 13
        private const val DISPLAY_RESULTS = 14
        private const val IPERF_DONE = 16
        private const val ACCESS_DENIED = -1
        private const val SERVER_ERROR = -2

        /** iperf3's TCP block, which the server is told to read and write in. */
        private const val BLOCK = 128 * 1024
        private const val SEND_CHUNK = 16 * 1024
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val CONTROL_TIMEOUT_MS = 10_000
        private const val TICK_MS = 250
        private const val NANOS = 1_000_000_000L
        private const val STALL_NANOS = 5 * NANOS
        private const val MAX_JSON = 1 shl 20

        private const val COOKIE_CHARS = "abcdefghijklmnopqrstuvwxyz234567"

        /** 36 characters and a terminating NUL: what iperf3 calls COOKIE_SIZE. */
        internal fun cookie(random: SecureRandom = SecureRandom()): ByteArray =
            ByteArray(37) { i -> if (i < 36) COOKIE_CHARS[random.nextInt(COOKIE_CHARS.length)].code.toByte() else 0 }

        internal fun params(seconds: Int, reverse: Boolean): JSONObject = JSONObject().apply {
            put("tcp", true)
            put("omit", 0)
            put("time", seconds)
            put("parallel", 1)
            if (reverse) put("reverse", true)
            put("len", BLOCK)
            put("pacing_timer", 1000)
            put("client_version", "3.17")
        }

        /**
         * The client's half of the results exchange. The server requires every key here; the
         * numbers the phone has no way to know (its own CPU share, its retransmits) go as the
         * values iperf3 itself uses for "not measured".
         */
        internal fun results(reverse: Boolean, bytes: Long, seconds: Double): JSONObject = JSONObject().apply {
            put("cpu_util_total", 0)
            put("cpu_util_user", 0)
            put("cpu_util_system", 0)
            put("sender_has_retransmits", if (reverse) -1 else 0)
            put(
                "streams",
                JSONArray().put(
                    JSONObject().apply {
                        put("id", 1)
                        put("bytes", bytes)
                        put("retransmits", -1)
                        put("jitter", 0)
                        put("errors", 0)
                        put("packets", 0)
                        put("start_time", 0)
                        put("end_time", seconds)
                    },
                ),
            )
        }
    }
}
