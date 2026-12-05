package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MD5_HASH = "\$1\$Xb2kQ9aZ\$Jm1v0aQf3pW8mH0tYcR2v."
private const val SHA512_HASH = "\$6\$rounds=5000\$saltsalt\$kq0bZcV1u0rT9QeQfQ3vO1N2aH8Wl7x0qJ"

class ShadowParseTest {

    @Test
    fun `fresh OpenWrt has an empty hash field, which is a blank password`() {
        // base-files ships root with nothing between the first two colons.
        val a = RootPassword.account("root:::0:99999:7:::", "root:x:0:0:root:/root:/bin/ash")
        assertEquals(RootPasswordStatus.BLANK, a.status)
        assertEquals("/etc/shadow", a.source)
        assertNull(a.fingerprint)
        assertNull("no change date was ever recorded", a.lastChangedDay)
    }

    @Test
    fun `an older shadow with a zero change date is blank too, and zero is no date`() {
        val a = RootPassword.account("root::0:0:99999:7:::", "")
        assertEquals(RootPasswordStatus.BLANK, a.status)
        assertNull(a.lastChangedDay)
    }

    @Test
    fun `a hash is a set password, with its change day`() {
        val a = RootPassword.account("root:$MD5_HASH:19876:0:99999:7:::", "root:x:0:0:root:/root:/bin/ash")
        assertEquals(RootPasswordStatus.SET, a.status)
        assertEquals(19876L, a.lastChangedDay)
        assertNotNull(a.fingerprint)
        assertEquals(12, a.fingerprint!!.length)
    }

    /** The hash is reduced on arrival: nothing the app keeps or prints carries it. */
    @Test
    fun `the parsed account never carries the hash`() {
        val a = RootPassword.account("root:$SHA512_HASH:19876:0:99999:7:::", "")
        assertFalse(a.toString().contains(SHA512_HASH))
        assertFalse(a.toString().contains("saltsalt"))
        assertFalse(a.fingerprint!!.contains("saltsalt"))
    }

    @Test
    fun `a rewritten hash gets a different fingerprint, the same hash the same one`() {
        val one = RootPassword.account("root:$MD5_HASH:1:0:99999:7:::", "")
        val again = RootPassword.account("root:$MD5_HASH:2:0:99999:7:::", "")
        val other = RootPassword.account("root:$SHA512_HASH:1:0:99999:7:::", "")
        assertEquals(one.fingerprint, again.fingerprint)
        assertNotEquals(one.fingerprint, other.fingerprint)
    }

    @Test
    fun `a bang or a star in front locks password logins, and is not blank`() {
        for (field in listOf("!", "*", "!$MD5_HASH", "*LK*")) {
            assertEquals(field, RootPasswordStatus.LOCKED, RootPassword.account("root:$field:19876:0:99999:7:::", "").status)
        }
    }

    @Test
    fun `only the line for root counts`() {
        val shadow = "rootkit::19000:0:99999:7:::\ndaemon:*:0:0:99999:7:::\nroot:$MD5_HASH:19876:0:99999:7:::"
        assertEquals(RootPasswordStatus.SET, RootPassword.account(shadow, "").status)
        assertEquals(RootPasswordStatus.UNKNOWN, RootPassword.account("rootkit::19000:0:99999:7:::", "").status)
    }

    @Test
    fun `with no shadow to read, passwd's second field decides`() {
        val blank = RootPassword.account(RootPassword.ABSENT, "root::0:0:root:/root:/bin/ash")
        assertEquals(RootPasswordStatus.BLANK, blank.status)
        assertEquals("/etc/passwd", blank.source)
        assertEquals(RootPasswordStatus.SET, RootPassword.account(RootPassword.ABSENT, "root:$MD5_HASH:0:0:root:/root:/bin/ash").status)
    }

    /** `x` means "the hash is in shadow" — which the app could not read. That is not blank. */
    @Test
    fun `an unreadable shadow behind an x is unknown, never blank`() {
        assertEquals(
            RootPasswordStatus.UNKNOWN,
            RootPassword.account(RootPassword.UNREADABLE, "root:x:0:0:root:/root:/bin/ash").status,
        )
        assertEquals(RootPasswordStatus.UNKNOWN, RootPassword.account("", "").status)
    }

    @Test
    fun `a CRLF file still parses`() {
        assertEquals(RootPasswordStatus.BLANK, RootPassword.account("root:::0:99999:7:::\r\n", "").status)
    }

    @Test
    fun `the whole read parses, with passwd, dropbear and keys`() {
        val out = listOf(
            "${Commands.SECTION} shadow", "root:::0:99999:7:::",
            "${Commands.SECTION} passwd", "root:x:0:0:root:/root:/bin/ash",
            "${Commands.SECTION} tool", "/usr/bin/passwd", "/bin/busybox",
            "${Commands.SECTION} dropbear",
            "dropbear.@dropbear[0]=dropbear", "dropbear.@dropbear[0].PasswordAuth='on'",
            "dropbear.@dropbear[0].RootPasswordAuth='on'",
            "${Commands.SECTION} keys", "2",
        ).joinToString("\n")
        val info = RootPassword.parse(Parsers.sections(out))
        assertEquals(RootPasswordStatus.BLANK, info.status)
        assertEquals("/usr/bin/passwd", info.passwdPath)
        assertEquals("/bin/busybox", info.passwdTarget)
        assertTrue(info.hasPasswd)
        assertTrue(info.rootPasswordLogin)
        assertEquals(2, info.keys)
    }

    @Test
    fun `no passwd on the router is said, not guessed`() {
        val out = "${Commands.SECTION} shadow\nroot:::0:99999:7:::\n${Commands.SECTION} tool\n${Commands.SECTION} keys\n"
        val info = RootPassword.parse(Parsers.sections(out))
        assertFalse(info.hasPasswd)
        assertEquals(0, info.keys)
    }

    /**
     * Root password logins need both switches: -s (PasswordAuth off) refuses every password,
     * -g (RootPasswordAuth off) refuses root's. Unset is dropbear's default, which allows.
     */
    @Test
    fun `root can log in with a password only when neither switch is off`() {
        fun login(text: String) = RootPasswordInfo(RootAccount(RootPasswordStatus.SET), auth = Parsers.dropbearAuth(text)).rootPasswordLogin
        assertTrue(login(""))
        assertTrue(login("dropbear.@dropbear[0].PasswordAuth='on'"))
        assertFalse(login("dropbear.@dropbear[0].PasswordAuth='off'"))
        assertFalse(login("dropbear.@dropbear[0].RootPasswordAuth='off'"))
        assertFalse(login("dropbear.@dropbear[0].PasswordAuth='off'\ndropbear.@dropbear[0].RootPasswordAuth='on'"))
    }
}

class RootPasswordInputTest {

    @Test
    fun `empty is refused, because blanking root is not this screen's job`() {
        assertNotNull(RootPassword.problem("", ""))
    }

    @Test
    fun `a line break would split passwd's answers, so control characters are refused`() {
        assertNotNull(RootPassword.problem("abc\ndef", "abc\ndef"))
        assertNotNull(RootPassword.problem("abc\rdef", "abc\rdef"))
        assertNotNull(RootPassword.problem("tab\there", "tab\there"))
    }

    @Test
    fun `both entries have to match`() {
        assertNotNull(RootPassword.problem("correct horse", ""))
        assertNotNull(RootPassword.problem("correct horse", "correct hors"))
        assertNotNull(RootPassword.problem("correct horse", "Correct horse"))
        assertNull(RootPassword.problem("correct horse", "correct horse"))
    }

    @Test
    fun `nothing else is second-guessed, so spaces, symbols and non-ASCII go through`() {
        assertNull(RootPassword.problem(" ü-ñ 'quoted' \$(x) ", " ü-ñ 'quoted' \$(x) "))
    }

    @Test
    fun `strength is a hint that rises with length and variety`() {
        assertEquals(0, RootPassword.strength("").level)
        assertEquals(1, RootPassword.strength("abc").level)
        assertEquals(2, RootPassword.strength("hunter2x").level)
        assertEquals(3, RootPassword.strength("Hunter2-x").level)
        assertEquals(3, RootPassword.strength("blue-kettle-orbit").level)
        assertEquals(4, RootPassword.strength("Blue-Kettle-Orbit-9").level)
        assertEquals(4, RootPassword.strength("a long phrase of lowercase").level)
    }

    @Test
    fun `the obvious ones are easy to guess at any length`() {
        for (pw in listOf("aaaaaaaaaaaaaaaaaaaa", "123456789", "abcdefghijk", "password", "Password123", "openwrt2024", "87654321")) {
            assertEquals(pw, 1, RootPassword.strength(pw).level)
        }
    }

    @Test
    fun `the hint counts characters the way the design does`() {
        assertEquals("16 characters · hard to guess", RootPassword.strength("blue-kettle-orbi").words?.en())
        assertEquals("1 character · easy to guess", RootPassword.strength("x").words?.en())
    }
}

class PasswdCommandTest {

    @Test
    fun `the command line is exactly passwd root`() {
        assertEquals("passwd root", Commands.PASSWD_ROOT)
    }

    @Test
    fun `stdin is the password, a newline, the password again, a newline`() {
        val bytes = Commands.passwdStdin("s3cret pw".toCharArray())
        assertEquals("s3cret pw\ns3cret pw\n", String(bytes, Charsets.UTF_8))
    }

    @Test
    fun `stdin is UTF-8, the same bytes a password login sends`() {
        val bytes = Commands.passwdStdin("pässwörd".toCharArray())
        assertEquals("pässwörd\npässwörd\n".toByteArray(Charsets.UTF_8).toList(), bytes.toList())
    }

    @Test
    fun `the caller's array is left as it was`() {
        val pw = "keep-me".toCharArray()
        Commands.passwdStdin(pw)
        assertEquals("keep-me", String(pw))
    }

    @Test
    fun `the preview shows passwd root and one bullet per character`() {
        val preview = Commands.passwdPreview(12)
        assertTrue(preview.startsWith("$ passwd root\n"))
        assertEquals(24, preview.count { it == '•' })
        assertEquals(2, preview.count { it == '↵' })
    }

    @Test
    fun `an empty field previews as an ellipsis, a long one stops at sixteen bullets`() {
        assertFalse(Commands.passwdPreview(0).contains('•'))
        assertEquals(32, Commands.passwdPreview(40).count { it == '•' })
    }

    /** The read the nudge and the screen run on connect must change nothing on the router. */
    @Test
    fun `the status read only reads`() {
        val read = Commands.ROOT_PASSWORD_READ
        assertFalse(read.contains("passwd root"))
        assertFalse(Regex("[^2]>\\s*/etc").containsMatchIn(read))
        assertFalse(read.contains("uci set") || read.contains("uci commit") || read.contains("sed -i"))
        for (s in listOf("shadow", "passwd", "tool", "dropbear", "keys")) {
            assertTrue(s, read.contains("echo ${Commands.SECTION} $s"))
        }
    }
}

class RootNudgeLedgerTest {

    @Test
    fun `the card shows for a blank router nobody dismissed`() {
        assertTrue(RootNudgeLedger().shows("home", RootPasswordStatus.BLANK))
    }

    @Test
    fun `it shows only on a positive blank, so set, locked, unknown or unread never nag`() {
        val l = RootNudgeLedger()
        for (s in listOf(RootPasswordStatus.SET, RootPasswordStatus.LOCKED, RootPasswordStatus.UNKNOWN, null)) {
            assertFalse("$s", l.shows("home", s))
        }
        assertFalse(l.shows(null, RootPasswordStatus.BLANK))
    }

    @Test
    fun `dismissal is per router`() {
        val l = RootNudgeLedger().dismiss("home")
        assertFalse(l.shows("home", RootPasswordStatus.BLANK))
        assertTrue(l.shows("office", RootPasswordStatus.BLANK))
    }

    @Test
    fun `dismissing twice is one dismissal`() {
        val once = RootNudgeLedger().dismiss("home")
        assertEquals(once, once.dismiss("home"))
    }

    @Test
    fun `a router still blank keeps its dismissal`() {
        val l = RootNudgeLedger().dismiss("home").seen("home", RootPasswordStatus.BLANK)
        assertFalse(l.shows("home", RootPasswordStatus.BLANK))
    }

    /** The user ignored a blank password; once one is set, a later blank is news again. */
    @Test
    fun `once root has a password the dismissal is let go`() {
        val l = RootNudgeLedger().dismiss("home").dismiss("office").seen("home", RootPasswordStatus.SET)
        assertTrue(l.shows("home", RootPasswordStatus.BLANK))
        assertFalse("other routers keep theirs", l.shows("office", RootPasswordStatus.BLANK))
    }

    @Test
    fun `an unreadable entry does not clear a dismissal`() {
        val l = RootNudgeLedger().dismiss("home").seen("home", RootPasswordStatus.UNKNOWN)
        assertFalse(l.shows("home", RootPasswordStatus.BLANK))
    }
}
