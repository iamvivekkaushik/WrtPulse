package com.vivekkaushik.wrtpulse.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.UpnpOutcome
import com.vivekkaushik.wrtpulse.data.UpnpStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Upnp
import com.vivekkaushik.wrtpulse.ops.UpnpLease
import com.vivekkaushik.wrtpulse.ops.UpnpState
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.LiveRefresh
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

/** The page re-reads this often while it is open, and not at all once it isn't. */
const val UPNP_REFRESH_MS = 5_000L

/** After the list of mappings changes, Remove taps are dropped for this long: the rows may have moved. */
private const val UPNP_ROWS_SETTLE_MS = 1_000L

/**
 * Firewall & security › UPnP & NAT-PMP (design 14): UPnP IGD, NAT-PMP and PCP, and secure mode
 * as staged switches with Review & Apply; the note on what that lets a LAN device do; and the
 * ports devices have opened, each with Remove and the command Remove runs.
 */
@Composable
fun UpnpScreen(store: UpnpStore?, latencyMs: Int, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reviewOpen by remember { mutableStateOf(false) }
    var installOpen by remember { mutableStateOf(false) }
    // Apply and Remove run in this page's scope, and their re-reads are what say how they
    // ended: leaving the page would cancel those and lose the result. So while one runs, Back
    // and the arrow stay here, and the review can't be closed from under it.
    val busy = store?.applying == true
    // Back closes the review first, rather than leaving the page under it.
    androidx.activity.compose.BackHandler(enabled = reviewOpen || busy) { if (!busy) reviewOpen = false }
    // The sheet lays itself over the page, so both sit in one box whatever hosts this screen.
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
            FormTopBar(stringResource(R.string.upnp_title), onBack = { if (store?.applying != true) onBack() }) {
                Text(
                    stringResource(R.string.common_latency_ms, latencyMs),
                    style = mono(10.5f, 500, Wrt.TextTertiary),
                    modifier = Modifier
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            if (store == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.upnp_not_connected), style = sans(12f, 500, Wrt.TextDim))
                }
                return@Column
            }
            LiveRefresh(store, UPNP_REFRESH_MS)
            PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying) store.load() }) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val s = store.state
                    if (s == null) {
                        Text(
                            store.error?.resolve() ?: stringResource(R.string.upnp_reading),
                            style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                        )
                        ReadCommand()
                    } else {
                        StatusLine(s)
                        store.error?.let { Text(stringResource(R.string.upnp_reread_error, it.resolve()), style = mono(9.5f, 500, Wrt.Red)) }
                        store.outcome?.let { OutcomeLine(it) }
                        if (s.uncommitted.isNotEmpty()) {
                            // `uci show` reads what is staged in /tmp/.uci too, so the page shows these as set.
                            AmberLine(
                                stringResource(
                                    if (store.commitOnly) R.string.upnp_uncommitted_commit else R.string.upnp_uncommitted,
                                    s.uncommitted.size,
                                )
                            )
                        }
                        when {
                            !s.installed -> {
                                InstallOffer(store.packageName()) { installOpen = true }
                                ReadCommand()
                            }
                            !s.config.present && s.config.otherSection -> {
                                // The init script reads `config` alone, so it runs miniupnpd on defaults.
                                NoteCard(stringResource(R.string.upnp_note_lan))
                                AmberLine(stringResource(R.string.upnp_other_section))
                                ReadCommand()
                            }
                            !s.config.present -> {
                                EmptyNote(stringResource(R.string.upnp_no_config))
                                ReadCommand()
                            }
                            else -> Settings(store, s) { lease -> scope.launch { store.remove(lease) } }
                        }
                    }
                    Text(
                        stringResource(R.string.upnp_footer, (UPNP_REFRESH_MS / 1000).toInt()),
                        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                        modifier = Modifier.padding(horizontal = 2.dp),
                    )
                    Spacer(Modifier.height(4.dp))
                }
            }
            if (store.pendingCount > 0) {
                val n = store.pendingCount
                FormActionBar(
                    pendingCount = n,
                    // After a failed commit, what is left is uci's own lines, to commit.
                    countLabel = pluralStringResource(if (store.commitOnly) R.plurals.upnp_pending_uncommitted else R.plurals.upnp_pending_unsaved, n),
                    saveLabel = stringResource(R.string.common_review_apply),
                    saveEnabled = !store.applying,
                    onCancel = { store.revert() },
                    onSave = { reviewOpen = true },
                )
            }
        }
        if (store != null) {
            SheetHost(visible = reviewOpen, onDismiss = { if (!store.applying) reviewOpen = false }) {
                UpnpReviewSheet(
                    store = store,
                    onApply = { scope.launch { if (store.apply()) reviewOpen = false } },
                    onRevertAll = { store.revert(); reviewOpen = false },
                )
            }
            if (installOpen) {
                val pkg = store.packageName()
                PackageInstallDialogOutcome(
                    title = stringResource(R.string.upnp_install_title, pkg),
                    blurb = stringResource(R.string.upnp_install_blurb),
                    plan = store::planInstall,
                    install = store::install,
                    onDismiss = { installOpen = false },
                    command = Commands.upnpInstall(pkg),
                )
            }
        }
    }
}

/** "● MINIUPNPD RUNNING", and what uci's `enabled` read back as. */
@Composable
private fun StatusLine(s: UpnpState) {
    val on = Upnp.switches(s.config).service
    val (label, dot) = when {
        !s.installed -> R.string.upnp_status_not_installed to Wrt.DotOff
        s.running -> R.string.upnp_status_running to Wrt.Green
        on -> R.string.upnp_status_not_running to Wrt.Amber
        else -> R.string.upnp_status_stopped to Wrt.DotOff
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StatusDot(dot, 6.dp)
        SectionLabel(stringResource(label), size = 9.5f, tracking = 0.16)
        FlexSpacer()
        if (s.installed) Text(stringResource(R.string.upnp_read_back, Upnp.readBack(s.config, "enabled").resolve()), style = mono(9f, 500, Wrt.TextDim)) // i18n-keep: the uci option
    }
}

/** Everything below the status line once miniupnpd and its config are there. */
@Composable
private fun Settings(store: UpnpStore, s: UpnpState, onRemove: (UpnpLease) -> Unit) {
    val shown = store.switches() ?: return
    val saved = store.saved() ?: return
    val ops = store.ops()
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (store.pendingCount > 0) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 2.dp),
    ) {
        val editable = !store.applying
        SwitchRow(
            "UPnP IGD", stringResource(R.string.upnp_switch_igd_sub), // i18n-keep: the protocol's name
            on = shown.igd, edited = shown.igd != saved.igd, enabled = editable,
        ) { store.setIgd(!shown.igd) }
        HairLine()
        SwitchRow(
            stringResource(R.string.upnp_switch_natpmp), stringResource(R.string.upnp_switch_natpmp_sub),
            on = shown.natpmp, edited = shown.natpmp != saved.natpmp, enabled = editable,
        ) { store.setNatpmp(!shown.natpmp) }
        HairLine()
        SwitchRow(
            stringResource(R.string.upnp_switch_secure), stringResource(R.string.upnp_switch_secure_sub),
            on = shown.secure, edited = shown.secure != saved.secure, enabled = editable,
        ) { store.setSecure(!shown.secure) }
    }
    // What Apply will write, before it runs, or after a failed commit the commit it will run;
    // with nothing staged, the read the switches show.
    when {
        ops.isNotEmpty() -> CodeBlock(emptyList(), ops.map { "uci $it" }) // i18n-keep: the command
        store.commitOnly -> CodeBlock(emptyList(), listOf("uci commit upnpd")) // i18n-keep: the command
        else -> ReadCommand()
    }

    if (store.exposes()) {
        NoteCard(stringResource(if (store.exposesOthers()) R.string.upnp_note_lan_others else R.string.upnp_note_lan))
        Upnp.wanNote(s)?.let { note ->
            AmberLine(stringResource(if (note.externalIp) note.reach.externalNote else note.reach.wanNote))
        }
    }
    if (saved.service && !s.running) {
        AmberLine(stringResource(R.string.upnp_not_running_note))
    }

    val leaseFile = s.config.leaseFile
    val open = if (s.running) s.leases else emptyList()
    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        SectionLabel(stringResource(R.string.upnp_open_now, Upnp.openCount(s)), size = 9.5f, tracking = 0.16)
        FlexSpacer()
        Text(leaseFile ?: stringResource(R.string.upnp_no_lease_file), style = mono(9f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    // Only a running miniupnpd has a list here to cut short. While it is stopped, the note
    // below counts the file instead, and its count carries the "+".
    if (leaseFile != null && s.running && s.leasesCut) {
        val lines = s.leaseLines ?: 0
        AmberLine(pluralStringResource(R.plurals.upnp_leases_cut, lines, lines, Upnp.LEASE_LINES))
    }
    when {
        leaseFile == null -> EmptyNote(stringResource(R.string.upnp_lease_file_empty))
        !s.running -> EmptyNote(
            if (s.leases.isEmpty()) {
                stringResource(R.string.upnp_stopped_none)
            } else {
                pluralStringResource(R.plurals.upnp_stopped_leases, leaseQuantity(s), Upnp.leaseCount(s))
            }
        )
        open.isEmpty() -> EmptyNote(stringResource(R.string.upnp_no_mappings))
        else -> {
            // The list is re-read every few seconds, and a mapping that expires or arrives moves
            // the rows. A tap just after that is dropped, so Remove can't land on a row that slid
            // under the thumb instead of the one aimed at. Each button stays bound to its own lease.
            val shiftedAt = remember(open.map { it.key }) { SystemClock.uptimeMillis() }
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                    .padding(horizontal = 14.dp, vertical = 2.dp),
            ) {
                open.forEachIndexed { i, lease ->
                    if (i > 0) HairLine()
                    MappingRow(
                        lease = lease,
                        name = store.clientName(lease.intAddr),
                        routerNow = s.routerNow,
                        busy = store.removing == lease.key,
                        enabled = !store.applying,
                    ) { if (SystemClock.uptimeMillis() - shiftedAt >= UPNP_ROWS_SETTLE_MS) onRemove(lease) }
                }
            }
            // The exact command, as the design shows it: the first row's.
            open.first().takeIf { Upnp.removable(it) }?.let { first ->
                CodeBlock(
                    comments = listOf(
                        stringResource(R.string.upnp_remove_comment_runs),
                        stringResource(R.string.upnp_remove_comment_restarts),
                        stringResource(R.string.upnp_remove_comment_again),
                    ),
                    commands = Commands.upnpRemove(first).split('\n'),
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, on: Boolean, edited: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = sans(13f, 600))
                if (edited) MonoTag(stringResource(R.string.common_tag_edited), color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
            }
            Text(subtitle, style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp))
        }
        WToggle(on, if (enabled) onToggle else null)
    }
}

/** One port a device opened: who, how, what it calls it, outside port to inside, and when it lapses. */
@Composable
private fun MappingRow(lease: UpnpLease, name: String?, routerNow: Long, busy: Boolean, enabled: Boolean, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(
                    name ?: stringResource(R.string.upnp_unknown_device),
                    style = sans(13f, 600, if (name == null) Wrt.TextSecondary else Wrt.TextPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                MonoTag(lease.proto)
                if (lease.description.isNotEmpty()) {
                    Text(
                        // Whatever the device sent: controls and bidi overrides show as U+FFFD.
                        Upnp.printable(lease.description),
                        style = mono(9.5f, 500, Wrt.TextDim),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("wan :${lease.extPort}", style = mono(10.5f, 500, Wrt.TextTertiary), maxLines = 1) // i18n-keep: the zone's name
                Icon(WrtIcons.ArrowRight, null, Modifier.size(12.dp), tint = Wrt.AccentInk)
                Text("${lease.intAddr} :${lease.intPort}", style = mono(10.5f, 500), maxLines = 1)
            }
            Text(Upnp.expiryLabel(lease, routerNow).resolve(), style = mono(9.5f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 3.dp))
        }
        val shape = RoundedCornerShape(9.dp)
        Box(
            Modifier
                .alpha(if (enabled || busy) 1f else 0.5f)
                .border(1.dp, Wrt.Red.copy(alpha = 0.5f), shape)
                .clickable(enabled = enabled, onClick = onRemove)
                .padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Text(stringResource(if (busy) R.string.common_removing else R.string.common_remove), style = sans(12.5f, 650, Wrt.Red), maxLines = 1)
        }
    }
}

/** miniupnpd isn't installed: nothing to switch and no lease file to read. */
@Composable
private fun InstallOffer(pkg: String, onSetUp: () -> Unit) {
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
            Text(stringResource(R.string.upnp_offer_title), style = sans(12.5f, 600))
            Text(
                stringResource(R.string.upnp_offer_body, pkg),
                style = sans(10.5f, 400, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Box(
            Modifier
                .background(Wrt.Accent, RoundedCornerShape(7.dp))
                .clickable(onClick = onSetUp)
                .padding(horizontal = 11.dp, vertical = 6.dp)
        ) { Text(stringResource(R.string.upnp_offer_set_up), style = sans(11.5f, 600, Wrt.OnAccent)) }
    }
}

/** The read behind the page: `uci -q show upnpd`, and the whole command a tap away. */
@Composable
private fun ReadCommand() {
    var full by remember { mutableStateOf(false) }
    if (!full) {
        CodeLine(Commands.UPNP_UCI, onView = { full = true })
    } else {
        Box(Modifier.clickable { full = false }) { CodeLine(Commands.UPNP_STATE) }
    }
}

@Composable
private fun OutcomeLine(o: UpnpOutcome) {
    val color = when (o.tone) {
        UpnpOutcome.Tone.OK -> Wrt.Green
        UpnpOutcome.Tone.NOTE -> Wrt.Amber
        UpnpOutcome.Tone.FAILED -> Wrt.Red
    }
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(
            if (o.tone == UpnpOutcome.Tone.OK) WrtIcons.Check else WrtIcons.Warning,
            null,
            Modifier.padding(top = 1.dp).size(13.dp),
            tint = color,
        )
        Text(o.message.resolve(), style = mono(10f, 500, color, lineHeight = 14.sp))
    }
}

/** The design's review: the uci lines, what runs after them, and that there is no dry run. */
@Composable
private fun UpnpReviewSheet(store: UpnpStore, onApply: () -> Unit, onRevertAll: () -> Unit) {
    val s = store.state ?: return
    val want = store.switches() ?: return
    val saved = store.saved() ?: return
    val ops = store.ops()
    // After a failed commit the lines are in uci's delta already, and only the commit is left.
    val commitOnly = store.commitOnly
    val count = store.pendingCount
    // The sheet shows only its own Apply's failure, not a Remove's or an older review's: this
    // resets each time the sheet opens.
    var tried by remember { mutableStateOf(false) }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.common_review_changes), style = sans(16f, 650))
            FlexSpacer()
            Text(
                if (commitOnly) {
                    pluralStringResource(R.plurals.upnp_review_commit_lines, count, count)
                } else {
                    pluralStringResource(R.plurals.common_review_ops, ops.size, ops.size)
                },
                style = mono(10.5f, 500, Wrt.TextDim),
            )
        }
        Text(
            stringResource(
                when {
                    commitOnly && want.service -> R.string.upnp_review_lead_commit_on
                    commitOnly -> R.string.upnp_review_lead_commit_off
                    want.service -> R.string.upnp_review_lead_batch_on
                    else -> R.string.upnp_review_lead_batch_off
                }
            ),
            style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
            modifier = Modifier.padding(top = 4.dp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(12.dp))
                .background(Wrt.BgCode, RoundedCornerShape(12.dp))
                .padding(horizontal = 13.dp, vertical = 12.dp),
        ) {
            Text("# upnpd", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp)) // i18n-keep: the uci config
            store.diffLines().forEach { (line, added) ->
                Text(line, style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
            }
            if (s.uncommitted.isNotEmpty()) {
                // The commit writes all of uci's upnpd delta to flash, not only the lines above.
                val dim = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp)
                Text(stringResource(R.string.upnp_review_uncommitted), style = dim)
                s.uncommitted.forEach { Text(Upnp.printable(it), style = mono(11f, 500, Wrt.Amber, lineHeight = 19.sp)) }
            }
            // The line both Apply commands end with; after a failed commit, all that runs.
            Text(Commands.upnpCommit(want.service), style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
        }
        ReviewNote(stringResource(if (commitOnly) R.string.upnp_review_dry_commit else R.string.upnp_review_dry_batch))
        if (want.service && saved.service) {
            ReviewNote(stringResource(R.string.upnp_review_restart))
        }
        if (want.service && !s.running && s.fw4) {
            ReviewNote(stringResource(R.string.upnp_review_fw4))
        }
        if (want.service && !saved.service && s.leases.isNotEmpty()) {
            NoteCard(pluralStringResource(R.plurals.upnp_review_leases, leaseQuantity(s), Upnp.leaseCount(s)))
        }
        store.outcome?.takeIf { tried && it.tone == UpnpOutcome.Tone.FAILED }?.let {
            Text(it.message.resolve(), style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton(
            if (store.applying) stringResource(R.string.common_applying)
            else pluralStringResource(R.plurals.common_apply_changes, count, count),
            enabled = !store.applying && count > 0,
            onClick = {
                tried = true
                onApply()
            },
        )
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(enabled = !store.applying, onClick = onRevertAll), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.common_discard_all), style = sans(13f, 600, Wrt.TextSecondary))
        }
    }
}

// ---- small pieces ----

/**
 * The count the lease-file sentences are said for: the mappings read, and never "one" when the
 * file runs on past the read, since its count then reads "1+" ([Upnp.leaseCount]).
 */
private fun leaseQuantity(s: UpnpState): Int = if (s.leasesCut && s.leases.size == 1) 2 else s.leases.size

@Composable
private fun ReviewNote(text: String) {
    Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 10.dp))
}

/** Shell lines in the design's code box: comments dim, each command after a `$`. */
@Composable
private fun CodeBlock(comments: List<String>, commands: List<String>) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgCode, RoundedCornerShape(9.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
    ) {
        comments.forEach { Text("# $it", style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp)) }
        commands.forEach { Text("$ $it", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp)) }
    }
}

@Composable
private fun AmberLine(text: String) {
    Row(Modifier.padding(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(13.dp), tint = Wrt.Amber)
        Text(text, style = sans(10.5f, 400, Wrt.Amber, lineHeight = 15.sp))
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

@Composable
private fun HairLine() = Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
