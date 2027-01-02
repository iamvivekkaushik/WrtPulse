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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.RouteDraft
import com.vivekkaushik.wrtpulse.data.RouteRow
import com.vivekkaushik.wrtpulse.data.RouteStore
import com.vivekkaushik.wrtpulse.data.WanStore
import com.vivekkaushik.wrtpulse.ops.KernelRoute
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.LiveRefresh
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.RevealAction
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.SwipeToReveal
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

private const val ROUTES_REFRESH_MS = 10_000L

private enum class RtTab(@param:StringRes val label: Int) {
    Configured(R.string.routes_tab_configured), Kernel(R.string.routes_tab_kernel)
}

private sealed interface RtRoute {
    data object List : RtRoute
    data class Edit(val draft: RouteDraft) : RtRoute
}

/**
 * Static routes — `config route` / `config route6` over one read, applied with the WAN
 * screen's rollback underneath. The second tab is what the kernel actually holds, kept live.
 */
@Composable
fun RoutesSection(store: RouteStore?, latencyMs: Int, onBack: (() -> Unit)?, onFullScreen: (Boolean) -> Unit) {
    val stack = remember { mutableStateListOf<RtRoute>(RtRoute.List) }
    val route = stack.last()
    fun push(r: RtRoute) = stack.add(r)
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) else onBack?.invoke() }
    androidx.activity.compose.BackHandler(enabled = stack.size > 1) { pop() }
    LaunchedEffect(route) { onFullScreen(route is RtRoute.Edit) }
    LiveRefresh(store, ROUTES_REFRESH_MS)

    when (val r = route) {
        RtRoute.List -> RoutesList(store, latencyMs, onBack = onBack, onEdit = { push(RtRoute.Edit(it)) })
        is RtRoute.Edit -> if (store != null) EditRouteScreen(store, r.draft, onBack = { pop() }) else pop()
    }
}

@Composable
private fun RoutesList(store: RouteStore?, latencyMs: Int, onBack: (() -> Unit)?, onEdit: (RouteDraft) -> Unit) {
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(RtTab.Configured) }
    var reviewOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.routes_title), onBack) {
            Text(
                stringResource(R.string.common_latency_ms, latencyMs),
                style = mono(10.5f, 500, Wrt.TextTertiary),
                modifier = Modifier.border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        if (store == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.routes_no_router), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RtTab.entries.forEach { entry ->
                FilterChip(stringResource(entry.label), tab == entry, size = 11f, padH = 11.dp, padV = 5.dp) { tab = entry }
            }
        }
        PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying && !store.refreshPaused) store.load() }) {
            when (tab) {
                RtTab.Configured -> ConfiguredTab(
                    store,
                    onAdd = { onEdit(store.newDraft()) },
                    // An edit already staged reopens as itself, so a second edit does not stack.
                    onEdit = { row ->
                        onEdit(
                            store.draftFor(row.section)
                                ?: store.newDraft(store.routes.firstOrNull { it.section == row.section })
                        )
                    },
                )
                RtTab.Kernel -> KernelTab(store)
            }
        }
        if (store.pendingCount > 0) {
            FormActionBar(
                pendingCount = store.pendingCount,
                countLabel = stringResource(R.string.routes_unsaved),
                saveLabel = stringResource(R.string.common_review_apply),
                saveEnabled = true,
                onCancel = { store.revert() },
                onSave = { reviewOpen = true },
            )
        }
    }
    SheetHost(visible = reviewOpen, onDismiss = { reviewOpen = false }) {
        RoutesReviewSheet(
            store = store,
            onApply = { scope.launch { if (store!!.apply()) reviewOpen = false } },
            onRevertAll = { store?.revert(); reviewOpen = false },
        )
    }
}

// ---------------------------------------------------------------------------
// Configured routes
// ---------------------------------------------------------------------------

@Composable
private fun ConfiguredTab(store: RouteStore, onAdd: () -> Unit, onEdit: (RouteRow) -> Unit) {
    val rows = store.rows()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (!store.loaded) {
            Text(
                store.error?.resolve() ?: stringResource(R.string.routes_reading),
                style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
            )
        }
        store.notice?.let { NoteCard(it.resolve()) }
        if (rows.isEmpty() && store.loaded) {
            RoutesEmptyCard(stringResource(R.string.routes_empty))
        }
        rows.forEach { row ->
            SwipeToReveal(
                actions = listOf(
                    RevealAction(stringResource(R.string.common_action_edit), WrtIcons.Pencil, Wrt.TextSecondary) { onEdit(row) },
                    RevealAction(
                        stringResource(if (row.deleting) R.string.routes_action_keep else R.string.common_action_delete),
                        WrtIcons.Trash,
                        Wrt.Red,
                    ) { if (row.deleting) store.undoDelete(row.section) else store.removeRoute(row.section) },
                ),
                resetKey = row.section,
                base = Wrt.BgCard,
            ) { modifier ->
                RouteCard(row, modifier) { if (!row.isDraft) store.toggleDisabled(row.section) }
            }
        }
        if (rows.isNotEmpty()) {
            Text(
                stringResource(R.string.routes_swipe_hint),
                style = sans(10.5f, 400, Wrt.TextDim),
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                textAlign = TextAlign.Center,
            )
        }
        RoutesDashedAction(stringResource(R.string.routes_add), onAdd)
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun RouteCard(row: RouteRow, modifier: Modifier, onToggle: () -> Unit) {
    val on = !row.disabled && !row.deleting
    val text = if (on) Wrt.TextPrimary else Wrt.TextSecondary
    val dim = if (on) Wrt.TextTertiary else Wrt.TextDim
    Column(
        modifier
            .fillMaxWidth()
            .border(
                1.dp,
                when {
                    row.deleting -> Wrt.Red.copy(alpha = 0.5f)
                    row.changed -> Wrt.AccentInk.copy(alpha = 0.4f)
                    else -> Wrt.BorderCard
                },
                RoundedCornerShape(13.dp),
            )
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                row.target,
                style = mono(13.5f, 650, text),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (row.ipv6) MonoTag("IPv6", color = dim, size = 8.5f) // i18n-keep: protocol name
            if (row.type != "unicast") MonoTag(row.type, color = Wrt.Amber, size = 8.5f) // i18n-keep: route type, as uci has it
            if (row.isDraft) {
                MonoTag(
                    stringResource(if (row.editing) R.string.common_tag_edited else R.string.common_tag_new),
                    color = Wrt.AccentInk,
                    size = 8.5f,
                )
            }
            if (row.deleting) MonoTag(stringResource(R.string.common_tag_deleting), color = Wrt.Red, size = 8.5f)
            FlexSpacer()
            if (!row.isDraft && !row.deleting) WToggle(!row.disabled, onToggle)
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(WrtIcons.ArrowRight, null, Modifier.size(13.dp), tint = if (on) Wrt.AccentInk else Wrt.BorderInput)
            Text(
                listOfNotNull(
                    if (row.gateway.isNotEmpty()) stringResource(R.string.routes_row_via_on, row.gateway, row.iface)
                    else stringResource(R.string.routes_row_on, row.iface),
                    row.metric.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.routes_row_metric, it) },
                ).joinToString(" · "),
                style = mono(11f, 500, dim),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val live = row.live
            StatusDot(if (live != null) Wrt.Green else Wrt.DotOff, 6.dp)
            Text(
                stringResource(
                    when {
                        live != null -> R.string.routes_status_in_kernel
                        row.isDraft -> R.string.routes_status_after_apply
                        row.disabled -> R.string.routes_status_disabled
                        else -> R.string.routes_status_not_in_kernel
                    }
                ),
                style = mono(9.5f, 500, if (live != null) Wrt.Green else Wrt.TextDim),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Kernel table
// ---------------------------------------------------------------------------

@Composable
private fun KernelTab(store: RouteStore) {
    val rows = store.kernelRows()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(R.string.routes_kernel_intro, (ROUTES_REFRESH_MS / 1000).toInt()),
            style = sans(11f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
            modifier = Modifier.padding(bottom = 4.dp),
        )
        if (rows.isEmpty() && store.loaded) RoutesEmptyCard(stringResource(R.string.routes_kernel_empty))
        var family: Boolean? = null
        rows.forEach { (k, static) ->
            if (family != k.ipv6) {
                family = k.ipv6
                Text(
                    if (k.ipv6) "IPV6" else "IPV4", // i18n-keep-all: protocol names
                    style = mono(9.5f, 600, Wrt.TextDim),
                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                )
            }
            KernelRow(k, static)
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun KernelRow(k: KernelRoute, static: Boolean) {
    val isDefault = k.dst == "0.0.0.0/0" || k.dst == "::/0"
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (static) Wrt.AccentInk.copy(alpha = 0.35f) else Wrt.BorderCard, RoundedCornerShape(11.dp))
            .background(Wrt.BgCard, RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (isDefault) "default" else k.dst, // i18n-keep: iproute2's word for 0.0.0.0/0
                style = mono(12.5f, 650, if (isDefault) Wrt.AccentInk else Wrt.TextPrimary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // Fills, so the metric sits at the edge: a non-filling weight beside a
                // weighted spacer split the slack and left the metric floating on short targets.
                modifier = Modifier.weight(1f),
            )
            if (k.type != "unicast") MonoTag(k.type, color = Wrt.Amber, size = 8.5f) // i18n-keep: route type, as iproute2 prints it
            if (static) MonoTag(stringResource(R.string.routes_tag_static), color = Wrt.AccentInk, size = 8.5f)
            k.metric?.let { Text(stringResource(R.string.routes_row_metric, it.toString()), style = mono(9.5f, 500, Wrt.TextDim)) }
        }
        Text(
            listOfNotNull(
                // iproute2's own keywords, as `ip route show` prints them.
                k.via.takeIf { it.isNotEmpty() }?.let { "via $it" }, // i18n-keep: iproute2 keyword
                k.dev.takeIf { it.isNotEmpty() }?.let { "dev $it" }, // i18n-keep: iproute2 keyword
                k.proto.takeIf { it.isNotEmpty() }?.let { "proto $it" }, // i18n-keep: iproute2 keyword
                k.scope.takeIf { it.isNotEmpty() }?.let { "scope $it" }, // i18n-keep: iproute2 keyword
                k.src.takeIf { it.isNotEmpty() }?.let { "src $it" }, // i18n-keep: iproute2 keyword
            ).joinToString(" · ").ifEmpty { "—" },
            style = mono(10f, 500, Wrt.TextTertiary),
            modifier = Modifier.padding(top = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ---------------------------------------------------------------------------
// Add / edit
// ---------------------------------------------------------------------------

@Composable
private fun EditRouteScreen(store: RouteStore, initial: RouteDraft, onBack: () -> Unit) {
    var draft by remember(initial.id) { mutableStateOf(initial) }
    var attempted by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(initial.mtu.isNotEmpty() || initial.table.isNotEmpty() || initial.type != "unicast" || initial.onlink) } // i18n-keep: route type
    val problem = store.routeProblem(draft)
    val editing = draft.replaces != null
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.routes_title), onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (editing) R.string.routes_edit else R.string.routes_add), style = sans(16f, 650))
                FlexSpacer()
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MaskChip("IPv4", !draft.ipv6) { if (!editing) draft = draft.copy(ipv6 = false) } // i18n-keep: protocol name
                    MaskChip("IPv6", draft.ipv6) { if (!editing) draft = draft.copy(ipv6 = true) } // i18n-keep: protocol name
                }
            }
            if (editing) {
                Text(
                    stringResource(R.string.routes_edit_note, draft.replaces.orEmpty()),
                    style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Column(Modifier.padding(top = 12.dp)) {
                FieldLabel(stringResource(R.string.routes_label_destination))
                FormTextField(draft.target, { draft = draft.copy(target = it.trim()) })
                Text(
                    stringResource(if (draft.ipv6) R.string.routes_hint_target_v6 else R.string.routes_hint_target_v4),
                    style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                    modifier = Modifier.padding(top = 5.dp),
                )
            }
            Column(Modifier.padding(top = 11.dp)) {
                FieldLabel(stringResource(R.string.routes_label_gateway))
                FormTextField(draft.gateway, { draft = draft.copy(gateway = it.trim()) })
                Text(
                    if (draft.type == "unicast") stringResource(R.string.routes_hint_gateway_unicast) // i18n-keep: route type
                    else stringResource(R.string.routes_hint_gateway_type, draft.type),
                    style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                    modifier = Modifier.padding(top = 5.dp),
                )
            }
            Column(Modifier.padding(top = 11.dp)) {
                FieldLabel(stringResource(R.string.routes_label_interface))
                Row(
                    Modifier.padding(top = 6.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    store.interfaces.forEach { name ->
                        val link = store.links.firstOrNull { it.name == name }
                        val detail = link?.let { l -> if (draft.ipv6) l.v6Address.ifEmpty { l.device } else l.cidr.ifEmpty { l.device } }
                        MaskChip(name + (detail?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""), draft.iface == name) {
                            draft = draft.copy(iface = name)
                        }
                    }
                }
                if (store.interfaces.isEmpty()) {
                    Text(stringResource(R.string.routes_no_interfaces), style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 5.dp))
                }
            }
            Column(Modifier.padding(top = 11.dp)) {
                FieldLabel(stringResource(R.string.routes_label_metric))
                FormTextField(draft.metric, { draft = draft.copy(metric = it.filter(Char::isDigit).take(10)) })
                Text(
                    stringResource(R.string.routes_hint_metric),
                    style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                    modifier = Modifier.padding(top = 5.dp),
                )
            }
            Spacer(Modifier.height(11.dp))
            ToggleCard {
                ToggleRow(
                    title = stringResource(R.string.routes_advanced),
                    body = stringResource(R.string.routes_advanced_body),
                    checked = advanced,
                    divider = advanced,
                ) { advanced = !advanced }
                if (advanced) {
                    Column(Modifier.padding(bottom = 12.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.weight(1f)) {
                                FieldLabel(stringResource(R.string.routes_label_mtu))
                                FormTextField(draft.mtu, { draft = draft.copy(mtu = it.filter(Char::isDigit).take(5)) })
                            }
                            Column(Modifier.weight(1f)) {
                                FieldLabel(stringResource(R.string.routes_label_table))
                                FormTextField(draft.table, { draft = draft.copy(table = it.trim()) })
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        FieldLabel(stringResource(R.string.routes_label_type))
                        Row(
                            Modifier.padding(top = 6.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RouteStore.ROUTE_TYPES.forEach { t ->
                                MaskChip(t, draft.type == t) {
                                    draft = draft.copy(type = t, gateway = if (t == "unicast") draft.gateway else "") // i18n-keep: route type
                                }
                            }
                        }
                        Text(
                            stringResource(
                                when (draft.type) {
                                    "unicast" -> R.string.routes_type_unicast // i18n-keep: route type
                                    "blackhole" -> R.string.routes_type_blackhole // i18n-keep: route type
                                    "unreachable" -> R.string.routes_type_unreachable // i18n-keep: route type
                                    "prohibit" -> R.string.routes_type_prohibit // i18n-keep: route type
                                    "throw" -> R.string.routes_type_throw // i18n-keep: route type
                                    else -> R.string.routes_type_other
                                }
                            ),
                            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
                            modifier = Modifier.padding(top = 5.dp),
                        )
                        Spacer(Modifier.height(4.dp))
                        ToggleRow(
                            title = stringResource(R.string.routes_onlink),
                            body = stringResource(R.string.routes_onlink_body),
                            checked = draft.onlink,
                            divider = true,
                        ) { draft = draft.copy(onlink = !draft.onlink) }
                        ToggleRow(
                            title = stringResource(R.string.routes_disabled),
                            body = stringResource(R.string.routes_disabled_body),
                            checked = draft.disabled,
                            divider = false,
                        ) { draft = draft.copy(disabled = !draft.disabled) }
                    }
                }
            }
            if (attempted && problem != null) ProblemCard(problem.resolve(), top = 10.dp)
            Text(
                "$ uci set network.${draft.replaces ?: "wrtpulse_route${if (draft.ipv6) "6" else ""}_${draft.id}"}.target='${draft.target}'", // i18n-keep-all: the command shown
                style = mono(10f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 10.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(13.dp))
            PrimaryButton(stringResource(if (editing) R.string.routes_stage_change else R.string.routes_stage_route)) {
                attempted = true
                if (store.stageRoute(draft) == null) onBack()
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

// ---------------------------------------------------------------------------
// Review
// ---------------------------------------------------------------------------

@Composable
private fun RoutesReviewSheet(store: RouteStore?, onApply: () -> Unit, onRevertAll: () -> Unit) {
    if (store == null) return
    val problems = store.problems()
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.routes_review_title), style = sans(16f, 650))
            FlexSpacer()
            val ops = store.ops().size
            Text(pluralStringResource(R.plurals.common_review_ops, ops, ops), style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            stringResource(R.string.routes_review_intro),
            style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
            modifier = Modifier.padding(top = 4.dp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(12.dp))
                .background(Wrt.BgCode, RoundedCornerShape(12.dp))
                .padding(horizontal = 13.dp, vertical = 12.dp)
                // uci paths are long; a wrapped `+` on its own line reads as a separate change.
                .horizontalScroll(rememberScrollState()),
        ) {
            Text("# network", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp)) // i18n-keep: the uci config's name, as a comment
            store.diffLines().forEach { (line, added) ->
                Text(line, style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
            }
            Text(store.commitLine(), style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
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
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
                .background(Wrt.Accent.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
                .padding(horizontal = 13.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(WrtIcons.Shield, null, Modifier.padding(top = 1.dp).size(16.dp), tint = Wrt.AccentInk)
            Text(
                stringResource(R.string.routes_review_rollback, WanStore.ROLLBACK_SECONDS),
                style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
            )
        }
        problems.forEach { ProblemCard(it.resolve(), top = 10.dp) }
        store.error?.let { Text(it.resolve(), style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp)) }
        Spacer(Modifier.height(14.dp))
        val label = if (store.applying) stringResource(R.string.common_applying)
        else pluralStringResource(R.plurals.common_apply_changes, store.pendingCount, store.pendingCount)
        if (problems.isEmpty() && !store.applying) {
            PrimaryButton(label, onClick = onApply)
        } else {
            Box(
                Modifier.fillMaxWidth().height(46.dp)
                    .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) { Text(label, style = sans(13.5f, 650, Wrt.TextDim)) }
        }
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(onClick = onRevertAll), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.common_discard_all), style = sans(13f, 600, Wrt.TextSecondary))
        }
    }
}

// ---------------------------------------------------------------------------
// Small parts (the firewall's are private to its file)
// ---------------------------------------------------------------------------

@Composable
private fun RoutesEmptyCard(text: String) {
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
private fun RoutesDashedAction(text: String, onClick: () -> Unit) {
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
