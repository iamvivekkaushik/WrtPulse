package com.vivekkaushik.wrtpulse.ops

/**
 * The tools on System › Diagnostics, one chip each. [binary] is the busybox applet behind it;
 * what actually runs on a given router is its [DiagProgram].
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

    /** The busybox applet's own program: what the chip runs until the router is read. */
    val busybox: DiagProgram
        get() = when (this) {
            PING -> DiagProgram.PING
            TRACEROUTE -> DiagProgram.TRACEROUTE
            NSLOOKUP -> DiagProgram.NSLOOKUP
            PING6 -> DiagProgram.PING6
            TRACEROUTE6 -> DiagProgram.TRACEROUTE6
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

/**
 * What a chip runs on this router. [binary] is what the shell execs, and what a Stop checks the
 * PID still belongs to; the family ([familyFor]) and [options] go before the interface and the
 * target.
 *
 * The IPv4 chips say `-4` for a name or an IPv4 address. OpenWrt builds busybox's ping and
 * traceroute with their IPv6 half (PING6, TRACEROUTE6) and without FEATURE_PREFER_IPV4_ADDRESS,
 * so for a name that has both families they take the address the resolver lists first: the
 * IPv6 one, wherever IPv6 routes out. Both take `-4` however busybox was built; without that
 * half they only know IPv4 anyway.
 *
 * The busybox applet, unless the router has iputils' ping (from the offer on this page, or
 * System › Packages). Then `ping` is that one: it sits in /usr/bin, ahead of busybox's /bin on
 * OpenWrt's PATH, and it too takes either family for a name unless told. OpenWrt's iputils-ping
 * installs no `ping6` (that symlink is a build option, off by default), so a router without
 * busybox's ping6 gets `ping -6` on the Ping6 chip.
 *
 * A router without busybox's traceroute6 gets iputils' tracepath on the Traceroute6 chip, from
 * iputils-tracepath, which installs /usr/bin/tracepath alone. It is not traceroute: it has no
 * interface option, waits a fixed second a probe, and prints its own lines (see
 * [Parsers.traceHops]).
 */
enum class DiagProgram(
    val tool: DiagTool,
    val binary: String,
    /**
     * `-4` or `-6` for a program that would otherwise pick the family itself; null for one that
     * has its own. A run puts it in through [familyFor].
     */
    val family: String?,
    val options: String,
    /**
     * How it is told which interface to leave by. Not the same letter everywhere: in busybox
     * traceroute `-I` means "probe with ICMP", and the interface is `-i`. nslookup has no such
     * option at all.
     */
    val interfaceFlag: String?,
    /** Said under the chips while it is the one picked: why the command isn't the applet's. */
    val note: String? = null,
) {
    PING(DiagTool.PING, "ping", "-4", PING_OPTIONS, "-I"),
    TRACEROUTE(DiagTool.TRACEROUTE, "traceroute", "-4", TRACE_OPTIONS, "-i"),
    NSLOOKUP(DiagTool.NSLOOKUP, "nslookup", null, "", null),
    PING6(DiagTool.PING6, "ping6", null, PING_OPTIONS, "-I"),
    TRACEROUTE6(DiagTool.TRACEROUTE6, "traceroute6", null, TRACE_OPTIONS, "-i"),
    IPUTILS_PING(
        DiagTool.PING, "ping", "-4", IPUTILS_PING_OPTIONS, "-I",
        note = "ping here is iputils', from iputils-ping, not busybox's. -n stops it looking up names " +
            "for the addresses that reply.",
    ),
    IPUTILS_PING6(
        DiagTool.PING6, "ping", "-6", IPUTILS_PING_OPTIONS, "-I",
        note = "This router's busybox has no ping6, so Ping6 runs iputils' ping -6. -n stops it looking " +
            "up names for the addresses that reply.",
    ),
    TRACEPATH(
        DiagTool.TRACEROUTE6, "tracepath", "-6", TRACEPATH_OPTIONS, null,
        note = "This router's busybox has no traceroute6, so Traceroute6 runs iputils' tracepath -6. " +
            "It has no option for the interface to leave by. With no terminal to write to, it holds " +
            "its hops back and prints them in batches, often all at the end; a Stop loses the ones " +
            "it hasn't printed.",
    ),
    ;

    /** The program as the page names it: `ping -6`, `ping6`, `tracepath -6`. */
    val runsAs: String get() = listOfNotNull(binary, family).joinToString(" ")

    /**
     * [family] for a run against a [kind] of target. An IPv6 address on an IPv4 chip goes without
     * it: `-4` would only make the tool refuse the address, and an address has no family to
     * choose. The IPv6 chips keep theirs for an IPv4 address, which fails there either way.
     */
    fun familyFor(kind: TargetKind): String? = family?.takeUnless { !tool.v6 && kind == TargetKind.IPV6 }

    companion object {
        /**
         * What [tool] runs as on a router the probe read as [probe]: its busybox applet, or
         * iputils' ping where that is the router's `ping`, or tracepath for a missing
         * traceroute6. Null for an IPv6 tool the router has nothing for.
         */
        fun of(tool: DiagTool, probe: DiagProbe): DiagProgram? = when (tool) {
            DiagTool.PING -> if (probe.iputilsPing) IPUTILS_PING else PING
            DiagTool.TRACEROUTE -> TRACEROUTE
            DiagTool.NSLOOKUP -> NSLOOKUP
            // Busybox's ping6 wherever the router has it; iputils' ping only stands in for it.
            DiagTool.PING6 -> when {
                PING6.binary in probe.tools -> PING6
                probe.iputilsPing -> IPUTILS_PING6
                else -> null
            }
            // Likewise busybox's traceroute6 wherever the router has it, and tracepath only without.
            DiagTool.TRACEROUTE6 -> when {
                TRACEROUTE6.binary in probe.tools -> TRACEROUTE6
                TRACEPATH.binary in probe.tools -> TRACEPATH
                else -> null
            }
        }
    }
}

/** Five echo requests, as LuCI sends. */
private const val PING_OPTIONS = "-c ${Commands.DIAG_PING_COUNT}"

/**
 * The same, and numeric. Without `-n` iputils' ping asks DNS for a name for each new address
 * that replies, before it prints the reply, so a run stalls on the resolver's timeout when DNS
 * is what is broken; it skips that by itself only for a target typed as an address. Busybox's
 * ping never looks names up, and takes `-n` only to ignore it.
 */
private const val IPUTILS_PING_OPTIONS = "-n $PING_OPTIONS"

/** One probe a hop, a short wait for each, a hop limit, and no reverse lookups. */
private const val TRACE_OPTIONS = "-n -q 1 -w ${Commands.DIAG_TRACE_WAIT} -m ${Commands.DIAG_TRACE_HOPS}"

/**
 * The same hop limit and no reverse lookups. The wait isn't tracepath's to change: a second a
 * probe, up to three a hop.
 */
private const val TRACEPATH_OPTIONS = "-n -m ${Commands.DIAG_TRACE_HOPS}"

/**
 * A package the page offers when IPv6 routes out but an IPv6 chip has nothing to run: iputils'
 * stand-in for the busybox applet the router was built without. Each goes through the
 * install-consent plan on its own, so one can be had without the other. [consent] is what the
 * dialog says the install changes on the router.
 */
enum class DiagOffer(val tool: DiagTool, val pkg: String, val program: DiagProgram, val consent: String) {
    PING6(
        DiagTool.PING6, "iputils-ping", DiagProgram.IPUTILS_PING6,
        "Adds iputils' ping at /usr/bin/ping, with kmod-crypto-md5, a kernel module it needs. " +
            "/usr/bin comes before busybox's /bin on the router's PATH, so from then on ping on this " +
            "router is iputils', in the terminal and in scripts too. On this page Ping runs ping -4 " +
            "and Ping6 ping -6. Busybox's own ping stays at /bin/ping.",
    ),
    TRACEROUTE6(
        DiagTool.TRACEROUTE6, "iputils-tracepath", DiagProgram.TRACEPATH,
        "Adds iputils' tracepath at /usr/bin/tracepath, and nothing else: ping, traceroute and the " +
            "rest of busybox stay as they are. Traceroute6 then runs tracepath -6. It has no option " +
            "for the interface to leave by, so those runs go where the routing table sends them. With " +
            "no terminal to write to, it prints its hops in batches, often all at the end, and a Stop " +
            "loses the ones it held back.",
    ),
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
