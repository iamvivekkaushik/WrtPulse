package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.Usage
import com.vivekkaushik.wrtpulse.ops.UsageState
import com.vivekkaushik.wrtpulse.ops.UsageSwitches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

/** How an Apply or an install ended, as the re-read after it found the router. */
data class UsageOutcome(val ok: Boolean, val lines: List<String>)

/**
 * Clients › Usage: every nlbwmon period the router keeps, read once when the page opens (or
 * pulled), and the two switches, daily periods and Keep across reboots, staged and applied as
 * one uci batch with nlbwmon stopped, its files moved if the directory changed, and started.
 *
 * nlbwmon has no dry run. The review lists the uci lines, what the restart deletes and copies,
 * and the whole command. After Apply the store re-reads until uci holds the change, committed,
 * and procd runs a new nlbwmon whose command line carries it.
 */
class UsageStore(
    private val session: RouterSession,
    /** Apply and install run here, so leaving the page doesn't cut off their re-read. */
    private val scope: CoroutineScope,
    private val settleStepMs: Long = 1_000,
    private val settleTries: Int = 10,
) : Refreshable {

    var state by mutableStateOf<UsageState?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    /** The switches as staged; null while they are as the router has them. */
    var staged by mutableStateOf<UsageSwitches?>(null); private set

    var outcome by mutableStateOf<UsageOutcome?>(null); private set

    /** Told how each Apply ended. */
    var afterApply: ((kept: Boolean) -> Unit)? = null

    /** Told each read, so the Clients strip can add the month's earlier days ([Usage.periodBase]). */
    var onRead: ((UsageState) -> Unit)? = null

    private var reading: Job? = null

    override suspend fun load() {
        if (reading?.isActive == true) return
        val asker = currentCoroutineContext()[Job]
        reading = asker
        try {
            read()
        } finally {
            if (reading === asker) reading = null
        }
    }

    /** Reads only if the page hasn't yet, for the Clients strip. */
    suspend fun loadOnce() {
        if (!loaded) load()
    }

    private suspend fun read(): UsageState? = try {
        val out = session.exec(Commands.USAGE_STATE, timeoutMs = READ_TIMEOUT_MS).requireOk("read nlbwmon")
        Usage.state(out.stdout).also {
            state = it
            loaded = true
            error = null
            onRead?.invoke(it)
        }
    } catch (e: SshException) {
        error = e.message
        null
    }

    // ---- the switches ----

    fun saved(): UsageSwitches? = state?.let { Usage.switches(it) }

    fun switches(): UsageSwitches? = staged ?: saved()

    private fun stage(next: UsageSwitches) {
        staged = next.takeIf { it != saved() }
    }

    fun setDaily(on: Boolean) { switches()?.let { stage(it.copy(daily = on)) } }

    fun setFlash(on: Boolean) { switches()?.let { stage(it.copy(flash = on)) } }

    fun revert() {
        staged = null
    }

    fun ops(): List<String> {
        val s = state ?: return emptyList()
        val want = staged ?: return emptyList()
        return Usage.ops(s, want)
    }

    /** The batch is in uci's delta already (the commit failed): only the commit and restart are left. */
    val commitOnly: Boolean
        get() = staged != null && ops().isEmpty() && state?.uncommitted?.isNotEmpty() == true

    val pendingCount: Int get() = if (commitOnly) state?.uncommitted?.size ?: 0 else ops().size

    /** The exact command Apply runs. */
    fun command(): String? = when {
        commitOnly -> Commands.USAGE_COMMIT
        ops().isNotEmpty() -> Commands.usageApply(ops())
        else -> null
    }

    /** Each option as uci has it, then as Apply writes it. */
    fun diffLines(): List<Pair<String, Boolean>> {
        val s = state ?: return emptyList()
        val want = staged ?: return emptyList()
        return Usage.changes(s, want).flatMap { (option, value) ->
            val path = "${Usage.SECTION}.$option"
            listOfNotNull(
                Usage.value(s.config, option)?.let { "- $path='$it'" to false },
                "+ $path='$value'" to true,
            )
        }
    }

    // ---- applying ----

    /** Starts Apply in the store's scope; the page awaits it. */
    fun startApply(): Deferred<Boolean> = scope.async { apply() }

    suspend fun apply(): Boolean {
        val s = state ?: return false
        val want = staged ?: return true
        val command = command() ?: run { staged = null; return true }
        if (applying) return false
        applying = true
        error = null
        outcome = null
        val pidBefore = s.pid.takeIf { s.running }
        val diff = JournalTitles.diff(diffLines())
        journal = session.journal?.begin(JournalArea.Clients, "Clients › Usage", JournalTitles.of("Usage counting", diff), diff, listOf(command)).closeOnCancel()
        try {
            val result = try {
                session.exec(command, timeoutMs = WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                val now = read()
                if (now != null && Usage.holds(now, want)) staged = null
                return finish(false, listOf("Couldn't apply: ${e.message}.") + now?.let { readBack(it) }.orEmpty())
            }
            val copied = result.stdout.lines().count { it.startsWith(Commands.USAGE_COPIED) }
            val failed = result.stdout.lines().filter { it.startsWith(Commands.USAGE_COPY_FAILED) }
                .map { it.removePrefix(Commands.USAGE_COPY_FAILED).trim() }
            // A failed copy put the directory back: the router settles on the old one, and the
            // directory switch stays staged.
            val rolledBackTo = result.stdout.lines().firstOrNull { it.startsWith(Commands.USAGE_ROLLED_BACK) }
                ?.removePrefix(Commands.USAGE_ROLLED_BACK)?.trim()
            // A failed copy whose rollback didn't go through either: what was copied is gone, and
            // uci may still name the new directory. Never "Applied" or "Copied" after that.
            val rollbackFailedAt = result.stdout.lines().firstOrNull { it.startsWith(Commands.USAGE_ROLLBACK_FAILED) }
                ?.removePrefix(Commands.USAGE_ROLLBACK_FAILED)?.trim()
            val target = if (rolledBackTo != null) want.copy(flash = Usage.switches(s).flash) else want
            val copyNote = when {
                rolledBackTo != null -> rolledBackLines(failed, rolledBackTo)
                rollbackFailedAt != null -> rollbackFailedLines(failed, rollbackFailedAt)
                else -> null
            }
            var last: UsageState? = null
            repeat(settleTries) {
                delay(settleStepMs)
                val now = read() ?: return@repeat
                last = now
                if (Usage.holds(now, target) && Usage.runsWith(now) && (pidBefore == null || now.pid != pidBefore)) {
                    if (copyNote != null) return finish(false, copyNote + readBack(now))
                    staged = null
                    return finish(
                        failed.isEmpty(),
                        listOf("Applied.") + readBack(now) + copyLines(copied, failed, now),
                    )
                }
            }
            val after = last
            if (after != null && Usage.holds(after, want)) staged = null
            return finish(
                false,
                copyNote.orEmpty() + notApplied(after, target, pidBefore, result) +
                    if (copyNote == null) copyLines(copied, failed, after) else emptyList(),
            )
        } finally {
            applying = false
        }
    }

    /** The journal entry (#25) of the Apply in flight, closed by [finish]. */
    private var journal: JournalHandle? = null

    private fun finish(kept: Boolean, lines: List<String>): Boolean {
        outcome = UsageOutcome(kept, lines)
        journal?.let { if (kept) it.kept(readBack = lines.joinToString(" "), rollback = "none armed") else it.failed(lines.joinToString(" ")) }
        journal = null
        afterApply?.invoke(kept)
        return kept
    }

    /** uci's three options, and procd's nlbwmon with its command line. */
    private fun readBack(now: UsageState): List<String> {
        val c = now.config
        val uci = "uci reads database_interval='${c.effectiveInterval}', database_generations='${c.effectiveGenerations}', " +
            "database_directory='${c.effectiveDirectory}'."
        val proc = if (now.running) {
            "nlbwmon runs" + (now.pid?.let { " as pid $it" } ?: "") + " with -I ${now.arg("-I") ?: "?"} -G ${now.arg("-G") ?: "?"} " +
                "-o ${now.arg("-o") ?: "?"}."
        } else {
            "nlbwmon isn't running: logread -e nlbwmon says why."
        }
        val where = now.directory + if (now.inRam == true) " is RAM (tmpfs)" else if (now.inRam == false) " is on ${now.filesystem}" else ""
        return listOf(uci, proc, "$where and holds ${now.fileCount} period file${if (now.fileCount == 1) "" else "s"}.")
    }

    private fun copyLines(copied: Int, failed: List<String>, now: UsageState?): List<String> = buildList {
        if (copied > 0) add("Copied $copied period file${if (copied == 1) "" else "s"} to ${now?.directory ?: "the new directory"}.")
        if (failed.isNotEmpty()) add("Couldn't copy ${failed.joinToString(", ")}: still only in the old directory.")
    }

    private fun rolledBackLines(failed: List<String>, dir: String): List<String> = listOf(
        "${copyFailure(failed)}, so the directory was put back to $dir and nlbwmon restarted there with all its files. " +
            "Free space under /etc and try again.",
    )

    private fun rollbackFailedLines(failed: List<String>, dir: String): List<String> = listOf(
        "${copyFailure(failed)}. The files this Apply had copied were removed, but setting the directory back to $dir " +
            "didn't go through (uci set or commit failed), so nlbwmon may count from 0 in the new directory; " +
            "the period files are still in $dir. Free space under /etc and try again.",
    )

    /**
     * What stopped the move: the script names the directory itself (a path) when it couldn't
     * make it, and the period file (a bare name) when a copy failed.
     */
    private fun copyFailure(failed: List<String>): String {
        val dir = failed.firstOrNull { it.startsWith("/") }
        if (dir != null) return "Couldn't create $dir"
        return "Couldn't copy ${failed.joinToString(", ").ifEmpty { "a period file" }} to the new directory"
    }

    private fun notApplied(after: UsageState?, want: UsageSwitches, pidBefore: Int?, result: ExecResult): List<String> {
        val waited = settleTries * settleStepMs / 1000
        val exit = if (result.ok) null else "The command exited ${result.exitCode}" + (said(result)?.let { ": $it" } ?: ".")
        if (after == null) return listOfNotNull("It ran, but the router couldn't be re-read: $error.", exit)
        val why = when {
            after.uncommitted.isNotEmpty() ->
                "uci holds the lines but didn't commit them (uci changes nlbwmon lists ${after.uncommitted.size}), so nothing is on flash and nlbwmon wasn't restarted."
            Usage.switches(after) != want -> "After $waited s uci doesn't hold the change."
            !after.running -> "nlbwmon isn't running after $waited s."
            pidBefore != null && after.pid == pidBefore -> "nlbwmon still runs as pid $pidBefore, so it didn't restart."
            !Usage.runsWith(after) -> "nlbwmon runs, but not with what uci holds."
            else -> "procd doesn't agree yet."
        }
        return listOfNotNull(why) + readBack(after) + listOfNotNull(exit)
    }

    // ---- nlbwmon itself ----

    suspend fun planInstall(): InstallPlan = try {
        val out = session.exec(Commands.NLBW_PLAN, timeoutMs = PLAN_TIMEOUT_MS)
        Parsers.installPlan(Parsers.sections(out.stdout))
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, "Failed: ${e.message}")
    }

    /** Runs the install the user approved, then re-reads: nlbw has to be on the router now. */
    /** Journaled (#25) as an install; the body is [installRun]. */
    suspend fun install(): String =
        session.journal.action(JournalArea.System, "Clients › Usage", "Install nlbwmon", listOf(Commands.NLBW_INSTALL)) { installRun() }

    private suspend fun installRun(): String {
        if (applying) return "Failed: another change is still running."
        applying = true
        try {
            val result = try {
                session.exec(Commands.NLBW_INSTALL, timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return "Failed: ${e.message}"
            }
            val after = read() ?: return "Failed: the install ran, but re-reading the router failed: $error"
            if (!after.installed) return "Failed: " + (said(result) ?: "nlbw still isn't on the router (exit ${result.exitCode}).")
            return "Installed — nlbw is at ${after.binPath}. " +
                if (after.running) "nlbwmon runs and counts from now on." else "nlbwmon isn't running yet."
        } finally {
            applying = false
        }
    }

    private fun said(result: ExecResult): String? =
        result.stderr.ifBlank { result.stdout }.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("wrtpulse-") }
            .joinToString(" ").takeLast(240).ifEmpty { null }

    companion object {
        /** Up to 70 nlbw reads of gzipped files. */
        const val READ_TIMEOUT_MS = 60_000L

        /** The stop waits up to 10 s for nlbwmon to write and exit; the copy and start after. */
        const val WRITE_TIMEOUT_MS = 90_000L
        const val PLAN_TIMEOUT_MS = 90_000L
        const val INSTALL_TIMEOUT_MS = 300_000L
    }
}
