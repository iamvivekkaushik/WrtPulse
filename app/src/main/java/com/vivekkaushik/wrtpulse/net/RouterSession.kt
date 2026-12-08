package com.vivekkaushik.wrtpulse.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the top bar and the router list render. */
sealed interface ConnectionState {
    data object Idle : ConnectionState
    data object Connecting : ConnectionState
    data class Connected(val latencyMs: Long) : ConnectionState
    data class Reconnecting(val attempt: Int, val maxAttempts: Int) : ConnectionState

    /** Host key mismatch — hard stop, routes to the interstitial. Never retried automatically. */
    data class Blocked(val reason: SshException.HostKeyChanged) : ConnectionState
    data class Failed(val error: SshException) : ConnectionState
}

/**
 * Owns one router's connection: opens it, keeps it warm, and retries with backoff. Connection
 * setup is serialised; commands run on independent SSH channels and may overlap.
 *
 * Reconnect follows the design's rule — amber is non-blocking and retries, red never does.
 */
open class RouterSession(
    val target: SshTarget,
    private val client: SshClient,
    credentials: suspend () -> SshAuth,
    private val maxAttempts: Int = 5,
    /** How long one dial may take. Short for a probe at an address that may not be up yet. */
    private val connectTimeoutMs: Long = 12_000,
) {
    private val mutex = Mutex()
    private var connection: SshConnection? = null

    /**
     * This router's change journal (#25), set by the app for the session it drives; null in demo
     * mode, for side sessions to other routers, and in tests that don't ask for one. Stores
     * write to it when they apply; the transport itself never does.
     */
    @Volatile var journal: com.vivekkaushik.wrtpulse.data.Journal? = null

    /** What every (re)connect signs in with. Replaced by [useCredentials]; read under [mutex]. */
    @Volatile private var credentials: suspend () -> SshAuth = credentials

    /**
     * The router's password changed under a live connection. The open connection carries on;
     * what changes is what a reconnect presents, which would otherwise be the old password —
     * and a link blip right after a successful change would then end in an auth failure.
     */
    fun useCredentials(credentials: suspend () -> SshAuth) {
        this.credentials = credentials
    }

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    open val isConnected: Boolean get() = connection?.isConnected == true

    /** Opens the connection, or returns the live one. Backs off between attempts. */
    suspend fun ensureConnected(): SshConnection = mutex.withLock { connectLocked() }

    private suspend fun connectLocked(): SshConnection {
        connection?.takeIf { it.isConnected }?.let { return it }
        if (_state.value is ConnectionState.Blocked) {
            throw (_state.value as ConnectionState.Blocked).reason
        }
        var attempt = 0
        var lastError: SshException
        while (true) {
            attempt++
            _state.value =
                if (attempt == 1) ConnectionState.Connecting
                else ConnectionState.Reconnecting(attempt, maxAttempts)
            try {
                val fresh = client.connect(target, credentials(), connectTimeoutMs)
                connection = fresh
                _state.value = ConnectionState.Connected(runCatching { fresh.ping() }.getOrDefault(0L))
                return fresh
            } catch (e: SshException.HostKeyChanged) {
                _state.value = ConnectionState.Blocked(e)
                throw e
            } catch (e: SshException.UnknownHostKey) {
                // First contact is a user decision, not a retry case.
                _state.value = ConnectionState.Failed(e)
                throw e
            } catch (e: SshException.AuthFailed) {
                _state.value = ConnectionState.Failed(e)
                throw e
            } catch (e: SshException) {
                lastError = e
                if (attempt >= maxAttempts) {
                    _state.value = ConnectionState.Failed(lastError)
                    throw lastError
                }
                delay(backoffMs(attempt))
            }
        }
    }

    /**
     * Runs a command on the shared connection, reconnecting once if the link dropped. A
     * command too long for one exec request travels as a script on stdin instead — dropbear
     * drops the whole connection on a request past its limit, which the client only sees as
     * a channel that closed with no exit status.
     */
    open suspend fun exec(command: String, timeoutMs: Long = 15_000): ExecResult {
        if (!fitsExec(command)) return execWithInput(STDIN_SCRIPT, command.toByteArray(), timeoutMs)
        val existing = connection?.takeIf { it.isConnected } ?: ensureConnected()
        return try {
            existing.exec(command, timeoutMs)
        } catch (e: SshException.Disconnected) {
            connection = null
            ensureConnected().exec(command, timeoutMs)
        }
    }

    /** [exec] with bytes on the command's stdin — how a file gets onto the router. */
    open suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long = 60_000): ExecResult {
        val existing = connection?.takeIf { it.isConnected } ?: ensureConnected()
        return try {
            existing.execWithInput(command, input, timeoutMs)
        } catch (e: SshException.Disconnected) {
            connection = null
            ensureConnected().execWithInput(command, input, timeoutMs)
        }
    }

    /**
     * Interactive PTY on the shared connection — the terminal screen. Like [exec], a
     * connection that turns out dead is dialled again once: a shell reopened straight after a
     * drop can otherwise land on the dying session, which still says it is connected while
     * its channels are being closed.
     */
    suspend fun openShell(cols: Int = 48, rows: Int = 30): SshShell {
        val existing = connection?.takeIf { it.isConnected } ?: ensureConnected()
        return try {
            existing.openShell(cols, rows)
        } catch (e: SshException.Disconnected) {
            connection = null
            ensureConnected().openShell(cols, rows)
        }
    }

    /** Long-lived line stream (e.g. `logread -f`) on the shared connection. */
    suspend fun streamLines(command: String): kotlinx.coroutines.flow.Flow<String> =
        (connection?.takeIf { it.isConnected } ?: ensureConnected()).stream(command)

    /**
     * Measures RTT, publishes it, and returns it — so the latency chip stays honest about
     * the live link. Returns null when there is no live connection to measure.
     */
    suspend fun refreshLatency(): Long? {
        val live = connection?.takeIf { it.isConnected } ?: return null
        return try {
            val rtt = live.ping()
            _state.value = ConnectionState.Connected(rtt)
            rtt
        } catch (e: CancellationException) {
            throw e
        } catch (_: SshException) {
            connection = null
            _state.value = ConnectionState.Reconnecting(1, maxAttempts)
            null
        }
    }

    /** After the user accepts a new key on the interstitial, the block is lifted here. */
    fun clearBlock() {
        if (_state.value is ConnectionState.Blocked) _state.value = ConnectionState.Idle
    }

    open suspend fun disconnect(): Unit = mutex.withLock {
        connection?.close()
        connection = null
        _state.value = ConnectionState.Idle
    }

    /** 0.5 s, 1 s, 2 s, 4 s, capped at 8 s — fast enough to feel live, slow enough to not hammer. */
    private fun backoffMs(attempt: Int): Long = (500L shl (attempt - 1)).coerceAtMost(8_000L)

    companion object {
        /** dropbear refuses an exec request longer than its MAX_CMD_LEN of 9000 bytes; keep clear of it. */
        const val MAX_EXEC_BYTES = 8_000

        /**
         * How a long command runs: the far shell reads the whole script off stdin first, then
         * runs it with stdin already drained, so nothing inside it can eat its own tail.
         */
        const val STDIN_SCRIPT = "sh -c \"\$(cat)\""

        fun fitsExec(command: String): Boolean = command.toByteArray().size <= MAX_EXEC_BYTES
    }
}
