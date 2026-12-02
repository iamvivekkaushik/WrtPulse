package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.db.SnippetEntity

/**
 * What a snippet may contain. A snippet is typed into a live shell, so a line break in it is
 * an Enter: a tap that only means to insert would run it. A tab would trigger completion, an
 * ESC would start a key sequence and ^C or ^D would interrupt or log out. So a snippet is one
 * line of printable text, here and again on the way out.
 */
object SnippetText {

    /**
     * Longest command a snippet may carry. OpenWrt builds busybox with a 512-byte line editor
     * (FEATURE_EDITING_MAX_LEN), and lineedit.c drops every key typed past 510 of them; held
     * to run, a longer snippet would press Enter on a command cut short.
     */
    const val MAX_COMMAND = 500

    /** Line breaks and tabs become spaces; every other control character is dropped. */
    fun oneLine(text: String): String = buildString(text.length) {
        for (ch in text) {
            when {
                ch == '\n' || ch == '\r' || ch == '\t' -> append(' ')
                ch.code < 0x20 || ch.code == 0x7f -> Unit
                // C1 controls: 0x9b is CSI to a terminal that reads 8-bit controls.
                ch.code in 0x80..0x9f -> Unit
                else -> append(ch)
            }
        }
    }

    /** Why the dialog can't save this yet, or null when it can. Expects [oneLine] text. */
    fun problem(title: String, command: String): String? = when {
        command.isBlank() -> "Type the command to insert."
        command.trim().length > MAX_COMMAND ->
            "$MAX_COMMAND characters at most: the router's shell cuts a longer line short."
        title.isBlank() -> "Give it a title to find it by."
        else -> null
    }
}

/** The keystrokes a snippet becomes. Both go through the same path as the keyboard's keys. */
object SnippetKeys {

    /**
     * Ctrl-E then Ctrl-U: end of line, then kill everything before the cursor — the whole
     * line, wherever the cursor was left. Ctrl-U alone keeps whatever sits right of the
     * cursor. busybox ash, bash and zsh all read the pair this way, and a shell reading a
     * plain line (no line editor) takes ^U as its kill character.
     */
    const val CLEAR_LINE = "\u0005\u0015"

    /** What a tap types: the command alone, never an Enter. Null when there is nothing to type. */
    fun insert(command: String): String? = SnippetText.oneLine(command).trim().ifEmpty { null }

    /**
     * What a hold types: clear the line, the command, Enter. Without the clear, text already
     * at the prompt would run glued to the front of the snippet.
     */
    fun run(command: String): String? = insert(command)?.let { CLEAR_LINE + it + "\r" }
}

/**
 * Reads the command at the shell's prompt off the terminal grid.
 *
 * The app sends raw keys to a remote line editor, so what the keys spell is not what runs:
 * backspace, arrows, history recall and tab completion all happen on the router. What the
 * editor echoes back is. A line counts only when it starts with OpenWrt's prompt
 * (`\u@\h:\w\$ ` in /etc/profile: "root@OpenWrt:~# "), so whatever is typed at `Password:`,
 * `root@host's password:`, a `>` continuation or a running program is never read. A prompt
 * set to something else reads as no prompt at all.
 */
object ShellPrompt {

    /** The prompt and what is typed after it. */
    data class Line(val prompt: String, val command: String)

    private val PROMPT = Regex("""^[A-Za-z0-9._-]+@[A-Za-z0-9._-]+:[^#$]*[#$] """)

    /** How a prompt's first row begins, even when a long working directory wraps it. */
    private val PROMPT_START = Regex("""^[A-Za-z0-9._-]+@[A-Za-z0-9._-]+:""")

    /** A command line that wraps across more rows than this is not one the editor holds. */
    private const val MAX_ROWS = 100

    fun parse(line: String): Line? {
        val match = PROMPT.find(line) ?: return null
        return Line(match.value, line.substring(match.value.length).trim())
    }

    /**
     * The prompt line the cursor is on, joined back together where the shell wrapped it.
     * busybox wraps a long command itself, with CR LF at the edge, so a row the shell filled
     * to the last column runs on into the next one. The cursor may sit on any row of it
     * (arrowed left into a wrapped command), or on an empty row just past it (a command that
     * ended exactly at the edge).
     */
    fun lineAt(rows: List<String>, cursor: Int, cols: Int): Line? {
        if (cursor !in rows.indices) return null
        var start = cursor
        while (!PROMPT_START.containsMatchIn(rows[start])) {
            if (start == 0 || cursor - start >= MAX_ROWS || rows[start - 1].length < cols) return null
            start--
        }
        var end = cursor
        while (end + 1 < rows.size && end - start < MAX_ROWS && rows[end].length >= cols) end++
        return parse(rows.subList(start, end + 1).joinToString(""))
    }
}

/** Commands run this session, newest first: in memory only, never written anywhere. */
object RecentCommands {

    const val MAX = 10

    fun add(list: MutableList<String>, command: String) {
        val line = SnippetText.oneLine(command).trim()
        if (line.isEmpty()) return
        list.remove(line)
        list.add(0, line)
        while (list.size > MAX) list.removeAt(list.lastIndex)
    }

    /**
     * The recents the drawer offers to Save: not the ones already saved as one of yours, since
     * saving those again would only make a copy.
     */
    fun offered(recents: List<String>, yours: List<SnippetEntity>, query: String): List<String> {
        val saved = yours.mapTo(HashSet()) { it.command }
        return recents.filter { it !in saved && SnippetSearch.matches(query, it) }
    }
}

object SnippetSearch {

    /** Every word of [query] appears somewhere in [fields], ignoring case. A blank query matches. */
    fun matches(query: String, vararg fields: String): Boolean {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val text = fields.joinToString("\n").lowercase()
        return words.all { it in text }
    }

    /** The snippets offered on the router [scope] names: its own, and the ones for every router. */
    fun forRouter(all: List<SnippetEntity>, scope: String?): List<SnippetEntity> =
        all.filter { it.routerIdentity == null || it.routerIdentity == scope }
}
