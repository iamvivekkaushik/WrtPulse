package com.vivekkaushik.wrtpulse.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.DiagPhase
import com.vivekkaushik.wrtpulse.data.DiagnosticsStore
import com.vivekkaushik.wrtpulse.data.StopCheck
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DiagOffer
import com.vivekkaushik.wrtpulse.ops.DiagTarget
import com.vivekkaushik.wrtpulse.ops.DiagTool
import com.vivekkaushik.wrtpulse.ops.PingStats
import com.vivekkaushik.wrtpulse.ops.TargetCheck
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import java.util.Locale

/**
 * System › Diagnostics (design 11): ping, traceroute and a DNS lookup, run on the router and
 * streamed back as they print. The command is on screen before and while it runs; Stop ends
 * it on the router, and so does leaving the screen.
 */
@Composable
fun DiagnosticsScreen(
    store: DiagnosticsStore?,
    latencyMs: Int,
    onBack: (() -> Unit)?,
) {
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.diag_title), onBack) {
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
                Text(stringResource(R.string.diag_connect), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }
        // On every visit, not once a session: a package put in or taken out elsewhere (System ›
        // Packages, a terminal) changes what the chips run and what the page offers.
        LaunchedEffect(store) { store.load() }
        // Back, the bottom bar and a router switch all take this screen away; each of them ends
        // a run that is still going, on the router.
        DisposableEffect(store) { onDispose { store.stop() } }

        var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(store.running) {
            while (store.running) {
                nowMs = System.currentTimeMillis()
                delay(100)
            }
            nowMs = System.currentTimeMillis()
        }
        val keyboard = LocalSoftwareKeyboardController.current
        val run = {
            keyboard?.hide()
            store.start()
            Unit
        }
        val locked = store.running

        // An IPv6 tool the router lacks, offered through the install-consent dialog the Clients
        // screen uses, on the plan and install System › Packages runs.
        var offering by remember { mutableStateOf<DiagOffer?>(null) }
        offering?.let { offer ->
            // "Use Ping6" once the read after the install shows the chip, whatever the result
            // says: an install that leaves it hidden (IPv6 no longer routes out) ends on Done.
            val usable = store.canPick(offer.tool)
            PackageInstallDialogOutcome(
                title = stringResource(R.string.diag_install_title, offer.pkg),
                blurb = stringResource(offer.consent),
                plan = { store.planInstall(offer) },
                install = { store.install(offer) },
                onDismiss = { offering = null },
                thenLabel = stringResource(R.string.diag_use_tool, stringResource(offer.tool.label)).takeIf { usable },
                then = { store.pick(offer.tool) }.takeIf { usable },
                command = Commands.installPackage(offer.pkg),
            )
        }

        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            store.tools.forEach { t ->
                Box(Modifier.alpha(if (locked && t != store.tool) 0.5f else 1f)) {
                    FilterChip(stringResource(t.label), t == store.tool, size = 12.5f, padH = 14.dp, padV = 7.dp) {
                        store.pick(t)
                    }
                }
            }
        }

        Column(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            store.loadError?.let {
                Text(stringResource(R.string.diag_load_error, it.resolve()), style = mono(9.5f, 500, Wrt.Red))
            }
            if (store.missingV6.isNotEmpty()) {
                MissingV6(store, onSetUp = { offering = it })
            }
            store.program.note?.let {
                Text(stringResource(it), style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp))
            }
            Column {
                FieldLabel(stringResource(R.string.diag_label_target))
                TargetField(store.target, enabled = !locked, onChange = { store.target = it }, onGo = run)
                val check = DiagTarget.check(store.target)
                if (store.target.isNotBlank() && check is TargetCheck.Bad && !locked) {
                    Text(check.reason.resolve(), style = mono(10f, 500, Wrt.Red), modifier = Modifier.padding(top = 5.dp))
                }
                if (store.recents.isNotEmpty()) {
                    Row(
                        Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SectionLabel(stringResource(R.string.diag_label_recent), size = 9f, modifier = Modifier.padding(end = 2.dp))
                        store.recents.forEach { r ->
                            FilterChip(r, false, size = 10.5f, padH = 10.dp, padV = 4.dp, mono = true) {
                                if (!locked) store.target = r
                            }
                        }
                    }
                }
            }
            Column {
                FieldLabel(stringResource(R.string.diag_label_source))
                SourceSelect(store, enabled = !locked && store.program.interfaceFlag != null)
            }
            CommandCard(store, nowMs, onRun = run)
        }

        OutputPanel(store, Modifier.weight(1f))

        val shown = store.runTool
        if (shown != null && shown.isPing && store.phase != DiagPhase.IDLE) {
            PingStatsPanel(store.stats, store.phase)
        }
    }
}

/**
 * IPv6 routes out, but this router's busybox lacks ping6 or traceroute6. Each one missing is
 * named, and the iputils package that stands in for it is offered: not while a run goes, as an
 * install, and the read after it, would change the chips under it.
 */
@Composable
private fun MissingV6(store: DiagnosticsStore, onSetUp: (DiagOffer) -> Unit) {
    val missing = store.missingV6
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val names = missing.map { UiText.verbatim(it.binary) }.reduce { a, b -> UiText.res(R.string.common_list_and, a, b) }
        Text(
            pluralStringResource(R.plurals.diag_missing_v6, missing.size, names.resolve()),
            style = mono(9.5f, 500, Wrt.TextDim),
        )
        store.offers.forEach { offer -> OfferRow(offer, enabled = !store.running, onSetUp = { onSetUp(offer) }) }
    }
}

/** One package offer, drawn as the Clients screen draws its nlbwmon one; dimmed when [enabled] is false. */
@Composable
private fun OfferRow(offer: DiagOffer, enabled: Boolean, onSetUp: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .background(Wrt.Accent.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .padding(horizontal = 13.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.diag_offer_needs, stringResource(offer.tool.label), offer.pkg), style = sans(12.5f, 600))
            Text(
                stringResource(R.string.diag_offer_then_runs, offer.program.runsAs),
                style = mono(10f, 500, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Box(
            Modifier
                .background(Wrt.Accent, RoundedCornerShape(7.dp))
                .clickable(enabled = enabled, onClick = onSetUp)
                .padding(horizontal = 11.dp, vertical = 6.dp),
        ) { Text(stringResource(R.string.common_set_up), style = sans(11.5f, 600, Wrt.OnAccent)) }
    }
}

@Composable
private fun TargetField(value: String, enabled: Boolean, onChange: (String) -> Unit, onGo: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .height(46.dp)
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(stringResource(R.string.diag_target_hint), style = mono(13.5f, 500, Wrt.TextFaint))
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            enabled = enabled,
            textStyle = mono(13.5f, 500, if (enabled) Wrt.TextPrimary else Wrt.TextSecondary),
            singleLine = true,
            cursorBrush = SolidColor(Wrt.AccentInk),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { onGo() }),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** The interface picker. "Default route" adds no option and lets the routing table choose. */
@Composable
private fun SourceSelect(store: DiagnosticsStore, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    val chosen = store.sources.firstOrNull { it.device == store.device }
    // nslookup has no such option, and nor has tracepath: the picker says so rather than drop it quietly.
    val unused = store.program.interfaceFlag == null
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .height(46.dp)
                .alpha(if (unused) 0.55f else 1f)
                .border(1.dp, Wrt.BorderInput, RoundedCornerShape(11.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                .clickable(enabled = enabled) { open = true }
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                chosen?.device ?: stringResource(R.string.diag_default_route),
                style = mono(13.5f, 500, if (chosen != null) Wrt.TextPrimary else Wrt.TextSecondary),
                maxLines = 1,
            )
            FlexSpacer()
            Text(
                when {
                    unused -> stringResource(R.string.diag_source_unused, store.program.binary)
                    chosen != null -> sourceDetail(chosen.names, chosen.address)
                    store.loading -> stringResource(R.string.common_reading)
                    else -> stringResource(R.string.diag_routing_table)
                },
                style = mono(10f, 500, Wrt.TextDim),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(WrtIcons.ChevronDown, null, Modifier.size(12.dp), tint = Wrt.TextDim)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = {
                    Column {
                        Text(stringResource(R.string.diag_default_route), style = mono(12.5f, 500, if (chosen == null) Wrt.AccentInk else Wrt.TextPrimary))
                        // Each tool's own letter: busybox traceroute takes -i, and -I there means ICMP.
                        Text(
                            store.program.interfaceFlag?.let { stringResource(R.string.diag_no_flag, it) }
                                ?: stringResource(R.string.diag_routing_table_picks),
                            style = mono(10f, 500, Wrt.TextDim),
                        )
                    }
                },
                onClick = { open = false; store.device = null },
            )
            store.sources.forEach { s ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(s.device, style = mono(12.5f, 500, if (s == chosen) Wrt.AccentInk else Wrt.TextPrimary))
                            Text(sourceDetail(s.names, s.address), style = mono(10f, 500, Wrt.TextDim))
                        }
                    },
                    onClick = { open = false; store.device = s.device },
                )
            }
        }
    }
}

private fun sourceDetail(names: List<String>, address: String): String =
    (listOf(names.joinToString(", ")) + listOfNotNull(address.ifEmpty { null })).joinToString(" · ")

/** The exact command, the run's state, and Run / Stop. */
@Composable
private fun CommandCard(store: DiagnosticsStore, nowMs: Long, onRun: () -> Unit) {
    var full by remember { mutableStateOf(false) }
    val shown = store.shownCommand
    val phase = store.shownPhase
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (shown == null) {
            Text(
                stringResource(R.string.diag_type_target),
                style = mono(9.5f, 500, Wrt.TextDim),
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        } else if (!full) {
            // What the tool is asked to do; the full line adds the PID it prints so Stop can find it.
            CodeLine(shown, onView = { full = true })
        } else {
            Column(
                Modifier.clickable { full = false },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CodeLine(Commands.diagRun(shown))
                // The stop command ended the last run, so it goes only with that run's command.
                if (phase != DiagPhase.IDLE) store.stopCommand?.let { CodeLine(it) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val (dot, word) = phaseLook(phase, store.stopCheck)
            StatusDot(dot, size = 6.dp, pulse = phase == DiagPhase.RUNNING)
            Text(
                stringResource(word),
                style = mono(10f, 600, if (phase == DiagPhase.IDLE) Wrt.TextDim else dot),
                modifier = Modifier.padding(start = 2.dp),
            )
            Text(
                statusDetail(store, phase, nowMs),
                style = mono(10f, 500, Wrt.TextDim),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            RunButton(store, onRun)
        }
        stopNote(store, phase)?.let { (text, color) ->
            Text(text, style = mono(9.5f, 500, color, lineHeight = 14.sp))
        }
    }
}

@Composable
private fun RunButton(store: DiagnosticsStore, onRun: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    when (store.phase) {
        DiagPhase.RUNNING -> Row(
            Modifier
                .border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), shape)
                .clickable { store.stop() }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).background(Wrt.AccentInk, RoundedCornerShape(1.dp)))
            Text(stringResource(R.string.diag_stop), style = sans(12.5f, 650, Wrt.AccentInk))
        }
        DiagPhase.STOPPING -> Box(
            Modifier.border(1.dp, Wrt.BorderCard, shape).padding(horizontal = 12.dp, vertical = 6.dp),
        ) { Text(stringResource(R.string.diag_stopping), style = sans(12.5f, 600, Wrt.TextDim)) }
        else -> {
            val ready = store.preview != null
            Box(
                Modifier
                    .alpha(if (ready) 1f else 0.45f)
                    .background(Wrt.Accent, shape)
                    .clickable(enabled = ready, onClick = onRun)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(stringResource(R.string.common_run), style = sans(12.5f, 650, Wrt.OnAccent))
            }
        }
    }
}

private fun phaseLook(phase: DiagPhase, stopCheck: StopCheck?): Pair<Color, Int> = when (phase) {
    DiagPhase.IDLE -> Wrt.DotOff to R.string.diag_phase_ready
    DiagPhase.RUNNING -> Wrt.AccentInk to R.string.diag_phase_running
    DiagPhase.STOPPING -> Wrt.Amber to R.string.diag_phase_stopping
    DiagPhase.DONE -> Wrt.Green to R.string.diag_phase_done
    DiagPhase.STOPPED -> (if (stopCheck == StopCheck.GONE) Wrt.TextSecondary else Wrt.Amber) to R.string.diag_phase_stopped
    DiagPhase.FAILED -> Wrt.Red to R.string.diag_phase_failed
}

/** The status line for [phase], which is [DiagnosticsStore.shownPhase]: the last run's, or IDLE. */
@Composable
private fun statusDetail(store: DiagnosticsStore, phase: DiagPhase, nowMs: Long): String {
    if (phase == DiagPhase.IDLE) return ""
    if (phase == DiagPhase.FAILED) return "· " + (store.error?.resolve() ?: stringResource(R.string.diag_did_not_start))
    val end = store.endedAt ?: nowMs
    val seconds = ((end - store.startedAt).coerceAtLeast(0)) / 1000.0
    val parts = mutableListOf<String>()
    if (store.runTool?.isPing == true) {
        val sent = store.stats.summary?.transmitted ?: Commands.DIAG_PING_COUNT
        val replies = store.stats.replies
        parts += pluralStringResource(R.plurals.diag_answered, sent, replies, sent)
    }
    // traceroute's hop lines, or tracepath's; none while a tracepath run still holds its first back.
    store.hops?.let { parts += pluralStringResource(R.plurals.diag_hops, it, it) }
    parts += stringResource(R.string.diag_seconds, String.format(Locale.US, "%.1f", seconds)) // i18n-keep: a number format
    return "· " + parts.joinToString(" · ")
}

/** What the Stop found on the router afterwards. */
@Composable
private fun stopNote(store: DiagnosticsStore, phase: DiagPhase): Pair<String, Color>? {
    if (phase != DiagPhase.STOPPED) return null
    val pid = store.pid ?: 0
    val bound = stringResource(ownEnd(store.runTool))
    val (found, color) = when (store.stopCheck) {
        StopCheck.GONE -> stringResource(R.string.diag_stop_gone, pid) to Wrt.TextDim
        StopCheck.STILL_RUNNING -> stringResource(R.string.diag_stop_running, pid, bound) to Wrt.Amber
        else -> stringResource(R.string.diag_stop_unconfirmed, bound) to Wrt.Amber
    }
    if (!store.timedOut) return found to color
    val seconds = ((store.runTool?.watchdogMs ?: 0) / 1000).toInt()
    val why = pluralStringResource(R.plurals.diag_stop_timed_out, seconds, seconds)
    return stringResource(R.string.common_sentences_2, why, found) to color
}

/** How a run left going on the router ends without the app: each tool by its own bound. */
private fun ownEnd(tool: DiagTool?): Int = when (tool) {
    DiagTool.PING, DiagTool.PING6 -> R.string.diag_ends_count
    DiagTool.TRACEROUTE, DiagTool.TRACEROUTE6 -> R.string.diag_ends_hops
    DiagTool.NSLOOKUP -> R.string.diag_ends_query
    null -> R.string.diag_ends_limit
}

@Composable
private fun OutputPanel(store: DiagnosticsStore, modifier: Modifier) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    val hasOutput = store.output.isNotEmpty()
    Column(
        modifier
            .fillMaxWidth()
            .background(Wrt.BgDeep),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderRow))
        Row(
            Modifier.fillMaxWidth().padding(start = 13.dp, end = 13.dp, top = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SectionLabel(stringResource(R.string.diag_label_output), size = 9.5f)
            // Once the card shows the next command, this names the one the output came from.
            // The middle gives way first: the tool and the target are what tell runs apart.
            val from = store.outputFrom
            if (from != null) {
                Text(
                    "$ $from",
                    style = mono(9.5f, 500, Wrt.TextDim),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                FlexSpacer()
            }
            Text(
                stringResource(if (copied) R.string.common_copied_short else R.string.common_copy),
                style = sans(12f, 650, if (hasOutput) Wrt.AccentInk else Wrt.TextFaint),
                modifier = Modifier.clickable(enabled = hasOutput) {
                    clipboard.setText(AnnotatedString(store.transcript()))
                    copied = true
                },
            )
            Text(
                stringResource(R.string.common_share),
                style = sans(12f, 650, if (hasOutput) Wrt.AccentInk else Wrt.TextFaint),
                modifier = Modifier.clickable(enabled = hasOutput) {
                    shareOutput(context, store.command.orEmpty(), store.transcript())
                },
            )
        }
        val vertical = rememberScrollState()
        var following by remember { mutableStateOf(true) }
        // Follows the tail as lines land, until the user scrolls up to read; back at the bottom, it follows again.
        LaunchedEffect(vertical) { followTail(vertical, snapshotFlow { vertical.maxValue }) { following } }
        // Only a finger stops the follow: the scrolls this screen makes itself are not drags.
        val dragged by vertical.interactionSource.collectIsDraggedAsState()
        LaunchedEffect(vertical) {
            snapshotFlow { dragged to (vertical.value >= vertical.maxValue - 4) }
                .collect { (drag, atEnd) ->
                    if (atEnd) following = true else if (drag) following = false
                }
        }
        Column(
            Modifier
                .padding(top = 7.dp)
                .fillMaxSize()
                .verticalScroll(vertical)
                .horizontalScroll(rememberScrollState())
                .padding(start = 13.dp, end = 13.dp, bottom = 12.dp),
        ) {
            if (!hasOutput && store.phase == DiagPhase.IDLE) {
                Text(
                    stringResource(R.string.diag_output_empty),
                    style = mono(9.5f, 500, Wrt.TextFaint, lineHeight = 15.sp),
                )
            } else {
                Text(
                    buildAnnotatedString {
                        store.output.forEachIndexed { i, line ->
                            if (i > 0) append('\n')
                            if (store.runTool?.isPing == true && line.startsWith("---")) {
                                withStyle(SpanStyle(color = Wrt.TextTertiary)) { append(line) }
                            } else {
                                append(line)
                            }
                        }
                    },
                    style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 15.sp),
                    softWrap = false,
                )
                if (store.running) {
                    Box(
                        Modifier
                            .padding(top = 2.dp)
                            .size(width = 6.dp, height = 11.dp)
                            .background(Wrt.AccentInk.copy(alpha = 0.8f)),
                    )
                }
            }
        }
    }
}

/**
 * Scrolls [state] to each new bottom [bottoms] reports, while [following] says to.
 *
 * A finger on the panel holds its scroll at a higher priority than this one, which then loses
 * with a CancellationException. That is not this loop ending, so it goes on to the next line;
 * only its own cancellation ends it.
 */
internal suspend fun followTail(state: ScrollState, bottoms: Flow<Int>, following: () -> Boolean) {
    bottoms.collect { bottom ->
        if (!following()) return@collect
        try {
            state.scrollTo(bottom)
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }
}

/** "SO FAR · 3 REPLIES" and the four numbers, filled in as replies land. */
@Composable
private fun PingStatsPanel(stats: PingStats, phase: DiagPhase) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Wrt.BgScreen),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderRow))
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 9.dp, bottom = 11.dp)) {
            val replies = stats.replies
            val summary = stats.summary
            SectionLabel(
                when {
                    phase == DiagPhase.RUNNING || phase == DiagPhase.STOPPING -> pluralStringResource(R.plurals.diag_stats_so_far, replies, replies)
                    summary != null -> pluralStringResource(R.plurals.diag_stats_sent, replies, summary.transmitted, replies)
                    else -> pluralStringResource(R.plurals.diag_stats_replies, replies, replies)
                },
                size = 9.5f,
            )
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                val unit = stringResource(R.string.diag_unit_ms)
                StatTile(stringResource(R.string.diag_stat_min), stats.minMs?.let(::ms), unit, Wrt.TextPrimary, Modifier.weight(1f))
                StatTile(stringResource(R.string.diag_stat_avg), stats.avgMs?.let(::ms), unit, Wrt.TextPrimary, Modifier.weight(1f))
                StatTile(stringResource(R.string.diag_stat_max), stats.maxMs?.let(::ms), unit, Wrt.TextPrimary, Modifier.weight(1f))
                val loss = stats.lossPct
                StatTile(
                    stringResource(R.string.diag_stat_loss), loss?.toString(), "%",
                    when {
                        loss == null -> Wrt.TextPrimary
                        loss == 0 -> Wrt.Green
                        loss >= 100 -> Wrt.Red
                        else -> Wrt.Amber
                    },
                    Modifier.weight(1f),
                )
            }
        }
    }
}

/** A tenth of a millisecond where it matters; past 100 ms the tile has no room for it, nor use. */
private fun ms(value: Double): String =
    if (value >= 100) String.format(Locale.US, "%.0f", value) else String.format(Locale.US, "%.1f", value) // i18n-keep-all: number formats

@Composable
private fun StatTile(label: String, value: String?, unit: String, color: Color, modifier: Modifier) {
    Column(
        modifier
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(10.dp))
            .background(Wrt.BgCard, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        SectionLabel(label, size = 9f)
        Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.Bottom) {
            Text(
                value ?: "—",
                style = mono(15f, 600, if (value == null) Wrt.TextDim else color),
                maxLines = 1,
                softWrap = false,
            )
            if (value != null) {
                Spacer(Modifier.width(3.dp))
                Text(
                    unit,
                    style = mono(10f, 500, Wrt.TextDim),
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(bottom = 1.dp),
                )
            }
        }
    }
}

/** The run as plain text through the Android share sheet. */
private fun shareOutput(context: Context, command: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain" // i18n-keep: a MIME type
        putExtra(Intent.EXTRA_SUBJECT, command)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(send, context.getString(R.string.diag_share_title)))
}
