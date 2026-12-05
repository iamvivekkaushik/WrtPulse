package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.LanV6
import com.vivekkaushik.wrtpulse.data.Socket
import com.vivekkaushik.wrtpulse.data.DdnsStore
import com.vivekkaushik.wrtpulse.data.DnsStore
import com.vivekkaushik.wrtpulse.data.SqmStore
import com.vivekkaushik.wrtpulse.data.Telemetry
import com.vivekkaushik.wrtpulse.data.V6Mode
import com.vivekkaushik.wrtpulse.data.WanRow
import com.vivekkaushik.wrtpulse.data.WanStore
import com.vivekkaushik.wrtpulse.ops.PingResult
import com.vivekkaushik.wrtpulse.ops.Ddns
import com.vivekkaushik.wrtpulse.ops.Dns
import com.vivekkaushik.wrtpulse.ops.Sqm
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.ThroughputChart
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The pages behind the WAN card — design screens 26 through 29, and the smart queue (design 08). */
internal enum class WanPage { Hub, Port, Ipv4, Ipv6, Sqm, Ddns, Dns }

/**
 * Internet & WAN gateways.
 *
 * One interface at a time: the hub picks it, the three pages edit it, and the review sheet
 * applies everything at once with the router's rollback armed underneath.
 */
@Composable
fun WanSection(
    store: WanStore?,
    live: Telemetry?,
    latencyMs: Int,
    onBack: () -> Unit,
    /** Full-screen pages hide the tab bar, the way the design draws them. */
    onFullScreen: (Boolean) -> Unit,
    /** The smart queue: its own staging, its own Review & Apply. */
    sqm: SqmStore? = null,
    /** Dynamic DNS: its own staging and Review & Apply too. */
    ddns: DdnsStore? = null,
    /** Upstream DNS and DNS over HTTPS: its own staging and Review & Apply as well. */
    dns: DnsStore? = null,
) {
    val scope = rememberCoroutineScope()
    var page by remember(store) { mutableStateOf(WanPage.Hub) }
    var reviewOpen by remember { mutableStateOf(false) }
    var addOpen by remember { mutableStateOf(false) }

    // The smart queue keeps the tab bar, as its design draws it; the gateway editors don't.
    LaunchedEffect(page) { onFullScreen(page != WanPage.Hub && page != WanPage.Sqm && page != WanPage.Ddns && page != WanPage.Dns) }
    androidx.activity.compose.BackHandler(enabled = page != WanPage.Hub) { page = WanPage.Hub }

    // The queue is sqm's, not the network's: its own page, pending bar and review sheet, and none
    // of the gateway apply's rollback. It returns before the WAN's refresh, which it doesn't show
    // and which would share the router's CPU with its speed test; back on the hub, the refresh
    // starts again with a read.
    if (page == WanPage.Sqm) {
        SqmScreen(sqm, latencyMs, onBack = { page = WanPage.Hub })
        return
    }
    // Dynamic DNS is ddns-scripts', with its own page and Review & Apply, like the queue.
    if (page == WanPage.Ddns) {
        DdnsScreen(ddns, latencyMs, onBack = { page = WanPage.Hub })
        return
    }
    // DNS too: dnsmasq's upstreams and https-dns-proxy, staged and applied on their own.
    if (page == WanPage.Dns) {
        DnsScreen(dns, latencyMs, onBack = { page = WanPage.Hub })
        return
    }

    com.vivekkaushik.wrtpulse.ui.LiveRefresh(store, WAN_REFRESH_MS)

    val title = when (page) {
        WanPage.Hub -> stringResource(R.string.wan_page_hub)
        WanPage.Port -> stringResource(R.string.wan_page_port, store?.selected.orEmpty())
        WanPage.Ipv4 -> stringResource(R.string.wan_page_ipv4, store?.selected.orEmpty())
        WanPage.Ipv6 -> stringResource(R.string.wan_page_ipv6, store?.selected.orEmpty())
        // These three return above; their own screens draw their titles.
        WanPage.Sqm, WanPage.Ddns, WanPage.Dns -> ""
    }

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(title, { if (page == WanPage.Hub) onBack() else page = WanPage.Hub }) {
            Text(
                stringResource(R.string.common_latency_ms, latencyMs),
                style = mono(10.5f, 500, Wrt.TextTertiary),
                modifier = Modifier
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        if (store == null) {
            // Demo mode: no uplinks to manage, but the demo router's dynamic DNS can be looked at.
            Column(
                Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DnsCard(Dns.hubSummary(com.vivekkaushik.wrtpulse.data.Demo.dns).resolve()) { page = WanPage.Dns }
                DdnsCard(Ddns.hubSummary(com.vivekkaushik.wrtpulse.data.Demo.ddns)) { page = WanPage.Ddns }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.wan_demo), style = sans(12f, 500, Wrt.TextDim))
                }
            }
            return@Column
        }
        PullToRefresh(
            Modifier.weight(1f),
            onRefresh = {
                if (!store.applying && !store.refreshPaused) store.load()
                if (page == WanPage.Hub) sqm?.let { if (!it.applying) it.load() }
                if (page == WanPage.Hub) ddns?.let { if (!it.applying && it.updating == null) it.load() }
                if (page == WanPage.Hub) dns?.let { if (!it.applying) it.load() }
            },
        ) {
            when (page) {
                WanPage.Hub -> WanHub(
                    store = store,
                    live = live,
                    onOpen = { page = it },
                    onTest = { scope.launch { store.runTest() } },
                    onAdd = { addOpen = true },
                    sqm = sqm,
                    ddns = ddns,
                    dns = dns,
                )
                WanPage.Port -> PortPage(store)
                WanPage.Ipv4 -> Ipv4Page(store)
                WanPage.Ipv6 -> Ipv6Page(store)
                WanPage.Sqm, WanPage.Ddns, WanPage.Dns -> Unit
            }
        }
        if (store.pendingCount > 0) {
            FormActionBar(
                pendingCount = store.pendingCount,
                countLabel = stringResource(R.string.wan_unsaved),
                saveLabel = stringResource(R.string.common_review_apply),
                saveEnabled = true,
                onCancel = { store.revert() },
                onSave = { reviewOpen = true },
            )
        }
    }

    SheetHost(visible = reviewOpen, onDismiss = { reviewOpen = false }) {
        WanReviewSheet(
            store = store,
            onApply = { scope.launch { if (store!!.apply()) reviewOpen = false } },
            onRevertAll = { store?.revert(); reviewOpen = false },
        )
    }
    SheetHost(visible = addOpen, onDismiss = { addOpen = false }) {
        if (store != null) {
            AddWiredUplinkSheet(
                store = store,
                onCancel = { addOpen = false },
                onCreate = { socket, proto ->
                    store.addWiredUplink(socket, proto)
                    addOpen = false
                },
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Screen 26 — the hub
// ---------------------------------------------------------------------------

@Composable
private fun WanHub(
    store: WanStore,
    live: Telemetry?,
    onOpen: (WanPage) -> Unit,
    onTest: () -> Unit,
    onAdd: () -> Unit,
    sqm: SqmStore? = null,
    ddns: DdnsStore? = null,
    dns: DnsStore? = null,
) {
    val rows = store.wanRows()
    val selected = rows.firstOrNull { it.section == store.selected } ?: rows.firstOrNull()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!store.loaded) {
            Text(
                store.error?.resolve() ?: stringResource(R.string.wan_reading),
                style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
            )
        }
        store.notice?.let { NoteCard(it.resolve()) }
        store.subnetClashes().forEach { ProblemCard(it.resolve()) }
        if (rows.isEmpty() && store.loaded) {
            NoteCard(stringResource(R.string.wan_no_uplinks))
        }
        // One or two uplinks fill the width, the way the hub is drawn. Past that, weight
        // squeezes each chip until its metric and device name ellipsize into nothing, so the
        // row scrolls sideways instead and every chip keeps its natural, readable width.
        if (rows.size <= 2) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { row ->
                    WanChip(row, row.section == store.selected, Modifier.weight(1f)) { store.select(row.section) }
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rows.forEach { row ->
                    WanChip(row, row.section == store.selected, Modifier.widthIn(min = 150.dp)) {
                        store.select(row.section)
                    }
                }
            }
        }
        selected?.let { row ->
            LiveCard(row, live)
            TestCard(store, row, onTest)
            CycleCard(store, row)
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                    .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                    .padding(horizontal = 14.dp),
            ) {
                NavRow(stringResource(R.string.wan_row_port), store.portLabel.map { it.resolve() }.joinToString(" · "), divider = true) {
                    onOpen(WanPage.Port)
                }
                NavRow(
                    stringResource(R.string.wan_row_ipv4),
                    WanStore.protoLabel(store.proto).resolve(),
                    divider = true,
                ) { onOpen(WanPage.Ipv4) }
                NavRow(
                    stringResource(R.string.wan_row_ipv6),
                    listOfNotNull(
                        stringResource(store.v6Mode.label),
                        store.pdSize.takeIf { it != "auto" }?.let { "/$it" }, // i18n-keep: uci value
                    ).joinToString(" · "),
                    divider = false,
                ) { onOpen(WanPage.Ipv6) }
            }
        }
        if (sqm != null) SqmRow(sqm) { onOpen(WanPage.Sqm) }
        if (dns != null) DnsRow(dns) { onOpen(WanPage.Dns) }
        if (ddns != null) DdnsRow(ddns) { onOpen(WanPage.Ddns) }
        if (rows.isNotEmpty()) FailoverCard(store, rows)
        // A wired uplink is one batch: the socket leaves the LAN, an interface is created on
        // it, and the firewall's wan zone takes it. Failover between the uplinks that exist is
        // still the metric above; health-checked failover is mwan3, which the app does not
        // configure.
        AddUplinkCard(store, onAdd)
        Spacer(Modifier.height(6.dp))
    }
}

/**
 * Every uplink in the order it will be tried, dragged rather than numbered.
 *
 * The metric is still the only thing a router without mwan3 has, but a free-text number is a
 * poor way to express "this one first": it lets two uplinks hold the same value, invites
 * off-by-one edits, and asks the reader to remember that lower wins. The list says it
 * directly — top is first — and [WanStore.stageFailoverOrder] restamps the numbers underneath.
 */
@Composable
private fun FailoverCard(store: WanStore, rows: List<WanRow>) {
    val ordered = rows.sortedBy { it.metric }
    // The drop is handled inside a pointerInput block, which is not rebuilt on every
    // recomposition — so the list it reorders has to be the current one, not the one captured
    // when the gesture detector was installed.
    val latest by rememberUpdatedState(ordered)
    val haptics = LocalHapticFeedback.current

    var dragFrom by remember { mutableIntStateOf(-1) }
    var dragBy by remember { mutableFloatStateOf(0f) }
    // One row plus the gap above it: the distance the finger has to travel to displace a
    // neighbour. Measured rather than assumed, because the whole UI is density-scaled.
    var slotPx by remember { mutableIntStateOf(0) }

    fun targetOf(from: Int, by: Float): Int =
        if (from < 0 || slotPx <= 0) -1
        else (from + (by / slotPx).roundToInt()).coerceIn(0, latest.lastIndex)

    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.wan_failover_title), style = sans(13f, 600))
        Text(
            stringResource(if (ordered.size > 1) R.string.wan_failover_hint else R.string.wan_failover_single),
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
            modifier = Modifier.padding(top = 3.dp),
        )
        val dragTo = targetOf(dragFrom, dragBy)
        ordered.forEachIndexed { i, row ->
            // While a row is held, the ones it has passed slide out of its way by exactly one
            // slot, so the gap under the finger is where the row will land.
            val shift = when {
                i == dragFrom -> dragBy
                dragFrom < 0 || dragTo < 0 -> 0f
                dragFrom < dragTo && i > dragFrom && i <= dragTo -> -slotPx.toFloat()
                dragTo < dragFrom && i >= dragTo && i < dragFrom -> slotPx.toFloat()
                else -> 0f
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    // Outside the padding, so the measurement is the whole slot — row plus the
                    // gap above it — which is the distance a neighbour has to travel. Taken from
                    // the first row alone: a row wearing an EDITED tag can be a shade taller, and
                    // a pitch that changed mid-drag would make the list slip under the finger.
                    .onSizeChanged { if (i == 0 && it.height > 0) slotPx = it.height }
                    .padding(top = 10.dp)
                    .zIndex(if (i == dragFrom) 1f else 0f)
                    .graphicsLayer { translationY = shift }
                    .then(
                        if (ordered.size < 2) Modifier
                        else Modifier.pointerInput(row.section, ordered.size) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    dragFrom = i
                                    dragBy = 0f
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragBy += amount.y
                                },
                                onDragEnd = {
                                    val from = dragFrom
                                    val to = targetOf(from, dragBy)
                                    if (from >= 0 && to >= 0 && to != from) {
                                        val next = latest.map { it.section }.toMutableList()
                                        next.add(to, next.removeAt(from))
                                        store.stageFailoverOrder(next)
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                    dragFrom = -1
                                    dragBy = 0f
                                },
                                onDragCancel = { dragFrom = -1; dragBy = 0f },
                            )
                        }
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatusDot(if (row.up) Wrt.Green else Wrt.TextTertiary, 6.dp)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(row.section, style = sans(12.5f, 650))
                        if (row.primary) MonoTag(stringResource(R.string.wan_tag_primary), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8f)
                        if (row.metricChanged) MonoTag(stringResource(R.string.common_tag_edited), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8f)
                    }
                    Text(
                        listOfNotNull(WanStore.protoLabel(row.proto).resolve().lowercase(), row.device.ifEmpty { null })
                            .joinToString(" · "),
                        style = mono(9.5f, 500, Wrt.TextDim),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                MetricBadge(row.metric)
                if (ordered.size > 1) DragGrip(held = i == dragFrom)
            }
        }
        Text(
            "$ uci set network.<wan>.metric='${WanStore.FAILOVER_STEP}'", // i18n-keep: the command shown
            style = mono(9.5f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

/** The metric the row's position gives it — shown because it is what lands in the config. */
@Composable
private fun MetricBadge(metric: Int) {
    Box(
        Modifier
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(7.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(7.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text("$metric", style = mono(11.5f, 600, Wrt.TextSecondary))
    }
}

/** Three bars: the usual "this row can be picked up", lit while it is. */
@Composable
private fun DragGrip(held: Boolean) {
    Column(
        Modifier.width(16.dp).alpha(if (held) 1f else 0.55f),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        repeat(3) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.5.dp)
                    .background(
                        if (held) Wrt.AccentInk else Wrt.TextDim,
                        RoundedCornerShape(1.dp),
                    )
            )
        }
    }
}

@Composable
private fun WanChip(row: WanRow, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .border(
                1.dp,
                if (selected) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderCard,
                RoundedCornerShape(12.dp),
            )
            .background(
                if (selected) Wrt.Accent.copy(alpha = 0.05f) else Wrt.BgCard,
                RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            StatusDot(if (row.up) Wrt.Green else Wrt.TextTertiary, 6.dp, pulse = row.up)
            Text(
                row.section,
                style = sans(12.5f, 650, if (row.up) Wrt.TextPrimary else Wrt.TextSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (row.primary) MonoTag(stringResource(R.string.wan_tag_primary), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8f)
        }
        Text(
            listOfNotNull(
                if (row.primary) WanStore.protoLabel(row.proto).resolve().lowercase()
                else stringResource(R.string.wan_chip_metric, row.metric),
                row.device.ifEmpty { null },
            ).joinToString(" · "),
            style = mono(10f, 500, Wrt.TextDim),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 5.dp),
        )
    }
}

@Composable
private fun LiveCard(row: WanRow, live: Telemetry?) {
    val rate = live?.rates?.get(row.device)
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("${row.section.uppercase()} · ${WanStore.protoLabel(row.proto).resolve().uppercase()}", size = 9.5f)
            FlexSpacer()
            StatusDot(if (row.up) Wrt.AccentInk else Wrt.Amber, 5.dp, pulse = row.up)
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(if (row.up) R.string.wan_live_up else R.string.wan_live_down),
                style = mono(9f, 600, if (row.up) Wrt.AccentInk else Wrt.Amber),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f)) {
                SectionLabel(stringResource(R.string.wan_live_public_v4), size = 9f)
                Text(
                    row.address.ifEmpty { "—" },
                    style = mono(13f, 600),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                SectionLabel(stringResource(R.string.wan_live_v6_prefix), size = 9f)
                Text(
                    row.v6Prefix.ifEmpty { "—" },
                    style = mono(12f, 600),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        if (live != null) {
            Box(Modifier.fillMaxWidth().height(46.dp).padding(top = 10.dp)) {
                // This uplink's own window. The shared live.down/up follow the primary, and
                // drawing them here put the primary's spikes under a WAN that was down.
                ThroughputChart(live.downFor(row.device), live.upFor(row.device), Modifier.fillMaxSize())
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("↓ ${"%.1f".format(rate?.first ?: 0f)}", style = mono(11f, 600, Wrt.AccentInk)) // i18n-keep: number format
            Spacer(Modifier.width(10.dp))
            Text("↑ ${"%.1f".format(rate?.second ?: 0f)}", style = mono(11f, 600, Wrt.Blue)) // i18n-keep: number format
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.wan_live_rate_unit), style = mono(9.5f, 500, Wrt.TextDim))
            FlexSpacer()
            Text(WanStore.uptimeLabel(row.uptimeS).resolve(), style = mono(9.5f, 500, Wrt.TextDim))
        }
    }
}

@Composable
private fun TestCard(store: WanStore, row: WanRow, onTest: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.wan_test_title), style = sans(13f, 600))
                // Naming the bound device is the point: the result belongs to this uplink,
                // not to whichever one happens to hold the default route.
                Text(
                    if (row.device.isNotEmpty()) stringResource(R.string.wan_test_what_via, row.device)
                    else stringResource(R.string.wan_test_what),
                    style = mono(10f, 500, Wrt.TextDim),
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            Box(
                Modifier
                    .background(if (store.testing) Wrt.BgDeep else Wrt.Accent, RoundedCornerShape(9.dp))
                    .clickable(enabled = !store.testing, onClick = onTest)
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(
                    stringResource(if (store.testing) R.string.wan_test_testing else R.string.common_run_test),
                    style = sans(11.5f, 650, if (store.testing) Wrt.TextDim else Wrt.OnAccent),
                )
            }
        }
        if (store.pings.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(top = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                store.pings.forEach { result -> PingTile(result, Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * Stop and restart, the way LuCI's interface page offers them — `ifdown` and `ifup` on this
 * one uplink. Both are one tap: Stop is undone by Start, so it takes no hold. What Stop costs
 * on the primary uplink — everyone's internet — is in the note before the tap, along with
 * the fact that the app itself rides the LAN and is not at risk.
 */
@Composable
private fun CycleCard(store: WanStore, row: WanRow) {
    val scope = rememberCoroutineScope()
    val busy = store.cycling != null
    val mine = store.cycling == row.section
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (row.up) R.string.wan_cycle_title_up else R.string.wan_cycle_start), style = sans(13f, 600))
                Text(
                    when {
                        mine -> stringResource(R.string.wan_cycle_waiting)
                        row.up -> "ifup ${row.section} · ifdown ${row.section}" // i18n-keep: the commands
                        else -> stringResource(R.string.wan_cycle_down_cmd, row.section)
                    },
                    style = mono(10f, 500, Wrt.TextDim),
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            CyclePill(
                when {
                    mine -> stringResource(R.string.common_working)
                    row.up -> stringResource(R.string.wan_cycle_restart)
                    else -> stringResource(R.string.wan_cycle_start)
                },
                enabled = !busy,
            ) { scope.launch { store.restart(row.section) } }
            if (row.up) {
                CyclePill(stringResource(R.string.wan_cycle_stop), enabled = !busy, danger = true) { scope.launch { store.stop(row.section) } }
            }
        }
        Text(
            stringResource(
                when {
                    row.up && row.primary -> R.string.wan_cycle_note_primary
                    row.up -> R.string.wan_cycle_note_up
                    else -> R.string.wan_cycle_note_down
                },
            ),
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
            modifier = Modifier.padding(top = 9.dp),
        )
    }
}

/**
 * Restart and Stop in one shape — same padding, radius and type, and no caption under
 * either — so side by side they are the same height and centre on the same line: Restart
 * filled, Stop outlined in red.
 */
@Composable
private fun CyclePill(text: String, enabled: Boolean, danger: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    val look = when {
        danger -> Modifier.border(1.dp, if (enabled) Wrt.Red.copy(alpha = 0.5f) else Wrt.BorderCard, shape)
        else -> Modifier.background(if (enabled) Wrt.Accent else Wrt.BgDeep, shape)
    }
    Box(
        Modifier
            .clip(shape)
            .then(look)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(
            text,
            style = sans(
                11.5f, 650,
                when {
                    !enabled -> Wrt.TextDim
                    danger -> Wrt.Red
                    else -> Wrt.OnAccent
                },
            ),
        )
    }
}

@Composable
private fun PingTile(result: PingResult, modifier: Modifier) {
    Column(
        modifier
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(result.label.resolve(), style = mono(9f, 500, Wrt.TextDim), maxLines = 1)
        Text(
            when {
                result.error != null -> result.error.resolve()
                result.rttMs == null -> stringResource(R.string.wan_ping_no_reply)
                else -> stringResource(R.string.wan_ping_result, result.rttMs.toInt(), result.lossPct)
            },
            style = mono(11.5f, 600, if (result.ok) Wrt.Green else Wrt.Red),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Smart queue, a card of its own: the queue is the router's, on whichever uplink holds the
 * default route, not the selected chip's. Read once each time the hub shows.
 */
@Composable
private fun SqmRow(sqm: SqmStore, onOpen: () -> Unit) {
    LaunchedEffect(sqm) { sqm.load() }
    val state = sqm.state
    val detail = when {
        !sqm.loaded || state == null -> sqm.error?.resolve() ?: stringResource(R.string.wan_row_reading)
        sqm.pendingCount > 0 -> pluralStringResource(R.plurals.wan_row_unsaved, sqm.pendingCount, Sqm.hubSummary(state).resolve(), sqm.pendingCount)
        else -> Sqm.hubSummary(state).resolve()
    }
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp),
    ) {
        NavRow(stringResource(R.string.wan_row_sqm), detail, divider = false, onClick = onOpen)
    }
}

/** Upstream DNS, a card of its own, read once each time the hub shows. */
@Composable
private fun DnsRow(dns: DnsStore, onOpen: () -> Unit) {
    LaunchedEffect(dns) { dns.load() }
    val state = dns.state
    val detail = when {
        !dns.loaded || state == null -> dns.error?.resolve() ?: stringResource(R.string.wan_row_reading)
        dns.pendingCount > 0 -> pluralStringResource(R.plurals.wan_row_unsaved, dns.pendingCount, Dns.hubSummary(state).resolve(), dns.pendingCount)
        else -> Dns.hubSummary(state).resolve()
    }
    DnsCard(detail, onOpen)
}

@Composable
private fun DnsCard(detail: String, onOpen: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp),
    ) {
        NavRow(stringResource(R.string.dns_title), detail, divider = false, onClick = onOpen)
    }
}

/** Dynamic DNS, a card of its own, read once each time the hub shows. */
@Composable
private fun DdnsRow(ddns: DdnsStore, onOpen: () -> Unit) {
    LaunchedEffect(ddns) { ddns.load() }
    val state = ddns.state
    val detail = when {
        !ddns.loaded || state == null -> ddns.error ?: stringResource(R.string.wan_row_reading)
        // Ddns.hubSummary and ddns.error are still Strings, until the Dynamic DNS batch of #18.
        ddns.pendingCount > 0 -> pluralStringResource(R.plurals.wan_row_unsaved, ddns.pendingCount, Ddns.hubSummary(state), ddns.pendingCount)
        else -> Ddns.hubSummary(state)
    }
    DdnsCard(detail, onOpen)
}

@Composable
private fun DdnsCard(detail: String, onOpen: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp),
    ) {
        NavRow(stringResource(R.string.wan_row_ddns), detail, divider = false, onClick = onOpen)
    }
}

@Composable
private fun NavRow(title: String, detail: String, divider: Boolean, onClick: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = sans(13f, 600), modifier = Modifier.weight(1f))
            Text(
                detail,
                style = mono(10.5f, 500, Wrt.TextTertiary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.TextDim)
        }
        if (divider) com.vivekkaushik.wrtpulse.ui.HorizontalHairline()
    }
}

// ---------------------------------------------------------------------------
// Screen 27 — physical port, 802.1q VLAN, MAC, MTU
// ---------------------------------------------------------------------------

@Composable
private fun PortPage(store: WanStore) {
    // Every socket on the case, plus whatever the WAN sits on now if the case does not list
    // it — a netdev the board names oddly still has to be pickable back.
    val ports = store.sockets().let { listed ->
        if (store.port.isEmpty() || listed.any { it.id == store.port }) listed
        else listed + store.socketFor(store.port)
    }
    val tagged = store.vlanId.isNotEmpty()
    var customMtu by remember { mutableStateOf(store.mtu.isNotEmpty() && store.mtu !in WanStore.MTU_CHOICES) }
    var customMac by remember { mutableStateOf(store.macaddr.isNotEmpty()) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (store.wirelessUplink) {
            // Nothing on this page applies to a radio: the device is assigned by netifd from
            // the wireless config, the tag would have nowhere to go, and the MAC belongs to
            // the radio. MTU is the one setting that still means something.
            NoteCard(stringResource(R.string.wan_port_wifi_note, store.radioName.resolve()))
            Column {
                FieldLabel(stringResource(R.string.wan_label_mtu))
                Row(
                    Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    MaskChip(stringResource(R.string.wan_mtu_default), store.mtu.isEmpty() || store.mtu == "1500") {
                        store.stageMtu("")
                    }
                    MaskChip("1492", store.mtu == "1492") { store.stageMtu("1492") }
                }
            }
            store.problems().forEach { ProblemCard(it.resolve()) }
            return@Column
        }
        Column {
            FieldLabel(stringResource(R.string.wan_label_port))
            Row(
                Modifier.padding(top = 6.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                ports.forEach { socket ->
                    MaskChip(socketChipLabel(socket), socket.id == store.port) { store.stagePort(socket.id) }
                }
            }
            val chosen = store.selectedSocket
            Text(
                when {
                    chosen?.inLan == true && store.swconfig ->
                        stringResource(R.string.wan_port_in_lan_vlan, chosen.label.resolve())
                    chosen?.inLan == true ->
                        stringResource(R.string.wan_port_in_lan_bridge, chosen.label.resolve())
                    else -> stringResource(R.string.wan_port_hint)
                },
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        ToggleCard {
            ToggleRow(
                title = stringResource(R.string.wan_vlan_title),
                body = stringResource(R.string.wan_vlan_body),
                checked = tagged,
                divider = tagged,
            ) {
                store.stageVlan(if (tagged) "" else "100")
            }
            if (tagged) {
                Column(Modifier.padding(bottom = 12.dp)) {
                    FieldLabel(stringResource(R.string.wan_label_vlan_id))
                    FormTextField(store.vlanId, { store.stageVlan(it.filter { c -> c.isDigit() }.take(4)) })
                    Spacer(Modifier.height(10.dp))
                    FieldLabel(stringResource(R.string.wan_label_pcp))
                    Row(
                        Modifier.padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        listOf("0", "1", "3", "5", "7").forEach { value ->
                            MaskChip(value, store.pcp == value) { store.stagePcp(value) }
                        }
                    }
                    Text(
                        stringResource(R.string.wan_pcp_note, store.deviceName, "egress_qos_mapping '0:${store.pcp}'"), // i18n-keep: the uci option written
                        style = mono(10f, 500, Wrt.TextDim),
                        modifier = Modifier.padding(top = 7.dp),
                    )
                }
            }
        }
        ToggleCard {
            ToggleRow(
                title = stringResource(R.string.wan_mac_title),
                // The design offers "clone this phone's MAC". Android has not handed out its
                // own MAC since 6.0 — it answers 02:00:00:00:00:00 — so offering it would be
                // offering a value that cannot work.
                body = stringResource(R.string.wan_mac_body),
                checked = customMac,
                divider = customMac,
            ) {
                customMac = !customMac
                if (!customMac) store.stageMac("")
            }
            if (customMac) {
                Column(Modifier.padding(bottom = 12.dp)) {
                    FormTextField(store.macaddr, { store.stageMac(it.lowercase()) })
                    Text(
                        stringResource(R.string.wan_mac_hint),
                        style = sans(10.5f, 400, Wrt.TextDim),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
        Column {
            FieldLabel(stringResource(R.string.wan_label_mtu))
            Row(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                MaskChip(stringResource(R.string.wan_mtu_default), store.mtu.isEmpty() || store.mtu == "1500") {
                    customMtu = false; store.stageMtu("")
                }
                MaskChip(stringResource(R.string.wan_mtu_pppoe), store.mtu == "1492") { customMtu = false; store.stageMtu("1492") }
                MaskChip(stringResource(R.string.wan_mtu_custom), customMtu) { customMtu = true }
            }
            if (customMtu) FormTextField(store.mtu, { store.stageMtu(it.filter { c -> c.isDigit() }.take(5)) })
            Text(
                stringResource(R.string.wan_mtu_hint),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        store.problems().forEach { ProblemCard(it.resolve()) }
        Text(
            "$ uci set network.${store.selected}.device='${store.deviceName}'", // i18n-keep: the command shown
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(bottom = 10.dp),
        )
    }
}

// ---------------------------------------------------------------------------
// Screen 28 — the IPv4 protocol
// ---------------------------------------------------------------------------

@Composable
private fun Ipv4Page(store: WanStore) {
    val config = store.current
    val proto = store.proto

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            store.protoChoices().take(4).forEach { (name, available) ->
                ProtoChip(name, name == proto, available) { if (available) store.stageProto(name) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            store.protoChoices().drop(4).forEach { (name, available) ->
                ProtoChip(name, name == proto, available) { if (available) store.stageProto(name) }
            }
        }
        Text(
            stringResource(R.string.wan_proto_keeps),
            style = sans(11f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
        )
        store.protoChoices().firstOrNull { !it.second && it.first == proto }?.let { (name, _) ->
            NoteCard(stringResource(R.string.wan_proto_needs_package, WanStore.protoLabel(name).resolve(), WanStore.protoPackage(name)))
        }
        when (proto) {
            "pppoe" -> { // i18n-keep: uci value
                Column {
                    FieldLabel(stringResource(R.string.wan_label_username))
                    FormTextField(
                        store.option("username", config?.username.orEmpty()), // i18n-keep: uci option
                        { store.stageOption("username", config?.username.orEmpty(), it) }, // i18n-keep: uci option
                    )
                }
                Column {
                    FieldLabel(stringResource(R.string.common_label_password))
                    FormTextField(
                        store.option("password", config?.password.orEmpty()), // i18n-keep: uci option
                        { store.stageOption("password", config?.password.orEmpty(), it) }, // i18n-keep: uci option
                        password = true,
                    )
                    Text(
                        stringResource(R.string.wan_pppoe_password_note),
                        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                Column {
                    FieldLabel(stringResource(R.string.wan_label_service))
                    FormTextField(
                        store.option("service", config?.serviceName.orEmpty()), // i18n-keep: uci option
                        { store.stageOption("service", config?.serviceName.orEmpty(), it) }, // i18n-keep: uci option
                    )
                }
                Column {
                    FieldLabel(stringResource(R.string.wan_label_keepalive))
                    FormTextField(
                        store.option("keepalive", config?.keepalive.orEmpty()), // i18n-keep: uci option
                        { store.stageOption("keepalive", config?.keepalive.orEmpty(), it) }, // i18n-keep: uci option
                    )
                    Text(
                        stringResource(R.string.wan_keepalive_hint),
                        style = sans(10.5f, 400, Wrt.TextDim),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            "static" -> { // i18n-keep: uci value
                Column {
                    FieldLabel(stringResource(R.string.wan_label_ipv4))
                    FormTextField(
                        store.option("ipaddr", config?.ipaddr.orEmpty()), // i18n-keep: uci option
                        { store.stageOption("ipaddr", config?.ipaddr.orEmpty(), it) }, // i18n-keep: uci option
                    )
                }
                Column {
                    FieldLabel(stringResource(R.string.wan_label_netmask))
                    FormTextField(
                        store.option("netmask", config?.netmask.orEmpty()), // i18n-keep: uci option
                        { store.stageOption("netmask", config?.netmask.orEmpty(), it) }, // i18n-keep: uci option
                    )
                }
                Column {
                    FieldLabel(stringResource(R.string.wan_label_gateway))
                    FormTextField(
                        store.option("gateway", config?.gateway.orEmpty()), // i18n-keep: uci option
                        { store.stageOption("gateway", config?.gateway.orEmpty(), it) }, // i18n-keep: uci option
                    )
                }
            }
            "dhcp" -> NoteCard(stringResource(R.string.wan_dhcp_note)) // i18n-keep: uci value
            else -> if (proto.isNotEmpty() && !store.protoEditable(proto)) {
                NoteCard(stringResource(R.string.wan_proto_not_editable, WanStore.protoLabel(proto).resolve()))
            }
        }
        store.problems().forEach { ProblemCard(it.resolve()) }
        Text(
            "$ uci set network.${store.selected}.proto='$proto'", // i18n-keep: the command shown
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(bottom = 10.dp),
        )
    }
}

@Composable
private fun ProtoChip(name: String, selected: Boolean, available: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        Modifier
            .let {
                when {
                    selected -> it.background(Wrt.Accent, shape)
                    available -> it.border(1.dp, Wrt.BorderCard, shape)
                    else -> it.border(1.dp, Wrt.BorderHair, shape)
                }
            }
            .clickable(enabled = available, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp)
    ) {
        Text(
            WanStore.protoLabel(name).resolve(),
            style = mono(
                10.5f,
                if (selected) 600 else 500,
                when {
                    selected -> Wrt.OnAccent
                    available -> Wrt.TextSecondary
                    else -> Wrt.TextFaint
                },
            ),
        )
    }
}

// ---------------------------------------------------------------------------
// Screen 29 — IPv6
// ---------------------------------------------------------------------------

@Composable
private fun Ipv6Page(store: WanStore) {
    val mode = store.v6Mode
    val link = store.links.firstOrNull { it.name == store.v6Section || it.name == store.selected }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ToggleCard {
            ToggleRow(
                title = stringResource(R.string.wan_v6_enable),
                body = link?.v6Prefix?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.wan_v6_delegated, it) }
                    ?: stringResource(R.string.wan_v6_no_prefix),
                checked = mode != V6Mode.Off,
                divider = false,
            ) {
                store.stageV6Mode(if (mode == V6Mode.Off) V6Mode.Native else V6Mode.Off)
            }
        }
        if (mode != V6Mode.Off) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V6Mode.entries.filterNot { it == V6Mode.Off }.forEach { option ->
                    val available = when (option) {
                        V6Mode.PppoeDual -> store.proto == "pppoe" // i18n-keep: uci value
                        V6Mode.SixToFour -> store.protoAvailable("6to4") // i18n-keep: protocol handler
                        else -> true
                    }
                    ModeRow(
                        title = stringResource(option.label),
                        body = when {
                            option == V6Mode.PppoeDual && !available ->
                                stringResource(R.string.wan_v6_pppoe_only, WanStore.protoLabel(store.proto).resolve())
                            option == V6Mode.SixToFour && !available ->
                                stringResource(R.string.wan_v6_6to4_missing)
                            else -> stringResource(option.body)
                        },
                        selected = option == mode,
                        enabled = available,
                    ) { store.stageV6Mode(option) }
                }
            }
            Column {
                FieldLabel(stringResource(R.string.wan_label_pd))
                Row(
                    Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    WanStore.PD_CHOICES.forEach { size ->
                        MaskChip(if (size == "auto") stringResource(R.string.wan_pd_auto) else "/$size", store.pdSize == size) { // i18n-keep: uci value
                            store.stagePdSize(size)
                        }
                    }
                }
                Text(
                    stringResource(R.string.wan_pd_hint),
                    style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Column {
                FieldLabel(stringResource(R.string.wan_label_lan_v6))
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LanV6.entries.forEach { option ->
                        ModeRow(
                            title = stringResource(option.label),
                            body = stringResource(option.body),
                            selected = option == store.lanV6,
                            enabled = true,
                            trailing = if (option == LanV6.Auto) stringResource(R.string.wan_tag_recommended) else null,
                        ) { store.stageLanV6(option) }
                    }
                }
                Text(
                    stringResource(R.string.wan_lan_v6_note),
                    style = sans(10.5f, 400, Wrt.TextDim),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        store.problems().forEach { ProblemCard(it.resolve()) }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun ModeRow(
    title: String,
    body: String,
    selected: Boolean,
    enabled: Boolean,
    trailing: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (selected) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderCard,
                RoundedCornerShape(12.dp),
            )
            .background(
                if (selected) Wrt.Accent.copy(alpha = 0.05f) else Wrt.BgCard,
                RoundedCornerShape(12.dp),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier
                .size(16.dp)
                .border(
                    1.5.dp,
                    if (selected) Wrt.AccentInk else Wrt.BorderInput,
                    RoundedCornerShape(50),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(8.dp).background(Wrt.AccentInk, RoundedCornerShape(50)))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(
                    title,
                    style = sans(13f, 600, if (enabled) Wrt.TextPrimary else Wrt.TextDim),
                )
                trailing?.let { MonoTag(it, Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8f) }
            }
            Text(
                body,
                style = sans(10.5f, 400, if (enabled) Wrt.TextDim else Wrt.TextFaint, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Screen 30 — apply & connect, with the rollback armed
// ---------------------------------------------------------------------------

// ---------------------------------------------------------------------------
// A new wired uplink
// ---------------------------------------------------------------------------

/** "Port 5 · 1G · in LAN" — what a socket chip says. */
@Composable
private fun socketChipLabel(socket: Socket): String = listOfNotNull(
    socket.label.resolve(),
    socket.speedMbps?.let {
        if (it >= 1000) stringResource(R.string.wan_socket_speed_g, it / 1000) else stringResource(R.string.wan_socket_speed_m, it)
    } ?: stringResource(if (socket.up) R.string.wan_socket_up else R.string.wan_socket_down),
    if (socket.inLan) stringResource(R.string.wan_socket_in_lan) else null,
).joinToString(" · ")

/**
 * The hub's way in. The design draws "Add WAN"; this is the wired half of it — a socket the
 * LAN gives up, an interface on it, and the firewall's wan zone. A Wi-Fi client uplink is
 * still made in Network · Wireless, where the radio is.
 */
@Composable
private fun AddUplinkCard(store: WanStore, onAdd: () -> Unit) {
    val used = store.usedSockets()
    val free = store.sockets().filterNot { it.id in used }
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp),
    ) {
        NavRow(
            stringResource(R.string.wan_add_title),
            when {
                !store.loaded -> ""
                free.isEmpty() -> stringResource(R.string.wan_add_no_socket)
                else -> free.map { it.label.resolve() }.reduce { a, b -> stringResource(R.string.common_list_comma, a, b) }
            },
            divider = true,
        ) { if (free.isNotEmpty()) onAdd() }
        Text(
            stringResource(R.string.wan_add_note),
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
            modifier = Modifier.padding(vertical = 10.dp),
        )
    }
}

@Composable
private fun AddWiredUplinkSheet(
    store: WanStore,
    onCancel: () -> Unit,
    onCreate: (Socket, String) -> Unit,
) {
    val sockets = store.sockets()
    val used = store.usedSockets()
    // The socket with a live link that no uplink owns is almost always the one the cable was
    // just plugged into, so it starts selected.
    var chosenId by remember {
        mutableStateOf(
            sockets.firstOrNull { it.id !in used && it.up && store.uplinkBlock(it) == null }?.id
                ?: sockets.firstOrNull { it.id !in used && store.uplinkBlock(it) == null }?.id,
        )
    }
    var proto by remember { mutableStateOf("dhcp") } // i18n-keep: uci value
    val chosen = sockets.firstOrNull { it.id == chosenId }
    val name = store.nextUplinkName()

    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Text(stringResource(R.string.wan_add_title), style = sans(16f, 650), modifier = Modifier.padding(top = 14.dp))
        Text(
            stringResource(R.string.wan_add_body),
            style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
            modifier = Modifier.padding(top = 4.dp),
        )
        Column(Modifier.padding(top = 14.dp)) {
            FieldLabel(stringResource(R.string.wan_label_socket))
            if (sockets.isEmpty()) {
                Text(
                    stringResource(R.string.wan_add_no_sockets),
                    style = sans(11f, 400, Wrt.TextDim),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Row(
                Modifier.padding(top = 6.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                sockets.forEach { socket ->
                    val taken = socket.id in used
                    val label = socketChipLabel(socket)
                    MaskChip(
                        if (taken) stringResource(R.string.wan_socket_taken, label) else label,
                        socket.id == chosenId,
                    ) { if (!taken) chosenId = socket.id }
                }
            }
        }
        Column(Modifier.padding(top = 14.dp)) {
            FieldLabel(stringResource(R.string.wan_label_proto))
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                store.protoChoices().filter { it.first in setOf("dhcp", "pppoe", "static") } // i18n-keep: uci values
                    .forEach { (p, available) ->
                        ProtoChip(p, p == proto, available) { if (available) proto = p }
                    }
            }
            Text(
                stringResource(
                    when (proto) {
                        "pppoe" -> R.string.wan_add_pppoe_hint // i18n-keep: uci value
                        "static" -> R.string.wan_add_static_hint // i18n-keep: uci value
                        else -> R.string.wan_add_dhcp_hint
                    },
                ),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        chosen?.let { socket ->
            Column(Modifier.padding(top = 14.dp)) {
                FieldLabel(stringResource(R.string.wan_label_changes))
                store.wiredUplinkPreview(socket, proto).forEach { line ->
                    Text(
                        stringResource(R.string.wan_add_preview_line, line.resolve()),
                        style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (chosen != null && store.uplinkBlock(chosen) == null) {
            PrimaryButton(stringResource(R.string.wan_add_stage, name, chosen.label.resolve())) { onCreate(chosen, proto) }
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(if (chosen != null) R.string.wan_add_blocked else R.string.wan_add_pick),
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
    }
}

@Composable
private fun WanReviewSheet(store: WanStore?, onApply: () -> Unit, onRevertAll: () -> Unit) {
    if (store == null) return
    val problems = store.problems()
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.wan_review_title), style = sans(16f, 650))
            FlexSpacer()
            Text(pluralStringResource(R.plurals.common_review_ops, store.ops().size, store.ops().size), style = mono(10.5f, 500, Wrt.TextDim))
        }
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
        // The rollback is the whole reason this screen can offer the change at all.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .border(1.dp, Wrt.AccentInk.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
                .background(Wrt.Accent.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
                .padding(horizontal = 13.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(WrtIcons.Shield, null, Modifier.padding(top = 1.dp).size(16.dp), tint = Wrt.AccentInk)
            Text(
                stringResource(
                    R.string.wan_review_rollback,
                    if (store.touchesSwitch()) WanStore.SWITCH_ROLLBACK_SECONDS else WanStore.ROLLBACK_SECONDS,
                ),
                style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
            )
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
        val label = stringResource(if (store.applying) R.string.common_applying else R.string.wan_review_apply)
        if (problems.isEmpty()) {
            PrimaryButton(label, onClick = onApply)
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
            Text(stringResource(R.string.common_discard_all), style = sans(13f, 600, Wrt.Red))
        }
        Text(
            stringResource(R.string.wan_review_nothing_runs),
            style = sans(10.5f, 400, Wrt.TextDim),
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
    }
}
