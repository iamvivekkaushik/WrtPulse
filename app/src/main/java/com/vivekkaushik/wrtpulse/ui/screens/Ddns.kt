package com.vivekkaushik.wrtpulse.ui.screens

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
import androidx.compose.runtime.LaunchedEffect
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
import com.vivekkaushik.wrtpulse.data.DdnsStore
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Ddns
import com.vivekkaushik.wrtpulse.ops.DdnsDraft
import com.vivekkaushik.wrtpulse.ops.DdnsProvider
import com.vivekkaushik.wrtpulse.ops.DdnsService
import com.vivekkaushik.wrtpulse.ops.DdnsState
import com.vivekkaushik.wrtpulse.ops.DdnsSync
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.dashedBorder
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

/**
 * Internet & WAN › Dynamic DNS (design 21): each ddns-scripts service with the address DNS
 * answers for it against the interface's address now, when it last registered, Update now, and
 * an add/edit form for DuckDNS, Cloudflare, No-IP, dynv6 or a custom URL. Every change is staged
 * and applied with Review & Apply; tokens are masked in everything shown.
 */
@Composable
fun DdnsScreen(store: DdnsStore?, latencyMs: Int, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    // The section the form is open on; null on the list.
    var editing by remember { mutableStateOf<String?>(null) }
    var reviewOpen by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(enabled = reviewOpen || editing != null) {
        if (reviewOpen) reviewOpen = false else editing = null
    }
    val editDraft = editing?.let { store?.draft(it) }
    // A section that stopped existing (a new one discarded, a delete applied) closes the form.
    LaunchedEffect(editing, editDraft == null, store?.state == null) {
        if (editing != null && editDraft == null && store?.state != null) editing = null
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
            val title = when {
                editDraft == null -> "Dynamic DNS"
                editDraft.isNew -> "Add DDNS service"
                else -> "Edit ${editDraft.section}"
            }
            FormTopBar(title, { if (editing != null) editing = null else onBack() }) {
                Text(
                    "$latencyMs ms",
                    style = mono(10.5f, 500, Wrt.TextTertiary),
                    modifier = Modifier
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            if (store == null) {
                // Demo mode: the demo router's services, read-only.
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ServiceList(null, Demo.ddns, onEdit = {}, onInstall = {})
                    Text(
                        "Demo router. Connect to a router to set up dynamic DNS.",
                        style = sans(10.5f, 400, Wrt.TextDim),
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                return@Column
            }
            LaunchedEffect(store) { store.load() }
            PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying && store.updating == null) store.load() }) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val s = store.state
                    if (s == null) {
                        Text(
                            store.error ?: "reading ddns over ssh…",
                            style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                        )
                        ReadCommand(null)
                    } else {
                        store.error?.let { Text("Couldn't re-read the router: $it", style = mono(9.5f, 500, Wrt.Red)) }
                        if (editDraft != null) {
                            EditForm(store, s, editDraft, onInstall = { installing = it }, onSection = { editing = it }, onClose = { editing = null })
                        } else {
                            store.outcome?.let { OutcomeLine(it.ok, it.message) }
                            ServiceList(store, s, onEdit = { editing = it }, onInstall = { installing = it })
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
            val sectionPending = editing?.let { sec -> store.staged.containsKey(sec) } == true
            if (store.pendingCount > 0 && (editing == null || sectionPending)) {
                FormActionBar(
                    pendingCount = store.pendingCount,
                    countLabel = if (store.pendingCount == 1) "Unsaved service" else "Unsaved services",
                    saveLabel = "Review & Apply",
                    saveEnabled = !store.applying && store.updating == null,
                    // On the form, Cancel drops that service's edit; on the list, all of them.
                    onCancel = {
                        val sec = editing
                        if (sec != null) {
                            store.unstage(sec)
                            editing = null
                        } else {
                            store.revert()
                        }
                    },
                    onSave = { reviewOpen = true },
                )
            }
        }
        if (store != null) {
            SheetHost(visible = reviewOpen, onDismiss = { reviewOpen = false }) {
                DdnsReviewSheet(
                    store = store,
                    onApply = {
                        scope.launch {
                            if (store.startApply().await()) {
                                reviewOpen = false
                                editing = null
                            }
                        }
                    },
                    onRevertAll = { store.revert(); reviewOpen = false; editing = null },
                )
            }
            installing?.let { pkg ->
                PackageInstallDialog(
                    title = "Install $pkg?",
                    blurb = installBlurb(pkg),
                    plan = { store.planInstall(pkg) },
                    install = { store.install(pkg) },
                    onDismiss = { installing = null },
                    command = Commands.ddnsInstall(pkg),
                )
            }
        }
    }
}

private fun installBlurb(pkg: String): String = when (pkg) {
    Ddns.PACKAGE -> "Adds ddns-scripts, the updater that keeps a name at a dynamic DNS provider pointing at this " +
        "router's address, with the provider files for DuckDNS, dynv6 and many more (ddns-scripts-services). " +
        "Its own sample services are off, so nothing registers until a service here is applied."
    Ddns.CA_PACKAGE -> "Adds the CA certificates (${Ddns.CA_FILE}) the updater checks the provider's HTTPS " +
        "certificate against. Without them the token would go out over a connection nothing verified."
    else -> "Adds the provider file and the script ddns-scripts uses for this provider" +
        (if (pkg == "ddns-scripts-cloudflare") ", and curl, which the Cloudflare script talks to its API with." else ".")
}

// ---------------------------------------------------------------------------
// The list
// ---------------------------------------------------------------------------

@Composable
private fun ServiceList(store: DdnsStore?, s: DdnsState, onEdit: (String) -> Unit, onInstall: (String) -> Unit) {
    if (!s.installed) {
        InstallOffer(onSetUp = { onInstall(Ddns.PACKAGE) })
        ReadCommand(null)
        return
    }
    if (s.uncommitted > 0) {
        NoteCard(
            "uci holds ${s.uncommitted} ddns change${if (s.uncommitted == 1) "" else "s"} nobody committed. The " +
                "cards show them; Apply commits them with yours, and a reboot drops them."
        )
    }
    s.services.forEach { svc -> ServiceCard(store, s, svc, onEdit) }
    // The demo (no store) shows the services only: nothing in it can be staged.
    if (store != null) ServiceEditing(store, s, onEdit)

    if (!s.bootEnabled && s.services.any { it.on }) {
        AmberLine("/etc/init.d/ddns isn't enabled, so the services won't start after a reboot. The next Apply enables it.")
    }

    FieldLabel("LAST LINES · LOGREAD -E DDNS")
    LogBox(s.log)
    val first = s.services.firstOrNull { it.on } ?: s.services.firstOrNull()
    Text(
        if (first != null) {
            "The updater runs on the router. It checks every ${Ddns.duration(Ddns.checkSeconds(first))} and registers " +
                "again every ${Ddns.duration(Ddns.forceSeconds(first))}, whether or not this app is open."
        } else {
            "The updater runs on the router, whether or not this app is open."
        },
        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
        modifier = Modifier.padding(horizontal = 2.dp),
    )
    ReadCommand(first?.section)
}

/** The staged new services, Add service and the hint under it. */
@Composable
private fun ServiceEditing(store: DdnsStore, s: DdnsState, onEdit: (String) -> Unit) {
    store.added().forEach { d -> NewCard(store, d, onEdit) }
    if (s.services.isEmpty() && store.added().isEmpty()) {
        Text("No services yet.", style = sans(11.5f, 500, Wrt.TextDim), modifier = Modifier.padding(horizontal = 2.dp))
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .dashedBorder(Wrt.BorderInput, 12.dp)
            .clickable(enabled = !store.applying) { store.addNew()?.let(onEdit) },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(WrtIcons.Plus, null, Modifier.size(15.dp), tint = Wrt.TextSecondary)
        Spacer(Modifier.size(8.dp))
        Text("Add service", style = sans(13f, 600, Wrt.TextSecondary))
    }
    Text(
        "Tap a service to edit or delete it. Switches apply after review.",
        style = sans(10.5f, 400, Wrt.TextDim),
        modifier = Modifier.fillMaxWidth(),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

/** A section uci has: its state, its switch and Update now. */
@Composable
private fun ServiceCard(store: DdnsStore?, s: DdnsState, svc: DdnsService, onEdit: (String) -> Unit) {
    // No store: the demo's card, as the router has it and nothing to tap.
    val on = if (store == null) svc.on else store.draft(svc.section)?.on ?: return
    val removing = store?.removing(svc.section) == true
    val edited = store?.staged?.containsKey(svc.section) == true && !removing
    val busy = store == null || store.applying
    val run = s.runs[svc.section]
    val sync = Ddns.sync(s, svc)
    val dot = when {
        !svc.on -> Wrt.TextDim
        run?.pid == null -> Wrt.Red
        sync == DdnsSync.DIFFERS -> Wrt.Amber
        else -> Wrt.Green
    }
    Column(
        Modifier
            .fillMaxWidth()
            .alpha(if (removing) 0.55f else 1f)
            .border(1.dp, if (edited || removing) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .clickable(enabled = !busy) { onEdit(svc.section) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusDot(dot, 6.dp)
            Text(
                svc.lookupHost?.ifBlank { null } ?: svc.section,
                style = sans(13.5f, 650),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            MonoTag(svc.providerLabel.uppercase())
            when {
                removing -> MonoTag("DELETE", color = Wrt.Red, border = Wrt.Red.copy(alpha = 0.5f))
                edited -> MonoTag("EDITED", color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
            }
            FlexSpacer()
            WToggle(on, if (store == null || store.applying || removing) null else ({ store.toggle(svc.section) }))
        }
        AddressWell(registered = Ddns.registered(s, svc), now = Ddns.wanNow(s, svc), sync = sync, ipv6 = svc.ipv6)
        val updating = store?.updating == svc.section
        val canUpdate = store != null && svc.on && !edited && !removing && store.updating == null && !store.applying
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                Ddns.timing(s, svc).joinToString("\n"),
                style = mono(10f, 500, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.weight(1f),
            )
            if (svc.on) {
                Box(
                    Modifier
                        .alpha(if (canUpdate || updating || store == null) 1f else 0.5f)
                        .background(Wrt.Accent, RoundedCornerShape(9.dp))
                        .clickable(enabled = canUpdate) { store?.startUpdate(svc.section) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) { Text(if (updating) "Updating…" else "Update now", style = sans(12f, 650, Wrt.OnAccent), maxLines = 1) }
            }
        }
        store?.updateOutcome?.takeIf { it.first == svc.section }?.let { OutcomeLine(it.second.ok, it.second.message) }
        if (svc.on) UpdateCommand(svc.section, s.procd)
        if (svc.provider == null && !svc.on) {
            Text(
                "Set up outside the app (${svc.providerLabel}). The switch and Delete work here; edit its details in LuCI or the terminal.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            )
        }
    }
}

/** A service staged but not in uci yet. */
@Composable
private fun NewCard(store: DdnsStore, d: DdnsDraft, onEdit: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
            .background(Wrt.Accent.copy(alpha = 0.05f), RoundedCornerShape(13.dp))
            .clickable(enabled = !store.applying) { onEdit(d.section) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            Ddns.fullHost(d).ifEmpty { "new service" },
            style = sans(13.5f, 650),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        MonoTag((d.provider?.label ?: "?").uppercase())
        MonoTag("NEW", color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
        FlexSpacer()
        Text("ddns.${d.section}", style = mono(10f, 500, Wrt.TextDim))
    }
}

/** REGISTERED against WAN NOW, and whether they match. */
@Composable
private fun AddressWell(registered: String?, now: String?, sync: DdnsSync, ipv6: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("REGISTERED", style = mono(8.5f, 600, Wrt.TextDim))
            Text(registered ?: "—", style = mono(if (ipv6) 10.5f else 12.5f, 600), maxLines = 2, modifier = Modifier.padding(top = 4.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(if (ipv6) "WAN NOW · V6" else "WAN NOW", style = mono(8.5f, 600, Wrt.TextDim))
            Text(now ?: "—", style = mono(if (ipv6) 10.5f else 12.5f, 600), maxLines = 2, modifier = Modifier.padding(top = 4.dp))
        }
        when (sync) {
            DdnsSync.IN_SYNC -> MonoTag("IN SYNC", color = Wrt.Green, border = Wrt.Green.copy(alpha = 0.5f))
            DdnsSync.DIFFERS -> MonoTag("DIFFERS", color = Wrt.Amber, border = Wrt.Amber.copy(alpha = 0.5f))
            DdnsSync.UNKNOWN -> Unit
        }
    }
}

/** Update now's command: the short form, and what really runs a tap away. */
@Composable
private fun UpdateCommand(section: String, procd: Boolean) {
    var full by remember { mutableStateOf(false) }
    if (!full) {
        CodeLine(Commands.ddnsUpdateNowShort(section, procd), onView = { full = true })
    } else {
        Box(Modifier.clickable { full = false }) { CodeLine(Commands.ddnsUpdateNow(section)) }
    }
}

@Composable
private fun LogBox(lines: List<String>) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
            .background(Wrt.BgCode, RoundedCornerShape(11.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (lines.isEmpty()) {
            Text("no ddns lines in the log", style = mono(10f, 500, Wrt.TextDim))
        } else {
            lines.takeLast(8).forEach {
                Text(logLine(it), style = mono(10f, 500, Wrt.TextSecondary, lineHeight = 15.sp), softWrap = false, maxLines = 1)
            }
        }
    }
}

/**
 * A syslog line as the box shows it: `19:26:07 duckdns: …`, the date, level and tag cut, when it
 * has logread's shape (`Thu Dec  5 19:26:07 2026 user.notice ddns-scripts[4312]: duckdns: …`).
 */
internal fun logLine(line: String): String {
    val m = Regex("""^\w{3} \w{3} +\d+ (\d\d:\d\d:\d\d) \d{4} \S+ ddns-scripts\[\d+]: (.*)$""").find(line) ?: return line
    return "${m.groupValues[1]} ${m.groupValues[2]}"
}

/** What the page reads: the run files of the first service, and the whole read a tap away. */
@Composable
private fun ReadCommand(section: String?) {
    var full by remember { mutableStateOf(false) }
    if (full) {
        Box(Modifier.clickable { full = false }) { CodeLine(Commands.DDNS_STATE) }
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgCode, RoundedCornerShape(9.dp))
            .clickable { full = true }
            .padding(horizontal = 11.dp, vertical = 9.dp),
    ) {
        Text("# this screen reads", style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp))
        Text("$ uci -X show ddns   # passwords blanked on the router", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
        if (section != null) {
            Text("$ cat ${Commands.DDNS_RUNDIR}/$section.ip", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
            Text("$ cat ${Commands.DDNS_RUNDIR}/$section.update", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
        }
        Text("$ logread -e ddns", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
        Text("· view command", style = mono(9.5f, 600, Wrt.AccentInk, lineHeight = 14.sp))
    }
}

// ---------------------------------------------------------------------------
// The form
// ---------------------------------------------------------------------------

@Composable
private fun EditForm(
    store: DdnsStore,
    s: DdnsState,
    d: DdnsDraft,
    onInstall: (String) -> Unit,
    onSection: (String) -> Unit,
    onClose: () -> Unit,
) {
    val editable = !store.applying
    val p = d.provider
    val svc = store.service(d.section)
    if (p == null) {
        NoteCard(
            "ddns.${d.section} was set up outside the app (${svc?.providerLabel ?: "unknown provider"}). Its switch " +
                "and Delete work here; edit its details in LuCI or the terminal."
        )
        DeleteRow(store, d, onClose)
        return
    }

    Column {
        FieldLabel("PROVIDER")
        if (d.isNew) {
            FormSelect(p.label, DdnsProvider.entries.map { it.label }) { label ->
                DdnsProvider.entries.firstOrNull { it.label == label }?.let { onSection(store.setProvider(d.section, it)) }
            }
        } else {
            FormSelect(p.label, listOf(p.label)) {}
        }
        Text(p.site, style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 5.dp, start = 2.dp))
    }
    PackageWell(s, p, onInstall)

    Column {
        FieldLabel("HOSTNAME")
        val host = Ddns.fullHost(d)
        FormTextField(d.host, { if (editable) store.edit(d.section) { x -> x.copy(host = it.trim()) } }) {
            if (Ddns.validHost(host)) Icon(WrtIcons.Check, "valid", Modifier.size(15.dp), tint = Wrt.Green)
        }
        Hint(hostHint(d))
    }
    if (p == DdnsProvider.CLOUDFLARE) {
        Column {
            FieldLabel("ZONE")
            FormTextField(d.zone, { if (editable) store.edit(d.section) { x -> x.copy(zone = it.trim()) } }) {
                val def = Ddns.defaultZone(d.host)
                if (d.zone.isEmpty() && Ddns.validHost(def)) {
                    Text(
                        "use $def",
                        style = mono(10f, 600, Wrt.AccentInk),
                        modifier = Modifier.clickable { store.edit(d.section) { x -> x.copy(zone = def) } },
                    )
                }
            }
            Hint("The Cloudflare zone the name is in. The API token needs Zone.DNS edit on it.")
        }
    }
    if (p.asksUsername) {
        Column {
            FieldLabel(if (p == DdnsProvider.CUSTOM) "USERNAME · OPTIONAL" else "USERNAME")
            FormTextField(d.username, { if (editable) store.edit(d.section) { x -> x.copy(username = it) } })
            if (p == DdnsProvider.CUSTOM) Hint("Goes where the URL has [USERNAME].")
        }
    }
    if (p == DdnsProvider.CUSTOM) {
        Column {
            FieldLabel("UPDATE URL")
            FormTextField(d.url, { if (editable) store.edit(d.section) { x -> x.copy(url = it.trim()) } })
            Hint(
                if (svc?.urlSet == true && d.url.isEmpty()) "The router has one; it isn't read back, since a URL can hold a login. Type a new one to replace it."
                else "[DOMAIN], [USERNAME], [PASSWORD] and [IP] are filled in by the updater."
            )
        }
    }
    SecretField(store, d, svc?.passwordSet == true, editable)

    Column {
        FieldLabel("INTERFACE")
        FormSelect(d.iface.ifEmpty { "—" }, Ddns.ifaces(s, d.iface)) { if (editable) store.edit(d.section) { x -> x.copy(iface = it) } }
        Text(Ddns.ifaceHint(s, d.iface), style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 5.dp, start = 2.dp))
        Hint("The uplink whose address is registered. It updates when that comes up.")
    }

    store.problems(d.section).forEach { ProblemCard(it) }
    val lines = store.shownOps().filter { it.contains("ddns.${d.section}.") || it.contains("ddns.${d.section}=") || it == "delete ddns.${d.section}" }
    if (lines.isNotEmpty()) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
                .background(Wrt.BgCode, RoundedCornerShape(9.dp))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 11.dp, vertical = 9.dp),
        ) {
            lines.forEach { Text("$ uci $it", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp), softWrap = false) }
        }
    }
    if (!d.isNew) DeleteRow(store, d, onClose)
}

private fun hostHint(d: DdnsDraft): String {
    val host = Ddns.fullHost(d)
    if (!Ddns.validHost(host)) {
        return if (d.provider == DdnsProvider.DUCKDNS) "Your DuckDNS name, like home-gw.duckdns.org (or just home-gw)." else "The full name, like home.example.com."
    }
    val domain = Ddns.domainOf(d)
    val user = Ddns.wanted(d).firstOrNull { it.first == "username" }?.second
    val parts = listOfNotNull(
        if (domain == host) "written as lookup_host and domain" else "lookup_host '$host' · domain '$domain'",
        user?.takeIf { d.provider == DdnsProvider.DUCKDNS || d.provider == DdnsProvider.CLOUDFLARE }?.let { "username '$it'" },
    )
    return parts.joinToString(" · ")
}

@Composable
private fun SecretField(store: DdnsStore, d: DdnsDraft, keeps: Boolean, editable: Boolean) {
    var reveal by remember { mutableStateOf(false) }
    val p = d.provider ?: return
    Column {
        FieldLabel(p.secretLabel + if (p == DdnsProvider.CUSTOM) " · OPTIONAL" else "")
        FormTextField(d.secret, { if (editable) store.edit(d.section) { x -> x.copy(secret = it) } }, password = true, masked = !reveal) {
            if (d.secret.isEmpty() && keeps) Text("unchanged", style = mono(10f, 500, Wrt.TextDim))
            Icon(
                WrtIcons.Eye, if (reveal) "hide" else "show",
                Modifier.size(17.dp).clickable { reveal = !reveal },
                tint = if (reveal) Wrt.AccentInk else Wrt.TextTertiary,
            )
        }
        Hint(
            (if (keeps) "The router has one; it isn't read back. Type a new one to replace it. " else "") +
                "Written to /etc/config/ddns on the router, and masked in every command shown here. It is stored " +
                "there in the clear, as OpenWrt keeps it."
        )
    }
}

/** ddns-scripts, the provider's file and the CA bundle: there, or offered. */
@Composable
private fun PackageWell(s: DdnsState, p: DdnsProvider, onInstall: (String) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PlanLine("ddns-scripts", if (s.installed) "installed · ${s.version ?: "?"}" else null, Ddns.PACKAGE, onInstall)
        p.serviceName?.let { name ->
            PlanLine(p.pkg ?: "provider $name", if (name in s.providers) "installed" else null, p.pkg ?: Ddns.PACKAGE, onInstall)
        }
        if (p != DdnsProvider.CUSTOM) {
            PlanLine("https to ${p.site}", if (s.caBundle) "ca-bundle · installed" else null, Ddns.CA_PACKAGE, onInstall)
            if (!s.https && s.caBundle) {
                Text(
                    "Nothing here fetches HTTPS: no curl, no GNU wget, and uclient-fetch without libustream-ssl.",
                    style = sans(10.5f, 400, Wrt.Amber, lineHeight = 15.sp),
                )
            }
        }
        Text(
            "Cloudflare and No-IP each need one more package. It is offered with its size before anything installs.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun PlanLine(label: String, installed: String?, pkg: String, onInstall: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = mono(10.5f, 500, Wrt.TextTertiary), maxLines = 1)
        FlexSpacer()
        if (installed != null) {
            Text(installed, style = mono(10.5f, 600, Wrt.Green), maxLines = 1)
        } else {
            Text(
                "install $pkg",
                style = mono(10.5f, 600, Wrt.AccentInk),
                maxLines = 1,
                modifier = Modifier.clickable { onInstall(pkg) },
            )
        }
    }
}

@Composable
private fun DeleteRow(store: DdnsStore, d: DdnsDraft, onClose: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.Red.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .clickable(enabled = !store.applying) { store.remove(d.section); onClose() }
            .padding(vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) { Text("Delete service", style = sans(12.5f, 600, Wrt.Red)) }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 5.dp, start = 2.dp))
}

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
            Text("ddns-scripts isn't installed", style = sans(12.5f, 600))
            Text(
                "Without it the router can't keep a name pointing at its address. Install ${Ddns.PACKAGE} to add a " +
                    "DuckDNS, Cloudflare, No-IP or dynv6 name here.",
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

@Composable
private fun OutcomeLine(ok: Boolean, message: String) {
    val color = if (ok) Wrt.Green else Wrt.Red
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(if (ok) WrtIcons.Check else WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(13.dp), tint = color)
        Text(message, style = mono(10f, 500, color, lineHeight = 14.sp))
    }
}

@Composable
private fun AmberLine(text: String) {
    Row(Modifier.padding(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(13.dp), tint = Wrt.Amber)
        Text(text, style = sans(10.5f, 400, Wrt.Amber, lineHeight = 15.sp))
    }
}

// ---------------------------------------------------------------------------
// Review
// ---------------------------------------------------------------------------

@Composable
private fun DdnsReviewSheet(store: DdnsStore, onApply: () -> Unit, onRevertAll: () -> Unit) {
    val s = store.state ?: return
    val ops = store.shownOps()
    val problems = store.problems()
    val enable = store.enablesBoot()
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Review changes", style = sans(16f, 650))
            FlexSpacer()
            Text("uci batch · ${ops.size} op${if (ops.size == 1) "" else "s"}", style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            "These run on the router when you apply. Every service's updater stops, uci commits ddns" +
                (if (enable) ", /etc/init.d/ddns is enabled so the services start again after a reboot" else "") +
                ", and the updaters start again: each enabled service checks its address straight away.",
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
            Commands.ddnsApplyShown(ops, enable).forEach { line ->
                val color = when {
                    line.startsWith("set ") -> Wrt.Green
                    line.startsWith("delete ") -> Wrt.Red
                    else -> Wrt.TextDim
                }
                Text(line, style = mono(11f, 500, color, lineHeight = 19.sp), softWrap = false)
            }
        }
        ReviewNote(
            "No dry run: ddns-scripts' -d reads only the committed config, and before anything else it stops the " +
                "service's running updater. These lines are the preview. The batch goes to uci on stdin, so the " +
                "token is never on a command line; it is masked here."
        )
        ReviewNote(
            "After Apply the app re-reads uci and the updater's run files until every change reads back and each " +
                "enabled service's updater runs, or says what doesn't."
        )
        if (s.uncommitted > 0) {
            NoteCard(
                "uci already holds ${s.uncommitted} uncommitted ddns change${if (s.uncommitted == 1) "" else "s"} from " +
                    "outside the app. The commit writes ${if (s.uncommitted == 1) "it" else "them"} too."
            )
        }
        problems.forEach { ProblemCard(it, top = 10.dp) }
        store.outcome?.takeIf { !it.ok }?.let {
            Text(it.message, style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton(
            when {
                store.applying -> "Applying…"
                ops.size == 1 -> "Apply 1 change"
                else -> "Apply ${ops.size} changes"
            },
            enabled = !store.applying && store.updating == null && ops.isNotEmpty() && problems.isEmpty(),
            onClick = onApply,
        )
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(enabled = !store.applying, onClick = onRevertAll),
            contentAlignment = Alignment.Center,
        ) {
            Text("Discard all", style = sans(13f, 600, Wrt.TextSecondary))
        }
    }
}

@Composable
private fun ReviewNote(text: String) {
    Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 10.dp))
}
