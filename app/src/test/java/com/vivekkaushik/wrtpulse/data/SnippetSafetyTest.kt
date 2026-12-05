package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.text.en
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
        val asking = Demo.snippets.filterNot { SnippetSafety.readsOnly(it.command) }.map { it.title.en() }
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
        assertTrue(wifi!!.en().contains("this phone too"))
        assertNotNull(SnippetSafety.cost("/etc/init.d/dnsmasq restart"))
        assertNotNull(SnippetSafety.cost("reboot"))
        assertNotNull(SnippetSafety.cost("wifi down"))
        assertNull(SnippetSafety.cost("uci commit"))
        assertEquals(wifi, SnippetSafety.cost("wifi reload; uptime"))
        assertNull(SnippetSafety.cost("wifi status"))
    }

    /** Every command in the line counts, and the worst one is told. */
    @Test
    fun `a cost anywhere in the line is told, the worst one first`() {
        val wifi = SnippetSafety.cost("wifi reload")
        assertEquals(wifi, SnippetSafety.cost("uci set wireless.radio0.channel=36; uci commit wireless; wifi reload"))
        assertEquals(SnippetSafety.cost("reboot"), SnippetSafety.cost("wifi reload; reboot"))
        assertEquals(SnippetSafety.cost("/etc/init.d/dnsmasq restart"), SnippetSafety.cost("service dnsmasq restart"))
        val network = SnippetSafety.cost("/etc/init.d/network restart")
        assertNotNull(network)
        assertEquals(network, SnippetSafety.cost("service network reload"))
        assertEquals(network, SnippetSafety.cost("wifi reload && /etc/init.d/network restart"))
    }

    /**
     * A line the check can't read (a redirect into a file, a substitution) always asks, and its
     * cost is still told: the line is read loosely for that alone.
     */
    @Test
    fun `a line the check can't read still says what it costs`() {
        val wifi = SnippetSafety.cost("wifi reload")
        val reboot = SnippetSafety.cost("reboot")
        asks("wifi reload >/tmp/wifi.log", "echo \$(date) >>/tmp/reboots; reboot")
        assertEquals(wifi, SnippetSafety.cost("wifi reload >/tmp/wifi.log"))
        assertEquals(wifi, SnippetSafety.cost("wifi reload 2>&1 >>/tmp/wifi.log"))
        assertEquals(reboot, SnippetSafety.cost("echo \$(date) >>/tmp/reboots; reboot"))
        assertEquals(reboot, SnippetSafety.cost("(sleep 10; reboot) &"))
        assertEquals(reboot, SnippetSafety.cost("echo `reboot`"))
        assertEquals(
            SnippetSafety.cost("/etc/init.d/network restart"),
            SnippetSafety.cost(">/tmp/net.log /etc/init.d/network restart"),
        )
        assertNull(SnippetSafety.cost("uptime >/tmp/x"))
        assertNull(SnippetSafety.cost("echo 'reboot' >/tmp/x"))
        assertNull(SnippetSafety.cost("echo \"wifi reload; reboot\" >/tmp/x"))
        // The key may go to a file here, so it isn't said to reach the screen.
        assertNull(SnippetSafety.cost("wg showconf wg0 >/tmp/wg.conf"))
        // No command at all: no cost, and nothing thrown.
        listOf(">/tmp/x", ";", "x; >/tmp/y", "|", "`", "(", ")", "echo 'open", "echo \"open\\").forEach {
            assertNull(it, SnippetSafety.cost(it))
        }
    }

    /** A redirect's target that the shell would unquote or expand before opening it asks. */
    @Test
    fun `a redirect target the shell would rewrite asks`() {
        asks(
            "cat <`reboot`",
            "cat <'/tmp/my file'; reboot #'",
            "cat <\$HOME/notes",
            "cat <\"/tmp/x\"",
            "cat /x >\"/dev/null\"",
        )
    }

    /** ash ends a word only at a plain space here (tabs and line breaks are spaces by then). */
    @Test
    fun `a space that isn't a plain one asks`() {
        asks("echo hi\u00a0#; reboot", "cat /x >/dev/null\u00a0x", "ls\u2003/tmp")
        reads("echo 'a\u00a0b'")
    }

    /** `$'…'` has quoting rules of its own: `\'` inside it doesn't close it. */
    @Test
    fun `dollar single quotes ask`() {
        asks("echo \$'\\'' ; reboot #'", "echo \$'a'")
    }

    /** After `>&` only a descriptor or `-`: any other word is a file both streams go to. */
    @Test
    fun `a file after an ampersand redirect asks`() {
        asks("uptime >&2#; reboot", "echo x >&10-default.conf", "uptime >&2x", "ls >& /tmp/x")
        reads("logread 2>&1 | grep -i error", "ls >&2", "ls 2>&-", "ls >& 2")
    }

    /** Named in full, a program or init script counts only right inside its directory. */
    @Test
    fun `a path that climbs out of its directory asks`() {
        asks(
            "/etc/init.d/../../tmp/x status",
            "/bin/../tmp/cat /x",
            "/usr/bin/../../root/bin/cat /x",
            "service ../../tmp/x status",
            "/etc/init.d/sub/x status",
            "/bin//cat /x",
            "/etc/init.d/* status",
        )
        reads("/usr/bin/cat /x", "/sbin/ifstatus wan", "/etc/init.d/dnsmasq status", "service firewall enabled")
    }

    /** Quoted or escaped, digits before an arrow are an argument to ash, not a descriptor. */
    @Test
    fun `quoted digits before a redirect stay an argument`() {
        asks("hostname '1234'</dev/null", "hostname \"1234\">/dev/null", "hostname \\1234</dev/null")
        reads("hostname 2>/dev/null", "ls 2>/dev/null")
    }

    /**
     * Before an arrow, busybox 1.36's ash takes at most 9 digits as a descriptor (a longer run
     * is an argument), and 1.37 takes any run as one. The two read the line differently.
     */
    @Test
    fun `ten or more digits before a redirect ask`() {
        asks(
            "date 0101120026>/dev/null",
            "hostname 1234567890>/dev/null",
            "ls 1234567890>/dev/null",
            "cat 12345678901234567890</tmp/x",
        )
        reads("ls 123456789>/dev/null", "cat 123456789</tmp/x")
    }

    /**
     * After `>&`, busybox 1.36's ash keeps a digit run that is no valid descriptor (too big
     * for an int) as a file name and writes both streams to it; 1.37 refuses the line. Up to 9
     * digits is a descriptor to both, so only that many run on a hold.
     */
    @Test
    fun `ten or more digits after an ampersand redirect ask`() {
        asks("uptime >&3000000000", "uptime >&12345678901", "uptime >&1234567890")
        reads("ls >&123456789")
    }

    /** ash's digits are 0 to 9: any other digit is a letter of a word, not a descriptor. */
    @Test
    fun `only ascii digits name a descriptor`() {
        asks("hostname \uff12>/dev/null", "hostname \u0661\u0662</dev/null", "uptime >&\uff12")
    }

    /** nft reads all its arguments as one script, where `;` ends a command. */
    @Test
    fun `nft with a second command in its arguments asks`() {
        asks("nft list ruleset \\; flush ruleset", "nft list table inet fw4 '; flush ruleset'", "nft list ruleset '{'")
        reads("nft list ruleset")
    }

    /** iwinfo picks a command by its first letter, so a short `s` would scan. */
    @Test
    fun `iwinfo reads only its report words`() {
        asks("iwinfo wlan0 s", "iwinfo wlan0 sc", "iwinfo wlan0 info scan", "iwinfo wlan0")
        reads("iwinfo", "iwinfo wlan0 info", "iwinfo phy0-ap0 assoclist", "iwinfo wlan0 freqlist txpowerlist")
    }

    /** They only read, but print a secret: the hold asks before it goes on screen, and says why. */
    @Test
    fun `wg asks before it prints a key`() {
        asks("wg showconf wg0", "wg show wg0 private-key", "wg show all dump", "wg show wg0 preshared-keys")
        reads("wg", "wg show", "wg show wg0", "wg show wg0 latest-handshakes")
        assertTrue(SnippetSafety.cost("wg showconf wg0")!!.en().contains("private key"))
        assertNull(SnippetSafety.cost("wg set wg0 peer x remove"))
    }

    /** The shell would wait at its `>` prompt for the rest of the command. */
    @Test
    fun `a line ending on a pipe or a list operator asks`() {
        asks("logread |", "ls /tmp &&", "ls /tmp ||", "logread | # the rest later")
        reads("uptime &", "uptime;")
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
