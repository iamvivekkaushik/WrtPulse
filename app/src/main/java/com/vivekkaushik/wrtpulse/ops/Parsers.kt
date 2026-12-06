package com.vivekkaushik.wrtpulse.ops

import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToLong

/** `ubus call system board`. */
data class BoardInfo(
    val model: String,
    val boardName: String,
    val release: String,
    val revision: String,
    val target: String,
    val hostname: String = "",
) {
    /** "OpenWrt 23.05.3 · r23809 · MediaTek MT7986A" — the onboarding subtitle. */
    val summary: String get() = listOf(release, revision, target).filter { it.isNotBlank() }.joinToString(" · ")
}

/** `ubus call system info`. */
data class SystemInfo(
    val uptimeSeconds: Long,
    val load1: Double,
    val load5: Double,
    val load15: Double,
    val memTotal: Long,
    val memFree: Long,
    val memBuffered: Long,
    val memCached: Long,
) {
    /** OpenWrt reports "used" the way LuCI does: total minus free/buffered/cached. */
    val memUsedPercent: Int
        get() = if (memTotal <= 0) 0
        else (((memTotal - memFree - memBuffered - memCached).toDouble() / memTotal) * 100).toInt().coerceIn(0, 100)

    /** "18d 04:12" */
    val uptimeLabel: String
        get() {
            val d = uptimeSeconds / 86_400
            val h = (uptimeSeconds % 86_400) / 3_600
            val m = (uptimeSeconds % 3_600) / 60
            return "%dd %02d:%02d".format(d, h, m)
        }
}

/** One sample of `/proc/stat`'s aggregate cpu line; percentage needs two samples. */
data class CpuSample(val idle: Long, val total: Long) {
    fun percentSince(previous: CpuSample?): Int {
        if (previous == null) return 0
        val dTotal = total - previous.total
        val dIdle = idle - previous.idle
        if (dTotal <= 0) return 0
        return (((dTotal - dIdle).toDouble() / dTotal) * 100).toInt().coerceIn(0, 100)
    }
}

/**
 * Whatever the router is actually reaching the internet through right now — the interface
 * holding the default route, wired or wireless.
 */
data class Upstream(
    /** The uci interface: "wan", "wwan", … */
    val name: String,
    /** The netdev its counters live under: "eth1", "phy0-sta0", … */
    val device: String,
    val address: String?,
    val proto: String,
    /** Set when the upstream is a wireless client, so the card can name the network joined. */
    val ssid: String? = null,
    /** Route metric: with more than one default route, the lowest is the one Linux uses. */
    val metric: Int = 0,
    /** False for an interface whose only default route is IPv6. */
    val hasV4: Boolean = true,
) {
    val wireless: Boolean get() = ssid != null
}

/** Cumulative byte counters for one interface. */
data class NetCounters(val iface: String, val rxBytes: Long, val txBytes: Long)

/**
 * One WAN interface as netifd currently has it — the live half of the WAN screens.
 *
 * `ubus call network.interface dump` is the only honest source here: uci says what the
 * router was told to do, and this says what actually came up, which on a PPPoE line are
 * routinely different things.
 */
data class WanLink(
    val name: String,
    val up: Boolean,
    val available: Boolean,
    val proto: String,
    val device: String,
    val uptimeS: Long,
    val address: String,
    val prefix: Int,
    /** Next hop of this interface's default route, when it has one. */
    val gateway: String,
    val dns: List<String>,
    /** The delegated prefix the ISP handed over, e.g. `2a02:8071:b3c::/56`. */
    val v6Prefix: String,
    val v6Address: String,
    val metric: Int,
    val hasDefaultRoute: Boolean,
) {
    /** The v4 address with its prefix, the way the card shows it. */
    val cidr: String get() = if (address.isEmpty()) "" else "$address/$prefix"
}

/** The uci side of one WAN interface: what the router was told, not what happened. */
data class WanConfig(
    val section: String,
    val proto: String,
    /** May be a port (`eth1`), a VLAN netdev (`eth1.201`) or a bridge. */
    val device: String,
    val metric: String,
    val mtu: String,
    val macaddr: String,
    val username: String,
    val password: String,
    val serviceName: String,
    val keepalive: String,
    val ipaddr: String,
    val netmask: String,
    val gateway: String,
    val dns: List<String>,
    val peerdns: String,
    /** dhcpv6/pppoe: the prefix length asked of the ISP. */
    val reqprefix: String,
    val disabled: Boolean,
)

/**
 * A `config device` section — where 802.1q VLAN tags, cloned MACs and MTUs live in modern
 * OpenWrt. The WAN interface then names this device rather than the raw port.
 */
data class NetDevice(
    val section: String,
    val name: String,
    val type: String,
    val ifname: String,
    val vid: String,
    val macaddr: String,
    val mtu: String,
    /** netifd's `egress_qos_mapping`, which is how a PCP value is actually written. */
    val egressQos: String,
    /** A bridge's members, one per entry — `lan1`, `lan2`, or `eth0.1` on a swconfig board. */
    val ports: List<String> = emptyList(),
)

/** One target of the connection test. [error] is the app's words, or ping's last line (verbatim). */
data class PingResult(
    val label: UiText,
    val target: String,
    val lossPct: Int,
    val rttMs: Double?,
    val error: UiText? = null,
) {
    val ok: Boolean get() = error == null && lossPct < 100 && rttMs != null
}

/** A netdev as sysfs reports it — one line of [Commands.NETDEVS]. */
data class NetDev(
    val name: String,
    val operstate: String,
    val carrier: Boolean,
    /** Null while the link is down: the kernel refuses to answer for a dead port. */
    val speedMbps: Int?,
    val mac: String,
    /** True when real hardware sits behind it — a switch port rather than a bridge or VLAN. */
    val physical: Boolean,
    /** A radio's netdev. Hardware, but not a socket anyone can plug a cable into. */
    val wireless: Boolean = false,
)

/** The LAN interface as uci holds it. */
data class LanNet(
    val section: String,
    val proto: String,
    val device: String,
    /** The address alone, with any `/prefix` the option carried taken off. */
    val ipaddr: String,
    val netmask: String,
    /**
     * The prefix that came from `ipaddr '192.168.1.1/24'`, which netifd accepts instead of a
     * separate `netmask` — and which several stock configs use, so a config with no netmask
     * option is not a config with no netmask.
     */
    val cidrPrefix: Int?,
    val gateway: String,
    val dns: List<String>,
)

/** What netifd says about that interface right now, which is not always what uci says. */
data class LanLive(
    val up: Boolean,
    val device: String,
    val address: String,
    val prefix: Int,
    val uptimeS: Long,
)

/** dnsmasq's address pool for one interface — uci `dhcp.<section>`. */
data class DhcpPool(
    val section: String,
    val interfaceName: String,
    /** `option ignore '1'` — configured, and deliberately serving nothing. */
    val ignore: Boolean,
    val start: Int,
    val limit: Int,
    val leasetime: String,
    /** Raw `dhcp_option` entries, e.g. "6,9.9.9.9,1.1.1.1". */
    val options: List<String>,
)

/** A static lease — uci `dhcp.@host[i]`, or a named host section. */
data class Reservation(val section: String, val name: String, val mac: String, val ip: String)

/**
 * One port's membership in a DSA bridge VLAN. uci writes it as a single token: `lan1:u*` is
 * untagged and the port's PVID, `lan2:t` is tagged, `lan3:u` is untagged without PVID.
 */
data class VlanPort(val name: String, val tagged: Boolean, val pvid: Boolean) {
    fun token(): String = name + when {
        tagged -> ":t"
        pvid -> ":u*"
        else -> ":u"
    }
}

/** A DSA bridge VLAN — uci `network.@bridge-vlan[i]`. */
data class BridgeVlan(
    val section: String,
    val device: String,
    val vlan: Int,
    val ports: List<VlanPort>,
) {
    /** The netdev this VLAN appears as, and what an interface would name as its device. */
    val netdev: String get() = "$device.$vlan"
}

/**
 * One switch chip as `swconfig` describes it.
 *
 * The CPU port matters more than anything else here: it is the wire from the chip to the
 * SoC, it is not a socket anyone can plug into, and a VLAN that does not include it tagged
 * is a VLAN the router itself cannot see.
 */
data class SwitchDev(
    val name: String,
    val ports: Int,
    val cpuPort: Int?,
    val model: String,
    /** Port number → what the chip says about its link right now. */
    val links: Map<Int, SwitchLink>,
    /** VLAN id → the membership the chip is actually running, as opposed to configured. */
    val liveVlans: Map<Int, String>,
)

/** One switch port's link, straight off `swconfig dev X show`. */
data class SwitchLink(val port: Int, val up: Boolean, val speedMbps: Int?, val duplex: Boolean)

/**
 * One port of a switch chip as `/etc/board.json` describes it — the file LuCI's switch page
 * reads, and the only place the chip's port numbers meet the labels printed on the case.
 *
 * The chip reports every port it has, wired to a socket or not: the AR8337 in a two-socket
 * Deco says seven. The board file lists the ones that go somewhere — the CPU port by the
 * netdev it feeds, the sockets by role and index — so "LAN 1" and "LAN 2" can be shown
 * instead of a guess at which of P1–P6 has a hole behind it.
 */
data class BoardPort(
    val num: Int,
    /** `lan`, `wan` — the role the board gives the socket. Null on the CPU port. */
    val role: String?,
    /** The number after the role on the case, when a board has more than one of that role. */
    val index: Int?,
    /** The netdev behind a CPU port: `eth0`. Null on a socket. */
    val device: String?,
) {
    val cpu: Boolean get() = role == null && device != null

    /**
     * What LuCI prints over the column: `CPU (eth0)`, `LAN 1`, `WAN` — the board's own names, kept
     * as the case prints them. A port the board names neither way reads `Port 3` here, the chip's
     * label as LuCI writes it; prose names it through `LanStore.socketName` (lan_port_n) instead.
     */
    val label: String
        get() = when {
            cpu -> "CPU ($device)"
            role != null -> role.uppercase() + (index?.let { " $it" } ?: "")
            else -> "Port $num"
        }
}

/** A port's membership in a swconfig VLAN: a bare number is untagged, `5t` is tagged. */
data class SwPort(val port: Int, val tagged: Boolean) {
    fun token(): String = if (tagged) "${port}t" else port.toString()
}

/**
 * A swconfig VLAN — the pre-DSA switch model, where ports are numbers on a switch chip and
 * the mapping lives in `config switch_vlan`. Read-only in the app: the port numbering is
 * board-specific and getting it wrong takes the router off the network with no way back in.
 */
data class SwitchVlan(val section: String, val device: String, val vlan: Int, val ports: String)

/** A DHCP lease from /tmp/dhcp.leases. */
/**
 * A `config route` / `config route6` section as written. A legacy IPv4 `target` + `netmask`
 * pair is folded into one CIDR [target] on the way in, so the app has one shape to show.
 */
data class StaticRoute(
    val section: String,
    val ipv6: Boolean,
    val target: String,
    val gateway: String,
    val iface: String,
    val metric: String,
    val mtu: String,
    val table: String,
    /** `unicast` when unset — the kernel's default. */
    val type: String,
    val onlink: Boolean,
    val disabled: Boolean,
    /** Every option the section carries, so an in-place rewrite knows what to delete. */
    val options: Set<String>,
)

/** One line of `ip route show` — what the kernel is actually doing with a destination. */
data class KernelRoute(
    val ipv6: Boolean,
    /** Normalised: `default` is `0.0.0.0/0` or `::/0`. */
    val dst: String,
    val via: String,
    val dev: String,
    val metric: Int?,
    val proto: String,
    val scope: String,
    val src: String,
    /** `unicast`, or the special kind printed first on the line: `unreachable`, `blackhole`… */
    val type: String,
)

data class Lease(val expiry: Long, val mac: String, val ip: String, val hostname: String?)

/** One AP interface from `ubus call network.wireless status`. */
data class WifiIface(
    val radio: String,
    val section: String,
    val ifname: String,
    val ssid: String,
    val band: String,     // "2.4G", "5G", "6G"
    val up: Boolean,
    val mode: String = "ap",
)

/** One `wifi-device` section from `uci show wireless`. */
data class WifiRadio(
    val section: String,       // "radio0"
    val band: String,          // "2.4G", "5G", "6G", "?"
    val channel: String,       // "11", "auto"
    val htmode: String,        // "HE40", ...
    val disabled: Boolean,
    val country: String = "",  // regulatory domain, e.g. "IN"
    /** dBm as configured; empty means the driver's maximum for the channel and country. */
    val txpower: String = "",
    /**
     * The beamforming options that are explicitly set, option → "0"/"1". Unset means on:
     * hostapd advertises SU/MU beamformer and beamformee whenever the chip can and nothing
     * says otherwise.
     */
    val beamform: Map<String, String> = emptyMap(),
) {
    companion object {
        /** The VHT switches; every 802.11ac radio has them. */
        val VHT_BEAMFORM = listOf("su_beamformer", "su_beamformee", "mu_beamformer", "mu_beamformee")

        /** The HE ones on top, for 802.11ax radios. */
        val HE_BEAMFORM = listOf("he_su_beamformer", "he_su_beamformee", "he_mu_beamformer")
    }
}

/** One `wifi-iface` section from `uci show wireless` — an AP we serve or a network we join. */
data class WifiNetwork(
    val section: String,       // "default_radio0" or "@wifi-iface[0]"
    val device: String,        // "radio0"
    val ssid: String,
    val encryption: String,    // raw uci value: "psk2", "sae", "none", ...
    val key: String,
    val disabled: Boolean,
    val mode: String = "ap",   // "ap" broadcasts, "sta" joins someone else's network
    val network: String = "",  // the uci network it is bridged to: "lan", "wwan", ...
    val hidden: Boolean = false,
    val isolate: Boolean = false,
    /** 802.11r on this AP — what the mesh screen turns on for seamless hand-off. */
    val ieee80211r: Boolean = false,
    val mobilityDomain: String = "",
    /** An 802.11s point's mesh id; the SSID field is empty on such a section. */
    val meshId: String = "",
    /**
     * `key1`..`key4` by number. Only WEP reads them: its `key` is usually the index of the one
     * in use, and the QR code has to carry that key rather than the index.
     */
    val wepKeys: Map<Int, String> = emptyMap(),
) {
    val isClient: Boolean get() = mode == "sta"
    val isMesh: Boolean get() = mode == "mesh"
}

/** Cumulative per-host byte counters from `nlbw -c json`, client's perspective. */
data class NlbwHost(
    val mac: String,
    val downBytes: Long,
    val upBytes: Long,
    /**
     * layer7 protocol → total bytes, e.g. "HTTPS" to 104_000_000. Traffic nlbwmon could not
     * classify sits under [UNCLASSIFIED].
     */
    val apps: Map<String, Long> = emptyMap(),
) {
    val totalBytes: Long get() = downBytes + upBytes

    /**
     * Busiest protocols first — what this device is actually doing. The [UNCLASSIFIED]
     * bucket ranks by bytes like any protocol.
     */
    val topApps: List<Pair<String, Long>>
        get() = apps.entries.sortedByDescending { it.value }.take(3).map { it.key to it.value }

    companion object {
        /** Label for traffic with no layer7 protocol (nlbwmon writes `null`). */
        const val UNCLASSIFIED = "other"
    }
}

/** What installing nlbwmon would do — the consent dialog's facts. */
data class InstallPlan(
    val packageManager: String,          // "opkg" or "apk"
    val packages: List<Pair<String, Long?>>, // name to installed size in bytes (null = unknown)
    val availKb: Long?,                  // overlay space before install
    val problem: UiText?,                // set when the plan itself failed (no net, no package)
) {
    val totalBytes: Long? get() =
        if (packages.isNotEmpty() && packages.all { it.second != null }) packages.sumOf { it.second!! } else null
}

/** What removing a package would take with it — the mirror of [InstallPlan]. */
data class RemovePlan(
    val packageManager: String,
    /** Name to the space it occupies now, as far as the installed list knows. */
    val packages: List<Pair<String, Long?>>,
    val availKb: Long?,                  // overlay space before removal
    val problem: UiText?,                // the manager refused, or has nothing to remove
) {
    val totalBytes: Long? get() =
        if (packages.isNotEmpty() && packages.all { it.second != null }) packages.sumOf { it.second!! } else null
}

/** One package as the router's package manager describes it. */
data class RouterPackage(
    val name: String,
    val version: String = "",
    val sizeBytes: Long? = null,
    val installed: Boolean = true,
    /** Pulled in to satisfy a dependency rather than asked for. opkg records this; apk doesn't. */
    val auto: Boolean = false,
    val description: String = "",
    /** The version the feed offers, set only when it is newer than [version]. */
    val upgradeTo: String? = null,
)

/**
 * The verbs an OpenWrt init script understands ([verb], sent as is), what a button calls them
 * ([label]), and the same with the service's name ([named], `%1$s`).
 */
enum class ServiceAction(val verb: String, @param:StringRes val label: Int, @param:StringRes val named: Int) {
    Start("start", R.string.services_action_start, R.string.services_action_start_named),
    Stop("stop", R.string.services_action_stop, R.string.services_action_stop_named),
    Restart("restart", R.string.services_action_restart, R.string.services_action_restart_named),
    Reload("reload", R.string.services_action_reload, R.string.services_action_reload_named),
    Enable("enable", R.string.services_action_enable, R.string.services_action_enable_named),
    Disable("disable", R.string.services_action_disable, R.string.services_action_disable_named),
}

/**
 * One entry in `/etc/init.d`, merged with what procd says about it.
 *
 * [procd] is what separates a daemon from a one-shot boot script, and the distinction
 * matters more than it looks: `sysfixtime` is not "stopped", it ran at boot and exited.
 * Only a procd service has a state worth calling stopped.
 */
data class RouterService(
    val name: String,
    /** Has an rc.d symlink — it starts at boot. */
    val enabled: Boolean = false,
    val running: Boolean = false,
    val procd: Boolean = false,
    /** `START=` from the script; decides boot order, and null when the script sets none. */
    val start: Int? = null,
    val pid: Int? = null,
    val instances: Int = 0,
) {
    /** A boot script has nothing to stop, so the screen offers it nothing to stop with. */
    val oneShot: Boolean get() = !procd

    @get:StringRes
    val statusLabel: Int get() = when {
        running -> R.string.services_status_running
        procd -> R.string.services_status_stopped
        else -> R.string.services_status_boot_script
    }
}

/** What the router can tell the firmware screen before anything is asked of the network. */
data class FirmwareStatus(
    /** "owut", "auc", or "none" — a build with neither can still flash a supplied URL. */
    val tool: String = "none",
    /** Free space in /tmp, which is tmpfs: this is RAM, and it is what the image must fit. */
    val tmpFreeKb: Long? = null,
    /** Sysupgrade images already staged in /tmp, as path to size. */
    val images: List<Pair<String, Long>> = emptyList(),
) {
    val hasTool: Boolean get() = tool == "owut" || tool == "auc"
}

/**
 * `owut check` — the upgrade server's account of what it would build.
 *
 * [safe] is owut's OWN verdict, not one this app derived: it knows about package breakages
 * and build failures that nothing on the router can see. The app gates on it rather than
 * second-guessing it.
 */
data class UpgradeCheck(
    val fields: Map<String, String> = emptyMap(),
    /** The free-text lines under the table, kept in order and shown as written. */
    val notes: List<String> = emptyList(),
    val safe: Boolean = false,
    val raw: String = "",
) {
    val versionFrom: String? get() = fields["Version-from"]
    val versionTo: String? get() = fields["Version-to"]
    val target: String? get() = fields["Target"]
    val profile: String? get() = fields["Profile"]
    val server: String? get() = fields["ASU-Server"]

    /**
     * The case the version numbers alone would hide: no newer release exists, but packages
     * have moved, so the server would rebuild THIS version with current ones. Calling that
     * "up to date" would remove the only reason to run an attended sysupgrade at all.
     */
    val sameVersion: Boolean
        get() = versionFrom != null && versionFrom == versionTo

    val outdatedPackages: Int?
        get() = notes.firstNotNullOfOrNull {
            Regex("(\\d+) packages? (?:are|is) out-of-date").find(it)?.groupValues?.get(1)?.toIntOrNull()
        }

    val missingPackages: Int?
        get() = notes.firstNotNullOfOrNull {
            Regex("There are (\\d+) missing").find(it)?.groupValues?.get(1)?.toIntOrNull()
        }

    val modifiedPackages: Int?
        get() = notes.firstNotNullOfOrNull {
            Regex("and (\\d+) modified default").find(it)?.groupValues?.get(1)?.toIntOrNull()
        }

    /** Something worth doing exists, even when the version is unchanged. */
    val hasWork: Boolean
        get() = !sameVersion || (outdatedPackages ?: 0) > 0
}

/** One staged image and everything that has been established about it. */
data class ImageCheck(
    val path: String,
    val sizeBytes: Long? = null,
    val sha256: String? = null,
    /** Null until `sysupgrade -T` has been run; false means it refused the image. */
    val testPassed: Boolean? = null,
    val testOutput: String = "",
) {
    val verified: Boolean get() = testPassed == true
}

/**
 * One line of dropbear's authorized_keys — one identity that can log into this router.
 *
 * [fingerprint] is the SHA256 form OpenSSH prints, so what the screen shows can be compared
 * against `ssh-keygen -lf` on the user's own machine.
 */
data class AuthorizedKey(
    val type: String,
    val blob: String,
    val comment: String,
    /** True for the key this app is holding — the one it must not offer to delete. */
    val isAppKey: Boolean = false,
) {
    val fingerprint: String get() = Parsers.keyFingerprint(blob)

    /** "ed25519", "rsa" — the type without the protocol noise. */
    val shortType: String get() = type
        .removePrefix("sk-").removePrefix("ssh-")
        .substringBefore('@').removePrefix("ecdsa-sha2-")
}

/** dropbear's login policy, as `uci show dropbear` reports it. */
data class DropbearAuth(
    /** Null when the option is not set; dropbear then defaults to allowing passwords. */
    val passwordAuth: Boolean? = null,
    val rootPasswordAuth: Boolean? = null,
) {
    /**
     * Whether root can still log in with a password — the account this app signs in as, and
     * the one whose keys are in /etc/dropbear/authorized_keys.
     *
     * Both switches have to allow it. OpenWrt starts dropbear with `-s` for PasswordAuth off,
     * which refuses every password, and `-g` for RootPasswordAuth off, which refuses root's.
     * An unset option is dropbear's default, which is on. RootPasswordAuth off with
     * PasswordAuth on still lets other accounts in with a password, but not root.
     */
    val passwordsAccepted: Boolean get() = passwordAuth != false && rootPasswordAuth != false
}

/** One neighbouring AP from `iwinfo <iface> scan`. */
data class ScanCell(
    /** The primary channel — what the scan's "Channel:" line says. */
    val channel: Int,
    val signalDbm: Int,
    val ssid: String,
    val bssid: String = "",
    /** Already in the form the UI shows: "WPA2", "WPA3", "OPEN". */
    val encryption: String = "",
    /**
     * How much spectrum it actually occupies. An 80 MHz neighbour on primary 40 sits on
     * 36–48 entirely, which is what made the old advisor call 36 "clear" next to it.
     */
    val widthMhz: Int = 20,
    /** The channel number at the middle of that spectrum — 42 for an 80 MHz block on 36–48. */
    val centerChannel: Int = channel,
) {
    /** iwinfo reports a hidden network's name literally as "unknown". */
    val named: Boolean get() = ssid.isNotBlank() && ssid != "unknown"

    /** Four-bar scale: -55 dBm and better is full, -85 and worse is one. */
    val bars: Int get() = when {
        signalDbm >= -55 -> 4
        signalDbm >= -68 -> 3
        signalDbm >= -78 -> 2
        else -> 1
    }
}

/** One interface as `iwinfo` (no arguments) describes it — AP or station alike. */
data class IwinfoIface(
    val ifname: String,
    val essid: String,
    val bssid: String,
    val mode: String,        // "Master" for an AP, "Client" for a station
    val channel: Int?,
    val signalDbm: Int?,     // stations report this; APs usually say "unknown"
    val encryption: String,
    /**
     * What the driver is actually transmitting at. Can sit below the configured value: an
     * ath9k radio asked for 26 dBm stayed at 18, the cap its calibration data imposes.
     */
    val txPowerDbm: Int? = null,
) {
    val isClient: Boolean get() = mode.equals("Client", true)
}

/** One `zone` section of /etc/config/firewall. */
data class FirewallZone(val section: String, val name: String, val networks: List<String>)

/** One `logread -f` line, split for the log screen. */
data class LogEntry(
    val time: String,       // "14:02:07"
    val severity: String,   // "info", "warn", "err", ...
    val src: String,        // "dnsmasq-dhcp", "hostapd", "kernel"
    val msg: String,        // message with the trailing token removed
    val tok: String,        // trailing MAC/IP highlight, possibly empty
)

/** One `ip neigh show` entry that has a MAC. */
data class Neigh(val ip: String, val dev: String, val mac: String, val state: String)

/** One wireless netdev as `iw dev` lists it: name, MAC and type (`AP`, `managed`, `mesh point`). */
data class IwDev(val ifname: String, val mac: String, val type: String)

/** One peer of a mesh point, from `iw dev <iface> station dump`. */
data class MeshPeer(val iface: String, val mac: String, val signalDbm: Int?, val established: Boolean)

/** One associated wireless station from `iwinfo <iface> assoclist`. */
/** One entry under /sys/class/leds, as [Commands.LEDS] prints it. */
data class RouterLed(
    val sysfs: String,
    val maxBrightness: Int,
    val brightness: Int,
    /** Every trigger the kernel offers this LED, in sysfs order. */
    val triggers: List<String>,
    /** The active one — `none` when brightness alone drives the LED. */
    val trigger: String,
    /** `multi_index` of a multicolor LED, e.g. red green blue; empty for a plain one. */
    val channels: List<String> = emptyList(),
    val intensity: List<Int> = emptyList(),
) {
    val colour: String? get() = LedOps.colourOf(sysfs)
    val label: String get() = LedOps.label(sysfs)
    /** [label] in the language shown. */
    val labelText: UiText get() = LedOps.labelText(sysfs)
    val multicolor: Boolean get() = channels.isNotEmpty()
    val lit: Boolean get() = brightness > 0
}

/** What the device tree says an LED does when nothing has configured it. */
data class LedDtDefault(val sysfs: String, val trigger: String?, val defaultOn: Boolean?)

/** One `config led` section of /etc/config/system. */
data class LedSection(
    val section: String,
    val name: String,
    val sysfs: String,
    val trigger: String,
    val default: Boolean?,
    val dev: String?,
    val mode: List<String>,
    val delayOn: Int?,
    val delayOff: Int?,
    val brightness: Int?,
)

/** The connectivity watch as the router has it, from [Commands.LEDWATCH_STATE]. */
data class LedwatchState(
    val installed: Boolean,
    val enabled: Boolean,
    val running: Boolean,
    val version: Int?,
    /** State key → LED → level, read back from the script's own header. */
    val states: Map<String, Map<String, LedLevel>>,
    val intervalS: Int?,
    val downAfter: Int?,
    /** The state the running watch last showed, e.g. `internet`. */
    val current: String?,
    /** The hand-installed `ledwatch` service this feature replaces is on the router. */
    val legacy: Boolean,
) {
    val watched: Set<String> get() = states.values.flatMap { it.keys }.toSet()
}

data class Station(
    val iface: String,
    val mac: String,
    val signalDbm: Int,
    val rxMbps: Double,
    val txMbps: Double,
)

object Parsers {

    fun sections(output: String, marker: String = Commands.SECTION): Map<String, String> {
        val result = linkedMapOf<String, String>()
        var name: String? = null
        val body = StringBuilder()
        output.lineSequence().forEach { line ->
            if (line.startsWith(marker)) {
                name?.let { result[it] = body.toString().trim('\n') }
                name = line.removePrefix(marker).trim()
                body.setLength(0)
            } else if (name != null) {
                body.append(line).append('\n')
            }
        }
        name?.let { result[it] = body.toString().trim('\n') }
        return result
    }

    fun board(json: String): BoardInfo {
        val o = JSONObject(json)
        val release = o.optJSONObject("release")
        return BoardInfo(
            model = o.optString("model"),
            boardName = o.optString("board_name"),
            release = release?.let { "${it.optString("distribution")} ${it.optString("version")}".trim() }.orEmpty(),
            revision = release?.optString("revision").orEmpty(),
            target = o.optString("system").ifBlank { release?.optString("target").orEmpty() },
            hostname = o.optString("hostname"),
        )
    }

    fun systemInfo(json: String): SystemInfo {
        val o = JSONObject(json)
        val load = o.optJSONArray("load")
        val memory = o.optJSONObject("memory")
        // ubus reports load scaled by 65536.
        fun loadAt(i: Int) = (load?.optLong(i) ?: 0L) / 65_536.0
        return SystemInfo(
            uptimeSeconds = o.optLong("uptime"),
            load1 = loadAt(0),
            load5 = loadAt(1),
            load15 = loadAt(2),
            memTotal = memory?.optLong("total") ?: 0,
            memFree = memory?.optLong("free") ?: 0,
            memBuffered = memory?.optLong("buffered") ?: 0,
            memCached = memory?.optLong("cached") ?: 0,
        )
    }

    /** Parses the aggregate `cpu` line: user nice system idle iowait irq softirq steal. */
    fun cpuSample(procStatLine: String): CpuSample? {
        val fields = procStatLine.trim().split(Regex("\\s+"))
        if (fields.isEmpty() || fields[0] != "cpu") return null
        val values = fields.drop(1).mapNotNull { it.toLongOrNull() }
        if (values.size < 4) return null
        return CpuSample(idle = values[3] + (values.getOrNull(4) ?: 0), total = values.sum())
    }

    fun netCounters(procNetDev: String): Map<String, NetCounters> =
        procNetDev.lineSequence()
            .drop(2)
            .mapNotNull { line ->
                val (name, rest) = line.split(':', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
                val values = rest.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
                if (values.size < 9) return@mapNotNull null
                val iface = name.trim()
                iface to NetCounters(iface, rxBytes = values[0], txBytes = values[8])
            }
            .toMap()

    /**
     * `ubus call network.interface dump` → the interface carrying the default route.
     *
     * Asking for `network.interface.wan` was the old approach and it only ever answered for
     * a wired uplink; a router reaching the internet through a Wi-Fi client has its default
     * route on a completely different interface. The route table is the only honest source.
     */
    fun upstream(dumpJson: String, essids: Map<String, String> = emptyMap()): Upstream? =
        upstreams(dumpJson, essids).firstOrNull()

    /**
     * Every interface that could carry traffic out, best first.
     *
     * Grouped by device on purpose: `wan` and `wan6` are the same cable with a v4 and a v6
     * default route on it, and listing them as two upstreams would invent a redundancy the
     * router does not have. Two entries here means two actual links.
     */
    fun upstreams(dumpJson: String, essids: Map<String, String> = emptyMap()): List<Upstream> {
        val root = runCatching { JSONObject(dumpJson) }.getOrNull() ?: return emptyList()
        val list = root.optJSONArray("interface") ?: return emptyList()
        val byDevice = linkedMapOf<String, Upstream>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            if (!o.optBoolean("up")) continue
            val routes = o.optJSONArray("route") ?: continue
            var v4 = false
            var anyDefault = false
            for (r in 0 until routes.length()) {
                val route = routes.optJSONObject(r) ?: continue
                if (route.optInt("mask", -1) != 0) continue
                when (route.optString("target")) {
                    "0.0.0.0" -> { v4 = true; anyDefault = true }
                    "::" -> anyDefault = true
                }
            }
            if (!anyDefault) continue
            val device = o.optString("l3_device").ifBlank { o.optString("device") }
            if (device.isBlank()) continue
            val candidate = Upstream(
                name = o.optString("interface"),
                device = device,
                address = o.optJSONArray("ipv4-address")?.optJSONObject(0)
                    ?.optString("address")?.ifBlank { null },
                proto = o.optString("proto"),
                ssid = essids[device],
                metric = o.optInt("metric", 0),
                hasV4 = v4,
            )
            val held = byDevice[device]
            // One entry per link: the v4 side of a dual-stack pair is the one worth naming,
            // since it is the one with an address the card can show.
            if (held == null || (!held.hasV4 && v4)) byDevice[device] = candidate
        }
        // Lowest metric wins in the kernel, so that is the order to present them in.
        return byDevice.values.sortedWith(compareBy({ !it.hasV4 }, { it.metric }))
    }

    /**
     * Interface → SSID from the tick's essid section: `iw dev` filtered to its `Interface x`
     * and `ssid y` lines, or bare `iwinfo` filtered to its `x ESSID: "y"` lines on a router
     * without iw. Either way it is the one thing the dashboard needs — which network an
     * upstream client is joined to.
     */
    fun essids(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        // `ubus call network.wireless status`: netifd's own view, the cheap first choice.
        if (text.trimStart().startsWith("{")) {
            wirelessStatus(text).filter { it.ifname.isNotEmpty() && it.ssid.isNotEmpty() }
                .forEach { out[it.ifname] = it.ssid }
            return out
        }
        var iwIface: String? = null
        text.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.contains("ESSID:") -> {
                    val ifname = line.substringBefore("ESSID:").trim()
                    val essid = line.substringAfter("ESSID:").trim().removeSurrounding("\"")
                    if (ifname.isNotEmpty() && essid.isNotEmpty() && !essid.equals("unknown", true)) {
                        out[ifname] = essid
                    }
                }
                line.startsWith("Interface ") -> iwIface = line.removePrefix("Interface ").trim()
                line.startsWith("ssid ") -> {
                    val essid = line.removePrefix("ssid ").trim()
                    val ifname = iwIface
                    if (ifname != null && essid.isNotEmpty()) out[ifname] = essid
                }
            }
        }
        return out
    }

    /** `df -k /overlay | tail -n1` → available kilobytes, null if the line doesn't parse. */
    fun overlayAvailKb(dfLine: String): Long? {
        val nums = dfLine.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
        return nums.getOrNull(2) // 1k-blocks, used, available
    }

    /** `df -k /overlay | tail -n1` → used percent. */
    fun overlayUsedPercent(dfLine: String): Int {
        val fields = dfLine.trim().split(Regex("\\s+"))
        val pct = fields.firstOrNull { it.endsWith("%") } ?: return 0
        return pct.removeSuffix("%").toIntOrNull()?.coerceIn(0, 100) ?: 0
    }

    fun leases(text: String): List<Lease> = text.lineSequence().mapNotNull { line ->
        val f = line.trim().split(' ')
        if (f.size < 4) return@mapNotNull null
        Lease(
            expiry = f[0].toLongOrNull() ?: 0,
            mac = f[1].lowercase(),
            ip = f[2],
            hostname = f[3].takeIf { it != "*" },
        )
    }.toList()

    /**
     * `ubus call network.wireless status` → the AP interfaces actually running, with the
     * runtime ifname that keys `iwinfo assoclist` back to an SSID and band.
     */
    fun wirelessStatus(json: String): List<WifiIface> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val result = mutableListOf<WifiIface>()
        root.keys().forEach { radio ->
            val r = root.optJSONObject(radio) ?: return@forEach
            val band = bandLabel(
                r.optJSONObject("config")?.optString("band").orEmpty(),
                r.optJSONObject("config")?.optString("hwmode").orEmpty(),
            )
            val up = r.optBoolean("up")
            val ifaces = r.optJSONArray("interfaces") ?: return@forEach
            for (i in 0 until ifaces.length()) {
                val o = ifaces.optJSONObject(i) ?: continue
                val cfg = o.optJSONObject("config")
                val ssid = cfg?.optString("ssid").orEmpty()
                val mode = cfg?.optString("mode", "ap").orEmpty().ifEmpty { "ap" }
                // sta belongs here too: an uplink needs its ifname to report signal.
                if (ssid.isEmpty() || (mode != "ap" && mode != "sta")) continue
                result += WifiIface(
                    radio = radio,
                    section = o.optString("section"),
                    ifname = o.optString("ifname"),
                    ssid = ssid,
                    band = band,
                    up = up && o.optString("ifname").isNotEmpty(),
                    mode = mode,
                )
            }
        }
        return result
    }

    private fun bandLabel(band: String, hwmode: String): String = when {
        band == "2g" -> "2.4G"
        band == "5g" -> "5G"
        band == "6g" -> "6G"
        hwmode.contains('a') -> "5G"
        hwmode.isNotEmpty() -> "2.4G"
        else -> "?"
    }

    // "Sat Aug 30 12:34:56 2026 daemon.notice hostapd: phy0-ap0: AP-STA-CONNECTED aa:bb..."
    private val LOGREAD =
        Regex("""^\w{3} +\w{3} +\d+ +(\d{2}:\d{2}:\d{2}) +\d{4} +([\w-]+)\.(\w+) +([^:]+): ?(.*)$""")
    private val TRAILING_TOKEN =
        Regex("""((?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}|(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?(?:#\d+)?)\s*$""")

    /** One line of `logread -f`. Returns null for lines that don't match the syslog shape. */
    fun logread(raw: String): LogEntry? {
        val m = LOGREAD.find(raw.trim()) ?: return null
        val (time, _, severity, tag, message) = m.destructured
        val src = tag.substringBefore('[').trim()
        val tok = TRAILING_TOKEN.find(message)?.groupValues?.get(1).orEmpty()
        val msg = if (tok.isEmpty()) message else message.removeSuffix(tok).trimEnd().removeSuffix(" ")
        return LogEntry(time, severity, src, msg.trim(), tok)
    }

    /**
     * [Commands.HOSTAPD_PROBE]'s answer: the config items hostapd does not know. Null when the
     * marker item is missing — hostapd never parsed the file (no binary at that path, a build
     * that prints differently), so nothing can be concluded either way.
     */
    fun hostapdUnknownItems(text: String, marker: String = Commands.HOSTAPD_PROBE_MARKER): Set<String>? {
        val items = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return if (marker in items) items - marker else null
    }

    /**
     * [Commands.AP_HEALTH] → AP interface → whether it is beaconing. An AP whose hostapd setup
     * failed still exists as a netdev but has no channel line — exactly how a rejected config
     * looks from outside, and what the guarded wireless apply checks before confirming.
     */
    fun apHealth(text: String): Map<String, Boolean> {
        val out = LinkedHashMap<String, Boolean>()
        var ifname = ""
        var type = ""
        var channel = false
        fun flush() { if (ifname.isNotEmpty() && type == "AP") out[ifname] = channel }
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("Interface ") -> { flush(); ifname = line.removePrefix("Interface ").trim(); type = ""; channel = false }
                line.startsWith("type ") -> type = line.removePrefix("type ").trim()
                line.startsWith("channel ") -> channel = true
            }
        }
        flush()
        return out
    }

    /**
     * A neighbour survey in either shape [Commands.SCAN_FN] can print: `iw` BSS blocks
     * ([iwScanCells]) or iwinfo Cell blocks ([iwinfoScanCells]).
     */
    fun scanCells(text: String): List<ScanCell> =
        if (text.lineSequence().any { it.startsWith("BSS ") }) iwScanCells(text) else iwinfoScanCells(text)

    /** The channel number for a centre frequency in MHz, or null when it is not a Wi-Fi channel. */
    fun channelForMhz(mhz: Int): Int? = when {
        mhz == 2484 -> 14
        mhz in 2412..2472 -> (mhz - 2407) / 5
        mhz in 5160..5885 -> (mhz - 5000) / 5
        mhz in 5955..7115 -> (mhz - 5950) / 5
        else -> null
    }

    /**
     * `iw dev <iface> scan` (or `scan dump`) as the reference router prints it:
     *   BSS b4:f9:49:97:c2:58(on phy0-ap0)
     *       freq: 5260.0
     *       signal: -51.00 dBm
     *       SSID: jogi1
     *       HT operation:
     *            * primary channel: 52
     *            * secondary channel offset: above
     *            * STA channel width: any
     *       VHT operation:
     *            * channel width: 1 (80 MHz)
     *            * center freq segment 1: 58
     *       WPA:  * Version: 1 …
     *       RSN:  * Version: 1 … * Authentication suites: PSK
     *
     * A hidden network has no SSID line at all (iwinfo printed "unknown"). The primary channel
     * is HT operation's, or derived from the frequency when there is no HT block. A secondary
     * channel offset makes a 40 MHz cell centred two channels to that side; VHT's width and
     * centre win when present. RSN → WPA2, WPA alone → WPA, SAE anywhere → WPA3, Privacy with
     * neither → WEP, else OPEN. A dump can hold the same BSSID twice (beacon and probe
     * response); the strongest reading is kept.
     */
    fun iwScanCells(text: String): List<ScanCell> {
        val out = LinkedHashMap<String, ScanCell>()
        var bssid = ""
        var ssid = ""
        var mhz = 0
        var signal: Int? = null
        var primary: Int? = null
        var width = 20
        var vhtCenter = 0
        var secondaryBelow: Boolean? = null
        var rsn = false
        var wpa = false
        var sae = false
        var privacy = false
        var block = ""
        fun flush() {
            val sig = signal
            val ch = primary ?: channelForMhz(mhz)
            if (bssid.isNotEmpty() && sig != null && ch != null) {
                val center = when {
                    vhtCenter > 0 -> vhtCenter
                    width == 40 && secondaryBelow != null -> if (secondaryBelow == true) ch - 2 else ch + 2
                    else -> ch
                }
                val encryption = when {
                    sae -> "WPA3"
                    rsn -> "WPA2"
                    wpa -> "WPA"
                    privacy -> "WEP"
                    else -> "OPEN"
                }
                val cell = ScanCell(ch, sig, ssid, bssid, encryption, width, center)
                val prior = out[bssid]
                if (prior == null || cell.signalDbm > prior.signalDbm) out[bssid] = cell
            }
            bssid = ""; ssid = ""; mhz = 0; signal = null; primary = null; width = 20; vhtCenter = 0
            secondaryBelow = null; rsn = false; wpa = false; sae = false; privacy = false; block = ""
        }
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                raw.startsWith("BSS ") -> {
                    flush()
                    bssid = MAC_ANY.find(line)?.value?.uppercase().orEmpty()
                }
                line.startsWith("freq:") ->
                    mhz = line.removePrefix("freq:").trim().substringBefore('.').toIntOrNull() ?: 0
                line.startsWith("signal:") ->
                    signal = Regex("(-?\\d+)(?:\\.\\d+)? dBm").find(line)?.groupValues?.get(1)?.toInt()
                line.startsWith("SSID:") ->
                    // iw escapes a hidden name's NUL bytes as \x00; that is no name either.
                    ssid = line.removePrefix("SSID:").trim().replace("\\x00", "")
                line.startsWith("capability:") -> privacy = line.contains("Privacy")
                line.startsWith("HT operation:") -> block = "ht"
                line.startsWith("VHT operation:") -> block = "vht"
                line.startsWith("RSN:") -> { rsn = true; block = "rsn" }
                line.startsWith("WPA:") -> { wpa = true; block = "wpa" }
                line.startsWith("* ") -> {
                    val item = line.removePrefix("* ").trim()
                    val value = item.substringAfter(':').trim()
                    when (block) {
                        "ht" -> when {
                            item.startsWith("primary channel:") -> primary = value.toIntOrNull()
                            item.startsWith("secondary channel offset:") -> {
                                secondaryBelow = when (value) { "below" -> true; "above" -> false; else -> null }
                                if (secondaryBelow != null) width = maxOf(width, 40)
                            }
                        }
                        "vht" -> when {
                            item.startsWith("channel width:") ->
                                Regex("\\((\\d+) MHz\\)").find(value)?.let { width = maxOf(width, it.groupValues[1].toInt()) }
                            item.startsWith("center freq segment 1:") ->
                                value.toIntOrNull()?.let { if (it > 0) vhtCenter = it }
                        }
                        "rsn", "wpa" ->
                            if (item.startsWith("Authentication suites:") && value.contains("SAE")) sae = true
                    }
                }
                // Any other "Something:" header ends the block, so "BSS Load:" items are not read as HT's.
                line.endsWith(":") -> block = ""
            }
        }
        flush()
        return out.values.toList()
    }

    /**
     * `iwinfo <iface> scan` cells:
     *   Cell 01 - Address: AA:BB:...
     *             ESSID: "neighbor"
     *             Mode: Master  Channel: 6
     *             Signal: -72 dBm  Quality: 38/70
     *             Encryption: WPA2 PSK (CCMP)
     *             HT Operation:
     *                 Primary Channel: 40
     *                 Secondary Channel Offset: below
     *                 Channel Width: 40 MHz or higher
     *             VHT Operation:
     *                 Center Frequency 1: 42
     *                 Channel Width: 80 MHz
     *
     * The operation blocks are what say how wide a neighbour really is: the widest "Channel
     * Width" wins, the VHT centre is taken as printed, and an HT40 cell's centre is two
     * channels from its primary on the side the offset names.
     */
    fun iwinfoScanCells(text: String): List<ScanCell> {
        val cells = mutableListOf<ScanCell>()
        var ssid = ""
        var bssid = ""
        var encryption = ""
        var channel: Int? = null
        var signal: Int? = null
        var width = 20
        var vhtCenter = 0
        var secondaryBelow: Boolean? = null
        fun flush() {
            val ch = channel
            val sig = signal
            if (ch != null && sig != null) {
                val center = when {
                    vhtCenter > 0 -> vhtCenter
                    width == 40 && secondaryBelow != null -> if (secondaryBelow == true) ch - 2 else ch + 2
                    else -> ch
                }
                cells += ScanCell(ch, sig, ssid, bssid, encryption, width, center)
            }
            ssid = ""; bssid = ""; encryption = ""; channel = null; signal = null
            width = 20; vhtCenter = 0; secondaryBelow = null
        }
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("Cell ") -> {
                    flush()
                    bssid = MAC_ANY.find(line)?.value?.uppercase().orEmpty()
                }
                line.startsWith("ESSID:") ->
                    ssid = line.removePrefix("ESSID:").trim().removeSurrounding("\"")
                line.startsWith("Encryption:") ->
                    encryption = securityLabel(line.removePrefix("Encryption:").trim())
                line.startsWith("Channel Width:") ->
                    Regex("(\\d+) MHz").find(line)?.let { width = maxOf(width, it.groupValues[1].toInt()) }
                line.startsWith("Center Frequency 1:") ->
                    line.substringAfter(':').trim().toIntOrNull()?.let { if (it > 0) vhtCenter = it }
                line.startsWith("Secondary Channel Offset:") ->
                    secondaryBelow = when (line.substringAfter(':').trim()) {
                        "below" -> true
                        "above" -> false
                        else -> null
                    }
                else -> {
                    // "Mode: Master  Channel: 40" and HT's "Primary Channel: 40" agree.
                    Regex("Channel: (\\d+)").find(line)?.let { channel = it.groupValues[1].toInt() }
                    Regex("Signal: (-?\\d+) dBm").find(line)?.let { signal = it.groupValues[1].toInt() }
                }
            }
        }
        flush()
        return cells
    }

    /**
     * iwinfo's free-text encryption line ("WPA2 PSK (CCMP)", "mixed WPA/WPA2 PSK", "none")
     * reduced to the tag the scan list shows.
     */
    fun securityLabel(raw: String): String = when {
        raw.isBlank() || raw.equals("none", true) || raw.startsWith("unknown", true) -> "OPEN"
        raw.contains("WPA3", true) || raw.contains("SAE", true) -> "WPA3"
        raw.contains("WPA2", true) -> "WPA2"
        raw.contains("WEP", true) -> "WEP"
        raw.contains("WPA", true) -> "WPA"
        else -> raw.take(8).uppercase()
    }

    /**
     * Bare `iwinfo` — every wireless interface the router has up, one block each. This is
     * the only place a station's own signal is reported, so it is what tells the interface
     * list how well an uplink is actually doing.
     */
    fun iwinfo(text: String): List<IwinfoIface> {
        if (text.lineSequence().any { it.trimStart().startsWith("Interface ") }) return iwLive(text)
        val result = mutableListOf<IwinfoIface>()
        var ifname = ""
        var essid = ""
        var bssid = ""
        var mode = ""
        var channel: Int? = null
        var signal: Int? = null
        var encryption = ""
        var txPower: Int? = null
        fun flush() {
            if (ifname.isNotEmpty()) {
                result += IwinfoIface(ifname, essid, bssid, mode, channel, signal, encryption, txPower)
            }
            ifname = ""; essid = ""; bssid = ""; mode = ""; channel = null; signal = null; encryption = ""
            txPower = null
        }
        text.lineSequence().forEach { raw ->
            // A block starts at column 0 with "<ifname>  ESSID: ..."; the rest is indented.
            if (raw.isNotEmpty() && !raw[0].isWhitespace() && raw.contains("ESSID:")) {
                flush()
                ifname = raw.substringBefore("ESSID:").trim()
                essid = raw.substringAfter("ESSID:").trim().removeSurrounding("\"")
                if (essid.equals("unknown", true)) essid = ""
                return@forEach
            }
            val line = raw.trim()
            when {
                line.startsWith("Access Point:") ->
                    bssid = MAC_ANY.find(line)?.value?.uppercase().orEmpty()
                line.startsWith("Encryption:") ->
                    encryption = line.removePrefix("Encryption:").trim()
                else -> {
                    Regex("Mode: (\\w+)").find(line)?.let { mode = it.groupValues[1] }
                    Regex("Channel: (\\d+)").find(line)?.let { channel = it.groupValues[1].toInt() }
                    Regex("Signal: (-?\\d+) dBm").find(line)?.let { signal = it.groupValues[1].toInt() }
                    Regex("Tx-Power: (\\d+) dBm").find(line)?.let { txPower = it.groupValues[1].toInt() }
                }
            }
        }
        flush()
        return result
    }

    /**
     * The iw shape of [Commands.IWINFO]: `iw dev` blocks (`Interface x`, `addr`, `ssid`,
     * `type`, `channel`, `txpower`) followed by one `# link x` block per interface, which for
     * a station carries `Connected to <bssid>` and `signal: -N dBm`. Encryption is not
     * something iw reports; the callers read it from uci.
     */
    private fun iwLive(text: String): List<IwinfoIface> {
        val ifaces = LinkedHashMap<String, IwinfoIface>()
        var name: String? = null
        var ssid = ""; var addr = ""; var mode = ""; var channel: Int? = null; var txPower: Int? = null
        fun flush() {
            name?.let { ifaces[it] = IwinfoIface(it, ssid, if (mode == "Master") addr else "", mode, channel, null, "", txPower) }
            name = null; ssid = ""; addr = ""; mode = ""; channel = null; txPower = null
        }
        var link: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("# link ") -> { flush(); link = line.removePrefix("# link ").trim() }
                link != null -> {
                    val l = link ?: continue
                    val cur = ifaces[l] ?: continue
                    if (line.startsWith("Connected to ")) {
                        MAC_ANY.find(line)?.let { ifaces[l] = cur.copy(bssid = it.value.uppercase()) }
                    } else if (line.startsWith("signal:")) {
                        Regex("(-?\\d+) dBm").find(line)?.let { ifaces[l] = cur.copy(signalDbm = it.groupValues[1].toInt()) }
                    }
                }
                line.startsWith("Interface ") -> { flush(); name = line.removePrefix("Interface ").trim() }
                name == null -> Unit
                line.startsWith("addr ") -> addr = line.removePrefix("addr ").trim().uppercase()
                line.startsWith("ssid ") -> ssid = line.removePrefix("ssid ").trim()
                line.startsWith("type ") -> mode = when (line.removePrefix("type ").trim()) {
                    "AP", "AP/VLAN" -> "Master"
                    "managed" -> "Client"
                    "mesh point" -> "Mesh Point"
                    "IBSS" -> "Ad-Hoc"
                    "monitor" -> "Monitor"
                    else -> line.removePrefix("type ").trim()
                }
                line.startsWith("channel ") -> channel = line.removePrefix("channel ").trim().substringBefore(' ').toIntOrNull()
                line.startsWith("txpower ") -> txPower = line.removePrefix("txpower ").trim().substringBefore(' ').toDoubleOrNull()?.toInt()
            }
        }
        flush()
        return ifaces.values.toList()
    }

    /**
     * [Commands.TXPOWER_LISTS] → ifname → the dBm values its driver accepts, ascending.
     * "# <ifname>" starts a block; inside it either iwinfo's `  26 dbm ( 398 mW)` lines, the
     * current one starred, or rpcd's `"dbm": 26,` entries.
     */
    fun txpowerLists(text: String): Map<String, List<Int>> {
        val out = LinkedHashMap<String, MutableList<Int>>()
        var ifname: String? = null
        text.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("# ") -> ifname = line.removePrefix("# ").trim().also { out[it] = mutableListOf() }
                ifname != null -> (Regex("^\\*?\\s*(\\d+) dbm").find(line) ?: Regex("^\"dbm\":\\s*(\\d+)").find(line))
                    ?.let { out[ifname]!! += it.groupValues[1].toInt() }
            }
        }
        return out.mapValues { it.value.sorted() }
    }

    /**
     * `uci show firewall` → the zones and the networks each covers. The interface list uses
     * it to say which zone an SSID actually lands in, which is the thing that decides
     * whether guests can reach the LAN.
     */
    fun firewallZones(uci: Map<String, String>): List<FirewallZone> {
        val zones = mutableListOf<FirewallZone>()
        uci.forEach { (key, value) ->
            if (value != "zone" || key.count { it == '.' } != 1) return@forEach
            val section = key.substringAfter('.')
            val name = uci["firewall.$section.name"].orEmpty()
            // `uci show` renders a list as `network='wan' 'wan6'`, so the quotes sit
            // inside the value and splitting on spaces alone leaves them attached — which
            // is why a zone holding two networks used to match neither.
            val networks = uciList(uci["firewall.$section.network"].orEmpty())
                .flatMap { it.split(' ', '\n') }.map { it.trim() }.filter { it.isNotEmpty() }
            zones += FirewallZone(section, name, networks)
        }
        return zones
    }

    /**
     * `nlbw -c json` → {"columns":[...],"data":[[...]]}. Rows repeat per protocol, so byte
     * counters are summed per MAC. In nlbwmon "rx" is bytes the host received (download).
     * A row whose layer7 is null or blank counts toward [NlbwHost.UNCLASSIFIED].
     */
    fun nlbwHosts(json: String): List<NlbwHost> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val columns = root.optJSONArray("columns") ?: return emptyList()
        var macIdx = -1; var rxIdx = -1; var txIdx = -1; var appIdx = -1
        for (i in 0 until columns.length()) {
            when (columns.optString(i)) {
                "mac" -> macIdx = i
                "rx_bytes" -> rxIdx = i
                "tx_bytes" -> txIdx = i
                "layer7" -> appIdx = i
            }
        }
        if (macIdx < 0 || rxIdx < 0 || txIdx < 0) return emptyList()
        val data = root.optJSONArray("data") ?: return emptyList()
        val down = linkedMapOf<String, Long>()
        val up = linkedMapOf<String, Long>()
        val apps = linkedMapOf<String, MutableMap<String, Long>>()
        for (i in 0 until data.length()) {
            val row = data.optJSONArray(i) ?: continue
            val mac = row.optString(macIdx).lowercase()
            if (mac.isEmpty() || mac == "00:00:00:00:00:00") continue
            val rx = row.optLong(rxIdx)
            val tx = row.optLong(txIdx)
            down[mac] = (down[mac] ?: 0) + rx
            up[mac] = (up[mac] ?: 0) + tx
            if (appIdx >= 0) {
                // Not optString: on Android it turns JSON null into the string "null".
                val app = (row.opt(appIdx) as? String)?.trim().orEmpty()
                    .ifEmpty { NlbwHost.UNCLASSIFIED }
                val perApp = apps.getOrPut(mac) { linkedMapOf() }
                perApp[app] = (perApp[app] ?: 0) + rx + tx
            }
        }
        return down.keys.map { mac ->
            NlbwHost(mac, down[mac] ?: 0, up[mac] ?: 0, apps[mac].orEmpty())
        }
    }

    /** "46 KiB", "1.2 MiB", "512 B", "26113 B" → bytes. */
    fun humanBytes(text: String): Long? {
        val m = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*([KMG]?)i?B", RegexOption.IGNORE_CASE).find(text.trim())
            ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val scale = when (m.groupValues[2].uppercase()) {
            "K" -> 1024.0
            "M" -> 1024.0 * 1024
            "G" -> 1024.0 * 1024 * 1024
            else -> 1.0
        }
        return (value * scale).toLong()
    }

    /** Sections of [Commands.installPlan] → the consent dialog's numbers. */
    fun installPlan(sections: Map<String, String>, pkg: String = "nlbwmon"): InstallPlan {
        val pm = sections["pm"].orEmpty().trim().ifEmpty { "opkg" }
        val plan = sections["plan"].orEmpty()
        val kernel = kernelModuleProblem(plan, pkg, pm)
        val problem = when {
            kernel != null -> kernel
            plan.contains("Unknown package", ignoreCase = true) ||
                plan.contains("unable to select packages", ignoreCase = true) ||
                (pm == "apk" && plan.contains("ERROR")) ->
                UiText.res(R.string.install_plan_not_in_feed, pm, pkg)
            // Package present but the binary wasn't found: the service exists, just isn't running.
            plan.contains("is up to date", ignoreCase = true) ->
                UiText.res(R.string.install_plan_installed, pkg)
            !plan.contains("Installing", ignoreCase = true) ->
                UiText.res(R.string.install_plan_unresolved)
            else -> null
        }
        // "<package>|<size>" lines, one per package the resolve pulled in.
        val packages = sections["sizes"].orEmpty().lineSequence()
            .mapNotNull { line ->
                val name = line.substringBefore('|', "").trim()
                if (name.isEmpty() || !line.contains('|')) return@mapNotNull null
                name to humanBytes(line.substringAfter('|'))
            }
            .distinctBy { it.first }
            .toList()
        return InstallPlan(
            packageManager = pm,
            packages = packages,
            availKb = overlayAvailKb(sections["df"].orEmpty()),
            problem = problem,
        )
    }

    /**
     * Why a plan failed, when the reason is a kernel module: null for any other failure, and for
     * a plan that resolved. A module is built for one kernel, and a source-built or vendor image
     * runs one the kmods feed it points at has no build for. Both managers word that as a missing
     * dependency, which would otherwise read as the feed lacking [pkg] or the router being offline.
     *
     * apk-tools 3 lists what it couldn't select after "unable to select packages:": a module no
     * repository has as `kmod-x (no such package):`, and one built for another kernel through the
     * `kernel=<version>~<vermagic>-r<n>` dependency it breaks. opkg prints "Installing" before it
     * looks at dependencies, then one collected error per dependency it can't satisfy: the module
     * by name, or, for a module it did find, only the `kernel (= …)` that module wants.
     *
     * A module only counts if it isn't [pkg] itself: that one missing is the feed's problem.
     */
    private fun kernelModuleProblem(plan: String, pkg: String, pm: String): UiText? {
        val failed = plan.substringAfter("unable to select packages:", "")
            .ifEmpty { plan.substringAfter("Cannot satisfy the following dependencies", "") }
        val missing = PLAN_MISSING_KMOD.findAll(failed).map { it.groupValues[1] }.firstOrNull { it != pkg }
        if (missing == null && !PLAN_KERNEL_DEP.containsMatchIn(failed)) return null
        val module = missing
            ?: PLAN_KMOD.findAll(failed).map { it.value.replace(PLAN_KMOD_VERSION, "") }.firstOrNull { it != pkg }
        return if (module != null) {
            UiText.res(R.string.install_plan_kmod_named, pkg, module, pm)
        } else {
            UiText.res(R.string.install_plan_kmod, pkg, pm)
        }
    }

    /** apk's `  kmod-x (no such package):`, or opkg's ` * \tkmod-x`: a module the feed hasn't got. */
    private val PLAN_MISSING_KMOD = Regex("""(?m)^\s*(?:\*\s+)?(kmod-[A-Za-z0-9._+-]+)(?: \(no such package\):)?\s*$""")

    /** apk's `[kernel=6.12.112~…-r1]`, or opkg's `kernel (= 6.6.144~…-r1)`: a module built for another kernel. */
    private val PLAN_KERNEL_DEP = Regex("""(?<![\w-])kernel(?:=| \()""")

    /** A module named anywhere in the failure, apk's `-<version>-r<n>` after it where it prints one. */
    private val PLAN_KMOD = Regex("""kmod-[A-Za-z0-9._+-]+""")
    private val PLAN_KMOD_VERSION = Regex("""-\d[^-]*-r\d+$""")

    // apk says "(1/2) Purging nlbwmon (1.2-r3)"; opkg says "Removing package nlbwmon from root...".
    private val PLAN_REMOVE = Regex("(?:Purging|Removing|Deleting)\\s+(?:package\\s+)?([A-Za-z0-9._+-]+)")

    /**
     * Sections of [Commands.removePlan] → what would actually go. [sizes] comes from the
     * installed list, because a package that is already on the router doesn't need its size
     * looked up again.
     */
    fun removePlan(sections: Map<String, String>, sizes: Map<String, Long?> = emptyMap()): RemovePlan {
        val pm = sections["pm"].orEmpty().trim().ifEmpty { "opkg" }
        val plan = sections["plan"].orEmpty()
        val names = PLAN_REMOVE.findAll(plan).map { it.groupValues[1] }.distinct().toList()
        val problem = when {
            plan.contains("depended upon by", ignoreCase = true) ||
                plan.contains("cannot remove", ignoreCase = true) ||
                plan.contains("would break dependency", ignoreCase = true) ->
                UiText.res(R.string.packages_remove_depended)
            names.isNotEmpty() -> null
            plan.contains("ERROR", ignoreCase = true) ->
                plan.lineSequence().firstOrNull { it.contains("ERROR", ignoreCase = true) }?.trim()?.let { UiText.verbatim(it) }
                    ?: UiText.res(R.string.packages_remove_refused, pm)
            else -> UiText.res(R.string.packages_remove_nothing, pm)
        }
        return RemovePlan(
            packageManager = pm,
            packages = names.map { it to sizes[it] },
            availKb = overlayAvailKb(sections["df"].orEmpty()),
            problem = problem,
        )
    }

    /** `apk info --size` answers in human units; opkg's status file answers in bare bytes. */
    fun packageSize(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return text.toLongOrNull() ?: humanBytes(text)
    }

    // apk joins name and version with the same dash it allows inside names, so the split is
    // anchored on the version: a digit, then anything but a dash, then an optional -rN.
    private val APK_NAME_VERSION = Regex("^(.+)-([0-9][^-]*(?:-r[0-9]+)?)$")

    /** "kmod-nf-conntrack-6.6.63-r1" → name and version; a bare name keeps an empty version. */
    fun splitNameVersion(nameVersion: String): Pair<String, String> {
        val text = nameVersion.trim()
        val m = APK_NAME_VERSION.find(text) ?: return text to ""
        return m.groupValues[1] to m.groupValues[2]
    }

    /**
     * The `installed` section of [Commands.PACKAGES]. apk lines are `<name>-<version>|<size>`
     * because its database is binary and only reports the two joined; opkg lines carry every
     * field separately, including whether the package arrived as somebody else's dependency.
     */
    fun installedPackages(text: String, manager: String): List<RouterPackage> =
        text.lineSequence().mapNotNull { line ->
            if (!line.contains('|')) return@mapNotNull null
            val fields = line.split('|')
            if (manager == "apk") {
                val (name, version) = splitNameVersion(fields[0])
                if (name.isBlank()) return@mapNotNull null
                RouterPackage(name, version, packageSize(fields.getOrElse(1) { "" }))
            } else {
                val name = fields[0].trim()
                if (name.isBlank()) return@mapNotNull null
                RouterPackage(
                    name = name,
                    version = fields.getOrElse(1) { "" }.trim(),
                    sizeBytes = packageSize(fields.getOrElse(2) { "" }),
                    auto = fields.getOrElse(3) { "" }.trim() == "auto",
                )
            }
        }.distinctBy { it.name }.sortedBy { it.name }.toList()

    /**
     * `apk list --upgradable` / `opkg list-upgradable`. [RouterPackage.version] is what is
     * installed now and [RouterPackage.upgradeTo] is what the feed offers.
     */
    fun upgradablePackages(text: String, manager: String): List<RouterPackage> =
        text.lineSequence().mapNotNull { line ->
            val t = line.trim()
            if (t.isEmpty()) return@mapNotNull null
            if (manager == "apk") {
                // "foo-1.2-r3 aarch64 {foo} (GPL-2.0) [upgradable from: foo-1.1-r1]"
                val (name, offered) = splitNameVersion(t.substringBefore(' '))
                if (name.isBlank()) return@mapNotNull null
                val from = Regex("upgradable from:\\s*([^\\]\\s]+)").find(t)?.groupValues?.get(1)
                RouterPackage(
                    name = name,
                    version = from?.let { splitNameVersion(it).second }.orEmpty(),
                    upgradeTo = offered,
                )
            } else {
                // "luci-base - git-23.1 - git-24.2"
                val parts = t.split(" - ").map { it.trim() }
                if (parts.size < 3 || parts[0].contains(' ')) return@mapNotNull null
                RouterPackage(parts[0], parts[1], upgradeTo = parts[2])
            }
        }.distinctBy { it.name }.toList()

    /**
     * Feed search results. apk's list carries no description — the `{...}` field is the
     * source package, not prose — so a search result there is a name, a version and whether
     * it is already on the router.
     */
    fun packageSearchResults(text: String, manager: String): List<RouterPackage> =
        text.lineSequence().mapNotNull { line ->
            val t = line.trim()
            if (t.isEmpty()) return@mapNotNull null
            if (manager == "apk") {
                val (name, version) = splitNameVersion(t.substringBefore(' '))
                if (name.isBlank()) return@mapNotNull null
                RouterPackage(name, version, installed = t.contains("[installed]"))
            } else {
                val parts = t.split(" - ")
                val name = parts[0].trim()
                if (name.isBlank() || name.contains(' ')) return@mapNotNull null
                RouterPackage(
                    name = name,
                    version = parts.getOrElse(1) { "" }.trim(),
                    installed = false,
                    description = parts.drop(2).joinToString(" - ").trim(),
                )
            }
        }.distinctBy { it.name }.toList()

    /** Seconds since the package index was last written; null when no index was found. */
    fun feedAgeSeconds(text: String): Long? =
        text.trim().lines().lastOrNull()?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

    /**
     * The `scripts` section of [Commands.SERVICES]: `name|start|enabled|procd`, one line per
     * executable init script. Nothing here knows whether the service is running — that
     * answer only exists in procd, and [services] is where the two meet.
     */
    fun initScripts(text: String): List<RouterService> =
        text.lineSequence().mapNotNull { line ->
            if (!line.contains('|')) return@mapNotNull null
            val fields = line.split('|')
            val name = fields[0].trim()
            if (name.isBlank()) return@mapNotNull null
            RouterService(
                name = name,
                enabled = fields.getOrElse(2) { "" }.trim() == "enabled",
                procd = fields.getOrElse(3) { "" }.trim() == "procd",
                start = fields.getOrElse(1) { "" }.trim().toIntOrNull(),
            )
        }.distinctBy { it.name }.toList()

    /**
     * `ubus call service list` → name to (running instances, the lowest pid among them).
     *
     * procd drops a service from this table when it stops, so absence is the whole signal
     * for "not running". An instance that procd is still holding but has no pid — killed,
     * or between respawns — is not counted as running.
     *
     * The lowest pid rather than the first one because JSON object keys carry no order: a
     * multi-instance service would otherwise show a different pid on each read.
     */
    fun runningServices(json: String): Map<String, Pair<Int, Int?>> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
        val result = linkedMapOf<String, Pair<Int, Int?>>()
        root.keys().forEach { name ->
            val instances = root.optJSONObject(name)?.optJSONObject("instances") ?: return@forEach
            val pids = mutableListOf<Int>()
            var live = 0
            instances.keys().forEach { key ->
                val instance = instances.optJSONObject(key) ?: return@forEach
                val instancePid = instance.optInt("pid", 0).takeIf { it > 0 }
                if (instancePid == null && !instance.optBoolean("running")) return@forEach
                live++
                instancePid?.let { pids += it }
            }
            if (live > 0) result[name] = live to pids.minOrNull()
        }
        return result
    }

    /** [initScripts] merged with [runningServices] — what the services screen lists. */
    fun services(scripts: String, runningJson: String): List<RouterService> {
        val live = runningServices(runningJson)
        val listed = initScripts(scripts)
        val known = listed.mapTo(mutableSetOf()) { it.name }
        val merged = listed.map { service ->
            val run = live[service.name] ?: return@map service
            // Running under procd settles the question of whether it is procd-managed, even
            // if the script reached that through a library rather than a literal USE_PROCD.
            service.copy(running = true, procd = true, instances = run.first, pid = run.second)
        }
        // procd can carry a service whose init script is gone — a package removed while it
        // was still up. It is running on this router, so it is shown rather than dropped.
        val orphans = live.filterKeys { it !in known }.map { (name, run) ->
            RouterService(name, running = true, procd = true, instances = run.first, pid = run.second)
        }
        return (merged + orphans).sortedBy { it.name }
    }

    /** The `tmp` / `images` / `tool` sections of [Commands.FIRMWARE]. */
    fun firmwareStatus(sections: Map<String, String>): FirmwareStatus = FirmwareStatus(
        tool = sections["tool"].orEmpty().trim().lines().lastOrNull()?.trim().orEmpty()
            .ifEmpty { "none" },
        tmpFreeKb = overlayAvailKb(sections["tmp"].orEmpty()),
        images = stagedImages(sections["images"].orEmpty()),
    )

    /** `path|bytes` per staged image, newest-looking last; empty when nothing is staged. */
    fun stagedImages(text: String): List<Pair<String, Long>> =
        text.lineSequence().mapNotNull { line ->
            val fields = line.trim().split('|')
            if (fields.size < 2) return@mapNotNull null
            val path = fields[0].trim()
            val size = fields[1].trim().toLongOrNull()
            if (path.isBlank() || size == null || size <= 0) null else path to size
        }.distinctBy { it.first }.toList()

    // owut states where it put the image: "Image saved : /tmp/firmware.bin".
    private val SAVED_IMAGE = Regex("[Ii]mage saved\\s*:\\s*(\\S+)")

    /**
     * The image path out of owut's own output, which beats guessing from a directory listing
     * — the file is called `firmware.bin` and nothing about the name says what it is.
     */
    fun savedImagePath(text: String): String? =
        SAVED_IMAGE.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    // Label and value are separated by a run of spaces; the value keeps its own single
    // spaces, because "25.12.5 r33051-f5dae5ece4 (kernel 6.12.94)" is one value.
    private val OWUT_FIELD = Regex("^([A-Za-z][A-Za-z0-9-]*) {2,}(.+)$")

    /**
     * `owut check`. The table becomes fields, everything else becomes a note shown as
     * written — including the verdict line, which the app gates on but does not paraphrase.
     */
    fun upgradeCheck(text: String): UpgradeCheck {
        val fields = linkedMapOf<String, String>()
        val notes = mutableListOf<String>()
        text.lines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach
            val match = OWUT_FIELD.find(trimmed)
            if (match != null) fields[match.groupValues[1]] = match.groupValues[2].trim()
            else notes += trimmed
        }
        return UpgradeCheck(
            fields = fields,
            notes = notes,
            // Match the statement, not the word: "not safe to proceed" contains "safe".
            safe = notes.any { it.contains("is safe to proceed", ignoreCase = true) },
            raw = text.trim(),
        )
    }

    /** First line that looks like a bare sha256, from `sha256sum | cut`. */
    fun sha256(text: String): String? = text.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.length == 64 && it.all { c -> c.isDigit() || c in "abcdefABCDEF" } }
        ?.lowercase()

    /** The byte count a `wc -c` answered with, ignoring anything printed around it. */
    fun byteCount(text: String): Long? = text.lineSequence()
        .map { it.trim() }
        .lastOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
        ?.toLongOrNull()

    /**
     * The SHA256 fingerprint OpenSSH prints: base64 of the digest of the DECODED blob, with
     * the padding dropped. Hashing the base64 text instead would produce a plausible-looking
     * string that matches nothing.
     */
    fun keyFingerprint(blob: String): String = runCatching {
        val raw = java.util.Base64.getDecoder().decode(blob)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(raw)
        "SHA256:" + java.util.Base64.getEncoder().withoutPadding().encodeToString(digest)
    }.getOrElse { "unreadable" }

    /**
     * dropbear's authorized_keys. Blank lines and `#` comments are skipped, and anything
     * that does not parse as a key is dropped rather than shown as a mystery entry.
     */
    fun authorizedKeys(text: String, appLine: String? = null): List<AuthorizedKey> {
        val appBlob = appLine?.let { Commands.parsePublicKey(it)?.second }
        return text.lineSequence().mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@mapNotNull null
            val (type, blob, comment) = Commands.parsePublicKey(trimmed) ?: return@mapNotNull null
            AuthorizedKey(type, blob, comment, isAppKey = appBlob != null && blob == appBlob)
        }.distinctBy { it.blob }.toList()
    }

    /**
     * `uci show dropbear` → whether root can still log in with a password.
     *
     * A switch is read the way OpenWrt's `validate_data` reads a uci bool before dropbear's
     * init script sees it. 1/on/true/yes/enabled is on, 0/off/false/no/disabled is off, and an
     * empty value is skipped, so dropbear's default applies. Any other value fails validation
     * and that dropbear instance does not start, so it is read as off. That keeps the last key
     * from being removed.
     */
    fun dropbearAuth(text: String): DropbearAuth {
        fun flag(option: String): Boolean? {
            val value = Regex("\\.$option='([^']*)'").find(text)?.groupValues?.get(1)
                ?.lowercase() ?: return null
            return when (value) {
                "" -> null
                in UCI_TRUE -> true
                else -> false
            }
        }
        return DropbearAuth(flag("PasswordAuth"), flag("RootPasswordAuth"))
    }

    /** The words uci's `bool` type takes for on. */
    private val UCI_TRUE = setOf("1", "on", "true", "yes", "enabled")

    private val BLOCKED_MAC = Regex("wrtpulse-block-((?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2})")

    /** MACs with a wrtpulse block rule, from grepped `uci show firewall` lines. */
    fun blockedMacs(text: String): Set<String> =
        BLOCKED_MAC.findAll(text).map { it.groupValues[1].lowercase() }.toSet()

    /**
     * The app's pause rules, MAC → `stop_date` as written (`YYYY-MM-DDTHH:MM:SS`, router-local),
     * from `src_mac` and `stop_date` lines of `wrtpulse_pause_*` sections. A section missing
     * either is not a pause the app can time, so it is left out.
     */
    fun pauses(text: String): Map<String, String> {
        val uci = uciShow(text)
        return uci.keys
            .filter { it.endsWith(".src_mac") }
            .mapNotNull { key ->
                val section = key.removeSuffix(".src_mac")
                val mac = uci[key]?.lowercase()?.takeIf { MAC.matches(it) } ?: return@mapNotNull null
                val stop = uci["$section.stop_date"]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                mac to stop
            }
            .toMap()
    }

    private val MAC = Regex("""^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$""")

    /** `uci show network` → the interface section names already in use. */
    /** `uci show network` → every `config route` and `config route6`, in file order. */
    fun staticRoutes(uci: Map<String, String>): List<StaticRoute> = uci.entries
        .filter { (key, type) -> (type == "route" || type == "route6") && key.startsWith("network.") && key.count { it == '.' } == 1 }
        .map { (key, type) ->
            val section = key.removePrefix("network.")
            fun opt(name: String) = uci["network.$section.$name"].orEmpty()
            val ipv6 = type == "route6"
            var target = opt("target")
            // Pre-CIDR configs carry the mask separately; a target with no mask is a host route.
            val netmask = opt("netmask")
            if (!ipv6 && target.isNotEmpty() && !target.contains('/') && netmask.isNotEmpty()) {
                target = "$target/${IpMath.prefixOf(netmask) ?: 32}"
            }
            StaticRoute(
                section = section,
                ipv6 = ipv6,
                target = target,
                gateway = opt("gateway"),
                iface = opt("interface"),
                metric = opt("metric"),
                mtu = opt("mtu"),
                table = opt("table"),
                type = opt("type").ifEmpty { "unicast" },
                onlink = opt("onlink") == "1",
                disabled = opt("disabled") == "1",
                options = uci.keys.filter { it.startsWith("network.$section.") }
                    .map { it.removePrefix("network.$section.") }.toSet(),
            )
        }

    /**
     * `ip -4 route show` / `ip -6 route show` → one [KernelRoute] per line.
     *
     * Lines are `[type] <dst> key value key value …`: `default via 192.168.68.1 dev eth0.2 src
     * 192.168.68.115 metric 10`, `10.20.0.0/16 via 192.168.0.2 dev br-lan`, `unreachable
     * 10.9.0.0/16`, `fe80::/64 dev br-lan proto kernel metric 256 pref medium`. Bare flags
     * (`linkdown`, `onlink`) have no value and are skipped.
     */
    fun kernelRoutes(text: String, ipv6: Boolean): List<KernelRoute> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { line ->
            val tokens = line.split(' ').filter { it.isNotEmpty() }
            var i = 0
            val type = if (tokens[0] in ROUTE_TYPES) tokens[i++] else "unicast"
            val rawDst = tokens.getOrNull(i++) ?: return@mapNotNull null
            val dst = if (rawDst == "default") (if (ipv6) "::/0" else "0.0.0.0/0") else rawDst
            var via = ""; var dev = ""; var proto = ""; var scope = ""; var src = ""; var metric: Int? = null
            while (i < tokens.size) {
                val key = tokens[i]
                val value = tokens.getOrNull(i + 1)
                when (key) {
                    "via" -> via = value.orEmpty()
                    "dev" -> dev = value.orEmpty()
                    "proto" -> proto = value.orEmpty()
                    "scope" -> scope = value.orEmpty()
                    "src" -> src = value.orEmpty()
                    "metric" -> metric = value?.toIntOrNull()
                    "table", "pref", "mtu", "advmss", "hoplimit", "expires", "error" -> Unit
                    else -> { i += 1; continue }   // a bare flag
                }
                i += 2
            }
            KernelRoute(ipv6, dst, via, dev, metric, proto, scope, src, type)
        }
        .toList()

    /** The route kinds `ip route` prints before the destination. */
    val ROUTE_TYPES = setOf("unicast", "local", "broadcast", "multicast", "anycast", "unreachable", "prohibit", "blackhole", "throw", "nat")

    fun networkInterfaces(uci: Map<String, String>): Set<String> = uci.entries
        .filter { (key, value) -> value == "interface" && key.startsWith("network.") && key.count { it == '.' } == 1 }
        .map { it.key.removePrefix("network.") }
        .toSet()

    /** [Commands.PHY_NAMES] → radio section → phy name, for the radios the driver answered for. */
    fun phyNames(text: String): Map<String, String> = text.lineSequence()
        .map { it.trim().split(Regex("\\s+")) }
        .filter { it.size == 2 && it[0].startsWith("radio") && it[1].startsWith("phy") }
        .associate { it[0] to it[1] }

    /**
     * [Commands.PHY_CAPS] → phy name → the channel widths (MHz) it supports.
     *
     * 20 is always there. HT40 is the "HT20/HT40" capability. 80 comes with VHT (or HE on a
     * band that allows it — [ChannelPlan.widths] still applies the band's own ceiling).
     * 160 needs VHT's "Supported Channel Width" to name it, or HE's "HE160" flag; "neither
     * 160 nor 80+80" is how iw says a 2×2 Wave 2 chip tops out at 80.
     */
    fun phyWidths(text: String): Map<String, Set<Int>> {
        val out = LinkedHashMap<String, MutableSet<Int>>()
        var phy: String? = null
        text.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("# ") -> phy = line.removePrefix("# ").trim().also { out[it] = mutableSetOf(20) }
                phy == null -> Unit
                line.contains("HT20/HT40") -> out[phy]!! += 40
                line.startsWith("VHT Capabilities") || line.startsWith("HE PHY Capabilities") ||
                    line.startsWith("EHT PHY") -> out[phy]!! += setOf(40, 80)
                line.startsWith("Supported Channel Width") ->
                    if (!line.contains("neither") && line.contains("160")) out[phy]!! += 160
                line.contains("HE160") -> out[phy]!! += setOf(40, 80, 160)
                line.contains("HE80") -> out[phy]!! += setOf(40, 80)
            }
        }
        return out
    }

    /** `uci show wireless` → structured radios and their wifi-iface sections. */
    fun wireless(uci: Map<String, String>): Pair<List<WifiRadio>, List<WifiNetwork>> {
        val radios = mutableListOf<WifiRadio>()
        val networks = mutableListOf<WifiNetwork>()
        fun opt(section: String, option: String) = uci["wireless.$section.$option"]
        uci.forEach { (key, type) ->
            if (!key.startsWith("wireless.") || key.count { it == '.' } != 1) return@forEach
            val section = key.removePrefix("wireless.")
            when (type) {
                "wifi-device" -> radios += WifiRadio(
                    section = section,
                    band = bandLabel(opt(section, "band").orEmpty(), opt(section, "hwmode").orEmpty()),
                    channel = opt(section, "channel").orEmpty().ifEmpty { "auto" },
                    htmode = opt(section, "htmode").orEmpty(),
                    disabled = opt(section, "disabled") == "1",
                    country = opt(section, "country").orEmpty(),
                    txpower = opt(section, "txpower").orEmpty(),
                    beamform = (WifiRadio.VHT_BEAMFORM + WifiRadio.HE_BEAMFORM)
                        .associateWith { opt(section, it).orEmpty() }
                        .filterValues { it.isNotEmpty() },
                )
                // ap, sta and mesh: adhoc/monitor have no card to draw. A mesh point is kept
                // so the backhaul the mesh screen wrote shows up as a locked row.
                "wifi-iface" -> (opt(section, "mode") ?: "ap").let { mode ->
                    if (mode == "ap" || mode == "sta" || mode == "mesh") networks += WifiNetwork(
                        section = section,
                        device = opt(section, "device").orEmpty(),
                        ssid = opt(section, "ssid").orEmpty(),
                        encryption = opt(section, "encryption").orEmpty().ifEmpty { "none" },
                        key = opt(section, "key").orEmpty(),
                        disabled = opt(section, "disabled") == "1",
                        mode = mode,
                        network = opt(section, "network").orEmpty(),
                        hidden = opt(section, "hidden") == "1",
                        isolate = opt(section, "isolate") == "1",
                        ieee80211r = opt(section, "ieee80211r") == "1",
                        mobilityDomain = opt(section, "mobility_domain").orEmpty(),
                        meshId = opt(section, "mesh_id").orEmpty(),
                        wepKeys = (1..4).mapNotNull { i -> opt(section, "key$i")?.takeIf { it.isNotEmpty() }?.let { i to it } }
                            .toMap(),
                    )
                }
            }
        }
        return radios to networks
    }

    /**
     * `uci show dhcp` → MAC to reserved address, for every `host` section that has both.
     * MACs are lower-cased so they match the ones iwinfo and the lease file report.
     */
    fun dhcpReservations(uci: Map<String, String>): Map<String, String> {
        val result = linkedMapOf<String, String>()
        uci.forEach { (key, value) ->
            if (value != "host" || key.count { it == '.' } != 1) return@forEach
            val section = key.substringAfter('.')
            val mac = uci["dhcp.$section.mac"]?.lowercase()
            val ip = uci["dhcp.$section.ip"]
            if (!mac.isNullOrBlank() && !ip.isNullOrBlank()) result[mac] = ip
        }
        return result
    }

    /** "psk2" → the tag the design shows on the SSID card. */
    fun encryptionLabel(encryption: String): String = when {
        encryption.startsWith("sae-mixed") -> "WPA2/3"
        encryption.startsWith("sae") -> "WPA3-SAE"
        encryption.startsWith("psk-mixed") -> "WPA/WPA2"
        encryption.startsWith("psk2") -> "WPA2-PSK"
        encryption.startsWith("psk") -> "WPA-PSK"
        encryption.startsWith("wpa") -> "WPA-EAP"
        encryption.startsWith("owe") -> "OWE"
        encryption == "none" || encryption.isEmpty() -> "OPEN"
        else -> encryption.uppercase()
    }

    /** `ip neigh show` as full entries — the device matters to tell LAN from WAN neighbours. */
    fun neighEntries(text: String): List<Neigh> = text.lineSequence().mapNotNull { line ->
        val f = line.trim().split(Regex("\\s+"))
        if (f.size < 2) return@mapNotNull null
        val ip = f[0]
        val dev = f.indexOf("dev").let { if (it >= 0 && it + 1 < f.size) f[it + 1] else "" }
        val mac = f.indexOf("lladdr").let { if (it >= 0 && it + 1 < f.size) f[it + 1].lowercase() else return@mapNotNull null }
        Neigh(ip, dev, mac, f.last())
    }.toList()

    /** `ip neigh show` → MAC by IP, so wired clients with no lease still show up. */
    fun neighbours(text: String): Map<String, String> = text.lineSequence().mapNotNull { line ->
        val f = line.trim().split(Regex("\\s+"))
        val ip = f.firstOrNull() ?: return@mapNotNull null
        val idx = f.indexOf("lladdr")
        if (idx == -1 || idx + 1 >= f.size) return@mapNotNull null
        f[idx + 1].lowercase() to ip
    }.toMap()

    /**
     * `iwinfo <iface> assoclist`, prefixed by "# <iface>" lines from [Commands.CLIENTS].
     *
     * Sample:
     *   AA:5C:1E:88:04:2B  -52 dBm / -95 dBm (SNR 43)  0 ms ago
     *       RX: 780.0 MBit/s   1234 Pkts.
     *       TX: 866.7 MBit/s   4321 Pkts.
     */
    fun stations(text: String): List<Station> {
        val stations = mutableListOf<Station>()
        var iface = ""
        var mac: String? = null
        var signal = 0
        var rx = 0.0
        var tx = 0.0
        fun flush() {
            mac?.let { stations += Station(iface, it, signal, rx, tx) }
            mac = null; signal = 0; rx = 0.0; tx = 0.0
        }
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("#") -> { flush(); iface = line.removePrefix("#").trim() }
                MAC_HEAD.containsMatchIn(line) -> {
                    flush()
                    mac = MAC_HEAD.find(line)!!.value.lowercase()
                    signal = Regex("(-?\\d+) dBm").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                }
                // `iw station dump`: `Station <mac> (on <iface>)`, then `signal: -52 [-59, -53] dBm`,
                // `tx bitrate: 7.2 MBit/s …`, `rx bitrate: …`. Same meaning as iwinfo's RX/TX:
                // the rate the AP receives at and sends at.
                line.startsWith("Station ") -> {
                    flush()
                    mac = MAC_ANY.find(line)?.value?.lowercase()
                    Regex("\\(on ([^)]+)\\)").find(line)?.let { iface = it.groupValues[1] }
                }
                line.startsWith("signal:") && mac != null ->
                    signal = Regex("(-?\\d+)").find(line.removePrefix("signal:"))?.groupValues?.get(1)?.toIntOrNull() ?: signal
                line.startsWith("RX:") || line.startsWith("rx bitrate:") -> rx = rateOf(line)
                line.startsWith("TX:") || line.startsWith("tx bitrate:") -> tx = rateOf(line)
            }
        }
        flush()
        return stations
    }

    /** [Commands.WIFI_MACS] → every wireless netdev with its MAC and type. */
    fun iwDevs(text: String): List<IwDev> {
        val out = mutableListOf<IwDev>()
        var name: String? = null
        var mac = ""
        var type = ""
        fun flush() { name?.let { out += IwDev(it, mac, type) }; name = null; mac = ""; type = "" }
        text.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("Interface ") -> { flush(); name = line.removePrefix("Interface ").trim() }
                line.startsWith("addr ") -> mac = line.removePrefix("addr ").trim().lowercase()
                line.startsWith("type ") -> type = line.removePrefix("type ").trim()
            }
        }
        flush()
        return out
    }

    /**
     * [Commands.MESH_PEERS] → the peers of every mesh point. `iw station dump` prints one
     * `Station <mac> (on <iface>)` header per peer, then its `signal:` and `mesh plink:` lines.
     */
    fun meshPeers(text: String): List<MeshPeer> {
        val out = mutableListOf<MeshPeer>()
        var iface = ""
        var mac: String? = null
        var signal: Int? = null
        var established = false
        fun flush() { mac?.let { out += MeshPeer(iface, it, signal, established) }; mac = null; signal = null; established = false }
        text.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("#") -> { flush(); iface = line.removePrefix("#").trim() }
                line.startsWith("Station ") -> {
                    flush()
                    mac = MAC_ANY.find(line)?.value?.lowercase()
                    Regex("\\(on (\\S+)\\)").find(line)?.groupValues?.get(1)?.let { iface = it }
                }
                line.startsWith("signal:") -> signal = Regex("(-?\\d+)").find(line.removePrefix("signal:"))?.value?.toIntOrNull()
                line.startsWith("mesh plink:") -> established = line.removePrefix("mesh plink:").trim().equals("ESTAB", true)
            }
        }
        flush()
        return out
    }

    /** [Commands.pingHosts] output → address to round trip in ms, null when it did not answer. */
    fun pingResults(text: String): Map<String, Double?> = text.lineSequence().mapNotNull { line ->
        val f = line.trim().split(Regex("\\s+"))
        if (f.size < 2 || f[0].isEmpty()) return@mapNotNull null
        f[0] to f[1].toDoubleOrNull()
    }.toMap()

    private fun rateOf(line: String) =
        Regex("([\\d.]+)\\s*MBit/s").find(line)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0

    private val MAC_HEAD = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")

    /** The same, anywhere in the line — iwinfo prints the BSSID after a label. */
    private val MAC_ANY = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")

    // ── Backup & restore ──────────────────────────────────────────────────────

    /**
     * A progress line from `owut download`, as a fraction and as bytes when it says both.
     *
     * The format is not something this app gets to decide, and it has never been read off a
     * real run here — so the parser takes the shapes owut and the fetchers under it are known
     * to print (`45%`, `18.3M/27.9M`, `18.3 / 27.9 MB`, raw byte pairs) and returns null for
     * anything else, which the screen shows as an indeterminate bar rather than a wrong one.
     */
    fun downloadProgress(line: String): Pair<Float?, Pair<Long, Long>?>? {
        val text = line.trim()
        if (text.isEmpty()) return null
        val pair = Regex(
            "([0-9]+(?:\\.[0-9]+)?)\\s*([kKmMgG])?[bB]?\\s*/\\s*([0-9]+(?:\\.[0-9]+)?)\\s*([kKmMgG])?[bB]?"
        ).find(text)
        if (pair != null) {
            // "18.3 / 27.9 MB" states the unit once and means it for both sides; only when
            // each side carries its own is one allowed to differ.
            val doneUnit = pair.groupValues[2].ifEmpty { pair.groupValues[4] }
            val totalUnit = pair.groupValues[4].ifEmpty { pair.groupValues[2] }
            val done = scaleBytes(pair.groupValues[1], doneUnit)
            val total = scaleBytes(pair.groupValues[3], totalUnit)
            if (done != null && total != null && total > 0 && done <= total) {
                return (done.toFloat() / total) to (done to total)
            }
        }
        val percent = Regex("(?<![0-9.])([0-9]{1,3})\\s*%").find(text)
            ?.groupValues?.get(1)?.toIntOrNull()
        if (percent != null && percent in 0..100) return (percent / 100f) to null
        return null
    }

    private fun scaleBytes(number: String, unit: String): Long? {
        val value = number.toDoubleOrNull() ?: return null
        val factor = when (unit.lowercase()) {
            "k" -> 1024.0
            "m" -> 1024.0 * 1024
            "g" -> 1024.0 * 1024 * 1024
            else -> 1.0
        }
        return (value * factor).toLong()
    }

    /**
     * `owut list -f fs-user` → the packages the user installed beyond the default image.
     *
     * One name per line, sometimes with a version after whitespace; header or status lines
     * carry a colon and are skipped. Anything that is not a package name is dropped rather
     * than risked on a command line later.
     */
    fun userPackages(text: String): List<String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.contains(':') }
        // A line is "name" or "name version" and nothing else. One with anything a shell
        // would read is not a package line, whatever its first word looks like.
        .filter { line -> line.all { it.isLetterOrDigit() || it in "._+- ~" } && line.split(' ').size <= 2 }
        .map { it.substringBefore(' ') }
        .filter { Commands.safePackageName(it) }
        .distinct()
        .toList()

    /** `/etc/sysupgrade.conf` → the extra paths, comments and blanks dropped. */
    fun sysupgradeConf(text: String): List<String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .toList()

    /** `sysupgrade -l`: the absolute paths a backup would carry, one per line, sorted. */
    fun backupFileList(text: String): List<String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("/") }
        .distinct()
        .sorted()
        .toList()

    /**
     * `tar -tzf` as the router printed it. Member names come back in archive order; a line
     * from tar or gzip itself ("tar: short read") is a complaint, not a member, and makes the
     * whole listing a failure — an archive the router cannot list is not one it should unpack.
     */
    fun tarListing(text: String): Result<List<String>> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val complaint = lines.firstOrNull { it.startsWith("tar:") || it.startsWith("gzip:") }
        return if (complaint != null) Result.failure(IllegalStateException(complaint))
        else Result.success(lines)
    }

    /**
     * One option out of a uci config FILE — `config <type> ['name']` blocks holding
     * `option <key> '<value>'` lines — as opposed to the `a.b.c='d'` form of `uci show` that
     * [uciShow] reads. Files are what a backup archive contains.
     */
    fun uciFileOption(text: String, sectionType: String, sectionName: String?, option: String): String? {
        var inSection = false
        for (raw in text.lineSequence()) {
            val words = shellWords(raw.trim())
            when (words.firstOrNull()) {
                "config" -> inSection = words.getOrNull(1) == sectionType &&
                    (sectionName == null || words.getOrNull(2) == sectionName)
                "option" -> if (inSection && words.getOrNull(1) == option) return words.getOrNull(2)
            }
        }
        return null
    }

    /** Splits on whitespace, honouring single and double quotes and dropping them. */
    fun shellWords(line: String): List<String> {
        val out = ArrayList<String>()
        val word = StringBuilder()
        var quote: Char? = null
        var inWord = false
        for (c in line) {
            when {
                quote != null -> if (c == quote) quote = null else word.append(c)
                c == '\'' || c == '"' -> { quote = c; inWord = true }
                c.isWhitespace() -> if (inWord) { out += word.toString(); word.setLength(0); inWord = false }
                else -> { word.append(c); inWord = true }
            }
        }
        if (inWord) out += word.toString()
        return out
    }

    // -----------------------------------------------------------------------
    // Internet & WAN gateways
    // -----------------------------------------------------------------------

    /**
     * `ubus call network.interface dump` → every interface, with the facts the WAN screens
     * need. Loopback and anything with no proto is dropped; the caller decides which of the
     * rest count as uplinks.
     */
    fun wanLinks(dumpJson: String): List<WanLink> {
        val root = runCatching { JSONObject(dumpJson) }.getOrNull() ?: return emptyList()
        val list = root.optJSONArray("interface") ?: return emptyList()
        val out = mutableListOf<WanLink>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val name = o.optString("interface")
            if (name.isEmpty() || name == "loopback") continue
            val v4 = o.optJSONArray("ipv4-address")?.optJSONObject(0)
            val routes = o.optJSONArray("route")
            var gateway = ""
            var defaultRoute = false
            if (routes != null) {
                for (r in 0 until routes.length()) {
                    val route = routes.optJSONObject(r) ?: continue
                    if (route.optInt("mask", -1) != 0) continue
                    defaultRoute = true
                    if (route.optString("target") == "0.0.0.0") {
                        gateway = route.optString("nexthop")
                    }
                }
            }
            // The delegated prefix is what an ISP hands over for the LAN to split up, and it
            // is a different field from the interface's own address.
            val pd = o.optJSONArray("ipv6-prefix")?.optJSONObject(0)
            val v6 = o.optJSONArray("ipv6-address")?.optJSONObject(0)
            out += WanLink(
                name = name,
                up = o.optBoolean("up"),
                available = o.optBoolean("available", true),
                proto = o.optString("proto"),
                device = o.optString("l3_device").ifBlank { o.optString("device") },
                uptimeS = o.optLong("uptime", 0),
                address = v4?.optString("address").orEmpty(),
                prefix = v4?.optInt("mask", 0) ?: 0,
                gateway = gateway,
                dns = (0 until (o.optJSONArray("dns-server")?.length() ?: 0))
                    .mapNotNull { o.optJSONArray("dns-server")?.optString(it) }
                    .filter { it.isNotEmpty() },
                v6Prefix = pd?.let { "${it.optString("address")}/${it.optInt("mask")}" }
                    ?.takeIf { !it.startsWith("/") }.orEmpty(),
                v6Address = v6?.let { "${it.optString("address")}/${it.optInt("mask")}" }
                    ?.takeIf { !it.startsWith("/") }.orEmpty(),
                metric = o.optInt("metric", 0),
                hasDefaultRoute = defaultRoute,
            )
        }
        return out
    }

    /** `uci show network` → one interface section as configured. */
    fun wanConfig(uci: Map<String, String>, section: String): WanConfig? {
        if (uci["network.$section"] != "interface") return null
        fun opt(name: String) = uci["network.$section.$name"].orEmpty()
        return WanConfig(
            section = section,
            proto = opt("proto"),
            device = (uci["network.$section.device"] ?: uci["network.$section.ifname"]).orEmpty(),
            metric = opt("metric"),
            mtu = opt("mtu"),
            macaddr = opt("macaddr"),
            username = opt("username"),
            password = opt("password"),
            serviceName = opt("service"),
            keepalive = opt("keepalive"),
            ipaddr = opt("ipaddr").substringBefore('/'),
            netmask = opt("netmask"),
            gateway = opt("gateway"),
            dns = uciList(opt("dns")).flatMap { it.split(' ') }.filter { it.isNotBlank() },
            peerdns = opt("peerdns"),
            reqprefix = opt("reqprefix"),
            disabled = opt("disabled") == "1",
        )
    }

    /** `uci show network` → every `config device` section, named or anonymous. */
    fun netDevices(uci: Map<String, String>): List<NetDevice> = uci.entries
        .filter { it.value == "device" && it.key.count { c -> c == '.' } == 1 }
        .map { (key, _) ->
            val section = key.substringAfter('.')
            NetDevice(
                section = section,
                name = uci["network.$section.name"].orEmpty(),
                type = uci["network.$section.type"].orEmpty(),
                ifname = uciList(uci["network.$section.ifname"].orEmpty())
                    .flatMap { it.split(' ') }.firstOrNull().orEmpty(),
                vid = uci["network.$section.vid"].orEmpty(),
                macaddr = uci["network.$section.macaddr"].orEmpty(),
                mtu = uci["network.$section.mtu"].orEmpty(),
                egressQos = uci["network.$section.egress_qos_mapping"].orEmpty(),
                ports = uciList(uci["network.$section.ports"].orEmpty())
                    .flatMap { it.split(' ') }.filter { it.isNotBlank() },
            )
        }

    /**
     * `ls /lib/netifd/proto` plus `ls /usr/lib/pppd/<version>/` → the protocols this router
     * can actually bring up.
     *
     * The honest test for whether MAP-E or DS-Lite is on offer: netifd can only run a
     * protocol whose handler script is installed, and the package that ships it is what a
     * greyed-out row is really waiting for.
     *
     * The PPP family is the exception. There is no `pppoe.sh`: `ppp.sh` registers pppoe,
     * pptp and pppoa itself, each only when its pppd plugin (`pppoe.so`, `pptp.so`,
     * `pppoatm.so`) is present. Reading the script list alone greyed PPPoE out on a router
     * with ppp-mod-pppoe installed.
     */
    fun protoHandlers(text: String): Set<String> {
        val names = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.contains('/') }.toList()
        val scripts = names.filter { it.endsWith(".sh") }.map { it.removeSuffix(".sh") }
        val plugins = names.filter { it.endsWith(".so") }.map { it.removeSuffix(".so") }
        val ppp = if ("ppp" in scripts) buildList {
            if ("pppoe" in plugins) add("pppoe")
            if ("pptp" in plugins) add("pptp")
            if ("pppoatm" in plugins) add("pppoa")
        } else emptyList()
        return scripts.toSet() + ppp + setOf("static", "dhcp", "none")
    }

    /**
     * `ping -c N` output → loss and average RTT. busybox's, or iputils' once iputils-ping is
     * installed: it goes to /usr/bin, ahead of busybox's /bin, and is then the router's `ping`.
     *
     * Samples:
     *   3 packets transmitted, 3 packets received, 0% packet loss
     *   round-trip min/avg/max = 12.1/14.7/18.2 ms
     *
     *   3 packets transmitted, 2 received, 33.3333% packet loss, time 2003ms
     *   rtt min/avg/max/mdev = 11.802/12.090/12.345/0.224 ms
     */
    fun pingResult(text: String, label: UiText, target: String): PingResult {
        if (text.isBlank()) return PingResult(label, target, 100, null, UiText.res(R.string.wan_ping_no_output))
        // iputils prints loss with %g (33.3333%); cut to a whole number, as busybox's own is.
        val loss = Regex("(\\d+)(?:\\.\\d+)?% packet loss").find(text)?.groupValues?.get(1)?.toIntOrNull()
        // busybox: `round-trip min/avg/max = …`; iputils: `rtt min/avg/max/mdev = …`.
        val avg = Regex("min/avg/max(?:/mdev)? = [0-9.]+/([0-9.]+)/").find(text)?.groupValues?.get(1)?.toDoubleOrNull()
        val error = when {
            text.contains("bad address", true) || text.contains("unknown host", true) ->
                UiText.res(R.string.wan_ping_cannot_resolve)
            PING_LOOKUP_FAILED.containsMatchIn(text) -> UiText.res(R.string.wan_ping_cannot_resolve)
            text.contains("Network unreachable", true) || text.contains("Network is unreachable", true) ->
                UiText.res(R.string.wan_ping_no_route)
            loss == null -> text.trim().lines().lastOrNull()?.take(60)?.let { UiText.verbatim(it) }
                ?: UiText.res(R.string.common_no_reply)
            else -> null
        }
        return PingResult(label, target, loss ?: 100, avg, error)
    }

    /**
     * iputils' ping on a lookup that failed: `ping: <name>: ` and musl's words for it. No such
     * name; no answer from the resolver (or SERVFAIL); any other refusal; no address in the answer.
     */
    private val PING_LOOKUP_FAILED = Regex(
        """(?m)^ping: \S+: (?:Name does not resolve|Try again|Non-recoverable error|Name has no usable address)\s*$""",
    )

    /**
     * One uci option's value split into list items.
     *
     * `uci show` prints a list as `key='a' 'b'` and [uciShow] has already taken the outer
     * pair of quotes off, so what arrives here is `a' 'b`. A value that is genuinely one
     * string containing spaces — swconfig's `ports='0 1 2 5t'` — comes back whole, which is
     * the difference between this and splitting on whitespace.
     */
    fun uciList(value: String): List<String> =
        if (value.isEmpty()) emptyList()
        else value.split("' '").map { it.trim().trim('\'') }.filter { it.isNotEmpty() }

    // -----------------------------------------------------------------------
    // LAN & local network
    // -----------------------------------------------------------------------

    /**
     * [Commands.NETDEVS] → one [NetDev] per line: name, operstate, carrier, speed, MAC, and
     * whether hardware sits behind it. Ports come back in whatever order the kernel lists
     * them; [switchPorts] is what puts them in the order printed on the case.
     */
    fun netdevs(text: String): List<NetDev> = text.lineSequence().mapNotNull { line ->
        val f = line.trim().split(' ').filter { it.isNotEmpty() }
        if (f.size < 6) return@mapNotNull null
        NetDev(
            name = f[0],
            operstate = f[1],
            carrier = f[2] == "1",
            // A down port answers "-", and some drivers answer -1 rather than failing.
            speedMbps = f[3].toIntOrNull()?.takeIf { it > 0 },
            mac = f[4].lowercase().takeIf { it.count { c -> c == ':' } == 5 }.orEmpty(),
            physical = f[5] == "phy",
            wireless = f.getOrNull(6) == "wifi",
        )
    }.toList()

    /**
     * The switch ports in the order the case labels them: the uplink first, then lan1..lanN,
     * then anything else physical. Bridges, VLAN netdevs, wireless and tunnels are dropped —
     * they are not sockets anyone can plug a cable into.
     */
    fun switchPorts(devs: List<NetDev>): List<NetDev> {
        val physical = devs.filter {
            it.physical && !it.wireless && !it.name.startsWith("wlan") && !it.name.contains('.')
        }
        // On a DSA board the sockets are named `wan` and `lan1`..`lanN`, and `eth0` beside
        // them is the conduit to the switch — always up, never something you can plug into,
        // and counting it would make "3 up · 2 down" wrong. On a board with no DSA names,
        // `eth0` and `eth1` really are the ports.
        val named = physical.filter { Regex("^(wan|lan)\\d*$").matches(it.name) }
        return (if (named.isNotEmpty()) named else physical)
        .sortedWith(
            compareBy(
                { if (it.name.startsWith("wan")) 0 else if (it.name.startsWith("lan")) 1 else 2 },
                { it.name.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 },
                { it.name },
            )
        )
    }

    /** `uci show network` → one interface section, or null when the router has no such thing. */
    fun lanNet(uci: Map<String, String>, section: String = "lan"): LanNet? {
        if (uci["network.$section"] != "interface") return null
        val address = uci["network.$section.ipaddr"].orEmpty()
        return LanNet(
            section = section,
            proto = uci["network.$section.proto"].orEmpty(),
            // `option device` is the modern spelling; `ifname` is what older configs carry.
            device = (uci["network.$section.device"] ?: uci["network.$section.ifname"]).orEmpty(),
            ipaddr = address.substringBefore('/'),
            netmask = uci["network.$section.netmask"].orEmpty(),
            cidrPrefix = address.substringAfter('/', "").toIntOrNull()?.takeIf { it in 1..32 },
            gateway = uci["network.$section.gateway"].orEmpty(),
            dns = uciList(uci["network.$section.dns"].orEmpty()).flatMap { it.split(' ') }
                .filter { it.isNotBlank() },
        )
    }

    /** `ubus call network.interface.lan status` → the address the interface actually holds. */
    fun interfaceStatus(json: String): LanLive? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (!o.has("up") && !o.has("device")) return null
        val v4 = o.optJSONArray("ipv4-address")?.optJSONObject(0)
        return LanLive(
            up = o.optBoolean("up"),
            device = o.optString("l3_device").ifBlank { o.optString("device") },
            address = v4?.optString("address").orEmpty(),
            prefix = v4?.optInt("mask", 0) ?: 0,
            uptimeS = o.optLong("uptime", 0),
        )
    }

    /** `uci show dhcp` → every pool, in section order. */
    fun dhcpPools(uci: Map<String, String>): List<DhcpPool> = uci.entries
        .filter { it.value == "dhcp" && it.key.count { c -> c == '.' } == 1 }
        .map { (key, _) ->
            val section = key.substringAfter('.')
            DhcpPool(
                section = section,
                interfaceName = uci["dhcp.$section.interface"].orEmpty().ifBlank { section },
                ignore = uci["dhcp.$section.ignore"] == "1",
                start = uci["dhcp.$section.start"]?.toIntOrNull() ?: 100,
                limit = uci["dhcp.$section.limit"]?.toIntOrNull() ?: 150,
                leasetime = uci["dhcp.$section.leasetime"].orEmpty().ifBlank { "12h" },
                options = uciList(uci["dhcp.$section.dhcp_option"].orEmpty()),
            )
        }

    /**
     * `uci show dhcp` → the static leases. A host section can carry several MACs for one
     * address; the first is the one the row shows, and the rest are left alone rather than
     * silently rewritten.
     */
    fun reservations(uci: Map<String, String>): List<Reservation> = uci.entries
        .filter { it.value == "host" && it.key.count { c -> c == '.' } == 1 }
        .map { (key, _) ->
            val section = key.substringAfter('.')
            Reservation(
                section = section,
                name = uci["dhcp.$section.name"].orEmpty(),
                mac = uciList(uci["dhcp.$section.mac"].orEmpty())
                    .flatMap { it.split(' ') }.firstOrNull()?.lowercase().orEmpty(),
                ip = uci["dhcp.$section.ip"].orEmpty(),
            )
        }
        .filter { it.mac.isNotEmpty() || it.ip.isNotEmpty() }

    /** `lan1:u*` → the port, whether it is tagged, and whether it carries the port's PVID. */
    fun vlanPort(token: String): VlanPort {
        val name = token.substringBefore(':')
        val flags = token.substringAfter(':', "")
        return VlanPort(
            name = name,
            tagged = flags.startsWith("t"),
            pvid = flags.contains('*'),
        )
    }

    /** `uci show network` → the DSA bridge VLANs, lowest id first. */
    fun bridgeVlans(uci: Map<String, String>): List<BridgeVlan> = uci.entries
        .filter { it.value == "bridge-vlan" && it.key.count { c -> c == '.' } == 1 }
        .map { (key, _) ->
            val section = key.substringAfter('.')
            BridgeVlan(
                section = section,
                device = uci["network.$section.device"].orEmpty(),
                vlan = uci["network.$section.vlan"]?.toIntOrNull() ?: 0,
                ports = uciList(uci["network.$section.ports"].orEmpty()).map { vlanPort(it) },
            )
        }
        .sortedBy { it.vlan }

    /**
     * The bridge member that ties the LAN to its switch VLAN on a swconfig board — `eth0.1`.
     *
     * Not `network.lan.device`: that is `br-lan`. The member sits in the bridge's `ports`
     * (a `config device`), or on the interface's legacy `ifname` on pre-bridge configs. Null on
     * a DSA board, whose members are plain socket names with no VLAN suffix.
     */
    fun lanSwitchMember(uci: Map<String, String>, section: String = "lan"): String? {
        val device = uci["network.$section.device"].orEmpty()
        val members = buildList {
            if (device.isNotEmpty()) add(device)
            netDevices(uci).filter { it.name == device }.forEach { addAll(it.ports) }
            addAll(uciList(uci["network.$section.ifname"].orEmpty()).flatMap { it.split(' ') })
        }
        return members.firstOrNull { it.substringAfter('.', "").toIntOrNull() != null }
    }

    /** The VLAN id the LAN rides on a swconfig board, from [lanSwitchMember]. Null on DSA. */
    fun lanSwitchVlan(uci: Map<String, String>, section: String = "lan"): Int? =
        lanSwitchMember(uci, section)?.substringAfter('.')?.toIntOrNull()

    /**
     * The switch ports that are wired to a socket, as far as the config can tell.
     *
     * A chip reports every port it has, and most boards wire only some of them: the Deco M4R's
     * MT7530 has seven, two of which reach the case. Link state is no test either — its
     * port 6 reports "up" with nothing plugged in. What the board's own config puts in a VLAN
     * is the honest list; with no VLANs at all, every non-CPU port is offered.
     */
    fun switchSockets(dev: SwitchDev, vlans: List<SwitchVlan>, board: List<BoardPort> = emptyList()): List<Int> {
        // The board file is the authority when it exists: it lists the ports with a hole
        // behind them, in the order the case does, and nothing else.
        board.filterNot { it.cpu || it.num == dev.cpuPort }.takeIf { it.isNotEmpty() }?.let { return it.map { p -> p.num } }
        val count = if (dev.ports > 0) dev.ports else 6
        val all = (0 until count).filter { it != dev.cpuPort }
        // Match VLANs to this chip by name; a config whose VLANs name a chip differently
        // (one chip, renamed) still gets its ports read rather than none.
        val own = vlans.filter { it.device == dev.name }.ifEmpty { vlans }
        val configured = own
            .flatMap { swPorts(it.ports) }
            .map { it.port }
            .filter { it != dev.cpuPort }
            .distinct()
        return if (configured.isEmpty()) all else configured.sorted()
    }

    /**
     * `jsonfilter -i /etc/board.json -e '@.switch'` → each chip's ports as the board names
     * them, keyed by chip. Empty when the board has no switch block — a DSA board, or a
     * swconfig board whose port layout nobody wrote down — and then the chip's own numbering
     * is all there is.
     */
    fun boardSwitchPorts(json: String): Map<String, List<BoardPort>> {
        val root = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return emptyMap()
        val out = linkedMapOf<String, List<BoardPort>>()
        root.keys().forEach { chip ->
            val ports = root.optJSONObject(chip)?.optJSONArray("ports") ?: return@forEach
            out[chip] = (0 until ports.length()).mapNotNull { i ->
                val p = ports.optJSONObject(i) ?: return@mapNotNull null
                if (!p.has("num")) return@mapNotNull null
                BoardPort(
                    num = p.optInt("num"),
                    role = p.optString("role").takeIf { it.isNotEmpty() },
                    index = if (p.has("index")) p.optInt("index") else null,
                    device = p.optString("device").takeIf { it.isNotEmpty() },
                )
            }
        }
        return out
    }

    /** `uci show network` → swconfig VLANs, which the app reads and never writes. */
    fun switchVlans(uci: Map<String, String>): List<SwitchVlan> = uci.entries
        .filter { it.value == "switch_vlan" && it.key.count { c -> c == '.' } == 1 }
        .map { (key, _) ->
            val section = key.substringAfter('.')
            SwitchVlan(
                section = section,
                device = uci["network.$section.device"].orEmpty(),
                vlan = (uci["network.$section.vlan"] ?: uci["network.$section.vid"])
                    ?.toIntOrNull() ?: 0,
                ports = uci["network.$section.ports"].orEmpty(),
            )
        }
        .sortedBy { it.vlan }

    // -----------------------------------------------------------------------
    // swconfig — the pre-DSA switch chip
    // -----------------------------------------------------------------------

    /**
     * [Commands.SWCONFIG] → one [SwitchDev] per chip.
     *
     * The section holds `swconfig list` followed by a `# <dev>` line and that device's `help`
     * and `show` output, so the split is on those markers.
     */
    fun switchDevs(text: String): List<SwitchDev> {
        if (text.isBlank()) return emptyList()
        val blocks = linkedMapOf<String, StringBuilder>()
        var current: StringBuilder? = null
        text.lineSequence().forEach { line ->
            val marker = line.trim().removePrefix("# ").trim()
            if (line.trimStart().startsWith("# ") && marker.isNotEmpty()) {
                current = StringBuilder().also { blocks[marker] = it }
            } else {
                current?.append(line)?.append('\n')
            }
        }
        return blocks.map { (name, body) -> switchDev(name, body.toString()) }
    }

    /**
     * One chip's `help` + `show` output.
     *
     * The header line reads
     *   `switch0: mdio.0(MediaTek MT7530 V1), ports: 7 (cpu @ 6), vlans: 4095`
     * and the rest is `Port N:` blocks with a `link:` line each, then `VLAN N:` blocks.
     */
    fun switchDev(name: String, text: String): SwitchDev {
        val header = Regex("ports:\\s*(\\d+)(?:\\s*\\(cpu @ (\\d+)\\))?").find(text)
        val model = Regex("^\\S+:\\s*(.+?),\\s*ports:", RegexOption.MULTILINE)
            .find(text)?.groupValues?.get(1).orEmpty()
        val links = mutableMapOf<Int, SwitchLink>()
        Regex("link:\\s*port:(\\d+)\\s+link:(up|down)([^\\n]*)").findAll(text).forEach { match ->
            val port = match.groupValues[1].toIntOrNull() ?: return@forEach
            val rest = match.groupValues[3]
            links[port] = SwitchLink(
                port = port,
                up = match.groupValues[2] == "up",
                speedMbps = Regex("speed:(\\d+)base").find(rest)?.groupValues?.get(1)?.toIntOrNull(),
                duplex = rest.contains("full-duplex"),
            )
        }
        val liveVlans = mutableMapOf<Int, String>()
        var vlan: Int? = null
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            Regex("^VLAN (\\d+):").find(trimmed)?.let { vlan = it.groupValues[1].toIntOrNull() }
            if (trimmed.startsWith("ports:")) {
                vlan?.let { liveVlans[it] = trimmed.removePrefix("ports:").trim() }
            }
        }
        return SwitchDev(
            name = name,
            ports = header?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            cpuPort = header?.groupValues?.get(2)?.toIntOrNull(),
            model = model,
            links = links,
            liveVlans = liveVlans,
        )
    }

    /** `'3 5 0t'` → the ports and their tagging, in the order the chip lists them. */
    fun swPorts(value: String): List<SwPort> = value.trim()
        .split(' ', '\t', '\n')
        .mapNotNull { token ->
            val text = token.trim()
            if (text.isEmpty()) return@mapNotNull null
            val tagged = text.endsWith("t")
            val port = text.removeSuffix("t").removeSuffix("*").toIntOrNull() ?: return@mapNotNull null
            SwPort(port, tagged)
        }

    /** The `ports` option a swconfig VLAN carries, lowest port first. */
    fun swPortsValue(ports: List<SwPort>): String =
        ports.sortedBy { it.port }.joinToString(" ") { it.token() }

    /**
     * `12h` / `1d` / `infinite` → seconds, for the lease-time chips. Null when dnsmasq would
     * read it as something the app does not model.
     */
    fun leaseSeconds(value: String): Long? {
        val text = value.trim().lowercase()
        if (text == "infinite") return Long.MAX_VALUE
        val unit = text.lastOrNull() ?: return null
        val number = text.dropLast(if (unit.isDigit()) 0 else 1).toLongOrNull() ?: return null
        return when {
            unit.isDigit() -> number
            unit == 's' -> number
            unit == 'm' -> number * 60
            unit == 'h' -> number * 3600
            unit == 'd' -> number * 86400
            unit == 'w' -> number * 604800
            else -> null
        }
    }

    // -----------------------------------------------------------------------
    // Firewall
    // -----------------------------------------------------------------------

    /** `config zone` — a named group of networks with one policy per direction. */
    data class FwZone(
        /** The uci section: `@zone[1]` or a named one. */
        val section: String,
        val name: String,
        val networks: List<String>,
        val input: String,
        val output: String,
        val forward: String,
        val masq: Boolean,
        val mtuFix: Boolean,
    )

    /**
     * `config redirect` with target DNAT — a port forward, or part of the DMZ: one of the app's
     * own [dmzSection]s, or one written by hand that names no port.
     */
    data class FwForward(
        val section: String,
        val name: String,
        val src: String,
        val dest: String,
        val proto: String,
        /** The port the world knocks on. Empty means every port — that is a DMZ. */
        val srcPort: String,
        val destIp: String,
        /** Empty means the same as [srcPort]. */
        val destPort: String,
        val enabled: Boolean,
    ) {
        val isDmz: Boolean get() = DMZ_SECTION.matches(section) || (srcPort.isEmpty() && destIp.isNotEmpty())

        companion object {
            /**
             * The app's DMZ redirects, `wrtpulse_dmz_1` up. fw4 takes one port range per
             * redirect, so a DMZ with exceptions is one redirect per range around them — each
             * with a `src_dport`, which is why the name is what marks them as the DMZ.
             */
            fun dmzSection(n: Int) = "wrtpulse_dmz_$n"

            private val DMZ_SECTION = Regex("""^wrtpulse_dmz_\d+$""")
        }
    }

    /** `config rule` — a traffic rule, with fw4's optional schedule. */
    data class FwRule(
        val section: String,
        val name: String,
        val src: String,
        val dest: String,
        val proto: String,
        val srcIp: String,
        val destIp: String,
        val destPort: String,
        val target: String,
        val enabled: Boolean,
        val weekdays: List<String>,
        val startTime: String,
        val stopTime: String,
        val family: String,
    ) {
        val scheduled: Boolean get() = weekdays.isNotEmpty() || startTime.isNotEmpty() || stopTime.isNotEmpty()
    }

    /** `config forwarding` — permission for one zone to reach another. */
    data class FwForwarding(val section: String, val src: String, val dest: String)

    /** `config defaults`. */
    data class FwDefaults(
        val section: String = "@defaults[0]",
        val input: String = "REJECT",
        val output: String = "ACCEPT",
        val forward: String = "REJECT",
        val synFlood: Boolean = false,
        val dropInvalid: Boolean = false,
        /**
         * Software flow offloading: established connections skip the full firewall walk.
         * The single biggest NAT throughput win on a small CPU — measured on a 775 MHz MIPS
         * core as softirq dropping from 64% to 21% at the same rate.
         */
        val flowOffloading: Boolean = false,
        /** Hardware offloading; only some switch/NPU silicon (MT7621, Filogic) honours it. */
        val flowOffloadingHw: Boolean = false,
    )

    data class FirewallConfig(
        val defaults: FwDefaults = FwDefaults(),
        val zones: List<FwZone> = emptyList(),
        val forwards: List<FwForward> = emptyList(),
        val rules: List<FwRule> = emptyList(),
        val forwardings: List<FwForwarding> = emptyList(),
    )

    /** What is running: fw4 or fw3, whether the service is up, and when it last loaded. */
    data class FwEngine(
        val running: Boolean,
        val engine: String,
        /** Seconds since the last reload, when the state file says. */
        val reloadedAgoSec: Long?,
        /** The kernel has the flow-table module, so `flow_offloading` would do something. */
        val flowOffload: Boolean = false,
        /** The SoC has an offload engine the flow table can use — MT7621 and MediaTek Filogic. */
        val hwOffload: Boolean = false,
    )

    private fun uciBool(value: String?): Boolean = value == "1" || value == "true" || value == "yes" || value == "on"

    /**
     * `uci show firewall` → the config as typed sections.
     *
     * Section order is kept: fw4 evaluates rules top to bottom and the screen has to show
     * them in the order they fire. A section missing a `name` is shown by its section id
     * rather than dropped — an unnamed rule still rejects packets.
     */
    fun firewallConfig(uci: Map<String, String>): FirewallConfig {
        // Section lines are `firewall.<section>=<type>` — exactly one dot.
        val sections = uci.entries
            .filter { it.key.startsWith("firewall.") && it.key.count { c -> c == '.' } == 1 }
            .map { it.key.removePrefix("firewall.") to it.value }
        fun opt(section: String, option: String) = uci["firewall.$section.$option"]
        fun list(section: String, option: String) = uciList(opt(section, option).orEmpty())
        var defaults = FwDefaults()
        val zones = mutableListOf<FwZone>()
        val forwards = mutableListOf<FwForward>()
        val rules = mutableListOf<FwRule>()
        val forwardings = mutableListOf<FwForwarding>()
        for ((section, type) in sections) {
            when (type) {
                "defaults" -> defaults = FwDefaults(
                    section = section,
                    input = opt(section, "input") ?: "REJECT",
                    output = opt(section, "output") ?: "ACCEPT",
                    forward = opt(section, "forward") ?: "REJECT",
                    synFlood = uciBool(opt(section, "syn_flood")),
                    dropInvalid = uciBool(opt(section, "drop_invalid")),
                    flowOffloading = uciBool(opt(section, "flow_offloading")),
                    flowOffloadingHw = uciBool(opt(section, "flow_offloading_hw")),
                )
                "zone" -> zones += FwZone(
                    section = section,
                    name = opt(section, "name").orEmpty(),
                    networks = list(section, "network"),
                    input = opt(section, "input") ?: defaults.input,
                    output = opt(section, "output") ?: defaults.output,
                    forward = opt(section, "forward") ?: defaults.forward,
                    masq = uciBool(opt(section, "masq")),
                    mtuFix = uciBool(opt(section, "mtu_fix")),
                )
                "redirect" -> if ((opt(section, "target") ?: "DNAT").equals("DNAT", ignoreCase = true)) {
                    forwards += FwForward(
                        section = section,
                        name = opt(section, "name").orEmpty(),
                        src = opt(section, "src").orEmpty(),
                        dest = opt(section, "dest").orEmpty(),
                        proto = opt(section, "proto") ?: "tcp udp",
                        srcPort = opt(section, "src_dport").orEmpty(),
                        destIp = opt(section, "dest_ip").orEmpty(),
                        destPort = opt(section, "dest_port").orEmpty(),
                        enabled = opt(section, "enabled")?.let(::uciBool) ?: true,
                    )
                }
                "rule" -> rules += FwRule(
                    section = section,
                    name = opt(section, "name").orEmpty(),
                    src = opt(section, "src").orEmpty(),
                    dest = opt(section, "dest").orEmpty(),
                    proto = opt(section, "proto").orEmpty(),
                    srcIp = list(section, "src_ip").joinToString(" "),
                    destIp = list(section, "dest_ip").joinToString(" "),
                    destPort = opt(section, "dest_port").orEmpty(),
                    target = opt(section, "target") ?: "DROP",
                    enabled = opt(section, "enabled")?.let(::uciBool) ?: true,
                    // Either a list or one space-joined string, depending on who wrote it.
                    weekdays = list(section, "weekdays").flatMap { it.split(' ') }.filter { it.isNotEmpty() },
                    startTime = opt(section, "start_time").orEmpty(),
                    stopTime = opt(section, "stop_time").orEmpty(),
                    family = opt(section, "family").orEmpty(),
                )
                "forwarding" -> forwardings += FwForwarding(
                    section = section,
                    src = opt(section, "src").orEmpty(),
                    dest = opt(section, "dest").orEmpty(),
                )
            }
        }
        return FirewallConfig(defaults, zones, forwards, rules, forwardings)
    }

    /**
     * The `service`, `engine`, `active`, `reloaded` and `now` sections of [Commands.FIREWALL_STATE].
     *
     * Running means a ruleset is loaded. procd's "running" is accepted too, but fw4 never
     * says it — the script exits once the rules are in — so on its own it would read as a
     * stopped firewall on every fw4 router.
     */
    fun firewallEngine(parts: Map<String, String>): FwEngine {
        val service = parts["service"].orEmpty()
        val running = parts["active"].orEmpty().trim() == "active" ||
            service.contains("\"running\": true") || service.contains("\"running\":true")
        val engine = parts["engine"].orEmpty().trim().ifEmpty { "fw3" }
        val reloaded = parts["reloaded"]?.trim()?.toLongOrNull()
        val now = parts["now"]?.trim()?.toLongOrNull()
        val offload = parts["offload"].orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        val target = offload.firstOrNull { it != "software" }.orEmpty()
        return FwEngine(
            running = running,
            engine = engine,
            reloadedAgoSec = if (reloaded != null && now != null && now >= reloaded) now - reloaded else null,
            flowOffload = "software" in offload,
            hwOffload = hardwareOffloadTargets.any { target.startsWith(it) },
        )
    }

    /** OpenWrt targets whose SoC can offload flows in hardware. */
    private val hardwareOffloadTargets = listOf("ramips/mt7621", "mediatek/")

    /**
     * [Commands.PHY_CAPS] → phy name → whether it can beamform at all. iw lists
     * "SU Beamformer" / "MU Beamformer" under a radio's VHT (or HE) capabilities; a radio
     * without either — every 2.4 GHz-only ath9k, say — has no switch worth showing.
     */
    fun phyBeamforming(text: String): Map<String, Boolean> {
        val out = LinkedHashMap<String, Boolean>()
        var phy: String? = null
        text.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("# ") -> phy = line.removePrefix("# ").trim().also { out[it] = false }
                phy != null && (line == "SU Beamformer" || line == "MU Beamformer") -> out[phy!!] = true
            }
        }
        return out
    }

    /**
     * `netstat -tln` addresses → the ports the router itself listens on. A forward that takes
     * one of these steals it from the router — port 22 being the one that locks the app out.
     */
    fun listeningPorts(text: String): Set<Int> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { it.substringAfterLast(':').toIntOrNull() }
        .toSet()

    /** `21:00` → minutes since midnight, or null for anything that is not HH:MM. */
    fun clockMinutes(text: String): Int? {
        val m = Regex("^(\\d{1,2}):(\\d{2})(?::\\d{2})?$").find(text.trim()) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        return if (h in 0..23 && min in 0..59) h * 60 + min else null
    }

    /**
     * What a factory reset takes with it, read from the config before it is erased.
     *
     * Counts rather than contents: the screen has to be honest about the scale of the loss
     * without turning into a config dump nobody reads at the moment they are least able to.
     */
    data class ResetSummary(
        val ssids: List<String> = emptyList(),
        val lanAddress: String? = null,
        val wanProto: String? = null,
        val forwards: Int = 0,
        val rules: Int = 0,
        val reservations: Int = 0,
        val packages: List<String> = emptyList(),
    )

    /** Sections of [Commands.RESET_SUMMARY] → what the reset erases. */
    fun resetSummary(parts: Map<String, String>): ResetSummary {
        val wireless = uciShow(parts["wireless"].orEmpty())
        val network = uciShow(parts["network"].orEmpty())
        val firewall = uciShow(parts["firewall"].orEmpty())
        val dhcp = uciShow(parts["dhcp"].orEmpty())
        // A disabled radio's SSID still disappears, so it is still a loss worth naming.
        val ssids = wireless.entries
            .filter { it.key.endsWith(".ssid") }
            .map { it.value }
            .filter { it.isNotBlank() }
            .distinct()
        return ResetSummary(
            ssids = ssids,
            // The address may be held as a CIDR, the same shape the LAN screen handles.
            lanAddress = network["network.lan.ipaddr"]?.substringBefore('/')?.takeIf { it.isNotBlank() },
            wanProto = network["network.wan.proto"]?.takeIf { it.isNotBlank() },
            forwards = firewall.values.count { it == "redirect" },
            rules = firewall.values.count { it == "rule" },
            // Named and anonymous host sections both, but only the section lines themselves.
            reservations = dhcp.entries.count { it.value == "host" && it.key.count { c -> c == '.' } == 1 },
            packages = userPackages(parts["packages"].orEmpty()),
        )
    }

    // -----------------------------------------------------------------------
    // LEDs
    // -----------------------------------------------------------------------

    private val SPACES = Regex("\\s+")

    /** [Commands.LEDS] `leds` section: one tab-separated line per /sys/class/leds entry. */
    fun leds(text: String): List<RouterLed> = text.lineSequence().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size < 4 || f[0].isBlank()) return@mapNotNull null
        val words = f[3].trim().split(SPACES).filter { it.isNotEmpty() }
        RouterLed(
            sysfs = f[0].trim(),
            maxBrightness = f[1].trim().toIntOrNull() ?: 1,
            brightness = f[2].trim().toIntOrNull() ?: 0,
            triggers = words.map { it.trim('[', ']') },
            trigger = words.firstOrNull { it.startsWith("[") }?.trim('[', ']') ?: "none",
            channels = f.getOrNull(4)?.trim()?.split(SPACES)?.filter { it.isNotEmpty() }.orEmpty(),
            intensity = f.getOrNull(5)?.trim()?.split(SPACES)?.mapNotNull { it.toIntOrNull() }.orEmpty(),
        )
    }.toList()

    /** [Commands.LEDS] `dt` section: `sysfs \t default-trigger \t default-state` per device-tree LED. */
    fun ledDtDefaults(text: String): List<LedDtDefault> = text.lineSequence().mapNotNull { line ->
        val f = line.split('\t')
        if (f[0].isBlank()) return@mapNotNull null
        LedDtDefault(
            sysfs = f[0].trim(),
            trigger = f.getOrNull(1)?.trim()?.ifEmpty { null },
            defaultOn = when (f.getOrNull(2)?.trim()) { "on" -> true; "off" -> false; else -> null },
        )
    }.toList()

    /** The `config led` sections of `uci show system`, anonymous or named. */
    fun ledSections(uci: Map<String, String>): List<LedSection> {
        val out = mutableListOf<LedSection>()
        uci.forEach { (key, value) ->
            if (value != "led" || !key.startsWith("system.") || key.count { it == '.' } != 1) return@forEach
            val s = key.substringAfter('.')
            fun opt(o: String) = uci["system.$s.$o"]?.ifEmpty { null }
            val sysfs = opt("sysfs") ?: return@forEach
            out += LedSection(
                section = s,
                name = opt("name") ?: sysfs,
                sysfs = sysfs,
                trigger = opt("trigger") ?: "none",
                default = opt("default")?.let { uciBool(it) },
                dev = opt("dev"),
                mode = uciList(opt("mode").orEmpty()).flatMap { it.split(' ') }.filter { it.isNotEmpty() },
                delayOn = opt("delayon")?.toIntOrNull(),
                delayOff = opt("delayoff")?.toIntOrNull(),
                brightness = opt("brightness")?.toIntOrNull(),
            )
        }
        return out
    }

    /** [Commands.LEDWATCH_STATE]'s answer: flag words, the current state, and the script header. */
    fun ledwatchState(text: String): LedwatchState {
        val lines = text.lines().map { it.trim() }
        val states = linkedMapOf<String, Map<String, LedLevel>>()
        var version: Int? = null
        var interval: Int? = null
        var down: Int? = null
        for (l in lines) {
            when {
                l.startsWith("# wrtpulse-ledwatch v") -> version = l.removePrefix("# wrtpulse-ledwatch v").trim().toIntOrNull()
                l.startsWith("# state ") -> {
                    val rest = l.removePrefix("# state ").trim()
                    val name = rest.substringBefore(' ')
                    if (name.isNotEmpty()) states[name] = LedOps.decodeLevels(rest.substringAfter(' ', ""))
                }
                l.startsWith("# interval ") -> interval = l.removePrefix("# interval ").trim().toIntOrNull()
                l.startsWith("# downafter ") -> down = l.removePrefix("# downafter ").trim().toIntOrNull()
            }
        }
        return LedwatchState(
            installed = "installed" in lines,
            enabled = "enabled" in lines,
            running = "running" in lines,
            version = version,
            states = states,
            intervalS = interval,
            downAfter = down,
            current = lines.firstOrNull { it.startsWith("current ") }?.removePrefix("current ")?.trim()?.ifEmpty { null },
            legacy = "legacy" in lines,
        )
    }

    /**
     * `uci show wireless` → flat key/value map, quotes stripped.
     * e.g. wireless.@wifi-iface[0].ssid='Casa'
     *
     * uci prints a `'` inside a value as `'\''` (close the quote, an escaped quote, open it
     * again), so `ssid='Bob'\''s Net'` is the name `Bob's Net`; that escape is undone here.
     */
    fun uciShow(text: String): Map<String, String> = text.lineSequence().mapNotNull { line ->
        val idx = line.indexOf('=')
        if (idx <= 0) return@mapNotNull null
        val key = line.substring(0, idx).trim()
        val value = line.substring(idx + 1).trim().removeSurrounding("'").replace("'\\''", "'")
        key to value
    }.toMap()

    // -----------------------------------------------------------------------
    // Diagnostics (System › Diagnostics)
    // -----------------------------------------------------------------------

    /** [Commands.DIAG_PROBE] → which tools the router has, whether IPv6 routes out, its interfaces. */
    fun diagProbe(output: String): DiagProbe {
        val s = sections(output)
        return DiagProbe(
            tools = s["tools"].orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
            // A default route is what "IPv6 is up" means here: an address alone reaches nothing.
            ipv6Up = s["v6"].orEmpty().lineSequence().any { it.trim().startsWith("default") },
            links = wanLinks(s["dump"].orEmpty().ifBlank { "{}" }),
            // `ping from iputils 20250605`; busybox's ping prints nothing to stdout for -V.
            iputilsPing = s["ping"].orEmpty().contains("iputils"),
        )
    }

    private val PING_SEQ = Regex("""\b(icmp_)?seq=(\d+)""")
    private val PING_TIME = Regex("""\btime[=<]([0-9]+(?:\.[0-9]+)?) ?ms""")

    /**
     * One echo reply: `64 bytes from 1.1.1.1: seq=0 ttl=57 time=12.345 ms` from busybox, or
     * `... icmp_seq=1 ttl=57 time=12.3 ms` from iputils, which counts from 1 — normalised to 0
     * here so loss is counted the same way for both.
     */
    fun pingReply(line: String): PingReply? {
        if (!line.contains(" from ")) return null
        val seq = PING_SEQ.find(line) ?: return null
        val time = PING_TIME.find(line) ?: return null
        val base = if (seq.groupValues[1].isNotEmpty()) 1 else 0
        val n = seq.groupValues[2].toIntOrNull() ?: return null
        return PingReply(
            seq = (n - base).coerceAtLeast(0),
            timeMs = time.groupValues[1].toDoubleOrNull() ?: return null,
            duplicate = line.contains("DUP!"),
        )
    }

    private val PING_COUNTS = Regex("""(\d+) packets transmitted, (\d+) (?:packets )?received""")
    private val PING_LOSS = Regex("""(\d+)(?:\.\d+)?% packet loss""")

    /** `5 packets transmitted, 4 packets received, 20% packet loss` (iputils drops the second "packets"). */
    fun pingSummary(line: String): PingSummary? {
        val counts = PING_COUNTS.find(line) ?: return null
        val loss = PING_LOSS.find(line) ?: return null
        return PingSummary(
            transmitted = counts.groupValues[1].toIntOrNull() ?: return null,
            received = counts.groupValues[2].toIntOrNull() ?: return null,
            lossPct = loss.groupValues[1].toIntOrNull() ?: return null,
        )
    }

    /**
     * A hop line of busybox traceroute (` 2  10.20.0.1  5.101 ms`, ` 3  *`) or of tracepath
     * (` 2:  2001:db8:1::1  8.120ms`, ` 4?: …` when it can't tell which probe came back,
     * ` 3:  no reply`). tracepath's ` 1?: [LOCALHOST]  pmtu 1500` is its own MTU, not a hop.
     */
    private val TRACE_HOP = Regex("""^\s*(\d+)(?:\??:)?\s+(?!\[LOCALHOST])\S""")

    /**
     * How many hops a traceroute or tracepath run has printed. tracepath prints a hop once per
     * probe that came back, and again after a path MTU drop, so each number counts once.
     */
    fun traceHops(lines: List<String>): Int =
        lines.mapNotNullTo(HashSet()) { TRACE_HOP.find(it)?.groupValues?.get(1)?.toIntOrNull() }.size

    /** The PID line [Commands.diagRun] prints before the tool starts. Digits only, or nothing. */
    fun diagPid(line: String): Int? {
        val prefix = "${Commands.SECTION} pid "
        if (!line.startsWith(prefix)) return null
        val digits = line.removePrefix(prefix).trim()
        if (digits.isEmpty() || digits.length > 9 || digits.any { it !in '0'..'9' }) return null
        return digits.toInt().takeIf { it > 1 }
    }

    // -----------------------------------------------------------------------
    // Time (System › Time)
    // -----------------------------------------------------------------------

    private val ROUTER_LOCAL = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$""")
    private val NUMERIC_OFFSET = Regex("""^[+-]\d{4}$""")

    /** [Commands.ROUTER_DATE]'s line → its fields; null when any of the first three is not what `date` prints. */
    fun routerDate(text: String): RouterDate? {
        val f = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.split(Regex("\\s+")) ?: return null
        if (f.size < 3) return null
        val epoch = f[0].toLongOrNull() ?: return null
        if (!ROUTER_LOCAL.matches(f[1]) || !NUMERIC_OFFSET.matches(f[2])) return null
        return RouterDate(epoch, f[1], f[2], f.drop(3).joinToString(" "))
    }

    /**
     * [Commands.TIME_STATE]'s zone sections. `uci show` names the section `@system[0]` or by
     * its `cfgXXXX` id depending on the build, so options are matched by their last part.
     */
    fun zoneSettings(s: Map<String, String>): ZoneSettings {
        val uci = uciShow(s["system"].orEmpty())
        fun option(name: String) = uci.entries.firstOrNull { it.key.substringAfterLast('.') == name && it.key.count { c -> c == '.' } == 2 }
            ?.value?.trim()?.ifEmpty { null }
        return ZoneSettings(
            zonename = option("zonename")?.replace(' ', '_'),
            timezone = option("timezone"),
            tmpTz = s["tz"]?.trim()?.ifEmpty { null },
            localtime = s["localtime"]?.trim()?.ifEmpty { null },
        )
    }

    /**
     * `uci show firewall` lines → the rule, redirect and nat sections that set a time option, in
     * file order. Takes [Commands.FIREWALL_TIMES]' filtered lines or the whole package; a
     * section is known by its type line (`firewall.@rule[2]=rule` or `firewall.name=rule`).
     */
    fun timedRules(text: String): List<TimedRule> {
        val types = linkedMapOf<String, String>()
        val names = mutableMapOf<String, String>()
        val times = mutableMapOf<String, MutableMap<String, String>>()
        text.lineSequence().forEach { line ->
            val eq = line.indexOf('=')
            if (eq <= 0 || !line.startsWith("firewall.")) return@forEach
            val key = line.substring("firewall.".length, eq)
            val value = line.substring(eq + 1).trim().removeSurrounding("'")
            val dot = key.indexOf('.')
            if (dot < 0) {
                if (value in FirewallTime.TYPES) types[key] = value
                return@forEach
            }
            val section = key.substring(0, dot)
            val option = key.substring(dot + 1)
            when {
                option == "name" -> names[section] = value
                option in FirewallTime.OPTIONS && value.isNotEmpty() -> times.getOrPut(section) { linkedMapOf() }[option] = value
            }
        }
        return types.mapNotNull { (section, type) ->
            val options = times[section]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            TimedRule(section, type, names[section], options)
        }
    }

    private val LIVE_PAUSE = Regex("""wrtpulse-pause-((?:[0-9a-f]{2}:){5}[0-9a-f]{2})\b""")
    private val LIVE_END = Regex("""meta time <= "([^"]+)"""")

    /**
     * `nft list table inet fw4` lines → MAC → the end each pause rule carries live, as nft
     * prints it: `2026-12-02 22:00:00`, in the zone of the process that listed it.
     */
    fun livePauseEnds(text: String): Map<String, String> = text.lineSequence().mapNotNull { line ->
        val mac = LIVE_PAUSE.find(line)?.groupValues?.get(1) ?: return@mapNotNull null
        val end = LIVE_END.find(line)?.groupValues?.get(1) ?: return@mapNotNull null
        mac to end
    }.toMap()

    // -----------------------------------------------------------------------
    // Bedtime schedules (Clients › Schedule)
    // -----------------------------------------------------------------------

    /**
     * `uci show firewall` lines → each client's bedtime windows and rules, by MAC. A section is
     * one of the app's when its name says so ([Schedules.parseSection]) and its `src_mac`, if
     * set, is the MAC the name carries; the label is read from `name`, never the identity. A
     * window reads from its `a` rule, its end from `b` when there is one. A `b` left without its
     * `a` (one half deleted in Firewall › Rules) still reads, as a window of its own, so it can
     * be seen and edited away.
     */
    fun schedules(uci: Map<String, String>): Map<String, ClientSchedule> {
        val found = uci.entries
            .filter { it.key.startsWith("firewall.${Schedules.PREFIX}") && it.key.count { c -> c == '.' } == 1 && it.value == "rule" }
            .mapNotNull { (key, _) ->
                val section = key.removePrefix("firewall.")
                val (mac, n, part) = Schedules.parseSection(section) ?: return@mapNotNull null
                fun opt(name: String) = uci["firewall.$section.$name"]
                val srcMac = opt("src_mac")?.trim()?.lowercase()
                if (srcMac != null && srcMac != mac) return@mapNotNull null
                // fw4's parse_weekdays: a leading `!` means every day but those named, which
                // rule.uc renders as `meta day !=`.
                val weekdays = uciList(opt("weekdays").orEmpty()).joinToString(" ").trim()
                val negated = weekdays.startsWith("!")
                val named = weekdays.removePrefix("!")
                    .split(' ', '\t')
                    .mapNotNull { Schedules.day(it) }
                    .toSet()
                val days = when {
                    negated -> Schedules.DAYS.toSet() - named
                    // No weekdays is every day to fw4.
                    else -> named.ifEmpty { Schedules.DAYS.toSet() }
                }
                Triple(
                    mac,
                    opt("name").orEmpty(),
                    RouterSchedRule(
                        section = section,
                        n = n,
                        part = part,
                        days = days,
                        start = opt("start_time").orEmpty().trim(),
                        stop = opt("stop_time").orEmpty().trim(),
                        enabled = opt("enabled")?.let { it.trim().lowercase() in NtpState.UCI_TRUE } ?: true,
                    ),
                )
            }
        return found.groupBy { it.first }.mapValues { (mac, entries) ->
            val windows = entries.groupBy { it.third.n }.map { (n, parts) ->
                val a = parts.firstOrNull { it.third.part == 'a' }
                val b = parts.firstOrNull { it.third.part == 'b' }
                val base = a ?: b!!
                val r = base.third
                val token = Schedules.token(mac, n, r.part)
                val label = when {
                    base.second == token -> ""
                    base.second.startsWith("$token ") -> Schedules.cleanLabel(base.second.removePrefix("$token "))
                    // Renamed elsewhere: the whole name is the label.
                    else -> Schedules.cleanLabel(base.second)
                }
                val evening = Schedules.seconds(Schedules.EVENING_END)
                val to = when {
                    a != null && b != null -> Schedules.hm(b.third.stop) ?: Schedules.MIDNIGHT
                    r.stop.isEmpty() || Schedules.seconds(r.stop) == evening -> Schedules.MIDNIGHT
                    else -> Schedules.hm(r.stop) ?: Schedules.MIDNIGHT
                }
                SchedWindow(n, label, r.days, Schedules.hm(r.start) ?: Schedules.MIDNIGHT, to, r.enabled)
            }.sortedBy { it.n }
            ClientSchedule(mac, windows, entries.map { it.third }.sortedBy { it.section })
        }
    }

    private val LIVE_SCHED = Regex("""comment "!fw4: (wrtpulse-sched-((?:[0-9a-f]{2}:){5}[0-9a-f]{2})-(\d{1,3})([ab]))(?: [^"]*)?"""")
    private val LIVE_HOUR = Regex("""meta hour "(\d{1,2}:\d{2}(?::\d{2})?)"-"(\d{1,2}:\d{2}(?::\d{2})?)"""")
    private val LIVE_DAY = Regex("""meta day (!= )?(\{[^}]*\}|"[A-Za-z]+")""")
    private val LIVE_SADDR = Regex("""ether saddr ((?:[0-9a-f]{2}:){5}[0-9a-f]{2})\b""")

    /**
     * `nft list table inet fw4` lines → the schedule rules loaded, by token. nft prints an hour
     * without its seconds when they are 0 (`"21:00"-"23:59:59"`), in the zone it lists in, and a
     * day set in its own order (`{ "Sunday", "Saturday" }`), so both are read as values. A
     * negated day match (`meta day != …`) is read as the days it leaves. The hours and days are
     * read from ahead of the comment, which holds the label.
     */
    fun liveSchedules(text: String): Map<String, LiveSchedRule> = text.lineSequence().mapNotNull { line ->
        val t = LIVE_SCHED.find(line) ?: return@mapNotNull null
        val body = line.substring(0, t.range.first)
        val hour = LIVE_HOUR.find(body)
        val days = LIVE_DAY.find(body)?.let { m ->
            val named = Regex("\"([A-Za-z]+)\"").findAll(m.groupValues[2]).mapNotNull { Schedules.day(it.groupValues[1]) }.toSet()
            if (m.groupValues[1].isNotEmpty()) Schedules.DAYS.toSet() - named else named
        }
        LiveSchedRule(
            token = t.groupValues[1],
            mac = t.groupValues[2],
            saddr = LIVE_SADDR.find(body)?.groupValues?.get(1),
            fromSec = hour?.groupValues?.get(1)?.let { Schedules.seconds(it) },
            toSec = hour?.groupValues?.get(2)?.let { Schedules.seconds(it) },
            days = days,
        )
    }.associateBy { it.token }

    /** [Commands.TIME_STATE]'s NTP sections → [NtpState]. */
    fun ntpState(s: Map<String, String>): NtpState {
        // Each init script that is there by its name, and "<name> enabled" when it starts at boot.
        val init = s["ntpinit"].orEmpty().lines().map { it.trim() }.toSet()
        val uci = uciShow(s["ntp"].orEmpty())
        // ISC ntpd whenever its package is there: it deletes busybox's /usr/sbin/ntpd link, so a
        // sysntpd still installed has nothing to start. busybox's ntpd while sysntpd is there and
        // the link still leads to busybox, the test LuCI makes; with neither, null.
        val link = s["ntplink"].orEmpty().trim()
        val daemon = when {
            NtpDaemon.ISC.service in init && s["ntpbin"].orEmpty().trim() == NtpDaemon.ISC.binary -> NtpDaemon.ISC
            NtpDaemon.BUSYBOX.service in init && (link == "busybox" || link.endsWith("/busybox")) -> NtpDaemon.BUSYBOX
            else -> null
        }

        /** procd's running instances of [service], from `ubus call service list` in [section]. */
        fun instances(section: String, service: String): List<JSONObject> {
            val all = runCatching { JSONObject(s[section].orEmpty().ifBlank { "{}" }) }.getOrNull()
                ?.optJSONObject(service)?.optJSONObject("instances") ?: return emptyList()
            return all.keys().asSequence().mapNotNull { all.optJSONObject(it) }
                .filter { it.optBoolean("running") || it.optInt("pid", 0) > 0 }.toList()
        }

        fun JSONObject.command(): List<String> =
            optJSONArray("command")?.let { c -> (0 until c.length()).map { c.optString(it) } }.orEmpty()

        // sysntpd's ntpd has its peers on its command line: the uci list, and any a DHCP lease handed over.
        val busybox = instances("ntpd", NtpDaemon.BUSYBOX.service)
        val busyboxPeers = busybox.flatMap { i -> i.command().zipWithNext().filter { it.first == "-p" }.map { it.second } }
        // ISC ntpd's own instance; the other one its init script opens is a hotplug helper that
        // sets no clock. Its servers are the ones written out for it, read only while it runs:
        // its `-p` is a pid file.
        val isc = instances("iscntpd", NtpDaemon.ISC.service).filter { it.command().firstOrNull() == NtpDaemon.ISC.binary }
        val iscPeers = if (isc.isEmpty()) emptyList() else s["ntpconf"].orEmpty().lines().mapNotNull { line ->
            line.trim().split(Regex("\\s+")).takeIf { it.size >= 2 && it[0] == "server" }?.get(1)
        }
        val running = when (daemon) {
            NtpDaemon.ISC -> isc.isNotEmpty()
            NtpDaemon.BUSYBOX -> busybox.isNotEmpty()
            null -> false
        }
        // An ntpd procd runs for the daemon the card does not drive: busybox's, left running under
        // sysntpd once ISC ntpd took over, until something stops it.
        val stray = listOfNotNull(
            NtpDaemon.BUSYBOX.service.takeIf { daemon != NtpDaemon.BUSYBOX && busybox.isNotEmpty() },
            NtpDaemon.ISC.service.takeIf { daemon != NtpDaemon.ISC && isc.isNotEmpty() },
        )
        val othersRunning = stray + s["timed"].orEmpty().lines().map { it.trim() }.filter { it in NtpState.OTHER_DAEMONS }
        // procd's own instance is one ntpd (under ujail its pid is the jail's, so pids cannot
        // be matched up); any count past that is a second clock-setter.
        val ntpds = s["ntppids"].orEmpty().split(Regex("\\s+")).count { it.toIntOrNull() != null }
        return NtpState(
            daemon = daemon,
            bootEnabled = daemon != null && "${daemon.service} enabled" in init,
            section = uci["system.ntp"] == "timeserver",
            enabledOption = uci["system.ntp.enabled"],
            servers = uciList(uci["system.ntp.server"].orEmpty()),
            running = running,
            runningPeers = when (daemon) {
                NtpDaemon.ISC -> iscPeers
                NtpDaemon.BUSYBOX -> busyboxPeers
                null -> emptyList()
            }.distinct(),
            others = (othersRunning + NtpState.OTHER_DAEMONS.filter { it in init }).distinct(),
            othersRunning = othersRunning.distinct(),
            sysntpdInBoot = "${NtpDaemon.BUSYBOX.service} enabled" in init,
            foreign = ntpds > (if (running) 1 else 0),
        )
    }

    // -----------------------------------------------------------------------
    // WireGuard (Network › VPN · WireGuard)
    // -----------------------------------------------------------------------

    /** [Commands.WG_STATE] → the page's whole state. */
    fun wgState(output: String): WgState {
        val s = sections(output)
        return WgState(
            routerNow = s["now"].orEmpty().trim().toLongOrNull() ?: 0L,
            wgPath = s["wg"].orEmpty().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() },
            client = WireGuard.normalClient(s["client"]),
            clientDevice = ROUTE_DEV.find(s["route"].orEmpty().lineSequence().firstOrNull().orEmpty())?.groupValues?.get(1),
            interfaces = WireGuard.merge(wgUci(uciShow(s["uci"].orEmpty())), wgDump(s["dump"].orEmpty())),
        )
    }

    private val ROUTE_DEV = Regex("""\bdev\s+(\S+)""")

    /**
     * `wg show all dump`, after [Commands.WG_DUMP_FILTER] on the router. An interface line is
     * interface, private key, public key, listen port, fwmark; a peer line is interface, public
     * key, preshared key, endpoint, allowed IPs, latest handshake, rx, tx, keepalive.
     *
     * The private key (field 2 of an interface line) and the preshared key (field 3 of a peer
     * line) are never read: they arrive as the filter's marker, and an unfiltered dump would
     * still leave them out of what this returns. A line of any other shape is skipped.
     */
    fun wgDump(text: String): WgDump {
        val interfaces = mutableListOf<WgDumpInterface>()
        val peers = mutableListOf<WgDumpPeer>()
        text.lineSequence().forEach { line ->
            val f = line.split('\t')
            if (f[0].isBlank()) return@forEach
            when (f.size) {
                5 -> interfaces += WgDumpInterface(
                    name = f[0].trim(),
                    publicKey = wgValue(f[2]),
                    listenPort = f[3].trim().toIntOrNull()?.takeIf { it > 0 },
                )
                9 -> {
                    val key = wgValue(f[1]) ?: return@forEach
                    peers += WgDumpPeer(
                        iface = f[0].trim(),
                        publicKey = key,
                        endpoint = wgValue(f[3]),
                        allowedIps = wgValue(f[4])?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
                        latestHandshake = f[5].trim().toLongOrNull() ?: 0L,
                        rxBytes = f[6].trim().toLongOrNull() ?: 0L,
                        txBytes = f[7].trim().toLongOrNull() ?: 0L,
                    )
                }
            }
        }
        return WgDump(interfaces, peers)
    }

    /** wg prints `(none)` for an empty field. */
    private fun wgValue(field: String): String? = field.trim().takeIf { it.isNotEmpty() && it != "(none)" }

    /**
     * [Commands.WG_UCI]'s lines → the WireGuard interfaces (`proto 'wireguard'`) and their
     * peers (`wireguard_<iface>` sections, anonymous or named), each in uci's order.
     *
     * An interface section whose name isn't one the app puts on a command line is left out: an
     * anonymous one, which `uci show` calls `@interface[N]` and netifd runs under another name,
     * or one past 64 characters. The page builds ifup and ifdown from every interface uci has.
     */
    fun wgUci(uci: Map<String, String>): WgUci {
        val types = uci.entries
            .filter { (key, _) -> key.startsWith("network.") && key.count { it == '.' } == 1 }
            .map { (key, type) -> key.removePrefix("network.") to type }
        fun opt(section: String, option: String): String? = uci["network.$section.$option"]?.trim()
        // netifd takes a list or one string of words for both, so either is read.
        fun words(value: String?): List<String> =
            uciList(value.orEmpty()).flatMap { it.split(Regex("\\s+")) }.filter { it.isNotEmpty() }

        val interfaces = types
            .filter { (section, type) ->
                type == "interface" && opt(section, "proto") == "wireguard" && Commands.safeIfaceName(section)
            }
            .map { (section, _) ->
                WgUciInterface(
                    section, words(opt(section, "addresses")), opt(section, "listen_port")?.toIntOrNull(),
                    // netifd skips an interface section only for WG_DISABLED's values, and reads
                    // `auto` as off only for '0' or 'false'; a peer's `disabled` below is a bool to
                    // wireguard.sh.
                    disabled = opt(section, "disabled") in WG_DISABLED,
                    autostart = opt(section, "auto") !in WG_AUTO_OFF,
                )
            }
        val peers = types.mapNotNull { (section, type) ->
            if (!type.startsWith("wireguard_")) return@mapNotNull null
            val key = opt(section, "public_key")?.ifEmpty { null } ?: return@mapNotNull null
            WgUciPeer(
                iface = type.removePrefix("wireguard_"),
                section = section,
                description = opt(section, "description")?.ifEmpty { null },
                publicKey = key,
                allowedIps = words(opt(section, "allowed_ips")),
                endpoint = opt(section, "endpoint_host")?.ifEmpty { null }?.let { host ->
                    val port = opt(section, "endpoint_port")?.ifEmpty { null } ?: "51820"
                    if (host.contains(':')) "[$host]:$port" else "$host:$port"
                },
                disabled = opt(section, "disabled") in UCI_TRUE,
            )
        }
        return WgUci(interfaces, peers)
    }

    /**
     * The values netifd skips an interface section for. It compares the text, not a bool, so
     * `yes` or `on` don't count. netifd took only '1' until July 2026, and OpenWrt 25.12 and older
     * still run a 'true' interface; the page reads 'true' as disabled anyway, since a newer netifd
     * drops it at the reload a Restart starts with, and would leave it down.
     */
    private val WG_DISABLED = setOf("1", "true")

    /** The values netifd takes for an interface's `auto` being off. */
    private val WG_AUTO_OFF = setOf("0", "false")

    /** `ifstatus <iface>`; null when netifd doesn't know it ("Interface wg0 not found"). */
    fun ifStatus(text: String): WgIfStatus? {
        val o = runCatching { JSONObject(text.trim()) }.getOrNull() ?: return null
        if (!o.has("up")) return null
        val errors = o.optJSONArray("errors")
        return WgIfStatus(
            up = o.optBoolean("up"),
            pending = o.optBoolean("pending"),
            uptimeS = if (o.has("uptime")) o.optLong("uptime") else null,
            errors = (0 until (errors?.length() ?: 0)).mapNotNull { i ->
                errors?.optJSONObject(i)?.optString("code")?.ifEmpty { null }
            },
        )
    }

    // -----------------------------------------------------------------------
    // UPnP & NAT-PMP (Firewall & security › UPnP & NAT-PMP)
    // -----------------------------------------------------------------------

    /** [Commands.UPNP_STATE] → the page's whole state. */
    fun upnpState(output: String): UpnpState {
        val s = sections(output)
        val live = runningServices(s["service"].orEmpty())["miniupnpd"]
        return UpnpState(
            routerNow = s["now"].orEmpty().trim().toLongOrNull() ?: 0L,
            binPath = s["bin"].orEmpty().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() },
            initScript = s["init"].orEmpty().trim() == "present",
            fw4 = s["fw4"].orEmpty().isNotBlank(),
            config = upnpConfig(uciShow(s["uci"].orEmpty())),
            running = live != null,
            pid = live?.second,
            bootEnabled = s["boot"].orEmpty().trim() == "enabled",
            leases = upnpLeases(s["leases"].orEmpty()),
            wanIp = s["wan"].orEmpty().trim().takeIf { IpMath.valid(it) },
            uncommitted = s["changes"].orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() },
            leaseLines = s["leaselines"].orEmpty().trim().toIntOrNull(),
        )
    }

    /**
     * `uci show upnpd` lines → the options the page reads from `upnpd.config`, and whether a
     * section of type upnpd has another name (`upnpd.@upnpd[0]=upnpd`, `upnpd.main=upnpd`).
     */
    fun upnpConfig(uci: Map<String, String>): UpnpConfig {
        fun opt(option: String): String? = uci["upnpd.config.$option"]
        val sections = uci.filter { (key, _) -> key.startsWith("upnpd.") && key.count { it == '.' } == 1 }
        return UpnpConfig(
            present = uci["upnpd.config"] == "upnpd",
            enabled = opt("enabled"),
            enableUpnp = opt("enable_upnp"),
            enableNatpmp = opt("enable_natpmp"),
            secureMode = opt("secure_mode"),
            leaseFile = opt("upnp_lease_file")?.trim()?.ifEmpty { null },
            externalIp = opt("external_ip")?.trim()?.ifEmpty { null },
            useStun = opt("use_stun"),
            otherSection = sections.any { (key, type) -> type == "upnpd" && key != "upnpd.config" },
        )
    }

    /**
     * miniupnpd's lease file, one mapping per line. The read has already dropped carriage returns
     * and every line that isn't lease-shaped on the router ([Commands.UPNP_STATE]): [sections]
     * would split on a carriage return, so a description could otherwise start a section of its
     * own. This splits on newlines only, as a second guard.
     */
    fun upnpLeases(text: String): List<UpnpLease> = text.split('\n').mapNotNull { upnpLease(it) }

    private val UPNP_PROTO = Regex("^[A-Z]{1,8}$")
    private val UPNP_PORT = Regex("^(0|[1-9][0-9]{0,4})$")
    private val UPNP_EPOCH = Regex("^[0-9]{1,10}$")

    /**
     * One lease line, `PROTO:eport:iaddr:iport:expiry:description`. The five fixed fields come
     * first and the rest is the description, colons and all. The fixed fields have to be
     * exactly as miniupnpd prints them (no leading zeros, an IPv4 address), because Remove
     * matches them as text. A line that isn't like that is skipped, not guessed at.
     */
    fun upnpLease(line: String): UpnpLease? {
        val f = line.split(':', limit = 6)
        if (f.size < 6) return null
        val proto = f[0].takeIf { UPNP_PROTO.matches(it) } ?: return null
        val ext = f[1].takeIf { UPNP_PORT.matches(it) }?.toInt()?.takeIf { it <= 65535 } ?: return null
        val addr = f[2].takeIf { IpMath.valid(it) } ?: return null
        val int = f[3].takeIf { UPNP_PORT.matches(it) }?.toInt()?.takeIf { it <= 65535 } ?: return null
        val expires = f[4].takeIf { UPNP_EPOCH.matches(it) }?.toLong() ?: return null
        return UpnpLease(proto, ext, addr, int, expires, f[5].trim())
    }

    // -----------------------------------------------------------------------
    // DNS ad-blocking (Network › DNS ad-blocking)
    // -----------------------------------------------------------------------

    private val ROUTER_DATE_TIME = Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$""")

    /** [Commands.ADBLOCK_STATE] → what the page and the hub card show. */
    fun adblockState(output: String): AdblockState {
        val s = sections(output)
        val installed = s["adblock"].orEmpty().trim() == "present"
        val uci = uciShow(s["uci"].orEmpty())
        val runtime = if (installed) adblockRuntime(s["status"].orEmpty()) ?: AdblockRuntime(AdblockStatus.NONE) else null
        // Each allowlist file on the router, with the names listed after its file= line.
        val lists = linkedMapOf<String, MutableList<String>>()
        var file: String? = null
        s["allow"].orEmpty().lines().forEach { line ->
            when {
                line.startsWith("file=") -> file = line.removePrefix("file=").trim()
                    .takeIf { it == Adblock.ALLOWLIST || it == Adblock.WHITELIST }
                    ?.also { lists.getOrPut(it) { mutableListOf() } }
                line.startsWith("name=") -> file?.let { lists[it]?.add(line.removePrefix("name=")) }
            }
        }
        // The one adblock's version reads; with no version to go by, the one on the router.
        val allowlistFile = Adblock.allowlistOf(runtime?.version) ?: lists.keys.firstOrNull()
        val lettersOnly = Adblock.lettersOnlyTld(runtime?.version, allowlistFile)
        return AdblockState(
            now = s["now"].orEmpty().trim().takeIf { ROUTER_DATE_TIME.matches(it) },
            installed = installed,
            bootEnabled = s["boot"].orEmpty().trim() == "enabled",
            uciEnabled = uci["adblock.global.adb_enabled"],
            uciReport = uci["adblock.global.adb_report"],
            tcpdump = s["tcpdump"].orEmpty().isNotBlank(),
            runtime = runtime,
            allowlistFile = allowlistFile,
            // As adblock reads the file: trimmed, lower case, and only what it keeps.
            allowlist = allowlistFile?.let { lists[it] }.orEmpty()
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter { Adblock.keeps(it, lettersOnly) }
                .distinct(),
            others = s["others"].orEmpty().lines().map { it.trim() }
                .filter { it == Adblock.LEAN || it == Adblock.FAST || it == Adblock.AGH }
                .toSet(),
            agh = aghInfo(s["agh"].orEmpty()),
        )
    }

    private val ADBLOCK_STATUS_LINE = Regex("""^\s*\+\s+([A-Za-z0-9_]+)\s+:\s?(.*)$""")
    private val ADBLOCK_RUN_TIME = Regex("""(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2}(?::\d{2})?)""")

    /**
     * `/etc/init.d/adblock status`, as every release since 4.2 prints it: "::: adblock runtime
     * information", then `  + key : value` per key, `-` for an empty value. The keys moved a
     * little: the version is `backend_ver` in 4.5 and `adblock_version` before, and 4.5 puts
     * spaces in `blocked_domains` ("76 412"). Null when it printed nothing at all.
     */
    fun adblockRuntime(text: String): AdblockRuntime? {
        val lines = text.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return null
        val values = linkedMapOf<String, String>()
        lines.forEach { line ->
            ADBLOCK_STATUS_LINE.find(line)?.let { m -> values[m.groupValues[1]] = m.groupValues[2].trim() }
        }
        if (values.isEmpty()) {
            return if (lines.any { "no adblock runtime information" in it }) AdblockRuntime(AdblockStatus.NONE) else null
        }
        fun v(key: String) = values[key]?.takeIf { it.isNotEmpty() && it != "-" }
        val word = v("adblock_status")
        return AdblockRuntime(
            status = AdblockStatus.of(word),
            statusWord = word,
            version = v("backend_ver") ?: v("adblock_version"),
            domains = v("blocked_domains")?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() && it.length <= 12 }?.toLong(),
            // "dnsmasq (2.90-r4), /tmp/dnsmasq.cfg01411c.d, 1.23 MB"
            dns = v("dns_backend")?.substringBefore(' ')?.substringBefore(',')?.takeIf { it.isNotEmpty() && it != "-" },
            // "trigger: -, report: br-lan"
            reportIface = v("run_ifaces")?.split(',')?.map { it.trim() }?.firstOrNull { it.startsWith("report:") }
                ?.removePrefix("report:")?.trim()?.takeIf { it.isNotEmpty() && it != "-" },
            // 4.5 writes "date / time: 2026-12-03 21:40:00"; 4.2 to 4.4 an ISO time.
            lastRun = v("last_run")?.let { ADBLOCK_RUN_TIME.find(it) }?.let { m ->
                m.groupValues[1] + " " + m.groupValues[2].let { if (it.length == 5) "$it:00" else it }
            },
        )
    }

    /**
     * [Commands.ADBLOCK_REPORT] → the report's window, counts and top blocked names. adblock 4.4
     * and 4.5 print the report inside an array, with its map's data as a second element when
     * the map is on; 4.2 prints the report object bare. Nothing at all when no report has been
     * built. The report's request list and its client list aren't kept.
     */
    fun adblockReport(text: String): AdblockReport? {
        val t = text.trim()
        val o = when {
            t.startsWith("[") -> runCatching { JSONArray(t).optJSONObject(0) }.getOrNull()
            t.startsWith("{") -> runCatching { JSONObject(t) }.getOrNull()
            else -> null
        } ?: return null
        fun str(key: String) = o.optString(key).trim()
        fun count(raw: String): Long? = raw.trim().takeIf { it.isNotEmpty() && it.length <= 12 && it.all(Char::isDigit) }?.toLong()
        val total = count(str("total")) ?: return null
        val top = o.optJSONArray("top_blocked")
        val names = buildList {
            if (top != null) for (i in 0 until top.length()) {
                val e = top.optJSONObject(i) ?: continue
                val name = e.optString("address").trim().lowercase(Locale.ROOT).trimEnd('.')
                val n = count(e.optString("count")) ?: continue
                if (name.isNotEmpty() && name.length <= 253 && name.none { it.isISOControl() || it.isWhitespace() }) {
                    add(BlockedName(name, n))
                }
            }
        }
        return AdblockReport(
            startDate = str("start_date"),
            startTime = str("start_time"),
            endDate = str("end_date"),
            endTime = str("end_time"),
            total = total,
            blocked = (count(str("blocked")) ?: 0L).coerceAtMost(total),
            topBlocked = names,
        )
    }

    /**
     * The `agh` section of [Commands.ADBLOCK_STATE]: `bin=`, `pid=` and `http=` lines. The
     * address is the only thing of AdGuard Home's config the read prints.
     */
    fun aghInfo(text: String): AghInfo {
        val kv = text.lines().mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
        }.toMap()
        return AghInfo(
            binary = kv["bin"]?.takeIf { it.startsWith("/") },
            running = (kv["pid"]?.toIntOrNull() ?: 0) > 0,
            address = kv["http"]?.takeIf { it.isNotEmpty() && it.length <= 64 },
        )
    }

    // -----------------------------------------------------------------------
    // Smart queue (Internet & WAN › Smart queue)
    // -----------------------------------------------------------------------

    /** [Commands.SQM_STATE] → the page's whole state, and the hub row's. */
    fun sqmState(output: String): SqmState {
        val s = sections(output)
        val dump = s["dump"].orEmpty().ifBlank { "{}" }
        val fw = uciShow(s["fw"].orEmpty())
        val zones = firewallZones(fw)
        val defaults = firewallConfig(fw).defaults
        return SqmState(
            installed = s["sqm"].orEmpty().trim() == "present",
            bootEnabled = s["boot"].orEmpty().trim() == "enabled",
            hotplug = s["hotplug"].orEmpty().trim() == "present",
            queues = sqmQueues(uciShow(s["uci"].orEmpty())),
            uncommitted = s["changes"].orEmpty().lines().count { it.isNotBlank() },
            running = s["running"].orEmpty().lines().map { it.trim() }.filter { Sqm.safeDevice(it) }.toSet(),
            uplinks = upstreams(dump),
            links = wanLinks(dump),
            under = sqmUnder(dump),
            wanZone = zones.filter { it.name == "wan" }.flatMap { it.networks }.toSet(),
            // fw4's live flow table when there is nft; uci's defaults on fw3, where the hardware flag
            // too counts only alongside flow_offloading.
            hwOffload = when (s["offload"].orEmpty().trim()) {
                "hw" -> true
                "none" -> false
                else -> defaults.flowOffloading && defaults.flowOffloadingHw
            },
            tc = sqmTc(s["tc"].orEmpty()),
            cpus = s["cpus"].orEmpty().trim().toIntOrNull()?.takeIf { it > 0 },
        )
    }

    /**
     * `ubus call network.interface dump` → each interface's device by the device netifd built it
     * on, where the two differ: `pppoe-wan` → `eth1` on PPPoE. Names that aren't devices, such as
     * a modem's `/dev/cdc-wdm0` or an alias's `@wan`, are left out.
     */
    fun sqmUnder(dumpJson: String): Map<String, Set<String>> {
        val list = runCatching { JSONObject(dumpJson) }.getOrNull()?.optJSONArray("interface") ?: return emptyMap()
        val out = linkedMapOf<String, MutableSet<String>>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val l3 = o.optString("l3_device")
            val device = o.optString("device")
            if (l3 != device && Sqm.safeDevice(l3) && Sqm.safeDevice(device)) out.getOrPut(l3) { linkedSetOf() } += device
        }
        return out
    }

    /** `uci show sqm` lines → its `queue` sections, in the order uci keeps them. */
    fun sqmQueues(uci: Map<String, String>): List<SqmQueue> =
        uci.mapNotNull { (key, value) ->
            if (value != "queue" || !key.startsWith("sqm.") || key.count { it == '.' } != 1) return@mapNotNull null
            val section = key.removePrefix("sqm.")
            fun opt(option: String): String? = uci["sqm.$section.$option"]
            SqmQueue(
                section = section,
                enabled = opt("enabled"),
                device = opt("interface"),
                download = opt("download"),
                upload = opt("upload"),
                qdisc = opt("qdisc"),
                script = opt("script"),
                linklayer = opt("linklayer"),
                iqdiscOpts = opt("iqdisc_opts"),
                eqdiscOpts = opt("eqdisc_opts"),
            )
        }

    private const val SQM_DEV_MARK = "wrtpulse-dev "
    private const val SQM_IFB_MARK = "wrtpulse-ifb "

    /**
     * The `tc` section of [Commands.SQM_STATE]: per device sqm names, a `wrtpulse-dev <device>
     * present|missing` line, then `tc -s qdisc show` and any HTB class lines for the device, then
     * `wrtpulse-ifb <ifb>` and the same for the ifb. tc's own lines never start with those words.
     */
    fun sqmTc(text: String): Map<String, SqmTc> {
        val out = linkedMapOf<String, SqmTc>()
        var device: String? = null
        var present = false
        var ifb: String? = null
        val devLines = mutableListOf<String>()
        val ifbLines = mutableListOf<String>()
        fun flush() {
            val d = device ?: return
            val dev = tcShaper(devLines)
            val inb = tcShaper(ifbLines)
            out[d] = SqmTc(
                device = d,
                present = present,
                rootKind = dev.first,
                shaperBits = dev.second,
                ingress = devLines.any { it.trim().startsWith("qdisc ingress ffff:") },
                ifb = ifb,
                ifbRootKind = inb.first,
                ifbShaperBits = inb.second,
            )
        }
        text.lines().forEach { line ->
            when {
                line.startsWith(SQM_DEV_MARK) -> {
                    flush()
                    val f = line.removePrefix(SQM_DEV_MARK).trim().split(Regex("\\s+"))
                    device = f.firstOrNull()?.takeIf { Sqm.safeDevice(it) }
                    present = f.getOrNull(1) == "present"
                    ifb = null
                    devLines.clear()
                    ifbLines.clear()
                }
                line.startsWith(SQM_IFB_MARK) -> ifb = line.removePrefix(SQM_IFB_MARK).trim().takeIf { Sqm.safeDevice(it) }
                device == null -> Unit
                ifb == null -> devLines += line
                else -> ifbLines += line
            }
        }
        flush()
        return out
    }

    /**
     * One device's tc lines → its root qdisc's kind, and its shaper's rate in bit/s: cake's
     * `bandwidth` (at the root, or under a cake_mq root), else HTB class 1:1's `rate`, which is
     * where simple.qos and simplest.qos put the line's rate.
     */
    fun tcShaper(lines: List<String>): Pair<String?, Long?> {
        val qdiscs = lines.map { it.trim() }.filter { it.startsWith("qdisc ") }.map { it.split(Regex("\\s+")) }
        val root = qdiscs.firstOrNull { "root" in it }?.getOrNull(1)
        val cake = qdiscs.filter { it.getOrNull(1) == "cake" }
            .firstNotNullOfOrNull { f -> f.indexOf("bandwidth").takeIf { it >= 0 }?.let { tcRateBits(f.getOrNull(it + 1).orEmpty()) } }
        val htb = lines.map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.getOrNull(0) == "class" && it.getOrNull(1) == "htb" && it.getOrNull(2) == "1:1" }
            ?.let { f -> f.indexOf("rate").takeIf { it >= 0 }?.let { tcRateBits(f.getOrNull(it + 1).orEmpty()) } }
        return root to (cake ?: htb)
    }

    private val TC_RATE = Regex("^([0-9]+(?:\\.[0-9]+)?)([KMGT]?)(i?)bit$")

    /**
     * A rate as tc prints it → bit/s. tc divides by 1000 only while the result stays whole (or is
     * past a million), so 85000 kbit/s prints as `85Mbit` and 84800 as `84800Kbit`. `unlimited`,
     * or anything else, is null.
     */
    fun tcRateBits(text: String): Long? {
        val m = TC_RATE.matchEntire(text.trim()) ?: return null
        val base = if (m.groupValues[3] == "i") 1024.0 else 1000.0
        val scale = when (m.groupValues[2]) {
            "" -> 1.0
            "K" -> base
            "M" -> base * base
            "G" -> base * base * base
            else -> base * base * base * base
        }
        val bits = m.groupValues[1].toDoubleOrNull()?.times(scale) ?: return null
        return bits.roundToLong()
    }
}

/** What System › Diagnostics reads when it opens. */
data class DiagProbe(
    /** Which of the programs the chips can run `command -v` found. */
    val tools: Set<String>,
    /** The kernel holds an IPv6 default route. */
    val ipv6Up: Boolean,
    val links: List<WanLink>,
    /** `ping` on this router is iputils' (it answered `-V` with its name), not busybox's. */
    val iputilsPing: Boolean = false,
)
