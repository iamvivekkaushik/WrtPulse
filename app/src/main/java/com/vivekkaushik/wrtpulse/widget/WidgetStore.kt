package com.vivekkaushik.wrtpulse.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.vivekkaushik.wrtpulse.ops.WidgetLinks

/**
 * Which saved router each home-screen widget (#22) shows, by app-widget id, and when its
 * refresh button was last tapped. On this phone only; no secrets (router identities, times).
 */
class WidgetStore(private val prefs: SharedPreferences) {

    fun router(widgetId: Int): String? = prefs.getString(WIDGET + widgetId, null)

    fun setRouter(widgetId: Int, identity: String) {
        prefs.edit { putString(WIDGET + widgetId, identity) }
    }

    fun remove(widgetIds: IntArray) {
        prefs.edit { widgetIds.forEach { remove(WIDGET + it) } }
    }

    /**
     * Widgets restored onto new ids (a backup brought to another launcher) keep their routers:
     * remapped in one edit, so an old id that is also a new one is read before it is written.
     */
    fun restore(oldIds: IntArray, newIds: IntArray) {
        val before = mapping()
        val after = WidgetLinks.remap(before, oldIds, newIds)
        prefs.edit {
            (before.keys - after.keys).forEach { remove(WIDGET + it) }
            after.forEach { (id, r) -> putString(WIDGET + id, r) }
        }
    }

    fun mapping(): Map<Int, String> = prefs.all.mapNotNull { (k, v) ->
        val id = k.removePrefix(WIDGET).takeIf { k.startsWith(WIDGET) }?.toIntOrNull() ?: return@mapNotNull null
        (v as? String)?.let { id to it }
    }.toMap()

    /** A forgotten router's widgets fall back to "pick a router"; nothing is checked for it any more. */
    fun forgetRouter(identity: String) {
        prefs.edit {
            mapping().filterValues { it == identity }.keys.forEach { remove(WIDGET + it) }
            remove(TAPPED + identity)
        }
    }

    fun tapped(identity: String): Long? = prefs.getLong(TAPPED + identity, 0L).takeIf { it > 0 }

    fun setTapped(identity: String, atMs: Long) {
        prefs.edit { putLong(TAPPED + identity, atMs) }
    }

    /**
     * The routers shown by widgets the launcher still has. Mappings for widgets that are gone
     * (a removal the app missed, or ids restored from a backup) are dropped here, so they can
     * never keep the background job running.
     */
    fun liveRouters(context: Context): Set<String> {
        val mapping = mapping()
        // The launcher couldn't be asked: keep every mapping rather than drop live widgets.
        val live = liveIds(context) ?: return mapping.values.toSet()
        val ghosts = WidgetLinks.ghosts(mapping, live)
        if (ghosts.isNotEmpty()) remove(ghosts.toIntArray())
        return WidgetLinks.liveRouters(mapping, live)
    }

    fun listen(onChange: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange() }
        prefs.registerOnSharedPreferenceChangeListener(l)
        return l
    }

    fun unlisten(l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.unregisterOnSharedPreferenceChangeListener(l)

    companion object {
        private const val PREFS = "wrtpulse.widgets" // i18n-keep: a preferences file name
        private const val WIDGET = "widget:" // i18n-keep: a preferences key prefix
        private const val TAPPED = "tapped:" // i18n-keep: a preferences key prefix

        fun of(context: Context) = WidgetStore(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

        /** The ids of this app's widgets on the home screen now; null when the system can't say. */
        fun liveIds(context: Context): List<Int>? = runCatching {
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, WrtWidgetReceiver::class.java))
                .toList()
        }.getOrNull()
    }
}
