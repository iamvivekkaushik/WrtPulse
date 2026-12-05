package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import java.security.MessageDigest

/** What root's entry says about logging in with a password. */
enum class RootPasswordStatus {
    /** The hash field is empty: no password at all. Fresh OpenWrt ships like this. */
    BLANK,

    /** A hash is there. */
    SET,

    /** `!` or `*` in front: password logins as root are refused outright. */
    LOCKED,

    /** Could not be read — not root, no entry, or the hash lives where the app cannot see it. */
    UNKNOWN,
}

/** Root's account as the router describes it, with the hash already reduced to what the app needs. */
data class RootAccount(
    val status: RootPasswordStatus,
    /**
     * A short digest of the hash field, so a re-read can tell that passwd really rewrote it.
     * Never shown; the hash itself is not kept.
     */
    val fingerprint: String? = null,
    /** Days since 1970 of the last change (shadow's third field), when the router recorded one. */
    val lastChangedDay: Long? = null,
    /** Where the answer came from: "/etc/shadow" or "/etc/passwd". */
    val source: String? = null,
)

/** Everything [Commands.ROOT_PASSWORD_READ] says. */
data class RootPasswordInfo(
    val account: RootAccount,
    /** Where `command -v passwd` found it, or null when the router has none. */
    val passwdPath: String? = null,
    /** What that path resolves to — `/bin/busybox` on stock OpenWrt. */
    val passwdTarget: String? = null,
    val auth: DropbearAuth = DropbearAuth(),
    /** Lines in dropbear's authorized_keys: keys that can log in. */
    val keys: Int = 0,
) {
    val status: RootPasswordStatus get() = account.status

    /**
     * Whether dropbear lets root in with a password. Both switches have to allow it: `-s`
     * (PasswordAuth off) refuses every password, `-g` (RootPasswordAuth off) refuses root's.
     * An unset option is dropbear's default, which is on.
     */
    val rootPasswordLogin: Boolean get() = auth.passwordAuth != false && auth.rootPasswordAuth != false

    val hasPasswd: Boolean get() = passwdPath != null
}

/** The strength hint under the new-password field: how many of four segments, and in words (null at level 0). */
data class PasswordStrength(val level: Int, val words: UiText?)

object RootPassword {

    /** [Commands.ROOT_PASSWORD_READ]'s markers in place of a shadow line. Never the start of a real one. */
    const val ABSENT = "#absent"
    const val UNREADABLE = "#unreadable"

    /** Sections of [Commands.ROOT_PASSWORD_READ] → what the screen and the nudge need. */
    fun parse(sections: Map<String, String>): RootPasswordInfo {
        val tool = sections["tool"].orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        return RootPasswordInfo(
            account = account(sections["shadow"].orEmpty(), sections["passwd"].orEmpty()),
            passwdPath = tool.getOrNull(0),
            passwdTarget = tool.getOrNull(1)?.takeIf { it != tool.getOrNull(0) },
            auth = Parsers.dropbearAuth(sections["dropbear"].orEmpty()),
            keys = sections["keys"].orEmpty().trim().lines().firstOrNull()?.trim()?.toIntOrNull() ?: 0,
        )
    }

    /**
     * Root's status from its /etc/shadow line, falling back to /etc/passwd.
     *
     * /etc/shadow decides when it has a root line. A router without one — no shadow file, or
     * none readable — keeps the hash in /etc/passwd's second field, where `x` means "look in
     * shadow" and so says nothing the app can use.
     */
    fun account(shadow: String, passwd: String): RootAccount {
        val shadowLine = rootLine(shadow)
        if (shadowLine != null) {
            val fields = shadowLine.split(':')
            val hash = fields.getOrElse(1) { "" }
            return RootAccount(
                status = classify(hash),
                fingerprint = fingerprint(hash),
                lastChangedDay = fields.getOrNull(2)?.trim()?.toLongOrNull()?.takeIf { it > 0 },
                source = "/etc/shadow",
            )
        }
        val passwdLine = rootLine(passwd) ?: return RootAccount(RootPasswordStatus.UNKNOWN)
        val hash = passwdLine.split(':').getOrElse(1) { "" }
        if (hash == "x") return RootAccount(RootPasswordStatus.UNKNOWN, source = "/etc/shadow")
        return RootAccount(classify(hash), fingerprint(hash), source = "/etc/passwd")
    }

    /** Only a line for the user `root` exactly — never `rootfoo`, never a marker. */
    private fun rootLine(text: String): String? =
        text.lineSequence().map { it.trimEnd('\r') }.firstOrNull { it.startsWith("root:") }

    private fun classify(hash: String): RootPasswordStatus = when {
        hash.isEmpty() -> RootPasswordStatus.BLANK
        hash.startsWith("!") || hash.startsWith("*") -> RootPasswordStatus.LOCKED
        else -> RootPasswordStatus.SET
    }

    /** Twelve hex digits of SHA-256 over the hash field: enough to notice a change, useless for anything else. */
    private fun fingerprint(hash: String): String? {
        if (hash.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256").digest(hash.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    /**
     * Why the typed password cannot be sent, or null when it can. Empty is refused: blanking
     * root's password is not something this screen does. A line break would end passwd's
     * first answer early and turn the rest into its second, so control characters are out.
     * Nothing else is guessed at — length or alphabet limits are left to the fresh login,
     * which is the real test of what passwd stored.
     */
    fun problem(password: CharSequence, repeat: CharSequence): UiText? = when {
        password.isEmpty() -> UiText.res(R.string.rootpw_problem_empty)
        password.any { it.isISOControl() } -> UiText.res(R.string.rootpw_problem_control)
        repeat.isEmpty() -> UiText.res(R.string.rootpw_problem_repeat)
        !sameChars(password, repeat) -> UiText.res(R.string.rootpw_mismatch)
        else -> null
    }

    /** Compared character by character, so no String copy of either is made. */
    fun sameChars(a: CharSequence, b: CharSequence): Boolean {
        if (a.length != b.length) return false
        for (i in a.indices) if (a[i] != b[i]) return false
        return true
    }

    private val COMMON = setOf(
        "password", "passw0rd", "admin", "administrator", "root", "toor", "openwrt", "letmein",
        "qwerty", "qwertyuiop", "welcome", "changeme", "default", "router", "iloveyou",
    )

    /**
     * A hint, not a rule: busybox passwd lets root keep a weak password, and so does this
     * screen. Length counts most; mixing letters, digits and symbols earns a step. Anything
     * that is one character repeated, a run like 12345678, or a word every guesser tries
     * first is easy to guess whatever its length.
     */
    fun strength(password: CharSequence): PasswordStrength {
        val n = password.length
        if (n == 0) return PasswordStrength(0, null)
        val lower = password.toString().lowercase()
        val obvious = password.all { it == password[0] } ||
            isRun(password) ||
            COMMON.any { lower == it || lower.trimEnd { c -> c.isDigit() } == it }
        val kinds = listOf(
            password.any { it.isLowerCase() },
            password.any { it.isUpperCase() },
            password.any { it.isDigit() },
            password.any { !it.isLetterOrDigit() },
        ).count { it }
        val level = when {
            obvious || n < 8 -> 1
            n >= 20 || (n >= 16 && kinds >= 3) -> 4
            n >= 12 || kinds >= 3 -> 3
            else -> 2
        }
        val words = when (level) {
            1 -> R.plurals.rootpw_strength_1
            2 -> R.plurals.rootpw_strength_2
            3 -> R.plurals.rootpw_strength_3
            else -> R.plurals.rootpw_strength_4
        }
        return PasswordStrength(level, UiText.plural(words, n))
    }

    /** 12345678, abcdefg, 87654321: each character one step from the last. */
    private fun isRun(s: CharSequence): Boolean {
        if (s.length < 4) return false
        val step = s[1] - s[0]
        if (step != 1 && step != -1) return false
        for (i in 2 until s.length) if (s[i] - s[i - 1] != step) return false
        return true
    }

    /**
     * Anything the router said back, with the password masked out wherever it appears. Busybox
     * passwd does not echo what it reads, but a message on its way to the screen is not the
     * place to find out that some other passwd does.
     */
    fun scrub(text: String, password: CharArray?): String {
        if (password == null || password.isEmpty() || text.isEmpty()) return text
        val secret = String(password)
        return if (text.contains(secret)) text.replace(secret, "••••••") else text
    }

    /**
     * [scrub] through a message (#18): every piece that came from outside the app — the
     * router's words, an exception's — is scrubbed, however deep in the arguments it sits.
     */
    fun scrub(text: UiText, password: CharArray?): UiText = when (text) {
        is UiText.Verbatim -> UiText.verbatim(scrub(text.text, password))
        is UiText.Res -> text.copy(args = text.args.map { scrubArg(it, password) })
        is UiText.Plural -> text.copy(args = text.args.map { scrubArg(it, password) })
    }

    private fun scrubArg(arg: Any, password: CharArray?): Any = when (arg) {
        is UiText -> scrub(arg, password)
        is String -> scrub(arg, password)
        else -> arg
    }
}

/**
 * Which routers the user told to stop nagging about a blank root password, by identity.
 * Pure, so it can be tested off the device; the app keeps it in its prefs.
 */
data class RootNudgeLedger(val dismissed: Set<String> = emptySet()) {

    /** The card belongs on this router's Dashboard: root is blank and nobody said to leave it. */
    fun shows(identity: String?, status: RootPasswordStatus?): Boolean =
        identity != null && status == RootPasswordStatus.BLANK && identity !in dismissed

    fun dismiss(identity: String): RootNudgeLedger =
        if (identity in dismissed) this else copy(dismissed = dismissed + identity)

    /**
     * The router was read. Once root has a password, a dismissal has done its job and is let
     * go: if the password is ever blank again — a reset that kept the same entry — the card
     * comes back, because the user never chose to ignore that.
     */
    fun seen(identity: String, status: RootPasswordStatus): RootNudgeLedger =
        if (status == RootPasswordStatus.SET && identity in dismissed) copy(dismissed = dismissed - identity) else this
}
