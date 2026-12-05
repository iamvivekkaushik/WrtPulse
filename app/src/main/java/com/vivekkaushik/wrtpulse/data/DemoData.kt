package com.vivekkaushik.wrtpulse.data

import androidx.compose.ui.graphics.Color
import com.vivekkaushik.wrtpulse.ops.ScheduleState
import com.vivekkaushik.wrtpulse.ui.theme.Wrt

enum class RouterStatus { Online, Reconnecting, Offline, Saved }

data class Router(
    val name: String,
    val model: String,
    val tag: String,
    val status: RouterStatus,
    val wanIp: String?,
    val detail: String,      // third line on the list card ("23 clients", "snapshot r26550", "last seen 2 d ago")
    val switcherDetail: String,
    val latencyMs: Int?,     // null while not connected
    /** A mesh node of another saved router: a small tag on the card, not words in the status. */
    val meshNode: Boolean = false,
)

data class Client(
    val name: String,
    val ip: String,
    val mac: String,
    val network: String,     // "Casa · 5G"
    val bars: Int,           // 1..4 wireless signal, -1 wired, -2 blocked
    val editable: Boolean = false,
    val blocked: Boolean = false,
    val offline: Boolean = false,
    val signalDbm: Int? = null,
    val leaseLabel: String? = null,
    val downMbps: Float? = null,
    val upMbps: Float? = null,
    /** Cumulative traffic this nlbwmon accounting period, when nlbwmon is installed. */
    val usageDown: Long? = null,
    val usageUp: Long? = null,
    val apps: List<Pair<String, Long>> = emptyList(),
    /** Address reserved for this MAC in dnsmasq, when one is set. */
    val staticIp: String? = null,
    /** The pause rule's end and the time left, read back from the router; null when not paused. */
    val pause: PauseState? = null,
    /** Its bedtime windows, read back from the router, and where the router's clock is among them. */
    val schedule: ScheduleState? = null,
) {
    val usageTotal: Long get() = (usageDown ?: 0) + (usageUp ?: 0)

    /** Amber for a weak signal (one bar or none). Read when drawn, so it follows the theme. */
    val barColor: Color get() = if (bars <= 1) Wrt.Amber else Wrt.Green

    val paused: Boolean get() = pause != null

    /** In a bedtime window now, by the router's clock. */
    val bedtime: Boolean get() = schedule?.active == true

    /**
     * On the LAN cable right now. Wired and offline clients both carry `bars = -1`, so the
     * two are only distinguishable together with [offline] — reading `bars < 0` alone made a
     * live wired client render exactly like a device that had gone away.
     */
    val wired: Boolean get() = bars < 0 && !offline
}

data class Ssid(
    val name: String,
    val bands: List<String>,
    val clients: Int,
    val enabled: Boolean,
)

data class Snippet(val title: String, val command: String, val highlighted: Boolean = false)

data class LogTemplate(val tone: LogTone, val src: String, val msg: String, val tok: String)

/**
 * The colour a log line's source is drawn in, kept as a role rather than a colour so that
 * lines read before a theme switch are drawn in the new theme like the rest.
 */
enum class LogTone {
    Red, Amber, Blue, Accent, Tertiary, Secondary;

    val color: Color
        get() = when (this) {
            Red -> Wrt.Red
            Amber -> Wrt.Amber
            Blue -> Wrt.Blue
            Accent -> Wrt.AccentInk
            Tertiary -> Wrt.TextTertiary
            Secondary -> Wrt.TextSecondary
        }
}

data class LogLine(val time: String, val tone: LogTone, val src: String, val msg: String, val tok: String, val raw: String = "") {
    val color: Color get() = tone.color

    /**
     * What the Logs search matches: the line as the router printed it, which is what Copy line
     * takes. The demo's made-up lines have no raw text, so theirs is put together from what shows.
     */
    val searchText: String
        get() = raw.ifEmpty { listOf(time, src, msg, tok).filter { it.isNotEmpty() }.joinToString(" ") }
}

object Demo {
    val routers = listOf(
        Router("home.gw", "GL.iNet GL-MT6000", "HOME", RouterStatus.Online, "82.44.19.7", "23 clients", "GL-MT6000 · 23 clients", null),
        Router("office.gw", "Linksys WRT3200ACM", "OFFICE", RouterStatus.Online, "195.13.88.2", "41 clients", "WRT3200ACM · 41 clients", 18),
        Router("bpi-r3-lab", "Banana Pi BPI-R3", "LAB", RouterStatus.Reconnecting, "10.0.30.1", "snapshot r26550", "BPI-R3 · reconnecting…", null),
        Router("parents-ap", "TP-Link Archer C7 v2", "PARENTS", RouterStatus.Offline, null, "last seen 2 d ago", "Archer C7 · last seen 2 d", null),
    )

    val clients = listOf(
        Client("pixel-8", "192.168.1.34", "aa:5c:1e:88:04:2b", "Casa · 5G", 4, editable = true),
        Client("macbook-pro", "192.168.1.21", "3c:22:fb:90:11:5e", "Casa · 5G", 3),
        Client("chromecast-living", "192.168.1.48", "54:60:09:2c:8a:11", "Casa-IoT · 2.4G", 2),
        Client("esp32-sensor", "192.168.1.87", "24:6f:28:ae:52:c0", "Casa-IoT · 2.4G", 1),
        Client("synology-nas", "192.168.1.10", "00:11:32:6f:b2:44", "LAN · 2.5G", -1),
        Client("unknown-device", "—", "e8:9f:80:1d:33:7a", "", -2, blocked = true),
    )

    val ssids = listOf(
        Ssid("Casa", listOf("2.4G", "5G"), 14, true),
        Ssid("Casa-IoT", listOf("2.4G"), 8, true),
        Ssid("Casa-Guest", listOf("5G"), 0, false),
    )

    val snippets = listOf(
        Snippet("Restart Wi-Fi", "wifi reload", highlighted = true),
        Snippet("Show DHCP leases", "cat /tmp/dhcp.leases"),
        Snippet("Live conntrack", "watch -n1 'wc -l /proc/net/nf_conntrack'"),
        Snippet("Restart dnsmasq", "/etc/init.d/dnsmasq restart"),
        Snippet("Free space", "df -h /overlay"),
    )

    val logPool = listOf(
        LogTemplate(LogTone.Blue, "dnsmasq-dhcp", "DHCPACK(br-lan)", "192.168.1.34 pixel-8"),
        LogTemplate(LogTone.Amber, "hostapd", "wlan1: STA associated", "aa:5c:1e:88:04:2b"),
        LogTemplate(LogTone.Tertiary, "kernel", "br-lan: port 3 entered forwarding state", ""),
        LogTemplate(LogTone.Red, "firewall", "DROP wan in tcp dpt:23 src", "203.0.113.9"),
        LogTemplate(LogTone.Blue, "dnsmasq-dhcp", "DHCPREQUEST(br-lan)", "192.168.1.87 esp32-a1"),
        LogTemplate(LogTone.Accent, "dropbear", "Pubkey auth succeeded for root from", "192.168.1.34"),
        LogTemplate(LogTone.Amber, "hostapd", "wlan0: STA disassociated", "3c:22:fb:90:11:5e"),
        LogTemplate(LogTone.Tertiary, "kernel", "eth1: link up, 2500 Mbps full duplex", ""),
        LogTemplate(LogTone.Blue, "dnsmasq", "using nameserver", "9.9.9.9#53"),
        LogTemplate(LogTone.Red, "firewall", "REJECT lan→wan udp dpt:445 src", "192.168.1.62"),
    )

    /** What [com.vivekkaushik.wrtpulse.ops.Commands.TEMPS] prints on a GL-MT6000 (MT7986). */
    val tempsRaw = """
        /sys/class/thermal/thermal_zone0/type:cpu-thermal
        /sys/class/thermal/thermal_zone0/temp:54012
        /sys/class/hwmon/hwmon0/name:cpu_thermal
        /sys/class/hwmon/hwmon0/temp1_input:54012
        /sys/class/hwmon/hwmon1/name:mt7915_phy0
        /sys/class/hwmon/hwmon1/temp1_input:47000
        /sys/class/hwmon/hwmon2/name:mt7915_phy1
        /sys/class/hwmon/hwmon2/temp1_input:51000
        /sys/class/thermal/thermal_zone0/hwmon0/name:cpu_thermal
        /sys/class/ieee80211/phy0/hwmon1/name:mt7915_phy0
        /sys/class/ieee80211/phy1/hwmon2/name:mt7915_phy1
        /sys/class/net/phy0-ap0/phy80211/name:phy0
        /sys/class/net/phy1-ap0/phy80211/name:phy1
    """.trimIndent()

    /** The demo router's sensors, read the way a live one's are: the mock's three. */
    val temps = com.vivekkaushik.wrtpulse.ops.Thermal.parse(
        tempsRaw,
        mapOf("phy0-ap0" to "2.4G", "phy1-ap0" to "5G"),
    )

    /** The Logs screen's Kernel buffer source in demo mode: `dmesg` as a router prints it. */
    val dmesg = listOf(
        "[    0.000000] Booting Linux on physical CPU 0x0000000000 [0x410fd034]",
        "[    0.000000] Linux version 6.6.73 (builder@buildhost) (aarch64-openwrt-linux-musl-gcc (OpenWrt GCC 13.3.0 r28427-6df0e3d02a) 13.3.0, GNU ld (GNU Binutils) 2.42) #0 SMP Mon Feb  3 13:22:49 2025",
        "[    0.000000] Machine model: GL.iNet GL-MT6000",
        "[    0.000000] Memory: 1003928K/1048576K available (9408K kernel code, 1020K rwdata, 2748K rodata, 448K init, 380K bss, 44648K reserved, 0K cma-reserved)",
        "[    1.204561] mtk_soc_eth 15100000.ethernet eth0: mediatek frame engine at 0xffffffc081780000, irq 123",
        "[   11.902133] kmodloader: loading kernel modules from /etc/modules.d/*",
        "[   12.011840] Loading modules backported from Linux version v6.12.6-0-ge9d65b48ce1a",
        "[   12.019412] Backport generated by backports.git v6.1.110-1-35-g410656ef04d2",
        "[   12.418221] mt7915e 0000:01:00.0: enabling device (0000 -> 0002)",
        "[   12.512709] mt7915e 0000:01:00.0: HW/SW Version: 0x8a108a10, Build Time: 20230202144915a",
        "[   12.587330] mt7915e 0000:01:00.0: WM Firmware Version: ____000000, Build Time: 20230202145005",
        "[   12.644915] mt7915e 0000:01:00.0: WA Firmware Version: DEV_000000, Build Time: 20230202143332",
        "[   13.208447] PPP generic driver version 2.4.2",
        "[   13.215090] NET: Registered PF_PPPOX protocol family",
        "[   13.286654] kmodloader: done loading kernel modules from /etc/modules.d/*",
        "[   15.920118] mtk_soc_eth 15100000.ethernet eth0: Link is Up - 2.5Gbps/Full - flow control rx/tx",
        "[   15.934772] br-lan: port 1(lan1) entered blocking state",
        "[   15.940021] br-lan: port 1(lan1) entered disabled state",
        "[   16.011406] br-lan: port 1(lan1) entered forwarding state",
        "[   18.552190] IPv6: ADDRCONF(NETDEV_CHANGE): phy0-ap0: link becomes ready",
    )

    /**
     * What [com.vivekkaushik.wrtpulse.ops.Commands.DDNS_STATE] prints on the demo router (25.12,
     * ddns-scripts 2.8.7): the mock's DuckDNS name and a Cloudflare one, both in sync with the WAN
     * address, the passwords already blanked as the router's read leaves them.
     */
    val ddnsRaw: String = listOf(
        "ddns" to "present 2.8.7-1",
        "procd" to "procd",
        "boot" to "enabled",
        "providers" to "duckdns.org\ndynv6.com\ncloudflare.com-v4\nno-ip.com",
        "tls" to "ca\ncurl\nuclient-fetch\nustream-ssl",
        "uci" to """
            ddns.global=ddns
            ddns.duckdns=service
            ddns.duckdns.enabled='1'
            ddns.duckdns.service_name='duckdns.org'
            ddns.duckdns.lookup_host='home-gw.duckdns.org'
            ddns.duckdns.domain='home-gw'
            ddns.duckdns.username='home-gw'
            ddns.duckdns.password='wrtpulse-secret-set'
            ddns.duckdns.interface='wan'
            ddns.duckdns.ip_source='network'
            ddns.duckdns.ip_network='wan'
            ddns.duckdns.use_https='1'
            ddns.duckdns.cacert='/etc/ssl/certs/ca-certificates.crt'
            ddns.cloudflare=service
            ddns.cloudflare.enabled='1'
            ddns.cloudflare.service_name='cloudflare.com-v4'
            ddns.cloudflare.lookup_host='vpn.example.net'
            ddns.cloudflare.domain='vpn@example.net'
            ddns.cloudflare.username='Bearer'
            ddns.cloudflare.password='wrtpulse-secret-set'
            ddns.cloudflare.interface='wan'
            ddns.cloudflare.ip_source='network'
            ddns.cloudflare.ip_network='wan'
            ddns.cloudflare.use_https='1'
            ddns.cloudflare.cacert='/etc/ssl/certs/ca-certificates.crt'
        """.trimIndent(),
        "changes" to "0",
        "uptime" to "300000",
        "now" to "1764950000",
        "run" to "duckdns.ip 82.44.19.7\nduckdns.update 291960\nduckdns.nextcheck 300420\nduckdns.pid 4312 alive\n" +
            "cloudflare.ip 82.44.19.7\ncloudflare.update 280200\ncloudflare.nextcheck 300180\ncloudflare.pid 4330 alive",
        "dump" to """{"interface":[{"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan","ipv4-address":[{"address":"192.168.1.1","mask":24}]},""" +
            """{"interface":"wan","up":true,"proto":"dhcp","device":"eth1","l3_device":"eth1","metric":0,"ipv4-address":[{"address":"82.44.19.7","mask":24}],"route":[{"target":"0.0.0.0","mask":0,"nexthop":"82.44.19.1"}]}]}""",
        "fw" to "firewall.@zone[1]=zone\nfirewall.@zone[1].name='wan'\nfirewall.@zone[1].network='wan' 'wan6'",
        "log" to """
            Fri Dec  5 13:43:51 2026 user.notice ddns-scripts[4330]: cloudflare: PID '4330' started at 2026-12-05 13:43
            Fri Dec  5 13:43:54 2026 user.notice ddns-scripts[4330]: cloudflare: Update successful - IP '82.44.19.7' send
            Fri Dec  5 17:12:03 2026 user.notice ddns-scripts[4312]: duckdns: PID '4312' started at 2026-12-05 17:12
            Fri Dec  5 17:12:06 2026 user.notice ddns-scripts[4312]: duckdns: Update successful - IP '82.44.19.7' send
        """.trimIndent(),
    ).joinToString("") { (name, body) -> "${com.vivekkaushik.wrtpulse.ops.Commands.SECTION} $name\n$body\n" }

    /** The demo router's dynamic DNS, parsed the way a live read is. */
    val ddns = com.vivekkaushik.wrtpulse.ops.Ddns.state(ddnsRaw)

    const val SAVED_HOST_KEY = "SHA256:Ml3f9K2vQ8xJ4nP7wRsT1uYbC6dE0aGhIjLmN5oZqXk"
    const val NEW_HOST_KEY = "SHA256:e177vBqU3cW9kD5mA8sF2gH6jK1lZ4xN7pR0tY3uQmR"
}
