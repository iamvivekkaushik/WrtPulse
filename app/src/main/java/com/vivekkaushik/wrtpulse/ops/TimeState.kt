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
     * script linked /tmp/localtime to the zone's tzdata file, which follows the zone's own
     * rules. Failing both, the saved string, and failing that what the init script falls
     * back to.
     */
    val effective: String
        get() = tmpTz
            ?: localtime?.let { TimeZones.posix(zonename) }
            ?: timezone
            ?: DEFAULT_TZ

    /** The zone is saved but is not what the clock reads: the last change was committed without a reload. */
    val notLive: Boolean
        get() = when {
            tmpTz != null -> timezone != null && tmpTz != timezone
            localtime != null -> zonename != null && !localtime.endsWith("/$zonename")
            else -> false
        }

    companion object {
        /** What /etc/init.d/system writes to /tmp/TZ when `timezone` is unset. */
        const val DEFAULT_TZ = "GMT0"

        /** Where a zoneinfo package keeps a zone's file, as the init script looks for it. */
        fun zoneinfoPath(zonename: String) = "/usr/share/zoneinfo/$zonename"
    }
}

/** NTP as the router has it: busybox's sysntpd, what uci says, and what procd is running. */
data class NtpState(
    /** /etc/init.d/sysntpd is there, so busybox was built with ntpd. */
    val available: Boolean = false,
    /** Its init script is enabled, so procd starts it at boot. */
    val bootEnabled: Boolean = false,
    /** `system.ntp` exists. */
    val section: Boolean = false,
    /** `system.ntp.enabled` as written; null when unset, which sysntpd takes as on. */
    val enabledOption: String? = null,
    /** `system.ntp.server`, in order. */
    val servers: List<String> = emptyList(),
    /** procd has sysntpd's ntpd running. */
    val running: Boolean = false,
    /** The peers that ntpd was started with: the uci list, and any a DHCP lease handed over. */
    val runningPeers: List<String> = emptyList(),
    /** Some other ntpd is running beside it, or without it: a sync now would be a second one. */
    val foreign: Boolean = false,
) {
    /**
     * On as sysntpd's validation reads it: `enabled` is a uci bool that defaults to 1. An empty
     * value is skipped (the default applies); a word uci does not take fails validation and no
     * ntpd starts, which is off.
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
    }
}
