package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.vivekkaushik.wrtpulse.data.Demo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.Base64
import java.util.concurrent.TimeUnit

/** A real X25519 pair (RFC 7748 §6.1, Alice), so the key check runs as it does on a router's output. */
internal object WgAddKeys {
    private fun b64(hex: String) = Base64.getEncoder().encodeToString(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())

    /** The new peer's private key: the canary. Finding it anywhere it shouldn't be is a leak. */
    val PRIV = b64("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
    val PUB = b64("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a")

    /** wg0's private key in uci, and the public key it gives. */
    val SERVER_PRIV = b64("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
    val SERVER_PUB = b64("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f")
}

class WgAddTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val made = mutableListOf<File>()

    @After
    fun cleanUp() {
        made.forEach { it.deleteRecursively() }
    }

    private val wg0: WgInterface get() = Demo.wg.interfaces.first { it.name == "wg0" }

    private fun prep(pub: String = WgAddKeys.PUB): WgPeerPrep = Demo.wgPrep(pub)!!

    private val draft = WgPeerDraft(name = "vivek-phone", address = "10.8.0.3/32", routeAll = true, endpoint = "home-gw.duckdns.org", dns = "192.168.1.1")

    // ---- keys ----

    @Test
    fun `the public key is derived as wg pubkey derives it`() {
        assertEquals(WgAddKeys.PUB, WgAdd.publicOf(WgAddKeys.PRIV))
        assertEquals(WgAddKeys.SERVER_PUB, WgAdd.publicOf(WgAddKeys.SERVER_PRIV))
        assertNull(WgAdd.publicOf("not a key"))
        assertNull(WgAdd.publicOf(WgAddKeys.PRIV.dropLast(2) + "B="))
    }

    @Test
    fun `the demo's keys are a real pair`() {
        val (priv, pub) = WgAdd.demoKeys()
        assertTrue(WgAdd.validKey(priv))
        assertEquals(pub, WgAdd.publicOf(priv))
    }

    @Test
    fun `the private key never prints`() {
        val k = WgPrivateKey(WgAddKeys.PRIV)
        assertFalse(k.toString().contains(WgAddKeys.PRIV))
        assertFalse("$k".contains(WgAddKeys.PRIV.take(8)))
    }

    // ---- the form's facts ----

    @Test
    fun `the demo router's form is the mock's`() {
        val p = prep()
        assertEquals("wg0", p.iface)
        assertEquals("/tmp/wrtpulse-wg.Dem0Ab", p.dir)
        assertEquals("10.8.0.3/32", p.suggested)
        assertEquals("in 10.8.0.0/24 · .2 pixel-8 · .4 old-thinkpad", WgAdd.addressHint(p).en())
        assertEquals(listOf("home-gw.duckdns.org", "vpn.example.net", "82.44.19.7"), p.endpoints.map { it.host })
        assertEquals(listOf(WgEndpointKind.DDNS, WgEndpointKind.DDNS, WgEndpointKind.WAN), p.endpoints.map { it.kind })
        assertEquals(listOf("192.168.1.0/24"), p.lanSubnets)
        assertEquals("192.168.1.1", p.lanAddress)
        assertEquals(Demo.WG_SERVER_KEY, p.serverKey)
        assertEquals(51820, p.listenPort)
        assertTrue(p.up)
        assertEquals(draft.copy(name = ""), WgAdd.blank(p))
        assertEquals("Off: the phone sends only 192.168.1.0/24 and 10.8.0.0/24 here", WgAdd.routeHint(p).en())
        assertEquals("The name, so the phone still finds home when 82.44.19.7 changes.", WgAdd.endpointHint(p, "home-gw.duckdns.org").en())
    }

    @Test
    fun `next free skips the interface, every peer's allowed IPs, and the network and broadcast`() {
        assertEquals("10.8.0.3/32", WgAdd.nextFree("10.8.0.1/24", listOf("10.8.0.2/32", "10.8.0.4/32")))
        assertEquals("10.8.0.2/32", WgAdd.nextFree("10.8.0.1/24", emptyList()))
        // A peer routing a /30 takes all four; a /0 is no address of its own.
        assertEquals("10.8.0.8/32", WgAdd.nextFree("10.8.0.1/24", listOf("10.8.0.0/29", "0.0.0.0/0")))
        assertEquals("10.9.0.1/32", WgAdd.nextFree("10.9.0.2/30", emptyList()))
        assertNull(WgAdd.nextFree("10.9.0.1/30", listOf("10.9.0.2/32")))
        assertNull(WgAdd.nextFree("fd00::1/64", emptyList()))
    }

    @Test
    fun `a WAN address behind NAT says so`() {
        assertTrue(WgAdd.privateV4("100.72.1.9"))
        assertTrue(WgAdd.privateV4("192.168.0.2"))
        assertTrue(WgAdd.privateV4("172.20.0.1"))
        assertFalse(WgAdd.privateV4("82.44.19.7"))
        assertFalse(WgAdd.privateV4("172.32.0.1"))
    }

    @Test
    fun `a prepare output without the folder or a key is not a form`() {
        val good = Demo.wgPrepRaw(WgAddKeys.PUB)
        assertNotNull(WgAdd.prep(good, wg0))
        assertNull(WgAdd.prep(good.replace("/tmp/wrtpulse-wg.Dem0Ab", "/tmp/x; rm -rf /"), wg0))
        assertNull(WgAdd.prep(good.replace(WgAddKeys.PUB, "nope"), wg0))
    }

    // ---- checks ----

    @Test
    fun `the mock's draft has no problems`() {
        assertEquals(emptyList<String>(), WgAdd.problems(prep(), draft))
        assertEquals(emptyList<String>(), WgAdd.problems(prep(), draft.copy(address = "10.8.0.3", routeAll = false, dns = "")))
    }

    @Test
    fun `addresses outside the subnet, taken or the interface's own are refused`() {
        val p = prep()
        fun probs(a: String) = WgAdd.problems(p, draft.copy(address = a))
        assertTrue(probs("10.9.0.3").single().en().contains("isn't in wg0's subnet"))
        assertTrue(probs("10.8.0.1").single().en().contains("own address"))
        assertTrue(probs("10.8.0.2/32").single().en().contains("already has 10.8.0.2"))
        assertTrue(probs("10.8.0.255").single().en().contains("broadcast"))
        assertTrue(probs("10.8.0.3/24").single().en().contains("one IPv4 address"))
        assertTrue(probs("010.8.0.3").single().en().contains("one IPv4 address"))
    }

    @Test
    fun `injection attempts in every typed field are refused before anything is built`() {
        val p = prep()
        val hostile = listOf("x';reboot;'", "\$(reboot)", "`id`", "a b", "a\nb", "-rf", "a'b", "x\"y", "a\\b", "\${IFS}", "a;b", "")
        hostile.forEach { bad ->
            assertTrue("name '$bad'", WgAdd.problems(p, draft.copy(name = bad)).isNotEmpty())
            assertTrue("address '$bad'", WgAdd.problems(p, draft.copy(address = bad)).isNotEmpty())
            assertTrue("endpoint '$bad'", WgAdd.problems(p, draft.copy(endpoint = bad)).isNotEmpty())
            if (bad.isNotEmpty() && bad != " ") assertTrue("dns '$bad'", WgAdd.problems(p, draft.copy(dns = bad)).isNotEmpty())
        }
        assertTrue(WgAdd.problems(p, draft.copy(name = "a".repeat(33))).isNotEmpty())
        assertTrue(WgAdd.problems(p, draft.copy(address = "10.8.0.3/32'\nset network.x=y")).isNotEmpty())
    }

    @Test
    fun `an interface without a port or a public key can't make a config`() {
        val p = prep()
        assertTrue(WgAdd.problems(p.copy(listenPort = null), draft).single().en().contains("listen_port"))
        assertTrue(WgAdd.problems(p.copy(serverKey = null), draft).single().en().contains("public key"))
    }

    // ---- the batch ----

    @Test
    fun `the batch is one named section with the four options, and nothing secret`() {
        val ops = WgAdd.ops(prep(), draft)
        assertEquals(
            listOf(
                "set network.wgpeer_vivek_phone=wireguard_wg0",
                "set network.wgpeer_vivek_phone.description='vivek-phone'",
                "set network.wgpeer_vivek_phone.public_key='${WgAddKeys.PUB}'",
                "set network.wgpeer_vivek_phone.allowed_ips='10.8.0.3/32'",
            ),
            ops,
        )
        assertTrue(ops.all { Commands.wgPeerOpAllowed(it) })
        assertEquals("uci batch && uci commit network", Commands.wgPeerApply(ops))
        assertFalse(ops.joinToString().contains(WgAddKeys.PRIV))
    }

    @Test
    fun `a taken section name gets a number`() {
        val p = prep().let { it.copy(sections = it.sections + "wgpeer_vivek_phone" + "wgpeer_vivek_phone_2") }
        assertEquals("wgpeer_vivek_phone_3", WgAdd.section(p, "vivek-phone"))
        assertEquals("wgpeer_peer", WgAdd.section(p, "--"))
    }

    @Test
    fun `the batch whitelist refuses any other line`() {
        listOf(
            "set network.wg0.private_key='${WgAddKeys.PRIV}'",
            "set network.wgpeer_x.preshared_key='${WgAddKeys.PRIV}'",
            "set network.wgpeer_x.description='a';reboot;'",
            "set network.wgpeer_x.description='a b'",
            "set network.wgpeer_x.allowed_ips='0.0.0.0/0'",
            "set network.wgpeer_x.allowed_ips='10.8.0.3/32' '0.0.0.0/0'",
            "set network.wgpeer_x.public_key='\$(reboot)'",
            "set network.wgpeer_x=interface",
            "set network.lan.ipaddr='10.0.0.1'",
            "delete network.wg0",
            "set firewall.wgpeer_x=rule",
            "set network.wgpeer_x.endpoint_host='evil'",
            "set network.wgpeer_x.description='ok'\nset network.lan.proto='none'",
        ).forEach { line ->
            assertFalse(line, Commands.wgPeerOpAllowed(line))
            assertThrows(IllegalArgumentException::class.java) { Commands.wgPeerApply(listOf(line)) }
        }
        assertThrows(IllegalArgumentException::class.java) { Commands.wgPeerApply(emptyList()) }
    }

    @Test
    fun `folders and interfaces that aren't the app's are never put on a command line`() {
        listOf("/tmp/wrtpulse-wg.ab", "/tmp/wrtpulse-wg.abcdef/..", "/tmp/wrtpulse-wg.abc;ef", "/", "/tmp/wrtpulse-wg.abcdef'", "/etc/wrtpulse-wg.abcdef")
            .forEach { bad ->
                assertThrows(bad, IllegalArgumentException::class.java) { Commands.wgPeerFetch(bad) }
                assertThrows(bad, IllegalArgumentException::class.java) { Commands.wgPeerDiscard(bad) }
            }
        listOf("wg0;reboot", "wg0'", "", "a b").forEach { bad ->
            assertThrows(bad, IllegalArgumentException::class.java) { Commands.wgPeerPrepare(bad) }
        }
    }

    @Test
    fun `the form and the review show what runs`() {
        val p = prep()
        assertEquals(
            listOf(
                "# wg0 learns the peer; the phone gets the rest",
                "$ uci set network.wgpeer_vivek_phone=wireguard_wg0",
                "  description='vivek-phone'",
                "  public_key='${WireGuard.shortKey(WgAddKeys.PUB)}'",
                "  allowed_ips='10.8.0.3/32'",
                "$ uci commit network && ifup 'wg0'",
            ),
            WgAdd.formLines(p, draft),
        )
        val shown = Commands.wgPeerApplyShown(WgAdd.ops(p, draft), "wg0", restart = true)
        assertEquals("uci batch <<'EOF'   # on stdin", shown.first())
        assertEquals(listOf("EOF", "uci commit network", "ifup 'wg0'"), shown.takeLast(3))
        assertFalse(Commands.wgPeerApplyShown(WgAdd.ops(p, draft), "wg0", restart = false).contains("ifup 'wg0'"))
    }

    // ---- the client's config ----

    @Test
    fun `the config is the mock's, the key masked on the page and real in the code`() {
        val p = prep()
        val masked = WgAdd.conf(p, draft, null)
        assertEquals(
            """
            [Interface]
            PrivateKey = ${WgAdd.MASK}
            Address = 10.8.0.3/32
            DNS = 192.168.1.1

            [Peer]
            PublicKey = ${Demo.WG_SERVER_KEY}
            Endpoint = home-gw.duckdns.org:51820
            AllowedIPs = 0.0.0.0/0, ::/0

            """.trimIndent(),
            masked,
        )
        val real = WgAdd.conf(p, draft, WgPrivateKey(WgAddKeys.PRIV))
        assertEquals(masked.replace(WgAdd.MASK, WgAddKeys.PRIV), real)
        assertFalse(masked.contains(WgAddKeys.PRIV))
    }

    @Test
    fun `route all off sends the LAN and the tunnel, and the endpoint takes brackets for IPv6`() {
        val p = prep()
        val conf = WgAdd.conf(p, draft.copy(routeAll = false, endpoint = "2001:db8::1", dns = ""), null)
        assertTrue(conf.contains("AllowedIPs = 192.168.1.0/24, 10.8.0.0/24\n"))
        assertTrue(conf.contains("Endpoint = [2001:db8::1]:51820\n"))
        assertFalse(conf.contains("DNS ="))
        assertEquals("82.44.19.7:51820", WgAdd.endpoint("82.44.19.7", 51820))
        assertEquals("[2001:db8::1]:51820", WgAdd.endpoint("[2001:db8::1]", 51820))
    }

    @Test
    fun `the file name is one the WireGuard app takes as a tunnel name`() {
        assertEquals("vivek-phone.conf", WgAdd.fileName("vivek-phone"))
        assertEquals("a-very-long-pee.conf", WgAdd.fileName("a-very-long-peer-name"))
        assertEquals("wg-peer.conf", WgAdd.fileName("..."))
        val tunnel = Regex("[a-zA-Z0-9_=+.-]{1,15}")
        listOf("vivek-phone", "a.b_c", "x".repeat(32), "ab.").forEach {
            assertTrue(it, tunnel.matches(WgAdd.fileName(it).removeSuffix(".conf")))
        }
    }

    @Test
    fun `the QR code scans back to the config, key and all`() {
        val text = WgAdd.conf(prep(), draft, WgPrivateKey(WgAddKeys.PRIV))
        val matrix = WifiQr.encode(text)
        val scale = 4
        val w = matrix.width * scale
        val h = matrix.height * scale
        val pixels = IntArray(w * h) { i -> if (matrix.get((i % w) / scale, (i / w) / scale)) 0xFF000000.toInt() else -1 }
        val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, pixels))), mapOf(DecodeHintType.TRY_HARDER to true))
        assertEquals(text, read.text)
    }

    // ---- on the router: the commands run in sh with stand-ins for wg, uci and ubus ----

    /** A bin folder with a `wg` that logs its argv, and `uci` and `ubus` that answer as wg0's router does. */
    private fun fakeBin(busybox: Boolean): Pair<File, File> {
        val bin = tmp.newFolder("bin")
        val log = File(tmp.root, "argv.log")
        fun script(name: String, body: String) = File(bin, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
        script(
            "wg",
            """
            echo "wg $*" >> '${log.path}'
            case "$1" in
              genkey) echo '${WgAddKeys.PRIV}' ;;
              pubkey) read k; if [ "${'$'}k" = '${WgAddKeys.PRIV}' ]; then echo '${WgAddKeys.PUB}'; elif [ "${'$'}k" = '${WgAddKeys.SERVER_PRIV}' ]; then echo '${WgAddKeys.SERVER_PUB}'; else exit 1; fi ;;
            esac
            """.trimIndent(),
        )
        script(
            "uci",
            """
            echo "uci $*" >> '${log.path}'
            case "$*" in
              "-q get network.wg0.private_key") echo '${WgAddKeys.SERVER_PRIV}' ;;
              "-q -X show ddns") printf "ddns.duckdns=service\nddns.duckdns.enabled='1'\nddns.duckdns.lookup_host='home-gw.duckdns.org'\nddns.duckdns.password='hunter2'\n" ;;
              "-q changes network") printf "network.wg0.x='1'\nnetwork.wg0.y='2'\n" ;;
              "-q show network") printf "network.wg0=interface\nnetwork.wg0.proto='wireguard'\nnetwork.wg0.private_key='${WgAddKeys.SERVER_PRIV}'\nnetwork.wg0.addresses='10.8.0.1/24'\n" ;;
            esac
            """.trimIndent(),
        )
        script("ubus", "echo '{\"interface\":[{\"interface\":\"lan\",\"up\":true,\"ipv4-address\":[{\"address\":\"192.168.1.1\",\"mask\":24}]}]}'")
        if (busybox) {
            listOf("mktemp", "find", "rm", "cat", "wc", "grep").forEach {
                Files.createSymbolicLink(File(bin, it).toPath(), File(BUSYBOX).toPath())
            }
        }
        return bin to log
    }

    private fun run(script: String, bin: File, busybox: Boolean, okExit: Boolean = true): Pair<Int, String> {
        val shell = if (busybox) listOf(BUSYBOX, "sh", "-c") else listOf("/bin/sh", "-c")
        assumeTrue("needs ${shell.first()}", File(shell.first()).canExecute())
        val proc = ProcessBuilder(shell + script).apply {
            environment()["PATH"] = bin.path + ":" + System.getenv("PATH")
        }.start()
        val out = proc.inputStream.bufferedReader().readText()
        proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(10, TimeUnit.SECONDS))
        if (okExit) assertEquals("exit", 0, proc.exitValue())
        return proc.exitValue() to out
    }

    private fun prepareFlow(busybox: Boolean) {
        if (busybox) assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        val (bin, log) = fakeBin(busybox)
        // A form's folder left two hours ago, and one from a form open now: only the old one goes.
        val stale = File("/tmp/wrtpulse-wg.OLD${if (busybox) "bb" else "sh"}0").apply { mkdirs(); File(this, "key").writeText("old") }
        stale.setLastModified(System.currentTimeMillis() - 2 * 3_600_000)
        val fresh = File("/tmp/wrtpulse-wg.NEW${if (busybox) "bb" else "sh"}0").apply { mkdirs() }
        made += listOf(stale, fresh)

        val (_, out) = run(Commands.wgPeerPrepare("wg0"), bin, busybox)
        assertFalse("the private key left the router", out.contains(WgAddKeys.PRIV))
        assertFalse("wg0's private key left the router", out.contains(WgAddKeys.SERVER_PRIV))
        assertFalse("a DDNS password left the router", out.contains("hunter2"))
        val s = Parsers.sections(out)
        val dir = s["dir"]!!.trim()
        made += File(dir)
        assertTrue(dir, Commands.safePeerDir(dir))
        assertEquals(WgAddKeys.PUB, s["pub"]!!.trim())
        assertEquals(WgAddKeys.SERVER_PUB, s["server"]!!.trim())
        assertEquals("2", s["changes"]!!.trim())
        assertFalse("a stale folder stayed", stale.exists())
        assertTrue("a fresh folder went", fresh.exists())

        // On the router: the owner's alone, and the key in it.
        val perms = Files.getPosixFilePermissions(File(dir).toPath())
        assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE), perms)
        assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), Files.getPosixFilePermissions(File(dir, "key").toPath()))
        assertEquals(WgAddKeys.PRIV, File(dir, "key").readText().trim())
        // Never on a command line.
        assertFalse("a key was an argument", log.readText().contains(WgAddKeys.PRIV))
        assertFalse("a key was an argument", log.readText().contains(WgAddKeys.SERVER_PRIV))

        val p = WgAdd.prep(out, wg0)!!
        assertEquals(WgAddKeys.SERVER_PUB, p.serverKey)
        assertEquals(listOf("home-gw.duckdns.org"), p.endpoints.map { it.host })
        assertEquals(listOf("192.168.1.0/24"), p.lanSubnets)

        // The fetch: the key, and the folder stays, so a reply lost on the way can be fetched again.
        val (_, fetched) = run(Commands.wgPeerFetch(dir), bin, busybox)
        val f = Parsers.sections(fetched)
        assertEquals(WgAddKeys.PRIV, f["key"]!!.trim())
        assertTrue("the fetch deleted the key", File(dir, "key").exists())
        val (_, again1) = run(Commands.wgPeerFetch(dir), bin, busybox)
        assertEquals(WgAddKeys.PRIV, Parsers.sections(again1)["key"]!!.trim())
        // Once the phone has checked it, the discard deletes it, as a second command.
        val (_, discarded) = run(Commands.wgPeerDiscard(dir), bin, busybox)
        assertEquals("gone", discarded.trim())
        assertFalse(File(dir).exists())
        assertFalse(log.readText().contains(WgAddKeys.PRIV))

        // A second fetch finds nothing to show.
        val (code, again) = run(Commands.wgPeerFetch(dir), bin, busybox, okExit = false)
        assertEquals(3, code)
        assertTrue(Parsers.sections(again).containsKey("missing"))
        assertFalse(again.contains(WgAddKeys.PRIV))
    }

    @Test
    fun `prepare makes the keys in a private folder and only the public key leaves, then fetch takes the key once`() = prepareFlow(busybox = false)

    @Test
    fun `the same under busybox sh, mktemp, find and rm, which is what OpenWrt runs`() = prepareFlow(busybox = true)

    @Test
    fun `discard deletes the folder and says so`() {
        val (bin, _) = fakeBin(false)
        val dir = File("/tmp/wrtpulse-wg.DisCrd").apply { mkdirs(); File(this, "key").writeText(WgAddKeys.PRIV) }
        made += dir
        val (_, out) = run(Commands.wgPeerDiscard(dir.path), bin, busybox = false)
        assertEquals("gone", out.trim())
        assertFalse(dir.exists())
    }

    @Test
    fun `a failed genkey leaves no folder behind`() {
        val (bin, _) = fakeBin(false)
        File(bin, "wg").writeText("#!/bin/sh\nexit 1\n")
        val before = File("/tmp").listFiles { f -> f.name.startsWith("wrtpulse-wg.") }.orEmpty().map { it.name }.toSet()
        val (code, out) = run(Commands.wgPeerPrepare("wg0"), bin, busybox = false, okExit = false)
        assertEquals(1, code)
        assertEquals("", out)
        val after = File("/tmp").listFiles { f -> f.name.startsWith("wrtpulse-wg.") }.orEmpty().map { it.name }.toSet()
        assertEquals(before, after)
    }

    private companion object {
        const val BUSYBOX = "/usr/bin/busybox"
    }
}
