package com.vivekkaushik.wrtpulse.ops

import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import kotlin.math.roundToInt

/**
 * Where the router's own resolver, dnsmasq, sends the questions it can't answer from its cache.
 *
 * [OTHER] is never picked here: dnsmasq is told to ignore the uplinks' resolvers (`noresolv`)
 * and ask a `server` list someone set in LuCI or the terminal, so the uplinks' `dns` and
 * `peerdns` change nothing. The page says so rather than staging a change that would do nothing.
 */
enum class DnsMode(@param:StringRes val label: Int) {
    ISP(R.string.dns_mode_isp),
    CUSTOM(R.string.dns_mode_custom),
    DOH(R.string.dns_mode_doh),
    OTHER(R.string.dns_mode_other),
}

/**
 * A provider: its plain resolvers for Custom and its DNS over HTTPS endpoint, as LuCI's
 * https-dns-proxy provider files have them (`bootstrap` is what the proxy resolves the
 * endpoint's name with). NextDNS has no plain pair everyone can use: its addresses are the
 * profile's own, so Custom leaves them to be typed, and DNS over HTTPS adds the profile ID to
 * [doh].
 */
enum class DnsPreset(
    val label: String,
    val plain: List<String>,
    val doh: String,
    val bootstrap: String,
    @param:StringRes val blurb: Int,
) {
    CLOUDFLARE(
        "Cloudflare", listOf("1.1.1.1", "1.0.0.1"),
        "https://cloudflare-dns.com/dns-query", "1.1.1.1,1.0.0.1,2606:4700:4700::1111,2606:4700:4700::1001",
        R.string.dns_preset_cloudflare,
    ),
    QUAD9(
        "Quad9", listOf("9.9.9.9", "149.112.112.112"),
        "https://dns.quad9.net/dns-query", "9.9.9.9,149.112.112.112,2620:fe::fe,2620:fe::9",
        R.string.dns_preset_quad9,
    ),
    GOOGLE(
        "Google", listOf("8.8.8.8", "8.8.4.4"),
        "https://dns.google/dns-query", "8.8.8.8,8.8.4.4,2001:4860:4860::8888,2001:4860:4860::8844",
        R.string.dns_preset_google,
    ),
    ADGUARD(
        "AdGuard", listOf("94.140.14.14", "94.140.15.15"),
        "https://dns.adguard-dns.com/dns-query", "94.140.14.140,94.140.14.141,2a10:50c0::1:ff,2a10:50c0::2:ff",
        R.string.dns_preset_adguard,
    ),
    NEXTDNS(
        "NextDNS", emptyList(),
        "https://dns.nextdns.io/", "45.90.28.49,45.90.30.49,2a07:a8c0::,2a07:a8c1::",
        R.string.dns_preset_nextdns,
    ),
    ;

    companion object {
        /** The preset whose plain pair this is, in either order; null for anything else. */
        fun ofPlain(servers: List<String>): DnsPreset? =
            entries.firstOrNull { it.plain.isNotEmpty() && it.plain.toSet() == servers.toSet() }

        /** The preset an https-dns-proxy `resolver_url` is, with a NextDNS profile ID after it. */
        fun ofUrl(url: String?): Pair<DnsPreset, String>? {
            val u = url?.trim() ?: return null
            entries.firstOrNull { it != NEXTDNS && it.doh == u }?.let { return it to "" }
            if (u.startsWith(NEXTDNS.doh)) {
                val id = u.removePrefix(NEXTDNS.doh)
                if (Dns.validNextDnsId(id)) return NEXTDNS to id
            }
            return null
        }
    }
}

/** A `config interface` as uci has it: only the options this page reads. */
data class DnsIface(
    val name: String,
    val proto: String,
    val peerdns: String? = null,
    val dns: List<String> = emptyList(),
    val disabled: Boolean = false,
) {
    /** netifd's default: a missing `peerdns` is 1. */
    val usesPeerDns: Boolean get() = peerdns?.trim() != "0"
    val static: Boolean get() = proto == "static"
    val v6Only: Boolean get() = proto == "dhcpv6"
}

/** A `config dnsmasq`, and what https-dns-proxy keeps in it. */
data class DnsmasqConf(
    val section: String,
    val noresolv: String? = null,
    val servers: List<String> = emptyList(),
    /** Entries https-dns-proxy added to `server` and remembers so it can take them out. */
    val dohServers: List<String> = emptyList(),
    /** What `server` held before https-dns-proxy started; null when it keeps no backup. */
    val backupServers: List<String>? = null,
    val backupNoresolv: String? = null,
    val resolvfile: String? = null,
) {
    val ignoresResolvFile: Boolean get() = noresolv?.trim() == "1"

    /** Upstream servers, not `/domain/` forwardings or local-only names. */
    val upstreams: List<String> get() = servers.filter { !it.startsWith("/") && it.isNotBlank() }

    val managedByDoh: Boolean get() = dohServers.isNotEmpty() || backupServers != null || backupNoresolv != null
}

/** One `config https-dns-proxy` instance. */
data class DohInstance(
    val section: String,
    val url: String? = null,
    val bootstrap: String? = null,
    val listenAddr: String? = null,
    val listenPort: String? = null,
) {
    /** The `server` entry the proxy gives dnsmasq for this instance, as its init script writes it. */
    fun serverEntry(index: Int, globalAddr: String?): String {
        val addr = listenAddr?.trim()?.ifEmpty { null } ?: globalAddr?.trim()?.ifEmpty { null } ?: "127.0.0.1"
        val shown = when (addr) {
            "0.0.0.0", "::ffff:0.0.0.0" -> "127.0.0.1"
            "::" -> "::1"
            else -> addr
        }
        return "$shown#${listenPort?.trim()?.ifEmpty { null } ?: (5053 + index).toString()}"
    }

    /** `cloudflare-dns.com`, for the lists. */
    val host: String? get() = url?.substringAfter("://", "")?.substringBefore('/')?.ifEmpty { null }
}

/** One `nameserver` of the resolv file dnsmasq reads, under the interface netifd wrote it for. */
data class ResolvEntry(val address: String, val iface: String?)

/** Everything [Commands.DNS_STATE] reads. */
data class DnsState(
    val ifaces: List<DnsIface> = emptyList(),
    val wanZone: Set<String> = emptySet(),
    val links: List<WanLink> = emptyList(),
    val dnsmasq: List<DnsmasqConf> = emptyList(),
    val resolv: List<ResolvEntry> = emptyList(),
    /** The resolv file that was read; null when none was there. */
    val resolvFile: String? = null,
    val dohInstalled: Boolean = false,
    val dohVersion: String? = null,
    /** https-dns-proxy processes running. */
    val dohRunning: Int = 0,
    val dohBoot: Boolean = false,
    val doh: List<DohInstance> = emptyList(),
    /** `https-dns-proxy.config.*`: dnsmasq_config_update, force_dns, listen_addr. */
    val dohGlobal: Map<String, String> = emptyMap(),
    /**
     * Uncommitted uci lines per package: network, https-dns-proxy and dhcp. A count the read
     * couldn't tie to a package is under [ANY_PACKAGE].
     */
    val uncommittedIn: Map<String, Int> = emptyMap(),
) {
    /** Uncommitted uci lines in network, https-dns-proxy and dhcp together. */
    val uncommitted: Int get() = uncommittedIn.values.sum()

    /** The packages that hold uncommitted lines, those Apply's [commits] write first. */
    fun uncommittedOutside(commits: Set<String>): Int =
        uncommittedIn.filterKeys { it != ANY_PACKAGE && it !in commits }.values.sum()

    /** The dnsmasq that answers the LAN. https-dns-proxy's `*` takes them all; this page reads the first. */
    val main: DnsmasqConf? get() = dnsmasq.firstOrNull()

    companion object {
        /** The packages the read counts uncommitted lines in. */
        val PACKAGES = setOf("network", "https-dns-proxy", "dhcp")

        /** A count with no package named. */
        const val ANY_PACKAGE = "*"
    }

    /** The `server` entries https-dns-proxy's instances give dnsmasq. */
    val dohEntries: List<String>
        get() = doh.mapIndexed { i, d -> d.serverEntry(i, dohGlobal["listen_addr"]) }

    /** `dnsmasq_config_update '-'`: the proxy runs but leaves dnsmasq alone. */
    val dohLeavesDnsmasq: Boolean get() = dohGlobal["dnsmasq_config_update"]?.trim() == "-"

    val forceDns: Boolean get() = dohGlobal["force_dns"]?.trim() != "0"
}

/** What the page edits: the mode and its fields. */
data class DnsDraft(
    val mode: DnsMode,
    val primary: String = "",
    val secondary: String = "",
    /** A third server and on, kept as the router has them; a preset drops them. */
    val extra: List<String> = emptyList(),
    /** The DNS over HTTPS provider; null keeps the router's own URL, which isn't one of [DnsPreset]. */
    val doh: DnsPreset? = null,
    val nextDnsId: String = "",
) {
    val servers: List<String> get() = (listOf(primary.trim(), secondary.trim()) + extra).filter { it.isNotEmpty() }
}

/** How the change runs: what is stopped, started and reloaded around the uci batch. */
data class DnsSteps(
    val netOps: List<String>,
    val dohOps: List<String>,
    /** https-dns-proxy stops before the batch (restoring dnsmasq), and starts after it. */
    val stopDoh: Boolean,
    val startDoh: Boolean,
    /** Leaving DNS over HTTPS: it stays off after a reboot. */
    val disableDoh: Boolean,
) {
    val ops: List<String> get() = netOps + dohOps
    val reloadNetwork: Boolean get() = netOps.isNotEmpty()

    /** The packages Apply commits: network for the uplinks' lines, https-dns-proxy for the provider's. */
    val commits: Set<String> get() = buildSet {
        if (netOps.isNotEmpty()) add("network")
        if (dohOps.isNotEmpty()) add("https-dns-proxy")
    }

    /**
     * What Apply leaves committed: [commits], and dhcp when it starts or stops https-dns-proxy,
     * whose init script commits dhcp after adding or removing its dnsmasq entries — and with them
     * any dhcp line left uncommitted from outside the app.
     */
    val writes: Set<String> get() = if (stopDoh || startDoh) commits + "dhcp" else commits
    val isEmpty: Boolean get() = ops.isEmpty() && !stopDoh && !startDoh && !disableDoh

    /** The pending bar's count: each uci line, and each service step that isn't one. */
    val count: Int get() = ops.size + (if (startDoh || disableDoh) 1 else 0)
}

/**
 * One line of "answering now". [source] is what the screen shows after [via]: a uci option
 * (`peerdns`, `dns`, `server`) or an instance's host, as they are, or the app's words for an
 * instance without either; [kind] is what the tag is worked out from.
 */
data class DnsAnswerer(val address: String, val via: String, val source: UiText, val kind: Kind) {
    enum class Kind { SERVER, PEERDNS, DNS, DOH }
}

/** A lookup run on the router through its own dnsmasq. */
data class DnsLookup(
    val name: String,
    val addresses: List<String>,
    /** Measured on the router, to /proc/uptime's hundredth of a second. */
    val ms: Int?,
    /** Why it failed: the app's words, or the line nslookup printed (verbatim). */
    val error: UiText?,
) {
    val ok: Boolean get() = error == null && addresses.isNotEmpty()
}

object Dns {

    /** The package that does DNS over HTTPS. */
    const val DOH_PACKAGE = "https-dns-proxy"

    private val SECTION = Regex("^[A-Za-z0-9_]{1,64}$")
    private val NEXTDNS_ID = Regex("^[A-Za-z0-9]{4,32}$")

    fun safeSection(name: String): Boolean = SECTION.matches(name)

    /** A NextDNS profile ID: what my.nextdns.io shows, `abc123`. It lands in a URL, so letters and digits only. */
    fun validNextDnsId(id: String): Boolean = NEXTDNS_ID.matches(id)

    /** A resolver's address: a whole IPv4 or IPv6 literal, nothing a shell or uci would read further. */
    fun validServer(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t != text) return false
        return if (t.contains(':')) DiagTarget.ipv6(t) else IpMath.valid(t) && t.split('.').size == 4 &&
            t.split('.').all { it.isNotEmpty() && it.all { c -> c in '0'..'9' } && (it == "0" || !it.startsWith("0")) }
    }

    /** The router asking itself: a loop, not a resolver. */
    fun loopback(text: String): Boolean = text.startsWith("127.") || text == "::1" || text == "0.0.0.0" || text == "::"

    // ---- reading ----

    /** [Commands.DNS_STATE] → the page's state. */
    fun state(output: String): DnsState {
        val s = Parsers.sections(output)
        val net = Parsers.uciShow(s["net"].orEmpty())
        val dhcp = Parsers.uciShow(s["dhcp"].orEmpty())
        val hdp = Parsers.uciShow(s["hdp"].orEmpty())
        val pkg = s["pkg"].orEmpty().trim()
        val (resolvFile, resolv) = resolv(s["resolv"].orEmpty())
        return DnsState(
            ifaces = ifaces(net),
            wanZone = Parsers.firewallZones(Parsers.uciShow(s["fw"].orEmpty()))
                .filter { it.name == "wan" }.flatMap { it.networks }.toSet(),
            links = Parsers.wanLinks(s["dump"].orEmpty().ifBlank { "{}" }),
            dnsmasq = dnsmasq(dhcp),
            resolv = resolv,
            resolvFile = resolvFile,
            dohInstalled = pkg.startsWith("present"),
            dohVersion = pkg.removePrefix("present").trim().ifEmpty { null },
            dohRunning = s["pids"].orEmpty().trim().split(Regex("\\s+")).count { it.isNotEmpty() && it.all { c -> c.isDigit() } },
            dohBoot = s["boot"].orEmpty().trim() == "enabled",
            doh = dohInstances(hdp),
            dohGlobal = hdp.filterKeys { it.startsWith("https-dns-proxy.config.") }
                .mapKeys { it.key.removePrefix("https-dns-proxy.config.") },
            uncommittedIn = uncommittedIn(s["changes"].orEmpty()),
        )
    }

    /** `network 2` per line; a bare count (an older read) belongs to no one package. */
    private fun uncommittedIn(text: String): Map<String, Int> = buildMap {
        text.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            val parts = line.split(Regex("\\s+"))
            when {
                parts.size == 2 && parts[1].toIntOrNull() != null -> put(parts[0], (get(parts[0]) ?: 0) + parts[1].toInt())
                parts.size == 1 && parts[0].toIntOrNull() != null -> put(DnsState.ANY_PACKAGE, (get(DnsState.ANY_PACKAGE) ?: 0) + parts[0].toInt())
            }
        }
    }

    private fun list(v: String?): List<String> =
        Parsers.uciList(v.orEmpty()).flatMap { it.split(' ') }.map { it.trim() }.filter { it.isNotEmpty() }

    fun ifaces(uci: Map<String, String>): List<DnsIface> =
        uci.filter { (k, v) -> v == "interface" && k.count { it == '.' } == 1 }.keys
            .map { it.removePrefix("network.") }
            .filter { it != "loopback" }
            .map { sec ->
                DnsIface(
                    name = sec,
                    proto = uci["network.$sec.proto"].orEmpty(),
                    peerdns = uci["network.$sec.peerdns"],
                    dns = list(uci["network.$sec.dns"]),
                    disabled = uci["network.$sec.disabled"] == "1",
                )
            }

    fun dnsmasq(uci: Map<String, String>): List<DnsmasqConf> =
        uci.filter { (k, v) -> v == "dnsmasq" && k.count { it == '.' } == 1 }.keys
            .map { it.removePrefix("dhcp.") }
            .map { sec ->
                fun o(name: String) = uci["dhcp.$sec.$name"]
                DnsmasqConf(
                    section = sec,
                    noresolv = o("noresolv"),
                    // A server value can't hold a space; uci's list quoting is all that separates them.
                    servers = list(o("server")),
                    dohServers = list(o("doh_server")),
                    backupServers = o("doh_backup_server")?.let { list(it) },
                    backupNoresolv = o("doh_backup_noresolv"),
                    resolvfile = o("resolvfile"),
                )
            }

    fun dohInstances(uci: Map<String, String>): List<DohInstance> =
        uci.filter { (k, v) -> v == "https-dns-proxy" && k.count { it == '.' } == 1 }.keys
            .map { it.removePrefix("https-dns-proxy.") }
            .map { sec ->
                DohInstance(
                    section = sec,
                    url = uci["https-dns-proxy.$sec.resolver_url"],
                    bootstrap = uci["https-dns-proxy.$sec.bootstrap_dns"],
                    listenAddr = uci["https-dns-proxy.$sec.listen_addr"],
                    listenPort = uci["https-dns-proxy.$sec.listen_port"],
                )
            }

    /**
     * The resolv file: `# file <path>` from the read, then netifd's own lines, `# Interface wan`
     * above the `nameserver`s it wrote for that interface.
     */
    fun resolv(text: String): Pair<String?, List<ResolvEntry>> {
        var file: String? = null
        var iface: String? = null
        val out = mutableListOf<ResolvEntry>()
        text.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("# file ") -> file = line.removePrefix("# file ").trim().ifEmpty { null }
                line.startsWith("# Interface ") -> iface = line.removePrefix("# Interface ").trim().ifEmpty { null }
                line.startsWith("nameserver ") -> line.removePrefix("nameserver ").trim().substringBefore(' ')
                    .takeIf { it.isNotEmpty() }?.let { out += ResolvEntry(it, iface) }
            }
        }
        return file to out
    }

    // ---- what is set ----

    /**
     * The uplinks the resolvers are set on: the firewall's wan zone, or the interfaces carrying
     * a default route when there is no such zone. Never a tunnel, a relay or a switched-off one.
     */
    fun targets(s: DnsState): List<DnsIface> {
        val zone = s.wanZone.ifEmpty { s.links.filter { it.hasDefaultRoute }.map { it.name }.toSet() }
        return s.ifaces.filter { it.name in zone && it.proto !in NOT_UPLINKS && !it.disabled && safeSection(it.name) }
    }

    /** The uplink whose `dns` the fields show: the first that carries IPv4. */
    fun primary(s: DnsState): DnsIface? = targets(s).let { t -> t.firstOrNull { !it.v6Only } ?: t.firstOrNull() }

    /** What the uplinks are set to, DNS over HTTPS aside. */
    fun networkMode(s: DnsState): DnsMode {
        val p = primary(s) ?: return DnsMode.ISP
        return if (p.static || !p.usesPeerDns) DnsMode.CUSTOM else DnsMode.ISP
    }

    /** https-dns-proxy is on: running or set to start at boot, or dnsmasq still points at it. */
    fun dohOn(s: DnsState): Boolean =
        (s.dohInstalled && (s.dohRunning > 0 || s.dohBoot)) || s.dnsmasq.any { it.dohServers.isNotEmpty() }

    fun savedMode(s: DnsState): DnsMode = when {
        dohOn(s) -> DnsMode.DOH
        s.main?.ignoresResolvFile == true -> DnsMode.OTHER
        else -> networkMode(s)
    }

    /** The router as a draft: what an unchanged page shows. */
    fun saved(s: DnsState): DnsDraft {
        val dns = primary(s)?.dns.orEmpty()
        // Two or more instances (the package's own Cloudflare and Google) are no one preset: none
        // is picked, so picking one stages "this one alone".
        val url = s.doh.singleOrNull()?.let { DnsPreset.ofUrl(it.url) }
        return DnsDraft(
            mode = savedMode(s),
            primary = dns.getOrElse(0) { "" },
            secondary = dns.getOrElse(1) { "" },
            extra = dns.drop(2),
            doh = url?.first,
            nextDnsId = url?.second.orEmpty(),
        )
    }

    /** A preset's plain pair in the fields. */
    fun withPreset(d: DnsDraft, p: DnsPreset): DnsDraft = when (d.mode) {
        DnsMode.DOH -> d.copy(doh = p)
        else -> d.copy(
            mode = DnsMode.CUSTOM,
            primary = p.plain.getOrElse(0) { "" },
            secondary = p.plain.getOrElse(1) { "" },
            extra = emptyList(),
        )
    }

    /** The preset the draft shows as picked. */
    fun presetOf(d: DnsDraft): DnsPreset? = when (d.mode) {
        DnsMode.DOH -> d.doh
        DnsMode.CUSTOM -> DnsPreset.ofPlain(listOf(d.primary.trim(), d.secondary.trim()).filter { it.isNotEmpty() })
        else -> null
    }

    /** The resolver URL and bootstrap a DNS over HTTPS draft writes; null without a provider. */
    fun dohTarget(d: DnsDraft): Pair<String, String>? {
        val p = d.doh ?: return null
        val url = if (p == DnsPreset.NEXTDNS) p.doh + d.nextDnsId.trim() else p.doh
        return url to p.bootstrap
    }

    // ---- the change ----

    /** The uci lines for the uplinks, against what uci has. Only options that move. */
    fun netOps(s: DnsState, d: DnsDraft): List<String> = buildList {
        val wantCustom = d.mode == DnsMode.CUSTOM
        val servers = d.servers
        targets(s).forEach { t ->
            val sec = t.name
            when {
                wantCustom -> {
                    if (!t.static && t.usesPeerDns) add("set network.$sec.peerdns='0'")
                    // The IPv6 sibling (wan6) only stops taking the ISP's; the list goes on the IPv4 uplinks.
                    if (!t.v6Only && t.dns != servers) {
                        if (t.dns.isNotEmpty()) add("delete network.$sec.dns")
                        servers.forEach { add("add_list network.$sec.dns='$it'") }
                    }
                }
                // A static uplink has no ISP to ask: its list is all it has, and stays.
                t.static -> Unit
                else -> {
                    if (!t.usesPeerDns) add("delete network.$sec.peerdns")
                    if (t.dns.isNotEmpty()) add("delete network.$sec.dns")
                }
            }
        }
    }

    /**
     * The https-dns-proxy lines: the first instance gets the provider, any other is deleted, so
     * dnsmasq asks one resolver. Without an instance one is added.
     */
    fun dohOps(s: DnsState, d: DnsDraft): List<String> {
        val (url, boot) = dohTarget(d) ?: return emptyList()
        val first = s.doh.firstOrNull()
        return buildList {
            if (first == null) {
                add("add https-dns-proxy https-dns-proxy")
                add("set https-dns-proxy.@https-dns-proxy[-1].resolver_url='$url'")
                add("set https-dns-proxy.@https-dns-proxy[-1].bootstrap_dns='$boot'")
                return@buildList
            }
            if (first.url != url) add("set https-dns-proxy.${first.section}.resolver_url='$url'")
            if (first.bootstrap != boot) add("set https-dns-proxy.${first.section}.bootstrap_dns='$boot'")
            s.doh.drop(1).forEach { add("delete https-dns-proxy.${it.section}") }
        }
    }

    /** Everything Apply does for [d]; empty when it matches the router. */
    fun steps(s: DnsState, d: DnsDraft): DnsSteps {
        val saved = saved(s)
        // An unchanged DNS over HTTPS draft still has something to do while the proxy is stopped or
        // not enabled at boot: dnsmasq asks its dead listener until it starts (the health card says so).
        val dohDown = d.mode == DnsMode.DOH && !(s.dohRunning > 0 && s.dohBoot)
        if (d == saved && !dohDown) return DnsSteps(emptyList(), emptyList(), false, false, false)
        val wasDoh = saved.mode == DnsMode.DOH
        return when (d.mode) {
            DnsMode.DOH -> {
                // Unchanged provider and already on: nothing to run.
                val ops = dohOps(s, d)
                val running = wasDoh && s.dohRunning > 0 && s.dohBoot
                if (running && ops.isEmpty()) DnsSteps(emptyList(), emptyList(), false, false, false)
                else DnsSteps(emptyList(), ops, stopDoh = wasDoh, startDoh = true, disableDoh = false)
            }
            DnsMode.ISP, DnsMode.CUSTOM -> DnsSteps(netOps(s, d), emptyList(), stopDoh = wasDoh, startDoh = false, disableDoh = wasDoh)
            DnsMode.OTHER -> DnsSteps(emptyList(), emptyList(), false, false, false)
        }
    }

    /** Why [d] can't be applied; empty when it can. */
    fun problems(s: DnsState, d: DnsDraft): List<UiText> = buildList {
        when (d.mode) {
            DnsMode.CUSTOM, DnsMode.ISP -> {
                if (s.main?.ignoresResolvFile == true && !s.main!!.managedByDoh) {
                    add(UiText.res(R.string.dns_problem_noresolv))
                }
                if (targets(s).isEmpty()) add(UiText.res(R.string.dns_problem_no_uplink))
            }
            else -> Unit
        }
        when (d.mode) {
            DnsMode.CUSTOM -> {
                if (d.primary.isBlank()) add(UiText.res(R.string.dns_problem_no_primary))
                listOf(d.primary, d.secondary).filter { it.isNotBlank() }.forEach {
                    when {
                        !validServer(it.trim()) -> add(UiText.res(R.string.dns_problem_not_address, it.trim().take(48)))
                        loopback(it.trim()) -> add(UiText.res(R.string.dns_problem_loopback, it.trim()))
                    }
                }
                if (d.primary.isNotBlank() && d.primary.trim() == d.secondary.trim()) add(UiText.res(R.string.dns_problem_same))
            }
            DnsMode.ISP -> if (targets(s).isNotEmpty() && targets(s).all { it.static }) {
                add(UiText.res(R.string.dns_problem_isp_static))
            }
            DnsMode.DOH -> {
                if (!s.dohInstalled) add(UiText.res(R.string.dns_problem_no_package, DOH_PACKAGE))
                when {
                    d.doh == null && s.doh.isEmpty() -> add(UiText.res(R.string.dns_problem_pick_provider))
                    d.doh == DnsPreset.NEXTDNS && !validNextDnsId(d.nextDnsId.trim()) ->
                        add(UiText.res(R.string.dns_problem_nextdns_id))
                }
            }
            DnsMode.OTHER -> Unit
        }
    }

    // ---- what answers ----

    /** The resolvers dnsmasq asks right now, from dhcp and the resolv file, and the tag over them. */
    fun answering(s: DnsState): Pair<UiText, List<DnsAnswerer>> {
        val m = s.main ?: return UiText.res(R.string.dns_tag_no_dnsmasq) to emptyList()
        val entries = s.dohEntries
        val out = mutableListOf<DnsAnswerer>()
        m.upstreams.forEach { srv ->
            val i = entries.indexOf(srv)
            out += if (i >= 0) {
                val host = s.doh[i].host
                DnsAnswerer(
                    srv, DOH_PACKAGE,
                    if (host != null) UiText.verbatim(host) else UiText.res(R.string.dns_source_instance, i + 1),
                    DnsAnswerer.Kind.DOH,
                )
            } else if (srv in m.dohServers) {
                DnsAnswerer(srv, DOH_PACKAGE, UiText.res(R.string.dns_source_no_listener), DnsAnswerer.Kind.DOH)
            } else {
                DnsAnswerer(srv, "dnsmasq", UiText.verbatim("server"), DnsAnswerer.Kind.SERVER)
            }
        }
        if (!m.ignoresResolvFile) {
            s.resolv.forEach { r ->
                val iface = s.ifaces.firstOrNull { it.name == r.iface }
                val device = s.links.firstOrNull { it.name == r.iface }?.device?.ifEmpty { null } ?: r.iface ?: "?"
                // The uci option the address came from, by its name.
                out += if (iface != null && r.address in iface.dns) {
                    DnsAnswerer(r.address, device, UiText.verbatim("dns"), DnsAnswerer.Kind.DNS)
                } else {
                    DnsAnswerer(r.address, device, UiText.verbatim("peerdns"), DnsAnswerer.Kind.PEERDNS)
                }
            }
        }
        val tag = when {
            out.isEmpty() -> R.string.dns_tag_none
            out.any { it.kind == DnsAnswerer.Kind.DOH } -> R.string.dns_tag_https
            m.ignoresResolvFile -> R.string.dns_tag_dnsmasq
            out.all { it.kind == DnsAnswerer.Kind.PEERDNS } -> R.string.dns_tag_isp
            out.all { it.kind == DnsAnswerer.Kind.DNS } -> R.string.dns_tag_custom
            else -> R.string.dns_tag_mixed
        }
        return UiText.res(tag) to out
    }

    /** What's wrong with what answers now, if anything: the reasons a lookup would fail. */
    fun health(s: DnsState): List<UiText> = buildList {
        val m = s.main ?: return@buildList
        val running = s.dohRunning > 0
        if (m.dohServers.isNotEmpty() && !running) {
            add(UiText.res(R.string.dns_health_doh_stopped, commaList(m.dohServers.filter { !it.startsWith("/") })))
        }
        if (dohOn(s) && running && s.dohLeavesDnsmasq) {
            add(UiText.res(R.string.dns_health_doh_ignored))
        }
        val (_, now) = answering(s)
        if (now.isEmpty()) {
            add(
                when {
                    m.ignoresResolvFile -> UiText.res(R.string.dns_health_noresolv_empty)
                    s.resolvFile != null -> UiText.res(R.string.dns_health_resolv_empty, s.resolvFile)
                    else -> UiText.res(R.string.dns_health_resolv_empty_unnamed)
                }
            )
        }
    }

    /** Addresses or names inside a sentence, `a, b, c`, through the shared two-slot resource. */
    fun commaList(items: List<String>): UiText =
        items.map { UiText.verbatim(it) }.reduceOrNull { a, b -> UiText.res(R.string.common_list_comma, a, b) }
            ?: UiText.verbatim("")

    /**
     * DNS over HTTPS is the saved choice, but https-dns-proxy is stopped or not enabled at boot:
     * Apply with nothing changed would start it ([steps]).
     */
    fun startPending(s: DnsState): Boolean {
        val saved = saved(s)
        return saved.mode == DnsMode.DOH && !steps(s, saved).isEmpty
    }

    /** The Internet & WAN row: `Quad9 · custom`, `over HTTPS · Cloudflare`. */
    fun hubSummary(s: DnsState): UiText {
        val d = saved(s)
        return when (d.mode) {
            // Provider names, hosts and sections: shown as they are, joined with a plus.
            DnsMode.DOH -> UiText.res(
                R.string.dns_hub_doh,
                d.doh?.label
                    ?: s.doh.map { DnsPreset.ofUrl(it.url)?.first?.label ?: it.host ?: it.section }.joinToString(" + ").ifEmpty { DOH_PACKAGE },
            )
            DnsMode.CUSTOM -> UiText.res(
                R.string.dns_hub_custom,
                (presetOf(d)?.label ?: d.primary.ifEmpty { null })?.let { UiText.verbatim(it) } ?: UiText.res(R.string.dns_hub_none),
            )
            DnsMode.ISP -> UiText.res(R.string.dns_hub_isp)
            DnsMode.OTHER -> UiText.res(R.string.dns_hub_other)
        }
    }

    // ---- reading back after Apply ----

    /**
     * What the router doesn't show yet of [d]; empty once it does. Of the uncommitted lines only
     * those in the packages Apply [commits] count: a dhcp line someone left from the shell isn't
     * one Apply was meant to write.
     */
    fun missing(s: DnsState, d: DnsDraft, commits: Set<String> = DnsState.PACKAGES): List<UiText> = buildList {
        val m = s.main
        when (d.mode) {
            DnsMode.ISP, DnsMode.CUSTOM -> {
                val ops = netOps(s, d)
                ops.forEach { add(UiText.res(R.string.dns_missing_uci, it)) }
                if (s.dohRunning > 0) add(UiText.res(R.string.dns_missing_doh_runs))
                if (s.dohBoot) add(UiText.res(R.string.dns_missing_doh_boot))
                s.dnsmasq.filter { it.managedByDoh }.forEach {
                    // doh_backup_server is the uci option's name.
                    val entries = it.dohServers + listOfNotNull(it.backupServers?.let { "doh_backup_server" })
                    add(UiText.res(R.string.dns_missing_dhcp_entries, "dhcp.${it.section}", commaList(entries)))
                }
                if (ops.isEmpty() && d.mode == DnsMode.CUSTOM && m?.ignoresResolvFile != true) {
                    val p = primary(s)
                    val link = s.links.firstOrNull { it.name == p?.name }
                    if (p != null && link?.up == true && d.servers.none { srv -> s.resolv.any { it.address == srv } }) {
                        add(
                            if (s.resolvFile != null) UiText.res(R.string.dns_missing_resolv, s.resolvFile, commaList(d.servers))
                            else UiText.res(R.string.dns_missing_resolv_unnamed, commaList(d.servers))
                        )
                    }
                }
            }
            DnsMode.DOH -> {
                dohOps(s, d).forEach { add(UiText.res(R.string.dns_missing_uci, it)) }
                if (s.dohRunning == 0) add(UiText.res(R.string.dns_missing_doh_not_running))
                if (!s.dohBoot) add(UiText.res(R.string.dns_missing_doh_not_boot))
                if (!s.dohLeavesDnsmasq && m != null) {
                    val want = s.dohEntries
                    if (want.none { it in m.upstreams }) add(UiText.res(R.string.dns_missing_dnsmasq_ask, commaList(want)))
                    if (!m.ignoresResolvFile) add(UiText.res(R.string.dns_missing_noresolv))
                }
            }
            DnsMode.OTHER -> Unit
        }
        val left = s.uncommittedIn.filter { it.value > 0 && (it.key == DnsState.ANY_PACKAGE || it.key in commits) }
        val n = left.values.sum()
        if (n > 0) {
            // uci package names, as uci writes them.
            val where = left.keys.filter { it != DnsState.ANY_PACKAGE }.sorted().joinToString(", ").ifEmpty { null }
            add(
                where?.let { UiText.plural(R.plurals.dns_missing_uncommitted_in, n, n, it) }
                    ?: UiText.plural(R.plurals.dns_missing_uncommitted, n),
            )
        }
    }

    // ---- the lookup test ----

    /**
     * [Commands.dnsLookup]'s output → what the router's dnsmasq answered. busybox prints the
     * server it asked first (`Server:`/`Address: 127.0.0.1:53`, or `Address 1: 127.0.0.1` on the
     * old applet); the answer's addresses come after the first `Name:` line.
     */
    fun lookup(name: String, output: String): DnsLookup {
        val s = Parsers.sections(output)
        val lines = s["out"].orEmpty().lines().map { it.trim() }
        val start = lines.indexOfFirst { it.startsWith("Name:") }
        val addresses = if (start < 0) emptyList() else lines.drop(start).mapNotNull { line ->
            ADDRESS.find(line)?.groupValues?.get(1)?.substringBefore('%')
                ?.takeIf { validServer(it) }
        }.distinct().sortedBy { it.contains(':') } // IPv4 first: busybox may print the AAAA answer first
        val t0 = s["t0"].orEmpty().trim().toDoubleOrNull()
        val t1 = s["t1"].orEmpty().trim().toDoubleOrNull()
        val ms = if (t0 != null && t1 != null && t1 >= t0) ((t1 - t0) * 1000).roundToInt() else null
        val error = if (addresses.isNotEmpty()) null else {
            val said = lines.firstOrNull { l -> FAILURES.any { l.contains(it, ignoreCase = true) } }
            when {
                said == null -> lines.lastOrNull { it.isNotEmpty() }?.take(160)?.let { UiText.verbatim(it) }
                    ?: UiText.res(R.string.dns_lookup_printed_nothing, s["rc"].orEmpty().trim())
                said.contains("NXDOMAIN") -> UiText.res(R.string.dns_lookup_nxdomain, name)
                said.contains("timed out", ignoreCase = true) || said.contains("no servers could be reached") ->
                    UiText.res(R.string.dns_lookup_timeout)
                said.contains("SERVFAIL") -> UiText.res(R.string.dns_lookup_servfail)
                said.contains("REFUSED") -> UiText.res(R.string.dns_lookup_refused)
                else -> UiText.verbatim(said.take(160))
            }
        }
        return DnsLookup(name, addresses, ms, error)
    }

    /** `the router answered 64.226.122.113 · 31 ms`. */
    fun lookupLine(r: DnsLookup): UiText =
        if (r.ok) {
            val time = when {
                r.ms == null -> UiText.res(R.string.dns_lookup_time_unknown)
                r.ms < 10 -> UiText.res(R.string.dns_lookup_time_cache)
                else -> UiText.res(R.string.common_latency_ms, r.ms)
            }
            if (r.addresses.size > 1) UiText.res(R.string.dns_lookup_answered_more, r.addresses.first(), r.addresses.size - 1, time)
            else UiText.res(R.string.dns_lookup_answered, r.addresses.first(), time)
        } else {
            UiText.res(R.string.dns_lookup_failed, r.error ?: UiText.verbatim(""))
        }

    private val ADDRESS = Regex("""^Address(?: \d+)?:\s*(\S+)""")
    private val FAILURES = listOf("can't find", "can't resolve", "timed out", "no servers", "NXDOMAIN", "SERVFAIL", "REFUSED", "not found")

    /** Uplinks that carry no ISP resolvers of their own to choose from. */
    private val NOT_UPLINKS = setOf("none", "wireguard", "relay", "6in4", "6to4", "6rd", "gre", "gretap", "vxlan", "openvpn", "")
}
