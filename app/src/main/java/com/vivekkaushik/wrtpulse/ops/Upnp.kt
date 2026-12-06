package com.vivekkaushik.wrtpulse.ops

import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText

// UPnP IGD and NAT-PMP/PCP on the Firewall & security hub: miniupnpd, configured in uci `upnpd`
// (the named section `config`), and the ports it has opened, from its lease file.
//
// What this follows, from the openwrt-25.12 branch of openwrt/packages (miniupnpd 2.3.9):
// - files/miniupnpd.init starts nothing unless `enabled` is on, and reads `enable_upnp`,
//   `enable_natpmp` and `secure_mode`. Each of the four counts as on when uci doesn't have it.
//   It starts one miniupnpd per section of type upnpd, but reads every option from the section
//   named `config`.
// - files/upnpd.config ships with `enabled 0`, both protocols and secure mode on, and
//   `upnp_lease_file /var/run/miniupnpd.leases`.
// - upnpredirect.c writes a mapping as `PROTO:eport:iaddr:iport:expiry:description`. The expiry is
//   an epoch on the router's clock, 0 for none. The description comes last and may hold colons.
//   miniupnpd re-reads the file when it starts and leaves it alone when it stops.

/** One port a device opened, as the lease file has it. */
data class UpnpLease(
    /** `TCP`, `UDP` or `UDPLITE`, as miniupnpd writes it. */
    val proto: String,
    val extPort: Int,
    val intAddr: String,
    val intPort: Int,
    /** Router epoch seconds at which miniupnpd drops it; 0 is never. */
    val expires: Long,
    val description: String,
) {
    /** The line's four fixed fields and the colon after them: what Remove matches, and nothing else. */
    val key: String get() = "$proto:$extPort:$intAddr:$intPort:"
}

/** `upnpd.config` as uci holds it. A null option is one uci doesn't have. */
data class UpnpConfig(
    /** The section exists, so there is something for a switch to set. */
    val present: Boolean = false,
    val enabled: String? = null,
    val enableUpnp: String? = null,
    val enableNatpmp: String? = null,
    val secureMode: String? = null,
    val leaseFile: String? = null,
    /** `external_ip`: miniupnpd takes this as its public address instead of the WAN's. */
    val externalIp: String? = null,
    /** `use_stun`: miniupnpd asks a STUN server for its public address. */
    val useStun: String? = null,
    /**
     * uci has a section of type upnpd under another name. The init script starts miniupnpd for
     * it, but reads every option from `config`, so without `config` it runs on its defaults.
     */
    val otherSection: Boolean = false,
)

/** The page's three switches, as they read. */
data class UpnpSwitches(val igd: Boolean, val natpmp: Boolean, val secure: Boolean) {
    /** miniupnpd has a protocol to serve, so it runs. */
    val service: Boolean get() = igd || natpmp
}

/** One read of [Commands.UPNP_STATE]. */
data class UpnpState(
    /** The router's clock at the read, epoch seconds: what every expiry is counted against. */
    val routerNow: Long,
    /** Where `miniupnpd` is; null when it isn't installed. */
    val binPath: String?,
    val initScript: Boolean,
    /** fw4 is the firewall, which decides the package variant. */
    val fw4: Boolean,
    val config: UpnpConfig,
    /** procd has a live miniupnpd instance. */
    val running: Boolean,
    val pid: Int?,
    /** rc.d starts it at boot. */
    val bootEnabled: Boolean,
    val leases: List<UpnpLease>,
    /** The WAN's IPv4 address, as miniupnpd's init finds the WAN; null when it has none. */
    val wanIp: String?,
    /** What `uci changes upnpd` lists: lines uci holds but hasn't committed to flash. */
    val uncommitted: List<String> = emptyList(),
    /** The lease file's length in lines, read or not; null when there is no file to count. */
    val leaseLines: Int? = null,
) {
    val installed: Boolean get() = binPath != null && initScript

    /** The lease file is longer than the read takes ([Upnp.LEASE_LINES]), so [leases] stops short. */
    val leasesCut: Boolean get() = (leaseLines ?: 0) > Upnp.LEASE_LINES
}

/**
 * Why mappings on this router can't be reached from the internet: miniupnpd's reserved list.
 * Each says it as the WAN note's whole sentence, for the WAN's own address ([wanNote]) and for
 * uci's `external_ip` ([externalNote]).
 */
enum class WanReach(@param:StringRes val wanNote: Int, @param:StringRes val externalNote: Int) {
    PRIVATE(R.string.upnp_wan_private, R.string.upnp_external_private),
    CGNAT(R.string.upnp_wan_cgnat, R.string.upnp_external_cgnat),
    RESERVED(R.string.upnp_wan_reserved, R.string.upnp_external_reserved),
}

/** The address miniupnpd would hand out isn't public, so no mapping can work. */
data class UpnpWanNote(
    /** It is uci's `external_ip`, which miniupnpd takes over the WAN's own address. */
    val externalIp: Boolean,
    val reach: WanReach,
)

object Upnp {

    /** The variant built against fw4, the default since OpenWrt 22.03. */
    const val PACKAGE_NFT = "miniupnpd-nftables"

    /** The iptables variant, for a router still on fw3. Both variants provide plain `miniupnpd`. */
    const val PACKAGE_IPT = "miniupnpd-iptables"

    /**
     * The package the install offer names. Not the bare `miniupnpd`: since 22.03 both variants
     * provide it, so the bare name can resolve to the build for the other firewall.
     */
    fun packageFor(fw4: Boolean): String = if (fw4) PACKAGE_NFT else PACKAGE_IPT

    /** Lines of the lease file the read takes, at most: a bound on what a device can make it carry. */
    const val LEASE_LINES = 1000

    /** The uci options the switches write, in the order the batch writes them. */
    val OPTIONS = listOf("enabled", "enable_upnp", "enable_natpmp", "secure_mode")

    private val TRUE = setOf("1", "on", "true", "yes", "enabled")
    private val FALSE = setOf("0", "off", "false", "no", "disabled")

    /**
     * An option as `config_get_bool` reads it in the init script: a word it knows, or else
     * [default]. All four options the page reads default to on.
     */
    fun bool(value: String?, default: Boolean = true): Boolean = when (value?.trim()?.lowercase()) {
        in TRUE -> true
        in FALSE -> false
        else -> default
    }

    /**
     * What the switches show for what uci holds. A protocol is on only while the service is on
     * too: the package's own config has both protocols on and `enabled '0'`, and that is off.
     * Without any upnpd section, the init script has nothing to start. With one under another
     * name and no `config`, it starts miniupnpd with every option at its default.
     */
    fun switches(c: UpnpConfig): UpnpSwitches {
        val on = if (c.present) bool(c.enabled) else c.otherSection
        return UpnpSwitches(
            igd = on && bool(c.enableUpnp),
            natpmp = on && bool(c.enableNatpmp),
            secure = bool(c.secureMode),
        )
    }

    /**
     * The options to write so that uci gives [want], as `option to value`. `enabled` follows the
     * protocols: on while either is on, off once both are. Turning one protocol on from off
     * also writes the other one's option if uci has it on, or it would start with the service.
     * Turning both off writes `enabled` alone and leaves the protocols' options as they are.
     */
    fun changes(c: UpnpConfig, want: UpnpSwitches): List<Pair<String, String>> = buildList {
        fun need(option: String, current: String?, on: Boolean) {
            if (bool(current) != on) add(option to if (on) "1" else "0")
        }
        if (want.service) {
            need("enabled", c.enabled, true)
            need("enable_upnp", c.enableUpnp, want.igd)
            need("enable_natpmp", c.enableNatpmp, want.natpmp)
        } else {
            need("enabled", c.enabled, false)
        }
        need("secure_mode", c.secureMode, want.secure)
    }

    /** [changes] as `uci batch` lines. Only these four options, and only '0' or '1'. */
    fun ops(c: UpnpConfig, want: UpnpSwitches): List<String> =
        changes(c, want).map { (option, value) -> "set upnpd.config.$option='$value'" }

    /** What uci holds for one of [OPTIONS]; null when it doesn't have it. */
    fun value(c: UpnpConfig, option: String): String? = when (option) {
        "enabled" -> c.enabled
        "enable_upnp" -> c.enableUpnp
        "enable_natpmp" -> c.enableNatpmp
        "secure_mode" -> c.secureMode
        else -> null
    }

    /** One of [OPTIONS] as the read-back line prints it: `enabled='1'`, or `enabled unset`. */
    fun readBack(c: UpnpConfig, option: String): UiText =
        value(c, option)?.let { UiText.verbatim("$option='$it'") } ?: UiText.res(R.string.upnp_readback_unset, option)

    /**
     * miniupnpd's own list of addresses that aren't public (`reserved[]` in getifaddr.c, 2.3.9).
     * Behind one it maps nothing, and given one as `ext_ip` it doesn't start.
     */
    private val RESERVED = listOf(
        "0.0.0.0" to 8, "10.0.0.0" to 8, "100.64.0.0" to 10, "127.0.0.0" to 8, "169.254.0.0" to 16,
        "172.16.0.0" to 12, "192.0.0.0" to 24, "192.0.2.0" to 24, "192.31.196.0" to 24, "192.52.193.0" to 24,
        "192.88.99.0" to 24, "192.168.0.0" to 16, "192.175.48.0" to 24, "198.18.0.0" to 15,
        "198.51.100.0" to 24, "203.0.113.0" to 24, "224.0.0.0" to 4, "240.0.0.0" to 4,
    )

    /** Whether [ip] is an address mappings behind it can't be reached at from the internet. */
    fun wanReach(ip: String?): WanReach? {
        val v = ip?.let { IpMath.parse(it) } ?: return null
        fun within(network: String, prefix: Int) = IpMath.networkOf(v, prefix) == IpMath.parse(network)
        return when {
            within("10.0.0.0", 8) || within("172.16.0.0", 12) || within("192.168.0.0", 16) -> WanReach.PRIVATE
            within("100.64.0.0", 10) -> WanReach.CGNAT
            RESERVED.any { (network, prefix) -> within(network, prefix) } -> WanReach.RESERVED
            else -> null
        }
    }

    /**
     * The WAN note: the address miniupnpd would hand out isn't public. With `external_ip` set it
     * takes that one, and doesn't start on a reserved one. Otherwise it reads the WAN's own, and
     * maps nothing behind a reserved one. STUN finds the public address itself: then no note.
     */
    fun wanNote(s: UpnpState): UpnpWanNote? {
        if (bool(s.config.useStun, default = false)) return null
        val ext = s.config.externalIp?.takeIf { it.isNotBlank() }
        return if (ext != null) {
            wanReach(ext)?.let { UpnpWanNote(externalIp = true, reach = it) }
        } else {
            wanReach(s.wanIp)?.let { UpnpWanNote(externalIp = false, reach = it) }
        }
    }

    private val PROTO = Regex("^[A-Z]{1,8}$")

    /**
     * Whether [lease]'s fixed fields are safe to put in Remove's command: a protocol in capitals,
     * ports in range, and a dotted quad. The parser only yields such leases; this checks again
     * where the command is built.
     */
    fun removable(lease: UpnpLease): Boolean =
        PROTO.matches(lease.proto) && lease.extPort in 0..65535 && lease.intPort in 0..65535 &&
            IpMath.valid(lease.intAddr)

    /** Characters a description shows as U+FFFD: they would hide, turn or break the text. */
    private val UNSHOWN: Set<Char> = buildSet {
        addAll('\u202A'..'\u202E') // bidi embeddings and overrides
        addAll('\u2066'..'\u2069') // bidi isolates
        addAll(listOf('\u200E', '\u200F', '\u061C')) // bidi marks
        addAll(listOf('\u2028', '\u2029')) // line and paragraph separators
    }

    /**
     * Text a LAN device chose, as the page shows it. The router has dropped carriage returns, but
     * tabs, other control characters and the bidi overrides would reach the screen: U+202E turns
     * the text around, so it could read as something else beside the device's name. Each one
     * shows as a visible U+FFFD instead.
     */
    fun printable(text: String): String = buildString(text.length) {
        text.forEach { append(if (it.isISOControl() || it in UNSHOWN) '\uFFFD' else it) }
    }

    /** "52 min left", "no expiry", on the router's clock. */
    fun expiryLabel(lease: UpnpLease, routerNow: Long): UiText {
        if (lease.expires == 0L) return UiText.res(R.string.upnp_expiry_none)
        if (routerNow <= 0L) return UiText.res(R.string.upnp_expiry_at, lease.expires)
        val left = lease.expires - routerNow
        return if (left <= 0L) UiText.res(R.string.upnp_expiry_expired) else left(left)
    }

    private fun left(seconds: Long): UiText = when {
        seconds < 60 -> UiText.plural(R.plurals.upnp_left_s, seconds.toInt())
        seconds < 3_600 -> UiText.plural(R.plurals.upnp_left_min, (seconds / 60).toInt())
        seconds < 86_400 -> UiText.res(R.string.upnp_left_h, seconds / 3_600, seconds % 3_600 / 60)
        else -> UiText.res(R.string.upnp_left_d, seconds / 86_400, seconds % 86_400 / 3_600)
    }

    /**
     * How many mappings the lease file lists, as far as the read went: "1000+" when the file is
     * longer than the read takes ([UpnpState.leasesCut]), since more may follow.
     */
    fun leaseCount(s: UpnpState): String = "${s.leases.size}${if (s.leasesCut) "+" else ""}"

    /**
     * OPEN NOW's count, and the hub's: only a running miniupnpd has a port open, so while it is
     * stopped this is 0, with no "+", however long the lease file is. What the file still lists
     * is said apart, with [leaseCount].
     */
    fun openCount(s: UpnpState): String = if (s.running) leaseCount(s) else "0"

    /**
     * The hub row's line: "IGD + NAT-PMP on · 3 open", "off", or that it isn't installed. The
     * count reads "1000+" when the lease file is longer than the read takes.
     */
    fun hubSummary(s: UpnpState): UiText {
        if (!s.installed) return UiText.res(R.string.upnp_hub_not_installed)
        val sw = switches(s.config)
        if (!sw.service) return UiText.res(R.string.common_off)
        // The protocols' own names, the same in every language.
        val on = listOfNotNull("IGD".takeIf { sw.igd }, "NAT-PMP".takeIf { sw.natpmp }).joinToString(" + ")
        return when {
            !s.running -> UiText.res(R.string.upnp_hub_not_running, on)
            // No lease file: there is no list to count.
            s.config.leaseFile == null -> UiText.res(R.string.upnp_hub_running, on)
            else -> UiText.res(R.string.upnp_hub_open, on, openCount(s))
        }
    }
}
