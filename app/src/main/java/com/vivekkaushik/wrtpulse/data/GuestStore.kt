package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.IpMath
import com.vivekkaushik.wrtpulse.ops.MeshOps
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.WifiQr
import com.vivekkaushik.wrtpulse.ops.WifiRadio
import com.vivekkaushik.wrtpulse.ops.WifiShare
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.exitCode
import com.vivekkaushik.wrtpulse.text.uiText

/** A guest network the router already has — enough to show it, toggle it, or take it down. */
data class GuestNetwork(
    val ssid: String,
    val key: String,
    val open: Boolean,
    /** True when at least one of its APs is on the air. */
    val enabled: Boolean,
    val bands: List<String>,
    /** The wifi-iface sections that broadcast it. */
    val apSections: List<String>,
    /** The uci network interface it is bridged to. */
    val network: String,
    /** The firewall zone section, when one names it. */
    val zoneSection: String?,
    val zoneName: String?,
    val address: String?,
    /**
     * Every AP on the zone's networks, as uci has them. A zone made in LuCI can hold more than
     * one network (another name or password on another band).
     */
    val aps: List<WifiNetwork> = emptyList(),
) {
    /** The first AP: the network the sheet shows. Its encryption, hidden flag and key are what a QR code carries. */
    val ap: WifiNetwork? get() = aps.firstOrNull()
}

/** A mesh node's copy of the primary's guest or IoT SSID — read-only from here. */
data class MirroredNetwork(
    val ssid: String,
    val open: Boolean,
    val enabled: Boolean,
    /** The radios that broadcast it — only the bands this node has. */
    val bands: List<String>,
)

/**
 * One kind of walled-off Wi-Fi the dashboard can put up in a tap: the names it is written
 * under and the traffic it lets through. Guest and IoT are the same recipe — an SSID on its
 * own bridge, subnet, DHCP pool and firewall zone — with one difference in the firewall
 * that is the whole point of each: guests are kept out of the LAN in both directions, while
 * the LAN is let INTO the IoT zone, so a phone on the LAN can still drive the bulbs while
 * the bulbs cannot see the phone.
 */
data class NetworkKind(
    /** Every sentence that names the kind, whole (#18): "guest network" is never glued into one. */
    val words: Words,
    /** The interface / network name. */
    val net: String,
    /** The bridge device section. */
    val dev: String,
    /** The L2 device — short, since ifnames cap at 15 characters. */
    val bridge: String,
    /** The firewall zone section. */
    val zone: String,
    /** The zone name forwardings and rules reference. */
    val zoneName: String,
    /** wifi-iface section base. */
    val ap: String,
    /** "Guest" — what follows the hostname in the suggested SSID. */
    val ssidSuffix: String,
    /** Whether the LAN may open connections into this zone. */
    val lanReaches: Boolean,
    /** Whether client isolation starts on. */
    val isolateDefault: Boolean,
    /** The DHCP lease time: short for passers-by, long for devices that never leave. */
    val leaseTime: String,
    /** The band to default to when the router has it — "2.4G" for IoT, which mostly cannot do 5 GHz. */
    val preferBand: String? = null,
) {
    companion object {
        val GUEST = NetworkKind(
            words = Words(
                label = R.string.guest_label,
                name = R.string.guest_name,
                journalScreen = R.string.guest_journal_screen,
                errorLoad = R.string.guest_error_load,
                up = R.string.guest_done_up,
                removed = R.string.guest_done_removed,
                switchedOn = R.string.guest_done_on,
                switchedOff = R.string.guest_done_off,
                titleCreate = R.string.guest_title_create,
                titleRemove = R.string.guest_title_remove,
                titleOn = R.string.guest_title_on,
                titleOff = R.string.guest_title_off,
                create = R.string.guest_action_create,
                remove = R.string.guest_action_remove,
                removeNote = R.string.guest_remove_note,
                mirrored = R.string.guest_mirrored,
                mirroredUnnamed = R.string.guest_mirrored_unnamed,
                none = R.string.guest_node_none,
                noneUnnamed = R.string.guest_node_none_unnamed,
            ),
            net = "wrtpulse_guest", dev = "wrtpulse_guest_dev", bridge = "br-guest",
            zone = "wrtpulse_guest", zoneName = "guest", ap = "wrtpulse_guest",
            ssidSuffix = "Guest", lanReaches = false, isolateDefault = true, leaseTime = "1h",
        )
        val IOT = NetworkKind(
            words = Words(
                label = R.string.iot_label,
                name = R.string.iot_name,
                journalScreen = R.string.iot_journal_screen,
                errorLoad = R.string.iot_error_load,
                up = R.string.iot_done_up,
                removed = R.string.iot_done_removed,
                switchedOn = R.string.iot_done_on,
                switchedOff = R.string.iot_done_off,
                titleCreate = R.string.iot_title_create,
                titleRemove = R.string.iot_title_remove,
                titleOn = R.string.iot_title_on,
                titleOff = R.string.iot_title_off,
                create = R.string.iot_action_create,
                remove = R.string.iot_action_remove,
                removeNote = R.string.iot_remove_note,
                mirrored = R.string.iot_mirrored,
                mirroredUnnamed = R.string.iot_mirrored_unnamed,
                none = R.string.iot_node_none,
                noneUnnamed = R.string.iot_node_none_unnamed,
            ),
            net = "wrtpulse_iot", dev = "wrtpulse_iot_dev", bridge = "br-iot",
            zone = "wrtpulse_iot", zoneName = "iot", ap = "wrtpulse_iot",
            ssidSuffix = "IoT", lanReaches = true, isolateDefault = false, leaseTime = "12h",
            preferBand = "2.4G",
        )
    }

    /** The kind's sentences, one resource each, so a language can inflect "guest network" in place. */
    data class Words(
        /** "Guest Wi-Fi" — the sheet's title and the dashboard button. */
        @param:StringRes val label: Int,
        /** "Guest network" — a heading when the SSID is blank. */
        @param:StringRes val name: Int,
        @param:StringRes val journalScreen: Int,
        /** "Couldn't read the guest network: %1$s". */
        @param:StringRes val errorLoad: Int,
        @param:StringRes val up: Int,
        @param:StringRes val removed: Int,
        @param:StringRes val switchedOn: Int,
        @param:StringRes val switchedOff: Int,
        @param:StringRes val titleCreate: Int,
        @param:StringRes val titleRemove: Int,
        @param:StringRes val titleOn: Int,
        @param:StringRes val titleOff: Int,
        /** The create button. */
        @param:StringRes val create: Int,
        /** The remove hold-button. */
        @param:StringRes val remove: Int,
        @param:StringRes val removeNote: Int,
        /** On a mesh node: "A copy of %1$s's guest network…", the primary's name. */
        @param:StringRes val mirrored: Int,
        @param:StringRes val mirroredUnnamed: Int,
        /** On a mesh node with no copy yet; %1$s the primary's name. */
        @param:StringRes val none: Int,
        @param:StringRes val noneUnnamed: Int,
    )
}

/** What a new guest network should be, as the sheet collects it. */
data class GuestConfig(
    val ssid: String,
    val key: String,
    val open: Boolean,
    /** The radios to broadcast on — one wifi-iface each. */
    val devices: List<String>,
    /** Guest-to-guest blocked at the AP. On by default; that is the point of a guest net. */
    val isolate: Boolean = true,
    /** The router's own address on the guest subnet, e.g. 192.168.3.1. */
    val routerIp: String,
)

/**
 * The dashboard's Guest Wi-Fi and IoT Wi-Fi actions — one store, told which [kind] it is.
 *
 * A guest network is not one setting — it is an isolated SSID with its own subnet, its own
 * DHCP pool, and a firewall zone that reaches the internet but not the LAN. So the whole
 * thing is built, reviewed and applied as one batch across wireless, network, dhcp and
 * firewall, the same staging model the rest of the app uses. This never touches the lan or
 * wan zones, so it cannot lock the app out: no rollback arming, just a reload.
 */
class GuestStore(private val session: RouterSession, val kind: NetworkKind = NetworkKind.GUEST) {

    var radios by mutableStateOf<List<WifiRadio>>(emptyList()); private set

    /** The guest network the router has, or null when there is none to manage. */
    var existing by mutableStateOf<GuestNetwork?>(null); private set

    /**
     * The copy of the primary's network a mesh node carries, or null. It is not this
     * router's to manage: the SSID, key and firewall live on the primary and a push
     * rewrites the copy, so the sheet only shows it.
     */
    var mirrored by mutableStateOf<MirroredNetwork?>(null); private set

    /** Router addresses already in use, so a new guest subnet does not collide. */
    private var takenAddresses by mutableStateOf<List<String>>(emptyList())

    /** The `network` config as last read — what removal needs to find the trunks built on this network. */
    private var networkUci: Map<String, String> = emptyMap()

    /** The firewall as last read — what removal needs to find the sections that name the zone. */
    private var firewallCfg = Parsers.FirewallConfig()

    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var applying by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set
    var notice by mutableStateOf<UiText?>(null); private set

    /**
     * How many reads have come back without an error. The sheet notes it as its own read
     * starts, so any good read since then, its own or a later one, says the network is current.
     */
    var reads by mutableIntStateOf(0); private set

    suspend fun load() {
        if (loading) return
        loading = true
        try {
            val out = session.exec(
                listOf(
                    "echo ${Commands.SECTION} wireless" to Commands.WIRELESS_CONFIG,
                    "echo ${Commands.SECTION} network" to Commands.NETWORK_CONFIG,
                    "echo ${Commands.SECTION} firewall" to Commands.FIREWALL_CONFIG,
                ).joinToString("; ") { (m, c) -> "$m; $c" },
                timeoutMs = 20_000,
            )
            // A link lost mid-command answers -1 with half the output, which reads as no guest network.
            if (out.exitCode == -1) throw SshException.Disconnected()
            val parts = Parsers.sections(out.stdout)
            val wireless = Parsers.uciShow(parts["wireless"].orEmpty())
            val network = Parsers.uciShow(parts["network"].orEmpty())
            val firewall = Parsers.uciShow(parts["firewall"].orEmpty())
            networkUci = network
            val (r, nets) = Parsers.wireless(wireless)
            radios = r
            takenAddresses = network.entries
                .filter { it.key.endsWith(".ipaddr") }
                .map { it.value.substringBefore('/') }
                .filter { it.isNotBlank() }
            firewallCfg = Parsers.firewallConfig(firewall)
            existing = detect(nets, firewallCfg, kind)
            mirrored = mirrored(nets, kind)
            error = null
            loaded = true
            reads++
        } catch (e: SshException) {
            error = UiText.res(kind.words.errorLoad, e.uiText())
        } finally {
            loading = false
        }
    }

    /**
     * The network as the share sheet shows it: the code for its first AP, on the air and on
     * the bands of that AP's copies. Another network in the zone does not join from the code,
     * so its APs are not counted. Null when there is no network to share.
     */
    fun share(): WifiShare? {
        val net = existing ?: return null
        val ap = net.ap ?: return null
        return WifiShare.of(ap, WifiQr.copies(ap, net.aps), radios)
    }

    /**
     * The router's address on the lowest /24 the latest good read leaves free, `192.168.N.1`:
     * where [create] puts a new network, and the subnet the create sheet says it gets.
     */
    val freeSubnet: String get() = freeGuestSubnet(takenAddresses)

    /** A sensible starting point for the create sheet, computed from what the router has. */
    fun defaults(hostname: String?): GuestConfig = GuestConfig(
        ssid = suggestSsid(hostname, kind),
        key = passphrase(),
        open = false,
        devices = defaultRadios(radios, kind),
        isolate = kind.isolateDefault,
        routerIp = freeSubnet,
    )

    // ---- applying ----

    /**
     * Builds [cfg] on [freeSubnet], not on the subnet [cfg] carries. On a second opening the
     * sheet's form starts from the earlier read, and the read it waits for can find that pick
     * taken since, by the other kind's network made in between.
     */
    suspend fun create(cfg: GuestConfig): Boolean =
        run(
            createOps(cfg.copy(routerIp = freeSubnet), kind), UiText.res(kind.words.up),
            title = UiText.res(kind.words.titleCreate), secrets = listOf(cfg.key),
        )

    suspend fun remove(): Boolean {
        // Read again first: anonymous firewall sections are addressed by index, and an index
        // read when the sheet opened can name a different section by now.
        load()
        if (error != null) return false
        val net = existing ?: return true
        return run(
            removeOps(net, kind, networkUci, firewallCfg), UiText.res(kind.words.removed), reload = removeReload(kind),
            title = UiText.res(kind.words.titleRemove),
        )
    }

    /** Enable/disable without tearing anything down — just the APs' `disabled` flag. */
    suspend fun setEnabled(on: Boolean): Boolean {
        val net = existing ?: return false
        val ops = net.apSections.map { "set wireless.$it.disabled='${if (on) "0" else "1"}'" }
        return run(
            ops, UiText.res(if (on) kind.words.switchedOn else kind.words.switchedOff), listOf("wireless"), "wifi reload",
            title = UiText.res(if (on) kind.words.titleOn else kind.words.titleOff),
        )
    }

    /**
     * The tile's tap (#31): reads, switches, and answers with what the router reads back, or
     * [on] when the reload left the link too far gone to read. Null when it wasn't switched.
     */
    suspend fun switchTo(on: Boolean): Boolean? {
        load()
        if (existing?.enabled == on) return on
        if (!setEnabled(on)) return null
        if (existing?.enabled != on) load()
        return if (error == null) existing?.enabled else on
    }

    private suspend fun run(
        ops: List<String>,
        done: UiText,
        packages: List<String> = listOf("wireless", "network", "dhcp", "firewall"),
        reload: String = RELOAD,
        title: UiText,
        secrets: List<String> = emptyList(),
    ): Boolean {
        if (ops.isEmpty() || applying) return true
        applying = true
        error = null
        notice = null
        val journal = session.journal?.begin(
            JournalArea.Wireless, UiText.res(kind.words.journalScreen), title, JournalTitles.batch(ops),
            listOf(packages.joinToString(" && ") { "uci commit $it" } + " && $reload"), secrets,
        ).closeOnCancel()
        return try {
            session.exec(Commands.uciBatch(ops, packages, reload), timeoutMs = 60_000)
                .requireOk("uci batch")
            load()
            notice = done
            journal?.kept(readBack = done, rollback = UiText.res(R.string.common_rollback_none))
            true
        } catch (e: SshException) {
            // A wifi reload can drop the app's own Wi-Fi for a moment; a lost link right after
            // a committed batch is the reload biting, not a failure to apply.
            if (e is SshException.Disconnected || e is SshException.Timeout || e.exitCode() == -1) {
                val dropped = UiText.res(R.string.common_sentences_2, done, UiText.res(R.string.guest_notice_link_dropped))
                notice = dropped
                journal?.kept(readBack = dropped, rollback = UiText.res(R.string.common_rollback_none), exitCode = null)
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
        // The guest names, kept for the callers and tests that spell them out.
        const val NET = "wrtpulse_guest"          // the interface / network name
        const val DEV = "wrtpulse_guest_dev"      // the bridge device section
        const val BRIDGE = "br-guest"             // the L2 device (short — ifnames cap at 15)
        const val ZONE = "wrtpulse_guest"         // the firewall zone SECTION
        const val ZONE_NAME = "guest"             // the zone NAME forwardings/rules reference
        const val AP = "wrtpulse_guest"           // wifi-iface base

        private const val PREFIX = 24
        val RELOAD =
            "/etc/init.d/network reload >/dev/null 2>&1; " +
                "/etc/init.d/dnsmasq reload >/dev/null 2>&1; " +
                "/etc/init.d/firewall reload >/dev/null 2>&1; wifi reload"

        private val WORDS = listOf(
            "amber", "basalt", "cedar", "delta", "ember", "fjord", "granite", "harbor",
            "indigo", "juniper", "kestrel", "lumen", "meadow", "nimbus", "onyx", "pewter",
            "quarry", "rowan", "slate", "thistle", "umber", "verdant", "willow", "zephyr",
        )

        /** A four-word passphrase, the same shape the Wi-Fi editor offers. */
        fun passphrase(): String {
            val random = java.security.SecureRandom()
            return (1..4).joinToString("-") { WORDS[random.nextInt(WORDS.size)] }
        }

        fun suggestSsid(hostname: String?, kind: NetworkKind = NetworkKind.GUEST): String {
            val base = hostname?.trim()?.takeIf { it.isNotBlank() && !it.equals("OpenWrt", true) } ?: "OpenWrt"
            return "$base-${kind.ssidSuffix}".take(32)
        }

        /**
         * The radios a new network starts on. Every radio, unless the kind prefers a band the
         * router has: most smart-home devices only do 2.4 GHz, and an SSID that is also on
         * 5 GHz leaves some of them trying the band they cannot hear.
         */
        fun defaultRadios(radios: List<WifiRadio>, kind: NetworkKind): List<String> {
            val preferred = kind.preferBand?.let { band -> radios.filter { it.band == band } }.orEmpty()
            return (preferred.ifEmpty { radios }).map { it.section }
        }

        /**
         * The lowest `192.168.N.1` whose /24 nothing else already uses. Guest networks live
         * in 192.168 by convention; a router on 10.x or 172.x simply never collides here.
         */
        fun freeGuestSubnet(taken: List<String>): String {
            val usedThird = taken.mapNotNull { addr ->
                val v = IpMath.parse(addr) ?: return@mapNotNull null
                if ((v ushr 16) == 0xC0A8L) ((v ushr 8) and 0xFF).toInt() else null
            }.toSet()
            // Start at 3: .0 and .1 are the usual LAN, and jumping clear of them reads as
            // deliberately separate rather than "the next subnet along".
            val third = (3..254).firstOrNull { it !in usedThird } ?: 3
            return "192.168.$third.1"
        }

        /** One wifi-iface section per radio: bare base for a single band, suffixed otherwise. */
        fun apSection(device: String, singleBand: Boolean, kind: NetworkKind = NetworkKind.GUEST): String =
            if (singleBand) kind.ap else "${kind.ap}_${device.filter { it.isLetterOrDigit() }}"

        private val ANONYMOUS = Regex("""@(\w+)\[(\d+)]""")

        /**
         * Every firewall section that names [zoneName] as its source or destination:
         * forwardings (the firewall screen's `wrtpulse_zone_lan_guest` among them), rules and
         * port forwards. None can do anything once the zone is gone (fw4 skips a section that
         * refers to a zone it does not have), and LuCI's own zone delete removes the same set.
         *
         * Anonymous `@type[i]` sections come first, highest index first per type. Deleting one
         * renumbers every later section of its type, named or not, so in any other order a
         * batch deletes the wrong section, possibly the lan→wan forwarding.
         */
        fun zoneReferences(firewall: Parsers.FirewallConfig, zoneName: String): List<String> {
            if (zoneName.isEmpty()) return emptyList()
            fun names(src: String, dest: String) = src == zoneName || dest == zoneName
            val sections = firewall.forwardings.filter { names(it.src, it.dest) }.map { it.section } +
                firewall.rules.filter { names(it.src, it.dest) }.map { it.section } +
                firewall.forwards.filter { names(it.src, it.dest) }.map { it.section }
            val (anonymous, named) = sections.distinct().partition { ANONYMOUS.matches(it) }
            val ordered = anonymous.sortedWith(
                compareBy<String> { ANONYMOUS.matchEntire(it)!!.groupValues[1] }
                    .thenByDescending { ANONYMOUS.matchEntire(it)!!.groupValues[2].toInt() }
            )
            return ordered + named
        }

        /** The `wrtpulse_trunk_<name>_*` sections the mesh built for [kind] on this primary. */
        fun trunkSections(networkUci: Map<String, String>, kind: NetworkKind): List<String> {
            val prefix = "network.${MeshOps.TRUNK_PREFIX}${MeshOps.extraName(kind.net)}_"
            return networkUci.keys.filter { it.startsWith(prefix) && it.count { c -> c == '.' } == 1 }
                .map { it.removePrefix("network.") }
        }

        /**
         * [RELOAD], then the bridge itself. netifd drops the interface once its section is gone,
         * but the bridge can outlive it: hostapd still had the AP enslaved when the network
         * reload ran, so netifd keeps the device, and after the wifi reload it is an empty
         * `br-guest` nothing owns. It is deleted only when no network section names it any more.
         */
        fun removeReload(kind: NetworkKind): String =
            "$RELOAD; sleep 2; " +
                "if [ -e /sys/class/net/${kind.bridge} ] && ! uci -q show network | grep -q \"'${kind.bridge}'\"; then " +
                "ip link set ${kind.bridge} down; ip link del ${kind.bridge}; fi; true"

        /** The full recipe, as uci operations in commit order. */
        fun createOps(cfg: GuestConfig, kind: NetworkKind = NetworkKind.GUEST): List<String> = buildList {
            val mask = IpMath.netmaskOf(PREFIX)
            val net = kind.net
            val zone = kind.zone
            val zoneName = kind.zoneName
            val tag = kind.ssidSuffix
            // A bridge device, so one or several radios' APs land in the same L2 segment.
            add("set network.${kind.dev}=device")
            add("set network.${kind.dev}.type='bridge'")
            add("set network.${kind.dev}.name='${kind.bridge}'")
            add("set network.$net=interface")
            add("set network.$net.proto='static'")
            add("set network.$net.device='${kind.bridge}'")
            add("set network.$net.ipaddr='${cfg.routerIp}'")
            add("set network.$net.netmask='$mask'")

            add("set dhcp.$net=dhcp")
            add("set dhcp.$net.interface='$net'")
            add("set dhcp.$net.start='100'")
            add("set dhcp.$net.limit='150'")
            add("set dhcp.$net.leasetime='${kind.leaseTime}'")

            add("set firewall.$zone=zone")
            add("set firewall.$zone.name='$zoneName'")
            add("set firewall.$zone.network='$net'")
            add("set firewall.$zone.input='REJECT'")
            add("set firewall.$zone.output='ACCEPT'")
            add("set firewall.$zone.forward='REJECT'")
            add("set firewall.${zone}_wan=forwarding")
            add("set firewall.${zone}_wan.src='$zoneName'")
            add("set firewall.${zone}_wan.dest='wan'")
            if (kind.lanReaches) {
                // One way only. The LAN opens connections into the zone — a phone driving a
                // bulb, a laptop casting to a TV — and replies come back on that connection;
                // nothing in the zone can open one towards the LAN.
                add("set firewall.${zone}_lan=forwarding")
                add("set firewall.${zone}_lan.src='lan'")
                add("set firewall.${zone}_lan.dest='$zoneName'")
            }
            // input REJECT would also block DHCP and DNS to the router, leaving guests with
            // no lease and no name resolution — so both are allowed back explicitly.
            add("set firewall.${zone}_dhcp=rule")
            add("set firewall.${zone}_dhcp.name='$tag-DHCP'")
            add("set firewall.${zone}_dhcp.src='$zoneName'")
            add("set firewall.${zone}_dhcp.proto='udp'")
            add("set firewall.${zone}_dhcp.dest_port='67'")
            add("set firewall.${zone}_dhcp.target='ACCEPT'")
            add("set firewall.${zone}_dns=rule")
            add("set firewall.${zone}_dns.name='$tag-DNS'")
            add("set firewall.${zone}_dns.src='$zoneName'")
            add("set firewall.${zone}_dns.proto='tcpudp'")
            add("set firewall.${zone}_dns.dest_port='53'")
            add("set firewall.${zone}_dns.target='ACCEPT'")

            val single = cfg.devices.size == 1
            cfg.devices.forEach { device ->
                val s = apSection(device, single, kind)
                add("set wireless.$s=wifi-iface")
                add("set wireless.$s.device='$device'")
                add("set wireless.$s.mode='ap'")
                add("set wireless.$s.ssid='${Commands.escapeValue(cfg.ssid)}'")
                add("set wireless.$s.network='$net'")
                if (cfg.open) {
                    add("set wireless.$s.encryption='none'")
                } else {
                    add("set wireless.$s.encryption='psk2'")
                    add("set wireless.$s.key='${Commands.escapeValue(cfg.key)}'")
                }
                if (cfg.isolate) add("set wireless.$s.isolate='1'")
            }
        }

        fun createDiff(cfg: GuestConfig, kind: NetworkKind = NetworkKind.GUEST): List<String> =
            createOps(cfg, kind).map { "+ " + it.removePrefix("set ") }

        /** Tears down exactly what [createOps] built, plus any stock guest bits detected. */
        fun removeOps(
            net: GuestNetwork,
            kind: NetworkKind = NetworkKind.GUEST,
            networkUci: Map<String, String> = emptyMap(),
            firewall: Parsers.FirewallConfig = Parsers.FirewallConfig(),
        ): List<String> = buildList {
            // A guest network made in LuCI has `@wifi-iface[i]` APs, and each delete renumbers
            // the ones after it: highest index first ([Commands.uciDeleteOrder]), or the second
            // delete takes the AP after the one meant.
            Commands.uciDeleteOrder(net.apSections).forEach { add("delete wireless.$it") }
            add("delete network.${kind.net}")
            add("delete network.${kind.dev}")
            // The mesh trunks that carried this network to the nodes: 8021q devices on the mesh
            // point and the LAN sockets, or a tagged switch_vlan. Left behind they keep a VLAN
            // on the switch and devices netifd keeps creating for a bridge that no longer exists.
            trunkSections(networkUci, kind).forEach { add("delete network.$it") }
            add("delete dhcp.${kind.net}")
            // Before the zone's own named sections: an anonymous section's index counts the
            // named sections of its type ahead of it, so those must still be there.
            zoneReferences(firewall, net.zoneName ?: kind.zoneName).forEach { add("delete firewall.$it") }
            net.zoneSection?.let { add("delete firewall.$it") }
            add("delete firewall.${kind.zone}_wan")
            if (kind.lanReaches) add("delete firewall.${kind.zone}_lan")
            add("delete firewall.${kind.zone}_dhcp")
            add("delete firewall.${kind.zone}_dns")
        }.distinct()

        /**
         * Finds a network of this kind in the config: the app's own, or a stock one recognised
         * by a zone of the kind's name. The APs are the wifi-ifaces bound to that zone's networks.
         */
        /**
         * The APs a mesh node broadcasts for the primary's network of this [kind]: they sit on
         * the node's `wrtpulse_x_<name>` interface, a VLAN trunked to the primary's bridge.
         */
        fun mirrored(networks: List<WifiNetwork>, kind: NetworkKind): MirroredNetwork? {
            val net = MeshOps.EXTRA_PREFIX + kind.net.removePrefix("wrtpulse_")
            val aps = networks.filter { it.mode == "ap" && it.network == net }
            if (aps.isEmpty()) return null
            val first = aps.first()
            return MirroredNetwork(
                ssid = first.ssid,
                open = first.encryption == "none" || first.encryption.isEmpty(),
                enabled = aps.any { !it.disabled },
                bands = aps.map { it.device },
            )
        }

        fun detect(
            networks: List<WifiNetwork>,
            firewall: Parsers.FirewallConfig,
            kind: NetworkKind = NetworkKind.GUEST,
        ): GuestNetwork? {
            val zone = firewall.zones.firstOrNull { it.name == kind.zoneName }
            val guestNets = (zone?.networks ?: emptyList()).toMutableSet()
            // The app's own interface, even before a zone exists to name it.
            if (networks.any { it.network == kind.net }) guestNets += kind.net
            if (guestNets.isEmpty()) return null
            val aps = networks.filter { it.mode == "ap" && it.network in guestNets }
            if (aps.isEmpty()) return null
            val first = aps.first()
            return GuestNetwork(
                ssid = first.ssid,
                key = first.key,
                open = first.encryption == "none" || first.encryption.isEmpty(),
                enabled = aps.any { !it.disabled },
                bands = aps.map { it.device },
                apSections = aps.map { it.section },
                network = first.network,
                zoneSection = zone?.section,
                zoneName = zone?.name,
                address = null,
                aps = aps,
            )
        }
    }
}

private typealias WifiNetwork = com.vivekkaushik.wrtpulse.ops.WifiNetwork
