package com.vivekkaushik.wrtpulse.text

import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The one way the app formats a date with a month or weekday name ("3 Dec", "Wed 3 Dec") for
 * its own sentences and screens (#18). The locale is the language the strings ship in, English
 * so far, so a date never reads in another language than the sentence around it, and a test
 * reads the same on any build machine. Whether dates follow the phone's language once a
 * translation ships is the owner's call; it changes here, in one place.
 */
object TextDates {
    val LOCALE: Locale = Locale.ENGLISH

    fun pattern(pattern: String): DateTimeFormatter = DateTimeFormatter.ofPattern(pattern, LOCALE)
}
