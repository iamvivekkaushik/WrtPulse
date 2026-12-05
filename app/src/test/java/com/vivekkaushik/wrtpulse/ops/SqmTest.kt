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

/** `uci show sqm` with the package's own config (platform/openwrt/sqm-uci in sqm-scripts 1.7.2). */
private val UCI_SHIPPED = """
    sqm.eth1=queue
    sqm.eth1.enabled='0'
    sqm.eth1.interface='eth1'
    sqm.eth1.download='85000'
    sqm.eth1.upload='10000'
    sqm.eth1.qdisc='cake'
    sqm.eth1.script='piece_of_cake.qos'
    sqm.eth1.qdisc_advanced='0'
    sqm.eth1.ingress_ecn='ECN'
    sqm.eth1.egress_ecn='ECN'
    sqm.eth1.qdisc_really_really_advanced='0'
    sqm.eth1.itarget='auto'
    sqm.eth1.etarget='auto'
    sqm.eth1.linklayer='none'
    sqm.eth1.use_mq='0'
""".trimIndent()

/** A PPPoE line: wan and its v6 companion both on pppoe-wan, the LAN with no default route. */
private val PPPOE_DUMP = """
{"interface":[
 {"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan",
  "ipv4-address":[{"address":"192.168.1.1","mask":24}],
  "route":[{"target":"192.168.1.0","mask":24,"nexthop":"0.0.0.0"}]},
 {"interface":"wan","up":true,"proto":"pppoe","device":"eth1","l3_device":"pppoe-wan","metric":0,
  "ipv4-address":[{"address":"100.64.12.34","mask":32}],
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"100.64.0.1"}]},
 {"interface":"wan6","up":true,"proto":"dhcpv6","device":"eth1","l3_device":"pppoe-wan","metric":0,
  "route":[{"target":"::","mask":0,"nexthop":"fe80::1"}]}
]}
""".trimIndent()

/** A DSA board on DHCP: the WAN socket's netdev is `wan`. */
private val DSA_DUMP = """
{"interface":[
 {"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan",
  "route":[{"target":"192.168.1.0","mask":24,"nexthop":"0.0.0.0"}]},
 {"interface":"wan","up":true,"proto":"dhcp","device":"wan","l3_device":"wan","metric":0,
  "ipv4-address":[{"address":"192.168.0.20","mask":24}],
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"192.168.0.1"}]}
]}
""".trimIndent()

/** Two uplinks with default routes: a cable on metric 10 and a Wi-Fi client on metric 20, plus a wan-zone LTE stick without one. */
private val MULTI_DUMP = """
{"interface":[
 {"interface":"wwan","up":true,"proto":"dhcp","device":"phy0-sta0","l3_device":"phy0-sta0","metric":20,
  "ipv4-address":[{"address":"192.168.43.5","mask":24}],
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"192.168.43.1"}]},
 {"interface":"wan","up":true,"proto":"dhcp","device":"eth1","l3_device":"eth1","metric":10,
  "ipv4-address":[{"address":"192.168.0.20","mask":24}],
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"192.168.0.1"}]},
 {"interface":"lte","up":true,"proto":"dhcp","device":"usb0","l3_device":"usb0","metric":30,
  "route":[{"target":"10.0.0.0","mask":8,"nexthop":"10.0.0.1"}]},
 {"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan"}
]}
""".trimIndent()

private val FW_ZONES = """
    firewall.@defaults[0]=defaults
    firewall.@defaults[0].syn_flood='1'
    firewall.@defaults[0].flow_offloading='1'
    firewall.@defaults[0].flow_offloading_hw='1'
    firewall.@zone[0]=zone
    firewall.@zone[0].name='lan'
    firewall.@zone[0].network='lan'
    firewall.@zone[1]=zone
    firewall.@zone[1].name='wan'
    firewall.@zone[1].network='wan' 'wan6' 'wwan' 'lte'
    firewall.@rule[0].name='Allow-DHCP-Renew'
""".trimIndent()

/** `tc -s qdisc show dev pppoe-wan` with piece_of_cake.qos running at 16800 kbit/s up. */
private val TC_PPPOE = """
qdisc cake 8019: root refcnt 2 bandwidth 16800Kbit besteffort triple-isolate nonat nowash no-ack-filter split-gso rtt 100ms raw overhead 0
 Sent 2853473 bytes 21036 pkt (dropped 3, overlimits 1214 requeues 0)
 backlog 0b 0p requeues 0
 memory used: 13824b of 4Mb
 capacity estimate: 16800Kbit
 min/max network layer size:           28 /    1492
                  Tin 0
  thresh      16800Kbit
  target          5.0ms
qdisc ingress ffff: parent ffff:fff1 ----------------
 Sent 3427347 bytes 13474 pkt (dropped 0, overlimits 0 requeues 0)
 backlog 0b 0p requeues 0
""".trimIndent()

/** `tc -s qdisc show dev ifb4pppoe-wan` with the download side at 85000 kbit/s, which tc prints as 85Mbit. */
private val TC_IFB = """
qdisc cake 801a: root refcnt 2 bandwidth 85Mbit besteffort triple-isolate nonat wash no-ack-filter split-gso rtt 100ms raw overhead 0
 Sent 98234 bytes 312 pkt (dropped 0, overlimits 17 requeues 0)
 backlog 0b 0p requeues 0
""".trimIndent()

/** `tc -p filter show parent ffff: dev pppoe-wan`: sqm's redirect to the ifb. */
private val TC_FILTER = """
filter protocol all pref 10 u32 chain 0
filter protocol all pref 10 u32 chain 0 fh 800: ht divisor 1
filter protocol all pref 10 u32 chain 0 fh 800::800 order 2048 key ht 800 bkt 0 flowid 1:1 not_in_hw
  match 00000000/00000000 at 0
	action order 1: mirred (Egress Redirect to device ifb4pppoe-wan) stolen
 	index 1 ref 1 bind 1
""".trimIndent()

/** simple.qos with fq_codel: HTB at the root, the rate on class 1:1. */
private val TC_HTB = """
qdisc htb 1: root refcnt 2 r2q 10 default 0x12 direct_packets_stat 0 direct_qlen 1000
 Sent 12345 bytes 100 pkt (dropped 0, overlimits 0 requeues 0)
qdisc fq_codel 120: parent 1:12 limit 1001p flows 1024 quantum 300 target 5ms interval 100ms memory_limit 4Mb ecn drop_batch 64
class htb 1:11 parent 1:1 leaf 110: prio 1 rate 128Kbit ceil 5600Kbit burst 1600b cburst 1600b
class htb 1:1 root rate 16800Kbit ceil 16800Kbit burst 1600b cburst 1600b
class htb 1:12 parent 1:1 leaf 120: prio 2 rate 2800Kbit ceil 16784Kbit burst 1600b cburst 1600b
""".trimIndent()

/** A plain multi-queue NIC with no shaper: mq and fq_codel per queue. */
private val TC_PLAIN = """
qdisc mq 0: root
 Sent 99 bytes 1 pkt (dropped 0, overlimits 0 requeues 0)
qdisc fq_codel 0: parent :1 limit 10240p flows 1024 quantum 1514 target 5ms interval 100ms memory_limit 4Mb ecn drop_batch 64
""".trimIndent()

class SqmTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun state(
        uci: String = UCI_SHIPPED,
        dump: String = PPPOE_DUMP,
        running: Set<String> = emptySet(),
        tc: Map<String, SqmTc> = emptyMap(),
        boot: Boolean = true,
        uncommitted: Int = 0,
    ) = SqmState(
        installed = true,
        bootEnabled = boot,
        hotplug = true,
        queues = Parsers.sqmQueues(Parsers.uciShow(uci)),
        uncommitted = uncommitted,
        running = running,
        uplinks = Parsers.upstreams(dump),
        links = Parsers.wanLinks(dump),
        under = Parsers.sqmUnder(dump),
        wanZone = setOf("wan", "wan6", "wwan", "lte"),
        tc = tc,
        cpus = 1,
    )

    private fun queue(section: String, vararg options: Pair<String, String>): String =
        (listOf("sqm.$section=queue") + options.map { (k, v) -> "sqm.$section.$k='$v'" }).joinToString("\n")

    // ---- uci ----

    @Test
    fun `the shipped config reads as one queue, off, on eth1`() {
        val q = Parsers.sqmQueues(Parsers.uciShow(UCI_SHIPPED)).single()
        assertEquals(SqmQueue("eth1", "0", "eth1", "85000", "10000", "cake", "piece_of_cake.qos", linklayer = "none"), q)
        assertFalse(q.on)
        assertFalse(q.tuned)
        assertEquals(Sqm.CAKE, Sqm.effectiveQdisc(q))
    }

    @Test
    fun `sections without a name keep uci's own way of naming them, in order`() {
        val uci = queue("@queue[0]", "enabled" to "1", "interface" to "pppoe-wan") + "\n" +
            queue("@queue[1]", "enabled" to "0", "interface" to "eth2") + "\n" +
            "sqm.other=notaqueue\nsqm.other.interface='eth9'"
        val qs = Parsers.sqmQueues(Parsers.uciShow(uci))
        assertEquals(listOf("@queue[0]", "@queue[1]"), qs.map { it.section })
        assertEquals("pppoe-wan", qs[0].device)
    }

    @Test
    fun `enabled is on only as the number 1, as run-openwrt's -eq reads it`() {
        fun on(v: String?) = SqmQueue("q", enabled = v).on
        assertTrue(on("1"))
        assertTrue(on(" 1"))
        assertTrue(on("01"))
        assertFalse(on("0"))
        assertFalse(on(null))
        assertFalse(on("yes"))
        assertFalse(on("on"))
        assertFalse(on("true"))
        assertFalse(on("1.0"))
    }

    @Test
    fun `the cake scripts run cake whatever qdisc says, and run's default is fq_codel`() {
        assertEquals("cake", Sqm.effectiveQdisc(SqmQueue("q", qdisc = "fq_codel", script = "layer_cake.qos")))
        assertEquals("fq_codel", Sqm.effectiveQdisc(SqmQueue("q", qdisc = "fq_codel", script = "simple.qos")))
        assertEquals("cake", Sqm.effectiveQdisc(SqmQueue("q", qdisc = "cake", script = "simple.qos")))
        assertEquals("fq_codel", Sqm.effectiveQdisc(SqmQueue("q", script = "simple.qos")))
        assertEquals("pie", Sqm.effectiveQdisc(SqmQueue("q", qdisc = "pie", script = "simplest.qos")))
    }

    // ---- tc ----

    @Test
    fun `tc's rates read as bit per second, whichever unit tc picked`() {
        assertEquals(16_800_000L, Parsers.tcRateBits("16800Kbit"))
        assertEquals(85_000_000L, Parsers.tcRateBits("85Mbit"))
        assertEquals(1_000_000_000L, Parsers.tcRateBits("1Gbit"))
        assertEquals(1_500_000_000L, Parsers.tcRateBits("1500Mbit"))
        assertEquals(999L, Parsers.tcRateBits("999bit"))
        assertEquals(10_240L, Parsers.tcRateBits("10Kibit"))
        assertNull(Parsers.tcRateBits("unlimited"))
        assertNull(Parsers.tcRateBits("16800Kbps"))
        assertNull(Parsers.tcRateBits(""))
    }

    @Test
    fun `what tc prints for a rate is what the read-back compares with`() {
        // print_rate divides by 1000 while the rate stays whole, or is past a million, and drops the rest.
        assertEquals(16_800_000L, Sqm.tcShown(16_800_000L))
        assertEquals(85_000_000L, Sqm.tcShown(85_000_000L))
        assertEquals(1_234_000_000L, Sqm.tcShown(1_234_567_000L))
        assertEquals(10_000L, Sqm.tcShown(10_000L))
        assertEquals(999L, Sqm.tcShown(999L))
        // Every rate a field can hold reads back as tc would print it.
        listOf(1L, 8L, 999L, 1_000L, 84_800L, 85_000L, 999_999L, 1_000_000L, 1_234_567L, 99_999_999L).forEach { kbit ->
            val bits = kbit * 1000L
            val printed = tcPrint(bits)
            assertEquals("$kbit kbit/s → $printed", Sqm.tcShown(bits), Parsers.tcRateBits(printed))
        }
    }

    @Test
    fun `a device's shaper is cake's bandwidth, or HTB class 1 colon 1's rate`() {
        assertEquals("cake" to 16_800_000L, Parsers.tcShaper(TC_PPPOE.lines()))
        assertEquals("cake" to 85_000_000L, Parsers.tcShaper(TC_IFB.lines()))
        assertEquals("htb" to 16_800_000L, Parsers.tcShaper(TC_HTB.lines()))
        assertEquals("mq" to null, Parsers.tcShaper(TC_PLAIN.lines()))
        // cake_mq at the root with cake instances under it.
        val mq = "qdisc cake_mq 8001: root refcnt 9\nqdisc cake 0: parent 8001:1 bandwidth 16800Kbit besteffort"
        assertEquals("cake_mq" to 16_800_000L, Parsers.tcShaper(mq.lines()))
        // cake with no rate set shapes nothing.
        assertEquals("cake" to null, Parsers.tcShaper(listOf("qdisc cake 8001: root refcnt 2 bandwidth unlimited diffserv3")))
        assertEquals(null to null, Parsers.tcShaper(emptyList()))
    }

    @Test
    fun `the tc section splits per device and its ifb`() {
        val text = listOf(
            "wrtpulse-dev pppoe-wan present", TC_PPPOE,
            "wrtpulse-ifb ifb4pppoe-wan", TC_IFB,
            "wrtpulse-dev eth1 missing",
            "wrtpulse-ifb ifb4eth1",
            "wrtpulse-dev eth2 present", TC_PLAIN,
            "wrtpulse-ifb ifb4eth2",
        ).joinToString("\n")
        val tc = Parsers.sqmTc(text)
        assertEquals(listOf("pppoe-wan", "eth1", "eth2"), tc.keys.toList())
        val p = tc.getValue("pppoe-wan")
        assertTrue(p.present)
        assertEquals("cake", p.rootKind)
        assertEquals(16_800_000L, p.shaperBits)
        assertTrue(p.ingress)
        assertEquals("ifb4pppoe-wan", p.ifb)
        assertEquals(85_000_000L, p.ifbShaperBits)
        assertEquals(SqmTc("eth1", present = false, ifb = "ifb4eth1"), tc.getValue("eth1"))
        assertFalse(tc.getValue("eth2").ingress)
        assertNull(tc.getValue("eth2").shaperBits)
    }

    @Test
    fun `hardware offloading is what fw4 loaded, and uci's defaults only without nft`() {
        val both = arrayOf("firewall.@defaults[0].flow_offloading='1'", "firewall.@defaults[0].flow_offloading_hw='1'")
        fun read(offload: String?, vararg lines: String) = Parsers.sqmState(
            "${Commands.SECTION} fw\nfirewall.@defaults[0]=defaults\n" + lines.joinToString("\n") +
                (offload?.let { "\n${Commands.SECTION} offload\n$it" } ?: "")
        ).hwOffload
        // fw4's live flow table decides: the flag set in uci can have fallen back to software, or have no table at all.
        assertTrue(read("hw"))
        assertFalse(read("none", *both))
        // Without nft (fw3), uci decides, and the hardware flag counts only alongside flow_offloading.
        assertTrue(read(null, *both))
        assertFalse(read(null, "firewall.@defaults[0].flow_offloading_hw='1'"))
        assertFalse(read(null, "firewall.@defaults[0].flow_offloading='1'"))
        assertFalse(read(null))
        assertFalse(Parsers.sqmState("").hwOffload)
    }

    @Test
    fun `the ifb is sqm's name for it, cut at 15 characters`() {
        assertEquals("ifb4pppoe-wan", Sqm.ifbName("pppoe-wan"))
        assertEquals("ifb4eth0.123456", Sqm.ifbName("eth0.1234567890"))
        assertEquals(15, Sqm.ifbName("eth0.1234567890").length)
    }

    // ---- which uplink, which section ----

    @Test
    fun `on a fresh install the page offers the default route's device and reuses the shipped stub`() {
        val s = state(dump = PPPOE_DUMP)
        assertEquals("pppoe-wan", Sqm.defaultDevice(s))
        assertEquals("wan", Sqm.ifaceOf(s, "pppoe-wan"))
        val saved = Sqm.saved(s)
        assertEquals(SqmDraft(on = false, device = "pppoe-wan", download = "85000", upload = "10000", qdisc = "cake"), saved)
        // Turning it on writes eth1's section over to pppoe-wan rather than adding a second queue.
        val on = saved.copy(on = true)
        assertEquals("eth1", Sqm.target(s, "pppoe-wan").section)
        assertEquals(listOf("enabled" to "1", "interface" to "pppoe-wan"), Sqm.changes(s, on))
        assertEquals(listOf("set sqm.eth1.enabled='1'", "set sqm.eth1.interface='pppoe-wan'"), Sqm.ops(s, on))
        assertEquals("wan · holds the default route", Sqm.deviceHint(s, "pppoe-wan").joinToString(" · ") { it.en() })
        assertEquals("piece_of_cake.qos", Sqm.scriptOf(s, on))
    }

    @Test
    fun `a DSA board's wan socket is the device`() {
        val s = state(dump = DSA_DUMP)
        assertEquals("wan", Sqm.saved(s).device)
        assertEquals("wan · holds the default route", Sqm.deviceHint(s, "wan").joinToString(" · ") { it.en() })
    }

    @Test
    fun `with two default routes the lowest metric wins and the line says so`() {
        val s = state(dump = MULTI_DUMP)
        assertEquals("eth1", Sqm.defaultDevice(s))
        assertEquals("wan · holds the default route, lowest metric of 2", Sqm.deviceHint(s, "eth1").joinToString(" · ") { it.en() })
        assertEquals("wwan · has a default route, but eth1's metric is lower", Sqm.deviceHint(s, "phy0-sta0").joinToString(" · ") { it.en() })
        assertEquals("lte · no default route", Sqm.deviceHint(s, "usb0").joinToString(" · ") { it.en() })
        // The routed uplinks best first, then the wan zone's, then what a queue names. Never the LAN.
        assertEquals(listOf("eth1", "phy0-sta0", "usb0"), Sqm.devices(s))
        assertEquals(listOf("pppoe-wan", "eth1"), Sqm.devices(state(dump = PPPOE_DUMP)))
    }

    @Test
    fun `a queue that is on is what the page opens on, on its own device`() {
        val uci = queue(
            "@queue[0]", "enabled" to "1", "interface" to "pppoe-wan", "download" to "84800", "upload" to "16800",
            "qdisc" to "cake", "script" to "piece_of_cake.qos",
        )
        val s = state(uci = uci, running = setOf("pppoe-wan"))
        assertEquals(SqmDraft(true, "pppoe-wan", "84800", "16800", "cake"), Sqm.saved(s))
        // Editing a rate writes that one line to the same section.
        val want = Sqm.saved(s).copy(download = "80000")
        assertEquals(listOf("set sqm.@queue[0].download='80000'"), Sqm.ops(s, want))
        // Switching it off writes enabled alone.
        assertEquals(listOf("set sqm.@queue[0].enabled='0'"), Sqm.ops(s, Sqm.saved(s).copy(on = false)))
    }

    @Test
    fun `a live queue on another device is never pointed somewhere else`() {
        val uci = queue("eth2", "enabled" to "1", "interface" to "eth2", "download" to "50000", "upload" to "5000",
            "qdisc" to "cake", "script" to "piece_of_cake.qos")
        val s = state(uci = uci)
        // It is what the page opens on, since it is the only queue on.
        assertEquals("eth2", Sqm.saved(s).device)
        // Moved to the default route's device, the draft gets a section of its own, named after its interface.
        val want = Sqm.saved(s).copy(device = "pppoe-wan")
        val t = Sqm.target(s, "pppoe-wan")
        assertEquals(SqmTarget("wan", null), t)
        assertEquals(
            listOf(
                "set sqm.wan=queue",
                "set sqm.wan.enabled='1'",
                "set sqm.wan.interface='pppoe-wan'",
                "set sqm.wan.download='50000'",
                "set sqm.wan.upload='5000'",
                "set sqm.wan.qdisc='cake'",
                "set sqm.wan.script='piece_of_cake.qos'",
            ),
            Sqm.ops(s, want),
        )
        // With a disabled section about, that one is reused instead.
        val withStub = state(uci = uci + "\n" + UCI_SHIPPED)
        assertEquals("eth1", Sqm.target(withStub, "pppoe-wan").section)
    }

    @Test
    fun `two sections on one device edit the one that is on`() {
        val uci = queue("a", "enabled" to "0", "interface" to "pppoe-wan") + "\n" +
            queue("b", "enabled" to "1", "interface" to "pppoe-wan")
        assertEquals("b", Sqm.target(state(uci = uci), "pppoe-wan").section)
    }

    @Test
    fun `an off section set up for another link isn't moved, and the page starts a new one`() {
        // Switched off after a move from DSL: run.sh would frame pppoe-wan as ATM with 44 bytes of overhead.
        val dsl = queue(
            "dsl", "enabled" to "0", "interface" to "eth0", "download" to "16000", "upload" to "1000",
            "qdisc" to "cake", "script" to "piece_of_cake.qos", "linklayer" to "atm", "overhead" to "44",
        )
        val s = state(uci = dsl)
        assertEquals(SqmTarget("wan", null), Sqm.target(s, "pppoe-wan"))
        // The page opens on an empty queue on the default route's device, not on the other link's rates.
        assertEquals(SqmDraft(false, "pppoe-wan", "", "", "cake"), Sqm.saved(s))
        assertEquals("set sqm.wan=queue", Sqm.ops(s, SqmDraft(true, "pppoe-wan", "84800", "16800", "cake")).first())
        // qdisc options are the link's too: run.sh hands them to cake as written.
        val opts = queue("c", "enabled" to "0", "interface" to "eth0", "eqdisc_opts" to "docsis")
        assertEquals(SqmTarget("wan", null), Sqm.target(state(uci = opts), "pppoe-wan"))
        // The shipped stub's linklayer 'none' is no link layer: with it there, it is the one reused.
        val both = state(uci = dsl + "\n" + UCI_SHIPPED)
        assertEquals("eth1", Sqm.target(both, "pppoe-wan").section)
        assertEquals("eth1", Sqm.home(both)!!.section)
        // On its own device the section keeps its link layer, which was set for that link.
        assertEquals("dsl", Sqm.target(s, "eth0").section)
        assertTrue(SqmQueue("q", linklayer = "ethernet").tuned)
        assertTrue(SqmQueue("q", iqdiscOpts = "nat dual-dsthost ingress").tuned)
        assertFalse(SqmQueue("q", linklayer = " none ", eqdiscOpts = " ").tuned)
    }

    @Test
    fun `with no queue section at all the page starts empty and Apply adds one`() {
        val s = state(uci = "")
        val saved = Sqm.saved(s)
        assertEquals(SqmDraft(false, "pppoe-wan", "", "", "cake"), saved)
        assertTrue(Sqm.problems(saved.copy(on = true)).any { "download" in it.en() })
        val want = saved.copy(on = true, download = "84800", upload = "16800")
        assertEquals(emptyList<String>(), Sqm.problems(want))
        assertEquals("set sqm.wan=queue", Sqm.ops(s, want).first())
        assertEquals(7, Sqm.ops(s, want).size)
        // A name another section has is numbered.
        val taken = state(uci = queue("wan", "enabled" to "1", "interface" to "eth9"))
        assertEquals("wan_2", Sqm.newSection(taken, "pppoe-wan"))
        // A device with no interface gives its own name, as uci allows it.
        assertEquals("eth0_2", Sqm.newSection(state(uci = ""), "eth0.2"))
    }

    @Test
    fun `changing the qdisc writes its script too, and keeping it keeps the section's own`() {
        val s = state()
        val saved = Sqm.saved(s)
        assertEquals(
            listOf("qdisc" to "fq_codel", "script" to "simple.qos"),
            Sqm.changes(s, saved.copy(qdisc = "fq_codel")).filter { it.first in setOf("qdisc", "script") },
        )
        val layer = state(uci = queue("q", "enabled" to "1", "interface" to "pppoe-wan", "download" to "1", "upload" to "1",
            "qdisc" to "cake", "script" to "layer_cake.qos"))
        assertEquals("layer_cake.qos", Sqm.scriptOf(layer, Sqm.saved(layer)))
        assertEquals(listOf("upload" to "2"), Sqm.changes(layer, Sqm.saved(layer).copy(upload = "2")))
        // A section with no script can't start, so it gets one.
        val bare = state(uci = queue("q", "enabled" to "0", "interface" to "pppoe-wan", "download" to "1", "upload" to "1"))
        assertEquals(
            listOf("enabled" to "1", "qdisc" to "cake", "script" to "piece_of_cake.qos"),
            Sqm.changes(bare, Sqm.saved(bare).copy(on = true, qdisc = "cake")),
        )
    }

    // ---- the fields ----

    @Test
    fun `rates are whole kbit per second, 0 leaves a direction alone, and both 0 is refused while on`() {
        val ok = SqmDraft(true, "pppoe-wan", "84800", "16800", "cake")
        assertEquals(emptyList<String>(), Sqm.problems(ok))
        assertEquals(emptyList<String>(), Sqm.problems(ok.copy(upload = "0")))
        assertEquals(1, Sqm.problems(ok.copy(download = "0", upload = "0")).size)
        // Off, both 0 is only what's written.
        assertEquals(emptyList<String>(), Sqm.problems(ok.copy(on = false, download = "0", upload = "0")))
        assertEquals("Type the upload rate in kbit/s, or 0 to leave uploads unshaped.", Sqm.problems(ok.copy(upload = "")).single().en())
        assertEquals(1, Sqm.problems(ok.copy(download = "123456789")).size)
        assertEquals(1, Sqm.problems(ok.copy(download = "08")).size)
        assertEquals(1, Sqm.problems(ok.copy(device = "")).size)
        assertEquals(emptyList<String>(), Sqm.problems(ok.copy(on = false, device = "")))
        assertEquals(1, Sqm.problems(ok.copy(device = "eth1;reboot")).size)
        assertEquals(1, Sqm.problems(ok.copy(qdisc = "tbf")).size)
    }

    @Test
    fun `a rate field keeps digits only, without leading zeros`() {
        assertEquals("84800", Sqm.rateInput("84800"))
        assertEquals("84800", Sqm.rateInput("84,800 kbit"))
        assertEquals("5", Sqm.rateInput("05"))
        assertEquals("0", Sqm.rateInput("000"))
        assertEquals("", Sqm.rateInput("abc"))
        assertEquals("12345678", Sqm.rateInput("123456789"))
    }

    @Test
    fun `the field shows its rate in Mbit per second`() {
        assertEquals("84.8 Mbps", Sqm.mbpsLabel("84800")?.en().orEmpty())
        assertEquals("0.5 Mbps", Sqm.mbpsLabel("500")?.en().orEmpty())
        assertEquals("not shaped", Sqm.mbpsLabel("0")?.en().orEmpty())
        assertEquals("1.50 Gbps", Sqm.mbpsLabel("1500000")?.en().orEmpty())
        assertEquals("", Sqm.mbpsLabel("")?.en().orEmpty())
    }

    @Test
    fun `the offer is 90 percent of the test, to the nearest 100 kbit, never 0`() {
        // The design's numbers: 94.2 and 18.7 Mbps measured.
        assertEquals(84_800L, Sqm.suggestKbit(94.2f))
        assertEquals(16_800L, Sqm.suggestKbit(18.7f))
        assertEquals(900_000L, Sqm.suggestKbit(1000f))
        // A slow line is rounded to 10, and nothing that moved is offered as 0, which would switch shaping off.
        assertEquals(450L, Sqm.suggestKbit(0.5f))
        assertEquals(10L, Sqm.suggestKbit(0.001f))
        assertNull(Sqm.suggestKbit(0f))
        assertNull(Sqm.suggestKbit(Float.NaN))
    }

    @Test
    fun `the test goes out by the default route's device and the one netifd built it on`() {
        assertEquals(mapOf("pppoe-wan" to setOf("eth1")), Parsers.sqmUnder(PPPOE_DUMP))
        assertEquals(setOf("pppoe-wan", "eth1"), Sqm.testPath(state(dump = PPPOE_DUMP)))
        // On DHCP the device is its own, on a DSA board's wan socket too.
        assertEquals(emptyMap<String, Set<String>>(), Parsers.sqmUnder(DSA_DUMP))
        assertEquals(setOf("wan"), Sqm.testPath(state(dump = DSA_DUMP)))
        assertEquals(setOf("eth1"), Sqm.testPath(state(dump = MULTI_DUMP)))
        // A modem's control node and an alias aren't devices; an interface that is down has no l3_device.
        val odd = """
            {"interface":[
             {"interface":"lte","up":true,"proto":"qmi","device":"/dev/cdc-wdm0","l3_device":"wwan0"},
             {"interface":"wan6","up":true,"proto":"dhcpv6","device":"@wan","l3_device":"pppoe-wan"},
             {"interface":"wanb","up":false,"proto":"pppoe","device":"eth2"}
            ]}
        """.trimIndent()
        assertEquals(emptyMap<String, Set<String>>(), Parsers.sqmUnder(odd))
        assertEquals(emptyMap<String, Set<String>>(), Parsers.sqmUnder("not json"))
        assertEquals(emptySet<String>(), Sqm.testPath(state(dump = "{}")))
    }

    @Test
    fun `a running queue voids the test on its way out, and on a device no interface is on`() {
        fun shapes(dump: String, vararg running: String) = Sqm.shapesTest(state(dump = dump, running = running.toSet()))
        assertFalse(shapes(PPPOE_DUMP))
        // PPPoE: a queue on pppoe-wan shapes the test, and so does one on eth1 beneath it.
        assertTrue(shapes(PPPOE_DUMP, "pppoe-wan"))
        assertTrue(shapes(PPPOE_DUMP, "eth1"))
        // The LAN's bridge is another interface's device: the router's own traffic out never crosses it.
        assertFalse(shapes(PPPOE_DUMP, "br-lan"))
        // No interface is on a VLAN's parent, or on a DSA board's conduit: the test may cross either.
        assertTrue(shapes(PPPOE_DUMP, "eth0"))
        assertTrue(shapes(DSA_DUMP, "wan"))
        assertTrue(shapes(DSA_DUMP, "eth0"))
        // Two uplinks: eth1 has the lowest metric. The Wi-Fi client's queue, and the LTE stick's with no
        // default route, are on other interfaces.
        assertTrue(shapes(MULTI_DUMP, "eth1"))
        assertFalse(shapes(MULTI_DUMP, "phy0-sta0", "usb0"))
        assertTrue(shapes(MULTI_DUMP, "phy0-sta0", "eth1"))
        // A second interface on eth1, to reach the modem, doesn't take eth1 off the test's way out.
        val modem = PPPOE_DUMP.replace(
            "\n]}",
            ",\n {\"interface\":\"modem\",\"up\":true,\"proto\":\"static\",\"device\":\"eth1\",\"l3_device\":\"eth1\"}\n]}",
        )
        assertTrue(modem.contains("\"modem\""))
        assertTrue(shapes(modem, "eth1"))
        assertFalse(shapes(modem, "br-lan"))
    }

    // ---- reading back ----

    private val shaped = SqmTc(
        "pppoe-wan", present = true, rootKind = "cake", shaperBits = 16_800_000L, ingress = true,
        ifb = "ifb4pppoe-wan", ifbRootKind = "cake", ifbShaperBits = 85_000_000L,
    )
    private val applied = queue(
        "eth1", "enabled" to "1", "interface" to "pppoe-wan", "download" to "85000", "upload" to "16800",
        "qdisc" to "cake", "script" to "piece_of_cake.qos",
    )
    private val want = SqmDraft(true, "pppoe-wan", "85000", "16800", "cake")

    @Test
    fun `a queue is confirmed by uci, rc dot d, its state file and tc at both rates`() {
        val s = state(uci = applied, running = setOf("pppoe-wan"), tc = mapOf("pppoe-wan" to shaped))
        assertEquals(emptyList<String>(), missingEn(s, "eth1", want))
        assertEquals(
            listOf("/etc/init.d/sqm isn't enabled, so nothing would start the queue after a reboot"),
            missingEn(s.copy(bootEnabled = false), "eth1", want),
        )
        assertEquals(
            listOf("uci changes sqm still lists 2 lines, so the commit didn't take"),
            missingEn(s.copy(uncommitted = 2), "eth1", want),
        )
        assertEquals(
            listOf("run.sh keeps no state file for pppoe-wan, so no queue runs there"),
            missingEn(s.copy(running = emptySet()), "eth1", want),
        )
        assertEquals(
            listOf("tc shows no shaper on ifb4pppoe-wan, not 85000 kbit/s", "pppoe-wan has no ingress hook sending its downloads to ifb4pppoe-wan"),
            missingEn(s.copy(tc = mapOf("pppoe-wan" to shaped.copy(ingress = false, ifbShaperBits = null))), "eth1", want),
        )
        assertEquals(
            listOf("tc shows 10000 kbit/s on pppoe-wan, not 16800 kbit/s"),
            missingEn(s.copy(tc = mapOf("pppoe-wan" to shaped.copy(shaperBits = 10_000_000L))), "eth1", want),
        )
        assertEquals(listOf("download reads '85000'"), missingEn(s, "eth1", want.copy(download = "84800")).take(1))
        assertEquals(listOf("uci has no sqm.wan"), uciMissingEn(s, "wan", want))
    }

    @Test
    fun `a rate past a gigabit is confirmed against what tc prints for it, not the rate written`() {
        val fast = want.copy(download = "1234567", upload = "2345678")
        val uci = applied.replace("download='85000'", "download='1234567'").replace("upload='16800'", "upload='2345678'")
        // tc prints 1234567 kbit/s as 1234Mbit, and 2345678 as 2345Mbit.
        val tc = shaped.copy(shaperBits = Parsers.tcRateBits("2345Mbit"), ifbShaperBits = Parsers.tcRateBits("1234Mbit"))
        val s = state(uci = uci, running = setOf("pppoe-wan"), tc = mapOf("pppoe-wan" to tc))
        assertEquals(emptyList<String>(), missingEn(s, "eth1", fast))
    }

    @Test
    fun `a direction at 0 isn't looked for in tc`() {
        val upOnly = shaped.copy(ingress = false, ifbShaperBits = null)
        val uci = applied.replace("download='85000'", "download='0'")
        val s = state(uci = uci, running = setOf("pppoe-wan"), tc = mapOf("pppoe-wan" to upOnly))
        assertEquals(emptyList<String>(), missingEn(s, "eth1", want.copy(download = "0")))
        val downOnly = shaped.copy(shaperBits = null)
        val s2 = state(uci = applied.replace("upload='16800'", "upload='0'"), running = setOf("pppoe-wan"), tc = mapOf("pppoe-wan" to downOnly))
        assertEquals(emptyList<String>(), missingEn(s2, "eth1", want.copy(upload = "0")))
    }

    @Test
    fun `off is confirmed by no state file and no shaper left on the ifb`() {
        val off = want.copy(on = false)
        val uci = applied.replace("enabled='1'", "enabled='0'")
        assertEquals(emptyList<String>(), missingEn(state(uci = uci, boot = false), "eth1", off))
        assertEquals(
            listOf("run.sh still keeps a state file for pppoe-wan", "tc still shows 85000 kbit/s on ifb4pppoe-wan"),
            missingEn(state(uci = uci, running = setOf("pppoe-wan"), tc = mapOf("pppoe-wan" to shaped)), "eth1", off),
        )
    }

    @Test
    fun `a device that doesn't exist says so`() {
        val gone = SqmTc("pppoe-wan", present = false, ifb = "ifb4pppoe-wan")
        val s = state(uci = applied, tc = mapOf("pppoe-wan" to gone))
        assertTrue(missingEn(s, "eth1", want).contains("pppoe-wan doesn't exist on the router right now, so run.sh started no queue on it"))
        assertFalse(Sqm.present(s, "pppoe-wan"))
        assertTrue(Sqm.present(state(), "pppoe-wan"))
        assertFalse(Sqm.present(state(), "eth1"))
    }

    @Test
    fun `the hub row`() {
        assertEquals("sqm-scripts not installed", Sqm.hubSummary(SqmState()).en())
        assertEquals("off", Sqm.hubSummary(state()).en())
        assertEquals("on in uci · not running", Sqm.hubSummary(state(uci = applied)).en())
        assertEquals("cake · ↓ 85.0 ↑ 16.8 Mbps", Sqm.hubSummary(state(uci = applied, running = setOf("pppoe-wan"))).en())
        assertEquals(
            "cake · ↓ 85.0 ↑ — Mbps",
            Sqm.hubSummary(state(uci = applied.replace("upload='16800'", "upload='0'"), running = setOf("pppoe-wan"))).en(),
        )
    }

    // ---- commands ----

    @Test
    fun `Apply is the batch, the commit, then enable and restart, or restart alone`() {
        val ops = listOf("set sqm.eth1.enabled='1'", "set sqm.eth1.interface='pppoe-wan'")
        assertEquals(
            "uci batch <<'WRTPULSE_EOF'\nset sqm.eth1.enabled='1'\nset sqm.eth1.interface='pppoe-wan'\nWRTPULSE_EOF\n" +
                "uci commit sqm && { /etc/init.d/sqm enable; /etc/init.d/sqm restart; }",
            Commands.sqmApply(ops, on = true),
        )
        assertTrue(Commands.sqmApply(listOf("set sqm.eth1.enabled='0'"), on = false).endsWith("uci commit sqm && /etc/init.d/sqm restart"))
    }

    @Test
    fun `Apply refuses any line that isn't one of a queue's six options in its own shape`() {
        val good = listOf(
            "set sqm.wan=queue",
            "set sqm.@queue[0].enabled='1'",
            "set sqm.wan_2.interface='eth0.2'",
            "set sqm.wan.download='0'",
            "set sqm.wan.upload='99999999'",
            "set sqm.wan.qdisc='fq_codel'",
            "set sqm.wan.script='layer_cake.qos'",
        )
        good.forEach { Commands.sqmApply(listOf(it), on = true) }
        val bad = listOf(
            "set network.wan.proto='dhcp'",
            "delete sqm.eth1",
            "set sqm.eth1.enabled='yes'",
            "set sqm.eth1.interface='eth1'; reboot; '",
            "set sqm.eth1.interface='\$(reboot)'",
            "set sqm.eth1.download='084800'",
            "set sqm.eth1.download='123456789'",
            "set sqm.eth1.qdisc='tbf'",
            "set sqm.eth1.script='../../tmp/x.qos'",
            "set sqm.eth1.verbosity='10'",
            "set sqm.eth-1.enabled='1'",
        )
        bad.forEach { line ->
            assertTrue(line, runCatching { Commands.sqmApply(listOf(line), on = true) }.isFailure)
        }
        assertTrue(runCatching { Commands.sqmApply(emptyList(), on = true) }.isFailure)
    }

    @Test
    fun `every batch the logic builds passes the whitelist`() {
        // The WAN down: no default route, so with no section naming a device the page has none.
        val noRoute = """{"interface":[{"interface":"wan","up":false,"proto":"pppoe","device":"eth1"}]}"""
        val states = listOf(
            state(), state(uci = ""), state(uci = applied), state(dump = MULTI_DUMP), state(dump = DSA_DUMP),
            state(dump = noRoute), state(uci = "", dump = noRoute), state(uci = queue("q", "enabled" to "0"), dump = noRoute),
        )
        states.forEach { s ->
            (Sqm.devices(s) + Sqm.saved(s).device).distinct().forEach { dev ->
                listOf(true, false).forEach { on ->
                    Sqm.QDISCS.forEach { q ->
                        val want = SqmDraft(on, dev, "84800", "0", q)
                        val ops = Sqm.ops(s, want)
                        // What Apply would send passes; what it can't send is refused before it is built.
                        if (ops.isNotEmpty() && Sqm.problems(s, want).isEmpty()) Commands.sqmApply(ops, on)
                    }
                }
            }
        }
        // Off, with no device, a batch that writes the interface still needs one picked.
        val none = state(uci = "", dump = noRoute)
        assertEquals("", Sqm.saved(none).device)
        assertEquals(listOf("Pick the interface to shape."), Sqm.problems(none, SqmDraft(false, "", "84800", "0", "cake")).map { it.en() })
        assertEquals(emptyList<String>(), Sqm.problems(SqmDraft(false, "", "84800", "0", "cake")))
    }

    @Test
    fun `install is the consent plan for sqm-scripts, and lands only with run dot sh`() {
        assertEquals(Commands.installPlan("sqm-scripts"), Commands.SQM_PLAN)
        assertTrue(Commands.SQM_INSTALL.contains("apk add sqm-scripts"))
        assertTrue(Commands.SQM_INSTALL.contains("opkg install sqm-scripts"))
        assertTrue(Commands.SQM_INSTALL.endsWith("[ -x /usr/lib/sqm/run.sh ] && [ -x /etc/init.d/sqm ] && echo /usr/lib/sqm/run.sh"))
    }

    // ---- run in sh and in busybox sh ----

    @Test
    fun `the whole read, run as one command, brings back the state and only reads`() {
        listOf(false, true).forEach { busybox ->
            val run = runState(busybox)
            val s = Parsers.sqmState(run.out)
            assertTrue(s.installed)
            assertTrue(s.bootEnabled)
            assertTrue(s.hotplug)
            assertEquals(listOf("eth1", "@queue[1]", "x1", "x2", "x3", "x4"), s.queues.map { it.section })
            assertEquals(1, s.uncommitted)
            assertEquals(setOf("pppoe-wan"), s.running)
            assertEquals("pppoe-wan", Sqm.defaultDevice(s))
            assertEquals(mapOf("pppoe-wan" to setOf("eth1")), s.under)
            assertEquals(setOf("wan", "wan6", "wwan", "lte"), s.wanZone)
            assertTrue(s.hwOffload)
            assertEquals(4, s.cpus)
            val p = s.tc.getValue("pppoe-wan")
            assertEquals(shaped, p)
            assertEquals(SqmTc("eth1", present = false, ifb = "ifb4eth1"), s.tc.getValue("eth1"))
            // A 15-character device: the ifb's name is cut where sqm cuts it.
            assertEquals("ifb4eth0.123456", s.tc.getValue("eth0.1234567890").ifb)
            assertEquals(setOf("pppoe-wan", "eth1", "eth0.1234567890"), s.tc.keys)
            // Read-only: uci only showed, the init script was only asked whether it is enabled, tc only showed.
            assertEquals(setOf("-q show sqm", "-q changes sqm", "-q show firewall"), run.uci.toSet())
            assertEquals(listOf("enabled"), run.init)
            assertEquals(listOf("list flowtable inet fw4 ft"), run.nft)
            assertTrue(run.tc.toString(), run.tc.all { it.startsWith("-s qdisc show dev ") || it.startsWith("qdisc show dev ") || it.startsWith("-p filter show parent ffff: dev ") })
            // The devices uci names that aren't device names were never handed to tc, and ran nothing.
            assertFalse(run.tc.any { "PWNED" in it || "*" in it })
            assertFalse(File(run.dir, "PWNED").exists() || File(run.dir, "PWNED2").exists())
        }
    }

    @Test
    fun `on a router without nft, the read takes offloading from the firewall's defaults`() {
        listOf(false, true).forEach { busybox ->
            val run = runState(busybox, nft = false)
            val s = Parsers.sqmState(run.out)
            assertTrue(run.nft.isEmpty())
            assertEquals("", Parsers.sections(run.out)["offload"].orEmpty().trim())
            assertTrue(s.hwOffload)
        }
    }

    @Test
    fun `without sqm-scripts the read says so and asks tc nothing`() {
        listOf(false, true).forEach { busybox ->
            val run = runState(busybox, installed = false)
            val s = Parsers.sqmState(run.out)
            assertFalse(s.installed)
            assertFalse(s.bootEnabled)
            assertTrue(run.tc.isEmpty())
            assertTrue(run.init.isEmpty())
        }
    }

    @Test
    fun `Apply in sh runs the batch, commits, enables and restarts, in that order`() {
        listOf(false, true).forEach { busybox ->
            val ops = listOf("set sqm.eth1.enabled='1'", "set sqm.eth1.interface='pppoe-wan'")
            val on = runApply(Commands.sqmApply(ops, on = true), busybox)
            assertEquals(listOf("uci batch", "uci commit sqm", "init enable", "init restart"), on.log)
            assertEquals(ops, on.batch)
            val off = runApply(Commands.sqmApply(listOf("set sqm.eth1.enabled='0'"), on = false), busybox)
            assertEquals(listOf("uci batch", "uci commit sqm", "init restart"), off.log)
            // A commit that fails leaves sqm alone.
            val failed = runApply(Commands.sqmApply(ops, on = true), busybox, commitFails = true)
            assertEquals(listOf("uci batch", "uci commit sqm"), failed.log)
        }
    }

    // ---- helpers ----

    /** iproute2's print_rate: divide by 1000 while whole (or past a million), integer steps. */
    private fun tcPrint(bitsIn: Long): String {
        var r = bitsIn
        val units = listOf("", "K", "M", "G", "T")
        var i = 0
        while (i < units.size - 1) {
            if (r < 1000L) break
            if (r % 1000L != 0L && r < 1_000_000L) break
            r /= 1000L
            i++
        }
        return "$r${units[i]}bit"
    }

    private class StateRun(
        val out: String,
        val uci: List<String>,
        val init: List<String>,
        val tc: List<String>,
        val nft: List<String>,
        val dir: File,
    )

    /**
     * [Commands.SQM_STATE] in sh, with stand-ins on PATH for uci, ubus and tc, the init script,
     * run.sh, the hotplug script, /var/run/sqm, /sys/class/net and /proc/cpuinfo swapped for temp
     * files, and with busybox's own tools on PATH for the busybox run.
     */
    private fun runState(busybox: Boolean, installed: Boolean = true, nft: Boolean = true): StateRun {
        val dir = tmp.newFolder()
        val bin = File(dir, "bin").apply { mkdirs() }
        val logs = File(dir, "logs").apply { mkdirs() }
        val tcDir = File(dir, "tc").apply { mkdirs() }
        val net = File(dir, "net").apply { mkdirs() }
        listOf("pppoe-wan", "eth0.1234567890", "br-lan").forEach { File(net, it).mkdirs() }
        val runDir = File(dir, "run").apply { mkdirs() }
        File(runDir, "pppoe-wan.state").writeText("IFACE=\"pppoe-wan\"\n")
        File(runDir, "available_qdiscs").mkdirs()
        val cpuinfo = File(dir, "cpuinfo").apply {
            writeText((0..3).joinToString("") { "processor\t: $it\nBogoMIPS\t: 48.00\n\n" })
        }
        val uciShow = File(dir, "uci-show").apply {
            writeText(
                UCI_SHIPPED + "\n" +
                    "sqm.@queue[1]=queue\nsqm.@queue[1].enabled='1'\nsqm.@queue[1].interface='pppoe-wan'\n" +
                    "sqm.@queue[1].download='85000'\nsqm.@queue[1].upload='16800'\n" +
                    "sqm.@queue[1].qdisc='cake'\nsqm.@queue[1].script='piece_of_cake.qos'\n" +
                    // Names uci holds that aren't devices: none of them may reach a shell or tc.
                    "sqm.x1=queue\nsqm.x1.interface='eth9;touch PWNED'\n" +
                    "sqm.x2=queue\nsqm.x2.interface='\$(touch PWNED2)'\n" +
                    "sqm.x3=queue\nsqm.x3.interface='*'\n" +
                    "sqm.x4=queue\nsqm.x4.interface='eth0.1234567890'\n"
            )
        }
        val fw = File(dir, "fw").apply { writeText(FW_ZONES + "\n") }
        File(tcDir, "pppoe-wan.qdisc").writeText(TC_PPPOE + "\n")
        File(tcDir, "pppoe-wan.filter").writeText(TC_FILTER + "\n")
        File(tcDir, "ifb4pppoe-wan.qdisc").writeText(TC_IFB + "\n")
        File(tcDir, "eth0.1234567890.qdisc").writeText(TC_PLAIN + "\n")
        exe(
            File(bin, "uci"),
            """
            echo "${'$'}*" >> '${logs.path}/uci'
            case "${'$'}*" in
              "-q show sqm") cat '${uciShow.path}' ;;
              "-q changes sqm") echo "sqm.eth1.download='80000'" ;;
              "-q show firewall") cat '${fw.path}' ;;
              *) exit 1 ;;
            esac
            """.trimIndent(),
        )
        // ubus ends its JSON with a newline, which is what keeps the next section's marker on a line of its own.
        val dump = File(dir, "dump.json").apply { writeText(PPPOE_DUMP + "\n") }
        // A fw3 router has no nft; this machine may, so that run asks for one that isn't anywhere.
        if (nft) exe(
            File(bin, "nft"),
            """
            echo "${'$'}*" >> '${logs.path}/nft'
            [ "${'$'}*" = "list flowtable inet fw4 ft" ] || exit 1
            printf 'table inet fw4 {\n\tflowtable ft {\n\t\thook ingress priority filter\n\t\tdevices = { eth1, lan1 }\n\t\tflags offload\n\t\tcounter\n\t}\n}\n'
            """.trimIndent(),
        )
        exe(
            File(bin, "ubus"),
            """
            [ "${'$'}*" = "call network.interface dump" ] || exit 1
            cat '${dump.path}'
            """.trimIndent(),
        )
        // Named apart: busybox sh runs its own tc applet ahead of PATH, and OpenWrt's busybox has none.
        if (installed) exe(
            File(bin, "faketc"),
            """
            echo "${'$'}*" >> '${logs.path}/tc'
            dev=; prev=; for a in "${'$'}@"; do [ "${'$'}prev" = dev ] && dev=${'$'}a; prev=${'$'}a; done
            case "${'$'}*" in
              "-s qdisc show dev ${'$'}dev"|"qdisc show dev ${'$'}dev") f='${tcDir.path}'/${'$'}dev.qdisc ;;
              "class show dev ${'$'}dev") f='${tcDir.path}'/${'$'}dev.class ;;
              "-p filter show parent ffff: dev ${'$'}dev") f='${tcDir.path}'/${'$'}dev.filter ;;
              *) exit 2 ;;
            esac
            [ -f "${'$'}f" ] || { echo "Cannot find device \"${'$'}dev\"" >&2; exit 1; }
            cat "${'$'}f"
            """.trimIndent(),
        )
        if (busybox) {
            assumeTrue("needs busybox", File(BUSYBOX).canExecute())
            listOf("sed", "sort", "grep", "head", "ls", "cat").forEach { tool ->
                java.nio.file.Files.createSymbolicLink(File(bin, tool).toPath(), File(BUSYBOX).toPath())
            }
        }
        val init = exe(File(dir, "sqm.init"), "echo \"${'$'}1\" >> '${logs.path}/init'; [ \"${'$'}1\" = enabled ]")
        val runSh = exe(File(dir, "run.sh"), "exit 0")
        val hotplug = File(dir, "11-sqm").apply { writeText("#!/bin/sh\n") }
        val script = Commands.SQM_STATE
            .replace(TC_WORD, "faketc")
            .replace("command -v nft", if (nft) "command -v nft" else "command -v no-such-nft")
            .replace(Commands.SQM_INIT, if (installed) init.path else File(dir, "no-init").path)
            .replace(Commands.SQM_RUN, if (installed) runSh.path else File(dir, "no-run").path)
            .replace(Commands.SQM_HOTPLUG, hotplug.path)
            .replace(Commands.SQM_STATE_DIR, runDir.path)
            .replace("/sys/class/net/", net.path + "/")
            .replace("/proc/cpuinfo", cpuinfo.path)
        // Every tc the read runs went to the stand-in: `command -v`, the device's three and its filter, the ifb's three.
        assertEquals(8, TC_WORD.findAll(Commands.SQM_STATE).count())
        assertFalse(TC_WORD.containsMatchIn(script))
        assertFalse(script.contains("/etc/"))
        assertFalse(script.contains("/var/run"))
        val out = runShell(script, dir, shell(busybox), path = bin.path + ":" + System.getenv("PATH"))
        fun log(name: String) = File(logs, name).takeIf { it.exists() }?.readLines().orEmpty()
        return StateRun(out, log("uci"), log("init"), log("tc"), log("nft"), dir)
    }

    private class ApplyRun(val log: List<String>, val batch: List<String>)

    /** An Apply command in sh, with uci and the init script as stand-ins that log each call. */
    private fun runApply(command: String, busybox: Boolean, commitFails: Boolean = false): ApplyRun {
        val dir = tmp.newFolder()
        val bin = File(dir, "bin").apply { mkdirs() }
        val log = File(dir, "log")
        val batch = File(dir, "batch")
        exe(
            File(bin, "uci"),
            """
            case "${'$'}1" in
              batch) echo "uci batch" >> '${log.path}'; cat > '${batch.path}' ;;
              commit) echo "uci commit ${'$'}2" >> '${log.path}'; ${if (commitFails) "exit 1" else "exit 0"} ;;
              *) exit 1 ;;
            esac
            """.trimIndent(),
        )
        val init = exe(File(dir, "sqm.init"), "echo \"init ${'$'}1\" >> '${log.path}'")
        val script = command.replace(Commands.SQM_INIT, init.path)
        if (busybox) {
            assumeTrue("needs busybox", File(BUSYBOX).canExecute())
            java.nio.file.Files.createSymbolicLink(File(bin, "cat").toPath(), File(BUSYBOX).toPath())
        }
        runShell(script, dir, shell(busybox), path = bin.path + ":" + System.getenv("PATH"), mustSucceed = false)
        return ApplyRun(log.readLines(), batch.takeIf { it.exists() }?.readLines()?.filter { it.isNotEmpty() }.orEmpty())
    }

    private fun exe(file: File, body: String): File = file.apply {
        writeText("#!/bin/sh\n$body\n")
        setExecutable(true)
    }

    private fun shell(busybox: Boolean): List<String> {
        if (busybox) assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        return if (busybox) listOf(BUSYBOX, "sh", "-c") else listOf("/bin/sh", "-c")
    }

    private fun runShell(script: String, dir: File, shell: List<String>, path: String? = null, mustSucceed: Boolean = true): String {
        assumeTrue("needs a POSIX sh", File(shell.first()).canExecute())
        val proc = ProcessBuilder(shell + script).apply {
            directory(dir)
            redirectErrorStream(false)
            if (path != null) environment()["PATH"] = path
        }.start()
        val out = proc.inputStream.bufferedReader().readText()
        val err = proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(20, TimeUnit.SECONDS))
        if (mustSucceed) assertEquals("sh failed: $err", 0, proc.exitValue())
        return out
    }

    private companion object {
        const val BUSYBOX = "/usr/bin/busybox"

        /** `tc` where the read runs it: as a command word, not inside a path or another word. */
        val TC_WORD = Regex("(?<![\\w/.-])tc(?= )")
    }
}

/** The read-back clauses in English (#18). */
private fun missingEn(s: SqmState, section: String, want: SqmDraft): List<String> = Sqm.missing(s, section, want).map { it.en() }

private fun uciMissingEn(s: SqmState, section: String, want: SqmDraft): List<String> = Sqm.uciMissing(s, section, want).map { it.en() }
