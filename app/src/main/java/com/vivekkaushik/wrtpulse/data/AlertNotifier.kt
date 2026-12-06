package com.vivekkaushik.wrtpulse.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.vivekkaushik.wrtpulse.MainActivity
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.ops.AlertKind
import com.vivekkaushik.wrtpulse.ops.AlertLinks
import com.vivekkaushik.wrtpulse.ops.AlertNote
import com.vivekkaushik.wrtpulse.ops.Alerts
import com.vivekkaushik.wrtpulse.ops.LinkTarget
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Posts the alerts. Every tap opens the app on the screen the alert is about; nothing here
 * changes the router. "Block" on a new device opens the app's block review, where the exact
 * command is shown and the user applies it, because every change is reviewed first.
 */
object AlertNotifier {

    const val CHANNEL = "alerts" // i18n-keep: the channel's id, not its name

    /**
     * Creates the channel, or renames it: on an existing id, createNotificationChannel updates
     * the name and description (in the language shown now) and keeps the user's importance.
     */
    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.alerts_channel_name), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.alerts_channel_description)
            }
        )
    }

    /** Whether a post would show: the Android 13+ permission, and notifications not switched off for the app. */
    fun allowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun post(context: Context, router: RouterEntity, note: AlertNote) {
        ensureChannel(context)
        val id = router.identity
        val name = router.name
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_router)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        var tag = note.kind.key
        val dot = { a: String, b: String -> context.getString(R.string.common_list_dot, a, b) }
        when (note) {
            is AlertNote.NotAnswering -> b
                .setContentTitle(context.getString(R.string.alerts_notify_down_title, name))
                .setContentText(
                    note.sinceMs?.let { context.getString(R.string.alerts_notify_down_since, clock(it)) }
                        ?: context.getString(R.string.alerts_notify_down)
                )
                .setContentIntent(link(context, id, LinkTarget.Router))
            is AlertNote.SignInRefused -> b
                .setContentTitle(context.getString(R.string.alerts_notify_refused_title, name))
                .setContentText(context.getString(R.string.alerts_notify_refused))
                .setContentIntent(link(context, id, LinkTarget.Router))
            is AlertNote.KeyChanged -> if (!note.atHome) b
                .setContentTitle(context.getString(R.string.alerts_notify_key_elsewhere_title, router.host))
                .setContentText(context.getString(R.string.alerts_notify_key))
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        context.getString(R.string.alerts_notify_key_elsewhere_long, note.presented, name),
                    )
                )
                .setContentIntent(link(context, id, LinkTarget.Router))
            else b
                .setContentTitle(context.getString(R.string.alerts_notify_key_title, name))
                .setContentText(context.getString(R.string.alerts_notify_key))
                .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.alerts_notify_key_long, note.presented)))
                .setContentIntent(link(context, id, LinkTarget.Router))
            is AlertNote.NewDevices -> {
                val one = note.clients.singleOrNull()
                if (one != null) {
                    tag = "${note.kind.key}:${one.mac}"
                    val network = one.network.ifBlank { context.getString(R.string.alerts_notify_device_offline) }
                    b.setContentTitle(context.getString(R.string.alerts_notify_device_title, name))
                        .setContentText(dot(one.name, one.ip))
                        .setStyle(NotificationCompat.BigTextStyle().bigText(dot(one.name, one.ip) + "\n" + dot(one.mac, network)))
                        .setContentIntent(link(context, id, LinkTarget.Clients, one.mac))
                        .addAction(0, context.getString(R.string.alerts_notify_open_clients), link(context, id, LinkTarget.Clients, one.mac))
                        .addAction(0, context.getString(R.string.alerts_notify_block), link(context, id, LinkTarget.Block, one.mac))
                } else {
                    tag = "${note.kind.key}:${note.clients.joinToString(",") { it.mac }.hashCode()}"
                    val more = note.clients.size - Alerts.MAX_NAMED
                    val lines = note.clients.take(Alerts.MAX_NAMED).map { dot(dot(it.name, it.ip), it.mac) } +
                        listOfNotNull(more.takeIf { it > 0 }?.let { context.resources.getQuantityString(R.plurals.alerts_notify_devices_more, it, it) })
                    b.setContentTitle(
                        context.resources.getQuantityString(R.plurals.alerts_notify_devices_title, note.clients.size, note.clients.size, name)
                    )
                        .setContentText(note.clients.map { it.name }.reduce { a, c -> context.getString(R.string.common_list_comma, a, c) })
                        .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
                        .setContentIntent(link(context, id, LinkTarget.Clients))
                        .addAction(0, context.getString(R.string.alerts_notify_open_clients), link(context, id, LinkTarget.Clients))
                }
            }
            is AlertNote.FlashFull -> b
                .setContentTitle(context.getString(R.string.alerts_notify_flash_title, note.pct, name))
                .setContentText(
                    note.freeKb?.let { context.getString(R.string.alerts_notify_flash_left, Alerts.sizeKb(it)) }
                        ?: context.getString(R.string.alerts_notify_flash)
                )
                .setContentIntent(link(context, id, LinkTarget.Packages))
            is AlertNote.FirmwareUpdate -> {
                val verdict = context.getString(
                    if (note.safe) R.string.alerts_notify_firmware_safe else R.string.alerts_notify_firmware_unsafe
                )
                b.setContentTitle(context.getString(R.string.alerts_notify_firmware_title, note.to, name))
                    .setContentText(note.from?.let { dot(context.getString(R.string.alerts_notify_firmware_running, it), verdict) } ?: verdict)
                    .setContentIntent(link(context, id, LinkTarget.Firmware))
            }
        }
        notify(context, id, tag, b)
    }

    /** Takes back what a condition that ended had posted: "not answering" once it answers again. */
    fun clear(context: Context, router: String, kind: AlertKind) {
        NotificationManagerCompat.from(context).cancel(router, notificationId(kind.key))
    }

    private fun notify(context: Context, router: String, tag: String, b: NotificationCompat.Builder) {
        // No permission (Android 13+) or notifications off: the check still ran and is recorded;
        // the settings screen says notifications are not allowed.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            NotificationManagerCompat.from(context).notify(router, notificationId(tag), b.build())
        } catch (_: SecurityException) {
        }
    }

    /** Tag is the router; the id is the alert (and the device), so one router's alerts replace their own kind only. */
    private fun notificationId(key: String): Int = key.hashCode()

    private fun link(context: Context, router: String, target: LinkTarget, mac: String? = null): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(AlertLinks.ACTION)
            .putExtra(AlertLinks.EXTRA_ROUTER, router)
            .putExtra(AlertLinks.EXTRA_TARGET, target.key)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (mac != null) intent.putExtra(AlertLinks.EXTRA_MAC, mac)
        // A request code per router, screen and device, so one alert's buttons never reuse another's extras.
        val code = "$router|${target.key}|${mac.orEmpty()}".hashCode()
        return PendingIntent.getActivity(
            context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun clock(epochMs: Long): String =
        DateTimeFormatter.ofPattern("HH:mm") // i18n-keep: a 24-hour clock pattern, not words
            .format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}
