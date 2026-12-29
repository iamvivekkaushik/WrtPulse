package com.vivekkaushik.wrtpulse.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.lifecycleScope
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.WorkAlertScheduler
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.net.WrtRuntime
import com.vivekkaushik.wrtpulse.ops.Alerts
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.LogoRow
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.SetupPanes
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.LocalWindowLayout
import com.vivekkaushik.wrtpulse.ui.theme.ThemePrefs
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import com.vivekkaushik.wrtpulse.ui.theme.WrtPulseTheme
import com.vivekkaushik.wrtpulse.ui.theme.WrtTheme
import com.vivekkaushik.wrtpulse.ui.theme.isNightMode
import kotlinx.coroutines.launch

/**
 * Placing the home-screen widget (#22), or changing its router later (long-press › reconfigure
 * on Android 12+). It lists the saved routers by name, says what the widget will do in the
 * background, and saves the pick. Nothing here opens a credential or dials a router: the first
 * reading comes from the background check it queues.
 *
 * The launcher drops the widget unless this answers RESULT_OK, so leaving with Back cancels
 * the placement.
 */
class WidgetConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = WrtWidgetReceiver.idOf(intent)
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        WrtTheme.choice = ThemePrefs.load(getSharedPreferences("wrtpulse", MODE_PRIVATE)) // i18n-keep: the app's preferences file name
        WrtTheme.systemDark = isNightMode(resources.configuration.uiMode)
        val bars = if (WrtTheme.isDark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        val current = WidgetStore.of(this).router(widgetId)
        setContent {
            WrtPulseTheme {
                var routers by remember { mutableStateOf<List<RouterEntity>?>(null) }
                LaunchedEffect(Unit) {
                    WrtRuntime.init(applicationContext)
                    routers = runCatching { WrtRuntime.db.routers().list() }.getOrDefault(emptyList())
                }
                RouterPicker(
                    routers, current,
                    title = stringResource(R.string.widget_config_title),
                    intro = stringResource(R.string.widget_config_intro),
                    none = stringResource(R.string.widget_config_none),
                    section = stringResource(R.string.widget_config_section),
                    cost = pluralStringResource(R.plurals.widget_config_cost, Alerts.PERIOD_MIN.toInt(), Alerts.PERIOD_MIN.toInt()),
                    save = stringResource(if (current == null) R.string.widget_config_add else R.string.widget_config_change),
                    onCancel = { finish() }, onPick = { pick(widgetId, it) },
                )
            }
        }
    }

    private fun pick(widgetId: Int, row: RouterEntity) {
        val app = applicationContext
        WidgetStore.of(app).setRouter(widgetId, row.identity)
        // The widget now needs the background check, alerts or not; and a first reading now.
        WorkAlertScheduler.sync(app)
        WidgetStore.of(app).setTapped(row.identity, System.currentTimeMillis())
        WorkAlertScheduler(app).refreshNow(row.identity)
        lifecycleScope.launch {
            runCatching {
                val glanceId = GlanceAppWidgetManager(app).getGlanceIdBy(widgetId)
                WrtWidget().update(app, glanceId)
            }
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
            finish()
        }
    }
}

/** The saved routers to pick one from, for the widget and the Guest Wi-Fi tile (#31). */
@Composable
internal fun RouterPicker(
    routers: List<RouterEntity>?, current: String?,
    title: String, intro: String, none: String, section: String, cost: String, save: String,
    onCancel: () -> Unit, onPick: (RouterEntity) -> Unit,
) {
    var chosen by remember(routers) {
        mutableStateOf(routers?.firstOrNull { it.identity == current } ?: routers?.firstOrNull())
    }
    val twoPanes = LocalWindowLayout.current.twoPanes
    val heading = @Composable {
        Text(title, style = sans(20f, 650))
        Text(
            intro,
            style = sans(13f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
        )
    }
    val note = @Composable {
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp)
                .border(1.dp, Wrt.Amber.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
                .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(13.dp))
                .padding(horizontal = 13.dp, vertical = 12.dp),
        ) {
            Text(
                cost,
                style = sans(12f, 400, Wrt.AmberText, lineHeight = 17.sp),
            )
        }
    }
    val choice = @Composable {
        when {
            routers == null -> Unit
            routers.isEmpty() -> {
                Text(
                    none,
                    style = sans(13.5f, 500, Wrt.AmberText, lineHeight = 19.sp),
                    modifier = Modifier.padding(top = 8.dp),
                )
                Spacer(Modifier.height(8.dp))
                GhostButton(stringResource(R.string.common_close), onClick = onCancel)
            }
            else -> {
                SectionLabel(section, modifier = Modifier.padding(top = 8.dp))
                routers.forEach { r ->
                    val on = r.identity == chosen?.identity
                    Row(
                        Modifier.fillMaxWidth()
                            .border(1.dp, if (on) Wrt.AccentInk else Wrt.BorderCard, RoundedCornerShape(12.dp))
                            .background(Wrt.BgCard, RoundedCornerShape(12.dp))
                            .clickable { chosen = r }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StatusDot(if (on) Wrt.Accent else Wrt.DotOff, size = 9.dp)
                        Column(Modifier.weight(1f)) {
                            Text(r.name, style = sans(14.5f, 600))
                            Text("${r.username}@${r.host}", style = mono(11f, 500, Wrt.TextDim))
                        }
                    }
                }
                if (twoPanes) {
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GhostButton(stringResource(R.string.common_cancel), Modifier.width(IntrinsicSize.Max).height(48.dp), onClick = onCancel)
                        PrimaryButton(save, enabled = chosen != null) { chosen?.let(onPick) }
                    }
                } else {
                    note()
                    Spacer(Modifier.size(4.dp))
                    PrimaryButton(save, enabled = chosen != null) { chosen?.let(onPick) }
                    GhostButton(stringResource(R.string.common_cancel), onClick = onCancel)
                }
            }
        }
    }
    val spaced = Arrangement.spacedBy(10.dp)
    if (twoPanes) SetupPanes(
        top = { LogoRow() },
        left = {
            Column(verticalArrangement = spaced) {
                heading()
                if (!routers.isNullOrEmpty()) note()
            }
        },
        right = { Column(verticalArrangement = spaced) { choice() } },
    ) else Column(
        Modifier.fillMaxSize().background(Wrt.BgScreen).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = spaced,
    ) {
        heading()
        choice()
    }
}
