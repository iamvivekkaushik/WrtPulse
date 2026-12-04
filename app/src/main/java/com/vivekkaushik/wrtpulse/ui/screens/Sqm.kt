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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.data.SpeedPhase
import com.vivekkaushik.wrtpulse.data.SqmCpu
import com.vivekkaushik.wrtpulse.data.SqmStore
import com.vivekkaushik.wrtpulse.data.SqmTest
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Sqm
import com.vivekkaushik.wrtpulse.ops.SqmDraft
import com.vivekkaushik.wrtpulse.ops.SqmState
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Internet & WAN › Smart queue (design 08): one sqm-scripts queue — on or off, the interface it
 * shapes, its queue discipline and its two rates — staged with Review & Apply, and sized from
 * the router-side speed test with 90% of what it measured offered as the rates.
 */
@Composable
fun SqmScreen(store: SqmStore?, latencyMs: Int, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reviewOpen by remember { mutableStateOf(false) }
    var installOpen by remember { mutableStateOf(false) }
    // Back closes the review first, rather than leaving the page under it.
    androidx.activity.compose.BackHandler(enabled = reviewOpen) { reviewOpen = false }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
            FormTopBar("Smart queue (SQM)", onBack) {
                Text(
                    "$latencyMs ms",
                    style = mono(10.5f, 500, Wrt.TextTertiary),
                    modifier = Modifier
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            if (store == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Connect to a router to shape its uplink.", style = sans(12f, 500, Wrt.TextDim))
                }
                return@Column
            }
            // One read on arrival; the queue changes only when something writes it, so no timer.
            androidx.compose.runtime.LaunchedEffect(store) { store.load() }
            PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying) store.load() }) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val s = store.state
                    if (s == null) {
                        Text(
                            store.error ?: "reading sqm over ssh…",
                            style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                        )
                        ReadCommand()
                    } else {
                        store.error?.let { Text("Couldn't re-read the router: $it", style = mono(9.5f, 500, Wrt.Red)) }
                        store.outcome?.let { OutcomeLine(it.ok, it.message) }
                        if (!s.installed) {
                            InstallOffer { installOpen = true }
                            ReadCommand()
                        } else {
                            QueueForm(store, s)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
            if (store.pendingCount > 0) {
                FormActionBar(
                    pendingCount = store.pendingCount,
                    countLabel = "Unsaved queue",
                    saveLabel = "Review & Apply",
                    saveEnabled = !store.applying && store.testing == null,
                    onCancel = { store.revert() },
                    onSave = { reviewOpen = true },
                )
            }
        }
        if (store != null) {
            SheetHost(visible = reviewOpen, onDismiss = { reviewOpen = false }) {
                SqmReviewSheet(
                    store = store,
                    // Apply runs in the store's scope; leaving the page only stops this wait.
                    onApply = { scope.launch { if (store.startApply().await()) reviewOpen = false } },
                    onRevertAll = { store.revert(); reviewOpen = false },
                )
            }
            if (installOpen) {
                PackageInstallDialog(
                    title = "Install ${Sqm.PACKAGE}?",
                    blurb = "Adds sqm-scripts, which shapes the WAN with cake so a busy line keeps its latency. Its " +
                        "own config has its one queue switched off (enabled '0'), so nothing is shaped until a queue " +
                        "here is applied. An older /etc/config/sqm left on the router would apply instead; the page " +
                        "re-reads after.",
                    plan = store::planInstall,
                    install = store::install,
                    onDismiss = { installOpen = false },
                    command = Commands.SQM_INSTALL,
                )
            }
        }
    }
}

/** Everything below the outcome line once sqm-scripts is there. */
@Composable
private fun QueueForm(store: SqmStore, s: SqmState) {
    val want = store.draft() ?: return
    val saved = store.saved() ?: return
    val editable = !store.applying
    val ops = store.ops()

    ShapeCard(
        on = want.on,
        edited = want.on != saved.on,
        readBack = readBack(s, saved),
        enabled = editable,
    ) { store.setOn(!want.on) }
    store.bootNote()?.let { AmberLine(it) }
    if (s.uncommitted > 0) {
        NoteCard(
            "uci holds ${s.uncommitted} sqm change${if (s.uncommitted == 1) "" else "s"} nobody committed. The " +
                "fields show them; Apply commits them with the queue, and a reboot drops them."
        )
    }

    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                FieldLabel("INTERFACE")
                FormSelect(want.device.ifEmpty { "—" }, Sqm.devices(s, want.device)) { store.setDevice(it) }
            }
            Column(Modifier.weight(1f)) {
                FieldLabel("QUEUE DISCIPLINE")
                FormSelect(want.qdisc, (Sqm.QDISCS + saved.qdisc + want.qdisc).distinct()) { store.setQdisc(it) }
            }
        }
        Text(
            "${Sqm.deviceHint(s, want.device)} · ${Sqm.scriptOf(s, want)}",
            style = mono(10f, 500, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(top = 7.dp),
        )
    }
    if (want.device.isNotEmpty() && Sqm.safeDevice(want.device) && !Sqm.present(s, want.device)) {
        AmberLine("${want.device} doesn't exist on the router right now. sqm starts its queue when the interface comes up.")
    }
    if (s.hwOffload && (want.on || saved.on)) AmberLine(HW_OFFLOAD_NOTE)
    store.otherQueues().takeIf { it.isNotEmpty() }?.let { others ->
        val text = "Other queues in uci: " + others.joinToString("; ") { q ->
            "sqm.${q.section} on ${q.device?.ifEmpty { null } ?: "no interface"}, ${if (q.on) "on" else "off"}"
        } + ". Apply leaves them as they are."
        if (others.any { it.on }) AmberLine(text)
        else Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(horizontal = 2.dp))
    }

    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RateField("DOWNLOAD · KBIT/S", want.download, want.download != saved.download, editable, Modifier.weight(1f)) {
                store.setDownload(it)
            }
            RateField("UPLOAD · KBIT/S", want.upload, want.upload != saved.upload, editable, Modifier.weight(1f)) {
                store.setUpload(it)
            }
        }
        Text(
            "Whole kbit/s, as sqm-scripts takes them. 0 leaves that direction unshaped.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(top = 7.dp),
        )
    }
    store.problems().forEach { ProblemCard(it) }

    SpeedCard(store, s) { store.startTest() }

    Text(
        "cake works on every packet, on the CPU. If a test with the queue on pins it at 100%, lower the limits.",
        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 16.sp),
        modifier = Modifier.padding(horizontal = 2.dp),
    )

    // What Apply will write, before it runs; with nothing staged, the read the fields show.
    if (ops.isNotEmpty()) {
        CodeBlock(ops.map { "uci $it" }, listOf("on apply: uci commit sqm && ${Commands.sqmService(want.on)}"))
    } else {
        ReadCommand()
    }
}

/** Hardware flow offloading and a queue, on the page and in the review. */
private const val HW_OFFLOAD_NOTE =
    "Hardware flow offloading is on (Firewall & security), so the flows its engine takes over skip the queue " +
        "and aren't shaped; only the router's own traffic, like the speed test, always goes through it. Switch " +
        "hardware offloading off there for the queue to shape the LAN."

/** What the router has, for the switch's subtitle. */
private fun readBack(s: SqmState, saved: SqmDraft): String {
    val back = when {
        !saved.on -> "Read back: off."
        saved.device in s.running -> "Read back: on, ${saved.qdisc} on ${saved.device}."
        else -> "Read back: on in uci, but no queue runs on ${saved.device}."
    }
    return "$back Applying restarts sqm; no reboot."
}

/** The design's top card: the queue on or off, with what the router read back. */
@Composable
private fun ShapeCard(on: Boolean, edited: Boolean, readBack: String, enabled: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (on || edited) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(if (on) Wrt.Accent.copy(alpha = 0.05f) else Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Shape this uplink", style = sans(13.5f, 600))
                if (edited) MonoTag("EDITED", color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
            }
            Text(readBack, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 2.dp))
        }
        WToggle(on, if (enabled) onToggle else null)
    }
}

/** A rate in kbit/s, with what it is in Mbit/s beside it, and a dot once it differs from the router's. */
@Composable
private fun RateField(
    label: String,
    value: String,
    edited: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onChange: (String) -> Unit,
) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FieldLabel(label)
            if (edited) StatusDot(Wrt.AccentInk, 5.dp)
        }
        FormTextField(value, { if (enabled) onChange(it) }) {
            Text(Sqm.mbpsLabel(value), style = mono(9.5f, 500, Wrt.TextDim), maxLines = 1, softWrap = false)
        }
    }
}

/** Size from a speed test: the router's own run, 90% of it offered, and how busy its CPU was. */
@Composable
private fun SpeedCard(store: SqmStore, s: SqmState, onRun: () -> Unit) {
    val t = store.test
    val running = store.testing
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Size from a speed test", style = sans(13f, 600))
                Text(
                    "router-side · up to ${Commands.SPEEDTEST_UP_BYTES / 1_000_000} MB each way",
                    style = mono(9.5f, 500, Wrt.TextDim),
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            val enabled = running == null && !store.applying
            val shape = RoundedCornerShape(9.dp)
            Box(
                Modifier
                    .alpha(if (enabled || running != null) 1f else 0.5f)
                    .border(1.dp, Wrt.BorderInput, shape)
                    .clickable(enabled = enabled, onClick = onRun)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    when (running) {
                        SpeedPhase.Download -> "Downloading…"
                        SpeedPhase.Upload -> "Uploading…"
                        null -> if (t == null) "Run test" else "Run again"
                    },
                    style = sans(12f, 600, Wrt.TextPrimary),
                    maxLines = 1,
                )
            }
        }
        if (t != null && running == null) TestResult(store, t, s.cpus)
        if (t == null && running == null) {
            Text(
                "The router downloads up to ${Commands.SPEEDTEST_UP_BYTES / 1_000_000} MB from " +
                    "${Commands.SPEEDTEST_HOST} and uploads as much back, ${Commands.SPEEDTEST_SECONDS} s each at most. " +
                    "This uses your internet data.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            )
        }
        TestCommand()
    }
}

@Composable
private fun TestResult(store: SqmStore, t: SqmTest, cpus: Int?) {
    val r = t.result
    if (r.error != null) {
        Text(r.error, style = sans(11.5f, 500, Wrt.Red))
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        PlanLine(
            if (t.queueOn) "Measured, queue running" else "Measured, no queue",
            down = r.downMbps.toDouble(),
            up = r.upMbps.toDouble().takeIf { r.hasUpload },
            strong = false,
        )
        if (!t.queueOn) {
            PlanLine(
                "About 90% of that",
                down = t.downKbit?.let { it / 1000.0 },
                up = t.upKbit?.let { it / 1000.0 },
                strong = true,
            )
        }
    }
    val sampled = r.downCpuPct != null || r.upCpuPct != null
    val offered = t.downKbit != null || t.upKbit != null
    val fits = store.testFits()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            if (!sampled) "router CPU during the test · not sampled"
            else "router CPU during the test · ${r.cpuPct}%" + (cpus?.takeIf { it > 1 }?.let { " · average of $it cores" } ?: ""),
            style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp),
            modifier = Modifier.weight(1f),
        )
        if (offered && fits) {
            Box(
                Modifier
                    .alpha(if (store.applying) 0.5f else 1f)
                    .background(Wrt.Accent, RoundedCornerShape(9.dp))
                    .clickable(enabled = !store.applying) { store.useTest() }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) { Text("Use these", style = sans(12f, 650, Wrt.OnAccent), maxLines = 1) }
        }
    }
    when (t.cpuNote(cpus)) {
        SqmCpu.ALL_CORES -> AmberLine(
            "The router's CPU was at ${r.cpuPct}% during the test, so these numbers may be its own limit, not the " +
                "line's, and it may not shape at these rates: cake needs CPU for every packet too."
        )
        SqmCpu.ONE_CORE -> AmberLine(
            "The test kept about one of the router's $cpus cores busy (${r.cpuPct}% across all of them). If that " +
                "core was at its limit, these numbers may be the router's, not the line's, and it may not shape at " +
                "these rates: cake needs CPU for every packet too."
        )
        null -> Unit
    }
    if (t.queueOn) {
        AmberLine(
            "A queue was running during the test, so this is its limit, not the line's, and nothing is offered from " +
                "it. Switch the queue off and apply, then test again to size it."
        )
    } else if (offered && !fits) {
        // The page is on another link's queue, a backup uplink's say: the test didn't measure that line.
        val shapes = store.draft()?.device?.ifEmpty { null } ?: "no interface"
        AmberLine(
            t.device?.let {
                "The test measured $it, which holds the default route, and this queue shapes $shapes, so nothing " +
                    "is offered for it. Pick $it above to size a queue there."
            } ?: "The test didn't go out by $shapes, so nothing is offered for it."
        )
    } else if (r.uploadError != null) {
        AmberLine("${r.uploadError} Use these sets the download only.")
    }
}

/** "Measured, no queue   ↓ 94.2 ↑ 18.7 Mbps", the design's two plan rows. */
@Composable
private fun PlanLine(label: String, down: Double?, up: Double?, strong: Boolean) {
    fun rate(v: Double?) = v?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "—"
    val weight = if (strong) 650 else 550
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = mono(10.5f, 500, if (strong) Wrt.TextSecondary else Wrt.TextDim), maxLines = 1)
        FlexSpacer()
        Text("↓ ${rate(down)}", style = mono(12.5f, weight, Wrt.AccentInk), maxLines = 1)
        Spacer(Modifier.size(8.dp))
        Text("↑ ${rate(up)}", style = mono(12.5f, weight, Wrt.Blue), maxLines = 1)
        Spacer(Modifier.size(5.dp))
        Text("Mbps", style = mono(9f, 500, Wrt.TextDim), maxLines = 1)
    }
}

/** The speed test's commands: the download's fetch, and all four in full a tap away. */
@Composable
private fun TestCommand() {
    var full by remember { mutableStateOf(false) }
    if (!full) {
        CodeLine("curl http://${Commands.SPEEDTEST_HOST}/__down", onView = { full = true })
    } else {
        Column(Modifier.clickable { full = false }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CodeLine(Commands.speedtestDownload())
            CodeLine(Commands.speedtestPrepareUpload())
            CodeLine(Commands.speedtestUpload())
            CodeLine(Commands.SPEEDTEST_CLEANUP)
        }
    }
}

/** sqm-scripts isn't installed: nothing to shape with. */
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
            Text("sqm-scripts isn't installed", style = sans(12.5f, 600))
            Text(
                "Without it the router can't shape the WAN, and a busy line's latency climbs. Install " +
                    "${Sqm.PACKAGE} to set a smart queue here.",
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

/** The read behind the page: `uci -q show sqm`, and the whole command a tap away. */
@Composable
private fun ReadCommand() {
    var full by remember { mutableStateOf(false) }
    if (!full) {
        CodeLine(Commands.SQM_UCI, onView = { full = true })
    } else {
        Box(Modifier.clickable { full = false }) { CodeLine(Commands.SQM_STATE) }
    }
}

@Composable
private fun OutcomeLine(ok: Boolean, message: String) {
    val color = if (ok) Wrt.Green else Wrt.Red
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(
            if (ok) WrtIcons.Check else WrtIcons.Warning,
            null,
            Modifier.padding(top = 1.dp).size(13.dp),
            tint = color,
        )
        Text(message, style = mono(10f, 500, color, lineHeight = 14.sp))
    }
}

/** The design's review: the uci lines, what runs after them, and that there is no dry run. */
@Composable
private fun SqmReviewSheet(store: SqmStore, onApply: () -> Unit, onRevertAll: () -> Unit) {
    val s = store.state ?: return
    val want = store.draft() ?: return
    val t = store.target() ?: return
    val ops = store.ops()
    val problems = store.problems()
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Review changes", style = sans(16f, 650))
            FlexSpacer()
            Text("uci batch · ${ops.size} op${if (ops.size == 1) "" else "s"}", style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            if (want.on) {
                "These run on the router when you apply. Then uci commits sqm, /etc/init.d/sqm is enabled so the " +
                    "queue comes back after a reboot, and sqm restarts, which builds the queue on ${want.device}."
            } else {
                "These run on the router when you apply. Then uci commits sqm, and sqm restarts, which takes the " +
                    "queue off ${want.device}."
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
                .padding(horizontal = 13.dp, vertical = 12.dp),
        ) {
            Text("# sqm", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
            store.diffLines().forEach { (line, added) ->
                Text(line, style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
            }
            Text(
                "uci commit sqm && ${Commands.sqmService(want.on)}",
                style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp),
            )
        }
        ReviewNote(
            "No dry run: sqm-scripts has none. These lines are the preview, what uci changes sqm would list once " +
                "staged. After Apply the app re-reads uci, rc.d and tc until the queue shows at these rates, or " +
                "says what doesn't."
        )
        val existing = t.existing
        when {
            existing == null -> ReviewNote(
                "No queue section names ${want.device} yet, so Apply adds sqm.${t.section}." +
                    s.queues.filter { !it.on && it.tuned }.takeIf { it.isNotEmpty() }?.let { kept ->
                        " Sections that are off but set up for a link of their own (a link layer or qdisc options) " +
                            "are left as they are: " + kept.joinToString(", ") { "sqm.${it.section}" } + "."
                    }.orEmpty()
            )
            existing.device != want.device -> ReviewNote(
                "This reuses sqm.${t.section}, which is switched off, rather than adding a second queue: it moves from " +
                    "${existing.device ?: "no interface"} to ${want.device}."
            )
        }
        if (want.on && s.hwOffload) NoteCard(HW_OFFLOAD_NOTE)
        val others = store.othersOn()
        if (others.isNotEmpty()) {
            ReviewNote(
                "The restart rebuilds every queue, so " +
                    others.joinToString(", ") { (section, device) -> "sqm.$section on $device" } +
                    " resets for a moment too, and keeps shaping."
            )
        }
        if (s.uncommitted > 0) {
            NoteCard(
                "uci already holds ${s.uncommitted} uncommitted sqm change${if (s.uncommitted == 1) "" else "s"} from " +
                    "outside the app. The commit writes ${if (s.uncommitted == 1) "it" else "them"} too."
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
                ops.size == 1 -> "Apply 1 change"
                else -> "Apply ${ops.size} changes"
            },
            enabled = !store.applying && store.testing == null && ops.isNotEmpty() && problems.isEmpty(),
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

// ---- small pieces ----

@Composable
private fun ReviewNote(text: String) {
    Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 10.dp))
}

/** Shell lines in the design's code box: each command after a `$`, then the comments, dim. */
@Composable
private fun CodeBlock(commands: List<String>, comments: List<String>) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgCode, RoundedCornerShape(9.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
    ) {
        commands.forEach { Text("$ $it", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp)) }
        comments.forEach { Text("# $it", style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp)) }
    }
}

@Composable
private fun AmberLine(text: String) {
    Row(Modifier.padding(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(13.dp), tint = Wrt.Amber)
        Text(text, style = sans(10.5f, 400, Wrt.Amber, lineHeight = 15.sp))
    }
}
