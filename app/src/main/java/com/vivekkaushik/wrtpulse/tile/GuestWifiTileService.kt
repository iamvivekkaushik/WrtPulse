package com.vivekkaushik.wrtpulse.tile

import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.edit
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.AlertNet
import com.vivekkaushik.wrtpulse.data.AlertPoller
import com.vivekkaushik.wrtpulse.data.AlertRunner
import com.vivekkaushik.wrtpulse.data.AlertStore
import com.vivekkaushik.wrtpulse.data.GuestStore
import com.vivekkaushik.wrtpulse.data.Journal
import com.vivekkaushik.wrtpulse.data.RoomJournalSink
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.WrtRuntime
import com.vivekkaushik.wrtpulse.ops.Alerts
import com.vivekkaushik.wrtpulse.ops.CheckPlan
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The router the tile switches, by identity; null until one is picked. */
internal var Context.tileRouter: String?
    get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ROUTER, null)
    set(identity) = getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(ROUTER, identity) }

private const val PREFS = "wrtpulse.tile" // i18n-keep: a preferences file name
private const val ROUTER = "router" // i18n-keep: a preferences key

/**
 * The Guest Wi-Fi tile in Quick Settings (#31). Opening the shade reads the router's guest
 * network and a tap switches it, each over its own short SSH session. System UI keeps what the
 * tile last showed, and a tap asks for the opposite of that.
 */
class GuestWifiTileService : TileService() {

    /** So that adding the tile again asks for a router. */
    override fun onTileRemoved() {
        tileRouter = null
    }

    override fun onStartListening() {
        if (reading?.isActive == true || switching?.isActive == true) return
        val router = tileRouter
        if (router == null) {
            show(Tile.STATE_INACTIVE, getString(R.string.tile_state_unset))
            return
        }
        val last = if (qsTile?.state == Tile.STATE_ACTIVE) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        val settings = AlertStore.of(this).settings(router)
        val net = AlertNet.view(this)
        if (Alerts.plan(settings, net) == CheckPlan.Skip) {
            show(last, getString(R.string.tile_reason_off_wifi))
            return
        }
        show(last, getString(R.string.mesh_checking))
        reading = connect(router) { guest ->
            guest.load()
            guest.existing?.enabled
        }
    }

    override fun onClick() {
        val router = tileRouter
        when {
            router == null -> pickRouter()
            switching?.isActive == true -> Unit
            isLocked -> unlockAndRun { switch(router) }
            else -> switch(router)
        }
    }

    private fun pickRouter() {
        val picker = Intent(this, GuestTileConfigActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val launch = PendingIntentActivityWrapper(this, 0, picker, 0, false)
        TileServiceCompat.startActivityAndCollapse(this, launch)
    }

    private fun switch(router: String) {
        reading?.cancel()
        val on = qsTile?.state != Tile.STATE_ACTIVE
        val waiting = if (on) R.string.tile_state_turning_on else R.string.tile_state_turning_off
        show(Tile.STATE_INACTIVE, getString(waiting))
        switching = connect(router) { guest -> guest.switchTo(on) }
    }

    /** Signs in to [router] as the background alerts do and shows what [work] finds: on, off, or null for neither. */
    private fun connect(router: String, work: suspend (GuestStore) -> Boolean?): Job = WrtRuntime.io.launch(Dispatchers.Main + failed) {
        WrtRuntime.init(applicationContext)
        val row = WrtRuntime.db.routers().byIdentity(router)
        if (row == null) {
            tileRouter = null
            show(Tile.STATE_INACTIVE, getString(R.string.tile_state_unset))
            return@launch
        }
        val auth = AlertRunner(applicationContext).auth(row)
        if (auth == null) {
            unavailable(UiText.res(R.string.widget_note_no_sign_in))
            return@launch
        }
        val session = RouterSession(row.sshTarget, WrtRuntime.client, auth, maxAttempts = 2, connectTimeoutMs = AlertPoller.CONNECT_TIMEOUT_MS)
        val sink = RoomJournalSink(WrtRuntime.db.journal())
        session.journal = Journal(row.sshTarget.pinScope, sink, WrtRuntime.io, text = { it.resolve(resources) })
        val guest = GuestStore(session)
        val on = try {
            work(guest)
        } finally {
            session.disconnect()
        }
        when (on) {
            true -> show(Tile.STATE_ACTIVE, guest.existing?.ssid)
            false -> show(Tile.STATE_INACTIVE)
            null -> unavailable(guest.error ?: UiText.res(R.string.tile_reason_no_guest))
        }
    }

    private val failed = CoroutineExceptionHandler { _, e -> unavailable(e.uiText()) }

    private fun unavailable(reason: UiText) {
        show(Tile.STATE_UNAVAILABLE, description = reason.resolve(resources))
    }

    /** With no [subtitle] the system writes its own "Off" or "Unavailable" (Android 12 on). */
    private fun show(state: Int, subtitle: String? = null, description: String? = subtitle) {
        val tile = qsTile ?: return
        tile.state = state
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = subtitle
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) tile.stateDescription = description
        tile.updateTile()
    }

    /** Outside the instance: a switch goes on after the shade closes and the service with it. */
    private companion object {
        var reading: Job? = null
        var switching: Job? = null
    }
}
