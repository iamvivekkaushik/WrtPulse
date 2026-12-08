package com.vivekkaushik.wrtpulse.text

import android.content.Context
import com.vivekkaushik.wrtpulse.R
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The one way the app formats a date with a month or weekday name ("3 Dec", "Wed 3 Dec") for
 * its own sentences and screens (#18).
 *
 * Dates follow the language the app's strings are shown in, not the phone's locale as such:
 * a phone set to French shows English strings (no French translation yet), and its dates stay
 * English too, so a date never reads in another language than the sentence around it. Each
 * translation names its language and its patterns in resources (`dates_*` in strings.xml):
 * German writes "3. Dez." where English writes "3 Dec".
 *
 * [follow] reads them; the app calls it at start and on every configuration change. Until then,
 * and in JVM tests, the English below applies, so a test reads the same on any build machine.
 */
object TextDates {

    /** The patterns of one language, compiled. */
    private class Formats(
        val locale: Locale,
        dayMonth: String,
        dayMonthYear: String,
        weekdayDayMonth: String,
    ) {
        val dayMonth: DateTimeFormatter = DateTimeFormatter.ofPattern(dayMonth, locale)
        val dayMonthYear: DateTimeFormatter = DateTimeFormatter.ofPattern(dayMonthYear, locale)
        val weekdayDayMonth: DateTimeFormatter = DateTimeFormatter.ofPattern(weekdayDayMonth, locale)
        val weekday: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE", locale) // i18n-keep: a date pattern
        val dayMonthYearTime: DateTimeFormatter = DateTimeFormatter.ofPattern("$dayMonthYear · HH:mm", locale) // i18n-keep: a time pattern

        init {
            // A pattern a translation got wrong ("HH" in a date, an unknown letter) fails here,
            // where [use] can fall back, and not later in the middle of drawing a screen.
            val sample = LocalDate.of(2026, 12, 3)
            listOf(this.dayMonth, this.dayMonthYear, this.weekdayDayMonth, weekday).forEach { it.format(sample) }
        }
    }

    private val ENGLISH = Formats(Locale.ENGLISH, "d MMM", "d MMM yyyy", "EEE d MMM") // i18n-keep-all: date patterns

    @Volatile
    private var formats: Formats = ENGLISH

    /**
     * The strings' language: for upper-casing month and weekday names, and for a number the
     * app formats itself inside its text ("326,661" in English, "326.661" in German).
     */
    val locale: Locale get() = formats.locale

    /** "3 Dec" */
    val dayMonth: DateTimeFormatter get() = formats.dayMonth

    /** "3 Dec 2026" */
    val dayMonthYear: DateTimeFormatter get() = formats.dayMonthYear

    /** "Thu 3 Dec" */
    val weekdayDayMonth: DateTimeFormatter get() = formats.weekdayDayMonth

    /** "Thu" */
    val weekday: DateTimeFormatter get() = formats.weekday

    /** "3 Dec 2026 · 21:07" */
    val dayMonthYearTime: DateTimeFormatter get() = formats.dayMonthYearTime

    /** Take the language and patterns of the strings [context] shows. */
    fun follow(context: Context) {
        val res = context.resources
        use(
            res.getString(R.string.dates_locale),
            res.getString(R.string.dates_day_month),
            res.getString(R.string.dates_day_month_year),
            res.getString(R.string.dates_weekday_day_month),
        )
    }

    /**
     * Switch to a language tag and its three patterns. Returns false, and switches to English,
     * when the tag or a pattern can't be used: a broken translation costs its dates, never a crash.
     */
    internal fun use(tag: String, dayMonth: String, dayMonthYear: String, weekdayDayMonth: String): Boolean {
        val next = runCatching {
            val locale = Locale.forLanguageTag(tag.trim())
            require(locale.language.isNotEmpty()) { "no language in \"$tag\"" }
            Formats(locale, dayMonth, dayMonthYear, weekdayDayMonth)
        }.getOrNull()
        formats = next ?: ENGLISH
        return next != null
    }

    /** Back to English, for tests. */
    internal fun reset() {
        formats = ENGLISH
    }
}
