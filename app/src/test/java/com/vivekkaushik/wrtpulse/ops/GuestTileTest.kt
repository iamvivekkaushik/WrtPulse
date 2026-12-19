package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestTileTest {

    @Test
    fun `every state maps to the design's active flag, label and subtitle`() {
        val on = GuestTile.view(GuestTileState.On("home-guest"))
        assertEquals(true, on.active)
        assertEquals("Guest Wi-Fi", on.label.en())
        assertEquals("home-guest", on.subtitle.en())
        assertEquals("On, home-guest", on.stateDescription?.en())

        val onBlank = GuestTile.view(GuestTileState.On(""))
        assertEquals(true, onBlank.active)
        assertEquals("Guest network", onBlank.subtitle.en())
        assertEquals("On, Guest network", onBlank.stateDescription?.en())

        val off = GuestTile.view(GuestTileState.Off("home-guest"))
        assertEquals(false, off.active)
        assertEquals("Guest Wi-Fi", off.label.en())
        assertEquals("Off", off.subtitle.en())
        assertEquals("Off", off.stateDescription?.en())

        val offWifiOn = GuestTile.view(GuestTileState.OffWifi(lastEnabled = true, lastSsid = "home-guest"))
        assertEquals(true, offWifiOn.active)
        assertEquals("Not on Wi-Fi", offWifiOn.subtitle.en())
        assertEquals("On, Not on Wi-Fi", offWifiOn.stateDescription?.en())

        val offWifiOff = GuestTile.view(GuestTileState.OffWifi(lastEnabled = false, lastSsid = "home-guest"))
        assertEquals(false, offWifiOff.active)
        assertEquals("Not on Wi-Fi", offWifiOff.subtitle.en())
        assertEquals("Not on Wi-Fi", offWifiOff.stateDescription?.en())

        val turningOn = GuestTile.view(GuestTileState.Toggling(targetOn = true, ssid = "home-guest"))
        assertEquals(false, turningOn.active)
        assertEquals("Turning on…", turningOn.subtitle.en())

        val turningOff = GuestTile.view(GuestTileState.Toggling(targetOn = false, ssid = "home-guest"))
        assertEquals(false, turningOff.active)
        assertEquals("Turning off…", turningOff.subtitle.en())

        val checking = GuestTile.view(GuestTileState.Checking)
        assertEquals(false, checking.active)
        assertEquals("Checking…", checking.subtitle.en())

        val unset = GuestTile.view(GuestTileState.Unset)
        assertEquals(false, unset.active)
        assertEquals("Pick a router", unset.subtitle.en())

        val unavail = GuestTile.view(GuestTileState.Unavailable(GuestTileReason.Unreachable))
        assertNull(unavail.active)
        assertEquals("Unavailable", unavail.subtitle.en())
        assertEquals("Router not reachable", unavail.stateDescription?.en())
    }

    @Test
    fun `taps toggle when the router's state is known or cached off Wi-Fi`() {
        assertEquals(false, GuestTile.tapTarget(GuestTileState.On("guest")))
        assertEquals(true, GuestTile.tapTarget(GuestTileState.Off("guest")))
        assertEquals(false, GuestTile.tapTarget(GuestTileState.OffWifi(lastEnabled = true, lastSsid = "guest")))
        assertEquals(true, GuestTile.tapTarget(GuestTileState.OffWifi(lastEnabled = false, lastSsid = "guest")))
        assertNull(GuestTile.tapTarget(GuestTileState.OffWifi(lastEnabled = null, lastSsid = null)))
        assertNull(GuestTile.tapTarget(GuestTileState.Unset))
        assertNull(GuestTile.tapTarget(GuestTileState.Checking))
        assertNull(GuestTile.tapTarget(GuestTileState.Toggling(true, "guest")))
        assertNull(GuestTile.tapTarget(GuestTileState.Unavailable(GuestTileReason.Unreachable)))
    }

    @Test
    fun `shade-open refresh respects local network, VPN, and any-network setting`() {
        assertFalse(GuestTile.shouldRefreshOnListen(NetView(onLocalNetwork = false, vpn = false), anyNetwork = false))
        assertTrue(GuestTile.shouldRefreshOnListen(NetView(onLocalNetwork = true, vpn = false), anyNetwork = false))
        assertTrue(GuestTile.shouldRefreshOnListen(NetView(onLocalNetwork = false, vpn = true), anyNetwork = false))
        assertTrue(GuestTile.shouldRefreshOnListen(NetView(onLocalNetwork = false, vpn = false), anyNetwork = true))
    }

    @Test
    fun `toggle operations flip disabled on every guest AP section`() {
        assertEquals(
            listOf("set wireless.wrtpulse_guest_radio0.disabled='0'", "set wireless.wrtpulse_guest_radio1.disabled='0'"),
            GuestTile.toggleOps(listOf("wrtpulse_guest_radio0", "wrtpulse_guest_radio1"), on = true),
        )
        assertEquals(
            listOf("set wireless.wrtpulse_guest.disabled='1'"),
            GuestTile.toggleOps(listOf("wrtpulse_guest"), on = false),
        )
    }

    @Test
    fun `cached state restores on, off, or checking honestly`() {
        assertEquals(GuestTileState.On("home-guest"), GuestTile.cachedState(true, "home-guest"))
        assertEquals(GuestTileState.Off("home-guest"), GuestTile.cachedState(false, "home-guest"))
        assertEquals(GuestTileState.Checking, GuestTile.cachedState(null, null))
    }

    @Test
    fun `guest_wifi deep link parses through AlertLinks`() {
        assertEquals(
            AlertLink("home-id", LinkTarget.GuestWifi),
            AlertLinks.parse("home-id", "guest_wifi", null),
        )
    }
}
