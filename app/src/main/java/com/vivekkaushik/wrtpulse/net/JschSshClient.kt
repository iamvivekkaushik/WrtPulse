package com.vivekkaushik.wrtpulse.net

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import com.jcraft.jsch.HostKey as JschHostKey
import com.jcraft.jsch.HostKeyRepository as JschHostKeyRepository

/**
 * JSch-backed transport (mwiede fork).
 *
 * Host keys are checked inside the key exchange through a custom [JschHostKeyRepository]:
 * an unknown or changed key fails the handshake *before* JSch reaches the auth phase, so a
 * password is never put on the wire to a router we don't recognise.
 */
class JschSshClient(
    private val hostKeys: HostKeyStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SshClient {

    override suspend fun probeHostKey(target: SshTarget): HostKey = withContext(io) {
        val captor = CapturingRepository(alwaysReject = true)
        val session = newSession(target, captor).second
        try {
            session.connect(PROBE_TIMEOUT_MS)
            // A server with no host key check would land here; hang up and report what we saw.
            captor.presented ?: error("no host key presented by ${target.label}")
        } catch (e: JSchException) {
            captor.presented ?: throw e.toSshException(target)
        } finally {
            runCatching { session.disconnect() }
        }
    }

    override suspend fun connect(
        target: SshTarget,
        auth: SshAuth,
        connectTimeoutMs: Long,
    ): SshConnection {
        var connected: Session? = null
        try {
            return withContext(io) {
                val captor = CapturingRepository(alwaysReject = false, store = hostKeys, target = target)
                val (jsch, session) = newSession(target, captor)
                when (auth) {
                    is SshAuth.Password -> {
                        val plain = String(auth.password)
                        session.setPassword(plain)
                        session.userInfo = PasswordUserInfo(plain)
                    }
                    is SshAuth.PrivateKey -> jsch.addIdentity(
                        target.label,
                        auth.pem,
                        null,
                        auth.passphrase?.let { String(it).toByteArray() },
                    )
                }
                try {
                    session.connect(connectTimeoutMs.toInt())
                } catch (e: JSchException) {
                    runCatching { session.disconnect() }
                    captor.rejection?.let { throw it }
                    throw e.toSshException(target)
                }
                connected = session
                val key = captor.presented
                    ?: error("connected to ${target.label} without a host key")
                JschConnection(target, key, session, io)
            }
        } catch (e: CancellationException) {
            // Cancelled while it dialled — a tab closed while its reopen dialled, a poll left
            // with the app. The connect can't be interrupted, and a session it made is dropped
            // on the way back to the caller: hang it up, or it stays signed in on the router,
            // kept alive by its keepalive thread, with nothing left that could close it.
            connected?.let { session -> CoroutineScope(io).launch { runCatching { session.disconnect() } } }
            throw e
        }
    }

    private fun newSession(target: SshTarget, repo: JschHostKeyRepository): Pair<JSch, Session> {
        val jsch = JSch()
        jsch.hostKeyRepository = repo
        val session = jsch.getSession(target.username, target.host, target.port).apply {
            setConfig("PreferredAuthentications", "publickey,keyboard-interactive,password")
            setServerAliveInterval(15_000)
            setServerAliveCountMax(3)
        }
        return jsch to session
    }

    private companion object {
        const val PROBE_TIMEOUT_MS = 8_000
    }
}

/**
 * Sees the server key during KEX. In probe mode it always rejects (so authentication never
 * runs); otherwise it defers to [HostKeyStore] and records why it said no.
 */
private class CapturingRepository(
    private val alwaysReject: Boolean,
    private val store: HostKeyStore? = null,
    private val target: SshTarget? = null,
) : JschHostKeyRepository {

    @Volatile var presented: HostKey? = null
    @Volatile var rejection: SshException? = null

    override fun check(host: String?, key: ByteArray?): Int {
        val raw = key ?: return JschHostKeyRepository.NOT_INCLUDED
        val seen = HostKey(
            type = runCatching { JschHostKey(host, raw).type }.getOrDefault("ssh-unknown"),
            base64 = Base64.getEncoder().encodeToString(raw),
            sha256Fingerprint = HostKeyStore.fingerprint(raw),
        )
        presented = seen
        if (alwaysReject) return JschHostKeyRepository.NOT_INCLUDED

        val t = target ?: return JschHostKeyRepository.NOT_INCLUDED
        val saved = store?.saved(t, seen.type)
        return when {
            saved == null -> {
                rejection = SshException.UnknownHostKey(t, seen)
                JschHostKeyRepository.NOT_INCLUDED
            }
            saved.base64 != seen.base64 -> {
                rejection = SshException.HostKeyChanged(t, saved, seen)
                JschHostKeyRepository.CHANGED
            }
            else -> JschHostKeyRepository.OK
        }
    }

    // Trust is granted explicitly through HostKeyStore, never as a side effect of connecting.
    override fun add(hostkey: JschHostKey?, ui: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID(): String = "wrtpulse"
    override fun getHostKey(): Array<JschHostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<JschHostKey> = emptyArray()
}

/** Answers dropbear's keyboard-interactive prompt with the same password. */
private class PasswordUserInfo(private val password: String) : UserInfo, UIKeyboardInteractive {
    override fun getPassphrase(): String? = null
    override fun getPassword(): String = password
    override fun promptPassword(message: String?) = true
    override fun promptPassphrase(message: String?) = false
    override fun promptYesNo(message: String?) = false
    override fun showMessage(message: String?) = Unit
    override fun promptKeyboardInteractive(
        destination: String?,
        name: String?,
        instruction: String?,
        prompt: Array<out String>?,
        echo: BooleanArray?,
    ): Array<String>? = prompt?.map { password }?.toTypedArray()
}

private fun JSchException.toSshException(target: SshTarget): SshException {
    val text = message.orEmpty()
    return when {
        cause is UnknownHostException || cause is NoRouteToHostException ->
            SshException.Unreachable(target, this)
        cause is SocketTimeoutException || text.contains("timeout", true) ->
            SshException.Timeout.connecting(target)
        text.contains("Auth fail", true) || text.contains("Auth cancel", true) ||
            text.contains("USERAUTH", true) -> SshException.AuthFailed(target, this)
        text.contains("connection is closed", true) -> SshException.Disconnected(this)
        cause != null -> SshException.Unreachable(target, this)
        else -> SshException.Disconnected(this)
    }
}

private class JschConnection(
    override val target: SshTarget,
    override val hostKey: HostKey,
    private val session: Session,
    private val io: CoroutineDispatcher,
) : SshConnection {

    override val isConnected: Boolean get() = session.isConnected

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult = run(command, null, timeoutMs)

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult =
        run(command, input, timeoutMs)

    private suspend fun run(command: String, input: ByteArray?, timeoutMs: Long): ExecResult = withContext(io) {
        if (!session.isConnected) throw SshException.Disconnected()
        val channel = session.openChannel("exec") as ChannelExec
        val stderr = ByteArrayOutputStream()
        try {
            channel.setCommand(command)
            channel.setErrStream(stderr)
            // JSch pumps the stream to the remote stdin on its own thread and sends EOF when
            // it runs dry — which is what lets a `cat > file` on the far end finish.
            if (input != null) channel.setInputStream(ByteArrayInputStream(input))
            val stdout = channel.inputStream
            channel.connect(timeoutMs.toInt())
            val out = stdout.readBytes().toString(Charsets.UTF_8)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (!channel.isClosed) {
                if (System.currentTimeMillis() > deadline) throw SshException.Timeout(command)
                Thread.sleep(5)
            }
            ExecResult(out, stderr.toString(Charsets.UTF_8.name()), channel.exitStatus)
        } catch (e: JSchException) {
            throw e.toSshException(target)
        } finally {
            runCatching { channel.disconnect() }
        }
    }

    override suspend fun ping(): Long {
        val started = System.nanoTime()
        exec(":", timeoutMs = 5_000)
        return (System.nanoTime() - started) / 1_000_000
    }

    override fun stream(command: String): Flow<String> = flow {
        if (!session.isConnected) throw SshException.Disconnected()
        val channel = session.openChannel("exec") as ChannelExec
        try {
            channel.setCommand(command)
            // Call the getter before connecting: JSch builds the pipe on first use.
            val input = channel.inputStream
            channel.connect(10_000)
            emitAll(lineOutput(input))
        } catch (e: JSchException) {
            throw e.toSshException(target)
        } finally {
            runCatching { channel.disconnect() }
        }
    }.flowOn(io)

    /**
     * Fails only with an [SshException], as [exec] and [stream] do: the terminal now opens a
     * shell on its own after a drop and on every return to the app, which is when a channel
     * open is most likely to time out on a dying session.
     */
    override suspend fun openShell(cols: Int, rows: Int): SshShell {
        var shell: SshShell? = null
        try {
            return withContext(io) {
                if (!session.isConnected) throw SshException.Disconnected()
                var channel: ChannelShell? = null
                try {
                    val opened = session.openChannel("shell") as ChannelShell
                    channel = opened
                    opened.setPtyType("xterm-256color", cols, rows, 0, 0)
                    // local -> remote keystrokes
                    val toShell = PipedOutputStream()
                    opened.setInputStream(PipedInputStream(toShell, 8 * 1024))
                    // remote -> local output (call the getter once; JSch builds the pipe on first use)
                    val fromShell = opened.getInputStream()
                    opened.connect(10_000)
                    JschShell(opened, toShell, fromShell, io).also { shell = it }
                } catch (e: JSchException) {
                    runCatching { channel?.disconnect() }
                    throw e.toSshException(target)
                } catch (e: IOException) {
                    runCatching { channel?.disconnect() }
                    throw SshException.Disconnected(e)
                }
            }
        } catch (e: CancellationException) {
            // Cancelled while the shell came up — its tab was closed while it opened. The
            // channel connect can't be interrupted, and a shell opened by then is dropped on the
            // way back to the caller: hang it up rather than leave it running on the router.
            shell?.close()
            throw e
        }
    }

    override fun close() {
        runCatching { session.disconnect() }
    }
}

private class JschShell(
    private val channel: ChannelShell,
    private val toShell: PipedOutputStream,
    fromShell: java.io.InputStream,
    private val io: CoroutineDispatcher,
) : SshShell {

    /** How the output ends, and how a cancel ends it early: see [shellOutput]. */
    override val output: Flow<String> = shellOutput(fromShell, ::exited).flowOn(io)

    private val closed = AtomicBoolean(false)

    /**
     * Whether the output ended because the shell exited. The server reports how it ended — an
     * exit status, or the signal that killed it (`kill -9 $$`) — before it closes the channel,
     * but may send it after the end of output, so the close is waited for. A connection that
     * dropped closes the channel at once, with neither.
     */
    private fun exited(): Boolean {
        val deadline = System.currentTimeMillis() + CLOSE_WAIT_MS
        while (!channel.isClosed && System.currentTimeMillis() < deadline) Thread.sleep(10)
        return channel.exitStatus >= 0 || channel.exitSignal != null
    }

    override suspend fun write(text: String) = withContext(io) {
        try {
            toShell.write(text.toByteArray(Charsets.UTF_8))
            toShell.flush()
        } catch (e: IOException) {
            throw SshException.Disconnected(e)
        }
    }

    override suspend fun resize(cols: Int, rows: Int) = withContext(io) {
        channel.setPtySize(cols, rows, 0, 0)
    }

    /**
     * Hangs up, from any thread. The channel's close goes out on [io]: JSch writes it to the
     * socket on the calling thread, and the terminal closes its shells on the main thread,
     * where Android refuses network I/O. JSch would swallow that refusal and forget the
     * channel anyway, so the router would never hear of the close and keep the shell and its
     * pty running until the whole connection ended.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { toShell.close() }
        CoroutineScope(io).launch { runCatching { channel.disconnect() } }
    }

    private companion object {
        /** How long a shell that ended may take to report its exit status and close. */
        const val CLOSE_WAIT_MS = 2_000L
    }
}
