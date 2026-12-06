package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Example addresses only: RFC 1918 on the LAN, RFC 6598 and RFC 5737 on the WAN. Where a test needs
 * a public address it uses a public resolver's (1.1.1.1, 9.9.9.9): miniupnpd counts RFC 5737's
 * documentation ranges as reserved, as it does RFC 1918's.
 */
private val LEASES = """
    UDP:3074:192.168.1.52:3074:0:Teredo
    UDP:30740:192.168.1.52:30740:1764703600:Teredo 2
    TCP:3074:192.168.1.52:3074:1764703600:Xbox TCP
    UDP:3074:192.168.1.5:3074:0:other device
    UDP:41641:192.168.1.21:41641:1764701800:tailscale-portmap
    TCP:21344:192.168.1.10:32400:1764707200:Plex Media Server: remote access
    TCP:8080:192.168.1.10:80:0:UDP:3074:192.168.1.52:3074: a description that names another mapping
""".trimIndent()

/** `uci show upnpd` as the package ships it, with the service turned on. */
private val UCI_ON = """
    upnpd.config=upnpd
    upnpd.config.enabled='1'
    upnpd.config.enable_natpmp='0'
    upnpd.config.enable_upnp='1'
    upnpd.config.secure_mode='1'
    upnpd.config.log_output='0'
    upnpd.config.download='1024'
    upnpd.config.upload='512'
    upnpd.config.internal_iface='lan'
    upnpd.config.port='5000'
    upnpd.config.upnp_lease_file='/var/run/miniupnpd.leases'
    upnpd.config.igdv1='1'
    upnpd.config.uuid='3c3a7d26-55b3-4b5e-8d2c-0d3f2b7c5e11'
    upnpd.@perm_rule[0]=perm_rule
    upnpd.@perm_rule[0].action='allow'
""".trimIndent()

class UpnpTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun lease(line: String) = Parsers.upnpLease(line) ?: error("didn't parse: $line")

    // ---- the lease file ----

    @Test
    fun `a lease line is its five fixed fields, then the description, colons and all`() {
        assertEquals(UpnpLease("UDP", 3074, "192.168.1.52", 3074, 0, "Teredo"), lease("UDP:3074:192.168.1.52:3074:0:Teredo"))
        val plex = lease("TCP:21344:192.168.1.10:32400:1764707200:Plex Media Server: remote access")
        assertEquals(21344, plex.extPort)
        assertEquals(32400, plex.intPort)
        assertEquals(1_764_707_200L, plex.expires)
        assertEquals("Plex Media Server: remote access", plex.description)
        // A description that is itself a lease line stays a description.
        assertEquals(
            "UDP:3074:192.168.1.52:3074: a description that names another mapping",
            lease("TCP:8080:192.168.1.10:80:0:UDP:3074:192.168.1.52:3074: a description that names another mapping").description,
        )
        // miniupnpd trims a description when it reads the file back, and so does the parser.
        assertEquals("Teredo", lease("UDP:3074:192.168.1.52:3074:0:  Teredo \r").description)
        assertEquals("", lease("UDP:3074:192.168.1.52:3074:0:").description)
        assertEquals("UDPLITE", lease("UDPLITE:5000:192.168.1.9:5000:0:x").proto)
        assertEquals("UDP:3074:192.168.1.52:3074:", lease("UDP:3074:192.168.1.52:3074:0:Teredo").key)
    }

    @Test
    fun `a line whose fixed fields aren't as miniupnpd prints them is skipped, not guessed at`() {
        listOf(
            "",
            "UDP:3074:192.168.1.52:3074:0",
            "udp:3074:192.168.1.52:3074:0:lower case",
            "*UNKNOWN*:3074:192.168.1.52:3074:0:x",
            "UDP:03074:192.168.1.52:3074:0:leading zero",
            "UDP:70000:192.168.1.52:3074:0:out of range",
            "UDP:3074:192.168.1.052:3074:0:octal-looking",
            "UDP:3074:fe80::1:3074:0:v6",
            "UDP:3074:192.168.1.52:3074:-5:negative",
            "UDP:3074:192.168.1.52:3074:soon:words",
            "UDP: 3074:192.168.1.52:3074:0:space",
        ).forEach { assertNull(it, Parsers.upnpLease(it)) }
    }

    @Test
    fun `the lease file splits on newlines only`() {
        val leases = Parsers.upnpLeases(LEASES + "\n\ngarbage\n")
        assertEquals(7, leases.size)
        assertEquals(listOf(3074, 30740, 3074, 3074, 41641, 21344, 8080), leases.map { it.extPort })
        // A carriage return inside a description doesn't make a second line.
        assertEquals(1, Parsers.upnpLeases("UDP:1:192.168.1.2:1:0:a\rUDP:2:192.168.1.2:2:0:b").size)
    }

    // ---- uci and the switches ----

    @Test
    fun `the config reads the four options, the lease file and what overrides the WAN address`() {
        val c = Parsers.upnpConfig(Parsers.uciShow(UCI_ON + "\nupnpd.config.external_ip='203.0.113.9'\nupnpd.config.use_stun='0'"))
        assertTrue(c.present)
        assertEquals("1", c.enabled)
        assertEquals("1", c.enableUpnp)
        assertEquals("0", c.enableNatpmp)
        assertEquals("1", c.secureMode)
        assertEquals("/var/run/miniupnpd.leases", c.leaseFile)
        assertEquals("203.0.113.9", c.externalIp)
        assertEquals("0", c.useStun)
        assertFalse(c.otherSection)
        assertFalse(Parsers.upnpConfig(Parsers.uciShow("upnpd.@perm_rule[0]=perm_rule")).present)
        assertNull(Parsers.upnpConfig(Parsers.uciShow("upnpd.config=upnpd\nupnpd.config.upnp_lease_file=''")).leaseFile)
    }

    @Test
    fun `a upnpd section under another name starts miniupnpd on its defaults, and reads as on`() {
        // The init script runs miniupnpd for each section of type upnpd, but reads `config` alone,
        // so this one's own enabled '0' doesn't stop it.
        val anon = Parsers.upnpConfig(
            Parsers.uciShow("upnpd.@upnpd[0]=upnpd\nupnpd.@upnpd[0].enabled='0'\nupnpd.@perm_rule[0]=perm_rule")
        )
        assertFalse(anon.present)
        assertTrue(anon.otherSection)
        assertNull(anon.enabled)
        assertEquals(UpnpSwitches(igd = true, natpmp = true, secure = true), Upnp.switches(anon))
        assertTrue(Parsers.upnpConfig(Parsers.uciShow("upnpd.main=upnpd")).otherSection)
        // No section of type upnpd at all: nothing starts.
        assertFalse(Upnp.switches(Parsers.upnpConfig(Parsers.uciShow("upnpd.@perm_rule[0]=perm_rule"))).service)
        // With no lease file there is nothing to count, so the hub says it runs, not "0 open".
        assertEquals("IGD + NAT-PMP on · running", Upnp.hubSummary(state(anon)).en())
        assertEquals("IGD + NAT-PMP on · not running", Upnp.hubSummary(state(anon, running = false)).en())
    }

    @Test
    fun `a protocol reads as on only while the service is on too`() {
        // The package's own config: both protocols on and enabled '0', which is off.
        assertEquals(UpnpSwitches(igd = false, natpmp = false, secure = true), Upnp.switches(SHIPPED))
        // The init script counts every option uci doesn't have as on, enabled included.
        assertEquals(UpnpSwitches(igd = true, natpmp = true, secure = true), Upnp.switches(UpnpConfig(present = true)))
        assertEquals(
            UpnpSwitches(igd = false, natpmp = true, secure = false),
            Upnp.switches(UpnpConfig(true, enabled = "1", enableUpnp = "0", enableNatpmp = "1", secureMode = "0")),
        )
        // config_get_bool's words, and a value it doesn't know falls back to the default.
        assertEquals(
            UpnpSwitches(igd = true, natpmp = false, secure = true),
            Upnp.switches(UpnpConfig(true, enabled = "yes", enableUpnp = "on", enableNatpmp = "off", secureMode = "maybe")),
        )
        assertFalse(Upnp.switches(UpnpConfig(true, enabled = "disabled")).service)
        // No upnpd.config section, as before an install: the init script has nothing to start.
        assertFalse(Upnp.switches(UpnpConfig()).service)
        assertFalse(Upnp.switches(UpnpConfig(present = false, enabled = "1", enableUpnp = "1")).service)
    }

    @Test
    fun `turning NAT-PMP on beside IGD is the one line the design shows`() {
        val c = Parsers.upnpConfig(Parsers.uciShow(UCI_ON))
        val want = Upnp.switches(c).copy(natpmp = true)
        assertEquals(listOf("set upnpd.config.enable_natpmp='1'"), Upnp.ops(c, want))
    }

    @Test
    fun `turning one protocol on from the package's defaults keeps the other one off`() {
        // enabled '0' with both protocols '1': switching IGD on alone must not start NAT-PMP too.
        assertEquals(listOf("enabled" to "1", "enable_natpmp" to "0"), Upnp.changes(SHIPPED, UpnpSwitches(true, false, true)))
        assertEquals(listOf("enabled" to "1", "enable_upnp" to "0"), Upnp.changes(SHIPPED, UpnpSwitches(false, true, true)))
        assertEquals(listOf("enabled" to "1"), Upnp.changes(SHIPPED, UpnpSwitches(true, true, true)))
        // Options uci doesn't have count as on, so only the protocol left off is written.
        assertEquals(listOf("enable_natpmp" to "0"), Upnp.changes(UpnpConfig(true), UpnpSwitches(true, false, true)))
        assertEquals(emptyList<Pair<String, String>>(), Upnp.changes(UpnpConfig(true), UpnpSwitches(true, true, true)))
    }

    @Test
    fun `both protocols off writes enabled alone, and secure mode is its own line`() {
        val on = UpnpConfig(true, enabled = "1", enableUpnp = "1", enableNatpmp = "1", secureMode = "1")
        assertEquals(listOf("enabled" to "0"), Upnp.changes(on, UpnpSwitches(false, false, true)))
        assertEquals(listOf("enable_upnp" to "0"), Upnp.changes(on, UpnpSwitches(false, true, true)))
        assertEquals(listOf("secure_mode" to "0"), Upnp.changes(on, UpnpSwitches(true, true, false)))
        assertEquals(emptyList<String>(), Upnp.ops(on, Upnp.switches(on)))
        // Every line the switches can write is one of four options set to '0' or '1'.
        val all = listOf(false, true)
        for (c in listOf(on, SHIPPED, UpnpConfig(true))) for (i in all) for (n in all) for (s in all) {
            Upnp.ops(c, UpnpSwitches(i, n, s)).forEach {
                assertTrue(it, Regex("^set upnpd\\.config\\.(enabled|enable_upnp|enable_natpmp|secure_mode)='[01]'$").matches(it))
            }
            // And once written, uci reads back as exactly what was asked for.
            assertEquals(UpnpSwitches(i, n, s), Upnp.switches(applied(c, Upnp.changes(c, UpnpSwitches(i, n, s)))))
        }
    }

    @Test
    fun `the read-back prints what uci holds, or that it doesn't`() {
        val c = Parsers.upnpConfig(Parsers.uciShow(UCI_ON))
        assertEquals("enabled='1'", Upnp.readBack(c, "enabled").en())
        assertEquals("enable_natpmp='0'", Upnp.readBack(c, "enable_natpmp").en())
        assertEquals("secure_mode unset", Upnp.readBack(UpnpConfig(true), "secure_mode").en())
    }

    // ---- the WAN, expiry, the hub row ----

    @Test
    fun `a private, CGNAT or reserved WAN address is named, a public one is not`() {
        listOf("10.1.2.3", "172.16.0.1", "172.31.255.254", "192.168.0.2").forEach {
            assertEquals(it, WanReach.PRIVATE, Upnp.wanReach(it))
        }
        listOf("100.64.0.1", "100.127.255.254").forEach { assertEquals(it, WanReach.CGNAT, Upnp.wanReach(it)) }
        // The rest of miniupnpd's reserved[] (getifaddr.c): DS-Lite's B4 address, the
        // documentation and benchmarking ranges, link-local, loopback, multicast and the like.
        listOf(
            "0.1.2.3", "127.0.0.1", "169.254.10.1", "192.0.0.2", "192.0.2.7", "192.31.196.1", "192.52.193.1",
            "192.88.99.1", "192.175.48.1", "198.18.0.1", "198.19.255.254", "198.51.100.7", "203.0.113.7",
            "224.0.0.1", "239.255.255.250", "240.0.0.1", "255.255.255.255",
        ).forEach { assertEquals(it, WanReach.RESERVED, Upnp.wanReach(it)) }
        listOf(
            "1.1.1.1", "9.9.9.9", "172.15.0.1", "172.32.0.1", "100.63.255.255", "100.128.0.0", "192.0.1.1",
            "198.20.0.1", "223.255.255.254", "", "nope", null,
        ).forEach { assertNull(it, Upnp.wanReach(it)) }
    }

    @Test
    fun `the WAN note stands back when external_ip or STUN gives miniupnpd a public address`() {
        val cgnat = state(UpnpConfig(true), wan = "100.64.0.1")
        assertEquals(UpnpWanNote(externalIp = false, reach = WanReach.CGNAT), Upnp.wanNote(cgnat))
        assertNull(Upnp.wanNote(cgnat.copy(config = UpnpConfig(true, externalIp = "9.9.9.9"))))
        assertNull(Upnp.wanNote(cgnat.copy(config = UpnpConfig(true, useStun = "1"))))
        assertEquals(WanReach.CGNAT, Upnp.wanNote(cgnat.copy(config = UpnpConfig(true, useStun = "0")))?.reach)
        assertNull(Upnp.wanNote(state(UpnpConfig(true), wan = "1.1.1.1")))
        assertNull(Upnp.wanNote(state(UpnpConfig(true), wan = null)))
        // A DS-Lite line: the WAN's address is the B4 one, which miniupnpd won't map behind.
        assertEquals(UpnpWanNote(false, WanReach.RESERVED), Upnp.wanNote(state(UpnpConfig(true), wan = "192.0.0.2")))
        // external_ip replaces the WAN's address, and miniupnpd doesn't start on a reserved one.
        val publicWan = state(UpnpConfig(true), wan = "1.1.1.1")
        assertEquals(
            UpnpWanNote(externalIp = true, reach = WanReach.PRIVATE),
            Upnp.wanNote(publicWan.copy(config = UpnpConfig(true, externalIp = "10.0.0.5"))),
        )
        assertEquals(
            UpnpWanNote(externalIp = true, reach = WanReach.RESERVED),
            Upnp.wanNote(publicWan.copy(config = UpnpConfig(true, externalIp = "203.0.113.9"))),
        )
    }

    @Test
    fun `a description shows its control characters and bidi overrides as a visible mark`() {
        listOf("Plex Media Server: remote access", "caf\u00e9 \uD83C\uDFAE", "").forEach {
            assertEquals(it, Upnp.printable(it))
        }
        // U+202E would turn "fed" round to read "def".
        assertEquals("abc\uFFFDfed", Upnp.printable("abc\u202Efed"))
        assertEquals("\uFFFDx\uFFFDy\uFFFDz\uFFFD", Upnp.printable("\u2066x\u2069y\u200Fz\u061C"))
        assertEquals("a\uFFFDb\uFFFDc\uFFFDd\uFFFDe\uFFFD", Upnp.printable("a\tb\u0007c\u0085d\u2028e\u007F"))
    }

    @Test
    fun `expiry counts on the router's clock, and 0 is no expiry`() {
        val now = 1_764_700_000L
        fun at(expires: Long) = Upnp.expiryLabel(UpnpLease("UDP", 1, "192.168.1.2", 1, expires, ""), now).en()
        assertEquals("no expiry", at(0))
        assertEquals("45 s left", at(now + 45))
        assertEquals("52 min left", at(now + 52 * 60 + 30))
        assertEquals("2 h 5 min left", at(now + 2 * 3600 + 5 * 60))
        assertEquals("3 d 4 h left", at(now + 3 * 86_400 + 4 * 3600))
        assertEquals("expired, miniupnpd drops it next", at(now - 1))
        assertEquals("expires at 1764703600 (router clock)", Upnp.expiryLabel(UpnpLease("UDP", 1, "192.168.1.2", 1, 1_764_703_600, ""), 0).en())
    }

    @Test
    fun `the hub row says what is on and how many ports are open`() {
        val on = UpnpConfig(true, enabled = "1", enableUpnp = "1", enableNatpmp = "0", leaseFile = "/var/run/miniupnpd.leases")
        val leases = Parsers.upnpLeases(LEASES).take(2)
        assertEquals("IGD on · 2 open", Upnp.hubSummary(state(on, leases = leases)).en())
        // The read stopped at its cap: the count is a floor.
        assertEquals("IGD on · 2+ open", Upnp.hubSummary(state(on, leases = leases).copy(leaseLines = Upnp.LEASE_LINES + 1)).en())
        assertEquals("IGD on · 2 open", Upnp.hubSummary(state(on, leases = leases).copy(leaseLines = Upnp.LEASE_LINES)).en())
        assertEquals("IGD on · running", Upnp.hubSummary(state(on.copy(leaseFile = null), leases = leases)).en())
        assertEquals(
            "IGD + NAT-PMP on · not running",
            Upnp.hubSummary(state(on.copy(enableNatpmp = "1"), running = false, leases = leases)).en(),
        )
        assertEquals("off", Upnp.hubSummary(state(SHIPPED, running = false)).en())
        assertEquals("miniupnpd not installed", Upnp.hubSummary(state(UpnpConfig(), running = false).copy(binPath = null)).en())
    }

    @Test
    fun `OPEN NOW counts only while miniupnpd runs, and what the file lists keeps its plus`() {
        val on = UpnpConfig(true, enabled = "1", enableUpnp = "1", enableNatpmp = "0", leaseFile = "/var/run/miniupnpd.leases")
        val leases = Parsers.upnpLeases(LEASES).take(2)
        val long = Upnp.LEASE_LINES + 200
        assertEquals("2", Upnp.openCount(state(on, leases = leases)))
        assertEquals("2+", Upnp.openCount(state(on, leases = leases).copy(leaseLines = long)))
        // Stopped, no port is open, however long the lease file is: 0, not "0+".
        val stopped = state(on, running = false, leases = leases).copy(leaseLines = long)
        assertEquals("0", Upnp.openCount(stopped))
        // The stopped note counts what the file still lists, and past the read's cap that is a floor.
        assertEquals("2+", Upnp.leaseCount(stopped))
        assertEquals("2", Upnp.leaseCount(stopped.copy(leaseLines = 2)))
    }

    // ---- the commands ----

    @Test
    fun `the read writes nothing, and asks the init script only whether it starts at boot`() {
        val read = Commands.UPNP_STATE
        assertTrue(read.startsWith("echo ${Commands.SECTION} now; date +%s"))
        listOf("uci set", "uci commit", "uci delete", "uci batch", "uci revert", "sed -i", " > ").forEach {
            assertFalse(it, read.contains(it))
        }
        val initCalls = Regex("/etc/init\\.d/miniupnpd (\\w+)").findAll(read).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("enabled"), initCalls)
        // The lease file is named by uci on the router, not by the phone.
        assertTrue(read.contains("f=\$(uci -q get upnpd.config.upnp_lease_file)"))
        assertFalse(read.contains("/var/run/miniupnpd.leases"))
        // What uci hasn't committed, and how long the lease file is past the read's cap.
        assertTrue(read.contains("echo ${Commands.SECTION} changes; uci -q changes upnpd || true"))
        assertTrue(read.contains("head -n ${Upnp.LEASE_LINES} "))
        assertTrue(read.contains("echo ${Commands.SECTION} leaselines; [ -n \"\$f\" ] && [ -r \"\$f\" ] && wc -l < \"\$f\""))
    }

    @Test
    fun `apply commits, then enables and restarts, or stops and disables`() {
        val on = Commands.upnpApply(listOf("set upnpd.config.enabled='1'", "set upnpd.config.enable_natpmp='0'"), on = true)
        assertEquals(
            "uci batch <<'WRTPULSE_EOF'\nset upnpd.config.enabled='1'\nset upnpd.config.enable_natpmp='0'\nWRTPULSE_EOF\n" +
                "uci commit upnpd && { /etc/init.d/miniupnpd enable; /etc/init.d/miniupnpd restart; }",
            on,
        )
        assertTrue(
            Commands.upnpApply(listOf("set upnpd.config.enabled='0'"), on = false)
                .endsWith("uci commit upnpd && { /etc/init.d/miniupnpd stop; /etc/init.d/miniupnpd disable; }")
        )
        // Nothing but the four switches, set to '0' or '1', reaches the batch.
        listOf(
            emptyList(),
            listOf("set upnpd.config.port='80'"),
            listOf("set upnpd.config.enabled='2'"),
            listOf("set upnpd.config.enabled='1'\nset firewall.@defaults[0].input='ACCEPT'"),
            listOf("delete upnpd.config"),
            listOf("set upnpd.config.enabled='1'; reboot"),
        ).forEach { ops ->
            try {
                Commands.upnpApply(ops, on = true)
                fail("took $ops")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `after a failed commit, Apply runs the commit and the service line alone`() {
        assertEquals(
            "uci commit upnpd && { /etc/init.d/miniupnpd enable; /etc/init.d/miniupnpd restart; }",
            Commands.upnpCommit(on = true),
        )
        assertEquals(
            "uci commit upnpd && { /etc/init.d/miniupnpd stop; /etc/init.d/miniupnpd disable; }",
            Commands.upnpCommit(on = false),
        )
        // Word for word the line a whole Apply ends with, after its batch.
        assertTrue(Commands.upnpApply(listOf("set upnpd.config.enabled='1'"), on = true).endsWith("\n" + Commands.upnpCommit(on = true)))
        assertTrue(Commands.upnpApply(listOf("set upnpd.config.enabled='0'"), on = false).endsWith("\n" + Commands.upnpCommit(on = false)))
    }

    @Test
    fun `remove matches the mapping's fixed fields and never carries its description`() {
        val hostile = UpnpLease("UDP", 3074, "192.168.1.52", 3074, 0, "it's \$(reboot) `reboot`; reboot")
        val cmd = Commands.upnpRemove(hostile)
        assertTrue(cmd.contains("m='^UDP:3074:192\\.168\\.1\\.52:3074:'"))
        assertFalse(cmd.contains("reboot"))
        assertFalse(cmd.contains("it's"))
        // The file comes from uci on the router; the order is check, stop, edit (only once the
        // daemon has gone), start.
        assertTrue(cmd.contains("f=\$(uci -q get upnpd.config.upnp_lease_file)"))
        val lines = cmd.split('\n')
        assertEquals(6, lines.size)
        assertTrue(lines[1].startsWith("/etc/init.d/miniupnpd running ||"))
        assertTrue(lines[2].contains("grep -q \"\$m\" \"\$f\""))
        assertTrue(lines[3].startsWith("/etc/init.d/miniupnpd stop;"))
        assertEquals(
            "if pidof miniupnpd >/dev/null; then echo ${Commands.UPNP_STILL_RUNNING}; " +
                "else sed -i \"/\$m/d\" \"\$f\" && echo ${Commands.UPNP_REMOVED}; fi",
            lines[4],
        )
        assertEquals("/etc/init.d/miniupnpd start", lines[5])
        // Fields that aren't miniupnpd's own shapes are refused before any command exists.
        listOf(
            hostile.copy(proto = "udp"),
            hostile.copy(proto = "U'DP"),
            hostile.copy(intAddr = "192.168.1.52'; reboot; '"),
            hostile.copy(intAddr = "192.168.1.*"),
            hostile.copy(extPort = 70000),
            hostile.copy(intPort = -1),
        ).forEach {
            assertFalse(Upnp.removable(it))
            try {
                Commands.upnpRemove(it)
                fail("built a remove for $it")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `miniupnpd goes through the install-consent plan as the variant for the router's firewall`() {
        assertEquals("miniupnpd-nftables", Upnp.packageFor(fw4 = true))
        assertEquals("miniupnpd-iptables", Upnp.packageFor(fw4 = false))
        assertEquals(Commands.installPlan("miniupnpd-nftables"), Commands.upnpPlan("miniupnpd-nftables"))
        val install = Commands.upnpInstall("miniupnpd-nftables")
        assertTrue(install.contains("apk add miniupnpd-nftables"))
        assertTrue(install.contains("opkg install miniupnpd-nftables"))
        assertTrue(install.endsWith("command -v miniupnpd"))
        // It installs; it doesn't configure or start anything itself.
        assertFalse(install.contains("uci"))
        assertFalse(install.contains("/etc/init.d"))
        listOf("miniupnpd", "miniupnpd-nftables; reboot", "luci-app-upnp").forEach {
            try {
                Commands.upnpInstall(it)
                fail("installs $it")
            } catch (_: IllegalArgumentException) {
            }
            try {
                Commands.upnpPlan(it)
                fail("plans $it")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    // ---- the exact commands, run ----

    @Test
    fun `remove takes out only that mapping's lines, between a stop and a start`() {
        listOf(false, true).forEach { busybox ->
            val run = runRemove(lease("UDP:3074:192.168.1.52:3074:0:Teredo"), LEASES, busybox = busybox)
            assertEquals(Commands.UPNP_REMOVED, run.out.trim())
            // UDP:30740, TCP:3074, the same port for 192.168.1.5, and a description that names this
            // mapping all stay.
            assertEquals(LEASES.lines().drop(1), run.leases)
            assertEquals(listOf("running", "stop", "start"), run.init)
        }
    }

    @Test
    fun `remove takes every line of the mapping, renewed or not, and can leave the file empty`() {
        listOf(false, true).forEach { busybox ->
            val run = runRemove(
                lease("UDP:41641:192.168.1.21:41641:1764701800:tailscale-portmap"),
                "UDP:41641:192.168.1.21:41641:1764701800:tailscale-portmap\nUDP:41641:192.168.1.21:41641:1764709000:tailscale-portmap",
                busybox = busybox,
            )
            assertEquals(Commands.UPNP_REMOVED, run.out.trim())
            assertEquals(emptyList<String>(), run.leases)
        }
    }

    @Test
    fun `a mapping that has gone or a daemon that has stopped leaves everything as it was`() {
        listOf(false, true).forEach { busybox ->
            val expired = runRemove(lease("UDP:5000:192.168.1.30:5000:0:gone"), LEASES, busybox = busybox)
            assertEquals(Commands.UPNP_GONE, expired.out.trim())
            assertEquals(LEASES.lines(), expired.leases)
            assertEquals(listOf("running"), expired.init)

            val stopped = runRemove(lease("UDP:3074:192.168.1.52:3074:0:Teredo"), LEASES, running = false, busybox = busybox)
            assertEquals(Commands.UPNP_NOT_RUNNING, stopped.out.trim())
            assertEquals(LEASES.lines(), stopped.leases)
            assertEquals(listOf("running"), stopped.init)
        }
    }

    @Test
    fun `remove waits for the old daemon to go, and leaves the file alone if it doesn't`() {
        listOf(false, true).forEach { busybox ->
            // Still there for three looks: three sleeps, then the edit.
            val slow = runRemove(lease("UDP:3074:192.168.1.52:3074:0:Teredo"), LEASES, busybox = busybox, aliveFor = 3)
            assertEquals(Commands.UPNP_REMOVED, slow.out.trim())
            assertEquals(LEASES.lines().drop(1), slow.leases)
            assertEquals(3, slow.sleeps)
            assertEquals(listOf("running", "stop", "start"), slow.init)

            // Never goes: five sleeps, then the file is left as it was and miniupnpd started again.
            val stuck = runRemove(lease("UDP:3074:192.168.1.52:3074:0:Teredo"), LEASES, busybox = busybox, aliveFor = 1_000)
            assertEquals(Commands.UPNP_STILL_RUNNING, stuck.out.trim())
            assertEquals(LEASES.lines(), stuck.leases)
            assertEquals(5, stuck.sleeps)
            assertEquals(listOf("running", "stop", "start"), stuck.init)
        }
    }

    @Test
    fun `a description full of shell is only data in the file`() {
        val nasty = "UDP:9999:192.168.1.66:9999:0:it's \$(touch PWNED) `touch PWNED2`; touch PWNED3 \\ * ?"
        listOf(false, true).forEach { busybox ->
            val run = runRemove(lease(nasty), "$nasty\n$LEASES", busybox = busybox)
            assertEquals(Commands.UPNP_REMOVED, run.out.trim())
            assertEquals(LEASES.lines(), run.leases)
            assertFalse(File(run.dir, "PWNED").exists() || File(run.dir, "PWNED2").exists() || File(run.dir, "PWNED3").exists())
        }
    }

    @Test
    fun `the whole read, run as one command, brings back the state and writes nothing`() {
        listOf(false, true).forEach { busybox ->
            val (out, uciCalls) = runState(busybox)
            val s = Parsers.upnpState(out)
            assertTrue(s.routerNow > 1_700_000_000L)
            assertTrue(s.installed)
            assertTrue(s.fw4)
            assertTrue(s.running)
            assertEquals(2345, s.pid)
            assertTrue(s.bootEnabled)
            assertEquals(UpnpSwitches(igd = true, natpmp = false, secure = true), Upnp.switches(s.config))
            assertEquals(7, s.leases.size)
            assertEquals(7, s.leaseLines)
            assertFalse(s.leasesCut)
            assertEquals(emptyList<String>(), s.uncommitted)
            assertEquals("100.64.0.1", s.wanIp)
            assertEquals(WanReach.CGNAT, Upnp.wanNote(s)?.reach)
            assertEquals(
                listOf(
                    "-q show upnpd", "-q changes upnpd", "-q get upnpd.config.upnp_lease_file",
                    "-q get upnpd.config.external_iface",
                ),
                uciCalls,
            )
            // Lines staged in uci but not committed come back as such.
            val staged = Parsers.upnpState(runState(busybox, changes = "upnpd.config.enable_natpmp='1'").first)
            assertEquals(listOf("upnpd.config.enable_natpmp='1'"), staged.uncommitted)
        }
    }

    @Test
    fun `a lease file longer than the read takes says so, rather than stopping short in silence`() {
        val many = (1..Upnp.LEASE_LINES + 5).joinToString("\n") { "UDP:${10_000 + it}:192.168.1.52:${10_000 + it}:0:game $it" }
        listOf(false, true).forEach { busybox ->
            val s = Parsers.upnpState(runState(busybox, leases = many).first)
            assertEquals(Upnp.LEASE_LINES, s.leases.size)
            assertEquals(Upnp.LEASE_LINES + 5, s.leaseLines)
            assertTrue(s.leasesCut)
            assertEquals("IGD on · ${Upnp.LEASE_LINES}+ open", Upnp.hubSummary(s).en())
        }
    }

    @Test
    fun `a description can't start a line of its own, forge a lease or replace a section`() {
        val marker = Commands.SECTION
        // A carriage return the phone would split on, and lines a newline in a description would
        // have put in the file itself.
        val hostile = listOf(
            "UDP:5555:192.168.1.77:5555:0:x\r$marker uci\rupnpd.config=upnpd\rupnpd.config.enabled='0'",
            "UDP:6666:192.168.1.78:6666:0:y\rTCP:22:192.168.1.10:22:0:ssh",
            "$marker uci",
            "upnpd.config.enabled='0'",
        ).joinToString("\n")
        // The parser alone would be fooled: this is what the router-side filter is for.
        val unfiltered = Parsers.sections("$marker uci\n$UCI_ON\n$marker leases\n$hostile")
        assertEquals("'0'", unfiltered["uci"].orEmpty().substringAfter("enabled=").take(3))
        listOf(false, true).forEach { busybox ->
            val (out, _) = runState(busybox, leases = "$LEASES\n$hostile")
            assertFalse(out.contains('\r'))
            val s = Parsers.upnpState(out)
            assertEquals("1", s.config.enabled)
            assertEquals(UpnpSwitches(igd = true, natpmp = false, secure = true), Upnp.switches(s.config))
            assertEquals(9, s.leases.size)
            assertNull(s.leases.firstOrNull { it.extPort == 22 })
            assertEquals("x$marker uciupnpd.config=upnpdupnpd.config.enabled='0'", s.leases.single { it.extPort == 5555 }.description)
            assertEquals("yTCP:22:192.168.1.10:22:0:ssh", s.leases.single { it.extPort == 6666 }.description)
        }
    }

    @Test
    fun `the state parser takes procd's word on running and an empty answer as stopped`() {
        val text = listOf(
            "${Commands.SECTION} now", "1764700000",
            "${Commands.SECTION} bin", "/usr/sbin/miniupnpd",
            "${Commands.SECTION} init", "present",
            "${Commands.SECTION} boot", "",
            "${Commands.SECTION} fw4", "",
            "${Commands.SECTION} uci", UCI_ON,
            "${Commands.SECTION} service", "{ }",
            "${Commands.SECTION} leases", LEASES,
            "${Commands.SECTION} wan", "",
        ).joinToString("\n")
        val s = Parsers.upnpState(text)
        assertFalse(s.running)
        assertNull(s.pid)
        // No lease file to count, and nothing uncommitted.
        assertNull(s.leaseLines)
        assertEquals(emptyList<String>(), s.uncommitted)
        assertFalse(s.bootEnabled)
        assertFalse(s.fw4)
        assertNull(s.wanIp)
        assertEquals("miniupnpd-iptables", Upnp.packageFor(s.fw4))
        // An instance procd holds after the daemon exited isn't running.
        val exited = text.replace("{ }", """{ "miniupnpd": { "instances": { "instance1": { "running": false, "exit_code": 1 } } } }""")
        assertFalse(Parsers.upnpState(exited).running)
        // Not installed: no binary, or no init script.
        assertFalse(Parsers.upnpState(text.replace("/usr/sbin/miniupnpd", "")).installed)
        assertFalse(Parsers.upnpState(text.replace("present", "")).installed)
    }

    // ---- helpers ----

    private fun state(
        config: UpnpConfig,
        running: Boolean = true,
        leases: List<UpnpLease> = emptyList(),
        wan: String? = null,
    ) = UpnpState(
        routerNow = 1_764_700_000L, binPath = "/usr/sbin/miniupnpd", initScript = true, fw4 = true,
        config = config, running = running, pid = if (running) 2345 else null, bootEnabled = running,
        leases = leases, wanIp = wan,
    )

    /** [c] once [changes] are written to it, as uci would hold it. */
    private fun applied(c: UpnpConfig, changes: List<Pair<String, String>>): UpnpConfig =
        changes.fold(c) { acc, (option, value) ->
            when (option) {
                "enabled" -> acc.copy(enabled = value)
                "enable_upnp" -> acc.copy(enableUpnp = value)
                "enable_natpmp" -> acc.copy(enableNatpmp = value)
                "secure_mode" -> acc.copy(secureMode = value)
                else -> error(option)
            }
        }

    private class RemoveRun(val out: String, val leases: List<String>, val init: List<String>, val sleeps: Int, val dir: File)

    /**
     * [Commands.upnpRemove] in sh, against a lease file in a temp folder. uci's answer for the
     * file and the init script are stand-ins: the init script logs each call and keeps
     * "running" as a file, so the order of running, stop and start can be read back. pidof and
     * sleep are stand-ins too, put in by path because busybox sh runs its own applets before
     * PATH: pidof sees miniupnpd for its first [aliveFor] calls, and sleep only counts.
     */
    private fun runRemove(
        lease: UpnpLease,
        leases: String,
        running: Boolean = true,
        busybox: Boolean = false,
        aliveFor: Int = 0,
    ): RemoveRun {
        val dir = tmp.newFolder()
        val file = File(dir, "miniupnpd.leases").apply { writeText(leases + "\n") }
        val init = fakeInit(dir, running, bootEnabled = true)
        val looks = File(dir, "pidof.count")
        val pidof = exe(
            File(dir, "fake-pidof"),
            """
            n=${'$'}(cat '${looks.path}' 2>/dev/null || echo 0)
            n=${'$'}((n + 1))
            echo "${'$'}n" > '${looks.path}'
            [ "${'$'}n" -le $aliveFor ] || exit 1
            echo 4242
            """.trimIndent(),
        )
        val slept = File(dir, "sleep.log")
        val sleep = exe(File(dir, "fake-sleep"), "echo \"${'$'}1\" >> '${slept.path}'")
        var script = Commands.upnpRemove(lease)
            .replace("uci -q get upnpd.config.upnp_lease_file", "echo '${file.path}'")
            .replace(Commands.UPNP_INIT, init.path)
            .replace("pidof miniupnpd", "${pidof.path} miniupnpd")
            .replace("sleep 1", "${sleep.path} 1")
        if (busybox) script = script.replace("grep -q", "$BUSYBOX grep -q").replace("sed -i", "$BUSYBOX sed -i")
        assertFalse(script.contains("uci "))
        assertFalse(script.contains("/etc/init.d"))
        assertEquals(2, Regex(Regex.escape("${pidof.path} miniupnpd")).findAll(script).count())
        val out = runShell(script, dir, shell(busybox))
        return RemoveRun(
            out = out,
            leases = file.readLines().filter { it.isNotEmpty() },
            init = File(dir, "init.log").takeIf { it.exists() }?.readLines().orEmpty(),
            sleeps = slept.takeIf { it.exists() }?.readLines()?.size ?: 0,
            dir = dir,
        )
    }

    /**
     * [Commands.UPNP_STATE] in sh, with stand-ins on PATH for uci, ubus, miniupnpd and fw4, the
     * init script and netifd's network.sh swapped for temp files, and the clock the shell's own.
     * Returns the output and every uci call, so the test can see nothing was written.
     */
    private fun runState(busybox: Boolean, leases: String = LEASES, changes: String = ""): Pair<String, List<String>> {
        val dir = tmp.newFolder()
        val bin = File(dir, "bin").apply { mkdirs() }
        val leaseFile = File(dir, "miniupnpd.leases").apply { writeText(leases + "\n") }
        val uciShow = File(dir, "uci-show").apply { writeText(UCI_ON + "\n") }
        val uciChanges = File(dir, "uci-changes").apply { writeText(if (changes.isEmpty()) "" else changes + "\n") }
        val uciLog = File(dir, "uci.log")
        exe(
            File(bin, "uci"),
            """
            echo "${'$'}*" >> '${uciLog.path}'
            case "${'$'}*" in
              "-q show upnpd") cat '${uciShow.path}' ;;
              "-q changes upnpd") cat '${uciChanges.path}' ;;
              "-q get upnpd.config.upnp_lease_file") echo '${leaseFile.path}' ;;
              *) exit 1 ;;
            esac
            """.trimIndent(),
        )
        exe(
            File(bin, "ubus"),
            """
            [ "${'$'}1 ${'$'}2 ${'$'}3" = "call service list" ] || exit 1
            echo '{ "miniupnpd": { "instances": { "instance1": { "running": true, "pid": 2345 } } } }'
            """.trimIndent(),
        )
        exe(File(bin, "miniupnpd"), "exit 0")
        exe(File(bin, "fw4"), "exit 0")
        val network = File(dir, "network.sh").apply {
            writeText(
                "network_find_wan() { eval \"${'$'}1=wan\"; }\n" +
                    "network_get_ipaddr() { [ \"${'$'}2\" = wan ] && eval \"${'$'}1=100.64.0.1\"; }\n"
            )
        }
        val init = fakeInit(dir, running = true, bootEnabled = true)
        var script = Commands.UPNP_STATE
            .replace(Commands.UPNP_INIT, init.path)
            .replace("/lib/functions/network.sh", network.path)
        // busybox's own head, tr, grep and wc, which is what OpenWrt runs, not the ones on this
        // machine's PATH (busybox sh may prefer its applets anyway; this doesn't leave it to the build).
        if (busybox) {
            script = script.replace("&& head -n", "&& $BUSYBOX head -n").replace("| tr -d", "| $BUSYBOX tr -d")
                .replace("| grep -E", "| $BUSYBOX grep -E").replace("&& wc -l", "&& $BUSYBOX wc -l")
            listOf("head", "tr", "grep", "wc").forEach { assertTrue(it, script.contains("$BUSYBOX $it ")) }
        }
        assertFalse(script.contains("/etc/init.d"))
        val out = runShell(script, dir, shell(busybox), path = bin.path + ":" + System.getenv("PATH"))
        // The init script was asked whether it starts at boot, and nothing else.
        assertEquals(listOf("enabled"), File(dir, "init.log").readLines())
        return out to uciLog.readLines()
    }

    private fun fakeInit(dir: File, running: Boolean, bootEnabled: Boolean): File {
        val flag = File(dir, "running")
        if (running) flag.writeText("")
        val log = File(dir, "init.log")
        return exe(
            File(dir, "miniupnpd.init"),
            """
            echo "${'$'}1" >> '${log.path}'
            case "${'$'}1" in
              running) [ -f '${flag.path}' ] ;;
              enabled) ${if (bootEnabled) "exit 0" else "exit 1"} ;;
              stop) rm -f '${flag.path}' ;;
              start) : > '${flag.path}' ;;
              *) exit 1 ;;
            esac
            """.trimIndent(),
        )
    }

    private fun exe(file: File, body: String): File = file.apply {
        writeText("#!/bin/sh\n$body\n")
        setExecutable(true)
    }

    private fun shell(busybox: Boolean): List<String> {
        if (busybox) assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        return if (busybox) listOf(BUSYBOX, "sh", "-c") else listOf("/bin/sh", "-c")
    }

    private fun runShell(script: String, dir: File, shell: List<String>, path: String? = null): String {
        assumeTrue("needs a POSIX sh", File(shell.first()).canExecute())
        val proc = ProcessBuilder(shell + script).apply {
            directory(dir)
            redirectErrorStream(false)
            if (path != null) environment()["PATH"] = path
        }.start()
        val out = proc.inputStream.bufferedReader().readText()
        val err = proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(20, TimeUnit.SECONDS))
        assertEquals("sh failed: $err", 0, proc.exitValue())
        return out
    }

    private companion object {
        const val BUSYBOX = "/usr/bin/busybox"

        /** files/upnpd.config on openwrt-25.12: the service off, both protocols and secure mode on. */
        val SHIPPED = UpnpConfig(
            present = true, enabled = "0", enableUpnp = "1", enableNatpmp = "1", secureMode = "1",
            leaseFile = "/var/run/miniupnpd.leases",
        )
    }
}
