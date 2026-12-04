package com.vivekkaushik.wrtpulse.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** The zone table, the POSIX strings in it, and what System › Time runs and reads. */
class TimeTest {

    // ---- the table ----

    /**
     * The common zones carry the footer tzdata 2026f gives them, which is also what LuCI's own
     * table (modules/luci-base/ucode/zoneinfo.uc) has for each.
     */
    @Test
    fun `common zones carry tzdata's POSIX strings`() {
        mapOf(
            "Asia/Kolkata" to "IST-5:30",
            "Europe/London" to "GMT0BST,M3.5.0/1,M10.5.0",
            "America/New_York" to "EST5EDT,M3.2.0,M11.1.0",
            "America/Los_Angeles" to "PST8PDT,M3.2.0,M11.1.0",
            "Europe/Berlin" to "CET-1CEST,M3.5.0,M10.5.0/3",
            "Australia/Sydney" to "AEST-10AEDT,M10.1.0,M4.1.0/3",
            "Asia/Tokyo" to "JST-9",
            "America/Sao_Paulo" to "<-03>3",
            "Asia/Kathmandu" to "<+0545>-5:45",
            "Asia/Dubai" to "<+04>-4",
            "Europe/Dublin" to "IST-1GMT0,M10.5.0,M3.5.0/1",
            "Etc/GMT" to "GMT0",
            "Etc/GMT+5" to "<-05>5",
            "Etc/GMT-14" to "<+14>-14",
        ).forEach { (zone, posix) -> assertEquals(zone, posix, TimeZones.posix(zone)) }
    }

    /**
     * OpenWrt's UTC is zonename 'UTC' with timezone 'GMT0': config_generate writes that pair,
     * /etc/init.d/system falls back to it, and LuCI writes 'UTC' and leaves the timezone to that
     * fallback. A stock router therefore reads as UTC, unchanged, not as a zone to fix.
     */
    @Test
    fun `UTC is OpenWrt's pair, and every other name for it maps there`() {
        assertEquals("GMT0", TimeZones.posix("UTC"))
        listOf("UTC", "Etc/UTC", "Etc/UCT", "UCT", "Universal", "Etc/Universal", "Zulu", "Etc/Zulu").forEach {
            assertEquals(it, "UTC", TimeZones.canonical(it))
        }
        // GMT is its own entry, as in LuCI's list; its aliases go there.
        listOf("GMT", "GMT0", "Etc/GMT0", "Greenwich").forEach { assertEquals(it, "Etc/GMT", TimeZones.canonical(it)) }
        assertTrue(TimeZones.sameRules("GMT0", "UTC0"))
    }

    /** The phone may report an old name: Android has long said Asia/Calcutta. */
    @Test
    fun `aliases resolve to the table's name for the zone`() {
        mapOf(
            "Asia/Calcutta" to "Asia/Kolkata",
            "US/Eastern" to "America/New_York",
            "US/Pacific" to "America/Los_Angeles",
            "Europe/Kiev" to "Europe/Kyiv",
            "Asia/Saigon" to "Asia/Ho_Chi_Minh",
            "Asia/Katmandu" to "Asia/Kathmandu",
            "America/Buenos_Aires" to "America/Argentina/Buenos_Aires",
            "Europe/Belfast" to "Europe/London",
            "EST" to "America/Panama",
        ).forEach { (alias, zone) ->
            assertEquals(alias, zone, TimeZones.canonical(alias))
            assertEquals(alias, TimeZones.posix(zone), TimeZones.posix(alias))
        }
    }

    /** zone.tab lists some names that are links in tzdata. They are entries, not aliases. */
    @Test
    fun `a listed name that is a tzdata link stays itself`() {
        assertEquals("Europe/Bratislava", TimeZones.canonical("Europe/Bratislava"))
        assertEquals("Arctic/Longyearbyen", TimeZones.canonical("Arctic/Longyearbyen"))
        assertEquals(TimeZones.posix("Europe/Prague"), TimeZones.posix("Europe/Bratislava"))
    }

    @Test
    fun `spaces read as underscores, and unknown names are null`() {
        assertEquals("America/New_York", TimeZones.canonical("America/New York"))
        assertEquals("America/New_York", TimeZones.canonical(" America/New_York "))
        assertNull(TimeZones.canonical("Mars/Olympus_Mons"))
        assertNull(TimeZones.canonical("GMT+05:30"))
        assertNull(TimeZones.canonical(""))
        assertNull(TimeZones.canonical(null))
    }

    /** What LuCI offers (445 names) plus bare UTC, every string one musl can read. */
    @Test
    fun `the table is LuCI's list plus UTC, and every string parses`() {
        assertEquals("2026f", TimeZones.tzdata)
        assertEquals(446, TimeZones.zones.size)
        assertEquals(TimeZones.zones.map { it.name }.sorted(), TimeZones.zones.map { it.name })
        assertEquals(TimeZones.zones.size, TimeZones.zones.map { it.name }.toSet().size)
        TimeZones.zones.forEach { z -> assertNotNull(z.name, PosixTz.parse(z.posix)) }
        assertFalse(TimeZones.zones.any { it.name == "Factory" || it.name == "Etc/UTC" })
    }

    /**
     * Whatever zone the phone reports, java.time's list standing in for the phone's, maps onto
     * the table. This leans on the build JDK's tzdata: if a newer JDK brings a zone this fails
     * on, re-run scripts/zoneinfo.py on a tzdata that has it.
     */
    @Test
    fun `every zone the JVM knows resolves`() {
        val missing = ZoneId.getAvailableZoneIds().filter { TimeZones.canonical(it) == null }.sorted()
        assertEquals(emptyList<String>(), missing.filterNot { it.startsWith("SystemV/") })
    }

    /**
     * For zones with no daylight saving, the table's standard offset is the offset java.time
     * gives today — a check on the generator and on [PosixTz] at once.
     */
    @Test
    fun `fixed zones agree with java_time on the offset`() {
        val now = Instant.parse("2026-12-02T12:00:00Z")
        listOf("Asia/Kolkata", "Asia/Tokyo", "Asia/Dubai", "Asia/Kathmandu", "America/Sao_Paulo", "Etc/GMT+5", "Etc/GMT-14", "UTC").forEach { zone ->
            val tz = PosixTz.parse(TimeZones.posix(zone))!!
            assertNull(zone, tz.dst)
            assertEquals(zone, ZoneId.of(zone).rules.getOffset(now).totalSeconds, tz.stdOffsetSec)
        }
    }

    // ---- POSIX strings ----

    @Test
    fun `POSIX strings parse with the sign turned east`() {
        assertEquals(PosixTz("IST", 19_800), PosixTz.parse("IST-5:30"))
        assertEquals(PosixTz("+0545", 20_700), PosixTz.parse("<+0545>-5:45"))
        assertEquals(PosixTz("-03", -10_800), PosixTz.parse("<-03>3"))
        assertEquals(PosixTz("GMT", 0, "BST", 3600, "M3.5.0/1,M10.5.0"), PosixTz.parse("GMT0BST,M3.5.0/1,M10.5.0"))
        assertEquals(PosixTz("EST", -18_000, "EDT", -14_400, "M3.2.0,M11.1.0"), PosixTz.parse("EST5EDT,M3.2.0,M11.1.0"))
        // Dublin's daylight time is winter's: the "dst" offset is the smaller one.
        assertEquals(PosixTz("IST", 3600, "GMT", 0, "M10.5.0,M3.5.0/1"), PosixTz.parse("IST-1GMT0,M10.5.0,M3.5.0/1"))
        assertEquals(PosixTz("+1030", 37_800, "+11", 39_600, "M10.1.0,M4.1.0"), PosixTz.parse("<+1030>-10:30<+11>-11,M10.1.0,M4.1.0"))
        // Older OpenWrt wrote a bare 'UTC'; the router reads it as offset 0.
        assertEquals(PosixTz("UTC", 0), PosixTz.parse("UTC"))
    }

    @Test
    fun `strings musl would not read do not parse`() {
        listOf("", " ", "5:30", "IS-5", "<+05-5", "IST-25", "IST -5:30", "GMT0BST,", "GMT0BST;M3", "IST-5:30x").forEach {
            assertNull(it, PosixTz.parse(it))
        }
    }

    @Test
    fun `same rules ignores names and spelling, not offsets or dates`() {
        assertTrue(TimeZones.sameRules("GMT0", "UTC0"))
        assertTrue(TimeZones.sameRules("UTC", "GMT0"))
        assertTrue(TimeZones.sameRules("IST-5:30", "<+0530>-5:30"))
        assertTrue(TimeZones.sameRules("CET-1CEST,M3.5.0,M10.5.0/3", "MET-1MEST,M3.5.0,M10.5.0/3"))
        assertFalse(TimeZones.sameRules("GMT0", "GMT0BST,M3.5.0/1,M10.5.0"))
        assertFalse(TimeZones.sameRules("IST-5:30", "<+0545>-5:45"))
        assertFalse(TimeZones.sameRules("CET-1CEST,M3.5.0,M10.5.0/3", "CET-1CEST,M3.5.0/2,M10.5.0/3"))
        // Unreadable strings fall back to comparing the text.
        assertTrue(TimeZones.sameRules("???", "???"))
        assertFalse(TimeZones.sameRules("???", "GMT0"))
    }

    @Test
    fun `offsets print the way date and the screen do`() {
        assertEquals(19_800, TimeZones.parseNumericOffset("+0530"))
        assertEquals(-12_600, TimeZones.parseNumericOffset("-0330"))
        assertEquals(0, TimeZones.parseNumericOffset("+0000"))
        assertNull(TimeZones.parseNumericOffset("+5:30"))
        assertEquals("+0530", TimeZones.numericOffset(19_800))
        assertEquals("-0330", TimeZones.numericOffset(-12_600))
        assertEquals("+0000", TimeZones.numericOffset(0))
        assertEquals("UTC+05:30", TimeZones.offsetLabel(19_800))
        assertEquals("UTC−03:30", TimeZones.offsetLabel(-12_600))
        assertEquals("UTC", TimeZones.offsetLabel(0))
    }

    @Test
    fun `the abbreviation is the one for the offset in force`() {
        assertEquals("IST", TimeZones.abbreviationAt("Asia/Kolkata", 19_800))
        assertEquals("IST", TimeZones.abbreviationAt("Asia/Calcutta", 19_800))
        assertEquals("GMT", TimeZones.abbreviationAt("Europe/London", 0))
        assertEquals("BST", TimeZones.abbreviationAt("Europe/London", 3600))
        // Dublin's daylight time is its winter: GMT in December, IST in July.
        assertEquals("GMT", TimeZones.abbreviationAt("Europe/Dublin", 0))
        assertEquals("IST", TimeZones.abbreviationAt("Europe/Dublin", 3600))
        assertEquals("+0530", TimeZones.abbreviationAt("Asia/Colombo", 19_800))
        assertNull(TimeZones.abbreviationAt("Asia/Kolkata", 0))
        assertNull(TimeZones.abbreviationAt("GMT+05:30", 19_800))
    }

    // ---- the picker's search ----

    @Test
    fun `search finds a city first, then names, aliases, abbreviations and offsets`() {
        assertEquals("Asia/Kolkata", TimeZones.search("kolkata").first().name)
        assertEquals("America/New_York", TimeZones.search("new york").first().name)
        assertEquals("America/New_York", TimeZones.search("New_York").first().name)
        assertEquals(listOf("Asia/Kolkata"), TimeZones.search("calcutta").map { it.name })
        assertEquals("UTC", TimeZones.search("utc").first().name)
        val ist = TimeZones.search("IST").map { it.name }
        assertTrue(ist.containsAll(listOf("Asia/Kolkata", "Asia/Jerusalem", "Europe/Dublin")))
        val plus530 = TimeZones.search("+05:30").map { it.name }
        assertTrue(plus530.containsAll(listOf("Asia/Kolkata", "Asia/Colombo")))
        assertFalse("Asia/Kathmandu" in plus530)
        assertEquals(plus530, TimeZones.search("UTC+5:30").map { it.name })
        assertEquals(plus530, TimeZones.search("+0530").map { it.name })
        assertEquals(TimeZones.zones, TimeZones.search(""))
        assertEquals(TimeZones.zones, TimeZones.search("   "))
        assertTrue(TimeZones.search("zzzz").isEmpty())
    }

    @Test
    fun `an offset query needs a sign`() {
        assertEquals(19_800, TimeZones.offsetQuery("+5:30"))
        assertEquals(-10_800, TimeZones.offsetQuery("UTC-3"))
        assertEquals(3600, TimeZones.offsetQuery("gmt+1"))
        assertNull(TimeZones.offsetQuery("5:30"))
        assertNull(TimeZones.offsetQuery("+15"))
        assertNull(TimeZones.offsetQuery("kolkata"))
    }

    // ---- commands ----

    /** The read changes nothing: no uci write, no commit, no service touched. */
    @Test
    fun `the time read only reads`() {
        val read = Commands.TIME_STATE
        listOf(
            """\buci (set|batch|commit|delete|add_list|del_list)\b""",
            """\b(restart|reload|start|stop|enable|disable)\b""",
            """\bdate -s\b""",
            """\bntpd -""",
            """>\s*/(?!dev/null)""",
        ).forEach { assertFalse("the read matches `$it`", Regex(it).containsMatchIn(read)) }
        listOf(
            "zone", "system", "ntp", "tz", "localtime", "ntpinit", "ntplink", "ntpbin", "ntpd", "iscntpd", "ntpconf", "ntppids", "timed",
            "firewall", "fwlive", "fwstamp",
        ).forEach {
            assertTrue(it, read.contains("echo ${Commands.SECTION} $it;"))
        }
        // nft is listed only when there is a pause to look for.
        assertTrue(read.contains("uci -q show firewall | grep -q '^firewall\\.wrtpulse_pause_' && nft list table inet fw4 2>/dev/null | grep -F 'wrtpulse-pause-'; true"))
        assertTrue(read.contains("echo ${Commands.SECTION} firewall; ${Commands.FIREWALL_TIMES};"))
        // fw4.state's time through busybox's date, which every stock image has; stat may not be there.
        assertEquals("date -r /var/run/fw4.state +%s 2>/dev/null || true", Commands.FW4_STAMP)
        assertTrue(read.endsWith("echo ${Commands.SECTION} fwstamp; ${Commands.FW4_STAMP}"))
        // The clock is not in it: it is read on its own, so its round trip is one command's.
        assertFalse(read.contains("date '"))
        assertEquals("date '+%s %Y-%m-%dT%H:%M:%S %z %Z'", Commands.ROUTER_DATE)
    }

    @Test
    fun `the pause sheet reads the clock the same way`() {
        assertEquals(
            "echo ___wrt___ date; date '+%s %Y-%m-%dT%H:%M:%S %z %Z'; " +
                "echo ___wrt___ zone; uci -q get system.@system[0].zonename || true; " +
                "echo ___wrt___ fw4; command -v fw4 2>/dev/null || true",
            Commands.PAUSE_CLOCK,
        )
    }

    @Test
    fun `the zone's dry run reads the clock through the string and changes nothing`() {
        assertEquals("TZ='IST-5:30' date '+%s %Y-%m-%dT%H:%M:%S %z %Z'", Commands.zoneDryRun("IST-5:30"))
        assertEquals("TZ='<+0545>-5:45' date '+%s %Y-%m-%dT%H:%M:%S %z %Z'", Commands.zoneDryRun("<+0545>-5:45"))
        // A quote cannot leave the string.
        assertEquals("TZ='a'\\''b' date '+%s %Y-%m-%dT%H:%M:%S %z %Z'", Commands.zoneDryRun("a'b"))
    }

    @Test
    fun `apply commits system and runs only the reloads the change needs`() {
        val kolkata = TimeZones.zone("Asia/Kolkata")!!
        val ops = listOf("set system.@system[0].zonename='Asia/Kolkata'", "set system.@system[0].timezone='IST-5:30'")
        assertEquals(
            "uci batch <<'WRTPULSE_EOF'\n" +
                "set system.@system[0].zonename='Asia/Kolkata'\n" +
                "set system.@system[0].timezone='IST-5:30'\n" +
                "WRTPULSE_EOF\n" +
                "uci commit system && /etc/init.d/system reload",
            Commands.timeApply(ops, zone = kolkata, ntp = null, enableAtBoot = false),
        )
        assertTrue(Commands.timeApply(listOf("set system.ntp.enabled='0'"), zone = null, ntp = NtpDaemon.BUSYBOX, enableAtBoot = false)
            .endsWith("\nuci commit system && /etc/init.d/sysntpd reload"))
        // ISC ntpd keeps the servers it started with through a reload: a change restarts it.
        assertTrue(Commands.timeApply(listOf("set system.ntp.enabled='0'"), zone = null, ntp = NtpDaemon.ISC, enableAtBoot = false)
            .endsWith("\nuci commit system && /etc/init.d/ntpd restart"))
        // busybox's sysntpd left beside it is stopped and taken out of boot first; never with busybox's own ntpd.
        assertEquals(listOf("/etc/init.d/sysntpd stop", "/etc/init.d/sysntpd disable"), Commands.SYSNTPD_OFF)
        assertTrue(
            Commands.timeApply(listOf("set system.ntp.enabled='1'"), zone = null, ntp = NtpDaemon.ISC, enableAtBoot = true, stopSysntpd = true)
                .endsWith("\nuci commit system && { /etc/init.d/sysntpd stop; /etc/init.d/sysntpd disable; /etc/init.d/ntpd enable; /etc/init.d/ntpd restart; }")
        )
        assertTrue(
            Commands.timeApply(listOf("set system.ntp.enabled='0'"), zone = null, ntp = NtpDaemon.BUSYBOX, enableAtBoot = false, stopSysntpd = true)
                .endsWith("\nuci commit system && /etc/init.d/sysntpd reload")
        )
        // A zone change with rules on time: the firewall follows only a zone that took. Then the
        // pauses' new ends are committed and the firewall reloaded after the zone, so nft reads
        // the new /tmp/TZ as it loads; otherwise the batch's firewall lines are reverted.
        val firewall = Commands.timeApply(
            listOf("set system.@system[0].timezone='IST-5:30'", "set firewall.wrtpulse_pause_aaaaaaaaaaaa.stop_date='2026-12-02T22:00:00'"),
            zone = kolkata, ntp = null, enableAtBoot = false, firewall = true,
        )
        assertEquals(
            "uci commit system && { /etc/init.d/system reload; " +
                "if [ \"\$(cat /tmp/TZ 2>/dev/null)\" = 'IST-5:30' ] || " +
                "{ [ ! -s /tmp/TZ ] && [ \"\$(readlink /tmp/localtime 2>/dev/null)\" = '/usr/share/zoneinfo/Asia/Kolkata' ]; }; " +
                "then uci commit firewall && /etc/init.d/firewall reload; else uci revert firewall; fi; }",
            firewall.lines().last(),
        )
        // Rules on time but nothing written into firewall: reloaded once the zone took, nothing to commit.
        assertEquals(
            "uci commit system && { /etc/init.d/system reload; if ${Commands.zoneLive(kolkata)}; then /etc/init.d/firewall reload; fi; }",
            Commands.timeApply(listOf("set system.@system[0].timezone='IST-5:30'"), zone = kolkata, ntp = null, enableAtBoot = false, firewall = true)
                .lines().last(),
        )
        // No zone change, no firewall reload, whatever the rules.
        assertFalse(Commands.timeApply(listOf("set system.ntp.enabled='0'"), zone = null, ntp = NtpDaemon.BUSYBOX, enableAtBoot = false, firewall = true)
            .contains("firewall"))
        // Past the zone's own test, only the commit gates the reloads: each runs whatever the one before exited with.
        assertTrue(Commands.timeApply(listOf("set system.ntp.enabled='1'"), zone = kolkata, ntp = NtpDaemon.BUSYBOX, enableAtBoot = true)
            .endsWith("\nuci commit system && { /etc/init.d/system reload; /etc/init.d/sysntpd enable; /etc/init.d/sysntpd reload; }"))
        assertTrue(Commands.timeApply(listOf("set system.ntp.enabled='1'"), zone = kolkata, ntp = NtpDaemon.ISC, enableAtBoot = true)
            .endsWith("\nuci commit system && { /etc/init.d/system reload; /etc/init.d/ntpd enable; /etc/init.d/ntpd restart; }"))
        // NTP changed with no daemon to read it: the settings wait in uci, and no init script is named.
        assertEquals(
            "uci batch <<'WRTPULSE_EOF'\nset system.ntp.enabled='1'\nWRTPULSE_EOF\nuci commit system && true",
            Commands.timeApply(listOf("set system.ntp.enabled='1'"), zone = null, ntp = null, enableAtBoot = false),
        )
    }

    /** The zone's test reads what the init script leaves, and no value can leave its quotes. */
    @Test
    fun `the zone test reads tmp TZ, or the localtime link without it, quoted`() {
        assertEquals(
            "[ \"\$(cat /tmp/TZ 2>/dev/null)\" = '<+0545>-5:45' ] || " +
                "{ [ ! -s /tmp/TZ ] && [ \"\$(readlink /tmp/localtime 2>/dev/null)\" = '/usr/share/zoneinfo/Asia/Kathmandu' ]; }",
            Commands.zoneLive(TimeZones.zone("Asia/Kathmandu")!!),
        )
        assertEquals(
            "[ \"\$(cat /tmp/TZ 2>/dev/null)\" = 'x'\\''y' ] || " +
                "{ [ ! -s /tmp/TZ ] && [ \"\$(readlink /tmp/localtime 2>/dev/null)\" = '/usr/share/zoneinfo/a'\\''b' ]; }",
            Commands.zoneLive(TzZone("a'b", "x'y")),
        )
        // A re-read is held to the same test.
        val kolkata = "/usr/share/zoneinfo/Asia/Kolkata"
        assertTrue(ZoneSettings("Asia/Kolkata", "IST-5:30", "IST-5:30", null).follows("Asia/Kolkata", "IST-5:30"))
        assertTrue(ZoneSettings("Asia/Kolkata", "IST-5:30", null, kolkata).follows("Asia/Kolkata", "IST-5:30"))
        assertFalse(ZoneSettings("Asia/Kolkata", "IST-5:30", "GMT0", null).follows("Asia/Kolkata", "IST-5:30"))
        // /tmp/TZ is what the C library reads while it is there, whatever the link says.
        assertFalse(ZoneSettings("Asia/Kolkata", "IST-5:30", "GMT0", kolkata).follows("Asia/Kolkata", "IST-5:30"))
        assertFalse(ZoneSettings("Asia/Kolkata", "IST-5:30", null, null).follows("Asia/Kolkata", "IST-5:30"))
    }

    /** Sync now: a restart of the one ntpd there is, or a one-shot when there is none. */
    @Test
    fun `sync now restarts the daemon's ntpd, or runs one busybox ntpd with quoted peers`() {
        assertEquals("/etc/init.d/sysntpd restart", Commands.ntpRestart(NtpDaemon.BUSYBOX))
        assertEquals("/etc/init.d/ntpd restart", Commands.ntpRestart(NtpDaemon.ISC))
        // busybox's ntpd by the path sysntpd runs it from: these are busybox's flags, and to ISC
        // ntpd (/sbin/ntpd, which deletes this link as it installs) `-p` is a pid file.
        assertEquals(
            "/usr/sbin/ntpd -n -q -p '0.openwrt.pool.ntp.org' -p '192.168.1.5' -p '2001:db8::1'",
            Commands.ntpOnce(listOf("0.openwrt.pool.ntp.org", "192.168.1.5", "2001:db8::1")),
        )
        assertEquals("/usr/sbin/ntpd", NtpDaemon.BUSYBOX.binary)
        assertEquals("/sbin/ntpd", NtpDaemon.ISC.binary)
        listOf("-q", "a b", "x;reboot", "\$(id)", "pool.ntp.org'").forEach { bad ->
            assertTrue(bad, runCatching { Commands.ntpOnce(listOf("pool.ntp.org", bad)) }.isFailure)
        }
        assertTrue(runCatching { Commands.ntpOnce(emptyList()) }.isFailure)
        // ntpd gives up on its own after 10 s without a reply, or 60 s in all.
        assertTrue(Commands.NTP_ONCE_TIMEOUT_MS > 60_000)
    }

    // ---- parsing ----

    @Test
    fun `the date line splits into one instant four ways`() {
        assertEquals(
            RouterDate(1_796_224_266, "2026-12-02T15:11:06", "+0000", "GMT"),
            Parsers.routerDate("1796224266 2026-12-02T15:11:06 +0000 GMT\n"),
        )
        assertEquals(
            RouterDate(1_796_224_266, "2026-12-02T20:41:06", "+0530", ""),
            Parsers.routerDate("1796224266 2026-12-02T20:41:06 +0530"),
        )
        listOf("", "Wed Dec  2 15:11:06 UTC 2026", "x 2026-12-02T15:11:06 +0000 GMT", "1796224266 2026-12-02 15:11:06 +0000").forEach {
            assertNull(it, Parsers.routerDate(it))
        }
    }

    @Test
    fun `the zone is read from uci whichever way it names the section, and from tmp`() {
        val z = Parsers.zoneSettings(
            mapOf(
                "system" to "system.@system[0]=system\nsystem.@system[0].hostname='OpenWrt'\n" +
                    "system.@system[0].timezone='GMT0'\nsystem.@system[0].zonename='UTC'",
                "tz" to "GMT0\n",
                "localtime" to "",
            )
        )
        assertEquals(ZoneSettings("UTC", "GMT0", "GMT0", null), z)
        assertEquals("GMT0", z.effective)
        assertFalse(z.notLive)

        val linked = Parsers.zoneSettings(
            mapOf(
                "system" to "system.cfg01e48a=system\nsystem.cfg01e48a.zonename='America/New York'\n" +
                    "system.cfg01e48a.timezone='EST5EDT,M3.2.0,M11.1.0'",
                "tz" to "",
                "localtime" to "/usr/share/zoneinfo/America/New_York",
            )
        )
        assertEquals("America/New_York", linked.zonename)
        assertNull(linked.tmpTz)
        assertEquals("EST5EDT,M3.2.0,M11.1.0", linked.effective)
        assertFalse(linked.notLive)

        // Saved, never reloaded: uci says one thing and /tmp/TZ the other.
        val stale = Parsers.zoneSettings(mapOf("system" to "system.@system[0].timezone='IST-5:30'", "tz" to "GMT0"))
        assertTrue(stale.notLive)
        assertEquals("GMT0", stale.effective)

        // The same with zoneinfo: the clock follows the zone the link names, not the one uci
        // names since. The screen calls the zone by what the clock follows.
        val staleLink = ZoneSettings("Asia/Kolkata", "IST-5:30", null, "/usr/share/zoneinfo/Europe/London")
        assertTrue(staleLink.notLive)
        assertEquals("Europe/London", staleLink.linkedZone)
        assertEquals("GMT0BST,M3.5.0/1,M10.5.0", staleLink.effective)
        assertEquals("Europe/London", staleLink.followedName)
        assertEquals("GMT0", stale.followedName)
        assertEquals("UTC", z.followedName)
        assertEquals("America/New_York", linked.followedName)
        // A link the table cannot name falls back to the zonename's string.
        assertEquals("IST-5:30", ZoneSettings("Asia/Kolkata", "IST-5:30", null, "/etc/localtime-custom").effective)

        // Nothing at all: the init script's default.
        assertEquals("GMT0", Parsers.zoneSettings(emptyMap()).effective)
    }

    private val running = """
        {"sysntpd":{"instances":{"instance1":{"running":true,"pid":2048,
        "command":["/sbin/ujail","-t","5","-n","ntpd","--","/usr/sbin/ntpd","-n","-N","-S","/usr/sbin/ntpd-hotplug",
        "-p","0.openwrt.pool.ntp.org","-p","1.openwrt.pool.ntp.org","-p","192.168.1.5"],"term_timeout":5}}}}
    """.trimIndent()

    @Test
    fun `NTP is read from uci, the init script and procd`() {
        val n = Parsers.ntpState(
            mapOf(
                "ntp" to "system.ntp=timeserver\nsystem.ntp.enabled='1'\nsystem.ntp.enable_server='0'\n" +
                    "system.ntp.server='0.openwrt.pool.ntp.org' '1.openwrt.pool.ntp.org'",
                "ntpinit" to "sysntpd\nsysntpd enabled",
                "ntplink" to "../../bin/busybox",
                "ntpd" to running,
                "ntppids" to "2051",
            )
        )
        assertTrue(n.available && n.bootEnabled && n.section && n.enabled && n.running)
        assertEquals(NtpDaemon.BUSYBOX, n.daemon)
        assertFalse(n.missing)
        assertEquals(listOf("0.openwrt.pool.ntp.org", "1.openwrt.pool.ntp.org"), n.servers)
        // The peers it was started with, the one DHCP handed over included.
        assertEquals(listOf("0.openwrt.pool.ntp.org", "1.openwrt.pool.ntp.org", "192.168.1.5"), n.runningPeers)
        assertFalse(n.foreign)
    }

    @Test
    fun `NTP off, missing, or beside a second ntpd`() {
        val off = Parsers.ntpState(
            mapOf("ntp" to "system.ntp=timeserver\nsystem.ntp.enabled='0'", "ntpinit" to "sysntpd\nsysntpd enabled", "ntplink" to "../../bin/busybox", "ntpd" to "{}")
        )
        assertFalse(off.enabled || off.running || off.foreign)
        // Unset is on: sysntpd's validation defaults enabled to 1.
        assertTrue(Parsers.ntpState(mapOf("ntp" to "system.ntp=timeserver")).enabled)
        // No section, no NTP.
        assertFalse(Parsers.ntpState(mapOf("ntp" to "")).enabled)
        // No sysntpd at all: busybox built without ntpd.
        assertFalse(Parsers.ntpState(mapOf("ntpinit" to "")).available)
        // An ntpd procd does not hold for sysntpd.
        assertTrue(Parsers.ntpState(mapOf("ntpd" to "{}", "ntppids" to "3001")).foreign)
        assertTrue(Parsers.ntpState(mapOf("ntpinit" to "sysntpd", "ntplink" to "../../bin/busybox", "ntpd" to running, "ntppids" to "2051 3001")).foreign)
        // A garbled answer is nothing running, not a crash.
        assertFalse(Parsers.ntpState(mapOf("ntpd" to "Command failed: Not found")).running)
    }

    /** Which daemon the card drives, as the init scripts, busybox's link and ISC's binary have it. */
    @Test
    fun `the card drives busybox's ntpd while its link is there, ISC's ntpd once installed, or nothing`() {
        fun daemon(vararg s: Pair<String, String>) = Parsers.ntpState(mapOf(*s)).daemon
        val link = "ntplink" to "../../bin/busybox"
        // A stock image: sysntpd, and /usr/sbin/ntpd a link to busybox, relative or not.
        assertEquals(NtpDaemon.BUSYBOX, daemon("ntpinit" to "sysntpd", link))
        assertEquals(NtpDaemon.BUSYBOX, daemon("ntpinit" to "sysntpd", "ntplink" to "/bin/busybox"))
        // sysntpd with nothing at /usr/sbin/ntpd, or something not busybox's there: nothing to drive.
        assertNull(daemon("ntpinit" to "sysntpd"))
        assertNull(daemon("ntpinit" to "sysntpd", "ntplink" to "/opt/bin/ntpd"))
        // ISC ntpd on a stock image: both scripts, the link gone, /sbin/ntpd there.
        assertEquals(NtpDaemon.ISC, daemon("ntpinit" to "sysntpd\nsysntpd enabled\nntpd\nntpd enabled", "ntpbin" to "/sbin/ntpd"))
        // Its script without its binary is a package half gone: not ISC's.
        assertEquals(NtpDaemon.BUSYBOX, daemon("ntpinit" to "sysntpd\nntpd", link))
        // "ntpd" is a line of its own, never part of "sysntpd".
        assertNull(daemon("ntpinit" to "sysntpd enabled", "ntpbin" to "/sbin/ntpd"))
        assertEquals(NtpDaemon.ISC.service, "ntpd")
    }

    /** ntpd is offered only when nothing at all keeps the router's time. */
    @Test
    fun `nothing keeps time only with no daemon, no other installed, and no ntpd running`() {
        assertTrue(Parsers.ntpState(emptyMap()).missing)
        assertTrue(Parsers.ntpState(mapOf("ntpinit" to "", "ntpd" to "{}", "iscntpd" to "{}", "ntppids" to "", "timed" to "")).missing)
        // chrony (or chrony-nts) installed, running or not: settings of its own, nothing offered.
        val chrony = Parsers.ntpState(mapOf("ntpinit" to "chronyd\nchronyd enabled"))
        assertEquals(listOf("chronyd"), chrony.others)
        assertEquals(emptyList<String>(), chrony.othersRunning)
        assertFalse(chrony.missing)
        // htpdate running, whatever its script says.
        val htpdate = Parsers.ntpState(mapOf("timed" to "htpdate"))
        assertEquals(listOf("htpdate"), htpdate.othersRunning)
        assertFalse(htpdate.missing)
        // Only the daemons the read asks about count.
        assertTrue(Parsers.ntpState(mapOf("timed" to "rdate")).missing)
        // An ntpd no script accounts for.
        assertFalse(Parsers.ntpState(mapOf("ntppids" to "3001")).missing)
        assertFalse(Parsers.ntpState(mapOf("ntpinit" to "sysntpd", "ntplink" to "../../bin/busybox")).missing)
    }

    private val isc = """
        {"ntpd":{"instances":{
        "instance1":{"running":true,"pid":2061,"command":["/sbin/ntpd","-g","-u","ntp:ntp","-p","/var/run/ntpd.pid","-n","-c","/var/etc/ntpd.conf"]},
        "instance2":{"running":true,"pid":2062,"command":["/usr/sbin/ntpd.hotplug-helper"]}}}}
    """.trimIndent()

    private val iscConf = "server 0.openwrt.pool.ntp.org iburst\nserver 192.168.1.5 iburst\n"

    /** ISC ntpd's servers come from the file its init script wrote, never from its command line. */
    @Test
    fun `ISC ntpd is read from its own procd instance and the servers written out for it`() {
        val scripts = "ntpinit" to "sysntpd\nsysntpd enabled\nntpd\nntpd enabled"
        val bin = "ntpbin" to "/sbin/ntpd"
        val uci = "ntp" to "system.ntp=timeserver\nsystem.ntp.enabled='1'\nsystem.ntp.server='0.openwrt.pool.ntp.org' '192.168.1.5'"
        val n = Parsers.ntpState(mapOf(scripts, bin, uci, "ntpd" to "{}", "iscntpd" to isc, "ntpconf" to iscConf, "ntppids" to "2061", "timed" to ""))
        assertEquals(NtpDaemon.ISC, n.daemon)
        assertTrue(n.bootEnabled && n.enabled && n.running)
        // sysntpd is still in boot beside it, to start busybox's ntpd once a busybox upgrade puts its link back.
        assertTrue(n.sysntpdInBoot && n.sysntpdLeft)
        // Out of boot and stopped, nothing of it is left; and under busybox's own ntpd it is the daemon, not left.
        assertFalse(Parsers.ntpState(mapOf("ntpinit" to "sysntpd\nntpd\nntpd enabled", bin, "iscntpd" to isc)).sysntpdLeft)
        assertFalse(Parsers.ntpState(mapOf("ntpinit" to "sysntpd\nsysntpd enabled", "ntplink" to "../../bin/busybox")).sysntpdLeft)
        // `-p /var/run/ntpd.pid` is its pid file, not a peer.
        assertEquals(listOf("0.openwrt.pool.ntp.org", "192.168.1.5"), n.runningPeers)
        assertFalse(n.foreign)
        assertEquals(emptyList<String>(), n.others)
        // Its boot entry is its own: sysntpd's says nothing about it.
        assertFalse(Parsers.ntpState(mapOf("ntpinit" to "sysntpd\nsysntpd enabled\nntpd", bin)).bootEnabled)
        // The hotplug helper alone is no ntpd, and a file left by a stopped one names no peer.
        val helper = """{"ntpd":{"instances":{"instance2":{"running":true,"pid":2062,"command":["/usr/sbin/ntpd.hotplug-helper"]}}}}"""
        val down = Parsers.ntpState(mapOf(scripts, bin, uci, "iscntpd" to helper, "ntpconf" to iscConf))
        assertFalse(down.running)
        assertEquals(emptyList<String>(), down.runningPeers)
        // Installed on a stock image, before a reboot: busybox's ntpd still runs under sysntpd.
        val both = Parsers.ntpState(mapOf(scripts, bin, uci, "ntpd" to running, "iscntpd" to isc, "ntpconf" to iscConf, "ntppids" to "2051 2061"))
        assertEquals(NtpDaemon.ISC, both.daemon)
        assertEquals(listOf("sysntpd"), both.othersRunning)
        assertTrue(both.sysntpdLeft)
        // Running but out of boot is left all the same: its ntpd sets the clock now.
        assertTrue(Parsers.ntpState(mapOf("ntpinit" to "sysntpd\nntpd\nntpd enabled", bin, "ntpd" to running, "iscntpd" to isc)).sysntpdLeft)
        assertEquals(listOf("sysntpd"), both.others)
        assertTrue(both.foreign)
    }

    /** The offer goes through the install-consent plan and the Packages screen's own install. */
    @Test
    fun `ntpd is planned and installed the way every package is, and applied the way its script needs`() {
        assertEquals("ntpd", Commands.NTPD_PACKAGE)
        assertEquals(Commands.installPlan("ntpd"), Commands.NTPD_PLAN)
        assertEquals(Commands.installPackage("ntpd"), Commands.NTPD_INSTALL)
        listOf("apk add 'ntpd'", "opkg install 'ntpd'", "/etc/init.d/ntpd enable", "/etc/init.d/ntpd start").forEach {
            assertTrue(it, Commands.NTPD_INSTALL.contains(it))
        }
        assertEquals("/etc/init.d/sysntpd reload", Commands.ntpApply(NtpDaemon.BUSYBOX))
        assertEquals("/etc/init.d/ntpd restart", Commands.ntpApply(NtpDaemon.ISC))
        assertEquals("/etc/init.d/sysntpd enable", Commands.ntpEnable(NtpDaemon.BUSYBOX))
        assertEquals("/etc/init.d/ntpd enable", Commands.ntpEnable(NtpDaemon.ISC))
    }

    /**
     * The helper bedtime schedules reuse: which rule, redirect and nat sections match on the
     * clock, named or anonymous, the app's pauses among them.
     */
    @Test
    fun `timed rules are the sections with a time option`() {
        val text = """
            firewall.@defaults[0]=defaults
            firewall.@zone[0]=zone
            firewall.@zone[0].name='lan'
            firewall.@rule[0]=rule
            firewall.@rule[0].name='Allow-DHCP-Renew'
            firewall.@rule[1]=rule
            firewall.@rule[1].name='Kids bedtime'
            firewall.@rule[1].start_time='22:00:00'
            firewall.@rule[1].stop_time='07:00:00'
            firewall.@rule[1].weekdays='Mon Tue Wed Thu Fri'
            firewall.wrtpulse_pause_aabbccddeeff=rule
            firewall.wrtpulse_pause_aabbccddeeff.name='wrtpulse-pause-aa:bb:cc:dd:ee:ff'
            firewall.wrtpulse_pause_aabbccddeeff.src_mac='aa:bb:cc:dd:ee:ff'
            firewall.wrtpulse_pause_aabbccddeeff.stop_date='2026-12-02T22:00:00'
            firewall.@redirect[0]=redirect
            firewall.@redirect[0].name='Game server, evenings'
            firewall.@redirect[0].start_time='18:00'
            firewall.office=nat
            firewall.office.monthdays='1 15'
            firewall.@include[0]=include
            firewall.@include[0].start_time='08:00'
        """.trimIndent()
        val rules = FirewallTime.timedRules(text)
        assertEquals(listOf("@rule[1]", "wrtpulse_pause_aabbccddeeff", "@redirect[0]", "office"), rules.map { it.section })
        assertEquals(listOf("rule", "rule", "redirect", "nat"), rules.map { it.type })
        assertEquals("Kids bedtime", rules[0].name)
        assertEquals(mapOf("start_time" to "22:00:00", "stop_time" to "07:00:00", "weekdays" to "Mon Tue Wed Thu Fri"), rules[0].options)
        assertEquals(listOf(false, true, false, false), rules.map { it.pause })
        assertTrue(FirewallTime.hasTimeMatches(text))
        assertFalse(FirewallTime.hasTimeMatches("firewall.@rule[0]=rule\nfirewall.@rule[0].name='Allow-Ping'"))
        assertFalse(FirewallTime.hasTimeMatches(""))
    }

    @Test
    fun `each pause's live end is read from the ruleset`() {
        val nft = """
            		ether saddr aa:bb:cc:dd:ee:ff meta time <= "2026-12-02 22:00:00" counter packets 0 bytes 0 reject comment "!fw4: wrtpulse-pause-aa:bb:cc:dd:ee:ff"
            		meta time <= "2026-12-03 06:30:00" ether saddr 11:22:33:44:55:66 counter reject comment "!fw4: wrtpulse-pause-11:22:33:44:55:66"
            		ether saddr 99:99:99:99:99:99 counter reject comment "!fw4: wrtpulse-pause-99:99:99:99:99:99"
        """.trimIndent()
        assertEquals(
            mapOf("aa:bb:cc:dd:ee:ff" to "2026-12-02 22:00:00", "11:22:33:44:55:66" to "2026-12-03 06:30:00"),
            Parsers.livePauseEnds(nft),
        )
    }

    /** sysntpd reads `enabled` as a uci bool: every word for on is on, anything else is off. */
    @Test
    fun `enabled takes every word uci's bool does`() {
        fun enabled(v: String) = NtpState(section = true, enabledOption = v).enabled
        listOf("1", "on", "true", "yes", "enabled", "", "ON").forEach { assertTrue(it, enabled(it)) }
        listOf("0", "off", "false", "no", "disabled", "maybe").forEach { assertFalse(it, enabled(it)) }
    }
}
