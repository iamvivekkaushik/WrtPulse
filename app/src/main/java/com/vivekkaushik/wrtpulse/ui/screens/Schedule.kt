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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.Client
import com.vivekkaushik.wrtpulse.data.FirewallStore
import com.vivekkaushik.wrtpulse.data.Pause
import com.vivekkaushik.wrtpulse.data.TimeStore
import com.vivekkaushik.wrtpulse.data.TimeText
import com.vivekkaushik.wrtpulse.data.ZoneMismatch
import com.vivekkaushik.wrtpulse.ops.SchedWindow
import com.vivekkaushik.wrtpulse.ops.Schedules
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.LiveRefresh
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.SignalBars
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The router's clock and NTP are re-read this often while the editor is open. */
private const val SCHEDULE_CLOCK_REFRESH_MS = 30_000L

/**
 * Clients › card › Schedule (design 07): one client's bedtime windows. Each window is days,
 * from and to, and a switch; it is staged in the firewall store like every other firewall
 * change and goes out through the same Review & Apply. The router's clock is what decides
 * when a window starts, so it is shown here, with its NTP and a way to Time.
 */
@Composable
fun ScheduleScreen(
    mac: String,
    client: Client?,
    store: FirewallStore?,
    time: TimeStore?,
    latencyMs: Int,
    onBack: () -> Unit,
    onOpenTime: () -> Unit,
    onApplied: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var reviewOpen by remember { mutableStateOf(false) }
    BackHandler(onBack = onBack)
    BackHandler(enabled = reviewOpen) { if (store?.applying != true) reviewOpen = false }
    // Read afresh on the way in: the firewall store may have been read long ago, or never.
    LaunchedEffect(store) { store?.load() }
    LiveRefresh(time, SCHEDULE_CLOCK_REFRESH_MS)
    var elapsed by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            elapsed = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val m = mac.lowercase()
    val name = client?.name ?: m
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.schedule_title), onBack) {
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
                Text(stringResource(R.string.schedule_connect), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }
        val windows = store.schedule(m)
        val routerNow = time?.time?.clock?.at(elapsed)
        // The header says where the device stands now, so it reads the router's own rules, as the
        // Clients list does, and not what is staged: a staged window cuts nothing off yet.
        val onRouter = store.schedules[m]
        val state = Schedules.state(onRouter?.windows.orEmpty(), onRouter?.rules.orEmpty(), routerNow)
        // The window open for editing: the one tapped, else the first.
        var tapped by remember(m) { mutableStateOf<Int?>(null) }
        val openN = tapped?.takeIf { n -> windows.any { it.n == n } } ?: windows.firstOrNull()?.n
        fun stage(list: List<SchedWindow>) = store.stageSchedule(m, list)
        fun update(w: SchedWindow) = stage(windows.map { if (it.n == w.n) w else it })

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ClientHeader(client, m, Schedules.tag(state), state.active)
            val engine = store.engine?.engine
            when {
                !store.loaded -> Text(
                    store.error?.resolve() ?: stringResource(R.string.schedule_reading),
                    style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                )
                engine == "fw3" -> Text( // i18n-keep: the engine's name
                    stringResource(R.string.schedule_fw3),
                    style = sans(12f, 400, Wrt.Red, lineHeight = 17.sp),
                )
                else -> {
                    SectionLabel(stringResource(R.string.schedule_no_internet), tracking = 0.14, modifier = Modifier.padding(top = 4.dp))
                    if (windows.isEmpty()) {
                        Text(
                            stringResource(R.string.schedule_none, name),
                            style = sans(12f, 400, Wrt.TextDim, lineHeight = 17.sp),
                        )
                    }
                    val overlaps = Schedules.overlaps(windows)
                    windows.forEach { w ->
                        if (w.n == openN) {
                            WindowEditor(
                                mac = m,
                                w = w,
                                overlapsWith = overlaps[w.n].orEmpty().mapNotNull { n -> windows.firstOrNull { it.n == n } },
                                onChange = ::update,
                                onRemove = { stage(windows.filterNot { it.n == w.n }) },
                            )
                        } else {
                            WindowRow(w, onOpen = { tapped = w.n }, onToggle = { update(w.copy(enabled = !w.enabled)) })
                        }
                    }
                    if (windows.size < Schedules.MAX_WINDOWS) {
                        DashedButton(stringResource(if (windows.isEmpty()) R.string.schedule_add_window else R.string.schedule_add_another)) {
                            val w = Schedules.newWindow(store.nextWindowNumber(m), windows)
                            stage(windows + w)
                            tapped = w.n
                        }
                    }
                    // What the last Apply found, when it carried this client's schedule; a rollback
                    // by the router's watcher is told there too, so another Apply's never shows here.
                    store.scheduleOutcome?.takeIf { m in it.macs }?.let { o -> OutcomeLines(o.ok, o.lines.map { it.resolve() }) }
                    RouterClockRow(time, routerNow, onOpenTime)
                    if (time != null) ClockWarnings(time, windows, elapsed, onOpenTime)
                    Text(
                        stringResource(R.string.schedule_established),
                        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
        val pending = store.schedulePending(m)
        if (pending > 0) {
            val problems = windows.mapNotNull { Schedules.problem(it) }
            FormActionBar(
                pendingCount = pending,
                countLabel = stringResource(R.string.schedule_unsaved),
                saveLabel = stringResource(R.string.common_review_apply),
                saveEnabled = problems.isEmpty() && !store.applying,
                onCancel = { store.revertSchedule(m) },
                onSave = { reviewOpen = true },
            )
        }
    }
    SheetHost(visible = reviewOpen && store != null, onDismiss = { if (store?.applying != true) reviewOpen = false }) {
        if (store != null) {
            val others = store.pendingCount - store.schedulePending(m)
            FirewallReviewSheet(
                store = store,
                note = if (others > 0) pluralStringResource(R.plurals.schedule_batch_others, others, others) else null,
                onApply = {
                    scope.launch {
                        if (store.apply()) {
                            reviewOpen = false
                            onApplied()
                        }
                    }
                },
                onRevertAll = { store.revert(); reviewOpen = false },
            )
        }
    }
}

/** The client this schedule is for: its link, name and address, and where its windows stand now. */
@Composable
private fun ClientHeader(client: Client?, mac: String, tag: UiText?, active: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        when {
            client == null -> Icon(WrtIcons.Clients, null, Modifier.size(15.dp), tint = Wrt.TextTertiary)
            client.bars > 0 -> SignalBars(client.bars, client.barColor)
            client.wired -> Icon(WrtIcons.Ethernet, stringResource(R.string.schedule_cd_wired), Modifier.size(16.dp), tint = Wrt.Green)
            else -> Icon(WrtIcons.Clients, stringResource(R.string.schedule_cd_offline), Modifier.size(15.dp), tint = Wrt.TextTertiary)
        }
        Column(Modifier.weight(1f)) {
            Text(client?.name ?: mac, style = sans(13.5f, 650), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(client?.ip?.takeIf { it != "—" }, mac).joinToString(" · "),
                style = mono(9f, 500, Wrt.TextDim),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        if (tag != null) {
            val color = if (active) Wrt.Amber else Wrt.AccentInk
            MonoTag(tag.resolve().uppercase(), color = color, border = color.copy(alpha = 0.45f), size = 9.5f)
        }
    }
}

/** The open window: days, from and to, its switch, and the rules it is written as. */
@Composable
private fun WindowEditor(
    mac: String,
    w: SchedWindow,
    overlapsWith: List<SchedWindow>,
    onChange: (SchedWindow) -> Unit,
    onRemove: () -> Unit,
) {
    var renaming by remember { mutableStateOf(false) }
    // Which time the dialog sets: true for "from", false for "to".
    var picking by remember { mutableStateOf<Boolean?>(null) }
    if (renaming) {
        WrtInputDialog(
            title = stringResource(R.string.schedule_rename_title),
            label = stringResource(R.string.schedule_rename_label),
            initial = w.label,
            confirmLabel = stringResource(R.string.schedule_rename_save),
            onDismiss = { renaming = false },
            onConfirm = { value ->
                renaming = false
                onChange(w.copy(label = Schedules.cleanLabel(value)))
            },
        )
    }
    picking?.let { from ->
        TimeDialog(
            title = stringResource(if (from) R.string.schedule_time_from else R.string.schedule_time_to),
            confirmLabel = stringResource(if (from) R.string.schedule_set_from else R.string.schedule_set_to),
            initial = if (from) w.from else w.to,
            onDismiss = { picking = null },
            onConfirm = { t ->
                picking = null
                onChange(if (from) w.copy(from = t) else w.copy(to = t))
            },
        )
    }
    val problem = Schedules.problem(w)
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(WrtIcons.Clock, null, Modifier.size(14.dp), tint = if (w.enabled) Wrt.AccentInk else Wrt.TextTertiary)
            Row(
                Modifier.weight(1f).clickable { renaming = true },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    w.label.ifEmpty { stringResource(R.string.schedule_window_title, w.n) },
                    style = sans(13.5f, 600, if (w.enabled) Wrt.TextPrimary else Wrt.TextSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(WrtIcons.Pencil, stringResource(R.string.schedule_cd_rename), Modifier.size(11.dp), tint = Wrt.TextDim)
            }
            WToggle(w.enabled) { onChange(w.copy(enabled = !w.enabled)) }
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Schedules.DAYS.forEach { d ->
                val on = d in w.days
                Box(
                    Modifier
                        .weight(1f)
                        .height(34.dp)
                        .background(if (on) Wrt.Accent else Color.Transparent, RoundedCornerShape(8.dp))
                        .border(1.dp, if (on) Color.Transparent else Wrt.BorderInput, RoundedCornerShape(8.dp))
                        .clickable { onChange(w.copy(days = if (on) w.days - d else w.days + d)) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(Schedules.twoLetter(d).resolve(), style = mono(10f, 600, if (on) Wrt.OnAccent else Wrt.TextDim))
                }
            }
        }
        Row(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TimeField(stringResource(R.string.schedule_field_from), w.from, Modifier.weight(1f)) { picking = true }
            TimeField(stringResource(R.string.schedule_field_to), w.to, Modifier.weight(1f)) { picking = false }
        }
        if (problem != null) {
            Text(problem.resolve(), style = mono(10f, 500, Wrt.Red, lineHeight = 15.sp), modifier = Modifier.padding(top = 9.dp))
        } else {
            val lead = stringResource(
                when {
                    Schedules.pastMidnight(w) -> R.string.schedule_lead_two
                    w.to == Schedules.MIDNIGHT -> R.string.schedule_lead_midnight
                    else -> R.string.schedule_lead_one
                }
            )
            Text(
                (listOf(lead) + Schedules.explain(mac, w).map { "  $it" }).joinToString("\n"),
                style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 9.dp),
            )
        }
        if (overlapsWith.isNotEmpty()) {
            Text(
                stringResource(R.string.schedule_overlaps, Schedules.commaList(overlapsWith.map(Schedules::title)).resolve()),
                style = sans(11f, 400, Wrt.AmberText, lineHeight = 16.sp),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            FlexSpacer()
            Text(
                stringResource(R.string.schedule_remove),
                style = sans(11.5f, 600, Wrt.Red),
                modifier = Modifier.clickable(onClick = onRemove).padding(vertical = 6.dp, horizontal = 2.dp),
            )
        }
    }
}

/** A closed window: its name, switch and one line. A tap opens it. */
@Composable
private fun WindowRow(w: SchedWindow, onOpen: () -> Unit, onToggle: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(WrtIcons.Clock, null, Modifier.size(14.dp), tint = Wrt.TextTertiary)
            Text(
                w.label.ifEmpty { stringResource(R.string.schedule_window_title, w.n) },
                style = sans(13.5f, 600, if (w.enabled) Wrt.TextPrimary else Wrt.TextSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            WToggle(w.enabled, onToggle)
        }
        Text(
            UiText.res(R.string.common_list_dot, Schedules.daysLabel(w.days), "${w.from}–${w.to}").let {
                if (w.enabled) it else UiText.res(R.string.common_list_dot, it, UiText.res(R.string.common_off))
            }.resolve(),
            style = mono(10f, 500, Wrt.TextTertiary),
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
internal fun TimeField(label: String, value: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .height(40.dp)
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Text(label, style = mono(9.5f, 500, Wrt.TextDim))
        Text(value, style = mono(13f, 650))
    }
}

/** The design's dashed "Add another window". */
@Composable
internal fun DashedButton(text: String, onClick: () -> Unit) {
    val dash = Wrt.BorderInput
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRoundRect(
                    color = dash,
                    style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
                    cornerRadius = CornerRadius(13.dp.toPx()),
                )
            }
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(WrtIcons.Plus, null, Modifier.size(15.dp), tint = Wrt.TextTertiary)
        Spacer(Modifier.width(8.dp))
        Text(text, style = sans(12.5f, 600, Wrt.TextTertiary))
    }
}

/** What decides when a window starts: the router's clock, its zone and NTP. A tap opens Time. */
@Composable
internal fun RouterClockRow(time: TimeStore?, routerNow: java.time.LocalDateTime?, onOpenTime: () -> Unit) {
    val t = time?.time
    RouterClockRow(
        when {
            t != null && routerNow != null -> "${Pause.clock(routerNow)} · ${t.clock.zoneLabel.resolve()}"
            time?.error != null -> stringResource(R.string.schedule_clock_error, time.error?.resolve().orEmpty())
            else -> stringResource(R.string.common_reading)
        },
        ntp = t?.ntp?.enabled,
        onOpenTime = onOpenTime,
    )
}

/** The same row from a clock read elsewhere — System › Schedules' demo. [onOpenTime] null: no tap. */
@Composable
internal fun RouterClockRow(text: String, ntp: Boolean?, onOpenTime: (() -> Unit)?) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
            .clickable(enabled = onOpenTime != null) { onOpenTime?.invoke() }
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.schedule_clock_decides), style = mono(10f, 500, Wrt.TextDim))
            Text(
                text,
                style = mono(11.5f, 600),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        if (ntp != null) {
            val color = if (ntp) Wrt.Green else Wrt.Amber
            MonoTag(stringResource(if (ntp) R.string.schedule_ntp_on else R.string.schedule_ntp_off), color = color, border = color.copy(alpha = 0.45f), size = 9.5f)
        }
        if (onOpenTime != null) Icon(WrtIcons.ChevronRight, stringResource(R.string.schedule_cd_time), Modifier.size(13.dp), tint = Wrt.TextDim)
    }
}

/**
 * When the router's clock cannot be taken at its word — NTP off, or a zone other than this
 * phone's — say what that does to the windows, with both clocks and the way to Time.
 */
@Composable
internal fun ClockWarnings(time: TimeStore, windows: List<SchedWindow>, elapsed: Long, onOpenTime: () -> Unit) {
    val t = time.time ?: return
    val notes = buildList {
        if (!t.ntp.enabled) {
            add(UiText.res(R.string.schedule_warn_ntp))
        }
        when (time.mismatch()) {
            ZoneMismatch.OFFSET -> {
                val apart = time.apartSec() ?: 0
                val zone = t.zone.zonename ?: t.zone.effective
                val span = TimeText.span(apart.toLong())
                val first = windows.firstOrNull { it.enabled && Schedules.problem(it) == null }
                val example = first?.let { w ->
                    Pause.parse("2000-01-01T${w.from}:00")?.plusSeconds(apart.toLong())?.let { w.from to Pause.clock(it) } // i18n-keep: an ISO date-time to parse
                }
                add(
                    when {
                        example == null -> UiText.res(if (apart > 0) R.string.schedule_warn_behind else R.string.schedule_warn_ahead, zone, span)
                        else -> UiText.res(
                            if (apart > 0) R.string.schedule_warn_behind_example else R.string.schedule_warn_ahead_example,
                            zone, span, example.first, example.second,
                        )
                    }
                )
            }
            ZoneMismatch.RULES -> add(UiText.res(R.string.schedule_warn_rules))
            ZoneMismatch.NONE -> Unit
        }
    }
    if (notes.isEmpty()) return
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.Amber.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
            .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(13.dp))
            .padding(horizontal = 13.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(WrtIcons.Warning, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Wrt.Amber)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                notes.forEach { Text(it.resolve(), style = sans(12f, 400, Wrt.AmberText, lineHeight = 17.sp)) }
                Text(
                    stringResource(R.string.schedule_open_time),
                    style = sans(12f, 650, Wrt.AccentInk),
                    modifier = Modifier.clickable(onClick = onOpenTime).padding(vertical = 4.dp),
                )
            }
        }
    }
    ClockCard(time, t, elapsed)
}

@Composable
internal fun OutcomeLines(ok: Boolean, lines: List<String>) {
    val color = if (ok) Wrt.AccentInk else Wrt.Red
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
            .background(color.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        lines.forEach { Text(it, style = mono(10.5f, 500, if (ok) Wrt.AccentBody else Wrt.Red, lineHeight = 16.sp)) }
    }
}

/** A time typed in, `21:00` — or `2100`, since a number pad may have no colon. [confirmLabel]: "Set from". */
@Composable
internal fun TimeDialog(title: String, confirmLabel: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    val parsed = Schedules.typedTime(value)
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp),
        ) {
            Text(title, style = sans(15f, 650))
            Text(
                stringResource(R.string.schedule_time_hint),
                style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 16.sp),
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .border(1.dp, if (value.isNotBlank() && parsed == null) Wrt.Red else Wrt.BorderInput, RoundedCornerShape(10.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = value,
                    onValueChange = { value = it.filter { c -> c.isDigit() || c == ':' || c == '.' }.take(5) },
                    textStyle = mono(15f, 600),
                    singleLine = true,
                    cursorBrush = SolidColor(Wrt.AccentInk),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                when {
                    value.isBlank() -> " "
                    parsed == null -> stringResource(R.string.schedule_time_invalid)
                    else -> "→ $parsed"
                },
                style = mono(10.5f, 500, if (parsed == null) Wrt.Red else Wrt.TextDim),
                modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(Modifier.height(12.dp))
            PrimaryButton(confirmLabel, enabled = parsed != null) {
                parsed?.let(onConfirm)
            }
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.common_cancel), onClick = onDismiss)
        }
    }
}
