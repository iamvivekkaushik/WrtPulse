package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.DnsRecordsStore
import com.vivekkaushik.wrtpulse.data.LanStore
import com.vivekkaushik.wrtpulse.ops.DnsRecord
import com.vivekkaushik.wrtpulse.ops.DnsRecordRow
import com.vivekkaushik.wrtpulse.ops.DnsRecordType
import com.vivekkaushik.wrtpulse.ops.DnsRecords
import com.vivekkaushik.wrtpulse.ops.DnsRecordsState
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.HorizontalHairline
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.RevealAction
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.SwipeToReveal
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.keepInViewWhileTyping
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

/** Network › DNS records: grouped list of `domain`, `cname`, `mxhost`, `srvhost`, and `dnsrr`. */
@Composable
fun DnsRecordsScreen(
    store: DnsRecordsStore?,
    latencyMs: Int,
    onBack: (() -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    var reviewOpen by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<DnsRecordRow?>(null) }

    androidx.activity.compose.BackHandler(enabled = reviewOpen || adding || editing != null) {
        when {
            reviewOpen -> reviewOpen = false
            else -> { adding = false; editing = null }
        }
    }

    LaunchedEffect(store) { if (store != null && !store.loaded) store.load() }

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.dnsrec_title), onBack) {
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
                Text(stringResource(R.string.dnsrec_no_router), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }

        val state = store.state
        val rows = store.rows()
        Box(Modifier.weight(1f)) {
            PullToRefresh(Modifier.fillMaxSize(), onRefresh = { if (!store.applying) store.load() }) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp),
                ) {
                    Spacer(Modifier.height(8.dp))
                    store.outcome?.let { out ->
                        val color = if (out.ok) Wrt.Green else Wrt.Red
                        Row(
                            Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(if (out.ok) WrtIcons.Check else WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(13.dp), tint = color)
                            Text(out.message.resolve(), style = mono(10f, 500, color, lineHeight = 14.sp))
                        }
                    }
                    if (!store.loaded) {
                        Text(
                            store.error?.resolve() ?: stringResource(R.string.dnsrec_reading),
                            style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    } else if (state != null) {
                        store.error?.let {
                            Text(it.resolve(), style = mono(9.5f, 500, Wrt.Red), modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
                        }
                        if (rows.isEmpty()) {
                            EmptyRecordsState(state)
                        } else {
                            val intro = state.localDomain?.let { stringResource(R.string.dnsrec_intro_domain, ".$it") }
                                ?: stringResource(R.string.dnsrec_intro)
                            Text(intro, style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(horizontal = 14.dp))
                            DnsRecordType.entries.forEach { type ->
                                val groupRows = rows.filter { it.record.type == type }
                                if (groupRows.isNotEmpty()) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        SectionLabel(stringResource(type.group), size = 9.5f, tracking = 0.12)
                                        FlexSpacer()
                                        Text("${groupRows.size}", style = mono(10f, 500, Wrt.TextDim))
                                    }
                                    groupRows.forEach { row ->
                                        RecordRow(store, state, row) { editing = row }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(78.dp))
                }
            }
            if (state != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 20.dp)
                        .size(52.dp)
                        .background(Wrt.Accent, RoundedCornerShape(16.dp))
                        .clickable { adding = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(WrtIcons.Plus, stringResource(R.string.dnsrec_cd_add), Modifier.size(22.dp), tint = Wrt.OnAccent)
                }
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

    SheetHost(visible = adding || editing != null, onDismiss = { adding = false; editing = null }) {
        val state = store?.state
        if (store != null && state != null) {
            DnsRecordSheet(
                state = state,
                rows = store.rows(),
                editing = editing,
                onCancel = { adding = false; editing = null },
                onSave = { record ->
                    val row = editing
                    when {
                        row?.section != null -> store.editSaved(row.section, record)
                        row?.draftId != null -> store.updateDraft(row.draftId, record)
                        else -> store.addDraft(record)
                    }
                    adding = false
                    editing = null
                },
            )
        }
    }

    SheetHost(visible = reviewOpen, onDismiss = { reviewOpen = false }) {
        if (store != null) {
            DnsRecordsReviewSheet(
                store = store,
                onApply = {
                    scope.launch { if (store.startApply().await()) reviewOpen = false }
                },
                onRevertAll = { store.revert(); reviewOpen = false },
            )
        }
    }
}

@Composable
private fun EmptyRecordsState(state: DnsRecordsState) {
    val autoNamed = DnsRecords.autoNamedDevices(state).take(3)
    Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                .padding(14.dp),
        ) {
            Text(stringResource(R.string.dnsrec_empty_title), style = sans(14.5f, 650))
            Text(
                stringResource(R.string.dnsrec_empty_body),
                style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (autoNamed.isNotEmpty()) {
            Text(
                stringResource(R.string.dnsrec_empty_auto, autoNamed.joinToString(", ")),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 17.sp),
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

@Composable
private fun RecordRow(
    store: DnsRecordsStore,
    state: DnsRecordsState,
    row: DnsRecordRow,
    onEdit: () -> Unit,
) {
    val r = row.record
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
    val sub = when (r.type) {
        DnsRecordType.HOSTNAME -> {
            val dev = DnsRecords.deviceNameFor(r.ip, state)
            if (dev != null) "→ ${r.ip} · $dev" else "→ ${r.ip}"
        }
        DnsRecordType.CNAME -> "→ ${r.target}"
        DnsRecordType.MX -> if (r.pref.isNotBlank()) stringResource(R.string.dnsrec_sub_prio, r.relay, r.pref) else "→ ${r.relay}"
        DnsRecordType.SRV -> {
            val prio = r.priority.trim()
            val weight = r.weight.trim()
            when {
                prio.isNotEmpty() && weight.isNotEmpty() -> stringResource(R.string.dnsrec_sub_srv_pw, "${r.target}:${r.port}", prio, weight)
                prio.isNotEmpty() -> stringResource(R.string.dnsrec_sub_prio, "${r.target}:${r.port}", prio)
                else -> "→ ${r.target}:${r.port}"
            }
        }
        DnsRecordType.DNSRR -> DnsRecords.rrSummary(r)
    }
    val suffix = if (r.type == DnsRecordType.HOSTNAME && DnsRecords.expandsWithLocal(r.name, state)) ".${state.localDomain}" else ""
    val nameColor = if (row.deleting) Wrt.TextDim else Wrt.TextPrimary

    SwipeToReveal(actions = actions, resetKey = row.key) { modifier ->
        Row(
            modifier
                .fillMaxWidth()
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
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = nameColor)) { append(r.name) }
                            if (suffix.isNotEmpty()) withStyle(SpanStyle(color = Wrt.TextDim)) { append(suffix) }
                        },
                        style = mono(13f, 600, nameColor),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (r.type == DnsRecordType.HOSTNAME && r.ip.contains(':')) MonoTag("IPv6", size = 8.5f) // i18n-keep: standard name
                    if (r.type == DnsRecordType.DNSRR) MonoTag(DnsRecords.rrTag(r.rrnumber), size = 8.5f)
                    when {
                        row.deleting -> MonoTag(stringResource(R.string.common_tag_deleting), Wrt.Red, Wrt.Red.copy(alpha = 0.5f), 8.5f)
                        row.isNew -> MonoTag(stringResource(R.string.common_tag_new), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8.5f)
                        row.changed -> MonoTag(stringResource(R.string.common_tag_edited), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8.5f)
                    }
                }
                if (sub.isNotEmpty()) {
                    Text(
                        sub,
                        style = mono(10.5f, 500, Wrt.TextDim),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
            Icon(WrtIcons.Pencil, null, Modifier.size(15.dp), tint = Wrt.TextTertiary)
        }
    }
    HorizontalHairline(Wrt.BorderRow)
}

// ---------------------------------------------------------------------------
// Add / Edit sheet for all five record types
// ---------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DnsRecordSheet(
    state: DnsRecordsState,
    rows: List<DnsRecordRow>,
    editing: DnsRecordRow?,
    onCancel: () -> Unit,
    onSave: (DnsRecord) -> Unit,
) {
    val start = editing?.record
    var type by remember(editing) { mutableStateOf(start?.type ?: DnsRecordType.HOSTNAME) }
    var name by remember(editing) { mutableStateOf(start?.name.orEmpty()) }
    var ip by remember(editing) { mutableStateOf(start?.ip.orEmpty()) }
    var target by remember(editing) { mutableStateOf(start?.target.orEmpty()) }
    var relay by remember(editing) { mutableStateOf(start?.relay.orEmpty()) }
    var pref by remember(editing) { mutableStateOf(start?.pref.orEmpty()) }
    var port by remember(editing) { mutableStateOf(start?.port.orEmpty()) }
    var priority by remember(editing) { mutableStateOf(start?.priority.orEmpty()) }
    var weight by remember(editing) { mutableStateOf(start?.weight.orEmpty()) }
    var rrnumber by remember(editing) { mutableStateOf(start?.rrnumber?.ifEmpty { "65" } ?: "65") }
    var hexdata by remember(editing) { mutableStateOf(start?.hexdata.orEmpty()) }
    var svcPriority by remember(editing) {
        val parsed = start?.takeIf { it.type == DnsRecordType.DNSRR }?.let { DnsRecords.svcbParse(it.hexdata) }
        mutableStateOf(parsed?.priority?.toString() ?: "1")
    }
    var svcTarget by remember(editing) {
        val parsed = start?.takeIf { it.type == DnsRecordType.DNSRR }?.let { DnsRecords.svcbParse(it.hexdata) }
        mutableStateOf(parsed?.target ?: ".")
    }
    var svcParams by remember(editing) {
        val parsed = start?.takeIf { it.type == DnsRecordType.DNSRR }?.let { DnsRecords.svcbParse(it.hexdata) }
        mutableStateOf(parsed?.params?.joinToString("\n").orEmpty())
    }
    var rawText by remember(editing) {
        val bytes = start?.takeIf { it.type == DnsRecordType.DNSRR }?.let { DnsRecords.hexToBytes(it.hexdata) }
        mutableStateOf(bytes?.let { DnsRecords.bytesToRaw(it) }.orEmpty())
    }
    var picking by remember { mutableStateOf(false) }

    val rrNumInt = rrnumber.trim().toIntOrNull()
    val isSvcb = rrNumInt == DnsRecords.TYPE_HTTPS || rrNumInt == DnsRecords.TYPE_SVCB
    val isTxt = rrNumInt == DnsRecords.TYPE_TXT
    val svcbResult = if (type == DnsRecordType.DNSRR && isSvcb) DnsRecords.svcbBuild(svcPriority, svcTarget, svcParams) else null
    val effectiveHex = if (isSvcb) svcbResult?.getOrNull().orEmpty() else hexdata

    val draft = DnsRecord(
        section = editing?.section.orEmpty(),
        type = type,
        name = name,
        ip = ip,
        target = target,
        relay = relay,
        pref = pref,
        port = port,
        priority = priority,
        weight = weight,
        rrnumber = rrnumber,
        hexdata = effectiveHex,
    )
    val aliasErr = if (type == DnsRecordType.CNAME && name.isNotBlank()) DnsRecords.aliasProblem(draft, editing?.key, rows) else null
    val aliasWarn = if (type == DnsRecordType.CNAME) DnsRecords.aliasWarning(target, rows, state) else null
    val svcbErr = type == DnsRecordType.DNSRR && isSvcb && svcbResult?.isFailure == true
    val problem = if (svcbErr) R.string.dnsrec_err_svcb_invalid else null
    val recordProblem = DnsRecords.recordProblem(draft, editing?.key, rows, state)
    val canSave = problem == null && recordProblem == null
    val dnsrrBlocked = type == DnsRecordType.DNSRR && !state.dnsrrSupported

    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Text(
            stringResource(if (editing == null) R.string.dnsrec_add_title else R.string.dnsrec_edit_title),
            style = sans(16f, 650),
            modifier = Modifier.padding(top = 14.dp),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 14.dp)
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(10.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            DnsRecordType.entries.forEach { t ->
                val selected = type == t
                Box(
                    Modifier
                        .weight(1f)
                        .height(30.dp)
                        .let { if (selected) it.background(Wrt.Accent, RoundedCornerShape(7.dp)) else it }
                        .clickable(enabled = editing == null) { type = t },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(t.chip),
                        style = mono(9f, if (selected) 700 else 500, if (selected) Wrt.OnAccent else Wrt.TextDim),
                        maxLines = 1,
                    )
                }
            }
        }
        Text(
            stringResource(type.description),
            style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
            modifier = Modifier.padding(top = 10.dp),
        )

        when (type) {
            DnsRecordType.HOSTNAME -> {
                val expands = DnsRecords.expandsWithLocal(name.trim(), state)
                Column(Modifier.padding(top = 12.dp)) {
                    FieldLabel(stringResource(R.string.dnsrec_label_hostname))
                    FormTextField(name, { name = it }) {
                        if (expands) Text(".${state.localDomain}", style = mono(12f, 500, Wrt.TextDim))
                        if (DnsRecords.validHost(name)) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                    }
                    SheetHint(
                        if (state.expandHosts && !state.localDomain.isNullOrEmpty()) {
                            stringResource(R.string.dnsrec_hint_host_expand, state.localDomain)
                        } else {
                            stringResource(R.string.dnsrec_hint_host_exact)
                        }
                    )
                }
                Column(Modifier.padding(top = 12.dp)) {
                    FieldLabel(stringResource(R.string.dnsrec_label_ip))
                    FormTextField(ip, { ip = it }) {
                        if (DnsRecords.validIp(ip)) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                    }
                    Row(
                        Modifier.padding(top = 8.dp).clickable { picking = !picking },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(WrtIcons.WiredDevice, null, Modifier.size(12.dp), tint = Wrt.AccentInk)
                        Text(stringResource(R.string.lan_pick_device), style = sans(11.5f, 600, Wrt.AccentInk))
                    }
                    if (picking) ActiveDevicePicker(state, ip) { pickedName, pickedIp ->
                        ip = pickedIp
                        if (name.isBlank() && pickedName.isNotBlank()) name = pickedName
                        picking = false
                    }
                }
            }
            DnsRecordType.CNAME -> {
                val known = DnsRecords.knownHosts(rows, state)
                val resolved = DnsRecords.resolveTarget(target, rows, state)
                Column(Modifier.padding(top = 12.dp)) {
                    FieldLabel(stringResource(R.string.dnsrec_label_alias))
                    ToneTextField(name, { name = it }, if (aliasErr != null) Wrt.Red else null) {
                        if (aliasErr == null && DnsRecords.validHost(name)) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                    }
                    if (aliasErr != null) StatusLine(aliasErr.resolve(), Wrt.Red, warn = true)
                    else SheetHint(stringResource(R.string.dnsrec_hint_alias))
                }
                Column(Modifier.padding(top = 12.dp)) {
                    FieldLabel(stringResource(R.string.dnsrec_label_target))
                    ToneTextField(target, { target = it }, if (aliasWarn != null) Wrt.Amber else null) {
                        if (aliasWarn == null && DnsRecords.validHost(target)) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                    }
                    if (aliasWarn != null) StatusLine(aliasWarn.resolve(), Wrt.Amber, warn = true)
                    if (known.isNotEmpty()) {
                        FlowRow(
                            Modifier.padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            known.take(6).forEach { (host, _) ->
                                FilterChip(host, DnsRecords.normalizeName(target) == host, size = 10.5f, padH = 11.dp, padV = 6.dp) {
                                    target = host
                                }
                            }
                        }
                    }
                    if (resolved != null && aliasWarn == null) {
                        StatusLine(stringResource(R.string.dnsrec_target_is, target.trim(), resolved), Wrt.Green, warn = false)
                    }
                }
            }
            DnsRecordType.MX -> {
                Column(Modifier.padding(top = 12.dp)) {
                    FieldLabel(stringResource(R.string.dnsrec_label_domain))
                    FormTextField(name, { name = it }) {
                        if (DnsRecords.validHost(name)) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                    }
                }
                Column(Modifier.padding(top = 12.dp)) {
                    FieldLabel(stringResource(R.string.dnsrec_label_relay))
                    FormTextField(relay, { relay = it }) {
                        if (DnsRecords.validHost(relay)) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                    }
                    SheetHint(stringResource(R.string.dnsrec_hint_relay))
                }
                Column(Modifier.padding(top = 12.dp)) {
                    FieldLabel(stringResource(R.string.dnsrec_label_priority))
                    FormTextField(pref, { pref = it.filter(Char::isDigit).take(5) })
                    SheetHint(stringResource(R.string.dnsrec_hint_mx_prio))
                }
            }
            DnsRecordType.SRV -> {
                Column(Modifier.padding(top = 12.dp)) {
                    FieldLabel(stringResource(R.string.dnsrec_label_service))
                    FormTextField(name, { name = it }) {
                        if (DnsRecords.validHost(name, allowUnderscore = true)) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                    }
                    SheetHint(stringResource(R.string.dnsrec_hint_srv))
                }
                Column(Modifier.padding(top = 12.dp)) {
                    FieldLabel(stringResource(R.string.dnsrec_label_target))
                    FormTextField(target, { target = it }) {
                        if (DnsRecords.validHost(target)) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                    }
                }
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        FieldLabel(stringResource(R.string.dnsrec_label_port))
                        FormTextField(port, { port = it.filter(Char::isDigit).take(5) })
                    }
                    Column(Modifier.weight(1f)) {
                        FieldLabel(stringResource(R.string.dnsrec_label_priority))
                        FormTextField(priority, { priority = it.filter(Char::isDigit).take(5) })
                    }
                    Column(Modifier.weight(1f)) {
                        FieldLabel(stringResource(R.string.dnsrec_label_weight))
                        FormTextField(weight, { weight = it.filter(Char::isDigit).take(5) })
                    }
                }
                SheetHint(stringResource(R.string.dnsrec_hint_srv_pw))
                if (name.isNotBlank() && target.isNotBlank() && port.isNotBlank()) {
                    CodePreview(DnsRecords.srvPreview(draft))
                }
            }
            DnsRecordType.DNSRR -> {
                if (dnsrrBlocked) {
                    Spacer(Modifier.height(12.dp))
                    NoteCard(stringResource(R.string.dnsrec_old_openwrt, state.releaseVersion))
                } else {
                    Column(Modifier.padding(top = 12.dp)) {
                        FieldLabel(stringResource(R.string.dnsrec_label_name))
                        FormTextField(name, { name = it }) {
                            if (DnsRecords.validHost(name)) Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                        }
                    }
                    Column(Modifier.padding(top = 12.dp)) {
                        FieldLabel(stringResource(R.string.dnsrec_label_type_num))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.width(88.dp)) {
                                FormTextField(rrnumber, { rrnumber = it.filter(Char::isDigit).take(5) })
                            }
                            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("HTTPS 65" to "65", "SVCB 64" to "64", "TXT 16" to "16").forEach { (label, num) -> // i18n-keep-all: DNS RR type names
                                    FilterChip(label, rrnumber.trim() == num, size = 10f, padH = 9.dp, padV = 7.dp) {
                                        rrnumber = num
                                    }
                                }
                            }
                        }
                    }
                    if (isSvcb) {
                        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.width(92.dp)) {
                                FieldLabel(stringResource(R.string.dnsrec_label_priority))
                                FormTextField(svcPriority, { svcPriority = it.filter(Char::isDigit).take(5) })
                            }
                            Column(Modifier.weight(1f)) {
                                FieldLabel(stringResource(R.string.dnsrec_label_target))
                                FormTextField(svcTarget, { svcTarget = it }) {
                                    if (svcTarget.trim() == ".") {
                                        Text(stringResource(R.string.dnsrec_target_self), style = sans(10.5f, 400, Wrt.TextDim))
                                    }
                                }
                            }
                        }
                        Column(Modifier.padding(top = 12.dp)) {
                            FieldLabel(stringResource(R.string.dnsrec_label_params))
                            BasicTextField(
                                value = svcParams,
                                onValueChange = { svcParams = it },
                                textStyle = mono(12f, 500, lineHeight = 18.sp),
                                minLines = 3,
                                cursorBrush = SolidColor(Wrt.AccentInk),
                                modifier = Modifier
                                    .keepInViewWhileTyping()
                                    .fillMaxWidth()
                                    .padding(top = 6.dp)
                                    .border(1.dp, if (svcbErr) Wrt.Red.copy(alpha = 0.6f) else Wrt.BorderInput, RoundedCornerShape(10.dp))
                                    .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                        if (svcbErr) {
                            StatusLine(stringResource(R.string.dnsrec_err_svcb_invalid), Wrt.Red, warn = true)
                        } else if (effectiveHex.isNotEmpty()) {
                            CodePreview("hexdata ${DnsRecords.formatHex(effectiveHex)}") // i18n-keep: uci option name
                        }
                    } else {
                        Column(Modifier.padding(top = 12.dp)) {
                            FieldLabel(stringResource(R.string.dnsrec_label_raw_data))
                            FormTextField(rawText, { raw ->
                                rawText = raw
                                hexdata = DnsRecords.formatHex(DnsRecords.rawToHex(raw, isTxt))
                            })
                        }
                        Column(Modifier.padding(top = 12.dp)) {
                            FieldLabel(stringResource(R.string.dnsrec_label_hex_data))
                            ToneTextField(
                                hexdata,
                                { h ->
                                    hexdata = h
                                    DnsRecords.hexToBytes(h)?.let { rawText = DnsRecords.bytesToRaw(it) }
                                },
                                if (hexdata.isNotBlank() && DnsRecords.cleanHex(hexdata) == null) Wrt.Red else null,
                            ) {
                                if (hexdata.isNotBlank() && DnsRecords.cleanHex(hexdata) != null) {
                                    Icon(WrtIcons.Check, null, Modifier.size(15.dp), tint = Wrt.Green)
                                }
                            }
                            SheetHint(stringResource(if (isTxt) R.string.dnsrec_hint_txt else R.string.dnsrec_hint_raw))
                        }
                    }
                }
            }
        }

        if (!dnsrrBlocked) {
            val cmd = if (editing?.section != null) "$ uci set dhcp.${editing.section}.…" // i18n-keep: command preview
            else "$ uci add dhcp ${type.uciType}" // i18n-keep: command preview
            Text(cmd, style = mono(10f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 12.dp))
        }
        Spacer(Modifier.height(12.dp))
        if (canSave) {
            PrimaryButton(stringResource(R.string.dnsrec_save)) { onSave(draft) }
        } else {
            val disabledLabel = when {
                dnsrrBlocked -> stringResource(R.string.dnsrec_btn_needs_2410)
                aliasErr != null -> stringResource(R.string.dnsrec_btn_diff_alias)
                problem != null -> stringResource(problem)
                else -> recordProblem?.resolve() ?: stringResource(R.string.dnsrec_save)
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(Wrt.BgDeep, RoundedCornerShape(12.dp))
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    disabledLabel,
                    style = sans(13f, 650, Wrt.TextDim),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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

@Composable
private fun ActiveDevicePicker(
    state: DnsRecordsState,
    selectedIp: String,
    onPick: (name: String, ip: String) -> Unit,
) {
    val nowS = remember { System.currentTimeMillis() / 1000 }
    val seen = LinkedHashMap<String, Triple<String, String, Long?>>()
    state.reservations.forEach { if (it.ip.isNotEmpty()) seen[it.ip] = Triple(it.name, it.ip, null) }
    state.leases.forEach { if (it.ip !in seen) seen[it.ip] = Triple(it.hostname.orEmpty(), it.ip, it.expiry) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(11.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(11.dp)),
    ) {
        seen.values.take(10).forEach { (devName, devIp, expiry) ->
            val picked = devIp == selectedIp.trim()
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (picked) Wrt.Accent.copy(alpha = 0.08f) else Color.Transparent)
                    .clickable { onPick(devName, devIp) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    devName.ifBlank { stringResource(R.string.lan_client_unknown) },
                    style = sans(12f, 600),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (expiry == null) {
                    MonoTag(stringResource(R.string.lan_badge_reserved), Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.5f), 8.5f)
                } else {
                    MonoTag(LanStore.leaseLeft(expiry, nowS).resolve(), Wrt.TextDim, Wrt.BorderFaint, 8.5f)
                }
                FlexSpacer()
                Text(devIp, style = mono(10f, 500, if (picked) Wrt.AccentInk else Wrt.TextDim))
            }
        }
    }
}

@Composable
private fun DnsRecordsReviewSheet(
    store: DnsRecordsStore,
    onApply: () -> Unit,
    onRevertAll: () -> Unit,
) {
    val ops = store.ops()
    val diff = store.diffLines()
    val problems = store.problems()
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.common_review_changes), style = sans(16f, 650))
            FlexSpacer()
            Text(pluralStringResource(R.plurals.common_review_ops, ops.size, ops.size), style = mono(10.5f, 500, Wrt.TextDim))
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
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 13.dp, vertical = 12.dp),
        ) {
            Text("# dhcp", style = mono(10.5f, 500, Wrt.TextDim, lineHeight = 19.sp)) // i18n-keep: uci package
            diff.forEach { (line, added) ->
                Text(line, style = mono(10.5f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp), softWrap = false)
            }
            Text("$ uci commit dhcp && /etc/init.d/dnsmasq restart", style = mono(10.5f, 500, Wrt.TextDim, lineHeight = 19.sp), softWrap = false) // i18n-keep: command preview
        }
        Spacer(Modifier.height(10.dp))
        NoteCard(stringResource(R.string.dnsrec_review_note))
        problems.forEach { ProblemCard(it.resolve(), top = 10.dp) }
        store.outcome?.takeIf { !it.ok }?.let {
            Text(it.message.resolve(), style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(14.dp))
        val label = if (store.applying) stringResource(R.string.common_applying)
        else pluralStringResource(R.plurals.common_apply_changes, store.pendingCount, store.pendingCount)
        PrimaryButton(label, enabled = !store.applying && problems.isEmpty(), onClick = onApply)
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(42.dp).clickable(enabled = !store.applying, onClick = onRevertAll),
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

@Composable
private fun ToneTextField(
    value: String,
    onChange: (String) -> Unit,
    borderTone: Color?,
    trailing: @Composable () -> Unit = {},
) {
    val border = borderTone?.copy(alpha = 0.6f) ?: Wrt.BorderInput
    Row(
        Modifier
            .keepInViewWhileTyping()
            .fillMaxWidth()
            .padding(top = 6.dp)
            .height(44.dp)
            .border(1.dp, border, RoundedCornerShape(10.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = mono(13f, 500),
            singleLine = true,
            cursorBrush = SolidColor(Wrt.AccentInk),
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

@Composable
private fun SheetHint(text: String) {
    Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun StatusLine(text: String, tone: Color, warn: Boolean) {
    Row(
        Modifier.padding(top = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (warn) Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(13.dp), tint = tone)
        else Box(Modifier.padding(top = 5.dp)) { StatusDot(tone, 5.dp) }
        Text(text, style = sans(11f, 600, tone, lineHeight = 15.sp))
    }
}

@Composable
private fun CodePreview(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(10.dp))
            .background(Wrt.BgCode, RoundedCornerShape(10.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
    ) {
        Text(text, style = mono(10.5f, 500, Wrt.TextSecondary, lineHeight = 16.sp))
    }
}
