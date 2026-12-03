package com.vivekkaushik.wrtpulse.ops

/**
 * The tools on System › Diagnostics. [binary] is what runs on the router, and what a Stop
 * checks the PID still belongs to before it signals it.
 *
 * All five are busybox applets on a stock OpenWrt image. ping, traceroute and nslookup are
 * always built in; the two IPv6 ones are configurable, so the screen asks `command -v` first.
 */
enum class DiagTool(val binary: String, val label: String, val v6: Boolean) {
    PING("ping", "Ping", false),
    TRACEROUTE("traceroute", "Traceroute", false),
    NSLOOKUP("nslookup", "DNS lookup", false),
    PING6("ping6", "Ping6", true),
    TRACEROUTE6("traceroute6", "Traceroute6", true),
    ;

    val isPing: Boolean get() = this == PING || this == PING6

    /**
     * How the tool is told which interface to leave by. Not the same letter everywhere: in
     * busybox traceroute `-I` means "probe with ICMP", and the interface is `-i`. nslookup
     * has no such option at all.
     */
    val interfaceFlag: String?
        get() = when (this) {
            PING, PING6 -> "-I"
            TRACEROUTE, TRACEROUTE6 -> "-i"
            NSLOOKUP -> null
        }

    /**
     * How long the app lets a run go before it stops it itself. Every command already has its
     * own bound (a ping count, a hop limit and a per-hop wait); this is for a name lookup that
     * hangs on a dead resolver, or anything else the flags do not cover.
     */
    val watchdogMs: Long
        get() = when (this) {
            PING, PING6 -> 60_000
            TRACEROUTE, TRACEROUTE6 -> 120_000
            NSLOOKUP -> 45_000
        }
}

enum class TargetKind { HOSTNAME, IPV4, IPV6 }

/** What the target field holds: something to run against, or why not. */
sealed interface TargetCheck {
    data class Ok(val target: String, val kind: TargetKind) : TargetCheck
    data class Bad(val reason: String) : TargetCheck
}

/**
 * The target field's gate. It goes onto the router's command line, so it has to be nothing but
 * a hostname, an IPv4 address or an IPv6 address — no leading dash for the tool to read as an
 * option, no space to split it into two arguments, no quote, `$`, `;` or backtick for a shell.
 *
 * It is quoted with [Commands.escapeValue] as well; this is what makes the quoting moot.
 */
object DiagTarget {

    /** The longest name DNS can carry, written out without its trailing dot. */
    const val MAX_LENGTH = 253

    private const val MAX_LABEL = 63

    fun check(raw: String): TargetCheck {
        // A pasted address often brings a space or a newline with it; one inside is refused.
        val text = raw.trim()
        if (text.isEmpty()) return TargetCheck.Bad("Enter a hostname or an IP address.")
        if (text.startsWith("-")) return TargetCheck.Bad("A target can't start with a dash.")
        if (text.any { it.isWhitespace() }) return TargetCheck.Bad("A target can't contain spaces.")
        if (text.length > MAX_LENGTH + 1) return TargetCheck.Bad("Too long: a hostname is at most $MAX_LENGTH characters.")
        if (text.contains(':')) {
            return if (ipv6(text)) TargetCheck.Ok(text, TargetKind.IPV6)
            else TargetCheck.Bad("Not a valid IPv6 address.")
        }
        if (text.any { !(it.isAsciiLetterOrDigit() || it == '.' || it == '-' || it == '_') }) {
            return TargetCheck.Bad("Only letters, digits, dots and dashes.")
        }
        val name = text.removeSuffix(".")
        if (name.length > MAX_LENGTH) return TargetCheck.Bad("Too long: a hostname is at most $MAX_LENGTH characters.")
        val labels = name.split('.')
        // No top-level domain is all digits, so a name ending in one is an address — and must be
        // a whole one. inet_aton would read "10.1" as 10.0.0.1 and "010.1.1.1" as 8.1.1.1. It
        // reads every part in base 0, so a last part in hex is a number to it as well:
        // "0x7f000001" is 127.0.0.1, and "1.0x1" is 1.0.0.1.
        val last = labels.last()
        if (last.isNotEmpty() && (last.all { it in '0'..'9' } || HEX.matches(last))) {
            return if (IpMath.valid(name)) TargetCheck.Ok(name, TargetKind.IPV4)
            else TargetCheck.Bad("Not a valid IPv4 address.")
        }
        for (label in labels) {
            if (label.isEmpty()) return TargetCheck.Bad("Empty part between dots.")
            if (label.length > MAX_LABEL) return TargetCheck.Bad("Each part of a hostname is at most $MAX_LABEL characters.")
            if (label.startsWith("-") || label.endsWith("-")) {
                return TargetCheck.Bad("A part of a hostname can't start or end with a dash.")
            }
        }
        return TargetCheck.Ok(text, TargetKind.HOSTNAME)
    }

    /**
     * An IPv6 literal, decided here rather than by `InetAddress`: on Android that falls back to
     * a DNS lookup for anything it cannot parse, which is not something to do per keystroke.
     * No zone suffix (`%br-lan`) — the source interface picker says which link to use.
     */
    fun ipv6(text: String): Boolean {
        if (text.length > 45) return false
        if (text.any { !(it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.') }) return false
        val gap = text.indexOf("::")
        if (gap >= 0 && text.indexOf("::", gap + 1) >= 0) return false
        val head = if (gap >= 0) text.substring(0, gap) else text
        val tail = if (gap >= 0) text.substring(gap + 2) else ""
        val groups = (if (head.isEmpty()) emptyList() else head.split(':')) +
            (if (tail.isEmpty()) emptyList() else tail.split(':'))
        // A dotted quad may stand in for the last two groups, and only there.
        val last = groups.lastOrNull()
        val quad = last != null && last.contains('.') && (gap < 0 || tail.isNotEmpty())
        var count = 0
        groups.forEachIndexed { i, g ->
            if (quad && i == groups.lastIndex) {
                if (!IpMath.valid(g)) return false
                count += 2
            } else {
                if (g.isEmpty() || g.length > 4 || g.contains('.')) return false
                count++
            }
        }
        return if (gap >= 0) count <= 7 else count == 8
    }

    /**
     * A Linux interface name as the router reported it: at most 15 characters, nothing that
     * could start an option or leave the quotes it is put in.
     */
    fun validDevice(name: String): Boolean = DEVICE.matches(name)

    private val DEVICE = Regex("^[A-Za-z0-9][A-Za-z0-9_.@-]{0,14}$")

    /** A number as inet_aton reads one in hex. */
    private val HEX = Regex("^0[xX][0-9a-fA-F]+$")

    private fun Char.isAsciiLetterOrDigit() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
}

/** One echo reply line of ping or ping6. [seq] counts from 0 whichever ping printed it. */
data class PingReply(val seq: Int, val timeMs: Double, val duplicate: Boolean)

/** The closing lines ping prints when it finishes or is interrupted. */
data class PingSummary(val transmitted: Int, val received: Int, val lossPct: Int)

/**
 * A ping run's numbers so far. Busybox prints nothing for a request that times out, so loss
 * while it runs is counted from gaps: every sequence number below the highest one answered
 * was sent, and the ones that never came back were lost. The summary line, once it arrives,
 * is the router's own count and replaces the estimate.
 */
data class PingStats(
    val answered: Set<Int> = emptySet(),
    val minMs: Double? = null,
    val maxMs: Double? = null,
    val sumMs: Double = 0.0,
    val highestSeq: Int = -1,
    val summary: PingSummary? = null,
) {
    val replies: Int get() = summary?.received ?: answered.size

    val avgMs: Double? get() = if (answered.isEmpty()) null else sumMs / answered.size

    val lossPct: Int?
        get() = summary?.lossPct ?: if (highestSeq < 0) null else {
            val sent = highestSeq + 1
            (sent - answered.size) * 100 / sent
        }

    fun add(line: String): PingStats {
        Parsers.pingReply(line)?.let { reply ->
            // A duplicate is the same request answered twice; it is not another reply.
            if (reply.duplicate || reply.seq in answered) return this
            return copy(
                answered = answered + reply.seq,
                minMs = minOf(minMs ?: reply.timeMs, reply.timeMs),
                maxMs = maxOf(maxMs ?: reply.timeMs, reply.timeMs),
                sumMs = sumMs + reply.timeMs,
                highestSeq = maxOf(highestSeq, reply.seq),
            )
        }
        Parsers.pingSummary(line)?.let { return copy(summary = it) }
        return this
    }
}
