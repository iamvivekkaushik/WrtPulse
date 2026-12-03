package com.vivekkaushik.wrtpulse.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnippetSafetyTest {

    private fun reads(vararg commands: String) = commands.forEach {
        assertTrue("should run on a hold without asking: $it", SnippetSafety.readsOnly(it))
    }

    private fun asks(vararg commands: String) = commands.forEach {
        assertFalse("should ask before a hold runs it: $it", SnippetSafety.readsOnly(it))
    }

    /** The pack's two restarts ask; its three reads run on the hold, as before. */
    @Test
    fun `the pack's restarts ask and its reads run`() {
        val asking = Demo.snippets.filterNot { SnippetSafety.readsOnly(it.command) }.map { it.title }
        assertEquals(listOf("Restart Wi-Fi", "Restart dnsmasq"), asking)
    }

    @Test
    fun `programs that only read run whatever their arguments`() {
        reads(
            "uptime",
            "cat /tmp/dhcp.leases",
            "df -h /overlay",
            "free -m",
            "ls -la /etc/config",
            "ps w",
            "top -bn1",
            "ping -c 3 1.1.1.1",
            "nslookup openwrt.org",
            "/bin/cat /proc/loadavg",
            "ifstatus wan",
        )
    }

    @Test
    fun `pipes and lists run when every part reads`() {
        reads(
            "logread | tail -n 50",
            "cat /etc/config/wireless | grep -i ssid",
            "uptime; free; df -h",
            "ls /tmp && cat /tmp/dhcp.leases || echo none",
            "df -h # how full is it",
        )
        asks(
            "cat /tmp/dhcp.leases | tee /tmp/copy",
            "uptime; reboot",
            "ls && rm -rf /tmp/x",
            "free & reboot",
        )
    }

    @Test
    fun `anything it doesn't know asks`() {
        asks(
            "reboot",
            "wifi reload",
            "wifi",
            "rm /tmp/dhcp.leases",
            "kill 1234",
            "killall dnsmasq",
            "sleep 1",
            "sysupgrade -n /tmp/fw.bin",
            "firstboot -y",
            "/root/backup.sh",
            "./cat",
            "busybox cat /tmp/x",
            "sh -c 'uptime'",
            "env",
            "true",
        )
    }

    @Test
    fun `a redirect into a file asks, but not into dev null or another descriptor`() {
        reads(
            "ls /nope 2>/dev/null",
            "cat /tmp/x > /dev/null",
            "logread 2>&1 | grep -i error",
            "cat < /tmp/dhcp.leases",
        )
        asks(
            "echo 1 > /proc/sys/net/ipv4/ip_forward",
            "cat /etc/passwd >> /tmp/x",
            "uptime >/tmp/x",
            "echo x >| /tmp/x",
            "ls &> /tmp/x",
            "cat <> /tmp/x",
            "cat << EOF",
        )
    }

    @Test
    fun `command substitution, subshells and open quotes ask`() {
        asks(
            "echo \$(reboot)",
            "echo \"\$(reboot)\"",
            "echo `reboot`",
            "cat \$(ls)",
            "(reboot)",
            "{ reboot; }",
            "echo 'unterminated",
            "echo \"unterminated",
            "cat <(ls)",
            "echo \$((1+1))",
        )
        // Quoted, it's text: echo prints it.
        reads("echo '\$(reboot)'", "echo 'a > b'", "grep \"a;b\" /tmp/x")
    }

    @Test
    fun `an assignment in front of a program asks`() {
        asks("LD_PRELOAD=/tmp/x.so cat /etc/passwd", "FOO=1")
    }

    @Test
    fun `watch reads when what it watches reads`() {
        reads(
            "watch -n1 'wc -l /proc/net/nf_conntrack'",
            "watch -n 2 \"cat /proc/loadavg\"",
            "watch -t uptime",
        )
        asks("watch 'reboot'", "watch -n1 'cat /x > /tmp/y'", "watch", "watch -d uptime")
    }

    @Test
    fun `init scripts and service read only their status`() {
        reads("/etc/init.d/dnsmasq status", "/etc/init.d/firewall enabled", "service dnsmasq running")
        asks(
            "/etc/init.d/dnsmasq restart",
            "/etc/init.d/network reload",
            "/etc/init.d/firewall disable",
            "/etc/init.d/dnsmasq",
            "service dnsmasq stop",
        )
    }

    @Test
    fun `date reads unless it is handed a time`() {
        reads("date", "date +%s", "date -u", "date -I", "date -Iseconds", "date -d @1700000000 +%F")
        asks("date -s '2026-12-02 10:00'", "date 120210002026", "date --set=now")
    }

    @Test
    fun `logread, dmesg and hostname read unless told to write`() {
        reads("logread", "logread -f", "logread -l 100 -e dropbear", "dmesg", "hostname", "hostname -s")
        asks("logread -F /tmp/log", "logread -r 10.0.0.1 514", "logread -p /var/run/x", "dmesg -c", "hostname newname")
    }

    @Test
    fun `uci reads show, get, changes and export`() {
        reads("uci show wireless", "uci -q get system.@system[0].hostname", "uci changes", "uci -P /var/state show network", "uci export dhcp")
        asks("uci set wireless.radio0.disabled=1", "uci commit", "uci -q delete firewall.x", "uci revert network", "uci", "uci -X")
    }

    @Test
    fun `wg, wifi and iwinfo read only their status`() {
        reads("wg", "wg show", "wg show wg0 latest-handshakes", "wifi status", "iwinfo", "iwinfo wlan0 assoclist")
        asks("wg set wg0 peer x remove", "wg syncconf wg0 /tmp/c", "wifi up", "wifi down", "iwinfo wlan0 scan")
    }

    @Test
    fun `ip reads when it shows or gets`() {
        reads("ip a", "ip -br addr", "ip -4 route show table all", "ip r get 1.1.1.1", "ip -s -s link", "ip neigh", "ip monitor all")
        asks("ip link set br-lan down", "ip route add default via 10.0.0.1", "ip neigh flush all", "ip -batch /tmp/x", "ip", "ip foo")
    }

    /** iproute2 takes a verb by prefix, and for `ip link` it tries `set` before `show`. */
    @Test
    fun `ip's bare s is set for a link, so it asks`() {
        asks("ip link s eth0 down", "ip l s wlan0 up", "ip link s dev eth0 mtu 1400")
    }

    @Test
    fun `nft lists, package tools list`() {
        reads("nft list ruleset", "nft -a list chain inet fw4 input", "apk list -I", "apk info dnsmasq", "opkg list-installed")
        asks("nft flush ruleset", "nft -f /tmp/rules.nft", "nft add rule inet fw4 input drop", "apk add tcpdump", "apk del luci", "opkg install x", "opkg remove x")
    }

    /** The line that runs is the one-line form, so the check reads that form too. */
    @Test
    fun `line breaks are read as the spaces they are sent as`() {
        reads("logread -e dropbear\n| tail -n5\n")
        // Sent as "uptime reboot": one command, uptime, handed "reboot" as an argument.
        reads("uptime\nreboot")
        asks("uptime\n; reboot")
    }

    @Test
    fun `the pack's restarts and a reboot say what they cost`() {
        val wifi = SnippetSafety.cost("wifi reload")
        assertNotNull(wifi)
        assertTrue(wifi!!.contains("this phone too"))
        assertNotNull(SnippetSafety.cost("/etc/init.d/dnsmasq restart"))
        assertNotNull(SnippetSafety.cost("reboot"))
        assertNotNull(SnippetSafety.cost("wifi down"))
        assertNull(SnippetSafety.cost("uci commit"))
        assertNull(SnippetSafety.cost("wifi reload; uptime"))
        assertNull(SnippetSafety.cost("wifi status"))
    }

    @Test
    fun `split takes quotes off and keeps each command's words`() {
        assertEquals(
            listOf(listOf("watch", "-n1", "wc -l /proc/net/nf_conntrack")),
            SnippetSafety.split("watch -n1 'wc -l /proc/net/nf_conntrack'"),
        )
        assertEquals(
            listOf(listOf("logread"), listOf("grep", "a b")),
            SnippetSafety.split("logread 2>&1 | grep \"a b\""),
        )
        assertNull(SnippetSafety.split("ls ;; ls"))
        assertNull(SnippetSafety.split("| ls"))
    }
}
