package com.vivekkaushik.wrtpulse.text

import java.io.File
import java.time.LocalDate
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Every translation against the English it came from (#18). A translation arrives as a
 * values-<lang>/ folder (Weblate opens a pull request with it); this keeps one from breaking a
 * screen at runtime, where `String.format` throws on a placeholder that isn't there.
 *
 * - Each translated name exists in English, in the file of the same name, with the same kind
 *   (string or plurals): Weblate maps one file to one component.
 * - Placeholders (%1$s, %2$d, %%) are the same set, in any order, in every string and plural item.
 *   A plural item may also carry the English "other" item's set where English "one" leaves the
 *   number out: Russian "one" is also 21, 31, …, so it needs the number.
 * - Text in `backticks` (a command, a path) is copied, not translated.
 * - A plural has its "other" item, and only quantities Android knows.
 * - A language listed in [COMPLETE] has every string; others may be partial, and Android shows
 *   English for what they lack.
 * - Its date patterns (`dates_*`) are ones [TextDates] can use.
 */
class TranslationParityTest {

    /** Languages the Play listing calls translated: nothing may be missing. */
    private val COMPLETE = setOf("de", "es", "pt-rBR", "ru", "zh-rCN", "in", "it")

    private val res: File by lazy {
        listOf("src/main/res", "app/src/main/res").map(::File).firstOrNull { it.isDirectory }
            ?: error("no res from ${File(".").absolutePath}")
    }

    private class Item(val file: String, val kind: String, val formatted: Boolean, val texts: Map<String, String>)

    private fun read(dir: File): Map<String, Item> {
        val factory = DocumentBuilderFactory.newInstance()
        val out = LinkedHashMap<String, Item>()
        dir.listFiles { f -> f.extension == "xml" }.orEmpty().sortedBy { it.name }.forEach { file ->
            val root = factory.newDocumentBuilder().parse(file).documentElement
            val nodes = root.childNodes
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as? Element ?: continue
                if (e.getAttribute("translatable") == "false") continue
                val name = e.getAttribute("name")
                val formatted = e.getAttribute("formatted") != "false"
                val item = when (e.tagName) {
                    "string" -> Item(file.name, "string", formatted, mapOf("" to e.textContent))
                    "plurals" -> {
                        val items = e.getElementsByTagName("item")
                        Item(
                            file.name, "plurals", formatted,
                            (0 until items.length).associate {
                                val q = items.item(it) as Element
                                q.getAttribute("quantity") to q.textContent
                            },
                        )
                    }
                    else -> continue
                }
                check(out.put(name, item) == null) { "${dir.name}: $name is defined twice" }
            }
        }
        return out
    }

    private val english by lazy { read(File(res, "values")) }

    /** values-de, values-pt-rBR, …: every values-* folder with string files in it. */
    private val translations: Map<String, Map<String, Item>> by lazy {
        res.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") && File(it, "strings.xml").isFile }
            .sortedBy { it.name }
            .associate { it.name.removePrefix("values-") to read(it) }
    }

    private val placeholder = Regex("""%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[sdfxXc%]""")
    private val backticks = Regex("`[^`]*`")

    /** What [this] finds in [text], in a fixed order: the multiset to compare. */
    private fun Regex.bag(text: String) = findAll(text).map { it.value }.sorted().toList()

    @After
    fun englishDates() = TextDates.reset()

    @Test
    fun `there is at least the German translation`() {
        assertTrue(translations.keys.toString(), "de" in translations)
    }

    @Test
    fun `every translated string matches its English in name, file, placeholders and commands`() {
        val problems = mutableListOf<String>()
        translations.forEach { (lang, items) ->
            items.forEach { (name, item) ->
                val en = english[name]
                when {
                    en == null -> problems += "$lang: $name is not in English"
                    en.file != item.file -> problems += "$lang: $name is in ${item.file}, English has it in ${en.file}"
                    en.kind != item.kind -> problems += "$lang: $name is ${item.kind}, English ${en.kind}"
                    en.formatted != item.formatted -> problems += "$lang: $name formatted=${item.formatted}, English ${en.formatted}"
                    else -> {
                        val enText = en.texts.values.first()
                        if (item.kind == "plurals") {
                            if ("other" !in item.texts) problems += "$lang: $name has no \"other\" item"
                            val unknown = item.texts.keys - setOf("zero", "one", "two", "few", "many", "other")
                            if (unknown.isNotEmpty()) problems += "$lang: $name has quantities $unknown"
                        }
                        item.texts.forEach { (quantity, text) ->
                            val where = if (quantity.isEmpty()) name else "$name[$quantity]"
                            // The English item of that quantity, else "other", which stands for the
                            // quantities English lacks (few, many). Either may match: a "one" item
                            // that must show its number takes "other"'s placeholders.
                            val sources = listOfNotNull(en.texts[quantity], en.texts["other"]).ifEmpty { listOf(enText) }
                            val source = sources.first()
                            if (en.formatted && sources.none { placeholder.bag(it) == placeholder.bag(text) })
                                problems += "$lang: $where placeholders differ from \"$source\""
                            if (sources.none { backticks.bag(it) == backticks.bag(text) })
                                problems += "$lang: $where changes text in `backticks` from \"$source\""
                            if (text.isBlank()) problems += "$lang: $where is empty"
                        }
                    }
                }
            }
        }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    @Test
    fun `a complete translation has every string`() {
        COMPLETE.forEach { lang ->
            val items = translations[lang] ?: error("no values-$lang")
            val missing = english.keys - items.keys
            assertEquals("values-$lang lacks: ${missing.take(50)}", 0, missing.size)
        }
    }

    /**
     * A string as `getString` returns it: the XML keeps aapt's escapes, so a date pattern's
     * quoted literal is written `\'de\'` in the file and reaches [TextDates] as `'de'`.
     */
    private fun unescaped(text: String) = Regex("""\\(.)""").replace(text) { it.groupValues[1] }

    /** [name]'s text in [items] as the app reads it, or null when the translation lacks it. */
    private fun dateString(items: Map<String, Item>, name: String) = items[name]?.texts?.values?.single()?.let(::unescaped)

    @Test
    fun `every translation's date patterns work`() {
        translations.forEach { (lang, items) ->
            val tag = dateString(items, "dates_locale") ?: return@forEach
            val ok = TextDates.use(
                tag,
                dateString(items, "dates_day_month") ?: "d MMM",
                dateString(items, "dates_day_month_year") ?: "d MMM yyyy",
                dateString(items, "dates_weekday_day_month") ?: "EEE d MMM",
            )
            assertTrue("values-$lang: a dates_* pattern or the tag \"$tag\" can't be used", ok)
            // The folder goes through Locale too: Android keeps Indonesian's folder at its old
            // code (values-in), which Java reads as "id", the code dates_locale uses.
            val folder = Locale.forLanguageTag(lang.substringBefore("-r")).language
            assertEquals("values-$lang: dates_locale", folder, TextDates.locale.language)
        }
    }

    /** Loads [lang]'s dates_* strings into [TextDates]. */
    private fun useDatesOf(lang: String) {
        val items = translations.getValue(lang)
        fun value(name: String) = dateString(items, name) ?: error("values-$lang lacks $name")
        TextDates.use(value("dates_locale"), value("dates_day_month"), value("dates_day_month_year"), value("dates_weekday_day_month"))
    }

    @Test
    fun `German dates read as German`() {
        useDatesOf("de")
        val day = LocalDate.of(2026, 12, 3)
        assertEquals("3. Dez.", TextDates.dayMonth.format(day))
        assertEquals("3. Dez. 2026", TextDates.dayMonthYear.format(day))
        assertEquals("Do., 3. Dez.", TextDates.weekdayDayMonth.format(day))
    }

    @Test
    fun `Spanish dates read as Spanish`() {
        useDatesOf("es")
        val day = LocalDate.of(2026, 12, 3)
        assertEquals("3 dic", TextDates.dayMonth.format(day))
        assertEquals("3 dic 2026", TextDates.dayMonthYear.format(day))
        assertEquals("jue, 3 dic", TextDates.weekdayDayMonth.format(day))
    }

    @Test
    fun `Brazilian dates read as Brazilian, quoted words and all`() {
        useDatesOf("pt-rBR")
        val day = LocalDate.of(2026, 12, 3)
        assertEquals("3 de dez.", TextDates.dayMonth.format(day))
        assertEquals("3 de dez. de 2026", TextDates.dayMonthYear.format(day))
        assertEquals("qui., 3 de dez.", TextDates.weekdayDayMonth.format(day))
    }

    @Test
    fun `Russian dates read as Russian, with the year's quoted г`() {
        useDatesOf("ru")
        val day = LocalDate.of(2026, 12, 3)
        assertEquals("3 дек.", TextDates.dayMonth.format(day))
        assertEquals("3 дек. 2026 г.", TextDates.dayMonthYear.format(day))
        assertEquals("чт, 3 дек.", TextDates.weekdayDayMonth.format(day))
    }

    @Test
    fun `Chinese dates read as Chinese, 年月日 needing no quotes`() {
        useDatesOf("zh-rCN")
        val day = LocalDate.of(2026, 12, 3)
        assertEquals("12月3日", TextDates.dayMonth.format(day))
        assertEquals("2026年12月3日", TextDates.dayMonthYear.format(day))
        assertEquals("12月3日 周四", TextDates.weekdayDayMonth.format(day))
    }

    @Test
    fun `Indonesian dates read as Indonesian, from the values-in folder`() {
        useDatesOf("in")
        val day = LocalDate.of(2026, 12, 3)
        assertEquals("3 Des", TextDates.dayMonth.format(day))
        assertEquals("3 Des 2026", TextDates.dayMonthYear.format(day))
        assertEquals("Kam, 3 Des", TextDates.weekdayDayMonth.format(day))
    }

    @Test
    fun `Italian dates read as Italian, months and days in lower case`() {
        useDatesOf("it")
        val day = LocalDate.of(2026, 12, 3)
        assertEquals("3 dic", TextDates.dayMonth.format(day))
        assertEquals("3 dic 2026", TextDates.dayMonthYear.format(day))
        assertEquals("gio 3 dic", TextDates.weekdayDayMonth.format(day))
    }

    @Test
    fun `a broken pattern falls back to English instead of throwing`() {
        assertEquals(false, TextDates.use("de", "d. MMM HH", "d. MMM yyyy", "EEE, d. MMM"))
        assertEquals("3 Dec", TextDates.dayMonth.format(LocalDate.of(2026, 12, 3)))
        assertEquals(false, TextDates.use("", "d MMM", "d MMM yyyy", "EEE d MMM"))
        assertEquals("en", TextDates.locale.language)
    }
}
