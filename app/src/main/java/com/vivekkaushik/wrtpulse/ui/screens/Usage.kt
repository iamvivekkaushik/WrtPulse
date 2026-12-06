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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.data.Client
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
            FormTopBar("Usage", onBack = { if (!busy) onBack() }) {
                Text(
                    "$latencyMs ms",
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
                            store?.error ?: "reading nlbwmon over ssh…",
                            style = mono(10.5f, 500, if (store?.error != null) Wrt.Red else Wrt.TextDim),
                        )
                        ReadCommand(null)
                    } else {
                        store?.error?.let { Text("Couldn't re-read the router: $it", style = mono(9.5f, 500, Wrt.Red)) }
                        store?.outcome?.let { OutcomeLines(it.ok, it.lines) }
                        if (s.uncommitted.isNotEmpty()) {
                            UsageAmber(
                                "uci holds nlbwmon changes it hasn't committed (uci changes nlbwmon lists ${s.uncommitted.size}). " +
                                    "The page reads them as set, but nlbwmon doesn't run with them and a reboot loses them." +
                                    if (store?.commitOnly == true) " Review & Apply commits them." else ""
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
                            "Demo router. Connect to a router to see its usage.",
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
                    countLabel = (if (store.commitOnly) "Uncommitted line" else "Unsaved change") + if (n == 1) "" else "s",
                    saveLabel = "Review & Apply",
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
                PackageInstallDialog(
                    title = "Install nlbwmon?",
                    blurb = "Adds nlbwmon, which counts each device's traffic from conntrack. It starts counting " +
                        "when it is installed: there is no history from before. It keeps its database in " +
                        "${Usage.RAM_DIR}, which is RAM, until Keep across reboots moves it.",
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
        UsageAmber(
            "database_interval is '${s.config.effectiveInterval}', which nlbwmon doesn't take as a day of the month " +
                "or as YYYY-MM-DD/N, so the page can't tell where its periods start."
        )
    }
    if (clock == null) UsageAmber("The router's clock didn't read back, so the periods can't be placed.")
    s.current?.error?.let { said ->
        UsageAmber(
            (if (s.running) "nlbw didn't answer for the current period: " else "nlbwmon isn't running, so nothing is counted now. nlbw said: ") + said
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        listOf(UsageRange.TODAY to "Today", UsageRange.THIS to "This period", UsageRange.LAST to "Last period").forEach { (r, label) ->
            Box(Modifier.alpha(if (r == UsageRange.TODAY && !daily) 0.45f else 1f)) {
                FilterChip(label, selected = r == range, size = 12.5f, padH = 14.dp, padV = 7.dp, onClick = {
                    if (r != UsageRange.TODAY || daily) { range = r; picked = null }
                })
            }
        }
    }
    if (!daily && interval != null) {
        Text(
            "Today and a bar per day need nlbwmon to count in one-day periods: Count by day, below.",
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
            UsageRange.TODAY -> "${Usage.dayLabel(v.from)} · from ${Usage.dayCut(clock)}"
            else -> Usage.rangeLabel(v.from, v.to) + if (v.live && v.to != v.from) " · so far" else ""
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(head.uppercase(), size = 9.5f, tracking = 0.14, modifier = Modifier.weight(1f))
            val peak = v.bars?.filter { it.total != null }?.maxByOrNull { it.total!! }
            if (peak != null && (peak.total ?: 0) > 0 && v.range != UsageRange.TODAY) {
                Text("peak ${Telemetry.bytesLabel(peak.total!!)} · ${Usage.dayLabel(peak.stamp)}", style = mono(9.5f, 500, Wrt.TextDim))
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
                "One nlbwmon period: no split by day.",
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
            "${Telemetry.bytesLabel(b.total)} in the period from ${Usage.dayLabel(b.stamp)}, counted before nlbwmon " +
                "counted by day: in the totals, not in the bars.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
    if (v.missing.isNotEmpty()) {
        val one = v.missing.size == 1
        UsageAmber(
            "nlbwmon kept no file for " + (if (one) Usage.dayLabel(v.missing[0]) else "${v.missing.size} " +
                (if (v.bars != null) "days" else "periods") + " here (from ${Usage.dayLabel(v.missing.first())})") +
                ": it wasn't running then, or its files were in RAM across a reboot. " +
                (if (one) "It is" else "They are") + " left out of the totals, not counted as zero."
        )
    }
    if (v.unread.isNotEmpty()) {
        UsageAmber(
            "nlbw couldn't read ${v.unread.size} period file${if (v.unread.size == 1) "" else "s"} in this range (" +
                v.unread.entries.take(3).joinToString("; ") { (st, why) -> "${Usage.isoDate(st)}: $why" } +
                "), so the totals leave ${if (v.unread.size == 1) "it" else "them"} out."
        )
    }
}

// ---- devices ----

@Composable
private fun Devices(v: UsageView, names: Map<String, Client>, onPick: (String) -> Unit) {
    var all by remember(v.range) { mutableStateOf(false) }
    SectionLabel("BY DEVICE · ${v.hosts.size}", size = 9.5f, tracking = 0.16, modifier = Modifier.padding(top = 4.dp))
    if (v.hosts.isEmpty()) {
        Text(
            if (v.missing.isNotEmpty() && !v.live) "nlbwmon has no data for this range." else "No device has traffic in this range yet.",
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
                    if (offline) MonoTag("OFFLINE") else if (client == null) MonoTag("NOT LISTED")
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
                Text("${rest.size} more", style = sans(12.5f, 500, Wrt.TextTertiary))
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
            Icon(WrtIcons.Close, "close", Modifier.size(18.dp).clickable(onClick = onClose), tint = Wrt.TextTertiary)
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
                "Per day needs daily periods. Each nlbwmon period the router keeps:",
                style = sans(10.5f, 400, Wrt.TextDim),
                modifier = Modifier.padding(top = 8.dp),
            )
            Usage.history(s, mac).forEach { (stamp, h) ->
                Row(Modifier.fillMaxWidth().padding(top = 5.dp)) {
                    Text("from ${Usage.dayLabel(stamp)} ${stamp / 10000}", style = mono(10f, 500, Wrt.TextTertiary))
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
        UsageAmber(
            "uci has no nlbwmon section, so nlbwmon runs on its defaults and there is nothing for the switches to set. " +
                "Reinstalling the package puts its config back."
        )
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
            "Count by day",
            "Today and a bar per day · database_interval '<date>/1', ${Usage.DAILY_GENERATIONS} kept",
            on = shown.daily, edited = shown.daily != saved.daily, enabled = editable,
        ) { store?.setDaily(!shown.daily) }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
        UsageSwitchRow(
            "Keep across reboots",
            "Moves the database to ${Usage.FLASH_DIR} on flash · database_directory",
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
            ops.forEach { Text("$ uci $it", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp)) }
            Text("$ uci commit nlbwmon; nlbwmon stop, ${if (shown.flash != saved.flash) "copy, " else ""}start", style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp))
        }
    }
    if (shown.flash) {
        Text(
            "Flash wear: nlbwmon writes the current period every ${s.config.effectiveCommit} (commit_interval) and each " +
                "finished period once" + avgSize(s)?.let { ", about $it a file" }.orEmpty() + ". At 24h that is a write " +
                "or two a day, which flash takes for years; a short commit_interval multiplies it.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

private fun avgSize(s: UsageState): String? {
    val sized = s.files.mapNotNull { it.bytes }
    if (sized.isEmpty()) return null
    val avg = sized.sum() / sized.size
    return if (avg >= 1_000_000) "%.1f MB".format(avg / 1e6) else "${(avg / 1000).coerceAtLeast(1)} KB"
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
                if (edited) MonoTag("EDITED", color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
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
            (if (newest != null) Commands.usageReadAt(newest) else Commands.USAGE_READ) + "  # one read per period",
            onView = { full = true },
        )
    } else {
        Box(Modifier.clickable { full = false }) { CodeLine(Commands.USAGE_STATE) }
    }
}

@Composable
private fun Footnote(s: UsageState, interval: NlbwInterval?) {
    val clock = s.clock
    val periods = when {
        interval is NlbwInterval.Fixed && interval.days == 1 && clock != null ->
            "Days are nlbwmon periods of one day, ${s.config.effectiveGenerations} kept, cut at 00:00 UTC, which is " +
                "${Usage.dayCut(clock)} on the router's clock. This period and Last period are calendar months of them."
        interval is NlbwInterval.Fixed ->
            "Periods are ${interval.days} days long, from ${Usage.isoDate(Usage.stamp(interval.base))}, cut at 00:00 UTC; " +
                "${s.config.effectiveGenerations} kept."
        interval is NlbwInterval.Monthly ->
            "Periods are months from day ${interval.day} (database_interval '${s.config.effectiveInterval}'); " +
                "${s.config.effectiveGenerations} kept."
        else -> ""
    }
    val where = when (s.inRam) {
        true -> "nlbwmon writes every ${s.config.effectiveCommit} to ${s.directory}, which is RAM: a reboot loses all of it. " +
            "On flash, a power cut loses at most the last ${s.config.effectiveCommit}; a clean reboot stops nlbwmon, which writes first."
        false -> "nlbwmon writes every ${s.config.effectiveCommit} to ${s.directory} (${s.filesystem}): a power cut loses at " +
            "most the last ${s.config.effectiveCommit}; a clean reboot stops nlbwmon, which writes first."
        null -> "nlbwmon writes every ${s.config.effectiveCommit} to ${s.directory}."
    }
    val listed = if (s.fileCount > s.files.size) " The directory has ${s.fileCount} period files; the newest ${s.files.size} are read." else ""
    Text(
        "$periods $where$listed".trim(),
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
            Text("nlbwmon isn't installed", style = sans(12.5f, 600))
            Text(
                "Usage history comes from nlbwmon, which counts each device's traffic on the router. It keeps its " +
                    "database in RAM unless you move it to flash here, and writes it every 24 h by default.",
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
            Text("Review changes", style = sans(16f, 650))
            FlexSpacer()
            Text("uci batch · ${store.ops().size} op${if (store.ops().size == 1) "" else "s"}", style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            "These run on the router when you apply. Then uci commits nlbwmon, nlbwmon is stopped (it writes the " +
                "current period as it stops)" + (if (want.flash != saved.flash) ", its files are copied to the new directory" else "") +
                ", and it is started again with the new settings.",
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
            Text("# nlbwmon", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
            store.diffLines().forEach { (line, added) ->
                Text(line, style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
            }
            s.uncommitted.takeIf { it.isNotEmpty() }?.let { lines ->
                Text("# uci changes nlbwmon: not on flash yet, and the commit takes them", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
                lines.forEach { Text(it, style = mono(11f, 500, Wrt.Amber, lineHeight = 19.sp)) }
            }
            Text(
                if (full) command else "· show the whole command",
                style = mono(if (full) 9.5f else 10.5f, 500, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 4.dp).clickable { full = !full },
            )
        }
        if (clock != null) reviewNotes(s, want, saved, clock).forEach { ReviewText(it) }
        ReviewText(
            "No dry run: nlbwmon has none. After Apply the app re-reads uci and procd until a new nlbwmon runs " +
                "with what uci holds, for up to 10 s."
        )
        store.outcome?.takeIf { tried && !it.ok }?.let { o ->
            o.lines.forEach { Text(it, style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 6.dp)) }
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton(
            when {
                store.applying -> "Applying…"
                count == 1 -> "Apply 1 change"
                else -> "Apply $count changes"
            },
            enabled = !store.applying && count > 0,
            onClick = { tried = true; onApply() },
        )
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(enabled = !store.applying, onClick = onRevertAll),
            contentAlignment = Alignment.Center,
        ) { Text("Discard all", style = sans(13f, 600, Wrt.TextSecondary)) }
    }
}

/** What Apply does beyond the lines: what nlbwmon deletes, what moves, what the Clients strip then counts. */
internal fun reviewNotes(
    s: UsageState,
    want: UsageSwitches,
    saved: UsageSwitches,
    clock: com.vivekkaushik.wrtpulse.ops.RouterDay,
): List<String> = buildList {
    val oldInterval = Usage.parseInterval(s.config.effectiveInterval)
    val cur = oldInterval?.let { Usage.periodStart(it, clock, 0) }
    if (want.daily && !saved.daily) {
        add(
            "nlbwmon's counter starts again at 0 for today. As it stops it writes this period so far as " +
                (cur?.let { Usage.isoDate(it) } ?: "its file") + ", and nlbw keeps reading that file: the page counts it in " +
                "This period as one block, not split into days. From then on each day is a period of its own, cut at " +
                "00:00 UTC (${Usage.dayCut(clock)} here)."
        )
        add(
            "The \"this period\" figures on Clients then mean this calendar month: today's counter plus the month's " +
                "earlier days, read when Clients opens."
        )
        if (oldInterval is NlbwInterval.Monthly && oldInterval.day != 1) {
            add(
                "Your periods start on day ${oldInterval.day} of the month. With daily periods This period and Last " +
                    "period here are calendar months, and going back to monthly periods starts them on the 1st."
            )
        }
    }
    if (!want.daily && saved.daily) {
        add(
            "nlbwmon goes back to monthly periods from the 1st, ${Usage.MONTHLY_GENERATIONS} kept. This month's day " +
                "files stay and nlbw still reads them: the page adds them into the month."
        )
    }
    // database_cleanup runs as nlbwmon starts, under the new interval and generations.
    val newInterval = if (want.daily) Usage.parseInterval("${Usage.isoDate(Usage.stamp(clock.today))}/1") else if (want.daily != saved.daily) Usage.parseInterval("1") else oldInterval
    val gens = if (want.daily != saved.daily) (if (want.daily) Usage.DAILY_GENERATIONS else Usage.MONTHLY_GENERATIONS) else s.config.effectiveGenerations
    if (newInterval != null) {
        val doomed = Usage.cleanup(s.files, newInterval, gens, clock)
        if (doomed.isNotEmpty()) {
            add(
                "As it starts, nlbwmon deletes every period file dated ${Usage.isoDate(Usage.periodStart(newInterval, clock, -(gens.toIntOrNull() ?: 0)))} " +
                    "or earlier: ${doomed.size} here (" + doomed.take(4).joinToString(", ") { Usage.isoDate(it.stamp) } +
                    (if (doomed.size > 4) ", …" else "") + "). Their usage is gone after Apply."
            )
        } else if (want.daily != saved.daily) {
            add("No period file is old enough for nlbwmon to delete as it starts.")
        }
    }
    val bytes = Usage.filesBytes(s)
    val size = if (bytes >= 1_000_000) "%.1f MB".format(bytes / 1e6) else "${(bytes / 1000).coerceAtLeast(if (bytes > 0) 1 else 0)} KB"
    if (want.flash && !saved.flash) {
        add(
            "Copies ${s.fileCount} period file${if (s.fileCount == 1) "" else "s"} ($size) from ${s.directory} to " +
                "${Usage.FLASH_DIR}" + (s.flashFreeKb?.let { "; /etc has ${it / 1024} MB free" } ?: "") + ". The copies left in " +
                "${s.directory} are in RAM and go at the next reboot. A firmware upgrade doesn't keep ${Usage.FLASH_DIR} " +
                "unless it is listed in /etc/sysupgrade.conf."
        )
        val free = s.flashFreeKb
        if (free != null && bytes / 1024 > free) add("That is more than /etc has free: the copy will fail part-way.")
    }
    if (!want.flash && saved.flash) {
        add(
            "Copies the period files to ${Usage.RAM_DIR}, which is RAM: from then on a reboot loses them. The files in " +
                "${s.directory} ($size) stay on flash; the app doesn't delete them."
        )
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
