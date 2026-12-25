package com.vivekkaushik.wrtpulse.tile

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.net.WrtRuntime
import com.vivekkaushik.wrtpulse.ui.theme.ThemePrefs
import com.vivekkaushik.wrtpulse.ui.theme.WrtPulseTheme
import com.vivekkaushik.wrtpulse.ui.theme.WrtTheme
import com.vivekkaushik.wrtpulse.ui.theme.isNightMode
import com.vivekkaushik.wrtpulse.widget.RouterPicker

/** Picks the Guest Wi-Fi tile's router (#31) on its first tap. Mesh nodes carry their primary's guest network, so they are left out. */
class GuestTileConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WrtTheme.choice = ThemePrefs.load(getSharedPreferences("wrtpulse", MODE_PRIVATE)) // i18n-keep: the app's preferences file name
        WrtTheme.systemDark = isNightMode(resources.configuration.uiMode)
        val bars = if (WrtTheme.isDark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            WrtPulseTheme {
                var routers by remember { mutableStateOf<List<RouterEntity>?>(null) }
                LaunchedEffect(Unit) {
                    WrtRuntime.init(applicationContext)
                    val saved = runCatching { WrtRuntime.db.routers().list() }.getOrDefault(emptyList())
                    routers = saved.filter { !it.isMeshNode }
                }
                RouterPicker(
                    routers,
                    current = null,
                    title = stringResource(R.string.guest_label),
                    intro = stringResource(R.string.tile_config_intro),
                    none = stringResource(R.string.tile_config_none),
                    section = stringResource(R.string.tile_config_section),
                    cost = stringResource(R.string.tile_config_cost),
                    save = stringResource(R.string.common_save),
                    onCancel = { finish() },
                    onPick = { tileRouter = it.identity; finish() },
                )
            }
        }
    }
}
