package com.vivekkaushik.wrtpulse.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.DmzDraft
import com.vivekkaushik.wrtpulse.data.FirewallStore
import com.vivekkaushik.wrtpulse.data.ForwardDraft
import com.vivekkaushik.wrtpulse.data.RuleDraft
import com.vivekkaushik.wrtpulse.data.UpnpStore
import com.vivekkaushik.wrtpulse.ops.Lease
import com.vivekkaushik.wrtpulse.ops.Parsers.FwForward
import com.vivekkaushik.wrtpulse.ops.Parsers.FwRule
import com.vivekkaushik.wrtpulse.ops.Parsers.FwZone
import com.vivekkaushik.wrtpulse.ops.Upnp
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.RevealAction
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.SwipeToReveal
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// Firewall & security — design screens 31 to 37
// ---------------------------------------------------------------------------

private enum class FwTab(@param:StringRes val label: Int) {
    Forwards(R.string.firewall_tab_forwards), Rules(R.string.firewall_tab_rules), Zones(R.string.firewall_tab_zones),
    Dmz(R.string.firewall_tab_dmz), Defaults(R.string.firewall_tab_defaults),
}

private sealed interface FwRoute {
    data object Hub : FwRoute
    data class Tabs(val tab: FwTab) : FwRoute
    data class Forward(val draft: ForwardDraft) : FwRoute
    data class Rule(val draft: RuleDraft) : FwRoute
    /** UPnP & NAT-PMP: a hub page, so the tab bar stays. */
    data object Upnp : FwRoute
}

/** The firewall section, with its own stack so back walks the flow rather than leaving it. */
@Composable
fun FirewallSection(
    store: FirewallStore?,
    latencyMs: Int,
    onBack: (() -> Unit)?,
    onFullScreen: (Boolean) -> Unit,
    upnp: UpnpStore? = null,
) {
    val stack = remember { mutableStateListOf<FwRoute>(FwRoute.Hub) }
    val route = stack.last()
    fun push(r: FwRoute) = stack.add(r)
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) else onBack?.invoke() }
    // The system back has to walk this stack too, or a form drops the user at the Network
    // home with the hub and the tabs skipped. Wan.kt does the same for its pages.
    androidx.activity.compose.BackHandler(enabled = stack.size > 1) { pop() }
    LaunchedEffect(route) { onFullScreen(route is FwRoute.Forward || route is FwRoute.Rule) }
    LaunchedEffect(store) { if (store != null && !store.loaded) store.load() }

    when (val r = route) {
        FwRoute.Hub -> FirewallHub(store, latencyMs, onBack = onBack, upnp = upnp, onUpnp = { push(FwRoute.Upnp) }) {
            push(FwRoute.Tabs(it))
        }
        FwRoute.Upnp -> UpnpScreen(upnp, latencyMs, onBack = { pop() })
        is FwRoute.Tabs -> FirewallTabs(
            store = store,
            latencyMs = latencyMs,
            initial = r.tab,
            onBack = { pop() },
            onAddForward = { push(FwRoute.Forward(it)) },
            onAddRule = { push(FwRoute.Rule(it)) },
        )
        is FwRoute.Forward -> if (store != null) AddForwardScreen(store, r.draft, onBack = { pop() }) else pop()
        is FwRoute.Rule -> if (store != null) AddRuleScreen(store, r.draft, onBack = { pop() }) else pop()
    }
}

// ---------------------------------------------------------------------------
// 31 · Hub
// ---------------------------------------------------------------------------

@Composable
private fun FirewallHub(
    store: FirewallStore?,
    latencyMs: Int,
    onBack: (() -> Unit)?,
    upnp: UpnpStore?,
    onUpnp: () -> Unit,
    onOpen: (FwTab) -> Unit,
) {
    // The UPnP row's line is read once each time the hub shows; its own page keeps it live.
    LaunchedEffect(upnp) { upnp?.load() }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.firewall_title), onBack) { LatencyTag(latencyMs) }
        if (store == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.firewall_not_connected), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }
        PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying && !store.loading) store.load() }) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EngineCard(store)
                store.notice?.let { NoticeLine(it.resolve(), if (store.rolledBack) Wrt.Amber else Wrt.AccentInk) }
                store.error?.let { ProblemCard(it.resolve()) }
                val forwards = store.forwardRows()
                val rules = store.ruleRows()
                val zones = store.zoneRows()
                val defaults = store.defaults()
                val dmz = store.dmz()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                        .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                        .padding(horizontal = 14.dp, vertical = 2.dp),
                ) {
                    val active = forwards.count { it.enabled }
                    HubRow(
                        WrtIcons.Forwarding, stringResource(R.string.firewall_hub_forwards),
                        pluralStringResource(R.plurals.firewall_hub_forwards_active, active, active),
                    ) { onOpen(FwTab.Forwards) }
                    HairDivider()
                    // Ports the LAN's devices open for themselves, beside the ones set by hand.
                    val upnpState = upnp?.state?.takeIf { upnp.loaded }
                    val upnpOn = upnpState != null && upnpState.installed && Upnp.switches(upnpState.config).service
                    HubRow(
                        WrtIcons.Plug, stringResource(R.string.upnp_title), upnpSummary(upnp),
                        subtitleColor = if (upnpOn) Wrt.Amber else Wrt.TextDim,
                        onClick = onUpnp,
                    )
                    HairDivider()
                    val scheduled = rules.count { it.scheduled }
                    HubRow(
                        WrtIcons.Rules, stringResource(R.string.firewall_hub_rules),
                        if (scheduled > 0) pluralStringResource(R.plurals.firewall_hub_rules_scheduled, rules.size, rules.size, scheduled)
                        else pluralStringResource(R.plurals.firewall_hub_rules_count, rules.size, rules.size),
                    ) { onOpen(FwTab.Rules) }
                    HairDivider()
                    // Zone names, as fw4 has them.
                    val masq = zones.filter { it.masq }.joinToString(", ") { z -> z.name }
                    HubRow(
                        WrtIcons.Zones, stringResource(R.string.firewall_hub_zones),
                        if (masq.isNotEmpty()) pluralStringResource(R.plurals.firewall_hub_zones_masq, zones.size, zones.size, masq)
                        else pluralStringResource(R.plurals.firewall_hub_zones_count, zones.size, zones.size),
                    ) { onOpen(FwTab.Zones) }
                    HairDivider()
                    HubRow(
                        WrtIcons.ShieldOff, stringResource(R.string.firewall_hub_dmz),
                        if (dmz.enabled) stringResource(R.string.firewall_hub_dmz_on, dmz.targetIp) else stringResource(R.string.common_off),
                        subtitleColor = if (dmz.enabled) Wrt.Red else Wrt.TextDim,
                    ) { onOpen(FwTab.Dmz) }
                    HairDivider()
                    HubRow(
                        WrtIcons.Defaults, stringResource(R.string.firewall_hub_defaults),
                        stringResource(
                            if (defaults.synFlood) R.string.firewall_hub_defaults_syn_on else R.string.firewall_hub_defaults_syn_off,
                            defaults.input.lowercase(),
                        ),
                        last = true,
                    ) { onOpen(FwTab.Defaults) }
                }
                CommandLine("$ ubus call service list '{\"name\":\"firewall\"}'") // i18n-keep: the command
            }
        }
    }
}

@Composable
private fun EngineCard(store: FirewallStore) {
    val engine = store.engine
    val defaults = store.defaults()
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val running = engine?.running == true
            StatusDot(if (running) Wrt.Green else Wrt.Amber, 7.dp, pulse = running)
            Text(
                stringResource(
                    when {
                        engine == null -> if (store.loading) R.string.firewall_engine_reading else R.string.firewall_engine_unknown
                        running -> R.string.firewall_engine_active
                        else -> R.string.firewall_engine_stopped
                    }
                ),
                style = sans(13.5f, 650),
            )
            engine?.let { MonoTag(if (it.engine == "fw4") "fw4 · nftables" else "fw3 · iptables", size = 9f) } // i18n-keep-all: OpenWrt's names
            FlexSpacer()
            engine?.reloadedAgoSec?.let { Text(reloadAgo(it), style = mono(9.5f, 500, Wrt.TextDim)) }
        }
        Row(Modifier.padding(top = 11.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(
                stringResource(R.string.firewall_stat_syn_flood),
                stringResource(if (defaults.synFlood) R.string.firewall_stat_protected else R.string.common_off),
                if (defaults.synFlood) Wrt.Green else Wrt.Amber, Modifier.weight(1f),
            )
            StatTile(
                stringResource(R.string.firewall_stat_wan_ping),
                stringResource(if (store.wanPing()) R.string.firewall_stat_answers else R.string.firewall_stat_hidden),
                if (store.wanPing()) Wrt.Amber else Wrt.Green, Modifier.weight(1f),
            )
            val active = store.forwardRows().count { it.enabled }
            StatTile(
                stringResource(R.string.firewall_stat_forwards), pluralStringResource(R.plurals.firewall_stat_active, active, active),
                Wrt.TextPrimary, Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(label, style = mono(9f, 500, Wrt.TextDim))
        Text(value, style = mono(11.5f, 600, color), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HubRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    subtitleColor: Color = Wrt.TextDim,
    last: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = Wrt.AccentInk)
        Column(Modifier.weight(1f)) {
            Text(title, style = sans(13f, 600))
            Text(subtitle, style = sans(10.5f, 400, subtitleColor), modifier = Modifier.padding(top = 2.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.TextDim)
    }
}

// ---------------------------------------------------------------------------
// The tabbed body shared by 32 · 34 · 35 · 36 · 37
// ---------------------------------------------------------------------------

@Composable
private fun FirewallTabs(
    store: FirewallStore?,
    latencyMs: Int,
    initial: FwTab,
    onBack: () -> Unit,
    onAddForward: (ForwardDraft) -> Unit,
    onAddRule: (RuleDraft) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(initial) }
    var reviewOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.firewall_title), onBack) { LatencyTag(latencyMs) }
        if (store == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.firewall_not_connected), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FwTab.entries.forEach { entry ->
                FilterChip(stringResource(entry.label), tab == entry, size = 11f, padH = 11.dp, padV = 5.dp) { tab = entry }
            }
        }
        Box(Modifier.weight(1f)) {
            when (tab) {
                FwTab.Forwards -> ForwardsTab(
                    store,
                    onAdd = { onAddForward(store.newForwardDraft()) },
                    // An edit already staged reopens as itself, so a second edit does not stack.
                    onEdit = { onAddForward(store.forwardDraftFor(it.section) ?: store.newForwardDraft(it)) },
                )
                FwTab.Rules -> RulesTab(store) { onAddRule(store.newRuleDraft()) }
                FwTab.Zones -> ZonesTab(store)
                FwTab.Dmz -> DmzTab(store)
                FwTab.Defaults -> DefaultsTab(store)
            }
        }
        if (store.pendingCount > 0) {
            val dmzOn = store.dmzDraft?.enabled == true
            FormActionBar(
                pendingCount = store.pendingCount,
                countLabel = stringResource(if (dmzOn) R.string.firewall_pending_exposes else R.string.firewall_pending_unsaved),
                saveLabel = stringResource(R.string.common_review_apply),
                saveEnabled = true,
                onCancel = { store.revert() },
                onSave = { reviewOpen = true },
            )
        }
    }
    SheetHost(visible = reviewOpen, onDismiss = { reviewOpen = false }) {
        FirewallReviewSheet(
            store = store,
            onApply = { scope.launch { if (store!!.apply()) reviewOpen = false } },
            onRevertAll = { store?.revert(); reviewOpen = false },
        )
    }
}

// ---------------------------------------------------------------------------
// 32 · Port forwards
// ---------------------------------------------------------------------------

@Composable
private fun ForwardsTab(store: FirewallStore, onAdd: () -> Unit, onEdit: (FwForward) -> Unit) {
    val rows = store.forwardRows()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (rows.isEmpty() && store.loaded) {
            EmptyCard(stringResource(R.string.firewall_forwards_empty))
        }
        rows.forEach { f ->
            val isDraft = store.forwardDraftFor(f.section) != null
            SwipeToReveal(
                actions = listOf(
                    RevealAction(stringResource(R.string.common_action_edit), WrtIcons.Pencil, Wrt.TextSecondary) { onEdit(f) },
                    RevealAction(stringResource(R.string.common_action_delete), WrtIcons.Trash, Wrt.Red) { store.removeForward(f.section) },
                ),
                resetKey = f.section,
                base = Wrt.BgCard,
            ) { modifier ->
                ForwardCard(f, modifier, changed = isDraft || "firewall.${f.section}.enabled" in store.staged) { // i18n-keep: a uci path
                    if (!isDraft) store.toggleForward(f.section)
                }
            }
        }
        Text(
            stringResource(R.string.firewall_forwards_hint),
            style = sans(10.5f, 400, Wrt.TextDim),
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            textAlign = TextAlign.Center,
        )
        DashedAction(stringResource(R.string.firewall_forward_add), onAdd)
    }
}

@Composable
private fun ForwardCard(f: FwForward, modifier: Modifier, changed: Boolean, onToggle: () -> Unit) {
    val on = f.enabled
    val text = if (on) Wrt.TextPrimary else Wrt.TextSecondary
    val dim = if (on) Wrt.TextTertiary else Wrt.TextDim
    Column(
        modifier
            .fillMaxWidth()
            .border(1.dp, if (changed) Wrt.AccentInk.copy(alpha = 0.4f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // The name takes whatever the tag and the toggle leave, so the toggle sits at the
            // edge whatever the name's length. A weighted name that did not fill, next to a
            // weighted spacer, split the slack between them and left the toggle floating
            // mid-row on short names.
            Text(f.name.ifEmpty { f.section }, style = sans(13.5f, 650, text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            MonoTag(protoLabel(f.proto), color = dim, size = 8.5f)
            WToggle(on, onToggle)
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${f.src} :${f.srcPort}", style = mono(11f, 500, dim))
            Icon(WrtIcons.ArrowRight, null, Modifier.size(13.dp), tint = if (on) Wrt.AccentInk else Wrt.BorderInput)
            Text(
                (f.destIp.ifEmpty { stringResource(R.string.firewall_this_router) }) + " :" + f.destPort.ifEmpty { f.srcPort },
                style = mono(11f, 500, text),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 33 · Add forward — collision guard
// ---------------------------------------------------------------------------

@Composable
private fun AddForwardScreen(store: FirewallStore, initial: ForwardDraft, onBack: () -> Unit) {
    var draft by remember(initial.id) { mutableStateOf(initial) }
    var pickOpen by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    val problem = store.forwardProblem(draft)
    val portTaken = draft.srcPort.trim().toIntOrNull()?.let { it in store.listening } == true
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.firewall_title), onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (draft.replaces != null) R.string.firewall_forward_edit else R.string.firewall_forward_add), style = sans(16f, 650))
                FlexSpacer()
                Text(stringResource(R.string.firewall_presets), style = sans(11f, 600, Wrt.AccentInk))
            }
            FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FirewallStore.PRESETS.forEach { (name, port) ->
                    val on = draft.srcPort == "$port"
                    FilterChip("$name $port", on, size = 9.5f, padH = 9.dp, padV = 4.dp, mono = true) {
                        draft = draft.copy(
                            srcPort = "$port", destPort = "",
                            name = draft.name.ifEmpty { name.lowercase() },
                            proto = if (name == "WireGuard") "udp" else "tcp", // i18n-keep-all: the preset's name
                        )
                    }
                }
            }
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1.5f)) {
                    FieldLabel(stringResource(R.string.firewall_field_name))
                    FormTextField(draft.name, { draft = draft.copy(name = it) })
                }
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.firewall_field_protocol))
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FirewallStore.PROTOCOLS.forEach { (value, label) ->
                            SegmentCell(label, draft.proto == value, Modifier.weight(if (value == "tcp udp") 1.2f else 1f)) { draft = draft.copy(proto = value) } // i18n-keep: uci's protocol value
                        }
                    }
                }
            }
            Row(Modifier.padding(top = 11.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.firewall_field_ext_port))
                    FormTextField(draft.srcPort, { draft = draft.copy(srcPort = it.filter(Char::isDigit).take(5)) }) {
                        if (portTaken) Icon(WrtIcons.Warning, null, Modifier.size(14.dp), tint = Wrt.Amber)
                    }
                }
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.firewall_field_int_port))
                    FormTextField(draft.destPort, { draft = draft.copy(destPort = it.filter(Char::isDigit).take(5)) }) {
                        if (draft.destPort.isEmpty() || draft.destPort == draft.srcPort) Text(stringResource(R.string.firewall_same_as_external), style = mono(8.5f, 500, Wrt.TextDim))
                    }
                }
            }
            if (portTaken) {
                val port = draft.srcPort.toInt()
                val suggestion = store.suggestPort(port)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 7.dp)
                        .border(1.dp, Wrt.Amber.copy(alpha = 0.4f), RoundedCornerShape(9.dp))
                        .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(9.dp))
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Text(
                        store.portTaken(port).resolve(),
                        style = sans(11f, 400, Wrt.AmberText, lineHeight = 16.sp),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        stringResource(R.string.firewall_use_port, suggestion),
                        style = mono(10f, 600, Wrt.Amber),
                        modifier = Modifier.clickable {
                            // The service still lives on its own port inside; only the knock moves.
                            draft = draft.copy(srcPort = "$suggestion", destPort = draft.destPort.ifEmpty { "$port" })
                        },
                    )
                }
            }
            Column(Modifier.padding(top = 11.dp)) {
                FieldLabel(stringResource(R.string.firewall_field_int_ip))
                FormTextField(draft.destIp, { draft = draft.copy(destIp = it.filter { c -> c.isDigit() || c == '.' }) })
                Row(
                    Modifier.padding(top = 7.dp).clickable { pickOpen = true },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(WrtIcons.WiredDevice, null, Modifier.size(12.dp), tint = Wrt.AccentInk)
                    Text(stringResource(R.string.firewall_pick_device), style = sans(11.5f, 600, Wrt.AccentInk))
                    Text(stringResource(R.string.firewall_pick_from_leases), style = mono(9.5f, 500, Wrt.TextDim))
                }
            }
            if (attempted && problem != null && !portTaken) ProblemCard(problem.resolve(), top = 10.dp)
            Spacer(Modifier.height(13.dp))
            PrimaryButton(stringResource(if (draft.replaces != null) R.string.firewall_stage_change else R.string.firewall_stage_forward)) {
                attempted = true
                if (store.stageForward(draft) == null) onBack()
            }
            Spacer(Modifier.height(14.dp))
        }
    }
    SheetHost(visible = pickOpen, onDismiss = { pickOpen = false }) {
        LeasePicker(store.leases, onPick = { draft = draft.copy(destIp = it.ip, name = draft.name.ifEmpty { it.hostname.orEmpty() }); pickOpen = false }) { pickOpen = false }
    }
}

@Composable
private fun LeasePicker(leases: List<Lease>, onPick: (Lease) -> Unit, onCancel: () -> Unit) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.firewall_leases_title), style = sans(16f, 650))
            FlexSpacer()
            Text("dhcp.leases · ${leases.size}", style = mono(10.5f, 500, Wrt.TextDim)) // i18n-keep: the file's name
        }
        if (leases.isEmpty()) {
            Text(stringResource(R.string.firewall_leases_empty), style = sans(12f, 400, Wrt.TextDim), modifier = Modifier.padding(vertical = 18.dp))
        }
        // The sheet host scrolls; a second scroll here would be nested and refused.
        Column(Modifier.padding(top = 10.dp)) {
            leases.sortedBy { it.hostname ?: "~" }.forEachIndexed { i, lease ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(lease) }.padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(WrtIcons.WiredDevice, null, Modifier.size(15.dp), tint = Wrt.TextTertiary)
                    Column(Modifier.weight(1f)) {
                        Text(lease.hostname?.ifBlank { null } ?: stringResource(R.string.firewall_lease_unnamed), style = sans(13f, 600), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(lease.mac, style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp))
                    }
                    Text(lease.ip, style = mono(12f, 600, Wrt.AccentInk))
                }
                if (i != leases.lastIndex) HairDivider()
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(40.dp).clickable(onClick = onCancel), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.common_cancel), style = sans(13f, 600, Wrt.TextSecondary))
        }
    }
}

// ---------------------------------------------------------------------------
// 34 · Traffic rules — schedule
// ---------------------------------------------------------------------------

/** A filter tab: its name, and its name with the count of rules it holds (none for Custom, which shows no count). */
private enum class RuleFilter(@param:StringRes val label: Int, @param:StringRes val counted: Int?) {
    WanIn(R.string.firewall_filter_wan_in, R.string.firewall_filter_wan_in_count),
    LanOut(R.string.firewall_filter_lan_out, R.string.firewall_filter_lan_out_count),
    Custom(R.string.firewall_filter_custom, null),
}

@Composable
private fun RulesTab(store: FirewallStore, onAdd: () -> Unit) {
    var filter by remember { mutableStateOf(RuleFilter.WanIn) }
    var open by remember { mutableStateOf<String?>(null) }
    val all = store.ruleRows()
    val rows = all.filter {
        when (filter) {
            RuleFilter.WanIn -> it.src == "wan" && it.dest.isEmpty() // i18n-keep: zone names
            RuleFilter.LanOut -> it.src == "lan" || (it.src.isNotEmpty() && it.src != "wan" && it.dest == "wan") // i18n-keep-all: zone names
            RuleFilter.Custom -> !(it.src == "wan" && it.dest.isEmpty()) && !(it.src == "lan" || (it.src.isNotEmpty() && it.src != "wan" && it.dest == "wan")) // i18n-keep-all: zone names
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 6.dp)
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(10.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                .padding(3.dp),
        ) {
            RuleFilter.entries.forEach { f ->
                val n = all.count { r ->
                    when (f) {
                        RuleFilter.WanIn -> r.src == "wan" && r.dest.isEmpty() // i18n-keep: zone names
                        RuleFilter.LanOut -> r.src == "lan" || (r.src.isNotEmpty() && r.src != "wan" && r.dest == "wan") // i18n-keep-all: zone names
                        RuleFilter.Custom -> true
                    }
                }
                val blocking = f == RuleFilter.LanOut && rows.any { it.target != "ACCEPT" } && filter == f // i18n-keep: fw4's targets
                Box(
                    Modifier
                        .weight(if (filter == f) 1.3f else 1f)
                        .height(28.dp)
                        .background(if (filter == f) Wrt.BgCardDim else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable { filter = f },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        when {
                            filter == f && blocking -> stringResource(R.string.firewall_filter_lan_out_blocking)
                            f.counted != null && filter != f && n > 0 -> stringResource(f.counted, n)
                            else -> stringResource(f.label)
                        },
                        style = sans(11f, if (filter == f) 600 else 500, if (filter == f) Wrt.TextPrimary else Wrt.TextDim),
                        maxLines = 1,
                    )
                }
            }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            if (rows.isEmpty() && store.loaded) {
                EmptyCard(
                    stringResource(
                        when (filter) {
                            RuleFilter.WanIn -> R.string.firewall_rules_empty_wan_in
                            RuleFilter.LanOut -> R.string.firewall_rules_empty_lan_out
                            RuleFilter.Custom -> R.string.firewall_rules_empty_custom
                        }
                    )
                )
            }
            rows.forEach { r ->
                val isDraft = store.ruleDraftFor(r.section) != null
                SwipeToReveal(
                    actions = listOf(
                        RevealAction(stringResource(R.string.common_action_delete), WrtIcons.Trash, Wrt.Red) { store.removeRule(r.section) },
                    ),
                    resetKey = r.section,
                    base = Wrt.BgCard,
                ) { modifier ->
                    RuleCard(
                        r, modifier,
                        changed = isDraft || "firewall.${r.section}.enabled" in store.staged, // i18n-keep: a uci path
                        expanded = open == r.section,
                        onExpand = { open = if (open == r.section) null else r.section },
                        onToggle = { if (!isDraft) store.toggleRule(r.section) },
                    )
                }
            }
            DashedAction(stringResource(R.string.firewall_rule_create), onAdd)
        }
    }
}

@Composable
private fun RuleCard(r: FwRule, modifier: Modifier, changed: Boolean, expanded: Boolean, onExpand: () -> Unit, onToggle: () -> Unit) {
    val on = r.enabled
    val text = if (on) Wrt.TextPrimary else Wrt.TextSecondary
    Column(
        modifier
            .fillMaxWidth()
            .border(1.dp, if (changed || r.scheduled) Wrt.AccentInk.copy(alpha = 0.4f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .clickable(onClick = onExpand)
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(r.name.ifEmpty { r.section }, style = sans(13.5f, 650, text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TargetBadge(r.target, on)
            WToggle(on, onToggle)
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val device = stringResource(R.string.firewall_device)
            Text(
                listOfNotNull(r.src.ifEmpty { device }, r.srcIp.ifEmpty { null }).joinToString(" · "),
                style = mono(10.5f, 500, Wrt.TextTertiary), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Icon(WrtIcons.ArrowRight, null, Modifier.size(12.dp), tint = Wrt.TextDim)
            Text(
                listOfNotNull(
                    r.dest.ifEmpty { device },
                    r.destIp.ifEmpty { null },
                    listOfNotNull(r.proto.ifEmpty { null }, r.destPort.ifEmpty { null }).joinToString(" ").ifEmpty { stringResource(R.string.firewall_any_port) },
                ).joinToString(" · "),
                style = mono(10.5f, 500, Wrt.TextTertiary), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (r.scheduled) {
            Column(Modifier.padding(top = 11.dp)) {
                HairDivider()
                Row(Modifier.padding(top = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(WrtIcons.Clock, null, Modifier.size(13.dp), tint = Wrt.AccentInk)
                    SectionLabel(stringResource(R.string.firewall_schedule_label), size = 9.5f)
                    FlexSpacer()
                    Icon(if (expanded) WrtIcons.ChevronUp else WrtIcons.ChevronDown, null, Modifier.size(12.dp), tint = Wrt.TextDim)
                }
                if (expanded) {
                    Row(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FirewallStore.WEEKDAYS.forEach { d ->
                            val sel = r.weekdays.isEmpty() || d in r.weekdays
                            Box(
                                Modifier.weight(1f).height(30.dp)
                                    .background(if (sel) Wrt.Accent else Color.Transparent, RoundedCornerShape(7.dp))
                                    .border(1.dp, if (sel) Color.Transparent else Wrt.BorderInput, RoundedCornerShape(7.dp)),
                                contentAlignment = Alignment.Center,
                            ) { Text(d.take(2), style = mono(9f, 600, if (sel) Wrt.OnAccent else Wrt.TextDim)) }
                        }
                    }
                    Row(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TimeTile(stringResource(R.string.firewall_time_from), r.startTime.ifEmpty { "00:00" }, Modifier.weight(1f))
                        TimeTile(stringResource(R.string.firewall_time_to), r.stopTime.ifEmpty { "24:00" }, Modifier.weight(1f))
                    }
                    Text(
                        "→ " + scheduleOptions(r.weekdays, r.startTime, r.stopTime),
                        style = mono(9.5f, 500, Wrt.TextDim),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                } else {
                    Text(
                        listOfNotNull(
                            r.weekdays.takeIf { it.isNotEmpty() }?.joinToString(" ") { it.take(2) },
                            listOfNotNull(r.startTime.ifEmpty { null }, r.stopTime.ifEmpty { null }).joinToString("–").ifEmpty { null },
                        ).joinToString(" · "),
                        style = mono(10f, 500, Wrt.TextTertiary),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeTile(label: String, value: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Row(
        modifier
            .height(38.dp)
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(9.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = mono(9f, 500, Wrt.TextDim))
        Text(value, style = mono(12f, 600))
    }
}

@Composable
private fun TargetBadge(target: String, on: Boolean) {
    val (label, color) = when (target.uppercase()) {
        "ACCEPT" -> R.string.firewall_target_allow to Wrt.Green // i18n-keep: fw4's targets
        "REJECT" -> R.string.firewall_target_reject to Wrt.Amber // i18n-keep: fw4's targets
        else -> R.string.firewall_target_block to Wrt.Red
    }
    val tint = if (on) color else Wrt.TextDim
    Text(
        stringResource(label),
        style = mono(8.5f, 600, tint),
        modifier = Modifier
            .border(1.dp, tint.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
            .background(tint.copy(alpha = 0.08f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.5.dp),
    )
}

// ---------------------------------------------------------------------------
// Add rule
// ---------------------------------------------------------------------------

@Composable
private fun AddRuleScreen(store: FirewallStore, initial: RuleDraft, onBack: () -> Unit) {
    var draft by remember(initial.id) { mutableStateOf(initial) }
    var attempted by remember { mutableStateOf(false) }
    var scheduled by remember { mutableStateOf(initial.startTime.isNotEmpty() || initial.weekdays.isNotEmpty()) }
    val zones = store.zoneRows().map { it.name }.ifEmpty { listOf("lan", "wan") } // i18n-keep-all: zone names
    val problem = store.ruleProblem(draft)
    // The router itself, offered beside the zones: picked, it leaves the zone empty.
    val device = stringResource(R.string.firewall_device)
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.firewall_title), onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.firewall_rule_create), style = sans(16f, 650), modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1.5f)) {
                    FieldLabel(stringResource(R.string.firewall_field_name))
                    FormTextField(draft.name, { draft = draft.copy(name = it) })
                }
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.firewall_field_action))
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(
                            "ACCEPT" to R.string.firewall_action_allow, // i18n-keep: fw4's target
                            "REJECT" to R.string.firewall_action_reject, // i18n-keep: fw4's target
                            "DROP" to R.string.firewall_action_block, // i18n-keep: fw4's target
                        ).forEach { (v, l) ->
                            SegmentCell(stringResource(l), draft.target == v, Modifier.weight(1f), when (v) { "ACCEPT" -> Wrt.GreenFill; "REJECT" -> Wrt.AmberFill; else -> Wrt.RedFill }) { draft = draft.copy(target = v) } // i18n-keep-all: fw4's targets
                        }
                    }
                }
            }
            Row(Modifier.padding(top = 11.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.firewall_field_from_zone))
                    FormSelect(draft.src.ifEmpty { device }, zones + device) { draft = draft.copy(src = if (it == device) "" else it) }
                }
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.firewall_field_to_zone))
                    FormSelect(draft.dest.ifEmpty { device }, zones + device) { draft = draft.copy(dest = if (it == device) "" else it) }
                }
            }
            Text(
                stringResource(R.string.firewall_device_note, device),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
            Row(Modifier.padding(top = 11.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.firewall_field_src_ip))
                    FormTextField(draft.srcIp, { draft = draft.copy(srcIp = it.filter { c -> c.isDigit() || c in "./" }) })
                }
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.firewall_field_dest_ip))
                    FormTextField(draft.destIp, { draft = draft.copy(destIp = it.filter { c -> c.isDigit() || c in "./" }) })
                }
            }
            Row(Modifier.padding(top = 11.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.firewall_field_protocol))
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        (FirewallStore.PROTOCOLS + ("" to stringResource(R.string.firewall_proto_any))).forEach { (value, label) ->
                            SegmentCell(label, draft.proto == value, Modifier.weight(1f)) { draft = draft.copy(proto = value) }
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.firewall_field_dest_port))
                    FormTextField(draft.destPort, { draft = draft.copy(destPort = it.filter { c -> c.isDigit() || c in "- ," }) }) {
                        if (draft.destPort.isEmpty()) Text(stringResource(R.string.firewall_proto_any), style = mono(8.5f, 500, Wrt.TextDim))
                    }
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .border(1.dp, if (scheduled) Wrt.AccentInk.copy(alpha = 0.4f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(WrtIcons.Clock, null, Modifier.size(13.dp), tint = Wrt.AccentInk)
                    SectionLabel(stringResource(R.string.firewall_schedule_label), size = 9.5f)
                    FlexSpacer()
                    WToggle(scheduled) {
                        scheduled = !scheduled
                        if (!scheduled) draft = draft.copy(weekdays = emptyList(), startTime = "", stopTime = "")
                        else if (draft.startTime.isEmpty()) draft = draft.copy(startTime = "21:00", stopTime = "07:00")
                    }
                }
                if (scheduled) {
                    Row(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FirewallStore.WEEKDAYS.forEach { d ->
                            val sel = d in draft.weekdays
                            Box(
                                Modifier.weight(1f).height(30.dp)
                                    .background(if (sel) Wrt.Accent else Color.Transparent, RoundedCornerShape(7.dp))
                                    .border(1.dp, if (sel) Color.Transparent else Wrt.BorderInput, RoundedCornerShape(7.dp))
                                    .clickable {
                                        draft = draft.copy(weekdays = if (sel) draft.weekdays - d else FirewallStore.WEEKDAYS.filter { it in draft.weekdays || it == d })
                                    },
                                contentAlignment = Alignment.Center,
                            ) { Text(d.take(2), style = mono(9f, 600, if (sel) Wrt.OnAccent else Wrt.TextDim)) }
                        }
                    }
                    Text(
                        if (draft.weekdays.isEmpty()) stringResource(R.string.firewall_rule_every_day) else "",
                        style = mono(9.5f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 6.dp),
                    )
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f)) {
                            FieldLabel(stringResource(R.string.firewall_time_from))
                            FormTextField(draft.startTime, { draft = draft.copy(startTime = it.filter { c -> c.isDigit() || c == ':' }.take(5)) })
                        }
                        Column(Modifier.weight(1f)) {
                            FieldLabel(stringResource(R.string.firewall_time_to))
                            FormTextField(draft.stopTime, { draft = draft.copy(stopTime = it.filter { c -> c.isDigit() || c == ':' }.take(5)) })
                        }
                    }
                    val options = scheduleOptions(draft.weekdays, draft.startTime, draft.stopTime)
                    Text(
                        if (options.isEmpty()) stringResource(R.string.firewall_rule_options_none)
                        else stringResource(R.string.firewall_rule_options, options),
                        style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 15.sp),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            if (attempted && problem != null) ProblemCard(problem.resolve(), top = 10.dp)
            Spacer(Modifier.height(13.dp))
            PrimaryButton(stringResource(R.string.firewall_stage_rule)) {
                attempted = true
                if (store.stageRule(draft) == null) onBack()
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

// ---------------------------------------------------------------------------
// 35 · Zones · NAT · traffic matrix
// ---------------------------------------------------------------------------

@Composable
private fun ZonesTab(store: FirewallStore) {
    val zones = store.zoneRows()
    var open by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (zones.isEmpty() && store.loaded) EmptyCard(stringResource(R.string.firewall_zones_empty))
        zones.forEach { z ->
            ZoneCard(store, z, expanded = open == z.section || z.name == "lan" || z.name == "wan") { // i18n-keep-all: zone names
                open = if (open == z.section) null else z.section
            }
        }
        if (zones.size >= 2) ForwardingMatrix(store, zones)
    }
}

@Composable
private fun ZoneCard(store: FirewallStore, z: FwZone, expanded: Boolean, onExpand: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .clickable(onClick = onExpand)
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).background(zoneColor(z.name), RoundedCornerShape(2.dp)))
            Text(z.name.ifEmpty { z.section }, style = sans(13.5f, 650))
            Text(
                z.networks.joinToString(" · ").ifEmpty { if (expanded) stringResource(R.string.firewall_zone_no_networks) else summaryOf(z) },
                style = mono(9.5f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(if (expanded) WrtIcons.ChevronDown else WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.TextDim)
        }
        if (expanded) {
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("input" to z.input, "output" to z.output, "forward" to z.forward).forEach { (dir, policy) -> // i18n-keep-all: uci options, shown as fw4's chains
                    PolicyTile(dir.uppercase(), policy, Modifier.weight(1f), changed = "firewall.${z.section}.$dir" in store.staged) { // i18n-keep: a uci path
                        store.setZonePolicy(z.section, dir, nextPolicy(policy))
                    }
                }
            }
            if (z.name == "wan" || z.masq || z.mtuFix) { // i18n-keep: zone names
                Column(Modifier.padding(top = 10.dp)) {
                    HairDivider()
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            WToggle(z.masq) { store.setZoneFlag(z.section, "masq", !z.masq) } // i18n-keep: the uci option
                            Text(stringResource(R.string.firewall_zone_masq), style = sans(11f, 600, Wrt.TextSecondary))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            WToggle(z.mtuFix) { store.setZoneFlag(z.section, "mtu_fix", !z.mtuFix) } // i18n-keep: the uci option
                            Text(stringResource(R.string.firewall_zone_mss), style = sans(11f, 600, Wrt.TextSecondary))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PolicyTile(label: String, policy: String, modifier: Modifier = Modifier, changed: Boolean = false, recommended: Boolean = false, onClick: () -> Unit) {
    Column(
        modifier
            .border(1.dp, if (changed) Wrt.AccentInk.copy(alpha = 0.5f) else if (recommended) Wrt.AccentInk.copy(alpha = 0.35f) else Wrt.BorderHair, RoundedCornerShape(8.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, style = mono(8.5f, 500, Wrt.TextDim))
            if (recommended) {
                Text(
                    stringResource(R.string.firewall_policy_recommended), style = mono(6.5f, 600, Wrt.AccentInk),
                    modifier = Modifier.border(1.dp, Wrt.AccentInk.copy(alpha = 0.4f), RoundedCornerShape(3.dp)).padding(horizontal = 3.dp, vertical = 1.dp),
                )
            }
        }
        Text(policy, style = mono(10.5f, 600, policyColor(policy)))
    }
}

@Composable
private fun ForwardingMatrix(store: FirewallStore, zones: List<FwZone>) {
    val names = zones.map { it.name }.filter { it.isNotEmpty() }
    // Destinations across, sources down — "from ↓ to →", with wan first as the design has it.
    val cols = names.sortedBy { if (it == "wan") 0 else if (it == "lan") 1 else 2 }.take(4) // i18n-keep-all: zone names
    val rows = names.sortedBy { if (it == "lan") 0 else if (it == "wan") 3 else 1 } // i18n-keep-all: zone names
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.firewall_matrix_title), size = 9.5f)
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(stringResource(R.string.firewall_matrix_axes), style = mono(9f, 500, Wrt.TextDim), modifier = Modifier.weight(1.2f).padding(vertical = 6.dp, horizontal = 4.dp))
            cols.forEach { c ->
                Text(c, style = mono(9f, 600, Wrt.TextTertiary), modifier = Modifier.weight(1f).padding(vertical = 6.dp), textAlign = TextAlign.Center)
            }
        }
        rows.forEach { src ->
            Row(Modifier.padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(src, style = mono(10f, 600), modifier = Modifier.weight(1.2f).padding(horizontal = 4.dp))
                cols.forEach { dest ->
                    if (src == dest) {
                        Box(Modifier.weight(1f).height(32.dp).background(Wrt.BgDeep, RoundedCornerShape(7.dp)).border(1.dp, Wrt.BorderHair, RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
                            Text("—", style = mono(9.5f, 500, Wrt.BorderInput))
                        }
                    } else {
                        val allowed = store.forwardingAllowed(src, dest)
                        val tint = if (allowed) Wrt.Green else Wrt.Red
                        Box(
                            Modifier.weight(1f).height(32.dp)
                                .background(tint.copy(alpha = if (allowed) 0.1f else 0.08f), RoundedCornerShape(7.dp))
                                .border(1.dp, tint.copy(alpha = 0.4f), RoundedCornerShape(7.dp))
                                .clickable { store.toggleForwarding(src, dest) },
                            contentAlignment = Alignment.Center,
                        ) { Text(stringResource(if (allowed) R.string.firewall_matrix_allow else R.string.firewall_matrix_block), style = mono(9.5f, 600, tint)) }
                    }
                }
            }
        }
        Text(stringResource(R.string.firewall_matrix_hint), style = mono(9.5f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 9.dp))
    }
}

// ---------------------------------------------------------------------------
// 36 · DMZ
// ---------------------------------------------------------------------------

@Composable
private fun DmzTab(store: FirewallStore) {
    val dmz = store.dmz()
    var pickOpen by remember { mutableStateOf(false) }
    var exceptText by remember(dmz.except) { mutableStateOf(dmz.except.joinToString(", ")) }
    val zones = store.zoneRows().map { it.name }.filter { it.isNotEmpty() }.ifEmpty { listOf("wan") } // i18n-keep: the zone's name
    fun update(block: DmzDraft.() -> DmzDraft) = store.setDmz(dmz.block())
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.Red.copy(alpha = 0.4f), RoundedCornerShape(13.dp))
                .background(Wrt.Red.copy(alpha = 0.04f), RoundedCornerShape(13.dp))
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.firewall_dmz_enable), style = sans(14f, 650, Wrt.Red))
                Text(stringResource(R.string.firewall_dmz_enable_sub), style = sans(10.5f, 400, Wrt.DangerSub), modifier = Modifier.padding(top = 2.dp))
            }
            WToggle(dmz.enabled) { update { copy(enabled = !enabled) } }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.Red.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
                .background(Wrt.Red.copy(alpha = 0.06f), RoundedCornerShape(11.dp))
                .padding(horizontal = 13.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(16.dp), tint = Wrt.Red)
            Text(
                stringResource(R.string.firewall_dmz_warning),
                style = sans(11.5f, 400, Wrt.DangerLoss, lineHeight = 18.sp),
            )
        }
        Column {
            FieldLabel(stringResource(R.string.firewall_dmz_target))
            FormTextField(dmz.targetIp, { v -> update { copy(targetIp = v.filter { c -> c.isDigit() || c == '.' }) } })
            Row(
                Modifier.padding(top = 7.dp).clickable { pickOpen = true },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(WrtIcons.WiredDevice, null, Modifier.size(12.dp), tint = Wrt.AccentInk)
                Text(stringResource(R.string.firewall_dmz_pick), style = sans(11.5f, 600, Wrt.AccentInk))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                FieldLabel(stringResource(R.string.firewall_dmz_source))
                FormSelect(dmz.src, zones) { v -> update { copy(src = v) } }
            }
            Column(Modifier.weight(1f)) {
                FieldLabel(stringResource(R.string.firewall_dmz_except))
                FormTextField(exceptText, { v ->
                    exceptText = v.filter { c -> c.isDigit() || c in ", " }
                    val ports = exceptText.split(',', ' ').mapNotNull { it.trim().toIntOrNull() }
                    update { copy(except = ports) }
                })
            }
        }
        Text(
            stringResource(R.string.firewall_dmz_ssh_note, FirewallStore.SSH_PORT),
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(12.dp))
                .background(Wrt.BgCode, RoundedCornerShape(12.dp))
                .padding(horizontal = 13.dp, vertical = 11.dp),
        ) {
            Text(stringResource(R.string.firewall_dmz_stages_as), style = mono(10.5f, 500, Wrt.TextDim, lineHeight = 18.sp))
            if (dmz.enabled) {
                val ranges = FirewallStore.dmzRanges(dmz.except)
                Text("+ config redirect 'wrtpulse_dmz_1'${if (ranges.size > 1) " … _${ranges.size}" else ""}", style = mono(10.5f, 500, Wrt.Green, lineHeight = 18.sp)) // i18n-keep: uci
                Text("+   option src '${dmz.src}' · option dest_ip '${dmz.targetIp.ifEmpty { "?" }}'", style = mono(10.5f, 500, Wrt.Green, lineHeight = 18.sp)) // i18n-keep: uci
                Text(
                    "+   src_dport " + ranges.joinToString(" · ") { (a, b) -> if (a == b) "$a" else "$a-$b" }, // i18n-keep: uci
                    style = mono(10.5f, 500, Wrt.Green, lineHeight = 18.sp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(stringResource(R.string.firewall_dmz_stage_remove), style = mono(10.5f, 500, if (store.config.forwards.any { it.isDmz }) Wrt.Red else Wrt.TextDim, lineHeight = 18.sp))
            }
        }
    }
    SheetHost(visible = pickOpen, onDismiss = { pickOpen = false }) {
        LeasePicker(store.leases, onPick = { update { copy(targetIp = it.ip) }; pickOpen = false }) { pickOpen = false }
    }
}

// ---------------------------------------------------------------------------
// 37 · Defaults & DoS defense
// ---------------------------------------------------------------------------

@Composable
private fun DefaultsTab(store: FirewallStore) {
    val d = store.defaults()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                .padding(horizontal = 14.dp, vertical = 2.dp),
        ) {
            ToggleRow(stringResource(R.string.firewall_default_ping), stringResource(R.string.firewall_default_ping_sub), store.wanPing()) { store.setWanPing(!store.wanPing()) }
            HairDivider()
            ToggleRow(stringResource(R.string.firewall_default_syn), stringResource(R.string.firewall_default_syn_sub), d.synFlood) { store.setDefaultFlag("syn_flood", !d.synFlood) } // i18n-keep: the uci option
            HairDivider()
            ToggleRow(stringResource(R.string.firewall_default_invalid), stringResource(R.string.firewall_default_invalid_sub), d.dropInvalid) { store.setDefaultFlag("drop_invalid", !d.dropInvalid) } // i18n-keep: the uci option
            // Established flows skip the firewall walk; on a single small core this is the
            // difference between the CPU and the line being the ceiling. Shown only when the
            // kernel has the flow-table module, and the hardware variant only on silicon that
            // has an offload engine — a toggle the router would ignore is worse than none.
            if (store.engine?.flowOffload == true) {
                HairDivider()
                ToggleRow(stringResource(R.string.firewall_default_offload), stringResource(R.string.firewall_default_offload_sub), d.flowOffloading) { store.setDefaultFlag("flow_offloading", !d.flowOffloading) } // i18n-keep: the uci option
            }
            if (store.engine?.hwOffload == true) {
                HairDivider()
                ToggleRow(stringResource(R.string.firewall_default_hw_offload), stringResource(R.string.firewall_default_hw_offload_sub), d.flowOffloadingHw) { store.setDefaultFlag("flow_offloading_hw", !d.flowOffloadingHw) } // i18n-keep: the uci option
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                .padding(horizontal = 13.dp, vertical = 12.dp),
        ) {
            SectionLabel(stringResource(R.string.firewall_default_policies), size = 9.5f)
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PolicyTile("INPUT", d.input, Modifier.weight(1f), changed = "firewall.${d.section}.input" in store.staged, recommended = true) { store.setDefault("input", nextPolicy(d.input)) } // i18n-keep-all: fw4's chain
                PolicyTile("OUTPUT", d.output, Modifier.weight(1f), changed = "firewall.${d.section}.output" in store.staged) { store.setDefault("output", nextPolicy(d.output)) } // i18n-keep-all: fw4's chain
                PolicyTile("FORWARD", d.forward, Modifier.weight(1f), changed = "firewall.${d.section}.forward" in store.staged, recommended = true) { store.setDefault("forward", nextPolicy(d.forward)) } // i18n-keep-all: fw4's chain
            }
            Text(stringResource(R.string.firewall_default_recommended), style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 8.dp))
        }
        Row(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
                .background(Wrt.Accent.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(WrtIcons.Shield, null, Modifier.size(16.dp), tint = Wrt.AccentInk)
            Text(
                stringResource(R.string.firewall_default_failsafe, FirewallStore.ROLLBACK_SECONDS),
                style = sans(11.5f, 400, Wrt.AccentBody, lineHeight = 17.sp),
            )
        }
        CommandLine(
            store.ops().firstOrNull()?.let { "$ uci $it" } // i18n-keep: the command
                ?: "$ uci set firewall.${d.section}.syn_flood='${if (d.synFlood) 1 else 0}'", // i18n-keep: the command
        )
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, on: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = sans(13f, 600))
            Text(subtitle, style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp))
        }
        WToggle(on, onToggle)
    }
}

// ---------------------------------------------------------------------------
// Review
// ---------------------------------------------------------------------------

/**
 * The firewall batch for review. Also opened from a client's Schedule, since a schedule is
 * staged here like every other firewall change; [note] says what else the batch carries then.
 */
@Composable
internal fun FirewallReviewSheet(store: FirewallStore?, onApply: () -> Unit, onRevertAll: () -> Unit, note: String? = null) {
    if (store == null) return
    val problems = store.problems()
    val exposes = store.dmzDraft?.enabled == true
    var typed by remember { mutableStateOf("") }
    // The word typed to confirm a DMZ, in the language shown: compared, and shown in two labels.
    // In capitals, as the field upper-cases what is typed, whatever case a translation uses.
    val word = stringResource(R.string.firewall_expose_word).uppercase()
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.common_review_changes), style = sans(16f, 650))
            FlexSpacer()
            val ops = store.ops().size
            Text(pluralStringResource(R.plurals.common_review_ops, ops, ops), style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            stringResource(R.string.firewall_review_lead, com.vivekkaushik.wrtpulse.ops.Commands.FIREWALL_RELOAD, FirewallStore.ROLLBACK_SECONDS),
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
            // No scroll of its own: the sheet host scrolls the whole sheet, and a scrollable
            // inside a scrollable is measured with no height limit, which Compose refuses.
            Text("# firewall", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp)) // i18n-keep: command text
            store.diffLines().forEach { (line, added) ->
                // The sign keeps to its path: a long section name otherwise left a bare `+` on a line.
                Text(line.replaceFirst(' ', '\u00A0'), style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
            }
            val schedules = store.checksSchedules
            if (schedules) {
                // Bedtime rules get fw4's own dry run before the commit, as a pause does.
                Text(
                    // The journal lists the same line (FirewallStore.apply): the command and its comment.
                    "${com.vivekkaushik.wrtpulse.ops.Commands.FW4_CHECK}   # dry run; nothing is committed if it fails", // i18n-keep: command text
                    style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp),
                )
            }
            Text("uci commit firewall && ${com.vivekkaushik.wrtpulse.ops.Commands.FIREWALL_RELOAD}", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp)) // i18n-keep: command text
            if (schedules) {
                Text(
                    "nft list table inet fw4 | grep -F '${com.vivekkaushik.wrtpulse.ops.Schedules.NAME_PREFIX}'   " + // i18n-keep: the command
                        stringResource(R.string.firewall_review_readback_comment),
                    style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp),
                )
                store.scheduleDrafts.keys.sorted().filter { store.schedulePending(it) > 0 }.forEach { mac ->
                    Text(
                        stringResource(R.string.firewall_review_drop_comment, mac),
                        style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp),
                    )
                    Text(
                        com.vivekkaushik.wrtpulse.ops.Commands.dropConnections(mac),
                        style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp),
                    )
                }
            }
        }
        note?.let {
            Spacer(Modifier.height(10.dp))
            NoticeLine(it, Wrt.Amber)
        }
        store.warnings().forEach { note ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .border(1.dp, Wrt.Amber.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
                    .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(11.dp))
                    .padding(horizontal = 13.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(16.dp), tint = Wrt.Amber)
                Text(note.resolve(), style = sans(12f, 400, Wrt.AmberText, lineHeight = 18.sp))
            }
        }
        problems.forEach { ProblemCard(it.resolve(), top = 10.dp) }
        if (exposes) {
            Column(Modifier.padding(top = 12.dp)) {
                FieldLabel(stringResource(R.string.firewall_expose_label, word))
                FormTextField(typed, { typed = it.uppercase().take(word.length) })
            }
        }
        store.error?.let { Text(it.resolve(), style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp)) }
        Spacer(Modifier.height(14.dp))
        val label = if (store.applying) stringResource(R.string.common_applying)
        else pluralStringResource(R.plurals.common_apply_changes, store.pendingCount, store.pendingCount)
        val ready = problems.isEmpty() && !store.applying && (!exposes || typed == word)
        if (ready) {
            PrimaryButton(label, color = if (exposes) Wrt.RedFill else Wrt.Accent, textColor = if (exposes) Wrt.OnRed else Wrt.OnAccent, onClick = onApply)
        } else {
            Box(
                Modifier.fillMaxWidth().height(46.dp)
                    .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) { Text(if (exposes && typed != word) stringResource(R.string.firewall_expose_hint, word) else label, style = sans(13.5f, 650, Wrt.TextDim)) }
        }
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(onClick = onRevertAll), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.common_discard_all), style = sans(13f, 600, Wrt.TextSecondary))
        }
    }
}

// ---------------------------------------------------------------------------
// Small parts
// ---------------------------------------------------------------------------

@Composable
private fun LatencyTag(latencyMs: Int) {
    Text(
        stringResource(R.string.common_latency_ms, latencyMs),
        style = mono(10.5f, 500, Wrt.TextTertiary),
        modifier = Modifier.border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun HairDivider() = Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))

@Composable
private fun CommandLine(text: String) {
    Row(Modifier.padding(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text, style = mono(10f, 500, Wrt.TextDim), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    }
}

@Composable
private fun NoticeLine(text: String, color: Color) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
            .background(color.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
            .padding(horizontal = 13.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(if (color == Wrt.Amber) WrtIcons.Warning else WrtIcons.Check, null, Modifier.padding(top = 1.dp).size(15.dp), tint = color)
        Text(text, style = sans(11.5f, 400, if (color == Wrt.Amber) Wrt.AmberText else Wrt.AccentBody, lineHeight = 17.sp))
    }
}

@Composable
private fun EmptyCard(text: String) {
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
private fun DashedAction(text: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(WrtIcons.Plus, null, Modifier.size(14.dp), tint = Wrt.TextTertiary)
        Spacer(Modifier.width(8.dp))
        Text(text, style = sans(12f, 600, Wrt.TextTertiary))
    }
}

@Composable
private fun SegmentCell(label: String, selected: Boolean, modifier: Modifier = Modifier, color: Color = Wrt.Accent, onClick: () -> Unit) {
    Box(
        modifier
            .height(42.dp)
            .background(if (selected) color else Color.Transparent, RoundedCornerShape(9.dp))
            .border(1.dp, if (selected) Color.Transparent else Wrt.BorderInput, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = mono(9.5f, if (selected) 600 else 500, if (selected) (if (color == Wrt.Accent || color == Wrt.GreenFill) Wrt.OnAccent else Wrt.OnRed) else Wrt.TextDim))
    }
}

@Composable
private fun protoLabel(proto: String): String = when (proto.trim().lowercase()) {
    "tcp" -> "TCP" // i18n-keep-all: the protocol
    "udp" -> "UDP" // i18n-keep-all: the protocol
    "tcp udp", "udp tcp", "tcpudp" -> "TCP+UDP" // i18n-keep-all: the protocols
    "" -> stringResource(R.string.firewall_proto_any_tag)
    else -> proto.uppercase()
}

private fun policyColor(policy: String): Color = when (policy.uppercase()) {
    "ACCEPT" -> Wrt.Green; "REJECT" -> Wrt.Red; "DROP" -> Wrt.Red; else -> Wrt.TextSecondary // i18n-keep-all: fw4's targets
}

private fun nextPolicy(policy: String): String {
    val i = FirewallStore.POLICIES.indexOf(policy.uppercase())
    return FirewallStore.POLICIES[(i + 1) % FirewallStore.POLICIES.size]
}

private fun zoneColor(name: String): Color = when (name) {
    "lan" -> Wrt.AccentInk; "wan" -> Wrt.Red; "guest" -> Wrt.Amber; else -> Wrt.Blue // i18n-keep-all: zone names
}

@Composable
private fun summaryOf(z: FwZone) = stringResource(R.string.firewall_zone_summary, z.input.lowercase(), z.forward.lowercase())

/** The UPnP row's line: "IGD + NAT-PMP on · 3 open", "off", or that miniupnpd isn't there. */
@Composable
private fun upnpSummary(upnp: UpnpStore?): String {
    if (upnp == null) return stringResource(R.string.network_hub_not_connected)
    val state = upnp.state
    if (!upnp.loaded || state == null) return upnp.error?.resolve() ?: stringResource(R.string.network_hub_reading)
    return Upnp.hubSummary(state).resolve()
}

/** "reload 3 min ago": when fw4 last loaded its rules. */
@Composable
private fun reloadAgo(sec: Long): String {
    val (id, n) = when {
        sec < 60 -> R.plurals.firewall_reload_s to sec
        sec < 3600 -> R.plurals.firewall_reload_min to sec / 60
        sec < 86_400 -> R.plurals.firewall_reload_h to sec / 3600
        else -> R.plurals.firewall_reload_d to sec / 86_400
    }
    return pluralStringResource(id, n.toInt(), n.toInt())
}

/** A rule's schedule as uci writes it: `option weekdays 'Mon Tue' · start_time '21:00' · …`; empty when it has none. */
private fun scheduleOptions(weekdays: List<String>, start: String, stop: String): String =
    listOfNotNull(
        weekdays.takeIf { it.isNotEmpty() }?.let { "option weekdays '${it.joinToString(" ")}'" }, // i18n-keep: uci
        start.takeIf { it.isNotEmpty() }?.let { "start_time '$it'" }, // i18n-keep: uci
        stop.takeIf { it.isNotEmpty() }?.let { "stop_time '$it'" }, // i18n-keep: uci
    ).joinToString(" · ")
