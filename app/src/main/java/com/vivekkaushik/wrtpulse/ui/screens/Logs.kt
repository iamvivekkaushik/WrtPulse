package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalClipboardManager
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.data.KernelLog
import com.vivekkaushik.wrtpulse.data.KernelLog.Companion.toLogLine
import com.vivekkaushik.wrtpulse.data.LiveLogs
import com.vivekkaushik.wrtpulse.data.LiveTicker
import com.vivekkaushik.wrtpulse.ui.ConnectionTopBar
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Dmesg
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import com.vivekkaushik.wrtpulse.ops.LogSearch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged

/** Where the Logs screen reads from: the system log (`logread`) or the kernel ring buffer (`dmesg`). */
enum class LogSource { System, Kernel }

@Composable
fun LogsScreen(
    ticker: LiveTicker,
    live: LiveLogs?,
    liveLatencyMs: Int? = null,
    routerName: String,
    onRouterTap: () -> Unit,
    kernel: KernelLog? = null,
    source: LogSource = LogSource.System,
    onSource: (LogSource) -> Unit = {},
) {
    var sourceFilter by remember { mutableIntStateOf(if (live != null) -1 else 2) }
    var selected by remember { mutableStateOf<com.vivekkaushik.wrtpulse.data.LogLine?>(null) }
    val dmesg = source == LogSource.Kernel
    // The kernel buffer is read only while it is on screen and the app is in front: once on
    // arrival, then every few seconds, adding what is new. It is never cleared.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(kernel, dmesg) {
        if (dmesg && kernel != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { kernel.run() }
    }
    val demoKernel = remember { Demo.dmesg.map { Dmesg.parse(it).toLogLine() } }
    val sources = listOf("kernel", "hostapd", "dnsmasq", "firewall")
    // Per-process filters mean nothing for kernel lines, which carry no process name.
    val filtering = live != null && !dmesg && sourceFilter >= 0
    val allLogs = when {
        dmesg -> kernel?.logs?.toList() ?: demoKernel
        live != null -> live.logs.toList()
        else -> ticker.logs
    }
    val byChip = if (filtering) allLogs.filter { it.src.startsWith(sources[sourceFilter]) } else allLogs
    // The search row: plain text, or a regex with `.*` on. It filters what is on the phone,
    // matching the line as shown and as Copy takes it; nothing is sent to the router.
    var query by rememberSaveable { mutableStateOf("") }
    var regex by rememberSaveable { mutableStateOf(false) }
    val search = remember(query, regex) { LogSearch(query, regex) }
    val logs = search.filter(byChip) { it.searchText }
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        ConnectionTopBar(
            routerName = routerName,
            latencyMs = liveLatencyMs ?: ticker.latencyMs,
            onRouterTap = onRouterTap,
            trailing = { Icon(WrtIcons.ShareUp, "export", Modifier.size(17.dp), tint = Wrt.TextTertiary) },
        )
        SourceSwitch(source) {
            if (it != source) {
                selected = null
                onSource(it)
            }
        }
        Text(
            if (dmesg) "back to boot · re-read every ${KernelLog.INTERVAL_MS / 1000} s · never cleared"
            else "${Commands.LOG_BACKLOG} recent lines, then live",
            style = mono(9.5f, 500, Wrt.TextFaint),
            maxLines = 1,
            modifier = Modifier.padding(start = 16.dp, end = 14.dp, top = 2.dp),
        )
        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            sources.forEachIndexed { i, s ->
                val selected = i == sourceFilter && !dmesg
                Box(
                    Modifier
                        .alpha(if (dmesg) 0.45f else 1f)
                        .let {
                            if (selected) it.background(Wrt.Accent, RoundedCornerShape(13.dp))
                            else it.border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
                        }
                        .clickable(enabled = !dmesg) { sourceFilter = if (live != null && sourceFilter == i) -1 else i }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(s, style = mono(10.5f, if (selected) 600 else 500, if (selected) Wrt.OnAccent else Wrt.TextSecondary))
                }
            }
            Spacer(Modifier.width(30.dp))
            Box(
                Modifier
                    .border(1.dp, Wrt.Amber.copy(alpha = 0.4f), RoundedCornerShape(13.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) { Text("info+", style = mono(10.5f, 500, Wrt.Amber)) }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 10.dp)
                .height(36.dp)
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(9.dp))
                .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
                .padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // `.*` switches between plain text (dim) and regex (lit).
            Text(
                ".*",
                style = mono(10f, 600, if (regex) Wrt.AccentInk else Wrt.TextFaint),
                modifier = Modifier
                    .clickable { regex = !regex }
                    .semantics { contentDescription = if (regex) "regex search on" else "regex search off" }
                    .padding(vertical = 8.dp),
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                val error = if (dmesg) kernel?.error else null
                if (query.isEmpty()) {
                    Text(
                        when {
                            error != null -> "couldn't read: $error"
                            dmesg -> "search kernel ring buffer"
                            filtering -> "search ${sources[sourceFilter]}"
                            else -> "search all sources"
                        },
                        style = mono(11f, 500, if (error != null) Wrt.AmberText else Wrt.TextFaint),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it.replace("\n", " ").take(LogSearch.MAX_QUERY) },
                    textStyle = mono(11f, 500, Wrt.TextPrimary),
                    singleLine = true,
                    cursorBrush = SolidColor(Wrt.AccentInk),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Text(
                    "✕",
                    style = mono(10f, 600, Wrt.TextDim),
                    modifier = Modifier
                        .clickable { query = ""; focus.clearFocus() }
                        .semantics { contentDescription = "clear search" }
                        .padding(horizontal = 2.dp, vertical = 8.dp),
                )
            }
            val kernelPending = dmesg && kernel != null && !kernel.loaded
            Text(
                when {
                    // Nothing read yet: say whether it is still coming or failing, since the
                    // reason in the placeholder is hidden once a query is typed.
                    kernelPending -> if (kernel?.error != null) "read failed" else "reading…"
                    search.invalidPattern -> "not a regex · ${logs.size} match"
                    search.active -> "${logs.size} match"
                    else -> "${logs.size} lines"
                },
                style = mono(9.5f, 500, if (search.invalidPattern || (kernelPending && kernel?.error != null)) Wrt.AmberText else Wrt.TextDim),
                maxLines = 1,
            )
        }
        // stream
        Box(Modifier.weight(1f).fillMaxWidth().background(Wrt.BgDeep)) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderRow))
            // Each source keeps its own scroll position and follow state.
            val listState = remember(source) { androidx.compose.foundation.lazy.LazyListState() }
            var following by remember(source) { mutableStateOf(true) }
            // any upward scroll by the user pauses tail-follow (motion spec)
            fun clearNew() {
                when {
                    dmesg -> kernel?.clearNewLines()
                    live != null -> live.clearNewLines()
                    else -> ticker.clearNewLines()
                }
            }
            LaunchedEffect(listState) {
                snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }
                    .distinctUntilChanged()
                    .collect { (scrolling, canForward) ->
                        if (scrolling && canForward) following = false
                        if (!canForward) { following = true; clearNew() }
                    }
            }
            LaunchedEffect(logs.size) {
                if (following && logs.isNotEmpty()) {
                    listState.scrollToItem(logs.size - 1)
                    clearNew()
                }
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(vertical = 8.dp)) {
                if (dmesg) {
                    items(logs) { ln -> KernelRow(ln, onTap = { selected = ln }) }
                    return@LazyColumn
                }
                items(logs) { ln ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = live != null) { selected = ln }
                            .padding(horizontal = 13.dp, vertical = 3.5.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(ln.time, style = mono(9.5f, 500, Wrt.TextFaint, lineHeight = 15.sp))
                        Text(
                            ln.src,
                            style = mono(9.5f, 500, ln.color, lineHeight = 15.sp),
                            maxLines = 1,
                            modifier = Modifier.width(74.dp),
                        )
                        Text(
                            buildAnnotatedString {
                                append(ln.msg)
                                if (ln.tok.isNotEmpty()) {
                                    append(" ")
                                    withStyle(SpanStyle(color = Wrt.TextLogToken)) { append(ln.tok) }
                                }
                            },
                            style = mono(10.5f, 500, Wrt.TextSecondary, lineHeight = 15.sp),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            // resume pill
            androidx.compose.animation.AnimatedVisibility(
                visible = !following,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(150)),
            ) {
                Box(
                    Modifier
                        .shadow(9.dp, RoundedCornerShape(16.dp))
                        .border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                        .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                        .clickable { following = true }
                        .padding(horizontal = 13.dp, vertical = 6.dp)
                ) {
                    val fresh = if (dmesg) kernel?.newLines ?: 0 else live?.newLines ?: ticker.newLines
                    Text("↓ $fresh new lines", style = mono(10.5f, 600, Wrt.AccentInk))
                }
            }
        }
        // detail / explain card
        if ((live != null || dmesg) && selected == null) return@Column
        val clipboard = LocalClipboardManager.current
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(12.dp))
                .background(Wrt.BgCard, RoundedCornerShape(12.dp))
                .padding(horizontal = 13.dp, vertical = 11.dp)
        ) {
            if (live != null || dmesg) {
                val ln = selected!!
                Text(ln.raw, style = mono(9.5f, 500, Wrt.TextDim), maxLines = 3)
                Text(
                    if (dmesg) "${ln.src.ifEmpty { "kernel" }} · ${ln.time.removeSurrounding("[", "]").trim().ifEmpty { "no timestamp" }}" +
                        (if (ln.time.isNotEmpty()) " s after boot" else "") + " · from ${Commands.DMESG}"
                    else "${ln.src} · ${ln.time}",
                    style = sans(12.5f, 400, Wrt.TextPrimary, lineHeight = 19.sp),
                    modifier = Modifier.padding(top = 6.dp),
                )
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        "Copy line",
                        style = sans(11.5f, 600, Wrt.AccentInk),
                        modifier = Modifier.clickable {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(ln.raw))
                        },
                    )
                    Text(
                        "Dismiss",
                        style = sans(11.5f, 600, Wrt.TextDim),
                        modifier = Modifier.clickable { selected = null },
                    )
                }
                return@Column
            }
            Text(
                "dnsmasq-dhcp[3121]: DHCPACK(br-lan) 192.168.1.34 aa:5c:1e:88:04:2b",
                style = mono(9.5f, 500, Wrt.TextDim),
                maxLines = 1,
            )
            Text(
                buildAnnotatedString {
                    append("DHCPACK — the router granted ")
                    withStyle(SpanStyle(color = Wrt.AccentInk, fontFamily = com.vivekkaushik.wrtpulse.ui.theme.MonoFamily, fontSize = 11.5.sp)) {
                        append("192.168.1.34")
                    }
                    append(" to \"pixel-8\" for 12 hours.")
                },
                style = sans(12.5f, 400, Wrt.TextPrimary, lineHeight = 19.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Copy line", style = sans(11.5f, 600, Wrt.AccentInk))
                Text("Share", style = sans(11.5f, 600, Wrt.AccentInk))
                Text("What's DHCP?", style = sans(11.5f, 600, Wrt.TextDim))
            }
        }
    }
}

/** System log or Kernel buffer, each with the command it reads (design 27). */
@Composable
private fun SourceSwitch(source: LogSource, onSelect: (LogSource) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 10.dp)
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(11.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        listOf(
            Triple(LogSource.System, "System log", "logread"),
            Triple(LogSource.Kernel, "Kernel buffer", Commands.DMESG),
        ).forEach { (s, label, cmd) ->
            val on = s == source
            Row(
                Modifier
                    .weight(1f)
                    .let { if (on) it.background(Wrt.BgCard, RoundedCornerShape(8.dp)) else it }
                    .clickable { onSelect(s) }
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = sans(12.5f, if (on) 600 else 500, if (on) Wrt.TextPrimary else Wrt.TextTertiary), maxLines = 1)
                Spacer(Modifier.width(7.dp))
                Text(cmd, style = mono(10f, 500, if (on) Wrt.AccentInk else Wrt.TextDim), maxLines = 1)
            }
        }
    }
}

/**
 * One `dmesg` line: the timestamp as the kernel printed it, then the message with its driver or
 * subsystem prefix brought forward. No source column: kernel lines carry no process name.
 */
@Composable
private fun KernelRow(ln: com.vivekkaushik.wrtpulse.data.LogLine, onTap: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onTap)
            .padding(horizontal = 13.dp, vertical = 3.5.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // A common minimum width, so messages start in one column once uptime outgrows the
        // kernel's 5-digit padding (past ~28 h the stamp gets wider). The text is as printed.
        if (ln.time.isNotEmpty()) {
            Text(ln.time, style = mono(9.5f, 500, Wrt.TextFaint, lineHeight = 15.sp), modifier = Modifier.widthIn(min = 84.dp))
        }
        Text(
            buildAnnotatedString {
                if (ln.src.isNotEmpty()) {
                    withStyle(SpanStyle(color = Wrt.TextPrimary)) { append(ln.src); append(":") }
                    append(" ")
                }
                append(ln.msg)
            },
            style = mono(10.5f, 500, Wrt.TextSecondary, lineHeight = 15.sp),
            modifier = Modifier.weight(1f),
        )
    }
}

