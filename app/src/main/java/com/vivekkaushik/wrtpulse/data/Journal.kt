package com.vivekkaushik.wrtpulse.data

import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.db.JournalDao
import com.vivekkaushik.wrtpulse.db.JournalEntity
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.exitCode
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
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
 * its resources; tests pass the English (TestStrings).
 */
class Journal(
    val router: String,
    private val sink: JournalSink,
    private val scope: CoroutineScope,
    // Required, with no default: a fallback would store a resource's toString ("Res(id=…)")
    // for every title and reason, and nothing would fail until someone read the entries.
    internal val text: (UiText) -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Opens an entry for a change that is about to be sent. [diff] and [commands] are what the
     * review sheet shows; [secrets] are values typed for this change (a Wi-Fi key, a password),
     * masked wherever they turn up, the store's error text included. [screen] and [title] are
     * stored in the language shown (#18).
     */
    fun begin(
        area: JournalArea,
        screen: UiText,
        title: UiText,
        diff: List<String> = emptyList(),
        commands: List<String> = emptyList(),
        secrets: Collection<String> = emptyList(),
    ): JournalHandle = JournalHandle(this, area, text(screen), text(title), diff, commands, secrets, clock())

    internal fun finish(entry: JournalEntry, secrets: Collection<String>) {
        // Never thrown into the apply that reported it. Should masking fail, the entry keeps its
        // title and verdict and drops every text that might hold a secret.
        val masked = try {
            JournalMask.entry(entry, secrets, text)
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

    private fun kept(readBack: String?, rollback: String?, exitCode: Int?) =
        finish(JournalResult.Kept, why = null, exitCode = exitCode, readBack = readBack, rollback = rollback)

    private fun failed(why: String?, exitCode: Int?, rollback: String?) =
        finish(JournalResult.Failed, why = why, exitCode = exitCode, readBack = null, rollback = rollback)

    /** The change took: [readBack] is what the re-read found. The words are stored in the language shown (#18). */
    fun kept(readBack: UiText? = null, rollback: UiText? = null, exitCode: Int? = 0) =
        kept(readBack = readBack?.let(journal.text), rollback = rollback?.let(journal.text), exitCode = exitCode)

    /** The router put the old config back: [why] it did, and the rollback line. [exitCode] is the failed command's, when one failed. */
    fun rolledBack(why: UiText, rollback: UiText, exitCode: Int? = null) =
        finish(JournalResult.RolledBack, why = journal.text(why), exitCode = exitCode, readBack = null, rollback = journal.text(rollback))

    /**
     * The change did not take. The exit code is the caller's, never read out of the words;
     * [rollback] is the rollback line of an armed apply (common_rollback_armed).
     */
    fun failed(why: UiText, exitCode: Int? = null, rollback: UiText? = null) =
        failed(why = journal.text(why), exitCode = exitCode, rollback = rollback?.let(journal.text))

    /** A message-returning action's verdict: the [Outcome]'s kind decides, never its words (#18). */
    fun judge(outcome: Outcome) {
        val words = journal.text(outcome.text)
        when (outcome.kind) {
            Outcome.Kind.NotSent -> discard()
            Outcome.Kind.Failed -> failed(words, exitCode = outcome.exitCode, rollback = null)
            Outcome.Kind.Done -> kept(readBack = words, rollback = null, exitCode = 0)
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
}

/**
 * For a store that opens its handle itself, as [action] does for its own: if the coroutine
 * that opened it is cancelled before the entry is closed (a tab tap cancels the screen's scope,
 * and a [CancellationException] passes every `catch (e: SshException)`), the entry is closed as
 * `journal_left_early` instead of dropped. An entry already closed stays as it is; so does a
 * handle a store keeps in a field, which a later task then cannot close under its own text.
 * [rollback] is read when the cancel lands: what a store that arms one has armed by then
 * (null for none). A store whose pre-apply snapshot runs first calls this only once it is
 * done, so leaving during the snapshot, before anything is sent, writes no entry.
 */
suspend fun JournalHandle?.closeOnCancel(rollback: () -> UiText? = { null }): JournalHandle? {
    val handle = this ?: return null
    currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
        if (cause is CancellationException) handle.failed(UiText.res(R.string.journal_left_early), exitCode = null, rollback = rollback())
    }
    return handle
}

/**
 * [runCatching] for a command whose answer the journal entry reports, as a confirm or a rollback
 * is: a [CancellationException] is passed on, not caught as the command's failure. Caught, the
 * caller would go on as if the command had run or failed, and write that, while the router
 * never heard it; passed on, [closeOnCancel] writes what was armed when the cancel landed.
 */
inline fun <T> runCatchingUnlessCancelled(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}

/**
 * An action that returns an [Outcome], journaled: [block] runs it; the outcome's kind, not its
 * wording, decides the entry (#18). A throw is a failure and is passed on. A null journal (demo
 * mode, tests) runs [block] alone. [screen] and [title] are stored in the language shown.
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
        handle.failed(e.uiText(), exitCode = e.exitCode())
        throw e
    }
    handle.judge(outcome)
    return outcome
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

    private fun line(text: String, secrets: Collection<String>, words: (UiText) -> String): String {
        val masked = mask(text, secrets)
        return if (masked.length <= MAX_LINE) masked
        else words(UiText.plural(R.plurals.journal_cut_chars, masked.length - MAX_LINE, masked.take(MAX_LINE), masked.length - MAX_LINE))
    }

    private fun short(text: String?, secrets: Collection<String>): String? =
        text?.let { mask(it, secrets) }?.let { if (it.length <= MAX_TEXT) it else it.take(MAX_TEXT) + " …" }

    private fun lines(list: List<String>, secrets: Collection<String>, words: (UiText) -> String): List<String> {
        val kept = list.take(MAX_LINES).map { line(it, secrets, words) }
        val more = list.size - MAX_LINES
        return if (more <= 0) kept else kept + words(UiText.plural(R.plurals.journal_cut_lines, more))
    }

    /**
     * The whole entry masked and capped, every text field of it. [words] says "… 3 more lines"
     * in the language the entry is stored in (the journal's resolver).
     */
    fun entry(e: JournalEntry, secrets: Collection<String> = emptyList(), words: (UiText) -> String): JournalEntry = e.copy(
        title = short(e.title, secrets).orEmpty(),
        screen = short(e.screen, secrets).orEmpty(),
        why = short(e.why, secrets),
        readBack = short(e.readBack, secrets),
        rollback = short(e.rollback, secrets),
        diff = lines(e.diff, secrets, words),
        commands = lines(e.commands, secrets, words),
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
