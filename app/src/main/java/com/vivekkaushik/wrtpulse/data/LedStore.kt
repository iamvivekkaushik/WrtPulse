package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.LedDtDefault
import com.vivekkaushik.wrtpulse.ops.LedMode
import com.vivekkaushik.wrtpulse.ops.LedOps
import com.vivekkaushik.wrtpulse.ops.LedPattern
import com.vivekkaushik.wrtpulse.ops.LedSection
import com.vivekkaushik.wrtpulse.ops.LedwatchConfig
import com.vivekkaushik.wrtpulse.ops.LedwatchState
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.RouterLed
import com.vivekkaushik.wrtpulse.ops.ServiceAction
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText

/**
 * The router's LEDs: what /sys/class/leds lists, what the device tree and /etc/config/system
 * say about each, and the connectivity watch that colours them. Read when the screen opens —
 * an LED changes when somebody changes it.
 *
 * Changes apply at once rather than being staged: a wrong LED colour is the most reversible
 * thing this app can do to a router, and the screen shows the router's answer after every
 * write by reading it all back.
 */
class LedStore(private val session: RouterSession) {

    var leds by mutableStateOf<List<RouterLed>>(emptyList()); private set
    var sections by mutableStateOf<List<LedSection>>(emptyList()); private set
    var dtDefaults by mutableStateOf<List<LedDtDefault>>(emptyList()); private set
    var netdevs by mutableStateOf<List<String>>(emptyList()); private set
    var uci by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var watch by mutableStateOf<LedwatchState?>(null); private set

    /** The LEDs behind one lens — what the palette is composed from. The user can edit it. */
    var lens by mutableStateOf<Set<String>>(emptySet()); private set

    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var applying by mutableStateOf(false); private set
    var previewing by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set
    var notice by mutableStateOf<UiText?>(null); private set

    /** The colours the lens can show, derived from the LEDs in it. */
    val palette: List<LedPattern> get() = LedOps.palette(leds, lens)

    /** LEDs the installed watch drives; their rows are read-only. */
    val watchedLeds: Set<String> get() = watch?.takeIf { it.installed }?.watched.orEmpty()

    /** The watch's current colours matched onto the palette, or a fresh default when it is not installed. */
    val watchConfig: LedwatchConfig? get() = LedOps.watchConfigFrom(watch, palette) ?: LedOps.defaultWatchConfig(palette)

    fun sectionOf(sysfs: String): LedSection? = sections.firstOrNull { it.sysfs == sysfs }
    fun dtOf(sysfs: String): LedDtDefault? = dtDefaults.firstOrNull { it.sysfs == sysfs }
    fun modeOf(led: RouterLed): LedMode = LedOps.modeOf(sectionOf(led.sysfs))

    suspend fun load() {
        loading = true
        try {
            val out = session.exec(Commands.LEDS, timeoutMs = 30_000)
            ingest(Parsers.sections(out.stdout))
            error = if (leds.isEmpty()) UiText.res(R.string.leds_error_none) else null
            loaded = true
        } catch (e: SshException) {
            error = UiText.res(R.string.leds_error_read, e.uiText())
        } finally {
            loading = false
        }
    }

    /** Test seam: the batch's sections, keyed by marker. */
    fun ingest(parts: Map<String, String>) {
        leds = Parsers.leds(parts["leds"].orEmpty())
        dtDefaults = Parsers.ledDtDefaults(parts["dt"].orEmpty())
        uci = Parsers.uciShow(parts["uci"].orEmpty())
        sections = Parsers.ledSections(uci)
        netdevs = parts["netdevs"].orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() && it != "lo" }
        watch = Parsers.ledwatchState(parts["watch"].orEmpty())
        val known = leds.map { it.sysfs }.toSet()
        val watched = watchedLeds
        lens = when {
            lens.isNotEmpty() && lens.all { it in known } -> lens
            watched.isNotEmpty() && watched.all { it in known } -> watched
            else -> LedOps.defaultLens(leds)
        }
    }

    fun toggleLens(sysfs: String) {
        lens = if (sysfs in lens) lens - sysfs else lens + sysfs
    }

    /** Puts one LED into a mode; the board default deletes its section. */
    suspend fun setMode(sysfs: String, mode: LedMode): Boolean {
        val led = leds.firstOrNull { it.sysfs == sysfs } ?: return fail(UiText.res(R.string.leds_fail_no_led, sysfs))
        if (!Commands.safeLedName(sysfs)) return fail(UiText.res(R.string.leds_fail_name))
        if (sysfs in watchedLeds) return fail(UiText.res(R.string.leds_fail_watched, led.labelText))
        if (mode is LedMode.Netdev && mode.dev.isBlank()) return fail(UiText.res(R.string.leds_fail_pick_dev))
        if (mode is LedMode.Netdev && mode.dev !in netdevs) return fail(UiText.res(R.string.leds_fail_no_dev, mode.dev))
        val write = LedOps.modeOps(led, mode, sectionOf(sysfs), uci, dtOf(sysfs))
        if (write.isEmpty) { notice = UiText.res(R.string.leds_notice_default, led.labelText); return true }
        val done = UiText.res(R.string.leds_done_mode, led.labelText, LedOps.describe(mode))
        return run(Commands.ledApply(write.uci, write.direct), done, title = done)
    }

    /** Every configured LED back to its board default; the watch's LEDs are left to the watch. */
    suspend fun resetAll(): Boolean {
        val watched = watchedLeds
        val reset = leds.filter { it.sysfs !in watched }
        // [LedOps.modeOps]'s board default for every LED at once — sections deleted, device-tree
        // state written back — so the deletes can go in the order uci needs.
        val ops = sectionDeletes(reset.map { it.sysfs })
        val direct = reset.flatMap { LedOps.dtRestore(it, dtOf(it.sysfs)) }
        if (ops.isEmpty() && direct.isEmpty()) { notice = UiText.res(R.string.leds_notice_all_default); return true }
        return run(Commands.ledApply(ops, direct), R.string.leds_done_reset, R.string.leds_title_reset)
    }

    /** Shows a pattern for a few seconds, then puts the LEDs back. Nothing is written to config. */
    suspend fun flash(pattern: LedPattern, seconds: Int = 3): Boolean {
        if (previewing) return true
        val touched = leds.filter { it.sysfs in pattern.levels.keys }
        if (touched.isEmpty()) return fail(UiText.res(R.string.leds_fail_pattern))
        if (!touched.all { Commands.safeLedName(it.sysfs) }) return fail(UiText.res(R.string.leds_fail_name))
        previewing = true
        error = null
        return try {
            val configured = touched.any { sectionOf(it.sysfs) != null }
            session.exec(LedOps.flashCommand(touched, pattern, seconds, configured), timeoutMs = 30_000).requireOk("led flash")
            true
        } catch (e: SshException) {
            error = UiText.res(R.string.leds_error_preview, e.uiText())
            false
        } finally {
            previewing = false
        }
    }

    /** Installs the watch, or rewrites it with new colours. */
    suspend fun installWatch(cfg: LedwatchConfig): Boolean {
        if (cfg.leds.isEmpty()) return fail(UiText.res(R.string.leds_fail_lens_empty))
        if (!cfg.leds.all { Commands.safeLedName(it) }) return fail(UiText.res(R.string.leds_fail_name))
        val existed = watch?.installed == true
        val command = Commands.ledwatchInstall(LedOps.watchScript(cfg), LedOps.WATCH_INIT, sectionDeletes(cfg.leds))
        return if (existed) run(command, R.string.leds_done_watch_updated, R.string.leds_title_watch_updated, timeoutMs = 90_000)
        else run(command, R.string.leds_done_watch_installed, R.string.leds_title_watch_installed, timeoutMs = 90_000)
    }

    suspend fun removeWatch(): Boolean {
        val restore = leds.filter { it.sysfs in watchedLeds }.flatMap { LedOps.dtRestore(it, dtOf(it.sysfs)) }
        return run(Commands.ledwatchRemove(restore), R.string.leds_done_watch_removed, R.string.leds_title_watch_removed)
    }

    /** Start + enable at boot, or stop + disable — the watch stays installed either way. */
    suspend fun setWatchEnabled(on: Boolean): Boolean {
        val verbs = if (on) listOf(ServiceAction.Enable, ServiceAction.Start) else listOf(ServiceAction.Stop, ServiceAction.Disable)
        val cmd = verbs.joinToString("; ") { "${Commands.LEDWATCH_INIT} ${it.verb} >/dev/null 2>&1" } + "; sleep 1; echo done"
        return if (on) run(cmd, R.string.leds_done_watch_running, R.string.leds_title_watch_running)
        else run(cmd, R.string.leds_done_watch_stopped, R.string.leds_title_watch_stopped)
    }

    /**
     * Deletes of every section that configures one of [sysfs], in the order uci needs them: an
     * LED section made in LuCI is `@led[i]`, and each delete renumbers the ones after it, so
     * anonymous ones go highest index first, named ones after ([Commands.uciDeleteOrder]).
     */
    private fun sectionDeletes(sysfs: Collection<String>): List<String> =
        Commands.uciDeleteOrder(sections.filter { it.sysfs in sysfs }.map { it.section }).map { "delete system.$it" }

    private fun fail(message: UiText): Boolean {
        error = message
        return false
    }

    private suspend fun run(command: String, @StringRes done: Int, @StringRes title: Int, timeoutMs: Long = 60_000): Boolean =
        run(command, UiText.res(done), UiText.res(title), timeoutMs)

    /** One write, then a re-read; [done] is the notice after it, [title] the journal's. */
    private suspend fun run(command: String, done: UiText, title: UiText, timeoutMs: Long = 60_000): Boolean {
        if (applying) return false
        applying = true
        error = null
        notice = null
        // Journaled (#25) under what it does; the flash preview writes nothing and is left out.
        val journal = session.journal?.begin(JournalArea.System, UiText.res(R.string.leds_journal_screen), title, commands = listOf(command)).closeOnCancel()
        return try {
            session.exec(command, timeoutMs = timeoutMs).requireOk("led apply")
            load()
            notice = done
            journal?.kept(readBack = UiText.res(R.string.leds_reread), rollback = UiText.res(R.string.common_rollback_none))
            true
        } catch (e: SshException) {
            error = e.uiText()
            journal?.failed(e.uiText(), exitCode = (e as? SshException.CommandFailed)?.exitCode)
            false
        } finally {
            applying = false
        }
    }
}
