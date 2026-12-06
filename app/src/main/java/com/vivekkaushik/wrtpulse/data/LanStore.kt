package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.BridgeVlan
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DhcpPool
import com.vivekkaushik.wrtpulse.ops.IpMath
import com.vivekkaushik.wrtpulse.ops.LanLive
import com.vivekkaushik.wrtpulse.ops.LanNet
import com.vivekkaushik.wrtpulse.ops.Lease
import com.vivekkaushik.wrtpulse.ops.MeshOps
import com.vivekkaushik.wrtpulse.ops.Neigh
import com.vivekkaushik.wrtpulse.ops.NetDev
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.Reservation
import com.vivekkaushik.wrtpulse.ops.SwPort
import com.vivekkaushik.wrtpulse.ops.BoardPort
import com.vivekkaushik.wrtpulse.ops.SwitchDev
import com.vivekkaushik.wrtpulse.ops.SwitchVlan
import com.vivekkaushik.wrtpulse.ops.VlanPort
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.exitCode
import com.vivekkaushik.wrtpulse.text.uiText

/** A static lease the user has drawn up. Nothing exists on the router until apply. */
data class ResvDraft(
    val id: Int,
    val name: String,
    val mac: String,
    val ip: String,
)

/** A VLAN staged onto a bridge. Ports are added by tapping the matrix, same as a saved one. */
data class VlanDraft(
    val id: Int,
    val device: String,
    val vlan: Int,
    val ports: List<VlanPort>,
)

/** How a port sits in a VLAN. The matrix cycles through these in order. */
enum class PortState { Off, Untagged, Tagged }

/** Where an address sits in the LAN, for the reservation sheet's line under the field. */
enum class AddressPlacement(@param:StringRes val label: Int) {
    Outside(R.string.lan_place_outside),
    Router(R.string.lan_place_router),
    Pool(R.string.lan_place_pool),
    Below(R.string.lan_place_below),
    Above(R.string.lan_place_above),
}

/**
 * The LAN: its subnet, the DHCP server on it, the static leases, and the switch VLANs behind
 * it — design screens 21-25.
 *
 * Same contract as [WifiStore]: every edit is staged here, the review sheet shows the exact
 * uci operations, and the router hears nothing until apply. Two config files are in play
 * (`network` and `dhcp`) and they are committed together, because a subnet that moves
 * without its DHCP pool leaves every client asking the wrong router for an address.
 */
class LanStore(private val session: RouterSession) : Refreshable {

    /** The interface this screen is about. Every OpenWrt install calls it `lan`. */
    val section = "lan"

    var net by mutableStateOf<LanNet?>(null); private set
    var live by mutableStateOf<LanLive?>(null); private set
    var pool by mutableStateOf<DhcpPool?>(null); private set
    val reservations = mutableStateListOf<Reservation>()
    val leases = mutableStateListOf<Lease>()
    val neighbours = mutableStateListOf<Neigh>()
    val devs = mutableStateListOf<NetDev>()
    val vlans = mutableStateListOf<BridgeVlan>()
    val swVlans = mutableStateListOf<SwitchVlan>()

    /** The switch chips, on the boards that have one. Empty on DSA. */
    val swDevs = mutableStateListOf<SwitchDev>()

    /** The chip's ports as the board file names them, per chip. Empty when it says nothing. */
    val boardPorts = mutableStateMapOf<String, List<BoardPort>>()

    /** The `network` config as read, for the handful of lookups that need the raw map. */
    private val networkUci = mutableStateMapOf<String, String>()

    /** swconfig VLANs the apply would create. */
    val swVlanDrafts = mutableStateListOf<SwVlanDraft>()

    /** dnsmasq's process, not its config: `ignore '0'` with nothing running serves nobody. */
    var dnsmasqRunning by mutableStateOf(false); private set

    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null)

    /**
     * Set once an apply has moved the router's own address. The session is gone at that
     * point — there is nothing left to re-read, so the screen stops showing state and says
     * where the router went instead.
     */
    var movedTo by mutableStateOf<String?>(null); private set

    /** Full uci path → (saved value, staged value). */
    val staged = mutableStateMapOf<String, Pair<String, String>>()

    /** Full uci path → (saved list, staged list), for `dns` and `dhcp_option`. */
    val stagedLists = mutableStateMapOf<String, Pair<List<String>, List<String>>>()

    /** Sections staged for `uci delete`, as full paths: `dhcp.cfg0a3b`, `network.vlan20`. */
    val deletions = mutableStateListOf<String>()

    val resvDrafts = mutableStateListOf<ResvDraft>()
    val vlanDrafts = mutableStateListOf<VlanDraft>()
    private var nextDraftId by mutableIntStateOf(1)

    val pendingCount: Int
        get() = staged.size + stagedLists.size + deletions.size + resvDrafts.size +
            vlanDrafts.size + swVlanDrafts.size

    /**
     * Runs before the batch — the auto-backup hook. Set by the app when "snapshot before
     * every Apply" is on; the store itself knows nothing about backups. A failure here
     * aborts the apply, because a snapshot that silently didn't happen is not a snapshot.
     */
    var beforeApply: (suspend () -> Unit)? = null

    /** Told how each apply ended: true when the router kept it, false when it failed or rolled back. */
    var afterApply: ((kept: Boolean) -> Unit)? = null

    // -----------------------------------------------------------------------
    // Reading
    // -----------------------------------------------------------------------

    override suspend fun load() {
        if (movedTo != null) return
        try {
            val out = session.exec(Commands.lanState(section), timeoutMs = 20_000)
                .requireOk("read lan").stdout
            ingest(Parsers.sections(out))
            loaded = true
            error = null
        } catch (e: SshException) {
            error = e.uiText()
        }
    }

    /**
     * Everything [load] does apart from the round trip. Split out because it is where all the
     * parsing lives: the tests feed it captured router output and never need a connection.
     */
    fun ingest(parts: Map<String, String>) {
        val network = Parsers.uciShow(parts["net"].orEmpty())
        val dhcp = Parsers.uciShow(parts["dhcp"].orEmpty())
        net = Parsers.lanNet(network, section)
        live = Parsers.interfaceStatus(parts["live"].orEmpty())
        pool = Parsers.dhcpPools(dhcp).firstOrNull { it.interfaceName == section }
        reservations.clear(); reservations.addAll(Parsers.reservations(dhcp).sortedBy { sortKey(it.ip) })
        leases.clear(); leases.addAll(Parsers.leases(parts["leases"].orEmpty()))
        neighbours.clear(); neighbours.addAll(Parsers.neighEntries(parts["neigh"].orEmpty()))
        devs.clear(); devs.addAll(Parsers.netdevs(parts["links"].orEmpty()))
        vlans.clear(); vlans.addAll(Parsers.bridgeVlans(network))
        swVlans.clear(); swVlans.addAll(Parsers.switchVlans(network))
        swDevs.clear(); swDevs.addAll(Parsers.switchDevs(parts["swconfig"].orEmpty()))
        boardPorts.clear(); boardPorts.putAll(Parsers.boardSwitchPorts(parts["board"].orEmpty()))
        networkUci.clear(); networkUci.putAll(network)
        dnsmasqRunning = parts["dnsmasq"].orEmpty().contains("running")
    }

    /** The raw uci behind a section — what "view command" opens. */
    suspend fun showUci(path: String): UiText = try {
        session.exec(Commands.showUci(path), timeoutMs = 8_000).stdout.trim()
            .ifEmpty { null }?.let { UiText.verbatim(it) }
            ?: UiText.res(R.string.common_uci_empty, path)
    } catch (e: SshException) {
        if (e.message == null) UiText.res(R.string.common_uci_unreadable, path) else e.uiText()
    }

    // -----------------------------------------------------------------------
    // Staging
    // -----------------------------------------------------------------------

    fun stage(path: String, saved: String, value: String) {
        if (value == saved) staged.remove(path) else staged[path] = saved to value
    }

    fun value(path: String, saved: String): String = staged[path]?.second ?: saved

    /**
     * Stages a value whose spelling is not significant.
     *
     * `ports '3 5 0t'` and `ports '0t 3 5'` are the same port map, so cycling a chip all the
     * way round must not leave a staged change that rewrites the option for nothing. The
     * `-` line in the diff still shows the file's own spelling.
     */
    private fun stageNormalised(
        path: String,
        saved: String,
        value: String,
        normalise: (String) -> String,
    ) {
        if (normalise(value) == normalise(saved)) staged.remove(path)
        else staged[path] = saved to value
    }

    fun stageList(path: String, saved: List<String>, values: List<String>) {
        if (values == saved) stagedLists.remove(path) else stagedLists[path] = saved to values
    }

    fun list(path: String, saved: List<String>): List<String> = stagedLists[path]?.second ?: saved

    fun stageDelete(path: String) {
        if (path !in deletions) deletions.add(path)
    }

    fun undoDelete(path: String) = deletions.remove(path)

    fun isDeleting(path: String) = path in deletions

    fun revert() {
        staged.clear()
        stagedLists.clear()
        deletions.clear()
        resvDrafts.clear()
        vlanDrafts.clear()
        swVlanDrafts.clear()
        unreachableNodes.clear()
        error = null
    }

    // ---- the subnet ----

    private val ipPath get() = "network.$section.ipaddr"
    private val maskPath get() = "network.$section.netmask"
    val dnsPath get() = "network.$section.dns"

    /**
     * True when this router spells its address as CIDR. Those configs carry no `netmask`
     * option at all, so the two edits have to be written back as one.
     */
    val cidrStyle: Boolean get() = net?.cidrPrefix != null

    /**
     * The saved netmask, whatever form the router keeps it in: the option, else the prefix
     * embedded in `ipaddr`, else what netifd reports for the live interface.
     */
    private val savedNetmask: String
        get() = net?.netmask.orEmpty().ifBlank {
            val bits = net?.cidrPrefix ?: live?.prefix?.takeIf { it in 1..32 }
            bits?.let { IpMath.netmaskOf(it) } ?: "255.255.255.0"
        }

    /** The router's LAN address as the screen should show it: staged if edited, else saved. */
    val routerIp: String get() = value(ipPath, net?.ipaddr.orEmpty())
    val netmask: String get() = value(maskPath, savedNetmask)
    val prefix: Int get() = IpMath.prefixOf(netmask) ?: 24
    val dns: List<String> get() = list(dnsPath, net?.dns.orEmpty())

    fun stageRouterIp(value: String) = stage(ipPath, net?.ipaddr.orEmpty(), value.trim())

    fun stageNetmask(value: String) = stage(maskPath, savedNetmask, value.trim())

    fun stageDns(values: List<String>) = stageList(dnsPath, net?.dns.orEmpty(), values)

    /** True once the staged address differs from the one this session is talking to. */
    val movesAddress: Boolean
        get() = net?.ipaddr?.let { it.isNotEmpty() && routerIp != it } == true

    private val savedPrefix: Int get() = IpMath.prefixOf(savedNetmask) ?: 24

    /** True when the subnet itself changes — the router's address or the prefix. Every mesh node has to follow either. */
    val movesSubnet: Boolean get() = movesAddress || (net != null && prefix != savedPrefix)

    // ---- the mesh nodes, which live in this subnet too ----

    /** This router's mesh nodes as the app has them saved. Set by the app, like [MeshStore.nodeEntities]. */
    var nodes by mutableStateOf<List<RouterEntity>>(emptyList())

    /** A short session to one node on its own saved credentials; null when the row has none. Set by the app. */
    var openNode: (suspend (RouterEntity) -> RouterSession?)? = null

    /** Told where each node went once this router has moved — the saved row has to follow it. Set by the app. */
    var nodeMoved: (suspend (RouterEntity, String) -> Unit)? = null

    /** Nodes the last apply could not take along, with why. The subnet stayed put; [apply] with `leaveBehind` moves it anyway. */
    val unreachableNodes = mutableStateListOf<UiText>()

    /** name → the address each node took, for the moved panel. */
    val followedNodes = mutableStateListOf<Pair<String, String>>()

    private val oldNetwork: Long? get() = IpMath.parse(net?.ipaddr.orEmpty())?.let { IpMath.networkOf(it, savedPrefix) }

    private fun onThisLan(node: RouterEntity): Boolean =
        IpMath.parse(node.host)?.let { h -> oldNetwork?.let { IpMath.networkOf(h, savedPrefix) == it } } == true

    /**
     * Each node on this LAN and the address it takes in the new subnet — null when the new
     * subnet has no room for it. Empty unless the subnet moves. A node whose saved address is
     * not on this LAN at all is left out: it was cut off before, and is in [strandedNodes].
     */
    fun nodeMoves(): List<Pair<RouterEntity, String?>> {
        if (!movesSubnet || IpMath.parse(routerIp) == null) return emptyList()
        val taken = reservationRows().filterNot { it.deleting }.map { it.ip }.toMutableSet()
        return nodes.filter(::onThisLan).map { node ->
            val to = MeshOps.followAddress(node.host, savedPrefix, routerIp, prefix, poolStart, poolLimit, taken)
            to?.let { taken += it }
            node to to
        }
    }

    /** Nodes saved at an address outside this LAN — already cut off, so nothing can tell them. */
    fun strandedNodes(): List<RouterEntity> = if (!movesSubnet) emptyList() else nodes.filterNot(::onThisLan)

    // ---- the DHCP server ----

    private fun dhcpPath(option: String) = "dhcp.${pool?.section ?: section}.$option"

    val dhcpOn: Boolean get() = value(dhcpPath("ignore"), if (pool?.ignore == true) "1" else "0") != "1"
    val poolStart: Int get() = value(dhcpPath("start"), (pool?.start ?: 100).toString()).toIntOrNull() ?: 0
    val poolLimit: Int get() = value(dhcpPath("limit"), (pool?.limit ?: 150).toString()).toIntOrNull() ?: 0
    val leaseTime: String get() = value(dhcpPath("leasetime"), pool?.leasetime.orEmpty().ifBlank { "12h" })
    val dhcpOptions: List<String> get() = list(dhcpPath("dhcp_option"), pool?.options.orEmpty())

    fun toggleDhcp() = stage(dhcpPath("ignore"), if (pool?.ignore == true) "1" else "0", if (dhcpOn) "1" else "0")

    fun stagePoolStart(value: String) = stage(dhcpPath("start"), (pool?.start ?: 100).toString(), value.trim())

    fun stagePoolLimit(value: String) = stage(dhcpPath("limit"), (pool?.limit ?: 150).toString(), value.trim())

    fun stageLeaseTime(value: String) =
        stage(dhcpPath("leasetime"), pool?.leasetime.orEmpty().ifBlank { "12h" }, value)

    fun stageDhcpOptions(values: List<String>) =
        stageList(dhcpPath("dhcp_option"), pool?.options.orEmpty(), values)

    /** The subnet the pool is measured against — the staged one, because that is what applies. */
    val networkAddress: Long? get() = IpMath.parse(routerIp)?.let { IpMath.networkOf(it, prefix) }

    val poolRange: LongRange?
        get() = networkAddress?.let { IpMath.poolRange(it, prefix, poolStart, poolLimit) }

    // ---- static leases ----

    /**
     * Every device the router can see, reservation or not: leases first, then anything in the
     * neighbour table that never took a lease (a statically configured machine, or a wired
     * client whose lease has expired but is still talking).
     */
    fun activeClients(): List<LanClient> {
        val byMac = linkedMapOf<String, LanClient>()
        leases.forEach { lease ->
            byMac[lease.mac] = LanClient(
                mac = lease.mac,
                ip = lease.ip,
                name = lease.hostname.orEmpty(),
                expiry = lease.expiry,
            )
        }
        neighbours
            // A v6 link-local neighbour is not something DHCP handed out, and a neighbour on
            // another interface is not on this LAN — on a router repeating an upstream in the
            // same /24, the upstream's own gateway turned up here as a client.
            .filter {
                it.mac.isNotEmpty() && it.state != "FAILED" && IpMath.valid(it.ip) &&
                    (lanDevice.isEmpty() || it.dev == lanDevice)
            }
            .forEach { neigh ->
                if (byMac[neigh.mac] == null) {
                    byMac[neigh.mac] = LanClient(neigh.mac, neigh.ip, "", 0)
                }
            }
        // Rows, not the saved list: a reservation staged a moment ago has to show as one, or
        // the row keeps offering Reserve IP and a second tap stages a duplicate.
        val reserved = reservationRows().filterNot { it.deleting }.associateBy { it.mac }
        return byMac.values
            .map { it.copy(reservedIp = reserved[it.mac]?.ip) }
            .sortedBy { sortKey(it.ip) }
    }

    /** Reservations as the list should render them, staged edits and deletions included. */
    fun reservationRows(): List<ResvRow> {
        val saved = reservations.map { resv ->
            val path = "dhcp.${resv.section}"
            ResvRow(
                key = path,
                section = resv.section,
                draftId = null,
                name = value("$path.name", resv.name),
                mac = value("$path.mac", resv.mac),
                ip = value("$path.ip", resv.ip),
                isNew = false,
                changed = staged.keys.any { it.startsWith("$path.") },
                deleting = path in deletions,
            )
        }
        val drafts = resvDrafts.map { draft ->
            ResvRow(
                key = "draft:${draft.id}",
                section = null,
                draftId = draft.id,
                name = draft.name,
                mac = draft.mac,
                ip = draft.ip,
                isNew = true,
                changed = true,
                deleting = false,
            )
        }
        return (saved + drafts).sortedBy { sortKey(it.ip) }
    }

    fun addReservation(name: String, mac: String, ip: String): ResvDraft {
        val draft = ResvDraft(nextDraftId++, name.trim(), mac.trim().lowercase(), ip.trim())
        resvDrafts.add(draft)
        return draft
    }

    fun editReservation(section: String, name: String, mac: String, ip: String) {
        val saved = reservations.firstOrNull { it.section == section } ?: return
        stage("dhcp.$section.name", saved.name, name.trim())
        stage("dhcp.$section.mac", saved.mac, mac.trim().lowercase())
        stage("dhcp.$section.ip", saved.ip, ip.trim())
    }

    fun updateDraft(id: Int, name: String, mac: String, ip: String) {
        val index = resvDrafts.indexOfFirst { it.id == id }
        if (index >= 0) {
            resvDrafts[index] = resvDrafts[index]
                .copy(name = name.trim(), mac = mac.trim().lowercase(), ip = ip.trim())
        }
    }

    fun removeDraft(id: Int) = resvDrafts.removeAll { it.id == id }

    /**
     * Addresses something already holds — what a new reservation must not land on.
     *
     * [exceptMac] is the device being reserved, and the address it holds right now is the
     * whole point: pinning the lease a device already has is the common case, and counting
     * that lease as a clash refused it.
     */
    fun takenAddresses(
        exceptSection: String? = null,
        exceptDraft: Int? = null,
        exceptMac: String? = null,
    ): Set<Long> {
        val mac = exceptMac?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        return (reservationRows()
            .filterNot { it.section != null && it.section == exceptSection }
            .filterNot { it.draftId != null && it.draftId == exceptDraft }
            .filterNot { mac != null && it.mac == mac }
            .filterNot { it.deleting }
            .mapNotNull { IpMath.parse(it.ip) } +
            leases.filterNot { mac != null && it.mac == mac }.mapNotNull { IpMath.parse(it.ip) })
            .toSet()
    }

    /** The address the add-reservation sheet should open with. */
    fun suggestedIp(): String {
        val network = networkAddress ?: return ""
        val router = IpMath.parse(routerIp) ?: 0
        return IpMath.firstFree(network, prefix, takenAddresses(), poolRange, router).orEmpty()
    }

    /** Where an address sits, for the sheet's line under the field. */
    fun addressPlacement(ip: String): AddressPlacement? {
        val value = IpMath.parse(ip) ?: return null
        val network = networkAddress ?: return null
        if (IpMath.networkOf(value, prefix) != network) return AddressPlacement.Outside
        val range = poolRange
        return when {
            value == IpMath.parse(routerIp) -> AddressPlacement.Router
            range != null && value in range -> AddressPlacement.Pool
            range != null && value < range.first -> AddressPlacement.Below
            else -> AddressPlacement.Above
        }
    }

    // ---- VLANs ----

    /** The netdev the LAN interface is on — the only one whose neighbours are LAN clients. */
    val lanDevice: String get() = (live?.device ?: net?.device).orEmpty()

    /** The bridge the LAN interface sits on: `br-lan`, or `br-lan.1` reduced to its bridge. */
    val lanBridge: String
        get() = (net?.device ?: live?.device).orEmpty().substringBefore('.')

    /** The VLAN carrying the LAN interface, when the interface names one. */
    val lanVlan: Int?
        get() = (net?.device ?: "").substringAfter('.', "").toIntOrNull()

    fun vlanRows(): List<VlanRow> {
        val saved = vlans.map { vlan ->
            val path = "network.${vlan.section}"
            VlanRow(
                key = path,
                section = vlan.section,
                draftId = null,
                device = vlan.device,
                vlan = vlan.vlan,
                ports = portsOf(path, vlan.ports),
                isNew = false,
                changed = path in stagedLists,
                deleting = path in deletions,
            )
        }
        val drafts = vlanDrafts.map { draft ->
            VlanRow(
                key = "vlandraft:${draft.id}",
                section = null,
                draftId = draft.id,
                device = draft.device,
                vlan = draft.vlan,
                ports = draft.ports,
                isNew = true,
                changed = true,
                deleting = false,
            )
        }
        return (saved + drafts).sortedBy { it.vlan }
    }

    private fun portsOf(path: String, saved: List<VlanPort>): List<VlanPort> =
        list("$path.ports", saved.map { it.token() }).map { Parsers.vlanPort(it) }

    /** Off → untagged → tagged → off, the cycle the design's port chips describe. */
    fun cyclePort(row: VlanRow, port: String) {
        val next = when (stateOf(row, port)) {
            PortState.Off -> PortState.Untagged
            PortState.Untagged -> PortState.Tagged
            PortState.Tagged -> PortState.Off
        }
        setPort(row, port, next)
    }

    fun stateOf(row: VlanRow, port: String): PortState {
        val entry = row.ports.firstOrNull { it.name == port } ?: return PortState.Off
        return if (entry.tagged) PortState.Tagged else PortState.Untagged
    }

    fun setPort(row: VlanRow, port: String, state: PortState) {
        val without = row.ports.filterNot { it.name == port }
        val updated = when (state) {
            PortState.Off -> without
            // An untagged port needs the PVID or nothing arriving on it belongs to this VLAN.
            PortState.Untagged -> without + VlanPort(port, tagged = false, pvid = true)
            PortState.Tagged -> without + VlanPort(port, tagged = true, pvid = false)
        }.sortedBy { it.name }
        if (row.draftId != null) {
            val index = vlanDrafts.indexOfFirst { it.id == row.draftId }
            if (index >= 0) vlanDrafts[index] = vlanDrafts[index].copy(ports = updated)
        } else if (row.section != null) {
            val savedPorts = vlans.firstOrNull { it.section == row.section }?.ports.orEmpty()
            // Sorted on both sides for the same reason the swconfig map is normalised: a
            // round trip through the chips must come back to "nothing staged".
            stageList(
                "network.${row.section}.ports",
                savedPorts.map { it.token() }.sorted(),
                updated.map { it.token() },
            )
        }
    }

    fun addVlan(vlan: Int): VlanDraft {
        val draft = VlanDraft(nextDraftId++, lanBridge.ifEmpty { "br-lan" }, vlan, emptyList())
        vlanDrafts.add(draft)
        return draft
    }

    fun removeVlanDraft(id: Int) = vlanDrafts.removeAll { it.id == id }

    /** The next VLAN id nothing holds — what the create sheet opens with. */
    fun freeVlanId(): Int {
        val taken = (vlans.map { it.vlan } + vlanDrafts.map { it.vlan }).toSet()
        return (1..4094).firstOrNull { it !in taken } ?: 4094
    }

    /**
     * Whether a VLAN can be deleted from its row. The one the LAN interface rides cannot:
     * removing it takes away the netdev the router's own address is on, and nothing left in
     * the app could put it back.
     */
    fun vlanDeleteBlock(row: VlanRow): UiText? = when {
        row.draftId != null -> null
        row.vlan == lanVlan && row.device == lanBridge ->
            UiText.res(R.string.lan_vlan_block, row.vlan, net?.device.toString())
        else -> null
    }

    // ---- swconfig VLANs ----

    /**
     * The first chip — what says "this is a swconfig board", and where a new VLAN goes
     * unless the caller names another. Everything that judges a VLAN goes through [chip]
     * with the VLAN's own device instead: a board with two switches — an MT7620A with an
     * external chip on its LAN ports, say — has two CPU ports and two port 0s, and reading
     * every VLAN against the first chip refused changes on the second for sins it had not
     * committed.
     */
    val switchDev: SwitchDev? get() = swDevs.firstOrNull()

    /**
     * The chip a VLAN's `device` names. A board with one chip whose VLANs call it something
     * else (one chip, renamed) still gets that chip, so its ports and CPU port are known.
     */
    fun chip(device: String?): SwitchDev? =
        swDevs.firstOrNull { it.name == device } ?: swDevs.singleOrNull()

    /** The device a swconfig call without one means: the first chip's name. */
    private fun chipName(device: String?): String? = device ?: switchDev?.name

    /** What the board file says about a chip; empty when it says nothing. */
    fun boardPortsOf(device: String? = null): List<BoardPort> =
        chip(chipName(device))?.let { boardPorts[it.name] }.orEmpty()

    /** True when the chip's sockets carry the names printed on the case, not its numbers. */
    fun socketsNamed(device: String? = null): Boolean = boardPortsOf(device).any { !it.cpu }

    /**
     * Sockets on a chip, CPU port excluded — those are the ones a cable goes into.
     *
     * With a board file, exactly the ports it lists, in its order: the chip reports every
     * port it has, and on a two-socket Deco that is seven. Without one, every port the chip
     * counts, because there is nothing better to go on.
     */
    fun switchSockets(device: String? = null): List<Int> {
        val dev = chip(chipName(device)) ?: return emptyList()
        val named = boardPortsOf(device).filterNot { it.cpu || it.num == dev.cpuPort }
        if (named.isNotEmpty()) return named.map { it.num }
        val count = if (dev.ports > 0) dev.ports else 6
        return (0 until count).filter { it != dev.cpuPort }
    }

    /** The label on the case for a chip port — `LAN 1` — or `P3` when the board is silent. */
    fun socketLabel(port: Int, device: String? = null): String =
        boardPortsOf(device).firstOrNull { it.num == port }?.label ?: "P$port"

    /** [socketLabel] as prose wants it: `LAN 1`, or `port 3` — `Port 3` at the head of a sentence. */
    fun socketName(port: Int, device: String? = null, capital: Boolean = false): UiText =
        boardPortsOf(device).firstOrNull { it.num == port }?.takeIf { it.cpu || it.role != null }?.label?.let { UiText.verbatim(it) }
            ?: UiText.res(if (capital) R.string.lan_port_n_capital else R.string.lan_port_n, port)

    /** `CPU (eth0)` when the board names the netdev, else `CPU`. */
    fun cpuLabel(device: String? = null): String =
        boardPortsOf(device).firstOrNull { it.cpu }?.label ?: "CPU"

    /**
     * The chip to name in a sentence when there is more than one, else null. Each message has a
     * plain sentence and an `_on` one that names the chip — never a fragment glued in.
     */
    private fun onChip(device: String): String? = if (swDevs.size > 1) device else null

    /** One sentence, or its `_on` twin with the chip's name last: `args…, device`. */
    private fun chipText(plain: Int, on: Int, device: String?, vararg args: Any): UiText =
        if (device == null) UiText.res(plain, *args) else UiText.res(on, *args, device)

    /**
     * The VLAN the LAN rides on a swconfig board.
     *
     * Not `network.lan.device` — that is `br-lan`. The VLAN is named by the bridge's member,
     * `eth0.1`, so the search goes through the bridge's port list as well as the interface's
     * own device and the legacy `ifname`.
     */
    val lanSwVlan: Int?
        get() = Parsers.lanSwitchVlan(networkUci, section)

    /** The `config switch` section for a chip, by name; the first one when none names it. */
    private fun switchSection(device: String?): String? {
        val sections = networkUci.entries
            .filter { it.value == "switch" && it.key.count { c -> c == '.' } == 1 }
            .map { it.key.substringAfter('.') }
        return sections.firstOrNull { networkUci["network.$it.name"] == device } ?: sections.firstOrNull()
    }

    /** True when the chip is in VLAN mode at all; adding VLANs does nothing while it is off. */
    val vlanModeOn: Boolean get() = vlanModeOn(null)

    fun vlanModeOn(device: String?): Boolean {
        val switchSection = switchSection(chipName(device)) ?: return true
        val value = value(
            "network.$switchSection.enable_vlan",
            networkUci["network.$switchSection.enable_vlan"].orEmpty(),
        )
        // Absent means the driver default, which is on for every board that ships VLANs.
        return value != "0"
    }

    fun swVlanRows(): List<SwVlanRow> {
        val saved = swVlans.map { vlan ->
            val path = "network.${vlan.section}"
            SwVlanRow(
                key = path,
                section = vlan.section,
                draftId = null,
                device = vlan.device,
                vlan = vlan.vlan,
                ports = Parsers.swPorts(value("$path.ports", vlan.ports)),
                isNew = false,
                changed = "$path.ports" in staged,
                deleting = path in deletions,
            )
        }
        val drafts = swVlanDrafts.map { draft ->
            SwVlanRow(
                key = "swdraft:${draft.id}",
                section = null,
                draftId = draft.id,
                device = draft.device,
                vlan = draft.vlan,
                ports = draft.ports,
                isNew = true,
                changed = true,
                deleting = false,
            )
        }
        return (saved + drafts).sortedBy { it.vlan }
    }

    fun swStateOf(row: SwVlanRow, port: Int): PortState {
        val entry = row.ports.firstOrNull { it.port == port } ?: return PortState.Off
        return if (entry.tagged) PortState.Tagged else PortState.Untagged
    }

    /** Off → untagged → tagged → off, the same cycle the DSA matrix uses. */
    fun cycleSwPort(row: SwVlanRow, port: Int) {
        val next = when (swStateOf(row, port)) {
            PortState.Off -> PortState.Untagged
            PortState.Untagged -> PortState.Tagged
            PortState.Tagged -> PortState.Off
        }
        setSwPort(row, port, next)
    }

    fun setSwPort(row: SwVlanRow, port: Int, state: PortState) {
        val without = row.ports.filterNot { it.port == port }
        val updated = when (state) {
            PortState.Off -> without
            PortState.Untagged -> without + SwPort(port, tagged = false)
            PortState.Tagged -> without + SwPort(port, tagged = true)
        }.sortedBy { it.port }
        if (row.draftId != null) {
            val index = swVlanDrafts.indexOfFirst { it.id == row.draftId }
            if (index >= 0) swVlanDrafts[index] = swVlanDrafts[index].copy(ports = updated)
        } else if (row.section != null) {
            val savedPorts = swVlans.firstOrNull { it.section == row.section }?.ports.orEmpty()
            stageNormalised(
                "network.${row.section}.ports",
                savedPorts,
                Parsers.swPortsValue(updated),
            ) { Parsers.swPortsValue(Parsers.swPorts(it)) }
        }
    }

    /**
     * Stages a new swconfig VLAN with the CPU port already tagged in it.
     *
     * Without the CPU port the router cannot see the VLAN at all, so the app puts it there
     * rather than leaving the user to discover that by locking a socket into a VLAN nothing
     * can reach.
     */
    fun addSwVlan(vlan: Int, device: String? = null): SwVlanDraft {
        val name = device ?: switchDev?.name ?: swVlans.firstOrNull()?.device ?: "switch0"
        val cpu = chip(name)?.cpuPort
        // A VLAN added while the chip is not in VLAN mode does nothing at all. Turning the
        // mode on is staged alongside, so it shows in the diff rather than happening quietly
        // or being left as a puzzle.
        if (!vlanModeOn(name)) {
            switchSection(name)?.let { switchSection ->
                stage(
                    "network.$switchSection.enable_vlan",
                    networkUci["network.$switchSection.enable_vlan"].orEmpty(),
                    "1",
                )
            }
        }
        val draft = SwVlanDraft(
            id = nextDraftId++,
            device = name,
            vlan = vlan,
            ports = if (cpu != null) listOf(SwPort(cpu, tagged = true)) else emptyList(),
        )
        swVlanDrafts.add(draft)
        return draft
    }

    fun removeSwVlanDraft(id: Int) = swVlanDrafts.removeAll { it.id == id }

    /** The lowest VLAN id no VLAN on the chip uses yet. */
    fun freeSwVlanId(device: String? = null): Int {
        val name = chipName(device)
        val own = { d: String -> name == null || swDevs.size <= 1 || d == name }
        val taken = (swVlans.filter { own(it.device) }.map { it.vlan } +
            swVlanDrafts.filter { own(it.device) }.map { it.vlan }).toSet()
        return (1..4094).firstOrNull { it !in taken } ?: 4094
    }

    /**
     * Why a swconfig VLAN cannot be deleted from its row: the LAN rides one of them, and
     * removing it takes the netdev the router's own address sits on.
     */
    fun swVlanDeleteBlock(row: SwVlanRow): UiText? = when {
        row.draftId != null -> null
        row.vlan == lanSwVlan ->
            UiText.res(R.string.lan_swvlan_block, row.vlan, net?.device.toString(), lanMember())
        else -> null
    }

    /** `eth0.1` — the bridge member that ties the LAN to its VLAN, for the refusal's wording. */
    private fun lanMember(): UiText {
        val vlan = lanSwVlan ?: return UiText.res(R.string.lan_the_lan_bridge)
        return UiText.verbatim("${lanMemberBase()}.$vlan")
    }

    /** The netdev the chip's VLANs hang off: `eth0` on a `switch0` board. */
    private fun lanMemberBase(): String =
        swVlans.firstOrNull()?.device?.let { if (it.startsWith("switch")) "eth0" else it } ?: "eth0"

    /** Whether a socket is up right now — the only way to tell which number is which case hole. */
    fun socketUp(port: Int, device: String? = null): Boolean = chip(chipName(device))?.links?.get(port)?.up == true

    fun socketSpeed(port: Int, device: String? = null): Int? = chip(chipName(device))?.links?.get(port)?.speedMbps

    /** Devices seen on a VLAN's netdev, for the row's "N clients". */
    fun clientsOn(netdev: String): Int =
        neighbours.count { it.dev == netdev && it.mac.isNotEmpty() && IpMath.valid(it.ip) }

    // -----------------------------------------------------------------------
    // What applying would run
    // -----------------------------------------------------------------------

    /** uci packages the staged work touches, in commit order. */
    fun packages(): List<String> {
        val paths = staged.keys + stagedLists.keys + deletions +
            (if (resvDrafts.isNotEmpty()) setOf("dhcp.x") else emptySet()) +
            (if (vlanDrafts.isNotEmpty() || swVlanDrafts.isNotEmpty()) setOf("network.x") else emptySet())
        return listOf("network", "dhcp").filter { pkg -> paths.any { it.startsWith("$pkg.") } }
    }

    /**
     * The address writes, as (path, saved, written). They depend on how the router spells its
     * own address: a config carrying `ipaddr '192.168.1.1/24'` has no `netmask` option, and
     * writing the two separately would leave the prefix behind on the old value — so both
     * edits collapse into one CIDR write.
     */
    private fun addressWrites(): List<Triple<String, String, String>> {
        if (ipPath !in staged && maskPath !in staged) return emptyList()
        if (cidrStyle) return listOf(Triple(ipPath, "${net?.ipaddr}/${net?.cidrPrefix}", "$routerIp/$prefix"))
        return listOfNotNull(
            staged[ipPath]?.let { Triple(ipPath, it.first, it.second) },
            staged[maskPath]?.let { Triple(maskPath, it.first, it.second) },
        )
    }

    /** False for a path inside a section the batch deletes: an edit there goes with it. */
    private fun survives(path: String): Boolean = deletions.none { path.startsWith("$it.") }

    /** Staged options that reach the batch, bar the address, which [addressWrites] spells. */
    private fun liveEdits(): List<Map.Entry<String, Pair<String, String>>> = staged.entries
        .filter { survives(it.key) && it.key != ipPath && it.key != maskPath }
        .sortedBy { it.key }

    /** Staged lists that reach the batch. */
    private fun liveLists(): List<Map.Entry<String, Pair<List<String>, List<String>>>> = stagedLists.entries
        .filter { survives(it.key) }
        .sortedBy { it.key }

    /**
     * Sections the batch deletes, in the order uci needs them: anonymous ones highest index
     * first, named ones after ([Commands.uciDeleteOrder]). A LuCI static lease is `@host[i]`
     * and a LuCI VLAN `@bridge-vlan[i]`, so deleting two in text order took the wrong second one.
     */
    private fun removals(): List<String> = Commands.uciDeleteOrder(deletions)

    /** A section the batch creates: its options in the order they are written, then its lists. */
    private data class NewSection(
        val path: String,
        val type: String,
        val options: List<Pair<String, String>>,
        val lists: List<Pair<String, List<String>>> = emptyList(),
    )

    /** New sections, so [ops] and [diffLines] agree by construction. */
    private fun additions(): List<NewSection> =
        resvDrafts.map { NewSection("dhcp.${resvSection(it)}", "host", resvOptions(it)) } +
            vlanDrafts.map { draft ->
                NewSection(
                    "network.${vlanSection(draft)}", "bridge-vlan",
                    listOf("device" to draft.device, "vlan" to draft.vlan.toString()),
                    listOf("ports" to draft.ports.map { it.token() }),
                )
            } +
            swVlanDrafts.map { draft ->
                NewSection(
                    "network.${swVlanSection(draft)}", "switch_vlan",
                    listOf(
                        "device" to draft.device,
                        "vlan" to draft.vlan.toString(),
                        "ports" to Parsers.swPortsValue(draft.ports),
                    ),
                )
            }

    fun ops(): List<String> {
        val address = addressWrites().map { (path, _, value) -> "set $path='${Commands.escapeValue(value)}'" }
        val scalars = liveEdits().map { (path, change) ->
            // An emptied option is written as its removal, which is what uci makes of
            // `set …=''` anyway — the batch just says so.
            if (change.second.isEmpty()) "delete $path"
            else "set $path='${Commands.escapeValue(change.second)}'"
        }
        val listEdits = liveLists().flatMap { (path, change) -> Commands.listOps(path, change.second) }
        val adds = additions().flatMap { (path, type, options, lists) ->
            listOf("set $path=$type") +
                options.map { (option, value) -> "set $path.$option='${Commands.escapeValue(value)}'" } +
                // A brand new list has nothing to delete first.
                lists.flatMap { (option, values) ->
                    values.map { "add_list $path.$option='${Commands.escapeValue(it)}'" }
                }
        }
        // Edits and lists first, while every `@type[i]` still names the section it was read as:
        // a delete renumbers every later section of its type.
        return address + scalars + listEdits + removals().map { "delete $it" } + adds
    }

    private fun swVlanSection(draft: SwVlanDraft): String =
        WifiStore.free("swvlan${draft.vlan}", swVlans.map { it.section }.toSet())

    private fun resvOptions(draft: ResvDraft): List<Pair<String, String>> = buildList {
        if (draft.name.isNotEmpty()) add("name" to draft.name)
        add("mac" to draft.mac)
        add("ip" to draft.ip)
    }

    /**
     * `- old` / `+ new` for the review sheet: the same changes as [ops], section for section,
     * in the same order.
     */
    fun diffLines(): List<Pair<String, Boolean>> = buildList {
        addressWrites().forEach { (path, saved, value) ->
            add("- $path='$saved'" to false)
            add("+ $path='$value'" to true)
        }
        liveEdits().forEach { (path, change) ->
            add("- $path='${change.first}'" to false)
            if (change.second.isNotEmpty()) add("+ $path='${change.second}'" to true)
        }
        liveLists().forEach { (path, change) ->
            change.first.forEach { add("- $path='$it'" to false) }
            change.second.forEach { add("+ $path='$it'" to true) }
        }
        removals().forEach { add("- $it" to false) }
        additions().forEach { (path, type, options, lists) ->
            add("+ $path=$type" to true)
            options.forEach { (option, value) -> add("+ $path.$option='$value'" to true) }
            lists.forEach { (option, values) -> values.forEach { add("+ $path.$option='$it'" to true) } }
        }
    }

    fun commitLine(): String {
        val packages = packages().ifEmpty { listOf("network") }
        return "$ " + packages.joinToString(" && ") { "uci commit $it" } + " && " +
            reloadLabel()
    }

    private fun reloadLabel(): String = when {
        movesAddress -> "/etc/init.d/network reload   # this connection ends here"
        packages().contains("network") && packages().contains("dhcp") ->
            "/etc/init.d/network reload && /etc/init.d/dnsmasq restart"
        packages().contains("network") -> "/etc/init.d/network reload"
        else -> "/etc/init.d/dnsmasq restart"
    }

    /**
     * A uci section name from the device name — `nas_backup` reads better in
     * /etc/config/dhcp than the `cfg0a91b2` uci would have generated, and it is what the
     * review sheet shows.
     */
    private fun resvSection(draft: ResvDraft): String {
        val taken = reservations.map { it.section }.toSet() +
            resvDrafts.filter { it.id != draft.id }.map { resvSectionBase(it) }
        return WifiStore.free(resvSectionBase(draft), taken)
    }

    private fun resvSectionBase(draft: ResvDraft): String {
        val slug = draft.name.lowercase()
            .map { if (it.isLetterOrDigit() && it.code < 128) it else '_' }
            .joinToString("")
            .trim('_')
            .replace(Regex("_+"), "_")
            .take(24)
        return slug.ifEmpty { "host_" + draft.mac.filter { it.isLetterOrDigit() }.takeLast(6) }
    }

    private fun vlanSection(draft: VlanDraft): String {
        val taken = vlans.map { it.section }.toSet()
        return WifiStore.free("vlan${draft.vlan}", taken)
    }

    // -----------------------------------------------------------------------
    // Refusals and warnings
    // -----------------------------------------------------------------------

    /** Changes the router would reject, or that would leave nothing able to fix them. */
    fun problems(): List<UiText> = buildList {
        addAll(subnetProblems())
        addAll(dhcpProblems())
        addAll(reservationProblems())
        addAll(vlanProblems())
        addAll(swVlanProblems())
    }

    private fun subnetProblems(): List<UiText> = buildList {
        val ip = routerIp
        if (ip.isEmpty()) return@buildList
        val parsed = IpMath.parse(ip)
        if (parsed == null) {
            add(UiText.res(R.string.lan_problem_ip, ip))
            return@buildList
        }
        val mask = netmask
        val bits = IpMath.prefixOf(mask)
        if (bits == null) {
            add(UiText.res(R.string.lan_problem_netmask, mask))
            return@buildList
        }
        if (bits > 30) {
            add(UiText.res(R.string.lan_problem_prefix, bits))
            return@buildList
        }
        val network = IpMath.networkOf(parsed, bits)
        if (parsed == network) add(UiText.res(R.string.lan_problem_network_address, ip))
        if (parsed == IpMath.broadcastOf(parsed, bits)) {
            add(UiText.res(R.string.lan_problem_broadcast_address, ip))
        }
        // A LAN with a gateway is a mesh node's, or an access point's behind another router:
        // the gateway is its only way out, and this app's way in. Its subnet is that router's.
        val gateway = net?.gateway.orEmpty()
        val gw = IpMath.parse(gateway)
        if (movesSubnet && gw != null && IpMath.networkOf(gw, bits) != network) {
            add(UiText.res(R.string.lan_problem_behind_gateway, gateway, ip, bits))
        }
        dns.filterNot { IpMath.valid(it) }.forEach { add(UiText.res(R.string.lan_problem_dns, it)) }
    }

    private fun dhcpProblems(): List<UiText> = buildList {
        if (!dhcpOn) return@buildList
        val network = networkAddress ?: return@buildList
        if (poolStart <= 0) add(UiText.res(R.string.lan_problem_pool_start))
        if (poolLimit <= 0) add(UiText.plural(R.plurals.lan_problem_pool_empty, poolLimit))
        if (poolStart <= 0 || poolLimit <= 0) return@buildList
        val range = IpMath.poolRange(network, prefix, poolStart, poolLimit)
        if (range == null) {
            add(UiText.res(R.string.lan_problem_pool_past_end, IpMath.format(network), prefix))
            return@buildList
        }
        val wanted = network + poolStart + poolLimit - 1
        if (wanted > IpMath.broadcastOf(network, prefix) - 1) {
            add(
                UiText.plural(
                    R.plurals.lan_problem_pool_overrun, poolLimit,
                    poolLimit, poolStart, IpMath.format(IpMath.broadcastOf(network, prefix)),
                    IpMath.usableHosts(prefix).toString(),
                )
            )
        }
        IpMath.parse(routerIp)?.let { router ->
            if (router in range) {
                add(UiText.res(R.string.lan_problem_pool_router, IpMath.format(router)))
            }
        }
        if (Parsers.leaseSeconds(leaseTime) == null) {
            add(UiText.res(R.string.lan_problem_lease_time, leaseTime))
        }
    }

    private fun reservationProblems(): List<UiText> = buildList {
        val network = networkAddress
        val rows = reservationRows().filterNot { it.deleting }
        val seenIp = mutableMapOf<String, UiText>()
        val seenMac = mutableMapOf<String, UiText>()
        rows.forEach { row ->
            val label = row.name.ifBlank { row.mac }.ifBlank { null }?.let { UiText.verbatim(it) }
                ?: UiText.res(R.string.lan_resv_unnamed)
            if (!validMac(row.mac)) {
                add(UiText.res(R.string.lan_problem_resv_mac, label))
            }
            val ip = IpMath.parse(row.ip)
            if (ip == null) {
                add(UiText.res(R.string.lan_problem_resv_ip, label))
            } else {
                if (network != null && IpMath.networkOf(ip, prefix) != network) {
                    add(UiText.res(R.string.lan_problem_resv_outside, label, row.ip, IpMath.format(network), prefix))
                }
                if (row.ip == routerIp) add(UiText.res(R.string.lan_problem_resv_router, label))
                seenIp.put(row.ip, label)?.let { add(UiText.res(R.string.lan_problem_resv_same_ip, it, label, row.ip)) }
            }
            if (validMac(row.mac)) {
                seenMac.put(row.mac, label)?.let { add(UiText.res(R.string.lan_problem_resv_same_mac, it, label, row.mac)) }
            }
        }
    }

    /**
     * What a swconfig port map has to satisfy before it can be applied.
     *
     * These are the mistakes that take a board off the network with nothing left to fix it
     * from, which is why the matrix was read-only until now.
     */
    private fun swVlanProblems(): List<UiText> = buildList {
        val all = swVlanRows().filterNot { it.deleting }
        if (all.isEmpty()) return@buildList
        // Every check is a fact about ONE chip: its CPU port, its port numbers, its VLAN
        // mode. Across chips the same number is two different ports, and port 0 untagged in
        // VLAN 1 on both is not port 0 untagged in two VLANs.
        // Chips with rows, and chips whose every row this change deletes — those still have
        // the LAN check to answer.
        val devices = (all.map { it.device } + swVlans.map { it.device }).distinct()
        devices.forEach { device ->
            val rows = all.filter { it.device == device }
            val dev = chip(device)
            val cpu = dev?.cpuPort
            val where = onChip(device)
            rows.forEach { row ->
                if (row.vlan !in 1..4094) {
                    add(chipText(R.string.lan_problem_vlan_range, R.string.lan_problem_vlan_range_on, where, row.vlan))
                }
                if (row.ports.isEmpty()) {
                    add(chipText(R.string.lan_problem_vlan_no_ports, R.string.lan_problem_vlan_no_ports_on, where, row.vlan))
                }
                // The CPU port is the wire to the router itself. A VLAN without it exists
                // only between the sockets; the router cannot see it, so nothing can route
                // or serve DHCP on it.
                if (cpu != null && rows.size > 1 && row.ports.none { it.port == cpu }) {
                    add(chipText(R.string.lan_problem_vlan_no_cpu, R.string.lan_problem_vlan_no_cpu_on, where, row.vlan, cpu))
                }
                if (cpu != null && rows.size > 1 && row.ports.any { it.port == cpu && !it.tagged }) {
                    add(chipText(R.string.lan_problem_cpu_untagged, R.string.lan_problem_cpu_untagged_on, where, cpu))
                }
            }
            // A socket can only be untagged in one VLAN: that is what its ingress VLAN is.
            rows.flatMap { row -> row.ports.filterNot { it.tagged }.map { it.port to row.vlan } }
                .groupBy({ it.first }, { it.second })
                .filter { it.value.size > 1 }
                .forEach { (port, vlans) ->
                    val list = andList(vlans.map { UiText.verbatim(it.toString()) })
                    add(chipText(R.string.lan_problem_port_untagged_twice, R.string.lan_problem_port_untagged_twice_on, where, port, list))
                }
            lanSwVlan?.let { lanVlan ->
                // Only a chip that carried the LAN's VLAN can lose it. On a two-chip board
                // the LAN usually runs through both — the second chip's sockets reach the
                // first through its CPU port — but a chip that never had the VLAN is not
                // losing anything.
                val carried = swVlans.any { it.device == device && it.vlan == lanVlan }
                val lanRow = rows.firstOrNull { it.vlan == lanVlan }
                if (lanRow == null && carried) {
                    add(
                        if (swDevs.size > 1) UiText.res(R.string.lan_problem_lan_vlan_removed_chip, lanVlan, device)
                        else UiText.res(R.string.lan_problem_lan_vlan_removed, lanVlan)
                    )
                } else if (lanRow != null && cpu != null && lanRow.ports.none { it.port == cpu }) {
                    add(chipText(R.string.lan_problem_lan_vlan_no_cpu, R.string.lan_problem_lan_vlan_no_cpu_on, where, lanVlan))
                }
            }
            if (!vlanModeOn(device) && rows.size > 1) {
                add(UiText.res(R.string.lan_problem_vlan_mode_off, dev?.name ?: device))
            }
        }
    }

    /**
     * True when a chip did not say which port is the CPU.
     *
     * Every guard about the CPU port depends on knowing which one it is, so when the chip
     * will not say, the screen says that instead of implying the checks ran.
     */
    val cpuPortUnknown: Boolean get() = swDevs.any { it.cpuPort == null }

    private fun vlanProblems(): List<UiText> = buildList {
        val rows = vlanRows().filterNot { it.deleting }
        rows.groupBy { it.device to it.vlan }
            .filter { it.value.size > 1 }
            .forEach { (key, _) -> add(UiText.res(R.string.lan_problem_vlan_twice, key.first, key.second)) }
        rows.forEach { row ->
            if (row.vlan !in 1..4094) add(UiText.res(R.string.lan_problem_vlan_range, row.vlan))
            if (row.vlan == lanVlan && row.device == lanBridge && row.ports.isEmpty()) {
                add(UiText.res(R.string.lan_problem_lan_vlan_empty, row.vlan, net?.device.toString()))
            }
        }
        deletions.filter { it.startsWith("network.") }.forEach { path ->
            val vlan = vlans.firstOrNull { "network.${it.section}" == path } ?: return@forEach
            if (vlan.vlan == lanVlan && vlan.device == lanBridge) {
                add(UiText.res(R.string.lan_problem_lan_vlan_deleted, vlan.vlan, net?.device.toString()))
            }
        }
    }

    /**
     * What the user has to read before applying. None of these stop an apply — they are the
     * consequences the router will not warn about, said before the fact rather than after.
     */
    fun notes(): List<UiText> = buildList {
        if (movesAddress) {
            val from = net?.ipaddr.orEmpty()
            add(UiText.res(R.string.lan_note_moves, from, routerIp))
            add(UiText.res(R.string.lan_note_reconnect, routerIp))
            // The pinned host key belongs to the saved entry, not to the address, so it
            // follows the router across the move. Keyed by address it did not: a router
            // moved to an address a different router had once answered on met that
            // router's stale pin and the red interception warning.
            add(UiText.res(R.string.lan_note_host_key, routerIp))
        }
        val moves = nodeMoves()
        if (moves.isNotEmpty()) {
            val plan = commaList(
                moves.map { (node, to) ->
                    if (to != null) UiText.verbatim("${node.name} ${node.host} → $to")
                    else UiText.res(R.string.lan_node_plan_nowhere, node.name, node.host)
                },
            )
            add(
                if (movesAddress) {
                    UiText.plural(R.plurals.lan_note_nodes_move, moves.size, moves.size, plan, net?.ipaddr.toString(), routerIp)
                } else {
                    UiText.plural(R.plurals.lan_note_nodes_move_after, moves.size, moves.size, plan, routerIp)
                }
            )
        }
        strandedNodes().takeIf { it.isNotEmpty() }?.let { lost ->
            val names = commaList(lost.map { UiText.verbatim("${it.name} (${it.host})") })
            add(UiText.plural(R.plurals.lan_note_nodes_stranded, lost.size, lost.size, names))
        }
        if (!dhcpOn && pool?.ignore == false) {
            add(UiText.res(R.string.lan_note_dhcp_off))
        }
        poolRange?.let { range ->
            val dropped = leases.mapNotNull { IpMath.parse(it.ip) }.count { it !in range }
            val poolChanged = staged.keys.any { it.endsWith(".start") || it.endsWith(".limit") }
            if (poolChanged && dropped > 0) {
                add(UiText.plural(R.plurals.lan_note_outside_pool, dropped))
            }
        }
        reservationRows().filterNot { it.deleting }.forEach { row ->
            val ip = IpMath.parse(row.ip) ?: return@forEach
            if (row.isNew && poolRange?.contains(ip) == true) {
                add(UiText.res(R.string.lan_note_resv_in_pool, row.name.ifBlank { row.mac }))
            }
        }
        deletions.filter { it.startsWith("dhcp.") }.forEach { path ->
            val resv = reservations.firstOrNull { "dhcp.${it.section}" == path } ?: return@forEach
            add(UiText.res(R.string.lan_note_resv_deleted, resv.name.ifBlank { resv.mac }, resv.ip))
        }
        // Which chips this change touches; each gets its own word, since the sockets and
        // their links are the chip's.
        val touchedChips = (swVlans.filter { "network.${it.section}.ports" in staged }.map { it.device } +
            swVlanDrafts.map { it.device }).distinct()
        touchedChips.forEach { device ->
            val where = onChip(device)
            val up = switchSockets(device).filter { socketUp(it, device) }
            // The board file maps the chip's numbers to the case, so the names there are the
            // ones printed beside the holes; without it the note says how to tell them apart.
            val named = socketsNamed(device)
            add(
                if (up.isEmpty()) {
                    when {
                        named -> chipText(R.string.lan_note_links_none, R.string.lan_note_links_none_on, where)
                        else -> chipText(R.string.lan_note_chip_links_none, R.string.lan_note_chip_links_none_on, where)
                    }
                } else {
                    val sockets = andList(up.map { socketName(it, device) })
                    val id = when {
                        named && where == null -> R.plurals.lan_note_links
                        named -> R.plurals.lan_note_links_on
                        where == null -> R.plurals.lan_note_chip_links
                        else -> R.plurals.lan_note_chip_links_on
                    }
                    if (where == null) UiText.plural(id, up.size, up.size, sockets)
                    else UiText.plural(id, up.size, up.size, sockets, where)
                }
            )
            // Only ports this change strands. A board can have ports that were never in any
            // VLAN — port 6 on the Atheros AR8337 in the reference router is up and in none —
            // and warning about those every time would bury the one that matters.
            val wasMember = { port: Int ->
                swVlans.any { vlan -> vlan.device == device && Parsers.swPorts(vlan.ports).any { it.port == port } }
            }
            val orphaned = switchSockets(device).filter { port ->
                wasMember(port) &&
                    swVlanRows().filterNot { it.deleting || it.device != device }
                        .none { row -> row.ports.any { it.port == port } }
            }
            if (orphaned.isNotEmpty()) {
                val sockets = commaList(orphaned.mapIndexed { i, port -> socketName(port, device, capital = i == 0) })
                add(chipText(R.string.lan_note_orphaned, R.string.lan_note_orphaned_on, where, sockets))
            }
            val dev = chip(device)
            if (dev != null && dev.cpuPort == null) {
                add(UiText.res(R.string.lan_note_cpu_unknown, dev.name))
            }
        }
        if (swVlanDrafts.isNotEmpty()) {
            // The reason someone splits a swconfig VLAN in the first place.
            val vlan = swVlanDrafts.first().vlan
            val netdev = if (lanSwVlan == null) UiText.res(R.string.lan_the_lan_bridge_vlan, vlan)
            else UiText.verbatim("${lanMemberBase()}.$vlan")
            add(UiText.res(R.string.lan_note_new_swvlan, netdev))
        }
        if (stagedLists.keys.any { it.startsWith("network.") && it.endsWith(".ports") } ||
            vlanDrafts.isNotEmpty()
        ) {
            add(UiText.res(R.string.lan_note_port_changes))
        }
        if (stagedLists.containsKey(dnsPath)) {
            add(UiText.res(R.string.lan_note_dns))
        }
    }

    // -----------------------------------------------------------------------
    // Applying
    // -----------------------------------------------------------------------

    /**
     * [leaveBehind] moves the subnet even though some of [unreachableNodes] could not be told;
     * without it, one node the app cannot reach keeps the subnet where it is.
     */
    suspend fun apply(leaveBehind: Boolean = false): Boolean {
        if (pendingCount == 0 || applying) return true
        problems().firstOrNull()?.let { error = it; return false }
        applying = true
        error = null
        val packages = packages()
        val moves = movesAddress
        try {
            beforeApply?.invoke()
        } catch (e: SshException) {
            error = UiText.res(R.string.lan_error_snapshot, e.uiText())
            applying = false
            return false
        }
        val target = routerIp
        val script = Commands.uciBatch(
            ops(),
            packages,
            Commands.lanReload(
                network = "network" in packages,
                dhcp = "dhcp" in packages,
                movesAddress = moves,
            ),
        )
        // The nodes first: once this router has moved they sit on a subnet nothing can reach.
        val following = if (movesSubnet && nodes.isNotEmpty()) {
            armNodes(leaveBehind) ?: run { applying = false; return false }
        } else emptyList()
        val diff = JournalTitles.diff(diffLines())
        // The title is the journal's own wording (JournalTitles); the screen and subject are ours.
        val journal = session.journal?.let { j ->
            j.begin(
                JournalArea.Network, UiText.res(R.string.lan_journal_screen),
                JournalTitles.of(UiText.res(R.string.lan_journal_subject), diff), diff,
                listOf(commitLine().removePrefix("$ ")),
            )
        }?.closeOnCancel()
        return try {
            session.exec(script, timeoutMs = 60_000).requireOk("uci batch")
            settleNodes(following)
            if (moves) {
                // The reload is detached, so a 0 here only means the batch committed. The
                // link goes down a second later either way.
                movedTo = target
            } else {
                revert()
                load()
            }
            journal?.kept(
                readBack = if (moves) UiText.res(R.string.lan_journal_moves, target) else UiText.res(R.string.lan_journal_reread),
                rollback = UiText.res(R.string.common_rollback_none),
            )
            afterApply?.invoke(true)
            true
        } catch (e: SshException) {
            // Moving the router's own address takes the connection with it. The command
            // reached the router; only the reply could not come back.
            if (moves && (e is SshException.Disconnected || e is SshException.Timeout)) {
                settleNodes(following)
                movedTo = target
                journal?.kept(
                    readBack = UiText.res(R.string.lan_journal_dropped, target),
                    rollback = UiText.res(R.string.common_rollback_none),
                    exitCode = null,
                )
                afterApply?.invoke(true)
                true
            } else {
                cancelNodes(following)
                error = e.uiText()
                journal?.failed(e.uiText(), exitCode = e.exitCode(), rollback = UiText.res(R.string.common_rollback_none))
                afterApply?.invoke(false)
                false
            }
        } finally {
            applying = false
        }
    }

    /** A node told to follow, where to, and whether it waits for [Commands.FOLLOW_GO] rather than for the old address to go. */
    private data class Following(val node: RouterEntity, val address: String, val needsGo: Boolean)

    /**
     * Tells every node on this LAN where it is going ([Commands.nodeFollow]). Null when one
     * could not be told and [leaveBehind] is off — the others are stood down again, and
     * [unreachableNodes] says who and why.
     */
    private suspend fun armNodes(leaveBehind: Boolean): List<Following>? {
        unreachableNodes.clear()
        followedNodes.clear()
        val oldIp = net?.ipaddr.orEmpty()
        val id = java.lang.Long.toHexString(System.nanoTime())
        val armed = mutableListOf<Following>()
        for ((node, address) in nodeMoves()) {
            if (address == null) {
                unreachableNodes += UiText.res(R.string.lan_node_no_address, node.name)
                continue
            }
            val s = openNode?.invoke(node)
            if (s == null) {
                unreachableNodes += UiText.res(R.string.lan_node_no_credentials, node.name)
                continue
            }
            try {
                val lan = Parsers.lanNet(Parsers.uciShow(s.exec(Commands.NETWORK_CONFIG, timeoutMs = 10_000).requireOk("read node").stdout))
                // What the node points at now — this router, unless someone pointed it elsewhere.
                val gateway = lan?.gateway?.takeIf { IpMath.valid(it) } ?: oldIp
                val gone = gateway.takeIf { it != routerIp && IpMath.valid(it) }
                val ops = MeshOps.followOps(lan, address, prefix, routerIp, gateway)
                val out = s.exec(Commands.nodeFollow(ops, gone, routerIp, id), timeoutMs = 15_000).requireOk("arm node").stdout
                if (out.contains("armed")) armed += Following(node, address, needsGo = gone == null)
                else unreachableNodes += UiText.res(R.string.lan_node_not_taken, node.name)
            } catch (e: SshException) {
                unreachableNodes += if (e.message == null) UiText.res(R.string.lan_node_no_answer, node.name)
                else UiText.res(R.string.lan_node_error, node.name, e.uiText())
            } finally {
                runCatching { s.disconnect() }
            }
        }
        if (unreachableNodes.isEmpty() || leaveBehind) return armed
        cancelNodes(armed)
        error = UiText.res(R.string.lan_error_nothing_moved, join(unreachableNodes.toList(), R.string.common_list_semicolon))
        return null
    }

    /** After this router applied: the nodes waiting for word get it, and every saved row follows its node. */
    private suspend fun settleNodes(following: List<Following>) {
        following.forEach { f ->
            if (f.needsGo) {
                val s = openNode?.invoke(f.node) ?: return@forEach
                val went = try {
                    s.exec(Commands.FOLLOW_GO, timeoutMs = 10_000).stdout.contains("go")
                } catch (e: SshException) {
                    false
                } finally {
                    runCatching { s.disconnect() }
                }
                // Not told: its watcher gives up and it stays where its row says it is.
                if (!went) return@forEach
            }
            followedNodes += f.node.name to f.address
            if (f.address != f.node.host) runCatching { nodeMoved?.invoke(f.node, f.address) }
        }
    }

    /** This router did not move after all: the nodes stand down before they go anywhere. */
    private suspend fun cancelNodes(following: List<Following>) {
        following.forEach { f ->
            val s = openNode?.invoke(f.node) ?: return@forEach
            runCatching { s.exec(Commands.FOLLOW_CANCEL, timeoutMs = 10_000) }
            runCatching { s.disconnect() }
        }
    }

    companion object {
        private val MAC = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")

        fun validMac(mac: String): Boolean = MAC.matches(mac.trim().lowercase())

        /** Sorts addresses numerically — string order puts .100 before .2. */
        fun sortKey(ip: String): Long = IpMath.parse(ip) ?: Long.MAX_VALUE

        /** dnsmasq's own vocabulary for the lease-time chips. */
        val LEASE_CHOICES = listOf("1h", "12h", "24h", "7d", "infinite")

        /** "11 h left", or "expired" — what a lease row shows next to the name. */
        fun leaseLeft(expiry: Long, nowS: Long): UiText {
            if (expiry == 0L) return UiText.res(R.string.lan_lease_none)
            val left = expiry - nowS
            return when {
                left <= 0 -> UiText.res(R.string.lan_lease_expired)
                left < 3600 -> UiText.plural(R.plurals.lan_lease_minutes_left, (left / 60).toInt())
                left < 86400 -> UiText.plural(R.plurals.lan_lease_hours_left, (left / 3600).toInt())
                else -> UiText.plural(R.plurals.lan_lease_days_left, (left / 86400).toInt())
            }
        }

        /** Parts of a sentence joined by a two-slot resource, left to right: `a, b, c`. */
        fun join(parts: List<UiText>, @StringRes pair: Int): UiText =
            parts.reduceOrNull { acc, next -> UiText.res(pair, acc, next) } ?: UiText.verbatim("")

        /** `LAN 1, LAN 2` — names in a sentence, one after another. */
        fun commaList(parts: List<UiText>): UiText = join(parts, R.string.common_list_comma)

        /** `LAN 1 and LAN 2`, `VLAN 1 and 2`: every part joined by "and", as the original wording has it. */
        fun andList(parts: List<UiText>): UiText = join(parts, R.string.common_list_and)
    }
}

/** One device on the LAN as the leases tab lists it. */
data class LanClient(
    val mac: String,
    val ip: String,
    val name: String,
    /** Unix seconds the lease runs out; 0 for a device that never took one. */
    val expiry: Long,
    val reservedIp: String? = null,
) {
    val reserved: Boolean get() = reservedIp != null
}

/** One row of the reservations list: saved, edited, staged for deletion, or brand new. */
data class ResvRow(
    val key: String,
    val section: String?,
    val draftId: Int?,
    val name: String,
    val mac: String,
    val ip: String,
    val isNew: Boolean,
    val changed: Boolean,
    val deleting: Boolean,
)

/** A swconfig VLAN staged onto the chip. */
data class SwVlanDraft(
    val id: Int,
    val device: String,
    val vlan: Int,
    val ports: List<SwPort>,
)

/** One row of the swconfig VLAN matrix. */
data class SwVlanRow(
    val key: String,
    val section: String?,
    val draftId: Int?,
    val device: String,
    val vlan: Int,
    val ports: List<SwPort>,
    val isNew: Boolean,
    val changed: Boolean,
    val deleting: Boolean,
)

/** One row of the VLAN matrix. */
data class VlanRow(
    val key: String,
    val section: String?,
    val draftId: Int?,
    val device: String,
    val vlan: Int,
    val ports: List<VlanPort>,
    val isNew: Boolean,
    val changed: Boolean,
    val deleting: Boolean,
) {
    val netdev: String get() = "$device.$vlan"
}
