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
     * Longest command a snippet may carry, in bytes. OpenWrt builds busybox with a 512-byte
     * line editor (FEATURE_EDITING_MAX_LEN), and lineedit.c drops every key typed past 510 of
     * them; held to run, a longer snippet would press Enter on a command cut short. A letter
     * outside ASCII takes 2 to 4 bytes.
     */
    const val MAX_COMMAND = 500

    /** Whether [command] is past [MAX_COMMAND] bytes as UTF-8, spaces at either end aside. */
    fun tooLong(command: String): Boolean = command.trim().toByteArray(Charsets.UTF_8).size > MAX_COMMAND

    /**
     * A command as a snippet keeps it: [oneLine], with the spaces at the start dropped and any
     * at the end kept as one. A snippet saved as `ping -c 4 ` is meant to be finished by hand,
     * so a tap leaves the cursor after its space.
     */
    fun insertable(command: String): String {
        val line = oneLine(command).trimStart()
        val core = line.trimEnd()
        return if (core.isNotEmpty() && core.length < line.length) "$core " else core
    }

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
        tooLong(command) ->
            "$MAX_COMMAND bytes at most: the router's shell cuts a longer line short. A letter " +
                "outside ASCII counts 2 to 4."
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

    /**
     * What a tap types: the command alone, never an Enter, with a trailing space kept for what
     * is typed next (see [SnippetText.insertable]). Null when there is nothing to type.
     */
    fun insert(command: String): String? = SnippetText.insertable(command).ifEmpty { null }

    /**
     * What a hold types: clear the line, the command, Enter. Without the clear, text already
     * at the prompt would run glued to the front of the snippet.
     */
    fun run(command: String): String? =
        SnippetText.oneLine(command).trim().ifEmpty { null }?.let { CLEAR_LINE + it + "\r" }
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
        // A snippet may end in a space kept for the tap; a recent never does.
        val saved = yours.mapTo(HashSet()) { it.command.trim() }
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
 * a subshell or a quote left open all ask, and so does anything on the line it can't read the
 * way the shell will. A mistake here costs a tap, never a change.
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
     * What running [command] costs, for the ones worth hearing before Run: a reboot, the
     * restarts that drop the network, and a WireGuard key printed on screen. Every command in
     * the line counts, and the worst is the one told. A line [split] turns away (a redirect
     * into a file, a substitution) asks anyway; its commands are then found by the rougher
     * [looseSplit]. Null for the rest, where the question says the general thing.
     */
    fun cost(command: String): String? {
        val line = SnippetText.oneLine(command).trim()
        val costs = split(line)?.mapNotNull { costOf(it) }
            // What wg prints may go to a file on such a line, so no key is said to show.
            ?: looseSplit(line).mapNotNull { costOf(it) }.filter { it != Cost.WireguardKey }
        return costs.minOrNull()?.text
    }

    /** What a command costs, worst first. */
    private enum class Cost(val text: String) {
        Reboot("The router restarts. Everything on it drops for a minute or two, and this session ends."),
        WifiDown(
            "Wi-Fi on the router stays off until it's brought back up. Devices on Wi-Fi lose " +
                "the network, this phone too if it's on Wi-Fi."
        ),
        Network(
            "The router's network restarts. Every device on it drops for a few seconds, this " +
                "phone too, and this terminal may lose its connection."
        ),
        Wifi(
            "Every Wi-Fi network on the router restarts. Devices on Wi-Fi drop for a few " +
                "seconds, this phone too if it's on Wi-Fi, and this terminal may lose its connection."
        ),
        Dnsmasq("DNS and DHCP pause while dnsmasq restarts: lookups on the network fail for a moment."),
        WireguardKey(
            "It prints a WireGuard private key on screen, where anyone who can see this phone " +
                "can read it."
        ),
    }

    private val RESTARTS = setOf("restart", "reload")

    private fun costOf(words: List<String>): Cost? {
        val path = words.first()
        val name = path.substringAfterLast('/')
        val args = words.drop(1)
        // An init script's action, run by its path or through `service`.
        val (script, action) = when {
            path.startsWith("/etc/init.d/") -> name to args.firstOrNull()
            name == "service" -> args.getOrNull(0) to args.getOrNull(1)
            else -> null to null
        }
        return when {
            name == "reboot" -> Cost.Reboot
            name == "wifi" && args.firstOrNull() == "down" -> Cost.WifiDown
            name == "wifi" && args.firstOrNull() in setOf(null, "reload", "up", "reconf") -> Cost.Wifi
            script == "network" && action in RESTARTS -> Cost.Network
            script == "dnsmasq" && action in RESTARTS -> Cost.Dnsmasq
            name == "wg" && wgPrintsKey(args) -> Cost.WireguardKey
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
     * heredoc, a quote left open, a line ending on `|`, `||` or `&&` (the shell would wait for
     * the rest), or what this doesn't read the way the shell does: `$'…'`, a space that isn't
     * a plain one, a redirect target the shell would unquote or expand first, ten or more
     * digits right before a redirect (busybox's ash reads them one way or the other by
     * version) or right after `>&` (busybox 1.36 writes to a file named by a run too big for
     * an int). A `#` that starts a word ends the line, as in the shell.
     */
    internal fun split(line: String): List<List<String>>? {
        val commands = mutableListOf<List<String>>()
        var words = mutableListOf<String>()
        val word = StringBuilder()
        var inWord = false
        // Some of the word was quoted or escaped, so it is never a descriptor.
        var quoted = false
        // The line so far ends on |, || or &&, which need a command after them.
        var dangling = false
        fun endWord() {
            if (inWord) {
                words.add(word.toString())
                dangling = false
            }
            word.clear()
            inWord = false
            quoted = false
        }
        // An empty command between separators (";;", "| |", a leading "&&") isn't shell.
        fun endCommand(): Boolean {
            endWord()
            if (words.isEmpty()) return false
            commands.add(words)
            words = mutableListOf()
            return true
        }
        // A redirect's target: the next word, up to a space or an operator. Null when it holds
        // what the shell would unquote or expand first (a quote, a backslash, `$`, a backtick)
        // or a space that isn't a plain one: which file the shell opens can't be told then.
        fun target(from: Int): Pair<String, Int>? {
            var j = from
            while (j < line.length && line[j] == ' ') j++
            val start = j
            while (j < line.length && line[j] != ' ' && line[j] !in ";|&<>()") {
                if (line[j] in "'\"\\`\$" || line[j].isWhitespace()) return null
                j++
            }
            return line.substring(start, j) to j
        }
        // "2>" names a descriptor: unquoted digits right before the arrow are not a word. To
        // ash, digits are 0 to 9 only, and a run of them names a descriptor only up to 9 long
        // in busybox 1.36 (a longer one is an argument) but at any length in 1.37: false for
        // such a run, since no one reading of the line holds.
        fun dropDescriptor(): Boolean {
            if (inWord && !quoted && word.isNotEmpty() && word.all { it in '0'..'9' }) {
                if (word.length > 9) return false
                word.clear()
                inWord = false
            } else {
                endWord()
            }
            return true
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
                    quoted = true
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
                    quoted = true
                    i = j
                }
                c == '\\' -> {
                    if (i + 1 >= line.length) return null
                    word.append(line[i + 1])
                    inWord = true
                    quoted = true
                    i++
                }
                c == '`' || c == '(' || c == ')' -> return null
                // $(…) runs a command; $'…' quotes by rules of its own (\' doesn't close it).
                c == '$' && line.getOrNull(i + 1).let { it == '(' || it == '\'' } -> return null
                c == '#' && !inWord -> break
                c == ' ' -> endWord()
                // ash splits words at space, tab and newline only, and the line holds no tab
                // or newline by now: a no-break space is part of a word to ash.
                c.isWhitespace() -> return null
                c == ';' -> if (!endCommand()) return null
                c == '|' -> {
                    if (!endCommand()) return null
                    if (line.getOrNull(i + 1) == '|') i++
                    dangling = true
                }
                c == '&' -> when (line.getOrNull(i + 1)) {
                    // bash's &> is & then > to busybox ash; either way, not a line to vouch for.
                    '>' -> return null
                    '&' -> {
                        if (!endCommand()) return null
                        i++
                        dangling = true
                    }
                    else -> if (!endCommand()) return null
                }
                c == '>' -> {
                    if (!dropDescriptor()) return null
                    var j = i + 1
                    if (line.getOrNull(j) == '&') {
                        // 2>&1, >&2, >&-: onto another descriptor, or closing one. Any other
                        // word there is a file that both streams are written to, and so, to
                        // busybox 1.36's ash, is a digit run too big for an int (1.37 refuses
                        // the line). 1 to 9 digits always fit, so only those are vouched for.
                        val (fd, end) = target(j + 1) ?: return null
                        if (fd != "-" && (fd.length !in 1..9 || !fd.all { it in '0'..'9' })) return null
                        j = end
                    } else {
                        if (line.getOrNull(j) == '>' || line.getOrNull(j) == '|') j++
                        val (file, end) = target(j) ?: return null
                        if (file != "/dev/null") return null
                        j = end
                    }
                    i = j - 1
                }
                c == '<' -> {
                    // A heredoc, a process substitution or a read-write open: not vouched for.
                    if (line.getOrNull(i + 1)?.let { it in "<(>&" } == true) return null
                    if (!dropDescriptor()) return null
                    // Reading a file in is still reading.
                    val (file, end) = target(i + 1) ?: return null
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
        if (dangling) return null
        if (words.isNotEmpty()) commands.add(words)
        return commands
    }

    /**
     * [cost]'s reading of a line [split] turns away: its commands cut at `;`, `|`, `&`, a
     * bracket or a backtick outside quotes, each as its words, with redirects and their
     * targets left out. It reads no deeper than that and decides nothing, since such a line
     * asks anyway; it only finds what the question should warn of. Never an empty command.
     */
    private fun looseSplit(line: String): List<List<String>> {
        val commands = mutableListOf<List<String>>()
        var words = mutableListOf<String>()
        val word = StringBuilder()
        var inWord = false
        // The word being read is a redirect's target, not one of the command's.
        var target = false
        fun endWord() {
            if (inWord) {
                if (!target) words.add(word.toString())
                target = false
            }
            word.clear()
            inWord = false
        }
        fun endCommand() {
            endWord()
            target = false
            if (words.isNotEmpty()) commands.add(words)
            words = mutableListOf()
        }
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                // A quote left open runs to the end of the line.
                c == '\'' -> {
                    val close = line.indexOf('\'', i + 1).let { if (it < 0) line.length else it }
                    word.append(line, i + 1, close)
                    inWord = true
                    i = close
                }
                c == '"' -> {
                    var j = i + 1
                    while (j < line.length && line[j] != '"') {
                        if (line[j] == '\\' && j + 1 < line.length) j++
                        word.append(line[j])
                        j++
                    }
                    inWord = true
                    i = j
                }
                c == '\\' -> {
                    if (i + 1 < line.length) word.append(line[i + 1])
                    inWord = true
                    i++
                }
                c == '#' && !inWord -> break
                c == ' ' -> endWord()
                c in ";|&()`" -> endCommand()
                c == '>' || c == '<' -> {
                    // Digits right before the arrow name a descriptor; the word after it is
                    // where it reads or writes. Neither is one of the command's words.
                    if (inWord && word.all { it in '0'..'9' }) {
                        word.clear()
                        inWord = false
                    } else {
                        endWord()
                    }
                    while (line.getOrNull(i + 1)?.let { it in "<>&|" } == true) i++
                    target = true
                }
                else -> {
                    word.append(c)
                    inWord = true
                }
            }
            i++
        }
        endCommand()
        return commands
    }

    /** A program's or an init script's own name: no path, no glob, not `.` or `..`. */
    private val NAME = Regex("[A-Za-z0-9._-]+")

    private fun plainName(name: String) = NAME.matches(name) && name != "." && name != ".."

    private fun commandReads(words: List<String>, depth: Int): Boolean {
        val first = words.first()
        // An assignment, or a program run with its environment changed.
        if ('=' in first) return false
        val args = words.drop(1)
        // Named in full, a program counts only right inside its directory: `..` or a further
        // `/` could lead anywhere.
        val name = when {
            first.startsWith("/etc/init.d/") ->
                return plainName(first.removePrefix("/etc/init.d/")) && args.size == 1 && args[0] in INIT_READS
            '/' in first -> SYSTEM_DIRS.firstOrNull { first.startsWith(it) }
                ?.let { first.removePrefix(it) }
                ?.takeIf { plainName(it) }
                ?: return false
            else -> first
        }
        return when (name) {
            in READERS -> true
            // OpenWrt's service runs /etc/init.d/$1.
            "service" -> args.size == 2 && plainName(args[0]) && args[1] in INIT_READS
            "watch" -> watched(args)?.let { lineReads(it, depth + 1) } ?: false
            "date" -> dateReads(args)
            "hostname" -> args.all { it in setOf("-s", "-i", "-d", "-f") }
            "dmesg" -> args.isEmpty()
            "logread" -> logreadReads(args)
            "uci" -> uciReads(args)
            "wg" -> args.isEmpty() || (args.first() == "show" && !wgPrintsKey(args))
            "wifi" -> args == listOf("status")
            "iwinfo" -> args.isEmpty() || (args.size >= 2 && args.drop(1).all { it in IWINFO_READS })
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

    /** What `wg show` prints a key with: the private key, the preshared keys, or a dump of both. */
    private val WG_SECRETS = setOf("private-key", "preshared-keys", "dump")

    /**
     * `wg showconf`, or `wg show` asked for a private or preshared key. They only read, but
     * a hold asks before a secret goes on screen.
     */
    private fun wgPrintsKey(args: List<String>) =
        args.firstOrNull() == "showconf" || (args.firstOrNull() == "show" && args.any { it in WG_SECRETS })

    /**
     * iwinfo's reports on a device (`iwinfo wlan0 info`). iwinfo picks a command by its first
     * letter, so only these words exactly: `s` or `sc` would scan like `scan`.
     */
    private val IWINFO_READS = setOf("info", "assoclist", "txpowerlist", "freqlist", "countrylist", "htmodelist")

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
        // nft reads all its arguments as one script, where `;` ends a command (`list ruleset
        // \; flush ruleset` flushes too) and braces hold a block of them.
        if (args.any { arg -> arg.any { it in ";{}" } }) return false
        val i = args.indexOfFirst { !it.startsWith("-") }
        if (i < 0 || args.take(i).any { it !in NFT_FLAGS }) return false
        return args[i] in setOf("list", "monitor", "describe")
    }
}
