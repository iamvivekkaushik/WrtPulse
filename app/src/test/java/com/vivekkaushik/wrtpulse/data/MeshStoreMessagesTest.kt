package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.MeshProfile
import com.vivekkaushik.wrtpulse.ops.MeshSsid
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What the mesh store reports (#18): the restore's [Outcome] kind says whether it worked, and
 * every message is checked word for word through the English resources.
 */
class MeshStoreMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    /** Answers [command] with [stdout] and every other command (the re-read included) with nothing. */
    private inner class Scripted(private val command: String, private val stdout: String) :
        RouterSession(SshTarget("192.168.0.1", identity = "primary-uuid"), unusedClient, { error("unused") }) {
        val execs = mutableListOf<String>()
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
            execs += command
            return if (command == this.command) ExecResult(stdout, "", 0) else ExecResult("", "", 0)
        }
    }

    @Test
    fun `the restore reports done, a missing snapshot, or a refused archive`() = runBlocking {
        val done = MeshStore(Scripted(Commands.NODE_RESTORE_SNAPSHOT, "restored\n")).restoreOnRouterSnapshot()
        assertEquals(Outcome.Kind.Done, done.kind)
        assertEquals("Restored. The router is rebooting.", done.text.en())

        val absent = MeshStore(Scripted(Commands.NODE_RESTORE_SNAPSHOT, "absent\n")).restoreOnRouterSnapshot()
        assertEquals(Outcome.Kind.Failed, absent.kind)
        assertEquals("Failed: the router holds no pre-mesh snapshot.", absent.text.en())

        val refused = MeshStore(Scripted(Commands.NODE_RESTORE_SNAPSHOT, "")).restoreOnRouterSnapshot()
        assertEquals(Outcome.Kind.Failed, refused.kind)
        assertEquals("Failed: sysupgrade -r refused the archive. Nothing was rebooted.", refused.text.en())
    }

    @Test
    fun `a held socket with a cable still in it says so`() = runBlocking {
        val s = MeshStore(Scripted(Commands.SETUP_RELEASE, "still-cabled\n"))
        s.releaseSetupPort()
        assertEquals("Something is still plugged into that socket. Unplug it, then release.", s.setupNotice?.en())
        val released = MeshStore(Scripted(Commands.SETUP_RELEASE, "released\n"))
        released.releaseSetupPort()
        assertNull(released.setupNotice)
    }

    @Test
    fun `a push counts the nodes it reached and the ones it could not`() = runBlocking {
        val s = MeshStore(Scripted("none", ""))
        s.pushNodes({ null }, profileToPush = profile(), all = true)
        assertEquals("Wi-Fi pushed to 0 nodes.", s.syncNotice?.en())

        s.nodeEntities = listOf(node("Bedroom"))
        s.pushNodes({ null }, profileToPush = profile(), all = true)
        assertEquals("Pushed to 0, could not reach 1.", s.syncNotice?.en())
    }

    private fun profile() = MeshProfile(
        primaryIdentity = "primary-uuid", primaryName = "Attic", primaryIp = "192.168.0.1", prefix = 24,
        poolStart = 100, poolLimit = 150, ssids = listOf(MeshSsid("5G", "Casa", "psk2", "secret123", false)),
        radios = emptyList(), meshId = null, meshKey = null, meshBand = null, taken = emptyList(),
        primaryMacs = emptyList(), capturedEpoch = 0,
    )

    private fun node(name: String) = RouterEntity(
        id = 7, name = name, host = "192.168.0.2", port = 22, username = "root", model = "", summary = "",
        credential = null, lastSeenEpoch = 0, identity = "node-$name",
        meshPrimary = "primary-uuid", meshBackhaul = "wireless", meshMac = null,
    )
}
