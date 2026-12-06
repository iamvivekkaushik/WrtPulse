package com.vivekkaushik.wrtpulse.ui.screens

import android.content.ActivityNotFoundException
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.AdblockOutcome
import com.vivekkaushik.wrtpulse.data.AdblockStore
import com.vivekkaushik.wrtpulse.data.AdblockWork
import com.vivekkaushik.wrtpulse.ops.Adblock
import com.vivekkaushik.wrtpulse.ops.AdblockReport
import com.vivekkaushik.wrtpulse.ops.AdblockRuntime
import com.vivekkaushik.wrtpulse.ops.AdblockState
import com.vivekkaushik.wrtpulse.ops.AdblockStatus
import com.vivekkaushik.wrtpulse.ops.AghPage
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DomainCheck
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.LiveRefresh
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.keepInViewWhileTyping
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import kotlinx.coroutines.launch

/**
 * The page re-reads adblock's status this often while it is open. The report isn't on the
 * timer: it runs the whole of adblock.sh, so it is read on open and on a pull.
 */
const val ADBLOCK_REFRESH_MS = 10_000L

/** The top blocked names the page lists, as the design does. */
private const val TOP_SHOWN = 5

/**
 * Network › DNS ad-blocking (design 10): what the router runs, on or off as adblock reads it
 * back, the switch and the command it runs, the counts from adblock's last DNS report, its top
 * blocked names, and Allow a domain with its command. AdGuard Home, adblock-lean and adblock-fast
 * are named when the router has them; with none of them, what adblock does and the offer to
 * install it.
 */
@Composable
fun AdblockScreen(store: AdblockStore?, latencyMs: Int, onBack: () -> Unit) {
    var installOpen by remember { mutableStateOf(false) }
    // The allow field outlives a re-read, and a tap on a blocked name fills it.
    var field by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.adblock_title), onBack) {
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
                Text(stringResource(R.string.adblock_not_connected), style = sans(12f, 500, Wrt.TextDim))
            }
            return@Column
        }
        LiveRefresh(store, ADBLOCK_REFRESH_MS)
        // Once per visit, after the first read says whether there is a report to read.
        LaunchedEffect(store, store.loaded) { if (store.loaded) store.loadReport() }
        PullToRefresh(Modifier.weight(1f), onRefresh = { if (!store.applying) { store.load(); store.loadReport() } }) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val s = store.state
                if (s == null) {
                    Text(
                        store.error?.resolve() ?: stringResource(R.string.adblock_reading),
                        style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                    )
                    ReadBox(null)
                } else {
                    store.error?.let { Text(stringResource(R.string.adblock_error_reread, it.resolve()), style = mono(9.5f, 500, Wrt.Red)) }
                    when {
                        s.installed -> {
                            StatusCard(
                                store = store,
                                s = s,
                                onSwitch = { on -> scope.launch { store.setBlocking(on) } },
                                onBuild = { scope.launch { store.buildReport() } },
                            )
                            store.report?.takeIf { s.reportsOn && it.topBlocked.isNotEmpty() }?.let { r ->
                                TopBlockedCard(r, s, canFill = s.status == AdblockStatus.ENABLED) { field = it }
                            }
                            AllowCard(
                                store = store,
                                s = s,
                                field = field,
                                onField = { field = it },
                                onAllow = { scope.launch { store.allow(field) } },
                            )
                            if (s.aghPresent || s.lean || s.fast) {
                                NoteCard(stringResource(R.string.adblock_also_has, Adblock.otherBlockers(s).resolve()))
                            }
                            // adblock is known not to block, so AdGuard Home's card and its page as well.
                            if (Adblock.aghBeside(s)) AghCard(s, store.routerHost)
                        }
                        s.aghPresent -> AghCard(s, store.routerHost)
                        s.lean || s.fast -> OtherBlockerCard(s)
                        else -> NothingInstalled { installOpen = true }
                    }
                    ReadBox(s)
                    Text(
                        stringResource(
                            if (s.installed && s.reportsOn) R.string.adblock_footer_report
                            else if (s.installed) R.string.adblock_footer_status
                            else R.string.adblock_footer_reread,
                            (ADBLOCK_REFRESH_MS / 1000).toInt(),
                        ),
                        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                        modifier = Modifier.padding(horizontal = 2.dp),
                    )
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
    if (installOpen && store != null) {
        PackageInstallDialogOutcome(
            title = stringResource(R.string.adblock_install_title),
            blurb = stringResource(R.string.adblock_install_blurb),
            plan = store::planInstall,
            install = store::install,
            onDismiss = { installOpen = false },
            command = Commands.ADBLOCK_INSTALL,
        )
    }
}

// ---- adblock ----

/** The design's first card: on or off as read back, the switch, the counts, and what Off is. */
@Composable
private fun StatusCard(store: AdblockStore, s: AdblockState, onSwitch: (Boolean) -> Unit, onBuild: () -> Unit) {
    val rt = s.runtime ?: AdblockRuntime(AdblockStatus.NONE)
    val switch = Adblock.switchFor(s)
    val on = rt.status == AdblockStatus.ENABLED
    val (title, dot) = when (rt.status) {
        AdblockStatus.ENABLED -> stringResource(R.string.adblock_state_on) to Wrt.Green
        AdblockStatus.PAUSED -> stringResource(R.string.adblock_state_off) to Wrt.Amber
        AdblockStatus.PROCESSING -> stringResource(R.string.adblock_state_building) to Wrt.AccentInk
        AdblockStatus.DISABLED -> stringResource(R.string.adblock_state_disabled) to Wrt.DotOff
        AdblockStatus.STOPPED -> stringResource(R.string.adblock_state_stopped) to Wrt.DotOff
        AdblockStatus.ERROR -> stringResource(R.string.adblock_state_error) to Wrt.Red
        AdblockStatus.NONE -> stringResource(R.string.adblock_state_none) to Wrt.DotOff
        AdblockStatus.UNKNOWN -> (rt.statusWord ?: stringResource(R.string.adblock_state_unknown)) to Wrt.Amber
    }
    val switching = store.work == AdblockWork.SUSPENDING || store.work == AdblockWork.RESUMING
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusDot(dot, 7.dp, pulse = rt.status == AdblockStatus.PROCESSING || switching)
            Text(title, style = sans(13.5f, 650), maxLines = 1)
            MonoTag("ADBLOCK") // i18n-keep: the package's name
            // The package's version without its release ("4.5.11", not "4.5.11-r1"), as the design shows it.
            val version = rt.version?.replace(Regex("-r[0-9]+$"), "") // i18n-keep: a pattern, not words
            if (version != null) {
                Text(version, style = mono(9.5f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            } else {
                FlexSpacer()
            }
            // The switch shows what adblock read back, never the tap: it moves once the router does.
            Box(Modifier.alpha(if (switch != null && s.bootEnabled && !store.applying) 1f else 0.45f)) {
                WToggle(on, if (switch != null && s.bootEnabled && !store.applying) ({ onSwitch(!on) }) else null)
            }
        }
        Text(
            when (store.work) {
                AdblockWork.SUSPENDING -> stringResource(R.string.adblock_suspending, Adblock.readBack(rt).resolve())
                AdblockWork.RESUMING -> stringResource(R.string.adblock_resuming, Adblock.readBack(rt).resolve())
                else -> Adblock.readBack(rt).resolve()
            },
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 6.dp),
        )
        Counts(store, s, rt, onBuild)
        Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 9.dp).height(1.dp).background(Wrt.BorderHair))
        when (rt.status) {
            AdblockStatus.ENABLED, AdblockStatus.PAUSED -> {
                Dim(stringResource(R.string.adblock_off_note, rt.dns ?: stringResource(R.string.adblock_the_dns_server)))
                switch?.let {
                    Spacer(Modifier.height(8.dp))
                    CodeLine(Commands.adblockSwitch(it))
                }
            }
            AdblockStatus.PROCESSING -> Dim(stringResource(R.string.adblock_switch_building))
            AdblockStatus.DISABLED -> Dim(stringResource(R.string.adblock_disabled_note, s.uciEnabled ?: "0"))
            AdblockStatus.STOPPED -> Dim(stringResource(R.string.adblock_stopped_note))
            AdblockStatus.ERROR -> Dim(stringResource(R.string.adblock_error_note))
            AdblockStatus.NONE -> Dim(stringResource(R.string.adblock_none_note))
            AdblockStatus.UNKNOWN -> Dim(stringResource(R.string.adblock_unknown_note, rt.statusWord ?: "?"))
        }
        if (!s.bootEnabled) {
            Spacer(Modifier.height(8.dp))
            AmberLine(stringResource(R.string.adblock_boot_off))
        }
        store.outcome?.takeIf { it.task == AdblockOutcome.Task.SWITCH || it.task == AdblockOutcome.Task.REPORT }?.let {
            Spacer(Modifier.height(8.dp))
            OutcomeLine(it)
        }
    }
}

/** The three counts and their window; the blocklist alone while the report is off. */
@Composable
private fun Counts(store: AdblockStore, s: AdblockState, rt: AdblockRuntime, onBuild: () -> Unit) {
    if (!s.reportsOn) {
        Adblock.names(rt)?.let { n ->
            Row(Modifier.padding(top = 11.dp)) { Tile(stringResource(R.string.adblock_tile_blocklist), Adblock.namesText(n).resolve()) }
        }
        Dim(stringResource(R.string.adblock_report_off_note), Modifier.padding(top = 8.dp))
        return
    }
    if (!s.tcpdump) {
        Spacer(Modifier.height(10.dp))
        AmberLine(stringResource(R.string.adblock_no_tcpdump_note))
    }
    val r = store.report
    if (r != null) {
        Row(Modifier.padding(top = 11.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile(stringResource(R.string.adblock_tile_blocked), Adblock.grouped(r.blocked))
            Tile(stringResource(R.string.adblock_tile_queries), Adblock.grouped(r.total))
            Tile(stringResource(R.string.adblock_tile_share), Adblock.share(r), Wrt.AccentInk)
        }
        val window = Adblock.window(r, s.now?.substringBefore(' ')).resolve()
        Text(
            rt.reportIface?.let { stringResource(R.string.adblock_window_iface, window, it) } ?: window,
            style = mono(9.5f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 8.dp),
        )
    } else {
        Dim(
            when {
                store.reportError != null -> stringResource(R.string.adblock_report_read_error, store.reportError!!.resolve())
                !store.reportRead -> stringResource(R.string.adblock_report_reading)
                rt.status == AdblockStatus.PROCESSING -> stringResource(R.string.adblock_report_wait_build)
                else -> stringResource(R.string.adblock_report_none_yet)
            },
            Modifier.padding(top = 10.dp),
        )
    }
    if (s.tcpdump) {
        // The command first, then the button: report gen rewrites the report's files.
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { CodeLine(Commands.ADBLOCK_REPORT_GEN) }
            val busy = store.work == AdblockWork.REPORTING
            SmallButton(
                stringResource(if (busy) R.string.adblock_building else if (r == null) R.string.adblock_build else R.string.adblock_rebuild),
                enabled = !store.applying, onClick = onBuild)
        }
    }
}

@Composable
private fun RowScope.Tile(label: String, value: String, color: androidx.compose.ui.graphics.Color = Wrt.TextPrimary) {
    Column(
        Modifier
            .weight(1f)
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(10.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(label, style = mono(9f, 500, Wrt.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = mono(11.5f, 600, color), maxLines = 1, modifier = Modifier.padding(top = 3.dp))
    }
}

/** The report's top blocked names. A tap puts one in the allow field. */
@Composable
private fun TopBlockedCard(r: AdblockReport, s: AdblockState, canFill: Boolean, onPick: (String) -> Unit) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.adblock_top_blocked), size = 9.5f, tracking = 0.16)
            FlexSpacer()
            Text(stringResource(R.string.adblock_top_lookups), style = mono(9f, 500, Wrt.TextDim))
        }
        Column(Modifier.padding(top = 6.dp)) {
            r.topBlocked.take(TOP_SHOWN).forEach { name ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = canFill) { onPick(name.domain) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // The name takes the row up to the count, then the tag right after it.
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            name.domain,
                            style = mono(10.5f, 500, Wrt.TextSecondary),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (name.domain in s.allowlist) MonoTag(stringResource(R.string.adblock_tag_allowed), color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
                    }
                    Text(Adblock.grouped(name.count), style = mono(10.5f, 500, Wrt.TextTertiary))
                }
            }
        }
        Dim(
            stringResource(if (canFill) R.string.adblock_top_tap else R.string.adblock_top_from_report),
            Modifier.padding(top = 6.dp),
        )
    }
}

/** Allow a domain: the field, its check, the exact command, and how the last one went. */
@Composable
private fun AllowCard(store: AdblockStore, s: AdblockState, field: String, onField: (String) -> Unit, onAllow: () -> Unit) {
    val focus = LocalFocusManager.current
    val blocking = s.status == AdblockStatus.ENABLED
    val check = if (field.isBlank()) null else Adblock.checkDomain(field, Adblock.lettersOnlyTld(s))
    val ok = check as? DomainCheck.Ok
    val ready = blocking && s.bootEnabled && ok != null && !store.applying
    // The whole card comes into view above the keyboard, since what the field has to say (the
    // reason a name is refused, the command for a good one) appears under it while typing. In
    // a window too short for the card, the row with the field and its button does instead.
    Card(modifier = Modifier.keepInViewWhileTyping()) {
        Text(stringResource(R.string.adblock_allow_title), style = sans(13f, 600))
        Dim(stringResource(R.string.adblock_allow_about), Modifier.padding(top = 2.dp))
        Row(Modifier.padding(top = 8.dp).keepInViewWhileTyping(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .height(46.dp)
                    .border(1.dp, if (field.isNotEmpty() && ok == null) Wrt.Red.copy(alpha = 0.5f) else Wrt.BorderInput, RoundedCornerShape(11.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                    .padding(horizontal = 13.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (field.isEmpty()) Text("ads.example.com", style = mono(13f, 500, Wrt.TextFaint)) // i18n-keep: an example name, as typed
                BasicTextField(
                    value = field,
                    onValueChange = onField,
                    enabled = blocking && !store.applying,
                    textStyle = mono(13f, 500, if (blocking) Wrt.TextPrimary else Wrt.TextSecondary),
                    singleLine = true,
                    cursorBrush = SolidColor(Wrt.AccentInk),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SmallButton(
                when (store.work) {
                    AdblockWork.ALLOWING -> stringResource(R.string.adblock_allowing)
                    AdblockWork.RELOADING -> stringResource(R.string.adblock_reloading)
                    else -> stringResource(R.string.adblock_allow)
                },
                enabled = ready,
                filled = true,
                onClick = { focus.clearFocus(); onAllow() },
            )
        }
        when {
            !blocking && s.status == AdblockStatus.PAUSED -> Dim(stringResource(R.string.adblock_allow_suspended), Modifier.padding(top = 8.dp))
            !blocking -> Dim(stringResource(R.string.adblock_allow_no_list), Modifier.padding(top = 8.dp))
            check is DomainCheck.Bad -> Text(check.reason.resolve(), style = mono(10f, 500, Wrt.Red), modifier = Modifier.padding(top = 8.dp))
            ok != null -> {
                Spacer(Modifier.height(8.dp))
                CodeBlock(Commands.adblockAllow(Adblock.allowlistFor(s), ok.domain).split('\n'))
                if (ok.domain in s.allowlist) {
                    Dim(stringResource(R.string.adblock_allow_already, ok.domain), Modifier.padding(top = 6.dp))
                }
                if (Adblock.looksLikeSuffix(ok.domain)) {
                    Spacer(Modifier.height(8.dp))
                    AmberLine(stringResource(R.string.adblock_allow_suffix, ok.domain))
                }
            }
        }
        if (store.work == AdblockWork.RELOADING) {
            Dim(stringResource(R.string.adblock_allow_waiting, Adblock.reads(s.runtime).resolve()), Modifier.padding(top = 8.dp))
        }
        store.outcome?.takeIf { it.task == AdblockOutcome.Task.ALLOW }?.let {
            Spacer(Modifier.height(8.dp))
            OutcomeLine(it)
        }
    }
}

// ---- the other blockers ----

@Composable
private fun AghCard(s: AdblockState, routerHost: String) {
    val uri = LocalUriHandler.current
    val page = Adblock.aghPage(s.agh.address, routerHost)
    // No app on the phone takes http:// links: the tap is told so, instead of crashing the app.
    var noBrowser by remember { mutableStateOf(false) }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusDot(if (s.agh.running) Wrt.Green else Wrt.DotOff, 7.dp)
            Text(stringResource(if (s.agh.running) R.string.adblock_agh_running else R.string.adblock_agh_stopped), style = sans(13.5f, 650))
            MonoTag("ADGUARD HOME") // i18n-keep: the product's name
        }
        Text(
            listOfNotNull(
                stringResource(if (s.agh.running) R.string.adblock_agh_read_back_pid else R.string.adblock_agh_read_back_none),
                s.agh.address?.let { stringResource(R.string.adblock_agh_listens, it.trim('\'', '"')) },
            ).joinToString(" · "),
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 6.dp),
        )
        Dim(stringResource(R.string.adblock_agh_about), Modifier.padding(top = 10.dp))
        when (page) {
            is AghPage.At -> {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(page.url, style = mono(10f, 500, Wrt.TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    SmallButton(stringResource(R.string.adblock_agh_open), enabled = s.agh.running, filled = true) {
                        // Without one, Android throws ActivityNotFoundException; newer Compose wraps it
                        // in an IllegalArgumentException.
                        noBrowser = try {
                            uri.openUri(page.url)
                            false
                        } catch (_: ActivityNotFoundException) {
                            true
                        } catch (_: IllegalArgumentException) {
                            true
                        }
                    }
                }
                if (noBrowser) {
                    Dim(stringResource(R.string.adblock_agh_no_browser), Modifier.padding(top = 6.dp))
                }
            }
            is AghPage.LocalOnly -> Dim(stringResource(R.string.adblock_agh_local_only, page.address), Modifier.padding(top = 8.dp))
            AghPage.Unknown -> Dim(stringResource(R.string.adblock_agh_unknown), Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun OtherBlockerCard(s: AdblockState) {
    Card {
        if (s.lean) {
            Text(stringResource(R.string.adblock_other_installed, Adblock.LEAN), style = sans(13f, 600))
            Dim(stringResource(R.string.adblock_lean_note), Modifier.padding(top = 4.dp))
        }
        if (s.fast) {
            if (s.lean) Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.adblock_other_installed, Adblock.FAST), style = sans(13f, 600))
            Dim(stringResource(R.string.adblock_fast_note), Modifier.padding(top = 4.dp))
        }
    }
}

/**
 * No blocker at all: what adblock does, and the offer to install it. The other blockers are only
 * named once the router has one: adblock is the one the app installs and then runs.
 */
@Composable
private fun NothingInstalled(onSetUp: () -> Unit) {
    Card {
        Text(stringResource(R.string.adblock_nothing_title), style = sans(13f, 600))
        Dim(stringResource(R.string.adblock_nothing_about), Modifier.padding(top = 4.dp))
    }
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .background(Wrt.Accent.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.adblock_setup_title), style = sans(12.5f, 600))
            Text(
                stringResource(R.string.adblock_setup_about),
                style = sans(10.5f, 400, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Box(
            Modifier
                .background(Wrt.Accent, RoundedCornerShape(7.dp))
                .clickable(onClick = onSetUp)
                .padding(horizontal = 11.dp, vertical = 6.dp)
        ) { Text(stringResource(R.string.common_set_up), style = sans(11.5f, 600, Wrt.OnAccent)) }
    }
}

// ---- small pieces ----

/** The design's last box: what the screen reads, and the whole command a tap away. */
@Composable
private fun ReadBox(s: AdblockState?) {
    var full by remember { mutableStateOf(false) }
    val report = s?.installed == true && s.reportsOn
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgCode, RoundedCornerShape(9.dp))
            .clickable { full = !full }
            .padding(horizontal = 11.dp, vertical = 9.dp),
    ) {
        Text("# this screen reads", style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp)) // i18n-keep: a shell comment over the commands
        if (full) {
            Text("$ " + Commands.ADBLOCK_STATE, style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
            if (report) Text("$ " + Commands.ADBLOCK_REPORT, style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
        } else {
            Text("$ " + Commands.ADBLOCK_STATUS, style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
            if (report) Text("$ ${Commands.ADBLOCK_INIT} report json", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp)) // i18n-keep: the command shown
            Text(stringResource(R.string.common_view_command), style = mono(9.5f, 600, Wrt.AccentInk, lineHeight = 14.sp))
        }
    }
}

@Composable
private fun Dim(text: String, modifier: Modifier = Modifier) {
    Text(text, style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp), modifier = modifier)
}

@Composable
private fun SmallButton(text: String, enabled: Boolean, filled: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .let { if (filled) it.background(Wrt.Accent, shape) else it.border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), shape) }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = sans(12.5f, 650, if (filled) Wrt.OnAccent else Wrt.AccentInk), maxLines = 1)
    }
}

/** A script in the design's code box, as one command. */
@Composable
private fun CodeBlock(commands: List<String>) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgCode, RoundedCornerShape(9.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
    ) {
        // One script: the prompt on its first line only, the rest as its continuation.
        commands.forEachIndexed { i, line ->
            Text((if (i == 0) "$ " else "  ") + line, style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
        }
    }
}

@Composable
private fun AmberLine(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(13.dp), tint = Wrt.Amber)
        Text(text, style = sans(10.5f, 400, Wrt.Amber, lineHeight = 15.sp))
    }
}

@Composable
private fun OutcomeLine(o: AdblockOutcome) {
    val color = when (o.tone) {
        AdblockOutcome.Tone.OK -> Wrt.Green
        AdblockOutcome.Tone.NOTE -> Wrt.Amber
        AdblockOutcome.Tone.FAILED -> Wrt.Red
    }
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(
            if (o.tone == AdblockOutcome.Tone.OK) WrtIcons.Check else WrtIcons.Warning,
            null,
            Modifier.padding(top = 1.dp).size(13.dp),
            tint = color,
        )
        Text(o.message.resolve(), style = mono(10f, 500, color, lineHeight = 14.sp))
    }
}
