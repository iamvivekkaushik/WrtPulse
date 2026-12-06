package com.vivekkaushik.wrtpulse.data

import android.annotation.SuppressLint
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.AuthorizedKey
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.KeyImport
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One step of a switch, with the command it runs on the router when it runs one. */
data class ImportStep(val label: UiText, val command: String?, val state: State, val detail: UiText? = null) {
    enum class State { Pending, Running, Done, Failed }
}

/**
 * How a switch ended. Neither carries key material, so printing one — into a bug report, or a
 * screenshot of the screen — cannot leak the key.
 */
sealed interface ImportOutcome {
    /** The fresh login proved the key, and WrtPulse signs in to this router with it now. */
    data class Switched(
        val key: AuthorizedKey,
        /** It was added to authorized_keys first. */
        val added: Boolean,
        /** The app's own key, taken off the router once the new one was proved. */
        val removed: AuthorizedKey?,
        /** Why taking the app's own key off did not work. The switch stands either way. */
        val removalFailed: UiText?,
        /** The key the app signed in with before, still on the router. */
        val kept: AuthorizedKey?,
        /** [kept] is the app's own generated key, which nothing holds any more. */
        val keptGenerated: Boolean,
        /** The app signed in with a password before, and keeps it no longer. */
        val passwordDropped: Boolean,
    ) : ImportOutcome

    /** Nothing switched: the app signs in as it did, and the router has what it had. */
    data class Failed(val message: UiText) : ImportOutcome
}

/**
 * Use a private key the user already has (#3), for the router whose SSH keys screen is open.
 *
 * The key is read and unlocked on the phone; its passphrase is used once and wiped. Then the
 * order is the point: the router is read fresh; the public half goes into authorized_keys only
 * if it is not there yet, and the file is re-read to see it landed; a NEW login with that key
 * alone, on this router's pinned identity, runs a no-op; only then is the key sealed into the
 * saved row and the live session's reconnects moved to it; and only after all that does the
 * app's own generated key come off the router, matched on its blob, with a re-read to see it
 * gone. A key that was already authorized is switched to without writing anything.
 *
 * Any failure before the save leaves the app signing in as it did, and takes back out the line
 * this run added, if it added one. Keys are per router: no other saved router is touched.
 */
class KeyImportStore(
    private val session: RouterSession,
    /** For the fresh login. A new connection on the same pinned identity, never the live one. */
    private val client: SshClient,
    /** The key the app signs in to this router with now, read from its saved row. Null for a password. */
    private val currentKey: suspend () -> KeyImport.AppKey?,
    /**
     * The fresh login proved [pem]: seal it into this router's saved row in place of what is
     * there. True once saved. The callee copies whatever it keeps; this array is wiped after.
     */
    private val saveKey: suspend (pem: ByteArray, fingerprint: String) -> Boolean,
    /** Where bcrypt and Argon2 run: off the main thread, they take a second on a phone. */
    private val crypto: CoroutineDispatcher = Dispatchers.Default,
) {
    /** What the pasted or picked bytes were. */
    var read by mutableStateOf<KeyImport.Read?>(null); private set

    /** The key's public half once unlocked — at once for a key with no passphrase. */
    var unlocked by mutableStateOf<AuthorizedKey?>(null); private set
    var unlocking by mutableStateOf(false); private set
    var unlockError by mutableStateOf<UiText?>(null); private set

    /** The router's last read: authorized_keys, dropbear's key types and policy, root's password. */
    var router by mutableStateOf<KeyImport.RouterKeys?>(null); private set
    var appKey by mutableStateOf<KeyImport.AppKey?>(null); private set
    var checking by mutableStateOf(false); private set
    var checkError by mutableStateOf<UiText?>(null); private set

    var running by mutableStateOf(false); private set
    val steps = mutableStateListOf<ImportStep>()
    var outcome by mutableStateOf<ImportOutcome?>(null); private set

    /** As pasted or picked, until unlocked. */
    private var raw: ByteArray? = null

    /** Unlocked, as an unencrypted OpenSSH key, until used or forgotten. */
    private var pem: ByteArray? = null

    /** Bumped by every new key and by [forget]: a read or decrypt that finishes late is wiped, not kept. */
    private var generation = 0

    /** For tests: whether any copy of the key is still held. */
    internal val holdingKey: Boolean get() = raw != null || pem != null

    /** The public half as far as it is known: unlocked, else what the file shows in clear. */
    val publicKey: AuthorizedKey? get() = unlocked ?: (read as? KeyImport.Read.Key)?.public

    /** What Use this key would do, from the last read of the router. */
    val plan: KeyImport.Plan?
        get() {
            val key = publicKey ?: return null
            val facts = router ?: return null
            return KeyImport.plan(key, facts, appKey)
        }

    val needsPassphrase: Boolean get() = (read as? KeyImport.Read.Key)?.encrypted == true && unlocked == null

    /** Only with a plan on screen: no press may run writes that WHAT RUNS never showed. */
    val ready: Boolean
        get() = unlocked != null && pem != null && plan.let { it != null && it.blocked == null } && !running && !checking

    /** Reads the router and the key the app signs in with. Reads only. */
    suspend fun check() {
        if (running) return
        checking = true
        try {
            val facts = readRouter()
            if (facts == null) checkError = UiText.res(R.string.keyimport_error_read) else {
                router = facts
                checkError = null
            }
            appKey = currentKeyOrNull()
        } finally {
            checking = false
        }
    }

    /**
     * A paste or a picked file. The store takes [bytes] over and wipes them; a key with no
     * passphrase is unlocked at once.
     */
    suspend fun take(bytes: ByteArray) {
        if (running || unlocking) {
            bytes.fill(0)
            return
        }
        wipeKey()
        unlocked = null
        unlockError = null
        outcome = null
        steps.clear()
        val taken = ++generation
        // The card's scope runs this, and closing the card cancels it. A result handed back to a
        // cancelled caller is thrown away, and the bytes with it, unwiped. So the read and what
        // becomes of it are one stretch nothing cancels, back on the caller's thread for the rest.
        withContext(NonCancellable) {
            val result = withContext(crypto) { KeyImport.read(bytes) }
            if (taken != generation || result !is KeyImport.Read.Key) {
                bytes.fill(0)
                if (taken == generation) read = result
                return@withContext
            }
            read = result
            raw = bytes
            if (!result.encrypted) open(null)
        }
    }

    /** Decrypts with [passphrase], once. The caller wipes its own array; this copy is wiped here. */
    suspend fun unlock(passphrase: CharArray): Boolean {
        if (raw == null || unlocking || running) return false
        val copy = passphrase.copyOf()
        return try {
            open(copy)
        } finally {
            copy.fill('\u0000')
        }
    }

    private suspend fun open(passphrase: CharArray?): Boolean {
        // Its own copy, so a card closed meanwhile wipes the original without pulling the bytes
        // out from under JSch; this copy goes when the decrypt is done.
        val input = raw?.copyOf() ?: return false
        val taken = generation
        unlocking = true
        unlockError = null
        // As in take(): the decrypt and what becomes of its result are one stretch nothing
        // cancels, so a card closed mid-decrypt can't leave the unlocked key behind unwiped.
        return withContext(NonCancellable) {
            try {
                val result = withContext(crypto) { KeyImport.unlock(input, passphrase) }
                when {
                    // The card was closed, or another key taken, while this one was decrypting.
                    taken != generation -> {
                        (result as? KeyImport.Unlock.Done)?.pem?.fill(0)
                        false
                    }
                    result is KeyImport.Unlock.Done -> {
                        pem = result.pem
                        unlocked = result.public
                        raw?.fill(0)
                        raw = null
                        true
                    }
                    else -> {
                        unlockError = (result as KeyImport.Unlock.Failed).reason
                        false
                    }
                }
            } finally {
                input.fill(0)
                unlocking = false
            }
        }
    }

    /**
     * Whether the button only unlocks, for now: the key hides its public half, or a line is to
     * be added and an OpenSSH key keeps its label inside the encryption. Either way the line
     * that will run, label and all, is on screen before a second press runs it. A key that is
     * on the router already — the reporter's case — unlocks and switches in one press.
     */
    val unlocksFirst: Boolean get() = needsPassphrase && (publicKey == null || plan?.add != null)

    /**
     * The design's one button: unlocks with [passphrase] when the key still needs it, then
     * switches. A wrong passphrase stops there, with nothing sent to the router.
     */
    suspend fun unlockAndUse(passphrase: CharArray?): ImportOutcome? {
        if (needsPassphrase) {
            val previewed = plan?.add
            if (passphrase == null || !unlock(passphrase)) return null
            // The decrypt finishes past a cancelled caller; the press it came from doesn't.
            currentCoroutineContext().ensureActive()
            // A line to add only ever runs from a screen that showed it as it will run.
            if (plan?.add != previewed) return null
        }
        return use()
    }

    /**
     * Switches this router to the unlocked key. Runs to its end even if the screen is closed:
     * stopping between the add and the proof would leave a line nobody decided to keep, and
     * stopping between the save and the switch a saved key the live session does not use.
     */
    suspend fun use(): ImportOutcome {
        val key = unlocked ?: return ImportOutcome.Failed(UiText.res(R.string.keyimport_use_first))
        val held = pem ?: return ImportOutcome.Failed(UiText.res(R.string.keyimport_use_first))
        if (running) return ImportOutcome.Failed(UiText.res(R.string.keyimport_use_running))
        // What the screen showed. A run only writes what it showed, so without it nothing runs.
        val shown = plan ?: return finish(
            ImportOutcome.Failed(UiText.res(R.string.keyimport_use_unread))
        )
        running = true
        outcome = null
        steps.clear()
        val secret = held.copyOf()
        return withContext(NonCancellable) {
            try {
                runUse(secret, key, shown)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                finish(ImportOutcome.Failed(UiText.res(R.string.keyimport_use_unexpected)))
            } finally {
                secret.fill(0)
                running = false
            }
        }
    }

    private suspend fun runUse(secret: ByteArray, key: AuthorizedKey, shown: KeyImport.Plan): ImportOutcome {
        // Read fresh: what the screen showed may be minutes old, and the add, the proof and the
        // removal all hang on whether the key is in the file now.
        val before = readRouter()
            ?: return finish(ImportOutcome.Failed(UiText.res(R.string.keyimport_use_read_failed)))
        val current = currentKeyOrNull()
        router = before
        appKey = current
        val plan = KeyImport.plan(key, before, current)
        plan.blocked?.let { return finish(ImportOutcome.Failed(it)) }
        // The file moved since the screen read it: the writes would not be the ones it showed.
        // The screen now shows the new ones; a second press runs those.
        if (plan.add != shown.add || plan.removeOld?.blob != shown.removeOld?.blob) {
            return finish(ImportOutcome.Failed(UiText.res(R.string.keyimport_use_moved)))
        }

        val target = session.target
        val addAt = plan.add?.let { addStep(UiText.res(R.string.keyimport_step_add), it) }
        val proveAt = addStep(UiText.res(R.string.keyimport_step_prove, target.username, target.label), Commands.KEY_PROOF)
        val saveAt = addStep(UiText.res(R.string.keyimport_step_keep), null)
        val removeAt = plan.removeOld?.let { addStep(UiText.res(R.string.keyimport_step_remove, nameOf(it)), Commands.removeKey(it.blob)) }
        // Journaled (#25) when it writes to the router: the add, the proof, the removal, with
        // every key blob masked. A switch to a key already there writes nothing and isn't.
        if (plan.add != null || plan.removeOld != null) {
            journal = session.journal?.begin(
                JournalArea.System, UiText.res(R.string.keyimport_journal_screen), UiText.res(R.string.keyimport_journal_switch, nameOf(key)),
                commands = listOfNotNull(plan.add, Commands.KEY_PROOF, plan.removeOld?.let { Commands.removeKey(it.blob) }),
                secrets = listOfNotNull(key.blob, plan.removeOld?.blob),
            ).closeOnCancel()
        }

        if (plan.add != null && addAt != null) {
            mark(addAt, ImportStep.State.Running)
            val ran = execOrNull(plan.add)
            val after = readRouter()
            if (after == null || after.plainLine(key) == null) {
                mark(addAt, ImportStep.State.Failed, ran?.let { said(it) } ?: UiText.res(R.string.keyimport_detail_no_answer))
                // Clean up only what may have landed: unread, or there in some other shape.
                val back = if (after == null || after.mentions(key)) takeBack(key) else null
                return finish(ImportOutcome.Failed(withBackNote(UiText.res(R.string.keyimport_failed_not_landed), back)))
            }
            router = after
            mark(addAt, ImportStep.State.Done, UiText.res(R.string.keyimport_detail_landed))
        }

        mark(proveAt, ImportStep.State.Running)
        val refused = freshLogin(secret)
        if (refused != null) {
            mark(proveAt, ImportStep.State.Failed, refusedDetail(refused))
            val back = if (plan.add != null) takeBack(key) else null
            return finish(ImportOutcome.Failed(withBackNote(refusedMessage(refused, key), back)))
        }
        mark(proveAt, ImportStep.State.Done, UiText.res(R.string.keyimport_detail_proved, Commands.KEY_PROOF))

        mark(saveAt, ImportStep.State.Running)
        val saved = try {
            saveKey(secret, key.fingerprint)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!saved) {
            mark(saveAt, ImportStep.State.Failed, UiText.res(R.string.keyimport_detail_not_kept))
            val back = if (plan.add != null) takeBack(key) else null
            return finish(ImportOutcome.Failed(withBackNote(UiText.res(R.string.keyimport_failed_not_kept), back)))
        }
        // Reconnects present the new key from here on; the open connection carries on as it is.
        val kept = secret.copyOf()
        session.useCredentials { SshAuth.PrivateKey(kept.copyOf()) }
        appKey = KeyImport.AppKey(key.type, key.blob, generated = false)
        mark(saveAt, ImportStep.State.Done, UiText.res(R.string.keyimport_detail_signs_in))
        wipeKey()

        var removalFailed: UiText? = null
        val old = plan.removeOld
        if (old != null && removeAt != null) {
            mark(removeAt, ImportStep.State.Running)
            val ran = execOrNull(Commands.removeKey(old.blob))
            val after = readRouter()
            removalFailed = when {
                after == null -> UiText.res(R.string.keyimport_detail_reread_failed)
                after.mentions(old) -> ran?.let { said(it) } ?: UiText.res(R.string.keyimport_detail_still_there)
                else -> null
            }
            after?.let { router = it }
            if (removalFailed == null) mark(removeAt, ImportStep.State.Done, UiText.res(R.string.keyimport_detail_gone))
            else mark(removeAt, ImportStep.State.Failed, removalFailed)
        }
        return finish(
            ImportOutcome.Switched(
                key = key,
                added = plan.add != null,
                removed = old?.takeIf { removalFailed == null },
                removalFailed = removalFailed,
                kept = plan.keepOld ?: old?.takeIf { removalFailed != null },
                keptGenerated = plan.keepOldGenerated,
                passwordDropped = current == null,
            )
        )
    }

    /**
     * After a switch to a key that was already on the router, nothing was written, so the
     * app's own key is still there with nothing holding it. This takes it off, on request.
     */
    suspend fun removeKept(): Outcome {
        val done = outcome as? ImportOutcome.Switched ?: return failed(R.string.keyimport_reason_nothing)
        val old = done.kept?.takeIf { done.keptGenerated } ?: return failed(R.string.keyimport_reason_nothing)
        if (running) return failed(R.string.keyimport_reason_busy)
        running = true
        return withContext(NonCancellable) {
            try {
                takeOff(done, old).also { result ->
                    journal?.judge(result)
                    journal = null
                }
            } finally {
                running = false
            }
        }
    }

    private suspend fun takeOff(done: ImportOutcome.Switched, old: AuthorizedKey): Outcome {
        val before = readRouter() ?: return failed(R.string.keyimport_reason_read)
        router = before
        // The way in has to stay: the key the app signs in with now must be on a line dropbear reads.
        if (before.plainLine(done.key) == null) return failed(R.string.keyimport_reason_way_in, nameOf(old))
        if (currentKeyOrNull()?.blob == old.blob) return failed(R.string.keyimport_reason_still_signs, nameOf(old))
        journal = session.journal?.begin(
            JournalArea.System, UiText.res(R.string.keyimport_journal_screen), UiText.res(R.string.keyimport_journal_remove, nameOf(old)),
            commands = listOf(Commands.removeKey(old.blob)), secrets = listOf(old.blob),
        ).closeOnCancel()
        val ran = execOrNull(Commands.removeKey(old.blob))
        val after = readRouter() ?: return failed(R.string.keyimport_reason_reread)
        router = after
        if (after.mentions(old)) {
            val why = ran?.let { UiText.res(R.string.keyimport_reason_said, said(it)) }
                ?: UiText.res(R.string.keyimport_reason_still_there)
            return Outcome.failed(UiText.res(R.string.common_failed, why), exitCode = ran?.exitCode?.takeIf { it != 0 })
        }
        outcome = done.copy(kept = null, removed = old)
        return Outcome.done(UiText.res(R.string.keyimport_removed, nameOf(old)))
    }

    /** "Failed: <reason>" for a removal that stopped before or without the router's word. */
    private fun failed(@StringRes reason: Int, vararg args: Any): Outcome =
        Outcome.failed(UiText.res(R.string.common_failed, UiText.res(reason, *args)))

    /** The card was closed or the screen left: drop every copy of the key and the form. */
    fun forget() {
        generation++
        wipeKey()
        read = null
        unlocked = null
        unlockError = null
        if (!running) {
            steps.clear()
            outcome = null
        }
    }

    private fun wipeKey() {
        raw?.fill(0)
        raw = null
        pem?.fill(0)
        pem = null
    }

    /**
     * A second connection, on the same host, port, user and pinned identity, signing in with
     * nothing but this key. Null on success.
     */
    private suspend fun freshLogin(secret: ByteArray): SshException? = try {
        val probe = client.connect(session.target, SshAuth.PrivateKey(secret.copyOf()), PROOF_TIMEOUT_MS)
        try {
            val ran = probe.exec(Commands.KEY_PROOF, timeoutMs = PROOF_TIMEOUT_MS)
            if (ran.ok) null else SshException.CommandFailed(Commands.KEY_PROOF, ran.exitCode, ran.stderr.trim())
        } finally {
            runCatching { probe.close() }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: SshException) {
        e
    } catch (_: Exception) {
        SshException.Disconnected()
    }

    /**
     * Takes back out the line this run added: that line exactly, so a line that was there
     * before is kept even if it carries the same blob, or the add's line ended up joined to it.
     */
    private suspend fun takeBack(key: AuthorizedKey): Boolean {
        val command = Commands.takeBackKey(key.type, key.blob, key.comment) ?: return false
        val at = addStep(UiText.res(R.string.keyimport_step_take_back), command)
        mark(at, ImportStep.State.Running)
        execOrNull(command)
        val after = readRouter()
        val gone = after != null && !after.mentions(key)
        after?.let { router = it }
        mark(
            at,
            if (gone) ImportStep.State.Done else ImportStep.State.Failed,
            UiText.res(if (gone) R.string.keyimport_detail_gone else R.string.keyimport_detail_maybe_there),
        )
        return gone
    }

    private suspend fun readRouter(): KeyImport.RouterKeys? = try {
        val out = session.exec(Commands.KEY_IMPORT_READ, timeoutMs = 30_000)
        val sections = Parsers.sections(out.stdout)
        if ("keys" !in sections) null else KeyImport.routerKeys(sections)
    } catch (e: CancellationException) {
        throw e
    } catch (_: SshException) {
        null
    }

    private suspend fun execOrNull(command: String): ExecResult? = try {
        session.exec(command, timeoutMs = 30_000)
    } catch (e: CancellationException) {
        throw e
    } catch (_: SshException) {
        null
    }

    private suspend fun currentKeyOrNull(): KeyImport.AppKey? = try {
        currentKey()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun addStep(label: UiText, command: String?): Int {
        steps += ImportStep(label, command, ImportStep.State.Pending)
        return steps.lastIndex
    }

    private fun mark(at: Int, state: ImportStep.State, detail: UiText? = null) {
        if (at in steps.indices) steps[at] = steps[at].copy(state = state, detail = detail)
    }

    /** The journal entry of the switch or removal in flight. */
    private var journal: JournalHandle? = null

    private fun finish(result: ImportOutcome): ImportOutcome {
        outcome = result
        journal?.let { j ->
            when (result) {
                is ImportOutcome.Switched -> stepsReadBack()?.let { j.kept(readBack = it, exitCode = null) } ?: j.kept(exitCode = null)
                is ImportOutcome.Failed -> j.failed(result.message, exitCode = null)
            }
        }
        journal = null
        return result
    }

    /**
     * The steps as the journal keeps them: "Add it to authorized_keys: done (re-read: it is in
     * the file); …", each step a whole phrase and the list folded two at a time.
     */
    private fun stepsReadBack(): UiText? = steps.map { s ->
        val state = UiText.res(
            when (s.state) {
                ImportStep.State.Pending -> R.string.keyimport_state_pending
                ImportStep.State.Running -> R.string.keyimport_state_running
                ImportStep.State.Done -> R.string.keyimport_state_done
                ImportStep.State.Failed -> R.string.keyimport_state_failed
            },
        )
        s.detail?.let { UiText.res(R.string.keyimport_journal_step_detail, s.label, state, it) }
            ?: UiText.res(R.string.keyimport_journal_step, s.label, state)
    }.reduceOrNull { a, b -> UiText.res(R.string.common_list_semicolon, a, b) }

    private fun refusedDetail(e: SshException): UiText = when (e) {
        is SshException.AuthFailed -> UiText.res(R.string.keyimport_detail_refused)
        is SshException.CommandFailed -> UiText.res(R.string.keyimport_detail_proof_exit, Commands.KEY_PROOF, e.exitCode)
        else -> if (e.message == null) UiText.res(R.string.common_no_answer) else e.uiText()
    }

    private fun refusedMessage(e: SshException, key: AuthorizedKey): UiText = when (e) {
        is SshException.AuthFailed ->
            if (router?.types == null) UiText.res(R.string.keyimport_refused_auth_type, KeyImport.label(key.type))
            else UiText.res(R.string.keyimport_refused_auth)
        is SshException.HostKeyChanged, is SshException.UnknownHostKey -> UiText.res(R.string.keyimport_refused_host_key)
        is SshException.CommandFailed -> UiText.res(R.string.keyimport_refused_proof, Commands.KEY_PROOF, e.exitCode)
        else -> UiText.res(R.string.keyimport_refused_other, e.uiText())
    }

    /** [message], then what became of the line this run added, when it added one. */
    private fun withBackNote(message: UiText, back: Boolean?): UiText = when (back) {
        true -> UiText.res(R.string.common_sentences_2, message, UiText.res(R.string.keyimport_back_done))
        false -> UiText.res(R.string.common_sentences_2, message, UiText.res(R.string.keyimport_back_maybe))
        null -> message
    }

    /** What a command said when it failed: stderr, else stdout's last line, else the exit code. */
    private fun said(ran: ExecResult): UiText =
        ran.stderr.trim().ifEmpty {
            ran.stdout.trim().lines().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        }.ifEmpty { null }?.let { UiText.verbatim(it) } ?: UiText.res(R.string.common_exit_code, ran.exitCode)

    companion object {
        /** The router is on the LAN and has just answered on the live session. */
        const val PROOF_TIMEOUT_MS = 10_000L

        /** A key as a sentence names it: its label on the router, else its kind ("Ed25519 key"). */
        fun nameOf(key: AuthorizedKey): UiText =
            if (key.comment.isBlank()) UiText.res(R.string.keyimport_key_kind, KeyImport.label(key.type))
            else UiText.verbatim(key.comment)
    }
}

/**
 * Fingerprints of keys the user brought, in the app's prefs. A key the app generated was never
 * anywhere else, so it may come off a router once replaced; a key the user brought may be how
 * their laptop gets in, so it never does. Without this a second import would take the first
 * one off the router as if it were the app's.
 */
class ImportedKeys(private val prefs: SharedPreferences) {

    fun has(fingerprint: String): Boolean = fingerprint in read()

    /**
     * Written synchronously, off the main thread: it has to be on disk before the row says the
     * key is in use, or an app stopped in between would take it for one it generated. Plain
     * commit() rather than the KTX edit {}, which drops whether the write landed.
     */
    @SuppressLint("ApplySharedPref", "UseKtx")
    fun record(fingerprint: String): Boolean =
        prefs.edit().putStringSet(KEY, HashSet(read() + fingerprint)).commit()

    private fun read(): Set<String> = prefs.getStringSet(KEY, emptySet()).orEmpty().toSet()

    companion object {
        private const val KEY = "imported_key_fingerprints"

        /** The key the app signs in with, from its saved private key: its public half and where it came from. */
        fun appKeyOf(publicLine: String?, imported: (String) -> Boolean): KeyImport.AppKey? {
            val (type, blob, _) = publicLine?.let { Commands.parsePublicKey(it) } ?: return null
            return KeyImport.AppKey(type, blob, generated = !imported(Parsers.keyFingerprint(blob)))
        }
    }
}
