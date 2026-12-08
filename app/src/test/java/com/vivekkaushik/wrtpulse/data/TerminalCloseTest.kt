package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.net.shellOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Closing a tab whose shell sits idle hangs that shell up, with the shell read the way the
 * SSH layer reads one: a blocking read on a pipe, on IO, under a collector on the tabs' own
 * thread (the main thread in the app). A read the cancel couldn't end held the collector, so
 * the shell was only closed when it next printed.
 */
class TerminalCloseTest {

    /** A shell whose output is the SSH layer's own read loop over a pipe the test prints into. */
    private class PipeShell : SshShell {
        private val router = PipedOutputStream()
        private val pty = PipedInputStream(router)

        @Volatile var closed = false
            private set

        override val output: Flow<String> = shellOutput(pty, exited = { false }).flowOn(Dispatchers.IO)

        fun print(text: String) {
            router.write(text.toByteArray())
            router.flush()
        }

        override suspend fun write(text: String) = Unit
        override suspend fun resize(cols: Int, rows: Int) = Unit
        override fun close() {
            closed = true
        }
    }

    private class PipeShellClient : SshClient {
        val shells = CopyOnWriteArrayList<PipeShell>()
        override suspend fun probeHostKey(target: SshTarget): HostKey = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            object : SshConnection {
                override val target = target
                override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
                override val isConnected = true
                override suspend fun exec(command: String, timeoutMs: Long): ExecResult = error("unused")
                override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult =
                    error("unused")
                override suspend fun ping(): Long = 1
                override fun stream(command: String): Flow<String> = emptyFlow()
                override suspend fun openShell(cols: Int, rows: Int): SshShell = PipeShell().also { shells += it }
                override fun close() = Unit
            }
    }

    private suspend fun waitFor(what: String, test: suspend () -> Boolean) {
        withTimeoutOrNull(5_000) { while (!test()) delay(20) } ?: fail("timed out waiting for $what")
    }

    @Test
    fun `closing a tab whose shell sits idle hangs that shell up`() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + main)
        try {
            val client = PipeShellClient()
            val session = RouterSession(SshTarget("192.168.1.1"), client, { SshAuth.Password("x".toCharArray()) })
            val sessions = withContext(main) { TerminalSessions(session, scope).apply { open(); open() } }
            waitFor("two shells") { client.shells.size == 2 }
            client.shells.forEach { it.print("BusyBox v1.36.1\r\nroot@OpenWrt:~# ") }
            waitFor("both tabs live") {
                withContext(main) { sessions.tabs.all { it.connected && it.promptLine() != null } }
            }

            // The second tab's shell has printed all it will: its read waits on an idle pipe.
            withContext(main) { sessions.close(1) }
            waitFor("the closed tab's shell hung up") { client.shells[1].closed }
            assertFalse("the other tab's shell was hung up too", client.shells[0].closed)
        } finally {
            scope.cancel()
            main.close()
        }
    }
}
