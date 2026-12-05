package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.AuthorizedKey
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DropbearAuth
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText

/**
 * dropbear's authorized_keys — the list of identities that can log into this router.
 *
 * The app is holding one of those entries, which makes this file different from every other
 * one it edits: the row it must not delete is the row it is standing on. [removalBlock] is
 * where that is kept out of a swipe.
 */
class SshKeyStore(
    private val session: RouterSession,
    /**
     * The app's own public line, derived from the stored private key. Null when this router
     * was added with a password and has no app key yet.
     */
    private val appPublicLine: String?,
) {

    val keys = mutableStateListOf<AuthorizedKey>()

    var auth by mutableStateOf(DropbearAuth()); private set
    var fileMode by mutableStateOf<String?>(null); private set

    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set

    /** True when the key this app authenticates with is actually on the router. */
    val appKeyInstalled: Boolean get() = keys.any { it.isAppKey }

    val hasAppKey: Boolean get() = appPublicLine != null

    suspend fun load() {
        loading = true
        try {
            val out = session.exec(Commands.SSH_KEYS, timeoutMs = 30_000)
            val sections = Parsers.sections(out.stdout)
            val list = Parsers.authorizedKeys(sections["keys"].orEmpty(), appPublicLine)
            keys.clear(); keys.addAll(list)
            auth = Parsers.dropbearAuth(sections["dropbear"].orEmpty())
            fileMode = sections["perms"].orEmpty().trim().lines()
                .firstOrNull { it.isNotBlank() }?.trim()?.substringBefore(' ')
            error = null
            loaded = true
        } catch (e: SshException) {
            error = UiText.res(R.string.sshkeys_error_read, e.uiText())
        } finally {
            loading = false
        }
    }

    /** Appends a pasted public key. Idempotent — installing twice adds one line. */
    suspend fun add(line: String): Outcome {
        val parsed = Commands.parsePublicKey(line) ?: return failed(UiText.res(R.string.sshkeys_reason_not_public))
        val (type, blob, comment) = parsed
        if (keys.any { it.blob == blob }) return Outcome.notSent(UiText.res(R.string.sshkeys_add_already))
        val rebuilt = listOf(type, blob, comment).filter { it.isNotBlank() }.joinToString(" ")
        // Journaled (#25) with the key's blob masked: the type, the comment and the fingerprint name it.
        return session.journal.action(
            JournalArea.System, UiText.res(R.string.sshkeys_journal_screen),
            UiText.res(R.string.sshkeys_journal_add, comment.ifBlank { type }, Parsers.keyFingerprint(blob).take(20)),
            listOf(Commands.installKey(rebuilt)), secrets = listOf(blob),
        ) { addRun(rebuilt, blob) }
    }

    private suspend fun addRun(rebuilt: String, blob: String): Outcome {
        busy = true
        return try {
            val out = session.exec(Commands.installKey(rebuilt), timeoutMs = 30_000)
            load()
            if (out.ok && keys.any { it.blob == blob }) {
                Outcome.done(UiText.res(R.string.sshkeys_installed, Parsers.keyFingerprint(blob).take(20)))
            } else {
                val said = out.stderr.trim()
                failed(
                    if (said.isEmpty()) UiText.res(R.string.sshkeys_reason_not_landed) else UiText.verbatim(said),
                    exitCode = out.exitCode.takeIf { !out.ok },
                )
            }
        } catch (e: SshException) {
            failed(e.uiText())
        } finally {
            busy = false
        }
    }

    /**
     * Drops one key. Re-reads afterwards and confirms it is gone, because a write to the
     * file that decides who can log in is not something to take on trust.
     */
    suspend fun remove(key: AuthorizedKey): Outcome {
        removalBlock(key, keys.size, auth)?.let { return failed(it) }
        return session.journal.action(
            JournalArea.System, UiText.res(R.string.sshkeys_journal_screen),
            UiText.res(R.string.sshkeys_journal_remove, key.comment.ifBlank { key.shortType }, Parsers.keyFingerprint(key.blob).take(20)),
            listOf(Commands.removeKey(key.blob)), secrets = listOf(key.blob),
        ) { removeRun(key) }
    }

    private suspend fun removeRun(key: AuthorizedKey): Outcome {
        busy = true
        return try {
            val out = session.exec(Commands.removeKey(key.blob), timeoutMs = 30_000)
            load()
            if (!out.ok) {
                failed(said(out.stderr, out.exitCode), exitCode = out.exitCode)
            } else if (keys.any { it.blob == key.blob }) {
                failed(UiText.res(R.string.sshkeys_reason_still_there))
            } else {
                Outcome.done(UiText.res(R.string.sshkeys_removed, key.comment.ifBlank { key.shortType }))
            }
        } catch (e: SshException) {
            failed(e.uiText())
        } finally {
            busy = false
        }
    }

    /**
     * Relabels a key on the router. The label is the comment on its line — cosmetic to
     * dropbear, which is why this is safe on the app's own key too. Re-read and checked
     * afterwards, as [remove] is: a write to the access list is not taken on trust.
     */
    suspend fun rename(key: AuthorizedKey, label: String): Outcome {
        val comment = Commands.cleanComment(label)
        if (comment == key.comment) return Outcome.notSent(UiText.res(R.string.sshkeys_rename_same))
        return session.journal.action(
            JournalArea.System, UiText.res(R.string.sshkeys_journal_screen),
            UiText.res(R.string.sshkeys_journal_relabel, key.comment.ifBlank { key.shortType }, labelText(comment)),
            listOf(Commands.renameKey(key.blob, comment)), secrets = listOf(key.blob),
        ) { renameRun(key, comment) }
    }

    private suspend fun renameRun(key: AuthorizedKey, comment: String): Outcome {
        busy = true
        return try {
            val out = session.exec(Commands.renameKey(key.blob, comment), timeoutMs = 30_000)
            load()
            val now = keys.firstOrNull { it.blob == key.blob }
            when {
                !out.ok -> failed(said(out.stderr, out.exitCode), exitCode = out.exitCode)
                now == null -> failed(UiText.res(R.string.sshkeys_reason_gone))
                now.comment != comment -> failed(UiText.res(R.string.sshkeys_reason_label_unchanged))
                else -> Outcome.done(UiText.res(R.string.sshkeys_renamed, labelText(comment)))
            }
        } catch (e: SshException) {
            failed(e.uiText())
        } finally {
            busy = false
        }
    }

    /**
     * Installs the app's own key on a router that was added with a password.
     *
     * Mirrors onboarding: the key goes in, and nothing is claimed until it has been used to
     * authenticate. Here the proof is the reload — if the key were bad the next command
     * would still work on the existing session, so the caller is told exactly what was and
     * was not established.
     */
    suspend fun installAppKey(): Outcome {
        val line = appPublicLine ?: return failed(UiText.res(R.string.sshkeys_reason_no_app_key))
        if (appKeyInstalled) return Outcome.notSent(UiText.res(R.string.sshkeys_app_key_already))
        // A key already in the list counts as installed, as it always did: only a failure is passed on.
        return add(line).let {
            if (it.kind == Outcome.Kind.Failed) it else Outcome.done(UiText.res(R.string.sshkeys_app_key_installed))
        }
    }

    companion object {

        /**
         * Non-null means the key is not offered for deletion, and this is why.
         *
         * dropbear will happily remove any of these: nothing on the router knows that one of
         * these lines is how the phone in your hand gets in. The app does.
         */
        fun removalBlock(key: AuthorizedKey, total: Int, auth: DropbearAuth): UiText? = when {
            key.isAppKey -> UiText.res(R.string.sshkeys_block_app_key)
            total <= 1 && !auth.passwordsAccepted -> UiText.res(R.string.sshkeys_block_last_key)
            else -> null
        }

        /** Removable, but the user should read a sentence first. */
        fun removalWarning(total: Int, auth: DropbearAuth): UiText? = when {
            total <= 1 && auth.passwordsAccepted -> UiText.res(R.string.sshkeys_warn_last_key)
            else -> null
        }

        /** A key's label in a sentence: the comment as written, or "(no label)". */
        fun labelText(comment: String): UiText =
            if (comment.isBlank()) UiText.res(R.string.sshkeys_no_label) else UiText.verbatim(comment)

        /** "Failed: <why>", with the router's exit code when it gave one. */
        private fun failed(why: UiText, exitCode: Int? = null): Outcome =
            Outcome.failed(UiText.res(R.string.common_failed, why), exitCode)

        /** What a command said when it failed: its stderr, else its exit status. */
        private fun said(stderr: String, exitCode: Int): UiText =
            stderr.trim().ifEmpty { null }?.let { UiText.verbatim(it) } ?: UiText.res(R.string.common_exit_code, exitCode)
    }
}
