package com.vivekkaushik.wrtpulse.text

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * No new English in the screens (#18). Every string literal with a letter in it, in the UI
 * sources ([SCOPE]), is a failure unless
 *  - its line carries `// i18n-keep: <why>` — a technical token that is the same in every
 *    language (`procd`, `START`, a uci key, a route, an animation label) — and no other
 *    literal that counts, or `// i18n-keep-all: <why>` when every literal on it is one, or
 *  - its file has a `// i18n-keep-file: <why>` comment line (icon path data), or
 *  - the file is in [ALLOWLIST] with exactly that many literals: a screen not converted yet.
 *
 * The allowlist only shrinks. Each batch of the sweep converted its files and deleted their
 * lines; a count that changes either way fails, so an unconverted screen can't gain English
 * and a converted one can't keep a stale entry. The sweep is done (#18): the file is empty.
 * On failure the message prints the allowlist as it should read.
 */
class HardcodedTextGuardTest {

    @Test
    fun `ui sources have no hard-coded user-facing text outside the allowlist`() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val root = File(src, PACKAGE)
        val found = scopeFiles(root).associate { file ->
            file.relativeTo(root).invariantSeparatorsPath to flagged(file.readText())
        }.filterValues { it.isNotEmpty() }

        val allowlist = allowlist()
        val problems = buildList {
            found.forEach { (path, literals) ->
                val allowed = allowlist[path]
                when {
                    allowed == null -> add(
                        "$path: ${literals.size} hard-coded literal(s), e.g. " +
                            literals.take(5).joinToString { "line ${it.first}: \"${it.second.trim()}\"" },
                    )
                    allowed != literals.size -> add("$path: allowlist says $allowed, found ${literals.size}")
                }
            }
            allowlist.keys.filter { it !in found }.forEach { add("$it: listed but has no literals left (or no longer exists): delete its line") }
        }
        if (problems.isNotEmpty()) {
            val expected = found.filterKeys { it in allowlist }.entries
                .sortedBy { it.key }.joinToString("\n") { "${it.value.size} ${it.key}" }
            fail(
                "Hard-coded UI text (#18). Move it to res/values/strings*.xml, or mark a technical " +
                    "token with // i18n-keep: <why>.\n" + problems.joinToString("\n") +
                    "\n\nThe allowlist ($ALLOWLIST) as it should read for the files already in it:\n$expected\n",
            )
        }
    }

    /**
     * Stores, ops and the transport are not scanned literal by literal (their leftovers are
     * commands, uci words and router-output patterns); what keeps English out of them is the
     * [UiText] type. This holds its two doors shut tree-wide: no sentence typed into
     * `verbatim(…)`, and none passed as an argument of a resource.
     */
    @Test
    fun `no English sentence enters a UiText as a literal, anywhere in the app`() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val root = File(src, PACKAGE)
        val found = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            proseIntoUiText(f.readText()).map { (line, text) -> "${f.relativeTo(root).invariantSeparatorsPath}:$line: \"${text.trim()}\"" }
        }.toList()
        if (found.isNotEmpty()) {
            fail("English written into a UiText (#18): give it a resource.\n" + found.joinToString("\n"))
        }
    }

    @Test
    fun `a sentence passed to verbatim or as a resource argument is caught, a token is not`() {
        val src = """
            UiText.verbatim("Couldn't reach the router")
            UiText.verbatim("WAN")
            UiText.verbatim("${'$'}it dBm")
            UiText.res(R.string.x, "dmesg", UiText.res(R.string.y, "the link dropped"))
            UiText.plural(R.plurals.z, n, n, "sqm.${'$'}section")
            UiText.verbatim("server") // a dnsmasq option
            UiText.res(R.string.x, "kept as is") // i18n-keep: a test
        """.trimIndent()
        assertEquals(
            listOf("Couldn't reach the router", "the link dropped"),
            proseIntoUiText(src).map { it.second },
        )
    }

    @Test
    fun `a keep marker covers one literal on its own line, and only a leading comment exempts a file`() {
        val src = """
            MonoTag("PROCD") // i18n-keep: OpenWrt's word
            Text("Stopped" + " START") // i18n-keep: START value
            Text("i18n-keep: not a marker")
            // unlike WrtIcons (i18n-keep-file), this screen has text
            val bands = mapOf("2g" to "2.4 GHz", "5g" to "5 GHz") // i18n-keep-all: band names
        """.trimIndent()
        assertEquals(listOf("Stopped", "START", "i18n-keep: not a marker"), flagged(src).map { it.second.trim() })
        assertEquals(emptyList<Pair<Int, String>>(), flagged("// i18n-keep-file: path data\nval p = \"M0 0h24\""))
    }

    @Test
    fun `the lexer finds the text in templates and skips code, comments and chars`() {
        val src = """
            // "a comment"
            /* "block /* nested */ comment" */
            val c = '"'
            Text("Hello ${'$'}name")
            Text("${'$'}{if (x) "Yes" else "No"} · ${'$'}n")
            Text("${'$'}a/${'$'}b")
            MonoTag("PROCD") // i18n-keep: OpenWrt's word
            val raw = ${"\"\"\""}Multi line${"\"\"\""}
        """.trimIndent()
        assertEquals(
            listOf("Hello", "Yes", "No", "Multi line"),
            flagged(src).map { it.second.trim() },
        )
    }

    companion object {
        private const val PACKAGE = "com/vivekkaushik/wrtpulse"
        private const val ALLOWLIST = "src/test/resources/i18n-allowlist.txt"

        /** The user-facing sources: screens, widget, tile, the activity, the alert notifications. */
        private val SCOPE = listOf("ui/", "widget/", "tile/", "MainActivity.kt", "data/AlertNotifier.kt")

        private fun scopeFiles(root: File): List<File> =
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.filter { f ->
                val rel = f.relativeTo(root).invariantSeparatorsPath
                SCOPE.any { rel == it || (it.endsWith("/") && rel.startsWith(it)) }
            }.toList()

        private fun allowlist(): Map<String, Int> {
            val file = listOf(File(ALLOWLIST), File("app/$ALLOWLIST")).first { it.isFile }
            return file.readLines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.associate { line ->
                val (count, path) = line.split(Regex("\\s+"), limit = 2)
                path to count.toInt()
            }
        }

        /**
         * (line, constant text) of every literal that counts, in source order. A file is exempt
         * only by a comment line of its own that starts `// i18n-keep-file:`. A line marker
         * `// i18n-keep:` covers one literal, so a marked line with two that count is flagged
         * whole; a line that is all tokens (a map, a list of uci values) says so with
         * `// i18n-keep-all:`, and then covers every literal on it.
         */
        fun flagged(source: String): List<Pair<Int, String>> {
            val lines = source.lines()
            if (lines.any { it.trimStart().startsWith("// i18n-keep-file:") }) return emptyList()
            val counted = KotlinLiterals(source).all().filter { (line, text) ->
                text.any { it.isLetter() } && !lines[line - 1].trimStart().startsWith("@")
            }
            val perLine = counted.groupingBy { it.first }.eachCount()
            return counted.filter { (line, _) ->
                val l = lines[line - 1]
                !(marked(l, "// i18n-keep-all:") || (marked(l, "// i18n-keep:") && perLine.getValue(line) == 1))
            }
        }

        /** The line's own comment is [marker] (not the words inside a string). */
        private fun marked(line: String, marker: String): Boolean {
            val at = line.indexOf(marker)
            // Outside a string: an even number of unescaped quotes before it.
            return at >= 0 && Regex("""(?<!\\)"""").findAll(line.substring(0, at)).count() % 2 == 0
        }

        private fun keepMarked(line: String): Boolean = marked(line, "// i18n-keep:") || marked(line, "// i18n-keep-all:")

        /**
         * Literals that put English into a [UiText] from outside the resources: the argument of
         * `verbatim(`, or an argument of `UiText.res(` / `UiText.plural(`, whose constant text
         * reads as prose (a word followed by a lower-case word). Tokens pass: "WAN", "dBm",
         * "server", "sqm.$section". (line, text) in source order.
         */
        fun proseIntoUiText(source: String): List<Pair<Int, String>> {
            val lexed = KotlinLiterals(source)
            val literals = lexed.all()
            val spans = lexed.spans()
            val lines = source.lines()
            val inCall = mutableSetOf<Int>()
            Regex("""\bverbatim\(\s*"""").findAll(source).forEach { m -> inCall += m.range.last }
            Regex("""\bUiText\.(?:res|plural)\(""").findAll(source).forEach { m ->
                var i = m.range.last + 1
                var depth = 1
                while (i < source.length && depth > 0) {
                    val span = spans.firstOrNull { it.first == i }
                    when {
                        span != null -> { inCall += i; i = span.last + 1 }
                        source[i] == '(' -> { depth++; i++ }
                        source[i] == ')' -> { depth--; i++ }
                        else -> i++
                    }
                }
            }
            return literals.indices.filter { spans[it].first in inCall }.map { literals[it] }
                .filter { (line, text) -> PROSE.containsMatchIn(text) && !keepMarked(lines[line - 1]) }
        }

        private val PROSE = Regex("""\p{L}{2,}[ ,;:]+\p{Ll}{2,}""")
    }
}

/**
 * Just enough of a Kotlin lexer to find string literals: comments (nested), char literals,
 * plain and raw strings, and `${…}` templates with literals of their own inside. The text of a
 * literal is its constant part — templates and escapes become a space.
 */
private class KotlinLiterals(private val src: String) {
    private val out = mutableListOf<Pair<Int, String>>()
    private val ranges = mutableListOf<IntRange>()
    private var i = 0
    private var lexed = false

    /** (line, constant text) of every literal, nested ones included, in source order. */
    fun all(): List<Pair<Int, String>> = order().map { out[it] }

    /** Where each literal of [all] sits in the source, quotes included, in the same order. */
    fun spans(): List<IntRange> = order().map { ranges[it] }

    private fun order(): List<Int> {
        if (!lexed) { code(stopAtBrace = false); lexed = true }
        return out.indices.sortedWith(compareBy({ out[it].first }, { ranges[it].first }))
    }

    private val newlines = src.indices.filter { src[it] == '\n' }

    private fun line(at: Int): Int = 1 + newlines.binarySearch(at).let { if (it < 0) -it - 1 else it }

    private fun code(stopAtBrace: Boolean) {
        var depth = 0
        while (i < src.length) {
            when {
                src.startsWith("//", i) -> i = src.indexOf('\n', i).let { if (it < 0) src.length else it }
                src.startsWith("/*", i) -> {
                    var d = 0
                    do {
                        when {
                            src.startsWith("/*", i) -> { d++; i += 2 }
                            src.startsWith("*/", i) -> { d--; i += 2 }
                            else -> i++
                        }
                    } while (d > 0 && i < src.length)
                }
                src.startsWith("\"\"\"", i) -> string(raw = true)
                src[i] == '"' -> string(raw = false)
                src[i] == '\'' -> i = if (i + 1 < src.length && src[i + 1] == '\\') src.indexOf('\'', i + 3) + 1 else i + 3
                stopAtBrace && src[i] == '{' -> { depth++; i++ }
                stopAtBrace && src[i] == '}' -> { i++; if (depth-- == 0) return }
                else -> i++
            }
        }
    }

    private fun string(raw: Boolean) {
        val start = i
        i += if (raw) 3 else 1
        val text = StringBuilder()
        while (i < src.length) {
            val c = src[i]
            when {
                raw && src.startsWith("\"\"\"", i) -> {
                    i += 3
                    while (i < src.length && src[i] == '"') i++
                    break
                }
                !raw && c == '"' -> { i++; break }
                !raw && c == '\\' -> { i += if (src.getOrNull(i + 1) == 'u') 6 else 2; text.append(' ') }
                c == '$' && src.getOrNull(i + 1) == '{' -> { i += 2; code(stopAtBrace = true); text.append(' ') }
                c == '$' && src.getOrNull(i + 1)?.let { it.isLetter() || it == '_' } == true -> {
                    i++
                    while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                    text.append(' ')
                }
                else -> { text.append(c); i++ }
            }
        }
        out += line(start) to text.toString()
        ranges += start until i
    }
}
