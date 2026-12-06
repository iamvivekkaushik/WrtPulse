package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.data.DnsStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Dns
import com.vivekkaushik.wrtpulse.ops.DnsDraft
import com.vivekkaushik.wrtpulse.ops.DnsLookup
import com.vivekkaushik.wrtpulse.ops.DnsMode
import com.vivekkaushik.wrtpulse.ops.DnsPreset
import com.vivekkaushik.wrtpulse.ops.DnsState
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

/**
 * Internet & WAN › DNS (design 24): the ISP's servers, a custom pair, or DNS over HTTPS through
 * https-dns-proxy; provider presets; what dnsmasq asks right now, read back from the router;
 * and a lookup through it. Staged and applied with Review & Apply like every uci change.
 */
@Composable
fun DnsScreen(store: DnsStore?, latencyMs: Int, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reviewOpen by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = reviewOpen) { reviewOpen = false }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
            FormTopBar("DNS", onBack) {
                Text(
                    "$latencyMs ms",
                    style = mono(10.5f, 500, Wrt.TextTertiary),
                    modifier = Modifier
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            if (store == null) {
                // Demo mode: the demo router's resolvers and a lookup it answered, read-only.
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DnsPage(null, Demo.dns, Dns.saved(Demo.dns), onInstall = {})
                    Text(
                        "Demo router. Connect to a router to change its resolvers.",
                        style = sans(10.5f, 400, Wrt.TextDim),
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                return@Column
            }
            LaunchedEffect(store) { store.load() }
            PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying) store.load() }) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val s = store.state
                    val d = store.draft()
                    if (s == null || d == null) {
                        Text(
                            store.error ?: "reading dns over ssh…",
                            style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                        )
                        ReadCommand()
                    } else {
                        store.error?.let { Text("Couldn't re-read the router: $it", style = mono(9.5f, 500, Wrt.Red)) }
                        store.outcome?.let { OutcomeLine(it.ok, it.message) }
                        DnsPage(store, s, d, onInstall = { installing = true })
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
            if (store.pendingCount > 0) {
                FormActionBar(
                    pendingCount = store.pendingCount,
                    countLabel = "Unsaved DNS",
                    saveLabel = "Review & Apply",
                    saveEnabled = !store.applying,
                    onCancel = { store.revert() },
                    onSave = { reviewOpen = true },
                )
            }
        }
        if (store != null) {
            SheetHost(visible = reviewOpen, onDismiss = { reviewOpen = false }) {
                DnsReviewSheet(
                    store = store,
                    // A failed Apply that left nothing staged has no review to show: its outcome is on the page.
                    onApply = { scope.launch { if (store.startApply().await() || store.steps() == null) reviewOpen = false } },
                    onRevertAll = { store.revert(); reviewOpen = false },
                )
            }
            if (installing) {
                PackageInstallDialog(
                    title = "Install ${Dns.DOH_PACKAGE}?",
                    blurb = "Adds https-dns-proxy, which sends dnsmasq's questions to a resolver over HTTPS, so the " +
                        "ISP sees only an encrypted connection. OpenWrt starts it as it installs: from then on dnsmasq " +
                        "asks Cloudflare and Google over HTTPS (the package's own two), and LAN clients' own port-53 " +
                        "DNS goes to the router, until you pick a provider and apply, or switch back.",
                    plan = { store.planInstall() },
                    install = { store.install() },
                    onDismiss = { installing = false },
                    command = Commands.dnsInstall(Dns.DOH_PACKAGE),
                )
            }
        }
    }
}

/** The page under the top bar. No store: the demo's, nothing on it can be staged or run. */
@Composable
private fun DnsPage(store: DnsStore?, s: DnsState, d: DnsDraft, onInstall: () -> Unit) {
    val editable = store != null && !store.applying
    ModeSegment(d.mode, s.dohInstalled) { if (editable) store!!.setMode(it) }
    if (!s.dohInstalled) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "DNS over HTTPS needs the ${Dns.DOH_PACKAGE} package, which this router does not have.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .alpha(if (store != null) 1f else 0.5f)
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(9.dp))
                    .clickable(enabled = editable, onClick = onInstall)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) { Text("Set up", style = sans(12f, 600)) }
        }
    }
    if (s.uncommitted > 0) {
        NoteCard(
            "uci holds ${s.uncommitted} uncommitted line${if (s.uncommitted == 1) "" else "s"} in " +
                s.uncommittedIn.filter { it.value > 0 && it.key != DnsState.ANY_PACKAGE }.keys.sorted()
                    .joinToString(", ").ifEmpty { "network, https-dns-proxy or dhcp" } +
                " from outside the app. Apply commits network when it changes the uplinks and https-dns-proxy when it " +
                "changes the provider, which writes the lines there too. It doesn't commit dhcp itself, but starting or " +
                "stopping https-dns-proxy does: its init script commits dhcp, lines from outside included."
        )
    }
    when (d.mode) {
        DnsMode.ISP -> IspPart(s)
        DnsMode.CUSTOM -> CustomPart(store, s, d, editable)
        DnsMode.DOH -> DohPart(store, s, d, editable)
        DnsMode.OTHER -> NoteCard(
            "dnsmasq ignores the uplinks' resolvers (noresolv) and asks its own server list, set outside the app. " +
                "ISP's servers and Custom would change nothing while it does; change its forwardings in LuCI › DHCP " +
                "and DNS. DNS over HTTPS works on top: https-dns-proxy keeps that list and puts it back when it stops."
        )
    }
    store?.problems()?.forEach { ProblemCard(it) }
    AnsweringCard(s, staged = store?.staged != null)
    Dns.health(s).forEach { ProblemCard(it) }
    if (store != null && store.staged == null && Dns.startPending(s)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "DNS over HTTPS is chosen, but ${Dns.DOH_PACKAGE} isn't running or isn't enabled at boot.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(9.dp))
                    .clickable(enabled = editable, onClick = store::stageStart)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) { Text("Start", style = sans(12f, 600)) }
        }
    }
    LookupCard(store, staged = store?.staged != null)
    store?.steps()?.takeIf { !it.isEmpty }?.let { steps ->
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
                .background(Wrt.BgCode, RoundedCornerShape(9.dp))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 11.dp, vertical = 9.dp),
        ) {
            steps.ops.forEach { Text("$ uci $it", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp), softWrap = false) }
            if (steps.stopDoh) Text("$ ${Commands.DOH_INIT} stop", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp), softWrap = false)
            if (steps.disableDoh) Text("$ ${Commands.DOH_INIT} disable", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp), softWrap = false)
            if (steps.startDoh) Text("$ ${Commands.DOH_INIT} enable && … start", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp), softWrap = false)
        }
    }
    ReadCommand()
}

/** ISP'S SERVERS | CUSTOM | DNS OVER HTTPS, as the design draws them. */
@Composable
private fun ModeSegment(mode: DnsMode, dohInstalled: Boolean, onPick: (DnsMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(DnsMode.ISP, DnsMode.CUSTOM, DnsMode.DOH).forEach { m ->
            val on = m == mode
            val faint = m == DnsMode.DOH && !dohInstalled && !on
            Box(
                Modifier
                    .weight(1f)
                    .height(42.dp)
                    .let {
                        if (on) it.background(Wrt.Accent, RoundedCornerShape(10.dp))
                        else it.border(1.dp, if (faint) Wrt.BorderHair else Wrt.BorderInput, RoundedCornerShape(10.dp))
                    }
                    .clickable { onPick(m) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    m.label,
                    style = mono(9.5f, if (on) 650 else 500, if (on) Wrt.OnAccent else if (faint) Wrt.TextDim else Wrt.TextSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun IspPart(s: DnsState) {
    val targets = Dns.targets(s)
    Text(
        if (targets.isEmpty()) "No uplink in the wan zone."
        else "Each uplink takes the resolvers its ISP hands out (peerdns): " +
            targets.joinToString(", ") { it.name + if (it.static) " (static: keeps its own list)" else "" } + ".",
        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
        modifier = Modifier.padding(horizontal = 2.dp),
    )
}

@Composable
private fun PresetChips(presets: List<DnsPreset>, picked: DnsPreset?, enabled: Boolean, onPick: (DnsPreset) -> Unit) {
    Column {
        FieldLabel("PRESETS")
        FlowRow(
            Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            presets.forEach { p ->
                FilterChip(p.label, p == picked, mono = true, onClick = if (enabled) ({ onPick(p) }) else null)
            }
        }
    }
}

@Composable
private fun CustomPart(store: DnsStore?, s: DnsState, d: DnsDraft, editable: Boolean) {
    val preset = Dns.presetOf(d)
    PresetChips(DnsPreset.entries.filter { it.plain.isNotEmpty() }, preset, editable) { store?.pickPreset(it) }
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ServerField("PRIMARY", d.primary, Modifier.weight(1f), editable) { v -> store?.edit { it.copy(primary = v.trim()) } }
            ServerField("SECONDARY", d.secondary, Modifier.weight(1f), editable) { v -> store?.edit { it.copy(secondary = v.trim()) } }
        }
        if (d.extra.isNotEmpty()) Hint("Also kept: ${d.extra.joinToString(", ")}. A preset replaces them.")
        Hint(preset?.blurb ?: "NextDNS answers by your profile: use DNS over HTTPS with its ID, or type your profile's own addresses here.")
        val targets = Dns.targets(s)
        if (targets.isNotEmpty()) {
            Text(
                targets.joinToString(" · ") { t ->
                    when {
                        t.v6Only -> "${t.name}: peerdns '0'"
                        t.static -> "${t.name}: dns"
                        else -> "${t.name}: peerdns '0' + dns"
                    }
                },
                style = mono(10f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 4.dp, start = 2.dp),
            )
        }
    }
}

@Composable
private fun ServerField(label: String, value: String, modifier: Modifier, editable: Boolean, onChange: (String) -> Unit) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FieldLabel(label)
            if (value.isNotBlank()) StatusDot(if (Dns.validServer(value.trim()) && !Dns.loopback(value.trim())) Wrt.Green else Wrt.Red, 5.dp)
        }
        FormTextField(value, { if (editable) onChange(it) })
    }
}

@Composable
private fun DohPart(store: DnsStore?, s: DnsState, d: DnsDraft, editable: Boolean) {
    PresetChips(DnsPreset.entries, d.doh, editable && s.dohInstalled) { store?.pickPreset(it) }
    if (d.doh == DnsPreset.NEXTDNS) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FieldLabel("NEXTDNS PROFILE ID")
                if (d.nextDnsId.isNotBlank()) StatusDot(if (Dns.validNextDnsId(d.nextDnsId.trim())) Wrt.Green else Wrt.Red, 5.dp)
            }
            FormTextField(d.nextDnsId, { v -> if (editable) store?.edit { it.copy(nextDnsId = v.trim()) } })
            Hint("The six characters my.nextdns.io shows under Setup, like abc123.")
        }
    }
    val target = Dns.dohTarget(d)
    val first = s.doh.firstOrNull()
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val url = target?.first ?: first?.url
        val boot = target?.second ?: first?.bootstrap
        Text("resolver_url  ${url ?: "—"}", style = mono(10f, 500, Wrt.TextSecondary))
        Text("bootstrap_dns ${boot ?: "—"}", style = mono(10f, 500, Wrt.TextDim))
        d.doh?.let { Text(it.blurb, style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp)) }
        if (d.doh == null && s.doh.size == 1 && first?.url != null) {
            Text(
                "The router's proxy asks ${first.url}, which isn't one of these. Pick one to replace it.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            )
        }
        if (s.doh.size > 1) {
            Text(
                "The proxy has ${s.doh.size} instances (" + s.doh.joinToString(", ") { it.host ?: it.section } +
                    "); dnsmasq asks them all. Applying a provider keeps the first and deletes the rest.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            )
        }
    }
    // https-dns-proxy rewrites dnsmasq itself. Say what it does and what it keeps, and don't fight it.
    val m = s.main
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
            .background(Wrt.Accent.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text("https-dns-proxy rewrites dnsmasq itself", style = sans(12f, 600))
        Text(
            "When it starts it copies dnsmasq's server list and noresolv into doh_backup_server and " +
                "doh_backup_noresolv, sets noresolv '1' and points server at its own listener " +
                "(${s.dohEntries.firstOrNull() ?: "127.0.0.1#5053"}), then restarts dnsmasq. When it stops it puts them back. " +
                "The app writes only https-dns-proxy's config and leaves dhcp to it; switching back here stops and disables it.",
            style = sans(10.5f, 400, Wrt.TextSecondary, lineHeight = 15.sp),
        )
        if (m != null && m.managedByDoh) {
            Text(
                "dhcp now: noresolv '${m.noresolv ?: "unset"}' · server ${m.upstreams.joinToString(" ").ifEmpty { "—" }} · " +
                    "kept: " + (m.backupServers?.filter { it.isNotEmpty() }?.joinToString(" ")?.ifEmpty { "nothing" } ?: "nothing") +
                    (m.backupNoresolv?.let { ", noresolv was " + if (it == "-1") "unset" else "'$it'" } ?: ""),
                style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp),
            )
        }
        if (s.forceDns) {
            Text(
                "force_dns is on: LAN clients that ask another DNS server on port 53 or 853 are sent to the router instead.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            )
        }
    }
}

/** What dnsmasq asks right now, read back from dhcp and the resolv file. */
@Composable
private fun AnsweringCard(s: DnsState, staged: Boolean) {
    val (tag, rows) = Dns.answering(s)
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("ANSWERING NOW · READ BACK", style = mono(9f, 600, Wrt.TextDim))
            FlexSpacer()
            MonoTag(tag)
        }
        if (rows.isEmpty()) {
            Text("no server", style = mono(11.5f, 600, Wrt.Red))
        }
        rows.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(r.address, style = mono(11.5f, 600), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${r.via} · ${r.source}", style = mono(10f, 500, Wrt.TextDim), maxLines = 1)
            }
        }
        val lan = s.links.firstOrNull { it.name == "lan" }?.address?.ifEmpty { null }
        Text(
            "Clients ask the router" + (lan?.let { " at $it" } ?: "") + " and dnsmasq passes the question to these." +
                if (staged) " They stay until you apply." else "",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
        )
    }
}

/** nslookup through the router's own dnsmasq. */
@Composable
private fun LookupCard(store: DnsStore?, staged: Boolean) {
    val name = store?.lookupName ?: DnsStore.DEFAULT_NAME
    val result: DnsLookup? = if (store == null) Demo.dnsLookup else store.lookup
    val problem = store?.lookupProblem()
    val enabled = store != null && !store.lookingUp && !store.applying && problem == null
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Test a lookup", style = sans(13f, 600))
                Text(
                    Commands.dnsLookupShort(name.trim().ifEmpty { "…" }),
                    style = mono(10f, 500, Wrt.TextDim),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            Box(
                Modifier
                    .alpha(if (enabled || store?.lookingUp == true) 1f else 0.5f)
                    .background(Wrt.Accent, RoundedCornerShape(9.dp))
                    .clickable(enabled = enabled) { store?.startLookup() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) { Text(if (store?.lookingUp == true) "Asking…" else "Run test", style = sans(12f, 650, Wrt.OnAccent), maxLines = 1) }
        }
        if (store != null) {
            FormTextField(store.lookupName, { store.lookupName = it })
            problem?.let { Text(it, style = mono(10f, 500, Wrt.Red)) }
        }
        result?.let { r ->
            Text(
                Dns.lookupLine(r) + if (r.name != name.trim()) " (${r.name})" else "",
                style = mono(10.5f, 600, if (r.ok) Wrt.AccentInk else Wrt.Red, lineHeight = 15.sp),
            )
            if (r.ok && r.addresses.size > 1) {
                Text(r.addresses.drop(1).joinToString(" · "), style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp))
            }
        }
        Text(
            if (staged) "through the servers answering now, not the staged ones" else "through the servers answering now",
            style = mono(9.5f, 500, Wrt.TextDim),
        )
    }
}

/** What the page reads, and the whole read a tap away. */
@Composable
private fun ReadCommand() {
    var full by remember { mutableStateOf(false) }
    if (full) {
        Box(Modifier.clickable { full = false }) { CodeLine(Commands.DNS_STATE) }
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
        val line = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp)
        Text("# this screen reads", style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp))
        Text("$ uci show network   # proto, peerdns, dns only", style = line)
        Text("$ uci -X show dhcp   # dnsmasq's resolver options", style = line)
        Text("$ uci -X show https-dns-proxy", style = line)
        Text("$ cat ${Commands.RESOLV_AUTO}", style = line)
        Text("· view command", style = mono(9.5f, 600, Wrt.AccentInk, lineHeight = 14.sp))
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = mono(10f, 500, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 6.dp, start = 2.dp))
}

@Composable
private fun OutcomeLine(ok: Boolean, message: String) {
    val color = if (ok) Wrt.Green else Wrt.Red
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(if (ok) WrtIcons.Check else WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(13.dp), tint = color)
        Text(message, style = mono(10f, 500, color, lineHeight = 14.sp))
    }
}

// ---------------------------------------------------------------------------
// Review
// ---------------------------------------------------------------------------

@Composable
private fun DnsReviewSheet(store: DnsStore, onApply: () -> Unit, onRevertAll: () -> Unit) {
    val s = store.state ?: return
    val steps = store.steps() ?: return
    val problems = store.problems()
    val lines = Commands.dnsApplyShown(steps)
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Review changes", style = sans(16f, 650))
            FlexSpacer()
            Text("${steps.count} change${if (steps.count == 1) "" else "s"}", style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            buildString {
                append("These run on the router when you apply.")
                if (steps.stopDoh) append(" https-dns-proxy stops first, which puts dnsmasq's server list and noresolv back and restarts it.")
                if (steps.disableDoh) append(" It is disabled, so it stays off after a reboot.")
                if (steps.reloadNetwork) {
                    append(
                        " uci commits network and netifd reloads it: the uplinks take the new resolvers. A PPPoE " +
                            "uplink may redial, a few seconds without internet; the LAN and this session stay up."
                    )
                }
                if (steps.startDoh) {
                    append(
                        " uci commits https-dns-proxy, which is enabled and started: it points dnsmasq at itself and " +
                            "restarts it, a second or two without answers."
                    )
                }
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
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 13.dp, vertical = 12.dp),
        ) {
            lines.forEach { line ->
                val color = when {
                    line.startsWith("set ") || line.startsWith("add") -> Wrt.Green
                    line.startsWith("delete ") -> Wrt.Red
                    else -> Wrt.TextDim
                }
                Text(line, style = mono(11f, 500, color, lineHeight = 19.sp), softWrap = false)
            }
        }
        ReviewNote(
            "No dry run: neither netifd nor https-dns-proxy has one. These lines are the preview; the batch goes " +
                "to uci on stdin. No rollback timer either: resolvers don't carry the connection to the router, so " +
                "a wrong one can't lock the app out."
        )
        ReviewNote(
            "After Apply the app re-reads uci, the service, dnsmasq's options and the resolv file until they show " +
                "the change, then looks up ${DnsStore.DEFAULT_NAME} through dnsmasq."
        )
        val swept = s.uncommitted - s.uncommittedOutside(steps.writes)
        if (swept > 0 && steps.writes.isNotEmpty()) {
            NoteCard(
                "uci already holds $swept uncommitted line${if (swept == 1) "" else "s"} from outside the app in " +
                    "what Apply commits (${steps.writes.sorted().joinToString(", ")}" +
                    (if ("dhcp" in steps.writes) "; dhcp through https-dns-proxy's init script" else "") + "). " +
                    "The commit writes ${if (swept == 1) "it" else "them"} too."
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
                steps.count == 1 -> "Apply 1 change"
                else -> "Apply ${steps.count} changes"
            },
            enabled = !store.applying && !steps.isEmpty && problems.isEmpty(),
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
