package com.vivekkaushik.wrtpulse.text

import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The transport's failures are worded from resources (#18, net_*), and in English they read
 * exactly as the exception's own message, which the stores' tests have always pinned.
 */
class TransportTextTest {

    private val home = SshTarget("192.168.1.1")
    private val other = SshTarget("10.0.0.1", port = 2222)
    private val key = HostKey("ssh-ed25519", "AAAA", "SHA256:x")

    @Test
    fun `every transport failure reads in English as its message`() {
        val all = listOf(
            SshException.Unreachable(home, null),
            SshException.AuthFailed(other),
            SshException.UnknownHostKey(home, key),
            SshException.HostKeyChanged(home, key, key),
            SshException.CommandFailed("uci batch", 1, "uci: Invalid argument"),
            SshException.CommandFailed("reboot", 255, ""),
            SshException.Disconnected(),
            SshException.Timeout("iw scan"),
            SshException.Timeout.connecting(other),
        )
        all.forEach { assertEquals(it.message, it.uiText().en()) }
        assertEquals("Timed out: connecting to 10.0.0.1:2222", SshException.Timeout.connecting(other).uiText().en())
        assertEquals("`reboot` exited 255", SshException.CommandFailed("reboot", 255, "").uiText().en())
    }

    @Test
    fun `the router's own words and the command stay as they are`() {
        val text = SshException.CommandFailed("opkg install foo", 1, "Unknown package 'foo'.").uiText()
        assertEquals(UiText.res(com.vivekkaushik.wrtpulse.R.string.net_command_failed_said, "opkg install foo", 1, "Unknown package 'foo'."), text)
    }

    @Test
    fun `anything else is shown as its message, and only a failed command has an exit code`() {
        assertEquals(UiText.verbatim("boom"), IllegalStateException("boom").uiText())
        assertEquals(3, SshException.CommandFailed("x", 3, "").exitCode())
        assertNull(IllegalStateException("exited 3").exitCode())
    }
}
