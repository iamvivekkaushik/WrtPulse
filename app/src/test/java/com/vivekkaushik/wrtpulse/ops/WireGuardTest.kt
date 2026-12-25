package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** Keys that look like wg's and say what they are, so a leak is easy to find in any output. */
internal object WgKeys {
    const val PRIV = "PRIVATEkeyOFwg0PRIVATEkeyOFwg0PRIVATEkey0w0="
    const val PRIV1 = "PRIVATEkeyOFwg1PRIVATEkeyOFwg1PRIVATEkey1w1="
    const val PSK = "PRESHAREDkeyPIXELPRESHAREDkeyPIXELPRESHAR0="
    const val PSK1 = "PRESHAREDkeyOFFICEPRESHAREDkeyOFFICEPRESHA0="
    const val PUB_IF = "hG7fQ2xkV1pRzYqN0aS3dL5eW8tK9mJ2cU4vKq4TzAM="
    const val PUB_PIXEL = "kP3vXw2nY7rT1sQ9wE5uI8oP4aS6dF2gH0jK3l8d9xQ="
    const val PUB_THINK = "Zt81LmQeR4tY6uI8oP0aS2dF4gH6jK8lZ0xC2v47fKc="
    const val PUB_NEW = "Nw5aB7cD9eF1gH3iJ5kL7mN9oP1qR3sT5uV7wX9yZ1A="
    const val PUB_OFF = "Of2aB4cD6eF8gH0iJ2kL4mN6oP8qR0sT2uV4wX6yZ8B="
    const val PUB_OFFICE = "Fc3aB5cD7eF9gH1iJ3kL5mN7oP9qR1sT3uV5wX7yZ9C="

    val SECRETS = listOf(PRIV, PRIV1, PSK, PSK1)
}

/** The router's clock in the fixtures below. */
internal const val WG_NOW = 1_764_700_000L

/** `wg show all dump` as wg prints it on the router: private key and preshared key included. */
internal val WG_RAW_DUMP = listOf(
    "wg0\t${WgKeys.PRIV}\t${WgKeys.PUB_IF}\t51820\toff",
    "wg0\t${WgKeys.PUB_PIXEL}\t${WgKeys.PSK}\t203.0.113.38:38412\t10.8.0.2/32\t${WG_NOW - 42}\t1200000000\t148000000\toff",
    "wg0\t${WgKeys.PUB_THINK}\t(none)\t198.51.100.117:53310\t10.8.0.4/32\t${WG_NOW - 6 * 86_400}\t3400000000\t212000000\t25",
    "wg0\t${WgKeys.PUB_NEW}\t(none)\t(none)\t10.8.0.5/32,fd00::5/128\t0\t0\t0\toff",
).joinToString("\n")

/** `uci show network` on the same router, secrets and all. */
internal val WG_RAW_UCI = """
    network.loopback=interface
    network.loopback.device='lo'
    network.loopback.proto='static'
    network.lan=interface
    network.lan.device='br-lan'
    network.lan.proto='static'
    network.lan.ipaddr='192.168.1.1'
    network.wg0=interface
    network.wg0.proto='wireguard'
    network.wg0.private_key='${WgKeys.PRIV}'
    network.wg0.listen_port='51820'
    network.wg0.addresses='10.8.0.1/24' 'fd00::1/64'
    network.@wireguard_wg0[0]=wireguard_wg0
    network.@wireguard_wg0[0].description='pixel-8'
    network.@wireguard_wg0[0].public_key='${WgKeys.PUB_PIXEL}'
    network.@wireguard_wg0[0].preshared_key='${WgKeys.PSK}'
    network.@wireguard_wg0[0].allowed_ips='10.8.0.2/32'
    network.@wireguard_wg0[0].route_allowed_ips='1'
    network.@wireguard_wg0[1]=wireguard_wg0
    network.@wireguard_wg0[1].description='old-thinkpad'
    network.@wireguard_wg0[1].public_key='${WgKeys.PUB_THINK}'
    network.@wireguard_wg0[1].allowed_ips='10.8.0.4/32'
    network.@wireguard_wg0[1].endpoint_host='198.51.100.117'
    network.@wireguard_wg0[1].endpoint_port='53310'
    network.@wireguard_wg0[2]=wireguard_wg0
    network.@wireguard_wg0[2].description='spare'
    network.@wireguard_wg0[2].public_key='${WgKeys.PUB_OFF}'
    network.@wireguard_wg0[2].allowed_ips='10.8.0.9/32'
    network.@wireguard_wg0[2].disabled='1'
    network.wg1=interface
    network.wg1.proto='wireguard'
    network.wg1.private_key='${WgKeys.PRIV1}'
    network.wg1.addresses='10.9.0.1/24'
    network.wg1.listen_port='51821'
    network.office=wireguard_wg1
    network.office.public_key='${WgKeys.PUB_OFFICE}'
    network.office.preshared_key='${WgKeys.PSK1}'
    network.office.allowed_ips='10.9.0.0/24' '192.168.50.0/24'
    network.office.endpoint_host='2001:db8::50'
""".trimIndent()

class WireGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ---- the secrets never leave the router ----

    @Test
    fun `the dump filter blanks the private key and the preshared key, and keeps (none)`() {
        val out = runShell(dumpScript("awk"))
        assertNoSecret(out)
        val lines = out.trim().lines()
        assertEquals(4, lines.size)
        assertEquals("wg0\t${Commands.WG_HIDDEN}\t${WgKeys.PUB_IF}\t51820\toff", lines[0])
        assertEquals(Commands.WG_HIDDEN, lines[1].split('\t')[2])
        // No preshared key is still no preshared key.
        assertEquals("(none)", lines[2].split('\t')[2])
        // Everything else on a peer line comes through as wg printed it.
        assertEquals(WG_RAW_DUMP.lines()[1].split('\t').drop(3), lines[1].split('\t').drop(3))
    }

    @Test
    fun `the dump filter blanks both keys under busybox awk, which is what OpenWrt runs`() {
        assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        val out = runShell(dumpScript("$BUSYBOX awk"), shell = listOf(BUSYBOX, "sh", "-c"))
        assertNoSecret(out)
        assertEquals(4, out.trim().lines().size)
        assertTrue(out.contains("wg0\t${Commands.WG_HIDDEN}\t${WgKeys.PUB_IF}\t51820\toff"))
    }

    @Test
    fun `without the filter the fixture does carry the keys, so the checks above can fail`() {
        val file = tmp.newFile("raw").apply { writeText(WG_RAW_DUMP + "\n") }
        val out = runShell("cat '${file.path}'")
        assertTrue(out.contains(WgKeys.PRIV))
        assertTrue(out.contains(WgKeys.PSK))
    }

    @Test
    fun `a dump line of any other shape is dropped on the router, not passed on`() {
        // A future wg printing a sixth field on an interface line must not carry its key through.
        val odd = "wg0\t${WgKeys.PRIV}\t${WgKeys.PUB_IF}\t51820\toff\tnew-field\n" +
            "wg0\t${WgKeys.PUB_PIXEL}\t${WgKeys.PSK}\t(none)\n"
        val file = tmp.newFile("odd").apply { writeText(odd) }
        val out = runShell(Commands.WG_DUMP.replace(WG_SHOW, "cat '${file.path}'"))
        assertEquals("", out.trim())
    }

    @Test
    fun `the uci read keeps only the options the page shows, so neither key leaves the router`() {
        val out = runShell(uciScript("grep"))
        assertNoSecret(out)
        assertFalse(out.contains("private_key"))
        assertFalse(out.contains("preshared_key"))
        assertFalse(out.contains("route_allowed_ips"))
        // What the page needs is all still there.
        listOf(
            "network.wg0=interface",
            "network.wg0.proto='wireguard'",
            "network.wg0.addresses='10.8.0.1/24' 'fd00::1/64'",
            "network.wg0.listen_port='51820'",
            "network.@wireguard_wg0[0]=wireguard_wg0",
            "network.@wireguard_wg0[0].description='pixel-8'",
            "network.@wireguard_wg0[0].public_key='${WgKeys.PUB_PIXEL}'",
            "network.@wireguard_wg0[1].endpoint_port='53310'",
            "network.@wireguard_wg0[2].disabled='1'",
            "network.office=wireguard_wg1",
            "network.office.allowed_ips='10.9.0.0/24' '192.168.50.0/24'",
        ).forEach { assertTrue(it, out.lines().contains(it)) }
    }

    @Test
    fun `the uci read carries an interface's disabled and auto, and still no key`() {
        val uci = """
            network.wg2=interface
            network.wg2.proto='wireguard'
            network.wg2.private_key='${WgKeys.PRIV1}'
            network.wg2.disabled='1'
            network.wg2.auto='0'
        """.trimIndent()
        listOf("grep", "$BUSYBOX grep").forEach { grep ->
            if (grep.startsWith(BUSYBOX) && !File(BUSYBOX).canExecute()) return@forEach
            val out = runShell(uciScript(grep, uci)).lines()
            assertNoSecret(out.joinToString("\n"))
            assertTrue(grep, out.contains("network.wg2.disabled='1'"))
            assertTrue(grep, out.contains("network.wg2.auto='0'"))
        }
    }

    @Test
    fun `the uci read keeps the keys out under busybox grep too`() {
        assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        val out = runShell(uciScript("$BUSYBOX grep"), shell = listOf(BUSYBOX, "sh", "-c"))
        assertNoSecret(out)
        assertTrue(out.lines().contains("network.@wireguard_wg0[0].public_key='${WgKeys.PUB_PIXEL}'"))
    }

    @Test
    fun `the whole-network read drops both keys, keeps every other line and still fails when uci does`() {
        val file = tmp.newFile().apply { writeText(WG_RAW_UCI + "\n") }
        val kept = WG_RAW_UCI.lines().filterNot { "private_key" in it || "preshared_key" in it }
        listOf("grep", "$BUSYBOX grep").forEach { grep ->
            if (grep.startsWith(BUSYBOX) && !File(BUSYBOX).canExecute()) return@forEach
            val read = Commands.NETWORK_CONFIG.replace("| grep -vE", "| $grep -vE")
            assertEquals(kept, runShell("uci() { cat '${file.path}'; }; $read").trim().lines())
            assertEquals("failed", runShell("uci() { return 1; }; $read || echo failed").trim())
        }
    }

    @Test
    fun `the whole read, run as one command, brings back the state and neither secret`() {
        val out = runState(env = mapOf("SSH_CONNECTION" to "10.8.0.2 50022 10.8.0.1 22"))
        assertNoSecret(out)
        val state = Parsers.wgState(out)
        assertNoSecret(state.toString())
        assertEquals("10.8.0.2", state.client)
        // The route lookup was asked about the session's own address.
        assertEquals("wg0", state.clientDevice)
        assertTrue(state.routerNow > 1_700_000_000L)
        assertEquals(listOf("wg0", "wg1"), state.interfaces.map { it.name })
        assertEquals(listOf("pixel-8", "old-thinkpad", "spare", null), state.interfaces[0].peers.map { it.name })
        assertEquals(SessionPath.Over("wg0", "10.8.0.2"), WireGuard.sessionPath(state))
    }

    @Test
    fun `the whole read also works under busybox sh, awk and grep`() {
        assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        val out = runState(
            env = mapOf("SSH_CONNECTION" to "192.168.1.50 50022 192.168.1.1 22"),
            busybox = true,
        )
        assertNoSecret(out)
        val state = Parsers.wgState(out)
        assertEquals("192.168.1.50", state.client)
        assertEquals(3, state.interfaces[0].peers.count { it.live })
        assertEquals(SessionPath.Elsewhere("192.168.1.50"), WireGuard.sessionPath(state.copy(clientDevice = "br-lan")))
    }

    @Test
    fun `the client comes from SSH_CLIENT when SSH_CONNECTION is unset, a mapped IPv4 unwrapped`() {
        val out = runState(env = mapOf("SSH_CLIENT" to "::ffff:192.168.1.50 50022 22"))
        assertEquals("192.168.1.50", Parsers.wgState(out).client)
    }

    @Test
    fun `with no client address the read asks the kernel nothing and the path is unknown`() {
        val out = runState(env = emptyMap())
        val state = Parsers.wgState(out)
        assertNull(state.client)
        assertNull(state.clientDevice)
        assertEquals(SessionPath.Unknown, WireGuard.sessionPath(state))
    }

    @Test
    fun `the route is asked from the session's own address, so a rule that picks a table by source is followed`() {
        // wg0's routes in a table of their own, reached by a rule on wg0's address: asked from
        // that address the kernel answers wg0; asked from no address, the main table's WAN.
        val bySource = "if [ \"\$4 \$5\" = \"from 10.8.0.1\" ]; then echo \"\$3 from \$5 dev wg0 table 100\"; " +
            "else echo \"\$3 via 203.0.113.1 dev wan src 203.0.113.7\"; fi"
        val state = Parsers.wgState(runState(env = mapOf("SSH_CONNECTION" to "10.8.0.2 50022 10.8.0.1 22"), ip = bySource))
        assertEquals("wg0", state.clientDevice)
        assertEquals(SessionPath.Over("wg0", "10.8.0.2"), WireGuard.sessionPath(state))
    }

    @Test
    fun `the source is field 3 of SSH_CONNECTION, and SSH_CLIENT, whose field 3 is a port, gives none`() {
        fun asked(env: Map<String, String>) = Parsers.sections(runState(env = env, ip = "echo \"\$*\""))["route"].orEmpty().trim()
        assertEquals("route get 10.8.0.2 from 10.8.0.1", asked(mapOf("SSH_CONNECTION" to "10.8.0.2 50022 10.8.0.1 22")))
        assertEquals(
            "route get 192.168.1.50 from 192.168.1.1",
            asked(mapOf("SSH_CONNECTION" to "::ffff:192.168.1.50 50022 ::ffff:192.168.1.1 22")),
        )
        assertEquals("route get fd00::2 from fd00::1", asked(mapOf("SSH_CONNECTION" to "fd00::2 50022 fd00::1 22")))
        assertEquals("route get 192.168.1.50", asked(mapOf("SSH_CLIENT" to "192.168.1.50 50022 22")))
    }

    @Test
    fun `when the kernel won't answer for that source, no sourceless answer stands in and the subnets decide`() {
        val refusesSource = "if [ \"\$4\" = from ]; then echo 'RTNETLINK answers: Invalid argument' >&2; return 2; fi; " +
            "echo \"\$3 via 203.0.113.1 dev wan src 203.0.113.7\""
        val state = Parsers.wgState(runState(env = mapOf("SSH_CONNECTION" to "10.8.0.2 50022 10.8.0.1 22"), ip = refusesSource))
        assertNull(state.clientDevice)
        assertEquals(SessionPath.Over("wg0", "10.8.0.2"), WireGuard.sessionPath(state))
    }

    // ---- parsing ----

    @Test
    fun `the parser never yields a private or preshared key, even from an unfiltered dump`() {
        val dump = Parsers.wgDump(WG_RAW_DUMP)
        assertNoSecret(dump.toString())
        assertEquals(WgKeys.PUB_IF, dump.interfaces.single().publicKey)
        val merged = WireGuard.merge(Parsers.wgUci(Parsers.uciShow(WG_RAW_UCI)), dump)
        assertNoSecret(merged.toString())
    }

    @Test
    fun `dump lines become interfaces and peers`() {
        val dump = Parsers.wgDump(filtered(WG_RAW_DUMP))
        assertEquals(WgDumpInterface("wg0", WgKeys.PUB_IF, 51820), dump.interfaces.single())
        val (pixel, think, new) = dump.peers
        assertEquals(
            WgDumpPeer("wg0", WgKeys.PUB_PIXEL, "203.0.113.38:38412", listOf("10.8.0.2/32"), WG_NOW - 42, 1_200_000_000L, 148_000_000L),
            pixel,
        )
        assertEquals(WG_NOW - 6 * 86_400, think.latestHandshake)
        assertEquals("198.51.100.117:53310", think.endpoint)
        assertNull(new.endpoint)
        assertEquals(listOf("10.8.0.5/32", "fd00::5/128"), new.allowedIps)
        assertEquals(0L, new.latestHandshake)
    }

    @Test
    fun `none fields, an IPv6 endpoint and lines of other shapes`() {
        val dump = Parsers.wgDump(
            listOf(
                "wg2\t(none)\t(none)\t0\toff",
                "wg2\t${WgKeys.PUB_NEW}\t(none)\t[2001:db8::1]:51820\t(none)\t0\t0\t0\toff",
                "wg2\tshort\tline",
                "",
                "\t\t\t\t",
            ).joinToString("\n")
        )
        assertEquals(WgDumpInterface("wg2", null, null), dump.interfaces.single())
        val peer = dump.peers.single()
        assertEquals("[2001:db8::1]:51820", peer.endpoint)
        assertEquals(emptyList<String>(), peer.allowedIps)
    }

    @Test
    fun `uci gives the WireGuard interfaces and their peers, named or not, in order`() {
        val uci = Parsers.wgUci(Parsers.uciShow(filteredUci()))
        assertEquals(
            listOf(
                WgUciInterface("wg0", listOf("10.8.0.1/24", "fd00::1/64"), 51820),
                WgUciInterface("wg1", listOf("10.9.0.1/24"), 51821),
            ),
            uci.interfaces,
        )
        assertEquals(listOf("@wireguard_wg0[0]", "@wireguard_wg0[1]", "@wireguard_wg0[2]", "office"), uci.peers.map { it.section })
        val (pixel, think, spare, office) = uci.peers
        assertEquals("pixel-8", pixel.description)
        assertNull(pixel.endpoint)
        assertEquals("198.51.100.117:53310", think.endpoint)
        assertTrue(spare.disabled)
        assertFalse(think.disabled)
        assertEquals("wg1", office.iface)
        assertNull(office.description)
        // No port in uci: wg's default; an IPv6 host is bracketed the way wg prints it.
        assertEquals("[2001:db8::50]:51820", office.endpoint)
        assertEquals(listOf("10.9.0.0/24", "192.168.50.0/24"), office.allowedIps)
    }

    @Test
    fun `a uci list written as one string of words, a peer with no key, and a non-WireGuard interface`() {
        val uci = Parsers.wgUci(
            Parsers.uciShow(
                """
                network.wan=interface
                network.wan.proto='dhcp'
                network.wgx=interface
                network.wgx.proto='wireguard'
                network.wgx.addresses='10.7.0.1/24 fd07::1/64'
                network.@wireguard_wgx[0]=wireguard_wgx
                network.@wireguard_wgx[0].description='half-made'
                """.trimIndent()
            )
        )
        assertEquals(listOf(WgUciInterface("wgx", listOf("10.7.0.1/24", "fd07::1/64"), null)), uci.interfaces)
        assertEquals(emptyList<WgUciPeer>(), uci.peers)
    }

    @Test
    fun `an interface uci names in a way no command line takes is left out, so no card builds one`() {
        val long = "w".repeat(65)
        val uci = Parsers.wgUci(
            Parsers.uciShow(
                """
                network.@interface[2]=interface
                network.@interface[2].proto='wireguard'
                network.$long=interface
                network.$long.proto='wireguard'
                network.wg0=interface
                network.wg0.proto='wireguard'
                """.trimIndent()
            )
        )
        assertEquals(listOf("wg0"), uci.interfaces.map { it.name })
        // The card builds ifup and ifdown for every interface uci has, while it composes.
        WireGuard.merge(uci, WgDump(emptyList(), emptyList())).filter { it.inUci }.forEach {
            Commands.wgUp(it.name)
            Commands.wgDown(it.name)
        }
    }

    @Test
    fun `an interface off on purpose, disabled for '1' or 'true' as netifd reads it, or auto '0' and left to be started`() {
        val uci = Parsers.wgUci(
            Parsers.uciShow(
                """
                network.wg1=interface
                network.wg1.proto='wireguard'
                network.wg1.disabled='1'
                network.wg2=interface
                network.wg2.proto='wireguard'
                network.wg2.auto='0'
                network.wg3=interface
                network.wg3.proto='wireguard'
                network.wg3.disabled='yes'
                network.wg3.auto='off'
                network.wg4=interface
                network.wg4.proto='wireguard'
                network.wg4.disabled='true'
                """.trimIndent()
            )
        )
        // wg4: netifd skips 'true' since July 2026, and the page reads it as disabled on any netifd.
        assertEquals(
            listOf(true to true, false to false, false to true, true to true),
            uci.interfaces.map { it.disabled to it.autostart },
        )
        val merged = WireGuard.merge(uci, WgDump(emptyList(), emptyList()))
        assertEquals(listOf(true, false, false, true), merged.map { it.disabled })
        assertEquals(listOf(true, false, true, true), merged.map { it.autostart })
        // Down on purpose, wg1, wg2 and wg4 leave the hub calm; wg3, which netifd would run, doesn't.
        val state = WgState(WG_NOW, "/usr/bin/wg", null, null, merged)
        assertFalse(WireGuard.hubWarns(state.copy(interfaces = merged.filter { it.name != "wg3" })))
        assertTrue(WireGuard.hubWarns(state))
        assertEquals("0 of 4 up · no peers", WireGuard.hubSummary(state).en())
    }

    @Test
    fun `an apostrophe uci escapes in a peer's name or endpoint host comes back as itself`() {
        val uci = Parsers.wgUci(
            Parsers.uciShow(
                """
                network.@wireguard_wg0[0]=wireguard_wg0
                network.@wireguard_wg0[0].description='lab'\''s tablet'
                network.@wireguard_wg0[0].public_key='${WgKeys.PUB_PIXEL}'
                network.@wireguard_wg0[0].endpoint_host='odd'\''host'
                """.trimIndent()
            )
        )
        val peer = uci.peers.single()
        assertEquals("lab's tablet", peer.description)
        assertEquals("odd'host:51820", peer.endpoint)
    }

    @Test
    fun `a name that holds uci's escape itself is undone once, so it comes back as typed`() {
        // Typed as a'\''b: uci prints each of its three quotes as '\''.
        val uci = Parsers.wgUci(
            Parsers.uciShow(
                """
                network.@wireguard_wg0[0]=wireguard_wg0
                network.@wireguard_wg0[0].description='a'\''\'\'''\''b'
                network.@wireguard_wg0[0].public_key='${WgKeys.PUB_PIXEL}'
                """.trimIndent()
            )
        )
        assertEquals("""a'\''b""", uci.peers.single().description)
    }

    @Test
    fun `ifstatus says up, down with netifd's errors, pending, or doesn't know the interface`() {
        assertEquals(
            WgIfStatus(up = true, pending = false, uptimeS = 3, errors = emptyList()),
            Parsers.ifStatus("""{ "up": true, "pending": false, "available": true, "uptime": 3, "l3_device": "wg0" }"""),
        )
        assertEquals(
            WgIfStatus(up = false, pending = false, uptimeS = null, errors = listOf("NO_DEVICE")),
            Parsers.ifStatus("""{ "up": false, "pending": false, "errors": [ { "subsystem": "interface", "code": "NO_DEVICE" } ] }"""),
        )
        assertTrue(Parsers.ifStatus("""{ "up": false, "pending": true }""")!!.pending)
        assertNull(Parsers.ifStatus("Interface wg9 not found"))
        assertNull(Parsers.ifStatus(""))
    }

    // ---- merging uci with the dump ----

    @Test
    fun `an up interface takes wg's numbers and uci's names`() {
        val wg0 = state().interfaces[0]
        assertTrue(wg0.up)
        assertTrue(wg0.inUci)
        assertEquals(WgKeys.PUB_IF, wg0.publicKey)
        assertEquals(51820, wg0.listenPort)
        assertEquals(listOf("10.8.0.1/24", "fd00::1/64"), wg0.addresses)
        val byKey = wg0.peers.associateBy { it.publicKey }
        val pixel = byKey.getValue(WgKeys.PUB_PIXEL)
        assertEquals("pixel-8", pixel.name)
        // The endpoint wg last heard the peer from, not uci's (it has none).
        assertEquals("203.0.113.38:38412", pixel.endpoint)
        assertEquals(1_200_000_000L, pixel.rxBytes)
        assertTrue(pixel.live)
        // In uci and disabled: shown, never live.
        val spare = byKey.getValue(WgKeys.PUB_OFF)
        assertTrue(spare.disabled)
        assertFalse(spare.live)
        assertNull(spare.latestHandshake)
        // Live and not in uci: shown last, without a name.
        assertEquals(WgKeys.PUB_NEW, wg0.peers.last().publicKey)
        assertNull(wg0.peers.last().name)
    }

    @Test
    fun `an interface uci has and wg doesn't is down, with uci's address, port and peers`() {
        val wg1 = state().interfaces[1]
        assertFalse(wg1.up)
        assertTrue(wg1.inUci)
        assertEquals(listOf("10.9.0.1/24"), wg1.addresses)
        assertEquals(51821, wg1.listenPort)
        assertNull(wg1.publicKey)
        val office = wg1.peers.single()
        assertFalse(office.live)
        assertEquals("[2001:db8::50]:51820", office.endpoint)
        assertEquals("—", WireGuard.handshakeLabel(office, WG_NOW).en())
    }

    @Test
    fun `an interface wg runs that uci doesn't have can't be managed by netifd`() {
        val merged = WireGuard.merge(WgUci(emptyList(), emptyList()), Parsers.wgDump(filtered(WG_RAW_DUMP)))
        assertEquals(1, merged.size)
        assertFalse(merged[0].inUci)
        assertTrue(merged[0].up)
        assertEquals(3, merged[0].peers.size)
    }

    // ---- handshake ages, by the router's clock ----

    @Test
    fun `fresh is three minutes, a day is dimmed, never is said in words`() {
        fun look(h: Long?) = WireGuard.look(peer(handshake = h), WG_NOW)
        assertEquals(HandshakeLook.FRESH, look(WG_NOW - 42))
        assertEquals(HandshakeLook.FRESH, look(WG_NOW - 180))
        assertEquals(HandshakeLook.RECENT, look(WG_NOW - 181))
        assertEquals(HandshakeLook.RECENT, look(WG_NOW - 86_399))
        assertEquals(HandshakeLook.OLD, look(WG_NOW - 86_400))
        assertEquals(HandshakeLook.NEVER, look(0))
        assertEquals(HandshakeLook.NOT_LIVE, look(null))
        // A router clock stepped back after the handshake reads as just now, not negative.
        assertEquals(HandshakeLook.FRESH, look(WG_NOW + 30))
        assertEquals("0 s ago", WireGuard.handshakeLabel(peer(handshake = WG_NOW + 30), WG_NOW).en())
        assertEquals("never", WireGuard.handshakeLabel(peer(handshake = 0), WG_NOW).en())
        // No router clock in the read: no age, rather than one against 1970.
        assertEquals("—", WireGuard.handshakeLabel(peer(handshake = WG_NOW - 42), 0).en())
    }

    @Test
    fun `ages read in the design's units`() {
        assertEquals("42 s ago", WireGuard.ageLabel(42).en())
        assertEquals("59 s ago", WireGuard.ageLabel(59).en())
        assertEquals("1 min ago", WireGuard.ageLabel(60).en())
        assertEquals("59 min ago", WireGuard.ageLabel(3_599).en())
        assertEquals("1 h ago", WireGuard.ageLabel(3_600).en())
        assertEquals("23 h ago", WireGuard.ageLabel(86_399).en())
        assertEquals("6 d ago", WireGuard.ageLabel(6 * 86_400 + 5).en())
    }

    // ---- the hub card ----

    @Test
    fun `the hub card says how many peers were seen within a day of the read`() {
        // pixel-8 (42 s), old-thinkpad (6 d), the unnamed one (never); spare is disabled.
        val wg0Only = state().let { it.copy(interfaces = it.interfaces.take(1)) }
        assertEquals("wg0 up · 1 of 3 peers seen in 24 h", WireGuard.hubSummary(wg0Only).en())
        assertFalse(WireGuard.hubWarns(wg0Only))
        // Two interfaces are counted, not named: named, the line ran past the card's width.
        assertEquals("1 of 2 up · 1 of 4 peers seen in 24 h", WireGuard.hubSummary(state()).en())
        assertTrue(WireGuard.hubWarns(state()))
    }

    @Test
    fun `a day is counted to the second, on the boundary the page dims at`() {
        fun summary(vararg handshakes: Long) = WireGuard.hubSummary(
            WgState(WG_NOW, "/usr/bin/wg", null, null, listOf(iface("wg0", up = true, peers = handshakes.map { peer(handshake = it) })))
        ).en()
        assertEquals("wg0 up · 1 of 1 peer seen in 24 h", summary(WG_NOW - 86_399))
        assertEquals("wg0 up · 0 of 1 peer seen in 24 h", summary(WG_NOW - 86_400))
        // The page dims that same peer, a day old: the hub doesn't count what the page dims.
        assertEquals(HandshakeLook.OLD, WireGuard.look(peer(handshake = WG_NOW - 86_400), WG_NOW))
        assertEquals("1 d ago", WireGuard.handshakeLabel(peer(handshake = WG_NOW - 86_400), WG_NOW).en())
        assertEquals("wg0 up · 2 of 2 peers seen in 24 h", summary(WG_NOW - 1, WG_NOW - 2))
        assertEquals("wg0 up · no peers", summary())
    }

    @Test
    fun `the hub card with no WireGuard at all, with config but no wg, and with every interface down`() {
        assertEquals("wireguard-tools not installed", WireGuard.hubSummary(WgState(WG_NOW, null, null, null, emptyList())).en())
        assertFalse(WireGuard.hubWarns(WgState(WG_NOW, null, null, null, emptyList())))
        assertEquals("wg installed · no interfaces", WireGuard.hubSummary(WgState(WG_NOW, "/usr/bin/wg", null, null, emptyList())).en())
        val down = WgState(WG_NOW, null, null, null, listOf(iface("wg0", up = false, peers = listOf(peer(null), peer(null)))))
        assertEquals("wg0 down · wg not installed · 2 peers", WireGuard.hubSummary(down).en())
        assertTrue(WireGuard.hubWarns(down))
    }

    @Test
    fun `short keys keep enough of each end to tell two apart`() {
        assertEquals("kP3vXw2n…d9xQ=", WireGuard.shortKey(WgKeys.PUB_PIXEL))
        assertEquals("hG7fQ2xkV1pR…Kq4TzAM=", WireGuard.shortKey(WgKeys.PUB_IF, head = 12, tail = 8))
        assertEquals("short", WireGuard.shortKey("short"))
    }

    // ---- Add peer ----

    @Test
    fun `Add peer ends the peers of each interface the card can bring up, as design 13 ends wg0's`() {
        val s = state()
        val (wg0, wg1) = s.interfaces
        // Up, as in the design, and down: adding a peer writes a wireguard_<iface> section, then ifup.
        assertTrue(WireGuard.showsAddPeer(s, wg0))
        assertTrue(WireGuard.showsAddPeer(s, wg1))
        // Left down on purpose (auto '0'), and with no peers yet: still somewhere to add one.
        assertTrue(WireGuard.showsAddPeer(s, wg1.copy(autostart = false, peers = emptyList())))
        // Disabled in uci, down or still up: ifup reloads netifd's config first, which leaves it out.
        assertFalse(WireGuard.showsAddPeer(s, wg1.copy(disabled = true)))
        assertFalse(WireGuard.showsAddPeer(s, wg0.copy(disabled = true)))
        // One wg runs that uci doesn't have: a peer added to uci network never reaches it.
        val outside = WireGuard.merge(WgUci(emptyList(), emptyList()), Parsers.wgDump(filtered(WG_RAW_DUMP))).single()
        assertFalse(WireGuard.showsAddPeer(s.copy(interfaces = listOf(outside)), outside))
        // No wireguard-tools: uci's interfaces read as down, and there is no wg to make a peer's keys.
        val uci = Parsers.wgUci(Parsers.uciShow(filteredUci()))
        val noWg = WgState(WG_NOW, null, null, null, WireGuard.merge(uci, WgDump(emptyList(), emptyList())))
        assertEquals(listOf("wg0", "wg1"), noWg.interfaces.map { it.name })
        assertTrue(noWg.interfaces.none { WireGuard.showsAddPeer(noWg, it) })
    }

    // ---- whether Stop would cut this app off ----

    @Test
    fun `the kernel's answer decides when the router gave one`() {
        val s = state()
        assertEquals(SessionPath.Over("wg0", "10.8.0.2"), WireGuard.sessionPath(s.copy(client = "10.8.0.2", clientDevice = "wg0")))
        assertEquals(SessionPath.Elsewhere("192.168.1.50"), WireGuard.sessionPath(s.copy(client = "192.168.1.50", clientDevice = "br-lan")))
        // A down interface carries nothing.
        assertEquals(SessionPath.Elsewhere("10.9.0.7"), WireGuard.sessionPath(s.copy(client = "10.9.0.7", clientDevice = "wg1")))
    }

    @Test
    fun `a kernel answer that contradicts an up interface's own subnet promises nothing either way`() {
        val s = state()
        // Inside wg0's 10.8.0.1/24 and fd00::1/64, yet the kernel names br-lan: something it was
        // not asked about decides, such as a firewall mark, or the subnets overlap.
        assertEquals(SessionPath.Unknown, WireGuard.sessionPath(s.copy(client = "10.8.0.2", clientDevice = "br-lan")))
        assertEquals(SessionPath.Unknown, WireGuard.sessionPath(s.copy(client = "fd00::7", clientDevice = "br-lan")))
        // A down interface's subnet says nothing about how the session comes in.
        assertEquals(SessionPath.Elsewhere("10.9.0.7"), WireGuard.sessionPath(s.copy(client = "10.9.0.7", clientDevice = "br-lan")))
        // Peers' allowed IPs don't overrule the kernel: a VPN-client peer that carries the default
        // route in two halves covers every LAN phone too.
        val halves = WgState(
            WG_NOW, "/usr/bin/wg", "192.168.1.50", "br-lan",
            listOf(
                iface(
                    "wg0", up = true, addresses = listOf("10.64.0.2/32"),
                    peers = listOf(peer(handshake = WG_NOW - 5, allowed = listOf("0.0.0.0/1", "128.0.0.0/1"))),
                )
            ),
        )
        assertEquals(SessionPath.Elsewhere("192.168.1.50"), WireGuard.sessionPath(halves))
        // Nor does a site-to-site peer's range, with its interface up and the peer loaded.
        val wg1Up = s.copy(
            client = "192.168.50.7",
            clientDevice = "br-lan",
            interfaces = s.interfaces.map { i -> i.copy(up = true, peers = i.peers.map { it.copy(live = !it.disabled) }) },
        )
        assertEquals(SessionPath.Elsewhere("192.168.50.7"), WireGuard.sessionPath(wg1Up))
    }

    @Test
    fun `without the kernel's answer, the client is held against subnets and allowed IPs`() {
        val s = state().copy(clientDevice = null)
        // wg0's own subnet, and a peer's allowed IPs.
        assertEquals(SessionPath.Over("wg0", "10.8.0.77"), WireGuard.sessionPath(s.copy(client = "10.8.0.77")))
        assertEquals(SessionPath.Over("wg0", "fd00::5"), WireGuard.sessionPath(s.copy(client = "fd00::5")))
        assertEquals(SessionPath.Elsewhere("192.168.1.50"), WireGuard.sessionPath(s.copy(client = "192.168.1.50")))
        // wg1's site-to-site peer covers 192.168.50.0/24, but only while wg1 is up and wg runs the peer.
        assertEquals(SessionPath.Elsewhere("192.168.50.7"), WireGuard.sessionPath(s.copy(client = "192.168.50.7")))
        val wg1Up = s.copy(
            client = "192.168.50.7",
            interfaces = s.interfaces.map { i -> i.copy(up = true, peers = i.peers.map { it.copy(live = !it.disabled) }) },
        )
        assertEquals(SessionPath.Over("wg1", "192.168.50.7"), WireGuard.sessionPath(wg1Up))
        val peerNotLoaded = wg1Up.copy(interfaces = wg1Up.interfaces.map { i -> i.copy(peers = i.peers.map { it.copy(live = false) }) })
        assertEquals(SessionPath.Elsewhere("192.168.50.7"), WireGuard.sessionPath(peerNotLoaded))
        // A disabled peer's allowed IPs carry nothing either.
        assertEquals(SessionPath.Elsewhere("10.8.0.9"), WireGuard.sessionPath(s.copy(client = "10.8.0.9", interfaces = listOf(s.interfaces[0].copy(addresses = emptyList())))))
    }

    @Test
    fun `a peer carrying the default route doesn't mark every LAN phone as riding the tunnel`() {
        val vpnClient = WgState(
            WG_NOW, "/usr/bin/wg", "192.168.1.50", null,
            listOf(
                iface(
                    "wg0", up = true, addresses = listOf("10.64.0.2/32"),
                    peers = listOf(peer(handshake = WG_NOW - 5, allowed = listOf("0.0.0.0/0", "::/0"))),
                )
            ),
        )
        assertEquals(SessionPath.Elsewhere("192.168.1.50"), WireGuard.sessionPath(vpnClient))
        assertEquals(SessionPath.Elsewhere("2001:db8::7"), WireGuard.sessionPath(vpnClient.copy(client = "2001:db8::7")))
        // Its own tunnel address still counts.
        assertEquals(SessionPath.Over("wg0", "10.64.0.2"), WireGuard.sessionPath(vpnClient.copy(client = "10.64.0.2")))
    }

    @Test
    fun `no client address, or one that isn't an address, promises nothing either way`() {
        val s = state().copy(clientDevice = null)
        assertEquals(SessionPath.Unknown, WireGuard.sessionPath(s.copy(client = null)))
        assertEquals(SessionPath.Unknown, WireGuard.sessionPath(s.copy(client = "")))
        assertEquals(SessionPath.Unknown, WireGuard.sessionPath(s.copy(client = "router.lan")))
    }

    @Test
    fun `client addresses are read the way dropbear may print them`() {
        assertEquals("192.168.1.50", WireGuard.normalClient("::ffff:192.168.1.50"))
        assertEquals("192.168.1.50", WireGuard.normalClient("192.168.1.50 50022 192.168.1.1 22"))
        assertEquals("fe80::1", WireGuard.normalClient("fe80::1%br-lan"))
        assertEquals("::ffff:zz", WireGuard.normalClient("::ffff:zz"))
        assertNull(WireGuard.normalClient("  "))
        assertNull(WireGuard.normalClient(null))
    }

    @Test
    fun `subnet matching by prefix, family and a bare address`() {
        val ip = WireGuard.addressBytes("10.8.0.2")!!
        assertTrue(WireGuard.covers("10.8.0.1/24", ip))
        assertTrue(WireGuard.covers("10.8.0.2/32", ip))
        assertTrue(WireGuard.covers("10.8.0.2", ip))
        assertFalse(WireGuard.covers("10.8.0.3", ip))
        assertFalse(WireGuard.covers("10.8.1.0/24", ip))
        assertFalse(WireGuard.covers("0.0.0.0/0", ip))
        assertFalse(WireGuard.covers("fd00::/8", ip))
        assertFalse(WireGuard.covers("10.8.0.0/33", ip))
        assertFalse(WireGuard.covers("not-an-address/24", ip))
        val v6 = WireGuard.addressBytes("fd00::5")!!
        assertTrue(WireGuard.covers("fd00::1/64", v6))
        assertFalse(WireGuard.covers("fd01::/64", v6))
        assertNull(WireGuard.addressBytes("vpn.example.com"))
    }

    // ---- commands ----

    @Test
    fun `restart and stop are ifup and ifdown on a checked, quoted name`() {
        assertEquals("ifup 'wg0'", Commands.wgUp("wg0"))
        assertEquals("ifdown 'wg0'", Commands.wgDown("wg0"))
        assertTrue(Commands.wgSettle("wg0").startsWith("echo ${Commands.SECTION} status; ifstatus 'wg0' 2>/dev/null; "))
        assertTrue(Commands.wgSettle("wg0").endsWith(Commands.WG_STATE))
        listOf("wg0; reboot", "wg0'", "-a", "", "wg 0", "../wg0", "wg0\n", "wg\$(id)", "x".repeat(65)).forEach { bad ->
            assertFalse(bad, Commands.safeIfaceName(bad))
            assertTrue(bad, runCatching { Commands.wgUp(bad) }.isFailure)
            assertTrue(bad, runCatching { Commands.wgDown(bad) }.isFailure)
            assertTrue(bad, runCatching { Commands.wgSettle(bad) }.isFailure)
        }
        assertTrue(Commands.safeIfaceName("wg_home2"))
    }

    @Test
    fun `the read prints the router's clock first and shows the dump pipeline verbatim`() {
        val read = Commands.WG_STATE
        assertTrue(read.startsWith("echo ${Commands.SECTION} now; date +%s; "))
        assertTrue(read.indexOf("date +%s") < read.indexOf("wg show all dump"))
        assertTrue(read.contains(Commands.WG_DUMP))
        assertTrue(read.contains(Commands.WG_UCI))
        assertFalse(read.contains("private_key"))
        assertFalse(read.contains("preshared_key"))
        // Nothing in the read writes: no uci set/commit, no ifup/ifdown, no service verbs.
        listOf("uci set", "uci commit", "ifup", "ifdown", "/etc/init.d", "wg set").forEach { assertFalse(it, read.contains(it)) }
    }

    @Test
    fun `wireguard-tools is offered through the same consent plan every package gets`() {
        assertEquals(Commands.installPlan("wireguard-tools"), Commands.WG_PLAN)
        assertTrue(Commands.WG_INSTALL.endsWith("command -v wg"))
        assertTrue(Commands.WG_INSTALL.contains("apk update"))
        assertTrue(Commands.WG_INSTALL.contains("opkg update"))
        assertTrue(Commands.WG_INSTALL.indexOf("apk update") < Commands.WG_INSTALL.indexOf("apk add wireguard-tools"))
        assertTrue(Commands.WG_INSTALL.indexOf("opkg update") < Commands.WG_INSTALL.indexOf("opkg install wireguard-tools"))
        // An install, nothing more: no interface is created, started or restarted.
        listOf("uci", "ifup", "/etc/init.d/network").forEach { assertFalse(it, Commands.WG_INSTALL.contains(it)) }
    }

    // ---- helpers ----

    private fun state(): WgState = WgState(
        routerNow = WG_NOW,
        wgPath = "/usr/bin/wg",
        client = null,
        clientDevice = null,
        interfaces = WireGuard.merge(Parsers.wgUci(Parsers.uciShow(filteredUci())), Parsers.wgDump(filtered(WG_RAW_DUMP))),
    )

    private fun peer(handshake: Long?, allowed: List<String> = listOf("10.8.0.2/32")) = WgPeer(
        publicKey = WgKeys.PUB_PIXEL, name = null, endpoint = null, allowedIps = allowed,
        latestHandshake = handshake, rxBytes = handshake?.let { 0L }, txBytes = handshake?.let { 0L },
        live = handshake != null, disabled = false,
    )

    private fun iface(name: String, up: Boolean, peers: List<WgPeer>, addresses: List<String> = listOf("10.8.0.1/24")) =
        WgInterface(name, addresses, 51820, if (up) WgKeys.PUB_IF else null, up, inUci = true, peers = peers)

    /** The dump as it leaves the router, through the real filter. */
    private fun filtered(raw: String): String {
        val file = tmp.newFile().apply { writeText(raw + "\n") }
        return runShell(Commands.WG_DUMP.replace(WG_SHOW, "cat '${file.path}'"))
    }

    private fun filteredUci(): String = runShell(uciScript("grep"))

    private fun dumpScript(awk: String): String {
        val file = tmp.newFile().apply { writeText(WG_RAW_DUMP + "\n") }
        val script = Commands.WG_DUMP.replace(WG_SHOW, "cat '${file.path}'").replace("| awk '", "| $awk '")
        assertFalse(script.contains("wg show"))
        return script
    }

    private fun uciScript(grep: String, uci: String = WG_RAW_UCI): String {
        val file = tmp.newFile().apply { writeText(uci + "\n") }
        val script = Commands.WG_UCI.replace("uci -q show network", "cat '${file.path}'").replace("| grep -E", "| $grep -E")
        assertFalse(script.contains("uci "))
        return script
    }

    /**
     * [Commands.WG_STATE] in sh with fixtures standing in for uci and wg, and `ip` shadowed by a
     * shell function whose body is [ip], so the test answers the route lookup and sees the
     * arguments the read really passes. By default it answers as the kernel would for a client
     * on wg0. The clock and the client address are the shell's own.
     */
    private fun runState(env: Map<String, String>, busybox: Boolean = false, ip: String = IP_ON_WG0): String {
        val dump = tmp.newFile().apply { writeText(WG_RAW_DUMP + "\n") }
        val uci = tmp.newFile().apply { writeText(WG_RAW_UCI + "\n") }
        var read = Commands.WG_STATE
            .replace(WG_SHOW, "cat '${dump.path}'")
            .replace("uci -q show network", "cat '${uci.path}'")
        if (busybox) read = read.replace("| awk '", "| $BUSYBOX awk '").replace("| grep -E", "| $BUSYBOX grep -E")
        listOf("wg show", "uci -q").forEach { assertFalse(it, read.contains(it)) }
        assertTrue("the read asks ip for the route", read.contains("ip route get "))
        return runShell(
            "ip() { $ip; }; $read",
            shell = if (busybox) listOf(BUSYBOX, "sh", "-c") else listOf("/bin/sh", "-c"),
            env = env,
        )
    }

    private fun runShell(script: String, shell: List<String> = listOf("/bin/sh", "-c"), env: Map<String, String> = emptyMap()): String {
        assumeTrue("needs a POSIX sh", File(shell.first()).canExecute())
        val proc = ProcessBuilder(shell + script).apply {
            redirectErrorStream(false)
            environment().remove("SSH_CONNECTION")
            environment().remove("SSH_CLIENT")
            environment().putAll(env)
        }.start()
        val out = proc.inputStream.bufferedReader().readText()
        val err = proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(10, TimeUnit.SECONDS))
        assertEquals("sh failed: $err", 0, proc.exitValue())
        return out
    }

    private fun assertNoSecret(text: String) {
        WgKeys.SECRETS.forEach { assertFalse("a secret got through: $it", text.contains(it)) }
    }

    private companion object {
        const val BUSYBOX = "/usr/bin/busybox"
        const val WG_SHOW = "wg show all dump 2>/dev/null"

        /** `ip route get <client> …` answered as the kernel would for a client on wg0. */
        const val IP_ON_WG0 = "echo \"\$3 dev wg0 src 10.8.0.1\""
    }
}
