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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vivekkaushik.wrtpulse.BuildConfig
import com.vivekkaushik.wrtpulse.R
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
import com.vivekkaushik.wrtpulse.text.UiText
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
    onSetHostname: (suspend (String) -> UiText?)? = null,
    selected: Int? = null,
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
            SectionLabel(stringResource(R.string.system_section_maintenance), tracking = 0.14)
            SystemCard {
                // The row reads a directory listing, not the router: "last backup" means the
                // newest archive from this router that is on THIS phone.
                val lastBackup = backups?.lastBackup
                SystemRow(
                    WrtIcons.Backup, stringResource(R.string.backup_title),
                    when {
                        !isLive -> stringResource(R.string.system_backup_last, pluralStringResource(R.plurals.common_age_d, 6, 6))
                        lastBackup != null -> stringResource(R.string.system_backup_last, BackupStore.ageLabel(lastBackup.createdEpoch).resolve())
                        else -> stringResource(R.string.system_backup_none)
                    },
                    onClick = if (isLive) onOpenBackup else null,
                    selected = selected == R.string.backup_title,
                )
                if (isLive) {
                    SystemRow(
                        WrtIcons.Firmware, stringResource(R.string.system_row_firmware),
                        board?.summary?.ifBlank { null } ?: "—",
                        onClick = onOpenFirmware,
                        selected = selected == R.string.system_row_firmware,
                    )
                } else {
                    SystemRow(
                        WrtIcons.Firmware, stringResource(R.string.firmware_title),
                        stringResource(R.string.system_firmware_available, "23.05.3", "23.05.4"),
                        subColor = Wrt.Amber,
                        extra = { Box(Modifier.size(6.dp).background(Wrt.Amber, CircleShape)) },
                    )
                }
                // Like Packages below, the counts only appear once the screen has been
                // opened — listing services walks every file in /etc/init.d, and the System
                // screen shouldn't pay for that on the way past.
                val stalled = services?.failedCount ?: 0
                SystemRow(
                    WrtIcons.Services, stringResource(R.string.services_title),
                    when {
                        !isLive -> stringResource(
                            R.string.common_list_dot,
                            pluralStringResource(R.plurals.services_count_running, 31, 31),
                            pluralStringResource(R.plurals.services_count_stopped, 2, 2),
                        )
                        services?.loaded == true -> {
                            val counts = stringResource(
                                R.string.common_list_dot,
                                pluralStringResource(R.plurals.services_count_running, services.runningCount, services.runningCount),
                                pluralStringResource(R.plurals.services_count_stopped, services.stoppedCount, services.stoppedCount),
                            )
                            if (stalled > 0) {
                                stringResource(R.string.common_list_dot, counts, pluralStringResource(R.plurals.system_services_not_up, stalled, stalled))
                            } else counts
                        }
                        else -> "/etc/init.d · procd" // i18n-keep: a path and OpenWrt's init system
                    },
                    subColor = if (stalled > 0) Wrt.Amber else Wrt.TextDim,
                    onClick = if (isLive) onOpenServices else null,
                    selected = selected == R.string.services_title,
                    extra = if (stalled > 0) {
                        { Box(Modifier.size(6.dp).background(Wrt.Amber, CircleShape)) }
                    } else null,
                )
                // Read when opened, like Services: the LED list is a sysfs walk plus the
                // device tree, and the watch's colours only change when somebody changes them.
                val watch = leds?.watch
                SystemRow(
                    WrtIcons.Leds, stringResource(R.string.system_row_leds),
                    when {
                        !isLive -> stringResource(
                            R.string.common_list_dot,
                            pluralStringResource(R.plurals.system_leds_count, 3, 3),
                            stringResource(R.string.system_leds_watch_on),
                        )
                        leds?.loaded == true -> stringResource(
                            R.string.common_list_dot,
                            pluralStringResource(R.plurals.system_leds_count, leds.leds.size, leds.leds.size),
                            stringResource(
                                when {
                                    watch?.installed != true -> R.string.system_leds_watch_none
                                    watch.running -> R.string.system_leds_watch_on
                                    else -> R.string.system_leds_watch_stopped
                                }
                            ),
                        )
                        else -> stringResource(R.string.system_leds_idle)
                    },
                    subColor = if (isLive && watch?.installed == true && !watch.running) Wrt.Amber else Wrt.TextDim,
                    onClick = if (isLive) onOpenLeds else null,
                    selected = selected == R.string.system_row_leds,
                )
                val updates = packages?.upgrades?.size ?: 0
                SystemRow(
                    WrtIcons.Packages, stringResource(R.string.system_row_packages), null,
                    onClick = if (isLive) onOpenPackages else null,
                    selected = selected == R.string.system_row_packages,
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
                                    if (isLive) (live!!.flashFree?.resolve() ?: "—") else stringResource(R.string.system_packages_free, "38.2 MB"), // i18n-keep: a size, the unit's symbol
                                    packages?.installed?.size?.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.system_packages_installed, it, it) },
                                    updates.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.system_packages_updates, it, it) },
                                ).joinToString(" · "),
                                style = mono(10f, 500, if (updates > 0) Wrt.Amber else Wrt.TextDim),
                            )
                        }
                    },
                )
                SystemRow(
                    WrtIcons.Diagnostics, stringResource(R.string.system_row_diagnostics), stringResource(R.string.system_diagnostics_sub),
                    onClick = if (isLive) onOpenDiagnostics else null,
                    selected = selected == R.string.system_row_diagnostics,
                )
                // Root's crontab (#23): read when the screen opens, like Services. The demo opens
                // its page too, with the demo router's jobs.
                val jobs = cron?.state?.jobs
                SystemRow(
                    WrtIcons.Clock, stringResource(R.string.system_row_schedules),
                    when {
                        !isLive -> stringResource(R.string.system_schedules_demo)
                        jobs != null -> {
                            val on = jobs.count { it.enabled }
                            stringResource(
                                R.string.common_list_dot,
                                pluralStringResource(R.plurals.system_schedules_jobs_on, on, on),
                                stringResource(if (cron.state?.running == true) R.string.system_schedules_cron_running else R.string.system_schedules_cron_stopped),
                            )
                        }
                        else -> stringResource(R.string.system_schedules_idle)
                    },
                    onClick = onOpenSchedules,
                    selected = selected == R.string.system_row_schedules,
                )
                // Every change the app applied here (#25). On this phone, so the demo opens it too.
                SystemRow(
                    WrtIcons.Rules, stringResource(R.string.system_row_journal),
                    when (journalCount) {
                        null -> stringResource(R.string.system_journal_idle)
                        0 -> stringResource(R.string.system_journal_empty)
                        else -> pluralStringResource(R.plurals.system_journal_count, journalCount, journalCount)
                    },
                    onClick = onOpenJournal,
                    selected = selected == R.string.system_row_journal,
                )
                // Background alerts (#17). Settings on this phone, so the demo opens it too.
                SystemRow(
                    WrtIcons.Bell, stringResource(R.string.system_row_alerts),
                    when (alertsOn) {
                        null -> stringResource(R.string.system_alerts_idle)
                        0 -> stringResource(R.string.system_alerts_off)
                        else -> pluralStringResource(R.plurals.system_alerts_on, alertsOn, alertsOn)
                    },
                    onClick = onOpenAlerts,
                    selected = selected == R.string.system_row_alerts,
                )
                SystemRow(
                    WrtIcons.LiveLogs, stringResource(R.string.system_row_logs),
                    stringResource(R.string.common_list_dot, "logread -f", stringResource(R.string.system_logs_streaming)), // i18n-keep: the command
                    onClick = onOpenLogs, last = true,
                    selected = selected == R.string.system_row_logs,
                )
            }
            SectionLabel(stringResource(R.string.system_section_router_app), tracking = 0.14)
            SystemCard {
                val canRename = isLive && onSetHostname != null
                ValueRow(
                    stringResource(R.string.system_row_hostname),
                    if (canRename) stringResource(R.string.system_hostname_sub) else null,
                    if (isLive) {
                        listOfNotNull(
                            board?.hostname?.ifBlank { null } ?: routerName,
                            live!!.uptimeLabel.takeIf { it != "—" },
                        ).joinToString(" · ")
                    } else "home.gw · IST", // i18n-keep: the demo router's hostname and zone
                    onClick = if (canRename) { { editingHostname = true } } else null,
                )
                TimeRow(time, isLive, onOpenTime, selected = selected == R.string.system_row_time)
                ValueRow(
                    stringResource(R.string.system_row_country),
                    stringResource(R.string.system_country_sub),
                    (if (isLive) country?.ifBlank { null } else "IN") // i18n-keep: the demo router's country code
                        ?.let { stringResource(R.string.common_list_dot, it, Regulatory.nameOf(it).resolve()) }
                        ?: stringResource(R.string.system_country_unset),
                    onClick = if (isLive) onOpenCountry else null,
                    selected = selected == R.string.system_row_country,
                )
                ThemeRow(theme, onTheme)
                Divider()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.system_biometric), style = sans(13f, 600))
                        if (isLive) {
                            Text(
                                stringResource(R.string.system_biometric_sub),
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
                    stringResource(R.string.system_row_ssh_keys), null,
                    when (sshKeyInstalled) {
                        true -> stringResource(R.string.system_ssh_keys_app)
                        false -> stringResource(R.string.system_ssh_keys_none)
                        null -> pluralStringResource(R.plurals.system_ssh_keys_installed, 1, 1)
                    },
                    onClick = if (isLive) onOpenSshKeys else null,
                    selected = selected == R.string.system_row_ssh_keys,
                )
                // Read from the router on connect, like the Dashboard's nudge: what root's entry
                // says, not what the app happened to sign in with.
                val rootPw = if (isLive) rootPassword else RootPasswordStatus.SET
                ValueRow(
                    stringResource(R.string.system_row_root_password),
                    if (isLive) stringResource(R.string.common_list_dot, stringResource(R.string.system_root_password_sub), "passwd root") else null, // i18n-keep: the command
                    when (rootPw) {
                        RootPasswordStatus.BLANK -> stringResource(R.string.system_root_password_blank)
                        RootPasswordStatus.SET -> stringResource(R.string.system_root_password_set)
                        RootPasswordStatus.LOCKED -> stringResource(R.string.system_root_password_locked)
                        RootPasswordStatus.UNKNOWN -> stringResource(R.string.system_root_password_unknown)
                        null -> "…"
                    },
                    valueColor = if (rootPw == RootPasswordStatus.BLANK) Wrt.Amber else Wrt.TextTertiary,
                    onClick = if (isLive) onOpenRootPassword else null,
                    selected = selected == R.string.system_row_root_password,
                )
                // For anyone who wants to rate on their own time, not just when the one-time
                // card on the Dashboard comes round. Needs no router either.
                if (onRate != null) {
                    ValueRow(
                        stringResource(R.string.system_row_rate), stringResource(R.string.system_rate_sub),
                        "Google Play", // i18n-keep: the store's name
                        onClick = onRate,
                    )
                }
                // The app's own version and what it is built from. Needs no router, so it is
                // never gated on isLive.
                ValueRow(
                    stringResource(R.string.system_row_about), stringResource(R.string.system_about_sub),
                    stringResource(R.string.system_about_version, BuildConfig.VERSION_NAME),
                    last = true,
                    onClick = onOpenAbout,
                    selected = selected == R.string.system_row_about,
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
            SectionLabel(stringResource(R.string.system_section_danger), color = Wrt.Red, tracking = 0.14)
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Wrt.Red.copy(alpha = 0.04f), RoundedCornerShape(13.dp))
                    .border(1.dp, Wrt.Red.copy(alpha = 0.4f), RoundedCornerShape(13.dp))
                    .padding(1.dp)
                    .clip(RoundedCornerShape(12.dp))
            ) {
                // Firmware has its own row under Maintenance above; a second door to the same
                // wizard down here was a duplicate, and a red one at that.
                DangerRow(
                    WrtIcons.Warning, stringResource(R.string.system_row_reset),
                    stringResource(R.string.common_list_dot, stringResource(R.string.system_reset_sub), "firstboot -y && reboot"), // i18n-keep: the command
                    last = true,
                    onClick = if (isLive) onOpenReset else null,
                    selected = selected == R.string.system_row_reset,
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
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .padding(1.dp)
            .clip(RoundedCornerShape(12.dp))
    ) { content() }
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Wrt.BorderHair))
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
    selected: Boolean = false,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (selected) it.background(Wrt.Accent.copy(alpha = 0.1f)) else it }
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = if (selected) Wrt.AccentInk else Wrt.TextTertiary)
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
private fun TimeRow(store: TimeStore?, isLive: Boolean, onOpen: () -> Unit, selected: Boolean = false) {
    val t = store?.time
    val mismatch = store?.mismatch() ?: ZoneMismatch.NONE
    val off = t?.agreement as? ClockAgreement.Off
    ValueRow(
        stringResource(R.string.system_row_time),
        when {
            !isLive -> null
            t == null -> stringResource(R.string.system_time_sub)
            mismatch == ZoneMismatch.OFFSET -> stringResource(R.string.system_time_offset, TimeText.span((store?.apartSec() ?: 0).toLong()).resolve())
            mismatch == ZoneMismatch.RULES -> stringResource(R.string.system_time_rules)
            off != null -> stringResource(R.string.system_time_clock_off, TimeCheck.offText(off.sec).resolve())
            else -> stringResource(R.string.system_time_sub)
        },
        when {
            !isLive -> "Asia/Kolkata" // i18n-keep: the demo router's zone name
            t == null -> "…"
            // The zone the clock follows, which a saved zone never reloaded is not.
            else -> t.zone.followedName
        },
        valueColor = if (mismatch != ZoneMismatch.NONE || off != null) Wrt.Amber else Wrt.TextTertiary,
        onClick = if (isLive && store != null) onOpen else null,
        selected = selected,
    )
}

/**
 * A hostname as typed → as the kernel will take it: letters, digits and dashes, runs of
 * anything else folded to one dash, at most 63 characters, and null when nothing is left.
 * The same rule a mesh node's name goes through, without that one's stand-in for empty.
 */
internal fun routerHostname(input: String): String? =
    input.trim().replace(Regex("[^A-Za-z0-9-]+"), "-").trim('-').take(63).trim('-').ifEmpty { null } // i18n-keep: a regex

/**
 * Renames the router itself. This is not the name on the router list — that one is the
 * app's and is edited there — but what the router calls itself, which its DHCP and DNS
 * neighbours see. Shows what will actually be written when the typed name needs cleaning.
 */
@Composable
private fun HostnameDialog(
    current: String,
    onDismiss: () -> Unit,
    onSave: suspend (String) -> UiText?,
    onSaved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var text by remember(current) { mutableStateOf(current) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<UiText?>(null) }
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
            Text(stringResource(R.string.system_hostname_title), style = sans(15f, 650))
            Text(
                stringResource(R.string.system_hostname_body),
                style = sans(11.5f, 400, Wrt.TextDim, lineHeight = 17.sp),
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(14.dp))
            SectionLabel(stringResource(R.string.system_hostname_label))
            DialogField(text) { text = it; error = null }
            Text(
                when {
                    chosen == null -> stringResource(R.string.system_hostname_rule)
                    chosen != text.trim() -> stringResource(R.string.system_hostname_saved_as, chosen)
                    !changed -> stringResource(R.string.system_hostname_unchanged)
                    else -> stringResource(R.string.system_hostname_applies)
                },
                style = mono(10f, 500, if (chosen == null) Wrt.Red else Wrt.TextDim),
                modifier = Modifier.padding(top = 6.dp),
            )
            error?.let {
                Text(it.resolve(), style = sans(11.5f, 500, Wrt.Red, lineHeight = 17.sp), modifier = Modifier.padding(top = 10.dp))
            }
            Spacer(Modifier.height(16.dp))
            if (changed && !saving) {
                PrimaryButton(stringResource(R.string.common_save)) {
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
                    Text(stringResource(if (saving) R.string.common_saving else R.string.common_save), style = sans(13.5f, 600, Wrt.TextDim))
                }
            }
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.common_cancel), onClick = onDismiss)
        }
    }
}

/**
 * System / Light / Dark, design 09 screen 2. A tap switches the palette in place: the screen
 * recomposes, nothing restarts, and the terminal stays dark whichever is picked.
 */
@Composable
private fun ThemeRow(choice: ThemeChoice, onChoice: (ThemeChoice) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.system_theme), style = sans(13f, 600))
        Text(
            stringResource(
                when (choice) {
                    ThemeChoice.System -> R.string.system_theme_system
                    ThemeChoice.Light -> R.string.system_theme_light
                    ThemeChoice.Dark -> R.string.system_theme_dark
                }
            ),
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
                    Text(stringResource(c.label), style = mono(9.5f, if (selected) 600 else 500, if (selected) Wrt.OnAccent else Wrt.TextDim))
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
    selected: Boolean = false,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (selected) it.background(Wrt.Accent.copy(alpha = 0.1f)) else it }
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 10.dp),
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
    selected: Boolean = false,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (selected) it.background(Wrt.Red.copy(alpha = 0.1f)) else it }
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 11.dp),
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
