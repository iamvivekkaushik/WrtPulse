package com.vivekkaushik.wrtpulse.ops

/** One [Commands.ROUTER_DATE] line: a single instant on the router's clock, four ways. */
data class RouterDate(
    /** Seconds since the epoch: the clock itself, whatever the zone. */
    val epochSec: Long,
    /** Router-local wall time, `2026-12-02T15:11:06` — the form fw4's `stop_date` takes. */
    val local: String,
    /** `+0530`, as `date +%z` prints it. */
    val offset: String,
    /** `IST`, `GMT`, `+0530`; empty when the zone names none. */
    val abbreviation: String,
)

/** The router's zone as uci holds it, and what the C library reads it from right now. */
data class ZoneSettings(
    /** `system.@system[0].zonename`, spaces read as underscores; null when unset. */
    val zonename: String?,
    /** `system.@system[0].timezone`, the POSIX string; null when unset. */
    val timezone: String?,
    /** What /tmp/TZ holds; null when it is not there. */
    val tmpTz: String?,
    /** Where /tmp/localtime points, when a zoneinfo package had the zone and the init script linked it. */
    val localtime: String?,
) {
    /**
     * The rules the router's clock follows. /tmp/TZ when it is there. Without it the init
     * script linked /tmp/localtime to a zone's tzdata file, which follows that zone's own rules:
     * the zone the link names, which is uci's zonename only once a change to it was reloaded,
     * and the zonename when the link names nothing the table has. Failing both, the saved
     * string, and failing that what the init script falls back to.
     */
    val effective: String
        get() = tmpTz
            ?: localtime?.let { TimeZones.posix(linkedZone) ?: TimeZones.posix(zonename) }
            ?: timezone
            ?: DEFAULT_TZ

    /** The zone /tmp/localtime links to, by its zoneinfo name; null without a link into zoneinfo. */
    val linkedZone: String? get() = localtime?.substringAfter("/zoneinfo/", "")?.ifEmpty { null }

    /** The zone is saved but is not what the clock reads: the last change was committed without a reload. */
    val notLive: Boolean
        get() = when {
            tmpTz != null -> timezone != null && tmpTz != timezone
            localtime != null -> zonename != null && !localtime.endsWith("/$zonename")
            else -> false
        }

    /**
     * What to call the zone the clock follows: uci's zonename while it is live; otherwise what
     * the clock reads instead, the string in /tmp/TZ or the zone /tmp/localtime links to.
     */
    val followedName: String
        get() = if (!notLive) zonename ?: effective else tmpTz ?: linkedZone ?: effective

    /**
     * The C library reads [name] now: /tmp/TZ holds [posix], or, with no /tmp/TZ, /tmp/localtime
     * links the zone's file. The apply script makes the same test before it lets the firewall
     * follow a new zone ([Commands.zoneLive]).
     */
    fun follows(name: String, posix: String): Boolean =
        if (tmpTz != null) tmpTz == posix else localtime == zoneinfoPath(name)

    companion object {
        /** What /etc/init.d/system writes to /tmp/TZ when `timezone` is unset. */
        const val DEFAULT_TZ = "GMT0"

        /** Where a zoneinfo package keeps a zone's file, as the init script looks for it. */
        fun zoneinfoPath(zonename: String) = "/usr/share/zoneinfo/$zonename"
    }
}

/**
 * An NTP daemon the Time screen drives. Both read `system.ntp` (`enabled`, `server`), so the
 * card edits the same settings for either; each has its own init script, its own ntpd, and its
 * own way of taking a change ([Commands.ntpApply]).
 */
enum class NtpDaemon(
    /** Its init script, under /etc/init.d. */
    val service: String,
    /** The ntpd it runs. */
    val binary: String,
) {
    /**
     * busybox's ntpd applet, as stock images run it: sysntpd starts /usr/sbin/ntpd, a link to
     * busybox, with the servers on its command line.
     */
    BUSYBOX("sysntpd", "/usr/sbin/ntpd"),

    /**
     * ISC ntpd, the feeds' `ntpd` package: /sbin/ntpd, with the servers its init script writes
     * to /var/etc/ntpd.conf. Its postinst deletes busybox's /usr/sbin/ntpd link.
     */
    ISC("ntpd", "/sbin/ntpd"),
    ;

    val script: String get() = "/etc/init.d/$service"
}

/** NTP as the router has it: which daemon keeps time, what uci says, and what procd is running. */
data class NtpState(
    /**
     * The daemon the card drives: ISC ntpd whenever its package is there; busybox's while
     * sysntpd's script is there and /usr/sbin/ntpd still links to busybox; null for neither.
     */
    val daemon: NtpDaemon? = null,
    /** Its init script is enabled, so procd starts it at boot. */
    val bootEnabled: Boolean = false,
    /** `system.ntp` exists. */
    val section: Boolean = false,
    /** `system.ntp.enabled` as written; null when unset, which both daemons take as on. */
    val enabledOption: String? = null,
    /** `system.ntp.server`, in order. */
    val servers: List<String> = emptyList(),
    /** procd has the daemon's ntpd running. */
    val running: Boolean = false,
    /**
     * The servers that ntpd runs with: on sysntpd's command line, the uci list and any a DHCP
     * lease handed over; for ISC ntpd, the ones its init script wrote to /var/etc/ntpd.conf.
     */
    val runningPeers: List<String> = emptyList(),
    /** Some other ntpd is running beside it, or without it: a sync now would be a second one. */
    val foreign: Boolean = false,
    /**
     * Other time daemons on the router, installed or running: chronyd and htpdate, which keep
     * settings of their own, and busybox's ntpd still running under sysntpd once ISC ntpd has
     * taken over.
     */
    val others: List<String> = emptyList(),
    /** The ones of [others] running now: each sets the clock too. */
    val othersRunning: List<String> = emptyList(),
    /** busybox's sysntpd is in boot: its script is there, and enabled. */
    val sysntpdInBoot: Boolean = false,
) {
    /** There is a daemon this card drives. */
    val available: Boolean get() = daemon != null

    /**
     * busybox's sysntpd beside ISC ntpd, running its ntpd or in boot to start it. ISC's package
     * removes busybox's /usr/sbin/ntpd link but leaves sysntpd as it was, so the ntpd it ran
     * runs on; and a busybox upgrade puts the link back and starts sysntpd, in boot or not.
     * An NTP change applied here stops it and takes it out of boot.
     */
    val sysntpdLeft: Boolean
        get() = daemon == NtpDaemon.ISC && (NtpDaemon.BUSYBOX.service in othersRunning || sysntpdInBoot)

    /**
     * Nothing on the router keeps its time: no daemon the card drives, no other time daemon
     * installed, and nothing running that sets the clock. The card offers the feeds' ntpd.
     * An installed daemon that is not running still counts: started again, or at boot, it
     * would set the clock beside ntpd.
     */
    val missing: Boolean get() = daemon == null && others.isEmpty() && !foreign

    /**
     * On as the daemons' validation reads it: `enabled` is a uci bool that defaults to 1. An
     * empty value is skipped (the default applies); a word uci does not take fails validation
     * and no ntpd starts, which is off.
     */
    val enabled: Boolean
        get() = section && when (val v = enabledOption?.trim()?.lowercase()) {
            null, "" -> true
            else -> v in UCI_TRUE
        }

    companion object {
        /** The words uci's `bool` type takes for on. */
        val UCI_TRUE = setOf("1", "on", "true", "yes", "enabled")

        /** What config_generate writes on first boot, and what LuCI adds back when NTP is turned on. */
        val DEFAULT_SERVERS = (0..3).map { "$it.openwrt.pool.ntp.org" }

        /**
         * Time daemons in the feeds that keep settings of their own, so the card cannot drive
         * them, and that set the clock: chrony and chrony-nts (both /etc/init.d/chronyd), and
         * htpdate. With one of them there, ntpd is not offered beside it.
         */
        val OTHER_DAEMONS = listOf("chronyd", "htpdate")
    }
}

/**
 * A firewall section that matches on the router's local clock: a `rule`, `redirect` or `nat`
 * with any of [FirewallTime.OPTIONS]. The app's own pauses are rules like this (`stop_date`).
 */
data class TimedRule(
    /** `wrtpulse_pause_…`, `@rule[3]`, a named section. */
    val section: String,
    /** `rule`, `redirect` or `nat`. */
    val type: String,
    val name: String?,
    /** The time options it sets, by name. */
    val options: Map<String, String>,
) {
    /** One of the app's own pauses. */
    val pause: Boolean get() = section.startsWith(Commands.PAUSE_PREFIX)
}

/**
 * Which firewall rules depend on the router's zone — for System › Time, which reloads the
 * firewall after a zone change when any do, and for anything that schedules by the clock.
 *
 * fw4 renders `start_date`/`stop_date` as `meta time`, `start_time`/`stop_time` as `meta hour`
 * and `weekdays` as `meta day`, on rules, redirects and nat alike. nft turns the first two
 * into UTC when the ruleset loads, in the zone the router has then, so they keep the old zone
 * until the firewall loads again. `monthdays` is counted too, though fw4 warns and skips it;
 * `utc_time` is parsed by fw4 but never rendered, so it changes nothing here.
 */
object FirewallTime {

    val OPTIONS = listOf("start_date", "stop_date", "start_time", "stop_time", "weekdays", "monthdays")

    val TYPES = listOf("rule", "redirect", "nat")

    /** The sections in [text] — [Commands.FIREWALL_TIMES]' lines, or a whole `uci show firewall` — that match on time. */
    fun timedRules(text: String): List<TimedRule> = Parsers.timedRules(text)

    /** Whether any section in [text] matches on time: what decides a firewall reload after a zone change. */
    fun hasTimeMatches(text: String): Boolean = timedRules(text).isNotEmpty()
}
