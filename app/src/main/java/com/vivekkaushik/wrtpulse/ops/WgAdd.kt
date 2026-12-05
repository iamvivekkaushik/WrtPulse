package com.vivekkaushik.wrtpulse.ops

import org.bouncycastle.math.ec.rfc7748.X25519
import org.json.JSONObject
import java.util.Base64

// WireGuard › Add peer (#20): a new peer on an interface uci already has, its keys made on the
// router, and the config the phone or laptop needs, shown once as a QR code.
//
// The private key is made on the router (Commands.wgPeerPrepare) and stays there, in a 0700
// folder in /tmp, until Apply has written the peer; then it comes to the phone once
// (Commands.wgPeerFetch), the router's copy goes, and it lives only in a [WgPrivateKey] the QR
// page holds. Nothing here writes it anywhere.

/** Where a suggested endpoint came from. */
enum class WgEndpointKind(val tag: String) { DDNS("DDNS"), WAN("WAN") }

/** An address the phone can dial the router at, as the form offers it. */
data class WgEndpoint(
    val host: String,
    val kind: WgEndpointKind,
    /** The WAN address is private or CGNAT (RFC 1918, 100.64/10): something upstream holds the public one. */
    val behindNat: Boolean = false,
)

/** What the form needs, read when it opens. The new peer's private key isn't in it. */
data class WgPeerPrep(
    val iface: String,
    /** The router's folder that holds the new private key ([Commands.safePeerDir]). */
    val dir: String,
    /** The new peer's public key: what uci gets. */
    val publicKey: String,
    /** The interface's public key: the client's `[Peer] PublicKey`. Null when uci had no private key. */
    val serverKey: String?,
    val listenPort: Int?,
    /** The interface's IPv4 address and prefix (`10.8.0.1/24`); null when it has none. */
    val ifaceCidr: String?,
    /** The first free address in it, as `10.8.0.3/32`. */
    val suggested: String?,
    /** `.2 pixel-8`: the interface's peers by their place in the subnet, for the hint. */
    val neighbours: List<String>,
    /** The LAN's subnets (`192.168.1.0/24`): what the phone sends here with Route all off. */
    val lanSubnets: List<String>,
    /** The LAN's own address: the DNS the form suggests. */
    val lanAddress: String?,
    /** DDNS names first (#21), then the WAN address. */
    val endpoints: List<WgEndpoint>,
    /** Every section name uci network has, so the new one is named apart from them. */
    val sections: Set<String>,
    /** Lines `uci changes network` holds from elsewhere: the commit writes them too. */
    val uncommitted: Int,
    /** The interface is up, so Apply restarts it with ifup to load the peer. */
    val up: Boolean,
    /** Addresses another peer of this interface already routes (`allowed_ips`). */
    val usedIps: List<String>,
)

/** What the form holds. Nothing in it is secret. */
data class WgPeerDraft(
    val name: String,
    val address: String,
    val routeAll: Boolean = true,
    val endpoint: String,
    val dns: String,
)

/**
 * The new peer's private key, on the phone for the QR page only. Not a data class, and its
 * text never prints: a log line, a crash report or a debugger's summary of this object shows
 * no key. Dropped when the page closes.
 */
class WgPrivateKey(private val value: String) {
    fun reveal(): String = value
    override fun toString(): String = "WgPrivateKey(••••)"
    override fun equals(other: Any?): Boolean = other is WgPrivateKey && other.value == value
    override fun hashCode(): Int = value.hashCode()
}

object WgAdd {

    /** A WireGuard key as wg prints it: 32 bytes in base64, so 43 characters and `=`. */
    private val KEY = Regex("^[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=$")

    fun validKey(key: String): Boolean = KEY.matches(key)

    /** A peer's name: its uci `description` and the tunnel's name in the WireGuard app. */
    private val NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,31}$")

    fun validName(name: String): Boolean = NAME.matches(name)

    /** The public key of [privateKey] (base64), as `wg pubkey` derives it; null for a key that isn't one. */
    fun publicOf(privateKey: String): String? {
        if (!validKey(privateKey)) return null
        val k = runCatching { Base64.getDecoder().decode(privateKey) }.getOrNull() ?: return null
        if (k.size != X25519.SCALAR_SIZE) return null
        val pub = ByteArray(X25519.POINT_SIZE)
        X25519.generatePublicKey(k, 0, pub, 0)
        k.fill(0)
        return Base64.getEncoder().encodeToString(pub)
    }

    /** A new key pair made on the phone: only for the demo router, which has no wg to ask. */
    fun demoKeys(random: java.security.SecureRandom = java.security.SecureRandom()): Pair<String, String> {
        val k = ByteArray(X25519.SCALAR_SIZE)
        random.nextBytes(k)
        // As wg genkey clamps it.
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = ((k[31].toInt() and 127) or 64).toByte()
        val priv = Base64.getEncoder().encodeToString(k)
        k.fill(0)
        return priv to publicOf(priv)!!
    }

    // ---- reading what the form needs ----

    /**
     * [Commands.wgPeerPrepare]'s output → the form's facts, or null when the router didn't make
     * the keys (no folder or no public key came back). [state] is the page's last read, which
     * has the interface's addresses, port and peers.
     */
    fun prep(output: String, iface: WgInterface): WgPeerPrep? {
        val s = Parsers.sections(output)
        val dir = s["dir"].orEmpty().trim()
        val pub = s["pub"].orEmpty().trim()
        if (!Commands.safePeerDir(dir) || !validKey(pub)) return null
        val server = s["server"].orEmpty().trim().takeIf { validKey(it) } ?: iface.publicKey?.takeIf { validKey(it) }
        val uci = Parsers.uciShow(s["uci"].orEmpty())
        val sections = uci.keys.filter { it.startsWith("network.") && it.count { c -> c == '.' } == 1 }
            .map { it.removePrefix("network.") }.toSet()
        val dump = s["dump"].orEmpty()
        val lan = lanOf(dump)
        val cidr = iface.addresses.firstOrNull { v4Cidr(it) != null }
        val used = iface.peers.flatMap { it.allowedIps }
        val hosts = Ddns.endpointHosts(s["hosts"].orEmpty())
        val wan = Parsers.upstreams(dump).firstOrNull { it.address != null }?.address
        return WgPeerPrep(
            iface = iface.name,
            dir = dir,
            publicKey = pub,
            serverKey = server,
            listenPort = iface.listenPort,
            ifaceCidr = cidr,
            suggested = cidr?.let { nextFree(it, used) },
            neighbours = cidr?.let { neighbours(it, iface.peers) }.orEmpty(),
            lanSubnets = lan.first,
            lanAddress = lan.second,
            endpoints = hosts.map { WgEndpoint(it, WgEndpointKind.DDNS) } +
                listOfNotNull(wan?.let { WgEndpoint(it, WgEndpointKind.WAN, behindNat = privateV4(it)) }),
            sections = sections,
            uncommitted = s["changes"].orEmpty().trim().toIntOrNull() ?: 0,
            up = iface.up,
            usedIps = used,
        )
    }

    /** The `lan` interface's IPv4 subnets and its first address, from netifd's dump. */
    internal fun lanOf(dumpJson: String): Pair<List<String>, String?> {
        val list = runCatching { JSONObject(dumpJson).optJSONArray("interface") }.getOrNull() ?: return emptyList<String>() to null
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            if (o.optString("interface") != "lan") continue
            val addrs = o.optJSONArray("ipv4-address") ?: return emptyList<String>() to null
            val nets = mutableListOf<String>()
            var first: String? = null
            for (a in 0 until addrs.length()) {
                val e = addrs.optJSONObject(a) ?: continue
                val ip = IpMath.parse(e.optString("address")) ?: continue
                val mask = e.optInt("mask", -1).takeIf { it in 1..32 } ?: continue
                if (first == null) first = IpMath.format(ip)
                nets += "${IpMath.format(IpMath.networkOf(ip, mask))}/$mask"
            }
            return nets.distinct() to first
        }
        return emptyList<String>() to null
    }

    /** `10.8.0.1/24` → its address and prefix; null for IPv6 or a prefix that leaves no room for a peer. */
    internal fun v4Cidr(cidr: String): Pair<Long, Int>? {
        val ip = IpMath.parse(cidr.substringBefore('/').trim()) ?: return null
        val prefix = if (cidr.contains('/')) cidr.substringAfter('/').trim().toIntOrNull() ?: return null else 32
        if (prefix !in 8..30) return null
        return ip to prefix
    }

    /** RFC 1918 and CGNAT (100.64.0.0/10): an address the internet can't dial. */
    internal fun privateV4(ip: String): Boolean {
        val v = IpMath.parse(ip) ?: return false
        fun inNet(net: String, prefix: Int) = IpMath.networkOf(v, prefix) == IpMath.parse(net)
        return inNet("10.0.0.0", 8) || inNet("172.16.0.0", 12) || inNet("192.168.0.0", 16) || inNet("100.64.0.0", 10)
    }

    /**
     * The lowest address in the interface's subnet that is neither the interface's own nor
     * inside another peer's allowed IPs (a `/0` counts for nothing, as in [WireGuard.covers]), as
     * a `/32`; null when the subnet is full.
     */
    fun nextFree(ifaceCidr: String, used: List<String>): String? {
        val (own, prefix) = v4Cidr(ifaceCidr) ?: return null
        val net = IpMath.networkOf(own, prefix)
        val last = IpMath.broadcastOf(own, prefix) - 1
        var candidate = net + 1
        while (candidate <= last) {
            val text = IpMath.format(candidate)
            if (candidate != own && !taken(text, used)) return "$text/32"
            candidate++
        }
        return null
    }

    private fun taken(ip: String, used: List<String>): Boolean {
        val bytes = WireGuard.addressBytes(ip) ?: return false
        return used.any { WireGuard.covers(it, bytes) }
    }

    /** `.2 pixel-8`: each peer with a single address in the subnet, by its last octets. */
    internal fun neighbours(ifaceCidr: String, peers: List<WgPeer>): List<String> {
        val (own, prefix) = v4Cidr(ifaceCidr) ?: return emptyList()
        val net = IpMath.networkOf(own, prefix)
        return peers.mapNotNull { p ->
            val one = p.allowedIps.firstNotNullOfOrNull { a ->
                if (a.contains('/') && a.substringAfter('/').trim() != "32") null else IpMath.parse(a.substringBefore('/').trim())
            } ?: return@mapNotNull null
            val offset = IpMath.offsetIn(one, net, prefix) ?: return@mapNotNull null
            offset to ".${offset} ${p.name ?: WireGuard.shortKey(p.publicKey, 4, 3)}"
        }.sortedBy { it.first }.map { it.second }
    }

    /** `in 10.8.0.0/24 · .2 pixel-8 · .4 old-thinkpad`. */
    fun addressHint(prep: WgPeerPrep): String {
        val (own, prefix) = prep.ifaceCidr?.let { v4Cidr(it) } ?: return "${prep.iface} has no IPv4 address in uci: type the peer's address."
        val parts = listOf("in ${IpMath.format(IpMath.networkOf(own, prefix))}/$prefix") + prep.neighbours
        return parts.joinToString(" · ")
    }

    /** The draft the form opens with: the next free address, the first endpoint, the LAN as DNS. */
    fun blank(prep: WgPeerPrep): WgPeerDraft = WgPeerDraft(
        name = "",
        address = prep.suggested.orEmpty(),
        routeAll = true,
        endpoint = prep.endpoints.firstOrNull()?.host.orEmpty(),
        dns = prep.lanAddress.orEmpty(),
    )

    // ---- checking ----

    /** The address as uci writes it, `10.8.0.3/32`; null when it isn't an IPv4 address or a /32. */
    fun address32(text: String): String? {
        val t = text.trim()
        val ip = t.substringBefore('/')
        if (t.contains('/') && t.substringAfter('/') != "32") return null
        return IpMath.parse(ip)?.let { "${IpMath.format(it)}/32" }
    }

    /** An endpoint host: a DNS name, an IPv4 address or an IPv6 literal (brackets optional). */
    fun validHost(host: String): Boolean {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        if (h.isEmpty()) return false
        if (IpMath.valid(h)) return true
        if (h.contains(':')) return WireGuard.addressBytes(h)?.size == 16
        return Ddns.validHost(h.lowercase())
    }

    /** The DNS servers the client asks: IPv4 or IPv6 addresses, by comma or space. Empty is fine. */
    fun dnsList(text: String): List<String>? {
        val items = text.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        if (items.any { !(IpMath.valid(it) || WireGuard.addressBytes(it)?.size == 16) }) return null
        return items
    }

    /** Why [d] can't be applied; empty when it can. */
    fun problems(prep: WgPeerPrep, d: WgPeerDraft): List<String> = buildList {
        if (!validName(d.name)) {
            add(
                if (d.name.isBlank()) "Give the peer a name."
                else "A name is letters, digits, dot, dash and underscore, up to 32, starting with a letter or digit."
            )
        }
        val addr = address32(d.address)
        if (addr == null) {
            add("The address has to be one IPv4 address, like 10.8.0.3 or 10.8.0.3/32.")
        } else {
            val ip = addr.substringBefore('/')
            val cidr = prep.ifaceCidr?.let { v4Cidr(it) }
            if (cidr != null) {
                val (own, prefix) = cidr
                val v = IpMath.parse(ip)!!
                when {
                    !IpMath.sameSubnet(v, own, prefix) ->
                        add("$ip isn't in ${prep.iface}'s subnet ${IpMath.format(IpMath.networkOf(own, prefix))}/$prefix.")
                    v == own -> add("$ip is ${prep.iface}'s own address.")
                    v == IpMath.networkOf(own, prefix) || v == IpMath.broadcastOf(own, prefix) ->
                        add("$ip is the subnet's network or broadcast address.")
                }
            }
            if (taken(ip, prep.usedIps)) add("Another peer of ${prep.iface} already has $ip in its allowed IPs.")
        }
        if (!validHost(d.endpoint)) add("The endpoint has to be a host name or an address the phone can reach the router at.")
        if (dnsList(d.dns) == null) add("DNS has to be IP addresses, separated by commas.")
        if (prep.listenPort == null) {
            add("${prep.iface} has no listen_port in uci, so it listens on a new random port each start and a peer can't dial it. Set one first.")
        }
        if (prep.serverKey == null) add("The router didn't give ${prep.iface}'s public key, so the config would have no [Peer] key.")
        if (!d.routeAll && prep.lanSubnets.isEmpty() && prep.ifaceCidr == null) {
            add("With Route all off the phone would send nothing here: no LAN or tunnel subnet was found.")
        }
    }

    // ---- what Apply writes ----

    /** `wgpeer_vivek_phone`, or `_2`, `_3` … when that is taken. */
    fun section(prep: WgPeerPrep, name: String): String {
        val slug = name.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }.joinToString("")
            .trim('_').take(50).ifEmpty { "peer" }
        val base = "wgpeer_$slug"
        if (base !in prep.sections) return base
        var n = 2
        while ("${base}_$n" in prep.sections) n++
        return "${base}_$n"
    }

    /** The uci batch: one named section, so a second run writes the same peer again, not another. */
    fun ops(prep: WgPeerPrep, d: WgPeerDraft): List<String> {
        val sec = section(prep, d.name)
        val addr = address32(d.address) ?: return emptyList()
        return listOf(
            "set network.$sec=wireguard_${prep.iface}",
            "set network.$sec.description='${d.name}'",
            "set network.$sec.public_key='${prep.publicKey}'",
            "set network.$sec.allowed_ips='$addr'",
        )
    }

    /** The form's code box: what wg0 learns, the public key shortened as the design draws it. */
    fun formLines(prep: WgPeerPrep, d: WgPeerDraft): List<String> {
        val sec = section(prep, d.name)
        val restart = if (prep.up) " && ${Commands.wgUp(prep.iface)}" else ""
        return listOf(
            "# ${prep.iface} learns the peer; the phone gets the rest",
            "$ uci set network.$sec=wireguard_${prep.iface}",
            "  description='${d.name.ifEmpty { "…" }}'",
            "  public_key='${WireGuard.shortKey(prep.publicKey)}'",
            "  allowed_ips='${address32(d.address) ?: d.address}'",
            "$ uci commit network$restart",
        )
    }

    // ---- the client's config ----

    /** What the client sends through the tunnel: everything, or the LAN and the tunnel's own subnet. */
    fun clientAllowedIps(prep: WgPeerPrep, routeAll: Boolean): List<String> {
        if (routeAll) return listOf("0.0.0.0/0", "::/0")
        val tunnel = prep.ifaceCidr?.let { v4Cidr(it) }?.let { (ip, p) -> "${IpMath.format(IpMath.networkOf(ip, p))}/$p" }
        return (prep.lanSubnets + listOfNotNull(tunnel)).distinct()
    }

    /** `host:port`, with an IPv6 literal in brackets. */
    fun endpoint(host: String, port: Int): String {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        return if (h.contains(':')) "[$h]:$port" else "$h:$port"
    }

    /** The bullets the page shows where the private key is. Fixed, so they don't give its length either. */
    const val MASK = "••••••••••••••••••••••••••••"

    /**
     * The client's wg-quick config. With [key] null the private key is [MASK]: the text the page
     * shows. With it, the text the QR code and Share carry.
     */
    fun conf(prep: WgPeerPrep, d: WgPeerDraft, key: WgPrivateKey?, serverKey: String = prep.serverKey.orEmpty(), port: Int = prep.listenPort ?: 0): String =
        buildString {
            append("[Interface]\n")
            append("PrivateKey = ").append(key?.reveal() ?: MASK).append('\n')
            append("Address = ").append(address32(d.address) ?: d.address.trim()).append('\n')
            dnsList(d.dns)?.takeIf { it.isNotEmpty() }?.let { append("DNS = ").append(it.joinToString(", ")).append('\n') }
            append('\n')
            append("[Peer]\n")
            append("PublicKey = ").append(serverKey).append('\n')
            append("Endpoint = ").append(endpoint(d.endpoint, port)).append('\n')
            append("AllowedIPs = ").append(clientAllowedIps(prep, d.routeAll).joinToString(", ")).append('\n')
        }

    /**
     * `vivek-phone.conf`: the WireGuard app names the tunnel after the file, and takes only
     * `[a-zA-Z0-9_=+.-]{1,15}` (a Linux interface name's length), so the name is cut to fit.
     */
    fun fileName(name: String): String {
        val clean = name.filter { it.isLetterOrDigit() && it.code < 128 || it in "_=+.-" }.take(15).trimEnd('.')
        return "${clean.ifEmpty { "wg-peer" }}.conf"
    }

    /** What the Route all switch's subtitle says: where the phone's traffic goes with it off. */
    fun routeHint(prep: WgPeerPrep): String {
        val split = clientAllowedIps(prep, false)
        return if (split.isEmpty()) "Off: the phone sends nothing here" else "Off: the phone sends only ${split.joinToString(" and ")} here"
    }

    /** What the endpoint hint says about the chosen host. */
    fun endpointHint(prep: WgPeerPrep, host: String): String {
        val wan = prep.endpoints.firstOrNull { it.kind == WgEndpointKind.WAN }
        val picked = prep.endpoints.firstOrNull { it.host == host.trim() }
        return when {
            picked?.kind == WgEndpointKind.DDNS ->
                "The name, so the phone still finds home when ${wan?.host ?: "the WAN address"} changes."
            picked?.kind == WgEndpointKind.WAN && picked.behindNat ->
                "${picked.host} is a private or carrier-grade NAT address: something upstream holds the public one, " +
                    "and it has to forward UDP ${prep.listenPort ?: ""} here. Type the public address or a name instead."
            picked?.kind == WgEndpointKind.WAN ->
                "The WAN address as netifd has it now. If it changes, the phone can't find home: a dynamic DNS name (Internet & WAN) can follow it."
            prep.endpoints.isEmpty() ->
                "No dynamic DNS name and no WAN address were found: type the name or address the phone can reach the router at."
            else -> "Typed: the phone dials this as it is."
        }
    }
}
