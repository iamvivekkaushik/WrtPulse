package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.data.GuestStore
import com.vivekkaushik.wrtpulse.data.NetworkKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Verifies that every whole-network (and single-section) `uci show network` read drops WireGuard
 * `private_key` and `preshared_key` lines on the router while preserving everything else verbatim.
 */
class NetworkConfigTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val richNetworkUci = buildString {
        appendLine(WG_RAW_UCI)
        appendLine("network.br_lan=device")
        appendLine("network.br_lan.name='br-lan'")
        appendLine("network.br_lan.type='bridge'")
        appendLine("network.br_lan.ports='lan1' 'lan2'")
        appendLine("network.corp_route=route")
        appendLine("network.corp_route.interface='lan'")
        appendLine("network.corp_route.target='10.99.0.0/16'")
        appendLine("network.corp_route.gateway='192.168.1.254'")
        appendLine("network.wan=interface")
        appendLine("network.wan.proto='pppoe'")
        appendLine("network.wan.device='eth1'")
        appendLine("network.wan.username='alice@isp'")
        appendLine("network.wan.password='pppoe-keep-for-wan-editor'")
        appendLine("network.@wireguard_wg0[0].note='mentions .private_key=in-value'")
        appendLine("network.@wireguard_wg0[0].private_key_note='not-a-secret'")
        appendLine("network.private_key=interface")
        appendLine("network.private_key.proto='static'")
        appendLine("network.private_key.ipaddr='10.20.0.1/24'")
        appendLine("network.quoted=interface")
        appendLine("network.quoted.description='Bob'\\''s \\link'")
        appendLine("network.dash=interface")
        appendLine("network.dash.description='-leading-dash'")
    }.trimEnd()

    @Test
    fun `without the filter the fixture does carry WireGuard secrets`() {
        val out = runWithUci(richNetworkUci, "uci show network").stdout
        assertTrue(out.contains(WgKeys.PRIV))
        assertTrue(out.contains(WgKeys.PRIV1))
        assertTrue(out.contains(WgKeys.PSK))
        assertTrue(out.contains(WgKeys.PSK1))
    }

    @Test
    fun `NETWORK_CONFIG drops WireGuard keys and keeps every other line verbatim`() {
        assertFilteredNetwork(listOf("/bin/sh", "-c"))
    }

    @Test
    fun `NETWORK_CONFIG drops WireGuard keys under busybox sh and sed`() {
        assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        assertFilteredNetwork(listOf(BUSYBOX, "sh", "-c"))
    }

    private fun assertFilteredNetwork(shell: List<String>) {
        val res = runWithUci(richNetworkUci, Commands.NETWORK_CONFIG, shell = shell)
        assertEquals(res.stderr, 0, res.exitCode)
        assertNoSecret(res.stdout)

        val expected = richNetworkUci.lines().filterNot {
            it.startsWith("network.wg0.private_key=") ||
                it.startsWith("network.wg1.private_key=") ||
                it.startsWith("network.@wireguard_wg0[0].preshared_key=") ||
                it.startsWith("network.office.preshared_key=")
        }
        assertEquals(expected, res.stdout.trimEnd('\n').lines())

        // Non-secret options and edge-case lines survive unchanged.
        val outLines = res.stdout.lines()
        assertTrue(outLines.contains("network.@wireguard_wg0[0].public_key='${WgKeys.PUB_PIXEL}'"))
        assertTrue(outLines.contains("network.wan.password='pppoe-keep-for-wan-editor'"))
        assertTrue(outLines.contains("network.@wireguard_wg0[0].note='mentions .private_key=in-value'"))
        assertTrue(outLines.contains("network.@wireguard_wg0[0].private_key_note='not-a-secret'"))
        assertTrue(outLines.contains("network.private_key=interface"))
        assertTrue(outLines.contains("network.quoted.description='Bob'\\''s \\link'"))
        assertTrue(outLines.contains("network.dash.description='-leading-dash'"))
    }

    @Test
    fun `NETWORK_CONFIG exits 0 with empty output when config is empty or holds only keys`() {
        val empty = runWithUci("", Commands.NETWORK_CONFIG)
        assertEquals(0, empty.exitCode)
        assertEquals("", empty.stdout)

        val onlyKeys = "network.wg0.private_key='${WgKeys.PRIV}'\nnetwork.office.preshared_key='${WgKeys.PSK1}'"
        val stripped = runWithUci(onlyKeys, Commands.NETWORK_CONFIG)
        assertEquals(0, stripped.exitCode)
        assertEquals("", stripped.stdout)
    }

    @Test
    fun `NETWORK_CONFIG preserves non-zero exit status when uci fails`() {
        val res = runShell(
            "uci() { echo 'uci: Parse error' >&2; return 1; }; ${Commands.NETWORK_CONFIG}",
        )
        assertNotEquals("failing uci must not look like success", 0, res.exitCode)
        assertEquals("", res.stdout)
        assertTrue(res.stderr.contains("Parse error"))
    }

    @Test
    fun `NETWORK_CONFIG does not trigger on values or option names that merely contain the substring`() {
        val tricky = listOf(
            "network.wg0.private_key='${WgKeys.PRIV}'",
            "network.@interface[0].private_key='${WgKeys.PRIV1}'",
            "network.@wireguard_wg0[0].preshared_key='${WgKeys.PSK}'",
            "network.office.preshared_key='${WgKeys.PSK1}'",
            "network.preshared_key=interface",
            "network.wg0.my_private_key='keep'",
            "network.wg0.preshared_key_enabled='1'",
            "network.wg0.description='not a .preshared_key=value'",
        ).joinToString("\n")
        val res = runWithUci(tricky, Commands.NETWORK_CONFIG)
        assertEquals(0, res.exitCode)
        assertNoSecret(res.stdout)
        assertEquals(
            listOf(
                "network.preshared_key=interface",
                "network.wg0.my_private_key='keep'",
                "network.wg0.preshared_key_enabled='1'",
                "network.wg0.description='not a .preshared_key=value'",
            ),
            res.stdout.trimEnd('\n').lines(),
        )
    }

    @Test
    fun `every combined network read and showUci strips WireGuard keys`() {
        val combined = listOf(
            "lanState" to Commands.lanState(),
            "WAN_STATE" to Commands.WAN_STATE,
            "ROUTES_STATE" to Commands.ROUTES_STATE,
            "meshState" to Commands.meshState(emptyList()),
            "MESH_NODE_STATE" to Commands.MESH_NODE_STATE,
            "RESET_SUMMARY" to Commands.RESET_SUMMARY,
            "showUci" to Commands.showUci("network.wg0"),
        )
        combined.forEach { (name, cmd) ->
            assertTrue("$name must apply DROP_WG_KEYS", cmd.contains(Commands.DROP_WG_KEYS))
        }

        // Run RESET_SUMMARY and showUci directly with a stubbed uci.
        val resetRes = runWithUci(richNetworkUci, Commands.RESET_SUMMARY)
        assertNoSecret(resetRes.stdout)
        val summary = Parsers.resetSummary(Parsers.sections(resetRes.stdout))
        assertEquals("192.168.1.1", summary.lanAddress)
        assertEquals("pppoe", summary.wanProto)

        val showRes = runWithUci(richNetworkUci, Commands.showUci("network.wg0"))
        assertEquals(0, showRes.exitCode)
        assertNoSecret(showRes.stdout)
        val secretOption = Regex("""^network\.[^.=]+\.(private_key|preshared_key)=""")
        assertTrue(showRes.stdout.lines().none { secretOption.containsMatchIn(it) })
        assertTrue(showRes.stdout.lines().contains("network.@wireguard_wg0[0].note='mentions .private_key=in-value'"))
        assertTrue(showRes.stdout.contains("network.wg0.listen_port='51820'"))
    }

    @Test
    fun `filtered network config leaves parsers and NodeSetup helpers unchanged`() {
        val filtered = runWithUci(richNetworkUci, Commands.NETWORK_CONFIG).stdout
        val rawMap = Parsers.uciShow(richNetworkUci)
        val filteredMap = Parsers.uciShow(filtered)

        // The only entries removed are the four WireGuard key lines.
        assertEquals(
            setOf(
                "network.wg0.private_key",
                "network.wg1.private_key",
                "network.@wireguard_wg0[0].preshared_key",
                "network.office.preshared_key",
            ),
            rawMap.keys - filteredMap.keys,
        )
        assertTrue((filteredMap.keys - rawMap.keys).isEmpty())

        assertEquals(Parsers.networkInterfaces(rawMap), Parsers.networkInterfaces(filteredMap))
        assertEquals(Parsers.lanNet(rawMap), Parsers.lanNet(filteredMap))
        assertEquals(Parsers.wanConfig(rawMap, "wan"), Parsers.wanConfig(filteredMap, "wan"))
        assertEquals("pppoe-keep-for-wan-editor", Parsers.wanConfig(filteredMap, "wan")?.password)
        assertEquals(Parsers.netDevices(rawMap), Parsers.netDevices(filteredMap))
        assertTrue(Parsers.netDevices(filteredMap).any { it.name == "br-lan" && it.ports == listOf("lan1", "lan2") })
        assertEquals(Parsers.staticRoutes(rawMap), Parsers.staticRoutes(filteredMap))
        assertEquals(1, Parsers.staticRoutes(filteredMap).size)
        assertEquals(MeshOps.heldSetupPort(rawMap), MeshOps.heldSetupPort(filteredMap))
        assertEquals(MeshOps.setupPortOps(rawMap, "lan2"), MeshOps.setupPortOps(filteredMap, "lan2"))
        assertEquals(
            MeshOps.setupReleaseOps(MeshOps.afterIsolation(rawMap, "lan2"), "lan2"),
            MeshOps.setupReleaseOps(MeshOps.afterIsolation(filteredMap, "lan2"), "lan2"),
        )
        assertEquals(
            GuestStore.trunkSections(rawMap, NetworkKind.GUEST),
            GuestStore.trunkSections(filteredMap, NetworkKind.GUEST),
        )
        assertNull(filteredMap["network.wg0.private_key"])
        assertNull(filteredMap["network.office.preshared_key"])
    }

    private data class ShellResult(val stdout: String, val stderr: String, val exitCode: Int)

    private fun runWithUci(
        uciOutput: String,
        command: String,
        shell: List<String> = listOf("/bin/sh", "-c"),
    ): ShellResult {
        val file = tmp.newFile().apply {
            writeText(if (uciOutput.isEmpty()) "" else uciOutput + "\n")
        }
        val stub = "uci() { if [ \"\$1\" = show ] && { [ \"\$2\" = network ] || [ \"\$2\" = network.wg0 ]; }; then cat '${file.path}'; fi; }"
        return runShell("$stub; $command", shell = shell)
    }

    private fun runShell(
        script: String,
        shell: List<String> = listOf("/bin/sh", "-c"),
    ): ShellResult {
        assumeTrue("needs a POSIX sh", File(shell.first()).canExecute())
        val proc = ProcessBuilder(shell + script).start()
        val out = proc.inputStream.bufferedReader().readText()
        val err = proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(10, TimeUnit.SECONDS))
        return ShellResult(out, err, proc.exitValue())
    }

    private fun assertNoSecret(text: String) {
        WgKeys.SECRETS.forEach { assertFalse("a secret got through: $it", text.contains(it)) }
    }

    private companion object {
        const val BUSYBOX = "/usr/bin/busybox"
    }
}
