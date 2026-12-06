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

    const val CHANNEL = "alerts"

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Router alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "A router not answering, a new device, flash nearly full, a firmware update"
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
        when (note) {
            is AlertNote.NotAnswering -> b
                .setContentTitle("$name is not answering")
                .setContentText(note.sinceMs?.let { "No SSH answer since ${clock(it)}" } ?: "No SSH answer")
                .setContentIntent(link(context, id, LinkTarget.Router))
            is AlertNote.SignInRefused -> b
                .setContentTitle("$name refused the saved sign-in")
                .setContentText("Open WrtPulse to sign in again")
                .setContentIntent(link(context, id, LinkTarget.Router))
            is AlertNote.KeyChanged -> if (!note.atHome) b
                .setContentTitle("A different host key answered at ${router.host}")
                .setContentText("WrtPulse did not sign in. Open it to compare the keys.")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "WrtPulse did not sign in. It offered ${note.presented}. On $name's own network this means " +
                            "$name's key changed (reset, reflashed or replaced): open the app to compare it with the " +
                            "pinned key. On another network that uses the same address, it is that network's device, " +
                            "not yours: don't accept it."
                    )
                )
                .setContentIntent(link(context, id, LinkTarget.Router))
            else b
                .setContentTitle("$name presented a different host key")
                .setContentText("WrtPulse did not sign in. Open it to compare the keys.")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "WrtPulse did not sign in. It offered ${note.presented}. Open the app to compare it with the " +
                            "pinned key. On another network that uses the same address? Then this is not your router."
                    )
                )
                .setContentIntent(link(context, id, LinkTarget.Router))
            is AlertNote.NewDevices -> {
                val one = note.clients.singleOrNull()
                if (one != null) {
                    tag = "${note.kind.key}:${one.mac}"
                    b.setContentTitle("New device on $name")
                        .setContentText("${one.name} · ${one.ip}")
                        .setStyle(NotificationCompat.BigTextStyle().bigText("${one.name} · ${one.ip}\n${one.mac} · ${one.network}"))
                        .setContentIntent(link(context, id, LinkTarget.Clients, one.mac))
                        .addAction(0, "Open clients", link(context, id, LinkTarget.Clients, one.mac))
                        .addAction(0, "Block", link(context, id, LinkTarget.Block, one.mac))
                } else {
                    tag = "${note.kind.key}:${note.clients.joinToString(",") { it.mac }.hashCode()}"
                    val lines = note.clients.take(Alerts.MAX_NAMED).map { "${it.name} · ${it.ip} · ${it.mac}" } +
                        listOfNotNull((note.clients.size - Alerts.MAX_NAMED).takeIf { it > 0 }?.let { "and $it more" })
                    b.setContentTitle("${note.clients.size} new devices on $name")
                        .setContentText(note.clients.joinToString(", ") { it.name })
                        .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
                        .setContentIntent(link(context, id, LinkTarget.Clients))
                        .addAction(0, "Open clients", link(context, id, LinkTarget.Clients))
                }
            }
            is AlertNote.FlashFull -> b
                .setContentTitle("Flash ${note.pct}% full on $name")
                .setContentText(note.freeKb?.let { "${Alerts.sizeKb(it)} left on /overlay" } ?: "/overlay is nearly full")
                .setContentIntent(link(context, id, LinkTarget.Packages))
            is AlertNote.FirmwareUpdate -> b
                .setContentTitle("Firmware ${note.to} available for $name")
                .setContentText(
                    listOfNotNull(
                        note.from?.let { "Running $it" },
                        if (note.safe) "owut calls it safe to proceed" else "owut has reservations; open Firmware",
                    ).joinToString(" · ")
                )
                .setContentIntent(link(context, id, LinkTarget.Firmware))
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
        DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}
