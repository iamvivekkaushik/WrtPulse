package com.vivekkaushik.wrtpulse.ui.screens

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.data.ClockAgreement
import com.vivekkaushik.wrtpulse.data.RouterTime
import com.vivekkaushik.wrtpulse.data.TimeCheck
import com.vivekkaushik.wrtpulse.data.TimeOutcome
import com.vivekkaushik.wrtpulse.data.TimeStore
import com.vivekkaushik.wrtpulse.data.TimeText
import com.vivekkaushik.wrtpulse.data.ZoneMismatch
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.NtpDaemon
import com.vivekkaushik.wrtpulse.ops.TimeZones
import com.vivekkaushik.wrtpulse.ops.TzZone
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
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
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Re-read while the screen is open: NTP can come and go, and the clock gets re-measured. */
private const val TIME_REFRESH_MS = 30_000L

private val HMS: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
private val ZONE_ABBR: DateTimeFormatter = DateTimeFormatter.ofPattern("zzz", Locale.ENGLISH)

/**
 * System › Time (design 16): the router's clock against this phone's, its timezone, and NTP.
 * A zone or NTP change is staged and goes through Review & Apply like any other uci write;
 * Sync now runs at once and is checked by reading the clock back.
 */
@Composable
fun TimeScreen(store: TimeStore?, latencyMs: Int, onBack: () -> Unit) {
    var picking by remember { mutableStateOf(false) }
    BackHandler(enabled = picking) { picking = false }
    if (picking && store != null) {
        ZonePicker(store, onBack = { picking = false })
    } else {
        TimeMain(store, latencyMs, onBack, onPick = { picking = true })
    }
}

@Composable
private fun TimeMain(store: TimeStore?, latencyMs: Int, onBack: () -> Unit, onPick: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reviewOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar("Time", onBack) {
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
                Text("Connect to a router to see its clock.", style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }
        LiveRefresh(store, TIME_REFRESH_MS)
        PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying && !store.syncing) store.load() }) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val t = store.time
                if (t == null) {
                    Text(
                        store.error ?: "reading the router's clock over ssh…",
                        style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                    )
                    return@Column
                }
                // A re-read that failed leaves the last one up: say so, rather than pass it off as now.
                store.error?.let {
                    Text("Couldn't re-read the router ($it). This is the last read that worked.", style = mono(10f, 500, Wrt.Amber, lineHeight = 15.sp))
                }
                TickingClockCard(store, t)
                ZoneNote(store, t)
                store.outcome?.let { OutcomeCard(it) }
                // An apply that broke off says so here too: Review, which showed it, is closed
                // once the screen was left mid-apply.
                store.brokeOff?.let { OutcomeCard(it) }
                SectionLabel("TIMEZONE", tracking = 0.14, modifier = Modifier.padding(top = 4.dp))
                ZoneCard(store, t, onPick)
                SectionLabel("NTP", tracking = 0.14, modifier = Modifier.padding(top = 4.dp))
                NtpCard(store, t, onSync = { scope.launch { store.syncNow() } })
                Spacer(Modifier.height(4.dp))
            }
        }
        if (store.pendingCount > 0) {
            FormActionBar(
                pendingCount = store.pendingCount,
                countLabel = store.pendingLabel,
                // The screen can be left and opened again mid-apply: say why the bar is held.
                // Cancel stays tappable but drops nothing until the apply has ended.
                saveLabel = if (store.applying) "Applying…" else "Review & Apply",
                saveEnabled = !store.applying && !store.syncing,
                onCancel = { store.revert() },
                onSave = { reviewOpen = true },
            )
        }
    }
    SheetHost(visible = reviewOpen && store != null, onDismiss = { if (store?.applying != true) reviewOpen = false }) {
        if (store != null) {
            TimeReviewSheet(
                store = store,
                onApply = { scope.launch { if (store.apply()) reviewOpen = false } },
                onDiscard = { store.revert(); reviewOpen = false },
            )
        }
    }
}

// ---------------------------------------------------------------------------
// The two clocks
// ---------------------------------------------------------------------------

/**
 * [ClockCard] with both clocks ticking between reads: the router's carried forward from its read
 * on this phone's monotonic clock, this phone's from its own. The tick is read here, so only
 * this card redraws four times a second, not the whole screen.
 */
@Composable
private fun TickingClockCard(store: TimeStore, t: RouterTime) {
    var elapsed by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            elapsed = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    ClockCard(store, t, elapsed)
}

/**
 * The router's clock beside this phone's, and how far apart they are: the clocks themselves
 * (skew, whatever the zones), then local time (the zones). Internal so a screen that needs the
 * router's clock for its own sake — bedtime schedules — can show the same card.
 */
@Composable
internal fun ClockCard(store: TimeStore, t: RouterTime, elapsedMs: Long) {
    // `date` printed the whole second it was in; the middle of that second is the estimate, as
    // the skew takes it, so the router's seconds turn over in step with this phone's.
    val routerNow: LocalDateTime = t.clock.at(elapsedMs).plusNanos(500_000_000)
    val phone = store.phoneZoneId
    val phoneNow = ZonedDateTime.now(phone)
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row {
            ClockColumn("ROUTER", routerNow.format(HMS), routerZoneLine(t), Modifier.weight(1f))
            val abbreviation = TimeZones.abbreviationAt(phone.id, phoneNow.offset.totalSeconds) ?: phoneNow.format(ZONE_ABBR)
            ClockColumn("THIS PHONE", phoneNow.format(HMS), "${phone.id} · $abbreviation", Modifier.weight(1f))
        }
        Column(
            Modifier
                .padding(top = 11.dp)
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(10.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            when (val a = t.agreement) {
                is ClockAgreement.Agree -> WellLine(Wrt.Green, "clocks agree to ${a.withinSec} s", Wrt.TextTertiary)
                is ClockAgreement.Off -> WellLine(Wrt.Amber, "router clock ${TimeCheck.offShort(a.sec)}", Wrt.Amber)
                null -> WellLine(Wrt.DotOff, "clocks not compared", Wrt.TextDim)
            }
            val apart = store.apartSec()
            when {
                apart == null -> WellLine(Wrt.DotOff, "router offset unknown", Wrt.TextDim)
                apart != 0 -> WellLine(Wrt.Amber, "local time ${TimeText.span(apart.toLong())} apart", Wrt.Amber)
                store.mismatch() == ZoneMismatch.RULES -> WellLine(Wrt.Amber, "same local time today, other DST dates", Wrt.Amber)
                else -> WellLine(Wrt.Green, "same local time", Wrt.TextTertiary)
            }
        }
    }
}

/** `UTC · GMT0`: the zone uci names, and the string the clock follows. */
private fun routerZoneLine(t: RouterTime): String =
    listOfNotNull(t.zone.zonename, t.zone.effective).distinct().joinToString(" · ")

@Composable
private fun ClockColumn(label: String, time: String, zone: String, modifier: Modifier) {
    Column(modifier) {
        SectionLabel(label, size = 9.5f, tracking = 0.14)
        Text(time, style = mono(18f, 600), modifier = Modifier.padding(top = 4.dp))
        Text(
            zone,
            style = mono(10f, 500, Wrt.TextDim),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp, end = 6.dp),
        )
    }
}

@Composable
private fun WellLine(dot: Color, text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusDot(dot, 6.dp)
        Text(text, style = mono(10f, 500, color))
    }
}

// ---------------------------------------------------------------------------
// The note and its one-tap fix
// ---------------------------------------------------------------------------

/**
 * Shown when the router's zone is not this phone's: local time apart now, or the same today
 * with other daylight-saving dates. The button stages this phone's zone; it writes nothing.
 */
@Composable
private fun ZoneNote(store: TimeStore, t: RouterTime) {
    val mismatch = store.mismatch()
    if (mismatch == ZoneMismatch.NONE) return
    // What the clock follows: while a saved zone was never reloaded, that is not uci's name.
    val routerZone = t.zone.followedName
    val text = when (mismatch) {
        ZoneMismatch.OFFSET ->
            "The router keeps local time in $routerZone, so schedules and log times run " +
                "${TimeText.span((store.apartSec() ?: 0).toLong())} off."
        else ->
            "The router's zone ($routerZone) reads the same as this phone's today, but changes for " +
                "daylight saving on other dates, so schedules will run off for part of the year."
    }
    val phoneZone = store.phoneZone
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.Amber.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
            .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(13.dp))
            .padding(horizontal = 13.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(WrtIcons.Warning, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Wrt.Amber)
        Column(Modifier.weight(1f)) {
            Text(text, style = sans(12.5f, 400, Wrt.AmberText, lineHeight = 18.sp))
            if (phoneZone == null) {
                Text(
                    "This phone's zone (${store.phoneZoneId.id}) isn't in the tzdata ${TimeZones.tzdata} list — pick the router's zone below.",
                    style = sans(11f, 400, Wrt.AmberText, lineHeight = 16.sp),
                    modifier = Modifier.padding(top = 6.dp),
                )
            } else {
                val staged = store.stagedZone == phoneZone
                Row(
                    Modifier.padding(top = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Row(
                        Modifier
                            .border(1.dp, Wrt.Accent.copy(alpha = 0.5f), RoundedCornerShape(9.dp))
                            .clickable(enabled = !staged && !store.applying) { store.usePhoneZone() }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (staged) Icon(WrtIcons.Check, null, Modifier.size(12.dp), tint = Wrt.Accent)
                        Text("Use this phone's zone", style = sans(12.5f, 650, Wrt.Accent))
                    }
                    if (staged) Text("staged below", style = mono(9.5f, 500, Wrt.TextDim))
                }
            }
        }
    }
}

@Composable
private fun OutcomeCard(outcome: TimeOutcome) {
    val color = if (outcome.ok) Wrt.Accent else Wrt.Red
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
            .background(color.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        outcome.lines.forEach { line ->
            Text(line, style = mono(10.5f, 500, if (outcome.ok) Wrt.AccentBody else Wrt.Red, lineHeight = 16.sp))
        }
    }
}

// ---------------------------------------------------------------------------
// Timezone
// ---------------------------------------------------------------------------

@Composable
private fun ZoneCard(store: TimeStore, t: RouterTime, onPick: () -> Unit) {
    val staged = store.stagedZone
    val shownName = staged ?: t.zone.zonename ?: "no zonename"
    val shownPosix = staged?.let { TimeZones.posix(it) } ?: t.zone.timezone ?: t.zone.effective
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (staged != null) Wrt.Accent.copy(alpha = 0.45f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                .clickable(enabled = !store.applying, onClick = onPick)
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(shownName, style = mono(14f, 500), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(shownPosix, style = mono(10f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(WrtIcons.ChevronDown, null, Modifier.size(12.dp), tint = Wrt.TextDim)
        }
        val saved = "'${t.zone.zonename.orEmpty()}' · '${t.zone.timezone.orEmpty()}'"
        Text(
            if (staged != null) {
                "→ zonename '$staged' · timezone '${TimeZones.posix(staged).orEmpty()}'\n   was $saved"
            } else {
                "zonename '${t.zone.zonename.orEmpty()}' · timezone '${t.zone.timezone.orEmpty()}'"
            },
            style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(top = 9.dp),
        )
        // What else a zone change touches: rules that match on the clock reload with it, and the
        // pauses' ends are carried into the new zone.
        if (t.hasTimeMatches) {
            val schedules = t.timedRules.count { !it.pause }
            val pauses = t.timedRules.count { it.pause }
            Text(
                "firewall · " + listOfNotNull(
                    schedules.takeIf { it > 0 }?.let { "$it schedule${if (it == 1) "" else "s"}" },
                    pauses.takeIf { it > 0 }?.let { "$it pause${if (it == 1) "" else "s"}" },
                ).joinToString(" · ") + " on the clock · a zone change reloads it",
                style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 5.dp),
            )
        }
        if (t.zone.notLive) {
            Text(
                "The clock still follows ${t.zone.tmpTz?.let { "'$it' in /tmp/TZ" } ?: t.zone.localtime}: the saved zone " +
                    "was never reloaded. Applying a zone reloads it.",
                style = sans(10.5f, 500, Wrt.Amber, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 7.dp),
            )
        }
    }
}

/** The searchable list. Picking a zone stages it and comes back. */
@Composable
private fun ZonePicker(store: TimeStore, onBack: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val rows = remember(query) { TimeZones.search(query) }
    val selected = store.stagedZone ?: store.savedZone
    val pick = { zone: TzZone -> store.stageZone(zone.name); onBack() }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar("Timezone", onBack) {
            Text("tzdata ${TimeZones.tzdata}", style = mono(10f, 500, Wrt.TextDim))
        }
        Box(Modifier.padding(horizontal = 14.dp).padding(top = 6.dp)) {
            FormTextField(query, { query = it })
            if (query.isEmpty()) {
                Text(
                    "city, zone, IST or +05:30",
                    style = mono(12.5f, 500, Wrt.TextFaint),
                    modifier = Modifier.padding(start = 12.dp, top = 20.dp),
                )
            }
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(vertical = 10.dp),
        ) {
            // The two a person is most likely after, ahead of the alphabet.
            val pinned = if (query.isBlank()) listOfNotNull(store.phoneZone, store.savedZone).distinct().mapNotNull { TimeZones.zone(it) } else emptyList()
            if (pinned.isNotEmpty()) {
                item(key = "pinned-label") { SectionLabel("SUGGESTED", size = 9.5f, tracking = 0.14) }
                items(pinned, key = { "pinned-" + it.name }) { z ->
                    ZoneRow(z, z.name == selected, z.name == store.savedZone, z.name == store.phoneZone) { pick(z) }
                }
                item(key = "all-label") { SectionLabel("ALL ZONES", size = 9.5f, tracking = 0.14, modifier = Modifier.padding(top = 6.dp)) }
            }
            if (rows.isEmpty()) {
                item(key = "none") {
                    Text("No zone matches '$query'.", style = sans(12f, 500, Wrt.TextDim), modifier = Modifier.padding(vertical = 18.dp))
                }
            }
            items(rows, key = { it.name }) { z ->
                ZoneRow(z, z.name == selected, z.name == store.savedZone, z.name == store.phoneZone) { pick(z) }
            }
        }
    }
}

@Composable
private fun ZoneRow(zone: TzZone, selected: Boolean, current: Boolean, phone: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (selected) Wrt.Accent.copy(alpha = 0.6f) else Wrt.BorderRow, RoundedCornerShape(10.dp))
            .background(Wrt.BgCardDim, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            zone.name,
            style = sans(12.5f, if (selected) 650 else 500, if (selected) Wrt.Accent else Wrt.TextPrimary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (current) MonoTag("ROUTER", Wrt.TextTertiary)
        if (phone) MonoTag("PHONE", Wrt.TextTertiary)
        Text(zone.posix, style = mono(10f, 500, Wrt.TextDim), maxLines = 1)
        if (selected) Icon(WrtIcons.Check, null, Modifier.size(13.dp), tint = Wrt.Accent)
    }
}

// ---------------------------------------------------------------------------
// NTP
// ---------------------------------------------------------------------------

@Composable
private fun NtpCard(store: TimeStore, t: RouterTime, onSync: () -> Unit) {
    val n = t.ntp
    val changing = store.stagedNtpOn != null || store.stagedServers != null
    // NTP is not changed while an apply or Sync now is out: Sync now's one-shot must stay the only ntpd.
    val editable = !store.applying && !store.syncing
    var editing by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var installOpen by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (changing) Wrt.Accent.copy(alpha = 0.45f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Sync with time servers", style = sans(13.5f, 650))
                Row(
                    Modifier.padding(top = 3.dp).clickable { editing = !editing },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(TimeText.servers(store.servers), style = mono(10f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(if (editing) WrtIcons.ChevronUp else WrtIcons.ChevronDown, "edit servers", Modifier.size(10.dp), tint = Wrt.TextDim)
                }
            }
            Box(Modifier.alpha(if (n.available) 1f else 0.45f)) {
                WToggle(store.ntpOn, if (n.available && editable) ({ store.setNtpOn(!store.ntpOn) }) else null)
            }
        }
        if (editing || store.stagedServers != null) {
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                store.servers.forEach { host ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(9.dp))
                            .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
                            .padding(start = 11.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(host, style = mono(11f, 500), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (host !in n.servers) MonoTag("NEW", Wrt.Accent, size = 8.5f)
                        Box(
                            Modifier.size(36.dp).clickable(enabled = editable) { store.removeServer(host) },
                            contentAlignment = Alignment.Center,
                        ) { Icon(WrtIcons.Close, "remove $host", Modifier.size(10.dp), tint = Wrt.TextDim) }
                    }
                }
                n.servers.filter { it !in store.servers }.forEach { host ->
                    Text("− $host · removed", style = mono(10f, 500, Wrt.Red), modifier = Modifier.padding(start = 2.dp))
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    DashedChip("Add server") { if (editable) adding = true }
                }
                if (n.daemon == NtpDaemon.BUSYBOX && n.runningPeers.any { it !in n.servers }) {
                    Text(
                        "ntpd also asks ${n.runningPeers.filter { it !in n.servers }.joinToString(", ")}, handed over by DHCP (use_dhcp).",
                        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                    )
                }
            }
        }
        val command = store.syncCommand
        // Nothing here keeps the router's time: the feeds' ntpd is offered, its install shown.
        val offer = store.offersNtpd
        if (offer) {
            Text(
                "This router's busybox has no ntpd, and nothing else here keeps its time. The feeds' ntpd (ISC) " +
                    "reads the settings on this card; its package starts it at once and at every boot.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 11.dp),
            )
        }
        Box(Modifier.padding(top = if (offer) 7.dp else 11.dp)) {
            when {
                offer -> CodeLine(Commands.NTPD_INSTALL)
                command != null -> CodeLine(command)
                // A reason is not a command, so it gets no `$`.
                else -> Text(store.syncBlocked ?: "—", style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp))
            }
        }
        Row(
            Modifier.padding(top = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            val d = n.daemon
            val (dot, word) = when {
                d == null -> n.othersRunning.firstOrNull()?.let { Wrt.Green to "$it keeps the clock" }
                    ?: n.others.firstOrNull()?.let { Wrt.DotOff to "$it installed, not running" }
                    ?: if (n.foreign) Wrt.Amber to "another ntpd running" else Wrt.DotOff to "no NTP daemon on this router"
                n.running -> Wrt.Green to "${d.service} running"
                n.enabled -> Wrt.Amber to "${d.service} not running"
                else -> Wrt.DotOff to "NTP off · ntpd stopped"
            }
            StatusDot(dot, 6.dp)
            Text(word, style = mono(10f, 500, if (dot == Wrt.Amber) Wrt.Amber else Wrt.TextDim), modifier = Modifier.weight(1f))
            // What runs is decided by the router as it is now, so not while a change to it waits.
            val idle = !store.syncing && !store.applying && !store.installing
            val canSync = command != null && !changing && idle
            val canInstall = offer && idle
            Box(
                Modifier
                    .alpha(if (canSync || canInstall) 1f else 0.45f)
                    .background(Wrt.Accent, RoundedCornerShape(9.dp))
                    .clickable(enabled = canSync || canInstall, onClick = { if (offer) installOpen = true else onSync() })
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text(
                    when {
                        offer -> if (store.installing) "Installing…" else "Install ntpd"
                        store.syncing -> "Syncing…"
                        else -> "Sync now"
                    },
                    style = sans(12.5f, 650, Wrt.OnAccent),
                )
            }
        }
        // One process owns the clock: say so when another sets it beside the daemon the card drives.
        if (n.daemon != null && n.othersRunning.isNotEmpty()) {
            Text(
                if (n.daemon == NtpDaemon.ISC && NtpDaemon.BUSYBOX.service in n.othersRunning) {
                    "busybox's ntpd still runs under sysntpd: two daemons set this clock until the router reboots, " +
                        "as ntpd's package removed busybox's link to it."
                } else {
                    "${n.othersRunning.joinToString(" and ")} also ${if (n.othersRunning.size == 1) "runs" else "run"}: " +
                        "two daemons set this clock."
                },
                style = sans(10.5f, 400, Wrt.Amber, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 7.dp),
            )
        }
        if (changing && command != null) {
            Text(
                "Sync now runs on the router's NTP as it is now: apply or cancel the NTP change first.",
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 7.dp),
            )
        }
        store.syncOutcome?.let { o ->
            Text(
                o.lines.joinToString(" "),
                style = mono(10f, 500, if (o.ok) Wrt.Accent else Wrt.Amber, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
    if (adding) {
        TextEntryDialog(
            title = "Add a time server",
            hint = "pool.ntp.org or an address",
            validate = { text -> store.serverProblem(text) == null },
            error = "A hostname or an IP address that is not on the list yet.",
            onDismiss = { adding = false },
            onDone = { text -> if (store.addServer(text) == null) adding = false },
        )
    }
    if (installOpen) {
        PackageInstallDialog(
            title = "Install ntpd?",
            blurb = "ISC ntpd, from the router's package feed. It reads system.ntp — the switch and the servers on this card — " +
                "and its package starts it now and at every boot.",
            plan = store::planNtpdInstall,
            install = store::installNtpd,
            onDismiss = { installOpen = false },
        )
    }
}

// ---------------------------------------------------------------------------
// Review
// ---------------------------------------------------------------------------

@Composable
private fun TimeReviewSheet(store: TimeStore, onApply: () -> Unit, onDiscard: () -> Unit) {
    // The dry run is a read: the router's clock through the new string, nothing written.
    LaunchedEffect(store.stagedZone) { store.dryRunZone() }
    val zone = store.stagedZone
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Review time settings", style = sans(16f, 650))
            FlexSpacer()
            Text("uci batch · ${store.ops().size} ops", style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            "These run on the router when you apply: the batch, its commit, then the reload that makes " +
                "it live. No connection drops and nothing reboots.",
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
                .horizontalScroll(rememberScrollState()),
        ) {
            Text("# system", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
            if (store.reloadOnly) {
                Text("# uci already holds this zone; only the reload runs", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
            }
            store.diffLines().forEach { (line, added) ->
                Text(line, style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
            }
            val firewallLines = store.firewallDiffLines()
            if (firewallLines.isNotEmpty()) {
                Text("# firewall", style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp), modifier = Modifier.padding(top = 6.dp))
                firewallLines.forEach { (line, added) ->
                    Text(line, style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
                }
            }
            Text(store.commitLine(), style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
        }
        if (zone != null) {
            val dry = store.dryRun
            SectionLabel("DRY RUN · NOTHING CHANGES", size = 9.5f, tracking = 0.14, modifier = Modifier.padding(top = 12.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .border(1.dp, Wrt.BorderHair, RoundedCornerShape(10.dp))
                    .background(Wrt.BgCode, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("$ " + com.vivekkaushik.wrtpulse.ops.Commands.zoneDryRun(TimeZones.posix(zone).orEmpty()), style = mono(10f, 500, Wrt.TextSecondary))
                Text(
                    when {
                        dry == null -> "running on the router…"
                        dry.date != null -> "${dry.date.local.replace('T', ' ')} ${dry.date.offset} ${dry.date.abbreviation}"
                        else -> dry.output.ifEmpty { "no answer" }
                    },
                    style = mono(10.5f, 500, if (dry?.date != null) Wrt.Green else Wrt.TextDim),
                )
            }
            if (store.dryRunDisagrees()) {
                NoteCardTop("The router reads this string as ${store.dryRun?.date?.offset}, which is not the offset this phone's tz database has for $zone now.")
            }
            val pauses = store.pauseLines()
            if (pauses.isNotEmpty()) {
                // A pause ends at a router-local time; each is rewritten so it ends when it did.
                SectionLabel("PAUSES · SAME MOMENT, NEW ZONE", size = 9.5f, tracking = 0.14, modifier = Modifier.padding(top = 12.dp))
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    pauses.forEach { Text(it, style = mono(10.5f, 500, Wrt.TextSecondary, lineHeight = 16.sp)) }
                    store.zoneShift()?.let {
                        Text("Converted with the ${it.label}.", style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp))
                    }
                }
            }
            val timed = store.time?.timedRules.orEmpty()
            if (store.reloadsFirewall) {
                val schedules = timed.filterNot { it.pause }
                NoteCardTop(
                    "The firewall reloads after the zone: " +
                        listOfNotNull(
                            schedules.size.takeIf { it > 0 }?.let { n ->
                                "$n rule${if (n == 1) "" else "s"} with a schedule (" +
                                    schedules.take(3).joinToString(", ") { it.name ?: it.section } +
                                    (if (n > 3) ", …" else "") + ")"
                            },
                            timed.count { it.pause }.takeIf { it > 0 }?.let { n -> "$n pause${if (n == 1) "" else "s"}" },
                        ).joinToString(" and ") +
                        " match on time, and nft turns those times into UTC as it loads. Without it they " +
                        "would keep the old zone until the next reload.",
                )
            }
        }
        store.problems().forEach { ProblemCard(it, top = 8.dp) }
        // The apply's own error only: a background refresh that failed is the main screen's to show.
        store.applyError?.let { Text(it, style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp)) }
        store.outcome?.takeIf { !it.ok }?.let { o ->
            o.lines.forEach { ProblemCard(it, top = 8.dp) }
        }
        Spacer(Modifier.height(14.dp))
        val label = when {
            store.applying -> "Applying…"
            store.pendingCount == 1 -> "Apply 1 change"
            else -> "Apply ${store.pendingCount} changes"
        }
        // A staged zone waits for its dry run, so the pauses are carried with the router's own
        // reading of the string rather than this phone's.
        PrimaryButton(
            label,
            enabled = !store.applying && !store.syncing && !store.dryRunPending && store.pendingCount > 0 && store.problems().isEmpty(),
            onClick = onApply,
        )
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(40.dp).clickable(enabled = !store.applying, onClick = onDiscard),
            contentAlignment = Alignment.Center,
        ) {
            Text("Discard all", style = sans(13f, 600, Wrt.TextSecondary))
        }
    }
}

@Composable
private fun NoteCardTop(text: String) {
    Box(Modifier.padding(top = 10.dp)) { NoteCard(text) }
}
