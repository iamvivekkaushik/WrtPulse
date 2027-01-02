package com.vivekkaushik.wrtpulse

import android.content.res.Configuration
import android.os.Bundle
import androidx.core.content.edit
import com.vivekkaushik.wrtpulse.ui.LocalLiveTelemetry
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vivekkaushik.wrtpulse.data.BackupStore
import com.vivekkaushik.wrtpulse.data.DiagnosticsStore
import com.vivekkaushik.wrtpulse.data.RecentTargets
import com.vivekkaushik.wrtpulse.data.TimeStore
import com.vivekkaushik.wrtpulse.data.FirewallStore
import com.vivekkaushik.wrtpulse.data.RouteStore
import com.vivekkaushik.wrtpulse.data.WireGuardStore
import com.vivekkaushik.wrtpulse.data.UpnpStore
import com.vivekkaushik.wrtpulse.data.UsageStore
import com.vivekkaushik.wrtpulse.data.AdblockStore
import com.vivekkaushik.wrtpulse.data.LinkTestStore
import com.vivekkaushik.wrtpulse.data.CronStore
import com.vivekkaushik.wrtpulse.data.DdnsStore
import com.vivekkaushik.wrtpulse.data.DnsStore
import com.vivekkaushik.wrtpulse.data.SqmStore
import com.vivekkaushik.wrtpulse.data.GuestStore
import com.vivekkaushik.wrtpulse.data.ImportedKeys
import com.vivekkaushik.wrtpulse.data.KeyImportStore
import com.vivekkaushik.wrtpulse.data.FirmwareStore
import com.vivekkaushik.wrtpulse.data.Inventory
import com.vivekkaushik.wrtpulse.data.LanStore
import com.vivekkaushik.wrtpulse.data.WanStore
import com.vivekkaushik.wrtpulse.data.LiveLogs
import com.vivekkaushik.wrtpulse.data.LiveTicker
import com.vivekkaushik.wrtpulse.data.PackageStore
import com.vivekkaushik.wrtpulse.data.RatePrompt
import com.vivekkaushik.wrtpulse.data.ResetStore
import com.vivekkaushik.wrtpulse.data.RouterOps
import com.vivekkaushik.wrtpulse.data.RouterStatus
import com.vivekkaushik.wrtpulse.data.RootNudge
import com.vivekkaushik.wrtpulse.data.RootPasswordStore
import com.vivekkaushik.wrtpulse.data.LedStore
import com.vivekkaushik.wrtpulse.data.ServiceStore
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.data.SnippetKeys
import com.vivekkaushik.wrtpulse.data.SnippetSearch
import com.vivekkaushik.wrtpulse.data.SnippetStore
import com.vivekkaushik.wrtpulse.data.SshKeyStore
import com.vivekkaushik.wrtpulse.data.Telemetry
import com.vivekkaushik.wrtpulse.data.TerminalSessions
import com.vivekkaushik.wrtpulse.data.WifiStore
import com.vivekkaushik.wrtpulse.data.closeOnCancel
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.net.SshKeys
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.WrtRuntime
import com.vivekkaushik.wrtpulse.tile.tileRouter
import com.vivekkaushik.wrtpulse.ui.MainTab
import com.vivekkaushik.wrtpulse.ui.WrtBottomNav
import com.vivekkaushik.wrtpulse.ui.WrtBottomNavHeight
import com.vivekkaushik.wrtpulse.ui.WrtNavRail
import com.vivekkaushik.wrtpulse.ui.WrtNavRailWidth
import com.vivekkaushik.wrtpulse.ui.makeRoomForKeyboard
import com.vivekkaushik.wrtpulse.ui.screens.BackupScreen
import com.vivekkaushik.wrtpulse.ui.screens.ClientsScreen
import com.vivekkaushik.wrtpulse.ui.screens.ScheduleScreen
import com.vivekkaushik.wrtpulse.ui.screens.UsageScreen
import com.vivekkaushik.wrtpulse.ui.screens.CountryScreen
import com.vivekkaushik.wrtpulse.ui.screens.DashboardScreen
import com.vivekkaushik.wrtpulse.ui.screens.DiagnosticsScreen
import com.vivekkaushik.wrtpulse.ui.screens.TimeScreen
import com.vivekkaushik.wrtpulse.ui.screens.DiffSheetContent
import com.vivekkaushik.wrtpulse.ui.screens.FactoryResetScreen
import com.vivekkaushik.wrtpulse.ui.screens.FirmwareScreen
import com.vivekkaushik.wrtpulse.ui.screens.HostKeyScreen
import com.vivekkaushik.wrtpulse.ui.screens.AboutScreen
import com.vivekkaushik.wrtpulse.ui.screens.AppLinks
import com.vivekkaushik.wrtpulse.ui.screens.RateAsk
import com.vivekkaushik.wrtpulse.ui.screens.RootNudgeAsk
import com.vivekkaushik.wrtpulse.ui.screens.RootPasswordScreen
import com.vivekkaushik.wrtpulse.ui.screens.LogsScreen
import com.vivekkaushik.wrtpulse.ui.screens.OnboardingConnectScreen
import com.vivekkaushik.wrtpulse.ui.screens.OnboardingFingerprintScreen
import com.vivekkaushik.wrtpulse.ui.screens.OnboardingFlow
import com.vivekkaushik.wrtpulse.ui.screens.OnboardingSshKeyScreen
import com.vivekkaushik.wrtpulse.ui.screens.PackagesScreen
import com.vivekkaushik.wrtpulse.ui.screens.RouterListScreen
import com.vivekkaushik.wrtpulse.ui.screens.LedsScreen
import com.vivekkaushik.wrtpulse.ui.screens.CronScreen
import com.vivekkaushik.wrtpulse.ui.screens.ServicesScreen
import com.vivekkaushik.wrtpulse.ui.screens.SheetHost
import com.vivekkaushik.wrtpulse.ui.screens.SshKeysScreen
import com.vivekkaushik.wrtpulse.ui.screens.SwitcherSheetContent
import com.vivekkaushik.wrtpulse.ui.screens.SystemScreen
import com.vivekkaushik.wrtpulse.ui.screens.TermLine
import com.vivekkaushik.wrtpulse.ui.screens.TerminalRoomyHeight
import com.vivekkaushik.wrtpulse.ui.screens.TerminalScreen
import com.vivekkaushik.wrtpulse.ui.screens.WifiSection
import com.vivekkaushik.wrtpulse.ui.screens.initialTerminalLines
import com.vivekkaushik.wrtpulse.ui.theme.LocalWindowLayout
import com.vivekkaushik.wrtpulse.ui.theme.ThemePrefs
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import com.vivekkaushik.wrtpulse.ui.theme.WrtPulseTheme
import com.vivekkaushik.wrtpulse.ui.theme.WrtTheme
import com.vivekkaushik.wrtpulse.ui.theme.isNightMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import android.graphics.Color as AndroidColor

private enum class Dest { Boot, Onboarding1, Onboarding2, Onboarding3, RouterList, Main, HostKey }

/**
 * A notification's tap (#17), waiting for the app to act on it. [seq] tells two taps on the same
 * alert apart, so the second still opens its screen.
 */
internal object AlertInbox {
    var pending by mutableStateOf<Pair<Int, com.vivekkaushik.wrtpulse.ops.AlertLink>?>(null)
    private var seq = 0

    fun take(context: android.content.Context, intent: android.content.Intent?) {
        val link = when (intent?.action) {
            com.vivekkaushik.wrtpulse.ops.AlertLinks.ACTION -> com.vivekkaushik.wrtpulse.ops.AlertLinks.parse(
                intent.getStringExtra(com.vivekkaushik.wrtpulse.ops.AlertLinks.EXTRA_ROUTER),
                intent.getStringExtra(com.vivekkaushik.wrtpulse.ops.AlertLinks.EXTRA_TARGET),
                intent.getStringExtra(com.vivekkaushik.wrtpulse.ops.AlertLinks.EXTRA_MAC),
            )
            // A long press on the Guest Wi-Fi tile (#31).
            android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES -> context.tileRouter?.let {
                com.vivekkaushik.wrtpulse.ops.AlertLink(it, com.vivekkaushik.wrtpulse.ops.LinkTarget.GuestWifi)
            }
            else -> null
        } ?: return
        pending = ++seq to link
    }
}

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A recreated activity (process death) re-delivers the old intent; act on it only the first time.
        if (savedInstanceState == null) AlertInbox.take(this, intent)
        // The widget picker's drawn preview (#22, Android 15+), once per app version.
        WrtRuntime.io.launch { runCatching { com.vivekkaushik.wrtpulse.widget.WrtWidget.publishPreviewOnce(applicationContext) } }
        // Alerts switched on in restored settings (a backup on a new phone) find no job, which
        // WorkManager keeps out of backups: schedule what the settings say. Idempotent.
        WrtRuntime.io.launch { runCatching { com.vivekkaushik.wrtpulse.data.WorkAlertScheduler.sync(applicationContext) } }
        // The palette is settled before the first frame, so a light phone never flashes dark.
        WrtTheme.choice = ThemePrefs.load(getSharedPreferences(PREFS, MODE_PRIVATE))
        WrtTheme.systemDark = isNightMode(resources.configuration.uiMode)
        val style = barStyle(WrtTheme.isDark)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        setContent {
            WrtPulseTheme {
                WrtPulseApp()
            }
        }
    }

    /**
     * The manifest lists uiMode in configChanges, so the phone switching dark mode on or off
     * lands here instead of recreating the activity — the composition, and with it the
     * screen, typed input and terminal shells, stays. With the Theme setting on System the
     * palette follows, in place.
     */
    /** singleTop: an alert tapped while the app is open lands here, not in a second activity. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AlertInbox.take(this, intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        WrtTheme.systemDark = isNightMode(newConfig.uiMode)
    }
}

/** The app's own prefs: the biometric gate, pinned groups, recent targets, the Theme setting. */
private const val PREFS = "wrtpulse" // i18n-keep: a prefs file name

/** Bar icons that read on what is behind them: light icons over a dark colour, dark over light. */
private fun barStyle(darkBehind: Boolean): SystemBarStyle =
    if (darkBehind) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
    else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)

private fun Color.isDark(): Boolean = luminance() < 0.5f

@Composable
private fun WrtPulseApp() {
    val ticker = remember { LiveTicker() }
    LaunchedEffect(ticker) { ticker.run(1000L) }

    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val flow = remember {
        WrtRuntime.init(context.applicationContext)
        OnboardingFlow(scope, WrtRuntime.client, WrtRuntime.hostKeys)
    }
    LaunchedEffect(Unit) { flow.gateway = WrtRuntime.defaultGateway(context) }
    // A shared Wi-Fi QR image carries a password; one left from an earlier run goes now,
    // not at the next share, which may never come.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            com.vivekkaushik.wrtpulse.ops.WifiQrImages.sweep(context.cacheDir, System.currentTimeMillis())
        }
    }

    var dest by remember { mutableStateOf(Dest.Boot) }
    // The wireless add/edit steps take the whole screen, tab bar included.
    var networkFullScreen by remember { mutableStateOf(false) }
    var currentRouter by remember { mutableStateOf("home.gw") } // i18n-keep: the demo router's hostname

    // Saved routers drive the start destination: returning users land on their list.
    val savedRouters by remember { WrtRuntime.db.routers().all() }.collectAsState(initial = null)
    // The terminal's own snippets, every router's: the drawer shows the ones for the router in
    // hand, and forgetting a router says how many of its own go with it.
    val snippetStore = remember { SnippetStore(WrtRuntime.db.snippets()) }
    val savedSnippets by remember { snippetStore.all }.collectAsState(initial = emptyList())
    LaunchedEffect(savedRouters) {
        if (dest == Dest.Boot && savedRouters != null) {
            dest = if (savedRouters!!.isEmpty()) Dest.Onboarding1 else Dest.RouterList
        }
    }
    // Whether onboarding has a router list behind it to go back to.
    val hasSavedRouters = !savedRouters.isNullOrEmpty()
    // Set when the list or the add page is opened from a live dashboard (the switcher sheet),
    // so back returns there instead of stranding the user on the list.
    var returnToMain by remember { mutableStateOf(false) }
    val canReturnToMain = returnToMain && WrtRuntime.session?.isConnected == true

    // The Keystore blob is only opened after the user passes the screen-lock gate, once per launch.
    var unlocked by remember { mutableStateOf(false) }
    var connectingIdentity by remember { mutableStateOf<String?>(null) }
    // The primary the join in progress targets, so the persisted row can name it.
    var joiningPrimary by remember { mutableStateOf<String?>(null) }
    // Set by the add-a-node guide: once the app connects to the next router, its Network tab
    // opens the join for this primary by itself.
    var pendingJoinPrimary by remember { mutableStateOf<String?>(null) }
    val prefs = remember { context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE) }
    var biometricEnabled by remember { mutableStateOf(prefs.getBoolean("biometric_gate", true)) } // i18n-keep: a prefs key
    /** Groups kept at the top of the router list. A set of names; a group is not a row of its own. */
    var pinnedGroups by remember { mutableStateOf(prefs.getStringSet("pinned_groups", emptySet()).orEmpty().toSet()) } // i18n-keep: a prefs key
    /** The Terminal's keyboard in two halves on a tablet. Null until picked: the window's shape decides. */
    var splitKeys by remember { mutableStateOf(prefs.all["split_keyboard"] as Boolean?) } // i18n-keep: a prefs key
    /** The one-time Play rating ask, and what it has counted on this phone so far. */
    val rate = remember { RatePrompt.of(context, prefs) }
    val uriHandler = LocalUriHandler.current
    /** The System and About rows. Rating from either is an answer too, so the card retires. */
    val rateOnPlay: (() -> Unit)? = if (rate.fromPlay) ({ rate.retire(); RatePrompt.openListing(context) }) else null

    // Live feeds exist only while the main scaffold is on screen and a session is live.
    val session = if (dest == Dest.Main) WrtRuntime.session else null
    // This router's change journal (#25): every store writes its applies here. Set before any
    // store below can apply; the insert runs in the app's scope, so leaving a page never loses one.
    val journalSink = remember { com.vivekkaushik.wrtpulse.data.RoomJournalSink(WrtRuntime.db.journal()) }
    @Suppress("UNUSED_VARIABLE")
    val sessionJournal = remember(session) {
        session?.let { s ->
            // Entries are stored in the language on screen when the change was made (#18).
            val appResources = context.applicationContext.resources
            s.journal ?: com.vivekkaushik.wrtpulse.data.Journal(
                s.target.pinScope, journalSink, WrtRuntime.io,
                text = { it.resolve(appResources) },
            ).also { s.journal = it }
        }
    }
    val telemetry = remember(session) { session?.let { Telemetry(it) } }
    val inventory = remember(session) { session?.let { Inventory(it) } }
    val wifiStore = remember(session) { session?.let { WifiStore(it) } }
    val lanStore = remember(session) { session?.let { LanStore(it) } }
    val wanStore = remember(session) { session?.let { WanStore(it) } }
    val termSessions = remember(session) { session?.let { TerminalSessions(it, scope) } }
    val routerOps = remember(session, telemetry) { session?.let { RouterOps(it, telemetry) } }
    val guestStore = remember(session) { session?.let { GuestStore(it) } }
    val iotStore = remember(session) { session?.let { GuestStore(it, com.vivekkaushik.wrtpulse.data.NetworkKind.IOT) } }
    val liveLogs = remember(session) { session?.let { LiveLogs(it) } }
    // The kernel buffer (`dmesg`): read only while the Logs screen shows it, kept across visits.
    val kernelLog = remember(session) { session?.let { com.vivekkaushik.wrtpulse.data.KernelLog(it) } }
    var logSource by remember(session) { mutableStateOf(com.vivekkaushik.wrtpulse.ui.screens.LogSource.System) }
    // Ping, traceroute and nslookup. Runs live in the app's scope so that leaving the screen can
    // still reach the router to end one; recent targets are kept on this phone, per router.
    val diagStore = remember(session) {
        session?.let { s ->
            val key = RecentTargets.key(s.target.pinScope)
            DiagnosticsStore(s, scope, RecentTargets.decode(prefs.getString(key, null)), onRecents = { list ->
                prefs.edit().putString(key, RecentTargets.encode(list)).apply()
            })
        }
    }
    // The router's clock, zone and NTP: read once when the System tab first shows (its row says
    // when the zone or clock is wrong), then kept live while System › Time is open. Apply and
    // Sync now run in the app's scope, so leaving the screen does not cut off their re-read.
    val timeStore = remember(session) { session?.let { TimeStore(it, scope) } }
    // Read on entry rather than on a tick — the installed list only changes when
    // somebody changes it, and reading it sweeps the whole package database.
    val packageStore = remember(session) { session?.let { PackageStore(it) } }
    // Same bargain for the init scripts: listing them walks /etc/init.d, so it waits
    // until the Services screen is actually opened.
    val serviceStore = remember(session) { session?.let { ServiceStore(it) } }
    // LEDs: a sysfs walk plus the device tree, read when the LED screen opens.
    val ledStore = remember(session) { session?.let { LedStore(it) } }
    // System › Schedules: root's crontab, read when the page opens. Its writes run in the app's
    // scope, so leaving the page doesn't cut off the re-read after one.
    val cronStore = remember(session) { session?.let { CronStore(it, scope) } }
    val firmwareStore = remember(session) { session?.let { FirmwareStore(it) } }
    // Read when the section opens — it is a full `uci show firewall` plus the lease table.
    val firewallStore = remember(session) { session?.let { FirewallStore(it) } }
    // Static routes: read when the section opens, then kept live for the kernel table.
    val routeStore = remember(session) { session?.let { RouteStore(it) } }
    // WireGuard: read once each time the Network tab's hub shows, for its card, and every few
    // seconds while its own page is open.
    val wgStore = remember(session) { session?.let { WireGuardStore(it) } }
    // UPnP & NAT-PMP: read once each time the Firewall hub shows, for its row, and every few
    // seconds while its own page is open.
    val upnpStore = remember(session) { session?.let { UpnpStore(it) } }
    // Clients › Usage: every nlbwmon period, read when the page opens, and with daily periods
    // also when Clients opens and when a day rolls over, for the "this period" strip. Apply runs
    // in the app's scope, so leaving the page doesn't cut off its re-read.
    val usageStore = remember(session) { session?.let { UsageStore(it, scope) } }
    // DNS ad-blocking: adblock's status, read once each time the Network tab's hub shows, for its
    // card, and every few seconds while its own page is open; its DNS report only on that page.
    val adblockStore = remember(session) { session?.let { AdblockStore(it) } }
    // In the app's scope: leaving the page mid-test still ends iperf3 on the router. The
    // dashboard's poll is held off while a test runs, as the speed test holds it. The server
    // to test against (this router, or another) is kept on this phone, per router.
    val linkTestStore = remember(session, telemetry) {
        session?.let { s ->
            val ownKey = LinkTestStore.ownKey(s.target.pinScope)
            val serverKey = LinkTestStore.serverKey(s.target.pinScope)
            LinkTestStore(
                s, scope, pause = { telemetry?.paused = it },
                savedOwn = prefs.getBoolean(ownKey, false),
                savedServer = prefs.getString(serverKey, null).orEmpty(),
                onServerChange = { own, server -> prefs.edit().putBoolean(ownKey, own).putString(serverKey, server).apply() },
            )
        }
    }
    // Smart queue (SQM): read once each time Internet & WAN's hub shows, for its row, and when its
    // page opens. Its speed test is the dashboard's, which holds the tick while it runs. Apply and
    // the test run in the app's scope: the page keeps the tab bar, and leaving it mustn't cut
    // either off before its re-read.
    val sqmStore = remember(session, routerOps) {
        session?.let { s -> SqmStore(s, scope, speedtest = routerOps?.let { ops -> { onPhase -> ops.speedtest(onPhase) } }) }
    }
    // Dynamic DNS: read once each time Internet & WAN's hub shows, for its row, and when its page
    // opens. Apply and Update now run in the app's scope, so leaving the page doesn't cut off
    // their re-read.
    val ddnsStore = remember(session) { session?.let { DdnsStore(it, scope) } }
    // Upstream DNS and DNS over HTTPS: read once each time Internet & WAN's hub shows, for its
    // row, and when its page opens. Apply and the lookup run in the app's scope, like DDNS's.
    val dnsStore = remember(session) { session?.let { DnsStore(it, scope) } }
    // Local DNS records (domain, cname, mxhost, srvhost, dnsrr).
    val dnsRecordsStore = remember(session) { session?.let { com.vivekkaushik.wrtpulse.data.DnsRecordsStore(it, scope) } }
    // Backups live in app-private storage. The store lists them on creation so the System
    // row can say when the last one was taken without the screen being opened.
    val backupStore = remember(session) { session?.let { BackupStore(it, File(context.filesDir, "backups")) } } // i18n-keep: a directory name
    // Reads only until the hold; the screen loads it, since walking the config to say what
    // a reset erases is not worth doing until someone is looking at the red zone.
    val resetStore = remember(session) {
        session?.let { ResetStore(it, File(context.filesDir, "backups")) } // i18n-keep: a directory name
    }
    // The mesh page reads the router like the wireless screen does, plus a ping per node. Read
    // when the page opens; its profile is sealed into the saved row after every read.
    val meshStore = remember(session) { session?.let { com.vivekkaushik.wrtpulse.data.MeshStore(it) } }
    // The mesh store needs to know its nodes wherever a Wi-Fi apply happens, not only on its page.
    LaunchedEffect(meshStore, savedRouters) {
        val me = savedRouters?.firstOrNull { it.identity == WrtRuntime.session?.target?.identity }
        meshStore?.nodeEntities = savedRouters.orEmpty().filter { it.meshPrimary == me?.identity }
    }
    LaunchedEffect(backupStore) {
        backupStore?.refreshLocal()
        // "Snapshot before every Apply" (design screen 38). The preference outlives the
        // store, which is rebuilt on every router switch; the hook is what the three staging
        // stores call before their batch, and a failed snapshot stops the apply.
        backupStore?.autoBackup = prefs.getBoolean("auto_backup", false) // i18n-keep: a prefs key
        val hook: (suspend () -> Unit)? = backupStore?.let { b -> { b.autoSnapshot { it.resolve(context) } } }
        wifiStore?.beforeApply = hook
        lanStore?.beforeApply = hook
        wanStore?.beforeApply = hook
        routeStore?.beforeApply = hook
        timeStore?.beforeApply = hook
        sqmStore?.beforeApply = hook
        ddnsStore?.beforeApply = hook
        dnsStore?.beforeApply = hook
        dnsRecordsStore?.beforeApply = hook
        wgStore?.beforeApply = hook
    }
    // The app's own public key, so the keys screen can recognise the entry it is signed in
    // with and refuse to delete it. Derived from the sealed private key, keyed on the saved
    // row so a routine lastSeen touch does not re-open the Keystore. On the blob's content,
    // not its size: a key the user brought (#3) can seal to the same size as the one it
    // replaced, and the list would then protect the old key and offer to remove the new one.
    val savedEntity = savedRouters?.firstOrNull { it.identity == WrtRuntime.session?.target?.identity }
    val appPublicLine = remember(savedEntity?.id, savedEntity?.privateKey?.contentHashCode()) {
        runCatching { savedEntity?.privateKey?.let { WrtRuntime.vault.open(it) } }.getOrNull()
            ?.let { SshKeys.publicLineFrom(it) }
    }
    val sshKeyStore = remember(session, appPublicLine) {
        session?.let { SshKeyStore(it, appPublicLine) }
    }
    // A key the user already has (#3), for this router: read and unlocked on the phone, proved
    // by a fresh login, then sealed into the row in place of what it signs in with. Keyed on the
    // session alone, since the switch rebuilds the keys store above and must not take the
    // result it is showing down with it. Both callbacks read the row fresh when they run.
    val importedKeys = remember { ImportedKeys(prefs) }
    val keyImportStore = remember(session) {
        session?.let { s ->
            val identity = s.target.identity
            KeyImportStore(
                session = s,
                client = WrtRuntime.client,
                currentKey = {
                    val row = identity?.let { WrtRuntime.db.routers().byIdentity(it) }
                    val pem = row?.privateKey?.let { runCatching { WrtRuntime.vault.open(it) }.getOrNull() }
                    val line = pem?.let { p -> SshKeys.publicLineFrom(p).also { p.fill(0) } }
                    ImportedKeys.appKeyOf(line) { fingerprint -> importedKeys.has(fingerprint) }
                },
                saveKey = { pem, fingerprint ->
                    val dao = WrtRuntime.db.routers()
                    val row = identity?.let { runCatching { dao.byIdentity(it) }.getOrNull() }
                    // The record first: should the app stop between the two writes, the row still
                    // holds the old key, and a key the user brought is never taken for the app's own.
                    row != null && withContext(Dispatchers.IO) { importedKeys.record(fingerprint) } && runCatching {
                        dao.setPrivateKey(row.id, WrtRuntime.vault.seal(pem))
                        // Onboarding re-saves what it holds when it reconnects this router.
                        if (flow.identity == identity) {
                            flow.keyPem = pem.copyOf()
                            flow.password = ""
                        }
                        true
                    }.getOrDefault(false)
                },
            )
        }
    }
    // Root's password: read from the router once per session — for the Dashboard's nudge and
    // the System row — and set from System › Root password. Keyed on the row's id and on
    // whether it signs in with a key, not on the row itself, so a lastSeen touch or the
    // credential update a change makes does not rebuild the store under the screen.
    val signsInWithKey = savedEntity?.privateKey != null
    val rootPwStore = remember(session, savedEntity?.id, signsInWithKey) {
        val rowId = savedEntity?.id
        val identity = session?.target?.identity
        session?.let { s ->
            RootPasswordStore(s, WrtRuntime.client, signsInWithKey) { password ->
                // Only after a fresh login proved it, and only on a row that signs in with a
                // password (the query checks that too).
                if (rowId == null) false else {
                    val plain = String(password)
                    val sealed = WrtRuntime.vault.seal(plain.toByteArray(Charsets.UTF_8))
                    val saved = WrtRuntime.db.routers().setCredential(rowId, sealed) > 0
                    // Onboarding re-saves what it holds when it reconnects this router.
                    if (saved && flow.identity == identity) flow.password = plain
                    saved
                }
            }
        }
    }
    LaunchedEffect(rootPwStore) { rootPwStore?.load() }
    /** Which routers were told to stop showing the blank-password card. */
    val rootNudge = remember { RootNudge(prefs) }
    LaunchedEffect(rootPwStore?.status) {
        val identity = session?.target?.identity ?: return@LaunchedEffect
        rootPwStore?.status?.let { rootNudge.seen(identity, it) }
    }
    LaunchedEffect(meshStore, savedEntity?.id) {
        val identity = savedEntity?.identity ?: return@LaunchedEffect
        // Written only when something in it changed: the store re-reads every few seconds,
        // and a fresh sealed blob each time would re-emit the saved list just as often.
        var lastProfile: String? = null
        meshStore?.profileSink = { profile ->
            val key = profile.copy(capturedEpoch = 0).toJson()
            if (key != lastProfile) {
                // A node's row never carries a profile: it is not a primary, whatever its SSIDs
                // say. Read fresh, since the row in hand may predate the join that made it a node.
                val dao = WrtRuntime.db.routers()
                val row = runCatching { dao.byIdentity(identity) }.getOrNull()
                if (row != null && row.meshPrimary == null) {
                    val sealed = WrtRuntime.vault.seal(profile.toJson().toByteArray(Charsets.UTF_8))
                    if (runCatching { dao.setMeshProfile(row.id, sealed) }.isSuccess) lastProfile = key
                }
            }
        }
    }
    var logsStarted by remember(session) { mutableStateOf(false) }
    // Polling pauses while the app is in the background; the terminal shell stays attached.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // An open is the app coming back after a real absence; a rotation or a glance at another
    // app is the same visit. The rating ask waits for several.
    DisposableEffect(lifecycle) {
        val watch = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) rate.foreground()
            if (event == Lifecycle.Event.ON_STOP) rate.background()
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch) }
    }
    // A day spent on a router counts toward the ask, once per calendar day.
    LaunchedEffect(session) { if (session?.isConnected == true) rate.connected() }
    // A change the router kept arms the ask; one that failed or was rolled back disarms it.
    // A zone change rewrites every pause's end: the client list names them in Review, and its
    // expired-pause cleanup stands back while the change lands.
    LaunchedEffect(timeStore, inventory) {
        timeStore?.clientName = { mac -> inventory?.clients?.firstOrNull { it.mac.equals(mac, ignoreCase = true) }?.name }
        inventory?.holdPauseCleanup = { timeStore?.pauseCleanupHeld() == true }
    }
    // A schedule's Apply names its device with the names the Clients tab already has.
    LaunchedEffect(firewallStore, inventory) {
        firewallStore?.clientName = { mac -> inventory?.clients?.firstOrNull { it.mac.equals(mac, ignoreCase = true) }?.name }
    }
    // A port mapping names its device by address, with the names the Clients tab already has.
    LaunchedEffect(upnpStore, inventory) {
        upnpStore?.clientName = { ip -> inventory?.clients?.firstOrNull { it.ip == ip }?.name }
    }
    // Each usage read gives the Clients strip this month's earlier days, when nlbwmon counts by day.
    LaunchedEffect(usageStore, inventory) {
        usageStore?.onRead = { s -> inventory?.usePeriodBase(com.vivekkaushik.wrtpulse.ops.Usage.periodBase(s), s.clock) }
    }
    LaunchedEffect(wifiStore, lanStore, wanStore, routeStore, firewallStore, timeStore, upnpStore, usageStore, sqmStore, ddnsStore, dnsStore, dnsRecordsStore) {
        val hook: (Boolean) -> Unit = { kept -> rate.applied(kept) }
        wifiStore?.afterApply = hook
        lanStore?.afterApply = hook
        wanStore?.afterApply = hook
        routeStore?.afterApply = hook
        firewallStore?.afterApply = hook
        timeStore?.afterApply = hook
        upnpStore?.afterApply = hook
        usageStore?.afterApply = hook
        sqmStore?.afterApply = hook
        ddnsStore?.afterApply = hook
        dnsStore?.afterApply = hook
        dnsRecordsStore?.afterApply = hook
    }
    LaunchedEffect(telemetry) { telemetry?.let { t -> lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { t.run() } } }
    LaunchedEffect(inventory) { inventory?.let { inv -> lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { inv.run() } } }
    // User renames flow into the merge as overrides.
    LaunchedEffect(inventory) {
        if (inventory != null) {
            WrtRuntime.db.clientNames().all().collect { names ->
                inventory.nameOverrides = names.associate { it.mac to it.name }
                inventory.remerge()
            }
        }
    }
    LaunchedEffect(wifiStore) { wifiStore?.load() }
    // The log stream opens lazily, the first time its screen appears, then stays alive
    // across tab switches. Terminal shells are owned by TerminalSessions.
    // Switching routers replaces the holder; its shells must not outlive it.
    DisposableEffect(termSessions) { onDispose { termSessions?.closeAll() } }
    // Android cuts a backgrounded app's connections within seconds (#62): a shell lost while
    // the app was away opens again when it comes back.
    DisposableEffect(lifecycle, termSessions) {
        val watch = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) termSessions?.onForeground()
            if (event == Lifecycle.Event.ON_STOP) termSessions?.onBackground()
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch) }
    }
    LaunchedEffect(liveLogs, logsStarted) {
        if (logsStarted) liveLogs?.let { l -> lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { l.run() } }
    }
    var hostKeyRouter by remember { mutableStateOf("bpi-r3-lab") } // i18n-keep: the demo router's hostname

    // Main-scaffold state survives tab switches
    var tab by remember { mutableStateOf(MainTab.Dashboard) }
    var showSwitcher by remember { mutableStateOf(false) }
    var showDiff by remember { mutableStateOf(false) }
    var snippetsOpen by remember { mutableStateOf(false) }
    /** The Terminal took the bottom nav's row (landscape, or a tablet), so its keys run down to the nav bar. */
    var terminalNavHidden by remember { mutableStateOf(false) }
    var logsOpen by remember { mutableStateOf(false) }
    var diagnosticsOpen by remember { mutableStateOf(false) }
    var timeOpen by remember { mutableStateOf(false) }
    // The client whose bedtime schedule is open on the Clients tab, by MAC. Held here rather than
    // in the Clients screen so that a trip to System › Time and back finds it still open.
    var scheduleMac by remember(session) { mutableStateOf<String?>(null) }
    // Clients › Usage is open over the list.
    var usageOpen by remember(session) { mutableStateOf(false) }
    // The Clients list's own state (open card, filter, scroll) while a schedule covers it, so Back
    // returns to the list as it was. Dropped on a switch to another tab, as before.
    val clientsList = rememberSaveableStateHolder()
    var packagesOpen by remember { mutableStateOf(false) }
    var servicesOpen by remember { mutableStateOf(false) }
    var ledsOpen by remember { mutableStateOf(false) }
    var schedulesOpen by remember { mutableStateOf(false) }
    var journalOpen by remember { mutableStateOf(false) }
    // System › Alerts (#17): settings on this phone, per router identity; the demo's stay on screen.
    var alertsOpen by remember { mutableStateOf(false) }
    val alertStore = remember { com.vivekkaushik.wrtpulse.data.AlertStore.of(context) }
    // Bumped when the store changes (a toggle here, or a check in the background), so what is read from it is fresh.
    var alertTick by remember { mutableIntStateOf(0) }
    DisposableEffect(alertStore) {
        val l = alertStore.listen { alertTick++ }
        onDispose { alertStore.unlisten(l) }
    }
    var demoAlerts by remember {
        mutableStateOf(
            com.vivekkaushik.wrtpulse.ops.AlertSettings(
                enabled = setOf(
                    com.vivekkaushik.wrtpulse.ops.AlertKind.Offline,
                    com.vivekkaushik.wrtpulse.ops.AlertKind.NewDevice,
                    com.vivekkaushik.wrtpulse.ops.AlertKind.Flash,
                ),
            )
        )
    }
    // A new-device alert's tap and Block (#17): the card to open and the block review to show in Clients.
    var clientFocusMac by remember { mutableStateOf<String?>(null) }
    var blockReviewMac by remember { mutableStateOf<String?>(null) }
    // The Guest Wi-Fi tile's long press (#31): the sheet to open on the Dashboard.
    var openGuest by remember { mutableStateOf(false) }
    // This router's change journal (#25), newest first; the demo router's when there is no session.
    val journalEntries by remember(session) {
        session?.let { journalSink.entries(it.target.pinScope) } ?: kotlinx.coroutines.flow.flowOf(null)
    }.collectAsState(initial = null)
    var firmwareOpen by remember { mutableStateOf(false) }
    var resetOpen by remember { mutableStateOf(false) }
    var countryOpen by remember { mutableStateOf(false) }
    var sshKeysOpen by remember { mutableStateOf(false) }
    var rootPwOpen by remember { mutableStateOf(false) }
    var backupOpen by remember { mutableStateOf(false) }
    var aboutOpen by remember { mutableStateOf(false) }
    val clearSystem = {
        logsOpen = false; packagesOpen = false; diagnosticsOpen = false; timeOpen = false
        servicesOpen = false; ledsOpen = false; firmwareOpen = false; resetOpen = false
        schedulesOpen = false; journalOpen = false; alertsOpen = false
        countryOpen = false; sshKeysOpen = false; backupOpen = false; rootPwOpen = false; aboutOpen = false
    }
    // About opened from the router list, before any connection. Kept apart from aboutOpen so
    // closing one never touches what the System tab is showing.
    var aboutFromList by remember { mutableStateOf(false) }
    var pendingChanges by remember { mutableIntStateOf(3) }
    val termLines = remember { mutableStateListOf<TermLine>().apply { addAll(initialTerminalLines()) } }
    var termPending by remember { mutableStateOf("") }

    val activity = LocalActivity.current as FragmentActivity

    fun doConnect(entity: RouterEntity) {
        if (entity.host.contains('/')) {
            // A row written with a prefix on its address by an earlier build: mend it and knock on the address.
            val fixed = entity.copy(host = entity.host.substringBefore('/'))
            scope.launch { runCatching { WrtRuntime.db.routers().rehost(entity.id, fixed.host, entity.port) } }
            doConnect(fixed)
            return
        }
        val keyPem = runCatching { entity.privateKey?.let { WrtRuntime.vault.open(it) } }.getOrNull()
        val secret = runCatching { entity.credential?.let { WrtRuntime.vault.open(it) } }.getOrNull()
        flow.startSaved(entity)
        if (keyPem == null && secret == null) {
            // No stored credential (or the Keystore key changed): fall back to onboarding, prefilled.
            flow.password = ""
            flow.keyPem = null
            dest = Dest.Onboarding1
            return
        }
        flow.keyPem = keyPem
        flow.password = secret?.let { String(it, Charsets.UTF_8) } ?: ""
        connectingIdentity = entity.identity
        flow.connect(
            onFirstContact = { connectingIdentity = null; dest = Dest.Onboarding2 },
            onConnected = {
                connectingIdentity = null
                currentRouter = flow.routerName
                tab = if (pendingJoinPrimary != null) MainTab.Network else MainTab.Dashboard
                dest = Dest.Main
                val model = flow.board?.model.orEmpty()
                val summary = flow.board?.summary.orEmpty()
                scope.launch {
                    runCatching { WrtRuntime.db.routers().touch(entity.id, model, summary, System.currentTimeMillis() / 1000) }
                }
            },
            onKeyChanged = { connectingIdentity = null; hostKeyRouter = entity.host; dest = Dest.HostKey },
            save = false,
        )
    }

    /**
     * A second, short-lived session to a saved router on its own credentials — how the mesh
     * page reaches a node, or a node reaches its primary, without touching the session the
     * app is driving. One dial, a short timeout, and the caller closes it. Null when the row
     * has nothing to sign in with.
     */
    fun sideSession(entity: RouterEntity): RouterSession? {
        val keyPem = runCatching { entity.privateKey?.let { WrtRuntime.vault.open(it) } }.getOrNull()
        val secret = runCatching { entity.credential?.let { WrtRuntime.vault.open(it) } }.getOrNull()
        val auth: (suspend () -> com.vivekkaushik.wrtpulse.net.SshAuth) = when {
            keyPem != null -> ({ com.vivekkaushik.wrtpulse.net.SshAuth.PrivateKey(keyPem.copyOf()) })
            secret != null -> ({ com.vivekkaushik.wrtpulse.net.SshAuth.Password(String(secret, Charsets.UTF_8).toCharArray()) })
            else -> return null
        }
        return RouterSession(entity.sshTarget, WrtRuntime.client, auth, maxAttempts = 1, connectTimeoutMs = 6_000)
    }

    /**
     * [fromAlert]: the dial a notification's tap started. Any other connect is the user's own
     * choice of router, so a tap still waiting (its dial failed, or the screen-lock prompt was
     * cancelled) is dropped and can't take over a later, unrelated connect.
     */
    fun connectSaved(entity: RouterEntity, fromAlert: Boolean = false) {
        if (!fromAlert) AlertInbox.pending = null
        if (unlocked || !biometricEnabled || (entity.credential == null && entity.privateKey == null)) {
            doConnect(entity)
        } else {
            biometricUnlock(activity) { unlocked = true; doConnect(entity) }
        }
    }

    // A notification's tap (#17): open its router the way a tap on the list does (screen-lock
    // gate included), then the screen the alert is about. A router-level alert ends at the
    // connection: the dashboard, or the host-key screen when the key changed.
    var linkDialed by remember { mutableIntStateOf(0) }
    val inbox = AlertInbox.pending
    LaunchedEffect(inbox, savedRouters, dest) {
        val (seq, link) = inbox ?: return@LaunchedEffect
        val rows = savedRouters ?: return@LaunchedEffect
        // Never in the middle of onboarding or on the host-key screen.
        if (dest != Dest.RouterList && dest != Dest.Main) return@LaunchedEffect
        val row = rows.firstOrNull { it.identity == link.router }
        if (row == null) { AlertInbox.pending = null; return@LaunchedEffect }
        val s = WrtRuntime.session
        val live = s != null && s.isConnected && s.target.identity == row.identity
        when {
            live && dest == Dest.RouterList -> { currentRouter = row.name; dest = Dest.Main }
            live -> {
                AlertInbox.pending = null
                showSwitcher = false
                currentRouter = row.name
                clearSystem()
                when (link.target) {
                    com.vivekkaushik.wrtpulse.ops.LinkTarget.Router -> tab = MainTab.Dashboard
                    com.vivekkaushik.wrtpulse.ops.LinkTarget.GuestWifi -> { tab = MainTab.Dashboard; openGuest = true }
                    com.vivekkaushik.wrtpulse.ops.LinkTarget.Clients -> {
                        tab = MainTab.Clients; usageOpen = false; scheduleMac = null; clientFocusMac = link.mac
                    }
                    com.vivekkaushik.wrtpulse.ops.LinkTarget.Block -> {
                        tab = MainTab.Clients; usageOpen = false; scheduleMac = null
                        clientFocusMac = link.mac; blockReviewMac = link.mac
                    }
                    com.vivekkaushik.wrtpulse.ops.LinkTarget.Firmware -> { tab = MainTab.System; firmwareOpen = true }
                    com.vivekkaushik.wrtpulse.ops.LinkTarget.Packages -> { tab = MainTab.System; packagesOpen = true }
                    com.vivekkaushik.wrtpulse.ops.LinkTarget.Alerts -> { tab = MainTab.System; alertsOpen = true }
                }
            }
            linkDialed != seq && !flow.busy -> {
                linkDialed = seq
                pendingJoinPrimary = null
                // As the switcher does before connecting to another router.
                if (dest == Dest.Main) dest = Dest.RouterList
                connectSaved(row, fromAlert = true)
                if (link.target == com.vivekkaushik.wrtpulse.ops.LinkTarget.Router) AlertInbox.pending = null
            }
        }
    }

    // A subnet move on a primary has to take its nodes along: they hold static addresses in
    // its subnet and point at it as their gateway, so a node left behind is cut off.
    LaunchedEffect(lanStore, savedRouters) {
        val lan = lanStore ?: return@LaunchedEffect
        val me = savedRouters?.firstOrNull { it.identity == WrtRuntime.session?.target?.identity }
        lan.nodes = if (me == null) emptyList() else savedRouters.orEmpty().filter { it.meshPrimary == me.identity }
        lan.openNode = { node -> sideSession(node) }
        lan.nodeMoved = { node, host -> runCatching { WrtRuntime.db.routers().rehost(node.id, host, node.port) } }
    }

    // What shows behind the system bars: the status bar's strip continues the top of the
    // screen, the navigation bar's its bottom. The Terminal is dark in both themes, so its
    // status bar sits on the terminal's own bar colour, and its navigation bar does too once
    // the keys have taken the bottom nav's row.
    val onTerminal = dest == Dest.Main && tab == MainTab.Terminal
    val backdropTop = when {
        dest == Dest.HostKey -> Wrt.DangerBg
        onTerminal -> Wrt.TermBarBg
        dest == Dest.Main -> Wrt.BgBar
        else -> Wrt.BgScreen
    }
    val backdropBottom = when {
        dest == Dest.HostKey -> Wrt.DangerBg
        onTerminal && terminalNavHidden -> Wrt.TermBarBg
        dest == Dest.Main && !LocalWindowLayout.current.tablet -> Wrt.BgBar
        else -> Wrt.BgScreen
    }
    // The bar icons follow what is behind them rather than the theme alone: dark icons on a
    // light bar, and light ones over the Terminal even when the rest of the app is light.
    val statusOnDark = backdropTop.isDark()
    val navOnDark = backdropBottom.isDark()
    LaunchedEffect(statusOnDark, navOnDark) {
        activity.enableEdgeToEdge(statusBarStyle = barStyle(statusOnDark), navigationBarStyle = barStyle(navOnDark))
    }

    Box(Modifier.fillMaxSize().background(backdropBottom)) {
        Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(backdropTop))
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
            when (dest) {
                Dest.Onboarding1 -> OnboardingConnectScreen(
                    flow = flow,
                    onFirstContact = { dest = Dest.Onboarding2 },
                    onConnected = { dest = Dest.Onboarding3 },
                    onKeyChanged = { hostKeyRouter = flow.target.host; dest = Dest.HostKey },
                    // A first-run user has nowhere to go back to; one adding another router does —
                    // the dashboard they came from, or the list.
                    onBack = when {
                        canReturnToMain -> { { dest = Dest.Main } }
                        hasSavedRouters -> { { dest = Dest.RouterList } }
                        else -> null
                    },
                )
                Dest.Onboarding2 -> OnboardingFingerprintScreen(
                    flow = flow,
                    onConfirm = {
                        flow.confirmFirstContact(
                            onConnected = { dest = Dest.Onboarding3 },
                            onFailed = { dest = Dest.Onboarding1 },
                        )
                    },
                    onBack = { flow.rejectFirstContact(); dest = Dest.Onboarding1 },
                )
                Dest.Onboarding3 -> OnboardingSshKeyScreen(
                    flow = flow,
                    routerSummary = flow.board?.let { b ->
                        listOf(flow.routerName, b.summary).filter { it.isNotBlank() }.joinToString(" · ")
                    },
                    onFinish = {
                        currentRouter = flow.routerName
                        tab = if (pendingJoinPrimary != null) MainTab.Network else MainTab.Dashboard
                        dest = Dest.Main
                    },
                )
                Dest.Boot -> Box(Modifier.fillMaxSize().background(Wrt.BgScreen))
                Dest.RouterList -> if (aboutFromList) {
                    AboutScreen(onBack = { aboutFromList = false }, onRate = rateOnPlay)
                } else RouterListScreen(
                    onAbout = { aboutFromList = true },
                    pinned = pinnedGroups,
                    onTogglePin = { g ->
                        pinnedGroups = if (g in pinnedGroups) pinnedGroups - g else pinnedGroups + g
                        prefs.edit().putStringSet("pinned_groups", pinnedGroups).apply() // i18n-keep: a prefs key
                    },
                    saved = savedRouters,
                    connectedIdentity = if (WrtRuntime.session?.isConnected == true) WrtRuntime.session?.target?.identity else null,
                    connectingIdentity = if (flow.busy) connectingIdentity else null,
                    error = flow.error,
                    onOpenRouter = { r ->
                        when (r.status) {
                            RouterStatus.Online -> {
                                AlertInbox.pending = null
                                currentRouter = r.name; tab = MainTab.Dashboard; dest = Dest.Main
                            }
                            RouterStatus.Reconnecting -> { hostKeyRouter = r.name; dest = Dest.HostKey }
                            RouterStatus.Offline, RouterStatus.Saved -> {}
                        }
                    },
                    onOpenSaved = { e ->
                        // A tap on the list is the user's own choice of router, not the guide's
                        // and not an earlier alert's.
                        pendingJoinPrimary = null
                        AlertInbox.pending = null
                        if (WrtRuntime.session?.isConnected == true && WrtRuntime.session?.target?.identity == e.identity) {
                            currentRouter = e.name
                            tab = MainTab.Dashboard
                            dest = Dest.Main
                        } else {
                            connectSaved(e)
                        }
                    },
                    onAdd = { pendingJoinPrimary = null; flow.startNew(); dest = Dest.Onboarding1 },
                    onEdit = { e, name, host, port, group ->
                        scope.launch {
                            runCatching {
                                val dao = WrtRuntime.db.routers()
                                if (name != e.name) dao.rename(e.id, name)
                                // Local only: this moves where the app knocks. The router's
                                // own address is changed from Network · LAN, which is a
                                // different thing and says so in the dialog.
                                if (host != e.host || port != e.port) dao.rehost(e.id, host, port)
                                if (group != e.groupName) dao.setGroup(e.id, group)
                            }
                        }
                        // The top bar shows the name of the router in hand, and it is not
                        // rebuilt from the saved row, so it has to be told.
                        if (currentRouter == e.name) currentRouter = name
                    },
                    snippetCounts = savedSnippets.mapNotNull { it.routerIdentity }.groupingBy { it }.eachCount(),
                    onDelete = { e ->
                        // Local only: the row, its sealed credential, its pinned host key, its
                        // recent Diagnostics targets and the terminal snippets kept for it alone
                        // go; the router is never touched. RouterList spells that out before
                        // confirming.
                        scope.launch {
                            runCatching { WrtRuntime.db.routers().delete(e.id) }
                            runCatching { WrtRuntime.hostKeys.forget(e.sshTarget) }
                            runCatching { snippetStore.forgetRouter(e.identity) }
                            runCatching { WrtRuntime.db.journal().deleteForRouter(e.identity) }
                            runCatching { WrtRuntime.db.knownMacs().deleteForRouter(e.identity) }
                            // Its alerts go too; with none left anywhere, the background job stops.
                            alertStore.forget(e.identity)
                            // Its widgets (#22) fall back to "no router"; with no alert and no widget left, the job stops.
                            com.vivekkaushik.wrtpulse.widget.WidgetStore.of(context).forgetRouter(e.identity)
                            com.vivekkaushik.wrtpulse.data.WorkAlertScheduler.sync(context)
                            WrtRuntime.io.launch { runCatching { com.vivekkaushik.wrtpulse.widget.WrtWidget.redraw(context.applicationContext) } }
                        }
                        prefs.edit { remove(RecentTargets.key(e.sshTarget.pinScope)) }
                    },
                )
                Dest.HostKey -> {
                    val change = flow.keyChange
                    if (change != null) HostKeyScreen(
                        routerName = change.target.host,
                        savedKey = change.saved.sha256Fingerprint,
                        presentedKey = change.presented.sha256Fingerprint,
                        savedLabel = stringResource(R.string.hostkey_saved),
                        subtitle = stringResource(R.string.hostkey_subtitle, change.target.host),
                        onDisconnect = { flow.dropChangedKey(); dest = Dest.Onboarding1 },
                        onTrust = {
                            flow.trustChangedKey(
                                onConnected = { currentRouter = flow.routerName; tab = MainTab.Dashboard; dest = Dest.Main },
                                onFailed = { dest = Dest.Onboarding1 },
                            )
                        },
                    ) else HostKeyScreen(
                        routerName = hostKeyRouter,
                        onDisconnect = { dest = Dest.RouterList },
                        onTrust = { currentRouter = hostKeyRouter; tab = MainTab.Dashboard; dest = Dest.Main },
                    )
                }
                Dest.Main -> CompositionLocalProvider(LocalLiveTelemetry provides telemetry) { BoxWithConstraints(Modifier.fillMaxSize()) {
                    val tablet = LocalWindowLayout.current.tablet
                    // In landscape the Terminal's key rows plus the nav bar leave the output
                    // pane nothing, so the nav gives up its row first. Measured before the nav
                    // is dropped, so the two cannot flip each other back and forth. On a tablet
                    // the Terminal draws the rail itself, above keys that take the whole width.
                    val terminalNeedsTheRow = tab == MainTab.Terminal &&
                        (tablet || maxHeight - WrtBottomNavHeight < TerminalRoomyHeight)
                    // The backdrop under the navigation bar is drawn outside this box.
                    SideEffect { terminalNavHidden = terminalNeedsTheRow }
                    val navShown = !(tab == MainTab.Network && networkFullScreen) && !terminalNeedsTheRow
                    val pickTab = { picked: MainTab ->
                        // Clients again while a schedule is open goes back to the list.
                        if (picked == MainTab.Clients && tab == MainTab.Clients) { scheduleMac = null; if (usageStore?.applying != true) usageOpen = false }
                        if (picked != MainTab.Clients) clientsList.removeState("clients") // i18n-keep: a saved-state key
                        if (picked != MainTab.System) clearSystem()
                        tab = picked
                    }
                    if (navShown && tablet) WrtNavRail(tab, pickTab)
                    Column(Modifier.fillMaxSize().padding(start = if (navShown && tablet) WrtNavRailWidth else 0.dp)) {
                        // The page ends at the keyboard's top edge while the keyboard is open,
                        // so a field low on it can be scrolled clear (#83). Only the page is
                        // shortened: the nav stays where it is, behind the keyboard, and its
                        // height comes off what the page gives up. The Terminal keeps its full
                        // height. Its snippet search raises the keyboard too, and a shorter
                        // pane would squeeze the key rows and resize the live shell's pty.
                        val keyboardRoom = if (tab == MainTab.Terminal) Modifier
                            else Modifier.makeRoomForKeyboard(alreadyCovered = if (navShown && !tablet) WrtBottomNavHeight else 0.dp)
                        Box(Modifier.weight(1f).then(keyboardRoom)) {
                            when (tab) {
                                MainTab.Dashboard -> DashboardScreen(
                                    ticker = ticker,
                                    live = telemetry,
                                    inventory = inventory,
                                    ops = routerOps,
                                    guest = guestStore,
                                    iot = iotStore,
                                    board = flow.board,
                                    nodeOf = savedEntity?.meshPrimary?.let { id ->
                                        val primary = savedRouters?.firstOrNull { it.identity == id }
                                        com.vivekkaushik.wrtpulse.ui.screens.NodeOf(
                                            primaryName = primary?.name,
                                            openPrimary = primary?.let { p -> { connectSaved(p) } },
                                        )
                                    },
                                    routerName = currentRouter,
                                    onRouterTap = { showSwitcher = true },
                                    rateAsk = if (!rate.fromPlay) null else RateAsk(
                                        due = rate.due(),
                                        meta = RateAsk.meta(rate.installedDate, savedRouters?.size ?: 0),
                                        onShown = { rate.shown() },
                                        onRate = { rate.retire(); RatePrompt.openListing(context) },
                                        onReport = { rate.retire(); uriHandler.openUri(AppLinks.newIssue()) },
                                        onDecline = { rate.retire() },
                                    ),
                                    rootNudge = rootPwStore?.let { store ->
                                        val identity = session?.target?.identity
                                        RootNudgeAsk(
                                            key = identity.orEmpty(),
                                            show = rootNudge.shows(identity, store.status),
                                            onSet = { tab = MainTab.System; rootPwOpen = true },
                                            onDismiss = { identity?.let { rootNudge.dismiss(it) } },
                                        )
                                    },
                                    openGuest = openGuest,
                                    onGuestOpened = { openGuest = false },
                                )
                                MainTab.Network -> WifiSection(
                                    ticker = ticker,
                                    store = wifiStore,
                                    lan = lanStore,
                                    wan = wanStore,
                                    firewall = firewallStore,
                                    routes = routeStore,
                                    wireguard = wgStore,
                                    upnp = upnpStore,
                                    adblock = adblockStore,
                                    linkTest = linkTestStore,
                                    sqm = sqmStore,
                                    ddns = ddnsStore,
                                    dns = dnsStore,
                                    dnsRecords = dnsRecordsStore,
                                    live = telemetry,
                                    liveLatencyMs = telemetry?.latencyMs,
                                    routerName = currentRouter,
                                    pendingCount = wifiStore?.pendingCount ?: pendingChanges,
                                    onRouterTap = { showSwitcher = true },
                                    onReviewApply = { showDiff = true },
                                    onRevert = { wifiStore?.revert() ?: run { pendingChanges = 0 } },
                                    // A subnet change took the session with it. The saved
                                    // entry follows the router to its new address, and the
                                    // user goes back to the list to reconnect there — the
                                    // app cannot reach the old address any more. The pinned
                                    // host key belongs to the entry, not the address, so it
                                    // follows too and reconnecting is not a first contact.
                                    onLanMoved = { host ->
                                        val entity = savedRouters?.firstOrNull {
                                            it.identity == WrtRuntime.session?.target?.identity
                                        }
                                        scope.launch {
                                            entity?.let {
                                                runCatching { WrtRuntime.db.routers().rehost(it.id, host, it.port) }
                                            }
                                            runCatching { WrtRuntime.session?.disconnect() }
                                            WrtRuntime.session = null
                                            networkFullScreen = false
                                            returnToMain = false
                                            tab = MainTab.Dashboard
                                            dest = Dest.RouterList
                                        }
                                    },
                                    onFullScreen = { networkFullScreen = it },
                                    meshHooks = com.vivekkaushik.wrtpulse.ui.screens.MeshHooks(
                                        store = meshStore,
                                        backup = backupStore,
                                        saved = savedRouters.orEmpty(),
                                        current = savedEntity,
                                        newJoin = { primary ->
                                            joiningPrimary = primary.identity
                                            val live = WrtRuntime.session
                                            val row = savedEntity
                                            val profile = primary.meshProfile?.let { blob ->
                                                runCatching { String(WrtRuntime.vault.open(blob), Charsets.UTF_8) }.getOrNull()
                                            }?.let { com.vivekkaushik.wrtpulse.ops.MeshProfile.fromJson(it) }
                                            if (live == null || row == null || profile == null) null
                                            else com.vivekkaushik.wrtpulse.data.MeshJoin(
                                                session = live,
                                                client = WrtRuntime.client,
                                                initialProfile = profile,
                                                entity = row,
                                                backups = File(context.filesDir, "backups"), // i18n-keep: a directory name
                                                existingKeyPem = runCatching { row.privateKey?.let { WrtRuntime.vault.open(it) } }.getOrNull(),
                                                defaultName = resources.getString(
                                                    R.string.addnode_default_name,
                                                    com.vivekkaushik.wrtpulse.ops.MeshOps.defaultNodeNumber(savedRouters.orEmpty().count { it.meshPrimary == primary.identity }),
                                                ),
                                                blankName = resources.getString(R.string.addnode_blank_name),
                                            )
                                        },
                                        // The row follows the node: its new address, its mesh
                                        // membership, and the key the join installed. A rollback
                                        // moves it back; the key stays, since authorized_keys is
                                        // not part of what the node restores.
                                        persist = { outcome ->
                                            val row = savedEntity ?: return@MeshHooks
                                            val dao = WrtRuntime.db.routers()
                                            runCatching {
                                                dao.rehost(row.id, outcome.host, row.port)
                                                outcome.installedKeyPem?.let { dao.setPrivateKey(row.id, WrtRuntime.vault.seal(it)) }
                                                if (outcome.joined) {
                                                    dao.setMesh(row.id, joiningPrimary, outcome.backhaul.uci, outcome.snapshot, outcome.meshMac)
                                                } else {
                                                    dao.setMesh(row.id, null, null, null, null)
                                                }
                                            }
                                        },
                                        // The node answers at its new address now. The old
                                        // session died with the reload; the row already points
                                        // at the new place, so the ordinary reconnect finds it.
                                        onJoined = { row ->
                                            scope.launch {
                                                runCatching { WrtRuntime.session?.disconnect() }
                                                WrtRuntime.session = null
                                                networkFullScreen = false
                                                tab = MainTab.Dashboard
                                                val fresh = runCatching { WrtRuntime.db.routers().byIdentity(row.identity) }.getOrNull() ?: row
                                                dest = Dest.RouterList
                                                connectSaved(fresh)
                                            }
                                        },
                                        // Like the LAN move: the router is rebooting to its old
                                        // config at its old address, so the entry follows and
                                        // the user reconnects from the list.
                                        onLeft = { lan ->
                                            val row = savedEntity
                                            scope.launch {
                                                row?.let {
                                                    val dao = WrtRuntime.db.routers()
                                                    runCatching { dao.setMesh(it.id, null, null, null, null) }
                                                    if (lan != null) runCatching { dao.rehost(it.id, lan.substringBefore('/'), it.port) }
                                                }
                                                if (lan != null) {
                                                    runCatching { WrtRuntime.session?.disconnect() }
                                                    WrtRuntime.session = null
                                                    networkFullScreen = false
                                                    returnToMain = false
                                                    tab = MainTab.Dashboard
                                                    dest = Dest.RouterList
                                                }
                                            }
                                        },
                                        onOpenRouter = { e ->
                                            if (WrtRuntime.session?.target?.identity != e.identity) {
                                                networkFullScreen = false
                                                connectSaved(e)
                                            }
                                        },
                                        onConnectToJoin = { node, primary ->
                                            pendingJoinPrimary = primary.identity
                                            networkFullScreen = false
                                            dest = Dest.RouterList
                                            connectSaved(node)
                                        },
                                        onAddRouterToJoin = { primary ->
                                            pendingJoinPrimary = primary.identity
                                            networkFullScreen = false
                                            returnToMain = true
                                            flow.startNew()
                                            dest = Dest.Onboarding1
                                        },
                                        // Only a router other than the primary itself can join it.
                                        pendingJoin = pendingJoinPrimary
                                            ?.takeIf { it != savedEntity?.identity }
                                            ?.let { id -> savedRouters?.firstOrNull { it.identity == id } },
                                        consumePendingJoin = { pendingJoinPrimary = null },
                                        newSetup = {
                                            WrtRuntime.session?.let { com.vivekkaushik.wrtpulse.data.NodeSetup(it, WrtRuntime.hostKeys) }
                                        },
                                        // A router with no row yet: the join gets a stand-in
                                        // entity carrying the identity the setup chose, and the
                                        // profile straight from this primary, live.
                                        newJoinVia = { setup ->
                                            val jump = setup.jump
                                            val ms = meshStore
                                            val profile = ms?.profile ?: ms?.takeIf { it.loaded }?.profileFrom()
                                            if (jump == null || profile == null) null
                                            else com.vivekkaushik.wrtpulse.data.MeshJoin(
                                                session = jump,
                                                client = WrtRuntime.client,
                                                initialProfile = profile,
                                                entity = RouterEntity(
                                                    name = resources.getString(R.string.addnode_blank_name),
                                                    host = jump.target.host, port = 22, username = "root", // i18n-keep: the router's login
                                                    model = setup.board?.model.orEmpty(), summary = setup.board?.summary.orEmpty(),
                                                    credential = null, lastSeenEpoch = System.currentTimeMillis() / 1000,
                                                    identity = setup.identity,
                                                ),
                                                backups = File(context.filesDir, "backups"), // i18n-keep: a directory name
                                                existingKeyPem = null,
                                                defaultName = resources.getString(
                                                    R.string.addnode_default_name,
                                                    com.vivekkaushik.wrtpulse.ops.MeshOps.defaultNodeNumber(savedRouters.orEmpty().count { it.meshPrimary == savedEntity?.identity }),
                                                ),
                                                blankName = resources.getString(R.string.addnode_blank_name),
                                            )
                                        },
                                        persistVia = { setup, join, outcome ->
                                            val dao = WrtRuntime.db.routers()
                                            val primaryId = savedEntity?.identity
                                            runCatching {
                                                val existing = dao.byIdentity(setup.identity)
                                                if (!outcome.joined) {
                                                    // Rolled back: it is a factory router on a cable again, not a saved one.
                                                    existing?.let { dao.delete(it.id) }
                                                    WrtRuntime.hostKeys.forget(com.vivekkaushik.wrtpulse.net.SshTarget("x", 22, "root", setup.identity)) // i18n-keep-all: a host and login, never shown
                                                    return@runCatching
                                                }
                                                val id = existing?.id ?: dao.upsert(
                                                    RouterEntity(
                                                        name = join.name.trim().ifEmpty { resources.getString(R.string.addnode_blank_name) },
                                                        host = outcome.host, port = 22, username = "root", // i18n-keep: the router's login
                                                        model = setup.board?.model.orEmpty(), summary = setup.board?.summary.orEmpty(),
                                                        credential = null, lastSeenEpoch = System.currentTimeMillis() / 1000,
                                                        identity = setup.identity,
                                                    )
                                                )
                                                dao.rehost(id, outcome.host, 22)
                                                outcome.installedKeyPem?.let { dao.setPrivateKey(id, WrtRuntime.vault.seal(it)) }
                                                dao.setMesh(id, primaryId, outcome.backhaul.uci, outcome.snapshot, outcome.meshMac)
                                            }
                                        },
                                        // The snapshot Leave mesh would restore: the newest
                                        // archive of this router on the phone, which for a join
                                        // this app ran is the one taken just before it.
                                        markNode = { node, primary, backhaul, mac ->
                                            val tag = com.vivekkaushik.wrtpulse.data.ConfigArchive.tag(node.sshTarget)
                                            val snapshot = backupStore?.local?.firstOrNull { it.tag == tag }?.file?.name
                                            val dao = WrtRuntime.db.routers()
                                            runCatching {
                                                dao.setMesh(node.id, primary.identity, backhaul.uci, snapshot, mac)
                                                dao.setMeshProfile(node.id, null)
                                            }
                                        },
                                        adoptPeer = { node, mac ->
                                            runCatching {
                                                WrtRuntime.db.routers().setMesh(node.id, node.meshPrimary, node.meshBackhaul, node.meshSnapshot, mac)
                                            }
                                        },
                                        // A short-lived session to the primary, on its own saved
                                        // credentials, with one dial and a short timeout: from
                                        // behind the node's WAN cable it answers; otherwise this
                                        // gives up in seconds and the stored copy stands.
                                        openNode = { node -> sideSession(node) },
                                        refreshProfile = { primary ->
                                            val probe = sideSession(primary)
                                            if (probe == null) null else {
                                                var got: com.vivekkaushik.wrtpulse.ops.MeshProfile? = null
                                                val reader = com.vivekkaushik.wrtpulse.data.MeshStore(probe)
                                                reader.nodeEntities = savedRouters.orEmpty().filter { it.meshPrimary == primary.identity }
                                                reader.profileSink = { got = it }
                                                runCatching { reader.load() }
                                                runCatching { probe.disconnect() }
                                                got?.let { fresh ->
                                                    val sealed = WrtRuntime.vault.seal(fresh.toJson().toByteArray(Charsets.UTF_8))
                                                    runCatching { WrtRuntime.db.routers().setMeshProfile(primary.id, sealed) }
                                                }
                                                got
                                            }
                                        },
                                    ),
                                )
                                MainTab.Clients -> {
                                    val twoPanes = LocalWindowLayout.current.twoPanes
                                    val sub: (@Composable () -> Unit)? = if (usageOpen) {
                                        {
                                            UsageScreen(
                                                store = usageStore,
                                                clients = inventory?.clients.orEmpty(),
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = { usageOpen = false },
                                            )
                                        }
                                    } else scheduleMac?.let { mac ->
                                        {
                                            ScheduleScreen(
                                                mac = mac,
                                                client = inventory?.clients?.firstOrNull { it.mac.equals(mac, ignoreCase = true) },
                                                store = firewallStore,
                                                time = timeStore,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = { scheduleMac = null },
                                                // The router's clock decides: its zone and NTP are set in System › Time.
                                                onOpenTime = { tab = MainTab.System; clearSystem(); timeOpen = true },
                                                onApplied = { inventory?.tickOnce() },
                                            )
                                        }
                                    }
                                    if (!twoPanes && sub != null) {
                                        sub()
                                    } else {
                                        clientsList.SaveableStateProvider("clients") { ClientsScreen( // i18n-keep: a saved-state key
                                            ticker = ticker,
                                            live = inventory,
                                            liveLatencyMs = telemetry?.latencyMs,
                                            routerName = currentRouter,
                                            onRouterTap = { showSwitcher = true },
                                            onRename = { mac, name ->
                                                scope.launch {
                                                    runCatching {
                                                        WrtRuntime.db.clientNames()
                                                            .upsert(com.vivekkaushik.wrtpulse.db.ClientName(mac, name))
                                                    }
                                                }
                                            },
                                            onSchedule = { usageOpen = false; scheduleMac = it.mac },
                                            onUsage = { scheduleMac = null; usageOpen = true },
                                            loadPeriodBase = { reread -> if (reread) usageStore?.load() else usageStore?.loadOnce() },
                                            focusMac = clientFocusMac,
                                            onFocusConsumed = { clientFocusMac = null },
                                            blockReviewMac = blockReviewMac,
                                            onBlockReviewClosed = { blockReviewMac = null },
                                            detail = if (twoPanes) sub else null,
                                            onClientSelected = { usageOpen = false; scheduleMac = null },
                                        ) }
                                    }
                                }
                                MainTab.Terminal -> {
                                    LaunchedEffect(termSessions) { termSessions?.openIfEmpty() }
                                    // Snippets kept "only for" a router key on the identity its pins use.
                                    val snippetScope = session?.target?.pinScope
                                    TerminalScreen(
                                        sessions = termSessions,
                                        routerName = currentRouter,
                                        lines = termLines,
                                        pendingCommand = termPending,
                                        snippetsOpen = snippetsOpen,
                                        onToggleSnippets = { snippetsOpen = it },
                                        // Both go through the shell's own send, as the keys do; with no
                                        // shell (the design-time screen) they only fill the prompt.
                                        onInsertSnippet = { cmd ->
                                            val live = termSessions
                                            if (live?.current != null) live.insert(cmd)
                                            else termPending = SnippetKeys.insert(cmd).orEmpty()
                                            snippetsOpen = false
                                        },
                                        onRunSnippet = { cmd ->
                                            val live = termSessions
                                            if (live?.current != null) live.run(cmd)
                                            else { termPending = SnippetKeys.insert(cmd).orEmpty(); true }
                                        },
                                        canRunSnippet = {
                                            val live = termSessions
                                            live == null || live.current == null || live.canRun()
                                        },
                                        snippets = SnippetSearch.forRouter(savedSnippets, snippetScope),
                                        snippetScope = snippetScope,
                                        // In the app's scope, so closing the dialog mid-save can't
                                        // cancel it; the dialog waits for the answer.
                                        onSaveSnippet = { draft -> scope.async { snippetStore.save(draft) }.await() },
                                        onDeleteSnippet = { s -> scope.launch { runCatching { snippetStore.delete(s.id) } } },
                                        onTab = pickTab,
                                        splitKeys = splitKeys,
                                        onSplitKeys = { split ->
                                            splitKeys = split
                                            prefs.edit().putBoolean("split_keyboard", split).apply() // i18n-keep: a prefs key
                                        },
                                    )
                                }
                                MainTab.System -> {
                                    val twoPanes = LocalWindowLayout.current.twoPanes
                                    val activeSystem = when {
                                        aboutOpen -> R.string.system_row_about
                                        sshKeysOpen -> R.string.system_row_ssh_keys
                                        rootPwOpen -> R.string.system_row_root_password
                                        backupOpen -> R.string.backup_title
                                        countryOpen -> R.string.system_row_country
                                        resetOpen -> R.string.system_row_reset
                                        firmwareOpen -> R.string.system_row_firmware
                                        servicesOpen -> R.string.services_title
                                        alertsOpen -> R.string.system_row_alerts
                                        journalOpen -> R.string.system_row_journal
                                        schedulesOpen && !timeOpen -> R.string.system_row_schedules
                                        ledsOpen -> R.string.system_row_leds
                                        packagesOpen -> R.string.system_row_packages
                                        timeOpen -> R.string.system_row_time
                                        diagnosticsOpen -> R.string.system_row_diagnostics
                                        logsOpen -> R.string.system_row_logs
                                        !twoPanes -> null
                                        telemetry != null -> R.string.backup_title
                                        else -> R.string.system_row_about
                                    }
                                    val detail: @Composable () -> Unit = {
                                        if (aboutOpen || (twoPanes && activeSystem == R.string.system_row_about)) {
                                            AboutScreen(
                                                onBack = if (twoPanes) null else { { aboutOpen = false } },
                                                onRate = rateOnPlay,
                                                split = !twoPanes && LocalWindowLayout.current.twoPanes,
                                            )
                                        } else if (sshKeysOpen) {
                                            SshKeysScreen(
                                                store = sshKeyStore,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = if (twoPanes && !rootPwOpen) null else { { sshKeysOpen = false } },
                                                importStore = keyImportStore,
                                                routerName = currentRouter,
                                            )
                                        } else if (rootPwOpen) {
                                            RootPasswordScreen(
                                                store = rootPwStore,
                                                routerName = currentRouter,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = if (twoPanes) null else { { rootPwOpen = false } },
                                                onOpenSshKeys = { sshKeysOpen = true },
                                            )
                                        } else if (backupOpen || (twoPanes && activeSystem == R.string.backup_title)) {
                                            BackupScreen(
                                                store = backupStore,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = if (twoPanes) null else { { backupOpen = false } },
                                                onAutoBackup = { on ->
                                                    backupStore?.autoBackup = on
                                                    prefs.edit().putBoolean("auto_backup", on).apply() // i18n-keep: a prefs key
                                                },
                                            )
                                        } else if (countryOpen) {
                                            CountryScreen(
                                                store = wifiStore,
                                                onBack = if (twoPanes) null else { { countryOpen = false } },
                                            )
                                        } else if (resetOpen) {
                                            FactoryResetScreen(
                                                store = resetStore,
                                                onBack = if (twoPanes) null else { { resetOpen = false } },
                                            )
                                        } else if (firmwareOpen) {
                                            FirmwareScreen(
                                                store = firmwareStore,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = if (twoPanes) null else { { firmwareOpen = false } },
                                            )
                                        } else if (servicesOpen) {
                                            ServicesScreen(
                                                store = serviceStore,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = if (twoPanes) null else { { servicesOpen = false } },
                                            )
                                        } else if (alertsOpen) {
                                            val ident = session?.target?.identity
                                            val demo = session == null
                                            val stored = remember(alertTick, ident) { ident?.let { alertStore.settings(it) } }
                                            val alertState = remember(alertTick, ident) { ident?.let { alertStore.state(it) } }
                                            // owut decides whether the firmware alert is offered: asked once per visit.
                                            var owut by remember(session) {
                                                mutableStateOf(if (demo) true else ident?.let { alertStore.snapshot(it)?.owut })
                                            }
                                            LaunchedEffect(session) {
                                                val s = session ?: return@LaunchedEffect
                                                runCatching { s.exec(com.vivekkaushik.wrtpulse.ops.Commands.DETECT_UPGRADE_TOOL) }.getOrNull()
                                                    ?.takeIf { it.ok }?.let { owut = it.stdout.trim() == "owut" } // i18n-keep: the tool's name, as the router prints it
                                            }
                                            val net = remember(alertTick, session) {
                                                session?.let { com.vivekkaushik.wrtpulse.data.AlertNet.view(context) }
                                            }
                                            com.vivekkaushik.wrtpulse.ui.screens.AlertsScreen(
                                                routerName = currentRouter,
                                                routerHost = session?.target?.host ?: "192.168.1.1",
                                                settings = if (demo) demoAlerts else stored ?: com.vivekkaushik.wrtpulse.ops.AlertSettings(),
                                                onSettings = { next ->
                                                    if (demo) demoAlerts = next
                                                    else if (ident != null) {
                                                        alertStore.setSettings(ident, next)
                                                        // Every alert off on every router cancels the job outright.
                                                        com.vivekkaushik.wrtpulse.data.WorkAlertScheduler.sync(context)
                                                    }
                                                },
                                                owut = owut,
                                                state = alertState,
                                                net = net,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                demo = demo,
                                                onBack = if (twoPanes) null else { { alertsOpen = false } },
                                                onCheckNow = { com.vivekkaushik.wrtpulse.data.WorkAlertScheduler(context).checkNow() },
                                            )
                                        } else if (journalOpen) {
                                            com.vivekkaushik.wrtpulse.ui.screens.JournalScreen(
                                                entries = if (session == null) remember(resources) { com.vivekkaushik.wrtpulse.data.Demo.journal(java.lang.System.currentTimeMillis()) { it.resolve(resources) } } else journalEntries,
                                                routerName = currentRouter,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                demo = session == null,
                                                onBack = if (twoPanes) null else { { journalOpen = false } },
                                            )
                                        } else if (schedulesOpen && !timeOpen) {
                                            CronScreen(
                                                store = cronStore,
                                                time = timeStore,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = if (twoPanes) null else { { schedulesOpen = false } },
                                                onOpenTime = { timeOpen = true },
                                            )
                                        } else if (ledsOpen) {
                                            LedsScreen(
                                                store = ledStore,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = if (twoPanes) null else { { ledsOpen = false } },
                                            )
                                        } else if (packagesOpen) {
                                            PackagesScreen(
                                                store = packageStore,
                                                live = telemetry,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = if (twoPanes) null else { { packagesOpen = false } },
                                            )
                                        } else if (timeOpen) {
                                            TimeScreen(
                                                store = timeStore,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = if (twoPanes && !schedulesOpen) null else { { timeOpen = false } },
                                            )
                                        } else if (diagnosticsOpen) {
                                            DiagnosticsScreen(
                                                store = diagStore,
                                                latencyMs = telemetry?.latencyMs ?: ticker.latencyMs,
                                                onBack = if (twoPanes) null else { { diagnosticsOpen = false } },
                                            )
                                        } else if (logsOpen) {
                                            LaunchedEffect(Unit) { logsStarted = true }
                                            LogsScreen(
                                                ticker = ticker,
                                                live = liveLogs,
                                                liveLatencyMs = telemetry?.latencyMs,
                                                routerName = currentRouter,
                                                onRouterTap = { showSwitcher = true },
                                                kernel = kernelLog,
                                                source = logSource,
                                                onSource = { logSource = it },
                                            )
                                        }
                                    }
                                    val list: @Composable () -> Unit = {
                                        SystemScreen(
                                            ticker = ticker,
                                            live = telemetry,
                                            board = flow.board,
                                            country = wifiStore?.radios?.firstOrNull { it.country.isNotBlank() }?.country,
                                            sshKeyInstalled = if (telemetry != null) {
                                                savedRouters?.firstOrNull { it.identity == WrtRuntime.session?.target?.identity }
                                                    ?.privateKey != null
                                            } else null,
                                            biometricEnabled = if (telemetry != null) biometricEnabled else null,
                                            onBiometricToggle = { on ->
                                                biometricEnabled = on
                                                prefs.edit().putBoolean("biometric_gate", on).apply() // i18n-keep: a prefs key
                                            },
                                            // Recomposes in place: nothing is recreated, the session stays.
                                            theme = WrtTheme.choice,
                                            onTheme = { choice ->
                                                WrtTheme.choice = choice
                                                ThemePrefs.save(prefs, choice)
                                            },
                                            packages = packageStore,
                                            services = serviceStore,
                                            leds = ledStore,
                                            cron = cronStore,
                                            backups = backupStore,
                                            time = timeStore,
                                            routerName = currentRouter,
                                            onRouterTap = { showSwitcher = true },
                                            onOpenLogs = { clearSystem(); logsOpen = true },
                                            onOpenDiagnostics = { clearSystem(); diagnosticsOpen = true },
                                            onOpenTime = { clearSystem(); timeOpen = true },
                                            onOpenPackages = { clearSystem(); packagesOpen = true },
                                            onOpenServices = { clearSystem(); servicesOpen = true },
                                            onOpenLeds = { clearSystem(); ledsOpen = true },
                                            onOpenSchedules = { clearSystem(); schedulesOpen = true },
                                            journalCount = if (session == null) com.vivekkaushik.wrtpulse.data.Demo.journal(0) { it.resolve(resources) }.size else journalEntries?.size,
                                            onOpenJournal = { clearSystem(); journalOpen = true },
                                            alertsOn = if (session == null) demoAlerts.enabled.size else remember(alertTick, session) {
                                                session.target.identity?.let { alertStore.settings(it).enabled.size }
                                            },
                                            onOpenAlerts = { clearSystem(); alertsOpen = true },
                                            onOpenFirmware = { clearSystem(); firmwareOpen = true },
                                            onOpenReset = { clearSystem(); resetOpen = true },
                                            onOpenCountry = { clearSystem(); countryOpen = true },
                                            onOpenSshKeys = { clearSystem(); sshKeysOpen = true },
                                            rootPassword = rootPwStore?.status,
                                            onOpenRootPassword = { clearSystem(); rootPwOpen = true },
                                            onOpenBackup = { clearSystem(); backupOpen = true },
                                            onOpenAbout = { clearSystem(); aboutOpen = true },
                                            onRate = rateOnPlay,
                                            selected = activeSystem,
                                            onSetHostname = { hostname ->
                                                val session = WrtRuntime.session
                                                if (session == null) com.vivekkaushik.wrtpulse.text.UiText.res(R.string.common_not_connected) else {
                                                    val command = com.vivekkaushik.wrtpulse.ops.Commands.setHostname(hostname)
                                                    val journal = session.journal?.begin(
                                                        com.vivekkaushik.wrtpulse.data.JournalArea.System,
                                                        com.vivekkaushik.wrtpulse.text.UiText.res(R.string.journal_area_system),
                                                        com.vivekkaushik.wrtpulse.text.UiText.res(R.string.system_hostname_journal_title, flow.board?.hostname ?: "?", hostname),
                                                        commands = listOf(command),
                                                    ).closeOnCancel()
                                                    // A cancel is passed on, so the journal says the screen was left, not refused.
                                                    val out = runCatching {
                                                        session.exec(command, timeoutMs = 20_000)
                                                    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
                                                    if (out == null || !out.ok) {
                                                        val stderr = out?.stderr?.trim()?.takeIf { it.isNotEmpty() }
                                                        (stderr?.let { com.vivekkaushik.wrtpulse.text.UiText.res(R.string.system_hostname_refused_why, it) }
                                                            ?: com.vivekkaushik.wrtpulse.text.UiText.res(R.string.system_hostname_refused))
                                                            .also { journal?.failed(it, exitCode = out?.exitCode) }
                                                    } else {
                                                        journal?.kept(
                                                            readBack = com.vivekkaushik.wrtpulse.text.UiText.res(R.string.system_hostname_journal_took),
                                                            rollback = com.vivekkaushik.wrtpulse.text.UiText.res(R.string.common_rollback_none),
                                                        )
                                                        val old = flow.board?.hostname
                                                        flow.hostnameChanged(hostname)
                                                        // The list's name for it follows only while it still is the old
                                                        // hostname — a name the user typed there is theirs and stays.
                                                        val e = savedEntity
                                                        if (e != null && !old.isNullOrBlank() && e.name == old) {
                                                            runCatching { WrtRuntime.db.routers().rename(e.id, hostname) }
                                                            if (currentRouter == old) currentRouter = hostname
                                                        }
                                                        null
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    if (twoPanes) {
                                        Row(Modifier.fillMaxSize()) {
                                            Box(com.vivekkaushik.wrtpulse.ui.LeftPane) { list() }
                                            Box(Modifier.width(1.dp).fillMaxHeight().background(Wrt.BorderHair))
                                            Box(Modifier.weight(1f).fillMaxHeight()) { detail() }
                                        }
                                    } else if (activeSystem != null) {
                                        detail()
                                    } else {
                                        list()
                                    }
                                }
                            }
                        }
                        if (navShown && !tablet) WrtBottomNav(tab, pickTab)
                    }
                } }
            }
        }
        // Overlays cover the full screen, including behind the system bars.
        if (dest == Dest.Main) {
            SheetHost(visible = showSwitcher, onDismiss = { showSwitcher = false }) {
                SwitcherSheetContent(
                    ticker = ticker,
                    currentRouter = currentRouter,
                    saved = savedRouters,
                    connectedIdentity = if (WrtRuntime.session?.isConnected == true) WrtRuntime.session?.target?.identity else null,
                    liveLatencyMs = telemetry?.latencyMs,
                    onPickSaved = { e ->
                        showSwitcher = false
                        if (WrtRuntime.session?.target?.identity != e.identity || WrtRuntime.session?.isConnected != true) {
                            dest = Dest.RouterList
                            connectSaved(e)
                        }
                    },
                    onPick = { r ->
                        if (r.status == RouterStatus.Online) {
                            currentRouter = r.name
                            showSwitcher = false
                        } else if (r.status == RouterStatus.Reconnecting) {
                            showSwitcher = false
                            hostKeyRouter = r.name
                            dest = Dest.HostKey
                        }
                    },
                    onManage = { showSwitcher = false; returnToMain = true; dest = Dest.RouterList },
                    onAdd = {
                        showSwitcher = false
                        flow.startNew()
                        returnToMain = true
                        dest = Dest.Onboarding1
                    },
                )
            }
            SheetHost(visible = showDiff, onDismiss = { showDiff = false }) {
                val nodeCount = savedRouters.orEmpty().count { it.meshPrimary == savedEntity?.identity }
                DiffSheetContent(
                    store = wifiStore,
                    routerName = currentRouter,
                    clientCount = inventory?.clients?.size?.takeIf { it > 0 },
                    meshNote = nodeCount.takeIf { it > 0 }?.let {
                        pluralStringResource(R.plurals.wifi_review_mesh_note, it, it)
                    },
                    onApply = {
                        if (wifiStore != null) {
                            // Read before applying: apply() clears the pending set.
                            val touched = if (wifiStore.networkOps().isEmpty()) "wireless" // i18n-keep: uci config names
                                else "wireless, network, firewall" // i18n-keep: uci config names
                            scope.launch {
                                // A primary's nodes get the change FIRST, shaped from what this
                                // router is about to become. A channel change on the mesh radio
                                // takes the backhaul with it the moment it applies here, and a
                                // node not told beforehand is stranded on the old channel; told
                                // first, it moves, waits a few seconds, and the link re-forms.
                                val mesh = meshStore
                                val nodes = savedRouters.orEmpty().filter { it.meshPrimary == savedEntity?.identity }
                                if (mesh != null && nodes.isNotEmpty()) {
                                    mesh.nodeEntities = nodes
                                    if (!mesh.loaded) runCatching { mesh.load() }
                                    val future = mesh.profileWith(wifiStore.effectiveRadios(), wifiStore.effectiveNetworks())
                                    mesh.pushNodes({ sideSession(it) }, profileToPush = future, all = true)
                                    mesh.syncNotice?.let { termLines.add(TermLine(AnnotatedString(resources.getString(R.string.terminal_log_mesh, it.resolve(context))), false)) }
                                }
                                if (wifiStore.apply()) {
                                    showDiff = false
                                    termLines.add(TermLine(AnnotatedString(resources.getString(R.string.terminal_log_committed, touched)), false))
                                }
                            }
                        } else {
                            showDiff = false
                            pendingChanges = 0
                            termLines.add(TermLine(AnnotatedString(resources.getString(R.string.terminal_log_committed, "wireless")), false)) // i18n-keep: a uci config name
                        }
                    },
                    onRevertAll = {
                        showDiff = false
                        wifiStore?.revert() ?: run { pendingChanges = 0 }
                    },
                )
            }
        }
    }

    // Back leaves the app only from the router list, or from onboarding when there is no list
    // to return to. Everywhere else it steps one level up.
    val twoPanes = LocalWindowLayout.current.twoPanes
    BackHandler(
        enabled = dest != Dest.Boot &&
            !(dest == Dest.RouterList && !canReturnToMain && !aboutFromList) &&
            !(dest == Dest.Onboarding1 && !hasSavedRouters && !canReturnToMain),
    ) {
        when {
            dest == Dest.RouterList && aboutFromList -> aboutFromList = false
            dest == Dest.RouterList -> dest = Dest.Main
            dest == Dest.Onboarding1 -> dest = if (canReturnToMain) Dest.Main else Dest.RouterList
            dest == Dest.Onboarding2 -> dest = Dest.Onboarding1
            dest == Dest.Onboarding3 -> dest = Dest.Onboarding2
            dest == Dest.HostKey -> dest = if (flow.keyChange != null) {
                flow.dropChangedKey(); Dest.Onboarding1
            } else Dest.RouterList
            dest == Dest.Main && showDiff -> showDiff = false
            dest == Dest.Main && showSwitcher -> showSwitcher = false
            dest == Dest.Main && snippetsOpen -> snippetsOpen = false
            dest == Dest.Main && tab == MainTab.Clients && blockReviewMac != null -> blockReviewMac = null
            dest == Dest.Main && tab == MainTab.System && (!twoPanes || rootPwOpen) && sshKeysOpen -> sshKeysOpen = false
            dest == Dest.Main && tab == MainTab.System && (!twoPanes || schedulesOpen) && timeOpen -> timeOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && aboutOpen -> aboutOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && rootPwOpen -> rootPwOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && backupOpen -> backupOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && countryOpen -> countryOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && resetOpen -> resetOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && firmwareOpen -> firmwareOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && servicesOpen -> servicesOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && ledsOpen -> ledsOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && packagesOpen -> packagesOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && diagnosticsOpen -> diagnosticsOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && schedulesOpen -> schedulesOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && journalOpen -> journalOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && alertsOpen -> alertsOpen = false
            dest == Dest.Main && tab == MainTab.System && !twoPanes && logsOpen -> logsOpen = false
            dest == Dest.Main && tab != MainTab.Dashboard -> tab = MainTab.Dashboard
            dest == Dest.Main -> { returnToMain = false; dest = Dest.RouterList }
        }
    }
}

/**
 * Gates the first credential unseal of the launch behind the screen lock. If the device has
 * no lock configured there is nothing to gate with, so the caller proceeds directly.
 */
private fun biometricUnlock(activity: FragmentActivity, onSuccess: () -> Unit) {
    val authenticators =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    if (BiometricManager.from(activity).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
        onSuccess()
        return
    }
    val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
        },
    )
    prompt.authenticate(
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(R.string.biometric_title))
            .setSubtitle(activity.getString(R.string.biometric_subtitle))
            .setAllowedAuthenticators(authenticators)
            .build()
    )
}
