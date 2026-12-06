package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.ui.screens.logLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** Distinctive enough that finding it anywhere means it leaked there. */
private const val CANARY = "Zq7canaryTOKEN42"

/**
 * `uci -X show ddns` on a router with a LuCI-made DuckDNS service, a Cloudflare one, the
 * package's IPv6 sample (a URL with a login in it), and a password that runs onto a second line.
 */
private val RAW_UCI = """
    ddns.global=ddns
    ddns.global.ddns_dateformat='%F %R'
    ddns.global.upd_privateip='0'
    ddns.duckdns=service
    ddns.duckdns.enabled='1'
    ddns.duckdns.service_name='duckdns.org'
    ddns.duckdns.lookup_host='home-gw.duckdns.org'
    ddns.duckdns.domain='home-gw.duckdns.org'
    ddns.duckdns.username='NA'
    ddns.duckdns.password='$CANARY'
    ddns.duckdns.interface='wan'
    ddns.duckdns.ip_source='network'
    ddns.duckdns.ip_network='wan'
    ddns.duckdns.use_https='1'
    ddns.duckdns.cacert='/etc/ssl/certs/ca-certificates.crt'
    ddns.cfg0a1b2c=service
    ddns.cfg0a1b2c.enabled='0'
    ddns.cfg0a1b2c.service_name='cloudflare.com-v4'
    ddns.cfg0a1b2c.lookup_host='vpn.example.com'
    ddns.cfg0a1b2c.domain='vpn@example.com'
    ddns.cfg0a1b2c.username='Bearer'
    ddns.cfg0a1b2c.password='x'\''$CANARY'
    ddns.cfg0a1b2c.param_enc='$CANARY'
    ddns.myddns_ipv6=service
    ddns.myddns_ipv6.update_url='http://user:$CANARY@your.provider.net/nic/update?hostname=[DOMAIN]&myip=[IP]'
    ddns.myddns_ipv6.lookup_host='yourhost.example.com'
    ddns.myddns_ipv6.password='first
    $CANARY'
    ddns.myddns_ipv6.use_ipv6='1'
    ddns.myddns_ipv6.interface='wan6'
""".trimIndent()

private const val DUMP = """{"interface":[
 {"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan","ipv4-address":[{"address":"192.168.2.1","mask":24}]},
 {"interface":"wan","up":true,"proto":"pppoe","device":"eth1","l3_device":"pppoe-wan","metric":0,
  "ipv4-address":[{"address":"82.44.19.7","mask":32}],
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"100.64.0.1"}]},
 {"interface":"wan6","up":true,"proto":"dhcpv6","device":"pppoe-wan","l3_device":"pppoe-wan",
  "ipv6-address":[{"address":"2a02:8071:b3c:0:0:0:0:1","mask":64}]}
]}"""

class DdnsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun section(name: String, body: String) = "${Commands.SECTION} $name\n$body\n"

    /** What [Commands.DDNS_STATE] prints on a 25.12 router with [RAW_UCI] already filtered. */
    private fun stateOutput(uci: String = runUci()): String =
        section("ddns", "present 2.8.7-1") +
            section("procd", "procd") +
            section("boot", "enabled") +
            section("providers", "duckdns.org\ndynv6.com\ncloudflare.com-v4") +
            section("tls", "ca\nuclient-fetch\nustream-ssl") +
            section("uci", uci) +
            section("changes", "0") +
            section("uptime", "100000") +
            section("now", "1764950000") +
            section("run", "duckdns.ip 82.44.19.7\nduckdns.update 92000\nduckdns.nextcheck 100300\nduckdns.pid 4312 alive\ncfg0a1b2c.ip \ncfg0a1b2c.pid 99") +
            section("dump", DUMP) +
            section("fw", "firewall.@zone[1]=zone\nfirewall.@zone[1].name='wan'\nfirewall.@zone[1].network='wan' 'wan6'") +
            section(
                "log",
                "Fri Dec  5 19:26:04 2026 user.notice ddns-scripts[4312]: duckdns: PID '4312' started at 2026-12-05 19:26\n" +
                    "Fri Dec  5 19:31:07 2026 user.err ddns-scripts[4312]: duckdns: IP update not accepted by DDNS Provider",
            )

    // ---- the read keeps the secrets on the router ----

    @Test
    fun `the uci read blanks passwords and URLs and keeps only allowed options`() {
        val out = runUci()
        assertFalse(out, out.contains(CANARY))
        val lines = out.lines()
        assertTrue(lines.contains("ddns.duckdns.password='${Ddns.SECRET_MARK}'"))
        assertTrue(lines.contains("ddns.cfg0a1b2c.password='${Ddns.SECRET_MARK}'"))
        assertTrue(lines.contains("ddns.myddns_ipv6.update_url='${Ddns.SECRET_MARK}'"))
        assertTrue(lines.contains("ddns.duckdns.lookup_host='home-gw.duckdns.org'"))
        assertTrue(lines.contains("ddns.cfg0a1b2c=service"))
        assertTrue(lines.contains("ddns.global=ddns"))
        // Not on the allow-list: dropped whatever it holds.
        assertFalse(out.contains("param_enc"))
        assertFalse(out.contains("ddns_dateformat"))
        // A password that runs onto a second line: its first line isn't a whole value, and the
        // second matches nothing, so neither comes back.
        assertFalse(out.contains("first"))
    }

    @Test
    fun `the uci read works the same under busybox sh and sed`() {
        assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        val gnu = runUci()
        val bb = runUci(busybox = true)
        assertEquals(gnu, bb)
        assertFalse(bb.contains(CANARY))
    }

    @Test
    fun `the hosts read carries no secret and names enabled services, IPv4 first`() {
        val file = tmp.newFile().apply { writeText(RAW_UCI + "\n") }
        val out = runShell(Commands.DDNS_HOSTS.replace("uci -q -X show ddns", "cat '${file.path}'"))
        assertFalse(out.contains(CANARY))
        assertEquals(listOf("home-gw.duckdns.org"), Ddns.endpointHosts(out))
    }

    @Test
    fun `the run read cuts each file to an address or a number and checks the pid`() {
        val dir = tmp.newFolder("ddns")
        File(dir, "duckdns.ip").writeText("82.44.19.7\n")
        File(dir, "duckdns.update").writeText("92000\n")
        File(dir, "evil.ip").writeText("1.2.3.4; reboot \$(id)\n")
        File(dir, "stale.pid").writeText("999999\n")
        val read = "uci() { echo '${dir.path}'; }; ${Commands.DDNS_RUN}; echo self.pid \$\$"
        val out = runShell("echo \$\$ > '${dir.path}/live.pid'; $read")
        val runs = Ddns.runs(out)
        assertEquals("82.44.19.7", runs["duckdns"]?.registered)
        assertEquals(92000L, runs["duckdns"]?.updatedAt)
        assertEquals("1.2.3.4rebootid", runs["evil"]?.registered)
        assertNull(runs["stale"]?.pid)
        assertTrue(runs["live"]?.pid != null)
    }

    @Test
    fun `the log read blanks anything shaped like a token`() {
        val log = tmp.newFile().apply {
            writeText("Fri Dec  5 19:26:07 2026 user.err ddns-scripts[1]: x: GET https://a/update?token=$CANARY&ip=1.2.3.4\n")
        }
        val out = runShell("logread() { cat '${log.path}'; }; ${Commands.DDNS_LOG}")
        assertFalse(out, out.contains(CANARY))
        assertTrue(out, out.contains("token=***&ip=1.2.3.4"))
    }

    // ---- parsing ----

    @Test
    fun `the state parses services, run files and the interface's address`() {
        val s = Ddns.state(stateOutput())
        assertFalse(s.toString().contains(CANARY))
        assertTrue(s.installed)
        assertEquals("2.8.7-1", s.version)
        assertTrue(s.procd)
        assertTrue(s.caBundle)
        assertTrue(s.https)
        assertEquals(listOf("duckdns", "cfg0a1b2c", "myddns_ipv6"), s.services.map { it.section })
        val duck = s.services[0]
        assertTrue(duck.on)
        assertTrue(duck.passwordSet)
        assertEquals(DdnsProvider.DUCKDNS, duck.provider)
        assertEquals("82.44.19.7", Ddns.registered(s, duck))
        assertEquals("82.44.19.7", Ddns.wanNow(s, duck))
        assertEquals(DdnsSync.IN_SYNC, Ddns.sync(s, duck))
        assertEquals(8000L, Ddns.updatedAgo(s, duck))
        assertEquals(4312L, s.runs["duckdns"]?.pid)
        assertNull(s.runs["cfg0a1b2c"]?.pid)
        // The sample's URL is set but the section is no provider the form knows.
        assertEquals(DdnsProvider.CUSTOM, s.services[2].provider)
        assertTrue(s.services[2].urlSet)
        assertEquals("2a02:8071:b3c:0:0:0:0:1", Ddns.wanNow(s, s.services[2]))
        assertEquals(listOf("wan"), Ddns.ifaces(s))
        assertEquals("pppoe-wan · 82.44.19.7", Ddns.ifaceHint(s, "wan").en())
    }

    @Test
    fun `timing says when it updated and when it registers again`() {
        val s = Ddns.state(stateOutput())
        val duck = s.services[0]
        assertEquals(listOf("updated 2 h 13 min ago", "registers again in 69 h · via wan"), Ddns.timing(s, duck).map { it.en() })
        assertEquals(listOf("disabled", "via wan"), Ddns.timing(s, s.services[1]).map { it.en() })
        assertEquals("home-gw.duckdns.org · in sync", Ddns.hubSummary(s).en())
    }

    @Test
    fun `intervals follow the updater's units, floors and defaults`() {
        val svc = DdnsService("x")
        assertEquals(600L, Ddns.checkSeconds(svc))
        assertEquals(259_200L, Ddns.forceSeconds(svc))
        assertEquals(300L, Ddns.checkSeconds(svc.copy(checkInterval = "1", checkUnit = "minutes")))
        assertEquals(0L, Ddns.forceSeconds(svc.copy(forceInterval = "0")))
        assertEquals(600L, Ddns.forceSeconds(svc.copy(forceInterval = "1", forceUnit = "seconds")))
        assertEquals(86_400L, Ddns.forceSeconds(svc.copy(forceInterval = "1", forceUnit = "days")))
    }

    @Test
    fun `an address differing from DNS reads as differs, IPv6 compared by value`() {
        val s = Ddns.state(stateOutput()).let { it.copy(runs = it.runs + ("duckdns" to DdnsRun(registered = "82.44.19.8"))) }
        assertEquals(DdnsSync.DIFFERS, Ddns.sync(s, s.services[0]))
        val v6 = s.copy(runs = mapOf("myddns_ipv6" to DdnsRun(registered = "2a02:8071:b3c::0:1")))
        assertEquals(DdnsSync.IN_SYNC, Ddns.sync(v6, v6.services[2]))
        assertEquals(DdnsSync.UNKNOWN, Ddns.sync(s, s.services[1]))
    }

    @Test
    fun `endpoint hosts are enabled lookup hosts, IPv4 first, never Cloudflare's host-at-zone`() {
        val services = listOf(
            DdnsService("v6", enabled = "1", lookupHost = "six.example.com", useIpv6 = "1"),
            DdnsService("cf", enabled = "1", serviceName = "cloudflare.com-v4", lookupHost = "vpn.example.com", domain = "vpn@example.com"),
            DdnsService("off", enabled = "0", lookupHost = "off.example.com"),
            DdnsService("dup", enabled = "1", lookupHost = "vpn.example.com"),
            DdnsService("bad", enabled = "1", lookupHost = "x; reboot"),
        )
        assertEquals(listOf("vpn.example.com", "six.example.com"), Ddns.endpointHosts(services))
    }

    @Test
    fun `log lines drop the date, level and tag`() {
        assertEquals(
            "19:26:04 duckdns: PID '4312' started",
            logLine("Fri Dec  5 19:26:04 2026 user.notice ddns-scripts[4312]: duckdns: PID '4312' started"),
        )
        assertEquals("anything else", logLine("anything else"))
    }

    // ---- the batch ----

    private val empty = Ddns.state(stateOutput(uci = "ddns.global=ddns"))

    private fun duck(secret: String = CANARY) = Ddns.blank(empty, "duckdns", DdnsProvider.DUCKDNS).copy(host = "home-gw", secret = secret)

    @Test
    fun `a new DuckDNS service is written whole, its subname as domain`() {
        val d = duck()
        assertEquals(emptyList<String>(), Ddns.problems(empty, d).map { it.en() })
        val ops = Ddns.ops(empty, listOf(DdnsChange.Upsert(d)))
        assertEquals(
            listOf(
                "set ddns.duckdns=service",
                "set ddns.duckdns.enabled='1'",
                "set ddns.duckdns.service_name='duckdns.org'",
                "set ddns.duckdns.lookup_host='home-gw.duckdns.org'",
                "set ddns.duckdns.domain='home-gw'",
                "set ddns.duckdns.username='home-gw'",
                "set ddns.duckdns.password='$CANARY'",
                "set ddns.duckdns.interface='wan'",
                "set ddns.duckdns.ip_source='network'",
                "set ddns.duckdns.ip_network='wan'",
                "set ddns.duckdns.use_https='1'",
                "set ddns.duckdns.cacert='/etc/ssl/certs/ca-certificates.crt'",
            ),
            ops,
        )
        ops.forEach { assertTrue(it, Commands.ddnsOpAllowed(it)) }
        val shown = Ddns.shown(ops)
        assertTrue(shown.contains("set ddns.duckdns.password='${Ddns.MASK}'"))
        shown.forEach { assertFalse(it.contains(CANARY)) }
    }

    @Test
    fun `Cloudflare writes host-at-zone with a Bearer token, the apex as at-zone`() {
        val d = Ddns.blank(empty, "cloudflare", DdnsProvider.CLOUDFLARE).copy(host = "vpn.home.example.com", zone = "example.com", secret = "t0k-en_x")
        assertEquals("vpn.home@example.com", Ddns.domainOf(d))
        assertEquals("@example.com", Ddns.domainOf(d.copy(host = "example.com")))
        val w = Ddns.wanted(d).toMap()
        assertEquals("Bearer", w["username"])
        assertEquals("cloudflare.com-v4", w["service_name"])
        assertEquals(listOf("vpn.example.org isn't in the zone example.com."), Ddns.problems(empty, d.copy(host = "vpn.example.org")).map { it.en() })
        assertEquals("example.com", Ddns.defaultZone("vpn.example.com"))
    }

    @Test
    fun `No-IP asks a username and turns HTTPS on, a custom URL keeps its own scheme`() {
        val n = Ddns.blank(empty, "noip", DdnsProvider.NOIP).copy(host = "me.ddns.net", secret = "pw")
        assertTrue(Ddns.problems(empty, n).map { it.en() }.contains("Type the No-IP username."))
        val w = Ddns.wanted(n.copy(username = "me@example.com")).toMap()
        assertEquals("me@example.com", w["username"])
        assertEquals("1", w["use_https"])
        val c = Ddns.blank(empty, "custom", DdnsProvider.CUSTOM).copy(host = "me.example.net", url = "https://ex.net/u?h=[DOMAIN]&ip=[IP]")
        val cw = Ddns.wanted(c)
        assertNull(cw.toMap()["use_https"])
        assertEquals("https://ex.net/u?h=[DOMAIN]&ip=[IP]", cw.toMap()["update_url"])
        Ddns.ops(empty, listOf(DdnsChange.Upsert(c))).forEach { assertTrue(it, Commands.ddnsOpAllowed(it)) }
    }

    @Test
    fun `switching a LuCI-made service writes enabled alone`() {
        val s = Ddns.state(stateOutput())
        val duck = s.services[0]
        val off = Ddns.saved(duck).copy(on = false)
        assertEquals(listOf("set ddns.duckdns.enabled='0'"), Ddns.ops(s, DdnsChange.Upsert(off)))
        // A token retyped is written; nothing else moved.
        assertEquals(
            listOf("set ddns.duckdns.password='new-token'"),
            Ddns.ops(s, DdnsChange.Upsert(Ddns.saved(duck).copy(secret = "new-token"))),
        )
        // An unknown provider's section only switches.
        val sample = Ddns.saved(s.services[1].copy(serviceName = "dyndns.org"))
        assertNull(sample.provider)
        assertEquals(listOf("set ddns.cfg0a1b2c.enabled='1'"), Ddns.ops(s, DdnsChange.Upsert(sample.copy(on = true))))
        assertEquals(listOf("delete ddns.cfg0a1b2c"), Ddns.ops(s, DdnsChange.Remove("cfg0a1b2c")))
    }

    /** A Cloudflare service LuCI made with the Global API Key: an e-mail as username, the apex as a bare domain. */
    private fun luciCloudflare(caBundle: Boolean = true): Pair<DdnsState, DdnsService> {
        val s = Ddns.state(stateOutput())
        val cf = DdnsService(
            section = "cfapex", enabled = "1", serviceName = "cloudflare.com-v4", lookupHost = "example.com",
            domain = "example.com", username = "me@example.com", passwordSet = true,
            iface = "wan", ipSource = "network", ipNetwork = "wan",
        )
        return s.copy(services = s.services + cf, caBundle = caBundle) to cf
    }

    @Test
    fun `a token typed into a Cloudflare service set up with a key also writes username Bearer`() {
        val (s, cf) = luciCloudflare()
        val typed = Ddns.saved(cf).copy(secret = "n3w-t0ken")
        val ops = Ddns.ops(s, DdnsChange.Upsert(typed))
        assertEquals(listOf("set ddns.cfapex.username='Bearer'", "set ddns.cfapex.password='n3w-t0ken'"), ops)
        assertEquals(listOf("set ddns.cfapex.username='Bearer'", "set ddns.cfapex.password='${Ddns.MASK}'"), Ddns.shown(ops))
        // Already Bearer: the token alone.
        val bearer = s.copy(services = s.services.map { if (it.section == "cfapex") it.copy(username = "Bearer") else it })
        assertEquals(
            listOf("set ddns.cfapex.password='n3w-t0ken'"),
            Ddns.ops(bearer, DdnsChange.Upsert(Ddns.saved(cf.copy(username = "Bearer")).copy(secret = "n3w-t0ken"))),
        )
        // No token typed: a switch writes enabled alone, the e-mail left as it is.
        assertEquals(listOf("set ddns.cfapex.enabled='0'"), Ddns.ops(s, DdnsChange.Upsert(Ddns.saved(cf).copy(on = false))))
    }

    @Test
    fun `a switch-only edit isn't blocked by checks on options it doesn't write`() {
        // An apex zone without '@' reads back as no zone, and there is no CA bundle.
        val (s, cf) = luciCloudflare(caBundle = false)
        val off = Ddns.saved(cf).copy(on = false)
        assertEquals(emptyList<String>(), Ddns.problems(s, off))
        assertEquals(emptyList<String>(), Ddns.problems(s, off.copy(on = true)))
        // An edit that writes more still gets every check.
        val p = Ddns.problems(s, Ddns.saved(cf).copy(secret = "n3w-t0ken"))
        assertTrue(p.toString(), p.any { it.en().startsWith("Type the Cloudflare zone") })
        assertTrue(p.toString(), p.any { it.en().contains("ca-bundle") })
        // A section name uci can't take is still refused.
        assertTrue(Ddns.problems(s, off.copy(section = "bad name")).isNotEmpty())
    }

    @Test
    fun `switching a service on still needs what it runs with`() {
        val (s, cf) = luciCloudflare()
        val on = Ddns.saved(cf.copy(enabled = "0")).copy(on = true)
        val off = s.copy(services = s.services.map { if (it.section == "cfapex") it.copy(enabled = "0") else it })
        assertEquals(emptyList<UiText>(), Ddns.problems(off, on))
        // ddns-scripts came back after a sysupgrade without its Cloudflare provider file.
        val noFile = off.copy(providers = off.providers - "cloudflare.com-v4")
        val p = Ddns.problems(noFile, on).map { it.en() }
        assertTrue(p.toString(), p.single().startsWith("This router has no cloudflare.com-v4 provider file"))
        assertTrue(Ddns.problems(off.copy(installed = false), on).map { it.en() }.contains("ddns-scripts isn't installed."))
        // Switching it off is never held up.
        assertEquals(emptyList<UiText>(), Ddns.problems(noFile, Ddns.saved(cf).copy(on = false)))
        // The CA bundle only when the service checks certificates against it.
        val noCa = off.copy(caBundle = false)
        assertEquals(emptyList<UiText>(), Ddns.problems(noCa, on))
        val httpsSvc = cf.copy(enabled = "0", useHttps = "1", cacert = Ddns.CA_FILE)
        val httpsState = noCa.copy(services = noCa.services.map { if (it.section == "cfapex") httpsSvc else it })
        val q = Ddns.problems(httpsState, Ddns.saved(httpsSvc).copy(on = true)).map { it.en() }
        assertTrue(q.toString(), q.single().contains("ca-bundle"))
    }

    @Test
    fun `a new host on an existing service writes the name options, the interface its own`() {
        val s = Ddns.state(stateOutput())
        val duck = Ddns.saved(s.services[0])
        assertEquals(
            listOf(
                "set ddns.duckdns.lookup_host='lab.duckdns.org'",
                "set ddns.duckdns.domain='lab'",
                "set ddns.duckdns.username='lab'",
            ),
            Ddns.ops(s, DdnsChange.Upsert(duck.copy(host = "lab.duckdns.org"))),
        )
        assertEquals(
            listOf("set ddns.duckdns.interface='wanb'", "set ddns.duckdns.ip_network='wanb'"),
            Ddns.ops(s, DdnsChange.Upsert(duck.copy(iface = "wanb"))),
        )
        // An address read from the web moves to the interface's with it.
        val web = s.copy(services = listOf(s.services[0].copy(ipSource = "web")))
        assertEquals(
            listOf("set ddns.duckdns.interface='wanb'", "set ddns.duckdns.ip_source='network'", "set ddns.duckdns.ip_network='wanb'"),
            Ddns.ops(web, DdnsChange.Upsert(Ddns.saved(web.services[0]).copy(iface = "wanb"))),
        )
    }

    @Test
    fun `rc dot d is enabled when a service ends up on`() {
        val s = Ddns.state(stateOutput())
        assertTrue(Ddns.turnsOn(s, emptyList()))
        assertFalse(Ddns.turnsOn(s, listOf(DdnsChange.Remove("duckdns"))))
        assertTrue(Ddns.turnsOn(s, listOf(DdnsChange.Remove("duckdns"), DdnsChange.Upsert(duck().copy(section = "duckdns_2")))))
    }

    @Test
    fun `new sections are named after the provider and numbered when taken`() {
        assertEquals("duckdns", Ddns.newSection(emptySet(), DdnsProvider.DUCKDNS))
        assertEquals("duckdns_2", Ddns.newSection(setOf("duckdns"), DdnsProvider.DUCKDNS))
        assertEquals("cloudflare", Ddns.newSection(setOf("duckdns"), DdnsProvider.CLOUDFLARE))
    }

    // ---- what the shell must never see ----

    private val hostile = listOf(
        "'", "a'b", "\$(reboot)", "`reboot`", "a b", "a\tb", "a\nb", "a\"b", "a\\b", "\${IFS}",
    )

    @Test
    fun `host names refuse anything that isn't a DNS name`() {
        listOf(
            "home-gw.duckdns.org;reboot", "\$(id).duckdns.org", "-x.duckdns.org", "a b.duckdns.org", "a..duckdns.org",
            "home-gw.duckdns.org\nreboot", "x".repeat(64) + ".duckdns.org", "1.2.3.4", "localhost", "home_gw.duckdns.org",
        ).forEach { assertFalse(it, Ddns.validHost(it)) }
        assertTrue(Ddns.validHost("home-gw.duckdns.org"))
        assertTrue(Ddns.problems(empty, duck().copy(host = "a.b.duckdns.org")).map { it.en() }.any { it.startsWith("A DuckDNS name") })
        assertTrue(Ddns.problems(empty, duck().copy(host = "home'gw")).map { it.en() }.any { it.contains("isn't a host name") })
    }

    @Test
    fun `tokens, usernames and URLs refuse quotes, dollars, backticks, backslashes and spaces`() {
        hostile.forEach { bad ->
            val d = duck(secret = "tok$bad")
            assertTrue(bad, Ddns.problems(empty, d).map { it.en() }.any { it.contains("can't hold") })
            val n = Ddns.blank(empty, "noip", DdnsProvider.NOIP).copy(host = "me.ddns.net", secret = "pw", username = "me$bad")
            if (bad.isNotBlank() && bad.trim() == bad) assertTrue(bad, Ddns.problems(empty, n).map { it.en() }.any { it.startsWith("The username") })
            val c = Ddns.blank(empty, "custom", DdnsProvider.CUSTOM).copy(host = "me.example.net", url = "https://x.net/?ip=[IP]$bad")
            assertTrue(bad, Ddns.problems(empty, c).map { it.en() }.any { it.startsWith("The URL") })
        }
        assertTrue(Ddns.problems(empty, duck(secret = "x".repeat(257))).map { it.en() }.any { it.contains("at most") })
        val c = Ddns.blank(empty, "custom", DdnsProvider.CUSTOM).copy(host = "me.example.net", url = "ftp://x.net/[IP]")
        assertTrue(Ddns.problems(empty, c).map { it.en() }.contains("The URL starts with https:// or http://."))
        assertTrue(Ddns.problems(empty, c.copy(url = "https://x.net/")).map { it.en() }.contains("The URL needs [IP] where the address goes."))
    }

    @Test
    fun `interfaces and sections refuse anything uci and the shell can't carry`() {
        listOf("wan;reboot", "wan b", "\$(id)", "wan'", "").forEach { bad ->
            assertTrue(bad, Ddns.problems(empty, duck().copy(iface = bad)).map { it.en() }.isNotEmpty())
        }
        listOf("x;reboot", "a b", "a.b", "@service[0]", "").forEach { bad ->
            assertFalse(bad, Ddns.safeSection(bad))
            assertThrows(IllegalArgumentException::class.java) { Commands.ddnsUpdateNow(bad) }
        }
    }

    @Test
    fun `the whitelist refuses every line the app doesn't write`() {
        listOf(
            "set ddns.x.password='a'\\''b'",
            "set ddns.x.password='a b'",
            "set ddns.x.password='\$(reboot)'",
            "set ddns.x.update_url='https://x/[IP]'; reboot'",
            "set ddns.x.update_url='file:///etc/shadow'",
            "set ddns.x.update_script='/tmp/evil.sh'",
            "set ddns.x.service_name='evil'",
            "set ddns.x.lookup_host='a;b'",
            "set ddns.x.ip_source='script'",
            "set ddns.x.cacert='IGNORE'",
            "set ddns.x.enabled='1'\nset system.@system[0].hostname='x'",
            "set network.wan.proto='none'",
            "delete ddns",
            "delete ddns.global.x",
            "set ddns.x;reboot=service",
        ).forEach { assertFalse(it, Commands.ddnsOpAllowed(it)) }
        assertThrows(IllegalArgumentException::class.java) { Commands.ddnsApply(listOf("set network.wan.proto='none'"), true) }
        assertThrows(IllegalArgumentException::class.java) { Commands.ddnsApply(emptyList(), true) }
    }

    @Test
    fun `the apply command carries no batch line, the batch goes on stdin`() {
        val ops = Ddns.ops(empty, listOf(DdnsChange.Upsert(duck())))
        val cmd = Commands.ddnsApply(ops, enable = true)
        assertFalse(cmd.contains(CANARY))
        assertFalse(cmd.contains("set ddns"))
        assertEquals(
            "/etc/init.d/ddns stop </dev/null >/dev/null 2>&1; uci batch && uci commit ddns && /etc/init.d/ddns enable; " +
                "r=\$?; /etc/init.d/ddns start </dev/null >/dev/null 2>&1; exit \$r",
            cmd,
        )
        assertEquals(ops.joinToString("\n") + "\n", String(Commands.ddnsBatch(ops)))
        val shown = Commands.ddnsApplyShown(ops, enable = false)
        shown.forEach { assertFalse(it, it.contains(CANARY)) }
        assertEquals("uci commit ddns", shown[shown.size - 2])
    }

    @Test
    fun `the apply command runs in sh and hands uci the batch on stdin`() {
        val log = tmp.newFile()
        val stdin = tmp.newFile()
        val ops = listOf("set ddns.duckdns.enabled='1'")
        val fake = "uci() { case \"\$1\" in batch) cat > '${stdin.path}' ;; *) echo \"uci \$*\" >> '${log.path}' ;; esac; }; " +
            "ddns() { echo \"ddns \$*\" >> '${log.path}'; }; "
        val cmd = Commands.ddnsApply(ops, enable = true).replace("/etc/init.d/ddns", "ddns")
        val proc = ProcessBuilder("/bin/sh", "-c", fake + cmd).start()
        proc.outputStream.use { it.write(Commands.ddnsBatch(ops)) }
        assertTrue(proc.waitFor(10, TimeUnit.SECONDS))
        assertEquals(0, proc.exitValue())
        assertEquals("set ddns.duckdns.enabled='1'\n", stdin.readText())
        assertEquals(listOf("ddns stop", "uci commit ddns", "ddns enable", "ddns start"), log.readLines())
    }

    @Test
    fun `update now removes the update file and starts the section, procd or not`() {
        val cmd = Commands.ddnsUpdateNow("duckdns")
        assertTrue(cmd.contains("/etc/init.d/ddns stop 'duckdns'; rm -f \"\$d/duckdns.update\"; /etc/init.d/ddns start 'duckdns'"))
        assertTrue(cmd.contains("( /usr/lib/ddns/dynamic_dns_updater.sh -v 0 -S 'duckdns' -- start & )"))
        assertTrue(cmd.endsWith("</dev/null >/dev/null 2>&1"))
        for (procd in listOf(true, false)) {
            val dir = tmp.newFolder()
            File(dir, "duckdns.update").writeText("1\n")
            val log = tmp.newFile()
            val init = File(dir, "init").apply { writeText(if (procd) "USE_PROCD=1\n" else "#!/bin/sh\n") }
            val script = "uci() { echo '${dir.path}'; }; " +
                cmd.replace("grep -q USE_PROCD /etc/init.d/ddns", "grep -q USE_PROCD '${init.path}'")
                    .replace("/etc/init.d/ddns", "echo init >> '${log.path}';: ")
                    .replace("/usr/lib/ddns/dynamic_dns_updater.sh", "echo updater >> '${log.path}';: ")
            runShell(script)
            Thread.sleep(200)
            assertFalse(File(dir, "duckdns.update").exists())
            assertEquals(if (procd) listOf("init", "init") else listOf("updater"), log.readLines())
        }
    }

    @Test
    fun `packages outside the ddns set are refused`() {
        assertThrows(IllegalArgumentException::class.java) { Commands.ddnsInstall("evil; reboot") }
        assertThrows(IllegalArgumentException::class.java) { Commands.ddnsPlan("openssh-server") }
        assertTrue(Commands.ddnsInstall("ddns-scripts-cloudflare").contains("apk add ddns-scripts-cloudflare"))
    }

    @Test
    fun `a missing provider file or CA bundle is a problem with its package named`() {
        val bare = empty.copy(providers = setOf("duckdns.org"), caBundle = false)
        val cf = Ddns.blank(bare, "cloudflare", DdnsProvider.CLOUDFLARE).copy(host = "vpn.example.com", zone = "example.com", secret = "t")
        val p = Ddns.problems(bare, cf).map { it.en() }
        assertTrue(p.toString(), p.any { it.contains("ddns-scripts-cloudflare") })
        assertTrue(p.toString(), p.any { it.contains("ca-bundle") })
    }

    // ---- shell plumbing ----

    private fun runUci(busybox: Boolean = false): String {
        val file = tmp.newFile().apply { writeText(RAW_UCI + "\n") }
        var script = Commands.DDNS_UCI.replace("uci -q -X show ddns", "cat '${file.path}'")
        if (busybox) script = script.replace("| sed ", "| $BUSYBOX sed ")
        assertFalse(script.contains("uci "))
        return runShell(script, shell = if (busybox) listOf(BUSYBOX, "sh", "-c") else listOf("/bin/sh", "-c")).trimEnd()
    }

    private fun runShell(script: String, shell: List<String> = listOf("/bin/sh", "-c")): String {
        assumeTrue("needs a POSIX sh", File(shell.first()).canExecute())
        val proc = ProcessBuilder(shell + script).start()
        proc.outputStream.close()
        val out = proc.inputStream.bufferedReader().readText()
        val err = proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(10, TimeUnit.SECONDS))
        assertEquals("sh failed: $err", 0, proc.exitValue())
        return out
    }

    // ---- demo mode ----

    @Test
    fun `the demo router has the mock's DuckDNS name and a Cloudflare one, both in sync`() {
        val s = com.vivekkaushik.wrtpulse.data.Demo.ddns
        assertTrue(s.installed)
        assertEquals(listOf("home-gw.duckdns.org", "vpn.example.net"), s.services.map { it.lookupHost })
        assertEquals(listOf(DdnsProvider.DUCKDNS, DdnsProvider.CLOUDFLARE), s.services.map { it.provider })
        s.services.forEach { svc ->
            assertEquals(DdnsSync.IN_SYNC, Ddns.sync(s, svc))
            assertEquals("82.44.19.7", Ddns.registered(s, svc))
        }
        val duck = s.services.first()
        assertEquals(listOf("updated 2 h 14 min ago", "registers again in 69 h · via wan"), Ddns.timing(s, duck).map { it.en() })
        assertEquals("home-gw.duckdns.org +1 · in sync", Ddns.hubSummary(s).en())
        assertEquals(listOf("home-gw.duckdns.org", "vpn.example.net"), Ddns.endpointHosts(s.services))
        assertEquals(4, s.log.size)
        assertEquals("17:12:06 duckdns: Update successful - IP '82.44.19.7' send", logLine(s.log.last()))
        assertFalse(com.vivekkaushik.wrtpulse.data.Demo.ddnsRaw.contains("password='") && !com.vivekkaushik.wrtpulse.data.Demo.ddnsRaw.contains("password='${Ddns.SECRET_MARK}'"))
    }

    private companion object {
        const val BUSYBOX = "/usr/bin/busybox"
    }
}
