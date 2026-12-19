package com.vivekkaushik.wrtpulse.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.WrtRuntime
import com.vivekkaushik.wrtpulse.ops.GuestTile
import com.vivekkaushik.wrtpulse.ops.GuestTileState
import com.vivekkaushik.wrtpulse.text.resolve
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Quick Settings tile (#31) that toggles the chosen router's guest Wi-Fi over a short SSH
 * session and reflects what the router reads back. Long-press opens the Guest Wi-Fi sheet
 * in the app via [GuestTileConfigActivity].
 */
class GuestWifiTileService : TileService() {

    private val main = Handler(Looper.getMainLooper())

    override fun onTileAdded() {
        super.onTileAdded()
        refresh()
    }

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        val store = GuestTileStore.of(this)
        val identity = store.router()
        if (identity == null) {
            openConfig()
            return
        }
        val state = currentState ?: store.cachedState()
        val targetOn = GuestTile.tapTarget(state) ?: return
        val run = { toggle(identity, targetOn, ssidOf(state)) }
        if (isLocked) unlockAndRun(run) else run()
    }

    private fun refresh() {
        val store = GuestTileStore.of(this)
        val identity = store.router()
        if (identity == null) {
            render(GuestTileState.Unset)
            return
        }
        if (busy.get()) {
            currentState?.let(::render)
            return
        }
        render(store.cachedState())
        if (!busy.compareAndSet(false, true)) return
        val app = applicationContext
        WrtRuntime.io.launch {
            val next = try {
                GuestTileRunner.read(app, identity, fromShadeOpen = true)
            } finally {
                busy.set(false)
            }
            GuestTileStore.of(app).record(next)
            currentState = next
            main.post {
                runCatching { render(next) }
                requestUpdate(app)
            }
        }
    }

    private fun toggle(identity: String, targetOn: Boolean, ssid: String) {
        if (!busy.compareAndSet(false, true)) return
        val waiting = GuestTileState.Toggling(targetOn, ssid)
        currentState = waiting
        render(waiting)
        val app = applicationContext
        WrtRuntime.io.launch {
            val next = try {
                GuestTileRunner.toggle(app, identity, targetOn)
            } finally {
                busy.set(false)
            }
            GuestTileStore.of(app).record(next)
            currentState = next
            main.post {
                runCatching { render(next) }
                requestUpdate(app)
            }
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openConfig() {
        val intent = Intent(this, GuestTileConfigActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun render(state: GuestTileState) {
        currentState = state
        val tile = qsTile ?: return
        val view = GuestTile.view(state)
        tile.state = when (view.active) {
            true -> Tile.STATE_ACTIVE
            false -> Tile.STATE_INACTIVE
            null -> Tile.STATE_UNAVAILABLE
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_guest_wifi)
        tile.label = view.label.resolve(resources)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = view.subtitle.resolve(resources)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            tile.stateDescription = view.stateDescription?.resolve(resources) ?: view.subtitle.resolve(resources)
        }
        tile.updateTile()
    }

    private fun ssidOf(state: GuestTileState): String = when (state) {
        is GuestTileState.On -> state.ssid
        is GuestTileState.Off -> state.ssid
        is GuestTileState.Toggling -> state.ssid
        else -> ""
    }

    companion object {
        private val busy = AtomicBoolean(false)

        @Volatile
        private var currentState: GuestTileState? = null

        /** Asks Android to re-bind and update the tile, e.g. after config or in-app guest changes. */
        fun requestUpdate(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, GuestWifiTileService::class.java),
                )
            }
        }
    }
}
