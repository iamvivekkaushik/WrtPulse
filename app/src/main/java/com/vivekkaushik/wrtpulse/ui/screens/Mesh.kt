package com.vivekkaushik.wrtpulse.ui.screens

import androidx.activity.compose.BackHandler
import com.vivekkaushik.wrtpulse.ui.HoldButton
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.BackupStore
import com.vivekkaushik.wrtpulse.data.backupFailed
import com.vivekkaushik.wrtpulse.data.JoinOutcome
import com.vivekkaushik.wrtpulse.data.JoinStep
import com.vivekkaushik.wrtpulse.data.MeshJoin
import com.vivekkaushik.wrtpulse.data.MeshStore
import com.vivekkaushik.wrtpulse.data.NodeSync
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.ops.Backhaul
import com.vivekkaushik.wrtpulse.ops.MeshOps
import com.vivekkaushik.wrtpulse.ops.WpadSwap
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.LiveRefresh
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Everything the mesh screens need from the app: the stores for the router in hand, the saved
 * rows, and the writes only the app can make. Bundled so the Network tab's signature does
 * not grow by nine parameters.
 */
class MeshHooks(
    val store: MeshStore?,
    val backup: BackupStore?,
    val saved: List<RouterEntity>,
    /** The connected router's own saved row. */
    val current: RouterEntity?,
    /** A join of the connected router to [primary], or null when the primary's profile cannot be read. */
    val newJoin: (primary: RouterEntity) -> MeshJoin?,
    val persist: suspend (JoinOutcome) -> Unit,
    /** The join finished: reconnect to the node at its new address. */
    val onJoined: (RouterEntity) -> Unit,
    /** The node restored its pre-mesh config and is rebooting; [lanAddress] is where it comes back. */
    val onLeft: (lanAddress: String?) -> Unit,
    val onOpenRouter: (RouterEntity) -> Unit,
    /** Add-a-node guide: connect to a saved router and open the join for this primary there. */
    val onConnectToJoin: (node: RouterEntity, primary: RouterEntity) -> Unit = { _, _ -> },
    /** Add-a-node guide: onboard a new router, then open the join for this primary there. */
    val onAddRouterToJoin: (primary: RouterEntity) -> Unit = {},
    /** Set once the app has connected to a router that should join this primary straight away. */
    val pendingJoin: RouterEntity? = null,
    val consumePendingJoin: () -> Unit = {},
    /**
     * Reads the primary live and returns its current profile, or null when it cannot be
     * reached from where the phone is. Through the node's WAN cable it usually can.
     */
    val refreshProfile: suspend (primary: RouterEntity) -> com.vivekkaushik.wrtpulse.ops.MeshProfile? = { null },
    /** Attaches a mesh peer's MAC to a saved node that has none, so the peer list can name it. */
    val adoptPeer: suspend (node: RouterEntity, mac: String) -> Unit = { _, _ -> },
    /** A short session to a node on its saved credentials, or null when it has none. Closed by the caller. */
    val openNode: suspend (RouterEntity) -> com.vivekkaushik.wrtpulse.net.RouterSession? = { null },
    /** A cable-only setup from this primary's side, or null when not connected. */
    val newSetup: () -> com.vivekkaushik.wrtpulse.data.NodeSetup? = { null },
    /** The join of a router reached through [newSetup]'s hop, once it has answered. */
    val newJoinVia: (com.vivekkaushik.wrtpulse.data.NodeSetup) -> MeshJoin? = { null },
    /** Writes the saved row for a router that had none before the join — created on the way. */
    val persistVia: suspend (setup: com.vivekkaushik.wrtpulse.data.NodeSetup, join: MeshJoin, outcome: JoinOutcome) -> Unit = { _, _, _ -> },
    /** Records that the connected router is a node of [primary] — its config already says so. */
    val markNode: suspend (node: RouterEntity, primary: RouterEntity, backhaul: Backhaul, meshMac: String?) -> Unit = { _, _, _, _ -> },
)

// ---------------------------------------------------------------------------
// The Mesh page
// ---------------------------------------------------------------------------

/** Which of the "for every node" rows is open as a sheet. */
private enum class MeshSheet { Handoff, Link, Extras }

/** True inside a bottom sheet: [MeshCard] then draws as a sheet section, not a boxed card. */
private val LocalInSheet = compositionLocalOf { false }

@Composable
fun MeshScreen(
    hooks: MeshHooks,
    latencyMs: Int?,
    routerName: String,
    onBack: () -> Unit,
    onJoin: (RouterEntity) -> Unit,
    onLeave: () -> Unit,
    onAddNode: () -> Unit = {},
) {
    val store = hooks.store
    val current = hooks.current
    val nodes = hooks.saved.filter { store != null && it.meshPrimary == store.identity }
    LaunchedEffect(store, nodes) { store?.nodeEntities = nodes }
    LiveRefresh(store, MESH_REFRESH_MS)
    // A node the app joined but never got the MAC of — the join was closed early, or its last
    // step failed — is claimed by the one unclaimed peer, when there is exactly one of each.
    // Once the nodes have answered a ping, ask each what Wi-Fi it carries.
    val onlineNodes = store?.nodes()?.filter { it.online }?.map { it.entity.identity }.orEmpty()
    LaunchedEffect(store, onlineNodes) {
        if (store != null && onlineNodes.isNotEmpty()) store.checkNodes(hooks.openNode)
    }
    val strays = store?.strayPeers().orEmpty()
    LaunchedEffect(strays.map { it.mac }, nodes) {
        val unnamed = nodes.filter { it.meshMac == null && it.meshBackhaul == Backhaul.Wireless.uci }
        if (strays.size == 1 && unnamed.size == 1) hooks.adoptPeer(unnamed.single(), strays.single().mac)
    }
    // The check logs into each node and reads its mesh point's MAC; a record that differs is stale
    // (mac80211 re-deals interface MACs when interfaces are added) and is brought up to date.
    val liveMacs = store?.liveMeshMacs?.toMap().orEmpty()
    LaunchedEffect(liveMacs, nodes) {
        nodes.forEach { n -> liveMacs[n.identity]?.let { live -> if (live != n.meshMac) hooks.adoptPeer(n, live) } }
    }
    var sheet by remember { mutableStateOf<MeshSheet?>(null) }
    // Kept through the sheet's exit animation, so it does not slide away empty.
    var shown by remember { mutableStateOf(MeshSheet.Handoff) }
    sheet?.let { shown = it }
    val asNode = current?.isMeshNode == true || (store != null && store.loaded && store.configuredAsNode && current != null)
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
            FormTopBar(stringResource(R.string.mesh_title), onBack) {
                latencyMs?.let { MonoTag(stringResource(R.string.common_latency_ms, it), size = 10f) }
                MonoTag(routerName, size = 10.5f)
            }
            PullToRefresh(Modifier.weight(1f), enabled = store != null, onRefresh = { store?.takeIf { !it.applying && !it.refreshPaused }?.load() }) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    when {
                        store == null -> Text(stringResource(R.string.mesh_not_connected), style = sans(12f, 400, Wrt.TextDim))
                        current?.isMeshNode == true -> NodeView(hooks, store, current, onLeave)
                        // The router says it is a node and the phone has no record of it: offer
                        // to write the record, not to join again.
                        store.loaded && store.configuredAsNode && current != null -> NodeRecoveryCard(hooks, store, current)
                        else -> PrimaryView(store, hooks, nodes, onJoin, openSheet = { sheet = it })
                    }
                }
            }
            if (store != null && !asNode) {
                Column(Modifier.fillMaxWidth().background(Wrt.BgScreen)) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderRow))
                    PrimaryButton(stringResource(R.string.mesh_add_node), Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 12.dp), onClick = onAddNode)
                }
            }
        }
        SheetHost(visible = sheet != null, onDismiss = { sheet = null }) {
            if (store != null) CompositionLocalProvider(LocalInSheet provides true) {
                Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 18.dp)) {
                    when (shown) {
                        MeshSheet.Handoff -> RoamingCard(store)
                        MeshSheet.Link -> MeshLinkCard(store)
                        MeshSheet.Extras -> ExtrasCard(store)
                    }
                }
            }
        }
    }
}

/** The page on a primary — or a router that could become one: the live map first, then what needs a tap. */
@Composable
private fun PrimaryView(
    store: MeshStore,
    hooks: MeshHooks,
    nodes: List<RouterEntity>,
    onJoin: (RouterEntity) -> Unit,
    openSheet: (MeshSheet) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val meshNodes = store.nodes()
    val strays = store.strayPeers()
    val total = meshNodes.size + strays.size
    val offline = meshNodes.filter { !it.online }
    val stale = meshNodes.filter { store.nodeSync[it.entity.identity] is NodeSync.OutOfDate }
    val unread = meshNodes.filter { store.nodeSync[it.entity.identity] is NodeSync.Unreachable }
    fun syncOf(n: com.vivekkaushik.wrtpulse.data.MeshNode) = when (store.nodeSync[n.entity.identity]) {
        is NodeSync.InSync -> TopoSync.Ok
        is NodeSync.OutOfDate -> TopoSync.Stale
        else -> TopoSync.Unknown
    }
    val topo = meshNodes.map { n ->
        TopoNode(n.entity.name, n.entity.meshBackhaul != Backhaul.Wireless.uci, n.online, n.signalDbm, syncOf(n))
    } + strays.map { p -> TopoNode(stringResource(R.string.mesh_topo_peer), wired = false, online = p.established, signalDbm = p.signalDbm, sync = TopoSync.Unknown) }

    val aps = store.lanAps
    val handoff = when {
        !store.loaded -> "…" to Wrt.TextDim
        aps.isEmpty() -> stringResource(R.string.mesh_handoff_no_ssid) to Wrt.Amber
        store.roamingOn && store.staleDomains.isNotEmpty() -> stringResource(R.string.mesh_handoff_needs_repair) to Wrt.Amber
        store.roamingOn -> pluralStringResource(R.plurals.mesh_handoff_on, aps.size, aps.size) to Wrt.Green
        store.roamingImpossible -> stringResource(R.string.mesh_handoff_needs_password) to Wrt.Amber
        else -> stringResource(R.string.mesh_state_off) to Wrt.TextDim
    }
    val radio = store.meshRadio
    val link = when {
        !store.loaded -> "…" to Wrt.TextDim
        store.swapping -> stringResource(R.string.mesh_link_installing) to Wrt.AccentInk
        !store.meshCapable -> stringResource(R.string.mesh_link_needs_package) to Wrt.Amber
        store.meshIface == null -> stringResource(R.string.mesh_state_off) to Wrt.TextDim
        store.meshUp -> (
            radio?.let { stringResource(R.string.mesh_link_up_on, it.band, it.channel) } ?: stringResource(R.string.mesh_link_up)
            ) to Wrt.Green
        else -> stringResource(R.string.mesh_link_configured) to Wrt.Amber
    }
    val extras = store.profile?.extras.orEmpty()
    val trunk = when {
        !store.loaded -> "…" to Wrt.TextDim
        extras.isEmpty() -> stringResource(R.string.mesh_trunk_none) to Wrt.TextDim
        store.trunksReady -> stringResource(R.string.mesh_trunk_ready, extras.size) to Wrt.Green
        else -> stringResource(R.string.mesh_trunk_missing, extras.size) to Wrt.Amber
    }
    val names = { list: List<com.vivekkaushik.wrtpulse.data.MeshNode> -> list.joinToString(", ") { it.entity.name } }
    val summaryBits = listOf(
        stringResource(if (store.roamingOn) R.string.mesh_summary_handoff_on else R.string.mesh_summary_handoff_off),
        stringResource(
            when {
                store.meshUp -> R.string.mesh_summary_link_up
                store.meshIface != null -> R.string.mesh_summary_link_down
                else -> R.string.mesh_summary_link_off
            },
        ),
    )
    val (headline, line, tone, pulse) = when {
        !store.loaded && store.error == null ->
            HeroState(stringResource(R.string.mesh_title), stringResource(R.string.mesh_hero_reading), Wrt.TextDim, true)
        store.error != null -> HeroState(stringResource(R.string.mesh_hero_error), store.error!!.resolve(), Wrt.Red, false)
        total == 0 -> HeroState(stringResource(R.string.mesh_hero_alone), summaryBits.joinToString(" · "), Wrt.TextDim, false)
        store.pushing -> HeroState(
            pluralStringResource(R.plurals.mesh_hero_pushing, meshNodes.size, meshNodes.size),
            stringResource(R.string.mesh_hero_pushing_line), Wrt.AccentInk, true,
        )
        offline.isNotEmpty() -> HeroState(
            pluralStringResource(R.plurals.mesh_hero_offline, total, offline.size, total),
            offline.map { n ->
                stringResource(
                    R.string.mesh_hero_offline_node,
                    n.entity.name,
                    Backhaul.of(n.entity.meshBackhaul)?.let { stringResource(it.inline) } ?: stringResource(R.string.mesh_hero_node_fallback),
                )
            }.joinToString(" · "),
            Wrt.Red, false,
        )
        stale.isNotEmpty() -> HeroState(
            pluralStringResource(R.plurals.mesh_hero_stale, total, total, stale.size),
            (summaryBits + (store.nodeSync[stale.first().entity.identity] as NodeSync.OutOfDate).summary.resolve()).joinToString(" · "),
            Wrt.Amber, false,
        )
        store.syncing -> HeroState(
            pluralStringResource(R.plurals.mesh_hero_up, total, total),
            (summaryBits + stringResource(R.string.mesh_hero_checking)).joinToString(" · "), Wrt.Green, true,
        )
        unread.isNotEmpty() || meshNodes.any { store.nodeSync[it.entity.identity] !is NodeSync.InSync } ->
            HeroState(pluralStringResource(R.plurals.mesh_hero_up, total, total), summaryBits.joinToString(" · "), Wrt.Green, true)
        else -> HeroState(
            pluralStringResource(R.plurals.mesh_hero_in_sync, total, total),
            (summaryBits + stringResource(R.string.mesh_hero_wifi_in_sync)).joinToString(" · "), Wrt.Green, true,
        )
    }
    Hero(
        height = if (total > 1) 160.dp else 140.dp,
        headline = headline, line = line, tone = tone, pulse = pulse,
    ) {
        MeshTopology(
            hooks.current?.name ?: stringResource(R.string.mesh_this_router), topo, store.pushing,
            height = if (total > 1) 160.dp else 140.dp,
        )
    }

    // One thing that needs a tap, the most urgent first; nothing while a push is running.
    val held = store.heldSetupPort
    val ready = store.roamingOn || store.meshIface != null
    if (store.loaded && !store.pushing) when {
        held != null -> Attention(
            stringResource(R.string.mesh_held_title),
            stringResource(
                R.string.mesh_held_body,
                if (held.startsWith("sw:")) stringResource(R.string.mesh_held_port, held.removePrefix("sw:")) else held, // i18n-keep: the app's id for a switch port
            ),
            stringResource(R.string.mesh_held_release), note = store.setupNotice?.resolve(),
        ) { scope.launch { store.releaseSetupPort() } }
        offline.isNotEmpty() -> {
            val wireless = offline.any { it.entity.meshBackhaul == Backhaul.Wireless.uci }
            val one = offline.size == 1
            Attention(
                if (one) stringResource(R.string.mesh_offline_title_one, offline.single().entity.name)
                else stringResource(R.string.mesh_offline_title_many, names(offline)),
                stringResource(
                    when {
                        wireless && one -> R.string.mesh_offline_body_wireless_one
                        wireless -> R.string.mesh_offline_body_wireless_many
                        one -> R.string.mesh_offline_body_wired_one
                        else -> R.string.mesh_offline_body_wired_many
                    },
                ),
                stringResource(R.string.mesh_check_again),
            ) { scope.launch { store.load(); store.checkNodes(hooks.openNode) } }
        }
        stale.isNotEmpty() -> Attention(
            pluralStringResource(R.plurals.mesh_stale_title, stale.size, names(stale)),
            stringResource(
                R.string.common_sentences_2,
                stale.map {
                    stringResource(R.string.mesh_stale_node, it.entity.name, (store.nodeSync[it.entity.identity] as NodeSync.OutOfDate).summary.resolve())
                }.joinToString(" "),
                stringResource(R.string.mesh_stale_push_note),
            ),
            pluralStringResource(R.plurals.mesh_push_to, stale.size, stale.size),
        ) { if (!store.syncing) scope.launch { store.pushNodes(hooks.openNode, all = true) } }
        store.roamingOn && store.staleDomains.isNotEmpty() -> Attention(
            stringResource(R.string.mesh_drift_title),
            pluralStringResource(R.plurals.mesh_drift_body, store.staleDomains.size, store.staleDomains.joinToString(", ") { it.ssid }),
            stringResource(if (store.applying) R.string.mesh_repairing else R.string.mesh_repair),
        ) { if (!store.applying) scope.launch { store.repairRoaming() } }
        meshNodes.isNotEmpty() && !ready -> Attention(
            stringResource(R.string.mesh_handoff_off_title),
            stringResource(R.string.mesh_handoff_off_body),
            stringResource(R.string.mesh_handoff_turn_on), color = Wrt.AccentInk,
        ) { openSheet(MeshSheet.Handoff) }
    }
    store.syncNotice?.let { NoteLine(it.resolve(), Wrt.AccentInk) }

    val candidates = hooks.saved.filter { it.identity != store.identity && it.meshProfile != null && !it.isMeshNode }
    // A plain router that could become a node gets the join offer; a router already acting
    // as a primary is never offered to join anything.
    if (store.loaded && !store.actsAsPrimary && nodes.isEmpty() && candidates.isNotEmpty()) JoinCard(candidates, onJoin)

    if (total > 0) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.mesh_section_nodes))
            FlexSpacer()
            if (meshNodes.isNotEmpty()) {
                TextButton(stringResource(if (store.pushing) R.string.mesh_pushing else R.string.mesh_push)) { if (!store.syncing) scope.launch { store.pushNodes(hooks.openNode, all = true) } }
                Spacer(Modifier.size(14.dp))
            }
            TextButton(stringResource(if (store.syncing && !store.pushing) R.string.mesh_checking else R.string.mesh_check_again)) { if (!store.syncing) scope.launch { store.checkNodes(hooks.openNode) } }
        }
        RowsCard {
            meshNodes.forEachIndexed { i, node ->
                val sync = store.nodeSync[node.entity.identity]
                val (chip, chipTone) = when {
                    store.pushing && sync is NodeSync.OutOfDate -> stringResource(R.string.mesh_chip_pushing) to Wrt.AccentInk
                    !node.online -> stringResource(R.string.mesh_chip_no_reply) to Wrt.TextDim
                    sync is NodeSync.InSync -> stringResource(R.string.mesh_chip_in_sync) to Wrt.Green
                    sync is NodeSync.OutOfDate -> sync.summary.resolve() to Wrt.Amber
                    sync is NodeSync.Unreachable -> stringResource(R.string.mesh_chip_unread) to Wrt.TextDim
                    store.syncing -> stringResource(R.string.mesh_chip_checking) to Wrt.TextDim
                    else -> stringResource(R.string.mesh_chip_unknown) to Wrt.TextDim
                }
                Row(
                    Modifier.fillMaxWidth().then(if (i > 0) Modifier.rowDivider() else Modifier).clickable { hooks.onOpenRouter(node.entity) }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatusDot(if (node.online) Wrt.Green else Wrt.TextDim, 8.dp, pulse = node.online)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(node.entity.name, style = sans(13f, 600), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(
                                node.entity.host,
                                Backhaul.of(node.entity.meshBackhaul)?.let { stringResource(it.inline) },
                                node.rttMs?.let { stringResource(R.string.common_latency_ms, it.roundToInt()) }
                                    ?: if (node.online) null else stringResource(R.string.mesh_chip_no_reply),
                                node.signalDbm?.let { "$it dBm" }, // i18n-keep: the unit
                            ).joinToString(" · "),
                            style = mono(11f, 400, Wrt.TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Chip(chip, chipTone)
                    Icon(WrtIcons.ChevronRight, null, Modifier.size(16.dp), tint = Wrt.TextDim)
                }
            }
            // Peers the mesh point sees that no saved row claims are nodes too — joined by hand,
            // or by this app on a phone that is gone. Listed, not hidden.
            val unnamed = nodes.filter { it.meshMac == null && it.meshBackhaul == Backhaul.Wireless.uci }
            strays.forEachIndexed { i, peer ->
                Row(
                    Modifier.fillMaxWidth().then(if (i > 0 || meshNodes.isNotEmpty()) Modifier.rowDivider() else Modifier).padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.size(8.dp).border(1.dp, if (peer.established) Wrt.Green else Wrt.Amber, RoundedCornerShape(50)))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(peer.mac, style = mono(11f, 400, Wrt.TextSecondary))
                        Text(
                            listOfNotNull(
                                stringResource(R.string.mesh_peer_label),
                                peer.signalDbm?.let { "$it dBm" }, // i18n-keep: the unit
                                stringResource(if (peer.established) R.string.mesh_peer_not_added else R.string.mesh_peer_linking),
                            ).joinToString(" · "),
                            style = mono(10f, 400, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (unnamed.size == 1) {
                        GhostButton(stringResource(R.string.mesh_adopt), Modifier.width(72.dp), border = Wrt.AccentInk.copy(alpha = 0.5f), textColor = Wrt.AccentInk) {
                            scope.launch { hooks.adoptPeer(unnamed.single(), peer.mac) }
                        }
                    }
                }
            }
        }
        if (strays.isNotEmpty() && nodes.none { it.meshMac == null && it.meshBackhaul == Backhaul.Wireless.uci }) {
            Text(stringResource(R.string.mesh_peer_note), style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(horizontal = 2.dp))
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(stringResource(R.string.mesh_section_every_node), Modifier.padding(horizontal = 2.dp))
        RowsCard {
            SettingRow(stringResource(R.string.mesh_row_handoff), handoff.first, handoff.second) { openSheet(MeshSheet.Handoff) }
            SettingRow(stringResource(R.string.mesh_row_link), link.first, link.second, pulse = store.swapping, divider = true) { openSheet(MeshSheet.Link) }
            SettingRow(stringResource(R.string.mesh_row_extras), trunk.first, trunk.second, divider = true) { openSheet(MeshSheet.Extras) }
        }
        Text(
            stringResource(R.string.mesh_every_node_note),
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

private data class HeroState(val headline: String, val line: String, val tone: Color, val pulse: Boolean)

/** The map in its well, then the one line that says whether the mesh is fine. */
@Composable
private fun Hero(height: Dp, headline: String, line: String, tone: Color, pulse: Boolean, topology: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(14.dp)).background(Wrt.BgDeep)) { topology() }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(headline, style = sans(22f, 650, lineHeight = 28.sp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusDot(tone, 8.dp, pulse = pulse, periodMs = 1600)
                Text(line, style = mono(11f, 500, tone), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The amber card: one title, one line of why, one button. Appears only when something needs a tap. */
@Composable
private fun Attention(title: String, body: String, label: String, color: Color = Wrt.Amber, note: String? = null, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, color, RoundedCornerShape(14.dp))
            .background(Wrt.BgCard, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = sans(13.5f, 650))
        Text(body, style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp))
        note?.let { Text(it, style = sans(11f, 400, Wrt.Amber, lineHeight = 16.sp)) }
        PrimaryButton(label, color = Wrt.fillOf(color), onClick = onClick)
    }
}

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), style = mono(10f, 500, Wrt.TextDim, letterSpacing = 1.sp), modifier = modifier)
}

@Composable
private fun TextButton(text: String, onClick: () -> Unit) {
    Text(text, style = sans(11f, 500, Wrt.AccentInk), modifier = Modifier.clickable(onClick = onClick))
}

@Composable
private fun Chip(text: String, tone: Color) {
    Box(
        Modifier
            .border(1.dp, if (tone == Wrt.TextDim) Wrt.BorderCard else tone.copy(alpha = 0.4f), RoundedCornerShape(50))
            .padding(horizontal = 7.dp, vertical = 3.dp)
            .widthIn(max = 120.dp),
    ) { Text(text, style = mono(10f, 500, tone), maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

/** A bordered card whose children are full-width rows separated by hairlines. */
@Composable
private fun RowsCard(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(14.dp))
            .background(Wrt.BgCard, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp),
    ) { content() }
}

/** A hairline along the top edge, between rows of a [RowsCard]. */
private fun Modifier.rowDivider(): Modifier = drawBehind {
    drawLine(Wrt.BorderRow, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
}

/** One "for every node" row: a title, its state on the right in mono, a chevron. */
@Composable
private fun SettingRow(title: String, value: String, tone: Color, pulse: Boolean = false, divider: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().then(if (divider) Modifier.rowDivider() else Modifier).clickable(onClick = onClick).height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = sans(13f, 400), maxLines = 1)
        Text(
            value, style = mono(11f, 500, tone), modifier = Modifier.weight(1f).pulsing(pulse),
            textAlign = androidx.compose.ui.text.style.TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Icon(WrtIcons.ChevronRight, null, Modifier.size(16.dp), tint = Wrt.TextDim)
    }
}

/** Breathes the alpha of whatever it is on, for text that stands for something in progress. */
@Composable
private fun Modifier.pulsing(enabled: Boolean): Modifier {
    if (!enabled) return this
    val a by rememberInfiniteTransition(label = "textPulse").animateFloat( // i18n-keep: animation label
        1f, 0.35f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "textPulseA", // i18n-keep: animation label
    )
    return this.alpha(a)
}

private const val MESH_REFRESH_MS = 12_000L

@Composable
private fun MeshCard(title: String, body: String, content: @Composable () -> Unit) {
    if (LocalInSheet.current) {
        // Inside a sheet the sheet is the card: a larger title, the same body, no box.
        Column(Modifier.fillMaxWidth()) {
            Text(title, style = sans(16f, 650))
            Text(body, style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp), modifier = Modifier.padding(top = 8.dp))
            content()
        }
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(14.dp))
            .background(Wrt.BgCard, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Text(title, style = sans(14.5f, 650))
        Text(body, style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp), modifier = Modifier.padding(top = 4.dp))
        content()
    }
}

@Composable
private fun StateLine(text: String, tone: Color) {
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusDot(tone, 7.dp)
        Text(text, style = mono(11f, 600, tone))
    }
}

@Composable
private fun NoteLine(text: String, tone: Color = Wrt.Amber) {
    Text(text, style = sans(11f, 400, tone, lineHeight = 16.sp), modifier = Modifier.padding(top = 6.dp))
}

/** The uci lines behind a button, folded away until asked for. */
@Composable
private fun OpsFold(ops: List<String>) {
    if (ops.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Text(
        pluralStringResource(if (open) R.plurals.mesh_ops_hide else R.plurals.mesh_ops_show, ops.size, ops.size),
        style = mono(10.5f, 600, Wrt.AccentInk),
        modifier = Modifier.padding(top = 10.dp).clickable { open = !open },
    )
    if (open) {
        Column(
            Modifier.fillMaxWidth().padding(top = 6.dp).background(Wrt.BgDeep, RoundedCornerShape(8.dp)).padding(10.dp),
        ) {
            ops.forEach { Text(it, style = mono(9.5f, 500, Wrt.TextSecondary), maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** This page's confirm: full width, spaced from what is above, and held for three seconds. */
@Composable
private fun HoldButtonRow(label: String, holdLabel: String, danger: Boolean = false, enabled: Boolean = true, onConfirm: () -> Unit) {
    HoldButton(label, holdLabel, Modifier.fillMaxWidth().padding(top = 12.dp), danger = danger, enabled = enabled, onConfirm = onConfirm)
}

@Composable
private fun RoamingCard(store: MeshStore) {
    val scope = rememberCoroutineScope()
    MeshCard(
        stringResource(R.string.mesh_row_handoff),
        stringResource(R.string.mesh_handoff_body),
    ) {
        val aps = store.lanAps
        when {
            !store.loaded -> {}
            aps.isEmpty() -> StateLine(stringResource(R.string.mesh_handoff_state_no_ssid), Wrt.Amber)
            store.roamingOn -> StateLine(pluralStringResource(R.plurals.mesh_handoff_state_on, aps.size, aps.size), Wrt.Green)
            store.roamingImpossible -> StateLine(stringResource(R.string.mesh_handoff_state_needs_password), Wrt.Amber)
            else -> StateLine(stringResource(R.string.mesh_state_off), Wrt.TextDim)
        }
        store.roamingNotes().forEach { NoteLine(it.resolve()) }
        if (store.loaded && aps.isNotEmpty()) {
            if (!store.roamingOn && !store.roamingImpossible) {
                OpsFold(store.roamingOps())
                NoteLine(stringResource(R.string.mesh_handoff_note_drop), Wrt.TextDim)
                NoteLine(stringResource(R.string.mesh_handoff_note_rollback), Wrt.TextDim)
                PrimaryButton(stringResource(if (store.applying) R.string.mesh_turning_on else R.string.mesh_handoff_turn_on), Modifier.padding(top = 12.dp)) {
                    if (!store.applying) scope.launch { store.enableRoaming() }
                }
            } else if (store.roamingOn) {
                val stale = store.staleDomains
                if (stale.isNotEmpty()) {
                    NoteLine(pluralStringResource(R.plurals.mesh_handoff_stale, stale.size, stale.joinToString(", ") { it.ssid }), Wrt.Amber)
                    PrimaryButton(stringResource(if (store.applying) R.string.mesh_repairing else R.string.mesh_repair), Modifier.padding(top = 10.dp), color = Wrt.AmberFill) {
                        if (!store.applying) scope.launch { store.repairRoaming() }
                    }
                }
                HoldButtonRow(stringResource(R.string.mesh_handoff_turn_off), stringResource(R.string.mesh_hold_turn_off)) {
                    scope.launch { store.disableRoaming() }
                }
            }
        }
        store.notice?.let { NoteLine(it.resolve(), Wrt.AccentInk) }
        store.error?.let { NoteLine(it.resolve(), Wrt.Red) }
    }
}

@Composable
private fun MeshLinkCard(store: MeshStore) {
    val scope = rememberCoroutineScope()
    MeshCard(stringResource(R.string.mesh_row_link), stringResource(R.string.mesh_link_body)) {
        if (!store.loaded) return@MeshCard
        val radio = store.meshRadio
        val problems = store.meshProblems()
        when {
            store.swapping -> {
                StateLine(stringResource(R.string.mesh_link_state_installing), Wrt.Amber)
                store.swapLog?.let { Text(it, style = mono(9.5f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 6.dp)) }
            }
            !store.meshCapable -> {
                StateLine(stringResource(R.string.mesh_link_state_no_80211s), Wrt.Amber)
                val swap = store.wpadSwap
                if (swap != null) {
                    NoteLine(stringResource(R.string.mesh_link_swap_note, swap.install, swap.remove), Wrt.TextSecondary)
                    store.overlayFreeKb?.let { NoteLine(stringResource(R.string.mesh_overlay_free, it), Wrt.TextDim) }
                }
                problems.forEach { NoteLine(it.resolve(), Wrt.Red) }
                if (swap != null && !store.overlayTooSmall) {
                    HoldButtonRow(stringResource(R.string.mesh_install, swap.install), stringResource(R.string.mesh_hold_install)) {
                        scope.launch { store.swapWpad() }
                    }
                }
            }
            store.meshIface == null -> {
                StateLine(stringResource(R.string.mesh_link_state_off), Wrt.TextDim)
                problems.forEach { NoteLine(it.resolve(), Wrt.Red) }
                if (radio != null && problems.isEmpty()) {
                    val pinned = MeshOps.pinnedChannel(radio, store.operatingChannels[radio.section])
                    NoteLine(
                        stringResource(
                            if (pinned != null) R.string.mesh_link_goes_on_pinned else R.string.mesh_link_goes_on,
                            radio.section, radio.band, pinned?.toString() ?: radio.channel, radio.htmode,
                        ),
                        Wrt.TextSecondary,
                    )
                    OpsFold(store.meshOps())
                    PrimaryButton(stringResource(if (store.applying) R.string.mesh_turning_on else R.string.mesh_link_turn_on), Modifier.padding(top = 12.dp)) {
                        if (!store.applying) scope.launch { store.enableMesh() }
                    }
                }
            }
            else -> {
                val m = store.meshIface!!
                StateLine(
                    if (store.meshUp) stringResource(R.string.mesh_link_state_up, m.meshId, m.device)
                    else stringResource(R.string.mesh_link_state_configured, m.meshId),
                    if (store.meshUp) Wrt.Green else Wrt.Amber,
                )
                val peers = store.peers
                NoteLine(
                    if (peers.isEmpty()) stringResource(R.string.mesh_link_no_peers)
                    else pluralStringResource(
                        R.plurals.mesh_link_peers, peers.size, peers.size,
                        peers.joinToString(" · ") { p -> (p.signalDbm?.let { "$it dBm" } ?: "—") }, // i18n-keep: the unit
                    ),
                    Wrt.TextSecondary,
                )
                HoldButtonRow(stringResource(R.string.mesh_link_turn_off), stringResource(R.string.mesh_hold_link_off), danger = true) {
                    scope.launch { store.disableMesh() }
                }
            }
        }
    }
}

/** Guest and IoT on the nodes: what would be mirrored, and whether the backhaul carries it yet. */
@Composable
private fun ExtrasCard(store: MeshStore) {
    val scope = rememberCoroutineScope()
    val extras = store.profile?.extras.orEmpty()
    if (!store.loaded) return
    if (extras.isEmpty()) {
        MeshCard(stringResource(R.string.mesh_row_extras), stringResource(R.string.mesh_extras_body_none)) {}
        return
    }
    MeshCard(stringResource(R.string.mesh_row_extras), stringResource(R.string.mesh_extras_body)) {
        extras.forEach { x ->
            val names = x.ssids.map { it.ssid }.distinct().joinToString(", ")
            Text(
                "${x.name}  ·  $names  ·  vlan ${x.vid}", // i18n-keep: the network's name, its SSIDs and its VLAN id
                style = mono(10.5f, 500, Wrt.TextSecondary), modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (store.trunksReady) {
            StateLine(stringResource(R.string.mesh_extras_trunk_ready), Wrt.Green)
        } else {
            StateLine(stringResource(R.string.mesh_extras_trunk_missing), Wrt.Amber)
            NoteLine(stringResource(R.string.mesh_extras_note), Wrt.TextDim)
            GhostButton(stringResource(if (store.applying) R.string.mesh_setting_up else R.string.mesh_extras_set_up), Modifier.padding(top = 10.dp)) {
                if (!store.applying) scope.launch { store.ensureTrunks() }
            }
        }
    }
}

@Composable
private fun JoinCard(candidates: List<RouterEntity>, onJoin: (RouterEntity) -> Unit) {
    MeshCard(stringResource(R.string.mesh_join_card_title), stringResource(R.string.mesh_join_card_body)) {
        candidates.forEach { primary ->
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(primary.name, style = sans(13f, 600), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(primary.host, style = mono(10.5f, 500, Wrt.TextDim))
                }
            }
            PrimaryButton(stringResource(R.string.mesh_join_named, primary.name), Modifier.padding(top = 8.dp)) { onJoin(primary) }
        }
    }
}

@Composable
private fun NodeRecoveryCard(hooks: MeshHooks, store: MeshStore, entity: RouterEntity) {
    val scope = rememberCoroutineScope()
    val gateway = store.nodeGateway
    val primary = hooks.saved.firstOrNull { it.identity != entity.identity && it.host == gateway }
        ?: hooks.saved.firstOrNull { it.identity != entity.identity && it.meshProfile != null && !it.isMeshNode }
    var busy by remember { mutableStateOf(false) }
    val body = stringResource(
        if (store.meshIface != null) R.string.mesh_recovery_body_mesh else R.string.mesh_recovery_body,
        gateway.orEmpty(),
    )
    MeshCard(
        stringResource(R.string.mesh_recovery_title),
        if (store.onRouterSnapshot) stringResource(R.string.common_sentences_2, body, stringResource(R.string.mesh_recovery_snapshot)) else body,
    ) {
        if (primary == null) {
            NoteLine(stringResource(R.string.mesh_recovery_no_primary, gateway.orEmpty()), Wrt.Amber)
        } else {
            NoteLine(
                stringResource(R.string.mesh_recovery_note, primary.name, primary.host, stringResource(store.nodeBackhaul.inline)),
                Wrt.TextSecondary,
            )
            PrimaryButton(
                if (busy) stringResource(R.string.mesh_recording) else stringResource(R.string.mesh_recovery_mark, primary.name),
                Modifier.padding(top = 12.dp)) {
                if (!busy) scope.launch {
                    busy = true
                    hooks.markNode(entity, primary, store.nodeBackhaul, store.ownMeshMac)
                    busy = false
                }
            }
        }
    }
}

@Composable
private fun NodeView(hooks: MeshHooks, store: MeshStore, entity: RouterEntity, onLeave: () -> Unit) {
    val primary = hooks.saved.firstOrNull { it.identity == entity.meshPrimary }
    val primaryName = primary?.name ?: stringResource(R.string.mesh_its_primary)
    val wired = entity.meshBackhaul != Backhaul.Wireless.uci
    val peer = store.peers.firstOrNull()
    val linkUp = wired || store.meshUp && peer?.established == true
    val ssids = store.networks.filter { it.mode == "ap" && !it.disabled }.map { it.ssid }.distinct() // i18n-keep: uci mode
    Hero(
        height = 120.dp,
        headline = stringResource(R.string.mesh_node_of, primaryName),
        line = listOfNotNull(
            entity.host,
            stringResource(R.string.mesh_backhaul_line, stringResource((Backhaul.of(entity.meshBackhaul) ?: Backhaul.Wired).inline)),
            if (!wired) {
                if (linkUp) peer?.signalDbm?.let { "$it dBm" } // i18n-keep: the unit
                else stringResource(R.string.mesh_link_down)
            } else null,
        ).joinToString(" · "),
        tone = if (linkUp) Wrt.Green else Wrt.Amber,
        pulse = linkUp,
    ) {
        MeshTopology(
            primaryName,
            listOf(TopoNode(entity.name, wired, linkUp, peer?.signalDbm, if (store.loaded) TopoSync.Ok else TopoSync.Unknown)),
            pushing = false, height = 120.dp,
        )
    }
    RowsCard {
        Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.mesh_node_copied_from, primaryName), style = sans(13f, 400), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (!store.loaded) "…" else pluralStringResource(R.plurals.mesh_ssid_count, ssids.size, ssids.size),
                style = mono(11f, 500, if (ssids.isEmpty() && store.loaded) Wrt.Amber else Wrt.Green),
            )
        }
        if (primary != null) {
            Row(
                Modifier.fillMaxWidth().rowDivider().clickable { hooks.onOpenRouter(primary) }.height(52.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.mesh_open_named, primaryName), style = sans(13f, 400), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(primary.host, style = mono(11f, 500, Wrt.TextSecondary))
                Icon(WrtIcons.ChevronRight, null, Modifier.size(16.dp), tint = Wrt.TextDim)
            }
        }
    }
    Text(
        stringResource(R.string.mesh_node_body, primaryName),
        style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp),
        modifier = Modifier.padding(horizontal = 2.dp),
    )
    // A wireless node whose wpad swap did not run during the join carries the mesh point but
    // cannot bring it up, so it is on the cable only. The swap is offered again from here.
    val finishSwap = if (store.loaded) MeshOps.finishBackhaulSwap(Backhaul.of(entity.meshBackhaul) ?: Backhaul.Wired, store.meshCapable, linkUp, store.wpad) else null
    finishSwap?.let { FinishBackhaulCard(store, it, primaryName) }
    val restorable = entity.meshSnapshot != null || store.onRouterSnapshot
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(if (restorable) R.string.mesh_node_leave_restore else R.string.mesh_node_leave_forget),
            style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp),
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        HoldButtonRow(
            stringResource(if (restorable) R.string.mesh_restore_and_leave else R.string.mesh_forget),
            stringResource(R.string.mesh_hold_leave),
            danger = true,
            onConfirm = onLeave,
        )
    }
}

/**
 * A wireless node stranded on its cable: the mesh point is written, but the wpad build has no
 * 802.11s to run it. Retries the swap that could not finish during the join — the detached form,
 * since the app reaches the node over its own LAN — and the mesh point comes up on the reload.
 */
@Composable
private fun FinishBackhaulCard(store: MeshStore, swap: WpadSwap, primaryName: String) {
    val scope = rememberCoroutineScope()
    val problems = store.meshProblems()
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.Amber, RoundedCornerShape(14.dp))
            .background(Wrt.BgCard, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(stringResource(R.string.mesh_finish_title), style = sans(13.5f, 650))
        Text(
            stringResource(R.string.mesh_finish_body, primaryName, swap.install),
            style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
        )
        if (store.swapping) {
            StateLine(stringResource(R.string.mesh_link_state_installing), Wrt.Amber)
            store.swapLog?.let { Text(it, style = mono(9.5f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 6.dp)) }
        } else {
            NoteLine(stringResource(R.string.mesh_finish_swap_note, swap.install, swap.remove), Wrt.TextSecondary)
            store.overlayFreeKb?.let { NoteLine(stringResource(R.string.mesh_overlay_free, it), Wrt.TextDim) }
            problems.forEach { NoteLine(it.resolve(), Wrt.Red) }
            if (!store.overlayTooSmall) {
                HoldButtonRow(stringResource(R.string.mesh_install, swap.install), stringResource(R.string.mesh_hold_install)) {
                    scope.launch { store.swapWpad() }
                }
            }
        }
        store.notice?.let { NoteLine(it.resolve(), Wrt.AccentInk) }
        store.error?.let { NoteLine(it.resolve(), Wrt.Red) }
    }
}

// ---------------------------------------------------------------------------
// Join wizard
// ---------------------------------------------------------------------------

@Composable
fun JoinMeshScreen(
    join: MeshJoin,
    hooks: MeshHooks,
    persist: suspend (JoinOutcome) -> Unit,
    onBack: () -> Unit,
    onFinished: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var step by remember { mutableIntStateOf(0) }
    val primaryRow = hooks.saved.firstOrNull { it.identity == join.profile.primaryIdentity }
    var refreshing by remember { mutableStateOf(false) }
    // Done: the primary was read live; anything else: it did not answer and the saved copy stands.
    var refreshNote by remember { mutableStateOf<Outcome?>(null) }
    // The stored copy of the primary may predate its mesh link; a live read wins when it works.
    suspend fun refresh(loud: Boolean) {
        val row = primaryRow ?: return
        refreshing = true
        val fresh = hooks.refreshProfile(row)
        refreshing = false
        if (fresh != null) {
            join.profile = fresh
            refreshNote = if (loud) Outcome.done(UiText.res(R.string.mesh_join_read_now, row.name)) else null
        } else if (loud) {
            refreshNote = Outcome.failed(UiText.res(R.string.mesh_join_no_answer, row.name))
        }
    }
    LaunchedEffect(join) {
        if (!join.loaded) join.load()
        if (!join.viaPrimary) refresh(loud = false)
    }
    DisposableEffect(join) { onDispose { CoroutineScope(Dispatchers.IO).launch { join.close() } } }
    val canGoBack = !join.applying && !join.done
    // Through the primary the cable is already in, so the cable step is skipped both ways.
    fun back() {
        when {
            step == 2 && join.viaPrimary -> step = 0
            step > 0 && step < 3 -> step--
            else -> onBack()
        }
    }
    BackHandler(enabled = canGoBack) { back() }
    val stepCount = if (join.viaPrimary) 3 else 4
    val shown = if (join.viaPrimary && step >= 2) step else step + 1

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(
            when {
                !join.viaPrimary -> stringResource(R.string.mesh_join_named, join.profile.primaryName)
                join.name.isBlank() -> stringResource(R.string.mesh_add_node)
                else -> stringResource(R.string.mesh_join_add_named, join.name)
            },
            onBack = { if (canGoBack) back() },
        ) {
            MonoTag(stringResource(R.string.mesh_join_step, minOf(shown, stepCount), stepCount), size = 10f)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (step) {
                0 -> NameStep(join, refreshing, refreshNote, onRefresh = { scope.launch { refresh(loud = true) } }) { step = if (join.viaPrimary) 2 else 1 }
                1 -> CableStep(join, scope) { step = 2 }
                2 -> ReviewStep(join) {
                    step = 3
                    scope.launch { join.apply(persist) }
                }
                else -> ApplyStep(join, onFinished, onBack = { step = 2 })
            }
        }
    }
}

@Composable
private fun NameStep(
    join: MeshJoin,
    refreshing: Boolean,
    refreshNote: Outcome?,
    onRefresh: () -> Unit,
    onNext: () -> Unit,
) {
    MeshCard(
        stringResource(R.string.mesh_join_name_title),
        stringResource(R.string.mesh_join_name_body, join.profile.primaryName),
    ) {
        FieldLabel(stringResource(R.string.mesh_join_field_name))
        FormTextField(join.name, { join.name = it })
        Text(
            stringResource(R.string.mesh_join_hostname, MeshOps.hostnameOf(join.name)),
            style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(12.dp))
        FieldLabel(stringResource(R.string.mesh_join_field_backhaul))
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Backhaul.entries.forEach { b ->
                FilterChip(stringResource(b.label), selected = join.backhaul == b) { join.backhaul = b }
            }
        }
        NoteLine(
            when (join.backhaul) {
                Backhaul.Wired -> stringResource(R.string.mesh_join_wired_note, join.profile.primaryName)
                Backhaul.Wireless -> if (join.profile.wirelessReady) {
                    stringResource(R.string.mesh_join_wireless_note, join.profile.meshId.orEmpty(), join.profile.meshBand.orEmpty())
                } else {
                    stringResource(R.string.mesh_join_no_link, join.profile.primaryName)
                }
            },
            Wrt.TextSecondary,
        )
        join.error?.let { NoteLine(it.resolve(), Wrt.Red) }
        if (!join.loaded && join.error == null) NoteLine(stringResource(R.string.mesh_join_reading_router), Wrt.TextDim)
        val wirelessBlocked = join.backhaul == Backhaul.Wireless && !join.profile.wirelessReady
        if (wirelessBlocked) {
            NoteLine(stringResource(R.string.mesh_join_stale_copy, join.profile.primaryName), Wrt.Amber)
            GhostButton(
                if (refreshing) stringResource(R.string.mesh_reading) else stringResource(R.string.mesh_join_read_again, join.profile.primaryName),
                Modifier.padding(top = 10.dp),
            ) {
                if (!refreshing) onRefresh()
            }
        }
        refreshNote?.let { NoteLine(it.text.resolve(), if (it.ok) Wrt.AccentInk else Wrt.TextDim) }
        val ready = join.loaded && !wirelessBlocked
        PrimaryButton(
            when {
                !join.loaded -> stringResource(R.string.mesh_reading)
                wirelessBlocked -> stringResource(R.string.mesh_join_needs_link, join.profile.primaryName)
                else -> stringResource(R.string.mesh_next)
            },
            Modifier.padding(top = 14.dp),
            color = if (ready) Wrt.Accent else Wrt.BgDeep,
            textColor = if (ready) Wrt.OnAccent else Wrt.TextDim,
        ) { if (ready) onNext() }
    }
}

@Composable
private fun CableStep(join: MeshJoin, scope: CoroutineScope, onNext: () -> Unit) {
    var checking by remember { mutableStateOf(false) }
    MeshCard(
        stringResource(R.string.mesh_cable_title),
        stringResource(
            when {
                join.backhaul == Backhaul.Wired -> R.string.mesh_cable_body_wired
                join.needsSwap -> R.string.mesh_cable_body_swap
                else -> R.string.mesh_cable_body_none
            },
            join.profile.primaryName,
        ),
    ) {
        val link = join.wan
        when {
            join.cabledToPrimary ->
                StateLine(stringResource(R.string.mesh_cable_holds, link?.address.toString(), join.profile.primaryName), Wrt.Green)
            link?.up == true ->
                StateLine(stringResource(R.string.mesh_cable_other_subnet, link.address.toString(), join.profile.primaryName), Wrt.Amber)
            else -> StateLine(stringResource(R.string.mesh_cable_nothing), if (join.cableRequired) Wrt.Amber else Wrt.TextDim)
        }
        GhostButton(stringResource(if (checking) R.string.mesh_checking else R.string.mesh_check_again), Modifier.padding(top = 12.dp)) {
            if (!checking) scope.launch { checking = true; join.load(); checking = false }
        }
        val ready = !join.cableRequired || join.cabledToPrimary
        PrimaryButton(stringResource(if (ready) R.string.mesh_next else R.string.mesh_cable_waiting), Modifier.padding(top = 10.dp), color = if (ready) Wrt.Accent else Wrt.BgDeep, textColor = if (ready) Wrt.OnAccent else Wrt.TextDim) {
            if (ready) onNext()
        }
    }
}

@Composable
private fun ReviewStep(join: MeshJoin, onApply: () -> Unit) {
    val plan = join.plan()
    if (plan == null) { NoteLine(stringResource(R.string.mesh_join_reading_router), Wrt.TextDim); return }
    val p = join.profile
    MeshCard(
        stringResource(R.string.mesh_review_title),
        pluralStringResource(R.plurals.mesh_review_body, MeshOps.ROLLBACK_SECONDS, MeshOps.ROLLBACK_SECONDS),
    ) {
        Column(Modifier.padding(top = 8.dp)) {
            ReviewLine(stringResource(R.string.mesh_review_address), stringResource(R.string.mesh_review_address_value, plan.address, plan.prefix, p.primaryIp))
            ReviewLine(stringResource(R.string.mesh_review_hostname), plan.hostname)
            join.state?.radios?.forEach { r ->
                val ssid = p.ssidFor(r.band)
                if (ssid != null) ReviewLine(
                    r.band,
                    listOfNotNull(
                        ssid.ssid,
                        if (ssid.encryption == "none") stringResource(R.string.mesh_review_open) else ssid.encryption, // i18n-keep: uci value
                        if (MeshOps.roamingCapable(ssid.encryption)) "802.11r/k/v" else "802.11k/v", // i18n-keep: standard names
                        if (r.section == plan.meshRadio) {
                            stringResource(
                                R.string.mesh_review_mesh_point,
                                p.radioFor(r.band)?.channel?.let { stringResource(R.string.mesh_review_channel, it) }
                                    ?: stringResource(R.string.mesh_review_primary_channel),
                            )
                        } else null,
                    ).joinToString(" · "),
                )
            }
            ReviewLine(stringResource(R.string.mesh_review_backhaul), stringResource(plan.backhaul.inline))
            plan.swap?.let { ReviewLine(stringResource(R.string.mesh_review_package), stringResource(R.string.mesh_review_replaces, it.install, it.remove)) }
        }
        plan.notes.forEach { NoteLine(it.resolve(), Wrt.TextSecondary) }
        OpsFold(plan.ops)
    }
    if (plan.problems.isNotEmpty()) {
        MeshCard(stringResource(R.string.mesh_review_not_yet), stringResource(R.string.mesh_review_not_yet_body)) {
            plan.problems.forEach { NoteLine(it.resolve(), Wrt.Red) }
        }
    }
    MeshCard(
        stringResource(R.string.mesh_review_then),
        pluralStringResource(
            R.plurals.mesh_review_then_body, MeshOps.ROLLBACK_SECONDS,
            p.ssids.firstOrNull()?.ssid ?: stringResource(R.string.mesh_review_home_wifi), plan.address, MeshOps.ROLLBACK_SECONDS,
        ),
    ) {
        PrimaryButton(
            stringResource(R.string.mesh_join_named, p.primaryName),
            Modifier.padding(top = 12.dp),
            color = if (plan.problems.isEmpty()) Wrt.Accent else Wrt.BgDeep,
            textColor = if (plan.problems.isEmpty()) Wrt.OnAccent else Wrt.TextDim,
        ) { if (plan.problems.isEmpty()) onApply() }
    }
}

@Composable
private fun ReviewLine(label: String, value: String) {
    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = mono(10f, 600, Wrt.TextDim), modifier = Modifier.padding(top = 1.dp))
        Text(value, style = sans(12f, 500, Wrt.TextPrimary, lineHeight = 17.sp))
    }
}

@Composable
private fun ApplyStep(join: MeshJoin, onFinished: () -> Unit, onBack: () -> Unit) {
    MeshCard(
        stringResource(
            when {
                join.done -> R.string.mesh_apply_joined
                join.rolledBack -> R.string.mesh_apply_rolled_back
                join.error != null -> R.string.mesh_apply_stopped
                else -> R.string.mesh_apply_joining
            },
        ),
        when {
            join.done && join.viaPrimary ->
                stringResource(R.string.mesh_apply_done_named, join.name, join.profile.primaryName, join.newAddress.toString())
            join.done -> stringResource(R.string.mesh_apply_done_this, join.profile.primaryName, join.newAddress.toString())
            join.viaPrimary -> stringResource(R.string.mesh_apply_via_primary, join.profile.primaryName)
            else -> stringResource(R.string.mesh_apply_stay_near, join.profile.primaryName)
        },
    ) {
        Column(Modifier.padding(top = 8.dp)) {
            join.steps.forEach { s ->
                val tone = when (s.state) {
                    JoinStep.State.Done -> Wrt.Green
                    JoinStep.State.Failed -> Wrt.Red
                    JoinStep.State.Running -> Wrt.AccentInk
                    JoinStep.State.Pending -> Wrt.TextDim
                }
                Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.padding(top = 3.dp).size(12.dp).border(1.5.dp, tone, RoundedCornerShape(50)), contentAlignment = Alignment.Center) {
                        if (s.state == JoinStep.State.Done) Icon(WrtIcons.Check, null, Modifier.size(8.dp), tint = tone)
                        if (s.state == JoinStep.State.Failed) Icon(WrtIcons.Close, null, Modifier.size(7.dp), tint = tone)
                        if (s.state == JoinStep.State.Running) StatusDot(tone, 6.dp, pulse = true, periodMs = 1200)
                    }
                    Column {
                        Text(s.label.resolve(), style = sans(12f, 600, if (s.state == JoinStep.State.Pending) Wrt.TextDim else Wrt.TextPrimary))
                        (s.detail?.resolve() ?: s.archiveDetail)?.let { Text(it, style = mono(9.5f, 500, Wrt.TextDim), maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
        join.error?.let { NoteLine(it.resolve(), Wrt.Red) }
        if (!join.applying && !join.done) {
            GhostButton(stringResource(R.string.common_back), Modifier.padding(top = 12.dp), onClick = onBack)
        }
    }
    if (join.done && join.backhaul == Backhaul.Wireless) {
        LaunchedEffect(join) { while (true) { join.checkLink(); delay(5_000) } }
        MeshCard(stringResource(R.string.mesh_unplug_title), stringResource(R.string.mesh_unplug_body, join.profile.primaryName)) {
            val s = join.linkSignalDbm
            when {
                !join.linkChecked -> StateLine(stringResource(R.string.mesh_unplug_checking), Wrt.TextDim)
                s == null -> StateLine(stringResource(R.string.mesh_unplug_no_peer), Wrt.Amber)
                s < -75 -> StateLine(stringResource(R.string.mesh_unplug_weak, s), Wrt.Amber)
                else -> StateLine(stringResource(R.string.mesh_unplug_linked, s), Wrt.Green)
            }
            NoteLine(stringResource(R.string.mesh_unplug_note), Wrt.TextDim)
        }
    }
    if (join.done || join.rolledBack) {
        PrimaryButton(
            stringResource(
                when {
                    join.done && !join.viaPrimary -> R.string.mesh_open_node
                    join.done -> R.string.common_done
                    join.viaPrimary -> R.string.common_back
                    else -> R.string.mesh_back_to_router
                },
            ),
        ) {
            onFinished()
        }
    }
}

// ---------------------------------------------------------------------------
// Leave
// ---------------------------------------------------------------------------

@Composable
fun LeaveMeshScreen(
    backup: BackupStore?,
    store: MeshStore?,
    entity: RouterEntity,
    onBack: () -> Unit,
    onLeft: (lanAddress: String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // The router's own restore, typed; the phone's backup path still speaks BackupStore's
    // Strings (batch 9) and keeps them apart, with the app's one refusal of its own.
    var result by remember { mutableStateOf<Outcome?>(null) }
    var backupResult by remember { mutableStateOf<String?>(null) }
    var missing by remember { mutableStateOf<UiText?>(null) }
    var busy by remember { mutableStateOf(false) }
    var routerRestored by remember { mutableStateOf(false) }
    val snapshotName = entity.meshSnapshot
    // The router's own copy is the one to use: it is there whatever phone this is. The
    // phone's copy is the fallback for a node joined before routers kept one.
    val onRouter = store?.onRouterSnapshot == true
    LaunchedEffect(store) { if (store != null && !store.loaded) store.load() }
    LaunchedEffect(backup, onRouter) {
        if (onRouter || backup == null || snapshotName == null) return@LaunchedEffect
        if (!backup.loaded) backup.load()
        backup.refreshLocal()
        val local = backup.local.firstOrNull { it.file.name == snapshotName }
        if (local != null) backupResult = backup.stageLocal(local)
        else missing = UiText.res(R.string.common_failed, UiText.res(R.string.mesh_leave_not_on_phone, snapshotName))
    }
    val rebooting = routerRestored || backup?.restoring == true
    BackHandler(enabled = !busy && !rebooting) { onBack() }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.mesh_leave_title), onBack = { if (!busy && !rebooting) onBack() })
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val candidate = backup?.candidate
            if (rebooting) {
                val lan = if (routerRestored) store?.onRouterSnapshotLan else candidate?.lanAddress
                MeshCard(stringResource(R.string.mesh_leave_rebooting_title), stringResource(R.string.mesh_leave_rebooting_body)) {
                    lan?.let { NoteLine(stringResource(R.string.mesh_leave_comes_back_note, it), Wrt.Amber) }
                    PrimaryButton(stringResource(R.string.common_done), Modifier.padding(top = 12.dp)) { onLeft(lan) }
                }
                return@Column
            }
            if (onRouter && store != null) {
                MeshCard(stringResource(R.string.mesh_leave_what_happens), stringResource(R.string.mesh_leave_body_router)) {
                    ReviewLine(stringResource(R.string.mesh_leave_archive), stringResource(R.string.mesh_leave_on_router))
                    store.onRouterSnapshotLan?.let { ReviewLine(stringResource(R.string.mesh_leave_comes_back_at), it) }
                    store.onRouterSnapshotHostname?.let { ReviewLine(stringResource(R.string.mesh_review_hostname), it) }
                    result?.let { NoteLine(it.text.resolve(), if (it.ok) Wrt.TextDim else Wrt.Red) }
                    HoldButtonRow(
                        stringResource(if (busy) R.string.mesh_restoring else R.string.mesh_restore_and_leave),
                        stringResource(R.string.mesh_hold_reboot), danger = true, enabled = !busy,
                    ) {
                        scope.launch {
                            busy = true
                            val out = store.restoreOnRouterSnapshot()
                            if (out.ok) routerRestored = true else result = out
                            busy = false
                        }
                    }
                    if (result?.ok == false) {
                        HoldButtonRow(stringResource(R.string.mesh_forget_anyway), stringResource(R.string.mesh_hold_forget), danger = true) { onLeft(null) }
                    }
                }
                return@Column
            }
            MeshCard(
                stringResource(R.string.mesh_leave_what_happens),
                stringResource(if (snapshotName != null) R.string.mesh_leave_body_phone else R.string.mesh_leave_body_none),
            ) {
                if (snapshotName != null) {
                    ReviewLine(stringResource(R.string.mesh_leave_archive), snapshotName)
                    candidate?.lanAddress?.let { ReviewLine(stringResource(R.string.mesh_leave_comes_back_at), it) }
                    candidate?.hostname?.let { ReviewLine(stringResource(R.string.mesh_review_hostname), it) }
                    missing?.let { NoteLine(it.resolve(), Wrt.Red) }
                    backupResult?.let { NoteLine(it, if (backupFailed(it)) Wrt.Red else Wrt.TextDim) }
                    backup?.progress?.let { NoteLine(it, Wrt.AccentInk) }
                    val ready = candidate != null && !busy && backup != null
                    HoldButtonRow(
                        stringResource(if (busy) R.string.mesh_restoring else R.string.mesh_restore_and_leave),
                        stringResource(R.string.mesh_hold_reboot), danger = true, enabled = ready,
                    ) {
                        scope.launch {
                            busy = true
                            val up = backup!!.upload()
                            backupResult = up
                            if (!backupFailed(up)) backupResult = backup.restore()
                            busy = false
                        }
                    }
                    if (missing != null || backupResult?.let(::backupFailed) == true) {
                        HoldButtonRow(stringResource(R.string.mesh_forget_anyway), stringResource(R.string.mesh_hold_forget), danger = true) { onLeft(null) }
                    }
                } else {
                    HoldButtonRow(stringResource(R.string.mesh_forget), stringResource(R.string.mesh_hold_forget), danger = true) { onLeft(null) }
                }
            }
        }
    }
}
