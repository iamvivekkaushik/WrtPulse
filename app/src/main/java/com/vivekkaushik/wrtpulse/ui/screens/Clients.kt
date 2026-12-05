package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState as rememberHScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import android.os.SystemClock
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.data.Pause
import com.vivekkaushik.wrtpulse.data.PauseChoice
import com.vivekkaushik.wrtpulse.data.PauseState
import com.vivekkaushik.wrtpulse.data.RouterClock
import com.vivekkaushik.wrtpulse.ops.Commands
import java.time.Duration
import java.time.LocalDateTime
import kotlin.math.abs
import com.vivekkaushik.wrtpulse.data.Client
import com.vivekkaushik.wrtpulse.data.Demo
import androidx.compose.runtime.LaunchedEffect
import com.vivekkaushik.wrtpulse.data.Inventory
import com.vivekkaushik.wrtpulse.data.installFailed
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.resolve
import androidx.compose.ui.platform.LocalContext
import com.vivekkaushik.wrtpulse.data.LiveTicker
import com.vivekkaushik.wrtpulse.data.Telemetry
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.ScheduleState
import com.vivekkaushik.wrtpulse.ops.Schedules
import com.vivekkaushik.wrtpulse.ui.ConnectionTopBar
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.SignalBars
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt

@Composable
fun ClientsScreen(
    ticker: LiveTicker,
    live: Inventory?,
    liveLatencyMs: Int? = null,
    routerName: String,
    onRouterTap: () -> Unit,
    onRename: (mac: String, name: String) -> Unit = { _, _ -> },
    /** Opens a client's bedtime schedule. */
    onSchedule: (Client) -> Unit = {},
    /** Opens Clients › Usage. */
    onUsage: () -> Unit = {},
    /** With daily nlbwmon periods: reads the month's earlier days for "this period". */
    loadPeriodBase: suspend () -> Unit = {},
    /** A device to open the card of: a new-device alert's tap (#17). */
    focusMac: String? = null,
    /**
     * A device to review blocking: a new-device alert's Block (#17). The alert never changes the
     * firewall itself; this sheet shows the device and the exact command, and Block here applies it.
     */
    blockReviewMac: String? = null,
    onBlockReviewClosed: () -> Unit = {},
) {
    // Saveable, so that a trip into a client's schedule and back finds the card, the filter and
    // the sort as they were (MainActivity holds them only for that trip).
    var expandedMac by rememberSaveable { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var byUsage by rememberSaveable { mutableStateOf(false) }
    val hasUsage = live?.nlbwPresent == true && live.totals.isNotEmpty()
    // With daily periods the live counters are today only; "this period" adds the month's days,
    // read on open and again when a day rolls over. Without them there is nothing to add.
    val daily = live?.nlbwDaily == true
    LaunchedEffect(live, daily, live?.periodRolls) {
        if (live == null) return@LaunchedEffect
        if (daily) loadPeriodBase() else if (live.periodBase != null) live.usePeriodBase(null)
    }
    val fresh = (if (live != null) live.clients.toList() else Demo.clients)
        .let { if (byUsage && hasUsage) it.sortedByDescending { c -> c.usageTotal } else it }
    // The order the rows were first drawn in, held while the screen is open. Re-sorting on
    // every tick moved a card out from under the user's thumb as signal strength wavered,
    // and took an open rename dialog with it. Pull to refresh, or the usage toggle, re-sorts.
    var held by remember { mutableStateOf(emptyList<String>()) }
    val all = stableOrder(held, fresh)
    SideEffect { held = all.map { it.mac } }

    val wireless = all.filter { it.bars > 0 }
    val wired = all.filter { it.bars == -1 && !it.offline && !it.blocked }
    // A block outranks a pause: the device is cut off either way, and Block is the one that
    // stays, so it is listed where Unblock is.
    val paused = all.filter { it.paused && !it.blocked }
    val blocked = all.filter { it.blocked }
    val offline = all.filter { it.offline }
    val shown = when (filter) {
        1 -> wireless
        2 -> wired
        3 -> paused
        4 -> blocked
        5 -> offline
        else -> all
    }
    // The pause sheet's client and where its result goes. Closing only hides the sheet, so it
    // keeps its content while it slides away.
    var pauseFor by remember { mutableStateOf<Pair<Client, (String) -> Unit>?>(null) }
    var pauseOpen by remember { mutableStateOf(false) }
    var pauseOpenings by remember { mutableIntStateOf(0) }
    val defaultExpand = shown.firstOrNull { !it.blocked && !it.offline }?.mac
    // The open card is the one the user tapped, or the first online client until they tap
    // one. Either way it is pinned, so a refresh that changes who comes first cannot fold it.
    val expandKey = expandedMac?.takeIf { mac -> shown.any { it.mac == mac } } ?: defaultExpand
    LaunchedEffect(expandKey) { if (expandKey != null) expandedMac = expandKey }
    LaunchedEffect(focusMac) { if (focusMac != null) { filter = 0; expandedMac = focusMac } }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
            ConnectionTopBar(
                routerName = routerName,
                latencyMs = liveLatencyMs ?: ticker.latencyMs,
                onRouterTap = onRouterTap,
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Text("Clients", style = sans(16f, 650))
                Text("${all.size}", style = mono(11.5f, 500, Wrt.AccentInk))
                FlexSpacer()
                Icon(
                    WrtIcons.Bars,
                    "usage history",
                    Modifier.clickable(onClick = onUsage).padding(4.dp).size(18.dp),
                    tint = Wrt.TextTertiary,
                )
                Icon(WrtIcons.Search, "search", Modifier.size(18.dp), tint = Wrt.TextTertiary)
            }
            Row(
                Modifier
                    .horizontalScroll(rememberHScrollState())
                    .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(
                    "All ${all.size}",
                    "Wireless ${wireless.size}",
                    "Wired ${wired.size}",
                    "Paused ${paused.size}",
                    "Blocked ${blocked.size}",
                    "Offline ${offline.size}",
                ).forEachIndexed { i, label ->
                    FilterChip(label, selected = i == filter, size = 11.5f, padH = 11.dp, padV = 5.dp, onClick = { filter = i })
                }
            }
            var nlbwDialogOpen by remember { mutableStateOf(false) }
            if (nlbwDialogOpen && live != null) {
                PackageInstallDialog(
                    title = "Install nlbwmon?",
                    blurb = "Adds a small bandwidth accounting service to the router.",
                    plan = live::planNlbwInstall,
                    install = live::installNlbw,
                    onDismiss = { nlbwDialogOpen = false },
                )
            }
            if (live != null && live.nlbwPresent == false) {
                NlbwOfferBanner(onSetUp = { nlbwDialogOpen = true })
            } else if (hasUsage) {
                UsageSummaryStrip(
                    clients = all,
                    label = live?.periodLabel ?: "this period",
                    sortedByUsage = byUsage,
                    onToggleSort = { byUsage = !byUsage; held = emptyList() },
                )
            }
            PullToRefresh(
                Modifier.weight(1f),
                enabled = live != null,
                onRefresh = { live?.tickOnce(); held = emptyList() },
            ) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    shown.forEach { client ->
                        // Keyed by MAC so a card's state, an open dialog included, follows its
                        // client if a row does move — a device joining or leaving above it.
                        key(client.mac) {
                            val expandable = live != null || (!client.blocked && !client.offline)
                            if (client.mac == expandKey && expandable) {
                                ExpandedClientCard(
                                    client, ticker, live, onRename,
                                    onPause = { c, report -> pauseFor = c to report; pauseOpenings++; pauseOpen = true },
                                    onSchedule = onSchedule,
                                )
                            } else {
                                ClientRow(client, onClick = { if (expandable) expandedMac = client.mac })
                            }
                        }
                    }
                    if (live != null && shown.isEmpty()) {
                        Text(
                            if (live.stale) "Waiting for the router…" else "Nothing here",
                            style = mono(11f, 500, Wrt.TextDim),
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                        )
                    }
                    if (filter == 3 && shown.isNotEmpty()) PausesEndOnTheirOwnNote()
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
        // The review an alert's Block opens. Kept while it slides away, like the pause sheet.
        var reviewing by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(blockReviewMac) { if (blockReviewMac != null) reviewing = blockReviewMac }
        SheetHost(visible = blockReviewMac != null, onDismiss = onBlockReviewClosed) {
            reviewing?.let { mac ->
                key(mac) {
                    BlockReviewSheet(
                        mac = mac,
                        client = (if (live != null) live.clients.toList() else Demo.clients).firstOrNull { it.mac.equals(mac, ignoreCase = true) },
                        live = live,
                        onDone = onBlockReviewClosed,
                    )
                }
            }
        }
        SheetHost(visible = pauseOpen, onDismiss = { pauseOpen = false }) {
            val target = pauseFor
            if (target != null && live != null) {
                // Each opening starts from its own clock read; closing keeps the content as it is.
                key(pauseOpenings) {
                    PauseSheet(
                        client = target.first,
                        live = live,
                        active = pauseOpen,
                        onDone = { msg -> target.second(msg); pauseOpen = false },
                        onCancel = { pauseOpen = false },
                    )
                }
            }
        }
    }
}

/** Under the Paused filter: why nothing on this phone has to stay on for a pause to end. */
@Composable
private fun PausesEndOnTheirOwnNote() {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 14.dp)
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .background(Wrt.Accent.copy(alpha = 0.05f), RoundedCornerShape(12.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(WrtIcons.Check, null, Modifier.padding(top = 1.dp).size(15.dp), tint = Wrt.AccentInk)
        Text(
            "Each pause ends on the router at its own time, with or without this phone. " +
                "An expired rule is cleared the next time the app connects.",
            style = sans(11.5f, 400, Wrt.AccentBody, lineHeight = 17.sp),
        )
    }
}

/**
 * [fresh] in the order [held] names, so rows stay where the user last saw them. A client
 * [held] does not name — a device that just joined — goes at the bottom rather than among
 * its kind, which would push down every row below it; one that left drops out.
 */
internal fun stableOrder(held: List<String>, fresh: List<Client>): List<Client> {
    val byMac = fresh.associateBy { it.mac }
    val heldMacs = held.toSet()
    return held.mapNotNull { byMac[it] } + fresh.filter { it.mac !in heldMacs }
}

/**
 * What nlbwmon buys you, made visible: total traffic this accounting period, the busiest
 * device, and a tap to rank the list by usage.
 */
@Composable
private fun UsageSummaryStrip(clients: List<Client>, label: String, sortedByUsage: Boolean, onToggleSort: () -> Unit) {
    val down = clients.sumOf { it.usageDown ?: 0L }
    val up = clients.sumOf { it.usageUp ?: 0L }
    val top = clients.maxByOrNull { it.usageTotal }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
            .border(
                1.dp,
                if (sortedByUsage) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderCard,
                RoundedCornerShape(12.dp),
            )
            .background(
                if (sortedByUsage) Wrt.Accent.copy(alpha = 0.06f) else Wrt.BgCard,
                RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onToggleSort)
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("↓ ${Telemetry.bytesLabel(down)}", style = mono(12f, 600, Wrt.AccentInk), maxLines = 1, softWrap = false)
                Text("↑ ${Telemetry.bytesLabel(up)}", style = mono(12f, 600, Wrt.Blue), maxLines = 1, softWrap = false)
                Text(label, style = sans(10.5f, 400, Wrt.TextDim), maxLines = 1, softWrap = false)
            }
            if (top != null && top.usageTotal > 0) {
                Text(
                    "busiest: ${top.name} · ${Telemetry.bytesLabel(top.usageTotal)}",
                    style = sans(10.5f, 400, Wrt.TextSecondary),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        Text(
            if (sortedByUsage) "By usage ✓" else "By usage",
            style = sans(11.5f, 600, if (sortedByUsage) Wrt.AccentInk else Wrt.TextTertiary),
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun NlbwOfferBanner(onSetUp: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .background(Wrt.Accent.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("Per-client usage", style = sans(12.5f, 600))
            Text(
                "Install nlbwmon on the router to meter each device",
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

/**
 * Nothing installs until the user has seen the size and the space that will remain. [then]
 * is what the package was wanted for, offered once it lands; without it the dialog just closes.
 * Also the WireGuard page's offer of wireguard-tools, which passes the [command] Install runs
 * so it is on screen before it runs.
 */
@Composable
internal fun PackageInstallDialog(
    title: String,
    blurb: String,
    plan: suspend () -> InstallPlan,
    install: suspend () -> String,
    onDismiss: () -> Unit,
    thenLabel: String? = null,
    then: (() -> Unit)? = null,
    command: String? = null,
) = InstallDialog(
    title, blurb, plan, { install().let { InstallResult(it, failed = installFailed(it)) } },
    onDismiss, thenLabel, then, command,
)

/**
 * [PackageInstallDialog] for a store whose install returns an [Outcome] (#18): its kind, not its
 * words, says whether the install failed.
 */
@Composable
internal fun PackageInstallDialogOutcome(
    title: String,
    blurb: String,
    plan: suspend () -> InstallPlan,
    install: suspend () -> Outcome,
    onDismiss: () -> Unit,
    thenLabel: String? = null,
    then: (() -> Unit)? = null,
    command: String? = null,
) {
    val resources = LocalContext.current.resources
    InstallDialog(
        title, blurb, plan, { install().let { InstallResult(it.text.resolve(resources), failed = !it.ok) } },
        onDismiss, thenLabel, then, command,
    )
}

/** What an install came to, as the dialog shows it. */
private class InstallResult(val text: String, val failed: Boolean)

@Composable
private fun InstallDialog(
    title: String,
    blurb: String,
    plan: suspend () -> InstallPlan,
    install: suspend () -> InstallResult,
    onDismiss: () -> Unit,
    thenLabel: String?,
    then: (() -> Unit)?,
    command: String?,
) {
    val fetchPlan = plan
    val scope = rememberCoroutineScope()
    var plan by remember { mutableStateOf<InstallPlan?>(null) }
    var installing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<InstallResult?>(null) }
    LaunchedEffect(Unit) { plan = fetchPlan() }

    Dialog(onDismissRequest = { if (!installing) onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text(title, style = sans(15f, 650))
            Text(
                blurb,
                style = sans(11.5f, 400, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(14.dp))
            val p = plan
            if (p?.problem != null) {
                Text(p.problem!!, style = sans(12f, 500, Wrt.Red))
            } else {
                // Drawn while the plan is still being fetched too, its figures pending, so the
                // dialog keeps one height instead of growing under the user's thumb.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
                        .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                        .padding(horizontal = 13.dp, vertical = 11.dp)
                ) {
                    val total = p?.totalBytes
                    val freeBytes = p?.availKb?.let { it * 1024 }
                    PlanRow(
                        "Install size",
                        when {
                            p == null -> "…"
                            total != null ->
                                preciseBytes(total) + if (p.packages.size > 1) " · ${p.packages.size} packages" else ""
                            else -> "unknown (${p.packageManager})"
                        },
                    )
                    PlanRow("Free space now", if (p == null) "…" else freeBytes?.let { preciseBytes(it) } ?: "—")
                    PlanRow(
                        "After install",
                        when {
                            p == null -> "…"
                            total != null && freeBytes != null -> "≈ ${preciseBytes(freeBytes - total)}"
                            else -> "—"
                        },
                        highlight = true,
                    )
                    Text(
                        if (p == null) "Checking the package feed and free space…"
                        else "Sizes come from ${p.packageManager}; free space from df /overlay.",
                        style = sans(9.5f, 400, Wrt.TextDim),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                if (command != null) {
                    Spacer(Modifier.height(10.dp))
                    CodeLine(command)
                }
            }
            if (result != null) {
                Text(
                    result!!.text,
                    style = mono(10.5f, 500, if (result!!.failed) Wrt.Red else Wrt.AccentInk),
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            if (result?.failed == false) {
                if (then != null && thenLabel != null) {
                    PrimaryButton(thenLabel, onClick = { then(); onDismiss() })
                    Spacer(Modifier.height(6.dp))
                    GhostButton("Close", onClick = onDismiss)
                } else {
                    PrimaryButton("Done", onClick = onDismiss)
                }
            } else if (p?.problem == null) {
                // Install waits for the plan; once running, the install cannot be called back,
                // so Cancel goes quiet instead of looking like it would stop it.
                PrimaryButton(
                    if (installing) "Installing…" else "Install",
                    enabled = p != null && !installing,
                    onClick = {
                        installing = true
                        result = null
                        scope.launch {
                            result = install()
                            installing = false
                        }
                    },
                )
                Spacer(Modifier.height(6.dp))
                GhostButton("Cancel", enabled = !installing, onClick = onDismiss)
            } else {
                GhostButton("Close", onClick = onDismiss)
            }
        }
    }
}

/** Enough precision that a small install still visibly moves the "after" figure. */
fun preciseBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.2f GB".format(bytes / 1e9)
    bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1e6)
    bytes >= 1_000L -> "%.0f kB".format(bytes / 1e3)
    else -> "$bytes B"
}

@Composable
fun PlanRow(label: String, value: String, highlight: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = mono(10.5f, 500, Wrt.TextDim))
        FlexSpacer()
        Text(value, style = mono(12f, if (highlight) 600 else 500, if (highlight) Wrt.AccentInk else Wrt.TextPrimary))
    }
}

@Composable
private fun ExpandedClientCard(
    client: Client,
    ticker: LiveTicker,
    live: Inventory?,
    onRename: (mac: String, name: String) -> Unit,
    onPause: (Client, report: (String) -> Unit) -> Unit = { _, _ -> },
    onSchedule: (Client) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var actionMsg by remember(client.mac) { mutableStateOf<String?>(null) }
    var actionBusy by remember(client.mac) { mutableStateOf(false) }
    var renameOpen by remember(client.mac) { mutableStateOf(false) }
    var reserveOpen by remember(client.mac) { mutableStateOf(false) }
    var wolSetupOpen by remember(client.mac) { mutableStateOf(false) }
    // A block outranks a pause: the card offers Unblock, not Resume.
    val pause = client.pause?.takeIf { !client.blocked }

    fun runAction(block: suspend () -> String) {
        if (live == null || actionBusy) return
        actionBusy = true
        actionMsg = "Working…"
        scope.launch {
            actionMsg = block()
            actionBusy = false
        }
    }

    if (renameOpen) {
        WrtInputDialog(
            title = "Rename client",
            label = "NAME",
            initial = client.name,
            confirmLabel = "Save name",
            onDismiss = { renameOpen = false },
            onConfirm = { value ->
                renameOpen = false
                if (value.isNotBlank()) onRename(client.mac, value.trim())
            },
        )
    }
    if (reserveOpen) {
        WrtInputDialog(
            title = "Static IP for ${client.name}",
            label = "IP ADDRESS",
            initial = client.staticIp ?: client.ip.takeIf { it != "—" } ?: "",
            confirmLabel = "Reserve",
            keyboard = KeyboardType.Number,
            onDismiss = { reserveOpen = false },
            onConfirm = { value ->
                reserveOpen = false
                if (value.isNotBlank()) runAction { live!!.reserve(client.mac, value.trim(), client.name) }
            },
        )
    }
    if (wolSetupOpen && live != null) {
        PackageInstallDialog(
            title = "Wake-on-LAN needs etherwake",
            blurb = "The router has nothing to send the magic packet with. etherwake is a small " +
                "tool that does only that, with no service running in the background.",
            plan = live::planWolInstall,
            install = live::installWol,
            onDismiss = { wolSetupOpen = false },
            thenLabel = "Wake ${client.name}",
            then = { runAction { live.wake(client.mac) } },
        )
    }
    Column(
        Modifier
            .padding(horizontal = 10.dp)
            .fillMaxWidth()
            .border(1.dp, (if (pause != null || client.bedtime) Wrt.Amber else Wrt.AccentInk).copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .background(Wrt.BgCard, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            ClientLinkIcon(client)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(client.name, style = sans(14f, 650))
                    if (client.editable) Icon(WrtIcons.Pencil, "rename", Modifier.size(11.dp), tint = Wrt.TextDim)
                }
                Text(
                    "${client.ip} · ${client.mac}",
                    style = mono(9f, 500, Wrt.TextDim),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            if (pause != null) {
                MonoTag("PAUSED", color = Wrt.Amber, border = Wrt.Amber.copy(alpha = 0.45f), size = 9f)
            }
            if (client.staticIp != null) {
                MonoTag("STATIC", color = Wrt.Blue, border = Wrt.Blue.copy(alpha = 0.45f), size = 9f)
            }
            if (client.network.isNotEmpty()) MonoTag(client.network, size = 9f)
        }
        if (client.staticIp != null && client.staticIp != client.ip) {
            // The reservation only takes effect on the client's next DHCP renewal.
            Text(
                "reserved ${client.staticIp} · applies on next renewal",
                style = mono(9.5f, 500, Wrt.Blue),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (pause != null) {
            PausedPanel(client, pause)
        } else Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 11.dp)
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
                .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Rates take the flexible half: PHY link rates are long enough to overflow the
            // row, and if anything has to give it should be them, not the signal/lease pair.
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (client.offline) {
                    Text("offline", style = mono(11f, 600, Wrt.TextDim), maxLines = 1)
                } else {
                    val down = client.downMbps ?: if (live != null) null else ticker.clientDown
                    val up = client.upMbps ?: if (live != null) null else ticker.clientUp
                    Text(
                        "↓ ${down?.let { String.format("%.1f", it) } ?: "—"} Mb/s",
                        style = mono(11f, 600, Wrt.AccentInk),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "↑ ${up?.let { String.format("%.1f", it) } ?: "—"} Mb/s",
                        style = mono(11f, 600, Wrt.Blue),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                client.signalDbm?.let { "$it dBm" } ?: if (live != null) "—" else "-52 dBm",
                style = mono(10f, 500, Wrt.TextTertiary),
                maxLines = 1,
                softWrap = false,
            )
            Text(
                client.leaseLabel ?: if (live != null) "no lease" else "lease 23 h",
                style = mono(10f, 500, Wrt.TextDim),
                maxLines = 1,
                softWrap = false,
            )
        }
        val schedule = client.schedule
        if (schedule != null && schedule.windows.isNotEmpty()) {
            SchedulePanel(schedule, onClick = { if (live != null) onSchedule(client) })
        }
        if (client.usageDown != null || client.usageUp != null) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
                    .padding(horizontal = 11.dp, vertical = 9.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("USAGE · " + (live?.periodLabel ?: "this period").uppercase(), style = mono(9f, 600, Wrt.TextDim, letterSpacing = 0.12.em), maxLines = 1, softWrap = false)
                    FlexSpacer()
                    Text("↓ ${Telemetry.bytesLabel(client.usageDown ?: 0)}", style = mono(11f, 600, Wrt.AccentInk), maxLines = 1, softWrap = false)
                    Text("↑ ${Telemetry.bytesLabel(client.usageUp ?: 0)}", style = mono(11f, 600, Wrt.Blue), maxLines = 1, softWrap = false)
                }
                if (client.apps.isNotEmpty()) {
                    Text(
                        // With daily periods the protocols are today's: the month's days are read by MAC only.
                        (if (live?.nlbwDaily == true) "today: " else "") +
                            client.apps.joinToString(" · ") { (name, bytes) -> "$name ${Telemetry.bytesLabel(bytes)}" },
                        style = mono(10f, 500, Wrt.TextTertiary),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
        // Access first (whether the device gets out at all), then what is done to the device.
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            when {
                client.blocked -> {
                    ClientAction(Modifier.weight(1f), "Unblock", Wrt.Green, Wrt.Green.copy(alpha = 0.4f)) {
                        runAction { live!!.setBlocked(client.mac, false) }
                    }
                    ScheduleAction(Modifier.weight(1f), client) { if (live != null) onSchedule(client) }
                }
                pause != null -> {
                    ClientAction(Modifier.weight(1f), "Resume now", Wrt.Green, Wrt.Green.copy(alpha = 0.4f)) {
                        runAction { live!!.resume(client.mac) }
                    }
                    ClientAction(Modifier.weight(1f), "Change time", Wrt.TextSecondary, Wrt.BorderInput) {
                        if (live != null && !actionBusy) onPause(client) { actionMsg = it }
                    }
                    ClientAction(Modifier.weight(1f), "Block", Wrt.Red, Wrt.Red.copy(alpha = 0.4f)) {
                        runAction { live!!.setBlocked(client.mac, true) }
                    }
                }
                else -> {
                    ClientAction(
                        Modifier.weight(1f), "Pause", Wrt.AccentInk, Wrt.AccentInk.copy(alpha = 0.45f),
                        icon = WrtIcons.Pause,
                    ) {
                        when {
                            live == null || actionBusy -> Unit
                            // fw3 has no rule that ends by itself; a pause that needs this
                            // phone to end it is the thing this feature exists to avoid.
                            live.pauseSupported == false ->
                                actionMsg = "Failed: a pause needs firewall4 (OpenWrt 22.03 or newer) to end by itself; this router runs fw3"
                            else -> onPause(client) { actionMsg = it }
                        }
                    }
                    ScheduleAction(Modifier.weight(1f), client) { if (live != null) onSchedule(client) }
                    ClientAction(Modifier.weight(1f), "Block", Wrt.Red, Wrt.Red.copy(alpha = 0.4f)) {
                        runAction { live!!.setBlocked(client.mac, true) }
                    }
                }
            }
        }
        Row(Modifier.padding(top = 7.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (client.staticIp != null) {
                ClientAction(Modifier.weight(1f), "Un-static", Wrt.Blue, Wrt.Blue.copy(alpha = 0.45f)) {
                    runAction { live!!.release(client.mac) }
                }
            } else {
                ClientAction(Modifier.weight(1f), "Static IP", Wrt.TextSecondary, Wrt.BorderInput) {
                    if (live != null) reserveOpen = true
                }
            }
            ClientAction(Modifier.weight(1f), "WoL", Wrt.TextSecondary, Wrt.BorderInput) {
                // Without a sender the command can only fail with "not found"; offer the
                // package instead, the way the usage meter offers nlbwmon.
                if (live?.wolPresent == false) wolSetupOpen = true else runAction { live!!.wake(client.mac) }
            }
            ClientAction(Modifier.weight(1f), "Rename", Wrt.TextSecondary, Wrt.BorderInput) {
                if (live != null) renameOpen = true
            }
        }
        val msg = actionMsg
        if (msg != null) {
            Text(
                msg,
                style = mono(10f, 500, if (msg.startsWith("Failed")) Wrt.Red else Wrt.AccentInk),
                modifier = Modifier.padding(top = 8.dp),
            )
        } else if (pause != null) {
            Text(
                "Paused until ${pauseEndLabel(pause)} — read back from the router",
                style = mono(10f, 500, Wrt.AccentInk),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/**
 * The card's bedtime line (design 07): the window in effect, else the next to start, with when,
 * on the router's clock. A tap opens the schedule.
 */
@Composable
private fun SchedulePanel(s: ScheduleState, onClick: () -> Unit) {
    val w = s.focus ?: return
    val now = s.now
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            if (s.active) WrtIcons.Moon else WrtIcons.Clock,
            null,
            Modifier.size(13.dp),
            tint = if (s.active) Wrt.Amber else Wrt.AccentInk,
        )
        Column(Modifier.weight(1f)) {
            Text(
                w.label.ifEmpty { "Window ${w.n}" },
                style = mono(10.5f, 600),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(
                    Schedules.summary(w),
                    "off".takeIf { !w.enabled },
                    (s.windows.size - 1).takeIf { it > 0 }?.let { "$it more" },
                ).joinToString(" · "),
                style = mono(9.5f, 500, Wrt.TextDim),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        when {
            s.until != null && now != null ->
                Text(Schedules.untilLabel(s.until, now), style = mono(10f, 500, Wrt.Amber), maxLines = 1, softWrap = false)
            s.next != null && now != null ->
                Text(Schedules.startsIn(s.next, now), style = mono(10f, 500, Wrt.AccentInk), maxLines = 1, softWrap = false)
            now != null -> Text("off", style = mono(10f, 500, Wrt.TextDim), maxLines = 1, softWrap = false)
        }
    }
}

/** The card's Schedule button: accent once the client has a window, as the design draws it. */
@Composable
private fun ScheduleAction(modifier: Modifier, client: Client, onClick: () -> Unit) {
    val has = client.schedule?.windows?.isNotEmpty() == true
    ClientAction(
        modifier, "Schedule",
        if (has) Wrt.AccentInk else Wrt.TextSecondary,
        if (has) Wrt.AccentInk.copy(alpha = 0.45f) else Wrt.BorderInput,
        onClick = onClick,
    )
}

/** "21:40", or "07:00 tomorrow" when the end is not today on the router's clock. */
private fun pauseEndLabel(pause: PauseState): String {
    val stop = Pause.parse(pause.until) ?: return pause.until
    val label = Pause.whenLabel(stop, stop.minusSeconds(pause.leftSec))
    return label.removeSuffix(" today")
}

/**
 * The status panel while paused: what the device has lost and when it gets it back, from the
 * rule the router holds. No progress bar — the rule carries only its end, and a start bound
 * written just to draw one would make the pause fail open if the router's clock stepped back.
 */
@Composable
private fun PausedPanel(client: Client, pause: PauseState) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 11.dp)
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "no internet · ${Pause.leftLabel(pause.leftSec)}",
                style = mono(11f, 600, Wrt.Amber),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text("resumes ${pauseEndLabel(pause)}", style = mono(10f, 500, Wrt.TextTertiary), maxLines = 1, softWrap = false)
        }
        Text(
            when {
                client.offline -> "offline now · the pause holds if it comes back"
                client.wired -> "still on the cable · LAN reachable"
                else -> listOfNotNull("still on Wi-Fi", client.signalDbm?.let { "$it dBm" }, "LAN reachable").joinToString(" · ")
            },
            style = mono(10f, 500, Wrt.TextDim),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
fun WrtInputDialog(
    title: String,
    label: String,
    initial: String,
    confirmLabel: String,
    keyboard: KeyboardType = KeyboardType.Ascii,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text(title, style = sans(15f, 650))
            Spacer(Modifier.height(14.dp))
            SectionLabel(label)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .height(44.dp)
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = value,
                    onValueChange = { value = it },
                    textStyle = mono(13f, 500),
                    singleLine = true,
                    cursorBrush = SolidColor(Wrt.AccentInk),
                    keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(confirmLabel, onClick = { onConfirm(value) })
            Spacer(Modifier.height(6.dp))
            GhostButton("Cancel", onClick = onDismiss)
        }
    }
}

@Composable
private fun ClientAction(
    modifier: Modifier,
    label: String,
    textColor: Color,
    border: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit = {},
) {
    Row(
        modifier
            .height(33.dp)
            .border(1.dp, border, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(13.dp), tint = textColor)
            Spacer(Modifier.size(6.dp))
        }
        Text(label, style = sans(11.5f, 600, textColor), maxLines = 1, softWrap = false)
    }
}

/**
 * How this client is attached, in one glyph.
 *
 * Wired and offline both carry `bars = -1`, and both used to render the same grey plug — so
 * a machine sitting on the cable looked exactly like one that had gone home. A live cable is
 * a good link, so it gets the same green a strong signal does; an absent device gets a
 * faint generic one, because nothing here knows how it used to be connected.
 */
@Composable
private fun ClientLinkIcon(client: Client) {
    when {
        client.blocked -> Icon(WrtIcons.Blocked, "blocked", Modifier.size(15.dp), tint = Wrt.Red)
        client.paused -> Icon(WrtIcons.Pause, "paused", Modifier.size(15.dp), tint = Wrt.Amber)
        client.bedtime -> Icon(WrtIcons.Moon, "schedule in effect", Modifier.size(15.dp), tint = Wrt.Amber)
        // The row already carries alpha 0.65 for offline; dimming the tint as well made the
        // glyph almost invisible rather than merely inactive.
        client.offline -> Icon(WrtIcons.Clients, "offline", Modifier.size(15.dp), tint = Wrt.TextTertiary)
        client.wired -> Icon(WrtIcons.Ethernet, "wired", Modifier.size(16.dp), tint = Wrt.Green)
        else -> SignalBars(client.bars, client.barColor)
    }
}

@Composable
private fun ClientRow(client: Client, onClick: () -> Unit) {
    Column(Modifier.padding(horizontal = 10.dp).alpha(if (client.blocked || client.offline) 0.65f else 1f)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            ClientLinkIcon(client)
            Column(Modifier.weight(1f)) {
                Text(client.name, style = sans(13.5f, 600, if (client.blocked || client.offline) Wrt.TextSecondary else Wrt.TextPrimary))
                Text(
                    "${client.ip} · ${client.mac}",
                    style = mono(9f, 500, Wrt.TextDim),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                val pause = client.pause
                when {
                    client.blocked -> MonoTag("BLOCKED", color = Wrt.Red, border = Wrt.Red.copy(alpha = 0.45f), size = 9f)
                    pause != null -> {
                        MonoTag("PAUSED", color = Wrt.Amber, border = Wrt.Amber.copy(alpha = 0.45f), size = 9f)
                        Text(
                            Pause.leftLabel(pause.leftSec),
                            style = mono(9.5f, 500, Wrt.Amber),
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    client.bedtime -> {
                        val s = client.schedule!!
                        MonoTag("BEDTIME", color = Wrt.Amber, border = Wrt.Amber.copy(alpha = 0.45f), size = 9f)
                        if (s.until != null && s.now != null) {
                            Text(
                                Schedules.untilLabel(s.until, s.now),
                                style = mono(9.5f, 500, Wrt.Amber),
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    client.offline -> MonoTag("OFFLINE", color = Wrt.TextDim, border = Wrt.BorderFaint, size = 9f)
                    client.network.isNotEmpty() -> MonoTag(client.network, size = 9f)
                }
                // A window later today, on the router's clock: when this device goes to sleep.
                val sleeps = client.schedule?.takeIf { !client.blocked && pause == null }?.let { Schedules.sleepsLabel(it) }
                if (sleeps != null) {
                    Text(
                        sleeps,
                        style = mono(9.5f, 500, Wrt.AccentInk),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (client.staticIp != null) {
                    Text(
                        "STATIC",
                        style = mono(8.5f, 600, Wrt.Blue),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (client.usageTotal > 0 && sleeps == null && !client.bedtime) {
                    Text(
                        Telemetry.bytesLabel(client.usageTotal),
                        style = mono(9.5f, 500, Wrt.TextDim),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp).height(1.dp).background(Wrt.BorderRow))
    }
}

/**
 * Choose how long, against the router's own clock, and see the exact script before it runs.
 *
 * The clock is read when the sheet opens and once a minute after, and carried forward between
 * reads on the phone's monotonic clock, so the end shown, the command shown and the command
 * run are the same text. The phone's wall clock is shown beside it only to point out a
 * router whose time disagrees; the pause follows the router.
 */
@Composable
private fun PauseSheet(
    client: Client,
    live: Inventory,
    active: Boolean,
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var clock by remember { mutableStateOf<RouterClock?>(null) }
    var clockError by remember { mutableStateOf<String?>(null) }
    var elapsed by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var choiceIndex by remember { mutableIntStateOf(1) }
    var custom by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(active) {
        var lastRead = 0L
        while (active) {
            val now = SystemClock.elapsedRealtime()
            if (clock == null || now - lastRead >= 60_000) {
                lastRead = now
                live.routerClock()
                    .onSuccess { clock = it; clockError = null }
                    .onFailure { if (clock == null) clockError = it.message ?: "The router did not answer" }
            }
            elapsed = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }

    val c = clock
    val routerNow = c?.at(elapsed)
    val choices = listOf("15 MIN", "1 HOUR", "UNTIL ${Pause.MORNING}", "CUSTOM")
    val choice: PauseChoice? = when (choiceIndex) {
        0 -> PauseChoice.For(15)
        1 -> PauseChoice.For(60)
        2 -> PauseChoice.Until(Pause.MORNING)
        else -> Pause.parseCustom(custom)
    }
    val stop = if (routerNow != null && choice != null) Pause.stopFor(choice, routerNow) else null
    val command = stop?.let { Commands.pauseClient(client.mac, Pause.stamp(it)) }

    Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            // The name takes all the room the address leaves; a FlexSpacer beside it would
            // claim half and cut "OnePlus-7-Pro" to "OnePlu…".
            Text(
                (if (client.paused) "Change pause for " else "Pause ") + client.name,
                style = sans(16f, 650),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                client.ip,
                style = mono(11f, 500, Wrt.TextDim),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(start = 10.dp, top = 4.dp),
            )
        }
        Text(
            "No internet for this device until the time you pick. It stays on " +
                (if (client.wired) "the network" else "Wi-Fi") + " and can still reach the LAN.",
            style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
            modifier = Modifier.padding(top = 4.dp),
        )
        client.pause?.let { p ->
            Text(
                "Paused until ${pauseEndLabel(p)} now; this replaces it.",
                style = mono(10f, 500, Wrt.Amber),
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        Spacer(Modifier.height(14.dp))
        SectionLabel("FOR")
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choices.forEachIndexed { i, label ->
                val selected = i == choiceIndex
                Box(
                    Modifier
                        .weight(1f)
                        .height(38.dp)
                        .let {
                            if (selected) it.background(Wrt.Accent, RoundedCornerShape(9.dp))
                            else it.border(1.dp, Wrt.BorderInput, RoundedCornerShape(9.dp))
                        }
                        .clickable(enabled = !busy) { choiceIndex = i; error = null },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = mono(10f, if (selected) 650 else 500, if (selected) Wrt.OnAccent else Wrt.TextTertiary),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        if (choiceIndex == 3) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .height(42.dp)
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (custom.isEmpty()) {
                        Text("a time like 21:30, or minutes like 45", style = mono(12f, 500, Wrt.TextFaint))
                    }
                    BasicTextField(
                        value = custom,
                        onValueChange = { custom = it.take(8); error = null },
                        textStyle = mono(13f, 500),
                        singleLine = true,
                        cursorBrush = SolidColor(Wrt.AccentInk),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (custom.isNotBlank() && choice == null) {
                Text(
                    "Type a time like 21:30, or a number of minutes up to ${Pause.MAX_MINUTES / 60 / 24} days",
                    style = mono(10f, 500, Wrt.Red),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                .padding(horizontal = 13.dp, vertical = 10.dp)
        ) {
            PlanRow(
                "Resumes",
                when {
                    stop != null && routerNow != null -> Pause.whenLabel(stop, routerNow)
                    c == null -> "…"
                    else -> "—"
                },
                highlight = true,
            )
            PlanRow("Router clock now", routerNow?.let { "${Pause.clock(it)} · ${c.zoneLabel}" } ?: "…")
            val phoneNow = LocalDateTime.now()
            val apart = routerNow?.let { abs(Duration.between(it, phoneNow).toMinutes()) }
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("This phone", style = mono(10.5f, 500, Wrt.TextDim))
                FlexSpacer()
                Text(
                    Pause.clock(phoneNow),
                    style = mono(12f, 500, if (apart != null && apart >= 2) Wrt.Amber else Wrt.TextTertiary),
                )
            }
            if (apart != null && apart >= 2) {
                // Usually a router left on UTC (#16 sets its zone). Say when that is here, so
                // "until 07:00" on a UTC router is not mistaken for seven this morning.
                val here = if (stop != null) {
                    " It ends at ${Pause.clock(phoneNow.plus(Duration.between(routerNow, stop)))} by this phone."
                } else ""
                Text(
                    "The router's clock and this phone's disagree. The pause follows the router's.$here",
                    style = sans(11f, 400, Wrt.AmberText, lineHeight = 16.sp),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        when {
            clockError != null -> Text(
                "Failed: $clockError",
                style = mono(10.5f, 500, Wrt.Red),
                modifier = Modifier.padding(top = 10.dp),
            )
            c != null && !c.fw4 -> Text(
                "This router runs fw3. A pause needs firewall4 (OpenWrt 22.03 or newer), whose rules can end at a set time.",
                style = sans(12f, 400, Wrt.Red, lineHeight = 17.sp),
                modifier = Modifier.padding(top = 10.dp),
            )
            command != null -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
                        .background(Wrt.BgCode, RoundedCornerShape(11.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    command.lines().forEach { line ->
                        Text(
                            line,
                            style = mono(
                                10f,
                                if (line.contains("stop_date")) 650 else 500,
                                when {
                                    line.startsWith("#") -> Wrt.TextDim
                                    line.contains("stop_date") -> Wrt.TextPrimary
                                    else -> Wrt.TextSecondary
                                },
                                lineHeight = 15.sp,
                            ),
                        )
                    }
                }
                Text(
                    "The end time is part of the rule, so the router lifts it by itself: after a reboot, " +
                        "with this phone off, or with the app uninstalled.",
                    style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        error?.let {
            Text(it, style = mono(10.5f, 500, Wrt.Red, lineHeight = 15.sp), modifier = Modifier.padding(top = 10.dp))
        }

        Spacer(Modifier.height(14.dp))
        if (c == null || c.fw4) {
            PrimaryButton(
                when {
                    busy -> "Pausing…"
                    choice != null && stop != null -> Pause.buttonLabel(choice, stop)
                    else -> "Pause"
                },
                enabled = command != null && !busy,
                onClick = {
                    val until = stop?.let { Pause.stamp(it) } ?: return@PrimaryButton
                    busy = true
                    error = null
                    scope.launch {
                        val msg = live.pause(client.mac, until)
                        busy = false
                        if (msg.startsWith("Failed")) error = msg else onDone(msg)
                    }
                },
            )
            Spacer(Modifier.height(6.dp))
        }
        GhostButton(if (c != null && !c.fw4) "Close" else "Cancel", enabled = !busy, onClick = onCancel)
    }
}

/**
 * Block review (#17): where a new-device alert's Block lands. The device as the router lists it
 * now, what blocking does, and the exact command (rule 1); Block here runs it through the same
 * journaled path as the card's Block, which reads the list back afterwards (rule 3). Nothing
 * reaches the router until Block is pressed on this sheet.
 */
@Composable
private fun BlockReviewSheet(mac: String, client: Client?, live: Inventory?, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val command = Commands.blockClient(mac)
    Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 16.dp)) {
        Text(
            "Block ${client?.name ?: mac}?",
            style = sans(16f, 650),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "Cuts this device off the internet: a firewall rule rejects everything from its MAC to wan. It can still " +
                "reach the LAN. Unblock it from its card in Clients.",
            style = sans(12f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
            modifier = Modifier.padding(top = 4.dp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                .padding(horizontal = 13.dp, vertical = 10.dp)
        ) {
            PlanRow("MAC", mac)
            PlanRow("Address", client?.ip ?: "—")
            PlanRow("Network", client?.network?.ifBlank { null } ?: if (client?.offline == true) "offline" else "—")
            if (client == null) {
                Text(
                    if (live == null || live.stale) "Reading the client list…"
                    else "Not on the router's client list right now. Blocking still works when it comes back.",
                    style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(11.dp))
                .background(Wrt.BgCode, RoundedCornerShape(11.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            command.split(" && ").forEach { line ->
                Text(line, style = mono(10f, 500, Wrt.TextSecondary, lineHeight = 15.sp))
            }
        }
        result?.let {
            Text(
                it,
                style = mono(10.5f, 500, if (it.startsWith("Failed")) Wrt.Red else Wrt.Green, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        when {
            client?.blocked == true -> Text("Already blocked.", style = mono(11f, 500, Wrt.TextDim))
            live == null -> Text("Demo router: nothing to block.", style = mono(11f, 500, Wrt.TextDim))
            else -> PrimaryButton(
                if (busy) "Blocking…" else "Block",
                color = Wrt.Red,
                enabled = !busy && result?.startsWith("Failed") != true,
                onClick = {
                    busy = true
                    scope.launch {
                        val msg = live.setBlocked(mac, true)
                        busy = false
                        result = msg
                        if (!msg.startsWith("Failed")) onDone()
                    }
                },
            )
        }
        Spacer(Modifier.height(6.dp))
        GhostButton(if (client?.blocked == true || live == null) "Close" else "Cancel", enabled = !busy, onClick = onDone)
    }
}
