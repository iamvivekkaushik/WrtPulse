package com.vivekkaushik.wrtpulse.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import com.vivekkaushik.wrtpulse.ui.HoldButton
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.data.GuestConfig
import com.vivekkaushik.wrtpulse.data.GuestStore
import com.vivekkaushik.wrtpulse.ops.WifiQrPlan
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The Guest Wi-Fi and IoT Wi-Fi sheet — the store's kind says which. Creates or manages an
 * isolated network; the store does the OpenWrt work, and this is the SSID, the password,
 * which bands, and the one-line honesty about what the network is: internet but not your
 * LAN for guests, and the same plus your LAN reaching in for IoT.
 */
/** The router is a mesh node: its guest and IoT networks belong to [primaryName]. */
class NodeOf(val primaryName: String, val openPrimary: (() -> Unit)?)

@Composable
fun GuestSheet(store: GuestStore?, hostname: String?, onDismiss: () -> Unit, node: NodeOf? = null) {
    if (store == null) return
    val kind = store.kind
    // Read the router each time the sheet opens, not only the first time: the network can
    // have changed in Network › Wireless since. Share waits for a read made in this opening
    // to come back without an error, so its code never comes from an earlier read. A Wireless
    // apply reloads Wi-Fi, and a read that fails right after it leaves the old key in the
    // store. If the opening's read fails, a later good one, such as the switch's, still counts.
    var since by remember(store) { mutableStateOf<Int?>(null) }
    LaunchedEffect(store) {
        // A read from before this opening may still be finishing; ours comes after it.
        snapshotFlow { store.loading }.first { !it }
        since = store.reads
        store.load()
    }
    val readNow = since.let { it != null && store.reads > it }
    // Share swaps this sheet for the QR one, as design 12 draws it over the Dashboard. Back
    // steps out of it to the network again; Done closes the sheet altogether.
    var sharing by remember(store) { mutableStateOf(false) }
    val share = if (sharing && readNow) store.share()?.takeIf { it.code != null } else null
    if (share != null) {
        BackHandler { sharing = false }
        WifiShareSheet(share, onDone = onDismiss)
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 640.dp)
            .padding(horizontal = 18.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Row(Modifier.padding(top = 4.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (kind.lanReaches) WrtIcons.IotWifi else WrtIcons.GuestWifi, null, Modifier.size(18.dp), tint = Wrt.AccentInk)
            Spacer(Modifier.size(9.dp))
            Text(kind.label, style = sans(16f, 650))
        }
        when {
            !store.loaded && store.error == null ->
                Text("Reading the router…", style = sans(12f, 400, Wrt.TextDim), modifier = Modifier.padding(vertical = 20.dp))
            store.existing != null -> ManageGuest(store, onDismiss, onShare = if (readNow) ({ sharing = true }) else null)
            // A node carries the primary's copy, or nothing until the primary has one to push.
            store.mirrored != null || node != null -> MirroredGuest(store, node)
            else -> CreateGuest(store, hostname, onDismiss)
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun CreateGuest(store: GuestStore, hostname: String?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val defaults = remember(store.loaded) { store.defaults(hostname) }
    var ssid by remember { mutableStateOf(defaults.ssid) }
    var key by remember { mutableStateOf(defaults.key) }
    var open by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(true) }
    var isolate by remember { mutableStateOf(defaults.isolate) }
    val selected = remember { mutableStateListOf<String>().apply { addAll(defaults.devices) } }
    val kind = store.kind

    Text(
        if (kind.lanReaches) {
            "A separate SSID for smart-home devices. They reach the internet, your LAN can " +
                "reach them, and they cannot reach your LAN — own subnet, own DHCP, firewalled off."
        } else {
            "A separate SSID that reaches the internet but not your LAN — its own subnet, its own " +
                "DHCP, firewalled off from everything else."
        },
        style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
        modifier = Modifier.padding(top = 6.dp),
    )

    FieldLabel("NETWORK NAME")
    FormTextField(ssid, { ssid = it })

    Spacer(Modifier.height(11.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        FieldLabel(if (open) "OPEN — NO PASSWORD" else "PASSWORD")
        FlexSpacer()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("Open", style = sans(11f, 600, if (open) Wrt.Amber else Wrt.TextDim))
            WToggle(open) { open = !open }
        }
    }
    if (!open) {
        FormTextField(key, { key = it }, password = true, masked = !reveal) {
            Icon(
                WrtIcons.Eye, if (reveal) "hide" else "show",
                Modifier.size(17.dp).clickable { reveal = !reveal },
                tint = if (reveal) Wrt.AccentInk else Wrt.TextTertiary,
            )
            Icon(
                WrtIcons.Refresh, "new password",
                Modifier.size(17.dp).clickable { key = GuestStore.passphrase(); reveal = true },
                tint = Wrt.TextTertiary,
            )
        }
        if (key.length < 8) {
            Text("A WPA password must be 8–63 characters.", style = sans(10.5f, 400, Wrt.Amber), modifier = Modifier.padding(top = 5.dp))
        }
    } else {
        Text(
            "Anyone in range can join. Fine for a café-style network; keep isolation on.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(top = 5.dp),
        )
    }

    if (store.radios.size > 1) {
        Spacer(Modifier.height(12.dp))
        FieldLabel(if (kind.preferBand != null) "BANDS — 2.4 GHz ONLY BY DEFAULT" else "BANDS")
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            store.radios.forEach { radio ->
                val on = radio.section in selected
                FilterChip("${radio.band}", on, size = 11f, padH = 12.dp, padV = 5.dp) {
                    if (on) selected.remove(radio.section) else selected.add(radio.section)
                }
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Isolate clients", style = sans(12.5f, 600))
            Text(
                if (kind.lanReaches) "Devices can't see each other. Off by default — hubs, casting and bulbs often need to."
                else "Guests can't see each other — only the internet.",
                style = sans(10f, 400, Wrt.TextDim, lineHeight = 14.sp), modifier = Modifier.padding(top = 2.dp),
            )
        }
        WToggle(isolate) { isolate = !isolate }
    }

    Spacer(Modifier.height(12.dp))
    // The store's pick, not the form's defaults: the form can start from an earlier read, and
    // this one follows the read the sheet waits for. Create builds on the same subnet.
    Text(
        (if (kind.lanReaches) "Devices get" else "Guests get") +
            " ${store.freeSubnet.substringBeforeLast('.')}.0/24 · " +
            (if (kind.lanReaches) "internet, reachable from your LAN" else "internet only") +
            " · applied across wireless, network, dhcp, firewall.",
        style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 15.sp),
    )

    store.error?.let { Text(it, style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp)) }

    Spacer(Modifier.height(14.dp))
    // Held while the sheet's read is under way, as the switch and Remove are: that read may
    // find a network to manage, and while it runs the batch's own read returns without reading.
    val ready = ssid.isNotBlank() && selected.isNotEmpty() && (open || key.length in 8..63) &&
        !store.applying && !store.loading
    val label = when {
        store.applying -> "Creating…"
        selected.isEmpty() -> "Pick a band"
        else -> "Create ${kind.noun}"
    }
    if (ready) {
        PrimaryButton(label) {
            scope.launch {
                val ok = store.create(
                    GuestConfig(ssid.trim(), key, open, selected.toList(), isolate, store.freeSubnet),
                )
                if (ok) onDismiss()
            }
        }
    } else {
        DisabledButton(label)
    }
    Spacer(Modifier.height(6.dp))
    GhostButton("Cancel", onClick = onDismiss)
}

@Composable
private fun MirroredGuest(store: GuestStore, node: NodeOf?) {
    val kind = store.kind
    val net = store.mirrored
    val primary = node?.primaryName ?: "its primary"
    if (net != null) {
        Column(Modifier.padding(top = 8.dp)) {
            Text(net.ssid.ifBlank { kind.noun.replaceFirstChar { it.uppercase() } }, style = sans(15f, 650))
            Text(
                (if (net.enabled) "on the air" else "switched off") +
                    (if (net.open) " · open" else " · WPA2") +
                    " · " + net.bands.joinToString(", ") { d -> store.radios.firstOrNull { it.section == d }?.band ?: d },
                style = sans(11f, 400, if (net.enabled) Wrt.Green else Wrt.TextDim),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Text(
            "A copy of $primary's ${kind.noun}. This router is a mesh node, so the SSID, password " +
                "and firewall are set on $primary and pushed here; devices on it get their address from $primary.",
            style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp),
            modifier = Modifier.padding(top = 12.dp),
        )
    } else {
        Text(
            "This router is a mesh node of $primary, so it does not run a ${kind.noun} of its own. " +
                "Create one on $primary and push Wi-Fi to the nodes from its Mesh page; it appears here " +
                "on the bands this router has.",
            style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp),
            modifier = Modifier.padding(top = 12.dp),
        )
    }
    store.error?.let { Text(it, style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp)) }
    node?.openPrimary?.let { open ->
        Spacer(Modifier.height(16.dp))
        GhostButton("Open $primary", Modifier.fillMaxWidth(), onClick = open)
    }
}

@Composable
private fun ManageGuest(store: GuestStore, onDismiss: () -> Unit, onShare: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    val net = store.existing ?: return
    val kind = store.kind
    val clipboard = LocalClipboardManager.current
    var reveal by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }

    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(net.ssid.ifBlank { kind.noun.replaceFirstChar { it.uppercase() } }, style = sans(15f, 650))
            Text(
                (if (net.enabled) "on the air" else "switched off") +
                    (if (net.open) " · open" else " · WPA2"),
                style = sans(11f, 400, if (net.enabled) Wrt.Green else Wrt.TextDim),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        // Held while the sheet's read is under way: it may be about to bring different APs.
        WToggle(net.enabled, if (store.loading) null else ({ scope.launch { store.setEnabled(!net.enabled) } }))
    }

    if (!net.open) {
        Spacer(Modifier.height(12.dp))
        FieldLabel("PASSWORD")
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (reveal) net.key.ifBlank { "—" } else "•".repeat(net.key.length.coerceIn(6, 16)),
                style = mono(13f, 500), modifier = Modifier.weight(1f),
            )
            Icon(WrtIcons.Eye, if (reveal) "hide" else "show", Modifier.size(17.dp).clickable { reveal = !reveal }, tint = if (reveal) Wrt.AccentInk else Wrt.TextTertiary)
            Icon(
                WrtIcons.Copy, "copy",
                Modifier.size(16.dp).clickable { clipboard.setText(AnnotatedString(net.key)); copied = true },
                tint = if (copied) Wrt.AccentInk else Wrt.TextTertiary,
            )
        }
        if (copied) Text("Copied to the clipboard.", style = sans(10f, 400, Wrt.AccentInk), modifier = Modifier.padding(top = 5.dp))
    }

    // Null until a read made in this opening is back (see GuestSheet): nothing to share from before it.
    if (onShare != null) {
        when (val plan = store.share()?.plan) {
            is WifiQrPlan.Code -> {
                Spacer(Modifier.height(12.dp))
                ShareQrButton(onShare)
            }
            is WifiQrPlan.NoCode -> Text(
                plan.reason.resolve(),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 12.dp),
            )
            null -> {}
        }
    }

    store.notice?.let { Text(it, style = sans(11f, 400, Wrt.AccentInk, lineHeight = 16.sp), modifier = Modifier.padding(top = 12.dp)) }
    store.error?.let { Text(it, style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp)) }

    Spacer(Modifier.height(16.dp))
    // Not while the sheet's read is under way: remove() reads the router again first, and a
    // read already running would make that one return without reading.
    HoldButton(
        if (store.applying) "Removing…" else "Remove ${kind.noun}",
        "Hold — removes the whole network",
        Modifier.fillMaxWidth(), danger = true, enabled = !store.applying && !store.loading, height = 46.dp,
    ) { scope.launch { if (store.remove()) onDismiss() } }
    Text(
        "Deletes the ${kind.ssidSuffix} SSID, its subnet, DHCP pool and firewall zone.",
        style = sans(10f, 400, Wrt.TextDim, lineHeight = 14.sp),
        modifier = Modifier.padding(top = 6.dp),
    )
    Spacer(Modifier.height(6.dp))
    GhostButton("Done", onClick = onDismiss)
}

@Composable
private fun DisabledButton(label: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = sans(13.5f, 650, Wrt.TextDim)) }
}
