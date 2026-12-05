package com.vivekkaushik.wrtpulse.ops

/**
 * The Logs screen's search row. Plain text by default, case-insensitive. With the `.*` toggle
 * on, the query is a regular expression (also case-insensitive); one that does not compile is
 * matched as plain text instead, and [invalidPattern] says so — a half-typed `[` must not crash.
 * Nothing here reaches the router: the filter runs on the lines already on the phone.
 */
class LogSearch(query: String, regex: Boolean = false) {
    private val q = query.trim()

    /** The pattern, when regex is on and it compiles. */
    private val pattern: Regex? =
        if (regex && q.isNotEmpty()) runCatching { Regex(q, RegexOption.IGNORE_CASE) }.getOrNull() else null

    /** Regex was asked for but the query is not a valid one, so it is matched as plain text. */
    val invalidPattern: Boolean = regex && q.isNotEmpty() && pattern == null

    val active: Boolean get() = q.isNotEmpty()

    fun matches(line: String): Boolean = when {
        q.isEmpty() -> true
        pattern != null -> pattern.containsMatchIn(line)
        else -> line.contains(q, ignoreCase = true)
    }

    /** [lines] that match, by [text] — the text that is shown and that Copy takes. */
    fun <T> filter(lines: List<T>, text: (T) -> String): List<T> =
        if (!active) lines else lines.filter { matches(text(it)) }

    companion object {
        /** Longest query taken, so a pasted wall of text can't make every frame slow. */
        const val MAX_QUERY = 200
    }
}
