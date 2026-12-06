package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.text.en
import com.vivekkaushik.wrtpulse.ops.Lease
import com.vivekkaushik.wrtpulse.ops.Neigh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

class PauseTest {

    private fun at(s: String) = LocalDateTime.parse(s)

    @Test
    fun `a length ends on a whole minute, rounded up`() {
        assertEquals(at("2026-12-02T21:41"), Pause.stopFor(PauseChoice.For(60), at("2026-12-02T20:40:12")))
        assertEquals(at("2026-12-02T20:55"), Pause.stopFor(PauseChoice.For(15), at("2026-12-02T20:40:00")))
        // Across midnight the date moves with it.
        assertEquals(at("2026-12-03T00:10"), Pause.stopFor(PauseChoice.For(15), at("2026-12-02T23:54:30")))
    }

    @Test
    fun `until 07 00 is this morning before seven and tomorrow after`() {
        val seven = PauseChoice.Until(LocalTime.of(7, 0))
        assertEquals(at("2026-12-02T07:00"), Pause.stopFor(seven, at("2026-12-02T01:30")))
        assertEquals(at("2026-12-03T07:00"), Pause.stopFor(seven, at("2026-12-02T20:40")))
        assertEquals(at("2026-12-03T07:00"), Pause.stopFor(seven, at("2026-12-02T07:00")))
    }

    @Test
    fun `stamps are fw4's stop_date form and read back`() {
        assertEquals("2026-12-02T21:40:00", Pause.stamp(at("2026-12-02T21:40:00.5")))
        assertEquals(at("2026-12-02T21:40"), Pause.parse("2026-12-02T21:40:00\n"))
        assertNull(Pause.parse("2026-12-02"))
        assertEquals(3600L, Pause.secondsLeft("2026-12-02T21:40:00", "2026-12-02T20:40:00"))
        assertEquals(-5L, Pause.secondsLeft("2026-12-02T21:40:00", "2026-12-02T21:40:05"))
        assertNull(Pause.secondsLeft("2026-12-02T21:40:00", ""))
    }

    @Test
    fun `time left reads like a countdown`() {
        assertEquals("<1 min left", Pause.leftLabel(59).en())
        assertEquals("59 min left", Pause.leftLabel(3599).en())
        assertEquals("1 h left", Pause.leftLabel(3600).en())
        assertEquals("9 h 20 min left", Pause.leftLabel(9 * 3600 + 20 * 60 + 30).en())
    }

    @Test
    fun `the end says today or tomorrow on the router's calendar`() {
        assertEquals("21:40 today", Pause.whenLabel(at("2026-12-02T21:40"), at("2026-12-02T20:40")).en())
        assertEquals("07:00 tomorrow", Pause.whenLabel(at("2026-12-03T07:00"), at("2026-12-02T20:40")).en())
        assertTrue(Pause.whenLabel(at("2026-12-05T07:00"), at("2026-12-02T20:40")).en().startsWith("07:00 "))
    }

    @Test
    fun `custom takes a clock time or a number of minutes`() {
        assertEquals(PauseChoice.Until(LocalTime.of(21, 30)), Pause.parseCustom("21:30"))
        assertEquals(PauseChoice.Until(LocalTime.of(6, 5)), Pause.parseCustom("6.05"))
        assertEquals(PauseChoice.For(45), Pause.parseCustom("45"))
        assertEquals(PauseChoice.For(3), Pause.parseCustom(" 3m "))
        assertNull(Pause.parseCustom("24:00"))
        assertNull(Pause.parseCustom("0"))
        assertNull(Pause.parseCustom("${Pause.MAX_MINUTES + 1}"))
        assertNull(Pause.parseCustom("soon"))
    }

    @Test
    fun `the button names the length or the end`() {
        val stop = at("2026-12-02T21:40")
        assertEquals("Pause for 1 hour", Pause.buttonLabel(PauseChoice.For(60), stop).en())
        assertEquals("Pause for 2 hours", Pause.buttonLabel(PauseChoice.For(120), stop).en())
        assertEquals("Pause for 15 min", Pause.buttonLabel(PauseChoice.For(15), stop).en())
        assertEquals("Pause until 21:40", Pause.buttonLabel(PauseChoice.Until(LocalTime.of(21, 40)), stop).en())
    }

    @Test
    fun `the router clock runs on from its read, and names its zone`() {
        val clock = RouterClock(at("2026-12-02T20:40"), readAtMs = 10_000, offset = "+0530", zone = null, fw4 = true)
        assertEquals(at("2026-12-02T20:41:30"), clock.at(100_000))
        assertEquals("UTC+05:30", clock.zoneLabel.en())
        assertEquals("Asia/Kolkata", clock.copy(zone = "Asia/Kolkata").zoneLabel.en())
    }

    @Test
    fun `pause states split running from expired on the router's clock`() {
        val (running, expired) = Inventory.pauseStates(
            mapOf("aa:aa:aa:aa:aa:aa" to "2026-12-02T21:40:00", "bb:bb:bb:bb:bb:bb" to "2026-12-02T20:00:00"),
            "2026-12-02T20:40:00\n",
        )
        assertEquals(mapOf("aa:aa:aa:aa:aa:aa" to PauseState("2026-12-02T21:40:00", 3600)), running)
        assertEquals(mapOf("bb:bb:bb:bb:bb:bb" to "2026-12-02T20:00:00"), expired)
        // No clock, no timing: nothing shown as paused, and nothing deleted.
        val (none, gone) = Inventory.pauseStates(mapOf("aa:aa:aa:aa:aa:aa" to "2026-12-02T21:40:00"), "")
        assertTrue(none.isEmpty() && gone.isEmpty())
    }

    @Test
    fun `merge marks the paused client and leaves the rest`() {
        val now = 1_000_000L
        val clients = Inventory.merge(
            leases = listOf(
                Lease(now + 3600, "aa:aa:aa:aa:aa:aa", "192.168.1.34", "kids-tablet"),
                Lease(now + 3600, "cc:cc:cc:cc:cc:cc", "192.168.1.40", "tv"),
            ),
            neigh = listOf(
                Neigh("192.168.1.34", "br-lan", "aa:aa:aa:aa:aa:aa", "REACHABLE"),
                Neigh("192.168.1.40", "br-lan", "cc:cc:cc:cc:cc:cc", "REACHABLE"),
            ),
            stations = emptyList(),
            wifi = emptyList(),
            nowEpoch = now,
            paused = mapOf("aa:aa:aa:aa:aa:aa" to PauseState("2026-12-02T21:40:00", 3120)),
        )
        val tablet = clients.first { it.mac == "aa:aa:aa:aa:aa:aa" }
        assertTrue(tablet.paused)
        assertEquals(3120L, tablet.pause?.leftSec)
        assertFalse(clients.first { it.mac == "cc:cc:cc:cc:cc:cc" }.paused)
    }
}
