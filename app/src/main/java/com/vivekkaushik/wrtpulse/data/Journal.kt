package com.vivekkaushik.wrtpulse.data

import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.db.JournalDao
import com.vivekkaushik.wrtpulse.db.JournalEntity
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.util.concurrent.atomic.AtomicBoolean

/**
 * System › Change journal (#25): every change the app applied to a router — when, from which
 * screen, the uci diff and the commands, the exit code, what the re-read found, and whether the
 * router kept it, put it back, or refused it. Kept on this phone only, per router, the last
 * [Journal.CAP] entries.
 *
 * The journal is fed by the stores, not by the transport. A store opens a [JournalHandle] with
 * [Journal.begin] just before it sends its write, with what its own review sheet shows (the diff
 * and the commands, already masked where the app shows a secret), and closes it once with
 * [JournalHandle.kept], [JournalHandle.rolledBack] or [JournalHandle.failed] at the point where
 * it calls its `afterApply(kept)`. Nothing the router prints goes in: no stdout, no stdin, only
 * an exit code and the store's own words. That is what keeps a key the router hands back (the
 * WireGuard peer's private key, #20) out of the journal by construction. Everything is masked
 * once more ([JournalMask]) on its way to storage, against the secret's known value where the
 * store has it and against every secret-bearing shape the app writes.
 */

/** The filter chips, in the order the page shows them. Stored by [name], shown by [label]. */
enum class JournalArea(@param:StringRes val label: Int) {
    Wireless(R.string.journal_area_wireless),
    Network(R.string.journal_area_network),
    Firewall(R.string.journal_area_firewall),
    Clients(R.string.journal_area_clients),
    Vpn(R.string.journal_area_vpn),
    System(R.string.journal_area_system),
}

enum class JournalResult(@param:StringRes val label: Int) {
    Kept(R.string.journal_result_kept),
    RolledBack(R.string.journal_result_rolled_back),
    Failed(R.string.journal_result_failed),
}

/** One applied change, masked, as stored and shown. */
data class JournalEntry(
    val id: Long = 0,
    /** [com.vivekkaushik.wrtpulse.db.RouterEntity.identity] of the router it was applied to. */
    val router: String,
    val epochMs: Long,
    val area: JournalArea,
    val title: String,
    /** Where it was applied from: "Network › Firewall › Rules". */
    val screen: String,
    val result: JournalResult,
    /** Why it was rolled back or failed, in the store's words. */
    val why: String? = null,
    /** The exit code that decided it; null when the router never answered. */
    val exitCode: Int? = null,
    /** What the confirming re-read found. */
    val readBack: String? = null,
    /** The rollback's state, for the stores that arm one: "armed 15 s · disarmed". */
    val rollback: String? = null,
    /** The uci diff, `+`/`-` lines as the review sheet shows them. */
    val diff: List<String> = emptyList(),
    /** The commands that ran, as the screen shows them. */
    val commands: List<String> = emptyList(),
) {
    /**
     * The row's second line after the area tag: "6 ops · exit 0", "exit 255 · download failed".
     * The app's words are resources; the stored [why] goes in as it was stored.
     */
    val meta: UiText
        get() {
            val exit = exitCode?.let { UiText.res(R.string.common_exit_code, it) } ?: UiText.res(R.string.common_no_reply)
            return when (result) {
                JournalResult.Kept -> {
                    val size = when {
                        diff.isNotEmpty() -> diff.count { it.startsWith("+") || it.startsWith("-") }.coerceAtLeast(1)
                            .let { UiText.plural(R.plurals.journal_meta_ops, it) }
                        commands.isNotEmpty() -> UiText.plural(R.plurals.journal_meta_commands, commands.size)
                        else -> null
                    }
                    if (size == null) exit else UiText.res(R.string.common_list_dot, size, exit)
                }
                JournalResult.RolledBack -> why?.lineSequence()?.firstOrNull()?.take(80)?.let(UiText::verbatim)
                    ?: UiText.res(R.string.journal_rollback_put_back)
                JournalResult.Failed -> why?.lineSequence()?.firstOrNull()?.take(60)
                    ?.let { UiText.res(R.string.common_list_dot, exit, UiText.verbatim(it)) } ?: exit
            }
        }

    /**
     * What Copy and Share hand over: the whole entry as plain text, secrets already masked.
     * [text] resolves the app's own words (the labels), in the language shown now.
     */
    fun asText(time: String, text: (UiText) -> String): String = buildString {
        append(text(UiText.res(R.string.journal_share_title, title, UiText.res(result.label)))).append('\n')
        append(text(UiText.res(R.string.journal_when_from, time, screen))).append('\n')
        if (diff.isNotEmpty() || commands.isNotEmpty()) {
            append('\n')
            diff.forEach { append(it).append('\n') }
            commands.forEach { append("$ ").append(it).append('\n') }
        }
        append('\n')
        val exit = exitCode?.toString()?.let(UiText::verbatim) ?: UiText.res(R.string.common_no_reply)
        append(text(UiText.res(R.string.journal_share_exit, exit))).append('\n')
        readBack?.let { append(text(UiText.res(R.string.journal_share_read_back, it))).append('\n') }
        rollback?.let { append(text(UiText.res(R.string.journal_share_rollback, it))).append('\n') }
        why?.let { append(text(UiText.res(R.string.journal_share_why, it))).append('\n') }
    }
}

/** Where finished entries go: Room in the app, a list in tests. */
interface JournalSink {
    suspend fun add(entry: JournalEntry)
}

/**
 * One router's journal. [scope] outlives the screen that applied the change: the insert runs
 * there, after the store has finished, so writing the journal can neither hold an apply up nor
 * fail one.
 *
 * [text] turns a store's [UiText] into the words stored with the entry (#18): an entry is kept
 * in the language the app was showing when the change was made, like any log. The app passes
 * its resources; tests that only use the String API can leave the default.
 */
class Journal(
    val router: String,
    private val sink: JournalSink,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    internal val text: (UiText) -> String = { (it as? UiText.Verbatim)?.text ?: it.toString() },
) {
    /**
     * Opens an entry for a change that is about to be sent. [diff] and [commands] are what the
     * review sheet shows; [secrets] are values typed for this change (a Wi-Fi key, a password),
     * masked wherever they turn up, the store's error text included.
     */
    fun begin(
        area: JournalArea,
        screen: String,
        title: String,
        diff: List<String> = emptyList(),
        commands: List<String> = emptyList(),
        secrets: Collection<String> = emptyList(),
    ): JournalHandle = JournalHandle(this, area, screen, title, diff, commands, secrets, clock())

    /** [begin] for a store that speaks [UiText] (#18). */
    fun begin(
        area: JournalArea,
        screen: UiText,
        title: UiText,
        diff: List<String> = emptyList(),
        commands: List<String> = emptyList(),
        secrets: Collection<String> = emptyList(),
    ): JournalHandle = begin(area, text(screen), text(title), diff, commands, secrets)

    internal fun finish(entry: JournalEntry, secrets: Collection<String>) {
        // Never thrown into the apply that reported it. Should masking fail, the entry keeps its
        // title and verdict and drops every text that might hold a secret.
        val masked = try {
            JournalMask.entry(entry, secrets)
        } catch (t: Throwable) {
            entry.copy(
                title = text(UiText.res(R.string.journal_title_area_change, UiText.res(entry.area.label))),
                why = null, readBack = null, rollback = null,
                diff = emptyList(), commands = listOf(text(UiText.res(R.string.journal_not_stored))),
            )
        }
        scope.launch { runCatching { sink.add(masked) } }
    }

    companion object {
        /** Entries kept per router; the oldest go first. */
        const val CAP = 500
    }
}

/**
 * One change on its way through a store. The first outcome wins: a store that reports twice
 * (a failure path that also reaches the common catch) still makes one entry.
 */
class JournalHandle internal constructor(
    private val journal: Journal,
    private val area: JournalArea,
    private val screen: String,
    private val title: String,
    private val diff: List<String>,
    commands: List<String>,
    private val secrets: Collection<String>,
    private val epochMs: Long,
) {
    private val done = AtomicBoolean(false)
    private val commands = commands.toMutableList()

    /** A command the store ran after [Journal.begin] that the sheet should list too (a confirm, a restart). */
    fun ran(command: String) {
        synchronized(commands) { commands += command }
    }

    fun kept(readBack: String? = null, rollback: String? = null, exitCode: Int? = 0) =
        finish(JournalResult.Kept, why = null, exitCode = exitCode, readBack = readBack, rollback = rollback)

    fun rolledBack(why: String?, rollback: String? = journal.text(UiText.res(R.string.journal_rollback_put_back)), readBack: String? = null) =
        finish(JournalResult.RolledBack, why = why, exitCode = exitIn(why), readBack = readBack, rollback = rollback)

    fun failed(why: String?, exitCode: Int? = exitIn(why), readBack: String? = null, rollback: String? = null) =
        finish(JournalResult.Failed, why = why, exitCode = exitCode, readBack = readBack, rollback = rollback)

    /** [kept] for a store that speaks [UiText] (#18): the words are stored in the language shown. */
    fun kept(readBack: UiText, rollback: UiText? = null, exitCode: Int? = 0) =
        kept(readBack = journal.text(readBack), rollback = rollback?.let(journal.text), exitCode = exitCode)

    /** [rolledBack] for a store that speaks [UiText] (#18). */
    fun rolledBack(why: UiText, rollback: UiText) =
        rolledBack(why = journal.text(why), rollback = journal.text(rollback))

    /**
     * [failed] for a store that speaks [UiText] (#18). The exit code is the caller's, never read out of the words;
     * [rollback] is the rollback line of an armed apply (common_rollback_armed).
     */
    fun failed(why: UiText, exitCode: Int? = null, rollback: UiText? = null) =
        failed(why = journal.text(why), exitCode = exitCode, rollback = rollback?.let(journal.text))

    /** A Boolean apply's verdict, the way its `afterApply(kept)` gets it. */
    fun outcome(kept: Boolean, why: String?, readBack: String? = null, rollback: String? = null) {
        if (kept) kept(readBack = readBack, rollback = rollback) else failed(why, readBack = readBack, rollback = rollback)
    }

    /**
     * A message-returning action's verdict. The app's actions say "Failed: …" (or "Couldn't …")
     * when they did not get there, and what the re-read found otherwise.
     */
    fun judge(message: String) {
        when {
            notSent(message) -> discard()
            isFailure(message) -> failed(message)
            else -> kept(readBack = message)
        }
    }

    /** [judge] for an [Outcome]: its kind decides, never its words (#18). */
    fun judge(outcome: Outcome) {
        val words = journal.text(outcome.text)
        when (outcome.kind) {
            Outcome.Kind.NotSent -> discard()
            Outcome.Kind.Failed -> failed(words, exitCode = outcome.exitCode)
            Outcome.Kind.Done -> kept(readBack = words)
        }
    }

    /** Nothing reached the router after all (a refusal before the write): no entry. */
    fun discard() {
        done.set(true)
    }

    private fun finish(result: JournalResult, why: String?, exitCode: Int?, readBack: String?, rollback: String?) {
        if (!done.compareAndSet(false, true)) return
        val shown = synchronized(commands) { commands.toList() }
        journal.finish(
            JournalEntry(
                router = journal.router,
                epochMs = epochMs,
                area = area,
                title = title,
                screen = screen,
                result = result,
                why = why?.takeIf { it.isNotBlank() },
                exitCode = exitCode,
                readBack = readBack?.takeIf { it.isNotBlank() },
                rollback = rollback,
                diff = diff,
                commands = shown,
            ),
            secrets,
        )
    }

    companion object {
        private val EXIT = Regex("""\bexit(?:ed)?\s*(?:code\s*)?\(?(\d{1,3})\b""")

        /** The exit code a store's message quotes ("exited 1", "exit 255"), if it quotes one. */
        fun exitIn(text: String?): Int? = text?.let { EXIT.find(it)?.groupValues?.get(1)?.toIntOrNull() }

        fun isFailure(message: String): Boolean {
            val m = message.trimStart()
            return FAILURE_LEADS.any { m.startsWith(it, ignoreCase = true) }
        }

        /**
         * The app's words for "nothing was sent": a second change refused while one runs, a
         * line the whitelist refused, a snapshot that failed first.
         */
        fun notSent(message: String): Boolean = NOT_SENT.any { message.contains(it, ignoreCase = true) }

        private val NOT_SENT = listOf(
            "another change is still running",
            "wait for the change under way to finish",
            "Nothing was applied",
            "so nothing was applied",
        )

        private val FAILURE_LEADS = listOf("Failed", "Couldn't", "Could not", "Can't", "Cannot", "Error", "Nothing was")
    }
}

/**
 * A message-returning action, journaled: [block] runs the action; its message decides the
 * result ([JournalHandle.judge]). A throw is a failure and is passed on. A null journal (demo
 * mode, tests) runs [block] alone.
 */
suspend fun Journal?.action(
    area: JournalArea,
    screen: String,
    title: String,
    commands: List<String>,
    diff: List<String> = emptyList(),
    secrets: Collection<String> = emptyList(),
    block: suspend () -> String,
): String {
    val handle = this?.begin(area, screen, title, diff, commands, secrets) ?: return block()
    val message = try {
        block()
    } catch (e: CancellationException) {
        handle.failed(UiText.res(R.string.journal_left_early), exitCode = null)
        throw e
    } catch (e: Exception) {
        handle.failed(e.uiText(), exitCode = JournalHandle.exitIn(e.message))
        throw e
    }
    handle.judge(message)
    return message
}

/**
 * [action] for a store that returns an [Outcome] (#18): the outcome's kind, not its wording,
 * decides the entry. [screen] and [title] are stored in the language shown at the time.
 * The String overload above goes once the last store is converted.
 */
suspend fun Journal?.action(
    area: JournalArea,
    screen: UiText,
    title: UiText,
    commands: List<String>,
    diff: List<String> = emptyList(),
    secrets: Collection<String> = emptyList(),
    block: suspend () -> Outcome,
): Outcome {
    val handle = this?.begin(area, screen, title, diff, commands, secrets) ?: return block()
    val outcome = try {
        block()
    } catch (e: CancellationException) {
        handle.failed(UiText.res(R.string.journal_left_early), exitCode = null)
        throw e
    } catch (e: Exception) {
        handle.failed(e.uiText(), exitCode = JournalHandle.exitIn(e.message))
        throw e
    }
    handle.judge(outcome)
    return outcome
}

/** [action] for a Boolean-returning one: true is kept; [why] reads the store's error after a false. */
suspend fun Journal?.actionOk(
    area: JournalArea,
    screen: String,
    title: String,
    commands: List<String>,
    diff: List<String> = emptyList(),
    secrets: Collection<String> = emptyList(),
    why: () -> String? = { null },
    readBack: () -> String? = { null },
    block: suspend () -> Boolean,
): Boolean {
    val handle = this?.begin(area, screen, title, diff, commands, secrets) ?: return block()
    val ok = try {
        block()
    } catch (e: CancellationException) {
        handle.failed(UiText.res(R.string.journal_left_early), exitCode = null)
        throw e
    } catch (e: Exception) {
        handle.failed(e.uiText(), exitCode = JournalHandle.exitIn(e.message))
        throw e
    }
    if (ok) handle.kept(readBack = readBack())
    else why()?.let { handle.failed(it) } ?: handle.failed(UiText.res(R.string.journal_not_taken))
    return ok
}

/**
 * Masks secrets out of what is about to be stored. Two passes: the values the store knows were
 * typed for this change, wherever they appear (quoted the way [com.vivekkaushik.wrtpulse.ops.Commands]
 * quotes them too); then every shape a secret takes in what the app writes — uci options that
 * hold one, WireGuard config lines, PEM private keys, SSH key blobs, credentials in URLs and
 * headers. Over-masking is fine; this only ever has to err one way.
 */
object JournalMask {
    const val MASK = "••••••••"

    /** Longest stored command line; a longer script keeps its head. */
    const val MAX_LINE = 4_000
    const val MAX_LINES = 120
    const val MAX_TEXT = 600

    /** uci options that hold a secret, in every config the app writes. */
    private val SECRET_OPTIONS = listOf(
        "key", "key1", "key2", "key3", "key4", "password", "passwd", "psk", "sae_password", "wpa_psk",
        "wpa_passphrase", "private_key", "preshared_key", "secret", "auth_secret", "acct_secret",
        "shared_secret", "token", "api_key", "apikey", "auth_key", "priv_key", "priv_key_pwd",
        "password2", "update_url", "param_enc", "pin", "wps_pin",
    ).joinToString("|")

    private val SECRET_SET = SECRET_OPTIONS.split('|').toSet()

    /** Whether a uci option name holds a secret. */
    fun isSecretOption(name: String): Boolean = name.lowercase() in SECRET_SET

    /** A uci value: single-quoted with uci's `'\''` escape, double-quoted, or a bare word. */
    // Unrolled loops (`[^']*(?:'\\''[^']*)*`), not `(?:a|b)*`: java.util.regex recurses once per turn of
    // an alternation loop, and a long script after an unclosed quote would overflow the stack.
    private const val VALUE = """'[^']*(?:'\\''[^']*)*'?|"[^"\\]*(?:\\.[^"\\]*)*"?|[^\s;&|)]+"""

    private val PATTERNS: List<Pair<Regex, String>> = listOf(
        // PEM private keys, whole, even cut off before their END line.
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?(?:-----END [A-Z0-9 ]*PRIVATE KEY-----|$)""") to
            "-----BEGIN PRIVATE KEY----- $MASK -----END PRIVATE KEY-----",
        // uci show / set / batch / changes: wireless.default_radio0.key='…', +ddns.x.password=…
        Regex("""(?i)(\.(?:$SECRET_OPTIONS)\s*=\s*)($VALUE)""") to "$1'$MASK'",
        // /etc/config syntax: option key '…', list key '…'
        Regex("""(?i)(\b(?:option|list)\s+(?:$SECRET_OPTIONS)\s+)($VALUE)""") to "$1'$MASK'",
        // Shell assignments and flags: PASSWORD=…, --password=…, key=…
        Regex("""(?i)((?:^|[\s;'"(-])-{0,2}(?:password|passwd|pass|pwd|psk|secret|token|key|private_key|preshared_key|api_key|apikey)\s*=\s*)($VALUE)""") to "$1'$MASK'",
        // WireGuard config: PrivateKey = …, PresharedKey = …
        Regex("""(?im)^(\s*(?:PrivateKey|PresharedKey)\s*=\s*)(\S+)""") to "$1$MASK",
        // wg set … private-key …, preshared-key …
        Regex("""(?i)(\b(?:private|preshared)[-_]key\s+)(\S+)""") to "$1$MASK",
        // SSH public key blobs: the type and the comment stay, the key goes.
        Regex("""((?:ssh-(?:rsa|dss|ed25519)|ecdsa-sha2-nistp\d+|sk-[\w@.-]+)\s+)([A-Za-z0-9+/]{16,}={0,3})""") to "$1$MASK",
        // A bare SSH key blob (an authorized_keys removal matches on it): they all open with AAAA.
        Regex("""\bAAAA[A-Za-z0-9+/]{40,}={0,3}""") to MASK,
        // Credentials in a URL: https://user:pass@host, ?token=…&password=…
        Regex("""(://[^/\s:@'"]+:)([^@\s/'"]+)(@)""") to "$1$MASK$3",
        Regex("""(?i)([?&](?:token|password|pass|pwd|passwd|key|secret|apikey|api_key|auth|access_token|sig|signature)=)([^&'"\s]+)""") to "$1$MASK",
        // Authorization headers and curl -u user:pass
        Regex("""(?i)(Authorization:\s*\w+\s+)([^'"\s]+)""") to "$1$MASK",
        Regex("""((?:^|\s)-u\s+'?[^:\s']+:)([^'\s]+)""") to "$1$MASK",
    )

    /** [text] with every secret masked. */
    fun mask(text: String, secrets: Collection<String> = emptyList()): String {
        var out = text
        // Longest first, so a secret that contains another is masked whole.
        secrets.filter { it.length >= 4 }.sortedByDescending { it.length }.forEach { s ->
            out = out.replace(s, MASK)
            val quoted = s.replace("'", "'\\''")
            if (quoted != s) out = out.replace(quoted, MASK)
        }
        PATTERNS.forEach { (re, with) -> out = re.replace(out, with) }
        return out
    }

    private fun line(text: String, secrets: Collection<String>): String {
        val masked = mask(text, secrets)
        return if (masked.length <= MAX_LINE) masked
        else masked.take(MAX_LINE) + " … (${masked.length - MAX_LINE} more characters)"
    }

    private fun short(text: String?, secrets: Collection<String>): String? =
        text?.let { mask(it, secrets) }?.let { if (it.length <= MAX_TEXT) it else it.take(MAX_TEXT) + " …" }

    private fun lines(list: List<String>, secrets: Collection<String>): List<String> {
        val kept = list.take(MAX_LINES).map { line(it, secrets) }
        return if (list.size <= MAX_LINES) kept else kept + "… ${list.size - MAX_LINES} more lines"
    }

    /** The whole entry masked and capped, every text field of it. */
    fun entry(e: JournalEntry, secrets: Collection<String> = emptyList()): JournalEntry = e.copy(
        title = short(e.title, secrets).orEmpty(),
        screen = short(e.screen, secrets).orEmpty(),
        why = short(e.why, secrets),
        readBack = short(e.readBack, secrets),
        rollback = short(e.rollback, secrets),
        diff = lines(e.diff, secrets),
        commands = lines(e.commands, secrets),
    )
}

/** Titles for staged uci changes, from the review sheet's `- path='old'` / `+ path='new'` lines. */
object JournalTitles {
    private val LINE = Regex("""^([+-])\s*([^=\s]+)(?:=(.*))?$""")

    /** uci batch lines as diff lines: `set a='b'` → `+ a='b'`, `delete a` → `- a`. */
    fun batch(ops: List<String>): List<String> = ops.mapNotNull { op ->
        val verb = op.substringBefore(' ')
        val rest = op.substringAfter(' ', "")
        when (verb) {
            "set", "add" -> "+ $rest"
            "add_list" -> "+ ${rest.replaceFirst("=", " += ")}"
            "del_list" -> "- ${rest.replaceFirst("=", " -= ")}"
            "delete" -> "- $rest"
            "rename", "reorder" -> "~ $verb $rest"
            "" -> null
            else -> op
        }
    }

    /** The `±` lines of a review sheet's diff. */
    fun diff(lines: List<Pair<String, Boolean>>): List<String> = lines.map { (line, added) ->
        if (line.startsWith("+") || line.startsWith("-")) line else (if (added) "+ " else "- ") + line
    }

    /**
     * One option changed: "radio0.channel 6 → 11"; one section added or removed: "Added
     * firewall.block_printer"; otherwise "[subject] · N changes". A secret option is named,
     * never quoted. A store stores it with `journal.text(…)`, in the language shown (#18).
     */
    fun of(subject: UiText, diff: List<String>): UiText {
        val parsed = diff.mapNotNull { LINE.matchEntire(it.trim())?.groupValues }
        val paths = parsed.map { it[2] }.distinct()
        if (paths.size == 1) {
            val path = paths.single()
            val leaf = path.substringAfterLast('.')
            val old = parsed.firstOrNull { it[1] == "-" }?.get(3)?.let(::unquote)
            val new = parsed.firstOrNull { it[1] == "+" }?.get(3)?.let(::unquote)
            // `wireless.radio0.channel` reads as `radio0.channel`; the Wi-Fi sheet's paths have no config name to drop.
            val name = if (path.substringBefore('.') in CONFIGS) path.substringAfter('.').ifEmpty { path } else path
            return when {
                JournalMask.isSecretOption(leaf) -> UiText.res(R.string.journal_title_changed, name)
                old != null && new != null -> UiText.res(R.string.journal_title_from_to, name, old.ifEmpty { "''" }, new.ifEmpty { "''" })
                new != null -> UiText.res(R.string.journal_title_set_to, name, new.ifEmpty { "''" })
                parsed.any { it[1] == "-" } && parsed.none { it[1] == "+" } -> UiText.res(R.string.journal_title_removed, name)
                else -> UiText.plural(R.plurals.journal_title_changes, 1, subject, 1)
            }
        }
        // A new section and its options: "Added firewall.block_printer (6 options)".
        val sections = paths.map { it.split('.').take(2).joinToString(".") }.distinct()
        if (sections.size == 1 && parsed.all { it[1] == "+" }) {
            return UiText.plural(R.plurals.journal_title_added, parsed.size, sections.single(), parsed.size)
        }
        val n = diff.count { it.startsWith("+") || it.startsWith("-") }.coerceAtLeast(paths.size)
        return UiText.plural(R.plurals.journal_title_changes, n, subject, n)
    }

    private fun unquote(v: String): String = v.trim().removeSurrounding("'").take(40)

    private val CONFIGS = setOf(
        "wireless", "network", "firewall", "dhcp", "system", "ddns", "upnpd", "sqm", "nlbwmon", "dropbear", "uhttpd", "adblock",
    )
}

// ---- storage ----

fun JournalEntry.toEntity(): JournalEntity = JournalEntity(
    id = id,
    router = router,
    epochMs = epochMs,
    area = area.name,
    title = title,
    screen = screen,
    result = result.name,
    why = why,
    exitCode = exitCode,
    readBack = readBack,
    rollback = rollback,
    diff = JSONArray(diff).toString(),
    commands = JSONArray(commands).toString(),
)

fun JournalEntity.toEntry(): JournalEntry = JournalEntry(
    id = id,
    router = router,
    epochMs = epochMs,
    area = JournalArea.entries.firstOrNull { it.name == area } ?: JournalArea.System,
    title = title,
    screen = screen,
    result = JournalResult.entries.firstOrNull { it.name == result } ?: JournalResult.Failed,
    why = why,
    exitCode = exitCode,
    readBack = readBack,
    rollback = rollback,
    diff = jsonList(diff),
    commands = jsonList(commands),
)

private fun jsonList(text: String): List<String> = runCatching {
    val a = JSONArray(text)
    List(a.length()) { a.optString(it) }
}.getOrDefault(emptyList())

/** The app's sink: one Room insert, trimmed to [Journal.CAP] in the same transaction. */
class RoomJournalSink(private val dao: JournalDao) : JournalSink {
    override suspend fun add(entry: JournalEntry) {
        dao.add(entry.toEntity(), Journal.CAP)
    }

    fun entries(router: String): Flow<List<JournalEntry>> = dao.forRouter(router).map { rows -> rows.map { it.toEntry() } }
}
