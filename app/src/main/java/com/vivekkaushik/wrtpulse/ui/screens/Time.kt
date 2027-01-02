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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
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
import com.vivekkaushik.wrtpulse.text.resolve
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

private val HMS: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss") // i18n-keep: a time pattern
private val ZONE_ABBR: DateTimeFormatter = DateTimeFormatter.ofPattern("zzz", Locale.ENGLISH) // i18n-keep: a zone abbreviation pattern

/**
 * System › Time (design 16): the router's clock against this phone's, its timezone, and NTP.
 * A zone or NTP change is staged and goes through Review & Apply like any other uci write;
 * Sync now runs at once and is checked by reading the clock back.
 */
@Composable
fun TimeScreen(store: TimeStore?, latencyMs: Int, onBack: (() -> Unit)?) {
    var picking by remember { mutableStateOf(false) }
    BackHandler(enabled = picking) { picking = false }
    if (picking && store != null) {
        ZonePicker(store, onBack = { picking = false })
    } else {
        TimeMain(store, latencyMs, onBack, onPick = { picking = true })
    }
}

@Composable
private fun TimeMain(store: TimeStore?, latencyMs: Int, onBack: (() -> Unit)?, onPick: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reviewOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.time_title), onBack) {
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
                Text(stringResource(R.string.time_connect), style = sans(12f, 500, Wrt.TextDim))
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
                        store.error?.resolve() ?: stringResource(R.string.time_reading),
                        style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                    )
                    return@Column
                }
                // A re-read that failed leaves the last one up: say so, rather than pass it off as now.
                store.error?.let {
                    Text(stringResource(R.string.time_reread_failed, it.resolve()), style = mono(10f, 500, Wrt.Amber, lineHeight = 15.sp))
                }
                TickingClockCard(store, t)
                ZoneNote(store, t)
                store.outcome?.let { OutcomeCard(it) }
                // An apply that broke off says so here too: Review, which showed it, is closed
                // once the screen was left mid-apply.
                store.brokeOff?.let { OutcomeCard(it) }
                SectionLabel(stringResource(R.string.time_section_timezone), tracking = 0.14, modifier = Modifier.padding(top = 4.dp))
                ZoneCard(store, t, onPick)
                SectionLabel(stringResource(R.string.time_section_ntp), tracking = 0.14, modifier = Modifier.padding(top = 4.dp))
                NtpCard(store, t, onSync = { scope.launch { store.syncNow() } })
                Spacer(Modifier.height(4.dp))
            }
        }
        if (store.pendingCount > 0) {
            FormActionBar(
                pendingCount = store.pendingCount,
                countLabel = stringResource(store.pendingLabel),
                // The screen can be left and opened again mid-apply: say why the bar is held.
                // Cancel stays tappable but drops nothing until the apply has ended.
                saveLabel = stringResource(if (store.applying) R.string.common_applying else R.string.common_review_apply),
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
            ClockColumn(stringResource(R.string.time_clock_router), routerNow.format(HMS), routerZoneLine(t), Modifier.weight(1f))
            val abbreviation = TimeZones.abbreviationAt(phone.id, phoneNow.offset.totalSeconds) ?: phoneNow.format(ZONE_ABBR)
            ClockColumn(stringResource(R.string.time_clock_phone), phoneNow.format(HMS), stringResource(R.string.common_list_dot, phone.id, abbreviation), Modifier.weight(1f))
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
                is ClockAgreement.Agree -> WellLine(Wrt.Green, pluralStringResource(R.plurals.time_clocks_agree, a.withinSec.toInt(), a.withinSec), Wrt.TextTertiary)
                is ClockAgreement.Off -> WellLine(Wrt.Amber, stringResource(R.string.time_router_clock_off, TimeCheck.offShort(a.sec).resolve()), Wrt.Amber)
                null -> WellLine(Wrt.DotOff, stringResource(R.string.time_not_compared), Wrt.TextDim)
            }
            val apart = store.apartSec()
            when {
                apart == null -> WellLine(Wrt.DotOff, stringResource(R.string.time_offset_unknown), Wrt.TextDim)
                apart != 0 -> WellLine(Wrt.Amber, stringResource(R.string.time_local_apart, TimeText.span(apart.toLong()).resolve()), Wrt.Amber)
                store.mismatch() == ZoneMismatch.RULES -> WellLine(Wrt.Amber, stringResource(R.string.time_same_rules), Wrt.Amber)
                else -> WellLine(Wrt.Green, stringResource(R.string.time_same), Wrt.TextTertiary)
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
            stringResource(R.string.time_note_offset, routerZone, TimeText.span((store.apartSec() ?: 0).toLong()).resolve())
        else -> stringResource(R.string.time_note_rules, routerZone)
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
                    stringResource(R.string.time_phone_zone_unknown, store.phoneZoneId.id, TimeZones.tzdata),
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
                            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), RoundedCornerShape(9.dp))
                            .clickable(enabled = !staged && !store.applying) { store.usePhoneZone() }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (staged) Icon(WrtIcons.Check, null, Modifier.size(12.dp), tint = Wrt.AccentInk)
                        Text(stringResource(R.string.time_use_phone_zone), style = sans(12.5f, 650, Wrt.AccentInk))
                    }
                    if (staged) Text(stringResource(R.string.time_staged_below), style = mono(9.5f, 500, Wrt.TextDim))
                }
            }
        }
    }
}

@Composable
private fun OutcomeCard(outcome: TimeOutcome) {
    val color = if (outcome.ok) Wrt.AccentInk else Wrt.Red
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
            .background(color.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        outcome.lines.forEach { line ->
            Text(line.resolve(), style = mono(10.5f, 500, if (outcome.ok) Wrt.AccentBody else Wrt.Red, lineHeight = 16.sp))
        }
    }
}

// ---------------------------------------------------------------------------
// Timezone
// ---------------------------------------------------------------------------

@Composable
private fun ZoneCard(store: TimeStore, t: RouterTime, onPick: () -> Unit) {
    val staged = store.stagedZone
    val shownName = staged ?: t.zone.zonename ?: stringResource(R.string.time_no_zonename)
    val shownPosix = staged?.let { TimeZones.posix(it) } ?: t.zone.timezone ?: t.zone.effective
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (staged != null) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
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
        val savedName = t.zone.zonename.orEmpty()
        val savedPosix = t.zone.timezone.orEmpty()
        Text(
            if (staged != null) {
                stringResource(R.string.time_zone_uci_staged, staged, TimeZones.posix(staged).orEmpty(), savedName, savedPosix)
            } else {
                stringResource(R.string.time_zone_uci, savedName, savedPosix)
            },
            style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 15.sp),
            modifier = Modifier.padding(top = 9.dp),
        )
        // What else a zone change touches: rules that match on the clock reload with it, and the
        // pauses' ends are carried into the new zone.
        if (t.hasTimeMatches) {
            val schedules = t.timedRules.count { !it.pause }
            val pauses = t.timedRules.count { it.pause }
            val parts = listOfNotNull(
                if (schedules > 0) pluralStringResource(R.plurals.time_fw_schedules, schedules, schedules) else null,
                if (pauses > 0) pluralStringResource(R.plurals.time_fw_pauses, pauses, pauses) else null,
            )
            val joined = if (parts.size == 2) stringResource(R.string.common_list_dot, parts[0], parts[1]) else parts.firstOrNull().orEmpty()
            Text(
                stringResource(R.string.time_fw_on_clock, joined),
                style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 5.dp),
            )
        }
        if (t.zone.notLive) {
            Text(
                stringResource(
                    R.string.time_not_live,
                    t.zone.tmpTz?.let { stringResource(R.string.time_follows_tmp_tz, it) } ?: t.zone.localtime.orEmpty(),
                ),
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
        FormTopBar(stringResource(R.string.time_zone_title), onBack) {
            Text(stringResource(R.string.time_tzdata, TimeZones.tzdata), style = mono(10f, 500, Wrt.TextDim))
        }
        Box(Modifier.padding(horizontal = 14.dp).padding(top = 6.dp)) {
            FormTextField(query, { query = it })
            if (query.isEmpty()) {
                Text(
                    stringResource(R.string.time_zone_search_hint),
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
                item(key = "pinned-label") { SectionLabel(stringResource(R.string.time_suggested), size = 9.5f, tracking = 0.14) } // i18n-keep: a list key
                items(pinned, key = { "pinned-" + it.name }) { z -> // i18n-keep: a list key
                    ZoneRow(z, z.name == selected, z.name == store.savedZone, z.name == store.phoneZone) { pick(z) }
                }
                item(key = "all-label") { SectionLabel(stringResource(R.string.time_all_zones), size = 9.5f, tracking = 0.14, modifier = Modifier.padding(top = 6.dp)) } // i18n-keep: a list key
            }
            if (rows.isEmpty()) {
                item(key = "none") { // i18n-keep: a list key
                    Text(stringResource(R.string.time_zone_none, query), style = sans(12f, 500, Wrt.TextDim), modifier = Modifier.padding(vertical = 18.dp))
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
            .border(1.dp, if (selected) Wrt.AccentInk.copy(alpha = 0.6f) else Wrt.BorderRow, RoundedCornerShape(10.dp))
            .background(Wrt.BgCardDim, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            zone.name,
            style = sans(12.5f, if (selected) 650 else 500, if (selected) Wrt.AccentInk else Wrt.TextPrimary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (current) MonoTag(stringResource(R.string.time_tag_router), Wrt.TextTertiary)
        if (phone) MonoTag(stringResource(R.string.time_tag_phone), Wrt.TextTertiary)
        Text(zone.posix, style = mono(10f, 500, Wrt.TextDim), maxLines = 1)
        if (selected) Icon(WrtIcons.Check, null, Modifier.size(13.dp), tint = Wrt.AccentInk)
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
            .border(1.dp, if (changing) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.time_ntp_title), style = sans(13.5f, 650))
                Row(
                    Modifier.padding(top = 3.dp).clickable { editing = !editing },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(TimeText.servers(store.servers).resolve(), style = mono(10f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(if (editing) WrtIcons.ChevronUp else WrtIcons.ChevronDown, stringResource(R.string.time_cd_edit_servers), Modifier.size(10.dp), tint = Wrt.TextDim)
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
                        if (host !in n.servers) MonoTag(stringResource(R.string.common_tag_new), Wrt.AccentInk, size = 8.5f)
                        Box(
                            Modifier.size(36.dp).clickable(enabled = editable) { store.removeServer(host) },
                            contentAlignment = Alignment.Center,
                        ) { Icon(WrtIcons.Close, stringResource(R.string.time_cd_remove_server, host), Modifier.size(10.dp), tint = Wrt.TextDim) }
                    }
                }
                n.servers.filter { it !in store.servers }.forEach { host ->
                    Text(stringResource(R.string.time_server_removed, host), style = mono(10f, 500, Wrt.Red), modifier = Modifier.padding(start = 2.dp))
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    DashedChip(stringResource(R.string.time_add_server)) { if (editable) adding = true }
                }
                if (n.daemon == NtpDaemon.BUSYBOX && n.runningPeers.any { it !in n.servers }) {
                    Text(
                        stringResource(R.string.time_ntpd_dhcp_peers, n.runningPeers.filter { it !in n.servers }.joinToString(", ")),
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
                stringResource(R.string.time_ntpd_offer),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 11.dp),
            )
        }
        Box(Modifier.padding(top = if (offer) 7.dp else 11.dp)) {
            when {
                offer -> CodeLine(Commands.NTPD_INSTALL)
                command != null -> CodeLine(command)
                // A reason is not a command, so it gets no `$`.
                else -> Text(store.syncBlocked?.resolve() ?: "—", style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp))
            }
        }
        Row(
            Modifier.padding(top = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            val d = n.daemon
            val (dot, word) = when {
                // In the order Sync now gives its reason: what sets the clock now, then what is only installed.
                d == null -> n.othersRunning.firstOrNull()?.let { Wrt.Green to stringResource(R.string.time_status_other_keeps, it) }
                    ?: if (n.foreign) Wrt.Amber to stringResource(R.string.time_status_foreign)
                    else n.others.firstOrNull()?.let { Wrt.DotOff to stringResource(R.string.time_status_other_installed, it) }
                        ?: (Wrt.DotOff to stringResource(R.string.time_status_none))
                n.running -> Wrt.Green to stringResource(R.string.time_status_running, d.service)
                n.enabled -> Wrt.Amber to stringResource(R.string.time_status_not_running, d.service)
                else -> Wrt.DotOff to stringResource(R.string.time_status_off)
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
                    stringResource(
                        when {
                            offer -> if (store.installing) R.string.time_installing else R.string.time_install_ntpd
                            store.syncing -> R.string.time_syncing
                            else -> R.string.time_sync_now
                        },
                    ),
                    style = sans(12.5f, 650, Wrt.OnAccent),
                )
            }
        }
        // One process owns the clock: say so when another sets it beside the daemon the card drives.
        store.ntpWarning?.let { warning ->
            Text(warning.resolve(), style = sans(10.5f, 400, Wrt.Amber, lineHeight = 15.sp), modifier = Modifier.padding(top = 7.dp))
        }
        if (changing && command != null) {
            Text(
                stringResource(R.string.time_sync_after_change),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 7.dp),
            )
        }
        store.syncOutcome?.let { o ->
            Text(
                TimeStore.sentences(o.lines).resolve(),
                style = mono(10f, 500, if (o.ok) Wrt.AccentInk else Wrt.Amber, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
    if (adding) {
        TextEntryDialog(
            title = stringResource(R.string.time_add_title),
            hint = stringResource(R.string.time_add_hint),
            validate = { text -> store.serverProblem(text) == null },
            error = stringResource(R.string.time_add_error),
            onDismiss = { adding = false },
            onDone = { text -> if (store.addServer(text) == null) adding = false },
        )
    }
    if (installOpen) {
        PackageInstallDialogOutcome(
            title = stringResource(R.string.time_install_title),
            blurb = stringResource(R.string.time_install_blurb),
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
            Text(stringResource(R.string.time_review_title), style = sans(16f, 650))
            FlexSpacer()
            Text(pluralStringResource(R.plurals.common_review_ops, store.ops().size, store.ops().size), style = mono(10.5f, 500, Wrt.TextDim))
        }
        Text(
            stringResource(R.string.time_review_blurb),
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
            Text("# system", // i18n-keep: the uci config the lines below belong to
                style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
            if (store.reloadOnly) {
                Text(stringResource(R.string.time_review_reload_only), style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
            }
            store.diffLines().forEach { (line, added) ->
                Text(line, style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
            }
            val firewallLines = store.firewallDiffLines()
            if (firewallLines.isNotEmpty()) {
                Text("# firewall", // i18n-keep: the uci config the lines below belong to
                    style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp), modifier = Modifier.padding(top = 6.dp))
                firewallLines.forEach { (line, added) ->
                    Text(line, style = mono(11f, 500, if (added) Wrt.Green else Wrt.Red, lineHeight = 19.sp))
                }
            }
            Text(store.commitLine(), style = mono(11f, 500, Wrt.TextDim, lineHeight = 19.sp))
        }
        if (zone != null) {
            val dry = store.dryRun
            SectionLabel(stringResource(R.string.time_dry_run_label), size = 9.5f, tracking = 0.14, modifier = Modifier.padding(top = 12.dp))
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
                        dry == null -> stringResource(R.string.time_dry_running)
                        dry.date != null -> "${dry.date.local.replace('T', ' ')} ${dry.date.offset} ${dry.date.abbreviation}"
                        else -> dry.output.resolve().ifEmpty { stringResource(R.string.common_no_answer) }
                    },
                    style = mono(10.5f, 500, if (dry?.date != null) Wrt.Green else Wrt.TextDim),
                )
            }
            if (store.dryRunDisagrees()) {
                NoteCardTop(stringResource(R.string.time_dry_disagrees, store.dryRun?.date?.offset.orEmpty(), zone))
            }
            val pauses = store.pauseLines()
            if (pauses.isNotEmpty()) {
                // A pause ends at a router-local time; each is rewritten so it ends when it did.
                SectionLabel(stringResource(R.string.time_pauses_label), size = 9.5f, tracking = 0.14, modifier = Modifier.padding(top = 12.dp))
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    pauses.forEach { Text(it.resolve(), style = mono(10.5f, 500, Wrt.TextSecondary, lineHeight = 16.sp)) }
                    store.zoneShift()?.let {
                        Text(stringResource(R.string.time_converted_with, it.label.resolve()), style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp))
                    }
                }
            }
            val timed = store.time?.timedRules.orEmpty()
            if (store.reloadsFirewall) {
                val schedules = timed.filterNot { it.pause }
                val n = schedules.size
                val pauseCount = timed.count { it.pause }
                val parts = listOfNotNull(
                    if (n > 0) {
                        val names = schedules.take(3).joinToString(", ") { it.name ?: it.section } + (if (n > 3) ", …" else "")
                        pluralStringResource(R.plurals.time_reload_rules, n, n, names)
                    } else {
                        null
                    },
                    if (pauseCount > 0) pluralStringResource(R.plurals.time_reload_pauses, pauseCount, pauseCount) else null,
                )
                val joined = if (parts.size == 2) stringResource(R.string.common_list_and, parts[0], parts[1]) else parts.firstOrNull().orEmpty()
                NoteCardTop(stringResource(R.string.time_reload_note, joined))
            }
        }
        store.problems().forEach { ProblemCard(it.resolve(), top = 8.dp) }
        // The apply's own error only: a background refresh that failed is the main screen's to show.
        store.applyError?.let { Text(it.resolve(), style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 10.dp)) }
        store.outcome?.takeIf { !it.ok }?.let { o ->
            o.lines.forEach { ProblemCard(it.resolve(), top = 8.dp) }
        }
        Spacer(Modifier.height(14.dp))
        val label = if (store.applying) {
            stringResource(R.string.common_applying)
        } else {
            pluralStringResource(R.plurals.common_apply_changes, store.pendingCount, store.pendingCount)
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
            Text(stringResource(R.string.common_discard_all), style = sans(13f, 600, Wrt.TextSecondary))
        }
    }
}

@Composable
private fun NoteCardTop(text: String) {
    Box(Modifier.padding(top = 10.dp)) { NoteCard(text) }
}
