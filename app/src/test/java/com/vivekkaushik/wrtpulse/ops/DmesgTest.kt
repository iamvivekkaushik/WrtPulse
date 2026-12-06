package com.vivekkaushik.wrtpulse.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DmesgTest {

    private fun line(t: Double, msg: String) = "[%12.6f] %s".format(java.util.Locale.ROOT, t, msg)

    @Test
    fun `the command only reads the buffer`() {
        assertEquals("cat /proc/sys/kernel/random/boot_id; dmesg", Commands.DMESG)
        assertFalse(Commands.DMESG.contains("-c"))
        assertFalse(Commands.DMESG.contains("-C"))
    }

    @Test
    fun `a timestamped line keeps its stamp as printed and splits off the driver`() {
        val raw = "[   12.418221] mt7915e 0000:01:00.0: enabling device (0000 -> 0002)"
        val l = Dmesg.parse(raw)
        assertEquals("[   12.418221]", l.time)
        assertEquals(12.418221, l.seconds!!, 1e-9)
        assertEquals("mt7915e 0000:01:00.0", l.prefix)
        assertEquals("enabling device (0000 -> 0002)", l.msg)
        assertEquals(raw, l.raw)
    }

    @Test
    fun `only the first colon near the start is a prefix`() {
        val l = Dmesg.parse("[   12.587330] mt7915e 0000:01:00.0: WM Firmware Version: ____000000, Build Time: 20230202145005")
        assertEquals("mt7915e 0000:01:00.0", l.prefix)
        assertEquals("WM Firmware Version: ____000000, Build Time: 20230202145005", l.msg)

        val none = Dmesg.parse("[   12.011840] Loading modules backported from Linux version v6.12.6-0-ge9d65b48ce1a")
        assertEquals("", none.prefix)
        assertEquals("Loading modules backported from Linux version v6.12.6-0-ge9d65b48ce1a", none.msg)

        // A colon far into a sentence is not a driver name.
        val long = Dmesg.parse("[    1.000000] this is a long sentence that happens to mention something: here")
        assertEquals("", long.prefix)
    }

    @Test
    fun `a line without a timestamp is kept whole`() {
        val l = Dmesg.parse("random: crng init done")
        assertEquals("", l.time)
        assertNull(l.seconds)
        assertEquals("random", l.prefix)
        assertEquals("crng init done", l.msg)
        assertEquals("random: crng init done", l.raw)
        // and the odd line that only looks bracketed
        assertEquals("[ not a stamp ] x", Dmesg.parse("[ not a stamp ] x").msg)
    }

    @Test
    fun `output splits into lines without blanks or carriage returns`() {
        assertEquals(listOf("a", "b"), Dmesg.lines("a\r\nb\n\n"))
        assertEquals(emptyList<String>(), Dmesg.lines(""))
    }

    @Test
    fun `the first read replaces nothing and shows everything`() {
        val fresh = listOf(line(0.0, "Booting"), line(1.0, "eth0: up"))
        assertEquals(DmesgMerge.Replace(fresh), Dmesg.merge(emptyList(), fresh))
    }

    @Test
    fun `an unchanged buffer adds nothing`() {
        val buf = (1..50).map { line(it.toDouble(), "msg $it") }
        assertEquals(DmesgMerge.Append(emptyList()), Dmesg.merge(buf, buf))
    }

    @Test
    fun `new lines at the end are appended`() {
        val buf = (1..50).map { line(it.toDouble(), "msg $it") }
        val more = buf + listOf(line(51.0, "br-lan: port 1 entered forwarding state"), line(52.0, "x"))
        assertEquals(DmesgMerge.Append(more.takeLast(2)), Dmesg.merge(buf, more))
    }

    @Test
    fun `a ring that dropped its head still lines up`() {
        val buf = (1..50).map { line(it.toDouble(), "msg $it") }
        val wrapped = buf.drop(30) + listOf(line(51.0, "new"))
        assertEquals(DmesgMerge.Append(listOf(line(51.0, "new"))), Dmesg.merge(buf, wrapped))
    }

    @Test
    fun `a capped held list lines up against a longer buffer`() {
        val all = (1..100).map { line(it.toDouble(), "msg $it") }
        val held = all.takeLast(40) // the screen kept only the newest 40
        val fresh = all + line(101.0, "new")
        assertEquals(DmesgMerge.Append(listOf(line(101.0, "new"))), Dmesg.merge(held, fresh))
    }

    @Test
    fun `a full turnover appends the newer buffer whole`() {
        val held = (1..50).map { line(it.toDouble(), "msg $it") }
        val fresh = (200..260).map { line(it.toDouble(), "later $it") }
        assertEquals(DmesgMerge.Append(fresh), Dmesg.merge(held, fresh))
    }

    @Test
    fun `a reboot replaces the list`() {
        val held = (1..50).map { line(it * 10.0, "msg $it") }
        val fresh = listOf(line(0.0, "Booting Linux"), line(3.2, "Memory: 1003928K available"))
        assertEquals(DmesgMerge.Replace(fresh), Dmesg.merge(held, fresh))
    }

    @Test
    fun `a buffer someone else cleared keeps what was read and adds what came after`() {
        val held = (1..50).map { line(it.toDouble(), "msg $it") }
        val afterClear = listOf(line(60.0, "a"), line(61.0, "b"))
        assertEquals(DmesgMerge.Append(afterClear), Dmesg.merge(held, afterClear))
        // Next read: the held list ends with the two new lines, older ones are gone from the buffer.
        val held2 = held + afterClear
        val fresh2 = afterClear + line(62.0, "c")
        assertEquals(DmesgMerge.Append(listOf(line(62.0, "c"))), Dmesg.merge(held2, fresh2))
        // An empty buffer adds nothing and wipes nothing.
        assertEquals(DmesgMerge.Append(emptyList()), Dmesg.merge(held2, emptyList()))
    }

    @Test
    fun `identical repeated lines do not throw the alignment off`() {
        val same = line(5.0, "eth0: link down")
        val held = listOf(line(1.0, "a"), line(2.0, "b"), same, same)
        val fresh = listOf(line(1.0, "a"), line(2.0, "b"), same, same, same)
        assertEquals(DmesgMerge.Append(listOf(same)), Dmesg.merge(held, fresh))
        assertEquals(DmesgMerge.Append(emptyList()), Dmesg.merge(held, held))
    }

    @Test
    fun `without timestamps an unrecognised buffer replaces the list`() {
        val held = listOf("a: 1", "b: 2")
        val fresh = listOf("c: 3", "d: 4")
        assertEquals(DmesgMerge.Replace(fresh), Dmesg.merge(held, fresh))
        assertEquals(DmesgMerge.Append(listOf("c: 3")), Dmesg.merge(held, held + "c: 3"))
    }

    @Test
    fun `the boot id is split off the first line`() {
        val id = "3f1c2a9e-5b7d-4e21-9a0c-8d6f4b2e1a73"
        assertEquals(DmesgRead(id, listOf(line(0.0, "Booting Linux"))), Dmesg.read("$id\n${line(0.0, "Booting Linux")}\n"))
        // No boot id printed (the file was unreadable): every line is a buffer line.
        assertEquals(DmesgRead(null, listOf(line(0.0, "Booting Linux"))), Dmesg.read("${line(0.0, "Booting Linux")}\n"))
        assertEquals(DmesgRead(null, emptyList()), Dmesg.read(""))
    }

    @Test
    fun `a new boot id replaces the list even when the new boot's buffer has wrapped`() {
        val held = (1..3).map { line(it * 100.0, "old $it") }
        // The new boot ran for hours; its ring starts well after the last held stamp.
        val fresh = listOf(line(5012.4, "wlan0: deauth"), line(5013.0, "wlan0: auth"))
        assertEquals(DmesgMerge.Append(fresh), Dmesg.merge(held, fresh))
        assertEquals(DmesgMerge.Replace(fresh), Dmesg.merge(held, fresh, "boot-a", "boot-b"))
        // Without timestamps, a held last line that recurs in the new boot no longer lines up.
        val plainHeld = listOf("a: 1", "eth0: link up")
        val plainFresh = listOf("x: 0", "eth0: link up", "y: 2")
        assertEquals(DmesgMerge.Append(listOf("y: 2")), Dmesg.merge(plainHeld, plainFresh))
        assertEquals(DmesgMerge.Replace(plainFresh), Dmesg.merge(plainHeld, plainFresh, "boot-a", "boot-b"))
        // The same boot id merges as before.
        assertEquals(DmesgMerge.Append(listOf("y: 2")), Dmesg.merge(plainHeld, plainFresh, "boot-a", "boot-a"))
    }
}
