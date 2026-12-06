package com.vivekkaushik.wrtpulse.text

import com.vivekkaushik.wrtpulse.R
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * The English the app would show, for JVM tests (#18). Local tests have the `R` ids but no
 * Resources, so this reads `src/main/res/values/` itself and formats the way
 * `Resources.getString` does. A store's message can then still be asserted word for word:
 *
 *     assertEquals("Failed: dnsmasq is still running.", store.act(...).text.en())
 *
 * Commands are never resolved through this: they are not resources.
 */
object TestStrings {

    private val valuesDir: File by lazy {
        listOf("src/main/res/values", "app/src/main/res/values").map(::File).firstOrNull { it.isDirectory }
            ?: error("no res/values from ${File(".").absolutePath}")
    }

    private class Values(val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>)

    private val values: Values by lazy {
        val strings = HashMap<String, String>()
        val plurals = HashMap<String, Map<String, String>>()
        val factory = DocumentBuilderFactory.newInstance()
        valuesDir.listFiles { f -> f.extension == "xml" }.orEmpty().forEach { file ->
            val root = factory.newDocumentBuilder().parse(file).documentElement
            val nodes = root.childNodes
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as? Element ?: continue
                val name = e.getAttribute("name")
                when (e.tagName) {
                    "string" -> strings[name] = unescape(e.textContent)
                    "plurals" -> {
                        val items = e.getElementsByTagName("item")
                        plurals[name] = (0 until items.length).associate {
                            val item = items.item(it) as Element
                            item.getAttribute("quantity") to unescape(item.textContent)
                        }
                    }
                }
            }
        }
        Values(strings, plurals)
    }

    private fun idName(holder: Class<*>, id: Int): String =
        holder.fields.firstOrNull { it.type == Int::class.javaPrimitiveType && it.getInt(null) == id }?.name
            ?: error("no ${holder.simpleName} resource with id $id")

    fun string(id: Int): String {
        val name = idName(R.string::class.java, id)
        return values.strings[name] ?: error("R.string.$name is not in res/values")
    }

    /** English plural rules: "one" for 1, "other" for everything else. */
    fun plural(id: Int, count: Int): String {
        val name = idName(R.plurals::class.java, id)
        val items = values.plurals[name] ?: error("R.plurals.$name is not in res/values")
        return (if (count == 1) items["one"] else null) ?: items.getValue("other")
    }

    fun resolve(text: UiText): String = when (text) {
        is UiText.Verbatim -> text.text
        is UiText.Res -> format(string(text.id), text.args)
        is UiText.Plural -> format(plural(text.id, text.count), text.args)
    }

    private fun format(pattern: String, args: List<Any>): String =
        if (args.isEmpty()) pattern
        else String.format(Locale.US, pattern, *args.map { if (it is UiText) resolve(it) else it }.toTypedArray())

    /**
     * aapt's rules for a string's text, the ones this app uses: a value in double quotes keeps
     * its spaces, otherwise runs of whitespace fold to one; `\'`, `\"`, `\n`, `\t`, `\\`, `\@`
     * and `\?` are escapes.
     */
    internal fun unescape(raw: String): String {
        val out = StringBuilder()
        var quoted = false
        var space = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                // \uXXXX, as aapt reads it: four hex digits, one character.
                c == '\\' && raw.getOrNull(i + 1) == 'u' && i + 6 <= raw.length &&
                    raw.substring(i + 2, i + 6).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' } -> {
                    out.append(raw.substring(i + 2, i + 6).toInt(16).toChar())
                    space = false
                    i += 6
                    continue
                }
                c == '\\' && i + 1 < raw.length -> {
                    out.append(
                        when (val n = raw[i + 1]) {
                            'n' -> '\n'
                            't' -> '\t'
                            else -> n
                        },
                    )
                    space = false
                    i += 2
                    continue
                }
                c == '"' -> quoted = !quoted
                !quoted && c.isWhitespace() -> {
                    // Folded to one space; none at the very start.
                    if (!space && out.isNotEmpty()) out.append(' ')
                    space = true
                    i++
                    continue
                }
                else -> out.append(c)
            }
            space = false
            i++
        }
        // A folded run at the very end goes too.
        if (space && out.endsWith(' ')) out.setLength(out.length - 1)
        return out.toString()
    }
}

/** The English for a message, the way the screen would show it. */
fun UiText.en(): String = TestStrings.resolve(this)

/** The English for a `@StringRes` id. */
fun Int.en(): String = TestStrings.string(this)
