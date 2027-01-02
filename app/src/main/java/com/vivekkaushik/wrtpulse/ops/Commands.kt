package com.vivekkaushik.wrtpulse.ops

/**
 * The shell WrtPulse runs on the router. Every command lives here so the app can honour its
 * promise to show the exact command behind any action.
 *
 * The dashboard deliberately uses ONE batched script per tick: a phone on Wi-Fi pays 5-20 ms
 * per round trip, and eight separate execs per second would cost more than the data is worth.
 */
object Commands {

    const val SECTION = "___wrt___"

    /** `ubus call system board` — model, board id, OpenWrt release. */
    const val BOARD = "ubus call system board"

    /**
     * From failsafe mode: mount the overlay, wipe it, reboot into a fresh install. The reboot
     * is detached because the reply cannot outlive it.
     */
    const val FAILSAFE_WIPE =
        "mount_root >/dev/null 2>&1; firstboot -y >/dev/null 2>&1; (sleep 1; reboot -f) >/dev/null 2>&1 & echo wiped"

    /**
     * Every temperature sensor, read by one `grep` (a subshell lists the hwmon inputs): `grep -H .` prints `path:value` for each
     * readable file and skips one whose driver refuses the read (an mt76 radio that is down).
     * Values are millidegrees; names come from `type` (thermal zones) and `name` (hwmon).
     * The last three globs only label: which hwmon is a thermal zone's own mirror, which hangs
     * off a Wi-Fi phy, and which netdev runs on which phy, so a radio's sensor can be given its
     * band. [Thermal.parse] reads it.
     *
     * A `drivetemp` chip (a SATA disk) is left out: reading it sends the drive a SMART command,
     * which on some drives resets the spin-down timer, so a 1 Hz poll would keep the disk awake.
     * Its name is still read; its temperatures come from [DISK_TEMPS], once, when the sheet opens.
     */
    const val TEMPS =
        "grep -H . /sys/class/thermal/thermal_zone*/type /sys/class/thermal/thermal_zone*/temp " +
            "/sys/class/hwmon/hwmon*/name \$(for d in /sys/class/hwmon/hwmon*; do n=; read -r n < \$d/name; " +
            "[ \"\$n\" = drivetemp ] || echo \$d/temp*_input \$d/temp*_label; done 2>/dev/null) " +
            "/sys/class/thermal/thermal_zone*/hwmon*/name /sys/class/ieee80211/*/hwmon*/name " +
            "/sys/class/ieee80211/*/device/hwmon/hwmon*/name /sys/class/net/*/phy80211/name 2>/dev/null || true"

    /** The `drivetemp` (disk) sensors [TEMPS] skips, in the same `path:value` form. */
    const val DISK_TEMPS =
        "for d in /sys/class/hwmon/hwmon*; do n=; read -r n < \$d/name; [ \"\$n\" = drivetemp ] && " +
            "grep -H . \$d/name \$d/temp*_input \$d/temp*_label; done 2>/dev/null; true"

    /** One tick of dashboard state. Sections are delimited so the parser can split cheaply. */
    val DASHBOARD_TICK = listOf(
        "echo $SECTION info" to "ubus call system info",
        "echo $SECTION stat" to "grep '^cpu ' /proc/stat",
        "echo $SECTION netdev" to "cat /proc/net/dev",
        "echo $SECTION overlay" to "df -k /overlay | tail -n1",
        // Every interface, so the upstream can be found by which one holds the default
        // route rather than by assuming it is called "wan".
        "echo $SECTION ifaces" to "ubus call network.interface dump 2>/dev/null || echo '{}'",
        // netifd already knows every wireless interface's SSID and answers over ubus in
        // ~30 ms of CPU; `iw dev` cost 230 ms and bare `iwinfo` 800 ms per tick on a QCA956x,
        // which at 1 Hz was a quarter to most of the router. Both stay as fallbacks.
        "echo $SECTION essid" to
            "ubus call network.wireless status 2>/dev/null || iw dev 2>/dev/null | grep -E 'Interface|ssid' || " +
            "iwinfo 2>/dev/null | grep ESSID || true",
        // A few sysfs reads in one process; a router with no sensors answers nothing.
        "echo $SECTION temp" to TEMPS,
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /** Wireless config as UCI key=value lines. */
    const val WIRELESS_CONFIG = "uci show wireless"

    /** Network config, read alongside it so a new uplink can be given an unused name. */
    const val NETWORK_CONFIG = "uci show network"

    /** Firewall config — which zone each network sits in, for the interface list. */
    const val FIREWALL_CONFIG = "uci show firewall"

    /** Every wireless netdev, from sysfs — no driver round trip, a few ms. */
    const val WIFI_IFACES = "for d in /sys/class/net/*; do [ -d \"\$d/phy80211\" ] && echo \"\${d##*/}\"; done"

    /**
     * Every wireless interface that is actually up: mode, channel, and a station's signal.
     *
     * `iw dev` plus one `iw dev <x> link` per interface, which is what tells a station's
     * signal and the BSSID it joined; bare `iwinfo` only where iw is missing. On a QCA956x
     * the iwinfo binary costs 0.8 s of CPU per run — it re-probes every phy through hostapd
     * at start-up — against 0.3 s for the iw pair; [Parsers.iwinfo] reads both shapes.
     */
    const val IWINFO =
        "if command -v iw >/dev/null 2>&1; then iw dev 2>/dev/null; " +
        "for i in \$($WIFI_IFACES); do echo \"# link \$i\"; iw dev \"\$i\" link 2>/dev/null; done; " +
        "else iwinfo 2>/dev/null; fi"

    /**
     * The channel widths each phy can actually run, from the capability lines of `iw phy`.
     * Read per phy rather than per interface so a radio whose AP is off is still known: the
     * width picker once offered 160 MHz to a QCA9886 that cannot do it, hostapd refused to
     * start, and the network vanished from every client.
     */
    const val PHY_CAPS =
        "for p in /sys/class/ieee80211/*; do n=\${p##*/}; echo \"# \$n\"; " +
        "iw phy \$n info 2>/dev/null | grep -E 'HT20/HT40|Supported Channel Width|VHT Capabilities|HE PHY Capabilities|HE[0-9]+/|EHT PHY|Beamformer'; done"

    /**
     * Every dBm value each running interface's driver will accept — the TX power picker.
     * rpcd's iwinfo module answers the same question over ubus for 66 ms of CPU where the
     * iwinfo binary takes a second per interface; the binary stays for images without rpcd.
     */
    const val TXPOWER_LISTS =
        "UB=; ubus list iwinfo >/dev/null 2>&1 && UB=1; for i in \$($WIFI_IFACES); do echo \"# \$i\"; " +
        "if [ -n \"\$UB\" ]; then ubus call iwinfo txpowerlist \"{\\\"device\\\":\\\"\$i\\\"}\" 2>/dev/null; " +
        "else iwinfo \$i txpowerlist 2>/dev/null; fi; done"

    /**
     * Associated stations per interface, so each SSID can report how many clients it has.
     * `iw station dump` is 16 ms of CPU per interface; `iwinfo assoclist` was 530 ms, and
     * the clients screen asks every five seconds. [Parsers.stations] reads both shapes.
     */
    const val ASSOC_COUNTS =
        "for i in \$($WIFI_IFACES); do echo \"# \$i\"; " +
        "if command -v iw >/dev/null 2>&1; then iw dev \"\$i\" station dump 2>/dev/null; " +
        "else iwinfo \$i assoclist 2>/dev/null; fi; done"

    /**
     * A sed that empties the value of every `key`, `*password`, `*passwd`, `*pwd` (an EAP-TLS
     * `priv_key_pwd`), `*secret` and `*psk*` field in ubus's JSON.
     */
    const val BLANK_WIFI_SECRETS =
        "sed -E 's/^([[:space:]]*\"(key[0-9]?|[a-z_]*password|[a-z_]*passwd|[a-z0-9_]*pwd|[a-z_]*secret|[a-z_]*psk[a-z_]*)\":[[:space:]]*)\".*\"(,?)[[:space:]]*\$/\\1\"\"\\3/'"

    /**
     * The background alert check (#17), and what the home-screen widget (#22) will reuse: one
     * read-only round trip, a few kB. Uptime from `ubus call system info`, overlay use, the
     * client sources [com.vivekkaushik.wrtpulse.data.Inventory.merge] already reads (leases,
     * neighbours, wireless status, stations), the upstream's byte counters (the default
     * route's device in /proc/net/dev, for an average rate between two checks), and whether
     * owut is there for the firmware alert. Nothing typed by anyone reaches it; it is a
     * constant. [com.vivekkaushik.wrtpulse.ops.Alerts.snapshot] reads it.
     */
    val ALERT_POLL = listOf(
        "echo $SECTION info" to "ubus call system info",
        "echo $SECTION overlay" to "df -k /overlay 2>/dev/null | tail -n1",
        "echo $SECTION leases" to "cat /tmp/dhcp.leases 2>/dev/null",
        "echo $SECTION neigh" to "ip neigh show",
        // Wireless status carries each network's config, passphrases included. Only the SSID
        // and band are wanted here, so every key/password/secret value is blanked on the router
        // and never reaches the phone (ubus prints one field per line).
        "echo $SECTION wifi" to "{ ubus call network.wireless status 2>/dev/null || echo '{}'; } | $BLANK_WIFI_SECRETS",
        "echo $SECTION assoc" to ASSOC_COUNTS,
        "echo $SECTION wan" to
            "d=\$(ip -4 route show default 2>/dev/null | awk '{for(i=1;i<NF;i++) if(\$i==\"dev\"){print \$(i+1); exit}}'); " +
            "[ -n \"\$d\" ] && grep \"^ *\$d:\" /proc/net/dev || true",
        "echo $SECTION tool" to DETECT_UPGRADE_TOOL,
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /** The raw uci lines behind one wifi-iface — what a long-press reveals. */
    fun showSection(section: String) = "uci show wireless.$section 2>/dev/null"

    /** Everything needed to build the client list, in one round trip. */
    val CLIENTS = listOf(
        "echo $SECTION leases" to "cat /tmp/dhcp.leases 2>/dev/null",
        "echo $SECTION neigh" to "ip neigh show",
        "echo $SECTION wifi" to "ubus call network.wireless status",
        "echo $SECTION assoc" to ASSOC_COUNTS,
        "echo $SECTION blocked" to "uci show firewall 2>/dev/null | grep wrtpulse-block- || true",
        // Pauses are read back from the rules themselves, with the router's own clock beside
        // them, so the time left on a row never comes from this phone's clock.
        "echo $SECTION paused" to "uci show firewall 2>/dev/null | grep -E '^firewall\\.${PAUSE_PREFIX}[0-9a-f]+\\.(src_mac|stop_date)=' || true",
        // Bedtime windows, the same way: their rules, read against the router's clock below.
        "echo $SECTION sched" to SCHED_READ,
        "echo $SECTION clock" to ROUTER_NOW,
        "echo $SECTION fw4" to "command -v fw4 2>/dev/null || true",
        "echo $SECTION resv" to "uci show dhcp 2>/dev/null | grep -i host || true",
        "echo $SECTION nlbwbin" to "command -v nlbw 2>/dev/null || true",
        "echo $SECTION nlbw" to "nlbw -c json 2>/dev/null || true",
        // The period nlbw -c json counts: with daily periods (Clients › Usage) it is today only,
        // and the "this period" strip adds the month's earlier days to it.
        "echo $SECTION nlbwint" to "uci -q get '${Usage.SECTION}.database_interval' || true",
        // What the WoL button runs. Stock OpenWrt has neither: busybox leaves its ether-wake
        // applet out, so without the etherwake package the button can only fail.
        "echo $SECTION wakebin" to "command -v etherwake 2>/dev/null || command -v ether-wake 2>/dev/null || true",
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /**
     * Renames the router itself — the name the kernel carries and DHCP and DNS neighbours
     * see — and applies it in place; `system reload` sets the kernel hostname without a
     * reboot. [hostname] has been through [routerHostname]-style cleaning, so it is only
     * letters, digits and dashes and needs no quoting beyond uci's.
     */
    fun setHostname(hostname: String): String =
        uciBatch(listOf("set system.@system[0].hostname='$hostname'"), "system", "/etc/init.d/system reload >/dev/null 2>&1; echo done")

    /** The install-consent plan for the usage meter the Clients screen offers. */
    val NLBW_PLAN: String = installPlan("nlbwmon")

    /** Installs, enables, and starts nlbwmon; succeeds only if the nlbw binary lands. */
    val NLBW_INSTALL: String =
        "if command -v apk >/dev/null; then apk update >/dev/null 2>&1; apk add nlbwmon >/dev/null 2>&1; " +
        "else opkg update >/dev/null 2>&1; opkg install nlbwmon >/dev/null 2>&1; fi; " +
        "/etc/init.d/nlbwmon enable 2>/dev/null; /etc/init.d/nlbwmon start 2>/dev/null; " +
        "command -v nlbw"

    /** The install-consent plan for etherwake, the sender the WoL button needs. */
    val WOL_PLAN: String = installPlan("etherwake")

    /** Installs etherwake; succeeds only if the binary lands. It is a tool, not a service. */
    val WOL_INSTALL: String =
        "if command -v apk >/dev/null; then apk update >/dev/null 2>&1; apk add etherwake >/dev/null 2>&1; " +
        "else opkg update >/dev/null 2>&1; opkg install etherwake >/dev/null 2>&1; fi; " +
        "command -v etherwake"

    /**
     * Drops the open connections of every address `ip neigh` holds for [mac], v4 and v6.
     * OpenWrt's kernel takes an address written to /proc/net/nf_conntrack and deletes each
     * connection to or from it. A write with neither `.` nor `:` in it, a bare newline
     * included, deletes every connection on the router instead, so only a word holding one
     * of them is ever written; a malformed address that has one is refused with EINVAL.
     * The loop never runs on empty output, and a kernel without the write support only
     * makes the echo fail quietly.
     */
    internal fun dropConnections(mac: String): String {
        val m = mac.lowercase()
        return "for a in \$(ip neigh show 2>/dev/null | awk 'tolower(\$5)==\"$m\" {print \$1}'); do " +
            "case \"\$a\" in *[.:]*) echo \"\$a\" 2>/dev/null > /proc/net/nf_conntrack || : ;; esac; done"
    }

    /**
     * Cuts a client's WAN access with a named REJECT rule; reversed by [unblockClient].
     *
     * The source is any zone, not just `lan`: a device on an IoT or guest network enters
     * from its own zone, and a lan-only rule would load and never match it. Both firewalls
     * put a `src '*'` rule with a dest zone in the main forward chain ahead of the zone
     * jumps, and reject only what is headed for wan, so the LAN stays reachable: fw4 jumps
     * to `reject_to_wan`, fw3 (21.02) to `zone_wan_dest_REJECT`. Rules written before this
     * with `src='lan'` keep their name, so [unblockClient] still removes them.
     *
     * Both firewalls accept established flows before any rule, and flow offloading skips
     * the rules entirely, so after the reload the device's open connections are dropped
     * ([dropConnections]); otherwise a stream already running would carry on.
     */
    fun blockClient(mac: String): String = listOf(
        "uci add firewall rule >/dev/null",
        "uci set firewall.@rule[-1].name='wrtpulse-block-$mac'",
        "uci set firewall.@rule[-1].src='*'",
        "uci set firewall.@rule[-1].dest='wan'",
        "uci set firewall.@rule[-1].src_mac='$mac'",
        "uci set firewall.@rule[-1].proto='all'",
        "uci set firewall.@rule[-1].target='REJECT'",
        "uci commit firewall",
        "/etc/init.d/firewall reload >/dev/null 2>&1",
        dropConnections(mac),
    ).joinToString(" && ")

    fun unblockClient(mac: String): String =
        "s=\$(uci show firewall | grep \"wrtpulse-block-$mac\" | cut -d. -f2); " +
        "[ -n \"\$s\" ] && uci delete firewall.\$s && uci commit firewall && " +
        "/etc/init.d/firewall reload >/dev/null 2>&1; :"

    /** The router's wall clock in the form fw4 takes for `stop_date`. */
    const val ROUTER_NOW = "date '+%Y-%m-%dT%H:%M:%S'"

    /** Section names of the app's pause rules: `wrtpulse_pause_` and the MAC without colons. */
    const val PAUSE_PREFIX = "wrtpulse_pause_"

    /**
     * Every bedtime rule's type line and the options a window is read back from — the Clients
     * list's share of `uci show firewall` ([Parsers.schedules]). Only those lines, since it runs
     * every few seconds.
     */
    const val SCHED_READ =
        "uci show firewall 2>/dev/null | grep -E '^firewall\\.${Schedules.PREFIX}[0-9a-f]{12}_[0-9]+[ab](=|\\.(name|src_mac|weekdays|start_time|stop_time|enabled)=)' || true"

    fun pauseSection(mac: String): String = PAUSE_PREFIX + mac.lowercase().replace(":", "")

    /**
     * The router's clock in one `date`: the epoch, local time, offset and abbreviation of one
     * instant. Separate calls can straddle a second and disagree with each other.
     */
    const val ROUTER_DATE = "date '+%s %Y-%m-%dT%H:%M:%S %z %Z'"

    private const val ZONE_GET = "uci -q get system.@system[0].zonename || true"

    /** The clock and the zone it is read in, as the pause sheet reads them ([PAUSE_CLOCK]). */
    private val CLOCK_PARTS = listOf("date" to ROUTER_DATE, "zone" to ZONE_GET)

    private fun sectioned(parts: List<Pair<String, String>>): String =
        parts.joinToString("; ") { (name, cmd) -> "echo $SECTION $name; $cmd" }

    /** What the pause sheet needs before it can offer a time: the router's clock and zone, and fw4. */
    val PAUSE_CLOCK: String = sectioned(CLOCK_PARTS + ("fw4" to "command -v fw4 2>/dev/null || true"))

    /**
     * Cuts a client's internet until [until] (router-local `YYYY-MM-DDTHH:MM:SS`) with a
     * REJECT rule for its MAC towards wan, ended by the rule itself.
     *
     * The source is any zone, as [blockClient]'s is: a device on an IoT or guest network
     * enters from its own zone, and a lan-only rule would load, pass every check, and never
     * match it. fw4 puts a `src '*'` rule in the main forward chain ahead of the zone jumps,
     * rejecting only what is headed for wan, so the LAN stays reachable.
     *
     * The end is one option, `stop_date` with its time. fw4 renders it as `meta time <=
     * "date time"`. The split form (`stop_date` the day, `stop_time` the hour) renders as two
     * separate matches, a date at midnight and an hour of every day, which is already false
     * on the day itself and wrong across midnight. nft reads the string in the router's own
     * zone (OpenWrt's musl falls back to /etc/TZ), the same zone `date` prints here.
     *
     * One named section per MAC, so pausing again or changing the time overwrites it. fw4's
     * own dry run comes first; then the live ruleset is the proof, because fw4 drops a rule it
     * cannot parse with only a warning and `fw4 check` still passes. Last, the device's open
     * connections are dropped ([dropConnections]); without it, a stream already
     * running would carry on through the pause, since fw4 accepts established flows before
     * any rule, and with flow offloading on they never reach the rules at all.
     *
     * The text is run exactly as the pause sheet shows it.
     */
    fun pauseClient(mac: String, until: String): String {
        val m = mac.lowercase()
        val s = "firewall.${pauseSection(m)}"
        // How nft prints the end back: the date and time with a space, in the router's zone.
        // Matching it exactly, not just any `meta time`, means a fw4 that rendered the end
        // some other way cannot pass with a rule that never lets go.
        val liveEnd = until.replace('T', ' ')
        return """
            set -e
            S=$s
            uci -q delete ${'$'}S || :
            uci set ${'$'}S=rule
            uci set ${'$'}S.name='wrtpulse-pause-$m'
            uci set ${'$'}S.src='*'
            uci set ${'$'}S.dest='wan'
            uci set ${'$'}S.src_mac='$m'
            uci set ${'$'}S.proto='all'
            uci set ${'$'}S.target='REJECT'
            uci set ${'$'}S.stop_date='$until'
            # dry run: fw4 builds the ruleset with this rule staged and nft checks it
            out=${'$'}(fw4 check 2>&1) || { set +e; uci revert ${'$'}S; echo "${'$'}out" >&2; exit 1; }
            uci commit firewall
            /etc/init.d/firewall reload >/dev/null 2>&1 || :
            # confirm: the live ruleset carries the rule, ending when it should
            nft list table inet fw4 | grep -F 'wrtpulse-pause-$m' | grep -F 'meta time <= "$liveEnd"' || { set +e; uci -q delete ${'$'}S; uci commit firewall; /etc/init.d/firewall reload >/dev/null 2>&1; echo 'fw4 loaded no rule ending at that time, so it was taken out again' >&2; exit 1; }
            # drop the device's open connections so a running stream stops too
            ${dropConnections(m)}
        """.trimIndent()
    }

    /** Ends a pause early: the rule goes, and the live ruleset is read back to show it went. */
    fun resumeClient(mac: String): String {
        val m = mac.lowercase()
        return "uci -q delete firewall.${pauseSection(m)} && uci commit firewall && " +
            "/etc/init.d/firewall reload >/dev/null 2>&1; " +
            "if nft list table inet fw4 2>/dev/null | grep -qF 'wrtpulse-pause-$m'; then echo 'the rule is still loaded' >&2; exit 1; fi"
    }

    /**
     * Deletes pause rules whose end has passed. Each goes only if its `stop_date` still
     * reads [expired]'s value, so a pause set again from another phone in between survives.
     */
    fun clearPauses(expired: Map<String, String>): String =
        expired.entries.joinToString("; ", prefix = "n=0; ", postfix = "; ") { (mac, stop) ->
            val s = "firewall.${pauseSection(mac)}"
            "[ \"\$(uci -q get $s.stop_date)\" = '$stop' ] && uci delete $s && n=1"
        } + "[ \$n = 1 ] && uci commit firewall && /etc/init.d/firewall reload >/dev/null 2>&1; :"

    /** Busybox ships the applet as ether-wake; standalone installs name it etherwake. */
    fun wake(mac: String): String =
        "ether-wake -i br-lan '$mac' 2>/dev/null || etherwake -i br-lan '$mac'"

    /** Finds the dhcp host section holding a MAC, if any. */
    private fun hostSectionFor(mac: String) =
        "uci show dhcp 2>/dev/null | grep -i \"\\.mac='$mac'\" | cut -d. -f2 | head -1"

    /** DHCP reservation: updates the existing entry for this MAC, or adds one. */
    fun reserveIp(mac: String, ip: String, name: String): String =
        "s=\$(${hostSectionFor(mac)}); " +
        "if [ -n \"\$s\" ]; then uci set dhcp.\$s.ip='$ip'; else " +
        "uci add dhcp host >/dev/null; uci set dhcp.@host[-1].name='$name'; " +
        "uci set dhcp.@host[-1].mac='$mac'; uci set dhcp.@host[-1].ip='$ip'; fi && " +
        "uci commit dhcp && /etc/init.d/dnsmasq restart >/dev/null 2>&1"

    /** Drops the reservation so the client goes back to a pool address. */
    fun releaseIp(mac: String): String =
        "s=\$(${hostSectionFor(mac)}); " +
        "[ -n \"\$s\" ] && uci delete dhcp.\$s && uci commit dhcp && " +
        "/etc/init.d/dnsmasq restart >/dev/null 2>&1; :"

    /**
     * Which phy each radio section really is. radio0 is phy0 on nearly every router, but that
     * is a convention of the config generator, not a rule: the driver is asked.
     */
    const val PHY_NAMES =
        "for r in \$(uci -q show wireless | sed -n 's/^wireless\\.\\([^.=]*\\)=wifi-device\$/\\1/p'); do " +
        // The radio's uci `path` is the tail of the phy's sysfs device path (pci0000:00/…,
        // platform/ahb/…), so the match costs nothing; `iwinfo nl80211 phyname` is half a
        // second of CPU per radio on ath79 and is kept for a path that does not match (a
        // `+1` multi-phy suffix, or no path at all).
        "p=\$(uci -q get wireless.\$r.path); n=; [ -n \"\$p\" ] && for d in /sys/class/ieee80211/*; do " +
        "case \"\$(readlink -f \"\$d/device\" 2>/dev/null)\" in *\"/\$p\") n=\${d##*/};; esac; done; " +
        "[ -n \"\$n\" ] || n=\$(iwinfo nl80211 phyname \$r 2>/dev/null); echo \"\$r \$n\"; done"

    /**
     * `wrt_scan <iface>` — the survey every scan path runs. Prints the neighbour list in `iw`
     * format (BSS blocks), or iwinfo's Cell format from the last resort; [Parsers.scanCells]
     * reads both.
     *
     * Why not plain `iwinfo <iface> scan`: libiwinfo gives up waiting for the scan-complete
     * event after ~5 s, and an ath10k scan with the AP up takes 5–7 s, so on the reference
     * router's 5 GHz radio it failed three times in four with "Netlink error while awaiting
     * scan results: No event received" — while `iw dev <iface> scan dump` held the finished
     * results every single time. `iw dev <iface> scan` waits for the event properly (4/4,
     * 5–6 s) and ships with every OpenWrt wireless image. When the trigger is refused
     * (`Resource busy (-16)`: a scan is already running) the kernel's cached list is read
     * after a moment; only if that is empty too does iwinfo get three tries. No single quotes
     * in here: [surveyWithRadioDown] wraps it in `sh -c '…'`.
     */
    const val SCAN_FN = "wrt_scan() { R=\$(iw dev \"\$1\" scan 2>&1); case \"\$R\" in *BSS*) echo \"\$R\"; return 0;; esac; " +
        "sleep 3; R=\$(iw dev \"\$1\" scan dump 2>/dev/null); case \"\$R\" in *BSS*) echo \"\$R\"; return 0;; esac; " +
        "for i in 1 2 3; do R=\$(iwinfo \"\$1\" scan 2>&1) && break; sleep 2; done; echo \"\$R\"; }"

    /** Neighbour survey for the channel chart, through an interface already on the radio. */
    fun scan(radioIface: String) = "$SCAN_FN; wrt_scan $radioIface"

    /** Where a detached survey leaves its result — one per radio so two never collide. */
    fun surveyFile(radio: String) = "/tmp/wrtpulse-survey-$radio"

    /**
     * The survey that works on a driver that will not leave its channel while the AP is up:
     * take the radio down, scan through a temporary station interface, bring it back.
     *
     * Detached with setsid on purpose. If the phone running the app is on this very band,
     * the SSH session dies the moment the radio goes down; a job tied to that session would
     * be killed before `wifi up` and leave the band off. The job writes to a scratch file and
     * renames it into place when done, so [readSurvey] sees nothing until the whole thing —
     * radio back up included — has run.
     */
    fun surveyWithRadioDown(radio: String, phy: String): String {
        val temp = "wrtpulse-scan"
        val out = surveyFile(radio)
        val job = "$SCAN_FN; wifi down $radio; sleep 2; " +
            "iw dev $temp del >/dev/null 2>&1; " +
            "iw phy $phy interface add $temp type managed >/dev/null 2>&1; " +
            "ip link set $temp up >/dev/null 2>&1; " +
            "wrt_scan $temp > $out.part 2>&1; " +
            "iw dev $temp del >/dev/null 2>&1; " +
            "wifi up $radio; " +
            "echo \"$SECTION done\" >> $out.part; mv $out.part $out"
        return "rm -f $out $out.part; setsid sh -c '$job' >/dev/null 2>&1 </dev/null & echo started"
    }

    /** The detached survey's result; empty until the job has finished and the radio is back. */
    fun readSurvey(radio: String) = "cat ${surveyFile(radio)} 2>/dev/null"

    /** Tidies up after a detached survey has been collected. */
    fun forgetSurvey(radio: String) = "rm -f ${surveyFile(radio)}"

    /**
     * Survey a radio that has no interface of its own — a band with no SSID configured has
     * no netdev, so nothing can scan through it. Adds a station interface just long enough
     * to scan, then removes it. Nothing is written to uci.
     */
    fun scanViaTempInterface(phy: String): String {
        val temp = "wrtpulse-scan"
        return "$SCAN_FN; iw dev $temp del >/dev/null 2>&1; " +
            "iw phy $phy interface add $temp type managed >/dev/null 2>&1 || " +
            "{ echo 'ERR add'; exit 1; }; " +
            // ath10k refuses to bring a station up beside a running AP (SIOCSIFFLAGS): say so
            // rather than scan through an interface that is down, and never leave it behind.
            "ip link set $temp up >/dev/null 2>&1 || " +
            "{ iw dev $temp del >/dev/null 2>&1; echo 'ERR up'; exit 1; }; " +
            "R=\$(wrt_scan $temp); " +
            "iw dev $temp del >/dev/null 2>&1; " +
            "echo \"\$R\""
    }

    /**
     * Streams the system log. `logread -f` only emits entries logged from now on, which
     * leaves the screen blank on a quiet router, so the recent buffer is printed first.
     * If this build's logread lacks -l the dump fails quietly and the follow still runs.
     */
    const val LOG_BACKLOG = 200

    const val LOG_FOLLOW = "logread -l $LOG_BACKLOG 2>/dev/null; logread -f"

    /**
     * The kernel's ring buffer, back to boot: busybox `dmesg` with no options. It only reads;
     * `-c` (read and clear) must never be added — the Logs screen re-reads this every few
     * seconds and keeps what is new (see `Dmesg.merge`). The boot id printed first tells a
     * reboot apart from a buffer that simply moved on (see `Dmesg.read`).
     */
    const val DMESG = "cat /proc/sys/kernel/random/boot_id; dmesg"

    /** Snapshot of the current wireless config, used as the "before" side of the diff. */
    const val WIRELESS_EXPORT = "uci export wireless"

    /**
     * Applies staged UCI changes atomically-ish: the batch either parses and runs, or nothing
     * is committed. Reload happens only after a successful commit.
     */
    fun uciBatch(operations: List<String>, commitPackage: String, reload: String): String =
        uciBatch(operations, listOf(commitPackage), reload)

    /**
     * The same, across more than one config file — joining an upstream network touches
     * `wireless` and `network` together, and half of that landing would leave a station
     * with nowhere to get an address.
     *
     * An empty [commitPackages] commits the files the operations write into. Taken at its word
     * it left `&& reload` on a line of its own: a syntax error the shell only reaches after the
     * batch has staged everything into uci's delta, where the next screen's commit picks it up.
     */
    fun uciBatch(operations: List<String>, commitPackages: List<String>, reload: String): String =
        buildString {
            append("uci batch <<'WRTPULSE_EOF'\n")
            operations.forEach { append(it).append('\n') }
            append("WRTPULSE_EOF\n")
            val packages = commitPackages.ifEmpty { batchPackages(operations) }
            append((packages.map { "uci commit $it" } + reload).joinToString(" && "))
        }

    /** The config files batch operations write into, first touched first: `set dhcp.lan.start='50'` is `dhcp`. */
    private fun batchPackages(operations: List<String>): List<String> =
        operations.mapNotNull { op ->
            // The file is the path's first word. Stopping at the first character a config name
            // cannot hold also keeps anything else off the unquoted `uci commit` line.
            op.trim().substringAfter(' ', "").trimStart()
                .takeWhile { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_-" }
                .ifEmpty { null }
        }.distinct()

    /** How `uci show` spells a section with no name, `@type[i]`, with or without the `package.` ahead of it. */
    private val ANONYMOUS_SECTION = Regex("""^(.*@[^.\[\]]+)\[(\d+)]$""")

    /** Whether [path] — `package.section` or a bare section — ends in an anonymous `@type[i]`. */
    fun isAnonymousSection(path: String): Boolean = ANONYMOUS_SECTION.matches(path)

    /**
     * Section deletes in an order `uci batch` carries out as meant.
     *
     * `@type[i]` is the i-th section of that type, named sections counted too, and uci resolves
     * it as each command runs — so deleting a section renumbers every later section of its type.
     * Anonymous deletes therefore go first, highest index first within a type (by number:
     * `@rule[10]` before `@rule[9]`), and named deletes after all of them, because a named
     * section can sit ahead of anonymous ones of its type. Anything else in the batch that names
     * a section by index has to run before the first delete.
     */
    fun uciDeleteOrder(paths: Collection<String>): List<String> {
        val (anonymous, named) = paths.distinct().partition { ANONYMOUS_SECTION.matches(it) }
        return anonymous.sortedWith(
            compareBy<String> { ANONYMOUS_SECTION.matchEntire(it)!!.groupValues[1] }
                .thenByDescending { ANONYMOUS_SECTION.matchEntire(it)!!.groupValues[2].toInt() }
        ) + named.sorted()
    }

    /** The uci network a router-as-client interface is bridged to. */
    const val WWAN = "wwan"

    /**
     * Puts the upstream client interface in the WAN firewall zone. Without this the station
     * associates and gets an address, but nothing behind the router is masqueraded onto it —
     * the router joins the network and the LAN still has no way out.
     *
     * The zone is found by walking `@zone[i]` and matching its name, because the wan zone is
     * an anonymous section in every stock config, and matching `name='wan'` textually would
     * also hit a firewall rule that happens to be called wan.
     */
    fun attachToWanZone(network: String): String = attachToZone(network, "wan")

    /** The same for any named zone — a guest AP belongs somewhere other than wan. */
    fun attachToZone(network: String, zone: String): String =
        "i=0; z=''; " +
        "while uci -q get firewall.@zone[\$i] >/dev/null 2>&1; do " +
        "[ \"\$(uci -q get firewall.@zone[\$i].name)\" = '$zone' ] && { z=\"@zone[\$i]\"; break; }; " +
        "i=\$((i+1)); done; " +
        "[ -n \"\$z\" ] && { uci -q del_list firewall.\$z.network='$network'; " +
        "uci add_list firewall.\$z.network='$network'; uci commit firewall; " +
        "/etc/init.d/firewall reload >/dev/null 2>&1; }; :"

    /** Package manager differs across releases: apk on 25.12+, opkg before it. */
    const val DETECT_PACKAGE_MANAGER = "command -v apk >/dev/null && echo apk || echo opkg"

    /**
     * Reboots a second after the exec returns, so the app gets a clean reply instead of
     * losing the channel mid-command and having to guess whether the reboot took.
     */
    const val REBOOT = "(sleep 1; reboot) >/dev/null 2>&1 & echo scheduled"

    /**
     * Public, unauthenticated fixed-size download; the app times the round trip itself.
     *
     * Both legs go over plain http on purpose. The payload is throwaway bytes to /dev/null,
     * nothing to protect, and TLS was the ceiling: on a 775 MHz MIPS core with no crypto
     * instructions curl decrypted at ~65 Mbps with the CPU pegged, while the same download
     * over http measured 232 Mbps on the same box. Cloudflare's endpoint answers both.
     */
    const val SPEEDTEST_HOST = "speed.cloudflare.com"

    /**
     * Each leg is one transfer of up to 100 MB, cut off after [SPEEDTEST_SECONDS] — whichever
     * comes first. A 20 MB transfer was over in under a second on a fast line, a one-second
     * sample of a bursty link; 100 MB is several seconds there and the clock bounds it on a
     * slow one. curl reports how much moved either way.
     */
    const val SPEEDTEST_SECONDS = 10

    /** Cloudflare answers 403 to a single object of 100 MB or more; this is the most it gives. */
    const val SPEEDTEST_DOWN_BYTES = 99_999_999L
    const val SPEEDTEST_UP_BYTES = 100_000_000L

    /**
     * Without curl the router bounds each leg itself. A background reaper polls once a second
     * and kills the transfer once [SPEEDTEST_SECONDS] pass with it still running, while the
     * main shell waits on it for an exact finish time — so a leg that ends early on its own
     * is timed to the tick and one the clock cuts short reports what had moved by then. The
     * count is `wc -c` on the stream for a download and the WAN interface's tx counter for an
     * upload; the clock is /proc/uptime. Nothing detached outlives the leg.
     */
    const val SPEEDTEST_COUNT_FILE = "/tmp/wrtpulse-speedtest.n"
    const val SPEEDTEST_PID_FILE = "/tmp/wrtpulse-speedtest.pid"

    /** Seconds since boot to two decimals — the fallback's clock. */
    private const val UPTIME = "cut -d' ' -f1 /proc/uptime"

    /** The seconds between the two clock reads either side of a transfer. */
    private const val ELAPSED = "\$(awk \"BEGIN{print \$t1-\$t0}\")"

    /**
     * The fallback's time bound: once [seconds] have passed with the transfer (the job in `p`)
     * still alive, [kill] runs. The caller cancels it with `kill $k` when the transfer ends
     * first, so at most one `sleep 1` outlives the leg — and with no shell left to run what
     * followed it, it does nothing when it wakes.
     */
    private fun reaper(seconds: Int, kill: String): String =
        "{ i=0; while [ \$i -lt $seconds ] && kill -0 \$p 2>/dev/null; do sleep 1; i=\$((i+1)); done; " +
        "kill -0 \$p 2>/dev/null && $kill; } & k=\$!"

    /** curl's exit status for hitting `--max-time`; for a speed test that is the normal end. */
    private const val CURL_TIMED_OUT = "[ \$rc -eq 28 ] && rc=0"

    /**
     * The CPU line of /proc/stat, printed before and after a transfer so the app can tell how
     * busy the router was while it ran. A single small core doing the download itself sits at
     * 1% idle; what it reports is its own ceiling, not the line's, and the dialog says so.
     */
    private const val CPU_SAMPLE = "grep '^cpu ' /proc/stat"

    /**
     * What curl prints after a transfer: the bytes moved, the whole wall time, and how much of
     * it went on DNS and connection setup. The app measures from the third number to the
     * second, so a slow lookup on a small router does not read as a slow line. The trailing
     * newline keeps the CPU sample that follows off the same line.
     */
    private const val CURL_TIMING = "-w '%{size_download} %{size_upload} %{time_total} %{time_pretransfer}\\n'"

    /**
     * Pulls up to [bytes] from the speed-test endpoint on the router and discards it, giving
     * up after [seconds] — whichever ends first.
     *
     * With curl the last line carries its own timing (see [CURL_TIMING]) and the bytes that
     * arrived before the clock ran out. Without it the same cap holds: the stream goes through
     * `wc -c` for the count, the fetcher records its own pid so the reaper stops that process
     * and no other, and the leg prints `bytes seconds` from the router's clock — not a fixed
     * smaller fetch that the app wall-times.
     */
    fun speedtestDownload(bytes: Long = SPEEDTEST_DOWN_BYTES, seconds: Int = SPEEDTEST_SECONDS): String =
        "$CPU_SAMPLE; if command -v curl >/dev/null 2>&1; then " +
        "curl -s -o /dev/null --max-time $seconds $CURL_TIMING 'http://$SPEEDTEST_HOST/__down?bytes=$bytes'; " +
        "rc=\$?; $CURL_TIMED_OUT; else " +
        "D='http://$SPEEDTEST_HOST/__down?bytes=$bytes'; N=$SPEEDTEST_COUNT_FILE; P=$SPEEDTEST_PID_FILE; " +
        "T=uclient-fetch; command -v uclient-fetch >/dev/null 2>&1 || T=wget; t0=\$($UPTIME); " +
        "{ \$T -q -O - \"\$D\" 2>/dev/null & echo \$! > \$P; wait; } | wc -c > \$N & p=\$!; " +
        "${reaper(seconds, "kill \$(cat \$P 2>/dev/null) 2>/dev/null")}; " +
        "wait \$p; t1=\$($UPTIME); kill \$k 2>/dev/null; " +
        "echo \"\$(cat \$N) $ELAPSED\"; rm -f \$N \$P; rc=0; fi; $CPU_SAMPLE; exit \$rc"

    /** Scratch payload for the upload leg, in /tmp so it is cleaned up straight after. */
    const val SPEEDTEST_UPLOAD_FILE = "/tmp/wrtpulse-speedtest.bin"

    /**
     * Built before the timed leg so making the file isn't counted as upload time.
     *
     * Sparse, not written: /tmp is RAM and a 128 MB router has ~40 MB of it free, so a real
     * 100 MB file cannot exist there. A hole in tmpfs reads as zeros without a page being
     * allocated, and curl still sees a regular file with a length — which is what keeps the
     * upload fast; streaming from stdin cost this core half its throughput.
     */
    fun speedtestPrepareUpload(bytes: Long = SPEEDTEST_UP_BYTES): String =
        "dd if=/dev/zero of=$SPEEDTEST_UPLOAD_FILE bs=1 count=0 seek=$bytes 2>/dev/null && echo ready"

    /**
     * curl first: OpenWrt's uclient-fetch accepts --post-file but stalls partway through a
     * large body and the far end resets, so it cannot measure an upload.
     *
     * `-T file -X POST` streams the file. `--data-binary @file` reads all of it into memory
     * first, and on a 128 MB router with the same 20 MB already sitting in tmpfs that got curl
     * killed by the OOM reaper — which the app then reported as "curl missing".
     */
    fun speedtestUpload(seconds: Int = SPEEDTEST_SECONDS): String =
        "URL='http://$SPEEDTEST_HOST/__up'; $CPU_SAMPLE; " +
        "if command -v curl >/dev/null 2>&1; then " +
        "curl -s -o /dev/null --max-time $seconds $CURL_TIMING -T $SPEEDTEST_UPLOAD_FILE -X POST \"\$URL\"; " +
        "rc=\$?; $CURL_TIMED_OUT; else " +
        // uclient-fetch reports nothing about a body it sent, so what left the WAN interface
        // while the post ran is the count. Telemetry is paused and the SSH session rides the
        // LAN, so the post is nearly all of that; the few percent of headers are the honest
        // cost of a byte on the wire.
        "IF=\$(ip route show default 2>/dev/null | awk '{print \$5; exit}'); S=/sys/class/net/\$IF/statistics/tx_bytes; " +
        "x0=\$(cat \$S 2>/dev/null || echo 0); t0=\$($UPTIME); " +
        "uclient-fetch -q -O /dev/null --post-file=$SPEEDTEST_UPLOAD_FILE \"\$URL\" >/dev/null 2>&1 & p=\$!; " +
        "${reaper(seconds, "kill \$p 2>/dev/null")}; " +
        "wait \$p; t1=\$($UPTIME); x1=\$(cat \$S 2>/dev/null || echo 0); kill \$k 2>/dev/null; " +
        "echo \"\$((x1-x0)) $ELAPSED\"; rc=0; fi; " +
        "$CPU_SAMPLE; exit \$rc"

    const val SPEEDTEST_CLEANUP = "rm -f $SPEEDTEST_UPLOAD_FILE $SPEEDTEST_COUNT_FILE $SPEEDTEST_PID_FILE"

    // ── Packages ──────────────────────────────────────────────────────────────
    // 25.12 and later ship apk, everything before it ships opkg, and a single build of the
    // app is expected to manage both. Every command below asks which one is present rather
    // than assuming, and normalises the answer so the parsers don't have to know.

    /**
     * A package name is about to be interpolated into a shell command, so the alphabet is
     * the guard: feed names are letters, digits and `._+-`, and a leading dash would read
     * as a flag.
     */
    fun safePackageName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 96 &&
            name.first().isLetterOrDigit() &&
            name.all { it.isLetterOrDigit() || it in "._+-" }

    /**
     * Installed packages as `name|version|size|auto`. opkg keeps a plain-text status file
     * that already carries every field, including whether the package was pulled in as a
     * dependency, so one awk pass over it is the whole answer.
     */
    private const val OPKG_INSTALLED =
        "awk -F': ' '" +
        "/^Package: /{p=\$2} " +
        "/^Version: /{v=\$2} " +
        "/^Installed-Size: /{s=\$2} " +
        "/^Auto-Installed: yes/{a=\"auto\"} " +
        "/^\$/{if(p!=\"\")print p\"|\"v\"|\"s\"|\"a; p=\"\";v=\"\";s=\"\";a=\"\"} " +
        "END{if(p!=\"\")print p\"|\"v\"|\"s\"|\"a}' /usr/lib/opkg/status 2>/dev/null"

    /**
     * The same for apk, whose database is binary. `apk info --size` is handed every
     * installed name at once — one process for the list rather than one per package, which
     * on a router with 200 packages is the difference between a screen and a wait. It
     * answers in pairs (a `<name>-<version> installed size:` header, then the number), so
     * awk folds each pair onto one line.
     *
     * Both lookups have a fallback because apk's subcommands have moved between major
     * versions: worst case the list arrives with no sizes, which the UI shows as "—".
     */
    private const val APK_INSTALLED =
        "N=\$(apk info 2>/dev/null); " +
        "[ -z \"\$N\" ] && N=\$(apk list --installed 2>/dev/null | cut -d' ' -f1); " +
        "S=\$(apk info --size \$N 2>/dev/null | awk '/size:/{n=\$1; if((getline v)>0) print n\"|\"v}'); " +
        "[ -z \"\$S\" ] && S=\$(echo \"\$N\" | sed 's/\$/|/'); " +
        "echo \"\$S\""

    /**
     * How long ago the package index was refreshed. A stale index is the usual reason a
     * package "doesn't exist", so the screen says the age rather than leaving the user to
     * guess. -1 means no index directory was found — the age is then simply not shown.
     */
    private const val FEED_AGE =
        "L=\$(ls -1t /var/opkg-lists/* /tmp/opkg-lists/* /usr/lib/opkg/lists/* " +
        "/var/cache/apk/* /tmp/apk/* 2>/dev/null | head -n1); " +
        "if [ -n \"\$L\" ]; then echo \$(( \$(date +%s) - \$(date -r \"\$L\" +%s) )); else echo -1; fi"

    /** Everything the package screen needs, in one round trip. */
    val PACKAGES: String = listOf(
        "echo $SECTION pm",
        DETECT_PACKAGE_MANAGER,
        "echo $SECTION installed",
        "if command -v apk >/dev/null 2>&1; then $APK_INSTALLED; else $OPKG_INSTALLED; fi",
        "echo $SECTION upgradable",
        "if command -v apk >/dev/null 2>&1; then apk list --upgradable 2>/dev/null; " +
            "else opkg list-upgradable 2>/dev/null; fi",
        "echo $SECTION feed",
        FEED_AGE,
        "echo $SECTION df",
        "df -k /overlay | tail -n1",
    ).joinToString("; ")

    /**
     * Searches the feed. The grep runs on the router: the full package list is megabytes on
     * a router with the standard feeds enabled, and only the matches are worth the air time.
     */
    fun searchPackages(term: String, limit: Int = 80): String =
        "{ if command -v apk >/dev/null 2>&1; then apk list 2>/dev/null; " +
        "else opkg list 2>/dev/null; fi; } | grep -i -- '$term' | head -n $limit"

    /** Whatever the package manager can say about one package, shown raw. */
    fun packageInfo(name: String): String =
        "if command -v apk >/dev/null 2>&1; then " +
        "apk list '$name' 2>/dev/null | head -n 4; " +
        "apk info --description '$name' 2>/dev/null; " +
        "apk info --size '$name' 2>/dev/null; " +
        "else opkg info '$name' 2>/dev/null; fi"

    /** Re-downloads the package index. */
    const val UPDATE_FEED = "if command -v apk >/dev/null 2>&1; then apk update; else opkg update; fi"

    /**
     * Everything the install-consent dialog needs, one round trip: package manager, the
     * packages an install would pull in, the space each will occupy, and free overlay space.
     * The resolve runs once and is reused for the size lookup. `opkg update` first — its
     * package lists live in /tmp and vanish on reboot.
     */
    fun installPlan(pkg: String): String = listOf(
        "echo $SECTION pm",
        DETECT_PACKAGE_MANAGER,
        // Refresh the index first on both managers. apk resolves against a local index that a
        // fresh router has never fetched; without the update the simulate reports the package as
        // "no such package", which reads as the feed not offering it at all.
        "if command -v apk >/dev/null 2>&1; then apk update >/dev/null 2>&1; PLAN=\$(apk add --simulate '$pkg' 2>&1); " +
            "else opkg update >/dev/null 2>&1; PLAN=\$(opkg install --noaction '$pkg' 2>&1); fi",
        "echo $SECTION plan",
        "echo \"\$PLAN\"",
        "echo $SECTION sizes",
        // "<package>|<size>" per resolved package; apk reports human units, opkg raw bytes.
        "for p in \$(echo \"\$PLAN\" | sed -n 's/.*Installing \\([^ ]*\\).*/\\1/p'); do " +
            "if command -v apk >/dev/null 2>&1; then " +
            "s=\$(apk info --size \"\$p\" 2>/dev/null | sed -n '2p'); " +
            "else s=\$(opkg info \"\$p\" 2>/dev/null | sed -n 's/^Installed-Size: *//p' | head -1); " +
            "[ -z \"\$s\" ] && s=\$(opkg info \"\$p\" 2>/dev/null | sed -n 's/^Size: *//p' | head -1); " +
            "s=\"\$s B\"; fi; " +
            "echo \"\$p|\$s\"; done",
        "echo $SECTION df",
        "df -k /overlay | tail -n1",
    ).joinToString("; ")

    /**
     * The mirror image, for removal: what the manager would take out. Sizes aren't asked for
     * here — the packages are installed, so the app already knows what each one occupies.
     */
    fun removePlan(pkg: String): String = listOf(
        "echo $SECTION pm",
        DETECT_PACKAGE_MANAGER,
        "if command -v apk >/dev/null 2>&1; then PLAN=\$(apk del --simulate '$pkg' 2>&1); " +
            "else PLAN=\$(opkg remove --noaction '$pkg' 2>&1); fi",
        "echo $SECTION plan",
        "echo \"\$PLAN\"",
        "echo $SECTION df",
        "df -k /overlay | tail -n1",
    ).joinToString("; ")

    /**
     * Installs, then starts the service if the package ships one — an OpenWrt package's
     * init script is installed disabled often enough that "installed but doing nothing" is
     * the more surprising outcome. Failure keeps its exit code so the app can report it.
     */
    fun installPackage(pkg: String): String =
        "if command -v apk >/dev/null 2>&1; then apk update >/dev/null 2>&1; apk add '$pkg' || exit 1; " +
        "else opkg update >/dev/null 2>&1; opkg install '$pkg' || exit 1; fi; " +
        "if [ -x /etc/init.d/$pkg ]; then /etc/init.d/$pkg enable >/dev/null 2>&1; " +
        "/etc/init.d/$pkg start >/dev/null 2>&1; fi; echo installed"

    /** Stops the service first so removal doesn't leave a running daemon with no files. */
    fun removePackage(pkg: String): String =
        "if [ -x /etc/init.d/$pkg ]; then /etc/init.d/$pkg stop >/dev/null 2>&1; " +
        "/etc/init.d/$pkg disable >/dev/null 2>&1; fi; " +
        "if command -v apk >/dev/null 2>&1; then apk del '$pkg'; else opkg remove '$pkg'; fi"

    /** One package at a time, deliberately — see PackageStore for why there is no upgrade-all. */
    fun upgradePackage(pkg: String): String =
        "if command -v apk >/dev/null 2>&1; then apk upgrade '$pkg'; else opkg upgrade '$pkg'; fi"

    // ── Services ──────────────────────────────────────────────────────────────
    // An init script's state lives in three places, and none of them knows the other two:
    // the script itself carries its START order and whether procd manages it, /etc/rc.d
    // says whether it starts at boot, and procd's own table says whether it is running now.
    // One round trip reads all three so the list can't show a half-answer.

    /** Init script names arrive from a directory listing, but they still reach a shell. */
    fun safeServiceName(name: String): Boolean = safePackageName(name)

    /**
     * Every executable init script as `name|start|enabled|daemon`.
     *
     * The last field answers "would this still be running if it worked", which is the whole
     * basis for calling anything stopped. `USE_PROCD=1` is NOT that test, though it reads
     * like it: it marks a script that uses procd's helpers, which the one-shots use too.
     * On the reference router `firewall`, `system`, `ucitrack`, `urandom_seed`,
     * `packet_steering` and `gpio_switch` all set it, all ran correctly at boot, and all
     * exited — reporting six healthy scripts as stopped services.
     *
     * `procd_set_param respawn` is the real signal — it is the script asking procd to keep
     * the process alive, which is exactly the claim "it should still be running" needs.
     * A supervised `command` alone is not enough: the same router's `urandom_seed` declares
     * one, and `/sbin/urandom_seed` seeds the pool and exits by design.
     *
     * A daemon that deliberately omits respawn reads as a boot script, and that is the
     * direction to fail in: it suppresses an alarm rather than inventing one, and
     * [Parsers.services] corrects it the moment procd reports the thing running.
     */
    private const val INIT_SCRIPTS =
        "for f in /etc/init.d/*; do " +
        "[ -f \"\$f\" ] && [ -x \"\$f\" ] || continue; " +
        "n=\${f##*/}; " +
        "o=\$(sed -n 's/^START=\\([0-9]*\\).*/\\1/p' \"\$f\" | head -n1); " +
        "e=''; ls /etc/rc.d/S??\"\$n\" >/dev/null 2>&1 && e=enabled; " +
        "p=''; grep -q 'procd_set_param respawn' \"\$f\" && p=procd; " +
        "echo \"\$n|\$o|\$e|\$p\"; " +
        "done"

    /** Everything the services screen needs, in one round trip. */
    val SERVICES: String = listOf(
        "echo $SECTION scripts",
        INIT_SCRIPTS,
        "echo $SECTION running",
        "ubus call service list 2>/dev/null || echo '{}'",
    ).joinToString("; ")

    /**
     * What the detail sheet shows: the top of the init script — where OpenWrt puts START,
     * STOP and the procd declaration — plus the processes actually carrying the name, and
     * the rc.d symlinks that decide boot order.
     */
    fun serviceInfo(name: String): String = listOf(
        "echo $SECTION head",
        "head -n 20 '/etc/init.d/$name' 2>/dev/null",
        "echo $SECTION procs",
        "ps w 2>/dev/null | grep -F -- '$name' | grep -v grep | head -n 6",
        "echo $SECTION boot",
        "ls -1 /etc/rc.d/ 2>/dev/null | grep -F -- '$name' || true",
    ).joinToString("; ")

    /**
     * One init-script verb. procd's start and stop return before the daemon has actually
     * come up or gone away, so the settle is part of the command — the reload that follows
     * reads a settled router rather than a racing one. The exit code stays the script's.
     */
    fun serviceAction(name: String, action: ServiceAction): String =
        "'/etc/init.d/$name' ${action.verb}; rc=\$?; sleep 1; exit \$rc"

    // ── Firmware ──────────────────────────────────────────────────────────────
    // Flashing is the one action here that cannot be taken back, so every step before it is
    // a read: what tool the router has, what the upgrade server says, what the image hashes
    // to, and whether sysupgrade itself accepts the file. The write is one line at the end.

    /**
     * An image path is about to be interpolated into a shell command, and unlike a package
     * name it arrives from a directory listing rather than a fixed alphabet. Confining it to
     * /tmp is also a safety property in its own right: the image has to live in RAM, and a
     * path pointing anywhere else means something has gone wrong upstream.
     */
    fun safeImagePath(path: String): Boolean =
        path.startsWith("/tmp/") && path.length <= 200 && !path.contains("..") &&
            path.all { it.isLetterOrDigit() || it in "._/-+" }

    /** A pasted download URL, kept to characters that cannot end a quoted shell word. */
    fun safeImageUrl(url: String): Boolean =
        (url.startsWith("https://") || url.startsWith("http://")) && url.length <= 400 &&
            url.all { it.isLetterOrDigit() || it in ":/._~%?=&+-" }

    /** A pasted sha256, checked before it is compared against anything. */
    fun safeSha256(sha: String): Boolean =
        sha.length == 64 && sha.all { it.isDigit() || it in "abcdefABCDEF" }

    /**
     * owut on 24.10 and later, auc before it, and neither on a stripped build — in which case
     * the screen falls back to a URL the user supplies.
     */
    const val DETECT_UPGRADE_TOOL =
        "if command -v owut >/dev/null 2>&1; then echo owut; " +
        "elif command -v auc >/dev/null 2>&1; then echo auc; else echo none; fi"

    /**
     * Sysupgrade images already sitting in /tmp, as `path|bytes`.
     *
     * The net is wide on purpose: owut names its download `/tmp/firmware.bin`, with nothing
     * in the name to say what it is. An earlier version globbed `*sysupgrade*` and so
     * reported a perfectly good download as a failure.
     */
    private const val STAGED_IMAGES =
        "for f in /tmp/*.bin /tmp/*.itb /tmp/*.img /tmp/*.img.gz; do " +
        "[ -f \"\$f\" ] || continue; echo \"\$f|\$(wc -c < \"\$f\")\"; done"

    /** Everything the firmware screen reads on entry, in one round trip. */
    val FIRMWARE: String = listOf(
        "echo $SECTION board",
        BOARD,
        "echo $SECTION tool",
        DETECT_UPGRADE_TOOL,
        // /tmp is tmpfs — this is the RAM the image has to fit into, not flash.
        "echo $SECTION tmp",
        "df -k /tmp | tail -n1",
        "echo $SECTION images",
        STAGED_IMAGES,
    ).joinToString("; ")

    /**
     * Asks the upgrade server what it would build. Read-only: it resolves the profile,
     * compares versions and package lists, and prints its own verdict on whether upgrading
     * is safe. Talks to the network, so it is slower than it looks.
     */
    const val UPGRADE_CHECK = "owut check 2>&1"

    /** The same with owut's reasoning, shown when the verdict is not the safe one. */
    const val UPGRADE_CHECK_VERBOSE = "owut check --verbose 2>&1"

    /**
     * Builds the image on the ASU server, downloads it and verifies it — owut does all three
     * under `download`. Deliberately not `owut upgrade`, which would install it too and take
     * the confirmation step away from the user.
     */
    const val UPGRADE_DOWNLOAD = "owut download 2>&1"

    /**
     * Packages the user installed that are not in the default image, by name — what a plain
     * flash loses and what screen 42 offers to put back. owut knows because it diffs the
     * installed set against the profile's defaults.
     */
    const val USER_PACKAGES = "owut list -f fs-user 2>/dev/null"

    /**
     * Puts the user's packages back after a flash. apk on 25.12+, opkg before it — same
     * split the packages screen uses. Names are validated by [safePackageName] first.
     * apk gets them one at a time, as opkg does itself: one that clashes with a default
     * package, wpad-mesh with wpad-basic, would otherwise keep all the others out.
     */
    fun reinstall(packages: List<String>): String {
        val names = packages.filter { safePackageName(it) }.joinToString(" ")
        return "if command -v apk >/dev/null 2>&1; then r=0; for p in $names; do apk add \$p 2>&1 || r=\$?; done; exit \$r; " +
            "else opkg update >/dev/null 2>&1; opkg install $names 2>&1; fi"
    }

    /** The config archive sysupgrade itself would carry across, written where it can be read. */
    const val BACKUP_FILE = "/tmp/wrtpulse-backup.tar.gz"

    // ── Firewall ──────────────────────────────────────────────────────────────
    // fw4 reads /etc/config/firewall and nothing else the app touches, so the whole section
    // is uci in and `firewall reload` out. The reload is rollback-armed like a WAN change:
    // a rule that rejects the phone's own SSH is the one mistake this screen can make that
    // the screen itself cannot undo.

    /** Config, engine state, and the lease table the device pickers read from. */
    val FIREWALL_STATE = listOf(
        "echo $SECTION firewall" to "uci show firewall 2>/dev/null",
        "echo $SECTION service" to "ubus call service list '{\"name\":\"firewall\"}' 2>/dev/null || echo '{}'",
        // fw4 is the nftables engine on 22.03+; its absence means iptables-era fw3.
        "echo $SECTION engine" to "command -v fw4 >/dev/null 2>&1 && echo fw4 || echo fw3",
        // Neither engine is a daemon — fw4 loads a ruleset and exits — so "running" means the
        // ruleset is in the kernel: the fw4 table under nftables, or a zone chain under iptables.
        "echo $SECTION active" to
            "(nft list tables 2>/dev/null | grep -q 'inet fw4' && echo active) || " +
            "(iptables -S zone_lan_input >/dev/null 2>&1 && echo active) || echo inactive",
        "echo $SECTION reloaded" to "stat -c %Y /var/run/fw4.state 2>/dev/null || echo",
        "echo $SECTION now" to "date +%s",
        "echo $SECTION leases" to "cat /tmp/dhcp.leases 2>/dev/null",
        // The router's own listeners — a forward onto one of these locks the app out.
        "echo $SECTION listen" to "netstat -tln 2>/dev/null | awk 'NR>2{print \$4}' || true",
        // Whether offloading can be offered at all: software needs the flow-table module, and
        // hardware only exists on silicon that has an offload engine — the target says which.
        "echo $SECTION offload" to
            "([ -d /sys/module/nf_flow_table ] || ls /lib/modules/*/nf_flow_table.ko >/dev/null 2>&1) && echo software; " +
            "ubus call system board 2>/dev/null | jsonfilter -e '@.release.target' 2>/dev/null",
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    const val FIREWALL_RELOAD = "/etc/init.d/firewall reload"
    const val FIREWALL_ROLLBACK_DIR = "/tmp/wrtpulse-fw"

    /**
     * Applies firewall operations with the same failsafe as [wanApply]: the config is copied
     * first and a detached watcher puts it back and reloads unless [FIREWALL_CONFIRM] lands
     * within [seconds]. A rule that rejects the phone's own session is the one change here
     * that would otherwise need a cable to undo.
     */
    fun firewallApply(operations: List<String>, seconds: Int = 15, check: Boolean = false): String {
        if (check) return firewallApplyChecked(operations, seconds)
        return firewallApplyUnchecked(operations, seconds)
    }

    private fun firewallApplyUnchecked(operations: List<String>, seconds: Int): String = buildString {
        append("mkdir -p $FIREWALL_ROLLBACK_DIR && ")
        append("cp /etc/config/firewall $FIREWALL_ROLLBACK_DIR/firewall && ")
        append("rm -f $FIREWALL_ROLLBACK_DIR/confirm && ")
        append("(sleep $seconds; [ -f $FIREWALL_ROLLBACK_DIR/confirm ] && exit 0; ")
        append("cp $FIREWALL_ROLLBACK_DIR/firewall /etc/config/firewall; ")
        append("$FIREWALL_RELOAD; echo rolled-back > $FIREWALL_ROLLBACK_DIR/last) ")
        append(">/dev/null 2>&1 &\n")
        append("uci batch <<'WRTPULSE_EOF'\n")
        operations.forEach { append(it).append('\n') }
        append("WRTPULSE_EOF\n")
        append("uci commit firewall && $FIREWALL_RELOAD; echo applied")
    }

    /** fw4's own dry run: it renders the ruleset from uci, staged changes included, and nft checks it. */
    const val FW4_CHECK = "fw4 check"

    /**
     * [firewallApply] for a batch that carries bedtime rules, with fw4's dry run between the
     * batch and the commit, as a pause has. The batch is staged into uci first; then `fw4 check`
     * renders the ruleset with it and nft checks that, so a rule nft would refuse never reaches
     * the commit. A failed check takes the batch back out of uci, says what fw4 said, and exits
     * non-zero before the watcher is armed, so no rollback fires for a change never made. Only
     * then is the file copied, the watcher armed (in the background, after the copy has landed),
     * and the batch committed and loaded. A router without fw4 skips the check.
     *
     * The watcher claims `confirm` as it wakes, creating it only if it is not there yet (noclobber,
     * in a subshell of its own), as [SCHED_CONFIRM] does: whichever of the two comes first wins,
     * so a confirm that lands once the watcher is putting the old file back fails instead of
     * saying `confirmed`. Only a `confirm` already there stops it: if the claim fails for another
     * reason it rolls back as before. It writes `rolled-back` only once the copy is back and loaded.
     */
    private fun firewallApplyChecked(operations: List<String>, seconds: Int): String = buildString {
        append("uci batch <<'WRTPULSE_EOF'\n")
        operations.forEach { append(it).append('\n') }
        append("WRTPULSE_EOF\n")
        append("# dry run: fw4 renders the ruleset with the batch staged, and nft checks it\n")
        append("if command -v fw4 >/dev/null 2>&1; then out=\$($FW4_CHECK 2>&1) || ")
        append("{ uci revert firewall; echo \"\$out\" >&2; echo 'fw4 check refused it, so nothing was committed' >&2; exit 1; }; fi\n")
        append("mkdir -p $FIREWALL_ROLLBACK_DIR && cp /etc/config/firewall $FIREWALL_ROLLBACK_DIR/firewall && ")
        append("rm -f $FIREWALL_ROLLBACK_DIR/confirm || ")
        append("{ uci revert firewall; echo 'could not keep a copy of the firewall to roll back to' >&2; exit 1; }\n")
        append("(sleep $seconds; (set -C; : > $FIREWALL_ROLLBACK_DIR/confirm) || [ ! -f $FIREWALL_ROLLBACK_DIR/confirm ] || exit 0; ")
        append("cp $FIREWALL_ROLLBACK_DIR/firewall /etc/config/firewall && ")
        append("$FIREWALL_RELOAD && echo rolled-back > $FIREWALL_ROLLBACK_DIR/last) >/dev/null 2>&1 &\n")
        append("uci commit firewall && $FIREWALL_RELOAD; echo applied")
    }

    /** Disarms the firewall rollback — sent once the app has re-read the router. */
    const val FIREWALL_CONFIRM = "touch $FIREWALL_ROLLBACK_DIR/confirm && echo confirmed"

    /**
     * [FIREWALL_CONFIRM] for a batch that carries bedtime rules: it creates `confirm` only if it
     * is not there yet (noclobber, so O_EXCL), and the watcher of that batch claims it the same
     * way as it wakes. Exactly one of them gets it. `confirmed` means the watcher will not put the
     * old file back; no `confirmed` means the watcher woke first and is doing so.
     */
    const val SCHED_CONFIRM = "(set -C; : > $FIREWALL_ROLLBACK_DIR/confirm) 2>/dev/null && echo confirmed"

    /**
     * Puts the firewall back as it was before the last apply, now rather than when the watcher
     * wakes: the re-read found the router doing something other than what was applied. The
     * watcher is disarmed first, so it does not restore and reload a second time, and nothing is
     * written to `last`: the app says why itself. `rolled-back` is printed only once the copy is
     * back and loaded. If either fails, `confirm` is taken away again, so a watcher that has not
     * woken yet tries the copy itself when it does, and the script exits non-zero. Its first line
     * on stderr says what failed: cp's own words, or that the reload did.
     */
    const val FIREWALL_ROLLBACK_NOW =
        "touch $FIREWALL_ROLLBACK_DIR/confirm; " +
            "if cp $FIREWALL_ROLLBACK_DIR/firewall /etc/config/firewall; then " +
            "$FIREWALL_RELOAD >/dev/null 2>&1 && { echo rolled-back; exit 0; }; " +
            "echo 'the old file is back in place, but the firewall reload failed' >&2; fi; " +
            "rm -f $FIREWALL_ROLLBACK_DIR/confirm; echo 'could not put the old firewall back' >&2; exit 1"

    /**
     * After a schedule Apply: the router's clock (whether a window is in effect as it lands) and
     * the bedtime rules the live ruleset holds, as nft prints them ([Parsers.liveSchedules]).
     */
    val SCHED_READBACK: String = listOf(
        "echo $SECTION clock" to ROUTER_NOW,
        "echo $SECTION live" to "nft list table inet fw4 2>/dev/null | grep -F '${Schedules.NAME_PREFIX}' || true",
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /** Whether the last watcher fired. Read on the next load so a revert is never silent. */
    const val FIREWALL_LAST = "cat $FIREWALL_ROLLBACK_DIR/last 2>/dev/null; rm -f $FIREWALL_ROLLBACK_DIR/last"

    // ── Factory reset ─────────────────────────────────────────────────────────
    // The red zone has to name what it is about to erase, so it reads the config it is
    // about to throw away first. Nothing here writes; the destructive line is FACTORY_RESET
    // and it runs only from the hold.

    /** Everything the reset screen names before it lets the hold arm. */
    val RESET_SUMMARY = listOf(
        "echo $SECTION wireless" to "uci show wireless 2>/dev/null",
        "echo $SECTION network" to "uci show network 2>/dev/null",
        "echo $SECTION firewall" to "uci show firewall 2>/dev/null",
        "echo $SECTION dhcp" to "uci show dhcp 2>/dev/null",
        "echo $SECTION packages" to "$USER_PACKAGES; true",
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /**
     * `firstboot -y && reboot` — wipes /overlay and restarts.
     *
     * Detached and delayed for the same reason as [flash]: the reboot kills the SSH session,
     * and a command still attached to it would look like a failure when it is the point.
     */
    const val FACTORY_RESET = "(sleep 1; firstboot -y && reboot) >/dev/null 2>&1 & echo resetting"

    /** Writes the backup and answers with its size, so the app can refuse an absurd one. */
    const val BACKUP_CREATE =
        "rm -f $BACKUP_FILE; sysupgrade -b $BACKUP_FILE >/dev/null 2>&1 && wc -c < $BACKUP_FILE"

    /**
     * The hex encoder, used when no base64 exists. `/1 "%02x"` is one byte per iteration,
     * so the output is continuous hex with nothing to strip.
     */
    private const val HEXDUMP = "hexdump -v -e '/1 \"%02x\"'"

    /**
     * Reads the archive back through the exec channel, which carries text, so the bytes have
     * to be encoded on the router.
     *
     * There is no encoder that is always present, and this took three passes against a real
     * router to get right. The reference device has NO `base64`, no `openssl` and no `od` —
     * `busybox --list` does not work there either. What it does have is `hexdump`. So the
     * encoders are tried in order against a one-byte probe, cheaper than encoding the file
     * twice to find out, and base64 is preferred only because it halves the transfer.
     *
     * Every encoder is fed on STDIN, never a file operand: some builds' `base64` takes no
     * filename, which produced a marker line and an empty payload. Redirection is the one
     * calling convention all of them share.
     *
     * The first line names the encoding — `b64`, `hex`, or `none` when the router cannot do
     * it at all, which is a real answer and not a failure to parse.
     */
    const val BACKUP_READ =
        "F=$BACKUP_FILE; " +
        "if echo t | base64 >/dev/null 2>&1; then echo b64; base64 < \"\$F\"; " +
        "elif echo t | busybox base64 >/dev/null 2>&1; then echo b64; busybox base64 < \"\$F\"; " +
        "elif echo t | openssl base64 >/dev/null 2>&1; then echo b64; openssl base64 -in \"\$F\"; " +
        "elif echo t | $HEXDUMP >/dev/null 2>&1; then echo hex; $HEXDUMP < \"\$F\"; " +
        "elif echo t | od -An -v -tx1 >/dev/null 2>&1; then echo hex; od -An -v -tx1 < \"\$F\" | tr -d ' \\n'; " +
        "else echo none; fi"

    /** /tmp is RAM. The copy on the router goes as soon as the phone has it. */
    const val BACKUP_CLEANUP = "rm -f $BACKUP_FILE"

    // ── Backup & restore ──────────────────────────────────────────────────────
    // A backup is read-only on the router and ends up on the phone. A restore is the mirror:
    // the archive is judged on the phone, sent up, judged AGAIN by the router's own tar, and
    // only then unpacked over /. The unpack is the one write, and the reboot follows it.

    /** What goes into a backup — sysupgrade's own list, one absolute path per line. */
    const val BACKUP_LIST = "sysupgrade -l 2>/dev/null"

    /**
     * The extra paths a backup carries beyond /etc/config — the user's own additions, one
     * per line. This is the file "Edit list" writes.
     */
    const val SYSUPGRADE_CONF = "/etc/sysupgrade.conf"
    const val READ_SYSUPGRADE_CONF = "cat $SYSUPGRADE_CONF 2>/dev/null"

    /**
     * Rewrites the extra-paths list wholesale. Each line is validated by [safeBackupPath]
     * before it gets here; the heredoc is quoted so nothing in it is expanded.
     */
    fun writeSysupgradeConf(paths: List<String>): String = buildString {
        append("cat > $SYSUPGRADE_CONF <<'WRTPULSE_EOF'\n")
        paths.filter { safeBackupPath(it) }.forEach { append(it).append('\n') }
        append("WRTPULSE_EOF\n")
        append("echo written; ").append(BACKUP_LIST)
    }

    /** An absolute path with no shell in it and no way to climb out of /. */
    fun safeBackupPath(path: String): Boolean =
        path.startsWith("/") && !path.contains("..") &&
            Regex("^[A-Za-z0-9/._@+-]{2,200}$").matches(path)

    /** Everything the backup screen reads on entry, in one round trip. */
    val BACKUP_INFO: String = listOf(
        "echo $SECTION board",
        BOARD,
        "echo $SECTION files",
        BACKUP_LIST,
        "echo $SECTION conf",
        READ_SYSUPGRADE_CONF,
        // The archive being restored has to fit in RAM alongside everything else there.
        "echo $SECTION tmp",
        "df -k /tmp | tail -n1",
    ).joinToString("; ")

    /** Where an archive being restored lands. /tmp, so the reboot that follows removes it. */
    const val RESTORE_FILE = "/tmp/wrtpulse-restore.tar.gz"

    /** Receives the archive on stdin and answers with the byte count actually written. */
    const val RESTORE_RECEIVE = "rm -f $RESTORE_FILE; cat > $RESTORE_FILE && wc -c < $RESTORE_FILE"

    /** The router's hash of what arrived, compared with the phone's before anything else. */
    val RESTORE_SHA256: String = imageSha256(RESTORE_FILE)

    /** The router's own tar reading the archive. If this fails, so would the restore. */
    const val RESTORE_LIST = "tar -tzf $RESTORE_FILE 2>&1"

    /**
     * The unpack. `sysupgrade -r` is `tar -C / -xzf` with sysupgrade's file checks in front
     * of it; it does not reboot on its own, so the app sends [REBOOT] once it has returned 0.
     */
    const val RESTORE_APPLY = "sysupgrade -r $RESTORE_FILE 2>&1"

    const val RESTORE_CLEANUP = "rm -f $RESTORE_FILE"

    /** Where a manually supplied image is put, so it lands under [safeImagePath] too. */
    const val MANUAL_IMAGE = "/tmp/wrtpulse-sysupgrade.bin"

    /**
     * A sysupgrade image pushed from the phone over stdin, the way a restore archive is.
     * Lands under [MANUAL_IMAGE] so [safeImagePath] covers it and `sysupgrade -T` judges it
     * before anything else does.
     */
    const val LOCAL_IMAGE_RECEIVE =
        "rm -f $MANUAL_IMAGE; cat > $MANUAL_IMAGE && wc -c < $MANUAL_IMAGE"

    /** Fetches a user-supplied image and answers with the byte count actually written. */
    fun downloadImage(url: String, dest: String = MANUAL_IMAGE): String =
        "rm -f '$dest'; { curl -fsSL -o '$dest' '$url' 2>/dev/null || " +
        "uclient-fetch -q -O '$dest' '$url'; } && wc -c < '$dest'"

    fun imageSha256(path: String): String = "sha256sum '$path' | cut -d' ' -f1"

    /**
     * Gives the RAM back. A downloaded image sits in tmpfs until the router reboots, and the
     * app is what put it there, so the app can take it away again.
     */
    fun discardImage(path: String): String = "rm -f '$path'"

    /**
     * What the server says the image weighs, so the RAM check can run BEFORE /tmp is filled
     * with a truncated file. Only curl can ask; a router without it simply gets no answer,
     * and the app treats "unknown" as "don't block" rather than inventing a number.
     */
    fun urlContentLength(url: String): String =
        "curl -sIL '$url' 2>/dev/null | " +
        "awk 'tolower(\$1)==\"content-length:\"{print \$2}' | tr -d '\\r' | tail -n1"

    /**
     * sysupgrade's own dry run: it reads the image's metadata and refuses one built for a
     * different device. This is the check that stands between a typo and a brick, so it runs
     * even when owut has already verified the download.
     */
    fun imageTest(path: String): String = "sysupgrade -T '$path' 2>&1"

    /**
     * The flash. Detached like [REBOOT] and for the same reason — sysupgrade takes the
     * connection down with it, and a foreground command would never get to answer.
     *
     * `-n` discards config, which also resets the LAN address and regenerates dropbear's
     * host key; [FirmwareStore] is where the user is told that.
     */
    fun flash(path: String, keepSettings: Boolean): String =
        "(sleep 1; sysupgrade ${if (keepSettings) "" else "-n "}'$path') >/dev/null 2>&1 & echo flashing"

    // ── SSH keys ──────────────────────────────────────────────────────────────
    // dropbear reads /etc/dropbear/authorized_keys, one key per line. The file is the whole
    // access-control list for this router, and the app is holding one of its entries, so
    // every write here is narrower than it looks: never rewrite the file wholesale, only
    // append a validated line or drop the one line that carries a known blob.

    const val AUTHORIZED_KEYS = "/etc/dropbear/authorized_keys"

    /**
     * A public key as it may be interpolated into a shell command and appended to the file
     * that decides who can log in.
     *
     * The blob is base64 and the type is from a fixed set, so both are checked against their
     * own alphabet rather than escaped. Anything with a newline is refused outright: one
     * line is one key, and a smuggled newline would be a second entry nobody agreed to.
     */
    fun safePublicKeyLine(line: String): Boolean = parsePublicKey(line) != null

    /** The types dropbear actually accepts, so a typo cannot become a dead entry. */
    private val KEY_TYPES = setOf(
        "ssh-ed25519", "ssh-rsa", "ecdsa-sha2-nistp256",
        "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521",
        "sk-ssh-ed25519@openssh.com", "sk-ecdsa-sha2-nistp256@openssh.com",
    )

    /**
     * Splits a pasted line into (type, blob, comment), or null when it is not a key.
     *
     * The comment is rebuilt from a safe alphabet rather than trusted: it is free text that
     * would otherwise reach a shell, and no key stops working for want of punctuation in
     * its label.
     */
    fun parsePublicKey(line: String): Triple<String, String, String>? {
        val text = line.trim()
        if (text.isEmpty() || text.length > 4096) return null
        if (text.any { it == '\n' || it == '\r' }) return null
        val parts = text.split(Regex("\\s+"), limit = 3)
        if (parts.size < 2) return null
        val type = parts[0]
        val blob = parts[1]
        if (type !in KEY_TYPES) return null
        if (blob.length < 16 || !blob.all { it.isLetterOrDigit() || it in "+/=" }) return null
        return Triple(type, blob, cleanComment(parts.getOrElse(2) { "" }))
    }

    /**
     * A key's label as the file will carry it: the safe alphabet a pasted comment is rebuilt
     * from, because both end up inside a shell command. Empty is a legitimate answer — a
     * key needs no label.
     */
    fun cleanComment(raw: String): String =
        raw.filter { it.isLetterOrDigit() || it in "._@- " }.trim().take(120).trim()

    /**
     * Everything the SSH keys screen needs, in one round trip. The bare `echo` ends the file's
     * last line when it has no newline (a file edited by hand, say). Without it the next marker
     * joins that line: the section after it never starts, and the key on the line reads as gone,
     * or with the marker in its label. When the file does end in one, [Parsers.sections] trims
     * the blank line this leaves.
     */
    val SSH_KEYS: String = listOf(
        "echo $SECTION keys",
        "cat $AUTHORIZED_KEYS 2>/dev/null",
        "echo",
        "echo $SECTION perms",
        "ls -l $AUTHORIZED_KEYS 2>/dev/null",
        "echo $SECTION dropbear",
        "uci show dropbear 2>/dev/null",
    ).joinToString("; ")

    /**
     * Appends the app's public key to dropbear's authorized_keys, idempotently.
     * The key line is base64 + spaces — safe inside single quotes.
     */
    fun installKey(publicLine: String): String {
        val f = AUTHORIZED_KEYS
        return "mkdir -p /etc/dropbear && touch $f && " +
            "(grep -qF '$publicLine' $f || echo '$publicLine' >> $f) && chmod 600 $f"
    }

    /**
     * Relabels the one line carrying this blob. The comment is the only free text on an
     * authorized_keys line and the only thing a rename touches: the blob is matched as the
     * second field, exactly, and the type and blob are written back as they were. Same
     * temp-file-then-move discipline as [removeKey], for the same reason. Both values have
     * been through their alphabets — base64, and [cleanComment] — so single quotes hold them.
     */
    fun renameKey(blob: String, comment: String): String {
        val f = AUTHORIZED_KEYS
        return "[ -f $f ] || { echo missing; exit 1; }; " +
            "awk -v b='$blob' -v c='$comment' " +
            "'\$2 == b { line = \$1 \" \" \$2; if (c != \"\") line = line \" \" c; print line; next } { print }' " +
            "$f > $f.tmp && mv $f.tmp $f && chmod 600 $f && echo renamed"
    }

    /**
     * Drops the one line carrying this blob. Matched on the blob rather than the whole line
     * because the comment is cosmetic and may have been edited on the router; the blob is
     * the key. `grep -vF` on a fixed string, written to a temp file and moved into place, so
     * a full disk truncates the temp copy rather than the access list.
     */
    fun removeKey(blob: String): String {
        val f = AUTHORIZED_KEYS
        // grep exits 1 when it prints nothing, which for `-v` is the perfectly good outcome
        // of removing the only line. Chaining on && therefore skipped the mv and left the
        // key in place — exactly in the last-key case that matters most. Exit 2 is the real
        // error, so the status is checked rather than assumed.
        return "[ -f $f ] || { echo missing; exit 1; }; " +
            "grep -vF '$blob' $f > $f.tmp; rc=\$?; " +
            "if [ \$rc -le 1 ]; then mv $f.tmp $f && chmod 600 $f && echo removed; " +
            "else rm -f $f.tmp; echo \"grep failed: \$rc\"; exit 1; fi"
    }

    /**
     * What a switch to a key the user already has reads first, in one round trip: the keys
     * screen's read, then the key types this dropbear was built with (`dropbearkey -h` lists
     * exactly those, ECDSA curves included), then whether root's password is blank — OpenWrt's
     * dropbear then lets root in with no password at all, and a login proves nothing. Only a
     * count crosses for root, never the hash. Reads only.
     */
    val KEY_IMPORT_READ: String = listOf(
        SSH_KEYS,
        "echo $SECTION types",
        "dropbearkey -h 2>&1",
        "echo $SECTION rootpw",
        "grep -c '^root::' /etc/shadow 2>/dev/null",
    ).joinToString("; ")

    /**
     * Appends a key the user brought, unless dropbear reads a line with it already. Unlike
     * [installKey], which matches the whole line, this matches the blob, as a whole field of
     * any line but two that dropbear never matches: a `#` comment, and the key's own type-then-
     * blob line out of shape (indented, or a tab or a second space after the type, where
     * dropbear wants the type at the line's first byte and one space after it). The same key
     * under another label is the same key, and a second line for it would be a duplicate; a
     * copy dropbear skips gets a line it reads after it, and stays as it was. It is the test
     * [KeyImport.RouterKeys.mentions] makes of the file. A file whose last line has no newline
     * (one edited by hand, say) gets one first, as [adblockAllow] does: the key would otherwise
     * join that line, and taking it back would take the key that was on it too. The line is
     * rebuilt from parts that have been through [parsePublicKey]'s alphabets, so single quotes
     * hold it, type and blob included; null when they don't.
     */
    fun authorizeKey(type: String, blob: String, comment: String): String? {
        val line = authorizedLine(type, blob, comment) ?: return null
        val f = AUTHORIZED_KEYS
        return "mkdir -p /etc/dropbear && touch $f && " +
            "(awk -v t='$type' -v b='$blob' " +
            "'\$1 ~ /^#/ || (\$1 == t && \$2 == b && \$0 != (t \" \" b) && index(\$0, t \" \" b \" \") != 1) { next } " +
            "{ for (i = 1; i <= NF; i++) if (\$i == b) seen = 1 } END { exit !seen }' $f || " +
            "{ [ -n \"\$(tail -c 1 $f)\" ] && echo >> $f; echo '$line' >> $f; }) && chmod 600 $f"
    }

    /**
     * Takes back out the line [authorizeKey] appended, and nothing else: matched as that whole
     * line, so a line that was there before stays even when it carries the same blob, behind
     * options or after a `#`. Same temp-file-then-move discipline and exit-code check as
     * [removeKey]. Null where [authorizeKey] is.
     */
    fun takeBackKey(type: String, blob: String, comment: String): String? {
        val line = authorizedLine(type, blob, comment) ?: return null
        val f = AUTHORIZED_KEYS
        return "[ -f $f ] || { echo missing; exit 1; }; " +
            "grep -vxF '$line' $f > $f.tmp; rc=\$?; " +
            "if [ \$rc -le 1 ]; then mv $f.tmp $f && chmod 600 $f && echo removed; " +
            "else rm -f $f.tmp; echo \"grep failed: \$rc\"; exit 1; fi"
    }

    /** The line [authorizeKey] writes and [takeBackKey] matches, or null unless every part holds. */
    private fun authorizedLine(type: String, blob: String, comment: String): String? {
        val line = listOf(type, blob, cleanComment(comment)).filter { it.isNotBlank() }.joinToString(" ")
        val parsed = parsePublicKey(line) ?: return null
        return line.takeIf { parsed.first == type && parsed.second == blob }
    }

    /**
     * What the fresh login that proves an imported key runs: the shell's no-op. The login is
     * the proof; this shows the new connection can run a command, as every screen will ask it to.
     */
    const val KEY_PROOF = ":"


    // -----------------------------------------------------------------------
    // LAN & local network — design screens 20-25
    // -----------------------------------------------------------------------

    /**
     * One line per netdev: name, operstate, carrier, link speed, MAC, and whether real
     * hardware sits behind it.
     *
     * Read out of sysfs rather than from `ubus call network.device status` because sysfs is
     * on every target and needs no JSON: the switch-port row has to work on an ath79 box
     * with three files in /bin as much as on filogic. `speed` is unreadable while a port is
     * down, hence the fallbacks.
     */
    const val NETDEVS =
        "for d in /sys/class/net/*; do n=\"\${d##*/}\"; " +
        "echo \"\$n \$(cat \$d/operstate 2>/dev/null || echo unknown) " +
        "\$(cat \$d/carrier 2>/dev/null || echo -) " +
        "\$(cat \$d/speed 2>/dev/null || echo -) " +
        "\$(cat \$d/address 2>/dev/null || echo -) " +
        "\$([ -e \$d/device ] && echo phy || echo virt) " +
        // Every wireless netdev has a phy80211 link. Naming is no test: OpenWrt 24.10 calls
        // them phy0-ap0 and phy0-sta0, and older releases called them wlan0.
        "\$([ -e \$d/phy80211 ] && echo wifi || echo wired)\"; done"

    /**
     * Everything the LAN screen reads, in one round trip: both config files, what netifd
     * says is actually live, the lease file, and the ports.
     */
    fun lanState(section: String = "lan"): String = listOf(
        "echo $SECTION net" to NETWORK_CONFIG,
        "echo $SECTION dhcp" to "uci show dhcp 2>/dev/null",
        "echo $SECTION live" to "ubus call network.interface.$section status 2>/dev/null || echo '{}'",
        "echo $SECTION leases" to "cat /tmp/dhcp.leases 2>/dev/null",
        "echo $SECTION neigh" to "ip neigh show",
        "echo $SECTION links" to NETDEVS,
        // Whether the DHCP server is actually serving, as opposed to configured to.
        "echo $SECTION dnsmasq" to "pgrep dnsmasq >/dev/null 2>&1 && echo running || echo stopped",
        "echo $SECTION swconfig" to SWCONFIG,
        "echo $SECTION board" to BOARD_SWITCH,
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /**
     * The switch block of `/etc/board.json`: which chip ports are wired to which case socket,
     * and which is the CPU port. LuCI's switch page reads the same file, which is how it
     * shows "LAN 1" and "LAN 2" on a chip that reports seven ports. Empty on DSA boards and
     * on any board whose file has no switch block.
     */
    val BOARD_SWITCH = "jsonfilter -i /etc/board.json -e '@.switch' 2>/dev/null || true"

    /**
     * The switch chip, on the boards that still have one.
     *
     * `help` carries the port count and which port is the CPU — the two facts that decide
     * whether a VLAN edit can be offered at all — and `show` is the only place the per-socket
     * link state exists, because a swconfig board's sockets are not netdevs. Empty on a DSA
     * board, where the binary is not installed.
     */
    val SWCONFIG =
        // `exit 0` would end the whole batched script and take any later section with it, so
        // the absent-binary case is a plain empty branch.
        "if command -v swconfig >/dev/null 2>&1; then swconfig list; " +
        "for d in \$(swconfig list | sed -n 's/^Found:*[[:space:]]*\\([^ ]*\\).*/\\1/p'); do " +
        "echo \"# \$d\"; swconfig dev \$d help 2>/dev/null; " +
        "swconfig dev \$d show 2>/dev/null; done; fi"

    /**
     * The first thing asked of a router reached over the setup cable. Failsafe mode has no
     * ubus and no overlay, so the board call alone would look like a dead router; the marker
     * file names the state instead, and the board name comes from sysinfo either way.
     */
    const val HOP_PROBE =
        "[ -f /tmp/.failsafe ] && echo wrtpulse-failsafe; cat /tmp/sysinfo/board_name 2>/dev/null; " +
            "echo $SECTION board; $BOARD 2>/dev/null; true"

    /**
     * A uci list is replaced wholesale: `set` on a list option collapses it to one value, so
     * the old list is deleted and the new one built back up with `add_list`. An empty list
     * is the delete on its own.
     */
    fun listOps(path: String, values: List<String>): List<String> =
        listOf("delete " + path) + values.map { "add_list " + path + "='" + escapeValue(it) + "'" }

    /** uci values travel single-quoted inside the batch heredoc; a quote must not break out. */
    fun escapeValue(value: String): String = value.replace("'", "'\\''")

    /**
     * Reload after LAN changes. dnsmasq only needs a restart; anything in `network` needs
     * netifd, and moving the router's own address takes the session with it — which is why
     * the reload is detached and the caller treats a dropped link as success.
     */
    fun lanReload(network: Boolean, dhcp: Boolean, movesAddress: Boolean): String = when {
        movesAddress ->
            // The reply cannot come back over a link this command is about to take down.
            "(sleep 1; /etc/init.d/network reload" +
                (if (dhcp) "; /etc/init.d/dnsmasq restart" else "") +
                ") >/dev/null 2>&1 & echo scheduled"
        network && dhcp -> "/etc/init.d/network reload >/dev/null 2>&1; /etc/init.d/dnsmasq restart >/dev/null 2>&1; echo done"
        network -> "/etc/init.d/network reload >/dev/null 2>&1; echo done"
        dhcp -> "/etc/init.d/dnsmasq restart >/dev/null 2>&1; echo done"
        else -> "echo done"
    }

    // -----------------------------------------------------------------------
    // Internet & WAN gateways — design screens 26-30
    // -----------------------------------------------------------------------

    /** Everything the WAN screens read, in one round trip. */
    val WAN_STATE = listOf(
        "echo $SECTION net" to NETWORK_CONFIG,
        "echo $SECTION fw" to FIREWALL_CONFIG,
        // The v6 half of the LAN is configured in dhcp, not network.
        "echo $SECTION dhcp" to "uci show dhcp 2>/dev/null",
        "echo $SECTION dump" to "ubus call network.interface dump 2>/dev/null || echo '{}'",
        "echo $SECTION links" to NETDEVS,
        // Which protocols netifd can actually bring up on this router. PPPoE, PPtP and PPPoA
        // have no script of their own: ppp.sh registers each one only when its pppd plugin
        // is installed, so the plugin directory is listed too.
        "echo $SECTION protos" to "ls /lib/netifd/proto 2>/dev/null; ls /usr/lib/pppd/*/ 2>/dev/null",
        // The switch chip on a swconfig board: its sockets are numbers here, not netdevs.
        "echo $SECTION swconfig" to SWCONFIG,
        "echo $SECTION board" to BOARD_SWITCH,
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /**
     * Everything the static-routes screen reads: the config, the interface dump (for each
     * interface's live subnet), and what the kernel actually holds for both families.
     */
    val ROUTES_STATE = listOf(
        "echo $SECTION net" to NETWORK_CONFIG,
        "echo $SECTION dump" to "ubus call network.interface dump 2>/dev/null || echo '{}'",
        "echo $SECTION v4" to "ip -4 route show 2>/dev/null",
        "echo $SECTION v6" to "ip -6 route show 2>/dev/null",
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /**
     * The connection test: three pings each at the gateway, and at two resolvers beyond it.
     *
     * Split that way on purpose — the gateway answering while 1.1.1.1 does not is a
     * different fault from the gateway itself being unreachable, and the screen can only say
     * which if it measures both.
     */
    fun pingTest(gateway: String, device: String): String = buildList {
        // A standby uplink holds no default route and so has no gateway to ping. Pinging
        // loopback instead — what this used to do — reports a healthy "gateway" for a link
        // that has none, so the section is simply left out and the store says so.
        if (gateway.isNotBlank()) add("echo $SECTION gw" to pingOne(gateway, device))
        add("echo $SECTION dns1" to pingOne("1.1.1.1", device))
        add("echo $SECTION dns2" to pingOne("8.8.8.8", device))
        // Name resolution is a separate failure from reachability, and the one people meet.
        add("echo $SECTION name" to pingOne("openwrt.org", device))
    }.joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /**
     * `-I <device>` is what makes this a test of one uplink rather than of the router.
     *
     * Without it every packet follows the default route, so testing a standby WAN silently
     * measured the primary and reported it as the standby's own result.
     */
    private fun pingOne(target: String, device: String) =
        "ping -c 3 -W 2 -q " +
            (if (device.isBlank()) "" else "-I '${escapeValue(device)}' ") +
            "'$target' 2>&1 || true"

    /**
     * Arms the rollback, then applies. The router keeps a copy of `/etc/config/network` and
     * puts it back unless the app confirms within [seconds] — which is the only protection
     * available when the change being applied is the one that carries the connection.
     *
     * The watcher is detached from this session on purpose: it has to outlive the link.
     *
     * [packages] is every config file the batch writes into, not just `network`. IPv6 on this
     * screen is half `network` and half `dhcp` — odhcpd's `ra`, `dhcpv6` and `ndp` live in the
     * latter — and committing only `network` left the dhcp half sitting in uci's delta: unwritten
     * to disk, invisible because `uci show` merges the delta back, and eventually committed by
     * whichever unrelated screen ran `uci commit dhcp` next.
     *
     * Every committed file is also snapshotted and restored, so a rollback puts back exactly what
     * the apply touched. Restoring `network` alone would leave the dhcp half applied against the
     * old network config — the mismatch a relay setup fails on.
     */
    fun wanApply(
        operations: List<String>,
        packages: List<String>,
        reload: String,
        seconds: Int = 30,
    ): String = buildString {
        val pkgs = packages.ifEmpty { listOf("network") }
        append("mkdir -p $ROLLBACK_DIR && ")
        pkgs.forEach { append("cp /etc/config/$it $ROLLBACK_DIR/$it && ") }
        append("rm -f $ROLLBACK_DIR/confirm && ")
        append("(sleep $seconds; [ -f $ROLLBACK_DIR/confirm ] && exit 0; ")
        pkgs.forEach { append("cp $ROLLBACK_DIR/$it /etc/config/$it; ") }
        append("/etc/init.d/network reload; ")
        if ("dhcp" in pkgs) append("$ODHCPD_RELOAD; ")
        if ("firewall" in pkgs) append("$FIREWALL_RELOAD; ")
        append("echo rolled-back > $ROLLBACK_DIR/last) ")
        append(">/dev/null 2>&1 &\n")
        append("uci batch <<'WRTPULSE_EOF'\n")
        operations.forEach { append(it).append('\n') }
        append("WRTPULSE_EOF\n")
        append(pkgs.joinToString(" && ") { "uci commit $it" })
        append(" && ").append(reload).append("; echo applied")
    }

    /**
     * Router advertisements and DHCPv6 are odhcpd's, and it only re-reads `/etc/config/dhcp` when
     * told to. `network reload` does not tell it, so without this a committed `ra`/`dhcpv6`/`ndp`
     * change sits on disk while clients carry on with the old advertisements. Absent on a router
     * that serves v6 from dnsmasq instead, hence the guard rather than a bare call.
     */
    const val ODHCPD_RELOAD =
        "[ -x /etc/init.d/odhcpd ] && /etc/init.d/odhcpd reload >/dev/null 2>&1; " +
            "[ -x /etc/init.d/dnsmasq ] && /etc/init.d/dnsmasq reload >/dev/null 2>&1; :"

    const val ROLLBACK_DIR = "/tmp/wrtpulse-wan"

    /**
     * Disarms the rollback. Called once the app has re-read the router across the change, so
     * "the app came back" is what confirms it rather than the command returning 0 — an
     * `ifup` answers long before the line is actually up.
     */
    const val WAN_CONFIRM = "touch $ROLLBACK_DIR/confirm && echo confirmed"

    /** Whether the watcher put the old config back while the app was away. */
    const val WAN_ROLLBACK_STATE =
        "cat $ROLLBACK_DIR/last 2>/dev/null; [ -f $ROLLBACK_DIR/confirm ] && echo confirmed || echo pending"

    /** Brings one interface down and up — the gentle reload when no device section changed. */
    fun ifup(name: String) = "ifup '$name' >/dev/null 2>&1; echo done"

    /**
     * Takes one interface down and leaves it there: the address goes, the route goes, a PPPoE
     * session ends, a Wi-Fi client disassociates. Nothing brings it back but [ifup] or a
     * reboot — netifd does not retry a stopped interface.
     */
    fun ifdown(name: String) = "ifdown '$name' >/dev/null 2>&1; echo done"

    /** A new or edited `config device` needs netifd to rebuild it, which ifup will not do. */
    const val NETWORK_RELOAD = "/etc/init.d/network reload >/dev/null 2>&1; echo done"

    /** The raw uci lines behind one LAN section — what "view command" reveals. */
    fun showUci(path: String) = "uci show $path 2>/dev/null"

    /** dropbear's own view of whether a password will still get you in. */
    const val PASSWORD_AUTH_HELP =
        "uci set dropbear.@dropbear[0].PasswordAuth='off'; " +
        "uci set dropbear.@dropbear[0].RootPasswordAuth='off'; " +
        "uci commit dropbear; /etc/init.d/dropbear restart"

    // ── Root password ─────────────────────────────────────────────────────────

    /**
     * What the Root password screen and the Dashboard's nudge read, in one round trip: root's
     * line from /etc/shadow (or a marker when there is none to read), root's line from
     * /etc/passwd for a router that keeps the hash there, where `passwd` lives and what it
     * resolves to, dropbear's login policy, and how many keys can log in.
     *
     * Root's hash crosses the session only to be reduced to blank / set / locked and a
     * fingerprint by [RootPassword.parse]; nothing keeps it or shows it.
     */
    val ROOT_PASSWORD_READ: String = listOf(
        "echo $SECTION shadow",
        "if [ ! -e /etc/shadow ]; then echo '${RootPassword.ABSENT}'; " +
            "elif [ ! -r /etc/shadow ]; then echo '${RootPassword.UNREADABLE}'; " +
            "else grep '^root:' /etc/shadow | head -n 1; fi",
        "echo $SECTION passwd",
        "grep '^root:' /etc/passwd 2>/dev/null | head -n 1",
        "echo $SECTION tool",
        "P=\$(command -v passwd 2>/dev/null); [ -n \"\$P\" ] && { echo \"\$P\"; readlink -f \"\$P\" 2>/dev/null; }",
        "echo $SECTION dropbear",
        "uci show dropbear 2>/dev/null",
        "echo $SECTION keys",
        "grep -c '^[^#[:space:]]' $AUTHORIZED_KEYS 2>/dev/null",
    ).joinToString("; ")

    /**
     * The whole command line that sets root's password. Nothing secret is on it: the new
     * password goes to passwd's stdin through the SSH channel ([passwdStdin]), so it is never
     * in an argv the router's process list, logs or shell history could see. As root, busybox
     * passwd asks for no old password — only the new one, twice. There is no dry run to offer;
     * the proof is a re-read of /etc/shadow and a fresh login with the new password.
     */
    const val PASSWD_ROOT = "passwd root"

    /**
     * The bytes passwd reads: the new password, a newline, the same again, a newline — what a
     * person types at its two prompts. The caller wipes the array once it has been sent, and
     * the intermediate characters are wiped here.
     */
    fun passwdStdin(password: CharArray): ByteArray {
        val chars = CharArray(password.size * 2 + 2)
        password.copyInto(chars, 0)
        chars[password.size] = '\n'
        password.copyInto(chars, password.size + 1)
        chars[chars.size - 1] = '\n'
        val encoded = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(chars))
        val bytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
        chars.fill('\u0000')
        if (encoded.hasArray()) encoded.array().fill(0)
        return bytes
    }

    /**
     * What the screen shows for [PASSWD_ROOT]: the command, and the two lines typed into it as
     * bullets. Built from a length only, so it cannot carry the password even by mistake.
     */
    fun passwdPreview(length: Int): String {
        val mask = when {
            length <= 0 -> "…"
            length > PREVIEW_BULLETS -> "•".repeat(PREVIEW_BULLETS) + "…"
            else -> "•".repeat(length)
        }
        return "$ $PASSWD_ROOT\n  stdin  $mask ↵ $mask ↵"
    }

    /** The comment under [passwdPreview], as the design words it. */
    const val PASSWD_PREVIEW_NOTE =
        "# typed into the SSH channel: never on a command\n# line, never in the journal or a log"

    /** Past this many, the preview stops drawing one bullet per character and the line keeps its width. */
    private const val PREVIEW_BULLETS = 16

    // ── Mesh ──────────────────────────────────────────────────────────────────
    // A primary is read like the wireless screen plus what the nodes need to know; a node is
    // written in one batch under a rollback like the WAN's, because the batch moves the
    // node's own address and the app has to find it again afterwards.

    const val MESH_DIR = "/tmp/wrtpulse-mesh"

    /** Whether the installed wpa_supplicant was built with 802.11s. `wpad-basic-*` was not. */
    const val MESH_CAPABLE = "wpa_supplicant -vmesh >/dev/null 2>&1 && echo yes || echo no"

    /** The wpad variant installed — `wpad-basic-mbedtls`, `wpad-mesh-openssl`, bare `wpad`. */
    const val WPAD_NAME =
        "(opkg list-installed 2>/dev/null || apk list -I 2>/dev/null) | grep -oE '^wpad(-[a-z]+)*' | head -n1"

    /** The hostapd config items the roaming options turn into — what [HOSTAPD_PROBE] asks about. */
    val HOSTAPD_PROBE_ITEMS: List<String> = listOf(
        "bss_transition=1", "rrm_neighbor_report=1", "rrm_beacon_report=1",
        "mobility_domain=a1b2", "ft_over_ds=0", "ft_psk_generate_local=1",
    )

    /** A config item no hostapd knows, so the probe file is always rejected while being parsed. */
    const val HOSTAPD_PROBE_MARKER = "wrtpulse_probe_end"
    private const val HOSTAPD_PROBE_FILE = "/tmp/wrtpulse-hostapd-probe.conf"

    /**
     * Asks hostapd itself which roaming options it accepts, and prints the ones it does not.
     *
     * hostapd rejects a whole radio's config over one unknown item: `bss_transition=1` on
     * wpad-basic logged "unknown configuration item" and `add_iface failed` on both phys of
     * the reference router, and every SSID went dark. Grepping the binary for the item name is
     * not a test — the full build carries the literal for its ubus method whether or not the
     * config parser knows it. So the probe hands hostapd a file of the candidate items plus
     * [HOSTAPD_PROBE_MARKER], which nothing knows: hostapd lists every unknown item and exits
     * while still parsing, before it touches a driver or the running daemon. An answer without
     * the marker means hostapd never parsed the file, and [Parsers.hostapdUnknownItems] says so.
     */
    val HOSTAPD_PROBE: String =
        "printf '%s\\n' interface=wrtpulse-probe0 ssid=wrtpulse-probe ${HOSTAPD_PROBE_ITEMS.joinToString(" ")} " +
        "$HOSTAPD_PROBE_MARKER=1 > $HOSTAPD_PROBE_FILE; " +
        "hostapd $HOSTAPD_PROBE_FILE 2>&1 | grep -oE \"unknown configuration item '[A-Za-z0-9_]+'\" | awk -F\"'\" '{print \$2}'; " +
        "rm -f $HOSTAPD_PROBE_FILE"

    const val WIFI_ROLLBACK_DIR = "/tmp/wrtpulse-wifi"

    /**
     * Arms a rollback, then applies a wireless batch. When hostapd rejects the new config the
     * phone running the app is usually one of the clients that just lost its network, so the
     * router keeps the pre-change file and puts it back on its own unless the app confirms
     * within [seconds]. The app confirms ([WIFI_CONFIRM]) only after [AP_HEALTH] shows every
     * AP beaconing again, and restores at once ([WIFI_ROLLBACK_NOW]) when it shows they are
     * not. Detached so it outlives the link, like [wanApply].
     */
    fun wifiApply(operations: List<String>, seconds: Int = 90): String = buildString {
        append("mkdir -p $WIFI_ROLLBACK_DIR && cp /etc/config/wireless $WIFI_ROLLBACK_DIR/wireless && ")
        append("rm -f $WIFI_ROLLBACK_DIR/confirm $WIFI_ROLLBACK_DIR/last && ")
        append("(sleep $seconds; [ -f $WIFI_ROLLBACK_DIR/confirm ] && exit 0; ")
        append("cp $WIFI_ROLLBACK_DIR/wireless /etc/config/wireless; wifi reload; ")
        append("echo rolled-back > $WIFI_ROLLBACK_DIR/last) >/dev/null 2>&1 &\n")
        append("uci batch <<'WRTPULSE_EOF'\n")
        operations.forEach { append(it).append('\n') }
        append("WRTPULSE_EOF\n")
        append("uci commit wireless && wifi reload; echo applied")
    }

    /** Disarms the wireless rollback — sent once every AP is seen beaconing again. */
    const val WIFI_CONFIRM = "touch $WIFI_ROLLBACK_DIR/confirm && echo confirmed"

    /** Puts the pre-change wireless config back now; disarms the timer first so it does not reload twice. */
    const val WIFI_ROLLBACK_NOW =
        "touch $WIFI_ROLLBACK_DIR/confirm; cp $WIFI_ROLLBACK_DIR/wireless /etc/config/wireless && wifi reload && " +
        "echo rolled-back > $WIFI_ROLLBACK_DIR/last; echo rolled-back"

    /** Whether the router rolled a wireless change back by itself while the app was away; read once. */
    const val WIFI_LAST = "cat $WIFI_ROLLBACK_DIR/last 2>/dev/null; rm -f $WIFI_ROLLBACK_DIR/last"

    /** Every wireless netdev with its type and, only when it is actually on the air, its channel. */
    const val AP_HEALTH = "iw dev 2>/dev/null | grep -E 'Interface|type|channel'"

    /** The config items hostapd refused recently — why an AP did not come back. */
    const val HOSTAPD_REJECTIONS =
        "logread -l 300 2>/dev/null | grep -oE \"unknown configuration item '[A-Za-z0-9_]+'\" | awk -F\"'\" '{print \$2}' | sort -u"

    /** Every mesh point that is up, as `# <ifname>` followed by its `iw station dump`. */
    const val MESH_PEERS =
        "for i in \$(iw dev 2>/dev/null | awk '/Interface/{print \$2}'); do " +
        "if iw dev \$i info 2>/dev/null | grep -q 'type mesh'; then echo \"# \$i\"; " +
        "iw dev \$i station dump 2>/dev/null; fi; done"

    /** Every wireless netdev with its MAC and type — `iw dev` cut to the lines that matter. */
    const val WIFI_MACS = "iw dev 2>/dev/null | grep -E 'Interface|addr|type'"

    /** Free overlay space, the same line the package screen reads. */
    const val OVERLAY_FREE = "df -k /overlay 2>/dev/null | tail -n1"

    /**
     * One ping per node, all at once: five nodes that are off cost one second, not five.
     * Prints `<ip> <rtt-ms>` or `<ip> -` per address. Addresses come from the app's own
     * saved rows and are confined to the characters an address can carry before they get here.
     */
    fun pingHosts(ips: List<String>): String {
        val safe = ips.filter { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c in ".:-" } }
        if (safe.isEmpty()) return "true"
        return safe.joinToString(" ") { ip ->
            "(r=\$(ping -c1 -W1 '$ip' 2>/dev/null | sed -n 's/.*time=\\([0-9.]*\\).*/\\1/p' | head -n1); " +
                "echo \"$ip \${r:--}\") &"
        } + " wait"
    }

    /** Everything the mesh screen reads on a primary, in one round trip. */
    fun meshState(nodeIps: List<String>): String = listOf(
        "echo $SECTION uci" to WIRELESS_CONFIG,
        "echo $SECTION status" to "ubus call network.wireless status 2>/dev/null || echo '{}'",
        "echo $SECTION net" to NETWORK_CONFIG,
        "echo $SECTION dhcp" to "uci show dhcp 2>/dev/null",
        "echo $SECTION iwinfo" to IWINFO,
        "echo $SECTION capable" to MESH_CAPABLE,
        "echo $SECTION wpad" to WPAD_NAME,
        "echo $SECTION hostapd" to HOSTAPD_PROBE,
        "echo $SECTION wifilast" to WIFI_LAST,
        "echo $SECTION pm" to DETECT_PACKAGE_MANAGER,
        "echo $SECTION peers" to MESH_PEERS,
        "echo $SECTION macs" to WIFI_MACS,
        "echo $SECTION leases" to "cat /tmp/dhcp.leases 2>/dev/null",
        "echo $SECTION neigh" to "ip neigh show",
        "echo $SECTION df" to OVERLAY_FREE,
        "echo $SECTION board" to BOARD,
        "echo $SECTION presnap" to NODE_SNAPSHOT_STATE,
        "echo $SECTION swconfig" to SWCONFIG,
        "echo $SECTION boardsw" to BOARD_SWITCH,
        "echo $SECTION ping" to pingHosts(nodeIps),
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /** Everything the join wizard needs to know about the router that is about to become a node. */
    val MESH_NODE_STATE: String = listOf(
        "echo $SECTION net" to NETWORK_CONFIG,
        "echo $SECTION dhcp" to "uci show dhcp 2>/dev/null",
        "echo $SECTION uci" to WIRELESS_CONFIG,
        "echo $SECTION status" to "ubus call network.wireless status 2>/dev/null || echo '{}'",
        "echo $SECTION board" to BOARD_SWITCH,
        "echo $SECTION swconfig" to SWCONFIG,
        "echo $SECTION links" to NETDEVS,
        "echo $SECTION dump" to "ubus call network.interface dump 2>/dev/null || echo '{}'",
        "echo $SECTION capable" to MESH_CAPABLE,
        "echo $SECTION wpad" to WPAD_NAME,
        "echo $SECTION hostapd" to HOSTAPD_PROBE,
        "echo $SECTION pm" to DETECT_PACKAGE_MANAGER,
        "echo $SECTION df" to OVERLAY_FREE,
        "echo $SECTION macs" to WIFI_MACS,
        "echo $SECTION system" to BOARD,
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /**
     * Replaces the wpad build with the one that has 802.11s. apk does it as one transaction
     * that also pulls the matching hostapd-common; opkg downloads first so the box is never
     * left with no wpad at all, and puts the old one back if the new one will not install.
     * Either way the marker `$MESH_DIR/swap` ends up holding `ok` or `failed`.
     *
     * [detached] is the difference between the two control paths. When the phone is on this
     * router's own Wi-Fi, the swap restarts every radio and takes that link with it, so it has
     * to run detached and the app polls the marker while the Wi-Fi is gone. When the app
     * reaches the router over Ethernet instead — a node found on the primary's LAN through the
     * cable — the radio bounce never touches the control path, so the swap runs in the
     * foreground and prints its verdict as the last line: a detached job that outlives its
     * channel is not needed, and would be culled by SIGHUP before a slow download finished.
     */
    fun wpadSwap(remove: String, install: String, manager: String, detached: Boolean = true): String {
        require(safePackageName(remove) && safePackageName(install)) { "package name" }
        val safeRemove = remove
        val safeInstall = install
        val swap = if (manager == "apk") {
            "apk update >>$MESH_DIR/swap.log 2>&1; apk add '$safeInstall' '!$safeRemove' >>$MESH_DIR/swap.log 2>&1"
        } else {
            "cd /tmp && opkg update >>$MESH_DIR/swap.log 2>&1 && opkg download '$safeInstall' >>$MESH_DIR/swap.log 2>&1 && " +
                "opkg remove '$safeRemove' >>$MESH_DIR/swap.log 2>&1 && " +
                "(opkg install /tmp/${safeInstall}_*.ipk >>$MESH_DIR/swap.log 2>&1 || " +
                "opkg install '$safeRemove' >>$MESH_DIR/swap.log 2>&1); rm -f /tmp/${safeInstall}_*.ipk"
        }
        val run = "$swap; [ -x /etc/init.d/wpad ] && /etc/init.d/wpad restart; wifi down; sleep 2; wifi up; sleep 3; " +
            "if wpa_supplicant -vmesh >/dev/null 2>&1; then echo ok > $MESH_DIR/swap; else echo failed > $MESH_DIR/swap; fi"
        val prefix = "mkdir -p $MESH_DIR && rm -f $MESH_DIR/swap && "
        return if (detached) "$prefix($run) >/dev/null 2>&1 & echo scheduled"
        else "$prefix($run) >/dev/null 2>&1; cat $MESH_DIR/swap"
    }

    /** What the swap wrote, or `pending` while it is still running. */
    const val SWAP_STATE = "cat $MESH_DIR/swap 2>/dev/null || echo pending; tail -n 3 $MESH_DIR/swap.log 2>/dev/null"

    /**
     * The node batch under a rollback. Like [wanApply], but the reload is detached and the reply
     * comes back before the address moves; the restorer reloads everything it puts back —
     * network, wireless, dnsmasq's pool and the hostname — since a node's batch touches all of
     * them. Nothing here disables a service; that waits for [NODE_CONFIRM] so a rollback has
     * nothing to switch back on.
     */
    fun nodeApply(operations: List<String>, packages: List<String>, seconds: Int): String = buildString {
        val pkgs = packages.ifEmpty { listOf("network") }
        // The copies are taken in the foreground, before anything is committed: a snapshot
        // racing the commit it protects against is no snapshot. A failed copy ends the script
        // with nothing written.
        append("mkdir -p $MESH_DIR && ")
        pkgs.forEach { append("cp /etc/config/$it $MESH_DIR/$it && ") }
        append("rm -f $MESH_DIR/confirm $MESH_DIR/last || exit 1\n")
        append("(sleep $seconds; [ -f $MESH_DIR/confirm ] && exit 0; ")
        pkgs.forEach { append("cp $MESH_DIR/$it /etc/config/$it; ") }
        append("/etc/init.d/network reload; wifi reload; ")
        append("[ -x /etc/init.d/dnsmasq ] && /etc/init.d/dnsmasq restart; $ODHCPD_RELOAD; ")
        append("/etc/init.d/system reload; ")
        append("echo rolled-back > $MESH_DIR/last) ")
        append(">/dev/null 2>&1 &\n")
        append("uci batch <<'WRTPULSE_EOF'\n")
        operations.forEach { append(it).append('\n') }
        append("WRTPULSE_EOF\n")
        append(pkgs.joinToString(" && ") { "uci commit $it" })
        // The reply cannot come back over a link this reload is about to re-address.
        append(" && (sleep 1; /etc/init.d/network reload; wifi reload; /etc/init.d/system reload) >/dev/null 2>&1 & echo scheduled")
    }

    /** Disarms the node's rollback. Its own tiny command, so a slow service stop cannot cut it off. */
    const val NODE_CONFIRM = "mkdir -p $MESH_DIR && touch $MESH_DIR/confirm && echo confirmed"

    /** Whether the node put its old config back while the app was finding it. */
    const val NODE_ROLLBACK_STATE =
        "cat $MESH_DIR/last 2>/dev/null; [ -f $MESH_DIR/confirm ] && echo confirmed || echo pending"

    /**
     * Arms a node to follow its primary into a new subnet. [operations] ([MeshOps.followOps])
     * are only stored; a detached watcher applies them when the primary goes — when [gone],
     * the gateway the node points at now, stops answering three pings in a row — or, with no
     * [gone] (the primary's address is not changing), when [FOLLOW_GO] says the primary has
     * applied. Either way the node has to see [arrive], the primary's new address, within
     * about three minutes of switching or it puts its old `network` back: a node that guessed
     * wrong is then where it was, not somewhere nobody is.
     *
     * It is armed before the primary moves, because afterwards the app can no longer reach
     * it: the node sits on the old subnet, the phone ends up on the new one. Nothing is
     * committed until the trigger, so a primary that never moves — a failed batch, a phone
     * that died — leaves the node untouched; the watcher gives up after about five minutes.
     * [id] tells this arming from an older one: re-arming or [FOLLOW_CANCEL] makes a watcher
     * that is still waiting stand down. One that has already switched sees its check through.
     */
    fun nodeFollow(operations: List<String>, gone: String?, arrive: String, id: String): String {
        require(IpMath.valid(arrive) && (gone == null || IpMath.valid(gone))) { "address" }
        require(id.all { it.isLetterOrDigit() }) { "id" }
        val d = MESH_DIR
        val script = """
            D=$d; ID=$id; GONE=${gone.orEmpty()}; NEW=$arrive
            mine() { [ "${'$'}(cat ${'$'}D/follow.id 2>/dev/null)" = "${'$'}ID" ]; }
            miss=0; n=0
            while :; do
              mine || exit 0
              [ -f ${'$'}D/follow.go ] && break
              if [ -n "${'$'}GONE" ]; then
                if ping -c1 -W1 "${'$'}GONE" >/dev/null 2>&1; then miss=0; else miss=${'$'}((miss+1)); fi
                [ ${'$'}miss -ge 3 ] && break
              fi
              n=${'$'}((n+1)); [ ${'$'}n -ge 300 ] && { rm -f ${'$'}D/follow.id; echo expired > ${'$'}D/follow; exit 0; }
              sleep 1
            done
            cp /etc/config/network ${'$'}D/follow.network || exit 1
            logger -t wrtpulse "primary moved; following it to ${'$'}NEW"
            uci batch < ${'$'}D/follow.batch && uci commit network && /etc/init.d/network reload
            n=0
            while [ ${'$'}n -lt 90 ]; do
              if ping -c1 -W1 "${'$'}NEW" >/dev/null 2>&1 || ip neigh show "${'$'}NEW" 2>/dev/null | grep -q REACHABLE; then
                echo moved > ${'$'}D/follow; rm -f ${'$'}D/follow.id ${'$'}D/follow.go; exit 0
              fi
              n=${'$'}((n+1)); sleep 1
            done
            logger -t wrtpulse "${'$'}NEW never answered; putting the old LAN back"
            cp ${'$'}D/follow.network /etc/config/network; /etc/init.d/network reload
            echo restored > ${'$'}D/follow; rm -f ${'$'}D/follow.id ${'$'}D/follow.go
        """.trimIndent()
        return buildString {
            // Unlinked, not overwritten: a watcher from an earlier arming may still be reading
            // its script, and a shell reads a script as it goes.
            append("mkdir -p $d && rm -f $d/follow $d/follow.go $d/follow.batch $d/follow.sh && cat > $d/follow.batch <<'WRTPULSE_EOF'\n")
            operations.forEach { append(it).append('\n') }
            append("WRTPULSE_EOF\n")
            append("cat > $d/follow.sh <<'$FILE_EOF'\n").append(script).append("\n$FILE_EOF\n")
            // Detached from this session: the phone that armed it is about to lose the link.
            append("echo $id > $d/follow.id && ")
            append("{ if command -v setsid >/dev/null 2>&1; then setsid sh $d/follow.sh; else sh $d/follow.sh; fi; } ")
            append("</dev/null >/dev/null 2>&1 & echo armed")
        }
    }

    /** Tells an armed node the primary has applied — the trigger when its address is not changing. */
    const val FOLLOW_GO = "[ -f $MESH_DIR/follow.id ] && touch $MESH_DIR/follow.go && echo go"

    /** Stands an armed node down: its watcher exits at its next look, having changed nothing. */
    const val FOLLOW_CANCEL = "rm -f $MESH_DIR/follow.id $MESH_DIR/follow.go $MESH_DIR/follow.batch; echo cancelled"

    /**
     * What a node stops doing: the primary serves addresses, names and the firewall for the
     * whole LAN, and a second dnsmasq on the same wire hands out a second set of answers.
     */
    /**
     * A wireless node's safety net, run by cron every minute: when its mesh point has no peer,
     * it scans for the primary's mesh id and moves its radio to whatever channel the primary
     * is on now. A channel change on the primary — from this app, LuCI or a DFS radar event —
     * otherwise strands the node on the old channel with no way to reach it and tell it.
     */
    const val MESH_WATCH_PATH = "/usr/bin/wrtpulse-meshwatch"
    val MESH_WATCH_INSTALL: String = buildString {
        append("cat > $MESH_WATCH_PATH <<'WRTPULSE_EOF'\n")
        append(
            """
            #!/bin/sh
            # WrtPulse: keep this node's mesh point on the primary's channel.
            IF=${'$'}(iw dev 2>/dev/null | awk '/Interface/{i=${'$'}2} /type mesh/{print i}' | head -1)
            [ -n "${'$'}IF" ] || exit 0
            iw dev "${'$'}IF" station dump 2>/dev/null | grep -q 'mesh plink:.*ESTAB' && exit 0
            MID=${'$'}(uci -q get wireless.wrtpulse_mesh.mesh_id); RADIO=${'$'}(uci -q get wireless.wrtpulse_mesh.device)
            [ -n "${'$'}MID" ] && [ -n "${'$'}RADIO" ] || exit 0
            CUR=${'$'}(uci -q get wireless.${'$'}RADIO.channel)
            F=${'$'}(iw dev "${'$'}IF" scan 2>/dev/null | awk -v id="${'$'}MID" '/^BSS/{f=""} /freq:/{f=${'$'}2} /MESH ID: /{ if (substr(${'$'}0, index(${'$'}0, "MESH ID: ")+9)==id) print f }' | head -1)
            [ -n "${'$'}F" ] || exit 0
            F=${'$'}{F%.*}
            if [ "${'$'}F" -ge 5000 ]; then CH=${'$'}(( (F-5000)/5 )); else CH=${'$'}(( (F-2407)/5 )); fi
            [ "${'$'}CH" = "${'$'}CUR" ] && exit 0
            logger -t wrtpulse "mesh peer lost; primary found on channel ${'$'}CH, moving from ${'$'}CUR"
            uci set wireless.${'$'}RADIO.channel="${'$'}CH"; uci commit wireless; wifi reload
            """.trimIndent()
        )
        append("\nWRTPULSE_EOF\n")
        append("chmod +x $MESH_WATCH_PATH; ")
        append("grep -q wrtpulse-meshwatch /etc/crontabs/root 2>/dev/null || ")
        append("echo '* * * * * $MESH_WATCH_PATH' >> /etc/crontabs/root; ")
        append("/etc/init.d/cron enable >/dev/null 2>&1; /etc/init.d/cron restart >/dev/null 2>&1; echo watch")
    }

    /** Takes the watchdog and its cron line off a node that leaves the mesh or goes wired. */
    const val MESH_WATCH_REMOVE =
        "rm -f $MESH_WATCH_PATH; [ -f /etc/crontabs/root ] && sed -i '/wrtpulse-meshwatch/d' /etc/crontabs/root; " +
        "/etc/init.d/cron restart >/dev/null 2>&1; echo unwatched"

    // ---- System › Schedules: root's crontab (#23) ----

    /**
     * Root's crontab as it is, whether cron is there, enabled and running, the router's clock
     * and zone, and the wireless sections a job can switch: type, ssid, mode, band, device and
     * disabled only, so no key leaves the router. The `echo` after `cat` keeps the next marker
     * on its own line when the file has no final newline.
     */
    val CRON_STATE: String = listOf(
        "echo $SECTION crontab" to "cat ${Cron.CRONTAB} 2>/dev/null; echo",
        "echo $SECTION cron" to "[ -f ${Cron.CRONTAB} ] && echo file; [ -x ${Cron.INIT} ] && echo present; " +
            "${Cron.INIT} enabled 2>/dev/null && echo enabled; pidof crond >/dev/null && echo running; true",
        "echo $SECTION date" to "date +%Y-%m-%dT%H:%M:%S",
        "echo $SECTION zone" to "uci -q get system.@system[0].zonename",
        "echo $SECTION wireless" to
            "uci -q show wireless | grep -E '^wireless\\.[A-Za-z0-9_]+(=|\\.(ssid|disabled|mode|band|device)=)'; true",
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /** `/etc/init.d/cron enable; /etc/init.d/cron restart`: an append is not something crond notices by itself (see [Cron]). */
    fun cronRestart(init: String = Cron.INIT): String = "$init enable; $init restart"

    /**
     * Appends [lines] to the crontab, ending the file's last line first when it has no newline,
     * then restarts cron. Every other line stays where it is, as it is. Refuses (exit 3) when an
     * id is in the file already, which means the read the lines were made from is stale.
     * [path] and [init] are for the tests, which run this in sh against a temp file.
     */
    fun cronAdd(lines: List<String>, path: String = Cron.CRONTAB, init: String = Cron.INIT): String {
        require(lines.isNotEmpty())
        val ids = lines.map { l ->
            val tag = Cron.parseLine(l).tag
            require(tag != null && l.endsWith(" ${Cron.TAG}$tag") && '\n' !in l && '\'' !in l) { "not a line the app writes" }
            tag
        }
        val f = escapeValue(path)
        return buildString {
            append("f='$f'; mkdir -p \"\${f%/*}\" && touch \"\$f\" || exit 1; ")
            ids.forEach { id -> append("grep -q '[[:space:]]${Cron.TAG}$id[[:space:]]*\$' \"\$f\" && { echo 'wrtpulse:$id is in the crontab already' >&2; exit 3; }; ") }
            append("[ -s \"\$f\" ] && [ -n \"\$(tail -c 1 \"\$f\")\" ] && echo >> \"\$f\"; ")
            append("printf '%s\\n' ")
            append(lines.joinToString(" ") { "'${escapeValue(it)}'" })
            append(" >> \"\$f\" || exit 1; ")
            append(cronRestart(init))
        }
    }

    /**
     * Switches the job's lines off (a leading `#`, which crond skips) or back on. Only lines
     * ending in their exact tag are touched; sed -i keeps the rest of the file as it is. The
     * patterns take what [Cron.parseLine] takes: indent, any blank before the tag, and trailing
     * blanks or a CR after it (switching off drops those).
     */
    fun cronSetEnabled(ids: List<String>, on: Boolean, path: String = Cron.CRONTAB, init: String = Cron.INIT): String {
        require(ids.isNotEmpty() && ids.all { Cron.validId(it) }) { "not an id" }
        val exprs = ids.joinToString(" ") { id ->
            if (on) "-e 's/^[[:space:]]*#[[:space:]]*\\(.*[[:space:]]${Cron.TAG}$id\\)[[:space:]]*\$/\\1/'"
            else "-e 's/^[[:space:]]*\\([^#[:space:]].*[[:space:]]${Cron.TAG}$id\\)[[:space:]]*\$/#\\1/'"
        }
        return "sed -i $exprs '${escapeValue(path)}' || exit 1; " + cronRestart(init)
    }

    /** Deletes the job's lines, by their exact tag (trailing blanks or a CR allowed, as the parser allows), and nothing else. */
    fun cronDelete(ids: List<String>, path: String = Cron.CRONTAB, init: String = Cron.INIT): String {
        require(ids.isNotEmpty() && ids.all { Cron.validId(it) }) { "not an id" }
        val exprs = ids.joinToString(" ") { id -> "-e '/[[:space:]]${Cron.TAG}$id[[:space:]]*\$/d'" }
        return "sed -i $exprs '${escapeValue(path)}' || exit 1; " + cronRestart(init)
    }

    /**
     * The router's own SSH host keys as public lines — what the app pins for a router it has
     * only ever reached through the primary, so its first direct contact is not a first contact.
     */
    const val HOST_KEY_LINES =
        "for f in /etc/dropbear/dropbear_ed25519_host_key /etc/dropbear/dropbear_rsa_host_key /etc/dropbear/dropbear_ecdsa_host_key; do " +
        "[ -f \$f ] && dropbearkey -y -f \$f 2>/dev/null | grep -E '^(ssh|ecdsa)-'; done; :"

    // ── The setup port on a primary ─────────────────────────────────────────
    const val SETUP_DIR = "/tmp/wrtpulse-setup"

    /** Terminator for a heredoc that carries another heredoc inside it. */
    const val FILE_EOF = "WRTPULSE_FILE_EOF"

    /**
     * Applies the isolation and, in the same breath, arms its undoing: a detached timer puts
     * the socket back in the LAN by itself if the app never does — a phone that died mid-setup
     * must not leave a LAN socket dead. [release] is the batch that undoes it, kept on the
     * router so the timer needs nothing from the phone.
     */
    fun setupApply(isolate: List<String>, release: List<String>, linkCheck: String, seconds: Int = 1200): String = buildString {
        // The stored script carries a `uci batch` heredoc of its own, so the wrapper's
        // terminator has to differ from the batch's, or the wrapper ends where the batch does
        // and the rest of the script runs on the spot.
        append("mkdir -p $SETUP_DIR && cat > $SETUP_DIR/release.sh <<'$FILE_EOF'\n")
        append(uciBatch(release, MeshOps.SETUP_PACKAGES, "/etc/init.d/network reload >/dev/null 2>&1; $FIREWALL_RELOAD >/dev/null 2>&1; echo released"))
        append("\nrm -f $SETUP_DIR/release.sh $SETUP_DIR/timer.pid $SETUP_DIR/link.sh\n$FILE_EOF\n")
        // Whether the held socket still has a cable in it. A router left cabled there must
        // never be handed to the LAN by a timer: its DHCP server would be too.
        append("cat > $SETUP_DIR/link.sh <<'$FILE_EOF'\n").append(linkCheck).append("\n$FILE_EOF\n")
        append("[ -f $SETUP_DIR/timer.pid ] && kill \$(cat $SETUP_DIR/timer.pid) 2>/dev/null; ")
        append("(sleep $seconds; while [ -f $SETUP_DIR/release.sh ]; do ")
        append("if [ \"\$(sh $SETUP_DIR/link.sh)\" = \"up\" ]; then sleep 300; else sh $SETUP_DIR/release.sh; fi; done) ")
        append(">/dev/null 2>&1 & echo \$! > $SETUP_DIR/timer.pid; ")
        append(uciBatch(isolate, MeshOps.SETUP_PACKAGES, "/etc/init.d/network reload >/dev/null 2>&1; $FIREWALL_RELOAD >/dev/null 2>&1; echo isolated"))
    }

    /** `up` or `down` for one socket: a netdev's carrier, or a chip port's link. */
    fun socketLinkCheck(port: String): String =
        if (port.startsWith("sw:")) {
            val n = port.removePrefix("sw:")
            "swconfig dev \$(swconfig list | sed -n 's/^Found:*[[:space:]]*\\([^ ]*\\).*/\\1/p' | head -1) port $n get link 2>/dev/null | grep -q 'link:up' && echo up || echo down"
        } else {
            "[ \"\$(cat /sys/class/net/$port/carrier 2>/dev/null)\" = 1 ] && echo up || echo down"
        }

    /**
     * Runs the stored undo now and cancels the timer — unless a cable is still in the held
     * socket, in which case it says so and holds on. Safe when nothing is held.
     */
    const val SETUP_RELEASE =
        "if [ ! -f $SETUP_DIR/release.sh ]; then echo nothing-held; " +
        "elif [ -f $SETUP_DIR/link.sh ] && [ \"\$(sh $SETUP_DIR/link.sh)\" = \"up\" ]; then echo still-cabled; " +
        "else [ -f $SETUP_DIR/timer.pid ] && kill \$(cat $SETUP_DIR/timer.pid) 2>/dev/null; sh $SETUP_DIR/release.sh; fi"

    /** The release a finished join runs: the node is on the LAN now, the cable is meant to stay. */
    const val SETUP_RELEASE_KEEP_CABLE =
        "[ -f $SETUP_DIR/timer.pid ] && kill \$(cat $SETUP_DIR/timer.pid) 2>/dev/null; " +
        "if [ -f $SETUP_DIR/release.sh ]; then sh $SETUP_DIR/release.sh; else echo nothing-held; fi"

    /**
     * Who answers on the setup bridge: the all-hosts ping makes every neighbour speak, and the
     * neighbour table then lists their link-local addresses. One entry is the new router.
     */
    const val SETUP_DISCOVER =
        "ping -6 -c2 -W1 -I ${MeshOps.SETUP_BRIDGE} ff02::1 >/dev/null 2>&1; " +
        "ip -6 neigh show dev ${MeshOps.SETUP_BRIDGE} 2>/dev/null | awk '/^fe80/ && !/FAILED/ {print \$1}'"

    /** The link state the cable watch polls: netdevs on DSA, chip ports on swconfig. */
    val SETUP_LINKS: String = listOf(
        "echo $SECTION links" to NETDEVS,
        "echo $SECTION swconfig" to SWCONFIG,
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    // ── The pre-mesh snapshot kept on the node itself ─────────────────────
    /**
     * Where a node keeps the config it had before it joined. On its own flash, so any phone —
     * or this app freshly installed — can put it back; the copy on the phone is a second one.
     * Not in the archive's own file list, so a restore does not carry it forward.
     */
    const val NODE_SNAPSHOT = "/etc/wrtpulse/pre-mesh.tar.gz"

    /** Taken before the batch, while the config is still the router's own. */
    const val NODE_KEEP_SNAPSHOT =
        "mkdir -p /etc/wrtpulse && rm -f $NODE_SNAPSHOT && sysupgrade -b $NODE_SNAPSHOT >/dev/null 2>&1 && wc -c < $NODE_SNAPSHOT"

    /** Whether the node holds one, and the LAN address inside it — what Leave would bring back. */
    const val NODE_SNAPSHOT_STATE =
        "if [ -f $NODE_SNAPSHOT ]; then echo present; " +
        "tar -xzOf $NODE_SNAPSHOT etc/config/network 2>/dev/null | sed -n \"s/.*option ipaddr '\\(.*\\)'/\\1/p\" | head -1; " +
        "tar -xzOf $NODE_SNAPSHOT etc/config/system 2>/dev/null | sed -n \"s/.*option hostname '\\(.*\\)'/\\1/p\" | head -1; " +
        "else echo absent; fi"

    /**
     * Puts the snapshot back and reboots, the way the backup screen restores: `sysupgrade -r`
     * unpacks over /, the file is removed so the restored router does not carry it, and the
     * reboot is detached because the reply cannot outlive it.
     */
    const val NODE_RESTORE_SNAPSHOT =
        "[ -f $NODE_SNAPSHOT ] || { echo absent; exit 0; }; " +
        "if sysupgrade -r $NODE_SNAPSHOT >/dev/null 2>&1; then rm -f $NODE_SNAPSHOT; " +
        "(sleep 1; reboot) >/dev/null 2>&1 & echo restored; else echo failed; fi"

    const val NODE_SERVICES_OFF =
        "for s in firewall dnsmasq odhcpd; do [ -x /etc/init.d/\$s ] && " +
        "{ /etc/init.d/\$s disable; /etc/init.d/\$s stop; } >/dev/null 2>&1; done; " +
        "/etc/init.d/system reload >/dev/null 2>&1; echo done"

    // ── LEDs ──────────────────────────────────────────────────────────────────
    // The router says what LEDs it has and what each can do; the app never assumes a board.

    /** A sysfs LED name: `red:wlan2g`, `tp-link:green:power`, `ath10k-phy0`. No path characters. */
    fun safeLedName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 64 && name.first().isLetterOrDigit() &&
            name.all { it.isLetterOrDigit() || it in ":_.-" }

    /** One tab-separated line per LED: name, max, brightness, trigger list, multi_index, multi_intensity. */
    private const val SYSFS_LEDS =
        "for l in /sys/class/leds/*; do [ -e \"\$l/brightness\" ] || continue; " +
        "printf '%s\\t%s\\t%s\\t%s\\t%s\\t%s\\n' \"\${l##*/}\" \"\$(cat \"\$l/max_brightness\" 2>/dev/null)\" " +
        "\"\$(cat \"\$l/brightness\" 2>/dev/null)\" \"\$(cat \"\$l/trigger\" 2>/dev/null)\" " +
        "\"\$(cat \"\$l/multi_index\" 2>/dev/null)\" \"\$(cat \"\$l/multi_intensity\" 2>/dev/null)\"; done"

    /**
     * What the device tree wired each LED to do — the only record of a board default once a
     * uci section or the watch has overwritten the live state. A node is named by its `label`,
     * else by colour+function the way leds.sh composes it, else by its node name.
     */
    private const val DT_LEDS =
        "[ -d /proc/device-tree ] && { . /lib/functions/leds.sh 2>/dev/null; " +
        "rd() { [ -f \"\$1\" ] && tr -d '\\0' < \"\$1\"; }; " +
        "for d in /proc/device-tree/*leds*/*/; do [ -d \"\$d\" ] || continue; " +
        "n=\$(rd \"\$d/label\"); [ -n \"\$n\" ] || n=\$(get_dt_led_color_func \"\$d\" 2>/dev/null); " +
        "[ -n \"\$n\" ] || n=\$(basename \"\$d\"); " +
        "printf '%s\\t%s\\t%s\\n' \"\$n\" \"\$(rd \"\$d/linux,default-trigger\")\" \"\$(rd \"\$d/default-state\")\"; done; }; true"

    const val LEDWATCH_PATH = "/usr/bin/wrtpulse-ledwatch"
    const val LEDWATCH_INIT = "/etc/init.d/wrtpulse-ledwatch"
    const val LEDWATCH_STATE_FILE = "/var/run/wrtpulse-ledwatch.state"
    const val LEDWATCH_SERVICE = "wrtpulse-ledwatch"

    /**
     * Whether the watch is installed, enabled, running, what it last showed, and its header —
     * the header is the configuration, so the app reads its own writing back rather than
     * remembering it. Running is asked of procd, not pgrep: this very command line carries
     * the script's name and would match itself.
     */
    val LEDWATCH_STATE: String =
        "[ -x $LEDWATCH_PATH ] && echo installed; " +
        "[ -x $LEDWATCH_INIT ] && $LEDWATCH_INIT enabled 2>/dev/null && echo enabled; " +
        "ubus call service list '{\"name\":\"$LEDWATCH_SERVICE\"}' 2>/dev/null | grep -q '\"running\": *true' && echo running; " +
        "[ -f $LEDWATCH_STATE_FILE ] && echo \"current \$(cat $LEDWATCH_STATE_FILE)\"; " +
        "[ -f /etc/init.d/ledwatch ] && echo legacy; " +
        "sed -n '2,12p' $LEDWATCH_PATH 2>/dev/null | grep '^# '; true"

    /** Everything the LED screen needs, in one round trip. */
    val LEDS: String = listOf(
        "echo $SECTION leds" to SYSFS_LEDS,
        "echo $SECTION dt" to DT_LEDS,
        "echo $SECTION uci" to "uci -q show system",
        "echo $SECTION netdevs" to "ls /sys/class/net 2>/dev/null",
        "echo $SECTION watch" to LEDWATCH_STATE,
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /**
     * Applies LED sections, then any direct sysfs writes. `led reload` is a restart: it puts
     * every LED it had configured back to the state it saved first, then applies the config
     * again — which is exactly what makes deleting a section restore the board default.
     */
    fun ledApply(uci: List<String>, direct: List<String>): String {
        val tail = (direct + "echo applied").joinToString("; ")
        return if (uci.isEmpty()) tail
        else uciBatch(uci, "system", "/etc/init.d/led reload >/dev/null 2>&1; $tail")
    }

    /**
     * Installs (or rewrites) the watch and starts it. The uci sections of the LEDs it drives
     * are dropped first, or `led reload` would keep fighting it; the hand-installed `ledwatch`
     * this replaces is retired when present, along with its lines in sysupgrade.conf. Both new
     * files are added there so an upgrade keeps them. The two heredocs end differently on
     * purpose — see [setupApply].
     */
    fun ledwatchInstall(script: String, init: String, uciDeletes: List<String>): String = buildString {
        append("cat > $LEDWATCH_PATH <<'WRTPULSE_EOF'\n").append(script).append("\nWRTPULSE_EOF\n")
        append("cat > $LEDWATCH_INIT <<'WRTPULSE_INIT_EOF'\n").append(init).append("\nWRTPULSE_INIT_EOF\n")
        append("chmod 755 $LEDWATCH_PATH $LEDWATCH_INIT; ")
        append("if [ -f /etc/init.d/ledwatch ]; then /etc/init.d/ledwatch stop >/dev/null 2>&1; ")
        append("/etc/init.d/ledwatch disable >/dev/null 2>&1; rm -f /etc/init.d/ledwatch /usr/bin/ledwatch.sh; ")
        append("sed -i '/^\\/usr\\/bin\\/ledwatch\\.sh$/d;/^\\/etc\\/init\\.d\\/ledwatch$/d' $SYSUPGRADE_CONF 2>/dev/null; fi; ")
        append("for p in $LEDWATCH_PATH $LEDWATCH_INIT; do grep -qx \"\$p\" $SYSUPGRADE_CONF 2>/dev/null || echo \"\$p\" >> $SYSUPGRADE_CONF; done; ")
        if (uciDeletes.isNotEmpty()) {
            append("uci batch <<'WRTPULSE_UCI_EOF'\n")
            uciDeletes.forEach { append(it).append('\n') }
            append("WRTPULSE_UCI_EOF\nuci commit system; ")
        }
        append("$LEDWATCH_INIT enable >/dev/null 2>&1; $LEDWATCH_INIT restart >/dev/null 2>&1; sleep 1; echo installed")
    }

    /** Stops and removes the watch, then hands its LEDs back with the given direct writes. */
    fun ledwatchRemove(restore: List<String>): String =
        "$LEDWATCH_INIT stop >/dev/null 2>&1; $LEDWATCH_INIT disable >/dev/null 2>&1; " +
        "rm -f $LEDWATCH_PATH $LEDWATCH_INIT $LEDWATCH_STATE_FILE; " +
        "sed -i '/wrtpulse-ledwatch/d' $SYSUPGRADE_CONF 2>/dev/null; " +
        (restore + "/etc/init.d/led restart >/dev/null 2>&1" + "echo removed").joinToString("; ")

    // -----------------------------------------------------------------------
    // Diagnostics — System › Diagnostics
    // -----------------------------------------------------------------------

    /**
     * What the screen reads when it opens: which of the programs the chips can run exist
     * (busybox's five applets, and iputils' tracepath), which ping `ping` is, whether IPv6
     * routes anywhere (ping6 and traceroute6 are only offered when it does), and the interfaces
     * a run can be sent out of. iputils' ping answers `-V` with its name; busybox's refuses the
     * option, and says so on stderr.
     */
    val DIAG_PROBE = listOf(
        "echo $SECTION tools" to
            "for t in ${DiagProgram.entries.map { it.binary }.distinct().joinToString(" ")}; do command -v \$t >/dev/null 2>&1 && echo \$t; done",
        "echo $SECTION ping" to "ping -V 2>/dev/null | head -n 1",
        "echo $SECTION v6" to "ip -6 route show default 2>/dev/null | head -n 3",
        "echo $SECTION dump" to "ubus call network.interface dump 2>/dev/null || echo '{}'",
    ).joinToString("; ") { (marker, cmd) -> "$marker; $cmd" }

    /**
     * Five echo requests, as LuCI sends; then busybox waits at most 10 s for the last reply.
     * iputils' ping waits twice the slowest reply so far, at least a second, or 10 s if none came.
     */
    const val DIAG_PING_COUNT = 5

    /**
     * traceroute's bound: [DIAG_TRACE_HOPS] hops (its own default; openwrt.org was 20 away from the
     * test router's home line), one probe each, [DIAG_TRACE_WAIT] s per probe — at worst a minute.
     * Numeric (`-n`), because a reverse lookup per hop is up to another five seconds each when
     * DNS is the thing that is broken.
     *
     * tracepath, where it stands in for traceroute6, takes the same hop limit and `-n`, but its
     * wait is its own: a second a probe, up to three a hop, so about 90 s for 30 silent hops.
     */
    const val DIAG_TRACE_HOPS = 30
    const val DIAG_TRACE_WAIT = 2

    /**
     * The tool's own command line: what the screen shows, and what [diagRun] runs verbatim.
     * [target] must already have passed [DiagTarget.check]; it is quoted all the same, and its
     * kind decides the family option (see [DiagProgram.familyFor]). [device] null or blank leaves
     * the route to the routing table, and so does a [program] with no interface option.
     */
    fun diagCommand(program: DiagProgram, target: String, device: String?): String {
        val check = DiagTarget.check(target)
        require(check is TargetCheck.Ok) { "not a diagnostics target: $target" }
        val dev = device?.takeIf { it.isNotBlank() && program.interfaceFlag != null }
        require(dev == null || DiagTarget.validDevice(dev)) { "not an interface name: $dev" }
        return buildString {
            append(program.binary)
            program.familyFor(check.kind)?.let { append(" $it") }
            if (program.options.isNotEmpty()) append(" ${program.options}")
            if (dev != null) append(" ${program.interfaceFlag} '${escapeValue(dev)}'")
            append(" '${escapeValue(target)}'")
        }
    }

    /**
     * Runs a [diagCommand] so that Stop can end it on the router. Cancelling the read is not
     * enough: it sits blocked until the tool prints its next line — for a silent target that can
     * be its last — and closing an SSH channel is no signal to the command behind it.
     *
     * The shell prints its PID, then `exec`s the tool in its own place — same PID, so the number
     * printed is the tool's. stderr joins stdout because "bad address" and "Network unreachable"
     * are the answers people run these for.
     */
    fun diagRun(command: String): String = "echo '$SECTION pid' \$\$; exec $command 2>&1"

    /**
     * Ends a [diagRun] on the router, then looks again and prints `gone` or `running`.
     *
     * SIGINT first, as Ctrl-C would: ping prints its summary on it (tracepath has no handler and
     * ends there, with the lines it held back). SIGKILL a second later if the process is still
     * there. Each step first checks that [pid] is still [program] — the binary that was exec'd,
     * `ping` for a `ping -6` — so a PID the kernel has since handed to something else is left
     * alone.
     */
    fun diagStop(pid: Int, program: DiagProgram): String {
        require(pid > 1) { "not a PID to signal: $pid" }
        return "p=$pid; ours() { [ \"\$(cat /proc/\$p/comm 2>/dev/null)\" = ${program.binary} ]; }; " +
            "ours && kill -INT \$p 2>/dev/null; sleep 1; " +
            "ours && kill -KILL \$p 2>/dev/null && sleep 1; " +
            "if ours; then echo running; else echo gone; fi"
    }

    // -----------------------------------------------------------------------
    // Time — System › Time
    // -----------------------------------------------------------------------

    /**
     * The firewall's sections that matter to the clock, as `uci show` lines: each rule, redirect
     * and nat section's type line, and the `name`, `src_mac` and time options of any section. The
     * app's pauses come out of it as well as anyone's schedules ([FirewallTime.timedRules]).
     */
    const val FIREWALL_TIMES =
        "uci -q show firewall | grep -E '^firewall\\.[^.=]+=(rule|redirect|nat)\$|" +
            "^firewall\\.[^.=]+\\.(name|src_mac|start_date|stop_date|start_time|stop_time|weekdays|monthdays)=' || true"

    /**
     * When the firewall last loaded: fw4 deletes and rewrites its state file on every start and
     * reload. Read with busybox's `date -r`, as [FEED_AGE] reads a file's age: `stat` is not in
     * every stock busybox (coreutils-stat ships it).
     */
    const val FW4_STAMP = "date -r /var/run/fw4.state +%s 2>/dev/null || true"

    /**
     * Everything else System › Time shows, in one read, changing nothing: the zone as uci holds
     * it and as the C library reads it (/tmp/TZ, or /tmp/localtime when a zoneinfo package had
     * the zone); NTP as uci, the init scripts and procd have it — which daemon is there (busybox's
     * ntpd under sysntpd while /usr/sbin/ntpd still links to busybox, ISC ntpd with the servers
     * its init script wrote out, chronyd or htpdate), plus a count of every ntpd process so a
     * second one is never started beside it; the firewall's sections that match on
     * time, the app's pauses among them, with their live ends from nft (listed only when there
     * is a pause to look for) and when the firewall last loaded.
     *
     * The clock itself is [ROUTER_DATE], run on its own just before this: it is held against the
     * round trip it took, and one short command's round trip is a far tighter bound than this
     * whole read's.
     */
    val TIME_STATE: String = sectioned(
        listOf("zone" to ZONE_GET) + listOf(
            "system" to "uci -q show system.@system[0] || true",
            "ntp" to "uci -q show system.ntp || true",
            "tz" to "cat /tmp/TZ 2>/dev/null || true",
            "localtime" to "readlink /tmp/localtime 2>/dev/null || true",
            "ntpinit" to "for s in ${(NtpDaemon.entries.map { it.service } + NtpState.OTHER_DAEMONS).joinToString(" ")}; do " +
                "[ -x /etc/init.d/\$s ] && { echo \"\$s\"; /etc/init.d/\$s enabled && echo \"\$s enabled\"; }; done; true",
            "ntplink" to "readlink ${NtpDaemon.BUSYBOX.binary} 2>/dev/null || true",
            "ntpbin" to "[ -x ${NtpDaemon.ISC.binary} ] && echo ${NtpDaemon.ISC.binary}; true",
            "ntpd" to "ubus call service list '{\"name\":\"sysntpd\"}' 2>/dev/null || true",
            "iscntpd" to "ubus call service list '{\"name\":\"ntpd\"}' 2>/dev/null || true",
            "ntpconf" to "grep '^server ' $ISC_NTPD_CONF 2>/dev/null || true",
            "ntppids" to "pidof ntpd 2>/dev/null || true",
            "timed" to "for p in ${NtpState.OTHER_DAEMONS.joinToString(" ")}; do pidof \$p >/dev/null && echo \"\$p\"; done; true",
            "firewall" to FIREWALL_TIMES,
            "fwlive" to "uci -q show firewall | grep -q '^firewall\\.${PAUSE_PREFIX}' && " +
                "nft list table inet fw4 2>/dev/null | grep -F 'wrtpulse-pause-'; true",
            "fwstamp" to FW4_STAMP,
        )
    )

    /**
     * The zone's dry run: the router's own clock read through [posix], with nothing changed.
     * It is musl on the router that parses the string, so this is what `date` will print once
     * the zone is live — or, for a string it cannot read, the UTC it falls back to.
     */
    fun zoneDryRun(posix: String): String = "TZ='${escapeValue(posix)}' $ROUTER_DATE"

    /** What the zone write runs after its commit: it writes /tmp/TZ, or links /tmp/localtime and removes it. */
    const val SYSTEM_RELOAD = "/etc/init.d/system reload"

    /** Where ISC ntpd's init script writes the servers out for it, as `server <host> iburst` lines. */
    const val ISC_NTPD_CONF = "/var/etc/ntpd.conf"

    /**
     * Makes an NTP change live for [daemon]: a bare `uci commit` fires no procd trigger.
     *
     * sysntpd takes `reload`. procd restarts busybox's ntpd only if its command line changed —
     * the servers are on it — and stops it when `system.ntp.enabled` is 0: sysntpd then opens no
     * instance, and procd drops the one it had.
     *
     * ISC ntpd takes `restart`. Its init script writes the servers to [ISC_NTPD_CONF], and its
     * command line never changes, so procd would leave a reloaded ntpd on the servers it started
     * with; the package's own hotplug restarts it when the wan comes up for the same reason. A
     * restart stops it and starts it on the new file, or not at all when NTP is off or no server
     * is set.
     */
    fun ntpApply(daemon: NtpDaemon): String = when (daemon) {
        NtpDaemon.BUSYBOX -> "${daemon.script} reload"
        NtpDaemon.ISC -> ntpRestart(daemon)
    }

    /** Adds [daemon]'s init script to boot again, as LuCI does for sysntpd whenever NTP is switched on. */
    fun ntpEnable(daemon: NtpDaemon): String = "${daemon.script} enable"

    /**
     * Stops busybox's sysntpd and takes it out of boot, where ISC ntpd is the daemon: its
     * package removes busybox's /usr/sbin/ntpd link but leaves sysntpd running and in boot,
     * and a busybox upgrade puts the link back and starts it. Then one ntpd sets the clock.
     */
    val SYSNTPD_OFF: List<String> = listOf("stop", "disable").map { "${NtpDaemon.BUSYBOX.script} $it" }

    /**
     * The feeds' ISC ntpd: what the NTP card offers when nothing on the router keeps its time —
     * busybox built without ntpd, and no other time daemon. It reads `system.ntp` as sysntpd
     * does, so the card's settings carry over to it.
     */
    const val NTPD_PACKAGE = "ntpd"

    /** The install-consent plan for [NTPD_PACKAGE]: what it pulls in, its size, the space left. */
    val NTPD_PLAN: String = installPlan(NTPD_PACKAGE)

    /**
     * Installs [NTPD_PACKAGE] the way the Packages screen does. The package enables and starts
     * /etc/init.d/ntpd itself (base-files' default_postinst, under apk and opkg alike), and so
     * does [installPackage]; the re-read after says whether ntpd runs.
     */
    val NTPD_INSTALL: String = installPackage(NTPD_PACKAGE)

    /**
     * True in the shell when [zone] is what the C library reads now, as `/etc/init.d/system
     * reload` leaves it when it took: /tmp/TZ holds the zone's string, or, with no /tmp/TZ,
     * /tmp/localtime links the zone's zoneinfo file. [ZoneSettings.follows] reads a re-read the
     * same way.
     */
    fun zoneLive(zone: TzZone): String =
        "[ \"\$(cat /tmp/TZ 2>/dev/null)\" = '${escapeValue(zone.posix)}' ] || " +
            "{ [ ! -s /tmp/TZ ] && [ \"\$(readlink /tmp/localtime 2>/dev/null)\" = '${escapeValue(ZoneSettings.zoneinfoPath(zone.name))}' ]; }"

    /**
     * System › Time's batch, committed and made live. A bare `uci commit` fires no procd trigger
     * (those run on `reload_config`), so the reload each change needs is run here: [SYSTEM_RELOAD]
     * for a [zone]; for an NTP change, [SYSNTPD_OFF] when [stopSysntpd] and [ntp] is ISC ntpd,
     * [ntpEnable] when NTP comes on with its daemon off at boot, and [ntpApply]. [ntp] is the
     * daemon that reads the change; null when NTP is not changing, or when no daemon on the
     * router would read it (the settings wait in uci for one).
     *
     * The firewall follows the zone only once the zone has taken ([zoneLive]). Then the pauses'
     * ends the batch carried into the new zone are committed, and [FIREWALL_RELOAD] runs when
     * [firewall] says rules match on time, so nft turns their times into UTC in the new zone (it
     * reads /tmp/TZ as it loads). A zone reload that did not take leaves the clock in the old
     * zone, so the batch's firewall lines are reverted and nothing reloads: committed, the new
     * ends would be read in the old zone by the next load — this one included — and a retry
     * would carry them a second time.
     *
     * Apart from that test of the router's own state, only the commit gates the reloads. Each
     * runs whatever the one before it exited with — an init script's exit code says little — and
     * none of them is trusted: the re-read after decides. Their output is left in, because
     * "validation failed" is how they say no.
     */
    fun timeApply(
        operations: List<String>,
        zone: TzZone?,
        ntp: NtpDaemon?,
        enableAtBoot: Boolean,
        firewall: Boolean = false,
        stopSysntpd: Boolean = false,
    ): String {
        val writesFirewall = operations.any { it.startsWith("set firewall.") }
        val reloads = buildList {
            if (zone != null) {
                add(SYSTEM_RELOAD)
                if (firewall || writesFirewall) {
                    val follow = listOfNotNull("uci commit firewall".takeIf { writesFirewall }, FIREWALL_RELOAD.takeIf { firewall })
                    add(
                        "if ${zoneLive(zone)}; then ${follow.joinToString(" && ")};" +
                            (if (writesFirewall) " else uci revert firewall;" else "") + " fi"
                    )
                }
            }
            if (ntp != null) {
                // busybox's sysntpd goes first, so ISC's ntpd starts as the one that sets the clock.
                if (stopSysntpd && ntp == NtpDaemon.ISC) addAll(SYSNTPD_OFF)
                if (enableAtBoot) add(ntpEnable(ntp))
                add(ntpApply(ntp))
            }
        }
        val after = when (reloads.size) {
            0 -> "true"
            1 -> reloads.single()
            else -> reloads.joinToString("; ", prefix = "{ ", postfix = "; }")
        }
        // With no zone to wait for, firewall lines are committed with system's.
        val packages = listOf("system") + if (writesFirewall && zone == null) listOf("firewall") else emptyList()
        return uciBatch(operations, packages, after)
    }

    /**
     * Sync now while [daemon]'s ntpd runs; for sysntpd, what LuCI's "Sync with NTP-Server"
     * button does. A fresh busybox ntpd polls every second until it has three samples, then
     * steps the clock if it is more than a second out; ISC ntpd, started with `-g` and `iburst`
     * servers, sets it in about ten seconds once it hears them. One ntpd owns the clock
     * throughout; a one-shot beside it could step the clock while the daemon acts on samples it
     * took before the step.
     */
    fun ntpRestart(daemon: NtpDaemon): String = "${daemon.script} restart"

    /**
     * Sync now with sysntpd's ntpd not running (NTP off, or it died): one busybox ntpd that sets
     * the clock and quits. It gives up by itself — 10 s for a first reply, 50 more to finish — and
     * exits 0 whether it stepped the clock or found it within a second, so only a re-read says
     * which. Every peer must have passed [DiagTarget.check] — the screen gates the uci list the
     * same way it gates a typed one — and each is quoted all the same.
     *
     * These are busybox's flags, and to ISC ntpd `-p` names a pid file, so the line runs busybox's
     * ntpd by the path sysntpd runs it from, never a bare `ntpd`. ISC's package puts its own at
     * /sbin/ntpd and deletes that link, so once it is installed the line finds nothing to run,
     * even when it was chosen before the install. By that name `pidof ntpd` still counts it, so
     * no second one starts beside it.
     */
    fun ntpOnce(servers: List<String>): String {
        require(servers.isNotEmpty()) { "no NTP server to ask" }
        servers.forEach { require(DiagTarget.check(it) is TargetCheck.Ok) { "not an NTP server: $it" } }
        return "${NtpDaemon.BUSYBOX.binary} -n -q" + servers.joinToString("") { " -p '${escapeValue(it)}'" }
    }

    /** How long [ntpOnce] may take before the app stops waiting: ntpd's own 60 s, and margin. */
    const val NTP_ONCE_TIMEOUT_MS = 75_000L

    // -----------------------------------------------------------------------
    // WireGuard — Network › VPN · WireGuard
    // -----------------------------------------------------------------------

    /** What carries `wg`, and the kernel module and netifd handler an interface needs. */
    const val WG_PACKAGE = "wireguard-tools"

    /** What [WG_DUMP_FILTER] writes where a key was: it is set, and it stayed on the router. */
    const val WG_HIDDEN = "(hidden)"

    /**
     * Blanks both secrets in `wg show all dump` before the output leaves the router. An interface
     * line has 5 tab-separated fields and its private key in field 2; a peer line has 9 and its
     * preshared key in field 3. Each becomes [WG_HIDDEN], and `(none)` stays `(none)`. A line of
     * any other shape is dropped rather than passed on, so a format wg changes later can't carry
     * a key past the filter.
     */
    const val WG_DUMP_FILTER =
        "awk 'BEGIN{FS=OFS=\"\\t\"} " +
            "NF==5{if(\$2!=\"(none)\")\$2=\"$WG_HIDDEN\";print;next} " +
            "NF==9{if(\$3!=\"(none)\")\$3=\"$WG_HIDDEN\";print}'"

    /** Every WireGuard interface and peer wg is running, keys blanked: the command the page shows. */
    const val WG_DUMP = "wg show all dump 2>/dev/null | $WG_DUMP_FILTER"

    /**
     * The WireGuard part of uci network: every section's type line, and only the options the page
     * reads. An allow-list, not a filter on two names: `private_key` and `preshared_key` are not
     * on it, and neither is anything else that might hold a secret.
     */
    const val WG_UCI =
        "uci -q show network | grep -E '^network\\.[^.=]+=|" +
            "^network\\.[^.=]+\\.(proto|addresses|listen_port|description|public_key|allowed_ips|endpoint_host|endpoint_port|disabled|auto)=' || true"

    /**
     * The page's one read. The router's clock comes first, since every handshake age is measured
     * against it; then where `wg` is (missing means wireguard-tools isn't installed); the
     * address this SSH session comes from and the device the kernel answers it through, so the
     * page can tell whether stopping an interface would cut the app off; uci's interfaces and
     * peers; and the dump.
     *
     * The route is asked from the router's own end of the session, field 3 of `$SSH_CONNECTION`,
     * as the kernel routes the session's replies: a rule that picks a table by source applies
     * only when a source is given. `$SSH_CLIENT` has no such field (its third is a port), so
     * without `$SSH_CONNECTION` no source is passed. If the kernel won't answer for that source,
     * nothing is printed and the page compares subnets instead: an answer for a source the
     * session doesn't use is the one that can be wrong.
     */
    val WG_STATE: String = sectioned(
        listOf(
            "now" to "date +%s",
            "wg" to "command -v wg 2>/dev/null || true",
            "client" to "s=\"\${SSH_CONNECTION:-\$SSH_CLIENT}\"; c=\"\${s%% *}\"; c=\"\${c#::ffff:}\"; echo \"\$c\"",
            "route" to "set -- \$SSH_CONNECTION; v=\"\${3#::ffff:}\"; " +
                "[ -n \"\$c\" ] && ip route get \"\$c\" \${v:+from \"\$v\"} 2>/dev/null | head -n 1 || true",
            "uci" to WG_UCI,
            "dump" to WG_DUMP,
        )
    )

    /** A netifd interface name, which is a uci section name: letters, digits and underscores. */
    fun safeIfaceName(name: String): Boolean = Regex("^[A-Za-z0-9_]{1,64}$").matches(name)

    /** Starts [iface], or restarts it if it is up: `ifup` takes an interface down first. */
    fun wgUp(iface: String): String {
        require(safeIfaceName(iface)) { "not an interface name: $iface" }
        return "ifup '${escapeValue(iface)}'"
    }

    /** Stops [iface]. Its peers drop until it is started again. */
    fun wgDown(iface: String): String {
        require(safeIfaceName(iface)) { "not an interface name: $iface" }
        return "ifdown '${escapeValue(iface)}'"
    }

    /** The re-read after [wgUp] or [wgDown]: netifd's word on [iface], then [WG_STATE]. */
    fun wgSettle(iface: String): String {
        require(safeIfaceName(iface)) { "not an interface name: $iface" }
        return "echo $SECTION status; ifstatus '${escapeValue(iface)}' 2>/dev/null; $WG_STATE"
    }

    /** The install-consent plan for wireguard-tools. */
    val WG_PLAN: String = installPlan(WG_PACKAGE)

    /**
     * Installs wireguard-tools; succeeds only if `wg` lands. It configures nothing and starts
     * nothing. The package manager's complaint is left on stderr for the failure message.
     */
    const val WG_INSTALL: String =
        "if command -v apk >/dev/null; then apk update >/dev/null 2>&1; apk add $WG_PACKAGE >/dev/null; " +
            "else opkg update >/dev/null 2>&1; opkg install $WG_PACKAGE >/dev/null; fi; " +
            "command -v wg"

    // ---- Add peer (#20) ----

    /** Where Add peer keeps a new peer's private key on the router, from the form until Apply fetches it. */
    const val WG_PEER_DIR_PREFIX = "/tmp/wrtpulse-wg."

    /** A key folder [wgPeerPrepare] made: mktemp's six letters and digits, and nothing else. */
    private val WG_PEER_DIR = Regex("^/tmp/wrtpulse-wg\\.[A-Za-z0-9]{6}$")

    fun safePeerDir(dir: String): Boolean = WG_PEER_DIR.matches(dir)

    /** The key folders the generator itself leaves out: an hour after a form opened, it was closed long ago. */
    private const val WG_PEER_SWEEP =
        "find /tmp -maxdepth 1 -type d -name 'wrtpulse-wg.*' -mmin +60 -exec rm -rf {} \\; 2>/dev/null"

    /**
     * Add peer's keys, made when the form opens, and what the form offers. With umask 077 the
     * folder is the owner's alone and the key file 0600. `wg genkey` writes the private key into
     * the file and `wg pubkey` reads it from there, so the key is never on a command line, in a
     * process list or in the shell's history, and it doesn't leave the router: only the folder's
     * name and the public key are printed. Folders left by forms an hour old or more go first.
     *
     * Then what the form fills in: the interface's public key (from uci's private key, piped
     * into `wg pubkey` on the router, so it is known while the interface is down), the names
     * dynamic DNS keeps registered ([DDNS_HOSTS], #21), netifd's interfaces for the LAN subnet
     * and the WAN address, how many network changes uci holds uncommitted (only the count), and
     * the WireGuard part of uci ([WG_UCI]).
     */
    fun wgPeerPrepare(iface: String): String {
        require(safeIfaceName(iface)) { "not an interface name: $iface" }
        return "umask 077; $WG_PEER_SWEEP; " +
            "d=\$(mktemp -d ${WG_PEER_DIR_PREFIX}XXXXXX) || exit 1; " +
            "if ! { wg genkey > \"\$d/key\" && wg pubkey < \"\$d/key\" > \"\$d/pub\"; }; then rm -rf \"\$d\"; exit 1; fi; " +
            sectioned(
                listOf(
                    "dir" to "echo \"\$d\"",
                    "pub" to "cat \"\$d/pub\"",
                    "server" to "{ uci -q get network.'${escapeValue(iface)}'.private_key | wg pubkey; } 2>/dev/null || true",
                    "hosts" to DDNS_HOSTS,
                    "dump" to "ubus call network.interface dump 2>/dev/null || echo '{}'",
                    "changes" to "uci -q changes network | wc -l",
                    "uci" to WG_UCI,
                )
            )
    }

    /** What the form shows of [wgPeerPrepare]: the key pipeline; the whole command is a tap away. */
    const val WG_PEER_KEYGEN_SHOWN = "umask 077; wg genkey > \$d/key; wg pubkey < \$d/key"

    /** The only lines an Add peer batch may hold: one named `wireguard_<iface>` section and its four options. */
    private val WG_PEER_OP = Regex(
        "^set network\\.wgpeer_[a-z0-9_]{1,57}(?:=wireguard_[A-Za-z0-9_]{1,64}" +
            "|\\.description='[A-Za-z0-9][A-Za-z0-9._-]{0,31}'" +
            "|\\.public_key='[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]='" +
            "|\\.allowed_ips='(?:(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])\\.){3}(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])/32')$"
    )

    fun wgPeerOpAllowed(op: String): Boolean = WG_PEER_OP.matches(op)

    /**
     * Writes the new peer: the batch on stdin ([wgPeerBatch]), then the commit. Every line is
     * a `set` of a named section, so running it twice writes the same peer, not two. No key is
     * in it but the peer's public one.
     */
    fun wgPeerApply(ops: List<String>): String {
        require(ops.isNotEmpty() && ops.all { wgPeerOpAllowed(it) }) { "not an Add peer line: $ops" }
        return "uci batch && uci commit network"
    }

    fun wgPeerBatch(ops: List<String>): ByteArray = (ops.joinToString("\n") + "\n").toByteArray()

    /** [wgPeerApply] as the review shows it, then the restart when [restart]. */
    fun wgPeerApplyShown(ops: List<String>, iface: String, restart: Boolean): List<String> = buildList {
        add("uci batch <<'EOF'   # on stdin")
        addAll(ops)
        add("EOF")
        add("uci commit network")
        if (restart) add(wgUp(iface))
    }

    /**
     * Brings the new peer's private key to the phone: whether the file was there, then the key.
     * It deletes nothing: a reply lost on the way leaves the key for the retry. The phone checks
     * the key against the public key uci was given, and only then deletes the router's copy
     * with [wgPeerDiscard], a second command.
     */
    fun wgPeerFetch(dir: String): String {
        require(safePeerDir(dir)) { "not a key folder: $dir" }
        return "d='$dir'; if [ ! -s \"\$d/key\" ]; then echo $SECTION missing; exit 3; fi; " +
            "echo $SECTION key; cat \"\$d/key\""
    }

    /** What the QR page shows of [wgPeerFetch], then of the [wgPeerDiscard] after it. */
    fun wgPeerFetchShown(dir: String): List<String> = listOf("cat $dir/key", "rm -rf $dir")

    /** Cancel, or a fetched key checked: the folder goes. */
    fun wgPeerDiscard(dir: String): String {
        require(safePeerDir(dir)) { "not a key folder: $dir" }
        return "rm -rf '$dir'; if [ -e '$dir' ]; then echo left; else echo gone; fi"
    }

    // -----------------------------------------------------------------------
    // UPnP & NAT-PMP — Firewall & security › UPnP & NAT-PMP
    // -----------------------------------------------------------------------

    /** miniupnpd's init script. */
    const val UPNP_INIT = "/etc/init.d/miniupnpd"

    /** The part of [UPNP_STATE] the switches show. */
    const val UPNP_UCI = "uci -q show upnpd"

    /** The lease file as uci names it, looked up on the router: no path from the phone reaches a shell. */
    private const val UPNP_LEASE_FILE = "f=\$(uci -q get upnpd.config.upnp_lease_file)"

    /**
     * The WAN's IPv4 address, found the way miniupnpd's init script finds its external
     * interface: `external_iface` when uci has one, else netifd's WAN. Empty when there is none.
     */
    private const val UPNP_WAN =
        "a=; if [ -f /lib/functions/network.sh ]; then . /lib/functions/network.sh; " +
            "w=\$(uci -q get upnpd.config.external_iface); [ -n \"\$w\" ] || network_find_wan w; " +
            "[ -n \"\$w\" ] && network_get_ipaddr a \"\$w\"; fi; echo \"\$a\""

    /**
     * The lease file's mappings, as only lease-shaped lines. A description is whatever a LAN
     * device sent, so a carriage return in it would start a line of its own on the phone, and
     * that line could be a section marker or a forged lease. The router drops every carriage
     * return and every line that doesn't begin with the five fixed fields.
     */
    private const val UPNP_LEASES =
        "$UPNP_LEASE_FILE; [ -n \"\$f\" ] && head -n ${Upnp.LEASE_LINES} \"\$f\" 2>/dev/null | tr -d '\\r' | " +
            "grep -E '^[A-Z]+:[0-9]+:[0-9.]+:[0-9]+:[0-9]+:' || true"

    /**
     * The lease file's length in lines, so the page can say when [UPNP_LEASES] stopped at its
     * cap. It runs after that section, in the same shell, and counts the `f` it looked up.
     */
    private const val UPNP_LEASE_COUNT = "[ -n \"\$f\" ] && [ -r \"\$f\" ] && wc -l < \"\$f\" || true"

    /**
     * The page's one read, and the hub row's. It reads the router's clock (every expiry is
     * counted against it) and whether miniupnpd and its init script are there. It reads whether
     * rc.d starts it, and fw4, which decides the package to offer. Then uci `upnpd` and what of
     * it uci hasn't committed, procd's word on whether it runs, the lease file ([UPNP_LEASES])
     * and its length, and the WAN address. It writes nothing.
     */
    val UPNP_STATE: String = sectioned(
        listOf(
            "now" to "date +%s",
            "bin" to "command -v miniupnpd 2>/dev/null || true",
            "init" to "[ -x $UPNP_INIT ] && echo present || true",
            "boot" to "[ -x $UPNP_INIT ] && $UPNP_INIT enabled && echo enabled || true",
            "fw4" to "command -v fw4 2>/dev/null || true",
            "uci" to "$UPNP_UCI || true",
            // `uci show` includes what is staged in /tmp/.uci; this says what of it isn't on flash.
            "changes" to "uci -q changes upnpd || true",
            "service" to "ubus call service list '{\"name\":\"miniupnpd\"}' 2>/dev/null || echo '{}'",
            "leases" to UPNP_LEASES,
            "leaselines" to UPNP_LEASE_COUNT,
            "wan" to UPNP_WAN,
        )
    )

    /** What Apply runs after `uci commit upnpd`: when on, enable and restart; when off, stop and disable. */
    fun upnpService(on: Boolean): String =
        if (on) "{ $UPNP_INIT enable; $UPNP_INIT restart; }" else "{ $UPNP_INIT stop; $UPNP_INIT disable; }"

    private val UPNP_OP = Regex("^set upnpd\\.config\\.(enabled|enable_upnp|enable_natpmp|secure_mode)='[01]'$")

    /**
     * The staged switches as one batch: written, committed, then miniupnpd run the way its init
     * expects ([upnpService]). A start writes miniupnpd's conf from uci afresh, so the restart
     * is also what loads the change. [ops] come from [Upnp.ops]: four options, each '0' or '1'.
     */
    fun upnpApply(ops: List<String>, on: Boolean): String {
        require(ops.isNotEmpty() && ops.all { UPNP_OP.matches(it) }) { "not a upnpd switch: $ops" }
        return uciBatch(ops, "upnpd", upnpService(on))
    }

    /**
     * What is left of [upnpApply] once uci holds its batch, but only in the delta: the batch
     * landed and `uci commit upnpd` failed (a full overlay, say), so the service line never ran.
     * The commit, then that service line ([upnpService]); it writes no uci line of its own.
     */
    fun upnpCommit(on: Boolean): String = "uci commit upnpd && ${upnpService(on)}"

    /** [upnpRemove] took the line out and restarted miniupnpd. */
    const val UPNP_REMOVED = "wrtpulse-upnp-removed"

    /** [upnpRemove] found no such mapping in the lease file, and changed nothing. */
    const val UPNP_GONE = "wrtpulse-upnp-gone"

    /** [upnpRemove] found miniupnpd not running, and changed nothing. */
    const val UPNP_NOT_RUNNING = "wrtpulse-upnp-not-running"

    /**
     * [upnpRemove] stopped miniupnpd, but it was still there 5 s on. The lease file was left
     * alone, and miniupnpd was started again.
     */
    const val UPNP_STILL_RUNNING = "wrtpulse-upnp-still-running"

    /**
     * Removes one mapping the way LuCI's `luci.upnp delete_rule` does: the line out of the lease
     * file, then miniupnpd restarted. The restart is what closes the port. Stopping flushes the
     * upnp chains, and starting opens again only what the file still lists.
     *
     * Unlike LuCI, it matches the mapping's four fixed fields, not a line number. miniupnpd adds
     * and drops lines on its own, so a number read a moment ago can name another line by now.
     * It also checks, in the same command, that the mapping is still there and that miniupnpd
     * runs. If either isn't so, it prints a marker and changes nothing. The edit waits up to
     * 5 s for the daemon to exit, and is skipped, with its own marker, if the daemon is still
     * there: no lease is written into the file behind the edit. Once miniupnpd is stopped, the
     * command starts it again whatever the edit did, and it ignores a dropped connection so
     * that the start still runs.
     */
    fun upnpRemove(lease: UpnpLease): String {
        require(Upnp.removable(lease)) { "not a lease the app can match: $lease" }
        // A basic regex. The fields hold only capitals, digits, dots and colons, and the dot is
        // the only one of those a regex reads as anything but itself.
        val match = "^" + lease.key.replace(".", "\\.")
        return listOf(
            "trap '' HUP PIPE; $UPNP_LEASE_FILE; m='$match'",
            "$UPNP_INIT running || { echo $UPNP_NOT_RUNNING; exit 0; }",
            "[ -n \"\$f\" ] && grep -q \"\$m\" \"\$f\" || { echo $UPNP_GONE; exit 0; }",
            "$UPNP_INIT stop; i=0; while pidof miniupnpd >/dev/null && [ \$i -lt 5 ]; do sleep 1; i=\$((i+1)); done",
            // if/else, not `pidof && echo || sed`: a failed echo on a dropped link would run the edit.
            "if pidof miniupnpd >/dev/null; then echo $UPNP_STILL_RUNNING; " +
                "else sed -i \"/\$m/d\" \"\$f\" && echo $UPNP_REMOVED; fi",
            "$UPNP_INIT start",
        ).joinToString("\n")
    }

    /** The install-consent plan for miniupnpd, as [pkg] ([Upnp.packageFor]). */
    fun upnpPlan(pkg: String): String {
        require(pkg == Upnp.PACKAGE_NFT || pkg == Upnp.PACKAGE_IPT) { "not a miniupnpd package: $pkg" }
        return installPlan(pkg)
    }

    /**
     * Installs miniupnpd as [pkg]. It succeeds only if `miniupnpd` lands. The package manager's
     * complaint is left on stderr for the failure message. The package's own install script
     * enables and starts the service, and its config ships with `enabled '0'`, so it runs only if
     * an older /etc/config/upnpd says otherwise.
     */
    fun upnpInstall(pkg: String): String {
        require(pkg == Upnp.PACKAGE_NFT || pkg == Upnp.PACKAGE_IPT) { "not a miniupnpd package: $pkg" }
        return "if command -v apk >/dev/null; then apk update >/dev/null 2>&1; apk add $pkg >/dev/null; " +
            "else opkg update >/dev/null 2>&1; opkg install $pkg >/dev/null; fi; " +
            "command -v miniupnpd"
    }

    // -----------------------------------------------------------------------
    // DNS ad-blocking — Network › DNS ad-blocking
    // -----------------------------------------------------------------------

    /** adblock's init script. */
    const val ADBLOCK_INIT = "/etc/init.d/adblock"

    /** adblock's runtime information: status, version, list size, DNS backend. Part of [ADBLOCK_STATE]. */
    const val ADBLOCK_STATUS = "$ADBLOCK_INIT status"

    /**
     * The last DNS report adblock built, as JSON. It prints nothing until a report has been
     * built, and exits 0 then as when it prints one: the init returns procd's answer, not
     * adblock.sh's. While another adblock instance runs, the init refuses it: exit 1, nothing
     * printed. It runs all of adblock.sh, so only the page reads it, on open and on a pull, and
     * only while `adb_report` is on; never the hub or the page's timer.
     */
    const val ADBLOCK_REPORT = "$ADBLOCK_INIT report json 2>/dev/null"

    /**
     * Builds a new report from the tcpdump ring and waits for it. It rewrites the report's files
     * in adblock's report directory (LuCI's ACL files it under write) and takes a while on a busy
     * capture.
     */
    const val ADBLOCK_REPORT_GEN = "$ADBLOCK_INIT report gen"

    /**
     * Each allowlist file on the router, adblock.allowlist and then adblock.whitelist, as a
     * `file=` line and the names in its first 2000 lines, as only name-shaped lines behind
     * `name=`; the parser keeps the one adblock's version reads. The file is hand-edited, so
     * carriage returns go and nothing else can start a line of the output.
     */
    private val ADBLOCK_ALLOW_READ =
        "for f in ${Adblock.ALLOWLIST} ${Adblock.WHITELIST}; do [ -f \"\$f\" ] && { echo \"file=\$f\"; " +
            "head -n 2000 \"\$f\" | tr -d '\\r' | grep -E '^[[:space:]]*[A-Za-z0-9.-]+[[:space:]]*\$' | sed 's/^/name=/'; " +
            "}; done; true"

    /** Prints the web page's listen address from an AdGuard Home config, and nothing else of it. */
    private const val AGH_AWK =
        "/^http:/{h=1;next} /^[^ #]/{h=0} h&&\$1==\"address:\"&&a==\"\"{a=\$2} " +
            "/^bind_host:/{bh=\$2} /^bind_port:/{bp=\$2} " +
            "END{if(a!=\"\")print \"http=\"a; else if(bp!=\"\")print \"http=\"(bh!=\"\"?bh:\"0.0.0.0\")\":\"bp}"

    /**
     * AdGuard Home's binary, its pid, and its web page's listen address. Its config also holds
     * the web users' password hashes, so it never leaves the router: [AGH_AWK] reads it there and
     * prints the `http.address` value (or the old top-level `bind_host` and `bind_port`) alone.
     * The config is the one the running process was started with (`-c` or `--config`), else
     * uci's (`config_file` since 25.12, `config` before), else the paths the package has used.
     */
    private val AGH_READ =
        "p=\$(pidof AdGuardHome 2>/dev/null); p=\${p%% *}; " +
            "echo \"bin=\$(command -v AdGuardHome 2>/dev/null)\"; echo \"pid=\$p\"; " +
            "c=; [ -n \"\$p\" ] && c=\$(tr '\\0' '\\n' < /proc/\$p/cmdline 2>/dev/null | " +
            "awk 'n{print;exit} \$0==\"-c\"||\$0==\"--config\"{n=1}'); " +
            "[ -n \"\$c\" ] || c=\$(uci -q get adguardhome.config.config_file); " +
            "[ -n \"\$c\" ] || c=\$(uci -q get adguardhome.config.config); " +
            "for f in \"\$c\" /etc/adguardhome/adguardhome.yaml /etc/adguardhome.yaml; do " +
            "[ -n \"\$f\" ] && [ -f \"\$f\" ] && { awk '$AGH_AWK' \"\$f\"; break; }; done; true"

    /**
     * The page's state read, and the hub card's, and the re-read after every write. It reads
     * the router's clock; whether adblock is installed and rc.d starts it; `adb_enabled` and
     * `adb_report`; tcpdump; adblock's status lines; the allowlist ([ADBLOCK_ALLOW_READ]); the
     * other blockers' init scripts; and AdGuard Home ([AGH_READ]). Each is cheap: the report is
     * read apart ([ADBLOCK_REPORT]). It writes nothing.
     */
    val ADBLOCK_STATE: String = sectioned(
        listOf(
            "now" to "date '+%Y-%m-%d %H:%M:%S'",
            "adblock" to "[ -x $ADBLOCK_INIT ] && [ -x /usr/bin/adblock.sh ] && echo present || true",
            "boot" to "[ -x $ADBLOCK_INIT ] && $ADBLOCK_INIT enabled && echo enabled || true",
            "uci" to "uci -q show adblock.global | grep -E '^adblock\\.global\\.(adb_enabled|adb_report)=' || true",
            "tcpdump" to "command -v tcpdump 2>/dev/null || true",
            "status" to "[ -x $ADBLOCK_INIT ] && $ADBLOCK_STATUS 2>/dev/null | tr -d '\\r' | grep -E '^ *\\+ |^:::' || true",
            "allow" to ADBLOCK_ALLOW_READ,
            "others" to "for s in ${Adblock.LEAN} ${Adblock.FAST} ${Adblock.AGH}; do [ -x /etc/init.d/\$s ] && echo \$s; done; true",
            "agh" to AGH_READ,
        )
    )

    /**
     * adblock's own suspend or resume. The init only hands procd an instance and returns; the
     * switch happens after, so the status is read back until it shows.
     */
    fun adblockSwitch(s: AdblockSwitch): String = "$ADBLOCK_INIT ${s.action}"

    /** What [adblockAllow] prints once it has read the name back from the whole file. */
    const val ADBLOCK_LISTED = "listed"

    /**
     * Adds [domain] to adblock's allowlist [file] unless it is there already, reads it back, then
     * reloads adblock, which rebuilds its list without it. The name has passed [Adblock.checkDomain], so
     * it is letters, digits, dots and dashes only, and it is quoted as well. A file that doesn't
     * end in a newline gets one first, or the name would join its last line. It prints
     * [ADBLOCK_LISTED] when the file has the name after the write: the state read lists only a
     * file's first 2000 lines, and the name goes on the end. It exits 3 when the file can't be
     * written, and otherwise with the reload's code: 1 while another adblock instance runs.
     */
    fun adblockAllow(file: String, domain: String): String {
        require(file == Adblock.ALLOWLIST || file == Adblock.WHITELIST) { "not adblock's allowlist: $file" }
        require((Adblock.checkDomain(domain) as? DomainCheck.Ok)?.domain == domain) { "not a name adblock keeps: $domain" }
        val d = "'${escapeValue(domain)}'"
        return listOf(
            "f=$file",
            "if ! grep -qxF $d \"\$f\" 2>/dev/null; then",
            "  [ -n \"\$(tail -c 1 \"\$f\" 2>/dev/null)\" ] && echo >> \"\$f\"",
            "  echo $d >> \"\$f\" || exit 3",
            "fi",
            "grep -qxF $d \"\$f\" && echo $ADBLOCK_LISTED",
            "$ADBLOCK_INIT reload",
        ).joinToString("\n")
    }

    /** The install-consent plan for adblock. */
    val ADBLOCK_PLAN: String = installPlan(Adblock.PACKAGE)

    /**
     * Installs adblock; it succeeds only if adblock.sh lands. OpenWrt's postinst enables and
     * starts the init script, and the package's config has `adb_enabled '1'` with feeds, so
     * adblock starts building its list straight away.
     */
    val ADBLOCK_INSTALL: String =
        "if command -v apk >/dev/null; then apk update >/dev/null 2>&1; apk add ${Adblock.PACKAGE} >/dev/null; " +
            "else opkg update >/dev/null 2>&1; opkg install ${Adblock.PACKAGE} >/dev/null; fi; " +
            "command -v adblock.sh"

    // -----------------------------------------------------------------------
    // Smart queue — Internet & WAN › Smart queue (SQM)
    // -----------------------------------------------------------------------

    /** sqm-scripts' init script: START=50, and no daemon, so procd keeps no instance for it. */
    const val SQM_INIT = "/etc/init.d/sqm"

    /** What the init script and the hotplug script run to start and stop queues. */
    const val SQM_RUN = "/usr/lib/sqm/run.sh"

    /** Restarts a device's queue when its interface comes up, while [SQM_INIT] is enabled. */
    const val SQM_HOTPLUG = "/etc/hotplug.d/iface/11-sqm"

    /** run.sh keeps `<device>.state` here while a queue runs on the device. */
    const val SQM_STATE_DIR = "/var/run/sqm"

    /** The part of [SQM_STATE] the page's fields show. */
    const val SQM_UCI = "uci -q show sqm"

    /** The devices sqm names: its sections' `interface`, and its state files. */
    private const val SQM_DEVICES =
        "{ $SQM_UCI | sed -n \"s/^sqm\\.[^.=]*\\.interface='\\([^']*\\)'\\\$/\\1/p\"; " +
            "ls $SQM_STATE_DIR 2>/dev/null | sed -n 's/\\.state\$//p'; } | sort -u"

    /** tc on one device, `$1`-style as [d]: its qdiscs with their counters, and HTB class lines if HTB is the root. */
    private fun tcShow(d: String): String =
        "tc -s qdisc show dev \"$d\" 2>/dev/null; " +
            "tc qdisc show dev \"$d\" 2>/dev/null | grep -q '^qdisc htb' && tc class show dev \"$d\" 2>/dev/null | grep '^class htb'"

    /**
     * tc on every device sqm names, and on the ifb its downloads go through: the redirect's target
     * as tc shows it (what run.sh itself looks up), else `ifb4<device>` cut at 15 characters.
     * Device names come from uci and file names, so each is checked on the router against the
     * characters a device name here may have, and only ever used in quotes. Each device's block
     * starts with a `wrtpulse-dev` line saying whether it exists, its ifb's with `wrtpulse-ifb`.
     */
    private val SQM_TC =
        "command -v tc >/dev/null 2>&1 && $SQM_DEVICES | while read -r d; do " +
            "case \"\$d\" in ''|*[!A-Za-z0-9._-]*) continue ;; esac; " +
            "if [ -d \"/sys/class/net/\$d\" ]; then echo \"wrtpulse-dev \$d present\"; else echo \"wrtpulse-dev \$d missing\"; fi; " +
            "${tcShow("\$d")}; " +
            "i=\$(tc -p filter show parent ffff: dev \"\$d\" 2>/dev/null | grep -o -E 'ifb[^) ]+' | head -n 1); " +
            "[ -n \"\$i\" ] || i=\$(printf '%s' \"ifb4\$d\" | head -c 15); " +
            "echo \"wrtpulse-ifb \$i\"; " +
            "${tcShow("\$i")}; " +
            "done; true"

    /**
     * The page's one read, and the hub row's, and the re-read after Apply. It reads whether
     * sqm-scripts is installed (its init script and run.sh, not /etc/config/sqm, which outlives a
     * removal), whether rc.d starts it, and its hotplug script. Then uci `sqm` and the changes uci
     * holds uncommitted (`uci show` reads those too, so matching values alone prove no commit), the
     * devices with a running queue, netifd's interfaces (which uplink holds the default route, and
     * its device), the firewall's zones and flow offloading, the live flow table's flags (flows the
     * offload engine carries skip every qdisc), the cores, and tc ([SQM_TC]). It writes nothing.
     */
    val SQM_STATE: String = sectioned(
        listOf(
            "sqm" to "[ -x $SQM_INIT ] && [ -x $SQM_RUN ] && echo present || true",
            "boot" to "[ -x $SQM_INIT ] && $SQM_INIT enabled && echo enabled || true",
            "hotplug" to "[ -f $SQM_HOTPLUG ] && echo present || true",
            "uci" to "$SQM_UCI || true",
            "changes" to "uci -q changes sqm || true",
            "running" to "ls $SQM_STATE_DIR 2>/dev/null | sed -n 's/\\.state\$//p'; true",
            "dump" to "ubus call network.interface dump 2>/dev/null || echo '{}'",
            "fw" to "uci -q show firewall | grep -E " +
                "'^firewall\\.[^.]+=(zone|defaults)\$|^firewall\\.[^.]+\\.(name|network|flow_offloading|flow_offloading_hw)=' || true",
            // What fw4 actually loaded: it builds no flow table while flow_offloading is off, and drops
            // the hardware flag where the SoC can't offload. Without nft (fw3), uci's defaults decide.
            "offload" to "command -v nft >/dev/null 2>&1 && " +
                "{ nft list flowtable inet fw4 ft 2>/dev/null | grep -q 'flags offload' && echo hw || echo none; } || true",
            "cpus" to "grep -c '^processor' /proc/cpuinfo 2>/dev/null || true",
            "tc" to SQM_TC,
        )
    )

    /**
     * What Apply runs after `uci commit sqm`. On: enable, so rc.d starts the queue at boot and the
     * hotplug script restarts it on ifup, then restart, which runs run.sh's stop and start for
     * every queue in turn and returns once they have run. Off: the restart alone. That stops the
     * queue and starts only the ones still enabled; the init script stays enabled for them.
     */
    fun sqmService(on: Boolean): String =
        if (on) "{ $SQM_INIT enable; $SQM_INIT restart; }" else "$SQM_INIT restart"

    private const val SQM_SECTION = "(?:[A-Za-z0-9_]{1,64}|@queue\\[[0-9]{1,3}\\])"

    /** The only lines an sqm batch may hold: a new queue, or one of six options with a value of its shape. */
    private val SQM_OP = Regex(
        "^set sqm\\.$SQM_SECTION(?:=queue" +
            "|\\.enabled='[01]'" +
            "|\\.interface='[A-Za-z0-9][A-Za-z0-9._-]{0,14}'" +
            "|\\.(?:download|upload)='(?:0|[1-9][0-9]{0,7})'" +
            "|\\.qdisc='(?:cake|fq_codel|codel|pie|sfq)'" +
            "|\\.script='(?:piece_of_cake|layer_cake|simple|simplest)\\.qos')$"
    )

    /**
     * The staged queue as one batch: written, committed, then sqm run as [sqmService] says. There
     * is no dry run; the batch's lines are what `uci changes sqm` would list once staged.
     */
    fun sqmApply(ops: List<String>, on: Boolean): String {
        require(ops.isNotEmpty() && ops.all { SQM_OP.matches(it) }) { "not an sqm queue line: $ops" }
        return uciBatch(ops, "sqm", sqmService(on))
    }

    /** The install-consent plan for sqm-scripts. */
    val SQM_PLAN: String = installPlan(Sqm.PACKAGE)

    /**
     * Installs sqm-scripts; it succeeds only if run.sh and the init script land. OpenWrt's postinst
     * enables and starts the init script, and the package's one queue ships with `enabled '0'`,
     * so nothing is shaped until a queue is applied.
     */
    val SQM_INSTALL: String =
        "if command -v apk >/dev/null; then apk update >/dev/null 2>&1; apk add ${Sqm.PACKAGE} >/dev/null; " +
            "else opkg update >/dev/null 2>&1; opkg install ${Sqm.PACKAGE} >/dev/null; fi; " +
            "[ -x $SQM_RUN ] && [ -x $SQM_INIT ] && echo $SQM_RUN"

    // -----------------------------------------------------------------------
    // Dynamic DNS — Internet & WAN › Dynamic DNS (ddns-scripts)
    // -----------------------------------------------------------------------

    /** 2.8.2's init script runs the updater for every section; 2.8.7's is procd's, one instance each. */
    const val DDNS_INIT = "/etc/init.d/ddns"

    /** The updater: one long-running process per enabled section. */
    const val DDNS_UPDATER = "/usr/lib/ddns/dynamic_dns_updater.sh"

    /** Where the updater keeps its files, unless `ddns.global.ddns_rundir` says otherwise. */
    const val DDNS_RUNDIR = "/var/run/ddns"

    /** The run directory as the router has it, in `$d`. */
    private const val DDNS_RUNDIR_SET = "d=\$(uci -q get ddns.global.ddns_rundir); d=\${d:-$DDNS_RUNDIR}"

    /** The options the page reads. Anything else, whatever it holds, stays on the router. */
    private const val DDNS_OPTIONS =
        "enabled|service_name|lookup_host|domain|username|update_script|interface|ip_source|ip_network|" +
            "use_ipv6|use_https|cacert|check_interval|check_unit|force_interval|force_unit"

    /**
     * `uci show ddns` through an allow-list, sections by their real names (`-X`), which are what
     * the updater names its files by. `password` and `update_url` (a URL can carry `user:pass@`)
     * come back only as [Ddns.SECRET_MARK] when they hold something; a line that is neither a
     * section nor an allowed option, such as a value's second line, is dropped.
     */
    const val DDNS_UCI =
        "uci -q -X show ddns | sed -n -E " +
            "-e \"/^ddns\\.[^.=]+\\.(password|update_url)='.+'\\\$/{s/=.*/='${Ddns.SECRET_MARK}'/p;d;}\" " +
            "-e \"/^ddns\\.[^.=]+=[a-z]+\\\$|^ddns\\.[^.=]+\\.($DDNS_OPTIONS)=/p\""

    /**
     * Each file the updater keeps, as `<name> <first line>`, the line cut to what an address or
     * a number holds; a pid gets ` alive` when its process still runs.
     */
    internal const val DDNS_RUN =
        "$DDNS_RUNDIR_SET; for f in \"\$d\"/*.ip \"\$d\"/*.update \"\$d\"/*.nextcheck \"\$d\"/*.pid; do " +
            "[ -f \"\$f\" ] || continue; v=\$(head -n 1 \"\$f\" | tr -cd '0-9A-Za-z.:'); " +
            "case \"\$f\" in *.pid) [ -n \"\$v\" ] && kill -0 \"\$v\" 2>/dev/null && v=\"\$v alive\" ;; esac; " +
            "echo \"\${f##*/} \$v\"; done; true"

    /**
     * The last ddns lines in syslog. The updater sends notice and worse there, none with the
     * password in it; anything shaped like `token=` or `password=` is blanked anyway.
     */
    const val DDNS_LOG =
        "logread -e ddns 2>/dev/null | tail -n 12 | sed -E 's/((token|password|pass|key|secret)=)[^&[:space:]]*/\\1***/g'; true"

    /**
     * The page's one read, the hub row's, and every re-read after a change. Whether ddns-scripts
     * is there and which version, procd's init script or the old one, whether rc.d starts it,
     * the provider files, what can fetch an HTTPS URL, uci (allow-listed, [DDNS_UCI]) and how
     * many changes it holds uncommitted, the uptime and clock the run files are read against,
     * the run files, netifd's interfaces, the wan zone, and the last syslog lines. It writes
     * nothing, and no password or token comes back.
     */
    val DDNS_STATE: String = sectioned(
        listOf(
            "ddns" to "[ -x $DDNS_UPDATER ] && echo \"present \$(head -n 1 /usr/share/ddns/version 2>/dev/null | tr -cd '0-9A-Za-z.~+-')\" || true",
            "procd" to "grep -q USE_PROCD $DDNS_INIT 2>/dev/null && echo procd || true",
            "boot" to "[ -x $DDNS_INIT ] && $DDNS_INIT enabled && echo enabled || true",
            "providers" to "ls /usr/share/ddns/default /usr/share/ddns/custom 2>/dev/null | sed -n 's/\\.json\$//p'",
            "tls" to "[ -f ${Ddns.CA_FILE} ] && echo ca; for p in curl wget-ssl uclient-fetch; do command -v \$p >/dev/null 2>&1 && echo \$p; done; " +
                "ls /lib/libustream-ssl.so* /usr/lib/libustream-ssl.so* >/dev/null 2>&1 && echo ustream-ssl; true",
            "uci" to DDNS_UCI,
            "changes" to "uci -q changes ddns | wc -l",
            "uptime" to "cut -d. -f1 /proc/uptime",
            "now" to "date +%s",
            "run" to DDNS_RUN,
            "dump" to "ubus call network.interface dump 2>/dev/null || echo '{}'",
            "fw" to "uci -q show firewall | grep -E '^firewall\\.[^.]+=zone\$|^firewall\\.[^.]+\\.(name|network)=' || true",
            "log" to DDNS_LOG,
        )
    )

    /**
     * Only what another page needs to name this router from outside: each service's `enabled`,
     * `lookup_host` and `use_ipv6`. [Ddns.endpointHosts] reads it. No secret is in it.
     */
    const val DDNS_HOSTS = "uci -q -X show ddns | grep -E '^ddns\\.[^.=]+\\.(enabled|lookup_host|use_ipv6)=' || true"

    private const val DDNS_SEC = "[A-Za-z0-9_]{1,64}"

    /** Printable ASCII without a space or any of ' " ` $ \ ([Ddns.safeText]). */
    private const val DDNS_SAFE = "[\\x21\\x23\\x25\\x26\\x28-\\x5B\\x5D-\\x5F\\x61-\\x7E]"

    /** The only lines a ddns batch may hold, each option with a value of its shape. */
    private val DDNS_OP = Regex(
        "^(?:delete ddns\\.$DDNS_SEC" +
            "|set ddns\\.$DDNS_SEC(?:=service" +
            "|\\.enabled='[01]'" +
            "|\\.service_name='(?:duckdns\\.org|cloudflare\\.com-v4|no-ip\\.com|dynv6\\.com)'" +
            "|\\.lookup_host='[a-z0-9.-]{1,253}'" +
            "|\\.domain='[a-z0-9.@-]{1,253}'" +
            "|\\.(?:username|password)='$DDNS_SAFE{1,256}'" +
            "|\\.(?:interface|ip_network)='$DDNS_SEC'" +
            "|\\.ip_source='network'" +
            "|\\.use_https='1'" +
            "|\\.cacert='/etc/ssl/certs/ca-certificates\\.crt'" +
            "|\\.update_url='https?://$DDNS_SAFE{1,512}'))$"
    )

    /** A ddns batch line the whitelist takes. */
    fun ddnsOpAllowed(op: String): Boolean = DDNS_OP.matches(op)

    /**
     * What Apply runs. The batch is not on this line: it goes to `uci batch` on stdin
     * ([ddnsBatch]), so a token never sits in a command line, where the router's process list
     * would show it. Every section's updater is stopped first, while uci still names the ones a
     * delete is about to drop (2.8.2's stop goes by the committed config), then the batch is
     * committed, rc.d is enabled when a service is on (the ifup hook that starts a section after
     * a reboot runs only while it is), and the updaters are started again, each enabled section
     * once, whether or not the batch took. Their output goes nowhere: 2.8.2 starts them in the
     * background, and an inherited stdout would hold this exec open.
     */
    fun ddnsApply(ops: List<String>, enable: Boolean): String {
        require(ops.isNotEmpty() && ops.all { ddnsOpAllowed(it) }) { "not a ddns line: ${Ddns.shown(ops)}" }
        val commit = "uci batch && uci commit ddns" + if (enable) " && $DDNS_INIT enable" else ""
        return "$DDNS_INIT stop </dev/null >/dev/null 2>&1; $commit; r=\$?; $DDNS_INIT start </dev/null >/dev/null 2>&1; exit \$r"
    }

    /** The batch [ddnsApply] reads on stdin. */
    fun ddnsBatch(ops: List<String>): ByteArray = (ops.joinToString("\n") + "\n").toByteArray()

    /** [ddnsApply] as the review shows it: the stdin batch written out as a heredoc, the password masked. */
    fun ddnsApplyShown(ops: List<String>, enable: Boolean): List<String> = buildList {
        add("$DDNS_INIT stop")
        add("uci batch <<'EOF'   # on stdin")
        addAll(Ddns.shown(ops))
        add("EOF")
        add("uci commit ddns" + if (enable) " && $DDNS_INIT enable" else "")
        add("$DDNS_INIT start")
    }

    /**
     * Update now: the section's `.update` file goes, so the updater has no last update to wait
     * from and sends at once, and the section starts again. 2.8.7 (procd): stop the instance,
     * then start it (an instance procd already runs isn't restarted by a start). 2.8.2: the
     * updater itself kills the section's old process; it is started in the background as the
     * init script does, since it never returns.
     */
    fun ddnsUpdateNow(section: String): String {
        require(Ddns.safeSection(section)) { "not a section: $section" }
        return "$DDNS_RUNDIR_SET; " +
            "if grep -q USE_PROCD $DDNS_INIT 2>/dev/null; then " +
            "$DDNS_INIT stop '$section'; rm -f \"\$d/$section.update\"; $DDNS_INIT start '$section'; " +
            "else rm -f \"\$d/$section.update\"; ( $DDNS_UPDATER -v 0 -S '$section' -- start & ); fi </dev/null >/dev/null 2>&1"
    }

    /** The line the card shows for [ddnsUpdateNow] on this router's ddns-scripts. */
    fun ddnsUpdateNowShort(section: String, procd: Boolean): String =
        if (procd) "$DDNS_INIT stop $section; rm $DDNS_RUNDIR/$section.update; $DDNS_INIT start $section"
        else "rm $DDNS_RUNDIR/$section.update; $DDNS_UPDATER -v 0 -S $section -- start &"

    /** The install-consent plan for one of [Ddns.PACKAGES]. */
    fun ddnsPlan(pkg: String): String {
        require(pkg in Ddns.PACKAGES) { "not a ddns package: $pkg" }
        return installPlan(pkg)
    }

    /** Installs one of [Ddns.PACKAGES]. Whether it took is the re-read's to say. */
    fun ddnsInstall(pkg: String): String {
        require(pkg in Ddns.PACKAGES) { "not a ddns package: $pkg" }
        return "if command -v apk >/dev/null; then apk update >/dev/null 2>&1; apk add $pkg >/dev/null; " +
            "else opkg update >/dev/null 2>&1; opkg install $pkg >/dev/null; fi"
    }

    // -----------------------------------------------------------------------
    // DNS — Internet & WAN › DNS (uplinks' resolvers, https-dns-proxy)
    // -----------------------------------------------------------------------

    /** https-dns-proxy's init script: procd, one instance per `config https-dns-proxy`. */
    const val DOH_INIT = "/etc/init.d/https-dns-proxy"

    /** The proxy itself, as its package installs it. */
    const val DOH_BIN = "/usr/sbin/https-dns-proxy"

    /** The resolv files netifd writes, newest layout first; dnsmasq reads its `resolvfile` before either. */
    const val RESOLV_AUTO = "/tmp/resolv.conf.d/resolv.conf.auto"
    const val RESOLV_AUTO_OLD = "/tmp/resolv.conf.auto"

    /**
     * The page's one read, the hub row's, and every re-read after a change. Whether
     * https-dns-proxy is there (and its version, from its init script), whether it runs and
     * starts at boot, its uci, the uplinks' proto/peerdns/dns, dnsmasq's resolver options and
     * what https-dns-proxy keeps in them, the resolv file dnsmasq reads, uncommitted lines,
     * netifd's interfaces and the wan zone. Everything goes through an allow-list: no PPPoE
     * password and no proxy login comes back. It writes nothing.
     */
    val DNS_STATE: String = sectioned(
        listOf(
            "pkg" to "[ -x $DOH_BIN ] && echo \"present \$(sed -n \"s/^readonly PKG_VERSION='\\([^']*\\)'.*/\\1/p\" $DOH_INIT 2>/dev/null | tr -cd '0-9A-Za-z.~+-')\" || true",
            "pids" to "pidof https-dns-proxy 2>/dev/null || true",
            "boot" to "[ -x $DOH_INIT ] && $DOH_INIT enabled && echo enabled || true",
            "hdp" to "uci -q -X show https-dns-proxy 2>/dev/null | grep -E " +
                "\"^https-dns-proxy\\.[^.=]+=[a-z-]+\\\$|^https-dns-proxy\\.[^.=]+\\.(resolver_url|bootstrap_dns|listen_addr|listen_port|dnsmasq_config_update|force_dns)=\" || true",
            "net" to "uci -q show network | grep -E \"^network\\.[^.=]+=interface\\\$|^network\\.[^.=]+\\.(proto|peerdns|dns|disabled)=\" || true",
            "dhcp" to "uci -q -X show dhcp | grep -E " +
                "\"^dhcp\\.[^.=]+=dnsmasq\\\$|^dhcp\\.[^.=]+\\.(noresolv|server|doh_server|doh_backup_server|doh_backup_noresolv|resolvfile)=\" || true",
            "resolv" to "for f in \$(uci -q get dhcp.@dnsmasq[0].resolvfile) $RESOLV_AUTO $RESOLV_AUTO_OLD; do " +
                "[ -f \"\$f\" ] && { echo \"# file \$f\"; grep -E '^(# Interface |nameserver )' \"\$f\"; break; }; done; true",
            "changes" to "for p in network https-dns-proxy dhcp; do echo \"\$p \$(uci -q changes \$p | wc -l)\"; done",
            "dump" to "ubus call network.interface dump 2>/dev/null || echo '{}'",
            "fw" to "uci -q show firewall | grep -E '^firewall\\.[^.]+=zone\$|^firewall\\.[^.]+\\.(name|network)=' || true",
        )
    )

    private const val DNS_SEC = "[A-Za-z0-9_]{1,64}"

    /** The only lines a DNS batch may hold, each value of its shape ([Dns.validServer], [DnsPreset]). */
    private val DNS_OP = Regex(
        "^(?:set network\\.$DNS_SEC\\.peerdns='0'" +
            "|delete network\\.$DNS_SEC\\.(?:peerdns|dns)" +
            "|add_list network\\.$DNS_SEC\\.dns='[0-9A-Fa-f:.]{2,45}'" +
            "|add https-dns-proxy https-dns-proxy" +
            "|set https-dns-proxy\\.(?:$DNS_SEC|@https-dns-proxy\\[-1])\\.resolver_url='https://[a-z0-9.-]{1,253}/[A-Za-z0-9._/-]{0,128}'" +
            "|set https-dns-proxy\\.(?:$DNS_SEC|@https-dns-proxy\\[-1])\\.bootstrap_dns='[0-9A-Fa-f:.,]{1,256}'" +
            "|delete https-dns-proxy\\.(?!config$)$DNS_SEC)$"
    )

    /** A DNS batch line the whitelist takes. */
    fun dnsOpAllowed(op: String): Boolean = DNS_OP.matches(op)

    /**
     * What Apply runs; the batch, when there is one, goes to `uci batch` on stdin ([dnsBatch]).
     *
     * https-dns-proxy rewrites dnsmasq itself: its start backs up dnsmasq's `server` and
     * `noresolv` into `doh_backup_*`, sets `noresolv`, points `server` at its own listeners and
     * restarts dnsmasq; its stop puts them back and restarts dnsmasq again. So the app never
     * writes dhcp. A provider change stops it first (a reload alone would leave the old
     * listener in `server`), then commits, enables and starts it. Leaving it stops and disables
     * it before the uplinks' batch, which is what restores dnsmasq. Nothing starts after a batch
     * or commit that failed. Init scripts get no stdin and their output goes nowhere.
     */
    fun dnsApply(steps: DnsSteps): String {
        require(steps.ops.all { dnsOpAllowed(it) }) { "not a dns line: ${steps.ops}" }
        return buildList {
            if (steps.stopDoh) add("[ -x $DOH_INIT ] && $DOH_INIT stop </dev/null >/dev/null 2>&1")
            if (steps.disableDoh) add("[ -x $DOH_INIT ] && $DOH_INIT disable </dev/null >/dev/null 2>&1")
            if (steps.ops.isNotEmpty()) {
                val commits = listOfNotNull(
                    "network".takeIf { steps.netOps.isNotEmpty() },
                    "https-dns-proxy".takeIf { steps.dohOps.isNotEmpty() },
                )
                add("uci batch && " + commits.joinToString(" && ") { "uci commit $it" })
                add("r=\$?")
            } else {
                add("r=0")
            }
            if (steps.reloadNetwork) add("[ \$r = 0 ] && /etc/init.d/network reload </dev/null >/dev/null 2>&1")
            if (steps.startDoh) add("[ \$r = 0 ] && $DOH_INIT enable </dev/null && $DOH_INIT start </dev/null >/dev/null 2>&1")
            add("exit \$r")
        }.joinToString("; ")
    }

    /** The batch [dnsApply] reads on stdin. */
    fun dnsBatch(ops: List<String>): ByteArray = (ops.joinToString("\n") + "\n").toByteArray()

    /** [dnsApply] as the review shows it, the stdin batch written out as a heredoc. */
    fun dnsApplyShown(steps: DnsSteps): List<String> = buildList {
        if (steps.stopDoh) add("$DOH_INIT stop")
        if (steps.disableDoh) add("$DOH_INIT disable")
        if (steps.ops.isNotEmpty()) {
            add("uci batch <<'EOF'   # on stdin")
            addAll(steps.ops)
            add("EOF")
            if (steps.netOps.isNotEmpty()) add("uci commit network")
            if (steps.dohOps.isNotEmpty()) add("uci commit https-dns-proxy")
        }
        if (steps.reloadNetwork) add("/etc/init.d/network reload")
        if (steps.startDoh) {
            add("$DOH_INIT enable")
            add("$DOH_INIT start")
        }
    }

    /**
     * The lookup test: [name] asked of the router's own dnsmasq, which is what every client
     * asks, timed on the router with /proc/uptime. [name] has to pass the Diagnostics target
     * gate as a hostname ([DiagTarget.check]); it is quoted as well.
     */
    fun dnsLookup(name: String): String {
        val check = DiagTarget.check(name)
        require(check is TargetCheck.Ok && check.kind == TargetKind.HOSTNAME) { "not a hostname: $name" }
        return sectioned(
            listOf(
                "t0" to "cut -d' ' -f1 /proc/uptime",
                "out" to "nslookup '${escapeValue(check.target)}' 127.0.0.1 2>&1; r=\$?",
                "t1" to "cut -d' ' -f1 /proc/uptime",
                "rc" to "echo \$r",
            )
        )
    }

    /** The line the card shows for [dnsLookup]. */
    fun dnsLookupShort(name: String): String = "nslookup $name 127.0.0.1"

    /** The install-consent plan for https-dns-proxy. */
    fun dnsPlan(pkg: String): String {
        require(pkg == Dns.DOH_PACKAGE) { "not the dns package: $pkg" }
        return installPlan(pkg)
    }

    /**
     * Installs https-dns-proxy. OpenWrt's postinst enables and starts a package's service as it
     * installs, so the router is on DNS over HTTPS (Cloudflare and Google, the package's own
     * two instances) once this returns; the re-read shows it.
     */
    fun dnsInstall(pkg: String): String {
        require(pkg == Dns.DOH_PACKAGE) { "not the dns package: $pkg" }
        return "if command -v apk >/dev/null; then apk update >/dev/null 2>&1; apk add $pkg >/dev/null; " +
            "else opkg update >/dev/null 2>&1; opkg install $pkg >/dev/null; fi"
    }

    // -----------------------------------------------------------------------
    // DNS records (LuCI Network › DNS › DNS Records)
    // -----------------------------------------------------------------------

    /**
     * Reads DNS record sections (`domain`, `cname`, `mxhost`, `srvhost`, `dnsrr`), dnsmasq's
     * local-domain options, DHCP reservations/leases (for device picking and known-host checks),
     * the OpenWrt release (DNS-RR requires 24.10+), and uncommitted `dhcp` change count.
     */
    val DNS_RECORDS_STATE: String = sectioned(
        listOf(
            "dhcp" to "uci -q -X show dhcp 2>/dev/null | grep -E " +
                "\"^dhcp\\.[^.=]+=(dnsmasq|domain|cname|mxhost|srvhost|dnsrr|host)\\\$" +
                "|^dhcp\\.[^.=]+\\.(name|ip|mac|cname|target|domain|relay|pref|srv|port|class|weight|rrname|rrnumber|hexdata|expandhosts|local)=\" || true",
            "leases" to "cat /tmp/dhcp.leases 2>/dev/null || true",
            "board" to "$BOARD 2>/dev/null || echo '{}'",
            "changes" to "uci -q changes dhcp 2>/dev/null | wc -l",
        )
    )

    private const val REC_SEC = "(?:[A-Za-z0-9_]{1,64}|@(?:domain|cname|mxhost|srvhost|dnsrr)\\[\\d+])"
    private const val REC_TYPE = "(?:domain|cname|mxhost|srvhost|dnsrr)"
    private const val REC_OPT = "(?:name|ip|cname|target|domain|relay|pref|srv|port|class|weight|rrname|rrnumber|hexdata)"
    private const val REC_DEL_OPT = "(?:pref|class|weight|hexdata)"

    private val DNS_RECORD_OP = Regex(
        "^(?:set dhcp\\.[A-Za-z0-9_]{1,64}=$REC_TYPE" +
            "|set dhcp\\.$REC_SEC\\.$REC_OPT='[^'\\r\\n]{0,1024}'" +
            "|delete dhcp\\.$REC_SEC" +
            "|delete dhcp\\.$REC_SEC\\.$REC_DEL_OPT)$"
    )

    /** A DNS record batch line the whitelist takes. */
    fun dnsRecordOpAllowed(op: String): Boolean = DNS_RECORD_OP.matches(op)

    /**
     * Applies staged DNS record ops from stdin, commits `dhcp`, and restarts dnsmasq only if
     * the batch and commit succeeded.
     */
    fun dnsRecordsApply(ops: List<String>): String {
        require(ops.all { dnsRecordOpAllowed(it) }) { "not a dns record line: $ops" }
        return "uci batch && uci commit dhcp && /etc/init.d/dnsmasq restart </dev/null >/dev/null 2>&1"
    }

    /** The batch [dnsRecordsApply] reads on stdin. */
    fun dnsRecordsBatch(ops: List<String>): ByteArray = (ops.joinToString("\n") + "\n").toByteArray()

    // -----------------------------------------------------------------------
    // Usage history — Clients › Usage (#19)
    // -----------------------------------------------------------------------

    /** nlbwmon's init script. */
    const val NLBW_INIT = "/etc/init.d/nlbwmon"

    /** The database directory, looked up on the router; unset is the init script's default. */
    private const val NLBW_DIR =
        "d=\$(uci -q get '${Usage.SECTION}.database_directory'); [ -n \"\$d\" ] || d=${Usage.RAM_DIR}"

    /** Period files only: eight digits and .db or .db.gz, so nothing else in the directory reaches `-t`. */
    private const val NLBW_FILES = "ls \"\$d\" 2>/dev/null | grep -E '^[0-9]{8}\\.db(\\.gz)?\$' | sort -r"

    /** What the page shows as its command: the per-period read. */
    const val USAGE_READ = "nlbw -c csv -g mac"

    /** One period's read, by its file's date. */
    fun usageReadAt(stamp: Int): String {
        require(stamp in 20000101..30001231) { "not a period date: $stamp" }
        return "$USAGE_READ -t ${Usage.isoDate(stamp)}"
    }

    /**
     * The Usage page's one read. It writes nothing. Whether nlbw is there; uci nlbwmon and what
     * of it isn't committed; procd's instance and its command line; the router's clock and UTC
     * offset (nlbwmon cuts days at 00:00 UTC); the directory, the filesystem df reports for it
     * (tmpfs is RAM) and free space under /etc; then the period files, newest
     * [Usage.MAX_FILES], each with its size; the current period from memory, and each file with
     * `-t`. The date for `-t` comes from the file's own eight-digit name. `nlbw -c list` isn't
     * used: it stops at the first missing period, and lists nothing before the first commit.
     */
    val USAGE_STATE: String = listOf(
        "echo $SECTION bin; command -v nlbw 2>/dev/null || true",
        "echo $SECTION uci; uci -q show nlbwmon || true",
        "echo $SECTION changes; uci -q changes nlbwmon || true",
        "echo $SECTION service; ubus call service list '{\"name\":\"nlbwmon\"}' 2>/dev/null || echo '{}'",
        "echo $SECTION clock; date +'%s %z %Y-%m-%d'",
        NLBW_DIR,
        "echo $SECTION dir; echo \"\$d\"",
        "echo $SECTION fs; df -Pk \"\$d\" 2>/dev/null | tail -n 1",
        "echo $SECTION etc; df -Pk /etc 2>/dev/null | tail -n 1",
        "echo $SECTION count; $NLBW_FILES | wc -l",
        "echo $SECTION files; for f in \$($NLBW_FILES | head -n ${Usage.MAX_FILES}); do echo \"\$f \$(wc -c < \"\$d/\$f\")\"; done",
        "command -v nlbw >/dev/null 2>&1 || exit 0",
        "echo $SECTION now; $USAGE_READ 2>&1",
        "for f in \$($NLBW_FILES | head -n ${Usage.MAX_FILES}); do t=\${f%%.*}; echo \"$SECTION t\$t\"; " +
            "$USAGE_READ -t \"\$(echo \"\$t\" | sed 's/^\\(....\\)\\(..\\)/\\1-\\2-/')\" 2>&1; done",
    ).joinToString("\n")

    /** [usageApply] copied one period file to the new directory. */
    const val USAGE_COPIED = "wrtpulse-usage-copied"

    /** [usageApply] couldn't copy one (or make the new directory), and stopped copying. */
    const val USAGE_COPY_FAILED = "wrtpulse-usage-copy-failed"

    /** After a failed copy [usageApply] put uci's directory back to the old one, where nlbwmon starts again. */
    const val USAGE_ROLLED_BACK = "wrtpulse-usage-rolled-back"

    /**
     * After a failed copy [usageApply] removed what it had copied, but couldn't set uci's directory
     * back or commit it (a full /etc can refuse the commit too): nlbwmon may start in the new one.
     */
    const val USAGE_ROLLBACK_FAILED = "wrtpulse-usage-rollback-failed"

    private val USAGE_OP = Regex(
        "^set nlbwmon\\.@nlbwmon\\[0\\]\\.(" +
            "database_interval='([0-9]{4}-[0-9]{2}-[0-9]{2}/1|1)'|" +
            "database_generations='(${Usage.DAILY_GENERATIONS}|${Usage.MONTHLY_GENERATIONS})'|" +
            "database_directory='(${Usage.FLASH_DIR}|${Usage.RAM_DIR})')$"
    )

    /**
     * What runs after the commit: stop nlbwmon, which on SIGTERM writes the current period to the
     * directory it was started with; wait for it to exit; if the directory changed, copy the
     * period files across, newest first, so the current period goes while there is most room
     * (a file the new directory has already is kept unless the old one is newer); start it
     * again. A failed copy stops the copying: the partial file and the ones this run copied are
     * removed, and uci's directory is set back to the old one and committed, so nlbwmon starts
     * where its files are instead of counting from 0 in a full /etc ([USAGE_ROLLBACK_FAILED] if
     * that set or commit fails too). The old directory is the one
     * the running nlbwmon was given (`-o` in /proc), else uci's before the batch, so nothing
     * about it comes from the phone.
     */
    private val USAGE_RESTART: String = listOf(
        "$NLBW_INIT stop; i=0; while pidof nlbwmon >/dev/null && [ \$i -lt 10 ]; do sleep 1; i=\$((i+1)); done",
        "n=\$(uci -q get '${Usage.SECTION}.database_directory'); [ -n \"\$n\" ] || n=${Usage.RAM_DIR}",
        "if [ \"\$o\" != \"\$n\" ]; then r=0; c=; mkdir -p \"\$n\" || { r=1; echo \"$USAGE_COPY_FAILED \$n\"; }; " +
            "[ \$r = 0 ] && for f in \$(ls \"\$o\" 2>/dev/null | grep -E '^[0-9]{8}\\.db(\\.gz)?\$' | sort -r); do " +
            "if [ -e \"\$n/\$f\" ] && [ ! \"\$o/\$f\" -nt \"\$n/\$f\" ]; then continue; fi; " +
            "if cp -p \"\$o/\$f\" \"\$n/\$f\"; then c=\"\$c \$f\"; echo \"$USAGE_COPIED \$f\"; " +
            "else rm -f \"\$n/\$f\"; echo \"$USAGE_COPY_FAILED \$f\"; r=1; break; fi; done; " +
            "if [ \$r != 0 ]; then for f in \$c; do rm -f \"\$n/\$f\"; done; " +
            "{ uci set '${Usage.SECTION}.database_directory'=\"\$o\" && uci commit nlbwmon && echo \"$USAGE_ROLLED_BACK \$o\"; } || " +
            "echo \"$USAGE_ROLLBACK_FAILED \$o\"; fi; fi",
        "$NLBW_INIT start",
    ).joinToString("; ")

    /** The directory nlbwmon runs with now: its `-o`, else uci's, else the default. */
    private const val USAGE_OLD_DIR =
        "o=; p=\$(pidof nlbwmon); p=\${p%% *}; [ -n \"\$p\" ] && [ -r /proc/\$p/cmdline ] && " +
            "o=\$(tr '\\000' '\\n' < /proc/\$p/cmdline | sed -n '/^-o\$/{n;p;q;}'); " +
            "[ -n \"\$o\" ] || o=\$(uci -q get '${Usage.SECTION}.database_directory'); [ -n \"\$o\" ] || o=${Usage.RAM_DIR}"

    /**
     * The staged switches: the batch, `uci commit nlbwmon`, then [USAGE_RESTART]. [ops] come from
     * [Usage.ops] and are checked line by line: three options, the interval only `1` or a date
     * with `/1`, the generations only 62 or 10, the directory only one of the two constants.
     * The link dropping mid-way doesn't stop it: a stopped nlbwmon must be started again.
     */
    fun usageApply(ops: List<String>): String {
        require(ops.isNotEmpty() && ops.all { USAGE_OP.matches(it) }) { "not a usage switch: $ops" }
        return "trap '' HUP PIPE; $USAGE_OLD_DIR\n" + uciBatch(ops, "nlbwmon", "{ $USAGE_RESTART; }")
    }

    /** What is left of [usageApply] once uci holds its batch but the commit failed. */
    val USAGE_COMMIT: String = "trap '' HUP PIPE; $USAGE_OLD_DIR\nuci commit nlbwmon && { $USAGE_RESTART; }"
}
