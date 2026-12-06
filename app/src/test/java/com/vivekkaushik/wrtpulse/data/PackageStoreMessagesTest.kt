package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What System › Packages says after each action, word for word, and whether it worked (#18). */
class PackageStoreMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    /** A router that answers every write with [answer]; the package list read is empty. */
    private inner class Router(private val answer: () -> ExecResult) :
        RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult =
            if (command == Commands.PACKAGES) ExecResult("", "", 0) else answer()
    }

    private fun store(answer: () -> ExecResult) = PackageStore(Router(answer))

    @Test
    fun `a write that lands says what it did`() = runBlocking {
        val ok = store { ExecResult("", "", 0) }
        ok.install("nlbwmon").let {
            assertEquals(Outcome.Kind.Done, it.kind)
            assertEquals("Installed nlbwmon", it.text.en())
        }
        assertEquals("Removed nlbwmon", ok.remove("nlbwmon").text.en())
        assertEquals("Upgraded nlbwmon", ok.upgrade("nlbwmon").text.en())
        assertEquals("Package list refreshed", ok.refreshFeed().text.en())
        // The reload after the write found nothing installed.
        assertEquals("opkg returned no installed packages.", ok.error?.en())
    }

    @Test
    fun `a failure is a failure by its kind, with the router's last line or its exit code`() = runBlocking {
        val said = store { ExecResult("", "ERROR: unable to select packages:\nnope (no such package)\n", 1) }.install("nope")
        assertEquals(Outcome.Kind.Failed, said.kind)
        assertEquals(1, said.exitCode)
        assertEquals("Failed: nope (no such package)", said.text.en())

        val silent = store { ExecResult("", "", 4) }.upgrade("zlib")
        assertEquals(Outcome.Kind.Failed, silent.kind)
        assertEquals("Failed: exit 4", silent.text.en())

        val feed = store { ExecResult("", "", 2) }.refreshFeed()
        assertEquals("Failed: exit 2", feed.text.en())
        assertEquals(2, feed.exitCode)

        val lost = store { throw SshException.Disconnected() }.install("nlbwmon")
        assertEquals(Outcome.Kind.Failed, lost.kind)
        assertNull(lost.exitCode)
        assertEquals("Failed: Connection lost", lost.text.en())
    }

    @Test
    fun `refusals before anything is sent`() = runBlocking {
        val s = store { error("nothing may reach the router") }
        s.remove("dropbear").let {
            assertEquals(Outcome.Kind.Failed, it.kind)
            assertEquals(
                "Failed: dropbear is part of how the router boots and how this app reaches it. " +
                    "Removing it from a list row is not something the app will do.",
                it.text.en(),
            )
        }
        assertEquals("Failed: unsupported package name.", s.install("foo;reboot").text.en())
        assertEquals("Unsupported package name.", s.info("foo;reboot").en())
        assertEquals("Unsupported package name.", s.planRemove("foo;reboot").problem?.en())
        s.search("a;b")
        assertEquals("Search terms are letters, digits and . _ + -", s.error?.en())
    }

    @Test
    fun `info shows the manager's words, or says it has none`() = runBlocking {
        assertEquals("Package: zlib", store { ExecResult("Package: zlib\n", "", 0) }.info("zlib").en())
        assertEquals("opkg has nothing on file for zlib.", store { ExecResult("", "", 0) }.info("zlib").en())
        assertEquals("Failed: Connection lost", store { throw SshException.Disconnected() }.info("zlib").en())
    }

    @Test
    fun `cautions read as sentences`() {
        assertEquals(
            "Wi-Fi stops until a replacement is installed. If you reach this router over Wi-Fi, you lose it.",
            PackageStore.removalWarning("wpad-basic-mbedtls")?.en(),
        )
        assertEquals("The LuCI web interface loses this component.", PackageStore.removalWarning("luci-app-sqm")?.en())
    }
}
