package com.vivekkaushik.wrtpulse.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.AlertNotifier
import com.vivekkaushik.wrtpulse.ops.AlertKind
import com.vivekkaushik.wrtpulse.ops.AlertSettings
import com.vivekkaushik.wrtpulse.ops.AlertState
import com.vivekkaushik.wrtpulse.ops.Alerts
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.NetView
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.WToggle
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * System › Alerts (#17): what the background check watches on this router, where it may check
 * from, the last check, and Android's notification permission. The cost comes first: a short
 * SSH session every 15 minutes; with every alert off, nothing runs.
 *
 * [owut] true offers the firmware alert, false hides it (no owut on this router), null while
 * that is being asked. [net] is the home check's view of the phone's networks right now; null
 * in the demo. [demo] keeps the toggles on screen only.
 */
@Composable
fun AlertsScreen(
    routerName: String,
    routerHost: String,
    settings: AlertSettings,
    onSettings: (AlertSettings) -> Unit,
    owut: Boolean?,
    state: AlertState?,
    net: NetView?,
    latencyMs: Int,
    demo: Boolean,
    onBack: (() -> Unit)?,
    /** Runs one check now, outside the 15-minute period. */
    onCheckNow: () -> Unit = {},
) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(demo || AlertNotifier.allowed(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = demo || AlertNotifier.allowed(context) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = AlertNotifier.allowed(context)
    }
    var showCommand by remember { mutableStateOf(false) }

    // The permission is asked for here, in context: when an alert is switched on, not at launch.
    fun change(next: AlertSettings) {
        val turningOn = next.enabled.size > settings.enabled.size
        onSettings(next)
        if (turningOn && !demo && !allowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        FormTopBar(stringResource(R.string.alerts_title), onBack) {
            Text(
                stringResource(R.string.common_latency_ms, latencyMs),
                style = mono(10.5f, 500, Wrt.TextTertiary),
                modifier = Modifier
                    .border(1.dp, Wrt.BorderCard, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Wrt.Amber.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
                    .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(13.dp))
                    .padding(horizontal = 13.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(WrtIcons.Info, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Wrt.Amber)
                Text(
                    pluralStringResource(R.plurals.alerts_cost, Alerts.PERIOD_MIN.toInt(), Alerts.PERIOD_MIN.toInt(), routerName),
                    style = sans(12f, 400, Wrt.AmberText, lineHeight = 17.sp),
                    modifier = Modifier.weight(1f),
                )
            }

            // Firmware shows where owut is, and stays while it is on so it can still be turned off.
            val firmwareRow = Alerts.firmwareOffered(settings, owut)
            SectionLabel(stringResource(R.string.alerts_section_router, routerName.uppercase()), tracking = 0.14, modifier = Modifier.padding(top = 6.dp))
            AlertCard {
                ToggleRow(
                    stringResource(R.string.alerts_offline_title), stringResource(R.string.alerts_offline_sub),
                    AlertKind.Offline in settings.enabled,
                ) { change(settings.with(AlertKind.Offline, it)) }
                ToggleRow(
                    stringResource(R.string.alerts_new_device_title), stringResource(R.string.alerts_new_device_sub, routerName),
                    AlertKind.NewDevice in settings.enabled,
                ) { change(settings.with(AlertKind.NewDevice, it)) }
                ToggleRow(
                    stringResource(R.string.alerts_flash_title), stringResource(R.string.alerts_flash_sub),
                    AlertKind.Flash in settings.enabled,
                    value = stringResource(R.string.alerts_flash_pct, settings.flashPct),
                    onValue = {
                        val steps = AlertSettings.FLASH_STEPS
                        val next = steps.getOrNull(steps.indexOf(settings.flashPct) + 1) ?: steps.first()
                        change(settings.copy(flashPct = next))
                    },
                    last = !firmwareRow,
                ) { change(settings.with(AlertKind.Flash, it)) }
                // Hidden where owut is not installed: there is nothing on the router to ask.
                if (firmwareRow) {
                    ToggleRow(
                        stringResource(R.string.alerts_firmware_title), stringResource(R.string.alerts_firmware_sub),
                        AlertKind.Firmware in settings.enabled,
                        last = true,
                    ) { change(settings.with(AlertKind.Firmware, it)) }
                }
            }
            when (owut) {
                null -> Note(stringResource(R.string.alerts_owut_checking, routerName))
                false -> Note(stringResource(R.string.alerts_owut_none, routerName))
                true -> {}
            }

            SectionLabel(stringResource(R.string.alerts_section_home), tracking = 0.14, modifier = Modifier.padding(top = 6.dp))
            AlertCard {
                val homeKeys = state?.homeKeys.orEmpty()
                val (homeSub, home) = when {
                    net == null -> stringResource(R.string.alerts_home_here, routerHost) to true
                    !net.onLocalNetwork -> stringResource(R.string.alerts_home_off_wifi) to false
                    net.vpn -> stringResource(R.string.alerts_home_vpn, routerName) to false
                    net.keys.any { it in homeKeys } -> stringResource(R.string.alerts_home_here, routerHost) to true
                    else -> stringResource(R.string.alerts_home_not_seen) to false
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(WrtIcons.Wifi, null, Modifier.size(18.dp), tint = Wrt.TextTertiary)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.alerts_home_title, routerName), style = sans(13f, 600))
                        Text(homeSub, style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp))
                    }
                    if (home && !settings.anyNetwork) Icon(WrtIcons.Check, null, Modifier.size(16.dp), tint = Wrt.AccentInk)
                }
                Hairline()
                ToggleRow(
                    stringResource(R.string.alerts_any_title), stringResource(R.string.alerts_any_sub),
                    settings.anyNetwork,
                    last = true,
                ) { change(settings.copy(anyNetwork = it)) }
            }
            Note(stringResource(R.string.alerts_home_note, routerHost))
            Note(stringResource(R.string.alerts_home_ap_note, routerName))

            AlertCard(Modifier.padding(top = 6.dp)) {
                val last = state?.lastCheckMs
                val next = last?.let { it + Alerts.PERIOD_MIN * 60_000 }
                val line = when {
                    demo -> stringResource(R.string.alerts_last_demo, routerName)
                    last == null && settings.any ->
                        pluralStringResource(R.plurals.alerts_last_none_yet, Alerts.PERIOD_MIN.toInt(), Alerts.PERIOD_MIN.toInt())
                    last == null -> stringResource(R.string.alerts_last_none)
                    else -> listOfNotNull(
                        Alerts.lastLine(state, routerName)?.resolve(),
                        next?.let { stringResource(R.string.alerts_last_next, clock(it)) },
                    ).joinToString(" · ")
                }
                InfoRow(
                    WrtIcons.Clock, stringResource(R.string.alerts_last_title),
                    if (!demo && settings.any) stringResource(R.string.common_list_dot, line, stringResource(R.string.alerts_last_tap)) else line,
                    if (demo) "21:30" else last?.let { clock(it) } ?: "—", // i18n-keep: the demo's clock time
                    onClick = if (!demo && settings.any) onCheckNow else null,
                )

                InfoRow(
                    WrtIcons.Bell, stringResource(R.string.alerts_notifications_title), stringResource(R.string.alerts_notifications_sub),
                    stringResource(if (allowed) R.string.alerts_allowed else R.string.alerts_not_allowed),
                    valueColor = if (allowed) Wrt.Green else Wrt.Amber,
                    last = true,
                    onClick = if (demo) null else {
                        {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                )
            }

            // Rule 1: the exact command the check runs. It only reads, so nothing is journaled.
            AlertCard(Modifier.padding(top = 6.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { showCommand = !showCommand }.padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.alerts_command_title), style = sans(13f, 600))
                        Text(
                            stringResource(R.string.alerts_command_sub),
                            style = sans(10.5f, 400, Wrt.TextDim),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Icon(if (showCommand) WrtIcons.ChevronUp else WrtIcons.ChevronDown, null, Modifier.size(14.dp), tint = Wrt.TextDim)
                }
                if (showCommand) {
                    CommandBox(Commands.ALERT_POLL)
                    if (owut == true) {
                        Text(stringResource(R.string.alerts_command_daily), style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 8.dp))
                        CommandBox(Commands.UPGRADE_CHECK)
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun AlertCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .border(1.dp, Wrt.BorderCard, RoundedCornerShape(13.dp))
            .background(Wrt.BgCard, RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 2.dp)
    ) { content() }
}

@Composable
private fun Hairline() = Box(Modifier.fillMaxWidth().height(1.dp).background(Wrt.BorderHair))

@Composable
private fun Note(text: String) {
    Text(text, style = sans(11f, 400, Wrt.TextDim, lineHeight = 16.sp), modifier = Modifier.padding(horizontal = 2.dp))
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    on: Boolean,
    value: String? = null,
    onValue: (() -> Unit)? = null,
    last: Boolean = false,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = sans(13f, 600))
            Text(subtitle, style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp))
        }
        if (value != null) {
            Text(
                value,
                style = mono(11f, 500, Wrt.TextTertiary),
                modifier = Modifier
                    .let { if (onValue != null) it.clickable(onClick = onValue) else it }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
        WToggle(on) { onToggle(!on) }
    }
    if (!last) Hairline()
}

@Composable
private fun InfoRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color = Wrt.TextTertiary,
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
            Text(subtitle, style = sans(10.5f, 400, Wrt.TextDim), modifier = Modifier.padding(top = 2.dp))
        }
        Text(value, style = mono(10.5f, 500, valueColor))
        if (onClick != null) Icon(WrtIcons.ChevronRight, null, Modifier.size(13.dp), tint = Wrt.TextDim)
    }
    if (!last) Hairline()
}

@Composable
private fun CommandBox(command: String) {
    Text(
        command,
        style = mono(10f, 500, Wrt.TextSecondary, lineHeight = 15.sp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .border(1.dp, Wrt.BorderHair, RoundedCornerShape(9.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(9.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    )
}

private fun clock(epochMs: Long): String =
    DateTimeFormatter.ofPattern("HH:mm") // i18n-keep: a 24-hour clock pattern, not words
        .format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
