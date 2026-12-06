package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.BoardInfo
import com.vivekkaushik.wrtpulse.ops.BoardPort
import com.vivekkaushik.wrtpulse.ops.CaseSocket
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DhcpPool
import com.vivekkaushik.wrtpulse.ops.IpMath
import com.vivekkaushik.wrtpulse.ops.LanNet
import com.vivekkaushik.wrtpulse.ops.Lease
import com.vivekkaushik.wrtpulse.ops.MeshExtraNet
import com.vivekkaushik.wrtpulse.ops.MeshOps
import com.vivekkaushik.wrtpulse.ops.MeshPeer
import com.vivekkaushik.wrtpulse.ops.MeshProfile
import com.vivekkaushik.wrtpulse.ops.MeshRadioPlan
import com.vivekkaushik.wrtpulse.ops.MeshSsid
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.SwPort
import com.vivekkaushik.wrtpulse.ops.SwitchDev
import com.vivekkaushik.wrtpulse.ops.WifiNetwork
import com.vivekkaushik.wrtpulse.ops.WifiRadio
import com.vivekkaushik.wrtpulse.ops.WpadSwap
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.exitCode
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.delay

/** Whether a node's Wi-Fi still matches the primary's, as of the last check. */
sealed interface NodeSync {
    data object Unknown : NodeSync
    data object InSync : NodeSync
    data class OutOfDate(val summary: UiText) : NodeSync
    data class Unreachable(val why: UiText) : NodeSync
}

/** One saved node as the primary sees it right now. */
data class MeshNode(
    val entity: RouterEntity,
    val online: Boolean,
    val rttMs: Double?,
    /** The mesh link's signal, for a wireless node whose peer the primary can name. */
    val signalDbm: Int?,
)

/**
 * The mesh, from the primary's side: whether its SSIDs hand clients off (802.11r/k/v),
 * whether it has an 802.11s point for wireless nodes, which nodes answer, and the profile
 * a node is built from.
 *
 * Everything a node needs to know about the primary is captured here on every read and
 * handed to [profileSink], which the app seals into the primary's saved row. The join wizard
 * on the node then works from that copy, because the app is connected to the node at that
 * point, not to the primary.
 *
 * Messages are [UiText] (#18); the screen resolves them. Router tokens (`restored`,
 * `still-cabled`, `ok`) are matched as the router prints them, never the app's own words.
 */
class MeshStore(private val session: RouterSession) : Refreshable {

    val radios = mutableStateListOf<WifiRadio>()
    val networks = mutableStateListOf<WifiNetwork>()
    var lan by mutableStateOf<LanNet?>(null); private set
    var pool by mutableStateOf<DhcpPool?>(null); private set
    var board by mutableStateOf<BoardInfo?>(null); private set
    var meshCapable by mutableStateOf(false); private set
    var wpad by mutableStateOf(""); private set
    var manager by mutableStateOf("opkg"); private set
    var overlayFreeKb by mutableStateOf<Long?>(null); private set
    val peers = mutableStateListOf<MeshPeer>()
    val leases = mutableStateListOf<Lease>()
    private val neighbourIps = mutableStateListOf<String>()

    /** radio section → the MAC of its first netdev. */
    val radioMacs = mutableStateMapOf<String, String>()

    /** radio section → the channel it is actually on, from iwinfo — what `auto` resolved to. */
    val operatingChannels = mutableStateMapOf<String, Int>()

    /** The mesh-point netdevs `iw dev` lists: the config has one, and the driver brought it up. */
    private val meshIfnames = mutableStateListOf<String>()

    /** A pre-mesh snapshot on this router's own flash: present, and the LAN address and hostname it holds. */
    var onRouterSnapshot by mutableStateOf(false); private set
    var onRouterSnapshotLan by mutableStateOf<String?>(null); private set
    var onRouterSnapshotHostname by mutableStateOf<String?>(null); private set

    /**
     * Restores the snapshot the node keeps and reboots it. [Outcome.Kind.Done] when the reboot
     * is away; the link drops right after, which is the expected end of this.
     */
    suspend fun restoreOnRouterSnapshot(): Outcome = session.journal.action(
        JournalArea.Network, UiText.res(R.string.mesh_journal_leave), UiText.res(R.string.mesh_journal_restore_title),
        listOf(Commands.NODE_RESTORE_SNAPSHOT),
    ) { restoreSnapshotRun() }

    private suspend fun restoreSnapshotRun(): Outcome {
        val out = try {
            session.exec(Commands.NODE_RESTORE_SNAPSHOT, timeoutMs = 120_000).stdout.trim()
        } catch (e: SshException) {
            return Outcome.failed(failed(e.uiText()))
        }
        return when {
            out.contains("restored") -> Outcome.done(UiText.res(R.string.mesh_restore_done))
            out.contains("absent") -> Outcome.failed(failed(UiText.res(R.string.mesh_restore_absent)))
            else -> Outcome.failed(failed(UiText.res(R.string.mesh_restore_refused)))
        }
    }

    /** This router's own mesh point MAC, which is how a primary's peer list names it. */
    var ownMeshMac by mutableStateOf<String?>(null); private set

    /** address → round trip, from the last read's pings; absent means it did not answer. */
    private val pings = mutableStateMapOf<String, Double?>()

    /** The saved rows that are this primary's nodes. Set by the app; read for the pings. */
    var nodeEntities by mutableStateOf<List<RouterEntity>>(emptyList())

    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    override val refreshPaused: Boolean get() = swapping
    var error by mutableStateOf<UiText?>(null); private set
    var notice by mutableStateOf<UiText?>(null); private set

    /** What hostapd said it does not know ([Commands.HOSTAPD_PROBE]); null until it has answered. */
    var hostapdUnknown by mutableStateOf<Set<String>?>(null); private set

    /** The roaming options this router's hostapd cannot take — never written, always explained. */
    val roamingSkip: Set<String> get() = MeshOps.unsupportedRoaming(hostapdUnknown)

    /** Set by [ingest] when the router restored a wireless change on its own; reported once by [load]. */
    private var unattendedRollback = false

    /** The wpad swap is running detached and the radios are restarting. */
    var swapping by mutableStateOf(false); private set
    var swapLog by mutableStateOf<String?>(null); private set

    /** The `network` config as read, for the trunk and extra-network lookups. */
    private val networkUci = mutableStateMapOf<String, String>()
    private val swDevs = mutableStateListOf<SwitchDev>()

    /** `/etc/board.json`'s switch block: which chip ports have a hole behind them, and their case labels. */
    private val boardPorts = mutableStateMapOf<String, List<BoardPort>>()

    /** A LAN socket this router is holding apart for a node setup — left behind if a setup was abandoned. */
    var heldSetupPort by mutableStateOf<String?>(null); private set

    var setupNotice by mutableStateOf<UiText?>(null); private set

    /** Puts a held socket back into the LAN — unless a cable is still in it, which it says. */
    suspend fun releaseSetupPort() {
        val out = runCatching { session.exec(Commands.SETUP_RELEASE, timeoutMs = 40_000).stdout }.getOrNull().orEmpty()
        setupNotice = if (out.contains("still-cabled")) UiText.res(R.string.mesh_setup_still_cabled) else null
        // The router's own undo script is gone (a reboot clears /tmp) but the hold is still in
        // its config: undo it from the config instead.
        if (!out.contains("still-cabled") && !out.contains("released")) runCatching { releaseHeldSocketFromConfig(session) }
        load()
    }

    /** identity → whether the node's copied SSIDs match this router's, from [checkNodes]. */
    val nodeSync = mutableStateMapOf<String, NodeSync>()

    /** identity → the mesh point MAC the node reported when last read; truer than the saved row. */
    val liveMeshMacs = mutableStateMapOf<String, String>()
    var syncing by mutableStateOf(false); private set
    /** A push is writing to the nodes right now, as opposed to a read-only check. */
    var pushing by mutableStateOf(false); private set
    var syncNotice by mutableStateOf<UiText?>(null); private set

    /** Where the profile goes after every read. */
    var profileSink: (suspend (MeshProfile) -> Unit)? = null
    var profile by mutableStateOf<MeshProfile?>(null); private set

    val identity: String get() = session.target.identity ?: "${session.target.host}:${session.target.port}"

    // -----------------------------------------------------------------------
    // Reading
    // -----------------------------------------------------------------------

    override suspend fun load() {
        try {
            val ips = nodeEntities.map { it.host }.distinct()
            val out = session.exec(Commands.meshState(ips), timeoutMs = 25_000).requireOk("read mesh").stdout
            ingest(Parsers.sections(out))
            loaded = true
            error = null
            if (unattendedRollback) {
                unattendedRollback = false
                error = UiText.res(R.string.mesh_error_unattended_rollback)
            }
            // A node has no profile to offer: its SSIDs are copies, its LAN is someone else's.
            // The profile is in place before the sink suspends on the database, so a node check
            // that starts meanwhile finds it; a slow write must not hold the refresh loop either.
            val built = profileFrom()
            profile = built
            if (!configuredAsNode) profileSink?.let { sink ->
                runCatching { kotlinx.coroutines.withTimeoutOrNull(10_000) { sink(built) } }
            }
        } catch (e: SshException) {
            error = e.uiText()
        }
    }

    /** [load] without the round trip — where the parsing lives, and what the tests drive. */
    fun ingest(parts: Map<String, String>) {
        val (r, n) = Parsers.wireless(Parsers.uciShow(parts["uci"].orEmpty()))
        radios.clear(); radios.addAll(r)
        networks.clear(); networks.addAll(n)
        val network = Parsers.uciShow(parts["net"].orEmpty())
        networkUci.clear(); networkUci.putAll(network)
        swDevs.clear(); swDevs.addAll(Parsers.switchDevs(parts["swconfig"].orEmpty()))
        boardPorts.clear(); boardPorts.putAll(Parsers.boardSwitchPorts(parts["boardsw"].orEmpty()))
        heldSetupPort = MeshOps.heldSetupPort(network)
        lan = Parsers.lanNet(network)
        pool = Parsers.dhcpPools(Parsers.uciShow(parts["dhcp"].orEmpty())).firstOrNull { it.interfaceName == "lan" }
        board = parts["board"]?.takeIf { it.isNotBlank() }?.let { runCatching { Parsers.board(it) }.getOrNull() }
        meshCapable = parts["capable"].orEmpty().trim() == "yes"
        wpad = parts["wpad"].orEmpty().trim().lines().firstOrNull().orEmpty()
        hostapdUnknown = Parsers.hostapdUnknownItems(parts["hostapd"].orEmpty())
        if (parts["wifilast"]?.contains("rolled-back") == true) unattendedRollback = true
        manager = parts["pm"].orEmpty().trim().ifEmpty { "opkg" }
        overlayFreeKb = parts["df"].orEmpty().trim().split(Regex("\\s+")).getOrNull(3)?.toLongOrNull()
        peers.clear(); peers.addAll(Parsers.meshPeers(parts["peers"].orEmpty()))
        leases.clear(); leases.addAll(Parsers.leases(parts["leases"].orEmpty()))
        neighbourIps.clear()
        neighbourIps.addAll(Parsers.neighEntries(parts["neigh"].orEmpty()).filter { !it.ip.contains(':') }.map { it.ip })
        val status = Parsers.wirelessStatus(parts["status"].orEmpty())
        val ifnameRadio = status.associate { it.ifname to it.radio }
        radioMacs.clear()
        meshIfnames.clear()
        ownMeshMac = null
        Parsers.iwDevs(parts["macs"].orEmpty()).forEach { dev ->
            if (dev.type.contains("mesh", ignoreCase = true)) {
                meshIfnames += dev.ifname
                if (ownMeshMac == null && dev.mac.isNotEmpty()) ownMeshMac = dev.mac
            }
            val radio = ifnameRadio[dev.ifname] ?: radioOfIfname(dev.ifname) ?: return@forEach
            if (dev.mac.isNotEmpty()) radioMacs.putIfAbsent(radio, dev.mac)
        }
        operatingChannels.clear()
        Parsers.iwinfo(parts["iwinfo"].orEmpty()).forEach { iface ->
            val radio = ifnameRadio[iface.ifname] ?: radioOfIfname(iface.ifname) ?: return@forEach
            iface.channel?.let { operatingChannels.putIfAbsent(radio, it) }
        }
        pings.clear(); pings.putAll(Parsers.pingResults(parts["ping"].orEmpty()))
        val snap = parts["presnap"].orEmpty().trim().lines().map { it.trim() }
        onRouterSnapshot = snap.firstOrNull() == "present"
        onRouterSnapshotLan = snap.getOrNull(1)?.substringBefore('/')?.takeIf { onRouterSnapshot && it.isNotEmpty() }
        onRouterSnapshotHostname = snap.getOrNull(2)?.takeIf { onRouterSnapshot && it.isNotEmpty() }
    }

    /** `phy0-ap0` → `radio0`, the naming every release since 21.02 uses. */
    private fun radioOfIfname(ifname: String): String? =
        Regex("^phy(\\d+)-").find(ifname)?.groupValues?.get(1)?.let { "radio$it" }

    // -----------------------------------------------------------------------
    // What the screen reads
    // -----------------------------------------------------------------------

    /**
     * True when this router's own config is a node's, whoever wrote it: its LAN points at a
     * gateway, its DHCP server is told to serve nobody, and it carries the sections the join
     * writes. What the saved row says is separate — a phone that lost its record, or never
     * had one, can tell from this alone.
     */
    val configuredAsNode: Boolean
        get() = lan?.gateway.orEmpty().isNotEmpty() && pool?.ignore == true &&
            networks.any { it.section.startsWith(MeshOps.AP_PREFIX) || it.section == MeshOps.MESH_SECTION }

    /** The gateway a node's LAN points at — its primary's address. */
    val nodeGateway: String? get() = lan?.gateway?.takeIf { it.isNotEmpty() }

    /** How a configured node reaches its primary, judged from whether it has a mesh point. */
    val nodeBackhaul: com.vivekkaushik.wrtpulse.ops.Backhaul
        get() = if (meshIface != null) com.vivekkaushik.wrtpulse.ops.Backhaul.Wireless else com.vivekkaushik.wrtpulse.ops.Backhaul.Wired

    /** True when this router is acting as a primary: hand-off or a mesh link is on, or it has nodes. */
    val actsAsPrimary: Boolean get() = roamingOn || meshIface != null || nodeEntities.isNotEmpty() || peers.isNotEmpty()

    /** The primary's own SSIDs on the LAN — what every node copies. */
    val lanAps: List<WifiNetwork>
        get() = networks.filter { it.mode == "ap" && it.section != MeshOps.MESH_SECTION && (it.network == "lan" || it.network.isEmpty()) }

    /** Roaming is on when every SSID that can hand off does, and there is at least one. */
    val roamingOn: Boolean
        get() {
            val capable = lanAps.filter { MeshOps.roamingCapable(it.encryption) }
            return lanAps.isNotEmpty() && capable.all { it.ieee80211r } && lanAps.any { it.ieee80211r }
        }

    /** True when no SSID on the LAN can carry 802.11r — every one is open or WPA1-mixed. */
    val roamingImpossible: Boolean get() = lanAps.isNotEmpty() && lanAps.none { MeshOps.roamingCapable(it.encryption) }

    val meshIface: WifiNetwork? get() = networks.firstOrNull { it.section == MeshOps.MESH_SECTION && it.isMesh }
    val meshUp: Boolean get() = meshIface != null && meshIfnames.isNotEmpty()

    /** The radio the mesh link goes on: 5 GHz when the router has one, else the first. */
    val meshRadio: WifiRadio?
        get() = meshIface?.let { m -> radios.firstOrNull { it.section == m.device } }
            ?: radios.firstOrNull { it.band == "5G" && !it.disabled }
            ?: radios.firstOrNull { !it.disabled }
            ?: radios.firstOrNull()

    /** What has to be installed for 802.11s, or null when the build already has it. */
    val wpadSwap: WpadSwap? get() = MeshOps.wpadSwap(wpad, meshCapable)

    /** Too little flash for [wpadSwap]: the one problem that keeps the install button away. */
    val overlayTooSmall: Boolean
        get() = wpadSwap != null && overlayFreeKb?.let { it < MeshOps.MIN_SWAP_KB } == true

    /** Why the mesh link cannot be turned on yet. */
    fun meshProblems(): List<UiText> = buildList {
        addAll(MeshOps.meshRadioProblems(meshRadio))
        val swap = wpadSwap
        if (!meshCapable && swap == null) add(UiText.res(R.string.mesh_problem_no_80211s))
        if (swap != null && overlayTooSmall) {
            add(UiText.res(R.string.mesh_problem_overlay, overlayFreeKb ?: 0L, swap.install, MeshOps.MIN_SWAP_KB))
        }
    }

    fun roamingNotes(): List<UiText> = MeshOps.roamingNotes(lanAps, roamingSkip)

    /**
     * This router's sockets for the add-a-node drawings. [held] is the socket the running
     * setup holds — its own reading, which is fresher than the config read before it started.
     */
    fun caseSockets(held: String? = null): List<CaseSocket> =
        MeshOps.caseSockets(networkUci, swDevs, boardPorts, held ?: heldSetupPort)

    /**
     * APs with hand-off on whose mobility domain no longer matches their SSID — an SSID renamed
     * after 802.11r was switched on. Every AP and node with that name derives the domain from
     * it, so a stale one is an AP the others cannot hand off to, though it looks configured.
     */
    val staleDomains: List<WifiNetwork>
        get() = lanAps.filter { it.ieee80211r && it.mobilityDomain != MeshOps.mobilityDomain(it.ssid) }

    /** Rewrites hand-off on every LAN SSID from its current name — the fix for [staleDomains]. */
    suspend fun repairRoaming(): Boolean =
        runGuardedWifi(
            MeshOps.roamingOps(lanAps, roamingSkip),
            UiText.res(R.string.mesh_title_repair), UiText.res(R.string.mesh_done_repair),
        )

    /** The nodes, with whether each answered the last ping and how the mesh sees it. */
    private fun macOf(e: RouterEntity): String? = liveMeshMacs[e.identity] ?: e.meshMac

    fun nodes(): List<MeshNode> = nodeEntities.map { e ->
        val rtt = pings[e.host]
        val peer = macOf(e)?.let { mac -> peers.firstOrNull { it.mac == mac } }
        MeshNode(e, online = pings.containsKey(e.host) && rtt != null, rttMs = rtt, signalDbm = peer?.signalDbm)
    }

    /** Peers the primary's mesh point holds that no saved node claims — a node added by hand, or one the app forgot. */
    fun strayPeers(): List<MeshPeer> = peers.filter { p -> nodeEntities.none { macOf(it) == p.mac } }

    // -----------------------------------------------------------------------
    // The profile
    // -----------------------------------------------------------------------

    fun profileFrom(): MeshProfile = profileWith(radios.toList(), networks.toList())

    /**
     * The profile this router WOULD offer with the given radios and sections in place of what
     * it has — the shape it is about to take, so nodes can be told before it changes.
     */
    fun profileWith(radiosIn: List<WifiRadio>, networksIn: List<WifiNetwork>): MeshProfile {
        val bandOf = radiosIn.associate { it.section to it.band }
        val lanApsIn = networksIn.filter { it.mode == "ap" && it.section != MeshOps.MESH_SECTION && (it.network == "lan" || it.network.isEmpty()) }
        // Every LAN SSID, visible ones first within a band; a node carries them all.
        val ssids = lanApsIn
            .filter { !it.disabled && it.ssid.isNotEmpty() }
            .sortedBy { it.hidden }
            .mapNotNull { ap ->
                val band = bandOf[ap.device].orEmpty()
                if (band.isEmpty()) null else MeshSsid(band, ap.ssid, ap.encryption, ap.key, ap.hidden)
            }
        val plans = radiosIn.map { r ->
            val channel = r.channel.toIntOrNull()?.toString() ?: operatingChannels[r.section]?.toString() ?: "auto"
            MeshRadioPlan(r.band, channel, r.htmode, r.country)
        }
        val mesh = networksIn.firstOrNull { it.section == MeshOps.MESH_SECTION }
        val extras = extraNets(networksIn, bandOf)
        val lanNet = lan
        val prefix = lanNet?.cidrPrefix ?: IpMath.prefixOf(lanNet?.netmask.orEmpty()) ?: 24
        return MeshProfile(
            primaryIdentity = identity,
            primaryName = board?.hostname?.ifBlank { null } ?: session.target.host,
            primaryIp = lanNet?.ipaddr ?: session.target.host,
            prefix = prefix,
            poolStart = pool?.start ?: 100,
            poolLimit = pool?.limit ?: 150,
            ssids = ssids,
            radios = plans,
            meshId = mesh?.meshId,
            meshKey = mesh?.key,
            meshBand = mesh?.let { bandOf[it.device] },
            taken = (leases.map { it.ip } + neighbourIps + nodeEntities.map { it.host }).distinct(),
            primaryMacs = radioMacs.values.toList(),
            capturedEpoch = System.currentTimeMillis() / 1000,
            extras = extras,
        )
    }

    /**
     * The bridged Wi-Fi networks beside the LAN — guest, IoT, anything shaped like them: an
     * interface on a bridge device of its own with at least one enabled AP. Each gets a VLAN
     * id from 3 up, skipping ids the switch or bridge VLANs already use, in section order so
     * the number is stable across reads.
     */
    fun extraNets(networksIn: List<WifiNetwork>, bandOf: Map<String, String>): List<MeshExtraNet> {
        val used = (Parsers.switchVlans(networkUci).map { it.vlan } + Parsers.bridgeVlans(networkUci).map { it.vlan } + 1).toMutableSet()
        return extraIfaces().entries.sortedBy { it.value }.mapNotNull { (name, iface) ->
            val aps = networksIn.filter { it.mode == "ap" && it.network == iface && !it.disabled && it.ssid.isNotEmpty() }
            if (aps.isEmpty()) return@mapNotNull null
            val vid = (3..4000).first { it !in used }.also { used += it }
            MeshExtraNet(
                name = name,
                vid = vid,
                isolate = aps.any { it.isolate },
                ssids = aps.sortedBy { it.hidden }.mapNotNull { ap ->
                    val band = bandOf[ap.device].orEmpty()
                    if (band.isEmpty()) null else MeshSsid(band, ap.ssid, ap.encryption, ap.key, ap.hidden)
                },
            )
        }
    }

    /** short name → this primary's interface for each bridged network beside the LAN. */
    private fun extraIfaces(): Map<String, String> {
        val bridges = Parsers.netDevices(networkUci).filter { it.type == "bridge" }.map { it.name }.toSet()
        return networkUci.filter { (k, v) -> v == "interface" && k.count { it == '.' } == 1 }
            .keys.map { it.removePrefix("network.") }
            .filter { it != "lan" && it != "loopback" && it != MeshOps.SETUP_IFACE && networkUci["network.$it.device"] in bridges }
            .associateBy { MeshOps.extraName(it) }
    }

    /**
     * What this primary still lacks to carry its extra networks to the nodes: per network,
     * a tagged sub-interface of the mesh point and of every wired LAN socket, in the
     * network's own bridge. Idempotent; empty when everything is in place.
     */
    fun trunkOps(): List<String> {
        val p = profile ?: (if (radios.isNotEmpty()) profileFrom() else return emptyList())
        val ops = mutableListOf<String>()
        val ifaces = extraIfaces()
        val devices = Parsers.netDevices(networkUci)
        val lanDevice = networkUci["network.lan.device"].orEmpty()
        val lanPorts = devices.firstOrNull { it.name == lanDevice }?.ports.orEmpty()
            .filter { !it.contains('.') && !it.startsWith("phy") && !it.startsWith("wlan") }
        val vlans = Parsers.switchVlans(networkUci)
        val lanVlan = Parsers.lanSwitchVlan(networkUci)?.let { id -> vlans.firstOrNull { it.vlan == id } }
        val base = Parsers.lanSwitchMember(networkUci)?.substringBefore('.') ?: "eth0"
        val mesh = meshIfnames.firstOrNull()
        p.extras.forEach { x ->
            val iface = ifaces[x.name] ?: return@forEach
            val bridge = devices.firstOrNull { it.name == networkUci["network.$iface.device"].orEmpty() } ?: return@forEach
            val wanted = mutableListOf<String>()
            fun tagged(ifname: String, suffix: String) {
                val section = "${MeshOps.TRUNK_PREFIX}${x.name}_$suffix"
                if (networkUci["network.$section"] != "device") {
                    ops += "set network.$section=device"
                    ops += "set network.$section.type='8021q'"
                    ops += "set network.$section.ifname='$ifname'"
                    ops += "set network.$section.vid='${x.vid}'"
                    ops += "set network.$section.name='$ifname.${x.vid}'"
                }
                wanted += "$ifname.${x.vid}"
            }
            if (mesh != null) tagged(mesh, "mesh")
            if (swDevs.isNotEmpty() && lanVlan != null) {
                val section = "${MeshOps.TRUNK_PREFIX}${x.name}_sw"
                if (networkUci["network.$section"] != "switch_vlan") {
                    val members = Parsers.swPorts(lanVlan.ports).map { SwPort(it.port, true) }
                    ops += "set network.$section=switch_vlan"
                    ops += "set network.$section.device='${lanVlan.device}'"
                    ops += "set network.$section.vlan='${x.vid}'"
                    ops += "set network.$section.ports='${Parsers.swPortsValue(members)}'"
                }
                wanted += "$base.${x.vid}"
            } else {
                lanPorts.forEach { port -> tagged(port, port.filter { it.isLetterOrDigit() }) }
            }
            val missing = wanted.filter { it !in bridge.ports }
            if (missing.isNotEmpty()) ops += Commands.listOps("network.${bridge.section}.ports", bridge.ports + missing)
        }
        return ops
    }

    /** True when every extra network already rides the backhaul. */
    val trunksReady: Boolean get() = loaded && trunkOps().isEmpty()

    /** Writes the trunks this primary lacks, if any; a no-op otherwise. */
    suspend fun ensureTrunks(): Boolean {
        val ops = trunkOps()
        if (ops.isEmpty()) return true
        return run(
            ops, UiText.res(R.string.mesh_title_trunks), UiText.res(R.string.mesh_done_trunks),
            packages = listOf("network"), reload = Commands.NETWORK_RELOAD,
        )
    }

    // -----------------------------------------------------------------------
    // Writing
    // -----------------------------------------------------------------------

    /** The lines the roaming review shows — without whatever this hostapd cannot take. */
    fun roamingOps(): List<String> = MeshOps.roamingOps(lanAps, roamingSkip)

    suspend fun enableRoaming(): Boolean = runGuardedWifi(
        MeshOps.roamingOps(lanAps, roamingSkip),
        UiText.plural(R.plurals.mesh_title_roaming_on, lanAps.size),
        UiText.plural(R.plurals.mesh_done_roaming_on, lanAps.size),
    )

    suspend fun disableRoaming(): Boolean =
        run(MeshOps.roamingOffOps(lanAps), UiText.res(R.string.mesh_title_roaming_off), UiText.res(R.string.mesh_done_roaming_off))

    /** The lines the mesh-link review shows: channel pin plus the mesh point. */
    fun meshOps(): List<String> {
        val radio = meshRadio ?: return emptyList()
        val existing = meshIface
        val meshId = existing?.meshId?.ifEmpty { null } ?: "${MeshOps.hostnameOf(board?.hostname.orEmpty().ifEmpty { "wrtpulse" })}-mesh"
        val key = existing?.key?.ifEmpty { null } ?: MeshOps.randomKey()
        return MeshOps.pinChannelOps(radio, operatingChannels[radio.section]) +
            MeshOps.meshIfaceOps(MeshOps.MESH_SECTION, radio.section, meshId, key)
    }

    suspend fun enableMesh(): Boolean {
        if (meshProblems().isNotEmpty() || !meshCapable) return false
        val section = meshRadio?.section.orEmpty()
        return run(meshOps(), UiText.res(R.string.mesh_title_link_on, section), UiText.res(R.string.mesh_done_link_on, section))
    }

    suspend fun disableMesh(): Boolean {
        if (meshIface == null) return true
        return run(
            listOf("delete wireless.${MeshOps.MESH_SECTION}"),
            UiText.res(R.string.mesh_title_link_off), UiText.res(R.string.mesh_done_link_off),
        )
    }

    /**
     * Swaps the wpad build for the 802.11s one, detached, then waits for the radios to come
     * back and the marker to say how it went. The link drops in the middle when the phone is
     * on this router's Wi-Fi; the session reconnects on its own.
     */
    suspend fun swapWpad(): Boolean {
        val swap = wpadSwap ?: return meshCapable
        if (swapping) return false
        swapping = true
        error = null
        notice = null
        swapLog = null
        val journal = session.journal?.begin(
            JournalArea.System, UiText.res(R.string.mesh_journal_screen), UiText.res(R.string.mesh_title_swap, swap.remove, swap.install),
            commands = listOf(Commands.wpadSwap(swap.remove, swap.install, manager)),
        ).closeOnCancel()
        try {
            session.exec(Commands.wpadSwap(swap.remove, swap.install, manager), timeoutMs = 20_000)
                .requireOk("swap wpad")
        } catch (e: SshException) {
            if (e !is SshException.Disconnected && e !is SshException.Timeout) {
                error = e.uiText()
                journal?.failed(e.uiText(), exitCode = e.exitCode())
                swapping = false
                return false
            }
        }
        val deadline = System.nanoTime() + SWAP_WAIT_NANOS
        var verdict: String? = null
        while (System.nanoTime() < deadline) {
            delay(5_000)
            val text = try {
                session.exec(Commands.SWAP_STATE, timeoutMs = 8_000).stdout
            } catch (e: SshException) {
                continue
            }
            val first = text.trim().lines().firstOrNull()?.trim().orEmpty()
            swapLog = text.trim().lines().drop(1).joinToString("\n").ifBlank { null }
            if (first == "ok" || first == "failed") { verdict = first; break }
        }
        swapping = false
        return when (verdict) {
            "ok" -> {
                val done = UiText.res(R.string.mesh_swap_done, swap.install)
                notice = done
                journal?.kept(readBack = done)
                load()
                true
            }
            "failed" -> {
                val why = UiText.res(R.string.mesh_swap_failed, swap.install, swap.remove)
                error = why
                journal?.rolledBack(why, rollback = UiText.res(R.string.mesh_swap_kept, swap.remove))
                load()
                false
            }
            else -> {
                val why = UiText.res(R.string.mesh_swap_silent)
                error = why
                journal?.failed(why, exitCode = null)
                false
            }
        }
    }

    // -----------------------------------------------------------------------
    // Keeping the nodes' Wi-Fi in step
    // -----------------------------------------------------------------------

    /**
     * Reads each node's wireless config through a short session the app opens with the node's
     * own saved key, and compares its copied APs with what this router would write today.
     * Nodes that do not answer are said so; nothing is written.
     */
    suspend fun checkNodes(open: suspend (RouterEntity) -> RouterSession?) {
        val p = profile ?: return
        if (syncing) return
        syncing = true
        try {
            nodeEntities.forEach { node ->
                nodeSync[node.identity] = readNode(node, p, open)?.first ?: return@forEach
            }
        } finally {
            syncing = false
        }
    }

    /** One node's verdict, plus what it carries, so a push can build its ops without a second read. */
    private suspend fun readNode(
        node: RouterEntity,
        p: MeshProfile,
        open: suspend (RouterEntity) -> RouterSession?,
    ): Pair<NodeSync, Pair<List<WifiRadio>, List<WifiNetwork>>?>? {
        val session = open(node)
        if (session == null) {
            nodeSync[node.identity] = NodeSync.Unreachable(UiText.res(R.string.mesh_sync_no_credentials))
            return null
        }
        return try {
            val out = session.exec(Commands.WIRELESS_CONFIG + "; echo ${Commands.SECTION} macs; " + Commands.WIFI_MACS, timeoutMs = 12_000)
                .requireOk("read node wireless").stdout
            val parts = Parsers.sections("${Commands.SECTION} uci\n" + out)
            val (radios, networks) = Parsers.wireless(Parsers.uciShow(parts["uci"].orEmpty()))
            Parsers.iwDevs(parts["macs"].orEmpty()).firstOrNull { it.type.contains("mesh", ignoreCase = true) }
                ?.mac?.takeIf { it.isNotEmpty() }?.let { liveMeshMacs[node.identity] = it }
            val meshRadio = networks.firstOrNull { it.section == MeshOps.MESH_SECTION }?.device
            val radioDrift = MeshOps.radioDrift(p, radios, meshRadio)
            val verdict = when {
                radioDrift != null -> NodeSync.OutOfDate(radioDrift)
                MeshOps.apsInSync(p, radios, networks) -> NodeSync.InSync
                else -> NodeSync.OutOfDate(MeshOps.driftSummary(p, radios, networks))
            }
            verdict to (radios to networks)
        } catch (e: SshException) {
            NodeSync.Unreachable(if (e.message != null) e.uiText() else UiText.res(R.string.mesh_sync_no_answer)) to null
        } finally {
            runCatching { session.disconnect() }
        }
    }

    /** True when at least one node was last seen out of date. */
    val anyOutOfDate: Boolean get() = nodeSync.values.any { it is NodeSync.OutOfDate }

    /**
     * Rewrites the copied APs on every out-of-date node from this router's current SSIDs, one
     * `wifi reload` each. Only the wireless file changes and no address moves, so no rollback
     * is armed; a wireless node stays reachable over its mesh link whatever its APs do.
     */
    suspend fun pushNodes(
        open: suspend (RouterEntity) -> RouterSession?,
        /** What to write; the current profile unless the caller knows what this router is about to become. */
        profileToPush: MeshProfile? = profile,
        /** Every node, not only those last seen out of date — before a change that will cut the link. */
        all: Boolean = false,
    ) {
        val p = profileToPush ?: return
        if (syncing) return
        // The primary's side first: the trunks the nodes' guest and IoT traffic will ride.
        if (p.extras.isNotEmpty()) ensureTrunks()
        syncing = true
        pushing = true
        syncNotice = null
        var pushed = 0
        var failed = 0
        try {
            nodeEntities.filter { all || nodeSync[it.identity] is NodeSync.OutOfDate }.forEach { node ->
                val session = open(node)
                if (session == null) { failed++; return@forEach }
                try {
                    val out = session.exec(
                        Commands.WIRELESS_CONFIG + "; echo ${Commands.SECTION} net; " + Commands.NETWORK_CONFIG +
                            "; echo ${Commands.SECTION} swconfig; " + Commands.SWCONFIG + "; echo ${Commands.SECTION} macs; " + Commands.WIFI_MACS +
                            "; echo ${Commands.SECTION} hostapd; " + Commands.HOSTAPD_PROBE,
                        timeoutMs = 20_000,
                    ).requireOk("read node").stdout
                    val parts = Parsers.sections("${Commands.SECTION} uci\n" + out)
                    val (radios, networks) = Parsers.wireless(Parsers.uciShow(parts["uci"].orEmpty()))
                    val nodeNet = Parsers.uciShow(parts["net"].orEmpty())
                    val nodeSw = Parsers.switchDevs(parts["swconfig"].orEmpty())
                    // What this node's own hostapd cannot take; written blind it would silence the node.
                    val nodeSkip = MeshOps.unsupportedRoaming(Parsers.hostapdUnknownItems(parts["hostapd"].orEmpty()))
                    val meshDev = Parsers.iwDevs(parts["macs"].orEmpty()).firstOrNull { it.type.contains("mesh", ignoreCase = true) }
                    val meshRadio = networks.firstOrNull { it.section == MeshOps.MESH_SECTION }?.device
                    val ops = MeshOps.nodeRadioOps(p, radios, meshRadio) + MeshOps.nodeApOps(p, radios, networks, nodeSkip) +
                        MeshOps.nodeExtraOps(p, radios, meshRadio, meshDev?.ifname, nodeNet, nodeSw, networks, nodeSkip)
                    // The watchdog first, so a node whose reload moves it off this channel can
                    // still find its way back; then the batch. A reload that takes the link is
                    // expected and treated below as delivered.
                    if (meshRadio != null) runCatching { session.exec(Commands.MESH_WATCH_INSTALL, timeoutMs = 20_000) }
                    session.exec(Commands.uciBatch(ops, listOf("network", "wireless"), "(sleep 1; /etc/init.d/network reload; wifi reload) >/dev/null 2>&1 & echo scheduled"), timeoutMs = 30_000)
                        .requireOk("uci batch")
                    nodeSync[node.identity] = NodeSync.InSync
                    pushed++
                } catch (e: SshException) {
                    // The reload can take the phone's own Wi-Fi with it when it sits on that node.
                    if (e is SshException.Disconnected || e is SshException.Timeout) {
                        nodeSync[node.identity] = NodeSync.Unknown
                        pushed++
                    } else {
                        nodeSync[node.identity] = NodeSync.Unreachable(if (e.message != null) e.uiText() else UiText.res(R.string.mesh_sync_failed))
                        failed++
                    }
                } finally {
                    runCatching { session.disconnect() }
                }
            }
        } finally {
            syncing = false
            pushing = false
        }
        syncNotice = when {
            failed == 0 -> UiText.plural(R.plurals.mesh_sync_pushed, pushed)
            else -> UiText.res(R.string.mesh_sync_partial, pushed, failed)
        }
    }

    /**
     * Applies a wireless batch under [Commands.wifiApply]'s rollback, then waits for every AP
     * to beacon again before confirming. hostapd rejects a whole radio over one option it does
     * not know, and when that happens this phone is usually among the clients that just lost
     * the network — so the confirm is earned by [Commands.AP_HEALTH], the restore is sent the
     * moment the APs are seen down, and the router restores by itself if the app never gets
     * back to say either.
     */
    private suspend fun runGuardedWifi(ops: List<String>, title: UiText, done: UiText): Boolean {
        if (ops.isEmpty() || applying) return true
        applying = true
        error = null
        notice = null
        val expected = expectedApCount()
        val diff = JournalTitles.batch(ops)
        val journal = session.journal?.begin(
            JournalArea.Wireless, UiText.res(R.string.mesh_journal_screen), title, diff,
            listOf("uci commit wireless && wifi reload   # rollback armed", Commands.WIFI_CONFIRM),
        )
        // What a cancel finds armed: with no confirm, the router's watcher puts the old wireless back.
        var armed = UiText.res(R.string.mesh_journal_rollback_unconfirmed)
        journal.closeOnCancel { armed }
        try {
            try {
                session.exec(Commands.wifiApply(ops), timeoutMs = 60_000).requireOk("apply wireless")
            } catch (e: SshException) {
                // The reload takes the app's own Wi-Fi with it; anything else is a real failure.
                if (e !is SshException.Disconnected && e !is SshException.Timeout) {
                    error = failed(e.uiText())
                    journal?.failed(e.uiText(), exitCode = e.exitCode())
                    return false
                }
            }
            notice = UiText.res(R.string.mesh_wifi_waiting)
            if (waitForAps(expected)) {
                // Disarmed only once the router said so; a leave mid-confirm is passed on, so
                // the entry doesn't claim a confirm the router may never have had.
                val confirmed = runCatchingUnlessCancelled {
                    session.exec(Commands.WIFI_CONFIRM, timeoutMs = 10_000).stdout.contains("confirmed")
                }.getOrDefault(false)
                if (confirmed) armed = UiText.res(R.string.mesh_journal_rollback_disarmed)
                load()
                notice = done
                journal?.kept(readBack = UiText.res(R.string.mesh_journal_aps_back), rollback = armed)
                return true
            }
            val rejected = runCatchingUnlessCancelled {
                session.exec(Commands.HOSTAPD_REJECTIONS, timeoutMs = 10_000).stdout.trim().lines().filter { it.isNotBlank() }
            }.getOrDefault(emptyList())
            // Put back by the app when the router says so, or when its wifi reload took the link
            // before the reply; a leave before it was sent is passed on, like the confirm's.
            val putBack = runCatchingUnlessCancelled {
                session.exec(Commands.WIFI_ROLLBACK_NOW, timeoutMs = 30_000).stdout.contains("rolled-back")
            }.getOrElse { it is SshException.Disconnected || it is SshException.Timeout }
            if (putBack) armed = UiText.res(R.string.mesh_journal_rollback_app)
            delay(3_000)
            load()
            val seconds = (AP_WAIT_ROUNDS * AP_WAIT_MS / 1000).toInt()
            val why = if (rejected.isEmpty()) UiText.res(R.string.mesh_error_rolled_back, seconds)
            else UiText.res(R.string.mesh_error_rolled_back_rejected, seconds, rejected.joinToString(", "))
            error = why
            journal?.rolledBack(why, rollback = armed)
            return false
        } finally {
            applying = false
        }
    }

    /** APs that should be on the air after a reload: enabled, on a radio that is enabled. */
    private fun expectedApCount(): Int {
        val radioOff = radios.filter { it.disabled }.map { it.section }.toSet()
        return networks.count { it.mode == "ap" && !it.disabled && it.device !in radioOff }
    }

    /**
     * Polls [Commands.AP_HEALTH] until every AP netdev has a channel and at least [expected]
     * exist — a 2.4 GHz radio's 40 MHz coexistence scan alone can hold hostapd for ten seconds,
     * hence the patience. A dropped link mid-way is the reload biting, so it is retried, not
     * treated as an answer.
     */
    private suspend fun waitForAps(expected: Int): Boolean {
        repeat(AP_WAIT_ROUNDS) {
            delay(AP_WAIT_MS)
            val health = try {
                Parsers.apHealth(session.exec(Commands.AP_HEALTH, timeoutMs = 8_000).stdout)
            } catch (e: SshException) {
                return@repeat
            }
            if (health.size >= maxOf(expected, 1) && health.values.all { it }) return true
        }
        return false
    }

    private suspend fun run(
        ops: List<String>,
        title: UiText,
        done: UiText,
        packages: List<String> = listOf("wireless"),
        reload: String = "wifi reload",
    ): Boolean {
        if (ops.isEmpty() || applying) return true
        applying = true
        error = null
        notice = null
        val diff = JournalTitles.batch(ops)
        val journal = session.journal?.begin(
            if ("wireless" in packages) JournalArea.Wireless else JournalArea.Network, UiText.res(R.string.mesh_journal_screen),
            title, diff, listOf(packages.joinToString(" && ") { "uci commit $it" } + " && $reload"),
        ).closeOnCancel()
        return try {
            session.exec(Commands.uciBatch(ops, packages, reload), timeoutMs = 60_000)
                .requireOk("uci batch")
            load()
            notice = done
            journal?.kept(readBack = done, rollback = UiText.res(R.string.mesh_journal_rollback_none))
            true
        } catch (e: SshException) {
            // A wifi reload drops the app's own Wi-Fi for a moment; a lost link right after
            // a committed batch is the reload biting, not a failure to apply. The re-read
            // still matters — it is what refreshes the profile nodes are built from — so it
            // is retried once the link is back rather than left to the next timer tick.
            if (e is SshException.Disconnected || e is SshException.Timeout) {
                val dropped = UiText.res(R.string.common_sentences_2, done, UiText.res(R.string.mesh_link_dropped))
                notice = dropped
                journal?.kept(readBack = dropped, rollback = UiText.res(R.string.mesh_journal_rollback_none), exitCode = null)
                repeat(4) {
                    delay(4_000)
                    load()
                    if (error == null) return@repeat
                }
                true
            } else {
                error = e.uiText()
                journal?.failed(e.uiText(), exitCode = e.exitCode())
                false
            }
        } finally {
            applying = false
        }
    }

    companion object {
        /** How long the guarded wireless apply waits for the APs: 12 × 3 s. */
        const val AP_WAIT_ROUNDS = 12
        const val AP_WAIT_MS = 3_000L

        private const val SWAP_WAIT_NANOS = 240_000_000_000L

        /** "Failed: …" around a reason. An [Outcome]'s kind carries the failure; this is only the words. */
        private fun failed(why: UiText): UiText = UiText.res(R.string.common_failed, why)
    }
}
