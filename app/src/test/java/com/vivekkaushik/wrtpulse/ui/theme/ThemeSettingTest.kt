package com.vivekkaushik.wrtpulse.ui.theme

import android.content.SharedPreferences
import android.content.res.Configuration
import androidx.compose.ui.graphics.Color
import com.vivekkaushik.wrtpulse.data.Client
import com.vivekkaushik.wrtpulse.data.LogLine
import com.vivekkaushik.wrtpulse.data.LogTone
import com.vivekkaushik.wrtpulse.data.ansi256
import com.vivekkaushik.wrtpulse.data.highlightPrompt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ThemeSettingTest {
    private var savedChoice = ThemeChoice.System
    private var savedSystemDark = true

    // WrtTheme is process-wide; every test leaves it as it found it.
    @Before
    fun remember() {
        savedChoice = WrtTheme.choice
        savedSystemDark = WrtTheme.systemDark
    }

    @After
    fun restore() {
        WrtTheme.choice = savedChoice
        WrtTheme.systemDark = savedSystemDark
    }

    // ---------- System / Light / Dark ----------

    @Test
    fun `system follows the phone, light and dark do not`() {
        assertTrue(ThemeChoice.System.isDark(systemDark = true))
        assertFalse(ThemeChoice.System.isDark(systemDark = false))
        assertFalse(ThemeChoice.Light.isDark(systemDark = true))
        assertFalse(ThemeChoice.Light.isDark(systemDark = false))
        assertTrue(ThemeChoice.Dark.isDark(systemDark = true))
        assertTrue(ThemeChoice.Dark.isDark(systemDark = false))
    }

    @Test
    fun `the palette is the one the choice and the phone resolve to`() {
        WrtTheme.choice = ThemeChoice.System
        WrtTheme.systemDark = true
        assertSame(WrtPalette.Dark, WrtTheme.palette)
        WrtTheme.systemDark = false
        assertSame(WrtPalette.Light, WrtTheme.palette)

        WrtTheme.choice = ThemeChoice.Dark
        assertSame(WrtPalette.Dark, WrtTheme.palette)
        WrtTheme.choice = ThemeChoice.Light
        WrtTheme.systemDark = true
        assertSame(WrtPalette.Light, WrtTheme.palette)
    }

    @Test
    fun `Wrt reads whichever palette is current, at the time it is read`() {
        WrtTheme.choice = ThemeChoice.Light
        assertEquals(WrtPalette.Light.BgScreen, Wrt.BgScreen)
        assertEquals(Color(0xFFF2F5F3), Wrt.BgScreen)
        assertEquals(Color(0xFF0A7F6E), Wrt.AccentInk)
        WrtTheme.choice = ThemeChoice.Dark
        assertEquals(Color(0xFF0E1413), Wrt.BgScreen)
        assertEquals(Wrt.Accent, Wrt.AccentInk)
    }

    @Test
    fun `the phone's dark mode is the night bit of uiMode`() {
        assertTrue(isNightMode(Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL))
        assertFalse(isNightMode(Configuration.UI_MODE_NIGHT_NO or Configuration.UI_MODE_TYPE_NORMAL))
        assertFalse(isNightMode(Configuration.UI_MODE_NIGHT_UNDEFINED))
    }

    // ---------- persistence ----------

    @Test
    fun `nothing saved is System`() {
        assertEquals(ThemeChoice.System, ThemePrefs.load(FakePrefs()))
    }

    @Test
    fun `a saved choice is read back by the next launch`() {
        val prefs = FakePrefs()
        for (choice in ThemeChoice.entries) {
            ThemePrefs.save(prefs, choice)
            // A fresh read, as onCreate does on the next launch.
            assertEquals(choice, ThemePrefs.load(prefs))
            assertEquals(choice.key, prefs.getString(ThemePrefs.KEY, null))
        }
    }

    @Test
    fun `it sits beside the other settings without touching them`() {
        val prefs = FakePrefs()
        prefs.edit().putBoolean("biometric_gate", false).apply()
        ThemePrefs.save(prefs, ThemeChoice.Light)
        assertEquals(false, prefs.getBoolean("biometric_gate", true))
        assertEquals("light", prefs.getString("theme", null))
    }

    @Test
    fun `a value this version does not know falls back to System`() {
        val prefs = FakePrefs()
        prefs.edit().putString(ThemePrefs.KEY, "sepia").apply()
        assertEquals(ThemeChoice.System, ThemePrefs.load(prefs))
        assertEquals(ThemeChoice.System, ThemeChoice.fromKey(""))
        ThemeChoice.entries.forEach { assertEquals(it, ThemeChoice.fromKey(it.key)) }
    }

    // ---------- the dark theme is unchanged ----------

    @Test
    fun `the dark palette is the one the app always had`() {
        val d = WrtPalette.Dark
        val before = listOf(
            d.BgScreen to 0xFF0E1413, d.BgBar to 0xFF0C1110, d.BgDeep to 0xFF0B100F, d.BgCard to 0xFF131B19,
            d.BgCardDim to 0xFF101614, d.BgSheet to 0xFF111917, d.BgCode to 0xFF070B0A, d.BgPendingBar to 0xFF10201B,
            d.BorderHair to 0xFF1B2622, d.BorderCard to 0xFF20302B, d.BorderInput to 0xFF2A3B35,
            d.BorderIcon to 0xFF223029, d.BorderRow to 0xFF16201C, d.BorderFaint to 0xFF24302B,
            d.TextPrimary to 0xFFE8F4EF, d.TextSecondary to 0xFF93A8A0, d.TextTertiary to 0xFF8FA69E,
            d.TextDim to 0xFF5C7169, d.TextFaint to 0xFF44554E, d.TextLogToken to 0xFFDCEFE8,
            d.Accent to 0xFF2EE5C8, d.OnAccent to 0xFF06231D, d.Green to 0xFF46D97E, d.Amber to 0xFFF2B24C,
            d.AmberText to 0xFFE8D9BD, d.Red to 0xFFF26D5E, d.Blue to 0xFF5CA9F2,
            d.KnobOff to 0xFF5C7169, d.TrackOff to 0xFF17211E, d.TrackOffBorder to 0xFF26332E, d.DotOff to 0xFF3A4A44,
            d.ProgressTrack to 0xFF1B2622, d.SparkDim to 0xFF22302B,
            d.DangerBg to 0xFF150D0B, d.DangerCode to 0xFF100B0A, d.DangerCodeBg to 0xFF0A0706,
            d.DangerCodeBorder to 0xFF241512, d.DangerText to 0xFFF0E4E1, d.DangerBody to 0xFFC9ACA6,
            d.DangerDim to 0xFF8A716B, d.DangerMono to 0xFFB9A29C, d.DangerSub to 0xFF9B7A74,
            d.DangerOutlineText to 0xFFD9938A, d.DangerLoss to 0xFFD9B8B2, d.AccentBody to 0xFFB8D4CB,
            d.OnRed to 0xFF2A0C08,
            // Values that were inline before they were tokens.
            d.ChartGrid to 0xFF16211D, d.Scrim to 0xB8040706, d.BgSegmentOn to 0xFF141D1A,
        )
        before.forEachIndexed { i, (now, was) -> assertEquals("dark token #$i", Color(was), now) }
    }

    @Test
    fun `in the dark theme every new role is the colour it replaced`() {
        val d = WrtPalette.Dark
        // So moving a call site from Accent to AccentInk, or a status fill to its Fill, draws
        // the same pixels in dark.
        assertEquals(d.Accent, d.AccentInk)
        assertEquals(d.Green, d.GreenFill)
        assertEquals(d.Amber, d.AmberFill)
        assertEquals(d.Red, d.RedFill)
        assertEquals(Wrt.TermTabActive, d.BgSegmentOn)
    }

    @Test
    fun `fills are the same bright colours in both themes, inks are not`() {
        val d = WrtPalette.Dark
        val l = WrtPalette.Light
        assertEquals(d.Accent, l.Accent)
        assertEquals(d.OnAccent, l.OnAccent)
        assertEquals(d.GreenFill, l.GreenFill)
        assertEquals(d.AmberFill, l.AmberFill)
        assertEquals(d.RedFill, l.RedFill)
        assertNotEquals(d.AccentInk, l.AccentInk)
        assertNotEquals(d.Green, l.Green)
    }

    @Test
    fun `fillOf pairs each ink with its fill`() {
        for (choice in listOf(ThemeChoice.Light, ThemeChoice.Dark)) {
            WrtTheme.choice = choice
            assertEquals(Wrt.Accent, Wrt.fillOf(Wrt.AccentInk))
            assertEquals(Wrt.AmberFill, Wrt.fillOf(Wrt.Amber))
            assertEquals(Wrt.RedFill, Wrt.fillOf(Wrt.Red))
            assertEquals(Wrt.GreenFill, Wrt.fillOf(Wrt.Green))
            assertEquals(Wrt.Accent, Wrt.fillOf(Wrt.Accent))
            assertEquals(Wrt.BgDeep, Wrt.fillOf(Wrt.BgDeep))
        }
    }

    // ---------- the terminal stays dark ----------

    @Test
    fun `the terminal's colours do not change with the theme`() {
        WrtTheme.choice = ThemeChoice.Light
        assertEquals(Color(0xFF000000), Wrt.TermBg)
        assertEquals(Color(0xFFD7E4DE), Wrt.TermText)
        // ANSI red, green and cyan, and the prompt it colours itself, are the dark palette's.
        assertEquals(WrtPalette.Dark.Red, ansi256(1))
        assertEquals(WrtPalette.Dark.Green, ansi256(2))
        assertEquals(WrtPalette.Dark.Accent, ansi256(6))
        assertEquals(WrtPalette.Dark.Green, highlightPrompt("root@home:~# ").spanStyles.first().item.color)
    }

    // ---------- colours kept in data follow a switch ----------

    @Test
    fun `log lines and signal bars are coloured when drawn, not when read`() {
        WrtTheme.choice = ThemeChoice.Dark
        val line = LogLine("12:00:00", LogTone.Accent, "dropbear", "auth", "")
        val weak = Client("cam", "192.168.1.9", "aa:bb:cc:dd:ee:ff", "IoT · 2.4G", 1)
        val strong = weak.copy(bars = 4)
        assertEquals(WrtPalette.Dark.AccentInk, line.color)
        assertEquals(WrtPalette.Dark.Amber, weak.barColor)
        WrtTheme.choice = ThemeChoice.Light
        assertEquals(WrtPalette.Light.AccentInk, line.color)
        assertEquals(WrtPalette.Light.Amber, weak.barColor)
        assertEquals(WrtPalette.Light.Green, strong.barColor)
    }
}

/** An in-memory SharedPreferences: enough of one for the settings that live in the app's prefs. */
private class FakePrefs : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = values.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = key in values
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private val removed = mutableSetOf<String>()
        private var clear = false

        private fun put(key: String, value: Any?): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun putString(key: String, value: String?) = put(key, value)
        override fun putStringSet(key: String, values: MutableSet<String>?) = put(key, values?.toSet())
        override fun putInt(key: String, value: Int) = put(key, value)
        override fun putLong(key: String, value: Long) = put(key, value)
        override fun putFloat(key: String, value: Float) = put(key, value)
        override fun putBoolean(key: String, value: Boolean) = put(key, value)
        override fun remove(key: String): SharedPreferences.Editor {
            removed += key
            return this
        }
        override fun clear(): SharedPreferences.Editor {
            clear = true
            return this
        }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun apply() {
            if (clear) values.clear()
            removed.forEach { values.remove(it) }
            values.putAll(pending)
        }
    }
}
