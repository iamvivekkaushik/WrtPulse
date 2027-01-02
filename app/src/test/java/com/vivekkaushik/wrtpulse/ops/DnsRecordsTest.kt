package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsRecordsTest {

    private fun sectioned(vararg parts: Pair<String, String>) =
        parts.joinToString("") { (name, body) -> "${Commands.SECTION} $name\n$body\n" }

    private fun sampleState(release: String = "OpenWrt 24.10.0", expand: String = "1"): DnsRecordsState =
        DnsRecords.state(
            sectioned(
                "dhcp" to """
                    dhcp.cfg01411c=dnsmasq
                    dhcp.cfg01411c.domain='lan'
                    dhcp.cfg01411c.expandhosts='$expand'
                    dhcp.cfg02a=host
                    dhcp.cfg02a.name='nas'
                    dhcp.cfg02a.mac='aa:bb:cc:dd:ee:01'
                    dhcp.cfg02a.ip='192.168.1.10'
                    dhcp.cfg03b=domain
                    dhcp.cfg03b.name='printer'
                    dhcp.cfg03b.ip='192.168.1.60'
                    dhcp.cfg04c=cname
                    dhcp.cfg04c.cname='media.lan'
                    dhcp.cfg04c.target='nas.lan'
                    dhcp.cfg05d=mxhost
                    dhcp.cfg05d.domain='lab.lan'
                    dhcp.cfg05d.relay='nas.lan'
                    dhcp.cfg05d.pref='10'
                    dhcp.cfg06e=srvhost
                    dhcp.cfg06e.srv='_minecraft._tcp.play.lan'
                    dhcp.cfg06e.target='nas.lan'
                    dhcp.cfg06e.port='25565'
                    dhcp.cfg06e.class='10'
                    dhcp.cfg06e.weight='50'
                    dhcp.cfg07f=dnsrr
                    dhcp.cfg07f.rrname='cloud.example.com'
                    dhcp.cfg07f.rrnumber='65'
                    dhcp.cfg07f.hexdata='0001000001000602683202683300040004c0a8010a'
                """.trimIndent(),
                "leases" to "1767300000 aa:bb:cc:dd:ee:02 192.168.1.40 living-room-tv *",
                "board" to """{"release":{"distribution":"OpenWrt","version":"${release.removePrefix("OpenWrt ").trim()}"}}""",
                "changes" to "0",
            )
        )

    private fun rowsOf(s: DnsRecordsState): List<DnsRecordRow> =
        s.records.map { DnsRecordRow("dhcp.${it.section}", it.section, null, it, false, false, false) }

    @Test
    fun `parses all five record types, local domain, and hub summary`() {
        val s = sampleState()
        assertEquals(5, s.records.size)
        assertEquals("lan", s.localDomain)
        assertTrue(s.expandHosts)
        assertTrue(s.dnsrrSupported)
        assertEquals("5 records · 1 A/AAAA", DnsRecords.hubSummary(s).en())
        assertEquals("printer.lan", DnsRecords.expandedName("printer", s))
        assertEquals("printer", DnsRecords.expandedName("printer", sampleState(expand = "0")))
    }

    @Test
    fun `detects OpenWrt versions before 24_10 as lacking DNS-RR`() {
        assertFalse(sampleState(release = "OpenWrt 23.05.4").dnsrrSupported)
        assertTrue(sampleState(release = "OpenWrt 24.10.0").dnsrrSupported)
        assertTrue(sampleState(release = "OpenWrt 25.12.1").dnsrrSupported)
        assertTrue(sampleState(release = "OpenWrt SNAPSHOT").dnsrrSupported)
    }

    @Test
    fun `blocks duplicate CNAME and CNAME loops while only warning on unknown target`() {
        val s = sampleState()
        val rows = rowsOf(s)
        val dup = DnsRecord("", DnsRecordType.CNAME, name = "MEDIA.LAN.", target = "nas.lan")
        assertNotNull(DnsRecords.aliasProblem(dup, null, rows))
        assertNull(DnsRecords.aliasProblem(dup.copy(name = "media.lan"), "dhcp.cfg04c", rows))

        val loop = DnsRecord("", DnsRecordType.CNAME, name = "nas.lan", target = "media.lan")
        assertNotNull(DnsRecords.aliasProblem(loop, null, rows))

        val self = DnsRecord("", DnsRecordType.CNAME, name = "a.lan", target = "a.lan")
        assertNotNull(DnsRecords.aliasProblem(self, null, rows))

        val unknown = DnsRecord("", DnsRecordType.CNAME, name = "backup.lan", target = "status.example.net")
        assertNull(DnsRecords.recordProblem(unknown, null, rows, s))
        assertNotNull(DnsRecords.aliasWarning("status.example.net", rows, s))
        assertNull(DnsRecords.aliasWarning("nas.lan", rows, s))
        assertEquals("192.168.1.10", DnsRecords.resolveTarget("media.lan", rows, s))
    }

    @Test
    fun `validates MX, SRV, and DNS-RR records and formats srv-host preview`() {
        val s = sampleState()
        val rows = rowsOf(s)
        assertNotNull(DnsRecords.recordProblem(DnsRecord("", DnsRecordType.MX, name = "lab.lan", relay = "nas.lan", pref = "70000"), null, rows, s))
        val srv = DnsRecord("", DnsRecordType.SRV, name = "_sip._udp.lab.lan", target = "nas.lan", port = "5060", priority = "10", weight = "50")
        assertNull(DnsRecords.recordProblem(srv, null, rows, s))
        assertEquals("srv-host=_sip._udp.lab.lan,nas.lan,5060,10,50", DnsRecords.srvPreview(srv))
        assertEquals("srv-host=_sip._udp.lab.lan,nas.lan,5060", DnsRecords.srvPreview(srv.copy(priority = "")))
        assertNotNull(DnsRecords.recordProblem(DnsRecord("", DnsRecordType.DNSRR, name = "x.lan", rrnumber = "16", hexdata = "zz"), null, rows, s))
        assertNotNull(DnsRecords.recordProblem(DnsRecord("", DnsRecordType.DNSRR, name = "x.lan", rrnumber = "65", hexdata = "000100"), null, rows, sampleState("OpenWrt 23.05.4")))
    }

    @Test
    fun `encodes and decodes HTTPS SVCB and TXT records`() {
        val built = DnsRecords.svcbBuild("1", ".", "ipv4hint=192.168.1.10\nalpn=h2,h3").getOrThrow()
        assertEquals("0001000001000602683202683300040004c0a8010a", built)
        val parsed = DnsRecords.svcbParse(built)!!
        assertEquals(1, parsed.priority)
        assertEquals(".", parsed.target)
        assertEquals(listOf("alpn=h2,h3", "ipv4hint=192.168.1.10"), parsed.params)
        assertTrue(DnsRecords.svcbBuild("1", ".", "ipv4hint=999.1.1.1").isFailure)

        val txtHex = DnsRecords.rawToHex("v=spf1 -all", isTxt = true)
        assertEquals("0b 76 3d 73 70 66 31 20 2d 61 6c 6c", DnsRecords.formatHex(txtHex))
        assertEquals("·v=spf1 -all", DnsRecords.bytesToRaw(DnsRecords.hexToBytes(txtHex)!!))
        assertEquals(txtHex, DnsRecords.rawToHex("·v=spf1 -all", isTxt = true))
    }

    @Test
    fun `builds allowed uci batch ops in edit, delete, add order and matches read-back`() {
        val s = sampleState()
        val edit = s.records.first { it.section == "cfg04c" }.copy(target = "tv.lan")
        val draft = DnsRecordDraft(1, DnsRecord("", DnsRecordType.HOSTNAME, name = "tv", ip = "192.168.1.40"))
        val ops = DnsRecords.ops(s, mapOf("cfg04c" to edit), listOf("dhcp.cfg05d"), listOf(draft))
        assertEquals(
            listOf(
                "set dhcp.cfg04c.target='tv.lan'",
                "delete dhcp.cfg05d",
                "set dhcp.tv=domain",
                "set dhcp.tv.name='tv'",
                "set dhcp.tv.ip='192.168.1.40'",
            ),
            ops,
        )
        assertTrue(ops.all { Commands.dnsRecordOpAllowed(it) })
        assertFalse(Commands.dnsRecordOpAllowed("set dhcp.tv.name='a' && reboot"))
        assertFalse(Commands.dnsRecordOpAllowed("delete network.lan"))
        assertTrue(Commands.dnsRecordsApply(ops).contains("uci commit dhcp"))

        val after = s.copy(
            records = s.records.filter { it.section != "cfg05d" }.map { if (it.section == "cfg04c") edit else it } +
                draft.record.copy(section = "tv"),
        )
        assertTrue(DnsRecords.matchesAfter(after, mapOf("cfg04c" to edit), listOf("dhcp.cfg05d"), listOf(draft)))
        assertFalse(DnsRecords.matchesAfter(s, mapOf("cfg04c" to edit), listOf("dhcp.cfg05d"), listOf(draft)))
    }
}
