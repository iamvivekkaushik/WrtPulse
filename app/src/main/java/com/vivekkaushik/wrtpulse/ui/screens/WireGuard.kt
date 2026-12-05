package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.data.DemoWgPeers
import com.vivekkaushik.wrtpulse.data.Telemetry
import com.vivekkaushik.wrtpulse.data.WgOutcome
import com.vivekkaushik.wrtpulse.data.WgAddStep
import com.vivekkaushik.wrtpulse.data.WgPeerHost
import com.vivekkaushik.wrtpulse.data.WireGuardStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.HandshakeLook
import com.vivekkaushik.wrtpulse.ops.SessionPath
import com.vivekkaushik.wrtpulse.ops.WgAction
import com.vivekkaushik.wrtpulse.ops.WgInterface
import com.vivekkaushik.wrtpulse.ops.WgPeer
import com.vivekkaushik.wrtpulse.ops.WgState
import com.vivekkaushik.wrtpulse.ops.WireGuard
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.InfoChip
import com.vivekkaushik.wrtpulse.ui.LiveRefresh
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.dashedBorder
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The page re-reads this often while it is open, and not at all once it isn't. */
const val WG_REFRESH_MS = 5_000L

/**
 * Network › VPN · WireGuard (design 13): each interface with its address, port and public key,
 * Start, Restart or Stop with what that costs, then a card per peer with its endpoint, allowed
 * IPs, latest handshake and transfer, then Add peer (design 20). Kept live while open; every age
 * is the router's clock.
 *
 * Add peer opens the form and then the QR page in place of the list, so the tab bar stays. With
 * no router the demo router's wg0 shows, and its Add peer runs the whole flow on the phone.
 */
@Composable
fun WireGuardScreen(store: WireGuardStore?, latencyMs: Int, onBack: () -> Unit) {
    val demo = remember { DemoWgPeers() }
    val host: WgPeerHost = store ?: demo
    val scope = rememberCoroutineScope()
    val step = host.addStep
    // Back on the form cancels it, which deletes its keys on the router; on the QR page it is Done.
    androidx.activity.compose.BackHandler(enabled = step != null) {
        scope.launch { if (step is WgAddStep.Added) host.finishAdd() else host.cancelAdd() }
    }
    if (step is WgAddStep.Added) {
        PeerQrPage(host, step.added, latencyMs)
        return
    }
    if (step != null) {
        AddPeerPage(host, step, latencyMs, path = store?.sessionPath(), demo = store == null)
        return
    }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar("VPN · WireGuard", onBack) { WgLatencyTag(latencyMs) }
        if (store == null) {
            // Demo mode: the demo router's wg0, read-only but for Add peer.
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Interfaces(null, Demo.wg, onAct = {}, onAddPeer = { scope.launch { demo.openAdd(it) } })
                Text(
                    "Demo router. Add peer runs here without a router; connect to one to start, stop or add peers for real.",
                    style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
            }
            return@Column
        }
        LiveRefresh(store, WG_REFRESH_MS)
        var installOpen by remember { mutableStateOf(false) }
        // The interface as it was when its button was tapped: the dialog states that cost, not a later one.
        var confirming by remember { mutableStateOf<Pair<WgInterface, WgAction>?>(null) }
        // Leaving the page doesn't cut act() short: it finishes its re-reads and keeps the outcome.
        val run: (String, WgAction) -> Unit = { iface, action -> scope.launch { store.act(iface, action) } }

        PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying) store.load() }) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val state = store.state
                if (state == null) {
                    Text(
                        store.error ?: "reading wg show over ssh…",
                        style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                    )
                } else {
                    store.error?.let {
                        Text("Couldn't re-read the router: $it", style = mono(9.5f, 500, Wrt.Red))
                    }
                    if (!state.wgInstalled) InstallOffer(onSetUp = { installOpen = true })
                    if (state.interfaces.isEmpty()) {
                        EmptyNote(
                            if (state.wgInstalled) "wg is installed, and uci network has no WireGuard interface yet: no " +
                                "interface with proto 'wireguard'."
                            else "uci network has no WireGuard interface either."
                        )
                    }
                    val path = WireGuard.sessionPath(state)
                    Interfaces(
                        store, state,
                        onAct = { (iface, action) ->
                            // Stop always asks first. Restart asks when it could take this app's
                            // own connection down with it; Start brings up what nothing rides yet.
                            val asks = action == WgAction.STOP ||
                                (action == WgAction.RESTART && path !is SessionPath.Elsewhere)
                            if (asks) confirming = iface to action else run(iface.name, action)
                        },
                        onAddPeer = { iface -> scope.launch { store.openAdd(iface) } },
                    )
                }
                ReadCommand()
                Text(
                    "Re-read every ${WG_REFRESH_MS / 1000} s while open; ages use the router's clock. Names and " +
                        "addresses are from uci network; the private key and preshared keys are blanked on the " +
                        "router and never reach this phone.",
                    style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
                Spacer(Modifier.height(4.dp))
            }
        }

        if (installOpen) {
            PackageInstallDialog(
                title = "Install ${Commands.WG_PACKAGE}?",
                blurb = "Adds wg, which this page reads, and the kernel module a WireGuard interface runs on. " +
                    "Nothing is configured, and no interface is created or started.",
                plan = store::planInstall,
                install = store::install,
                onDismiss = { installOpen = false },
                command = Commands.WG_INSTALL,
            )
        }
        confirming?.let { (iface, action) ->
            ConfirmDialog(
                iface = iface,
                action = action,
                path = store.sessionPath(),
                onConfirm = { confirming = null; run(iface.name, action) },
                onDismiss = { confirming = null },
            )
        }
    }
}

/** The `4 ms` tag at the right of the page's top bar. */
@Composable
internal fun WgLatencyTag(latencyMs: Int) {
    Text(
        "$latencyMs ms",
        style = mono(10.5f, 500, Wrt.TextTertiary),
        modifier = Modifier
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** Each interface's card, its peers, and Add peer where it can be offered. [store] is null on the demo router. */
@Composable
private fun Interfaces(
    store: WireGuardStore?,
    state: WgState,
    onAct: (Pair<WgInterface, WgAction>) -> Unit,
    onAddPeer: (String) -> Unit,
) {
    val path = WireGuard.sessionPath(state)
    state.interfaces.forEach { iface ->
        InterfaceCard(store = store, iface = iface, path = path, onAct = { action -> onAct(iface to action) })
        SectionLabel(
            "PEERS · ${iface.peers.size}",
            tracking = 0.16,
            modifier = Modifier.padding(start = 2.dp, top = 4.dp),
        )
        if (iface.peers.isEmpty()) EmptyNote("${iface.name} has no peers in uci network.")
        iface.peers.forEach { PeerCard(it, iface, state.routerNow) }
        if (WireGuard.showsAddPeer(state, iface)) {
            AddPeerRow(enabled = store?.applying != true) { onAddPeer(iface.name) }
        }
    }
}

/** One interface: what it is, whether it is up, and Start, Restart or Stop with what each costs. */
@Composable
private fun InterfaceCard(store: WireGuardStore?, iface: WgInterface, path: SessionPath, onAct: (WgAction) -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    WgCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionLabel("${iface.name.uppercase()} · WIREGUARD", size = 10f, tracking = 0.14, modifier = Modifier.weight(1f))
            val off = !iface.up && iface.disabled
            val tone = if (iface.up) Wrt.Green else if (off) Wrt.TextDim else Wrt.Amber
            InfoChip(if (iface.up) "Up" else if (off) "Disabled" else "Down", color = tone, border = tone.copy(alpha = 0.4f), dot = tone)
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                FieldLabel9("ADDRESS")
                Text(
                    iface.addresses.joinToString("\n").ifEmpty { "none in uci" },
                    style = mono(12.5f, 600, if (iface.addresses.isEmpty()) Wrt.TextDim else Wrt.TextPrimary),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                FieldLabel9("LISTEN PORT")
                Text(
                    buildAnnotatedString {
                        append(iface.listenPort?.toString() ?: "not set")
                        withStyle(SpanStyle(color = Wrt.TextDim, fontWeight = FontWeight(500))) { append(" udp") }
                    },
                    style = mono(12.5f, 600, if (iface.listenPort == null) Wrt.TextDim else Wrt.TextPrimary),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                FieldLabel9("PUBLIC KEY")
                Text(
                    iface.publicKey?.let { WireGuard.shortKey(it, head = 12, tail = 8) } ?: "read from wg while ${iface.name} is up",
                    style = mono(12.5f, 600, if (iface.publicKey == null) Wrt.TextDim else Wrt.TextPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            iface.publicKey?.let { key ->
                if (copied) Text("copied", style = mono(10f, 500, Wrt.AccentInk))
                Icon(
                    WrtIcons.Copy,
                    "Copy the public key",
                    Modifier
                        .size(28.dp)
                        .clickable { clipboard.setText(AnnotatedString(key)); copied = true }
                        .padding(6.dp),
                    tint = if (copied) Wrt.AccentInk else Wrt.TextDim,
                )
            }
        }
        Box(Modifier.padding(top = 12.dp, bottom = 11.dp).fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
        Controls(store, iface, path, onAct)
    }
}

@Composable
private fun Controls(store: WireGuardStore?, iface: WgInterface, path: SessionPath, onAct: (WgAction) -> Unit) {
    if (store == null) {
        Text(
            "Start, Restart and Stop act on a connected router: ${Commands.wgUp(iface.name)} · ${Commands.wgDown(iface.name)}.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
        )
        return
    }
    val acting = store.acting?.takeIf { it.first == iface.name }?.second
    if (!iface.inUci) {
        Text(
            "wg runs ${iface.name}, but uci network doesn't have it, so netifd can't restart or stop it: it " +
                "was brought up some other way.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
        )
        return
    }
    // netifd leaves a disabled section out each time it loads its config, and ifup loads it first.
    // One still up from before runs until then: ifdown stops it, so Stop is all it offers, below.
    if (iface.disabled && !iface.up) {
        Text(
            "${iface.name} is disabled in uci network (option disabled), so netifd leaves it alone: ifup " +
                "can't start it.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
        )
        return
    }
    // netifd's WireGuard support comes in the same package as wg: a Start would only fail.
    if (store.state?.wgInstalled == false) {
        Text(
            "${iface.name} can't come up until ${Commands.WG_PACKAGE} is installed: netifd's WireGuard " +
                "support comes with it.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
        )
        return
    }
    val actions = when {
        !iface.up -> listOf(WgAction.START)
        iface.disabled -> listOf(WgAction.STOP)
        else -> listOf(WgAction.RESTART, WgAction.STOP)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(if (!iface.up) "Start" else if (iface.disabled) "Stop" else "Restart or stop", style = sans(13f, 600))
            // The exact commands the buttons run.
            Text(
                actions.joinToString(" · ") { if (it == WgAction.STOP) Commands.wgDown(iface.name) else Commands.wgUp(iface.name) },
                style = mono(10f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        actions.forEach { action ->
            SmallButton(
                text = if (acting == action) busyLabel(action) else action.label,
                danger = action == WgAction.STOP,
                enabled = !store.applying,
            ) { onAct(action) }
        }
    }
    Text(
        costNote(iface, path),
        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
        modifier = Modifier.padding(top = 8.dp),
    )
    store.outcome?.takeIf { it.iface == iface.name }?.let { OutcomeLine(it) }
}

private fun busyLabel(action: WgAction): String = when (action) {
    WgAction.START -> "Starting…"
    WgAction.RESTART -> "Restarting…"
    WgAction.STOP -> "Stopping…"
}

/**
 * What the design puts under the buttons: what Stop costs, whether this phone would lose the
 * app with it, and that neither verb has a dry run.
 */
private fun costNote(iface: WgInterface, path: SessionPath): AnnotatedString = buildAnnotatedString {
    val n = iface.peers.count { !it.disabled }
    if (!iface.up) {
        append("${iface.name} is down: no peer can connect until Start. ifup has no dry run; the app re-reads ")
        append("ifstatus and wg show after it.")
        return@buildAnnotatedString
    }
    // Disabled in uci with no reload since: netifd still runs it, and once stopped nothing here starts it.
    if (iface.disabled) {
        append("${iface.name} is disabled in uci network (option disabled): netifd runs it only until it next ")
        append("loads its config, which ifup does first, so there's no Restart. ")
    }
    val until = if (iface.disabled) ", and ${iface.name} stays down" else " until Start"
    append(
        when (n) {
            0 -> "Stop is ifdown: ${iface.name} has no peers to drop. "
            1 -> "Stop is ifdown: its one peer drops$until. "
            2 -> "Stop is ifdown: both peers drop$until. "
            else -> "Stop is ifdown: all $n peers drop$until. "
        }
    )
    when {
        path is SessionPath.Over && path.iface == iface.name ->
            withStyle(SpanStyle(color = Wrt.Red)) { append("This app comes in over ${iface.name}, so Stop cuts it off. ") }
        path is SessionPath.Unknown ->
            withStyle(SpanStyle(color = Wrt.Amber)) {
                append("The app can't tell whether this phone comes in over ${iface.name}; if it does, Stop cuts the app off. ")
            }
        else -> append("This phone isn't coming in over ${iface.name}, so the app keeps working. ")
    }
    append(if (iface.disabled) "ifdown has no dry run" else "Neither has a dry run")
    append(": the app re-reads ifstatus and wg show after.")
}

@Composable
private fun OutcomeLine(o: WgOutcome) {
    val color = when (o.tone) {
        WgOutcome.Tone.OK -> Wrt.Green
        WgOutcome.Tone.FAILED -> Wrt.Red
        WgOutcome.Tone.CUT_OFF -> Wrt.Amber
    }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(
            if (o.tone == WgOutcome.Tone.OK) WrtIcons.Check else WrtIcons.Warning,
            null,
            Modifier.padding(top = 1.dp).size(13.dp),
            tint = color,
        )
        Text(o.message, style = mono(10f, 500, color, lineHeight = 14.sp))
    }
}

/** One peer: who, from where, what it may send, when it last handshook, and what it moved. */
@Composable
private fun PeerCard(peer: WgPeer, iface: WgInterface, routerNow: Long) {
    val look = WireGuard.look(peer, routerNow)
    val old = look == HandshakeLook.OLD
    WgCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusDot(if (look == HandshakeLook.FRESH) Wrt.Green else Wrt.DotOff, 7.dp)
            Text(
                peer.name ?: WireGuard.shortKey(peer.publicKey),
                style = sans(13.5f, 600, if (peer.disabled) Wrt.TextSecondary else Wrt.TextPrimary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (peer.disabled) MonoTag("DISABLED")
            if (peer.name != null) Text(WireGuard.shortKey(peer.publicKey), style = mono(10f, 500, Wrt.TextDim), maxLines = 1)
        }
        Row(Modifier.padding(top = 10.dp)) {
            Field("ENDPOINT", Modifier.weight(1f)) {
                Text(peer.endpoint ?: "(none)", style = mono(11f, 500, if (old || peer.endpoint == null) Wrt.TextTertiary else Wrt.TextPrimary))
            }
            Field("ALLOWED IPS", Modifier.width(118.dp)) {
                Text(peer.allowedIps.joinToString("\n").ifEmpty { "(none)" }, style = mono(11f, 500))
            }
        }
        Row(Modifier.padding(top = 8.dp)) {
            Field("LATEST HANDSHAKE", Modifier.weight(1f)) {
                val (text, color) = when {
                    peer.disabled -> "disabled in uci" to Wrt.TextDim
                    !iface.up -> "${iface.name} is down" to Wrt.TextDim
                    !peer.live -> "not loaded by wg" to Wrt.Amber
                    else -> WireGuard.handshakeLabel(peer, routerNow) to when (look) {
                        HandshakeLook.FRESH -> Wrt.Green
                        HandshakeLook.RECENT -> Wrt.TextPrimary
                        else -> Wrt.TextTertiary
                    }
                }
                Text(text, style = mono(11f, 600, color))
            }
            Field("TRANSFER", Modifier.width(118.dp)) {
                val down = peer.txBytes
                val up = peer.rxBytes
                if (down == null || up == null) {
                    Text("—", style = mono(11f, 600, Wrt.TextDim))
                } else {
                    // From the peer's side, as the Clients tab counts a device: down is what the
                    // router sent it, up is what it sent the router.
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = Wrt.AccentInk)) { append("↓ ${Telemetry.bytesLabel(down)}") }
                            append(" ")
                            withStyle(SpanStyle(color = Wrt.Blue)) { append("↑ ${Telemetry.bytesLabel(up)}") }
                        },
                        style = mono(11f, 600),
                    )
                }
            }
        }
    }
}

/** The design's dashed Add peer row, at the end of an interface's peers: it opens the form (design 20). */
@Composable
private fun AddPeerRow(enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .dashedBorder(Wrt.BorderInput, 12.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        Icon(WrtIcons.Plus, null, Modifier.size(15.dp), tint = Wrt.TextTertiary)
        Text("Add peer", style = sans(12.5f, 600, Wrt.TextTertiary))
    }
}

/** wireguard-tools is missing: the read can't see a running interface without `wg`. */
@Composable
private fun InstallOffer(onSetUp: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .background(Wrt.Accent.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("WireGuard isn't installed", style = sans(12.5f, 600))
            Text(
                "This router has no wg. Install ${Commands.WG_PACKAGE} to see interfaces and peers.",
                style = sans(10.5f, 400, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Box(
            Modifier
                .background(Wrt.Accent, RoundedCornerShape(7.dp))
                .clickable(onClick = onSetUp)
                .padding(horizontal = 11.dp, vertical = 6.dp)
        ) { Text("Set up", style = sans(11.5f, 600, Wrt.OnAccent)) }
    }
}

/** The read behind the page: the dump pipeline, and the whole command a tap away. */
@Composable
private fun ReadCommand() {
    var full by remember { mutableStateOf(false) }
    if (!full) {
        CodeLine(Commands.WG_DUMP, onView = { full = true })
    } else {
        Box(Modifier.clickable { full = false }) { CodeLine(Commands.WG_STATE) }
    }
}

/** Stop, or a Restart that could take this app's connection with it: the command, the cost, then the button. */
@Composable
private fun ConfirmDialog(iface: WgInterface, action: WgAction, path: SessionPath, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val command = if (action == WgAction.STOP) Commands.wgDown(iface.name) else Commands.wgUp(iface.name)
    val rides = path is SessionPath.Over && path.iface == iface.name
    val n = iface.peers.count { !it.disabled }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text("${action.label} ${iface.name}?", style = sans(15f, 650))
            SectionLabel("RUNS ON THE ROUTER", size = 9f, tracking = 0.14, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
            CodeLine(command)
            // A disabled interface isn't offered Start once it is down.
            val until = if (iface.disabled) ", and ${iface.name} stays down while uci has it disabled"
            else " until ${iface.name} is started again"
            val cost = when {
                action == WgAction.RESTART -> "${iface.name} goes down and comes back up; its peers reconnect on their next handshake."
                n == 0 -> "${iface.name} has no peers, so only the interface goes."
                n == 1 -> "Its one peer drops$until."
                else -> "${if (n == 2) "Both" else "All $n"} peers drop$until."
            }
            Text(cost, style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp), modifier = Modifier.padding(top = 10.dp))
            val (ride, color) = when {
                rides && action == WgAction.STOP && iface.disabled ->
                    "This app is connected over ${iface.name} (from ${(path as SessionPath.Over).client}). Stopping it " +
                        "cuts the app off, and uci has ${iface.name} disabled, so neither the app nor a reboot brings " +
                        "it back: that takes another way in, such as the LAN or Wi-Fi, and enabling it in uci." to Wrt.Red
                rides && action == WgAction.STOP ->
                    "This app is connected over ${iface.name} (from ${(path as SessionPath.Over).client}). Stopping it " +
                        "cuts the app off, and the app can't start it again: that takes another way in, such as the " +
                        "LAN or Wi-Fi, or a reboot if ${iface.name} starts at boot." to Wrt.Red
                rides ->
                    "This app is connected over ${iface.name} (from ${(path as SessionPath.Over).client}). The restart " +
                        "drops that connection while it goes down and up, and if ${iface.name} doesn't come back, the " +
                        "app stays cut off." to Wrt.Amber
                path is SessionPath.Unknown ->
                    "The app can't tell whether this phone comes in over ${iface.name}. If it does, this " +
                        (if (action == WgAction.STOP) "cuts the app off." else "drops the app's connection for a moment.") to Wrt.Amber
                path is SessionPath.Over -> "This phone comes in over ${path.iface}, not ${iface.name}, so the app keeps working." to Wrt.TextSecondary
                path is SessionPath.Elsewhere -> "This phone comes in from ${path.client}, not over ${iface.name}, so the app keeps working." to Wrt.TextSecondary
                else -> "" to Wrt.TextSecondary
            }
            if (ride.isNotEmpty()) {
                Text(ride, style = sans(11.5f, 500, color, lineHeight = 17.sp), modifier = Modifier.padding(top = 8.dp))
            }
            Text(
                "No dry run: ${action.verb} has none. Afterwards the app re-reads ifstatus ${iface.name} and wg show " +
                    "until the change shows, for up to 10 s.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 8.dp),
            )
            Spacer(Modifier.height(16.dp))
            val stop = action == WgAction.STOP
            PrimaryButton(
                if (stop && rides) "Stop ${iface.name} and lose this connection" else "${action.label} ${iface.name}",
                color = if (stop) Wrt.RedFill else Wrt.Accent,
                textColor = if (stop) Wrt.OnRed else Wrt.OnAccent,
                onClick = onConfirm,
            )
            Spacer(Modifier.height(6.dp))
            GhostButton("Cancel", onClick = onDismiss)
        }
    }
}

// ---- small pieces ----

@Composable
private fun WgCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(14.dp))
            .background(Wrt.BgCard, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
        content = content,
    )
}

@Composable
private fun FieldLabel9(text: String) = SectionLabel(text, size = 9f, tracking = 0.14)

@Composable
private fun Field(label: String, modifier: Modifier, value: @Composable () -> Unit) {
    Column(modifier) {
        FieldLabel9(label)
        Box(Modifier.padding(top = 4.dp)) { value() }
    }
}

@Composable
private fun EmptyNote(text: String) {
    Text(
        text,
        style = sans(12f, 400, Wrt.TextDim, lineHeight = 18.sp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(14.dp),
    )
}

/** The design's small buttons: filled for Restart and Start, outlined red for Stop. */
@Composable
private fun SmallButton(text: String, danger: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        Modifier
            .alpha(if (enabled) 1f else 0.5f)
            .let { if (danger) it.border(1.dp, Wrt.Red.copy(alpha = 0.5f), shape) else it.background(Wrt.Accent, shape) }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (danger) 12.dp else 13.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = sans(12.5f, 650, if (danger) Wrt.Red else Wrt.OnAccent), maxLines = 1)
    }
}
