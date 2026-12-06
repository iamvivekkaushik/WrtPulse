package com.vivekkaushik.wrtpulse.ui.screens

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.MemoryShareProvider
import com.vivekkaushik.wrtpulse.data.WgAddStep
import com.vivekkaushik.wrtpulse.data.WgAdded
import com.vivekkaushik.wrtpulse.data.WgPeerHost
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.SessionPath
import com.vivekkaushik.wrtpulse.ops.WgAdd
import com.vivekkaushik.wrtpulse.ops.WgPeerDraft
import com.vivekkaushik.wrtpulse.ops.WgPeerPrep
import com.vivekkaushik.wrtpulse.ops.WifiQr
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

// WireGuard › Add peer (design 20-1) and Scan into WireGuard (design 20-2).

/**
 * The form: name, the next free address, Route all traffic through home, the endpoint (the DDNS
 * name when there is one), DNS, and the uci lines it writes. Staged, then Review & Apply. The
 * keys were made on the router when the form opened; Cancel and Back delete them.
 */
@Composable
internal fun AddPeerPage(host: WgPeerHost, step: WgAddStep, latencyMs: Int, path: SessionPath?, demo: Boolean) {
    val scope = rememberCoroutineScope()
    var reviewOpen by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
            FormTopBar(stringResource(R.string.wgadd_title, step.iface), { scope.launch { host.cancelAdd() } }) { WgLatencyTag(latencyMs) }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (step) {
                    is WgAddStep.Making -> {
                        Text(stringResource(R.string.wgadd_making), style = mono(10.5f, 500, Wrt.TextDim))
                        PrepareCommand(step.iface)
                    }
                    is WgAddStep.Failed -> {
                        Text(step.message.resolve(), style = mono(10.5f, 500, Wrt.Red, lineHeight = 15.sp))
                        GhostButton(stringResource(R.string.common_back)) { scope.launch { host.cancelAdd() } }
                    }
                    is WgAddStep.Form -> PeerForm(host, step.prep, step.draft, demo)
                    is WgAddStep.Added -> Unit
                }
                Spacer(Modifier.height(4.dp))
            }
            if (step is WgAddStep.Form) {
                FormActionBar(
                    pendingCount = WgAdd.ops(step.prep, step.draft).size,
                    countLabel = stringResource(R.string.wgadd_unsaved),
                    saveLabel = stringResource(if (host.addBusy) R.string.common_applying else R.string.common_review_apply),
                    saveEnabled = !host.addBusy && host.problems().isEmpty(),
                    onCancel = { scope.launch { host.cancelAdd() } },
                    onSave = { reviewOpen = true },
                )
            }
        }
        if (step is WgAddStep.Form) {
            SheetHost(visible = reviewOpen, onDismiss = { if (!host.addBusy) reviewOpen = false }) {
                PeerReviewSheet(host, step.prep, step.draft, path, demo) {
                    scope.launch { if (host.applyAdd()) reviewOpen = false }
                }
            }
        }
    }
}

/** The keygen pipeline, and the whole prepare (the sweep of old folders, the reads) a tap away. */
@Composable
private fun PrepareCommand(iface: String) {
    var full by remember { mutableStateOf(false) }
    if (!full) {
        CodeLine(Commands.WG_PEER_KEYGEN_SHOWN, onView = { full = true })
    } else {
        Box(Modifier.clickable { full = false }) { CodeLine(Commands.wgPeerPrepare(iface)) }
    }
}

@Composable
private fun PeerForm(host: WgPeerHost, prep: WgPeerPrep, d: WgPeerDraft, demo: Boolean) {
    val editable = !host.addBusy
    Column {
        FieldLabel(stringResource(R.string.wgadd_label_name))
        FormTextField(d.name, { v -> if (editable) host.editAdd { it.copy(name = v.trim()) } })
        Hint(stringResource(R.string.wgadd_hint_name))
    }
    Column {
        FieldLabel(stringResource(R.string.wgadd_label_address))
        FormTextField(d.address, { v -> if (editable) host.editAdd { it.copy(address = v.trim()) } }) {
            if (prep.suggested != null && WgAdd.address32(d.address) == prep.suggested) {
                MonoTag(stringResource(R.string.wgadd_tag_next_free), color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
            }
        }
        Text(WgAdd.addressHint(prep).resolve(), style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 5.dp, start = 2.dp))
    }
    ToggleCard {
        ToggleRow(
            stringResource(R.string.wgadd_route_all),
            WgAdd.routeHint(prep).resolve(),
            d.routeAll,
            divider = false,
        ) { if (editable) host.editAdd { it.copy(routeAll = !it.routeAll) } }
    }
    EndpointField(host, prep, d, editable)
    Column {
        FieldLabel("DNS") // i18n-keep: protocol name
        FormTextField(d.dns, { v -> if (editable) host.editAdd { it.copy(dns = v) } })
        Hint(stringResource(R.string.wgadd_hint_dns))
    }
    val keygen = "wg genkey | wg pubkey" // i18n-keep: the command
    val keysNote = stringResource(if (demo) R.string.wgadd_keys_note_demo else R.string.wgadd_keys_note, keygen)
    Text(
        buildAnnotatedString {
            append(keysNote)
            // The command in mono, wherever the sentence puts it.
            val at = keysNote.indexOf(keygen)
            if (at >= 0) addStyle(SpanStyle(fontFamily = mono(10f, 500).fontFamily), at, at + keygen.length)
        },
        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
    )
    CodeBlock(WgAdd.formLines(prep, d))
    WgAdd.problems(prep, d).filter { d.name.isNotEmpty() || it != WgAdd.NO_NAME }.forEach { ProblemCard(it.resolve()) }
    host.addOutcome?.let { Text(it.resolve(), style = mono(10f, 500, Wrt.Red, lineHeight = 14.sp)) }
}

/** The endpoint: a menu of the router's names (DDNS first, then the WAN address), or one typed. */
@Composable
private fun EndpointField(host: WgPeerHost, prep: WgPeerPrep, d: WgPeerDraft, editable: Boolean) {
    val port = prep.listenPort
    val typeAnother = stringResource(R.string.wgadd_type_another)
    fun label(h: String): String {
        val kind = prep.endpoints.firstOrNull { it.host == h }?.kind?.tag
        val full = if (port != null) WgAdd.endpoint(h, port) else h
        return if (kind != null) "$full · $kind" else full
    }
    val known = prep.endpoints.any { it.host == d.endpoint }
    var typing by remember { mutableStateOf(prep.endpoints.isEmpty()) }
    Column {
        FieldLabel(stringResource(R.string.wgadd_label_endpoint))
        if (prep.endpoints.isNotEmpty()) {
            FormSelect(
                if (known && !typing) label(d.endpoint) else typeAnother,
                prep.endpoints.map { label(it.host) } + typeAnother,
            ) { picked ->
                if (!editable) return@FormSelect
                if (picked == typeAnother) {
                    typing = true
                } else {
                    typing = false
                    prep.endpoints.firstOrNull { label(it.host) == picked }?.let { e -> host.editAdd { it.copy(endpoint = e.host) } }
                }
            }
        }
        if (typing || (!known && d.endpoint.isNotEmpty())) {
            FormTextField(d.endpoint, { v -> if (editable) host.editAdd { it.copy(endpoint = v.trim()) } }) {
                if (port != null) Text(":$port", style = mono(12f, 500, Wrt.TextDim))
            }
        }
        Hint(WgAdd.endpointHint(prep, d.endpoint).resolve())
    }
}

/** The review: every line Apply runs, what the restart costs, and what happens to the key. */
@Composable
private fun PeerReviewSheet(host: WgPeerHost, prep: WgPeerPrep, d: WgPeerDraft, path: SessionPath?, demo: Boolean, onApply: () -> Unit) {
    val ops = WgAdd.ops(prep, d)
    val problems = WgAdd.problems(prep, d)
    val rides = path is SessionPath.Over && path.iface == prep.iface
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp).verticalScroll(rememberScrollState())) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.wgadd_review_title), style = sans(16f, 650))
            FlexSpacer()
            Text(pluralStringResource(R.plurals.common_review_ops, ops.size, ops.size), style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            stringResource(if (prep.up) R.string.wgadd_review_intro_up else R.string.wgadd_review_intro_down, prep.iface),
            style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
            modifier = Modifier.padding(top = 4.dp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(12.dp))
                .background(Wrt.BgCode, RoundedCornerShape(12.dp))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 13.dp, vertical = 12.dp),
        ) {
            Commands.wgPeerApplyShown(ops, prep.iface, prep.up).forEach { line ->
                Text(line, style = mono(11f, 500, if (line.startsWith("set ")) Wrt.Green else Wrt.TextDim, lineHeight = 19.sp), softWrap = false) // i18n-keep: uci's verb
            }
            // A shell comment among the commands: command text, as the batch's own lines.
            Text("# then, once uci and wg show have the peer, the key, and once it checks out, its folder:", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp), softWrap = false) // i18n-keep: shell comment in the command listing
            Commands.wgPeerFetchShown(prep.dir).forEach { line ->
                Text(line, style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp), softWrap = false)
            }
        }
        if (prep.up) {
            val (text, color) = when {
                rides -> stringResource(R.string.wgadd_review_rides, prep.iface) to Wrt.Amber
                path is SessionPath.Unknown || path == null && !demo ->
                    stringResource(R.string.wgadd_review_unknown, prep.iface) to Wrt.Amber
                else -> stringResource(R.string.wgadd_review_restart, prep.iface) to Wrt.TextSecondary
            }
            Text(text, style = sans(11f, 500, color, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp))
        }
        ReviewNote(stringResource(R.string.wgadd_review_no_dry_run))
        if (prep.uncommitted > 0) {
            NoteCard(
                pluralStringResource(
                    if (prep.up) R.plurals.wgadd_review_uncommitted_up else R.plurals.wgadd_review_uncommitted,
                    prep.uncommitted, prep.uncommitted,
                )
            )
        }
        problems.forEach { ProblemCard(it.resolve(), top = 10.dp) }
        host.addOutcome?.let {
            Text(it.resolve(), style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton(
            if (host.addBusy) stringResource(R.string.common_applying) else stringResource(R.string.wgadd_review_apply, d.name, prep.iface),
            enabled = !host.addBusy && problems.isEmpty(),
            onClick = onApply,
        )
    }
}

@Composable
private fun ReviewNote(text: String) {
    Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun Hint(text: String) {
    Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 5.dp, start = 2.dp))
}

@Composable
private fun CodeBlock(lines: List<String>) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(10.dp))
            .background(Wrt.BgCode, RoundedCornerShape(10.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        lines.forEach { line ->
            Text(line, style = mono(10.5f, 500, if (line.startsWith("#")) Wrt.TextDim else Wrt.TextSecondary, lineHeight = 15.sp), softWrap = false)
        }
    }
}

// ---------------------------------------------------------------------------
// Scan into WireGuard
// ---------------------------------------------------------------------------

/**
 * After Apply: the peer as the router read it back, its config as a QR code for the WireGuard
 * app, the config text with the private key masked, and Share .conf or Done. The key is held
 * only by this page's state; Done or Back drops it.
 */
@Composable
internal fun PeerQrPage(host: WgPeerHost, a: WgAdded, latencyMs: Int) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = LocalActivity.current
    // A code that joins the tunnel: keep it out of the recents thumbnail while the page is up,
    // as the Wi-Fi share sheet does. The offered .conf goes when the page does.
    DisposableEffect(activity) {
        if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.setRecentsScreenshotEnabled(false)
        onDispose {
            if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.setRecentsScreenshotEnabled(true)
            MemoryShareProvider.clear()
        }
    }
    // Leaving while the key is still on the router, fetchable, deletes it: ask first.
    var confirmLeave by remember { mutableStateOf(false) }
    val leave: () -> Unit = {
        if (a.key == null && a.canRetry) {
            confirmLeave = true
        } else {
            scope.launch { host.finishAdd() }
        }
    }
    // Over WireGuardScreen's own Back, which would finish without asking.
    androidx.activity.compose.BackHandler(onBack = leave)
    val payload = a.payload()
    val qr = remember(payload) { payload?.let { p -> runCatching { WifiQr.encode(p).toBitmap().asImageBitmap() }.getOrNull() } }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.wgadd_qr_title), leave) { WgLatencyTag(latencyMs) }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusDot(if (a.live) Wrt.DotOff else Wrt.Amber, 7.dp)
                    Text(a.draft.name, style = sans(13.5f, 650), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    MonoTag(stringResource(R.string.wgadd_tag_added), color = Wrt.Green, border = Wrt.Green.copy(alpha = 0.5f))
                    FlexSpacer()
                    Text(WgAdd.address32(a.draft.address) ?: a.draft.address, style = mono(10f, 500, Wrt.TextTertiary))
                }
                Text(a.readBack.resolve(), style = mono(9.5f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 4.dp))
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(14.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(14.dp))
                    .padding(vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    qr != null -> Image(
                        qr,
                        stringResource(R.string.wgadd_qr_cd, a.draft.name),
                        // One bitmap pixel per module, scaled up unfiltered, as the Wi-Fi code is.
                        Modifier.size(228.dp).clip(RoundedCornerShape(10.dp)),
                        filterQuality = FilterQuality.None,
                    )
                    a.key == null -> Column(Modifier.padding(horizontal = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(a.fetchError?.resolve() ?: stringResource(R.string.wgadd_qr_no_key), style = mono(10.5f, 500, Wrt.Red, lineHeight = 15.sp), textAlign = TextAlign.Center)
                        if (a.canRetry) {
                            Spacer(Modifier.height(10.dp))
                            GhostButton(
                                stringResource(if (host.addBusy) R.string.wgadd_qr_fetching else R.string.wgadd_qr_fetch_again),
                                enabled = !host.addBusy,
                            ) {
                                scope.launch { host.retryFetch() }
                            }
                        }
                    }
                    else -> Text(stringResource(R.string.wgadd_qr_not_drawn), style = mono(10.5f, 500, Wrt.Red))
                }
            }
            if (qr != null) {
                Text(
                    stringResource(R.string.wgadd_qr_scan_hint),
                    style = sans(10.5f, 400, Wrt.TextDim),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 0.dp),
                )
            }
            ConfText(a.shown())
            a.warnings.forEach { w ->
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(13.dp), tint = Wrt.Amber)
                    Text(w.resolve(), style = sans(10.5f, 400, Wrt.Amber, lineHeight = 15.sp))
                }
            }
            if (a.key != null) KeyNote(a.routerCopyGone)
            Commands.wgPeerFetchShown(a.prep.dir).forEach { CodeLine(it) }
            if (payload != null) {
                PrimaryButton(stringResource(R.string.wgadd_qr_share)) { shareConf(context, a.draft.name, payload) }
            }
            GhostButton(stringResource(R.string.common_done), onClick = leave)
            Spacer(Modifier.height(4.dp))
        }
    }
    if (confirmLeave) {
        LeaveWithoutKeyDialog(
            a,
            onLeave = {
                confirmLeave = false
                scope.launch { host.finishAdd() }
            },
            onStay = { confirmLeave = false },
        )
    }
}

/** Done or Back before the key reached this phone: leaving deletes the router's only copy. */
@Composable
private fun LeaveWithoutKeyDialog(a: WgAdded, onLeave: () -> Unit, onStay: () -> Unit) {
    Dialog(onDismissRequest = onStay) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text(stringResource(R.string.wgadd_leave_title), style = sans(15f, 650))
            Text(
                stringResource(R.string.wgadd_leave_body, a.draft.name),
                style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
                modifier = Modifier.padding(top = 10.dp, bottom = 10.dp),
            )
            CodeLine(Commands.wgPeerFetchShown(a.prep.dir).last())
            Spacer(Modifier.height(16.dp))
            PrimaryButton(stringResource(R.string.wgadd_leave_confirm), color = Wrt.RedFill, textColor = Wrt.OnRed, onClick = onLeave)
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.wgadd_leave_stay), onClick = onStay)
        }
    }
}

/** The config as text, `[Interface]` and `[Peer]` brighter, the private key already masked. */
@Composable
private fun ConfText(text: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(10.dp))
            .background(Wrt.BgCode, RoundedCornerShape(10.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        text.trimEnd().lines().filter { it.isNotEmpty() }.forEach { line ->
            val head = line.startsWith("[")
            Text(line, style = mono(10.5f, if (head) 650 else 500, if (head) Wrt.TextPrimary else Wrt.TextSecondary, lineHeight = 15.sp), softWrap = false)
        }
    }
}

@Composable
private fun KeyNote(gone: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.Amber.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(WrtIcons.Key, null, Modifier.padding(top = 1.dp).size(15.dp), tint = Wrt.Amber)
        Text(
            stringResource(if (gone) R.string.wgadd_key_note_gone else R.string.wgadd_key_note_kept),
            style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
        )
    }
}

/** Share .conf: the file comes from memory ([MemoryShareProvider]) and is never written to storage. */
private fun shareConf(context: Context, name: String, conf: String) {
    val file = WgAdd.fileName(name)
    val uri = MemoryShareProvider.offer(context, file, "text/plain", conf.toByteArray()) // i18n-keep: MIME type
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain" // i18n-keep: MIME type
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, file)
        clipData = ClipData.newRawUri(file, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, context.getString(R.string.wgadd_share_chooser, file)))
}
