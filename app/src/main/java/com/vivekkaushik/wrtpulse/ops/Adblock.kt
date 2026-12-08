package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.TextDates
import com.vivekkaushik.wrtpulse.text.UiText
import java.time.LocalDate
import java.util.Locale

// DNS ad-blocking on the Network hub: adblock (the package), read, switched and allow-listed;
// AdGuard Home, adblock-lean and adblock-fast detected, so the app never offers a second blocker
// on top of one.
//
// What this follows, from the openwrt-25.12 branch of openwrt/packages (adblock 4.5.11), checked
// against 4.4.2 (24.10) and 4.2.3 (23.05) where they differ:
// - files/adblock.init: `status` prints the runtime JSON as "  + key : value" lines. `suspend`,
//   `resume` and `reload` only hand procd an instance (`rc_procd start_service <action>`) and
//   return. While another adblock instance is alive, the init exits 1 and prints nothing, and
//   start_service does nothing at all unless rc.d starts adblock (`/etc/init.d/adblock enabled`).
// - files/adblock.sh: f_switch acts only on enabled → paused (suspend) and paused → enabled
//   (resume). Suspend moves the blocklist out of the DNS backend's way and restarts it; nothing
//   in /etc/config/adblock changes. A reload re-runs f_main over the feeds and sets the status
//   back to enabled, which also ends a suspend.
// - f_report: `report gen` builds the report from the tcpdump ring; `report json` only prints
//   the last one built, in an array since 4.4 and as a bare object in 4.2. Blocked is the
//   NXDOMAIN answers in that capture.
// - f_jsnup: while a run builds, 4.5 writes `processing`; 4.4 and before write `running`.
// - f_chkdom: what adblock keeps of an allowlist line ([Adblock.checkDomain]). Before 4.4.3
//   there was none, and the releases read the list with a rule of their own
//   ([Adblock.lettersOnlyTld]).

/** `adblock_status` in adblock's runtime information. */
enum class AdblockStatus(val word: String) {
    ENABLED("enabled"),
    PAUSED("paused"),

    /** A run is building the lists: `processing` since 4.5, `running` in 4.4 and before. */
    PROCESSING("processing"),
    DISABLED("disabled"),
    STOPPED("stopped"),
    ERROR("error"),

    /** A word this app doesn't know. */
    UNKNOWN("unknown"),

    /**
     * `status` has no runtime information: adblock hasn't run since boot. Its [word] is never
     * shown: [Adblock.reads] puts the app's own words there.
     */
    NONE("no runtime information");

    companion object {
        /** What 4.4 and before write for [PROCESSING]. */
        private const val RUNNING = "running"

        fun of(word: String?): AdblockStatus {
            val w = word?.trim()?.lowercase().orEmpty()
            if (w == RUNNING) return PROCESSING
            return entries.firstOrNull { it.word == w && it != UNKNOWN && it != NONE } ?: UNKNOWN
        }
    }
}

/** What `/etc/init.d/adblock status` says. */
data class AdblockRuntime(
    val status: AdblockStatus,
    /** The word the router printed for `adblock_status`, as it printed it. */
    val statusWord: String? = null,
    /** `backend_ver` (4.5) or `adblock_version` (4.2 to 4.4). */
    val version: String? = null,
    /** `blocked_domains`. adblock writes 0 here while it is paused or building its lists. */
    val domains: Long? = null,
    /** The DNS backend's name, the first word of `dns_backend`: dnsmasq, unbound, named, kresd, smartdns. */
    val dns: String? = null,
    /** The interface tcpdump captures on for the report, from `run_ifaces`. */
    val reportIface: String? = null,
    /** When the last run ended, `YYYY-MM-DD HH:MM:SS` on the router's clock, from `last_run`. */
    val lastRun: String? = null,
)

/** One name in the report's top blocked list. */
data class BlockedName(val domain: String, val count: Long)

/**
 * adblock's last DNS report: the queries tcpdump captured from [startDate] [startTime] to
 * [endDate] [endTime], on the router's clock, as of the last `report gen`. Only what the page
 * shows is kept; the report's request list and its client list never reach the state.
 */
data class AdblockReport(
    val startDate: String,
    val startTime: String,
    val endDate: String,
    val endTime: String,
    /** Queries answered in the window. */
    val total: Long,
    /** NXDOMAIN answers among them: what adblock blocked, and names that don't exist. */
    val blocked: Long,
    val topBlocked: List<BlockedName>,
)

/** AdGuard Home as the router has it. Only its listen address leaves the router, never its config. */
data class AghInfo(
    /** Where `AdGuardHome` is; null when it isn't on PATH. */
    val binary: String? = null,
    val running: Boolean = false,
    /** `http.address` from its config (`bind_host:bind_port` on old configs), as written. */
    val address: String? = null,
) {
    val present: Boolean get() = binary != null || running
}

/** One read of [Commands.ADBLOCK_STATE]. */
data class AdblockState(
    /** The router's clock at the read, `YYYY-MM-DD HH:MM:SS`. */
    val now: String? = null,
    /** adblock's init script and adblock.sh are both there. */
    val installed: Boolean = false,
    /** rc.d starts adblock; without it, start, suspend, resume and reload do nothing. */
    val bootEnabled: Boolean = false,
    /** `adb_enabled` in uci; '0' keeps adblock from running at all. */
    val uciEnabled: String? = null,
    /** `adb_report` in uci: '1' runs the tcpdump capture the report is built from. */
    val uciReport: String? = null,
    /** tcpdump or tcpdump-mini is on the router. */
    val tcpdump: Boolean = false,
    /** null when adblock isn't installed. */
    val runtime: AdblockRuntime? = null,
    /**
     * The allowlist adblock reads: the one its version names ([Adblock.allowlistOf]), else the
     * one on the router ([Adblock.ALLOWLIST], then [Adblock.WHITELIST]); null when neither is known.
     */
    val allowlistFile: String? = null,
    /** The names in its first 2000 lines, as adblock reads them: trimmed, lower case, only what it keeps. */
    val allowlist: List<String> = emptyList(),
    /** Other blockers' init scripts: adblock-lean, adblock-fast, adguardhome. */
    val others: Set<String> = emptySet(),
    val agh: AghInfo = AghInfo(),
) {
    val reportsOn: Boolean get() = uciReport?.trim() == "1"
    val status: AdblockStatus get() = runtime?.status ?: AdblockStatus.NONE
    val lean: Boolean get() = Adblock.LEAN in others
    val fast: Boolean get() = Adblock.FAST in others
    val aghPresent: Boolean get() = agh.present || Adblock.AGH in others

    /** Any blocker at all is on the router, so nothing is offered for install. */
    val anyBlocker: Boolean get() = installed || aghPresent || lean || fast
}

/** What the switch runs: adblock's own suspend and resume. */
enum class AdblockSwitch(val action: String) {
    SUSPEND("suspend"),
    RESUME("resume"),
}

/** Why the allow field's text can't go on the allowlist, or the name that can. */
sealed interface DomainCheck {
    data class Ok(val domain: String) : DomainCheck
    data class Bad(val reason: UiText) : DomainCheck
}

/** Where AdGuard Home's own page is, from the phone. */
sealed interface AghPage {
    data class At(val url: String) : AghPage

    /** It listens on loopback only, so the phone can't reach it. */
    data class LocalOnly(val address: String) : AghPage

    /** Its config didn't give an address the app could read. */
    data object Unknown : AghPage
}

object Adblock {

    /** The package the install offer names: the lightest of the three. */
    const val PACKAGE = "adblock"

    /** The allowlist since adblock 4.4 (there was no 4.3). */
    const val ALLOWLIST = "/etc/adblock/adblock.allowlist"

    /** The same file under its old name, in 4.2 (OpenWrt 23.05) and before. */
    const val WHITELIST = "/etc/adblock/adblock.whitelist"

    const val LEAN = "adblock-lean"
    const val FAST = "adblock-fast"
    const val AGH = "adguardhome"

    /** AdGuard Home's own name for itself: a brand, the same in every language. */
    const val AGH_NAME = "AdGuard Home"

    /**
     * The allowlist file a write goes to: the one adblock's version reads ([allowlistOf]), else
     * the one on the router, else the current name.
     */
    fun allowlistFor(s: AdblockState): String = allowlistOf(s.runtime?.version) ?: s.allowlistFile ?: ALLOWLIST

    // ---- the version ----

    private val VERSION = Regex("""^(\d{1,3})\.(\d{1,3})(?:\.(\d{1,3}))?""")

    /** "4.5.11-r1" → 4_005_011, so releases compare as numbers; null when it isn't a version. */
    private fun versionCode(version: String?): Int? {
        val m = VERSION.find(version?.trim().orEmpty()) ?: return null
        val (major, minor, patch) = m.destructured
        return major.toInt() * 1_000_000 + minor.toInt() * 1_000 + (patch.toIntOrNull() ?: 0)
    }

    /**
     * The allowlist adblock [version] reads: adblock.whitelist before 4.4, adblock.allowlist from
     * 4.4 on; null when the version is unknown.
     */
    fun allowlistOf(version: String?): String? =
        versionCode(version)?.let { if (it < 4_004_000) WHITELIST else ALLOWLIST }

    /**
     * Whether this adblock keeps an allowlist name only when its last label is letters. Before
     * 4.4.3 adblock had no f_chkdom: the releases on 22.03 (4.1.5), 23.05 (4.2.3) and 24.10
     * (4.4.2) read the list with `^([[:alnum:]_-]{1,63}\.)+[[:alpha:]]+([[:space:]]|$)`, so they
     * drop a name like shop.example.xn--p1ai without a word. When the [version] is unknown, the
     * [file] says: adblock.whitelist is 4.2's. 4.4.3 and 4.4.4, in snapshots only, had rules of
     * their own, which this doesn't follow.
     */
    fun lettersOnlyTld(version: String?, file: String?): Boolean =
        versionCode(version)?.let { it < 4_004_003 } ?: (file == WHITELIST)

    /** [lettersOnlyTld] for the router as last read. */
    fun lettersOnlyTld(s: AdblockState): Boolean = lettersOnlyTld(s.runtime?.version, s.allowlistFile)

    // ---- the allowlist ----

    /** adblock's own test of a name, from f_chkdom: ASCII, labels that don't start or end with a dash, a TLD that starts with a letter. */
    private val CHKDOM = Regex("""^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)*[a-z]([a-z0-9-]*[a-z0-9])?$""")

    /**
     * A lower-case name adblock keeps: [CHKDOM], at most 253 characters, labels of at most 63;
     * where [lettersOnlyTld], also a dot and a last label of letters only.
     */
    fun keeps(name: String, lettersOnlyTld: Boolean = false): Boolean =
        name.length <= 253 && CHKDOM.matches(name) && name.split('.').all { it.length <= 63 } &&
            (!lettersOnlyTld || ('.' in name && name.substringAfterLast('.').all { it in 'a'..'z' }))

    /**
     * Whether [raw] is a name adblock keeps on its allowlist, and the name as adblock reads it.
     *
     * adblock lowercases a line, then drops it without a word unless it passes [CHKDOM], is at
     * most 253 characters with labels of at most 63, and isn't localhost or loopback. A line it
     * drops would look like a success here, so the same test runs first. Two refusals are this
     * app's own: a name without a dot (one label would allow a whole top-level domain), and
     * anything but a name. What passes is letters, digits, dots and dashes only, so nothing in
     * it means anything to a shell; it is quoted with [Commands.escapeValue] as well. With
     * [lettersOnlyTld], the older releases' rule too: a last label of letters only.
     */
    fun checkDomain(raw: String, lettersOnlyTld: Boolean = false): DomainCheck {
        val text = raw.trim().lowercase(Locale.ROOT)
        fun bad(id: Int) = DomainCheck.Bad(UiText.res(id))
        return when {
            text.isEmpty() -> bad(R.string.adblock_domain_empty)
            text.any { it.isWhitespace() } -> bad(R.string.adblock_domain_spaces)
            text.contains("://") || text.contains('/') -> bad(R.string.adblock_domain_url)
            text.contains('*') -> bad(R.string.adblock_domain_wildcard)
            text.endsWith(".") -> bad(R.string.adblock_domain_trailing_dot)
            text.any { !(it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-') } -> bad(R.string.adblock_domain_chars)
            text.length > 253 -> bad(R.string.adblock_domain_long)
            '.' !in text -> bad(R.string.adblock_domain_no_dot)
            text.split('.').any { it.isEmpty() } -> bad(R.string.adblock_domain_empty_part)
            text.split('.').any { it.length > 63 } -> bad(R.string.adblock_domain_part_long)
            text.split('.').any { it.startsWith("-") || it.endsWith("-") } -> bad(R.string.adblock_domain_dash)
            text.substringAfterLast('.').first() !in 'a'..'z' -> bad(R.string.adblock_domain_letter_first)
            lettersOnlyTld && text.substringAfterLast('.').any { it !in 'a'..'z' } -> bad(R.string.adblock_domain_letters_only)
            text == "localhost" || text.startsWith("localhost.") || text.startsWith("loopback.") -> bad(R.string.adblock_domain_localhost)
            !CHKDOM.matches(text) -> bad(R.string.adblock_domain_unreadable)
            else -> DomainCheck.Ok(text)
        }
    }

    /** Labels that many country codes register names under: co.uk, com.au, ac.jp. */
    private val SECOND_LEVEL = setOf("ac", "co", "com", "edu", "gov", "net", "org")

    /**
     * Whether [name] looks like a suffix many sites share rather than one site: a common
     * second-level label under a two-letter country code (co.uk, com.au). Allowing it lets every
     * name under it through. The page only warns: the real list of such suffixes is far longer.
     */
    fun looksLikeSuffix(name: String): Boolean {
        val labels = name.split('.')
        return labels.size == 2 && labels[0] in SECOND_LEVEL && labels[1].length == 2 && labels[1].all { it in 'a'..'z' }
    }

    // ---- the switch ----

    /** What the switch would run now; null when adblock's status gives it nothing to do. */
    fun switchFor(s: AdblockState): AdblockSwitch? = when (s.status) {
        AdblockStatus.ENABLED -> AdblockSwitch.SUSPEND
        AdblockStatus.PAUSED -> AdblockSwitch.RESUME
        else -> null
    }

    // ---- what the page and the hub say ----

    /** 76412 → "76,412" (German "76.412"), in the strings' language. */
    fun grouped(n: Long): String = String.format(TextDates.locale, "%,d", n)

    /** The blocklist size, only while it means one: adblock writes 0 while paused or building. */
    fun names(rt: AdblockRuntime?): Long? =
        rt?.domains?.takeIf { rt.status == AdblockStatus.ENABLED && it > 0 }

    /**
     * What adblock reads, as shown: the word the router printed, or adblock's own status word;
     * the app's words when there is no runtime information at all.
     */
    fun reads(rt: AdblockRuntime?): UiText {
        rt?.statusWord?.let { return UiText.verbatim(it) }
        val status = rt?.status ?: AdblockStatus.NONE
        return if (status == AdblockStatus.NONE) UiText.res(R.string.adblock_status_none) else UiText.verbatim(status.word)
    }

    /** "76,412 names". */
    fun namesText(n: Long): UiText = UiText.plural(R.plurals.adblock_names, count(n), grouped(n))

    /** A plural's quantity for a count that may be past Int: past it, any large number picks the same form. */
    fun count(n: Long): Int = n.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    /** "read back: enabled · 76,412 names · dnsmasq". */
    fun readBack(rt: AdblockRuntime): UiText = WireGuard.dotList(
        listOfNotNull(
            UiText.res(R.string.adblock_read_back, reads(rt)),
            names(rt)?.let { namesText(it) },
            rt.dns?.let { UiText.verbatim(it) },
        ),
    )

    /** 4812 of 31460 → "15.3%" (German "15,3%"), in the strings' language. */
    fun share(r: AdblockReport): String =
        if (r.total <= 0) "0%" else String.format(TextDates.locale, "%.1f%%", r.blocked * 100.0 / r.total)

    /**
     * "report window 00:04–21:40", with the dates when either end isn't the router's today, so
     * a report built days ago reads as that.
     */
    fun window(r: AdblockReport, today: String?): UiText {
        fun hm(t: String) = t.take(5)
        val sameDay = r.startDate == r.endDate
        return if (sameDay && r.endDate == today) {
            UiText.res(R.string.adblock_window_today, hm(r.startTime), hm(r.endTime))
        } else if (sameDay) {
            UiText.res(R.string.adblock_window_day, day(r.startDate), hm(r.startTime), hm(r.endTime))
        } else {
            UiText.res(R.string.adblock_window_span, day(r.startDate), hm(r.startTime), day(r.endDate), hm(r.endTime))
        }
    }

    /** "2026-12-03" → "3 Dec", in the language shown; anything else as it is. */
    fun day(date: String): String {
        val parts = date.split('-')
        val year = parts.getOrNull(0)?.toIntOrNull() ?: return date
        val month = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..12 } ?: return date
        val d = parts.getOrNull(2)?.toIntOrNull() ?: return date
        val at = runCatching { LocalDate.of(year, month, d) }.getOrNull() ?: return date
        return at.format(TextDates.dayMonth)
    }

    /** "21:40" of a `YYYY-MM-DD HH:MM:SS`. */
    fun clock(dateTime: String?): String? = dateTime?.substringAfter(' ', "")?.take(5)?.takeIf { it.length == 5 }

    /** The hub card's line: "adblock · on · 76,412 names", "AdGuard Home · running", or that there is none. */
    fun hubSummary(s: AdblockState): UiText = when {
        s.installed -> when (s.status) {
            AdblockStatus.ENABLED -> names(s.runtime)?.let { UiText.plural(R.plurals.adblock_hub_on_names, count(it), grouped(it)) }
                ?: UiText.res(R.string.adblock_hub_on)
            AdblockStatus.PAUSED -> UiText.res(R.string.adblock_hub_paused)
            AdblockStatus.PROCESSING -> UiText.res(R.string.adblock_hub_processing)
            AdblockStatus.DISABLED -> UiText.res(R.string.adblock_hub_disabled)
            AdblockStatus.STOPPED -> UiText.res(R.string.adblock_hub_stopped)
            AdblockStatus.ERROR -> UiText.res(R.string.adblock_hub_error)
            AdblockStatus.NONE -> UiText.res(R.string.adblock_hub_none)
            AdblockStatus.UNKNOWN -> s.runtime?.statusWord?.let { UiText.res(R.string.adblock_hub_word, it) }
                ?: UiText.res(R.string.adblock_hub_unknown)
        }
        s.aghPresent -> UiText.res(if (s.agh.running) R.string.adblock_hub_agh_running else R.string.adblock_hub_agh_stopped)
        s.lean -> UiText.res(R.string.adblock_hub_other_installed, LEAN)
        s.fast -> UiText.res(R.string.adblock_hub_other_installed, FAST)
        else -> UiText.res(R.string.adblock_hub_nothing)
    }

    /** The other blockers on the router by name, "AdGuard Home and adblock-lean", for a sentence. */
    fun otherBlockers(s: AdblockState): UiText =
        com.vivekkaushik.wrtpulse.data.LanStore.andList(
            listOfNotNull(
                UiText.verbatim(AGH_NAME).takeIf { s.aghPresent },
                UiText.verbatim(LEAN).takeIf { s.lean },
                UiText.verbatim(FAST).takeIf { s.fast },
            ),
        )

    /** The hub line in amber: adblock is installed and its last run failed. */
    fun hubWarns(s: AdblockState): Boolean = s.installed && s.status == AdblockStatus.ERROR

    /**
     * The page shows AdGuard Home's card next to adblock's: AdGuard Home is on the router too,
     * and adblock is known not to block (stopped, disabled, in error, or not run since boot).
     * Not while adblock is suspended or reads a word this app doesn't know, and not while it
     * builds its lists, so the card doesn't come and go with a reload, which by default keeps
     * the old list meanwhile.
     */
    fun aghBeside(s: AdblockState): Boolean = s.installed && s.aghPresent && when (s.status) {
        AdblockStatus.STOPPED, AdblockStatus.DISABLED, AdblockStatus.ERROR, AdblockStatus.NONE -> true
        AdblockStatus.ENABLED, AdblockStatus.PAUSED, AdblockStatus.PROCESSING, AdblockStatus.UNKNOWN -> false
    }

    // ---- AdGuard Home ----

    /** `[v6]:port` or `v4:port`, as Go writes a listen address: brackets around IPv6 only, and in pairs. */
    private val ADDRESS = Regex("""^(?:\[([0-9A-Fa-f:]+)]|([0-9.]+)):([0-9]{1,5})$""")

    private val V4 = Regex("""^((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$""")

    /** An IPv6 literal: groups of one to four hex digits, eight of them, or fewer around one "::". */
    private fun isV6(text: String): Boolean {
        val halves = text.split("::")
        if (halves.size > 2) return false
        val groups = halves.flatMap { if (it.isEmpty()) emptyList() else it.split(':') }
        if (groups.any { g -> g.isEmpty() || g.length > 4 || !g.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } }) return false
        return if (halves.size == 2) groups.size <= 7 else groups.size == 8
    }

    /**
     * Where AdGuard Home's own page is from the phone. [address] is its listen address as its
     * config writes it (`0.0.0.0:3000`, `'[::]:3000'`); a wildcard means the router's own address,
     * which is the one this app reaches it at ([routerHost]). Only an IPv4 address or a bracketed
     * IPv6 one counts, parsed here with no lookup, so text in the config can't name another host.
     */
    fun aghPage(address: String?, routerHost: String): AghPage {
        val a = address?.trim()?.trim('\'', '"') ?: return AghPage.Unknown
        val m = ADDRESS.matchEntire(a) ?: return AghPage.Unknown
        val (v6, v4, portText) = m.destructured
        val ip = when {
            v6.isNotEmpty() && isV6(v6) -> v6.lowercase(Locale.ROOT)
            v4.isNotEmpty() && V4.matches(v4) -> v4
            else -> return AghPage.Unknown
        }
        val port = portText.toInt().takeIf { it in 1..65535 } ?: return AghPage.Unknown
        if (ip.startsWith("127.") || ip == "::1") return AghPage.LocalOnly(a)
        val host = if (ip == "0.0.0.0" || ip == "::") routerHost else ip
        val shown = if (':' in host && !host.startsWith("[")) "[$host]" else host
        return AghPage.At(if (port == 80) "http://$shown/" else "http://$shown:$port/")
    }
}
