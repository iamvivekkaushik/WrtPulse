package com.vivekkaushik.wrtpulse.ui.screens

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.AddressPlacement
import com.vivekkaushik.wrtpulse.data.LanClient
import com.vivekkaushik.wrtpulse.data.LanStore
import com.vivekkaushik.wrtpulse.data.PortState
import com.vivekkaushik.wrtpulse.data.ResvRow
import com.vivekkaushik.wrtpulse.data.SwVlanRow
import com.vivekkaushik.wrtpulse.data.VlanRow
import com.vivekkaushik.wrtpulse.ops.IpMath
import com.vivekkaushik.wrtpulse.ops.NetDev
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.SwitchDev
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.RevealAction
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.SwipeToReveal
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

private enum class LanTab(@param:StringRes val label: Int) {
    Subnet(R.string.lan_tab_subnet), Dhcp(R.string.lan_tab_dhcp), Leases(R.string.lan_tab_leases), Vlans(R.string.lan_tab_vlans)
}

/**
 * LAN & local network — design screens 21-25 behind one set of tabs.
 *
 * Everything here is staged in [LanStore] and applied in one pass, including the one change
 * that ends the session it is issued from: moving the router's own address. That case gets
 * its own end state rather than a spinner that will never resolve.
 */
@Composable
fun LanScreen(
    store: LanStore?,
    latencyMs: Int,
    onBack: (() -> Unit)?,
    /** The router now answers somewhere else — the saved entry has to follow it. */
    onMoved: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(LanTab.Subnet) }
    var reviewOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ResvRow?>(null) }
    var adding by remember { mutableStateOf(false) }
    var prefill by remember { mutableStateOf<LanClient?>(null) }
    var creatingVlan by remember { mutableStateOf(false) }
    var uciPath by remember { mutableStateOf<String?>(null) }
    var uciText by remember { mutableStateOf<UiText?>(null) }

    com.vivekkaushik.wrtpulse.ui.LiveRefresh(store, LAN_REFRESH_MS)
    LaunchedEffect(uciPath) {
        val path = uciPath
        uciText = null
        if (path != null && store != null) uciText = store.showUci(path)
    }

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.lan_title), onBack) {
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
                Text(stringResource(R.string.lan_no_router), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }
        val moved = store.movedTo
        if (moved != null) {
            MovedPanel(moved, store.followedNodes.toList()) { onMoved(moved) }
            return@Column
        }

        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LanTab.entries.forEach { entry ->
                FilterChip(stringResource(entry.label), tab == entry, size = 11.5f, padH = 12.dp, padV = 5.dp) {
                    tab = entry
                }
            }
        }

        PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying && !store.refreshPaused) store.load() }) {
            when (tab) {
                LanTab.Subnet -> SubnetTab(store) { uciPath = it }
                LanTab.Dhcp -> DhcpTab(store)
                LanTab.Leases -> LeasesTab(
                    store = store,
                    onReserve = { client -> prefill = client; adding = true },
                    onEdit = { row -> editing = row },
                    onAdd = { prefill = null; adding = true },
                )
                LanTab.Vlans -> VlansTab(store) { creatingVlan = true }
            }
        }

        if (store.pendingCount > 0) {
            FormActionBar(
                pendingCount = store.pendingCount,
                countLabel = pluralStringResource(R.plurals.lan_unsaved, store.pendingCount, store.pendingCount),
                saveLabel = stringResource(R.string.common_review_apply),
                saveEnabled = true,
                onCancel = { store.revert() },
                onSave = { reviewOpen = true },
            )
        }
    }

    SheetHost(visible = reviewOpen, onDismiss = { reviewOpen = false }) {
        LanReviewSheet(
            store = store,
            onApply = { leaveBehind ->
                scope.launch {
                    if (store!!.apply(leaveBehind)) reviewOpen = false
                }
            },
            onRevertAll = { store?.revert(); reviewOpen = false },
        )
    }
    SheetHost(visible = adding || editing != null, onDismiss = { adding = false; editing = null }) {
        if (store != null) {
            ReservationSheet(
                store = store,
                row = editing,
                prefill = prefill,
                onCancel = { adding = false; editing = null },
                onSave = { name, mac, ip ->
                    val row = editing
                    when {
                        row?.section != null -> store.editReservation(row.section, name, mac, ip)
                        row?.draftId != null -> store.updateDraft(row.draftId, name, mac, ip)
                        else -> store.addReservation(name, mac, ip)
                    }
                    adding = false
                    editing = null
                },
            )
        }
    }
    SheetHost(visible = creatingVlan, onDismiss = { creatingVlan = false }) {
        if (store != null) {
            CreateVlanSheet(
                store = store,
                onCancel = { creatingVlan = false },
                onCreate = { id, device ->
                    // A swconfig board gets a switch_vlan; a DSA board gets a bridge-vlan.
                    if (store.switchDev != null || store.swVlans.isNotEmpty()) store.addSwVlan(id, device)
                    else store.addVlan(id)
                    creatingVlan = false
                },
            )
        }
    }
    SheetHost(visible = uciPath != null, onDismiss = { uciPath = null }) {
        UciSheetContent(uciPath.orEmpty(), uciText?.resolve()) { uciPath = null }
    }
}

// ---------------------------------------------------------------------------
// Screen 21 — subnet & gateway
// ---------------------------------------------------------------------------

@Composable
private fun SubnetTab(store: LanStore, onShowUci: (String) -> Unit) {
    val net = store.net
    val live = store.live
    val prefix = store.prefix
    val parsed = IpMath.parse(store.routerIp)
    val broadcast = parsed?.let { IpMath.format(IpMath.broadcastOf(it, prefix)) }
    val device = (net?.device ?: live?.device).orEmpty()
    val mac = store.devs.firstOrNull { it.name == device }?.mac?.uppercase().orEmpty()
    var addingDns by remember { mutableStateOf(false) }
    var customMask by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        if (!store.loaded) {
            Text(
                store.error?.resolve() ?: stringResource(R.string.lan_reading_config),
                style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
            )
        }
        FactsCard(
            listOf(
                stringResource(R.string.lan_fact_ipv4) to live?.address.orEmpty().ifBlank { net?.ipaddr.orEmpty() },
                stringResource(R.string.lan_fact_netmask) to net?.netmask.orEmpty().ifBlank { IpMath.netmaskOf(prefix) },
                stringResource(R.string.lan_fact_broadcast) to broadcast.orEmpty(),
                stringResource(R.string.lan_fact_gateway_mac) to mac,
            )
        )
        // The design labels this field GATEWAY IP. It is the router's own LAN address —
        // `network.lan.ipaddr` — and `network.lan.gateway` is a different option entirely,
        // so the label says which one is being written.
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FieldLabel(stringResource(R.string.lan_label_router_ip))
                if (store.movesAddress) StatusDot(Wrt.AccentInk, 5.dp)
            }
            FormTextField(store.routerIp, { store.stageRouterIp(it) }) {
                if (parsed != null) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                else Icon(WrtIcons.Warning, null, Modifier.size(15.dp), tint = Wrt.Red)
            }
            Text(
                stringResource(if (parsed != null) R.string.lan_ip_valid else R.string.lan_ip_invalid),
                style = sans(10.5f, 400, if (parsed != null) Wrt.TextDim else Wrt.Red),
                modifier = Modifier.padding(top = 5.dp),
            )
        }
        Column {
            FieldLabel(stringResource(R.string.lan_label_mask))
            Row(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                MaskChip("/24 · 255.255.255.0", prefix == 24 && !customMask) {
                    customMask = false; store.stageNetmask(IpMath.netmaskOf(24))
                }
                MaskChip("/16", prefix == 16 && !customMask) {
                    customMask = false; store.stageNetmask(IpMath.netmaskOf(16))
                }
                MaskChip(stringResource(R.string.lan_mask_custom), customMask || (prefix != 24 && prefix != 16)) { customMask = true }
            }
            if (customMask || (prefix != 24 && prefix != 16)) {
                FormTextField(store.netmask, { store.stageNetmask(it) })
                Text(
                    IpMath.prefixOf(store.netmask)?.let {
                        val hosts = IpMath.usableHosts(it)
                        pluralStringResource(R.plurals.lan_mask_hosts, hosts.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), it, hosts.toString())
                    } ?: stringResource(R.string.lan_mask_invalid),
                    style = sans(10.5f, 400, if (IpMath.prefixOf(store.netmask) != null) Wrt.TextDim else Wrt.Red),
                    modifier = Modifier.padding(top = 5.dp),
                )
            }
        }
        Column {
            FieldLabel(stringResource(R.string.lan_label_dns))
            Row(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                store.dns.forEach { entry ->
                    RemovableChip(entry) { store.stageDns(store.dns - entry) }
                }
                DashedChip(stringResource(R.string.lan_add_dns)) { addingDns = true }
            }
            Text(
                stringResource(R.string.lan_dns_hint),
                style = sans(10.5f, 400, Wrt.TextDim),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (store.movesAddress) {
            NoteCard(stringResource(R.string.lan_moves_note, store.routerIp))
        }
        store.problems().forEach { ProblemCard(it.resolve()) }
        Row(
            Modifier.padding(top = 2.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "$ uci set network.${store.section}.ipaddr='${store.routerIp}'", // i18n-keep: the command shown
                style = mono(10f, 500, Wrt.TextDim),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                stringResource(R.string.common_view_command),
                style = mono(10f, 600, Wrt.AccentInk),
                modifier = Modifier.clickable { onShowUci("network.${store.section}") }, // i18n-keep: uci path
            )
        }
    }

    if (addingDns) {
        TextEntryDialog(
            title = stringResource(R.string.lan_add_dns_title),
            hint = "9.9.9.9",
            validate = { IpMath.valid(it) },
            error = stringResource(R.string.lan_add_dns_error),
            onDismiss = { addingDns = false },
            onDone = { store.stageDns(store.dns + it.trim()); addingDns = false },
        )
    }
}

// ---------------------------------------------------------------------------
// Screen 22 — DHCP server
// ---------------------------------------------------------------------------

@Composable
private fun DhcpTab(store: LanStore) {
    var addingOption by remember { mutableStateOf(false) }
    var advancedOpen by remember { mutableStateOf(false) }
    val leaseCount = store.leases.size

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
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
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.lan_dhcp_server), style = sans(14f, 650))
                val device = (store.net?.device ?: store.live?.device).orEmpty()
                Text(
                    if (store.pool == null) stringResource(R.string.lan_dhcp_no_section, store.section)
                    else listOf(
                        stringResource(if (store.dnsmasqRunning) R.string.lan_dhcp_dnsmasq_on else R.string.lan_dhcp_dnsmasq_stopped, device),
                        pluralStringResource(R.plurals.lan_dhcp_active_leases, leaseCount, leaseCount),
                    ).joinToString(" · "),
                    style = sans(11f, 400, if (store.dnsmasqRunning) Wrt.TextDim else Wrt.Amber),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            com.vivekkaushik.wrtpulse.ui.WToggle(store.dhcpOn) { store.toggleDhcp() }
        }
        if (store.pool != null) {
            PoolCard(store)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.lan_label_pool_start))
                    FormTextField(store.poolStart.toString(), { store.stagePoolStart(it.filter { c -> c.isDigit() }) })
                }
                Column(Modifier.weight(1f)) {
                    FieldLabel(stringResource(R.string.lan_label_pool_limit))
                    FormTextField(store.poolLimit.toString(), { store.stagePoolLimit(it.filter { c -> c.isDigit() }) })
                }
            }
            Column {
                FieldLabel(stringResource(R.string.lan_label_lease_time))
                Row(
                    Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    LanStore.LEASE_CHOICES.forEach { choice ->
                        MaskChip(
                            if (choice == "infinite") "∞" else choice.replace("h", " h").replace("d", " d"), // i18n-keep-all: dnsmasq's lease units
                            store.leaseTime == choice,
                        ) { store.stageLeaseTime(choice) }
                    }
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                    .padding(horizontal = 14.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().clickable { advancedOpen = !advancedOpen }.padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.lan_dhcp_advanced), style = sans(13f, 600))
                        Text(
                            pluralStringResource(R.plurals.lan_dhcp_custom_options, store.dhcpOptions.size, store.dhcpOptions.size),
                            style = sans(10.5f, 400, Wrt.TextDim),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Icon(
                        if (advancedOpen) WrtIcons.ChevronUp else WrtIcons.ChevronDown,
                        null,
                        Modifier.size(13.dp),
                        tint = Wrt.TextDim,
                    )
                }
                if (advancedOpen) {
                    store.dhcpOptions.forEach { option ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .border(0.dp, Color.Transparent)
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                stringResource(R.string.lan_dhcp_opt, option.substringBefore(',')),
                                style = mono(10f, 600, Wrt.AccentInk),
                                modifier = Modifier.width(56.dp),
                            )
                            Text(
                                dhcpOptionLabel(option),
                                style = mono(11f, 500, Wrt.TextSecondary),
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                WrtIcons.Close,
                                stringResource(R.string.lan_cd_remove),
                                Modifier.size(13.dp).clickable {
                                    store.stageDhcpOptions(store.dhcpOptions - option)
                                },
                                tint = Wrt.TextDim,
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().clickable { addingOption = true }.padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(WrtIcons.Plus, null, Modifier.size(11.dp), tint = Wrt.TextTertiary)
                        Text(stringResource(R.string.lan_add_option), style = sans(11.5f, 600, Wrt.TextTertiary))
                    }
                }
            }
        }
        store.problems().forEach { ProblemCard(it.resolve()) }
        Text(
            "$ uci show dhcp.${store.pool?.section ?: store.section}", // i18n-keep: the command shown
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }

    if (addingOption) {
        TextEntryDialog(
            title = stringResource(R.string.lan_add_option_title),
            hint = "42,192.168.1.10",
            validate = { it.contains(',') && it.substringBefore(',').toIntOrNull() != null },
            error = stringResource(R.string.lan_add_option_error),
            onDismiss = { addingOption = false },
            onDone = { store.stageDhcpOptions(store.dhcpOptions + it.trim()); addingOption = false },
        )
    }
}

/** The pool as a band across the subnet: static below, pool, then whatever is above it. */
@Composable
private fun PoolCard(store: LanStore) {
    val network = store.networkAddress
    val range = store.poolRange
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        SectionLabel(
            stringResource(R.string.lan_pool_label, network?.let { "${IpMath.format(it)}/${store.prefix}" } ?: "—"),
            size = 9.5f,
            tracking = 0.12,
        )
        if (network == null || range == null) {
            Text(
                stringResource(R.string.lan_pool_no_fit),
                style = sans(11f, 500, Wrt.Red),
                modifier = Modifier.padding(top = 8.dp),
            )
            return@Column
        }
        val total = (IpMath.broadcastOf(network, store.prefix) - network).toFloat()
        val staticShare = ((range.first - network).toFloat() / total).coerceIn(0f, 1f)
        val poolShare = ((range.last - range.first + 1).toFloat() / total).coerceIn(0f, 1f)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .height(24.dp)
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(7.dp))
                .background(Wrt.BgCardDim, RoundedCornerShape(7.dp)),
        ) {
            // The router's own address, then the static range, then the pool.
            Box(Modifier.weight(0.04f).fillMaxSize().background(Wrt.Amber.copy(alpha = 0.55f)))
            Box(Modifier.weight(staticShare.coerceAtLeast(0.01f)).fillMaxSize())
            Box(Modifier.weight(poolShare.coerceAtLeast(0.01f)).fillMaxSize().background(Wrt.AccentInk.copy(alpha = 0.3f)))
            Box(Modifier.weight((1f - staticShare - poolShare).coerceAtLeast(0.01f)).fillMaxSize())
        }
        Row(Modifier.fillMaxWidth().padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.lan_pool_range, range.first - network, range.last - network),
                style = mono(9.5f, 600, Wrt.AccentInk),
            )
            FlexSpacer()
            val size = range.last - range.first + 1
            Text(
                pluralStringResource(R.plurals.lan_pool_size, size.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), size, store.leases.size),
                style = mono(9.5f, 500, Wrt.TextTertiary),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(Modifier.size(8.dp).background(Wrt.Amber.copy(alpha = 0.55f), RoundedCornerShape(2.dp)))
            Text(stringResource(R.string.lan_pool_gateway, store.routerIp), style = mono(9.5f, 500, Wrt.TextTertiary))
        }
    }
}

/** dnsmasq's numeric options, named where the number is one people meet — by dnsmasq's own names. */
@Composable
private fun dhcpOptionLabel(option: String): String {
    val code = option.substringBefore(',')
    val value = option.substringAfter(',', "")
    val name = when (code) {
        "3" -> "router" // i18n-keep: dnsmasq option name
        "6" -> "dns" // i18n-keep: dnsmasq option name
        "42" -> "ntp" // i18n-keep: dnsmasq option name
        "44" -> "netbios-ns" // i18n-keep: dnsmasq option name
        "119" -> "search" // i18n-keep: dnsmasq option name
        "121" -> "static-route" // i18n-keep: dnsmasq option name
        "252" -> "wpad" // i18n-keep: dnsmasq option name
        else -> stringResource(R.string.lan_dhcp_option_n, code)
    }
    return "$name · $value"
}

// ---------------------------------------------------------------------------
// Screens 23 & 24 — leases and reservations
// ---------------------------------------------------------------------------

@Composable
private fun LeasesTab(
    store: LanStore,
    onReserve: (LanClient) -> Unit,
    onEdit: (ResvRow) -> Unit,
    onAdd: () -> Unit,
) {
    var showReservations by remember { mutableStateOf(false) }
    val clients = store.activeClients()
    val rows = store.reservationRows()
    val now = remember(store.leases.size) { System.currentTimeMillis() / 1000 }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(10.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                SegmentTab(stringResource(R.string.lan_seg_active, clients.size), !showReservations, Modifier.weight(1f)) {
                    showReservations = false
                }
                SegmentTab(stringResource(R.string.lan_seg_reservations, rows.count { !it.deleting }), showReservations, Modifier.weight(1f)) {
                    showReservations = true
                }
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp),
            ) {
                if (!store.loaded) {
                    Text(
                        store.error?.resolve() ?: stringResource(R.string.lan_reading_leases),
                        style = mono(9.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
                    )
                }
                if (!showReservations) {
                    clients.forEach { client -> ClientLeaseRow(client, now) { onReserve(client) } }
                    if (store.loaded && clients.isEmpty()) {
                        EmptyLine(stringResource(R.string.lan_leases_empty))
                    }
                } else {
                    rows.forEach { row ->
                        ReservationRow(
                            store = store,
                            row = row,
                            onEdit = { onEdit(row) },
                        )
                    }
                    if (rows.isEmpty()) EmptyLine(stringResource(R.string.lan_resv_empty))
                }
                Spacer(Modifier.height(78.dp))
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 20.dp)
                .size(52.dp)
                .background(Wrt.Accent, RoundedCornerShape(16.dp))
                .clickable(onClick = onAdd),
            contentAlignment = Alignment.Center,
        ) {
            Icon(WrtIcons.Plus, stringResource(R.string.lan_cd_add_reservation), Modifier.size(22.dp), tint = Wrt.OnAccent)
        }
    }
}

@Composable
private fun ClientLeaseRow(client: LanClient, nowS: Long, onReserve: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Column(Modifier.weight(1f)) {
            NameWithTag(
                name = {
                    Text(
                        client.name.ifBlank { stringResource(R.string.lan_client_unknown) },
                        style = sans(13.5f, 600, if (client.name.isBlank()) Wrt.TextSecondary else Wrt.TextPrimary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                tag = {
                    if (client.reserved) ReservedBadge()
                    else MonoTag(LanStore.leaseLeft(client.expiry, nowS).resolve(), size = 8.5f, border = Wrt.BorderFaint)
                },
            )
            Text(
                "${client.ip} · ${client.mac}",
                style = mono(10.5f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        if (!client.reserved) {
            Row(
                Modifier
                    .border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .clickable(onClick = onReserve)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(WrtIcons.Pin, null, Modifier.size(11.dp), tint = Wrt.AccentInk)
                Text(stringResource(R.string.lan_reserve_ip), style = sans(11f, 600, Wrt.AccentInk))
            }
        }
    }
    com.vivekkaushik.wrtpulse.ui.HorizontalHairline(Wrt.BorderRow)
}

@Composable
private fun ReservationRow(store: LanStore, row: ResvRow, onEdit: () -> Unit) {
    val actions = if (row.deleting) {
        listOf(
            RevealAction(stringResource(R.string.common_action_undo), WrtIcons.Reboot, Wrt.AccentInk) {
                row.section?.let { store.undoDelete("dhcp.$it") } // i18n-keep: uci path
            }
        )
    } else {
        listOf(
            RevealAction(stringResource(R.string.common_action_edit), WrtIcons.Pencil, Wrt.AccentInk, onEdit),
            RevealAction(stringResource(R.string.common_action_delete), WrtIcons.Trash, Wrt.Red) {
                if (row.draftId != null) store.removeDraft(row.draftId)
                else row.section?.let { store.stageDelete("dhcp.$it") } // i18n-keep: uci path
            },
        )
    }
    SwipeToReveal(actions = actions, resetKey = row.key) { modifier ->
        Row(
            modifier
                .fillMaxWidth()
                // Opaque first, then the tint. A 5%-alpha row let the swipe actions parked
                // behind it show straight through, so an untouched row looked half-swiped.
                .background(Wrt.BgScreen, RoundedCornerShape(13.dp))
                .background(
                    when {
                        row.deleting -> Wrt.Red.copy(alpha = 0.06f)
                        row.isNew -> Wrt.Accent.copy(alpha = 0.06f)
                        else -> Color.Transparent
                    },
                    RoundedCornerShape(13.dp),
                )
                .clickable(onClick = onEdit)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Column(Modifier.weight(1f)) {
                NameWithTag(
                    name = {
                        Text(
                            row.name.ifBlank { row.mac.ifBlank { stringResource(R.string.lan_resv_name_unnamed) } },
                            style = sans(13.5f, 600, if (row.deleting) Wrt.TextDim else Wrt.TextPrimary),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    tag = {
                        when {
                            row.deleting -> MonoTag(stringResource(R.string.common_tag_deleting), Wrt.Red, Wrt.Red.copy(alpha = 0.5f), 8.5f)
                            row.isNew -> MonoTag(stringResource(R.string.common_tag_new), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8.5f)
                            row.changed -> MonoTag(stringResource(R.string.common_tag_edited), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8.5f)
                            else -> ReservedBadge()
                        }
                    },
                )
                Text(
                    "${row.ip} · ${row.mac}",
                    style = mono(10.5f, 500, Wrt.TextDim),
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            Icon(WrtIcons.Pencil, null, Modifier.size(15.dp), tint = Wrt.TextTertiary)
        }
    }
    com.vivekkaushik.wrtpulse.ui.HorizontalHairline(Wrt.BorderRow)
}

/**
 * Below this column width a lease row's chip or badge sits under the name, not beside it.
 * The Active clients column is 211 dp at font scale 1.0 and stays side by side; at 1.15 it
 * is about 164 dp and at 1.3 about 128 dp (the theme spends the font scale on the density,
 * so a larger font shows up here as a narrower column), and both stack.
 */
private val StackTagBelow = 180.dp

/**
 * A lease row's name with its chip or badge. Each slot emits exactly one element.
 *
 * With room they sit side by side: the tag is measured first and the name takes what is
 * left, ending in an ellipsis. (As plain siblings in a Row the name was measured first, and
 * a long hostname left the chip a one-character sliver.) In a column narrower than
 * [StackTagBelow] the tag moves to its own line and the name gets the full width: side by
 * side at font scale 1.3 the name was down to six characters. The width decides, not the
 * name, so every row of a list is the same height.
 */
@Composable
private fun NameWithTag(name: @Composable () -> Unit, tag: @Composable () -> Unit) {
    Layout(content = { name(); tag() }) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val tagPlaceable = measurables[1].measure(loose)
        val stacked = constraints.hasBoundedWidth && constraints.maxWidth < StackTagBelow.roundToPx()
        if (stacked) {
            val namePlaceable = measurables[0].measure(loose)
            val gap = 4.dp.roundToPx()
            layout(maxOf(namePlaceable.width, tagPlaceable.width), namePlaceable.height + gap + tagPlaceable.height) {
                namePlaceable.placeRelative(0, 0)
                tagPlaceable.placeRelative(0, namePlaceable.height + gap)
            }
        } else {
            val gap = 7.dp.roundToPx()
            val room = if (constraints.hasBoundedWidth) {
                (constraints.maxWidth - tagPlaceable.width - gap).coerceAtLeast(0)
            } else {
                Constraints.Infinity
            }
            val namePlaceable = measurables[0].measure(loose.copy(maxWidth = room))
            val height = maxOf(namePlaceable.height, tagPlaceable.height)
            layout(namePlaceable.width + gap + tagPlaceable.width, height) {
                namePlaceable.placeRelative(0, (height - namePlaceable.height) / 2)
                tagPlaceable.placeRelative(namePlaceable.width + gap, (height - tagPlaceable.height) / 2)
            }
        }
    }
}

@Composable
private fun ReservedBadge() {
    Row(
        Modifier
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(WrtIcons.Lock, null, Modifier.size(8.dp), tint = Wrt.AccentInk)
        Text(
            stringResource(R.string.lan_badge_reserved),
            style = mono(8.5f, 600, Wrt.AccentInk),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Design screen 24 — the add / edit reservation sheet. */
@Composable
private fun ReservationSheet(
    store: LanStore,
    row: ResvRow?,
    prefill: LanClient?,
    onCancel: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var name by remember(row, prefill) { mutableStateOf(row?.name ?: prefill?.name.orEmpty()) }
    var mac by remember(row, prefill) { mutableStateOf(row?.mac ?: prefill?.mac.orEmpty()) }
    var ip by remember(row, prefill) {
        mutableStateOf(row?.ip ?: prefill?.ip?.ifBlank { store.suggestedIp() } ?: store.suggestedIp())
    }
    var picking by remember { mutableStateOf(false) }
    val macOk = LanStore.validMac(mac)
    val placement = store.addressPlacement(ip)
    val ipOk = IpMath.valid(ip) && placement != null &&
        placement != AddressPlacement.Outside && placement != AddressPlacement.Router
    val clash = store.takenAddresses(row?.section, row?.draftId, mac).contains(IpMath.parse(ip))

    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Text(
            stringResource(if (row == null) R.string.lan_resv_add_title else R.string.lan_resv_edit_title),
            style = sans(16f, 650),
            modifier = Modifier.padding(top = 14.dp),
        )
        Column(Modifier.padding(top = 14.dp)) {
            FieldLabel(stringResource(R.string.lan_label_device_name))
            FormTextField(name, { name = it })
        }
        Column(Modifier.padding(top = 12.dp)) {
            FieldLabel(stringResource(R.string.lan_label_mac))
            FormTextField(mac, { mac = it.lowercase() }) {
                if (macOk) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
            }
            Row(
                Modifier.padding(top = 7.dp).clickable { picking = !picking },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(WrtIcons.WiredDevice, null, Modifier.size(12.dp), tint = Wrt.AccentInk)
                Text(stringResource(R.string.lan_pick_device), style = sans(11.5f, 600, Wrt.AccentInk))
            }
            if (picking) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(11.dp))
                        .background(Wrt.BgDeep, RoundedCornerShape(11.dp)),
                ) {
                    store.activeClients().filterNot { it.reserved }.take(12).forEach { client ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    mac = client.mac
                                    if (name.isBlank()) name = client.name
                                    if (client.ip.isNotBlank()) ip = client.ip
                                    picking = false
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                client.name.ifBlank { stringResource(R.string.lan_client_unknown) },
                                style = sans(12f, 600),
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text("${client.ip} · ${client.mac}", style = mono(9.5f, 500, Wrt.TextDim))
                        }
                    }
                }
            }
        }
        Column(Modifier.padding(top = 12.dp)) {
            FieldLabel(stringResource(R.string.lan_label_ip))
            FormTextField(ip, { ip = it }) {
                if (ipOk && !clash) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
            }
            Row(
                Modifier.padding(top = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusDot(if (ipOk && !clash) Wrt.Green else Wrt.Amber, 5.dp)
                Text(
                    when {
                        !IpMath.valid(ip) -> stringResource(R.string.lan_resv_ip_invalid)
                        clash -> stringResource(R.string.lan_resv_ip_clash)
                        placement == null -> stringResource(R.string.lan_resv_no_subnet)
                        ipOk -> stringResource(R.string.lan_resv_free, stringResource(placement.label))
                        else -> stringResource(placement.label)
                    },
                    style = sans(11f, 600, if (ipOk && !clash) Wrt.Green else Wrt.Amber),
                )
            }
        }
        Text(
            "$ uci ${if (row?.section != null) "set dhcp.${row.section}.ip" else "add dhcp host"}", // i18n-keep-all: the command shown
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 12.dp),
        )
        Spacer(Modifier.height(12.dp))
        if (macOk && ipOk && !clash) {
            PrimaryButton(stringResource(if (row == null) R.string.lan_resv_save else R.string.lan_resv_update)) {
                onSave(name, mac, ip)
            }
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(Wrt.BgDeep, RoundedCornerShape(12.dp))
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(if (!macOk) R.string.lan_resv_need_mac else R.string.lan_resv_need_ip),
                    style = sans(13.5f, 650, Wrt.TextDim),
                )
            }
        }
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(onClick = onCancel),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.common_cancel), style = sans(13f, 600, Wrt.TextSecondary))
        }
        Text(
            stringResource(R.string.lan_staged_only),
            style = sans(10.5f, 400, Wrt.TextDim),
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
    }
}

// ---------------------------------------------------------------------------
// Screen 25 — VLANs & port matrix
// ---------------------------------------------------------------------------

@Composable
private fun VlansTab(store: LanStore, onCreate: () -> Unit) {
    val ports = Parsers.switchPorts(store.devs)
    val rows = store.vlanRows()

    val swconfig = store.switchDev != null || store.swVlans.isNotEmpty()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (swconfig) {
            // One card per chip: a board with an external switch behind the internal one
            // has two sets of sockets, two CPU ports, and two port 0s.
            if (store.swDevs.isEmpty()) SwitchPortsCard(store, null)
            store.swDevs.forEach { dev -> SwitchPortsCard(store, dev) }
        } else {
            PortsCard(ports, swconfig = false)
        }
        if (rows.isNotEmpty() || swconfig) {
            Row(
                Modifier.padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Text(stringResource(R.string.lan_vlan_legend), style = mono(9.5f, 500, Wrt.TextDim))
                Box(Modifier.background(Wrt.Accent, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Text(stringResource(R.string.lan_vlan_legend_untagged), style = mono(9f, 600, Wrt.OnAccent))
                }
                Box(
                    Modifier
                        .border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(stringResource(R.string.lan_vlan_legend_tagged), style = mono(9f, 600, Wrt.AccentInk))
                }
            }
        }
        rows.forEach { row -> VlanCard(store, row, ports) }
        if (swconfig) {
            NoteCard(stringResource(R.string.lan_vlan_swconfig_note))
            store.swVlanRows().forEach { row -> SwVlanCard(store, row) }
        }
        if (rows.isEmpty() && !swconfig && store.loaded) {
            NoteCard(
                stringResource(
                    R.string.lan_vlan_flat_note,
                    store.lanBridge.ifEmpty { stringResource(R.string.lan_the_lan_bridge) },
                )
            )
        }
        if (swconfig || store.lanBridge.isNotEmpty()) {
            GhostButton(stringResource(R.string.lan_create_vlan), onClick = onCreate)
        }
        store.problems().forEach { ProblemCard(it.resolve()) }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun PortsCard(ports: List<NetDev>, swconfig: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.lan_switch_ports), size = 9.5f, tracking = 0.12)
            FlexSpacer()
            Text(
                stringResource(R.string.lan_ports_up_down, ports.count { it.carrier }, ports.count { !it.carrier }),
                style = mono(10f, 500, Wrt.TextTertiary),
            )
        }
        if (ports.isEmpty()) {
            Text(
                stringResource(R.string.lan_no_switch_ports),
                style = sans(11f, 400, Wrt.TextDim),
                modifier = Modifier.padding(top = 8.dp),
            )
            return@Column
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ports.forEach { port ->
                Column(
                    // Five sockets share the row; one or two would look like a progress bar
                    // stretched across the card, so a short row keeps the chip's own width.
                    if (ports.size >= 3) Modifier.weight(1f) else Modifier.width(84.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(38.dp)
                            .border(
                                1.dp,
                                if (port.carrier) Wrt.Green.copy(alpha = 0.45f) else Wrt.BorderCard,
                                RoundedCornerShape(8.dp),
                            )
                            .background(Wrt.BgDeep, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        StatusDot(if (port.carrier) Wrt.Green else Wrt.DotOff, 6.dp, pulse = port.carrier)
                    }
                    Text(
                        port.name.uppercase(),
                        style = mono(9f, 600, if (port.carrier) Wrt.TextPrimary else Wrt.TextDim),
                        maxLines = 1,
                    )
                    Text(
                        port.speedMbps?.let { if (it >= 1000) "${it / 1000}G" else "${it}M" } ?: "—", // i18n-keep-all: link speed units
                        style = mono(8.5f, 500, if (port.carrier) Wrt.TextDim else Wrt.DotOff),
                    )
                }
            }
        }
        if (swconfig) {
            // On a swconfig board the sockets live behind the switch chip and never appear as
            // netdevs — the kernel only shows the CPU port. Saying so beats drawing one port
            // and calling it the panel.
            Text(
                stringResource(R.string.lan_ports_swconfig_note),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                modifier = Modifier.padding(top = 9.dp),
            )
        }
    }
}

/**
 * The chip's sockets with the link state it reports.
 *
 * On a swconfig board the sockets are not netdevs, so this is the only place their state
 * exists — and the only way to tell which number is which hole on the case: plug a cable in
 * and watch which one lights up.
 */
@Composable
private fun SwitchPortsCard(store: LanStore, dev: SwitchDev?) {
    val chip = dev?.name
    val sockets = store.switchSockets(chip)
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(
                stringResource(R.string.lan_switch_ports_chip, dev?.name?.uppercase() ?: "SWCONFIG"), // i18n-keep: the tool's name
                size = 9.5f,
                tracking = 0.12,
            )
            FlexSpacer()
            Text(
                stringResource(R.string.lan_ports_up_down, sockets.count { store.socketUp(it, chip) }, sockets.count { !store.socketUp(it, chip) }),
                style = mono(10f, 500, Wrt.TextTertiary),
            )
        }
        if (sockets.isEmpty()) {
            Text(
                stringResource(R.string.lan_switch_no_ports),
                style = sans(11f, 400, Wrt.TextDim),
                modifier = Modifier.padding(top = 8.dp),
            )
            return@Column
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            sockets.forEach { port ->
                val up = store.socketUp(port, chip)
                Column(
                    if (sockets.size >= 3) Modifier.weight(1f) else Modifier.width(84.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(38.dp)
                            .border(
                                1.dp,
                                if (up) Wrt.Green.copy(alpha = 0.45f) else Wrt.BorderCard,
                                RoundedCornerShape(8.dp),
                            )
                            .background(Wrt.BgDeep, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        StatusDot(if (up) Wrt.Green else Wrt.DotOff, 6.dp, pulse = up)
                    }
                    Text(
                        store.socketLabel(port, chip),
                        style = mono(9f, 600, if (up) Wrt.TextPrimary else Wrt.TextDim),
                        maxLines = 1,
                    )
                    Text(
                        store.socketSpeed(port, chip)?.let { if (it >= 1000) "${it / 1000}G" else "${it}M" } ?: "—", // i18n-keep-all: link speed units
                        style = mono(8.5f, 500, if (up) Wrt.TextDim else Wrt.DotOff),
                    )
                }
            }
        }
        dev?.cpuPort?.let { cpu ->
            val model = dev.model.takeIf { it.isNotEmpty() }
            Text(
                if (store.socketsNamed(chip)) {
                    // The board file named the sockets, so there is no guessing left to do.
                    if (model != null) {
                        pluralStringResource(R.plurals.lan_cpu_named_model, dev.ports, cpu, store.cpuLabel(chip), model, dev.ports, sockets.size)
                    } else {
                        pluralStringResource(R.plurals.lan_cpu_named, dev.ports, cpu, store.cpuLabel(chip), dev.ports, sockets.size)
                    }
                } else {
                    if (model != null) stringResource(R.string.lan_cpu_unnamed_model, cpu, model)
                    else stringResource(R.string.lan_cpu_unnamed, cpu)
                },
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                modifier = Modifier.padding(top = 9.dp),
            )
        }
    }
}

/** One swconfig VLAN, with a chip per socket and the CPU port shown apart from them. */
@Composable
private fun SwVlanCard(store: LanStore, row: SwVlanRow) {
    val block = store.swVlanDeleteBlock(row)
    // The row's own chip, never the first one: each has its own CPU port and numbering.
    val chip = row.device
    val cpu = store.chip(chip)?.cpuPort
    val cpuState = cpu?.let { store.swStateOf(row, it) }
    Column(
        Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (row.changed || row.isNew) Wrt.AccentInk.copy(alpha = 0.4f) else Wrt.BorderCard,
                RoundedCornerShape(13.dp),
            )
            .background(if (row.deleting) Wrt.Red.copy(alpha = 0.05f) else Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.lan_vlan_n, row.vlan), style = sans(13.5f, 650))
            if (row.vlan == store.lanSwVlan) Text(stringResource(R.string.lan_vlan_lan), style = sans(11f, 500, Wrt.TextSecondary))
            if (row.isNew) MonoTag(stringResource(R.string.common_tag_new), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8.5f)
            if (row.deleting) MonoTag(stringResource(R.string.common_tag_deleting), Wrt.Red, Wrt.Red.copy(alpha = 0.5f), 8.5f)
            FlexSpacer()
            Text(row.device, style = mono(9.5f, 500, Wrt.TextDim))
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            store.switchSockets(chip).forEach { port ->
                val state = store.swStateOf(row, port)
                PortChip(
                    label = store.socketLabel(port, chip) + " " + portMark(state),
                    state = state,
                    enabled = !row.deleting,
                    modifier = Modifier.weight(1f),
                    // The link is the one fact about a socket the chip alone can give, and
                    // the one that says whether a change here touches a live cable.
                    linkUp = store.socketUp(port, chip),
                ) { store.cycleSwPort(row, port) }
            }
        }
        if (cpu != null && cpuState != null) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.lan_cpu), style = mono(9f, 600, Wrt.TextDim))
                PortChip(
                    label = (if (store.socketsNamed(chip)) store.cpuLabel(chip) else "P$cpu") + " " + portMark(cpuState), // i18n-keep: the chip's port number
                    state = cpuState,
                    enabled = !row.deleting,
                    modifier = Modifier.width(96.dp),
                ) { store.cycleSwPort(row, cpu) }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (block != null) {
                Text(block.resolve(), style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.weight(1f))
            } else {
                Text(
                    "ports '${com.vivekkaushik.wrtpulse.ops.Parsers.swPortsValue(row.ports)}'", // i18n-keep: the uci option shown
                    style = mono(9.5f, 500, Wrt.TextDim),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(
                        when {
                            row.deleting -> R.string.lan_vlan_undo_delete
                            row.draftId != null -> R.string.lan_vlan_discard
                            else -> R.string.lan_vlan_delete
                        }
                    ),
                    style = sans(11.5f, 600, if (row.deleting) Wrt.AccentInk else Wrt.Red),
                    modifier = Modifier
                        .clickable {
                            when {
                                row.deleting -> row.section?.let { store.undoDelete("network.$it") } // i18n-keep: uci path
                                row.draftId != null -> store.removeSwVlanDraft(row.draftId)
                                row.section != null -> store.stageDelete("network.${row.section}") // i18n-keep: uci path
                            }
                        }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/** A port chip's state after its name: `—`, `U` untagged, `T` tagged. */
@Composable
private fun portMark(state: PortState): String = when (state) {
    PortState.Off -> "—"
    PortState.Untagged -> stringResource(R.string.lan_port_mark_untagged)
    PortState.Tagged -> stringResource(R.string.lan_port_mark_tagged)
}

/** The matrix cell: untagged filled, tagged outlined, off hairlined. */
@Composable
private fun PortChip(
    label: String,
    state: PortState,
    enabled: Boolean,
    modifier: Modifier,
    /** The socket's link, when the chip reports one: a dot beside the label. */
    linkUp: Boolean? = null,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .height(34.dp)
            .let {
                when (state) {
                    PortState.Untagged -> it.background(Wrt.Accent, RoundedCornerShape(8.dp))
                    PortState.Tagged -> it.border(1.dp, Wrt.AccentInk.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                    PortState.Off -> it.border(1.dp, Wrt.BorderFaint, RoundedCornerShape(8.dp))
                }
            }
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (linkUp != null) {
                StatusDot(
                    when {
                        linkUp && state == PortState.Untagged -> Wrt.OnAccent
                        linkUp -> Wrt.Green
                        else -> Wrt.DotOff
                    },
                    5.dp,
                    pulse = linkUp,
                )
            }
            Text(
                label,
                style = mono(
                    10f, 600,
                    when (state) {
                        PortState.Untagged -> Wrt.OnAccent
                        PortState.Tagged -> Wrt.AccentInk
                        PortState.Off -> Wrt.TextDim
                    },
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun VlanCard(store: LanStore, row: VlanRow, ports: List<NetDev>) {
    val block = store.vlanDeleteBlock(row)
    Column(
        Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (row.changed || row.isNew) Wrt.AccentInk.copy(alpha = 0.4f) else Wrt.BorderCard,
                RoundedCornerShape(13.dp),
            )
            .background(if (row.deleting) Wrt.Red.copy(alpha = 0.05f) else Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.lan_vlan_n, row.vlan), style = sans(13.5f, 650))
            if (row.vlan == store.lanVlan && row.device == store.lanBridge) {
                Text(stringResource(R.string.lan_vlan_lan), style = sans(11f, 500, Wrt.TextSecondary))
            }
            if (row.isNew) MonoTag(stringResource(R.string.common_tag_new), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8.5f)
            if (row.deleting) MonoTag(stringResource(R.string.common_tag_deleting), Wrt.Red, Wrt.Red.copy(alpha = 0.5f), 8.5f)
            FlexSpacer()
            val clients = store.clientsOn(row.netdev)
            Text(
                pluralStringResource(R.plurals.lan_vlan_clients, clients, row.netdev, clients),
                style = mono(9.5f, 500, Wrt.TextDim),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            ports.forEach { port ->
                val state = store.stateOf(row, port.name)
                val label = port.name.uppercase().replace("LAN", "L") + " " + portMark(state) // i18n-keep-all: netdev names, shortened
                Box(
                    Modifier
                        .weight(1f)
                        .height(34.dp)
                        .let {
                            when (state) {
                                PortState.Untagged -> it.background(Wrt.Accent, RoundedCornerShape(8.dp))
                                PortState.Tagged -> it.border(1.dp, Wrt.AccentInk.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                                PortState.Off -> it.border(1.dp, Wrt.BorderFaint, RoundedCornerShape(8.dp))
                            }
                        }
                        .clickable(enabled = !row.deleting) { store.cyclePort(row, port.name) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = mono(
                            10f, 600,
                            when (state) {
                                PortState.Untagged -> Wrt.OnAccent
                                PortState.Tagged -> Wrt.AccentInk
                                PortState.Off -> Wrt.TextDim
                            },
                        ),
                        maxLines = 1,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (block != null) {
                Text(block.resolve(), style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.weight(1f))
            } else {
                FlexSpacer()
                Text(
                    stringResource(
                        when {
                            row.deleting -> R.string.lan_vlan_undo_delete
                            row.draftId != null -> R.string.lan_vlan_discard
                            else -> R.string.lan_vlan_delete
                        }
                    ),
                    style = sans(11.5f, 600, if (row.deleting) Wrt.AccentInk else Wrt.Red),
                    modifier = Modifier
                        .clickable {
                            when {
                                row.deleting -> row.section?.let { store.undoDelete("network.$it") } // i18n-keep: uci path
                                row.draftId != null -> store.removeVlanDraft(row.draftId)
                                row.section != null -> store.stageDelete("network.${row.section}") // i18n-keep: uci path
                            }
                        }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun CreateVlanSheet(store: LanStore, onCancel: () -> Unit, onCreate: (Int, String?) -> Unit) {
    val swconfig = store.switchDev != null || store.swVlans.isNotEmpty()
    // Which chip a swconfig VLAN goes on. One chip needs no asking; two do.
    var device by remember { mutableStateOf(store.switchDev?.name) }
    var text by remember(device) {
        mutableStateOf((if (swconfig) store.freeSwVlanId(device) else store.freeVlanId()).toString())
    }
    val id = text.toIntOrNull()
    val taken = if (swconfig) {
        store.swVlanRows().any { it.vlan == id && (store.swDevs.size <= 1 || it.device == device) }
    } else {
        store.vlanRows().any { it.vlan == id && it.device == store.lanBridge }
    }
    val ok = id != null && id in 1..4094 && !taken
    val on = if (swconfig) device ?: stringResource(R.string.lan_the_switch)
    else store.lanBridge.ifEmpty { stringResource(R.string.lan_the_lan_bridge) }

    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Text(stringResource(R.string.lan_create_vlan), style = sans(16f, 650), modifier = Modifier.padding(top = 14.dp))
        if (swconfig && store.swDevs.size > 1) {
            Row(
                Modifier.padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.lan_switch_chip), style = mono(9.5f, 500, Wrt.TextDim))
                store.swDevs.forEach { dev ->
                    val picked = dev.name == device
                    Box(
                        Modifier
                            .let {
                                if (picked) it.background(Wrt.Accent, RoundedCornerShape(6.dp))
                                else it.border(1.dp, Wrt.BorderInput, RoundedCornerShape(6.dp))
                            }
                            .clickable { device = dev.name }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(dev.name, style = mono(10f, 600, if (picked) Wrt.OnAccent else Wrt.TextSecondary))
                    }
                }
            }
        }
        Text(
            if (swconfig) stringResource(R.string.lan_create_on_switch, on)
            else stringResource(R.string.lan_create_on_bridge, on, "${store.lanBridge}.$text"),
            style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
            modifier = Modifier.padding(top = 4.dp),
        )
        Column(Modifier.padding(top = 14.dp)) {
            FieldLabel(stringResource(R.string.lan_label_vlan_id))
            FormTextField(text, { text = it.filter { c -> c.isDigit() }.take(4) })
            Text(
                when {
                    id == null -> stringResource(R.string.lan_vlan_id_nan)
                    id !in 1..4094 -> stringResource(R.string.lan_vlan_id_range)
                    taken -> stringResource(R.string.lan_vlan_id_taken, on, id)
                    else -> stringResource(R.string.lan_vlan_id_free, on)
                },
                style = sans(10.5f, 400, if (ok) Wrt.TextDim else Wrt.Red),
                modifier = Modifier.padding(top = 5.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        if (ok) {
            PrimaryButton(stringResource(R.string.lan_stage_vlan, id!!)) { onCreate(id, device) }
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.lan_vlan_id_pick), style = sans(13.5f, 650, Wrt.TextDim))
            }
        }
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(onClick = onCancel),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.common_cancel), style = sans(13f, 600, Wrt.TextSecondary))
        }
    }
}

// ---------------------------------------------------------------------------
// Review, and the one apply that ends the session
// ---------------------------------------------------------------------------

@Composable
private fun LanReviewSheet(store: LanStore?, onApply: (leaveBehind: Boolean) -> Unit, onRevertAll: () -> Unit) {
    if (store == null) return
    val problems = store.problems()
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.common_review_changes), style = sans(16f, 650))
            FlexSpacer()
            val ops = store.ops().size
            Text(pluralStringResource(R.plurals.common_review_ops, ops, ops), style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            stringResource(R.string.lan_review_intro),
            style = sans(12f, 400, Wrt.TextSecondary),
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
            store.packages().forEach { pkg ->
                Text("# $pkg", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
                store.diffLines()
                    .filter { it.first.substringAfter(' ').startsWith("$pkg.") }
                    .forEach { (line, added) ->
                        Text(
                            line,
                            style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp),
                        )
                    }
                Spacer(Modifier.height(8.dp))
            }
            Text(store.commitLine(), style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
        }
        store.notes().forEach { note ->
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
        store.error?.let {
            Text(
                it.resolve(),
                style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp),
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        val label = if (store.applying) stringResource(R.string.common_applying)
        else pluralStringResource(R.plurals.common_apply_changes, store.pendingCount, store.pendingCount)
        if (problems.isEmpty()) {
            PrimaryButton(label, onClick = { onApply(false) })
            // A node that could not be told stops the move; this is the deliberate way past it.
            if (store.unreachableNodes.isNotEmpty() && !store.applying) {
                val n = store.unreachableNodes.size
                Box(
                    Modifier.fillMaxWidth().padding(top = 6.dp).height(42.dp).clickable { onApply(true) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(pluralStringResource(R.plurals.lan_move_anyway, n, n), style = sans(13f, 600, Wrt.Red))
                }
            }
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = sans(13.5f, 650, Wrt.TextDim))
            }
        }
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(42.dp).clickable(onClick = onRevertAll),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.common_revert_all), style = sans(13f, 600, Wrt.Red))
        }
        Text(
            stringResource(R.string.common_nothing_runs),
            style = sans(10.5f, 400, Wrt.TextDim),
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The end state of a subnet move. There is no session left to re-read the router with, and
 * the phone is still on the old subnet, so the screen says exactly that instead of showing
 * stale numbers.
 */
@Composable
private fun MovedPanel(address: String, nodes: List<Pair<String, String>>, onDone: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(WrtIcons.Lan, null, Modifier.size(28.dp), tint = Wrt.AccentInk)
        Text(stringResource(R.string.lan_moved_title, address), style = sans(17f, 650), modifier = Modifier.padding(top = 14.dp))
        Text(
            stringResource(R.string.lan_moved_body, address),
            style = sans(12.5f, 400, Wrt.TextSecondary, lineHeight = 19.sp),
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            stringResource(R.string.lan_moved_host_key, address),
            style = sans(12.5f, 400, Wrt.TextDim, lineHeight = 19.sp),
            modifier = Modifier.padding(top = 8.dp),
        )
        if (nodes.isNotEmpty()) {
            val followed = nodes.map { (name, ip) -> stringResource(R.string.lan_moved_node, name, ip) }
                .reduce { a, b -> stringResource(R.string.common_list_comma, a, b) }
            Text(
                stringResource(R.string.lan_moved_nodes, followed),
                style = sans(12.5f, 400, Wrt.TextSecondary, lineHeight = 19.sp),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Spacer(Modifier.height(18.dp))
        PrimaryButton(stringResource(R.string.lan_back_to_routers), onClick = onDone)
    }
}

// ---------------------------------------------------------------------------
// Small shared pieces — also used by the WAN screens, which are the same shapes
// ---------------------------------------------------------------------------

@Composable
internal fun FactsCard(facts: List<Pair<String, String>>) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        facts.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                pair.forEach { (label, value) ->
                    Column(Modifier.weight(1f)) {
                        SectionLabel(label, size = 9f, tracking = 0.12)
                        Text(
                            value.ifBlank { "—" },
                            style = mono(13f, 600),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                if (pair.size == 1) FlexSpacer()
            }
        }
    }
}

@Composable
internal fun MaskChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .let {
                if (selected) it.background(Wrt.Accent, RoundedCornerShape(9.dp))
                else it.border(1.dp, Wrt.BorderCard, RoundedCornerShape(9.dp))
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp)
    ) {
        Text(text, style = mono(10.5f, if (selected) 600 else 500, if (selected) Wrt.OnAccent else Wrt.TextSecondary))
    }
}

@Composable
internal fun RemovableChip(text: String, onRemove: () -> Unit) {
    Row(
        Modifier
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(9.dp))
            .background(Wrt.BgCard, RoundedCornerShape(9.dp))
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(text, style = mono(11f, 500))
        Icon(WrtIcons.Close, stringResource(R.string.lan_cd_remove), Modifier.size(10.dp).clickable(onClick = onRemove), tint = Wrt.TextDim)
    }
}

@Composable
internal fun DashedChip(text: String, onClick: () -> Unit) {
    Row(
        Modifier
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(WrtIcons.Plus, null, Modifier.size(11.dp), tint = Wrt.TextTertiary)
        Text(text, style = sans(11.5f, 600, Wrt.TextTertiary))
    }
}

@Composable
internal fun SegmentTab(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(30.dp)
            .let { if (selected) it.background(Wrt.BgSegmentOn, RoundedCornerShape(8.dp)) else it }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = sans(11.5f, if (selected) 600 else 500, if (selected) Wrt.TextPrimary else Wrt.TextDim),
            maxLines = 1,
        )
    }
}

@Composable
internal fun NoteCard(text: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.Amber.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
            .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        // Centred on the card: hanging off the first line looks like a mistake once the note
        // runs to three or four lines, which most of them do.
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(WrtIcons.Warning, null, Modifier.size(15.dp), tint = Wrt.Amber)
        Text(text, style = sans(11f, 400, Wrt.AmberText, lineHeight = 17.sp))
    }
}

@Composable
internal fun ProblemCard(text: String, top: androidx.compose.ui.unit.Dp = 0.dp) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = top)
            .border(1.dp, Wrt.Red.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
            .background(Wrt.Red.copy(alpha = 0.06f), RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(WrtIcons.Warning, null, Modifier.size(15.dp), tint = Wrt.Red)
        Text(text, style = sans(11f, 500, Wrt.Red, lineHeight = 17.sp))
    }
}

@Composable
private fun EmptyLine(text: String) {
    Text(
        text,
        style = sans(12f, 500, Wrt.TextDim),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 22.dp),
        textAlign = TextAlign.Center,
    )
}

/** One field, validated as it is typed — what the design's chip rows add through. */
@Composable
internal fun TextEntryDialog(
    title: String,
    hint: String,
    validate: (String) -> Boolean,
    error: String,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val ok = validate(text.trim())
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderInput, RoundedCornerShape(16.dp))
                .background(Wrt.BgSheet, RoundedCornerShape(16.dp))
                .padding(16.dp),
        ) {
            Text(title, style = sans(15f, 650))
            Box {
                FormTextField(text, { text = it })
                if (text.isEmpty()) {
                    Text(
                        hint,
                        style = mono(12.5f, 500, Wrt.TextFaint),
                        modifier = Modifier.padding(start = 12.dp, top = 20.dp),
                    )
                }
            }
            if (text.isNotEmpty() && !ok) {
                Text(error, style = sans(10.5f, 500, Wrt.Red), modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { GhostButton(stringResource(R.string.common_cancel), onClick = onDismiss) }
                Box(Modifier.weight(1f)) {
                    if (ok) PrimaryButton(stringResource(R.string.common_add)) { onDone(text.trim()) }
                    else GhostButton(stringResource(R.string.common_add), onClick = {})
                }
            }
        }
    }
}
