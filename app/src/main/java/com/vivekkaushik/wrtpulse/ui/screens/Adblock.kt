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
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.LiveRefresh
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PullToRefresh
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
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
 * are named when the router has them; with none of them, the options and the install offer.
 */
@Composable
fun AdblockScreen(store: AdblockStore?, latencyMs: Int, onBack: () -> Unit) {
    var installOpen by remember { mutableStateOf(false) }
    // The allow field outlives a re-read, and a tap on a blocked name fills it.
    var field by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar("DNS ad-blocking", onBack) {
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
                Text("Connect to a router to see its ad-blocking.", style = sans(12f, 500, Wrt.TextDim))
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
                        store.error ?: "reading the router over ssh…",
                        style = mono(10.5f, 500, if (store.error != null) Wrt.Red else Wrt.TextDim),
                    )
                    ReadBox(null)
                } else {
                    store.error?.let { Text("Couldn't re-read the router: $it", style = mono(9.5f, 500, Wrt.Red)) }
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
                                NoteCard(
                                    "This router also has " + listOfNotNull(
                                        "AdGuard Home".takeIf { s.aghPresent },
                                        Adblock.LEAN.takeIf { s.lean },
                                        Adblock.FAST.takeIf { s.fast },
                                    ).joinToString(" and ") + ". Two blockers on one router get in each other's way; " +
                                        "this page reads and switches adblock only."
                                )
                            }
                            // adblock isn't the one blocking, so AdGuard Home's card and its page as well.
                            if (Adblock.aghBeside(s)) AghCard(s, store.routerHost)
                        }
                        s.aghPresent -> AghCard(s, store.routerHost)
                        s.lean || s.fast -> OtherBlockerCard(s)
                        else -> NothingInstalled { installOpen = true }
                    }
                    ReadBox(s)
                    Text(
                        if (s.installed && s.reportsOn) {
                            "Status re-read every ${ADBLOCK_REFRESH_MS / 1000} s while open; the report on open and on a " +
                                "pull. Counts are adblock's DNS report: the lookups tcpdump captured in its window, on " +
                                "the router's clock. Blocked is the NXDOMAIN answers among them, which also counts names " +
                                "that don't exist."
                        } else if (s.installed) {
                            "Status re-read every ${ADBLOCK_REFRESH_MS / 1000} s while open."
                        } else {
                            "Re-read every ${ADBLOCK_REFRESH_MS / 1000} s while open."
                        },
                        style = sans(10.5f, 400, Wrt.TextDim, lineHeight = 15.sp),
                        modifier = Modifier.padding(horizontal = 2.dp),
                    )
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
    if (installOpen && store != null) {
        PackageInstallDialog(
            title = "Install adblock?",
            blurb = "Adds adblock and what it needs from the package feed. It starts as soon as it lands: it fetches " +
                "its default feeds, builds a blocklist and restarts the DNS server with it, so lookups of listed names " +
                "fail for every device here. /etc/config/adblock holds its settings. The page re-reads after.",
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
        AdblockStatus.ENABLED -> "Blocking on" to Wrt.Green
        AdblockStatus.PAUSED -> "Blocking off" to Wrt.Amber
        AdblockStatus.PROCESSING -> "Building lists" to Wrt.AccentInk
        AdblockStatus.DISABLED -> "Disabled" to Wrt.DotOff
        AdblockStatus.STOPPED -> "Stopped" to Wrt.DotOff
        AdblockStatus.ERROR -> "Not blocking" to Wrt.Red
        AdblockStatus.NONE -> "Not running" to Wrt.DotOff
        AdblockStatus.UNKNOWN -> (rt.statusWord ?: "Unknown") to Wrt.Amber
    }
    val switching = store.work == AdblockWork.SUSPENDING || store.work == AdblockWork.RESUMING
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusDot(dot, 7.dp, pulse = rt.status == AdblockStatus.PROCESSING || switching)
            Text(title, style = sans(13.5f, 650), maxLines = 1)
            MonoTag("ADBLOCK")
            // The package's version without its release ("4.5.11", not "4.5.11-r1"), as the design shows it.
            val version = rt.version?.replace(Regex("-r[0-9]+$"), "")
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
                AdblockWork.SUSPENDING -> "suspending… ${Adblock.readBack(rt)}"
                AdblockWork.RESUMING -> "resuming… ${Adblock.readBack(rt)}"
                else -> Adblock.readBack(rt)
            },
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 6.dp),
        )
        Counts(store, s, rt, onBuild)
        Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 9.dp).height(1.dp).background(Wrt.BorderHair))
        when (rt.status) {
            AdblockStatus.ENABLED, AdblockStatus.PAUSED -> {
                Dim(
                    "Off is adblock's suspend: it lasts until the next reload or reboot, and /etc/config/adblock is not " +
                        "touched. Off and on both restart ${rt.dns ?: "the DNS server"}. There is no dry run; the status " +
                        "is read back after."
                )
                switch?.let {
                    Spacer(Modifier.height(8.dp))
                    CodeLine(Commands.adblockSwitch(it))
                }
            }
            AdblockStatus.PROCESSING -> Dim("adblock is building its lists. The switch works again once it is done.")
            AdblockStatus.DISABLED -> Dim(
                "adb_enabled is '${s.uciEnabled ?: "0"}' in /etc/config/adblock, so adblock doesn't run at all. The app " +
                    "doesn't change that; LuCI's Services › Adblock does."
            )
            AdblockStatus.STOPPED -> Dim(
                "adblock was stopped, and its list is gone. /etc/init.d/adblock start brings it back, from Terminal or " +
                    "LuCI; the switch here only suspends and resumes."
            )
            AdblockStatus.ERROR -> Dim("adblock's last run failed, and it isn't blocking. logread -e adblock says why.")
            AdblockStatus.NONE -> Dim("adblock hasn't run since the router started, so it isn't blocking.")
            AdblockStatus.UNKNOWN -> Dim("adblock reads '${rt.statusWord ?: "?"}', which this app doesn't know, so the switch stays off.")
        }
        if (!s.bootEnabled) {
            Spacer(Modifier.height(8.dp))
            AmberLine(
                "rc.d doesn't start adblock, so its init script ignores start, suspend, resume and reload. " +
                    "/etc/init.d/adblock enable turns that on."
            )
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
            Row(Modifier.padding(top = 11.dp)) { Tile("BLOCKLIST", "${Adblock.grouped(n)} names") }
        }
        Dim(
            "No lookup counts: adblock's DNS report is off. It needs tcpdump (or tcpdump-mini) and DNS Report on in " +
                "LuCI's Services › Adblock; the app doesn't switch it on.",
            Modifier.padding(top = 8.dp),
        )
        return
    }
    if (!s.tcpdump) {
        Spacer(Modifier.height(10.dp))
        AmberLine("adb_report is on, but tcpdump isn't installed, so adblock captures nothing to count. tcpdump-mini is enough.")
    }
    val r = store.report
    if (r != null) {
        Row(Modifier.padding(top = 11.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile("BLOCKED", Adblock.grouped(r.blocked))
            Tile("QUERIES", Adblock.grouped(r.total))
            Tile("SHARE BLOCKED", Adblock.share(r), Wrt.AccentInk)
        }
        Text(
            Adblock.window(r, s.now?.substringBefore(' ')) + (rt.reportIface?.let { " · tcpdump on $it" } ?: ""),
            style = mono(9.5f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 8.dp),
        )
    } else {
        Dim(
            when {
                store.reportError != null -> "Couldn't read adblock's report: ${store.reportError}"
                !store.reportRead -> "reading adblock's last report…"
                rt.status == AdblockStatus.PROCESSING -> "adblock is building its lists; its report can be read once it is done."
                else -> "No DNS report yet. adblock builds one on request from what tcpdump has captured."
            },
            Modifier.padding(top = 10.dp),
        )
    }
    if (s.tcpdump) {
        // The command first, then the button: report gen rewrites the report's files.
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { CodeLine(Commands.ADBLOCK_REPORT_GEN) }
            val busy = store.work == AdblockWork.REPORTING
            SmallButton(if (busy) "Building…" else if (r == null) "Build" else "Rebuild", enabled = !store.applying, onClick = onBuild)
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
            SectionLabel("TOP BLOCKED DOMAINS", size = 9.5f, tracking = 0.16)
            FlexSpacer()
            Text("LOOKUPS", style = mono(9f, 500, Wrt.TextDim))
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
                        if (name.domain in s.allowlist) MonoTag("ALLOWED", color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.5f))
                    }
                    Text(Adblock.grouped(name.count), style = mono(10.5f, 500, Wrt.TextTertiary))
                }
            }
        }
        Dim(
            if (canFill) "Tap a name to put it in the field below." else "From adblock's last report.",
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
    Card {
        Text("Allow a domain", style = sans(13f, 600))
        Dim(
            "Stops blocking one name and the names under it. Takes a reload, which fetches adblock's feeds again " +
                "and rebuilds its list; the page waits for it.",
            Modifier.padding(top = 2.dp),
        )
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .height(46.dp)
                    .border(1.dp, if (field.isNotEmpty() && ok == null) Wrt.Red.copy(alpha = 0.5f) else Wrt.BorderInput, RoundedCornerShape(11.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(11.dp))
                    .padding(horizontal = 13.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (field.isEmpty()) Text("ads.example.com", style = mono(13f, 500, Wrt.TextFaint))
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
                    AdblockWork.ALLOWING -> "Allowing…"
                    AdblockWork.RELOADING -> "Reloading…"
                    else -> "Allow"
                },
                enabled = ready,
                filled = true,
                onClick = { focus.clearFocus(); onAllow() },
            )
        }
        when {
            !blocking && s.status == AdblockStatus.PAUSED -> Dim(
                "Blocking is suspended. Turn it on first: the reload that takes the name in would end the suspend anyway.",
                Modifier.padding(top = 8.dp),
            )
            !blocking -> Dim("adblock isn't blocking, so there's no list to take a name out of.", Modifier.padding(top = 8.dp))
            check is DomainCheck.Bad -> Text(check.reason, style = mono(10f, 500, Wrt.Red), modifier = Modifier.padding(top = 8.dp))
            ok != null -> {
                Spacer(Modifier.height(8.dp))
                CodeBlock(Commands.adblockAllow(Adblock.allowlistFor(s), ok.domain).split('\n'))
                if (ok.domain in s.allowlist) {
                    Dim("${ok.domain} is in the allowlist already; Allow only reloads adblock.", Modifier.padding(top = 6.dp))
                }
                if (Adblock.looksLikeSuffix(ok.domain)) {
                    Spacer(Modifier.height(8.dp))
                    AmberLine(
                        "${ok.domain} looks like a suffix many sites share, not one site: allowing it lets every name " +
                            "under it through."
                    )
                }
            }
        }
        if (store.work == AdblockWork.RELOADING) {
            Dim("adblock reads ${s.runtime?.statusWord ?: s.status.word}; waiting for the reload to finish…", Modifier.padding(top = 8.dp))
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
            Text(if (s.agh.running) "Running" else "Not running", style = sans(13.5f, 650))
            MonoTag("ADGUARD HOME")
        }
        Text(
            listOfNotNull(
                "read back: " + if (s.agh.running) "AdGuardHome has a pid" else "no AdGuardHome process",
                s.agh.address?.let { "listens on ${it.trim('\'', '"')}" },
            ).joinToString(" · "),
            style = mono(10f, 500, Wrt.TextDim),
            modifier = Modifier.padding(top = 6.dp),
        )
        Dim(
            "The app doesn't read AdGuard Home's counts or switch its protection yet: its API needs the web login, " +
                "which the app doesn't hold. Its own page has both.",
            Modifier.padding(top = 10.dp),
        )
        when (page) {
            is AghPage.At -> {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(page.url, style = mono(10f, 500, Wrt.TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    SmallButton("Open", enabled = s.agh.running, filled = true) {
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
                    Dim(
                        "No app on this phone opens http:// links. Type the address above into a browser.",
                        Modifier.padding(top = 6.dp),
                    )
                }
            }
            is AghPage.LocalOnly -> Dim(
                "It listens on ${page.address} only, so its page can't be opened from this phone.",
                Modifier.padding(top = 8.dp),
            )
            AghPage.Unknown -> Dim("Its config didn't give a listen address the app could read.", Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun OtherBlockerCard(s: AdblockState) {
    Card {
        if (s.lean) {
            Text("adblock-lean is installed", style = sans(13f, 600))
            Dim(
                "The app reads and switches adblock, the package. adblock-lean has its own commands, which Terminal " +
                    "can run: service adblock-lean status, pause and resume.",
                Modifier.padding(top = 4.dp),
            )
        }
        if (s.fast) {
            if (s.lean) Spacer(Modifier.height(10.dp))
            Text("adblock-fast is installed", style = sans(13f, 600))
            Dim("The app doesn't read or switch adblock-fast yet; its own LuCI page does.", Modifier.padding(top = 4.dp))
        }
    }
}

/** No blocker at all: the three options, and the offer of the lightest. */
@Composable
private fun NothingInstalled(onSetUp: () -> Unit) {
    Card {
        Text("Nothing blocks ads on this router", style = sans(13f, 600))
        Dim("Three projects do it on OpenWrt:", Modifier.padding(top = 4.dp))
        Option("adblock", "The lightest. It gives the router's DNS server a blocklist built from public feeds, and adds no DNS server of its own.")
        Option("AdGuard Home", "A DNS server of its own, with a web page, a query log and counts. It needs far more flash and memory.")
        Option("adblock-lean", "A script for dnsmasq, installed from its own GitHub page rather than the package feed.")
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
            Text("Set up adblock", style = sans(12.5f, 600))
            Text(
                "Install it from the package feed. The plan shows the size and the space left first.",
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

@Composable
private fun Option(name: String, text: String) {
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // One width for all three names, so the descriptions start in one column.
        Text(name, style = mono(10.5f, 600, Wrt.TextPrimary), modifier = Modifier.width(84.dp).padding(top = 1.dp))
        Text(text, style = sans(10.5f, 400, Wrt.TextSecondary, lineHeight = 15.sp), modifier = Modifier.weight(1f))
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
        Text("# this screen reads", style = mono(9.5f, 500, Wrt.TextDim, lineHeight = 14.sp))
        if (full) {
            Text("$ " + Commands.ADBLOCK_STATE, style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
            if (report) Text("$ " + Commands.ADBLOCK_REPORT, style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
        } else {
            Text("$ " + Commands.ADBLOCK_STATUS, style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
            if (report) Text("$ ${Commands.ADBLOCK_INIT} report json", style = mono(9.5f, 500, Wrt.TextSecondary, lineHeight = 14.sp))
            Text("· view command", style = mono(9.5f, 600, Wrt.AccentInk, lineHeight = 14.sp))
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
        Text(o.message, style = mono(10f, 500, color, lineHeight = 14.sp))
    }
}
