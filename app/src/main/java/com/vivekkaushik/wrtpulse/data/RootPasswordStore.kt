package com.vivekkaushik.wrtpulse.data

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.RootNudgeLedger
import com.vivekkaushik.wrtpulse.ops.RootPassword
import com.vivekkaushik.wrtpulse.ops.RootPasswordInfo
import com.vivekkaushik.wrtpulse.ops.RootPasswordStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * How a password change ended. None of these carries the password, so printing one — into a
 * log, a bug report, a screenshot of the screen — cannot leak it.
 */
sealed interface PasswordChange {
    /**
     * passwd took it and the router proved it. [byLogin]: a fresh SSH login as root with the
     * new password worked. False only where dropbear refuses root password logins, so the
     * re-read of /etc/shadow is all the proof there can be.
     */
    data class Verified(val byLogin: Boolean, val savedLoginUpdated: Boolean) : PasswordChange

    /**
     * passwd ran, but nothing has proved the new password. The saved login was left alone and
     * this session is still signed in. [canRetry]: the login could not be tried at all (the
     * router did not answer), so trying again is worth it; a refusal is not.
     */
    data class Unproven(val message: String, val canRetry: Boolean) : PasswordChange

    /** Nothing changed on the router: passwd refused it, or never ran. */
    data class Failed(val message: String) : PasswordChange
}

/**
 * Root's password on one router: whether it has one, and setting it.
 *
 * The order of a change is the point of this class. passwd runs with the password on its
 * stdin; /etc/shadow is re-read to see that root's entry really moved; a second, fresh SSH
 * login as root with the new password proves it; and only then is anything the app keeps
 * touched — the live session's reconnect credentials and the saved login, and those only for
 * a router the app signs in to with a password. Anything short of the fresh login leaves the
 * saved login as it was and says so.
 */
class RootPasswordStore(
    private val session: RouterSession,
    /** For the fresh login. A new connection on the same pinned identity, never the live one. */
    private val client: SshClient,
    /** The app signs in to this router with its own key, so its saved login never changes here. */
    val signsInWithKey: Boolean,
    /**
     * The fresh login proved the new password on a router the app signs in to with a
     * password: seal it into the saved row. True once it is saved.
     */
    private val saveLogin: suspend (CharArray) -> Boolean = { false },
) {
    var info by mutableStateOf<RootPasswordInfo?>(null); private set
    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    /** How the last change ended, for the screen; null before one, or once dismissed. */
    var outcome by mutableStateOf<PasswordChange?>(null); private set

    /** Kept only while a change is unproven, so "Check again" need not ask for it twice. */
    private var pending: CharArray? = null

    val status: RootPasswordStatus? get() = info?.status

    /** For tests: whether a copy of the password is still held. */
    internal val holdingPassword: Boolean get() = pending != null

    /** Reads root's entry, passwd and dropbear's policy. Null when the router did not answer. */
    suspend fun load(): RootPasswordInfo? {
        loading = true
        return try {
            val out = session.exec(Commands.ROOT_PASSWORD_READ, timeoutMs = 20_000)
            val parsed = RootPassword.parse(Parsers.sections(out.stdout))
            info = parsed
            error = null
            loaded = true
            parsed
        } catch (e: CancellationException) {
            throw e
        } catch (e: SshException) {
            error = "Couldn't read root's entry: ${e.message}"
            null
        } finally {
            loading = false
        }
    }

    /**
     * Sets root's password to [password]. The caller keeps its own copy; this one is wiped
     * once the change is proved or has failed.
     */
    suspend fun change(password: CharArray): PasswordChange {
        RootPassword.problem(java.nio.CharBuffer.wrap(password), java.nio.CharBuffer.wrap(password))
            ?.let { return finish(PasswordChange.Failed(it), null) }
        if (busy) return PasswordChange.Failed("A change is already running.")
        busy = true
        forget()
        val secret = password.copyOf()
        // From here on the change runs to its end even if the screen that asked is closed:
        // stopping between passwd and the fresh login would leave a password-auth router's
        // session reconnecting with the old password, and the user not told either way.
        return withContext(NonCancellable) {
            try {
                runChange(secret)
            } finally {
                busy = false
            }
        }
    }

    private suspend fun runChange(secret: CharArray): PasswordChange {
        // Read fresh rather than trusting the screen's copy: the comparison after passwd is
        // only as good as this.
        val before = load() ?: info
        var ran: ExecResult? = null
        var lost: SshException? = null
        val stdin = Commands.passwdStdin(secret)
        // The journal (#25) is told the command and the verdict, never the password: it goes on
        // stdin, and every message this store writes is scrubbed of it already.
        // Not closeOnCancel: the change runs NonCancellable to its end and closes it there.
        journal = session.journal?.begin(
            JournalArea.System, "System › Root password", "Change root password",
            commands = listOf("${Commands.PASSWD_ROOT}   # the new password on stdin, never on a command line"),
        )
        try {
            ran = session.execWithInput(Commands.PASSWD_ROOT, stdin, timeoutMs = 30_000)
        } catch (e: SshException) {
            // The link may have dropped after passwd had already written; the re-read and
            // the fresh login below decide, not this.
            lost = e
        } finally {
            stdin.fill(0)
        }
        val after = load()
        // Null when the re-read failed: whether root's entry moved is not known yet.
        val moved: Boolean? = after?.let {
            it.status == RootPasswordStatus.SET && it.account.fingerprint != before?.account?.fingerprint
        }
        if (moved == false) {
            val why = when {
                lost != null -> "The connection dropped before passwd answered, and root's entry did not change: ${lost.message}"
                ran != null && !ran.ok -> "passwd refused it: ${said(ran)}"
                else -> "passwd exited cleanly, but root's entry in ${after?.account?.source ?: "/etc/shadow"} did not change."
            }
            return finish(PasswordChange.Failed(RootPassword.scrub(why, secret)), secret)
        }
        return finish(verify(secret, moved), secret, moved)
    }

    /** The router did not answer the fresh login last time: try it again with the same password. */
    suspend fun checkAgain(): PasswordChange {
        val secret = pending?.copyOf() ?: return PasswordChange.Failed("Type the new password again.")
        if (busy) return PasswordChange.Failed("A check is already running.")
        busy = true
        return withContext(NonCancellable) {
            try {
                val after = load()
                finish(verify(secret, after?.let { it.status == RootPasswordStatus.SET }), secret)
            } finally {
                busy = false
            }
        }
    }

    /** The screen was left, or the user dismissed the result: drop any copy still held. */
    fun forget() {
        pending?.fill('\u0000')
        pending = null
    }

    fun dismissOutcome() {
        outcome = null
    }

    private suspend fun verify(secret: CharArray, moved: Boolean?): PasswordChange {
        val policy = info
        if (policy != null && !policy.rootPasswordLogin) {
            return if (moved == true) PasswordChange.Verified(byLogin = false, savedLoginUpdated = false)
            else PasswordChange.Unproven(
                "dropbear refuses root password logins and root's entry could not be re-read, so " +
                    "nothing could check the new password. The saved login was left as it was.",
                canRetry = true,
            )
        }
        return when (val refused = freshLogin(secret)) {
            null -> {
                val saved = adopt(secret)
                // A re-read after the session's credentials moved, so the screen ends on the
                // router's word even if the link had dropped mid-change.
                if (moved != true) load()
                PasswordChange.Verified(byLogin = true, savedLoginUpdated = saved)
            }
            is SshException.AuthFailed -> PasswordChange.Unproven(
                "A fresh login as root with the new password was refused" +
                    (if (moved == true) ", although root's entry changed." else ".") +
                    " The saved login was left as it was, and this session is still signed in: set it again.",
                canRetry = false,
            )
            else -> PasswordChange.Unproven(
                RootPassword.scrub(
                    "Couldn't open a fresh login to check it: ${refused.message}. " +
                        "The saved login was left as it was; this session is still signed in.",
                    secret,
                ),
                canRetry = true,
            )
        }
    }

    /**
     * A second connection, on the same pinned identity, signing in as root with nothing but
     * the new password — no key is offered, so its success is the password's. Null on success.
     */
    private suspend fun freshLogin(secret: CharArray): SshException? = try {
        val probe = client.connect(
            session.target.copy(username = "root"),
            SshAuth.Password(secret.copyOf()),
            FRESH_LOGIN_TIMEOUT_MS,
        )
        runCatching { probe.close() }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: SshException) {
        e
    } catch (e: Exception) {
        SshException.Disconnected(e)
    }

    /**
     * Proved: a router the app signs in to with a password now reconnects with the new one,
     * and its saved login follows. A key-auth router keeps signing in with its key.
     */
    private suspend fun adopt(secret: CharArray): Boolean {
        if (signsInWithKey) return false
        val kept = secret.copyOf()
        session.useCredentials { SshAuth.Password(kept.copyOf()) }
        return try {
            saveLogin(secret)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /** What passwd said when it refused, from stderr, else the last line of stdout, else the exit code. */
    private fun said(ran: ExecResult): String =
        ran.stderr.trim().ifEmpty {
            ran.stdout.trim().lines().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        }.ifEmpty { "exit ${ran.exitCode}" }

    /** The journal entry of the change in flight, closed by [finish]. */
    private var journal: JournalHandle? = null

    /**
     * Records the outcome. The password is kept only while a retry could use it. [moved]: root's
     * entry changed, so a change not proven by a fresh login yet still landed, and is journaled
     * kept while Check again can prove it; one the fresh login refused is journaled failed.
     */
    private fun finish(result: PasswordChange, secret: CharArray?, moved: Boolean? = null): PasswordChange {
        outcome = result
        val j = journal
        journal = null
        if (j != null) {
            when (result) {
                is PasswordChange.Verified -> j.kept(
                    readBack = if (result.byLogin) "root's entry changed, and a fresh login with the new password worked"
                    else "root's entry in /etc/shadow changed; this router refuses root password logins, so that is the proof",
                )
                is PasswordChange.Unproven -> when {
                    // Landed, and a retry can still prove it (the login timed out, say).
                    moved == true && result.canRetry ->
                        j.kept(readBack = "root's entry changed; not proven by a fresh login yet: ${result.message}")
                    // Landed, but the fresh login with it was refused: nothing to retry, set it again.
                    moved == true -> j.failed(result.message, exitCode = null)
                    else -> j.failed("Not proven yet: ${result.message}", exitCode = null)
                }
                is PasswordChange.Failed -> j.failed(result.message, exitCode = null)
            }
        }
        if (result is PasswordChange.Unproven && result.canRetry && secret != null) {
            forget()
            pending = secret.copyOf()
        } else {
            forget()
        }
        secret?.fill('\u0000')
        return result
    }

    companion object {
        /** Short: the router is on the LAN and has just answered on the live session. */
        const val FRESH_LOGIN_TIMEOUT_MS = 8_000L
    }
}

/**
 * The Dashboard's nudge about a blank root password, and which routers the user told it to
 * stop showing on. Kept in the app's prefs; nothing is sent anywhere.
 */
class RootNudge(private val prefs: SharedPreferences) {

    var ledger by mutableStateOf(RootNudgeLedger(prefs.getStringSet(KEY, emptySet()).orEmpty().toSet())); private set

    fun shows(identity: String?, status: RootPasswordStatus?): Boolean = ledger.shows(identity, status)

    fun dismiss(identity: String) = update(ledger.dismiss(identity))

    fun seen(identity: String, status: RootPasswordStatus) = update(ledger.seen(identity, status))

    private fun update(next: RootNudgeLedger) {
        if (next == ledger) return
        ledger = next
        // A copy: the set prefs hands back must not be the one written.
        prefs.edit().putStringSet(KEY, HashSet(next.dismissed)).apply()
    }

    companion object {
        private const val KEY = "root_pw_nudge_dismissed"
    }
}
