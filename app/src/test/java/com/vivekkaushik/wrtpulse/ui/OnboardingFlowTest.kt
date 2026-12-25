package com.vivekkaushik.wrtpulse.ui

import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.HostKeyStore
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.net.WrtRuntime
import com.vivekkaushik.wrtpulse.text.en
import com.vivekkaushik.wrtpulse.ui.screens.OnboardingFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch

/** Another router is picked from the list while the first one is still being dialled. */
class OnboardingFlowTest {

    @get:Rule val tmp = TemporaryFolder()

    private val key = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    private val first = saved("first", "192.168.1.1")
    private val second = saved("second", "192.168.2.1")

    /** A dial blocks its thread until its router answers, as JSch's does: a cancel can't interrupt it. */
    private val answers = mapOf(first.host to CountDownLatch(1), second.host to CountDownLatch(1))
    private var unreachable: String? = null
    private var board = ExecResult("{}", "", 0)
    private val dials = mutableListOf<String>()
    private val signIns = mutableListOf<Pair<String, String>>()
    private val connected = mutableListOf<String>()

    private val client = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget): HostKey {
            dials += target.host
            return withContext(Dispatchers.IO) {
                answers.getValue(target.host).await()
                if (target.host == unreachable) throw SshException.Unreachable(target, null)
                key
            }
        }
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection {
            val password = (auth as SshAuth.Password).password
            signIns += target.host to password.concatToString()
            return Connection(target)
        }
    }

    private inner class Connection(override val target: SshTarget) : SshConnection {
        override val hostKey = key
        override val isConnected = true
        override suspend fun exec(command: String, timeoutMs: Long) = board
        override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = error("unused")
        override suspend fun ping(): Long = 1
        override fun stream(command: String): Flow<String> = emptyFlow()
        override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
        override fun close() {}
    }

    @After fun tearDown() { WrtRuntime.session = null }

    @Test
    fun `the router picked last is the one connected, on its own password`() = runBlocking {
        val flow = flow()
        pick(flow, first)
        pick(flow, second)
        // Tapped again: it is already being dialled.
        pick(flow, second)
        answers.values.forEach { it.countDown() }
        settle()
        assertEquals(listOf(first.host, second.host), dials)
        assertEquals(listOf(second.host to "second-password"), signIns)
        assertEquals(listOf("second"), connected)
        assertEquals("second", WrtRuntime.session?.target?.identity)
    }

    @Test
    fun `the router given up on does not report its failure on the next one`() = runBlocking {
        val flow = flow()
        unreachable = first.host
        pick(flow, first)
        val abandoned = coroutineContext.job.children.toList()
        pick(flow, second)
        answers.getValue(first.host).countDown()
        withTimeout(5_000) { abandoned.joinAll() }
        assertNull(flow.error)
        assertTrue(flow.busy)
        answers.getValue(second.host).countDown()
        settle()
        assertEquals(listOf("second"), connected)
    }

    @Test
    fun `a router whose board can't be read is not connected`() = runBlocking {
        val flow = flow()
        answers.getValue(first.host).countDown()
        mapOf(
            ExecResult("", "", 0) to "Signed in, but a setup command failed: exit 0",
            ExecResult("{\"model\":\n", "", 0) to "Signed in, but a setup command failed: {\"model\":",
            ExecResult("{\"model\":\n", "", -1) to "The connection dropped while setting up.",
            ExecResult("", "ash: ubus: not found", 127) to "Signed in, but a setup command failed: ash: ubus: not found",
        ).forEach { (reply, words) ->
            board = reply
            pick(flow, first)
            settle()
            assertEquals(words, flow.error?.en())
        }
        assertEquals(emptyList<String>(), connected)
        // Set just before the router is saved, so nothing was saved either.
        assertNull(WrtRuntime.session)
    }

    private fun CoroutineScope.flow(): OnboardingFlow {
        val file = tmp.newFile()
        val hostKeys = HostKeyStore(file)
        hostKeys.trust(first.sshTarget, key)
        hostKeys.trust(second.sshTarget, key)
        return OnboardingFlow(this, client, hostKeys)
    }

    /** What a tap on the list does, up to the dial being under way. */
    private suspend fun pick(flow: OnboardingFlow, router: RouterEntity) {
        flow.startSaved(router)
        flow.password = "${router.name}-password"
        flow.connect(onFirstContact = {}, onConnected = { connected += router.name }, onKeyChanged = {}, save = false)
        yield()
    }

    private suspend fun CoroutineScope.settle() {
        val attempts = coroutineContext.job.children.toList()
        withTimeout(5_000) { attempts.joinAll() }
    }

    private fun saved(name: String, host: String) = RouterEntity(
        name = name, host = host, port = 22, username = "root", model = "", summary = "",
        credential = null, lastSeenEpoch = 0, identity = name,
    )
}
