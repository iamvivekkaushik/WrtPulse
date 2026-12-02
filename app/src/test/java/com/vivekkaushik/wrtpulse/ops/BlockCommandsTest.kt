package com.vivekkaushik.wrtpulse.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class BlockCommandsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `block reaches devices in any zone, rejecting only towards wan`() {
        val block = Commands.blockClient("aa:bb:cc:dd:ee:ff")
        assertTrue(block.contains("uci set firewall.@rule[-1].src='*'"))
        assertFalse(block.contains("src='lan'"))
        assertTrue(block.contains("uci set firewall.@rule[-1].dest='wan'"))
        assertTrue(block.contains("target='REJECT'"))
    }

    @Test
    fun `the rule keeps the name and mac unblock and the client list read back`() {
        // Old src='lan' rules and new ones share this name, so unblock finds either.
        val block = Commands.blockClient("AA:BB:CC:DD:EE:FF")
        assertTrue(block.contains("name='wrtpulse-block-AA:BB:CC:DD:EE:FF'"))
        assertTrue(block.contains("src_mac='AA:BB:CC:DD:EE:FF'"))
        assertTrue(Commands.unblockClient("AA:BB:CC:DD:EE:FF").contains("grep \"wrtpulse-block-AA:BB:CC:DD:EE:FF\""))
        // ip neigh prints lower case; the match must not miss an upper-case MAC.
        assertTrue(block.contains("tolower(\$5)==\"aa:bb:cc:dd:ee:ff\""))
    }

    @Test
    fun `open connections are dropped only once the rule is loaded`() {
        val block = Commands.blockClient("aa:bb:cc:dd:ee:ff")
        // && keeps a failed commit or reload from being reported as blocked.
        assertTrue(block.contains("/etc/init.d/firewall reload >/dev/null 2>&1 && for a in "))
        assertTrue(block.indexOf("firewall reload") < block.indexOf("/proc/net/nf_conntrack"))
        assertTrue(block.endsWith(Commands.dropConnections("aa:bb:cc:dd:ee:ff")))
    }

    @Test
    fun `only a word with a dot or colon is ever written to conntrack`() {
        // Anything else, a bare newline included, deletes every connection on the router.
        val drop = Commands.dropConnections("aa:bb:cc:dd:ee:ff")
        assertTrue(drop.contains("case \"\$a\" in *[.:]*) echo \"\$a\" 2>/dev/null > /proc/net/nf_conntrack || : ;; esac"))
    }

    @Test
    fun `the drop loop writes each address of the mac and nothing else`() {
        val written = runDrop(
            "AA:BB:CC:DD:EE:FF",
            """
            192.168.4.23 dev br-iot lladdr aa:bb:cc:dd:ee:ff STALE
            192.168.2.10 dev br-lan lladdr 11:22:33:44:55:66 REACHABLE
            fe80::a8bb:ccff:fedd:eeff dev br-iot lladdr aa:bb:cc:dd:ee:ff router STALE
            2001:db8::23 dev br-iot lladdr AA:BB:CC:DD:EE:FF REACHABLE
            192.168.4.99 dev br-iot  FAILED
            192.168.4.50 dev br-iot lladdr aa:bb:cc:dd:ee:ff used 0/0/0 probes 1 STALE
            f dev br-iot lladdr aa:bb:cc:dd:ee:ff STALE
            """.trimIndent(),
        )
        // One write per address (the busybox `ip` line too); "f" would have flushed the table.
        assertEquals(listOf("192.168.4.23", "fe80::a8bb:ccff:fedd:eeff", "2001:db8::23", "192.168.4.50"), written)
    }

    @Test
    fun `a mac with no neighbour entry writes nothing at all`() {
        val written = runDrop("aa:bb:cc:dd:ee:ff", "192.168.2.10 dev br-lan lladdr 11:22:33:44:55:66 REACHABLE")
        assertEquals(emptyList<String>(), written)
    }

    /**
     * Runs [Commands.dropConnections] in sh with [neigh] standing in for `ip neigh show`, and
     * returns what it wrote. The conntrack path is swapped for a temp file opened for append,
     * so every write shows up as its own line; the real /proc path is never touched. The
     * neighbour list is swapped in the text rather than with an `ip` on PATH, because a
     * busybox sh runs its own applet ahead of PATH.
     */
    private fun runDrop(mac: String, neigh: String): List<String> {
        assumeTrue("needs a POSIX sh", File("/bin/sh").canExecute())
        val neighFile = tmp.newFile("neigh").apply { writeText(neigh + "\n") }
        val ct = File(tmp.root, "nf_conntrack")
        val script = Commands.dropConnections(mac)
            .replace("ip neigh show", "cat '${neighFile.path}'")
            .replace("> /proc/net/nf_conntrack", ">> '${ct.path}'")
        assertFalse(script.contains("ip neigh"))
        assertFalse(script.contains("/proc/"))

        val proc = ProcessBuilder("/bin/sh", "-c", script).apply {
            redirectErrorStream(true)
        }.start()
        val out = proc.inputStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(10, TimeUnit.SECONDS))
        assertEquals("sh failed: $out", 0, proc.exitValue())
        return if (ct.exists()) ct.readLines() else emptyList()
    }
}
