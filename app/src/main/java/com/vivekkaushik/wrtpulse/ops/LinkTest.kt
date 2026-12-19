package com.vivekkaushik.wrtpulse.ops

import kotlin.math.roundToInt

/** Which way a link test sends. Download is router → phone, as a phone's user means it. */
enum class LinkDirection { BOTH, DOWNLOAD, UPLOAD }

/** The radio the phone is associated to, as `iw dev` describes it. */
data class LinkRadio(val iface: String, val ssid: String, val channel: Int?, val freqMhz: Int?, val widthMhz: Int?) {
    /** "2.4", "5" or "6", or null when the frequency was not read. */
    val bandGhz: String?
        get() = when (freqMhz) {
            null -> null
            in 2400..2500 -> "2.4"
            in 5925..7125 -> "6"
            in 4900..5924 -> "5"
            else -> null
        }
}

/**
 * What the page reads before a test: whether the router has iperf3, where the phone's SSH
 * session comes from, and — when that is one of this router's own radios — the association
 * itself. [station] null means the phone reaches the router some other way (a cable, another
 * access point, a VPN), and a test then measures that path and not this router's radio.
 */
data class LinkProbe(
    val iperf: Boolean,
    val clientIp: String,
    val serverIp: String,
    val clientMac: String?,
    val station: Station?,
    val radio: LinkRadio?,
    val cores: Int,
    /** Something already listens on the test port: a test under way, or an iperf3 of the user's. */
    val portBusy: Boolean,
)

/** One line of /proc/stat: the jiffies a CPU has spent in all, idle, and in interrupt handling. */
data class CpuTimes(val total: Long, val idle: Long, val irq: Long)

/** How busy the router was between two reads of /proc/stat. */
data class CpuLoad(
    val busyPct: Int,
    /** The share spent in hard and soft interrupts: on a router, moving packets. */
    val irqPct: Int,
    /** Each core's own busy share, in core order; empty on a single-core read. */
    val cores: List<Int>,
) {
    val hottestCore: Int get() = cores.maxOrNull() ?: busyPct
}

/** One second of the monitor: the CPU counters and, when the phone is a station, its link. */
data class LinkTick(val cpu: Map<String, CpuTimes>, val signalDbm: Int?, val txMbps: Double?, val rxMbps: Double?)

/** One direction's outcome. */
data class LinkLeg(
    val download: Boolean,
    val mbps: Double,
    val seconds: Double,
    val perSecond: List<Double>,
    val retransmits: Int?,
    /** The router's busy share over the run, averaged; null when the monitor read nothing. */
    val cpuPct: Int?,
    val hottestCorePct: Int?,
    val irqPct: Int?,
    /** iperf3's own share of one core on the router, as it reported it. */
    val iperfCpuPct: Int?,
    val signalDbm: Int?,
    /** The rate the radio had negotiated in this leg's direction while it ran. */
    val phyMbps: Double?,
) {
    /** The router had nothing left: all cores together, or the one core doing the work. */
    val cpuLimited: Boolean
        get() = (cpuPct ?: 0) >= LinkTest.CPU_LIMIT_PCT || (hottestCorePct ?: 0) >= LinkTest.CORE_LIMIT_PCT
}

/**
 * An iperf3 server of the user's own, to test against instead of the router. The app only
 * dials it: whatever runs `iperf3 -s` there is the user's to start and stop.
 */
data class LinkServer(val host: String, val port: Int) {
    private val bracketed: String get() = if (':' in host) "[$host]" else host

    /** As the page writes it: an IPv6 address in brackets, the port only when it isn't iperf3's own. */
    val shown: String get() = bracketed + if (port != LinkTest.PORT) ":$port" else ""

    /** With its port always, for an error that says where nothing answered. */
    val address: String get() = "$bracketed:$port"
}

/** What the result card leads with. */
enum class LinkVerdict {
    /** The phone is not on one of this router's radios, so this was not a test of them. */
    NOT_WIFI,

    /** The router's CPU was flat out: the number is its ceiling, not the radio's. */
    CPU_LIMITED,

    /** The signal is weak enough to be the explanation. */
    WEAK_SIGNAL,

    /** Well under what the negotiated rate allows, with CPU to spare: airtime, interference. */
    BELOW_RATE,

    /** About what the negotiated rate can carry. */
    HEALTHY,

    /** Measured, with nothing to compare it to. */
    PLAIN,

    /** Against another server: every hop to it counts, not only this router's radio and CPU. */
    OWN_SERVER,
}

object LinkTest {
    const val PACKAGE = "iperf3"
    const val BINARY = "iperf3"
    const val PORT = 5201

    const val CPU_LIMIT_PCT = 90
    const val CORE_LIMIT_PCT = 95
    const val WEAK_SIGNAL_DBM = -72

    /**
     * TCP over Wi-Fi carries roughly half to two thirds of the negotiated rate once preambles,
     * acknowledgements and contention are paid for. Under a third, with the router idle, the
     * air is being lost to something else.
     */
    const val BELOW_RATE_SHARE = 0.3

    val DURATIONS = listOf(5, 10, 30)

    private val S = Commands.SECTION

    private fun sectioned(vararg parts: Pair<String, String>): String =
        parts.joinToString("; ") { (name, cmd) -> "echo $S $name; $cmd" }

    /**
     * One read for the page. The phone is found from the router's side — the client address of
     * the SSH session, its MAC from the neighbour table, that MAC among the associated stations
     * — so the app asks Android for nothing, and the answer is about the path the session, and
     * so the test, really takes.
     */
    val PROBE: String = sectioned(
        "iperf" to "command -v $BINARY 2>/dev/null || true",
        "conn" to "echo \"\$SSH_CONNECTION\"",
        "neigh" to "set -- \$SSH_CONNECTION; c=\"\${1#::ffff:}\"; " +
            "[ -n \"\$c\" ] && ip neigh show 2>/dev/null | grep -F \"\$c \" | head -n 4 || true",
        "stations" to Commands.ASSOC_COUNTS,
        "iw" to "iw dev 2>/dev/null || true",
        "cores" to "grep -c '^processor' /proc/cpuinfo 2>/dev/null || echo 1",
        "listen" to "netstat -ltn 2>/dev/null | grep -E '[:.]$PORT ' || true",
    )

    fun probe(output: String): LinkProbe {
        val parts = Parsers.sections(output)
        val conn = parts["conn"].orEmpty().trim().split(Regex("\\s+"))
        val client = conn.getOrNull(0).orEmpty().removePrefix("::ffff:")
        val server = conn.getOrNull(2).orEmpty().removePrefix("::ffff:")
        val mac = parts["neigh"].orEmpty().lineSequence()
            .filter { it.substringBefore(' ') == client }
            .firstNotNullOfOrNull { Regex("lladdr ([0-9A-Fa-f:]{17})").find(it)?.groupValues?.get(1)?.lowercase() }
        val station = mac?.let { m -> Parsers.stations(parts["stations"].orEmpty()).firstOrNull { it.mac == m } }
        return LinkProbe(
            iperf = parts["iperf"].orEmpty().isNotBlank(),
            clientIp = client,
            serverIp = server,
            clientMac = mac,
            station = station,
            radio = station?.let { st -> radios(parts["iw"].orEmpty()).firstOrNull { it.iface == st.iface } },
            cores = parts["cores"].orEmpty().trim().toIntOrNull()?.coerceAtLeast(1) ?: 1,
            portBusy = parts["listen"].orEmpty().isNotBlank(),
        )
    }

    /** `iw dev` → each interface with its SSID, channel and width. */
    internal fun radios(iwDev: String): List<LinkRadio> {
        val out = mutableListOf<LinkRadio>()
        var name: String? = null
        var ssid = ""
        var channel: Int? = null
        var freq: Int? = null
        var width: Int? = null
        fun flush() {
            name?.let { out += LinkRadio(it, ssid, channel, freq, width) }
            name = null; ssid = ""; channel = null; freq = null; width = null
        }
        iwDev.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("Interface ") -> { flush(); name = line.removePrefix("Interface ").trim() }
                line.startsWith("ssid ") -> ssid = line.removePrefix("ssid ")
                line.startsWith("channel ") -> {
                    channel = Regex("^channel (\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull()
                    freq = Regex("\\((\\d+) MHz\\)").find(line)?.groupValues?.get(1)?.toIntOrNull()
                    width = Regex("width: (\\d+) MHz").find(line)?.groupValues?.get(1)?.toIntOrNull()
                }
            }
        }
        flush()
        return out
    }

    /** An address that can go on a command line and into a socket: digits, hex, dots and colons. */
    fun safeAddress(ip: String): Boolean = ip.isNotEmpty() && ip.length <= 45 && ip.all { it.isLetterOrDigit() && it.code < 128 || it in ".:" } &&
        ip.any { it in ".:" }

    private fun isV4(ip: String) = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(ip)

    private val HOST_NAME = Regex("^[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)*\\.?$")

    /**
     * A server as the user typed it: `host`, `host:port`, an IPv6 address bare or in brackets,
     * or `[v6]:port`. The port is iperf3's own when none is given. Null when it is none of
     * these. The host only ever goes into a socket, never onto a command line.
     */
    fun parseServer(raw: String): LinkServer? {
        val s = raw.trim()
        if (s.isEmpty() || s.length > 261) return null
        val host: String
        val portText: String?
        when {
            s.startsWith("[") -> {
                val end = s.indexOf(']')
                if (end < 0) return null
                host = s.substring(1, end)
                val rest = s.substring(end + 1)
                if (rest.isNotEmpty() && !rest.startsWith(":")) return null
                portText = rest.removePrefix(":").takeIf { rest.isNotEmpty() }
                if (':' !in host) return null
            }
            s.count { it == ':' } == 1 -> {
                host = s.substringBefore(':')
                portText = s.substringAfter(':')
            }
            else -> {
                host = s
                portText = null
            }
        }
        val port = if (portText == null) PORT else portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val ok = if (':' in host) {
            host.length in 2..45 && host.all { it in "0123456789abcdefABCDEF:." }
        } else if (host.all { it.isDigit() || it == '.' }) {
            // All digits is an IPv4 address or a typo: `192.168.2.` is not a host name.
            isV4(host) && host.split('.').all { it.toInt() <= 255 }
        } else {
            host.length <= 253 && HOST_NAME.matches(host)
        }
        return if (ok) LinkServer(host, port) else null
    }

    /** An IPv6 literal, bracket-free, with a link-local's `%scope` only when it names a device. */
    private fun isV6(ip: String): Boolean {
        val addr = ip.substringBefore('%')
        return addr.length in 2..45 && ':' in addr && addr.all { it in "0123456789abcdefABCDEF:." } &&
            (!ip.contains('%') || DiagTarget.validDevice(ip.substringAfter('%')))
    }

    /** An address iperf3 can be held to with `-B`, safe inside single quotes. */
    private fun bindable(ip: String) = isV4(ip) || isV6(ip)

    /**
     * Starts a server for exactly one test and prints its PID first. The shell `exec`s iperf3
     * in its own place, so the PID printed is iperf3's (as [Commands.diagRun] does it). `-1`
     * has it exit when the test ends. It listens on [bind] alone — the router's own end of the
     * SSH session, IPv4 or IPv6 — and not on every interface.
     *
     * A phone that walks away mid-test leaves nobody to stop it, so a reaper is left behind
     * first: after [reapAfter] seconds it ends that PID, if it is still iperf3.
     */
    fun serverRun(bind: String?, reapAfter: Int): String {
        require(reapAfter in 1..600) { "not a reaper delay: $reapAfter" }
        val b = bind?.takeIf { bindable(it) }?.let { " -B '$it'" }.orEmpty()
        return "echo '$S pid' \$\$; " +
            "( sleep $reapAfter; [ \"\$(cat /proc/\$\$/comm 2>/dev/null)\" = $BINARY ] && kill \$\$ ) </dev/null >/dev/null 2>&1 & " +
            "exec $BINARY -s -1 -p $PORT$b --forceflush 2>&1"
    }

    /** What the page shows for [serverRun]: the server's own command line. */
    fun serverShown(bind: String?): String =
        "$BINARY -s -1 -p $PORT" + bind?.takeIf { bindable(it) }?.let { " -B $it" }.orEmpty()

    fun pidOf(line: String): Int? =
        Regex("^${Regex.escape(S)} pid (\\d+)$").find(line.trim())?.groupValues?.get(1)?.toIntOrNull()

    /** Ends a [serverRun] that is still there, then prints `gone` or `running`. */
    fun serverStop(pid: Int): String {
        require(pid > 1) { "not a PID to signal: $pid" }
        return "p=$pid; ours() { [ \"\$(cat /proc/\$p/comm 2>/dev/null)\" = $BINARY ]; }; " +
            "if ours; then kill \$p 2>/dev/null; sleep 1; ours && kill -KILL \$p 2>/dev/null && sleep 1; fi; " +
            "if ours; then echo running; else echo gone; fi"
    }

    /**
     * A reading a second for [seconds] seconds, on one channel: /proc/stat's CPU lines and,
     * when the phone is a station, its signal and rates. One stream and not an exec a second,
     * because a dropbear exec is itself work for the CPU being measured. The loop is bounded,
     * and a shell writing to a closed channel dies on the write, so nothing outlives the test.
     */
    fun monitor(seconds: Int, iface: String?, mac: String?): String {
        require(seconds in 1..600) { "not a monitor length: $seconds" }
        val sta = if (iface != null && mac != null && DiagTarget.validDevice(iface) && Regex("^[0-9a-f:]{17}$").matches(mac)) {
            "iw dev '$iface' station get '$mac' 2>/dev/null | grep -E 'signal:|bitrate:'; "
        } else {
            ""
        }
        return "i=0; while [ \$i -lt $seconds ]; do echo $S tick; grep '^cpu' /proc/stat; ${sta}echo $S end; sleep 1; i=\$((i+1)); done"
    }

    /** Folds the [monitor] stream's lines into ticks: feed every line, a tick comes back at each end marker. */
    class TickReader {
        private val cpu = linkedMapOf<String, CpuTimes>()
        private var signal: Int? = null
        private var tx: Double? = null
        private var rx: Double? = null

        fun feed(raw: String): LinkTick? {
            val line = raw.trim()
            when {
                line == "$S tick" -> { cpu.clear(); signal = null; tx = null; rx = null }
                line == "$S end" -> return if (cpu.isEmpty()) null else LinkTick(cpu.toMap(), signal, tx, rx)
                line.startsWith("cpu") -> cpuTimes(line)?.let { (name, t) -> cpu[name] = t }
                line.startsWith("signal:") ->
                    signal = Regex("(-?\\d+)").find(line.removePrefix("signal:"))?.groupValues?.get(1)?.toIntOrNull()
                line.startsWith("tx bitrate:") -> tx = rate(line)
                line.startsWith("rx bitrate:") -> rx = rate(line)
            }
            return null
        }

        private fun rate(line: String): Double? =
            Regex("([0-9.]+) MBit/s").find(line)?.groupValues?.get(1)?.toDoubleOrNull()
    }

    /** `cpu0 4705 150 1120 16250 520 0 30 …` → its name and counters. */
    internal fun cpuTimes(line: String): Pair<String, CpuTimes>? {
        val f = line.trim().split(Regex("\\s+"))
        if (f.isEmpty() || !Regex("^cpu\\d*$").matches(f[0])) return null
        val v = f.drop(1).mapNotNull { it.toLongOrNull() }
        if (v.size < 4) return null
        // user nice system idle iowait irq softirq steal
        return f[0] to CpuTimes(
            total = v.take(8).sum(),
            idle = v[3] + (v.getOrNull(4) ?: 0),
            irq = (v.getOrNull(5) ?: 0) + (v.getOrNull(6) ?: 0),
        )
    }

    /** The load between two ticks, or null when no time passed between them. */
    fun load(from: LinkTick, to: LinkTick): CpuLoad? {
        fun pct(name: String, pick: (CpuTimes) -> Long): Int? {
            val a = from.cpu[name] ?: return null
            val b = to.cpu[name] ?: return null
            val total = b.total - a.total
            if (total <= 0) return null
            return ((pick(b) - pick(a)).toDouble() / total * 100).roundToInt().coerceIn(0, 100)
        }
        val busy = pct("cpu") { it.total - it.idle } ?: return null
        val cores = to.cpu.keys.filter { it != "cpu" }.sortedBy { it.removePrefix("cpu").toIntOrNull() ?: 0 }
            .mapNotNull { name -> pct(name) { it.total - it.idle } }
        return CpuLoad(busy, pct("cpu") { it.irq } ?: 0, cores)
    }

    /**
     * What the result leads with, from the best leg. [onWifi] is whether the phone was found
     * among this router's stations at all.
     */
    fun verdict(onWifi: Boolean, legs: List<LinkLeg>, own: Boolean = false): LinkVerdict {
        if (legs.isEmpty()) return LinkVerdict.PLAIN
        if (own) {
            // A weak signal is still the radio's; the rest of the verdicts weigh this router alone.
            val weak = onWifi && legs.mapNotNull { it.signalDbm }.minOrNull()?.let { it <= WEAK_SIGNAL_DBM } == true
            return if (weak) LinkVerdict.WEAK_SIGNAL else LinkVerdict.OWN_SERVER
        }
        if (!onWifi) return LinkVerdict.NOT_WIFI
        if (legs.any { it.cpuLimited }) return LinkVerdict.CPU_LIMITED
        val signal = legs.mapNotNull { it.signalDbm }.minOrNull()
        if (signal != null && signal <= WEAK_SIGNAL_DBM) return LinkVerdict.WEAK_SIGNAL
        val shares = legs.mapNotNull { leg -> leg.phyMbps?.takeIf { it > 0 }?.let { leg.mbps / it } }
        if (shares.isEmpty()) return LinkVerdict.PLAIN
        return if (shares.max() < BELOW_RATE_SHARE) LinkVerdict.BELOW_RATE else LinkVerdict.HEALTHY
    }
}
