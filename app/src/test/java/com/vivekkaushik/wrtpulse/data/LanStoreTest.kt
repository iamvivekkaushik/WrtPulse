package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.DHCP_UCI
import com.vivekkaushik.wrtpulse.ops.IpMath
import com.vivekkaushik.wrtpulse.ops.LAN_STATUS
import com.vivekkaushik.wrtpulse.ops.NETDEV_LINES
import com.vivekkaushik.wrtpulse.ops.NETWORK_UCI
import com.vivekkaushik.wrtpulse.ops.SWCONFIG_OUT
import com.vivekkaushik.wrtpulse.ops.SwPort
import kotlinx.coroutines.runBlocking
import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Three leases and a device that never took one but is in the neighbour table. */
private val LEASES = """
    1789412345 aa:5c:1e:88:04:2b 192.168.1.34 pixel-8 01:aa:5c:1e:88:04:2b
    1789400000 3c:22:fb:90:11:5e 192.168.1.21 macbook-pro *
    1789390000 24:6f:28:ae:52:c0 192.168.1.87 * *
""".trimIndent()

/**
 * `ip neigh show` is the whole table, not the LAN's share of it: link-local v6 entries, and
 * neighbours on other interfaces — including, on a router repeating an upstream inside the
 * same /24, the upstream's own gateway.
 */
private val NEIGH = """
    192.168.1.34 dev br-lan.1 lladdr aa:5c:1e:88:04:2b ref 1 used 0/0/0 probes 4 REACHABLE
    192.168.1.10 dev br-lan.1 lladdr 00:11:32:6f:b2:44 ref 1 used 0/0/0 probes 1 REACHABLE
    192.168.1.55 dev br-lan.10 lladdr 9c:8e:cd:11:22:33 ref 1 used 0/0/0 probes 1 STALE
    192.168.1.1 dev phy0-sta0 lladdr 14:a7:2b:ea:57:1c ref 1 used 0/0/0 probes 1 REACHABLE
    fe80::3098:37ff:fee5:fcaf dev br-lan.1 lladdr 32:98:37:e5:fc:af ref 1 used 0/0/0 probes 1 STALE
""".trimIndent()

/** A router that answers every command with success and remembers what it was asked to run. */
private class RecordingSession(client: SshClient) :
    RouterSession(SshTarget("192.168.0.1"), client, { error("unused") }) {
    val execs = mutableListOf<String>()
    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        execs += command
        return ExecResult("", "", 0)
    }
}

class LanStoreTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    private fun store(): LanStore =
        LanStore(RouterSession(SshTarget("192.168.1.1"), unusedClient, { error("unused") })).apply {
            ingest(
                mapOf(
                    "net" to NETWORK_UCI,
                    "dhcp" to DHCP_UCI,
                    "live" to LAN_STATUS,
                    "leases" to LEASES,
                    "neigh" to NEIGH,
                    "links" to NETDEV_LINES,
                    "dnsmasq" to "running",
                )
            )
        }

    // ---- reading ----

    @Test
    fun `one round trip fills the whole screen`() {
        val s = store()
        assertEquals("192.168.1.1", s.routerIp)
        assertEquals(24, s.prefix)
        assertEquals(listOf("9.9.9.9", "1.1.1.1"), s.dns)
        assertEquals(100, s.poolStart)
        assertEquals(150, s.poolLimit)
        assertEquals("12h", s.leaseTime)
        assertTrue(s.dhcpOn)
        assertTrue(s.dnsmasqRunning)
        assertEquals(2, s.reservations.size)
        assertEquals(3, s.leases.size)
        assertEquals(2, s.vlans.size)
        assertEquals("br-lan", s.lanBridge)
        assertEquals(1, s.lanVlan)
    }

    @Test
    fun `the pool is the range dnsmasq will actually hand out`() {
        val range = store().poolRange!!
        assertEquals("192.168.1.100", com.vivekkaushik.wrtpulse.ops.IpMath.format(range.first))
        assertEquals("192.168.1.249", com.vivekkaushik.wrtpulse.ops.IpMath.format(range.last))
    }

    /** A lease and a neighbour entry for the same MAC are one device, not two rows. */
    @Test
    fun `active clients merge leases with the neighbour table`() {
        val clients = store().activeClients()
        assertEquals(
            listOf("192.168.1.10", "192.168.1.21", "192.168.1.34", "192.168.1.87"),
            clients.map { it.ip },
        )
        assertEquals(1, clients.count { it.mac == "aa:5c:1e:88:04:2b" })
    }

    /** Nothing DHCP handed out is a v6 link-local address, so none belong in this list. */
    @Test
    fun `link-local v6 neighbours are not lan clients`() {
        assertTrue(store().activeClients().none { it.ip.startsWith("fe80") })
    }

    /**
     * This router repeats an upstream that is inside its own /24, so the upstream gateway
     * sits in the neighbour table on the station interface. It is not on this LAN, and it
     * turned up as a client offering a Reserve IP button that would have written a
     * reservation for somebody else's router.
     */
    @Test
    fun `a neighbour on another interface is not a lan client`() {
        val clients = store().activeClients()
        assertTrue(clients.none { it.mac == "14:a7:2b:ea:57:1c" })
        assertEquals("br-lan.1", store().lanDevice)
    }

    @Test
    fun `a client with a reservation is marked as one`() {
        val nas = store().activeClients().single { it.mac == "00:11:32:6f:b2:44" }
        assertTrue(nas.reserved)
        assertEquals("192.168.1.10", nas.reservedIp)
        assertFalse(store().activeClients().single { it.ip == "192.168.1.34" }.reserved)
    }

    /** A staged reservation has to show on the client row, or a second tap stages a duplicate. */
    @Test
    fun `a staged reservation marks its client as reserved`() {
        val s = store()
        assertFalse(s.activeClients().single { it.ip == "192.168.1.34" }.reserved)
        s.addReservation("pixel", "aa:5c:1e:88:04:2b", "192.168.1.34")
        assertTrue(s.activeClients().single { it.mac == "aa:5c:1e:88:04:2b" }.reserved)
    }

    /** And a reservation staged for deletion stops claiming its device. */
    @Test
    fun `a reservation staged for deletion stops marking its client`() {
        val s = store()
        assertTrue(s.activeClients().single { it.mac == "00:11:32:6f:b2:44" }.reserved)
        s.stageDelete("dhcp.cfg0a91b2")
        assertFalse(s.activeClients().single { it.mac == "00:11:32:6f:b2:44" }.reserved)
    }

    @Test
    fun `clients are counted per vlan netdev`() {
        assertEquals(2, store().clientsOn("br-lan.1"))
        assertEquals(1, store().clientsOn("br-lan.10"))
    }

    /** The v6 entry on br-lan.1 must not double-count the device that owns it. */
    @Test
    fun `vlan client counts ignore v6 neighbours`() {
        assertEquals(3, store().neighbours.count { it.dev == "br-lan.1" })
        assertEquals(2, store().clientsOn("br-lan.1"))
    }

    // ---- the subnet ----

    @Test
    fun `moving the router address is one op in the network package`() {
        val s = store()
        s.stageRouterIp("192.168.2.1")
        assertTrue(s.movesAddress)
        assertEquals(listOf("set network.lan.ipaddr='192.168.2.1'"), s.ops())
        assertEquals(listOf("network"), s.packages())
    }

    @Test
    fun `staging the saved value back is not a change`() {
        val s = store()
        s.stageRouterIp("192.168.2.1")
        s.stageRouterIp("192.168.1.1")
        assertEquals(0, s.pendingCount)
        assertFalse(s.movesAddress)
    }

    /** The one change that ends the session it is issued from has to say so. */
    @Test
    fun `a subnet move warns that the connection ends`() {
        val s = store()
        s.stageRouterIp("192.168.2.1")
        val notes = s.notesEn()
        assertTrue(notes.any { it.contains("This connection ends") })
        assertTrue(notes.any { it.contains("192.168.2.1") })
        // The pin follows the entry across the move, so there is no fingerprint to re-accept
        // and a changed-key warning at the new address means what it says.
        assertTrue(notes.any { it.contains("not a first contact") })
        assertTrue(notes.any { it.contains("changed-key warning") })
    }

    @Test
    fun `an address that is not one is refused`() {
        val s = store()
        s.stageRouterIp("192.168.1.300")
        assertTrue(s.problemsEn().any { it.contains("not an IPv4 address") })
    }

    @Test
    fun `a mask with a hole in it is refused`() {
        val s = store()
        s.stageNetmask("255.0.255.0")
        assertTrue(s.problemsEn().any { it.contains("not a usable netmask") })
    }

    /** A /31 has two addresses and both are reserved; no client could ever join it. */
    @Test
    fun `a subnet too small to hold a client is refused`() {
        val s = store()
        s.stageNetmask("255.255.255.254")
        assertTrue(s.problemsEn().any { it.contains("no addresses for clients") })
    }

    @Test
    fun `the router cannot hold the network or broadcast address`() {
        val network = store().apply { stageRouterIp("192.168.1.0") }
        assertTrue(network.problemsEn().any { it.contains("network address") })
        val broadcast = store().apply { stageRouterIp("192.168.1.255") }
        assertTrue(broadcast.problemsEn().any { it.contains("broadcast address") })
    }

    @Test
    fun `a dns entry that is not an address is refused`() {
        val s = store()
        s.stageDns(s.dns + "not-an-ip")
        assertTrue(s.problemsEn().any { it.contains("DNS not-an-ip") })
    }

    /** uci replaces a whole list, so the ops delete it and build it back. */
    @Test
    fun `changing dns rewrites the list`() {
        val s = store()
        s.stageDns(listOf("1.1.1.1"))
        assertEquals(
            listOf("delete network.lan.dns", "add_list network.lan.dns='1.1.1.1'"),
            s.ops(),
        )
        assertTrue(s.notesEn().any { it.contains("Clients still ask the router") })
    }

    // ---- the DHCP server ----

    @Test
    fun `turning the server off sets ignore and says what clients lose`() {
        val s = store()
        s.toggleDhcp()
        assertFalse(s.dhcpOn)
        assertEquals(listOf("set dhcp.lan.ignore='1'"), s.ops())
        assertEquals(listOf("dhcp"), s.packages())
        assertTrue(s.notesEn().any { it.contains("until the lease expires") })
    }

    @Test
    fun `a pool running past the end of the subnet is refused`() {
        val s = store()
        s.stagePoolStart("200")
        assertTrue(s.problemsEn().any { it.contains("runs past") })
    }

    @Test
    fun `a pool covering the router's own address is refused`() {
        val s = store()
        s.stagePoolStart("1")
        assertTrue(s.problemsEn().any { it.contains("router's own address") })
    }

    @Test
    fun `an empty pool is refused`() {
        val s = store()
        s.stagePoolLimit("0")
        assertTrue(s.problemsEn().any { it.contains("would serve nobody") })
    }

    @Test
    fun `a lease time dnsmasq cannot read is refused`() {
        val s = store()
        s.stageLeaseTime("a while")
        assertTrue(s.problemsEn().any { it.contains("not a lease time") })
    }

    /** Shrinking the pool leaves current leases outside it, which changes addresses later. */
    @Test
    fun `shrinking the pool warns about the leases it no longer covers`() {
        val s = store()
        s.stagePoolStart("100")
        s.stagePoolLimit("20")
        assertTrue(s.notesEn().any { it.contains("outside the new pool") })
    }

    @Test
    fun `removing a dhcp option rewrites the option list`() {
        val s = store()
        s.stageDhcpOptions(s.dhcpOptions - "42,192.168.1.10")
        assertEquals(
            listOf(
                "delete dhcp.lan.dhcp_option",
                "add_list dhcp.lan.dhcp_option='6,9.9.9.9,1.1.1.1'",
            ),
            s.ops(),
        )
    }

    // ---- static leases ----

    @Test
    fun `a new reservation is a named host section`() {
        val s = store()
        s.addReservation("nas-backup", "00:11:32:6f:xx", "192.168.1.60")
        s.updateDraft(s.resvDrafts.single().id, "nas-backup", "00:11:32:6f:b2:45", "192.168.1.60")
        assertEquals(
            listOf(
                "set dhcp.nas_backup=host",
                "set dhcp.nas_backup.name='nas-backup'",
                "set dhcp.nas_backup.mac='00:11:32:6f:b2:45'",
                "set dhcp.nas_backup.ip='192.168.1.60'",
            ),
            s.ops(),
        )
        assertEquals(listOf("dhcp"), s.packages())
    }

    /** A name that already exists as a section gets the `_2` suffix rather than overwriting. */
    @Test
    fun `a section name collision is uniquified`() {
        val s = store()
        s.addReservation("printer", "84:2a:fd:1c:99:31", "192.168.1.62")
        assertTrue(s.ops().contains("set dhcp.printer_2=host"))
    }

    @Test
    fun `a nameless reservation is named after its mac`() {
        val s = store()
        s.addReservation("", "84:2a:fd:1c:99:31", "192.168.1.62")
        assertTrue(s.ops().any { it.startsWith("set dhcp.host_") && it.endsWith("=host") })
    }

    @Test
    fun `a reservation needs a real mac`() {
        val s = store()
        s.addReservation("nas", "00:11:32", "192.168.1.60")
        assertTrue(s.problemsEn().any { it.contains("aa:bb:cc:dd:ee:ff") })
    }

    @Test
    fun `a reservation outside the subnet is refused`() {
        val s = store()
        s.addReservation("nas", "00:11:32:6f:b2:45", "10.0.0.5")
        assertTrue(s.problemsEn().any { it.contains("outside 192.168.1.0/24") })
    }

    @Test
    fun `a reservation on the router's own address is refused`() {
        val s = store()
        s.addReservation("nas", "00:11:32:6f:b2:45", "192.168.1.1")
        assertTrue(s.problemsEn().any { it.contains("router's own address") })
    }

    @Test
    fun `two reservations for one address are refused`() {
        val s = store()
        s.addReservation("nas", "00:11:32:6f:b2:45", "192.168.1.61")
        assertTrue(s.problemsEn().any { it.contains("both reserve 192.168.1.61") })
    }

    @Test
    fun `one mac reserved twice is refused`() {
        val s = store()
        s.addReservation("nas-again", "84:2a:fd:1c:99:30", "192.168.1.62")
        assertTrue(s.problemsEn().any { it.contains("are both 84:2a:fd:1c:99:30") })
    }

    /**
     * A subnet move invalidates every reservation on the old one. Applying both halves would
     * leave dnsmasq refusing to start, so it is stopped here instead.
     */
    @Test
    fun `moving the subnet flags the reservations left behind`() {
        val s = store()
        s.stageRouterIp("192.168.2.1")
        val problems = s.problemsEn()
        assertTrue(problems.any { it.contains("synology-nas") && it.contains("outside 192.168.2.0/24") })
        assertTrue(problems.any { it.contains("printer-hp") })
    }

    @Test
    fun `editing a reservation stages the options that changed`() {
        val s = store()
        s.editReservation("printer", "printer-hp", "84:2a:fd:1c:99:30", "192.168.1.62")
        assertEquals(listOf("set dhcp.printer.ip='192.168.1.62'"), s.ops())
    }

    @Test
    fun `deleting a reservation says what the device loses`() {
        val s = store()
        s.stageDelete("dhcp.printer")
        assertEquals(listOf("delete dhcp.printer"), s.ops())
        assertTrue(s.notesEn().any { it.contains("printer-hp") && it.contains("192.168.1.61") })
    }

    /** An edit to a section that is about to be deleted is noise; the delete supersedes it. */
    @Test
    fun `an option staged on a deleted section never reaches the batch`() {
        val s = store()
        s.editReservation("printer", "printer-hp", "84:2a:fd:1c:99:30", "192.168.1.62")
        s.stageDelete("dhcp.printer")
        assertEquals(listOf("delete dhcp.printer"), s.ops())
    }

    @Test
    fun `a deleted reservation stops blocking its own address`() {
        val s = store()
        s.stageDelete("dhcp.printer")
        s.addReservation("new-printer", "84:2a:fd:1c:99:31", "192.168.1.61")
        assertTrue(s.problemsEn().none { it.contains("both reserve") })
    }

    /**
     * "Reserve IP" on a client row means "pin the address you already have". The lease that
     * device holds is not a clash with itself — counting it as one refused the commonest
     * action on the screen.
     */
    @Test
    fun `a device's own lease is not a clash when reserving it`() {
        val s = store()
        val leased = IpMath.parse("192.168.1.34")!!
        assertTrue(leased in s.takenAddresses())
        assertFalse(leased in s.takenAddresses(exceptMac = "aa:5c:1e:88:04:2b"))
        // Somebody else's lease still is.
        assertTrue(leased in s.takenAddresses(exceptMac = "3c:22:fb:90:11:5e"))
    }

    /** Editing a reservation must not report its own address as taken either. */
    @Test
    fun `a reservation's own address is not a clash when editing it`() {
        val s = store()
        val own = IpMath.parse("192.168.1.61")!!
        assertTrue(own in s.takenAddresses())
        assertFalse(own in s.takenAddresses(exceptSection = "printer"))
    }

    @Test
    fun `the suggested address is the first free one under the pool`() {
        assertEquals("192.168.1.2", store().suggestedIp())
    }

    @Test
    fun `the sheet says where an address sits`() {
        val s = store()
        assertEquals("in the static range below the pool", s.addressPlacement("192.168.1.60")?.label?.en())
        assertEquals("inside the DHCP pool", s.addressPlacement("192.168.1.120")?.label?.en())
        assertEquals("in the static range above the pool", s.addressPlacement("192.168.1.250")?.label?.en())
        assertEquals("the router's own address", s.addressPlacement("192.168.1.1")?.label?.en())
        assertEquals("outside the LAN subnet", s.addressPlacement("10.0.0.5")?.label?.en())
        assertNull(s.addressPlacement("not-an-ip"))
    }

    /** dnsmasq honours it, but it is also an address it could offer someone else first. */
    @Test
    fun `a reservation inside the pool is allowed with a warning`() {
        val s = store()
        s.addReservation("nas", "00:11:32:6f:b2:45", "192.168.1.120")
        assertTrue(s.problemsEn().isEmpty())
        assertTrue(s.notesEn().any { it.contains("inside the DHCP pool") })
    }

    // ---- VLANs ----

    @Test
    fun `a port chip cycles off to untagged to tagged and back`() {
        val s = store()
        val vlan10 = s.vlanRows().single { it.vlan == 10 }
        assertEquals(PortState.Off, s.stateOf(vlan10, "lan1"))
        s.cyclePort(vlan10, "lan1")
        assertEquals(PortState.Untagged, s.stateOf(s.vlanRows().single { it.vlan == 10 }, "lan1"))
        s.cyclePort(s.vlanRows().single { it.vlan == 10 }, "lan1")
        assertEquals(PortState.Tagged, s.stateOf(s.vlanRows().single { it.vlan == 10 }, "lan1"))
        s.cyclePort(s.vlanRows().single { it.vlan == 10 }, "lan1")
        assertEquals(PortState.Off, s.stateOf(s.vlanRows().single { it.vlan == 10 }, "lan1"))
        // Back where it started, so nothing is left staged.
        assertEquals(0, s.pendingCount)
    }

    /** An untagged port with no PVID would receive frames that belong to no VLAN. */
    @Test
    fun `an untagged port is written with the pvid marker`() {
        val s = store()
        s.setPort(s.vlanRows().single { it.vlan == 10 }, "lan1", PortState.Untagged)
        assertTrue(s.ops().contains("add_list network.@bridge-vlan[1].ports='lan1:u*'"))
        assertTrue(s.ops().contains("delete network.@bridge-vlan[1].ports"))
    }

    @Test
    fun `the vlan carrying the lan interface cannot be deleted from its row`() {
        val s = store()
        assertNotNull(s.vlanDeleteBlock(s.vlanRows().single { it.vlan == 1 }))
        assertNull(s.vlanDeleteBlock(s.vlanRows().single { it.vlan == 10 }))
    }

    @Test
    fun `deleting the lan's own vlan is refused even if it is staged`() {
        val s = store()
        s.stageDelete("network.@bridge-vlan[0]")
        assertTrue(s.problemsEn().any { it.contains("removes br-lan.1") })
    }

    @Test
    fun `emptying the lan vlan of ports is refused`() {
        val s = store()
        val vlan1 = s.vlanRows().single { it.vlan == 1 }
        vlan1.ports.forEach { s.setPort(s.vlanRows().single { row -> row.vlan == 1 }, it.name, PortState.Off) }
        assertTrue(s.problemsEn().any { it.contains("With no ports it stops existing") })
    }

    @Test
    fun `another vlan can be deleted, and it lands in the network package`() {
        val s = store()
        s.stageDelete("network.@bridge-vlan[1]")
        assertEquals(listOf("delete network.@bridge-vlan[1]"), s.ops())
        assertTrue(s.problemsEn().isEmpty())
    }

    @Test
    fun `a new vlan takes the lowest free id and is written to the lan bridge`() {
        val s = store()
        assertEquals(2, s.freeVlanId())
        s.addVlan(2)
        assertEquals(
            listOf(
                "set network.vlan2=bridge-vlan",
                "set network.vlan2.device='br-lan'",
                "set network.vlan2.vlan='2'",
            ),
            s.ops(),
        )
    }

    @Test
    fun `a duplicate vlan id on the same bridge is refused`() {
        val s = store()
        s.addVlan(10)
        assertTrue(s.problemsEn().any { it.contains("already has a VLAN 10") })
    }

    @Test
    fun `a vlan id outside the standard range is refused`() {
        val s = store()
        s.addVlan(5000)
        assertTrue(s.problemsEn().any { it.contains("1-4094") })
    }

    @Test
    fun `port changes warn about the wired sockets only`() {
        val s = store()
        s.setPort(s.vlanRows().single { it.vlan == 10 }, "lan1", PortState.Tagged)
        assertTrue(s.notesEn().any { it.contains("wired sockets only") })
    }

    // ---- the batch as a whole ----

    @Test
    fun `both config files commit together, network first`() {
        val s = store()
        s.stagePoolLimit("120")
        s.stageDns(listOf("1.1.1.1"))
        assertEquals(listOf("network", "dhcp"), s.packages())
        assertEquals(
            "$ uci commit network && uci commit dhcp && " +
                "/etc/init.d/network reload && /etc/init.d/dnsmasq restart",
            s.commitLine(),
        )
    }

    @Test
    fun `the commit line says outright when the connection ends`() {
        val s = store()
        s.stageRouterIp("192.168.2.1")
        assertTrue(s.commitLine().contains("this connection ends here"))
    }

    @Test
    fun `the diff shows the old value leaving and the new one arriving`() {
        val s = store()
        s.stagePoolStart("50")
        assertEquals(
            listOf("- dhcp.lan.start='100'" to false, "+ dhcp.lan.start='50'" to true),
            s.diffLines(),
        )
    }

    /** An emptied option is removed, not set to the empty string netifd would then read. */
    @Test
    fun `clearing an option deletes it`() {
        val s = store()
        s.stage("network.lan.ip6assign", "60", "")
        assertEquals(listOf("delete network.lan.ip6assign"), s.ops())
    }

    @Test
    fun `everything staged counts once and revert clears all of it`() {
        val s = store()
        s.stageRouterIp("192.168.1.2")
        s.stageDns(listOf("1.1.1.1"))
        s.stageDelete("dhcp.printer")
        s.addReservation("nas", "00:11:32:6f:b2:45", "192.168.1.60")
        s.addVlan(2)
        assertEquals(5, s.pendingCount)
        s.revert()
        assertEquals(0, s.pendingCount)
        assertEquals(emptyList<String>(), s.ops())
    }

    @Test
    fun `lease countdowns read as time left`() {
        assertEquals("11 h left", LanStore.leaseLeft(nowS = 0, expiry = 11 * 3600 + 60).en())
        assertEquals("45 m left", LanStore.leaseLeft(nowS = 0, expiry = 45 * 60).en())
        assertEquals("2 d left", LanStore.leaseLeft(nowS = 0, expiry = 2 * 86400 + 5).en())
        assertEquals("expired", LanStore.leaseLeft(nowS = 100, expiry = 50).en())
        assertEquals("no lease", LanStore.leaseLeft(nowS = 100, expiry = 0).en())
    }

    @Test
    fun `a mac is validated in the shape uci writes`() {
        assertTrue(LanStore.validMac("aa:5c:1e:88:04:2b"))
        assertTrue(LanStore.validMac("AA:5C:1E:88:04:2B"))
        assertFalse(LanStore.validMac("aa:5c:1e:88:04"))
        assertFalse(LanStore.validMac("aa-5c-1e-88-04-2b"))
        assertFalse(LanStore.validMac(""))
    }

    /**
     * A config that keeps its address as `ipaddr '192.168.1.1/24'` has no netmask option, so
     * writing address and mask as two ops would drop the prefix. Both collapse into one.
     */
    @Test
    fun `a CIDR config is written back as CIDR`() {
        val s = cidrStore()
        assertTrue(s.cidrStyle)
        assertEquals("192.168.1.1", s.routerIp)
        assertEquals(24, s.prefix)
        assertEquals("255.255.255.0", s.netmask)
        assertTrue(s.problemsEn().isEmpty())

        s.stageRouterIp("192.168.5.1")
        assertEquals(listOf("set network.lan.ipaddr='192.168.5.1/24'"), s.ops())
        assertTrue(s.movesAddress)
    }

    @Test
    fun `a mask change on a CIDR config moves the prefix, not a netmask option`() {
        val s = cidrStore()
        s.stageNetmask("255.255.0.0")
        assertEquals(listOf("set network.lan.ipaddr='192.168.1.1/16'"), s.ops())
        assertEquals(
            listOf(
                "- network.lan.ipaddr='192.168.1.1/24'" to false,
                "+ network.lan.ipaddr='192.168.1.1/16'" to true,
            ),
            s.diffLines(),
        )
    }

    /** And a config with a real netmask option still writes both, separately. */
    @Test
    fun `a netmask config writes address and mask as two ops`() {
        val s = store()
        s.stageRouterIp("192.168.5.1")
        s.stageNetmask("255.255.0.0")
        assertEquals(
            listOf(
                "set network.lan.ipaddr='192.168.5.1'",
                "set network.lan.netmask='255.255.0.0'",
            ),
            s.ops(),
        )
    }

    private fun cidrStore(): LanStore =
        LanStore(RouterSession(SshTarget("192.168.1.1"), unusedClient, { error("unused") })).apply {
            ingest(
                mapOf(
                    "net" to com.vivekkaushik.wrtpulse.ops.NETWORK_UCI_CIDR,
                    "dhcp" to DHCP_UCI,
                    "live" to "{}",
                    "leases" to LEASES,
                    "neigh" to NEIGH,
                    "links" to NETDEV_LINES,
                    "dnsmasq" to "running",
                )
            )
        }

    // ---- swconfig VLANs, the pre-DSA switch ----

    /**
     * A board shaped like the Deco: one switch chip, one VLAN holding both sockets and the
     * CPU port tagged, and the LAN riding it through the bridge member `eth0.1` rather than
     * through `network.lan.device`.
     */
    private fun swStore(
        dhcp: String = DHCP_UCI,
        board: String = "",
        session: RouterSession = RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") }),
    ): LanStore =
        LanStore(session).apply {
            ingest(
                mapOf(
                    "board" to board,
                    "net" to """
                        network.lan=interface
                        network.lan.device='br-lan'
                        network.lan.proto='static'
                        network.lan.ipaddr='192.168.0.1/24'
                        network.br_lan=device
                        network.br_lan.name='br-lan'
                        network.br_lan.type='bridge'
                        network.br_lan.ports='eth0.1'
                        network.@switch[0]=switch
                        network.@switch[0].name='switch0'
                        network.@switch[0].reset='1'
                        network.@switch[0].enable_vlan='1'
                        network.@switch_vlan[0]=switch_vlan
                        network.@switch_vlan[0].device='switch0'
                        network.@switch_vlan[0].vlan='1'
                        network.@switch_vlan[0].ports='3 5 0t'
                    """.trimIndent(),
                    "dhcp" to dhcp,
                    "live" to "{}",
                    "leases" to "",
                    "neigh" to "",
                    "links" to "eth0 up 1 1000 02:00:00:00:00:02 phy wired\neth0.1 up 1 - 02:00:00:00:00:02 virt wired",
                    "dnsmasq" to "running",
                    "swconfig" to SWCONFIG_OUT,
                )
            )
        }

    @Test
    fun `the chip's sockets exclude the cpu port`() {
        val s = swStore()
        assertEquals(0, s.switchDev!!.cpuPort)
        assertEquals(listOf(1, 2, 3, 4, 5), s.switchSockets())
        assertTrue(s.socketUp(3))
        assertFalse(s.socketUp(5))
        assertEquals(1000, s.socketSpeed(3))
        assertFalse(s.socketsNamed())
        assertEquals("P3", s.socketLabel(3))
        assertEquals("CPU", s.cpuLabel())
    }

    /**
     * The chip reports seven ports; the case has two holes. With the board file the screen
     * shows the two, labelled as the case is, and the CPU port by the netdev it feeds — what
     * LuCI's switch page shows, and what a P1–P6 row of guesses is not.
     */
    @Test
    fun `the board file names the sockets and drops the ones with no hole`() {
        val s = swStore(board = com.vivekkaushik.wrtpulse.ops.DECO_BOARD_SWITCH)
        assertTrue(s.socketsNamed())
        assertEquals(listOf(3, 5), s.switchSockets())
        assertEquals("LAN 1", s.socketLabel(3))
        assertEquals("LAN 2", s.socketLabel(5))
        assertEquals("CPU (eth0)", s.cpuLabel())
        // A port the board does not name still has a fallback, in case a VLAN names it.
        assertEquals("P4", s.socketLabel(4))
    }

    /** Named sockets make the "which number is which hole" advice wrong, so it goes. */
    @Test
    fun `notes name the socket with a link as the case does`() {
        val s = swStore(board = com.vivekkaushik.wrtpulse.ops.DECO_BOARD_SWITCH)
        s.setSwPort(s.swVlanRows().single(), 5, PortState.Off)
        val notes = s.notesEn()
        assertTrue(notes.any { it.contains("LAN 1 has a link") })
        assertFalse(notes.any { it.contains("which number is which hole") })
        assertTrue(notes.any { it.startsWith("LAN 2 would be in no VLAN") })
    }

    /**
     * The LAN's VLAN is not named by `network.lan.device` — that is `br-lan`. It is the
     * bridge's member, `eth0.1`, and every refusal about the LAN's VLAN depends on finding it
     * there.
     */
    @Test
    fun `the lan's vlan is found through the bridge member`() {
        assertEquals(1, swStore().lanSwVlan)
    }

    @Test
    fun `a swconfig vlan reads back as ports with tagging`() {
        val row = swStore().swVlanRows().single()
        assertEquals(1, row.vlan)
        assertEquals("switch0", row.device)
        assertEquals(PortState.Untagged, swStore().swStateOf(row, 3))
        assertEquals(PortState.Untagged, swStore().swStateOf(row, 5))
        assertEquals(PortState.Tagged, swStore().swStateOf(row, 0))
        assertEquals(PortState.Off, swStore().swStateOf(row, 4))
    }

    @Test
    fun `a swconfig port chip cycles off to untagged to tagged and back`() {
        val s = swStore()
        fun row() = s.swVlanRows().single { it.vlan == 1 }
        s.cycleSwPort(row(), 4)
        assertEquals(PortState.Untagged, s.swStateOf(row(), 4))
        s.cycleSwPort(row(), 4)
        assertEquals(PortState.Tagged, s.swStateOf(row(), 4))
        s.cycleSwPort(row(), 4)
        assertEquals(PortState.Off, s.swStateOf(row(), 4))
        // `3 5 0t` and `0t 3 5` are the same map, so a full cycle leaves nothing staged.
        assertEquals(0, s.pendingCount)
    }

    /** And the diff still shows the file's own spelling on the line being replaced. */
    @Test
    fun `the diff quotes the ports option as the file has it`() {
        val s = swStore()
        s.setSwPort(s.swVlanRows().single(), 4, PortState.Tagged)
        assertEquals(
            listOf(
                "- network.@switch_vlan[0].ports='3 5 0t'" to false,
                "+ network.@switch_vlan[0].ports='0t 3 4t 5'" to true,
            ),
            s.diffLines(),
        )
    }

    @Test
    fun `moving a socket out of the lan vlan is one ports write`() {
        val s = swStore()
        s.setSwPort(s.swVlanRows().single(), 5, PortState.Off)
        assertEquals(listOf("set network.@switch_vlan[0].ports='0t 3'"), s.ops())
    }

    /**
     * The whole point of the feature: a socket in its own VLAN, ready for a WAN interface.
     * The CPU port comes tagged by default, because a VLAN without it is invisible to the
     * router — the mistake that makes this matrix dangerous.
     */
    @Test
    fun `a new vlan arrives with the cpu port tagged`() {
        val s = swStore()
        val draft = s.addSwVlan(2)
        assertEquals(listOf(0), draft.ports.map { it.port })
        assertTrue(draft.ports.single().tagged)
        s.setSwPort(s.swVlanRows().single { it.vlan == 2 }, 5, PortState.Untagged)
        val ops = s.ops()
        assertTrue(ops.contains("set network.swvlan2=switch_vlan"))
        assertTrue(ops.contains("set network.swvlan2.device='switch0'"))
        assertTrue(ops.contains("set network.swvlan2.vlan='2'"))
        assertTrue(ops.contains("set network.swvlan2.ports='0t 5'"))
    }

    /**
     * With the chip already in VLAN mode no `enable_vlan` write comes along, so the new VLAN
     * is the only thing staged. It still writes `network`: an empty package list left the
     * commit line a bare `&& echo done` — a syntax error the shell only reached after the batch
     * had staged the VLAN into uci's delta, for the next screen's `uci commit network` to take.
     */
    @Test
    fun `a new vlan on its own commits and reloads the network`() {
        val s = swStore()
        s.addSwVlan(2)
        assertEquals(listOf("network"), s.packages())
        assertEquals("$ uci commit network && /etc/init.d/network reload", s.commitLine())
        // The review sheet prints a diff line only under a package it lists.
        assertTrue(s.diffLines().all { (line, _) -> s.packages().any { line.substringAfter(' ').startsWith("$it.") } })
    }

    @Test
    fun `the apply for a new vlan on its own commits network`() = runBlocking {
        val session = RecordingSession(unusedClient)
        // The shared reservations sit on 192.168.1.x, outside this board's subnet, and would
        // refuse the apply before it built anything.
        val s = swStore(dhcp = DHCP_UCI.replace("192.168.1.", "192.168.0."), session = session)
        s.addSwVlan(2)
        assertEquals(emptyList<String>(), s.problemsEn())
        assertTrue(s.apply())
        assertEquals(
            "uci batch <<'WRTPULSE_EOF'\n" +
                "set network.swvlan2=switch_vlan\n" +
                "set network.swvlan2.device='switch0'\n" +
                "set network.swvlan2.vlan='2'\n" +
                "set network.swvlan2.ports='0t'\n" +
                "WRTPULSE_EOF\n" +
                "uci commit network && /etc/init.d/network reload >/dev/null 2>&1; echo done",
            session.execs.first(),
        )
    }

    @Test
    fun `the first free vlan id is offered`() {
        assertEquals(2, swStore().freeSwVlanId())
    }

    /** A VLAN the router cannot see is the failure this matrix is famous for. */
    @Test
    fun `a vlan without the cpu port is refused`() {
        val s = swStore()
        s.addSwVlan(2)
        s.setSwPort(s.swVlanRows().single { it.vlan == 2 }, 0, PortState.Off)
        s.setSwPort(s.swVlanRows().single { it.vlan == 2 }, 5, PortState.Untagged)
        assertTrue(s.problemsEn().any { it.contains("does not include the CPU port") })
    }

    /** With two VLANs the CPU port has to be tagged or the router cannot tell them apart. */
    @Test
    fun `an untagged cpu port across two vlans is refused`() {
        val s = swStore()
        s.addSwVlan(2)
        s.setSwPort(s.swVlanRows().single { it.vlan == 2 }, 0, PortState.Untagged)
        assertTrue(s.problemsEn().any { it.contains("has to be tagged") })
    }

    @Test
    fun `a socket untagged in two vlans is refused`() {
        val s = swStore()
        s.addSwVlan(2)
        s.setSwPort(s.swVlanRows().single { it.vlan == 2 }, 5, PortState.Untagged)
        assertTrue(s.problemsEn().any { it.contains("untagged in VLAN") })
    }

    @Test
    fun `taking the cpu port out of the lan's own vlan is refused`() {
        val s = swStore()
        s.setSwPort(s.swVlanRows().single(), 0, PortState.Off)
        assertTrue(s.problemsEn().any { it.contains("carries the LAN") })
    }

    @Test
    fun `the lan's vlan cannot be deleted from its row`() {
        val s = swStore()
        assertNotNull(s.swVlanDeleteBlock(s.swVlanRows().single()))
        s.addSwVlan(2)
        assertNull(s.swVlanDeleteBlock(s.swVlanRows().single { it.vlan == 2 }))
    }

    @Test
    fun `an empty vlan does nothing and says so`() {
        val s = swStore()
        s.addSwVlan(2)
        s.setSwPort(s.swVlanRows().single { it.vlan == 2 }, 0, PortState.Off)
        assertTrue(s.problemsEn().any { it.contains("has no ports") })
    }

    /** Port numbers are the chip's, and link state is the only way to map them to holes. */
    @Test
    fun `the notes say which socket has a link and what is left to do`() {
        val s = swStore()
        s.addSwVlan(2)
        s.setSwPort(s.swVlanRows().single { it.vlan == 1 }, 5, PortState.Off)
        s.setSwPort(s.swVlanRows().single { it.vlan == 2 }, 5, PortState.Untagged)
        val notes = s.notesEn()
        assertTrue(notes.any { it.contains("port 3") && it.contains("link") })
        // A new VLAN is a separated socket, not an uplink.
        assertTrue(notes.any { it.contains("firewall's wan zone") })
    }

    @Test
    fun `a socket left in no vlan is called out`() {
        val s = swStore()
        s.setSwPort(s.swVlanRows().single(), 5, PortState.Off)
        assertTrue(s.notesEn().any { it.contains("in no VLAN at all") && it.contains("5") })
    }

    /**
     * Only ports the change strands. The reference board has ports that were never in any
     * VLAN — port 6 on its AR8337 is up and in none — and naming those every time would bury
     * the one that actually just lost its VLAN.
     */
    @Test
    fun `ports that were never in a vlan are not reported as stranded`() {
        val s = swStore()
        s.setSwPort(s.swVlanRows().single(), 4, PortState.Tagged)
        assertTrue(s.notesEn().none { it.contains("in no VLAN at all") })
    }

    /** VLAN mode off means the whole map is inert, so turning it on is staged visibly. */
    @Test
    fun `adding a vlan turns vlan mode on when it is off`() {
        val s = LanStore(RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") }))
        s.ingest(
            mapOf(
                "net" to """
                    network.lan=interface
                    network.lan.device='eth0.1'
                    network.lan.ipaddr='192.168.0.1'
                    network.lan.netmask='255.255.255.0'
                    network.@switch[0]=switch
                    network.@switch[0].name='switch0'
                    network.@switch[0].enable_vlan='0'
                    network.@switch_vlan[0]=switch_vlan
                    network.@switch_vlan[0].device='switch0'
                    network.@switch_vlan[0].vlan='1'
                    network.@switch_vlan[0].ports='3 5 0t'
                """.trimIndent(),
                "dhcp" to DHCP_UCI,
                "live" to "{}",
                "leases" to "",
                "neigh" to "",
                "links" to "eth0 up 1 1000 02:00:00:00:00:02 phy wired",
                "dnsmasq" to "running",
                "swconfig" to SWCONFIG_OUT,
            )
        )
        assertFalse(s.vlanModeOn)
        s.addSwVlan(2)
        assertTrue(s.vlanModeOn)
        assertTrue(s.ops().contains("set network.@switch[0].enable_vlan='1'"))
    }

    /** With no CPU port reported, the guards cannot run, and the screen has to admit it. */
    @Test
    fun `a chip that hides its cpu port says the checks cannot run`() {
        val s = LanStore(RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") }))
        s.ingest(
            mapOf(
                "net" to """
                    network.lan=interface
                    network.lan.device='eth0.1'
                    network.lan.ipaddr='192.168.0.1'
                    network.lan.netmask='255.255.255.0'
                    network.@switch_vlan[0]=switch_vlan
                    network.@switch_vlan[0].device='switch0'
                    network.@switch_vlan[0].vlan='1'
                    network.@switch_vlan[0].ports='1 2 6t'
                """.trimIndent(),
                "dhcp" to DHCP_UCI,
                "live" to "{}",
                "leases" to "",
                "neigh" to "",
                "links" to "eth0 up 1 1000 02:00:00:00:00:02 phy wired",
                "dnsmasq" to "running",
                "swconfig" to """
                    # switch0
                    switch0: eth0(Generic), ports: 5, vlans: 16
                    Port 1:
                    	link: port:1 link:up speed:100baseT full-duplex
                """.trimIndent(),
            )
        )
        assertTrue(s.cpuPortUnknown)
        s.setSwPort(s.swVlanRows().single(), 2, PortState.Tagged)
        assertTrue(s.notesEn().any { it.contains("did not report which port is the CPU") })
    }

    /** A board with no bridge VLANs has none to show, and nothing pretends otherwise. */
    @Test
    fun `an swconfig board reports its vlans read-only`() {
        val s = LanStore(RouterSession(SshTarget("192.168.2.1"), unusedClient, { error("unused") }))
        s.ingest(
            mapOf(
                "net" to """
                    network.lan=interface
                    network.lan.ifname='eth0.1'
                    network.lan.proto='static'
                    network.lan.ipaddr='192.168.2.1'
                    network.lan.netmask='255.255.255.0'
                    network.@switch_vlan[0]=switch_vlan
                    network.@switch_vlan[0].device='switch0'
                    network.@switch_vlan[0].vlan='1'
                    network.@switch_vlan[0].ports='0 1 2 3 6t'
                """.trimIndent(),
                "dhcp" to "",
                "live" to "{}",
                "leases" to "",
                "neigh" to "",
                "links" to "eth0 up 1 100 02:00:00:00:00:02 phy wired",
                "dnsmasq" to "stopped",
            )
        )
        assertTrue(s.vlanRows().isEmpty())
        assertEquals(1, s.swVlans.size)
        assertFalse(s.dnsmasqRunning)
        // No dhcp section for lan at all: the pool fields fall back rather than crash.
        assertNull(s.pool)
        assertEquals(100, s.poolStart)
    }

    // ---- anonymous sections: the batch run the way uci runs it ----
    //
    // LuCI writes a static lease as `@host[i]` and a VLAN as `@bridge-vlan[i]` or
    // `@switch_vlan[i]`. The index counts the named sections of the type too, and uci resolves
    // it command by command, so every delete renumbers what follows. These run ops() through
    // FakeUci against configs read from its own `uci show`, and check what actually got deleted
    // and edited.

    @Test
    fun `deleting static leases takes exactly those, and an edit above them lands on its own lease`() {
        val (s, _, dhcp) = used()
        s.stageDelete("dhcp.@host[3]") // doorbell
        s.stageDelete("dhcp.@host[10]") // office-switch: as text it sorts ahead of @host[3]
        s.stageDelete("dhcp.@host[4]") // thermostat
        s.stageDelete("dhcp.printer") // named, but it sits ahead of all three and counts
        s.editReservation("@host[12]", "desk-pc", "D8:BB:C1:0A:44:12", "192.168.1.30") // above every delete
        assertEquals(
            listOf(
                "set dhcp.@host[12].ip='192.168.1.30'",
                "delete dhcp.@host[10]",
                "delete dhcp.@host[4]",
                "delete dhcp.@host[3]",
                "delete dhcp.printer",
            ),
            s.ops(),
        )
        dhcp.run(s.ops()).assertLeaves(
            usedDhcp,
            deleted = setOf("doorbell", "thermostat", "officeSwitch", "printer"),
            edited = mapOf("desk" to mapOf("ip" to "192.168.1.30")),
        )
    }

    /** The hazard, spelled out: in text order the third delete lands on the lease after the one meant. */
    @Test
    fun `the same leases deleted in text order would take the wrong one`() {
        val uci = FakeUci("dhcp", usedDhcp)
            .run(listOf("delete dhcp.@host[10]", "delete dhcp.@host[3]", "delete dhcp.@host[4]", "delete dhcp.printer"))
        assertEquals(setOf("officeSwitch", "doorbell", "cameraFront", "printer"), uci.deleted)
    }

    @Test
    fun `deleting vlans takes exactly those, and a port change above them lands on its own vlan`() {
        val (s, network, _) = used()
        s.stageDelete("network.@bridge-vlan[1]") // VLAN 10
        s.stageDelete("network.@bridge-vlan[3]") // VLAN 30
        s.stageDelete("network.vlan20") // named, and between them
        s.setPort(s.vlanRows().single { it.vlan == 40 }, "lan3", PortState.Tagged) // @bridge-vlan[4]
        assertEquals(
            listOf(
                "delete network.@bridge-vlan[4].ports",
                "add_list network.@bridge-vlan[4].ports='lan2:t'",
                "add_list network.@bridge-vlan[4].ports='lan3:t'",
                "add_list network.@bridge-vlan[4].ports='lan4:t'",
                "delete network.@bridge-vlan[3]",
                "delete network.@bridge-vlan[1]",
                "delete network.vlan20",
            ),
            s.ops(),
        )
        network.run(s.ops()).assertLeaves(
            usedNetwork,
            deleted = setOf("vlan10", "vlan20", "vlan30"),
            editedLists = mapOf("vlan40" to mapOf("ports" to listOf("lan2:t", "lan3:t", "lan4:t"))),
        )
    }

    /** On swconfig the port map is one string, and the VLANs are `@switch_vlan[i]`. */
    @Test
    fun `on a swconfig board the deletes and a port change land on the vlans they name`() {
        val network = FakeUci("network", usedSwitch)
        val s = LanStore(RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") })).apply {
            ingest(mapOf("net" to network.show(), "dhcp" to DHCP_UCI, "live" to "{}", "swconfig" to SWCONFIG_OUT))
        }
        s.stageDelete("network.@switch_vlan[2]") // VLAN 3
        s.stageDelete("network.@switch_vlan[4]") // VLAN 5
        s.stageDelete("network.swvlan4") // the app's own, between them
        s.setSwPort(s.swVlanRows().single { it.vlan == 6 }, 3, PortState.Tagged) // @switch_vlan[5]
        assertEquals(
            listOf(
                "set network.@switch_vlan[5].ports='0t 1t 2t 3t'",
                "delete network.@switch_vlan[4]",
                "delete network.@switch_vlan[2]",
                "delete network.swvlan4",
            ),
            s.ops(),
        )
        network.run(s.ops()).assertLeaves(
            usedSwitch,
            deleted = setOf("vlan3", "vlan4", "vlan5"),
            edited = mapOf("vlan6" to mapOf("ports" to "0t 1t 2t 3t")),
        )
    }

    @Test
    fun `a batch of every kind runs clean, and the review lists it in the batch's order`() {
        val (s, network, dhcp) = used()
        s.stageRouterIp("192.168.1.2")
        s.stagePoolStart("50")
        s.stageDns(listOf("1.1.1.1", "8.8.8.8"))
        s.editReservation("@host[11]", "ap-hall", "D8:BB:C1:0A:44:11", "192.168.1.40")
        s.stageDelete("dhcp.@host[0]") // synology-nas
        s.stageDelete("dhcp.@host[5]") // camera-front
        s.setPort(s.vlanRows().single { it.vlan == 30 }, "lan2", PortState.Untagged) // @bridge-vlan[3]
        s.stageDelete("network.@bridge-vlan[1]") // VLAN 10
        s.addReservation("nas-backup", "00:11:32:6f:b2:45", "192.168.1.60")
        val vlan = s.addVlan(50)
        s.setPort(s.vlanRows().single { it.draftId == vlan.id }, "lan1", PortState.Tagged)
        val ops = s.ops()
        batch(ops, network, dhcp)
        network.assertLeaves(
            usedNetwork,
            deleted = setOf("vlan10"),
            edited = mapOf("lan" to mapOf("ipaddr" to "192.168.1.2")),
            editedLists = mapOf(
                "lan" to mapOf("dns" to listOf("1.1.1.1", "8.8.8.8")),
                "vlan30" to mapOf("ports" to listOf("lan2:u*", "lan3:t", "lan4:t")),
            ),
            added = listOf(bridgeVlan("vlan50", "vlan50", 50, "lan1:t")),
        )
        dhcp.assertLeaves(
            usedDhcp,
            deleted = setOf("nas", "cameraFront"),
            edited = mapOf(
                "lanPool" to mapOf("start" to "50"),
                "apUpstairs" to mapOf("name" to "ap-hall", "ip" to "192.168.1.40"),
            ),
            added = listOf(host("nas_backup", "nas_backup", "nas-backup", "00:11:32:6f:b2:45", "192.168.1.60")),
        )
        assertEquals(batchChanges(ops), reviewChanges(s.diffLines()))
    }

    /** An edit of a section the batch deletes goes with it, in the review as in the batch. */
    @Test
    fun `a port change on a vlan being deleted is left out of the review too`() {
        val (s, _, _) = used()
        s.setPort(s.vlanRows().single { it.vlan == 30 }, "lan2", PortState.Tagged)
        s.stageDelete("network.@bridge-vlan[3]")
        assertEquals(listOf("delete network.@bridge-vlan[3]"), s.ops())
        assertEquals(listOf("- network.@bridge-vlan[3]" to false), s.diffLines())
    }

    private fun sec(id: String, type: String, section: String?, vararg options: Pair<String, String>) =
        FakeUci.Section(id, type, section, mapOf(*options))

    private fun host(id: String, section: String?, name: String, mac: String, ip: String) =
        sec(id, "host", section, "name" to name, "mac" to mac, "ip" to ip)

    private fun bridgeVlan(id: String, section: String?, vlan: Int, vararg ports: String) =
        FakeUci.Section(id, "bridge-vlan", section, mapOf("device" to "br-lan", "vlan" to "$vlan"), mapOf("ports" to ports.toList()))

    private fun switchVlan(id: String, section: String?, vlan: Int, ports: String) =
        sec(id, "switch_vlan", section, "device" to "switch0", "vlan" to "$vlan", "ports" to ports)

    /** A DSA router after some use: LuCI's anonymous VLANs, and one named among them that still counts. */
    private val usedNetwork = listOf(
        sec("loopback", "interface", "loopback", "device" to "lo", "proto" to "static", "ipaddr" to "127.0.0.1", "netmask" to "255.0.0.0"),
        sec("globals", "globals", "globals", "ula_prefix" to "fd8e:1f4f:3c9d::/48"),
        FakeUci.Section("brLan", "device", null, mapOf("name" to "br-lan", "type" to "bridge"), mapOf("ports" to listOf("lan1", "lan2", "lan3", "lan4"))),
        // @bridge-vlan[0] and [1], a named one at 2, then @bridge-vlan[3] and [4]
        bridgeVlan("vlan1", null, 1, "lan1:u*", "lan2:u*", "lan3:u*"),
        bridgeVlan("vlan10", null, 10, "lan3:t", "lan4:u*"),
        bridgeVlan("vlan20", "vlan20", 20, "lan4:t"),
        bridgeVlan("vlan30", null, 30, "lan3:t", "lan4:t"),
        bridgeVlan("vlan40", null, 40, "lan2:t", "lan4:t"),
        FakeUci.Section(
            "lan", "interface", "lan",
            mapOf("device" to "br-lan.1", "proto" to "static", "ipaddr" to "192.168.1.1", "netmask" to "255.255.255.0", "ip6assign" to "60"),
            mapOf("dns" to listOf("9.9.9.9", "1.1.1.1")),
        ),
        sec("wan", "interface", "wan", "device" to "wan", "proto" to "dhcp"),
    )

    /** Thirteen static leases, `@host[0]` to `[12]`, with a hand-named one at 2 that counts too. */
    private val usedDhcp = listOf(
        sec("dnsmasq", "dnsmasq", null, "domainneeded" to "1", "localise_queries" to "1", "local" to "/lan/", "domain" to "lan"),
        FakeUci.Section(
            "lanPool", "dhcp", "lan",
            mapOf("interface" to "lan", "start" to "100", "limit" to "150", "leasetime" to "12h"),
            mapOf("dhcp_option" to listOf("6,9.9.9.9,1.1.1.1", "42,192.168.1.10")),
        ),
        sec("wanPool", "dhcp", "wan", "interface" to "wan", "ignore" to "1"),
        host("nas", null, "synology-nas", "00:11:32:6F:B2:44", "192.168.1.10"),
        host("tv", null, "living-room-tv", "A8:23:FE:10:22:01", "192.168.1.11"),
        host("printer", "printer", "printer-hp", "84:2A:FD:1C:99:30", "192.168.1.61"),
        host("doorbell", null, "doorbell", "64:16:66:3B:0D:13", "192.168.1.13"),
        host("thermostat", null, "thermostat", "18:B4:30:5C:2E:14", "192.168.1.14"),
        host("cameraFront", null, "camera-front", "9C:8E:CD:11:22:15", "192.168.1.15"),
        host("cameraBack", null, "camera-back", "9C:8E:CD:11:22:16", "192.168.1.16"),
        host("speaker", null, "kitchen-speaker", "F0:F5:BD:4A:77:17", "192.168.1.17"),
        host("laptop", null, "work-laptop", "3C:22:FB:90:11:5E", "192.168.1.18"),
        host("pihole", null, "pi-hole", "DC:A6:32:01:02:19", "192.168.1.19"),
        host("officeSwitch", null, "office-switch", "60:32:B1:0E:55:20", "192.168.1.20"),
        host("apUpstairs", null, "ap-upstairs", "D8:BB:C1:0A:44:11", "192.168.1.21"),
        host("desk", null, "desk-pc", "D8:BB:C1:0A:44:12", "192.168.1.22"),
    )

    /** A swconfig board the same way: `@switch_vlan[0]` to `[5]`, with the app's own `swvlan4` at 3. */
    private val usedSwitch = listOf(
        sec("lan", "interface", "lan", "device" to "br-lan", "proto" to "static", "ipaddr" to "192.168.0.1/24"),
        FakeUci.Section("brLan", "device", "br_lan", mapOf("name" to "br-lan", "type" to "bridge"), mapOf("ports" to listOf("eth0.1"))),
        sec("switch", "switch", null, "name" to "switch0", "reset" to "1", "enable_vlan" to "1"),
        switchVlan("vlan1", null, 1, "1 2 3 0t"),
        switchVlan("vlan2", null, 2, "4 0t"),
        switchVlan("vlan3", null, 3, "3t 0t"),
        switchVlan("vlan4", "swvlan4", 4, "2t 0t"),
        switchVlan("vlan5", null, 5, "1t 0t"),
        switchVlan("vlan6", null, 6, "1t 2t 0t"),
    )

    /** A store loaded from [usedNetwork] and [usedDhcp], and the two packages its batch runs against. */
    private fun used(): Triple<LanStore, FakeUci, FakeUci> {
        val network = FakeUci("network", usedNetwork)
        val dhcp = FakeUci("dhcp", usedDhcp)
        val s = LanStore(RouterSession(SshTarget("192.168.1.1"), unusedClient, { error("unused") })).apply {
            ingest(
                mapOf(
                    "net" to network.show(),
                    "dhcp" to dhcp.show(),
                    "live" to LAN_STATUS,
                    "links" to NETDEV_LINES,
                    "dnsmasq" to "running",
                )
            )
        }
        return Triple(s, network, dhcp)
    }

    /** One batch over both packages: each runs its own lines, in the batch's order. */
    private fun batch(ops: List<String>, vararg packages: FakeUci) {
        val byPackage = ops.groupBy { it.substringAfter(' ').substringBefore('.') }
        assertEquals(packages.map { it.pkg }.toSet(), byPackage.keys)
        packages.forEach { it.run(byPackage.getValue(it.pkg)) }
    }
}

/**
 * "Snapshot before every Apply": the hook runs first, and a snapshot that fails stops the
 * apply — a snapshot that silently didn't happen is not a snapshot.
 */
class BeforeApplyHookTest {

    private val unusedClient = object : com.vivekkaushik.wrtpulse.net.SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: com.vivekkaushik.wrtpulse.net.SshAuth, connectTimeoutMs: Long): com.vivekkaushik.wrtpulse.net.SshConnection =
            error("unused")
    }

    @Test
    fun `a failed snapshot refuses the lan apply before anything reaches the router`() = kotlinx.coroutines.runBlocking {
        val s = LanStore(RouterSession(SshTarget("192.168.1.1"), unusedClient, { error("unused") }))
        s.ingest(
            mapOf(
                "net" to com.vivekkaushik.wrtpulse.ops.NETWORK_UCI,
                "dhcp" to com.vivekkaushik.wrtpulse.ops.DHCP_UCI,
                "live" to com.vivekkaushik.wrtpulse.ops.LAN_STATUS,
                "leases" to "", "neigh" to "",
                "links" to com.vivekkaushik.wrtpulse.ops.NETDEV_LINES,
                "dnsmasq" to "running",
            )
        )
        s.stagePoolLimit("120")
        var ran = false
        s.beforeApply = {
            ran = true
            throw com.vivekkaushik.wrtpulse.net.SshException.CommandFailed("sysupgrade -b", 1, "no space")
        }
        assertFalse(s.apply())
        assertTrue(ran)
        assertTrue(s.error!!.en().contains("Snapshot before apply failed"))
        // The change is still staged: nothing was applied, nothing was lost.
        assertEquals(1, s.pendingCount)
    }

    @Test
    fun `a failed snapshot refuses the wan apply too`() = kotlinx.coroutines.runBlocking {
        val s = WanStore(RouterSession(SshTarget("192.168.1.1"), unusedClient, { error("unused") }))
        s.ingest(
            mapOf(
                "net" to com.vivekkaushik.wrtpulse.ops.WAN_NETWORK_UCI,
                "fw" to com.vivekkaushik.wrtpulse.ops.WAN_FIREWALL_UCI,
                "dhcp" to "",
                "dump" to com.vivekkaushik.wrtpulse.ops.WAN_DUMP,
                "links" to com.vivekkaushik.wrtpulse.ops.NETDEV_LINES,
                "protos" to com.vivekkaushik.wrtpulse.ops.PROTO_LS,
            )
        )
        s.stageMetric("wwan", "5")
        s.beforeApply = { throw com.vivekkaushik.wrtpulse.net.SshException.CommandFailed("sysupgrade -b", 1, "no space") }
        assertFalse(s.apply())
        assertTrue(s.error!!.en().contains("sysupgrade -b"))
        assertEquals(1, s.pendingCount)
    }
}

/** An MT7620A with a second switch chip on its LAN side, as `swconfig` shows both. */
internal val TWO_CHIPS_OUT = """
    Found: switch0 - mt7620
    Found: switch1 - rtl8367
    # switch0
    switch0: mt7620(MT7620 built-in switch), ports: 7 (cpu @ 6), vlans: 4096
    Port 5:
    	link: port:5 link:up speed:1000baseT full-duplex
    Port 6:
    	link: port:6 link:up speed:1000baseT full-duplex
    # switch1
    switch1: rtl8367(RTL8367), ports: 6 (cpu @ 5), vlans: 4096
    Port 0:
    	link: port:0 link:up speed:1000baseT full-duplex
    Port 1:
    	link: port:1 link:down
    Port 5:
    	link: port:5 link:up speed:1000baseT full-duplex
""".trimIndent()

/**
 * The bug: a two-chip board was judged as one chip. Every VLAN was read against switch0's
 * CPU port, and port 0 untagged in VLAN 1 on both chips counted as port 0 untagged in two
 * VLANs — so the review sheet refused a config the router was already running, and Apply
 * stayed grey for any change at all.
 */
class TwoChipBoardTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long) = error("unused")
    }

    /** [switch1Vlan] is the one VLAN the second chip carries: 1 shares the LAN, 2 does not. */
    private fun store(switch1Vlan: Int = 1): LanStore =
        LanStore(RouterSession(SshTarget("192.168.1.1"), unusedClient, { error("unused") })).apply {
            ingest(
                mapOf(
                    "net" to """
                        network.lan=interface
                        network.lan.device='br-lan'
                        network.lan.proto='static'
                        network.lan.ipaddr='192.168.1.1/24'
                        network.br_lan=device
                        network.br_lan.name='br-lan'
                        network.br_lan.type='bridge'
                        network.br_lan.ports='eth0.1'
                        network.@switch[0]=switch
                        network.@switch[0].name='switch0'
                        network.@switch[0].reset='1'
                        network.@switch[0].enable_vlan='1'
                        network.@switch_vlan[0]=switch_vlan
                        network.@switch_vlan[0].device='switch0'
                        network.@switch_vlan[0].vlan='1'
                        network.@switch_vlan[0].ports='5 6t'
                        network.@switch_vlan[1]=switch_vlan
                        network.@switch_vlan[1].device='switch0'
                        network.@switch_vlan[1].vlan='2'
                        network.@switch_vlan[1].ports='4 6t'
                        network.@switch[1]=switch
                        network.@switch[1].name='switch1'
                        network.@switch[1].reset='1'
                        network.@switch[1].enable_vlan='1'
                        network.@switch_vlan[2]=switch_vlan
                        network.@switch_vlan[2].device='switch1'
                        network.@switch_vlan[2].vlan='$switch1Vlan'
                        network.@switch_vlan[2].ports='0 1 2 3 4 5t'
                    """.trimIndent(),
                    "dhcp" to DHCP_UCI,
                    "live" to "{}",
                    "leases" to "",
                    "neigh" to "",
                    "links" to "eth0 up 1 1000 02:00:00:00:00:02 phy wired\neth0.1 up 1 - 02:00:00:00:00:02 virt wired",
                    "dnsmasq" to "running",
                    "swconfig" to TWO_CHIPS_OUT,
                )
            )
        }

    @Test
    fun `both chips are read, each with its own cpu port`() {
        val s = store()
        assertEquals(listOf("switch0", "switch1"), s.swDevs.map { it.name })
        assertEquals(6, s.chip("switch0")!!.cpuPort)
        assertEquals(5, s.chip("switch1")!!.cpuPort)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), s.switchSockets("switch0"))
        assertEquals(listOf(0, 1, 2, 3, 4), s.switchSockets("switch1"))
        assertTrue(s.socketUp(0, "switch1"))
        assertFalse(s.socketUp(0, "switch0"))
    }

    /** The config the router is running has to pass its own review. */
    @Test
    fun `a running two-chip config raises no problem`() {
        val s = store()
        assertEquals(emptyList<String>(), s.problemsEn())
        assertFalse(s.cpuPortUnknown)
    }

    /** A change on the second chip is judged by the second chip: its CPU port, its ports. */
    @Test
    fun `a vlan on the second chip is checked against that chip`() {
        val s = store()
        val draft = s.addSwVlan(3, "switch1")
        assertEquals("switch1", draft.device)
        assertEquals(listOf(SwPort(5, tagged = true)), draft.ports)
        s.setSwPort(s.swVlanRows().single { it.device == "switch1" && it.vlan == 1 }, 4, PortState.Off)
        s.setSwPort(s.swVlanRows().single { it.vlan == 3 }, 4, PortState.Untagged)
        assertEquals(emptyList<String>(), s.problemsEn())
        assertTrue(s.ops().any { it.endsWith(".device='switch1'") })
        assertTrue(s.ops().any { it.endsWith(".ports='4 5t'") })
        // The notes speak about the chip that changed.
        assertTrue(s.notesEn().any { it.contains("on switch1") && it.contains("link") })
    }

    /** Dropping the second chip's CPU port is still caught — by that chip's number. */
    @Test
    fun `the second chip's cpu port is the one its vlans must carry`() {
        val s = store()
        s.addSwVlan(3, "switch1")
        // Rows are snapshots: re-read between taps, as the screen does.
        s.setSwPort(s.swVlanRows().single { it.vlan == 3 }, 5, PortState.Off)
        s.setSwPort(s.swVlanRows().single { it.vlan == 3 }, 4, PortState.Untagged)
        assertTrue(s.problemsEn().any { it.contains("on switch1") && it.contains("CPU port (5)") })
        // And switch0's VLANs, untouched, are not accused of missing port 5.
        assertFalse(s.problemsEn().any { it.contains("VLAN 2") })
    }

    /** Port 0 untagged in VLAN 1 on each chip is two ports, not one port twice. */
    @Test
    fun `the same port number on two chips is two ports`() {
        val s = store()
        s.setSwPort(s.swVlanRows().single { it.device == "switch0" && it.vlan == 2 }, 0, PortState.Untagged)
        assertFalse(s.problemsEn().any { it.contains("untagged in VLAN 1 and 1") })
        assertEquals(emptyList<String>(), s.problemsEn())
    }

    /** A chip that never carried the LAN's VLAN is not accused of removing it. */
    @Test
    fun `only the chip that carried the lan vlan can lose it`() {
        val s = store(switch1Vlan = 2)
        s.addSwVlan(3, "switch1")
        assertFalse(s.problemsEn().any { it.contains("removes it") })
        // Whereas on switch0 it is the LAN, and going is a problem.
        s.stageDelete("network.@switch_vlan[0]")
        assertTrue(s.problemsEn().any { it.contains("on switch0") && it.contains("removes it") })
    }

    /** Both chips usually carry the LAN's VLAN; the second losing it strands its sockets. */
    @Test
    fun `the second chip losing the lan vlan is said in its own terms`() {
        val s = store()
        s.stageDelete("network.@switch_vlan[2]")
        val problem = s.problemsEn().single { it.contains("removes it") }
        assertTrue(problem, problem.contains("on switch1") && problem.contains("every socket on switch1"))
    }

    @Test
    fun `free vlan ids are per chip`() {
        val s = store()
        assertEquals(3, s.freeSwVlanId("switch0"))
        assertEquals(2, s.freeSwVlanId("switch1"))
    }
}

/** The English of the store's refusals and notes, the way the screen shows them (#18). */
private fun LanStore.problemsEn(): List<String> = problems().map { it.en() }

private fun LanStore.notesEn(): List<String> = notes().map { it.en() }
