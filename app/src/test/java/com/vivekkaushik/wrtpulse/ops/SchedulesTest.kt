package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.util.Locale

/**
 * What `nft list table inet fw4` printed (nftables 1.1.6) for the rules fw4 renders from these
 * windows, loaded and listed in a scratch network namespace in UTC and again in Asia/Kolkata —
 * the same text both times. Note the hours without their `:00` seconds and the day sets in nft's
 * own order (`{ "Sunday", "Saturday" }`).
 */
private val LIVE = """
    table inet fw4 {
    	chain forward {
    		type filter hook forward priority filter; policy drop;
    		ct state vmap { invalid : drop, established : accept, related : accept }
    		ether saddr aa:5c:1e:88:04:2b meta hour "21:00"-"23:59:59" meta day { "Sunday", "Monday", "Tuesday", "Wednesday", "Thursday" } counter packets 0 bytes 0 jump reject_to_wan comment "!fw4: wrtpulse-sched-aa:5c:1e:88:04:2b-1a School nights"
    		ether saddr aa:5c:1e:88:04:2b meta hour "00:00"-"07:00" meta day { "Monday", "Tuesday", "Wednesday", "Thursday", "Friday" } counter packets 0 bytes 0 jump reject_to_wan comment "!fw4: wrtpulse-sched-aa:5c:1e:88:04:2b-1b School nights"
    		ether saddr aa:5c:1e:88:04:2b meta hour "23:00"-"23:59:59" meta day { "Friday", "Saturday" } counter packets 0 bytes 0 jump reject_to_wan comment "!fw4: wrtpulse-sched-aa:5c:1e:88:04:2b-2a Weekend"
    		ether saddr aa:5c:1e:88:04:2b meta hour "00:00"-"08:00" meta day { "Sunday", "Saturday" } counter packets 0 bytes 0 jump reject_to_wan comment "!fw4: wrtpulse-sched-aa:5c:1e:88:04:2b-2b Weekend"
    		ether saddr 98:b6:e9:3f:12:d0 meta hour "13:30"-"15:45:30" meta day "Wednesday" counter packets 0 bytes 0 jump reject_to_wan comment "!fw4: wrtpulse-sched-98:b6:e9:3f:12:d0-1a Homework"
    	}
    }
""".trimIndent()

class SchedulesTest {

    private val mac = "aa:5c:1e:88:04:2b"
    private val weekdays = setOf("Mon", "Tue", "Wed", "Thu", "Fri")
    private val schoolNights = SchedWindow(1, "School nights", setOf("Sun", "Mon", "Tue", "Wed", "Thu"), "21:00", "07:00")
    private val weekend = SchedWindow(2, "Weekend", setOf("Fri", "Sat"), "23:00", "08:00")

    private fun at(s: String) = LocalDateTime.parse(s)

    // ---- windows into rules ----

    @Test
    fun `Mon to Fri 21 to 07 is five evenings and the five mornings after, Tue to Sat`() {
        val rules = Schedules.rules(mac, SchedWindow(1, "Bedtime", weekdays, "21:00", "07:00"))
        assertEquals(
            listOf(
                SchedRule("wrtpulse_sched_aa5c1e88042b_1a", 'a', listOf("Mon", "Tue", "Wed", "Thu", "Fri"), "21:00", "23:59:59"),
                SchedRule("wrtpulse_sched_aa5c1e88042b_1b", 'b', listOf("Tue", "Wed", "Thu", "Fri", "Sat"), "00:00", "07:00"),
            ),
            rules,
        )
    }

    @Test
    fun `the design's school nights are Sun to Thu evenings and Mon to Fri mornings, in that order`() {
        val rules = Schedules.rules(mac, schoolNights)
        assertEquals(listOf("Sun", "Mon", "Tue", "Wed", "Thu"), rules[0].days)
        assertEquals(listOf("Mon", "Tue", "Wed", "Thu", "Fri"), rules[1].days)
        assertEquals(
            listOf(
                "weekdays 'Sun Mon Tue Wed Thu'", "  start_time '21:00' stop_time '23:59:59'",
                "weekdays 'Mon Tue Wed Thu Fri'", "  start_time '00:00' stop_time '07:00'",
            ),
            Schedules.explain(mac, schoolNights),
        )
    }

    @Test
    fun `Sunday night's morning is Monday, and a Sat Sun window's mornings are Sun and Mon`() {
        val sunday = Schedules.rules(mac, SchedWindow(1, "", setOf("Sun"), "22:00", "06:00"))
        assertEquals(listOf("Sun"), sunday[0].days)
        assertEquals(listOf("Mon"), sunday[1].days)
        val weekendNights = Schedules.rules(mac, SchedWindow(1, "", setOf("Sat", "Sun"), "23:00", "09:00"))
        assertEquals(listOf("Sat", "Sun"), weekendNights[0].days)
        assertEquals(listOf("Sun", "Mon"), weekendNights[1].days)
        assertEquals(setOf("Mon"), Schedules.shift(setOf("Sun"), 1))
        assertEquals(setOf("Sun"), Schedules.shift(setOf("Mon"), -1))
    }

    @Test
    fun `a window that ends exactly at midnight is one rule to the day's last second`() {
        val rules = Schedules.rules(mac, SchedWindow(1, "", weekdays, "21:00", "00:00"))
        assertEquals(listOf(SchedRule("wrtpulse_sched_aa5c1e88042b_1a", 'a', weekdays.toList(), "21:00", "23:59:59")), rules)
        assertFalse(Schedules.pastMidnight(SchedWindow(1, "", weekdays, "21:00", "00:00")))
    }

    @Test
    fun `a window from midnight and one within a day are one rule on their own days`() {
        assertEquals(
            listOf(SchedRule("wrtpulse_sched_aa5c1e88042b_1a", 'a', listOf("Sat"), "00:00", "07:00")),
            Schedules.rules(mac, SchedWindow(1, "", setOf("Sat"), "00:00", "07:00")),
        )
        assertEquals(
            listOf(SchedRule("wrtpulse_sched_aa5c1e88042b_3a", 'a', listOf("Wed"), "13:30", "15:45")),
            Schedules.rules(mac, SchedWindow(3, "", setOf("Wed"), "13:30", "15:45")),
        )
    }

    @Test
    fun `every rule sets both ends, since a one-sided hour is wrong in any zone but UTC`() {
        // nft turns a local hour into UTC as it loads; only a range keeps its meaning across
        // UTC midnight (it is loaded as its inverse). `>= 21:00` in +05:30 became `>= 15:30` UTC.
        listOf(
            schoolNights, weekend,
            SchedWindow(3, "", weekdays, "21:00", "00:00"),
            SchedWindow(4, "", setOf("Sat"), "00:00", "07:00"),
            SchedWindow(5, "", setOf("Wed"), "13:30", "15:45"),
        ).forEach { w ->
            Schedules.rules(mac, w).forEach { r ->
                val options = Schedules.options(mac, w, r).toMap()
                assertTrue(r.toString(), options.getValue("start_time").isNotEmpty())
                assertTrue(r.toString(), options.getValue("stop_time").isNotEmpty())
                assertTrue(r.toString(), Schedules.seconds(r.start)!! < Schedules.seconds(r.stop)!!)
            }
        }
    }

    @Test
    fun `a rule is a pause's shape, named so the app finds it and the live ruleset shows it`() {
        val r = Schedules.rules(mac, schoolNights)[1]
        assertEquals(
            listOf(
                "name" to "wrtpulse-sched-aa:5c:1e:88:04:2b-1b School nights",
                "src" to "*",
                "dest" to "wan",
                "src_mac" to "aa:5c:1e:88:04:2b",
                "proto" to "all",
                "target" to "REJECT",
                "weekdays" to "Mon Tue Wed Thu Fri",
                "start_time" to "00:00",
                "stop_time" to "07:00",
                "enabled" to "1",
            ),
            Schedules.options(mac, schoolNights, r),
        )
        // Off keeps the rule, switched off.
        assertEquals("0", Schedules.options(mac, schoolNights.copy(enabled = false), r).toMap()["enabled"])
    }

    @Test
    fun `section names hold only what uci allows, grouped by device and window, apart from pauses`() {
        val sections = listOf(schoolNights, weekend, schoolNights.copy(n = 123)).flatMap { Schedules.rules("AA:5C:1E:88:04:2B", it) }.map { it.section }
        assertEquals(
            listOf(
                "wrtpulse_sched_aa5c1e88042b_1a", "wrtpulse_sched_aa5c1e88042b_1b",
                "wrtpulse_sched_aa5c1e88042b_2a", "wrtpulse_sched_aa5c1e88042b_2b",
                "wrtpulse_sched_aa5c1e88042b_123a", "wrtpulse_sched_aa5c1e88042b_123b",
            ),
            sections,
        )
        sections.forEach { assertTrue(it, Regex("^[A-Za-z0-9_]+$").matches(it)) }
        assertEquals(Triple(mac, 123, 'b'), Schedules.parseSection("wrtpulse_sched_aa5c1e88042b_123b"))
        // Neither a pause nor anything else is ever read as a schedule.
        assertNull(Schedules.parseSection(Commands.pauseSection(mac)))
        assertNull(Schedules.parseSection("wrtpulse_sched_aa5c1e88042b_1c"))
        assertNull(Schedules.parseSection("wrtpulse_sched_aa5c1e88042b_1"))
        assertFalse(Commands.pauseSection(mac).startsWith(Schedules.PREFIX))
    }

    @Test
    fun `the name fits the nft comment, and a label keeps to plain characters`() {
        val longest = "x".repeat(Schedules.LABEL_MAX)
        val name = Schedules.ruleName("aa:5c:1e:88:04:2b", 999, 'b', longest)
        assertTrue(("!fw4: $name").toByteArray().size <= 128)
        assertEquals("School nights", Schedules.cleanLabel("  School   nights "))
        assertEquals("Kids x", Schedules.cleanLabel("Kids' \"x\"\n\\"))
        assertEquals("Weekend (late)", Schedules.cleanLabel("Weekend (late)"))
        assertEquals(Schedules.LABEL_MAX, Schedules.cleanLabel("a".repeat(80)).length)
        assertEquals("wrtpulse-sched-aa:5c:1e:88:04:2b-1a", Schedules.ruleName(mac, 1, 'a', ""))
    }

    // ---- validation ----

    @Test
    fun `from equal to to, no day, or a time that is not one is refused`() {
        assertNull(problemEn(schoolNights))
        assertEquals("From and to are the same time.", problemEn(schoolNights.copy(to = "21:00")))
        assertEquals("Pick at least one day.", problemEn(schoolNights.copy(days = emptySet())))
        assertNotNull(problemEn(schoolNights.copy(from = "24:00")))
        assertNotNull(problemEn(schoolNights.copy(to = "7")))
        assertNotNull(problemEn(schoolNights.copy(label = "a\"b")))
        assertTrue(Schedules.rules(mac, schoolNights.copy(to = "21:00")).isEmpty())
        assertTrue(Schedules.rules(mac, schoolNights.copy(days = emptySet())).isEmpty())
    }

    @Test
    fun `a typed time takes a colon, a dot, or none`() {
        assertEquals("21:00", Schedules.typedTime("21:00"))
        assertEquals("07:05", Schedules.typedTime("7.05"))
        assertEquals("21:00", Schedules.typedTime("2100"))
        assertEquals("09:30", Schedules.typedTime("930"))
        assertEquals("07:00", Schedules.typedTime("7"))
        assertNull(Schedules.typedTime("24:00"))
        assertNull(Schedules.typedTime("2160"))
        assertNull(Schedules.typedTime("21:0"))
        assertNull(Schedules.typedTime(""))
    }

    @Test
    fun `overlapping windows are allowed and said, touching ones are not overlaps`() {
        val late = SchedWindow(3, "Late", setOf("Thu"), "23:00", "01:00")
        val o = Schedules.overlaps(listOf(schoolNights, weekend, late))
        assertEquals(mapOf(1 to listOf(3), 3 to listOf(1)), o)
        // Back to back: one ends at 07:00, the next starts then.
        val morning = SchedWindow(4, "Morning", setOf("Mon"), "07:00", "08:00")
        assertTrue(Schedules.overlaps(listOf(schoolNights, morning)).isEmpty())
        // Across Sunday night into Monday morning.
        val sunday = SchedWindow(5, "Sun", setOf("Sun"), "23:00", "02:00")
        val monday = SchedWindow(6, "Mon", setOf("Mon"), "01:00", "03:00")
        assertEquals(mapOf(5 to listOf(6), 6 to listOf(5)), Schedules.overlaps(listOf(sunday, monday)))
        // A window that is off overlaps nothing.
        assertTrue(Schedules.overlaps(listOf(schoolNights, late.copy(enabled = false))).isEmpty())
    }

    // ---- days ----

    @Test
    fun `days read in week order from after the longest gap, as the design writes them`() {
        assertEquals(listOf("Sun", "Mon", "Tue", "Wed", "Thu"), Schedules.order(setOf("Thu", "Sun", "Tue", "Mon", "Wed")))
        assertEquals(listOf("Sat", "Sun"), Schedules.order(setOf("Sun", "Sat")))
        assertEquals(listOf("Mon", "Wed", "Fri"), Schedules.order(setOf("Fri", "Mon", "Wed")))
        assertEquals(Schedules.DAYS, Schedules.order(Schedules.DAYS.toSet()))
        assertEquals("Su–Th", Schedules.daysLabel(schoolNights.days).en())
        assertEquals("Mo–Fr", Schedules.daysLabel(weekdays).en())
        assertEquals("Fr Sa", Schedules.daysLabel(weekend.days).en())
        assertEquals("Mo We Fr", Schedules.daysLabel(setOf("Mon", "Wed", "Fri")).en())
        assertEquals("every day", Schedules.daysLabel(Schedules.DAYS.toSet()).en())
        assertEquals("Su–Th 21:00–07:00", Schedules.summary(schoolNights).en())
        assertEquals("Mon", Schedules.day("monday"))
        assertEquals("Thu", Schedules.day("Th"))
        // As fw4's parse_enum: the first day the prefix fits.
        assertEquals("Tue", Schedules.day("T"))
        assertNull(Schedules.day("x"))
        assertNull(Schedules.day(""))
    }

    // ---- uci back into windows ----

    @Test
    fun `uci reads back into the windows it was written from`() {
        val windows = listOf(
            schoolNights,
            weekend.copy(enabled = false),
            SchedWindow(3, "Late", weekdays, "21:00", "00:00"),
            SchedWindow(4, "", setOf("Wed"), "13:30", "15:45"),
        )
        val show = uciShowOf(mac, windows)
        val read = Parsers.schedules(Parsers.uciShow(show)).getValue(mac)
        assertEquals(windows, read.windows)
        assertEquals(6, read.rules.size)
        assertEquals(listOf(false, false), read.rules.filter { it.n == 2 }.map { it.enabled })
    }

    @Test
    fun `a list of weekdays, a rule renamed elsewhere, and no weekdays at all are read as fw4 reads them`() {
        val show = """
            firewall.wrtpulse_sched_aa5c1e88042b_1a=rule
            firewall.wrtpulse_sched_aa5c1e88042b_1a.name='Homework'
            firewall.wrtpulse_sched_aa5c1e88042b_1a.src_mac='AA:5C:1E:88:04:2B'
            firewall.wrtpulse_sched_aa5c1e88042b_1a.weekdays='Monday' 'tue'
            firewall.wrtpulse_sched_aa5c1e88042b_1a.start_time='16:00:00'
            firewall.wrtpulse_sched_aa5c1e88042b_1a.stop_time='18:30'
            firewall.wrtpulse_sched_aa5c1e88042b_2a=rule
            firewall.wrtpulse_sched_aa5c1e88042b_2a.start_time='12:00'
            firewall.wrtpulse_sched_aa5c1e88042b_2a.stop_time='13:00'
            firewall.wrtpulse_sched_aa5c1e88042b_2a.enabled='no'
        """.trimIndent()
        val w = Parsers.schedules(Parsers.uciShow(show)).getValue(mac).windows
        assertEquals(SchedWindow(1, "Homework", setOf("Mon", "Tue"), "16:00", "18:30"), w[0])
        assertEquals(SchedWindow(2, "", Schedules.DAYS.toSet(), "12:00", "13:00", enabled = false), w[1])
    }

    @Test
    fun `a morning left without its evening still reads, and a rule for another mac is not this one's`() {
        val show = """
            firewall.wrtpulse_sched_aa5c1e88042b_1b=rule
            firewall.wrtpulse_sched_aa5c1e88042b_1b.name='wrtpulse-sched-aa:5c:1e:88:04:2b-1b School nights'
            firewall.wrtpulse_sched_aa5c1e88042b_1b.src_mac='aa:5c:1e:88:04:2b'
            firewall.wrtpulse_sched_aa5c1e88042b_1b.weekdays='Mon Tue Wed Thu Fri'
            firewall.wrtpulse_sched_aa5c1e88042b_1b.start_time='00:00'
            firewall.wrtpulse_sched_aa5c1e88042b_1b.stop_time='07:00'
            firewall.wrtpulse_sched_aa5c1e88042b_2a=rule
            firewall.wrtpulse_sched_aa5c1e88042b_2a.src_mac='98:b6:e9:3f:12:d0'
            firewall.wrtpulse_sched_aa5c1e88042b_2a.start_time='12:00'
            firewall.wrtpulse_sched_aa5c1e88042b_2a.stop_time='13:00'
            firewall.wrtpulse_pause_aa5c1e88042b=rule
            firewall.wrtpulse_pause_aa5c1e88042b.src_mac='aa:5c:1e:88:04:2b'
            firewall.wrtpulse_pause_aa5c1e88042b.stop_date='2026-12-02T21:40:00'
        """.trimIndent()
        val s = Parsers.schedules(Parsers.uciShow(show))
        assertEquals(setOf(mac), s.keys)
        assertEquals(listOf(SchedWindow(1, "School nights", weekdays, "00:00", "07:00")), s.getValue(mac).windows)
        assertEquals(listOf("wrtpulse_sched_aa5c1e88042b_1b"), s.getValue(mac).rules.map { it.section })
    }

    @Test
    fun `times keep ASCII digits in any phone language, so uci reads back into the same windows`() {
        val phone = Locale.getDefault()
        try {
            // Persian: a format without a locale writes 21:05 as ۲۱:۰۵ here.
            Locale.setDefault(Locale.forLanguageTag("fa-IR"))
            val windows = listOf(schoolNights, weekend, SchedWindow(3, "Late", weekdays, "21:05", "00:00"))
            assertEquals(windows, Parsers.schedules(Parsers.uciShow(uciShowOf(mac, windows))).getValue(mac).windows)
            assertEquals("07:05", Schedules.hhmm("7:05"))
            assertEquals("21:00", Schedules.typedTime("2100"))
            assertEquals("21:05", Schedules.hm("21:05:00"))
            // The read-back's sentence gives nft's hours as nft prints them.
            val read = Parsers.schedules(Parsers.uciShow(uciShowOf(mac, listOf(schoolNights))))
            val shifted = LIVE.replace("\"21:00\"-\"23:59:59\"", "\"15:30\"-\"18:29:59\"")
            assertEquals(
                "$mac · School nights: fw4 loaded it for 15:30–18:29:59, not 21:00–23:59:59.",
                verifyEn(mapOf(mac to listOf(schoolNights)), read, Parsers.liveSchedules(shifted)).first(),
            )
        } finally {
            Locale.setDefault(phone)
        }
    }

    @Test
    fun `negated weekdays read as the days they leave, in uci and in the live ruleset`() {
        val show = """
            firewall.wrtpulse_sched_aa5c1e88042b_1a=rule
            firewall.wrtpulse_sched_aa5c1e88042b_1a.src_mac='aa:5c:1e:88:04:2b'
            firewall.wrtpulse_sched_aa5c1e88042b_1a.weekdays='! Sat Sun'
            firewall.wrtpulse_sched_aa5c1e88042b_1a.start_time='16:00'
            firewall.wrtpulse_sched_aa5c1e88042b_1a.stop_time='18:00'
            firewall.wrtpulse_sched_aa5c1e88042b_2a=rule
            firewall.wrtpulse_sched_aa5c1e88042b_2a.src_mac='aa:5c:1e:88:04:2b'
            firewall.wrtpulse_sched_aa5c1e88042b_2a.weekdays='!Mon'
            firewall.wrtpulse_sched_aa5c1e88042b_2a.start_time='12:00'
            firewall.wrtpulse_sched_aa5c1e88042b_2a.stop_time='13:00'
        """.trimIndent()
        val w = Parsers.schedules(Parsers.uciShow(show)).getValue(mac).windows
        assertEquals(weekdays, w[0].days)
        assertEquals(setOf("Tue", "Wed", "Thu", "Fri", "Sat", "Sun"), w[1].days)
        // As nft 1.1.6 lists those two rules.
        val live = Parsers.liveSchedules(
            """
            ether saddr aa:5c:1e:88:04:2b meta hour "16:00"-"18:00" meta day != { "Sunday", "Saturday" } counter packets 0 bytes 0 comment "!fw4: wrtpulse-sched-aa:5c:1e:88:04:2b-1a"
            ether saddr aa:5c:1e:88:04:2b meta hour "12:00"-"13:00" meta day != "Monday" counter packets 0 bytes 0 comment "!fw4: wrtpulse-sched-aa:5c:1e:88:04:2b-2a"
            """.trimIndent()
        )
        assertEquals(weekdays, live.getValue("wrtpulse-sched-$mac-1a").days)
        assertEquals(setOf("Tue", "Wed", "Thu", "Fri", "Sat", "Sun"), live.getValue("wrtpulse-sched-$mac-2a").days)
    }

    @Test
    fun `times fw4 takes with an hour alone or one-digit minutes read as fw4 reads them`() {
        assertEquals(21 * 3600, Schedules.seconds("21"))
        assertEquals(7 * 3600 + 5 * 60, Schedules.seconds("7:5"))
        assertEquals(7 * 3600 + 5 * 60 + 9, Schedules.seconds("07:5:9"))
        listOf("24", "123", "7:", "7:60", ":30", "").forEach { assertNull(it, Schedules.seconds(it)) }
        val show = """
            firewall.wrtpulse_sched_aa5c1e88042b_1a=rule
            firewall.wrtpulse_sched_aa5c1e88042b_1a.src_mac='aa:5c:1e:88:04:2b'
            firewall.wrtpulse_sched_aa5c1e88042b_1a.weekdays='Mon Tue Wed Thu Fri'
            firewall.wrtpulse_sched_aa5c1e88042b_1a.start_time='21'
            firewall.wrtpulse_sched_aa5c1e88042b_1a.stop_time='7:5'
        """.trimIndent()
        val s = Parsers.schedules(Parsers.uciShow(show)).getValue(mac)
        assertEquals(SchedWindow(1, "", weekdays, "21:00", "07:05"), s.windows.single())
        // The router blocks from 21:00, so the list shows the device in its bedtime.
        val monday = Schedules.state(s.windows, s.rules, at("2026-12-07T21:30:00"))
        assertTrue(monday.active)
        assertEquals(at("2026-12-08T07:05:00"), monday.until)
    }

    @Test
    fun `fw4 sees every schedule rule as matching on time, so a zone change reloads the firewall`() {
        val show = uciShowOf(mac, listOf(schoolNights, weekend))
        val timed = FirewallTime.timedRules(show)
        assertEquals(4, timed.size)
        assertTrue(FirewallTime.hasTimeMatches(show))
        assertTrue(timed.none { it.pause })
    }

    // ---- the router's clock ----

    private fun stateAt(now: String, vararg windows: SchedWindow): ScheduleState =
        Schedules.state(windows.toList(), Schedules.routerRules(mac, windows.toList()), at(now))

    @Test
    fun `in a Mon to Fri window the device is out until 07 00, the Saturday morning included`() {
        val w = SchedWindow(1, "Bedtime", weekdays, "21:00", "07:00")
        // 2026-12-07 is a Monday.
        assertEquals(at("2026-12-08T07:00"), stateAt("2026-12-07T22:30", w).until)
        assertEquals(at("2026-12-08T07:00"), stateAt("2026-12-08T03:00", w).until)
        // Friday night runs into Saturday morning.
        assertEquals(at("2026-12-12T07:00"), stateAt("2026-12-12T06:59", w).until)
        // Saturday night is not in it, nor Sunday night into Monday.
        assertFalse(stateAt("2026-12-12T22:00", w).active)
        assertFalse(stateAt("2026-12-14T03:00", w).active)
        // Monday before 21:00: the next start is tonight.
        val s = stateAt("2026-12-07T20:41", w)
        assertFalse(s.active)
        assertEquals(at("2026-12-07T21:00"), s.next)
        assertEquals("sleeps 21:00", Schedules.sleepsLabel(s)?.en())
        assertEquals("in 19 min", Schedules.startsIn(s.next!!, s.now!!).en())
        assertEquals("NEXT 21:00", Schedules.tag(s)?.en()?.uppercase())
        // Saturday morning after seven: nothing until Monday night.
        val sat = stateAt("2026-12-12T08:00", w)
        assertEquals(at("2026-12-14T21:00"), sat.next)
        assertNull(Schedules.sleepsLabel(sat))
        assertEquals("NEXT MON 21:00", Schedules.tag(sat)?.en()?.uppercase())
    }

    @Test
    fun `Sunday night runs into Monday morning`() {
        val w = SchedWindow(1, "", setOf("Sun"), "22:00", "06:00")
        // 2026-12-06 is a Sunday.
        assertEquals(at("2026-12-07T06:00"), stateAt("2026-12-06T23:00", w).until)
        assertEquals(at("2026-12-07T06:00"), stateAt("2026-12-07T05:00", w).until)
        assertFalse(stateAt("2026-12-07T06:00", w).active)
    }

    @Test
    fun `windows that touch are one run, and the end is the run's`() {
        val evening = SchedWindow(1, "Evening", setOf("Fri"), "21:00", "00:00")
        val morning = SchedWindow(2, "Morning", setOf("Sat"), "00:00", "07:00")
        val s = stateAt("2026-12-11T22:00", evening, morning)
        assertEquals(at("2026-12-12T07:00"), s.until)
        assertEquals("until 07:00", Schedules.untilLabel(s.until!!, s.now!!).en())
        assertEquals("UNTIL 07:00", Schedules.tag(s)?.en()?.uppercase())
        assertEquals(evening, s.focus)
        // The next start is after the run, a week on.
        assertEquals(at("2026-12-18T21:00"), s.next)
    }

    @Test
    fun `a window that is off holds nothing, and with no clock nothing is in effect`() {
        val w = SchedWindow(1, "", weekdays, "21:00", "07:00", enabled = false)
        val s = stateAt("2026-12-07T22:30", w)
        assertFalse(s.active)
        assertNull(s.next)
        assertNull(Schedules.tag(s)?.en()?.uppercase())
        val blind = Schedules.state(listOf(schoolNights), Schedules.routerRules(mac, listOf(schoolNights)), null)
        assertFalse(blind.active)
        assertEquals(schoolNights, blind.focus)
    }

    @Test
    fun `a single rule written elsewhere from 21 to 07 holds both ends of the same day, as nft loads it`() {
        // fw4 renders it as one range; nft loads a range past midnight as its inverse.
        val r = RouterSchedRule("x", 1, 'a', setOf("Mon"), "21:00", "07:00", true)
        val w = SchedWindow(1, "", setOf("Mon"), "21:00", "07:00")
        assertEquals(at("2026-12-07T07:00"), Schedules.state(listOf(w), listOf(r), at("2026-12-07T03:00")).until)
        assertEquals(at("2026-12-08T00:00"), Schedules.state(listOf(w), listOf(r), at("2026-12-07T22:00")).until)
        assertFalse(Schedules.state(listOf(w), listOf(r), at("2026-12-08T03:00")).active)
    }

    @Test
    fun `a run a day or more away names its day`() {
        assertEquals("until Mon 07:00", Schedules.untilLabel(at("2026-12-14T07:00"), at("2026-12-12T22:00")).en())
        assertEquals("in 2 h 5 min", Schedules.startsIn(at("2026-12-07T21:00"), at("2026-12-07T18:55")).en())
        assertEquals("in 3 h", Schedules.startsIn(at("2026-12-07T21:00"), at("2026-12-07T18:00")).en())
        assertEquals("Fri 21:00", Schedules.startsIn(at("2026-12-11T21:00"), at("2026-12-07T18:00")).en())
    }

    // ---- the live ruleset ----

    @Test
    fun `nft's listing is read for each rule's token, mac, hours and days`() {
        val live = Parsers.liveSchedules(LIVE)
        assertEquals(5, live.size)
        val a = live.getValue("wrtpulse-sched-aa:5c:1e:88:04:2b-1a")
        assertEquals(LiveSchedRule("wrtpulse-sched-aa:5c:1e:88:04:2b-1a", mac, mac, 21 * 3600, 86399, setOf("Sun", "Mon", "Tue", "Wed", "Thu")), a)
        assertEquals(setOf("Sat", "Sun"), live.getValue("wrtpulse-sched-aa:5c:1e:88:04:2b-2b").days)
        val homework = live.getValue("wrtpulse-sched-98:b6:e9:3f:12:d0-1a")
        assertEquals(setOf("Wed"), homework.days)
        assertEquals(15 * 3600 + 45 * 60 + 30, homework.toSec)
        // Pauses and everything else are not schedule rules.
        assertTrue(Parsers.liveSchedules("ether saddr aa:5c:1e:88:04:2b meta time <= \"2026-12-02 21:40:00\" comment \"!fw4: wrtpulse-pause-aa:5c:1e:88:04:2b\"").isEmpty())
    }

    @Test
    fun `the read-back passes when uci and the live ruleset hold every window as staged`() {
        val windows = listOf(schoolNights, weekend)
        val read = Parsers.schedules(Parsers.uciShow(uciShowOf(mac, windows)))
        assertEquals(emptyList<String>(), verifyEn(mapOf(mac to windows), read, Parsers.liveSchedules(LIVE)))
    }

    @Test
    fun `a rule fw4 did not load, or loaded without its hours or days, fails the read-back`() {
        val windows = listOf(schoolNights, weekend)
        val read = Parsers.schedules(Parsers.uciShow(uciShowOf(mac, windows)))
        fun problems(live: String) = verifyEn(mapOf(mac to windows), read, Parsers.liveSchedules(live), { "kids-tablet" })
        val dropped = problems(LIVE.lines().filterNot { it.contains("-1b ") }.joinToString("\n"))
        assertEquals(listOf("kids-tablet · School nights (the morning after): fw4 loaded no rule for it (wrtpulse-sched-aa:5c:1e:88:04:2b-1b)."), dropped)
        val noDay = problems(LIVE.replace("meta day { \"Friday\", \"Saturday\" } ", ""))
        assertEquals(listOf("kids-tablet · Weekend: fw4 loaded it without its hours or days, so it would block at all hours."), noDay)
        val noHour = problems(LIVE.replace("meta hour \"00:00\"-\"08:00\" ", ""))
        assertEquals(1, noHour.size)
        assertTrue(noHour.single().contains("block at all hours"))
        val shifted = problems(LIVE.replace("\"21:00\"-\"23:59:59\"", "\"15:30\"-\"18:29:59\""))
        assertEquals(listOf("kids-tablet · School nights: fw4 loaded it for 15:30–18:29:59, not 21:00–23:59:59."), shifted)
        val wrongDays = problems(LIVE.replace("{ \"Friday\", \"Saturday\" }", "{ \"Friday\" }"))
        assertEquals(listOf("kids-tablet · Weekend: fw4 loaded it on Fri, not Fri Sat."), wrongDays)
        val noMac = problems(LIVE.replace("ether saddr aa:5c:1e:88:04:2b meta hour \"23:00\"", "meta hour \"23:00\""))
        assertEquals(listOf("kids-tablet · Weekend: fw4 loaded it without the device's MAC."), noMac)
    }

    @Test
    fun `a window that is off, or gone, must not be loaded, and uci must hold what was staged`() {
        val off = listOf(schoolNights, weekend.copy(enabled = false))
        val readOff = Parsers.schedules(Parsers.uciShow(uciShowOf(mac, off)))
        val stillLoaded = verifyEn(mapOf(mac to off), readOff, Parsers.liveSchedules(LIVE))
        assertEquals(
            listOf(
                "$mac · Weekend is off, but fw4 still has its rule loaded.",
                "$mac · Weekend (the morning after) is off, but fw4 still has its rule loaded.",
            ),
            stillLoaded,
        )
        // Weekend deleted, but its rules are still in the ruleset (no reload), and uci still has it.
        val gone = listOf(schoolNights)
        val readBoth = Parsers.schedules(Parsers.uciShow(uciShowOf(mac, listOf(schoolNights, weekend))))
        val problems = verifyEn(
            mapOf(mac to gone), readBoth, Parsers.liveSchedules(LIVE),
            before = mapOf(mac to listOf(schoolNights, weekend)),
        )
        assertEquals(
            listOf(
                "$mac · Weekend: uci still holds it.",
                "$mac: fw4 still has wrtpulse-sched-aa:5c:1e:88:04:2b-2a loaded.",
                "$mac: fw4 still has wrtpulse-sched-aa:5c:1e:88:04:2b-2b loaded.",
            ),
            problems,
        )
        // uci holding another time than staged.
        val staged = listOf(schoolNights.copy(to = "06:30"), weekend)
        val held = verifyEn(mapOf(mac to staged), readBoth, Parsers.liveSchedules(LIVE))
        assertTrue(held.first(), held.first().contains("uci holds Su–Th 21:00–07:00, not Su–Th 21:00–06:30"))
    }

    @Test
    fun `the read-back holds only the windows the batch changes`() {
        // School nights lost its morning rule elsewhere; the batch adds Weekend and leaves it alone.
        val read = Parsers.schedules(Parsers.uciShow(uciShowOf(mac, listOf(schoolNights, weekend))))
        val live = Parsers.liveSchedules(LIVE.lines().filterNot { it.contains("-1b ") }.joinToString("\n"))
        val staged = mapOf(mac to listOf(schoolNights, weekend))
        assertEquals(emptyList<String>(), verifyEn(staged, read, live, before = mapOf(mac to listOf(schoolNights))))
        // Had the batch written School nights, its missing morning is a failure.
        assertEquals(
            listOf("$mac · School nights (the morning after): fw4 loaded no rule for it (wrtpulse-sched-$mac-1b)."),
            verifyEn(staged, read, live, before = mapOf(mac to listOf(schoolNights.copy(from = "20:30"), weekend))),
        )
        // A morning left without its evening reads as a window of its own, loaded as `-1b`: left
        // alone by the batch, neither the `-1a` it would be written as nor its `-1b` is reported.
        val morningOnly = uciShowOf(mac, listOf(schoolNights, weekend)).lines().filterNot { it.contains("_1a") }.joinToString("\n")
        val readMorning = Parsers.schedules(Parsers.uciShow(morningOnly))
        val morning = readMorning.getValue(mac).windows.first()
        assertEquals(SchedWindow(1, "School nights", weekdays, "00:00", "07:00"), morning)
        val liveMorning = Parsers.liveSchedules(LIVE.lines().filterNot { it.contains("-1a ") }.joinToString("\n"))
        assertEquals(
            emptyList<String>(),
            verifyEn(mapOf(mac to listOf(morning, weekend)), readMorning, liveMorning, before = mapOf(mac to listOf(morning))),
        )
    }

    @Test
    fun `the applied lines name what is loaded, what is off, and a dropped device`() {
        val held = Parsers.schedules(Parsers.uciShow(uciShowOf(mac, listOf(schoolNights, weekend.copy(enabled = false)))))
        val lines = appliedLinesEn(held, listOf(mac)) { "kids-tablet" }
        assertEquals(
            listOf(
                "Applied, and read back: fw4 has loaded 2 rules for kids-tablet (School nights).",
                "Off, kept in uci, not loaded: Weekend.",
                "kids-tablet is in a window now, so its open connections were dropped.",
            ),
            lines,
        )
        assertEquals(
            listOf("Applied. kids-tablet has no windows now, and fw4 holds none of its rules."),
            appliedLinesEn(mapOf(mac to null), emptyList()) { "kids-tablet" },
        )
        // Its evening switched off in Firewall › Rules: School nights still loads, by its morning.
        val half = uciShowOf(mac, listOf(schoolNights)).replace("_1a.enabled='1'", "_1a.enabled='0'")
        assertEquals(
            listOf("Applied, and read back: fw4 has loaded 1 rule for kids-tablet (School nights)."),
            appliedLinesEn(Parsers.schedules(Parsers.uciShow(half)), emptyList()) { "kids-tablet" },
        )
    }

    @Test
    fun `Add puts down the design's windows first`() {
        val first = Schedules.newWindow(1, emptyList())
        assertEquals(SchedWindow(1, "School nights", setOf("Sun", "Mon", "Tue", "Wed", "Thu"), "21:00", "07:00"), first)
        assertEquals(SchedWindow(2, "Weekend", setOf("Fri", "Sat"), "23:00", "08:00"), Schedules.newWindow(2, listOf(first)))
        assertEquals("Window 3", Schedules.newWindow(3, listOf(first, weekend)).label)
    }
}

/** `uci show firewall` of [windows] as [mac]'s batch would leave it. */
internal fun uciShowOf(mac: String, windows: List<SchedWindow>): String = buildString {
    windows.forEach { w ->
        Schedules.rules(mac, w).forEach { r ->
            append("firewall.${r.section}=rule\n")
            Schedules.options(mac, w, r).forEach { (k, v) -> append("firewall.${r.section}.$k='$v'\n") }
        }
    }
}

// The English of what Schedules says, to compare word for word (#18).
private fun problemEn(w: SchedWindow): String? = Schedules.problem(w)?.en()

private fun verifyEn(
    expected: Map<String, List<SchedWindow>>,
    read: Map<String, ClientSchedule>,
    live: Map<String, LiveSchedRule>,
    name: (String) -> String = { it },
    before: Map<String, List<SchedWindow>> = emptyMap(),
): List<String> = Schedules.verify(expected, read, live, name, before).map { it.en() }

private fun appliedLinesEn(held: Map<String, ClientSchedule?>, dropped: List<String>, name: (String) -> String = { it }): List<String> =
    Schedules.appliedLines(held, dropped, name).map { it.en() }
