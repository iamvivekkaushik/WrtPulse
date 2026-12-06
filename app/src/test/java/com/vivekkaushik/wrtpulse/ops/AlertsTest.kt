package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val S = Commands.SECTION

/** What [Commands.ALERT_POLL] prints on a router like the home one: two clients online, one lease gone quiet. */
private fun pollOutput(
    now: Long,
    overlay: String = "/dev/ubi0_3   47104   43218   3886  92% /overlay",
    wan: String = "  eth1: 1000000    900    0    0    0     0          0         0   500000    800    0    0    0     0       0          0",
    tool: String = "owut",
    extraStation: String = "",
) = """
$S info
{"localtime": 1764950000, "uptime": 86400, "load": [1000, 2000, 3000], "memory": {"total": 1000, "free": 500}}
$S overlay
$overlay
$S leases
${now / 1000 + 3600} ec:da:3b:41:9f:20 192.168.2.77 espressif *
${now / 1000 + 3600} 00:11:32:6f:b2:44 192.168.2.10 synology-nas *
${now / 1000 + 3600} de:ad:be:ef:00:01 192.168.2.99 sleeping-laptop *
$S neigh
192.168.2.10 dev br-lan lladdr 00:11:32:6f:b2:44 STALE
100.64.0.1 dev eth1 lladdr 00:01:5c:aa:bb:cc REACHABLE
$S wifi
{"radio0": {"up": true, "config": {"band": "2g"}, "interfaces": [{"section": "default_radio0", "ifname": "phy0-ap0", "config": {"mode": "ap", "ssid": "home"}}]}}
$S assoc
# phy0-ap0
Station ec:da:3b:41:9f:20 (on phy0-ap0)
	signal:  	-52 [-59, -53] dBm
$extraStation
$S wan
$wan
$S tool
$tool
""".trimIndent()

class AlertSettingsTest {

    @Test
    fun `settings survive a round trip, unknown kinds dropped`() {
        val s = AlertSettings(setOf(AlertKind.Offline, AlertKind.Flash), flashPct = 85, anyNetwork = true)
        assertEquals(s, AlertSettings.fromJson(s.toJson()))
        assertEquals(setOf(AlertKind.Flash), AlertSettings.fromJson("""{"enabled":"flash,bogus"}""").enabled)
        assertEquals(AlertSettings(), AlertSettings.fromJson(null))
        assertEquals(AlertSettings(), AlertSettings.fromJson("not json"))
    }

    @Test
    fun `state and snapshot survive a round trip`() {
        val st = AlertState(
            lastAnswerMs = 5, downAlerted = true, keyAlerted = "SHA256:x", seeded = true, firmwareAlerted = "26.03.1", lastReadBytes = 3174,
            homeKeys = setOf("net=1;gw=192.168.1.1;dhcp=;dns=lan", "net=2;gw=;dhcp=;dns="),
            lastOutcome = CheckOutcome.Away, lastAway = AwayWhy.OtherNetwork,
            strangerKeys = listOf("SHA256:b", "SHA256:a"),
        )
        assertEquals(st, AlertState.fromJson(st.toJson()))
        val snap = RouterSnapshot(10, true, uptimeS = 3, clientCount = 2, flashPct = 92, rxBps = null, owut = false, bytesRead = 3100)
        assertEquals(snap, RouterSnapshot.fromJson(snap.toJson()))
    }
}

/** Every alert off must leave nothing scheduled. */
class AlertScheduleTest {
    private class FakeScheduler : AlertScheduler {
        var scheduled = 0
        var cancelled = 0
        override fun schedule() { scheduled++ }
        override fun cancel() { cancelled++ }
    }

    @Test
    fun `every alert off on every router cancels the job`() {
        val f = FakeScheduler()
        Alerts.sync(mapOf("a" to AlertSettings(), "b" to AlertSettings(anyNetwork = true)), emptySet(), f)
        assertEquals(1, f.cancelled)
        assertEquals(0, f.scheduled)
    }

    @Test
    fun `no routers with settings at all cancels the job`() {
        val f = FakeScheduler()
        Alerts.sync(emptyMap(), emptySet(), f)
        assertEquals(1, f.cancelled)
    }

    @Test
    fun `one alert on anywhere keeps it scheduled`() {
        val f = FakeScheduler()
        Alerts.sync(mapOf("a" to AlertSettings(), "b" to AlertSettings(setOf(AlertKind.Flash))), emptySet(), f)
        assertEquals(1, f.scheduled)
        assertEquals(0, f.cancelled)
    }

    @Test
    fun `switching the last alert off cancels after it was scheduled`() {
        val f = FakeScheduler()
        var s = AlertSettings().with(AlertKind.NewDevice, true)
        Alerts.sync(mapOf("a" to s), emptySet(), f)
        s = s.with(AlertKind.NewDevice, false)
        Alerts.sync(mapOf("a" to s), emptySet(), f)
        assertEquals(1, f.scheduled)
        assertEquals(1, f.cancelled)
    }

    // The home-screen widget (#22) refreshes through the same job.

    @Test
    fun `a widget with every alert off keeps the job scheduled`() {
        val f = FakeScheduler()
        Alerts.sync(mapOf("home" to AlertSettings()), setOf("home"), f)
        assertEquals(1, f.scheduled)
        assertEquals(0, f.cancelled)
    }

    @Test
    fun `a widget for a router with no alert settings at all keeps it scheduled`() {
        val f = FakeScheduler()
        Alerts.sync(emptyMap(), setOf("cabin"), f)
        assertEquals(1, f.scheduled)
    }

    @Test
    fun `removing the last widget with every alert off cancels the job`() {
        val f = FakeScheduler()
        val off = mapOf("home" to AlertSettings())
        Alerts.sync(off, setOf("home"), f)
        Alerts.sync(off, emptySet(), f)
        assertEquals(1, f.scheduled)
        assertEquals(1, f.cancelled)
    }

    @Test
    fun `removing the last widget with an alert on keeps the job`() {
        val f = FakeScheduler()
        val on = mapOf("home" to AlertSettings(setOf(AlertKind.Offline)))
        Alerts.sync(on, setOf("home"), f)
        Alerts.sync(on, emptySet(), f)
        assertEquals(2, f.scheduled)
        assertEquals(0, f.cancelled)
    }

    @Test
    fun `targets are routers with an alert on plus routers with a widget`() {
        val all = mapOf(
            "home" to AlertSettings(setOf(AlertKind.Flash)),
            "office" to AlertSettings(),
            "lab" to AlertSettings(anyNetwork = true),
        )
        assertEquals(setOf("home", "cabin"), Alerts.targets(all, setOf("cabin")))
        assertEquals(setOf("home", "office"), Alerts.targets(all, setOf("office")))
        assertEquals(setOf("home"), Alerts.targets(all, emptySet()))
    }
}

class HomeCheckTest {
    private val on = AlertSettings(setOf(AlertKind.Offline))
    // Home and a hotel whose router also sits at 192.168.1.1: only the connection tells them apart.
    private val homeKey = Alerts.netKey(101, listOf("192.168.1.1"), "192.168.1.1", "lan")
    private val hotelKey = Alerts.netKey(117, listOf("192.168.1.1"), "192.168.1.1", "lan")
    private val atHome = NetView(onLocalNetwork = true, keys = setOf(homeKey))
    private val atHotel = NetView(onLocalNetwork = true, keys = setOf(hotelKey))

    @Test
    fun `off Wi-Fi the check is skipped, never an alert`() {
        assertTrue(Alerts.plan(on, NetView(onLocalNetwork = false), setOf(homeKey)) is CheckPlan.Skip)
    }

    @Test
    fun `on the network where the router last answered, silence means down`() {
        assertEquals(true, (Alerts.plan(on, atHome, setOf(homeKey)) as CheckPlan.Dial).silenceIsDown)
    }

    @Test
    fun `another network with the same gateway address is not home`() {
        val p = Alerts.plan(on, atHotel, setOf(homeKey)) as CheckPlan.Dial
        assertFalse(p.silenceIsDown)
        // Which may be the home Wi-Fi rejoined: the line doesn't claim the phone is away.
        assertEquals(AwayWhy.OtherNetwork, p.away)
    }

    @Test
    fun `before the router has ever answered, nowhere is home`() {
        val p = Alerts.plan(on, atHome, emptySet()) as CheckPlan.Dial
        assertFalse(p.silenceIsDown)
        assertEquals(AwayWhy.NotSeen, p.away)
    }

    @Test
    fun `with a VPN up silence says nothing, even on the home Wi-Fi`() {
        val p = Alerts.plan(on, atHome.copy(vpn = true), setOf(homeKey)) as CheckPlan.Dial
        assertFalse(p.silenceIsDown)
        assertEquals(AwayWhy.Vpn, p.away)
    }

    @Test
    fun `any network always dials and treats silence as down`() {
        val any = on.copy(anyNetwork = true)
        assertEquals(CheckPlan.Dial(true), Alerts.plan(any, NetView(false)))
        assertEquals(CheckPlan.Dial(true), Alerts.plan(any, atHotel, setOf(homeKey)))
    }

    @Test
    fun `a network key is the connection, IPv4 gateway, DHCP server and domains, in a stable order`() {
        assertEquals("net=7;gw=10.0.0.1+192.168.1.1;dhcp=192.168.1.1;dns=lan", Alerts.netKey(7, listOf("192.168.1.1", "10.0.0.1"), "192.168.1.1", " lan "))
        assertEquals("net=7;gw=;dhcp=;dns=", Alerts.netKey(7, emptyList(), null, null))
    }
}

class AlertSnapshotTest {
    private val now = 1_764_950_000_000L

    @Test
    fun `a poll reads uptime, flash, online clients, counters and owut`() {
        val out = pollOutput(now)
        val read = Alerts.snapshot(out, now, previous = null)
        val s = read.snapshot
        assertTrue(s.reachable)
        assertEquals(86400L, s.uptimeS)
        assertEquals(92, s.flashPct)
        assertEquals(3886L, s.flashFreeKb)
        assertEquals(1_000_000L, s.rxBytes)
        assertEquals(500_000L, s.txBytes)
        assertEquals(true, s.owut)
        assertNull("no previous reading, no rate", s.rxBps)
        assertEquals(out.toByteArray().size, s.bytesRead)
        // The station and the wired neighbour are online and counted; the device holding a lease
        // with no presence is not counted, but is part of what is known, so its waking is not "new".
        assertEquals(
            setOf("ec:da:3b:41:9f:20", "00:11:32:6f:b2:44", "de:ad:be:ef:00:01"),
            read.clients.map { it.mac }.toSet(),
        )
        assertEquals(2, s.clientCount)
        // No network: the notification words it "offline" (alerts_notify_device_offline).
        assertEquals("", read.clients.first { it.mac == "de:ad:be:ef:00:01" }.network)
        val esp = read.clients.first { it.mac == "ec:da:3b:41:9f:20" }
        assertEquals("espressif", esp.name)
        assertEquals("192.168.2.77", esp.ip)
        assertEquals("home · 2.4G", esp.network)
    }

    @Test
    fun `the rate is the average since the previous check`() {
        val prev = RouterSnapshot(now - 900_000, true, rxBytes = 100_000, txBytes = 50_000)
        val s = Alerts.snapshot(pollOutput(now), now, prev).snapshot
        assertEquals((1_000_000L - 100_000) * 1000 / 900_000, s.rxBps)
        assertEquals((500_000L - 50_000) * 1000 / 900_000, s.txBps)
    }

    @Test
    fun `a silent check drops the counters, so the next answer has no rate rather than an inflated one`() {
        val t0 = now - 30 * 60_000L
        val answered = RouterSnapshot(t0, true, uptimeS = 5, clientCount = 3, rxBytes = 1_000_000, txBytes = 500_000, rxBps = 10, txBps = 5)
        val silent = Alerts.silentSnapshot(answered, now - 15 * 60_000L)
        assertFalse(silent.reachable)
        assertNull(silent.rxBytes)
        assertNull(silent.txBytes)
        assertNull(silent.rxBps)
        assertNull(silent.rateWindowS)
        assertEquals(3, silent.clientCount)
        val next = Alerts.snapshot(pollOutput(now), now, silent).snapshot
        assertNull(next.rxBps)
        assertNull(next.txBps)
        assertEquals(1_000_000L, next.rxBytes)
    }

    @Test
    fun `the firmware switch shows with owut, and while it is on even without owut`() {
        val off = AlertSettings(setOf(AlertKind.Offline))
        val fw = off.with(AlertKind.Firmware, true)
        assertTrue(Alerts.firmwareOffered(off, true))
        assertFalse(Alerts.firmwareOffered(off, false))
        assertFalse(Alerts.firmwareOffered(off, null))
        assertTrue("owut gone: the switch stays so it can be turned off", Alerts.firmwareOffered(fw, false))
        assertTrue(Alerts.firmwareOffered(fw, null))
    }

    @Test
    fun `counters that went backwards (a reboot) give no rate, not a negative one`() {
        val prev = RouterSnapshot(now - 900_000, true, rxBytes = 9_000_000, txBytes = 9_000_000)
        val s = Alerts.snapshot(pollOutput(now), now, prev).snapshot
        assertNull(s.rxBps)
        assertNull(s.txBps)
    }

    @Test
    fun `no owut, no overlay line and no default route read as unknowns`() {
        val s = Alerts.snapshot(pollOutput(now, overlay = "", wan = "", tool = "none"), now, null).snapshot
        assertEquals(false, s.owut)
        assertNull(s.flashPct)
        assertNull(s.rxBytes)
    }

    @Test
    fun `a proc net dev line gives rx and tx bytes`() {
        assertEquals(
            123L to 456L,
            Alerts.netDevCounters("pppoe-wan:     123   1 0 0 0 0 0 0     456   2 0 0 0 0 0 0"),
        )
        assertNull(Alerts.netDevCounters("garbage"))
    }
}

class AlertEvaluateTest {
    private val now = 1_764_950_000_000L
    private val all = AlertSettings(setOf(AlertKind.Offline, AlertKind.NewDevice, AlertKind.Flash, AlertKind.Firmware))
    private val home = CheckPlan.Dial(silenceIsDown = true)
    private val away = CheckPlan.Dial(silenceIsDown = false)

    private fun answered(flash: Int = 50, vararg macs: String) = DialOutcome.Answered(
        PollRead(
            RouterSnapshot(now, true, flashPct = flash, flashFreeKb = 2100, owut = true, bytesRead = 3174),
            macs.map { SeenClient(it, "dev-$it", "192.168.2.2", "home · 5G") },
        )
    )

    private fun eval(
        state: AlertState,
        outcome: DialOutcome?,
        plan: CheckPlan = home,
        known: Set<String> = emptySet(),
        settings: AlertSettings = all,
        firmware: UpgradeCheck? = null,
        asked: Boolean = false,
        net: NetView? = null,
    ) = Alerts.evaluate(settings, state, plan, outcome, known, now, firmware, asked, net)

    @Test
    fun `the first answer records every device without alerting`() {
        val e = eval(AlertState(), answered(50, "aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:02"))
        assertTrue(e.notes.isEmpty())
        assertEquals(listOf("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:02"), e.newMacs)
        assertTrue(e.state.seeded)
        assertEquals("home-gw answered · 3.1 kB", Alerts.lastLine(e.state, "home-gw")?.en())
    }

    @Test
    fun `after the baseline a MAC not seen before alerts, once`() {
        val known = setOf("aa:aa:aa:aa:aa:01")
        val e = eval(AlertState(seeded = true), answered(50, "aa:aa:aa:aa:aa:01", "ec:da:3b:41:9f:20"), known = known)
        val note = e.notes.single() as AlertNote.NewDevices
        assertEquals("ec:da:3b:41:9f:20", note.clients.single().mac)
        assertEquals(listOf("ec:da:3b:41:9f:20"), e.newMacs)
        // Next check: now known, nothing posted.
        val again = eval(e.state, answered(50, "aa:aa:aa:aa:aa:01", "ec:da:3b:41:9f:20"), known = known + e.newMacs)
        assertTrue(again.notes.isEmpty())
    }

    @Test
    fun `with the new-device alert off, devices are still recorded, so turning it on later does not flood`() {
        val off = all.with(AlertKind.NewDevice, false)
        val e = eval(AlertState(seeded = true), answered(50, "ec:da:3b:41:9f:20"), settings = off)
        assertTrue(e.notes.isEmpty())
        assertEquals(listOf("ec:da:3b:41:9f:20"), e.newMacs)
    }

    @Test
    fun `not answering at home alerts once, and an answer takes it back`() {
        val first = eval(AlertState(lastAnswerMs = now - 1_000_000), DialOutcome.Silent("timeout"))
        assertEquals(AlertNote.NotAnswering(now - 1_000_000), first.notes.single())
        assertTrue(first.state.downAlerted)
        val second = eval(first.state, DialOutcome.Silent("timeout"))
        assertTrue("still down: no second alert", second.notes.isEmpty())
        val back = eval(second.state, answered())
        assertEquals(setOf(AlertKind.Offline), back.clears)
        assertFalse(back.state.downAlerted)
    }

    @Test
    fun `silence away from home says nothing`() {
        val e = eval(AlertState(), DialOutcome.Silent("no route"), plan = away)
        assertTrue(e.notes.isEmpty())
        assertFalse(e.state.downAlerted)
        assertTrue(Alerts.lastLine(e.state, "home-gw")!!.en().startsWith("away from home"))
    }

    /** The settings screen's line is worded when shown (#18), from what the check stored; these are the old words. */
    @Test
    fun `the last-check line is worded from how the check ended`() {
        fun line(o: CheckOutcome?, bytes: Int? = null) = Alerts.lastLine(AlertState(lastOutcome = o, lastReadBytes = bytes), "home-gw")?.en()
        assertNull(line(null))
        assertEquals("home-gw answered · 812 B", line(CheckOutcome.Answered, 812))
        // A state saved before the size was kept: no "0 B".
        assertEquals("home-gw answered", line(CheckOutcome.Answered))
        assertEquals("home-gw did not answer", line(CheckOutcome.Silent))
        assertEquals("away from home · home-gw not on this network", line(CheckOutcome.Away))
        fun away(why: AwayWhy) = Alerts.lastLine(AlertState(lastOutcome = CheckOutcome.Away, lastAway = why), "home-gw")?.en()
        assertEquals("a VPN is up · silence here can't say it is down", away(AwayWhy.Vpn))
        assertEquals("not yet seen answering on this network · silence can't say it is down", away(AwayWhy.NotSeen))
        assertEquals("not the network it last answered on · silence can't say it is down", away(AwayWhy.OtherNetwork))
        assertEquals("home-gw refused the saved sign-in", line(CheckOutcome.AuthRejected))
        assertEquals("no saved sign-in for home-gw", line(CheckOutcome.NoCredential))
        assertEquals("home-gw presented a different host key · not signed in", line(CheckOutcome.KeyChanged))
        assertEquals("home-gw offered a key type with no pin · open the app to confirm it", line(CheckOutcome.NotPinned))
    }

    @Test
    fun `a skipped check posts nothing and says why`() {
        val e = eval(AlertState(), null, plan = CheckPlan.Skip)
        assertTrue(e.notes.isEmpty())
        assertEquals("skipped · not on Wi-Fi", Alerts.lastLine(e.state, "home-gw")?.en())
        assertEquals(now, e.state.lastCheckMs)
    }

    @Test
    fun `with the not-answering alert off, silence posts nothing`() {
        val e = eval(AlertState(), DialOutcome.Silent("timeout"), settings = all.with(AlertKind.Offline, false))
        assertTrue(e.notes.isEmpty())
        assertFalse(e.state.downAlerted)
    }

    @Test
    fun `the off-home key alert neither replaces not answering nor goes when the router answers`() {
        // Down at home: "not answering" is posted under the kind's key.
        val down = eval(AlertState(), DialOutcome.Silent("timeout"))
        val notAnswering = down.notes.single()
        assertEquals("offline", Alerts.notificationKey(notAnswering))
        // Then another network's host at the router's address: its own notification.
        val stranger = eval(down.state, DialOutcome.KeyChanged("SHA256:stranger"), plan = away)
        val key = stranger.notes.single()
        assertTrue(stranger.state.downAlerted)
        assertEquals("offline:key", Alerts.notificationKey(key))
        assertNotEquals(Alerts.notificationKey(notAnswering), Alerts.notificationKey(key))
        // The router answers at home: "not answering" is taken back, the key alert is not.
        val back = eval(stranger.state, answered())
        assertEquals(setOf(AlertKind.Offline), back.clears)
        assertEquals(listOf("offline"), back.clears.map(Alerts::clearKey))
        assertFalse(Alerts.notificationKey(key) in back.clears.map(Alerts::clearKey))
        // At home the key change still shares "not answering"'s notification: an answer ends both.
        assertEquals("offline", Alerts.notificationKey(AlertNote.KeyChanged("SHA256:new")))
        assertEquals("offline", Alerts.notificationKey(AlertNote.SignInRefused))
    }

    @Test
    fun `a different key off the home connection alerts once, worded for both, and an answer home doesn't re-arm it`() {
        val e = eval(AlertState(), DialOutcome.KeyChanged("SHA256:stranger"), plan = away)
        assertEquals(AlertNote.KeyChanged("SHA256:stranger", atHome = false), e.notes.single())
        assertNull("the home alert's memory is untouched, so the router changing its key still alerts", e.state.keyAlerted)
        assertEquals(CheckOutcome.KeyElsewhere, e.state.lastOutcome)
        assertEquals(
            "a host with another key answers at home-gw's address · not the network it last answered on",
            Alerts.lastLine(e.state, "home-gw")?.en(),
        )
        // The same device on the next visit, after the router answered at home in between: quiet.
        val home = eval(e.state, answered()).state
        assertTrue(eval(home, DialOutcome.KeyChanged("SHA256:stranger"), plan = away).notes.isEmpty())
        // A different key there is news again; and at home the same key is the router's: a home alert.
        assertEquals(1, eval(home, DialOutcome.KeyChanged("SHA256:other"), plan = away).notes.size)
        assertEquals(AlertNote.KeyChanged("SHA256:stranger"), eval(home, DialOutcome.KeyChanged("SHA256:stranger")).notes.single())
        // With the alert off, nothing, and nothing remembered.
        val off = eval(AlertState(), DialOutcome.KeyChanged("SHA256:x"), plan = away, settings = all.with(AlertKind.Offline, false))
        assertTrue(off.notes.isEmpty())
        assertTrue(off.state.strangerKeys.isEmpty())
    }

    /**
     * The router is the access point and is reflashed: its reboot drops the phone's Wi-Fi, the
     * rejoin is a new connection, so the plan is not home, and no pinned answer will make it home
     * again. The changed key still alerts, and a key alerted at home doesn't alert twice.
     */
    @Test
    fun `a router reflashed while it is the access point still raises the key alert after the rejoin`() {
        val wifi = NetView(onLocalNetwork = true, keys = setOf("net=101;gw=192.168.1.1;dhcp=192.168.1.1;dns=lan"))
        val home = eval(AlertState(), answered(), plan = away, net = wifi).state
        val rejoined = wifi.copy(keys = setOf("net=102;gw=192.168.1.1;dhcp=192.168.1.1;dns=lan"))
        val plan = Alerts.plan(all, rejoined, home.homeKeys)
        assertEquals(false, (plan as CheckPlan.Dial).silenceIsDown)
        val e = eval(home, DialOutcome.KeyChanged("SHA256:reflashed"), plan = plan, net = rejoined)
        assertEquals(AlertNote.KeyChanged("SHA256:reflashed", atHome = false), e.notes.single())
        assertTrue(eval(e.state, DialOutcome.KeyChanged("SHA256:reflashed"), plan = plan, net = rejoined).notes.isEmpty())
        val alertedHome = eval(AlertState(), DialOutcome.KeyChanged("SHA256:k")).state
        assertTrue(eval(alertedHome, DialOutcome.KeyChanged("SHA256:k"), plan = away).notes.isEmpty())
    }

    @Test
    fun `remembered stranger keys are capped`() {
        var st = AlertState()
        repeat(Alerts.MAX_STRANGER_KEYS + 3) { st = eval(st, DialOutcome.KeyChanged("SHA256:k$it"), plan = away).state }
        assertEquals(Alerts.MAX_STRANGER_KEYS, st.strangerKeys.size)
        assertEquals("SHA256:k${Alerts.MAX_STRANGER_KEYS + 2}", st.strangerKeys.last())
    }

    @Test
    fun `an answer on a local network with no VPN makes it home, but not over a VPN or with any network`() {
        val wifi = NetView(onLocalNetwork = true, keys = setOf("net=101;gw=192.168.1.1;dhcp=;dns=lan"))
        assertEquals(wifi.keys, eval(AlertState(), answered(), plan = away, net = wifi).state.homeKeys)
        val old = AlertState(homeKeys = setOf("net=90;gw=;dhcp=;dns="))
        assertEquals(old.homeKeys, eval(old, answered(), plan = away, net = wifi.copy(vpn = true)).state.homeKeys)
        assertEquals(old.homeKeys, eval(old, answered(), net = wifi, settings = all.copy(anyNetwork = true)).state.homeKeys)
        // A mesh node or a router saved by name: home is wherever it answered, whatever its address.
        val then = eval(AlertState(), answered(), plan = away, net = wifi).state
        assertEquals(true, (Alerts.plan(all, wifi, then.homeKeys) as CheckPlan.Dial).silenceIsDown)
    }

    @Test
    fun `a changed host key at home alerts once per presented key`() {
        val e = eval(AlertState(), DialOutcome.KeyChanged("SHA256:new"))
        assertEquals(AlertNote.KeyChanged("SHA256:new"), e.notes.single())
        assertTrue(eval(e.state, DialOutcome.KeyChanged("SHA256:new")).notes.isEmpty())
        assertEquals(1, eval(e.state, DialOutcome.KeyChanged("SHA256:other")).notes.size)
        // Once the pinned key answers again, a later change alerts afresh.
        val back = eval(e.state, answered())
        assertNull(back.state.keyAlerted)
    }

    @Test
    fun `a key type with no pin stops quietly`() {
        val e = eval(AlertState(), DialOutcome.NotPinned)
        assertTrue(e.notes.isEmpty())
        assertTrue(e.newMacs.isEmpty())
    }

    @Test
    fun `a refused sign-in alerts once`() {
        val e = eval(AlertState(), DialOutcome.AuthRejected)
        assertEquals(AlertNote.SignInRefused, e.notes.single())
        assertTrue(eval(e.state, DialOutcome.AuthRejected).notes.isEmpty())
    }

    @Test
    fun `flash alerts on crossing the threshold and re-arms below it`() {
        val over = eval(AlertState(seeded = true), answered(92))
        assertEquals(AlertNote.FlashFull(92, 2100), over.notes.single())
        assertTrue(eval(over.state, answered(93)).notes.isEmpty())
        val under = eval(over.state, answered(80))
        assertFalse(under.state.flashAlerted)
        assertEquals(setOf(AlertKind.Flash), under.clears)
        assertEquals(1, eval(under.state, answered(91)).notes.size)
    }

    @Test
    fun `the flash threshold is the user's`() {
        val at95 = all.copy(flashPct = 95)
        assertTrue(eval(AlertState(seeded = true), answered(92), settings = at95).notes.isEmpty())
    }

    @Test
    fun `firmware is due once a day, only with owut, only with its alert on`() {
        val snap = RouterSnapshot(now, true, owut = true)
        assertTrue(Alerts.firmwareDue(all, AlertState(), snap, now))
        assertFalse(Alerts.firmwareDue(all, AlertState(firmwareCheckedMs = now - 1000), snap, now))
        assertTrue(Alerts.firmwareDue(all, AlertState(firmwareCheckedMs = now - Alerts.DAY_MS), snap, now))
        assertFalse(Alerts.firmwareDue(all, AlertState(), snap.copy(owut = false), now))
        assertFalse(Alerts.firmwareDue(all, AlertState(), snap.copy(owut = null), now))
        assertFalse(Alerts.firmwareDue(all.with(AlertKind.Firmware, false), AlertState(), snap, now))
    }

    private val upgrade = Parsers.upgradeCheck(
        """
        Version-from    25.12.5 r33051-f5dae5ece4 (kernel 6.12.94)
        Version-to      26.03.1 r34112-abcdef0123 (kernel 6.12.99)
        It is safe to proceed with an upgrade
        """.trimIndent()
    )

    @Test
    fun `a newer release alerts once per version`() {
        val e = eval(AlertState(seeded = true), answered(), firmware = upgrade, asked = true)
        assertEquals(AlertNote.FirmwareUpdate("25.12.5", "26.03.1", safe = true), e.notes.single())
        assertEquals(now, e.state.firmwareCheckedMs)
        assertTrue(eval(e.state, answered(), firmware = upgrade, asked = true).notes.isEmpty())
    }

    @Test
    fun `a same-version rebuild is not a firmware alert`() {
        val rebuild = Parsers.upgradeCheck(
            "Version-from    25.12.5 r1\nVersion-to      25.12.5 r1\n29 packages are out-of-date\nIt is safe to proceed with an upgrade"
        )
        assertNull(Alerts.firmwareNews(rebuild))
        val e = eval(AlertState(seeded = true), answered(), firmware = rebuild, asked = true)
        assertTrue(e.notes.isEmpty())
        assertEquals("asked today, so not again for a day", now, e.state.firmwareCheckedMs)
    }

    @Test
    fun `an owut that said nothing readable alerts nothing`() {
        assertNull(Alerts.firmwareNews(Parsers.upgradeCheck("owut: command failed")))
    }
}

/** A router checked only because a home-screen widget (#22) shows it: every alert off. */
class WidgetOnlyCheckTest {
    private val now = 1_764_950_000_000L
    private val none = AlertSettings()
    private val snap = RouterSnapshot(now, true, flashPct = 99, owut = true)
    private val answered = DialOutcome.Answered(PollRead(snap, listOf(SeenClient("ec:da:3b:41:9f:20", "esp", "192.168.2.7", "home · 2.4G"))))

    @Test
    fun `no outcome posts a notification when nothing is switched on, and each is recorded`() {
        val cases = listOf(
            CheckPlan.Dial(true) to answered to CheckOutcome.Answered,
            CheckPlan.Dial(true) to DialOutcome.Silent("timeout") to CheckOutcome.Silent,
            CheckPlan.Dial(false) to DialOutcome.Silent("no route") to CheckOutcome.Away,
            CheckPlan.Dial(true) to DialOutcome.KeyChanged("SHA256:x") to CheckOutcome.KeyChanged,
            CheckPlan.Dial(false) to DialOutcome.KeyChanged("SHA256:stranger") to CheckOutcome.KeyElsewhere,
            CheckPlan.Dial(true) to DialOutcome.NotPinned to CheckOutcome.NotPinned,
            CheckPlan.Dial(true) to DialOutcome.AuthRejected to CheckOutcome.AuthRejected,
            CheckPlan.Dial(true) to DialOutcome.NoCredential to CheckOutcome.NoCredential,
            CheckPlan.Skip to null to CheckOutcome.Skipped,
        )
        for ((po, expected) in cases) {
            val (plan, outcome) = po
            // Seeded, flash over any threshold, firmware asked: still nothing, since nothing is on.
            val e = Alerts.evaluate(none, AlertState(seeded = true), plan, outcome, emptySet(), now,
                firmware = UpgradeCheck(mapOf("Version-from" to "25.12.5 r1", "Version-to" to "26.03.1 r2"), safe = true),
                firmwareAsked = outcome is DialOutcome.Answered)
            assertTrue("$expected posted ${e.notes}", e.notes.isEmpty())
            assertFalse(e.state.downAlerted)
            assertEquals(expected, e.state.lastOutcome)
        }
    }

    @Test
    fun `the outcome survives the state's round trip`() {
        val st = AlertState(lastOutcome = CheckOutcome.KeyChanged)
        assertEquals(CheckOutcome.KeyChanged, AlertState.fromJson(st.toJson()).lastOutcome)
        assertNull(AlertState.fromJson("{\"lastOutcome\":\"nonsense\"}").lastOutcome)
    }

    @Test
    fun `a rate carries the window it was averaged over`() {
        val prev = RouterSnapshot(now - 42_000, true, rxBytes = 100_000, txBytes = 50_000)
        val s = Alerts.snapshot(pollOutput(now), now, prev).snapshot
        assertEquals(42L, s.rateWindowS)
        assertEquals(s, RouterSnapshot.fromJson(s.toJson()))
        assertNull(Alerts.snapshot(pollOutput(now), now, null).snapshot.rateWindowS)
    }
}

class AlertLinksTest {

    @Test
    fun `a well-formed link parses, MAC lowercased`() {
        assertEquals(
            AlertLink("4f1c-identity", LinkTarget.Block, "ec:da:3b:41:9f:20"),
            AlertLinks.parse("4f1c-identity", "block", "EC:DA:3B:41:9F:20"),
        )
        assertEquals(AlertLink("192.168.2.1:22", LinkTarget.Router), AlertLinks.parse("192.168.2.1:22", "router", null))
    }

    /** The MAC reaches a shell through the block review's command, so anything but a MAC drops the link. */
    @Test
    fun `a MAC carrying anything else is refused`() {
        listOf(
            "ec:da:3b:41:9f:20; reboot",
            "ec:da:3b:41:9f:20' && reboot #",
            "\$(reboot)",
            "ec:da:3b:41:9f:20\n",
            "ec-da-3b-41-9f-20",
            "ec:da:3b:41:9f",
            "",
        ).forEach { assertNull(it, AlertLinks.parse("r", "block", it)) }
    }

    @Test
    fun `block needs a MAC, targets must be known, routers must be plain`() {
        assertNull(AlertLinks.parse("r", "block", null))
        assertNull(AlertLinks.parse("r", "wipe", null))
        assertNull(AlertLinks.parse(null, "router", null))
        assertNull(AlertLinks.parse("", "router", null))
        assertNull(AlertLinks.parse("a\u0000b", "router", null))
        assertNull(AlertLinks.parse("x".repeat(201), "router", null))
        assertNotNull(AlertLinks.parse("r", "clients", null))
    }
}

class AlertPollCommandTest {

    /** The check only reads: no uci writes, no service actions, no files written. */
    @Test
    fun `the poll is read-only`() {
        val c = Commands.ALERT_POLL
        listOf("uci set", "uci add", "uci delete", "uci commit", "/etc/init.d", "reload", "restart", "rm ", "reboot", "> /", ">/etc", ">/tmp")
            .forEach { assertFalse("poll contains '$it'", it in c) }
        listOf("info", "overlay", "leases", "neigh", "wifi", "assoc", "wan", "tool").forEach {
            assertTrue(c.contains("echo $S $it;"))
        }
        assertTrue(RouterSessionFits.fits(c))
        assertTrue("wireless status goes through the secret blanker", c.contains("status 2>/dev/null || echo '{}'; } | ${Commands.BLANK_WIFI_SECRETS}"))
    }

    /** The exact sed, as checked by hand against ubus output with a quote and a comma in the passphrase. */
    @Test
    fun `the Wi-Fi secret blanker is the expected sed`() {
        assertEquals(
            """sed -E 's/^([[:space:]]*"(key[0-9]?|[a-z_]*password|[a-z_]*passwd|[a-z0-9_]*pwd|[a-z_]*secret|[a-z_]*psk[a-z_]*)":[[:space:]]*)".*"(,?)[[:space:]]*${'$'}/\1""\3/'""",
            Commands.BLANK_WIFI_SECRETS,
        )
    }

    /** Runs the blanker through this machine's sed (busybox's takes the same -E script) when there is one. */
    @Test
    fun `passphrases never leave the router, and the JSON still parses`() {
        val sed = java.io.File("/bin/sed").takeIf { it.canExecute() } ?: java.io.File("/usr/bin/sed")
        org.junit.Assume.assumeTrue(sed.canExecute())
        val ubus = "{\n\t\"radio0\": {\n\t\t\"up\": true,\n\t\t\"config\": {\n\t\t\t\"band\": \"2g\"\n\t\t},\n" +
            "\t\t\"interfaces\": [\n\t\t\t{\n\t\t\t\t\"section\": \"default_radio0\",\n\t\t\t\t\"ifname\": \"phy0-ap0\",\n" +
            "\t\t\t\t\"config\": {\n\t\t\t\t\t\"mode\": \"ap\",\n\t\t\t\t\t\"ssid\": \"home\",\n" +
            "\t\t\t\t\t\"key\": \"pa\\\"ss,w0rd\",\n\t\t\t\t\t\"sae_password\": \"s3cret\",\n" +
            "\t\t\t\t\t\"priv_key_pwd\": \"tlsPass1\",\n\t\t\t\t\t\"priv_key2_pwd\": \"tlsPass2\",\n" +
            "\t\t\t\t\t\"auth_passwd\": \"radPass3\"\n\t\t\t\t}\n\t\t\t}\n\t\t]\n\t}\n}\n"
        val p = ProcessBuilder("sh", "-c", Commands.BLANK_WIFI_SECRETS).start()
        p.outputStream.use { it.write(ubus.toByteArray()) }
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        assertFalse(out.contains("w0rd"))
        assertFalse(out.contains("s3cret"))
        // WPA-Enterprise client (sta) private-key passphrases.
        assertFalse(out.contains("tlsPass"))
        assertFalse(out.contains("radPass3"))
        val iface = Parsers.wirelessStatus(out).single()
        assertEquals("home", iface.ssid)
        assertEquals("phy0-ap0", iface.ifname)
    }
}

/** Kept apart so the test reads as what it checks: the poll goes as one exec request. */
private object RouterSessionFits {
    fun fits(c: String) = com.vivekkaushik.wrtpulse.net.RouterSession.fitsExec(c)
}
