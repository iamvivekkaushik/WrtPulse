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
    fun lineAt(rows: List<String>, cursor: Int, cols: Int): Line? = find(rows, cursor, cols)?.second

    /**
     * [lineAt], with the index of the row the prompt starts on. Only a row exactly [cols]
     * wide runs on: one wider than that was drawn before a resize (nothing is re-flowed), so
     * it ends where it ends.
     */
    internal fun find(rows: List<String>, cursor: Int, cols: Int): Pair<Int, Line>? {
        if (cursor !in rows.indices) return null
        var start = cursor
        while (!PROMPT_START.containsMatchIn(rows[start])) {
            if (start == 0 || cursor - start >= MAX_ROWS || rows[start - 1].length != cols) return null
            start--
        }
        var end = cursor
        while (end + 1 < rows.size && end - start < MAX_ROWS && rows[end].length == cols) end++
        val line = parse(rows.subList(start, end + 1).joinToString("")) ?: return null
        return start to line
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

/**
 * Which commands a hold may run without asking first. A hold presses Enter, and the pack alone
 * holds `wifi reload`: one slip of a thumb would drop every Wi-Fi device, this phone too. So a
 * command that can change the router asks first, and only one this can vouch for runs at once.
 *
 * Telling a command that only reads from one that writes means knowing the program and, for
 * some, its arguments (`date` prints the clock, `date 0101…` sets it). This knows a short list
 * and nothing more: a program it doesn't know, a redirect into a file, a command substitution,
 * a subshell or a quote left open all ask. A mistake here costs a tap, never a change.
 */
object SnippetSafety {

    /** Programs that only read, whatever their arguments. */
    private val READERS = setOf(
        "cat", "ls", "df", "du", "free", "uptime", "pwd", "whoami", "id", "uname", "ps", "top",
        "wc", "head", "tail", "grep", "egrep", "fgrep", "cut", "tr", "echo", "printf", "stat",
        "md5sum", "sha256sum", "which", "ifstatus", "netstat", "ping", "ping6", "traceroute",
        "traceroute6", "nslookup", "printenv", "clear", "cd",
    )

    /** Where a program may be named in full and still be the one on the list. */
    private val SYSTEM_DIRS = listOf("/bin/", "/sbin/", "/usr/bin/", "/usr/sbin/")

    /** An init script's actions that only report. */
    private val INIT_READS = setOf("status", "enabled", "running", "info")

    fun readsOnly(command: String): Boolean = lineReads(SnippetText.oneLine(command).trim(), depth = 0)

    /**
     * What running [command] costs, for the ones worth hearing before Run: the pack's restarts,
     * and a reboot. Null for the rest, where the question says the general thing.
     */
    fun cost(command: String): String? {
        val words = split(SnippetText.oneLine(command).trim())?.singleOrNull() ?: return null
        val path = words.first()
        val name = path.substringAfterLast('/')
        val action = words.getOrNull(1)
        return when {
            name == "wifi" && action in setOf(null, "reload", "up", "reconf") ->
                "Every Wi-Fi network on the router restarts. Devices on Wi-Fi drop for a few " +
                    "seconds, this phone too if it's on Wi-Fi, and this terminal may lose its connection."
            name == "wifi" && action == "down" ->
                "Wi-Fi on the router stays off until it's brought back up. Devices on Wi-Fi lose " +
                    "the network, this phone too if it's on Wi-Fi."
            path == "/etc/init.d/dnsmasq" && action in setOf("restart", "reload") ->
                "DNS and DHCP pause while dnsmasq restarts: lookups on the network fail for a moment."
            name == "reboot" ->
                "The router restarts. Everything on it drops for a minute or two, and this session ends."
            else -> null
        }
    }

    private fun lineReads(line: String, depth: Int): Boolean {
        // A watched command is parsed again; deeper than that is not a snippet anyone keeps.
        if (depth > 2) return false
        val commands = split(line) ?: return false
        return commands.isNotEmpty() && commands.all { commandReads(it, depth) }
    }

    /**
     * The simple commands in [line], each as its words with the quotes taken off: split at
     * `|`, `||`, `&&`, `;` and `&`. Null when the line holds anything this can't vouch for: a
     * command substitution, a redirect into a file other than /dev/null, a subshell, a
     * heredoc, or a quote left open. A `#` that starts a word ends the line, as in the shell.
     */
    internal fun split(line: String): List<List<String>>? {
        val commands = mutableListOf<List<String>>()
        var words = mutableListOf<String>()
        val word = StringBuilder()
        var inWord = false
        fun endWord() {
            if (inWord) words.add(word.toString())
            word.clear()
            inWord = false
        }
        // An empty command between separators (";;", "| |", a leading "&&") isn't shell.
        fun endCommand(): Boolean {
            endWord()
            if (words.isEmpty()) return false
            commands.add(words)
            words = mutableListOf()
            return true
        }
        // A redirect's target: the next word, read up to a space or an operator.
        fun target(from: Int): Pair<String, Int> {
            var j = from
            while (j < line.length && line[j] == ' ') j++
            val start = j
            while (j < line.length && !line[j].isWhitespace() && line[j] !in ";|&<>()") j++
            return line.substring(start, j) to j
        }
        // "2>" names a descriptor: the digits before the arrow are not a word.
        fun dropDescriptor() {
            if (inWord && word.isNotEmpty() && word.all { it.isDigit() }) {
                word.clear()
                inWord = false
            } else {
                endWord()
            }
        }
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '\'' -> {
                    val close = line.indexOf('\'', i + 1)
                    if (close < 0) return null
                    word.append(line, i + 1, close)
                    inWord = true
                    i = close
                }
                c == '"' -> {
                    var j = i + 1
                    while (true) {
                        if (j >= line.length) return null
                        val d = line[j]
                        if (d == '"') break
                        if (d == '`' || (d == '$' && line.getOrNull(j + 1) == '(')) return null
                        if (d == '\\' && line.getOrNull(j + 1)?.let { it in "\"\\\$`" } == true) {
                            word.append(line[j + 1])
                            j += 2
                            continue
                        }
                        word.append(d)
                        j++
                    }
                    inWord = true
                    i = j
                }
                c == '\\' -> {
                    if (i + 1 >= line.length) return null
                    word.append(line[i + 1])
                    inWord = true
                    i++
                }
                c == '`' || c == '(' || c == ')' -> return null
                c == '$' && line.getOrNull(i + 1) == '(' -> return null
                c == '#' && !inWord -> break
                c.isWhitespace() -> endWord()
                c == ';' -> if (!endCommand()) return null
                c == '|' -> {
                    if (!endCommand()) return null
                    if (line.getOrNull(i + 1) == '|') i++
                }
                c == '&' -> when (line.getOrNull(i + 1)) {
                    // bash's &> is & then > to busybox ash; either way, not a line to vouch for.
                    '>' -> return null
                    '&' -> {
                        if (!endCommand()) return null
                        i++
                    }
                    else -> if (!endCommand()) return null
                }
                c == '>' -> {
                    dropDescriptor()
                    var j = i + 1
                    if (line.getOrNull(j) == '&') {
                        // 2>&1, >&2: onto another descriptor, no file.
                        j++
                        val start = j
                        while (j < line.length && (line[j].isDigit() || line[j] == '-')) j++
                        if (j == start) return null
                    } else {
                        if (line.getOrNull(j) == '>' || line.getOrNull(j) == '|') j++
                        val (file, end) = target(j)
                        if (file != "/dev/null") return null
                        j = end
                    }
                    i = j - 1
                }
                c == '<' -> {
                    // A heredoc, a process substitution or a read-write open: not vouched for.
                    if (line.getOrNull(i + 1)?.let { it in "<(>&" } == true) return null
                    dropDescriptor()
                    // Reading a file in is still reading.
                    val (file, end) = target(i + 1)
                    if (file.isEmpty()) return null
                    i = end - 1
                }
                else -> {
                    word.append(c)
                    inWord = true
                }
            }
            i++
        }
        endWord()
        if (words.isNotEmpty()) commands.add(words)
        return commands
    }

    private fun commandReads(words: List<String>, depth: Int): Boolean {
        val first = words.first()
        // An assignment, or a program run with its environment changed.
        if ('=' in first) return false
        val args = words.drop(1)
        val name = when {
            first.startsWith("/etc/init.d/") -> return args.size == 1 && args[0] in INIT_READS
            SYSTEM_DIRS.any { first.startsWith(it) } -> first.substringAfterLast('/')
            '/' in first -> return false
            else -> first
        }
        return when (name) {
            in READERS -> true
            "service" -> args.size == 2 && args[1] in INIT_READS
            "watch" -> watched(args)?.let { lineReads(it, depth + 1) } ?: false
            "date" -> dateReads(args)
            "hostname" -> args.all { it in setOf("-s", "-i", "-d", "-f") }
            "dmesg" -> args.isEmpty()
            "logread" -> logreadReads(args)
            "uci" -> uciReads(args)
            "wg" -> args.isEmpty() || args.first() in setOf("show", "showconf")
            "wifi" -> args == listOf("status")
            "iwinfo" -> "scan" !in args
            "ip" -> ipReads(args)
            "nft" -> nftReads(args)
            "apk" -> args.firstOrNull() in setOf("info", "list", "search", "policy", "stats")
            "opkg" -> args.firstOrNull() in setOf(
                "list", "list-installed", "list-upgradable", "info", "status", "files", "search",
                "find", "whatdepends", "whatprovides", "depends",
            )
            else -> false
        }
    }

    /** The command `watch` runs (through `sh -c`, so it is parsed again), or null. */
    private fun watched(args: List<String>): String? {
        var i = 0
        while (i < args.size && args[i].startsWith("-")) {
            val flag = args[i]
            when {
                flag == "-n" -> i += 2
                flag == "-t" || flag.matches(Regex("-n[0-9.]+")) -> i++
                else -> return null
            }
        }
        return if (i < args.size) args.drop(i).joinToString(" ") else null
    }

    /** `date` prints unless it is handed a time: `-s`, `--set`, or a bare MMDDhhmm. */
    private fun dateReads(args: List<String>): Boolean {
        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                a.startsWith("+") -> Unit
                a in setOf("-u", "-R", "--utc") || a.matches(Regex("-I\\w*")) -> Unit
                a in setOf("-d", "-r", "-D") -> i++
                else -> return false
            }
            i++
        }
        return true
    }

    /** OpenWrt's logread reads, unless it streams to a server or writes a file (-r, -F, -p). */
    private fun logreadReads(args: List<String>): Boolean {
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "-f", "-t" -> i++
                "-l", "-e", "-z", "-Z", "-s" -> i += 2
                else -> return false
            }
        }
        return true
    }

    /** uci's own options (`-q`, `-P /var/state`) and then one of its read commands. */
    private fun uciReads(args: List<String>): Boolean {
        var i = 0
        while (i < args.size && args[i].startsWith("-")) {
            val flag = args[i]
            when {
                flag.length != 2 -> return false
                flag[1] in "cdfpPt" -> i += 2
                flag[1] in "mnNqsSX" -> i++
                else -> return false
            }
        }
        return args.getOrNull(i) in setOf("show", "get", "changes", "export")
    }

    private val IP_FLAGS = setOf(
        "-4", "-6", "-0", "-s", "-d", "-o", "-r", "-h", "-c", "-j", "-p", "-br", "-brief",
        "-stats", "-statistics", "-details", "-oneline", "-resolve", "-human", "-color", "-json",
        "-pretty",
    )
    private val IP_VALUE_FLAGS = setOf("-f", "-family", "-n", "-netns")
    private val IP_OBJECTS = setOf(
        "a", "addr", "address", "r", "ro", "route", "l", "link", "n", "neigh", "neighbor",
        "neighbour", "ru", "rule", "m", "maddr", "maddress", "tu", "tunnel", "nt", "ntable",
    )
    /**
     * iproute2 takes a verb by its prefix, trying each object's verbs in a fixed order, so a
     * short form counts only if no verb that writes starts with it: a bare `s` is `set` for
     * `ip link`.
     */
    private val IP_READS = setOf("show", "sh", "list", "ls", "lst", "get", "g")

    /** `ip` reads when it shows or gets an object; any other verb (add, set, flush…) asks. */
    private fun ipReads(args: List<String>): Boolean {
        var i = 0
        while (i < args.size && args[i].startsWith("-")) {
            when (args[i]) {
                in IP_FLAGS -> i++
                in IP_VALUE_FLAGS -> i += 2
                else -> return false
            }
        }
        val obj = args.getOrNull(i) ?: return false
        if (obj == "monitor" || obj == "mon") return true
        if (obj !in IP_OBJECTS) return false
        val verb = args.getOrNull(i + 1) ?: return true
        return verb in IP_READS
    }

    private val NFT_FLAGS = setOf(
        "-a", "-n", "-s", "-j", "-t", "-T", "-S", "-N", "-y", "--handle", "--numeric",
        "--stateless", "--json", "--terse",
    )

    /** `nft list …` and `nft monitor` read; `-f`, add, delete, flush… ask. */
    private fun nftReads(args: List<String>): Boolean {
        val i = args.indexOfFirst { !it.startsWith("-") }
        if (i < 0 || args.take(i).any { it !in NFT_FLAGS }) return false
        return args[i] in setOf("list", "monitor", "describe")
    }
}
