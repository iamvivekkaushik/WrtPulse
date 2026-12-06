package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DiagnosticsTest {

    private fun ok(text: String): TargetCheck.Ok {
        val check = DiagTarget.check(text)
        if (check !is TargetCheck.Ok) fail("expected $text to pass, got $check")
        return check as TargetCheck.Ok
    }

    private fun bad(text: String) {
        val check = DiagTarget.check(text)
        assertTrue("expected ${text.take(40)} to be refused, got $check", check is TargetCheck.Bad)
    }

    // ---------------------------------------------------------------- target validation

    @Test
    fun `hostnames, IPv4 and IPv6 addresses pass, each as what it is`() {
        assertEquals(TargetKind.HOSTNAME, ok("openwrt.org").kind)
        assertEquals(TargetKind.HOSTNAME, ok("kids-tablet").kind)
        assertEquals(TargetKind.HOSTNAME, ok("openwrt.org.").kind)
        assertEquals(TargetKind.HOSTNAME, ok("xn--mller-kva.de").kind)
        assertEquals(TargetKind.HOSTNAME, ok("_sip._udp.example.com").kind)
        assertEquals(TargetKind.HOSTNAME, ok("host1.lan").kind)
        assertEquals(TargetKind.IPV4, ok("1.1.1.1").kind)
        assertEquals(TargetKind.IPV4, ok("192.168.1.60").kind)
        assertEquals(TargetKind.IPV6, ok("2606:4700:4700::1111").kind)
        assertEquals(TargetKind.IPV6, ok("::1").kind)
        assertEquals(TargetKind.IPV6, ok("::").kind)
        assertEquals(TargetKind.IPV6, ok("fe80::1").kind)
        assertEquals(TargetKind.IPV6, ok("1:2:3:4:5:6:7:8").kind)
        assertEquals(TargetKind.IPV6, ok("1:2:3:4:5:6:7::").kind)
        assertEquals(TargetKind.IPV6, ok("::ffff:192.0.2.1").kind)
        assertEquals(TargetKind.IPV6, ok("2001:DB8::A").kind)
    }

    @Test
    fun `whitespace around a pasted target is trimmed, never passed on`() {
        assertEquals("1.1.1.1", ok("  1.1.1.1\n").target)
        assertEquals("openwrt.org", ok("\topenwrt.org ").target)
    }

    /** Anything the tool could read as an option, the shell as syntax, or that splits into two words. */
    @Test
    fun `options, shell syntax and spaces are refused`() {
        listOf(
            "-f", "--help", "-c 1000 1.1.1.1", "-w", "-", "--",
            ";reboot", "1.1.1.1;reboot", "\$(x)", "\$(reboot)", "`id`", "\${IFS}",
            "a b", "openwrt.org reboot", "a\tb", "a\nb",
            "a'b", "a\"b", "a|b", "a&b", "a>b", "a<b", "a\\b", "a*", "a?", "~root", "a=b", "a,b", "a/b", "#",
            "", "   ",
        ).forEach(::bad)
    }

    @Test
    fun `an over-long name or label is refused`() {
        val label63 = "a".repeat(63)
        // 63 + 1 + 63 + 1 + 63 + 1 + 61 = 253: the longest name there is.
        val longest = listOf(label63, label63, label63, "a".repeat(61)).joinToString(".")
        assertEquals(253, longest.length)
        ok(longest)
        ok("$longest.")
        bad(longest + "a")
        bad("a".repeat(64) + ".org")
        bad("x".repeat(10_000))
    }

    @Test
    fun `a malformed hostname is refused`() {
        listOf("-host.example", "host-.example", "a..b", ".a", "müller.de", "例え.jp", "[::1]").forEach(::bad)
    }

    /** inet_aton would quietly read these as some other address. */
    @Test
    fun `a name ending in digits has to be a whole IPv4 address`() {
        listOf("999.1.1.1", "010.1.1.1", "10.1", "1.2.3", "0x7f.1", "1.1.1.1.1", "256.0.0.1", "foo.123").forEach(::bad)
    }

    /** inet_aton reads every part in base 0: to it 0x7f000001 is 127.0.0.1, not a name. */
    @Test
    fun `a name ending in a hex number is an address too, and refused`() {
        listOf("0x7f000001", "0X7F000001", "0x7f000001.", "1.0x1", "0x7f.0x0.0x0.0x1", "10.0xff").forEach(::bad)
        // Hex anywhere but the last part leaves a name: inet_aton gives up at the first part that is no number.
        assertEquals(TargetKind.HOSTNAME, ok("0x7f.example").kind)
        assertEquals(TargetKind.HOSTNAME, ok("0xg").kind)
    }

    @Test
    fun `a malformed IPv6 address is refused`() {
        listOf(
            "1::2::3", ":::", "12345::", "1:", ":1", "1:2:3:4:5:6:7:8:9", "1:2:3:4:5:6:7:8::",
            "fe80::1%br-lan", "1.2.3.4::", "::1.2.3", "::ffff:1.2.3.4:5", "g::1", "::1/64",
        ).forEach(::bad)
    }

    @Test
    fun `interface names are what Linux allows and nothing that starts an option`() {
        listOf("br-lan", "pppoe-wan", "eth0.2", "phy0-ap0", "wg0", "6in4-wan6", "lan1").forEach {
            assertTrue(it, DiagTarget.validDevice(it))
        }
        listOf("-I", "a b", "a'b", "", "x".repeat(16), "\$(id)", "br-lan;reboot").forEach {
            assertFalse(it, DiagTarget.validDevice(it))
        }
    }

    // ---------------------------------------------------------------- commands

    @Test
    fun `each tool's command is bounded and quotes its target`() {
        assertEquals("ping -4 -c 5 'openwrt.org'", Commands.diagCommand(DiagProgram.PING, "openwrt.org", null))
        assertEquals("ping6 -c 5 '2606:4700:4700::1111'", Commands.diagCommand(DiagProgram.PING6, "2606:4700:4700::1111", null))
        assertEquals("traceroute -4 -n -q 1 -w 2 -m 30 '1.1.1.1'", Commands.diagCommand(DiagProgram.TRACEROUTE, "1.1.1.1", null))
        assertEquals("traceroute6 -n -q 1 -w 2 -m 30 'openwrt.org'", Commands.diagCommand(DiagProgram.TRACEROUTE6, "openwrt.org", null))
        assertEquals("nslookup 'openwrt.org'", Commands.diagCommand(DiagProgram.NSLOOKUP, "openwrt.org", null))
    }

    /** busybox traceroute reads `-I` as "probe with ICMP"; its interface option is `-i`. */
    @Test
    fun `the source interface uses each tool's own letter, and nslookup takes none`() {
        assertEquals("ping -4 -c 5 -I 'pppoe-wan' 'openwrt.org'", Commands.diagCommand(DiagProgram.PING, "openwrt.org", "pppoe-wan"))
        assertEquals("ping6 -c 5 -I 'pppoe-wan' '::1'", Commands.diagCommand(DiagProgram.PING6, "::1", "pppoe-wan"))
        assertEquals("traceroute -4 -n -q 1 -w 2 -m 30 -i 'br-lan' '1.1.1.1'", Commands.diagCommand(DiagProgram.TRACEROUTE, "1.1.1.1", "br-lan"))
        assertEquals("traceroute6 -n -q 1 -w 2 -m 30 -i 'br-lan' '::1'", Commands.diagCommand(DiagProgram.TRACEROUTE6, "::1", "br-lan"))
        assertEquals("nslookup 'openwrt.org'", Commands.diagCommand(DiagProgram.NSLOOKUP, "openwrt.org", "pppoe-wan"))
        assertEquals("ping -4 -c 5 '1.1.1.1'", Commands.diagCommand(DiagProgram.PING, "1.1.1.1", " "))
    }

    /**
     * A name can have both families, and with IPv6 routing out the resolver can list the IPv6
     * address first: OpenWrt builds busybox's ping and traceroute with PING6 and TRACEROUTE6 and
     * without FEATURE_PREFER_IPV4_ADDRESS, so they would go over IPv6, as iputils' ping would.
     * Both applets take -4 whatever the build: their option strings are
     * `"qvAc:+s:t:+w:+W:+I:np:i:4" IF_PING6("6")` and `"FIlnrdvt:i:m:p:q:s:w:z:f:" "4"
     * IF_TRACEROUTE6("6")` in busybox 1.36.1 (24.10) and 1.37.0 (25.12), and built without the
     * IPv6 half they only know IPv4. An IPv6 address keeps its own family: -4 would refuse it.
     */
    @Test
    fun `the IPv4 chips pin IPv4 for a name or an IPv4 address, and leave an IPv6 address its own family`() {
        assertEquals("ping -4 -c 5 '192.168.1.1'", Commands.diagCommand(DiagProgram.PING, "192.168.1.1", null))
        assertEquals("ping -c 5 '2606:4700:4700::1111'", Commands.diagCommand(DiagProgram.PING, "2606:4700:4700::1111", null))
        assertEquals("traceroute -4 -n -q 1 -w 2 -m 30 'openwrt.org'", Commands.diagCommand(DiagProgram.TRACEROUTE, "openwrt.org", null))
        assertEquals(
            "traceroute -n -q 1 -w 2 -m 30 -i 'pppoe-wan' '2606:4700:4700::1111'",
            Commands.diagCommand(DiagProgram.TRACEROUTE, "2606:4700:4700::1111", "pppoe-wan"),
        )
        // iputils' ping the same, which got -4 even for an IPv6 address and refused it.
        assertEquals("ping -4 -n -c 5 '1.1.1.1'", Commands.diagCommand(DiagProgram.IPUTILS_PING, "1.1.1.1", null))
        assertEquals("ping -n -c 5 '2606:4700:4700::1111'", Commands.diagCommand(DiagProgram.IPUTILS_PING, "2606:4700:4700::1111", null))
        // The IPv6 chips keep theirs, as busybox's ping6 and traceroute6 have no other: an IPv4
        // address fails there either way. nslookup asks for both.
        assertEquals("ping -6 -n -c 5 '1.1.1.1'", Commands.diagCommand(DiagProgram.IPUTILS_PING6, "1.1.1.1", null))
        assertEquals("tracepath -6 -n -m 30 'openwrt.org'", Commands.diagCommand(DiagProgram.TRACEPATH, "openwrt.org", null))
        assertEquals("nslookup '2606:4700:4700::1111'", Commands.diagCommand(DiagProgram.NSLOOKUP, "2606:4700:4700::1111", null))
    }

    /**
     * iputils' ping serves both families and, given neither -4 nor -6, pings whichever the
     * resolver lists first; busybox's without ping6 only ever knew IPv4.
     *
     * Without -n, iputils' ping also asks DNS for a name for each new address that answers,
     * before it prints the reply, and when DNS is what is broken that wait is the resolver's
     * timeout. It skips the lookup by itself only for a target typed as an address. Busybox's
     * ping never looks one up: its option string takes -n and ignores it, so the busybox chips
     * go without.
     */
    @Test
    fun `iputils' ping is told its family, -4 on Ping and -6 on Ping6, looks up no names, and takes -I`() {
        assertEquals("ping -4 -n -c 5 'openwrt.org'", Commands.diagCommand(DiagProgram.IPUTILS_PING, "openwrt.org", null))
        assertEquals(
            "ping -6 -n -c 5 -I 'pppoe-wan' '2606:4700:4700::1111'",
            Commands.diagCommand(DiagProgram.IPUTILS_PING6, "2606:4700:4700::1111", "pppoe-wan"),
        )
        assertEquals("ping -6", DiagProgram.IPUTILS_PING6.runsAs)
        assertEquals("ping6", DiagProgram.PING6.runsAs)
    }

    @Test
    fun `each chip runs busybox's applet where the router has it, and iputils' ping where it is`() {
        val busybox = DiagProbe(setOf("ping", "traceroute", "nslookup", "ping6", "traceroute6"), ipv6Up = true, links = emptyList())
        assertEquals(DiagProgram.PING, DiagProgram.of(DiagTool.PING, busybox))
        assertEquals(DiagProgram.PING6, DiagProgram.of(DiagTool.PING6, busybox))
        val bare = DiagProbe(setOf("ping", "traceroute", "nslookup"), ipv6Up = true, links = emptyList())
        assertNull(DiagProgram.of(DiagTool.PING6, bare))
        val iputils = bare.copy(iputilsPing = true)
        assertEquals(DiagProgram.IPUTILS_PING, DiagProgram.of(DiagTool.PING, iputils))
        assertEquals(DiagProgram.IPUTILS_PING6, DiagProgram.of(DiagTool.PING6, iputils))
        // Busybox's ping6 is kept wherever the router has it.
        assertEquals(DiagProgram.PING6, DiagProgram.of(DiagTool.PING6, iputils.copy(tools = iputils.tools + "ping6")))
        assertEquals(DiagProgram.NSLOOKUP, DiagProgram.of(DiagTool.NSLOOKUP, iputils))
    }

    /**
     * tracepath's options are -4 -6 -n -b -l -m -p -V: no interface to leave by. It waits a
     * second a probe, up to three a hop, so 30 silent hops end it in about 90 s.
     */
    @Test
    fun `tracepath runs as tracepath -6, numeric, to traceroute's hop limit, and is given no interface`() {
        assertEquals(
            "tracepath -6 -n -m 30 '2606:4700:4700::1111'",
            Commands.diagCommand(DiagProgram.TRACEPATH, "2606:4700:4700::1111", "pppoe-wan"),
        )
        assertEquals("tracepath -6 -n -m 30 'openwrt.org'", Commands.diagCommand(DiagProgram.TRACEPATH, "openwrt.org", null))
        assertNull(DiagProgram.TRACEPATH.interfaceFlag)
        assertEquals("tracepath -6", DiagProgram.TRACEPATH.runsAs)
        // The page says why the interface picker is greyed out, and that hops come in batches.
        val note = DiagProgram.TRACEPATH.note?.en().orEmpty()
        listOf("traceroute6", "tracepath -6", "interface", "batches", "Stop").forEach {
            assertTrue("the note names $it", note.contains(it))
        }
        // What a Stop looks for is what was exec'd.
        assertTrue(Commands.diagStop(79, DiagProgram.TRACEPATH).contains("/comm 2>/dev/null)\" = tracepath ]"))
    }

    @Test
    fun `Traceroute6 runs busybox's traceroute6 wherever the router has it, and tracepath only where it doesn't`() {
        val bare = DiagProbe(setOf("ping", "traceroute", "nslookup"), ipv6Up = true, links = emptyList())
        assertNull(DiagProgram.of(DiagTool.TRACEROUTE6, bare))
        val tracepath = bare.copy(tools = bare.tools + "tracepath")
        assertEquals(DiagProgram.TRACEPATH, DiagProgram.of(DiagTool.TRACEROUTE6, tracepath))
        assertEquals(DiagProgram.TRACEROUTE6, DiagProgram.of(DiagTool.TRACEROUTE6, tracepath.copy(tools = tracepath.tools + "traceroute6")))
        // It stands in for traceroute6 alone: the IPv4 Traceroute stays busybox's.
        assertEquals(DiagProgram.TRACEROUTE, DiagProgram.of(DiagTool.TRACEROUTE, tracepath))
    }

    @Test
    fun `the iputils-tracepath offer says what changes on the router, and that ping doesn't`() {
        assertEquals("iputils-tracepath", DiagOffer.TRACEROUTE6.pkg)
        assertEquals(DiagTool.TRACEROUTE6, DiagOffer.TRACEROUTE6.tool)
        assertEquals(DiagProgram.TRACEPATH, DiagOffer.TRACEROUTE6.program)
        val text = DiagOffer.TRACEROUTE6.consent.en()
        listOf("/usr/bin/tracepath", "ping, traceroute", "stay as they are", "tracepath -6", "interface", "batches").forEach {
            assertTrue("the consent text names $it", text.contains(it))
        }
        // One offer per package: each goes through the plan on its own.
        assertEquals(listOf(DiagTool.PING6, DiagTool.TRACEROUTE6), DiagOffer.entries.map { it.tool })
    }

    @Test
    fun `the iputils-ping offer says what changes on the router, ping itself included`() {
        assertEquals("iputils-ping", DiagOffer.PING6.pkg)
        assertEquals(DiagProgram.IPUTILS_PING6, DiagOffer.PING6.program)
        val text = DiagOffer.PING6.consent.en()
        listOf("/usr/bin/ping", "kmod-crypto-md5", "/bin/ping", "terminal", "scripts", "ping -4", "ping -6").forEach {
            assertTrue("the consent text names $it", text.contains(it))
        }
    }

    private fun plan(pm: String, text: String, pkg: String = "iputils-ping") = Parsers.installPlan(
        mapOf(
            "pm" to pm, "plan" to text, "sizes" to "$pkg|71680 B",
            "df" to "/dev/ubi0_3  86392  2532  79476  3% /overlay",
        ),
        pkg,
    )

    /**
     * iputils-ping needs kmod-crypto-md5, and a module is built for one kernel. On a source-built
     * or vendor image the kmods feed the router points at has no build for its kernel: the plan
     * fails on the module, not on the feed or the connection.
     */
    @Test
    fun `a plan that fails for want of a kernel module names the module, on apk and on opkg`() {
        val missing = "iputils-ping needs the kernel module kmod-crypto-md5, which the %s feed has no build of " +
            "for this router's kernel."
        // apk-tools 3 (25.12), as its error printer words a dependency no repository has.
        assertEquals(
            missing.format("apk"),
            plan(
                "apk",
                "ERROR: unable to select packages:\n  kmod-crypto-md5 (no such package):\n" +
                    "    required by: iputils-ping-20250605-r1[kmod-crypto-md5]",
            ).problem?.en(),
        )
        // A module that is there but built for another kernel. Not captured from a router: put
        // together from what apk-tools' commit.c prints, the kernel=… dependency as 25.12's
        // kernel.mk writes it.
        assertEquals(
            missing.format("apk"),
            plan(
                "apk",
                "ERROR: unable to select packages:\n  kernel-6.12.112~0b4c9e1d2a3f5e6d7c8b9a0f1e2d3c4b-r1:\n" +
                    "    breaks: kmod-crypto-md5-6.12.112-r1[kernel=6.12.112~f0a7348f9cb959e1bf4d0447669b031e-r1]",
            ).problem?.en(),
        )
        // opkg (24.10) says it is installing before it looks at dependencies, so this plan used
        // to read as fine and offer Install.
        val opkgHead = "Installing iputils-ping (20240905-r1) to root...\n" +
            "Downloading https://downloads.openwrt.org/releases/24.10.8/packages/aarch64_cortex-a53/base/" +
            "iputils-ping_20240905-r1_aarch64_cortex-a53.ipk\n" +
            "Collected errors:\n * satisfy_dependencies_for: Cannot satisfy the following dependencies for iputils-ping:\n"
        val opkgTail = "\n * opkg_install_cmd: Cannot install package iputils-ping."
        assertEquals(missing.format("opkg"), plan("opkg", opkgHead + " * \tkmod-crypto-md5" + opkgTail).problem?.en())
        // A module the feed has, for another kernel: opkg lists only the kernel it wants.
        assertEquals(
            "iputils-ping needs a kernel module the opkg feed has no build of for this router's kernel.",
            plan("opkg", opkgHead + " * \tkernel (= 6.6.144~43cbcde0affaaf16309bb4ab09799e9a-r1)" + opkgTail).problem?.en(),
        )
    }

    @Test
    fun `other plan failures, and plans that pull a module in, are not put down to the kernel`() {
        // The package itself missing: the feed's, whatever it is called.
        listOf(
            plan("apk", "ERROR: unable to select packages:\n  iputils-tracepath (no such package):\n    required by: world[iputils-tracepath]", "iputils-tracepath"),
            plan("apk", "ERROR: unable to select packages:\n  kmod-wireguard (no such package):\n    required by: world[kmod-wireguard]", "kmod-wireguard"),
            plan("apk", "ERROR: unable to select packages"),
            plan("opkg", "Unknown package 'iputils-ping'.\nCollected errors:\n * opkg_install_cmd: Cannot install package iputils-ping."),
        ).forEach { assertFalse(it.problem!!.en(), it.problem!!.en().contains("kernel")) }
        // A module that resolves is just part of the install.
        assertNull(
            plan(
                "apk",
                "(1/2) Installing kmod-crypto-md5 (6.12.112-r1)\n(2/2) Installing iputils-ping (20250605-r1)\nOK: 33.4 MiB in 193 packages",
            ).problem?.en(),
        )
    }

    @Test
    fun `the builder refuses a target or interface the validator would`() {
        listOf("-f", "--help", ";reboot", "\$(x)", "a b", "x".repeat(300), "0x7f000001").forEach { target ->
            try {
                Commands.diagCommand(DiagProgram.PING, target, null)
                fail("built a command for $target")
            } catch (_: IllegalArgumentException) {
            }
        }
        listOf("-x", "a b", "br-lan;reboot").forEach { device ->
            try {
                Commands.diagCommand(DiagProgram.PING, "1.1.1.1", device)
                fail("built a command with interface $device")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `a run prints its PID, then becomes the tool, with stderr joined`() {
        val cmd = Commands.diagCommand(DiagProgram.PING, "openwrt.org", "pppoe-wan")
        assertEquals(
            "echo '___wrt___ pid' \$\$; exec ping -4 -c 5 -I 'pppoe-wan' 'openwrt.org' 2>&1",
            Commands.diagRun(cmd),
        )
        // What the screen shows is in the line verbatim.
        assertTrue(Commands.diagRun(cmd).contains(cmd))
    }

    @Test
    fun `stop signals exactly that PID, only while it is still the tool, and looks again`() {
        assertEquals(
            "p=4242; ours() { [ \"\$(cat /proc/\$p/comm 2>/dev/null)\" = ping ]; }; " +
                "ours && kill -INT \$p 2>/dev/null; sleep 1; " +
                "ours && kill -KILL \$p 2>/dev/null && sleep 1; " +
                "if ours; then echo running; else echo gone; fi",
            Commands.diagStop(4242, DiagProgram.PING),
        )
        assertTrue(Commands.diagStop(77, DiagProgram.TRACEROUTE6).contains("= traceroute6 ]"))
        // What was exec'd, not the chip: a `ping -6` is a ping.
        assertTrue(Commands.diagStop(78, DiagProgram.IPUTILS_PING6).contains("= ping ]"))
        listOf(0, 1, -5).forEach { pid ->
            try {
                Commands.diagStop(pid, DiagProgram.PING)
                fail("signalled pid $pid")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `the probe asks for every tool, the v6 default route and the interfaces`() {
        val probe = Commands.DIAG_PROBE
        // Busybox's five applets, and iputils' tracepath, which stands in for traceroute6.
        assertTrue(probe.contains("for t in ping traceroute nslookup ping6 traceroute6 tracepath; do command -v \$t"))
        assertTrue(probe.contains("ip -6 route show default"))
        assertTrue(probe.contains("ubus call network.interface dump"))
        // Which ping `ping` is: iputils' names itself, busybox's refuses -V.
        assertTrue(probe.contains("echo ___wrt___ ping; ping -V 2>/dev/null | head -n 1"))
    }

    @Test
    fun `the probe tells iputils' ping from busybox's`() {
        val iputils = Parsers.diagProbe("___wrt___ tools\nping\n___wrt___ ping\nping from iputils 20240905\n___wrt___ v6\n___wrt___ dump\n{}")
        assertTrue(iputils.iputilsPing)
        assertFalse(Parsers.diagProbe("___wrt___ tools\nping\n___wrt___ ping\n___wrt___ v6\n___wrt___ dump\n{}").iputilsPing)
        assertFalse(Parsers.diagProbe("").iputilsPing)
    }

    // ---------------------------------------------------------------- parsers

    @Test
    fun `the probe reads tools, IPv6 and interfaces`() {
        val out = listOf(
            "___wrt___ tools", "ping", "traceroute", "nslookup", "ping6",
            "___wrt___ v6", "default from 2a02:8071:b3c::/56 via fe80::1 dev pppoe-wan proto static metric 512",
            "___wrt___ dump", WAN_DUMP,
        ).joinToString("\n")
        val p = Parsers.diagProbe(out)
        assertEquals(setOf("ping", "traceroute", "nslookup", "ping6"), p.tools)
        assertTrue(p.ipv6Up)
        assertEquals(listOf("lan", "wan", "wan6", "wwan"), p.links.map { it.name })

        val noV6 = Parsers.diagProbe("___wrt___ tools\nping\n___wrt___ v6\n___wrt___ dump\n{}")
        assertFalse(noV6.ipv6Up)
        assertTrue(noV6.links.isEmpty())
        assertFalse(Parsers.diagProbe("").ipv6Up)
    }

    @Test
    fun `busybox and iputils replies are read, v4 and v6`() {
        assertEquals(PingReply(0, 18.412, false), Parsers.pingReply("64 bytes from 64.226.122.113: seq=0 ttl=52 time=18.412 ms"))
        assertEquals(
            PingReply(3, 12.345, false),
            Parsers.pingReply("64 bytes from 2606:4700:4700::1111: seq=3 ttl=57 time=12.345 ms"),
        )
        // iputils counts from 1, and names the address that answers unless told -n.
        assertEquals(PingReply(0, 11.1, false), Parsers.pingReply("64 bytes from 1.1.1.1: icmp_seq=1 ttl=57 time=11.1 ms"))
        assertEquals(
            PingReply(1, 11.4, false),
            Parsers.pingReply("64 bytes from one.one.one.one (1.1.1.1): icmp_seq=2 ttl=57 time=11.4 ms"),
        )
        assertEquals(PingReply(2, 19.104, true), Parsers.pingReply("64 bytes from 1.1.1.1: seq=2 ttl=52 time=19.104 ms (DUP!)"))
        assertNull(Parsers.pingReply("PING openwrt.org (64.226.122.113): 56 data bytes"))
        assertNull(Parsers.pingReply("5 packets transmitted, 5 packets received, 0% packet loss"))
        assertNull(Parsers.pingReply("round-trip min/avg/max = 17.936/18.484/19.104 ms"))
        assertNull(Parsers.pingReply("ping: bad address 'nope.invalid'"))
    }

    @Test
    fun `the summary line is read from busybox and iputils`() {
        assertEquals(PingSummary(5, 4, 20), Parsers.pingSummary("5 packets transmitted, 4 packets received, 20% packet loss"))
        assertEquals(PingSummary(5, 5, 0), Parsers.pingSummary("5 packets transmitted, 5 packets received, 2 duplicates, 0% packet loss"))
        assertEquals(PingSummary(5, 5, 0), Parsers.pingSummary("5 packets transmitted, 5 received, 0% packet loss, time 4005ms"))
        assertEquals(PingSummary(3, 0, 100), Parsers.pingSummary("3 packets transmitted, 0 packets received, 100% packet loss"))
        assertNull(Parsers.pingSummary("--- 1.1.1.1 ping statistics ---"))
    }

    /** A number no Int holds makes the line no summary, rather than a parser exception that fails the run. */
    @Test
    fun `a summary-shaped line with a number too big for an Int is not read as one`() {
        assertNull(Parsers.pingSummary("99999999999 packets transmitted, 1 received, 0% packet loss"))
        assertNull(Parsers.pingSummary("5 packets transmitted, 99999999999 packets received, 0% packet loss"))
        assertNull(Parsers.pingSummary("5 packets transmitted, 5 packets received, 99999999999% packet loss"))
    }

    @Test
    fun `busybox traceroute's hops are counted, the header and the stars of no answer as busybox prints them`() {
        val lines = listOf(
            "traceroute to 1.1.1.1 (1.1.1.1), 30 hops max, 38 byte packets",
            " 1  192.168.1.1  0.512 ms",
            " 2  *",
            " 3  10.20.0.1  5.101 ms !H",
        )
        assertEquals(3, Parsers.traceHops(lines))
        assertEquals(0, Parsers.traceHops(listOf("traceroute: bad address 'openwrt.org'")))
    }

    /**
     * tracepath prints a hop once per probe that came back, again after a path MTU drop, and
     * its own MTU first as `1?: [LOCALHOST]`, which is no hop. A hop is counted once.
     */
    @Test
    fun `tracepath's hops are counted once each, whether it got there or ran out of hops`() {
        val reached = listOf(
            " 1?: [LOCALHOST]                      pmtu 1500",
            " 1:  2a02:8071:b3c::1                                      0.512ms ",
            " 1:  2a02:8071:b3c::1                                      0.480ms ",
            " 2:  2001:db8:1::1                                         8.120ms pmtu 1492",
            " 2:  2001:db8:1::1                                         8.004ms asymm  3 ",
            " 3:  no reply",
            " 4?: 2001:db8:2::1                                         9.211ms ",
            " 5:  2606:4700:4700::1111                                  9.870ms reached",
            "     Resume: pmtu 1492 hops 5 back 5 ",
        )
        assertEquals(5, Parsers.traceHops(reached))

        val tooFar = listOf(" 1?: [LOCALHOST]                      pmtu 1500") +
            (1..30).map { String.format(java.util.Locale.US, "%2d:  no reply", it) } +
            listOf("     Too many hops: pmtu 1500", "     Resume: pmtu 1500 ")
        assertEquals(30, Parsers.traceHops(tooFar))

        // A LOCALHOST line further on, after an MTU drop, is no hop either.
        assertEquals(1, Parsers.traceHops(listOf(" 1:  2a02:8071:b3c::1   0.512ms ", "10?: [LOCALHOST]                      pmtu 1280")))
        // Only its own MTU so far: no hop has answered or been given up on yet.
        assertEquals(0, Parsers.traceHops(listOf(" 1?: [LOCALHOST]                      pmtu 1500")))
        assertEquals(0, Parsers.traceHops(listOf("tracepath: openwrt.org: Name does not resolve")))
    }

    @Test
    fun `only the run's own PID line is taken as one`() {
        assertEquals(4242, Parsers.diagPid("___wrt___ pid 4242"))
        assertEquals(31712, Parsers.diagPid("___wrt___ pid 31712 "))
        assertNull(Parsers.diagPid("___wrt___ pid 12a"))
        assertNull(Parsers.diagPid("___wrt___ pid "))
        assertNull(Parsers.diagPid("___wrt___ pid 1"))
        assertNull(Parsers.diagPid("___wrt___ pid -1"))
        assertNull(Parsers.diagPid("___wrt___ pid 99999999999"))
        assertNull(Parsers.diagPid("pid 4242"))
        assertNull(Parsers.diagPid("64 bytes from 1.1.1.1: seq=0 ttl=52 time=1 ms"))
    }

    // ---------------------------------------------------------------- live ping numbers

    @Test
    fun `min, avg, max and loss fill in as replies land`() {
        var s = PingStats()
        assertNull(s.lossPct)
        assertNull(s.avgMs)
        s = s.add("PING openwrt.org (64.226.122.113): 56 data bytes")
        s = s.add("64 bytes from 64.226.122.113: seq=0 ttl=52 time=18.412 ms")
        s = s.add("64 bytes from 64.226.122.113: seq=1 ttl=52 time=17.936 ms")
        s = s.add("64 bytes from 64.226.122.113: seq=2 ttl=52 time=19.104 ms")
        assertEquals(3, s.replies)
        assertEquals(17.936, s.minMs!!, 1e-9)
        assertEquals(19.104, s.maxMs!!, 1e-9)
        assertEquals((18.412 + 17.936 + 19.104) / 3, s.avgMs!!, 1e-9)
        assertEquals(0, s.lossPct)
    }

    /** busybox prints nothing for a request that timed out; the gap in seq numbers is the loss. */
    @Test
    fun `loss so far is counted from gaps, a duplicate is not a reply, and the summary has the last word`() {
        var s = PingStats()
        s = s.add("64 bytes from 1.1.1.1: seq=0 ttl=52 time=10.000 ms")
        s = s.add("64 bytes from 1.1.1.1: seq=0 ttl=52 time=40.000 ms (DUP!)")
        s = s.add("64 bytes from 1.1.1.1: seq=3 ttl=52 time=20.000 ms")
        assertEquals(2, s.replies)
        assertEquals(50, s.lossPct) // 4 sent (0..3), 2 back
        assertEquals(20.0, s.maxMs!!, 1e-9)
        s = s.add("")
        s = s.add("--- 1.1.1.1 ping statistics ---")
        s = s.add("5 packets transmitted, 2 packets received, 1 duplicates, 60% packet loss")
        assertEquals(60, s.lossPct)
        assertEquals(5, s.summary!!.transmitted)
        assertEquals(2, s.replies)
    }

    @Test
    fun `a ping with no reply at all reads as total loss once it says so`() {
        var s = PingStats()
        s = s.add("PING 192.0.2.1 (192.0.2.1): 56 data bytes")
        assertNull(s.lossPct)
        s = s.add("5 packets transmitted, 0 packets received, 100% packet loss")
        assertEquals(100, s.lossPct)
        assertEquals(0, s.replies)
        assertNull(s.minMs)
    }
}
