package com.vivekkaushik.wrtpulse.data

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import com.vivekkaushik.wrtpulse.R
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
    val leaseLabel: com.vivekkaushik.wrtpulse.text.UiText? = null,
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

/** One of the built-in snippets the Terminal offers; [title] is ours to translate, [command] is not. */
data class Snippet(@param:StringRes val title: Int, val command: String, val highlighted: Boolean = false)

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
    /** The demo's saved routers. Names, models, tags and addresses are router data; the status words are [resources]'. */
    fun routers(resources: Resources): List<Router> {
        fun clients(n: Int) = resources.getQuantityString(R.plurals.routers_demo_clients, n, n)
        fun dot(a: String, b: String) = resources.getString(R.string.common_list_dot, a, b)
        val snapshot = resources.getString(R.string.routers_demo_snapshot, "r26550")
        val seen = resources.getQuantityString(R.plurals.routers_demo_last_seen_days, 2, 2)
        val seenShort = resources.getQuantityString(R.plurals.routers_demo_last_seen_days_short, 2, 2)
        val reconnecting = resources.getString(R.string.routers_demo_reconnecting)
        return listOf(
            Router("home.gw", "GL.iNet GL-MT6000", "HOME", RouterStatus.Online, "82.44.19.7", clients(23), dot("GL-MT6000", clients(23)), null),
            Router("office.gw", "Linksys WRT3200ACM", "OFFICE", RouterStatus.Online, "195.13.88.2", clients(41), dot("WRT3200ACM", clients(41)), 18),
            Router("bpi-r3-lab", "Banana Pi BPI-R3", "LAB", RouterStatus.Reconnecting, "10.0.30.1", snapshot, dot("BPI-R3", reconnecting), null),
            Router("parents-ap", "TP-Link Archer C7 v2", "PARENTS", RouterStatus.Offline, null, seen, dot("Archer C7", seenShort), null),
        )
    }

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
        Snippet(R.string.snippets_pack_restart_wifi, "wifi reload", highlighted = true),
        Snippet(R.string.snippets_pack_dhcp_leases, "cat /tmp/dhcp.leases"),
        Snippet(R.string.snippets_pack_conntrack, "watch -n1 'wc -l /proc/net/nf_conntrack'"),
        Snippet(R.string.snippets_pack_restart_dnsmasq, "/etc/init.d/dnsmasq restart"),
        Snippet(R.string.snippets_pack_free_space, "df -h /overlay"),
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

    /**
     * What [com.vivekkaushik.wrtpulse.ops.Commands.DNS_STATE] prints on the demo router, as the
     * design draws it: a PPPoE uplink taking its ISP's two resolvers, no https-dns-proxy.
     */
    val dnsRaw: String = sectioned(
        listOf(
            "pkg" to "",
            "pids" to "",
            "boot" to "",
            "hdp" to "",
            "net" to """
                network.loopback=interface
                network.loopback.proto='static'
                network.lan=interface
                network.lan.proto='static'
                network.wan=interface
                network.wan.proto='pppoe'
                network.wan6=interface
                network.wan6.proto='dhcpv6'
            """.trimIndent(),
            "dhcp" to "dhcp.cfg01411c=dnsmasq\ndhcp.cfg01411c.resolvfile='/tmp/resolv.conf.d/resolv.conf.auto'",
            "resolv" to "# file /tmp/resolv.conf.d/resolv.conf.auto\n# Interface wan\nnameserver 194.168.4.100\nnameserver 194.168.8.100",
            "changes" to "0",
            "dump" to """{"interface":[{"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan","ipv4-address":[{"address":"192.168.1.1","mask":24}]},""" +
                """{"interface":"wan","up":true,"proto":"pppoe","device":"eth1","l3_device":"pppoe-wan","metric":0,"ipv4-address":[{"address":"82.44.19.7","mask":32}],"route":[{"target":"0.0.0.0","mask":0,"nexthop":"82.44.19.1"}],"dns-server":["194.168.4.100","194.168.8.100"]}]}""",
            "fw" to "firewall.@zone[1]=zone\nfirewall.@zone[1].name='wan'\nfirewall.@zone[1].network='wan' 'wan6'",
        )
    )

    /** The demo router's DNS, parsed the way a live read is. */
    val dns = com.vivekkaushik.wrtpulse.ops.Dns.state(dnsRaw)

    /** The lookup the demo's card shows, parsed from what busybox nslookup prints. */
    val dnsLookup = com.vivekkaushik.wrtpulse.ops.Dns.lookup(
        "openwrt.org",
        sectioned(
            listOf(
                "t0" to "300000.12",
                "out" to "Server:\t\t127.0.0.1\nAddress:\t127.0.0.1:53\n\nNon-authoritative answer:\nName:\topenwrt.org\nAddress: 64.226.122.113\n",
                "t1" to "300000.43",
                "rc" to "0",
            )
        ),
    )

    /**
     * What [com.vivekkaushik.wrtpulse.ops.Commands.CRON_STATE] prints on the demo router, as the
     * design draws it: a nightly reboot and a guest Wi-Fi window from the app, a backup script
     * of the user's, and the mesh watch.
     */
    val cronRaw: String = sectioned(
        listOf(
            "crontab" to """
                0 3 * * 0 /root/backup-config.sh
                * * * * * /usr/bin/wrtpulse-meshwatch
                0 4 * * * sleep 70 && touch /etc/banner && reboot # wrtpulse:s1
                0 23 * * * uci set wireless.wrtpulse_guest.disabled=1 && uci commit wireless && wifi reload # wrtpulse:s2-off
                0 6 * * * uci set wireless.wrtpulse_guest.disabled=0 && uci commit wireless && wifi reload # wrtpulse:s2-on
            """.trimIndent(),
            "cron" to "file\npresent\nenabled\nrunning",
            "date" to "2026-12-05T20:41:00",
            "zone" to "Asia/Kolkata",
            "wireless" to """
                wireless.radio0=wifi-device
                wireless.radio0.band='2g'
                wireless.radio1=wifi-device
                wireless.radio1.band='5g'
                wireless.default_radio0=wifi-iface
                wireless.default_radio0.device='radio0'
                wireless.default_radio0.mode='ap'
                wireless.default_radio0.ssid='Casa'
                wireless.default_radio1=wifi-iface
                wireless.default_radio1.device='radio1'
                wireless.default_radio1.mode='ap'
                wireless.default_radio1.ssid='Casa'
                wireless.iot=wifi-iface
                wireless.iot.device='radio0'
                wireless.iot.mode='ap'
                wireless.iot.ssid='Casa-IoT'
                wireless.wrtpulse_guest=wifi-iface
                wireless.wrtpulse_guest.device='radio1'
                wireless.wrtpulse_guest.mode='ap'
                wireless.wrtpulse_guest.ssid='Casa-Guest'
            """.trimIndent(),
        )
    )

    /** The demo router's crontab, parsed the way a live read is. */
    val cron = com.vivekkaushik.wrtpulse.ops.Cron.state(cronRaw)

    /**
     * Clients › Usage's devices, as the design draws them: name, MAC, November's traffic in GB,
     * and whether it is on the network now.
     */
    private val usageDevices = listOf(
        listOf("living-room-tv", "54:60:09:2c:8a:11", 148.0, true),
        listOf("xbox-series-s", "7c:ed:8d:41:0e:92", 64.2, true),
        listOf("pixel-8", "aa:5c:1e:88:04:2b", 41.8, true),
        listOf("kids-tablet", "f0:27:2d:3b:91:7e", 30.5, true),
        listOf("old-thinkpad", "54:ee:75:12:aa:03", 10.3, false),
        listOf("hp-envy-printer", "a4:5d:36:7a:10:c8", 0.4, true),
        listOf("macbook-pro", "3c:22:fb:90:11:5e", 21.7, true),
        listOf("synology-nas", "00:11:32:6f:b2:44", 12.9, true),
        listOf("chromecast-living", "54:60:09:2c:8a:12", 6.1, true),
        listOf("echo-dot", "68:54:fd:0c:33:a1", 3.8, true),
        listOf("ring-doorbell", "34:3e:a4:71:5c:09", 3.2, true),
        listOf("esp32-sensor", "24:6f:28:ae:52:c0", 0.2, true),
        listOf("guest-iphone", "d2:1f:6b:44:90:7a", 2.6, false),
        listOf("switch-lite", "98:41:5c:2e:07:bb", 0.8, false),
    )

    /** The demo devices by MAC, for names and the OFFLINE tag. */
    val usageNames: Map<String, Client> = usageDevices.associate { d ->
        val mac = d[1] as String
        mac to Client(d[0] as String, "—", mac, "", if (d[3] as Boolean) 3 else -1, offline = !(d[3] as Boolean))
    }

    /**
     * What [com.vivekkaushik.wrtpulse.ops.Commands.USAGE_STATE] prints on the demo router: nlbwmon
     * counting by day since 1 Oct, in RAM, at 20:41 on 5 Dec in Asia/Kolkata, with a period file
     * for every day from 1 Nov to 4 Dec and today in memory.
     */
    val usageRaw: String by lazy {
        val clock = java.time.LocalDateTime.of(2026, 12, 5, 20, 41).toEpochSecond(java.time.ZoneOffset.ofHoursMinutes(5, 30))
        val days = generateSequence(java.time.LocalDate.of(2026, 11, 1)) { it.plusDays(1) }
            .takeWhile { it.isBefore(java.time.LocalDate.of(2026, 12, 5)) }.toList()
        // A day's share of the month: weekends and a mid-month spike, never the same twice.
        fun csv(day: Int, scale: Double): String = buildString {
            append("\"mac\"\t\"conns\"\t\"rx_bytes\"\t\"rx_pkts\"\t\"tx_bytes\"\t\"tx_pkts\"\n")
            usageDevices.forEachIndexed { i, d ->
                val wave = 0.7 + 0.6 * ((day * 7 + i * 3) % 10) / 9.0 + if (day % 7 == 0 || day % 7 == 6) 0.35 else 0.0
                val bytes = ((d[2] as Double) * 1e9 / 30 * wave * scale).toLong()
                if (bytes <= 0) return@forEachIndexed
                val rx = bytes * 9 / 10
                append("\"${d[1]}\"\t${40 + i}\t$rx\t${rx / 1200}\t${bytes - rx}\t${(bytes - rx) / 600}\n")
            }
        }
        val stamps = days.map { "%04d%02d%02d".format(it.year, it.monthValue, it.dayOfMonth) }.reversed()
        sectioned(
            listOf(
                "bin" to "/usr/sbin/nlbw",
                "uci" to """
                    nlbwmon.@nlbwmon[0]=nlbwmon
                    nlbwmon.@nlbwmon[0].netlink_buffer_size='524288'
                    nlbwmon.@nlbwmon[0].commit_interval='24h'
                    nlbwmon.@nlbwmon[0].refresh_interval='30s'
                    nlbwmon.@nlbwmon[0].database_directory='/var/lib/nlbwmon'
                    nlbwmon.@nlbwmon[0].database_generations='62'
                    nlbwmon.@nlbwmon[0].database_interval='2026-10-01/1'
                    nlbwmon.@nlbwmon[0].database_limit='10000'
                """.trimIndent(),
                "changes" to "",
                "service" to """{"nlbwmon":{"instances":{"instance1":{"running":true,"pid":2210,"command":["/usr/sbin/nlbwmon","-o","/var/lib/nlbwmon","-b","524288","-i","24h","-r","30s","-p","/usr/share/nlbwmon/protocols","-G","62","-I","2026-10-01/1","-L","10000","-Z","-s","192.168.1.0/24"]}}}}""",
                "clock" to "$clock +0530 2026-12-05",
                "dir" to "/var/lib/nlbwmon",
                "fs" to "tmpfs 247520 3260 244260 1% /tmp",
                "etc" to "overlayfs:/overlay 7744 1036 6708 13% /",
                "count" to "${stamps.size}",
                "files" to stamps.joinToString("\n") { "$it.db.gz ${3800 + it.takeLast(2).toInt() * 37}" },
                // Today is a working day so far: 20 h 41 min into it, counted from 05:30.
                "now" to csv(5, 0.62),
            ) + stamps.map { st -> "t$st" to csv(st.takeLast(2).toInt() + if (st.startsWith("202612")) 30 else 0, 1.0) }
        )
    }

    /** The demo router's usage, parsed the way a live read is. */
    val usage: com.vivekkaushik.wrtpulse.ops.UsageState by lazy { com.vivekkaushik.wrtpulse.ops.Usage.state(usageRaw) }

    private fun sectioned(parts: List<Pair<String, String>>): String =
        parts.joinToString("") { (name, body) -> "${com.vivekkaushik.wrtpulse.ops.Commands.SECTION} $name\n$body\n" }

    /** The demo wg0's public key: the one the mock's config shows (`hG7fQ2xkV1pR…Kq4TzAM=`). */
    const val WG_SERVER_KEY = "hG7fQ2xkV1pRzYqN0aS3dL5eW8tK9mJ2cU4vKq4TzAM="

    /** The WireGuard part of uci network on the demo router, as [com.vivekkaushik.wrtpulse.ops.Commands.WG_UCI] reads it. */
    private val wgUci = """
        network.loopback=interface
        network.lan=interface
        network.wan=interface
        network.wg0=interface
        network.wg0.proto='wireguard'
        network.wg0.listen_port='51820'
        network.wg0.addresses='10.8.0.1/24'
        network.@wireguard_wg0[0]=wireguard_wg0
        network.@wireguard_wg0[0].description='pixel-8'
        network.@wireguard_wg0[0].public_key='kP3vXw2nY7rT1sQ9wE5uI8oP4aS6dF2gH0jK3l8d9xQ='
        network.@wireguard_wg0[0].allowed_ips='10.8.0.2/32'
        network.@wireguard_wg0[1]=wireguard_wg0
        network.@wireguard_wg0[1].description='old-thinkpad'
        network.@wireguard_wg0[1].public_key='Zt81LmQeR4tY6uI8oP0aS2dF4gH6jK8lZ0xC2v47fKc='
        network.@wireguard_wg0[1].allowed_ips='10.8.0.4/32'
    """.trimIndent()

    /**
     * What [com.vivekkaushik.wrtpulse.ops.Commands.WG_STATE] prints on the demo router: the
     * mock's wg0 on 10.8.0.1/24, port 51820, with pixel-8 (.2, seen a minute ago) and
     * old-thinkpad (.4, six days ago). The keys are blanked as the router's read leaves them.
     */
    val wgRaw: String = sectioned(
        listOf(
            "now" to "1764950000",
            "wg" to "/usr/bin/wg",
            "client" to "192.168.1.34",
            "route" to "192.168.1.34 dev br-lan src 192.168.1.1",
            "uci" to wgUci,
            "dump" to listOf(
                "wg0\t(hidden)\t$WG_SERVER_KEY\t51820\toff",
                "wg0\tkP3vXw2nY7rT1sQ9wE5uI8oP4aS6dF2gH0jK3l8d9xQ=\t(none)\t203.0.113.38:38412\t10.8.0.2/32\t1764949958\t1200000000\t148000000\toff",
                "wg0\tZt81LmQeR4tY6uI8oP0aS2dF4gH6jK8lZ0xC2v47fKc=\t(none)\t198.51.100.117:53310\t10.8.0.4/32\t1764431600\t3400000000\t212000000\t25",
            ).joinToString("\n"),
        )
    )

    /** The demo router's WireGuard, parsed the way a live read is. */
    val wg = com.vivekkaushik.wrtpulse.ops.Parsers.wgState(wgRaw)

    /**
     * What [com.vivekkaushik.wrtpulse.ops.Commands.wgPeerPrepare] prints on the demo router, for
     * a new peer whose public key is [pub]: the DDNS names come from [ddnsRaw], the LAN and WAN
     * from its netifd dump.
     */
    fun wgPrepRaw(pub: String): String {
        val ddns = com.vivekkaushik.wrtpulse.ops.Parsers.sections(ddnsRaw)
        return sectioned(
            listOf(
                "dir" to "/tmp/wrtpulse-wg.Dem0Ab",
                "pub" to pub,
                "server" to WG_SERVER_KEY,
                "hosts" to ddns["uci"].orEmpty().lines()
                    .filter { Regex("""^ddns\.[^.=]+\.(enabled|lookup_host|use_ipv6)=""").containsMatchIn(it) }
                    .joinToString("\n"),
                "dump" to ddns["dump"].orEmpty(),
                "changes" to "0",
                "uci" to wgUci,
            )
        )
    }

    /** The form's facts on the demo router's wg0. */
    fun wgPrep(pub: String): com.vivekkaushik.wrtpulse.ops.WgPeerPrep? =
        wg.interfaces.firstOrNull { it.name == "wg0" }?.let { com.vivekkaushik.wrtpulse.ops.WgAdd.prep(wgPrepRaw(pub), it) }

    /**
     * System › Change journal (#25) in demo mode: the design's entries, timed back from [nowMs].
     * Masked, as stored entries are; worded by [text] in the language on screen, as real entries are.
     */
    fun journal(nowMs: Long, text: (com.vivekkaushik.wrtpulse.text.UiText) -> String): List<JournalEntry> {
        fun ago(minutes: Long): Long = nowMs - minutes * 60_000L
        fun t(@StringRes id: Int, vararg args: Any): String = text(com.vivekkaushik.wrtpulse.text.UiText.res(id, *args))
        val r = "demo"
        val noneArmed = t(R.string.common_rollback_none)
        return listOf(
            JournalEntry(
                1, r, ago(12), JournalArea.Clients, t(R.string.clients_journal_pause, "kids-tablet", "21:40"), t(R.string.tab_clients),
                JournalResult.Kept, exitCode = 0, readBack = t(R.string.clients_paused_live, "21:40"), rollback = noneArmed,
                commands = listOf("nft add rule inet fw4 wrtpulse_pause ether saddr 3a:91:c4:0e:22:71 drop comment \"until 21:40\""),
            ),
            JournalEntry(
                2, r, ago(40), JournalArea.Firewall, t(R.string.journal_demo_title_block, "hp-envy-printer", "wan"),
                t(R.string.journal_demo_screen_rules),
                JournalResult.Kept, exitCode = 0, readBack = t(R.string.journal_demo_rule_present, "REJECT"),
                rollback = t(R.string.common_rollback_disarmed, 15),
                diff = listOf(
                    "+ firewall.@rule[12]=rule",
                    "+ firewall.@rule[12].name='block-printer-wan'",
                    "+ firewall.@rule[12].src='lan'",
                    "+ firewall.@rule[12].src_ip='192.168.1.60'",
                    "+ firewall.@rule[12].dest='wan'",
                    "+ firewall.@rule[12].target='REJECT'",
                ),
                commands = listOf("uci commit firewall && /etc/init.d/firewall reload"),
            ),
            JournalEntry(
                3, r, ago(54), JournalArea.Firewall, t(R.string.journal_demo_title_zone, "lan", "ACCEPT", "REJECT"),
                t(R.string.journal_demo_screen_zones),
                JournalResult.RolledBack, why = t(R.string.journal_demo_why_no_reply), exitCode = null,
                readBack = t(R.string.journal_demo_unconfirmed), rollback = t(R.string.common_rollback_put_back, 15),
                diff = listOf("- firewall.@zone[0].input='ACCEPT'", "+ firewall.@zone[0].input='REJECT'"),
                commands = listOf("uci commit firewall && /etc/init.d/firewall reload"),
            ),
            JournalEntry(
                4, r, ago(81), JournalArea.Wireless, t(R.string.journal_title_from_to, "radio0.channel", "6", "11"), t(R.string.wifi_journal_screen),
                JournalResult.Kept, exitCode = 0, readBack = t(R.string.wifi_journal_reread), rollback = t(R.string.wifi_journal_no_rollback),
                diff = listOf("- radio0.channel='6'", "+ radio0.channel='11'"),
                commands = listOf("uci commit wireless && wifi reload"),
            ),
            JournalEntry(
                5, r, ago(1_355), JournalArea.Wireless, t(R.string.journal_demo_title_guest_key), t(R.string.guest_journal_screen),
                JournalResult.Kept, exitCode = 0, readBack = t(R.string.guest_done_on), rollback = noneArmed,
                diff = listOf("- wrtpulse_guest_ap0.key='${JournalMask.MASK}'", "+ wrtpulse_guest_ap0.key='${JournalMask.MASK}'"),
                commands = listOf("uci commit wireless && wifi reload"),
            ),
            JournalEntry(
                6, r, ago(1_390), JournalArea.System, t(R.string.journal_demo_title_install, "sqm-scripts"), t(R.string.sqm_journal_screen),
                JournalResult.Failed, why = t(R.string.common_failed, t(R.string.journal_demo_why_download, 255)), exitCode = 255,
                commands = listOf("opkg update && opkg install sqm-scripts"),
            ),
            JournalEntry(
                7, r, ago(1_418), JournalArea.System, t(R.string.system_hostname_journal_title, "OpenWrt", "home-gw"), t(R.string.tab_system),
                JournalResult.Kept, exitCode = 0, readBack = t(R.string.system_hostname_journal_took), rollback = noneArmed,
                commands = listOf("uci set system.@system[0].hostname='home-gw' && uci commit system && /etc/init.d/system reload"),
            ),
        )
    }

    const val SAVED_HOST_KEY = "SHA256:Ml3f9K2vQ8xJ4nP7wRsT1uYbC6dE0aGhIjLmN5oZqXk"
    const val NEW_HOST_KEY = "SHA256:e177vBqU3cW9kD5mA8sF2gH6jK1lZ4xN7pR0tY3uQmR"
}
