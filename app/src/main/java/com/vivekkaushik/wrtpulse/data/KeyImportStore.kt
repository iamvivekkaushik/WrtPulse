package com.vivekkaushik.wrtpulse.data

import android.annotation.SuppressLint
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.AuthorizedKey
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.KeyImport
import com.vivekkaushik.wrtpulse.ops.Parsers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One step of a switch, with the command it runs on the router when it runs one. */
data class ImportStep(val label: String, val command: String?, val state: State, val detail: String? = null) {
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
        val removalFailed: String?,
        /** The key the app signed in with before, still on the router. */
        val kept: AuthorizedKey?,
        /** [kept] is the app's own generated key, which nothing holds any more. */
        val keptGenerated: Boolean,
        /** The app signed in with a password before, and keeps it no longer. */
        val passwordDropped: Boolean,
    ) : ImportOutcome

    /** Nothing switched: the app signs in as it did, and the router has what it had. */
    data class Failed(val message: String) : ImportOutcome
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
    var unlockError by mutableStateOf<String?>(null); private set

    /** The router's last read: authorized_keys, dropbear's key types and policy, root's password. */
    var router by mutableStateOf<KeyImport.RouterKeys?>(null); private set
    var appKey by mutableStateOf<KeyImport.AppKey?>(null); private set
    var checking by mutableStateOf(false); private set
    var checkError by mutableStateOf<String?>(null); private set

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
            if (facts == null) checkError = "Couldn't read authorized_keys." else {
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
        val key = unlocked ?: return ImportOutcome.Failed("Read and unlock a key first.")
        val held = pem ?: return ImportOutcome.Failed("Read and unlock a key first.")
        if (running) return ImportOutcome.Failed("A switch is already running.")
        // What the screen showed. A run only writes what it showed, so without it nothing runs.
        val shown = plan ?: return finish(
            ImportOutcome.Failed("This router's authorized_keys hasn't been read, so nothing was tried. Read it again first.")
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
                finish(ImportOutcome.Failed("Stopped on an unexpected error. The steps above show how far it got."))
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
            ?: return finish(ImportOutcome.Failed("Couldn't read authorized_keys, so nothing was tried."))
        val current = currentKeyOrNull()
        router = before
        appKey = current
        val plan = KeyImport.plan(key, before, current)
        plan.blocked?.let { return finish(ImportOutcome.Failed(it)) }
        // The file moved since the screen read it: the writes would not be the ones it showed.
        // The screen now shows the new ones; a second press runs those.
        if (plan.add != shown.add || plan.removeOld?.blob != shown.removeOld?.blob) {
            return finish(
                ImportOutcome.Failed(
                    "authorized_keys changed since this screen read it, so nothing was written. What runs above " +
                        "is up to date now: check it, then press again."
                )
            )
        }

        val target = session.target
        val addAt = plan.add?.let { addStep("Add it to authorized_keys", it) }
        val proveAt = addStep("Prove it: a fresh login as ${target.username}@${target.label} with this key", Commands.KEY_PROOF)
        val saveAt = addStep("Keep it for this router, sealed with the Android Keystore", null)
        val removeAt = plan.removeOld?.let { addStep("Take the app's own key, ${nameOf(it)}, off the router", Commands.removeKey(it.blob)) }
        // Journaled (#25) when it writes to the router: the add, the proof, the removal, with
        // every key blob masked. A switch to a key already there writes nothing and isn't.
        if (plan.add != null || plan.removeOld != null) {
            journal = session.journal?.begin(
                JournalArea.System, "System › SSH keys › Use my own key", "Switch to the imported key ${nameOf(key)}",
                commands = listOfNotNull(plan.add, Commands.KEY_PROOF, plan.removeOld?.let { Commands.removeKey(it.blob) }),
                secrets = listOfNotNull(key.blob, plan.removeOld?.blob),
            ).closeOnCancel()
        }

        if (plan.add != null && addAt != null) {
            mark(addAt, ImportStep.State.Running)
            val ran = execOrNull(plan.add)
            val after = readRouter()
            if (after == null || after.plainLine(key) == null) {
                mark(addAt, ImportStep.State.Failed, ran?.let { said(it) } ?: "the router didn't answer")
                // Clean up only what may have landed: unread, or there in some other shape.
                val back = if (after == null || after.mentions(key)) takeBack(key) else null
                return finish(ImportOutcome.Failed("The key didn't land in authorized_keys, so nothing switched." + backNote(back)))
            }
            router = after
            mark(addAt, ImportStep.State.Done, "re-read: it is in the file")
        }

        mark(proveAt, ImportStep.State.Running)
        val refused = freshLogin(secret)
        if (refused != null) {
            mark(proveAt, ImportStep.State.Failed, refusedDetail(refused))
            val back = if (plan.add != null) takeBack(key) else null
            return finish(ImportOutcome.Failed(refusedMessage(refused, key) + backNote(back)))
        }
        mark(proveAt, ImportStep.State.Done, "signed in with it alone and ran ${Commands.KEY_PROOF}")

        mark(saveAt, ImportStep.State.Running)
        val saved = try {
            saveKey(secret, key.fingerprint)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!saved) {
            mark(saveAt, ImportStep.State.Failed, "couldn't write it to this phone")
            val back = if (plan.add != null) takeBack(key) else null
            return finish(
                ImportOutcome.Failed("The key works, but WrtPulse couldn't keep it on this phone, so nothing switched." + backNote(back))
            )
        }
        // Reconnects present the new key from here on; the open connection carries on as it is.
        val kept = secret.copyOf()
        session.useCredentials { SshAuth.PrivateKey(kept.copyOf()) }
        appKey = KeyImport.AppKey(key.type, key.blob, generated = false)
        mark(saveAt, ImportStep.State.Done, "WrtPulse signs in to this router with it now")
        wipeKey()

        var removalFailed: String? = null
        val old = plan.removeOld
        if (old != null && removeAt != null) {
            mark(removeAt, ImportStep.State.Running)
            val ran = execOrNull(Commands.removeKey(old.blob))
            val after = readRouter()
            removalFailed = when {
                after == null -> "couldn't re-read authorized_keys"
                after.mentions(old) -> ran?.let { said(it) } ?: "it is still in the file"
                else -> null
            }
            after?.let { router = it }
            if (removalFailed == null) mark(removeAt, ImportStep.State.Done, "re-read: it is gone")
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
    suspend fun removeKept(): String {
        val done = outcome as? ImportOutcome.Switched ?: return "Failed: nothing to take off."
        val old = done.kept?.takeIf { done.keptGenerated } ?: return "Failed: nothing to take off."
        if (running) return "Failed: something is already running."
        running = true
        return withContext(NonCancellable) {
            try {
                takeOff(done, old).also { msg ->
                    journal?.judge(msg)
                    journal = null
                }
            } finally {
                running = false
            }
        }
    }

    private suspend fun takeOff(done: ImportOutcome.Switched, old: AuthorizedKey): String {
        val before = readRouter() ?: return "Failed: couldn't read authorized_keys."
        router = before
        // The way in has to stay: the key the app signs in with now must be on a line dropbear reads.
        if (before.plainLine(done.key) == null) {
            return "Failed: the key WrtPulse signs in with isn't in authorized_keys, so ${nameOf(old)} stays."
        }
        if (currentKeyOrNull()?.blob == old.blob) return "Failed: WrtPulse still signs in with ${nameOf(old)}."
        journal = session.journal?.begin(
            JournalArea.System, "System › SSH keys › Use my own key", "Remove the app's old key ${nameOf(old)}",
            commands = listOf(Commands.removeKey(old.blob)), secrets = listOf(old.blob),
        ).closeOnCancel()
        val ran = execOrNull(Commands.removeKey(old.blob))
        val after = readRouter() ?: return "Failed: couldn't re-read authorized_keys."
        router = after
        if (after.mentions(old)) return "Failed: ${ran?.let { said(it) } ?: "it is still in the file"}."
        outcome = done.copy(kept = null, removed = old)
        return "Took ${nameOf(old)} off the router"
    }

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
        val at = addStep("Take it back out of authorized_keys", command)
        mark(at, ImportStep.State.Running)
        execOrNull(command)
        val after = readRouter()
        val gone = after != null && !after.mentions(key)
        after?.let { router = it }
        mark(at, if (gone) ImportStep.State.Done else ImportStep.State.Failed, if (gone) "re-read: it is gone" else "it may still be in the file")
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

    private fun addStep(label: String, command: String?): Int {
        steps += ImportStep(label, command, ImportStep.State.Pending)
        return steps.lastIndex
    }

    private fun mark(at: Int, state: ImportStep.State, detail: String? = null) {
        if (at in steps.indices) steps[at] = steps[at].copy(state = state, detail = detail)
    }

    /** The journal entry of the switch or removal in flight. */
    private var journal: JournalHandle? = null

    private fun finish(result: ImportOutcome): ImportOutcome {
        outcome = result
        journal?.let { j ->
            when (result) {
                is ImportOutcome.Switched -> j.kept(
                    readBack = steps.joinToString("; ") { "${it.label}: ${it.state.name.lowercase()}" + (it.detail?.let { d -> " ($d)" } ?: "") },
                    exitCode = null,
                )
                is ImportOutcome.Failed -> j.failed(result.message, exitCode = null)
            }
        }
        journal = null
        return result
    }

    private fun refusedDetail(e: SshException): String = when (e) {
        is SshException.AuthFailed -> "the router refused the key"
        is SshException.CommandFailed -> "signed in, but ${Commands.KEY_PROOF} exited ${e.exitCode}"
        else -> e.message ?: "no answer"
    }

    private fun refusedMessage(e: SshException, key: AuthorizedKey): String = when (e) {
        is SshException.AuthFailed ->
            "The router refused a login with this key, so nothing switched." +
                (if (router?.types == null) " dropbear may not take ${KeyImport.label(key.type)} keys." else "")
        is SshException.HostKeyChanged, is SshException.UnknownHostKey ->
            "The router's host key didn't match the one pinned for it, so the key wasn't tried and nothing switched."
        is SshException.CommandFailed ->
            "A login with this key worked, but `${Commands.KEY_PROOF}` failed on it (exit ${e.exitCode}), so nothing switched."
        else -> "Couldn't open a fresh login to prove it (${e.message}), so nothing switched."
    }

    private fun backNote(back: Boolean?): String = when (back) {
        true -> " The line this added was taken back out."
        false -> " The line this added may still be in authorized_keys; the list below shows."
        null -> ""
    }

    /** What a command said when it failed: stderr, else stdout's last line, else the exit code. */
    private fun said(ran: ExecResult): String =
        ran.stderr.trim().ifEmpty {
            ran.stdout.trim().lines().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        }.ifEmpty { "exit ${ran.exitCode}" }

    companion object {
        /** The router is on the LAN and has just answered on the live session. */
        const val PROOF_TIMEOUT_MS = 10_000L

        /** A key as a sentence names it: its label on the router, else its kind. */
        fun nameOf(key: AuthorizedKey): String = key.comment.ifBlank { KeyImport.label(key.type) + " key" }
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
