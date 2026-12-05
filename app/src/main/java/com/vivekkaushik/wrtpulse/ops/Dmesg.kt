package com.vivekkaushik.wrtpulse.ops

/**
 * One line of busybox `dmesg`: `[   12.418221] mt7915e 0000:01:00.0: enabling device`.
 * [time] is the bracketed seconds-since-boot exactly as printed (empty for a kernel built
 * without printk times), [prefix] the subsystem or driver before the first `": "` (empty when
 * there is none near the start), [msg] the rest, and [raw] the untouched line — what Copy takes.
 */
data class DmesgLine(val time: String, val seconds: Double?, val prefix: String, val msg: String, val raw: String)

/** What a fresh `dmesg` read does to the lines already held. */
sealed interface DmesgMerge {
    /** These lines are new since the last read; add them at the end. */
    data class Append(val lines: List<String>) : DmesgMerge

    /** The buffer is not a continuation of what is held (the router rebooted): show this instead. */
    data class Replace(val lines: List<String>) : DmesgMerge
}

object Dmesg {

    private val STAMP = Regex("""^(\[\s*(\d+\.\d+)\])\s?(.*)$""")

    /** A prefix longer than this is a sentence with a colon in it, not a driver or subsystem. */
    private const val PREFIX_MAX = 40

    /** How many of the held lines' last lines must line up with the fresh read to call it the same buffer. */
    private const val WINDOW = 32

    /** `dmesg`'s output as lines, without the trailing empty one or stray carriage returns. */
    fun lines(stdout: String): List<String> =
        stdout.split('\n').map { it.removeSuffix("\r") }.filter { it.isNotBlank() }

    /** Splits a line for display. Never drops one: a line without a timestamp is still a line. */
    fun parse(raw: String): DmesgLine {
        val m = STAMP.find(raw)
        val time = m?.groupValues?.get(1).orEmpty()
        val seconds = m?.groupValues?.get(2)?.toDoubleOrNull()
        val rest = m?.groupValues?.get(3) ?: raw
        val cut = rest.indexOf(": ")
        return if (cut in 1..PREFIX_MAX) {
            DmesgLine(time, seconds, rest.substring(0, cut), rest.substring(cut + 2), raw)
        } else {
            DmesgLine(time, seconds, "", rest, raw)
        }
    }

    /**
     * Lines a fresh read adds to [held] (the lines on screen, oldest first, possibly capped).
     *
     * The kernel buffer only grows at the end and loses lines at the head, so the newest held
     * lines should appear, in order, somewhere in [fresh]; whatever follows them is new. Up to
     * the last [WINDOW] held lines are matched together, so a message repeated word for word
     * does not make the read line up in the wrong place.
     *
     * When they are not found at all, every held line has rotated out, the buffer was cleared
     * by someone else, or the router rebooted. Timestamps tell which: a fresh read that starts
     * after the last held line is newer (append all of it — a gap, nothing else to do); one that
     * starts at or before it is a new boot, which replaces the list. Without timestamps there is
     * no telling, so the fresh read replaces the list.
     */
    fun merge(held: List<String>, fresh: List<String>): DmesgMerge {
        if (held.isEmpty()) return DmesgMerge.Replace(fresh)
        if (fresh.isEmpty()) return DmesgMerge.Append(emptyList())
        // The latest place where the newest held lines end in the fresh read, matching as many
        // of them as line up: all [WINDOW] normally, fewer when only the newest few survive (the
        // buffer was cleared by someone else after the older ones were read).
        for (k in minOf(WINDOW, held.size, fresh.size) downTo 1) {
            val tail = held.subList(held.size - k, held.size)
            for (end in fresh.size - 1 downTo k - 1) {
                if (fresh.subList(end - k + 1, end + 1) == tail) {
                    return DmesgMerge.Append(fresh.subList(end + 1, fresh.size).toList())
                }
            }
        }
        val lastHeld = held.asReversed().firstNotNullOfOrNull { parse(it).seconds }
        val firstFresh = fresh.firstNotNullOfOrNull { parse(it).seconds }
        return if (lastHeld != null && firstFresh != null && firstFresh > lastHeld) {
            DmesgMerge.Append(fresh.toList())
        } else {
            DmesgMerge.Replace(fresh.toList())
        }
    }
}
