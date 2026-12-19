package com.vivekkaushik.wrtpulse.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkTestOpsTest {
    private val S = Commands.SECTION

    private fun probeOutput(iperf: String = "/usr/bin/iperf3", client: String = "192.168.0.134", listen: String = "") = """
$S iperf
$iperf
$S conn
$client 51514 192.168.0.1 22
$S neigh
192.168.0.134 dev br-lan lladdr AA:BB:CC:11:22:33 REACHABLE
192.168.0.13 dev br-lan lladdr 00:11:22:33:44:55 STALE
$S stations
# phy0-ap0
Station 00:11:22:33:44:55 (on phy0-ap0)
	signal:  	-71 [-73, -75] dBm
	tx bitrate:	72.2 MBit/s MCS 7 short GI
	rx bitrate:	65.0 MBit/s MCS 7
# phy1-ap0
Station aa:bb:cc:11:22:33 (on phy1-ap0)
	signal:  	-52 [-55, -54] dBm
	tx bitrate:	433.3 MBit/s VHT-MCS 9 80MHz short GI VHT-NSS 1
	rx bitrate:	390.0 MBit/s VHT-MCS 9 80MHz VHT-NSS 1
$S iw
phy#1
	Interface phy1-ap0
		ifindex 12
		addr 14:eb:b6:00:00:01
		ssid OpenWrt_5G
		type AP
		channel 36 (5180 MHz), width: 80 MHz, center1: 5210 MHz
		txpower 23.00 dBm
phy#0
	Interface phy0-ap0
		ssid OpenWrt
		type AP
		channel 6 (2437 MHz), width: 20 MHz, center1: 2437 MHz
$S cores
1
$S listen
$listen
""".trimIndent()

    @Test
    fun `the phone is found among the stations by the session's own address`() {
        val p = LinkTest.probe(probeOutput())
        assertTrue(p.iperf)
        assertEquals("192.168.0.134", p.clientIp)
        assertEquals("192.168.0.1", p.serverIp)
        assertEquals("aa:bb:cc:11:22:33", p.clientMac)
        assertEquals(-52, p.station!!.signalDbm)
        assertEquals(433.3, p.station!!.txMbps, 0.01)
        assertEquals("phy1-ap0", p.radio!!.iface)
        assertEquals("OpenWrt_5G", p.radio!!.ssid)
        assertEquals(36, p.radio!!.channel)
        assertEquals(80, p.radio!!.widthMhz)
        assertEquals("5", p.radio!!.bandGhz)
        assertEquals(1, p.cores)
        assertFalse(p.portBusy)
    }

    @Test
    fun `an address that only begins like the phone's is not the phone`() {
        // 192.168.0.13 is a prefix of 192.168.0.134: the neighbour line must match whole.
        val p = LinkTest.probe(probeOutput(client = "192.168.0.13"))
        assertEquals("00:11:22:33:44:55", p.clientMac)
        assertEquals("phy0-ap0", p.station!!.iface)
        assertEquals("2.4", p.radio!!.bandGhz)
    }

    @Test
    fun `a phone on a cable or a VPN has no station, and a missing iperf3 is seen`() {
        val p = LinkTest.probe(probeOutput(iperf = "", client = "100.64.0.7", listen = "tcp 0 0 0.0.0.0:5201 0.0.0.0:* LISTEN"))
        assertFalse(p.iperf)
        assertNull(p.clientMac)
        assertNull(p.station)
        assertNull(p.radio)
        assertTrue(p.portBusy)
    }

    @Test
    fun `the server command prints its PID, leaves a reaper and binds the session's own address`() {
        val cmd = LinkTest.serverRun("192.168.0.1", 40)
        assertTrue(cmd.startsWith("echo '$S pid' \$\$; "))
        assertTrue(cmd.contains("sleep 40;"))
        assertTrue(cmd.endsWith("exec iperf3 -s -1 -p 5201 -B '192.168.0.1' --forceflush 2>&1"))
        // An IPv6 session binds its address too, so the server is never on every interface.
        assertTrue(LinkTest.serverRun("fd00::1", 40).endsWith("-B 'fd00::1' --forceflush 2>&1"))
        assertTrue(LinkTest.serverRun("fe80::1%br-lan", 40).endsWith("-B 'fe80::1%br-lan' --forceflush 2>&1"))
        assertFalse(LinkTest.serverRun("fe80::1%br-lan'; reboot", 40).contains("reboot"))
        assertFalse(LinkTest.serverRun("1.2.3.4; reboot", 40).contains("reboot"))
        assertEquals("iperf3 -s -1 -p 5201 -B fd00::1", LinkTest.serverShown("fd00::1"))
        assertEquals("iperf3 -s -1 -p 5201 -B 192.168.0.1", LinkTest.serverShown("192.168.0.1"))
        assertEquals(4242, LinkTest.pidOf("$S pid 4242"))
        assertNull(LinkTest.pidOf("Server listening on 5201"))
    }

    @Test
    fun `stop only signals a PID that is still iperf3`() {
        val cmd = LinkTest.serverStop(4242)
        assertTrue(cmd.contains("/proc/\$p/comm"))
        assertTrue(cmd.contains("= iperf3"))
        assertTrue(cmd.endsWith("if ours; then echo running; else echo gone; fi"))
    }

    @Test
    fun `the monitor asks for the station only with a name and a MAC that are ones`() {
        assertTrue(LinkTest.monitor(20, "phy1-ap0", "aa:bb:cc:11:22:33").contains("iw dev 'phy1-ap0' station get 'aa:bb:cc:11:22:33'"))
        assertFalse(LinkTest.monitor(20, "phy1-ap0", "x'; reboot").contains("station get"))
        assertFalse(LinkTest.monitor(20, null, null).contains("station get"))
    }

    @Test
    fun `ticks fold into load, per core and in interrupts`() {
        val r = LinkTest.TickReader()
        fun tick(vararg lines: String): LinkTick? {
            r.feed("$S tick")
            lines.forEach { assertNull(r.feed(it)) }
            return r.feed("$S end")
        }
        //            user nice sys idle iowait irq softirq
        val a = tick("cpu  100 0 100 800 0 0 0 0", "cpu0 50 0 50 400 0 0 0 0", "cpu1 50 0 50 400 0 0 0 0", "signal:  	-52 [-55, -54] dBm", "tx bitrate:	433.3 MBit/s", "rx bitrate:	390.0 MBit/s")!!
        val b = tick("cpu  120 0 140 880 0 0 60 0", "cpu0 60 0 60 440 0 0 40 0", "cpu1 60 0 80 440 0 0 20 0")!!
        assertEquals(-52, a.signalDbm)
        assertEquals(433.3, a.txMbps!!, 0.01)
        assertNull(b.signalDbm)
        val load = LinkTest.load(a, b)!!
        // 200 jiffies passed, 80 of them idle.
        assertEquals(60, load.busyPct)
        assertEquals(30, load.irqPct)
        assertEquals(listOf(60, 60), load.cores)
        assertNull(LinkTest.load(a, a))
        assertNull(tick())
    }

    private fun leg(mbps: Double, cpu: Int? = 30, core: Int? = null, signal: Int? = -50, phy: Double? = 433.0) =
        LinkLeg(true, mbps, 10.0, emptyList(), 0, cpu, core, 10, null, signal, phy)

    @Test
    fun `the verdict names the first thing that explains the number`() {
        assertEquals(LinkVerdict.NOT_WIFI, LinkTest.verdict(false, listOf(leg(90.0, cpu = 97))))
        assertEquals(LinkVerdict.CPU_LIMITED, LinkTest.verdict(true, listOf(leg(90.0, cpu = 97, signal = -80))))
        // Four cores at 30% between them, one of them pegged: still the router's ceiling.
        assertEquals(LinkVerdict.CPU_LIMITED, LinkTest.verdict(true, listOf(leg(300.0, cpu = 30, core = 98))))
        assertEquals(LinkVerdict.WEAK_SIGNAL, LinkTest.verdict(true, listOf(leg(20.0, signal = -75, phy = 58.0))))
        assertEquals(LinkVerdict.BELOW_RATE, LinkTest.verdict(true, listOf(leg(60.0))))
        assertEquals(LinkVerdict.HEALTHY, LinkTest.verdict(true, listOf(leg(60.0), leg(240.0))))
        assertEquals(LinkVerdict.PLAIN, LinkTest.verdict(true, listOf(leg(60.0, phy = null))))
        assertEquals(LinkVerdict.PLAIN, LinkTest.verdict(true, emptyList()))
    }

    @Test
    fun `against another server the verdict weighs only the radio's signal`() {
        fun leg(signal: Int?) = LinkLeg(true, 50.0, 10.0, emptyList(), 0, 99, 99, 50, null, signal, 400.0)
        assertEquals(LinkVerdict.OWN_SERVER, LinkTest.verdict(true, listOf(leg(-55)), own = true))
        assertEquals(LinkVerdict.WEAK_SIGNAL, LinkTest.verdict(true, listOf(leg(-80)), own = true))
        assertEquals(LinkVerdict.OWN_SERVER, LinkTest.verdict(false, listOf(leg(-80)), own = true))
    }

    @Test
    fun `addresses that go on a command line are addresses`() {
        assertTrue(LinkTest.safeAddress("192.168.0.1"))
        assertTrue(LinkTest.safeAddress("fd00::1"))
        assertFalse(LinkTest.safeAddress(""))
        assertFalse(LinkTest.safeAddress("router.lan; reboot"))
        assertNotNull(LinkTest.PROBE)
    }

    @Test
    fun `another server reads as host, host-port, or an IPv6 address with or without brackets`() {
        assertEquals(LinkServer("192.168.1.10", 5201), LinkTest.parseServer(" 192.168.1.10 "))
        assertEquals(LinkServer("nas.lan", 5202), LinkTest.parseServer("nas.lan:5202"))
        assertEquals(LinkServer("fd00::10", 5201), LinkTest.parseServer("fd00::10"))
        assertEquals(LinkServer("fd00::10", 5300), LinkTest.parseServer("[fd00::10]:5300"))
        assertEquals("[fd00::10]:5300", LinkServer("fd00::10", 5300).shown)
        assertEquals("nas.lan", LinkServer("nas.lan", 5201).shown)
        assertEquals("nas.lan:5201", LinkServer("nas.lan", 5201).address)
        listOf("", "   ", "nas.lan:", "nas.lan:0", "nas.lan:70000", "nas lan", "[fd00::10", "[fd00::10]x", "-nas.lan", "nas.lan; reboot", "192.168.2.", "192.168.2", "300.1.1.1")
            .forEach { assertNull(it, LinkTest.parseServer(it)) }
    }
}
