package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DnsTest {

    private fun sectioned(vararg parts: Pair<String, String>) =
        parts.joinToString("") { (name, body) -> "${Commands.SECTION} $name\n$body\n" }

    private val dump = """{"interface":[
 {"interface":"lan","up":true,"proto":"static","l3_device":"br-lan","ipv4-address":[{"address":"192.168.2.1","mask":24}]},
 {"interface":"wan","up":true,"proto":"pppoe","l3_device":"pppoe-wan","ipv4-address":[{"address":"82.44.19.7","mask":32}],
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"100.64.0.1"}],"dns-server":["194.168.4.100","194.168.8.100"]},
 {"interface":"wan6","up":true,"proto":"dhcpv6","l3_device":"pppoe-wan","dns-server":["2a02:8000::1"]}
]}"""

    private val fw = "firewall.cfg03dc81=zone\nfirewall.cfg03dc81.name='wan'\nfirewall.cfg03dc81.network='wan' 'wan6'"

    /** The router as `uci show` and the resolv file print it, an ISP uplink and no proxy. */
    private fun ispRead(
        net: String = """
            network.loopback=interface
            network.loopback.proto='static'
            network.lan=interface
            network.lan.proto='static'
            network.wan=interface
            network.wan.proto='pppoe'
            network.wan6=interface
            network.wan6.proto='dhcpv6'
        """.trimIndent(),
        dhcp: String = "dhcp.cfg01411c=dnsmasq\ndhcp.cfg01411c.resolvfile='/tmp/resolv.conf.d/resolv.conf.auto'",
        resolv: String = "# file /tmp/resolv.conf.d/resolv.conf.auto\n# Interface wan\nnameserver 194.168.4.100\nnameserver 194.168.8.100\n# Interface wan6\nnameserver 2a02:8000::1",
        pkg: String = "",
        pids: String = "",
        boot: String = "",
        hdp: String = "",
        changes: String = "0",
    ) = sectioned(
        "pkg" to pkg, "pids" to pids, "boot" to boot, "hdp" to hdp, "net" to net, "dhcp" to dhcp,
        "resolv" to resolv, "changes" to changes, "dump" to dump, "fw" to fw,
    )

    private val hdpDefault = """
        https-dns-proxy.config=main
        https-dns-proxy.config.dnsmasq_config_update='*'
        https-dns-proxy.config.force_dns='1'
        https-dns-proxy.config.listen_addr='127.0.0.1'
        https-dns-proxy.cfg026a8b=https-dns-proxy
        https-dns-proxy.cfg026a8b.bootstrap_dns='1.1.1.1,1.0.0.1,2606:4700:4700::1111,2606:4700:4700::1001'
        https-dns-proxy.cfg026a8b.resolver_url='https://cloudflare-dns.com/dns-query'
        https-dns-proxy.cfg026a8b.listen_port='5053'
        https-dns-proxy.cfg036a8b=https-dns-proxy
        https-dns-proxy.cfg036a8b.bootstrap_dns='8.8.8.8,8.8.4.4,2001:4860:4860::8888,2001:4860:4860::8844'
        https-dns-proxy.cfg036a8b.resolver_url='https://dns.google/dns-query'
        https-dns-proxy.cfg036a8b.listen_port='5054'
    """.trimIndent()

    // ---- reading ----

    @Test
    fun `an ISP uplink reads as ISP, its resolvers attributed to the interface`() {
        val s = Dns.state(ispRead())
        assertEquals(DnsMode.ISP, Dns.savedMode(s))
        assertEquals(listOf("wan", "wan6"), Dns.targets(s).map { it.name })
        assertEquals("wan", Dns.primary(s)?.name)
        val (tag, rows) = Dns.answering(s)
        assertEquals("FROM ISP", tag.en())
        assertEquals(
            listOf(
                DnsAnswerer("194.168.4.100", "pppoe-wan", UiText.verbatim("peerdns"), DnsAnswerer.Kind.PEERDNS),
                DnsAnswerer("194.168.8.100", "pppoe-wan", UiText.verbatim("peerdns"), DnsAnswerer.Kind.PEERDNS),
                DnsAnswerer("2a02:8000::1", "pppoe-wan", UiText.verbatim("peerdns"), DnsAnswerer.Kind.PEERDNS),
            ),
            rows,
        )
        assertEquals("/tmp/resolv.conf.d/resolv.conf.auto", s.resolvFile)
        assertEquals("from the ISP", Dns.hubSummary(s).en())
        assertEquals(emptyList<UiText>(), Dns.health(s))
    }

    @Test
    fun `peerdns 0 with a list reads as Custom, matched to its preset`() {
        val s = Dns.state(
            ispRead(
                net = "network.wan=interface\nnetwork.wan.proto='dhcp'\nnetwork.wan.peerdns='0'\nnetwork.wan.dns='9.9.9.9' '149.112.112.112'",
                resolv = "# file /tmp/resolv.conf.auto\n# Interface wan\nnameserver 9.9.9.9\nnameserver 149.112.112.112",
            )
        )
        val d = Dns.saved(s)
        assertEquals(DnsMode.CUSTOM, d.mode)
        assertEquals("9.9.9.9", d.primary)
        assertEquals("149.112.112.112", d.secondary)
        assertEquals(DnsPreset.QUAD9, Dns.presetOf(d))
        assertEquals("CUSTOM", Dns.answering(s).first.en())
        assertEquals("Quad9 · custom", Dns.hubSummary(s).en())
    }

    @Test
    fun `a dns list typed as one space-separated value still splits`() {
        val s = Dns.state(ispRead(net = "network.wan=interface\nnetwork.wan.proto='dhcp'\nnetwork.wan.peerdns='0'\nnetwork.wan.dns='1.1.1.1 1.0.0.1'"))
        assertEquals(listOf("1.1.1.1", "1.0.0.1"), Dns.primary(s)?.dns)
    }

    @Test
    fun `https-dns-proxy running with dnsmasq pointed at it reads as DNS over HTTPS`() {
        val s = Dns.state(
            ispRead(
                pkg = "present 2026.05.06-r1", pids = "2211 2210", boot = "enabled", hdp = hdpDefault,
                dhcp = """
                    dhcp.cfg01411c=dnsmasq
                    dhcp.cfg01411c.noresolv='1'
                    dhcp.cfg01411c.server='/mask.icloud.com/' '/use-application-dns.net/' '127.0.0.1#5053' '127.0.0.1#5054'
                    dhcp.cfg01411c.doh_server='/mask.icloud.com/' '/use-application-dns.net/' '127.0.0.1#5053' '127.0.0.1#5054'
                    dhcp.cfg01411c.doh_backup_server=''
                    dhcp.cfg01411c.doh_backup_noresolv='-1'
                """.trimIndent(),
            )
        )
        assertEquals(DnsMode.DOH, Dns.savedMode(s))
        assertEquals("2026.05.06-r1", s.dohVersion)
        assertEquals(2, s.dohRunning)
        assertEquals(listOf("127.0.0.1#5053", "127.0.0.1#5054"), s.dohEntries)
        val (tag, rows) = Dns.answering(s)
        assertEquals("OVER HTTPS", tag.en())
        assertEquals(listOf("cloudflare-dns.com", "dns.google"), rows.map { it.source.en() })
        // Two instances are no one preset; picking Cloudflare stages it alone.
        assertNull(Dns.saved(s).doh)
        assertTrue(s.main!!.managedByDoh)
        assertEquals(emptyList<String>(), s.main!!.backupServers)
        assertEquals("over HTTPS · Cloudflare + Google", Dns.hubSummary(s).en())
        val alone = Dns.steps(s, Dns.withPreset(Dns.saved(s), DnsPreset.CLOUDFLARE))
        assertEquals(listOf("delete https-dns-proxy.cfg036a8b"), alone.ops)
        assertTrue(alone.stopDoh && alone.startDoh)
        assertEquals(emptyList<UiText>(), Dns.health(s))
    }

    @Test
    fun `dnsmasq still pointed at a proxy that isn't running is said`() {
        val s = Dns.state(
            ispRead(
                pkg = "present 2026.05.06-r1", hdp = hdpDefault,
                dhcp = "dhcp.cfg01411c=dnsmasq\ndhcp.cfg01411c.noresolv='1'\ndhcp.cfg01411c.server='127.0.0.1#5053'\ndhcp.cfg01411c.doh_server='127.0.0.1#5053'",
            )
        )
        assertEquals(DnsMode.DOH, Dns.savedMode(s))
        assertTrue(Dns.health(s).single().en().contains("isn't running"))
    }

    @Test
    fun `noresolv set outside the app reads as dnsmasq's own, and ISP or Custom are refused`() {
        val s = Dns.state(ispRead(dhcp = "dhcp.cfg01411c=dnsmasq\ndhcp.cfg01411c.noresolv='1'\ndhcp.cfg01411c.server='1.1.1.1' '/lan/'"))
        assertEquals(DnsMode.OTHER, Dns.savedMode(s))
        val (tag, rows) = Dns.answering(s)
        assertEquals("DNSMASQ", tag.en())
        assertEquals(listOf("1.1.1.1"), rows.map { it.address })
        val custom = Dns.withPreset(Dns.saved(s), DnsPreset.QUAD9)
        assertTrue(Dns.problems(s, custom).any { it.en().contains("noresolv") })
    }

    // ---- staging ----

    @Test
    fun `Custom writes peerdns 0 on every uplink and the list on the IPv4 ones`() {
        val s = Dns.state(ispRead())
        val d = Dns.withPreset(Dns.saved(s), DnsPreset.QUAD9)
        assertEquals(DnsMode.CUSTOM, d.mode)
        val steps = Dns.steps(s, d)
        assertEquals(
            listOf(
                "set network.wan.peerdns='0'",
                "add_list network.wan.dns='9.9.9.9'",
                "add_list network.wan.dns='149.112.112.112'",
                "set network.wan6.peerdns='0'",
            ),
            steps.ops,
        )
        assertFalse(steps.stopDoh || steps.startDoh || steps.disableDoh)
        assertEquals(4, steps.count)
        assertEquals(emptyList<UiText>(), Dns.problems(s, d))
        steps.ops.forEach { assertTrue(it, Commands.dnsOpAllowed(it)) }
    }

    @Test
    fun `back to the ISP deletes only what is set, and a static uplink keeps its list`() {
        val s = Dns.state(
            ispRead(
                net = "network.wan=interface\nnetwork.wan.proto='pppoe'\nnetwork.wan.peerdns='0'\nnetwork.wan.dns='9.9.9.9'\n" +
                    "network.wanb=interface\nnetwork.wanb.proto='static'\nnetwork.wanb.dns='1.1.1.1'\n" +
                    "network.wan6=interface\nnetwork.wan6.proto='dhcpv6'\nnetwork.wan6.peerdns='0'",
            ).replace("network='wan' 'wan6'", "network='wan' 'wanb' 'wan6'")
        )
        val d = Dns.saved(s).copy(mode = DnsMode.ISP)
        assertEquals(
            listOf("delete network.wan.peerdns", "delete network.wan.dns", "delete network.wan6.peerdns"),
            Dns.steps(s, d).ops,
        )
    }

    @Test
    fun `an unchanged draft has nothing to apply`() {
        val s = Dns.state(ispRead())
        assertTrue(Dns.steps(s, Dns.saved(s)).isEmpty)
        // Custom with no server stages peerdns '0' but can't be applied.
        val empty = Dns.saved(s).copy(mode = DnsMode.CUSTOM)
        assertTrue(Dns.problems(s, empty).map { it.en() }.contains("Enter a primary server."))
    }

    @Test
    fun `DNS over HTTPS sets the first instance, deletes the rest, and starts the proxy`() {
        val s = Dns.state(ispRead(pkg = "present 2026.05.06-r1", hdp = hdpDefault))
        assertEquals(DnsMode.ISP, Dns.savedMode(s))
        val d = Dns.saved(s).copy(mode = DnsMode.DOH, doh = DnsPreset.QUAD9)
        val steps = Dns.steps(s, d)
        assertEquals(
            listOf(
                "set https-dns-proxy.cfg026a8b.resolver_url='https://dns.quad9.net/dns-query'",
                "set https-dns-proxy.cfg026a8b.bootstrap_dns='9.9.9.9,149.112.112.112,2620:fe::fe,2620:fe::9'",
                "delete https-dns-proxy.cfg036a8b",
            ),
            steps.ops,
        )
        assertTrue(steps.startDoh)
        assertFalse(steps.stopDoh)
        assertFalse(steps.reloadNetwork)
        steps.ops.forEach { assertTrue(it, Commands.dnsOpAllowed(it)) }
        val cmd = Commands.dnsApply(steps)
        assertEquals(
            "uci batch && uci commit https-dns-proxy; r=\$?; " +
                "[ \$r = 0 ] && /etc/init.d/https-dns-proxy enable </dev/null && /etc/init.d/https-dns-proxy start </dev/null >/dev/null 2>&1; exit \$r",
            cmd,
        )
    }

    @Test
    fun `a provider change stops the proxy before the batch, so dnsmasq loses the old listener`() {
        val s = Dns.state(
            ispRead(
                pkg = "present 2026.05.06-r1", pids = "2211", boot = "enabled",
                hdp = hdpDefault.lines().filter { !it.contains("cfg036a8b") }.joinToString("\n"),
                dhcp = "dhcp.cfg01411c=dnsmasq\ndhcp.cfg01411c.noresolv='1'\ndhcp.cfg01411c.server='127.0.0.1#5053'\ndhcp.cfg01411c.doh_server='127.0.0.1#5053'",
            )
        )
        val d = Dns.withPreset(Dns.saved(s), DnsPreset.GOOGLE)
        val steps = Dns.steps(s, d)
        assertTrue(steps.stopDoh && steps.startDoh && !steps.disableDoh)
        val cmd = Commands.dnsApply(steps)
        assertTrue(cmd, cmd.startsWith("[ -x /etc/init.d/https-dns-proxy ] && /etc/init.d/https-dns-proxy stop </dev/null"))
        assertTrue(cmd.indexOf("stop") < cmd.indexOf("uci batch"))
        assertTrue(cmd.indexOf("uci batch") < cmd.indexOf(" start "))
    }

    @Test
    fun `leaving DNS over HTTPS stops and disables the proxy and never writes dhcp`() {
        val s = Dns.state(
            ispRead(
                pkg = "present 2026.05.06-r1", pids = "2211", boot = "enabled", hdp = hdpDefault,
                dhcp = "dhcp.cfg01411c=dnsmasq\ndhcp.cfg01411c.noresolv='1'\ndhcp.cfg01411c.server='127.0.0.1#5053'\n" +
                    "dhcp.cfg01411c.doh_server='127.0.0.1#5053'\ndhcp.cfg01411c.doh_backup_noresolv='-1'",
            )
        )
        val back = Dns.saved(s).copy(mode = DnsMode.ISP)
        val steps = Dns.steps(s, back)
        assertTrue(steps.stopDoh && steps.disableDoh && !steps.startDoh)
        assertEquals(emptyList<String>(), steps.ops)
        assertEquals(1, steps.count)
        val cmd = Commands.dnsApply(steps)
        assertFalse(cmd, cmd.contains("dhcp"))
        assertFalse(cmd, cmd.contains("uci batch"))
        assertEquals(
            listOf("/etc/init.d/https-dns-proxy stop", "/etc/init.d/https-dns-proxy disable"),
            Commands.dnsApplyShown(steps),
        )
        // Custom from DNS over HTTPS: stop, disable, then the uplinks' batch and a network reload.
        val custom = Dns.withPreset(back, DnsPreset.CLOUDFLARE)
        val c = Commands.dnsApply(Dns.steps(s, custom))
        assertTrue(c, c.indexOf("disable") < c.indexOf("uci batch") && c.indexOf("uci commit network") < c.indexOf("network reload"))
    }

    @Test
    fun `NextDNS needs a profile ID, and the ID goes into the URL`() {
        val s = Dns.state(ispRead(pkg = "present 1", hdp = hdpDefault))
        val d = Dns.saved(s).copy(mode = DnsMode.DOH, doh = DnsPreset.NEXTDNS)
        assertTrue(Dns.problems(s, d).any { it.en().contains("NextDNS") })
        val ok = d.copy(nextDnsId = "abc123")
        assertEquals(emptyList<UiText>(), Dns.problems(s, ok))
        assertEquals("https://dns.nextdns.io/abc123", Dns.dohTarget(ok)?.first)
        assertEquals(DnsPreset.NEXTDNS to "abc123", DnsPreset.ofUrl("https://dns.nextdns.io/abc123"))
        Dns.steps(s, ok).ops.forEach { assertTrue(it, Commands.dnsOpAllowed(it)) }
    }

    @Test
    fun `DNS over HTTPS without the package is refused`() {
        val s = Dns.state(ispRead())
        val d = Dns.saved(s).copy(mode = DnsMode.DOH, doh = DnsPreset.QUAD9)
        assertTrue(Dns.problems(s, d).any { it.en().contains(Dns.DOH_PACKAGE) })
    }

    // ---- what a shell could be handed ----

    @Test
    fun `server fields take address literals and nothing else`() {
        listOf("9.9.9.9", "149.112.112.112", "2620:fe::fe", "::ffff:1.2.3.4").forEach { assertTrue(it, Dns.validServer(it)) }
        listOf(
            "", " 9.9.9.9", "9.9.9.9 ", "9.9.9", "9.9.9.9.9", "010.1.1.1", "256.1.1.1", "1.1.1.1#53", "dns.google",
            "1.1.1.1'; reboot; '", "1.1.1.1 8.8.8.8", "-1.1.1.1", "1.1.1.1\nset network.lan.proto=none", "\$(reboot)",
            "2620:fe::fe%eth0", "`id`",
        ).forEach { assertFalse(it, Dns.validServer(it)) }
        assertTrue(Dns.loopback("127.0.0.1"))
        assertTrue(Dns.loopback("::1"))
    }

    @Test
    fun `a hostile server never reaches the batch`() {
        val s = Dns.state(ispRead())
        val evil = Dns.saved(s).copy(mode = DnsMode.CUSTOM, primary = "1.1.1.1'\nset network.lan.proto='none")
        assertTrue(Dns.problems(s, evil).isNotEmpty())
        val steps = Dns.steps(s, evil)
        assertFalse(steps.ops.all { Commands.dnsOpAllowed(it) })
        try {
            Commands.dnsApply(steps)
            fail("a line outside the whitelist was accepted")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `the whitelist takes only the lines the page writes`() {
        listOf(
            "set network.wan.peerdns='0'",
            "delete network.wan.peerdns",
            "delete network.wan.dns",
            "add_list network.wan.dns='2620:fe::fe'",
            "add https-dns-proxy https-dns-proxy",
            "set https-dns-proxy.@https-dns-proxy[-1].resolver_url='https://dns.quad9.net/dns-query'",
            "set https-dns-proxy.cfg026a8b.bootstrap_dns='9.9.9.9,149.112.112.112'",
            "delete https-dns-proxy.cfg036a8b",
        ).forEach { assertTrue(it, Commands.dnsOpAllowed(it)) }
        listOf(
            "set network.wan.peerdns='1'",
            "set network.wan.proto='none'",
            "delete network.wan",
            "delete https-dns-proxy.config",
            "add_list network.wan.dns='1.1.1.1'; reboot",
            "add_list network.wan.dns='\$(reboot)'",
            "set https-dns-proxy.x.resolver_url='http://evil/'",
            "set https-dns-proxy.x.resolver_url='https://a.b/'\$(id)''",
            "set dhcp.@dnsmasq[0].noresolv='1'",
            "set network.wan;reboot.peerdns='0'",
        ).forEach { assertFalse(it, Commands.dnsOpAllowed(it)) }
    }

    @Test
    fun `NextDNS IDs are letters and digits`() {
        assertTrue(Dns.validNextDnsId("abc123"))
        listOf("", "abc", "abc/../x", "abc'", "ab c12", "abc123?x=1", "a".repeat(33)).forEach { assertFalse(it, Dns.validNextDnsId(it)) }
        assertNull(DnsPreset.ofUrl("https://dns.nextdns.io/abc'1"))
    }

    @Test
    fun `the lookup takes a hostname through the Diagnostics gate, quoted`() {
        val cmd = Commands.dnsLookup("openwrt.org")
        assertTrue(cmd, cmd.contains("nslookup 'openwrt.org' 127.0.0.1 2>&1"))
        listOf("; reboot", "-type=any", "a b", "\$(id)", "1.1.1.1", "2620:fe::fe", "x'y", "").forEach { bad ->
            try {
                Commands.dnsLookup(bad)
                fail("accepted $bad")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun `install and plan take only https-dns-proxy`() {
        assertTrue(Commands.dnsInstall(Dns.DOH_PACKAGE).contains("opkg install https-dns-proxy"))
        listOf("https-dns-proxy; reboot", "luci-app-https-dns-proxy", "").forEach { bad ->
            try {
                Commands.dnsInstall(bad)
                fail("accepted $bad")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }

    // ---- the lookup's output ----

    private fun lookupOut(out: String, t0: String = "1000.10", t1: String = "1000.41", rc: String = "0") =
        sectioned("t0" to t0, "out" to out, "t1" to t1, "rc" to rc)

    @Test
    fun `busybox's answer, not the server it asked`() {
        val r = Dns.lookup(
            "openwrt.org",
            lookupOut(
                "Server:\t\t127.0.0.1\nAddress:\t127.0.0.1:53\n\nNon-authoritative answer:\nName:\topenwrt.org\nAddress: 64.226.122.113\n\n" +
                    "Non-authoritative answer:\nName:\topenwrt.org\nAddress: 2a03:b0c0:3:d0::1af1:1\n"
            ),
        )
        assertTrue(r.ok)
        assertEquals(listOf("64.226.122.113", "2a03:b0c0:3:d0::1af1:1"), r.addresses)
        assertEquals(310, r.ms)
        assertEquals("the router answered 64.226.122.113 (+1) · 310 ms", Dns.lookupLine(r).en())
    }

    @Test
    fun `an AAAA answer printed first still puts IPv4 first, as the home router's busybox does`() {
        val r = Dns.lookup(
            "openwrt.org",
            lookupOut(
                "Server:\t\t127.0.0.1\nAddress:\t127.0.0.1:53\n\nNon-authoritative answer:\nName:\topenwrt.org\nAddress: 2a03:b0c0:3:d0::1a51:c001\n\n" +
                    "Non-authoritative answer:\nName:\topenwrt.org\nAddress: 64.226.122.113\n"
            ),
        )
        assertEquals(listOf("64.226.122.113", "2a03:b0c0:3:d0::1a51:c001"), r.addresses)
    }

    @Test
    fun `the old applet's numbered lines`() {
        val r = Dns.lookup(
            "openwrt.org",
            lookupOut("Server:    127.0.0.1\nAddress 1: 127.0.0.1 localhost\n\nName:      openwrt.org\nAddress 1: 64.226.122.113 openwrt.org\n", t1 = "1000.10"),
        )
        assertEquals(listOf("64.226.122.113"), r.addresses)
        assertEquals("the router answered 64.226.122.113 · under 10 ms, from dnsmasq's cache", Dns.lookupLine(r).en())
    }

    @Test
    fun `an IPv4-only name still answers when AAAA has none`() {
        val r = Dns.lookup(
            "example.org",
            lookupOut("Server:\t\t127.0.0.1\nAddress:\t127.0.0.1:53\n\nNon-authoritative answer:\nName:\texample.org\nAddress: 93.184.215.14\n\n*** Can't find example.org: No answer\n"),
        )
        assertTrue(r.ok)
    }

    @Test
    fun `failures say why`() {
        val nx = Dns.lookup("nope.invalid", lookupOut("Server:\t\t127.0.0.1\nAddress:\t127.0.0.1:53\n\n** server can't find nope.invalid: NXDOMAIN\n", rc = "1"))
        assertFalse(nx.ok)
        assertEquals("no such name: nope.invalid (NXDOMAIN)", nx.error?.en())
        val timeout = Dns.lookup("openwrt.org", lookupOut(";; connection timed out; no servers could be reached\n", rc = "1"))
        assertEquals("no answer: dnsmasq's servers didn't reply in time", timeout.error?.en())
        val fail = Dns.lookup("openwrt.org", lookupOut("Server:\t\t127.0.0.1\nAddress:\t127.0.0.1:53\n\n** server can't find openwrt.org: SERVFAIL\n", rc = "1"))
        assertEquals("the servers failed to answer (SERVFAIL)", fail.error?.en())
        assertTrue(Dns.lookupLine(fail).en().startsWith("lookup failed"))
    }

    // ---- reading back ----

    @Test
    fun `missing names what the router doesn't show yet`() {
        val s = Dns.state(ispRead())
        val d = Dns.withPreset(Dns.saved(s), DnsPreset.QUAD9)
        assertTrue(Dns.missing(s, d).any { it.en().contains("set network.wan.peerdns='0'") })
        val after = Dns.state(
            ispRead(
                net = "network.wan=interface\nnetwork.wan.proto='pppoe'\nnetwork.wan.peerdns='0'\nnetwork.wan.dns='9.9.9.9' '149.112.112.112'\n" +
                    "network.wan6=interface\nnetwork.wan6.proto='dhcpv6'\nnetwork.wan6.peerdns='0'",
                resolv = "# file /tmp/resolv.conf.d/resolv.conf.auto\n# Interface wan\nnameserver 9.9.9.9\nnameserver 149.112.112.112",
            )
        )
        assertEquals(emptyList<UiText>(), Dns.missing(after, d))
        // uci holds it, but netifd hasn't rewritten the resolv file yet.
        val early = Dns.state(
            ispRead(
                net = "network.wan=interface\nnetwork.wan.proto='pppoe'\nnetwork.wan.peerdns='0'\nnetwork.wan.dns='9.9.9.9' '149.112.112.112'\n" +
                    "network.wan6=interface\nnetwork.wan6.proto='dhcpv6'\nnetwork.wan6.peerdns='0'",
            )
        )
        assertTrue(Dns.missing(early, d).single().en().contains("doesn't list 9.9.9.9"))
    }

    @Test
    fun `uncommitted lines count only in the packages Apply commits`() {
        val s = Dns.state(ispRead(changes = "network 0\nhttps-dns-proxy 0\ndhcp 2"))
        assertEquals(mapOf("network" to 0, "https-dns-proxy" to 0, "dhcp" to 2), s.uncommittedIn)
        assertEquals(2, s.uncommitted)
        val d = Dns.withPreset(Dns.saved(s), DnsPreset.QUAD9)
        val steps = Dns.steps(s, d)
        assertEquals(setOf("network"), steps.commits)
        assertFalse(Dns.missing(s, d, steps.commits).any { it.en().contains("uncommitted") })
        assertTrue(Dns.missing(s, d).any { it.en().contains("uci still lists 2 uncommitted lines in dhcp") })
        // A network line left over is one the commit should have written.
        val left = Dns.state(ispRead(changes = "network 1\nhttps-dns-proxy 0\ndhcp 0"))
        assertTrue(Dns.missing(left, d, steps.commits).any { it.en() == "uci still lists 1 uncommitted line in network" })
        // An older read's bare count belongs to no one package, and counts.
        assertEquals(3, Dns.state(ispRead(changes = "3")).uncommitted)
        // A package whose count is 0 isn't named.
        val proxy = Dns.state(ispRead(changes = "network 0\nhttps-dns-proxy 1\ndhcp 0"))
        val both = setOf("network", "https-dns-proxy")
        assertTrue(Dns.missing(proxy, d, both).any { it.en() == "uci still lists 1 uncommitted line in https-dns-proxy" })
    }

    @Test
    fun `starting or stopping the proxy also commits dhcp, through its init script`() {
        val net = listOf("set network.wan.peerdns='0'")
        val doh = listOf("set https-dns-proxy.cfg01.resolver_url='https://dns.quad9.net/dns-query'")
        assertEquals(setOf("network"), DnsSteps(net, emptyList(), false, false, false).writes)
        assertEquals(setOf("network", "dhcp"), DnsSteps(net, emptyList(), stopDoh = true, startDoh = false, disableDoh = true).writes)
        assertEquals(setOf("https-dns-proxy", "dhcp"), DnsSteps(emptyList(), doh, stopDoh = false, startDoh = true, disableDoh = false).writes)
        assertEquals(setOf("https-dns-proxy"), DnsSteps(emptyList(), doh, false, false, false).commits)
    }

    @Test
    fun `the read counts uncommitted lines per package`() {
        assertTrue(Commands.DNS_STATE.contains("for p in network https-dns-proxy dhcp; do echo \"\$p \$(uci -q changes \$p | wc -l)\"; done"))
    }

    @Test
    fun `an unchanged DNS over HTTPS draft starts a proxy that isn't running or isn't enabled`() {
        val one = "https-dns-proxy.config=main\nhttps-dns-proxy.config.dnsmasq_config_update='*'\n" +
            "https-dns-proxy.cfg026a8b=https-dns-proxy\n" +
            "https-dns-proxy.cfg026a8b.bootstrap_dns='1.1.1.1,1.0.0.1,2606:4700:4700::1111,2606:4700:4700::1001'\n" +
            "https-dns-proxy.cfg026a8b.resolver_url='https://cloudflare-dns.com/dns-query'\n" +
            "https-dns-proxy.cfg026a8b.listen_port='5053'"
        for ((pids, boot) in listOf("" to "enabled", "2200" to "", "" to "")) {
            val s = Dns.state(ispRead(pkg = "present 2026.05.06-r1", pids = pids, boot = boot, hdp = one))
            val d = Dns.saved(s).copy(mode = DnsMode.DOH)
            val steps = Dns.steps(s, d)
            assertTrue("$pids/$boot", steps.startDoh)
            assertTrue(steps.ops.isEmpty())
        }
        val on = Dns.state(ispRead(pkg = "present 2026.05.06-r1", pids = "2200", boot = "enabled", hdp = one))
        assertTrue(Dns.steps(on, Dns.saved(on)).isEmpty)
    }
}
