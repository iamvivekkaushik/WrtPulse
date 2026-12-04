package com.vivekkaushik.wrtpulse.data

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.KeyFixtures
import com.vivekkaushik.wrtpulse.ops.KeyImport
import com.vivekkaushik.wrtpulse.ops.KeysShell
import com.vivekkaushik.wrtpulse.ops.Parsers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.util.Base64

/**
 * A router as far as SSH keys go: dropbear's authorized_keys, the key types its build takes,
 * its login policy, and whether root's password is blank.
 *
 * Logins are judged as dropbear judges them. A key gets in when a line of the file reads as it
 * the way dropbear reads one ([dropbearReads]) and its type is one the build takes. A password
 * gets in when it is root's. And with root's password blank and passwords allowed, OpenWrt's
 * dropbear lets anyone in through the `none` method, whatever they carry. Every command line,
 * stdin payload and login is recorded.
 */
internal class FakeKeyRouter(
    vararg lines: String,
    var dropbear: String = "",
    var help: String = KeyFixtures.HELP_FULL,
    var rootBlank: Boolean = false,
    var password: String? = null,
) {
    val file = lines.toMutableList()
    val execs = mutableListOf<String>()
    val inputs = mutableListOf<Pair<String, ByteArray>>()
    val logins = mutableListOf<Pair<SshTarget, SshAuth>>()
    var shells = 0

    /** dropbear turns every key away. */
    var refuseKeys = false

    /** The add answers like it ran, and writes nothing. */
    var addIsNoOp = false

    /** How long a login takes to answer, so a test can cancel its caller meanwhile. */
    var loginDelayMs = 0L

    /** New logins time out (the router stopped answering new connections). */
    var loginsTimeOut = false

    /** The read before a switch comes back empty, as from a shell that failed to run it. */
    var readFails = false

    /**
     * Runs the writes in a real sh, on [file] written out to a temp authorized_keys and read back
     * after, rather than imitating them; and the keys screen's part of the read, so its sections
     * split as a real sh prints them. Null imitates them, as most tests do.
     */
    var shell: KeysShell? = null

    /** Whether the file's last line ends in a newline. Only a real [shell] tells the difference. */
    var finalNewline = true

    val text: String get() = file.joinToString("\n")

    /** The blobs of the plain key lines, as the keys list shows them. */
    fun blobs(): List<String> = Parsers.authorizedKeys(text).map { it.blob }

    /** Every command but the read and the proof: each one could change the file. */
    val writes: List<String>
        get() = execs.filter { it != Commands.KEY_IMPORT_READ && it != Commands.KEY_PROOF }

    private fun read(): String {
        // The switch's read starts with the keys screen's. With a real sh, that part runs there,
        // since only the file's bytes show where a section ends. This machine has no uci, so
        // dropbear's policy is the fake's, after the real sh's dropbear marker.
        val keysScreen = shell?.let { sh -> put(sh); sh.run(Commands.SSH_KEYS).stdout + dropbear }
            ?: listOf(
                "${Commands.SECTION} keys", text,
                "${Commands.SECTION} perms", "-rw-------    1 root     root           412 Dec  3 05:00 ${Commands.AUTHORIZED_KEYS}",
                "${Commands.SECTION} dropbear", dropbear,
            ).joinToString("\n")
        return listOf(
            keysScreen,
            "${Commands.SECTION} types", help,
            "${Commands.SECTION} rootpw", if (rootBlank) "1" else "0",
        ).joinToString("\n")
    }

    fun run(command: String): ExecResult {
        execs += command
        return when {
            command == Commands.KEY_IMPORT_READ ->
                if (readFails) ExecResult("", "sh: out of memory", 1) else ExecResult(read(), "", 0)
            command == Commands.KEY_PROOF -> ExecResult("", "", 0)
            shell != null -> write(shell!!, command)
            command.startsWith("mkdir -p /etc/dropbear") -> {
                val (type, blob) = Regex("awk -v t='([^']+)' -v b='([^']+)'").find(command)!!.destructured
                val line = Regex("echo '([^']+)' >>").find(command)!!.groupValues[1]
                // As the add's awk decides: the blob as a whole field of a line that isn't a `#`
                // comment, nor the key's type-then-blob line out of dropbear's shape.
                val there = file.any { l ->
                    val f = l.trim().split(Regex("\\s+"))
                    val outOfShape = f.getOrNull(0) == type && f.getOrNull(1) == blob &&
                        l != "$type $blob" && !l.startsWith("$type $blob ")
                    !f[0].startsWith("#") && !outOfShape && blob in f
                }
                if (!addIsNoOp && !there) file += line
                ExecResult("", "", 0)
            }
            command.contains("grep -vxF '") -> {
                val line = Regex("grep -vxF '([^']+)'").find(command)!!.groupValues[1]
                file.removeAll { it == line }
                ExecResult("removed\n", "", 0)
            }
            command.contains("grep -vF '") -> {
                val blob = Regex("grep -vF '([^']+)'").find(command)!!.groupValues[1]
                file.removeAll { it.contains(blob) }
                ExecResult("removed\n", "", 0)
            }
            else -> ExecResult("", "sh: not expected here", 127)
        }
    }

    /** [file] written out to [sh]'s temp authorized_keys, its last line ended as [finalNewline] says. */
    private fun put(sh: KeysShell) =
        sh.file.writeText(file.joinToString("\n") + if (file.isNotEmpty() && finalNewline) "\n" else "")

    private fun write(sh: KeysShell, command: String): ExecResult {
        put(sh)
        val ran = sh.run(command)
        val after = if (sh.file.exists()) sh.file.readText() else ""
        finalNewline = after.isEmpty() || after.endsWith("\n")
        file.clear()
        if (after.isNotEmpty()) file += after.removeSuffix("\n").split("\n")
        return ran
    }

    /** OpenWrt's patch: a blank root password with passwords allowed lets `none` in. */
    private val openToAnyone: Boolean get() = rootBlank && Parsers.dropbearAuth(dropbear).passwordsAccepted

    fun admits(auth: SshAuth): Boolean = when {
        openToAnyone -> true
        auth is SshAuth.Password -> password != null && String(auth.password) == password
        auth is SshAuth.PrivateKey -> {
            val kp = KeyPair.load(JSch(), auth.pem.copyOf(), null)
            val type = kp.keyTypeString
            val blob = Base64.getEncoder().encodeToString(kp.publicKeyBlob)
            !refuseKeys && file.any { dropbearReads(it, type) == blob } && KeyImport.dropbearTypes(help)?.takes(type) != false
        }
        else -> false
    }

    companion object {
        /**
         * The blob dropbear compares on [line] for a login with a [type] key, or null when it can't
         * match there with no options (checkpubkey_line in svr-authpubkey.c). The type has to be the
         * line's first byte: with anything else there it skips spaces and tabs, takes a `#` line for
         * a comment, else reads the first word as options and wants the type right after them.
         * Then exactly one space, and the base64 runs to the next space. This fake lets no key in
         * from a line with options: every test refuses those before a login.
         */
        fun dropbearReads(line: String, type: String): String? =
            if (line.startsWith("$type ")) line.substring(type.length + 1).substringBefore(' ') else null

        /** The public blob a login presented, for asserting which key signed in. */
        fun blobOf(auth: SshAuth): String? = (auth as? SshAuth.PrivateKey)?.let {
            Base64.getEncoder().encodeToString(KeyPair.load(JSch(), it.pem.copyOf(), null).publicKeyBlob)
        }
    }
}

internal class FakeKeyConnection(private val router: FakeKeyRouter, override val target: SshTarget) : SshConnection {
    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true
        private set

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult = router.run(command)

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult {
        router.inputs += command to input.copyOf()
        return ExecResult("", "sh: not expected here", 127)
    }

    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell {
        router.shells++
        error("a key switch never needs a shell")
    }

    override fun close() {
        isConnected = false
    }
}

internal class FakeKeyClient(private val router: FakeKeyRouter) : SshClient {
    override suspend fun probeHostKey(target: SshTarget): HostKey = error("unused")

    override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection {
        router.logins += target to auth
        if (router.loginDelayMs > 0) delay(router.loginDelayMs)
        if (router.loginsTimeOut) throw SshException.Timeout("connecting to ${target.label}")
        if (!router.admits(auth)) throw SshException.AuthFailed(target)
        return FakeKeyConnection(router, target)
    }
}
