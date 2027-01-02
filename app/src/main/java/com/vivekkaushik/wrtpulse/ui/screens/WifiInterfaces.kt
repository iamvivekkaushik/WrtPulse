package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.data.DraftIface
import com.vivekkaushik.wrtpulse.data.InterfaceRow
import com.vivekkaushik.wrtpulse.data.WifiStore
import com.vivekkaushik.wrtpulse.ops.ChannelPlan
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.ScanCell
import com.vivekkaushik.wrtpulse.ops.WifiNetwork
import com.vivekkaushik.wrtpulse.ops.WifiQrPlan
import com.vivekkaushik.wrtpulse.ops.WifiRadio
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.InfoChip
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.SignalBars
import com.vivekkaushik.wrtpulse.ui.RevealAction
import com.vivekkaushik.wrtpulse.ui.SwipeToReveal
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.keepInViewWhileTyping
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch
import com.vivekkaushik.wrtpulse.text.resolve

// ---------------------------------------------------------------------------
// Screen 19 — every wireless interface, flat
// ---------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun InterfacesScreen(
    store: WifiStore,
    onAdd: () -> Unit,
    onEdit: (InterfaceRow) -> Unit,
    onOpenRadio: (String) -> Unit,
    onShowUci: (String) -> Unit,
    /** Opens the QR share sheet for a saved access point's section. */
    onShare: (String) -> Unit = {},
) {
    val rows = store.interfaceRows()
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text(stringResource(R.string.wifi_interfaces_title), style = sans(16f, 650))
            Text("${rows.size}", style = mono(11.5f, 500, Wrt.AccentInk))
            FlexSpacer()
            Row(
                Modifier
                    .border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), RoundedCornerShape(9.dp))
                    .clickable(onClick = onAdd)
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(WrtIcons.Plus, null, Modifier.size(13.dp), tint = Wrt.AccentInk)
                Text(stringResource(R.string.common_add), style = sans(11.5f, 600, Wrt.AccentInk))
            }
        }
        Text(
            stringResource(
                when {
                    rows.any { shareable(store, it) } -> R.string.wifi_interfaces_hint_share
                    rows.any { it.deletable || it.deleting } -> R.string.wifi_interfaces_hint_delete
                    else -> R.string.wifi_interfaces_hint
                },
            ),
            style = sans(11f, 400, Wrt.TextDim),
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
        )
        PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying && !store.refreshPaused) store.load() }) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (store.radios.isNotEmpty()) {
                    SectionLabel(stringResource(R.string.wifi_section_radios), tracking = 0.14, modifier = Modifier.padding(start = 2.dp, top = 2.dp))
                    store.radios.forEach { radio -> RadioRow(store, radio) { onOpenRadio(radio.section) } }
                    SectionLabel(
                        stringResource(R.string.wifi_section_networks),
                        tracking = 0.14,
                        modifier = Modifier.padding(start = 2.dp, top = 6.dp),
                    )
                }
                if (rows.isEmpty()) {
                    Text(
                        if (store.loaded) stringResource(R.string.wifi_interfaces_none)
                        else store.error?.resolve() ?: stringResource(R.string.wifi_interfaces_reading),
                        style = mono(11f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
                rows.forEach { row -> InterfaceListRow(store, row, onEdit, onShowUci, onShare) }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/**
 * A saved access point a phone camera can join from a QR code: what gets Share behind the
 * swipe. Not while it is staged for deletion, and not for a client, the mesh backhaul, or an
 * OWE or enterprise network, whose editor says why instead.
 */
private fun shareable(store: WifiStore, row: InterfaceRow): Boolean =
    !row.deleting && row.section != null && store.canShare(row.section)

/**
 * A row that can be swiped aside to reveal Delete, per design screen 3e, and Share before it
 * on an access point a QR code can join.
 *
 * Offered for every saved interface, on the air or not. The tap stages a `uci delete` rather
 * than running one: the row stays put, marked and undoable, and the review sheet names what
 * a live network costs before anything is applied. Unsaved drafts render without any of
 * this — the editor discards those.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InterfaceListRow(
    store: WifiStore,
    row: InterfaceRow,
    onEdit: (InterfaceRow) -> Unit,
    onShowUci: (String) -> Unit,
    onShare: (String) -> Unit,
) {
    if (!row.deletable && !row.deleting) {
        InterfaceRowBody(store, row, onEdit, onShowUci)
        return
    }
    val undoing = row.deleting
    val shareLabel = stringResource(R.string.common_share)
    val label = stringResource(if (undoing) R.string.common_action_undo else R.string.common_action_delete)
    SwipeToReveal(
        actions = listOfNotNull(
            // Delete stays last, at the screen edge, where a full swipe lands.
            if (shareable(store, row)) RevealAction(shareLabel, WrtIcons.Qr, Wrt.AccentInk) { row.section?.let(onShare) } else null,
            RevealAction(
                label = label,
                icon = if (undoing) WrtIcons.Reboot else WrtIcons.Trash,
                tint = if (undoing) Wrt.AccentInk else Wrt.Red,
                onAction = {
                    row.section?.let { if (undoing) store.undoDelete(it) else store.stageDelete(it) }
                },
            )
        ),
        resetKey = row.key,
    ) { swipe ->
        InterfaceRowBody(store, row, onEdit, onShowUci, swipe)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InterfaceRowBody(
    store: WifiStore,
    row: InterfaceRow,
    onEdit: (InterfaceRow) -> Unit,
    onShowUci: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The uplink is the one interface the router itself depends on — it earns the accent.
    val border = when {
        row.deleting -> Wrt.Red.copy(alpha = 0.55f)
        !row.radioOn -> Wrt.Amber.copy(alpha = 0.4f)
        row.isUplink -> Wrt.AccentInk.copy(alpha = 0.4f)
        row.changed -> Wrt.AccentInk.copy(alpha = 0.35f)
        row.enabled -> Wrt.BorderCard
        else -> Wrt.BorderHair
    }
    // This row sits on top of the swipe actions, so it has to be opaque. The uplink's 4%
    // accent tint and the 72% alpha for an off-air row both let the red Delete panel behind
    // it show straight through — the uplink row rendered as if it were already swiped.
    val dim = if (row.onAir) 1f else 0.72f
    Row(
        modifier
            .fillMaxWidth()
            .border(1.dp, border, RoundedCornerShape(13.dp))
            .background(Wrt.BgScreen, RoundedCornerShape(13.dp))
            .background(
                if (row.isUplink && row.radioOn) Wrt.Accent.copy(alpha = 0.04f)
                else if (row.onAir) Wrt.BgCard else Wrt.BgCardDim,
                RoundedCornerShape(13.dp),
            )
            .combinedClickable(
                onClick = { onEdit(row) },
                onLongClick = { row.section?.let(onShowUci) },
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        // Dimming the CONTENT rather than the row keeps the background opaque.
        Column(Modifier.weight(1f).alpha(dim)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    row.ssid.resolve().ifBlank { stringResource(R.string.wifi_row_no_name) },
                    style = sans(13.5f, 650, if (row.onAir) Wrt.TextPrimary else Wrt.TextSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    softWrap = false,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (row.isClient) {
                    Badge(stringResource(R.string.wifi_badge_client), Wrt.Blue)
                    if (row.isUplink) Badge(stringResource(R.string.wifi_badge_uplink), Wrt.Amber)
                } else {
                    Badge("AP", Wrt.AccentInk) // i18n-keep: access point, the standard's abbreviation
                }
                val bands = row.bands.resolve()
                if (bands.isNotEmpty()) MonoTag(bands, size = 9f)
                if (row.isNew) Badge(stringResource(R.string.common_tag_new), Wrt.Green)
                if (row.deleting) Badge(stringResource(R.string.wifi_badge_will_delete), Wrt.Red)
                if (!row.radioOn) Badge(stringResource(R.string.wifi_badge_radio_off), Wrt.Amber)
            }
            Text(
                row.detail.map { it.resolve() }.joinToString(" · "),
                style = mono(10.5f, 500, if (row.radioOn) Wrt.TextDim else Wrt.Amber),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Box(Modifier.alpha(dim)) {
            if (row.section != null) {
                val net = store.networks.first { it.section == row.section }
                val savedDisabled = if (net.disabled) "1" else "0"
                WToggle(row.enabled) {
                    store.stage(net.section, "disabled", savedDisabled, if (row.enabled) "1" else "0") // i18n-keep: uci option
                }
            } else {
                WToggle(true)
            }
        }
        Icon(WrtIcons.ChevronRight, stringResource(R.string.wifi_cd_edit), Modifier.size(13.dp).alpha(dim), tint = Wrt.TextDim)
    }
}

@Composable
private fun Badge(text: String, color: Color) {
    Box(
        Modifier
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp)
    ) {
        Text(text, style = mono(8.5f, 600, color, letterSpacing = 0.7.sp))
    }
}

// ---------------------------------------------------------------------------
// Screen 15 — add interface, mode sheet
// ---------------------------------------------------------------------------

@Composable
fun AddModeSheetContent(
    radios: List<WifiRadio>,
    /** Radios currently switched off — worth knowing before you pick one. */
    offRadios: Set<String> = emptySet(),
    onCancel: () -> Unit,
    onContinue: (radio: String, mode: String) -> Unit,
) {
    var radio by remember { mutableStateOf(radios.firstOrNull()?.section.orEmpty()) }
    var client by remember { mutableStateOf(false) }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
        Text(stringResource(R.string.wifi_add_title), style = sans(16f, 650), modifier = Modifier.padding(top = 14.dp))
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            radios.forEach { r ->
                val selected = r.section == radio
                Box(
                    Modifier
                        .border(
                            1.dp,
                            if (selected) Color.Transparent else Wrt.BorderCard,
                            RoundedCornerShape(14.dp),
                        )
                        .background(
                            if (selected) Wrt.Accent else Color.Transparent,
                            RoundedCornerShape(14.dp),
                        )
                        .clickable { radio = r.section }
                        .padding(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Text(
                        if (r.section in offRadios) stringResource(R.string.wifi_add_radio_off, r.section, r.band)
                        else "${r.section} · ${r.band}",
                        style = mono(10.5f, 600, if (selected) Wrt.OnAccent else Wrt.TextSecondary),
                    )
                }
            }
        }
        ModeOption(
            title = stringResource(R.string.wifi_add_ap),
            body = stringResource(R.string.wifi_add_ap_body),
            selected = !client,
            icon = WrtIcons.RadioWaves,
        ) { client = false }
        Spacer(Modifier.height(10.dp))
        ModeOption(
            title = stringResource(R.string.wifi_add_client),
            body = stringResource(R.string.wifi_add_client_body),
            selected = client,
            icon = WrtIcons.ShareUp,
        ) { client = true }
        Text(
            "$ uci set wireless.<name>=wifi-iface", // i18n-keep: the command the sheet stands for
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 12.dp),
        )
        Spacer(Modifier.height(12.dp))
        com.vivekkaushik.wrtpulse.ui.PrimaryButton(stringResource(R.string.common_continue)) {
            onContinue(radio, if (client) "sta" else "ap") // i18n-keep-all: uci modes
        }
        Spacer(Modifier.height(6.dp))
        com.vivekkaushik.wrtpulse.ui.GhostButton(stringResource(R.string.common_cancel), onClick = onCancel)

    }
}

@Composable
private fun ModeOption(
    title: String,
    body: String,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .border(
                if (selected) 1.5.dp else 1.dp,
                if (selected) Wrt.AccentInk.copy(alpha = 0.55f) else Wrt.BorderCard,
                RoundedCornerShape(14.dp),
            )
            .background(
                if (selected) Wrt.Accent.copy(alpha = 0.06f) else Wrt.BgCard,
                RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick)
            .padding(15.dp),
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Icon(
            icon,
            null,
            Modifier.padding(top = 2.dp).size(22.dp),
            tint = if (selected) Wrt.AccentInk else Wrt.TextTertiary,
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = sans(14f, 650))
            Text(body, style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp), modifier = Modifier.padding(top = 4.dp))
        }
        Box(
            Modifier
                .padding(top = 2.dp)
                .size(18.dp)
                .border(1.5.dp, if (selected) Wrt.AccentInk else Wrt.DotOff, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(9.dp).background(Wrt.AccentInk, CircleShape))
        }
    }
}

// ---------------------------------------------------------------------------
// Screen 16 — client: survey nearby networks
// ---------------------------------------------------------------------------

@Composable
fun ClientScanScreen(
    store: WifiStore,
    radio: WifiRadio,
    onBack: () -> Unit,
    onPick: (ScanCell) -> Unit,
    onHidden: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val cells = store.scans[radio.section]
    val found = cells.orEmpty().filter { it.named }.distinctBy { it.ssid }.sortedByDescending { it.signalDbm }
    androidx.compose.runtime.LaunchedEffect(radio.section) {
        if (cells == null && !store.scanning) store.scan(radio.section)
    }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.wifi_join_title), onBack) {
            MonoTag("${radio.section} · ${radio.band}", size = 10.5f)
        }
        if (store.scanning) {
            ScanPulse(radio.band)
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel(
                if (store.scanning) stringResource(R.string.wifi_scan_scanning)
                else pluralStringResource(R.plurals.wifi_scan_found, found.size, found.size),
                tracking = 0.14,
            )
            FlexSpacer()
            Text(
                stringResource(R.string.common_rescan),
                style = sans(11.5f, 600, if (store.scanning) Wrt.TextDim else Wrt.AccentInk),
                modifier = Modifier
                    .clickable(enabled = !store.scanning) { scope.launch { store.scan(radio.section) } }
                    .padding(4.dp),
            )
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp),
        ) {
            store.error?.let {
                Text(it.resolve(), style = sans(11.5f, 500, Wrt.Red), modifier = Modifier.padding(14.dp))
            }
            if (!store.scanning && found.isEmpty() && cells != null) {
                Text(
                    stringResource(R.string.wifi_scan_nothing),
                    style = sans(12f, 400, Wrt.TextDim),
                    modifier = Modifier.padding(14.dp),
                )
            }
            found.forEachIndexed { index, cell ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(cell) }
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    SignalBars(cell.bars, if (cell.bars >= 2) Wrt.Green else Wrt.Amber)
                    Column(Modifier.weight(1f)) {
                        Text(cell.ssid, style = sans(13.5f, 600), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(
                                stringResource(R.string.wifi_channel_short, "${cell.channel}"),
                                "${cell.signalDbm} dBm", // i18n-keep: the unit
                                cell.bssid.takeIf { it.isNotEmpty() },
                            ).joinToString(" · "),
                            style = mono(10.5f, 500, Wrt.TextDim),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            softWrap = false,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    MonoTag(
                        cell.encryption.ifEmpty { "—" },
                        color = if (cell.encryption == "OPEN") Wrt.Amber else Wrt.TextTertiary, // i18n-keep: the scan parser's value
                        border = if (cell.encryption == "OPEN") Wrt.Amber.copy(alpha = 0.45f) else Wrt.BorderInput, // i18n-keep: the scan parser's value
                    )
                }
                if (index != found.lastIndex) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderRow))
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp)
                .height(44.dp)
                .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp))
                .clickable(onClick = onHidden),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(WrtIcons.Eye, null, Modifier.size(14.dp), tint = Wrt.TextSecondary)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.wifi_join_hidden), style = sans(12.5f, 600, Wrt.TextSecondary))
        }
    }
}

/** The scanner: rings expanding out of the radio glyph while iwinfo is running. */
@Composable
private fun ScanPulse(band: String) {
    val transition = rememberInfiniteTransition(label = "scan") // i18n-keep: animation label
    Box(
        Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(130.dp), contentAlignment = Alignment.Center) {
                listOf(0, 800, 1600).forEach { delayMs ->
                    val p by transition.animateFloat(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            tween(2400, delayMillis = delayMs, easing = LinearEasing),
                            RepeatMode.Restart,
                        ),
                        label = "ring$delayMs", // i18n-keep: animation label
                    )
                    Box(
                        Modifier
                            .size(130.dp)
                            .scale(0.3f + p * 0.7f)
                            .alpha((1f - p) * 0.75f)
                            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), CircleShape)
                    )
                }
                Box(
                    Modifier
                        .size(52.dp)
                        .background(Wrt.BgCard, CircleShape)
                        .border(1.dp, Wrt.BorderIcon, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(WrtIcons.RadioWaves, null, Modifier.size(24.dp), tint = Wrt.AccentInk)
                }
            }
            Text(
                stringResource(R.string.wifi_scan_pulse, band),
                style = mono(11f, 500, Wrt.TextTertiary),
                modifier = Modifier.padding(top = 14.dp),
            )
            Text("iw scan", style = sans(11f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 4.dp)) // i18n-keep: the command running
        }
    }
}

// ---------------------------------------------------------------------------
// Shared form furniture
// ---------------------------------------------------------------------------

@Composable
fun FormTopBar(title: String, onBack: (() -> Unit)?, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .background(Wrt.BgBar)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (onBack != null) {
            Icon(
                WrtIcons.ChevronLeft,
                stringResource(R.string.common_back),
                Modifier.size(18.dp).clickable(onClick = onBack),
                tint = Wrt.TextPrimary,
            )
        }
        Text(title, style = sans(15f, 650), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        trailing()
    }
}

@Composable
fun FieldLabel(text: String) = SectionLabel(text, size = 10f, tracking = 0.12)

@Composable
fun FormTextField(
    value: String,
    onChange: (String) -> Unit,
    password: Boolean = false,
    /**
     * Shows bullets instead of the characters. The field still holds — and still takes —
     * the real value: masking by rewriting it into bullets makes every keystroke while
     * hidden either a no-op or corruption, which is not what an eye icon promises.
     */
    masked: Boolean = false,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier
            .keepInViewWhileTyping()
            .fillMaxWidth()
            .padding(top = 6.dp)
            .height(44.dp)
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.weight(1f)) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                textStyle = mono(13f, 500),
                singleLine = true,
                cursorBrush = SolidColor(Wrt.AccentInk),
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (password) KeyboardType.Password else KeyboardType.Ascii,
                    autoCorrectEnabled = false,
                ),
                visualTransformation =
                    if (masked) PasswordVisualTransformation('\u2022') else VisualTransformation.None,
                // An empty field measures to its text without this, leaving most of the box
                // it sits in unable to take a tap.
                modifier = Modifier.fillMaxWidth(),
            )
        }
        trailing()
    }
}

@Composable
fun FormSelect(value: String, options: List<String>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .height(42.dp)
                .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                .clickable { open = true }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(value, style = mono(12.5f, 500))
            FlexSpacer()
            Icon(WrtIcons.ChevronDown, null, Modifier.size(12.dp), tint = Wrt.TextDim)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(option, style = mono(12.5f, 500, if (option == value) Wrt.AccentInk else Wrt.TextPrimary))
                    },
                    onClick = { open = false; onPick(option) },
                )
            }
        }
    }
}

@Composable
fun ToggleRow(title: String, body: String?, checked: Boolean, divider: Boolean, onToggle: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = sans(13f, 600))
                body?.let {
                    Text(it, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 2.dp))
                }
            }
            WToggle(checked, onToggle)
        }
        if (divider) Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
    }
}

@Composable
fun ToggleCard(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp)
    ) { content() }
}

/** The bottom bar the add/edit forms share: pending count, cancel, review. */
@Composable
fun FormActionBar(
    pendingCount: Int,
    countLabel: String,
    saveLabel: String,
    saveEnabled: Boolean,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.AccentInk.copy(alpha = 0.35f)))
        Row(
            Modifier.fillMaxWidth().background(Wrt.BgPendingBar).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (pendingCount > 0) {
                Text("±$pendingCount", style = mono(11f, 600, Wrt.AccentInk))
                Text(countLabel, style = sans(12.5f, 600))
            }
            FlexSpacer()
            Text(
                stringResource(R.string.common_cancel),
                style = sans(12f, 600, Wrt.TextSecondary),
                modifier = Modifier.clickable(onClick = onCancel).padding(horizontal = 4.dp, vertical = 8.dp),
            )
            Box(
                Modifier
                    .background(if (saveEnabled) Wrt.Accent else Wrt.BgDeep, RoundedCornerShape(9.dp))
                    .border(
                        1.dp,
                        if (saveEnabled) Color.Transparent else Wrt.BorderInput,
                        RoundedCornerShape(9.dp),
                    )
                    .clickable(enabled = saveEnabled, onClick = onSave)
                    .padding(horizontal = 14.dp, vertical = 9.dp)
            ) {
                Text(saveLabel, style = sans(12.5f, 650, if (saveEnabled) Wrt.OnAccent else Wrt.TextDim))
            }
        }
    }
}

/** The security a form offers: its label (null: [R.string.wifi_security_open]) and the uci value. */
private val SECURITY_CHOICES = listOf(
    "WPA2-PSK" to "psk2", // i18n-keep-all: standard name and uci value
    "WPA2/WPA3" to "sae-mixed", // i18n-keep-all: standard name and uci value
    "WPA3-SAE" to "sae", // i18n-keep-all: standard name and uci value
    null to "none", // i18n-keep: uci value
)

/** [SECURITY_CHOICES] as the select shows them: label → uci value. */
@Composable
private fun securityChoices(): List<Pair<String, String>> {
    val open = stringResource(R.string.wifi_security_open)
    return SECURITY_CHOICES.map { (label, value) -> (label ?: open) to value }
}

@Composable
fun securityLabelOf(value: String) =
    securityChoices().firstOrNull { it.second == value }?.first ?: Parsers.encryptionLabel(value)

/** Readable and long enough for WPA — four words beats a wall of base64 nobody can retype. */
fun generatePassphrase(): String {
    val words = listOf(
        "amber", "basalt", "cedar", "delta", "ember", "fjord", "granite", "harbor", // i18n-keep-all: passphrase words, not shown as text
        "indigo", "juniper", "kestrel", "lumen", "meadow", "nimbus", "onyx", "pewter", // i18n-keep-all: passphrase words
        "quarry", "rowan", "slate", "thistle", "umber", "verdant", "willow", "zephyr", // i18n-keep-all: passphrase words
    )

    val random = java.security.SecureRandom()
    return (1..4).joinToString("-") { words[random.nextInt(words.size)] }
}

// ---------------------------------------------------------------------------
// Screen 18 — access point, new or existing
// ---------------------------------------------------------------------------

@Composable
fun ApFormScreen(
    store: WifiStore,
    radios: List<WifiRadio>,
    /** The section being edited, or null when this is a new interface. */
    existing: WifiNetwork?,
    /** The draft being edited, or null. */
    draft: DraftIface?,
    startRadio: String,
    onBack: () -> Unit,
    onDone: () -> Unit,
    /** Opens the QR share sheet for [existing]; a draft is not on the air, so has nothing to share. */
    onShare: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val editing = existing != null || draft != null
    // The network as the router runs it, not as this form is editing it.
    val share = existing?.let { store.share(it.section) }
    var ssid by remember { mutableStateOf(existing?.ssid ?: draft?.ssid ?: "") }
    val devices = remember {
        mutableStateListOf<String>().apply {
            addAll(
                when {
                    existing != null -> listOf(existing.device)
                    draft != null -> draft.devices
                    else -> listOf(startRadio)
                }
            )
        }
    }
    var security by remember { mutableStateOf(existing?.encryption ?: draft?.encryption ?: "psk2") } // i18n-keep: uci value
    var password by remember { mutableStateOf(existing?.key ?: draft?.key ?: "") }
    var network by remember { mutableStateOf(existing?.network?.ifEmpty { "lan" } ?: draft?.network ?: "lan") } // i18n-keep-all: uci network
    var hidden by remember { mutableStateOf(existing?.hidden ?: draft?.hidden ?: false) }
    var isolate by remember { mutableStateOf(existing?.isolate ?: draft?.isolate ?: false) }
    var ft by remember { mutableStateOf(existing?.ieee80211r ?: draft?.ft ?: false) }
    var reveal by remember { mutableStateOf(false) }
    // Creating a network on a dead radio is almost never what anyone means, so the fix is
    // pre-selected — but it is staged like everything else and shows up in the diff.
    var enableRadios by remember { mutableStateOf(existing == null) }

    // Channel and width live on the radio, not the interface, so they are only offered when
    // exactly one radio is in play — there is no single answer for two.
    val soleRadio = devices.singleOrNull()?.let { section -> radios.firstOrNull { it.section == section } }
    var channel by remember(soleRadio?.section) {
        mutableStateOf(soleRadio?.let { store.value(it.section, "channel", it.channel) } ?: "auto") // i18n-keep-all: uci option and value
    }
    var width by remember(soleRadio?.section) { mutableStateOf(soleRadio?.htmode.orEmpty()) }

    val open = security == "none" // i18n-keep: uci value
    val problem = when {
        ssid.isBlank() -> R.string.wifi_ap_problem_no_name
        ssid.toByteArray().size > 32 -> R.string.wifi_ap_problem_ssid_long
        devices.isEmpty() -> R.string.wifi_ap_problem_no_radio
        !open && password.length !in 8..63 -> R.string.wifi_problem_wpa_length
        else -> null
    }

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(if (editing) R.string.wifi_ap_edit_title else R.string.wifi_ap_new_title), onBack) {
            if (share?.code != null && onShare != null) ShareQrChip(onShare)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Column {
                FieldLabel("SSID") // i18n-keep: the standard's word
                FormTextField(ssid, { ssid = it })
            }
            Column {
                FieldLabel(stringResource(R.string.wifi_label_broadcast_on))
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    radios.forEach { r ->
                        val on = r.section in devices
                        Row(
                            Modifier
                                .weight(1f)
                                .height(40.dp)
                                .border(
                                    1.dp,
                                    if (on) Wrt.AccentInk.copy(alpha = 0.5f) else Wrt.BorderInput,
                                    RoundedCornerShape(10.dp),
                                )
                                .background(
                                    if (on) Wrt.Accent.copy(alpha = 0.07f) else Wrt.BgDeep,
                                    RoundedCornerShape(10.dp),
                                )
                                // An existing section belongs to one radio; moving it is a
                                // different operation from editing it.
                                .clickable(enabled = existing == null) {
                                    if (on) devices.remove(r.section) else devices.add(r.section)
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            if (on) {
                                Icon(WrtIcons.Check, null, Modifier.size(13.dp), tint = Wrt.AccentInk)
                                Spacer(Modifier.size(7.dp))
                            }
                            Text(
                                "${r.section} · ${r.band}",
                                style = mono(11f, 600, if (on) Wrt.AccentInk else Wrt.TextSecondary),
                            )
                        }
                    }
                }
            }
            if (soleRadio != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        FieldLabel(stringResource(R.string.wifi_label_channel))
                        FormSelect(channel, listOf("auto") + ChannelPlan.candidates(soleRadio.band).map { "$it" }) { // i18n-keep: uci value
                            channel = it
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        FieldLabel(stringResource(R.string.wifi_label_width))
                        FormSelect(
                            ChannelPlan.widthLabel(width),
                            ChannelPlan.widths(soleRadio.htmode, soleRadio.band, store.supportedWidths[soleRadio.section])
                                .map { ChannelPlan.widthLabel(it) },
                        ) { picked ->
                            width = ChannelPlan.widths(soleRadio.htmode, soleRadio.band, store.supportedWidths[soleRadio.section])
                                .firstOrNull { ChannelPlan.widthLabel(it) == picked } ?: width
                        }
                    }
                }
                PartialSurveyNote(store, soleRadio)
                ChannelAdviceStrip(
                    store = store,
                    radio = soleRadio,
                    onUseBest = { channel = "$it" },
                    onScan = { scope.launch { store.scan(soleRadio.section) } },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.wifi_label_security))
                    val choices = securityChoices()
                    FormSelect(securityLabelOf(security), choices.map { it.first }) { label ->
                        security = choices.first { it.first == label }.second
                    }
                }
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.wifi_label_network))
                    FormSelect(network, store.interfaces.sorted().ifEmpty { listOf("lan") }) { network = it } // i18n-keep: uci network
                }
            }
            (share?.plan as? WifiQrPlan.NoCode)?.let {
                Text(it.reason.resolve(), style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp))
            }
            if (!open) {
                Column {
                    FieldLabel(stringResource(R.string.common_label_password))
                    FormTextField(
                        value = password,
                        onChange = { password = it },
                        password = true,
                        masked = !reveal,
                    ) {
                        Icon(
                            WrtIcons.Eye,
                            stringResource(if (reveal) R.string.common_cd_hide else R.string.common_cd_show),
                            Modifier.size(17.dp).clickable { reveal = !reveal },
                            tint = if (reveal) Wrt.AccentInk else Wrt.TextTertiary,
                        )
                        Icon(
                            WrtIcons.Refresh,
                            stringResource(R.string.wifi_cd_new_password),
                            Modifier.size(17.dp).clickable { password = generatePassphrase(); reveal = true },
                            tint = Wrt.TextTertiary,
                        )
                    }
                    Text(
                        when {
                            password.isEmpty() -> stringResource(R.string.wifi_password_generate)
                            password.length < 8 -> stringResource(R.string.wifi_password_short)
                            password.length >= 16 -> pluralStringResource(R.plurals.wifi_password_strong, password.length, password.length)
                            else -> pluralStringResource(R.plurals.wifi_password_chars, password.length, password.length)
                        },
                        style = sans(10.5f, 400, Wrt.TextDim),
                        modifier = Modifier.padding(top = 5.dp),
                    )
                    if (!reveal && password.isNotEmpty()) {
                        Text(
                            stringResource(R.string.wifi_password_reveal),
                            style = sans(10.5f, 400, Wrt.TextDim),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
            RadioOffNotice(
                radios = devices.filter { !store.radioEnabled(it) },
                enable = enableRadios,
                editing = existing != null,
            ) { enableRadios = !enableRadios }
            val ftPossible = com.vivekkaushik.wrtpulse.ops.MeshOps.roamingCapable(security)
            ToggleCard {
                ToggleRow(stringResource(R.string.wifi_ap_hidden), null, hidden, divider = true) { hidden = !hidden }
                ToggleRow(
                    stringResource(R.string.wifi_ap_isolation),
                    stringResource(R.string.wifi_ap_isolation_body),
                    isolate,
                    divider = true,
                ) { isolate = !isolate }
                ToggleRow(
                    stringResource(R.string.wifi_ap_ft),
                    stringResource(if (ftPossible) R.string.wifi_ap_ft_body else R.string.wifi_ap_ft_impossible),
                    ft && ftPossible,
                    divider = false,
                ) { if (ftPossible) ft = !ft }
                if (ft && ftPossible) {
                    // The domain follows the name: every AP and node carrying this SSID derives
                    // the same one, so it is shown rather than asked for. A saved AP whose
                    // domain belongs to an earlier name is said so, and the save moves it.
                    val derived = com.vivekkaushik.wrtpulse.ops.MeshOps.mobilityDomain(ssid.trim())
                    val current = existing?.mobilityDomain?.takeIf { existing.ieee80211r && it.isNotEmpty() }
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.wifi_ap_mobility_domain), style = sans(11f, 500, Wrt.TextDim), modifier = Modifier.weight(1f))
                        if (current != null && current != derived) {
                            MonoTag(current, color = Wrt.TextDim, border = Wrt.BorderFaint, size = 9f)
                            Icon(WrtIcons.ArrowRight, null, Modifier.size(11.dp), tint = Wrt.TextDim)
                        }
                        MonoTag(derived, color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.45f), size = 9f)
                    }
                    Text(
                        stringResource(
                            if (current != null && current != derived) R.string.wifi_ap_domain_moves else R.string.wifi_ap_domain_derived,
                            ssid.trim(),
                        ),
                        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
            }
            Text(
                if (editing) "$ uci set wireless.${existing?.section ?: "<new>"}.…" // i18n-keep-all: the command
                else "$ uci set wireless.<name>=wifi-iface · mode='ap'", // i18n-keep: the command
                style = mono(10f, 500, Wrt.TextDim),
            )
            problem?.let {
                Text(stringResource(it), style = sans(11.5f, 500, Wrt.Amber), modifier = Modifier.padding(top = 2.dp))
            }
            Spacer(Modifier.height(4.dp))
        }
        FormActionBar(
            pendingCount = store.pendingCount,
            countLabel = pluralStringResource(R.plurals.wifi_pending_changes, store.pendingCount, store.pendingCount),
            saveLabel = stringResource(if (editing) R.string.common_save else R.string.common_add),
            saveEnabled = problem == null,
            onCancel = onBack,
            onSave = {
                if (enableRadios) {
                    devices.filter { !store.radioEnabled(it) }
                        .forEach { store.stage(it, "disabled", "1", "0") } // i18n-keep: uci option
                }
                if (soleRadio != null) {
                    store.stage(soleRadio.section, "channel", soleRadio.channel, channel) // i18n-keep: uci option
                    if (width.isNotEmpty()) store.stage(soleRadio.section, "htmode", soleRadio.htmode, width) // i18n-keep: uci option
                }
                when {
                    existing != null -> {
                        store.stage(existing.section, "ssid", existing.ssid, ssid) // i18n-keep: uci option
                        store.stage(existing.section, "encryption", existing.encryption, security) // i18n-keep: uci option
                        store.stage(existing.section, "key", existing.key, if (open) "" else password) // i18n-keep: uci option
                        store.stage(existing.section, "network", existing.network, network) // i18n-keep: uci option
                        store.stage(existing.section, "hidden", if (existing.hidden) "1" else "0", if (hidden) "1" else "0") // i18n-keep: uci option
                        store.stage(existing.section, "isolate", if (existing.isolate) "1" else "0", if (isolate) "1" else "0") // i18n-keep: uci option
                        // Only touched when it changes, or when a renamed SSID moves its domain.
                        if (ft != existing.ieee80211r || (ft && ssid != existing.ssid)) {
                            store.stageFastTransition(existing, ft, ssid)
                        }
                    }
                    else -> {
                        draft?.let { store.removeDraft(it.id) }
                        store.addDraft(
                            devices = devices.toList(),
                            mode = "ap", // i18n-keep: uci mode

                            ssid = ssid,
                            encryption = security,
                            key = password,
                            hidden = hidden,
                            isolate = isolate,
                            network = network,
                            ft = ft,
                        )
                    }
                }
                onDone()
            },
        )
    }
}

/**
 * A radio that is switched off takes every network on it down with it — hostapd never starts,
 * no netdev appears, and the SSID simply is not there. Creating one without saying so is how
 * you end up with a network that looks configured and cannot be found.
 */
@Composable
fun RadioOffNotice(radios: List<String>, enable: Boolean, editing: Boolean, onToggle: () -> Unit) {
    if (radios.isEmpty()) return
    val names = WifiStore.names(radios).resolve()
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.Amber.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
            .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(11.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(15.dp), tint = Wrt.Amber)
            Text(
                pluralStringResource(R.plurals.wifi_radio_off_notice, radios.size, names),
                style = sans(11.5f, 400, Wrt.AmberText, lineHeight = 17.sp),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.wifi_radio_off_turn_on, names), style = sans(13f, 600))
                Text(
                    stringResource(if (editing) R.string.wifi_radio_off_adds else R.string.wifi_radio_off_included),
                    style = sans(10.5f, 400, Wrt.TextDim),
                )
            }
            WToggle(enable, onToggle)
        }
    }
}

/** "ch 11 clearest — 2 neighbors, no overlap", straight off the last survey. */
@Composable
private fun ChannelAdviceStrip(
    store: WifiStore,
    radio: WifiRadio,
    onUseBest: (Int) -> Unit,
    onScan: () -> Unit,
) {
    val cells = store.scans[radio.section]
    val width = ChannelPlan.widthOf(store.value(radio.section, "htmode", radio.htmode)) // i18n-keep: uci option
    val advice = cells?.let { ChannelPlan.advise(radio.band, it, width) }
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
            .background(Wrt.Accent.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatusDot(if (store.scanning) Wrt.Amber else Wrt.AccentInk, 6.dp, pulse = store.scanning)
        Text(
            when {
                store.scanning -> stringResource(R.string.wifi_advice_surveying, radio.band)
                advice != null -> advice.headline.resolve()
                cells != null -> stringResource(R.string.wifi_advice_nothing_heard)
                else -> stringResource(R.string.wifi_advice_survey_hint, radio.band)
            },
            style = sans(11.5f, 400, Wrt.TextPrimary.copy(alpha = 0.85f), lineHeight = 16.sp),
            modifier = Modifier.weight(1f),
        )
        if (advice != null) {
            Box(
                Modifier
                    .background(Wrt.Accent, RoundedCornerShape(7.dp))
                    .clickable { onUseBest(advice.channel) }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(stringResource(R.string.wifi_use_best), style = sans(11f, 650, Wrt.OnAccent))
            }
        }
        Text(
            stringResource(if (cells == null) R.string.common_scan else R.string.common_rescan),
            style = sans(11f, 600, if (store.scanning) Wrt.TextDim else Wrt.AccentInk),
            modifier = Modifier.clickable(enabled = !store.scanning, onClick = onScan),
        )
    }
}

/**
 * Shown when the last scan may not have been a survey — see [WifiStore.partial]. Says so in
 * plain words and offers the one that is: radio off, scan, radio up, ~20 s without this band.
 */
@Composable
fun PartialSurveyNote(store: WifiStore, radio: WifiRadio) {
    if (store.partial[radio.section] != true || store.scanning) return
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            stringResource(R.string.wifi_partial_note, radio.band),
            style = sans(10.5f, 400, Wrt.Amber, lineHeight = 15.sp),
        )
        Text(
            stringResource(R.string.wifi_partial_survey),
            style = sans(11f, 600, Wrt.AccentInk),
            modifier = Modifier.padding(top = 6.dp).clickable { confirm = true },
        )
    }
    if (confirm) {
        Dialog(onDismissRequest = { confirm = false }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                    .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                    .padding(18.dp)
            ) {
                Text(stringResource(R.string.wifi_partial_confirm_title, radio.section), style = sans(15f, 650))
                Text(
                    stringResource(R.string.wifi_partial_confirm_body, radio.band),
                    style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
                    modifier = Modifier.padding(top = 6.dp, bottom = 16.dp),
                )
                PrimaryButton(stringResource(R.string.wifi_partial_survey_now)) {
                    confirm = false
                    scope.launch { store.surveyWithRadioDown(radio.section) }
                }
                Spacer(Modifier.height(6.dp))
                GhostButton(stringResource(R.string.common_cancel), onClick = { confirm = false })

            }
        }
    }
}

// ---------------------------------------------------------------------------
// Screen 17 — client: join config
// ---------------------------------------------------------------------------

@Composable
fun ClientJoinScreen(
    store: WifiStore,
    radio: WifiRadio,
    /** The network picked from the scan, when this is a new uplink. */
    picked: ScanCell?,
    existing: WifiNetwork?,
    draft: DraftIface?,
    onBack: () -> Unit,
    onChangeNetwork: () -> Unit,
    onDone: () -> Unit,
) {
    val editing = existing != null || draft != null
    var ssid by remember(picked?.ssid) {
        mutableStateOf(existing?.ssid ?: draft?.ssid ?: picked?.ssid.orEmpty())
    }
    var security by remember(picked?.ssid) {
        mutableStateOf(
            existing?.encryption ?: draft?.encryption ?: when (picked?.encryption) {
                "OPEN" -> "none" // i18n-keep-all: scan value to uci value
                "WPA3" -> "sae" // i18n-keep-all: scan value to uci value
                else -> "psk2" // i18n-keep: uci value
            }
        )
    }
    var password by remember { mutableStateOf(existing?.key ?: draft?.key ?: "") }
    // Defaulting to a bare "wwan" would rewrite the uplink interface a router that already
    // has one is reaching the internet through.
    var ifaceName by remember {
        mutableStateOf(existing?.network?.ifEmpty { "wwan" } ?: draft?.network ?: store.freeUplinkName()) // i18n-keep: uci network
    }
    val zoneNames = store.zones.map { it.name }.filter { it.isNotEmpty() }.distinct()
    // For an existing uplink this reports where it actually sits — claiming "wan" for a
    // network no zone covers would be a comfortable lie about the router's firewall.
    var zone by remember {
        mutableStateOf(
            existing?.let { store.zoneFor(it.network) }
                ?: draft?.zone?.ifEmpty { "wan" } ?: "wan" // i18n-keep-all: zone name
        )
    }
    var uplink by remember { mutableStateOf(draft?.zone?.isNotEmpty() ?: true) }
    var repeater by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    var enableRadio by remember { mutableStateOf(existing == null) }

    val open = security == "none" // i18n-keep: uci value
    val problem = when {
        ssid.isBlank() -> R.string.wifi_client_problem_no_network
        !open && password.length !in 8..63 -> R.string.wifi_problem_wpa_length
        ifaceName.isBlank() -> R.string.wifi_client_problem_no_name
        else -> null
    }
    val previewOps = remember(ssid, security, password, ifaceName, uplink, zone) {
        buildList {
            add("+ wireless.$ifaceName=wifi-iface") // i18n-keep: uci diff
            add("+ wireless.$ifaceName.mode='sta'") // i18n-keep: uci diff
            add("+ wireless.$ifaceName.ssid='$ssid'") // i18n-keep: uci diff
            add("+ wireless.$ifaceName.encryption='$security'") // i18n-keep: uci diff
            if (!open) add("+ wireless.$ifaceName.key='••••'") // i18n-keep: uci diff
            add("+ network.$ifaceName.proto='dhcp'") // i18n-keep: uci diff
            if (uplink) add("+ firewall.@zone[$zone].network += '$ifaceName'") // i18n-keep: uci diff
        }
    }

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(
            when {
                editing && ssid.isNotBlank() -> stringResource(R.string.wifi_client_edit_title, ssid)
                editing -> stringResource(R.string.wifi_client_edit_title_blank)
                ssid.isNotBlank() -> stringResource(R.string.wifi_client_join_title, ssid)
                else -> stringResource(R.string.wifi_join_title)
            },
            onBack,
        ) {
            MonoTag("${radio.section} · ${radio.band}", size = 10.5f)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                picked?.let { SignalBars(it.bars, if (it.bars >= 2) Wrt.Green else Wrt.Amber) }
                Column(Modifier.weight(1f)) {
                    Text(ssid.ifBlank { stringResource(R.string.wifi_client_none_chosen) }, style = sans(14f, 650))
                    val securityLabel = securityLabelOf(security)
                    Text(
                        picked?.let {
                            listOf(stringResource(R.string.wifi_channel_short, "${it.channel}"), "${it.signalDbm} dBm", securityLabel) // i18n-keep: the unit
                                .joinToString(" · ")
                        } ?: securityLabel,
                        style = mono(10.5f, 500, Wrt.TextDim),
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                if (existing == null) {
                    Text(
                        stringResource(R.string.wifi_client_change),
                        style = sans(11.5f, 600, Wrt.AccentInk),
                        modifier = Modifier.clickable(onClick = onChangeNetwork),
                    )
                }
            }
            if (!open) {
                Column {
                    FieldLabel(stringResource(R.string.common_label_password))
                    FormTextField(
                        value = password,
                        onChange = { password = it },
                        password = true,
                        masked = !reveal,
                    ) {
                        Icon(
                            WrtIcons.Eye,
                            stringResource(if (reveal) R.string.common_cd_hide else R.string.common_cd_show),
                            Modifier.size(17.dp).clickable { reveal = !reveal },
                            tint = if (reveal) Wrt.AccentInk else Wrt.TextTertiary,
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.wifi_label_interface_name))
                    if (existing == null) {
                        FormTextField(ifaceName, { ifaceName = it.filter { c -> c.isLetterOrDigit() || c == '_' } })
                    } else {
                        ReadOnlyBox(ifaceName)
                    }
                }
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.wifi_label_firewall_zone))
                    if (existing == null) {
                        FormSelect(zone, zoneNames.ifEmpty { listOf("wan") }) { zone = it } // i18n-keep: zone name
                    } else {
                        ReadOnlyBox(zone.ifEmpty { stringResource(R.string.wifi_client_no_zone) })
                    }
                }
            }
            if (existing == null && store.networkExists(ifaceName)) {
                Text(
                    stringResource(R.string.wifi_client_exists, ifaceName),
                    style = sans(11.5f, 500, Wrt.Amber),
                )
            }
            if (existing != null) {
                Text(
                    stringResource(R.string.wifi_client_no_move),
                    style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                )
            }
            if (existing == null) {
                ToggleCard {
                    ToggleRow(
                        stringResource(R.string.wifi_client_uplink),
                        stringResource(R.string.wifi_client_uplink_body),
                        uplink,
                        divider = true,
                    ) { uplink = !uplink }
                    ToggleRow(
                        stringResource(R.string.wifi_client_repeater),
                        stringResource(R.string.wifi_client_repeater_body, radio.section),
                        repeater,
                        divider = false,
                    ) { repeater = !repeater }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, Wrt.BorderHair, RoundedCornerShape(12.dp))
                        .background(Wrt.BgCode, RoundedCornerShape(12.dp))
                        .padding(horizontal = 13.dp, vertical = 11.dp)
                ) {
                    Text(stringResource(R.string.wifi_client_will_run), style = mono(10.5f, 500, Wrt.TextDim, lineHeight = 18.sp))
                    previewOps.take(3).forEach {
                        Text(it, style = mono(10.5f, 500, Wrt.Green, lineHeight = 18.sp))
                    }
                    if (previewOps.size > 3) {
                        Text(
                            pluralStringResource(R.plurals.wifi_client_more_ops, previewOps.size - 3, previewOps.size - 3),
                            style = mono(10.5f, 500, Wrt.TextDim, lineHeight = 18.sp),
                        )
                    }
                }
                // The design promised an automatic fallback here. OpenWrt has no such thing,
                // so this says what actually happens instead.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, Wrt.Amber.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
                        .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(11.dp))
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(15.dp), tint = Wrt.Amber)
                    Text(
                        if (ssid.isBlank()) stringResource(R.string.wifi_client_channel_warning_blank, radio.section)
                        else stringResource(R.string.wifi_client_channel_warning, radio.section, ssid),
                        style = sans(11.5f, 400, Wrt.AmberText, lineHeight = 17.sp),
                    )
                }
            }
            RadioOffNotice(
                radios = listOf(radio.section).filter { !store.radioEnabled(it) },
                enable = enableRadio,
                editing = existing != null,
            ) { enableRadio = !enableRadio }
            problem?.let { Text(stringResource(it), style = sans(11.5f, 500, Wrt.Amber)) }
            Spacer(Modifier.height(4.dp))
        }
        FormActionBar(
            pendingCount = store.pendingCount,
            countLabel = pluralStringResource(R.plurals.wifi_pending_changes, store.pendingCount, store.pendingCount),
            saveLabel = stringResource(if (editing) R.string.common_save else R.string.common_add),
            saveEnabled = problem == null,
            onCancel = onBack,
            onSave = {
                if (enableRadio && !store.radioEnabled(radio.section)) {
                    store.stage(radio.section, "disabled", "1", "0") // i18n-keep: uci option
                }
                if (existing != null) {
                    store.stage(existing.section, "ssid", existing.ssid, ssid) // i18n-keep: uci option
                    store.stage(existing.section, "encryption", existing.encryption, security) // i18n-keep: uci option
                    store.stage(existing.section, "key", existing.key, if (open) "" else password) // i18n-keep: uci option
                } else {
                    draft?.let { store.removeDraft(it.id) }
                    store.addDraft(
                        devices = listOf(radio.section),
                        mode = "sta", // i18n-keep: uci mode
                        ssid = ssid,
                        encryption = security,
                        key = password,
                        network = ifaceName,
                        zone = if (uplink) zone else "",   // opting out is explicit
                    )
                    if (repeater) {
                        store.addDraft(
                            devices = listOf(radio.section),
                            mode = "ap", // i18n-keep: uci mode
                            ssid = ssid,
                            encryption = security,
                            key = password,
                            network = "lan", // i18n-keep: uci network

                        )
                    }
                }
                onDone()
            },
        )
    }
}

@Composable
private fun ReadOnlyBox(value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .height(42.dp)
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(value, style = mono(12.5f, 500, Wrt.TextSecondary))
    }
}

/**
 * What a long-press reveals: the section exactly as uci has it. Passphrases are hidden until
 * asked for — everywhere else in the app a key sits behind an eye, and a config dump is a
 * worse place than most to print one unprompted.
 */
@Composable
fun UciSheetContent(section: String, text: String?, onDismiss: () -> Unit) {
    var reveal by remember(section) { mutableStateOf(false) }
    val hasSecret = text.orEmpty().lineSequence().any { it.isSecret() }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.wifi_uci_title), style = sans(16f, 650))
            FlexSpacer()
            Text("wireless.$section", style = mono(10.5f, 500, Wrt.TextDim)) // i18n-keep: uci path
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(12.dp))
                .background(Wrt.BgCode, RoundedCornerShape(12.dp))
                .padding(horizontal = 13.dp, vertical = 12.dp)
        ) {
            if (text == null) {
                Text(stringResource(R.string.wifi_uci_reading), style = mono(11f, 500, Wrt.TextDim))
            } else {
                text.trim().lines().forEach { line ->
                    Text(
                        if (reveal) line else line.masked(),
                        style = mono(11f, 500, Wrt.TextPrimary, lineHeight = 19.sp),
                    )
                }
            }
        }
        if (hasSecret) {
            Row(
                Modifier.padding(top = 10.dp).clickable { reveal = !reveal },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Icon(
                    WrtIcons.Eye,
                    null,
                    Modifier.size(15.dp),
                    tint = if (reveal) Wrt.AccentInk else Wrt.TextTertiary,
                )
                Text(
                    stringResource(if (reveal) R.string.wifi_uci_hide_key else R.string.wifi_uci_show_key),
                    style = sans(12f, 600, if (reveal) Wrt.AccentInk else Wrt.TextSecondary),
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        com.vivekkaushik.wrtpulse.ui.GhostButton(stringResource(R.string.common_close), onClick = onDismiss)
    }
}

private fun String.isSecret() = Regex("\\.(key|password|passphrase)=").containsMatchIn(this) // i18n-keep: uci option names

private fun String.masked(): String {
    if (!isSecret()) return this
    val quote = indexOf('\'')
    return if (quote < 0) this else substring(0, quote + 1) + "••••••••" + "'"
}

/**
 * The Network tab. Everything wireless moved to its own page, so this is a list of what the
 * tab covers rather than a screen in its own right.
 */
@Composable
fun NetworkHomeScreen(
    ticker: com.vivekkaushik.wrtpulse.data.LiveTicker,
    store: WifiStore?,
    lan: com.vivekkaushik.wrtpulse.data.LanStore?,
    wan: com.vivekkaushik.wrtpulse.data.WanStore?,
    live: com.vivekkaushik.wrtpulse.data.Telemetry?,
    liveLatencyMs: Int?,
    routerName: String,
    onRouterTap: () -> Unit,
    onOpenLan: () -> Unit,
    onOpenWan: () -> Unit,
    onOpenWireless: () -> Unit,
    onOpenFirewall: () -> Unit = {},
    firewall: com.vivekkaushik.wrtpulse.data.FirewallStore? = null,
    onOpenRoutes: () -> Unit = {},
    routes: com.vivekkaushik.wrtpulse.data.RouteStore? = null,
    onOpenMesh: () -> Unit = {},
    mesh: com.vivekkaushik.wrtpulse.data.MeshStore? = null,
    /** The connected router's saved row, for the mesh card to say node or primary. */
    meshRow: com.vivekkaushik.wrtpulse.db.RouterEntity? = null,
    meshNodeCount: Int = 0,
    onOpenWireGuard: () -> Unit = {},
    wireguard: com.vivekkaushik.wrtpulse.data.WireGuardStore? = null,
    onOpenAdblock: () -> Unit = {},
    adblock: com.vivekkaushik.wrtpulse.data.AdblockStore? = null,
    onOpenDnsRecords: () -> Unit = {},
    dnsRecords: com.vivekkaushik.wrtpulse.data.DnsRecordsStore? = null,
    onOpenLinkTest: () -> Unit = {},
    selected: Any? = null,
) {
    // The LAN card's chips are read state, so the tab's landing page is what pays for the
    // round trip — by the time the LAN screen opens, its data is already there.
    // Kept live, not read once: the WAN chip here is the first thing that lies when an
    // uplink drops, and it used to keep lying until the app was restarted.
    com.vivekkaushik.wrtpulse.ui.LiveRefresh(wan, WAN_REFRESH_MS)
    com.vivekkaushik.wrtpulse.ui.LiveRefresh(lan, LAN_REFRESH_MS)
    // The WireGuard card's line is read once each time this page shows, not on a timer: its
    // own page keeps it live while it is open.
    androidx.compose.runtime.LaunchedEffect(wireguard) { wireguard?.load() }
    // The same for the ad-blocking card: adblock's status, which is cheap. Its report isn't read here.
    androidx.compose.runtime.LaunchedEffect(adblock) { adblock?.load() }
    androidx.compose.runtime.LaunchedEffect(dnsRecords) { dnsRecords?.load() }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        com.vivekkaushik.wrtpulse.ui.ConnectionTopBar(
            routerName = routerName,
            latencyMs = liveLatencyMs ?: ticker.latencyMs,
            onRouterTap = onRouterTap,
        )
        // Scrolls: five cards fit a phone upright and not sideways, where the bottom ones
        // were simply off the screen with no way to reach them.
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val lanSel = selected == WifiRoute.Lan
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(
                        1.dp,
                        when {
                            lanSel -> Wrt.AccentInk.copy(alpha = 0.55f)
                            selected == null -> Wrt.AccentInk.copy(alpha = 0.4f)
                            else -> Wrt.BorderCard
                        },
                        RoundedCornerShape(14.dp),
                    )
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .let { if (lanSel) it.background(Wrt.Accent.copy(alpha = 0.07f), RoundedCornerShape(14.dp)) else it }
                    .clickable(onClick = onOpenLan)
                    .padding(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier
                            .size(38.dp)
                            .border(1.dp, Wrt.BorderIcon, RoundedCornerShape(10.dp))
                            .background(Wrt.BgDeep, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(WrtIcons.Lan, null, Modifier.size(20.dp), tint = Wrt.AccentInk)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.lan_title), style = sans(14.5f, 650))
                        Text(
                            stringResource(R.string.network_hub_lan_body),
                            style = sans(11f, 400, Wrt.TextDim),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    if (lan != null && lan.pendingCount > 0) StatusDot(Wrt.AccentInk, 6.dp)
                    Icon(WrtIcons.ChevronRight, null, Modifier.size(14.dp), tint = Wrt.TextDim)
                }
                Row(
                    Modifier.padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val subnet = lan?.let { store ->
                        store.net?.ipaddr?.takeIf { it.isNotEmpty() }?.let { "$it/${store.prefix}" }
                    }
                    InfoChip(subnet ?: stringResource(R.string.network_hub_reading))
                    if (lan != null && lan.loaded) {
                        val healthy = lan.dhcpOn && lan.dnsmasqRunning
                        val tone = if (healthy) Wrt.Green else Wrt.Amber
                        InfoChip(
                            text = stringResource(
                                when {
                                    !lan.dhcpOn -> R.string.network_hub_dhcp_off
                                    !lan.dnsmasqRunning -> R.string.network_hub_dnsmasq_stopped
                                    else -> R.string.network_hub_dhcp_active
                                },
                            ),
                            color = tone,
                            border = tone.copy(alpha = 0.4f),
                            dot = tone,
                        )
                        InfoChip(pluralStringResource(R.plurals.network_hub_leases, lan.leases.size, lan.leases.size))
                    }
                }
            }
            val wanRows = wan?.wanRows().orEmpty()
            val upstream = wanRows.firstOrNull { it.up } ?: wanRows.firstOrNull()
            val wanSel = selected == WifiRoute.Wan
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(
                        1.dp,
                        when {
                            wanSel -> Wrt.AccentInk.copy(alpha = 0.55f)
                            selected == null -> Wrt.AccentInk.copy(alpha = 0.4f)
                            else -> Wrt.BorderCard
                        },
                        RoundedCornerShape(14.dp),
                    )
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .let { if (wanSel) it.background(Wrt.Accent.copy(alpha = 0.07f), RoundedCornerShape(14.dp)) else it }
                    .clickable(onClick = onOpenWan)
                    .padding(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier
                            .size(38.dp)
                            .border(1.dp, Wrt.BorderIcon, RoundedCornerShape(10.dp))
                            .background(Wrt.BgDeep, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(WrtIcons.Network, null, Modifier.size(20.dp), tint = Wrt.AccentInk)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.wan_title), style = sans(14.5f, 650))
                        Text(
                            wanSummary(wan, wanRows.size),
                            style = sans(11f, 400, Wrt.TextDim),
                            modifier = Modifier.padding(top = 2.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (wan != null && wan.pendingCount > 0) StatusDot(Wrt.AccentInk, 6.dp)
                    Icon(WrtIcons.ChevronRight, null, Modifier.size(14.dp), tint = Wrt.TextDim)
                }
                if (upstream != null) {
                    Row(
                        Modifier.padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val tone = if (upstream.up) Wrt.Green else Wrt.Amber
                        InfoChip(
                            text = stringResource(if (upstream.up) R.string.network_hub_wan_connected else R.string.network_hub_wan_down),
                            color = tone,
                            border = tone.copy(alpha = 0.4f),
                            dot = tone,
                        )
                        upstream.address.takeIf { it.isNotEmpty() }?.let { InfoChip(it) }
                        upstream.v6Prefix.takeIf { it.isNotEmpty() }?.let {
                            InfoChip("PD ${it.substringAfter("::")}".ifBlank { "PD" }) // i18n-keep-all: IPv6 prefix delegation, the standard's abbreviation
                        }
                    }
                    live?.rates?.get(upstream.device)?.let { (down, up) ->
                        Row(
                            Modifier.fillMaxWidth().padding(top = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            com.vivekkaushik.wrtpulse.ui.Sparkline(
                                live.down.toList(),
                                Wrt.AccentInk,
                                Modifier.weight(1f).height(20.dp),
                                // Mbps against the fixed 18 default clipped the moment the
                                // line went faster than that; the shape is what this card is
                                // for, so it scales to its own peak.
                                maxY = 0f,
                            )
                            Text("↓ ${"%.1f".format(down)} Mbps", style = mono(11f, 600, Wrt.AccentInk)) // i18n-keep-all: the unit
                        }
                    }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (selected == WifiRoute.Interfaces) Wrt.AccentInk.copy(alpha = 0.55f) else Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .let { if (selected == WifiRoute.Interfaces) it.background(Wrt.Accent.copy(alpha = 0.07f), RoundedCornerShape(14.dp)) else it }
                    .clickable(onClick = onOpenWireless)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(WrtIcons.RadioWaves, null, Modifier.size(19.dp), tint = Wrt.AccentInk)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.wifi_title), style = sans(14.5f, 650))
                    Text(
                        wirelessSummary(store),
                        style = mono(10.5f, 500, if (store?.radios?.any { !store.radioEnabled(it.section) } == true) Wrt.Amber else Wrt.TextDim),
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                if (store != null && store.pendingCount > 0) StatusDot(Wrt.AccentInk, 6.dp)
                Icon(WrtIcons.ChevronRight, null, Modifier.size(14.dp), tint = Wrt.TextDim)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (selected == WifiRoute.Firewall) Wrt.AccentInk.copy(alpha = 0.55f) else Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .let { if (selected == WifiRoute.Firewall) it.background(Wrt.Accent.copy(alpha = 0.07f), RoundedCornerShape(14.dp)) else it }
                    .clickable(onClick = onOpenFirewall)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(WrtIcons.Shield, null, Modifier.size(19.dp), tint = Wrt.AccentInk)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.firewall_title), style = sans(14.5f, 650))
                    Text(
                        firewallSummary(firewall),
                        style = mono(10.5f, 500, Wrt.TextDim),
                        modifier = Modifier.padding(top = 3.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (firewall != null && firewall.pendingCount > 0) StatusDot(Wrt.AccentInk, 6.dp)
                Icon(WrtIcons.ChevronRight, null, Modifier.size(14.dp), tint = Wrt.TextDim)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (selected == WifiRoute.DnsRecords) Wrt.AccentInk.copy(alpha = 0.55f) else Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .let { if (selected == WifiRoute.DnsRecords) it.background(Wrt.Accent.copy(alpha = 0.07f), RoundedCornerShape(14.dp)) else it }
                    .clickable(onClick = onOpenDnsRecords)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(WrtIcons.Tag, null, Modifier.size(19.dp), tint = Wrt.AccentInk)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.dnsrec_title), style = sans(14.5f, 650))
                    Text(
                        when {
                            dnsRecords == null -> stringResource(R.string.network_hub_not_connected)
                            !dnsRecords.loaded -> dnsRecords.error?.resolve() ?: stringResource(R.string.network_hub_reading)
                            else -> com.vivekkaushik.wrtpulse.ops.DnsRecords.hubSummary(dnsRecords.state).resolve()
                        },
                        style = mono(10.5f, 500, Wrt.TextDim),
                        modifier = Modifier.padding(top = 3.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (dnsRecords != null && dnsRecords.pendingCount > 0) StatusDot(Wrt.AccentInk, 6.dp)
                Icon(WrtIcons.ChevronRight, null, Modifier.size(14.dp), tint = Wrt.TextDim)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (selected == WifiRoute.Adblock) Wrt.AccentInk.copy(alpha = 0.55f) else Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .let { if (selected == WifiRoute.Adblock) it.background(Wrt.Accent.copy(alpha = 0.07f), RoundedCornerShape(14.dp)) else it }
                    .clickable(onClick = onOpenAdblock)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(WrtIcons.Funnel, null, Modifier.size(19.dp), tint = Wrt.AccentInk)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.adblock_title), style = sans(14.5f, 650))
                    val abState = adblock?.state?.takeIf { adblock.loaded }
                    Text(
                        adblockSummary(adblock),
                        style = mono(
                            10.5f, 500,
                            if (abState != null && com.vivekkaushik.wrtpulse.ops.Adblock.hubWarns(abState)) Wrt.Amber else Wrt.TextDim,
                        ),
                        modifier = Modifier.padding(top = 3.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(WrtIcons.ChevronRight, null, Modifier.size(14.dp), tint = Wrt.TextDim)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (selected == WifiRoute.LinkTest) Wrt.AccentInk.copy(alpha = 0.55f) else Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .let { if (selected == WifiRoute.LinkTest) it.background(Wrt.Accent.copy(alpha = 0.07f), RoundedCornerShape(14.dp)) else it }
                    .clickable(onClick = onOpenLinkTest)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(WrtIcons.Gauge, null, Modifier.size(19.dp), tint = Wrt.AccentInk)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.link_title), style = sans(14.5f, 650))
                    Text(
                        stringResource(R.string.network_hub_link_body),
                        style = mono(10.5f, 500, Wrt.TextDim),
                        modifier = Modifier.padding(top = 3.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(WrtIcons.ChevronRight, null, Modifier.size(14.dp), tint = Wrt.TextDim)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (selected == WifiRoute.WireGuard) Wrt.AccentInk.copy(alpha = 0.55f) else Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .let { if (selected == WifiRoute.WireGuard) it.background(Wrt.Accent.copy(alpha = 0.07f), RoundedCornerShape(14.dp)) else it }
                    .clickable(onClick = onOpenWireGuard)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(WrtIcons.Key, null, Modifier.size(19.dp), tint = Wrt.AccentInk)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.wireguard_title), style = sans(14.5f, 650))
                    val wgState = wireguard?.state?.takeIf { wireguard.loaded }
                    Text(
                        wireguardSummary(wireguard),
                        style = mono(
                            10.5f, 500,
                            if (wgState != null && com.vivekkaushik.wrtpulse.ops.WireGuard.hubWarns(wgState)) Wrt.Amber else Wrt.TextDim,
                        ),
                        modifier = Modifier.padding(top = 3.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(WrtIcons.ChevronRight, null, Modifier.size(14.dp), tint = Wrt.TextDim)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (selected == WifiRoute.Routes) Wrt.AccentInk.copy(alpha = 0.55f) else Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .let { if (selected == WifiRoute.Routes) it.background(Wrt.Accent.copy(alpha = 0.07f), RoundedCornerShape(14.dp)) else it }
                    .clickable(onClick = onOpenRoutes)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(WrtIcons.Forwarding, null, Modifier.size(19.dp), tint = Wrt.AccentInk)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.routes_title), style = sans(14.5f, 650))
                    Text(
                        routesSummary(routes),
                        style = mono(10.5f, 500, Wrt.TextDim),
                        modifier = Modifier.padding(top = 3.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (routes != null && routes.pendingCount > 0) StatusDot(Wrt.AccentInk, 6.dp)
                Icon(WrtIcons.ChevronRight, null, Modifier.size(14.dp), tint = Wrt.TextDim)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (selected == WifiRoute.Mesh) Wrt.AccentInk.copy(alpha = 0.55f) else Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .let { if (selected == WifiRoute.Mesh) it.background(Wrt.Accent.copy(alpha = 0.07f), RoundedCornerShape(14.dp)) else it }
                    .clickable(onClick = onOpenMesh)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(WrtIcons.Mesh, null, Modifier.size(19.dp), tint = Wrt.AccentInk)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.mesh_title), style = sans(14.5f, 650))

                    Text(
                        meshSummary(mesh, meshRow, meshNodeCount),
                        style = mono(10.5f, 500, Wrt.TextDim),
                        modifier = Modifier.padding(top = 3.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(WrtIcons.ChevronRight, null, Modifier.size(14.dp), tint = Wrt.TextDim)
            }
        }
    }
}

/** "node of Attic" / "2 nodes · hand-off on" — the section's shape before going in. */
@Composable
private fun meshSummary(
    mesh: com.vivekkaushik.wrtpulse.data.MeshStore?,
    row: com.vivekkaushik.wrtpulse.db.RouterEntity?,
    nodes: Int,
): String {
    if (mesh == null) return stringResource(R.string.network_hub_not_connected)
    if (row?.isMeshNode == true) {
        return com.vivekkaushik.wrtpulse.ops.Backhaul.of(row.meshBackhaul)?.let { stringResource(R.string.network_hub_mesh_node, stringResource(it.inline)) }
            ?: stringResource(R.string.network_hub_mesh_node_unknown)
    }
    if (!mesh.loaded) return mesh.error?.resolve() ?: stringResource(R.string.network_hub_mesh_idle)
    val parts = mutableListOf<String>()
    parts += if (nodes == 0) stringResource(R.string.network_hub_mesh_no_nodes)
        else pluralStringResource(R.plurals.network_hub_mesh_nodes, nodes, nodes)
    parts += stringResource(if (mesh.roamingOn) R.string.network_hub_mesh_handoff_on else R.string.network_hub_mesh_handoff_off)
    if (mesh.meshIface != null) {
        parts += stringResource(if (mesh.meshUp) R.string.network_hub_mesh_link_up else R.string.network_hub_mesh_link_down)
    }
    return parts.joinToString(" · ")
}

/** "adblock · on · 76,412 names", "AdGuard Home · running", or that there is no blocker. */
@Composable
private fun adblockSummary(ab: com.vivekkaushik.wrtpulse.data.AdblockStore?): String {
    if (ab == null) return stringResource(R.string.network_hub_not_connected)
    val state = ab.state
    if (!ab.loaded || state == null) return ab.error?.resolve() ?: stringResource(R.string.network_hub_reading)
    return com.vivekkaushik.wrtpulse.ops.Adblock.hubSummary(state).resolve()
}

/** "wg0 up · 2 of 3 peers seen in 24 h", or that there is no WireGuard at all. */
@Composable
private fun wireguardSummary(wg: com.vivekkaushik.wrtpulse.data.WireGuardStore?): String {
    // No router: the demo router's wg0, which the page shows too.
    if (wg == null) return com.vivekkaushik.wrtpulse.ops.WireGuard.hubSummary(com.vivekkaushik.wrtpulse.data.Demo.wg).resolve()
    val state = wg.state
    if (!wg.loaded || state == null) return wg.error?.resolve() ?: stringResource(R.string.network_hub_reading)
    return com.vivekkaushik.wrtpulse.ops.WireGuard.hubSummary(state).resolve()
}

/** "3 routes · 2 in kernel" — the section's shape before going in. */
@Composable
private fun routesSummary(routes: com.vivekkaushik.wrtpulse.data.RouteStore?): String {
    if (routes == null) return stringResource(R.string.network_hub_not_connected)
    if (!routes.loaded) return routes.error?.resolve() ?: stringResource(R.string.network_hub_opens_to_read)
    val rows = routes.rows().filter { !it.deleting }
    if (rows.isEmpty()) {
        return pluralStringResource(R.plurals.network_hub_routes_none, routes.kernel.size, routes.kernel.size)
    }
    val live = rows.count { it.live != null }
    return pluralStringResource(R.plurals.network_hub_routes, rows.size, rows.size, live)
}

/** "fw4 · 3 forwards · 12 rules" — the section's shape before going in. */
@Composable
private fun firewallSummary(fw: com.vivekkaushik.wrtpulse.data.FirewallStore?): String {
    if (fw == null) return stringResource(R.string.network_hub_not_connected)
    if (!fw.loaded) return fw.error?.resolve() ?: stringResource(R.string.network_hub_opens_to_read)
    val f = fw.forwardRows().count { it.enabled }
    val r = fw.ruleRows().size
    return listOfNotNull(
        fw.engine?.engine,
        pluralStringResource(R.plurals.network_hub_forwards, f, f),
        pluralStringResource(R.plurals.network_hub_rules, r, r),
        if (fw.dmz().enabled) stringResource(R.string.network_hub_dmz_on) else null,
    ).joinToString(" · ")
}

/** "wan pppoe · wan6 dhcpv6" — which uplinks exist, without opening the screen. */
@Composable
private fun wanSummary(wan: com.vivekkaushik.wrtpulse.data.WanStore?, count: Int): String {
    if (wan == null) return stringResource(R.string.network_hub_not_connected)
    if (!wan.loaded) return wan.error?.resolve() ?: stringResource(R.string.network_hub_reading)
    val rows = wan.wanRows()
    if (rows.isEmpty()) return stringResource(R.string.network_hub_wan_none)
    return rows.map { row ->
        // The section and its protocol's name, both OpenWrt's.
        val line = row.section + " " + com.vivekkaushik.wrtpulse.data.WanStore.protoLabel(row.proto).resolve().lowercase()
        if (row.primary && count > 1) stringResource(R.string.network_hub_wan_primary, line) else line
    }.joinToString(" · ")
}

/** "3 interfaces · 2 radios · radio0 off" — enough to know whether to go in. */
@Composable
private fun wirelessSummary(store: WifiStore?): String {
    if (store == null) return stringResource(R.string.network_hub_not_connected)
    if (!store.loaded) return store.error?.resolve() ?: stringResource(R.string.network_hub_reading)
    val ifaces = store.networks.size + store.drafts.size
    val off = store.radios.filter { !store.radioEnabled(it.section) }.map { it.section }
    return listOfNotNull(
        pluralStringResource(R.plurals.network_hub_wifi_interfaces, ifaces, ifaces),
        pluralStringResource(R.plurals.network_hub_wifi_radios, store.radios.size, store.radios.size),
        if (off.isEmpty()) null else stringResource(R.string.network_hub_wifi_off, off.joinToString(", ")),
    ).joinToString(" · ")
}

/** One radio as a row on the Wireless page: state at a glance, tap for its settings. */
@Composable
private fun RadioRow(store: WifiStore, radio: WifiRadio, onClick: () -> Unit) {
    val on = store.radioEnabled(radio.section)
    val channel = store.value(radio.section, "channel", radio.channel) // i18n-keep: uci option
    val nets = store.networks.count { it.device == radio.section }
    Row(
        Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (on) Wrt.BorderCard else Wrt.Amber.copy(alpha = 0.4f),
                RoundedCornerShape(13.dp),
            )
            .background(if (on) Wrt.BgCard else Wrt.BgCardDim, RoundedCornerShape(13.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(radio.section, style = sans(13.5f, 650, if (on) Wrt.TextPrimary else Wrt.TextSecondary))
                MonoTag(radio.band, size = 9f)
                if (!on) Badge(stringResource(R.string.wifi_badge_off), Wrt.Amber)
            }
            Text(
                if (on) pluralStringResource(R.plurals.wifi_radio_row_on, nets, channel, ChannelPlan.widthLabel(radio.htmode), nets)
                else pluralStringResource(R.plurals.wifi_radio_row_off, nets, nets),
                style = mono(10.5f, 500, if (on) Wrt.TextDim else Wrt.Amber),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        // The toggle that was missing when an SSID sat on a dead radio looking healthy.
        WToggle(on) {
            store.stage(radio.section, "disabled", if (radio.disabled) "1" else "0", if (on) "1" else "0") // i18n-keep: uci option
        }
        Icon(WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.TextDim)
    }
}

// ---------------------------------------------------------------------------
// The Network tab: radio view, interface list, and the add / edit flow
// ---------------------------------------------------------------------------

/** Link state is what people watch: an unplugged WAN should read as down within seconds. */
const val WAN_REFRESH_MS = 5_000L

/** Leases and neighbours move slowly, and the LAN read is the heavier batch. */
const val LAN_REFRESH_MS = 10_000L

/** On-air status and client counts, so a radio going quiet shows up. */
const val WIFI_REFRESH_MS = 8_000L

private sealed interface WifiRoute {
    /** The Network tab itself — a list of what the tab covers, nothing wireless inline. */
    data object Home : WifiRoute
    data object Lan : WifiRoute
    data object Wan : WifiRoute
    data object Firewall : WifiRoute
    /** DNS records: a hub page, so the tab bar stays. */
    data object DnsRecords : WifiRoute
    /** DNS ad-blocking: a hub page, so the tab bar stays. */
    data object Adblock : WifiRoute
    data object LinkTest : WifiRoute
    /** VPN · WireGuard: a hub page, so the tab bar stays. */
    data object WireGuard : WifiRoute
    data object Routes : WifiRoute
    data object Interfaces : WifiRoute
    data class Radio(val section: String) : WifiRoute
    data class ClientScan(val radio: String) : WifiRoute
    data class ClientJoin(val radio: String, val cell: ScanCell?, val section: String?, val draftId: Int?) : WifiRoute
    data class ApForm(val radio: String, val section: String?, val draftId: Int?) : WifiRoute
    /** The mesh page: nodes, hand-off, the mesh link — a hub, so the tab bar stays. */
    data object Mesh : WifiRoute
    /** The join wizard, over the whole screen. */
    data class MeshJoin(val primary: String) : WifiRoute
    data object MeshLeave : WifiRoute
    /** The add-a-node guide on the primary, over the whole screen. */
    data object MeshAddNode : WifiRoute
}

@Composable
fun WifiSection(
    ticker: com.vivekkaushik.wrtpulse.data.LiveTicker,
    store: WifiStore?,
    lan: com.vivekkaushik.wrtpulse.data.LanStore?,
    wan: com.vivekkaushik.wrtpulse.data.WanStore?,
    firewall: com.vivekkaushik.wrtpulse.data.FirewallStore? = null,
    routes: com.vivekkaushik.wrtpulse.data.RouteStore? = null,
    wireguard: com.vivekkaushik.wrtpulse.data.WireGuardStore? = null,
    upnp: com.vivekkaushik.wrtpulse.data.UpnpStore? = null,
    adblock: com.vivekkaushik.wrtpulse.data.AdblockStore? = null,
    linkTest: com.vivekkaushik.wrtpulse.data.LinkTestStore? = null,
    sqm: com.vivekkaushik.wrtpulse.data.SqmStore? = null,
    ddns: com.vivekkaushik.wrtpulse.data.DdnsStore? = null,
    dns: com.vivekkaushik.wrtpulse.data.DnsStore? = null,
    dnsRecords: com.vivekkaushik.wrtpulse.data.DnsRecordsStore? = null,
    live: com.vivekkaushik.wrtpulse.data.Telemetry?,
    liveLatencyMs: Int?,
    routerName: String,
    pendingCount: Int,
    onRouterTap: () -> Unit,
    onReviewApply: () -> Unit,
    onRevert: () -> Unit,
    /** The router changed its own address — the saved entry has to follow it. */
    onLanMoved: (String) -> Unit,
    /** Full-screen steps hide the tab bar, the way the design draws them. */
    onFullScreen: (Boolean) -> Unit,
    /** The mesh page's stores and the app-level writes it needs; null on a demo screen. */
    meshHooks: MeshHooks? = null,
) {
    // A real stack: back inside the Network tab has to step through the flow, not leave it.
    val twoPanes = com.vivekkaushik.wrtpulse.ui.theme.LocalWindowLayout.current.twoPanes
    val stack = remember { mutableStateListOf<WifiRoute>(WifiRoute.Home) }
    val route = stack.last()
    val active = if (twoPanes && route is WifiRoute.Home) WifiRoute.Wan else route
    fun push(next: WifiRoute) { stack.add(next) }
    fun openHub(next: WifiRoute) {
        if (twoPanes) { stack.clear(); stack.add(WifiRoute.Home); stack.add(next) } else push(next)
    }
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun resetTo(next: WifiRoute) { stack.clear(); stack.add(next) }
    var addingOn by remember { mutableStateOf<String?>(null) }
    var uciSection by remember { mutableStateOf<String?>(null) }
    var uciText by remember { mutableStateOf<com.vivekkaushik.wrtpulse.text.UiText?>(null) }
    // The access point on the share sheet. The section outlives the sheet's closing so the
    // sheet slides away with its content still in it.
    var shareSection by remember { mutableStateOf<String?>(null) }
    var shareOpen by remember { mutableStateOf(false) }
    fun openShare(section: String) { shareSection = section; shareOpen = true }
    val radios = store?.radios?.toList().orEmpty()

    fun radioOf(section: String) = radios.firstOrNull { it.section == section } ?: radios.first()

    // The Wireless and LAN pages are still tab-level screens; only the steps past them
    // take over the whole display.
    val fullScreen = route !is WifiRoute.Home && route !is WifiRoute.Interfaces &&
        route !is WifiRoute.Lan && route !is WifiRoute.Wan && route !is WifiRoute.Firewall &&
        route !is WifiRoute.Routes && route !is WifiRoute.Mesh && route !is WifiRoute.WireGuard &&
        route !is WifiRoute.DnsRecords && route !is WifiRoute.Adblock && route !is WifiRoute.LinkTest
    // The join in progress, if any. Lives here so a recomposition of the route does not lose it.
    var join by remember { mutableStateOf<com.vivekkaushik.wrtpulse.data.MeshJoin?>(null) }
    // The cable setup a join through the primary came from, for its persist and its release.
    var setup by remember { mutableStateOf<com.vivekkaushik.wrtpulse.data.NodeSetup?>(null) }
    androidx.compose.runtime.LaunchedEffect(fullScreen, twoPanes) { onFullScreen(!twoPanes && fullScreen) }

    // A router swap resets the flow — the sections it referred to are gone.
    androidx.compose.runtime.LaunchedEffect(store) { resetTo(WifiRoute.Home); shareOpen = false }

    // The app was sent to this router to make it a node: open the join straight away. After
    // the reset above, so the stack is Home → Mesh → Join and back walks it sensibly.
    androidx.compose.runtime.LaunchedEffect(meshHooks?.pendingJoin?.identity, store) {
        val primary = meshHooks?.pendingJoin ?: return@LaunchedEffect
        if (store == null) return@LaunchedEffect
        meshHooks.consumePendingJoin()
        val j = meshHooks.newJoin(primary) ?: return@LaunchedEffect
        join = j
        resetTo(WifiRoute.Home)
        push(WifiRoute.Mesh)
        push(WifiRoute.MeshJoin(primary.identity))
    }

    androidx.activity.compose.BackHandler(
        enabled = shareOpen || uciSection != null || addingOn != null || stack.size > if (twoPanes) 2 else 1,
    ) {
        when {
            shareOpen -> shareOpen = false
            uciSection != null -> uciSection = null
            addingOn != null -> addingOn = null
            else -> pop()
        }
    }

    androidx.compose.runtime.LaunchedEffect(uciSection) {
        val section = uciSection
        uciText = null
        if (section != null && store != null) uciText = store.showSection(section)
    }

    fun openEdit(section: String?, draftId: Int?, radioHint: String?) {
        if (store == null) return
        val net = section?.let { s -> store.networks.firstOrNull { it.section == s } }
        // The mesh backhaul is managed from the Mesh page; here it only shows its lines.
        if (net?.isMesh == true) { uciSection = net.section; return }
        val draft = draftId?.let { id -> store.drafts.firstOrNull { it.id == id } }
        val radio = net?.device ?: draft?.devices?.firstOrNull() ?: radioHint ?: radios.firstOrNull()?.section
        if (radio == null) return
        push(
            if (net?.isClient ?: draft?.isClient ?: false) {
                WifiRoute.ClientJoin(radio, null, section, draftId)
            } else {
                WifiRoute.ApForm(radio, section, draftId)
            }
        )
    }

    val selectedHub = when (active) {
        WifiRoute.Lan -> WifiRoute.Lan
        WifiRoute.Wan -> WifiRoute.Wan
        WifiRoute.Interfaces, is WifiRoute.Radio, is WifiRoute.ClientScan, is WifiRoute.ClientJoin, is WifiRoute.ApForm -> WifiRoute.Interfaces
        WifiRoute.Firewall -> WifiRoute.Firewall
        WifiRoute.DnsRecords -> WifiRoute.DnsRecords
        WifiRoute.Adblock -> WifiRoute.Adblock
        WifiRoute.LinkTest -> WifiRoute.LinkTest
        WifiRoute.WireGuard -> WifiRoute.WireGuard
        WifiRoute.Routes -> WifiRoute.Routes
        WifiRoute.Mesh, is WifiRoute.MeshJoin, WifiRoute.MeshLeave, WifiRoute.MeshAddNode -> WifiRoute.Mesh
        WifiRoute.Home -> null
    }
    val hub: @Composable (WifiRoute?) -> Unit = { selected ->
        NetworkHomeScreen(
            ticker = ticker,
            store = store,
            lan = lan,
            wan = wan,
            firewall = firewall,
            live = live,
            liveLatencyMs = liveLatencyMs,
            routerName = routerName,
            onRouterTap = onRouterTap,
            onOpenLan = { openHub(WifiRoute.Lan) },
            onOpenWan = { openHub(WifiRoute.Wan) },
            onOpenWireless = { openHub(WifiRoute.Interfaces) },
            onOpenFirewall = { openHub(WifiRoute.Firewall) },
            onOpenRoutes = { openHub(WifiRoute.Routes) },
            routes = routes,
            onOpenMesh = { openHub(WifiRoute.Mesh) },
            mesh = meshHooks?.store,
            meshRow = meshHooks?.current,
            meshNodeCount = meshHooks?.let { h ->
                h.saved.count { it.meshPrimary == h.store?.identity } + (h.store?.strayPeers()?.size ?: 0)
            } ?: 0,
            onOpenWireGuard = { openHub(WifiRoute.WireGuard) },
            wireguard = wireguard,
            onOpenAdblock = { openHub(WifiRoute.Adblock) },
            adblock = adblock,
            onOpenDnsRecords = { openHub(WifiRoute.DnsRecords) },
            dnsRecords = dnsRecords,
            onOpenLinkTest = { openHub(WifiRoute.LinkTest) },
            selected = selected,
        )
    }
    val rootBack: (() -> Unit)? = if (twoPanes) null else { { pop() } }
    val detail: @Composable () -> Unit = {
        when (val r = active) {
            is WifiRoute.Home -> hub(null)
            is WifiRoute.LinkTest -> LinkTestScreen(
                store = linkTest,
                latencyMs = liveLatencyMs ?: ticker.latencyMs,
                onBack = rootBack,
            )
            is WifiRoute.DnsRecords -> DnsRecordsScreen(
                store = dnsRecords,
                latencyMs = liveLatencyMs ?: ticker.latencyMs,
                onBack = rootBack,
            )
            is WifiRoute.Adblock -> AdblockScreen(
                store = adblock,
                latencyMs = liveLatencyMs ?: ticker.latencyMs,
                onBack = rootBack,
            )
            is WifiRoute.WireGuard -> WireGuardScreen(
                store = wireguard,
                latencyMs = liveLatencyMs ?: ticker.latencyMs,
                onBack = rootBack,
            )
            is WifiRoute.Mesh -> if (meshHooks != null) MeshScreen(
                hooks = meshHooks,
                latencyMs = liveLatencyMs ?: ticker.latencyMs,
                routerName = routerName,
                onBack = rootBack,
                onJoin = { primary ->
                    val j = meshHooks.newJoin(primary)
                    if (j != null) { join = j; push(WifiRoute.MeshJoin(primary.identity)) }
                },
                onLeave = { push(WifiRoute.MeshLeave) },
                onAddNode = { push(WifiRoute.MeshAddNode) },
            ) else pop()
            is WifiRoute.MeshAddNode -> if (meshHooks != null) AddNodeScreen(
                meshHooks,
                onBack = { pop() },
                onDone = { resetTo(WifiRoute.Home).also { push(WifiRoute.Mesh) } },
            ) else pop()
            is WifiRoute.MeshJoin -> {
                val j = join
                val s = setup
                if (j == null || meshHooks == null) pop() else JoinMeshScreen(
                    join = j,
                    hooks = meshHooks,
                    persist = if (j.viaPrimary && s != null) ({ outcome -> meshHooks.persistVia(s, j, outcome) }) else meshHooks.persist,
                    onBack = { join = null; setup = null; pop() },
                    onFinished = {
                        val row = meshHooks.current
                        join = null
                        setup = null
                        if (j.viaPrimary) resetTo(WifiRoute.Home).also { push(WifiRoute.Mesh) }
                        else if (j.done && row != null) meshHooks.onJoined(row) else resetTo(WifiRoute.Mesh)
                    },
                )
            }
            is WifiRoute.MeshLeave -> {
                val row = meshHooks?.current
                if (row == null) pop() else LeaveMeshScreen(
                    backup = meshHooks.backup,
                    store = meshHooks.store,
                    entity = row,
                    onBack = { pop() },
                    onLeft = { lan -> meshHooks.onLeft(lan) },
                )
            }
            is WifiRoute.Routes -> RoutesSection(
                store = routes,
                latencyMs = liveLatencyMs ?: ticker.latencyMs,
                onBack = rootBack,
                onFullScreen = { onFullScreen(!twoPanes && it) },
            )
            is WifiRoute.Firewall -> FirewallSection(
                store = firewall,
                latencyMs = liveLatencyMs ?: ticker.latencyMs,
                onBack = rootBack,
                onFullScreen = { onFullScreen(!twoPanes && it) },
                upnp = upnp,
            )
            is WifiRoute.Wan -> WanSection(
                store = wan,
                live = live,
                latencyMs = liveLatencyMs ?: ticker.latencyMs,
                onBack = rootBack,
                // The WAN editor pages take the whole screen; the hub does not.
                onFullScreen = { onFullScreen(!twoPanes && it) },
                sqm = sqm,
                ddns = ddns,
                dns = dns,
            )
            is WifiRoute.Lan -> LanScreen(
                store = lan,
                latencyMs = liveLatencyMs ?: ticker.latencyMs,
                onBack = rootBack,
                onMoved = onLanMoved,
            )
            is WifiRoute.Radio -> if (store != null) {
                val radio = store.radios.firstOrNull { it.section == r.section }
                if (radio != null) RadioScreen(store, radio) { pop() } else pop()
            }
            is WifiRoute.Interfaces -> Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
                // On-air status and client counts go stale the same way the WAN chip did.
                com.vivekkaushik.wrtpulse.ui.LiveRefresh(store, WIFI_REFRESH_MS)
                FormTopBar(stringResource(R.string.wifi_title), rootBack) { MonoTag(routerName, size = 10.5f) }
                if (store != null) {
                    Box(Modifier.weight(1f)) {
                        InterfacesScreen(
                            store = store,
                            onAdd = { addingOn = radios.firstOrNull()?.section },
                            onEdit = { row -> openEdit(row.section, row.draftId, null) },
                            onOpenRadio = { push(WifiRoute.Radio(it)) },
                            onShowUci = { uciSection = it },
                            onShare = { openShare(it) },
                        )
                    }
                    if (store.pendingCount > 0) {
                        FormActionBar(
                            pendingCount = store.pendingCount,
                            countLabel = pluralStringResource(R.plurals.wifi_pending_changes, store.pendingCount, store.pendingCount),
                            saveLabel = stringResource(R.string.common_review_apply),
                            saveEnabled = true,
                            onCancel = onRevert,
                            onSave = onReviewApply,
                        )
                    }
                }
            }
            is WifiRoute.ClientScan -> if (store != null) ClientScanScreen(
                store = store,
                radio = radioOf(r.radio),
                onBack = { pop() },
                onPick = { cell -> push(WifiRoute.ClientJoin(r.radio, cell, null, null)) },
                onHidden = { push(WifiRoute.ClientJoin(r.radio, null, null, null)) },
            )
            is WifiRoute.ClientJoin -> if (store != null) ClientJoinScreen(
                store = store,
                radio = radioOf(r.radio),
                picked = r.cell,
                existing = r.section?.let { s -> store.networks.firstOrNull { it.section == s } },
                draft = r.draftId?.let { id -> store.drafts.firstOrNull { it.id == id } },
                onBack = { pop() },
                // "Change" goes back to the survey it came from, or opens one when the form was
                // reached another way (editing a draft, or joining a hidden network by hand).
                onChangeNetwork = {
                    if (stack.getOrNull(stack.lastIndex - 1) is WifiRoute.ClientScan) pop()
                    else push(WifiRoute.ClientScan(r.radio))
                },
                onDone = { if (twoPanes) openHub(WifiRoute.Interfaces) else resetTo(WifiRoute.Interfaces) },
            )
            is WifiRoute.ApForm -> if (store != null) ApFormScreen(
                store = store,
                radios = radios,
                existing = r.section?.let { s -> store.networks.firstOrNull { it.section == s } },
                draft = r.draftId?.let { id -> store.drafts.firstOrNull { it.id == id } },
                startRadio = r.radio,
                onBack = { pop() },
                onDone = { if (twoPanes) openHub(WifiRoute.Interfaces) else resetTo(WifiRoute.Interfaces) },
                onShare = r.section?.let { section -> { openShare(section) } },
            )
        }
    }
    if (twoPanes) {
        Row(Modifier.fillMaxSize()) {
            Box(com.vivekkaushik.wrtpulse.ui.LeftPane) { hub(selectedHub) }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Wrt.BorderHair))
            Box(Modifier.weight(1f).fillMaxHeight()) { detail() }
        }
    } else {
        detail()
    }

    SheetHost(visible = addingOn != null, onDismiss = { addingOn = null }) {
        AddModeSheetContent(
            radios = radios,
            offRadios = radios.filter { store?.radioEnabled(it.section) == false }.map { it.section }.toSet(),
            onCancel = { addingOn = null },
            onContinue = { radio, mode ->
                addingOn = null
                push(if (mode == "sta") WifiRoute.ClientScan(radio) else WifiRoute.ApForm(radio, null, null)) // i18n-keep: uci mode

            },
        )
    }
    SheetHost(visible = uciSection != null, onDismiss = { uciSection = null }) {
        UciSheetContent(uciSection.orEmpty(), uciText?.resolve()) { uciSection = null }
    }
    SheetHost(visible = shareOpen, onDismiss = { shareOpen = false }) {
        shareSection?.let { section -> store?.share(section) }?.let { share ->
            WifiShareSheet(share, onDone = { shareOpen = false })
        }
    }
}
