package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** `/etc/init.d/adblock status` from adblock 4.5.11 (openwrt-25.12), printf '  + %-15s : %s\n'. */
private val STATUS_45 = """
    ::: adblock runtime information
      + adblock_status  : enabled
      + frontend_ver    : -
      + backend_ver     : 4.5.11-r1
      + blocked_domains : 76 412
      + active_feeds    : adguard, adguard_tracking, certpl
      + dns_backend     : dnsmasq (2.90-r4), /tmp/dnsmasq.cfg01411c.d, 1.23 MB
      + run_ifaces      : trigger: -, report: br-lan
      + run_information : base: /tmp, dns: /tmp/dnsmasq.cfg01411c.d, backup: /tmp/adblock-backup, report: /tmp/adblock-report, error: /dev/null
      + run_flags       : shift: ✘, custom feed: ✘, ext. DNS (std/prot/remote/bridge): ✘/✘/✘/✘, force: ✘, flush: ✘, tld: ✔, search: ✘, report: ✔, mail: ✘, jail: ✘, debug: ✘
      + last_run        : mode: start, date / time: 2026-12-03 21:40:00, duration: 0m 25s, memory: 812.34 MB available
      + system_info     : cores: 4, fetch: curl, Test Router, mediatek/filogic, OpenWrt 25.12.0 (r30000)
""".trimIndent()

/** 4.4.2 (openwrt-24.10): the version under adblock_version, an ISO last run, no spaces in the count. */
private val STATUS_44 = """
    ::: adblock runtime information
      + adblock_status  : enabled
      + adblock_version : 4.4.2-r1
      + blocked_domains : 120533
      + active_feeds    : adguard, certpl, stevenblack
      + dns_backend     : unbound (1.22.0-r1), /var/lib/unbound, 4.10 MB
      + run_ifaces      : trigger: wan, report: -
      + run_directories : base: /tmp, dns: /var/lib/unbound, backup: /tmp/adblock-backup, report: /tmp/adblock-report, jail: -
      + run_flags       : shift: ✘, custom feed: ✘, force: ✘, flush: ✘, tld: ✔, search: ✘, report: ✘, mail: ✘, jail: ✘
      + last_run        : mode: reload, 2026-11-30T04:00:12+00:00, duration: 1m 3s, 400.12 MB available
      + system_info     : cores: 2, fetch: uclient-fetch, Test Router, ramips/mt7621, OpenWrt 24.10.4 r28959
""".trimIndent()

/** 4.2.3 (openwrt-23.05), suspended: the count reads 0 while paused. */
private val STATUS_42_PAUSED = """
    ::: adblock runtime information
      + adblock_status  : paused
      + adblock_version : 4.2.3
      + blocked_domains : 0
      + active_sources  : adaway, adguard, disconnect, yoyo
      + dns_backend     : dnsmasq (-), /tmp/dnsmasq.d
      + run_utils       : download: /usr/bin/curl, sort: /usr/libexec/sort-coreutils, awk: /usr/bin/gawk
      + run_ifaces      : trigger: wan, report: -
      + run_directories : base: /tmp, backup: /tmp/adblock-Backup, report: /tmp/adblock-Report, jail: /tmp
      + run_flags       : backup: ✔, tld: ✔, force: ✘, flush: ✘, search: ✘, report: ✘, mail: ✘, jail: ✘
      + last_run        : suspend, 0m 2s, 450 MB available, 1234 KB max. used, 2026-12-01T08:15:30+00:00
      + system          : Test Router, ramips/mt7621, OpenWrt 23.05.5 r24106
""".trimIndent()

/**
 * `report json` from 4.5.11, built the way f_report prints it: `printf '[%s]\n'` around the
 * report file, whose top lists come from awk with tabs and a "count"/"address" pair per entry.
 * Example names only; addresses are RFC 1918.
 */
private val REPORT_45 = "[" + """
{
	"start_date": "2026-12-03",
	"start_time": "00:04:12",
	"end_date": "2026-12-03",
	"end_time": "21:40:03",
	"total": "31460",
	"blocked": "4812",
	"percent": "15.30%",
	"top_clients": [
		{
			"count": "12000",
			"address": "192.168.1.52"
		},
		{
			"count": "9000",
			"address": "192.168.1.10"
		}
	],
	"top_domains": [
		{
			"count": "2210",
			"address": "connectivitycheck.gstatic.com"
		}
	],
	"top_blocked": [
		{
			"count": "742",
			"address": "app-measurement.com"
		},
		{
			"count": "611",
			"address": "googleads.g.doubleclick.net"
		},
		{
			"count": "498",
			"address": "an.facebook.com"
		},
		{
			"count": "377",
			"address": "mobile.pipe.aria.microsoft.com"
		},
		{
			"count": "290",
			"address": "device-metrics-us.amazon.com"
		},
		{
			"count": "120",
			"address": "Ads.Example.COM."
		}
	],
	"requests": [

		{
			"date": "2026-12-03",
			"time": "21:40:03",
			"client": "192.168.1.52",
			"iface": "br-lan",
			"type": "A",
			"domain": "app-measurement.com",
			"rc": "NX"
		}
	]
}""".trimStart('\n') + "]\n"

/**
 * `report json` from 4.2.3 (openwrt-23.05), whose f_report cats the report file as it is: a
 * bare object, not one in an array. Built with the printf calls that write that file: "{ ",
 * each value line ending in ", ", each top list opened with "[ " and its entries joined by
 * ",", and requests with five keys.
 */
private val REPORT_42 = buildString {
    append("{ \n")
    listOf(
        "start_date" to "2026-12-03", "start_time" to "00:04:12", "end_date" to "2026-12-03", "end_time" to "21:40:03",
        "total" to "31460", "blocked" to "4812", "percent" to "15.30%",
    ).forEach { (key, value) -> append("\t\"$key\": \"$value\", \n") }
    fun top(name: String, entries: List<Pair<String, String>>) {
        append("\t\"$name\": [ ")
        entries.forEachIndexed { i, (count, address) ->
            append(if (i == 0) "\n" else ",\n")
            append("\t\t{\n\t\t\t\"count\": \"$count\",\n\t\t\t\"address\": \"$address\"\n\t\t}")
        }
        append("\n\t],\n")
    }
    top("top_clients", listOf("12000" to "192.168.1.52", "9000" to "192.168.1.10"))
    top("top_domains", listOf("2210" to "connectivitycheck.gstatic.com"))
    top("top_blocked", listOf("742" to "app-measurement.com", "611" to "googleads.g.doubleclick.net"))
    append("\t\"requests\": [\n")
    append(
        "\n\t\t{\n\t\t\t\"date\": \"2026-12-03\",\n\t\t\t\"time\": \"21:40:03\",\n\t\t\t\"client\": \"192.168.1.52\"," +
            "\n\t\t\t\"domain\": \"app-measurement.com\",\n\t\t\t\"rc\": \"NX\"\n\t\t}"
    )
    append("\n\t]\n}\n")
}

class AdblockTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun rt(text: String) = Parsers.adblockRuntime(text) ?: error("didn't parse: $text")

    // ---- status ----

    @Test
    fun `4_5 status reads its version, spaced count, backend, report interface and last run`() {
        val r = rt(STATUS_45)
        assertEquals(AdblockStatus.ENABLED, r.status)
        assertEquals("enabled", r.statusWord)
        assertEquals("4.5.11-r1", r.version)
        assertEquals(76_412L, r.domains)
        assertEquals("dnsmasq", r.dns)
        assertEquals("br-lan", r.reportIface)
        assertEquals("2026-12-03 21:40:00", r.lastRun)
        assertEquals("read back: enabled · 76,412 names · dnsmasq", Adblock.readBack(r).en())
    }

    @Test
    fun `older status layouts read the same way`() {
        val r44 = rt(STATUS_44)
        assertEquals(AdblockStatus.ENABLED, r44.status)
        assertEquals("4.4.2-r1", r44.version)
        assertEquals(120_533L, r44.domains)
        assertEquals("unbound", r44.dns)
        assertNull(r44.reportIface)
        assertEquals("2026-11-30 04:00:12", r44.lastRun)

        val r42 = rt(STATUS_42_PAUSED)
        assertEquals(AdblockStatus.PAUSED, r42.status)
        assertEquals("4.2.3", r42.version)
        assertEquals("dnsmasq", r42.dns)
        assertEquals("2026-12-01 08:15:30", r42.lastRun)
        // adblock writes 0 while paused; that isn't the list's size, so nothing shows it.
        assertEquals(0L, r42.domains)
        assertNull(Adblock.names(r42))
        assertEquals("read back: paused · dnsmasq", Adblock.readBack(r42).en())
    }

    @Test
    fun `every status word adblock writes, and the ones it doesn't`() {
        mapOf(
            "enabled" to AdblockStatus.ENABLED, "paused" to AdblockStatus.PAUSED, "processing" to AdblockStatus.PROCESSING,
            "disabled" to AdblockStatus.DISABLED, "stopped" to AdblockStatus.STOPPED, "error" to AdblockStatus.ERROR,
            "Enabled" to AdblockStatus.ENABLED, "running" to AdblockStatus.PROCESSING, "sleeping" to AdblockStatus.UNKNOWN,
        ).forEach { (word, status) ->
            assertEquals(word, status, rt(STATUS_45.replace(": enabled", ": $word")).status)
        }
        assertEquals(AdblockStatus.UNKNOWN, rt(STATUS_45.replace(": enabled", ": -")).status)
        assertEquals(AdblockStatus.NONE, rt("::: no adblock runtime information available").status)
        assertNull(Parsers.adblockRuntime(""))
        assertNull(Parsers.adblockRuntime("sh: /etc/init.d/adblock: not found"))
        // A count that isn't one, and one far too long to be one.
        assertNull(rt(STATUS_45.replace("76 412", "-")).domains)
        assertNull(rt(STATUS_45.replace("76 412", "1234567890123")).domains)
    }

    @Test
    fun `4_4 and 4_2 write running while they build, which reads as building, with the word kept`() {
        listOf(STATUS_44, STATUS_42_PAUSED).forEach { text ->
            val r = rt(text.replace(Regex("""(adblock_status\s+: )\w+""")) { it.groupValues[1] + "running" })
            assertEquals(AdblockStatus.PROCESSING, r.status)
            assertEquals("running", r.statusWord)
            assertNull(Adblock.names(r))
            assertTrue(Adblock.readBack(r).en().startsWith("read back: running"))
            assertEquals("adblock · building its lists", Adblock.hubSummary(AdblockState(installed = true, runtime = r)).en())
            assertNull(Adblock.switchFor(AdblockState(installed = true, runtime = r)))
        }
    }

    // ---- the report ----

    @Test
    fun `the report keeps its window, counts and top blocked names, and nothing of its requests`() {
        val r = Parsers.adblockReport(REPORT_45) ?: error("no report")
        assertEquals("2026-12-03", r.startDate)
        assertEquals("00:04:12", r.startTime)
        assertEquals("21:40:03", r.endTime)
        assertEquals(31_460L, r.total)
        assertEquals(4_812L, r.blocked)
        assertEquals("15.3%", Adblock.share(r))
        assertEquals(
            listOf(
                BlockedName("app-measurement.com", 742), BlockedName("googleads.g.doubleclick.net", 611),
                BlockedName("an.facebook.com", 498), BlockedName("mobile.pipe.aria.microsoft.com", 377),
                BlockedName("device-metrics-us.amazon.com", 290), BlockedName("ads.example.com", 120),
            ),
            r.topBlocked,
        )
        // The model has nowhere to keep a client address or the request list.
        assertFalse(r.toString().contains("192.168.1.52"))
        assertFalse(r.toString().contains("connectivitycheck"))
    }

    @Test
    fun `a report with adblock's map on, an empty one, and no report at all`() {
        // f_report prints '[%s]]' over the report and the map's ",[{}…" lines.
        val withMap = REPORT_45.trimEnd().removeSuffix("]") +
            "\n,[{},{\"homeIP\": {\"status\": \"success\", \"lat\": 0.0, \"lon\": 0.0}}\n]]\n"
        assertEquals(31_460L, Parsers.adblockReport(withMap)?.total)
        val empty = "[{ \n\t\"start_date\": \"2026-12-03\", \n\t\"start_time\": \"10:00:00\", \n\t\"end_date\": \"2026-12-03\", " +
            "\n\t\"end_time\": \"10:00:05\", \n\t\"total\": \"3\", \n\t\"blocked\": \"\", \n\t\"percent\": \"0.00%\", " +
            "\n\t\"top_clients\": [ \n\t],\n\t\"top_domains\": [ \n\t],\n\t\"top_blocked\": [ \n\t],\n\t\"requests\": [\n\n\t]\n}]\n"
        val e = Parsers.adblockReport(empty) ?: error("no report")
        assertEquals(3L, e.total)
        assertEquals(0L, e.blocked)
        assertEquals(emptyList<BlockedName>(), e.topBlocked)
        assertEquals("0.0%", Adblock.share(e))
        // Nothing built yet, the init's refusal while another run is alive, and garbage.
        assertNull(Parsers.adblockReport(""))
        assertNull(Parsers.adblockReport("::: no adblock runtime information available"))
        assertNull(Parsers.adblockReport("[{ \"total\": \"lots\" }]"))
        assertNull(Parsers.adblockReport("[not json"))
        // More blocked than queries can't be, and isn't shown as such.
        assertEquals(31_460L, Parsers.adblockReport(REPORT_45.replace("\"4812\"", "\"99999\""))?.blocked)
    }

    @Test
    fun `4_2's report, a bare object, reads the same as the array 4_4 and 4_5 print`() {
        val r = Parsers.adblockReport(REPORT_42) ?: error("4.2's report didn't parse")
        assertEquals("2026-12-03", r.startDate)
        assertEquals("00:04:12", r.startTime)
        assertEquals("21:40:03", r.endTime)
        assertEquals(31_460L, r.total)
        assertEquals(4_812L, r.blocked)
        assertEquals(
            listOf(BlockedName("app-measurement.com", 742), BlockedName("googleads.g.doubleclick.net", 611)),
            r.topBlocked,
        )
        assertFalse(r.toString().contains("192.168.1.52"))
        // A bare object that isn't a report, and one cut off.
        assertNull(Parsers.adblockReport("{ \"total\": \"lots\" }"))
        assertNull(Parsers.adblockReport(REPORT_42.take(120)))
    }

    @Test
    fun `the window says report window, with dates once it isn't today on the router`() {
        val r = Parsers.adblockReport(REPORT_45)!!
        assertEquals("report window 00:04–21:40", Adblock.window(r, "2026-12-03").en())
        assertEquals("report window 3 Dec 00:04–21:40", Adblock.window(r, "2026-12-05").en())
        assertEquals(
            "report window 2 Dec 23:10 – 3 Dec 21:40",
            Adblock.window(r.copy(startDate = "2026-12-02", startTime = "23:10:00"), "2026-12-03").en(),
        )
        assertEquals("report window 3 Dec 00:04–21:40", Adblock.window(r, null).en())
        assertEquals("21:40", Adblock.clock("2026-12-03 21:40:00"))
        assertNull(Adblock.clock(null))
    }

    // ---- the allowlist ----

    @Test
    fun `allow takes exactly the names adblock keeps on its allowlist`() {
        listOf(
            "s.youtube.com" to "s.youtube.com",
            "  Ads.Example.COM " to "ads.example.com",
            "xn--bcher-kva.example" to "xn--bcher-kva.example",
            "a-b.c0.example.org" to "a-b.c0.example.org",
            "1.2.3.example" to "1.2.3.example",
            "${"a".repeat(63)}.com" to "${"a".repeat(63)}.com",
        ).forEach { (raw, name) -> assertEquals(raw, DomainCheck.Ok(name), Adblock.checkDomain(raw)) }
        listOf(
            "", "   ", "com", "localhost", "localhost.lan", "loopback.example", "s.youtube.com.", ".example.com",
            "a..example.com", "-ads.example.com", "ads-.example.com", "ads.example.-com", "ads.example.c-",
            "192.168.1.1", "ads.example.1com", "*.example.com", "https://ads.example.com",
            "ads.example.com/path", "ads example.com", "ads_x.example.com", "bücher.example", "ads.example.com\n",
            "x'; reboot; echo '.example.com", "\$(reboot).example.com", "`reboot`.example.com", "a;b.example.com",
            "a|b.example.com", "a&b.example.com", "a>b.example.com", "a\\b.example.com", "-n.example.com",
            "${"a".repeat(64)}.com", "${"a.".repeat(126)}com", "ads.example.com\u0000",
        ).forEach { raw ->
            val c = Adblock.checkDomain(raw)
            if (raw == "ads.example.com\n") {
                // Trailing whitespace is trimmed, as the field's text would be.
                assertEquals(DomainCheck.Ok("ads.example.com"), c)
            } else {
                assertTrue("took '$raw'", c is DomainCheck.Bad)
            }
        }
        // Every refusal says why.
        assertEquals(
            "A whole name with a dot in it, like example.com.",
            (Adblock.checkDomain("com") as DomainCheck.Bad).reason.en(),
        )
        assertEquals(
            "The last part has to start with a letter: adblock takes names, not addresses.",
            (Adblock.checkDomain("192.168.1.1") as DomainCheck.Bad).reason.en(),
        )
    }

    @Test
    fun `adblock before 4_4_3 keeps a name only when its last part is letters, and 4_2 reads the whitelist`() {
        // 22.03's 4.1.5, 23.05's 4.2.3 and 24.10's 4.4.2; not 4.4.5 and on, with f_chkdom.
        listOf("4.1.5-r1", "4.2.3", "4.4.2-r1").forEach { assertTrue(it, Adblock.lettersOnlyTld(it, Adblock.ALLOWLIST)) }
        listOf("4.4.5-r2", "4.5.11-r1", "5.0.0").forEach { assertFalse(it, Adblock.lettersOnlyTld(it, Adblock.WHITELIST)) }
        // No version to go by: the whitelist is 4.2's.
        assertTrue(Adblock.lettersOnlyTld(null, Adblock.WHITELIST))
        assertFalse(Adblock.lettersOnlyTld(null, Adblock.ALLOWLIST))
        assertFalse(Adblock.lettersOnlyTld("-", null))

        assertEquals(DomainCheck.Ok("shop.example.xn--p1ai"), Adblock.checkDomain("shop.example.xn--p1ai"))
        assertEquals(
            "This router's adblock takes only letters in the last part, and would skip this name.",
            (Adblock.checkDomain("shop.example.xn--p1ai", lettersOnlyTld = true) as DomainCheck.Bad).reason.en(),
        )
        assertTrue(Adblock.checkDomain("ads.example.c0m", lettersOnlyTld = true) is DomainCheck.Bad)
        assertEquals(DomainCheck.Ok("s.youtube.com"), Adblock.checkDomain(" S.YouTube.com", lettersOnlyTld = true))
        assertFalse(Adblock.keeps("shop.example.xn--p1ai", lettersOnlyTld = true))
        assertFalse(Adblock.keeps("com", lettersOnlyTld = true))
        assertTrue(Adblock.keeps("s.youtube.com", lettersOnlyTld = true))

        assertEquals(Adblock.WHITELIST, Adblock.allowlistOf("4.2.3"))
        assertEquals(Adblock.ALLOWLIST, Adblock.allowlistOf("4.4.2-r1"))
        assertEquals(Adblock.ALLOWLIST, Adblock.allowlistOf("4.5.11-r1"))
        assertNull(Adblock.allowlistOf(null))
        assertNull(Adblock.allowlistOf("-"))
        // The version picks the file, whichever the router has.
        fun state(version: String?, file: String?) =
            AdblockState(installed = true, runtime = AdblockRuntime(AdblockStatus.ENABLED, version = version), allowlistFile = file)
        assertEquals(Adblock.WHITELIST, Adblock.allowlistFor(state("4.2.3", Adblock.ALLOWLIST)))
        assertEquals(Adblock.ALLOWLIST, Adblock.allowlistFor(state("4.4.2-r1", Adblock.WHITELIST)))
        assertEquals(Adblock.WHITELIST, Adblock.allowlistFor(state(null, Adblock.WHITELIST)))
        assertEquals(Adblock.ALLOWLIST, Adblock.allowlistFor(state(null, null)))

        // No runtime information yet, so no version: the file on the router, and with 4.2's file, 4.2's rule.
        val read = Parsers.adblockState(
            listOf(
                "${Commands.SECTION} adblock", "present",
                "${Commands.SECTION} status", "::: no adblock runtime information available",
                "${Commands.SECTION} allow", "file=${Adblock.WHITELIST}", "name=a.example.com", "name=b.example.xn--p1ai",
            ).joinToString("\n")
        )
        assertEquals(Adblock.WHITELIST, read.allowlistFile)
        assertEquals(listOf("a.example.com"), read.allowlist)
    }

    @Test
    fun `a two-label name like co_uk is flagged as a suffix many sites share, and still allowed`() {
        listOf("co.uk", "com.au", "ac.jp", "org.uk", "gov.in", "net.br").forEach { assertTrue(it, Adblock.looksLikeSuffix(it)) }
        listOf("bbc.co.uk", "example.com", "co.com", "github.io", "shop.de", "co.u1").forEach {
            assertFalse(it, Adblock.looksLikeSuffix(it))
        }
        assertEquals(DomainCheck.Ok("co.uk"), Adblock.checkDomain("co.uk"))
    }

    @Test
    fun `what adblock keeps of a line, as the read reports it`() {
        assertTrue(Adblock.keeps("s.youtube.com"))
        assertTrue(Adblock.keeps("com"))
        assertFalse(Adblock.keeps("S.youtube.com"))
        assertFalse(Adblock.keeps("bad_name.example"))
        assertFalse(Adblock.keeps("${"a".repeat(64)}.com"))
        assertFalse(Adblock.keeps("x.y."))
    }

    // ---- commands ----

    @Test
    fun `the switch is adblock's own suspend and resume, and only from enabled or paused`() {
        assertEquals("/etc/init.d/adblock suspend", Commands.adblockSwitch(AdblockSwitch.SUSPEND))
        assertEquals("/etc/init.d/adblock resume", Commands.adblockSwitch(AdblockSwitch.RESUME))
        fun state(status: AdblockStatus) = AdblockState(installed = true, runtime = AdblockRuntime(status))
        assertEquals(AdblockSwitch.SUSPEND, Adblock.switchFor(state(AdblockStatus.ENABLED)))
        assertEquals(AdblockSwitch.RESUME, Adblock.switchFor(state(AdblockStatus.PAUSED)))
        AdblockStatus.entries.filter { it != AdblockStatus.ENABLED && it != AdblockStatus.PAUSED }.forEach {
            assertNull(it.name, Adblock.switchFor(state(it)))
        }
    }

    @Test
    fun `allow appends the name if it's missing, then reloads, and builds only from a name that passed`() {
        val cmd = Commands.adblockAllow(Adblock.ALLOWLIST, "s.youtube.com")
        assertEquals(
            listOf(
                "f=/etc/adblock/adblock.allowlist",
                "if ! grep -qxF 's.youtube.com' \"\$f\" 2>/dev/null; then",
                "  [ -n \"\$(tail -c 1 \"\$f\" 2>/dev/null)\" ] && echo >> \"\$f\"",
                "  echo 's.youtube.com' >> \"\$f\" || exit 3",
                "fi",
                "grep -qxF 's.youtube.com' \"\$f\" && echo listed",
                "/etc/init.d/adblock reload",
            ),
            cmd.split('\n'),
        )
        assertTrue(Commands.adblockAllow(Adblock.WHITELIST, "s.youtube.com").startsWith("f=/etc/adblock/adblock.whitelist\n"))
        listOf("it's.example.com", "S.YouTube.com", "a b.example.com", "\$(reboot).example.com", "com", "x.example.com.").forEach {
            try {
                Commands.adblockAllow(Adblock.ALLOWLIST, it)
                fail("built for $it")
            } catch (_: IllegalArgumentException) {
            }
        }
        try {
            Commands.adblockAllow("/tmp/x; reboot", "s.youtube.com")
            fail("built for another file")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun `the read asks adblock only for its status and whether rc d starts it`() {
        val read = Commands.ADBLOCK_STATE
        assertTrue(read.contains("/etc/init.d/adblock status"))
        assertTrue(read.contains("/etc/init.d/adblock enabled"))
        listOf("suspend", "resume", "reload", "restart", " start", " stop", "report json", "report gen", "uci set", "uci commit", "apk ", "opkg ").forEach {
            assertFalse("the read runs '$it'", read.contains(it))
        }
        // No `|| true`: the init's exit 1 is how a refusal shows apart from "no report built".
        assertEquals("/etc/init.d/adblock report json 2>/dev/null", Commands.ADBLOCK_REPORT)
        assertEquals("/etc/init.d/adblock report gen", Commands.ADBLOCK_REPORT_GEN)
        assertTrue(Commands.ADBLOCK_PLAN.contains("apk add --simulate 'adblock'"))
        assertTrue(Commands.ADBLOCK_PLAN.contains("opkg install --noaction 'adblock'"))
        assertTrue(Commands.ADBLOCK_INSTALL.contains("apk add adblock >/dev/null"))
        assertTrue(Commands.ADBLOCK_INSTALL.endsWith("command -v adblock.sh"))
    }

    // ---- the hub ----

    @Test
    fun `the hub line names what the router runs, never a count adblock doesn't have`() {
        val on = AdblockState(installed = true, runtime = rt(STATUS_45))
        assertEquals("adblock · on · 76,412 names", Adblock.hubSummary(on).en())
        assertEquals("adblock · off · suspended", Adblock.hubSummary(on.copy(runtime = rt(STATUS_42_PAUSED))).en())
        assertEquals(
            "adblock · building its lists",
            Adblock.hubSummary(on.copy(runtime = AdblockRuntime(AdblockStatus.PROCESSING, domains = 0))).en(),
        )
        assertEquals("adblock · stopped", Adblock.hubSummary(on.copy(runtime = AdblockRuntime(AdblockStatus.STOPPED))).en())
        assertEquals("adblock · not running", Adblock.hubSummary(on.copy(runtime = AdblockRuntime(AdblockStatus.NONE))).en())
        assertEquals("adblock · error, not blocking", Adblock.hubSummary(on.copy(runtime = AdblockRuntime(AdblockStatus.ERROR))).en())
        assertTrue(Adblock.hubWarns(on.copy(runtime = AdblockRuntime(AdblockStatus.ERROR))))
        assertFalse(Adblock.hubWarns(on))
        assertEquals("adblock · on", Adblock.hubSummary(on.copy(runtime = AdblockRuntime(AdblockStatus.ENABLED))).en())
        assertEquals("AdGuard Home · running", Adblock.hubSummary(AdblockState(agh = AghInfo("/usr/bin/AdGuardHome", true, "0.0.0.0:3000"))).en())
        assertEquals("AdGuard Home · not running", Adblock.hubSummary(AdblockState(others = setOf(Adblock.AGH))).en())
        assertEquals("adblock-lean installed", Adblock.hubSummary(AdblockState(others = setOf(Adblock.LEAN))).en())
        assertEquals("adblock-fast installed", Adblock.hubSummary(AdblockState(others = setOf(Adblock.FAST))).en())
        assertEquals("none installed", Adblock.hubSummary(AdblockState()).en())
        assertFalse(AdblockState().anyBlocker)
        assertTrue(AdblockState(others = setOf(Adblock.FAST)).anyBlocker)

        // AdGuard Home's card joins adblock's once adblock is known not to block.
        val agh = AghInfo("/usr/bin/AdGuardHome", true, "0.0.0.0:3000")
        listOf(AdblockStatus.STOPPED, AdblockStatus.DISABLED, AdblockStatus.ERROR, AdblockStatus.NONE).forEach {
            assertTrue(it.name, Adblock.aghBeside(AdblockState(installed = true, runtime = AdblockRuntime(it), agh = agh)))
        }
        // Not while adblock builds, as through Allow's reload, which by default keeps the old list
        // meanwhile, so the card doesn't come and go; nor on a word this app doesn't know.
        listOf(AdblockStatus.PROCESSING, AdblockStatus.UNKNOWN).forEach {
            assertFalse(it.name, Adblock.aghBeside(AdblockState(installed = true, runtime = AdblockRuntime(it), agh = agh)))
        }
        val running44 = rt(STATUS_44.replace(Regex("""(adblock_status\s+: )\w+""")) { it.groupValues[1] + "running" })
        assertFalse(Adblock.aghBeside(on.copy(runtime = running44, agh = agh)))
        assertTrue(Adblock.aghBeside(on.copy(runtime = AdblockRuntime(AdblockStatus.STOPPED), others = setOf(Adblock.AGH))))
        assertFalse(Adblock.aghBeside(on.copy(agh = agh)))
        assertFalse(Adblock.aghBeside(on.copy(runtime = rt(STATUS_42_PAUSED), agh = agh)))
        assertFalse(Adblock.aghBeside(on.copy(runtime = AdblockRuntime(AdblockStatus.STOPPED))))
        // Without adblock, AdGuard Home's card is the page's own, not one beside it.
        assertFalse(Adblock.aghBeside(AdblockState(agh = agh)))
    }

    // ---- AdGuard Home ----

    @Test
    fun `AdGuard Home's page is at the router's address when it listens on all of them`() {
        assertEquals(AghPage.At("http://192.168.1.1:3000/"), Adblock.aghPage("0.0.0.0:3000", "192.168.1.1"))
        assertEquals(AghPage.At("http://192.168.1.1:3000/"), Adblock.aghPage("'[::]:3000'", "192.168.1.1"))
        assertEquals(AghPage.At("http://192.168.1.1/"), Adblock.aghPage("0.0.0.0:80", "192.168.1.1"))
        assertEquals(AghPage.At("http://192.168.8.1:8080/"), Adblock.aghPage("192.168.8.1:8080", "192.168.1.1"))
        assertEquals(AghPage.At("http://[fd00::1]:3000/"), Adblock.aghPage("[fd00::1]:3000", "192.168.1.1"))
        assertEquals(AghPage.At("http://[fd00::1]:3000/"), Adblock.aghPage("0.0.0.0:3000", "fd00::1"))
        assertEquals(AghPage.LocalOnly("127.0.0.1:3000"), Adblock.aghPage("127.0.0.1:3000", "192.168.1.1"))
        assertEquals(AghPage.Unknown, Adblock.aghPage(null, "192.168.1.1"))
        assertEquals(AghPage.Unknown, Adblock.aghPage("0.0.0.0:99999", "192.168.1.1"))
        assertEquals(AghPage.Unknown, Adblock.aghPage("example.com:3000", "192.168.1.1"))
        // Hex-letter names, brackets that don't pair, and addresses that aren't ones name no host.
        listOf(
            "face.cafe:80", "dead.beef.cafe:3000", "'face.cafe:80'", "[fd00::1:3000", "fd00::1]:3000", "fd00::1:3000",
            "[0.0.0.0]:3000", "999.1.1.1:3000", "1.2.3:3000", "01.2.3.4:3000", "[cafe]:80", "[1:2:3:4:5:6:7:8:9]:80",
            "[1::2::3]:80", "[fe80::1%br-lan]:3000",
        ).forEach { assertEquals(it, AghPage.Unknown, Adblock.aghPage(it, "192.168.1.1")) }
        assertEquals(AghPage.LocalOnly("[::1]:3000"), Adblock.aghPage("[::1]:3000", "192.168.1.1"))
        assertEquals(AghPage.At("http://[fd00:0:0:0:0:0:0:1]:3000/"), Adblock.aghPage("[FD00:0:0:0:0:0:0:1]:3000", "192.168.1.1"))
        assertEquals(AghPage.At("http://10.0.0.1/"), Adblock.aghPage("10.0.0.1:80", "192.168.1.1"))
        assertEquals(AghInfo("/usr/bin/AdGuardHome", true, "0.0.0.0:3000"), Parsers.aghInfo("bin=/usr/bin/AdGuardHome\npid=4321\nhttp=0.0.0.0:3000"))
        assertEquals(AghInfo(), Parsers.aghInfo("bin=\npid=\n"))
    }

    // ---- the exact commands, run ----

    @Test
    fun `allow appends once, mends a missing last newline, and reloads each time`() {
        listOf(false, true).forEach { busybox ->
            val run = runAllow("a.example.com\nb.example.com", busybox = busybox)
            assertEquals(0, run.exit)
            assertEquals("a.example.com\nb.example.com\ns.youtube.com\n", run.file)
            assertEquals(listOf("reload"), run.init)
            // It reads the name back from the whole file before the reload.
            assertEquals(Commands.ADBLOCK_LISTED, run.out.trim())
            // A second Allow of the same name adds nothing and reloads again.
            val again = runAllow(run.file, busybox = busybox)
            assertEquals(run.file, again.file)
            assertEquals(listOf("reload"), again.init)
            assertEquals(Commands.ADBLOCK_LISTED, again.out.trim())
            // Far down a long list, where the state read's first 2000 lines don't reach.
            val long = runAllow((1..2500).joinToString("\n", postfix = "\n") { "n$it.example.com" }, busybox = busybox)
            assertTrue(long.file.endsWith("n2500.example.com\ns.youtube.com\n"))
            assertEquals(Commands.ADBLOCK_LISTED, long.out.trim())
            // No file yet, an empty one, and one that ends in a newline.
            assertEquals("s.youtube.com\n", runAllow(null, busybox = busybox).file)
            assertEquals("s.youtube.com\n", runAllow("", busybox = busybox).file)
            assertEquals("# mine\nx.example.org\ns.youtube.com\n", runAllow("# mine\nx.example.org\n", busybox = busybox).file)
            // A line that only contains the name isn't the name.
            assertEquals(
                "ads.s.youtube.com\ns.youtube.com.evil\ns.youtube.com\n",
                runAllow("ads.s.youtube.com\ns.youtube.com.evil\n", busybox = busybox).file,
            )
        }
    }

    @Test
    fun `allow reports the reload's refusal, and doesn't reload when it can't write`() {
        listOf(false, true).forEach { busybox ->
            val refused = runAllow("a.example.com\n", busybox = busybox, reloadExit = 1)
            assertEquals(1, refused.exit)
            assertEquals("a.example.com\ns.youtube.com\n", refused.file)

            val ro = runAllow("a.example.com\n", busybox = busybox, readOnly = true)
            assertEquals(3, ro.exit)
            assertEquals("a.example.com\n", ro.file)
            assertEquals(emptyList<String>(), ro.init)
            assertEquals("", ro.out.trim())
        }
    }

    @Test
    fun `the whole read, run as one command, brings back the state and writes nothing`() {
        listOf(false, true).forEach { busybox ->
            val run = runState(busybox)
            val s = Parsers.adblockState(run.out)
            assertTrue(s.now!!.matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""")))
            assertTrue(s.installed)
            assertTrue(s.bootEnabled)
            assertEquals("1", s.uciEnabled)
            assertEquals("1", s.uciReport)
            assertTrue(s.reportsOn)
            assertTrue(s.tcpdump)
            assertEquals(rt(STATUS_45), s.runtime)
            assertEquals(Adblock.ALLOWLIST, s.allowlistFile)
            assertEquals(listOf("ads.example.com", "good.example.org", "x.example.net"), s.allowlist)
            assertEquals(setOf(Adblock.AGH), s.others)
            assertEquals(AghInfo("${run.dir}/bin/AdGuardHome", true, "0.0.0.0:3000"), s.agh)
            // adblock's init was asked whether rc.d starts it and for its status, nothing else;
            // uci only read.
            assertEquals(listOf("enabled", "status"), run.init)
            assertEquals(listOf("-q show adblock.global"), run.uci)
            // The AdGuard Home config's password hash stayed on the router.
            assertFalse(run.out.contains("\$2y\$10\$"))
            assertFalse(run.out.contains("users"))
        }
    }

    @Test
    fun `an old AdGuard Home config, one found through uci, and none`() {
        listOf(false, true).forEach { busybox ->
            val old = runState(busybox, yaml = AGH_OLD, viaUci = true)
            assertEquals("192.168.1.1:8080", Parsers.adblockState(old.out).agh.address)
            assertFalse(old.out.contains("\$2a\$10\$"))
            assertEquals(listOf("-q show adblock.global", "-q get adguardhome.config.config_file"), old.uci)
            val none = runState(busybox, yaml = null, viaUci = true)
            assertNull(Parsers.adblockState(none.out).agh.address)
        }
    }

    @Test
    fun `an allowlist or a config can't start a section of its own or forge a value`() {
        val marker = Commands.SECTION
        val hostileAllow = "good.example.org\n$marker status\n  + adblock_status  : paused\n$marker allow\nfile=/etc/passwd\nname=x.example.net\r$marker uci\n"
        val hostileYaml = "http:\n  address: $marker\n  session_ttl: 720h\nusers:\n  - name: admin\n    password: \$2y\$10\$x\n"
        listOf(false, true).forEach { busybox ->
            val run = runState(busybox, allowlist = hostileAllow, yaml = hostileYaml)
            assertFalse(run.out.lines().any { it.startsWith(marker) && it.trim() !in MARKERS })
            val s = Parsers.adblockState(run.out)
            assertEquals(AdblockStatus.ENABLED, s.status)
            assertEquals(Adblock.ALLOWLIST, s.allowlistFile)
            assertEquals(listOf("good.example.org"), s.allowlist)
            assertEquals(marker, s.agh.address)
            assertEquals(AghPage.Unknown, Adblock.aghPage(s.agh.address, "192.168.1.1"))
        }
    }

    @Test
    fun `nothing installed reads as none, with no runtime`() {
        val text = listOf(
            "${Commands.SECTION} now", "2026-12-03 21:40:12",
            "${Commands.SECTION} adblock", "",
            "${Commands.SECTION} boot", "",
            "${Commands.SECTION} uci", "",
            "${Commands.SECTION} tcpdump", "",
            "${Commands.SECTION} status", "",
            "${Commands.SECTION} allow", "",
            "${Commands.SECTION} others", "",
            "${Commands.SECTION} agh", "bin=", "pid=",
        ).joinToString("\n")
        val s = Parsers.adblockState(text)
        assertFalse(s.installed)
        assertNull(s.runtime)
        assertEquals(AdblockStatus.NONE, s.status)
        assertFalse(s.anyBlocker)
        assertNull(s.allowlistFile)
        assertEquals(Adblock.ALLOWLIST, Adblock.allowlistFor(s))
        // Installed but never run since boot: no runtime information.
        val fresh = Parsers.adblockState(
            text.replace("${Commands.SECTION} adblock\n", "${Commands.SECTION} adblock\npresent")
                .replace("${Commands.SECTION} status\n", "${Commands.SECTION} status\n::: no adblock runtime information available")
        )
        assertTrue(fresh.installed)
        assertEquals(AdblockStatus.NONE, fresh.status)
    }

    @Test
    fun `with both allowlist files on the router, the read lists the one adblock's version reads`() {
        listOf(false, true).forEach { busybox ->
            val old = Parsers.adblockState(
                runState(busybox, whitelist = "Old.Example.com\nshop.example.xn--p1ai\n", statusText = STATUS_42_PAUSED).out
            )
            assertEquals(Adblock.WHITELIST, old.allowlistFile)
            assertEquals(Adblock.WHITELIST, Adblock.allowlistFor(old))
            // 4.2 skips a name whose last part isn't letters, so the read doesn't count it either.
            assertEquals(listOf("old.example.com"), old.allowlist)
            val new = Parsers.adblockState(runState(busybox, whitelist = "old.example.com\n").out)
            assertEquals(Adblock.ALLOWLIST, new.allowlistFile)
            assertEquals(listOf("ads.example.com", "good.example.org", "x.example.net"), new.allowlist)
        }
    }

    // ---- helpers ----

    private class AllowRun(val exit: Int, val file: String, val init: List<String>, val out: String)

    /**
     * [Commands.adblockAllow] in sh, against an allowlist in a temp folder ([content] null for no
     * file at all) and a stand-in init script that logs each call and exits [reloadExit].
     */
    private fun runAllow(content: String?, busybox: Boolean, reloadExit: Int = 0, readOnly: Boolean = false): AllowRun {
        val dir = tmp.newFolder()
        val file = File(dir, "adblock.allowlist")
        if (content != null) file.writeText(content)
        if (readOnly) {
            file.writeText(content.orEmpty())
            file.setWritable(false)
            assumeTrue("needs a file this user can't write", !file.canWrite())
        }
        val log = File(dir, "init.log")
        val init = exe(File(dir, "adblock.init"), "echo \"\$1\" >> '${log.path}'\nexit $reloadExit")
        val bin = busyboxBin(dir, busybox)
        val script = Commands.adblockAllow(Adblock.ALLOWLIST, "s.youtube.com")
            .replace(Adblock.ALLOWLIST, file.path)
            .replace(Commands.ADBLOCK_INIT, init.path)
        assertFalse(script.contains("/etc/"))
        val (exit, out) = runShell(script, dir, shell(busybox), path = bin?.let { it.path + ":" + System.getenv("PATH") })
        return AllowRun(exit, if (file.exists()) file.readText() else "", log.takeIf { it.exists() }?.readLines().orEmpty(), out)
    }

    private class StateRun(val out: String, val init: List<String>, val uci: List<String>, val dir: File)

    /**
     * [Commands.ADBLOCK_STATE] in sh, with stand-ins on PATH for uci, pidof, tcpdump and
     * AdGuardHome, temp files in place of adblock's init script and script, its allowlist, the
     * other blockers' init scripts, AdGuard Home's config and the process's cmdline. Returns the
     * output with the allowlist's real path put back, and every call to the init script and uci.
     */
    private fun runState(
        busybox: Boolean,
        allowlist: String = ALLOWLIST_FILE,
        yaml: String? = AGH_NEW,
        viaUci: Boolean = false,
        whitelist: String? = null,
        statusText: String = STATUS_45,
    ): StateRun {
        val dir = tmp.newFolder()
        val bin = busyboxBin(dir, busybox) ?: File(dir, "bin").apply { mkdirs() }
        val allow = File(dir, "adblock.allowlist").apply { writeText(allowlist) }
        val white = File(dir, "adblock.whitelist")
        if (whitelist != null) white.writeText(whitelist)
        val conf = File(dir, "adguardhome.yaml")
        if (yaml != null) conf.writeText(yaml)
        val cmdline = File(dir, "cmdline").apply {
            writeBytes(listOf("/usr/bin/AdGuardHome", "--config", conf.path, "--logfile", "syslog").joinToString("\u0000", postfix = "\u0000").toByteArray())
        }
        val initLog = File(dir, "init.log")
        val uciLog = File(dir, "uci.log")
        val status = File(dir, "status.txt").apply { writeText(statusText + "\n") }
        val init = exe(
            File(dir, "adblock.init"),
            """
            echo "${'$'}1" >> '${initLog.path}'
            case "${'$'}1" in
              enabled) exit 0 ;;
              status) cat '${status.path}' ;;
              *) exit 1 ;;
            esac
            """.trimIndent(),
        )
        val script = exe(File(dir, "adblock.sh"), "exit 0")
        val initd = File(dir, "init.d").apply { mkdirs() }
        exe(File(initd, Adblock.AGH), "exit 0")
        exe(
            File(bin, "uci"),
            """
            echo "${'$'}*" >> '${uciLog.path}'
            case "${'$'}*" in
              "-q show adblock.global") printf '%s\n' "adblock.global=adblock" "adblock.global.adb_enabled='1'" \
                "adblock.global.adb_report='1'" "adblock.global.adb_mailreceiver='someone@example.com'" ;;
              "-q get adguardhome.config.config_file") ${if (viaUci) "echo '${conf.path}'" else "exit 1"} ;;
              *) exit 1 ;;
            esac
            """.trimIndent(),
        )
        exe(File(bin, "pidof"), if (viaUci) "exit 1" else "[ \"${'$'}1\" = AdGuardHome ] && echo '4321 4322'")
        exe(File(bin, "tcpdump"), "exit 0")
        exe(File(bin, "AdGuardHome"), "exit 0")
        val run = Commands.ADBLOCK_STATE
            // busybox sh runs its own pidof applet ahead of PATH, as OpenWrt's does, so the stand-in goes in by path.
            .replace("pidof AdGuardHome", "${File(bin, "pidof").path} AdGuardHome")
            .replace("${Commands.ADBLOCK_INIT} ", "${init.path} ")
            .replace("/usr/bin/adblock.sh", script.path)
            .replace(Adblock.ALLOWLIST, allow.path)
            .replace(Adblock.WHITELIST, white.path)
            .replace("/etc/init.d/\$s", "${initd.path}/\$s")
            .replace("/proc/\$p/cmdline", cmdline.path)
            .replace("/etc/adguardhome/adguardhome.yaml", if (viaUci) File(dir, "missing.yaml").path else conf.path)
            .replace("/etc/adguardhome.yaml", File(dir, "missing2.yaml").path)
        assertFalse(run, run.contains("/etc/"))
        val (exit, out) = runShell(run, dir, shell(busybox), path = bin.path + ":" + System.getenv("PATH"))
        assertEquals(0, exit)
        return StateRun(
            out = out.replace(allow.path, Adblock.ALLOWLIST).replace(white.path, Adblock.WHITELIST),
            init = initLog.takeIf { it.exists() }?.readLines().orEmpty(),
            uci = uciLog.takeIf { it.exists() }?.readLines().orEmpty(),
            dir = dir,
        )
    }

    /** A folder of busybox's own applets, first on PATH, so the read runs OpenWrt's tools and not this machine's. */
    private fun busyboxBin(dir: File, busybox: Boolean): File? {
        if (!busybox) return null
        assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        val bin = File(dir, "bin").apply { mkdirs() }
        listOf("grep", "sed", "awk", "tr", "head", "tail", "cut", "cat", "date").forEach {
            java.nio.file.Files.createSymbolicLink(File(bin, it).toPath(), File(BUSYBOX).toPath())
        }
        return bin
    }

    private fun exe(file: File, body: String): File = file.apply {
        writeText("#!/bin/sh\n$body\n")
        setExecutable(true)
    }

    private fun shell(busybox: Boolean): List<String> {
        if (busybox) assumeTrue("needs busybox", File(BUSYBOX).canExecute())
        return if (busybox) listOf(BUSYBOX, "sh", "-c") else listOf("/bin/sh", "-c")
    }

    /** Runs [script]; the exit code and stdout. */
    private fun runShell(script: String, dir: File, shell: List<String>, path: String? = null): Pair<Int, String> {
        assumeTrue("needs a POSIX sh", File(shell.first()).canExecute())
        val proc = ProcessBuilder(shell + script).apply {
            directory(dir)
            redirectErrorStream(false)
            if (path != null) environment()["PATH"] = path
        }.start()
        val out = proc.inputStream.bufferedReader().readText()
        proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(20, TimeUnit.SECONDS))
        return proc.exitValue() to out
    }

    private companion object {
        const val BUSYBOX = "/usr/bin/busybox"

        val MARKERS = listOf("now", "adblock", "boot", "uci", "tcpdump", "status", "allow", "others", "agh")
            .map { "${Commands.SECTION} $it" }.toSet()

        /** A hand-edited allowlist: spaces, capitals, a CRLF line, a comment, and lines adblock skips. */
        val ALLOWLIST_FILE = listOf(
            "  Ads.Example.COM  \r",
            "# allowed for the smart TV",
            "good.example.org",
            "bad_name.example",
            "x.example.net",
            "x.example.net",
            "",
        ).joinToString("\n")

        /** AdGuard Home's config as v1.0.0 writes it (the package on openwrt-25.12). */
        val AGH_NEW = """
            http:
              doh:
                routes:
                  - GET /dns-query
                insecure_enabled: false
              pprof:
                port: 6060
                enabled: false
              address: 0.0.0.0:3000
              session_ttl: 720h
            users:
              - name: admin
                password: ${'$'}2y${'$'}10${'$'}abcdefghijklmnopqrstuuJ0Q7G9w0d8W3o2W4n4F6dZ7Q1y2a3b
            auth_attempts: 5
            dns:
              bind_hosts:
                - 0.0.0.0
              port: 53
        """.trimIndent() + "\n"

        /** An old config: the web page's host and port at the top level, and the DNS's own bind_host under dns. */
        val AGH_OLD = """
            bind_host: 192.168.1.1
            bind_port: 8080
            users:
            - name: admin
              password: ${'$'}2a${'$'}10${'$'}abcdefghijklmnopqrstuuJ0Q7G9w0d8W3o2W4n4F6dZ7Q1y2a3b
            dns:
              bind_host: 0.0.0.0
              port: 53
        """.trimIndent() + "\n"
    }
}
