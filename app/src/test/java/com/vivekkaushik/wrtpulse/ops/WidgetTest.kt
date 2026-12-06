package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The home-screen widget (#22): what a tile says, and that old numbers never pass for fresh ones. */
class WidgetModelTest {
    private val now = 1_764_950_000_000L
    private val min = 60_000L

    private fun answered(at: Long, rx: Long? = 5_325_000, tx: Long? = 387_500, window: Long? = 900) = RouterSnapshot(
        epochMs = at, reachable = true, uptimeS = 18 * 86_400L + 4 * 3_600 + 12 * 60, clientCount = 14,
        rxBytes = 1, txBytes = 1, rxBps = rx, txBps = tx, rateWindowS = window,
    )

    private fun st(answer: Long?, outcome: CheckOutcome?, check: Long? = answer) =
        AlertState(lastAnswerMs = answer, lastOutcome = outcome, lastCheckMs = check)

    @Test
    fun `the picker preview is published again for a new build or a new language`() {
        val now = Widget.previewMark(42, "en-GB")
        assertEquals(now, Widget.previewMark(42, "en-GB"))
        assertNotEquals(now, Widget.previewMark(42, "de-DE"))
        assertNotEquals(now, Widget.previewMark(43, "en-GB"))
    }

    @Test
    fun `a fresh answer is green, bright, in Mbps`() {
        val m = Widget.model("home-gw", answered(now - 3 * min), st(now - 3 * min, CheckOutcome.Answered), now)
        assertEquals(WidgetDot.Green, m.dot)
        assertFalse(m.dim)
        assertFalse(m.stale)
        assertEquals("42.6", m.down)
        assertEquals("3.1", m.up)
        assertEquals("14", m.clients)
        assertEquals("18d 4h", m.uptime)
        assertEquals(now - 3 * min, m.readAtMs)
        assertEquals("avg over 15 min", m.note?.en())
        assertFalse(m.noteAlarm)
    }

    @Test
    fun `past a missed check it is amber and dimmed, keeping the time it is from`() {
        val at = now - 21 * min
        val m = Widget.model("cabin-ap", answered(at), st(at, CheckOutcome.Answered), now)
        assertEquals(WidgetDot.Amber, m.dot)
        assertTrue(m.dim)
        assertTrue(m.stale)
        assertEquals(at, m.readAtMs)
        // Exactly at the line it is still fresh.
        assertFalse(Widget.model("x", answered(now - Widget.STALE_MS), st(now - Widget.STALE_MS, CheckOutcome.Answered), now).stale)
    }

    @Test
    fun `off Wi-Fi it says so, and the numbers age from the last answer`() {
        val at = now - 40 * min
        val m = Widget.model("home-gw", answered(at), st(at, CheckOutcome.Skipped, check = now - min), now)
        assertTrue(m.stale)
        assertEquals("not on Wi-Fi", m.note?.en())
        assertEquals(at, m.readAtMs)
        assertEquals("no answer on this network", Widget.model("h", answered(at), st(at, CheckOutcome.Away), now).note?.en())
    }

    @Test
    fun `a silence restamps the snapshot, but the age still comes from the last answer`() {
        val answer = now - 50 * min
        // What AlertRunner stores after "did not answer" at home: new time, reachable false, counters gone.
        val silent = answered(answer).copy(epochMs = now - min, reachable = false, rxBps = null, txBps = null, rxBytes = null, txBytes = null)
        val m = Widget.model("home-gw", silent, st(answer, CheckOutcome.Silent, check = now - min), now)
        assertEquals(WidgetDot.Red, m.dot)
        assertTrue(m.dim)
        assertEquals(answer, m.readAtMs)
        assertEquals("not answering", m.note?.en())
        assertTrue(m.noteAlarm)
        assertEquals("no rate after a silence", Widget.DASH, m.down)
        assertEquals("the last known count, dimmed", "14", m.clients)
    }

    @Test
    fun `a changed key or refused sign-in is red even with recent numbers`() {
        val at = now - 2 * min
        val key = Widget.model("h", answered(at), st(at, CheckOutcome.KeyChanged), now)
        assertEquals(WidgetDot.Red, key.dot)
        assertEquals("host key changed · open the app", key.note?.en())
        assertTrue(key.dim)
        assertEquals(WidgetDot.Red, Widget.model("h", answered(at), st(at, CheckOutcome.AuthRejected), now).dot)
        assertEquals(WidgetDot.Amber, Widget.model("h", answered(at), st(at, CheckOutcome.NotPinned), now).dot)
    }

    @Test
    fun `after a silence, a later key change, refused sign-in or leaving home says so`() {
        val answer = now - 50 * min
        val silent = answered(answer).copy(epochMs = now - 20 * min, reachable = false, rxBps = null, txBps = null, rxBytes = null, txBytes = null)
        val key = Widget.model("h", silent, st(answer, CheckOutcome.KeyChanged, check = now - min), now)
        assertEquals("host key changed · open the app", key.note?.en())
        assertEquals(WidgetDot.Red, key.dot)
        assertEquals("sign-in refused", Widget.model("h", silent, st(answer, CheckOutcome.AuthRejected, check = now - min), now).note?.en())
        val away = Widget.model("h", silent, st(answer, CheckOutcome.Away, check = now - min), now)
        assertEquals("no answer on this network", away.note?.en())
        assertFalse(away.noteAlarm)
        assertEquals("not on Wi-Fi", Widget.model("h", silent, st(answer, CheckOutcome.Skipped, check = now - min), now).note?.en())
        assertEquals("the rate stays hidden after the silence", Widget.DASH, away.down)
        // A state from before outcomes were kept: the snapshot's silence still reads as down.
        assertEquals("not answering", Widget.model("h", silent, st(answer, null), now).note?.en())
    }

    /** A silence at home, then a check that couldn't reach it (within 20 min of the answer): never green. */
    @Test
    fun `a skipped or away check after a silence is amber and dimmed, not green`() {
        val answer = now - 10 * min
        val silent = answered(answer).copy(epochMs = now - 6 * min, reachable = false, rxBps = null, txBps = null, rxBytes = null, txBytes = null)
        for ((outcome, note) in listOf(CheckOutcome.Skipped to "not on Wi-Fi", CheckOutcome.Away to "no answer on this network")) {
            val m = Widget.model("h", silent, st(answer, outcome, check = now - 2 * min), now)
            assertFalse(m.stale)
            assertEquals(WidgetDot.Amber, m.dot)
            assertTrue(m.dim)
            assertEquals(note, m.note?.en())
            assertFalse(m.noteAlarm)
        }
        // After an answer, the same checks keep the tile green.
        assertEquals(WidgetDot.Green, Widget.model("h", answered(answer), st(answer, CheckOutcome.Skipped), now).dot)
    }

    @Test
    fun `a different key off the home connection is amber, not the red key alarm`() {
        val at = now - 2 * min
        val m = Widget.model("h", answered(at), st(at, CheckOutcome.KeyElsewhere), now)
        assertEquals(WidgetDot.Amber, m.dot)
        assertEquals("a different key answers here · open the app", m.note?.en())
        assertTrue(m.noteAlarm)
    }

    @Test
    fun `an unconfirmed network says so, without claiming the phone is away`() {
        val m = Widget.model("h", null, st(null, CheckOutcome.Away, now - min), now)
        assertEquals("waiting for it to answer", m.note?.en())
        assertEquals(WidgetDot.Grey, m.dot)
        assertFalse(m.noteAlarm)
    }

    @Test
    fun `a router that never answered but was found silent says not answering`() {
        val m = Widget.model("h", null, st(null, CheckOutcome.Silent, now - min), now)
        assertEquals("not answering", m.note?.en())
        assertEquals(WidgetDot.Red, m.dot)
        assertTrue(m.noteAlarm)
    }

    @Test
    fun `nothing read yet is grey dashes waiting for the first check`() {
        val m = Widget.model("home-gw", null, null, now)
        assertEquals(WidgetDot.Grey, m.dot)
        assertEquals(Widget.DASH, m.down)
        assertEquals(Widget.DASH, m.clients)
        assertNull(m.readAtMs)
        assertEquals("waiting for the first check", m.note?.en())
        assertEquals("waiting for its Wi-Fi", Widget.model("h", null, st(null, CheckOutcome.Skipped, now), now).note?.en())
        assertEquals("no saved sign-in", Widget.model("h", null, st(null, CheckOutcome.NoCredential, now), now).note?.en())
    }

    @Test
    fun `the first answer has no rate yet and says when it will`() {
        val m = Widget.model("h", answered(now, rx = null, tx = null, window = null), st(now, CheckOutcome.Answered), now)
        assertEquals(Widget.DASH, m.down)
        assertEquals("rate after the next check", m.note?.en())
    }

    @Test
    fun `a tapped refresh shows as running until a check lands after it, or two minutes pass`() {
        val at = now - 10 * min
        val tap = now - 20_000
        assertTrue(Widget.model("h", answered(at), st(at, CheckOutcome.Answered), now, refreshTappedMs = tap).refreshing)
        // The check after the tap finished.
        assertFalse(Widget.model("h", answered(now), st(now, CheckOutcome.Answered), now, refreshTappedMs = tap).refreshing)
        // Never came back.
        assertFalse(Widget.model("h", answered(at), st(at, CheckOutcome.Answered), now, refreshTappedMs = now - 3 * min).refreshing)
    }

    @Test
    fun `rates read as the design's Mbps`() {
        assertEquals("42.6", Widget.mbps(5_325_000))
        assertEquals("312", Widget.mbps(39_000_000))
        assertEquals("0.0", Widget.mbps(0))
        assertEquals(Widget.DASH, Widget.mbps(null))
    }

    @Test
    fun `uptime and window are short`() {
        assertEquals("18d 4h", Widget.uptime(18 * 86_400L + 4 * 3_600 + 59 * 60))
        assertEquals("4h 12m", Widget.uptime(4 * 3_600L + 12 * 60))
        assertEquals("12m", Widget.uptime(12 * 60L + 5))
        assertEquals("42 s", Widget.window(42))
        assertEquals("15 min", Widget.window(900))
        assertEquals("2 h", Widget.window(7_000))
    }
}

/** Which widgets count: only those the launcher still has. */
class WidgetLinksTest {
    @Test
    fun `restored ids that overlap keep their routers`() {
        val mapping = mapOf(1 to "A", 2 to "B")
        assertEquals(mapOf(2 to "A", 3 to "B"), WidgetLinks.remap(mapping, intArrayOf(1, 2), intArrayOf(2, 3)))
        // Swapped ids swap cleanly; an id the backup didn't map stays as it was.
        assertEquals(mapOf(1 to "B", 2 to "A", 7 to "C"), WidgetLinks.remap(mapping + (7 to "C"), intArrayOf(1, 2), intArrayOf(2, 1)))
    }

    @Test
    fun `only live widgets name routers, and the rest are ghosts`() {
        val mapping = mapOf(1 to "home", 2 to "cabin", 3 to "home")
        assertEquals(setOf("home"), WidgetLinks.liveRouters(mapping, listOf(1, 3, 9)))
        assertEquals(setOf(2), WidgetLinks.ghosts(mapping, listOf(1, 3, 9)))
        assertEquals(emptySet<String>(), WidgetLinks.liveRouters(mapping, emptyList()))
    }

    @Test
    fun `no live widget and every alert off cancels the job, even with stale mappings`() {
        val mapping = mapOf(7 to "home")
        val widgets = WidgetLinks.liveRouters(mapping, emptyList())
        var cancelled = false
        Alerts.sync(mapOf("home" to AlertSettings()), widgets, object : AlertScheduler {
            override fun schedule() = error("must not schedule")
            override fun cancel() { cancelled = true }
        })
        assertTrue(cancelled)
    }
}
