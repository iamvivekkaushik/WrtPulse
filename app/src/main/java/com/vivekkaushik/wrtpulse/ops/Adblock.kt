package com.vivekkaushik.wrtpulse.ops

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
// - f_chkdom: what adblock keeps of an allowlist line ([Adblock.checkDomain]).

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

    /** `status` has no runtime information: adblock hasn't run since boot. */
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
    /** The allowlist file on the router: one of [Adblock.ALLOWLIST] and [Adblock.WHITELIST], or null when neither is there. */
    val allowlistFile: String? = null,
    /** The names in it, as adblock reads them: trimmed and lower case. */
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
    data class Bad(val reason: String) : DomainCheck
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

    /** The allowlist since adblock 4.3. */
    const val ALLOWLIST = "/etc/adblock/adblock.allowlist"

    /** The same file under its old name, in 4.2 (OpenWrt 23.05) and before. */
    const val WHITELIST = "/etc/adblock/adblock.whitelist"

    const val LEAN = "adblock-lean"
    const val FAST = "adblock-fast"
    const val AGH = "adguardhome"

    /** The allowlist file a write goes to: the one on the router, else the current name. */
    fun allowlistFor(s: AdblockState): String = s.allowlistFile ?: ALLOWLIST

    // ---- the allowlist ----

    /** adblock's own test of a name, from f_chkdom: ASCII, labels that don't start or end with a dash, a TLD that starts with a letter. */
    private val CHKDOM = Regex("""^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)*[a-z]([a-z0-9-]*[a-z0-9])?$""")

    /** A lower-case name adblock keeps: [CHKDOM], at most 253 characters, labels of at most 63. */
    fun keeps(name: String): Boolean =
        name.length <= 253 && CHKDOM.matches(name) && name.split('.').all { it.length <= 63 }

    /**
     * Whether [raw] is a name adblock keeps on its allowlist, and the name as adblock reads it.
     *
     * adblock lowercases a line, then drops it without a word unless it passes [CHKDOM], is at
     * most 253 characters with labels of at most 63, and isn't localhost or loopback. A line it
     * drops would look like a success here, so the same test runs first. Two refusals are this
     * app's own: a name without a dot (one label would allow a whole top-level domain), and
     * anything but a name. What passes is letters, digits, dots and dashes only, so nothing in
     * it means anything to a shell; it is quoted with [Commands.escapeValue] as well.
     */
    fun checkDomain(raw: String): DomainCheck {
        val text = raw.trim().lowercase(Locale.ROOT)
        return when {
            text.isEmpty() -> DomainCheck.Bad("Type a name, like ads.example.com.")
            text.any { it.isWhitespace() } -> DomainCheck.Bad("One name at a time, without spaces.")
            text.contains("://") || text.contains('/') -> DomainCheck.Bad("Just the name, without http:// or a path.")
            text.contains('*') -> DomainCheck.Bad("No wildcards: allowing a name allows every name under it too.")
            text.endsWith(".") -> DomainCheck.Bad("Leave off the dot at the end: adblock skips such a line.")
            text.any { !(it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-') } ->
                DomainCheck.Bad("Only a–z, 0–9, dots and dashes: adblock skips anything else.")
            text.length > 253 -> DomainCheck.Bad("Too long: a name is at most 253 characters.")
            '.' !in text -> DomainCheck.Bad("A whole name with a dot in it, like example.com.")
            text.split('.').any { it.isEmpty() } -> DomainCheck.Bad("There's an empty part between two dots.")
            text.split('.').any { it.length > 63 } -> DomainCheck.Bad("Each part between dots is at most 63 characters.")
            text.split('.').any { it.startsWith("-") || it.endsWith("-") } ->
                DomainCheck.Bad("A part can't start or end with a dash.")
            text.substringAfterLast('.').first() !in 'a'..'z' ->
                DomainCheck.Bad("The last part has to start with a letter: adblock takes names, not addresses.")
            text == "localhost" || text.startsWith("localhost.") || text.startsWith("loopback.") ->
                DomainCheck.Bad("adblock never blocks localhost or loopback names, and skips them here.")
            !CHKDOM.matches(text) -> DomainCheck.Bad("adblock wouldn't read this as a name.")
            else -> DomainCheck.Ok(text)
        }
    }

    // ---- the switch ----

    /** What the switch would run now; null when adblock's status gives it nothing to do. */
    fun switchFor(s: AdblockState): AdblockSwitch? = when (s.status) {
        AdblockStatus.ENABLED -> AdblockSwitch.SUSPEND
        AdblockStatus.PAUSED -> AdblockSwitch.RESUME
        else -> null
    }

    // ---- what the page and the hub say ----

    /** 76412 → "76,412". */
    fun grouped(n: Long): String = String.format(Locale.US, "%,d", n)

    /** The blocklist size, only while it means one: adblock writes 0 while paused or building. */
    fun names(rt: AdblockRuntime?): Long? =
        rt?.domains?.takeIf { rt.status == AdblockStatus.ENABLED && it > 0 }

    /** "read back: enabled · 76,412 names · dnsmasq". */
    fun readBack(rt: AdblockRuntime): String = listOfNotNull(
        "read back: " + (rt.statusWord ?: rt.status.word),
        names(rt)?.let { "${grouped(it)} names" },
        rt.dns,
    ).joinToString(" · ")

    /** 4812 of 31460 → "15.3%". */
    fun share(r: AdblockReport): String =
        if (r.total <= 0) "0%" else String.format(Locale.US, "%.1f%%", r.blocked * 100.0 / r.total)

    /**
     * "report window 00:04–21:40", with the dates when either end isn't the router's today, so
     * a report built days ago reads as that.
     */
    fun window(r: AdblockReport, today: String?): String {
        fun hm(t: String) = t.take(5)
        val sameDay = r.startDate == r.endDate
        return if (sameDay && r.endDate == today) {
            "report window ${hm(r.startTime)}–${hm(r.endTime)}"
        } else if (sameDay) {
            "report window ${day(r.startDate)} ${hm(r.startTime)}–${hm(r.endTime)}"
        } else {
            "report window ${day(r.startDate)} ${hm(r.startTime)} – ${day(r.endDate)} ${hm(r.endTime)}"
        }
    }

    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** "2026-12-03" → "3 Dec"; anything else as it is. */
    fun day(date: String): String {
        val parts = date.split('-')
        val month = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..12 } ?: return date
        val d = parts.getOrNull(2)?.toIntOrNull() ?: return date
        return "$d ${MONTHS[month - 1]}"
    }

    /** "21:40" of a `YYYY-MM-DD HH:MM:SS`. */
    fun clock(dateTime: String?): String? = dateTime?.substringAfter(' ', "")?.take(5)?.takeIf { it.length == 5 }

    /** The hub card's line: "adblock · on · 76,412 names", "AdGuard Home · running", or that there is none. */
    fun hubSummary(s: AdblockState): String = when {
        s.installed -> "adblock · " + when (s.status) {
            AdblockStatus.ENABLED -> "on" + (names(s.runtime)?.let { " · ${grouped(it)} names" } ?: "")
            AdblockStatus.PAUSED -> "off · suspended"
            AdblockStatus.PROCESSING -> "building its lists"
            AdblockStatus.DISABLED -> "disabled in its config"
            AdblockStatus.STOPPED -> "stopped"
            AdblockStatus.ERROR -> "error, not blocking"
            AdblockStatus.NONE -> "not running"
            AdblockStatus.UNKNOWN -> s.runtime?.statusWord ?: "unknown"
        }
        s.aghPresent -> "AdGuard Home · " + if (s.agh.running) "running" else "not running"
        s.lean -> "adblock-lean installed"
        s.fast -> "adblock-fast installed"
        else -> "none installed"
    }

    /** The hub line in amber: adblock is installed and its last run failed. */
    fun hubWarns(s: AdblockState): Boolean = s.installed && s.status == AdblockStatus.ERROR

    // ---- AdGuard Home ----

    private val ADDRESS = Regex("""^\[?([0-9A-Fa-f.:]+)]?:([0-9]{1,5})$""")

    /**
     * Where AdGuard Home's own page is from the phone. [address] is its listen address as its
     * config writes it (`0.0.0.0:3000`, `'[::]:3000'`); a wildcard means the router's own address,
     * which is the one this app reaches it at ([routerHost]).
     */
    fun aghPage(address: String?, routerHost: String): AghPage {
        val a = address?.trim()?.trim('\'', '"') ?: return AghPage.Unknown
        val m = ADDRESS.matchEntire(a) ?: return AghPage.Unknown
        val ip = m.groupValues[1]
        val port = m.groupValues[2].toInt().takeIf { it in 1..65535 } ?: return AghPage.Unknown
        if (ip.startsWith("127.") || ip == "::1") return AghPage.LocalOnly(a)
        val host = if (ip == "0.0.0.0" || ip == "::") routerHost else ip
        val shown = if (':' in host && !host.startsWith("[")) "[$host]" else host
        return AghPage.At(if (port == 80) "http://$shown/" else "http://$shown:$port/")
    }
}
