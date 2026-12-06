package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.text.en
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.NlbwHost
import com.vivekkaushik.wrtpulse.ops.Parsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NlbwTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    private fun inventory() = Inventory(RouterSession(SshTarget("t"), unusedClient, { error("unused") }))

    @Test
    fun `nlbw rows sum per mac and skip the null mac`() {
        val hosts = Parsers.nlbwHosts(
            """
            {"columns":["family","mac","ip","conns","rx_bytes","rx_pkts","tx_bytes","tx_pkts","layer7"],
             "data":[
               ["ipv4","AA:5C:1E:88:04:2B","192.168.2.34",5,1000,10,200,4,"http"],
               ["ipv4","aa:5c:1e:88:04:2b","192.168.2.34",2,500,5,100,2,"dns"],
               ["ipv4","00:00:00:00:00:00","0.0.0.0",1,999,1,999,1,""]
             ]}
            """.trimIndent()
        )
        assertEquals(1, hosts.size)
        assertEquals("aa:5c:1e:88:04:2b", hosts[0].mac)
        assertEquals(1500L, hosts[0].downBytes)
        assertEquals(300L, hosts[0].upBytes)
    }

    private fun tick(rx: Long, tx: Long, hasNlbw: Boolean = true) = mapOf(
        "leases" to "2000000 aa:5c:1e:88:04:2b 192.168.2.34 pixel-8 *",
        "neigh" to "192.168.2.34 dev br-lan lladdr aa:5c:1e:88:04:2b REACHABLE",
        "assoc" to """
            # phy1-ap0
            AA:5C:1E:88:04:2B  -52 dBm / -95 dBm (SNR 43)  0 ms ago
                RX: 780.0 MBit/s   1234 Pkts.
                TX: 866.7 MBit/s   4321 Pkts.
        """.trimIndent(),
        "wifi" to "{}",
        "blocked" to "",
        "nlbwbin" to if (hasNlbw) "/usr/sbin/nlbw" else "",
        "nlbw" to if (hasNlbw)
            """{"columns":["mac","rx_bytes","tx_bytes"],"data":[["aa:5c:1e:88:04:2b",$rx,$tx]]}"""
        else "",
    )

    @Test
    fun `with nlbwmon installed a phy link rate is never shown as usage`() {
        val inv = inventory()
        inv.ingest(tick(0, 0), 1_000_000L)
        assertEquals(true, inv.nlbwPresent)
        // Single sample: no rate yet — must render "—", not the 866.7 PHY link rate.
        assertNull(inv.clients.single().downMbps)

        inv.ingest(tick(6_250_000, 625_000), 1_000_005L) // +5 s: 6.25 MB down, 0.625 MB up
        val c = inv.clients.single()
        assertEquals(10f, c.downMbps!!, 0.01f)
        assertEquals(1f, c.upMbps!!, 0.01f)
    }

    @Test
    fun `without nlbwmon the phy link rate is the honest fallback`() {
        val inv = inventory()
        inv.ingest(tick(0, 0, hasNlbw = false), 1_000_000L)
        assertEquals(false, inv.nlbwPresent)
        assertEquals(866.7f, inv.clients.single().downMbps!!, 0.01f)
    }

    @Test
    fun `remerge never disturbs the rate baseline`() {
        val inv = inventory()
        inv.ingest(tick(0, 0), 1_000_000L)
        inv.ingest(tick(6_250_000, 625_000), 1_000_005L)
        assertEquals(10f, inv.clients.single().downMbps!!, 0.01f)

        // A rename lands 2 s later: same counters re-ingested without updating rates.
        inv.ingest(tick(6_250_000, 625_000), 1_000_007L, updateRates = false)
        assertEquals(10f, inv.clients.single().downMbps!!, 0.01f)
    }

    @Test
    fun `unchanged counters decay over the window instead of snapping to zero`() {
        // nlbwmon folds long flows into its db only every ~30 s; between refreshes the
        // counters we read do not move. Rates are computed over the whole sample window.
        val inv = inventory()
        inv.ingest(tick(0, 0), 1_000_000L)
        inv.ingest(tick(6_250_000, 625_000), 1_000_005L)
        inv.ingest(tick(6_250_000, 625_000), 1_000_010L) // stale nlbw db, +5 s
        // 6.25 MB over the 10 s window = 5 Mbps, not a false zero.
        assertEquals(5f, inv.clients.single().downMbps!!, 0.01f)
    }

    @Test
    fun `same-second duplicate tick keeps the existing baseline`() {
        val inv = inventory()
        inv.ingest(tick(0, 0), 1_000_000L)
        inv.ingest(tick(6_250_000, 625_000), 1_000_005L)
        inv.ingest(tick(6_260_000, 626_000), 1_000_005L) // action refresh in the same second
        assertEquals(10f, inv.clients.single().downMbps!!, 0.01f)
    }

    @Test
    fun `remerge after a rename keeps the measured rates`() {
        val inv = inventory()
        fun tick(rx: Long, tx: Long) = mapOf(
            "leases" to "2000000 aa:5c:1e:88:04:2b 192.168.2.34 pixel-8 *",
            "neigh" to "192.168.2.34 dev br-lan lladdr aa:5c:1e:88:04:2b REACHABLE",
            "assoc" to "",
            "wifi" to "{}",
            "blocked" to "",
            "nlbwbin" to "/usr/sbin/nlbw",
            "nlbw" to """{"columns":["mac","rx_bytes","tx_bytes"],"data":[["aa:5c:1e:88:04:2b",$rx,$tx]]}""",
        )
        inv.ingest(tick(0, 0), 1_000_000L)
        inv.ingest(tick(6_250_000, 625_000), 1_000_005L)
        assertEquals(10f, inv.clients.single().downMbps!!, 0.01f)

        inv.nameOverrides = mapOf("aa:5c:1e:88:04:2b" to "Pixel")
        inv.remerge()
        val c = inv.clients.single()
        assertEquals("Pixel", c.name)
        assertEquals(10f, c.downMbps!!, 0.01f) // not reset to 0 by re-merging the same snapshot
    }

    /** Rows from the user's router: per-protocol lines that must fold into one host total. */
    @Test
    fun `cumulative usage and top protocols reach the client`() {
        val inv = inventory()
        inv.ingest(
            mapOf(
                "leases" to "2000000 38:f9:d3:b9:35:f2 192.168.2.186 macbook *",
                "neigh" to "192.168.2.186 dev br-lan lladdr 38:f9:d3:b9:35:f2 REACHABLE",
                "assoc" to "",
                "wifi" to "{}",
                "blocked" to "",
                "nlbwbin" to "/usr/sbin/nlbw",
                "nlbw" to """{"columns":["family","proto","port","mac","ip","conns","rx_bytes","rx_pkts","tx_bytes","tx_pkts","layer7"],
                    "data":[[4,"TCP",443,"38:F9:D3:B9:35:F2","192.168.2.186",11,17005297,41313,87656668,44646,"HTTPS"],
                            [4,"UDP",443,"38:f9:d3:b9:35:f2","192.168.2.186",8,1073168,1576,1098786,1282,"QUIC"],
                            [4,"TCP",22,"38:f9:d3:b9:35:f2","192.168.2.186",1,3337,12,3457,14,"SSH"]]}""",
            ),
            1_000_000L,
        )
        val c = inv.clients.single()
        assertEquals(17_005_297L + 1_073_168L + 3_337L, c.usageDown)
        assertEquals(87_656_668L + 1_098_786L + 3_457L, c.usageUp)
        assertEquals(c.usageDown!! + c.usageUp!!, c.usageTotal)
        // Busiest protocol first, and the mixed-case MAC folded into the same host.
        assertEquals("HTTPS", c.apps.first().first)
        assertEquals(listOf("HTTPS", "QUIC", "SSH"), c.apps.map { it.first })
        assertEquals(inv.totals["38:f9:d3:b9:35:f2"]!!.totalBytes, c.usageTotal)
    }

    /**
     * nlbwmon writes `"layer7": null` for traffic it could not classify. Android's org.json
     * turns that null into the string "null" via optString, which reached the card as
     * `HTTPS 44 MB · null 15 MB`. The JVM org.json returns "" instead, so the parser must
     * not lean on optString for this column; the bucket has to carry a real label.
     */
    @Test
    fun `unclassified traffic is labelled other, never null`() {
        val hosts = Parsers.nlbwHosts(
            """
            {"columns":["family","proto","port","mac","ip","conns","rx_bytes","rx_pkts","tx_bytes","tx_pkts","layer7"],
             "data":[[4,"TCP",443,"38:f9:d3:b9:35:f2","192.168.2.186",11,4000,1,40000,1,"HTTPS"],
                     [4,"UDP",5353,"38:f9:d3:b9:35:f2","192.168.2.186",3,9000,1,6000,1,null],
                     [4,"TCP",8009,"38:f9:d3:b9:35:f2","192.168.2.186",1,100,1,200,1,""],
                     [4,"TCP",22,"38:f9:d3:b9:35:f2","192.168.2.186",1,30,1,40,1,"SSH"]]}
            """.trimIndent()
        )
        val host = hosts.single()
        // The null and the blank row fold into one bucket with both rows' rx+tx bytes.
        assertEquals(
            mapOf("HTTPS" to 44_000L, NlbwHost.UNCLASSIFIED to 15_300L, "SSH" to 70L),
            host.apps,
        )
        assertEquals("other", NlbwHost.UNCLASSIFIED)
        // Ranked by bytes like any protocol, so the label shows where the bytes went.
        assertEquals(listOf("HTTPS", "other", "SSH"), host.topApps.map { it.first })
        // Every byte is accounted for in a bucket.
        assertEquals(host.totalBytes, host.apps.values.sum())
    }

    @Test
    fun `the unclassified label reaches the client card's usage line`() {
        val inv = inventory()
        inv.ingest(
            mapOf(
                "leases" to "2000000 38:f9:d3:b9:35:f2 192.168.2.186 macbook *",
                "neigh" to "192.168.2.186 dev br-lan lladdr 38:f9:d3:b9:35:f2 REACHABLE",
                "assoc" to "",
                "wifi" to "{}",
                "blocked" to "",
                "nlbwbin" to "/usr/sbin/nlbw",
                "nlbw" to """{"columns":["mac","rx_bytes","tx_bytes","layer7"],
                    "data":[["38:f9:d3:b9:35:f2",4000,40000,"HTTPS"],["38:f9:d3:b9:35:f2",9000,6000,null]]}""",
            ),
            1_000_000L,
        )
        val apps = inv.clients.single().apps
        assertEquals(listOf("HTTPS" to 44_000L, "other" to 15_000L), apps)
        assertFalse(apps.any { it.first == "null" || it.first.isBlank() })
    }

    @Test
    fun `missing nlbw binary drives the offer`() {
        val inv = inventory()
        assertNull(inv.nlbwPresent)
        inv.ingest(mapOf("nlbwbin" to "", "nlbw" to ""), 1_000L)
        assertEquals(false, inv.nlbwPresent)
    }

    @Test
    fun `the WoL button learns whether the router has a magic-packet sender`() {
        val inv = inventory()
        assertNull(inv.wolPresent)
        inv.ingest(mapOf("wakebin" to ""), 1_000L)
        assertEquals(false, inv.wolPresent)
        inv.ingest(mapOf("wakebin" to "/usr/bin/etherwake"), 1_005L)
        assertEquals(true, inv.wolPresent)
        // A snapshot from before the section existed says nothing either way.
        inv.ingest(mapOf("leases" to ""), 1_010L)
        assertEquals(true, inv.wolPresent)
    }

    @Test
    fun `opkg install plan parses sizes and free space`() {
        val plan = Parsers.installPlan(
            mapOf(
                "pm" to "opkg",
                "plan" to "Installing nlbwmon (1.1.1-1) to root...\nDownloading https://...\nConfiguring nlbwmon.",
                "sizes" to "nlbwmon|46080 B",
                "df" to "/dev/loop0 104857600 35651584 69206016 34% /overlay",
            )
        )
        assertNull(plan.problem)
        assertEquals("opkg", plan.packageManager)
        assertEquals(listOf("nlbwmon" to 46_080L as Long?), plan.packages)
        assertEquals(46_080L, plan.totalBytes)
        assertEquals(69_206_016L, plan.availKb)
    }

    /** Verified against the user's OpenWrt 25.12.5 router (apk-tools 3, aarch64). */
    @Test
    fun `apk plan sums installed sizes of every resolved package`() {
        val plan = Parsers.installPlan(
            mapOf(
                "pm" to "apk",
                "plan" to "(1/2) Installing kmod-nf-conntrack-netlink (6.12.94-r1)\n" +
                    "(2/2) Installing nlbwmon (2025.06.02~29236be6-r1)\n" +
                    "OK: 33.1 MiB in 191 packages",
                "sizes" to "kmod-nf-conntrack-netlink|32 KiB\nnlbwmon|46 KiB",
                "df" to "/dev/ubi0_3             111016      3948    102228   4% /overlay",
            )
        )
        assertNull(plan.problem)
        assertEquals(2, plan.packages.size)
        assertEquals(78L * 1024, plan.totalBytes) // 32 KiB + 46 KiB
        assertEquals(102_228L, plan.availKb)
    }

    @Test
    fun `human byte sizes parse across units`() {
        assertEquals(46L * 1024, Parsers.humanBytes("46 KiB"))
        assertEquals((1.2 * 1024 * 1024).toLong(), Parsers.humanBytes("1.2 MiB"))
        assertEquals(512L, Parsers.humanBytes("512 B"))
        assertEquals(26_113L, Parsers.humanBytes("26113 B"))
        assertNull(Parsers.humanBytes(""))
        assertNull(Parsers.humanBytes("unknown"))
    }

    @Test
    fun `a package with an unknown size makes the total unknown, not wrong`() {
        val plan = Parsers.installPlan(
            mapOf(
                "pm" to "apk",
                "plan" to "(1/2) Installing kmod-nf-conntrack-netlink (6.12.94-r1)\n(2/2) Installing nlbwmon (1-r1)",
                "sizes" to "kmod-nf-conntrack-netlink|\nnlbwmon|46 KiB",
                "df" to "/dev/ubi0_3 111016 3948 102228 4% /overlay",
            )
        )
        assertEquals(2, plan.packages.size)
        assertNull(plan.totalBytes)
    }

    @Test
    fun `plan with no resolution reports a problem`() {
        val plan = Parsers.installPlan(
            mapOf("pm" to "opkg", "plan" to "Unknown package 'nlbwmon'.", "sizes" to "", "df" to "")
        )
        assertTrue(plan.problem != null)
        assertFalse(plan.packages.isNotEmpty())
    }

    @Test
    fun `with daily periods this period is today's counters plus the month's earlier days`() {
        val inv = inventory()
        inv.ingest(tick(1_000, 100) + ("nlbwint" to "2026-12-05/1"), 1_000_000L)
        assertTrue(inv.nlbwDaily)
        // Before Usage's read the figures are today's, and say so.
        assertEquals("today", inv.periodLabel.en())
        assertEquals(1_000L, inv.clients.single().usageDown)
        inv.usePeriodBase(mapOf("aa:5c:1e:88:04:2b" to com.vivekkaushik.wrtpulse.ops.UsageHost("aa:5c:1e:88:04:2b", 50_000, 5_000)))
        assertEquals("this period", inv.periodLabel.en())
        assertEquals(51_000L, inv.clients.single().usageDown)
        assertEquals(5_100L, inv.clients.single().usageUp)
        // A new day: the counters fall back, and the roll is counted so the base is read again.
        assertEquals(0, inv.periodRolls)
        inv.ingest(tick(10, 1) + ("nlbwint" to "2026-12-05/1"), 1_000_005L)
        assertEquals(1, inv.periodRolls)
    }

    @Test
    fun `a failed nlbw read on a tick is not a new day`() {
        val inv = inventory()
        inv.ingest(tick(1_000, 100) + ("nlbwint" to "2026-12-05/1"), 1_000_000L)
        // nlbwmon restarting: the section is there but empty.
        inv.ingest(tick(1_000, 100) + ("nlbw" to "") + ("nlbwint" to "2026-12-05/1"), 1_000_005L)
        assertEquals(0, inv.periodRolls)
        inv.ingest(tick(1_200, 120) + ("nlbwint" to "2026-12-05/1"), 1_000_010L)
        assertEquals(0, inv.periodRolls)
        inv.ingest(tick(10, 1) + ("nlbwint" to "2026-12-05/1"), 1_000_015L)
        assertEquals(1, inv.periodRolls)
    }

    @Test
    fun `the strip reads the base again only after a roll or while it has none`() {
        val inv = inventory()
        val base = mapOf("aa:5c:1e:88:04:2b" to com.vivekkaushik.wrtpulse.ops.UsageHost("aa:5c:1e:88:04:2b", 50_000, 5_000))
        inv.ingest(tick(1_000, 100) + ("nlbwint" to "2026-12-05/1"), 1_000_000L)
        // No base yet: read. Asking doesn't settle it; only a base landing does.
        assertTrue(inv.periodBaseStale)
        assertTrue(inv.periodBaseStale)
        inv.usePeriodBase(base)
        // Each later visit the same day: the read still holds.
        assertFalse(inv.periodBaseStale)
        // A day rolls: stale until a read after the roll lands (a read cut off by leaving the
        // tab lands nothing, and the next visit asks again).
        inv.ingest(tick(10, 1) + ("nlbwint" to "2026-12-05/1"), 1_000_005L)
        assertTrue(inv.periodBaseStale)
        assertTrue(inv.periodBaseStale)
        inv.usePeriodBase(base)
        assertFalse(inv.periodBaseStale)
    }

    @Test
    fun `a day cut passed in the background makes the base stale though the counters only grew`() {
        val inv = inventory()
        val base = mapOf("aa:5c:1e:88:04:2b" to com.vivekkaushik.wrtpulse.ops.UsageHost("aa:5c:1e:88:04:2b", 50_000, 5_000))
        fun at(clock: String, rx: Long) = tick(rx, 100) + ("nlbwint" to "2026-12-05/1") + ("clock" to clock)
        inv.ingest(at("2026-12-05T08:00:00", 300), 1_000_000L)
        // Read at 08:00 on a +05:30 router: nlbwmon's next cut is 00:00 UTC, 05:30 there.
        val clock = com.vivekkaushik.wrtpulse.ops.Usage.parseClock("1796437800 +0530 2026-12-05")!!
        assertEquals(java.time.LocalDateTime.parse("2026-12-06T05:30:00"), Inventory.cutAfter(clock))
        inv.usePeriodBase(base, clock)
        assertFalse(inv.periodBaseStale)
        // The next night at 03:00 local is still the same UTC day: nothing to read again.
        inv.ingest(at("2026-12-06T03:00:00", 900), 1_000_005L)
        assertEquals(0, inv.periodRolls)
        assertFalse(inv.periodBaseStale)
        // Back from the background the next evening, the counters above where they were: the
        // cut has passed, so the base is read again, and counted once.
        inv.ingest(at("2026-12-06T20:00:00", 2_000), 1_000_010L)
        assertEquals(1, inv.periodRolls)
        assertTrue(inv.periodBaseStale)
        inv.ingest(at("2026-12-06T20:00:05", 2_100), 1_000_015L)
        assertEquals(1, inv.periodRolls)
        // A base read now holds until the following cut.
        inv.usePeriodBase(base, com.vivekkaushik.wrtpulse.ops.Usage.parseClock("1796567405 +0530 2026-12-06")!!)
        assertFalse(inv.periodBaseStale)
        inv.ingest(at("2026-12-06T20:01:00", 2_200), 1_000_020L)
        assertFalse(inv.periodBaseStale)
    }

    @Test
    fun `monthly periods ignore a base and keep the counters as they are`() {
        val inv = inventory()
        inv.ingest(tick(1_000, 100) + ("nlbwint" to ""), 1_000_000L)
        assertFalse(inv.nlbwDaily)
        inv.usePeriodBase(mapOf("aa:5c:1e:88:04:2b" to com.vivekkaushik.wrtpulse.ops.UsageHost("aa:5c:1e:88:04:2b", 50_000, 5_000)))
        assertEquals("this period", inv.periodLabel.en())
        assertEquals(1_000L, inv.clients.single().usageDown)
    }
}
