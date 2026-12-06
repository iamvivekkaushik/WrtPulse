package com.vivekkaushik.wrtpulse.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.vivekkaushik.wrtpulse.BuildConfig
import com.vivekkaushik.wrtpulse.MainActivity
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.AlertStore
import com.vivekkaushik.wrtpulse.data.WorkAlertScheduler
import com.vivekkaushik.wrtpulse.net.WrtRuntime
import com.vivekkaushik.wrtpulse.ops.AlertLinks
import com.vivekkaushik.wrtpulse.ops.LinkTarget
import com.vivekkaushik.wrtpulse.ops.Widget
import com.vivekkaushik.wrtpulse.ops.WidgetDot
import com.vivekkaushik.wrtpulse.ops.WidgetModel
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.theme.WrtPalette
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map

/** What one placed widget shows: its router's tile, or a prompt when it has none. */
sealed interface WidgetView {
    data class Shown(val identity: String, val model: WidgetModel) : WidgetView

    /** No router picked, or the one it showed was forgotten. */
    data object Unset : WidgetView
}

/**
 * The home-screen widget (#22). It never dials anything itself: it draws what the background
 * check (#17, [com.vivekkaushik.wrtpulse.data.AlertRunner]) last stored for its router, and its
 * refresh button queues one more of those checks. Two layouts from one widget: the 4x2 tile
 * and, resized to 2x2, the compact one.
 *
 * Fonts: Glance can only name a system font family (its FontFamily is a family name handed to
 * a TypefaceSpan), not a bundled font file, so the app's Instrument Sans and Red Hat Mono
 * aren't available here. The widget uses the system sans-serif and monospace instead.
 */
class WrtWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, WIDE))
    override val previewSizeMode = SizeMode.Responsive(setOf(SMALL, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val initial = load(context, widgetId)
        provideContent {
            // While the session is up, a check finishing (or a tap) redraws it in place.
            val flow = remember(widgetId) { changes(context).map { load(context, widgetId) } }
            val view by flow.collectAsState(initial)
            Content(view)
        }
    }

    /** Android 15+ widget picker: the tile with the demo router's numbers. */
    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        provideContent { Content(WidgetView.Shown("demo", demoModel())) } // i18n-keep: the preview's placeholder identity
    }

    companion object {
        val SMALL = DpSize(110.dp, 100.dp)
        val WIDE = DpSize(250.dp, 100.dp)

        /** Redraws every placed widget from what is stored now. */
        suspend fun redraw(context: Context) = WrtWidget().updateAll(context)

        /**
         * Publishes the drawn picker preview once per app version (Android 15+; older launchers
         * use the provider's previewLayout). The system rate-limits this, so it is not retried.
         */
        suspend fun publishPreviewOnce(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
            val prefs = context.getSharedPreferences(PREVIEW_PREFS, Context.MODE_PRIVATE)
            // The preview is drawn in the language shown: published again for a new build or a new language.
            val mark = Widget.previewMark(BuildConfig.VERSION_CODE, context.resources.configuration.locales.toLanguageTags())
            if (prefs.getString(PREVIEW_MARK, null) == mark) return
            val result = runCatching {
                GlanceAppWidgetManager(context).setWidgetPreviews(WrtWidgetReceiver::class)
            }.getOrNull()
            if (result == GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS) {
                prefs.edit { putString(PREVIEW_MARK, mark) }
            }
        }

        private const val PREVIEW_PREFS = "wrtpulse.widgets.preview" // i18n-keep: a preferences file name
        // A new key: the build before this one kept an Int under "version".
        private const val PREVIEW_MARK = "published" // i18n-keep: a preferences key

        /** The demo router's tile, as the app's demo dashboard shows it. */
        fun demoModel(): WidgetModel = WidgetModel(
            name = "home-gw", // i18n-keep: the demo router's hostname
            dot = WidgetDot.Green, dim = false, down = "42.6", up = "3.1",
            clients = "14", uptime = "18d 4h", // i18n-keep: unit symbols, as Widget.uptime writes them
            readAtMs = null, stale = false, note = null,
        )

        suspend fun load(context: Context, widgetId: Int): WidgetView {
            val identity = WidgetStore.of(context).router(widgetId) ?: return WidgetView.Unset
            WrtRuntime.init(context)
            val row = runCatching { WrtRuntime.db.routers().byIdentity(identity) }.getOrNull() ?: return WidgetView.Unset
            val alerts = AlertStore.of(context)
            val model = Widget.model(
                name = row.name,
                snapshot = alerts.snapshot(identity),
                state = alerts.state(identity),
                nowMs = System.currentTimeMillis(),
                refreshTappedMs = WidgetStore.of(context).tapped(identity),
            )
            return WidgetView.Shown(identity, model)
        }

        /** Fires on any change to the stored readings or to the widgets' own settings. */
        private fun changes(context: Context): Flow<Unit> = callbackFlow {
            val alerts = AlertStore.of(context)
            val widgets = WidgetStore.of(context)
            val a = alerts.listen { trySend(Unit) }
            val w = widgets.listen { trySend(Unit) }
            awaitClose { alerts.unlisten(a); widgets.unlisten(w) }
        }.conflate()
    }
}

private val P = WrtPalette.Dark

private fun c(color: Color) = ColorProvider(color)

/** The numbers of an old reading: the same colour, faded. */
private fun Color.dimIf(dim: Boolean) = if (dim) copy(alpha = 0.45f) else this

@Composable
private fun Content(view: WidgetView) {
    val context = androidx.glance.LocalContext.current
    when (view) {
        WidgetView.Unset -> Unset(context)
        is WidgetView.Shown -> {
            val open = actionStartActivity(openRouter(context, view.identity))
            val refresh = actionRunCallback<RefreshAction>(actionParametersOf(RefreshAction.Router to view.identity))
            if (LocalSize.current.width >= WrtWidget.WIDE.width) Wide(view.model, open, refresh)
            else Small(view.model, open, refresh)
        }
    }
}

/** Opens the app on this router's Dashboard, through the alerts' validated link (#17). */
private fun openRouter(context: Context, identity: String): Intent =
    Intent(context, MainActivity::class.java)
        .setAction(AlertLinks.ACTION)
        .putExtra(AlertLinks.EXTRA_ROUTER, identity)
        .putExtra(AlertLinks.EXTRA_TARGET, LinkTarget.Router.key)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

private fun dotColor(dot: WidgetDot) = when (dot) {
    WidgetDot.Green -> P.Accent
    WidgetDot.Amber -> P.Amber
    WidgetDot.Red -> P.Red
    WidgetDot.Grey -> P.DotOff
}

private fun sans(size: Float, color: Color, bold: Boolean = false) = TextStyle(
    color = c(color), fontSize = size.sp,
    fontWeight = if (bold) FontWeight.Medium else FontWeight.Normal, fontFamily = FontFamily.SansSerif,
)

private fun mono(size: Float, color: Color, bold: Boolean = false) = TextStyle(
    color = c(color), fontSize = size.sp,
    fontWeight = if (bold) FontWeight.Medium else FontWeight.Normal, fontFamily = FontFamily.Monospace,
)

/** When the numbers were read: the time today, else the date and time, in the phone's own format. */
private fun readTime(context: Context, m: WidgetModel): String? {
    val at = m.readAtMs ?: return null
    return if (DateUtils.isToday(at)) DateFormat.getTimeFormat(context).format(at)
    else DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME)
}

/** "updated 21:07" while fresh; the time it is from, in amber, once old. */
private fun whenLabel(context: Context, m: WidgetModel): String? =
    readTime(context, m)?.let { context.getString(if (m.stale) R.string.widget_from else R.string.widget_updated, it) }

@Composable
private fun Dot(m: WidgetModel, size: Int = 10) {
    Image(
        ImageProvider(R.drawable.widget_dot), null,
        GlanceModifier.size(size.dp),
        colorFilter = ColorFilter.tint(c(dotColor(m.dot))),
    )
}

@Composable
private fun RefreshButton(m: WidgetModel, refresh: androidx.glance.action.Action) {
    val label = androidx.glance.LocalContext.current.getString(R.string.widget_cd_refresh, m.name)
    Box(
        GlanceModifier.size(32.dp).clickable(refresh).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            ImageProvider(R.drawable.ic_widget_refresh), null,
            GlanceModifier.size(20.dp),
            colorFilter = ColorFilter.tint(c(if (m.refreshing) P.Accent else P.TextSecondary)),
        )
    }
}

@Composable
private fun Wide(m: WidgetModel, open: androidx.glance.action.Action, refresh: androidx.glance.action.Action) {
    val context = androidx.glance.LocalContext.current
    Column(
        GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.widget_bg)).clickable(open)
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Dot(m)
            Spacer(GlanceModifier.width(8.dp))
            Text(m.name, style = sans(15f, P.TextPrimary, bold = true), maxLines = 1, modifier = GlanceModifier.defaultWeight())
            val label = if (m.refreshing) context.getString(R.string.widget_refreshing) else whenLabel(context, m)
            if (label != null) {
                Text(label, style = mono(11f, if (m.stale && !m.refreshing) P.Amber else P.TextDim), maxLines = 1)
            }
            RefreshButton(m, refresh)
        }
        Row(
            GlanceModifier.fillMaxWidth().defaultWeight().padding(end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("↓ ${m.down}", style = mono(26f, P.Accent.dimIf(m.dim), bold = true), maxLines = 1)
            Spacer(GlanceModifier.width(12.dp))
            Text("↑ ${m.up}", style = mono(26f, P.Blue.dimIf(m.dim), bold = true), maxLines = 1)
            Spacer(GlanceModifier.width(8.dp))
            Text("Mbps", style = mono(12f, P.TextDim), maxLines = 1) // i18n-keep: unit symbol
        }
        m.note?.let {
            Text(
                it.resolve(context), style = mono(10.5f, if (m.noteAlarm) dotColor(m.dot) else P.TextDim), maxLines = 1,
                modifier = GlanceModifier.padding(bottom = 6.dp),
            )
        }
        Row(GlanceModifier.fillMaxWidth().padding(end = 6.dp)) {
            Cell(context.getString(R.string.widget_cell_clients), m.clients, m.dim, GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(10.dp))
            Cell(context.getString(R.string.widget_cell_uptime), m.uptime, m.dim, GlanceModifier.defaultWeight())
        }
    }
}

@Composable
private fun Cell(label: String, value: String, dim: Boolean, modifier: GlanceModifier) {
    Column(modifier.background(ImageProvider(R.drawable.widget_cell_bg)).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, style = mono(10f, P.TextDim, bold = true), maxLines = 1)
        Text(value, style = mono(17f, P.TextPrimary.dimIf(dim), bold = true), maxLines = 1)
    }
}

@Composable
private fun Small(m: WidgetModel, open: androidx.glance.action.Action, refresh: androidx.glance.action.Action) {
    val context = androidx.glance.LocalContext.current
    Column(
        GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.widget_bg)).clickable(open)
            .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 6.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Dot(m, 9)
            Spacer(GlanceModifier.width(8.dp))
            Text(m.name, style = sans(14f, P.TextPrimary, bold = true), maxLines = 1)
        }
        Column(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
            Text("↓ ${m.down}", style = mono(22f, P.Accent.dimIf(m.dim), bold = true), maxLines = 1)
            Text("↑ ${m.up} Mbps", style = mono(12.5f, P.Blue.dimIf(m.dim)), maxLines = 1) // i18n-keep: unit symbol
            Spacer(GlanceModifier.height(4.dp))
            val clients = m.clients.toIntOrNull()?.let { context.resources.getQuantityString(R.plurals.widget_clients, it, it) }
                ?: context.getString(R.string.widget_clients_none, m.clients)
            Text(clients, style = mono(12f, P.TextSecondary.dimIf(m.dim)), maxLines = 1)
        }
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val label = when {
                m.refreshing -> context.getString(R.string.widget_refreshing)
                m.noteAlarm -> m.note?.resolve(context)
                // Just the time: the amber clock beside it already says it is old, and "from" would not fit.
                else -> readTime(context, m) ?: m.note?.resolve(context)
            }
            if (m.stale && !m.refreshing) {
                Image(
                    ImageProvider(R.drawable.ic_widget_clock), null, GlanceModifier.size(12.dp),
                    colorFilter = ColorFilter.tint(c(P.Amber)),
                )
                Spacer(GlanceModifier.width(5.dp))
            }
            Text(
                label.orEmpty(),
                style = mono(11f, if (m.noteAlarm) dotColor(m.dot) else if (m.stale && !m.refreshing) P.Amber else P.TextDim, bold = m.stale),
                maxLines = 1, modifier = GlanceModifier.defaultWeight(),
            )
            RefreshButton(m, refresh)
        }
    }
}

@Composable
private fun Unset(context: Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
    var modifier = GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.widget_bg)).padding(14.dp)
    if (launch != null) modifier = modifier.clickable(actionStartActivity(launch))
    Column(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(context.getString(R.string.widget_unset_title), style = sans(14f, P.TextPrimary, bold = true))
        Spacer(GlanceModifier.height(4.dp))
        Text(
            context.getString(R.string.widget_unset_body),
            style = sans(12f, P.TextSecondary), maxLines = 4,
        )
    }
}

/** The refresh button: one check of this router now, through the alerts' worker (#17). */
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val router = parameters[Router] ?: return
        WidgetStore.of(context).setTapped(router, System.currentTimeMillis())
        WorkAlertScheduler(context).refreshNow(router)
        WrtWidget().update(context, glanceId)
    }

    companion object {
        val Router = ActionParameters.Key<String>("router") // i18n-keep: an action parameter key
    }
}

/**
 * The widget's broadcast receiver. Removing a widget drops its router and, with no widget
 * and no alert left, cancels the background job.
 */
class WrtWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WrtWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        WidgetStore.of(context).remove(appWidgetIds)
        WorkAlertScheduler.sync(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WorkAlertScheduler.sync(context)
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        super.onRestored(context, oldWidgetIds, newWidgetIds)
        WidgetStore.of(context).restore(oldWidgetIds, newWidgetIds)
        WorkAlertScheduler.sync(context)
    }

    companion object {
        /** The widget id a configure intent names, or INVALID. */
        fun idOf(intent: Intent?): Int =
            intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                ?: AppWidgetManager.INVALID_APPWIDGET_ID
    }
}
