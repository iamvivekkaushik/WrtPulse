package com.vivekkaushik.wrtpulse.text

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * No new English in the screens (#18). Every string literal with a letter in it, in the UI
 * sources ([SCOPE]), is a failure unless
 *  - its line carries `// i18n-keep: <why>` — a technical token that is the same in every
 *    language (`procd`, `START`, a uci key, a route, an animation label), or
 *  - its file says `i18n-keep-file` (icon path data), or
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

        /** The user-facing sources: screens, widget, the activity, the alert notifications. */
        private val SCOPE = listOf("ui/", "widget/", "MainActivity.kt", "data/AlertNotifier.kt")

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

        /** (line, constant text) of every literal that counts, in source order. */
        fun flagged(source: String): List<Pair<Int, String>> {
            if ("i18n-keep-file" in source) return emptyList()
            val lines = source.lines()
            return KotlinLiterals(source).all().filter { (line, text) ->
                text.any { it.isLetter() } &&
                    "i18n-keep" !in lines[line - 1] &&
                    !lines[line - 1].trimStart().startsWith("@")
            }
        }
    }
}

/**
 * Just enough of a Kotlin lexer to find string literals: comments (nested), char literals,
 * plain and raw strings, and `${…}` templates with literals of their own inside. The text of a
 * literal is its constant part — templates and escapes become a space.
 */
private class KotlinLiterals(private val src: String) {
    private val out = mutableListOf<Pair<Int, String>>()
    private var i = 0

    fun all(): List<Pair<Int, String>> {
        code(stopAtBrace = false)
        return out.sortedBy { it.first }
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
    }
}
