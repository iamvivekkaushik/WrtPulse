package com.vivekkaushik.wrtpulse.tile

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.MainActivity
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.net.WrtRuntime
import com.vivekkaushik.wrtpulse.ops.AlertLinks
import com.vivekkaushik.wrtpulse.ops.LinkTarget
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.SectionLabel
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.ThemePrefs
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import com.vivekkaushik.wrtpulse.ui.theme.WrtPulseTheme
import com.vivekkaushik.wrtpulse.ui.theme.WrtTheme
import com.vivekkaushik.wrtpulse.ui.theme.isNightMode

/**
 * Handles both first-time router selection for the Guest Wi-Fi Quick Settings tile (#31) and
 * long-press (`ACTION_QS_TILE_PREFERENCES`): when a router is already chosen, long-press jumps
 * straight to that router's Guest Wi-Fi sheet in [MainActivity]; otherwise it shows the picker.
 */
class GuestTileConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = GuestTileStore.of(this)
        val existing = store.router()
        if (intent?.action == ACTION_QS_TILE_PREFERENCES && existing != null) {
            openGuestSheet(existing)
            finish()
            return
        }
        WrtTheme.choice = ThemePrefs.load(getSharedPreferences("wrtpulse", MODE_PRIVATE)) // i18n-keep: the app's preferences file name
        WrtTheme.systemDark = isNightMode(resources.configuration.uiMode)
        val bars = if (WrtTheme.isDark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            WrtPulseTheme {
                var routers by remember { mutableStateOf<List<RouterEntity>?>(null) }
                LaunchedEffect(Unit) {
                    WrtRuntime.init(applicationContext)
                    routers = runCatching { WrtRuntime.db.routers().list() }.getOrDefault(emptyList())
                }
                TilePicker(
                    routers = routers,
                    current = existing,
                    onCancel = { finish() },
                    onPick = { row ->
                        store.setRouter(row.identity)
                        GuestWifiTileService.requestUpdate(applicationContext)
                        finish()
                    },
                )
            }
        }
    }

    private fun openGuestSheet(identity: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(AlertLinks.ACTION)
                .putExtra(AlertLinks.EXTRA_ROUTER, identity)
                .putExtra(AlertLinks.EXTRA_TARGET, LinkTarget.GuestWifi.key)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
    }

    companion object {
        private const val ACTION_QS_TILE_PREFERENCES = "android.service.quicksettings.action.QS_TILE_PREFERENCES" // i18n-keep: Android intent action
    }
}

@Composable
private fun TilePicker(
    routers: List<RouterEntity>?,
    current: String?,
    onCancel: () -> Unit,
    onPick: (RouterEntity) -> Unit,
) {
    var chosen by remember(routers) {
        mutableStateOf(routers?.firstOrNull { it.identity == current } ?: routers?.firstOrNull())
    }
    Column(
        Modifier.fillMaxSize().background(Wrt.BgScreen).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.tile_config_title), style = sans(20f, 650))
        Text(
            stringResource(R.string.tile_config_intro),
            style = sans(13f, 400, Wrt.TextSecondary, lineHeight = 18.sp),
        )
        when {
            routers == null -> Unit
            routers.isEmpty() -> {
                Text(
                    stringResource(R.string.tile_config_none),
                    style = sans(13.5f, 500, Wrt.AmberText, lineHeight = 19.sp),
                    modifier = Modifier.padding(top = 8.dp),
                )
                Spacer(Modifier.height(8.dp))
                GhostButton(stringResource(R.string.common_close), onClick = onCancel)
            }
            else -> {
                SectionLabel(stringResource(R.string.tile_config_section), modifier = Modifier.padding(top = 8.dp))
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
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp)
                        .border(1.dp, Wrt.Amber.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
                        .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(13.dp))
                        .padding(horizontal = 13.dp, vertical = 12.dp),
                ) {
                    Text(
                        stringResource(R.string.tile_config_cost),
                        style = sans(12f, 400, Wrt.AmberText, lineHeight = 17.sp),
                    )
                }
                Spacer(Modifier.size(4.dp))
                PrimaryButton(
                    stringResource(R.string.tile_config_save),
                    enabled = chosen != null,
                ) { chosen?.let(onPick) }
                GhostButton(stringResource(R.string.common_cancel), onClick = onCancel)
            }
        }
    }
}
