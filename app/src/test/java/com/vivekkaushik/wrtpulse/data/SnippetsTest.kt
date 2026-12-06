package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.db.SnippetEntity
import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A snippet is one line of printable text, whatever was typed or pasted. */
class SnippetTextTest {

    @Test
    fun `line breaks of every kind become spaces`() {
        assertEquals("logread | tail", SnippetText.oneLine("logread\n| tail"))
        assertEquals("a  b", SnippetText.oneLine("a\r\nb"))
        assertEquals("a b", SnippetText.oneLine("a\rb"))
        assertEquals("uptime ", SnippetText.oneLine("uptime\n"))
    }

    /** A tab would set off completion at the prompt. */
    @Test
    fun `a tab becomes a space`() {
        assertEquals("printf a b", SnippetText.oneLine("printf a\tb"))
    }

    /** ESC starts a key sequence; ^C, ^D and ^U interrupt, log out or kill the line. */
    @Test
    fun `other control characters are dropped`() {
        val esc = 27.toChar()
        assertEquals("ls[A", SnippetText.oneLine("ls$esc[A"))
        assertEquals("ab", SnippetText.oneLine("a\u0003\u0004\u0015b"))
        assertEquals("ab", SnippetText.oneLine("a\u007fb"))
        assertEquals("ab", SnippetText.oneLine("a\u009bb"))
        assertEquals("", SnippetText.oneLine("\u0000\u0007\u0008"))
    }

    @Test
    fun `everything printable is kept as it is`() {
        val command = "watch -n1 'wc -l /proc/net/nf_conntrack' && echo \"ok\" | grep -E '^[a-z]+\$' # né ✓"
        assertEquals(command, SnippetText.oneLine(command))
    }

    @Test
    fun `the dialog needs a title and a command`() {
        assertNull(SnippetText.problem("Free space", "df -h /overlay"))
        assertNotNull(SnippetText.problem("Free space", ""))
        assertNotNull(SnippetText.problem("Free space", "   "))
        assertNotNull(SnippetText.problem("", "df -h /overlay"))
        assertNotNull(SnippetText.problem("  ", "df -h /overlay"))
    }

    /** busybox's line editor drops what is typed past 512 characters: a hold would run it cut short. */
    @Test
    fun `a command the shell would cut short is refused`() {
        val longest = "echo " + "a".repeat(SnippetText.MAX_COMMAND - 5)
        assertNull(SnippetText.problem("t", longest))
        val problem = SnippetText.problem("t", longest + "b")
        assertNotNull(problem)
        assertTrue(problem!!.en().contains("${SnippetText.MAX_COMMAND} bytes"))
        // Spaces around the command don't count.
        assertNull(SnippetText.problem("t", "  $longest  "))
    }

    /** busybox's line editor counts bytes, and a letter outside ASCII is 2 to 4 of them. */
    @Test
    fun `the limit counts bytes, not characters`() {
        val fits = "echo " + "a".repeat(450) + "☕".repeat(15)
        assertEquals(SnippetText.MAX_COMMAND, fits.toByteArray(Charsets.UTF_8).size)
        assertNull(SnippetText.problem("t", fits))
        val over = fits + "☕"
        assertTrue(over.length < SnippetText.MAX_COMMAND)
        assertTrue(SnippetText.tooLong(over))
        assertNotNull(SnippetText.problem("t", over))
    }

    /** A snippet meant to be finished by hand keeps its trailing space, as one. */
    @Test
    fun `a snippet drops its leading spaces and keeps one trailing`() {
        assertEquals("ping -c 4 ", SnippetText.insertable("  ping -c 4 "))
        assertEquals("ping -c 4 ", SnippetText.insertable("ping -c 4   "))
        assertEquals("uptime", SnippetText.insertable("uptime"))
        assertEquals("logread | tail ", SnippetText.insertable("logread\n| tail\r\n"))
        assertEquals("", SnippetText.insertable(" \n\t "))
    }
}

/** The exact keystrokes a tap and a hold send. */
class SnippetKeysTest {

    @Test
    fun `a tap types the command and nothing else`() {
        assertEquals("df -h /overlay", SnippetKeys.insert("df -h /overlay"))
    }

    /** Tap must never run: no CR or LF reaches the shell, whatever the snippet holds. */
    @Test
    fun `a tap never presses enter`() {
        listOf("uptime\n", "uptime\r", "a\r\nb", "\nls", "logread\n| tail\r\n", "x\u0003y").forEach { s ->
            val keys = SnippetKeys.insert(s)!!
            assertFalse("CR in insert of ${s.toList()}", '\r' in keys)
            assertFalse("LF in insert of ${s.toList()}", '\n' in keys)
            assertTrue(keys.none { it.code < 0x20 })
        }
        assertEquals("logread | tail ", SnippetKeys.insert("logread\n| tail\r\n"))
    }

    /** `ping -c 4 ` is saved to be finished by hand: the tap leaves the cursor after the space. */
    @Test
    fun `a tap keeps the space a snippet ends in, a hold drops it`() {
        assertEquals("ping -c 4 ", SnippetKeys.insert("ping -c 4 "))
        assertEquals("\u0005\u0015ping -c 4\r", SnippetKeys.run("ping -c 4 "))
    }

    @Test
    fun `nothing to type is no keystrokes at all`() {
        assertNull(SnippetKeys.insert(""))
        assertNull(SnippetKeys.insert(" \n\t "))
        assertNull(SnippetKeys.run("\r\n"))
    }

    /**
     * Ctrl-E (0x05) to the end of the line, Ctrl-U (0x15) to kill it, the command, one CR.
     * Ctrl-U alone kills only left of the cursor, so the E comes first.
     */
    @Test
    fun `a hold clears the line, types the command and presses enter once`() {
        assertEquals("\u0005\u0015uptime\r", SnippetKeys.run("uptime"))
        assertEquals(listOf(0x05, 0x15), SnippetKeys.CLEAR_LINE.map { it.code })
    }

    @Test
    fun `a hold presses enter exactly once, at the very end`() {
        val keys = SnippetKeys.run("logread -e dropbear\n| tail -n5\n")!!
        assertEquals("\u0005\u0015logread -e dropbear | tail -n5\r", keys)
        assertEquals(1, keys.count { it == '\r' })
        assertEquals(0, keys.count { it == '\n' })
        assertTrue(keys.endsWith("\r"))
    }
}

class SnippetSearchTest {

    private fun row(id: Long, title: String, command: String, router: String? = null) =
        SnippetEntity(id = id, title = title, command = command, routerIdentity = router)

    @Test
    fun `a blank query matches everything`() {
        assertTrue(SnippetSearch.matches("", "Free space", "df -h /overlay"))
        assertTrue(SnippetSearch.matches("   ", "Free space", "df -h /overlay"))
    }

    @Test
    fun `the query matches the title or the command, ignoring case`() {
        assertTrue(SnippetSearch.matches("free", "Free space", "df -h /overlay"))
        assertTrue(SnippetSearch.matches("OVERLAY", "Free space", "df -h /overlay"))
        assertFalse(SnippetSearch.matches("dhcp", "Free space", "df -h /overlay"))
    }

    /** "dhcp leases" finds "Show DHCP leases" and "cat /tmp/dhcp.leases" — every word, anywhere. */
    @Test
    fun `every word has to appear, in any order`() {
        assertTrue(SnippetSearch.matches("leases dhcp", "Show DHCP leases", "cat /tmp/dhcp.leases"))
        assertTrue(SnippetSearch.matches("show  tmp", "Show DHCP leases", "cat /tmp/dhcp.leases"))
        assertFalse(SnippetSearch.matches("dhcp wifi", "Show DHCP leases", "cat /tmp/dhcp.leases"))
    }

    @Test
    fun `the built-in pack filters the same way`() {
        val found = Demo.snippets.filter { SnippetSearch.matches("restart", it.title.en(), it.command) }
        assertEquals(listOf("Restart Wi-Fi", "Restart dnsmasq"), found.map { it.title.en() })
    }

    /** A null scope is every router; the rest key on the router's identity. */
    @Test
    fun `a router sees its own snippets and the ones for every router`() {
        val all = listOf(
            row(1, "Everywhere", "uptime"),
            row(2, "Home only", "iwinfo", router = "home-id"),
            row(3, "Lab only", "ip -br a", router = "lab-id"),
        )
        assertEquals(listOf(1L, 2L), SnippetSearch.forRouter(all, "home-id").map { it.id })
        assertEquals(listOf(1L, 3L), SnippetSearch.forRouter(all, "lab-id").map { it.id })
        // No router in hand (the design-time screen): only the ones for every router.
        assertEquals(listOf(1L), SnippetSearch.forRouter(all, null).map { it.id })
    }
}

class RecentCommandsTest {

    @Test
    fun `newest first, and running one again moves it to the top`() {
        val list = mutableListOf<String>()
        RecentCommands.add(list, "uptime")
        RecentCommands.add(list, "ifstatus wan | head -n5")
        RecentCommands.add(list, "uptime")
        assertEquals(listOf("uptime", "ifstatus wan | head -n5"), list)
    }

    @Test
    fun `the list keeps the last ten`() {
        val list = mutableListOf<String>()
        (1..14).forEach { RecentCommands.add(list, "echo $it") }
        assertEquals(RecentCommands.MAX, list.size)
        assertEquals("echo 14", list.first())
        assertEquals("echo 5", list.last())
    }

    @Test
    fun `blank lines are not commands`() {
        val list = mutableListOf<String>()
        RecentCommands.add(list, "   ")
        RecentCommands.add(list, "")
        assertTrue(list.isEmpty())
    }

    @Test
    fun `a recent is kept as one line`() {
        val list = mutableListOf<String>()
        RecentCommands.add(list, "  df -h\n")
        assertEquals(listOf("df -h"), list)
    }

    /** Save on a recent that is already yours would only make a copy, so it isn't offered. */
    @Test
    fun `recents already saved as yours are not offered`() {
        val yours = listOf(SnippetEntity(id = 1, title = "Up", command = "uptime"))
        val offered = RecentCommands.offered(listOf("df -h /overlay", "uptime", "logread"), yours, "")
        assertEquals(listOf("df -h /overlay", "logread"), offered)
    }

    @Test
    fun `a saved snippet ending in a space still counts as the recent it came from`() {
        val yours = listOf(SnippetEntity(id = 1, title = "Ping", command = "ping -c 4 1.1.1.1 "))
        assertTrue(RecentCommands.offered(listOf("ping -c 4 1.1.1.1"), yours, "").isEmpty())
    }

    @Test
    fun `search filters the recents too`() {
        val offered = RecentCommands.offered(listOf("df -h /overlay", "logread -e dropbear"), emptyList(), "DROP")
        assertEquals(listOf("logread -e dropbear"), offered)
    }
}
