package com.vivekkaushik.wrtpulse.data

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vivekkaushik.wrtpulse.db.KnownMacEntity
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.WrtRuntime
import com.vivekkaushik.wrtpulse.ops.AlertScheduler
import com.vivekkaushik.wrtpulse.ops.AlertSettings
import com.vivekkaushik.wrtpulse.ops.AlertState
import com.vivekkaushik.wrtpulse.ops.Alerts
import com.vivekkaushik.wrtpulse.ops.CheckPlan
import com.vivekkaushik.wrtpulse.ops.DialOutcome
import com.vivekkaushik.wrtpulse.ops.NetView
import com.vivekkaushik.wrtpulse.ops.RouterSnapshot
import androidx.work.workDataOf
import com.vivekkaushik.wrtpulse.widget.WidgetStore
import com.vivekkaushik.wrtpulse.widget.WrtWidget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Background alerts' choices and memory, per router identity, on this phone: what to watch
 * ([AlertSettings]), what the last checks established ([AlertState]) and the last reading
 * ([RouterSnapshot], which the widget in #22 will draw).
 */
class AlertStore(private val prefs: SharedPreferences) {

    fun settings(router: String): AlertSettings = AlertSettings.fromJson(prefs.getString(SETTINGS + router, null))

    fun setSettings(router: String, settings: AlertSettings) {
        prefs.edit { putString(SETTINGS + router, settings.toJson()) }
    }

    /** Every router that has alert settings, by identity. */
    fun allSettings(): Map<String, AlertSettings> = prefs.all
        .filterKeys { it.startsWith(SETTINGS) }
        .map { (k, v) -> k.removePrefix(SETTINGS) to AlertSettings.fromJson(v as? String) }
        .toMap()

    fun state(router: String): AlertState = AlertState.fromJson(prefs.getString(STATE + router, null))

    fun setState(router: String, state: AlertState) {
        prefs.edit { putString(STATE + router, state.toJson()) }
    }

    fun snapshot(router: String): RouterSnapshot? = RouterSnapshot.fromJson(prefs.getString(SNAPSHOT + router, null))

    fun setSnapshot(router: String, snapshot: RouterSnapshot) {
        prefs.edit { putString(SNAPSHOT + router, snapshot.toJson()) }
    }

    /** A forgotten router's alerts go with it. */
    fun forget(router: String) {
        prefs.edit { remove(SETTINGS + router).remove(STATE + router).remove(SNAPSHOT + router) }
    }

    /** Calls [onChange] whenever any of it changes: a toggle, or a check finishing in the background. */
    fun listen(onChange: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange() }
        prefs.registerOnSharedPreferenceChangeListener(l)
        return l
    }

    fun unlisten(l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.unregisterOnSharedPreferenceChangeListener(l)

    companion object {
        private const val PREFS = "wrtpulse.alerts"
        private const val SETTINGS = "settings:"
        private const val STATE = "state:"
        private const val SNAPSHOT = "snapshot:"

        fun of(context: Context) = AlertStore(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    }
}

/** The one periodic job behind every router's alerts and every home-screen widget (#22). */
class WorkAlertScheduler(context: Context) : AlertScheduler {
    private val app = context.applicationContext

    override fun schedule() {
        // No network constraint: Android's "connected" means a validated internet connection,
        // and a router that is down (or a LAN-only one) leaves the home Wi-Fi without one, which
        // would hold the very check that should say so. Whether to dial is decided in the check
        // (Alerts.plan); off Wi-Fi it is skipped without touching the network.
        val request = PeriodicWorkRequestBuilder<AlertWorker>(Alerts.PERIOD_MIN, TimeUnit.MINUTES).build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    override fun cancel() {
        WorkManager.getInstance(app).cancelUniqueWork(NAME)
        WorkManager.getInstance(app).cancelUniqueWork(NOW)
        WorkManager.getInstance(app).cancelAllWorkByTag(REFRESH_TAG)
    }

    /** One check now, outside the period: the settings screen's Check now. Same worker, same rules. */
    fun checkNow() {
        val request = OneTimeWorkRequestBuilder<AlertWorker>().build()
        WorkManager.getInstance(app).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * A widget's refresh button (#22): one check of [router] now, through the same worker and
     * the same home rules. A second tap while one is queued or running is dropped.
     */
    fun refreshNow(router: String) {
        val request = OneTimeWorkRequestBuilder<AlertWorker>()
            .setInputData(workDataOf(KEY_ROUTER to router))
            .addTag(REFRESH_TAG)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork("$REFRESH_TAG:$router", ExistingWorkPolicy.KEEP, request)
    }

    companion object {
        const val NAME = "wrtpulse-alerts"
        const val NOW = "wrtpulse-alerts-now"
        const val REFRESH_TAG = "wrtpulse-widget-refresh"
        const val KEY_ROUTER = "router"

        /**
         * Schedules or cancels to match what is switched on and placed now: alerts on any
         * router, or a widget on the home screen.
         */
        fun sync(context: Context) =
            Alerts.sync(AlertStore.of(context).allSettings(), WidgetStore.of(context).liveRouters(context), WorkAlertScheduler(context))
    }
}

/** WorkManager's entry point. Never retries: the next period is the retry. */
class AlertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        try {
            AlertRunner(applicationContext).runOnce(only = inputData.getString(WorkAlertScheduler.KEY_ROUTER))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // One bad check must not end the schedule; the next one starts clean.
        }
        return Result.success()
    }
}

/**
 * One pass over every router with an alert on or a home-screen widget (#22) showing it; with
 * [only], just that one (a widget's refresh button). A widget-only router is checked with its
 * alerts all off: the same dial and home rules, nothing posted.
 */
class AlertRunner(private val context: Context, private val now: () -> Long = System::currentTimeMillis) {

    suspend fun runOnce(only: String? = null) {
        WrtRuntime.init(context)
        val store = AlertStore.of(context)
        val all = store.allSettings()
        val targets = Alerts.targets(all, WidgetStore.of(context).liveRouters(context))
        if (targets.isEmpty()) {
            // Switched off (or the last widget removed) between scheduling and now: stop, and stop the schedule.
            WorkAlertScheduler(context).cancel()
            return
        }
        try {
            val poller = AlertPoller(WrtRuntime.client)
            for (row in WrtRuntime.db.routers().list()) {
                if (row.identity !in targets || (only != null && row.identity != only)) continue
                try {
                    checkOne(row, all[row.identity] ?: AlertSettings(), store, poller)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The next router still gets its check.
                }
            }
        } finally {
            // Every pass redraws the widgets, even one that read nothing: their "stale" is judged when drawn.
            withContext(NonCancellable) { runCatching { WrtWidget.redraw(context) } }
        }
    }

    private suspend fun checkOne(row: RouterEntity, settings: AlertSettings, store: AlertStore, poller: AlertPoller) {
        val id = row.identity
        val state = store.state(id)
        val previous = store.snapshot(id)
        val plan = Alerts.plan(settings, AlertNet.view(context, row.host))
        val polled = if (plan is CheckPlan.Dial) {
            poller.poll(row.sshTarget, auth(row), previous, now) { snap -> Alerts.firmwareDue(settings, state, snap, now()) }
        } else null
        val outcome = polled?.outcome
        val known = if (outcome is DialOutcome.Answered) WrtRuntime.db.knownMacs().macs(id).toSet() else emptySet()
        val at = now()
        val ev = Alerts.evaluate(
            row.name, settings, state, plan, outcome, known, at,
            firmware = polled?.firmware, firmwareAsked = polled?.firmwareAsked == true,
        )
        if (ev.newMacs.isNotEmpty()) WrtRuntime.db.knownMacs().addAll(ev.newMacs.map { KnownMacEntity(id, it, at) })
        when {
            outcome is DialOutcome.Answered -> store.setSnapshot(id, outcome.read.snapshot)
            outcome is DialOutcome.Silent && (plan as CheckPlan.Dial).silenceIsDown ->
                // The old counters go too: kept under the new time, the next answer would average
                // the whole outage into its rate.
                store.setSnapshot(
                    id,
                    (previous ?: RouterSnapshot(at, false)).copy(
                        epochMs = at, reachable = false, rxBps = null, txBps = null, rxBytes = null, txBytes = null, rateWindowS = null,
                    ),
                )
        }
        store.setState(id, ev.state)
        ev.clears.forEach { AlertNotifier.clear(context, id, it) }
        ev.notes.forEach { AlertNotifier.post(context, row, it) }
    }

    /** The row's sealed sign-in, key first, the way the app's own side sessions open it. */
    private fun auth(row: RouterEntity): (() -> SshAuth)? {
        val keyPem = runCatching { row.privateKey?.let { WrtRuntime.vault.open(it) } }.getOrNull()
        val secret = runCatching { row.credential?.let { WrtRuntime.vault.open(it) } }.getOrNull()
        return when {
            keyPem != null -> ({ SshAuth.PrivateKey(keyPem.copyOf()) })
            secret != null -> ({ SshAuth.Password(String(secret, Charsets.UTF_8).toCharArray()) })
            else -> null
        }
    }
}

/** The home check's view of the phone's networks: no Wi-Fi name, so no location permission. */
object AlertNet {

    /**
     * Walks every network rather than the active one: with a VPN up, the active network is the
     * VPN and its routes say nothing about which Wi-Fi the phone is on.
     */
    @Suppress("DEPRECATION") // allNetworks: the callback API would need a listener for a one-shot read.
    fun view(context: Context, routerHost: String): NetView {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return NetView(false, false)
        var local = false
        var gateway = false
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val isLocal = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (!isLocal) continue
            local = true
            val lp = cm.getLinkProperties(n) ?: continue
            if (lp.routes.any { it.gateway?.hostAddress == routerHost }) gateway = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && lp.dhcpServerAddress?.hostAddress == routerHost) gateway = true
        }
        return NetView(onLocalNetwork = local, gatewayIsRouter = gateway)
    }
}
