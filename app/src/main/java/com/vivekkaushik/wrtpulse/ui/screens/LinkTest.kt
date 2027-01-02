package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.LinkPhase
import com.vivekkaushik.wrtpulse.data.LinkTestStore
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.LinkDirection
import com.vivekkaushik.wrtpulse.ops.LinkLeg
import com.vivekkaushik.wrtpulse.ops.LinkTest
import com.vivekkaushik.wrtpulse.ops.LinkVerdict
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.WCard
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import java.util.Locale
import kotlin.math.max

/**
 * Network › Link speed test: iperf3 between this phone and the router, with the router's CPU
 * beside it. Three states on one page — set up, running, result — as the design draws them.
 * Leaving the page ends a run, on the router too.
 */
@Composable
fun LinkTestScreen(
    store: LinkTestStore?,
    latencyMs: Int,
    onBack: (() -> Unit)?,
) {
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.link_title), onBack) {
            if (store != null) PhaseTag(store.phase) else Text(
                stringResource(R.string.common_latency_ms, latencyMs),
                style = mono(10.5f, 500, Wrt.TextTertiary),
            )
        }
        if (store == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.link_connect), style = sans(12f, 500, Wrt.TextSecondary))
            }
            return@Column
        }
        // On every visit: iperf3 may have been put in or taken out elsewhere, and the phone
        // may have moved to another radio since.
        LaunchedEffect(store) { store.load() }
        DisposableEffect(store) { onDispose { store.stop() } }

        var installing by remember { mutableStateOf(false) }
        if (installing) {
            PackageInstallDialogOutcome(
                title = stringResource(R.string.link_install_title),
                blurb = stringResource(R.string.link_install_blurb),
                plan = { store.planInstall() },
                install = { store.install() },
                onDismiss = { installing = false },
                command = Commands.installPackage(LinkTest.PACKAGE),
            )
        }

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                store.running -> Running(store)
                store.legs.isNotEmpty() -> Result(store)
                else -> SetUp(store, onInstall = { installing = true })
            }
        }
    }
}

@Composable
private fun PhaseTag(phase: LinkPhase) {
    val (text, color) = when (phase) {
        LinkPhase.IDLE -> return
        LinkPhase.STARTING, LinkPhase.DOWNLOAD, LinkPhase.UPLOAD -> R.string.link_tag_running to Wrt.AccentInk
        LinkPhase.STOPPING -> R.string.link_stopping to Wrt.TextTertiary
        LinkPhase.DONE -> R.string.link_tag_done to Wrt.TextTertiary
        LinkPhase.STOPPED -> R.string.link_tag_stopped to Wrt.TextTertiary
        LinkPhase.FAILED -> R.string.link_tag_failed to Wrt.Red
    }
    MonoTag(stringResource(text), color = color, border = color.copy(alpha = 0.45f), size = 9.5f)
}

// ---------------------------------------------------------------------------------------------
// Set up
// ---------------------------------------------------------------------------------------------

@Composable
private fun SetUp(store: LinkTestStore, onInstall: () -> Unit) {
    val probe = store.probe
    Text(stringResource(R.string.link_intro), style = sans(12.5f, 400, Wrt.TextSecondary, lineHeight = 18.sp))
    store.loadError?.let {
        Text(stringResource(R.string.link_load_error, it.resolve()), style = mono(10f, 500, Wrt.Red, lineHeight = 15.sp))
    }
    if (probe != null) {
        if (probe.station != null) LinkCard(store) else Note(stringResource(R.string.link_not_wifi, probe.clientIp), Wrt.Amber)
    }

    val own = store.useOwnServer
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.link_label_server), color = Wrt.TextTertiary, modifier = Modifier.weight(1f))
            if (probe != null && !own) {
                if (probe.iperf) MonoTag(stringResource(R.string.link_tag_ready), color = Wrt.Green, border = Wrt.Green.copy(alpha = 0.45f))
                else MonoTag(stringResource(R.string.link_tag_missing), color = Wrt.Amber, border = Wrt.Amber.copy(alpha = 0.45f))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            FilterChip(stringResource(R.string.link_server_router), !own, size = 12.5f, padH = 13.dp, padV = 8.dp) { store.useOwnServer = false }
            FilterChip(stringResource(R.string.link_server_own), own, size = 12.5f, padH = 13.dp, padV = 8.dp) { store.useOwnServer = true }
        }
        if (own) {
            ServerField(store.ownServerText) { store.ownServerText = it }
            val typed = store.ownServerText.isNotBlank()
            if (typed && store.ownServer == null) {
                Text(stringResource(R.string.link_server_invalid), style = sans(12f, 400, Wrt.Amber, lineHeight = 17.sp))
            }
            Text(stringResource(R.string.link_server_own_note), style = sans(12.5f, 400, Wrt.TextSecondary, lineHeight = 18.sp))
        } else if (probe != null && !probe.iperf) {
            Text(stringResource(R.string.link_needs_iperf), style = sans(12.5f, 400, Wrt.TextPrimary, lineHeight = 18.sp))
            PrimaryButton(stringResource(R.string.link_install), onClick = onInstall)
        } else {
            Text(stringResource(R.string.link_server_note), style = sans(12.5f, 400, Wrt.TextSecondary, lineHeight = 18.sp))
            Text(
                store.serverCommand,
                style = mono(10.5f, 500, Wrt.TextLogToken, lineHeight = 16.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.BorderHair, RoundedCornerShape(8.dp))
                    .background(Wrt.BgCode, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
            if (probe?.portBusy == true) {
                Text(stringResource(R.string.link_port_busy, LinkTest.PORT), style = sans(12f, 400, Wrt.Amber, lineHeight = 17.sp))
            }
        }
    }

    Panel {
        SectionLabel(stringResource(R.string.link_label_test), color = Wrt.TextTertiary)
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            LinkDirection.entries.forEach { d ->
                FilterChip(stringResource(d.label), d == store.direction, size = 12.5f, padH = 13.dp, padV = 8.dp) { store.direction = d }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(stringResource(R.string.link_each_way), style = sans(12f, 400, Wrt.TextTertiary), modifier = Modifier.weight(1f))
            LinkTest.DURATIONS.forEach { s ->
                FilterChip(stringResource(R.string.link_seconds, s), s == store.seconds, size = 12f, padH = 13.dp, padV = 7.dp) { store.seconds = s }
            }
        }
    }

    store.error?.takeIf { store.phase == LinkPhase.FAILED }?.let { Note(it.resolve(), Wrt.Red) }
    if (store.phase == LinkPhase.STOPPED) {
        Text(stringResource(R.string.link_stopped_note), style = sans(12f, 400, Wrt.TextSecondary))
    }

    PrimaryButton(stringResource(R.string.link_start), enabled = store.ready && !store.removing) { store.start() }
    if (probe != null && !own && !probe.iperf) {
        Text(
            stringResource(R.string.link_needs_first),
            style = sans(11.5f, 400, Wrt.TextTertiary),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private val LinkDirection.label: Int
    get() = when (this) {
        LinkDirection.BOTH -> R.string.link_dir_both
        LinkDirection.DOWNLOAD -> R.string.link_dir_down
        LinkDirection.UPLOAD -> R.string.link_dir_up
    }

/** The association as the router sees it: signal, the rate it sends to the phone at, the channel. */
@Composable
private fun LinkCard(store: LinkTestStore) {
    val probe = store.probe ?: return
    val radio = probe.radio
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.link_label_link), color = Wrt.TextTertiary, modifier = Modifier.weight(1f))
            radio?.ssid?.takeIf { it.isNotEmpty() }?.let { Text(it, style = mono(10.5f, 500, Wrt.AccentInk), maxLines = 1) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Fact(stringResource(R.string.link_label_signal), store.signalNow?.let { stringResource(R.string.link_value_dbm, it) }, linkSignalColor(store.signalNow), Modifier.weight(1f))
            Fact(stringResource(R.string.link_label_rate), store.phyNow?.takeIf { it > 0 }?.let { stringResource(R.string.link_value_mbps, linkMbps(it)) }, Wrt.TextPrimary, Modifier.weight(1f))
        }
        if (radio != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val band = radio.bandGhz
                Fact(
                    stringResource(R.string.link_label_band),
                    when {
                        band != null && radio.channel != null -> stringResource(R.string.link_value_band, band, radio.channel)
                        band != null -> stringResource(R.string.link_value_band_only, band)
                        else -> null
                    },
                    Wrt.TextPrimary, Modifier.weight(1f), small = true,
                )
                Fact(stringResource(R.string.link_label_width), radio.widthMhz?.let { stringResource(R.string.link_value_width, it) }, Wrt.TextPrimary, Modifier.weight(1f), small = true)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Running
// ---------------------------------------------------------------------------------------------

@Composable
private fun Running(store: LinkTestStore) {
    val down = store.phase != LinkPhase.UPLOAD
    val color = if (down) Wrt.AccentInk else Wrt.Blue
    val each = store.runSeconds
    val elapsed = store.bars.size.coerceAtMost(each)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            store.runWays.forEach { wayDown ->
                val active = wayDown == down && store.phase != LinkPhase.STARTING
                val tone = if (active) color else Wrt.TextSecondary
                Text(
                    stringResource(if (wayDown) R.string.link_dir_down else R.string.link_dir_up),
                    style = sans(11.5f, if (active) 600 else 400, tone),
                    modifier = Modifier
                        .border(1.dp, if (active) color else Wrt.BorderInput, RoundedCornerShape(14.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Box(Modifier.weight(1f))
            Text(stringResource(R.string.link_progress, elapsed, each), style = mono(11.5f, 500, Wrt.TextSecondary))
        }
        Box(Modifier.fillMaxWidth().height(3.dp).background(Wrt.ProgressTrack, RoundedCornerShape(2.dp))) {
            Box(Modifier.fillMaxWidth(elapsed / each.toFloat()).height(3.dp).background(color, RoundedCornerShape(2.dp)))
        }
    }

    Column(Modifier.padding(horizontal = 2.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SectionLabel(
            stringResource(
                when (store.phase) {
                    LinkPhase.STARTING -> R.string.link_starting
                    LinkPhase.STOPPING -> R.string.link_stopping
                    LinkPhase.UPLOAD -> if (store.runServer != null) R.string.link_label_up_own else R.string.link_label_up
                    else -> if (store.runServer != null) R.string.link_label_down_own else R.string.link_label_down
                },
            ),
            color = Wrt.TextTertiary,
        )
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(store.bars.lastOrNull()?.let { linkMbps(it) } ?: DASH, style = sans(60f, 650, Wrt.TextPrimary, letterSpacing = (-1.5).sp))
            Text(stringResource(R.string.link_unit_mbps), style = sans(16f, 500, Wrt.TextSecondary), modifier = Modifier.padding(bottom = 12.dp))
        }
    }

    val top = linkNiceMax(store.bars.maxOrNull() ?: 0.0)
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.link_label_throughput), color = Wrt.TextTertiary, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.link_scale, linkMbps(top)), style = mono(10.5f, 500, Wrt.TextSecondary))
        }
        Bars(store.bars.map { (it / top).toFloat() }, each, color, 64.dp)
    }

    Panel {
        val cpu = store.cpuNow
        val hot = cpu != null && (cpu.busyPct >= LinkTest.CPU_LIMIT_PCT || cpu.hottestCore >= LinkTest.CORE_LIMIT_PCT)
        val tone = if (hot) Wrt.Amber else Wrt.TextPrimary
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.link_label_cpu), color = Wrt.TextTertiary, modifier = Modifier.weight(1f))
            Text(cpu?.let { stringResource(R.string.link_value_pct, it.busyPct) } ?: DASH, style = sans(20f, 650, tone))
        }
        Bars(store.cpuBars.map { it / 100f }, each, if (hot) Wrt.Amber else Wrt.TextTertiary, 44.dp)
        if (cpu != null) Text(cpuDetail(store.probe?.cores ?: 1, cpu.hottestCore, cpu.irqPct), style = mono(10.5f, 500, Wrt.TextSecondary))
        if (hot) Text(stringResource(R.string.link_cpu_flat_out), style = sans(12f, 400, Wrt.AmberText, lineHeight = 17.sp))
    }

    if (store.probe?.station != null) {
        Row(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderHair, RoundedCornerShape(12.dp))
                .background(Wrt.BgCardDim, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Fact(stringResource(R.string.link_label_signal), store.signalNow?.let { stringResource(R.string.link_value_dbm, it) }, linkSignalColor(store.signalNow), Modifier.weight(1f), small = true)
            Fact(stringResource(R.string.link_label_rate), store.phyNow?.takeIf { it > 0 }?.let { stringResource(R.string.link_value_mbps, linkMbps(it)) }, Wrt.TextPrimary, Modifier.weight(1f), small = true)
            Fact(stringResource(R.string.link_label_band), store.probe?.radio?.bandGhz?.let { stringResource(R.string.link_value_band_only, it) }, Wrt.TextPrimary, Modifier.weight(1f), small = true)
        }
    }

    // TextTertiary, not the default border: this is the only way out of a run (see GhostButton).
    GhostButton(
        stringResource(if (store.phase == LinkPhase.STOPPING) R.string.link_stopping else R.string.link_stop),
        border = Wrt.TextTertiary, textColor = Wrt.TextPrimary, enabled = store.phase != LinkPhase.STOPPING,
    ) { store.stop() }
}

// ---------------------------------------------------------------------------------------------
// Result
// ---------------------------------------------------------------------------------------------

@Composable
private fun Result(store: LinkTestStore) {
    val legs = store.legs
    val best = legs.maxBy { it.mbps }
    val phy = legs.mapNotNull { it.phyMbps }.maxOrNull()
    val cpu = legs.mapNotNull { it.cpuPct }.maxOrNull()
    val hottest = legs.mapNotNull { it.hottestCorePct }.maxOrNull()
    val signal = legs.mapNotNull { it.signalDbm }.minOrNull()

    store.verdict?.let { VerdictCard(it, phy, max(cpu ?: 0, hottest ?: 0), signal, store.runHost.orEmpty()) }
    store.error?.let { Note(it.resolve(), Wrt.Red) }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        legs.forEach { leg -> Tile(leg, own = store.runServer != null, Modifier.weight(1f)) }
    }

    Panel {
        SectionLabel(stringResource(R.string.link_label_stops), color = Wrt.TextTertiary)
        val scale = max(phy ?: 0.0, best.mbps).takeIf { it > 0 } ?: 1.0
        if (phy != null) Meter(stringResource(R.string.link_row_negotiated), stringResource(R.string.link_value_mbps, linkMbps(phy)), (phy / scale).toFloat(), Wrt.TextTertiary, Wrt.TextPrimary)
        Meter(stringResource(R.string.link_row_measured), stringResource(R.string.link_value_mbps, linkMbps(best.mbps)), (best.mbps / scale).toFloat(), if (best.download) Wrt.AccentInk else Wrt.Blue, Wrt.TextPrimary)
        if (cpu != null) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderRow))
            val hot = legs.any { it.cpuLimited }
            Meter(stringResource(R.string.link_row_cpu), stringResource(R.string.link_value_pct, cpu), cpu / 100f, if (hot) Wrt.Amber else Wrt.TextTertiary, if (hot) Wrt.Amber else Wrt.TextPrimary)
            Text(cpuDetail(store.probe?.cores ?: 1, hottest ?: cpu, legs.mapNotNull { it.irqPct }.maxOrNull() ?: 0), style = mono(10.5f, 500, Wrt.TextSecondary))
        }
    }

    Panel(gap = 0.dp, padV = 4.dp) {
        DetailRow(stringResource(if (store.runServer != null) R.string.link_row_server else R.string.link_row_router), store.runHost ?: store.host)
        signal?.let { DetailRow(stringResource(R.string.link_row_signal), stringResource(R.string.link_value_dbm, it)) }
        legs.firstNotNullOfOrNull { it.retransmits }?.let { DetailRow(stringResource(R.string.link_row_retrans), it.toString()) }
        legs.mapNotNull { it.iperfCpuPct }.maxOrNull()?.let { DetailRow(stringResource(if (store.runServer != null) R.string.link_row_iperf_cpu_own else R.string.link_row_iperf_cpu), stringResource(R.string.link_value_core_share, it)) }
        DetailRow(stringResource(R.string.link_row_test), stringResource(R.string.link_test_value, store.runSeconds), last = true)
    }

    PrimaryButton(stringResource(R.string.link_again), enabled = !store.removing) { store.start() }
    GhostButton(stringResource(R.string.link_change), border = Wrt.TextTertiary) { store.reset() }

    store.removeOutcome?.let { Text(it.resolve(), style = sans(12f, 400, Wrt.TextSecondary), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
    if (store.probe?.iperf == true) {
        Text(
            stringResource(if (store.removing) R.string.common_removing else R.string.link_remove),
            style = sans(12.5f, 500, Wrt.TextSecondary).copy(textDecoration = TextDecoration.Underline),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !store.removing) { store.startRemove() }
                .padding(vertical = 12.dp),
        )
    }
}

@Composable
private fun VerdictCard(verdict: LinkVerdict, phy: Double?, cpu: Int, signal: Int?, server: String) {
    val (title, body, tone) = when (verdict) {
        LinkVerdict.CPU_LIMITED -> Triple(R.string.link_verdict_cpu_title, stringResource(R.string.link_verdict_cpu_body, cpu), Wrt.Amber)
        LinkVerdict.WEAK_SIGNAL -> Triple(R.string.link_verdict_weak_title, stringResource(R.string.link_verdict_weak_body, signal ?: 0), Wrt.Amber)
        LinkVerdict.BELOW_RATE -> Triple(R.string.link_verdict_below_title, stringResource(R.string.link_verdict_below_body, linkMbps(phy ?: 0.0)), Wrt.Amber)
        LinkVerdict.NOT_WIFI -> Triple(R.string.link_verdict_notwifi_title, stringResource(R.string.link_verdict_notwifi_body), Wrt.Amber)
        LinkVerdict.HEALTHY -> Triple(R.string.link_verdict_healthy_title, stringResource(R.string.link_verdict_healthy_body, linkMbps(phy ?: 0.0)), Wrt.Green)
        LinkVerdict.PLAIN -> Triple(R.string.link_verdict_plain_title, stringResource(R.string.link_verdict_plain_body), Wrt.TextPrimary)
        LinkVerdict.OWN_SERVER -> Triple(R.string.link_verdict_own_title, stringResource(R.string.link_verdict_own_body, server), Wrt.TextPrimary)
    }
    WCard(Modifier.fillMaxWidth(), border = tone.copy(alpha = 0.4f), radius = 14.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(title), style = sans(15.5f, 650, tone))
            Text(body, style = sans(12.5f, 400, Wrt.TextSecondary, lineHeight = 18.sp))
        }
    }
}

@Composable
private fun Tile(leg: LinkLeg, own: Boolean, modifier: Modifier) {
    val tone = if (leg.download) Wrt.AccentInk else Wrt.Blue
    WCard(modifier, radius = 14.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            SectionLabel(stringResource(if (leg.download) R.string.link_tile_down else R.string.link_tile_up), color = tone)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(linkMbps(leg.mbps), style = sans(30f, 650, Wrt.TextPrimary, letterSpacing = (-0.6).sp))
                Text(stringResource(R.string.link_unit_mbps), style = sans(12f, 400, Wrt.TextSecondary), modifier = Modifier.padding(bottom = 6.dp))
            }
            val sub = when {
                own && leg.download -> R.string.link_tile_down_own_sub
                own -> R.string.link_tile_up_own_sub
                leg.download -> R.string.link_tile_down_sub
                else -> R.string.link_tile_up_sub
            }
            Text(stringResource(sub), style = sans(11f, 400, Wrt.TextTertiary))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Pieces
// ---------------------------------------------------------------------------------------------

/** The other server's address, as Diagnostics takes its target. */
@Composable
private fun ServerField(value: String, onChange: (String) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(stringResource(R.string.link_server_hint), style = mono(13.5f, 500, Wrt.TextFaint))
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = mono(13.5f, 500, Wrt.TextPrimary),
            singleLine = true,
            cursorBrush = SolidColor(Wrt.AccentInk),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Panel(gap: Dp = 10.dp, padV: Dp = 14.dp, body: @Composable () -> Unit) {
    WCard(Modifier.fillMaxWidth(), radius = 14.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = padV), verticalArrangement = Arrangement.spacedBy(gap)) { body() }
    }
}

@Composable
private fun Note(text: String, tone: Color) {
    WCard(Modifier.fillMaxWidth(), border = tone.copy(alpha = 0.4f), radius = 12.dp) {
        Text(text, style = sans(12.5f, 400, Wrt.TextPrimary, lineHeight = 18.sp), modifier = Modifier.padding(12.dp))
    }
}

@Composable
private fun Fact(label: String, value: String?, color: Color, modifier: Modifier, small: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = sans(11f, 400, Wrt.TextTertiary))
        Text(value ?: DASH, style = sans(if (small) 13.5f else 17f, 600, if (value == null) Wrt.TextTertiary else color), maxLines = 1)
    }
}

@Composable
private fun Meter(label: String, value: String, share: Float, bar: Color, text: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row {
            Text(label, style = sans(12.5f, 400, Wrt.TextSecondary), modifier = Modifier.weight(1f))
            Text(value, style = sans(12.5f, 600, text))
        }
        Box(Modifier.fillMaxWidth().height(6.dp).background(Wrt.ProgressTrack, RoundedCornerShape(3.dp))) {
            Box(Modifier.fillMaxWidth(share.coerceIn(0.01f, 1f)).height(6.dp).background(bar, RoundedCornerShape(3.dp)))
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String, last: Boolean = false) {
    Column {
        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = sans(12.5f, 400, Wrt.TextSecondary), modifier = Modifier.weight(1f))
            Text(value, style = mono(11.5f, 500, Wrt.TextPrimary))
        }
        if (!last) Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderRow))
    }
}

/** One bar a second, [slots] of them from the start, so the run's length is on the page. */
@Composable
private fun Bars(shares: List<Float>, slots: Int, color: Color, height: Dp) {
    Row(
        Modifier.fillMaxWidth().height(height),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        repeat(max(slots, shares.size)) { i ->
            val v = shares.getOrNull(i)
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight(v?.coerceIn(0.05f, 1f) ?: 0.05f)
                    .background(if (v == null) Wrt.SparkDim else color, RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)),
            )
        }
    }
}

@Composable
private fun cpuDetail(cores: Int, hottest: Int, irq: Int): String =
    if (cores <= 1) stringResource(R.string.link_cpu_one, irq) else stringResource(R.string.link_cpu_many, cores, hottest, irq)

@Composable
private fun linkSignalColor(dbm: Int?): Color = when {
    dbm == null -> Wrt.TextPrimary
    dbm <= LinkTest.WEAK_SIGNAL_DBM -> Wrt.Amber
    else -> Wrt.Green
}

private const val DASH = "–"

/** One decimal under a hundred, none above: 94.2, 433. */
private fun linkMbps(v: Double): String =
    String.format(Locale.getDefault(), if (v < 100) "%.1f" else "%.0f", v) // i18n-keep-all: number formats

/** The chart's ceiling: the next round number above the tallest bar. */
private fun linkNiceMax(v: Double): Double =
    listOf(10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0).firstOrNull { it >= v } ?: v
