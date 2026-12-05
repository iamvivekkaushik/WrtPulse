package com.vivekkaushik.wrtpulse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.vivekkaushik.wrtpulse.BuildConfig
import com.vivekkaushik.wrtpulse.data.BackupStore
import com.vivekkaushik.wrtpulse.data.CronStore
import com.vivekkaushik.wrtpulse.data.LedStore
import com.vivekkaushik.wrtpulse.data.LiveTicker
import com.vivekkaushik.wrtpulse.data.PackageStore
import com.vivekkaushik.wrtpulse.data.ServiceStore
import com.vivekkaushik.wrtpulse.data.Telemetry
import com.vivekkaushik.wrtpulse.data.ClockAgreement
import com.vivekkaushik.wrtpulse.data.TimeCheck
import com.vivekkaushik.wrtpulse.data.TimeStore
import com.vivekkaushik.wrtpulse.data.TimeText
import com.vivekkaushik.wrtpulse.data.ZoneMismatch
import androidx.compose.runtime.LaunchedEffect
import com.vivekkaushik.wrtpulse.ops.BoardInfo
import com.vivekkaushik.wrtpulse.ops.Regulatory
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ops.RootPasswordStatus
import com.vivekkaushik.wrtpulse.ui.ConnectionTopBar
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.ThemeChoice
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.rememberCoroutineScope
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.GhostButton
import kotlinx.coroutines.launch

@Composable
fun SystemScreen(
    ticker: LiveTicker,
    live: Telemetry? = null,
    board: BoardInfo? = null,
    country: String? = null,
    sshKeyInstalled: Boolean? = null,
    biometricEnabled: Boolean? = null,
    onBiometricToggle: (Boolean) -> Unit = {},
    /** The app's own Theme setting. Needs no router, so it is never gated on isLive. */
    theme: ThemeChoice = ThemeChoice.System,
    onTheme: (ThemeChoice) -> Unit = {},
    packages: PackageStore? = null,
    services: ServiceStore? = null,
    leds: LedStore? = null,
    cron: CronStore? = null,
    backups: BackupStore? = null,
    /** The router's clock, zone and NTP; read once when this screen first shows. */
    time: TimeStore? = null,
    routerName: String,
    onRouterTap: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
    onOpenTime: () -> Unit = {},
    onOpenPackages: () -> Unit = {},
    onOpenServices: () -> Unit = {},
    onOpenLeds: () -> Unit = {},
    onOpenSchedules: () -> Unit = {},
    /** Entries in this router's change journal (#25); null while it is read. */
    journalCount: Int? = null,
    onOpenJournal: () -> Unit = {},
    /** How many background alerts (#17) are on for this router; null while read. */
    alertsOn: Int? = null,
    onOpenAlerts: () -> Unit = {},
    onOpenFirmware: () -> Unit = {},
    onOpenReset: () -> Unit = {},
    onOpenCountry: () -> Unit = {},
    onOpenSshKeys: () -> Unit = {},
    /** What the router's /etc/shadow says about root; null until it has been read. */
    rootPassword: RootPasswordStatus? = null,
    onOpenRootPassword: () -> Unit = {},
    onOpenBackup: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    /** Opens the Play listing. Null on a build not installed from Play, which hides the row. */
    onRate: (() -> Unit)? = null,
    /** Renames the router itself; returns what went wrong, or null once it took. */
    onSetHostname: (suspend (String) -> String?)? = null,
) {
    var biometricDemo by remember { mutableStateOf(true) }
    var editingHostname by remember { mutableStateOf(false) }
    val isLive = live != null
    // One small read (date, uci, /tmp/TZ) so the row can say when the zone or clock is wrong
    // without the screen being opened; the Time screen keeps it current from there.
    LaunchedEffect(time) { time?.loadOnce() }
    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        ConnectionTopBar(
            routerName = routerName,
            latencyMs = live?.latencyMs ?: ticker.latencyMs,
            onRouterTap = onRouterTap,
        )
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionLabel("MAINTENANCE", tracking = 0.14)
            SystemCard {
                // The row reads a directory listing, not the router: "last backup" means the
                // newest archive from this router that is on THIS phone.
                val lastBackup = backups?.lastBackup
                SystemRow(
                    WrtIcons.Backup, "Backup & restore",
                    when {
                        !isLive -> "Last backup 6 d ago"
                        lastBackup != null -> "Last backup ${BackupStore.ageLabel(lastBackup.createdEpoch)}"
                        else -> "No backup on this phone yet"
                    },
                    onClick = if (isLive) onOpenBackup else null,
                )
                if (isLive) {
                    SystemRow(
                        WrtIcons.Firmware, "Firmware",
                        board?.summary?.ifBlank { null } ?: "—",
                        onClick = onOpenFirmware,
                    )
                } else {
                    SystemRow(
                        WrtIcons.Firmware, "Firmware upgrade", "23.05.3 → 23.05.4 available",
                        subColor = Wrt.Amber,
                        extra = { Box(Modifier.size(6.dp).background(Wrt.Amber, CircleShape)) },
                    )
                }
                // Like Packages below, the counts only appear once the screen has been
                // opened — listing services walks every file in /etc/init.d, and the System
                // screen shouldn't pay for that on the way past.
                val stalled = services?.failedCount ?: 0
                SystemRow(
                    WrtIcons.Services, "Services",
                    when {
                        !isLive -> "31 running · 2 stopped"
                        services?.loaded == true ->
                            "${services.runningCount} running · ${services.stoppedCount} stopped" +
                                if (stalled > 0) " · $stalled not up" else ""
                        else -> "/etc/init.d · procd"
                    },
                    subColor = if (stalled > 0) Wrt.Amber else Wrt.TextDim,
                    onClick = if (isLive) onOpenServices else null,
                    extra = if (stalled > 0) {
                        { Box(Modifier.size(6.dp).background(Wrt.Amber, CircleShape)) }
                    } else null,
                )
                // Read when opened, like Services: the LED list is a sysfs walk plus the
                // device tree, and the watch's colours only change when somebody changes them.
                val watch = leds?.watch
                SystemRow(
                    WrtIcons.Leds, "LEDs",
                    when {
                        !isLive -> "3 LEDs · connectivity watch on"
                        leds?.loaded == true ->
                            "${leds.leds.size} LED${if (leds.leds.size == 1) "" else "s"} · " + when {
                                watch?.installed != true -> "no connectivity watch"
                                watch.running -> "connectivity watch on"
                                else -> "connectivity watch stopped"
                            }
                        else -> "/sys/class/leds · connectivity watch"
                    },
                    subColor = if (isLive && watch?.installed == true && !watch.running) Wrt.Amber else Wrt.TextDim,
                    onClick = if (isLive) onOpenLeds else null,
                )
                val updates = packages?.upgrades?.size ?: 0
                SystemRow(
                    WrtIcons.Packages, "Packages", null,
                    onClick = if (isLive) onOpenPackages else null,
                    // The counts only appear once the package screen has been opened: reading
                    // the installed list is a full sweep of the package database, and the
                    // System screen shouldn't pay for it on the way past.
                    extra = if (updates > 0) {
                        { Box(Modifier.size(6.dp).background(Wrt.Amber, CircleShape)) }
                    } else null,
                    sub = {
                        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.width(74.dp).height(3.dp).background(Wrt.ProgressTrack, RoundedCornerShape(2.dp))) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(if (isLive) ((live!!.flashPct) / 100f).coerceIn(0.02f, 1f) else 0.62f)
                                        .height(3.dp)
                                        .background(Wrt.TextTertiary, RoundedCornerShape(2.dp))
                                )
                            }
                            Text(
                                listOfNotNull(
                                    if (isLive) (live!!.flashFree ?: "—") else "38.2 MB free",
                                    packages?.installed?.size?.takeIf { it > 0 }?.let { "$it installed" },
                                    updates.takeIf { it > 0 }?.let { "$it update${if (it == 1) "" else "s"}" },
                                ).joinToString(" · "),
                                style = mono(10f, 500, if (updates > 0) Wrt.Amber else Wrt.TextDim),
                            )
                        }
                    },
                )
                SystemRow(
                    WrtIcons.Diagnostics, "Diagnostics", "ping · traceroute · nslookup, from the router",
                    onClick = if (isLive) onOpenDiagnostics else null,
                )
                // Root's crontab (#23): read when the screen opens, like Services. The demo opens
                // its page too, with the demo router's jobs.
                val jobs = cron?.state?.jobs
                SystemRow(
                    WrtIcons.Clock, "Schedules",
                    when {
                        !isLive -> "nightly reboot · Wi-Fi off at night"
                        jobs != null -> "${jobs.count { it.enabled }} job${if (jobs.count { it.enabled } == 1) "" else "s"} on · " +
                            if (cron.state?.running == true) "cron running" else "cron not running"
                        else -> "reboot · Wi-Fi off · /etc/crontabs/root"
                    },
                    onClick = onOpenSchedules,
                )
                // Every change the app applied here (#25). On this phone, so the demo opens it too.
                SystemRow(
                    WrtIcons.Rules, "Change journal",
                    when (journalCount) {
                        null -> "every change applied · on this phone"
                        0 -> "nothing applied from this phone yet"
                        else -> "$journalCount change${if (journalCount == 1) "" else "s"} · on this phone · secrets masked"
                    },
                    onClick = onOpenJournal,
                )
                // Background alerts (#17). Settings on this phone, so the demo opens it too.
                SystemRow(
                    WrtIcons.Bell, "Alerts",
                    when (alertsOn) {
                        null -> "router down · new device · flash · firmware"
                        0 -> "off · nothing runs in the background"
                        else -> "$alertsOn on · a short check every 15 min"
                    },
                    onClick = onOpenAlerts,
                )
                SystemRow(WrtIcons.LiveLogs, "Live logs", "logread -f · streaming", onClick = onOpenLogs, last = true)
            }
            SectionLabel("ROUTER · APP", tracking = 0.14)
            SystemCard {
                val canRename = isLive && onSetHostname != null
                ValueRow(
                    "Hostname · uptime",
                    if (canRename) "The router's own name — tap to change it" else null,
                    if (isLive) {
                        listOfNotNull(
                            board?.hostname?.ifBlank { null } ?: routerName,
                            live!!.uptimeLabel.takeIf { it != "—" },
                        ).joinToString(" · ")
                    } else "home.gw · IST",
                    onClick = if (canRename) { { editingHostname = true } } else null,
                )
                TimeRow(time, isLive, onOpenTime)
                ValueRow(
                    "Country / regulatory domain",
                    "Sets which Wi-Fi channels & TX power are legal",
                    if (isLive) {
                        country?.ifBlank { null }?.let { "$it · ${Regulatory.nameOf(it).resolve()}" } ?: "unset"
                    } else "IN · India",
                    onClick = if (isLive) onOpenCountry else null,
                )
                ThemeRow(theme, onTheme)
                Divider()
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Biometric lock", style = sans(13f, 600))
                        if (isLive) {
                            Text(
                                "Screen lock gates saved credentials on launch",
                                style = sans(10.5f, 400, Wrt.TextDim),
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                    val on = biometricEnabled ?: biometricDemo
                    WToggle(on) {
                        if (biometricEnabled != null) onBiometricToggle(!on) else biometricDemo = !on
                    }
                }
                Divider()
                ValueRow(
                    "SSH keys", null,
                    when (sshKeyInstalled) {
                        true -> "app key in use"
                        false -> "none — using password"
                        null -> "1 installed"
                    },
                    onClick = if (isLive) onOpenSshKeys else null,
                )
                // Read from the router on connect, like the Dashboard's nudge: what root's entry
                // says, not what the app happened to sign in with.
                val rootPw = if (isLive) rootPassword else RootPasswordStatus.SET
                ValueRow(
                    "Root password",
                    if (isLive) "Set or change it · passwd root" else null,
                    when (rootPw) {
                        RootPasswordStatus.BLANK -> "not set"
                        RootPasswordStatus.SET -> "set"
                        RootPasswordStatus.LOCKED -> "locked"
                        RootPasswordStatus.UNKNOWN -> "unknown"
                        null -> "…"
                    },
                    valueColor = if (rootPw == RootPasswordStatus.BLANK) Wrt.Amber else Wrt.TextTertiary,
                    onClick = if (isLive) onOpenRootPassword else null,
                )
                // For anyone who wants to rate on their own time, not just when the one-time
                // card on the Dashboard comes round. Needs no router either.
                if (onRate != null) {
                    ValueRow("Rate WrtPulse", "Opens the Google Play listing", "Google Play", onClick = onRate)
                }
                // The app's own version and what it is built from. Needs no router, so it is
                // never gated on isLive.
                ValueRow(
                    "About WrtPulse", "Version, links, open-source libraries",
                    "v${BuildConfig.VERSION_NAME}",
                    last = true,
                    onClick = onOpenAbout,
                )
            }
            if (editingHostname && onSetHostname != null) {
                HostnameDialog(
                    current = board?.hostname.orEmpty(),
                    onDismiss = { editingHostname = false },
                    onSave = onSetHostname,
                    onSaved = { editingHostname = false },
                )
            }
            SectionLabel("DANGER ZONE", color = Wrt.Red, tracking = 0.14)
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.Red.copy(alpha = 0.4f), RoundedCornerShape(13.dp))
                    .background(Wrt.Red.copy(alpha = 0.04f), RoundedCornerShape(13.dp))
                    .padding(horizontal = 14.dp, vertical = 2.dp)
            ) {
                // Firmware has its own row under Maintenance above; a second door to the same
                // wizard down here was a duplicate, and a red one at that.
                DangerRow(
                    WrtIcons.Warning, "Factory reset",
                    "Erases all settings · firstboot -y && reboot",
                    last = true,
                    onClick = if (isLive) onOpenReset else null,
                )
            }
        }
    }
}

@Composable
private fun SystemCard(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 2.dp)
    ) { content() }
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))
}

@Composable
private fun SystemRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    subColor: Color = Wrt.TextDim,
    sub: (@Composable () -> Unit)? = null,
    extra: (@Composable () -> Unit)? = null,
    last: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = Wrt.TextTertiary)
        Column(Modifier.weight(1f)) {
            Text(title, style = sans(13f, 600))
            if (sub != null) sub()
            else if (subtitle != null) Text(subtitle, style = sans(10.5f, 400, subColor), modifier = Modifier.padding(top = 2.dp))
        }
        extra?.invoke()
        Icon(WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.TextDim)
    }
    if (!last) Divider()
}

/**
 * The router's zone and clock, from System › Time's read. Amber when the zone is not this
 * phone's or the clock is off — the two things that move every schedule on the router.
 */
@Composable
private fun TimeRow(store: TimeStore?, isLive: Boolean, onOpen: () -> Unit) {
    val t = store?.time
    val mismatch = store?.mismatch() ?: ZoneMismatch.NONE
    val off = t?.agreement as? ClockAgreement.Off
    ValueRow(
        "Time · timezone",
        when {
            !isLive -> null
            t == null -> "Router clock, timezone and NTP"
            mismatch == ZoneMismatch.OFFSET -> "Local time ${TimeText.span((store?.apartSec() ?: 0).toLong())} off this phone's"
            mismatch == ZoneMismatch.RULES -> "Daylight saving differs from this phone's"
            off != null -> "Clock ${TimeCheck.offText(off.sec)}"
            else -> "Router clock, timezone and NTP"
        },
        when {
            !isLive -> "Asia/Kolkata"
            t == null -> "…"
            // The zone the clock follows, which a saved zone never reloaded is not.
            else -> t.zone.followedName
        },
        valueColor = if (mismatch != ZoneMismatch.NONE || off != null) Wrt.Amber else Wrt.TextTertiary,
        onClick = if (isLive && store != null) onOpen else null,
    )
}

/**
 * A hostname as typed → as the kernel will take it: letters, digits and dashes, runs of
 * anything else folded to one dash, at most 63 characters, and null when nothing is left.
 * The same rule a mesh node's name goes through, without that one's stand-in for empty.
 */
internal fun routerHostname(input: String): String? =
    input.trim().replace(Regex("[^A-Za-z0-9-]+"), "-").trim('-').take(63).trim('-').ifEmpty { null }

/**
 * Renames the router itself. This is not the name on the router list — that one is the
 * app's and is edited there — but what the router calls itself, which its DHCP and DNS
 * neighbours see. Shows what will actually be written when the typed name needs cleaning.
 */
@Composable
private fun HostnameDialog(
    current: String,
    onDismiss: () -> Unit,
    onSave: suspend (String) -> String?,
    onSaved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var text by remember(current) { mutableStateOf(current) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val chosen = routerHostname(text)
    val changed = chosen != null && chosen != current
    Dialog(onDismissRequest = { if (!saving) onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text("Change hostname", style = sans(15f, 650))
            Text(
                "What the router calls itself, and what DHCP and DNS on your network see. " +
                    "The name on this app's router list is separate.",
                style = sans(11.5f, 400, Wrt.TextDim, lineHeight = 17.sp),
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(14.dp))
            SectionLabel("HOSTNAME")
            DialogField(text) { text = it; error = null }
            Text(
                when {
                    chosen == null -> "Letters, digits and dashes."
                    chosen != text.trim() -> "Will be saved as $chosen."
                    !changed -> "That is its name now."
                    else -> "Applies at once; no reboot."
                },
                style = mono(10f, 500, if (chosen == null) Wrt.Red else Wrt.TextDim),
                modifier = Modifier.padding(top = 6.dp),
            )
            error?.let {
                Text(it, style = sans(11.5f, 500, Wrt.Red, lineHeight = 17.sp), modifier = Modifier.padding(top = 10.dp))
            }
            Spacer(Modifier.height(16.dp))
            if (changed && !saving) {
                PrimaryButton("Save") {
                    scope.launch {
                        saving = true
                        val why = onSave(chosen!!)
                        saving = false
                        if (why == null) onSaved() else error = why
                    }
                }
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .background(Wrt.BgDeep, RoundedCornerShape(12.dp))
                        .border(1.dp, Wrt.BorderInput, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (saving) "Saving…" else "Save", style = sans(13.5f, 600, Wrt.TextDim))
                }
            }
            Spacer(Modifier.height(6.dp))
            GhostButton("Cancel", onClick = onDismiss)
        }
    }
}

/**
 * System / Light / Dark, design 09 screen 2. A tap switches the palette in place: the screen
 * recomposes, nothing restarts, and the terminal stays dark whichever is picked.
 */
@Composable
private fun ThemeRow(choice: ThemeChoice, onChoice: (ThemeChoice) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text("Theme", style = sans(13f, 600))
        Text(
            when (choice) {
                ThemeChoice.System -> "Follows the phone. The terminal stays dark."
                ThemeChoice.Light -> "Always light. The terminal stays dark."
                ThemeChoice.Dark -> "Always dark, whatever the phone is set to."
            },
            style = sans(10.5f, 400, Wrt.TextDim),
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(Modifier.fillMaxWidth().padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            ThemeChoice.entries.forEach { c ->
                val selected = c == choice
                Box(
                    Modifier
                        .weight(1f)
                        .height(32.dp)
                        .background(if (selected) Wrt.Accent else Color.Transparent, RoundedCornerShape(9.dp))
                        .border(1.dp, if (selected) Color.Transparent else Wrt.BorderInput, RoundedCornerShape(9.dp))
                        .clickable { if (!selected) onChoice(c) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(c.label, style = mono(9.5f, if (selected) 600 else 500, if (selected) Wrt.OnAccent else Wrt.TextDim))
                }
            }
        }
    }
}

@Composable
private fun ValueRow(
    title: String,
    subtitle: String?,
    value: String,
    valueColor: Color = Wrt.TextTertiary,
    last: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = sans(13f, 600))
            if (subtitle != null) Text(subtitle, style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp))
        }
        Text(value, style = mono(10.5f, 500, valueColor))
        Icon(WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.TextDim)
    }
    if (!last) Divider()
}

@Composable
private fun DangerRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    last: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = Wrt.Red)
        Column(Modifier.weight(1f)) {
            Text(title, style = sans(13f, 600, Wrt.Red))
            Text(subtitle, style = sans(10.5f, 400, Wrt.DangerSub), modifier = Modifier.padding(top = 2.dp))
        }
        Icon(WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.DangerSub)
    }
}
