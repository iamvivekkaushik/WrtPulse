package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * A router as far as root's password goes: root's /etc/shadow field, what a password login
 * has to present, dropbear's policy, and a busybox-like `passwd` that reads its two answers
 * off stdin. It records every command line, every stdin payload, every login and every shell,
 * so a test can say where the password went and where it did not.
 */
internal class FakeRootRouter(
    /** Root's second field in /etc/shadow; empty is no password. */
    var hash: String = "",
    /** What a password login as root must present. */
    var password: String = "",
    var dropbear: String = "",
    var keys: Int = 0,
) {
    /** passwd's exit code and stderr when it should refuse. Zero runs it normally. */
    var passwdExit = 0
    var passwdStderr = ""

    /** False: passwd says it changed the password but leaves /etc/shadow as it was. */
    var passwdWrites = true

    /** A passwd that prints what it read — busybox does not; the app must cope anyway. */
    var echoStdin = false

    /** The connection drops while passwd runs — after it has written, as a slow link would. */
    var dropDuringPasswd = false

    /** Password logins are refused even with the right password, as a misbehaving router might. */
    var refusePasswordLogins = false

    /** How long a password login takes to answer, so a test can cancel the caller mid-change. */
    var passwordLoginDelayMs = 0L

    /** Password logins time out (the router stopped answering new connections). Keys are unaffected. */
    var passwordLoginsTimeOut = false

    val execs = mutableListOf<String>()
    val inputs = mutableListOf<Pair<String, ByteArray>>()
    val logins = mutableListOf<Pair<SshTarget, SshAuth>>()
    var shells = 0
    private var changes = 0

    fun read(): String = listOf(
        "${Commands.SECTION} shadow",
        "root:$hash:20000:0:99999:7:::",
        "${Commands.SECTION} passwd",
        "root:x:0:0:root:/root:/bin/ash",
        "${Commands.SECTION} tool",
        "/bin/passwd",
        "/bin/busybox",
        "${Commands.SECTION} dropbear",
        dropbear,
        "${Commands.SECTION} keys",
        "$keys",
    ).joinToString("\n")

    fun passwd(stdin: ByteArray): ExecResult {
        val read = String(stdin, Charsets.UTF_8)
        val answers = read.split("\n")
        val stdout = "Changing password for root\nNew password: \nRetype password: \n"
        val echo = if (echoStdin) read else ""
        if (passwdExit != 0) return ExecResult(stdout + echo, passwdStderr + echo, passwdExit)
        if (answers.size < 2 || answers[0] != answers[1]) {
            return ExecResult(stdout + echo, "passwd: password for root is unchanged$echo", 1)
        }
        if (passwdWrites) {
            hash = "\$1\$salt${changes++}\$" + Integer.toHexString(answers[0].hashCode())
            password = answers[0]
        }
        return ExecResult(stdout + "passwd: password for root changed by root\n" + echo, "", 0)
    }

    /** The passwords every password login presented, in order. */
    val passwordLogins: List<String>
        get() = logins.mapNotNull { (_, auth) -> (auth as? SshAuth.Password)?.let { String(it.password) } }
}

internal class FakeRootConnection(
    private val router: FakeRootRouter,
    override val target: SshTarget,
) : SshConnection {
    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true
        private set

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        router.execs += command
        return if (command == Commands.ROOT_PASSWORD_READ) ExecResult(router.read(), "", 0) else ExecResult("", "", 0)
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult {
        router.inputs += command to input.copyOf()
        if (command != Commands.PASSWD_ROOT) return ExecResult("", "sh: not found", 127)
        val result = router.passwd(input)
        if (router.dropDuringPasswd) {
            router.dropDuringPasswd = false
            isConnected = false
            throw SshException.Disconnected()
        }
        return result
    }

    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell {
        router.shells++
        error("a password change never needs a shell")
    }

    override fun close() {
        isConnected = false
    }
}

internal class FakeRootClient(private val router: FakeRootRouter) : SshClient {
    override suspend fun probeHostKey(target: SshTarget): HostKey = error("unused")

    override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection {
        router.logins += target to auth
        if (auth is SshAuth.Password) {
            if (router.passwordLoginDelayMs > 0) delay(router.passwordLoginDelayMs)
            if (router.passwordLoginsTimeOut) throw SshException.Timeout("connecting to ${target.label}")
            if (router.refusePasswordLogins || String(auth.password) != router.password) {
                throw SshException.AuthFailed(target)
            }
        }
        return FakeRootConnection(router, target)
    }
}
