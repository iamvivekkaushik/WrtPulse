package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the firmware gates say (#18). "Failed: …" is a [Outcome.Kind.Failed]; the "Nothing to …"
 * notes are refusals that never reached the router and are not shown in red.
 */
class FirmwareStoreMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    private val session = object : RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long) = ExecResult("", "", 0)
    }

    @Test
    fun `refusals before anything is sent read as before`() = runBlocking {
        val store = FirmwareStore(session)
        listOf(
            store.runCheck() to "Failed: this router has no owut.",
            store.downloadFromUrl("not a url", null) to "Failed: that does not look like a URL.",
            store.downloadFromUrl("https://example.org/x-sysupgrade.bin", "abc") to "Failed: a sha256 is 64 hex characters.",
            store.uploadLocalImage("notes.txt", ByteArray(1)) to
                "Failed: notes.txt is not a sysupgrade image (.bin, .itb, .img or .img.gz).",
            store.uploadLocalImage("x.bin", ByteArray(0)) to "Failed: the file is empty.",
            store.dryRun() to "Failed: nothing downloaded yet.",
            store.flash() to "Failed: nothing downloaded yet.",
        ).forEach { (outcome, words) ->
            assertEquals(Outcome.Kind.Failed, outcome.kind)
            assertEquals(words, outcome.text.en())
        }
    }

    @Test
    fun `nothing to discard or reinstall is a note, not a failure`() = runBlocking {
        val store = FirmwareStore(session)
        assertEquals(Outcome.Kind.NotSent, store.discardImage().kind)
        assertEquals("Nothing to discard.", store.discardImage().text.en())
        assertEquals(Outcome.Kind.NotSent, store.reinstallPackages().kind)
        assertEquals("Nothing to reinstall.", store.reinstallPackages().text.en())
    }

    @Test
    fun `the red zone's optional clause is a sentence of its own`() {
        val wiped = FirmwareStore.flashWarnings(false, null, "192.168.2.1").map { it.text.en() }
        assertEquals(
            "Discarding settings resets the LAN address to 192.168.1.1, so the saved entry for 192.168.2.1 " +
                "stops working — you will have to add this router again at its new address.",
            wiped[3],
        )
        val noHost = FirmwareStore.flashWarnings(false, null, null).map { it.text.en() }
        assertEquals(
            "Discarding settings resets the LAN address to 192.168.1.1 — you will have to add this router " +
                "again at its new address.",
            noHost[3],
        )
    }
}
