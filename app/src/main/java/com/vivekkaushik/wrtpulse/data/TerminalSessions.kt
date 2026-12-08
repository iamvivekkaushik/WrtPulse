package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.RouterSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The terminal's open shells. Each tab is its own SSH channel on the shared connection, so
 * one can sit in a long-running command while another is used for something else.
 */
class TerminalSessions(
    private val session: RouterSession,
    private val scope: CoroutineScope,
) {
    val tabs = mutableStateListOf<TermEngine>()

    var selected by mutableIntStateOf(0)
        private set

    private val jobs = mutableMapOf<TermEngine, Job>()

    // The pty size the screen last measured, so a tab opened later starts the right shape
    // instead of at the phone-portrait default.
    private var cols = TermEngine.COLS
    private var rows = TermEngine.ROWS

    val current: TermEngine? get() = tabs.getOrNull(selected)

    /**
     * Commands run at the shell's prompt in any tab, newest first — the drawer's "Recent ·
     * this session". Held here and nowhere else, so they end with the router's session: never
     * saved, never sent anywhere.
     */
    val recents = mutableStateListOf<String>()

    /** Opens the first shell the moment the terminal is first shown. */
    fun openIfEmpty() {
        if (tabs.isEmpty()) open()
    }

    fun open() {
        val engine = TermEngine(session, cols, rows)
        engine.onCommand = { RecentCommands.add(recents, it) }
        engine.onWake = { start(engine) }
        tabs.add(engine)
        selected = tabs.lastIndex
        start(engine)
    }

    /**
     * Whether the app is on screen. Android cuts a backgrounded app's connections within
     * seconds (#62); a shell lost while the app is away is opened again when it comes back,
     * since there is no network to open it on before then.
     */
    private var foreground = true

    /** The app came back: every tab whose shell was lost meanwhile opens another. */
    fun onForeground() {
        foreground = true
        tabs.toList().filter { it.status == TermEngine.Status.Lost }.forEach(::start)
    }

    fun onBackground() {
        foreground = false
    }

    /** The Reconnect under a tab whose shell went: open another in its place. */
    fun reconnect(engine: TermEngine) = start(engine)

    /**
     * Runs [engine]'s shell, unless it already has one or is opening one. A shell the link
     * took while the app is on screen is opened again at once; one that could not be opened
     * waits for a key, a tap on Reconnect, or the app coming back, so an unreachable router
     * isn't dialled in a loop.
     */
    private fun start(engine: TermEngine) {
        if (engine !in tabs || jobs[engine]?.isActive == true) return
        jobs[engine] = scope.launch {
            while (engine.run() && engine.status == TermEngine.Status.Lost && foreground) Unit
        }
    }

    /**
     * A tap on a snippet: its text at the cursor of the shell in view, the way the keyboard
     * types, and never an Enter. False when there is no shell or nothing to type.
     */
    fun insert(command: String): Boolean {
        val engine = current ?: return false
        val keys = SnippetKeys.insert(command) ?: return false
        scope.launch { engine.send(keys) }
        return true
    }

    /**
     * Whether a hold may run now: the shell in view is connected and waits at its prompt, on
     * a prompt line no Enter has gone out from yet. The drawer asks this before it puts a
     * question to the user, so a hold that couldn't run anyway is turned away at once rather
     * than after Run.
     */
    fun canRun(): Boolean {
        val engine = current ?: return false
        return engine.connected && engine.promptLine() != null
    }

    /**
     * A hold on a snippet: clear the line, type it, press Enter — only while the shell in view
     * waits at its prompt. At a password prompt, inside a running program, under a prompt this
     * can't read, before the shell has answered an Enter already sent from that prompt, or in
     * a tab whose shell has gone (its last prompt is still drawn), nothing is sent and this
     * returns false.
     */
    fun run(command: String): Boolean {
        val engine = current ?: return false
        val keys = SnippetKeys.run(command) ?: return false
        // Spends the prompt now, so a second hold can't pass before these keys have gone out.
        if (!engine.claimPrompt()) return false
        // The grid still shows the line the clear is about to kill, so the command is noted
        // from the snippet rather than read back.
        RecentCommands.add(recents, command)
        scope.launch { engine.send(keys) }
        return true
    }

    /** The output pane changed shape — every shell gets the new pty size. */
    suspend fun resize(cols: Int, rows: Int) {
        this.cols = cols
        this.rows = rows
        tabs.toList().forEach { it.resize(cols, rows) }
    }

    fun select(index: Int) {
        if (index in tabs.indices) selected = index
    }

    /** Closes one shell. Closing the last one leaves a fresh shell rather than a dead screen. */
    fun close(index: Int) {
        val engine = tabs.getOrNull(index) ?: return
        jobs.remove(engine)?.cancel()   // cancelling run() closes the channel
        tabs.removeAt(index)
        selected = nextSelection(tabs.size, index, selected)
        if (tabs.isEmpty()) open()
    }

    /** Cancels every shell — the router switched, or the terminal is going away. */
    fun closeAll() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        tabs.clear()
        selected = 0
    }

    companion object {
        /**
         * Which tab to show after closing one: stay put when a tab to the right took its
         * place, otherwise step left.
         */
        fun nextSelection(remaining: Int, closed: Int, selected: Int): Int = when {
            remaining <= 0 -> 0
            closed < selected -> (selected - 1).coerceIn(0, remaining - 1)
            else -> selected.coerceIn(0, remaining - 1)
        }
    }
}
