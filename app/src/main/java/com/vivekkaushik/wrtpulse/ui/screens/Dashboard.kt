package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import com.vivekkaushik.wrtpulse.ui.rememberHoldHaptics
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.vivekkaushik.wrtpulse.R
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.data.Inventory
import com.vivekkaushik.wrtpulse.data.LiveTicker
import com.vivekkaushik.wrtpulse.data.RouterOps
import com.vivekkaushik.wrtpulse.data.SpeedPhase
import com.vivekkaushik.wrtpulse.data.SpeedResult
import com.vivekkaushik.wrtpulse.data.Ssid
import com.vivekkaushik.wrtpulse.data.Telemetry
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ui.ConnectionTopBar
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.Sparkline
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.ThroughputChart
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.LocalWindowLayout
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import com.vivekkaushik.wrtpulse.text.TextDates
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * The one-time ask for a Play rating, as the Dashboard draws it; [com.vivekkaushik.wrtpulse.data.RatePrompt]
 * decides when. Passed even while not due, so the card can animate out after an answer.
 */
class RateAsk(
    val due: Boolean,
    /** Small print under the copy, e.g. "In use since 12 Sep · 2 routers". */
    val meta: UiText?,
    /** The card was on screen today. */
    val onShown: () -> Unit,
    val onRate: () -> Unit,
    val onReport: () -> Unit,
    val onDecline: () -> Unit,
) {
    companion object {
        /** "In use since 12 Sep · 2 routers"; the year only once it is not this one. */
        fun meta(since: LocalDate, routers: Int, today: LocalDate = LocalDate.now()): UiText {
            val format = if (since.year == today.year) TextDates.dayMonth else TextDates.dayMonthYear
            val date = since.format(format)
            return if (routers > 0) UiText.plural(R.plurals.dashboard_rate_meta_routers, routers, date, routers)
            else UiText.res(R.string.dashboard_rate_meta, date)
        }
    }
}

/**
 * The nudge about a blank root password, as the Dashboard draws it. [show] is decided by the
 * router's own /etc/shadow and by whether the user told this router to stop asking — never
 * by what the app signed in with. Passed while hidden too, so the card can animate out.
 */
class RootNudgeAsk(
    /** The router this is about, so a switch to another router starts with a fresh card. */
    val key: String,
    val show: Boolean,
    val onSet: () -> Unit,
    /** Remembered for this router: the card does not come back for it. */
    val onDismiss: () -> Unit,
)

private val cpuSpark = listOf(13f, 11f, 14f, 9f, 12f, 7f, 11f, 5f, 10f, 8f, 12f, 9f)
private val ramSpark = listOf(10f, 9f, 10f, 8f, 9f, 8f, 7f, 8f, 7f, 8f, 7f, 7f)
private val demoTempSpark = listOf(52f, 53f, 53f, 52f, 54f, 54f, 53f, 54f, 55f, 54f, 54f, 54f)

/** Quiet while a router is merely warm; amber from 80 °C, red from 95 °C. */
private fun tempColor(c: Float) = when {
    c >= 95f -> Wrt.Red
    c >= 80f -> Wrt.Amber
    else -> Wrt.TextTertiary
}

/**
 * Every sensor the router exposes, hottest first: what it is, where it was read, a 0–100 °C
 * bar and the value. Below them, the exact command the dashboard runs for them.
 */
@Composable
private fun TempSheet(sensors: List<com.vivekkaushik.wrtpulse.ops.TempSensor>, onClose: () -> Unit) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.dashboard_temp_title), style = sans(16f, 650))
            FlexSpacer()
            Text(
                pluralStringResource(R.plurals.dashboard_temp_sensors, sensors.size, sensors.size),
                style = mono(10.5f, 500, Wrt.TextDim),
            )
        }
        Text(
            stringResource(R.string.dashboard_temp_body),
            style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
            modifier = Modifier.padding(top = 4.dp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                .background(Wrt.BgCard, RoundedCornerShape(13.dp))
                .padding(horizontal = 13.dp),
        ) {
            sensors.forEachIndexed { i, sensor ->
                if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
                Row(Modifier.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(sensor.label.resolve(), style = sans(13.5f, 600))
                        Text(
                            sensor.source,
                            style = mono(10.5f, 500, Wrt.TextDim),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        Text(
                            sensor.path,
                            style = mono(9.5f, 500, Wrt.TextFaint),
                            modifier = Modifier.padding(top = 1.dp),
                        )
                        Box(
                            Modifier
                                .padding(top = 8.dp)
                                .fillMaxWidth()
                                .height(3.dp)
                                .background(Wrt.ProgressTrack, RoundedCornerShape(2.dp)),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth((sensor.celsius / 100f).coerceIn(0.02f, 1f))
                                    .height(3.dp)
                                    .background(tempColor(sensor.celsius), RoundedCornerShape(2.dp)),
                            )
                        }
                    }
                    Spacer(Modifier.size(width = 18.dp, height = 1.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("${sensor.celsius.roundToInt()}", style = mono(16f, 600))
                        Text(
                            " °C", // i18n-keep: the unit's symbol
                            style = mono(10.5f, 500, Wrt.TextDim),
                            modifier = Modifier.padding(bottom = 1.dp),
                        )
                    }
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
                .background(Wrt.BgCode, RoundedCornerShape(11.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text("# millidegrees; names from type and name", style = mono(10f, 500, Wrt.TextDim, lineHeight = 15.sp)) // i18n-keep: a shell comment over the command, like the command itself
            Text("$ ${Commands.TEMPS}", style = mono(10f, 500, Wrt.TextSecondary, lineHeight = 15.sp))
            Text(
                "# disks (drivetemp), only while this sheet is open", // i18n-keep: a shell comment over the command, like the command itself
                style = mono(10f, 500, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
            Text("$ ${Commands.DISK_TEMPS}", style = mono(10f, 500, Wrt.TextSecondary, lineHeight = 15.sp))
        }
        Text(
            stringResource(R.string.dashboard_temp_note),
            style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp),
            modifier = Modifier.padding(top = 10.dp),
        )
        GhostButton(stringResource(R.string.common_close), Modifier.padding(top = 14.dp), onClick = onClose)
    }
}

@Composable
fun DashboardScreen(
    ticker: LiveTicker,
    live: Telemetry?,
    inventory: Inventory?,
    ops: RouterOps? = null,
    guest: com.vivekkaushik.wrtpulse.data.GuestStore? = null,
    /** The same store, told to be the IoT network. */
    iot: com.vivekkaushik.wrtpulse.data.GuestStore? = null,
    board: com.vivekkaushik.wrtpulse.ops.BoardInfo? = null,
    /** Set when this router is a mesh node: guest and IoT Wi-Fi are the primary's to run. */
    nodeOf: NodeOf? = null,
    routerName: String,
    onRouterTap: () -> Unit,
    /** Null on a build that has no Play listing to send anyone to. */
    rateAsk: RateAsk? = null,
    /** Null with no live router to read. Takes the rating card's slot while it shows. */
    rootNudge: RootNudgeAsk? = null,
    /** The Guest Wi-Fi tile's long press (#31) asks for its sheet, over whatever else is open here. */
    openGuest: Boolean = false,
    onGuestOpened: () -> Unit = {},
) {
    var rebootOpen by remember { mutableStateOf(false) }
    var speedOpen by remember { mutableStateOf(false) }
    var guestOpen by remember { mutableStateOf(false) }
    var iotOpen by remember { mutableStateOf(false) }
    var tempOpen by remember { mutableStateOf(false) }
    LaunchedEffect(openGuest) {
        if (openGuest) {
            rebootOpen = false; speedOpen = false; iotOpen = false; tempOpen = false
            guestOpen = true
            onGuestOpened()
        }
    }
    // Demo mode shows the mock's sensors; a live router shows its own, and none hides the tile.
    val ticked = if (live != null) live.temps.orEmpty() else Demo.temps
    // A router whose only sensors are disks: they are read once (not in the tick) for the tile.
    val noTickSensors = live != null && live.temps?.isEmpty() == true
    LaunchedEffect(live, noTickSensors) { if (noTickSensors) live?.readDisksOnly() }
    val temps = ticked.ifEmpty { if (noTickSensors) live?.disksOnly.orEmpty() else emptyList() }
    // A tick with no sensors hides the sheet; it must not come back by itself when they return.
    LaunchedEffect(temps.isEmpty()) { if (temps.isEmpty()) tempOpen = false }
    // Disk sensors are not in the 1 Hz tick (see Commands.TEMPS): read once each time the sheet opens.
    var diskTemps by remember { mutableStateOf<List<com.vivekkaushik.wrtpulse.ops.TempSensor>>(emptyList()) }
    LaunchedEffect(tempOpen, live) {
        diskTemps = if (tempOpen && live != null) live.readDiskTemps() else emptyList()
        if (diskTemps.isNotEmpty()) live?.readDisksOnly(fresh = diskTemps)
    }
    if (rebootOpen && ops != null) {
        RebootDialog(ops, routerName, onDismiss = { rebootOpen = false })
    }
    if (speedOpen && ops != null) {
        SpeedtestDialog(ops, onDismiss = { speedOpen = false })
    }
  Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        ConnectionTopBar(
            routerName = routerName,
            latencyMs = live?.latencyMs ?: ticker.latencyMs,
            pollMs = live?.tickMs,
            onRouterTap = onRouterTap,
        )
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val twoPanes = LocalWindowLayout.current.twoPanes
            val stats: @Composable RowScope.() -> Unit = {
                StatCard(Modifier.weight(1.4f), stringResource(R.string.dashboard_stat_uptime), live?.uptimeLabel ?: "18d 04:12") // i18n-keep: the demo's uptime, as the router writes it
                StatCard(
                    Modifier.weight(1.4f),
                    stringResource(R.string.dashboard_stat_load),
                    String.format("%.2f", live?.load1 ?: ticker.load), // i18n-keep: a number format
                    suffix = live?.let { String.format("%.2f %.2f", it.load5, it.load15) } ?: "0.38 0.31", // i18n-keep: a number format
                )
            }
            val gauges: @Composable RowScope.() -> Unit = {
                GaugeCard(Modifier.weight(1f), stringResource(R.string.dashboard_gauge_cpu), "${live?.cpuPct ?: ticker.cpuPct}") {
                    Sparkline(
                        live?.cpuSpark ?: cpuSpark,
                        Wrt.AccentInk,
                        Modifier.fillMaxWidth().height(18.dp).padding(top = 4.dp),
                        maxY = if (live != null) 100f else 18f,
                    )
                }
                GaugeCard(Modifier.weight(1f), stringResource(R.string.dashboard_gauge_ram), "${live?.ramPct ?: ticker.ramPct}") {
                    Sparkline(
                        live?.ramSpark ?: ramSpark,
                        Wrt.TextTertiary,
                        Modifier.fillMaxWidth().height(18.dp).padding(top = 4.dp),
                        maxY = if (live != null) 100f else 18f,
                    )
                }
                GaugeCard(Modifier.weight(1f), stringResource(R.string.dashboard_gauge_flash), "${live?.flashPct ?: 34}") {
                    Box(Modifier.fillMaxWidth().padding(top = 11.dp).height(3.dp).background(Wrt.ProgressTrack, RoundedCornerShape(2.dp))) {
                        Box(
                            Modifier
                                .fillMaxWidth(((live?.flashPct ?: 34) / 100f).coerceIn(0.02f, 1f))
                                .height(3.dp)
                                .background(Wrt.TextTertiary, RoundedCornerShape(2.dp))
                        )
                    }
                }
                temps.firstOrNull()?.let { hottest ->
                    GaugeCard(
                        Modifier.weight(1f),
                        stringResource(R.string.dashboard_gauge_temp),
                        "${hottest.celsius.roundToInt()}",
                        unit = "°C", // i18n-keep: the unit's symbol; tight like the other tiles' "%"
                        onClick = { tempOpen = true },
                    ) {
                        Sparkline(
                            // A disk-only router has no line: its one reading, flat.
                            if (ticked.isEmpty()) List(demoTempSpark.size) { hottest.celsius } else live?.tempSpark ?: demoTempSpark,
                            tempColor(hottest.celsius),
                            Modifier.fillMaxWidth().height(18.dp).padding(top = 4.dp),
                            maxY = 100f,
                        )
                    }
                }
            }
            if (twoPanes) {
                // The row is as tall as its tallest tile, and the others fill it.
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) { stats(); gauges() }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = stats)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = gauges)
            }
            // A blank root password outranks the rating ask in the one slot under the gauges.
            // Outside rateAsk's block: a build with no Play listing still needs to say this.
            val nudgeUp = rootNudge?.show == true
            rootNudge?.let { nudge ->
                var ignored by remember(nudge.key) { mutableStateOf(false) }
                AnimatedVisibility(
                    nudge.show,
                    enter = fadeIn(tween(200)) + expandVertically(tween(200)),
                    exit = fadeOut(tween(180)) + shrinkVertically(tween(180)),
                ) {
                    RootNudgeCard(nudge.onSet, onDismiss = { ignored = true; nudge.onDismiss() })
                }
                AnimatedVisibility(ignored, enter = fadeIn(tween(200)) + expandVertically(tween(200))) {
                    RootNudgeIgnoredNote()
                }
            }
            // Above the upstream card rather than at the top: within reach of a thumb, and the
            // stats the user opened the Dashboard for stay where the eye lands first.
            rateAsk?.let { ask ->
                // Only in front of a router that is answering with its upstream up. Once it is
                // up it stays for the visit, so one slow tick does not make it blink.
                val healthy = live != null && live.everLoaded && !live.stale &&
                    live.lostAtMillis == null && live.upstream != null
                var settled by remember { mutableStateOf(healthy) }
                LaunchedEffect(healthy) { if (healthy) settled = true }
                // Every answer is final. "No thanks" leaves a line saying where the rows are,
                // for the rest of this visit; the other two leave the app, so nothing is left.
                var declined by remember { mutableStateOf(false) }
                // Stands aside for the root nudge without counting a day it was not seen.
                AnimatedVisibility(
                    ask.due && settled && !nudgeUp,
                    enter = fadeIn(tween(200)) + expandVertically(tween(200)),
                    exit = fadeOut(tween(180)) + shrinkVertically(tween(180)),
                ) {
                    LaunchedEffect(Unit) { ask.onShown() }
                    RateCard(ask.meta, ask.onRate, ask.onReport, onDecline = { declined = true; ask.onDecline() })
                }
                AnimatedVisibility(declined, enter = fadeIn(tween(200)) + expandVertically(tween(200))) {
                    RateDeclinedNote()
                }
            }
            WanCard(ticker, live)
            val ssids = if (inventory != null) inventory.ssids.toList() else null
            val firstActions: @Composable RowScope.() -> Unit = {
                QuickAction(
                    Modifier.weight(1f), WrtIcons.Reboot, stringResource(R.string.dashboard_reboot),
                    onClick = if (ops != null) ({ rebootOpen = true }) else null,
                )
                QuickAction(
                    Modifier.weight(1f), WrtIcons.GuestWifi, stringResource(R.string.guest_label),
                    onClick = if (guest != null) ({ guestOpen = true }) else null,
                )
            }
            val lastActions: @Composable RowScope.() -> Unit = {
                QuickAction(
                    Modifier.weight(1f), WrtIcons.IotWifi, stringResource(R.string.iot_label),
                    onClick = if (iot != null) ({ iotOpen = true }) else null,
                )
                QuickAction(
                    Modifier.weight(1f), WrtIcons.Speedtest, stringResource(R.string.dashboard_speedtest),
                    onClick = if (ops != null) ({ speedOpen = true }) else null,
                )
            }
            if (twoPanes) {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SsidCard(ssids, Modifier.weight(1f))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), content = firstActions)
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), content = lastActions)
                    }
                }
            } else {
                SsidCard(ssids)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { firstActions(); lastActions() }
            }
        }
    }
    SheetHost(visible = guestOpen, onDismiss = { guestOpen = false }) {
        GuestSheet(guest, board?.hostname, onDismiss = { guestOpen = false }, node = nodeOf)
    }
    SheetHost(visible = iotOpen, onDismiss = { iotOpen = false }) {
        GuestSheet(iot, board?.hostname, onDismiss = { iotOpen = false }, node = nodeOf)
    }
    // The list is read here, not captured on open, so the sheet updates with every tick.
    SheetHost(visible = tempOpen && temps.isNotEmpty(), onDismiss = { tempOpen = false }) {
        // Until the sheet's own disk read is back, a disk-only router shows the reading from connect.
        TempSheet((ticked + diskTemps.ifEmpty { if (ticked.isEmpty()) temps else emptyList() }).sortedByDescending { it.celsius }, onClose = { tempOpen = false })
    }
  }
}

/**
 * root has no password: one amber card, one action that opens System › Root password. The
 * quiet "Don't remind me" is the owner's ask: dismissed, it stays gone for this router.
 */
@Composable
private fun RootNudgeCard(onSet: () -> Unit, onDismiss: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.Amber.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .padding(start = 13.dp, end = 13.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier.size(30.dp).border(1.dp, Wrt.Amber.copy(alpha = 0.4f), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) { Icon(WrtIcons.Lock, null, Modifier.size(15.dp), tint = Wrt.Amber) }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.dashboard_root_title), style = sans(12.5f, 600, Wrt.Amber))
            Text(
                stringResource(R.string.dashboard_root_body),
                style = sans(10.5f, 400, Wrt.AmberText, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(
                Modifier.padding(top = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(Wrt.Accent)
                        .clickable(onClick = onSet)
                        .padding(horizontal = 11.dp, vertical = 6.dp)
                ) { Text(stringResource(R.string.dashboard_root_set), style = sans(11.5f, 600, Wrt.OnAccent), maxLines = 1, softWrap = false) }
                FlexSpacer()
                Box(
                    Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 6.dp, vertical = 6.dp)
                ) { Text(stringResource(R.string.dashboard_root_dismiss), style = sans(11.5f, 600, Wrt.TextDim), maxLines = 1, softWrap = false) }
            }
        }
    }
}

/** What is left after "Don't remind me": that it will not come back, and where the screen lives. */
@Composable
private fun RootNudgeIgnoredNote() {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(11.dp))
            .background(Wrt.BgCard, RoundedCornerShape(11.dp))
            .padding(horizontal = 13.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(WrtIcons.Check, null, Modifier.padding(top = 1.dp).size(15.dp), tint = Wrt.TextTertiary)
        Text(
            stringResource(R.string.dashboard_root_dismissed),
            style = sans(11.5f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
        )
    }
}

/**
 * The one-time rating ask, in the idiom of the nlbwmon offer on Clients. No question about
 * how the user feels first: Play treats sorting people by mood before the store as review
 * gating, so "Report a problem" sits beside "Rate" as an equal choice instead.
 */
@Composable
private fun RateCard(meta: UiText?, onRate: () -> Unit, onReport: () -> Unit, onDecline: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .background(Wrt.Accent.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .padding(start = 13.dp, end = 13.dp, top = 12.dp, bottom = 10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Box(
                Modifier.size(30.dp).border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) { Icon(WrtIcons.Star, null, Modifier.size(15.dp), tint = Wrt.AccentInk) }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.dashboard_rate_title), style = sans(12.5f, 600))
                Text(
                    stringResource(R.string.dashboard_rate_body),
                    style = sans(10.5f, 400, Wrt.TextSecondary, lineHeight = 15.sp),
                    modifier = Modifier.padding(top = 2.dp),
                )
                if (meta != null) {
                    Text(meta.resolve(), style = mono(9.5f, 500, Wrt.TextDim), modifier = Modifier.padding(top = 5.dp))
                }
            }
        }
        Box(
            Modifier
                .padding(top = 11.dp, bottom = 10.dp)
                .fillMaxWidth()
                .height(1.dp)
                .background(Wrt.AccentInk.copy(alpha = 0.16f))
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(Wrt.Accent)
                    .clickable(onClick = onRate)
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) { Text(stringResource(R.string.dashboard_rate_on_play), style = sans(11.5f, 600, Wrt.OnAccent), maxLines = 1, softWrap = false) }
            Box(
                Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(7.dp))
                    .clickable(onClick = onReport)
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) { Text(stringResource(R.string.about_link_report), style = sans(11.5f, 600, Wrt.TextSecondary), maxLines = 1, softWrap = false) }
            FlexSpacer()
            Box(
                Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .clickable(onClick = onDecline)
                    .padding(horizontal = 6.dp, vertical = 6.dp)
            ) { Text(stringResource(R.string.dashboard_rate_decline), style = sans(11.5f, 600, Wrt.TextDim), maxLines = 1, softWrap = false) }
        }
    }
}

/** What is left of the card after "No thanks": that it is over, and where the rows live. */
@Composable
private fun RateDeclinedNote() {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
            .background(Wrt.Accent.copy(alpha = 0.05f), RoundedCornerShape(11.dp))
            .padding(horizontal = 13.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(WrtIcons.Check, null, Modifier.padding(top = 1.dp).size(15.dp), tint = Wrt.AccentInk)
        Text(
            stringResource(R.string.dashboard_rate_declined),
            style = sans(11.5f, 400, Wrt.AccentBody, lineHeight = 17.sp),
        )
    }
}

@Composable
private fun StatCard(modifier: Modifier, label: String, value: String, suffix: String? = null) {
    Column(
        modifier
            .fillMaxHeight()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(12.dp))
            .background(Wrt.BgCard, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        SectionLabel(label, size = 9.5f)
        Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(value, style = mono(15f, 600))
            if (suffix != null) Text(suffix, style = mono(10.5f, 500, Wrt.TextDim))
        }
    }
}

@Composable
private fun GaugeCard(
    modifier: Modifier,
    label: String,
    value: String,
    unit: String = "%",
    onClick: (() -> Unit)? = null,
    chart: @Composable () -> Unit,
) {
    Column(
        modifier
            .fillMaxHeight()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .background(Wrt.BgCard)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        SectionLabel(label, size = 9.5f)
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Bottom) {
            Text(value, style = mono(16f, 600), maxLines = 1, softWrap = false)
            Text(unit, style = mono(10.5f, 500, Wrt.TextDim), maxLines = 1, softWrap = false, modifier = Modifier.padding(bottom = 1.dp))
        }
        chart()
    }
}

@Composable
private fun WanCard(ticker: LiveTicker, live: Telemetry?) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(start = 13.dp, end = 13.dp, top = 12.dp, bottom = 10.dp)
    ) {
        val up = live?.upstream
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Named after whatever holds the default route, not a fixed "wan" — a router
            // upstreamed through a Wi-Fi client has neither the name nor the device.
            SectionLabel(
                stringResource(R.string.dashboard_upstream, (up?.name ?: if (live != null) "—" else "wan").uppercase()), // i18n-keep: the interface's name
                size = 9.5f,
            )
            if (up?.wireless == true) MonoTag(stringResource(R.string.dashboard_tag_client), color = Wrt.Blue, border = Wrt.Blue.copy(alpha = 0.5f))
            FlexSpacer()
            val isStale = live?.stale == true
            StatusDot(if (isStale) Wrt.Amber else Wrt.AccentInk, 5.dp, pulse = !isStale)
            Text(
                stringResource(if (isStale) R.string.dashboard_waiting else R.string.dashboard_live),
                style = mono(9f, 600, if (isStale) Wrt.Amber else Wrt.AccentInk, letterSpacing = 0.14.em),
            )
        }
        Row(
            Modifier.padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(live?.wanIp ?: (if (live != null) "—" else "82.44.19.7"), style = mono(16f, 600))
            Icon(WrtIcons.Copy, stringResource(R.string.dashboard_cd_copy_ip), Modifier.size(14.dp), tint = Wrt.TextDim)
            FlexSpacer()
            Text("↓ ${String.format("%.1f", (live?.down ?: ticker.down).last())}", style = mono(12.5f, 600, Wrt.AccentInk)) // i18n-keep: a number format
            Text("↑ ${String.format("%.1f", (live?.up ?: ticker.up).last())}", style = mono(12.5f, 600, Wrt.Blue)) // i18n-keep: a number format
            Text("Mbps", style = mono(9.5f, 500, Wrt.TextDim)) // i18n-keep: the unit's symbol
        }
        // The chart scales the series itself now; both sources hand it raw values.
        ThroughputChart(
            down = live?.down ?: ticker.down,
            up = live?.up ?: ticker.up,
            modifier = Modifier.fillMaxWidth().height(if (LocalWindowLayout.current.tablet) 240.dp else 88.dp).padding(top = 6.dp),
        )
        // What the upstream actually is, under the numbers it produces.
        up?.let { u ->
            // The metric only explains anything when the links disagree about it.
            val several = live?.upstreams.orEmpty().map { it.metric }.distinct().size > 1
            Text(
                listOfNotNull(
                    u.ssid?.let { stringResource(R.string.dashboard_via, it) },
                    u.device.ifBlank { null },
                    u.proto.ifBlank { null },
                    // Only worth showing when there is another link to compare it against.
                    if (several) stringResource(R.string.dashboard_metric, u.metric) else null,
                ).joinToString(" · "),
                style = mono(10f, 500, if (u.wireless) Wrt.Blue else Wrt.TextDim),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Row(Modifier.padding(top = 6.dp)) {
            Text(stringResource(R.string.dashboard_window), style = mono(10f, 500, Wrt.TextDim))
            // A gap the totals can't take, so a longer translation wraps instead of touching.
            Spacer(Modifier.width(12.dp))
            FlexSpacer()
            Text(
                live?.totals?.resolve()
                    ?: (if (live != null) "" else stringResource(R.string.dashboard_totals_since, "09:12", "214 GB", "38 GB")), // i18n-keep-all: the demo's sizes
                style = mono(10f, 500, Wrt.TextDim),
                textAlign = TextAlign.End,
            )
        }
        // A second link with its own default route is a real thing on a failover setup, and
        // the chart can only follow one of them. The rest get a line each.
        val others = live?.upstreams?.drop(1).orEmpty()
        if (others.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().padding(top = 10.dp).height(1.dp).background(Wrt.BorderHair))
            Text(
                stringResource(R.string.dashboard_also_up),
                style = mono(9f, 600, Wrt.TextDim, letterSpacing = 0.14.em),
                modifier = Modifier.padding(top = 9.dp),
            )
            val ranked = live?.upstreams.orEmpty().map { it.metric }.distinct().size > 1
            others.forEach { link -> OtherUpstreamRow(link, live?.rates?.get(link.device), ranked) }
        }
    }
}

/** One extra upstream: what it is, where it goes, and what it is carrying. */
@Composable
private fun OtherUpstreamRow(
    link: com.vivekkaushik.wrtpulse.ops.Upstream,
    rate: Pair<Float, Float>?,
    showMetric: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(link.name.uppercase(), style = mono(11f, 600))
                if (link.wireless) {
                    MonoTag(stringResource(R.string.dashboard_tag_client), color = Wrt.Blue, border = Wrt.Blue.copy(alpha = 0.5f), size = 8.5f)
                }
                if (!link.hasV4) MonoTag("IPv6", size = 8.5f) // i18n-keep: a protocol name
            }
            Text(
                listOfNotNull(
                    link.ssid?.let { stringResource(R.string.dashboard_via, it) } ?: link.address,
                    link.device.ifBlank { null },
                    if (showMetric) stringResource(R.string.dashboard_metric, link.metric) else null,
                ).joinToString(" · "),
                style = mono(9.5f, 500, Wrt.TextDim),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                softWrap = false,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Text(
            "↓ ${String.format("%.1f", rate?.first ?: 0f)}", // i18n-keep: a number format
            style = mono(11f, 600, Wrt.AccentInk.copy(alpha = 0.75f)),
        )
        Text(
            "↑ ${String.format("%.1f", rate?.second ?: 0f)}", // i18n-keep: a number format
            style = mono(11f, 600, Wrt.Blue.copy(alpha = 0.75f)),
        )
    }
}

@Composable
private fun SsidCard(liveSsids: List<Ssid>?, modifier: Modifier = Modifier) {
    val ssids = liveSsids ?: Demo.ssids
    // Local visual state only — real toggling ships with the uci staging flow.
    val enabled = remember(ssids.map { it.name to it.enabled }) {
        androidx.compose.runtime.mutableStateListOf(*ssids.map { it.enabled }.toTypedArray())
    }
    Column(
        modifier
            .fillMaxSize()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 13.dp, vertical = 4.dp)
    ) {
        if (ssids.isEmpty()) {
            Text(
                stringResource(R.string.dashboard_ssid_waiting),
                style = mono(10.5f, 500, Wrt.TextDim),
                modifier = Modifier.padding(vertical = 14.dp),
            )
        }
        ssids.forEachIndexed { i, ssid ->
            val on = enabled[i]
            val active = on
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(ssid.name, style = sans(13.5f, 650, if (active) Wrt.TextPrimary else Wrt.TextSecondary))
                    ssid.bands.forEach { b ->
                        MonoTag(b, color = if (active) Wrt.TextTertiary else Wrt.TextDim, border = if (active) Wrt.BorderInput else Wrt.BorderFaint)
                    }
                }
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("${ssid.clients}", style = mono(11.5f, 500, if (active) Wrt.TextTertiary else Wrt.TextDim))
                    Text(pluralStringResource(R.plurals.dashboard_ssid_clients_unit, ssid.clients), style = mono(11.5f, 500, Wrt.TextDim))
                }
                WToggle(on) { enabled[i] = !enabled[i] }
            }
            if (i < ssids.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
        }
    }
}

/** Rebooting cuts the network for everyone, so it takes a deliberate 3 s hold. */
@Composable
private fun RebootDialog(ops: RouterOps, routerName: String, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<Outcome?>(null) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.Red.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text(stringResource(R.string.dashboard_reboot_title, routerName), style = sans(15f, 650, Wrt.Red))
            Text(
                stringResource(R.string.dashboard_reboot_body),
                style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
            val done = result
            if (done != null) {
                Text(
                    done.text.resolve(),
                    style = mono(10.5f, 500, if (done.kind == Outcome.Kind.Failed) Wrt.Red else Wrt.AccentInk),
                    modifier = Modifier.padding(top = 12.dp),
                )
                Spacer(Modifier.height(14.dp))
                PrimaryButton(stringResource(R.string.common_done), onClick = onDismiss)
            } else {
                Spacer(Modifier.height(16.dp))
                HoldToConfirm(stringResource(R.string.dashboard_reboot_hold)) {
                    scope.launch { result = ops.reboot() }
                }
                Text(
                    stringResource(R.string.dashboard_hold_hint),
                    style = sans(10.5f, 400, Wrt.TextDim),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                GhostButton(stringResource(R.string.common_cancel), onClick = onDismiss)
            }
        }
    }
}

/** A speed test leaves the house, so it says where it goes and how much it pulls. */
@Composable
private fun SpeedtestDialog(ops: RouterOps, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var phase by remember { mutableStateOf(SpeedPhase.Download) }
    var result by remember { mutableStateOf<SpeedResult?>(null) }
    Dialog(onDismissRequest = { if (!running) onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text(stringResource(R.string.dashboard_speed_title), style = sans(15f, 650))
            Text(
                pluralStringResource(
                    R.plurals.dashboard_speed_body, Commands.SPEEDTEST_SECONDS,
                    (Commands.SPEEDTEST_UP_BYTES / 1_000_000).toInt(), Commands.SPEEDTEST_HOST, Commands.SPEEDTEST_SECONDS,
                ),
                style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
            val outcome = result
            if (outcome != null) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp)
                        .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
                        .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                        .padding(horizontal = 13.dp, vertical = 12.dp)
                ) {
                    if (outcome.error != null) {
                        Text(outcome.error.resolve(), style = sans(12f, 500, Wrt.Red))
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "↓ ${String.format("%.1f", outcome.downMbps)}", // i18n-keep: a number format
                                    style = mono(18f, 600, Wrt.AccentInk),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Text(
                                    stringResource(
                                        R.string.dashboard_speed_leg,
                                        Telemetry.bytesLabel(outcome.downBytes), String.format("%.1f", outcome.downSeconds), // i18n-keep: a number format
                                    ),
                                    style = mono(10f, 500, Wrt.TextDim),
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                if (outcome.hasUpload) {
                                    Text(
                                        "↑ ${String.format("%.1f", outcome.upMbps)}", // i18n-keep: a number format
                                        style = mono(18f, 600, Wrt.Blue),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                    Text(
                                        stringResource(
                                            R.string.dashboard_speed_leg,
                                            Telemetry.bytesLabel(outcome.upBytes), String.format("%.1f", outcome.upSeconds), // i18n-keep: a number format
                                        ),
                                        style = mono(10f, 500, Wrt.TextDim),
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                } else {
                                    Text("↑ —", style = mono(18f, 600, Wrt.TextDim), maxLines = 1)
                                }
                            }
                            Text("Mbps", style = mono(10.5f, 500, Wrt.TextDim), modifier = Modifier.padding(bottom = 3.dp)) // i18n-keep: the unit's symbol
                        }
                        outcome.uploadError?.let {
                            Text(it.resolve(), style = sans(10f, 400, Wrt.Amber), modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                when {
                    running && phase == SpeedPhase.Download -> stringResource(R.string.dashboard_speed_downloading)
                    running -> stringResource(R.string.dashboard_speed_uploading)
                    result != null -> stringResource(R.string.common_run_again)
                    else -> stringResource(R.string.common_run_test)
                },
                onClick = {
                    if (!running) {
                        running = true
                        scope.launch {
                            phase = SpeedPhase.Download
                            result = ops.speedtest(onPhase = { phase = it })
                            running = false
                        }
                    }
                },
            )
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(if (result != null) R.string.common_close else R.string.common_cancel), onClick = { if (!running) onDismiss() })
        }
    }
}

/** Fills over a 3 s hold; letting go early cancels. Shared with the firmware flash. */
@Composable
fun HoldToConfirm(label: String, onConfirm: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptics = rememberHoldHaptics()
    var done by remember { mutableStateOf(false) }
    // True from press until release or completion: the release pulse belongs only to a hold
    // that was actually under way, and the pointer loop below can report a release more than once.
    var live by remember { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, Wrt.Red.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent()
                        val pressed = currentEvent.changes.any { it.pressed }
                        if (pressed && !done && !progress.isRunning) {
                            live = true
                            scope.launch {
                                // The feel runs as a child of the hold, so stopping the fill stops it too.
                                val train = launch { haptics.train { progress.value } }
                                progress.animateTo(
                                    1f,
                                    tween(((1f - progress.value) * 3000).toInt(), easing = LinearEasing),
                                )
                                train.cancel()
                                if (progress.value >= 1f) {
                                    done = true
                                    live = false
                                    haptics.confirm()
                                    onConfirm()
                                }
                            }
                        } else if (!pressed && !done) {
                            val wasLive = live
                            live = false
                            scope.launch {
                                progress.stop()
                                if (wasLive) haptics.release()
                                progress.animateTo(0f, tween(180))
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(progress.value)
                .height(46.dp)
                .background(Wrt.Red.copy(alpha = 0.3f))
        )
        Text(label, style = sans(13.5f, 650, Wrt.Red))
    }
}

@Composable
private fun QuickAction(modifier: Modifier, icon: ImageVector, label: String, onClick: (() -> Unit)? = null) {
    Column(
        modifier
            .fillMaxHeight()
            .height(56.dp)
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(11.dp))
            .background(Wrt.BgCard, RoundedCornerShape(11.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, label, Modifier.size(18.dp), tint = Wrt.TextTertiary)
        Spacer(Modifier.height(5.dp))
        Text(label, style = sans(10.5f, 600, Wrt.TextSecondary))
    }
}
