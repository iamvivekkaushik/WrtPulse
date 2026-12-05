package com.vivekkaushik.wrtpulse.ui.theme

import android.content.SharedPreferences
import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import android.content.res.Configuration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/** The Theme row under System › Router · App. [key] is what the prefs store; [label] the chip. */
enum class ThemeChoice(val key: String, @param:StringRes val label: Int) {
    System("system", R.string.system_theme_chip_system), // i18n-keep: a prefs value
    Light("light", R.string.system_theme_chip_light), // i18n-keep: a prefs value
    Dark("dark", R.string.system_theme_chip_dark); // i18n-keep: a prefs value

    /** Whether this choice paints the dark palette while the phone is ([systemDark]) or isn't. */
    fun isDark(systemDark: Boolean): Boolean = when (this) {
        System -> systemDark
        Light -> false
        Dark -> true
    }

    companion object {
        /** Nothing saved yet, or a value this version doesn't know, follows the phone. */
        fun fromKey(key: String?): ThemeChoice = entries.firstOrNull { it.key == key } ?: System
    }
}

/**
 * Which palette is painting. Both inputs are snapshot state, so changing either one
 * recomposes and redraws whatever read a colour, in place: no `recreate()`, no
 * `AppCompatDelegate.setDefaultNightMode`, so the activity, its composition and the live
 * SSH session all stay as they are.
 *
 * [systemDark] is the phone's dark-mode bit, the one `isSystemInDarkTheme()` reads. The
 * activity sets it before its first frame and again from `onConfigurationChanged`: the
 * manifest lists `uiMode` in configChanges, so a dark-mode flip is delivered there instead
 * of recreating the activity.
 */
object WrtTheme {
    var choice: ThemeChoice by mutableStateOf(ThemeChoice.System)
    var systemDark: Boolean by mutableStateOf(true)

    val isDark: Boolean get() = choice.isDark(systemDark)
    val palette: WrtPalette get() = if (isDark) WrtPalette.Dark else WrtPalette.Light
}

/** The Theme setting, kept in the app's own prefs beside the biometric gate. Default System. */
object ThemePrefs {
    const val KEY = "theme" // i18n-keep: a prefs key

    fun load(prefs: SharedPreferences): ThemeChoice = ThemeChoice.fromKey(prefs.getString(KEY, null))

    fun save(prefs: SharedPreferences, choice: ThemeChoice) {
        prefs.edit { putString(KEY, choice.key) }
    }
}

/** The night bit of a [Configuration.uiMode]: whether the phone itself is in dark mode. */
fun isNightMode(uiMode: Int): Boolean =
    (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
