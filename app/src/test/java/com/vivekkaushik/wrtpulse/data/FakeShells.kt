package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow

/** A PTY as far as the terminal sees one: what was written to it, and output the test pushes. */
internal class FakeShell : SshShell {
    val written = mutableListOf<String>()
    private val out = Channel<String>(Channel.UNLIMITED)
    override val output: Flow<String> = out.receiveAsFlow()

    /** Writes fail, as they do once the pipe to a dead channel has closed. */
    var failWrites = false

    override suspend fun write(text: String) {
        if (failWrites) throw SshException.Disconnected()
        written += text
    }
    override suspend fun resize(cols: Int, rows: Int) = Unit

    /** Whether the terminal hung up. */
    var closed = false
        private set

    /**
     * The terminal hangs up. As with JSch, the channel then closes with no exit status, so
     * output still running ends the way a dropped connection's does.
     */
    override fun close() {
        closed = true
        out.close(SshException.Disconnected())
    }

    /** The shell exits: `exit`, or killed on the router. */
    fun exit() {
        out.close()
    }

    /** The connection under the shell goes, the way it does when Android cuts a backgrounded app off. */
    fun drop() {
        out.close(SshException.Disconnected())
    }

    /** The router prints [text]. */
    fun print(text: String) {
        out.trySend(text)
    }
}

/**
 * Every shell the terminal opens is a fresh [FakeShell], kept in [shells] in order. While
 * [refuse] is set, no shell can be had: the router can't be reached. [staleShells] shell
 * opens fail on a connection that still says it is connected, the way a dying JSch session
 * does while it closes its channels. [connects] counts the connections dialled.
 */
internal class ShellOnlyClient : SshClient {
    val shells = mutableListOf<FakeShell>()
    var refuse = false
    var staleShells = 0
    var connects = 0
    override suspend fun probeHostKey(target: SshTarget): HostKey = error("unused")
    override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
        object : SshConnection {
            init {
                connects++
            }
            override val target = target
            override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
            override val isConnected = true
            override suspend fun exec(command: String, timeoutMs: Long): ExecResult = error("no exec in a shell test")
            override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult =
                error("no exec in a shell test")
            override suspend fun ping(): Long = 1
            override fun stream(command: String): Flow<String> = emptyFlow()
            override suspend fun openShell(cols: Int, rows: Int): SshShell {
                if (refuse) throw SshException.Disconnected()
                if (staleShells > 0) {
                    staleShells--
                    throw SshException.Disconnected()
                }
                return FakeShell().also { shells += it }
            }
            override fun close() = Unit
        }
}
