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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.CronStore
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.data.Pause
import com.vivekkaushik.wrtpulse.data.TimeStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Cron
import com.vivekkaushik.wrtpulse.ops.CronAction
import com.vivekkaushik.wrtpulse.ops.CronDraft
import com.vivekkaushik.wrtpulse.ops.CronJob
import com.vivekkaushik.wrtpulse.ops.CronMove
import com.vivekkaushik.wrtpulse.ops.CronOther
import com.vivekkaushik.wrtpulse.ops.CronState
import com.vivekkaushik.wrtpulse.ops.Schedules
import com.vivekkaushik.wrtpulse.text.UiText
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
fun CronScreen(store: CronStore?, time: TimeStore?, latencyMs: Int, onBack: (() -> Unit)?, onOpenTime: () -> Unit) {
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
        FormTopBar(
            stringResource(if (adding) R.string.cron_add else R.string.system_row_schedules),
            if (adding) { { adding = false } } else onBack,
        ) {
            Text(
                stringResource(R.string.common_latency_ms, latencyMs),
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
                val clock = (s.routerNow?.let { Pause.clock(it) } ?: "—") + " · " + (s.zonename ?: "UTC") // i18n-keep: the zone's name
                if (adding) {
                    AddForm(null, s, s.routerNow, clock, onAdded = {})
                } else {
                    CronList(null, s, s.routerNow, { RouterClockRow(clock, ntp = true, onOpenTime = null) }, onAdd = { adding = true }, onConfirm = {})
                }
                Text(
                    stringResource(R.string.cron_demo),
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
                        store.error?.resolve() ?: stringResource(R.string.cron_reading),
                        style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                    )
                    CodeLine(Commands.CRON_STATE)
                } else {
                    store.error?.let { Text(stringResource(R.string.cron_reread_error, it.resolve()), style = mono(9.5f, 500, Wrt.Red)) }
                    val clockText = routerNow?.let { "${Pause.clock(it)} · " + (time?.time?.zone?.followedName ?: s.zonename ?: "UTC") } // i18n-keep: the zone's name
                    if (adding) {
                        AddForm(store, s, routerNow, clockText ?: "—", onAdded = { adding = false })
                    } else {
                        store.outcome?.let { o -> OutcomeLines(o.ok, o.lines.map { it.resolve() }) }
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
    SectionLabel(stringResource(R.string.cron_jobs), tracking = 0.14, modifier = Modifier.padding(top = 4.dp))
    if (s.jobs.isEmpty()) {
        Text(stringResource(R.string.cron_jobs_none), style = sans(12f, 400, Wrt.TextDim, lineHeight = 17.sp))
    }
    s.jobs.forEach { job -> JobCard(store, s, job, now, onConfirm) }
    if (s.initPresent) DashedButton(stringResource(R.string.cron_add), onAdd)
    if (s.others.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.cron_also), tracking = 0.14)
            FlexSpacer()
            Text(stringResource(R.string.cron_read_only), style = mono(9.5f, 500, Wrt.TextDim))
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
        stringResource(R.string.cron_footer),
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
                !s.initPresent -> Wrt.Red to R.string.cron_status_none
                s.running -> Wrt.Green to R.string.cron_status_running
                else -> Wrt.Amber to R.string.cron_status_stopped
            }
            StatusDot(dot)
            Text(stringResource(title), style = sans(14f, 650), modifier = Modifier.weight(1f))
            if (s.initPresent) {
                val c = if (s.enabled) Wrt.Green else Wrt.Amber
                MonoTag(stringResource(if (s.enabled) R.string.cron_tag_enabled else R.string.cron_tag_disabled), color = c, border = c.copy(alpha = 0.45f), size = 9.5f)
            }
        }
        val mine = s.jobs.size
        Text(
            if (!s.fileExists) stringResource(R.string.cron_file_missing, Cron.CRONTAB)
            else listOf(
                Cron.CRONTAB,
                pluralStringResource(R.plurals.cron_lines_n, s.jobLines, s.jobLines),
                pluralStringResource(R.plurals.cron_jobs_here, mine, mine),
            ).joinToString(" · "),
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
        when {
            !s.initPresent -> Text(
                stringResource(R.string.cron_no_init, Cron.INIT),
                style = sans(11f, 400, Wrt.Red, lineHeight = 16.sp),
                modifier = Modifier.padding(bottom = 6.dp),
            )
            !s.running && s.jobLines == 0 -> Text(
                stringResource(R.string.cron_starts_on_file),
                style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp),
                modifier = Modifier.padding(bottom = 6.dp),
            )
            !s.running -> Text(
                stringResource(R.string.cron_not_running),
                style = sans(11f, 400, Wrt.AmberText, lineHeight = 16.sp),
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }
        clockRow()
        Text(
            stringResource(R.string.cron_zone_note),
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
                if (job.action == CronAction.REBOOT) stringResource(R.string.cron_job_reboot)
                else stringResource(R.string.cron_job_wifi, target?.display?.resolve() ?: job.target.orEmpty()),
                style = sans(14f, 650, if (job.enabled) Wrt.TextPrimary else Wrt.TextSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            WToggle(job.enabled, if (busy) null else { { onConfirm(CronConfirm(job, delete = false, on = !job.enabled)) } })
        }
        Text(
            if (job.enabled) Cron.summary(job).resolve()
            else stringResource(R.string.common_list_dot, Cron.summary(job).resolve(), stringResource(R.string.common_off)),
            style = mono(10.5f, 500, Wrt.TextTertiary),
            modifier = Modifier.padding(start = 26.dp, top = 4.dp, bottom = 10.dp),
        )
        HorizontalHairlineRow()
        Row(Modifier.padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val next = Cron.next(job, now)
            Text(
                when {
                    !job.enabled -> stringResource(R.string.cron_switched_off)
                    next == null -> stringResource(R.string.cron_next_unknown)
                    else -> stringResource(
                        when (next.what) {
                            CronMove.REBOOT -> R.string.cron_next_reboot
                            CronMove.OFF -> R.string.cron_next_off
                            CronMove.ON -> R.string.cron_next_on
                        },
                        Pause.whenLabel(next.at, now!!).resolve(),
                    )
                },
                style = mono(10.5f, 600, if (job.enabled) Wrt.AccentInk else Wrt.TextDim),
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Text(Cron.expression(job), style = mono(10f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(
                WrtIcons.Trash, stringResource(R.string.common_action_delete),
                Modifier.size(16.dp).clickable(enabled = !busy) { onConfirm(CronConfirm(job, delete = true)) },
                tint = Wrt.TextTertiary,
            )
        }
        if (Cron.inWindow(job, now) && target != null) {
            Text(
                stringResource(if (target.disabled) R.string.cron_inside_off else R.string.cron_inside_on, target.display.resolve()),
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
            MonoTag(stringResource(if (o.mine) R.string.cron_tag_this_app else R.string.cron_tag_other), color = c, border = c.copy(alpha = 0.45f), size = 9f)
        }
        Text(o.note.resolve(), style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = Modifier.padding(top = 3.dp))
    }
}

/** The add form: what, which network, days, times, the lines it adds and the command. No store: the demo's, its button off. */
@Composable
private fun AddForm(store: CronStore?, s: CronState, now: LocalDateTime?, clock: String, onAdded: () -> Unit) {
    val scope = rememberCoroutineScope()
    var d by remember {
        mutableStateOf(CronDraft(target = s.targets.firstOrNull { !it.isRadio && it.section.contains("guest") }?.section ?: s.targets.firstOrNull()?.section)) // i18n-keep: a uci section name
    }
    // Which time the dialog sets: true for the first (at / from), false for "to".
    var picking by remember { mutableStateOf<Boolean?>(null) }
    picking?.let { first ->
        val reboot = d.action == CronAction.REBOOT
        TimeDialog(
            title = stringResource(if (!first) R.string.schedule_time_to else if (reboot) R.string.schedule_time_at else R.string.schedule_time_from),
            confirmLabel = stringResource(if (!first) R.string.schedule_set_to else if (reboot) R.string.schedule_set_at else R.string.schedule_set_from),
            initial = if (first) d.from else d.to,
            onDismiss = { picking = null },
            onConfirm = { t ->
                picking = null
                d = if (first) d.copy(from = t) else d.copy(to = t)
            },
        )
    }
    FieldLabel(stringResource(R.string.cron_action))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(CronAction.REBOOT to R.string.cron_action_reboot, CronAction.WIFI_OFF to R.string.cron_action_wifi).forEach { (a, label) ->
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
            ) { Text(stringResource(label), style = mono(11.5f, 650, if (on) Wrt.OnAccent else Wrt.TextTertiary)) }
        }
    }
    if (d.action == CronAction.WIFI_OFF) {
        FieldLabel(stringResource(R.string.cron_network))
        TargetPicker(s, d.target) { d = d.copy(target = it) }
    }
    FieldLabel(stringResource(if (d.action == CronAction.REBOOT) R.string.cron_days_on else R.string.cron_days_off_during))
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
            ) { Text(Schedules.twoLetter(day).resolve(), style = mono(10f, 600, if (on) Wrt.OnAccent else Wrt.TextDim)) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TimeField(
            stringResource(if (d.action == CronAction.REBOOT) R.string.schedule_field_at else R.string.schedule_field_from),
            d.from, Modifier.weight(1f),
        ) { picking = true }
        if (d.action == CronAction.WIFI_OFF) TimeField(stringResource(R.string.schedule_field_to), d.to, Modifier.weight(1f)) { picking = false }
    }
    val problems = Cron.problems(d, s)
    if (problems.isEmpty()) Text(Cron.explain(d).resolve(), style = mono(10f, 500, Wrt.TextDim))
    problems.forEach { Text(it.resolve(), style = mono(10f, 500, Wrt.Red, lineHeight = 15.sp)) }
    val plan = if (problems.isEmpty()) CronStore.plan(d, s) else null
    if (plan != null) {
        FieldLabel(stringResource(R.string.cron_adds_to, Cron.CRONTAB))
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
            stringResource(if (full) R.string.cron_hide_command else R.string.cron_show_command),
            style = mono(10f, 600, Wrt.AccentInk),
            modifier = Modifier.clickable { full = !full }.padding(vertical = 2.dp),
        )
        if (full) CodeLine(plan.command)
        Text(
            stringResource(R.string.cron_no_dry_run),
            style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
        )
    }
    Cron.warnings(d, s).forEach { ProblemCard(it.resolve()) }
    ClockNote(d, clock, now)
    store?.outcome?.takeIf { !it.ok }?.let { o -> OutcomeLines(o.ok, o.lines.map { it.resolve() }) }
    val busy = store?.applying == true
    PrimaryButton(
        stringResource(if (busy) R.string.cron_adding else R.string.cron_add),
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
        val sentences = listOfNotNull(
            UiText.res(R.string.cron_clock_now, clock),
            UiText.res(if (d.action == CronAction.REBOOT) R.string.cron_clock_reboot else R.string.cron_clock_wifi),
            UiText.res(R.string.cron_clock_inside).takeIf { d.action == CronAction.WIFI_OFF && inside },
        )
        Text(
            sentences.reduce { a, b -> UiText.res(R.string.common_sentences_2, a, b) }.resolve(),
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
            Text(t?.display?.resolve() ?: stringResource(R.string.cron_no_named), style = mono(13f, 600), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (t != null) Text(t.section, style = mono(10.5f, 500, Wrt.TextDim))
            Icon(WrtIcons.ChevronDown, null, Modifier.size(12.dp), tint = Wrt.TextDim)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            s.targets.forEach { x ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(x.display.resolve(), style = mono(12.5f, 500, if (x.section == chosen) Wrt.AccentInk else Wrt.TextPrimary))
                            Text(
                                listOfNotNull(x.section, x.device.ifEmpty { null }, stringResource(R.string.cron_off_now).takeIf { x.disabled }).joinToString(" · "),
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
        stringResource(R.string.cron_named_only),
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
    val reboot = c.job.action == CronAction.REBOOT
    val name = target?.display?.resolve() ?: c.job.target.orEmpty()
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
                    c.delete -> if (reboot) stringResource(R.string.cron_confirm_delete_reboot) else stringResource(R.string.cron_confirm_delete_wifi, name)
                    c.on -> if (reboot) stringResource(R.string.cron_confirm_on_reboot) else stringResource(R.string.cron_confirm_on_wifi, name)
                    else -> if (reboot) stringResource(R.string.cron_confirm_off_reboot) else stringResource(R.string.cron_confirm_off_wifi, name)
                },
                style = sans(15f, 650),
            )
            SectionLabel(stringResource(R.string.cron_runs_on_router), size = 9f, tracking = 0.14, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
            CodeLine(command)
            Text(
                when {
                    c.delete -> pluralStringResource(R.plurals.cron_confirm_body_delete, ids.size, ids.size, c.job.id)
                    c.on -> pluralStringResource(R.plurals.cron_confirm_body_on, ids.size)
                    else -> pluralStringResource(R.plurals.cron_confirm_body_off, ids.size)
                },
                style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
                modifier = Modifier.padding(top = 10.dp),
            )
            if (!c.on && c.job.action == CronAction.WIFI_OFF && target != null && (target.disabled || Cron.inWindow(c.job, now))) {
                Text(
                    stringResource(
                        if (target.disabled) R.string.cron_confirm_stays_off_disabled else R.string.cron_confirm_stays_off,
                        target.display.resolve(),
                    ),
                    style = sans(11.5f, 500, Wrt.AmberText, lineHeight = 17.sp),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                stringResource(
                    when {
                        busy -> R.string.cron_writing
                        c.delete -> R.string.common_action_delete
                        c.on -> R.string.cron_switch_on
                        else -> R.string.cron_switch_off
                    }
                ),
                color = if (c.delete) Wrt.RedFill else Wrt.Accent,
                textColor = if (c.delete) Wrt.OnRed else Wrt.OnAccent,
                enabled = !busy,
                onClick = onConfirm,
            )
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.common_cancel), enabled = !busy, onClick = onDismiss)
        }
    }
}
