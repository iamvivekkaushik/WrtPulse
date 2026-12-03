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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.data.UpnpOutcome
import com.vivekkaushik.wrtpulse.data.UpnpStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Upnp
import com.vivekkaushik.wrtpulse.ops.UpnpLease
import com.vivekkaushik.wrtpulse.ops.UpnpState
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
            FormTopBar("UPnP & NAT-PMP", onBack = { if (store?.applying != true) onBack() }) {
                Text(
                    "$latencyMs ms",
                    style = mono(10.5f, 500, Wrt.TextTertiary),
                    modifier = Modifier
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            if (store == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Connect to a router to see its UPnP.", style = sans(12f, 500, Wrt.TextDim))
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
                            store.error ?: "reading miniupnpd over ssh…",
                            style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                        )
                        ReadCommand()
                    } else {
                        StatusLine(s)
                        store.error?.let { Text("Couldn't re-read the router: $it", style = mono(9.5f, 500, Wrt.Red)) }
                        store.outcome?.let { OutcomeLine(it) }
                        if (s.uncommitted.isNotEmpty()) {
                            // `uci show` reads what is staged in /tmp/.uci too, so the page shows these as set.
                            AmberLine(
                                "uci holds upnpd changes it hasn't committed (uci changes upnpd lists " +
                                    "${s.uncommitted.size}). The page reads them as set, but they aren't on flash, " +
                                    "and a reboot loses them." +
                                    if (store.commitOnly) " Review & Apply commits them." else ""
                            )
                        }
                        when {
                            !s.installed -> {
                                InstallOffer(store.packageName()) { installOpen = true }
                                ReadCommand()
                            }
                            !s.config.present && s.config.otherSection -> {
                                // The init script reads `config` alone, so it runs miniupnpd on defaults.
                                NoteCard(
                                    "While this is on, any device on the LAN can open a port from the internet to " +
                                        "itself. Nobody is asked."
                                )
                                AmberLine(
                                    "uci has a upnpd section, but none named config, the only one miniupnpd's init " +
                                        "script reads. So it starts miniupnpd on its defaults: UPnP IGD and NAT-PMP " +
                                        "on, secure mode on, and no lease file to list ports from. The switches here, " +
                                        "like LuCI's, set upnpd.config, so there are none to show until it exists."
                                )
                                ReadCommand()
                            }
                            !s.config.present -> {
                                EmptyNote(
                                    "miniupnpd is installed, but uci has no upnpd.config section for the switches " +
                                        "to set. Reinstalling the package puts its default config back."
                                )
                                ReadCommand()
                            }
                            else -> Settings(store, s) { lease -> scope.launch { store.remove(lease) } }
                        }
                    }
                    Text(
                        "Re-read every ${UPNP_REFRESH_MS / 1000} s while open. Names are the Clients tab's, from DHCP " +
                            "leases and the names you gave; expiry is on the router's clock.",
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
                    countLabel = (if (store.commitOnly) "Uncommitted line" else "Unsaved change") + if (n == 1) "" else "s",
                    saveLabel = "Review & Apply",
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
                PackageInstallDialog(
                    title = "Install $pkg?",
                    blurb = "Adds miniupnpd, which answers UPnP IGD, NAT-PMP and PCP. The package's own config " +
                        "has the service off (enabled '0'), so no port opens until a switch here is applied. " +
                        "An older /etc/config/upnpd left on the router would apply instead; the page re-reads after.",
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
        !s.installed -> "MINIUPNPD NOT INSTALLED" to Wrt.DotOff
        s.running -> "MINIUPNPD RUNNING" to Wrt.Green
        on -> "MINIUPNPD NOT RUNNING" to Wrt.Amber
        else -> "MINIUPNPD STOPPED" to Wrt.DotOff
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StatusDot(dot, 6.dp)
        SectionLabel(label, size = 9.5f, tracking = 0.16)
        FlexSpacer()
        if (s.installed) Text("read back: ${Upnp.readBack(s.config, "enabled")}", style = mono(9f, 500, Wrt.TextDim))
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
            "UPnP IGD", "What consoles and games ask with · enable_upnp",
            on = shown.igd, edited = shown.igd != saved.igd, enabled = editable,
        ) { store.setIgd(!shown.igd) }
        HairLine()
        SwitchRow(
            "NAT-PMP and PCP", "Apple devices and newer apps · enable_natpmp",
            on = shown.natpmp, edited = shown.natpmp != saved.natpmp, enabled = editable,
        ) { store.setNatpmp(!shown.natpmp) }
        HairLine()
        SwitchRow(
            "Secure mode", "Ports only to the device that asks · secure_mode",
            on = shown.secure, edited = shown.secure != saved.secure, enabled = editable,
        ) { store.setSecure(!shown.secure) }
    }
    // What Apply will write, before it runs, or after a failed commit the commit it will run;
    // with nothing staged, the read the switches show.
    when {
        ops.isNotEmpty() -> CodeBlock(emptyList(), ops.map { "uci $it" })
        store.commitOnly -> CodeBlock(emptyList(), listOf("uci commit upnpd"))
        else -> ReadCommand()
    }

    if (store.exposes()) {
        NoteCard(
            if (store.exposesOthers()) {
                "While this is on, any device on the LAN can open a port from the internet to itself, or to " +
                    "any other device on the LAN. Nobody is asked."
            } else {
                "While this is on, any device on the LAN can open a port from the internet to itself. Nobody is asked."
            }
        )
        Upnp.wanNote(s)?.let { note ->
            AmberLine(
                if (note.externalIp) {
                    "external_ip is ${note.reach.label}: miniupnpd refuses it and doesn't start, so no device " +
                        "can map a port."
                } else {
                    "The WAN address is ${note.reach.label}: ports mapped here can't be reached from the internet, " +
                        "and miniupnpd refuses to map any."
                }
            )
        }
    }
    if (saved.service && !s.running) {
        AmberLine("uci has miniupnpd on, but procd has no miniupnpd running. logread -e miniupnpd says why.")
    }

    val leaseFile = s.config.leaseFile
    val open = if (s.running) s.leases else emptyList()
    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        SectionLabel("OPEN NOW · ${Upnp.openCount(s)}", size = 9.5f, tracking = 0.16)
        FlexSpacer()
        Text(leaseFile ?: "no lease file", style = mono(9f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    // Only a running miniupnpd has a list here to cut short. While it is stopped, the note
    // below counts the file instead, and its count carries the "+".
    if (leaseFile != null && s.running && s.leasesCut) {
        AmberLine(
            "The lease file has ${s.leaseLines} lines, and only the first ${Upnp.LEASE_LINES} were read: " +
                "mappings after them aren't listed or counted here."
        )
    }
    when {
        leaseFile == null -> EmptyNote(
            "upnp_lease_file is empty, so miniupnpd keeps no list of the ports it opens and the app has nothing to read."
        )
        !s.running -> EmptyNote(
            if (s.leases.isEmpty()) {
                "miniupnpd isn't running, so no port is open."
            } else {
                val one = s.leases.size == 1 && !s.leasesCut
                "miniupnpd isn't running, so no port is open. The lease file still lists ${Upnp.leaseCount(s)} " +
                    "mapping${if (one) "" else "s"}, and miniupnpd opens ${if (one) "it" else "them"} again " +
                    "when it starts, unless ${if (one) "it has" else "they have"} expired by then."
            }
        )
        open.isEmpty() -> EmptyNote("No device has opened a port.")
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
                        "Remove on the first row runs at once.",
                        "It restarts miniupnpd, so every open port drops for a moment.",
                        "The device can ask for the port again.",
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
                if (edited) MonoTag("EDITED", color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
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
                    name ?: "unknown device",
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
                Text("wan :${lease.extPort}", style = mono(10.5f, 500, Wrt.TextTertiary), maxLines = 1)
                Icon(WrtIcons.ArrowRight, null, Modifier.size(12.dp), tint = Wrt.AccentInk)
                Text("${lease.intAddr} :${lease.intPort}", style = mono(10.5f, 500), maxLines = 1)
            }
            Text(Upnp.expiryLabel(lease, routerNow), style = mono(9.5f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 3.dp))
        }
        val shape = RoundedCornerShape(9.dp)
        Box(
            Modifier
                .alpha(if (enabled || busy) 1f else 0.5f)
                .border(1.dp, Wrt.Red.copy(alpha = 0.5f), shape)
                .clickable(enabled = enabled, onClick = onRemove)
                .padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Text(if (busy) "Removing…" else "Remove", style = sans(12.5f, 650, Wrt.Red), maxLines = 1)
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
            Text("miniupnpd isn't installed", style = sans(12.5f, 600))
            Text(
                "Without it the router answers no UPnP or NAT-PMP, and no device can open a port. Install $pkg " +
                    "to switch them on here.",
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
        Text(o.message, style = mono(10f, 500, color, lineHeight = 14.sp))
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
            Text("Review changes", style = sans(16f, 650))
            FlexSpacer()
            Text(
                if (commitOnly) {
                    "uci commit · $count line${if (count == 1) "" else "s"}"
                } else {
                    "uci batch · ${ops.size} op${if (ops.size == 1) "" else "s"}"
                },
                style = mono(10.5f, 500, Wrt.TextDim),
            )
        }
        val lead = if (commitOnly) {
            "uci holds these lines but hasn't committed them, so they aren't on flash. Apply commits them, and "
        } else {
            "These run on the router when you apply. Then uci commits upnpd, and "
        }
        Text(
            lead + if (want.service) {
                "miniupnpd is set to start at boot and restarted, which is what loads the change."
            } else {
                "miniupnpd is stopped and no longer started at boot."
            },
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
            Text("# upnpd", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
            store.diffLines().forEach { (line, added) ->
                Text(line, style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
            }
            if (s.uncommitted.isNotEmpty()) {
                // The commit writes all of uci's upnpd delta to flash, not only the lines above.
                val dim = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp)
                Text("# uci changes upnpd: not on flash yet, and the commit takes them", style = dim)
                s.uncommitted.forEach { Text(Upnp.printable(it), style = mono(11f, 500, Wrt.Amber, lineHeight = 19.sp)) }
            }
            // The line both Apply commands end with; after a failed commit, all that runs.
            Text(Commands.upnpCommit(want.service), style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
        }
        val preview = if (commitOnly) {
            "The lines are what uci changes upnpd lists now."
        } else {
            "These lines are the preview, what uci changes upnpd would list once staged."
        }
        ReviewNote(
            "No dry run: miniupnpd has none. $preview After Apply the app re-reads uci and procd until miniupnpd " +
                "shows the change, for up to 10 s."
        )
        if (want.service && saved.service) {
            ReviewNote("The restart drops every open port for a moment; miniupnpd opens again the ones its lease file lists.")
        }
        if (want.service && !s.running && s.fw4) {
            ReviewNote("On a first start, as after an install, the init script runs fw4 reload if fw4 hasn't loaded miniupnpd's chains yet.")
        }
        if (want.service && !saved.service && s.leases.isNotEmpty()) {
            val one = s.leases.size == 1 && !s.leasesCut
            NoteCard(
                "The lease file still lists ${Upnp.leaseCount(s)} mapping${if (one) "" else "s"} from before. miniupnpd " +
                    "opens ${if (one) "it" else "them"} again when it starts, unless ${if (one) "it has" else "they have"} expired."
            )
        }
        store.outcome?.takeIf { tried && it.tone == UpnpOutcome.Tone.FAILED }?.let {
            Text(it.message, style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton(
            when {
                store.applying -> "Applying…"
                count == 1 -> "Apply 1 change"
                else -> "Apply $count changes"
            },
            enabled = !store.applying && count > 0,
            onClick = {
                tried = true
                onApply()
            },
        )
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(enabled = !store.applying, onClick = onRevertAll), contentAlignment = Alignment.Center) {
            Text("Discard all", style = sans(13f, 600, Wrt.TextSecondary))
        }
    }
}

// ---- small pieces ----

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
