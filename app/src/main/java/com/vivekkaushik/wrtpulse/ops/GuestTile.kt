package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText

/**
 * The Quick Settings tile for a saved router's guest Wi-Fi (#31): states and presentation
 * decisions kept pure so the mapping is held by JVM tests, while `tile/` wires it to Android's
 * `TileService` and the SSH transport.
 */
enum class GuestTileReason(val key: String) {
    Unreachable("unreachable"),
    NoGuest("no_guest"),
    KeyChanged("key_changed"),
    NotPinned("not_pinned"),
    AuthRefused("auth_refused"),
    NoCredential("no_credential"),
}

sealed interface GuestTileState {
    /** No router chosen yet, or the chosen router was forgotten. */
    data object Unset : GuestTileState

    /** Reading the router's current state after the shade opened. */
    data object Checking : GuestTileState

    /** At least one guest AP is enabled on the router. */
    data class On(val ssid: String) : GuestTileState

    /** The guest network exists and all of its APs are disabled. */
    data class Off(val ssid: String) : GuestTileState

    /**
     * Shade opened off Wi-Fi/Ethernet (no VPN, `anyNetwork` off): skip the automatic dial, keep
     * the last known state cached, and leave the tile clickable so an explicit tap still dials.
     */
    data class OffWifi(val lastEnabled: Boolean? = null, val lastSsid: String? = null) : GuestTileState

    /** Switching over SSH; Quick Settings tiles have no spinner. */
    data class Toggling(val targetOn: Boolean, val ssid: String) : GuestTileState

    /** Cannot read or toggle now; taps are ignored until the next refresh. */
    data class Unavailable(val reason: GuestTileReason) : GuestTileState
}

/** Tri-state mapping for `android.service.quicksettings.Tile`: true=ACTIVE, false=INACTIVE, null=UNAVAILABLE. */
data class GuestTileView(
    val active: Boolean?,
    val label: UiText,
    val subtitle: UiText,
    val stateDescription: UiText? = null,
)

object GuestTile {

    /** Next toggle target for a tap, or null when a tap should open setup, read first, or be ignored. */
    fun tapTarget(state: GuestTileState): Boolean? = when (state) {
        is GuestTileState.On -> false
        is GuestTileState.Off -> true
        is GuestTileState.OffWifi -> state.lastEnabled?.not()
        GuestTileState.Unset,
        GuestTileState.Checking,
        is GuestTileState.Toggling,
        is GuestTileState.Unavailable,
        -> null
    }

    /**
     * What the tile displays for [state]. Active uses the system's own active colour; waiting
     * stays inactive until the router confirms the new state on read-back.
     */
    fun view(state: GuestTileState): GuestTileView {
        val label = UiText.res(R.string.guest_label)
        return when (state) {
            GuestTileState.Unset -> GuestTileView(
                active = false,
                label = label,
                subtitle = UiText.res(R.string.tile_state_unset),
            )
            GuestTileState.Checking -> GuestTileView(
                active = false,
                label = label,
                subtitle = UiText.res(R.string.tile_state_checking),
            )
            is GuestTileState.On -> {
                val ssid = state.ssid.takeIf { it.isNotBlank() }?.let { UiText.verbatim(it) }
                    ?: UiText.res(R.string.guest_name)
                GuestTileView(
                    active = true,
                    label = label,
                    subtitle = ssid,
                    stateDescription = UiText.res(R.string.tile_state_on_desc, ssid),
                )
            }
            is GuestTileState.Off -> GuestTileView(
                active = false,
                label = label,
                subtitle = UiText.res(R.string.tile_state_off),
                stateDescription = UiText.res(R.string.tile_state_off),
            )
            is GuestTileState.OffWifi -> GuestTileView(
                active = state.lastEnabled ?: false,
                label = label,
                subtitle = UiText.res(R.string.tile_reason_off_wifi),
                stateDescription = if (state.lastEnabled == true) {
                    UiText.res(R.string.tile_state_on_desc, UiText.res(R.string.tile_reason_off_wifi))
                } else {
                    UiText.res(R.string.tile_reason_off_wifi)
                },
            )
            is GuestTileState.Toggling -> GuestTileView(
                active = false,
                label = label,
                subtitle = UiText.res(
                    if (state.targetOn) R.string.tile_state_turning_on else R.string.tile_state_turning_off
                ),
            )
            is GuestTileState.Unavailable -> GuestTileView(
                active = null,
                label = label,
                subtitle = UiText.res(R.string.tile_state_unavailable),
                stateDescription = reasonText(state.reason),
            )
        }
    }

    fun reasonText(reason: GuestTileReason): UiText = when (reason) {
        GuestTileReason.Unreachable -> UiText.res(R.string.tile_reason_unreachable)
        GuestTileReason.NoGuest -> UiText.res(R.string.tile_reason_no_guest)
        GuestTileReason.KeyChanged -> UiText.res(R.string.widget_note_key_changed)
        GuestTileReason.NotPinned -> UiText.res(R.string.widget_note_confirm_key)
        GuestTileReason.AuthRefused -> UiText.res(R.string.widget_note_refused)
        GuestTileReason.NoCredential -> UiText.res(R.string.widget_note_no_sign_in)
    }

    /**
     * Whether opening the Quick Settings shade should automatically dial the router to refresh
     * the tile. Explicit taps always dial directly (subject to the same host-key check).
     */
    fun shouldRefreshOnListen(net: NetView, anyNetwork: Boolean): Boolean =
        net.onLocalNetwork || net.vpn || anyNetwork

    /** The uci operations to switch the guest network's APs on or off. */
    fun toggleOps(apSections: List<String>, on: Boolean): List<String> =
        apSections.map { "set wireless.$it.disabled='${if (on) "0" else "1"}'" }

    /** State shown immediately on `onStartListening` while the fresh read runs, if known. */
    fun cachedState(enabled: Boolean?, ssid: String?): GuestTileState = when (enabled) {
        true -> GuestTileState.On(ssid.orEmpty())
        false -> GuestTileState.Off(ssid.orEmpty())
        null -> GuestTileState.Checking
    }
}
