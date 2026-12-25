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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.data.DnsStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Dns
import com.vivekkaushik.wrtpulse.ops.DnsDraft
import com.vivekkaushik.wrtpulse.ops.DnsLookup
import com.vivekkaushik.wrtpulse.ops.DnsMode
import com.vivekkaushik.wrtpulse.ops.DnsPreset
import com.vivekkaushik.wrtpulse.ops.DnsState
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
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
            FormTopBar(stringResource(R.string.dns_title), onBack) {
                Text(
                    stringResource(R.string.common_latency_ms, latencyMs),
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
                        stringResource(R.string.dns_demo),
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
                            store.error?.resolve() ?: stringResource(R.string.dns_reading),
                            style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                        )
                        ReadCommand()
                    } else {
                        store.error?.let { Text(stringResource(R.string.dns_error_reread, it.resolve()), style = mono(9.5f, 500, Wrt.Red)) }
                        store.outcome?.let { OutcomeLine(it.ok, it.message.resolve()) }
                        DnsPage(store, s, d, onInstall = { installing = true })
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
            if (store.pendingCount > 0) {
                FormActionBar(
                    pendingCount = store.pendingCount,
                    countLabel = stringResource(R.string.dns_unsaved),
                    saveLabel = stringResource(R.string.common_review_apply),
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
                    onInstall = { reviewOpen = false; installing = true },
                )
            }
            if (installing) {
                PackageInstallDialogOutcome(
                    title = stringResource(R.string.dns_install_title, Dns.DOH_PACKAGE),
                    blurb = stringResource(R.string.dns_install_blurb),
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
    // The offer takes the place of the problem card and of Start: neither helps until the package is there.
    val needsPackage = d.mode == DnsMode.DOH && !s.dohInstalled
    ModeSegment(d.mode, s.dohInstalled) { if (editable) store!!.setMode(it) }
    if (needsPackage) {
        InstallOffer(onInstall)
    } else if (!s.dohInstalled) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(R.string.dns_doh_missing, Dns.DOH_PACKAGE),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .alpha(if (store != null) 1f else 0.5f)
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(9.dp))
                    .clickable(enabled = editable, onClick = onInstall)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) { Text(stringResource(R.string.dns_setup), style = sans(12f, 600)) }
        }
    }
    if (s.uncommitted > 0) {
        val where = s.uncommittedIn.filter { it.value > 0 && it.key != DnsState.ANY_PACKAGE }.keys.sorted()
            .joinToString(", ")
        NoteCard(
            if (where.isEmpty()) pluralStringResource(R.plurals.dns_uncommitted, s.uncommitted, s.uncommitted)
            else pluralStringResource(R.plurals.dns_uncommitted_in, s.uncommitted, s.uncommitted, where)
        )
    }
    when (d.mode) {
        DnsMode.ISP -> IspPart(s)
        DnsMode.CUSTOM -> CustomPart(store, s, d, editable)
        DnsMode.DOH -> DohPart(store, s, d, editable)
        DnsMode.OTHER -> NoteCard(stringResource(R.string.dns_other_note))
    }
    if (!needsPackage) store?.problems()?.forEach { ProblemCard(it.resolve()) }
    AnsweringCard(s, staged = store?.staged != null)
    Dns.health(s).forEach { ProblemCard(it.resolve()) }
    if (store != null && store.staged == null && !needsPackage && Dns.startPending(s)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(R.string.dns_start_pending, Dns.DOH_PACKAGE),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(9.dp))
                    .clickable(enabled = editable, onClick = store::stageStart)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) { Text(stringResource(R.string.dns_start_button), style = sans(12f, 600)) }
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
            steps.ops.forEach { Text("$ uci $it", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp), softWrap = false) } // i18n-keep: the command shown
            if (steps.stopDoh) Text("$ ${Commands.DOH_INIT} stop", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp), softWrap = false) // i18n-keep: the command shown
            if (steps.disableDoh) Text("$ ${Commands.DOH_INIT} disable", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp), softWrap = false) // i18n-keep: the command shown
            if (steps.startDoh) Text("$ ${Commands.DOH_INIT} enable && … start", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp), softWrap = false) // i18n-keep: the command shown
        }
    }
    ReadCommand()
}

/** https-dns-proxy isn't installed: DNS over HTTPS can't be applied without it. */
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
            Text(stringResource(R.string.ddns_offer_title, Dns.DOH_PACKAGE), style = sans(12.5f, 600))
            Text(
                stringResource(R.string.dns_offer_body),
                style = sans(10.5f, 400, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Box(
            Modifier
                .background(Wrt.Accent, RoundedCornerShape(7.dp))
                .clickable(onClick = onSetUp)
                .padding(horizontal = 11.dp, vertical = 6.dp),
        ) { Text(stringResource(R.string.dns_setup), style = sans(11.5f, 600, Wrt.OnAccent)) }
    }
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
                    stringResource(m.label),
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
    val names = targets.map { if (it.static) stringResource(R.string.dns_isp_static_item, it.name) else it.name }
    Text(
        if (names.isEmpty()) stringResource(R.string.dns_isp_none)
        else stringResource(R.string.dns_isp_each, names.reduce { a, b -> stringResource(R.string.common_list_comma, a, b) }),
        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
        modifier = Modifier.padding(horizontal = 2.dp),
    )
}

@Composable
private fun PresetChips(presets: List<DnsPreset>, picked: DnsPreset?, enabled: Boolean, onPick: (DnsPreset) -> Unit) {
    Column {
        FieldLabel(stringResource(R.string.dns_label_presets))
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
            ServerField(stringResource(R.string.dns_label_primary), d.primary, Modifier.weight(1f), editable) { v -> store?.edit { it.copy(primary = v.trim()) } }
            ServerField(stringResource(R.string.dns_label_secondary), d.secondary, Modifier.weight(1f), editable) { v -> store?.edit { it.copy(secondary = v.trim()) } }
        }
        if (d.extra.isNotEmpty()) {
            Hint(stringResource(R.string.dns_hint_extra, d.extra.reduce { a, b -> stringResource(R.string.common_list_comma, a, b) }))
        }
        Hint(stringResource(preset?.blurb ?: R.string.dns_hint_custom_nextdns))
        val targets = Dns.targets(s)
        if (targets.isNotEmpty()) {
            Text(
                targets.joinToString(" · ") { t ->
                    when {
                        t.v6Only -> "${t.name}: peerdns '0'" // i18n-keep: the uci options written
                        t.static -> "${t.name}: dns" // i18n-keep: the uci option written
                        else -> "${t.name}: peerdns '0' + dns" // i18n-keep: the uci options written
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
                FieldLabel(stringResource(R.string.dns_label_nextdns))
                if (d.nextDnsId.isNotBlank()) StatusDot(if (Dns.validNextDnsId(d.nextDnsId.trim())) Wrt.Green else Wrt.Red, 5.dp)
            }
            FormTextField(d.nextDnsId, { v -> if (editable) store?.edit { it.copy(nextDnsId = v.trim()) } })
            Hint(stringResource(R.string.dns_hint_nextdns_id))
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
        Text("resolver_url  ${url ?: "—"}", style = mono(10f, 500, Wrt.TextSecondary)) // i18n-keep: uci option
        Text("bootstrap_dns ${boot ?: "—"}", style = mono(10f, 500, Wrt.TextDim)) // i18n-keep: uci option
        d.doh?.let { Text(stringResource(it.blurb), style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp)) }
        if (d.doh == null && s.doh.size == 1 && first?.url != null) {
            Text(
                stringResource(R.string.dns_doh_other_url, first.url),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            )
        }
        if (s.doh.size > 1) {
            Text(
                pluralStringResource(
                    R.plurals.dns_doh_instances, s.doh.size, s.doh.size,
                    s.doh.map { it.host ?: it.section }.reduce { a, b -> stringResource(R.string.common_list_comma, a, b) },
                ),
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
        Text(stringResource(R.string.dns_doh_rewrites_title), style = sans(12f, 600))
        Text(
            stringResource(R.string.dns_doh_rewrites_body, s.dohEntries.firstOrNull() ?: "127.0.0.1#5053"),
            style = sans(10.5f, 400, Wrt.TextSecondary, lineHeight = 15.sp),
        )
        if (m != null && m.managedByDoh) {
            val unset = stringResource(R.string.dns_value_unset)
            val noresolv = m.noresolv ?: unset
            // dnsmasq's server entries, space-separated as uci lists them.
            val servers = m.upstreams.joinToString(" ").ifEmpty { "—" }
            val kept = m.backupServers?.filter { it.isNotEmpty() }?.joinToString(" ")?.ifEmpty { null }
                ?: stringResource(R.string.dns_value_nothing)
            Text(
                when (val was = m.backupNoresolv) {
                    null -> stringResource(R.string.dns_doh_dhcp_now, noresolv, servers, kept)
                    "-1" -> stringResource(R.string.dns_doh_dhcp_now_was, noresolv, servers, kept, unset)
                    else -> stringResource(R.string.dns_doh_dhcp_now_was, noresolv, servers, kept, "'$was'")
                },
                style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp),
            )
        }
        if (s.forceDns) {
            Text(
                stringResource(R.string.dns_doh_force),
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
            Text(stringResource(R.string.dns_answering_label), style = mono(9f, 600, Wrt.TextDim))
            FlexSpacer()
            MonoTag(tag.resolve())
        }
        if (rows.isEmpty()) {
            Text(stringResource(R.string.dns_readback_no_server), style = mono(11.5f, 600, Wrt.Red))
        }
        rows.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(r.address, style = mono(11.5f, 600), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${r.via} · ${r.source.resolve()}", style = mono(10f, 500, Wrt.TextDim), maxLines = 1)
            }
        }
        val lan = s.links.firstOrNull { it.name == "lan" }?.address?.ifEmpty { null } // i18n-keep: interface name
        val asks = if (lan != null) stringResource(R.string.dns_answering_note_at, lan) else stringResource(R.string.dns_answering_note)
        Text(
            if (staged) stringResource(R.string.common_sentences_2, asks, stringResource(R.string.dns_answering_staged)) else asks,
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
                Text(stringResource(R.string.dns_lookup_title), style = sans(13f, 600))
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
            ) { Text(stringResource(if (store?.lookingUp == true) R.string.dns_lookup_asking else R.string.common_run_test), style = sans(12f, 650, Wrt.OnAccent), maxLines = 1) }
        }
        if (store != null) {
            FormTextField(store.lookupName, { store.lookupName = it })
            problem?.let { Text(it.resolve(), style = mono(10f, 500, Wrt.Red)) }
        }
        result?.let { r ->
            val line = Dns.lookupLine(r).resolve()
            Text(
                if (r.name != name.trim()) stringResource(R.string.dns_lookup_line_for, line, r.name) else line,
                style = mono(10.5f, 600, if (r.ok) Wrt.AccentInk else Wrt.Red, lineHeight = 15.sp),
            )
            if (r.ok && r.addresses.size > 1) {
                Text(r.addresses.drop(1).joinToString(" · "), style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp))
            }
        }
        Text(
            stringResource(if (staged) R.string.dns_lookup_through_staged else R.string.dns_lookup_through),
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
        Text(stringResource(R.string.dns_read_heading), style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp))
        Text("$ uci show network   # proto, peerdns, dns only", style = line) // i18n-keep: the command shown
        Text("$ uci -X show dhcp   # dnsmasq's resolver options", style = line) // i18n-keep: the command shown
        Text("$ uci -X show https-dns-proxy", style = line) // i18n-keep: the command shown
        Text("$ cat ${Commands.RESOLV_AUTO}", style = line) // i18n-keep: the command shown
        Text(stringResource(R.string.common_view_command), style = mono(9.5f, 600, Wrt.AccentInk, lineHeight = 14.sp))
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
private fun DnsReviewSheet(store: DnsStore, onApply: () -> Unit, onRevertAll: () -> Unit, onInstall: () -> Unit) {
    val s = store.state ?: return
    val steps = store.steps() ?: return
    val problems = store.problems()
    val lines = Commands.dnsApplyShown(steps)
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.common_review_changes), style = sans(16f, 650))
            FlexSpacer()
            Text(pluralStringResource(R.plurals.dns_review_count, steps.count, steps.count), style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            listOfNotNull(
                UiText.res(R.string.dns_review_intro),
                UiText.res(R.string.dns_review_stop).takeIf { steps.stopDoh },
                UiText.res(R.string.dns_review_disable).takeIf { steps.disableDoh },
                UiText.res(R.string.dns_review_reload).takeIf { steps.reloadNetwork },
                UiText.res(R.string.dns_review_start).takeIf { steps.startDoh },
            ).reduce { a, b -> UiText.res(R.string.common_sentences_2, a, b) }.resolve(),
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
                    line.startsWith("set ") || line.startsWith("add") -> Wrt.Green // i18n-keep-all: uci verbs
                    line.startsWith("delete ") -> Wrt.Red // i18n-keep: uci verb
                    else -> Wrt.TextDim
                }
                Text(line, style = mono(11f, 500, color, lineHeight = 19.sp), softWrap = false)
            }
        }
        ReviewNote(stringResource(R.string.dns_review_no_dry_run))
        ReviewNote(stringResource(R.string.dns_review_reread, DnsStore.DEFAULT_NAME))
        val swept = s.uncommitted - s.uncommittedOutside(steps.writes)
        if (swept > 0 && steps.writes.isNotEmpty()) {
            NoteCard(
                pluralStringResource(
                    if ("dhcp" in steps.writes) R.plurals.dns_review_uncommitted_dhcp else R.plurals.dns_review_uncommitted, // i18n-keep: a uci package
                    swept, swept,
                    steps.writes.sorted().joinToString(", "),
                )
            )
        }
        if (store.staged?.mode == DnsMode.DOH && !s.dohInstalled) {
            Spacer(Modifier.height(10.dp))
            InstallOffer(onInstall)
        } else {
            problems.forEach { ProblemCard(it.resolve(), top = 10.dp) }
        }
        store.outcome?.takeIf { !it.ok }?.let {
            Text(it.message.resolve(), style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton(
            if (store.applying) stringResource(R.string.common_applying)
            else pluralStringResource(R.plurals.common_apply_changes, steps.count, steps.count),
            enabled = !store.applying && !steps.isEmpty && problems.isEmpty(),
            onClick = onApply,
        )
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(enabled = !store.applying, onClick = onRevertAll),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.common_discard_all), style = sans(13f, 600, Wrt.TextSecondary))
        }
    }
}

@Composable
private fun ReviewNote(text: String) {
    Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 10.dp))
}
