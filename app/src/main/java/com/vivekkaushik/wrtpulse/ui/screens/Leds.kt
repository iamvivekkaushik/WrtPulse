package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.LedStore
import com.vivekkaushik.wrtpulse.ops.LedMode
import com.vivekkaushik.wrtpulse.ops.LedOps
import com.vivekkaushik.wrtpulse.ops.LedPattern
import com.vivekkaushik.wrtpulse.ops.LedwatchConfig
import com.vivekkaushik.wrtpulse.ops.RouterLed
import com.vivekkaushik.wrtpulse.ops.WatchState
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.HorizontalHairline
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
import androidx.compose.material3.Icon
import kotlinx.coroutines.launch

/**
 * System · LEDs. The top card is the connectivity watch — colours per state, chosen from
 * what the router's LEDs can actually make together; below it every LED the kernel lists,
 * each with the modes its own triggers allow.
 */
@Composable
fun LedsScreen(store: LedStore?, latencyMs: Int, onBack: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(store) { if (store != null && !store.loaded) store.load() }

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.system_row_leds), onBack) {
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
                Text(stringResource(R.string.leds_connect), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }

        PullToRefresh(Modifier.fillMaxSize(), onRefresh = { if (!store.applying && !store.loading) store.load() }) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                store.error?.let { Text(it.resolve(), style = sans(11f, 500, Wrt.Red)) }
                store.notice?.let {
                    Text(it.resolve(), style = mono(10.5f, 500, Wrt.AccentInk), modifier = Modifier.clickable { /* dismiss on reload */ })
                }
                when {
                    store.loading && !store.loaded -> Text(stringResource(R.string.leds_reading), style = sans(11.5f, 500, Wrt.TextDim))
                    store.loaded && store.leds.isEmpty() -> Unit
                    store.loaded -> {
                        WatchCard(store)
                        SectionLabel(stringResource(R.string.leds_count, store.leds.size), tracking = 0.14)
                        LedCard(store, onEdit = { editing = it })
                        GhostButton(stringResource(R.string.leds_reset_all)) {
                            if (!store.applying) scope.launch { store.resetAll() }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }

    val sysfs = editing
    val led = sysfs?.let { s -> store?.leds?.firstOrNull { it.sysfs == s } }
    if (store != null && led != null) {
        LedModeDialog(store, led, onDismiss = { editing = null })
    }
}

// ── the connectivity watch ────────────────────────────────────────────────────

@Composable
private fun WatchCard(store: LedStore) {
    val scope = rememberCoroutineScope()
    val palette = store.palette
    val watch = store.watch
    val installed = watch?.installed == true
    // Picks follow the router until the user touches them; a reload after Save shows the
    // router's copy. Once the lens is edited the installed colours may no longer be anything
    // this palette can make ("Custom"), and then the palette's own defaults take over — a
    // watch is only ever installed with colours the chosen LEDs can show.
    val base = store.watchConfig
        ?.takeIf { cfg -> cfg.states.values.all { p -> palette.any { it.id == p.id } } }
        ?: LedOps.defaultWatchConfig(palette)
    var picks by remember(watch, palette) {
        mutableStateOf(base?.states?.mapValues { it.value.id }.orEmpty())
    }
    var interval by remember(watch) { mutableStateOf(base?.intervalS ?: 5) }
    var lensOpen by remember { mutableStateOf(false) }
    val coloured = store.leds.filter { it.multicolor || it.colour != null }

    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(WrtIcons.Leds, null, Modifier.size(18.dp), tint = Wrt.TextTertiary)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.leds_watch_title), style = sans(13f, 600))
                Text(
                    when {
                        !installed -> stringResource(R.string.leds_watch_not_installed)
                        watch?.running == true -> stringResource(
                            if (watch.enabled) R.string.leds_watch_running else R.string.leds_watch_running_no_boot,
                            stateLabel(watch.current),
                        )
                        watch?.enabled == true -> stringResource(R.string.leds_watch_stopped_boot)
                        else -> stringResource(R.string.leds_watch_installed_stopped)
                    },
                    style = sans(10.5f, 400, if (installed && watch?.running != true) Wrt.Amber else Wrt.TextDim),
                )
            }
            if (installed) {
                WToggle(watch?.running == true) {
                    if (!store.applying) scope.launch { store.setWatchEnabled(watch?.running != true) }
                }
            }
        }

        if (watch?.legacy == true) {
            Text(
                stringResource(R.string.leds_legacy),
                style = sans(10.5f, 500, Wrt.Amber, lineHeight = 15.sp),
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        Spacer(Modifier.height(10.dp))
        HorizontalHairline()

        // The lens: which LEDs sit behind one window and mix into colours.
        Row(
            Modifier.fillMaxWidth().clickable { lensOpen = !lensOpen }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.leds_lens), style = sans(12.5f, 600))
                Text(
                    store.lens.map { s -> LedOps.labelText(s).resolve() }.sorted().joinToString(" · ")
                        .ifEmpty { stringResource(R.string.leds_lens_none) },
                    style = sans(10.5f, 400, Wrt.TextDim), maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(if (lensOpen) WrtIcons.ChevronUp else WrtIcons.ChevronDown, null, Modifier.size(13.dp), tint = Wrt.TextDim)
        }
        if (lensOpen) {
            Text(
                stringResource(R.string.leds_lens_about),
                style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                modifier = Modifier.padding(bottom = 8.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                (if (coloured.isEmpty()) store.leds else coloured).forEach { led ->
                    val name = led.labelText.resolve()
                    FilterChip(
                        led.colour?.let { stringResource(R.string.leds_lens_chip, name, LedOps.colourText(it).resolve()) } ?: stringResource(R.string.leds_lens_chip_no_colour, name),
                        led.sysfs in store.lens,
                        size = 11f,
                    ) {
                        store.toggleLens(led.sysfs)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        HorizontalHairline()

        if (palette.size < 2) {
            Text(
                stringResource(R.string.leds_lens_too_few),
                style = sans(11f, 500, Wrt.Amber), modifier = Modifier.padding(vertical = 10.dp),
            )
        } else {
            WatchState.values().forEachIndexed { i, st ->
                StateRow(
                    state = st,
                    palette = palette,
                    picked = picks[st],
                    previewing = store.previewing,
                    onPick = { picks = picks + (st to it.id) },
                    onPreview = { scope.launch { store.flash(it) } },
                )
                if (i < WatchState.values().size - 1) HorizontalHairline()
            }
            HorizontalHairline()
            Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.leds_check_every), style = sans(11.5f, 500, Wrt.TextSecondary))
                FlexSpacer()
                listOf(3, 5, 10, 30).forEach { s ->
                    FilterChip(stringResource(R.string.leds_seconds, s), interval == s, size = 11f, mono = true, padH = 9.dp, padV = 4.dp) { interval = s }
                }
            }
            val chosen = WatchState.values().mapNotNull { st -> palette.firstOrNull { it.id == picks[st] }?.let { st to it } }.toMap()
            val cfg = if (chosen.size == WatchState.values().size) LedwatchConfig(chosen, intervalS = interval) else null
            val working = store.applying
            PrimaryButton(
                stringResource(
                    when {
                        working -> R.string.common_working
                        installed -> R.string.leds_save
                        else -> R.string.leds_install
                    }
                ),
                color = if (working || cfg == null) Wrt.BorderCard else Wrt.Accent,
                textColor = if (working || cfg == null) Wrt.TextDim else Wrt.OnAccent,
            ) {
                if (!working && cfg != null) scope.launch { store.installWatch(cfg) }
            }
            if (installed) {
                Spacer(Modifier.height(6.dp))
                GhostButton(stringResource(R.string.leds_remove_watch), textColor = Wrt.Red, border = Wrt.Red.copy(alpha = 0.4f)) {
                    if (!working) scope.launch { store.removeWatch() }
                }
            }
            Text(
                stringResource(R.string.leds_watch_about),
                style = sans(10f, 400, Wrt.TextFaint, lineHeight = 14.sp),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun stateLabel(key: String?): String =
    WatchState.values().firstOrNull { it.key == key }?.let { stringResource(it.current) } ?: (key ?: "—")

@Composable
private fun StateRow(
    state: WatchState,
    palette: List<LedPattern>,
    picked: String?,
    previewing: Boolean,
    onPick: (LedPattern) -> Unit,
    onPreview: (LedPattern) -> Unit,
) {
    Column(Modifier.padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(state.label), style = sans(12.5f, 600))
                Text(stringResource(state.body), style = sans(10.5f, 400, Wrt.TextDim))
            }
            val chosen = palette.firstOrNull { it.id == picked }
            if (chosen != null) {
                Text(
                    stringResource(if (previewing) R.string.leds_showing else R.string.leds_preview),
                    style = mono(10f, 600, if (previewing) Wrt.TextDim else Wrt.AccentInk),
                    modifier = Modifier
                        .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                        .clickable(enabled = !previewing) { onPreview(chosen) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        Row(
            Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            palette.forEach { p -> PatternChip(p, p.id == picked) { onPick(p) } }
        }
    }
}

/** A colour swatch with its name; the filled border marks the chosen one. */
@Composable
private fun PatternChip(pattern: LedPattern, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .border(1.dp, if (selected) Wrt.AccentInk else Wrt.BorderCard, shape)
            .background(if (selected) Wrt.Accent.copy(alpha = 0.12f) else Color.Transparent, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .size(10.dp)
                .background(Color(pattern.swatch), CircleShape)
                .border(1.dp, Wrt.BorderInput, CircleShape),
        )
        Text(pattern.label.resolve(), style = sans(11f, if (selected) 600 else 500, if (selected) Wrt.TextPrimary else Wrt.TextSecondary), maxLines = 1)
    }
}

// ── the LED list ──────────────────────────────────────────────────────────────

@Composable
private fun LedCard(store: LedStore, onEdit: (String) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 2.dp),
    ) {
        store.leds.forEachIndexed { i, led ->
            val watched = led.sysfs in store.watchedLeds
            val mode = store.modeOf(led)
            Row(
                Modifier
                    .fillMaxWidth()
                    .let { if (watched) it else it.clickable { onEdit(led.sysfs) } }
                    .padding(vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LedDot(led)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(led.labelText.resolve(), style = sans(13f, 600))
                        if (led.multicolor) MonoTag("RGB") // i18n-keep: the LED kind's name
                        if (watched) MonoTag(stringResource(R.string.leds_tag_watch), color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
                    }
                    Text(
                        listOfNotNull(
                            led.sysfs,
                            if (watched) stringResource(R.string.leds_driven) else LedOps.describe(mode).resolve(),
                            if (mode is LedMode.BoardDefault && !watched) stringResource(R.string.leds_now, LedOps.liveLabel(led).resolve()) else null,
                        ).joinToString(" · "),
                        style = mono(10f, 500, Wrt.TextDim),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (!watched) Icon(WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.TextDim)
            }
            if (i < store.leds.size - 1) HorizontalHairline()
        }
    }
}

/** The LED's colour, lit to its live state; a driver LED with no colour word is grey. */
@Composable
private fun LedDot(led: RouterLed) {
    val colour = Color(LedOps.swatch(led.colour ?: led.channels.firstOrNull()))
    val on = led.lit || led.trigger != "none" // i18n-keep: the kernel's trigger name
    Box(
        Modifier
            .size(12.dp)
            .background(if (on) colour else colour.copy(alpha = 0.25f), CircleShape)
            .border(1.dp, if (on) colour.copy(alpha = 0.6f) else Wrt.BorderInput, CircleShape),
    )
}

// ── per-LED mode dialog ───────────────────────────────────────────────────────

@Composable
private fun LedModeDialog(store: LedStore, led: RouterLed, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val current = store.modeOf(led)
    var draft by remember(led.sysfs) { mutableStateOf<LedMode?>(null) }
    var working by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<UiText?>(null) }

    fun apply(mode: LedMode) {
        if (working) return
        working = true
        failure = null
        scope.launch {
            val ok = store.setMode(led.sysfs, mode)
            working = false
            if (ok) onDismiss() else failure = store.error
        }
    }

    Dialog(onDismissRequest = { if (!working) onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LedDot(led)
                Text(led.labelText.resolve(), style = sans(15f, 650), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                listOfNotNull(
                    led.sysfs,
                    stringResource(R.string.leds_now, LedOps.liveLabel(led).resolve()),
                    stringResource(R.string.leds_max, led.maxBrightness),
                    store.dtOf(led.sysfs)?.let { dt ->
                        when {
                            dt.trigger != null -> stringResource(R.string.leds_board, LedOps.triggerLabel(dt.trigger).resolve())
                            dt.defaultOn == true -> stringResource(R.string.leds_board_on)
                            else -> stringResource(R.string.leds_board_off)
                        }
                    },
                ).joinToString(" · "),
                style = mono(10.5f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 4.dp),
            )

            val d = draft
            Spacer(Modifier.height(14.dp))
            when (d) {
                null -> {
                    SectionLabel(stringResource(R.string.leds_mode), size = 9f, tracking = 0.14)
                    Spacer(Modifier.height(6.dp))
                    LedOps.modesFor(led).forEach { mode ->
                        val isCurrent = mode::class == current::class && (mode !is LedMode.Raw || mode == current)
                        ModeRow(
                            label = LedOps.modeLabel(mode).resolve(),
                            body = when (mode) {
                                LedMode.BoardDefault -> stringResource(R.string.leds_mode_default_body)
                                is LedMode.Blink -> stringResource(R.string.leds_mode_blink_body)
                                is LedMode.Netdev -> stringResource(R.string.leds_mode_netdev_body)
                                is LedMode.Raw -> mode.trigger
                                else -> null
                            },
                            current = isCurrent,
                        ) {
                            when (mode) {
                                is LedMode.Blink -> draft = if (current is LedMode.Blink) current else mode
                                is LedMode.Netdev -> draft = if (current is LedMode.Netdev) current else LedMode.Netdev(store.netdevs.firstOrNull().orEmpty())
                                else -> apply(mode)
                            }
                        }
                    }
                }
                is LedMode.Blink -> {
                    SectionLabel(stringResource(R.string.leds_blink_ms), size = 9f, tracking = 0.14)
                    Spacer(Modifier.height(6.dp))
                    listOf(100 to 100, 200 to 200, 500 to 500, 1000 to 1000, 100 to 900, 2000 to 2000).forEach { (on, off) ->
                        val pick = LedMode.Blink(on, off)
                        ModeRow(
                            label = stringResource(
                                when {
                                    on == off && on <= 200 -> R.string.leds_blink_fast
                                    on == off && on <= 500 -> R.string.leds_blink_medium
                                    on == off -> R.string.leds_blink_slow
                                    else -> R.string.leds_blink_pulse
                                },
                                on, off,
                            ),
                            body = null,
                            current = d == pick,
                        ) { draft = pick }
                    }
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton(
                        if (working) stringResource(R.string.common_working) else stringResource(R.string.leds_blink_apply, d.onMs, d.offMs),
                    ) { apply(d) }
                }
                is LedMode.Netdev -> {
                    SectionLabel(stringResource(R.string.leds_device), size = 9f, tracking = 0.14)
                    Spacer(Modifier.height(6.dp))
                    if (store.netdevs.isEmpty()) {
                        Text(stringResource(R.string.leds_no_devices), style = sans(11f, 500, Wrt.Amber))
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            store.netdevs.forEach { dev ->
                                FilterChip(dev, d.dev == dev, size = 11f, mono = true) { draft = d.copy(dev = dev) }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    SectionLabel(stringResource(R.string.leds_light_on), size = 9f, tracking = 0.14)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip("link", d.link, size = 11f, mono = true) { draft = d.copy(link = !d.link) } // i18n-keep: netdev's mode word
                        FilterChip("tx", d.tx, size = 11f, mono = true) { draft = d.copy(tx = !d.tx) } // i18n-keep: netdev's mode word
                        FilterChip("rx", d.rx, size = 11f, mono = true) { draft = d.copy(rx = !d.rx) } // i18n-keep: netdev's mode word
                    }
                    Spacer(Modifier.height(12.dp))
                    val ok = d.dev.isNotBlank() && (d.link || d.tx || d.rx)
                    PrimaryButton(
                        if (working) stringResource(R.string.common_working) else stringResource(R.string.leds_follow, d.dev.ifEmpty { "—" }),
                        color = if (ok && !working) Wrt.Accent else Wrt.BorderCard,
                        textColor = if (ok && !working) Wrt.OnAccent else Wrt.TextDim,
                    ) { if (ok) apply(d) }
                }
                else -> Unit
            }

            failure?.let {
                Text(it.resolve(), style = mono(10.5f, 500, Wrt.Red), modifier = Modifier.padding(top = 10.dp))
            }
            Spacer(Modifier.height(10.dp))
            GhostButton(stringResource(if (d == null) R.string.common_close else R.string.common_back)) {
                if (!working) { if (d == null) onDismiss() else { draft = null; failure = null } }
            }
        }
    }
}

@Composable
private fun ModeRow(label: String, body: String?, current: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatusDot(if (current) Wrt.AccentInk else Wrt.DotOff, size = 6.dp)
        Column(Modifier.weight(1f)) {
            Text(label, style = sans(12.5f, if (current) 650 else 500, if (current) Wrt.TextPrimary else Wrt.TextSecondary))
            body?.let { Text(it, style = mono(9.5f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
