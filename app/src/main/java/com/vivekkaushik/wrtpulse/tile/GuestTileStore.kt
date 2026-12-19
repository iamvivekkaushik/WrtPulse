package com.vivekkaushik.wrtpulse.tile

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.vivekkaushik.wrtpulse.ops.GuestTile
import com.vivekkaushik.wrtpulse.ops.GuestTileState

/**
 * Which saved router the Guest Wi-Fi Quick Settings tile (#31) controls, plus the last state
 * read back from it so opening the shade shows something honest while the fresh read runs.
 * On this phone only; no secrets.
 */
class GuestTileStore(private val prefs: SharedPreferences) {

    fun router(): String? = prefs.getString(KEY_ROUTER, null)?.takeIf { it.isNotBlank() }

    fun setRouter(identity: String) {
        prefs.edit {
            putString(KEY_ROUTER, identity)
            remove(KEY_ENABLED)
            remove(KEY_SSID)
        }
    }

    /** Clears the chosen router and cached state (e.g. when the tile is removed from Quick Settings). */
    fun clear() {
        prefs.edit {
            remove(KEY_ROUTER)
            remove(KEY_ENABLED)
            remove(KEY_SSID)
        }
    }

    /** Called when a saved router is forgotten: the tile returns to "Pick a router". */
    fun forgetRouter(identity: String) {
        if (router() != identity) return
        clear()
    }

    fun lastEnabled(): Boolean? =
        if (prefs.contains(KEY_ENABLED)) prefs.getBoolean(KEY_ENABLED, false) else null

    fun lastSsid(): String? = prefs.getString(KEY_SSID, null)

    fun cachedState(): GuestTileState =
        if (router() == null) GuestTileState.Unset else GuestTile.cachedState(lastEnabled(), lastSsid())

    fun record(state: GuestTileState) {
        when (state) {
            is GuestTileState.On -> prefs.edit {
                putBoolean(KEY_ENABLED, true)
                putString(KEY_SSID, state.ssid)
            }
            is GuestTileState.Off -> prefs.edit {
                putBoolean(KEY_ENABLED, false)
                putString(KEY_SSID, state.ssid)
            }
            is GuestTileState.Unavailable -> prefs.edit {
                remove(KEY_ENABLED)
                remove(KEY_SSID)
            }
            GuestTileState.Unset,
            GuestTileState.Checking,
            is GuestTileState.OffWifi,
            is GuestTileState.Toggling,
            -> Unit
        }
    }

    companion object {
        private const val PREFS = "wrtpulse.tile" // i18n-keep: a preferences file name
        private const val KEY_ROUTER = "router" // i18n-keep: a preferences key
        private const val KEY_ENABLED = "enabled" // i18n-keep: a preferences key
        private const val KEY_SSID = "ssid" // i18n-keep: a preferences key

        fun of(context: Context) = GuestTileStore(
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        )
    }
}
