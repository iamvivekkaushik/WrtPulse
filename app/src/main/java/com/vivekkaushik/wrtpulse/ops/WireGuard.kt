package com.vivekkaushik.wrtpulse.ops

import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import java.net.InetAddress

// WireGuard on the Network tab: interfaces from uci `network` (`proto 'wireguard'`), their peers
// from the `wireguard_<iface>` sections, and what is live from `wg show all dump`.
//
// Neither secret reaches the phone. [Commands.WG_STATE] blanks each interface's private key and
// each peer's preshared key on the router, and reads uci through an allow-list that leaves
// `private_key` and `preshared_key` out. None of the classes below has a field that could hold one.

/** An interface line of the dump. Its private key stayed on the router; there is no field for it. */
data class WgDumpInterface(val name: String, val publicKey: String?, val listenPort: Int?)

/** A peer line of the dump. Its preshared key stayed on the router too. */
data class WgDumpPeer(
    val iface: String,
    val publicKey: String,
    /** `host:port` wg last heard the peer from; null for `(none)`. */
    val endpoint: String?,
    val allowedIps: List<String>,
    /** Router epoch seconds; 0 means never. */
    val latestHandshake: Long,
    /** Bytes the router received from the peer: what the peer sent up. */
    val rxBytes: Long,
    /** Bytes the router sent to the peer: what the peer got down. */
    val txBytes: Long,
)

data class WgDump(val interfaces: List<WgDumpInterface>, val peers: List<WgDumpPeer>)

/** A `proto 'wireguard'` interface as uci network holds it. */
data class WgUciInterface(
    val name: String,
    val addresses: List<String>,
    val listenPort: Int?,
    /**
     * `option disabled '1'`, or 'true', which netifd reads the same since July 2026 (see
     * [Parsers.wgUci]): netifd leaves the section out each time it loads its config, which ifup
     * does first. One still up from before runs until then, and ifdown still reaches it.
     */
    val disabled: Boolean = false,
    /** False for `option auto '0'`: netifd doesn't bring it up at boot, but ifup still does. */
    val autostart: Boolean = true,
)

/** One `wireguard_<iface>` section. */
data class WgUciPeer(
    val iface: String,
    val section: String,
    val description: String?,
    val publicKey: String,
    val allowedIps: List<String>,
    /** `endpoint_host` and `endpoint_port`, as wg would print them; null when the peer has none. */
    val endpoint: String?,
    val disabled: Boolean,
)

data class WgUci(val interfaces: List<WgUciInterface>, val peers: List<WgUciPeer>)

/** One peer as the page shows it: uci's name for it, and wg's live numbers when there are any. */
data class WgPeer(
    val publicKey: String,
    /** uci's `description`; null when it has none, or wg knows a peer uci doesn't. */
    val name: String?,
    val endpoint: String?,
    val allowedIps: List<String>,
    /** Router epoch seconds, 0 for never; null when wg isn't running the peer. */
    val latestHandshake: Long?,
    val rxBytes: Long?,
    val txBytes: Long?,
    /** wg show lists the peer. */
    val live: Boolean,
    /** `option disabled '1'`: netifd leaves the peer out when it brings the interface up. */
    val disabled: Boolean,
)

/** One WireGuard interface: uci's config, and wg's state of it while it is up. */
data class WgInterface(
    /** The uci section name, which netifd also gives the device. */
    val name: String,
    val addresses: List<String>,
    /** The port wg listens on while up; uci's `listen_port` while down. */
    val listenPort: Int?,
    /** Derived from the private key by wg, so only known while the interface is up. */
    val publicKey: String?,
    /** wg show lists it. */
    val up: Boolean,
    /** uci network has it, so netifd can bring it up and down. */
    val inUci: Boolean,
    val peers: List<WgPeer>,
    /**
     * uci has it with `disabled '1'` or 'true' (see [WgUciInterface.disabled]): netifd drops it
     * when it next loads its config, which ifup does first. While it is still up the page offers
     * Stop alone; once it is down, nothing.
     */
    val disabled: Boolean = false,
    /** False for `auto '0'`: down until someone starts it, so down isn't worth a warning. */
    val autostart: Boolean = true,
)

/** One read of [Commands.WG_STATE]. */
data class WgState(
    /** The router's clock at the read, epoch seconds: what every handshake age is measured against. */
    val routerNow: Long,
    /** Where `wg` is on the router; null when wireguard-tools isn't installed. */
    val wgPath: String?,
    /** The address this app's SSH session comes from, as the router sees it. */
    val client: String?,
    /**
     * The device the kernel answers [client] through (`ip route get`, asked from the router's own
     * end of the session); null when it didn't say.
     */
    val clientDevice: String?,
    val interfaces: List<WgInterface>,
) {
    val wgInstalled: Boolean get() = wgPath != null
}

/** `ifstatus <iface>` after a write: netifd's own word on whether it is up. */
data class WgIfStatus(val up: Boolean, val pending: Boolean, val uptimeS: Long?, val errors: List<String>)

/**
 * What the interface card can do. Start and Restart are both `ifup`, which restarts an up interface.
 * [label] is the button's word, [named] the same with the interface (`Restart wg0`), [verb] the
 * command netifd runs, which stays as it is in every language.
 */
enum class WgAction(@param:StringRes val label: Int, @param:StringRes val named: Int, val verb: String) {
    START(R.string.wireguard_action_start, R.string.wireguard_action_start_named, "ifup"),
    RESTART(R.string.wireguard_action_restart, R.string.wireguard_action_restart_named, "ifup"),
    STOP(R.string.wireguard_action_stop, R.string.wireguard_action_stop_named, "ifdown"),
}

/** How this app's own session reaches the router. */
sealed interface SessionPath {
    /** It comes in over [iface]: taking that interface down takes the app's connection with it. */
    data class Over(val iface: String, val client: String) : SessionPath

    /** It comes in from [client] over something else. */
    data class Elsewhere(val client: String) : SessionPath

    /**
     * The router didn't say where the session comes from, or the kernel's answer contradicts an
     * up interface's own subnet, so nothing is promised either way.
     */
    data object Unknown : SessionPath
}

/** How a peer's latest handshake reads: in green, plain, dimmed, in words, or not at all. */
enum class HandshakeLook { FRESH, RECENT, OLD, NEVER, NOT_LIVE }

object WireGuard {

    /**
     * Green up to here. WireGuard re-handshakes every two minutes while traffic flows, so a peer
     * in use is never older than that plus a little; past it the tunnel is idle or gone.
     */
    const val FRESH_S = 180L

    /**
     * A day: a handshake this old or older is dimmed on the page and isn't counted by the hub
     * card's "seen in 24 h". Both use the one boundary, so the two never disagree about a peer.
     */
    const val DAY_S = 86_400L

    /**
     * The page's interfaces: every WireGuard interface uci has, in its order, then any wg runs
     * that uci doesn't (one brought up outside netifd). An interface wg doesn't list is down; it
     * still shows, with uci's addresses, port and peers.
     */
    fun merge(uci: WgUci, dump: WgDump): List<WgInterface> {
        val live = dump.interfaces.associateBy { it.name }
        val names = (uci.interfaces.map { it.name } + dump.interfaces.map { it.name }).distinct()
        val configured = uci.interfaces.associateBy { it.name }
        return names.map { name ->
            val conf = configured[name]
            val running = live[name]
            val ucipeers = uci.peers.filter { it.iface == name }.distinctBy { it.publicKey }
            val wgpeers = if (running == null) emptyList() else dump.peers.filter { it.iface == name }
            val byKey = wgpeers.associateBy { it.publicKey }
            val peers = ucipeers.map { p ->
                val w = byKey[p.publicKey]
                WgPeer(
                    publicKey = p.publicKey,
                    name = p.description,
                    endpoint = w?.endpoint ?: p.endpoint,
                    allowedIps = w?.allowedIps ?: p.allowedIps,
                    latestHandshake = w?.latestHandshake,
                    rxBytes = w?.rxBytes,
                    txBytes = w?.txBytes,
                    live = w != null,
                    disabled = p.disabled,
                )
            } + wgpeers.filter { w -> ucipeers.none { it.publicKey == w.publicKey } }.map { w ->
                WgPeer(
                    publicKey = w.publicKey,
                    name = null,
                    endpoint = w.endpoint,
                    allowedIps = w.allowedIps,
                    latestHandshake = w.latestHandshake,
                    rxBytes = w.rxBytes,
                    txBytes = w.txBytes,
                    live = true,
                    disabled = false,
                )
            }
            WgInterface(
                name = name,
                addresses = conf?.addresses.orEmpty(),
                listenPort = running?.listenPort ?: conf?.listenPort,
                publicKey = running?.publicKey,
                up = running != null,
                inUci = conf != null,
                peers = peers,
                disabled = conf?.disabled == true,
                autostart = conf?.autostart != false,
            )
        }
    }

    // ---- handshakes ----

    /** Seconds since [handshake] by the router's clock; null for never. A clock stepped back reads 0. */
    fun age(handshake: Long, routerNow: Long): Long? =
        if (handshake <= 0L || routerNow <= 0L) null else (routerNow - handshake).coerceAtLeast(0L)

    fun look(peer: WgPeer, routerNow: Long): HandshakeLook {
        val h = peer.latestHandshake ?: return HandshakeLook.NOT_LIVE
        val a = age(h, routerNow) ?: return if (h <= 0L) HandshakeLook.NEVER else HandshakeLook.NOT_LIVE
        return when {
            a <= FRESH_S -> HandshakeLook.FRESH
            a < DAY_S -> HandshakeLook.RECENT
            else -> HandshakeLook.OLD
        }
    }

    /** `42 s ago`, `17 min ago`, `5 h ago`, `6 d ago`. */
    fun ageLabel(seconds: Long): UiText = when {
        seconds < 60 -> UiText.plural(R.plurals.wireguard_age_s, seconds.toInt())
        seconds < 3_600 -> UiText.plural(R.plurals.wireguard_age_min, (seconds / 60).toInt())
        seconds < DAY_S -> UiText.plural(R.plurals.wireguard_age_h, (seconds / 3_600).toInt())
        else -> UiText.plural(R.plurals.wireguard_age_d, (seconds / DAY_S).toInt())
    }

    /** What the handshake cell says. */
    fun handshakeLabel(peer: WgPeer, routerNow: Long): UiText {
        val h = peer.latestHandshake ?: return UiText.verbatim("—")
        if (h <= 0L) return UiText.res(R.string.wireguard_handshake_never)
        return age(h, routerNow)?.let { ageLabel(it) } ?: UiText.verbatim("—")
    }

    /** Peers that have handshaken within a day of the read, by the router's clock: those [look] doesn't dim. */
    fun seenInADay(peers: List<WgPeer>, routerNow: Long): Int = peers.count { p ->
        val h = p.latestHandshake ?: return@count false
        val a = age(h, routerNow) ?: return@count false
        a < DAY_S
    }

    // ---- what the hub card says ----

    /**
     * The hub card's line: `wg0 up · 2 of 3 peers seen in 24 h`, or `1 of 2 up · …` with more than
     * one interface, so the line still fits. With no WireGuard at all it says so, rather than
     * showing an empty card: the page it opens offers the install.
     */
    fun hubSummary(state: WgState): UiText {
        val ifaces = state.interfaces
        if (ifaces.isEmpty()) {
            return UiText.res(if (state.wgInstalled) R.string.wireguard_hub_no_ifaces else R.string.wireguard_hub_not_installed)
        }
        val one = ifaces.singleOrNull()
        val parts = mutableListOf(
            if (one != null) UiText.res(if (one.up) R.string.wireguard_hub_iface_up else R.string.wireguard_hub_iface_down, one.name)
            else UiText.res(R.string.wireguard_hub_ifaces_up, ifaces.count { it.up }, ifaces.size)
        )
        if (!state.wgInstalled) parts += UiText.res(R.string.wireguard_hub_wg_missing)
        // A disabled peer can't be seen, so it isn't counted as one that wasn't.
        val peers = ifaces.flatMap { it.peers }.filter { !it.disabled }
        parts += when {
            peers.isEmpty() -> UiText.res(R.string.wireguard_hub_no_peers)
            // With nothing up, nothing could have been seen: say how many there are instead.
            ifaces.none { it.up } -> UiText.plural(R.plurals.wireguard_hub_peers, peers.size)
            else -> UiText.plural(R.plurals.wireguard_hub_peers_seen, peers.size, seenInADay(peers, state.routerNow), peers.size)
        }
        return dotList(parts)
    }

    /** Parts of a line joined with ` · `, each its own resource. */
    fun dotList(parts: List<UiText>): UiText =
        parts.reduceOrNull { a, b -> UiText.res(R.string.common_list_dot, a, b) } ?: UiText.verbatim("")

    /**
     * Amber on the hub: an interface uci has is down, or there is config and no wg to run it. One
     * that is down on purpose isn't counted: disabled in uci, or `auto '0'` and left to be started.
     */
    fun hubWarns(state: WgState): Boolean =
        state.interfaces.any { it.inUci && !it.up && !it.disabled && it.autostart } ||
            (!state.wgInstalled && state.interfaces.isNotEmpty())

    /** `hG7fQ2xkV1pR…Kq4TzAM=`: enough of a key to tell two apart. */
    fun shortKey(key: String, head: Int = 8, tail: Int = 5): String =
        if (key.length <= head + tail + 1) key else key.take(head) + "…" + key.takeLast(tail)

    // ---- Add peer ----

    /**
     * Whether the page ends [iface]'s peers with Add peer, as design 13 ends wg0's. Adding a peer
     * (#20, [WgAdd]) is for one interface: it writes a `wireguard_<iface>` section to uci network
     * and runs `ifup <iface>`, with the keys made by wg on the router. So the row shows
     * where the card offers ifup, Start or Restart: on an interface uci has and hasn't disabled
     * (ifup reloads netifd's config first, which leaves a disabled one out even while it is up),
     * and only while wireguard-tools is installed.
     */
    fun showsAddPeer(state: WgState, iface: WgInterface): Boolean =
        state.wgInstalled && iface.inUci && !iface.disabled

    // ---- the session's own path ----

    /**
     * Whether this app's SSH session comes in over one of the WireGuard interfaces, so that
     * stopping it would cut the app off.
     *
     * The kernel's answer comes first: the device `ip route get <client> from <router's end>`
     * names is the one the router answers this phone through. One thing overrules it: a client
     * inside an up interface's own subnet while the kernel names another device. The two
     * disagree, so something the lookup isn't told decides (a firewall mark, say) or the subnets
     * overlap, and nothing is promised either way. Peers' allowed IPs don't overrule the kernel
     * like that: a default route carried in two halves (`0.0.0.0/1`, `128.0.0.0/1`) covers every
     * LAN phone too.
     *
     * Without the kernel's answer, the client address is held against each up interface's own
     * subnets and the allowed IPs of the peers wg runs on it. A `/0` there (a peer that carries
     * the default route, as on a router that is itself a VPN client) is skipped: it contains
     * every address, so it says nothing about this one, and counting it would warn every LAN
     * phone.
     */
    fun sessionPath(state: WgState): SessionPath {
        val client = normalClient(state.client) ?: return SessionPath.Unknown
        val up = state.interfaces.filter { it.up }
        val ip = addressBytes(client)
        state.clientDevice?.let { dev ->
            up.firstOrNull { it.name == dev }?.let { return SessionPath.Over(it.name, client) }
            val inSubnet = ip != null && up.any { iface -> iface.addresses.any { covers(it, ip) } }
            return if (inSubnet) SessionPath.Unknown else SessionPath.Elsewhere(client)
        }
        if (ip == null) return SessionPath.Unknown
        val hit = up.firstOrNull { iface ->
            iface.addresses.any { covers(it, ip) } ||
                iface.peers.any { p -> p.live && p.allowedIps.any { covers(it, ip) } }
        }
        return hit?.let { SessionPath.Over(it.name, client) } ?: SessionPath.Elsewhere(client)
    }

    /** `$SSH_CONNECTION`'s first field, without a zone or the `::ffff:` of a mapped IPv4. */
    fun normalClient(raw: String?): String? {
        val text = raw?.trim()?.substringBefore(' ')?.substringBefore('%').orEmpty()
        val plain = if (text.startsWith("::ffff:", ignoreCase = true) && IpMath.valid(text.substring(7))) text.substring(7) else text
        return plain.ifEmpty { null }
    }

    /** An address literal's bytes, never through DNS; null when [text] isn't one. */
    internal fun addressBytes(text: String): ByteArray? {
        IpMath.parse(text)?.let { v -> return ByteArray(4) { i -> (v shr (24 - 8 * i)).toByte() } }
        if (!text.contains(':') || text.any { !(it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.') }) return null
        return runCatching { InetAddress.getByName(text).address }.getOrNull()
    }

    /** [cidr] (`10.8.0.0/24`, `fd00::2/128`, or a bare address) contains [ip]; never for a `/0`. */
    internal fun covers(cidr: String, ip: ByteArray): Boolean {
        val addr = cidr.substringBefore('/').trim()
        val net = addressBytes(addr) ?: return false
        if (net.size != ip.size) return false
        val bits = if (cidr.contains('/')) cidr.substringAfter('/').trim().toIntOrNull() ?: return false else net.size * 8
        if (bits <= 0 || bits > net.size * 8) return false
        for (i in 0 until bits) {
            val mask = 0x80 shr (i % 8)
            if ((net[i / 8].toInt() and mask) != (ip[i / 8].toInt() and mask)) return false
        }
        return true
    }
}
