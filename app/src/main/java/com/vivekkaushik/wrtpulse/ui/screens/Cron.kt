package com.vivekkaushik.wrtpulse.ui.screens

import android.os.SystemClock
import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.data.CronStore
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.data.Pause
import com.vivekkaushik.wrtpulse.data.TimeStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Cron
import com.vivekkaushik.wrtpulse.ops.CronAction
import com.vivekkaushik.wrtpulse.ops.CronDraft
import com.vivekkaushik.wrtpulse.ops.CronJob
import com.vivekkaushik.wrtpulse.ops.CronOther
import com.vivekkaushik.wrtpulse.ops.CronState
import com.vivekkaushik.wrtpulse.ops.Schedules
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.LiveRefresh
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime

/** A write waiting for its confirm: a job switched on or off, or deleted. */
private data class CronConfirm(val job: CronJob, val delete: Boolean, val on: Boolean = false)

/**
 * System › Schedules (design 23): the app's jobs in root's crontab, a nightly reboot or a Wi-Fi
 * network off for a window, with their next run on the router's clock; Add schedule; and the
 * file's other lines, read-only. The crontab is not a uci file, so nothing is staged: each write
 * shows its exact command first, runs on the tap, and is followed by a re-read of the file.
 */
@Composable
fun CronScreen(store: CronStore?, time: TimeStore?, latencyMs: Int, onBack: () -> Unit, onOpenTime: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    BackHandler(enabled = adding) { if (store?.applying != true) adding = false }
    var elapsed by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            elapsed = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    if (store != null) {
        LaunchedEffect(store) { store.load() }
        LaunchedEffect(time) { time?.loadOnce() }
        LiveRefresh(time, 30_000L)
    }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(if (adding) "Add schedule" else "Schedules", { if (adding) adding = false else onBack() }) {
            Text(
                "$latencyMs ms",
                style = mono(10.5f, 500, Wrt.TextTertiary),
                modifier = Modifier
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        if (store == null) {
            // Demo mode: the demo router's crontab, and the add form with its button off.
            val s = Demo.cron
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val clock = (s.routerNow?.let { Pause.clock(it) } ?: "—") + " · " + (s.zonename ?: "UTC")
                if (adding) {
                    AddForm(null, s, s.routerNow, clock, onAdded = {})
                } else {
                    CronList(null, s, s.routerNow, { RouterClockRow(clock, ntp = true, onOpenTime = null) }, onAdd = { adding = true }, onConfirm = {})
                }
                Text(
                    "Demo router. Connect to a router to schedule jobs on it.",
                    style = sans(10.5f, 400, Wrt.TextDim),
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
            }
            return@Column
        }
        val scope = rememberCoroutineScope()
        var confirm by remember { mutableStateOf<CronConfirm?>(null) }
        val s = store.state
        // The router's clock now: Time's read carried forward, else this screen's own `date`.
        val routerNow: LocalDateTime? = time?.time?.clock?.at(elapsed) ?: s?.routerNow
        PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying) store.load() }) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (s == null) {
                    Text(
                        store.error ?: "reading /etc/crontabs/root over ssh…",
                        style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                    )
                    CodeLine(Commands.CRON_STATE)
                } else {
                    store.error?.let { Text("Couldn't re-read the router: $it", style = mono(9.5f, 500, Wrt.Red)) }
                    val clockText = routerNow?.let { "${Pause.clock(it)} · " + (time?.time?.zone?.followedName ?: s.zonename ?: "UTC") }
                    if (adding) {
                        AddForm(store, s, routerNow, clockText ?: "—", onAdded = { adding = false })
                    } else {
                        store.outcome?.let { OutcomeLines(it.ok, it.lines) }
                        CronList(
                            store, s, routerNow,
                            clockRow = {
                                RouterClockRow(time, routerNow, onOpenTime)
                                if (time != null) ClockWarnings(time, emptyList(), elapsed, onOpenTime)
                            },
                            onAdd = { adding = true },
                            onConfirm = { confirm = it },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
        confirm?.let { c ->
            ConfirmWrite(
                c, s, routerNow,
                busy = store.applying,
                onDismiss = { confirm = null },
                onConfirm = {
                    scope.launch {
                        if (c.delete) store.startDelete(c.job).await() else store.startSetEnabled(c.job, c.on).await()
                        confirm = null
                    }
                },
            )
        }
    }
}

/** The status card, the jobs, Add schedule, and the other lines. No store: the demo's, nothing to tap but Add. */
@Composable
private fun CronList(
    store: CronStore?,
    s: CronState,
    now: LocalDateTime?,
    clockRow: @Composable () -> Unit,
    onAdd: () -> Unit,
    onConfirm: (CronConfirm) -> Unit,
) {
    StatusCard(s, clockRow)
    SectionLabel("JOBS", tracking = 0.14, modifier = Modifier.padding(top = 4.dp))
    if (s.jobs.isEmpty()) {
        Text("None yet. The app's jobs show here, each tagged in the file so it can find them.", style = sans(12f, 400, Wrt.TextDim, lineHeight = 17.sp))
    }
    s.jobs.forEach { job -> JobCard(store, s, job, now, onConfirm) }
    if (s.initPresent) DashedButton("Add schedule", onAdd)
    if (s.others.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("ALSO IN THIS FILE", tracking = 0.14)
            FlexSpacer()
            Text("read-only", style = mono(9.5f, 500, Wrt.TextDim))
        }
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                .padding(horizontal = 14.dp, vertical = 4.dp),
        ) {
            s.others.forEachIndexed { i, o ->
                if (i > 0) HorizontalHairlineRow()
                OtherRow(o)
            }
        }
    }
    Text(
        "Jobs run on the router whether or not this app is open, at the router's local time. A Wi-Fi off is saved " +
            "to /etc/config/wireless, so a reboot inside the window keeps the network off until its \"on\" line runs.",
        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
        modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
    )
}

@Composable
private fun HorizontalHairlineRow() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
}

@Composable
private fun StatusCard(s: CronState, clockRow: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            val (dot, title) = when {
                !s.initPresent -> Wrt.Red to "no cron on this router"
                s.running -> Wrt.Green to "cron is running"
                else -> Wrt.Amber to "cron isn't running"
            }
            StatusDot(dot)
            Text(title, style = sans(14f, 650), modifier = Modifier.weight(1f))
            if (s.initPresent) {
                val c = if (s.enabled) Wrt.Green else Wrt.Amber
                MonoTag(if (s.enabled) "ENABLED" else "DISABLED", color = c, border = c.copy(alpha = 0.45f), size = 9.5f)
            }
        }
        val mine = s.jobs.size
        Text(
            if (!s.fileExists) "${Cron.CRONTAB} · not there yet"
            else "${Cron.CRONTAB} · ${s.jobLines} line${if (s.jobLines == 1) "" else "s"} · $mine job${if (mine == 1) "" else "s"} from here",
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
        when {
            !s.initPresent -> Text(
                "${Cron.INIT} is missing. OpenWrt's cron is busybox's crond, part of the base system rather than a " +
                    "package the app can offer, so a router without it needs a firmware that has it.",
                style = sans(11f, 400, Wrt.Red, lineHeight = 16.sp),
                modifier = Modifier.padding(bottom = 6.dp),
            )
            !s.running && s.jobLines == 0 -> Text(
                "cron starts only once /etc/crontabs has a file. Adding a schedule creates it and starts cron.",
                style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp),
                modifier = Modifier.padding(bottom = 6.dp),
            )
            !s.running -> Text(
                "The file has jobs, but crond isn't running, so none of them run. The next write here restarts it.",
                style = sans(11f, 400, Wrt.AmberText, lineHeight = 16.sp),
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }
        clockRow()
        Text(
            "Cron reads the router's clock and zone (System › Time, #16): a wrong zone runs every job at the wrong hour.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun JobCard(store: CronStore?, s: CronState, job: CronJob, now: LocalDateTime?, onConfirm: (CronConfirm) -> Unit) {
    val target = s.targets.firstOrNull { it.section == job.target }
    val busy = store == null || store.applying
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(
                if (job.action == CronAction.REBOOT) WrtIcons.Reboot else WrtIcons.RadioWaves, null,
                Modifier.size(16.dp),
                tint = if (job.enabled) Wrt.AccentInk else Wrt.TextTertiary,
            )
            Text(
                if (job.action == CronAction.REBOOT) "Reboot" else "Wi-Fi off · " + (target?.label ?: job.target.orEmpty()),
                style = sans(14f, 650, if (job.enabled) Wrt.TextPrimary else Wrt.TextSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            WToggle(job.enabled, if (busy) null else { { onConfirm(CronConfirm(job, delete = false, on = !job.enabled)) } })
        }
        Text(
            Cron.summary(job) + if (job.enabled) "" else " · off",
            style = mono(10.5f, 500, Wrt.TextTertiary),
            modifier = Modifier.padding(start = 26.dp, top = 4.dp, bottom = 10.dp),
        )
        HorizontalHairlineRow()
        Row(Modifier.padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val next = Cron.next(job, now)
            Text(
                when {
                    !job.enabled -> "switched off"
                    next == null -> "next run unknown"
                    job.action == CronAction.REBOOT -> "next ${Pause.whenLabel(next.at, now!!).resolve()}"
                    else -> "next ${next.what} ${Pause.whenLabel(next.at, now!!).resolve()}"
                },
                style = mono(10.5f, 600, if (job.enabled) Wrt.AccentInk else Wrt.TextDim),
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Text(Cron.expression(job), style = mono(10f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(
                WrtIcons.Trash, "Delete",
                Modifier.size(16.dp).clickable(enabled = !busy) { onConfirm(CronConfirm(job, delete = true)) },
                tint = Wrt.TextTertiary,
            )
        }
        if (Cron.inWindow(job, now) && target != null) {
            Text(
                if (target.disabled) "Inside the window: ${target.label} is off now (disabled '1')."
                else "Inside the window, but ${target.label} is on: it was added or switched on after the window started.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun OtherRow(o: CronOther) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (o.line.unparsed) o.line.raw.trim()
                else (if (o.line.commented) "#" else "") + listOf(o.line.minute, o.line.hour, o.line.dom, o.line.month, o.line.dow, o.line.command).joinToString(" "),
                style = mono(10.5f, 500, Wrt.TextSecondary),
                modifier = Modifier.weight(1f),
            )
            val c = if (o.mine) Wrt.AccentInk else Wrt.TextTertiary
            MonoTag(if (o.mine) "THIS APP" else "OTHER", color = c, border = c.copy(alpha = 0.45f), size = 9f)
        }
        Text(o.note, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 3.dp))
    }
}

/** The add form: what, which network, days, times, the lines it adds and the command. No store: the demo's, its button off. */
@Composable
private fun AddForm(store: CronStore?, s: CronState, now: LocalDateTime?, clock: String, onAdded: () -> Unit) {
    val scope = rememberCoroutineScope()
    var d by remember {
        mutableStateOf(CronDraft(target = s.targets.firstOrNull { !it.isRadio && it.section.contains("guest") }?.section ?: s.targets.firstOrNull()?.section))
    }
    var picking by remember { mutableStateOf<String?>(null) }
    picking?.let { which ->
        TimeDialog(
            title = if (which == "from") (if (d.action == CronAction.REBOOT) "At" else "From") else "To",
            initial = if (which == "from") d.from else d.to,
            onDismiss = { picking = null },
            onConfirm = { t ->
                picking = null
                d = if (which == "from") d.copy(from = t) else d.copy(to = t)
            },
        )
    }
    FieldLabel("ACTION")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(CronAction.REBOOT to "REBOOT", CronAction.WIFI_OFF to "WI-FI OFF").forEach { (a, label) ->
            val on = d.action == a
            Box(
                Modifier
                    .weight(1f)
                    .height(44.dp)
                    .background(if (on) Wrt.Accent else Color.Transparent, RoundedCornerShape(11.dp))
                    .border(1.dp, if (on) Color.Transparent else Wrt.BorderInput, RoundedCornerShape(11.dp))
                    .clickable {
                        // A reboot at 23:00 by default would be a surprise; each action keeps its own sensible start.
                        d = if (a == CronAction.REBOOT) d.copy(action = a, from = if (d.action == a) d.from else "04:00")
                        else d.copy(action = a, from = if (d.action == a) d.from else "23:00", to = if (d.action == a) d.to else "06:00")
                    },
                contentAlignment = Alignment.Center,
            ) { Text(label, style = mono(11.5f, 650, if (on) Wrt.OnAccent else Wrt.TextTertiary)) }
        }
    }
    if (d.action == CronAction.WIFI_OFF) {
        FieldLabel("NETWORK")
        TargetPicker(s, d.target) { d = d.copy(target = it) }
    }
    FieldLabel(if (d.action == CronAction.REBOOT) "ON" else "OFF DURING")
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Schedules.DAYS.forEach { day ->
            val on = day in d.days
            Box(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .background(if (on) Wrt.Accent else Color.Transparent, RoundedCornerShape(8.dp))
                    .border(1.dp, if (on) Color.Transparent else Wrt.BorderInput, RoundedCornerShape(8.dp))
                    .clickable { d = d.copy(days = if (on) d.days - day else d.days + day) },
                contentAlignment = Alignment.Center,
            ) { Text(Schedules.twoLetter(day), style = mono(10f, 600, if (on) Wrt.OnAccent else Wrt.TextDim)) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TimeField(if (d.action == CronAction.REBOOT) "AT" else "FROM", d.from, Modifier.weight(1f)) { picking = "from" }
        if (d.action == CronAction.WIFI_OFF) TimeField("TO", d.to, Modifier.weight(1f)) { picking = "to" }
    }
    val problems = Cron.problems(d, s)
    if (problems.isEmpty()) Text(Cron.explain(d), style = mono(10f, 500, Wrt.TextDim))
    problems.forEach { Text(it, style = mono(10f, 500, Wrt.Red, lineHeight = 15.sp)) }
    val plan = if (problems.isEmpty()) CronStore.plan(d, s) else null
    if (plan != null) {
        FieldLabel("ADDS TO ${Cron.CRONTAB}")
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
                .background(Wrt.BgCode, RoundedCornerShape(11.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            plan.lines.forEach { Text("+ $it", style = mono(10.5f, 500, Wrt.Green, lineHeight = 16.sp)) }
        }
        CodeLine(Commands.cronRestart())
        var full by remember { mutableStateOf(false) }
        Text(
            if (full) "Hide the whole command" else "Show the whole command",
            style = mono(10f, 600, Wrt.AccentInk),
            modifier = Modifier.clickable { full = !full }.padding(vertical = 2.dp),
        )
        if (full) CodeLine(plan.command)
        Text(
            "No dry run: crond has none. The write appends these lines and leaves every other line as it is; " +
                "then the app re-reads the file and checks crond is running.",
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
        )
    }
    Cron.warnings(d, s).forEach { ProblemCard(it) }
    ClockNote(d, clock, now)
    store?.outcome?.takeIf { !it.ok }?.let { OutcomeLines(it.ok, it.lines) }
    val busy = store?.applying == true
    PrimaryButton(
        if (busy) "Adding…" else "Add schedule",
        enabled = store != null && plan != null && !busy,
    ) {
        if (store == null) return@PrimaryButton
        scope.launch { if (store.startAdd(d).await()) onAdded() }
    }
}

/** The design's amber note: the router's clock decides, and what Wi-Fi off saves. */
@Composable
private fun ClockNote(d: CronDraft, clock: String, now: LocalDateTime?) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.Amber.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
            .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(13.dp))
            .padding(horizontal = 13.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(WrtIcons.Warning, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Wrt.Amber)
        val inside = Cron.inWindow(d, now)
        Text(
            "The router's clock and timezone decide when this runs: now $clock." +
                when (d.action) {
                    CronAction.REBOOT -> " The reboot waits 70 s past the minute and touches /etc/banner first, so a router " +
                        "with no battery clock doesn't come back inside the same minute and reboot again."
                    CronAction.WIFI_OFF -> " The off state is saved to /etc/config, so a reboot inside the window keeps it off." +
                        if (inside) " It is inside the window now: nothing changes until the next off time." else ""
                },
            style = sans(12f, 400, Wrt.AmberText, lineHeight = 17.sp),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TargetPicker(s: CronState, chosen: String?, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val t = s.targets.firstOrNull { it.section == chosen }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .height(46.dp)
                .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                .clickable(enabled = s.targets.isNotEmpty()) { open = true }
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(t?.label ?: "no named network", style = mono(13f, 600), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (t != null) Text(t.section, style = mono(10.5f, 500, Wrt.TextDim))
            Icon(WrtIcons.ChevronDown, null, Modifier.size(12.dp), tint = Wrt.TextDim)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            s.targets.forEach { x ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(x.label, style = mono(12.5f, 500, if (x.section == chosen) Wrt.AccentInk else Wrt.TextPrimary))
                            Text(
                                listOfNotNull(x.section, x.device.ifEmpty { null }, "off now".takeIf { x.disabled }).joinToString(" · "),
                                style = mono(10f, 500, Wrt.TextDim),
                            )
                        }
                    },
                    onClick = { open = false; onPick(x.section) },
                )
            }
        }
    }
    Text(
        "Named sections only: an unnamed one (@wifi-iface[1]) moves when a network is added. Mesh links are left out.",
        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
    )
}

/** A switch or delete: the command, what it leaves behind, then the button. */
@Composable
private fun ConfirmWrite(
    c: CronConfirm,
    s: CronState?,
    now: LocalDateTime?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val ids = c.job.lines.mapNotNull { it.tag }
    val command = if (c.delete) Commands.cronDelete(ids) else Commands.cronSetEnabled(ids, c.on)
    val target = s?.targets?.firstOrNull { it.section == c.job.target }
    val what = if (c.job.action == CronAction.REBOOT) "the reboot" else "Wi-Fi off · ${target?.label ?: c.job.target}"
    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp),
        ) {
            Text(
                when {
                    c.delete -> "Delete $what?"
                    c.on -> "Switch $what on?"
                    else -> "Switch $what off?"
                },
                style = sans(15f, 650),
            )
            SectionLabel("RUNS ON THE ROUTER", size = 9f, tracking = 0.14, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
            CodeLine(command)
            Text(
                when {
                    c.delete -> "Deletes the ${ids.size} line${if (ids.size == 1) "" else "s"} tagged wrtpulse:${c.job.id}, and nothing else."
                    c.on -> "Takes the # off its line${if (ids.size == 1) "" else "s"}, so crond runs ${if (ids.size == 1) "it" else "them"} again."
                    else -> "Puts a # in front of its line${if (ids.size == 1) "" else "s"}: crond skips ${if (ids.size == 1) "it" else "them"}, and the file keeps ${if (ids.size == 1) "it" else "them"} for switching on later."
                } + " Then cron restarts and the app re-reads the file.",
                style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
                modifier = Modifier.padding(top = 10.dp),
            )
            if (!c.on && c.job.action == CronAction.WIFI_OFF && target != null && (target.disabled || Cron.inWindow(c.job, now))) {
                Text(
                    "${target.label} is off now${if (target.disabled) " (disabled '1')" else ""}, and with no \"on\" line to run it " +
                        "stays off. Turn it on in Network › Wi-Fi afterwards.",
                    style = sans(11.5f, 500, Wrt.AmberText, lineHeight = 17.sp),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                when {
                    busy -> "Writing…"
                    c.delete -> "Delete"
                    c.on -> "Switch on"
                    else -> "Switch off"
                },
                color = if (c.delete) Wrt.RedFill else Wrt.Accent,
                textColor = if (c.delete) Wrt.OnRed else Wrt.OnAccent,
                enabled = !busy,
                onClick = onConfirm,
            )
            Spacer(Modifier.height(6.dp))
            GhostButton("Cancel", enabled = !busy, onClick = onDismiss)
        }
    }
}
