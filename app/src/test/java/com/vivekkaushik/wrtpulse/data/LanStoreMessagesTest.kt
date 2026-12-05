package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Test

/** The LAN screen's sentences that are put together from parts, word for word (#18). */
class LanStoreMessagesTest {

    private fun v(text: String) = UiText.verbatim(text)

    @Test
    fun `lists in a sentence read the way the old joins did`() {
        assertEquals("LAN 1", LanStore.andList(listOf(v("LAN 1"))).en())
        assertEquals("LAN 1 and LAN 2 and LAN 3", LanStore.andList(listOf(v("LAN 1"), v("LAN 2"), v("LAN 3"))).en())
        assertEquals("a, b, c", LanStore.commaList(listOf(v("a"), v("b"), v("c"))).en())
        assertEquals("", LanStore.commaList(emptyList()).en())
        assertEquals(
            "x: one; y: two",
            LanStore.join(listOf(v("x: one"), v("y: two")), R.string.common_list_semicolon).en(),
        )
    }

    @Test
    fun `a lease row says how long is left`() {
        assertEquals("no lease", LanStore.leaseLeft(expiry = 0, nowS = 100).en())
        assertEquals("1 m left", LanStore.leaseLeft(expiry = 60, nowS = 0).en())
        assertEquals("1 h left", LanStore.leaseLeft(expiry = 3600, nowS = 0).en())
        assertEquals("1 d left", LanStore.leaseLeft(expiry = 86400, nowS = 0).en())
    }

    @Test
    fun `the chip sentences name the chip only on a board with two`() {
        assertEquals(
            "Right now port 3 and port 4 have a link.",
            UiText.plural(R.plurals.lan_note_links, 2, 2, LanStore.andList(listOf(v("port 3"), v("port 4")))).en(),
        )
        assertEquals(
            "Right now LAN 1 on switch1 has a link.",
            UiText.plural(R.plurals.lan_note_links_on, 1, 1, v("LAN 1"), "switch1").en(),
        )
        assertEquals(
            "VLAN 3 on switch1 does not include the CPU port (5) — the router itself cannot see that VLAN, " +
                "so nothing on it reaches the internet.",
            UiText.res(R.string.lan_problem_vlan_no_cpu_on, 3, 5, "switch1").en(),
        )
        assertEquals(
            "With more than one VLAN the CPU port has to be tagged (0t), or the router cannot tell the VLANs apart.",
            UiText.res(R.string.lan_problem_cpu_untagged, 0).en(),
        )
        assertEquals(
            "Port 1 is untagged in VLAN 1 and 2 — it can only be untagged in one.",
            UiText.res(R.string.lan_problem_port_untagged_twice, 1, LanStore.andList(listOf(v("1"), v("2")))).en(),
        )
    }

    @Test
    fun `mesh nodes moving with the router are counted`() {
        assertEquals(
            "1 mesh node moves with it: Node 2 192.168.1.2 → 192.168.2.2. Each is told before this router moves " +
                "and switches the moment 192.168.1.1 goes quiet; one that cannot see 192.168.2.1 within three " +
                "minutes of switching puts its old address back.",
            UiText.plural(
                R.plurals.lan_note_nodes_move, 1, 1, v("Node 2 192.168.1.2 → 192.168.2.2"), "192.168.1.1", "192.168.2.1",
            ).en(),
        )
        assertEquals(
            "Node 2 192.168.1.2 → no free address",
            UiText.res(R.string.lan_node_plan_nowhere, "Node 2", "192.168.1.2").en(),
        )
    }
}
