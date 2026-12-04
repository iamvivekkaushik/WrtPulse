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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.data.DiagPhase
import com.vivekkaushik.wrtpulse.data.DiagnosticsStore
import com.vivekkaushik.wrtpulse.data.StopCheck
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DiagOffer
import com.vivekkaushik.wrtpulse.ops.DiagTarget
import com.vivekkaushik.wrtpulse.ops.DiagTool
import com.vivekkaushik.wrtpulse.ops.PingStats
import com.vivekkaushik.wrtpulse.ops.TargetCheck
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
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar("Diagnostics", onBack) {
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
                Text("Connect to a router to run diagnostics.", style = sans(12f, 500, Wrt.TextDim))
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
            PackageInstallDialog(
                title = "Install ${offer.pkg}?",
                blurb = offer.consent,
                plan = { store.planInstall(offer) },
                install = { store.install(offer) },
                onDismiss = { offering = null },
                thenLabel = "Use ${offer.tool.label}".takeIf { usable },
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
                    FilterChip(t.label, t == store.tool, size = 12.5f, padH = 14.dp, padV = 7.dp) {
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
                Text("Couldn't read the router's interfaces: $it", style = mono(9.5f, 500, Wrt.Red))
            }
            if (store.missingV6.isNotEmpty()) {
                MissingV6(store, onSetUp = { offering = it })
            }
            store.program.note?.let {
                Text(it, style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp))
            }
            Column {
                FieldLabel("TARGET")
                TargetField(store.target, enabled = !locked, onChange = { store.target = it }, onGo = run)
                val check = DiagTarget.check(store.target)
                if (store.target.isNotBlank() && check is TargetCheck.Bad && !locked) {
                    Text(check.reason, style = mono(10f, 500, Wrt.Red), modifier = Modifier.padding(top = 5.dp))
                }
                if (store.recents.isNotEmpty()) {
                    Row(
                        Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SectionLabel("RECENT", size = 9f, modifier = Modifier.padding(end = 2.dp))
                        store.recents.forEach { r ->
                            FilterChip(r, false, size = 10.5f, padH = 10.dp, padV = 4.dp, mono = true) {
                                if (!locked) store.target = r
                            }
                        }
                    }
                }
            }
            Column {
                FieldLabel("SOURCE INTERFACE")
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
        Text(
            missing.joinToString(" and ") { it.binary } +
                " ${if (missing.size == 1) "isn't" else "aren't"} on this router's busybox.",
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
            Text("${offer.tool.label} needs ${offer.pkg}", style = sans(12.5f, 600))
            Text(
                "it then runs ${offer.program.runsAs}",
                style = mono(10f, 500, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Box(
            Modifier
                .background(Wrt.Accent, RoundedCornerShape(7.dp))
                .clickable(enabled = enabled, onClick = onSetUp)
                .padding(horizontal = 11.dp, vertical = 6.dp),
        ) { Text("Set up", style = sans(11.5f, 600, Wrt.OnAccent)) }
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
            Text("hostname or IP address", style = mono(13.5f, 500, Wrt.TextFaint))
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
                chosen?.device ?: "default route",
                style = mono(13.5f, 500, if (chosen != null) Wrt.TextPrimary else Wrt.TextSecondary),
                maxLines = 1,
            )
            FlexSpacer()
            Text(
                when {
                    unused -> "not used by ${store.program.binary}"
                    chosen != null -> sourceDetail(chosen.names, chosen.address)
                    store.loading -> "reading…"
                    else -> "routing table"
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
                        Text("default route", style = mono(12.5f, 500, if (chosen == null) Wrt.AccentInk else Wrt.TextPrimary))
                        // Each tool's own letter: busybox traceroute takes -i, and -I there means ICMP.
                        Text(
                            store.program.interfaceFlag?.let { "no $it · the routing table picks" } ?: "the routing table picks",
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
                "Type a target to see the command.",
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
                word,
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
            Text("Stop", style = sans(12.5f, 650, Wrt.AccentInk))
        }
        DiagPhase.STOPPING -> Box(
            Modifier.border(1.dp, Wrt.BorderCard, shape).padding(horizontal = 12.dp, vertical = 6.dp),
        ) { Text("Stopping…", style = sans(12.5f, 600, Wrt.TextDim)) }
        else -> {
            val ready = store.preview != null
            Box(
                Modifier
                    .alpha(if (ready) 1f else 0.45f)
                    .background(Wrt.Accent, shape)
                    .clickable(enabled = ready, onClick = onRun)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text("Run", style = sans(12.5f, 650, Wrt.OnAccent))
            }
        }
    }
}

private fun phaseLook(phase: DiagPhase, stopCheck: StopCheck?): Pair<Color, String> = when (phase) {
    DiagPhase.IDLE -> Wrt.DotOff to "ready"
    DiagPhase.RUNNING -> Wrt.AccentInk to "running"
    DiagPhase.STOPPING -> Wrt.Amber to "stopping"
    DiagPhase.DONE -> Wrt.Green to "done"
    DiagPhase.STOPPED -> (if (stopCheck == StopCheck.GONE) Wrt.TextSecondary else Wrt.Amber) to "stopped"
    DiagPhase.FAILED -> Wrt.Red to "failed"
}

/** The status line for [phase], which is [DiagnosticsStore.shownPhase]: the last run's, or IDLE. */
private fun statusDetail(store: DiagnosticsStore, phase: DiagPhase, nowMs: Long): String {
    if (phase == DiagPhase.IDLE) return ""
    if (phase == DiagPhase.FAILED) return "· " + (store.error ?: "the run did not start")
    val end = store.endedAt ?: nowMs
    val seconds = ((end - store.startedAt).coerceAtLeast(0)) / 1000.0
    val parts = mutableListOf<String>()
    if (store.runTool?.isPing == true) {
        val sent = store.stats.summary?.transmitted ?: Commands.DIAG_PING_COUNT
        parts += "${store.stats.replies} of $sent answered"
    }
    // traceroute's hop lines, or tracepath's; none while a tracepath run still holds its first back.
    store.hops?.let { parts += "$it hop${if (it == 1) "" else "s"}" }
    // A no-break space: the unit never wraps away from its number.
    parts += String.format(Locale.US, "%.1f\u00A0s", seconds)
    return "· " + parts.joinToString(" · ")
}

/** What the Stop found on the router afterwards. */
private fun stopNote(store: DiagnosticsStore, phase: DiagPhase): Pair<String, Color>? {
    if (phase != DiagPhase.STOPPED) return null
    val pid = store.pid
    val why = if (store.timedOut) "Stopped by the app after ${(store.runTool?.watchdogMs ?: 0) / 1000} s. " else ""
    val bound = ownEnd(store.runTool)
    return when (store.stopCheck) {
        StopCheck.GONE -> "${why}Ended on the router: pid $pid is gone." to Wrt.TextDim
        StopCheck.STILL_RUNNING -> "${why}pid $pid is still running on the router; $bound." to Wrt.Amber
        else -> "${why}Couldn't confirm the router ended it; $bound." to Wrt.Amber
    }
}

/** How a run left going on the router ends without the app: each tool by its own bound. */
private fun ownEnd(tool: DiagTool?): String = when (tool) {
    DiagTool.PING, DiagTool.PING6 -> "it ends by itself at its count"
    DiagTool.TRACEROUTE, DiagTool.TRACEROUTE6 -> "it ends by itself at its hop limit"
    DiagTool.NSLOOKUP -> "it ends by itself when its query times out"
    null -> "it ends by itself at its own limit"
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
            SectionLabel("OUTPUT", size = 9.5f)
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
                if (copied) "Copied" else "Copy",
                style = sans(12f, 650, if (hasOutput) Wrt.AccentInk else Wrt.TextFaint),
                modifier = Modifier.clickable(enabled = hasOutput) {
                    clipboard.setText(AnnotatedString(store.transcript()))
                    copied = true
                },
            )
            Text(
                "Share",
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
                    "The router's output streams here as it prints.",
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
            val noun = "REPL${if (replies == 1) "Y" else "IES"}"
            val summary = stats.summary
            SectionLabel(
                when {
                    phase == DiagPhase.RUNNING || phase == DiagPhase.STOPPING -> "SO FAR · $replies $noun"
                    summary != null -> "${summary.transmitted} SENT · $replies $noun"
                    else -> "$replies $noun"
                },
                size = 9.5f,
            )
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                StatTile("MIN", stats.minMs?.let(::ms), "ms", Wrt.TextPrimary, Modifier.weight(1f))
                StatTile("AVG", stats.avgMs?.let(::ms), "ms", Wrt.TextPrimary, Modifier.weight(1f))
                StatTile("MAX", stats.maxMs?.let(::ms), "ms", Wrt.TextPrimary, Modifier.weight(1f))
                val loss = stats.lossPct
                StatTile(
                    "LOSS", loss?.toString(), "%",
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
    if (value >= 100) String.format(Locale.US, "%.0f", value) else String.format(Locale.US, "%.1f", value)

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
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, command)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(send, "Share the output"))
}
