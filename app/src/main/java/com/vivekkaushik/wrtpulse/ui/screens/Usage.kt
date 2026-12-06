package com.vivekkaushik.wrtpulse.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.vivekkaushik.wrtpulse.data.Client
import com.vivekkaushik.wrtpulse.data.LanStore
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.data.Telemetry
import com.vivekkaushik.wrtpulse.data.UsageStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.NlbwInterval
import com.vivekkaushik.wrtpulse.ops.Usage
import com.vivekkaushik.wrtpulse.ops.UsageBar
import com.vivekkaushik.wrtpulse.ops.UsageRange
import com.vivekkaushik.wrtpulse.ops.UsageState
import com.vivekkaushik.wrtpulse.ops.UsageSwitches
import com.vivekkaushik.wrtpulse.ops.UsageView
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

/** Devices listed before "N more". */
private const val TOP_DEVICES = 6

/**
 * Clients › Usage (design 19): Today / This period / Last period from nlbwmon, a bar per day
 * when it counts by day, devices ranked with bars (offline ones tagged), one device's days or
 * periods on a tap, and the two switches, daily periods and Keep across reboots, staged with
 * Review & Apply. [clients] names the MACs, as the Clients tab does. No store: the demo's.
 */
@Composable
fun UsageScreen(store: UsageStore?, clients: List<Client>, latencyMs: Int, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reviewOpen by remember { mutableStateOf(false) }
    var installOpen by remember { mutableStateOf(false) }
    val busy = store?.applying == true
    // Apply's re-read is what says how it ended, so while it runs Back stays here; the review closes first.
    BackHandler { if (!busy) onBack() }
    BackHandler(enabled = reviewOpen || busy) { if (!busy) reviewOpen = false }
    if (store != null) LaunchedEffect(store) { store.load() }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
            FormTopBar(stringResource(R.string.usage_title), onBack = { if (!busy) onBack() }) {
                Text(
                    stringResource(R.string.common_latency_ms, latencyMs),
                    style = mono(10.5f, 500, Wrt.TextTertiary),
                    modifier = Modifier
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            val s = store?.state ?: if (store == null) Demo.usage else null
            val names = if (store == null) Demo.usageNames else clients.associate { it.mac.lowercase() to it }
            PullToRefresh(Modifier.weight(1f), enabled = store != null, onRefresh = { if (store?.applying == false) store.load() }) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (s == null) {
                        Text(
                            store?.error?.resolve() ?: stringResource(R.string.usage_reading),
                            style = mono(10.5f, 500, if (store?.error != null) Wrt.Red else Wrt.TextDim),
                        )
                        ReadCommand(null)
                    } else {
                        store?.error?.let { Text(stringResource(R.string.usage_error_reread, it.resolve()), style = mono(9.5f, 500, Wrt.Red)) }
                        store?.outcome?.let { o -> OutcomeLines(o.ok, o.lines.map { it.resolve() }) }
                        if (s.uncommitted.isNotEmpty()) {
                            UsageAmber(
                                stringResource(
                                    if (store?.commitOnly == true) R.string.usage_uncommitted_commit else R.string.usage_uncommitted,
                                    s.uncommitted.size,
                                ),
                            )
                        }
                        if (!s.installed) {
                            InstallCard { installOpen = true }
                            ReadCommand(null)
                        } else {
                            Page(store, s, names)
                        }
                    }
                    if (store == null) {
                        Text(
                            stringResource(R.string.usage_demo),
                            style = sans(10.5f, 400, Wrt.TextDim),
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
            if (store != null && store.pendingCount > 0) {
                val n = store.pendingCount
                FormActionBar(
                    pendingCount = n,
                    countLabel = pluralStringResource(if (store.commitOnly) R.plurals.usage_pending_uncommitted else R.plurals.usage_pending_unsaved, n),
                    saveLabel = stringResource(R.string.common_review_apply),
                    saveEnabled = !store.applying,
                    onCancel = { store.revert() },
                    onSave = { reviewOpen = true },
                )
            }
        }
        if (store != null) {
            SheetHost(visible = reviewOpen, onDismiss = { if (!store.applying) reviewOpen = false }) {
                ReviewSheet(
                    store = store,
                    onApply = { scope.launch { if (store.startApply().await()) reviewOpen = false } },
                    onRevertAll = { store.revert(); reviewOpen = false },
                )
            }
            if (installOpen) {
                PackageInstallDialogOutcome(
                    title = stringResource(R.string.usage_install_title),
                    blurb = stringResource(R.string.usage_install_blurb, Usage.RAM_DIR),
                    plan = store::planInstall,
                    install = store::install,
                    onDismiss = { installOpen = false },
                    command = Commands.NLBW_INSTALL,
                )
            }
        }
    }
}

/** Everything below the status lines once nlbw is there. */
@Composable
private fun Page(store: UsageStore?, s: UsageState, names: Map<String, Client>) {
    val interval = Usage.parseInterval(s.config.effectiveInterval)
    val daily = Usage.isDaily(interval)
    var range by rememberSaveable { mutableStateOf(if (daily) UsageRange.TODAY else UsageRange.THIS) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    if (range == UsageRange.TODAY && !daily) range = UsageRange.THIS
    val clock = s.clock
    if (interval == null) {
        UsageAmber(stringResource(R.string.usage_interval_unreadable, s.config.effectiveInterval))
    }
    if (clock == null) UsageAmber(stringResource(R.string.usage_clock_unread))
    s.current?.error?.let { said ->
        UsageAmber(stringResource(if (s.running) R.string.usage_current_error else R.string.usage_current_stopped, said.resolve()))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        listOf(
            UsageRange.TODAY to stringResource(R.string.usage_range_today),
            UsageRange.THIS to stringResource(R.string.usage_range_this),
            UsageRange.LAST to stringResource(R.string.usage_range_last),
        ).forEach { (r, label) ->
            Box(Modifier.alpha(if (r == UsageRange.TODAY && !daily) 0.45f else 1f)) {
                FilterChip(label, selected = r == range, size = 12.5f, padH = 14.dp, padV = 7.dp, onClick = {
                    if (r != UsageRange.TODAY || daily) { range = r; picked = null }
                })
            }
        }
    }
    if (!daily && interval != null) {
        Text(
            stringResource(R.string.usage_today_needs_daily),
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
    val view = Usage.view(s, range)
    if (view != null && clock != null) {
        SummaryCard(view, clock, daily)
        Notes(view)
        val mac = picked
        if (mac != null) {
            DeviceDetail(s, range, mac, names[mac], daily, onClose = { picked = null })
        }
        Devices(view, names, onPick = { picked = it })
    }
    Switches(store, s)
    ReadCommand(s.files.firstOrNull()?.stamp)
    Footnote(s, interval)
}

// ---- the summary ----

@Composable
private fun SummaryCard(v: UsageView, clock: com.vivekkaushik.wrtpulse.ops.RouterDay, daily: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        val head = when (v.range) {
            UsageRange.TODAY -> stringResource(R.string.usage_head_today, Usage.dayLabel(v.from), Usage.dayCut(clock))
            else -> Usage.rangeLabel(v.from, v.to).resolve().let {
                if (v.live && v.to != v.from) stringResource(R.string.usage_head_so_far, it) else it
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(head.uppercase(), size = 9.5f, tracking = 0.14, modifier = Modifier.weight(1f))
            val peak = v.bars?.filter { it.total != null }?.maxByOrNull { it.total!! }
            if (peak != null && (peak.total ?: 0) > 0 && v.range != UsageRange.TODAY) {
                Text(stringResource(R.string.usage_peak, Telemetry.bytesLabel(peak.total!!), Usage.dayLabel(peak.stamp)), style = mono(9.5f, 500, Wrt.TextDim))
            }
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("↓ ${Telemetry.bytesLabel(v.down)}", style = mono(19f, 650, Wrt.AccentInk))
            Text("↑ ${Telemetry.bytesLabel(v.up)}", style = mono(19f, 650, Wrt.Blue))
        }
        val bars = v.bars
        if (bars != null && bars.size > 1) {
            DayBars(bars, Modifier.padding(top = 12.dp).height(64.dp))
            Row(Modifier.fillMaxWidth().padding(top = 5.dp)) {
                Text(Usage.dayLabel(bars.first().stamp), style = mono(9f, 500, Wrt.TextDim))
                FlexSpacer()
                if (bars.size > 4) Text(Usage.dayLabel(bars[bars.size / 2].stamp), style = mono(9f, 500, Wrt.TextDim))
                FlexSpacer()
                Text(Usage.dayLabel(bars.last().stamp), style = mono(9f, 500, Wrt.TextDim))
            }
        } else if (!daily) {
            Text(
                stringResource(R.string.usage_one_period),
                style = sans(10.5f, 400, Wrt.TextDim),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** A bar per day; a day nlbwmon didn't count by itself is a dim stub. */
@Composable
private fun DayBars(bars: List<UsageBar>, modifier: Modifier) {
    val peak = bars.maxOf { it.total ?: 0L }.coerceAtLeast(1L)
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
        bars.forEach { b ->
            val t = b.total
            val frac = if (t == null) 0.04f else (t.toFloat() / peak).coerceIn(0.02f, 1f)
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight(frac)
                    .background(
                        if (t == null) Wrt.BorderInput else Wrt.AccentInk.copy(alpha = 0.85f),
                        RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp),
                    )
            )
        }
    }
}

/** What the totals hold that the bars don't show: a period from before daily counting, and files nlbw couldn't read. */
@Composable
private fun Notes(v: UsageView) {
    v.blocks.forEach { b ->
        Text(
            stringResource(R.string.usage_block_note, Telemetry.bytesLabel(b.total), Usage.dayLabel(b.stamp)),
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
    if (v.missing.isNotEmpty()) {
        val n = v.missing.size
        UsageAmber(
            when {
                n == 1 -> stringResource(R.string.usage_missing_one, Usage.dayLabel(v.missing[0]))
                v.bars != null -> pluralStringResource(R.plurals.usage_missing_days, n, n, Usage.dayLabel(v.missing.first()))
                else -> pluralStringResource(R.plurals.usage_missing_periods, n, n, Usage.dayLabel(v.missing.first()))
            },
        )
    }
    if (v.unread.isNotEmpty()) {
        val which = LanStore.join(
            v.unread.entries.take(3).map { (st, why) -> UiText.res(R.string.usage_unread_item, Usage.isoDate(st), why) },
            R.string.common_list_semicolon,
        )
        UsageAmber(pluralStringResource(R.plurals.usage_unread, v.unread.size, v.unread.size, which.resolve()))
    }
}

// ---- devices ----

@Composable
private fun Devices(v: UsageView, names: Map<String, Client>, onPick: (String) -> Unit) {
    var all by remember(v.range) { mutableStateOf(false) }
    SectionLabel(stringResource(R.string.usage_by_device, v.hosts.size), size = 9.5f, tracking = 0.16, modifier = Modifier.padding(top = 4.dp))
    if (v.hosts.isEmpty()) {
        Text(
            stringResource(if (v.missing.isNotEmpty() && !v.live) R.string.usage_no_data else R.string.usage_no_traffic),
            style = sans(12f, 400, Wrt.TextDim),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                .padding(14.dp),
        )
        return
    }
    val top = v.hosts.first().total.coerceAtLeast(1L)
    val shown = if (all) v.hosts else v.hosts.take(TOP_DEVICES)
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 4.dp),
    ) {
        shown.forEach { h ->
            val client = names[h.mac]
            // On the Clients list as gone. A MAC the list doesn't have at all (a mesh node, a device
            // whose lease has expired) is tagged as such rather than guessed offline.
            val offline = client?.offline == true
            Column(Modifier.fillMaxWidth().clickable { onPick(h.mac) }.padding(vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        client?.name ?: h.mac,
                        style = if (client == null) mono(12f, 500, Wrt.TextSecondary) else sans(13.5f, 600, if (offline) Wrt.TextSecondary else Wrt.TextPrimary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (offline) MonoTag(stringResource(R.string.clients_tag_offline)) else if (client == null) MonoTag(stringResource(R.string.usage_tag_not_listed))
                    Text(Telemetry.bytesLabel(h.total), style = mono(11.5f, 600))
                }
                Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(4.dp).background(Wrt.BorderHair, RoundedCornerShape(2.dp))) {
                    Box(
                        Modifier
                            .fillMaxWidth((h.total.toFloat() / top).coerceIn(0.01f, 1f))
                            .height(4.dp)
                            .background(Wrt.AccentInk, RoundedCornerShape(2.dp))
                    )
                }
            }
        }
        if (!all && v.hosts.size > TOP_DEVICES) {
            val rest = v.hosts.drop(TOP_DEVICES)
            Row(Modifier.fillMaxWidth().clickable { all = true }.padding(vertical = 10.dp)) {
                Text(pluralStringResource(R.plurals.usage_more, rest.size, rest.size), style = sans(12.5f, 500, Wrt.TextTertiary))
                FlexSpacer()
                Text(Telemetry.bytesLabel(rest.sumOf { it.total }), style = mono(11.5f, 500, Wrt.TextTertiary))
            }
        }
    }
}

/** One device: its days in the range when nlbwmon counts by day, else its periods. */
@Composable
private fun DeviceDetail(s: UsageState, range: UsageRange, mac: String, client: Client?, daily: Boolean, onClose: () -> Unit) {
    val v = Usage.view(s, range, mac) ?: return
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(client?.name ?: mac, style = sans(13.5f, 650), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(mac, style = mono(9.5f, 500, Wrt.TextDim))
            }
            Icon(WrtIcons.Close, stringResource(R.string.common_close), Modifier.size(18.dp).clickable(onClick = onClose), tint = Wrt.TextTertiary)
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("↓ ${Telemetry.bytesLabel(v.down)}", style = mono(14f, 650, Wrt.AccentInk))
            Text("↑ ${Telemetry.bytesLabel(v.up)}", style = mono(14f, 650, Wrt.Blue))
        }
        val bars = v.bars
        if (daily && bars != null) {
            if (bars.size > 1) DayBars(bars, Modifier.padding(top = 10.dp).height(44.dp))
            // The days, newest first, as numbers.
            bars.filter { it.total != null }.reversed().take(31).forEach { b ->
                Row(Modifier.fillMaxWidth().padding(top = 5.dp)) {
                    Text(Usage.dayLabel(b.stamp), style = mono(10f, 500, Wrt.TextTertiary))
                    FlexSpacer()
                    Text("↓ ${Telemetry.bytesLabel(b.down ?: 0)}  ↑ ${Telemetry.bytesLabel(b.up ?: 0)}", style = mono(10f, 500, Wrt.TextSecondary))
                }
            }
        } else {
            Text(
                stringResource(R.string.usage_per_day_needs),
                style = sans(10.5f, 400, Wrt.TextDim),
                modifier = Modifier.padding(top = 8.dp),
            )
            Usage.history(s, mac).forEach { (stamp, h) ->
                Row(Modifier.fillMaxWidth().padding(top = 5.dp)) {
                    Text(stringResource(R.string.usage_from_year, Usage.dayLabel(stamp), stamp / 10000), style = mono(10f, 500, Wrt.TextTertiary))
                    FlexSpacer()
                    Text(
                        if (h == null) "—" else "↓ ${Telemetry.bytesLabel(h.down)}  ↑ ${Telemetry.bytesLabel(h.up)}",
                        style = mono(10f, 500, Wrt.TextSecondary),
                    )
                }
            }
        }
    }
}

// ---- the switches ----

@Composable
private fun Switches(store: UsageStore?, s: UsageState) {
    if (!s.config.present) {
        UsageAmber(stringResource(R.string.usage_no_section))
        return
    }
    val saved = Usage.switches(s)
    val shown = store?.switches() ?: saved
    val editable = store != null && !store.applying && s.clock != null
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if ((store?.pendingCount ?: 0) > 0) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 2.dp),
    ) {
        UsageSwitchRow(
            stringResource(R.string.usage_daily_title),
            stringResource(R.string.usage_daily_sub, Usage.DAILY_GENERATIONS),
            on = shown.daily, edited = shown.daily != saved.daily, enabled = editable,
        ) { store?.setDaily(!shown.daily) }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
        UsageSwitchRow(
            stringResource(R.string.usage_flash_title),
            stringResource(R.string.usage_flash_sub, Usage.FLASH_DIR),
            on = shown.flash, edited = shown.flash != saved.flash, enabled = editable,
        ) { store?.setFlash(!shown.flash) }
    }
    val ops = store?.ops().orEmpty()
    if (ops.isNotEmpty()) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
                .background(Wrt.BgCode, RoundedCornerShape(9.dp))
                .padding(horizontal = 11.dp, vertical = 9.dp),
        ) {
            ops.forEach { Text("$ uci $it", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp)) } // i18n-keep: the command shown
            Text("$ uci commit nlbwmon; nlbwmon stop, ${if (shown.flash != saved.flash) "copy, " else ""}start", style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp)) // i18n-keep-all: the steps, as commands
        }
    }
    if (shown.flash) {
        val size = avgSize(s)
        Text(
            if (size != null) stringResource(R.string.usage_flash_wear_size, s.config.effectiveCommit, size)
            else stringResource(R.string.usage_flash_wear, s.config.effectiveCommit),
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

private fun avgSize(s: UsageState): String? {
    val sized = s.files.mapNotNull { it.bytes }
    if (sized.isEmpty()) return null
    val avg = sized.sum() / sized.size
    return if (avg >= 1_000_000) "%.1f MB".format(avg / 1e6) else "${(avg / 1000).coerceAtLeast(1)} KB" // i18n-keep-all: unit symbols
}

@Composable
private fun UsageSwitchRow(title: String, subtitle: String, on: Boolean, edited: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = sans(13.5f, 600))
                if (edited) MonoTag(stringResource(R.string.common_tag_edited), color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
            }
            Text(subtitle, style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp))
        }
        WToggle(on, if (enabled) onToggle else null)
    }
}

// ---- what it reads, and where it keeps it ----

/** `$ nlbw -c csv -g mac -t <newest file>`, and the whole read a tap away. */
@Composable
private fun ReadCommand(newest: Int?) {
    var full by remember { mutableStateOf(false) }
    if (!full) {
        CodeLine(
            (if (newest != null) Commands.usageReadAt(newest) else Commands.USAGE_READ) + "  # one read per period", // i18n-keep: a shell comment on the command
            onView = { full = true },
        )
    } else {
        Box(Modifier.clickable { full = false }) { CodeLine(Commands.USAGE_STATE) }
    }
}

@Composable
private fun Footnote(s: UsageState, interval: NlbwInterval?) {
    val clock = s.clock
    val gens = s.config.effectiveGenerations
    val commit = s.config.effectiveCommit
    val periods = when {
        interval is NlbwInterval.Fixed && interval.days == 1 && clock != null ->
            stringResource(R.string.usage_foot_daily, gens, Usage.dayCut(clock))
        interval is NlbwInterval.Fixed ->
            pluralStringResource(R.plurals.usage_foot_fixed, interval.days, interval.days, Usage.isoDate(Usage.stamp(interval.base)), gens)
        interval is NlbwInterval.Monthly ->
            stringResource(R.string.usage_foot_monthly, interval.day, s.config.effectiveInterval, gens)
        else -> null
    }
    val where = when (s.inRam) {
        true -> stringResource(R.string.usage_foot_ram, commit, s.directory)
        false -> stringResource(R.string.usage_foot_flash, commit, s.directory, s.filesystem.orEmpty())
        null -> stringResource(R.string.usage_foot_where, commit, s.directory)
    }
    val listed = if (s.fileCount > s.files.size) {
        pluralStringResource(R.plurals.usage_foot_listed, s.fileCount, s.fileCount, s.files.size)
    } else null
    Text(
        listOfNotNull(periods, where, listed).reduce { a, b -> stringResource(R.string.common_sentences_2, a, b) },
        style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp),
        modifier = Modifier.padding(horizontal = 2.dp),
    )
}

@Composable
private fun InstallCard(onSetUp: () -> Unit) {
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
            Text(stringResource(R.string.usage_not_installed), style = sans(12.5f, 600))
            Text(
                stringResource(R.string.usage_not_installed_about),
                style = sans(10.5f, 400, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Box(
            Modifier
                .background(Wrt.Accent, RoundedCornerShape(7.dp))
                .clickable(onClick = onSetUp)
                .padding(horizontal = 11.dp, vertical = 6.dp)
        ) { Text(stringResource(R.string.common_set_up), style = sans(11.5f, 600, Wrt.OnAccent)) }
    }
}

// ---- the review ----

@Composable
private fun ReviewSheet(store: UsageStore, onApply: () -> Unit, onRevertAll: () -> Unit) {
    val s = store.state ?: return
    val want = store.switches() ?: return
    val saved = store.saved() ?: return
    val command = store.command() ?: return
    val count = store.pendingCount
    val clock = s.clock
    var tried by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    // SheetHost scrolls the sheet itself.
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.common_review_changes), style = sans(16f, 650))
            FlexSpacer()
            val ops = store.ops().size
            Text(pluralStringResource(R.plurals.common_review_ops, ops, ops), style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            stringResource(if (want.flash != saved.flash) R.string.usage_review_about_copy else R.string.usage_review_about),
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
            Text("# nlbwmon", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp)) // i18n-keep: the uci config's name
            store.diffLines().forEach { (line, added) ->
                Text(line, style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
            }
            s.uncommitted.takeIf { it.isNotEmpty() }?.let { lines ->
                Text(stringResource(R.string.usage_review_uncommitted), style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
                lines.forEach { Text(it, style = mono(11f, 500, Wrt.Amber, lineHeight = 19.sp)) }
            }
            Text(
                if (full) command else stringResource(R.string.usage_review_show_command),
                style = mono(if (full) 9.5f else 10.5f, 500, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 4.dp).clickable { full = !full },
            )
        }
        if (clock != null) reviewNotes(s, want, saved, clock).forEach { ReviewText(it.resolve()) }
        ReviewText(stringResource(R.string.usage_review_no_dry_run))
        store.outcome?.takeIf { tried && !it.ok }?.let { o ->
            o.lines.forEach { Text(it.resolve(), style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 6.dp)) }
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton(
            if (store.applying) stringResource(R.string.common_applying)
            else pluralStringResource(R.plurals.common_apply_changes, count, count),
            enabled = !store.applying && count > 0,
            onClick = { tried = true; onApply() },
        )
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(enabled = !store.applying, onClick = onRevertAll),
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(R.string.common_discard_all), style = sans(13f, 600, Wrt.TextSecondary)) }
    }
}

/** What Apply does beyond the lines: what nlbwmon deletes, what moves, what the Clients strip then counts. */
internal fun reviewNotes(
    s: UsageState,
    want: UsageSwitches,
    saved: UsageSwitches,
    clock: com.vivekkaushik.wrtpulse.ops.RouterDay,
): List<UiText> = buildList {
    val oldInterval = Usage.parseInterval(s.config.effectiveInterval)
    val cur = oldInterval?.let { Usage.periodStart(it, clock, 0) }
    if (want.daily && !saved.daily) {
        add(
            cur?.let { UiText.res(R.string.usage_note_daily, Usage.isoDate(it), Usage.dayCut(clock)) }
                ?: UiText.res(R.string.usage_note_daily_file, Usage.dayCut(clock)),
        )
        add(UiText.res(R.string.usage_note_clients_month))
        if (oldInterval is NlbwInterval.Monthly && oldInterval.day != 1) {
            add(UiText.res(R.string.usage_note_monthly_day, oldInterval.day))
        }
    }
    if (!want.daily && saved.daily) {
        add(UiText.res(R.string.usage_note_back_monthly, Usage.MONTHLY_GENERATIONS))
    }
    // database_cleanup runs as nlbwmon starts, under the new interval and generations.
    val newInterval = if (want.daily) Usage.parseInterval("${Usage.isoDate(Usage.stamp(clock.today))}/1") else if (want.daily != saved.daily) Usage.parseInterval("1") else oldInterval
    val gens = if (want.daily != saved.daily) (if (want.daily) Usage.DAILY_GENERATIONS else Usage.MONTHLY_GENERATIONS) else s.config.effectiveGenerations
    if (newInterval != null) {
        val doomed = Usage.cleanup(s.files, newInterval, gens, clock)
        if (doomed.isNotEmpty()) {
            val dates = doomed.take(4).map { UiText.verbatim(Usage.isoDate(it.stamp)) } +
                listOfNotNull(UiText.verbatim("…").takeIf { doomed.size > 4 })
            add(
                UiText.plural(
                    R.plurals.usage_note_deletes, doomed.size,
                    Usage.isoDate(Usage.periodStart(newInterval, clock, -(gens.toIntOrNull() ?: 0))), doomed.size,
                    LanStore.commaList(dates),
                ),
            )
        } else if (want.daily != saved.daily) {
            add(UiText.res(R.string.usage_note_none_old))
        }
    }
    val bytes = Usage.filesBytes(s)
    val size = if (bytes >= 1_000_000) "%.1f MB".format(bytes / 1e6) else "${(bytes / 1000).coerceAtLeast(if (bytes > 0) 1 else 0)} KB" // i18n-keep-all: unit symbols
    if (want.flash && !saved.flash) {
        val n = s.fileCount
        add(
            s.flashFreeKb?.let { UiText.plural(R.plurals.usage_note_copy_flash_free, n, n, size, s.directory, Usage.FLASH_DIR, it / 1024) }
                ?: UiText.plural(R.plurals.usage_note_copy_flash, n, n, size, s.directory, Usage.FLASH_DIR),
        )
        val free = s.flashFreeKb
        if (free != null && bytes / 1024 > free) add(UiText.res(R.string.usage_note_too_big))
    }
    if (!want.flash && saved.flash) {
        add(UiText.res(R.string.usage_note_copy_ram, Usage.RAM_DIR, s.directory, size))
    }
}

@Composable
private fun ReviewText(text: String) {
    Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun UsageAmber(text: String) {
    Row(Modifier.padding(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(13.dp), tint = Wrt.Amber)
        Text(text, style = sans(10.5f, 400, Wrt.Amber, lineHeight = 15.sp))
    }
}
